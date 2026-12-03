package com.altumlab.tabnit.link;

/**
 * 격리된 행의 판정을 받지 않는다 (카드 C-22). 아무것도 바뀌지 않았다.
 *
 * <p>코드: {@code NOT_FOUND} (그런 격리된 행이 없다), {@code ALREADY_DECIDED} (이미 판정했거나, 뒤의 투입이 그 행을 다시
 * 판단해 닫혔다. detail 은 지금의 상태), {@code RELEASE_REJECTED} (승인한 행을 넣지 못했다: 읽지 못하거나, 값이 이미 있는
 * 것과 부딪히거나, 판으로 받지 않는다. detail 은 넣지 못한 이유의 코드).
 */
public class QuarantineDecisionRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;

    private final String detail;

    public QuarantineDecisionRejectedException(String code, String detail, String message) {
        super(message);
        this.code = code;
        this.detail = detail;
    }

    public String code() {
        return code;
    }

    /** 걸린 값. 없으면 null. */
    public String detail() {
        return detail;
    }
}
