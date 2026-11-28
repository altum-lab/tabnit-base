package com.altumlab.tabnit.common;

/** 감사 기록의 해시 체인이 어긋난 까닭 (D5 7절, D2 AD-445). */
public enum AuditChainBreak {

    /** 이 줄이 적어 둔 앞 줄의 해시가 실제 앞 줄의 해시와 다르다: 앞의 줄이 지워졌거나 줄이 끼어들었다. */
    PREVIOUS_MISMATCH,

    /** 이 줄의 내용으로 다시 계산한 해시가 적어 둔 해시와 다르다: 이 줄의 내용이나 해시가 고쳐졌다. */
    CONTENT_MISMATCH
}
