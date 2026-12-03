package com.altumlab.tabnit.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/**
 * A-22 수용 기준 (core 쪽): 경로 찾기의 답에 같은 길이의 가장 짧은 경로가 몇 개인지가 있다 (D2 AD-507).
 *
 * <p>경로 하나는 관계의 차례다: 지나는 관계가 하나라도 다르면 다른 경로다 (두 개체 사이에 관계가 둘이면 경로도 둘).
 * 수는 언제나 정확하다: 아주 커도 줄이거나 어림하지 않는다. 기준 날짜에 유효한 관계만 센다.
 *
 * <p>모든 이름과 값은 지어낸 것이다. 시험마다 다른 Pack 식별자를 써서 서로 섞이지 않게 한다.
 */
class RelationPathCountTest {

    private static final Instant RECORDED_AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final Provenance SRC_1 = new Provenance("src", 1);

    private static final LocalDate DAY = LocalDate.parse("2026-06-01");

    private final RelationStore store = new RelationStore(CoreTestDatabase.dataSource());

    private final RelationPathQuery query = new RelationPathQuery(CoreTestDatabase.dataSource());

    @Test
    void 경로가_하나뿐이면_1_이다() {
        EntityRef a = entity("pc-one", "a");
        EntityRef b = entity("pc-one", "b");
        EntityRef c = entity("pc-one", "c");
        relation(a, b, "R", "2026-01-01", null);
        relation(b, c, "R", "2026-01-01", null);

        assertThat(query.shortestPath(a.id(), c.id(), DAY, 6, 1000).shortestPathCount()).isEqualTo(BigInteger.ONE);
    }

    @Test
    void 갈래가_둘로_갈라졌다_합쳐지면_2_이고_더_긴_길은_세지_않는다() {
        EntityRef a = entity("pc-diamond", "a");
        EntityRef b = entity("pc-diamond", "b");
        EntityRef c = entity("pc-diamond", "c");
        EntityRef d = entity("pc-diamond", "d");
        EntityRef e = entity("pc-diamond", "e");
        relation(a, b, "R", "2026-01-01", null);
        relation(a, c, "R", "2026-01-01", null);
        relation(b, d, "R", "2026-01-01", null);
        relation(c, d, "R", "2026-01-01", null);
        // 더 긴 길 (a - e - b - d 는 길이 3)과 같은 거리의 개체를 잇는 관계 (b - c)는 가장 짧은 경로가 아니다.
        relation(a, e, "R", "2026-01-01", null);
        relation(e, b, "R", "2026-01-01", null);
        relation(b, c, "R", "2026-01-01", null);

        RelationPath path = query.shortestPath(a.id(), d.id(), DAY, 6, 1000);

        assertThat(path.relations()).hasSize(2);
        assertThat(path.shortestPathCount()).isEqualTo(BigInteger.TWO);
        // 거꾸로 물어도, 두 번 물어도 같다.
        assertThat(query.shortestPath(d.id(), a.id(), DAY, 6, 1000).shortestPathCount()).isEqualTo(BigInteger.TWO);
        assertThat(query.shortestPath(a.id(), d.id(), DAY, 6, 1000)).isEqualTo(path);
    }

    @Test
    void 두_개체_사이에_관계가_둘이면_경로도_둘이다_방향이_반대여도_같다() {
        EntityRef a = entity("pc-parallel", "a");
        EntityRef b = entity("pc-parallel", "b");
        EntityRef c = entity("pc-parallel", "c");
        relation(a, b, "R1", "2026-01-01", null);
        relation(a, b, "R2", "2026-01-01", null);
        relation(b, c, "R1", "2026-01-01", null);
        relation(c, b, "R2", "2026-01-01", null);
        relation(c, b, "R3", "2026-01-01", null);

        // 첫 걸음 둘 × 둘째 걸음 셋.
        assertThat(query.shortestPath(a.id(), c.id(), DAY, 6, 1000).shortestPathCount()).isEqualTo(BigInteger.valueOf(6));
    }

    @Test
    void 기준_날짜에_유효한_관계만_센다_시작일은_포함_종료일은_제외다() {
        EntityRef a = entity("pc-asof", "a");
        EntityRef b = entity("pc-asof", "b");
        relation(a, b, "R1", "2026-01-01", null);
        relation(a, b, "R2", "2026-03-01", "2026-05-01");

        assertThat(count(a, b, "2026-02-28")).isEqualTo(BigInteger.ONE);
        assertThat(count(a, b, "2026-03-01")).isEqualTo(BigInteger.TWO);
        assertThat(count(a, b, "2026-04-30")).isEqualTo(BigInteger.TWO);
        assertThat(count(a, b, "2026-05-01")).isEqualTo(BigInteger.ONE);
    }

    @Test
    void 두_개체가_같으면_길이_0_의_경로_하나다() {
        EntityRef a = entity("pc-same", "a");

        RelationPath path = query.shortestPath(a.id(), a.id(), DAY, 6, 1000);

        assertThat(path.found()).isTrue();
        assertThat(path.shortestPathCount()).isEqualTo(BigInteger.ONE);
    }

    @Test
    void 찾지_못하면_0_이다_없을_때도_한도에서_멈췄을_때도() {
        EntityRef a = entity("pc-none", "a");
        EntityRef b = entity("pc-none", "b");
        EntityRef c = entity("pc-none", "c");
        EntityRef far = entity("pc-none", "far");
        relation(a, b, "R", "2026-01-01", null);
        relation(b, far, "R", "2026-01-01", null);

        RelationPath none = query.shortestPath(a.id(), c.id(), DAY, 6, 1000);
        assertThat(none.found()).isFalse();
        assertThat(none.limitReached()).isFalse();
        assertThat(none.shortestPathCount()).isEqualTo(BigInteger.ZERO);

        // 최대 길이 1 에서는 far 에 닿지 못한다: 한도에서 멈췄고 센 것이 없다.
        RelationPath limited = query.shortestPath(a.id(), far.id(), DAY, 1, 1000);
        assertThat(limited.found()).isFalse();
        assertThat(limited.limitReached()).isTrue();
        assertThat(limited.shortestPathCount()).isEqualTo(BigInteger.ZERO);
    }

    @Test
    void 한도에서_멈추면_일부만_센_수를_주지_않고_한도를_넘은_단계에서_찾았으면_그_수는_정확하다() {
        EntityRef a = entity("pc-limit", "a");
        EntityRef z = entity("pc-limit", "z");
        // a 의 이웃 다섯이 모두 z 에 닿는다.
        for (int i = 0; i < 5; i++) {
            EntityRef mid = entity("pc-limit", "m" + i);
            relation(a, mid, "R", "2026-01-01", null);
            relation(mid, z, "R", "2026-01-01", null);
        }

        RelationPath wide = query.shortestPath(a.id(), z.id(), DAY, 6, 1000);
        assertThat(wide.shortestPathCount()).isEqualTo(BigInteger.valueOf(5));

        // 훑는 개체의 한도 3: 첫 단계에서 이웃 다섯을 찾아 한도를 넘고 거기서 멈춘다. z 까지 가지 못했으므로 찾지
        // 못했고 센 것이 없다. 일부만 센 수를 주지 않는다.
        RelationPath tight = query.shortestPath(a.id(), z.id(), DAY, 6, 3);
        assertThat(tight.found()).isFalse();
        assertThat(tight.limitReached()).isTrue();
        assertThat(tight.shortestPathCount()).isEqualTo(BigInteger.ZERO);

        // 한도 6: 둘째 단계에서 z 를 찾는다 (그 단계에서 훑은 개체가 한도를 넘지만 찾았으면 찾은 것이다). 그 단계의
        // 관계를 모두 읽었으므로 수는 정확하다.
        RelationPath atLimit = query.shortestPath(a.id(), z.id(), DAY, 6, 6);
        assertThat(atLimit.found()).isTrue();
        assertThat(atLimit.shortestPathCount()).isEqualTo(BigInteger.valueOf(5));
    }

    @Test
    void 수가_아주_커도_정확하다() {
        // 걸음마다 관계가 둘인 사슬 70걸음: 2 의 70제곱 (64비트 정수를 넘는다).
        EntityRef previous = entity("pc-huge", "n00");
        EntityRef first = previous;
        for (int i = 1; i <= 70; i++) {
            EntityRef next = entity("pc-huge", String.format("n%02d", i));
            relation(previous, next, "R1", "2026-01-01", null);
            relation(previous, next, "R2", "2026-01-01", null);
            previous = next;
        }

        RelationPath path = query.shortestPath(first.id(), previous.id(), DAY, 100, 1000);

        assertThat(path.relations()).hasSize(70);
        assertThat(path.shortestPathCount()).isEqualTo(BigInteger.TWO.pow(70));
        assertThat(path.shortestPathCount().bitLength()).isGreaterThan(63);
    }

    @Test
    void 돌아오는_관계가_있어도_더_긴_길은_세지_않는다() {
        EntityRef a = entity("pc-loop", "a");
        EntityRef b = entity("pc-loop", "b");
        EntityRef c = entity("pc-loop", "c");
        EntityRef d = entity("pc-loop", "d");
        relation(a, b, "R", "2026-01-01", null);
        relation(b, c, "R", "2026-01-01", null);
        // b - c - d - b 로 도는 고리. (자기 자신을 가리키는 관계는 저장소가 받지 않는다: 그런 자료는 없다.)
        relation(c, d, "R", "2026-01-01", null);
        relation(d, b, "BACK", "2026-01-01", null);

        // a - b - c 하나뿐이다. d 를 거쳐 돌아오는 길 (a - b - d - c)은 더 길다.
        RelationPath path = query.shortestPath(a.id(), c.id(), DAY, 6, 1000);
        assertThat(path.relations()).hasSize(2);
        assertThat(path.shortestPathCount()).isEqualTo(BigInteger.ONE);
        // a 에서 d: a - b - d 하나 (길이 2). a - b - c - d 는 길이 3 이라 세지 않는다.
        assertThat(query.shortestPath(a.id(), d.id(), DAY, 6, 1000).shortestPathCount()).isEqualTo(BigInteger.ONE);
    }

    @Test
    void 다른_Pack_의_두_개체는_0_이고_한도에서_멈춘_것이_아니다() {
        EntityRef a = entity("pc-pack-one", "a");
        EntityRef b = entity("pc-pack-one", "b");
        EntityRef other = entity("pc-pack-two", "a");
        relation(a, b, "R", "2026-01-01", null);

        RelationPath path = query.shortestPath(a.id(), other.id(), DAY, 6, 1000);

        assertThat(path.found()).isFalse();
        assertThat(path.limitReached()).isFalse();
        assertThat(path.shortestPathCount()).isEqualTo(BigInteger.ZERO);
    }

    @Test
    void 최대_길이의_마지막_단계에서_찾아도_수가_정확하고_막다른_갈래는_세지_않는다() {
        EntityRef a = entity("pc-last", "a");
        EntityRef z = entity("pc-last", "z");
        for (int i = 0; i < 5; i++) {
            EntityRef mid = entity("pc-last", "m" + i);
            relation(a, mid, "R", "2026-01-01", null);
            relation(mid, z, "R", "2026-01-01", null);
            // 가운데 개체마다 도착 개체로 가지 않는 막다른 이웃이 하나씩 있다 (도착 개체와 같은 단계다).
            relation(mid, entity("pc-last", "dead" + i), "R", "2026-01-01", null);
        }
        // a 의 이웃 가운데 도착 개체에 닿지 않는 것도 하나 있다.
        relation(a, entity("pc-last", "side"), "R", "2026-01-01", null);

        // 최대 길이 2: 마지막 단계에서 찾는다.
        RelationPath path = query.shortestPath(a.id(), z.id(), DAY, 2, 1000);

        assertThat(path.found()).isTrue();
        assertThat(path.shortestPathCount()).isEqualTo(BigInteger.valueOf(5));
    }

    @Test
    void 세모로_이어진_세_개체는_서로_바로_잇는_경로_하나씩이다() {
        EntityRef a = entity("pc-triangle", "a");
        EntityRef b = entity("pc-triangle", "b");
        EntityRef c = entity("pc-triangle", "c");
        relation(a, b, "R", "2026-01-01", null);
        relation(b, c, "R", "2026-01-01", null);
        relation(c, a, "R", "2026-01-01", null);

        assertThat(query.shortestPath(a.id(), b.id(), DAY, 6, 1000).shortestPathCount()).isEqualTo(BigInteger.ONE);
        assertThat(query.shortestPath(a.id(), c.id(), DAY, 6, 1000).shortestPathCount()).isEqualTo(BigInteger.ONE);
        assertThat(query.shortestPath(b.id(), c.id(), DAY, 6, 1000).shortestPathCount()).isEqualTo(BigInteger.ONE);
    }

    @Test
    void 출처만_다른_같은_관계도_저장된_것마다_하나로_센다() {
        // 입력 자료 둘이 같은 (출발, 도착, 유형)을 각각 적었다: 저장된 관계가 둘이고 경로도 둘이다 (D2 AD-512).
        EntityRef a = entity("pc-sources", "a");
        EntityRef b = entity("pc-sources", "b");
        store.saveRelation(new NewRelation(a, b, "R", new ValidityPeriod(LocalDate.parse("2026-01-01"), null),
                new Provenance("first", 1)), RECORDED_AT);
        store.saveRelation(new NewRelation(a, b, "R", new ValidityPeriod(LocalDate.parse("2026-01-01"), null),
                new Provenance("second", 1)), RECORDED_AT);

        assertThat(query.shortestPath(a.id(), b.id(), DAY, 6, 1000).shortestPathCount()).isEqualTo(BigInteger.TWO);
    }

    @Test
    void 길을_하나하나_늘어놓아_센_수와_같다() {
        // 작은 그물: 개체 여섯, 관계 열. 가장 짧은 길을 모두 늘어놓아 세는 무식한 셈과 견준다 (엔진의 셈법과 다르다).
        String pack = "pc-brute";
        String[] keys = { "a", "b", "c", "d", "e", "f" };
        EntityRef[] nodes = new EntityRef[keys.length];
        for (int i = 0; i < keys.length; i++) {
            nodes[i] = entity(pack, keys[i]);
        }
        int[][] edges = { { 0, 1 }, { 0, 2 }, { 1, 3 }, { 2, 3 }, { 1, 2 }, { 3, 4 }, { 3, 4 }, { 4, 5 }, { 2, 5 }, { 0, 3 } };
        for (int i = 0; i < edges.length; i++) {
            relation(nodes[edges[i][0]], nodes[edges[i][1]], "R" + i, "2026-01-01", null);
        }
        for (int from = 0; from < keys.length; from++) {
            for (int to = 0; to < keys.length; to++) {
                if (from == to) {
                    continue;
                }
                RelationPath path = query.shortestPath(nodes[from].id(), nodes[to].id(), DAY, 6, 1000);
                assertThat(path.found()).isTrue();
                long listed = walks(edges, from, to, path.relations().size(), new boolean[edges.length]);
                assertThat(path.shortestPathCount()).as(keys[from] + " → " + keys[to]).isEqualTo(BigInteger.valueOf(listed));
                // 더 짧은 길은 없다.
                for (int shorter = 1; shorter < path.relations().size(); shorter++) {
                    assertThat(walks(edges, from, to, shorter, new boolean[edges.length])).isZero();
                }
            }
        }
    }

    /** from 에서 to 까지 꼭 length 걸음으로, 같은 관계를 두 번 쓰지 않고 가는 길을 모두 늘어놓아 센다. */
    private static long walks(int[][] edges, int from, int to, int length, boolean[] used) {
        if (length == 0) {
            return from == to ? 1 : 0;
        }
        long found = 0;
        for (int i = 0; i < edges.length; i++) {
            if (used[i] || (edges[i][0] != from && edges[i][1] != from)) {
                continue;
            }
            used[i] = true;
            found += walks(edges, edges[i][0] == from ? edges[i][1] : edges[i][0], to, length - 1, used);
            used[i] = false;
        }
        return found;
    }

    @Test
    void 경로의_수는_찾았으면_1_이상이고_찾지_못했으면_0_이어야_한다() {
        java.util.List<Relation> none = java.util.List.of();
        java.util.List<String> noIds = java.util.List.of();
        assertThatThrownBy(() -> new RelationPath(true, false, none, java.util.List.of("x"), BigInteger.ZERO))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("가장 짧은 경로의 수");
        assertThatThrownBy(() -> new RelationPath(false, false, none, noIds, BigInteger.ONE))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RelationPath(false, false, none, noIds, BigInteger.valueOf(-1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RelationPath(false, false, none, noIds, null)).isInstanceOf(NullPointerException.class);
    }

    private BigInteger count(EntityRef from, EntityRef to, String asOf) {
        return query.shortestPath(from.id(), to.id(), LocalDate.parse(asOf), 6, 1000).shortestPathCount();
    }

    private EntityRef entity(String pack, String key) {
        EntityRef ref = new EntityRef(pack, "T", key);
        store.saveEntity(ref, RECORDED_AT);
        return ref;
    }

    private String relation(EntityRef source, EntityRef target, String type, String from, String to) {
        return store.saveRelation(new NewRelation(source, target, type,
                new ValidityPeriod(LocalDate.parse(from), to == null ? null : LocalDate.parse(to)), SRC_1), RECORDED_AT);
    }
}
