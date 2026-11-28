package com.altumlab.tabnit.core;

import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 저장소에 든 개체와 관계의 수를 센다 (D2 AD-434). 읽기만 한다.
 *
 * <p>기준 날짜를 받지 않는다: 그 날짜에 유효한 것을 읽는 조회가 아니라, 유효기간과 무관하게 저장된 행 전부를 센다.
 * 저장소를 통째로 옮긴 뒤 (백업과 복원) 앞과 뒤가 같은지 견주는 데 쓴다. 이 모듈은 센 것이 어디에 쓰이는지 모른다.
 *
 * <p>세 수를 한 시점의 것으로 센다 (읽기 전용, REPEATABLE READ).
 */
public class StoredCountsQuery {

    private static final String ENTITIES = "select count(*) from entity";

    private static final String RELATIONS = "select count(*) from relation";

    /** 출발이나 도착의 개체가 없는 관계. */
    private static final String DANGLING = """
            select count(*)
            from relation r
            where not exists (select 1 from entity e where e.pack_id = r.pack_id and e.id = r.source_entity_id)
               or not exists (select 1 from entity e where e.pack_id = r.pack_id and e.id = r.target_entity_id)""";

    private final JdbcTemplate jdbc;

    private final TransactionTemplate snapshot;

    public StoredCountsQuery(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다"));
        this.snapshot = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    /**
     * 저장소 전체의 개체와 관계의 수, 끝이 없는 관계의 수를 센다.
     *
     * @return 센 수
     * @throws CoreStorageException 저장소에서 읽지 못했을 때
     */
    public StoredCounts count() {
        try {
            return snapshot.execute(status -> new StoredCounts(one(ENTITIES), one(RELATIONS), one(DANGLING)));
        }
        catch (DataAccessException | TransactionException e) {
            throw new CoreStorageException("저장소의 개체와 관계의 수를 세지 못했습니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
    }

    private long one(String sql) {
        Long found = jdbc.queryForObject(sql, Long.class);
        return found == null ? 0 : found;
    }
}
