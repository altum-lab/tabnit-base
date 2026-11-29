package com.altumlab.tabnit.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.altumlab.tabnit.core.AttributeValueStore;
import com.altumlab.tabnit.core.EntityRef;
import com.altumlab.tabnit.core.ImpactDirection;
import com.altumlab.tabnit.core.ImpactQuery;
import com.altumlab.tabnit.core.ImpactRequest;
import com.altumlab.tabnit.core.ImpactScope;
import com.altumlab.tabnit.core.NewAttributeValue;
import com.altumlab.tabnit.core.NewRelation;
import com.altumlab.tabnit.core.Provenance;
import com.altumlab.tabnit.core.RelationStore;
import com.altumlab.tabnit.core.ValidityPeriod;
import com.altumlab.tabnit.pack.AssignmentDefinition;
import com.altumlab.tabnit.pack.AttributeDefinition;
import com.altumlab.tabnit.pack.EntityTypeDefinition;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackImpactDirection;
import com.altumlab.tabnit.pack.RelationTypeDefinition;
import com.altumlab.tabnit.pack.RuleChangeKind;
import com.altumlab.tabnit.pack.RuleDefinition;
import com.altumlab.tabnit.pack.RuleSubject;
import com.altumlab.tabnit.pack.ValueFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * B-25 수용 기준: 조치가 만들어질 때 Pack 이 정한 표로 담당자가 정해진다. 맞는 것이 없으면 미배정이다. 같은 입력에
 * 같은 담당자다 (D8 5절, D2 AD-450).
 *
 * <p>어느 Pack 과도 무관한 일반 시험이다. 유형, 속성, 역할, 아이디는 모두 지어낸 것이다.
 */
class ActionAssigneeTest {

    private static final Instant AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final Instant NOW = Instant.parse("2026-06-02T03:04:05.123456Z");

    private static final LocalDate START = LocalDate.parse("2026-01-01");

    /** 판의 적용일. */
    private static final LocalDate D = LocalDate.parse("2026-06-01");

    private static final Provenance SOURCE = new Provenance("src", 1);

    private static final BasisEdition EDITION = new BasisEdition("src", 2);

    private static final RuleSubject IMPACT = RuleSubject.IMPACT_TARGET;

    private static final RuleSubject CHANGE = RuleSubject.CHANGE_TARGET;

    private static final List<RuleChangeKind> ALL = List.of(RuleChangeKind.values());

    /** 역할 "점검": 구역 값 둘과 그 밖. 역할 "검토": 그 밖만. 역할 "기록": 값 하나뿐이고 그 밖이 없다. */
    private static final List<AssignmentDefinition> TABLE = List.of(new AssignmentDefinition("검토", null, "user-review"),
            new AssignmentDefinition("기록", "7", "user-seven"), new AssignmentDefinition("점검", null, "user-rest"),
            new AssignmentDefinition("점검", "가 구역", "user-ga"), new AssignmentDefinition("점검", "나 구역", "user-na"));

    private final RelationStore relations = new RelationStore(RulesTestDatabase.dataSource());

    private final AttributeValueStore values = new AttributeValueStore(RulesTestDatabase.dataSource());

    private final ImpactQuery impact = new ImpactQuery(RulesTestDatabase.dataSource());

    private final ActionGenerator generator = new ActionGenerator(RulesTestDatabase.dataSource());

    private final ActionRecords records = new ActionRecords(RulesTestDatabase.dataSource());

    // ── 수용 기준 ────────────────────────────────────────────────

    @Test
    void 역할과_대상의_속성_값으로_담당자가_정해지고_맞는_줄이_없으면_그_밖의_줄이고_그것도_없으면_미배정이다() {
        String p = "as-table";
        EntityRef base = entity(p, "Base", "B-1");
        EntityRef ga = target(p, base, "O-1", "가 구역");
        EntityRef na = target(p, base, "O-2", "나 구역");
        EntityRef da = target(p, base, "O-3", "다 구역");
        // 값이 없는 대상.
        EntityRef none = entity(p, "Other", "O-4");
        link(base, none);
        PackDefinition pack = pack(p, TABLE, rule("0001", IMPACT, "Other", "점검", "zone"));

        ActionGeneration generation = generator.generate(pack, change(p + "-ev", base), EDITION, scope(base), 3, NOW);

        assertThat(generation.failures()).isEmpty();
        assertThat(generation.actions()).extracting(Action::targetEntityId, Action::assignee)
            .containsExactlyInAnyOrder(tuple(ga.id(), "user-ga"), tuple(na.id(), "user-na"),
                    // 표에 없는 값과, 값이 없는 대상은 그 역할의 그 밖의 줄이다.
                    tuple(da.id(), "user-rest"), tuple(none.id(), "user-rest"));
        // 저장된 것이 같다.
        assertThat(records.actions(p + "-ev")).extracting(Action::targetEntityId, Action::assignee)
            .containsExactlyInAnyOrder(tuple(ga.id(), "user-ga"), tuple(na.id(), "user-na"), tuple(da.id(), "user-rest"),
                    tuple(none.id(), "user-rest"));
        assertThat(records.find(generation.actions().get(0).id()).orElseThrow().assignee())
            .isEqualTo(generation.actions().get(0).assignee());
    }

    @Test
    void 역할을_적지_않은_규칙과_표에_없는_역할과_그_밖이_없는_역할은_미배정이다() {
        String p = "as-none";
        EntityRef base = entity(p, "Base", "B-1");
        EntityRef seven = entity(p, "Other", "O-1");
        link(base, seven);
        value(seven, "count", "7");
        EntityRef eight = entity(p, "Other", "O-2");
        link(base, eight);
        value(eight, "count", "8");
        PackDefinition pack = pack(p, TABLE,
                // 역할이 없다.
                rule("0001", IMPACT, "Other", null, null),
                // 표에 없는 역할.
                rule("0002", IMPACT, "Other", "없는 역할", null),
                // 범위 속성을 적지 않은 규칙은 그 밖의 줄만 쓴다.
                rule("0003", IMPACT, "Other", "검토", null),
                // 값이 맞으면 그 줄, 아니면 그 밖이 없어 미배정. 정수 속성의 값도 저장된 글자 그대로 견준다.
                rule("0004", IMPACT, "Other", "기록", "count"),
                // 변동 대상에 거는 규칙도 그 대상에서 읽는다.
                rule("0005", CHANGE, "Base", "점검", "site"));
        value(base, "site", "나 구역");

        List<Action> actions = generator.generate(pack, change(p + "-ev", base), EDITION, scope(base), 3, NOW).actions();

        assertThat(actions).extracting(Action::ruleNo, Action::targetEntityId, Action::assignee)
            .containsExactlyInAnyOrder(tuple("0001", seven.id(), null), tuple("0001", eight.id(), null),
                    tuple("0002", seven.id(), null), tuple("0002", eight.id(), null),
                    tuple("0003", seven.id(), "user-review"), tuple("0003", eight.id(), "user-review"),
                    tuple("0004", seven.id(), "user-seven"), tuple("0004", eight.id(), null),
                    tuple("0005", base.id(), "user-na"));
    }

    @Test
    void 속성_값은_판의_적용일의_것이고_같은_입력에_같은_담당자이며_돌려_본_것과_저장한_것이_같다() {
        String p = "as-asof";
        EntityRef base = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Other", "O-1");
        link(base, other);
        // 적용일 전에는 가 구역, 적용일부터 나 구역.
        value(other, "zone", "가 구역", START, D);
        value(other, "zone", "나 구역", D, null);
        PackDefinition pack = pack(p, TABLE, rule("0001", IMPACT, "Other", "점검", "zone"));

        // 저장하지 않고 돌려 본다. 두 번 돌려도 같다.
        ActionSimulation first = generator.simulate(pack, change(p + "-ev", base), EDITION, scope(base), 3, NOW, false);
        ActionSimulation second = generator.simulate(pack, change(p + "-ev", base), EDITION, scope(base), 3, NOW, false);
        assertThat(first.actions()).extracting(Action::assignee).containsExactly("user-na");
        assertThat(second).isEqualTo(first);

        List<Action> stored = generator.generate(pack, change(p + "-ev", base), EDITION, scope(base), 3, NOW).actions();
        assertThat(stored).isEqualTo(first.actions());
    }

    @Test
    void 적용일에_값이_없으면_전날의_값으로_고르고_표의_줄의_차례에_결과가_달리지_않는다() {
        String p = "as-before";
        EntityRef base = entity(p, "Base", "B-1");
        // 값이 적용일에 끝났다 (종료일은 제외다): 적용일에는 값이 없고 전날에는 있다. 조건이 보는 값과 같은 날의 값이다.
        EntityRef ended = entity(p, "Other", "O-1");
        link(base, ended);
        value(ended, "zone", "가 구역", START, D);
        // 전날에 끝난 값: 적용일에도 전날에도 없다.
        EntityRef gone = entity(p, "Other", "O-2");
        link(base, gone);
        value(gone, "zone", "가 구역", START, D.minusDays(1));
        List<AssignmentDefinition> reversed = new ArrayList<>(TABLE);
        java.util.Collections.reverse(reversed);

        for (List<AssignmentDefinition> table : List.of(TABLE, reversed)) {
            ActionSimulation run = generator.simulate(pack(p, table, rule("0001", IMPACT, "Other", "점검", "zone")),
                    change(p + "-ev", base), EDITION, scope(base), 3, NOW, false);
            assertThat(run.actions()).extracting(Action::targetEntityId, Action::assignee)
                .containsExactlyInAnyOrder(tuple(ended.id(), "user-ga"), tuple(gone.id(), "user-rest"));
        }
    }

    @Test
    void 표를_고친_Pack_으로_같은_변동을_다시_돌려도_이미_있는_조치의_담당자는_그대로다() {
        String p = "as-keep";
        EntityRef base = entity(p, "Base", "B-1");
        EntityRef other = target(p, base, "O-1", "가 구역");
        PackDefinition pack = pack(p, TABLE, rule("0001", IMPACT, "Other", "점검", "zone"));
        generator.generate(pack, change(p + "-ev", base), EDITION, scope(base), 3, NOW);

        List<AssignmentDefinition> changed = List.of(new AssignmentDefinition("점검", "가 구역", "user-new"));
        List<Action> again = generator.generate(pack(p, changed, rule("0001", IMPACT, "Other", "점검", "zone")),
                change(p + "-ev", base), EDITION, scope(base), 3, NOW.plusSeconds(60)).actions();

        // 담당자는 만들 때 정해진다. 그 뒤에는 사람이 손으로만 바꾼다 (D2 AD-450).
        assertThat(again).extracting(Action::targetEntityId, Action::assignee).containsExactly(tuple(other.id(), "user-ga"));
        // 새 표는 그 뒤에 만들어지는 조치에 쓰인다.
        List<Action> next = generator.generate(pack(p, changed, rule("0001", IMPACT, "Other", "점검", "zone")),
                change(p + "-ev2", base), EDITION, scope(base), 3, NOW.plusSeconds(60)).actions();
        assertThat(next).extracting(Action::assignee).containsExactly("user-new");
    }

    // ── 담당자로 거르는 목록 ──────────────────────────────────────────

    @Test
    void 담당자로_거르고_미배정만_거르며_나눠_받은_수와_한_번에_받은_수가_같다() {
        String p = "as-filter";
        EntityRef base = entity(p, "Base", "B-1");
        target(p, base, "O-1", "가 구역");
        target(p, base, "O-2", "가 구역");
        target(p, base, "O-3", "나 구역");
        PackDefinition pack = pack(p, TABLE, rule("0001", IMPACT, "Other", "점검", "zone"), rule("0002", IMPACT, "Other", null, null));
        generator.generate(pack, change(p + "-ev", base), EDITION, scope(base), 3, NOW);

        assertThat(records.packActions(p, null, null, ActionAssigneeFilter.ANY)).hasSize(6);
        assertThat(records.packActions(p, null, null, ActionAssigneeFilter.of("user-ga"))).hasSize(2)
            .allSatisfy(action -> assertThat(action.assignee()).isEqualTo("user-ga"));
        assertThat(records.packActions(p, null, null, ActionAssigneeFilter.UNASSIGNED)).hasSize(3)
            .allSatisfy(action -> assertThat(action.assignee()).isNull());
        // 아이디는 글자 그대로 견준다. 아무에게도 없는 아이디면 비어 있다.
        assertThat(records.packActions(p, null, null, ActionAssigneeFilter.of("USER-GA"))).isEmpty();
        // 상태와 함께 걸린다.
        assertThat(records.packActions(p, ActionStatus.CONFIRMED, null, ActionAssigneeFilter.of("user-ga"))).isEmpty();

        ActionPage page = records.packActions(p, null, null, ActionAssigneeFilter.of("user-ga"), 0, 1);
        assertThat(page.total()).isEqualTo(2);
        assertThat(page.actions()).hasSize(1);
        assertThat(records.packActions(p, null, null, ActionAssigneeFilter.UNASSIGNED, 1, 10).actions()).hasSize(2);
        // 거르지 않는 옛 길은 그대로다.
        assertThat(records.packActions(p, null, null)).hasSize(6);
    }

    // ── B-26 수용 기준: 손으로 바꾸면 자동 배정의 이력이 남는다 (D2 AD-451) ────────────────

    private static final Instant WHEN = Instant.parse("2026-06-03T09:10:11.123456Z");

    private final ActionAssignments assignments = new ActionAssignments(RulesTestDatabase.dataSource());

    private final ActionDecisions decisions = new ActionDecisions(RulesTestDatabase.dataSource());

    /** 표로 배정된 조치 하나(user-ga)와 미배정인 조치 하나를 만든다. */
    private List<Action> assignedAndUnassigned(String p) {
        EntityRef base = entity(p, "Base", "B-1");
        target(p, base, "O-1", "가 구역");
        PackDefinition pack = pack(p, TABLE, rule("0001", IMPACT, "Other", "점검", "zone"), rule("0002", IMPACT, "Other", null, null));
        List<Action> actions = generator.generate(pack, change(p + "-ev", base), EDITION, scope(base), 3, NOW).actions();
        assertThat(actions).extracting(Action::assignee).containsExactly("user-ga", null);
        return actions;
    }

    @Test
    void 자동_배정이_이력의_첫_줄로_남고_손으로_바꾸면_누가_언제_누구에서_누구로_왜_바꿨는지_남는다() {
        List<Action> made = assignedAndUnassigned("rs-history");
        String assigned = made.get(0).id();
        String unassigned = made.get(1).id();

        // 만들 때의 배정이 첫 줄이다. 누가는 없다 (표가 정했다). 미배정으로 만들어진 조치에는 줄이 없다.
        assertThat(records.assignments(assigned)).containsExactly(
                new ActionAssignment(1, null, "user-ga", ActionAssignment.Kind.AUTO, null, NOW.truncatedTo(java.time.temporal.ChronoUnit.MICROS), null));
        assertThat(records.assignments(unassigned)).isEmpty();
        assertThat(records.detail(assigned).orElseThrow().assignments()).hasSize(1);

        ActionWithHistory changed = assignments.reassign(assigned, 1, "user-na", "officer-1", "휴가라 넘긴다", WHEN);

        assertThat(changed.action().assignee()).isEqualTo("user-na");
        assertThat(changed.assignments()).containsExactly(
                new ActionAssignment(1, null, "user-ga", ActionAssignment.Kind.AUTO, null, NOW.truncatedTo(java.time.temporal.ChronoUnit.MICROS), null),
                new ActionAssignment(2, "user-ga", "user-na", ActionAssignment.Kind.MANUAL, "officer-1", WHEN, "휴가라 넘긴다"));
        assertThat(records.find(assigned).orElseThrow().assignee()).isEqualTo("user-na");
        // 담당자를 바꾸는 것은 상태를 바꾸는 것이 아니다: 상태, 상태의 이력, 바뀐 횟수는 그대로다.
        assertThat(changed.action().status()).isEqualTo(ActionStatus.PENDING);
        assertThat(changed.action().revision()).isZero();
        assertThat(changed.history()).isEmpty();
        // 그 밖의 것은 바뀌지 않는다.
        assertThat(changed.action()).usingRecursiveComparison().ignoringFields("assignee", "assignmentRevision")
            .isEqualTo(made.get(0));
        // 배정이 바뀐 횟수: 표가 정한 것이 1, 손으로 바꿔 2. 미배정으로 만들어진 조치는 0 이다.
        assertThat(made.get(0).assignmentRevision()).isEqualTo(1);
        assertThat(changed.action().assignmentRevision()).isEqualTo(2);
        assertThat(made.get(1).assignmentRevision()).isZero();

        // 미배정인 조치를 누군가에게 맡긴다: 본 담당자는 없음(null)이다.
        ActionWithHistory given = assignments.reassign(unassigned, 0, "user-review", "officer-2", "맡을 사람을 정했다", WHEN.plusSeconds(1));
        assertThat(given.action().assignee()).isEqualTo("user-review");
        assertThat(given.assignments()).containsExactly(new ActionAssignment(1, null, "user-review", ActionAssignment.Kind.MANUAL,
                "officer-2", WHEN.plusSeconds(1), "맡을 사람을 정했다"));
        // 담당자로 거르는 목록이 따라간다.
        assertThat(records.packActions("rs-history", null, null, ActionAssigneeFilter.UNASSIGNED)).isEmpty();
        assertThat(records.packActions("rs-history", null, null, ActionAssigneeFilter.of("user-na"))).hasSize(1);
    }

    @Test
    void 남이_되돌린_뒤에_늦게_다시_온_요청은_지금의_담당자가_본_담당자와_같아_보여도_거부한다() {
        String id = assignedAndUnassigned("rs-back").get(0).id();
        // 표가 user-ga 로 정했다 (1). 갑이 user-na 로 바꿨다 (2). 을이 user-ga 로 되돌렸다 (3).
        assignments.reassign(id, 1, "user-na", "officer-1", "넘긴다", WHEN);
        assignments.reassign(id, 2, "user-ga", "officer-2", "되돌린다", WHEN.plusSeconds(1));

        // 갑의 처음 요청이 늦게 다시 온다. 갑이 본 담당자(user-ga)와 지금의 담당자(user-ga)는 같지만 그 사이에 두 번
        // 바뀌었다. 을이 되돌린 것을 다시 덮지 않는다.
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> assignments.reassign(id, 1, "user-na", "officer-1", "넘긴다", WHEN.plusSeconds(2)))
            .isInstanceOf(ActionAssignmentRejectedException.class)
            .satisfies(e -> assertThat(((ActionAssignmentRejectedException) e).reason())
                .isEqualTo(ActionAssignmentRejectedException.Reason.STALE));
        assertThat(records.find(id).orElseThrow().assignee()).isEqualTo("user-ga");
        assertThat(records.assignments(id)).hasSize(3);
        // 갑이 예전에 user-na 로 바꾼 적이 있어도, 지금의 것을 보고 다른 까닭으로 보낸 것은 새 요청이다.
        assertThat(assignments.reassign(id, 3, "user-na", "officer-1", "다시 넘긴다", WHEN.plusSeconds(3)).assignments()).hasSize(4);
        // 그 뒤에 조치가 끝나도 바로 그 요청을 다시 보낸 것은 성공이다 (아무것도 바꾸지 않는다).
        decisions.reject(id, "officer-3", "할 필요가 없다", WHEN.plusSeconds(4));
        assertThat(assignments.reassign(id, 3, "user-na", "officer-1", "다시 넘긴다", WHEN.plusSeconds(5)).assignments()).hasSize(4);
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> assignments.reassign(id, -1, "user-na", "officer-1", "x", WHEN))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 본_배정이_지금의_것이_아니면_거부하고_같은_사람이_다시_보낸_것은_성공이며_같은_사람으로는_바꾸지_않는다() {
        String id = assignedAndUnassigned("rs-stale").get(0).id();
        ActionWithHistory first = assignments.reassign(id, 1, "user-na", "officer-1", "넘긴다", WHEN);

        // 다른 사람이 옛 담당자(user-ga)를 본 채 바꾸려 한다: 남이 바꾼 것을 모르고 덮지 않는다.
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> assignments.reassign(id, 1, "user-review", "officer-2", "내가 정한다", WHEN.plusSeconds(1)))
            .isInstanceOf(ActionAssignmentRejectedException.class)
            .satisfies(e -> {
                ActionAssignmentRejectedException rejected = (ActionAssignmentRejectedException) e;
                assertThat(rejected.reason()).isEqualTo(ActionAssignmentRejectedException.Reason.STALE);
                assertThat(rejected.currentAssignee()).isEqualTo("user-na");
            });
        // 바꾼 그 사람이 같은 요청을 그대로 다시 보낸 것은 성공이고 이력은 늘지 않는다 (응답을 못 받아 다시 누른 것이다).
        assertThat(assignments.reassign(id, 1, "user-na", "officer-1", "넘긴다", WHEN.plusSeconds(2))).isEqualTo(first);
        // 바꾼 사람이라도 지금의 것(2)을 보고 같은 사람으로 또 보내면 다시 보낸 것이 아니다: 바꿀 것이 없다.
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> assignments.reassign(id, 2, "user-na", "officer-1", "또", WHEN.plusSeconds(3)))
            .isInstanceOf(ActionAssignmentRejectedException.class)
            .satisfies(e -> assertThat(((ActionAssignmentRejectedException) e).reason())
                .isEqualTo(ActionAssignmentRejectedException.Reason.SAME_ASSIGNEE));
        // 지금의 담당자와 같은 사람으로는 바꿀 것이 없다.
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> assignments.reassign(id, 2, "user-na", "officer-2", "그대로", WHEN.plusSeconds(3)))
            .isInstanceOf(ActionAssignmentRejectedException.class)
            .satisfies(e -> assertThat(((ActionAssignmentRejectedException) e).reason())
                .isEqualTo(ActionAssignmentRejectedException.Reason.SAME_ASSIGNEE));
        assertThat(records.assignments(id)).hasSize(2);
        assertThat(records.find(id).orElseThrow().assignee()).isEqualTo("user-na");
    }

    @Test
    void 끝난_조치의_담당자는_바꾸지_못하고_확정이나_보류인_조치는_바꿀_수_있다() {
        String p = "rs-final";
        EntityRef base = entity(p, "Base", "B-1");
        for (int i = 1; i <= 5; i++) {
            target(p, base, "O-" + i, "가 구역");
        }
        List<Action> made = generator.generate(pack(p, TABLE, rule("0001", IMPACT, "Other", "점검", "zone")), change(p + "-ev", base),
                EDITION, scope(base), 3, NOW).actions();
        decisions.confirm(made.get(0).id(), "officer-1", null, WHEN);
        decisions.hold(made.get(1).id(), "officer-1", "미룬다", WHEN);
        decisions.confirm(made.get(2).id(), "officer-1", null, WHEN);
        decisions.complete(made.get(2).id(), "officer-1", null, WHEN.plusSeconds(1));
        decisions.reject(made.get(3).id(), "officer-1", "할 필요가 없다", WHEN);
        decisions.withdraw(made.get(4).id(), "officer-1", "잘못 들어왔다", WHEN);

        for (int i = 0; i < 2; i++) {
            ActionWithHistory before = records.detail(made.get(i).id()).orElseThrow();
            ActionWithHistory after = assignments.reassign(made.get(i).id(), 1, "user-na", "officer-2", "넘긴다", WHEN.plusSeconds(5));
            assertThat(after.action().assignee()).isEqualTo("user-na");
            // 담당자를 바꿔도 상태, 상태의 이력, 상태가 바뀐 횟수는 그대로다.
            assertThat(after.action().status()).isEqualTo(before.action().status());
            assertThat(after.action().revision()).isEqualTo(before.action().revision()).isEqualTo(1);
            assertThat(after.history()).isEqualTo(before.history()).hasSize(1);
        }
        for (int i = 2; i < 5; i++) {
            String id = made.get(i).id();
            org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> assignments.reassign(id, 1, "user-na", "officer-2", "넘긴다", WHEN.plusSeconds(5)))
                .isInstanceOf(ActionAssignmentRejectedException.class)
                .hasMessageContaining("끝난 조치")
                .satisfies(e -> assertThat(((ActionAssignmentRejectedException) e).reason())
                    .isEqualTo(ActionAssignmentRejectedException.Reason.FINISHED));
            assertThat(records.find(id).orElseThrow().assignee()).isEqualTo("user-ga");
            assertThat(records.assignments(id)).hasSize(1);
        }
    }

    @Test
    void 사유가_없거나_담당자가_틀리거나_없는_조치면_무엇이_틀렸는지_알리고_아무것도_바뀌지_않는다() {
        String id = assignedAndUnassigned("rs-input").get(0).id();
        for (String note : new String[] { null, "", "  \n" }) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> assignments.reassign(id, 1, "user-na", "officer-1", note, WHEN))
                .isInstanceOf(ActionDecisionInputException.class)
                .satisfies(e -> assertThat(((ActionDecisionInputException) e).field()).isEqualTo(ActionDecisionInputException.Field.NOTE));
        }
        for (String assignee : new String[] { "", "  ", "u".repeat(201), "a\u0000b" }) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> assignments.reassign(id, 1, assignee, "officer-1", "넘긴다", WHEN))
                .isInstanceOf(ActionDecisionInputException.class)
                .satisfies(e -> assertThat(((ActionDecisionInputException) e).field())
                    .isEqualTo(ActionDecisionInputException.Field.ASSIGNEE));
        }
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> assignments.reassign("rs-input-없는 조치", 0, "user-na", "officer-1", "넘긴다", WHEN))
            .isInstanceOf(ActionNotFoundException.class);
        assertThat(records.assignments(id)).hasSize(1);
        assertThat(records.find(id).orElseThrow().assignee()).isEqualTo("user-ga");
    }

    @Test
    void 같은_담당자를_본_두_사람이_함께_바꾸면_하나만_되고_이력은_한_줄_는다() throws Exception {
        String p = "rs-race";
        EntityRef base = entity(p, "Base", "B-1");
        for (int i = 1; i <= 15; i++) {
            target(p, base, "O-" + i, "가 구역");
        }
        List<Action> made = generator.generate(pack(p, TABLE, rule("0001", IMPACT, "Other", "점검", "zone")), change(p + "-ev", base),
                EDITION, scope(base), 3, NOW).actions();
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            for (Action action : made) {
                java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
                List<java.util.concurrent.Future<ActionWithHistory>> futures = new ArrayList<>();
                for (String to : List.of("user-na", "user-review")) {
                    futures.add(pool.submit(() -> {
                        go.await();
                        try {
                            return assignments.reassign(action.id(), 1, to, "officer-" + to, "넘긴다", WHEN);
                        }
                        catch (ActionAssignmentRejectedException e) {
                            assertThat(e.reason()).isEqualTo(ActionAssignmentRejectedException.Reason.STALE);
                            return null;
                        }
                    }));
                }
                go.countDown();
                int won = 0;
                for (java.util.concurrent.Future<ActionWithHistory> future : futures) {
                    won += future.get() == null ? 0 : 1;
                }
                assertThat(won).isEqualTo(1);
                List<ActionAssignment> history = records.assignments(action.id());
                assertThat(history).hasSize(2);
                assertThat(records.find(action.id()).orElseThrow().assignee()).isEqualTo(history.get(1).toAssignee());
            }
        }
        finally {
            pool.shutdownNow();
        }
    }

    // ── 도우미 ────────────────────────────────────────────────────

    private EntityRef target(String packId, EntityRef base, String key, String zone) {
        EntityRef other = entity(packId, "Other", key);
        link(base, other);
        value(other, "zone", zone);
        return other;
    }

    private EntityRef entity(String packId, String type, String key) {
        EntityRef entity = new EntityRef(packId, type, key);
        relations.saveEntity(entity, AT);
        return entity;
    }

    private void link(EntityRef source, EntityRef target) {
        relations.saveRelation(new NewRelation(source, target, "links", new ValidityPeriod(START, null), SOURCE), AT);
    }

    private void value(EntityRef entity, String attribute, String value) {
        value(entity, attribute, value, START, null);
    }

    private void value(EntityRef entity, String attribute, String value, LocalDate from, LocalDate to) {
        values.saveAttributeValue(new NewAttributeValue(entity, attribute, value, new ValidityPeriod(from, to), SOURCE), AT);
    }

    /** 변동 대상에서 출발한 영향 범위. 적용일 전날과 적용일로 본다 (D2 AD-100). */
    private ImpactScope scope(EntityRef... starts) {
        List<String> ids = new ArrayList<>();
        for (EntityRef start : starts) {
            ids.add(start.id());
        }
        return impact.impactScope(new ImpactRequest(ids, List.of(D.minusDays(1), D),
                Map.of("links", ImpactDirection.SOURCE_TO_TARGET), 3));
    }

    private static RuleChange change(String changeEventId, EntityRef target) {
        return new RuleChange(changeEventId, RuleChangeKind.CHANGED, target.id(), List.of(target.id()), D);
    }

    private static RuleDefinition rule(String ruleNo, RuleSubject appliesTo, String targetType, String role, String scope) {
        return new RuleDefinition(ruleNo, "규칙 " + ruleNo, 1, ALL, appliesTo, targetType, List.of(), "할 일 " + ruleNo, 7,
                List.of(), List.of(), List.of(), null, null, true, role, scope);
    }

    /** 지어낸 작은 Pack 의 정의. 유형: Base, Other. 속성: Base 의 site, Other 의 zone 과 count. */
    private static PackDefinition pack(String packId, List<AssignmentDefinition> table, RuleDefinition... rules) {
        return new PackDefinition(packId, "이름표", 3, AT,
                List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null),
                        new EntityTypeDefinition("Other", "다른 것", List.of(), null)),
                List.of(new RelationTypeDefinition("links", "잇는다", "Base", "Other", PackImpactDirection.SOURCE_TO_TARGET)),
                List.of(new AttributeDefinition("site", "자리", "Base", ValueFormat.STRING),
                        new AttributeDefinition("zone", "구역", "Other", ValueFormat.STRING),
                        new AttributeDefinition("count", "수", "Other", ValueFormat.INTEGER)),
                List.of(), List.of(), List.of(rules), "", table);
    }
}
