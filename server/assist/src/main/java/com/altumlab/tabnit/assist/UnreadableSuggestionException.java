package com.altumlab.tabnit.assist;

/** 모델은 답했으나 그 답을 관계의 제안으로 읽지 못했다 (JSON 이 아니다, 정한 꼴이 아니다). 모델의 글은 담지 않는다. */
public class UnreadableSuggestionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public UnreadableSuggestionException(String message) {
        super(message);
    }
}
