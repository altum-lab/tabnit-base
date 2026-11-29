package com.altumlab.tabnit.rules;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 조치의 상태와 전이의 표 (D2 AD-47, AD-447). 조치는 대기로 만들어진다. 바꾸는 일은 사람이 한다.
 *
 * <p>대기는 확정, 보류, 반려, 철회로 간다. 확정은 완료나 보류로 간다. 보류는 확정, 반려, 철회로 간다.
 * 완료, 반려, 철회는 끝이다: 사람이 바꿀 수 없다. 대기로 되돌리는 길은 이 표에 없다 (변동 이벤트의 철회를 되돌릴 때
 * 그 철회로 거둔 조치가 되살아나는 것은 이 표 밖의 길이다, D2 AD-460). 보류, 반려, 철회에는 사유가 있어야 한다.
 */
public enum ActionStatus {

    PENDING("대기"), CONFIRMED("확정"), DONE("완료"), ON_HOLD("보류"), REJECTED("반려"), WITHDRAWN("철회");

    private final String label;

    ActionStatus(String label) {
        this.label = label;
    }

    /** 사용자에게 보이는 이름. */
    public String label() {
        return label;
    }

    /** 이 상태에서 갈 수 있는 상태. 차례가 정해져 있다. 끝난 상태면 비어 있다. */
    public List<ActionStatus> next() {
        return switch (this) {
            case PENDING -> List.of(CONFIRMED, ON_HOLD, REJECTED, WITHDRAWN);
            case CONFIRMED -> List.of(DONE, ON_HOLD);
            case ON_HOLD -> List.of(CONFIRMED, REJECTED, WITHDRAWN);
            case DONE, REJECTED, WITHDRAWN -> List.of();
        };
    }

    /** 이 상태로 바꿀 때 사유가 반드시 있어야 하는가 (D2 AD-247, AD-447). */
    public boolean requiresNote() {
        return this == ON_HOLD || this == REJECTED || this == WITHDRAWN;
    }

    /** 이 상태의 조치를 무엇으로 바꿀 수 있는지를 알리는 문구. */
    public String describeNext() {
        List<ActionStatus> next = next();
        if (next.isEmpty()) {
            return label + " 상태의 조치는 바꿀 수 없습니다.";
        }
        return label + " 상태의 조치는 " + next.stream().map(ActionStatus::label).collect(Collectors.joining(", "))
                + " 가운데 하나로 바꿀 수 있습니다.";
    }
}
