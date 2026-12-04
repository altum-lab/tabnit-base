package com.altumlab.tabnit.link;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * 격리된 행을 읽는다 (카드 C-22, D5 5절 quarantined_row). 판정은 {@link EditionIngest#approve} 와
 * {@link EditionIngest#reject} 가 한다.
 *
 * <p>목록의 순서는 정해져 있다. 관계를 읽지 않으므로 조회 시점을 받지 않는다.
 */
public class QuarantinedRows {

    private static final String COLUMNS = """
            select q.id, q.pack_id, q.input_source_id, q.edition_id, e.edition_no, e.effective_date, q.row_no, q.item_key,
                   q.score, q.threshold, q.failed_attributes, q.cells, q.status, q.decided_by, q.decided_at, q.note,
                   q.released_edition_id, q.closed_by_edition_id, q.rule_id
              from quarantined_row q join edition e on e.id = q.edition_id
            """;

    private static final RowMapper<QuarantinedRowRecord> ROW = (rs, n) -> {
        OffsetDateTime decidedAt = rs.getObject("decided_at", OffsetDateTime.class);
        return new QuarantinedRowRecord(rs.getString("id"), rs.getString("pack_id"), rs.getString("input_source_id"),
                rs.getString("edition_id"), rs.getInt("edition_no"), rs.getObject("effective_date", java.time.LocalDate.class),
                rs.getInt("row_no"), rs.getString("item_key"), rs.getBigDecimal("score"), rs.getBigDecimal("threshold"),
                LinkOrder.parts(rs.getString("failed_attributes")), ReleasedRows.cellsOf(rs.getString("cells")),
                QuarantineStatus.valueOf(rs.getString("status")), rs.getString("decided_by"),
                decidedAt == null ? null : decidedAt.toInstant(), rs.getString("note"), rs.getString("released_edition_id"),
                rs.getString("closed_by_edition_id"), (Long) rs.getObject("rule_id"));
    };

    private final JdbcTemplate jdbc;

    public QuarantinedRows(DataSource dataSource) {
        Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다");
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /** 격리된 행의 식별자: 판의 식별자에 행 번호를 이은 것이다. */
    static String id(String editionId, int rowNo) {
        List<String> parts = new ArrayList<>(LinkOrder.parts(editionId));
        parts.add(Integer.toString(rowNo));
        return LinkOrder.join(parts);
    }

    /**
     * Pack 의 격리된 행.
     *
     * @param status 이 상태의 것만. null 이면 모두
     * @param offset 건너뛸 수. 0 이상
     * @param limit 돌려줄 수. 1 이상
     * @return 입력 자료의 식별자, 판 번호가 큰 것부터, 행 번호 순이다
     */
    public List<QuarantinedRowRecord> list(String packId, QuarantineStatus status, int offset, int limit) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        if (offset < 0 || limit < 1) {
            throw new IllegalArgumentException("건너뛸 수는 0 이상, 돌려줄 수는 1 이상이어야 합니다: " + offset + ", " + limit);
        }
        if (packId.indexOf('\u0000') >= 0) {
            return List.of();
        }
        return jdbc.query(COLUMNS + """
                 where q.pack_id = ? and (?::text is null or q.status = ?)
                 order by q.input_source_id collate "C", e.edition_no desc, q.row_no
                 offset ? limit ?
                """, ROW, packId, status == null ? null : status.name(), status == null ? null : status.name(), offset, limit);
    }

    /** {@link #list} 가 거르는 것의 전체 수. */
    public int count(String packId, QuarantineStatus status) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        if (packId.indexOf('\u0000') >= 0) {
            return 0;
        }
        Integer count = jdbc.queryForObject("""
                select count(*) from quarantined_row where pack_id = ? and (?::text is null or status = ?)
                """, Integer.class, packId, status == null ? null : status.name(), status == null ? null : status.name());
        return count == null ? 0 : count;
    }

    /** 격리된 행 하나. 없으면 비어 있다. */
    public Optional<QuarantinedRowRecord> find(String id) {
        Objects.requireNonNull(id, "격리된 행의 식별자는 반드시 있어야 합니다");
        if (id.indexOf('\u0000') >= 0) {
            return Optional.empty();
        }
        return jdbc.query(COLUMNS + " where q.id = ?", ROW, id).stream().findFirst();
    }

    /** 판 하나에서 격리된 행. 행 번호 순이다. */
    public List<QuarantinedRowRecord> ofEdition(String editionId) {
        Objects.requireNonNull(editionId, "판의 식별자는 반드시 있어야 합니다");
        if (editionId.indexOf('\u0000') >= 0) {
            return List.of();
        }
        return jdbc.query(COLUMNS + " where q.edition_id = ? order by q.row_no", ROW, editionId);
    }

    static QuarantinedRowRecord require(JdbcTemplate jdbc, String id) {
        return jdbc.query(COLUMNS + " where q.id = ?", ROW, id)
            .stream()
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("격리된 행 " + id + " 을(를) 읽지 못했습니다."));
    }
}
