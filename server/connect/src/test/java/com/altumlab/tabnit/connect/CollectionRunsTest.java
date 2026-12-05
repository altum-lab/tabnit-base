package com.altumlab.tabnit.connect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * C-26 가운데 저장소의 일: 예약의 간격, 예약한 때가 된 소스, 수집의 이력, 마지막으로 읽어 넣은 표 (D5 "수집의 이력",
 * D2 AD-499).
 *
 * <p>Pack 과 무관한 일반 시험이다. 지금이 언제인지는 시험이 준다. 모든 이름과 주소는 지어낸 것이다.
 */
class CollectionRunsTest {

    private static final Instant AT = Instant.parse("2026-01-01T00:00:00Z");

    private final Sources sources = new Sources(ConnectTestDatabase.dataSource());

    private final CollectionRuns runs = new CollectionRuns(ConnectTestDatabase.dataSource());

    private static SourceDefinition database(String packId, String name) {
        return SourceDefinition.database(packId, name, DatabaseKind.POSTGRESQL, "db.example.invalid", 5432, "erp", "public.items",
                "reader", "ERP_DB", "items");
    }

    private static CollectionRun run(Source source, CollectionRun.Trigger trigger, Instant at, CollectionRun.Outcome outcome) {
        return new CollectionRun(source.id(), 0, trigger, at, outcome, null, null, null, null, null, null, null, "run-test");
    }

    /** 그 Pack 의 소스 가운데 그 때에 예약이 돌릴 것의 이름. 다른 시험의 소스는 보지 않는다. */
    private List<String> due(String packId, Instant now) {
        return this.sources.due(now).stream().filter(one -> one.definition().packId().equals(packId))
            .map(one -> one.definition().name()).toList();
    }

    @Test
    void 예약을_적고_고치고_지우며_누가_예약했는지가_남는다() {
        Source plain = this.sources.register(database("run-schedule", "plain"), AT);
        assertThat(plain.scheduleMinutes()).isNull();
        assertThat(plain.scheduledBy()).isNull();

        Source every = this.sources.schedule(plain.id(), 60, "run-data-manager", plain.version());
        assertThat(every.scheduleMinutes()).isEqualTo(60);
        assertThat(every.scheduledBy()).isEqualTo("run-data-manager");
        // 예약하면 버전이 오른다: 낡은 목록을 보고 소스를 고치려는 요청은 거부된다.
        assertThat(every.version()).isEqualTo(plain.version() + 1);
        assertThat(this.sources.find(plain.id())).contains(every);
        assertThatThrownBy(() -> this.sources.update(plain.id(), plain.definition(), true, plain.version()))
            .isInstanceOfSatisfying(SourceRejectedException.class, e -> assertThat(e.code()).isEqualTo("SOURCE_CHANGED"));

        // 고친다 (다른 사람이). 지운다: 누가 예약했는지도 지워진다.
        Source changed = this.sources.schedule(plain.id(), 1, "run-other", every.version());
        assertThat(changed.scheduleMinutes()).isEqualTo(1);
        assertThat(changed.scheduledBy()).isEqualTo("run-other");
        // 낡은 버전을 보고 한 예약은 받지 않는다 (D2 AD-503): 본 뒤에 소스가 달라졌다. 예약은 그대로다.
        for (int stale : new int[] { plain.version(), every.version(), changed.version() + 1 }) {
            assertThatThrownBy(() -> this.sources.schedule(plain.id(), 30, "run-late", stale))
                .isInstanceOfSatisfying(SourceRejectedException.class, e -> {
                    assertThat(e.code()).isEqualTo("SOURCE_CHANGED");
                    assertThat(e.field()).isEqualTo("version");
                });
            assertThatThrownBy(() -> this.sources.schedule(plain.id(), null, "run-late", stale))
                .isInstanceOfSatisfying(SourceRejectedException.class, e -> assertThat(e.code()).isEqualTo("SOURCE_CHANGED"));
        }
        assertThat(this.sources.find(plain.id())).contains(changed);
        Source cleared = this.sources.schedule(plain.id(), null, "run-other", changed.version());
        assertThat(cleared.scheduleMinutes()).isNull();
        assertThat(cleared.scheduledBy()).isNull();

        // 경계: 1분과 한 해는 받고, 그 밖은 받지 않는다. 누가 예약했는지가 없으면 받지 않는다. 없는 소스.
        assertThat(this.sources.schedule(plain.id(), Source.SCHEDULE_MINUTES_MAX, "run-data-manager", cleared.version()).scheduleMinutes())
            .isEqualTo(525_600);
        for (int bad : new int[] { 0, -1, Source.SCHEDULE_MINUTES_MAX + 1, Integer.MAX_VALUE, Integer.MIN_VALUE }) {
            assertThatThrownBy(() -> this.sources.schedule(plain.id(), bad, "run-data-manager", cleared.version() + 1))
                .isInstanceOfSatisfying(SourceRejectedException.class, e -> {
                    assertThat(e.code()).isEqualTo("INVALID_SOURCE");
                    assertThat(e.field()).isEqualTo("scheduleMinutes");
                });
        }
        for (String nobody : new String[] { null, "", "  " }) {
            assertThatThrownBy(() -> this.sources.schedule(plain.id(), 5, nobody, cleared.version() + 1)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> this.sources.schedule("999999999", 5, "run-data-manager", 0))
            .isInstanceOfSatisfying(SourceRejectedException.class, e -> assertThat(e.code()).isEqualTo("SOURCE_NOT_FOUND"));
        assertThat(this.sources.find(plain.id()).orElseThrow().scheduleMinutes()).isEqualTo(525_600);
    }

    @Test
    void 읽는_곳이나_넣는_곳을_고치면_예약이_지워지고_그_밖의_것을_고치면_그대로다() {
        Source source = scheduled(this.sources.register(database("run-target", "items"), AT), 60);

        // 소스의 이름을 고친다, 쓰지 않음으로 바꾼다: 예약은 그대로다.
        SourceDefinition renamed = SourceDefinition.database("run-target", "items-2", DatabaseKind.POSTGRESQL, "db.example.invalid",
                5432, "erp", "public.items", "reader", "ERP_DB", "items");
        Source kept = this.sources.update(source.id(), renamed, true, source.version());
        assertThat(kept.scheduleMinutes()).isEqualTo(60);
        assertThat(kept.scheduledBy()).isEqualTo("run-data-manager");
        assertThat(kept.target()).isEqualTo(source.target());
        Source off = this.sources.disable(source.id(), kept.version());
        assertThat(off.scheduleMinutes()).isEqualTo(60);
        assertThat(this.sources.update(source.id(), renamed, false, off.version()).scheduleMinutes()).isEqualTo(60);
        // 쓰지 않던 소스를 다시 쓰는 것으로 바꾼다: 예약이 지워진다 (멈춰 있던 예약을 다시 돌리려면 다시 예약한다).
        Source on = this.sources.update(source.id(), renamed, true, off.version() + 1);
        assertThat(on.scheduleMinutes()).isNull();
        assertThat(on.scheduledBy()).isNull();

        // 표, 호스트, 입력 자료, 차례를 정하는 열, 로그인할 이름, 비밀 값의 이름을 고친다: 하나만 달라도 예약이 지워진다
        // (로그인할 이름과 접속 키가 다르면 같은 표에서 다른 자료가 읽힐 수 있다).
        List<SourceDefinition> moved = List.of(
                SourceDefinition.database("run-target", "items-2", DatabaseKind.POSTGRESQL, "db.example.invalid", 5432, "erp",
                        "public.items", "other-reader", "ERP_DB", "items"),
                SourceDefinition.database("run-target", "items-2", DatabaseKind.POSTGRESQL, "db.example.invalid", 5432, "erp",
                        "public.items", "reader", "OTHER_DB", "items"),
                SourceDefinition.database("run-target", "items-2", DatabaseKind.POSTGRESQL, "db.example.invalid", 5432, "erp",
                        "public.items", null, null, "items"),
                SourceDefinition.database("run-target", "items-2", DatabaseKind.POSTGRESQL, "db.example.invalid", 5432, "erp",
                        "public.other", "reader", "ERP_DB", "items"),
                SourceDefinition.database("run-target", "items-2", DatabaseKind.POSTGRESQL, "db2.example.invalid", 5432, "erp",
                        "public.items", "reader", "ERP_DB", "items"),
                SourceDefinition.database("run-target", "items-2", DatabaseKind.POSTGRESQL, "db.example.invalid", 5432, "erp",
                        "public.items", "reader", "ERP_DB", "other-items"),
                renamed.withOrderColumns(List.of("code")));
        Source current = on;
        for (SourceDefinition definition : moved) {
            Source scheduled = scheduled(current, 60);
            assertThat(new Source(scheduled.id(), definition, true, 0, AT).target()).isNotEqualTo(scheduled.target());
            current = this.sources.update(current.id(), definition, true, scheduled.version());
            assertThat(current.scheduleMinutes()).as(definition.toString()).isNull();
            assertThat(current.scheduledBy()).isNull();
            // 되돌려 둔다.
            current = this.sources.update(current.id(), renamed, true, current.version());
        }
    }

    @Test
    void 예약한_때가_된_쓰는_소스만_돌릴_것이다() {
        String pack = "run-due";
        Source hourly = scheduled(this.sources.register(database(pack, "hourly"), AT), 60);
        Source minutely = scheduled(this.sources.register(database(pack, "minutely"), AT), 1);
        this.sources.register(database(pack, "no-schedule"), AT);
        Source off = scheduled(this.sources.register(database(pack, "off"), AT), 1);
        this.sources.disable(off.id(), off.version());

        // 예약이 돌린 수집이 아직 없으면 바로 돌릴 것이다. 식별자의 차례다. 두 번 물어도 같다.
        assertThat(due(pack, AT)).containsExactly("hourly", "minutely");
        assertThat(due(pack, AT)).containsExactly("hourly", "minutely");

        this.runs.record(run(hourly, CollectionRun.Trigger.SCHEDULED, AT, CollectionRun.Outcome.ACCEPTED));
        this.runs.record(run(minutely, CollectionRun.Trigger.SCHEDULED, AT, CollectionRun.Outcome.FAILED));
        // 간격이 다 차기 전에는 돌리지 않는다. 꼭 찬 때부터 돌린다 (실패한 수집도 다음 때를 미룬다).
        assertThat(due(pack, AT.plusSeconds(59))).isEmpty();
        assertThat(due(pack, AT.plusSeconds(60))).containsExactly("minutely");
        assertThat(due(pack, AT.plusSeconds(3599))).containsExactly("minutely");
        assertThat(due(pack, AT.plusSeconds(3600))).containsExactly("hourly", "minutely");

        // 다른 수집이 돌고 있어 건너뛴 것은 돈 것이 아니다: 간격을 쓰지 않는다.
        this.runs.record(run(hourly, CollectionRun.Trigger.SCHEDULED, AT.plusSeconds(3600), CollectionRun.Outcome.SKIPPED));
        assertThat(due(pack, AT.plusSeconds(3601))).contains("hourly");
        assertThat(this.sources.anyScheduled()).isTrue();
        // 사람이 돌린 수집은 예약의 때를 바꾸지 않는다.
        this.runs.record(run(hourly, CollectionRun.Trigger.MANUAL, AT.plusSeconds(3000), CollectionRun.Outcome.ACCEPTED));
        assertThat(due(pack, AT.plusSeconds(3600))).contains("hourly");
        // 놓친 때가 여럿이어도 한 번 돌면 그 때에서 다시 센다.
        Instant late = AT.plusSeconds(10 * 3600);
        assertThat(due(pack, late)).contains("hourly");
        this.runs.record(run(hourly, CollectionRun.Trigger.SCHEDULED, late, CollectionRun.Outcome.UNCHANGED));
        assertThat(due(pack, late.plusSeconds(3599))).doesNotContain("hourly");
        assertThat(due(pack, late.plusSeconds(3600))).contains("hourly");
    }

    // ── C-36: 매시, 매일, 매주의 예약 (D2 AD-561) ───────────────────────────

    private static final java.time.ZoneId SEOUL = java.time.ZoneId.of("Asia/Seoul");

    /** 서울의 그 날 그 때. 2026-01-05 는 월요일이다. */
    private static Instant seoul(String localDateTime) {
        return java.time.LocalDateTime.parse(localDateTime).atZone(SEOUL).toInstant();
    }

    private List<String> due(String packId, Instant now, java.time.ZoneId zone) {
        return this.sources.due(now, zone).stream().filter(one -> one.definition().packId().equals(packId))
            .map(one -> one.definition().name()).toList();
    }

    @Test
    void 매시_매일_매주의_예약을_적고_읽으며_틀린_값은_거부한다() {
        Source plain = this.sources.register(database("run-calendar-set", "items"), AT);
        Instant set = seoul("2026-01-05T10:00:00");

        Source hourly = this.sources.schedule(plain.id(), SourceSchedule.hourly(0), "run-data-manager", plain.version(), set);
        assertThat(hourly.schedule()).isEqualTo(SourceSchedule.hourly(0));
        // 간격의 예약이 아니다.
        assertThat(hourly.scheduleMinutes()).isNull();
        assertThat(hourly.scheduledBy()).isEqualTo("run-data-manager");
        Source daily = this.sources.schedule(plain.id(), SourceSchedule.daily(2, 0), "run-data-manager", hourly.version(), set);
        assertThat(daily.schedule()).isEqualTo(SourceSchedule.daily(2, 0));
        Source weekly = this.sources.schedule(plain.id(), SourceSchedule.weekly(1, 6, 0), "run-data-manager", daily.version(), set);
        assertThat(weekly.schedule()).isEqualTo(SourceSchedule.weekly(1, 6, 0));
        // 간격으로 바꾸면 앞의 것이 남지 않는다. 간격의 예약도 같은 모양으로 읽힌다.
        Source interval = this.sources.schedule(plain.id(), 10, "run-data-manager", weekly.version());
        assertThat(interval.scheduleMinutes()).isEqualTo(10);
        assertThat(interval.schedule()).isEqualTo(SourceSchedule.interval(10));
        // 지운다.
        Source cleared = this.sources.schedule(plain.id(), (SourceSchedule) null, "run-data-manager", interval.version(), set);
        assertThat(cleared.schedule()).isNull();
        assertThat(cleared.scheduledBy()).isNull();

        // 틀린 값: 분, 시, 요일의 범위.
        assertThatThrownBy(() -> SourceSchedule.hourly(60)).isInstanceOf(SourceRejectedException.class);
        assertThatThrownBy(() -> SourceSchedule.hourly(-1)).isInstanceOf(SourceRejectedException.class);
        assertThatThrownBy(() -> SourceSchedule.daily(24, 0)).isInstanceOf(SourceRejectedException.class);
        assertThatThrownBy(() -> SourceSchedule.weekly(0, 6, 0)).isInstanceOf(SourceRejectedException.class);
        assertThatThrownBy(() -> SourceSchedule.weekly(8, 6, 0)).isInstanceOf(SourceRejectedException.class);
        // 달력의 예약은 예약한 때가 있어야 한다.
        assertThatThrownBy(() -> this.sources.schedule(plain.id(), SourceSchedule.hourly(0), "run-data-manager", cleared.version(), null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 매시_매일_매주의_예약은_그_때가_지나야_돌릴_것이고_예약하기_전의_때로는_돌리지_않는다() {
        String pack = "run-calendar-due";
        // 월요일 10:00 에 예약한다: 매시 정각, 매일 02:00, 매주 월 06:00.
        Instant set = seoul("2026-01-05T10:00:00");
        Source hourly = this.sources.register(database(pack, "a-hourly"), AT);
        hourly = this.sources.schedule(hourly.id(), SourceSchedule.hourly(0), "run-data-manager", hourly.version(), set);
        Source daily = this.sources.register(database(pack, "b-daily"), AT);
        daily = this.sources.schedule(daily.id(), SourceSchedule.daily(2, 0), "run-data-manager", daily.version(), set);
        Source weekly = this.sources.register(database(pack, "c-weekly"), AT);
        weekly = this.sources.schedule(weekly.id(), SourceSchedule.weekly(1, 6, 0), "run-data-manager", weekly.version(), set);

        // 예약한 바로 뒤에는 아무것도 돌리지 않는다: 오늘 02:00 과 06:00 은 예약하기 전이다 (간격의 예약과 다르다).
        assertThat(due(pack, set.plusSeconds(1), SEOUL)).isEmpty();
        assertThat(due(pack, seoul("2026-01-05T10:59:59"), SEOUL)).isEmpty();
        // 11:00 부터 매시의 것이 돈다. 두 번 물어도 같다.
        assertThat(due(pack, seoul("2026-01-05T11:00:00"), SEOUL)).containsExactly("a-hourly");
        assertThat(due(pack, seoul("2026-01-05T11:00:00"), SEOUL)).containsExactly("a-hourly");
        this.runs.record(run(hourly, CollectionRun.Trigger.SCHEDULED, seoul("2026-01-05T11:00:20"), CollectionRun.Outcome.ACCEPTED));
        // 돌았으면 다음 정각까지 돌리지 않는다.
        assertThat(due(pack, seoul("2026-01-05T11:59:59"), SEOUL)).isEmpty();
        assertThat(due(pack, seoul("2026-01-05T12:00:00"), SEOUL)).containsExactly("a-hourly");
        // 놓친 때가 여럿이어도 한 번만 돈다.
        this.runs.record(run(hourly, CollectionRun.Trigger.SCHEDULED, seoul("2026-01-06T01:30:00"), CollectionRun.Outcome.FAILED));
        assertThat(due(pack, seoul("2026-01-06T01:59:59"), SEOUL)).isEmpty();

        // 다음 날 02:00 에 매일의 것이 돈다.
        assertThat(due(pack, seoul("2026-01-06T02:00:00"), SEOUL)).containsExactly("a-hourly", "b-daily");
        // 건너뛴 것은 돈 것이 아니다. 사람이 돌린 것은 예약의 때를 바꾸지 않는다.
        this.runs.record(run(daily, CollectionRun.Trigger.SCHEDULED, seoul("2026-01-06T02:00:10"), CollectionRun.Outcome.SKIPPED));
        this.runs.record(run(daily, CollectionRun.Trigger.MANUAL, seoul("2026-01-06T02:00:20"), CollectionRun.Outcome.ACCEPTED));
        assertThat(due(pack, seoul("2026-01-06T02:01:00"), SEOUL)).contains("b-daily");
        this.runs.record(run(daily, CollectionRun.Trigger.SCHEDULED, seoul("2026-01-06T02:01:10"), CollectionRun.Outcome.UNCHANGED));
        assertThat(due(pack, seoul("2026-01-07T01:59:59"), SEOUL)).doesNotContain("b-daily");
        assertThat(due(pack, seoul("2026-01-07T02:00:00"), SEOUL)).contains("b-daily");

        // 매주의 것은 다음 월요일 06:00 에 돈다: 그 전의 날들에는 돌리지 않는다.
        assertThat(due(pack, seoul("2026-01-11T23:59:59"), SEOUL)).doesNotContain("c-weekly");
        assertThat(due(pack, seoul("2026-01-12T05:59:59"), SEOUL)).doesNotContain("c-weekly");
        assertThat(due(pack, seoul("2026-01-12T06:00:00"), SEOUL)).contains("c-weekly");

        // 때는 설치의 시간대의 것이다: 같은 순간이라도 시간대가 다르면 02:00 이 아니다.
        this.runs.record(run(daily, CollectionRun.Trigger.SCHEDULED, seoul("2026-01-07T02:00:10"), CollectionRun.Outcome.ACCEPTED));
        Instant utcTwo = Instant.parse("2026-01-08T02:00:00Z");
        assertThat(due(pack, utcTwo, java.time.ZoneOffset.UTC)).contains("b-daily");
        assertThat(due(pack, seoul("2026-01-07T17:00:00"), SEOUL)).doesNotContain("b-daily");

        // 쓰지 않는 소스는 돌리지 않는다.
        this.sources.disable(weekly.id(), weekly.version());
        assertThat(due(pack, seoul("2026-01-12T06:00:00"), SEOUL)).doesNotContain("c-weekly");
        assertThat(this.sources.anyScheduled()).isTrue();
    }

    @Test
    void 달력의_예약도_읽는_곳을_고치면_지워지고_이름을_고치면_그대로다() {
        Source source = this.sources.register(database("run-calendar-keep", "items"), AT);
        source = this.sources.schedule(source.id(), SourceSchedule.daily(2, 0), "run-data-manager", source.version(),
                seoul("2026-01-05T10:00:00"));
        SourceDefinition renamed = database("run-calendar-keep", "items-2");

        Source kept = this.sources.update(source.id(), renamed, true, source.version());
        assertThat(kept.schedule()).isEqualTo(SourceSchedule.daily(2, 0));
        SourceDefinition moved = SourceDefinition.database("run-calendar-keep", "items-2", DatabaseKind.POSTGRESQL, "db.example.invalid",
                5432, "erp", "public.other", "reader", "ERP_DB", "items");
        Source cleared = this.sources.update(source.id(), moved, true, kept.version());
        assertThat(cleared.schedule()).isNull();
        assertThat(cleared.scheduledBy()).isNull();
    }

    @Test
    void 수집의_이력은_새것부터이고_적은_그대로_읽는다() {
        Source source = this.sources.register(database("run-history", "items"), AT);
        assertThat(this.runs.list(source.id(), 0, 10)).isEqualTo(new CollectionRunPage(List.of(), 0));

        CollectionRun first = this.runs.record(new CollectionRun(source.id(), 99, CollectionRun.Trigger.MANUAL, AT,
                CollectionRun.Outcome.ACCEPTED, CollectionRun.Mode.FULL, 12, null, 12, null, "edition-made-up-1", null, "run-person"));
        CollectionRun second = this.runs.record(new CollectionRun(source.id(), 0, CollectionRun.Trigger.SCHEDULED, AT.plusSeconds(60),
                CollectionRun.Outcome.ACCEPTED, CollectionRun.Mode.INCREMENT, 13, 3, 3, 2, "edition-made-up-2", null,
                "system:scheduler"));
        CollectionRun third = this.runs.record(new CollectionRun(source.id(), 0, CollectionRun.Trigger.SCHEDULED, AT.plusSeconds(120),
                CollectionRun.Outcome.FAILED, null, null, null, null, null, null, "COLLECTION_UNREACHABLE", "system:scheduler"));

        // 차례는 준 값이 아니라 그 소스의 마지막 다음이다.
        assertThat(List.of(first.seq(), second.seq(), third.seq())).containsExactly(1, 2, 3);
        CollectionRunPage page = this.runs.list(source.id(), 0, 10);
        assertThat(page.total()).isEqualTo(3);
        assertThat(page.runs()).containsExactly(third, second, first);
        assertThat(this.runs.list(source.id(), 0, 10)).isEqualTo(page);
        assertThat(this.runs.list(source.id(), 1, 1).runs()).containsExactly(second);
        assertThat(this.runs.list(source.id(), 5, 10).runs()).isEmpty();
        // 다른 소스의 차례는 따로다.
        Source other = this.sources.register(database("run-history", "other"), AT);
        assertThat(this.runs.record(run(other, CollectionRun.Trigger.MANUAL, AT, CollectionRun.Outcome.SKIPPED)).seq()).isEqualTo(1);
        // 식별자의 모양이 아닌 것, 없는 소스.
        assertThat(this.runs.list("수가-아니다", 0, 10).total()).isZero();
        assertThat(this.runs.list(null, 0, 10).total()).isZero();
        assertThat(this.runs.list("999999999", 0, 10).total()).isZero();
        assertThatThrownBy(() -> this.runs.list(source.id(), -1, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> this.runs.list(source.id(), 0, 0)).isInstanceOf(IllegalArgumentException.class);
        // 저장소가 지킨다: 증분 건수와 미룬 수는 변경 묶음으로 넣은 수집에만 있다. 없는 소스의 수집은 남기지 못한다.
        assertThatThrownBy(() -> this.runs.record(new CollectionRun(source.id(), 0, CollectionRun.Trigger.MANUAL, AT,
                CollectionRun.Outcome.ACCEPTED, CollectionRun.Mode.FULL, 1, 1, 1, null, null, null, "run-person")))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> this.runs.record(new CollectionRun(source.id(), 0, CollectionRun.Trigger.MANUAL, AT,
                CollectionRun.Outcome.ACCEPTED, CollectionRun.Mode.FULL, 1, null, 1, 1, null, null, "run-person")))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> this.runs.record(new CollectionRun("999999999", 0, CollectionRun.Trigger.MANUAL, AT,
                CollectionRun.Outcome.SKIPPED, null, null, null, null, null, null, null, "run-person")))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(this.runs.list(source.id(), 0, 10).total()).isEqualTo(3);
    }

    @Test
    void 마지막으로_읽어_넣은_표는_소스마다_하나이고_그_날_넣은_키와_함께_남는다() {
        Source source = this.sources.register(database("run-table", "items"), AT);
        Source other = this.sources.register(database("run-table", "other"), AT);
        assertThat(this.runs.lastTable(source)).isEmpty();
        LocalDate day = LocalDate.parse("2026-01-01");

        CollectedTable first = new CollectedTable(List.of("code", "name"),
                new ArrayList<>(List.of(List.of("a", "가, \"나\""), List.of("b", "줄\n바꿈"))));
        CollectedTable keys = new CollectedTable(List.of("code"), new ArrayList<>(List.of(List.of("a"), List.of("b"))));
        this.runs.keepTable(source, first, AT, day, keys);
        assertThat(this.runs.lastTable(source)).contains(new CollectionRuns.LastTable(first, day, keys));
        assertThat(this.runs.lastTable(other)).isEmpty();

        // 판이 생기지 않은 수집: 표만 바꾸고 날과 키는 그대로 둔다.
        CollectedTable second = new CollectedTable(List.of("code", "name"), new ArrayList<>());
        this.runs.keepTable(source, second, AT.plusSeconds(60), null, null);
        assertThat(this.runs.lastTable(source)).contains(new CollectionRuns.LastTable(second, day, keys));
        // 판이 생긴 수집: 날과 키를 새로 적는다. 키가 없어도 된다.
        this.runs.keepTable(source, first, AT.plusSeconds(120), day.plusDays(1), null);
        assertThat(this.runs.lastTable(source)).contains(new CollectionRuns.LastTable(first, day.plusDays(1), null));
        // 처음 두는 표인데 판이 생기지 않았다: 날과 키가 없다.
        this.runs.keepTable(other, second, AT, null, null);
        assertThat(this.runs.lastTable(other)).contains(new CollectionRuns.LastTable(second, null, null));
    }

    @Test
    void 소스가_읽는_곳이나_넣는_곳이_달라지면_보관한_표와_견주지_않는다() {
        Source source = this.sources.register(database("run-moved", "items"), AT);
        LocalDate day = LocalDate.parse("2026-01-01");
        CollectedTable table = new CollectedTable(List.of("code"), new ArrayList<>(List.of(List.of("a"))));
        CollectedTable keys = new CollectedTable(List.of("code"), new ArrayList<>(List.of(List.of("a"))));
        this.runs.keepTable(source, table, AT, day, keys);

        // 이름만 고쳤다: 같은 표다.
        Source renamed = this.sources.update(source.id(), database("run-moved", "items-2"), true, source.version());
        assertThat(this.runs.lastTable(renamed)).isPresent();
        // 입력 자료를 고쳤다: 그 표는 다른 입력 자료에 넣었던 것이다.
        SourceDefinition elsewhere = SourceDefinition.database("run-moved", "items-2", DatabaseKind.POSTGRESQL, "db.example.invalid",
                5432, "erp", "public.items", "reader", "ERP_DB", "other-items");
        Source moved = this.sources.update(source.id(), elsewhere, true, renamed.version());
        assertThat(this.runs.lastTable(moved)).isEmpty();
        // 새 곳의 표를 둔다 (판이 생기지 않은 수집으로): 옛 곳의 날과 키는 따라오지 않는다.
        this.runs.keepTable(moved, table, AT.plusSeconds(60), null, null);
        assertThat(this.runs.lastTable(moved)).contains(new CollectionRuns.LastTable(table, null, null));
        assertThatThrownBy(() -> this.runs.lastTable(new Source("수가-아니다", elsewhere, true, 0, AT)))
            .isInstanceOf(IllegalArgumentException.class);
    }
    /** 그 소스에 예약을 적는다. 방금 읽은 소스의 버전으로 한다. */
    private Source scheduled(Source source, int minutes) {
        return this.sources.schedule(source.id(), minutes, "run-data-manager", source.version());
    }

}
