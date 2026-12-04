package com.altumlab.tabnit.link;

import com.altumlab.tabnit.pack.PackDefinition;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 등록이 끝내 막아 둔 관계의 대상을 보고, 파일에 맡긴다 (카드 C-33, D3 6절 "직접 등록", D5 5절, D2 AD-537).
 *
 * <p>등록 (바꾸는 등록, 같은 관계의 다시 등록, 끝내기)이 관계를 끝내면 그 대상 (출발, 도착, 유형)은 파일의 판이 다시 넣지
 * 못한다. **파일에 맡기면** 그 막음이 풀린다: 다음 파일의 판부터 파일이 적은 대로 들어간다. 누가 언제 풀었는지가 남는다.
 * 저장된 관계는 건드리지 않는다.
 */
public class RegisteredRelationEnds {

    private final JdbcTemplate jdbc;

    public RegisteredRelationEnds(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "데이터 소스는 반드시 있어야 합니다"));
    }

    /**
     * 막혀 있는 대상 하나: 등록이 그 관계를 끝냈고, 파일에 맡기지 않았고, 같은 관계가 다시 등록되어 열려 있지 않다.
     *
     * @param relationId 끝낸 관계 (그 대상에서 가장 뒤에 끝낸 것)
     * @param endedOn 끝낸 날 (제외)
     * @param endedByInputSourceId 끝낸 등록의 입력 자료
     * @param endedByEditionNo 끝낸 등록의 판의 번호
     */
    public record Blocked(String relationId, String relationType, String sourceEntityId, String targetEntityId,
            LocalDate endedOn, String endedByInputSourceId, int endedByEditionNo) {
    }

    /**
     * 그 개체가 출발이거나 도착인, 막혀 있는 대상. 관계 유형, 출발, 도착의 글자 코드 순이다.
     *
     * @param entityId 개체의 식별자
     */
    public List<Blocked> blockedOf(String packId, String entityId) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(entityId, "개체의 식별자는 반드시 있어야 합니다");
        if (packId.indexOf('\u0000') >= 0 || entityId.indexOf('\u0000') >= 0) {
            return List.of();
        }
        return jdbc.query("""
                select b.relation_id, b.relation_type, b.source_entity_id, b.target_entity_id, b.ended_on, e.input_source_id,
                       e.edition_no
                  from (select distinct on (x.subject_hash) x.*
                          from relation_registration_end x
                         where x.pack_id = ? and (x.source_entity_id = ? or x.target_entity_id = ?)
                           and x.released_at is null
                         order by x.subject_hash, x.ended_on desc, x.relation_id_hash) b
                  join edition e on e.id = b.edition_id
                 where not exists (select 1
                                     from registered_relation r
                                    where r.pack_id = b.pack_id and r.subject_hash = b.subject_hash
                                      and not exists (select 1 from relation_registration_end y
                                                       where y.relation_id_hash = r.relation_id_hash))
                 order by b.relation_type collate "C", b.source_entity_id collate "C", b.target_entity_id collate "C"
                """, (rs, rowNum) -> new Blocked(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getObject(5, LocalDate.class), rs.getString(6), rs.getInt(7)), packId, entityId, entityId);
    }

    /**
     * 그 대상을 파일에 맡긴다: 등록이 끝낸 기록에 누가 언제 맡겼는지를 적는다. 그 뒤의 파일의 판은 그 관계를 적은 대로
     * 넣는다 (적지 않으면 끝난 채다).
     *
     * @return 맡긴 기록의 수. 1 이상이다
     * @throws DirectRegistration.RejectedException 유형이나 키가 틀렸을 때 (읽을 때의 코드), 맡길 것이 없을 때
     *         (NOTHING_TO_RELEASE: 등록이 그 대상의 관계를 끝낸 적이 없거나 이미 맡겼다)
     */
    public int release(PackDefinition pack, String relationType, String sourceType, String sourceKey, String targetType,
            String targetKey, String releasedBy, Instant releasedAt) {
        Objects.requireNonNull(releasedAt, "맡긴 때는 반드시 있어야 합니다");
        if (releasedBy == null || releasedBy.isBlank()) {
            throw new IllegalArgumentException("맡긴 사람은 반드시 있어야 합니다");
        }
        RelationRegistration.Registration read = RelationRegistration.read(pack, relationType, sourceType, sourceKey, targetType,
                targetKey, false);
        String subject = EditionPlanner.relationSubject(read.source(), read.target(), relationType);
        int released = jdbc.update("""
                update relation_registration_end set released_by = ?, released_at = ?
                 where pack_id = ? and subject_hash = ? and subject = ? and released_at is null
                """, releasedBy, OffsetDateTime.ofInstant(releasedAt.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC),
                pack.packId(), RegisteredRelations.hash(subject), subject);
        if (released == 0) {
            throw new DirectRegistration.RejectedException("NOTHING_TO_RELEASE", "to.key",
                    "파일에 맡길 것이 없습니다. 등록이 그 관계를 끝낸 적이 없거나 이미 맡겼습니다. 출발과 도착과 관계 유형을 확인하세요.");
        }
        return released;
    }
}
