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
 * @param scheduledBy 누가 예약했는가. 예약하지 않았으면 null
 */
public record Source(String id, SourceDefinition definition, boolean enabled, int version, Instant createdAt,
        Integer scheduleMinutes, String scheduledBy) {

    /** 예약의 간격으로 받는 가장 큰 값: 한 해. */
    public static final int SCHEDULE_MINUTES_MAX = 525_600;

    /** 예약하지 않은 소스. */
    public Source(String id, SourceDefinition definition, boolean enabled, int version, Instant createdAt) {
        this(id, definition, enabled, version, createdAt, null, null);
    }

    /**
     * 어디에서 읽어 어디에 넣는 소스인가를 한 줄로 적은 것: Pack, 입력 자료, 종류, 붙는 곳, 표나 주소, 차례를 정하는 열.
     * 이름, 로그인할 이름, 비밀 값의 이름, 쓰는지, 예약은 들지 않는다. 마지막으로 읽은 표가 지금의 소스의 것인지 견주는 데
     * 쓴다: 이것이 달라지면 앞의 표와 견줄 수 없다.
     */
    public String target() {
        SourceDefinition d = this.definition;
        // 칸마다 길이를 앞에 적는다: 값에 구분하는 글자가 있어도 다른 소스와 같은 줄이 되지 않는다.
        StringBuilder target = new StringBuilder();
        for (String part : new String[] { d.packId(), d.inputSourceId(), d.kind() == null ? null : d.kind().name(),
                d.databaseKind() == null ? null : d.databaseKind().name(), d.host(), d.port() == null ? null : d.port().toString(),
                d.database(), d.table(), d.url(), String.join(",", d.orderColumns()) }) {
            target.append(part == null ? "-" : part.length() + ":" + part).append('|');
        }
        return target.toString();
    }
}
