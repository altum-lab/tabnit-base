package com.altumlab.tabnit.link;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 읽지 못한 행 하나 (카드 C-37, D2 AD-562): 판에 담겨 왔지만 읽지 못해 건너뛴 행. 넣을 수 있는 행이 아니다: 승인은 없다.
 *
 * @param id 판의 식별자에 행 번호를 이은 것 (격리된 행의 식별자와 같은 모양)
 * @param editionId 그 행이 담겨 온 판
 * @param editionNo 그 판의 번호
 * @param effectiveDate 그 판의 적용일
 * @param rowNo 행 번호
 * @param reasons 읽지 못한 까닭. 그 판의 알림 (SKIPPED_ROW) 그대로이고 매겨진 차례다. 하나 이상이다
 * @param status 지금의 상태
 * @param acknowledgedBy 확인한 사람. 확인하지 않았으면 null
 * @param acknowledgedAt 확인한 때. 확인하지 않았으면 null
 * @param note 확인할 때 적은 사유. 없으면 null
 * @param closedByEditionId 이 행을 닫은 판 ({@link Status#SUPERSEDED} 일 때): 같은 입력 자료의 바로 뒤의 전체 판. 그 밖에는 null
 */
public record UnreadableRow(String id, String packId, String inputSourceId, String editionId, int editionNo,
        LocalDate effectiveDate, int rowNo, List<IngestNotice> reasons, Status status, String acknowledgedBy,
        Instant acknowledgedAt, String note, String closedByEditionId) {

    public UnreadableRow {
        reasons = List.copyOf(reasons);
    }

    /** 읽지 못한 행의 상태. 저장하지 않고 읽을 때 정한다: 확인한 기록이 있는가, 뒤의 전체 판이 있는가. */
    public enum Status {
        /** 확인을 기다린다. */
        PENDING,
        /** 사람이 확인해 닫았다. 뒤에 새 판이 들어와도 그대로다. */
        ACKNOWLEDGED,
        /** 확인하기 전에 같은 입력 자료에 뒤의 전체 판이 들어와 닫혔다: 그 판이 모든 행을 다시 판단했다. */
        SUPERSEDED
    }
}
