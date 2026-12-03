package com.altumlab.tabnit.pack;

import java.util.Objects;

/** 적재의 요청이나 판정을 받을 수 없을 때 (D6 9절 "적재의 승인", D2 AD-498). 아무것도 바뀌지 않는다. */
public class PackLoadRequestRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 받지 않는 까닭. */
    public enum Reason {
        /** 그 Pack 에 기다리는 요청이 이미 있다. */
        PENDING_EXISTS,
        /** 그런 요청이 없다. */
        NOT_FOUND,
        /** 이미 판정한 요청이다. */
        NOT_PENDING,
        /** 올린 사람이 자기 요청을 승인하려 했다. */
        SAME_PERSON,
        /** 요청한 뒤에 Pack 폴더가 바뀌었다. */
        FOLDER_CHANGED
    }

    private final Reason reason;

    public PackLoadRequestRejectedException(Reason reason, String message) {
        super(message);
        this.reason = Objects.requireNonNull(reason, "까닭은 반드시 있어야 합니다");
    }

    public Reason reason() {
        return reason;
    }
}
