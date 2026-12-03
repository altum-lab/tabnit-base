package com.altumlab.tabnit.connect;

import java.time.Instant;

/**
 * 수집 하나의 기록 (카드 C-26, D5 "수집의 이력", D2 AD-499).
 *
 * @param sourceId 소스의 식별자
 * @param seq 그 소스의 수집의 차례. 1 부터
 * @param trigger 예약이 돌렸는가, 사람이 돌렸는가
 * @param startedAt 수집을 시작한 때. 부르는 쪽이 준 값이다
 * @param mode 전체 판으로 넣었는가, 바뀐 행만 변경 묶음으로 넣었는가. 읽기 전에 끝난 수집이면 null
 * @param rowCount 읽은 행의 수. 표를 읽지 못했거나 REST API 의 소스면 null
 * @param incrementCount 변경 묶음에 담은 행의 수 (증분 건수). 전체 판으로 넣었으면 null
 * @param changeCount 그 수집으로 생긴 변동의 수. 판을 넣지 못했으면 null
 * @param deferredCount 바뀌었으나 그 날 이미 넣은 행이라 다음 날로 미룬 행의 수. 변경 묶음으로 넣은 수집에만 있다
 * @param editionId 생긴 판. 판이 생기지 않았으면 null
 * @param reasonCode 받아들여지지 않았거나 실패한 까닭의 코드. 없으면 null
 * @param actor 누가 돌렸는가
 */
public record CollectionRun(String sourceId, int seq, Trigger trigger, Instant startedAt, Outcome outcome, Mode mode,
        Integer rowCount, Integer incrementCount, Integer changeCount, Integer deferredCount, String editionId, String reasonCode,
        String actor) {

    /** 누가 돌렸는가. */
    public enum Trigger {
        SCHEDULED, MANUAL
    }

    /** 수집의 결과. */
    public enum Outcome {
        /** 판이 생겼다. */
        ACCEPTED,
        /** 바뀐 것이 없어 판이 생기지 않았다. */
        UNCHANGED,
        /** 읽어 온 것을 판으로 받아들이지 않았다. */
        REJECTED,
        /** 읽어 오지 못했다 (붙지 못했다, 한도를 넘었다, Pack 이나 입력 자료가 없다). */
        FAILED,
        /** 그 소스의 다른 수집이 돌고 있어 돌지 않았다. */
        SKIPPED
    }

    /** 어떻게 넣었는가. */
    public enum Mode {
        FULL, INCREMENT
    }
}
