package com.altumlab.tabnit.link;

/** 격리된 행의 상태 (D5 5절 quarantined_row). */
public enum QuarantineStatus {

    /** 판정을 기다린다. */
    PENDING,

    /** 승인해 넣었다. */
    APPROVED,

    /** 반려했다: 넣지 않는다. */
    REJECTED,

    /** 판정하기 전에 그 입력 자료에 새 판이 들어와 닫혔다: 새 판이 그 행을 다시 판단했다. */
    SUPERSEDED
}
