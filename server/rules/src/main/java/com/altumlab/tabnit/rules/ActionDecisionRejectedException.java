package com.altumlab.tabnit.rules;

/**
 * 지금의 상태에서는 그렇게 바꿀 수 없다 (D2 AD-47, AD-248). 아무것도 바뀌지 않았고 이력도 늘지 않았다.
 *
 * <p>확정된 조치는 다시 확정하거나 보류할 수 없고, 보류된 조치는 다시 보류할 수 없다.
 * 지금의 상태로 바꾼 바로 그 사람이 같은 동작을 다시 보낸 것은 거부가 아니다: 이 예외가 나가지 않는다 (D2 AD-325).
 */
public class ActionDecisionRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final ActionStatus currentStatus;

    private final ActionStatus requestedStatus;

    private final Integer expectedRevision;

    private final transient ActionDecision lastDecision;

    public ActionDecisionRejectedException(ActionStatus currentStatus, ActionStatus requestedStatus,
            ActionDecision lastDecision, String message) {
        this(currentStatus, requestedStatus, (Integer) null, lastDecision, message);
    }

    /** @param expectedRevision 부른 사람이 본 조치의 바뀐 횟수. 본 뒤에 바뀌어서 거부한 것이 아니면 null */
    public ActionDecisionRejectedException(ActionStatus currentStatus, ActionStatus requestedStatus,
            Integer expectedRevision, ActionDecision lastDecision, String message) {
        super(message);
        this.currentStatus = currentStatus;
        this.requestedStatus = requestedStatus;
        this.expectedRevision = expectedRevision;
        this.lastDecision = lastDecision;
    }

    /**
     * 부른 사람이 본 조치의 바뀐 횟수. 본 뒤에 조치가 바뀌어서 거부한 것이면 그 값이고 (지금의 횟수와 다르다,
     * D2 AD-449), 지금의 상태에서 갈 수 없는 바뀜이라 거부한 것이면 null 이다.
     */
    public Integer expectedRevision() {
        return expectedRevision;
    }

    /** 본 뒤에 조치가 바뀌어서 거부한 것인가. */
    public boolean stale() {
        return expectedRevision != null;
    }

    /**
     * 그 조치의 마지막 이력: 누가 언제 지금의 상태로 바꿨는가. 지금의 상태와 같은 때에 읽은 것이다.
     * 이력이 없으면 null 이다.
     */
    public ActionDecision lastDecision() {
        return lastDecision;
    }

    /** 조치의 지금 상태. */
    public ActionStatus currentStatus() {
        return currentStatus;
    }

    /** 바꾸려던 상태. */
    public ActionStatus requestedStatus() {
        return requestedStatus;
    }
}
