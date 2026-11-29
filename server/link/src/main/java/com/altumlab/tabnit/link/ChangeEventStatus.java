package com.altumlab.tabnit.link;

/** 변동 이벤트의 상태 (D5 5절 change_event, D2 AD-154). */
public enum ChangeEventStatus {
    /** 뒤 단계(영향 범위 계산, 규칙 실행)를 아직 하지 않았다. */
    PENDING,
    /** 뒤 단계를 마쳤다. */
    PROCESSED,
    /** 뒤 단계가 실패했다. 다시 실행할 수 있다. */
    FAILED,
    /**
     * 철회됐다 (D2 AD-460): 잘못 들어온 변동이다. 뒤 단계를 하지 않고 다시 처리할 것에도 들지 않는다. 되돌리면 철회하기
     * 전의 상태로 돌아간다.
     */
    WITHDRAWN
}
