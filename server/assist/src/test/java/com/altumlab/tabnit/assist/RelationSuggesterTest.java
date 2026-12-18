package com.altumlab.tabnit.assist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 카드 N-06 수용 기준 (AI 기능의 7-5 "관계의 제안", 설계 문서 4절의 둘째 바탕): 개체의 이름과 속성의 글에서 관계로 보이는
 * 쌍을 모델에게 묻고, 답 가운데 받을 것만 고른다. 모델을 부르지 않는다: 같은 물음과 답에는 같은 결과다.
 *
 * <p>받는 규칙: 읽은 개체와 가리킨 개체가 준 것 가운데 있고, 근거의 글이 읽은 개체의 글에 글자 그대로 있고, 그 근거에
 * 가리킨 개체의 이름이나 키가 들어 있을 때만 받는다. 모든 이름과 값은 지어낸 것이다.
 */
class RelationSuggesterTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final RelationSuggester.Reader READER_A = new RelationSuggester.Reader("p|가|A-1", "A-1",
            List.of(new RelationSuggester.Text("메모", "이 일은 나루 창고와 함께 한다. 담당은 B-7 이다."),
                    new RelationSuggester.Text("비고", "따로 적을 것 없음")));

    private static final RelationSuggester.Reader READER_B = new RelationSuggester.Reader("p|가|A-2", "A-2",
            List.of(new RelationSuggester.Text("메모", "마루 창고에 맡긴다")));

    private static final RelationSuggester.Named NARU = new RelationSuggester.Named("p|나|B-7", "B-7", List.of("나루 창고"));

    private static final RelationSuggester.Named MARU = new RelationSuggester.Named("p|나|B-8", "B-8", List.of("마루 창고"));

    private static final List<RelationSuggester.Reader> READERS = List.of(READER_A, READER_B);

    private static final List<RelationSuggester.Named> NAMED = List.of(NARU, MARU);

    private static String reply(String... pairs) {
        return "{\"pairs\":[" + String.join(",", pairs) + "]}";
    }

    private static String pair(String reader, String named, String evidence, String confidence) {
        return "{\"reader\":\"" + reader + "\",\"named\":\"" + named + "\",\"evidence\":\"" + evidence + "\",\"confidence\":"
                + confidence + "}";
    }

    private static RelationSuggester.Picked pick(String reply) {
        return RelationSuggester.pick(reply, READERS, NAMED, Set.of());
    }

    // ── 받는 것 ────────────────────────────────────────────────────

    @Test
    void 근거가_읽은_개체의_글에_그대로_있고_가리킨_개체의_이름이_들어_있으면_받는다() {
        RelationSuggester.Picked picked = pick(reply(pair("p|가|A-1", "p|나|B-7", "나루 창고와 함께 한다", "0.8"),
                pair("p|가|A-2", "p|나|B-8", "마루 창고에 맡긴다", "0.61249")));

        assertThat(picked.accepted()).containsExactly(
                new RelationSuggester.Suggested("p|가|A-1", "p|나|B-7", "메모", "나루 창고와 함께 한다", new BigDecimal("0.800")),
                new RelationSuggester.Suggested("p|가|A-2", "p|나|B-8", "메모", "마루 창고에 맡긴다", new BigDecimal("0.612")));
        assertThat(picked.discarded()).isZero();
    }

    @Test
    void 이름이_아니라_키가_근거에_들어_있어도_받는다() {
        RelationSuggester.Picked picked = pick(reply(pair("p|가|A-1", "p|나|B-7", "담당은 B-7 이다", "1")));

        assertThat(picked.accepted()).extracting(RelationSuggester.Suggested::evidence).containsExactly("담당은 B-7 이다");
    }

    @Test
    void 울타리를_친_답도_읽고_같은_물음과_답에는_같은_결과다() {
        String fenced = "```json\n" + reply(pair("p|가|A-1", "p|나|B-7", "나루 창고", "0.5")) + "\n```";

        assertThat(pick(fenced)).isEqualTo(pick(fenced));
        assertThat(pick(fenced).accepted()).hasSize(1);
    }

    // ── 버리는 것 ───────────────────────────────────────────────────

    @Test
    void 준_것_가운데_없는_개체를_든_답은_버린다() {
        RelationSuggester.Picked picked = pick(reply(pair("p|가|없다", "p|나|B-7", "나루 창고", "0.9"),
                pair("p|가|A-1", "p|나|없다", "나루 창고", "0.9"),
                // 읽은 개체와 가리킨 개체를 뒤바꾼 것.
                pair("p|나|B-7", "p|가|A-1", "나루 창고", "0.9")));

        assertThat(picked.accepted()).isEmpty();
        assertThat(picked.unknownEntity()).isEqualTo(3);
    }

    @Test
    void 근거가_그_개체의_글에_없거나_가리킨_개체의_이름이_들어_있지_않으면_버린다() {
        RelationSuggester.Picked picked = pick(reply(
                // 모델이 지어낸 글.
                pair("p|가|A-1", "p|나|B-7", "나루 창고에 보낸다", "0.9"),
                // 다른 개체의 글.
                pair("p|가|A-2", "p|나|B-7", "나루 창고와 함께 한다", "0.9"),
                // 글에는 있으나 가리킨 개체의 이름도 키도 없다.
                pair("p|가|A-1", "p|나|B-7", "이 일은", "0.9"),
                // 다른 개체의 이름이 든 글.
                pair("p|가|A-2", "p|나|B-7", "마루 창고에 맡긴다", "0.9")));

        assertThat(picked.accepted()).isEmpty();
        assertThat(picked.missingEvidence()).isEqualTo(4);
    }

    @Test
    void 이미_있는_쌍과_한_답에_두_번_나온_쌍은_넣지_않는다() {
        RelationSuggester.Picked picked = RelationSuggester.pick(
                reply(pair("p|가|A-1", "p|나|B-7", "나루 창고", "0.9"), pair("p|가|A-2", "p|나|B-8", "마루 창고", "0.4"),
                        pair("p|가|A-2", "p|나|B-8", "마루 창고에 맡긴다", "0.9")),
                READERS, NAMED, Set.of(new RelationSuggester.Pair("p|가|A-1", "p|나|B-7")));

        // 앞의 것만 넣는다.
        assertThat(picked.accepted()).containsExactly(
                new RelationSuggester.Suggested("p|가|A-2", "p|나|B-8", "메모", "마루 창고", new BigDecimal("0.400")));
        assertThat(picked.existing()).isEqualTo(2);
    }

    @Test
    void 꼴이_틀린_항목은_버리고_나머지는_받는다() {
        String longText = "나루 창고".repeat(120);
        RelationSuggester.Picked picked = pick(reply("{\"reader\":\"p|가|A-1\",\"named\":\"p|나|B-7\"}",
                pair("p|가|A-1", "p|나|B-7", "나루 창고", "1.5"), pair("p|가|A-1", "p|나|B-7", "나루 창고", "-0.1"),
                pair("p|가|A-1", "p|나|B-7", "나루 창고", "\"높음\""), pair("p|가|A-1", "p|나|B-7", "나", "0.5"),
                pair("p|가|A-1", "p|나|B-7", longText, "0.5"), "\"글자\"", "{\"reader\":7,\"named\":\"p|나|B-7\",\"evidence\":\"나루 창고\",\"confidence\":0.5}",
                pair("p|가|A-1", "p|나|B-7", "나루 창고", "0.5")));

        assertThat(picked.malformed()).isEqualTo(8);
        assertThat(picked.accepted()).hasSize(1);
    }

    @Test
    void 키는_낱말로_들어_있어야_하고_빈_키와_한_글자의_이름은_근거로_보지_않는다() {
        RelationSuggester.Reader reader = new RelationSuggester.Reader("p|가|R-1", "R-1",
                List.of(new RelationSuggester.Text("메모", "P-10 과 P-1을 함께 본다. A7 은 따로다. 물 창고")));
        RelationSuggester.Named short1 = new RelationSuggester.Named("p|나|P-1", "P-1", List.of());
        RelationSuggester.Named seven = new RelationSuggester.Named("p|나|7", "7", List.of("물"));
        RelationSuggester.Named blank = new RelationSuggester.Named("p|나|빈", " ", List.of("", " "));
        List<RelationSuggester.Named> named = List.of(short1, seven, blank);

        RelationSuggester.Picked picked = RelationSuggester.pick(reply(
                // 키 "P-1" 은 "P-10" 의 한 토막이다: 받지 않는다.
                pair("p|가|R-1", "p|나|P-1", "P-10 과", "0.9"),
                // 한글 (조사)이 붙은 키는 받는다.
                pair("p|가|R-1", "p|나|P-1", "P-1을 함께 본다", "0.9"),
                // 키 "7" 은 "A7" 의 한 토막이고, 이름 "물" 은 한 글자다.
                pair("p|가|R-1", "p|나|7", "A7 은 따로다. 물 창고", "0.9"),
                // 빈 키와 빈 이름은 어느 글에도 들어 있지 않은 것이다.
                pair("p|가|R-1", "p|나|빈", "함께 본다", "0.9")), List.of(reader), named, Set.of());

        assertThat(picked.accepted()).extracting(RelationSuggester.Suggested::namedId, RelationSuggester.Suggested::evidence)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("p|나|P-1", "P-1을 함께 본다"));
        assertThat(picked.missingEvidence()).isEqualTo(3);
    }

    @Test
    void 잇는_기호나_다른_글자_체계의_글자가_붙은_키는_다른_키의_한_토막이다() {
        RelationSuggester.Reader reader = new RelationSuggester.Reader("p|가|R-1", "R-1", List.of(new RelationSuggester.Text("메모",
                "KR-P-1 은 옛것. P-1-2 와 P-1.5 와 P-1/3 과 P_1 은 다르다. клапан 을 본다. 끝은 P-1. 그리고 (кл) 도 본다.")));
        RelationSuggester.Named latin = new RelationSuggester.Named("p|나|P-1", "P-1", List.of());
        RelationSuggester.Named cyrillic = new RelationSuggester.Named("p|나|кл", "кл", List.of());
        List<RelationSuggester.Named> named = List.of(latin, cyrillic);

        RelationSuggester.Picked picked = RelationSuggester.pick(reply(
                // 앞에 잇는 기호와 글자가 붙었다.
                pair("p|가|R-1", "p|나|P-1", "KR-P-1 은 옛것", "0.9"),
                // 뒤에 잇는 기호와 숫자가 붙었다 (- . /).
                pair("p|가|R-1", "p|나|P-1", "P-1-2 와 P-1.5 와 P-1/3 과", "0.9"),
                // 다른 글자 체계의 글자가 붙은 키.
                pair("p|가|R-1", "p|나|кл", "клапан 을 본다", "0.9"),
                // 문장의 끝의 마침표는 잇는 기호가 아니다: 뒤에 글자가 없다.
                pair("p|가|R-1", "p|나|P-1", "끝은 P-1. 그리고", "0.9"),
                // 괄호 안의 키.
                pair("p|가|R-1", "p|나|кл", "(кл) 도 본다", "0.9")), List.of(reader), named, Set.of());

        assertThat(picked.accepted()).extracting(RelationSuggester.Suggested::namedId, RelationSuggester.Suggested::evidence)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("p|나|P-1", "끝은 P-1. 그리고"),
                    org.assertj.core.groups.Tuple.tuple("p|나|кл", "(кл) 도 본다"));
        assertThat(picked.missingEvidence()).isEqualTo(3);
    }

    @Test
    void 담을_수_없는_확신은_꼴이_틀린_것이고_쌍이_한도를_넘는_답은_읽을_수_없는_답이다() {
        RelationSuggester.Picked picked = pick(reply(pair("p|가|A-1", "p|나|B-7", "나루 창고", "1e999999999"),
                pair("p|가|A-1", "p|나|B-7", "나루 창고", "0.5")));

        assertThat(picked.malformed()).isEqualTo(1);
        assertThat(picked.accepted()).hasSize(1);

        // 개체의 글에 심은 지시를 모델이 따라 쌍을 무더기로 답해도 제안이 쌓이지 않는다.
        String[] many = new String[RelationSuggester.MAX_PAIRS_PER_REPLY + 1];
        java.util.Arrays.fill(many, pair("p|가|A-1", "p|나|B-7", "나루 창고", "1"));
        assertThatThrownBy(() -> pick(reply(many))).isInstanceOf(UnreadableSuggestionException.class).hasMessageContaining("한도");
        String[] atLimit = new String[RelationSuggester.MAX_PAIRS_PER_REPLY];
        java.util.Arrays.fill(atLimit, pair("p|가|A-1", "p|나|B-7", "나루 창고", "1"));
        assertThat(pick(reply(atLimit)).accepted()).hasSize(1);
    }

    @Test
    void 자기_자신을_가리킨_쌍은_버린다() {
        RelationSuggester.Reader self = new RelationSuggester.Reader("p|가|S-1", "S-1",
                List.of(new RelationSuggester.Text("메모", "S-1 은 스스로 한다")));
        RelationSuggester.Named same = new RelationSuggester.Named("p|가|S-1", "S-1", List.of());

        RelationSuggester.Picked picked = RelationSuggester.pick(reply(pair("p|가|S-1", "p|가|S-1", "S-1 은 스스로 한다", "0.9")),
                List.of(self), List.of(same), Set.of());

        assertThat(picked.accepted()).isEmpty();
        assertThat(picked.unknownEntity()).isEqualTo(1);
    }

    @Test
    void 읽을_수_없는_답은_읽을_수_없다고_던진다() {
        for (String broken : List.of("", "모델의 말", "{\"pairs\":7}", "[]", "{\"다른\":[]}", "{\"pairs\":[")) {
            assertThatThrownBy(() -> pick(broken)).as(broken).isInstanceOf(UnreadableSuggestionException.class);
        }
        // 가리킬 것이 없다는 답은 읽을 수 있는 답이다.
        assertThat(pick("{\"pairs\":[]}").accepted()).isEmpty();
    }

    // ── 물음 ───────────────────────────────────────────────────────

    @Test
    void 물음은_읽을_개체의_글과_가리킬_개체의_이름을_준_차례대로_담는다() {
        RelationSuggester.Sought sought = new RelationSuggester.Sought("함께한다", "함께 하는 곳", "가", "나");
        JsonNode question = JSON.readTree(RelationSuggester.question(sought, false, READERS, NAMED));

        assertThat(question.path("relation").path("name").asString()).isEqualTo("함께한다");
        assertThat(question.path("relation").path("label").asString()).isEqualTo("함께 하는 곳");
        // 방향을 모델이 알게 양 끝의 유형과, 읽는 쪽이 어느 쪽인지를 준다.
        assertThat(question.path("relation").path("from").asString()).isEqualTo("가");
        assertThat(question.path("relation").path("to").asString()).isEqualTo("나");
        assertThat(question.path("readersAre").asString()).isEqualTo("from");
        assertThat(JSON.readTree(RelationSuggester.question(sought, true, READERS, NAMED)).path("readersAre").asString())
            .isEqualTo("to");
        assertThat(question.path("readers")).hasSize(2);
        assertThat(question.path("readers").get(0).path("id").asString()).isEqualTo("p|가|A-1");
        assertThat(question.path("readers").get(0).path("texts").get(0).asString()).isEqualTo("이 일은 나루 창고와 함께 한다. 담당은 B-7 이다.");
        assertThat(question.path("named").get(1).path("names").get(0).asString()).isEqualTo("마루 창고");
        assertThat(question.path("named").get(1).path("key").asString()).isEqualTo("B-8");
        // 두 번 만들어도 같다.
        assertThat(RelationSuggester.question(sought, false, READERS, NAMED))
            .isEqualTo(RelationSuggester.question(sought, false, READERS, NAMED));
    }

    @Test
    void 읽을_개체를_글자의_한도로_묶고_하나가_한도보다_길면_그것만으로_한_묶음이다() {
        RelationSuggester.Reader big = new RelationSuggester.Reader("p|가|큰것", "큰것",
                List.of(new RelationSuggester.Text("메모", "가".repeat(50))));
        RelationSuggester.Reader small1 = new RelationSuggester.Reader("p|가|작1", "작1",
                List.of(new RelationSuggester.Text("메모", "나".repeat(10))));
        RelationSuggester.Reader small2 = new RelationSuggester.Reader("p|가|작2", "작2",
                List.of(new RelationSuggester.Text("메모", "다".repeat(10)), new RelationSuggester.Text("비고", "라".repeat(5))));
        RelationSuggester.Reader none = new RelationSuggester.Reader("p|가|빈것", "빈것", List.of());

        List<List<RelationSuggester.Reader>> chunks = RelationSuggester.chunks(List.of(small1, big, none, small2, small1), 30);

        // 글이 없는 개체는 묻지 않는다.
        assertThat(chunks).containsExactly(List.of(small1), List.of(big), List.of(small2, small1));
        assertThat(RelationSuggester.chunks(List.of(), 30)).isEmpty();
        assertThat(RelationSuggester.textChars(List.of(small1, big, none, small2))).isEqualTo(75);
        assertThatThrownBy(() -> RelationSuggester.chunks(List.of(small1), 0)).isInstanceOf(IllegalArgumentException.class);
    }

    // ── 붙여 넣은 글 (셋째 바탕) ──────────────────────────────────────

    private static final String PASTED = "회의에서 정한 것. A-1 은 나루 창고와 함께 한다.\nA-2 의 일은 미룬다. 마루 창고는 따로 본다.";

    private static final List<RelationSuggester.Named> SOURCES = List.of(new RelationSuggester.Named("p|가|A-1", "A-1", List.of("첫째 일")),
            new RelationSuggester.Named("p|가|A-2", "A-2", List.of("둘째 일")));

    private static String textPair(String from, String to, String evidence, String confidence) {
        return "{\"from\":\"" + from + "\",\"to\":\"" + to + "\",\"evidence\":\"" + evidence + "\",\"confidence\":" + confidence
                + "}";
    }

    private static RelationSuggester.Picked pickFromText(String reply) {
        return RelationSuggester.pickFromText(reply, PASTED, SOURCES, NAMED, Set.of());
    }

    @Test
    void 붙여_넣은_글의_구절에_양_끝의_이름이나_키가_모두_있으면_받는다() {
        RelationSuggester.Picked picked = pickFromText(reply(textPair("p|가|A-1", "p|나|B-7", "A-1 은 나루 창고와 함께 한다", "0.9")));

        // 근거의 속성은 없다: 글의 주인인 개체가 없다.
        assertThat(picked.accepted()).containsExactly(
                new RelationSuggester.Suggested("p|가|A-1", "p|나|B-7", null, "A-1 은 나루 창고와 함께 한다", new BigDecimal("0.900")));
        assertThat(picked.discarded()).isZero();
        assertThat(pickFromText(reply(textPair("p|가|A-1", "p|나|B-7", "A-1 은 나루 창고와 함께 한다", "0.9")))).isEqualTo(picked);
    }

    @Test
    void 붙여_넣은_글에_없는_구절과_한쪽_끝만_든_구절은_버린다() {
        RelationSuggester.Picked picked = pickFromText(reply(
                // 글에 없는 구절 (모델이 고쳐 적었다).
                textPair("p|가|A-1", "p|나|B-7", "A-1 은 나루 창고와 함께한다", "0.9"),
                // 글에 있으나 도착의 이름만 있다.
                textPair("p|가|A-1", "p|나|B-7", "나루 창고와 함께 한다", "0.9"),
                // 글에 있으나 출발의 키만 있다.
                textPair("p|가|A-2", "p|나|B-8", "A-2 의 일은 미룬다", "0.9"),
                // 글에 있으나 가리킨 도착 (나루 창고)이 아니라 다른 개체의 이름이 있다.
                textPair("p|가|A-2", "p|나|B-7", "A-2 의 일은 미룬다. 마루 창고는 따로 본다.", "0.9")));

        assertThat(picked.accepted()).isEmpty();
        assertThat(picked.missingEvidence()).isEqualTo(4);
    }

    @Test
    void 붙여_넣은_글에서도_준_것에_없는_개체와_끝이_뒤바뀐_쌍과_이미_있는_쌍과_틀린_꼴은_버린다() {
        String good = textPair("p|가|A-1", "p|나|B-7", "A-1 은 나루 창고와 함께 한다", "0.5");
        RelationSuggester.Picked picked = pickFromText(reply(good, good,
                // 준 것에 없는 개체.
                textPair("p|가|A-9", "p|나|B-7", "A-1 은 나루 창고와 함께 한다", "0.5"),
                // 출발과 도착이 뒤바뀌었다: 출발은 출발 쪽에서, 도착은 도착 쪽에서 골라야 한다.
                textPair("p|나|B-7", "p|가|A-1", "A-1 은 나루 창고와 함께 한다", "0.5"),
                // 꼴이 틀렸다.
                "{\"from\":\"p|가|A-1\",\"to\":\"p|나|B-7\",\"evidence\":\"A-1 은 나루 창고와 함께 한다\"}",
                textPair("p|가|A-1", "p|나|B-7", "A-1 은 나루 창고와 함께 한다", "1.5"), "7"));

        assertThat(picked.accepted()).hasSize(1);
        assertThat(picked.existing()).isEqualTo(1);
        assertThat(picked.unknownEntity()).isEqualTo(2);
        assertThat(picked.malformed()).isEqualTo(3);
        // 이미 있는 쌍 (출발, 도착)은 넣지 않는다.
        assertThat(RelationSuggester.pickFromText(reply(good), PASTED, SOURCES, NAMED, Set.of(new RelationSuggester.Pair("p|가|A-1", "p|나|B-7")))
            .existing()).isEqualTo(1);
        assertThatThrownBy(() -> pickFromText("모델의 말")).isInstanceOf(UnreadableSuggestionException.class);
    }

    @Test
    void 같은_유형끼리_잇는_관계에서_자기_자신과의_쌍은_버린다() {
        List<RelationSuggester.Named> both = List.of(NARU, MARU);
        String text = "나루 창고는 마루 창고 곁에 있다. 나루 창고는 나루 창고다.";

        RelationSuggester.Picked picked = RelationSuggester.pickFromText(reply(textPair("p|나|B-7", "p|나|B-8", "나루 창고는 마루 창고 곁에 있다", "0.5"),
                textPair("p|나|B-7", "p|나|B-7", "나루 창고는 나루 창고다", "0.5")), text, both, both, Set.of());

        assertThat(picked.accepted()).extracting(RelationSuggester.Suggested::namedId).containsExactly("p|나|B-8");
        assertThat(picked.unknownEntity()).isEqualTo(1);
    }

    @Test
    void 한_개체의_이름이_다른_개체의_이름의_한_토막이면_한_번_나온_것으로_둘을_채우지_못한다() {
        List<RelationSuggester.Named> parts = List.of(new RelationSuggester.Named("p|가|K-1", "K-1", List.of("마개")));
        List<RelationSuggester.Named> works = List.of(new RelationSuggester.Named("p|나|W-1", "W-1", List.of("마개 바꾸는 일")));
        String text = "마개 바꾸는 일은 봄에 한다. 마개 바꾸는 일에는 마개 둘이 든다.";

        RelationSuggester.Picked picked = RelationSuggester.pickFromText(reply(
                // 이름이 한 번만 나온다: 도착의 이름 안의 토막이 출발의 이름이다.
                textPair("p|가|K-1", "p|나|W-1", "마개 바꾸는 일은 봄에 한다", "0.5"),
                // 겹치지 않는 자리에 둘 다 있다.
                textPair("p|가|K-1", "p|나|W-1", "마개 바꾸는 일에는 마개 둘이 든다", "0.5")), text, parts, works, Set.of());

        assertThat(picked.accepted()).extracting(RelationSuggester.Suggested::evidence).containsExactly("마개 바꾸는 일에는 마개 둘이 든다");
        assertThat(picked.missingEvidence()).isEqualTo(1);
    }

    @Test
    void 같은_유형끼리_잇는_관계에서_방향만_뒤집힌_쌍은_한_답에서_한_번만_받는다() {
        List<RelationSuggester.Named> both = List.of(NARU, MARU);
        String text = "나루 창고는 마루 창고 곁에 있다.";

        RelationSuggester.Picked picked = RelationSuggester.pickFromText(reply(textPair("p|나|B-7", "p|나|B-8", "나루 창고는 마루 창고 곁에 있다", "0.5"),
                textPair("p|나|B-8", "p|나|B-7", "나루 창고는 마루 창고 곁에 있다", "0.5")), text, both, both, Set.of());

        assertThat(picked.accepted()).extracting(RelationSuggester.Suggested::readerId, RelationSuggester.Suggested::namedId)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("p|나|B-7", "p|나|B-8"));
        assertThat(picked.existing()).isEqualTo(1);
    }

    @Test
    void 구절을_키의_가운데에서_잘라도_글에서_다른_키의_한_토막이면_받지_않는다() {
        // 글이 말하는 것은 B-70 과 XA-1 이다: 모델이 구절을 키의 가운데에서 잘라 B-7 과 A-1 로 보이게 했다.
        String text = "A-1 은 B-70 에 맡긴다. XA-1 은 B-7 에 맡긴다. A-2 는 B-8 에 맡긴다.";

        RelationSuggester.Picked picked = RelationSuggester.pickFromText(reply(
                textPair("p|가|A-1", "p|나|B-7", "A-1 은 B-7", "0.5"),
                textPair("p|가|A-1", "p|나|B-7", "A-1 은 B-7 에 맡긴다", "0.5"),
                // 글에서도 낱말로 든 키는 받는다.
                textPair("p|가|A-2", "p|나|B-8", "A-2 는 B-8", "0.5")), text, SOURCES, NAMED, Set.of());

        assertThat(picked.accepted()).extracting(RelationSuggester.Suggested::readerId).containsExactly("p|가|A-2");
        assertThat(picked.missingEvidence()).isEqualTo(2);
    }

    @Test
    void 개체의_글에서도_구절을_키의_가운데에서_자른_것은_받지_않는다() {
        RelationSuggester.Reader reader = new RelationSuggester.Reader("p|가|A-1", "A-1",
                List.of(new RelationSuggester.Text("메모", "담당은 B-70 이다"), new RelationSuggester.Text("비고", "곁의 일은 B-8 이다")));

        RelationSuggester.Picked picked = RelationSuggester.pick(reply(pair("p|가|A-1", "p|나|B-7", "담당은 B-7", "0.5"),
                pair("p|가|A-1", "p|나|B-8", "곁의 일은 B-8", "0.5")), List.of(reader), NAMED, Set.of());

        assertThat(picked.accepted()).extracting(RelationSuggester.Suggested::namedId).containsExactly("p|나|B-8");
        assertThat(picked.missingEvidence()).isEqualTo(1);
    }

    @Test
    void 같은_유형끼리_잇는_관계에서_이미_있는_쌍을_방향만_뒤집은_쌍은_받지_않는다() {
        List<RelationSuggester.Named> both = List.of(NARU, MARU);
        String text = "나루 창고는 마루 창고 곁에 있다.";

        // 나루 → 마루가 이미 있다 (관계로 있거나 앞서 제안됐거나 물리쳤다).
        RelationSuggester.Picked picked = RelationSuggester.pickFromText(reply(textPair("p|나|B-8", "p|나|B-7", "나루 창고는 마루 창고 곁에 있다", "0.5")),
                text, both, both, Set.of(new RelationSuggester.Pair("p|나|B-7", "p|나|B-8")));

        assertThat(picked.accepted()).isEmpty();
        assertThat(picked.existing()).isEqualTo(1);
        // 양 끝의 유형이 다른 관계에서는 뒤집힌 쌍이 있을 수 없다: 이미 있는 쌍의 거꾸로가 섞여 있어도 받는다.
        assertThat(RelationSuggester.pickFromText(reply(textPair("p|가|A-1", "p|나|B-7", "A-1 은 나루 창고와 함께 한다", "0.9")), PASTED, SOURCES,
                NAMED, Set.of(new RelationSuggester.Pair("p|나|B-7", "p|가|A-1"))).accepted()).hasSize(1);
    }

    @Test
    void 거꾸로를_막는_쌍은_따로_받는다_물리친_쌍의_거꾸로는_받는다() {
        List<RelationSuggester.Named> both = List.of(NARU, MARU);
        String text = "나루 창고는 마루 창고 곁에 있다.";
        String reversed = reply(textPair("p|나|B-8", "p|나|B-7", "나루 창고는 마루 창고 곁에 있다", "0.5"));
        Set<RelationSuggester.Pair> known = Set.of(new RelationSuggester.Pair("p|나|B-7", "p|나|B-8"));

        // 나루 → 마루가 앞서 제안됐다가 물리쳐졌다 (이미 있는 쌍이지만 거꾸로를 막지는 않는다): 마루 → 나루는 받는다.
        RelationSuggester.Picked afterRejection = RelationSuggester.pickFromText(reversed, text, both, both, known, Set.of(),
                RelationSuggester.MAX_PAIRS_PER_REPLY);
        assertThat(afterRejection.accepted()).extracting(RelationSuggester.Suggested::readerId).containsExactly("p|나|B-8");
        // 물리친 그 방향은 여전히 다시 받지 않는다.
        assertThat(RelationSuggester.pickFromText(reply(textPair("p|나|B-7", "p|나|B-8", "나루 창고는 마루 창고 곁에 있다", "0.5")), text, both,
                both, known, Set.of(), RelationSuggester.MAX_PAIRS_PER_REPLY).existing()).isEqualTo(1);
        // 나루 → 마루가 이어져 있거나 확인을 기다리면 거꾸로를 막는다.
        assertThat(RelationSuggester.pickFromText(reversed, text, both, both, known, known, RelationSuggester.MAX_PAIRS_PER_REPLY).existing())
            .isEqualTo(1);
        // 한 답에서 앞서 받은 쌍의 거꾸로는 늘 받지 않는다.
        RelationSuggester.Picked twice = RelationSuggester.pickFromText(reply(textPair("p|나|B-7", "p|나|B-8", "나루 창고는 마루 창고 곁에 있다", "0.5"),
                textPair("p|나|B-8", "p|나|B-7", "나루 창고는 마루 창고 곁에 있다", "0.5")), text, both, both, Set.of(), Set.of(),
                RelationSuggester.MAX_PAIRS_PER_REPLY);
        assertThat(twice.accepted()).hasSize(1);
        assertThat(twice.existing()).isEqualTo(1);
    }

    @Test
    void 붙여_넣은_글의_물음은_글과_양_끝의_개체를_준_차례대로_담는다() {
        RelationSuggester.Sought sought = new RelationSuggester.Sought("함께한다", "함께 하는 곳", "가", "나");
        JsonNode question = JSON.readTree(RelationSuggester.questionFromText(sought, PASTED, SOURCES, NAMED));

        assertThat(question.path("relation").path("name").asString()).isEqualTo("함께한다");
        assertThat(question.path("relation").path("from").asString()).isEqualTo("가");
        assertThat(question.path("relation").path("to").asString()).isEqualTo("나");
        assertThat(question.path("text").asString()).isEqualTo(PASTED);
        assertThat(question.path("from")).hasSize(2);
        assertThat(question.path("from").get(1).path("id").asString()).isEqualTo("p|가|A-2");
        assertThat(question.path("from").get(1).path("names").get(0).asString()).isEqualTo("둘째 일");
        assertThat(question.path("to").get(0).path("key").asString()).isEqualTo("B-7");
        assertThat(RelationSuggester.questionFromText(sought, PASTED, SOURCES, NAMED))
            .isEqualTo(RelationSuggester.questionFromText(sought, PASTED, SOURCES, NAMED));
    }
}
