package com.altumlab.tabnit.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A-23 수용 기준 (core 쪽): 개체 찾기가 속성 하나와 값을 받아, 기준 날짜에 그 속성의 값이 적은 값과 같은 개체만 남긴다
 * (D2 AD-506, AD-514).
 *
 * <p>값은 전체가 같아야 한다 (일부로 찾는 것은 검색어가 한다). 영어 글자 (A ~ Z)의 대소문자만 가리지 않는다. 그 밖의
 * 글자는 적힌 그대로 견준다. 속성의 이름은 글자 그대로 같아야 한다. 유형 거르기, 검색어와 함께 쓸 수 있고 순서와 나눠
 * 주기는 그대로다.
 *
 * <p>모든 이름과 값은 지어낸 것이다. 시험마다 다른 Pack 식별자를 써서 서로 섞이지 않게 한다.
 */
class EntitySearchAttributeFilterTest {

    private static final Instant RECORDED_AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final Provenance SRC_1 = new Provenance("src", 1);

    private static final List<String> ALL_TYPES = List.of();

    private static final LocalDate DAY = LocalDate.parse("2026-06-01");

    private final RelationStore relations = new RelationStore(CoreTestDatabase.dataSource());

    private final AttributeValueStore values = new AttributeValueStore(CoreTestDatabase.dataSource());

    private final EntitySearchQuery query = new EntitySearchQuery(CoreTestDatabase.dataSource());

    @Test
    void 그_속성의_값_전체가_같은_개체만_남긴다_일부만_같거나_다른_속성의_값이면_아니다() {
        EntityRef exact = entity("af-exact", "T", "a");
        EntityRef longer = entity("af-exact", "T", "b");
        EntityRef other = entity("af-exact", "T", "c");
        EntityRef none = entity("af-exact", "T", "d");
        value(exact, "grade", "높음", "2026-01-01", null);
        value(longer, "grade", "아주 높음", "2026-01-01", null);
        // 다른 속성에 같은 값이 있다.
        value(other, "note", "높음", "2026-01-01", null);
        value(other, "grade", "낮음", "2026-01-01", null);

        EntityPage found = query.search("af-exact", "", ALL_TYPES, new AttributeMatch("grade", "높음"), DAY, 0, 50);

        assertThat(found.entities()).containsExactly(exact);
        assertThat(found.total()).isEqualTo(1);
        // 거르지 않으면 넷 모두다 (값이 없는 개체도).
        assertThat(query.search("af-exact", "", ALL_TYPES, null, DAY, 0, 50).entities()).containsExactly(exact, longer, other, none);
        // 두 번 물어도 같다.
        assertThat(query.search("af-exact", "", ALL_TYPES, new AttributeMatch("grade", "높음"), DAY, 0, 50)).isEqualTo(found);
    }

    @Test
    void 영어_대소문자만_가리지_않는다_속성의_이름은_글자_그대로다() {
        EntityRef upper = entity("af-case", "T", "a");
        EntityRef lower = entity("af-case", "T", "b");
        EntityRef accent = entity("af-case", "T", "c");
        value(upper, "status", "ACTIVE", "2026-01-01", null);
        value(lower, "status", "active", "2026-01-01", null);
        // 영어 글자가 아닌 닮은 글자는 바꿔 견주지 않는다.
        value(accent, "status", "àctive", "2026-01-01", null);

        assertThat(query.search("af-case", "", ALL_TYPES, new AttributeMatch("status", "Active"), DAY, 0, 50).entities())
            .containsExactly(upper, lower);
        assertThat(query.search("af-case", "", ALL_TYPES, new AttributeMatch("status", "ÀCTIVE"), DAY, 0, 50).entities()).isEmpty();
        // 속성의 이름은 대소문자까지 같아야 한다.
        assertThat(query.search("af-case", "", ALL_TYPES, new AttributeMatch("Status", "active"), DAY, 0, 50).entities()).isEmpty();
    }

    @Test
    void 기준_날짜에_유효한_값으로_견준다_시작일은_포함_종료일은_제외다() {
        EntityRef a = entity("af-asof", "T", "a");
        value(a, "grade", "낮음", "2026-01-01", "2026-03-01");
        value(a, "grade", "높음", "2026-03-01", "2026-05-01");

        assertThat(keys("af-asof", "grade", "높음", "2026-02-28")).isEmpty();
        assertThat(keys("af-asof", "grade", "높음", "2026-03-01")).containsExactly("a");
        assertThat(keys("af-asof", "grade", "높음", "2026-04-30")).containsExactly("a");
        assertThat(keys("af-asof", "grade", "높음", "2026-05-01")).isEmpty();
        assertThat(keys("af-asof", "grade", "낮음", "2026-02-28")).containsExactly("a");
        assertThat(keys("af-asof", "grade", "낮음", "2026-03-01")).isEmpty();
    }

    @Test
    void 유형_거르기와_검색어와_함께_쓰면_모두에_맞는_개체만이다() {
        EntityRef a = entity("af-with", "Kind1", "alpha");
        EntityRef b = entity("af-with", "Kind1", "beta");
        EntityRef c = entity("af-with", "Kind2", "alpha2");
        for (EntityRef entity : List.of(a, b, c)) {
            value(entity, "grade", "높음", "2026-01-01", null);
        }
        AttributeMatch high = new AttributeMatch("grade", "높음");

        assertThat(query.search("af-with", "", ALL_TYPES, high, DAY, 0, 50).entities()).containsExactly(a, b, c);
        assertThat(query.search("af-with", "", List.of("Kind1"), high, DAY, 0, 50).entities()).containsExactly(a, b);
        assertThat(query.search("af-with", "alpha", ALL_TYPES, high, DAY, 0, 50).entities()).containsExactly(a, c);
        assertThat(query.search("af-with", "alpha", List.of("Kind1"), high, DAY, 0, 50).entities()).containsExactly(a);
    }

    @Test
    void 다른_Pack_의_값으로는_찾지_않고_없는_속성이면_빈_목록이다() {
        EntityRef mine = entity("af-pack-one", "T", "a");
        EntityRef theirs = entity("af-pack-two", "T", "a");
        value(theirs, "grade", "높음", "2026-01-01", null);
        value(mine, "grade", "낮음", "2026-01-01", null);

        assertThat(query.search("af-pack-one", "", ALL_TYPES, new AttributeMatch("grade", "높음"), DAY, 0, 50).entities()).isEmpty();
        // 이 모듈은 Pack 의 정의를 모른다: 없는 속성은 맞는 것이 없을 뿐이다.
        EntityPage unknown = query.search("af-pack-one", "", ALL_TYPES, new AttributeMatch("없는-속성", "낮음"), DAY, 0, 50);
        assertThat(unknown.entities()).isEmpty();
        assertThat(unknown.total()).isZero();
    }

    @Test
    void 나눠_받으면_전체_수가_같고_이으면_한_번에_받은_것과_순서까지_같다() {
        for (int i = 0; i < 7; i++) {
            EntityRef entity = entity("af-page", "T", "k" + i);
            value(entity, "grade", i % 2 == 0 ? "높음" : "낮음", "2026-01-01", null);
        }
        AttributeMatch high = new AttributeMatch("grade", "높음");

        EntityPage all = query.search("af-page", "", ALL_TYPES, high, DAY, 0, 50);
        EntityPage first = query.search("af-page", "", ALL_TYPES, high, DAY, 0, 3);
        EntityPage second = query.search("af-page", "", ALL_TYPES, high, DAY, 3, 3);

        assertThat(all.total()).isEqualTo(4);
        assertThat(first.total()).isEqualTo(4);
        assertThat(second.total()).isEqualTo(4);
        assertThat(first.entities()).hasSize(3);
        assertThat(second.entities()).hasSize(1);
        assertThat(all.entities()).extracting(EntityRef::entityKey).containsExactly("k0", "k2", "k4", "k6");
        assertThat(first.entities()).containsExactlyElementsOf(all.entities().subList(0, 3));
        assertThat(second.entities()).containsExactlyElementsOf(all.entities().subList(3, 4));
    }

    @Test
    void 값의_특수_글자는_글자_그대로_견준다() {
        EntityRef percent = entity("af-special", "T", "a");
        EntityRef plain = entity("af-special", "T", "b");
        value(percent, "rate", "50%_x", "2026-01-01", null);
        value(plain, "rate", "50abx", "2026-01-01", null);

        assertThat(query.search("af-special", "", ALL_TYPES, new AttributeMatch("rate", "50%_x"), DAY, 0, 50).entities())
            .containsExactly(percent);
    }

    @Test
    void 앞뒤의_빈칸도_값의_글자다_다듬어_견주지_않는다() {
        EntityRef plain = entity("af-space", "T", "a");
        EntityRef padded = entity("af-space", "T", "b");
        value(plain, "grade", "높음", "2026-01-01", null);
        value(padded, "grade", " 높음 ", "2026-01-01", null);

        assertThat(query.search("af-space", "", ALL_TYPES, new AttributeMatch("grade", "높음"), DAY, 0, 50).entities())
            .containsExactly(plain);
        assertThat(query.search("af-space", "", ALL_TYPES, new AttributeMatch("grade", " 높음 "), DAY, 0, 50).entities())
            .containsExactly(padded);
    }

    @Test
    void 끝이_없는_값은_시작일부터_맞고_그_전날에는_맞지_않는다() {
        EntityRef a = entity("af-open", "T", "a");
        value(a, "grade", "높음", "2026-03-01", null);

        assertThat(keys("af-open", "grade", "높음", "2026-02-28")).isEmpty();
        assertThat(keys("af-open", "grade", "높음", "2026-03-01")).containsExactly("a");
        assertThat(keys("af-open", "grade", "높음", "9999-12-31")).containsExactly("a");
    }

    @Test
    void 개체가_많아도_나눠_받은_것을_이으면_빠짐과_겹침이_없다() {
        // 개체 600: 셋에 하나가 맞는다. 한 번에 70씩 받아 잇는다.
        java.util.List<String> expected = new java.util.ArrayList<>();
        for (int i = 0; i < 600; i++) {
            String key = String.format("k%04d", i);
            EntityRef entity = entity("af-many", "T", key);
            value(entity, "grade", i % 3 == 0 ? "높음" : "낮음", "2026-01-01", null);
            if (i % 3 == 0) {
                expected.add(key);
            }
        }
        AttributeMatch high = new AttributeMatch("grade", "높음");

        java.util.List<String> joined = new java.util.ArrayList<>();
        for (int offset = 0; offset < expected.size(); offset += 70) {
            EntityPage page = query.search("af-many", "", ALL_TYPES, high, DAY, offset, 70);
            assertThat(page.total()).isEqualTo(expected.size());
            page.entities().forEach(entity -> joined.add(entity.entityKey()));
        }

        assertThat(joined).containsExactlyElementsOf(expected);
        // 속성으로 거르지 않으면 앞과 같이 모두다.
        assertThat(query.search("af-many", "", ALL_TYPES, DAY, 0, 1).total()).isEqualTo(600);
        assertThat(query.search("af-many", "", ALL_TYPES, null, DAY, 0, 1).total()).isEqualTo(600);
    }

    @Test
    void 틀린_인자는_무엇이_틀렸는지_알리며_거부한다() {
        assertThatThrownBy(() -> new AttributeMatch("", "값")).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("속성의 이름");
        assertThatThrownBy(() -> new AttributeMatch("grade", "")).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("속성의 값");
        assertThatThrownBy(() -> new AttributeMatch(null, "값")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new AttributeMatch("grade", null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new AttributeMatch("grade", "값\u0000")).isInstanceOf(IllegalArgumentException.class);
    }

    private List<String> keys(String packId, String attribute, String value, String asOf) {
        return query.search(packId, "", ALL_TYPES, new AttributeMatch(attribute, value), LocalDate.parse(asOf), 0, 50)
            .entities().stream().map(EntityRef::entityKey).toList();
    }

    // ── 검색어로 찾지 않을 속성 (카드 B-46, D5 3절, D2 AD-577) ───────────────────

    @Test
    void 찾지_않을_속성의_값에만_맞는_개체는_빠지고_다른_속성이나_키로_맞으면_남는다() {
        String pack = "af-unsearched";
        EntityRef onlyHidden = entity(pack, "T", "a");
        EntityRef alsoOpen = entity(pack, "T", "b");
        EntityRef byKey = entity(pack, "T", "찾는말-c");
        EntityRef ended = entity(pack, "T", "d");
        value(onlyHidden, "secret", "찾는말 하나", "2026-01-01", null);
        value(alsoOpen, "secret", "찾는말 둘", "2026-01-01", null);
        value(alsoOpen, "note", "찾는말 셋", "2026-01-01", null);
        value(byKey, "secret", "찾는말 넷", "2026-01-01", null);
        // 빼지 않은 속성의 값이 기준 날짜에 끝났다 (종료일 제외): 찾아지지 않는다.
        value(ended, "note", "찾는말 다섯", "2026-01-01", DAY.toString());
        value(ended, "secret", "찾는말 여섯", "2026-01-01", null);

        // 빈 목록이면 앞의 메서드와 같다.
        EntityPage all = query.search(pack, "찾는말", ALL_TYPES, null, List.of(), DAY, 0, 50);
        assertThat(all).isEqualTo(query.search(pack, "찾는말", ALL_TYPES, null, DAY, 0, 50));
        assertThat(all.entities()).containsExactly(onlyHidden, alsoOpen, ended, byKey);

        EntityPage found = query.search(pack, "찾는말", ALL_TYPES, null, List.of("secret"), DAY, 0, 50);
        assertThat(found.entities()).containsExactly(alsoOpen, byKey);
        assertThat(found.total()).isEqualTo(2);
        // 나눠 받아도 수는 같다.
        assertThat(query.search(pack, "찾는말", ALL_TYPES, null, List.of("secret"), DAY, 1, 1).entities()).containsExactly(byKey);
        assertThat(query.search(pack, "찾는말", ALL_TYPES, null, List.of("secret"), DAY, 1, 1).total()).isEqualTo(2);
        // 겹친 이름, 차례, 없는 속성의 이름은 결과에 닿지 않는다.
        assertThat(query.search(pack, "찾는말", ALL_TYPES, null, List.of("없는-속성", "secret", "secret"), DAY, 0, 50)).isEqualTo(found);
        // 둘 다 빼면 키로 맞는 것만 남는다. 검색어가 없으면 빼는 것이 없다.
        assertThat(query.search(pack, "찾는말", ALL_TYPES, null, List.of("note", "secret"), DAY, 0, 50).entities()).containsExactly(byKey);
        assertThat(query.search(pack, "", ALL_TYPES, null, List.of("note", "secret"), DAY, 0, 50).total()).isEqualTo(4);
        // 종료일의 전날에는 끝난 값으로도 찾아진다 (경계의 다른 쪽).
        assertThat(query.search(pack, "찾는말", ALL_TYPES, null, List.of("secret"), DAY.minusDays(1), 0, 50).entities())
            .containsExactly(alsoOpen, ended, byKey);
        // 검색어, 거르기, 빼기가 함께일 때: 거르기는 뺀 속성으로도 하고, 검색어는 남은 속성으로 맞아야 한다.
        assertThat(query.search(pack, "찾는말", ALL_TYPES, new AttributeMatch("secret", "찾는말 둘"), List.of("secret"), DAY, 0, 50)
            .entities()).containsExactly(alsoOpen);
        assertThat(query.search(pack, "찾는말", ALL_TYPES, new AttributeMatch("secret", "찾는말 하나"), List.of("secret"), DAY, 0, 50)
            .entities()).isEmpty();
        // 속성으로 거르는 것에는 걸리지 않는다 (막는 일은 부르는 쪽이 한다).
        assertThat(query.search(pack, "", ALL_TYPES, new AttributeMatch("secret", "찾는말 하나"), List.of("secret"), DAY, 0, 50).entities())
            .containsExactly(onlyHidden);
        // 두 번 물어도 같다.
        assertThat(query.search(pack, "찾는말", ALL_TYPES, null, List.of("secret"), DAY, 0, 50)).isEqualTo(found);
    }

    @Test
    void 찾지_않을_속성의_목록이_없거나_이름이_비었으면_받지_않는다() {
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> query.search("af-unsearched-bad", "", ALL_TYPES, null, null, DAY, 0, 50))
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("찾지 않을 속성");
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> query.search("af-unsearched-bad", "", ALL_TYPES, null, List.of(""), DAY, 0, 50))
            .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> query.search("af-unsearched-bad", "", ALL_TYPES, null, List.of("a\u0000b"), DAY, 0, 50))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private EntityRef entity(String packId, String type, String key) {
        EntityRef entity = new EntityRef(packId, type, key);
        relations.saveEntity(entity, RECORDED_AT);
        return entity;
    }

    private void value(EntityRef entity, String attribute, String value, String from, String to) {
        values.saveAttributeValue(new NewAttributeValue(entity, attribute, value,
                new ValidityPeriod(LocalDate.parse(from), to == null ? null : LocalDate.parse(to)), SRC_1), RECORDED_AT);
    }
}
