package com.altumlab.tabnit.link;

/**
 * 읽다가 건너뛴 행 하나. 문구가 아니라 이유의 코드와 값으로 남긴다 (D2 AD-153).
 *
 * @param rowNo 행 번호
 * @param code 이유의 코드. `CELL_COUNT_MISMATCH` (칸 수가 열 이름의 수와 다름), `TEXT_AFTER_QUOTE` (닫는 큰따옴표 뒤에
 *        글자가 이어짐), `INVALID_CHARACTER` (저장소가 받지 않는 글자가 듦). JSON 에서는 `NOT_AN_OBJECT` (목록의 그 항목이
 *        객체가 아님), `DUPLICATE_NAME` (객체에 같은 이름이 두 번 나옴), `BLANK_NAME` (이름이 빔)
 * @param detail 이유에 딸린 값. 칸 수가 다르면 그 행의 칸 수, 이름이 겹치면 그 이름이다. 없으면 null
 */
record SkippedRow(int rowNo, String code, String detail) {
}
