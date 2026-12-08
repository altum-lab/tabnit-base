package com.altumlab.tabnit.pack;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Pack 적재: 폴더를 읽고, 검증하고, 정의를 저장소에 넣는다 (D6 9절).
 *
 * <p>적재하는 것은 정의뿐이다. 개체와 관계는 넣지 않는다 (D2 AD-45). 문제가 하나라도 있으면 아무것도 넣지 않는다.
 * 적재는 트랜잭션 하나라서 전부 되거나 전부 안 된다.
 */
public class PackLoader {

    private final JdbcTemplate jdbc;

    private final PackTables tables;

    private final TransactionTemplate transaction;

    /** 서명을 어떻게 볼지. 설치 설정에서 온다 (D6 9절 "서명"). */
    private final PackSignaturePolicy signaturePolicy;

    /** 공개 열쇠 없이 적재한다: 서명이 없는 Pack 만 받는다. */
    public PackLoader(DataSource dataSource) {
        this(dataSource, PackSignaturePolicy.none());
    }

    /**
     * @param signaturePolicy 서명을 어떻게 볼지 (믿는 공개 열쇠, 서명이 없는 Pack 을 거부하는가). 설치 설정에서 읽어 넘긴다
     */
    public PackLoader(DataSource dataSource, PackSignaturePolicy signaturePolicy) {
        Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다");
        this.signaturePolicy = Objects.requireNonNull(signaturePolicy, "서명을 어떻게 볼지는 반드시 있어야 합니다");
        this.jdbc = new JdbcTemplate(dataSource);
        this.tables = new PackTables(jdbc);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    /**
     * Pack 폴더 하나를 적재한다.
     *
     * @param packDirectory Pack 폴더. 폴더 이름이 Pack 식별자다
     * @param loadedAt 적재한 때. 밖에서 받아 넘긴다
     * @return 처음 적재했는지, 고친 것으로 바꿨는지, 같아서 그대로 뒀는지
     * @throws PackSignatureRejectedException Pack 의 서명이 맞지 않거나, 서명을 요구하는데 없을 때 (D6 9절 "서명")
     * @throws PackInvalidException Pack 이 형식에 맞지 않거나 정의가 서로 맞지 않을 때. 문제 전부를 담는다
     * @throws PackChangeRejectedException 이미 적재된 Pack 을 받을 수 없는 방식으로 고쳤을 때
     * @throws PackStorageException 저장소에 쓰지 못했을 때
     */
    public PackLoadResult load(Path packDirectory, Instant loadedAt) {
        return load(packDirectory, loadedAt, null);
    }

    /**
     * Pack 폴더 하나를 적재한다. 판이 들어온 입력 자료를 알려 주면, 그 밖의 입력 자료의 매핑은 바꾸거나 지울 수 있다
     * (D2 AD-142, AD-159).
     *
     * @param inputSourcesWithEditions 이 Pack 에서 판이 하나라도 들어온 입력 자료의 식별자. 순서를 잡는 쪽(api)이 link 에
     *        물어 넘긴다. null 이면 어느 것에 판이 있는지 모르는 것이라, 매핑을 바꾸거나 지우는 것을 모두 거부한다
     */
    public PackLoadResult load(Path packDirectory, Instant loadedAt, Collection<String> inputSourcesWithEditions) {
        return load(packDirectory, loadedAt, inputSourcesWithEditions, null);
    }

    /**
     * 위와 같고, 누가 적재했는지를 적재 이력에 남긴다 (D2 AD-458).
     *
     * @param loadedBy 누가 적재했는가. 사용자의 아이디. 모르면 (명령으로 하는 적재) null
     * @throws IllegalArgumentException 아이디가 비었거나 200자를 넘거나 저장할 수 없는 글자가 있을 때
     */
    public PackLoadResult load(Path packDirectory, Instant loadedAt, Collection<String> inputSourcesWithEditions,
            String loadedBy) {
        if (loadedBy != null && (loadedBy.isBlank() || loadedBy.codePointCount(0, loadedBy.length()) > 200
                || loadedBy.indexOf('\u0000') >= 0)) {
            throw new IllegalArgumentException("누가 적재했는지의 값이 틀렸습니다. 비어 있지 않은 200자 이하의 아이디를 넘기거나,"
                    + " 모르면 넘기지 않습니다.");
        }
        Objects.requireNonNull(packDirectory, "Pack 폴더는 반드시 있어야 합니다");
        Objects.requireNonNull(loadedAt, "적재한 때는 반드시 있어야 합니다");
        // 서명을 본 폴더와 읽는 폴더가 같은 길이게, 길을 한 번만 푼다.
        Path directory = packDirectory.toAbsolutePath().normalize();
        // 서명을 먼저 본다: 서명이 맞지 않는 Pack 은 읽지 않는다.
        boolean signatureVerified = PackSignature.require(directory, signaturePolicy);
        PackReader.Result read = PackReader.read(directory, loadedAt);
        if (!read.problems().isEmpty()) {
            throw new PackInvalidException(packDirectory.toString(), read.problems());
        }
        PackDefinition pack = read.definition();
        // 읽은 정의 파일을 묶어 둔다: 적재되면 그 적재의 것으로 보관한다 (앞의 버전으로 되돌릴 때 쓴다, D2 AD-540).
        PackArchive.Archived archive = PackArchive.of(directory);
        try {
            PackLoadResult stored = transaction.execute(status -> {
                lock(pack.packId());
                return store(pack, read.warnings(), inputSourcesWithEditions, loadedBy, null, archive).result();
            });
            return new PackLoadResult(stored.packId(), stored.outcome(), stored.warnings(), signatureVerified);
        }
        catch (DataAccessException | TransactionException e) {
            throw new PackStorageException("Pack 을 저장하지 못했습니다. Pack: " + pack.packId()
                    + ". 저장소의 상태를 확인한 뒤 다시 적재하세요. 저장된 정의는 적재 전과 같습니다.", e);
        }
    }

    /**
     * Pack 폴더를 적재하면 어떻게 될지를 본다. 아무것도 저장하지 않는다 (D6 9절 "적재의 승인", D2 AD-498).
     *
     * <p>폴더의 지문을 먼저 뜨고 (바로가기가 있거나 읽지 못하는 파일이 있으면 거부한다), 적재와 같은 것을 같은 차례로
     * 본다: 서명, 형식과 정의, 이미 적재된 것과 견준 변경. 받을 수 없는 Pack 은 적재와 같은 예외로 알린다. 본 때의 폴더의 지문을 함께 준다: 승인할 때 폴더가 그대로인지 견주는 데 쓴다.
     *
     * @param checkedAt 본 때. 밖에서 받아 넘긴다
     * @throws PackInvalidException Pack 이 틀렸거나, 보는 사이에 폴더가 바뀌었을 때
     * @throws PackChangeRejectedException 이미 적재된 Pack 을 받을 수 없는 방식으로 고쳤을 때
     */
    public PackLoadCheck check(Path packDirectory, Instant checkedAt, Collection<String> inputSourcesWithEditions) {
        Objects.requireNonNull(packDirectory, "Pack 폴더는 반드시 있어야 합니다");
        Objects.requireNonNull(checkedAt, "본 때는 반드시 있어야 합니다");
        Path directory = packDirectory.toAbsolutePath().normalize();
        Read read = read(packDirectory, directory, checkedAt);
        PackDefinition pack = read.result().definition();
        try {
            Plan plan = transaction.execute(status -> plan(pack, inputSourcesWithEditions));
            return new PackLoadCheck(pack.packId(), plan.outcome(), pack.packVersion(),
                    plan.stored() == null ? null : plan.stored().packVersion(), plan.changes().size(), read.fingerprint(),
                    read.result().warnings(), read.signatureVerified()).unmasking(plan.stored(), pack);
        }
        catch (DataAccessException | TransactionException e) {
            throw new PackStorageException("Pack " + pack.packId() + " 의 적재된 정의를 읽지 못했습니다. 저장소의 상태를 확인한 뒤"
                    + " 다시 시도하세요. 저장된 것은 그대로입니다.", e);
        }
    }

    /**
     * 승인한 적재 요청의 Pack 을 적재한다. 요청을 승인으로 바꾸는 것과 적재가 한 트랜잭션이다: 둘 다 되거나 둘 다 안 된다
     * (D6 9절 "적재의 승인", D2 AD-498).
     *
     * <p>승인한 것과 적재되는 것이 같아야 한다: 폴더의 지문이 요청한 때의 것과 다르면 받지 않는다. 올린 사람은 자기 요청을
     * 승인하지 못한다. 적재 이력에는 올린 사람이 적재한 사람으로, 승인한 사람이 승인한 사람으로 남는다.
     *
     * @param requestSeq 그 Pack 의 요청의 차례. Pack 은 폴더의 Pack 이다 (폴더의 이름이 Pack 의 식별자다)
     * @param approvedBy 승인한 사람
     * @param approvedAt 승인한 때이자 적재한 때. 밖에서 받아 넘긴다
     * @throws PackLoadRequestRejectedException 그런 요청이 없거나, 이미 판정했거나, 올린 사람이 승인하려 했거나, 요청한 뒤에
     *         폴더가 바뀌었을 때. 요청은 그대로다
     * @throws PackInvalidException Pack 이 틀렸을 때. 요청은 그대로다
     * @throws PackChangeRejectedException 요청한 뒤의 일 (판이 들어옴 따위)로 그 변경을 받을 수 없게 됐을 때. 요청은 그대로다
     */
    public PackLoadResult loadApproved(Path packDirectory, Instant approvedAt, Collection<String> inputSourcesWithEditions,
            int requestSeq, String approvedBy) {
        Objects.requireNonNull(packDirectory, "Pack 폴더는 반드시 있어야 합니다");
        Objects.requireNonNull(approvedAt, "승인한 때는 반드시 있어야 합니다");
        PackLoadRequests.requireActor(approvedBy);
        Path directory = packDirectory.toAbsolutePath().normalize();
        // 폴더의 이름이 Pack 의 식별자다. 틀린 Pack 을 읽기 전에 요청과 폴더의 지문을 먼저 본다: 요청한 뒤에 폴더를 고쳐
        // 틀리게 된 것은 "폴더가 바뀌었다"로 알린다.
        String folderName = directory.getFileName() == null ? "" : directory.getFileName().toString();
        try {
            PackLoadRequest asked = PackLoadRequests.requirePending(PackLoadRequests.read(jdbc, folderName, requestSeq, false),
                    folderName, requestSeq);
            requireOtherPerson(asked, approvedBy);
            if (java.nio.file.Files.isDirectory(directory)
                    && !fingerprintOf(folderName, requestSeq).equals(PackFingerprint.of(directory))) {
                throw folderChanged(folderName, requestSeq);
            }
        }
        catch (DataAccessException e) {
            throw new PackStorageException("Pack " + folderName + " 의 적재 요청을 읽지 못했습니다. 저장소의 상태를 확인한 뒤 다시"
                    + " 시도하세요. 요청과 저장된 정의는 그대로입니다.", e);
        }
        Read read = read(packDirectory, directory, approvedAt);
        PackDefinition pack = read.result().definition();
        PackArchive.Archived archive = PackArchive.of(directory);
        try {
            PackLoadResult stored = transaction.execute(status -> {
                lock(pack.packId());
                // 잠근 뒤에 다시 본다: 그 사이에 다른 사람이 판정했을 수 있다.
                PackLoadRequest request = PackLoadRequests
                    .requirePending(PackLoadRequests.read(jdbc, pack.packId(), requestSeq, true), pack.packId(), requestSeq);
                requireOtherPerson(request, approvedBy);
                if (!read.fingerprint().equals(fingerprintOf(pack.packId(), requestSeq))) {
                    throw folderChanged(pack.packId(), requestSeq);
                }
                if (request.rollbackToSeq() != null) {
                    throw new IllegalArgumentException("되돌리기의 요청은 폴더의 적재로 승인하지 않습니다. 요청: " + requestSeq + ".");
                }
                Stored done = store(pack, read.result().warnings(), inputSourcesWithEditions, request.requestedBy(),
                        approvedBy, archive);
                jdbc.update("""
                        update pack_load_request set status = 'APPROVED', decided_at = ?, decided_by = ?, load_seq = ?
                         where pack_id = ? and seq = ?
                        """, java.sql.Timestamp.from(approvedAt), approvedBy, done.loadSeq(), pack.packId(), requestSeq);
                return done.result();
            });
            return new PackLoadResult(stored.packId(), stored.outcome(), stored.warnings(), read.signatureVerified());
        }
        catch (DataAccessException | TransactionException e) {
            throw new PackStorageException("Pack 을 저장하지 못했습니다. Pack: " + pack.packId()
                    + ". 저장소의 상태를 확인한 뒤 다시 승인하세요. 요청과 저장된 정의는 승인 전과 같습니다.", e);
        }
    }

    // ── 앞의 버전으로 되돌리기 (카드 B-36, D6 9절 "앞의 버전으로 되돌리기", D2 AD-540) ───────────────

    /**
     * 앞의 적재로 되돌린다. 그 적재의 보관한 정의 파일을 다시 읽어 넣는다: 서버의 Pack 폴더를 보지 않는다. 적재된 Pack 의
     * 버전은 그 적재의 버전이 되고, 적재 이력에 되돌리기로 남는다 (무엇이 바뀌었는지와 함께).
     *
     * <p>고친 Pack 을 다시 적재할 때와 같은 규칙으로 받는다: 되돌리면 개체 유형이나 관계 유형이나 속성이 없어지거나, 판이
     * 들어온 입력 자료의 매핑이 바뀌는 되돌리기는 받지 않는다. 서명은 다시 보지 않는다: 보관한 것은 적재할 때 받은 것이다.
     *
     * @param toSeq 되돌릴 적재의 차례 (적재 이력의 seq)
     * @param rolledBackAt 되돌린 때. 밖에서 받아 넘긴다
     * @param loadedBy 누가 되돌렸는가. 모르면 null
     * @throws PackChangeRejectedException 그 Pack 이 적재되어 있지 않거나, 그런 적재가 없거나, 보관한 것이 없거나, 지금
     *         적재된 것과 같거나, 받을 수 없는 변경일 때. 저장된 것은 그대로다
     * @throws PackInvalidException 보관한 정의를 지금의 제품이 읽지 못할 때
     */
    public PackLoadResult rollback(String packId, int toSeq, Instant rolledBackAt, Collection<String> inputSourcesWithEditions,
            String loadedBy) {
        if (loadedBy != null && (loadedBy.isBlank() || loadedBy.codePointCount(0, loadedBy.length()) > 200
                || loadedBy.indexOf('\u0000') >= 0)) {
            throw new IllegalArgumentException("누가 되돌렸는지의 값이 틀렸습니다. 비어 있지 않은 200자 이하의 아이디를 넘기거나,"
                    + " 모르면 넘기지 않습니다.");
        }
        Archived archived = archived(packId, toSeq, rolledBackAt);
        try {
            return transaction.execute(status -> {
                lock(packId);
                return storeRollback(archived, toSeq, inputSourcesWithEditions, loadedBy, null).result();
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new PackStorageException("Pack " + packId + " 을 되돌리지 못했습니다. 저장소의 상태를 확인한 뒤 다시 시도하세요."
                    + " 저장된 정의는 되돌리기 전과 같습니다.", e);
        }
    }

    /**
     * 앞의 적재로 되돌리면 어떻게 될지를 본다. 아무것도 저장하지 않는다. 되돌리기의 요청에 쓴다: 지문은 보관한 묶음의
     * 해시다.
     *
     * @throws PackChangeRejectedException {@link #rollback} 과 같다
     */
    public PackLoadCheck checkRollback(String packId, int toSeq, Instant checkedAt, Collection<String> inputSourcesWithEditions) {
        Archived archived = archived(packId, toSeq, checkedAt);
        try {
            return transaction.execute(status -> {
                PackDefinition stored = planRollback(archived, toSeq, inputSourcesWithEditions);
                return new PackLoadCheck(packId, PackLoadResult.Outcome.ROLLED_BACK, archived.definition().packVersion(),
                        stored.packVersion(), PackItems.diff(stored, archived.definition()).size(), archived.archive().hash(),
                        archived.warnings(), false, toSeq).unmasking(stored, archived.definition());
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new PackStorageException("Pack " + packId + " 의 적재된 정의를 읽지 못했습니다. 저장소의 상태를 확인한 뒤"
                    + " 다시 시도하세요. 저장된 것은 그대로입니다.", e);
        }
    }

    /**
     * 승인한 되돌리기의 요청대로 되돌린다. 요청을 승인으로 바꾸는 것과 되돌리기가 한 트랜잭션이다. 올린 사람은 자기 요청을
     * 승인하지 못한다. 적재 이력에는 올린 사람이 되돌린 사람으로, 승인한 사람이 승인한 사람으로 남는다.
     *
     * @throws PackLoadRequestRejectedException 그런 요청이 없거나, 이미 판정했거나, 올린 사람이 승인하려 했거나, 요청한 뒤에
     *         다른 적재가 들어와 지금의 정의가 요청한 때와 다를 때 (FOLDER_CHANGED 의 갈래로 알린다). 요청은 그대로다
     * @throws PackChangeRejectedException 요청한 뒤의 일로 그 되돌리기를 받을 수 없게 됐을 때. 요청은 그대로다
     */
    public PackLoadResult rollbackApproved(String packId, Instant approvedAt, Collection<String> inputSourcesWithEditions,
            int requestSeq, String approvedBy) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(approvedAt, "승인한 때는 반드시 있어야 합니다");
        PackLoadRequests.requireActor(approvedBy);
        PackLoadRequest asked;
        try {
            asked = PackLoadRequests.requirePending(PackLoadRequests.read(jdbc, packId, requestSeq, false), packId, requestSeq);
        }
        catch (DataAccessException e) {
            throw new PackStorageException("Pack " + packId + " 의 적재 요청을 읽지 못했습니다. 저장소의 상태를 확인한 뒤 다시"
                    + " 시도하세요. 요청과 저장된 정의는 그대로입니다.", e);
        }
        requireOtherPerson(asked, approvedBy);
        if (asked.rollbackToSeq() == null) {
            throw new IllegalArgumentException("되돌리기의 요청이 아닙니다. 요청: " + requestSeq + ".");
        }
        int toSeq = asked.rollbackToSeq();
        Archived archived = archived(packId, toSeq, approvedAt);
        try {
            return transaction.execute(status -> {
                lock(packId);
                // 잠근 뒤에 다시 본다: 그 사이에 다른 사람이 판정했을 수 있다.
                PackLoadRequest request = PackLoadRequests.requirePending(PackLoadRequests.read(jdbc, packId, requestSeq, true),
                        packId, requestSeq);
                requireOtherPerson(request, approvedBy);
                // 승인한 것과 되돌려지는 것이 같아야 한다: 요청한 뒤에 다른 적재가 들어와 지금의 정의가 요청한 때와 다르면
                // (지금의 버전, 바뀔 줄 수) 받지 않는다. 폴더의 요청이 폴더의 지문을 견주는 것과 같다.
                PackDefinition now = tables.read(packId).orElse(null);
                if (now == null || !now.packVersion().equals(request.previousVersion())
                        || PackItems.diff(now, archived.definition()).size() != request.changeCount()) {
                    throw new PackLoadRequestRejectedException(PackLoadRequestRejectedException.Reason.FOLDER_CHANGED,
                            "Pack " + packId + " 의 정의가 되돌리기를 요청한 때와 다릅니다: 요청한 때 적재된 버전은 "
                                    + request.previousVersion() + " 이고 지금은 " + (now == null ? "없습니다" : now.packVersion())
                                    + " 입니다. 승인한 것과 되돌려지는 것이 같아야 하므로 승인을 받지 않습니다. 요청 " + requestSeq
                                    + " 을 반려하고 지금의 정의에서 다시 요청하세요.");
                }
                Stored done = storeRollback(archived, toSeq, inputSourcesWithEditions, request.requestedBy(), approvedBy);
                jdbc.update("""
                        update pack_load_request set status = 'APPROVED', decided_at = ?, decided_by = ?, load_seq = ?
                         where pack_id = ? and seq = ?
                        """, java.sql.Timestamp.from(approvedAt), approvedBy, done.loadSeq(), packId, requestSeq);
                return done.result();
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new PackStorageException("Pack " + packId + " 을 되돌리지 못했습니다. 저장소의 상태를 확인한 뒤 다시 승인하세요."
                    + " 요청과 저장된 정의는 승인 전과 같습니다.", e);
        }
    }

    /** 보관한 묶음과 그것을 다시 읽은 정의. */
    private record Archived(PackArchive.Archived archive, PackDefinition definition, List<PackWarning> warnings) {
    }

    /** 그 적재의 보관한 묶음을 풀어 다시 읽는다. 저장소를 고치지 않는다. */
    private Archived archived(String packId, int toSeq, Instant readAt) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(readAt, "되돌린 때는 반드시 있어야 합니다");
        if (toSeq < 1) {
            throw new IllegalArgumentException("되돌릴 적재의 차례는 1 이상이어야 합니다. 받은 값: " + toSeq + ".");
        }
        PackArchive.Archived archive;
        try {
            if (tables.read(packId).isEmpty()) {
                throw new PackChangeRejectedException(packId,
                        List.of("Pack " + packId + " 이(가) 적재되어 있지 않습니다. 되돌릴 것이 없습니다. Pack 의 식별자를 확인하세요."));
            }
            if (!tables.loadExists(packId, toSeq)) {
                throw new PackChangeRejectedException(packId, List.of("Pack " + packId + " 의 적재 이력에 그런 적재가 없습니다: "
                        + toSeq + ". 적재 이력의 차례를 확인하세요."));
            }
            archive = tables.archive(packId, toSeq)
                .orElseThrow(() -> new PackChangeRejectedException(packId, List.of("그 적재 (" + toSeq + ")의 정의 파일을 보관한"
                        + " 것이 없어 되돌릴 수 없습니다. 보관을 시작하기 전의 적재이거나, 적재할 때 정의 파일이 너무 컸거나 보관하려고 읽지 못했습니다. 그 버전의"
                        + " Pack 을 다시 적재하려면 버전을 올려 폴더로 적재하세요.")));
        }
        catch (DataAccessException e) {
            throw new PackStorageException("Pack " + packId + " 의 보관한 정의를 읽지 못했습니다. 저장소의 상태를 확인한 뒤 다시"
                    + " 시도하세요. 저장된 것은 그대로입니다.", e);
        }
        Path directory = PackArchive.extract(archive.content(), packId);
        try {
            PackReader.Result result = PackReader.read(directory, readAt);
            if (!result.problems().isEmpty()) {
                // 보관할 때는 읽혔던 정의다. 지금의 제품이 읽지 못한다 (형식이 달라졌다). 임시 폴더의 경로는 내보내지 않는다.
                List<PackProblem> problems = new ArrayList<>();
                for (PackProblem problem : result.problems()) {
                    problems.add(new PackProblem(hidden(problem.file(), directory), hidden(problem.item(), directory),
                            hidden(problem.message(), directory)));
                }
                throw new PackInvalidException("(보관한 Pack " + packId + " 의 " + toSeq + "번째 적재)", problems);
            }
            return new Archived(archive, result.definition(), result.warnings());
        }
        finally {
            PackArchive.delete(directory);
        }
    }

    static String hidden(String text, Path directory) {
        if (text == null) {
            return null;
        }
        String shown = text;
        for (Path path : new Path[] { directory, directory.getParent() }) {
            for (String form : new String[] { path.toUri().toString(), path.toUri().toASCIIString(), path.toString() }) {
                shown = shown.replace(form, "(보관한 Pack)");
            }
        }
        return shown;
    }

    /** 되돌릴 수 있는지를 본다. 지금 적재된 정의를 돌려준다. 받을 수 없으면 던진다. 저장하지 않는다. */
    private PackDefinition planRollback(Archived archived, int toSeq, Collection<String> inputSourcesWithEditions) {
        PackDefinition old = archived.definition();
        PackDefinition stored = tables.read(old.packId())
            .orElseThrow(() -> new PackChangeRejectedException(old.packId(),
                    List.of("Pack " + old.packId() + " 이(가) 적재되어 있지 않습니다. 되돌릴 것이 없습니다.")));
        if (stored.sameContentAs(old) && PackVersion.compare(old.packVersion(), stored.packVersion()) == 0) {
            throw new PackChangeRejectedException(old.packId(), List.of("그 적재 (" + toSeq + ", 버전 " + old.packVersion()
                    + ")의 정의는 지금 적재된 것과 같습니다. 되돌릴 것이 없습니다."));
        }
        if (!stored.sameContentAs(old)) {
            List<String> reasons = rejectedChanges(stored, old, inputSourcesWithEditions);
            if (!reasons.isEmpty()) {
                List<String> told = new ArrayList<>();
                told.add("그 적재 (" + toSeq + ", 버전 " + old.packVersion() + ")로 되돌리면 지금의 정의에서 아래의 것이 바뀝니다."
                        + " 고친 Pack 을 다시 적재할 때와 같은 규칙으로, 이 변경은 받지 않습니다.");
                told.addAll(reasons);
                throw new PackChangeRejectedException(old.packId(), told);
            }
        }
        return stored;
    }

    /** 부르는 쪽이 그 Pack 을 잠근 트랜잭션 안에서 부른다. */
    private Stored storeRollback(Archived archived, int toSeq, Collection<String> inputSourcesWithEditions, String loadedBy,
            String approvedBy) {
        PackDefinition old = archived.definition();
        PackDefinition stored = planRollback(archived, toSeq, inputSourcesWithEditions);
        tables.delete(old.packId());
        tables.insert(old);
        int loadSeq = tables.insertLoad(old, PackLoadResult.Outcome.ROLLED_BACK, stored.packVersion(), loadedBy, approvedBy,
                PackItems.diff(stored, old), toSeq);
        // 되돌린 적재도 보관한다: 그 적재로 다시 되돌릴 수 있다.
        tables.insertArchive(old.packId(), loadSeq, archived.archive());
        return new Stored(new PackLoadResult(old.packId(), PackLoadResult.Outcome.ROLLED_BACK, archived.warnings()), loadSeq);
    }

    private String fingerprintOf(String packId, int requestSeq) {
        return jdbc.queryForObject("select fingerprint from pack_load_request where pack_id = ? and seq = ?", String.class,
                packId, requestSeq);
    }

    private static void requireOtherPerson(PackLoadRequest request, String approvedBy) {
        if (request.requestedBy().equals(approvedBy)) {
            throw new PackLoadRequestRejectedException(PackLoadRequestRejectedException.Reason.SAME_PERSON,
                    "올린 사람은 자기 요청을 승인할 수 없습니다. Pack 관리 권한이 있는 다른 사람이 승인해야 합니다.");
        }
    }

    private static PackLoadRequestRejectedException folderChanged(String packId, int requestSeq) {
        return new PackLoadRequestRejectedException(PackLoadRequestRejectedException.Reason.FOLDER_CHANGED,
                "Pack " + packId + " 의 폴더가 적재를 요청한 때와 다릅니다. 승인한 것과 적재되는 것이 같아야 하므로 승인을 받지"
                        + " 않습니다. 폴더를 요청한 때의 것으로 되돌리거나, 요청 " + requestSeq + " 을 반려하고 지금의 폴더로 다시"
                        + " 요청하세요.");
    }

    /** 폴더를 읽은 것과, 읽기 앞뒤로 같았던 폴더의 지문. */
    private record Read(PackReader.Result result, String fingerprint, boolean signatureVerified) {
    }

    /** 지문을 뜨고, 서명을 보고, 읽는다. 앞뒤의 지문이 다르면 (그 사이에 폴더가 바뀌었다) 받지 않는다. */
    private Read read(Path packDirectory, Path directory, Instant readAt) {
        // 지문을 가장 먼저 뜬다: 서명을 본 폴더와 읽은 폴더가 모두 이 지문의 폴더다 (끝에서 다시 떠서 견준다).
        // 폴더가 없으면 지문을 만들 수 없다: 읽는 쪽이 폴더가 없다고 알린다.
        String before = java.nio.file.Files.isDirectory(directory) ? PackFingerprint.of(directory) : "";
        // 서명을 읽기보다 먼저 본다: 서명이 맞지 않는 Pack 은 읽지 않는다.
        boolean signatureVerified = PackSignature.require(directory, signaturePolicy);
        PackReader.Result result = PackReader.read(directory, readAt);
        if (!result.problems().isEmpty()) {
            throw new PackInvalidException(packDirectory.toString(), result.problems());
        }
        if (!java.nio.file.Files.isDirectory(directory) || !before.equals(PackFingerprint.of(directory))) {
            throw new PackInvalidException(packDirectory.toString(), List.of(new PackProblem("", "",
                    "Pack 폴더를 읽는 사이에 폴더의 내용이 바뀌었습니다. 폴더를 고치는 일이 끝난 뒤에 다시 시도하세요.")));
        }
        return new Read(result, before, signatureVerified);
    }

    /** 같은 Pack 을 동시에 적재하면 한쪽이 기다린다. 트랜잭션이 끝나면 풀린다. */
    private void lock(String packId) {
        PackLoadRequests.lock(jdbc, packId);
    }

    /**
     * 적재하면 어떻게 될지.
     *
     * @param stored 지금 적재되어 있는 정의. 없으면 null
     */
    record Plan(PackLoadResult.Outcome outcome, PackDefinition stored, List<PackLoadChange> changes) {
    }

    /** @param loadSeq 적재 이력에 남긴 차례. 바뀐 것이 없어 남기지 않았으면 null */
    record Stored(PackLoadResult result, Integer loadSeq) {
    }

    /** 부르는 쪽이 그 Pack 을 잠근 트랜잭션 안에서 부른다. */
    Stored store(PackDefinition pack, List<PackWarning> warnings, Collection<String> inputSourcesWithEditions,
            String loadedBy, String approvedBy, PackArchive.Archived archive) {
        Plan plan = plan(pack, inputSourcesWithEditions);
        Integer loadSeq = null;
        if (plan.outcome() == PackLoadResult.Outcome.LOADED) {
            tables.insert(pack);
            // 처음 적재한 것은 바뀐 것이 없다: 정의 전체가 그 내용이다.
            loadSeq = tables.insertLoad(pack, PackLoadResult.Outcome.LOADED, null, loadedBy, approvedBy, List.of());
        }
        else if (plan.outcome() == PackLoadResult.Outcome.UPDATED) {
            tables.delete(pack.packId());
            tables.insert(pack);
            loadSeq = tables.insertLoad(pack, PackLoadResult.Outcome.UPDATED, plan.stored().packVersion(), loadedBy,
                    approvedBy, plan.changes());
        }
        if (loadSeq != null) {
            tables.insertArchive(pack.packId(), loadSeq, archive);
        }
        return new Stored(new PackLoadResult(pack.packId(), plan.outcome(), warnings), loadSeq);
    }

    /** 이미 적재된 것과 견줘 적재하면 어떻게 될지를 정한다. 저장하지 않는다. 받을 수 없는 변경이면 던진다. */
    Plan plan(PackDefinition pack, Collection<String> inputSourcesWithEditions) {
        Optional<PackDefinition> existing = tables.read(pack.packId());
        if (existing.isEmpty()) {
            return new Plan(PackLoadResult.Outcome.LOADED, null, List.of());
        }
        PackDefinition stored = existing.get();
        boolean same = stored.sameContentAs(pack);
        // 버전은 수로 견준다: "1" 과 "1.0.0" 은 같다 (D2 AD-458).
        int order = PackVersion.compare(pack.packVersion(), stored.packVersion());
        if (same && order == 0) {
            return new Plan(PackLoadResult.Outcome.UNCHANGED, stored, List.of());
        }
        if (order < 0) {
            throw new PackChangeRejectedException(pack.packId(), List.of("Pack 의 버전이 낮아졌습니다: 지금 적재된 버전은 "
                    + stored.packVersion() + " 이고 올린 Pack 의 버전은 " + pack.packVersion() + " 입니다. 폴더의 적재로는 앞의"
                    + " 버전으로 되돌리지 않습니다: 적재 이력에서 그 적재로 되돌리거나, tabnit:packVersion 의 버전을 올려 다시"
                    + " 적재하세요."));
        }
        // 되돌린 뒤에 새로 올리는 Pack 은 지금까지 가장 높았던 버전보다 높아야 한다 (D2 AD-540): 같은 버전 번호가 두 내용을
        // 가리키지 않는다. 지금 적재된 것과 내용도 버전도 같은 것은 위에서 그대로 두었다.
        String highest = tables.highestVersion(pack.packId()).orElse(stored.packVersion());
        if (PackVersion.compare(highest, stored.packVersion()) > 0 && PackVersion.compare(pack.packVersion(), highest) <= 0) {
            throw new PackChangeRejectedException(pack.packId(), List.of("이 Pack 은 앞의 버전으로 되돌려져 있습니다: 지금"
                    + " 적재된 버전은 " + stored.packVersion() + " 이고 지금까지 가장 높았던 버전은 " + highest + " 입니다. 올린 Pack"
                    + " 의 버전 " + pack.packVersion() + " 은 그보다 높지 않습니다. tabnit:packVersion 을 " + highest
                    + " 보다 높게 올려 다시 적재하거나, 적재 이력에서 그 버전의 적재로 되돌리세요."));
        }
        if (order == 0) {
            throw new PackChangeRejectedException(pack.packId(), List.of("Pack 의 내용이 바뀌었는데 버전이 그대로입니다: 지금"
                    + " 적재된 버전은 " + stored.packVersion() + " 이고 올린 Pack 의 버전은 " + pack.packVersion() + " 입니다."
                    + " 내용을 고쳤으면 tabnit:packVersion 의 버전을 올려 다시 적재하세요."));
        }
        if (!same) {
            List<String> reasons = rejectedChanges(stored, pack, inputSourcesWithEditions);
            if (!reasons.isEmpty()) {
                throw new PackChangeRejectedException(pack.packId(), reasons);
            }
        }
        return new Plan(PackLoadResult.Outcome.UPDATED, stored, PackItems.diff(stored, pack));
    }

    /**
     * 고친 Pack 에서 받지 않는 변경을 찾는다 (D6 9절 "고친 Pack 을 다시 적재할 때", D2 AD-95).
     *
     * <p>받는 것: 정의를 더함, 이름표·표시 이름 속성·영향 방향·최대 깊이의 기본값을 바꿈 (D2 AD-129).
     * 거부하는 것: 상위 유형, 관계 유형의 출발·도착 유형, 속성의 개체 유형과 형식을 바꿈.
     * 지우는 것은 자료가 쓰지 않으면 받아야 하지만 (D2 AD-130), 자료가 쓰는지 답하는 core 의 공개 API 가
     * 아직 없어 지금은 모두 거부한다.
     */
    private static List<String> rejectedChanges(PackDefinition before, PackDefinition after,
            Collection<String> inputSourcesWithEditions) {
        List<String> reasons = new ArrayList<>();
        Map<String, EntityTypeDefinition> types = new TreeMap<>(PackOrder.STRINGS);
        after.entityTypes().forEach(t -> types.put(t.name(), t));
        for (EntityTypeDefinition old : before.entityTypes()) {
            EntityTypeDefinition now = types.get(old.name());
            if (now == null) {
                reasons.add("개체 유형 " + old.name() + " 이(가) 없어졌습니다. 이름을 바꾸는 것은 받지 않고, 지우는 것은 아직 받지 않습니다.");
            }
            else if (!now.parents().equals(old.parents())) {
                reasons.add("개체 유형 " + old.name() + " 의 상위 유형이 바뀌었습니다. 이 변경은 받지 않습니다. 새 이름의 유형을 더하세요.");
            }
        }
        Map<String, RelationTypeDefinition> relations = new TreeMap<>(PackOrder.STRINGS);
        after.relationTypes().forEach(r -> relations.put(r.name(), r));
        for (RelationTypeDefinition old : before.relationTypes()) {
            RelationTypeDefinition now = relations.get(old.name());
            if (now == null) {
                reasons.add("관계 유형 " + old.name() + " 이(가) 없어졌습니다. 이름을 바꾸는 것은 받지 않고, 지우는 것은 아직 받지 않습니다.");
            }
            else if (!now.sourceType().equals(old.sourceType()) || !now.targetType().equals(old.targetType())) {
                reasons.add("관계 유형 " + old.name() + " 의 출발 유형이나 도착 유형이 바뀌었습니다. 이 변경은 받지 않습니다. 새 이름의 관계 유형을 더하세요.");
            }
        }
        Map<String, AttributeDefinition> attributes = new TreeMap<>(PackOrder.STRINGS);
        after.attributes().forEach(a -> attributes.put(a.name(), a));
        for (AttributeDefinition old : before.attributes()) {
            AttributeDefinition now = attributes.get(old.name());
            if (now == null) {
                reasons.add("속성 " + old.name() + " 이(가) 없어졌습니다. 이름을 바꾸는 것은 받지 않고, 지우는 것은 아직 받지 않습니다.");
            }
            else if (now.valueFormat() != old.valueFormat() || !now.entityType().equals(old.entityType())) {
                reasons.add("속성 " + old.name() + " 의 형식이나 개체 유형이 바뀌었습니다. 이 변경은 받지 않습니다. 새 이름의 속성을 더하세요.");
            }
        }
        // 매핑을 더하는 것은 받는다. 판이 하나도 들어오지 않은 입력 자료의 매핑은 바꾸거나 지울 수 있다. 판이 하나라도 들어온
        // 입력 자료의 매핑은 바꾸거나 지울 수 없다: 이미 계산한 변동과 조치의 근거가 흔들린다 (D2 AD-142).
        // 어느 것에 판이 있는지 받지 못했으면 모두 판이 있는 것으로 본다.
        Map<String, MappingDefinition> mappings = new TreeMap<>(PackOrder.STRINGS);
        after.mappings().forEach(m -> mappings.put(m.inputSourceId(), m));
        for (MappingDefinition old : before.mappings()) {
            MappingDefinition now = mappings.get(old.inputSourceId());
            // 이름표만 다른 것은 바뀐 것이 아니다: 화면에 보이는 글자다 (D2 AD-384).
            if (now != null && now.readsLike(old)) {
                continue;
            }
            if (inputSourcesWithEditions != null && !inputSourcesWithEditions.contains(old.inputSourceId())) {
                continue;
            }
            String why = inputSourcesWithEditions == null ? "판이 들어왔는지 확인하지 못해" : "이미 판이 들어온 입력 자료라";
            reasons.add("입력 자료 " + old.inputSourceId() + " 의 매핑이 " + (now == null ? "없어졌습니다" : "바뀌었습니다") + ". " + why
                    + " 매핑을 바꾸거나 지울 수 없습니다. 매핑을 되돌리고, 바꾸려는 내용은 새 식별자의 입력 자료로 더하세요.");
        }
        return reasons;
    }
}
