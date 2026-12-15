package com.altumlab.tabnit.verify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * N-08: 회귀 질문 (기능 7-7, D4 3절 "회귀 질문")의 일반 시험. 어느 Pack 과도 무관하다.
 *
 * <p>제품도 모델도 띄우지 않는다. 제품의 답과 모델의 답은 이 시험이 지어내 넘긴다. 모든 이름과 값은 지어낸 것이다.
 * 제품을 실제로 띄워 만들고 고정하고 돌리는 것은 {@link RegressionRunTest} 가 본다.
 */
class RegressionTest {

    private static final String PACK = "p";

    @TempDir
    Path temp;

    // ── 지어낸 제품 ───────────────────────────────────────────────

    private static Map<String, Object> row(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }

    /** 지어낸 제품. 답을 바꿔 끼울 수 있다. */
    private static final class Fake implements Product {

        Object relations = row("relations", List.of(row("relationType", "relatesTo", "sourceEntityId", "p|TypeA|007",
                "targetEntityId", "p|TypeB|a\\|b", "validFrom", "2026-01-01", "validTo", null)));

        Object map = row("nodes", List.of(row("entityId", "p|TypeA|007", "depth", 0), row("entityId", "p|TypeB|a\\|b", "depth", 1)),
                "edges", List.of(row("relationType", "relatesTo", "sourceEntityId", "p|TypeA|007", "targetEntityId", "p|TypeB|a\\|b",
                        "validFrom", "2026-01-01", "validTo", "2026-06-01")),
                "totalNodes", 2, "truncated", false, "reachedDepth", 1);

        Object values = row("values", List.of(row("attributeName", "flag", "value", "true", "validFrom", "2026-01-01", "validTo", null),
                row("attributeName", "note", "value", "yes", "validFrom", "2026-03-01", "validTo", "2026-06-01")));

        Object impact = row("targets",
                List.of(row("entityId", "p|TypeB|a\\|b", "depth", 1, "path", row("startEntityId", "p|TypeA|007", "asOf", "2026-03-01",
                        "steps", List.of(row("relationType", "relatesTo", "sourceEntityId", "p|TypeA|007", "targetEntityId",
                                "p|TypeB|a\\|b"))))),
                "countsByType", List.of(row("entityType", "TypeB", "count", 1)), "countsByDepth", List.of(row("depth", 1, "count", 1)),
                "truncated", false);

        Object actions = row("actions", List.of(row("ruleNo", "R-1", "priority", "HIGH", "target", row("entityId", "p|TypeB|a\\|b"),
                "dueDate", "2026-03-15", "assignee", null,
                "basis", row("entity", row("entityId", "p|TypeA|007"), "inputSourceId", "source-a", "editionNo", 2))));

        int status = 200;

        @Override
        public Reply relations(String entityId, LocalDate asOf) {
            return new Reply(this.status, this.relations);
        }

        @Override
        public Reply relationMap(String entityId, LocalDate asOf, int depth) {
            return new Reply(this.status, this.map);
        }

        @Override
        public Reply attributeValues(String entityId, LocalDate asOf) {
            return new Reply(this.status, this.values);
        }

        @Override
        public Reply impactScope(String changeEventId) {
            return new Reply("ce-2".equals(changeEventId) ? this.status : 404, this.impact);
        }

        @Override
        public Reply actions(String packId, String changeEventId) {
            return new Reply("ce-2".equals(changeEventId) ? this.status : 404, this.actions);
        }
    }

    /** 2단계에서 항목 [007, x|y] 가 바뀌었다. 바뀐 값이 하나 있다. */
    private static Map<Integer, Product.Reply> steps() {
        Map<Integer, Product.Reply> steps = new LinkedHashMap<>();
        steps.put(1, new Product.Reply(200, row("changes", List.of())));
        steps.put(2, new Product.Reply(200, row("changes", List.of(row("changeEventId", "ce-2", "itemKey", "007|x\\|y", "kind", "CHANGED",
                "changedValues", List.of(row("entityId", "p|TypeA|007", "attributeName", "limit", "before", null, "after", "0.7")))))));
        steps.put(3, new Product.Reply(409, row("code", "REJECTED")));
        return steps;
    }

    private static QuestionFile.Question asked(String id, String kind, Object... pairs) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", id);
        body.put("kind", kind);
        body.put("title", "지어낸 질문 " + id);
        body.putAll(row(pairs));
        return new QuestionFile.Question(id, kind, "지어낸 질문 " + id, body);
    }

    /** 여섯 종류를 하나씩 묻는다. 정답은 아직 없다. */
    private static List<QuestionFile.Question> six() {
        Map<String, Object> entity = row("type", "TypeA", "key", "007");
        Map<String, Object> change = row("step", "2", "itemKey", List.of("007", "x|y"));
        return List.of(asked("R-0001", Evaluator.RELATIONS, "asOf", "2026-02-01", "entity", entity),
                asked("R-0002", Evaluator.ATTRIBUTE_VALUES, "asOf", "2026-04-01", "entity", entity),
                asked("R-0003", Evaluator.RELATION_MAP, "asOf", "2026-02-01", "entity", entity, "depth", "1"),
                asked("R-0004", Evaluator.CHANGES, "step", "2"), asked("R-0005", Evaluator.IMPACT, "change", change),
                asked("R-0006", Evaluator.ACTIONS, "change", change));
    }

    private Path parentFile() throws IOException {
        Path file = this.temp.resolve("S-01.yaml");
        Files.writeString(file, """
                scenario:
                  id: S-01
                  title: 지어낸 시나리오
                  steps:
                    - { step: 1, inputSource: source-a, file: data/a1.csv, effectiveDate: 2026-01-01 }
                    - { step: 2, inputSource: source-a, file: data/a2.csv, effectiveDate: 2026-03-01 }
                    - { step: 3, inputSource: source-a, file: data/a3.csv, effectiveDate: 2026-06-01 }
                questions: []
                """, StandardCharsets.UTF_8);
        return file;
    }

    /** 엔진의 답을 붙여 파일로 쓰고 다시 읽는다. */
    private QuestionFile fixed(Product product, List<QuestionFile.Question> questions) throws IOException {
        List<QuestionFile.Question> answered = new ArrayList<>();
        for (QuestionFile.Question question : questions) {
            answered.add(RegressionFile.withExpect(question, RegressionAnswers.expect(PACK, product, question, steps())));
        }
        Path folder = Files.createDirectories(this.temp.resolve("regression"));
        Path file = folder.resolve("S-01.yaml");
        Files.writeString(file, RegressionFile.write("S-01", answered), StandardCharsets.UTF_8);
        return QuestionFile.readRegression(file, "regression/S-01.yaml", QuestionFile.read(parentFile()));
    }

    // ── 엔진의 답을 기준으로 옮긴다 ──────────────────────────────────

    @Test
    void 여섯_종류의_질문에_엔진의_답을_기준으로_붙이면_같은_답에는_모두_통과한다() throws IOException {
        Fake product = new Fake();

        QuestionFile file = fixed(product, six());

        assertThat(file.scenarioId()).isEqualTo("S-01");
        assertThat(file.steps()).hasSize(3);
        List<Evaluator.Result> results = new Evaluator(PACK, product).evaluate(file, steps());
        assertThat(results).extracting(Evaluator.Result::id)
            .containsExactly("R-0001", "R-0002", "R-0003", "R-0004", "R-0005", "R-0006");
        assertThat(results).allSatisfy(result -> assertThat(result.passed()).as(result.id() + " " + result.reason() + " 기대 "
                + result.expected() + " 실제 " + result.actual()).isTrue());
    }

    @Test
    void 기준에는_엔진이_준_것이_빠짐없이_든다() throws IOException {
        QuestionFile file = fixed(new Fake(), six());

        Map<String, Map<?, ?>> expects = new LinkedHashMap<>();
        file.questions().forEach(question -> expects.put(question.id(), (Map<?, ?>) question.body().get("expect")));
        // 개체는 유형과 키로 적는다. 키 안의 세로 막대도 그대로 돌아온다.
        assertThat(expects.get("R-0001").get("relations")).isEqualTo(List.of(row("type", "relatesTo", "source",
                row("type", "TypeA", "key", "007"), "target", row("type", "TypeB", "key", "a|b"), "validFrom", "2026-01-01",
                "validTo", null)));
        // 글자로 저장한 값은 글자 그대로다: yes 가 참으로, true 가 참거짓으로 바뀌지 않는다.
        assertThat(expects.get("R-0002").get("values")).isEqualTo(List.of(
                row("attribute", "flag", "value", "true", "validFrom", "2026-01-01", "validTo", null),
                row("attribute", "note", "value", "yes", "validFrom", "2026-03-01", "validTo", "2026-06-01")));
        // 적었을 때만 견주는 것도 모두 적는다: 달라지면 잡혀야 한다.
        assertThat(expects.get("R-0003").keySet().stream().map(String::valueOf).toList()).containsExactlyInAnyOrder("nodes", "edges",
                "totalNodes", "truncated", "reachedDepth");
        assertThat(expects.get("R-0004").get("changes")).isEqualTo(List.of(row("itemKey", List.of("007", "x|y"), "kind", "CHANGED",
                "changedValues", List.of(row("entity", row("type", "TypeA", "key", "007"), "attribute", "limit", "before", null,
                        "after", "0.7")))));
        assertThat(expects.get("R-0005").keySet().stream().map(String::valueOf).toList()).containsExactlyInAnyOrder("targets",
                "countsByType", "countsByDepth", "truncated");
        assertThat(((List<?>) expects.get("R-0006").get("actions")).get(0)).isEqualTo(row("rule", "R-1", "priority", "HIGH", "target",
                row("type", "TypeB", "key", "a|b"), "dueDate", "2026-03-15", "assignee", null, "basis",
                row("entity", row("type", "TypeA", "key", "007"), "inputSource", "source-a", "edition", "2")));
    }

    @Test
    void 고정한_뒤에_엔진의_답이_달라지면_그_질문이_실패하고_앞뒤의_답이_나온다() throws IOException {
        Fake product = new Fake();
        QuestionFile file = fixed(product, six());

        // 관계의 종료일, 관계 지도의 전체 수, 값, 영향 대상의 유형별 수, 조치의 담당자가 달라졌다.
        product.relations = row("relations", List.of(row("relationType", "relatesTo", "sourceEntityId", "p|TypeA|007",
                "targetEntityId", "p|TypeB|a\\|b", "validFrom", "2026-01-01", "validTo", "2026-09-01")));
        ((Map<String, Object>) product.map).put("totalNodes", 3);
        product.values = row("values", List.of());
        ((Map<String, Object>) product.impact).put("countsByType", List.of(row("entityType", "TypeB", "count", 2)));
        ((Map<String, Object>) ((List<?>) ((Map<?, ?>) product.actions).get("actions")).get(0)).put("assignee", "user-1");

        List<Evaluator.Result> results = new Evaluator(PACK, product).evaluate(file, steps());

        assertThat(results.stream().filter(result -> !result.passed()).map(Evaluator.Result::id).toList())
            .containsExactly("R-0001", "R-0002", "R-0003", "R-0005", "R-0006");
        Evaluator.Result first = results.get(0);
        assertThat(first.expected()).contains("validTo: null");
        assertThat(first.actual()).contains("validTo: 2026-09-01");
        String report = RegressionMain.report(PACK, "S-01", results, List.of());
        assertThat(report).startsWith("Pack: p   시나리오 S-01   회귀 통과 1 / 6").contains("  실패  R-0001").contains("기대: ")
            .contains("실제: ").doesNotContain("  통과  R-0004");
    }

    @Test
    void 엔진이_답하지_못한_물음은_기준으로_두지_않고_까닭을_알린다() {
        Fake product = new Fake();
        Map<String, Object> entity = row("type", "TypeA", "key", "007");
        // 판을 올리지 못한 단계, 그 단계에 없는 항목, 오류의 답.
        assertThatThrownBy(() -> RegressionAnswers.expect(PACK, product, asked("R-1", Evaluator.CHANGES, "step", "3"), steps()))
            .isInstanceOf(RegressionAnswers.Unanswerable.class).hasMessageContaining("3단계").hasMessageContaining("409");
        assertThatThrownBy(() -> RegressionAnswers.expect(PACK, product,
                asked("R-2", Evaluator.IMPACT, "change", row("step", "2", "itemKey", List.of("없는 항목"))), steps()))
            .isInstanceOf(RegressionAnswers.Unanswerable.class).hasMessageContaining("없는 항목");
        product.status = 404;
        assertThatThrownBy(() -> RegressionAnswers.expect(PACK, product,
                asked("R-3", Evaluator.RELATIONS, "asOf", "2026-02-01", "entity", entity), steps()))
            .isInstanceOf(RegressionAnswers.Unanswerable.class).hasMessageContaining("404");
        product.status = 200;
        // 다른 Pack 의 개체가 답에 섞여 있으면 유형과 키로 적을 수 없다.
        product.relations = row("relations", List.of(row("relationType", "relatesTo", "sourceEntityId", "other|TypeA|1",
                "targetEntityId", "p|TypeB|2", "validFrom", "2026-01-01", "validTo", null)));
        assertThatThrownBy(() -> RegressionAnswers.expect(PACK, product,
                asked("R-4", Evaluator.RELATIONS, "asOf", "2026-02-01", "entity", entity), steps()))
            .isInstanceOf(RegressionAnswers.Unanswerable.class).hasMessageContaining("other|TypeA|1");
        assertThatThrownBy(() -> RegressionAnswers.expect(PACK, product, asked("R-5", "no-such-kind"), steps()))
            .isInstanceOf(RegressionAnswers.Unanswerable.class).hasMessageContaining("no-such-kind");
    }

    // ── 파일로 쓰고 다시 읽는다 ─────────────────────────────────────

    @Test
    void 파일에_쓴_글자는_다시_읽어도_같은_글자다() throws IOException {
        List<String> tricky = Arrays.asList("007", "yes", "null", "~", "2026-01-01", "", " 앞에 빈칸", "a: b", "# 주석처럼", "- 목록처럼",
                "따옴표 ' 와 \"", "두 줄\n글자", "1.50", "true", "{a: 1}", "아주 긴 글 ".repeat(40));
        List<Object> values = new ArrayList<>();
        for (String value : tricky) {
            values.add(row("attribute", value, "value", value, "validFrom", "2026-01-01", "validTo", null));
        }
        QuestionFile.Question question = RegressionFile.withExpect(
                asked("R-0001", Evaluator.ATTRIBUTE_VALUES, "asOf", "2026-02-01", "entity", row("type", "007", "key", "null")),
                row("values", values));
        Path folder = Files.createDirectories(this.temp.resolve("regression"));
        Path file = folder.resolve("S-01.yaml");
        String written = RegressionFile.write("S-01", List.of(question));
        Files.writeString(file, written, StandardCharsets.UTF_8);

        QuestionFile read = QuestionFile.readRegression(file, "regression/S-01.yaml", QuestionFile.read(parentFile()));

        Map<String, Object> body = read.questions().get(0).body();
        assertThat(body.get("entity")).isEqualTo(row("type", "007", "key", "null"));
        List<?> back = (List<?>) ((Map<?, ?>) body.get("expect")).get("values");
        assertThat(back).hasSize(tricky.size());
        for (int i = 0; i < tricky.size(); i++) {
            assertThat(((Map<?, ?>) back.get(i)).get("value")).as("값 " + i).isEqualTo(tricky.get(i));
            assertThat(((Map<?, ?>) back.get(i)).get("validTo")).isNull();
        }
        // 같은 것을 다시 쓰면 같은 글이다. 머리에는 손으로 고치지 않는다는 말이 있다.
        assertThat(RegressionFile.write("S-01", List.of(question))).isEqualTo(written);
        assertThat(written).startsWith("# ").contains("regression-fix.sh");
        assertThat(RegressionFile.write("S-01", read.questions())).isEqualTo(written);
    }

    @Test
    void 파일에_그대로_적을_수_없는_글자가_든_질문은_적을_수_없다고_가린다() {
        // 제어 글자는 다른 모양 (binary)으로 적히고, NEL 은 줄바꿈으로 읽히고, 짝 없는 서러게이트는 쓰지 못한다.
        for (String bad : List.of("a\u0001", "a\u007f", "a\u0085b", "a\uD800b")) {
            QuestionFile.Question inValue = RegressionFile.withExpect(
                    asked("R-0001", Evaluator.ATTRIBUTE_VALUES, "asOf", "2026-02-01", "entity", row("type", "T", "key", "k")),
                    row("values", List.of(row("attribute", "a", "value", bad, "validFrom", "2026-01-01", "validTo", null))));
            QuestionFile.Question inKey = RegressionFile.withExpect(
                    asked("R-0001", Evaluator.RELATION_MAP, "asOf", "2026-02-01", "entity", row("type", "T", "key", "k"), "depth", "1"),
                    row("countsByType", row(bad, "1")));
            assertThat(RegressionFile.writable(inValue)).as("값").isFalse();
            assertThat(RegressionFile.writable(inKey)).as("키").isFalse();
        }
        QuestionFile.Question fine = RegressionFile.withExpect(
                asked("R-0001", Evaluator.ATTRIBUTE_VALUES, "asOf", "2026-02-01", "entity", row("type", "T", "key", "k")),
                row("values", List.of(row("attribute", "a", "value", "두 줄\n글자\t탭   😀", "validFrom", "2026-01-01", "validTo", null))));
        assertThat(RegressionFile.writable(fine)).isTrue();
    }

    @Test
    void 읽는_쪽의_한도를_넘는_파일은_쓰지_않고_알린다() {
        List<Object> values = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            values.add(row("attribute", "a" + i, "value", "가".repeat(10_000), "validFrom", "2026-01-01", "validTo", null));
        }
        QuestionFile.Question big = RegressionFile.withExpect(
                asked("R-0001", Evaluator.ATTRIBUTE_VALUES, "asOf", "2026-02-01", "entity", row("type", "T", "key", "k")),
                row("values", values));

        assertThatThrownBy(() -> RegressionFile.write("S-01", List.of(big))).isInstanceOf(QuestionFileException.class)
            .hasMessageContaining("너무 큽니다");
    }

    @Test
    void 빈칸만_다른_키는_다른_물음이다() {
        QuestionFile.Question one = asked("N-001", Evaluator.RELATIONS, "asOf", "2026-02-01", "entity", row("type", "T", "key", "A"));
        QuestionFile.Question other = asked("N-002", Evaluator.RELATIONS, "asOf", "2026-02-01", "entity", row("type", "T", "key", "A "));

        assertThat(RegressionProposals.key(one)).isNotEqualTo(RegressionProposals.key(other));
    }

    @Test
    void 틀린_회귀_질문_파일은_무엇이_틀렸는지_알린다() throws IOException {
        QuestionFile parent = QuestionFile.read(parentFile());
        Path folder = Files.createDirectories(this.temp.resolve("regression"));
        Path other = folder.resolve("other.yaml");
        Files.writeString(other, "scenario: S-02\nquestions:\n  - { id: R-1, kind: changes, step: 1, expect: { changes: [] } }\n");
        assertThatThrownBy(() -> QuestionFile.readRegression(other, "regression/other.yaml", parent))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("regression/other.yaml").hasMessageContaining("S-02")
            .hasMessageContaining("회귀 질문");
        Path empty = folder.resolve("empty.yaml");
        Files.writeString(empty, "scenario: S-01\nquestions: []\n");
        assertThatThrownBy(() -> QuestionFile.readRegression(empty, "regression/empty.yaml", parent))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("questions 가 비어");
        Path noExpect = folder.resolve("no-expect.yaml");
        Files.writeString(noExpect, "scenario: S-01\nquestions:\n  - { id: R-1, kind: changes, step: 1 }\n");
        assertThatThrownBy(() -> QuestionFile.readRegression(noExpect, "regression/no-expect.yaml", parent))
            .isInstanceOf(QuestionFileException.class).hasMessageContaining("R-1").hasMessageContaining("expect");
        // 오류의 문구에 폴더의 경로를 담지 않는다.
        assertThatThrownBy(() -> QuestionFile.readRegression(folder.resolve("없는 파일.yaml"), "regression/없는 파일.yaml", parent))
            .isInstanceOf(QuestionFileException.class)
            .satisfies(e -> assertThat(e.getMessage()).doesNotContain(this.temp.toString()));
    }

    @Test
    void 새로_고정하는_질문은_번호를_이어_받고_이미_있는_것과_같은_물음은_더하지_않는다() {
        Map<String, Object> entity = row("type", "TypeA", "key", "007");
        List<QuestionFile.Question> existing = List.of(
                RegressionFile.withExpect(asked("R-0002", Evaluator.RELATIONS, "asOf", "2026-02-01", "entity", entity),
                        row("relations", List.of())),
                RegressionFile.withExpect(asked("R-0009", Evaluator.CHANGES, "step", "2"), row("changes", List.of())));
        List<QuestionFile.Question> added = List.of(
                // 이미 있는 물음이다 (제목만 다르다).
                RegressionFile.withExpect(asked("N-001", Evaluator.RELATIONS, "entity", entity, "asOf", "2026-02-01"),
                        row("relations", List.of())),
                RegressionFile.withExpect(asked("N-002", Evaluator.RELATIONS, "asOf", "2026-03-01", "entity", entity),
                        row("relations", List.of())),
                RegressionFile.withExpect(asked("N-003", Evaluator.RELATION_MAP, "asOf", "2026-03-01", "entity", entity, "depth", "2"),
                        row("nodes", List.of(), "edges", List.of())));

        List<QuestionFile.Question> merged = RegressionFile.merge(existing, added);

        assertThat(merged).extracting(QuestionFile.Question::id).containsExactly("R-0002", "R-0009", "R-0010", "R-0011");
        assertThat(merged.get(0)).isEqualTo(existing.get(0));
        assertThat(merged.get(2).body().get("id")).isEqualTo("R-0010");
        assertThat(merged.get(2).body().get("asOf")).isEqualTo("2026-03-01");
        assertThat(merged.get(3).kind()).isEqualTo(Evaluator.RELATION_MAP);
        // 처음 고정할 때는 R-0001 부터다.
        assertThat(RegressionFile.merge(List.of(), added)).extracting(QuestionFile.Question::id)
            .containsExactly("R-0001", "R-0002", "R-0003");
    }

    // ── 모델의 제안을 걸러 낸다 ───────────────────────────────────

    private static RegressionCatalog catalog() throws IOException {
        List<Map<?, ?>> entities = List.of(row("entityId", "p|TypeA|007", "entityType", "TypeA", "entityKey", "007"),
                row("entityId", "p|TypeB|a\\|b", "entityType", "TypeB", "entityKey", "a|b"));
        List<QuestionFile.Step> steps = List.of(new QuestionFile.Step(1, "source-a", "data/a1.csv", LocalDate.parse("2026-01-01")),
                new QuestionFile.Step(2, "source-a", "data/a2.csv", LocalDate.parse("2026-03-01")),
                new QuestionFile.Step(3, "source-a", "data/a3.csv", LocalDate.parse("2026-06-01")));
        return RegressionCatalog.of(steps, steps(), entities);
    }

    @Test
    void 물을_수_있는_것의_목록에는_개체와_날짜와_변동이_들고_속성의_값은_들지_않는다() throws IOException {
        RegressionCatalog catalog = catalog();

        assertThat(catalog.entities()).containsExactly(row("type", "TypeA", "key", "007"), row("type", "TypeB", "key", "a|b"));
        // 판의 적용일과 그 전날. 날짜의 차례다.
        assertThat(catalog.dates()).containsExactly("2025-12-31", "2026-01-01", "2026-02-28", "2026-03-01", "2026-05-31",
                "2026-06-01");
        // 판을 올리지 못한 단계는 변동을 물을 수 없다.
        assertThat(catalog.steps()).containsExactly(1, 2);
        assertThat(catalog.changes()).containsExactly(new RegressionCatalog.Change(2, List.of("007", "x|y")));

        // 종류마다 그 종류에 쓰이는 목록만 보낸다.
        String entityKind = RegressionProposals.user(catalog, 5, Evaluator.RELATIONS);
        assertThat(entityKind).contains("TypeA").contains("007").contains("2026-02-28").doesNotContain("x|y");
        String changeKind = RegressionProposals.user(catalog, 5, Evaluator.IMPACT);
        assertThat(changeKind).contains("x|y").doesNotContain("TypeA").doesNotContain("2026-02-28");
        for (String kind : RegressionProposals.KINDS) {
            // 바뀐 값 (0.7)과 변동의 식별자는 모델에 보내지 않는다.
            assertThat(RegressionProposals.user(catalog, 5, kind)).contains(kind).doesNotContain("0.7").doesNotContain("ce-2")
                .doesNotContain("limit");
            assertThat(RegressionProposals.system(kind)).contains("JSON").contains(kind);
        }
    }

    @Test
    void 한도를_넘는_목록은_앞에서_자르지_않고_고르게_뽑아_보낸다() throws IOException {
        // 유형이 차례대로 모여 있는 큰 목록: 앞에서 자르면 뒤의 유형이 빠진다.
        List<Map<String, Object>> many = new ArrayList<>();
        for (String type : List.of("TypeA", "TypeB", "TypeC", "TypeD")) {
            for (int i = 0; i < 1000; i++) {
                many.add(row("type", type, "key", type + "-" + i));
            }
        }
        RegressionCatalog big = new RegressionCatalog(many, catalog().dates(), catalog().steps(), catalog().changes());

        List<Map<String, Object>> picked = RegressionProposals.spread(many);
        String user = RegressionProposals.user(big, 4, Evaluator.RELATIONS);

        assertThat(picked).hasSize(RegressionProposals.MAX_LISTED).doesNotHaveDuplicates();
        // 차례는 그대로다.
        assertThat(many).containsSubsequence(picked);
        assertThat(picked).extracting(entity -> entity.get("type")).contains("TypeA", "TypeB", "TypeC", "TypeD");
        // 같은 목록이면 늘 같은 것을 뽑는다. 보내지 않은 수를 알린다.
        assertThat(RegressionProposals.spread(many)).isEqualTo(picked);
        assertThat(user).contains("TypeD-").contains("\"entitiesNotListed\":" + (many.size() - RegressionProposals.MAX_LISTED));
        // 한도 안의 목록은 그대로다.
        assertThat(RegressionProposals.spread(many.subList(0, RegressionProposals.MAX_LISTED))).hasSize(RegressionProposals.MAX_LISTED);
        assertThat(RegressionProposals.spread(List.of())).isEmpty();
    }

    @Test
    void 청한_수는_물을_수_있는_종류에_고르게_나누고_물을_것이_없는_종류는_청하지_않는다() throws IOException {
        // 여섯 종류에 고르게, 남는 것은 앞의 종류부터.
        assertThat(RegressionProposals.plan(catalog(), 8)).containsExactly(Map.entry(Evaluator.RELATIONS, 2),
                Map.entry(Evaluator.ATTRIBUTE_VALUES, 2), Map.entry(Evaluator.RELATION_MAP, 1), Map.entry(Evaluator.CHANGES, 1),
                Map.entry(Evaluator.IMPACT, 1), Map.entry(Evaluator.ACTIONS, 1));
        // 청한 수가 종류의 수보다 적으면 앞의 종류만.
        assertThat(RegressionProposals.plan(catalog(), 2)).containsExactly(Map.entry(Evaluator.RELATIONS, 1),
                Map.entry(Evaluator.ATTRIBUTE_VALUES, 1));
        // 변동이 없으면 영향 범위와 조치를, 개체가 없으면 개체의 종류를 청하지 않는다. 아무것도 없으면 청할 것이 없다.
        RegressionCatalog noChanges = new RegressionCatalog(catalog().entities(), catalog().dates(), catalog().steps(), List.of());
        assertThat(RegressionProposals.plan(noChanges, 8)).containsOnlyKeys(Evaluator.RELATIONS, Evaluator.ATTRIBUTE_VALUES,
                Evaluator.RELATION_MAP, Evaluator.CHANGES).containsEntry(Evaluator.RELATIONS, 2);
        RegressionCatalog noEntities = new RegressionCatalog(List.of(), catalog().dates(), catalog().steps(), catalog().changes());
        assertThat(RegressionProposals.plan(noEntities, 6)).containsExactly(Map.entry(Evaluator.CHANGES, 2),
                Map.entry(Evaluator.IMPACT, 2), Map.entry(Evaluator.ACTIONS, 2));
        assertThat(RegressionProposals.plan(new RegressionCatalog(List.of(), List.of(), List.of(), List.of()), 6)).isEmpty();
    }

    @Test
    void 모델이_고른_것_가운데_자료에_실제로_있는_것만_남기고_버린_것은_까닭마다_센다() throws IOException {
        String reply = """
                ```json
                [
                  {"kind": "relations-as-of", "entity": {"type": "TypeA", "key": "007"}, "asOf": "2026-02-28", "title": "경계 전날의 관계"},
                  {"kind": "relations-as-of", "entity": {"type": "TypeA", "key": "007"}, "asOf": "2026-02-28", "title": "같은 물음"},
                  {"kind": "relations-as-of", "entity": {"type": "TypeA", "key": "없는 키"}, "asOf": "2026-02-28", "title": "없는 개체"},
                  {"kind": "attribute-values-as-of", "entity": {"type": "TypeB", "key": "a|b"}, "asOf": "2026-13-01", "title": "틀린 날짜"},
                  {"kind": "relation-map", "entity": {"type": "TypeB", "key": "a|b"}, "asOf": "2026-06-01", "depth": 2, "title": "지도\\n두 줄"},
                  {"kind": "relation-map", "entity": {"type": "TypeB", "key": "a|b"}, "asOf": "2026-06-01", "depth": 9, "title": "깊다"},
                  {"kind": "changes", "step": 2, "title": "둘째 판의 변동"},
                  {"kind": "changes", "step": 3, "title": "올리지 못한 단계"},
                  {"kind": "impact", "change": {"step": 2, "itemKey": ["007", "x|y"]}},
                  {"kind": "actions", "change": {"step": 2, "itemKey": ["없는 항목"]}, "title": "없는 변동"},
                  {"kind": "delete-everything", "title": "없는 종류"},
                  {"kind": "relations-as-of", "entity": {"type": "TypeB", "key": "a|b"}, "asOf": "2026-01-01", "title": "이미 고정한 것"},
                  "묶음이 아닌 것"
                ]
                ```
                """;
        Set<String> already = Set.of(RegressionProposals.key(asked("R-0001", Evaluator.RELATIONS, "asOf", "2026-01-01", "entity",
                row("type", "TypeB", "key", "a|b"))));

        // 실행기가 하듯 종류마다 한 번씩 읽는다 (같은 답을 여섯 번 준다): 청한 종류의 항목만 남는다.
        List<QuestionFile.Question> questions = new ArrayList<>();
        Map<String, Integer> dropped = new LinkedHashMap<>();
        for (String kind : RegressionProposals.KINDS) {
            RegressionProposals.Proposed proposed = RegressionProposals.read(reply, catalog(), 10, already, kind, questions.size());
            assertThat(proposed.questions()).allSatisfy(question -> assertThat(question.kind()).isEqualTo(kind));
            questions.addAll(proposed.questions());
            proposed.dropped().forEach((reason, number) -> dropped.merge(reason, number, Integer::sum));
        }

        assertThat(questions).extracting(QuestionFile.Question::kind).containsExactly(Evaluator.RELATIONS, Evaluator.RELATION_MAP,
                Evaluator.CHANGES, Evaluator.IMPACT);
        // 임시 번호는 종류를 넘어 이어진다.
        assertThat(questions).extracting(QuestionFile.Question::id).containsExactly("N-001", "N-002", "N-003", "N-004");
        QuestionFile.Question map = questions.get(1);
        assertThat(map.body().get("depth")).isEqualTo("2");
        // 제목은 실행기가 물음에서 만든다: 모델이 적은 제목은 받지 않는다. 같은 물음이면 같은 제목이다.
        assertThat(map.title()).contains("2026-06-01").contains("TypeB").contains("a|b").doesNotContain("지도 두 줄")
            .doesNotContain("\n");
        assertThat(questions).extracting(QuestionFile.Question::title).doesNotContain("경계 전날의 관계", "둘째 판의 변동")
            .doesNotHaveDuplicates();
        assertThat(questions.get(2).title()).contains("2단계");
        assertThat(questions.get(3).title()).contains("2단계").contains("007").contains("x|y");
        assertThat(RegressionProposals.retitled(asked("R-0001", Evaluator.RELATION_MAP, "title", "손으로 고친 제목", "asOf", "2026-06-01",
                "entity", row("type", "TypeB", "key", "a|b"), "depth", "2")).title()).isEqualTo(map.title());
        assertThat(questions.get(3).body().get("change")).isEqualTo(row("step", "2", "itemKey", List.of("007", "x|y")));
        assertThat(questions).allSatisfy(question -> assertThat(question.body()).doesNotContainKey("expect"));
        // 종류가 적힌 항목 11개는 다른 종류를 청한 다섯 번에서 버려진다 (55). 없는 종류와 묶음이 아닌 것은 번마다 버려진다.
        assertThat(dropped).containsExactlyInAnyOrderEntriesOf(Map.of("같은 물음이 앞에 있다", 1, "자료에 없는 개체", 1,
                "날짜가 아닌 조회 시점", 1, "받지 않는 깊이", 1, "판을 올리지 못했거나 없는 단계", 1, "자료에 없는 변동", 1, "없는 종류", 6,
                "이미 고정한 물음", 1, "묶음이 아닌 항목", 6, "청하지 않은 종류", 55));
    }

    @Test
    void 청한_수까지만_받고_읽을_수_없는_답은_받지_않는다() throws IOException {
        StringBuilder many = new StringBuilder("[");
        for (String date : catalog().dates()) {
            many.append(many.length() > 1 ? "," : "").append("{\"kind\":\"relations-as-of\",\"entity\":{\"type\":\"TypeA\",\"key\":\"007\"},")
                .append("\"asOf\":\"").append(date).append("\",\"title\":\"").append("긴 제목 ".repeat(80)).append("\"}");
        }
        many.append("]");

        RegressionProposals.Proposed proposed = RegressionProposals.read(many.toString(), catalog(), 4, Set.of(), Evaluator.RELATIONS,
                0);

        assertThat(proposed.questions()).hasSize(4);
        assertThat(proposed.questions().get(0).title().length()).isLessThanOrEqualTo(RegressionProposals.MAX_TITLE);
        assertThat(proposed.dropped()).containsExactly(Map.entry("청한 수를 넘었다", 2));
        for (String unreadable : List.of("질문을 만들 수 없습니다.", "{\"questions\": 3}", "[1, 2", "")) {
            assertThatThrownBy(() -> RegressionProposals.read(unreadable, catalog(), 4, Set.of(), Evaluator.RELATIONS, 0))
                .isInstanceOf(RegressionProposals.UnreadableReply.class)
                // 모델의 글을 문구에 그대로 옮기지 않는다.
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("만들 수 없습니다"));
        }
        // 묶음 안의 questions 목록도 받는다.
        assertThat(RegressionProposals.read("{\"questions\": [{\"kind\": \"changes\", \"step\": 1}]}", catalog(), 4, Set.of(),
                Evaluator.CHANGES, 0).questions()).hasSize(1);
        // 종류를 적지 않은 항목은 청한 종류로 본다 (종류는 실행기가 정했다). 번호는 앞서 받은 수의 다음부터다.
        assertThat(RegressionProposals.read("[{\"step\": 1}]", catalog(), 4, Set.of(), Evaluator.CHANGES, 7).questions())
            .singleElement().satisfies(question -> {
                assertThat(question.kind()).isEqualTo(Evaluator.CHANGES);
                assertThat(question.id()).isEqualTo("N-008");
            });
    }

    @Test
    void 같은_물음은_항목의_차례와_제목이_달라도_같은_것으로_본다() {
        Map<String, Object> entity = row("type", "TypeA", "key", "007");
        assertThat(RegressionProposals.key(asked("R-1", Evaluator.RELATIONS, "asOf", "2026-02-01", "entity", entity)))
            .isEqualTo(RegressionProposals.key(asked("N-9", Evaluator.RELATIONS, "entity", row("key", "007", "type", "TypeA"), "asOf",
                    "2026-02-01")))
            .isNotEqualTo(RegressionProposals.key(asked("R-1", Evaluator.ATTRIBUTE_VALUES, "asOf", "2026-02-01", "entity", entity)));
        // 값 안의 쉼표로 다른 물음이 같은 것이 되지 않는다.
        assertThat(RegressionProposals.key(asked("R-1", Evaluator.IMPACT, "change", row("step", "2", "itemKey", List.of("a,b")))))
            .isNotEqualTo(RegressionProposals.key(asked("R-1", Evaluator.IMPACT, "change", row("step", "2", "itemKey", List.of("a", "b")))));
    }
}
