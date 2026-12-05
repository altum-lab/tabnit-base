-- C-36: 수집의 예약에 매시, 매일, 매주를 더한다 (D2 AD-561, D5 "소스").
--
-- 지금까지의 예약은 "몇 분마다" (간격) 하나였다. 달력의 때로 돌리는 예약 셋을 더한다: 매시 (몇 분에), 매일 (몇 시 몇 분에),
-- 매주 (무슨 요일 몇 시 몇 분에). 때는 설치의 시간대의 것이다.
-- 이미 있는 예약은 간격의 예약이다: 종류를 INTERVAL 로 적는다. 간격은 앞과 같게 돈다.

alter table connect_source
    -- 예약의 종류. 없으면 예약하지 않는다.
    add column schedule_kind    text collate "C",
    -- 매주: 무슨 요일인가. 1 (월) 에서 7 (일).
    add column schedule_weekday integer,
    -- 매일, 매주: 몇 시인가. 0 에서 23.
    add column schedule_hour    integer,
    -- 매시, 매일, 매주: 몇 분인가. 0 에서 59.
    add column schedule_minute  integer,
    -- 예약한 때. 달력의 예약은 이 뒤의 때부터 돈다 (예약하기 전에 지나간 때로는 돌리지 않는다). 간격의 예약에는 없을 수 있다.
    add column scheduled_at     timestamptz;

update connect_source set schedule_kind = 'INTERVAL' where schedule_minutes is not null;

alter table connect_source
    drop constraint connect_source_scheduled_by_ck,
    add constraint connect_source_scheduled_by_ck
        check ((schedule_kind is null) = (scheduled_by is null) and (scheduled_by is null or scheduled_by <> '')),
    add constraint connect_source_schedule_kind_ck check (
        (schedule_kind is null and schedule_minutes is null and schedule_weekday is null and schedule_hour is null
            and schedule_minute is null and scheduled_at is null)
        or (schedule_kind = 'INTERVAL' and schedule_minutes is not null and schedule_weekday is null
            and schedule_hour is null and schedule_minute is null)
        or (schedule_kind = 'HOURLY' and schedule_minutes is null and schedule_weekday is null and schedule_hour is null
            and schedule_minute between 0 and 59 and scheduled_at is not null)
        or (schedule_kind = 'DAILY' and schedule_minutes is null and schedule_weekday is null
            and schedule_hour between 0 and 23 and schedule_minute between 0 and 59 and scheduled_at is not null)
        or (schedule_kind = 'WEEKLY' and schedule_minutes is null and schedule_weekday between 1 and 7
            and schedule_hour between 0 and 23 and schedule_minute between 0 and 59 and scheduled_at is not null));
