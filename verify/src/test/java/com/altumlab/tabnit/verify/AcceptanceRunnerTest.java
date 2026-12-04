package com.altumlab.tabnit.verify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T-11: 합격 기준의 시험을 돌리는 실행기의 일반 시험. 어느 Pack 과도 무관하다 (D4 1절: 시험은 두 겹이다).
 *
 * <p>제품을 띄우지 않는다. 정답 파일과 제품의 답은 이 시험이 지어낸다. 제품을 실제로 띄워 묻는 것은
 * bash verify/acceptance.sh 가 한다.
 */
class AcceptanceRunnerTest {

    @TempDir
    Path temp;

    // ── 기능 하나의 결과 ──────────────────────────────────────────────

    @Test
    void 기능은_모든_부분에_확인이_있고_모두_통과할_때만_통과다() {
        assertThat(AcceptanceMain.state(true, 2, 0, 0, false)).isEqualTo(AcceptanceMain.State.PASSED);
        // 통과한 확인이 있어도 쓰지 못한 부분이나 아직 통과하지 않는 확인이 남으면 통과가 아니다.
        assertThat(AcceptanceMain.state(true, 2, 0, 1, false)).isEqualTo(AcceptanceMain.State.PARTIAL);
        assertThat(AcceptanceMain.state(true, 1, 1, 0, false)).isEqualTo(AcceptanceMain.State.PARTIAL);
        assertThat(AcceptanceMain.state(true, 0, 1, 1, false)).isEqualTo(AcceptanceMain.State.PARTIAL);
        assertThat(AcceptanceMain.state(true, 0, 2, 0, false)).isEqualTo(AcceptanceMain.State.NOT_YET);
        assertThat(AcceptanceMain.state(true, 0, 0, 1, false)).isEqualTo(AcceptanceMain.State.UNWRITTEN);
        assertThat(AcceptanceMain.state(false, 0, 0, 0, false)).isEqualTo(AcceptanceMain.State.NO_CRITERION);
    }

    @Test
    void 통과해야_하는_확인이_실패하거나_표시한_확인이_통과하면_다른_것과_무관하게_실패다() {
        assertThat(AcceptanceMain.state(true, 5, 0, 0, true)).isEqualTo(AcceptanceMain.State.FAILED);
        assertThat(AcceptanceMain.state(true, 0, 3, 2, true)).isEqualTo(AcceptanceMain.State.FAILED);
        assertThat(AcceptanceMain.state(false, 0, 0, 0, true)).isEqualTo(AcceptanceMain.State.FAILED);
    }

    // ── 정답 파일 ────────────────────────────────────────────────────

    @Test
    void 정답_파일의_기능과_확인과_쓰지_못한_부분을_읽는다() throws IOException {
        AcceptanceFile file = AcceptanceFile.read(write("9-1.yaml", """
                feature: "9-1"
                title: 지어낸 기능
                criterion: 지어낸 기준
                scenario: S-01
                users: [ { loginId: someone, roles: [ FIELD_OFFICER, DATA_MANAGER ] } ]
                checks:
                  - id: 9-1-a
                    title: 통과해야 하는 확인
                    kind: questions
                    status: pass
                    confirmed: "2026-03-01"
                    ids: [ Q-01 ]
                    sources: [ "data/a.csv 2행" ]
                  - id: 9-1-b
                    title: 아직 통과하지 않는 확인
                    kind: seam
                    status: not-yet
                    reason: 길이 없다
                    seam: 어떤-일
                    input: { a: 1 }
                    expect: { b: 2 }
                    sources: [ "data/a.csv 3행" ]
                unwritten:
                  - { part: 남은 부분, reason: 정해지지 않았다, questions: [ 8, 15 ] }
                """));
        assertThat(file.feature()).isEqualTo("9-1");
        assertThat(file.users()).containsExactly(new AcceptanceFile.User("someone", List.of("DATA_MANAGER", "FIELD_OFFICER")));
        assertThat(file.checks()).extracting(AcceptanceFile.Check::id).containsExactly("9-1-a", "9-1-b");
        assertThat(file.checks().get(1).status()).isEqualTo(AcceptanceFile.NOT_YET);
        assertThat(file.checks().get(1).reason()).isEqualTo("길이 없다");
        assertThat(file.checks().get(0).sources()).containsExactly("data/a.csv 2행");
        // 확정한 날이 있는 확인은 대표가 확정한 것이고, 없는 확인은 초안이다.
        assertThat(file.checks().get(0).confirmed()).isEqualTo("2026-03-01");
        assertThat(file.checks().get(1).confirmed()).isNull();
        assertThat(file.unwritten().get(0).questions()).containsExactly(8, 15);
    }

    @Test
    void 기준의_줄이_없는_기능은_확인_없이_읽힌다() throws IOException {
        AcceptanceFile file = AcceptanceFile.read(write("9-2.yaml", """
                feature: "9-2"
                title: 기준이 없는 기능
                criterion: null
                scenario: S-01
                """));
        assertThat(file.criterion()).isNull();
        assertThat(file.checks()).isEmpty();
    }

    @Test
    void 틀린_정답_파일은_무엇이_틀렸는지_알리며_거부한다() throws IOException {
        String head = "feature: \"9-3\"\ntitle: t\ncriterion: c\nscenario: S-01\nchecks:\n";
        // 출처가 없는 정답은 받지 않는다: 어느 파일의 어느 행에서 나왔는지 적어야 한다.
        String ask = "kind: questions, ids: [ Q-01 ]";
        assertThatThrownBy(() -> AcceptanceFile.read(write("9-3.yaml", head + "  - { id: 9-3-a, title: t, " + ask + ", status: pass }\n")))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("sources");
        // 종류를 모르거나, 그 종류에 있어야 할 항목이 없거나 비어 있으면 받지 않는다: 빈 것끼리 같다고 통과하지 않게.
        assertThatThrownBy(() -> AcceptanceFile
            .read(write("9-3.yaml", head + "  - { id: 9-3-a, title: t, kind: 없는-종류, status: pass, sources: [ s ] }\n")))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("없는-종류");
        assertThatThrownBy(() -> AcceptanceFile
            .read(write("9-3.yaml", head + "  - { id: 9-3-a, title: t, kind: questions, ids: [], status: pass, sources: [ s ] }\n")))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("ids");
        assertThatThrownBy(() -> AcceptanceFile.read(write("9-3.yaml",
                head + "  - { id: 9-3-a, title: t, kind: entity-search, entityType: T, asOf: 2026-01-01, expect: {}, status: pass, sources: [ s ] }\n")))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("expect.keys");
        assertThatThrownBy(() -> AcceptanceFile.read(write("9-3.yaml",
                head + "  - { id: 9-3-a, title: t, kind: role-table, usersByRole: { a: b }, rows: [], status: pass, sources: [ s ] }\n")))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("rows");
        assertThatThrownBy(() -> AcceptanceFile.read(write("9-3.yaml",
                head + "  - { id: 9-3-a, title: t, " + ask + ", status: pass, confirmed: 확정함, sources: [ s ] }\n")))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("confirmed");
        // 파일의 이름은 기능의 번호다.
        assertThatThrownBy(() -> AcceptanceFile.read(write("다른-이름.yaml", head)))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("9-3.yaml");
        // 아직 통과하지 않는 확인은 까닭을 적어야 한다.
        assertThatThrownBy(() -> AcceptanceFile
            .read(write("9-3.yaml", head + "  - { id: 9-3-a, title: t, " + ask + ", status: not-yet, sources: [ s ] }\n")))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("reason");
        assertThatThrownBy(() -> AcceptanceFile
            .read(write("9-3.yaml", head + "  - { id: 9-3-a, title: t, " + ask + ", status: skip, sources: [ s ] }\n")))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("status");
        // 확인의 번호는 기능의 번호로 시작한다.
        assertThatThrownBy(() -> AcceptanceFile
            .read(write("9-3.yaml", head + "  - { id: 8-1-a, title: t, " + ask + ", status: pass, sources: [ s ] }\n")))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("8-1-a");
        // 기준의 글이 없는데 확인이 있으면 틀린 것이다.
        assertThatThrownBy(() -> AcceptanceFile.read(write("9-3.yaml", "feature: \"9-3\"\ntitle: t\nscenario: S-01\nchecks:\n"
                + "  - { id: 9-3-a, title: t, " + ask + ", status: pass, sources: [ s ] }\n")))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("criterion");
        assertThatThrownBy(() -> AcceptanceFile.read(write("9-3.yaml", "- 목록\n"))).isInstanceOf(QuestionFileException.class);
        assertThatThrownBy(() -> AcceptanceFile.read(this.temp.resolve("없는-파일.yaml"))).isInstanceOf(QuestionFileException.class);
    }

    // ── 확인 ────────────────────────────────────────────────────────

    @Test
    void 제품에_길이_없는_확인은_통과하지_못하고_까닭을_알린다() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("seam", "어떤-일");
        body.put("input", Map.of("a", 1));
        body.put("expect", Map.of("b", 2));
        AcceptanceFile.Check check = new AcceptanceFile.Check("9-4-a", "t", "seam", AcceptanceFile.NOT_YET, "길이 없다", List.of("s"), body);
        AcceptanceChecks.Outcome outcome = AcceptanceChecks.run(check, null);
        assertThat(outcome.passed()).isFalse();
        // 길이 없는 것은 견주지 못한 것이 아니다: '아직 통과하지 않음'으로 넘어간다.
        assertThat(outcome.broken()).isFalse();
        assertThat(AcceptanceChecks.verdict(check.status(), outcome)).isEqualTo(AcceptanceChecks.Verdict.NOT_YET);
        assertThat(outcome.detail()).contains("제품에 이 길이 없습니다").contains("어떤-일");
    }

    @Test
    void 모르는_종류나_돌리다_멈춘_확인은_견주지_못한_것이다() {
        AcceptanceFile.Check unknown = new AcceptanceFile.Check("9-5-a", "t", "없는-종류", AcceptanceFile.NOT_YET, "r", List.of("s"), Map.of());
        assertThat(AcceptanceChecks.run(unknown, null).broken()).isTrue();
        // 기댈 것 (제품) 없이 돌리면 멈춘다: 정답과 다른 것으로 치지 않는다.
        AcceptanceFile.Check stopped = new AcceptanceFile.Check("9-5-b", "t", "pack-loaded", AcceptanceFile.NOT_YET, "r", List.of("s"),
                Map.of("expect", Map.of("packVersion", "1.0.0")));
        AcceptanceChecks.Outcome outcome = AcceptanceChecks.run(stopped, null);
        assertThat(outcome.passed()).isFalse();
        assertThat(outcome.broken()).isTrue();
    }

    // ── 표시와 결과 (D2 AD-461: 표시한 확인이 통과하면 표시를 떼어야 한다) ───────────────

    @Test
    void 통과해야_하는_확인은_통과하면_좋고_실패하면_실행이_실패한다() {
        assertThat(AcceptanceChecks.verdict(AcceptanceFile.PASS, AcceptanceChecks.Outcome.pass())).isEqualTo(AcceptanceChecks.Verdict.OK);
        assertThat(AcceptanceChecks.verdict(AcceptanceFile.PASS, AcceptanceChecks.Outcome.fail("다르다")))
            .isEqualTo(AcceptanceChecks.Verdict.REGRESSED);
    }

    @Test
    void 아직_통과하지_않는_확인은_달라서_실패하면_넘어가고_통과하면_실행이_실패한다() {
        assertThat(AcceptanceChecks.verdict(AcceptanceFile.NOT_YET, AcceptanceChecks.Outcome.fail("다르다")))
            .isEqualTo(AcceptanceChecks.Verdict.NOT_YET);
        assertThat(AcceptanceChecks.verdict(AcceptanceFile.NOT_YET, AcceptanceChecks.Outcome.pass()))
            .isEqualTo(AcceptanceChecks.Verdict.UNEXPECTED_PASS);
    }

    @Test
    void 견주지_못한_확인은_표시가_무엇이든_실행이_실패한다() {
        AcceptanceChecks.Outcome broken = AcceptanceChecks.Outcome.broken("제품을 띄우지 못했다");
        assertThat(AcceptanceChecks.verdict(AcceptanceFile.NOT_YET, broken)).isEqualTo(AcceptanceChecks.Verdict.BROKEN);
        assertThat(AcceptanceChecks.verdict(AcceptanceFile.PASS, broken)).isEqualTo(AcceptanceChecks.Verdict.BROKEN);
    }

    // ── 야간에서만 도는 확인 (카드 T-12, D2 AD-520): 결과 파일을 읽는다 ─────────────────────

    private static AcceptanceFile.Check nightly() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("result", "backup-restore");
        body.put("expect", Map.of("result", "pass"));
        return new AcceptanceFile.Check("9-6-a", "t", "nightly-result", AcceptanceFile.NIGHTLY, "설치한 것으로만 돈다", List.of("s"), body);
    }

    private Path result(String json) throws IOException {
        Path dir = Files.createDirectories(this.temp.resolve("nightly"));
        Files.writeString(dir.resolve("backup-restore-result.json"), json, StandardCharsets.UTF_8);
        return dir;
    }

    private static final String GOOD = """
            { "check": "backup-restore", "result": "pass", "commit": "abc123", "dirty": false, "version": "0.0.1",
              "ranAt": "2026-12-04T17:00:00Z", "tables": 40, "rows": 1234, "changedTables": ["alpha", "beta"],
              "audit": { "table": "audit_log", "rowsAtBackup": 30, "addedByRestore": 1 }, "differences": [] }
            """;

    @Test
    void 야간의_결과를_주지_않은_실행에서는_미뤄지고_실행도_실패하지_않으며_기능은_통과로_세지_않는다() {
        AcceptanceChecks.Outcome outcome = AcceptanceChecks.nightlyResult(nightly(), null, null);
        assertThat(outcome.passed()).isFalse();
        assertThat(outcome.broken()).isFalse();
        assertThat(outcome.deferred()).isTrue();
        assertThat(outcome.detail()).contains("TABNIT_NIGHTLY_RESULTS");
        assertThat(AcceptanceChecks.verdict(AcceptanceFile.NIGHTLY, outcome)).isEqualTo(AcceptanceChecks.Verdict.DEFERRED);
        // 미뤄진 확인이 하나라도 있으면 그 기능은 통과가 아니다. 실패도 아니다.
        assertThat(AcceptanceMain.state(true, 0, 0, 0, 1, false)).isEqualTo(AcceptanceMain.State.NIGHTLY);
        assertThat(AcceptanceMain.state(true, 2, 0, 0, 1, false)).isEqualTo(AcceptanceMain.State.NIGHTLY);
        assertThat(AcceptanceMain.state(true, 2, 0, 0, 0, false)).isEqualTo(AcceptanceMain.State.PASSED);
        assertThat(AcceptanceMain.state(true, 0, 0, 0, 1, true)).isEqualTo(AcceptanceMain.State.FAILED);
    }

    @Test
    void 야간의_결과가_통과이면_통과하고_그_커밋의_것이_아니면_통과가_아니다() throws IOException {
        Path dir = result(GOOD);
        AcceptanceChecks.Outcome outcome = AcceptanceChecks.nightlyResult(nightly(), dir, null);
        assertThat(outcome.passed()).isTrue();
        assertThat(AcceptanceChecks.verdict(AcceptanceFile.NIGHTLY, outcome)).isEqualTo(AcceptanceChecks.Verdict.OK);
        assertThat(AcceptanceChecks.nightlyResult(nightly(), dir, "abc123").passed()).isTrue();

        // 다른 커밋에서 돌린 결과를 읽은 것이다: 지금의 코드를 확인한 것이 아니다.
        AcceptanceChecks.Outcome stale = AcceptanceChecks.nightlyResult(nightly(), dir, "ffff999");
        assertThat(stale.passed()).isFalse();
        assertThat(stale.deferred()).isFalse();
        assertThat(stale.detail()).contains("abc123").contains("ffff999");
        assertThat(AcceptanceChecks.verdict(AcceptanceFile.NIGHTLY, stale)).isEqualTo(AcceptanceChecks.Verdict.REGRESSED);
    }

    @Test
    void 야간의_결과가_실패이거나_결과_파일이_없으면_실행이_실패하고_다른_표를_알린다() throws IOException {
        Path failed = result(GOOD.replace("\"pass\"", "\"fail\"")
            .replace("\"differences\": []", "\"differences\": [ { \"table\": \"alpha\", \"what\": \"내용의 해시가 다릅니다\" } ]"));
        AcceptanceChecks.Outcome outcome = AcceptanceChecks.nightlyResult(nightly(), failed, null);
        assertThat(outcome.passed()).isFalse();
        assertThat(outcome.broken()).isFalse();
        assertThat(outcome.deferred()).isFalse();
        assertThat(outcome.detail()).contains("alpha").contains("내용의 해시가 다릅니다");
        assertThat(AcceptanceChecks.verdict(AcceptanceFile.NIGHTLY, outcome)).isEqualTo(AcceptanceChecks.Verdict.REGRESSED);

        // 결과를 읽으라고 했는데 파일이 없다: 야간의 스크립트가 끝까지 돌지 못한 것이다. 미루지 않는다.
        AcceptanceChecks.Outcome missing = AcceptanceChecks.nightlyResult(nightly(), Files.createDirectories(this.temp.resolve("빈-폴더")), null);
        assertThat(missing.passed()).isFalse();
        assertThat(missing.deferred()).isFalse();
        assertThat(missing.detail()).contains("backup-restore-result.json");
        assertThat(AcceptanceChecks.verdict(AcceptanceFile.NIGHTLY, missing)).isEqualTo(AcceptanceChecks.Verdict.REGRESSED);
    }

    @Test
    void 야간의_결과_파일이_틀렸으면_통과로_읽지_않는다() throws IOException {
        // 통과라고 적혔지만 다른 것이 적혀 있거나, 바꾼 것이 없었거나, 다른 확인의 결과다.
        for (String wrong : List.of(
                GOOD.replace("\"differences\": []", "\"differences\": [ { \"table\": \"a\", \"what\": \"w\" } ]"),
                GOOD.replace("[\"alpha\", \"beta\"]", "[]"), GOOD.replace("\"check\": \"backup-restore\"", "\"check\": \"다른-확인\""),
                GOOD.replace("\"result\": \"pass\"", "\"result\": \"모름\""), "{ 깨진", "[]")) {
            AcceptanceChecks.Outcome outcome = AcceptanceChecks.nightlyResult(nightly(), result(wrong), null);
            assertThat(outcome.passed()).as(wrong).isFalse();
            assertThat(outcome.deferred()).as(wrong).isFalse();
        }
    }

    @Test
    void 야간의_표시와_야간의_종류는_함께만_쓴다() throws IOException {
        String head = "feature: \"9-7\"\ntitle: t\ncriterion: c\nscenario: S-01\nchecks:\n";
        String ask = "kind: nightly-result, result: backup-restore, expect: { result: pass }, sources: [ s ]";
        AcceptanceFile file = AcceptanceFile
            .read(write("9-7.yaml", head + "  - { id: 9-7-a, title: t, " + ask + ", status: nightly, reason: 설치한 것으로만 돈다 }\n"));
        assertThat(file.checks().get(0).status()).isEqualTo(AcceptanceFile.NIGHTLY);
        // 까닭이 없다, 야간의 종류인데 표시가 다르다, 야간의 표시인데 종류가 다르다.
        assertThatThrownBy(() -> AcceptanceFile.read(write("9-7.yaml", head + "  - { id: 9-7-a, title: t, " + ask + ", status: nightly }\n")))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("reason");
        assertThatThrownBy(() -> AcceptanceFile.read(write("9-7.yaml", head + "  - { id: 9-7-a, title: t, " + ask + ", status: pass }\n")))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("nightly");
        assertThatThrownBy(() -> AcceptanceFile.read(write("9-7.yaml",
                head + "  - { id: 9-7-a, title: t, kind: questions, ids: [ CQ-01 ], sources: [ s ], status: nightly, reason: r }\n")))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("nightly");
    }

    @Test
    void 야간의_표시가_아닌_확인은_미뤄질_수_없다() {
        AcceptanceChecks.Outcome deferred = AcceptanceChecks.Outcome.deferred("미룬다");
        assertThat(AcceptanceChecks.verdict(AcceptanceFile.PASS, deferred)).isEqualTo(AcceptanceChecks.Verdict.BROKEN);
        assertThat(AcceptanceChecks.verdict(AcceptanceFile.NOT_YET, deferred)).isEqualTo(AcceptanceChecks.Verdict.BROKEN);
        assertThat(AcceptanceChecks.verdict(AcceptanceFile.NIGHTLY, AcceptanceChecks.Outcome.broken("멈췄다")))
            .isEqualTo(AcceptanceChecks.Verdict.BROKEN);
    }

    @Test
    void 파일의_행은_따옴표_안의_줄바꿈과_끝의_빈_줄을_세지_않는다() {
        assertThat(AcceptanceChecks.csvRecords("")).isZero();
        assertThat(AcceptanceChecks.csvRecords("a,b\n")).isEqualTo(1);
        assertThat(AcceptanceChecks.csvRecords("a,b\n1,2\n3,4")).isEqualTo(3);
        assertThat(AcceptanceChecks.csvRecords("a,b\r\n1,\"둘째\n줄\"\r\n\r\n")).isEqualTo(2);
        assertThat(AcceptanceChecks.csvRecords("\uFEFFa,b\n1,\"따옴표 \"\"안\"\"\"\n")).isEqualTo(2);
    }

    @Test
    void 고칠_글이_없거나_둘이면_Pack_의_사본을_고치지_않고_알린다() throws IOException {
        Path pack = Files.createDirectories(this.temp.resolve("pack"));
        Files.writeString(pack.resolve("a.ttl"), "하나 둘 둘", StandardCharsets.UTF_8);
        Map<String, String> before = AcceptanceChecks.applyEdits(List.of(Map.of("file", "a.ttl", "find", "하나", "replace", "셋")), pack);
        assertThat(Files.readString(pack.resolve("a.ttl"))).isEqualTo("셋 둘 둘");
        assertThat(before).containsEntry("a.ttl", "하나 둘 둘");
        assertThatThrownBy(() -> AcceptanceChecks.applyEdits(List.of(Map.of("file", "a.ttl", "find", "둘", "replace", "x")), pack))
            .isInstanceOf(IOException.class).hasMessageContaining("둘 이상");
        assertThatThrownBy(() -> AcceptanceChecks.applyEdits(List.of(Map.of("file", "a.ttl", "find", "없다", "replace", "x")), pack))
            .isInstanceOf(IOException.class);
        // Pack 폴더 밖의 파일은 고치지 않는다.
        Files.writeString(this.temp.resolve("밖.ttl"), "하나", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> AcceptanceChecks.applyEdits(List.of(Map.of("file", "../밖.ttl", "find", "하나", "replace", "x")), pack))
            .isInstanceOf(IOException.class);
        assertThat(Files.readString(this.temp.resolve("밖.ttl"))).isEqualTo("하나");
        assertThat(Files.readString(pack.resolve("a.ttl"))).isEqualTo("셋 둘 둘");
    }

    // ── 규격 파일과의 대조 ─────────────────────────────────────────────

    private OpenApiShape shape() throws IOException {
        return new OpenApiShape(write("openapi.yaml", """
                paths:
                  /things:
                    get:
                      operationId: listThings
                      responses:
                        '200':
                          content:
                            application/json:
                              schema: { $ref: '#/components/schemas/ThingList' }
                components:
                  schemas:
                    ThingList:
                      type: object
                      required: [ asOf, total, things ]
                      properties:
                        asOf: { type: string, format: date }
                        total: { type: integer }
                        note: { type: [ string, 'null' ] }
                        things:
                          type: array
                          items: { $ref: '#/components/schemas/Thing' }
                    Thing:
                      type: object
                      required: [ id, kind ]
                      properties:
                        id: { type: string }
                        kind: { type: string, enum: [ A, B ] }
                        owner:
                          oneOf:
                            - { $ref: '#/components/schemas/Owner' }
                            - { type: 'null' }
                    Owner:
                      type: object
                      required: [ name ]
                      properties:
                        name: { type: string }
                """));
    }

    private static Map<String, Object> thing(String id, Object kind, Object owner) {
        Map<String, Object> thing = new LinkedHashMap<>();
        thing.put("id", id);
        thing.put("kind", kind);
        thing.put("owner", owner);
        return thing;
    }

    private static Map<String, Object> reply(Object asOf, Object total, List<?> things) {
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("asOf", asOf);
        reply.put("total", total);
        reply.put("note", null);
        reply.put("things", things);
        return reply;
    }

    @Test
    void 규격의_모양과_맞는_답은_어긋난_곳이_없다() throws IOException {
        assertThat(shape().mismatches("listThings", reply("2026-03-01", 2, List.of(thing("a", "A", null), thing("b", "B", Map.of("name", "n"))))))
            .isEmpty();
        assertThat(shape().mismatches("listThings", reply("2026-03-01", 0, List.of()))).isEmpty();
    }

    @Test
    void 필수_항목과_형식과_열거_값과_날짜의_꼴이_어긋나면_어디인지_알린다() throws IOException {
        Map<String, Object> missing = reply("2026-03-01", 1, List.of());
        missing.remove("total");
        assertThat(shape().mismatches("listThings", missing)).anyMatch(line -> line.contains("total"));
        assertThat(shape().mismatches("listThings", reply("2026-03-01", "하나", List.of()))).anyMatch(line -> line.contains("$.total"));
        assertThat(shape().mismatches("listThings", reply("3월 1일", 1, List.of()))).anyMatch(line -> line.contains("$.asOf"));
        assertThat(shape().mismatches("listThings", reply("2026-03-01", 1, List.of(thing("a", "C", null)))))
            .anyMatch(line -> line.contains("$.things[0].kind"));
        // 여럿 가운데 하나 (oneOf): 어느 것과도 맞지 않는다.
        assertThat(shape().mismatches("listThings", reply("2026-03-01", 1, List.of(thing("a", "A", Map.of("이름", "n"))))))
            .anyMatch(line -> line.contains("$.things[0].owner"));
        // null 을 받지 않는 항목의 null.
        assertThat(shape().mismatches("listThings", reply(null, 1, List.of()))).anyMatch(line -> line.contains("$.asOf"));
        assertThat(shape().mismatches("listThings", List.of())).isNotEmpty();
    }

    @Test
    void 규격에_없는_것을_물으면_맞는_것으로_치지_않는다() throws IOException {
        assertThat(shape().mismatches("없는-것", reply("2026-03-01", 1, List.of()))).isNotEmpty();
    }

    private Path write(String name, String text) throws IOException {
        Path file = this.temp.resolve(name);
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }
}
