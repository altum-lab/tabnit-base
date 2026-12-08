package com.altumlab.tabnit.connect;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;

/**
 * 수집의 예약 하나 (카드 C-26, C-36, D2 AD-499, AD-561): 몇 분마다 (간격), 또는 달력의 때 (매시, 매일, 매주).
 *
 * <p>달력의 때는 설치의 시간대의 것이다. 시간대는 부르는 쪽이 준다.
 *
 * @param kind 예약의 종류
 * @param minutes 간격: 몇 분마다. 그 밖에는 null
 * @param weekday 매주: 무슨 요일인가. 1 (월) 에서 7 (일). 그 밖에는 null
 * @param hour 매일, 매주: 몇 시인가. 0 에서 23. 그 밖에는 null
 * @param minute 매시, 매일, 매주: 몇 분인가. 0 에서 59. 간격이면 null
 */
public record SourceSchedule(Kind kind, Integer minutes, Integer weekday, Integer hour, Integer minute) {

    /** 예약의 종류. */
    public enum Kind {
        /** 몇 분마다. 예약이 돌린 마지막 수집의 때에서 센다. */
        INTERVAL,
        /** 매시 그 분에. */
        HOURLY,
        /** 매일 그 시 그 분에. */
        DAILY,
        /** 매주 그 요일 그 시 그 분에. */
        WEEKLY
    }

    public SourceSchedule {
        if (kind == null) {
            throw invalid("scheduleKind", "예약의 종류가 없습니다. INTERVAL (몇 분마다), HOURLY (매시), DAILY (매일), WEEKLY (매주)"
                    + " 가운데 하나를 넣으세요.");
        }
        boolean interval = kind == Kind.INTERVAL;
        if (interval && (minutes == null || minutes < 1 || minutes > Source.SCHEDULE_MINUTES_MAX)) {
            throw invalid("scheduleMinutes", "예약의 간격이 틀렸습니다. 몇 분마다 수집할지를 1 에서 " + Source.SCHEDULE_MINUTES_MAX
                    + " (한 해) 사이의 수로 넣거나, 예약하지 않으려면 비워 두세요.");
        }
        if (!interval && minutes != null) {
            throw invalid("scheduleMinutes", "매시, 매일, 매주의 예약에는 간격(몇 분마다)을 함께 넣을 수 없습니다. 간격을 빼고 다시 넣으세요.");
        }
        if (!interval && (minute == null || minute < 0 || minute > 59)) {
            throw invalid("scheduleMinute", "예약의 분이 틀렸습니다. 0 에서 59 사이의 수로 넣으세요.");
        }
        if (interval && minute != null) {
            throw invalid("scheduleMinute", "간격의 예약에는 분을 함께 넣을 수 없습니다. 분을 빼고 다시 넣으세요.");
        }
        boolean hasHour = kind == Kind.DAILY || kind == Kind.WEEKLY;
        if (hasHour && (hour == null || hour < 0 || hour > 23)) {
            throw invalid("scheduleHour", "예약의 시가 틀렸습니다. 0 에서 23 사이의 수로 넣으세요.");
        }
        if (!hasHour && hour != null) {
            throw invalid("scheduleHour", "이 종류의 예약에는 시를 넣을 수 없습니다. 시는 매일과 매주의 예약에만 넣습니다.");
        }
        if (kind == Kind.WEEKLY && (weekday == null || weekday < 1 || weekday > 7)) {
            throw invalid("scheduleWeekday", "예약의 요일이 틀렸습니다. 1 (월요일) 에서 7 (일요일) 사이의 수로 넣으세요.");
        }
        if (kind != Kind.WEEKLY && weekday != null) {
            throw invalid("scheduleWeekday", "이 종류의 예약에는 요일을 넣을 수 없습니다. 요일은 매주의 예약에만 넣습니다.");
        }
    }

    /** 몇 분마다. */
    public static SourceSchedule interval(int minutes) {
        return new SourceSchedule(Kind.INTERVAL, minutes, null, null, null);
    }

    /** 매시 그 분에. */
    public static SourceSchedule hourly(int minute) {
        return new SourceSchedule(Kind.HOURLY, null, null, null, minute);
    }

    /** 매일 그 시 그 분에. */
    public static SourceSchedule daily(int hour, int minute) {
        return new SourceSchedule(Kind.DAILY, null, null, hour, minute);
    }

    /** 매주 그 요일 (1 월 ~ 7 일) 그 시 그 분에. */
    public static SourceSchedule weekly(int weekday, int hour, int minute) {
        return new SourceSchedule(Kind.WEEKLY, null, weekday, hour, minute);
    }

    /**
     * 달력의 예약에서, 그 때이거나 그 앞의 가장 가까운 예약의 때.
     *
     * <p>시계를 앞뒤로 옮기는 시간대 (일광 절약 시간)에서 없는 때는 그 뒤의 있는 때로, 두 번 있는 때는 앞의 것으로 본다
     * ({@link ZonedDateTime#of} 의 규칙).
     *
     * @param now 지금. 부르는 쪽이 준다
     * @param zone 설치의 시간대
     * @throws IllegalStateException 간격의 예약일 때: 간격에는 달력의 때가 없다
     */
    public Instant latestAtOrBefore(Instant now, ZoneId zone) {
        ZonedDateTime local = now.atZone(zone);
        LocalDateTime candidate = switch (kind) {
            case INTERVAL -> throw new IllegalStateException("간격의 예약에는 달력의 때가 없습니다.");
            case HOURLY -> local.toLocalDateTime().truncatedTo(ChronoUnit.HOURS).withMinute(minute);
            case DAILY -> local.toLocalDate().atTime(hour, minute);
            case WEEKLY -> local.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.of(weekday))).atTime(hour, minute);
        };
        Instant at = candidate.atZone(zone).toInstant();
        if (!at.isAfter(now)) {
            return at;
        }
        LocalDateTime earlier = switch (kind) {
            case INTERVAL -> throw new IllegalStateException("간격의 예약에는 달력의 때가 없습니다.");
            case HOURLY -> candidate.minusHours(1);
            case DAILY -> candidate.minusDays(1);
            case WEEKLY -> candidate.minusWeeks(1);
        };
        Instant before = earlier.atZone(zone).toInstant();
        // 물린 때가 시계를 앞으로 옮겨 없는 때이면 그 뒤의 있는 때로 밀려 지금보다 뒤가 될 수 있다 (매시의 예약, 02:30 이
        // 없는 날의 03:10): 지금보다 뒤인 때를 돌려주면 그 소스가 주기마다 다시 돈다. 그때는 한 시간 앞의 때를 준다.
        while (before.isAfter(now)) {
            before = before.minus(1, ChronoUnit.HOURS);
        }
        return before;
    }

    private static SourceRejectedException invalid(String field, String message) {
        return new SourceRejectedException("INVALID_SOURCE", field, message);
    }
}
