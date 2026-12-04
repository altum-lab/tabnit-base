package com.altumlab.tabnit.link;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 직접 등록한 관계와, 등록이 끝낸 관계의 기록 (카드 C-27, D3 6절 "직접 등록", D5 5절, D2 AD-535).
 *
 * <p>판의 계획은 앞 판의 기록으로 "아직 열려 있는 것"을 가린다. 등록은 다른 입력 자료가 넣은 관계도 끝내므로, 그 입력
 * 자료의 뒤의 판이 그것을 다시 끝내려 하거나 되살리지 않게 link 가 여기에 적어 두고 계획할 때 본다.
 */
final class RegisteredRelations {

    private RegisteredRelations() {
    }

    /**
     * 이 등록이 지금 끝낼 관계 하나.
     *
     * @param code 왜 끝내는가. SAME_RELATION (같은 관계를 다시 등록했다) 또는 REPLACED (바꾸는 등록이다)
     * @param subject 알림에 적을 대상
     * @param detail 알림에 적을 값: 그 관계의 기간과, 그것을 넣은 입력 자료와 판
     * @param planSubject 그 관계의 대상: 출발, 도착, 유형을 이은 글자 (판의 항목이 만든 것의 대상과 같다)
     */
    record EndNow(String code, String subject, String detail, String planSubject, String sourceEntityId,
            String targetEntityId, String relationType, LocalDate validFrom) {
    }

    /**
     * 계획이 보는 것.
     *
     * @param endedBy 등록이 끝낸 관계의 식별자에서, 언제 어느 등록이 끝냈는지의 글
     * @param openBySubject 직접 등록해 아직 끝나지 않은 관계: 대상 (출발, 도착, 유형을 이은 글자)에서 그 관계의 글
     * @param endNow 이 등록이 지금 끝낼 관계의 식별자에서 그 까닭. 등록의 판에만 있다
     * @param endedSubjects 등록이 관계를 끝낸 적이 있는 대상에서, 가장 뒤에 끝낸 것의 글. 어느 입력 자료가 넣었던 관계든
     *        든다. 파일에 맡긴 것 (카드 C-33)은 들지 않는다
     * @param released 등록이 끝낸 관계 가운데 파일에 맡긴 것의 식별자. 파일의 판은 그것을 앞 판이 넣어 둔 것으로 보지
     *        않는다: 그 관계를 적은 줄은 새로 넣을 것이 된다
     */
    record View(TreeMap<String, String> endedBy, TreeMap<String, String> openBySubject, TreeMap<String, EndNow> endNow,
            TreeMap<String, String> endedSubjects, java.util.TreeSet<String> released) {

        static View empty() {
            return new View(new TreeMap<>(LinkOrder.STRINGS), new TreeMap<>(LinkOrder.STRINGS),
                    new TreeMap<>(LinkOrder.STRINGS), new TreeMap<>(LinkOrder.STRINGS),
                    new java.util.TreeSet<>(LinkOrder.STRINGS));
        }
    }

    /** 그 Pack 의 기록을 읽는다. 차례는 식별자의 해시 순이다 (모음은 글자 코드 순으로 담는다). */
    static View load(JdbcTemplate jdbc, String packId) {
        View view = View.empty();
        jdbc.query("""
                select x.relation_id, x.ended_on, e.input_source_id, e.edition_no, x.subject, x.released_at is not null
                  from relation_registration_end x
                  join edition e on e.id = x.edition_id
                 where x.pack_id = ?
                 order by x.ended_on, x.relation_id_hash
                """, rs -> {
            String by = rs.getObject(2, LocalDate.class) + " 에 " + rs.getString(3) + " 의 " + rs.getInt(4) + "번째 등록이 끝냈다";
            view.endedBy().put(rs.getString(1), by);
            if (rs.getBoolean(6)) {
                // 파일에 맡긴 것: 그 대상을 막지 않는다.
                view.released().add(rs.getString(1));
                return;
            }
            // 끝낸 날의 차례로 읽으므로 가장 뒤에 끝낸 것이 남는다.
            view.endedSubjects().put(rs.getString(5), by);
        }, packId);
        jdbc.query("""
                select r.subject, r.valid_from, e.input_source_id, e.edition_no
                  from registered_relation r
                  join edition e on e.id = r.edition_id
                 where r.pack_id = ?
                   and not exists (select 1 from relation_registration_end x where x.relation_id_hash = r.relation_id_hash)
                 order by r.subject_hash, r.relation_id_hash
                """, rs -> {
            view.openBySubject().putIfAbsent(rs.getString(1), rs.getObject(2, LocalDate.class) + "~, " + rs.getString(3)
                    + " 의 " + rs.getInt(4) + "번째 등록");
        }, packId);
        return view;
    }

    /** 등록의 판 하나가 넣은 관계와 끝낸 관계를 적는다. 그 판을 넣는 트랜잭션 안에서 부른다. */
    static void record(JdbcTemplate jdbc, String packId, String editionId, EditionPlan plan, LocalDate effectiveDate,
            TreeMap<String, EndNow> endNow) {
        List<Object[]> registered = new ArrayList<>();
        for (EditionPlan.PlannedItem item : plan.items) {
            for (EditionPlan.OutputDetail output : item.outputs()) {
                // 이 판이 새로 넣은 관계만 적는다. 이어 둔 항목의 것은 그것을 넣은 판이 이미 적었다.
                if (output.kind() == ItemOutput.Kind.RELATION && plan.relations.containsKey(output.objectId())) {
                    registered.add(new Object[] { hash(output.objectId()), output.objectId(), packId, output.subject(),
                            hash(output.subject()), output.validFrom(), editionId });
                }
            }
        }
        jdbc.batchUpdate("""
                insert into registered_relation (relation_id_hash, relation_id, pack_id, subject, subject_hash, valid_from,
                                                 edition_id)
                values (?, ?, ?, ?, ?, ?, ?)
                """, registered);
        List<Object[]> ended = new ArrayList<>();
        // 등록의 판이 끝내는 것은 이 등록이 끝낼 관계뿐이다 (묶음에 담기지 않은 항목은 이어 둔다).
        for (String relationId : plan.relationsToEnd) {
            EndNow end = endNow.get(relationId);
            if (end == null) {
                throw new IllegalStateException("등록의 판이 등록이 끝낼 관계가 아닌 것을 끝내려 합니다: " + relationId);
            }
            ended.add(new Object[] { hash(relationId), relationId, packId, end.planSubject(), hash(end.planSubject()),
                    effectiveDate, editionId, end.sourceEntityId(), end.targetEntityId(), end.relationType() });
        }
        jdbc.batchUpdate("""
                insert into relation_registration_end (relation_id_hash, relation_id, pack_id, subject, subject_hash, ended_on,
                                                       edition_id, source_entity_id, target_entity_id, relation_type)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, ended);
    }

    static String hash(String text) {
        return LinkHash.sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }
}
