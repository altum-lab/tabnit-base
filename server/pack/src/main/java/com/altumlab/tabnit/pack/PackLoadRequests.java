package com.altumlab.tabnit.pack;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Pack 의 적재 요청을 남기고, 읽고, 반려하는 공개 API (D6 9절 "적재의 승인", D2 AD-498).
 *
 * <p>승인은 여기서 하지 않는다: 승인은 적재와 한 트랜잭션이어야 하므로 {@link PackLoader#loadApproved} 가 한다.
 * 승인을 요구하는 설치인지는 부르는 쪽 (api)이 설치 설정에서 읽어 정한다.
 */
public class PackLoadRequests {

    static final String COLUMNS = "pack_id, seq, status, pack_version, previous_version, change_count, requested_at,"
            + " requested_by, decided_at, decided_by, load_seq, rollback_to_seq";

    private final JdbcTemplate jdbc;

    private final TransactionTemplate transaction;

    /** 전체 수와 한 쪽을 한 시점의 것으로 읽는다. */
    private final TransactionTemplate snapshot;

    public PackLoadRequests(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다"));
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.snapshot = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    /**
     * 적재의 요청을 남긴다. 정의는 저장하지 않는다.
     *
     * @param check {@link PackLoader#check} 가 본 것. 바뀐 것이 없는 Pack ({@code UNCHANGED})은 요청할 것이 없다
     * @param requestedBy 올린 사람
     * @param requestedAt 요청한 때. 밖에서 받아 넘긴다
     * @throws PackLoadRequestRejectedException 그 Pack 에 기다리는 요청이 이미 있을 때
     */
    public PackLoadRequest request(PackLoadCheck check, String requestedBy, Instant requestedAt) {
        Objects.requireNonNull(check, "적재를 본 결과는 반드시 있어야 합니다");
        Objects.requireNonNull(requestedAt, "요청한 때는 반드시 있어야 합니다");
        requireActor(requestedBy);
        if (check.outcome() == PackLoadResult.Outcome.UNCHANGED) {
            throw new IllegalArgumentException("바뀐 것이 없는 Pack 은 적재를 요청할 수 없습니다. Pack: " + check.packId() + ".");
        }
        String packId = check.packId();
        try {
            return transaction.execute(tx -> {
                lock(jdbc, packId);
                Integer pending = jdbc.queryForObject(
                        "select count(*) from pack_load_request where pack_id = ? and status = 'PENDING'", Integer.class, packId);
                if (pending != null && pending > 0) {
                    throw new PackLoadRequestRejectedException(PackLoadRequestRejectedException.Reason.PENDING_EXISTS,
                            "Pack " + packId + " 에 기다리는 적재 요청이 이미 있습니다. 그 요청을 승인하거나 반려한 뒤에 다시 요청하세요.");
                }
                Integer seq = jdbc.queryForObject("select coalesce(max(seq), 0) + 1 from pack_load_request where pack_id = ?",
                        Integer.class, packId);
                jdbc.update("""
                        insert into pack_load_request (pack_id, seq, status, pack_version, previous_version, change_count,
                                                       fingerprint, requested_at, requested_by, rollback_to_seq)
                        values (?, ?, 'PENDING', ?, ?, ?, ?, ?, ?, ?)
                        """, packId, seq, check.packVersion(), check.previousVersion(), check.changeCount(),
                        check.fingerprint(), Timestamp.from(requestedAt), requestedBy, check.rollbackToSeq());
                return read(jdbc, packId, seq, false).orElseThrow();
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new PackStorageException("Pack " + packId + " 의 적재 요청을 남기지 못했습니다. 저장소의 상태를 확인한 뒤 다시"
                    + " 요청하세요. 남은 요청은 없습니다.", e);
        }
    }

    /** 요청 하나. 없으면 비어 있다. */
    public Optional<PackLoadRequest> find(String packId, int seq) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        try {
            return read(jdbc, packId, seq, false);
        }
        catch (DataAccessException e) {
            throw new PackStorageException("Pack " + packId + " 의 적재 요청을 읽지 못했습니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
    }

    /**
     * 요청의 목록. Pack 의 식별자의 글자 코드 순, 같은 Pack 안에서는 새것부터다 (차례가 큰 것부터).
     *
     * @param packId 이 Pack 의 것만. null 이면 모든 Pack
     * @param status 이 상태의 것만. null 이면 모든 상태
     */
    public PackLoadRequestPage list(String packId, PackLoadRequest.Status status, int offset, int limit) {
        if (offset < 0) {
            throw new IllegalArgumentException("건너뛸 수는 0 이상이어야 합니다. 받은 값: " + offset + ".");
        }
        if (limit < 1) {
            throw new IllegalArgumentException("한 번에 받을 수는 1 이상이어야 합니다. 받은 값: " + limit + ".");
        }
        if (packId != null && packId.indexOf('\u0000') >= 0) {
            return new PackLoadRequestPage(List.of(), 0);
        }
        StringBuilder where = new StringBuilder(" where true");
        List<Object> arguments = new ArrayList<>();
        if (packId != null) {
            where.append(" and pack_id = ?");
            arguments.add(packId);
        }
        if (status != null) {
            where.append(" and status = ?");
            arguments.add(status.name());
        }
        try {
            return snapshot.execute(tx -> {
                Integer total = jdbc.queryForObject("select count(*) from pack_load_request" + where, Integer.class,
                        arguments.toArray());
                List<Object> paged = new ArrayList<>(arguments);
                paged.add(limit);
                paged.add(offset);
                List<PackLoadRequest> requests = jdbc.query("select " + COLUMNS + " from pack_load_request" + where
                        + " order by pack_id, seq desc limit ? offset ?", (rs, row) -> row(rs), paged.toArray());
                return new PackLoadRequestPage(requests, total == null ? 0 : total);
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new PackStorageException("적재 요청의 목록을 읽지 못했습니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
    }

    /**
     * 기다리는 요청을 반려한다. 올린 사람이 자기 요청을 거두는 것도 반려다. 적재하지 않는다.
     *
     * @param decidedAt 반려한 때. 밖에서 받아 넘긴다
     * @throws PackLoadRequestRejectedException 그런 요청이 없거나 이미 판정했을 때
     */
    public PackLoadRequest reject(String packId, int seq, String decidedBy, Instant decidedAt) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(decidedAt, "반려한 때는 반드시 있어야 합니다");
        requireActor(decidedBy);
        try {
            return transaction.execute(tx -> {
                lock(jdbc, packId);
                requirePending(read(jdbc, packId, seq, true), packId, seq);
                jdbc.update("""
                        update pack_load_request set status = 'REJECTED', decided_at = ?, decided_by = ?
                         where pack_id = ? and seq = ?
                        """, Timestamp.from(decidedAt), decidedBy, packId, seq);
                return read(jdbc, packId, seq, false).orElseThrow();
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new PackStorageException("Pack " + packId + " 의 적재 요청을 반려하지 못했습니다. 저장소의 상태를 확인한 뒤 다시"
                    + " 시도하세요. 요청은 그대로입니다.", e);
        }
    }

    // ── 적재와 함께 쓰는 것 (같은 트랜잭션에서 부른다) ──────────────

    /** 그 Pack 의 적재와 요청을 하나씩 하게 잠근다. 트랜잭션이 끝나면 풀린다. {@link PackLoader} 와 같은 열쇠다. */
    static void lock(JdbcTemplate jdbc, String packId) {
        jdbc.query("select pg_advisory_xact_lock(hashtext(?))", rs -> {
        }, "tabnit-pack:" + packId);
    }

    static Optional<PackLoadRequest> read(JdbcTemplate jdbc, String packId, int seq, boolean forUpdate) {
        // NUL 이 든 식별자의 요청은 있을 수 없다. 저장소에 묻지 않는다.
        if (packId.indexOf('\u0000') >= 0) {
            return Optional.empty();
        }
        return jdbc.query("select " + COLUMNS + " from pack_load_request where pack_id = ? and seq = ?"
                + (forUpdate ? " for update" : ""), (rs, row) -> row(rs), packId, seq).stream().findFirst();
    }

    static PackLoadRequest requirePending(Optional<PackLoadRequest> found, String packId, int seq) {
        PackLoadRequest request = found.orElseThrow(
                () -> new PackLoadRequestRejectedException(PackLoadRequestRejectedException.Reason.NOT_FOUND,
                        "Pack " + packId + " 의 적재 요청 " + seq + " 이 없습니다. 요청의 목록을 다시 받아 확인하세요."));
        if (request.status() != PackLoadRequest.Status.PENDING) {
            throw new PackLoadRequestRejectedException(PackLoadRequestRejectedException.Reason.NOT_PENDING,
                    "Pack " + packId + " 의 적재 요청 " + seq + " 은 이미 판정했습니다. 요청의 목록을 다시 받아 확인하세요.");
        }
        return request;
    }

    static void requireActor(String actor) {
        if (actor == null || actor.isBlank() || actor.codePointCount(0, actor.length()) > 200 || actor.indexOf('\u0000') >= 0) {
            throw new IllegalArgumentException("누가 했는지의 값이 틀렸습니다. 비어 있지 않은 200자 이하의 아이디를 넘기세요.");
        }
    }

    private static PackLoadRequest row(ResultSet rs) throws SQLException {
        OffsetDateTime decidedAt = rs.getObject("decided_at", OffsetDateTime.class);
        int loadSeq = rs.getInt("load_seq");
        Integer load = rs.wasNull() ? null : loadSeq;
        return new PackLoadRequest(rs.getString("pack_id"), rs.getInt("seq"),
                PackLoadRequest.Status.valueOf(rs.getString("status")), rs.getString("pack_version"),
                rs.getString("previous_version"), rs.getInt("change_count"),
                rs.getObject("requested_at", OffsetDateTime.class).toInstant(), rs.getString("requested_by"),
                decidedAt == null ? null : decidedAt.toInstant(), rs.getString("decided_by"), load,
                rs.getObject("rollback_to_seq", Integer.class));
    }
}
