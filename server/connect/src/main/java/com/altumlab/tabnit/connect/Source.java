package com.altumlab.tabnit.connect;

import java.time.Instant;

/**
 * 등록된 소스 (D5 "소스").
 *
 * @param id 소스의 식별자
 * @param enabled 쓰는가. 소스는 지우지 않는다: 쓰지 않는 것은 거짓으로 둔다
 * @param version 고친 횟수. 고칠 때 요청이 본 값과 다르면 거부한다
 * @param createdAt 등록한 때. 부르는 쪽이 준 값이다
 * @param scheduleMinutes 몇 분마다 수집하는가 (카드 C-26, D2 AD-499). 예약하지 않았으면 null
 */
public record Source(String id, SourceDefinition definition, boolean enabled, int version, Instant createdAt,
        Integer scheduleMinutes) {

    /** 예약의 간격으로 받는 가장 큰 값: 한 해. */
    public static final int SCHEDULE_MINUTES_MAX = 525_600;

    /** 예약하지 않은 소스. */
    public Source(String id, SourceDefinition definition, boolean enabled, int version, Instant createdAt) {
        this(id, definition, enabled, version, createdAt, null);
    }
}
