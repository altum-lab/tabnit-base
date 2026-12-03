package com.altumlab.tabnit.link;

import java.util.List;

/**
 * 매핑 실행의 결과 (보드 C-03).
 *
 * @param items 받아들인 항목. 항목의 키의 글자 코드 순이다
 * @param notices 알림. 행 번호, 종류, 코드, 내용 순이다 (D2 AD-153)
 * @param changes 앞 판과 비교해 바뀐 항목. 항목의 키의 글자 코드 순이다. 첫 판이면 비어 있다 (D2 AD-148)
 * @param quarantined 점수가 기준에 못 미쳐 넣지 않은 행. 행 번호 순이다. 기준이 없는 입력 자료에서는 비어 있다 (카드 C-22)
 */
public record MappingOutcome(List<IngestedItem> items, List<IngestNotice> notices, List<ItemChange> changes,
        List<QuarantinedRow> quarantined) {

    public MappingOutcome {
        items = List.copyOf(items);
        notices = List.copyOf(notices);
        changes = List.copyOf(changes);
        quarantined = List.copyOf(quarantined);
    }

    /** 격리한 행이 없는 결과. */
    public MappingOutcome(List<IngestedItem> items, List<IngestNotice> notices, List<ItemChange> changes) {
        this(items, notices, changes, List.of());
    }
}
