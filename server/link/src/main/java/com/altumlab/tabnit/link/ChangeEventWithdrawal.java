package com.altumlab.tabnit.link;

import java.time.Instant;

/**
 * 변동 이벤트를 철회하거나 그 철회를 되돌린 것 한 줄 (D2 AD-460).
 *
 * @param seq 그 변동 이벤트 안에서의 차례. 1 부터
 * @param decidedBy 누가 했는가. 사용자의 아이디
 * @param decidedAt 언제 했는가. 밖에서 받은 시각
 * @param note 사유. 반드시 있다
 */
public record ChangeEventWithdrawal(String changeEventId, int seq, Kind kind, String decidedBy, Instant decidedAt, String note) {

    public enum Kind {
        /** 철회했다. */
        WITHDRAWN,
        /** 철회를 되돌렸다. */
        RESTORED
    }
}
