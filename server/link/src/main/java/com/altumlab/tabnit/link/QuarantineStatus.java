package com.altumlab.tabnit.link;

/** 격리된 행의 상태 (D5 5절 quarantined_row). */
public enum QuarantineStatus {

    /** 판정을 기다린다. */
    PENDING,

    /** 승인해 넣었다. */
    APPROVED,

    /** 반려했다: 넣지 않는다. */
    REJECTED,

    /**
     * 판정하기 전에 그 입력 자료의 뒤의 투입이 그 행을 다시 판단해 닫혔다: 전체 판은 모든 행을, 변경 묶음은 담긴 행을 다시
     * 판단한다 (판이 되지 않은 변경 묶음도 닫는다. 건너뛴 행의 것은 닫지 않는다).
     */
    SUPERSEDED,
    /** 남긴 판정 (승인)으로 사람을 기다리지 않고 그 판에 넣었다 (카드 C-29). 어느 판정에서 왔는지가 함께 남는다. */
    AUTO_APPROVED,
    /** 남긴 판정 (반려)으로 사람을 기다리지 않고 넣지 않았다 (카드 C-29). */
    AUTO_REJECTED
}
