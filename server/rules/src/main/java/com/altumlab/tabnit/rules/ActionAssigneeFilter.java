package com.altumlab.tabnit.rules;

/**
 * 조치의 목록을 담당자로 거르는 조건 (D7 6절, D2 AD-450).
 *
 * @param unassigned 미배정인 조치만
 * @param assignee 이 사람의 조치만. 아이디를 글자 그대로 견준다
 */
public record ActionAssigneeFilter(boolean unassigned, String assignee) {

    /** 거르지 않는다. */
    public static final ActionAssigneeFilter ANY = new ActionAssigneeFilter(false, null);

    /** 미배정인 조치만. */
    public static final ActionAssigneeFilter UNASSIGNED = new ActionAssigneeFilter(true, null);

    public ActionAssigneeFilter {
        if (unassigned && assignee != null) {
            throw new IllegalArgumentException("미배정과 담당자를 함께 거를 수 없습니다. 둘 가운데 하나만 줍니다.");
        }
        if (assignee != null && !ActionGenerator.storable(assignee)) {
            throw new IllegalArgumentException("담당자의 아이디에 저장할 수 없는 글자가 있습니다.");
        }
    }

    /** 이 사람의 조치만. */
    public static ActionAssigneeFilter of(String assignee) {
        if (assignee == null || assignee.isEmpty()) {
            throw new IllegalArgumentException("담당자의 아이디가 비어 있습니다. 거르지 않으려면 ANY 를 씁니다.");
        }
        return new ActionAssigneeFilter(false, assignee);
    }
}
