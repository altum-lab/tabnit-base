package com.altumlab.tabnit.rules;

import java.util.List;

/**
 * 변동 하나에 규칙을 저장하지 않고 돌려 본 결과 (카드 B-21, D2 AD-441).
 *
 * @param actions 만들어질 조치. 실제로 만들 때와 같은 것이고 같은 차례다 (우선순위, 규칙 번호, 대상의 식별자).
 *        평가에 실패한 규칙이 하나라도 있으면 비어 있다: 실제로도 아무것도 만들지 않는다 (D2 AD-227)
 * @param failures 평가에 실패한 규칙. 규칙 번호 순. 규칙마다 하나다
 */
public record ActionSimulation(List<Action> actions, List<RuleFailure> failures) {

    public ActionSimulation {
        actions = List.copyOf(actions);
        failures = List.copyOf(failures);
    }
}
