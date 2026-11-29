package com.altumlab.tabnit.connect;

/**
 * 소스의 등록이나 고치기를 받지 않았다. 문구는 사용자에게 보일 한국어 문구다: 무엇을 하면 되는지까지 적는다.
 * 비밀 값은 담지 않는다.
 */
public class SourceRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;

    private final String field;

    SourceRejectedException(String code, String field, String message) {
        super(message);
        this.code = code;
        this.field = field;
    }

    /** INVALID_SOURCE, SOURCE_NAME_TAKEN, SOURCE_NOT_FOUND, SOURCE_CHANGED, SOURCE_KIND_FIXED, SOURCE_PACK_FIXED. */
    public String code() {
        return this.code;
    }

    /** 틀린 항목의 이름. 항목 하나의 문제가 아니면 null. */
    public String field() {
        return this.field;
    }
}
