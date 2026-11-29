package com.altumlab.tabnit.connect;

/**
 * 소스에서 읽어 오지 못했다 (카드 C-24). 문구는 사용자에게 보일 한국어 문구다: 무엇을 하면 되는지까지 적는다.
 * 비밀 값과 밖의 시스템이 준 문구는 담지 않는다.
 */
public class CollectionRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;

    CollectionRejectedException(String code, String message) {
        super(message);
        this.code = code;
    }

    /**
     * 연결 테스트의 실패 코드 (INVALID_SOURCE, SECRET_MISSING, SECRET_NOT_ALLOWED, SECRET_INVALID, UNREACHABLE, TIMEOUT,
     * AUTH_FAILED, NOT_FOUND, FAILED) 이거나, 읽어 오기의 것 (UNSUPPORTED_SOURCE_KIND, ORDER_COLUMNS_MISSING,
     * ORDER_COLUMN_NOT_FOUND, DUPLICATE_ORDER_KEY, TOO_MANY_ROWS, TOO_LARGE, UNSUPPORTED_TABLE, BUSY).
     */
    public String code() {
        return this.code;
    }
}
