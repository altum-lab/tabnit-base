package com.altumlab.tabnit.rules;

import java.util.List;

/**
 * 여러 조치를 한 번에 바꾸려다 하나라도 안 되어 모두 하지 않았다 (D2 AD-457). 아무것도 바뀌지 않았다.
 *
 * <p>안 된 조치를 모두, 요청에 적힌 차례대로 담는다. 될 수 있던 조치는 담지 않는다.
 */
public class ActionBulkRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 그 조치가 안 된 까닭. */
    public enum Reason {
        /** 그런 조치가 없다. */
        NOT_FOUND,
        /** 부른 사람이 본 뒤에 조치가 바뀌었다 (D2 AD-449). */
        STALE,
        /** 지금의 상태에서 그 상태로 갈 수 없다. */
        NOT_ALLOWED
    }

    /**
     * 안 된 조치 하나.
     *
     * @param currentStatus 조치의 지금 상태. 없는 조치면 null
     * @param currentRevision 조치의 지금 바뀐 횟수. 없는 조치면 null
     * @param message 무엇이 왜 안 됐고 무엇을 하면 되는지
     */
    public record Refusal(String actionId, Reason reason, ActionStatus currentStatus, Integer currentRevision, String message) {
    }

    private final ActionStatus requestedStatus;

    private final int requested;

    private final transient List<Refusal> refusals;

    public ActionBulkRejectedException(ActionStatus requestedStatus, int requested, List<Refusal> refusals) {
        super("조치 " + requested + "건 가운데 " + refusals.size() + "건을 " + requestedStatus.label() + "(으)로 바꿀 수 없어 아무것도 바꾸지"
                + " 않았습니다. 안 된 조치를 확인하고, 지금의 목록을 다시 받아 다시 하세요.");
        this.requestedStatus = requestedStatus;
        this.requested = requested;
        this.refusals = List.copyOf(refusals);
    }

    /** 바꾸려던 상태. */
    public ActionStatus requestedStatus() {
        return requestedStatus;
    }

    /** 요청에 든 조치의 수. */
    public int requested() {
        return requested;
    }

    /** 안 된 조치. 요청에 적힌 차례대로다. 하나 이상이다. */
    public List<Refusal> refusals() {
        return refusals;
    }
}
