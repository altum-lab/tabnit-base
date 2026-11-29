package com.altumlab.tabnit.rules;

import java.time.Instant;

/**
 * 조치의 배정 이력 한 줄: 담당자가 한 번 정해지거나 바뀐 것 (D5 6절 action_assignment, D2 AD-451).
 *
 * @param seq 그 조치 안에서의 차례. 1 부터
 * @param fromAssignee 바뀌기 전의 담당자. 미배정이었으면 null
 * @param toAssignee 바뀐 뒤의 담당자. 사용자의 아이디
 * @param kind 표가 정한 것인가 사람이 바꾼 것인가
 * @param assignedBy 누가 바꿨는가. 사용자의 아이디. 표가 정한 것이면 null
 * @param assignedAt 언제. 표가 정한 것이면 조치를 만든 때다. 밖에서 받은 시각
 * @param note 사유. 사람이 바꾼 것에는 반드시 있다. 표가 정한 것에는 없다
 */
public record ActionAssignment(int seq, String fromAssignee, String toAssignee, Kind kind, String assignedBy,
        Instant assignedAt, String note) {

    /** 배정이 어떻게 정해졌는가. */
    public enum Kind {
        /** 조치를 만들 때 Pack 의 배정 표가 정했다. */
        AUTO,
        /** 사람이 손으로 바꿨다. */
        MANUAL
    }
}
