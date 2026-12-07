package com.altumlab.tabnit.common;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 감사 기록 (D5 7절 audit_log): 누가, 언제, 무엇을 조회하거나 바꿨는지와 그 결과를 한 곳에 남긴다.
 *
 * <p>더하기만 한다. 고치거나 지우는 길이 없다 (D2 AD-276). 한 줄은 남기는 즉시 저장된다: 부른 쪽의 일이 뒤에 실패해도
 * 남긴 줄은 남는다.
 *
 * <p>요청에서 온 값이 그대로 들어오므로, 저장할 수 없는 글자와 너무 긴 값은 여기서 다듬는다. 그런 값 때문에 기록을 못 해
 * 요청이 실패하는 일이 없게 한다. 현재 시각을 읽지 않는다. 언제인지는 밖에서 받는다.
 */
public class AuditLog {

    /** 줄마다 담는 길이의 한도. 글자(코드 포인트)의 수다. 넘으면 자르고 끝에 표시를 둔다. */
    static final int MAX_ACTOR_LENGTH = 200;

    static final int MAX_ACTION_LENGTH = 100;

    static final int MAX_TARGET_LENGTH = 1000;

    static final int MAX_DETAIL_LENGTH = 4000;

    /** 잘랐다는 표시. */
    private static final String CUT = "…";

    private final JdbcTemplate jdbc;

    /** 나눠 읽을 때 전체 수와 그 쪽을 한 시점의 것으로 읽는다. 줄을 남기는 일({@link #record})은 이 안에서 하지 않는다. */
    private final TransactionTemplate snapshot;

    /**
     * 줄을 남기는 일은 저만의 트랜잭션에서 한다 (부른 쪽이 트랜잭션 안이어도 따로다, AD-273). 그 안에서 체인의 끝을
     * 붙들고 앞 줄의 해시를 읽어 잇는다 (AD-445).
     */
    private final TransactionTemplate append;

    /** 체인을 처음부터 훑을 때 쓴다. 줄을 한꺼번에 올리지 않고 나눠 받는다. */
    private final JdbcTemplate scan;

    /** 체인의 끝에 줄을 잇는 동안 붙드는 잠금의 번호. 이 저장소에서 감사 기록만 쓴다. */
    private static final long CHAIN_LOCK = 7_411_270_001L;

    private static final int SCAN_FETCH_SIZE = 1000;

    /** 감사 기록의 열쇠의 가장 짧은 길이 (바이트). */
    public static final int MIN_KEY_BYTES = 32;

    /** 이 설치의 감사 기록의 열쇠 (D2 AD-575). 없으면 null: 새 줄을 서명하지 않는다. */
    private final byte[] key;

    /** 열쇠 없이: 새 줄을 서명하지 않는다. 서명한 줄이 이미 있는 저장소에는 줄을 잇지 못한다. */
    public AuditLog(DataSource dataSource) {
        this(dataSource, null);
    }

    /**
     * @param key 이 설치의 감사 기록의 열쇠. null 이면 서명하지 않는다. 있으면 {@link #MIN_KEY_BYTES} 바이트 이상이어야 한다
     */
    public AuditLog(DataSource dataSource, byte[] key) {
        if (key != null && key.length < MIN_KEY_BYTES) {
            throw new IllegalArgumentException("감사 기록의 열쇠가 너무 짧습니다 (" + MIN_KEY_BYTES + "바이트 이상이어야 합니다).");
        }
        this.key = key == null ? null : key.clone();
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다"));
        this.snapshot = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.append = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.append.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        // 끝을 붙든 뒤에 읽는 앞 줄이 그때의 것이어야 한다. 더 높은 격리 수준이면 붙들기 전의 끝을 읽는다.
        this.append.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.scan = new JdbcTemplate(dataSource);
        this.scan.setFetchSize(SCAN_FETCH_SIZE);
    }

    /** 새 줄을 열쇠로 서명하는가 (D2 AD-575). */
    public boolean signs() {
        return key != null;
    }

    /** 같은 열쇠로 다른 저장소의 감사 기록을 다룬다 (복원해 본 저장소 따위). */
    public AuditLog on(DataSource other) {
        return new AuditLog(other, key);
    }

    /**
     * 한 줄을 남긴다.
     *
     * @return 남긴 줄의 식별자
     * @throws AuditLogException 남기지 못했을 때. 부른 쪽은 하려던 일을 하지 않는다
     */
    public long record(AuditEntry entry) {
        Objects.requireNonNull(entry, "남길 내용은 반드시 있어야 합니다");
        String actor = clean(entry.actor(), MAX_ACTOR_LENGTH);
        String action = clean(entry.action(), MAX_ACTION_LENGTH);
        String target = clean(entry.target(), MAX_TARGET_LENGTH);
        String detail = clean(entry.detail(), MAX_DETAIL_LENGTH);
        String storedActor = actor == null || actor.isEmpty() ? null : actor;
        // 저장소는 마이크로초까지 담는다. 담기는 값으로 해시를 계산한다.
        Instant occurredAt = entry.occurredAt().truncatedTo(ChronoUnit.MICROS);
        try {
            Long id = append.execute(status -> {
                // 체인의 끝을 붙든다: 함께 남기는 요청들이 한 줄로 선다. 트랜잭션이 끝나면 풀린다.
                jdbc.query("select pg_advisory_xact_lock(?)", rs -> null, CHAIN_LOCK);
                String[] end = jdbc.query("select hash, hash_version from audit_log order by id desc limit 1",
                        rs -> rs.next() ? new String[] { rs.getString(1), Integer.toString(rs.getInt(2)) }
                                : new String[] { AuditChain.GENESIS, Integer.toString(AuditChain.PLAIN) });
                String previous = end[0];
                if (key == null && Integer.parseInt(end[1]) == AuditChain.SIGNED) {
                    // 서명한 줄 뒤에 서명하지 않은 줄을 잇지 않는다: 열쇠를 잃은 설치가 조용히 옛 법으로 돌아가지 않는다.
                    throw new AuditLogException("감사 기록의 열쇠가 없어 감사 기록을 남기지 못했습니다. 이 저장소의 감사 기록은 열쇠로"
                            + " 서명되어 있습니다: 설치 폴더의 .env 에 TABNIT_AUDIT_KEY 를 앞서 쓰던 값으로 되돌려 놓으세요.", null);
                }
                // 일련번호가 해시에 들어가므로 먼저 받는다. 붙든 채로 받으니 번호의 차례가 체인의 차례다.
                Long next = jdbc.queryForObject("select nextval(pg_get_serial_sequence('audit_log', 'id'))", Long.class);
                if (next == null) {
                    throw new AuditLogException("감사 기록의 일련번호를 받지 못했습니다. 저장소의 상태를 확인하세요.", null);
                }
                String hash = key == null
                        ? AuditChain.hash(previous, next, occurredAt, storedActor, action, target, entry.asOf(),
                                entry.outcome().name(), entry.httpStatus(), detail, entry.startedId())
                        : AuditChain.signedHash(key, previous, next, occurredAt, storedActor, action, target, entry.asOf(),
                                entry.outcome().name(), entry.httpStatus(), detail, entry.startedId());
                jdbc.update(connection -> {
                    PreparedStatement statement = connection.prepareStatement("""
                            insert into audit_log
                                (id, occurred_at, actor, action, target, as_of, outcome, http_status, detail, started_id,
                                 prev_hash, hash, hash_version)
                            overriding system value
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """);
                    statement.setLong(1, next);
                    statement.setObject(2, OffsetDateTime.ofInstant(occurredAt, ZoneOffset.UTC));
                    statement.setString(3, storedActor);
                    statement.setString(4, action);
                    statement.setString(5, target);
                    if (entry.asOf() == null) {
                        statement.setNull(6, Types.DATE);
                    }
                    else {
                        statement.setObject(6, entry.asOf());
                    }
                    statement.setString(7, entry.outcome().name());
                    if (entry.httpStatus() == null) {
                        statement.setNull(8, Types.INTEGER);
                    }
                    else {
                        statement.setInt(8, entry.httpStatus());
                    }
                    statement.setString(9, detail);
                    if (entry.startedId() == null) {
                        statement.setNull(10, Types.BIGINT);
                    }
                    else {
                        statement.setLong(10, entry.startedId());
                    }
                    statement.setString(11, previous);
                    statement.setString(12, hash);
                    statement.setInt(13, key == null ? AuditChain.PLAIN : AuditChain.SIGNED);
                    return statement;
                });
                return next;
            });
            if (id == null) {
                throw new AuditLogException("감사 기록을 남겼는데 식별자를 받지 못했습니다. 저장소의 상태를 확인하세요.", null);
            }
            return id;
        }
        catch (DataAccessException | TransactionException e) {
            throw new AuditLogException("감사 기록을 남기지 못했습니다. 저장소의 상태를 확인하세요.", e);
        }
    }

    private static AuditChainCheck broken(long checked, Long lastId, String lastHash, long brokenId, AuditChainBreak reason,
            long signed, boolean lastSigned, Long firstSigned) {
        return new AuditChainCheck(false, checked, lastId, lastHash, brokenId, reason, signed, lastSigned, firstSigned);
    }

    /**
     * 해시 체인을 처음부터 검증한다 (카드 E-27, D2 AD-445). 읽기만 한다: 줄을 더하지 않는다.
     *
     * <p>일련번호 순으로 줄마다 둘을 본다. 적어 둔 앞 줄의 해시가 실제 앞 줄의 해시와 같은가 (첫 줄은 정해 둔 처음
     * 값), 내용으로 다시 계산한 해시가 적어 둔 해시와 같은가. 처음 어긋난 줄에서 멈춘다. 한 시점의 것으로 읽는다.
     *
     * <p>알 수 없는 것: 맨 끝의 줄들이 지워진 것 (남은 줄은 서로 이어져 있다). 답의 마지막 줄의 번호와 해시를 밖에
     * 적어 두고 다음에 견준다. 서명하지 않은 줄 (열쇠 없는 해시)만 있는 저장소는 줄과 해시를 처음부터 모두 다시 계산해
     * 넣은 것도 이것으로만 안다. 열쇠로 서명한 줄 (D2 AD-575)은 열쇠 없이 다시 만들 수 없다: 서명한 줄과 그 앞의 줄을 고치면
     * 어긋난 줄로 나온다. 서명한 줄은 그 설치의 열쇠가 있어야 본다 (없으면 KEY_MISSING). <b>모든 줄을 서명하지 않은 줄로
     * 바꿔 처음부터 다시 이은 것은 이것만으로는 모른다</b> (열쇠를 막 넣은 저장소와 같아 보인다): 답의 서명한 첫 줄의 번호를
     * 밖에 적어 두고 견준다.
     *
     * @throws AuditLogException 읽지 못했을 때
     */
    public AuditChainCheck verify() {
        try {
            return snapshot.execute(status -> scan.query("""
                    select id, occurred_at, actor, action, target, as_of, outcome, http_status, detail, started_id,
                           prev_hash, hash, hash_version
                    from audit_log
                    order by id
                    """, rs -> {
                long checked = 0;
                long signed = 0;
                boolean lastSigned = false;
                Long firstSigned = null;
                Long lastId = null;
                String lastHash = null;
                while (rs.next()) {
                    long id = rs.getLong("id");
                    String expectedPrevious = lastHash == null ? AuditChain.GENESIS : lastHash;
                    if (!expectedPrevious.equals(rs.getString("prev_hash"))) {
                        return broken(checked, lastId, lastHash, id, AuditChainBreak.PREVIOUS_MISMATCH, signed, lastSigned, firstSigned);
                    }
                    boolean signedRow = rs.getInt("hash_version") == AuditChain.SIGNED;
                    if (!signedRow && lastSigned) {
                        // 서명한 줄 뒤의 서명하지 않은 줄: 열쇠 없이 이어 붙인 줄이다 (D2 AD-575).
                        return broken(checked, lastId, lastHash, id, AuditChainBreak.UNSIGNED_AFTER_SIGNED, signed, lastSigned, firstSigned);
                    }
                    if (signedRow && key == null) {
                        return broken(checked, lastId, lastHash, id, AuditChainBreak.KEY_MISSING, signed, lastSigned, firstSigned);
                    }
                    // 날짜는 저장소의 달력 그대로 읽는다. java.sql.Date 를 거치면 옛 달력으로 바뀌어 1582 년 10 월의
                    // 열흘과 그 앞의 날짜가 달라진다.
                    LocalDate asOf = rs.getObject("as_of", LocalDate.class);
                    int statusCode = rs.getInt("http_status");
                    Integer httpStatus = rs.wasNull() ? null : statusCode;
                    long started = rs.getLong("started_id");
                    Long startedId = rs.wasNull() ? null : started;
                    String computed;
                    try {
                        Instant occurredAt = rs.getObject("occurred_at", OffsetDateTime.class).toInstant();
                        computed = signedRow
                                ? AuditChain.signedHash(key, expectedPrevious, id, occurredAt, rs.getString("actor"),
                                        rs.getString("action"), rs.getString("target"), asOf, rs.getString("outcome"),
                                        httpStatus, rs.getString("detail"), startedId)
                                : AuditChain.hash(expectedPrevious, id, occurredAt, rs.getString("actor"),
                                        rs.getString("action"), rs.getString("target"), asOf, rs.getString("outcome"),
                                        httpStatus, rs.getString("detail"), startedId);
                    }
                    catch (ArithmeticException | DateTimeException e) {
                        // 제품이 남길 수 없는 값(끝없는 시각 따위)으로 고쳐진 줄이다. 셀 수 없으니 해시가 같을 수 없다:
                        // 오류로 끝내지 않고 이 줄을 알린다.
                        return broken(checked, lastId, lastHash, id, AuditChainBreak.CONTENT_MISMATCH, signed, lastSigned, firstSigned);
                    }
                    String stored = rs.getString("hash");
                    // 견주는 시간이 맞은 글자의 수에 달라지지 않게 한다 (서명한 해시를 한 글자씩 맞춰 보지 못하게).
                    if (stored == null || !java.security.MessageDigest.isEqual(
                            computed.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                            stored.getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
                        return broken(checked, lastId, lastHash, id, AuditChainBreak.CONTENT_MISMATCH, signed, lastSigned, firstSigned);
                    }
                    checked++;
                    if (signedRow) {
                        signed++;
                        if (firstSigned == null) {
                            firstSigned = id;
                        }
                    }
                    lastSigned = signedRow;
                    lastId = id;
                    lastHash = stored;
                }
                return new AuditChainCheck(true, checked, lastId, lastHash, null, null, signed, lastSigned, firstSigned);
            }));
        }
        catch (DataAccessException | TransactionException e) {
            throw new AuditLogException("감사 기록을 읽지 못했습니다. 저장소의 상태를 확인하세요.", e);
        }
    }

    /** 가장 최근에 남긴 줄의 식별자. 아직 한 줄도 없으면 0. */
    public long lastId() {
        try {
            Long id = jdbc.queryForObject("select coalesce(max(id), 0) from audit_log", Long.class);
            return id == null ? 0 : id;
        }
        catch (DataAccessException e) {
            throw new AuditLogException("감사 기록을 읽지 못했습니다. 저장소의 상태를 확인하세요.", e);
        }
    }

    /** 그 식별자보다 뒤에 남긴 줄을 식별자 순으로 읽는다. */
    public List<AuditRecord> after(long id) {
        try {
            return jdbc.query("""
                    select id, occurred_at, actor, action, target, as_of, outcome, http_status, detail, started_id
                    from audit_log
                    where id > ?
                    order by id
                    """, AuditLog::toRecord, id);
        }
        catch (DataAccessException e) {
            throw new AuditLogException("감사 기록을 읽지 못했습니다. 저장소의 상태를 확인하세요.", e);
        }
    }

    /**
     * 조건에 맞는 줄을 나눠 읽는다 (카드 E-22, D2 AD-414). 읽기만 한다: 줄을 더하지 않는다.
     *
     * <p>순서는 일련번호의 내림차순이다 (가장 최근에 남긴 것부터). 일련번호는 유일하므로 동률이 없다.
     * 전체 수와 그 쪽을 한 시점의 것으로 읽는다 (읽기 전용, REPEATABLE READ). 부르는 쪽이 이미 트랜잭션 안이면 그
     * 트랜잭션에 들어 그 격리 수준을 따른다.
     *
     * @param filter 거르는 조건. 거르지 않으려면 {@link AuditFilter#NONE}
     * @param offset 건너뛸 수. 0 이상. 전체 수와 같거나 크면 빈 목록이다
     * @param limit 한 번에 받을 수. 1 이상. 위쪽 한도는 부르는 쪽이 정한다
     * @return 그 쪽의 줄과, 나누기 전의 전체 수
     * @throws AuditLogException 읽지 못했을 때
     * @throws IllegalArgumentException 나누는 값이 틀렸을 때
     */
    public AuditPage page(AuditFilter filter, int offset, int limit) {
        Objects.requireNonNull(filter, "거르는 조건은 반드시 있어야 합니다. 거르지 않으려면 AuditFilter.NONE 을 넘깁니다");
        if (offset < 0) {
            throw new IllegalArgumentException("건너뛸 수는 0 이상이어야 합니다. 받은 값: " + offset + ".");
        }
        if (limit < 1) {
            throw new IllegalArgumentException("한 번에 받을 수는 1 이상이어야 합니다. 받은 값: " + limit + ".");
        }
        // 준 조건만 붙인다. 붙이는 차례는 정해져 있다.
        StringBuilder where = new StringBuilder();
        List<Object> arguments = new ArrayList<>();
        if (filter.actor() != null) {
            where.append(" and actor = ?");
            // 남길 때와 같은 법으로 다듬어 견준다 (제어 문자는 빈칸, 긴 값은 자른다). 그대로 견주면 다듬어 남긴 줄을
            // 영영 찾지 못한다.
            arguments.add(clean(filter.actor(), MAX_ACTOR_LENGTH));
        }
        if (filter.action() != null) {
            where.append(" and action = ?");
            arguments.add(clean(filter.action(), MAX_ACTION_LENGTH));
        }
        if (filter.outcome() != null) {
            where.append(" and outcome = ?");
            arguments.add(filter.outcome().name());
        }
        if (filter.from() != null) {
            where.append(" and occurred_at >= ?");
            arguments.add(OffsetDateTime.ofInstant(filter.from(), ZoneOffset.UTC));
        }
        if (filter.to() != null) {
            where.append(" and occurred_at < ?");
            arguments.add(OffsetDateTime.ofInstant(filter.to(), ZoneOffset.UTC));
        }
        if (filter.maxId() != null) {
            where.append(" and id <= ?");
            arguments.add(filter.maxId());
        }
        String count = "select count(*) from audit_log where true" + where;
        String page = """
                select id, occurred_at, actor, action, target, as_of, outcome, http_status, detail, started_id
                from audit_log
                where true""" + where + "\norder by id desc\nlimit ? offset ?";
        List<Object> pageArguments = new ArrayList<>(arguments);
        pageArguments.add(limit);
        pageArguments.add(offset);
        try {
            // 전체 수와 그 쪽은 한 시점의 것으로 읽는다. 따로 읽으면 그 사이에 줄이 늘어 수와 목록이 어긋날 수 있다.
            return snapshot.execute(status -> {
                Integer total = jdbc.queryForObject(count, Integer.class, arguments.toArray());
                List<AuditRecord> records = jdbc.query(page, AuditLog::toRecord, pageArguments.toArray());
                return new AuditPage(records, total == null ? 0 : total);
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new AuditLogException("감사 기록을 읽지 못했습니다. 저장소의 상태를 확인하세요.", e);
        }
    }

    private static AuditRecord toRecord(ResultSet rs, int rowNum) throws SQLException {
        // 날짜는 저장소의 달력 그대로 읽는다. java.sql.Date 를 거치면 옛 달력으로 바뀌어 1582 년 10 월의 열흘이 밀린다.
        LocalDate asOf = rs.getObject("as_of", LocalDate.class);
        int status = rs.getInt("http_status");
        Integer httpStatus = rs.wasNull() ? null : status;
        long started = rs.getLong("started_id");
        Long startedId = rs.wasNull() ? null : started;
        return new AuditRecord(rs.getLong("id"), rs.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                rs.getString("actor"), rs.getString("action"), rs.getString("target"),
                asOf, AuditOutcome.valueOf(rs.getString("outcome")), httpStatus,
                rs.getString("detail"), startedId);
    }

    /**
     * 저장할 수 있는 글자로 다듬고 한도에 맞춰 자른다. 제어 글자(널 글자, 줄바꿈, 탭 등)는 빈칸으로, 짝 없는 대리 문자는
     * 대체 글자로 바꾼다. 한 줄의 기록이 여러 줄로 보이거나 저장을 막지 않게 한다.
     */
    private static String clean(String text, int maxLength) {
        if (text == null) {
            return null;
        }
        StringBuilder out = new StringBuilder(Math.min(text.length(), maxLength + 1));
        int count = 0;
        int total = text.codePointCount(0, text.length());
        for (int i = 0; i < text.length();) {
            if (count == maxLength - 1 && total > maxLength) {
                out.append(CUT);
                break;
            }
            int codePoint = text.codePointAt(i);
            i += Character.charCount(codePoint);
            if (Character.isISOControl(codePoint)) {
                out.append(' ');
            }
            else if (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE) {
                out.append('�');
            }
            else {
                out.appendCodePoint(codePoint);
            }
            count++;
        }
        return out.toString();
    }
}
