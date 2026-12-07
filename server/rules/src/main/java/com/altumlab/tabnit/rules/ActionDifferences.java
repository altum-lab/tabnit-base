package com.altumlab.tabnit.rules;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 같은 변동에서 나온 두 벌의 조치를 견준다 (D8 10절 "섀도 평가", D7 10절의 사전 점검 "다시 평가", D2 AD-571).
 *
 * <p>조치는 규칙 번호와 대상으로 짝을 짓는다 (변동 하나에서 한 규칙이 한 대상에 만드는 조치는 하나다). 짝이 같은 조치인지는
 * {@link Action#sameContentAs} 가 본다: 식별자와 만든 때, 상태, 담당자의 바뀜은 보지 않는다. 짝이 없거나 내용이 다르면
 * 앞의 것은 "없어지는 것", 뒤의 것은 "생기는 것"이다. 섀도 평가와 사전 점검이 이 하나의 기준을 쓴다. 다만 사전 점검은
 * 두 벌이 모두 돌려 본 것이라 담당자도 견준다 ({@link #betweenEvaluations}).
 *
 * @param added 뒤의 것에만 있거나 내용이 달라진 조치. 규칙 번호, 대상의 차례다
 * @param removed 앞의 것에만 있거나 내용이 달라진 조치. 규칙 번호, 대상의 차례다
 */
public record ActionDifferences(List<Action> added, List<Action> removed) {

    public ActionDifferences {
        added = List.copyOf(added);
        removed = List.copyOf(removed);
    }

    /**
     * @param before 앞의 것 (실제로 만든 조치, 지금의 규칙으로 돌려 본 조치)
     * @param after 뒤의 것 (섀도의 규칙, 작업 사본의 규칙으로 돌려 본 조치)
     */
    public static ActionDifferences between(List<Action> before, List<Action> after) {
        return between(before, after, false);
    }

    /**
     * 두 벌이 모두 규칙을 돌려 본 것일 때 쓴다 (사전 점검의 다시 평가): 담당자도 견준다. 돌려 본 조치의 담당자는 규칙의
     * 담당자 배정에서 온 것이라, 그 차이가 곧 규칙의 차이다. 저장된 조치와 견줄 때 (섀도 평가)는 담당자를 보지 않는다:
     * 저장된 조치의 담당자는 사람이 바꿨을 수 있다.
     */
    public static ActionDifferences betweenEvaluations(List<Action> before, List<Action> after) {
        return between(before, after, true);
    }

    private static ActionDifferences between(List<Action> before, List<Action> after, boolean withAssignee) {
        Map<String, Action> first = keyed(before);
        Map<String, Action> second = keyed(after);
        List<Action> removed = new ArrayList<>();
        List<Action> added = new ArrayList<>();
        first.forEach((key, action) -> {
            Action other = second.get(key);
            if (other == null || !same(action, other, withAssignee)) {
                removed.add(action);
            }
        });
        second.forEach((key, action) -> {
            Action other = first.get(key);
            if (other == null || !same(other, action, withAssignee)) {
                added.add(action);
            }
        });
        return new ActionDifferences(added, removed);
    }

    private static boolean same(Action left, Action right, boolean withAssignee) {
        return left.sameContentAs(right) && (!withAssignee || java.util.Objects.equals(left.assignee(), right.assignee()));
    }

    /** 다른 것이 하나도 없는가. */
    public boolean none() {
        return added.isEmpty() && removed.isEmpty();
    }

    /** 규칙 번호와 대상으로 찾는다. 차례가 정해진 지도다 (글자 코드 순). */
    private static Map<String, Action> keyed(List<Action> actions) {
        Map<String, Action> keyed = new TreeMap<>(RulesOrder.STRINGS);
        for (Action action : actions) {
            keyed.putIfAbsent(action.ruleNo() + "\u0000" + action.targetEntityId(), action);
        }
        return keyed;
    }
}
