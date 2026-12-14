package com.altumlab.tabnit.document;

/**
 * 모델의 답을 연결의 제안으로 읽지 못했다 (JSON 이 아니거나 links 의 목록이 없다. 기능 6-11).
 *
 * <p>모델을 부르는 것은 모듈 assist 의 일이고 이 모듈은 그것을 모른다 (D2 AD-619): 답의 글만 받아 읽는다. 문구에 답의 글을
 * 싣지 않는다.
 */
public class UnreadableReplyException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public UnreadableReplyException(String message) {
        super(message);
    }
}
