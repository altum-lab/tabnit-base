package com.altumlab.tabnit.connect;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * 등록한 소스를 저장하고 읽는다 (카드 C-23, D5 "소스", D2 AD-489).
 *
 * <p>비밀 값을 받지도 저장하지도 않는다. 소스를 지우는 길은 없다: 쓰지 않는 소스는 {@code enabled} 를 거짓으로 고친다.
 * 지금이 언제인지는 부르는 쪽이 준다.
 */
public class Sources {

    private static final String COLUMNS = "id, pack_id, name, kind, database_kind, host, port, database_name, table_name, username,"
            + " url, secret_name, input_source_id, order_columns, enabled, version, created_at, schedule_minutes, scheduled_by,"
            + " schedule_kind, schedule_weekday, schedule_hour, schedule_minute";

    private static final RowMapper<Source> ROW = Sources::read;

    private final JdbcTemplate jdbc;

    public Sources(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /**
     * 소스를 등록한다. 쓰는 것으로 등록된다.
     *
     * @throws SourceRejectedException 항목이 틀렸거나 (INVALID_SOURCE) 그 Pack 에 같은 이름의 소스가 있다 (SOURCE_NAME_TAKEN)
     */
    public Source register(SourceDefinition definition, Instant createdAt) {
        definition.validate();
        try {
            Long id = this.jdbc.queryForObject("""
                    insert into connect_source (pack_id, name, kind, database_kind, host, port, database_name, table_name,
                                                username, url, secret_name, input_source_id, order_columns, created_at)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    returning id
                    """, Long.class, definition.packId(), definition.name(), definition.kind().name(),
                    definition.databaseKind() == null ? null : definition.databaseKind().name(), definition.host(), definition.port(),
                    definition.database(), definition.table(), definition.username(), definition.url(), definition.secretName(),
                    definition.inputSourceId(), joined(definition.orderColumns()), Timestamp.from(createdAt));
            return find(String.valueOf(id)).orElseThrow(() -> new IllegalStateException("방금 등록한 소스를 읽지 못했습니다"));
        }
        catch (DuplicateKeyException e) {
            throw nameTaken();
        }
    }

    /**
     * 소스를 고친다. 종류와 Pack 은 바꾸지 못한다.
     *
     * @param expectedVersion 요청이 본 버전. 저장된 것과 다르면 그 사이 다른 사람이 고친 것이다
     * @throws SourceRejectedException INVALID_SOURCE, SOURCE_NOT_FOUND, SOURCE_KIND_FIXED, SOURCE_PACK_FIXED, SOURCE_CHANGED,
     *         SOURCE_NAME_TAKEN
     */
    public Source update(String id, SourceDefinition definition, boolean enabled, int expectedVersion) {
        definition.validate();
        Source stored = find(id).orElseThrow(() -> new SourceRejectedException("SOURCE_NOT_FOUND", "id",
                "그런 소스가 없습니다. 소스의 목록을 다시 읽어 확인하세요."));
        if (stored.definition().kind() != definition.kind()) {
            throw new SourceRejectedException("SOURCE_KIND_FIXED", "kind",
                    "소스의 종류는 바꿀 수 없습니다. 이 소스를 쓰지 않음으로 바꾸고 새 소스를 등록하세요.");
        }
        if (!stored.definition().packId().equals(definition.packId())) {
            throw new SourceRejectedException("SOURCE_PACK_FIXED", "packId",
                    "소스의 Pack 은 바꿀 수 없습니다. 이 소스를 쓰지 않음으로 바꾸고 그 Pack 에 새 소스를 등록하세요.");
        }
        // 어디에서 무엇으로 읽어 어디에 넣는지가 달라지면 예약을 지운다 (카드 C-26, D2 AD-499): 예약은 판 올리기 권한이
        // 있는 사람이 그 표를 그 입력 자료에 넣기로 한 것이다. 다른 표, 다른 입력 자료, 다른 로그인이 되면 다시 예약해야 돈다.
        // 쓰지 않던 소스를 다시 쓰는 것으로 바꿀 때도 지운다: 멈춰 있던 예약을 시스템 권한만으로 다시 돌리지 않는다.
        // 소스의 이름을 고치는 것과 쓰지 않음으로 바꾸는 것은 예약을 그대로 둔다.
        Source after = new Source(stored.id(), definition, enabled, stored.version(), stored.createdAt());
        boolean keepSchedule = stored.target().equals(after.target()) && !(enabled && !stored.enabled());
        int updated;
        try {
            updated = this.jdbc.update("""
                    update connect_source
                       set name = ?, database_kind = ?, host = ?, port = ?, database_name = ?, table_name = ?, username = ?,
                           url = ?, secret_name = ?, input_source_id = ?, order_columns = ?, enabled = ?,
                           schedule_minutes = case when ? then schedule_minutes end,
                           scheduled_by = case when ? then scheduled_by end,
                           schedule_kind = case when ? then schedule_kind end,
                           schedule_weekday = case when ? then schedule_weekday end,
                           schedule_hour = case when ? then schedule_hour end,
                           schedule_minute = case when ? then schedule_minute end,
                           scheduled_at = case when ? then scheduled_at end, version = version + 1
                     where id = ? and version = ?
                    """, definition.name(), definition.databaseKind() == null ? null : definition.databaseKind().name(),
                    definition.host(), definition.port(), definition.database(), definition.table(), definition.username(),
                    definition.url(), definition.secretName(), definition.inputSourceId(), joined(definition.orderColumns()), enabled,
                    keepSchedule, keepSchedule, keepSchedule, keepSchedule, keepSchedule, keepSchedule, keepSchedule,
                    Long.valueOf(stored.id()),
                    expectedVersion);
        }
        catch (DuplicateKeyException e) {
            throw nameTaken();
        }
        if (updated == 0) {
            throw new SourceRejectedException("SOURCE_CHANGED", "version",
                    "그 사이 다른 사람이 이 소스를 고쳤습니다. 소스의 목록을 다시 읽은 뒤 고치세요.");
        }
        return find(stored.id()).orElseThrow(() -> new IllegalStateException("방금 고친 소스를 읽지 못했습니다"));
    }

    /**
     * 항목은 그대로 두고 쓰지 않음으로만 바꾼다. 항목의 규칙을 보지 않는다: 규칙이 뒤에 좁아진 소스도 끌 수 있다.
     *
     * @throws SourceRejectedException SOURCE_NOT_FOUND, SOURCE_CHANGED
     */
    public Source disable(String id, int expectedVersion) {
        Source stored = find(id).orElseThrow(() -> new SourceRejectedException("SOURCE_NOT_FOUND", "id",
                "그런 소스가 없습니다. 소스의 목록을 다시 읽어 확인하세요."));
        int updated = this.jdbc.update("update connect_source set enabled = false, version = version + 1 where id = ? and version = ?",
                Long.valueOf(stored.id()), expectedVersion);
        if (updated == 0) {
            throw new SourceRejectedException("SOURCE_CHANGED", "version",
                    "그 사이 다른 사람이 이 소스를 고쳤습니다. 소스의 목록을 다시 읽은 뒤 고치세요.");
        }
        return find(stored.id()).orElseThrow(() -> new IllegalStateException("방금 고친 소스를 읽지 못했습니다"));
    }

    /** 그 Pack 의 소스. 이름의 글자 코드 순이고, 이름은 Pack 안에서 하나뿐이다. */
    public List<Source> list(String packId) {
        if (packId == null || packId.codePoints().anyMatch(Character::isISOControl)) {
            // 그런 식별자의 Pack 은 없다 (저장소가 받지 못하는 글자다).
            return List.of();
        }
        return this.jdbc.query("select " + COLUMNS + " from connect_source where pack_id = ? order by name, id", ROW, packId);
    }

    /**
     * 소스에 예약을 적거나 지운다 (카드 C-26, D2 AD-499). 소스의 다른 항목은 그대로다. 버전이 하나 오른다: 그 사이 낡은
     * 목록을 보고 소스를 고치려는 요청은 거부된다.
     *
     * <p>예약하는 사람이 본 소스의 버전을 받는다 (D2 AD-503): 본 뒤에 소스가 달라졌으면 (읽는 곳을 고쳤다, 껐다, 다른 사람이
     * 예약했다) 적지 않는다. 고친 뒤의 소스에 보지 않은 채 예약이 걸리지 않는다. 지울 때도 같다.
     *
     * @param scheduleMinutes 몇 분마다 수집하는가. null 이면 예약을 지운다
     * @param scheduledBy 누가 예약했는가. 예약을 지울 때는 보지 않는다
     * @param expectedVersion 예약하는 사람이 본 소스의 버전
     * @throws SourceRejectedException SOURCE_NOT_FOUND, INVALID_SOURCE (간격이 틀렸다), SOURCE_CHANGED (본 뒤에 달라졌다)
     */
    public Source schedule(String id, Integer scheduleMinutes, String scheduledBy, int expectedVersion) {
        requireSchedule(scheduleMinutes);
        return schedule(id, scheduleMinutes == null ? null : SourceSchedule.interval(scheduleMinutes), scheduledBy, expectedVersion,
                null);
    }

    /**
     * 위와 같고, 간격이 아닌 달력의 예약 (매시, 매일, 매주)도 받는다 (카드 C-36, D2 AD-561). 앞의 예약은 남지 않는다.
     *
     * @param schedule 예약. null 이면 예약을 지운다
     * @param scheduledAt 예약한 때. 부르는 쪽이 준다. 달력의 예약은 이 뒤의 때부터 돈다: 예약하기 전에 지나간 때로는 돌리지
     *        않는다. 달력의 예약에는 반드시 있어야 한다. 간격의 예약은 없어도 된다 (예약한 바로 뒤에 돈다)
     * @throws SourceRejectedException SOURCE_NOT_FOUND, SOURCE_CHANGED (본 뒤에 달라졌다)
     */
    public Source schedule(String id, SourceSchedule schedule, String scheduledBy, int expectedVersion, Instant scheduledAt) {
        Source stored = find(id).orElseThrow(() -> new SourceRejectedException("SOURCE_NOT_FOUND", "sourceId",
                "그런 소스가 없습니다. 소스의 목록을 다시 읽어 확인하세요."));
        if (schedule != null && (scheduledBy == null || scheduledBy.isBlank() || scheduledBy.indexOf('\u0000') >= 0)) {
            throw new IllegalArgumentException("누가 예약했는지는 반드시 있어야 합니다");
        }
        if (schedule != null && schedule.kind() != SourceSchedule.Kind.INTERVAL && scheduledAt == null) {
            throw new IllegalArgumentException("달력의 예약 (매시, 매일, 매주)에는 예약한 때가 반드시 있어야 합니다");
        }
        int updated = this.jdbc.update("""
                update connect_source
                   set schedule_minutes = ?, scheduled_by = ?, schedule_kind = ?, schedule_weekday = ?, schedule_hour = ?,
                       schedule_minute = ?, scheduled_at = ?, version = version + 1
                 where id = ? and version = ?
                """, schedule == null ? null : schedule.minutes(), schedule == null ? null : scheduledBy,
                schedule == null ? null : schedule.kind().name(), schedule == null ? null : schedule.weekday(),
                schedule == null ? null : schedule.hour(), schedule == null ? null : schedule.minute(),
                schedule == null || scheduledAt == null ? null : Timestamp.from(scheduledAt), Long.valueOf(stored.id()),
                expectedVersion);
        if (updated == 0) {
            throw new SourceRejectedException("SOURCE_CHANGED", "version",
                    "그 사이 이 소스가 달라졌습니다. 소스의 목록을 다시 읽어 확인한 뒤 예약하세요.");
        }
        return find(stored.id()).orElseThrow(() -> new IllegalStateException("방금 예약한 소스를 읽지 못했습니다"));
    }

    /**
     * 그 때에 예약한 수집을 돌릴 소스 (카드 C-26, D2 AD-499). 식별자의 차례다.
     *
     * <p>쓰는 소스이고 예약이 있으며, 예약이 돌린 마지막 수집의 때에 간격을 더한 때가 지났거나 예약이 돌린 수집이 아직
     * 없는 것이다. 사람이 돌린 수집은 예약의 때를 바꾸지 않는다. 다른 수집이 돌고 있어 건너뛴 것 (SKIPPED)은 돈 것이
     * 아니다: 간격을 쓰지 않고 다음에 볼 때 다시 돌릴 것이다. 놓친 때가 여럿이어도 한 번만 돈다: 돌고 나면 다음 때는
     * 그 수집의 때에 간격을 더한 때다.
     *
     * @param now 지금. 부르는 쪽이 준다
     */
    public List<Source> due(Instant now) {
        return due(now, java.time.ZoneOffset.UTC);
    }

    /**
     * 위와 같고, 달력의 예약 (매시, 매일, 매주)도 본다 (카드 C-36, D2 AD-561). 식별자의 차례다.
     *
     * <p>달력의 예약은, 지금이거나 그 앞의 가장 가까운 예약의 때가 예약한 때보다 뒤이고, 그 때부터 예약이 돌린 수집이 아직
     * 없으면 돌릴 것이다. 예약하기 전에 지나간 때로는 돌리지 않는다. 놓친 때가 여럿이어도 한 번만 돈다. 사람이 돌린 수집과
     * 건너뛴 것 (SKIPPED)은 간격의 예약과 같게 본다.
     *
     * @param now 지금. 부르는 쪽이 준다
     * @param zone 설치의 시간대. 달력의 때는 이 시간대의 것이다. 간격의 예약은 시간대와 무관하다
     */
    public List<Source> due(Instant now, java.time.ZoneId zone) {
        java.util.Objects.requireNonNull(now, "지금은 반드시 있어야 합니다");
        java.util.Objects.requireNonNull(zone, "시간대는 반드시 있어야 합니다");
        java.util.TreeMap<Long, Source> due = new java.util.TreeMap<>();
        for (Source source : intervalDue(now)) {
            due.put(Long.valueOf(source.id()), source);
        }
        this.jdbc.query("select " + COLUMNS + """
                , s.scheduled_at,
                       (select max(r.started_at) from connect_collection_run r
                         where r.source_id = s.id and r.trigger_kind = 'SCHEDULED' and r.outcome <> 'SKIPPED') as last_scheduled_run
                  from connect_source s
                 where s.enabled and s.schedule_kind in ('HOURLY', 'DAILY', 'WEEKLY')
                 order by s.id
                """, row -> {
            Source source = read(row, 0);
            Instant at = source.schedule().latestAtOrBefore(now, zone);
            Timestamp last = row.getTimestamp("last_scheduled_run");
            if (at.isAfter(row.getTimestamp("scheduled_at").toInstant()) && (last == null || last.toInstant().isBefore(at))) {
                due.put(Long.valueOf(source.id()), source);
            }
        });
        return List.copyOf(due.values());
    }

    private List<Source> intervalDue(Instant now) {
        return this.jdbc.query("select " + COLUMNS + """
                  from connect_source s
                 where s.enabled and s.schedule_kind = 'INTERVAL'
                   and not exists (select 1 from connect_collection_run r
                                    where r.source_id = s.id and r.trigger_kind = 'SCHEDULED' and r.outcome <> 'SKIPPED'
                                      and r.started_at > ?::timestamptz - make_interval(mins => s.schedule_minutes))
                 order by s.id
                """, ROW, Timestamp.from(now));
    }

    /** 예약이 있는 쓰는 소스가 하나라도 있는가. 예약을 보는 쪽이 지금 시각을 읽기 전에 묻는다. */
    public boolean anyScheduled() {
        return Boolean.TRUE.equals(this.jdbc.queryForObject(
                "select exists (select 1 from connect_source where enabled and schedule_kind is not null)", Boolean.class));
    }

    private static void requireSchedule(Integer scheduleMinutes) {
        if (scheduleMinutes != null && (scheduleMinutes < 1 || scheduleMinutes > Source.SCHEDULE_MINUTES_MAX)) {
            throw new SourceRejectedException("INVALID_SOURCE", "scheduleMinutes", "예약의 간격이 틀렸습니다. 몇 분마다 수집할지를 1 에서 "
                    + Source.SCHEDULE_MINUTES_MAX + " (한 해) 사이의 수로 넣거나, 예약하지 않으려면 비워 두세요.");
        }
    }

    /** 소스 하나. 없거나 식별자의 모양이 아니면 비어 있다. */
    public Optional<Source> find(String id) {
        // 식별자는 준 그대로의 글자여야 한다: "007" 이나 "+7" 은 7 번이 아니다.
        if (id == null || !id.matches("[1-9][0-9]{0,17}")) {
            return Optional.empty();
        }
        long number = Long.parseLong(id);
        return this.jdbc.query("select " + COLUMNS + " from connect_source where id = ?", ROW, number).stream().findFirst();
    }

    /** 차례를 정하는 열을 쉼표로 이어 적는다. 열의 이름에는 쉼표가 없다 (정의의 규칙). 없으면 null 이다. */
    private static String joined(List<String> columns) {
        return columns.isEmpty() ? null : String.join(",", columns);
    }

    private static List<String> split(String columns) {
        return columns == null || columns.isEmpty() ? List.of() : List.of(columns.split(","));
    }

    private static SourceRejectedException nameTaken() {
        return new SourceRejectedException("SOURCE_NAME_TAKEN", "name", "이 Pack 에 같은 이름의 소스가 이미 있습니다. 다른 이름으로 정하세요.");
    }

    private static Source read(ResultSet row, int index) throws SQLException {
        String databaseKind = row.getString("database_kind");
        int port = row.getInt("port");
        Integer portOrNull = row.wasNull() ? null : port;
        SourceDefinition definition = new SourceDefinition(row.getString("pack_id"), row.getString("name"),
                SourceKind.valueOf(row.getString("kind")), databaseKind == null ? null : DatabaseKind.valueOf(databaseKind),
                row.getString("host"), portOrNull, row.getString("database_name"), row.getString("table_name"),
                row.getString("username"), row.getString("url"), row.getString("secret_name"), row.getString("input_source_id"),
                split(row.getString("order_columns")));
        int minutes = row.getInt("schedule_minutes");
        Integer schedule = row.wasNull() ? null : minutes;
        String kind = row.getString("schedule_kind");
        SourceSchedule calendar = kind == null ? null
                : new SourceSchedule(SourceSchedule.Kind.valueOf(kind), schedule, (Integer) row.getObject("schedule_weekday"),
                        (Integer) row.getObject("schedule_hour"), (Integer) row.getObject("schedule_minute"));
        return new Source(String.valueOf(row.getLong("id")), definition, row.getBoolean("enabled"), row.getInt("version"),
                row.getTimestamp("created_at").toInstant(), schedule, row.getString("scheduled_by"), calendar);
    }
}
