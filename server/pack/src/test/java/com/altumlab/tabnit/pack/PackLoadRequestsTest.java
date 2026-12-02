package com.altumlab.tabnit.pack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * B-33 가운데 pack 의 일: 적재의 요청, 폴더의 지문, 승인한 적재 (D6 9절 "적재의 승인", D2 AD-498).
 *
 * <p>Pack 과 무관한 일반 시험이다. 시험이 지어낸 가장 작은 Pack 을 쓴다. 시험마다 다른 Pack 식별자를 쓴다.
 */
class PackLoadRequestsTest {

    private static final Instant REQUESTED_AT = Instant.parse("2026-02-01T00:00:00Z");

    private static final Instant DECIDED_AT = Instant.parse("2026-02-02T00:00:00Z");

    private static final String PREFIXES = """
            @prefix rdfs:   <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix owl:    <http://www.w3.org/2002/07/owl#> .
            @prefix xsd:    <http://www.w3.org/2001/XMLSchema#> .
            @prefix tabnit: <urn:tabnit:vocab:> .
            """;

    private final PackLoader loader = new PackLoader(PackTestDatabase.dataSource());

    private final PackLoadRequests requests = new PackLoadRequests(PackTestDatabase.dataSource());

    private final PackLoads loads = new PackLoads(PackTestDatabase.dataSource());

    private final PackDefinitions definitions = new PackDefinitions(PackTestDatabase.dataSource());

    private final JdbcTemplate jdbc = new JdbcTemplate(PackTestDatabase.dataSource());

    @TempDir
    Path temp;

    @Test
    void 미리_보기는_아무것도_저장하지_않고_두_번_봐도_같다() throws IOException {
        Path dir = pack("plr-check", "1", "ex:A a owl:Class ; rdfs:label \"가\" .");

        PackLoadCheck first = loader.check(dir, REQUESTED_AT, List.of());
        PackLoadCheck second = loader.check(dir, DECIDED_AT, List.of());

        assertThat(first.outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        assertThat(first.packVersion()).isEqualTo("1");
        assertThat(first.previousVersion()).isNull();
        assertThat(first.changeCount()).isZero();
        assertThat(first.fingerprint()).matches("[0-9a-f]{64}");
        // 본 때가 달라도 지문과 결과는 같다.
        assertThat(second).isEqualTo(first);
        assertThat(definitions.find("plr-check")).isEmpty();
        assertThat(loads.history("plr-check", 0, 10).total()).isZero();
    }

    @Test
    void 지문은_파일의_이름과_내용과_폴더에_따라_달라지고_만든_차례에는_따르지_않는다() throws IOException {
        Path a = temp.resolve("a").resolve("plr-fp");
        Path b = temp.resolve("b").resolve("plr-fp");
        Files.createDirectories(a.resolve("sub"));
        Files.createDirectories(b.resolve("sub"));
        // 같은 내용을 다른 차례로 만든다.
        Files.writeString(a.resolve("one.txt"), "하나", StandardCharsets.UTF_8);
        Files.writeString(a.resolve("sub").resolve("two.txt"), "둘", StandardCharsets.UTF_8);
        Files.writeString(b.resolve("sub").resolve("two.txt"), "둘", StandardCharsets.UTF_8);
        Files.writeString(b.resolve("one.txt"), "하나", StandardCharsets.UTF_8);
        String same = PackFingerprint.of(a);
        assertThat(PackFingerprint.of(b)).isEqualTo(same);
        assertThat(PackFingerprint.of(a)).isEqualTo(same);

        // 내용이 한 글자 다르다, 이름이 다르다, 파일이 더 있다, 빈 폴더가 더 있다, 빈 파일이 더 있다.
        Files.writeString(b.resolve("one.txt"), "하니", StandardCharsets.UTF_8);
        assertThat(PackFingerprint.of(b)).isNotEqualTo(same);
        Files.writeString(b.resolve("one.txt"), "하나", StandardCharsets.UTF_8);
        assertThat(PackFingerprint.of(b)).isEqualTo(same);
        Files.move(b.resolve("one.txt"), b.resolve("uno.txt"));
        assertThat(PackFingerprint.of(b)).isNotEqualTo(same);
        Files.move(b.resolve("uno.txt"), b.resolve("one.txt"));
        Files.createDirectories(b.resolve("empty"));
        String withEmptyFolder = PackFingerprint.of(b);
        assertThat(withEmptyFolder).isNotEqualTo(same);
        Files.delete(b.resolve("empty"));
        Files.writeString(b.resolve("empty"), "", StandardCharsets.UTF_8);
        assertThat(PackFingerprint.of(b)).isNotEqualTo(same).isNotEqualTo(withEmptyFolder);
        // 파일을 옮긴 것: 내용이 같아도 자리가 다르면 다르다.
        Files.delete(b.resolve("empty"));
        Files.move(b.resolve("sub").resolve("two.txt"), b.resolve("two.txt"));
        assertThat(PackFingerprint.of(b)).isNotEqualTo(same);
        // 한글 이름: 자모를 풀어 담은 이름 (NFD)과 모아 담은 이름 (NFC)의 폴더는 지문이 같다.
        Path composed = Files.createDirectories(temp.resolve("nfc"));
        Path decomposed = Files.createDirectories(temp.resolve("nfd"));
        Files.writeString(composed.resolve(java.text.Normalizer.normalize("가나.txt", java.text.Normalizer.Form.NFC)), "가", StandardCharsets.UTF_8);
        Files.writeString(decomposed.resolve(java.text.Normalizer.normalize("가나.txt", java.text.Normalizer.Form.NFD)), "가", StandardCharsets.UTF_8);
        assertThat(PackFingerprint.of(decomposed)).isEqualTo(PackFingerprint.of(composed));
        // 빈 폴더끼리는 같다.
        Path e1 = Files.createDirectories(temp.resolve("e1"));
        Path e2 = Files.createDirectories(temp.resolve("e2"));
        assertThat(PackFingerprint.of(e1)).isEqualTo(PackFingerprint.of(e2)).matches("[0-9a-f]{64}");
    }

    @Test
    void 요청하고_다른_사람이_승인하면_적재되고_둘이_이력에_남는다() throws IOException {
        Path dir = pack("plr-approve", "1", "ex:A a owl:Class ; rdfs:label \"가\" .");

        PackLoadRequest made = requests.request(loader.check(dir, REQUESTED_AT, List.of()), "올린-사람", REQUESTED_AT);
        assertThat(made.seq()).isEqualTo(1);
        assertThat(made.status()).isEqualTo(PackLoadRequest.Status.PENDING);
        assertThat(made.requestedBy()).isEqualTo("올린-사람");
        assertThat(made.requestedAt()).isEqualTo(REQUESTED_AT);
        assertThat(made.decidedAt()).isNull();
        assertThat(made.decidedBy()).isNull();
        assertThat(made.loadSeq()).isNull();
        // 승인 전에는 적재되지 않은 것이다.
        assertThat(definitions.find("plr-approve")).isEmpty();

        PackLoadResult result = loader.loadApproved(dir, DECIDED_AT, List.of(), 1, "승인한-사람");

        assertThat(result.outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        assertThat(definitions.find("plr-approve")).isPresent();
        PackLoad load = loads.history("plr-approve", 0, 10).loads().get(0);
        assertThat(load.loadedBy()).isEqualTo("올린-사람");
        assertThat(load.approvedBy()).isEqualTo("승인한-사람");
        assertThat(load.loadedAt()).isEqualTo(DECIDED_AT);
        PackLoadRequest approved = requests.find("plr-approve", 1).orElseThrow();
        assertThat(approved.status()).isEqualTo(PackLoadRequest.Status.APPROVED);
        assertThat(approved.decidedBy()).isEqualTo("승인한-사람");
        assertThat(approved.decidedAt()).isEqualTo(DECIDED_AT);
        assertThat(approved.loadSeq()).isEqualTo(1);

        // 이미 판정한 요청은 다시 승인하지도 반려하지도 못한다. 적재 이력은 그대로다.
        assertRejected(() -> loader.loadApproved(dir, DECIDED_AT, List.of(), 1, "또-다른-사람"),
                PackLoadRequestRejectedException.Reason.NOT_PENDING);
        assertRejected(() -> requests.reject("plr-approve", 1, "또-다른-사람", DECIDED_AT),
                PackLoadRequestRejectedException.Reason.NOT_PENDING);
        assertThat(loads.history("plr-approve", 0, 10).total()).isEqualTo(1);
        // 승인을 거치지 않은 적재에는 승인한 사람이 없다.
        Path plain = pack("plr-plain", "1", "ex:A a owl:Class ; rdfs:label \"가\" .");
        loader.load(plain, DECIDED_AT, List.of(), "혼자-적재한-사람");
        assertThat(loads.history("plr-plain", 0, 10).loads().get(0).approvedBy()).isNull();
    }

    @Test
    void 올린_사람은_자기_요청을_승인하지_못하고_요청은_그대로_기다린다() throws IOException {
        Path dir = pack("plr-same", "1", "ex:A a owl:Class ; rdfs:label \"가\" .");
        requests.request(loader.check(dir, REQUESTED_AT, List.of()), "올린-사람", REQUESTED_AT);

        assertRejected(() -> loader.loadApproved(dir, DECIDED_AT, List.of(), 1, "올린-사람"),
                PackLoadRequestRejectedException.Reason.SAME_PERSON);

        assertThat(definitions.find("plr-same")).isEmpty();
        assertThat(requests.find("plr-same", 1).orElseThrow().status()).isEqualTo(PackLoadRequest.Status.PENDING);
        // 없는 요청.
        assertRejected(() -> loader.loadApproved(dir, DECIDED_AT, List.of(), 2, "승인한-사람"),
                PackLoadRequestRejectedException.Reason.NOT_FOUND);
        assertRejected(() -> requests.reject("plr-same", 2, "승인한-사람", DECIDED_AT),
                PackLoadRequestRejectedException.Reason.NOT_FOUND);
        assertRejected(() -> requests.reject("plr-없는-pack", 1, "승인한-사람", DECIDED_AT),
                PackLoadRequestRejectedException.Reason.NOT_FOUND);
        assertThat(requests.find("plr-same", 0)).isEmpty();
        assertThat(requests.find("plr-\u0000", 1)).isEmpty();
    }

    @Test
    void 요청한_뒤에_폴더가_바뀌면_승인을_받지_않는다() throws IOException {
        Path dir = pack("plr-changed", "1", "ex:A a owl:Class ; rdfs:label \"가\" .");
        requests.request(loader.check(dir, REQUESTED_AT, List.of()), "올린-사람", REQUESTED_AT);

        // 정의가 달라졌다 (버전은 그대로).
        String ontology = Files.readString(dir.resolve("ontology.ttl"), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("ontology.ttl"), ontology + "ex:B a owl:Class ; rdfs:label \"나\" .\n", StandardCharsets.UTF_8);
        assertRejected(() -> loader.loadApproved(dir, DECIDED_AT, List.of(), 1, "승인한-사람"),
                PackLoadRequestRejectedException.Reason.FOLDER_CHANGED);
        // 틀린 Pack 이 됐다: 틀렸다고 하기 전에 폴더가 바뀌었다고 알린다.
        Files.writeString(dir.resolve("ontology.ttl"), "이것은 Turtle 이 아니다", StandardCharsets.UTF_8);
        assertRejected(() -> loader.loadApproved(dir, DECIDED_AT, List.of(), 1, "승인한-사람"),
                PackLoadRequestRejectedException.Reason.FOLDER_CHANGED);
        assertThat(definitions.find("plr-changed")).isEmpty();
        assertThat(requests.find("plr-changed", 1).orElseThrow().status()).isEqualTo(PackLoadRequest.Status.PENDING);

        // 되돌리면 승인할 수 있다.
        Files.writeString(dir.resolve("ontology.ttl"), ontology, StandardCharsets.UTF_8);
        assertThat(loader.loadApproved(dir, DECIDED_AT, List.of(), 1, "승인한-사람").outcome())
            .isEqualTo(PackLoadResult.Outcome.LOADED);
        assertThat(definitions.find("plr-changed").orElseThrow().entityTypes()).hasSize(1);
    }

    @Test
    void 바로가기가_든_폴더는_요청도_승인도_받지_않는다() throws IOException {
        // 읽는 쪽은 바로가기를 따라간다: 받아 두면 요청한 뒤에 가리키는 곳을 바꿔 승인하지 않은 내용을 적재할 수 있다.
        Path dir = pack("plr-link", "1", "ex:A a owl:Class ; rdfs:label \"가\" .");
        Path outside = temp.resolve("plr-link-outside.ttl");
        Files.move(dir.resolve("ontology.ttl"), outside);
        Files.createSymbolicLink(dir.resolve("ontology.ttl"), outside);

        assertThatThrownBy(() -> loader.check(dir, REQUESTED_AT, List.of()))
            .isInstanceOfSatisfying(PackInvalidException.class, e -> {
                assertThat(e.problems()).extracting(PackProblem::file).containsExactly("ontology.ttl");
                assertThat(e.problems().get(0).message()).contains("바로가기");
            });
        // 바로가기인 폴더, 끊어진 바로가기도 같다. 이름의 글자 코드 순으로 모두 알린다.
        Path folderOutside = Files.createDirectories(temp.resolve("plr-link-folder-outside"));
        Files.createSymbolicLink(dir.resolve("mappings"), folderOutside);
        Files.createSymbolicLink(dir.resolve("broken"), temp.resolve("없는-파일"));
        assertThatThrownBy(() -> PackFingerprint.of(dir)).isInstanceOfSatisfying(PackInvalidException.class,
                e -> assertThat(e.problems()).extracting(PackProblem::file).containsExactly("broken", "mappings", "ontology.ttl"));
        assertThat(requests.list("plr-link", null, 0, 10).total()).isZero();

        // 요청한 뒤에 파일을 바로가기로 바꿔도 승인을 받지 않는다 (가리키는 곳의 내용이 같아도).
        Path later = pack("plr-link-later", "1", "ex:A a owl:Class ; rdfs:label \"가\" .");
        requests.request(loader.check(later, REQUESTED_AT, List.of()), "올린-사람", REQUESTED_AT);
        Path moved = temp.resolve("plr-link-later-outside.ttl");
        Files.move(later.resolve("ontology.ttl"), moved);
        Files.createSymbolicLink(later.resolve("ontology.ttl"), moved);
        assertThatThrownBy(() -> loader.loadApproved(later, DECIDED_AT, List.of(), 1, "승인한-사람"))
            .isInstanceOf(PackInvalidException.class);
        assertThat(definitions.find("plr-link-later")).isEmpty();
        assertThat(requests.find("plr-link-later", 1).orElseThrow().status()).isEqualTo(PackLoadRequest.Status.PENDING);
    }

    @Test
    void 읽지_못한_파일은_어느_것인지_알린다() throws IOException {
        Path dir = Files.createDirectories(temp.resolve("plr-unreadable"));
        Files.writeString(dir.resolve("a.txt"), "가", StandardCharsets.UTF_8);
        Path locked = Files.writeString(dir.resolve("locked.txt"), "나", StandardCharsets.UTF_8);
        org.junit.jupiter.api.Assumptions.assumeTrue(locked.toFile().setReadable(false) && !Files.isReadable(locked),
                "읽을 권한을 뺄 수 없는 환경이다 (관리자로 돌린다)");
        try {
            assertThatThrownBy(() -> PackFingerprint.of(dir)).isInstanceOfSatisfying(PackInvalidException.class, e -> {
                assertThat(e.problems()).extracting(PackProblem::file).containsExactly("locked.txt");
                assertThat(e.problems().get(0).message()).doesNotContain(temp.toString());
            });
        }
        finally {
            locked.toFile().setReadable(true);
        }
    }

    @Test
    void 기다리는_요청은_Pack_마다_하나이고_반려하면_다시_요청할_수_있다() throws IOException {
        Path dir = pack("plr-pending", "1", "ex:A a owl:Class ; rdfs:label \"가\" .");
        Path other = pack("plr-pending-other", "1", "ex:A a owl:Class ; rdfs:label \"가\" .");
        PackLoadCheck check = loader.check(dir, REQUESTED_AT, List.of());
        requests.request(check, "올린-사람", REQUESTED_AT);

        assertRejected(() -> requests.request(check, "다른-사람", REQUESTED_AT),
                PackLoadRequestRejectedException.Reason.PENDING_EXISTS);
        // 다른 Pack 의 요청은 막지 않는다.
        assertThat(requests.request(loader.check(other, REQUESTED_AT, List.of()), "올린-사람", REQUESTED_AT).seq()).isEqualTo(1);

        // 올린 사람이 자기 요청을 거둔다.
        PackLoadRequest rejected = requests.reject("plr-pending", 1, "올린-사람", DECIDED_AT);
        assertThat(rejected.status()).isEqualTo(PackLoadRequest.Status.REJECTED);
        assertThat(rejected.decidedBy()).isEqualTo("올린-사람");
        assertThat(rejected.loadSeq()).isNull();
        assertThat(definitions.find("plr-pending")).isEmpty();
        // 반려한 요청은 승인하지 못한다.
        assertRejected(() -> loader.loadApproved(dir, DECIDED_AT, List.of(), 1, "승인한-사람"),
                PackLoadRequestRejectedException.Reason.NOT_PENDING);
        assertThat(requests.request(check, "다른-사람", REQUESTED_AT).seq()).isEqualTo(2);

        // 목록: 새것부터. 상태로 고른다. 두 번 읽어도 같다.
        PackLoadRequestPage page = requests.list("plr-pending", null, 0, 10);
        assertThat(page.total()).isEqualTo(2);
        assertThat(page.requests()).extracting(PackLoadRequest::seq).containsExactly(2, 1);
        assertThat(requests.list("plr-pending", null, 0, 10)).isEqualTo(page);
        assertThat(requests.list("plr-pending", PackLoadRequest.Status.PENDING, 0, 10).requests())
            .extracting(PackLoadRequest::seq)
            .containsExactly(2);
        assertThat(requests.list("plr-pending", null, 1, 1).requests()).extracting(PackLoadRequest::seq).containsExactly(1);
        assertThat(requests.list("plr-pending", null, 5, 10).requests()).isEmpty();
        assertThat(requests.list("plr-없는-pack", null, 0, 10).total()).isZero();
        // 모든 Pack 의 것: Pack 의 식별자의 글자 코드 순.
        List<String> ids = requests.list(null, PackLoadRequest.Status.PENDING, 0, 1000)
            .requests()
            .stream()
            .map(PackLoadRequest::packId)
            .filter(id -> id.startsWith("plr-pending"))
            .toList();
        assertThat(ids).containsExactly("plr-pending", "plr-pending-other");
        assertThatThrownBy(() -> requests.list(null, null, -1, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> requests.list(null, null, 0, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 고친_Pack_의_요청은_앞의_버전과_바뀔_수를_담고_틀린_Pack_과_바뀐_것이_없는_Pack_은_요청하지_못한다() throws IOException {
        Path first = pack("plr-update", "1", "ex:A a owl:Class ; rdfs:label \"가\" .");
        loader.load(first, REQUESTED_AT, List.of(), "처음-적재한-사람");

        // 바뀐 것이 없다.
        PackLoadCheck unchanged = loader.check(first, REQUESTED_AT, List.of());
        assertThat(unchanged.outcome()).isEqualTo(PackLoadResult.Outcome.UNCHANGED);
        assertThatThrownBy(() -> requests.request(unchanged, "올린-사람", REQUESTED_AT)).isInstanceOf(IllegalArgumentException.class);
        // 내용을 고치고 버전을 올리지 않았다: 적재와 같은 까닭으로 받지 않는다.
        Path sameVersion = pack("plr-update", "1", "ex:A a owl:Class ; rdfs:label \"가나\" .");
        assertThatThrownBy(() -> loader.check(sameVersion, REQUESTED_AT, List.of())).isInstanceOf(PackChangeRejectedException.class);
        // 틀린 Pack.
        Path broken = pack("plr-update", "2", "ex:A a owl:Class .");
        assertThatThrownBy(() -> loader.check(broken, REQUESTED_AT, List.of())).isInstanceOf(PackInvalidException.class);
        // 없는 폴더.
        assertThatThrownBy(() -> loader.check(temp.resolve("없는-폴더"), REQUESTED_AT, List.of()))
            .isInstanceOf(PackInvalidException.class);

        Path second = pack("plr-update", "2", "ex:A a owl:Class ; rdfs:label \"가나\" .");
        PackLoadCheck check = loader.check(second, REQUESTED_AT, List.of());
        assertThat(check.outcome()).isEqualTo(PackLoadResult.Outcome.UPDATED);
        assertThat(check.previousVersion()).isEqualTo("1");
        assertThat(check.changeCount()).isPositive();
        PackLoadRequest made = requests.request(check, "올린-사람", REQUESTED_AT);
        assertThat(made.previousVersion()).isEqualTo("1");
        assertThat(made.packVersion()).isEqualTo("2");
        assertThat(made.changeCount()).isEqualTo(check.changeCount());
        // 승인 전에는 앞의 정의가 그대로다.
        assertThat(definitions.find("plr-update").orElseThrow().packVersion()).isEqualTo("1");

        assertThat(loader.loadApproved(second, DECIDED_AT, List.of(), 1, "승인한-사람").outcome())
            .isEqualTo(PackLoadResult.Outcome.UPDATED);
        assertThat(definitions.find("plr-update").orElseThrow().packVersion()).isEqualTo("2");
        List<PackLoad> history = loads.history("plr-update", 0, 10).loads();
        assertThat(history).extracting(PackLoad::approvedBy).containsExactly("승인한-사람", null);
        assertThat(requests.find("plr-update", 1).orElseThrow().loadSeq()).isEqualTo(2);
    }

    @Test
    void 누가_했는지가_틀리면_받지_않고_저장소는_승인한_사람이_올린_사람과_같은_줄을_받지_않는다() throws IOException {
        Path dir = pack("plr-actor", "1", "ex:A a owl:Class ; rdfs:label \"가\" .");
        PackLoadCheck check = loader.check(dir, REQUESTED_AT, List.of());

        for (String bad : new String[] { null, "", "  ", "가".repeat(201), "a\u0000b" }) {
            assertThatThrownBy(() -> requests.request(check, bad, REQUESTED_AT)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> requests.reject("plr-actor", 1, bad, DECIDED_AT)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> loader.loadApproved(dir, DECIDED_AT, List.of(), 1, bad))
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(requests.list("plr-actor", null, 0, 10).total()).isZero();

        // 스키마가 마지막으로 지킨다.
        requests.request(check, "올린-사람", REQUESTED_AT);
        assertThatThrownBy(() -> jdbc.update("""
                update pack_load_request set status = 'APPROVED', decided_at = requested_at, decided_by = requested_by
                 where pack_id = 'plr-actor' and seq = 1
                """)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    // ── 도우미 ──────────────────────────────────────────────────

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call,
            PackLoadRequestRejectedException.Reason reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(PackLoadRequestRejectedException.class, e -> {
            assertThat(e.reason()).isEqualTo(reason);
            assertThat(e.getMessage()).isNotBlank();
        });
    }

    /** 가장 작은 Pack 의 폴더를 만든다. 같은 식별자로 다시 부르면 다른 자리에 만든다. */
    private Path pack(String packId, String version, String ontologyBody) throws IOException {
        Path dir = temp.resolve(Integer.toHexString((version + ontologyBody).hashCode())).resolve(packId);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("pack.ttl"),
                PREFIXES + "<urn:tabnit:pack:" + packId + ":> a tabnit:Pack ; tabnit:packId \"" + packId + "\" ; rdfs:label \"이름표 "
                        + packId + "\" ; tabnit:packVersion \"" + version + "\" ; tabnit:formatVersion 1 ; tabnit:defaultMaxDepth 2 .\n",
                StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("ontology.ttl"), PREFIXES + "@prefix ex: <urn:tabnit:pack:" + packId + ":> .\n" + ontologyBody
                + "\n", StandardCharsets.UTF_8);
        // 제약 파일은 반드시 있어야 한다 (D2 AD-393). 제약이 없는 Pack 은 빈 파일을 둔다.
        Files.writeString(dir.resolve("constraints.ttl"), "", StandardCharsets.UTF_8);
        return dir;
    }
}
