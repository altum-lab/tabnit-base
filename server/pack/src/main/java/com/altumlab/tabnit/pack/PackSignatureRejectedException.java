package com.altumlab.tabnit.pack;

import java.util.List;

/**
 * Pack 의 서명이 맞지 않거나, 서명을 요구하는데 없다. 아무것도 적재하지 않았다 (D6 9절 "서명", D2 AD-490).
 *
 * <p>Pack 이 틀린 것의 한 갈래다: 문제의 목록을 같은 모양으로 담는다. 까닭의 갈래를 따로 준다 (감사 기록에 남긴다).
 */
public class PackSignatureRejectedException extends PackInvalidException {

    private static final long serialVersionUID = 1L;

    /** 거부한 까닭의 갈래. */
    public enum Reason {
        /** 서명을 요구하는 설치인데 서명 파일이 없다. */
        UNSIGNED,
        /** 서명 파일 둘 가운데 하나만 있다, 서명 파일이나 Pack 폴더를 읽지 못한다, 서명 파일이 너무 크다. */
        INCOMPLETE,
        /** 서명한 Pack 인데 설치 설정에 공개 열쇠가 없다. */
        NO_TRUSTED_KEY,
        /** 서명이 파일의 목록과 맞지 않는다 (믿는 열쇠 어느 것으로도). */
        SIGNATURE_MISMATCH,
        /** 서명은 맞는데 파일의 목록을 읽을 수 없다. */
        MANIFEST_INVALID,
        /** 폴더의 파일이 목록과 다르다 (고쳤다, 더했다, 뺐다). */
        CONTENT_MISMATCH
    }

    private final Reason reason;

    public PackSignatureRejectedException(String packDirectory, Reason reason, List<PackProblem> problems) {
        super(packDirectory, problems);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
