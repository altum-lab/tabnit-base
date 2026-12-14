package com.altumlab.tabnit.assist;

/**
 * 모델이 답하지 않았거나 읽을 수 없는 답을 줬다 (기능 7-1: 앞의 6-8). 까닭의 코드를 담는다. 보낸 글과 접속 키는 싣지 않는다.
 */
public class ModelUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 까닭의 갈래. */
    public enum Reason {
        /** 주소에 닿지 못했다 (연결 실패, 이름을 찾지 못함). */
        UNREACHABLE,
        /** 기다리는 한도 안에 답이 오지 않았다. */
        TIMED_OUT,
        /** 모델 서버가 실패로 답했다 (상태 코드가 200 대가 아니다. 다른 주소로 넘겨 보내는 답도 그렇다). */
        REFUSED,
        /** 답을 읽지 못했다 (JSON 이 아니거나 있어야 할 항목이 없다). */
        UNREADABLE
    }

    private final Reason reason;

    private final int status;

    public ModelUnavailableException(Reason reason, int status, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
        this.status = status;
    }

    public Reason reason() {
        return reason;
    }

    /** 모델 서버가 준 상태 코드. 답을 받지 못했으면 0. */
    public int status() {
        return status;
    }
}
