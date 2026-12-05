package com.altumlab.tabnit.link;

/**
 * 읽지 못한 행의 확인을 받지 않는다 (카드 C-37). 아무것도 바뀌지 않았다.
 *
 * <p>코드: {@code NOT_FOUND} (그런 읽지 못한 행이 없다), {@code ALREADY_CLOSED} (이미 확인했거나 뒤의 전체 판이 들어와
 * 닫혔다. detail 은 지금의 상태).
 */
public class UnreadableRowRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;

    private final String detail;

    public UnreadableRowRejectedException(String code, String detail, String message) {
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
