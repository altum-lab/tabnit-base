package com.altumlab.tabnit.link;

/**
 * 값을 읽지 못한 칸 (D2 AD-375). 엑셀과 JSON 에 있다.
 *
 * @param code 이유의 코드. `FORMULA_WITHOUT_RESULT` (수식 칸에 저장된 계산 결과가 없음), `CELL_ERROR` (칸이 오류 값임),
 *        `NESTED_VALUE` (JSON 의 값의 자리에 객체나 목록이 있음, D2 AD-482), `NUMBER_TOO_LONG` (JSON 의 수가 풀어 적으면
 *        64자를 넘음)
 * @param detail 이유에 딸린 값. 오류 값이면 그 오류의 표기(#N/A)다. 없으면 null
 */
record UnreadableCell(String code, String detail) {
}
