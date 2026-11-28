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
 * 카드 B-20 수용 기준: 규칙이 "속성의 날짜에서 n일 전"을 기한으로 적을 수 있다 (D8 2절, 4절, D2 AD-437).
 * 기한 = 세는 곳의 날짜 + 일수. 값이 없으면 그 규칙의 실패다. 센 날짜가 적용일보다 앞이어도 그대로 만든다.
 *
 * <p>어느 Pack 과도 무관한 일반 시험이다. 유형과 속성의 이름, 날짜는 지어낸 것이다. 시험마다 다른 Pack 식별자를 쓴다.
 */
class ActionDueFromTest {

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

    private final RelationStore relations = new RelationStore(RulesTestDatabase.dataSource());

    private final AttributeValueStore values = new AttributeValueStore(RulesTestDatabase.dataSource());

    private final ImpactQuery impact = new ImpactQuery(RulesTestDatabase.dataSource());

    private final ActionGenerator generator = new ActionGenerator(RulesTestDatabase.dataSource());

    @Test
    void 변동_대상의_날짜에서_거꾸로_센_날이_기한이다() {
        String p = "due-back";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef near = entity(p, "Other", "O-1");
        EntityRef far = entity(p, "Other", "O-2");
        link(start, near);
        link(near, far);
        value(start, "startsOn", "2026-09-01");
        PackDefinition pack = pack(p, rule("0001", IMPACT, "Other", -45, CHANGE, "startsOn"),
                // 세는 곳을 적지 않은 규칙은 지금까지와 같다: 판의 적용일에서 센다.
                rule("0002", IMPACT, "Other", 7, null, null));

        ActionGeneration result = generator.generate(pack, change("ev-due-back", start), EDITION, scope(start), 3, NOW);

        assertThat(result.outcome()).isEqualTo(ActionGeneration.Outcome.STORED);
        LocalDate back = LocalDate.parse("2026-07-18");
        assertThat(result.actions()).extracting(Action::ruleNo, Action::targetEntityId, Action::dueDate)
            .containsExactly(tuple("0001", near.id(), back), tuple("0001", far.id(), back),
                    tuple("0002", near.id(), D.plusDays(7)), tuple("0002", far.id(), D.plusDays(7)));
        // 조치의 적용일은 그대로 판의 적용일이다.
        assertThat(result.actions()).allSatisfy(action -> assertThat(action.effectiveDate()).isEqualTo(D));
    }

    @Test
    void 영향_대상의_날짜에서_세면_대상마다_기한이_다르다() {
        String p = "due-each";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef one = entity(p, "Other", "O-1");
        EntityRef two = entity(p, "Other", "O-2");
        link(start, one);
        link(start, two);
        value(one, "checkedOn", "2026-08-10");
        value(two, "checkedOn", "2027-01-31");
        PackDefinition pack = pack(p, rule("0001", IMPACT, "Other", 0, IMPACT, "checkedOn"),
                rule("0002", IMPACT, "Other", 30, IMPACT, "checkedOn"));

        ActionGeneration result = generator.generate(pack, change("ev-due-each", start), EDITION, scope(start), 3, NOW);

        // 0 은 그날, 양수는 그 뒤다. 달을 넘어가도 달력의 날로 센다.
        assertThat(result.actions()).extracting(Action::ruleNo, Action::targetEntityId, Action::dueDate)
            .containsExactly(tuple("0001", one.id(), LocalDate.parse("2026-08-10")),
                    tuple("0001", two.id(), LocalDate.parse("2027-01-31")),
                    tuple("0002", one.id(), LocalDate.parse("2026-09-09")),
                    tuple("0002", two.id(), LocalDate.parse("2027-03-02")));
    }

    @Test
    void 변동_대상이_여럿이면_영향_대상마다_제_근거_경로가_시작한_변동_대상의_날짜에서_센다() {
        String p = "due-two";
        EntityRef first = entity(p, "Base", "B-1");
        EntityRef second = entity(p, "Base", "B-2");
        EntityRef one = entity(p, "Other", "O-1");
        EntityRef two = entity(p, "Other", "O-2");
        link(first, one);
        link(second, two);
        value(first, "startsOn", "2026-09-01");
        value(second, "startsOn", "2027-02-01");
        PackDefinition pack = pack(p, rule("0001", IMPACT, "Other", -10, CHANGE, "startsOn"));
        RuleChange change = new RuleChange("ev-due-two", RuleChangeKind.CHANGED, first.id(),
                List.of(first.id(), second.id()), D);

        ActionGeneration result = generator.generate(pack, change, EDITION, scope(first, second), 3, NOW);

        // 한 행이 만든 개체가 모두 변동 대상이다. 조건이 보는 변동 대상과 같은 것에서 센다 (D2 AD-64).
        assertThat(result.actions()).extracting(Action::targetEntityId, Action::dueDate)
            .containsExactly(tuple(one.id(), LocalDate.parse("2026-08-22")), tuple(two.id(), LocalDate.parse("2027-01-22")));
    }

    @Test
    void 대상이_변동_대상인_규칙도_그_개체의_날짜에서_센다() {
        String p = "due-self";
        EntityRef start = entity(p, "Base", "B-1");
        value(start, "startsOn", "2026-12-31");
        PackDefinition pack = pack(p, rule("0001", CHANGE, "Base", -1, CHANGE, "startsOn"));

        ActionGeneration result = generator.generate(pack, change("ev-due-self", start), EDITION, scope(start), 3, NOW);

        assertThat(result.actions()).extracting(Action::targetEntityId, Action::dueDate)
            .containsExactly(tuple(start.id(), LocalDate.parse("2026-12-30")));
    }

    @Test
    void 센_기한이_적용일보다_앞이어도_그_날짜_그대로_조치를_만든다() {
        String p = "due-past";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Other", "O-1");
        link(start, other);
        // 시작하는 날이 적용일의 30일 뒤인데 45일 전을 기한으로 삼는다: 이미 지난 날이다.
        value(start, "startsOn", D.plusDays(30).toString());
        PackDefinition pack = pack(p, rule("0001", IMPACT, "Other", -45, CHANGE, "startsOn"));

        ActionGeneration result = generator.generate(pack, change("ev-due-past", start), EDITION, scope(start), 3, NOW);

        assertThat(result.outcome()).isEqualTo(ActionGeneration.Outcome.STORED);
        assertThat(result.actions()).extracting(Action::dueDate).containsExactly(D.minusDays(15));
    }

    @Test
    void 세는_날짜에_값이_없는_대상이_하나라도_있으면_그_규칙의_실패다() {
        String p = "due-missing";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef one = entity(p, "Other", "O-1");
        EntityRef two = entity(p, "Other", "O-2");
        link(start, one);
        link(start, two);
        value(one, "checkedOn", "2026-08-10");
        PackDefinition pack = pack(p, rule("0001", IMPACT, "Other", -5, IMPACT, "checkedOn"),
                rule("0002", IMPACT, "Other", 7, null, null));

        ActionGeneration result = generator.generate(pack, change("ev-due-missing", start), EDITION, scope(start), 3, NOW);

        // 어느 대상의 어느 속성에 값이 없는지 알린다. 실패가 있으면 아무것도 저장하지 않는다 (D2 AD-221).
        assertThat(result.outcome()).isEqualTo(ActionGeneration.Outcome.RULE_FAILED);
        assertThat(result.actions()).isEmpty();
        assertThat(result.failures())
            .containsExactly(new RuleFailure("0001", "DUE_DATE_SOURCE_MISSING", two.id(), "checkedOn", null));
    }

    @Test
    void 걸린_대상이_없는_규칙은_날짜에_값이_없어도_실패가_아니다() {
        String p = "due-none";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Other", "O-1");
        link(start, other);
        // Third 유형의 영향 대상은 없다.
        PackDefinition pack = pack(p, rule("0001", IMPACT, "Third", -5, CHANGE, "startsOn"));

        ActionGeneration result = generator.generate(pack, change("ev-due-none", start), EDITION, scope(start), 3, NOW);

        assertThat(result.outcome()).isEqualTo(ActionGeneration.Outcome.STORED);
        assertThat(result.actions()).isEmpty();
    }

    @Test
    void 적용일에_값이_없으면_전날의_값에서_센다() {
        String p = "due-prev";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Other", "O-1");
        link(start, other);
        // 적용일에 끝난 값이다 (종료일은 제외). 조건이 보는 값과 같은 규칙이다 (D2 AD-101).
        value(start, "startsOn", "2026-10-01", START, D);
        PackDefinition pack = pack(p, rule("0001", IMPACT, "Other", -1, CHANGE, "startsOn"));

        ActionGeneration result = generator.generate(pack, change("ev-due-prev", start), EDITION, scope(start), 3, NOW);

        assertThat(result.actions()).extracting(Action::dueDate).containsExactly(LocalDate.parse("2026-09-30"));
    }

    @Test
    void 저장된_값이_날짜가_아니면_그_규칙의_실패다() {
        String p = "due-format";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Other", "O-1");
        link(start, other);
        value(start, "startsOn", "곧");
        PackDefinition pack = pack(p, rule("0001", IMPACT, "Other", -1, CHANGE, "startsOn"));

        ActionGeneration result = generator.generate(pack, change("ev-due-format", start), EDITION, scope(start), 3, NOW);

        assertThat(result.outcome()).isEqualTo(ActionGeneration.Outcome.RULE_FAILED);
        assertThat(result.failures())
            .containsExactly(new RuleFailure("0001", "VALUE_FORMAT_MISMATCH", start.id(), "startsOn", "곧"));
    }

    @Test
    void 센_기한이_담을_수_있는_날짜를_벗어나면_그_규칙의_실패다() {
        String p = "due-range";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Other", "O-1");
        link(start, other);
        value(start, "startsOn", "0001-01-10");
        value(other, "checkedOn", "9999-12-20");
        PackDefinition pack = pack(p, rule("0001", IMPACT, "Other", -10, CHANGE, "startsOn"),
                rule("0002", IMPACT, "Other", 12, IMPACT, "checkedOn"),
                // 끝의 날짜에 꼭 닿는 것은 된다.
                rule("0003", IMPACT, "Other", 11, IMPACT, "checkedOn"), rule("0004", IMPACT, "Other", -9, CHANGE, "startsOn"));

        ActionGeneration result = generator.generate(pack, change("ev-due-range", start), EDITION, scope(start), 3, NOW);

        assertThat(result.outcome()).isEqualTo(ActionGeneration.Outcome.RULE_FAILED);
        assertThat(result.failures()).extracting(RuleFailure::ruleNo, RuleFailure::code, RuleFailure::value)
            .containsExactly(tuple("0001", "DUE_DATE_OUT_OF_RANGE", "-10"), tuple("0002", "DUE_DATE_OUT_OF_RANGE", "12"));
    }

    @Test
    void 검증을_거치지_않은_정의는_예외로_죽지_않고_실패로_알린다() {
        String p = "due-invalid";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Other", "O-1");
        link(start, other);
        value(other, "checkedOn", "2026-08-10");
        value(other, "count", "3");
        PackDefinition pack = pack(p,
                // 없는 속성, 날짜가 아닌 속성, 한쪽만 적은 것, 대상이 변동 대상인데 영향 대상에서 세는 것,
                // 세는 곳 없이 음수인 것.
                rule("0001", IMPACT, "Other", -1, IMPACT, "nothing"), rule("0002", IMPACT, "Other", -1, IMPACT, "count"),
                rule("0003", IMPACT, "Other", -1, IMPACT, null), rule("0004", CHANGE, "Base", -1, IMPACT, "checkedOn"),
                rule("0005", IMPACT, "Other", -1, null, null));

        ActionGeneration result = generator.generate(pack, change("ev-due-invalid", start), EDITION, scope(start), 3, NOW);

        assertThat(result.outcome()).isEqualTo(ActionGeneration.Outcome.RULE_FAILED);
        assertThat(result.failures()).extracting(RuleFailure::ruleNo, RuleFailure::code)
            .containsExactly(tuple("0001", "UNKNOWN_ATTRIBUTE"), tuple("0002", "INVALID_RULE"), tuple("0003", "INVALID_RULE"),
                    tuple("0004", "INVALID_RULE"), tuple("0005", "DUE_DATE_OUT_OF_RANGE"));
    }

    @Test
    void 같은_변동을_두_번_평가하면_기한이_같다() {
        String p = "due-twice";
        EntityRef start = entity(p, "Base", "B-1");
        EntityRef other = entity(p, "Other", "O-1");
        link(start, other);
        value(start, "startsOn", "2026-09-01");
        PackDefinition pack = pack(p, rule("0001", IMPACT, "Other", -45, CHANGE, "startsOn"));
        RuleEvaluator evaluator = new RuleEvaluator(RulesTestDatabase.dataSource());
        ImpactScope scope = scope(start);

        RuleSelection first = evaluator.select(pack, change("ev-due-twice", start), scope);

        assertThat(first.matches()).extracting(RuleMatch::dueFrom).containsExactly(LocalDate.parse("2026-09-01"));
        assertThat(evaluator.select(pack, change("ev-due-twice", start), scope)).isEqualTo(first);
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

    private static RuleDefinition rule(String ruleNo, RuleSubject appliesTo, String targetType, int dueInDays,
            RuleSubject dueFromSubject, String dueFromAttribute) {
        return new RuleDefinition(ruleNo, "규칙 " + ruleNo, 1, ALL, appliesTo, targetType, List.of(), "할 일 " + ruleNo,
                dueInDays, List.of(), List.of(), List.of(), dueFromSubject, dueFromAttribute);
    }

    /** 지어낸 작은 Pack 의 정의. 유형: Base, Other, Third. 날짜 속성: Base 의 startsOn, Other 의 checkedOn. */
    private static PackDefinition pack(String packId, RuleDefinition... rules) {
        return new PackDefinition(packId, "이름표", 3, AT,
                List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null),
                        new EntityTypeDefinition("Other", "다른 것", List.of(), null),
                        new EntityTypeDefinition("Third", "셋째", List.of(), null)),
                List.of(new RelationTypeDefinition("links", "잇는다", "Base", "Other", PackImpactDirection.SOURCE_TO_TARGET)),
                List.of(new AttributeDefinition("startsOn", "시작하는 날", "Base", ValueFormat.DATE),
                        new AttributeDefinition("checkedOn", "확인한 날", "Other", ValueFormat.DATE),
                        new AttributeDefinition("count", "수", "Other", ValueFormat.INTEGER)),
                List.of(), List.of(), List.of(rules));
    }
}
