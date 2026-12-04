package com.altumlab.tabnit.link;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * 남긴 판정을 읽고 끈다 (카드 C-29, D3 6절 "품질 게이트", D2 AD-531).
 *
 * <p>남기는 일은 판정과 함께 한다 ({@link EditionIngest#approve}, {@link EditionIngest#reject}). 지우지 않는다: 끈다.
 * 현재 시각을 읽지 않는다: 끈 때는 밖에서 받는다.
 */
public class QuarantineRules {

    private static final String COLUMNS = """
            select r.id, r.pack_id, r.input_source_id, r.item_key, r.decision, r.source_row_id, r.created_by, r.created_at,
                   r.active, r.disabled_by, r.disabled_at,
                   (select count(*) from quarantined_row q where q.rule_id = r.id) as applied_count
              from quarantine_rule r
            """;

    private static final RowMapper<QuarantineRule> ROW = (rs, n) -> {
        OffsetDateTime disabledAt = rs.getObject("disabled_at", OffsetDateTime.class);
        return new QuarantineRule(rs.getLong("id"), rs.getString("pack_id"), rs.getString("input_source_id"),
                rs.getString("item_key"), QuarantineStatus.valueOf(rs.getString("decision")), rs.getString("source_row_id"),
                rs.getString("created_by"), rs.getObject("created_at", OffsetDateTime.class).toInstant(), rs.getBoolean("active"),
                rs.getString("disabled_by"), disabledAt == null ? null : disabledAt.toInstant(), rs.getInt("applied_count"));
    };

    private final JdbcTemplate jdbc;

    public QuarantineRules(DataSource dataSource) {
        Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다");
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /**
     * Pack 의 남긴 판정. 최근에 남긴 것부터다 (번호의 내림차순). 끈 것도 든다.
     *
     * @param offset 건너뛸 수. 0 이상
     * @param limit 돌려줄 수. 1 이상
     */
    public List<QuarantineRule> list(String packId, int offset, int limit) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        if (offset < 0 || limit < 1) {
            throw new IllegalArgumentException("건너뛸 수는 0 이상, 돌려줄 수는 1 이상이어야 합니다: " + offset + ", " + limit);
        }
        if (packId.indexOf('\u0000') >= 0) {
            return List.of();
        }
        return jdbc.query(COLUMNS + " where r.pack_id = ? order by r.id desc offset ? limit ?", ROW, packId, offset, limit);
    }

    /** {@link #list} 의 전체 수. */
    public int count(String packId) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        if (packId.indexOf('\u0000') >= 0) {
            return 0;
        }
        Integer count = jdbc.queryForObject("select count(*) from quarantine_rule where pack_id = ?", Integer.class, packId);
        return count == null ? 0 : count;
    }

    /** 남긴 판정 하나. 없으면 비어 있다. */
    public Optional<QuarantineRule> find(long id) {
        return jdbc.query(COLUMNS + " where r.id = ?", ROW, id).stream().findFirst();
    }

    /**
     * 남긴 판정을 끈다. 그때부터 그 행은 다시 격리되어 사람이 본다. 이미 자동으로 처리한 행은 그대로다.
     *
     * @throws QuarantineDecisionRejectedException 그런 것이 없거나 이미 꺼져 있을 때
     * @throws IllegalArgumentException 끈 사람이 없을 때
     */
    public QuarantineRule disable(long id, String disabledBy, Instant disabledAt) {
        Objects.requireNonNull(disabledAt, "끈 때는 반드시 있어야 합니다");
        if (disabledBy == null || disabledBy.isBlank() || disabledBy.indexOf('\u0000') >= 0) {
            throw new IllegalArgumentException("끈 사람이 없거나 저장할 수 없는 글자가 있습니다.");
        }
        int changed = jdbc.update("update quarantine_rule set active = false, disabled_by = ?, disabled_at = ? where id = ? and active",
                disabledBy, OffsetDateTime.ofInstant(disabledAt.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC), id);
        if (changed == 0) {
            if (find(id).isEmpty()) {
                throw new QuarantineDecisionRejectedException("RULE_NOT_FOUND", null, "그런 남긴 판정이 없습니다. 번호를 확인하세요.");
            }
            throw new QuarantineDecisionRejectedException("RULE_ALREADY_DISABLED", null,
                    "이미 꺼져 있는 남긴 판정입니다. 목록을 다시 읽어 확인하세요.");
        }
        return find(id).orElseThrow(() -> new IllegalStateException("남긴 판정 " + id + " 을(를) 읽지 못했습니다."));
    }

    // ── 판을 넣을 때와 판정할 때 쓰는 것 (이 모듈 안에서만) ───────────────────

    /** 행의 칸을 적은 글의 지문. 글자까지 같은 행에만 같은 값이다. */
    static String cellsHash(String cells) {
        return LinkHash.sha256Hex(cells.getBytes(StandardCharsets.UTF_8));
    }

    /** 남긴 판정을 찾는 열쇠: 항목의 키와 칸의 지문. */
    static String key(String itemKey, String cellsHash) {
        return LinkOrder.join(List.of(itemKey, cellsHash));
    }

    /**
     * 켜져 있는 남긴 판정 하나를 판을 넣을 때 쓰는 모양으로.
     *
     * @param approve 승인인가 (아니면 반려)
     */
    record Known(long id, boolean approve) {
    }

    /** 그 입력 자료의 켜져 있는 남긴 판정. 열쇠 ({@link #key})로 찾는다. 켜져 있는 것은 열쇠마다 하나다. */
    static TreeMap<String, Known> active(JdbcTemplate jdbc, String packId, String inputSourceId) {
        TreeMap<String, Known> known = new TreeMap<>(LinkOrder.STRINGS);
        jdbc.query("""
                select id, item_key, cells_hash, decision from quarantine_rule
                 where pack_id = ? and input_source_id = ? and active order by id
                """, rs -> {
            known.put(key(rs.getString("item_key"), rs.getString("cells_hash")),
                    new Known(rs.getLong("id"), "APPROVED".equals(rs.getString("decision"))));
        }, packId, inputSourceId);
        return known;
    }

    /**
     * 사람이 판정한 행으로 남긴 판정을 만든다. 같은 키와 같은 값에 켜져 있는 것이 이미 있으면 그것을 끄고 새로 만든다
     * (어느 판정을 따를지가 갈리지 않게). 판정과 같은 트랜잭션에서 부른다.
     */
    static QuarantineRule remember(JdbcTemplate jdbc, QuarantinedRowRecord row, String cells, boolean approve, String createdBy,
            Instant createdAt) {
        String hash = cellsHash(cells);
        OffsetDateTime at = OffsetDateTime.ofInstant(createdAt.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
        jdbc.update("""
                update quarantine_rule set active = false, disabled_by = ?, disabled_at = ?
                 where pack_id = ? and input_source_id = ? and item_key = ? and cells_hash = ? and active
                """, createdBy, at, row.packId(), row.inputSourceId(), row.itemKey(), hash);
        Long id = jdbc.queryForObject("""
                insert into quarantine_rule (pack_id, input_source_id, item_key, cells_hash, decision, source_row_id, created_by,
                                             created_at)
                values (?, ?, ?, ?, ?, ?, ?, ?) returning id
                """, Long.class, row.packId(), row.inputSourceId(), row.itemKey(), hash, approve ? "APPROVED" : "REJECTED",
                row.id(), createdBy, at);
        return jdbc.query(COLUMNS + " where r.id = ?", ROW, id).stream().findFirst()
            .orElseThrow(() -> new IllegalStateException("남긴 판정을 읽지 못했습니다."));
    }
}
