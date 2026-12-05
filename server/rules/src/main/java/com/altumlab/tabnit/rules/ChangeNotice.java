package com.altumlab.tabnit.rules;

import java.time.LocalDate;
import java.util.Objects;

/**
 * 변동이 감지된 판 하나 (D2 AD-560): 판마다 알림 하나를 만드는 데 쓴다. 값은 부르는 쪽이 준다: 이 모듈은 판을 읽지 않는다.
 *
 * @param packId 그 판의 Pack
 * @param inputSourceId 그 판의 입력 자료
 * @param editionId 그 판의 식별자
 * @param editionNo 그 입력 자료의 몇 번째 판인가. 1 이상
 * @param effectiveDate 그 판의 적용일
 * @param added 추가된 항목의 변동의 수. 0 이상
 * @param changed 변경된 항목의 변동의 수. 0 이상
 * @param removed 삭제된 항목의 변동의 수. 0 이상
 * @param actor 그 판을 넣은 사람. 사람이 넣은 것이 아니면 (예약 수집) null
 */
public record ChangeNotice(String packId, String inputSourceId, String editionId, int editionNo, LocalDate effectiveDate,
        int added, int changed, int removed, String actor) {

    public ChangeNotice {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(inputSourceId, "입력 자료의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(editionId, "판의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(effectiveDate, "적용일은 반드시 있어야 합니다");
        if (editionNo < 1) {
            throw new IllegalArgumentException("판의 번호는 1 이상이어야 합니다. 받은 값: " + editionNo + ".");
        }
        if (added < 0 || changed < 0 || removed < 0) {
            throw new IllegalArgumentException("변동의 수는 0 이상이어야 합니다.");
        }
    }

    /** 변동의 수의 합. */
    public int total() {
        return added + changed + removed;
    }
}
