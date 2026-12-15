package com.altumlab.tabnit.assist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 온톨로지의 초안 (기능 7-6, 카드 N-07): 모델에게 줄 물음을 만들고, 모델의 답을 읽어 받을 수 있는 줄과 거른 줄로 가른다.
 * 모델을 부르지 않는다: 답의 글을 적어 주고 읽는 것만 본다. 모든 이름은 지어낸 것이다.
 */
class OntologyDrafterTest {

    private static final OntologyDrafter.Known KNOWN = new OntologyDrafter.Known(
            List.of(new OntologyDrafter.EntityType("가유형", "가 유형", List.of())),
            List.of(new OntologyDrafter.RelationType("가관계", "가 관계", "가유형", "가유형", "BOTH")),
            List.of(new OntologyDrafter.Attribute("가속성", "가 속성", "가유형", "STRING")));

    @Test
    void 답의_유형과_관계_유형과_속성을_답의_차례대로_읽는다() {
        OntologyDrafter.Draft draft = OntologyDrafter.read(KNOWN, """
                {"entityTypes": [{"name": "나유형", "label": "나 유형"}, {"name": "다유형", "label": "다 유형", "parents": ["나유형"]}],
                 "relationTypes": [{"name": "나관계", "label": "나 관계", "sourceType": "다유형", "targetType": "가유형",
                                    "impactDirection": "SOURCE_TO_TARGET"}],
                 "attributes": [{"name": "나속성", "label": "나 속성", "entityType": "나유형", "valueFormat": "DATE"}]}
                """);

        assertThat(draft.entityTypes()).containsExactly(new OntologyDrafter.EntityType("나유형", "나 유형", List.of()),
                new OntologyDrafter.EntityType("다유형", "다 유형", List.of("나유형")));
        assertThat(draft.relationTypes())
            .containsExactly(new OntologyDrafter.RelationType("나관계", "나 관계", "다유형", "가유형", "SOURCE_TO_TARGET"));
        assertThat(draft.attributes()).containsExactly(new OntologyDrafter.Attribute("나속성", "나 속성", "나유형", "DATE"));
        assertThat(draft.skipped()).isEmpty();
    }

    @Test
    void 글머리와_코드_울타리가_붙은_답도_읽고_상위_유형이_뒤에_적혀_있어도_받는다() {
        OntologyDrafter.Draft draft = OntologyDrafter.read(KNOWN, """
                초안입니다.
                ```json
                {"entityTypes": [{"name": "다유형", "label": "다 유형", "parent": "나유형"}, {"name": "나유형"}]}
                ```
                """);

        // 이름표가 없으면 이름을 이름표로 쓴다. 차례는 답의 차례다.
        assertThat(draft.entityTypes()).containsExactly(new OntologyDrafter.EntityType("다유형", "다 유형", List.of("나유형")),
                new OntologyDrafter.EntityType("나유형", "나유형", List.of()));
        assertThat(draft.relationTypes()).isEmpty();
        assertThat(draft.attributes()).isEmpty();
        assertThat(draft.skipped()).isEmpty();
    }

    @Test
    void 받을_수_없는_줄만_까닭과_함께_거르고_나머지는_받는다() {
        OntologyDrafter.Draft draft = OntologyDrafter.read(KNOWN, """
                {"entityTypes": [{"name": "가유형", "label": "이미 있다"}, {"name": "가속성"}, {"name": "새 유형"}, {"label": "이름이 없다"},
                                 {"name": "나유형"}, {"name": "나유형", "label": "겹친다"}, {"name": "라유형", "parents": ["없는유형"]},
                                 {"name": "마유형", "parents": ["마유형"]}, "글자"],
                 "relationTypes": [{"name": "나관계", "sourceType": "나유형", "targetType": "없는유형", "impactDirection": "BOTH"},
                                   {"name": "다관계", "sourceType": "나유형", "targetType": "가유형", "impactDirection": "SIDEWAYS"},
                                   {"name": "라관계", "sourceType": "나유형", "targetType": "가유형", "impactDirection": "NONE"}],
                 "attributes": [{"name": "나속성", "entityType": "라유형", "valueFormat": "STRING"},
                                {"name": "다속성", "entityType": "나유형", "valueFormat": "MONEY"},
                                {"name": "라관계", "entityType": "나유형", "valueFormat": "STRING"},
                                {"name": "라속성", "entityType": "나유형", "valueFormat": "INTEGER"}]}
                """);

        assertThat(draft.entityTypes()).extracting(OntologyDrafter.EntityType::name).containsExactly("나유형");
        assertThat(draft.relationTypes()).extracting(OntologyDrafter.RelationType::name).containsExactly("라관계");
        assertThat(draft.attributes()).extracting(OntologyDrafter.Attribute::name).containsExactly("라속성");
        assertThat(draft.skipped()).extracting(OntologyDrafter.Skipped::kind, OntologyDrafter.Skipped::name)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("ENTITY_TYPE", "가유형"),
                    org.assertj.core.groups.Tuple.tuple("ENTITY_TYPE", "가속성"),
                    org.assertj.core.groups.Tuple.tuple("ENTITY_TYPE", "새 유형"),
                    org.assertj.core.groups.Tuple.tuple("ENTITY_TYPE", ""),
                    org.assertj.core.groups.Tuple.tuple("ENTITY_TYPE", "나유형"),
                    org.assertj.core.groups.Tuple.tuple("ENTITY_TYPE", "라유형"),
                    org.assertj.core.groups.Tuple.tuple("ENTITY_TYPE", "마유형"),
                    org.assertj.core.groups.Tuple.tuple("ENTITY_TYPE", ""),
                    org.assertj.core.groups.Tuple.tuple("RELATION_TYPE", "나관계"),
                    org.assertj.core.groups.Tuple.tuple("RELATION_TYPE", "다관계"),
                    org.assertj.core.groups.Tuple.tuple("ATTRIBUTE", "나속성"),
                    org.assertj.core.groups.Tuple.tuple("ATTRIBUTE", "다속성"),
                    org.assertj.core.groups.Tuple.tuple("ATTRIBUTE", "라관계"));
        assertThat(draft.skipped()).allSatisfy(one -> assertThat(one.reason()).isNotBlank());
    }

    @Test
    void 한도를_넘는_줄은_거르고_긴_이름은_받지_않는다() {
        StringBuilder types = new StringBuilder();
        for (int i = 0; i < OntologyDrafter.MAX_ITEMS + 2; i++) {
            types.append(i == 0 ? "" : ",").append("{\"name\": \"유형").append(i).append("\"}");
        }
        OntologyDrafter.Draft draft = OntologyDrafter.read(KNOWN,
                "{\"entityTypes\": [" + types + ", {\"name\": \"" + "긴".repeat(201) + "\"}]}");

        assertThat(draft.entityTypes()).hasSize(OntologyDrafter.MAX_ITEMS);
        assertThat(draft.skipped()).hasSize(3);
        // 거른 줄의 이름은 길어도 잘라 싣는다.
        assertThat(draft.skipped()).allSatisfy(one -> assertThat(one.name().length()).isLessThanOrEqualTo(200));
    }

    @Test
    void 초안으로_읽을_수_없는_답은_까닭을_알린다() {
        for (String answer : List.of("", "초안을 만들지 못했습니다.", "[1, 2]", "{\"entityTypes\": ", "{\"entityTypes\": \"글자\"}")) {
            assertThatThrownBy(() -> OntologyDrafter.read(KNOWN, answer)).isInstanceOfSatisfying(ModelUnavailableException.class,
                    e -> assertThat(e.reason()).isEqualTo(ModelUnavailableException.Reason.UNREADABLE));
        }
        // 빈 초안은 읽힌 것이다.
        assertThat(OntologyDrafter.read(KNOWN, "{}").entityTypes()).isEmpty();
    }

    @Test
    void 물음에는_있는_정의의_이름과_준_자료가_실리고_자료의_한도를_넘으면_묻지_않는다() {
        String question = OntologyDrafter.question(KNOWN, "지어낸 업무의 글");

        assertThat(question).contains("가유형", "가관계", "가속성", "지어낸 업무의 글");
        assertThatThrownBy(() -> OntologyDrafter.question(KNOWN, "글".repeat(OntologyDrafter.MAX_MATERIAL + 1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OntologyDrafter.question(KNOWN, "  ")).isInstanceOf(IllegalArgumentException.class);
    }
}
