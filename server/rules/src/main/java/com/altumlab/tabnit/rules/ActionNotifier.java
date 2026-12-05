package com.altumlab.tabnit.rules;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 알림을 만든다 (D8 5절, D2 AD-455). 조치를 만들거나 바꾸는 트랜잭션 안에서 불린다: 조치와 알림은 함께 저장되거나 함께
 * 저장되지 않는다.
 *
 * <p>그 일을 한 사람 자신에게는 알리지 않는다. 받을 사람이 없으면 (미배정) 알림이 없다. 넣는 차례는 정해져 있다:
 * 조치를 만들 때는 조치의 차례, 상태가 바뀔 때는 받는 사람의 아이디의 글자 코드 순, 담당자가 바뀔 때는 새 담당자 다음에
 * 옛 담당자다. 메일은 실제로 보내지 않는다: 보낼 내용이 될 제목과 본문을 남기고, 설치 설정이 모의 발송이면 보낸 것으로
 * 적는다 ({@link MailDelivery}). 사유는 옮기지 않는다 (사람의 이름 같은
 * 것이 들 수 있다).
 */
final class ActionNotifier {

    /** 제목의 길이의 한도. 글자(코드 포인트)의 수다. 넘으면 자르고 끝에 표시를 둔다. */
    private static final int MAX_TITLE_LENGTH = 300;

    private ActionNotifier() {
    }

    /** 조치를 만들 때 표가 정한 담당자들에게 알린다. 누가는 없다. */
    static void assignedOnCreation(JdbcTemplate jdbc, MailDelivery delivery, List<Action> actions, OffsetDateTime when) {
        List<Object[]> rows = new ArrayList<>();
        for (Action action : actions) {
            if (action.assignee() != null) {
                rows.add(row(action.assignee(), ActionNotification.Kind.ASSIGNED, action, null, when, null));
            }
        }
        insert(jdbc, delivery, rows);
    }

    /** 담당자가 바뀌었다: 새 담당자와 옛 담당자에게 알린다. */
    static void reassigned(JdbcTemplate jdbc, MailDelivery delivery, Action action, String oldAssignee, String newAssignee, String actor,
            OffsetDateTime when) {
        List<Object[]> rows = new ArrayList<>();
        if (!newAssignee.equals(actor)) {
            rows.add(row(newAssignee, ActionNotification.Kind.ASSIGNED, action, actor, when, null));
        }
        if (oldAssignee != null && !oldAssignee.equals(actor) && !oldAssignee.equals(newAssignee)) {
            rows.add(row(oldAssignee, ActionNotification.Kind.UNASSIGNED, action, actor, when, newAssignee));
        }
        insert(jdbc, delivery, rows);
    }

    /**
     * 상태가 바뀌었다: 담당자에게 알린다. 완료면 그 조치를 확정한 사람에게도 알린다.
     *
     * @param confirmedBy 그 조치를 마지막으로 확정한 사람. 완료가 아니거나 없으면 null
     * @param completionWatchers 완료를 지켜보는 사람들 (D2 AD-560). 완료일 때만 알린다. 받는 사람이 겹치면 한 번만 알린다
     */
    static void statusChanged(JdbcTemplate jdbc, MailDelivery delivery, Action action, ActionStatus to, String confirmedBy, String actor,
            OffsetDateTime when, Collection<String> completionWatchers) {
        TreeSet<String> recipients = new TreeSet<>(RulesOrder.STRINGS);
        if (action.assignee() != null) {
            recipients.add(action.assignee());
        }
        if (to == ActionStatus.DONE && confirmedBy != null) {
            recipients.add(confirmedBy);
        }
        if (to == ActionStatus.DONE) {
            recipients.addAll(completionWatchers);
        }
        recipients.remove(actor);
        ActionNotification.Kind kind = switch (to) {
            case CONFIRMED -> ActionNotification.Kind.CONFIRMED;
            case DONE -> ActionNotification.Kind.DONE;
            case ON_HOLD -> ActionNotification.Kind.ON_HOLD;
            case REJECTED -> ActionNotification.Kind.REJECTED;
            case WITHDRAWN -> ActionNotification.Kind.WITHDRAWN;
            case PENDING -> throw new IllegalStateException("대기로 바뀌는 길은 없습니다. 알릴 것이 없습니다.");
        };
        List<Object[]> rows = new ArrayList<>();
        for (String recipient : recipients) {
            rows.add(row(recipient, kind, action, actor, when, null));
        }
        insert(jdbc, delivery, rows);
    }

    /** 변동의 철회를 되돌려 조치가 되살아났다: 담당자에게 알린다 (D2 AD-460). 되돌린 사람 자신에게는 알리지 않는다. */
    static void restored(JdbcTemplate jdbc, MailDelivery delivery, Action action, String actor, OffsetDateTime when) {
        if (action.assignee() == null || action.assignee().equals(actor)) {
            return;
        }
        List<Object[]> rows = new ArrayList<>();
        rows.add(row(action.assignee(), ActionNotification.Kind.RESTORED, action, actor, when, null));
        insert(jdbc, delivery, rows);
    }

    /**
     * 변동이 감지된 판을 알린다 (D2 AD-560): 받는 사람마다 하나다. 받는 사람의 아이디의 글자 코드 순으로 넣는다. 그 판을
     * 넣은 사람 자신에게는 알리지 않는다.
     *
     * @return 만든 알림의 수
     */
    static int changeDetected(JdbcTemplate jdbc, MailDelivery delivery, ChangeNotice notice, Collection<String> recipients,
            OffsetDateTime when) {
        TreeSet<String> wanted = new TreeSet<>(RulesOrder.STRINGS);
        wanted.addAll(recipients);
        if (notice.actor() != null) {
            wanted.remove(notice.actor());
        }
        if (wanted.isEmpty()) {
            return 0;
        }
        String title = cut("변동이 감지되었습니다: 입력 자료 " + notice.inputSourceId() + " 의 " + notice.editionNo() + "판에서 "
                + notice.total() + "건");
        StringBuilder body = new StringBuilder();
        body.append("변동이 감지되었습니다.\n\n");
        body.append("Pack: ").append(notice.packId()).append('\n');
        body.append("입력 자료: ").append(notice.inputSourceId()).append('\n');
        body.append("판: ").append(notice.editionNo()).append("판 (적용일 ").append(notice.effectiveDate()).append(")\n");
        body.append("변동: 추가 ").append(notice.added()).append("건, 변경 ").append(notice.changed()).append("건, 삭제 ")
            .append(notice.removed()).append("건\n");
        body.append(notice.actor() == null ? "사람이 넣은 판이 아닙니다 (예약 수집).\n" : "넣은 사람: " + notice.actor() + "\n");
        boolean mock = switch (delivery) {
            case NONE -> false;
            case MOCK -> true;
        };
        List<Object[]> rows = new ArrayList<>();
        for (String recipient : wanted) {
            rows.add(new Object[] {recipient, notice.actor(), when, title, body.toString(), mock ? "MOCK_SENT" : "NOT_SENT",
                    mock ? when : null, notice.packId(), notice.inputSourceId(), notice.editionId()});
        }
        jdbc.batchUpdate("""
                insert into action_notification (recipient, kind, actor, created_at, title, body, mail_status, mail_sent_at,
                                                 pack_id, input_source_id, edition_id)
                values (?, 'CHANGE_DETECTED', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, rows);
        return rows.size();
    }

    private static Object[] row(String recipient, ActionNotification.Kind kind, Action action, String actor, OffsetDateTime when,
            String newAssignee) {
        String what = switch (kind) {
            case ASSIGNED -> "조치가 배정되었습니다";
            case UNASSIGNED -> "조치의 담당자가 바뀌었습니다";
            case CONFIRMED -> "조치가 확정되었습니다";
            case DONE -> "조치가 완료되었습니다";
            case ON_HOLD -> "조치가 보류되었습니다";
            case REJECTED -> "조치가 반려되었습니다";
            case WITHDRAWN -> "조치가 철회되었습니다";
            case RESTORED -> "조치가 되살아났습니다 (변동의 철회를 되돌렸습니다)";
            case CHANGE_DETECTED -> throw new IllegalStateException("판의 알림은 조치의 알림으로 만들지 않습니다.");
        };
        StringBuilder body = new StringBuilder();
        body.append(what).append(".\n\n");
        body.append("할 일: ").append(action.actionText()).append('\n');
        body.append("규칙: ").append(action.ruleNo()).append(' ').append(action.ruleLabel()).append('\n');
        body.append("대상: ").append(action.targetEntityId()).append('\n');
        body.append("기한: ").append(action.dueDate()).append('\n');
        if (kind == ActionNotification.Kind.UNASSIGNED) {
            body.append("새 담당자: ").append(newAssignee).append('\n');
        }
        body.append(actor == null ? "Pack 의 배정 표가 정했습니다.\n" : "한 사람: " + actor + "\n");
        return new Object[] {recipient, kind.name(), RulesHash.sha256Hex(action.id()), actor, when,
                cut(what + ": " + action.actionText()), body.toString()};
    }

    /**
     * 알림을 넣는다. 모의 발송이면 같은 줄에 "모의 발송됨"과 보낸 때를 함께 적는다 (D2 AD-508): 알림과 모의 발송의 기록은
     * 함께 저장되거나 함께 저장되지 않는다. 보낸 때는 그 일이 일어난 때다 (현재 시각을 읽지 않는다). 실제로 보내는 것은 없다.
     */
    private static void insert(JdbcTemplate jdbc, MailDelivery delivery, List<Object[]> rows) {
        if (rows.isEmpty()) {
            return;
        }
        boolean mock = switch (delivery) {
            case NONE -> false;
            case MOCK -> true;
        };
        // 다섯째 인자가 그 일이 일어난 때다: 모의 발송이면 보낸 때로도 쓴다.
        jdbc.batchUpdate(mock ? """
                insert into action_notification (recipient, kind, action_id_hash, actor, created_at, title, body, mail_status,
                                                 mail_sent_at)
                values (?, ?, ?, ?, ?, ?, ?, 'MOCK_SENT', ?)
                """ : """
                insert into action_notification (recipient, kind, action_id_hash, actor, created_at, title, body)
                values (?, ?, ?, ?, ?, ?, ?)
                """, mock ? rows.stream().map(row -> {
                    Object[] with = java.util.Arrays.copyOf(row, row.length + 1);
                    with[row.length] = row[4];
                    return with;
                }).toList() : rows);
    }

    private static String cut(String title) {
        // 제목은 한 줄이다: 줄바꿈과 제어 글자는 빈칸으로 바꾼다.
        StringBuilder line = new StringBuilder();
        title.codePoints().forEach(c -> line.appendCodePoint(Character.isISOControl(c) ? ' ' : c));
        String text = line.toString();
        if (text.codePointCount(0, text.length()) <= MAX_TITLE_LENGTH) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, MAX_TITLE_LENGTH - 1)) + "…";
    }
}
