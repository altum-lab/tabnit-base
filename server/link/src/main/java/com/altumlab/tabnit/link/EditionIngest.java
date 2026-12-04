package com.altumlab.tabnit.link;

import com.altumlab.tabnit.pack.PackDefinition;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 투입: 받은 파일 하나를 판으로 만든다 (보드 C-04, D5 5절).
 *
 * <p>판, 원본, 항목, 항목이 만든 것, 알림, 그리고 core 의 개체·관계·속성 값이 트랜잭션 하나로 모두 들어가거나
 * 하나도 안 들어간다 (D2 AD-150, AD-164). 투입은 받아들여졌든 거부됐든 투입 기록에 남는다 (D2 AD-152).
 * 받은 때와 적용일은 부르는 쪽이 넘긴다. 이 클래스는 현재 시각을 읽지 않는다.
 *
 * <p>둘째 판부터는 바로 앞 판과 비교한다. 바뀐 것만 끝내고 다시 넣으며, 바뀐 항목을 변동 이벤트로 함께 저장한다
 * (보드 C-05, D3 6절).
 */
public class EditionIngest {

    /** 받는 파일 크기의 기본 한도. 20MB (D2 AD-158). */
    public static final long DEFAULT_MAX_FILE_BYTES = 20L * 1024 * 1024;

    private static final LocalDate EARLIEST = LocalDate.of(1, 1, 1);

    private static final LocalDate LATEST = LocalDate.of(9999, 12, 31);

    private final JdbcTemplate jdbc;

    private final TransactionTemplate transaction;

    /** 돌려 보기가 쓴다: 읽기 전용이고 한 시점의 것으로 읽는다. */
    private final TransactionTemplate snapshot;

    private final MappingExecutor executor;

    private final long maxFileBytes;

    public EditionIngest(DataSource dataSource) {
        this(dataSource, DEFAULT_MAX_FILE_BYTES);
    }

    /**
     * @param maxFileBytes 받는 파일 크기의 한도 (바이트). 설치 설정에서 읽어 넘긴다. 이 크기까지는 받는다
     */
    public EditionIngest(DataSource dataSource, long maxFileBytes) {
        Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다");
        if (maxFileBytes < 1) {
            throw new IllegalArgumentException("파일 크기의 한도는 1 바이트 이상이어야 합니다: " + maxFileBytes);
        }
        this.jdbc = new JdbcTemplate(dataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.snapshot = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.executor = new MappingExecutor(dataSource);
        this.maxFileBytes = maxFileBytes;
    }

    /**
     * 파일 하나를 투입한다.
     *
     * @param pack Pack 의 정의
     * @param inputSourceId 입력 자료의 식별자. 이 Pack 의 매핑 가운데 하나여야 한다
     * @param fileName 받은 파일의 이름. 사람이 보기 위한 것이다. 없으면 null
     * @param content 파일의 바이트
     * @param effectiveDate 판의 적용일
     * @param receivedAt 받은 때. 밖에서 받아 넘긴다
     * @return 결과. 파일이 틀려 거부한 것도 예외가 아니라 결과로 돌려준다
     * @throws IllegalArgumentException 그 입력 자료의 매핑이 Pack 에 없을 때. 투입 기록을 남기지 않는다
     * @throws IngestFailedException 저장하다가 실패했을 때. 아무것도 남지 않고 투입 기록에는 거부로 남는다
     */
    public IngestResult ingest(PackDefinition pack, String inputSourceId, String fileName, byte[] content,
            LocalDate effectiveDate, Instant receivedAt) {
        return ingest(pack, inputSourceId, fileName, content, effectiveDate, receivedAt, EditionKind.FULL);
    }

    /**
     * 파일 하나를 전체 판이나 변경 묶음으로 투입한다 (카드 C-19, D3 6절 "변경 묶음", D2 AD-467, AD-494).
     *
     * <p>변경 묶음 ({@link EditionKind#PARTIAL})은 일부만 담은 판이다. 넣은 결과는 "앞 판의 항목 전체에서 지울 키를 빼고
     * 담긴 행으로 덮은 것"을 전체 판으로 넣은 결과와 같다: 담기지 않은 항목은 그대로 이어지고, 예약 열
     * ({@link EditionKind#CHANGE_COLUMN})에 지운다고 적은 행이 넣어 둔 것만 적용일로 끝난다. 전체 판과 다른 것:
     * <ul>
     * <li>적용일은 바로 앞 판과 같아도 된다 (앞서면 거부한다). 전체 판은 하루 이상 뒤여야 한다.
     * <li>앞 판이 없으면 빈 판과 견준다: 담긴 행이 모두 추가의 변동이 된다. 전체 판의 첫 판은 변동을 만들지 않는다.
     * <li>바꾸는 것이 하나도 없으면 판을 만들지 않는다 (앞 판이 있으면 {@link IngestOutcome#UNCHANGED}, 없으면 거부).
     * </ul>
     *
     * @param kind 전체 판인가 변경 묶음인가
     */
    public IngestResult ingest(PackDefinition pack, String inputSourceId, String fileName, byte[] content,
            LocalDate effectiveDate, Instant receivedAt, EditionKind kind) {
        Objects.requireNonNull(kind, "판의 종류는 반드시 있어야 합니다");
        if (kind == EditionKind.PARTIAL && effectiveDate != null && !effectiveDate.isAfter(EARLIEST)) {
            // 변경 묶음은 앞 판이 없어도, 앞 판과 같은 날에도 변동을 만든다. 변동의 영향은 적용일의 전날과 적용일로 보므로
            // (D2 AD-100) 받는 범위의 첫 날에는 변동을 처리할 수 없다. 전체 판은 그 날에 변동을 만들 수 없다 (첫 판이다).
            throw new IllegalArgumentException("변경 묶음의 적용일은 " + EARLIEST.plusDays(1) + " 부터 받습니다: " + effectiveDate
                    + ". 적용일을 확인하세요.");
        }
        Objects.requireNonNull(pack, "Pack 의 정의는 반드시 있어야 합니다");
        Objects.requireNonNull(inputSourceId, "입력 자료의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(content, "파일의 내용은 반드시 있어야 합니다");
        Objects.requireNonNull(effectiveDate, "적용일은 반드시 있어야 합니다");
        Objects.requireNonNull(receivedAt, "받은 때는 반드시 있어야 합니다");
        requireAcceptable(pack, inputSourceId, effectiveDate, receivedAt);
        if (fileName != null && fileName.indexOf('\u0000') >= 0) {
            throw new IllegalArgumentException("파일의 이름에 쓸 수 없는 글자(NUL)가 있습니다. 파일의 이름을 고쳐 다시 넣으세요.");
        }
        // 받은 때는 저장소가 담는 정밀도(마이크로초)로 한 번 잘라 쓴다. 넣을 때와 견줄 때의 값이 같아야 한다:
        // 그대로 넣으면 저장하면서 반올림되어, 같은 때로 들어온 다음 판이 더 이른 것으로 보일 수 있다.
        Attempt attempt = new Attempt(pack.packId(), inputSourceId, fileName, effectiveDate,
                receivedAt.truncatedTo(java.time.temporal.ChronoUnit.MICROS),
                LinkHash.sha256Hex(content), kind);
        if (content.length > maxFileBytes) {
            return recordRejection(attempt, "FILE_TOO_LARGE", Integer.toString(content.length));
        }
        try {
            return transaction.execute(status -> decide(pack, attempt, content));
        }
        catch (TableFileRejectedException e) {
            // 파일 수준의 문제. 판의 트랜잭션은 되돌려졌다. 투입 기록은 따로 남긴다.
            return recordRejection(attempt, e.code(), e.detail());
        }
        catch (RuntimeException e) {
            // 저장소가 받지 않았다. 되돌려진 뒤에 투입 기록을 남기고 알린다 (D2 AD-185).
            try {
                transaction.execute(status -> reject(attempt, "STORAGE_FAILURE", null));
            }
            catch (RuntimeException recordFailure) {
                e.addSuppressed(recordFailure);
            }
            throw new IngestFailedException("입력 자료 " + inputSourceId + " 의 투입을 저장하지 못했습니다. 판과 원본을 포함해 "
                    + "이 투입에서 넣은 것은 남지 않았습니다. 까닭: " + e.getMessage(), e);
        }
    }

    /**
     * 한 요청의 등록 하나: 변경 묶음 하나다 (카드 C-27).
     *
     * @param pack 그 입력 자료의 매핑을 더한 정의 ({@link DirectRegistration#withSource}, {@link RelationRegistration#withSource})
     * @param ends 관계의 등록이 끝낼 관계. 개체의 등록에는 비어 있다
     */
    public record Submission(PackDefinition pack, String inputSourceId, byte[] content, List<RelationRegistration.Ended> ends) {

        public Submission {
            Objects.requireNonNull(pack, "Pack 의 정의는 반드시 있어야 합니다");
            Objects.requireNonNull(inputSourceId, "입력 자료의 식별자는 반드시 있어야 합니다");
            content = Objects.requireNonNull(content, "묶음의 내용은 반드시 있어야 합니다").clone();
            ends = List.copyOf(ends);
        }
    }

    /** 함께 넣는 등록 가운데 하나를 받지 않았다. 아무것도 남지 않는다. 몇 번째인지와 그 결과를 담는다. */
    public static final class NotAcceptedException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final int index;

        private final transient IngestResult result;

        NotAcceptedException(int index, IngestResult result) {
            super("함께 넣는 등록 가운데 " + (index + 1) + "번째를 받지 않았습니다: " + result.outcome()
                    + (result.reasonCode() == null ? "" : " (" + result.reasonCode() + ")"));
            this.index = index;
            this.result = result;
        }

        /** 받지 않은 등록의 자리. 0 부터. */
        public int index() {
            return this.index;
        }

        public IngestResult result() {
            return this.result;
        }
    }

    /**
     * 한 요청의 등록들을 함께 넣는다 (카드 C-27, D3 6절 "직접 등록", D2 AD-535): 개체 하나와 그 관계들, 또는 관계 하나.
     * 등록마다 변경 묶음 하나이고 준 차례대로 넣는다. **모두 되거나 모두 안 된다**: 하나라도 받지 않으면 (거부, 바뀌는
     * 것 없음) 앞의 것까지 되돌리고 {@link NotAcceptedException} 을 던진다. 그때는 투입 기록도 남지 않는다.
     *
     * @return 등록마다의 결과. 준 차례다. 모두 받아들인 것이다
     * @throws NotAcceptedException 하나를 받지 않았을 때
     * @throws IngestFailedException 저장소가 받지 않았을 때
     */
    public List<IngestResult> ingestTogether(List<Submission> submissions, LocalDate effectiveDate, Instant receivedAt) {
        Objects.requireNonNull(submissions, "등록의 목록은 반드시 있어야 합니다");
        Objects.requireNonNull(effectiveDate, "적용일은 반드시 있어야 합니다");
        Objects.requireNonNull(receivedAt, "받은 때는 반드시 있어야 합니다");
        if (submissions.isEmpty()) {
            throw new IllegalArgumentException("등록이 하나도 없습니다.");
        }
        if (!effectiveDate.isAfter(EARLIEST)) {
            throw new IllegalArgumentException("변경 묶음의 적용일은 " + EARLIEST.plusDays(1) + " 부터 받습니다: " + effectiveDate
                    + ". 적용일을 확인하세요.");
        }
        List<Attempt> attempts = new ArrayList<>();
        for (Submission submission : submissions) {
            requireAcceptable(submission.pack(), submission.inputSourceId(), effectiveDate, receivedAt);
            if (submission.content().length > maxFileBytes) {
                throw new IllegalArgumentException("등록의 묶음이 너무 큽니다: " + submission.content().length + "바이트.");
            }
            attempts.add(new Attempt(submission.pack().packId(), submission.inputSourceId(), null, effectiveDate,
                    receivedAt.truncatedTo(java.time.temporal.ChronoUnit.MICROS), LinkHash.sha256Hex(submission.content()),
                    EditionKind.PARTIAL));
        }
        try {
            return transaction.execute(status -> {
                List<IngestResult> results = new ArrayList<>();
                for (int i = 0; i < submissions.size(); i++) {
                    Submission submission = submissions.get(i);
                    IngestResult result;
                    try {
                        result = decide(submission.pack(), attempts.get(i), submission.content(), submission.ends());
                    }
                    catch (TableFileRejectedException e) {
                        result = new IngestResult(IngestOutcome.REJECTED, null, e.code(), e.detail(), null);
                    }
                    if (result.outcome() != IngestOutcome.ACCEPTED) {
                        throw new NotAcceptedException(i, result);
                    }
                    results.add(result);
                }
                return results;
            });
        }
        catch (NotAcceptedException e) {
            throw e;
        }
        catch (RuntimeException e) {
            throw new IngestFailedException("등록을 저장하지 못했습니다. 이 요청에서 넣은 것은 남지 않았습니다. 까닭: " + e.getMessage(),
                    e);
        }
    }

    /**
     * 파일 하나를 넣지 않고 돌려 본다 (카드 C-17, D2 AD-440). 지금 넣으면 어떻게 되는가를 답한다.
     *
     * <p>{@link #ingest} 와 같은 차례로 가린다: 크기, 바로 앞 판과 내용이 같은가, 적용일과 받은 때의 차례, 파일을 읽고
     * 매핑을 돌려 세운 계획. 그 결과(받아들일 항목, 알림, 바뀐 항목, 거부하는 이유의 코드와 값)는 같은 상태에서 실제로
     * 넣었을 때의 것과 같다. **아무것도 쓰지 않는다**: 판, 원본, 항목, 투입 기록, core 의 개체·관계·속성 값이 남지 않는다.
     * 한 시점의 것으로 읽는다 (읽기 전용, REPEATABLE READ). 같은 입력 자료의 다른 투입을 기다리게 하지 않는다:
     * 돌려 본 뒤에 다른 판이 들어오면 실제로 넣은 결과는 달라질 수 있다.
     *
     * <p><b>가리지 못하는 것</b>: 계획까지만 세우므로, 저장하다가만 나는 실패 ({@link #ingest} 의
     * {@link IngestFailedException}: 계획은 통과했는데 저장소가 받지 않는 경우) 는 알 수 없다. 그때 돌려 보기는
     * 받아들인다고 답한다.
     *
     * @param receivedAt 지금 넣는다면 받은 때. 밖에서 받아 넘긴다. 앞 판의 받은 때와 견주는 데만 쓴다
     * @throws IllegalArgumentException 그 입력 자료의 매핑이 Pack 에 없거나 적용일이나 받은 때가 받는 범위 밖일 때
     */
    public IngestPreview preview(PackDefinition pack, String inputSourceId, byte[] content, LocalDate effectiveDate,
            Instant receivedAt) {
        Objects.requireNonNull(pack, "Pack 의 정의는 반드시 있어야 합니다");
        Objects.requireNonNull(inputSourceId, "입력 자료의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(content, "파일의 내용은 반드시 있어야 합니다");
        Objects.requireNonNull(effectiveDate, "적용일은 반드시 있어야 합니다");
        Objects.requireNonNull(receivedAt, "받은 때는 반드시 있어야 합니다");
        requireAcceptable(pack, inputSourceId, effectiveDate, receivedAt);
        if (content.length > maxFileBytes) {
            return new IngestPreview(IngestOutcome.REJECTED, null, null, "FILE_TOO_LARGE", Integer.toString(content.length),
                    null);
        }
        Instant received = receivedAt.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        String contentHash = LinkHash.sha256Hex(content);
        // 파일이 틀려 거부할 때도 무엇과 견줬는지 알리려고 앞 판을 밖에 둔다.
        String[] previousId = new String[1];
        try {
            return snapshot.execute(status -> {
                List<Edition> latest = latestEdition(pack.packId(), inputSourceId);
                int editionNo = 1;
                List<EditionPlan.PreviousItem> previousItems = null;
                if (!latest.isEmpty()) {
                    Edition previous = latest.get(0);
                    previousId[0] = previous.id();
                    // 돌려 보기는 전체 판으로 돌려 본다. 앞 판이 같은 바이트의 변경 묶음이면 내용이 같은 것이 아니다.
                    if (previous.kind() == EditionKind.FULL && previous.contentHash().equals(contentHash)
                            && !holdsReleased(pack.packId(), previous.id())) {
                        return new IngestPreview(IngestOutcome.UNCHANGED, null, previous.id(), null, null, null);
                    }
                    if (!effectiveDate.isAfter(previous.effectiveDate())) {
                        return new IngestPreview(IngestOutcome.REJECTED, null, previous.id(),
                                "EFFECTIVE_DATE_NOT_AFTER_PREVIOUS", previous.effectiveDate().toString(), null);
                    }
                    if (received.isBefore(previous.receivedAt())) {
                        return new IngestPreview(IngestOutcome.REJECTED, null, previous.id(), "RECEIVED_BEFORE_PREVIOUS",
                                previous.receivedAt().toString(), null);
                    }
                    editionNo = previous.editionNo() + 1;
                    previousItems = EditionRecords.previousItems(jdbc, previous.id());
                }
                // 계획까지만 세운다. 적용하지 않는다.
                // 돌려 보기도 남긴 판정대로 가린다: 돌려 본 결과가 실제로 넣은 결과와 같다 (카드 C-29).
                EditionPlan plan = executor.plan(pack, inputSourceId, content, editionNo, effectiveDate, previousItems,
                        EditionKind.FULL, false, QuarantineRules.active(jdbc, pack.packId(), inputSourceId),
                        RegisteredRelations.load(jdbc, pack.packId()));
                return new IngestPreview(IngestOutcome.ACCEPTED, editionNo, previousId[0], null, null, plan.outcome);
            });
        }
        catch (TableFileRejectedException e) {
            return new IngestPreview(IngestOutcome.REJECTED, null, previousId[0], e.code(), e.detail(), null);
        }
    }

    /** 넣을 수 있는 값인가. 넣기와 돌려 보기가 같은 것을 가린다. 저장소가 담지 못하는 값은 여기서 막는다. */
    private static void requireAcceptable(PackDefinition pack, String inputSourceId, LocalDate effectiveDate,
            Instant receivedAt) {
        if (pack.mappings().stream().noneMatch(m -> m.inputSourceId().equals(inputSourceId))) {
            throw new IllegalArgumentException("Pack " + pack.packId() + " 에 입력 자료 " + inputSourceId
                    + " 의 매핑이 없습니다. 입력 자료의 식별자를 확인하세요.");
        }
        if (effectiveDate.isBefore(EARLIEST) || effectiveDate.isAfter(LATEST)) {
            throw new IllegalArgumentException(
                    "적용일은 0001-01-01 부터 9999-12-31 까지만 받습니다: " + effectiveDate + ". 적용일을 확인하세요.");
        }
        // 날짜로 바꾸지 않고 초로 견준다. 아주 이르거나 늦은 시각은 날짜로 바꾸는 것부터 실패한다.
        if (receivedAt.isBefore(EARLIEST.atStartOfDay(ZoneOffset.UTC).toInstant())
                || !receivedAt.isBefore(LATEST.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant())) {
            throw new IllegalArgumentException("받은 때는 0001 년부터 9999 년까지만 받습니다: " + receivedAt + ".");
        }
    }

    /**
     * 그 판의 항목이 넣어 둔 것 가운데, 등록이 끝냈지만 파일에 맡긴 관계가 있는가 (카드 C-33). 있으면 같은 내용의 파일도
     * 계획을 세운다: 그 관계를 적은 줄이 새로 들어간다. 다시 들어간 뒤에는 그 판의 항목에 그 관계가 없으므로 그 다음부터는
     * 같은 내용이면 판을 만들지 않는다. 맡긴 것이 하나도 없으면 판의 항목을 읽지 않는다.
     */
    private boolean holdsReleased(String packId, String previousEditionId) {
        java.util.TreeSet<String> released = RegisteredRelations.load(jdbc, packId).released();
        if (released.isEmpty()) {
            return false;
        }
        for (EditionPlan.PreviousItem item : EditionRecords.previousItems(jdbc, previousEditionId)) {
            for (EditionPlan.OutputDetail output : item.outputs()) {
                if (output.kind() == ItemOutput.Kind.RELATION && released.contains(output.objectId())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 하나씩 등록하는 입력 자료 (개체, 관계)의 변경 묶음인가 (카드 C-35, D2 AD-553). 그런 판은 제 항목만 적는다: 앞 판의
     * 항목을 이어 적지 않고, 항목의 앞의 상태는 그 키의 가장 뒤의 항목에서 찾는다.
     */
    private static boolean registration(String inputSourceId, EditionKind kind) {
        return kind == EditionKind.PARTIAL
                && (DirectRegistration.isDirect(inputSourceId) || RelationRegistration.isDirectRelation(inputSourceId));
    }

    /** 그 입력 자료의 가장 뒤의 판. 없으면 비어 있다. */
    private List<Edition> latestEdition(String packId, String inputSourceId) {
        return jdbc.query("""
                select id, pack_id, input_source_id, edition_no, effective_date, content_hash, file_name, received_at,
                       kind
                  from edition
                 where pack_id = ? and input_source_id = ?
                 order by edition_no desc
                 limit 1
                """, EditionRecords.EDITION, packId, inputSourceId);
    }

    /** 거부를 따로 여는 트랜잭션으로 투입 기록에 남긴다. 기록하지 못하면 무엇을 거부하려 했는지 담아 알린다. */
    private IngestResult recordRejection(Attempt attempt, String reasonCode, String reasonDetail) {
        try {
            return transaction.execute(status -> reject(attempt, reasonCode, reasonDetail));
        }
        catch (RuntimeException e) {
            throw new IngestFailedException("입력 자료 " + attempt.inputSourceId() + " 의 투입을 거부했지만 (이유의 코드 "
                    + reasonCode + ") 투입 기록에 남기지 못했습니다. 데이터베이스의 상태를 확인한 뒤 다시 넣으세요.", e);
        }
    }

    /** 트랜잭션 안에서: 앞 판을 보고 받을지 정하고, 받으면 모두 저장한다. */
    private IngestResult decide(PackDefinition pack, Attempt attempt, byte[] content) {
        return decide(pack, attempt, content, List.of());
    }

    /**
     * @param ends 관계의 등록이 지금 끝낼 관계 (카드 C-27). 그 밖의 투입에서는 비어 있다
     */
    private IngestResult decide(PackDefinition pack, Attempt attempt, byte[] content, List<RelationRegistration.Ended> ends) {
        // 같은 입력 자료의 투입이 겹치면 판 번호가 엇갈린다. 트랜잭션이 끝날 때까지 이 입력 자료를 잡아 둔다.
        jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {
        }, LinkOrder.join(List.of(attempt.packId(), attempt.inputSourceId())));
        List<Edition> latest = latestEdition(attempt.packId(), attempt.inputSourceId());
        int editionNo = 1;
        List<EditionPlan.PreviousItem> previousItems = null;
        boolean partial = attempt.kind() == EditionKind.PARTIAL;
        Edition before = null;
        if (!latest.isEmpty()) {
            Edition previous = latest.get(0);
            before = previous;
            // 관계의 등록은 내용이 앞의 등록과 같아도 계획을 세워 본다 (카드 C-27): 같은 관계를 다시 등록하면 앞의 것을 끝내고
            // 새로 넣고, 그 사이 다른 등록이 그 관계를 끝냈으면 새로 넣는다. 바뀌는 것이 없으면 계획이 그렇게 답한다.
            if (previous.kind() == attempt.kind() && previous.contentHash().equals(attempt.contentHash())
                    && !RelationRegistration.isDirectRelation(attempt.inputSourceId())
                    // 파일에 맡긴 관계가 앞 판의 것이면 같은 내용이어도 계획을 세운다 (카드 C-33): 그 관계를 다시 넣어야 한다.
                    && !holdsReleased(attempt.packId(), previous.id())) {
                // 내용이 바로 앞 판과 같으면 적용일이 달라도 판을 만들지 않는다 (D2 AD-155). 종류도 같아야 한다:
                // 같은 바이트라도 전체 판과 변경 묶음은 뜻이 다르다 (전체 판은 담기지 않은 행을 지운다). 종류가 다르면
                // 계획을 세워 본다.
                record(attempt, IngestOutcome.UNCHANGED, previous.id(), null, null);
                return new IngestResult(IngestOutcome.UNCHANGED, previous.id(), null, null, null);
            }
            if (partial && attempt.effectiveDate().isBefore(previous.effectiveDate())) {
                // 변경 묶음의 적용일은 바로 앞 판과 같아도 된다. 앞설 수는 없다 (D2 AD-494).
                return reject(attempt, "EFFECTIVE_DATE_BEFORE_PREVIOUS", previous.effectiveDate().toString());
            }
            if (!partial && !attempt.effectiveDate().isAfter(previous.effectiveDate())) {
                // 적용일은 바로 앞 판보다 하루 이상 뒤여야 한다 (D2 AD-149).
                return reject(attempt, "EFFECTIVE_DATE_NOT_AFTER_PREVIOUS", previous.effectiveDate().toString());
            }
            if (attempt.receivedAt().isBefore(previous.receivedAt())) {
                // 받은 때가 앞 판보다 이르면 변동을 처리하는 차례가 뒤집힌다. 받은 때는 부르는 쪽이 넘기므로 생길 수 있다
                // (D2 AD-208). 두 값 모두 마이크로초로 잘린 것이다.
                return reject(attempt, "RECEIVED_BEFORE_PREVIOUS", previous.receivedAt().toString());
            }
            editionNo = previous.editionNo() + 1;
            // 등록의 판은 앞 판의 항목을 통째로 읽지 않는다: 묶음의 키로 찾는다 (아래, 카드 C-35).
            previousItems = registration(attempt.inputSourceId(), attempt.kind()) ? null
                    : EditionRecords.previousItems(jdbc, previous.id());
        }
        String editionId = LinkOrder
            .join(List.of(attempt.packId(), attempt.inputSourceId(), Integer.toString(editionNo)));
        // 계획: 앞 판과 견줘 이을 것, 끝낼 것, 새로 넣을 것을 가린다. 파일이 틀렸거나 끝낼 수 없는 것이 있으면 예외가 나간다.
        // 승인한 행을 넣는 계획은 점수를 매기지 않는다: 남긴 판정도 보지 않는다.
        // 직접 등록한 관계와 등록이 끝낸 관계의 기록을 함께 본다 (카드 C-27): 등록이 끝낸 것을 파일의 판이 되살리거나 다시
        // 끝내지 않고, 직접 등록한 것과 같은 관계는 넣지 않는다.
        RegisteredRelations.View registered = RegisteredRelations.load(jdbc, attempt.packId());
        registered.endNow().putAll(RelationRegistration.endNow(ends));
        EditionPlan plan = executor.plan(pack, attempt.inputSourceId(), content, editionNo, attempt.effectiveDate(),
                previousItems, attempt.kind(), attempt.releaseOf() != null, attempt.releaseOf() != null ? java.util.Map.of()
                        : QuarantineRules.active(jdbc, attempt.packId(), attempt.inputSourceId()),
                registered, registration(attempt.inputSourceId(), attempt.kind())
                        ? keys -> EditionRecords.latestItems(jdbc, attempt.packId(), attempt.inputSourceId(), keys) : null);
        if (partial && plan.outcome.changes().isEmpty() && plan.outcome.quarantined().isEmpty()) {
            // 바꾸는 것이 하나도 없는 변경 묶음은 판을 만들지 않는다: 같은 묶음을 두 번 넣은 결과가 한 번 넣은 것과 같다.
            // 저장소에 쓸 것이 있으면 그 항목이 만든 것이 달라져 변동이 있다: 변동이 없으면 쓸 것도 없다.
            if (before == null) {
                // 가리킬 앞 판이 없다. 아무것도 넣지 않는 첫 묶음은 받지 않는다.
                // 건너뛴 행 때문이면 그 수와 처음 건너뛴 행을 값으로 알린다 (알림은 판이 없어 저장하지 않는다).
                List<IngestNotice> skipped = plan.outcome.notices()
                    .stream()
                    .filter(notice -> "SKIPPED_ROW".equals(notice.kind()))
                    .toList();
                return reject(attempt, "NOTHING_TO_CHANGE", skipped.isEmpty() ? null
                        : "skipped=" + skipped.size() + "; first=" + skipped.get(0).rowNo() + ":" + skipped.get(0).code());
            }
            if (attempt.releaseOf() == null) {
                // 판이 되지 않아도 이 묶음은 담긴 행을 다시 판단했다 (지금의 자료와 같았다): 다시 판단한 키의 기다리던
                // 격리를 닫는다. 판이 되는 묶음과 같은 키다: 닫히는가가 같은 묶음의 다른 행이 바뀌었는가에 달려 있지
                // 않다. 닫은 판의 자리에는 지금의 마지막 판을 적는다 (새 판이 없다). 건너뛴 행의 키는 어느 쪽에서도 닫지
                // 않는다: 그 행은 판단되지 않았다.
                closePending(attempt, before.id(), plan.judgedItemKeys);
            }
            record(attempt, IngestOutcome.UNCHANGED, before.id(), null, null);
            // 건너뛴 행의 알림은 판이 없어 저장하지 않는다. 결과로만 돌려준다.
            return new IngestResult(IngestOutcome.UNCHANGED, before.id(), null, null, plan.outcome);
        }
        // 적용: 이 트랜잭션에 함께 든다. 저장소가 받지 않으면 예외가 나가고 모두 되돌려진다.
        executor.apply(plan, attempt.inputSourceId(), editionNo, attempt.receivedAt());
        store(attempt, editionId, editionNo, content, plan);
        if (RelationRegistration.isDirectRelation(attempt.inputSourceId())) {
            // 등록한 관계와 끝낸 관계를 적어 둔다: 뒤의 판의 계획이 본다.
            RegisteredRelations.record(jdbc, attempt.packId(), editionId, plan, attempt.effectiveDate(), registered.endNow());
        }
        record(attempt, IngestOutcome.ACCEPTED, editionId, null, null);
        return new IngestResult(IngestOutcome.ACCEPTED, editionId, null, null, plan.outcome);
    }

    private void store(Attempt attempt, String editionId, int editionNo, byte[] content, EditionPlan plan) {
        MappingOutcome outcome = plan.outcome;
        jdbc.update("""
                insert into edition (id, pack_id, input_source_id, edition_no, effective_date, content_hash, content,
                                     file_name, received_at, kind)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, editionId, attempt.packId(), attempt.inputSourceId(), editionNo, attempt.effectiveDate(),
                attempt.contentHash(), content, attempt.fileName(), utc(attempt.receivedAt()), attempt.kind().name());
        List<Object[]> items = new ArrayList<>();
        List<Object[]> outputs = new ArrayList<>();
        for (EditionPlan.PlannedItem planned : plan.items) {
            IngestedItem item = planned.item();
            items.add(new Object[] { editionId, item.itemKey(), item.rowNo(), item.contentHash(),
                    item.primaryEntityId() });
            for (EditionPlan.OutputDetail output : planned.outputs()) {
                // 만든 것의 식별자는 길 수 있어 색인에 넣지 않는다. 유일은 그 해시로 지킨다 (D2 AD-187).
                outputs.add(new Object[] { editionId, item.itemKey(), output.kind().name(), output.objectId(),
                        LinkHash.sha256Hex(output.objectId().getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                        output.subject(), output.factHash(), output.validFrom(), output.validTo(), output.value() });
            }
        }
        jdbc.batchUpdate("""
                insert into edition_item (edition_id, item_key, row_no, content_hash, primary_entity_id)
                values (?, ?, ?, ?, ?)
                """, items);
        jdbc.batchUpdate("""
                insert into edition_item_output (edition_id, item_key, kind, object_id, object_hash, subject, fact_hash,
                                                 valid_from, valid_to, value)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, outputs, new int[] { java.sql.Types.VARCHAR, java.sql.Types.VARCHAR, java.sql.Types.VARCHAR,
                        java.sql.Types.VARCHAR, java.sql.Types.VARCHAR, java.sql.Types.VARCHAR, java.sql.Types.VARCHAR,
                        java.sql.Types.DATE, java.sql.Types.DATE, java.sql.Types.VARCHAR });
        // 변동 이벤트: 바뀐 항목마다 하나. 뒤 단계를 아직 하지 않았으므로 PENDING 이다 (D2 AD-154, AD-164).
        List<Object[]> events = new ArrayList<>();
        List<Object[]> targets = new ArrayList<>();
        List<Object[]> changedItems = new ArrayList<>();
        List<Object[]> changedValues = new ArrayList<>();
        for (ItemChange change : outcome.changes()) {
            String eventId = LinkOrder.join(List.of(attempt.packId(), attempt.inputSourceId(),
                    Integer.toString(editionNo), change.itemKey()));
            // 바뀐 값을 모르면 (값을 남기기 전에 들어간 판과 견줬다) 남기지 않고, 남기지 않았다고 표시한다 (D2 AD-367).
            events.add(new Object[] { eventId, editionId, change.itemKey(), change.kind().name(),
                    change.primaryEntityId(), ChangeEventStatus.PENDING.name(), change.changedValues() != null });
            if (change.changedValues() != null) {
                int seq = 0;
                for (ValueChange value : change.changedValues()) {
                    changedValues.add(new Object[] { eventId, ++seq, value.entityId(), value.attributeName(),
                            value.before(), value.after() });
                }
            }
            for (String entityId : change.targetEntityIds()) {
                targets.add(new Object[] { eventId, entityId });
            }
            for (String name : change.changedAttributes()) {
                changedItems.add(new Object[] { eventId, ChangedItems.ATTRIBUTE, name });
            }
            for (String name : change.changedRelationTypes()) {
                changedItems.add(new Object[] { eventId, ChangedItems.RELATION_TYPE, name });
            }
        }
        // 그 행에서 바뀐 것을 함께 남긴다. 남겼다는 표시가 있어야 "바뀐 것이 없다"와 "모른다"가 갈린다 (D2 AD-291).
        jdbc.batchUpdate("""
                insert into change_event (id, edition_id, item_key, change_kind, primary_entity_id, status,
                                          changed_items_recorded, changed_values_recorded)
                values (?, ?, ?, ?, ?, ?, true, ?)
                """, events);
        jdbc.batchUpdate("insert into change_target (change_event_id, entity_id) values (?, ?)", targets);
        jdbc.batchUpdate("insert into change_event_changed_item (change_event_id, item_kind, name) values (?, ?, ?)",
                changedItems);
        jdbc.batchUpdate("""
                insert into change_event_changed_value (change_event_id, seq, entity_id, attribute_name, before_value,
                                                        after_value)
                values (?, ?, ?, ?, ?, ?)
                """, changedValues, new int[] { java.sql.Types.VARCHAR, java.sql.Types.INTEGER, java.sql.Types.VARCHAR,
                        java.sql.Types.VARCHAR, java.sql.Types.VARCHAR, java.sql.Types.VARCHAR });
        // 알림의 번호는 정해진 차례(행 번호, 종류, 코드, 내용)로 1 부터 매긴다 (D2 AD-153). 결과가 이미 그 차례다.
        List<Object[]> notices = new ArrayList<>();
        int noticeNo = 0;
        for (IngestNotice notice : outcome.notices()) {
            notices.add(new Object[] { editionId, ++noticeNo, notice.kind(), notice.rowNo(), notice.code(),
                    notice.subject(), notice.detail() });
        }
        jdbc.batchUpdate("""
                insert into edition_notice (edition_id, notice_no, kind, row_no, code, subject, detail)
                values (?, ?, ?, ?, ?, ?, ?)
                """, notices);
        // 격리 (카드 C-22, D5 5절 quarantined_row). 새 판이 다시 판단한 행의, 판정을 기다리던 격리를 닫는다 (고쳐졌으면
        // 들어갔고, 그대로이면 아래에서 새로 격리된다). 전체 판은 그 입력 자료의 모든 행을 다시 판단했다: 모두 닫는다.
        // 변경 묶음은 담긴 행만 판단했다: 그 묶음이 다시 판단한 키 (받아들인 행, 다시 격리한 행, 지운 행)의 것만 닫는다.
        // 담기지 않은 행과 건너뛴 행의 것은 판정을 기다린 채로 남는다.
        // 승인한 행을 넣는 판은 닫지 않는다: 그 행은 승인이 스스로 고친다.
        if (attempt.releaseOf() == null && attempt.kind() == EditionKind.FULL) {
            jdbc.update("""
                    update quarantined_row set status = 'SUPERSEDED', closed_by_edition_id = ?
                     where pack_id = ? and input_source_id = ? and status = 'PENDING'
                    """, editionId, attempt.packId(), attempt.inputSourceId());
        }
        else if (attempt.releaseOf() == null) {
            closePending(attempt, editionId, plan.judgedItemKeys);
        }
        List<Object[]> held = new ArrayList<>();
        for (QuarantinedRow row : outcome.quarantined()) {
            held.add(new Object[] { QuarantinedRows.id(editionId, row.rowNo()), attempt.packId(), attempt.inputSourceId(),
                    editionId, row.rowNo(), row.itemKey(), row.score(), row.threshold(),
                    LinkOrder.join(row.failedAttributes()), plan.quarantinedCells.get(row.rowNo()), row.status().name(),
                    // 자동으로 처리한 줄: 어느 남긴 판정에서 왔는지와, 그 판을 받은 때 (판정한 사람은 없다. 카드 C-29).
                    row.ruleId(), row.ruleId() == null ? null : utc(attempt.receivedAt()) });
        }
        jdbc.batchUpdate("""
                insert into quarantined_row (id, pack_id, input_source_id, edition_id, row_no, item_key, score, threshold,
                                             failed_attributes, cells, status, rule_id, decided_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, held);
    }

    // ── 격리된 행의 판정 (카드 C-22) ──────────────────────────────

    /**
     * 격리된 행을 승인한다: 그 행을 변경 묶음 하나로 넣는다 (D3 6절 "품질 게이트", D2 AD-496).
     *
     * <p>적용일은 그 행이 담겨 온 판의 적용일이다 (그 뒤에 더 늦은 적용일의 변경 묶음이 들어와 있으면 그 마지막 판의
     * 적용일이다). 점수를 다시 매기지 않는다. 넣은 것과 판정의 기록이 한 트랜잭션이다:
     * 넣지 못하면 판정도 남지 않는다. 넣어도 바뀌는 것이 없으면 (앞 판이 이어 둔 그 항목과 내용이 같다) 판을 만들지 않고
     * 승인으로만 남긴다.
     *
     * @param pack 그 행의 Pack 의 지금 정의
     * @param decidedBy 판정한 사람
     * @param note 사유. 없으면 null
     * @param decidedAt 판정한 때. 밖에서 받아 넘긴다. 넣는 판의 받은 때가 된다
     * @throws QuarantineDecisionRejectedException 그런 행이 없거나, 이미 판정했거나 닫혔거나, 넣지 못할 때
     * @throws IngestFailedException 저장하다가 실패했을 때
     */
    public QuarantineDecision approve(PackDefinition pack, String quarantinedRowId, String decidedBy, String note,
            Instant decidedAt) {
        return approve(pack, quarantinedRowId, decidedBy, note, decidedAt, false);
    }

    /**
     * 위와 같고, 이 판정을 다음에도 쓰도록 남길 수 있다 (카드 C-29, D2 AD-531).
     *
     * @param remember true 이면 같은 키의 행이 지금과 같은 칸의 값으로 다시 왔을 때 사람을 기다리지 않고 그 판에 넣는다.
     *        남긴 것과 판정과 넣은 것이 한 트랜잭션이다
     */
    public QuarantineDecision approve(PackDefinition pack, String quarantinedRowId, String decidedBy, String note,
            Instant decidedAt, boolean remember) {
        Objects.requireNonNull(pack, "Pack 의 정의는 반드시 있어야 합니다");
        requireDecision(quarantinedRowId, decidedBy, note, decidedAt);
        Instant at = decidedAt.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        try {
            return transaction.execute(status -> {
                QuarantinedRowRecord row = pending(quarantinedRowId);
                if (!row.packId().equals(pack.packId())) {
                    throw new IllegalArgumentException("격리된 행 " + quarantinedRowId + " 은(는) Pack " + pack.packId()
                            + " 의 것이 아닙니다.");
                }
                if (pack.mappings().stream().noneMatch(mapping -> mapping.inputSourceId().equals(row.inputSourceId()))) {
                    throw new QuarantineDecisionRejectedException("RELEASE_REJECTED", "INPUT_SOURCE_NOT_FOUND", "입력 자료 "
                            + row.inputSourceId() + " 이(가) 지금의 Pack 에 없어 승인한 행을 넣을 수 없습니다. 반려하세요.");
                }
                String cells = jdbc.queryForObject("select cells from quarantined_row where id = ?", String.class,
                        quarantinedRowId);
                byte[] content = ReleasedRows.content(cells);
                // 적용일은 그 행이 담겨 온 판의 적용일이다. 그 뒤에 더 늦은 적용일의 변경 묶음이 들어와 있으면 (그 묶음은
                // 이 행의 격리를 닫지 않았다: 이 키를 담지 않았다) 그 마지막 판의 적용일이다: 변경 묶음은 마지막 판보다
                // 앞선 날로 들어올 수 없다.
                LocalDate effectiveDate = row.effectiveDate();
                List<Edition> latest = latestEdition(row.packId(), row.inputSourceId());
                if (!latest.isEmpty() && latest.get(0).effectiveDate().isAfter(effectiveDate)) {
                    effectiveDate = latest.get(0).effectiveDate();
                }
                if (!effectiveDate.isAfter(EARLIEST)) {
                    // 변경 묶음은 받는 범위의 첫 날에 넣을 수 없다 (그 날에는 변동을 처리할 수 없다).
                    throw new QuarantineDecisionRejectedException("RELEASE_REJECTED", "EFFECTIVE_DATE_TOO_EARLY", "적용일 "
                            + effectiveDate + " 로는 승인한 행을 넣을 수 없습니다. 고친 행을 다음 판에 담아 올리고 이 행은"
                            + " 반려하세요.");
                }
                Attempt attempt = new Attempt(row.packId(), row.inputSourceId(), null, effectiveDate, at,
                        LinkHash.sha256Hex(content), EditionKind.PARTIAL, row.editionId());
                IngestResult result;
                try {
                    result = decide(pack, attempt, content);
                }
                catch (TableFileRejectedException e) {
                    // 판 올리기의 문구 (파일을 고쳐 다시 올리라, 적용일을 뒤로 잡으라)는 승인에서 할 수 없는 일을 시킨다.
                    throw new QuarantineDecisionRejectedException("RELEASE_REJECTED", e.code(), "승인한 행을 넣지 못했습니다 ("
                            + e.code() + ("CANNOT_END".equals(e.code())
                                    ? ": 앞 판이 넣은 것을 이 행의 적용일로 끝낼 수 없습니다" : "")
                            + "). 아무것도 바뀌지 않았습니다. 이 행을 반려하고, 고친 행을 더 늦은 적용일의 다음 판에 담아"
                            + " 올리세요.");
                }
                if (result.outcome() == IngestOutcome.REJECTED) {
                    throw new QuarantineDecisionRejectedException("RELEASE_REJECTED", result.reasonCode(),
                            "RECEIVED_BEFORE_PREVIOUS".equals(result.reasonCode())
                                    ? "승인한 행을 넣지 못했습니다: 판정한 때가 그 입력 자료의 마지막 판을 받은 때보다 이릅니다"
                                            + " (서버의 시계가 뒤로 갔을 수 있습니다). 잠시 뒤 다시 판정하세요."
                                    : "승인한 행을 넣지 못했습니다 (" + result.reasonCode() + "). 고친 행을 다음 판에 담아"
                                            + " 올리고 이 행은 반려하세요.");
                }
                if (result.mapping() != null) {
                    // 그 행이 온전히 들어가지 못했으면 승인으로 남기지 않는다: 예외가 나가 넣은 것도 모두 되돌려진다.
                    // "승인해 넣었다"가 넣지 못한 것을 뜻하지 않게 한다.
                    for (IngestNotice notice : result.mapping().notices()) {
                        if ("SKIPPED_ROW".equals(notice.kind())) {
                            // 그 행을 지금은 읽지 못한다 (Pack 의 정의가 바뀌었다).
                            throw new QuarantineDecisionRejectedException("RELEASE_REJECTED", notice.code(),
                                    "승인한 행을 지금의 Pack 의 정의로는 읽을 수 없습니다 (" + notice.code() + "). 고친 행을 다음"
                                            + " 판에 담아 올리고 이 행은 반려하세요.");
                        }
                        if ("PERIOD_ADJUSTED".equals(notice.kind()) && "ALREADY_PAST".equals(notice.code())) {
                            // 그 행의 값이나 관계의 적힌 기간이 넣는 적용일보다 앞에서 끝난다: 변경 묶음은 지난 기간을 넣지
                            // 않는다. 그 값은 들어가지 않는다.
                            throw new QuarantineDecisionRejectedException("RELEASE_REJECTED", notice.code(),
                                    "승인한 행에 적힌 기간이 넣는 적용일보다 앞에서 끝나 그 값이 들어가지 못합니다"
                                            + (notice.subject() == null ? "" : " (" + notice.subject() + ")")
                                            + ". 아무것도 바뀌지 않았습니다. 이 행을 반려하고, 필요하면 고친 행을 다음 판에 담아"
                                            + " 올리세요.");
                        }
                        if ("ATTRIBUTE_CONFLICT".equals(notice.kind()) || "RELATION_CONFLICT".equals(notice.kind())) {
                            // 그 행의 값이나 관계가 이미 있는 것과 부딪혀 들어가지 못한다 (다른 입력 자료가 같은 개체의 같은
                            // 속성에 겹치는 기간의 값을 넣었다 따위).
                            throw new QuarantineDecisionRejectedException("RELEASE_REJECTED", notice.code(),
                                    "승인한 행의 값이 이미 있는 값과 부딪혀 들어가지 못합니다 (" + notice.code()
                                            + (notice.subject() == null ? "" : ": " + notice.subject())
                                            + "). 아무것도 바뀌지 않았습니다. 이 행을 반려하거나, 부딪히는 쪽을 고친 뒤에 다시"
                                            + " 승인하세요.");
                        }
                    }
                }
                jdbc.update("""
                        update quarantined_row
                           set status = 'APPROVED', decided_by = ?, decided_at = ?, note = ?, released_edition_id = ?
                         where id = ? and status = 'PENDING'
                        """, decidedBy, utc(at), note,
                        result.outcome() == IngestOutcome.ACCEPTED ? result.editionId() : null, quarantinedRowId);
                QuarantinedRowRecord decided = QuarantinedRows.require(jdbc, quarantinedRowId);
                return new QuarantineDecision(decided, result,
                        remember ? QuarantineRules.remember(jdbc, decided, cells, true, decidedBy, at) : null);
            });
        }
        catch (QuarantineDecisionRejectedException | IllegalArgumentException e) {
            throw e;
        }
        catch (RuntimeException e) {
            throw new IngestFailedException("승인한 격리된 행을 저장하지 못했습니다. 아무것도 바뀌지 않았습니다. 잠시 뒤 다시"
                    + " 판정하세요.", e);
        }
    }

    /**
     * 격리된 행을 반려한다: 넣지 않는다.
     *
     * @throws QuarantineDecisionRejectedException 그런 행이 없거나, 이미 판정했거나 닫혔을 때
     */
    public QuarantineDecision reject(String quarantinedRowId, String decidedBy, String note, Instant decidedAt) {
        return reject(quarantinedRowId, decidedBy, note, decidedAt, false);
    }

    /**
     * 위와 같고, 이 판정을 다음에도 쓰도록 남길 수 있다 (카드 C-29, D2 AD-531).
     *
     * @param remember true 이면 같은 키의 행이 지금과 같은 칸의 값으로 다시 왔을 때 사람을 기다리지 않고 넣지 않는다
     */
    public QuarantineDecision reject(String quarantinedRowId, String decidedBy, String note, Instant decidedAt,
            boolean remember) {
        requireDecision(quarantinedRowId, decidedBy, note, decidedAt);
        Instant at = decidedAt.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        return transaction.execute(status -> {
            pending(quarantinedRowId);
            jdbc.update("""
                    update quarantined_row set status = 'REJECTED', decided_by = ?, decided_at = ?, note = ?
                     where id = ? and status = 'PENDING'
                    """, decidedBy, utc(at), note, quarantinedRowId);
            QuarantinedRowRecord decided = QuarantinedRows.require(jdbc, quarantinedRowId);
            if (!remember) {
                return new QuarantineDecision(decided, null, null);
            }
            String cells = jdbc.queryForObject("select cells from quarantined_row where id = ?", String.class, quarantinedRowId);
            return new QuarantineDecision(decided, null, QuarantineRules.remember(jdbc, decided, cells, false, decidedBy, at));
        });
    }

    private static void requireDecision(String quarantinedRowId, String decidedBy, String note, Instant decidedAt) {
        Objects.requireNonNull(quarantinedRowId, "격리된 행의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(decidedAt, "판정한 때는 반드시 있어야 합니다");
        if (decidedBy == null || decidedBy.isBlank() || decidedBy.indexOf('\u0000') >= 0) {
            throw new IllegalArgumentException("판정한 사람은 반드시 있어야 합니다.");
        }
        if (note != null && note.indexOf('\u0000') >= 0) {
            throw new IllegalArgumentException("사유에 쓸 수 없는 글자(NUL)가 있습니다. 사유를 고쳐 다시 판정하세요.");
        }
        if (decidedAt.isBefore(EARLIEST.atStartOfDay(ZoneOffset.UTC).toInstant())
                || !decidedAt.isBefore(LATEST.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant())) {
            throw new IllegalArgumentException("판정한 때는 0001 년부터 9999 년까지 받습니다: " + decidedAt);
        }
    }

    /**
     * 트랜잭션 안에서: 판정을 기다리는 그 행을 잡는다. 끝날 때까지 다른 판정이 끼어들지 못한다.
     *
     * <p>잠그는 차례는 판을 넣을 때와 같다: 입력 자료를 먼저 잡고 그 다음에 행을 잡는다. 새 판의 투입은 입력 자료를 잡은
     * 채로 그 입력 자료의 기다리는 행을 닫는다: 차례가 다르면 승인과 새 판이 겹칠 때 서로를 기다리다 한쪽이 실패한다.
     * 입력 자료를 잡고 나면 새 판이 끼어들지 못하므로, 그 뒤에 읽은 상태가 판정이 끝날 때까지의 상태다.
     */
    private QuarantinedRowRecord pending(String quarantinedRowId) {
        // NUL 이 든 식별자의 행은 있을 수 없다. 저장소에 묻지 않고 없는 것으로 답한다.
        if (quarantinedRowId.indexOf('\u0000') < 0) {
            // 격리된 행의 Pack 과 입력 자료는 바뀌지 않는다: 잡지 않고 읽어도 된다.
            jdbc.query("select pack_id, input_source_id from quarantined_row where id = ?",
                    rs -> {
                        jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 0))", ignored -> {
                        }, LinkOrder.join(List.of(rs.getString("pack_id"), rs.getString("input_source_id"))));
                    }, quarantinedRowId);
        }
        List<String> locked = quarantinedRowId.indexOf('\u0000') >= 0 ? List.of()
                : jdbc.queryForList("select status from quarantined_row where id = ? for update", String.class,
                        quarantinedRowId);
        if (locked.isEmpty()) {
            throw new QuarantineDecisionRejectedException("NOT_FOUND", null, "그런 격리된 행이 없습니다. 식별자를 확인하세요.");
        }
        if (!QuarantineStatus.PENDING.name().equals(locked.get(0))) {
            throw new QuarantineDecisionRejectedException("ALREADY_DECIDED", locked.get(0), "이미 판정했거나, 그 입력 자료에 그 행을 다시"
                    + " 판단한 투입이 있어 닫힌 행입니다. 목록을 다시 읽어 확인하세요.");
        }
        return QuarantinedRows.require(jdbc, quarantinedRowId);
    }

    /** 변경 묶음이 다시 판단한 키의, 판정을 기다리던 격리를 닫는다. 키의 글자 코드 순으로 돈다. */
    private void closePending(Attempt attempt, String closedByEditionId, java.util.SortedSet<String> itemKeys) {
        List<Object[]> closed = new ArrayList<>();
        for (String itemKey : itemKeys) {
            closed.add(new Object[] { closedByEditionId, attempt.packId(), attempt.inputSourceId(), itemKey });
        }
        jdbc.batchUpdate("""
                update quarantined_row set status = 'SUPERSEDED', closed_by_edition_id = ?
                 where pack_id = ? and input_source_id = ? and status = 'PENDING' and item_key = ?
                """, closed);
    }

    private IngestResult reject(Attempt attempt, String reasonCode, String reasonDetail) {
        record(attempt, IngestOutcome.REJECTED, null, reasonCode, reasonDetail);
        return new IngestResult(IngestOutcome.REJECTED, null, reasonCode, reasonDetail, null);
    }

    private void record(Attempt attempt, IngestOutcome outcome, String editionId, String reasonCode,
            String reasonDetail) {
        jdbc.update("""
                insert into ingest_record (pack_id, input_source_id, effective_date, content_hash, file_name,
                                           received_at, outcome, edition_id, reason_code, reason_detail, kind)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, attempt.packId(), attempt.inputSourceId(), attempt.effectiveDate(), attempt.contentHash(),
                attempt.fileName(), utc(attempt.receivedAt()), outcome.name(), editionId, reasonCode, reasonDetail,
                attempt.kind().name());
    }

    static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    /**
     * 투입 하나에서 받은 것.
     *
     * @param releaseOf 승인한 격리된 행을 넣는 투입이면, 그 행이 담겨 온 판의 식별자. 아니면 null
     */
    private record Attempt(String packId, String inputSourceId, String fileName, LocalDate effectiveDate,
            Instant receivedAt, String contentHash, EditionKind kind, String releaseOf) {

        Attempt(String packId, String inputSourceId, String fileName, LocalDate effectiveDate, Instant receivedAt,
                String contentHash, EditionKind kind) {
            this(packId, inputSourceId, fileName, effectiveDate, receivedAt, contentHash, kind, null);
        }
    }
}
