package com.altumlab.tabnit.rules;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 조치의 상태를 바꾼다: 확정, 완료, 보류, 반려, 철회 (D8 5절, D2 AD-47, AD-447). 상태를 바꾸고 누가 언제 했는지를 이력에 남긴다. 둘은 트랜잭션 하나로 함께 된다.
 *
 * <p>상태는 전이의 표({@link ActionStatus#next})대로만 바뀐다. 완료, 반려, 철회는 끝이다: 사람이 되돌릴 수 없다.
 * 하나만 다르다: 변동 이벤트의 철회로 거둔 조치는 그 철회를 되돌릴 때 되살아난다 (D2 AD-460).
 * 확정한 조치는 보류로 돌렸다가 다시 확정할 수 있다 (조치 하나가 여러 번 확정될 수 있다).
 * 지금의 상태로 바꾼 바로 그 사람이 같은 동작을 다시 보내면, 새 이력을 남기지 않고 지금의 조치를 돌려준다 (D2 AD-325).
 * 현재 시각을 읽지 않는다. 한 때는 밖에서 받는다. 누가 했는지는 아이디를 값으로 받는다: 그 아이디가 실제 사용자인지,
 * 확정할 권한이 있는지는 부르는 쪽이 확인한다 (D2 AD-246).
 *
 * <p>부르는 쪽이 이미 트랜잭션 안이면 그 트랜잭션에 든다. 그 트랜잭션의 격리 수준은 READ COMMITTED 여야 한다:
 * 더 높은 수준에서는, 그 트랜잭션이 시작한 뒤 다른 사람이 같은 조치를 바꿨을 때 거부가 아니라 저장소의 오류
 * ({@link ActionStorageException})가 되고 그 트랜잭션은 되돌려진다. 같은 바뀜이 두 번 남지는 않는다.
 * 거부를 잡고 이어 가는 트랜잭션은 끝날 때까지 그 조치의 행을 잠근 채로 있다.
 */
public class ActionDecisions {

    /** 사유의 길이의 한도. 글자(코드 포인트)의 수다 (D2 AD-247). */
    static final int MAX_NOTE_LENGTH = 1000;

    /** 아이디의 길이의 한도. 글자(코드 포인트)의 수다. */
    static final int MAX_DECIDED_BY_LENGTH = 200;

    /** 받는 시각의 범위. 저장소가 담는 날짜의 범위와 같다 (0001 ~ 9999 년). */
    private static final Instant EARLIEST = Instant.parse("0001-01-01T00:00:00Z");

    private static final Instant LATEST = Instant.parse("+10000-01-01T00:00:00Z");

    private final JdbcTemplate jdbc;

    /** 알림의 메일을 어떻게 다루는가. */
    private final MailDelivery delivery;

    private final TransactionTemplate transaction;

    private final ActionRecords records;

    /** 완료를 지켜보는 사람들을 주는 곳 (D2 AD-560). */
    private final java.util.function.Supplier<? extends java.util.Collection<String>> completionWatchers;

    /** 메일을 보내지 않는 것으로 만든다 ({@link MailDelivery#NONE}). */
    public ActionDecisions(DataSource dataSource) {
        this(dataSource, MailDelivery.NONE);
    }

    /**
     * @param delivery 알림의 메일을 어떻게 다루는가. 설치 설정이 정한 것을 부르는 쪽이 넘긴다 (D2 AD-508)
     */
    public ActionDecisions(DataSource dataSource, MailDelivery delivery) {
        this(dataSource, delivery, List::of);
    }

    /**
     * @param delivery 알림의 메일을 어떻게 다루는가. 설치 설정이 정한 것을 부르는 쪽이 넘긴다 (D2 AD-508)
     * @param completionWatchers 조치가 완료될 때 담당자와 확정한 사람에 더해 알릴 사람들의 아이디를 주는 곳 (D2 AD-560).
     *        완료하는 요청마다 한 번 묻는다 (여러 조치를 한 번에 완료해도 한 번). 읽지 못하면 완료하지 않는다. 이 모듈은 사용자와 역할을 모른다: 누구인지는 부르는 쪽이 정한다
     */
    public ActionDecisions(DataSource dataSource, MailDelivery delivery,
            java.util.function.Supplier<? extends java.util.Collection<String>> completionWatchers) {
        Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다");
        this.completionWatchers = Objects.requireNonNull(completionWatchers, "완료를 지켜보는 사람들을 주는 곳은 반드시 있어야 합니다");
        this.delivery = Objects.requireNonNull(delivery, "메일을 다루는 방식은 반드시 있어야 합니다");
        this.jdbc = new JdbcTemplate(dataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.records = new ActionRecords(dataSource);
    }

    /**
     * 조치를 확정한다. 대기이거나 보류인 조치만 확정할 수 있다.
     *
     * @param decidedBy 누가 했는가. 사용자의 아이디. 비어 있을 수 없다
     * @param note 사유. 없어도 된다. 비어 있으면 없는 것으로 남긴다
     * @param decidedAt 언제 했는가. 밖에서 받는다. 마이크로초까지 남긴다
     * @return 바뀐 뒤의 조치와 그 이력. 같은 트랜잭션에서 읽은 것이다: 이력의 마지막 줄이 방금 한 것이다.
     *         같은 사람이 다시 보낸 확정이면 처음 한 것이 마지막 줄이다
     * @throws ActionNotFoundException 그런 조치가 없을 때
     * @throws ActionDecisionRejectedException 대기도 보류도 아닌 조치일 때 (다른 사람이 이미 확정했거나 끝난 조치다). 아무것도 바뀌지 않는다
     * @throws ActionDecisionInputException 넘긴 값이 틀렸을 때. 어느 항목인지를 담는다. {@link IllegalArgumentException} 이기도 하다
     */
    public ActionWithHistory confirm(String actionId, String decidedBy, String note, Instant decidedAt) {
        return decide(actionId, null, ActionStatus.CONFIRMED, decidedBy, note, decidedAt);
    }

    /**
     * 조치를 보류한다. 대기이거나 확정인 조치만 보류할 수 있다 (확정한 조치를 보류로 돌릴 수 있다, D2 AD-447).
     *
     * @param note 사유. 반드시 있어야 한다 (D2 AD-247)
     * @throws ActionDecisionRejectedException 다른 사람이 이미 보류했거나 끝난 조치일 때. 아무것도 바뀌지 않는다
     */
    public ActionWithHistory hold(String actionId, String decidedBy, String note, Instant decidedAt) {
        return decide(actionId, null, ActionStatus.ON_HOLD, decidedBy, note, decidedAt);
    }

    /**
     * 확정한 조치를 끝냈다고 적는다 (완료). 확정인 조치만 완료할 수 있다. 완료는 끝이다 (D2 AD-447).
     *
     * @param note 사유. 없어도 된다
     */
    public ActionWithHistory complete(String actionId, String decidedBy, String note, Instant decidedAt) {
        return decide(actionId, null, ActionStatus.DONE, decidedBy, note, decidedAt);
    }

    /**
     * 조치를 반려한다: 이 조치는 할 필요가 없다. 대기이거나 보류인 조치만 반려할 수 있다. 반려는 끝이다 (D2 AD-447).
     *
     * @param note 사유. 반드시 있어야 한다
     */
    public ActionWithHistory reject(String actionId, String decidedBy, String note, Instant decidedAt) {
        return decide(actionId, null, ActionStatus.REJECTED, decidedBy, note, decidedAt);
    }

    /**
     * 조치를 철회한다: 근거가 된 변동이 잘못됐다. 대기이거나 보류인 조치만 철회할 수 있다. 사람이 조치에 한 철회는 끝이다 (D2 AD-447, AD-460).
     *
     * @param note 사유. 반드시 있어야 한다
     */
    public ActionWithHistory withdraw(String actionId, String decidedBy, String note, Instant decidedAt) {
        return decide(actionId, null, ActionStatus.WITHDRAWN, decidedBy, note, decidedAt);
    }

    /**
     * 조치를 그 상태로 바꾼다. 전이의 표({@link ActionStatus#next})에 있는 바뀜만 된다.
     *
     * @param to 바꿀 상태
     * @throws ActionDecisionRejectedException 지금의 상태에서 그 상태로 갈 수 없을 때. 아무것도 바뀌지 않는다
     */
    public ActionWithHistory transition(String actionId, ActionStatus to, String decidedBy, String note, Instant decidedAt) {
        Objects.requireNonNull(to, "바꿀 상태는 반드시 있어야 합니다");
        return decide(actionId, null, to, decidedBy, note, decidedAt);
    }

    /**
     * 조치를 그 상태로 바꾼다. 다만 부른 사람이 본 조치가 지금의 것일 때만 바꾼다 (D2 AD-449).
     *
     * <p>본 것은 바뀐 횟수({@link Action#revision})로 견준다. 본 뒤에 한 번이라도 바뀌었으면, 지금의 상태가 본 상태와
     * 같아 보여도 (갔다가 돌아왔어도), 표에 있는 바뀜이어도 거부한다: 앞서 보낸 요청이 늦게 다시 와서 남이 바꾼 것을
     * 되돌리거나, 남이 바꾼 것을 모른 채 끝내지 못한다. 지금의 상태로 바꾼 바로 그 사람이 같은 동작을 다시 보낸 것은
     * 본 것이 옛것이어도 성공이다 (응답을 못 받아 그대로 다시 보낸 것이다, D2 AD-325).
     *
     * @param seenRevision 부른 사람이 본 조치의 바뀐 횟수. 0 이상
     * @param to 바꿀 상태
     * @throws ActionDecisionRejectedException 본 뒤에 조치가 바뀌었거나, 지금의 상태에서 그 상태로 갈 수 없을 때
     * @throws IllegalArgumentException 본 횟수가 0 보다 작을 때
     */
    public ActionWithHistory transition(String actionId, int seenRevision, ActionStatus to, String decidedBy, String note,
            Instant decidedAt) {
        if (seenRevision < 0) {
            throw new IllegalArgumentException("본 조치의 바뀐 횟수는 0 이상이어야 합니다. 받은 값: " + seenRevision + ".");
        }
        Objects.requireNonNull(to, "바꿀 상태는 반드시 있어야 합니다");
        return decide(actionId, seenRevision, to, decidedBy, note, decidedAt);
    }

    /** @param seenRevision 부른 사람이 본 조치의 바뀐 횟수. null 이면 견주지 않는다 */
    private ActionWithHistory decide(String actionId, Integer seenRevision, ActionStatus to, String decidedBy, String rawNote,
            Instant decidedAt) {
        Objects.requireNonNull(actionId, "조치의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(decidedBy, "누가 했는지는 반드시 있어야 합니다");
        Objects.requireNonNull(decidedAt, "언제 했는지는 반드시 있어야 합니다");
        requireStorable(actionId, ActionDecisionInputException.Field.ACTION_ID, "조치의 식별자");
        String note = acceptedNote(to, decidedBy, rawNote, decidedAt);
        OffsetDateTime when = OffsetDateTime.ofInstant(decidedAt.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
        String hash = RulesHash.sha256Hex(actionId);
        Object outcome;
        try {
            // 거부와 "없음"은 트랜잭션 밖에서 던진다. 안에서 던지면, 부르는 쪽이 이미 트랜잭션 안일 때 그 트랜잭션까지
            // 되돌려야 하는 것으로 표시된다.
            outcome = transaction.execute(status -> {
                Inspected now = inspect(actionId, hash, seenRevision, to, decidedBy);
                if (now == null) {
                    return new ActionNotFoundException("조치 " + actionId + " 이(가) 없습니다. 조치의 식별자를 확인하세요.");
                }
                if (now.resend()) {
                    // 같은 사람이 같은 동작을 다시 보냈다: 응답을 받지 못해 다시 누른 것이다. 아무것도 바꾸지 않고
                    // 지금의 조치와 이력을 돌려준다. 사유와 시각은 처음 것이 남는다 (D2 AD-325).
                    return records.detail(actionId)
                        .orElseThrow(() -> new IllegalStateException("조치 " + actionId + " 을(를) 읽지 못했습니다."));
                }
                if (now.stale()) {
                    // 본 뒤에 바뀌었다. 표에 있는 바뀜이어도 하지 않는다 (D2 AD-449).
                    return new ActionDecisionRejectedException(now.from(), to, seenRevision, now.last(), staleMessage(actionId,
                            seenRevision, now));
                }
                if (!now.allowed()) {
                    return new ActionDecisionRejectedException(now.from(), to, now.last(), notAllowedMessage(actionId, to, now));
                }
                return change(actionId, hash, now, to, decidedBy, note, when);
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new ActionStorageException("조치 " + actionId + " 의 상태를 바꾸지 못했습니다. 상태와 이력은 함께 바뀌거나 함께 안 바뀝니다."
                    + " 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
        if (outcome instanceof RuntimeException refused) {
            throw refused;
        }
        return (ActionWithHistory) outcome;
    }

    /** 누가, 왜, 언제를 확인하고 남길 사유를 돌려준다 (비어 있으면 null). */
    private static String acceptedNote(ActionStatus to, String decidedBy, String rawNote, Instant decidedAt) {
        if (blank(decidedBy)) {
            throw new ActionDecisionInputException(ActionDecisionInputException.Field.DECIDED_BY,
                    "누가 했는지가 비어 있습니다. 사용자의 아이디를 넣어 다시 보내세요.");
        }
        requireStorable(decidedBy, ActionDecisionInputException.Field.DECIDED_BY, "사용자의 아이디");
        if (decidedBy.codePointCount(0, decidedBy.length()) > MAX_DECIDED_BY_LENGTH) {
            throw new ActionDecisionInputException(ActionDecisionInputException.Field.DECIDED_BY,
                    "사용자의 아이디가 너무 깁니다. " + MAX_DECIDED_BY_LENGTH + "자까지 받습니다.");
        }
        if (rawNote != null && rawNote.codePointCount(0, rawNote.length()) > MAX_NOTE_LENGTH) {
            // 길이는 빈 값인지를 보기 전에 잰다. 공백뿐인 긴 값도 한도를 넘으면 받지 않는다.
            throw new ActionDecisionInputException(ActionDecisionInputException.Field.NOTE,
                    "사유가 너무 깁니다. " + MAX_NOTE_LENGTH + "자까지 받습니다. 줄여 다시 보내세요.");
        }
        String note = rawNote == null || blank(rawNote) ? null : rawNote;
        if (note == null && to.requiresNote()) {
            throw new ActionDecisionInputException(ActionDecisionInputException.Field.NOTE,
                    to.label() + "에는 사유가 반드시 있어야 합니다. 왜 그렇게 하는지 적어 다시 보내세요.");
        }
        if (note != null) {
            requireStorable(note, ActionDecisionInputException.Field.NOTE, "사유");
        }
        if (decidedAt.isBefore(EARLIEST) || !decidedAt.isBefore(LATEST)) {
            // 저장소가 담는 범위 밖이다. 저장하다가 실패하지 않도록 여기서 막는다.
            throw new ActionDecisionInputException(ActionDecisionInputException.Field.DECIDED_AT,
                    "언제 했는지는 0001 년부터 9999 년까지만 받습니다: " + decidedAt + ". 시각을 확인하세요.");
        }
        return note;
    }

    /** 잠근 조치의 지금 모습과, 그 바뀜이 되는지. */
    private record Inspected(ActionStatus from, List<ActionDecision> history, ActionDecision last, int revision, boolean resend,
            boolean stale, boolean allowed) {
    }

    /**
     * 그 조치의 행을 잠그고 지금의 상태와 이력을 읽는다. 두 사람이 함께 바꾸려 하면 뒤의 것은 앞의 것이 끝난 뒤의 상태를 본다.
     * 트랜잭션 안에서 부른다.
     *
     * @return 그런 조치가 없으면 null
     */
    private Inspected inspect(String actionId, String hash, Integer seenRevision, ActionStatus to, String decidedBy) {
        List<String> current = jdbc.query("select status from action where id_hash = ? and id = ? for update",
                (rs, row) -> rs.getString("status"), hash, actionId);
        if (current.isEmpty()) {
            return null;
        }
        ActionStatus from = ActionStatus.valueOf(current.get(0));
        // 이력을 같은 잠금 아래에서 읽는다. 바뀐 횟수(마지막 줄의 차례)와 알리는 지금의 상태가 어긋나지 않는다.
        List<ActionDecision> history = records.history(actionId);
        ActionDecision last = history.isEmpty() ? null : history.get(history.size() - 1);
        int revision = last == null ? 0 : last.seq();
        boolean stale = seenRevision != null && seenRevision != revision;
        boolean allowed = from.next().contains(to);
        // 다시 보낸 것은 그 사람이 이 조치에 직접 한 줄일 때만이다. 변동의 철회로 생긴 줄은 그 사람이 이 조치에 한 일이
        // 아니다: 그 조치를 낱개로 철회하려는 것을 "이미 했다"로 넘기면, 되돌릴 때 되살아난다 (D2 AD-460).
        boolean resend = (stale || !allowed) && from == to && last != null && last.toStatus() == to
                && last.decidedBy().equals(decidedBy) && last.cause() == null;
        return new Inspected(from, history, last, revision, resend, stale, allowed);
    }

    private static String staleMessage(String actionId, Integer seenRevision, Inspected now) {
        return "조치 " + actionId + " 은(는) 보신 뒤에 바뀌었습니다 (보신 것은 " + seenRevision + "번 바뀐 것이고 지금은 " + now.revision()
                + "번 바뀌었습니다). 지금은 " + now.from().label() + " 상태입니다. 지금의 상태와 이력을 확인한 뒤 다시 하세요.";
    }

    private static String notAllowedMessage(String actionId, ActionStatus to, Inspected now) {
        return "조치 " + actionId + " 은(는) 지금 " + now.from().label() + " 상태라 " + to.label() + "(으)로 바꿀 수 없습니다. "
                + now.from().describeNext();
    }

    /** 잠근 조치의 상태를 바꾸고 이력과 알림을 남긴다. 트랜잭션 안에서, {@link #inspect} 가 된다고 한 것에만 부른다. */
    private ActionWithHistory change(String actionId, String hash, Inspected now, ActionStatus to, String decidedBy, String note,
            OffsetDateTime when) {
        return change(actionId, hash, now, to, decidedBy, note, when, null, watchers(to));
    }

    /**
     * 그 상태로 바뀔 때 함께 알릴 "지켜보는 사람들" (D2 AD-560). 완료일 때만 묻는다. 트랜잭션마다 한 번만 부른다: 여러 조치를
     * 한 번에 완료할 때 조치마다 받는 사람이 달라지지 않는다.
     *
     * <p>읽지 못하거나 받은 아이디가 쓸 수 없는 것이면 완료하지 않는다: 조치와 알림은 함께 저장되거나 함께 저장되지 않는다.
     */
    /** 알림의 받는 사람의 길이의 한도 (D5 action_notification 의 recipient). */
    private static final int MAX_RECIPIENT_LENGTH = 200;

    private List<String> watchers(ActionStatus to) {
        if (to != ActionStatus.DONE) {
            return List.of();
        }
        List<String> watchers;
        try {
            watchers = new ArrayList<>(completionWatchers.get());
        }
        catch (RuntimeException e) {
            throw new ActionStorageException("완료를 알릴 사람을 읽지 못해 조치를 완료하지 않았습니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
        for (String watcher : watchers) {
            if (watcher == null || watcher.isBlank() || !ActionGenerator.storable(watcher)
                    || watcher.length() > MAX_RECIPIENT_LENGTH) {
                throw new ActionStorageException("완료를 알릴 사람의 아이디가 비었거나, 너무 길거나, 저장할 수 없는 글자가 있어 조치를 완료하지 않았습니다."
                        + " 사용자의 아이디를 확인한 뒤 다시 시도하세요.", null);
            }
        }
        return watchers;
    }

    /** 위와 같고, 변동 이벤트에 한 일 때문에 바뀌는 것이면 그 까닭을 이력에 남긴다 (D2 AD-460). 지켜보는 사람에게는 알리지 않는다. */
    private ActionWithHistory change(String actionId, String hash, Inspected now, ActionStatus to, String decidedBy, String note,
            OffsetDateTime when, ActionDecision.Cause cause) {
        return change(actionId, hash, now, to, decidedBy, note, when, cause, List.of());
    }

    private ActionWithHistory change(String actionId, String hash, Inspected now, ActionStatus to, String decidedBy, String note,
            OffsetDateTime when, ActionDecision.Cause cause, List<String> watchers) {
        jdbc.update("update action set status = ? where id_hash = ? and id = ?", to.name(), hash, actionId);
        jdbc.update("""
                insert into action_history (action_id_hash, seq, from_status, to_status, decided_by, decided_at, note, cause)
                select ?, coalesce(max(seq), 0) + 1, ?, ?, ?, ?, ?, ?
                  from action_history
                 where action_id_hash = ?
                """, hash, now.from().name(), to.name(), decidedBy, when, note, cause == null ? null : cause.name(), hash);
        // 바뀐 조치는 같은 트랜잭션에서 읽어 돌려준다. 끝난 뒤에 읽으면 그 사이에 다른 사람이 바꾼 상태가
        // 돌아올 수 있다 (보류한 사람이 확정된 조치를 돌려받는다).
        ActionWithHistory changed = records.detail(actionId)
            .orElseThrow(() -> new IllegalStateException("방금 바꾼 조치 " + actionId + " 을(를) 읽지 못했습니다."));
        // 담당자에게 알린다. 완료면 그 조치를 마지막으로 확정한 사람에게도 알린다 (D2 AD-455). 같은 트랜잭션이다.
        String confirmedBy = null;
        for (ActionDecision earlier : now.history()) {
            if (earlier.toStatus() == ActionStatus.CONFIRMED) {
                confirmedBy = earlier.decidedBy();
            }
        }
        if (cause == ActionDecision.Cause.CHANGE_RESTORED) {
            ActionNotifier.restored(jdbc, delivery, changed.action(), decidedBy, when);
        }
        else {
            // 완료면 지켜보는 사람들에게도 알린다 (D2 AD-560).
            ActionNotifier.statusChanged(jdbc, delivery, changed.action(), to, confirmedBy, decidedBy, when, watchers);
        }
        return changed;
    }

    /**
     * 변동 이벤트의 철회로 그 변동의 조치를 거둔다 (D2 AD-460): 대기와 보류인 조치를 모두 철회로 바꾼다. 확정한 조치와
     * 끝난 조치 (완료, 반려, 철회)는 그대로 둔다. 모두 되거나 모두 안 된다.
     *
     * <p>조치마다 이력이 한 줄 남고 (까닭: {@link ActionDecision.Cause#CHANGE_WITHDRAWN}) 담당자에게 알림이 간다.
     * 이렇게 거둔 조치는 {@link #restoreForChange} 로 되살릴 수 있다. 행은 조치의 식별자의 해시 순으로 잠근다.
     * 변동 이벤트 자신의 표시는 이 모듈이 모른다: 부르는 쪽이 한 트랜잭션으로 묶는다.
     *
     * @param note 사유. 반드시 있어야 한다. 모든 조치의 이력에 같은 것이 남는다
     * @return 거둔 수와, 그 변동의 조치의 지금 상태마다의 수. 그런 변동의 조치가 없으면 0
     */
    public ActionChangeWithdrawal withdrawForChange(String changeEventId, String decidedBy, String note, Instant decidedAt) {
        return forChange(changeEventId, decidedBy, note, decidedAt, true);
    }

    /**
     * 변동 이벤트의 철회를 되돌려, 그 철회로 거둔 조치를 거두기 전의 상태로 되살린다 (D2 AD-460): 대기였던 것은 대기로,
     * 보류였던 것은 보류로. 사람이 조치에 직접 철회한 것은 되살리지 않는다. 모두 되거나 모두 안 된다.
     *
     * <p>조치마다 이력이 한 줄 남고 (까닭: {@link ActionDecision.Cause#CHANGE_RESTORED}) 담당자에게 알림이 간다.
     * 바뀐 횟수가 는다: 철회하기 전에 본 조치로 보낸 요청은 늦은 요청이다 (D2 AD-449).
     *
     * @param note 사유. 반드시 있어야 한다
     */
    public ActionChangeWithdrawal restoreForChange(String changeEventId, String decidedBy, String note, Instant decidedAt) {
        return forChange(changeEventId, decidedBy, note, decidedAt, false);
    }

    private ActionChangeWithdrawal forChange(String changeEventId, String decidedBy, String rawNote, Instant decidedAt,
            boolean withdraw) {
        Objects.requireNonNull(changeEventId, "변동 이벤트의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(decidedBy, "누가 했는지는 반드시 있어야 합니다");
        Objects.requireNonNull(decidedAt, "언제 했는지는 반드시 있어야 합니다");
        ActionGenerator.requireStorable(changeEventId, "변동 이벤트의 식별자");
        // 누가, 왜, 언제의 규칙은 조치를 철회할 때와 같다. 되돌릴 때도 사유가 반드시 있어야 한다.
        String note = acceptedNote(ActionStatus.WITHDRAWN, decidedBy, rawNote == null || blank(rawNote) ? null : rawNote,
                decidedAt);
        OffsetDateTime when = OffsetDateTime.ofInstant(decidedAt.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
        String eventHash = RulesHash.sha256Hex(changeEventId);
        try {
            return transaction.execute(status -> {
                // 그 변동의 조치 가운데 바꿀 것을 해시 순으로 잠근다. 함께 온 다른 바뀜은 이것이 끝난 뒤의 상태를 본다.
                record Row(String id, String hash, ActionStatus status) {
                }
                List<Row> rows = jdbc.query("select id, id_hash, status from action where change_event_hash = ? and status in ("
                        + (withdraw ? "'PENDING', 'ON_HOLD'" : "'WITHDRAWN'") + ") order by id_hash for update",
                        (rs, n) -> new Row(rs.getString("id"), rs.getString("id_hash"), ActionStatus.valueOf(rs.getString("status"))),
                        eventHash);
                int changed = 0;
                for (Row row : rows) {
                    List<ActionDecision> history = records.history(row.id());
                    ActionDecision last = history.isEmpty() ? null : history.get(history.size() - 1);
                    Inspected now = new Inspected(row.status(), history, last, last == null ? 0 : last.seq(), false, false, true);
                    if (withdraw) {
                        change(row.id(), row.hash(), now, ActionStatus.WITHDRAWN, decidedBy, note, when,
                                ActionDecision.Cause.CHANGE_WITHDRAWN);
                        changed++;
                    }
                    else if (last != null && last.cause() == ActionDecision.Cause.CHANGE_WITHDRAWN) {
                        // 변동의 철회로 거둔 것만 되살린다. 거두기 전의 상태로 돌아간다.
                        change(row.id(), row.hash(), now, last.fromStatus(), decidedBy, note, when,
                                ActionDecision.Cause.CHANGE_RESTORED);
                        changed++;
                    }
                }
                Map<ActionStatus, Integer> counts = new java.util.EnumMap<>(ActionStatus.class);
                jdbc.query("select status, count(*) as n from action where change_event_hash = ? group by status",
                        rs -> {
                            counts.put(ActionStatus.valueOf(rs.getString("status")), rs.getInt("n"));
                        }, eventHash);
                return new ActionChangeWithdrawal(changeEventId, changed, counts);
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new ActionStorageException("변동 이벤트 " + changeEventId + " 의 조치를 " + (withdraw ? "거두지" : "되살리지")
                    + " 못했습니다. 모두 함께 바뀌거나 함께 안 바뀝니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
    }

    /** 한 번에 바꿀 수 있는 조치의 수 (D2 AD-457). */
    public static final int MAX_BULK = 500;

    /**
     * 한 번에 바꿀 조치 하나와, 부른 사람이 본 그 조치의 바뀐 횟수.
     *
     * @param revision 본 조치의 바뀐 횟수 ({@link Action#revision}). 0 이상
     */
    public record Seen(String actionId, int revision) {

        public Seen {
            Objects.requireNonNull(actionId, "조치의 식별자는 반드시 있어야 합니다");
            if (revision < 0) {
                throw new IllegalArgumentException("본 조치의 바뀐 횟수는 0 이상이어야 합니다. 받은 값: " + revision + ".");
            }
        }
    }

    /**
     * 여러 조치를 한 번에 그 상태로 바꾼다 (D2 AD-457). <strong>모두 되거나 모두 안 된다</strong>: 하나라도 없거나, 본 뒤에
     * 바뀌었거나, 지금의 상태에서 갈 수 없으면 아무것도 바꾸지 않고 안 된 것을 모두 알린다.
     *
     * <p>조치마다 하는 일은 {@link #transition(String, int, ActionStatus, String, String, Instant)} 와 같다: 조치마다 이력이
     * 한 줄 남고 알림이 간다. 사유와 시각은 모두에 같은 것이 남는다. 같은 사람이 같은 동작을 다시 보낸 조치는 된 것으로
     * 치고 바꾸지 않는다 (D2 AD-325). 행은 조치의 식별자의 해시 순으로 잠근다: 두 사람이 겹치는 묶음을 함께 바꿔도 서로를
     * 기다리다 멈추지 않는다.
     *
     * @param seen 바꿀 조치와 본 횟수. 1 개부터 {@link #MAX_BULK} 개까지. 같은 조치가 두 번 있을 수 없다
     * @return 바뀐 뒤의 조치와 이력. 준 차례대로다
     * @throws ActionBulkRejectedException 하나라도 안 될 때. 아무것도 바뀌지 않는다
     * @throws ActionDecisionInputException 누가, 왜, 언제 또는 조치의 식별자가 틀렸을 때
     * @throws IllegalArgumentException 조치가 없거나 너무 많거나 같은 조치가 두 번 있을 때
     */
    public List<ActionWithHistory> transitionAll(List<Seen> seen, ActionStatus to, String decidedBy, String rawNote,
            Instant decidedAt) {
        Objects.requireNonNull(seen, "바꿀 조치의 목록은 반드시 있어야 합니다");
        Objects.requireNonNull(to, "바꿀 상태는 반드시 있어야 합니다");
        Objects.requireNonNull(decidedBy, "누가 했는지는 반드시 있어야 합니다");
        Objects.requireNonNull(decidedAt, "언제 했는지는 반드시 있어야 합니다");
        if (seen.isEmpty()) {
            throw new IllegalArgumentException("바꿀 조치가 없습니다. 조치를 하나 이상 넣어 다시 보내세요.");
        }
        if (seen.size() > MAX_BULK) {
            throw new IllegalArgumentException("한 번에 바꿀 수 있는 조치는 " + MAX_BULK + "개까지입니다. 받은 수: " + seen.size()
                    + ". 나눠서 보내세요.");
        }
        // 잠그는 차례: 해시의 글자 코드 순. 같은 조치가 두 번 있는지도 여기서 본다.
        SortedMap<String, String> idByHash = new TreeMap<>();
        int position = 0;
        for (Seen item : seen) {
            position++;
            Objects.requireNonNull(item, "바꿀 조치의 목록의 " + position + "번째 값이 없습니다");
            requireStorable(item.actionId(), ActionDecisionInputException.Field.ACTION_ID, "조치의 식별자 (" + position + "번째)");
            if (idByHash.put(RulesHash.sha256Hex(item.actionId()), item.actionId()) != null) {
                throw new IllegalArgumentException("조치 " + item.actionId() + " 이(가) 두 번 들어 있습니다 (" + position
                        + "번째). 조치마다 한 번만 넣어 다시 보내세요.");
            }
        }
        String note = acceptedNote(to, decidedBy, rawNote, decidedAt);
        OffsetDateTime when = OffsetDateTime.ofInstant(decidedAt.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
        Map<String, Integer> seenRevision = new HashMap<>();
        for (Seen item : seen) {
            seenRevision.put(item.actionId(), item.revision());
        }
        Object outcome;
        try {
            // 거부는 트랜잭션 밖에서 던진다 (하나씩 바꿀 때와 같다). 거부할 때는 아무것도 쓰지 않았다.
            outcome = transaction.execute(status -> {
                // 먼저 모두 잠그고 본다. 하나라도 안 되면 쓰기 전에 그만둔다.
                Map<String, Inspected> inspected = new HashMap<>();
                Map<String, String> hashById = new HashMap<>();
                for (Map.Entry<String, String> entry : idByHash.entrySet()) {
                    String actionId = entry.getValue();
                    hashById.put(actionId, entry.getKey());
                    inspected.put(actionId, inspect(actionId, entry.getKey(), seenRevision.get(actionId), to, decidedBy));
                }
                List<ActionBulkRejectedException.Refusal> refusals = new ArrayList<>();
                for (Seen item : seen) {
                    Inspected now = inspected.get(item.actionId());
                    if (now == null) {
                        refusals.add(new ActionBulkRejectedException.Refusal(item.actionId(),
                                ActionBulkRejectedException.Reason.NOT_FOUND, null, null,
                                "조치 " + item.actionId() + " 이(가) 없습니다. 조치의 식별자를 확인하세요."));
                    }
                    else if (now.resend()) {
                        continue;
                    }
                    else if (now.stale()) {
                        refusals.add(new ActionBulkRejectedException.Refusal(item.actionId(),
                                ActionBulkRejectedException.Reason.STALE, now.from(), now.revision(),
                                staleMessage(item.actionId(), item.revision(), now)));
                    }
                    else if (!now.allowed()) {
                        refusals.add(new ActionBulkRejectedException.Refusal(item.actionId(),
                                ActionBulkRejectedException.Reason.NOT_ALLOWED, now.from(), now.revision(),
                                notAllowedMessage(item.actionId(), to, now)));
                    }
                }
                if (!refusals.isEmpty()) {
                    return new ActionBulkRejectedException(to, seen.size(), refusals);
                }
                List<ActionWithHistory> changed = new ArrayList<>();
                // 지켜보는 사람들은 한 번만 묻는다: 이 묶음의 모든 조치가 같은 사람들에게 알린다. 바꿀 조치가 하나도 없으면
                // (모두 다시 보낸 것이다) 묻지 않는다: 하나씩 바꿀 때와 같다.
                boolean anyToChange = seen.stream().anyMatch(item -> !inspected.get(item.actionId()).resend());
                List<String> watchers = anyToChange ? watchers(to) : List.of();
                for (Seen item : seen) {
                    Inspected now = inspected.get(item.actionId());
                    if (now.resend()) {
                        changed.add(records.detail(item.actionId())
                            .orElseThrow(() -> new IllegalStateException("조치 " + item.actionId() + " 을(를) 읽지 못했습니다.")));
                    }
                    else {
                        changed.add(change(item.actionId(), hashById.get(item.actionId()), now, to, decidedBy, note, when, null,
                                watchers));
                    }
                }
                return changed;
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new ActionStorageException("조치 " + seen.size() + "건의 상태를 바꾸지 못했습니다. 모두 함께 바뀌거나 함께 안 바뀝니다."
                    + " 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
        if (outcome instanceof RuntimeException refused) {
            throw refused;
        }
        @SuppressWarnings("unchecked")
        List<ActionWithHistory> changed = (List<ActionWithHistory>) outcome;
        return List.copyOf(changed);
    }

    /**
     * "누가 했는가"로 받을 수 있는 값인가: 빈 값이 아니고, 200자 이하이고, 저장할 수 있는 글자다.
     * 부르는 쪽이 그 값을 미리 정해 둘 때 (설정 등) 확인하는 데 쓴다.
     */
    public static boolean isAcceptableDecidedBy(String decidedBy) {
        return decidedBy != null && !blank(decidedBy) && ActionGenerator.storable(decidedBy)
                && decidedBy.codePointCount(0, decidedBy.length()) <= MAX_DECIDED_BY_LENGTH;
    }

    /**
     * 빈 값인가. 눈에 보이는 글자가 하나도 없으면 빈 것으로 본다: 공백, 줄바꿈, 끊지 않는 공백, 제어 글자, 폭 없는 글자뿐인 값.
     * 저장소의 제약(공백뿐인 값을 받지 않는다)보다 넓게 잡는다: 여기를 지난 값이 저장소에서 걸리지 않는다.
     * 눈에 보이지 않는 글자로 "반드시 적는다"를 지나가지 못하게 한다.
     */
    private static boolean blank(String text) {
        return text.codePoints()
            .allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c) || Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT);
    }

    private static void requireStorable(String text, ActionDecisionInputException.Field field, String name) {
        if (!ActionGenerator.storable(text)) {
            throw new ActionDecisionInputException(field,
                    name + "에 저장할 수 없는 글자(NUL 이나 짝 없는 대리 문자)가 들어 있습니다. 그 글자를 빼고 다시 보내세요.");
        }
    }
}
