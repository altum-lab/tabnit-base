package com.altumlab.tabnit.pack;

import java.time.OffsetDateTime;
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
 * Pack 의 적재 이력을 읽는 공개 API (D2 AD-458). 적재할 때마다 무엇이 바뀌었는지가 남는다: 쓰는 것은
 * {@link PackLoader} 가 정의를 바꾸는 것과 같은 트랜잭션에서 한다.
 */
public class PackLoads {

    private final JdbcTemplate jdbc;

    /** 전체 수와 한 쪽을 한 시점의 것으로 읽는다. */
    private final TransactionTemplate snapshot;

    public PackLoads(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다"));
        this.snapshot = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    /**
     * Pack 하나의 적재 이력. 새것부터다 (차례가 큰 것부터).
     *
     * @param offset 건너뛸 수. 0 이상
     * @param limit 한 번에 받을 수. 1 이상
     * @return 그 쪽의 적재와 전체 수. 적재된 적이 없는 Pack 이면 비어 있다
     */
    public PackLoadPage history(String packId, int offset, int limit) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        requirePage(offset, limit);
        try {
            return snapshot.execute(tx -> {
                Integer total = jdbc.queryForObject("select count(*) from pack_load where pack_id = ?", Integer.class, packId);
                List<PackLoad> loads = jdbc.query("""
                        select l.pack_id, l.seq, l.outcome, l.pack_version, l.previous_version, l.format_version, l.loaded_at,
                               l.loaded_by, l.change_count, l.approved_by, l.rolled_back_to_seq,
                               exists (select 1 from pack_load_archive a where a.pack_id = l.pack_id and a.seq = l.seq) as archived
                          from pack_load l
                         where l.pack_id = ?
                         order by l.seq desc
                         limit ? offset ?
                        """, (rs, row) -> new PackLoad(rs.getString("pack_id"), rs.getInt("seq"),
                        PackLoadResult.Outcome.valueOf(rs.getString("outcome")), rs.getString("pack_version"),
                        rs.getString("previous_version"), rs.getInt("format_version"),
                        rs.getObject("loaded_at", OffsetDateTime.class).toInstant(), rs.getString("loaded_by"),
                        rs.getInt("change_count"), rs.getString("approved_by"),
                        rs.getObject("rolled_back_to_seq", Integer.class), rs.getBoolean("archived")), packId, limit, offset);
                return new PackLoadPage(loads, total == null ? 0 : total);
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new PackStorageException("Pack " + packId + " 의 적재 이력을 읽지 못했습니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
    }

    /**
     * 적재 하나의 보관한 정의 파일의 묶음 (D2 AD-542). 앞의 버전의 정의를 통째로 꺼내 보거나 고쳐 다시 적재할 때 쓴다.
     *
     * @param seq 그 Pack 의 적재의 차례. 1 이상
     * @return 묶음. 그런 적재가 없거나 보관한 것이 없으면 (보관을 시작하기 전의 적재, 보관하지 못한 적재) 비어 있다
     */
    public java.util.Optional<PackLoadArchive> archive(String packId, int seq) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        if (seq < 1) {
            throw new IllegalArgumentException("적재의 차례는 1 이상이어야 합니다. 받은 값: " + seq + ".");
        }
        if (packId.indexOf('\u0000') >= 0) {
            return java.util.Optional.empty();
        }
        try {
            return jdbc.query("""
                    select l.pack_id, l.seq, l.pack_version, a.content, a.content_hash
                      from pack_load_archive a
                      join pack_load l on l.pack_id = a.pack_id and l.seq = a.seq
                     where a.pack_id = ? and a.seq = ?
                    """, (rs, row) -> new PackLoadArchive(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getBytes(4),
                    rs.getString(5)), packId, seq).stream().findFirst();
        }
        catch (DataAccessException e) {
            throw new PackStorageException("Pack " + packId + " 의 보관한 정의를 읽지 못했습니다. 저장소의 상태를 확인한 뒤 다시"
                    + " 시도하세요.", e);
        }
    }

    /**
     * 적재 하나에서 바뀐 것. 남긴 차례대로다.
     *
     * @return 그 쪽의 줄과 전체 수. 그런 적재가 없으면 비어 있다
     */
    public PackLoadChangePage changes(String packId, int seq, int offset, int limit) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        requirePage(offset, limit);
        try {
            return snapshot.execute(tx -> {
                Integer total = jdbc.queryForObject("select count(*) from pack_load_change where pack_id = ? and seq = ?",
                        Integer.class, packId, seq);
                List<PackLoadChange> changes = jdbc.query("""
                        select position, kind, name, change, field, before_value, after_value
                          from pack_load_change
                         where pack_id = ? and seq = ?
                         order by position
                         limit ? offset ?
                        """, (rs, row) -> new PackLoadChange(rs.getInt("position"), PackItemKind.valueOf(rs.getString("kind")),
                        rs.getString("name"), PackLoadChange.Kind.valueOf(rs.getString("change")), rs.getString("field"),
                        rs.getString("before_value"), rs.getString("after_value")), packId, seq, limit, offset);
                return new PackLoadChangePage(changes, total == null ? 0 : total);
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new PackStorageException("Pack " + packId + " 의 적재 이력을 읽지 못했습니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
    }

    private static void requirePage(int offset, int limit) {
        if (offset < 0) {
            throw new IllegalArgumentException("건너뛸 수는 0 이상이어야 합니다. 받은 값: " + offset + ".");
        }
        if (limit < 1) {
            throw new IllegalArgumentException("한 번에 받을 수는 1 이상이어야 합니다. 받은 값: " + limit + ".");
        }
    }
}
