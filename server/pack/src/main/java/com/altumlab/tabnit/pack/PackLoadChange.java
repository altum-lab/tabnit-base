package com.altumlab.tabnit.pack;

/**
 * 적재 하나에서 바뀐 것 한 줄 (D2 AD-458).
 *
 * @param position 그 적재 안에서의 차례. 1 부터. 종류의 차례, 항목의 이름의 글자 코드 순, 항목 안의 값의 차례다
 * @param name 항목의 이름 (유형의 이름, 규칙 번호, 입력 자료의 식별자 따위). 언어별 이름표는 "이름@언어", 배정 표의 줄은
 *        "역할" 또는 "역할 / 범위 값"이다
 * @param field 바뀐 값의 이름. 정의의 값의 이름 그대로다 (안쪽의 값은 "conditions[1].operator" 처럼 적는다).
 *        더하거나 뺀 항목이면 null
 * @param before 앞의 값. 바뀐 값이면 그 값 (없었으면 null), 뺀 항목이면 그 항목의 값을 모은 한 줄, 더한 항목이면 null
 * @param after 뒤의 값. 바뀐 값이면 그 값 (없어졌으면 null), 더한 항목이면 그 항목의 값을 모은 한 줄, 뺀 항목이면 null
 */
public record PackLoadChange(int position, PackItemKind kind, String name, Kind change, String field, String before,
        String after) {

    public enum Kind {
        ADDED, REMOVED, CHANGED
    }
}
