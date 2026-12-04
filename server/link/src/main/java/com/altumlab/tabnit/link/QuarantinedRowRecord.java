package com.altumlab.tabnit.link;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 저장된 격리된 행 하나 (D5 5절 quarantined_row).
 *
 * @param id 식별자
 * @param editionId 이 행이 담겨 온 판
 * @param editionNo 그 판의 번호
 * @param effectiveDate 그 판의 적용일. 승인하면 이 날짜로 들어간다 (그 뒤에 더 늦은 적용일의 변경 묶음이 들어와 있으면
 *        그 마지막 판의 적용일로 들어간다)
 * @param rowNo 그 파일에서의 행 번호
 * @param failedAttributes 제약을 어긴 속성의 이름. 글자 코드 순이다
 * @param cells 그 행의 칸. 파일의 열의 차례 그대로다
 * @param decidedBy 판정한 사람. 판정하지 않았으면 null
 * @param decidedAt 판정한 때. 판정하지 않았으면 null
 * @param note 판정의 사유. 없으면 null
 * @param releasedEditionId 승인해 넣은 변경 묶음의 판. 승인했지만 바뀌는 것이 없었거나 승인하지 않았으면 null
 * @param closedByEditionId 이 격리를 닫은 판 (새 판이 들어와 닫혔을 때). 아니면 null
 * @param ruleId 자동으로 처리한 행이면 그 남긴 판정의 번호 (카드 C-29). 아니면 null
 */
public record QuarantinedRowRecord(String id, String packId, String inputSourceId, String editionId, int editionNo,
        LocalDate effectiveDate, int rowNo, String itemKey, BigDecimal score, BigDecimal threshold,
        List<String> failedAttributes, List<Cell> cells, QuarantineStatus status, String decidedBy, Instant decidedAt,
        String note, String releasedEditionId, String closedByEditionId, Long ruleId) {

    public QuarantinedRowRecord {
        failedAttributes = List.copyOf(failedAttributes);
        cells = List.copyOf(cells);
    }

    /**
     * 칸 하나.
     *
     * @param column 열의 이름
     * @param value 읽은 값. 빈 칸은 빈 글자
     */
    public record Cell(String column, String value) {
    }
}
