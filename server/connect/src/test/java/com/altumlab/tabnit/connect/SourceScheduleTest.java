package com.altumlab.tabnit.connect;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

/**
 * 달력의 예약의 때 (D2 AD-561). 저장소 없이 본다. 시계를 앞뒤로 옮기는 시간대의 경계는 카드 T-13 에서 더했다: 돌려주는
 * 때는 언제나 지금이거나 그 앞이어야 한다 (뒤의 때를 주면 그 소스가 주기마다 다시 돈다).
 */
class SourceScheduleTest {

    /** 시계를 옮기는 시간대. 2026-03-08 02:00 에 03:00 으로 건너뛰고, 2026-11-01 02:00 에 01:00 으로 돌아간다. */
    private static final ZoneId MOVING = ZoneId.of("America/New_York");

    private static final ZoneId FIXED = ZoneId.of("Asia/Seoul");

    @Test
    void 매시의_예약은_그_시의_분이_지났으면_그때를_아직이면_한_시간_앞을_준다() {
        SourceSchedule schedule = SourceSchedule.hourly(30);
        assertThat(schedule.latestAtOrBefore(Instant.parse("2026-06-01T03:45:00Z"), FIXED)).isEqualTo(Instant.parse("2026-06-01T03:30:00Z"));
        assertThat(schedule.latestAtOrBefore(Instant.parse("2026-06-01T03:30:00Z"), FIXED)).isEqualTo(Instant.parse("2026-06-01T03:30:00Z"));
        assertThat(schedule.latestAtOrBefore(Instant.parse("2026-06-01T03:10:00Z"), FIXED)).isEqualTo(Instant.parse("2026-06-01T02:30:00Z"));
    }

    @Test
    void 시계를_앞으로_옮겨_없는_때의_바로_뒤에도_지금보다_뒤의_때를_주지_않는다() {
        SourceSchedule schedule = SourceSchedule.hourly(30);
        // 그 날의 03:10 (07:10Z). 02:30 은 없는 때다: 앞의 있는 때는 01:30 (06:30Z)이다.
        Instant now = Instant.parse("2026-03-08T07:10:00Z");
        Instant at = schedule.latestAtOrBefore(now, MOVING);
        assertThat(at).isBeforeOrEqualTo(now).isEqualTo(Instant.parse("2026-03-08T06:30:00Z"));
        // 건너뛴 시간의 앞뒤로 한 분씩 훑어도 뒤의 때가 나오지 않고, 때가 뒤로 가지 않는다.
        Instant previous = Instant.MIN;
        for (Instant tick = Instant.parse("2026-03-08T05:00:00Z"); tick.isBefore(Instant.parse("2026-03-08T10:00:00Z")); tick = tick.plusSeconds(60)) {
            Instant found = schedule.latestAtOrBefore(tick, MOVING);
            assertThat(found).as("지금 " + tick).isBeforeOrEqualTo(tick).isAfterOrEqualTo(previous);
            previous = found;
        }
    }

    @Test
    void 매일과_매주의_예약도_시계를_옮기는_날에_지금보다_뒤의_때를_주지_않는다() {
        for (SourceSchedule schedule : new SourceSchedule[] { SourceSchedule.daily(2, 30), SourceSchedule.weekly(7, 2, 30) }) {
            for (Instant tick = Instant.parse("2026-03-07T00:00:00Z"); tick.isBefore(Instant.parse("2026-03-10T00:00:00Z")); tick = tick.plusSeconds(600)) {
                assertThat(schedule.latestAtOrBefore(tick, MOVING)).as(schedule + " 지금 " + tick).isBeforeOrEqualTo(tick);
            }
            for (Instant tick = Instant.parse("2026-10-31T00:00:00Z"); tick.isBefore(Instant.parse("2026-11-03T00:00:00Z")); tick = tick.plusSeconds(600)) {
                assertThat(schedule.latestAtOrBefore(tick, MOVING)).as(schedule + " 지금 " + tick).isBeforeOrEqualTo(tick);
            }
        }
    }
}
