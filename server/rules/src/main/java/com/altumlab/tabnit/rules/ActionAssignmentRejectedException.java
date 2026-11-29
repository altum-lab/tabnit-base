package com.altumlab.tabnit.rules;

/**
 * 지금은 담당자를 그렇게 바꿀 수 없다 (D2 AD-451). 아무것도 바뀌지 않았고 이력도 늘지 않았다.
 *
 * <p>지금의 담당자로 바꾼 바로 그 사람이 같은 요청을 다시 보낸 것은 거부가 아니다: 이 예외가 나가지 않는다.
 */
public class ActionAssignmentRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 거부한 까닭. */
    public enum Reason {
        /** 부른 사람이 본 담당자가 지금의 담당자와 다르다: 본 뒤에 다른 사람이 바꿨다. */
        STALE,
        /** 끝난 조치다 (완료, 반려, 철회). */
        FINISHED,
        /** 지금의 담당자와 같은 사람으로 바꾸려 했다. */
        SAME_ASSIGNEE
    }

    private final Reason reason;

    private final String currentAssignee;

    private final ActionStatus currentStatus;

    private final transient ActionAssignment lastAssignment;

    public ActionAssignmentRejectedException(Reason reason, String currentAssignee, ActionStatus currentStatus,
            ActionAssignment lastAssignment, String message) {
        super(message);
        this.reason = reason;
        this.currentAssignee = currentAssignee;
        this.currentStatus = currentStatus;
        this.lastAssignment = lastAssignment;
    }

    public Reason reason() {
        return reason;
    }

    /** 조치의 지금 담당자. 미배정이면 null. */
    public String currentAssignee() {
        return currentAssignee;
    }

    /** 조치의 지금 상태. */
    public ActionStatus currentStatus() {
        return currentStatus;
    }

    /** 배정 이력의 마지막 줄: 누가 언제 지금의 담당자로 정했는가. 이력이 없으면 null. */
    public ActionAssignment lastAssignment() {
        return lastAssignment;
    }
}
