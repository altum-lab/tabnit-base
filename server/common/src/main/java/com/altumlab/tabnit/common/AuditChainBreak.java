package com.altumlab.tabnit.common;

/** 감사 기록의 해시 체인이 어긋난 까닭 (D5 7절, D2 AD-445). */
public enum AuditChainBreak {

    /** 이 줄이 적어 둔 앞 줄의 해시가 실제 앞 줄의 해시와 다르다: 앞의 줄이 지워졌거나 줄이 끼어들었다. */
    PREVIOUS_MISMATCH,

    /** 이 줄의 내용으로 다시 계산한 해시가 적어 둔 해시와 다르다: 이 줄의 내용이나 해시가 고쳐졌다. */
    CONTENT_MISMATCH,
    /** 이 줄은 열쇠로 서명한 줄인데 이 설치에 감사 기록의 열쇠가 없다: 맞는지 볼 수 없다 (D2 AD-575). */
    KEY_MISSING,
    /** 열쇠로 서명한 줄 뒤에 서명하지 않은 줄이 있다: 열쇠 없이 줄을 이어 붙였다 (D2 AD-575). */
    UNSIGNED_AFTER_SIGNED
}
