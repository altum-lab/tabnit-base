package com.altumlab.tabnit.assist;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 관계의 제안의 저장 (AI 기능의 7-5, 카드 N-06, D5 6-3절). 모델이 찾아 {@link RelationSuggester} 가 받은 쌍을 확인을 기다리는
 * 것으로 두고, 사람이 확인하거나 물리친 것을 누가 언제 했는지와 함께 남긴다.
 *
 * <p>여기의 줄은 관계가 아니다. 확인한 쌍을 관계로 등록하는 일 (판을 만드는 일)은 엔진의 길이고 api 가 잇는다: 이 클래스는
 * 제 테이블 ({@code relation_suggestion})만 읽고 쓴다. 제품의 다른 자료를 읽지 않는다. 줄을 지우지 않는다: 한 번 제안된 쌍은
 * 물리친 것도 다시 넣지 않는다. 지금 시각을 스스로 정하지 않는다: 밖에서 받는다.
 */
public class RelationSuggestions {

    /** 사유의 길이의 한도 (글자). */
    public static final int MAX_NOTE_CHARS = 1000;

    private static final int MAX_ACTOR_CHARS = 200;

    private static final String COLUMNS = "id, pack_id, relation_type, source_entity_id, target_entity_id, as_of,"
            + " evidence_entity_id, evidence_attribute, evidence, confidence, model_name, status, requested_by, requested_at,"
            + " decided_by, decided_at, decision_note, edition_id";

    private final JdbcTemplate jdbc;

    private final TransactionTemplate transaction;

    public RelationSuggestions(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다"));
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    /** 제안의 상태. 대기에서 확인이나 물리침으로만 간다. 되돌리지 않는다. */
    public enum Status {
        PENDING, CONFIRMED, REJECTED
    }

    /**
     * 넣을 제안 하나.
     *
     * @param evidenceEntityId 근거의 글이 있는 개체. 쌍의 한쪽이어야 한다. 붙여 넣은 글에서 찾은 것이면 null
     * @param evidenceAttribute 근거의 글이 있는 속성. 근거의 개체가 없으면 이것도 null 이다 (둘 다 있거나 둘 다 없다)
     * @param evidence 근거의 구절. 붙여 넣은 글에서 찾은 것은 이것만 남는다 (그 글은 저장하지 않는다)
     */
    public record New(String sourceEntityId, String targetEntityId, String evidenceEntityId, String evidenceAttribute,
            String evidence, BigDecimal confidence) {
    }

    /**
     * 저장된 제안 하나.
     *
     * @param asOf 제안을 청한 조회 시점
     * @param evidenceEntityId 근거의 글이 있는 개체. 붙여 넣은 글에서 찾은 것이면 null (그때는 속성도 null 이다)
     * @param editionId 확인했을 때 그 관계를 등록한 판. 그 밖에는 null
     */
    public record Suggestion(long id, String packId, String relationType, String sourceEntityId, String targetEntityId,
            LocalDate asOf, String evidenceEntityId, String evidenceAttribute, String evidence, BigDecimal confidence,
            String modelName, Status status, String requestedBy, Instant requestedAt, String decidedBy, Instant decidedAt,
            String decisionNote, String editionId) {
    }

    /** 그 식별자의 제안이 없다. */
    public static class NotFoundException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        NotFoundException(long id) {
            super("제안 " + id + " 이(가) 없습니다.");
        }
    }

    /** 이미 확인했거나 물리친 제안이다. 지금의 것을 함께 준다. */
    public static class AlreadyDecidedException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final transient Suggestion current;

        AlreadyDecidedException(Suggestion current) {
            super("제안 " + current.id() + " 은(는) 이미 정해졌습니다: " + current.status());
            this.current = current;
        }

        public Suggestion current() {
            return current;
        }
    }

    /**
     * 제안을 준 차례대로 넣는다. 그 Pack 의 그 관계 유형에 이미 제안된 쌍 (확인한 것, 물리친 것 포함)은 넣지 않는다.
     * 전부 넣거나 하나도 넣지 않는다 (트랜잭션 하나다).
     *
     * @param asOf 제안을 청한 조회 시점
     * @param at 청한 때. 밖에서 받는다
     * @return 넣은 수
     * @throws IllegalArgumentException 청한 사람이 비었거나, 쌍의 양 끝이 같거나, 근거의 개체가 쌍의 한쪽이 아니거나,
     *         근거의 개체와 속성 가운데 하나만 있을 때. 그때는 아무것도 넣지 않는다
     */
    public int add(String packId, String relationType, LocalDate asOf, List<New> suggestions, String modelName, String by,
            Instant at) {
        requireActor(by, "청한 사람");
        Objects.requireNonNull(at, "청한 때는 반드시 있어야 합니다");
        for (New one : suggestions) {
            if (one.sourceEntityId().equals(one.targetEntityId())) {
                throw new IllegalArgumentException("쌍의 양 끝이 같은 개체입니다: " + one.sourceEntityId());
            }
            if ((one.evidenceEntityId() == null) != (one.evidenceAttribute() == null)) {
                throw new IllegalArgumentException("근거의 개체와 속성은 둘 다 있거나 둘 다 없어야 합니다: " + one.sourceEntityId());
            }
            if (one.evidenceEntityId() != null && !one.evidenceEntityId().equals(one.sourceEntityId())
                    && !one.evidenceEntityId().equals(one.targetEntityId())) {
                throw new IllegalArgumentException("근거의 개체가 쌍의 한쪽이 아닙니다: " + one.evidenceEntityId());
            }
        }
        Integer added = transaction.execute(status -> insert(packId, relationType, asOf, suggestions, modelName, by, at));
        return added == null ? 0 : added;
    }

    private int insert(String packId, String relationType, LocalDate asOf, List<New> suggestions, String modelName, String by,
            Instant at) {
        int added = 0;
        for (New one : suggestions) {
            added += jdbc.update("insert into relation_suggestion (pack_id, relation_type, source_entity_id, target_entity_id,"
                    + " as_of, evidence_entity_id, evidence_attribute, evidence, confidence, model_name, requested_by, requested_at)"
                    + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
                    + " on conflict on constraint relation_suggestion_pair_uk do nothing", packId, relationType,
                    one.sourceEntityId(), one.targetEntityId(), asOf, one.evidenceEntityId(), one.evidenceAttribute(),
                    one.evidence(), one.confidence(), modelName, by, Timestamp.from(at));
        }
        return added;
    }

    /** 그 Pack 의 그 관계 유형에 이미 제안된 쌍 (출발, 도착). 상태를 가리지 않는다. 넣은 차례다. */
    public Set<RelationSuggester.Pair> knownPairs(String packId, String relationType) {
        return new LinkedHashSet<>(jdbc.query("select source_entity_id, target_entity_id from relation_suggestion"
                + " where pack_id = ? and relation_type = ? order by id",
                (rs, row) -> new RelationSuggester.Pair(rs.getString(1), rs.getString(2)), packId, relationType));
    }

    /**
     * 그 Pack 의 그 관계 유형에서 거꾸로를 막는 제안의 쌍 (출발, 도착): 대기 중이거나 확인한 것. <b>물리친 것은 들지 않는다</b>
     * (방향이 틀려 물리친 쌍의 맞는 방향은 다시 제안될 수 있다). 넣은 차례다.
     */
    public Set<RelationSuggester.Pair> openPairs(String packId, String relationType) {
        return new LinkedHashSet<>(jdbc.query("select source_entity_id, target_entity_id from relation_suggestion"
                + " where pack_id = ? and relation_type = ? and status <> 'REJECTED' order by id",
                (rs, row) -> new RelationSuggester.Pair(rs.getString(1), rs.getString(2)), packId, relationType));
    }

    /**
     * 그 Pack 의 제안 모두. 넣은 차례다 (식별자의 순). <b>나누지 않고 모두 읽는다</b>: 답으로 내보내는 목록에는 아래의 나눠
     * 읽는 것을 쓴다.
     *
     * @param status 이 상태의 것만. null 이면 모두
     */
    public List<Suggestion> list(String packId, Status status) {
        if (status == null) {
            return jdbc.query("select " + COLUMNS + " from relation_suggestion where pack_id = ? order by id",
                    RelationSuggestions::read, packId);
        }
        return jdbc.query("select " + COLUMNS + " from relation_suggestion where pack_id = ? and status = ? order by id",
                RelationSuggestions::read, packId, status.name());
    }

    /**
     * 그 Pack 의 제안을 나눠 읽는다. 넣은 차례다 (식별자의 순).
     *
     * @param status 이 상태의 것만. null 이면 모두
     * @param offset 건너뛸 수. 0 이상
     * @param limit 읽을 수. 1 이상
     * @throws IllegalArgumentException 건너뛸 수나 읽을 수가 틀렸을 때
     */
    public List<Suggestion> list(String packId, Status status, int offset, int limit) {
        if (offset < 0 || limit < 1) {
            throw new IllegalArgumentException("건너뛸 수는 0 이상, 읽을 수는 1 이상이어야 합니다: " + offset + ", " + limit);
        }
        if (status == null) {
            return jdbc.query("select " + COLUMNS + " from relation_suggestion where pack_id = ? order by id limit ? offset ?",
                    RelationSuggestions::read, packId, limit, offset);
        }
        return jdbc.query("select " + COLUMNS + " from relation_suggestion where pack_id = ? and status = ? order by id"
                + " limit ? offset ?", RelationSuggestions::read, packId, status.name(), limit, offset);
    }

    /**
     * 그 Pack 의 제안의 수.
     *
     * @param status 이 상태의 것만. null 이면 모두
     */
    public int count(String packId, Status status) {
        Integer counted = status == null
                ? jdbc.queryForObject("select count(*) from relation_suggestion where pack_id = ?", Integer.class, packId)
                : jdbc.queryForObject("select count(*) from relation_suggestion where pack_id = ? and status = ?", Integer.class,
                        packId, status.name());
        return counted == null ? 0 : counted;
    }

    public Optional<Suggestion> find(long id) {
        return jdbc.query("select " + COLUMNS + " from relation_suggestion where id = ?", RelationSuggestions::read, id).stream()
            .findFirst();
    }

    /**
     * 대기인 제안을 확인하거나 물리친 것으로 적는다.
     *
     * @param to 확인 (CONFIRMED) 또는 물리침 (REJECTED)
     * @param at 정한 때. 밖에서 받는다
     * @param note 사유. 없어도 된다. 1,000자까지
     * @param editionId 확인한 관계를 등록한 판. 확인에는 반드시 있고 물리침에는 없다
     * @return 적은 뒤의 제안
     * @throws NotFoundException 그 제안이 없을 때
     * @throws AlreadyDecidedException 이미 정한 제안일 때 (두 사람이 함께 정하면 먼저 한 쪽만 된다)
     * @throws IllegalArgumentException 값이 틀렸을 때
     */
    public Suggestion decide(long id, Status to, String by, Instant at, String note, String editionId) {
        requireActor(by, "정한 사람");
        Objects.requireNonNull(at, "정한 때는 반드시 있어야 합니다");
        if (to != Status.CONFIRMED && to != Status.REJECTED) {
            throw new IllegalArgumentException("제안은 확인하거나 물리칠 수만 있습니다: " + to);
        }
        if ((to == Status.CONFIRMED) != (editionId != null && !editionId.isBlank())) {
            throw new IllegalArgumentException("확인에는 등록한 판이 있어야 하고 물리침에는 없어야 합니다.");
        }
        if (note != null && note.codePointCount(0, note.length()) > MAX_NOTE_CHARS) {
            throw new IllegalArgumentException("사유는 " + MAX_NOTE_CHARS + "자까지 적습니다.");
        }
        int updated = jdbc.update("update relation_suggestion set status = ?, decided_by = ?, decided_at = ?, decision_note = ?,"
                + " edition_id = ? where id = ? and status = 'PENDING'", to.name(), by, Timestamp.from(at), note,
                to == Status.CONFIRMED ? editionId : null, id);
        Suggestion current = find(id).orElseThrow(() -> new NotFoundException(id));
        if (updated == 0) {
            throw new AlreadyDecidedException(current);
        }
        return current;
    }

    private static void requireActor(String by, String what) {
        if (by == null || by.isBlank() || by.codePointCount(0, by.length()) > MAX_ACTOR_CHARS) {
            throw new IllegalArgumentException(what + "의 아이디가 비었거나 너무 깁니다.");
        }
    }

    private static Suggestion read(ResultSet rs, int row) throws SQLException {
        Timestamp decidedAt = rs.getTimestamp("decided_at");
        return new Suggestion(rs.getLong("id"), rs.getString("pack_id"), rs.getString("relation_type"),
                rs.getString("source_entity_id"), rs.getString("target_entity_id"), rs.getObject("as_of", LocalDate.class),
                rs.getString("evidence_entity_id"), rs.getString("evidence_attribute"), rs.getString("evidence"),
                rs.getBigDecimal("confidence"), rs.getString("model_name"), Status.valueOf(rs.getString("status")),
                rs.getString("requested_by"), rs.getTimestamp("requested_at").toInstant(), rs.getString("decided_by"),
                decidedAt == null ? null : decidedAt.toInstant(), rs.getString("decision_note"), rs.getString("edition_id"));
    }
}
