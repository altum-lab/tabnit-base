package com.altumlab.tabnit.link;

/**
 * 변동 피드의 서명을 받지 않는다 (카드 C-21). 아무것도 넣지 않았다.
 *
 * <p>코드: {@code NO_TRUSTED_KEY} (설치에 피드의 서명을 검증할 공개 열쇠가 없다), {@code SIGNATURE_MISMATCH} (서명이 목록과
 * 맞지 않는다), {@code INVALID_MANIFEST} (목록의 모양이 틀렸다), {@code CONTENT_MISMATCH} (파일의 내용이 목록에 적힌 것과
 * 다르다), {@code TARGET_MISMATCH} (목록에 적힌 넣을 곳이 이 요청의 Pack, 입력 자료, 적용일과 다르다).
 */
public class ChangeFeedRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;

    /** 기록에 남길 사유. 요청이 보낸 값을 담지 않는다. */
    private final String recordedReason;

    public ChangeFeedRejectedException(String code, String message) {
        this(code, message, message);
    }

    /**
     * @param message 보낸 쪽에 보일 문구. 요청의 값 (넣을 곳)을 담을 수 있다
     * @param recordedReason 기록 (감사 기록)에 남길 사유. 제품이 쓴 글뿐이다: 요청이 보낸 값을 담지 않는다
     */
    public ChangeFeedRejectedException(String code, String message, String recordedReason) {
        super(message);
        this.code = code;
        this.recordedReason = recordedReason;
    }

    /**
     * 기록에 남길 사유. 요청이 보낸 값을 담지 않은 글이다: 기록의 다른 항목처럼 보이는 글을 요청으로 끼워 넣지 못한다
     * (D2 AD-501).
     */
    public String recordedReason() {
        return recordedReason;
    }

    public String code() {
        return code;
    }
}
