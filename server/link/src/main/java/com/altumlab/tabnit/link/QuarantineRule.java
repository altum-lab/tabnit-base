package com.altumlab.tabnit.link;

import java.time.Instant;

/**
 * 남긴 판정 하나 (카드 C-29, D3 6절 "품질 게이트", D5 2절 quarantine_rule).
 *
 * <p>그 입력 자료에서 그 키의 행이 판정했을 때와 같은 칸의 값으로 다시 오면, 사람을 기다리지 않고 승인하거나 반려한다.
 *
 * @param id 번호
 * @param decision {@link QuarantineStatus#APPROVED} 또는 {@link QuarantineStatus#REJECTED}
 * @param sourceRowId 이 판정을 남길 때 사람이 판정한 격리된 행
 * @param createdBy 남긴 사람
 * @param createdAt 남긴 때
 * @param active 켜져 있는가. 끈 것은 적용하지 않는다
 * @param disabledBy 끈 사람. 켜져 있으면 null
 * @param disabledAt 끈 때. 켜져 있으면 null
 * @param appliedCount 이 판정으로 자동으로 처리한 행의 수
 */
public record QuarantineRule(long id, String packId, String inputSourceId, String itemKey, QuarantineStatus decision,
        String sourceRowId, String createdBy, Instant createdAt, boolean active, String disabledBy, Instant disabledAt,
        int appliedCount) {
}
