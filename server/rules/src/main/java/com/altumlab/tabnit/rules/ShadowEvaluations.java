package com.altumlab.tabnit.rules;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 섀도 평가의 기록 (D8 10절 "섀도 평가", D2 AD-569, 카드 B-41).
 *
 * <p>섀도로 걸린 작업 사본의 규칙을 변동에 돌려 본 것 ({@link ActionGenerator#simulate})을, 적재된 규칙이 실제로 만든 조치와
 * 견줘 다른 것만 남긴다. <b>조치도 알림도 만들지 않는다</b>: 견준 것을 적을 뿐이다. 조치는 규칙 번호와 대상으로 짝을 짓고,
 * 짝이 같은 조치인지는 {@link Action#sameContentAs} 가 본다 (돌려 본 조치와 저장된 조치를 견주는 제품의 기준이다:
 * 식별자와 만든 때, 상태는 보지 않는다). 짝이 없거나 내용이 다르면 실제의 것은 REMOVED, 섀도의 것은 ADDED 로 적는다.
 * 변동마다 한 번만 적는다.
 */
public class ShadowEvaluations {

    private final JdbcTemplate jdbc;

    private final TransactionTemplate write;

    private final TransactionTemplate snapshot;

    public ShadowEvaluations(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다"));
        this.write = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.snapshot = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    /**
     * 변동 하나의 섀도 평가를 적는다. 그 변동의 평가가 이미 있으면 아무것도 하지 않는다 (다시 처리해도 처음 것이 남는다).
     * 섀도의 규칙 가운데 실패한 것이 있으면 실패 ({@code RULE_FAILED})로 적고 차이는 적지 않는다: 견준 것이 아니다.
     *
     * @param actual 적재된 규칙이 그 변동에 실제로 만든 조치
     * @param shadow 섀도의 규칙을 그 변동에 돌려 본 것
     * @param evaluatedAt 평가한 때. 밖에서 받아 넘긴다
     * @throws ActionStorageException 저장소에 쓰지 못했을 때
     */
    public void record(String packId, String changeEventId, String draftHash, List<Action> actual, ActionSimulation shadow,
            Instant evaluatedAt) {
        Objects.requireNonNull(actual, "실제의 조치는 반드시 있어야 합니다");
        Objects.requireNonNull(shadow, "섀도의 평가는 반드시 있어야 합니다");
        if (!shadow.failures().isEmpty()) {
            recordFailure(packId, changeEventId, draftHash, "RULE_FAILED", actual.size(), evaluatedAt);
            return;
        }
        Map<String, Action> before = keyed(actual);
        Map<String, Action> after = keyed(shadow.actions());
        List<ShadowEvaluation.Difference> differences = new ArrayList<>();
        before.forEach((key, action) -> {
            Action other = after.get(key);
            if (other == null || !action.sameContentAs(other)) {
                differences.add(difference(ShadowEvaluation.Kind.REMOVED, action));
            }
        });
        after.forEach((key, action) -> {
            Action other = before.get(key);
            if (other == null || !other.sameContentAs(action)) {
                differences.add(difference(ShadowEvaluation.Kind.ADDED, action));
            }
        });
        // 차례를 정해 둔다: 규칙 번호, 대상, 종류, 그 밖의 값.
        differences.sort(Comparator.comparing(ShadowEvaluation.Difference::ruleNo, RulesOrder.STRINGS)
            .thenComparing(ShadowEvaluation.Difference::targetEntityId, RulesOrder.STRINGS)
            .thenComparing(ShadowEvaluation.Difference::kind)
            .thenComparing(ShadowEvaluation.Difference::actionText, RulesOrder.STRINGS)
            .thenComparing(one -> String.valueOf(one.dueDate()))
            .thenComparing(ShadowEvaluation.Difference::priority)
            .thenComparing(one -> String.valueOf(one.assignee())));
        store(packId, changeEventId, draftHash, evaluatedAt, ShadowEvaluation.Outcome.EVALUATED, null, actual.size(),
                shadow.actions().size(), differences);
    }

    /** 섀도의 규칙을 돌려 보지 못한 것을 적는다. 그 변동의 평가가 이미 있으면 아무것도 하지 않는다. */
    public void recordFailure(String packId, String changeEventId, String draftHash, String failureCode, int actualCount,
            Instant evaluatedAt) {
        Objects.requireNonNull(failureCode, "이유의 코드는 반드시 있어야 합니다");
        store(packId, changeEventId, draftHash, evaluatedAt, ShadowEvaluation.Outcome.FAILED, failureCode, actualCount, 0, List.of());
    }

    private void store(String packId, String changeEventId, String draftHash, Instant evaluatedAt,
            ShadowEvaluation.Outcome outcome, String failureCode, int actualCount, int shadowCount,
            List<ShadowEvaluation.Difference> differences) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(changeEventId, "변동 이벤트의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(draftHash, "작업 사본의 지문은 반드시 있어야 합니다");
        Objects.requireNonNull(evaluatedAt, "평가한 때는 반드시 있어야 합니다");
        try {
            write.executeWithoutResult(tx -> {
                int inserted = jdbc.update("""
                        insert into shadow_evaluation (pack_id, change_event_id, draft_hash, evaluated_at, outcome, failure_code,
                                                       actual_count, shadow_count)
                        values (?, ?, ?, ?, ?, ?, ?, ?)
                        on conflict (pack_id, change_event_id) do nothing
                        """, packId, changeEventId, draftHash, Timestamp.from(evaluatedAt), outcome.name(), failureCode, actualCount,
                        shadowCount);
                if (inserted == 0) {
                    return;
                }
                for (int i = 0; i < differences.size(); i++) {
                    ShadowEvaluation.Difference one = differences.get(i);
                    jdbc.update("""
                            insert into shadow_action_difference (pack_id, change_event_id, position, difference, rule_no,
                                                                  rule_label, action_text, target_entity_id, due_date, priority,
                                                                  assignee)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """, packId, changeEventId, i + 1, one.kind().name(), one.ruleNo(), one.ruleLabel(), one.actionText(),
                            one.targetEntityId(), one.dueDate() == null ? null : Date.valueOf(one.dueDate()), one.priority(),
                            one.assignee());
                }
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new ActionStorageException("변동 이벤트 " + changeEventId + " 의 섀도 평가를 적지 못했습니다. 저장소의 상태를 확인하세요."
                    + " 조치와 변동의 처리는 그대로입니다.", e);
        }
    }

    /**
     * 그 Pack 의 그 작업 사본의 섀도 평가를 나눠 읽는다. 순서: 평가한 때가 늦은 것부터, 같으면 변동 이벤트의 식별자의
     * 글자 코드 순이다. 다른 작업 사본 (앞의 섀도)이 남긴 것은 주지 않는다.
     *
     * @param draftHash 지금 섀도로 걸린 작업 사본의 지문
     * @param offset 건너뛸 수. 0 이상
     * @param limit 한 번에 받을 수. 1 이상
     */
    public ShadowEvaluationPage list(String packId, String draftHash, int offset, int limit) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(draftHash, "작업 사본의 지문은 반드시 있어야 합니다");
        if (offset < 0 || limit < 1) {
            throw new IllegalArgumentException("건너뛸 수는 0 이상, 받을 수는 1 이상이어야 합니다.");
        }
        try {
            return snapshot.execute(tx -> {
                Integer total = jdbc.queryForObject(
                        "select count(*) from shadow_evaluation where pack_id = ? and draft_hash = ?", Integer.class, packId, draftHash);
                List<ShadowEvaluation> found = jdbc.query("""
                        select change_event_id, draft_hash, evaluated_at, outcome, failure_code, actual_count, shadow_count
                          from shadow_evaluation where pack_id = ? and draft_hash = ?
                         order by evaluated_at desc, change_event_id collate "C" offset ? limit ?
                        """, (rs, n) -> {
                    String changeEventId = rs.getString(1);
                    List<ShadowEvaluation.Difference> own = jdbc.query("""
                            select difference, rule_no, rule_label, action_text, target_entity_id, due_date, priority, assignee
                              from shadow_action_difference where pack_id = ? and change_event_id = ? order by position
                            """, (d, m) -> new ShadowEvaluation.Difference(ShadowEvaluation.Kind.valueOf(d.getString(1)),
                            d.getString(2), d.getString(3), d.getString(4), d.getString(5),
                            d.getDate(6) == null ? null : d.getDate(6).toLocalDate(), d.getInt(7), d.getString(8)), packId,
                            changeEventId);
                    return new ShadowEvaluation(packId, changeEventId, rs.getString(2), rs.getTimestamp(3).toInstant(),
                            ShadowEvaluation.Outcome.valueOf(rs.getString(4)), rs.getString(5), rs.getInt(6), rs.getInt(7), own);
                }, packId, draftHash, offset, limit);
                return new ShadowEvaluationPage(found, total == null ? 0 : total);
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new ActionStorageException("Pack " + packId + " 의 섀도 평가를 읽지 못했습니다. 저장소의 상태를 확인한 뒤 다시"
                    + " 시도하세요.", e);
        }
    }

    /**
     * 그 Pack 의 섀도 평가를 모두 지운다. 섀도가 끝났을 때 (정식 전환, 거둠, 작업 사본을 버림) 부른다.
     *
     * @return 지운 평가의 수
     */
    public int clear(String packId) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        try {
            return jdbc.update("delete from shadow_evaluation where pack_id = ?", packId);
        }
        catch (DataAccessException e) {
            throw new ActionStorageException("Pack " + packId + " 의 섀도 평가를 지우지 못했습니다. 저장소의 상태를 확인한 뒤 다시"
                    + " 시도하세요.", e);
        }
    }

    /** 조치를 규칙 번호와 대상으로 찾는다 (변동 하나에서 한 규칙이 한 대상에 만드는 조치는 하나다). 차례가 정해진 지도다. */
    private static Map<String, Action> keyed(List<Action> actions) {
        Map<String, Action> keyed = new TreeMap<>();
        for (Action action : actions) {
            keyed.putIfAbsent(action.ruleNo() + "\u0000" + action.targetEntityId(), action);
        }
        return keyed;
    }

    private static ShadowEvaluation.Difference difference(ShadowEvaluation.Kind kind, Action action) {
        return new ShadowEvaluation.Difference(kind, action.ruleNo(), action.ruleLabel(), action.actionText(),
                action.targetEntityId(), action.dueDate(), action.priority(), action.assignee());
    }
}
