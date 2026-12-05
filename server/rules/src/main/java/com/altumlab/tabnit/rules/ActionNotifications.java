package com.altumlab.tabnit.rules;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 수신함: 한 사람이 받은 알림을 읽고, 읽었다고 표시한다 (D7 7절 "수신함", D2 AD-455).
 *
 * <p>알림은 조치를 만들거나 바꾸는 쪽이 만든다 ({@link ActionNotifier}). 여기서는 받는 사람의 것만 다룬다: 남의 알림을
 * 읽거나 읽음으로 표시하는 길이 없다. 현재 시각을 읽지 않는다: 읽은 때는 밖에서 받는다.
 */
public class ActionNotifications {

    private final JdbcTemplate jdbc;

    /** 전체 수, 안 읽은 수, 그 쪽을 한 시점의 것으로 읽는다. */
    private final TransactionTemplate snapshot;

    /** 판의 알림을 넣는 트랜잭션: 받는 사람 모두에게 생기거나 아무에게도 생기지 않는다. */
    private final TransactionTemplate write;

    /** 판의 알림을 만들 때 메일을 어떻게 다루는가. */
    private final MailDelivery delivery;

    /** 메일을 보내지 않는 것으로 만든다 ({@link MailDelivery#NONE}). */
    public ActionNotifications(DataSource dataSource) {
        this(dataSource, MailDelivery.NONE);
    }

    /**
     * @param delivery 판의 알림의 메일을 어떻게 다루는가. 설치 설정이 정한 것을 부르는 쪽이 넘긴다 (D2 AD-508)
     */
    public ActionNotifications(DataSource dataSource, MailDelivery delivery) {
        Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다");
        this.delivery = Objects.requireNonNull(delivery, "메일을 다루는 방식은 반드시 있어야 합니다");
        this.jdbc = new JdbcTemplate(dataSource);
        this.write = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.snapshot = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    /**
     * 한 사람의 알림을 나눠 읽는다. 가장 최근 것부터다: 일어난 때의 내림차순, 같으면 번호의 내림차순 (번호는 겹치지 않는다).
     *
     * @param recipient 받는 사람의 아이디
     * @param unreadOnly 안 읽은 것만
     * @param offset 건너뛸 수. 0 이상
     * @param limit 한 번에 받을 수. 1 이상. 위쪽 한도는 부르는 쪽이 정한다
     */
    public NotificationPage inbox(String recipient, boolean unreadOnly, int offset, int limit) {
        requireRecipient(recipient);
        if (offset < 0) {
            throw new IllegalArgumentException("건너뛸 수는 0 이상이어야 합니다. 받은 값: " + offset + ".");
        }
        if (limit < 1) {
            throw new IllegalArgumentException("한 번에 받을 수는 1 이상이어야 합니다. 받은 값: " + limit + ".");
        }
        String where = " where n.recipient = ?" + (unreadOnly ? " and n.read_at is null" : "");
        try {
            return snapshot.execute(tx -> {
                Integer total = jdbc.queryForObject("select count(*) from action_notification n" + where, Integer.class, recipient);
                Integer unread = jdbc.queryForObject(
                        "select count(*) from action_notification n where n.recipient = ? and n.read_at is null", Integer.class,
                        recipient);
                List<ActionNotification> items = jdbc.query("""
                        select n.id, n.recipient, n.kind, a.id as action_id, coalesce(a.pack_id, n.pack_id) as pack_id,
                               s.change_event_id, n.input_source_id, n.edition_id, n.actor, n.created_at,
                               n.read_at, n.title, n.body, n.mail_status, n.mail_sent_at
                          from action_notification n
                          left join action a on a.id_hash = n.action_id_hash
                          left join impact_scope s on s.change_event_hash = a.change_event_hash
                        """ + where + " order by n.created_at desc, n.id desc limit ? offset ?", ActionNotifications::read,
                        recipient, limit, offset);
                return new NotificationPage(items, total == null ? 0 : total, unread == null ? 0 : unread);
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new ActionStorageException("알림을 읽지 못했습니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
    }

    /**
     * 변동이 감지된 판을 알린다 (D2 AD-560): 받는 사람마다 알림 하나다. 그 판을 넣은 사람 자신에게는 알리지 않는다. 받는
     * 사람이 겹치면 한 번만 알린다. 누가 받는지는 부르는 쪽이 정한다 (이 모듈은 사용자와 역할을 모른다). 같은 판으로 두 번
     * 부르면 두 번 생긴다: 판마다 한 번 부르는 것은 부르는 쪽이 지킨다.
     *
     * @param when 그 판을 받은 때. 밖에서 받는다
     * @return 만든 알림의 수
     * @throws IllegalArgumentException 변동이 하나도 없는 판일 때, 받는 사람의 아이디가 비었거나 저장할 수 없을 때
     */
    public int changeDetected(ChangeNotice notice, Collection<String> recipients, Instant when) {
        Objects.requireNonNull(notice, "알릴 판은 반드시 있어야 합니다");
        Objects.requireNonNull(recipients, "받는 사람은 반드시 있어야 합니다");
        Objects.requireNonNull(when, "받은 때는 반드시 있어야 합니다");
        if (notice.total() == 0) {
            throw new IllegalArgumentException("변동이 없는 판은 알리지 않습니다. 변동이 있는 판만 넘기세요.");
        }
        recipients.forEach(ActionNotifications::requireRecipient);
        try {
            Integer made = write.execute(tx -> ActionNotifier.changeDetected(jdbc, delivery, notice, recipients,
                    OffsetDateTime.ofInstant(when.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC)));
            return made == null ? 0 : made;
        }
        catch (DataAccessException | TransactionException e) {
            throw new ActionStorageException("변동이 감지된 판의 알림을 저장하지 못했습니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
    }

    /**
     * 모의 발송함: 모의로 보낸 메일을 받는 사람을 가리지 않고 나눠 읽는다 (D2 AD-508). 가장 최근에 보낸 것부터다: 보낸 때의
     * 내림차순, 같으면 번호의 내림차순 (번호는 겹치지 않는다). 보내지 않은 알림은 없다. 읽기만 한다: 읽음 표시와 무관하다.
     *
     * <p>남의 알림의 제목과 본문이 들어 있다. 누가 볼 수 있는지는 부르는 쪽이 정한다.
     *
     * @param offset 건너뛸 수. 0 이상
     * @param limit 한 번에 받을 수. 1 이상. 위쪽 한도는 부르는 쪽이 정한다
     */
    public MockMailPage mockMails(int offset, int limit) {
        if (offset < 0) {
            throw new IllegalArgumentException("건너뛸 수는 0 이상이어야 합니다. 받은 값: " + offset + ".");
        }
        if (limit < 1) {
            throw new IllegalArgumentException("한 번에 받을 수는 1 이상이어야 합니다. 받은 값: " + limit + ".");
        }
        try {
            return snapshot.execute(tx -> {
                Integer total = jdbc.queryForObject("select count(*) from action_notification n where n.mail_status = 'MOCK_SENT'",
                        Integer.class);
                List<ActionNotification> items = jdbc.query("""
                        select n.id, n.recipient, n.kind, a.id as action_id, coalesce(a.pack_id, n.pack_id) as pack_id,
                               s.change_event_id, n.input_source_id, n.edition_id, n.actor, n.created_at,
                               n.read_at, n.title, n.body, n.mail_status, n.mail_sent_at
                          from action_notification n
                          left join action a on a.id_hash = n.action_id_hash
                          left join impact_scope s on s.change_event_hash = a.change_event_hash
                         where n.mail_status = 'MOCK_SENT'
                         order by n.mail_sent_at desc, n.id desc limit ? offset ?
                        """, ActionNotifications::read, limit, offset);
                return new MockMailPage(items, total == null ? 0 : total);
            });
        }
        catch (DataAccessException | TransactionException e) {
            throw new ActionStorageException("모의 발송함을 읽지 못했습니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
    }

    private static ActionNotification read(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        OffsetDateTime readAt = rs.getObject("read_at", OffsetDateTime.class);
        OffsetDateTime mailSentAt = rs.getObject("mail_sent_at", OffsetDateTime.class);
        return new ActionNotification(rs.getLong("id"), rs.getString("recipient"),
                ActionNotification.Kind.valueOf(rs.getString("kind")), rs.getString("action_id"), rs.getString("pack_id"),
                rs.getString("change_event_id"), rs.getString("input_source_id"), rs.getString("edition_id"),
                rs.getString("actor"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(), readAt == null ? null : readAt.toInstant(),
                rs.getString("title"), rs.getString("body"), ActionNotification.MailStatus.valueOf(rs.getString("mail_status")),
                mailSentAt == null ? null : mailSentAt.toInstant());
    }

    /** 그 사람의 안 읽은 알림의 수. 화면의 위 띠가 묻는다: 알림의 내용은 읽지 않는다. */
    public int unreadCount(String recipient) {
        requireRecipient(recipient);
        try {
            Integer unread = jdbc.queryForObject(
                    "select count(*) from action_notification n where n.recipient = ? and n.read_at is null", Integer.class,
                    recipient);
            return unread == null ? 0 : unread;
        }
        catch (DataAccessException e) {
            throw new ActionStorageException("알림을 읽지 못했습니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
    }

    /**
     * 알림을 읽음으로 표시한다. 그 사람의 것이고 아직 읽지 않은 것만 바뀐다: 남의 것, 없는 번호, 이미 읽은 것은 그대로다.
     *
     * @param readAt 읽은 때. 밖에서 받는다
     * @return 읽음으로 바뀐 알림의 수
     */
    public int markRead(String recipient, Collection<Long> ids, Instant readAt) {
        requireRecipient(recipient);
        Objects.requireNonNull(ids, "알림의 번호는 반드시 있어야 합니다");
        Objects.requireNonNull(readAt, "읽은 때는 반드시 있어야 합니다");
        // 번호의 차례에 결과가 달리지 않는다. 같은 번호는 한 번만 본다.
        TreeSet<Long> wanted = new TreeSet<>(ids);
        if (wanted.isEmpty()) {
            return 0;
        }
        List<Object> arguments = new ArrayList<>();
        arguments.add(OffsetDateTime.ofInstant(readAt.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC));
        arguments.add(recipient);
        arguments.addAll(wanted);
        String marks = String.join(", ", wanted.stream().map(id -> "?").toList());
        try {
            return jdbc.update("update action_notification set read_at = ? where recipient = ? and read_at is null and id in ("
                    + marks + ")", arguments.toArray());
        }
        catch (DataAccessException e) {
            throw new ActionStorageException("알림을 읽음으로 표시하지 못했습니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
    }

    /** 그 사람의 안 읽은 알림을 모두 읽음으로 표시한다. @return 읽음으로 바뀐 알림의 수 */
    public int markAllRead(String recipient, Instant readAt) {
        requireRecipient(recipient);
        Objects.requireNonNull(readAt, "읽은 때는 반드시 있어야 합니다");
        try {
            return jdbc.update("update action_notification set read_at = ? where recipient = ? and read_at is null",
                    OffsetDateTime.ofInstant(readAt.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC), recipient);
        }
        catch (DataAccessException e) {
            throw new ActionStorageException("알림을 읽음으로 표시하지 못했습니다. 저장소의 상태를 확인한 뒤 다시 시도하세요.", e);
        }
    }

    private static void requireRecipient(String recipient) {
        Objects.requireNonNull(recipient, "받는 사람은 반드시 있어야 합니다");
        if (recipient.isBlank() || !ActionGenerator.storable(recipient)) {
            throw new IllegalArgumentException("받는 사람의 아이디가 비었거나 저장할 수 없는 글자가 있습니다.");
        }
    }
}
