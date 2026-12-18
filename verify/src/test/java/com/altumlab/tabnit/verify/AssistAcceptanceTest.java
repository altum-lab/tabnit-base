package com.altumlab.tabnit.verify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * AI 기능의 합격 기준의 실행기 (카드 N-05)가 답을 정답과 견주는 부분. 제품을 띄우지 않는다: 지어낸 답으로 본다.
 * 틀린 정답을 통과시키지 않는지를 본다. 모든 이름과 값은 지어낸 것이다.
 */
class AssistAcceptanceTest {

    private static final Map<String, String> NAMES = Map.of("pack", "지어낸-pack", "c7", "변동-17");

    @Test
    void 글자_안의_이름을_값으로_바꾸고_모르는_이름은_틀린_정답_파일로_본다() {
        assertThat(AssistAcceptanceMain.fill("{pack}|유형|K-1 과 {c7}", NAMES)).isEqualTo("지어낸-pack|유형|K-1 과 변동-17");
        assertThat(AssistAcceptanceMain.fill("이름이 없는 글 {} 과 { 띄운 것 }", NAMES)).isEqualTo("이름이 없는 글 {} 과 { 띄운 것 }");
        // 이름은 영어 글자로 시작한다: 그 꼴인데 모르는 이름이면 틀린 정답 파일이다. 그 꼴이 아닌 것 (JSON 의 글 따위)은 그대로 둔다.
        assertThatThrownBy(() -> AssistAcceptanceMain.fill("{unknown-name}", NAMES)).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("unknown-name");
        assertThat(AssistAcceptanceMain.fill("{\"pairs\":[]} 와 {한글}", NAMES)).isEqualTo("{\"pairs\":[]} 와 {한글}");
        // 목록과 묶음의 안까지 바꾼다. 묶음의 이름과 글자가 아닌 값은 그대로다.
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("{pack}", List.of("{c7}", 3, true));
        assertThat(AssistAcceptanceMain.filled(nested, NAMES)).isEqualTo(Map.of("{pack}", List.of("변동-17", 3, true)));
    }

    @Test
    void 적어_둔_모델의_답을_대화의_답의_꼴로_옮긴다() {
        List<String> messages = AssistAcceptanceMain.messages(List.of(
                Map.of("toolCalls", List.of(Map.of("name", "get_thing", "arguments", Map.of("id", "{c7}")), Map.of("name", "list_things"))),
                Map.of("json", Map.of("pairs", List.of())), Map.of("content", "따\"옴 {pack}")), NAMES);
        assertThat(messages).containsExactly(
                "{\"role\":\"assistant\",\"content\":null,\"tool_calls\":[{\"id\":\"call-1\",\"type\":\"function\",\"function\":{\"name\":"
                        + "\"get_thing\",\"arguments\":\"{\\\"id\\\":\\\"변동-17\\\"}\"}},{\"id\":\"call-2\",\"type\":\"function\",\"function\":"
                        + "{\"name\":\"list_things\",\"arguments\":\"{}\"}}]}",
                "{\"role\":\"assistant\",\"content\":\"{\\\"pairs\\\":[]}\"}",
                "{\"role\":\"assistant\",\"content\":\"따\\\"옴 지어낸-pack\"}");
        assertThatThrownBy(() -> AssistAcceptanceMain.messages(List.of(Map.of("text", "모르는 꼴")), NAMES))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AssistAcceptanceMain.messages(List.of(Map.of("toolCalls", List.of(Map.of("arguments", Map.of())))), NAMES))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 상태나_값이_다르면_다른_것을_모두_적는다() {
        Map<String, Object> reply = Map.of("type", "answer", "facts", List.of(Map.of("kind", "action"), Map.of("kind", "rule")));
        assertThat(AssistAcceptanceMain.differences(200, reply, 200, Map.of("type", "answer", "facts[*].kind", List.of("action", "rule"))))
            .isEmpty();
        assertThat(AssistAcceptanceMain.differences(200, reply, 200, Map.of("facts[#]", 3, "type", "failed"))).hasSize(2);
        assertThat(AssistAcceptanceMain.differences(404, Map.of("code", "X"), 200, Map.of("type", "answer"))).singleElement()
            .asString().contains("HTTP 404").contains("정답: 200");
        // 없는 자리는 정답이 null 일 때만 같다.
        assertThat(AssistAcceptanceMain.differences(200, reply, 200, Map.of("text", "글"))).hasSize(1);
    }

    @Test
    void 자료의_카드를_화면의_조회의_답과_수와_차례와_항목으로_견준다() {
        Map<String, Object> fact = Map.of("fields", List.of(Map.of("label", "전체의 수", "value", "2")), "lines",
                List.of("가 (유형 K-1) 의 줄", "나 (유형 K-2) 의 줄"));
        Map<String, Object> asked = Map.of("total", 2, "items",
                List.of(Map.of("target", Map.of("key", "K-1")), Map.of("target", Map.of("key", "K-2"))));
        assertThat(AssistAcceptanceMain.sameAs(fact, asked,
                Map.of("fact", 0, "count", "items[#]", "order", "items[*].target.key", "fields", Map.of("전체의 수", "total")))).isEmpty();
        // 차례가 다르면 다르다.
        Map<String, Object> swapped = Map.of("total", 2, "items",
                List.of(Map.of("target", Map.of("key", "K-2")), Map.of("target", Map.of("key", "K-1"))));
        assertThat(AssistAcceptanceMain.sameAs(fact, swapped, Map.of("fact", 0, "order", "items[*].target.key"))).hasSize(2);
        // 수가 다르면 다르다. 빈 목록끼리는 같다.
        assertThat(AssistAcceptanceMain.sameAs(fact, Map.of("items", List.of()), Map.of("fact", 0, "count", "items[#]"))).hasSize(1);
        assertThat(AssistAcceptanceMain.sameAs(Map.of("fields", List.of(), "lines", List.of()), Map.of("items", List.of()),
                Map.of("fact", 0, "count", "items[#]", "order", "items[*].target.key"))).isEmpty();
        // 조회의 답에 그 자리가 없으면 같다고 보지 않는다.
        assertThat(AssistAcceptanceMain.sameAs(fact, Map.of(), Map.of("fact", 0, "count", "없는자리[#]"))).hasSize(1);
        assertThat(AssistAcceptanceMain.sameAs(fact, asked, Map.of("fact", 0, "fields", Map.of("전체의 수", "없는자리")))).hasSize(1);
        assertThat(AssistAcceptanceMain.sameAs(fact, asked, Map.of("fact", 0, "fields", Map.of("없는 항목", "total")))).hasSize(1);
        // 카드가 없거나 견줄 것을 적지 않았으면 통과하지 않는다.
        assertThat(AssistAcceptanceMain.sameAs(null, asked, Map.of("fact", 4, "count", "items[#]"))).hasSize(1);
        assertThat(AssistAcceptanceMain.sameAs(fact, asked, Map.of("fact", 0))).hasSize(1);
    }

    @Test
    void 모델이_받은_것을_호출의_수와_도구와_글자로_견준다() {
        List<String> asked = List.of("{\"messages\":[{\"role\":\"user\",\"content\":\"따\\\"옴 값 A-1\"}],\"tools\":[{\"type\":\"function\","
                + "\"function\":{\"name\":\"get_thing\"}},{\"type\":\"function\",\"function\":{\"name\":\"list_things\"}}]}", "{\"messages\":[]}");
        List<String> calls = List.of("/v1/chat/completions", "/v1/chat/completions");
        assertThat(AssistAcceptanceMain.modelDifferences(Map.of("calls", 2, "tools", List.of("get_thing", "list_things"), "contains",
                List.of("A-1", "따\"옴"), "neverContains", List.of("가린 값 9")), calls, asked)).isEmpty();
        assertThat(AssistAcceptanceMain.modelDifferences(Map.of("calls", 1), calls, asked)).hasSize(1);
        assertThat(AssistAcceptanceMain.modelDifferences(Map.of("tools", List.of("list_things", "get_thing")), calls, asked)).hasSize(1);
        assertThat(AssistAcceptanceMain.modelDifferences(Map.of("neverContains", List.of("A-1")), calls, asked)).hasSize(1);
        assertThat(AssistAcceptanceMain.modelDifferences(Map.of("contains", List.of("없는 글자")), calls, asked)).hasSize(1);
        // 도구를 주지 않은 요청과, 호출이 없는 것.
        assertThat(AssistAcceptanceMain.modelDifferences(Map.of("calls", 0, "tools", List.of()), List.of(), List.of())).isEmpty();
        assertThat(AssistAcceptanceMain.modelDifferences(Map.of("tools", List.of()), calls, List.of("{\"messages\":[]}"))).isEmpty();
    }

    @Test
    void 감사_기록을_남은_것과_남으면_안_되는_것으로_견준다() {
        List<Map<String, Object>> records = List.of(Map.of("action", "askAssistant", "target", "packId=p", "detail", "screen=actions mode=free"),
                Map.of("action", "다른 일", "target", "x", "detail", "물음의 글 8842"));
        assertThat(AssistAcceptanceMain.auditDifferences(Map.of("action", "askAssistant", "contains", List.of("screen=actions", "packId=p"),
                "neverContains", List.of("8842")), records)).isEmpty();
        assertThat(AssistAcceptanceMain.auditDifferences(Map.of("contains", List.of("screen=actions"), "neverContains", List.of("8842")),
                records)).hasSize(1);
        assertThat(AssistAcceptanceMain.auditDifferences(Map.of("action", "askAssistant", "contains", List.of("mode=actions.why")), records))
            .hasSize(1);
        // 줄이 하나도 없으면, 남으면 안 되는 것만 적은 정답도 통과하지 않는다.
        assertThat(AssistAcceptanceMain.auditDifferences(Map.of("action", "askAssistant", "neverContains", List.of("8842")), List.of()))
            .hasSize(1);
    }

    @Test
    void 요청의_글의_역빗금_표기를_푼다() {
        assertThat(AssistAcceptanceMain.unescaped("가\\\"나\\\\다\\n라\\uAC00\\u12")).isEqualTo("가\"나\\다\n라가\\u12");
    }

    @Test
    void 카드의_항목을_이름으로_읽고_줄을_글자로_견준다() {
        Map<String, Object> answer = Map.of("type", "answer", "facts", List.of(Map.of("kind", "action", "fields",
                List.of(Map.of("label", "기한", "value", "2026-03-15"), Map.of("label", "기한 (일)", "value", "14")), "lines",
                List.of("가 (유형 K-1), 깊이 1 [식별자-9]", "나 (유형 K-2), 깊이 2 [식별자-3]"))));
        Object labelled = AssistAcceptanceMain.byLabel(answer);
        assertThat(DocumentAcceptanceMain.at(labelled, "facts[0].field.기한")).isEqualTo("2026-03-15");
        assertThat(DocumentAcceptanceMain.at(labelled, "facts[0].field.기한 (일)")).isEqualTo("14");
        assertThat(DocumentAcceptanceMain.at(labelled, "facts[0].field.없는 항목")).isNull();
        assertThat(DocumentAcceptanceMain.at(labelled, "facts[0].kind")).isEqualTo("action");
        // 카드가 없는 답 (거부의 답)은 그대로다.
        assertThat(AssistAcceptanceMain.byLabel(Map.of("code", "X"))).isEqualTo(Map.of("code", "X"));
        Object fact = DocumentAcceptanceMain.at(labelled, "facts[0]");
        assertThat(AssistAcceptanceMain.linesDifferences(fact,
                Map.of("fact", 0, "lines", List.of(List.of("(유형 K-1)", "깊이 1"), "(유형 K-2), 깊이 2")))).isEmpty();
        // 차례가 다르면, 수가 다르면, 글자가 없으면 다르다.
        assertThat(AssistAcceptanceMain.linesDifferences(fact, Map.of("fact", 0, "lines", List.of("(유형 K-2)", "(유형 K-1)")))).hasSize(2);
        assertThat(AssistAcceptanceMain.linesDifferences(fact, Map.of("fact", 0, "lines", List.of("(유형 K-1)")))).hasSize(1);
        assertThat(AssistAcceptanceMain.linesDifferences(fact, Map.of("fact", 0, "lines", List.of(List.of("(유형 K-1)", "깊이 3"), "나"))))
            .hasSize(1);
        assertThat(AssistAcceptanceMain.linesDifferences(null, Map.of("fact", 2, "lines", List.of()))).hasSize(1);
        assertThat(AssistAcceptanceMain.linesDifferences(fact, Map.of("fact", 0))).hasSize(1);
    }

    @Test
    void 다른_묶음의_번호와_다른_종류와_겹치는_번호와_호출의_수가_없는_확인을_받지_않는다(@TempDir Path folder) throws Exception {
        Path good = folder.resolve("7-1.yaml");
        Files.writeString(good, file("7-1", "S-01", "7-1-a", "assist-model-calls", "\"expectModel\": {\"calls\": 0}"), StandardCharsets.UTF_8);
        assertThat(AssistAcceptanceMain.problems(List.of(AcceptanceFile.read(good)))).isEmpty();
        Path noCalls = folder.resolve("7-2.yaml");
        Files.writeString(noCalls, file("7-2", "S-01", "7-2-a", "assist-model-calls", "\"expectModel\": {\"contains\": [\"x\"]}"),
                StandardCharsets.UTF_8);
        Path otherKind = folder.resolve("7-3.yaml");
        Files.writeString(otherKind, file("7-3", "S-02", "7-3-a", "document-model-test", "\"expectStatus\": 200"), StandardCharsets.UTF_8);
        Path otherBundle = folder.resolve("6-1.yaml");
        Files.writeString(otherBundle, file("6-1", "S-01", "6-1-a", "assist-get", "\"path\": \"/api/v1/session\", \"expectStatus\": 200"),
                StandardCharsets.UTF_8);
        List<String> problems = AssistAcceptanceMain.problems(List.of(AcceptanceFile.read(good), AcceptanceFile.read(noCalls),
                AcceptanceFile.read(otherKind), AcceptanceFile.read(otherBundle)));
        assertThat(problems).hasSize(4);
        assertThat(String.join("\n", problems)).contains("expectModel.calls").contains("document-model-test").contains("S-02")
            .contains("일곱째 묶음의 기능의 번호가 아닙니다");
        assertThat(AssistAcceptanceMain.problems(List.of(AcceptanceFile.read(good), AcceptanceFile.read(good)))).singleElement().asString()
            .contains("겹칩니다");
    }

    @Test
    void 모르는_항목과_틀린_값과_견줄_것이_없는_확인을_받지_않는다(@TempDir Path folder) throws Exception {
        // 이름을 잘못 적은 항목이 말없이 빠져 통과하지 않는다.
        assertThat(problemsOf(folder, "assist-ask", "\"ask\": {\"screen\": \"x\"}, \"expect\": {\"type\": \"answer\"}")).isEmpty();
        assertThat(problemsOf(folder, "assist-ask", "\"ask\": {\"screen\": \"x\"}, \"expect\": {\"type\": \"answer\"}, \"expectLine\": []"))
            .singleElement().asString().contains("expectLine");
        assertThat(problemsOf(folder, "assist-ask",
                "\"ask\": {\"screen\": \"x\"}, \"sameAs\": [{\"fact\": 0, \"path\": \"/p\", \"counts\": \"a[#]\"}]")).singleElement()
            .asString().contains("counts");
        assertThat(problemsOf(folder, "assist-get", "\"path\": \"/p\", \"expect\": {\"a\": 1}, \"expectModel\": {\"calls\": 0, \"call\": 0}"))
            .singleElement().asString().contains("call");
        // 다른 종류의 항목도 모르는 항목이다.
        assertThat(problemsOf(folder, "assist-get", "\"path\": \"/p\", \"expect\": {\"a\": 1}, \"expectLines\": []")).hasSize(1);
        // product 와 model 은 정해진 값만 받는다.
        assertThat(problemsOf(folder, "assist-get", "\"path\": \"/p\", \"expect\": {\"a\": 1}, \"product\": \"defualt\"")).hasSize(1);
        assertThat(problemsOf(folder, "assist-get", "\"path\": \"/p\", \"expect\": {\"a\": 1}, \"model\": \"Down\"")).hasSize(1);
        assertThat(problemsOf(folder, "assist-get",
                "\"path\": \"/p\", \"expect\": {\"a\": 1}, \"product\": \"default\", \"model\": \"down\"")).isEmpty();
        // 견줄 것이 없는 물음은 받지 않는다. 상태만 적은 것은 받는다.
        assertThat(problemsOf(folder, "assist-ask", "\"ask\": {\"screen\": \"x\"}")).singleElement().asString().contains("견줄 것이 없습니다");
        assertThat(problemsOf(folder, "assist-get", "\"path\": \"/p\"")).hasSize(1);
        assertThat(problemsOf(folder, "assist-get", "\"path\": \"/p\", \"expectStatus\": 409")).isEmpty();
        assertThat(problemsOf(folder, "assist-ask", "\"ask\": {\"screen\": \"x\"}, \"expectStatus\": 200")).hasSize(1);
        assertThat(problemsOf(folder, "assist-ask", "\"ask\": {\"screen\": \"x\"}, \"expectStatus\": 400")).isEmpty();
        // 감사 기록의 확인은 기능의 이름과 견줄 것을 적어야 한다.
        assertThat(problemsOf(folder, "assist-get", "\"path\": \"/p\", \"expectAudit\": {\"neverContains\": [\"x\"]}")).singleElement()
            .asString().contains("action");
        assertThat(problemsOf(folder, "assist-get", "\"path\": \"/p\", \"expectAudit\": {\"action\": \"a\"}")).hasSize(1);
        assertThat(problemsOf(folder, "assist-get",
                "\"path\": \"/p\", \"expectAudit\": {\"action\": \"a\", \"neverContains\": [\"x\"]}")).isEmpty();
        // 견줄 것이 없는 expectModel, 호출의 수 없이 도구만 적은 것.
        assertThat(problemsOf(folder, "assist-ask", "\"ask\": {\"screen\": \"x\"}, \"expectModel\": {}")).isNotEmpty();
        assertThat(problemsOf(folder, "assist-ask", "\"ask\": {\"screen\": \"x\"}, \"expectModel\": {\"contains\": []}")).hasSize(1);
        assertThat(problemsOf(folder, "assist-ask", "\"ask\": {\"screen\": \"x\"}, \"expectModel\": {\"tools\": []}")).hasSize(1);
        assertThat(problemsOf(folder, "assist-ask", "\"ask\": {\"screen\": \"x\"}, \"expectModel\": {\"tools\": [], \"calls\": 1}"))
            .isEmpty();
        assertThat(problemsOf(folder, "assist-ask", "\"ask\": {\"screen\": \"x\"}, \"expectModel\": {\"neverContains\": [\"x\"]}"))
            .isEmpty();
        // 목록과 묶음의 꼴.
        assertThat(problemsOf(folder, "assist-ask", "\"ask\": {\"screen\": \"x\"}, \"expectReading\": \"get_thing\"")).hasSize(1);
    }

    @Test
    void 정답이_null_인_자리는_답에_그_자리가_있어야_같다() {
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("text", null);
        reply.put("items", List.of("가"));
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("note", null);
        reply.put("inner", inner);
        Map<String, Object> expect = new LinkedHashMap<>();
        expect.put("text", null);
        expect.put("inner.note", null);
        assertThat(AssistAcceptanceMain.differences(200, reply, 200, expect)).isEmpty();
        // 잘못 적은 이름은 없는 자리다: null 끼리 같다고 통과하지 않는다.
        Map<String, Object> wrong = new LinkedHashMap<>();
        wrong.put("txt", null);
        wrong.put("inner.nota", null);
        wrong.put("missing.note", null);
        assertThat(AssistAcceptanceMain.differences(200, reply, 200, wrong)).hasSize(3);
        // 모두를 가리키는 자리: 잘못 적은 이름이 빈 목록이나 null 의 목록인 정답과 같다고 통과하지 않는다.
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("editionId", null);
        first.put("from", Map.of("key", "K-1"));
        Map<String, Object> listed = new LinkedHashMap<>();
        listed.put("suggestions", List.of(first));
        listed.put("facts", List.of());
        Map<String, Object> many = new LinkedHashMap<>();
        many.put("suggestions[*].editionId", java.util.Collections.singletonList(null));
        many.put("suggestions[*].from.key", List.of("K-1"));
        many.put("facts[*].kind", List.of());
        assertThat(AssistAcceptanceMain.differences(200, listed, 200, many)).isEmpty();
        Map<String, Object> misspelled = new LinkedHashMap<>();
        misspelled.put("suggestions[*].editonId", java.util.Collections.singletonList(null));
        misspelled.put("fact[*].kind", List.of());
        assertThat(AssistAcceptanceMain.differences(200, listed, 200, misspelled)).hasSize(2);
        assertThat(AssistAcceptanceMain.holds(reply, "items[0]")).isTrue();
        assertThat(AssistAcceptanceMain.holds(reply, "items[1]")).isFalse();
        assertThat(AssistAcceptanceMain.holds(null, "text")).isFalse();
    }

    private static List<String> problemsOf(Path folder, String kind, String more) throws Exception {
        Path path = folder.resolve("7-3.yaml");
        Files.writeString(path, file("7-3", "S-01", "7-3-a", kind, more), StandardCharsets.UTF_8);
        return AssistAcceptanceMain.bodyProblems("7-3.yaml", AcceptanceFile.read(path).checks().get(0));
    }

    private static String file(String feature, String scenario, String id, String kind, String more) {
        return "{\"feature\": \"" + feature + "\", \"title\": \"지어낸 기능\", \"criterion\": \"지어낸 기준\", \"scenario\": \"" + scenario
                + "\", \"checks\": [{\"id\": \"" + id + "\", \"title\": \"지어낸 확인\", \"kind\": \"" + kind
                + "\", \"status\": \"pass\", \"sources\": [\"지어낸 출처\"], " + more + "}]}";
    }
}
