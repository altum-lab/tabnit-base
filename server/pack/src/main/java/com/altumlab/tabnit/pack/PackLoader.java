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
        try {
            PackLoadResult stored = transaction.execute(status -> {
                lock(pack.packId());
                return store(pack, read.warnings(), inputSourcesWithEditions, loadedBy, null).result();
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
                    read.result().warnings(), read.signatureVerified());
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
                Stored done = store(pack, read.result().warnings(), inputSourcesWithEditions, request.requestedBy(),
                        approvedBy);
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
    private record Plan(PackLoadResult.Outcome outcome, PackDefinition stored, List<PackLoadChange> changes) {
    }

    /** @param loadSeq 적재 이력에 남긴 차례. 바뀐 것이 없어 남기지 않았으면 null */
    private record Stored(PackLoadResult result, Integer loadSeq) {
    }

    /** 부르는 쪽이 그 Pack 을 잠근 트랜잭션 안에서 부른다. */
    private Stored store(PackDefinition pack, List<PackWarning> warnings, Collection<String> inputSourcesWithEditions,
            String loadedBy, String approvedBy) {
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
        return new Stored(new PackLoadResult(pack.packId(), plan.outcome(), warnings), loadSeq);
    }

    /** 이미 적재된 것과 견줘 적재하면 어떻게 될지를 정한다. 저장하지 않는다. 받을 수 없는 변경이면 던진다. */
    private Plan plan(PackDefinition pack, Collection<String> inputSourcesWithEditions) {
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
                    + stored.packVersion() + " 이고 올린 Pack 의 버전은 " + pack.packVersion() + " 입니다. 앞의 버전으로 되돌리는"
                    + " 것은 받지 않습니다. tabnit:packVersion 의 버전을 올려 다시 적재하세요."));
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
