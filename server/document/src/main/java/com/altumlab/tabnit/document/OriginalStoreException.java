package com.altumlab.tabnit.document;

/** 원문 보관에 두거나 읽지 못했다. 원인을 품는다: 삼키지 않는다. */
public class OriginalStoreException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public OriginalStoreException(String message, Throwable cause) {
        super(message, cause);
    }
}
