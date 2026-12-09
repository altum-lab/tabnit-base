package com.altumlab.tabnit.verify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 문서 통합의 합격 기준의 실행기 (카드 M-10)가 답을 정답과 견주는 부분. 제품을 띄우지 않는다: 지어낸 답으로 본다.
 * 틀린 정답을 통과시키지 않는지를 본다.
 */
class DocumentAcceptanceTest {

    private static final Map<String, Object> REPLY = Map.of("total", 2, "document", Map.of("no", "PR-01", "stale", true),
            "items", List.of(Map.of("no", "A", "count", 1), Map.of("no", "B", "count", 2.0)), "empty", List.of());

    @Test
    void 답에서_자리의_값을_읽는다() {
        assertThat(DocumentAcceptanceMain.at(REPLY, "total")).isEqualTo(2);
        assertThat(DocumentAcceptanceMain.at(REPLY, "document.no")).isEqualTo("PR-01");
        assertThat(DocumentAcceptanceMain.at(REPLY, "items[1].no")).isEqualTo("B");
        assertThat(DocumentAcceptanceMain.at(REPLY, "items[*].no")).isEqualTo(List.of("A", "B"));
        assertThat(DocumentAcceptanceMain.at(REPLY, "items[#]")).isEqualTo(2);
        assertThat(DocumentAcceptanceMain.at(REPLY, "empty[#]")).isEqualTo(0);
        assertThat(DocumentAcceptanceMain.at(REPLY, "empty[*].no")).isEqualTo(List.of());
        // 없는 자리는 null 이다: 없는 것과 정답이 같다고 통과하지 않는다 (정답이 null 일 때만 같다).
        assertThat(DocumentAcceptanceMain.at(REPLY, "document.missing")).isNull();
        assertThat(DocumentAcceptanceMain.at(REPLY, "items[5].no")).isNull();
        assertThat(DocumentAcceptanceMain.at(REPLY, "missing[#]")).isNull();
        assertThat(DocumentAcceptanceMain.at(null, "total")).isNull();
    }

    @Test
    void 수는_값으로_목록은_차례까지_견준다() {
        assertThat(DocumentAcceptanceMain.same(1, 1.0)).isTrue();
        assertThat(DocumentAcceptanceMain.same(2, 2L)).isTrue();
        assertThat(DocumentAcceptanceMain.same(1, 2)).isFalse();
        assertThat(DocumentAcceptanceMain.same("1", 1)).isFalse();
        assertThat(DocumentAcceptanceMain.same(null, null)).isTrue();
        assertThat(DocumentAcceptanceMain.same(null, "")).isFalse();
        assertThat(DocumentAcceptanceMain.same(0, null)).isFalse();
        assertThat(DocumentAcceptanceMain.same(List.of("A", "B"), List.of("A", "B"))).isTrue();
        assertThat(DocumentAcceptanceMain.same(List.of("A", "B"), List.of("B", "A"))).isFalse();
        assertThat(DocumentAcceptanceMain.same(List.of("A"), List.of("A", "B"))).isFalse();
        assertThat(DocumentAcceptanceMain.same(List.of(), List.of())).isTrue();
        assertThat(DocumentAcceptanceMain.same(true, true)).isTrue();
        assertThat(DocumentAcceptanceMain.same(true, "true")).isFalse();
    }

    @Test
    void 상태나_값이_다르면_다른_것을_모두_적어_실패로_답한다() {
        Product.Reply reply = new Product.Reply(200, REPLY);
        assertThat(DocumentAcceptanceMain.compare(reply, 200, Map.of("total", 2, "items[*].no", List.of("A", "B"), "document.id", "{pack}|x"),
                "p").passed()).isFalse();
        assertThat(DocumentAcceptanceMain.compare(new Product.Reply(200, Map.of("id", "p|x")), 200, Map.of("id", "{pack}|x"), "p").passed())
            .isTrue();
        AcceptanceChecks.Outcome wrong = DocumentAcceptanceMain.compare(reply, 200, Map.of("total", 3, "document.stale", false), "p");
        assertThat(wrong.passed()).isFalse();
        assertThat(wrong.broken()).isFalse();
        assertThat(wrong.detail()).contains("total: 2 (정답: 3)").contains("document.stale: true (정답: false)");
        AcceptanceChecks.Outcome status = DocumentAcceptanceMain.compare(new Product.Reply(409, Map.of("code", "X")), 200, Map.of("total", 2),
                "p");
        assertThat(status.passed()).isFalse();
        assertThat(status.detail()).contains("HTTP 409").contains("정답: 200");
        // 기대한 상태가 맞아도 적은 자리의 값이 다르면 실패다.
        assertThat(DocumentAcceptanceMain.compare(new Product.Reply(409, Map.of("code", "X")), 409, Map.of("code", "Y"), "p").passed())
            .isFalse();
    }

    @Test
    void 본문을_JSON_의_글로_적는다() {
        assertThat(DocumentAcceptanceMain.json(new java.util.LinkedHashMap<>(Map.of("a", "따\"옴"))))
            .isEqualTo("{\"a\":\"따\\\"옴\"}");
        assertThat(DocumentAcceptanceMain.json(List.of(1, true, "x"))).isEqualTo("[1,true,\"x\"]");
        assertThat(DocumentAcceptanceMain.json(null)).isEqualTo("null");
    }

    @Test
    void 시나리오_파일의_걸음은_셋_가운데_하나여야_한다(@TempDir Path folder) throws Exception {
        Path good = folder.resolve("scenario.yaml");
        Files.writeString(good, "steps:\n  - edition: {inputSource: a, file: b, effectiveDate: \"2026-01-01\"}\n  - confirm: {documentId: x, revisionNo: \"1\"}\n",
                StandardCharsets.UTF_8);
        assertThat(DocumentAcceptanceMain.scenario(good)).hasSize(2);
        Files.writeString(good, "steps:\n  - remove: {documentId: x}\n", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> DocumentAcceptanceMain.scenario(good)).isInstanceOf(QuestionFileException.class);
        Files.writeString(good, "steps: []\n", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> DocumentAcceptanceMain.scenario(good)).isInstanceOf(QuestionFileException.class);
        assertThatThrownBy(() -> DocumentAcceptanceMain.scenario(folder.resolve("없는-파일.yaml"))).isInstanceOf(QuestionFileException.class);
    }

    @Test
    void 지문은_내용의_SHA_256_이다() {
        assertThat(DocumentAcceptanceMain.sha256("".getBytes(StandardCharsets.UTF_8)))
            .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }
}
