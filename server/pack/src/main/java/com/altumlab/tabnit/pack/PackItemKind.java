package com.altumlab.tabnit.pack;

/** Pack 의 정의를 이루는 항목의 종류 (D2 AD-458). 적재 이력에서 바뀐 것을 이 차례로 보인다. */
public enum PackItemKind {
    /** Pack 자신의 정보 (이름표, 최대 깊이의 기본값). */
    PACK,
    ENTITY_TYPE,
    RELATION_TYPE,
    ATTRIBUTE,
    /** 언어별 이름표. */
    LOCALIZED_LABEL,
    /** 제약 파일의 글. */
    CONSTRAINTS,
    MAPPING,
    RULE,
    /** 결정표 (D2 AD-568). */
    DECISION_TABLE,
    /** 담당자 배정 표의 줄. */
    ASSIGNMENT
}
