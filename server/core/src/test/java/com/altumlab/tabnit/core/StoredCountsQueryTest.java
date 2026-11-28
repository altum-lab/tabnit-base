package com.altumlab.tabnit.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/**
 * E-13 수용 기준의 바탕: 저장된 개체와 관계의 수, 끝이 없는 관계의 수를 센다 (D2 AD-434). 백업한 것과 복원한 것을
 * 견주는 데 쓴다.
 *
 * <p>모든 이름과 값은 지어낸 것이다. 다른 시험과 저장소를 함께 쓰므로 넣기 전과 넣은 뒤의 차이로 본다.
 */
class StoredCountsQueryTest {

    private static final Instant RECORDED_AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final Provenance SRC_1 = new Provenance("src", 1);

    private final RelationStore relations = new RelationStore(CoreTestDatabase.dataSource());

    private final StoredCountsQuery query = new StoredCountsQuery(CoreTestDatabase.dataSource());

    @Test
    void 넣은_만큼_개체와_관계의_수가_는다() {
        StoredCounts before = query.count();

        EntityRef a = entity("sc-one", "TypeA", "K-1");
        EntityRef b = entity("sc-one", "TypeB", "K-2");
        // 다른 Pack 의 것도 센다: 저장소 전체의 수다.
        EntityRef c = entity("sc-two", "TypeA", "K-1");
        EntityRef d = entity("sc-two", "TypeB", "K-2");
        relation(a, b, "uses", "2026-01-01", null);
        relation(c, d, "uses", "2026-01-01", null);

        StoredCounts after = query.count();
        assertThat(after.entities() - before.entities()).isEqualTo(4);
        assertThat(after.relations() - before.relations()).isEqualTo(2);
    }

    @Test
    void 끝난_관계와_아직_시작하지_않은_관계도_센다() {
        StoredCounts before = query.count();

        EntityRef a = entity("sc-period", "TypeA", "K-1");
        EntityRef b = entity("sc-period", "TypeB", "K-2");
        // 유효기간과 무관하게 저장된 행 전부다: 기준 날짜로 거르지 않는다.
        relation(a, b, "uses", "2020-01-01", "2020-02-01");
        relation(a, b, "uses", "2999-01-01", null);

        assertThat(query.count().relations() - before.relations()).isEqualTo(2);
    }

    @Test
    void 관계가_없는_개체만_넣으면_관계의_수는_그대로다() {
        StoredCounts before = query.count();

        entity("sc-alone", "TypeA", "가");

        StoredCounts after = query.count();
        assertThat(after.entities() - before.entities()).isEqualTo(1);
        assertThat(after.relations()).isEqualTo(before.relations());
    }

    @Test
    void 끝이_없는_관계는_없다() {
        EntityRef a = entity("sc-ends", "TypeA", "K-1");
        EntityRef b = entity("sc-ends", "TypeB", "K-2");
        relation(a, b, "uses", "2026-01-01", null);

        // 저장소가 막고 있어 생기지 않는다. 세는 질의가 있는 관계를 끝이 없다고 잘못 세지 않는지 본다.
        assertThat(query.count().danglingRelations()).isZero();
    }

    @Test
    void 두_번_세면_같다() {
        entity("sc-twice", "TypeA", "K-1");

        assertThat(query.count()).isEqualTo(query.count());
    }

    @Test
    void 수는_음수일_수_없다() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new StoredCounts(-1, 0, 0))
            .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new StoredCounts(0, 0, -1))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private EntityRef entity(String pack, String type, String key) {
        EntityRef ref = new EntityRef(pack, type, key);
        relations.saveEntity(ref, RECORDED_AT);
        return ref;
    }

    private String relation(EntityRef source, EntityRef target, String type, String from, String to) {
        ValidityPeriod period = new ValidityPeriod(LocalDate.parse(from), to == null ? null : LocalDate.parse(to));
        return relations.saveRelation(new NewRelation(source, target, type, period, SRC_1), RECORDED_AT);
    }
}
