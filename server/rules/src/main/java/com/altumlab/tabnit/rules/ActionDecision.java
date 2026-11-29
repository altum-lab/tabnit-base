package com.altumlab.tabnit.rules;

import java.time.Instant;

/**
 * 조치의 이력 한 줄: 상태를 한 번 바꾼 것 (D5 6절 action_history).
 *
 * @param seq 그 조치 안에서의 차례. 1 부터
 * @param fromStatus 바뀌기 전의 상태
 * @param toStatus 바뀐 뒤의 상태
 * @param decidedBy 누가 했는가. 사용자의 아이디
 * @param decidedAt 언제 했는가. 밖에서 받은 시각
 * @param note 사유. 없으면 null. 보류에는 반드시 있다
 */
public record ActionDecision(int seq, ActionStatus fromStatus, ActionStatus toStatus, String decidedBy, Instant decidedAt,
        String note, Cause cause) {

    /**
     * 사람이 그 조치에 한 일이 아니라, 변동 이벤트에 한 일 때문에 바뀐 줄의 까닭 (D2 AD-460). 사람이 조치에 직접 한 줄은
     * 까닭이 없다 (null).
     */
    public enum Cause {
        /** 관리자가 변동을 철회해 이 조치가 거둬졌다. 그 철회를 되돌리면 되살아난다. */
        CHANGE_WITHDRAWN,
        /** 관리자가 변동의 철회를 되돌려 이 조치가 거두기 전의 상태로 되살아났다. */
        CHANGE_RESTORED
    }

    /** 사람이 조치에 직접 한 줄. */
    public ActionDecision(int seq, ActionStatus fromStatus, ActionStatus toStatus, String decidedBy, Instant decidedAt,
            String note) {
        this(seq, fromStatus, toStatus, decidedBy, decidedAt, note, null);
    }
}
