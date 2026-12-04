package com.altumlab.tabnit.rules;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 조치의 담당자를 손으로 바꾼다 (D8 5절, D2 AD-451). 담당자와 배정의 이력은 트랜잭션 하나로 함께 바뀐다.
 *
 * <p>끝난 조치(완료, 반려, 철회)의 담당자는 바꾸지 못한다. 부른 사람이 본 배정이 지금의 것이 아니면 (본 뒤에
 * 한 번이라도 바뀌었다. 갔다가 같은 사람으로 돌아왔어도 같다) 바꾸지 않는다. 본 것은 배정이 바뀐 횟수
 * ({@link Action#assignmentRevision})로 견준다: 담당자의 아이디로 견주면 남이 되돌린 것을 늦게 온 요청이 다시 덮는다
 * (상태를 바꿀 때와 같다, D2 AD-449). 바로 그 요청을 같은 사람이 다시 보내면, 새 이력을 남기지 않고 지금의 조치를 돌려준다. 조치의 상태와 상태의 이력, 바뀐 횟수는 건드리지 않는다.
 *
 * <p>현재 시각을 읽지 않는다. 누가 했는지와 누구로 바꾸는지는 아이디를 값으로 받는다: 그 아이디가 실제 사용자인지,
 * 바꿀 권한이 있는지는 부르는 쪽이 확인한다 (D2 AD-246).
 */
public class ActionAssignments {

    /** 사유의 길이의 한도. 조치의 상태를 바꿀 때의 사유와 같다 (D2 AD-247). */
    static final int MAX_NOTE_LENGTH = ActionDecisions.MAX_NOTE_LENGTH;

    /** 아이디의 길이의 한도. */
    static final int MAX_ID_LENGTH = ActionDecisions.MAX_DECIDED_BY_LENGTH;

    private static final Instant EARLIEST = Instant.parse("0001-01-01T00:00:00Z");

    private static final Instant LATEST = Instant.parse("+10000-01-01T00:00:00Z");

    private final JdbcTemplate jdbc;

    /** 알림의 메일을 어떻게 다루는가. */
    private final MailDelivery delivery;

    private final TransactionTemplate transaction;

    private final ActionRecords records;

    /** 메일을 보내지 않는 것으로 만든다 ({@link MailDelivery#NONE}). */
    public ActionAssignments(DataSource dataSource) {
        this(dataSource, MailDelivery.NONE);
    }

    /**
     * @param delivery 알림의 메일을 어떻게 다루는가. 설치 설정이 정한 것을 부르는 쪽이 넘긴다 (D2 AD-508)
     */
    public ActionAssignments(DataSource dataSource, MailDelivery delivery) {
        Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다");
        this.delivery = Objects.requireNonNull(delivery, "메일을 다루는 방식은 반드시 있어야 합니다");
        this.jdbc = new JdbcTemplate(dataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.records = new ActionRecords(dataSource);
    }

    /**
     * 조치의 담당자를 바꾼다. 미배정인 조치를 누군가에게 맡기는 것도 이것이다.
     *
     * @param seenRevision 부른 사람이 본 조치의 배정이 바뀐 횟수. 0 이상
     * @param assignee 새 담당자. 사용자의 아이디. 비어 있을 수 없다 (미배정으로 되돌리지 않는다)
     * @param assignedBy 누가 바꾸는가. 사용자의 아이디
     * @param note 사유. 반드시 있어야 한다
     * @param assignedAt 언제. 밖에서 받는다. 마이크로초까지 남긴다
     * @return 바뀐 뒤의 조치와 그 이력들. 같은 트랜잭션에서 읽은 것이다
     * @throws ActionNotFoundException 그런 조치가 없을 때
     * @throws ActionAssignmentRejectedException 끝난 조치이거나, 본 뒤에 담당자가 바뀌었거나, 지금의 담당자와 같은 사람일 때
     * @throws ActionDecisionInputException 넘긴 값이 틀렸을 때. 어느 항목인지를 담는다
     * @throws IllegalArgumentException 본 횟수가 0 보다 작을 때
     */
    public ActionWithHistory reassign(String actionId, int seenRevision, String assignee, String assignedBy, String note,
            Instant assignedAt) {
        if (seenRevision < 0) {
            throw new IllegalArgumentException("본 배정의 바뀐 횟수는 0 이상이어야 합니다. 받은 값: " + seenRevision + ".");
        }
        Objects.requireNonNull(actionId, "조치의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(assignee, "새 담당자는 반드시 있어야 합니다");
        Objects.requireNonNull(assignedBy, "누가 바꾸는지는 반드시 있어야 합니다");
        Objects.requireNonNull(assignedAt, "언제 바꾸는지는 반드시 있어야 합니다");
        if (!ActionGenerator.storable(actionId)) {
            throw new ActionDecisionInputException(ActionDecisionInputException.Field.ACTION_ID,
                    "조치의 식별자에 저장할 수 없는 글자가 들어 있습니다. 그 글자를 빼고 다시 보내세요.");
        }
        requireId(assignee, ActionDecisionInputException.Field.ASSIGNEE, "새 담당자의 아이디");
        requireId(assignedBy, ActionDecisionInputException.Field.DECIDED_BY, "바꾸는 사람의 아이디");
        if (note != null && note.codePointCount(0, note.length()) > MAX_NOTE_LENGTH) {
            throw new ActionDecisionInputException(ActionDecisionInputException.Field.NOTE,
                    "사유가 너무 깁니다. " + MAX_NOTE_LENGTH + "자까지 받습니다. 줄여 다시 보내세요.");
        }
        if (note == null || blank(note)) {
            throw new ActionDecisionInputException(ActionDecisionInputException.Field.NOTE,
                    "담당자를 바꿀 때는 사유가 반드시 있어야 합니다. 왜 바꾸는지 적어 다시 보내세요.");
        }
        if (!ActionGenerator.storable(note)) {
            throw new ActionDecisionInputException(ActionDecisionInputException.Field.NOTE,
                    "사유에 저장할 수 없는 글자(NUL 이나 짝 없는 대리 문자)가 들어 있습니다. 그 글자를 빼고 다시 보내세요.");
        }
        if (assignedAt.isBefore(EARLIEST) || !assignedAt.isBefore(LATEST)) {
            throw new ActionDecisionInputException(ActionDecisionInputException.Field.DECIDED_AT,
                    "언제 바꾸는지는 0001 년부터 9999 년까지만 받습니다: " + assignedAt + ". 시각을 확인하세요.");
        }
        OffsetDateTime when = OffsetDateTime.ofInstant(assignedAt.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
        String hash = RulesHash.sha256Hex(actionId);
        Object outcome;
        try {
            // 거부와 "없음"은 트랜잭션 밖에서 던진다 (ActionDecisions 와 같다).
            outcome = transaction.execute(tx -> {
                // 그 조치의 행을 잠근다. 두 사람이 함께 바꾸려 하면 뒤의 것은 앞의 것이 끝난 뒤의 담당자를 본다.
                List<String[]> current = jdbc.query("select status, assignee from action where id_hash = ? and id = ? for update",
                        (rs, row) -> new String[] { rs.getString("status"), rs.getString("assignee") }, hash, actionId);
                if (current.isEmpty()) {
                    return new ActionNotFoundException("조치 " + actionId + " 이(가) 없습니다. 조치의 식별자를 확인하세요.");
                }
                ActionStatus status = ActionStatus.valueOf(current.get(0)[0]);
                String now = current.get(0)[1];
                List<ActionAssignment> history = records.assignments(actionId);
                ActionAssignment last = history.isEmpty() ? null : history.get(history.size() - 1);
                int revision = last == null ? 0 : last.seq();
                if (last != null && last.seq() == seenRevision + 1 && last.kind() == ActionAssignment.Kind.MANUAL
                        && assignedBy.equals(last.assignedBy()) && assignee.equals(last.toAssignee())) {
                    // 바로 그 요청을 같은 사람이 다시 보냈다 (본 것의 바로 다음 줄이 그 사람이 그 사람으로 바꾼 것이다):
                    // 응답을 받지 못해 다시 누른 것이다. 아무것도 바꾸지 않는다.
                    return records.detail(actionId)
                        .orElseThrow(() -> new IllegalStateException("조치 " + actionId + " 을(를) 읽지 못했습니다."));
                }
                if (status.next().isEmpty()) {
                    return new ActionAssignmentRejectedException(ActionAssignmentRejectedException.Reason.FINISHED, now, status, last,
                            "조치 " + actionId + " 은(는) " + status.label() + " 상태의 끝난 조치라 담당자를 바꿀 수 없습니다.");
                }
                if (seenRevision != revision) {
                    return new ActionAssignmentRejectedException(ActionAssignmentRejectedException.Reason.STALE, now, status, last,
                            "조치 " + actionId + " 의 담당자가 보신 뒤에 바뀌었습니다. 지금의 담당자를 확인한 뒤 다시 하세요.");
                }
                if (assignee.equals(now)) {
                    return new ActionAssignmentRejectedException(ActionAssignmentRejectedException.Reason.SAME_ASSIGNEE, now, status,
                            last, "조치 " + actionId + " 의 담당자는 이미 그 사람입니다. 다른 사람을 골라 다시 하세요.");
                }
                jdbc.update("update action set assignee = ? where id_hash = ? and id = ?", assignee, hash, actionId);
                jdbc.update("""
                        insert into action_assignment (action_id_hash, seq, from_assignee, to_assignee, kind, assigned_by,
                                                       assigned_at, note)
                        select ?, coalesce(max(seq), 0) + 1, ?, ?, 'MANUAL', ?, ?, ?
                          from action_assignment
                         where action_id_hash = ?
                        """, hash, now, assignee, assignedBy, when, note, hash);
                ActionWithHistory changed = records.detail(actionId)
                    .orElseThrow(() -> new IllegalStateException("방금 바꾼 조치 " + actionId + " 을(를) 읽지 못했습니다."));
                // 새 담당자와 옛 담당자에게 알린다 (D2 AD-455). 같은 트랜잭션이다.
                ActionNotifier.reassigned(jdbc, delivery, changed.action(), now, assignee, assignedBy, when);
                return changed;
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new ActionStorageException("조치 " + actionId + " 의 담당자를 바꾸지 못했습니다. 담당자와 이력은 함께 바뀌거나 함께 안"
                    + " 바뀝니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
        if (outcome instanceof RuntimeException refused) {
            throw refused;
        }
        return (ActionWithHistory) outcome;
    }

    private static void requireId(String id, ActionDecisionInputException.Field field, String name) {
        if (blank(id) || id.codePointCount(0, id.length()) > MAX_ID_LENGTH || !ActionGenerator.storable(id)) {
            throw new ActionDecisionInputException(field, name + "가 비었거나 너무 길거나 저장할 수 없는 글자가 있습니다. "
                    + MAX_ID_LENGTH + "자까지의 아이디를 넣어 다시 보내세요.");
        }
    }

    /** 눈에 보이는 글자가 하나도 없으면 빈 것이다 (ActionDecisions 와 같은 기준). */
    private static boolean blank(String text) {
        return text.codePoints()
            .allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c) || Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT);
    }
}
