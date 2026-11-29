package com.altumlab.tabnit.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import com.altumlab.tabnit.pack.AttributeDefinition;
import com.altumlab.tabnit.pack.EntityTypeDefinition;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackImpactDirection;
import com.altumlab.tabnit.pack.RelationTypeDefinition;
import com.altumlab.tabnit.pack.RuleChangeKind;
import com.altumlab.tabnit.pack.RuleCondition;
import com.altumlab.tabnit.pack.RuleDefinition;
import com.altumlab.tabnit.pack.RuleOperator;
import com.altumlab.tabnit.pack.RuleSubject;
import com.altumlab.tabnit.pack.ValueFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 카드 B-21 수용 기준: 변동 하나에 지금의 규칙을 쓰기 없이 돌려 조치의 후보를 본다. 그 결과가 실제로 만든 조치와 규칙,
 * 대상, 기한, 우선순위, 근거까지 같다. 아무것도 저장하지 않는다 (D2 AD-441).
 *
 * <p>어느 Pack 과도 무관한 일반 시험이다. 유형과 속성의 이름, 값은 지어낸 것이다. 시험마다 다른 Pack 식별자를 쓴다.
 */
class ActionSimulationTest {

    private static final Instant AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final Instant NOW = Instant.parse("2026-06-02T03:04:05.123456Z");

    private static final LocalDate START = LocalDate.parse("2026-01-01");

    private static final LocalDate D = LocalDate.parse("2026-06-01");

    private static final Provenance SOURCE = new Provenance("src", 1);

    private static final BasisEdition EDITION = new BasisEdition("src", 2);

    private static final RuleSubject IMPACT = RuleSubject.IMPACT_TARGET;

    private static final RuleSubject CHANGE = RuleSubject.CHANGE_TARGET;

    private static final List<RuleChangeKind> ALL = List.of(RuleChangeKind.values());

    private final RelationStore relations = new RelationStore(RulesTestDatabase.dataSource());

    private final AttributeValueStore values = new AttributeValueStore(RulesTestDatabase.dataSource());

    private final ImpactQuery impact = new ImpactQuery(RulesTestDatabase.dataSource());

    private final ActionGenerator generator = new ActionGenerator(RulesTestDatabase.dataSource());

    private final ActionRecords records = new ActionRecords(RulesTestDatabase.dataSource());

    @Test
    void 돌려_본_조치는_실제로_만든_조치와_모두_같고_돌려_본_것은_아무것도_남기지_않는다() {
        String p = "sim-same";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef near = entity(p, "Other", "O-1");
        EntityRef far = entity(p, "Other", "O-2");
        link(start, near);
        link(near, far);
        value(near, "count", "5");
        value(far, "count", "1");
        value(start, "startsOn", "2026-09-01");
        // 조건이 있는 규칙, 변동 대상 자신에 거는 규칙, 날짜 속성에서 기한을 세는 규칙을 섞는다.
        PackDefinition pack = pack(p,
                rule("0003", 3, IMPACT, "Other", 30, null, null,
                        new RuleCondition(IMPACT, null, "count", RuleOperator.GREATER_THAN, List.of("3"))),
                rule("0001", 1, CHANGE, "Base", 7, null, null), rule("0002", 2, IMPACT, "Other", -45, CHANGE, "startsOn"));
        RuleChange change = change("sim-same|src|2|B-1", start);
        ImpactScope scope = scope(start);

        ActionSimulation simulated = generator.simulate(pack, change, EDITION, scope, 3, NOW);

        // 영향 범위도 조치도 저장되지 않았다.
        assertThat(records.impactScope(change.changeEventId())).isEmpty();
        assertThat(records.actions(change.changeEventId())).isEmpty();
        assertThat(simulated.failures()).isEmpty();
        assertThat(simulated.actions()).extracting(Action::ruleNo, Action::targetEntityId)
            .containsExactly(tuple("0001", start.id()), tuple("0002", near.id()), tuple("0002", far.id()),
                    tuple("0003", near.id()));

        ActionGeneration real = generator.generate(pack, change, EDITION, scope, 3, NOW);

        // 식별자, 규칙, 문구, 우선순위, 대상, 근거, 기한, 상태, 차례까지 같다.
        assertThat(real.outcome()).isEqualTo(ActionGeneration.Outcome.STORED);
        assertThat(simulated.actions()).isEqualTo(real.actions());
        assertThat(simulated.actions()).isEqualTo(records.actions(change.changeEventId()));
    }

    @Test
    void 이미_처리한_변동도_지금의_규칙으로_다시_돌려_보고_저장된_것은_그대로다() {
        String p = "sim-again";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Other", "O-1");
        link(start, other);
        RuleChange change = change("sim-again|src|2|B-1", start);
        ImpactScope scope = scope(start);
        generator.generate(pack(p, rule("0001", 1, IMPACT, "Other", 7, null, null)), change, EDITION, scope, 3, NOW);
        List<Action> stored = records.actions(change.changeEventId());
        assertThat(stored).hasSize(1);

        // 규칙을 고쳤다: 기한이 바뀌고 규칙 하나가 더 생겼다.
        PackDefinition edited = pack(p, rule("0001", 1, IMPACT, "Other", 14, null, null),
                rule("0002", 2, CHANGE, "Base", 3, null, null));
        ActionSimulation simulated = generator.simulate(edited, change, EDITION, scope, 3, NOW.plusSeconds(60));

        // 저장된 것을 돌려주지 않고 지금의 규칙으로 계산한다.
        assertThat(simulated.actions()).extracting(Action::ruleNo, Action::dueDate)
            .containsExactly(tuple("0001", D.plusDays(14)), tuple("0002", D.plusDays(3)));
        // 저장된 조치는 바뀌지 않았다.
        assertThat(records.actions(change.changeEventId())).isEqualTo(stored);
    }

    @Test
    void 내용이_같은지는_상태와_만든_때를_빼고_견준다() {
        String p = "sim-content";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Other", "O-1");
        link(start, other);
        RuleChange change = change("sim-content|src|2|B-1", start);
        ImpactScope scope = scope(start);
        PackDefinition pack = pack(p, rule("0001", 1, IMPACT, "Other", 7, null, null));
        generator.generate(pack, change, EDITION, scope, 3, NOW);
        Action stored = records.actions(change.changeEventId()).get(0);

        // 같은 규칙으로 뒤에 돌려 본 것: 만든 때만 다르다.
        Action again = generator.simulate(pack, change, EDITION, scope, 3, NOW.plusSeconds(3600)).actions().get(0);
        assertThat(again).isNotEqualTo(stored);
        assertThat(again.sameContentAs(stored)).isTrue();
        assertThat(stored.sameContentAs(again)).isTrue();
        // 상태가 달라도 같다: 저장된 조치는 확정됐을 수 있다.
        Action confirmed = new Action(stored.id(), stored.packId(), stored.changeEventId(), stored.ruleNo(),
                stored.ruleLabel(), stored.actionText(), stored.priority(), stored.appliesTo(), stored.targetEntityId(),
                stored.targetEntityType(), stored.basisEntityId(), stored.basisInputSourceId(), stored.basisEditionNo(),
                stored.effectiveDate(), stored.dueDate(), ActionStatus.CONFIRMED, stored.createdAt(), 1, stored.assignee(), stored.assignmentRevision());
        assertThat(again.sameContentAs(confirmed)).isTrue();

        // 기한, 우선순위, 이름, 문구 가운데 하나라도 다르면 다르다.
        for (RuleDefinition edited : List.of(rule("0001", 1, IMPACT, "Other", 8, null, null),
                rule("0001", 2, IMPACT, "Other", 7, null, null),
                new RuleDefinition("0001", "고친 이름", 1, ALL, IMPACT, "Other", List.of(), "할 일 0001", 7),
                new RuleDefinition("0001", "규칙 0001", 1, ALL, IMPACT, "Other", List.of(), "고친 할 일", 7))) {
            Action changed = generator.simulate(pack(p, edited), change, EDITION, scope, 3, NOW).actions().get(0);
            assertThat(changed.id()).isEqualTo(stored.id());
            assertThat(changed.sameContentAs(stored)).as("규칙 %s", edited).isFalse();
        }
        assertThat(stored.sameContentAs(null)).isFalse();
    }

    @Test
    void 규칙이_실패하면_실제와_같은_실패를_알리고_조치의_후보는_없다() {
        String p = "sim-fail";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Other", "O-1");
        link(start, other);
        value(other, "count", "셋");
        PackDefinition pack = pack(p,
                rule("0001", 1, IMPACT, "Other", 7, null, null,
                        new RuleCondition(IMPACT, null, "count", RuleOperator.GREATER_THAN, List.of("3"))),
                // 날짜 속성에 값이 없다.
                rule("0002", 2, IMPACT, "Other", -1, CHANGE, "startsOn"), rule("0003", 3, CHANGE, "Base", 7, null, null));
        RuleChange change = change("sim-fail|src|2|B-1", start);
        ImpactScope scope = scope(start);

        ActionSimulation simulated = generator.simulate(pack, change, EDITION, scope, 3, NOW);
        ActionGeneration real = generator.generate(pack, change, EDITION, scope, 3, NOW);

        // 실패한 규칙이 하나라도 있으면 실제로도 아무것도 만들지 않는다 (D2 AD-227).
        assertThat(real.outcome()).isEqualTo(ActionGeneration.Outcome.RULE_FAILED);
        assertThat(simulated.actions()).isEmpty();
        assertThat(simulated.failures()).isEqualTo(real.failures());
        assertThat(simulated.failures()).extracting(RuleFailure::ruleNo, RuleFailure::code)
            .containsExactly(tuple("0001", "VALUE_FORMAT_MISMATCH"), tuple("0002", "DUE_DATE_SOURCE_MISSING"));
    }

    @Test
    void 규칙을_평가하다_저장소에서_읽지_못하면_돌려_본_답이_아니라_저장소의_실패로_알린다() {
        String p = "sim-read-fail";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Other", "O-1");
        link(start, other);
        value(other, "count", "5");
        RuleChange change = change("sim-read-fail|src|2|B-1", start);
        PackDefinition pack = pack(p, rule("0001", 1, IMPACT, "Other", 7, null, null,
                new RuleCondition(IMPACT, null, "count", RuleOperator.GREATER_THAN, List.of("1"))));
        ImpactScope scope = scope(start);
        org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(
                RulesTestDatabase.dataSource());
        jdbc.execute("alter table attribute_value rename to attribute_value_unreadable");
        try {
            // 저장할 때와 같은 예외다 (D2 AD-371): "규칙 단계에서 거부된다"는 답으로 나가지 않는다.
            assertThatThrownBy(() -> generator.simulate(pack, change, EDITION, scope, 3, NOW))
                .isInstanceOf(ActionStorageException.class)
                .hasMessageContaining(change.changeEventId())
                .hasMessageContaining("저장소");
            assertThatThrownBy(() -> generator.generate(pack, change, EDITION, scope, 3, NOW))
                .isInstanceOf(ActionStorageException.class);
        }
        finally {
            jdbc.execute("alter table attribute_value_unreadable rename to attribute_value");
        }
        // 저장소가 돌아오면 돌려 본다.
        assertThat(generator.simulate(pack, change, EDITION, scope, 3, NOW).actions()).hasSize(1);
    }

    // ── 꺼 둔 규칙 (카드 B-22, D2 AD-443) ───────────────────────────────

    @Test
    void 꺼_둔_규칙은_조치도_실패도_만들지_않는다() {
        String p = "sim-off";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Other", "O-1");
        link(start, other);
        // 켜면 평가에 실패할 규칙이다 (수가 아닌 값). 꺼 두면 평가하지 않는다.
        value(other, "count", "셋");
        PackDefinition pack = pack(p,
                off(rule("0001", 1, IMPACT, "Other", 7, null, null,
                        new RuleCondition(IMPACT, null, "count", RuleOperator.GREATER_THAN, List.of("3")))),
                off(rule("0002", 2, IMPACT, "Other", 7, null, null)), rule("0003", 3, CHANGE, "Base", 7, null, null));
        RuleChange change = change("sim-off|src|2|B-1", start);
        ImpactScope scope = scope(start);

        // 돌려 본 것(꺼 둔 규칙은 끈 채로)과 실제로 만든 것이 같다: 켜져 있는 규칙의 조치뿐이다.
        ActionSimulation simulated = generator.simulate(pack, change, EDITION, scope, 3, NOW);
        ActionGeneration real = generator.generate(pack, change, EDITION, scope, 3, NOW);

        assertThat(real.outcome()).isEqualTo(ActionGeneration.Outcome.STORED);
        assertThat(real.failures()).isEmpty();
        assertThat(real.actions()).extracting(Action::ruleNo).containsExactly("0003");
        assertThat(simulated.actions()).isEqualTo(real.actions());
        assertThat(simulated.failures()).isEmpty();
    }

    @Test
    void 꺼_둔_규칙을_켠_것으로_돌려_본_조치는_Pack_을_고쳐_켠_뒤_실제로_만든_조치와_같다() {
        String p = "sim-on";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef near = entity(p, "Other", "O-1");
        EntityRef far = entity(p, "Other", "O-2");
        link(start, near);
        link(near, far);
        value(near, "count", "5");
        value(far, "count", "1");
        RuleDefinition first = rule("0001", 2, IMPACT, "Other", 30, null, null,
                new RuleCondition(IMPACT, null, "count", RuleOperator.GREATER_THAN, List.of("3")));
        RuleDefinition second = rule("0002", 1, IMPACT, "Other", 7, null, null);
        RuleDefinition third = rule("0003", 3, CHANGE, "Base", 7, null, null);
        // 둘을 꺼 둔 Pack 과, 같은 규칙을 모두 켠 Pack.
        PackDefinition offPack = pack(p, off(first), off(second), third);
        PackDefinition onPack = pack(p, first, second, third);
        RuleChange change = change("sim-on|src|2|B-1", start);
        ImpactScope scope = scope(start);

        ActionSimulation preview = generator.simulate(offPack, change, EDITION, scope, 3, NOW, true);

        // 미리 본 것은 아무것도 남기지 않았다.
        assertThat(records.actions(change.changeEventId())).isEmpty();
        assertThat(preview.failures()).isEmpty();
        assertThat(preview.actions()).extracting(Action::ruleNo, Action::targetEntityId)
            .containsExactly(tuple("0002", near.id()), tuple("0002", far.id()), tuple("0001", near.id()),
                    tuple("0003", start.id()));

        // Pack 을 고쳐 켠 뒤 실제로 처리한다.
        ActionGeneration real = generator.generate(onPack, change, EDITION, scope, 3, NOW);

        assertThat(real.outcome()).isEqualTo(ActionGeneration.Outcome.STORED);
        assertThat(preview.actions()).isEqualTo(real.actions());
        // 켠 것으로 돌리지 않으면 켜져 있는 규칙의 것만 나온다.
        assertThat(generator.simulate(offPack, change, EDITION, scope, 3, NOW, false).actions()).extracting(Action::ruleNo)
            .containsExactly("0003");
        assertThat(generator.simulate(offPack, change, EDITION, scope, 3, NOW))
            .isEqualTo(generator.simulate(offPack, change, EDITION, scope, 3, NOW, false));
        // 꺼 둔 규칙이 없는 Pack 은 어느 쪽으로 돌려도 같다.
        assertThat(generator.simulate(onPack, change, EDITION, scope, 3, NOW, true))
            .isEqualTo(generator.simulate(onPack, change, EDITION, scope, 3, NOW, false));
    }

    @Test
    void 꺼_둔_규칙을_켠_것으로_돌리면_그_규칙의_실패도_켠_뒤의_실제와_같이_알린다() {
        String p = "sim-on-fail";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Other", "O-1");
        link(start, other);
        value(other, "count", "셋");
        RuleDefinition bad = rule("0001", 1, IMPACT, "Other", 7, null, null,
                new RuleCondition(IMPACT, null, "count", RuleOperator.GREATER_THAN, List.of("3")));
        RuleDefinition good = rule("0002", 2, CHANGE, "Base", 7, null, null);
        RuleChange change = change("sim-on-fail|src|2|B-1", start);
        ImpactScope scope = scope(start);

        ActionSimulation preview = generator.simulate(pack(p, off(bad), good), change, EDITION, scope, 3, NOW, true);
        ActionGeneration real = generator.generate(pack(p, bad, good), change, EDITION, scope, 3, NOW);

        assertThat(real.outcome()).isEqualTo(ActionGeneration.Outcome.RULE_FAILED);
        assertThat(preview.failures()).isEqualTo(real.failures());
        assertThat(preview.actions()).isEmpty();
        // 끈 채로는 실패하지 않는다.
        assertThat(generator.simulate(pack(p, off(bad), good), change, EDITION, scope, 3, NOW).failures()).isEmpty();
    }

    @Test
    void 걸리는_규칙이_없으면_빈_후보이고_두_번_돌려도_같다() {
        String p = "sim-none";
        EntityRef start = entity(p, "Base", "B-1");
        RuleChange change = change("sim-none|src|2|B-1", start);
        ImpactScope scope = scope(start);
        PackDefinition pack = pack(p, rule("0001", 1, IMPACT, "Third", 7, null, null));

        ActionSimulation once = generator.simulate(pack, change, EDITION, scope, 3, NOW);

        assertThat(once.actions()).isEmpty();
        assertThat(once.failures()).isEmpty();
        assertThat(generator.simulate(pack, change, EDITION, scope, 3, NOW)).isEqualTo(once);
        // 규칙이 하나도 없는 Pack 도 같다.
        assertThat(generator.simulate(pack(p), change, EDITION, scope, 3, NOW)).isEqualTo(once);
    }

    @Test
    void 잘못_부른_것은_실제로_만들_때와_같이_거부한다() {
        String p = "sim-wrong";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Base", "B-2");
        // 다른 변동 대상에서 출발해 닿는 영향 대상이 있어야 누구의 영향 범위인지 가려진다.
        link(other, entity(p, "Other", "O-1"));
        PackDefinition pack = pack(p, rule("0001", 1, CHANGE, "Base", 7, null, null));
        RuleChange change = change("sim-wrong|src|2|B-1", start);

        // 다른 변동 대상에서 출발한 영향 범위다. 실제로 만들 때도 같은 까닭으로 거부한다.
        assertThatThrownBy(() -> generator.simulate(pack, change, EDITION, scope(other), 3, NOW))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> generator.generate(pack, change, EDITION, scope(other), 3, NOW))
            .isInstanceOf(IllegalArgumentException.class);
        // 저장소에 없는 개체다.
        RuleChange unknown = new RuleChange("sim-wrong|src|2|B-9", RuleChangeKind.CHANGED, p + "|Base|B-9",
                List.of(p + "|Base|B-9"), D);
        assertThatThrownBy(() -> generator.simulate(pack, unknown, EDITION, scope(start), 3, NOW))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> generator.simulate(null, change, EDITION, scope(start), 3, NOW))
            .isInstanceOf(NullPointerException.class);
        assertThat(records.impactScope(change.changeEventId())).isEmpty();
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
        values.saveAttributeValue(new NewAttributeValue(entity, attribute, value, new ValidityPeriod(START, null), SOURCE), AT);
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

    private static RuleDefinition rule(String ruleNo, int priority, RuleSubject appliesTo, String targetType, int dueInDays,
            RuleSubject dueFromSubject, String dueFromAttribute, RuleCondition... conditions) {
        return new RuleDefinition(ruleNo, "규칙 " + ruleNo, priority, ALL, appliesTo, targetType, List.of(conditions),
                "할 일 " + ruleNo, dueInDays, List.of(), List.of(), List.of(), dueFromSubject, dueFromAttribute);
    }

    /** 같은 규칙을 꺼 둔 것. */
    private static RuleDefinition off(RuleDefinition rule) {
        return new RuleDefinition(rule.ruleNo(), rule.label(), rule.priority(), rule.changeKinds(), rule.appliesTo(),
                rule.targetType(), rule.conditions(), rule.actionText(), rule.dueInDays(), rule.inputSources(),
                rule.changedAttributes(), rule.changedRelationTypes(), rule.dueFromSubject(), rule.dueFromAttribute(), false);
    }

    /** 지어낸 작은 Pack 의 정의. 유형: Base, Other, Third. */
    private static PackDefinition pack(String packId, RuleDefinition... rules) {
        return new PackDefinition(packId, "이름표", 3, AT,
                List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null),
                        new EntityTypeDefinition("Other", "다른 것", List.of(), null),
                        new EntityTypeDefinition("Third", "셋째", List.of(), null)),
                List.of(new RelationTypeDefinition("links", "잇는다", "Base", "Other", PackImpactDirection.SOURCE_TO_TARGET)),
                List.of(new AttributeDefinition("startsOn", "시작하는 날", "Base", ValueFormat.DATE),
                        new AttributeDefinition("count", "수", "Other", ValueFormat.INTEGER)),
                List.of(), List.of(), List.of(rules));
    }
}
