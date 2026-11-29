package com.altumlab.tabnit.rules;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * 변동의 철회로 조치를 거두거나, 그 철회를 되돌려 조치를 되살린 결과 (D2 AD-460).
 *
 * @param changed 이번에 바뀐 조치의 수 (거둔 수 또는 되살린 수)
 * @param countsByStatus 그 변동의 조치의 지금 상태마다의 수. 상태의 차례대로이고 0 인 상태는 없다
 */
public record ActionChangeWithdrawal(String changeEventId, int changed, Map<ActionStatus, Integer> countsByStatus) {

    public ActionChangeWithdrawal {
        EnumMap<ActionStatus, Integer> ordered = new EnumMap<>(ActionStatus.class);
        ordered.putAll(countsByStatus);
        countsByStatus = Collections.unmodifiableMap(ordered);
    }
}
