package com.altumlab.tabnit.connect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * C-26 가운데 저장소의 일: 예약의 간격, 예약한 때가 된 소스, 수집의 이력, 마지막으로 읽은 표 (D5 "수집의 이력", D2 AD-499).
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
        return new CollectionRun(source.id(), 0, trigger, at, outcome, null, null, null, null, null, null, "run-test");
    }

    /** 그 Pack 의 소스 가운데 그 때에 예약이 돌릴 것의 이름. 다른 시험의 소스는 보지 않는다. */
    private List<String> due(String packId, Instant now) {
        return this.sources.due(now).stream().filter(one -> one.definition().packId().equals(packId))
            .map(one -> one.definition().name()).toList();
    }

    @Test
    void 예약의_간격을_적고_고치고_지운다() {
        Source plain = this.sources.register(database("run-schedule", "plain"), AT);
        Source every = this.sources.register(database("run-schedule", "every-hour"), 60, AT);

        assertThat(plain.scheduleMinutes()).isNull();
        assertThat(every.scheduleMinutes()).isEqualTo(60);
        assertThat(this.sources.find(every.id())).contains(every);
        // 간격을 주지 않고 고치면 예약은 그대로다. 쓰지 않음으로 바꿔도 그대로다.
        Source renamed = this.sources.update(every.id(), database("run-schedule", "every-hour-2"), true, every.version());
        assertThat(renamed.scheduleMinutes()).isEqualTo(60);
        assertThat(this.sources.disable(every.id(), renamed.version()).scheduleMinutes()).isEqualTo(60);
        // 고치고 지운다.
        Source changed = this.sources.update(plain.id(), plain.definition(), true, 1, plain.version());
        assertThat(changed.scheduleMinutes()).isEqualTo(1);
        assertThat(this.sources.update(plain.id(), plain.definition(), true, null, changed.version()).scheduleMinutes()).isNull();
        // 경계: 1분과 한 해는 받고, 그 밖은 받지 않는다.
        assertThat(this.sources.register(database("run-schedule", "yearly"), Source.SCHEDULE_MINUTES_MAX, AT).scheduleMinutes())
            .isEqualTo(525_600);
        for (int bad : new int[] { 0, -1, Source.SCHEDULE_MINUTES_MAX + 1, Integer.MAX_VALUE, Integer.MIN_VALUE }) {
            assertThatThrownBy(() -> this.sources.register(database("run-schedule", "bad" + bad), bad, AT))
                .isInstanceOfSatisfying(SourceRejectedException.class, e -> {
                    assertThat(e.code()).isEqualTo("INVALID_SOURCE");
                    assertThat(e.field()).isEqualTo("scheduleMinutes");
                });
        }
        assertThat(this.sources.list("run-schedule")).extracting(one -> one.definition().name())
            .containsExactly("every-hour-2", "plain", "yearly");
    }

    @Test
    void 예약한_때가_된_쓰는_소스만_돌릴_것이다() {
        String pack = "run-due";
        Source hourly = this.sources.register(database(pack, "hourly"), 60, AT);
        Source minutely = this.sources.register(database(pack, "minutely"), 1, AT);
        this.sources.register(database(pack, "no-schedule"), AT);
        Source off = this.sources.register(database(pack, "off"), 1, AT);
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

    @Test
    void 수집의_이력은_새것부터이고_적은_그대로_읽는다() {
        Source source = this.sources.register(database("run-history", "items"), AT);
        assertThat(this.runs.list(source.id(), 0, 10)).isEqualTo(new CollectionRunPage(List.of(), 0));

        CollectionRun first = this.runs.record(new CollectionRun(source.id(), 99, CollectionRun.Trigger.MANUAL, AT,
                CollectionRun.Outcome.ACCEPTED, CollectionRun.Mode.FULL, 12, null, 12, "edition-made-up-1", null, "run-person"));
        CollectionRun second = this.runs.record(new CollectionRun(source.id(), 0, CollectionRun.Trigger.SCHEDULED, AT.plusSeconds(60),
                CollectionRun.Outcome.ACCEPTED, CollectionRun.Mode.INCREMENT, 13, 3, 3, "edition-made-up-2", null, "system:scheduler"));
        CollectionRun third = this.runs.record(new CollectionRun(source.id(), 0, CollectionRun.Trigger.SCHEDULED, AT.plusSeconds(120),
                CollectionRun.Outcome.FAILED, null, null, null, null, null, "COLLECTION_UNREACHABLE", "system:scheduler"));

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
        // 저장소가 지킨다: 증분 건수는 변경 묶음으로 넣은 수집에만 있다. 없는 소스의 수집은 남기지 못한다.
        assertThatThrownBy(() -> this.runs.record(new CollectionRun(source.id(), 0, CollectionRun.Trigger.MANUAL, AT,
                CollectionRun.Outcome.ACCEPTED, CollectionRun.Mode.FULL, 1, 1, 1, null, null, "run-person")))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> this.runs.record(new CollectionRun("999999999", 0, CollectionRun.Trigger.MANUAL, AT,
                CollectionRun.Outcome.SKIPPED, null, null, null, null, null, null, "run-person")))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(this.runs.list(source.id(), 0, 10).total()).isEqualTo(3);
    }

    @Test
    void 마지막으로_읽은_표는_소스마다_하나이고_새_것으로_바뀐다() {
        Source source = this.sources.register(database("run-table", "items"), AT);
        Source other = this.sources.register(database("run-table", "other"), AT);
        assertThat(this.runs.lastTable(source.id())).isEmpty();

        CollectedTable first = new CollectedTable(List.of("code", "name"),
                new ArrayList<>(List.of(List.of("a", "가, \"나\""), List.of("b", "줄\n바꿈"))));
        this.runs.keepTable(source.id(), first, AT);
        assertThat(this.runs.lastTable(source.id())).contains(first);
        assertThat(this.runs.lastTable(other.id())).isEmpty();

        CollectedTable second = new CollectedTable(List.of("code", "name"), new ArrayList<>());
        this.runs.keepTable(source.id(), second, AT.plusSeconds(60));
        assertThat(this.runs.lastTable(source.id())).contains(second);
        assertThatThrownBy(() -> this.runs.lastTable("수가-아니다")).isInstanceOf(IllegalArgumentException.class);
    }
}
