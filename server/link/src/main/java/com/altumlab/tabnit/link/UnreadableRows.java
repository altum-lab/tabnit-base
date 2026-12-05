package com.altumlab.tabnit.link;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 읽지 못한 행을 읽고, 사람의 확인으로 닫는다 (카드 C-37, D5 5절 unreadable_row_ack, D2 AD-562).
 *
 * <p>읽지 못해 건너뛴 행은 그 판의 알림 (SKIPPED_ROW)으로 이미 저장되어 있다. 여기서는 그것을 행마다 하나로 읽는다: 따로
 * 옮겨 적지 않는다. 상태는 읽을 때 정한다: 확인한 기록이 있으면 확인됨, 없고 같은 입력 자료에 뒤의 전체 판이 있으면 닫힘,
 * 둘 다 아니면 기다린다. 변경 묶음은 닫지 않는다: 담긴 행만 다시 판단하고, 읽지 못한 행은 키로 맞춰 볼 수 없다.
 *
 * <p>목록의 순서는 정해져 있다. 관계를 읽지 않으므로 조회 시점을 받지 않는다. 현재 시각을 읽지 않는다.
 */
public class UnreadableRows {

    /** 읽지 못한 행마다 한 줄. 상태와 닫은 판을 함께 낸다. */
    private static final String ROWS = """
            select u.pack_id, u.input_source_id, u.edition_id, u.edition_no, u.effective_date, u.row_no, u.acknowledged_by,
                   u.acknowledged_at, u.note, u.status, case when u.status = 'SUPERSEDED' then u.next_full_edition_id end as closed_by
              from (select e.pack_id, e.input_source_id, e.id as edition_id, e.edition_no, e.effective_date, r.row_no,
                           a.acknowledged_by, a.acknowledged_at, a.note, x.next_full_edition_id,
                           case when a.edition_id is not null then 'ACKNOWLEDGED'
                                when x.next_full_edition_id is not null then 'SUPERSEDED'
                                else 'PENDING' end as status
                      from (select distinct n.edition_id, n.row_no from edition_notice n where n.kind = 'SKIPPED_ROW') r
                      join edition e on e.id = r.edition_id
                      left join unreadable_row_ack a on a.edition_id = r.edition_id and a.row_no = r.row_no
                      left join lateral (select f.id as next_full_edition_id
                                           from edition f
                                          where f.pack_id = e.pack_id and f.input_source_id = e.input_source_id
                                            and f.edition_no > e.edition_no and f.kind = 'FULL'
                                          order by f.edition_no
                                          limit 1) x on true) u
            """;

    private final JdbcTemplate jdbc;

    private final TransactionTemplate transaction;

    public UnreadableRows(DataSource dataSource) {
        Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다");
        this.jdbc = new JdbcTemplate(dataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    /**
     * Pack 의 읽지 못한 행.
     *
     * @param status 이 상태의 것만. null 이면 모두
     * @param offset 건너뛸 수. 0 이상
     * @param limit 돌려줄 수. 1 이상
     * @return 입력 자료의 식별자, 판 번호가 큰 것부터, 행 번호 순이다
     */
    public List<UnreadableRow> list(String packId, UnreadableRow.Status status, int offset, int limit) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        if (offset < 0 || limit < 1) {
            throw new IllegalArgumentException("건너뛸 수는 0 이상, 돌려줄 수는 1 이상이어야 합니다: " + offset + ", " + limit);
        }
        if (packId.indexOf('\u0000') >= 0) {
            return List.of();
        }
        String only = status == null ? null : status.name();
        return jdbc.query(ROWS + """
                 where u.pack_id = ? and (?::text is null or u.status = ?)
                 order by u.input_source_id collate "C", u.edition_no desc, u.row_no
                 offset ? limit ?
                """, row(), packId, only, only, offset, limit);
    }

    /** {@link #list} 가 거르는 것의 전체 수. */
    public int count(String packId, UnreadableRow.Status status) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        if (packId.indexOf('\u0000') >= 0) {
            return 0;
        }
        String only = status == null ? null : status.name();
        Integer count = jdbc.queryForObject("select count(*) from (" + ROWS + " where u.pack_id = ? and (?::text is null or u.status = ?)) c",
                Integer.class, packId, only, only);
        return count == null ? 0 : count;
    }

    /** 읽지 못한 행 하나. 없으면 (그런 판이 없다, 그 행은 건너뛴 행이 아니다, 식별자의 모양이 틀렸다) 비어 있다. */
    public Optional<UnreadableRow> find(String id) {
        Objects.requireNonNull(id, "읽지 못한 행의 식별자는 반드시 있어야 합니다");
        Place place = Place.of(id);
        if (place == null) {
            return Optional.empty();
        }
        return jdbc.query(ROWS + " where u.edition_id = ? and u.row_no = ?", row(), place.editionId(), place.rowNo()).stream().findFirst();
    }

    /**
     * 읽지 못한 행을 확인해 닫는다. 행을 넣지 않는다: 확인했다는 것만 남긴다. 기다리는 행만 확인할 수 있다.
     *
     * @param acknowledgedBy 누가 확인했는가. 비어 있을 수 없다
     * @param note 사유. 없어도 된다. 비어 있으면 없는 것으로 남긴다
     * @param acknowledgedAt 언제 확인했는가. 밖에서 받는다. 마이크로초까지 남긴다
     * @return 확인한 뒤의 그 행
     * @throws UnreadableRowRejectedException NOT_FOUND (그런 읽지 못한 행이 없다), ALREADY_CLOSED (이미 확인했거나 닫혔다)
     */
    public UnreadableRow acknowledge(String id, String acknowledgedBy, String note, Instant acknowledgedAt) {
        Objects.requireNonNull(id, "읽지 못한 행의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(acknowledgedAt, "확인한 때는 반드시 있어야 합니다");
        if (acknowledgedBy == null || acknowledgedBy.isBlank() || acknowledgedBy.indexOf('\u0000') >= 0) {
            throw new IllegalArgumentException("누가 확인했는지는 반드시 있어야 합니다");
        }
        String kept = note == null || note.isBlank() ? null : note;
        Place place = Place.of(id);
        // 거부는 트랜잭션 밖에서 던진다: 안에서 던지면 부르는 쪽의 트랜잭션까지 되돌려야 하는 것으로 표시된다.
        Object outcome = transaction.execute(tx -> {
            if (place == null) {
                return notFound();
            }
            // 그 판을 잠근다: 확인하는 사이에 같은 행을 두 번 적지 않는다.
            List<String> locked = jdbc.queryForList("select id from edition where id = ? for update", String.class, place.editionId());
            Optional<UnreadableRow> now = locked.isEmpty() ? Optional.empty() : find(id);
            if (now.isEmpty()) {
                return notFound();
            }
            if (now.get().status() != UnreadableRow.Status.PENDING) {
                return alreadyClosed(now.get().status());
            }
            try {
                jdbc.update("""
                        insert into unreadable_row_ack (edition_id, row_no, acknowledged_by, acknowledged_at, note)
                        values (?, ?, ?, ?, ?)
                        """, place.editionId(), place.rowNo(), acknowledgedBy,
                        OffsetDateTime.ofInstant(acknowledgedAt.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC), kept);
            }
            catch (DuplicateKeyException e) {
                return alreadyClosed(UnreadableRow.Status.ACKNOWLEDGED);
            }
            return find(id).orElseThrow(() -> new IllegalStateException("방금 확인한 읽지 못한 행 " + id + " 을(를) 읽지 못했습니다."));
        });
        if (outcome instanceof UnreadableRowRejectedException rejected) {
            throw rejected;
        }
        return (UnreadableRow) outcome;
    }

    private RowMapper<UnreadableRow> row() {
        return (rs, n) -> {
            String editionId = rs.getString("edition_id");
            int rowNo = rs.getInt("row_no");
            Timestamp acknowledgedAt = rs.getTimestamp("acknowledged_at");
            // 까닭은 그 판의 알림 그대로다. 매겨진 번호 순이다.
            List<IngestNotice> reasons = jdbc.query("""
                    select kind, row_no, code, subject, detail
                      from edition_notice
                     where edition_id = ? and row_no = ? and kind = 'SKIPPED_ROW'
                     order by notice_no
                    """, (inner, m) -> new IngestNotice(inner.getString("kind"), inner.getInt("row_no"), inner.getString("code"),
                    inner.getString("subject"), inner.getString("detail")), editionId, rowNo);
            return new UnreadableRow(QuarantinedRows.id(editionId, rowNo), rs.getString("pack_id"), rs.getString("input_source_id"),
                    editionId, rs.getInt("edition_no"), rs.getObject("effective_date", LocalDate.class), rowNo, reasons,
                    UnreadableRow.Status.valueOf(rs.getString("status")), rs.getString("acknowledged_by"),
                    acknowledgedAt == null ? null : acknowledgedAt.toInstant(), rs.getString("note"), rs.getString("closed_by"));
        };
    }

    private static UnreadableRowRejectedException notFound() {
        return new UnreadableRowRejectedException("NOT_FOUND", null, "그런 읽지 못한 행이 없습니다. 목록을 새로 고쳐 확인하세요.");
    }

    private static UnreadableRowRejectedException alreadyClosed(UnreadableRow.Status status) {
        return new UnreadableRowRejectedException("ALREADY_CLOSED", status.name(),
                "이미 확인했거나, 그 입력 자료에 뒤의 전체 판이 들어와 닫힌 행입니다. 목록을 새로 고쳐 지금의 상태를 확인하세요.");
    }

    /** 식별자가 가리키는 곳: 판과 행 번호. */
    private record Place(String editionId, int rowNo) {

        /** 식별자의 모양이 아니면 null. 행 번호는 준 그대로의 글자여야 한다: "02" 는 2 가 아니다. */
        static Place of(String id) {
            if (id.isEmpty() || id.indexOf('\u0000') >= 0) {
                return null;
            }
            List<String> parts = new ArrayList<>(LinkOrder.parts(id));
            if (parts.size() < 2) {
                return null;
            }
            String last = parts.remove(parts.size() - 1);
            if (!last.matches("[1-9][0-9]{0,8}")) {
                return null;
            }
            String editionId = LinkOrder.join(parts);
            return QuarantinedRows.id(editionId, Integer.parseInt(last)).equals(id) ? new Place(editionId, Integer.parseInt(last)) : null;
        }
    }
}
