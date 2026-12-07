package com.altumlab.tabnit.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.altumlab.tabnit.pack.RuleSubject;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 섀도 평가의 기록 (카드 B-41, D8 10절 "섀도 평가", D2 AD-569): 적재된 규칙이 실제로 만든 조치와 섀도의 규칙이 만들었을
 * 조치를 견줘 다른 것만 남긴다. 조치를 만들지 않는다. 모든 이름과 값은 지어낸 것이다.
 */
class ShadowEvaluationsTest {

    private static final Instant AT = Instant.parse("2026-03-01T00:00:00Z");

    private final ShadowEvaluations shadows = new ShadowEvaluations(RulesTestDatabase.dataSource());

    @Test
    void 실제의_조치와_섀도의_조치를_견줘_다른_것만_차례를_정해_남기고_한_번만_적는다() {
        Action same = action("0001", "se-pack|unit|U-1", "같은 일", LocalDate.parse("2026-03-15"));
        Action onlyActual = action("0002", "se-pack|unit|U-2", "실제에만 있는 일", LocalDate.parse("2026-03-10"));
        Action onlyShadow = action("0003", "se-pack|unit|U-1", "섀도에만 있는 일", LocalDate.parse("2026-03-12"));
        // 만든 때가 달라도 같은 조치다 (Action.sameContentAs. 조치의 식별자는 변동, 규칙, 대상에서 정해져 같다). 같은 규칙과 대상인데 기한이 다르면 다른 조치다:
        // 실제의 것은 없어지는 것으로, 섀도의 것은 생기는 것으로 적는다.
        Action changed = action("0004", "se-pack|unit|U-3", "기한이 달라지는 일", LocalDate.parse("2026-03-20"));
        Action changedInShadow = action("0004", "se-pack|unit|U-3", "기한이 달라지는 일", LocalDate.parse("2026-03-25"));
        Action sameInShadow = new Action(same.id(), same.packId(), same.changeEventId(), same.ruleNo(), same.ruleLabel(),
                same.actionText(), same.priority(), same.appliesTo(), same.targetEntityId(), same.targetEntityType(),
                same.basisEntityId(), same.basisInputSourceId(), same.basisEditionNo(), same.effectiveDate(), same.dueDate(),
                same.status(), AT.plusSeconds(99), same.revision(), same.assignee(), same.assignmentRevision());

        shadows.record("se-pack", "se-event-1", "hash-1", List.of(same, onlyActual, changed),
                new ActionSimulation(List.of(onlyShadow, sameInShadow, changedInShadow), List.of()), AT);
        // 같은 변동을 다시 적어도 처음 것이 남는다.
        shadows.record("se-pack", "se-event-1", "hash-1", List.of(), new ActionSimulation(List.of(), List.of()), AT.plusSeconds(5));

        ShadowEvaluationPage page = shadows.list("se-pack", "hash-1", 0, 50);
        assertThat(page.total()).isEqualTo(1);
        ShadowEvaluation evaluation = page.evaluations().get(0);
        assertThat(evaluation).extracting(ShadowEvaluation::changeEventId, ShadowEvaluation::draftHash, ShadowEvaluation::outcome,
                ShadowEvaluation::actualCount, ShadowEvaluation::shadowCount, ShadowEvaluation::evaluatedAt)
            .containsExactly("se-event-1", "hash-1", ShadowEvaluation.Outcome.EVALUATED, 3, 3, AT);
        assertThat(evaluation.differences()).extracting(ShadowEvaluation.Difference::kind, ShadowEvaluation.Difference::ruleNo,
                ShadowEvaluation.Difference::targetEntityId, ShadowEvaluation.Difference::actionText)
            .containsExactly(tuple(ShadowEvaluation.Kind.REMOVED, "0002", "se-pack|unit|U-2", "실제에만 있는 일"),
                    tuple(ShadowEvaluation.Kind.ADDED, "0003", "se-pack|unit|U-1", "섀도에만 있는 일"),
                    tuple(ShadowEvaluation.Kind.ADDED, "0004", "se-pack|unit|U-3", "기한이 달라지는 일"),
                    tuple(ShadowEvaluation.Kind.REMOVED, "0004", "se-pack|unit|U-3", "기한이 달라지는 일"));
    }

    @Test
    void 섀도의_규칙이_실패하면_실패로_적고_새것부터_나눠_읽으며_지우면_그_Pack_의_것만_없어진다() {
        shadows.record("se-list", "se-a", "hash", List.of(), new ActionSimulation(List.of(), List.of()), AT);
        shadows.record("se-list", "se-b", "hash", List.of(action("0001", "se-list|unit|U-1", "일", LocalDate.parse("2026-03-12"))),
                new ActionSimulation(List.of(), List.of(new RuleFailure("0009", "VALUE_NOT_COMPARABLE", "e", "a", "v"))),
                AT.plusSeconds(10));
        shadows.recordFailure("se-list", "se-c", "hash", "RULES_REJECTED", 3, AT.plusSeconds(20));
        shadows.record("se-other", "se-z", "hash", List.of(), new ActionSimulation(List.of(), List.of()), AT);

        ShadowEvaluationPage first = shadows.list("se-list", "hash", 0, 2);
        assertThat(first.total()).isEqualTo(3);
        assertThat(first.evaluations()).extracting(ShadowEvaluation::changeEventId, ShadowEvaluation::outcome,
                ShadowEvaluation::failureCode, ShadowEvaluation::actualCount)
            .containsExactly(tuple("se-c", ShadowEvaluation.Outcome.FAILED, "RULES_REJECTED", 3),
                    tuple("se-b", ShadowEvaluation.Outcome.FAILED, "RULE_FAILED", 1));
        assertThat(shadows.list("se-list", "hash", 2, 2).evaluations()).extracting(ShadowEvaluation::changeEventId).containsExactly("se-a");
        // 실패한 평가에는 차이를 적지 않는다: 견준 것이 아니다.
        assertThat(first.evaluations().get(1).differences()).isEmpty();

        // 다른 작업 사본 (다른 지문)의 것은 주지 않는다.
        assertThat(shadows.list("se-list", "다른-지문", 0, 10).total()).isZero();
        assertThat(shadows.clear("se-list")).isEqualTo(3);
        assertThat(shadows.list("se-list", "hash", 0, 10).total()).isZero();
        assertThat(shadows.list("se-other", "hash", 0, 10).total()).isEqualTo(1);
    }

    @Test
    void 돌려_본_것끼리는_담당자도_견주고_저장된_것과는_담당자를_보지_않는다() {
        Action unassigned = action("0001", "se-pack|unit|U-1", "같은 일", LocalDate.parse("2026-03-15"));
        Action assigned = new Action(unassigned.id(), unassigned.packId(), unassigned.changeEventId(), unassigned.ruleNo(),
                unassigned.ruleLabel(), unassigned.actionText(), unassigned.priority(), unassigned.appliesTo(),
                unassigned.targetEntityId(), unassigned.targetEntityType(), unassigned.basisEntityId(),
                unassigned.basisInputSourceId(), unassigned.basisEditionNo(), unassigned.effectiveDate(), unassigned.dueDate(),
                unassigned.status(), unassigned.createdAt(), unassigned.revision(), "se-officer", unassigned.assignmentRevision());

        // 저장된 조치와 견줄 때 (섀도 평가): 담당자는 사람이 바꿨을 수 있다. 같은 조치다.
        assertThat(ActionDifferences.between(List.of(assigned), List.of(unassigned)).none()).isTrue();
        // 둘 다 돌려 본 것일 때 (사전 점검): 담당자의 차이가 규칙의 차이다.
        ActionDifferences found = ActionDifferences.betweenEvaluations(List.of(unassigned), List.of(assigned));
        assertThat(found.removed()).containsExactly(unassigned);
        assertThat(found.added()).containsExactly(assigned);
        assertThat(ActionDifferences.betweenEvaluations(List.of(assigned), List.of(assigned)).none()).isTrue();
    }

    private static Action action(String ruleNo, String target, String text, LocalDate due) {
        return new Action("id-" + ruleNo + "-" + target, "se-pack", "se-event", ruleNo, "규칙 " + ruleNo, text, 1,
                RuleSubject.IMPACT_TARGET, target, "unit", "se-pack|unit|U-0", "source", 1, LocalDate.parse("2026-03-01"), due,
                ActionStatus.values()[0], AT, 1, null, 1);
    }
}
