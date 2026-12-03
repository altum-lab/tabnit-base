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
 */
public record QuarantinedRow(int rowNo, String itemKey, BigDecimal score, BigDecimal threshold, List<String> failedAttributes) {

    public QuarantinedRow {
        failedAttributes = List.copyOf(failedAttributes);
    }
}
