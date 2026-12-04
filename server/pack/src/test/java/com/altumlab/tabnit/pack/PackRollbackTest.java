package com.altumlab.tabnit.pack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-36 수용 기준: 적재할 때마다 Pack 의 정의 파일을 보관하고, 앞의 적재로 되돌린다. 되돌린 뒤의 버전은 그 버전 그대로이고,
 * 그 뒤에 새로 올리는 Pack 은 지금까지 가장 높았던 버전보다 높아야 한다. 승인을 요구하는 설치에서는 되돌리기도 요청과
 * 승인을 거친다 (D6 9절 "앞의 버전으로 되돌리기", D2 AD-540).
 *
 * <p>일반 시험이다: 지어낸 작은 Pack 이고 시험마다 다른 Pack 식별자를 쓴다.
 */
class PackRollbackTest {

    private static final Instant AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final String PREFIXES = """
            @prefix rdfs:   <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix owl:    <http://www.w3.org/2002/07/owl#> .
            @prefix xsd:    <http://www.w3.org/2001/XMLSchema#> .
            @prefix tabnit: <urn:tabnit:vocab:> .
            """;

    private static final String FIRST = """
            ex:A a owl:Class ; rdfs:label "가" .
            """;

    private static final String RELABELED = """
            ex:A a owl:Class ; rdfs:label "가 (고침)" .
            """;

    private static final String WITH_NEW_TYPE = """
            ex:A a owl:Class ; rdfs:label "가 (고침)" .
            ex:B a owl:Class ; rdfs:label "나" .
            """;

    private final PackLoader loader = new PackLoader(PackTestDatabase.dataSource());

    private final PackDefinitions definitions = new PackDefinitions(PackTestDatabase.dataSource());

    private final PackLoads loads = new PackLoads(PackTestDatabase.dataSource());

    private final PackLoadRequests requests = new PackLoadRequests(PackTestDatabase.dataSource());

    @TempDir
    Path temp;

    @Test
    void 앞의_적재로_되돌리면_그때의_정의와_버전이_되고_이력에_되돌리기로_남는다() throws IOException {
        Path first = pack("rb-basic", 2, FIRST, "1.0");
        loader.load(first, AT, null, "p-admin");
        loader.load(pack("rb-basic", 3, RELABELED, "1.1"), AT.plusSeconds(1), null, "p-admin");
        // 서버의 폴더가 없어져도 되돌린다: 보관한 것으로 한다.
        deleteAll(first);

        PackLoadResult result = loader.rollback("rb-basic", 1, AT.plusSeconds(2), null, "p-other");

        assertThat(result.outcome()).isEqualTo(PackLoadResult.Outcome.ROLLED_BACK);
        PackDefinition now = definitions.find("rb-basic").orElseThrow();
        assertThat(now.packVersion()).isEqualTo("1.0");
        assertThat(now.defaultMaxDepth()).isEqualTo(2);
        assertThat(now.entityTypes()).extracting(EntityTypeDefinition::label).containsExactly("가");
        // 이력: 새것부터. 되돌리기는 어느 적재로 되돌렸는지와 누가 했는지가 남고, 바뀐 것이 적힌다.
        PackLoadPage history = loads.history("rb-basic", 0, 50);
        assertThat(history.loads()).extracting(PackLoad::seq, PackLoad::outcome, PackLoad::packVersion, PackLoad::previousVersion,
                PackLoad::rolledBackToSeq, PackLoad::loadedBy, PackLoad::changeCount)
            .containsExactly(tuple(3, PackLoadResult.Outcome.ROLLED_BACK, "1.0", "1.1", 1, "p-other", 2),
                    tuple(2, PackLoadResult.Outcome.UPDATED, "1.1", "1.0", null, "p-admin", 2),
                    tuple(1, PackLoadResult.Outcome.LOADED, "1.0", null, null, "p-admin", 0));
        // 보관한 적재는 되돌릴 수 있다고 알린다.
        assertThat(history.loads()).extracting(PackLoad::archived).containsExactly(true, true, true);
        assertThat(loads.changes("rb-basic", 3, 0, 50).changes()).extracting(PackLoadChange::field, PackLoadChange::before,
                PackLoadChange::after)
            .containsExactly(tuple("defaultMaxDepth", "3", "2"), tuple("label", "가 (고침)", "가"));

        // 되돌린 것으로 다시 되돌릴 수 있다 (뒤의 버전으로 다시 가는 것도 되돌리기다).
        assertThat(loader.rollback("rb-basic", 2, AT.plusSeconds(3), null, "p-other").outcome())
            .isEqualTo(PackLoadResult.Outcome.ROLLED_BACK);
        assertThat(definitions.find("rb-basic").orElseThrow().packVersion()).isEqualTo("1.1");
        assertThat(loads.history("rb-basic", 0, 1).loads()).extracting(PackLoad::rolledBackToSeq).containsExactly(2);
    }

    @Test
    void 되돌린_뒤에_새로_올리는_Pack_은_지금까지_가장_높았던_버전보다_높아야_한다() throws IOException {
        loader.load(pack("rb-version", 2, FIRST, "1.0"), AT);
        loader.load(pack("rb-version", 2, RELABELED, "2.0"), AT.plusSeconds(1));
        loader.rollback("rb-version", 1, AT.plusSeconds(2), null, null);

        // 지금 적재된 버전 (1.0)보다는 높지만 지금까지 가장 높았던 버전 (2.0)보다 높지 않다: 받지 않는다.
        for (String version : new String[] { "1.5", "2.0" }) {
            assertThatThrownBy(() -> loader.load(pack("rb-version", 3, WITH_NEW_TYPE, version), AT.plusSeconds(3)))
                .isInstanceOfSatisfying(PackChangeRejectedException.class,
                        e -> assertThat(String.join(" ", e.reasons())).contains("2.0").contains(version));
        }
        assertThat(definitions.find("rb-version").orElseThrow().packVersion()).isEqualTo("1.0");
        // 더 높으면 받는다. 지금 적재된 것과 같은 내용과 같은 버전은 그대로다.
        assertThat(loader.load(pack("rb-version", 2, FIRST, "1.0"), AT.plusSeconds(3)).outcome())
            .isEqualTo(PackLoadResult.Outcome.UNCHANGED);
        assertThat(loader.load(pack("rb-version", 3, WITH_NEW_TYPE, "2.1"), AT.plusSeconds(4)).outcome())
            .isEqualTo(PackLoadResult.Outcome.UPDATED);
    }

    @Test
    void 되돌릴_수_없는_것은_까닭과_함께_받지_않고_아무것도_바뀌지_않는다() throws IOException {
        loader.load(pack("rb-reject", 2, FIRST, "1.0"), AT);
        loader.load(pack("rb-reject", 2, WITH_NEW_TYPE, "1.1"), AT.plusSeconds(1));

        // 없는 적재, 지금 적재된 것과 같은 적재.
        assertRejected(() -> loader.rollback("rb-reject", 9, AT.plusSeconds(2), null, null), "그런 적재가 없");
        assertRejected(() -> loader.rollback("rb-reject", 2, AT.plusSeconds(2), null, null), "지금 적재된");
        assertRejected(() -> loader.rollback("rb-none", 1, AT.plusSeconds(2), null, null), "적재되어 있지 않");
        // 뒤의 버전이 더한 개체 유형을 지우게 되는 되돌리기: 고친 Pack 을 다시 적재할 때와 같은 규칙으로 받지 않는다.
        assertRejected(() -> loader.rollback("rb-reject", 1, AT.plusSeconds(2), null, null), "개체 유형 B");
        assertThat(definitions.find("rb-reject").orElseThrow().packVersion()).isEqualTo("1.1");
        assertThat(loads.history("rb-reject", 0, 50).total()).isEqualTo(2);
        // 틀린 차례.
        assertThatThrownBy(() -> loader.rollback("rb-reject", 0, AT, null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 승인을_거치는_되돌리기는_요청으로_남고_다른_사람이_승인해야_바뀐다() throws IOException {
        loader.load(pack("rb-approve", 2, FIRST, "1.0"), AT, null, "p-admin");
        loader.load(pack("rb-approve", 3, RELABELED, "1.1"), AT.plusSeconds(1), null, "p-admin");

        PackLoadCheck check = loader.checkRollback("rb-approve", 1, AT.plusSeconds(2), null);
        assertThat(check.rollbackToSeq()).isEqualTo(1);
        assertThat(check.outcome()).isEqualTo(PackLoadResult.Outcome.ROLLED_BACK);
        assertThat(check.packVersion()).isEqualTo("1.0");
        assertThat(check.previousVersion()).isEqualTo("1.1");
        assertThat(check.changeCount()).isEqualTo(2);
        PackLoadRequest request = requests.request(check, "p-requester", AT.plusSeconds(3));
        assertThat(request.rollbackToSeq()).isEqualTo(1);
        // 아직 바뀌지 않았다.
        assertThat(definitions.find("rb-approve").orElseThrow().packVersion()).isEqualTo("1.1");

        // 올린 사람은 승인하지 못한다.
        assertThatThrownBy(() -> loader.rollbackApproved("rb-approve", AT.plusSeconds(4), null, request.seq(), "p-requester"))
            .isInstanceOf(PackLoadRequestRejectedException.class);
        PackLoadResult approved = loader.rollbackApproved("rb-approve", AT.plusSeconds(5), null, request.seq(), "p-approver");
        assertThat(approved.outcome()).isEqualTo(PackLoadResult.Outcome.ROLLED_BACK);
        assertThat(definitions.find("rb-approve").orElseThrow().packVersion()).isEqualTo("1.0");
        assertThat(loads.history("rb-approve", 0, 1).loads()).extracting(PackLoad::outcome, PackLoad::loadedBy,
                PackLoad::approvedBy, PackLoad::rolledBackToSeq)
            .containsExactly(tuple(PackLoadResult.Outcome.ROLLED_BACK, "p-requester", "p-approver", 1));
        PackLoadRequest decided = requests.find("rb-approve", request.seq()).orElseThrow();
        assertThat(decided.status()).isEqualTo(PackLoadRequest.Status.APPROVED);
        assertThat(decided.loadSeq()).isEqualTo(3);
        // 이미 판정한 요청은 다시 승인하지 못한다.
        assertThatThrownBy(() -> loader.rollbackApproved("rb-approve", AT.plusSeconds(6), null, request.seq(), "p-approver"))
            .isInstanceOf(PackLoadRequestRejectedException.class);
    }

    @Test
    void 되돌리기를_요청한_뒤에_정의가_바뀌었으면_승인을_받지_않는다() throws IOException {
        loader.load(pack("rb-stale", 2, FIRST, "1.0"), AT, null, "p-admin");
        loader.load(pack("rb-stale", 3, RELABELED, "1.1"), AT.plusSeconds(1), null, "p-admin");
        PackLoadRequest request = requests.request(loader.checkRollback("rb-stale", 1, AT.plusSeconds(2), null), "p-requester",
                AT.plusSeconds(3));
        // 요청한 뒤에 다른 적재가 들어왔다: 승인하는 사람이 본 것 (1.1 에서 1.0 으로)과 지금이 다르다.
        loader.load(pack("rb-stale", 4, RELABELED, "1.2"), AT.plusSeconds(4), null, "p-admin");

        assertThatThrownBy(() -> loader.rollbackApproved("rb-stale", AT.plusSeconds(5), null, request.seq(), "p-approver"))
            .isInstanceOfSatisfying(PackLoadRequestRejectedException.class,
                    e -> assertThat(e.getMessage()).contains("1.1").contains("1.2"));
        assertThat(definitions.find("rb-stale").orElseThrow().packVersion()).isEqualTo("1.2");
        assertThat(requests.find("rb-stale", request.seq()).orElseThrow().status()).isEqualTo(PackLoadRequest.Status.PENDING);
    }

    @Test
    void 보관은_적재가_읽는_파일만_담고_읽지_않는_것은_적재를_막지_않는다() throws IOException {
        Path first = pack("rb-files", 2, FIRST, "1.0");
        // 적재가 읽지 않는 깊은 폴더의 큰 정의 파일과 다른 파일: 보관에 들지 않는다 (한도에도 세지 않는다).
        Files.createDirectories(first.resolve("data").resolve("deep"));
        Files.write(first.resolve("data").resolve("deep").resolve("big.ttl"), new byte[(int) PackArchive.MAX_BYTES + 1]);
        write(first.resolve("data"), "rows.csv", "a,b\n");
        // 바로가기로 놓인 제약 파일: 적재가 읽는 것이므로 그 내용을 담는다.
        Path elsewhere = temp.resolve("rb-files-elsewhere");
        Files.createDirectories(elsewhere);
        write(elsewhere, "constraints.ttl", "");
        Files.delete(first.resolve("constraints.ttl"));
        Files.createSymbolicLink(first.resolve("constraints.ttl"), elsewhere.resolve("constraints.ttl"));

        assertThat(loader.load(first, AT).outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        assertThat(loads.history("rb-files", 0, 50).loads()).extracting(PackLoad::archived).containsExactly(true);
        loader.load(pack("rb-files", 3, RELABELED, "1.1"), AT.plusSeconds(1));
        // 원래의 폴더와 바로가기가 가리키던 것이 없어져도 되돌린다.
        deleteAll(first);
        deleteAll(elsewhere);
        assertThat(loader.rollback("rb-files", 1, AT.plusSeconds(2), null, null).outcome())
            .isEqualTo(PackLoadResult.Outcome.ROLLED_BACK);
        assertThat(definitions.find("rb-files").orElseThrow().packVersion()).isEqualTo("1.0");
    }

    @Test
    void 매핑과_규칙의_폴더까지_보관하고_두_번_되돌린_결과는_같다() throws IOException {
        for (String packId : new String[] { "rb-twice-a", "rb-twice-b" }) {
            Path first = pack(packId, 2, FIRST, "1.0");
            Files.createDirectories(first.resolve("rules"));
            write(first.resolve("rules"), "rules.ttl", "");
            loader.load(first, AT);
            loader.load(pack(packId, 3, RELABELED, "1.1"), AT.plusSeconds(1));
            loader.rollback(packId, 1, AT.plusSeconds(2), null, null);
        }
        PackDefinition a = definitions.find("rb-twice-a").orElseThrow();
        PackDefinition b = definitions.find("rb-twice-b").orElseThrow();
        assertThat(a.entityTypes()).isEqualTo(b.entityTypes());
        assertThat(a.packVersion()).isEqualTo(b.packVersion());
        assertThat(loads.history("rb-twice-a", 0, 50).loads()).extracting(PackLoad::outcome, PackLoad::changeCount)
            .isEqualTo(loads.history("rb-twice-b", 0, 50).loads().stream().map(l -> tuple(l.outcome(), l.changeCount())).toList());
    }

    // B-37 (D2 AD-542): 앞의 적재의 정의 파일을 통째로 꺼낸다.
    @Test
    void 보관한_정의_파일을_적재마다_그때의_내용으로_꺼낸다() throws IOException {
        loader.load(pack("rb-fetch", 2, FIRST, "1.0"), AT);
        loader.load(pack("rb-fetch", 3, RELABELED, "1.1"), AT.plusSeconds(1));

        PackLoadArchive first = loads.archive("rb-fetch", 1).orElseThrow();
        PackLoadArchive second = loads.archive("rb-fetch", 2).orElseThrow();
        assertThat(first.packVersion()).isEqualTo("1.0");
        assertThat(second.packVersion()).isEqualTo("1.1");
        assertThat(first.contentHash()).matches("[0-9a-f]{64}").isNotEqualTo(second.contentHash());
        // 묶음에는 적재가 읽은 정의 파일이 그때의 내용으로 들어 있다. 이름의 글자 코드 순이다.
        java.util.Map<String, String> files = unzip(first.content());
        assertThat(files.keySet()).containsExactly("constraints.ttl", "ontology.ttl", "pack.ttl");
        assertThat(files.get("ontology.ttl")).contains("rdfs:label \"가\"").doesNotContain("고침");
        assertThat(unzip(second.content()).get("ontology.ttl")).contains("가 (고침)");
        // 받을 때마다 같은 바이트다. 꺼낸 것을 고쳐도 보관한 것은 그대로다.
        byte[] taken = first.content();
        byte[] kept = taken.clone();
        taken[0] = (byte) (taken[0] + 1);
        assertThat(first.content()).isEqualTo(kept);
        assertThat(loads.archive("rb-fetch", 1).orElseThrow().content()).isEqualTo(kept);
        assertThat(unzip(loads.archive("rb-fetch", 1).orElseThrow().content())).isEqualTo(files);
        // 적재는 있는데 보관한 것이 없으면 (보관을 시작하기 전의 적재, 보관하지 못한 적재) 비어 있다.
        new org.springframework.jdbc.core.JdbcTemplate(PackTestDatabase.dataSource())
            .update("delete from pack_load_archive where pack_id = ? and seq = ?", "rb-fetch", 2);
        assertThat(loads.archive("rb-fetch", 2)).isEmpty();
        assertThat(loads.history("rb-fetch", 0, 50).loads()).hasSize(2);
        // 없는 적재와 없는 Pack 은 비어 있다.
        assertThat(loads.archive("rb-fetch", 9)).isEmpty();
        assertThat(loads.archive("rb-fetch-none", 1)).isEmpty();
        assertThatThrownBy(() -> loads.archive("rb-fetch", 0)).isInstanceOf(IllegalArgumentException.class);
    }

    private static java.util.Map<String, String> unzip(byte[] content) throws IOException {
        java.util.Map<String, String> files = new java.util.LinkedHashMap<>();
        try (java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(content))) {
            for (java.util.zip.ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                files.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return files;
    }

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String part) {
        assertThatThrownBy(call).isInstanceOfSatisfying(PackChangeRejectedException.class,
                e -> assertThat(String.join(" ", e.reasons())).contains(part));
    }

    /** 지어낸 작은 Pack 폴더를 만든다. 폴더 이름이 Pack 식별자다. */
    private Path pack(String packId, int maxDepth, String ontologyBody, String version) throws IOException {
        Path dir = temp.resolve(packId + "-" + System.identityHashCode(ontologyBody) + "-" + version.hashCode() + "-" + maxDepth)
            .resolve(packId);
        Files.createDirectories(dir);
        write(dir, "pack.ttl", PREFIXES + "<urn:tabnit:pack:" + packId + ":> a tabnit:Pack ; tabnit:packId \"" + packId
                + "\" ; rdfs:label \"이름표 " + packId + "\" ; tabnit:packVersion \"" + version
                + "\" ; tabnit:formatVersion 1 ; tabnit:defaultMaxDepth " + maxDepth + " .\n");
        write(dir, "ontology.ttl", PREFIXES + "@prefix ex: <urn:tabnit:pack:" + packId + ":> .\n" + ontologyBody);
        write(dir, "constraints.ttl", "");
        return dir;
    }

    private static void write(Path dir, String file, String content) throws IOException {
        Files.writeString(dir.resolve(file), content, StandardCharsets.UTF_8);
    }

    private static void deleteAll(Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }
}
