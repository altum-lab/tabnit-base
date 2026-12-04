package com.altumlab.tabnit.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import com.altumlab.tabnit.core.EntityRef;
import com.altumlab.tabnit.core.ImpactDirection;
import com.altumlab.tabnit.core.ImpactQuery;
import com.altumlab.tabnit.core.ImpactRequest;
import com.altumlab.tabnit.core.ImpactScope;
import com.altumlab.tabnit.core.NewRelation;
import com.altumlab.tabnit.core.Provenance;
import com.altumlab.tabnit.core.RelationStore;
import com.altumlab.tabnit.core.ValidityPeriod;
import com.altumlab.tabnit.pack.AssignmentDefinition;
import com.altumlab.tabnit.pack.EntityTypeDefinition;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackImpactDirection;
import com.altumlab.tabnit.pack.RelationTypeDefinition;
import com.altumlab.tabnit.pack.RuleChangeKind;
import com.altumlab.tabnit.pack.RuleDefinition;
import com.altumlab.tabnit.pack.RuleSubject;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 메일의 모의 발송 (D8 5절, D2 AD-508, 카드 B-34). 설치 설정으로 켜면 알림마다 "모의 발송됨"과 보낸 때를 남긴다.
 * 실제로 보내는 것은 없다. 끄면 앞과 같다.
 */
class MockMailDeliveryTest {

    private static final Instant AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final Instant NOW = Instant.parse("2026-06-02T03:04:05.123456Z");

    private static final Instant WHEN = Instant.parse("2026-06-03T09:10:11.123456Z");

    private static final LocalDate START = LocalDate.parse("2026-01-01");

    private static final LocalDate D = LocalDate.parse("2026-06-01");

    private static final Provenance SOURCE = new Provenance("src", 1);

    private static final BasisEdition EDITION = new BasisEdition("src", 2);

    private static final List<RuleChangeKind> ALL = List.of(RuleChangeKind.values());

    private final RelationStore relations = new RelationStore(RulesTestDatabase.dataSource());

    private final ImpactQuery impact = new ImpactQuery(RulesTestDatabase.dataSource());

    private final ActionGenerator plain = new ActionGenerator(RulesTestDatabase.dataSource());

    private final ActionGenerator mocking = new ActionGenerator(RulesTestDatabase.dataSource(), MailDelivery.MOCK);

    private final ActionNotifications notifications = new ActionNotifications(RulesTestDatabase.dataSource());

    @Test
    void 켜면_알림마다_모의_발송됨과_보낸_때가_남고_보낸_때는_그_일이_일어난_때다() {
        String p = "mm-on";
        List<Action> made = make(mocking, p, 3, p + "-ga");

        List<ActionNotification> inbox = notifications.inbox(p + "-ga", false, 0, 50).items();
        assertThat(inbox).hasSize(3);
        assertThat(inbox).allSatisfy(item -> {
            assertThat(item.mailStatus()).isEqualTo(ActionNotification.MailStatus.MOCK_SENT);
            // 현재 시각을 읽지 않는다: 보낸 때는 밖에서 받은 그 일의 때다.
            assertThat(item.mailSentAt()).isEqualTo(NOW.truncatedTo(ChronoUnit.MICROS));
            assertThat(item.mailSentAt()).isEqualTo(item.createdAt());
        });

        // 상태를 바꾸는 쪽과 담당자를 바꾸는 쪽도 같다.
        new ActionDecisions(RulesTestDatabase.dataSource(), MailDelivery.MOCK).confirm(made.get(0).id(), p + "-boss", null, WHEN);
        new ActionAssignments(RulesTestDatabase.dataSource(), MailDelivery.MOCK).reassign(made.get(1).id(), made.get(1).assignmentRevision(), p + "-na",
                p + "-boss", "맡긴다", WHEN.plusSeconds(1));
        assertThat(notifications.inbox(p + "-ga", false, 0, 50).items()).hasSize(5).allSatisfy(item -> {
            assertThat(item.mailStatus()).isEqualTo(ActionNotification.MailStatus.MOCK_SENT);
            assertThat(item.mailSentAt()).isEqualTo(item.createdAt());
        });
        assertThat(notifications.inbox(p + "-na", false, 0, 50).items()).hasSize(1).allSatisfy(item -> {
            assertThat(item.kind()).isEqualTo(ActionNotification.Kind.ASSIGNED);
            assertThat(item.mailStatus()).isEqualTo(ActionNotification.MailStatus.MOCK_SENT);
            assertThat(item.mailSentAt()).isEqualTo(WHEN.plusSeconds(1));
        });
    }

    @Test
    void 끄면_앞과_같다_보내지_않았고_보낸_때가_없으며_모의_발송함에_없다() {
        String p = "mm-off";
        List<Action> made = make(plain, p, 2, p + "-ga");
        // 설정을 적지 않은 것과 끈 것은 같다.
        new ActionDecisions(RulesTestDatabase.dataSource(), MailDelivery.NONE).confirm(made.get(0).id(), p + "-boss", null, WHEN);
        new ActionDecisions(RulesTestDatabase.dataSource()).hold(made.get(1).id(), p + "-boss", "미룬다", WHEN.plusSeconds(1));

        assertThat(notifications.inbox(p + "-ga", false, 0, 50).items()).hasSize(4).allSatisfy(item -> {
            assertThat(item.mailStatus()).isEqualTo(ActionNotification.MailStatus.NOT_SENT);
            assertThat(item.mailSentAt()).isNull();
        });
        assertThat(everyMockMail()).noneMatch(item -> item.recipient().startsWith(p));
    }

    @Test
    void 모의_발송함은_모든_사람의_모의_발송을_최근_것부터_주고_나눠_받은_것을_이으면_한_번에_받은_것과_같다() {
        String p = "mm-box";
        make(mocking, p + "-1", 3, p + "-ga");
        make(mocking, p + "-2", 2, p + "-na");
        make(plain, p + "-3", 2, p + "-da");

        List<ActionNotification> all = everyMockMail();
        List<ActionNotification> mine = all.stream().filter(item -> item.recipient().startsWith(p)).toList();
        // 받는 사람을 가리지 않는다. 보내지 않은 것은 없다.
        assertThat(mine).hasSize(5);
        assertThat(mine).extracting(ActionNotification::recipient).containsOnly(p + "-ga", p + "-na");
        assertThat(all).allSatisfy(item -> assertThat(item.mailStatus()).isEqualTo(ActionNotification.MailStatus.MOCK_SENT));
        // 차례: 보낸 때의 내림차순, 같으면 번호의 내림차순.
        assertThat(all).isSortedAccordingTo((left, right) -> {
            int byTime = right.mailSentAt().compareTo(left.mailSentAt());
            return byTime != 0 ? byTime : Long.compare(right.id(), left.id());
        });
        assertThat(all).extracting(ActionNotification::id).doesNotHaveDuplicates();

        // 둘씩 나눠 받아 이으면 같다. 전체 수는 쪽마다 같다.
        List<ActionNotification> joined = new ArrayList<>();
        for (int offset = 0; offset < all.size(); offset += 2) {
            MockMailPage page = notifications.mockMails(offset, 2);
            assertThat(page.total()).isEqualTo(all.size());
            joined.addAll(page.items());
        }
        assertThat(joined).isEqualTo(all);
        assertThat(notifications.mockMails(all.size(), 2).items()).isEmpty();
        // 두 번 읽은 것이 같다.
        assertThat(everyMockMail()).isEqualTo(all);
        // 틀린 값.
        assertThatThrownBy(() -> notifications.mockMails(-1, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> notifications.mockMails(0, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 저장소는_보낸_때_없는_모의_발송과_보낸_때가_있는_보내지_않음과_모르는_상태를_받지_않는다() {
        String p = "mm-store";
        List<Action> made = make(plain, p, 1, p + "-ga");
        JdbcTemplate jdbc = new JdbcTemplate(RulesTestDatabase.dataSource());
        String insert = """
                insert into action_notification (recipient, kind, action_id_hash, actor, created_at, title, body, mail_status,
                                                 mail_sent_at)
                values (?, 'ASSIGNED', ?, null, ?, '제목', '본문', ?, ?)
                """;
        String hash = RulesHash.sha256Hex(made.get(0).id());
        OffsetDateTime when = OffsetDateTime.ofInstant(WHEN, ZoneOffset.UTC);

        assertThatThrownBy(() -> jdbc.update(insert, p + "-x", hash, when, "MOCK_SENT", null))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, p + "-x", hash, when, "NOT_SENT", when))
            .isInstanceOf(DataIntegrityViolationException.class);
        // 실제로 보냈다는 상태는 없다: 제품은 메일을 보내지 않는다.
        assertThatThrownBy(() -> jdbc.update(insert, p + "-x", hash, when, "SENT", when))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(notifications.inbox(p + "-x", false, 0, 10).total()).isZero();
    }

    @Test
    void 켠_채로_돌려_보면_알림도_모의_발송도_남지_않는다() {
        String p = "mm-sim";
        EntityRef base = seed(p, 2);
        int before = notifications.mockMails(0, 1).total();

        ActionSimulation simulated = mocking.simulate(pack(p, p + "-ga"), change(p, base), EDITION, scope(base), 3, NOW);

        assertThat(simulated.actions()).hasSize(2);
        assertThat(notifications.inbox(p + "-ga", false, 0, 10).total()).isZero();
        assertThat(notifications.mockMails(0, 1).total()).isEqualTo(before);
    }

    @Test
    void 켠_채로_한_번에_바꾸고_변동을_철회하고_되돌려도_알림마다_모의_발송됨이다() {
        String p = "mm-paths";
        String ga = p + "-ga";
        List<Action> made = make(mocking, p, 4, ga);
        ActionDecisions decisions = new ActionDecisions(RulesTestDatabase.dataSource(), MailDelivery.MOCK);

        // 둘을 한 번에 확정한다. 남은 둘 (대기)은 변동의 철회로 거두고, 되돌려 되살린다.
        decisions.transitionAll(List.of(new ActionDecisions.Seen(made.get(0).id(), made.get(0).revision()),
                new ActionDecisions.Seen(made.get(1).id(), made.get(1).revision())), ActionStatus.CONFIRMED, p + "-boss", null, WHEN);
        decisions.withdrawForChange(p + "-ev", p + "-admin", "잘못 올린 판이다", WHEN.plusSeconds(10));
        decisions.restoreForChange(p + "-ev", p + "-admin", "잘못 철회했다", WHEN.plusSeconds(20));

        List<ActionNotification> inbox = notifications.inbox(ga, false, 0, 50).items();
        // 배정 넷, 확정 둘, 철회 둘, 되살아남 둘.
        assertThat(inbox).extracting(ActionNotification::kind)
            .containsExactlyInAnyOrder(ActionNotification.Kind.ASSIGNED, ActionNotification.Kind.ASSIGNED,
                    ActionNotification.Kind.ASSIGNED, ActionNotification.Kind.ASSIGNED, ActionNotification.Kind.CONFIRMED,
                    ActionNotification.Kind.CONFIRMED, ActionNotification.Kind.WITHDRAWN, ActionNotification.Kind.WITHDRAWN,
                    ActionNotification.Kind.RESTORED, ActionNotification.Kind.RESTORED);
        assertThat(inbox).allSatisfy(item -> {
            assertThat(item.mailStatus()).isEqualTo(ActionNotification.MailStatus.MOCK_SENT);
            assertThat(item.mailSentAt()).isEqualTo(item.createdAt());
        });
    }

    @Test
    void 껐다가_켜면_꺼져_있던_동안의_알림은_보내지_않음으로_남고_수신함에_둘이_함께_보인다() {
        String p = "mm-mixed";
        String ga = p + "-ga";
        // 꺼진 채로 조치를 만들고, 켠 채로 그 조치를 확정한다 (설치 설정을 바꿔 다시 띄운 것과 같다).
        List<Action> made = make(plain, p, 2, ga);
        new ActionDecisions(RulesTestDatabase.dataSource(), MailDelivery.MOCK).confirm(made.get(0).id(), p + "-boss", null, WHEN);

        List<ActionNotification> inbox = notifications.inbox(ga, false, 0, 50).items();
        assertThat(inbox).extracting(ActionNotification::kind, ActionNotification::mailStatus)
            .containsExactly(tuple(ActionNotification.Kind.CONFIRMED, ActionNotification.MailStatus.MOCK_SENT),
                    tuple(ActionNotification.Kind.ASSIGNED, ActionNotification.MailStatus.NOT_SENT),
                    tuple(ActionNotification.Kind.ASSIGNED, ActionNotification.MailStatus.NOT_SENT));
        // 모의 발송함에는 켠 뒤의 것만 있다. 뒤늦게 보내지 않는다.
        assertThat(everyMockMail().stream().filter(item -> item.recipient().equals(ga)).toList())
            .extracting(ActionNotification::kind).containsExactly(ActionNotification.Kind.CONFIRMED);
    }

    @Test
    void 발송의_방식이_없으면_만들_때_거부한다() {
        assertThatThrownBy(() -> new ActionGenerator(RulesTestDatabase.dataSource(), null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ActionDecisions(RulesTestDatabase.dataSource(), null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ActionAssignments(RulesTestDatabase.dataSource(), null)).isInstanceOf(NullPointerException.class);
    }

    private List<ActionNotification> everyMockMail() {
        return notifications.mockMails(0, 100_000).items();
    }

    /** 대상마다 배정되는 조치 하나씩을 만든다 (규칙 하나). */
    private List<Action> make(ActionGenerator generator, String packId, int targets, String assignee) {
        EntityRef base = seed(packId, targets);
        return generator.generate(pack(packId, assignee), change(packId, base), EDITION, scope(base), 3, NOW).actions();
    }

    private EntityRef seed(String packId, int targets) {
        EntityRef base = new EntityRef(packId, "Base", "B-1");
        relations.saveEntity(base, AT);
        for (int i = 1; i <= targets; i++) {
            EntityRef other = new EntityRef(packId, "Other", "O-" + i);
            relations.saveEntity(other, AT);
            relations.saveRelation(new NewRelation(base, other, "links", new ValidityPeriod(START, null), SOURCE), AT);
        }
        return base;
    }

    private static RuleChange change(String packId, EntityRef base) {
        return new RuleChange(packId + "-ev", RuleChangeKind.CHANGED, base.id(), List.of(base.id()), D);
    }

    private ImpactScope scope(EntityRef base) {
        return impact.impactScope(new ImpactRequest(List.of(base.id()), List.of(D.minusDays(1), D),
                Map.of("links", ImpactDirection.SOURCE_TO_TARGET), 3));
    }

    private static PackDefinition pack(String packId, String assignee) {
        return new PackDefinition(packId, "이름표", 3, AT,
                List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null),
                        new EntityTypeDefinition("Other", "다른 것", List.of(), null)),
                List.of(new RelationTypeDefinition("links", "잇는다", "Base", "Other", PackImpactDirection.SOURCE_TO_TARGET)),
                List.of(), List.of(), List.of(),
                List.of(new RuleDefinition("0001", "규칙 0001", 1, ALL, RuleSubject.IMPACT_TARGET, "Other", List.of(), "할 일 0001", 7,
                        List.of(), List.of(), List.of(), null, null, true, "점검", null)),
                "", List.of(new AssignmentDefinition("점검", null, assignee)));
    }
}
