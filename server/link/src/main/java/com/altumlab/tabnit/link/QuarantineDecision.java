package com.altumlab.tabnit.link;

/**
 * 격리된 행을 판정한 결과.
 *
 * @param row 판정한 뒤의 그 행
 * @param ingest 승인한 행을 변경 묶음으로 넣은 결과. 반려했으면 null
 */
public record QuarantineDecision(QuarantinedRowRecord row, IngestResult ingest) {
}
