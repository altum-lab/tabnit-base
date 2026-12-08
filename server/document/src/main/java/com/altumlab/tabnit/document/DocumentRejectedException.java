package com.altumlab.tabnit.document;

/**
 * 문서나 개정을 받지 않는 까닭. 문구는 사용자에게 보일 수 있는 한국어다 (무엇을 하면 되는지까지 적는다).
 */
public class DocumentRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;

    private final String field;

    /**
     * @param code 까닭의 코드 (D7 10-1절)
     * @param field 틀린 항목의 이름. 항목 하나의 문제가 아니면 null
     */
    public DocumentRejectedException(String code, String field, String message) {
        super(message);
        this.code = code;
        this.field = field;
    }

    public String code() {
        return code;
    }

    public String field() {
        return field;
    }
}
