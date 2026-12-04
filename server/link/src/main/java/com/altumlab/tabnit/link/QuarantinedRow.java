package com.altumlab.tabnit.link;

import java.math.BigDecimal;
import java.util.List;

/**
 * 격리할 행 하나: 점수가 그 입력 자료의 기준에 못 미쳐 넣지 않은 행이다 (카드 C-22, D3 6절 "품질 게이트", D2 AD-496).
 *
 * @param rowNo 그 파일에서의 행 번호
 * @param itemKey 항목의 키
 * @param score 점수. 0 ~ 1, 소수 둘째 자리
 * @param threshold 그 입력 자료의 기준
 * @param failedAttributes 제약을 어긴 속성의 이름. 글자 코드 순이다
 * @param status 판정을 기다리는가 ({@link QuarantineStatus#PENDING}), 남긴 판정으로 자동으로 처리했는가
 *        ({@link QuarantineStatus#AUTO_APPROVED} 그 판에 넣었다, {@link QuarantineStatus#AUTO_REJECTED} 넣지 않았다. 카드 C-29)
 * @param ruleId 자동으로 처리했을 때 그 남긴 판정의 번호. 아니면 null
 */
public record QuarantinedRow(int rowNo, String itemKey, BigDecimal score, BigDecimal threshold, List<String> failedAttributes,
        QuarantineStatus status, Long ruleId) {

    public QuarantinedRow {
        failedAttributes = List.copyOf(failedAttributes);
        if (status != QuarantineStatus.PENDING && status != QuarantineStatus.AUTO_APPROVED
                && status != QuarantineStatus.AUTO_REJECTED) {
            throw new IllegalArgumentException("판을 넣을 때의 격리된 행의 상태는 기다림, 자동 승인, 자동 반려 가운데 하나입니다: " + status);
        }
        if ((status == QuarantineStatus.PENDING) != (ruleId == null)) {
            throw new IllegalArgumentException("자동으로 처리한 행에만 남긴 판정의 번호가 있습니다: " + status + ", " + ruleId);
        }
    }

    /** 판정을 기다리는 행. */
    public QuarantinedRow(int rowNo, String itemKey, BigDecimal score, BigDecimal threshold, List<String> failedAttributes) {
        this(rowNo, itemKey, score, threshold, failedAttributes, QuarantineStatus.PENDING, null);
    }
}
