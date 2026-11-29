package com.altumlab.tabnit.rules;

import java.time.LocalDate;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * 조치의 묶음: 같은 변동 이벤트와 같은 규칙에서 나온 조치들 (D2 AD-309, AD-457). 읽을 때 묶는 것이고 저장하지 않는다:
 * 조치 하나하나는 그대로다.
 *
 * @param ruleLabel 그 규칙의 이름표. 조치가 만들어질 때의 것이다
 * @param actionText 할 일. 조치가 만들어질 때의 것이다
 * @param total 묶음에 든 조치의 수. 거른 뒤의 수다
 * @param countsByStatus 상태마다의 수. 상태의 차례대로이고 0 인 상태는 없다. 더하면 {@code total} 이다
 * @param earliestDueDate 묶음에서 가장 이른 기한
 * @param latestDueDate 묶음에서 가장 늦은 기한
 */
public record ActionGroup(String packId, String changeEventId, String ruleNo, String ruleLabel, String actionText, int priority,
        int total, Map<ActionStatus, Integer> countsByStatus, LocalDate earliestDueDate, LocalDate latestDueDate) {

    public ActionGroup {
        EnumMap<ActionStatus, Integer> ordered = new EnumMap<>(ActionStatus.class);
        ordered.putAll(countsByStatus);
        countsByStatus = Collections.unmodifiableMap(ordered);
    }
}
