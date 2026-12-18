package com.altumlab.tabnit.assist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 카드 N-06 수용 기준: 제안은 확인을 기다리는 것으로 저장되고, 확인하거나 물리친 것은 누가 언제 했는지와 함께 남으며,
 * 한 번 제안된 쌍 (물리친 것 포함)은 다시 넣지 않는다. 실제 PostgreSQL 에 api 모듈의 스키마 변경 파일을 적용해 돌린다.
 * 모든 이름과 값은 지어낸 것이다. 시험마다 다른 Pack 식별자를 써서 서로 섞이지 않게 한다.
 */
class RelationSuggestionsTest {

    private static final DataSource DATA_SOURCE = start();

    private static final Instant AT = Instant.parse("2026-03-02T01:02:03Z");

    private static final LocalDate AS_OF = LocalDate.parse("2026-03-01");

    private final RelationSuggestions suggestions = new RelationSuggestions(DATA_SOURCE);

    private static DataSource start() {
        PostgreSQLContainer container = new PostgreSQLContainer(com.altumlab.tabnit.common.testing.TestDatabaseImage.get());
        container.start();
        Flyway.configure().dataSource(container.getJdbcUrl(), container.getUsername(), container.getPassword())
            .locations("filesystem:../api/src/main/resources/db/migration").load().migrate();
        return new DriverManagerDataSource(container.getJdbcUrl(), container.getUsername(), container.getPassword());
    }

    private static RelationSuggestions.New pair(String source, String target) {
        return new RelationSuggestions.New(source, target, source, "메모", "근거의 글 " + target, new BigDecimal("0.750"));
    }

    @Test
    void 넣은_제안은_확인을_기다리는_것으로_넣은_차례대로_읽힌다() {
        int added = suggestions.add("rs-order", "함께한다", AS_OF, List.of(pair("s-2", "t-1"), pair("s-1", "t-9"), pair("s-1", "t-2")),
                "made-up-model", "asker", AT);

        List<RelationSuggestions.Suggestion> list = suggestions.list("rs-order", null);

        assertThat(added).isEqualTo(3);
        assertThat(list).extracting(RelationSuggestions.Suggestion::sourceEntityId, RelationSuggestions.Suggestion::targetEntityId)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("s-2", "t-1"), org.assertj.core.groups.Tuple.tuple("s-1", "t-9"),
                    org.assertj.core.groups.Tuple.tuple("s-1", "t-2"));
        RelationSuggestions.Suggestion first = list.get(0);
        assertThat(first.status()).isEqualTo(RelationSuggestions.Status.PENDING);
        assertThat(first.relationType()).isEqualTo("함께한다");
        assertThat(first.asOf()).isEqualTo(AS_OF);
        assertThat(first.evidenceEntityId()).isEqualTo("s-2");
        assertThat(first.evidenceAttribute()).isEqualTo("메모");
        assertThat(first.evidence()).isEqualTo("근거의 글 t-1");
        assertThat(first.confidence()).isEqualByComparingTo("0.75");
        assertThat(first.modelName()).isEqualTo("made-up-model");
        assertThat(first.requestedBy()).isEqualTo("asker");
        assertThat(first.requestedAt()).isEqualTo(AT);
        assertThat(first.decidedBy()).isNull();
        assertThat(first.editionId()).isNull();
        // 두 번 읽어도 같다. 다른 Pack 의 것은 섞이지 않는다.
        assertThat(suggestions.list("rs-order", null)).isEqualTo(list);
        assertThat(suggestions.list("rs-other", null)).isEmpty();
        assertThat(suggestions.find(first.id())).contains(first);
        assertThat(suggestions.find(Long.MAX_VALUE)).isEmpty();
    }

    @Test
    void 한_번_제안된_쌍은_물리친_것도_다시_넣지_않는다() {
        suggestions.add("rs-again", "함께한다", AS_OF, List.of(pair("s-1", "t-1"), pair("s-1", "t-2")), "m", "asker", AT);
        long rejected = suggestions.list("rs-again", null).get(0).id();
        suggestions.decide(rejected, RelationSuggestions.Status.REJECTED, "decider", AT.plusSeconds(60), "관계가 아니다", null);

        int added = suggestions.add("rs-again", "함께한다", AS_OF.plusDays(1),
                List.of(pair("s-1", "t-1"), pair("s-1", "t-2"), pair("s-1", "t-3"), pair("s-1", "t-3")), "m", "asker", AT.plusSeconds(120));

        // 새 쌍 하나만 들어간다. 한 번에 같은 쌍을 둘 줘도 하나다.
        assertThat(added).isEqualTo(1);
        assertThat(suggestions.list("rs-again", null)).hasSize(3);
        assertThat(suggestions.knownPairs("rs-again", "함께한다")).containsExactlyInAnyOrder(new RelationSuggester.Pair("s-1", "t-1"),
                new RelationSuggester.Pair("s-1", "t-2"), new RelationSuggester.Pair("s-1", "t-3"));
        // 다른 관계 유형의 같은 쌍은 다른 제안이다.
        assertThat(suggestions.add("rs-again", "맡긴다", AS_OF, List.of(pair("s-1", "t-1")), "m", "asker", AT)).isEqualTo(1);
        assertThat(suggestions.knownPairs("rs-again", "맡긴다")).containsExactly(new RelationSuggester.Pair("s-1", "t-1"));
    }

    @Test
    void 확인과_물리침은_누가_언제_했는지와_함께_남고_상태로_거른다() {
        suggestions.add("rs-decide", "함께한다", AS_OF, List.of(pair("s-1", "t-1"), pair("s-1", "t-2"), pair("s-1", "t-3")), "m", "asker", AT);
        List<RelationSuggestions.Suggestion> list = suggestions.list("rs-decide", null);

        RelationSuggestions.Suggestion confirmed = suggestions.decide(list.get(0).id(), RelationSuggestions.Status.CONFIRMED, "decider",
                AT.plusSeconds(60), null, "edition-7");
        RelationSuggestions.Suggestion rejected = suggestions.decide(list.get(1).id(), RelationSuggestions.Status.REJECTED, "other",
                AT.plusSeconds(90), "관계가 아니다", null);

        assertThat(confirmed.status()).isEqualTo(RelationSuggestions.Status.CONFIRMED);
        assertThat(confirmed.decidedBy()).isEqualTo("decider");
        assertThat(confirmed.decidedAt()).isEqualTo(AT.plusSeconds(60));
        assertThat(confirmed.editionId()).isEqualTo("edition-7");
        assertThat(rejected.status()).isEqualTo(RelationSuggestions.Status.REJECTED);
        assertThat(rejected.decisionNote()).isEqualTo("관계가 아니다");
        assertThat(rejected.editionId()).isNull();
        assertThat(suggestions.list("rs-decide", RelationSuggestions.Status.PENDING)).extracting(RelationSuggestions.Suggestion::id)
            .containsExactly(list.get(2).id());
        assertThat(suggestions.list("rs-decide", RelationSuggestions.Status.CONFIRMED)).containsExactly(confirmed);
        assertThat(suggestions.list("rs-decide", RelationSuggestions.Status.REJECTED)).containsExactly(rejected);
    }

    @Test
    void 이미_정한_제안은_다시_정하지_못하고_지금의_상태를_알린다() {
        suggestions.add("rs-twice", "함께한다", AS_OF, List.of(pair("s-1", "t-1")), "m", "asker", AT);
        long id = suggestions.list("rs-twice", null).get(0).id();
        suggestions.decide(id, RelationSuggestions.Status.REJECTED, "decider", AT.plusSeconds(60), null, null);

        RelationSuggestions.AlreadyDecidedException again = catchThrowableOfType(RelationSuggestions.AlreadyDecidedException.class,
                () -> suggestions.decide(id, RelationSuggestions.Status.CONFIRMED, "other", AT.plusSeconds(90), null, "edition-1"));

        assertThat(again.current().status()).isEqualTo(RelationSuggestions.Status.REJECTED);
        assertThat(again.current().decidedBy()).isEqualTo("decider");
        // 바뀌지 않았다.
        assertThat(suggestions.find(id).orElseThrow().editionId()).isNull();
        assertThat(catchThrowableOfType(RelationSuggestions.NotFoundException.class,
                () -> suggestions.decide(Long.MAX_VALUE, RelationSuggestions.Status.REJECTED, "decider", AT, null, null))).isNotNull();
    }

    @Test
    void 틀린_값은_받지_않는다() {
        // 빈 목록은 아무것도 넣지 않는다.
        assertThat(suggestions.add("rs-bad", "함께한다", AS_OF, List.of(), "m", "asker", AT)).isZero();
        assertThatThrownBy(() -> suggestions.add("rs-bad", "함께한다", AS_OF, List.of(pair("s-1", "t-1")), "m", " ", AT))
            .isInstanceOf(IllegalArgumentException.class);
        // 자기 자신과의 쌍, 쌍의 밖의 개체의 근거.
        assertThatThrownBy(() -> suggestions.add("rs-bad", "함께한다", AS_OF, List.of(pair("s-1", "s-1")), "m", "asker", AT))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> suggestions.add("rs-bad", "함께한다", AS_OF,
                List.of(new RelationSuggestions.New("s-1", "t-1", "x-9", "메모", "근거", new BigDecimal("0.5"))), "m", "asker", AT))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(suggestions.list("rs-bad", null)).isEmpty();

        suggestions.add("rs-bad", "함께한다", AS_OF, List.of(pair("s-1", "t-1")), "m", "asker", AT);
        long id = suggestions.list("rs-bad", null).get(0).id();
        // 확인에는 판이 있어야 하고, 물리침에는 판이 없어야 한다. 대기로 되돌리지 못한다. 사유는 1,000자까지다.
        assertThatThrownBy(() -> suggestions.decide(id, RelationSuggestions.Status.CONFIRMED, "decider", AT, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> suggestions.decide(id, RelationSuggestions.Status.REJECTED, "decider", AT, null, "edition-1"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> suggestions.decide(id, RelationSuggestions.Status.PENDING, "decider", AT, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> suggestions.decide(id, RelationSuggestions.Status.REJECTED, "decider", AT, "가".repeat(1001), null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> suggestions.decide(id, RelationSuggestions.Status.REJECTED, "", AT, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(suggestions.find(id).orElseThrow().status()).isEqualTo(RelationSuggestions.Status.PENDING);
    }

    @Test
    void 붙여_넣은_글에서_나온_제안은_근거의_개체와_속성_없이_구절만_남는다() {
        int added = suggestions.add("rs-pasted", "함께한다", AS_OF,
                List.of(new RelationSuggestions.New("s-1", "t-1", null, null, "s-1 은 t-1 과 함께 한다", new BigDecimal("0.5")), pair("s-1", "t-2")),
                "m", "asker", AT);

        List<RelationSuggestions.Suggestion> list = suggestions.list("rs-pasted", null);

        assertThat(added).isEqualTo(2);
        assertThat(list.get(0).evidenceEntityId()).isNull();
        assertThat(list.get(0).evidenceAttribute()).isNull();
        assertThat(list.get(0).evidence()).isEqualTo("s-1 은 t-1 과 함께 한다");
        assertThat(list.get(1).evidenceEntityId()).isEqualTo("s-1");
        // 근거의 개체와 속성은 둘 다 있거나 둘 다 없다.
        assertThatThrownBy(() -> suggestions.add("rs-pasted", "함께한다", AS_OF,
                List.of(new RelationSuggestions.New("s-2", "t-1", null, "메모", "근거", new BigDecimal("0.5"))), "m", "asker", AT))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> suggestions.add("rs-pasted", "함께한다", AS_OF,
                List.of(new RelationSuggestions.New("s-2", "t-1", "s-2", null, "근거", new BigDecimal("0.5"))), "m", "asker", AT))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(suggestions.list("rs-pasted", null)).hasSize(2);
        // 확인과 물리침은 같은 길이다.
        assertThat(suggestions.decide(list.get(0).id(), RelationSuggestions.Status.CONFIRMED, "decider", AT.plusSeconds(60), null, "edition-3")
            .evidenceEntityId()).isNull();
    }

    @Test
    void 거꾸로를_막는_쌍에는_물리친_제안이_들지_않는다() {
        suggestions.add("rs-open", "함께한다", AS_OF, List.of(pair("s-1", "t-1"), pair("s-1", "t-2"), pair("s-1", "t-3")), "m", "asker", AT);
        List<RelationSuggestions.Suggestion> all = suggestions.list("rs-open", null);
        suggestions.decide(all.get(0).id(), RelationSuggestions.Status.REJECTED, "decider", AT.plusSeconds(60), null, null);
        suggestions.decide(all.get(1).id(), RelationSuggestions.Status.CONFIRMED, "decider", AT.plusSeconds(60), null, "edition-1");

        // 대기인 것과 확인한 것만. 넣은 차례다.
        assertThat(suggestions.openPairs("rs-open", "함께한다")).containsExactly(new RelationSuggester.Pair("s-1", "t-2"),
                new RelationSuggester.Pair("s-1", "t-3"));
        // 이미 제안된 쌍 (다시 넣지 않는 것)에는 물리친 것도 든다.
        assertThat(suggestions.knownPairs("rs-open", "함께한다")).hasSize(3);
        assertThat(suggestions.openPairs("rs-open", "맡긴다")).isEmpty();
    }

    @Test
    void 제안을_넣은_차례대로_나눠_읽고_상태로_거른_수를_센다() {
        suggestions.add("rs-pages", "함께한다", AS_OF, List.of(pair("s-1", "t-1"), pair("s-1", "t-2"), pair("s-1", "t-3")), "m", "asker", AT);
        List<RelationSuggestions.Suggestion> all = suggestions.list("rs-pages", null);
        suggestions.decide(all.get(0).id(), RelationSuggestions.Status.REJECTED, "decider", AT.plusSeconds(60), null, null);

        assertThat(suggestions.count("rs-pages", null)).isEqualTo(3);
        assertThat(suggestions.count("rs-pages", RelationSuggestions.Status.PENDING)).isEqualTo(2);
        assertThat(suggestions.count("rs-none", null)).isZero();
        assertThat(suggestions.list("rs-pages", null, 0, 2)).extracting(RelationSuggestions.Suggestion::id)
            .containsExactly(all.get(0).id(), all.get(1).id());
        assertThat(suggestions.list("rs-pages", null, 2, 2)).extracting(RelationSuggestions.Suggestion::id).containsExactly(all.get(2).id());
        assertThat(suggestions.list("rs-pages", null, 3, 2)).isEmpty();
        assertThat(suggestions.list("rs-pages", RelationSuggestions.Status.PENDING, 1, 5)).extracting(RelationSuggestions.Suggestion::id)
            .containsExactly(all.get(2).id());
        // 두 번 읽어도 같다. 틀린 값은 받지 않는다.
        assertThat(suggestions.list("rs-pages", null, 0, 2)).isEqualTo(suggestions.list("rs-pages", null, 0, 2));
        assertThatThrownBy(() -> suggestions.list("rs-pages", null, -1, 2)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> suggestions.list("rs-pages", null, 0, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
