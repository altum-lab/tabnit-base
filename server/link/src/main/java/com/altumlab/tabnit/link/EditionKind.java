package com.altumlab.tabnit.link;

/**
 * 판의 종류 (D3 6절 "변경 묶음", D5 5절 edition, D2 AD-467, AD-489).
 *
 * <p>둘 다 판이다: 같은 입력 자료의 판 번호를 잇고, 출처와 원본 보관과 변동 이벤트가 같다. 다른 것은 "담기지 않은 행"의
 * 뜻이다.
 */
public enum EditionKind {

    /** 전체 판: 입력 자료의 모든 행을 담는다. 앞 판에 있고 이 판에 없는 행은 삭제다. */
    FULL,

    /**
     * 변경 묶음: 일부만 담는다. 담긴 행만 넣거나 고치고, 지운다고 적은 행만 지운다. 담기지 않은 행은 앞 판의 것이
     * 그대로 이어진다.
     */
    PARTIAL;

    /** 변경 묶음의 파일에서 행마다 무엇을 하는지 적는 예약 열의 이름 (D6 7절 "변경 묶음"). 전체 판은 이 열을 읽지 않는다. */
    public static final String CHANGE_COLUMN = com.altumlab.tabnit.pack.MappingDefinition.CHANGE_COLUMN;

    /** 예약 열의 값: 넣거나 고친다. 빈 칸도 같은 뜻이다. */
    static final String UPSERT = "UPSERT";

    /** 예약 열의 값: 지운다. 그 행은 키 열만 읽는다. */
    static final String REMOVE = "REMOVE";
}
