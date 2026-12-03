package com.altumlab.tabnit.connect;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 수집의 이력과, 소스마다 마지막으로 읽어 넣은 표를 저장하고 읽는다 (카드 C-26, D5 "수집의 이력", D2 AD-499).
 *
 * <p>이력은 넣기만 한다: 고치지 않고 지우지 않는다. 마지막으로 읽은 표는 소스마다 하나이고 새 것으로 바꾼다.
 * 지금이 언제인지는 부르는 쪽이 준다.
 */
public class CollectionRuns {

    private static final String COLUMNS = "source_id, seq, trigger_kind, started_at, outcome, mode, row_count, increment_count,"
            + " change_count, deferred_count, edition_id, reason_code, actor";

    private final JdbcTemplate jdbc;

    private final TransactionTemplate transaction;

    /** 전체 수와 한 쪽을 한 시점의 것으로 읽는다. */
    private final TransactionTemplate snapshot;

    public CollectionRuns(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다"));
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.snapshot = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    /**
     * 수집 하나를 이력에 남긴다. 차례는 그 소스의 마지막 다음이다.
     *
     * @param run 남길 것. {@code seq} 는 보지 않는다
     * @return 차례가 매겨진 기록
     */
    public CollectionRun record(CollectionRun run) {
        long source = idOf(run.sourceId());
        Objects.requireNonNull(run.startedAt(), "수집을 시작한 때는 반드시 있어야 합니다");
        return this.transaction.execute(tx -> {
            // 같은 소스의 기록을 하나씩 남기게 잠근다. 트랜잭션이 끝나면 풀린다.
            this.jdbc.query("select pg_advisory_xact_lock(hashtext(?))", rs -> {
            }, "tabnit-collection:" + source);
            Integer seq = this.jdbc.queryForObject("select coalesce(max(seq), 0) + 1 from connect_collection_run where source_id = ?",
                    Integer.class, source);
            this.jdbc.update("""
                    insert into connect_collection_run (source_id, seq, trigger_kind, started_at, outcome, mode, row_count,
                                                        increment_count, change_count, deferred_count, edition_id, reason_code,
                                                        actor)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, source, seq, run.trigger().name(), Timestamp.from(run.startedAt()), run.outcome().name(),
                    run.mode() == null ? null : run.mode().name(), run.rowCount(), run.incrementCount(), run.changeCount(),
                    run.deferredCount(), run.editionId(), run.reasonCode(), run.actor());
            return new CollectionRun(run.sourceId(), seq, run.trigger(), run.startedAt(), run.outcome(), run.mode(), run.rowCount(),
                    run.incrementCount(), run.changeCount(), run.deferredCount(), run.editionId(), run.reasonCode(), run.actor());
        });
    }

    /**
     * 소스 하나의 수집의 이력. 새것부터다 (차례가 큰 것부터).
     *
     * @param offset 건너뛸 수. 0 이상
     * @param limit 한 번에 받을 수. 1 이상
     * @return 그 쪽과 전체 수. 식별자의 모양이 아니거나 수집한 적이 없으면 비어 있다
     */
    public CollectionRunPage list(String sourceId, int offset, int limit) {
        if (offset < 0) {
            throw new IllegalArgumentException("건너뛸 수는 0 이상이어야 합니다. 받은 값: " + offset + ".");
        }
        if (limit < 1) {
            throw new IllegalArgumentException("한 번에 받을 수는 1 이상이어야 합니다. 받은 값: " + limit + ".");
        }
        if (sourceId == null || !sourceId.matches("[1-9][0-9]{0,17}")) {
            return new CollectionRunPage(List.of(), 0);
        }
        long source = Long.parseLong(sourceId);
        return this.snapshot.execute(tx -> {
            Integer total = this.jdbc.queryForObject("select count(*) from connect_collection_run where source_id = ?",
                    Integer.class, source);
            List<CollectionRun> runs = this.jdbc.query("select " + COLUMNS
                    + " from connect_collection_run where source_id = ? order by seq desc limit ? offset ?",
                    (row, index) -> read(row), source, limit, offset);
            return new CollectionRunPage(runs, total == null ? 0 : total);
        });
    }

    /**
     * 그 소스에서 마지막으로 읽어 넣은 표.
     *
     * @param table 표
     * @param deliveredDate 그 표에서 마지막으로 판이 생긴 수집의 적용일. 없으면 null
     * @param touchedKeys 그 날 넣은 행의 키 (열은 키 열). 없으면 null
     */
    public record LastTable(CollectedTable table, LocalDate deliveredDate, CollectedTable touchedKeys) {
    }

    /**
     * 그 소스에서 마지막으로 읽어 넣은 표.
     *
     * @param source 지금의 소스. 보관한 표가 지금의 소스가 읽는 곳과 넣는 곳의 것일 때만 준다 ({@link Source#target()})
     * @return 없거나, 소스를 고쳐 다른 표나 다른 입력 자료의 것이 됐으면 비어 있다
     */
    public Optional<LastTable> lastTable(Source source) {
        long id = idOf(source.id());
        return this.jdbc.query("""
                select content, delivered_date, touched_keys from connect_source_snapshot where source_id = ? and taken_from = ?
                """, (row, index) -> {
            byte[] touched = row.getBytes("touched_keys");
            java.sql.Date date = row.getDate("delivered_date");
            return new LastTable(CollectedTable.fromCsv(row.getBytes("content")), date == null ? null : date.toLocalDate(),
                    touched == null ? null : CollectedTable.fromCsv(touched));
        }, id, source.target()).stream().findFirst();
    }

    /**
     * 그 소스에서 마지막으로 읽어 넣은 표를 바꾼다. 읽어 온 것이 받아들여진 뒤에 부른다.
     *
     * @param table 둘 표
     * @param takenAt 그 표를 읽은 수집의 때. 부르는 쪽이 준다
     * @param deliveredDate 이 수집으로 판이 생겼으면 그 적용일. null 이면 앞에 적어 둔 날과 키를 그대로 둔다 (판이 생기지
     *        않은 수집이다)
     * @param touchedKeys 그 날 넣은 행의 키. 앞에 적어 둔 날이 같은 날이면 부르는 쪽이 합쳐서 준다
     */
    public void keepTable(Source source, CollectedTable table, Instant takenAt, LocalDate deliveredDate, CollectedTable touchedKeys) {
        long id = idOf(source.id());
        if (deliveredDate == null) {
            // 보관한 표가 다른 곳의 것이었으면 날과 키도 그 곳의 것이다: 버린다.
            this.jdbc.update("""
                    insert into connect_source_snapshot (source_id, content, row_count, taken_at, taken_from) values (?, ?, ?, ?, ?)
                    on conflict (source_id) do update
                       set content = excluded.content, row_count = excluded.row_count, taken_at = excluded.taken_at,
                           delivered_date = case when connect_source_snapshot.taken_from = excluded.taken_from
                                                 then connect_source_snapshot.delivered_date end,
                           touched_keys = case when connect_source_snapshot.taken_from = excluded.taken_from
                                               then connect_source_snapshot.touched_keys end,
                           taken_from = excluded.taken_from
                    """, id, table.toCsv(), table.rows().size(), Timestamp.from(takenAt), source.target());
            return;
        }
        this.jdbc.update("""
                insert into connect_source_snapshot (source_id, content, row_count, taken_at, taken_from, delivered_date,
                                                     touched_keys)
                values (?, ?, ?, ?, ?, ?, ?)
                on conflict (source_id) do update
                   set content = excluded.content, row_count = excluded.row_count, taken_at = excluded.taken_at,
                       taken_from = excluded.taken_from, delivered_date = excluded.delivered_date,
                       touched_keys = excluded.touched_keys
                """, id, table.toCsv(), table.rows().size(), Timestamp.from(takenAt), source.target(),
                java.sql.Date.valueOf(deliveredDate), touchedKeys == null ? null : touchedKeys.toCsv());
    }

    private static long idOf(String sourceId) {
        if (sourceId == null || !sourceId.matches("[1-9][0-9]{0,17}")) {
            throw new IllegalArgumentException("소스의 식별자가 틀렸습니다.");
        }
        return Long.parseLong(sourceId);
    }

    private static CollectionRun read(ResultSet row) throws SQLException {
        String mode = row.getString("mode");
        return new CollectionRun(String.valueOf(row.getLong("source_id")), row.getInt("seq"),
                CollectionRun.Trigger.valueOf(row.getString("trigger_kind")), row.getTimestamp("started_at").toInstant(),
                CollectionRun.Outcome.valueOf(row.getString("outcome")), mode == null ? null : CollectionRun.Mode.valueOf(mode),
                number(row, "row_count"), number(row, "increment_count"), number(row, "change_count"), number(row, "deferred_count"),
                row.getString("edition_id"),
                row.getString("reason_code"), row.getString("actor"));
    }

    private static Integer number(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }
}
