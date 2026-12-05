package com.altumlab.tabnit.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.altumlab.tabnit.core.AttributeValueStore;
import com.altumlab.tabnit.core.EntityRef;
import com.altumlab.tabnit.core.ImpactDirection;
import com.altumlab.tabnit.core.ImpactQuery;
import com.altumlab.tabnit.core.ImpactRequest;
import com.altumlab.tabnit.core.ImpactScope;
import com.altumlab.tabnit.core.NewAttributeValue;
import com.altumlab.tabnit.core.NewRelation;
import com.altumlab.tabnit.core.Provenance;
import com.altumlab.tabnit.core.RelationStore;
import com.altumlab.tabnit.core.ValidityPeriod;
import com.altumlab.tabnit.pack.AssignmentDefinition;
import com.altumlab.tabnit.pack.AttributeDefinition;
import com.altumlab.tabnit.pack.EntityTypeDefinition;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackImpactDirection;
import com.altumlab.tabnit.pack.RelationTypeDefinition;
import com.altumlab.tabnit.pack.RuleChangeKind;
import com.altumlab.tabnit.pack.RuleDefinition;
import com.altumlab.tabnit.pack.RuleSubject;
import com.altumlab.tabnit.pack.ValueFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * B-28 수용 기준: 조치의 배정, 확정, 완료 때 (그리고 담당자가 바뀔 때와 보류·반려·철회 때) 받는 사람의 수신함에 알림이
 * 생긴다. 메일은 보내지 않고 보낼 내용만 남긴다 (D8 5절, D2 AD-455).
 *
 * <p>어느 Pack 과도 무관한 일반 시험이다. 유형, 속성, 역할, 아이디는 모두 지어낸 것이다. 받는 사람의 아이디는 시험마다
 * 다르게 쓴다: 수신함은 Pack 과 무관하게 사람마다 하나다.
 */
class ActionNotificationsTest {

    private static final Instant AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final Instant NOW = Instant.parse("2026-06-02T03:04:05.123456Z");

    private static final Instant WHEN = Instant.parse("2026-06-03T09:10:11.123456Z");

    private static final LocalDate START = LocalDate.parse("2026-01-01");

    private static final LocalDate D = LocalDate.parse("2026-06-01");

    private static final Provenance SOURCE = new Provenance("src", 1);

    private static final BasisEdition EDITION = new BasisEdition("src", 2);

    private static final List<RuleChangeKind> ALL = List.of(RuleChangeKind.values());

    private final RelationStore relations = new RelationStore(RulesTestDatabase.dataSource());

    private final AttributeValueStore values = new AttributeValueStore(RulesTestDatabase.dataSource());

    private final ImpactQuery impact = new ImpactQuery(RulesTestDatabase.dataSource());

    private final ActionGenerator generator = new ActionGenerator(RulesTestDatabase.dataSource());

    private final ActionDecisions decisions = new ActionDecisions(RulesTestDatabase.dataSource());

    private final ActionAssignments assignments = new ActionAssignments(RulesTestDatabase.dataSource());

    private final ActionNotifications notifications = new ActionNotifications(RulesTestDatabase.dataSource());

    // ── 수용 기준 ────────────────────────────────────────────────

    @Test
    void 조치가_배정되어_만들어지면_담당자마다_조치마다_알림이_하나씩_생기고_미배정인_조치에는_없다() {
        String p = "nt-made";
        List<Action> made = make(p, 3, p + "-ga", true);

        // 배정된 조치 셋에 알림 셋, 미배정인 조치 셋에는 없다 (받을 사람이 없다).
        assertThat(made).hasSize(6);
        NotificationPage inbox = notifications.inbox(p + "-ga", false, 0, 50);
        assertThat(inbox.total()).isEqualTo(3);
        assertThat(inbox.unread()).isEqualTo(3);
        assertThat(inbox.items()).allSatisfy(item -> {
            assertThat(item.kind()).isEqualTo(ActionNotification.Kind.ASSIGNED);
            assertThat(item.recipient()).isEqualTo(p + "-ga");
            // 조치를 찾아갈 수 있게 Pack 과 변동 이벤트가 함께 온다.
            assertThat(item.packId()).isEqualTo(p);
            assertThat(item.changeEventId()).isEqualTo(p + "-ev");
            // 표가 정한 것이라 누가는 없다. 언제는 조치를 만든 때다.
            assertThat(item.actor()).isNull();
            assertThat(item.createdAt()).isEqualTo(NOW.truncatedTo(ChronoUnit.MICROS));
            assertThat(item.readAt()).isNull();
            // 메일은 보내지 않았다. 보낼 내용(제목과 본문)은 남아 있다: 무엇을 언제까지 해야 하는지가 들어 있다.
            assertThat(item.mailStatus()).isEqualTo(ActionNotification.MailStatus.NOT_SENT);
            assertThat(item.title()).contains("배정").contains("할 일 0001");
            assertThat(item.body()).contains("할 일 0001").contains("규칙 0001").contains("2026-06-08");
        });
        // 조치마다 하나다.
        assertThat(inbox.items()).extracting(ActionNotification::actionId).doesNotHaveDuplicates()
            .containsExactlyInAnyOrderElementsOf(made.stream().filter(a -> a.assignee() != null).map(Action::id).toList());
        // 같은 변동을 다시 돌려도 알림이 다시 생기지 않는다.
        make(p, 3, p + "-ga", false);
        assertThat(notifications.inbox(p + "-ga", false, 0, 50).total()).isEqualTo(3);
        // 다른 사람의 수신함은 비어 있다.
        assertThat(notifications.inbox(p + "-nobody", false, 0, 50).total()).isZero();
    }

    // ── E-35: 변동이 감지된 판의 알림, 완료를 지켜보는 사람 (D2 AD-560) ─────────────

    @Test
    void 변동이_감지된_판의_알림은_받는_사람마다_하나이고_조치가_아니라_판을_가리킨다() {
        String p = "nt-change";
        ChangeNotice notice = new ChangeNotice(p, p + "-src", p + "-ed-2", 2, D, 3, 2, 1, p + "-uploader");

        // 받는 사람은 준 차례와 무관하고 겹친 것은 한 번이다. 올린 사람 자신에게는 알리지 않는다.
        int made = notifications.changeDetected(notice, List.of(p + "-b", p + "-a", p + "-b", p + "-uploader"), WHEN);

        assertThat(made).isEqualTo(2);
        assertThat(notifications.inbox(p + "-uploader", false, 0, 50).total()).isZero();
        for (String recipient : List.of(p + "-a", p + "-b")) {
            NotificationPage inbox = notifications.inbox(recipient, false, 0, 50);
            assertThat(inbox.total()).isEqualTo(1);
            assertThat(inbox.unread()).isEqualTo(1);
            ActionNotification item = inbox.items().get(0);
            assertThat(item.kind()).isEqualTo(ActionNotification.Kind.CHANGE_DETECTED);
            // 조치와 변동 이벤트는 없고 판이 있다.
            assertThat(item.actionId()).isNull();
            assertThat(item.changeEventId()).isNull();
            assertThat(item.packId()).isEqualTo(p);
            assertThat(item.inputSourceId()).isEqualTo(p + "-src");
            assertThat(item.editionId()).isEqualTo(p + "-ed-2");
            assertThat(item.actor()).isEqualTo(p + "-uploader");
            assertThat(item.createdAt()).isEqualTo(WHEN.truncatedTo(ChronoUnit.MICROS));
            assertThat(item.mailStatus()).isEqualTo(ActionNotification.MailStatus.NOT_SENT);
            // 제목과 본문에 어느 입력 자료의 몇 번째 판인지와 변동의 수가 있다.
            assertThat(item.title()).contains(p + "-src").contains("2판").contains("6건");
            assertThat(item.body()).contains("추가 3건").contains("변경 2건").contains("삭제 1건").contains("2026-06-01");
        }
        // 읽음으로 표시하는 것은 다른 알림과 같다.
        long id = notifications.inbox(p + "-a", false, 0, 50).items().get(0).id();
        assertThat(notifications.markRead(p + "-a", List.of(id), WHEN)).isEqualTo(1);
        assertThat(notifications.unreadCount(p + "-a")).isZero();
    }

    @Test
    void 변동이_감지된_판의_알림은_사람이_올린_것이_아니면_누가가_없고_변동이_없거나_받는_사람이_없으면_만들지_않는다() {
        String p = "nt-change-none";
        // 예약 수집처럼 사람이 없이 들어온 판.
        assertThat(notifications.changeDetected(new ChangeNotice(p, p + "-src", p + "-ed-1", 1, D, 1, 0, 0, null),
                List.of(p + "-a"), WHEN)).isEqualTo(1);
        ActionNotification item = notifications.inbox(p + "-a", false, 0, 50).items().get(0);
        assertThat(item.actor()).isNull();
        assertThat(item.body()).contains("예약 수집");
        // 받는 사람이 없다.
        assertThat(notifications.changeDetected(new ChangeNotice(p, p + "-src", p + "-ed-2", 2, D, 1, 0, 0, null), List.of(), WHEN))
            .isZero();
        // 변동이 없는 판은 알릴 것이 없다: 부르는 쪽의 잘못이다.
        assertThatThrownBy(() -> notifications.changeDetected(new ChangeNotice(p, p + "-src", p + "-ed-3", 3, D, 0, 0, 0, null),
                List.of(p + "-a"), WHEN))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(notifications.inbox(p + "-a", false, 0, 50).total()).isEqualTo(1);
    }

    @Test
    void 모의_발송을_켜면_변동이_감지된_판의_알림도_모의_발송함에_있다() {
        String p = "nt-change-mock";
        ActionNotifications mock = new ActionNotifications(RulesTestDatabase.dataSource(), MailDelivery.MOCK);
        mock.changeDetected(new ChangeNotice(p, p + "-src", p + "-ed-1", 1, D, 2, 0, 0, null), List.of(p + "-a"), WHEN);

        ActionNotification item = notifications.inbox(p + "-a", false, 0, 50).items().get(0);
        assertThat(item.mailStatus()).isEqualTo(ActionNotification.MailStatus.MOCK_SENT);
        assertThat(item.mailSentAt()).isEqualTo(WHEN.truncatedTo(ChronoUnit.MICROS));
        assertThat(notifications.mockMails(0, 500).items()).extracting(ActionNotification::id).contains(item.id());
    }

    @Test
    void 완료는_지켜보는_사람들에게도_알리고_완료한_사람_자신에게는_알리지_않으며_다른_상태는_알리지_않는다() {
        String p = "nt-watch";
        String ga = p + "-ga";
        List<Action> made = make(p, 2, ga, true).stream().filter(a -> a.assignee() != null).toList();
        // 지켜보는 사람: 담당자와 겹치는 사람, 완료한 사람이 섞여 있다.
        ActionDecisions watched = new ActionDecisions(RulesTestDatabase.dataSource(), MailDelivery.NONE,
                () -> List.of(p + "-w2", p + "-w1", ga, p + "-doer"));

        watched.confirm(made.get(0).id(), p + "-boss", null, WHEN);
        // 확정은 지켜보는 사람에게 알리지 않는다.
        assertThat(notifications.inbox(p + "-w1", false, 0, 50).total()).isZero();

        watched.complete(made.get(0).id(), p + "-doer", null, WHEN.plusSeconds(1));

        for (String watcher : List.of(p + "-w1", p + "-w2")) {
            NotificationPage inbox = notifications.inbox(watcher, false, 0, 50);
            assertThat(inbox.items()).extracting(ActionNotification::kind, ActionNotification::actionId, ActionNotification::actor)
                .containsExactly(tuple(ActionNotification.Kind.DONE, made.get(0).id(), p + "-doer"));
        }
        // 담당자는 지켜보는 사람이기도 하지만 완료의 알림은 하나다.
        assertThat(notifications.inbox(ga, false, 0, 50).items()).filteredOn(item -> item.kind() == ActionNotification.Kind.DONE)
            .hasSize(1);
        // 완료한 사람 자신에게는 알리지 않는다.
        assertThat(notifications.inbox(p + "-doer", false, 0, 50).total()).isZero();
    }

    @Test
    void 여러_조치를_한_번에_완료하면_지켜보는_사람은_한_번만_묻고_조치마다_하나씩_알린다() {
        String p = "nt-watch-bulk";
        List<Action> made = make(p, 3, p + "-ga", true).stream().filter(a -> a.assignee() != null).toList();
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        ActionDecisions watched = new ActionDecisions(RulesTestDatabase.dataSource(), MailDelivery.NONE, () -> {
            asked.incrementAndGet();
            return List.of(p + "-w");
        });
        List<ActionDecisions.Seen> confirmed = watched
            .transitionAll(made.stream().map(a -> new ActionDecisions.Seen(a.id(), a.revision())).toList(), ActionStatus.CONFIRMED,
                    p + "-boss", null, WHEN)
            .stream().map(done -> new ActionDecisions.Seen(done.action().id(), done.action().revision())).toList();
        // 확정은 묻지 않는다.
        assertThat(asked).hasValue(0);

        watched.transitionAll(confirmed, ActionStatus.DONE, p + "-doer", null, WHEN.plusSeconds(1));

        assertThat(asked).hasValue(1);
        assertThat(notifications.inbox(p + "-w", false, 0, 50).items()).extracting(ActionNotification::kind)
            .containsOnly(ActionNotification.Kind.DONE).hasSize(3);

        // 같은 사람이 같은 묶음을 다시 보내면 바꿀 것이 없다: 묻지 않고 알림도 늘지 않는다.
        watched.transitionAll(confirmed, ActionStatus.DONE, p + "-doer", null, WHEN.plusSeconds(2));
        assertThat(asked).hasValue(1);
        assertThat(notifications.inbox(p + "-w", false, 0, 50).total()).isEqualTo(3);
    }

    @Test
    void 지켜보는_사람을_읽지_못하거나_쓸_수_없는_아이디를_받으면_완료하지_않는다() {
        String p = "nt-watch-fail";
        Action action = make(p, 1, p + "-ga", true).stream().filter(a -> a.assignee() != null).findFirst().orElseThrow();
        Action confirmed = decisions.confirm(action.id(), p + "-boss", null, WHEN).action();
        ActionDecisions broken = new ActionDecisions(RulesTestDatabase.dataSource(), MailDelivery.NONE, () -> {
            throw new IllegalStateException("지어낸 실패");
        });
        ActionDecisions blank = new ActionDecisions(RulesTestDatabase.dataSource(), MailDelivery.NONE, () -> List.of(" "));

        assertThatThrownBy(() -> broken.complete(action.id(), p + "-doer", null, WHEN.plusSeconds(1)))
            .isInstanceOf(ActionStorageException.class).hasMessageContaining("완료하지 않았습니다");
        assertThatThrownBy(() -> blank.complete(action.id(), p + "-doer", null, WHEN.plusSeconds(1)))
            .isInstanceOf(ActionStorageException.class).hasMessageContaining("완료하지 않았습니다");

        // 조치는 확정인 채다. 완료의 알림도 없다.
        assertThat(new ActionRecords(RulesTestDatabase.dataSource()).detail(action.id()).orElseThrow().action().status())
            .isEqualTo(confirmed.status());
        assertThat(notifications.inbox(p + "-ga", false, 0, 50).items()).extracting(ActionNotification::kind)
            .doesNotContain(ActionNotification.Kind.DONE);
    }

    @Test
    void 변동의_철회로_거두고_되살릴_때는_지켜보는_사람에게_알리지_않는다() {
        String p = "nt-watch-withdraw";
        make(p, 2, p + "-ga", true);
        ActionDecisions watched = new ActionDecisions(RulesTestDatabase.dataSource(), MailDelivery.NONE, () -> List.of(p + "-w"));

        watched.withdrawForChange(p + "-ev", p + "-op", "지어낸 사유", WHEN);
        watched.restoreForChange(p + "-ev", p + "-op", "지어낸 사유", WHEN.plusSeconds(1));

        assertThat(notifications.inbox(p + "-w", false, 0, 50).total()).isZero();
    }

    @Test
    void 상태가_바뀔_때마다_담당자에게_알리고_완료는_확정한_사람에게도_알리며_자기가_한_일은_자기에게_알리지_않는다() {
        String p = "nt-status";
        String ga = p + "-ga";
        List<Action> made = make(p, 5, ga, true).stream().filter(a -> a.assignee() != null).toList();
        long base = notifications.inbox(ga, false, 0, 50).total();
        assertThat(base).isEqualTo(5);

        // 다른 사람이 확정, 보류, 반려, 철회한다: 담당자에게 알린다.
        decisions.confirm(made.get(0).id(), p + "-boss", null, WHEN);
        decisions.hold(made.get(1).id(), p + "-boss", "미룬다", WHEN.plusSeconds(1));
        decisions.reject(made.get(2).id(), p + "-boss", "할 필요가 없다", WHEN.plusSeconds(2));
        decisions.withdraw(made.get(3).id(), p + "-boss", "잘못 들어왔다", WHEN.plusSeconds(3));
        // 담당자가 스스로 확정한다: 자기에게 알리지 않는다.
        decisions.confirm(made.get(4).id(), ga, null, WHEN.plusSeconds(4));

        List<ActionNotification> mine = notifications.inbox(ga, false, 0, 50).items();
        // 가장 최근 것부터다.
        assertThat(mine.subList(0, 4)).extracting(ActionNotification::kind, ActionNotification::actionId, ActionNotification::actor)
            .containsExactly(tuple(ActionNotification.Kind.WITHDRAWN, made.get(3).id(), p + "-boss"),
                    tuple(ActionNotification.Kind.REJECTED, made.get(2).id(), p + "-boss"),
                    tuple(ActionNotification.Kind.ON_HOLD, made.get(1).id(), p + "-boss"),
                    tuple(ActionNotification.Kind.CONFIRMED, made.get(0).id(), p + "-boss"));
        assertThat(mine).hasSize(9);
        assertThat(mine.get(3).createdAt()).isEqualTo(WHEN);
        assertThat(mine.get(3).title()).contains("확정");
        // 사유는 알림에 옮기지 않는다 (사람의 이름 같은 것이 들 수 있다).
        assertThat(mine).noneSatisfy(item -> assertThat(item.title() + item.body()).contains("미룬다"));

        // 완료: 담당자와, 그 조치를 확정한 사람에게 알린다. 완료한 사람 자신에게는 알리지 않는다.
        decisions.complete(made.get(0).id(), p + "-worker", null, WHEN.plusSeconds(10));
        assertThat(notifications.inbox(ga, false, 0, 1).items()).extracting(ActionNotification::kind, ActionNotification::actionId)
            .containsExactly(tuple(ActionNotification.Kind.DONE, made.get(0).id()));
        assertThat(notifications.inbox(p + "-boss", false, 0, 50).items()).extracting(ActionNotification::kind,
                ActionNotification::actionId, ActionNotification::actor)
            .containsExactly(tuple(ActionNotification.Kind.DONE, made.get(0).id(), p + "-worker"));
        assertThat(notifications.inbox(p + "-worker", false, 0, 50).total()).isZero();
        // 담당자가 스스로 완료하면 확정한 사람(자기 자신)에게도 담당자에게도 알림이 없다.
        decisions.complete(made.get(4).id(), ga, null, WHEN.plusSeconds(11));
        assertThat(notifications.inbox(ga, false, 0, 50).total()).isEqualTo(10);
        // 거부된 바뀜과 다시 보낸 것은 알림을 만들지 않는다.
        assertThatThrownBy(() -> decisions.confirm(made.get(2).id(), p + "-boss", null, WHEN.plusSeconds(12)))
            .isInstanceOf(ActionDecisionRejectedException.class);
        decisions.complete(made.get(0).id(), p + "-worker", null, WHEN.plusSeconds(13));
        assertThat(notifications.inbox(ga, false, 0, 50).total()).isEqualTo(10);
    }

    @Test
    void 담당자가_바뀌면_새_담당자와_옛_담당자에게_알리고_바꾼_사람_자신에게는_알리지_않는다() {
        String p = "nt-reassign";
        String ga = p + "-ga";
        List<Action> made = make(p, 2, ga, true);
        Action assigned = made.stream().filter(a -> a.assignee() != null).findFirst().orElseThrow();
        Action unassigned = made.stream().filter(a -> a.assignee() == null).findFirst().orElseThrow();

        assignments.reassign(assigned.id(), 1, p + "-na", p + "-boss", "넘긴다", WHEN);

        assertThat(notifications.inbox(p + "-na", false, 0, 50).items()).extracting(ActionNotification::kind,
                ActionNotification::actionId, ActionNotification::actor)
            .containsExactly(tuple(ActionNotification.Kind.ASSIGNED, assigned.id(), p + "-boss"));
        assertThat(notifications.inbox(ga, false, 0, 1).items()).extracting(ActionNotification::kind, ActionNotification::actionId)
            .containsExactly(tuple(ActionNotification.Kind.UNASSIGNED, assigned.id()));
        // 미배정인 조치를 스스로 맡는다: 옛 담당자가 없고 자기에게는 알리지 않는다.
        assignments.reassign(unassigned.id(), 0, p + "-self", p + "-self", "내가 맡는다", WHEN.plusSeconds(1));
        assertThat(notifications.inbox(p + "-self", false, 0, 50).total()).isZero();
        // 담당자가 자기 조치를 남에게 넘긴다: 새 담당자에게만 알린다.
        assignments.reassign(assigned.id(), 2, p + "-da", p + "-na", "넘긴다", WHEN.plusSeconds(2));
        assertThat(notifications.inbox(p + "-da", false, 0, 50).total()).isEqualTo(1);
        assertThat(notifications.inbox(p + "-na", false, 0, 50).total()).isEqualTo(1);
        // 그 뒤의 상태 변화는 새 담당자에게 간다.
        decisions.confirm(assigned.id(), p + "-boss", null, WHEN.plusSeconds(3));
        assertThat(notifications.inbox(p + "-da", false, 0, 1).items()).extracting(ActionNotification::kind)
            .containsExactly(ActionNotification.Kind.CONFIRMED);
        // 거부된 바꿈은 알림을 만들지 않는다.
        assertThatThrownBy(() -> assignments.reassign(assigned.id(), 0, p + "-na", p + "-boss", "x", WHEN.plusSeconds(4)))
            .isInstanceOf(ActionAssignmentRejectedException.class);
        assertThat(notifications.inbox(p + "-na", false, 0, 50).total()).isEqualTo(1);
    }

    @Test
    void 조치_여섯이_모두_배정되어_만들어지면_알림이_여섯이고_조치의_차례의_거꾸로_온다() {
        String p = "nt-six";
        List<Action> made = makeWith(p, 6, "할 일", p + "-ga", true);

        // (E02) 조치 여섯이면 기록이 여섯 이상이다.
        assertThat(made).hasSize(6).allSatisfy(action -> assertThat(action.assignee()).isEqualTo(p + "-ga"));
        List<ActionNotification> inbox = notifications.inbox(p + "-ga", false, 0, 50).items();
        assertThat(inbox).hasSize(6);
        // 일어난 때가 모두 같다. 넣은 차례(조치의 차례)의 거꾸로 온다: 실행마다 같다.
        List<String> reversed = new java.util.ArrayList<>(made.stream().map(Action::id).toList());
        java.util.Collections.reverse(reversed);
        assertThat(inbox).extracting(ActionNotification::actionId).containsExactlyElementsOf(reversed);
        // 저장하지 않고 돌려 본 것은 알림을 만들지 않는다.
        String q = "nt-sim";
        EntityRef base = new EntityRef(q, "Base", "B-1");
        relations.saveEntity(base, AT);
        EntityRef other = new EntityRef(q, "Other", "O-1");
        relations.saveEntity(other, AT);
        relations.saveRelation(new NewRelation(base, other, "links", new ValidityPeriod(START, null), SOURCE), AT);
        generator.simulate(pack(q, "할 일", q + "-ga", true), new RuleChange(q + "-ev", RuleChangeKind.CHANGED, base.id(),
                List.of(base.id()), D), EDITION, scope(base), 3, NOW, false);
        assertThat(notifications.inbox(q + "-ga", false, 0, 50).total()).isZero();
    }

    @Test
    void 완료의_알림은_마지막으로_확정한_사람과_담당자에게_한_번씩만_간다() {
        String p = "nt-done";
        String ga = p + "-ga";
        List<Action> made = makeWith(p, 4, "할 일", ga, true);

        // 확정(갑) → 보류 → 확정(을) → 완료(병): 마지막으로 확정한 을과 담당자가 받는다. 갑은 받지 않는다.
        decisions.confirm(made.get(0).id(), p + "-a", null, WHEN);
        decisions.hold(made.get(0).id(), p + "-x", "미룬다", WHEN.plusSeconds(1));
        decisions.confirm(made.get(0).id(), p + "-b", null, WHEN.plusSeconds(2));
        decisions.complete(made.get(0).id(), p + "-c", null, WHEN.plusSeconds(3));
        assertThat(kinds(p + "-b")).containsExactly(ActionNotification.Kind.DONE);
        assertThat(kinds(p + "-a")).isEmpty();
        assertThat(notifications.inbox(ga, false, 0, 1).items()).extracting(ActionNotification::kind)
            .containsExactly(ActionNotification.Kind.DONE);

        // 확정한 사람이 담당자다. 다른 사람이 완료하면 담당자에게 하나만 간다.
        long before = notifications.inbox(ga, false, 0, 50).total();
        decisions.confirm(made.get(1).id(), ga, null, WHEN.plusSeconds(10));
        decisions.complete(made.get(1).id(), p + "-c", null, WHEN.plusSeconds(11));
        assertThat(notifications.inbox(ga, false, 0, 50).total()).isEqualTo(before + 1);

        // 완료한 사람이 확정한 사람이다: 담당자만 받는다.
        decisions.confirm(made.get(2).id(), p + "-d", null, WHEN.plusSeconds(20));
        decisions.complete(made.get(2).id(), p + "-d", null, WHEN.plusSeconds(21));
        assertThat(kinds(p + "-d")).isEmpty();
        assertThat(notifications.inbox(ga, false, 0, 1).items()).extracting(ActionNotification::kind, ActionNotification::actionId)
            .containsExactly(tuple(ActionNotification.Kind.DONE, made.get(2).id()));

        // 미배정인 조치의 완료: 확정한 사람만 받는다.
        Action unassigned = make(p + "-u", 1, p + "-nobody", true).stream().filter(a -> a.assignee() == null).findFirst().orElseThrow();
        decisions.confirm(unassigned.id(), p + "-e", null, WHEN.plusSeconds(30));
        decisions.complete(unassigned.id(), p + "-f", null, WHEN.plusSeconds(31));
        assertThat(kinds(p + "-e")).containsExactly(ActionNotification.Kind.DONE);

        // 담당자가 있는 조치를 다른 사람이 스스로 가져간다: 옛 담당자에게만 알리고, 본문에 새 담당자가 적힌다.
        assignments.reassign(made.get(3).id(), 1, p + "-taker", p + "-taker", "내가 맡는다", WHEN.plusSeconds(40));
        assertThat(kinds(p + "-taker")).isEmpty();
        ActionNotification moved = notifications.inbox(ga, false, 0, 1).items().get(0);
        assertThat(moved.kind()).isEqualTo(ActionNotification.Kind.UNASSIGNED);
        assertThat(moved.body()).contains("새 담당자: " + p + "-taker");
    }

    @Test
    void 조치의_문구가_길거나_줄바꿈과_보충_문자가_있어도_제목은_한_줄로_300자_안에_들어가고_저장된다() {
        String wide = "\uD83D\uDE00";
        String[] texts = { "가".repeat(280), "나".repeat(300), "다".repeat(301), wide.repeat(400), "첫 줄\n둘째 줄\t끝", "a" };
        for (int i = 0; i < texts.length; i++) {
            String p = "nt-title-" + i;
            List<Action> made = makeWith(p, 1, texts[i], p + "-ga", true);
            assertThat(made).as(texts[i].substring(0, Math.min(10, texts[i].length()))).hasSize(1);

            ActionNotification item = notifications.inbox(p + "-ga", false, 0, 1).items().get(0);

            assertThat(item.title().codePointCount(0, item.title().length())).as("제목의 길이 " + i).isLessThanOrEqualTo(300);
            assertThat(item.title()).as("제목은 한 줄이다 " + i).doesNotContain("\n").doesNotContain("\t");
            assertThat(item.title()).startsWith("조치가 배정되었습니다: ");
            // 본문에는 문구가 그대로 있다.
            assertThat(item.body()).contains(texts[i]);
        }
        // 길어서 자른 제목은 끝에 표시가 있다. 짧은 것은 그대로다.
        assertThat(notifications.inbox("nt-title-2-ga", false, 0, 1).items().get(0).title()).endsWith("…");
        assertThat(notifications.inbox("nt-title-5-ga", false, 0, 1).items().get(0).title()).isEqualTo("조치가 배정되었습니다: a");
    }

    @Test
    void 알림을_남기지_못하면_조치도_상태도_담당자도_바뀌지_않는다() {
        String p = "nt-tx";
        org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(RulesTestDatabase.dataSource());
        ActionRecords records = new ActionRecords(RulesTestDatabase.dataSource());
        // 이 시험의 받는 사람에게 가는 알림만 저장소가 거부하게 한다. 끝나면 되돌린다.
        jdbc.execute("alter table action_notification add constraint nt_tx_block check (recipient not like 'nt-tx-block%')");
        try {
            // 조치를 만들 때: 조치와 영향 범위도 남지 않는다.
            assertThatThrownBy(() -> makeWith(p, 2, "할 일", "nt-tx-block-ga", true)).isInstanceOf(ActionStorageException.class);
            assertThat(records.actions(p + "-ev")).isEmpty();
            assertThat(records.impactScope(p + "-ev")).isEmpty();

            // 상태를 바꿀 때와 담당자를 바꿀 때: 받는 사람이 막힌 사람이면 아무것도 바뀌지 않는다.
            List<Action> made = makeWith(p + "-ok", 1, "할 일", p + "-ga", true);
            String id = made.get(0).id();
            assertThatThrownBy(() -> assignments.reassign(id, 1, "nt-tx-block-na", p + "-boss", "넘긴다", WHEN))
                .isInstanceOf(ActionStorageException.class);
            assertThat(records.find(id).orElseThrow().assignee()).isEqualTo(p + "-ga");
            assertThat(records.assignments(id)).hasSize(1);
            // 확정한 사람이 막힌 사람이면 완료가 되지 않는다 (완료의 알림이 그 사람에게 간다).
            decisions.confirm(id, "nt-tx-block-boss", null, WHEN.plusSeconds(1));
            assertThatThrownBy(() -> decisions.complete(id, p + "-worker", null, WHEN.plusSeconds(2)))
                .isInstanceOf(ActionStorageException.class);
            assertThat(records.find(id).orElseThrow().status()).isEqualTo(ActionStatus.CONFIRMED);
            assertThat(records.history(id)).hasSize(1);
            assertThat(notifications.inbox(p + "-ga", false, 0, 50).items()).extracting(ActionNotification::kind)
                .containsExactly(ActionNotification.Kind.CONFIRMED, ActionNotification.Kind.ASSIGNED);
        }
        finally {
            jdbc.execute("alter table action_notification drop constraint nt_tx_block");
        }
        // 막힌 것이 풀린 뒤에 다시 돌리면 조치와 알림이 한 번씩 생긴다.
        assertThat(makeWith(p, 2, "할 일", "nt-tx-block-ga", false)).hasSize(2);
        assertThat(notifications.inbox("nt-tx-block-ga", false, 0, 50).total()).isEqualTo(2);
    }

    // ── B-29: 여러 조치를 한 번에 바꿀 때 (D2 AD-457) ─────────────────────────────

    private static List<ActionDecisions.Seen> seen(ActionRecords records, List<Action> actions) {
        return actions.stream().map(action -> records.find(action.id()).orElseThrow())
            .map(action -> new ActionDecisions.Seen(action.id(), action.revision())).toList();
    }

    @Test
    void 한_번에_바꾸면_조치마다_알림이_하나씩_가고_다시_보낸_것과_섞인_것은_바꾼_조치에만_간다() {
        String p = "nt-bulk";
        String ga = p + "-ga";
        ActionRecords records = new ActionRecords(RulesTestDatabase.dataSource());
        List<Action> made = makeWith(p, 4, "할 일", ga, true);

        // 묶음의 수: 대기 4.
        assertThat(records.packActionGroups(p, null, null, ActionAssigneeFilter.ANY, 0, 50).groups()).singleElement()
            .satisfies(group -> {
                assertThat(group.total()).isEqualTo(4);
                assertThat(group.countsByStatus()).containsExactly(Map.entry(ActionStatus.PENDING, 4));
            });
        // 하나는 먼저 내가 확정했다. 넷을 한 번에 확정하면 (섞인 요청) 나머지 셋만 바뀌고 셋에만 알림이 간다.
        decisions.confirm(made.get(0).id(), p + "-boss", null, WHEN);
        long before = notifications.inbox(ga, false, 0, 50).total();
        List<ActionDecisions.Seen> stale = made.stream().map(a -> new ActionDecisions.Seen(a.id(), 0)).toList();

        List<ActionWithHistory> confirmed = decisions.transitionAll(stale, ActionStatus.CONFIRMED, p + "-boss", null, WHEN.plusSeconds(1));

        assertThat(confirmed).allSatisfy(result -> assertThat(result.history()).hasSize(1));
        assertThat(confirmed.get(0).history().get(0).decidedAt()).isEqualTo(WHEN);
        List<ActionNotification> sent = notifications.inbox(ga, false, 0, 3).items();
        assertThat(notifications.inbox(ga, false, 0, 50).total()).isEqualTo(before + 3);
        assertThat(sent).extracting(ActionNotification::kind).containsOnly(ActionNotification.Kind.CONFIRMED);
        // 넣은 차례 (준 차례)의 거꾸로 온다.
        assertThat(sent).extracting(ActionNotification::actionId)
            .containsExactly(made.get(3).id(), made.get(2).id(), made.get(1).id());
        // 그대로 다시 보내면 알림이 늘지 않는다.
        decisions.transitionAll(stale, ActionStatus.CONFIRMED, p + "-boss", null, WHEN.plusSeconds(2));
        assertThat(notifications.inbox(ga, false, 0, 50).total()).isEqualTo(before + 3);

        // 상태가 섞인 묶음의 수: 둘을 완료하면 확정 2, 완료 2 다 (상태의 차례대로).
        decisions.transitionAll(seen(records, made.subList(0, 2)), ActionStatus.DONE, p + "-worker", null, WHEN.plusSeconds(3));
        assertThat(records.packActionGroups(p, null, null, ActionAssigneeFilter.ANY, 0, 50).groups()).singleElement()
            .satisfies(group -> assertThat(group.countsByStatus()).containsExactly(Map.entry(ActionStatus.CONFIRMED, 2),
                    Map.entry(ActionStatus.DONE, 2)));
        assertThat(records.packActionGroups(p, ActionStatus.DONE, null, ActionAssigneeFilter.of(ga), 0, 50).groups())
            .singleElement().satisfies(group -> assertThat(group.total()).isEqualTo(2));
        // 완료의 알림은 담당자와, 마지막으로 확정한 사람에게 조치마다 하나씩 간다.
        assertThat(kinds(p + "-boss")).containsExactly(ActionNotification.Kind.DONE, ActionNotification.Kind.DONE);
    }

    @Test
    void 한_번에_바꾸다가_뒤의_조치에서_저장이_실패하면_앞의_조치도_바뀌지_않는다() {
        String p = "nt-bulk-tx";
        org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(RulesTestDatabase.dataSource());
        ActionRecords records = new ActionRecords(RulesTestDatabase.dataSource());
        List<Action> made = makeWith(p, 3, "할 일", p + "-ga", true);
        // 마지막 조치만 담당자를 다른 사람으로 바꾼 뒤, 그 사람에게 가는 알림을 저장소가 거부하게 한다.
        assignments.reassign(made.get(2).id(), 1, "nt-bulk-tx-ok-na", p + "-boss", "넘긴다", WHEN);
        jdbc.execute("alter table action_notification add constraint nt_bulk_tx_block check"
                + " (recipient <> 'nt-bulk-tx-ok-na' or kind <> 'CONFIRMED')");
        try {
            assertThatThrownBy(() -> decisions.transitionAll(seen(records, made), ActionStatus.CONFIRMED, p + "-boss", null,
                    WHEN.plusSeconds(1))).isInstanceOf(ActionStorageException.class);
            // 앞의 둘은 이미 썼다가 되돌려졌다: 상태도 이력도 알림도 없다.
            for (Action action : made) {
                assertThat(records.find(action.id()).orElseThrow().status()).isEqualTo(ActionStatus.PENDING);
                assertThat(records.history(action.id())).isEmpty();
            }
            assertThat(kinds(p + "-ga")).doesNotContain(ActionNotification.Kind.CONFIRMED);
        }
        finally {
            jdbc.execute("alter table action_notification drop constraint nt_bulk_tx_block");
        }
        // 풀린 뒤에 같은 것을 다시 보내면 모두 된다.
        assertThat(decisions.transitionAll(seen(records, made), ActionStatus.CONFIRMED, p + "-boss", null, WHEN.plusSeconds(2)))
            .hasSize(3);
    }

    @Test
    void 겹치는_조치를_서로_다른_차례로_함께_한_번에_바꿔도_멈추지_않고_조치마다_이력이_한_줄이다() throws Exception {
        String p = "nt-bulk-race";
        ActionRecords records = new ActionRecords(RulesTestDatabase.dataSource());
        List<Action> made = makeWith(p, 12, "할 일", p + "-ga", true);
        List<ActionDecisions.Seen> forward = seen(records, made);
        List<ActionDecisions.Seen> backward = new java.util.ArrayList<>(forward);
        java.util.Collections.reverse(backward);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        try {
            List<java.util.concurrent.Future<String>> runs = new java.util.ArrayList<>();
            for (List<ActionDecisions.Seen> order : List.of(forward, backward)) {
                String who = order == forward ? p + "-a" : p + "-b";
                runs.add(pool.submit(() -> {
                    start.await();
                    try {
                        decisions.transitionAll(order, ActionStatus.CONFIRMED, who, null, WHEN);
                        return "done";
                    }
                    catch (ActionBulkRejectedException e) {
                        return "rejected " + e.refusals().size();
                    }
                }));
            }
            start.countDown();
            List<String> outcomes = new java.util.ArrayList<>();
            for (java.util.concurrent.Future<String> run : runs) {
                // 서로를 기다리다 멈추면 여기서 걸린다.
                outcomes.add(run.get(60, java.util.concurrent.TimeUnit.SECONDS));
            }
            // 하나만 된다. 다른 하나는 모든 조치가 본 뒤에 바뀌어 모두 거부된다.
            assertThat(outcomes).containsExactlyInAnyOrder("done", "rejected 12");
        }
        finally {
            pool.shutdownNow();
        }
        for (Action action : made) {
            assertThat(records.history(action.id())).hasSize(1);
        }
    }

    // ── B-31: 변동의 철회로 조치를 거두고, 철회를 되돌려 되살린다 (D8 5절, D2 AD-460) ───────────────

    @Test
    void 변동을_철회하면_대기와_보류인_조치만_철회되고_확정과_끝난_조치는_그대로다() {
        String p = "nt-wd";
        String ga = p + "-ga";
        ActionRecords records = new ActionRecords(RulesTestDatabase.dataSource());
        List<Action> made = makeWith(p, 6, "할 일", ga, true);
        decisions.confirm(made.get(0).id(), p + "-a", null, WHEN);
        decisions.hold(made.get(1).id(), p + "-a", "미룬다", WHEN);
        decisions.reject(made.get(2).id(), p + "-a", "할 필요가 없다", WHEN);
        decisions.withdraw(made.get(3).id(), p + "-a", "이 조치만 잘못됐다", WHEN);
        long before = notifications.inbox(ga, false, 0, 50).total();

        ActionChangeWithdrawal result = decisions.withdrawForChange(p + "-ev", p + "-admin", "잘못 올린 판이다", WHEN.plusSeconds(10));

        // 보류 하나와 대기 둘이 거둬졌다. 확정, 반려, 사람이 철회한 것은 그대로다.
        assertThat(result.changed()).isEqualTo(3);
        assertThat(result.countsByStatus()).containsExactly(Map.entry(ActionStatus.CONFIRMED, 1), Map.entry(ActionStatus.REJECTED, 1),
                Map.entry(ActionStatus.WITHDRAWN, 4));
        assertThat(records.find(made.get(0).id()).orElseThrow().status()).isEqualTo(ActionStatus.CONFIRMED);
        for (int i : new int[] { 1, 4, 5 }) {
            assertThat(records.find(made.get(i).id()).orElseThrow().status()).as("조치 " + i).isEqualTo(ActionStatus.WITHDRAWN);
        }
        // 이력: 무엇에서 철회로 갔는지, 누가, 왜, 그리고 변동의 철회 때문이라는 것.
        List<ActionDecision> held = records.history(made.get(1).id());
        assertThat(held.get(held.size() - 1)).isEqualTo(new ActionDecision(2, ActionStatus.ON_HOLD, ActionStatus.WITHDRAWN,
                p + "-admin", WHEN.plusSeconds(10), "잘못 올린 판이다", ActionDecision.Cause.CHANGE_WITHDRAWN));
        assertThat(records.history(made.get(4).id())).containsExactly(new ActionDecision(1, ActionStatus.PENDING,
                ActionStatus.WITHDRAWN, p + "-admin", WHEN.plusSeconds(10), "잘못 올린 판이다", ActionDecision.Cause.CHANGE_WITHDRAWN));
        // 사람이 철회한 조치의 이력에는 그 표시가 없다.
        assertThat(records.history(made.get(3).id())).extracting(ActionDecision::cause).containsOnlyNulls();
        // 담당자에게 조치마다 알린다.
        assertThat(notifications.inbox(ga, false, 0, 50).total()).isEqualTo(before + 3);
        assertThat(notifications.inbox(ga, false, 0, 3).items()).extracting(ActionNotification::kind)
            .containsOnly(ActionNotification.Kind.WITHDRAWN);
        // 다시 철회해도 더 거둘 것이 없다.
        assertThat(decisions.withdrawForChange(p + "-ev", p + "-admin", "잘못 올린 판이다", WHEN.plusSeconds(11)).changed()).isZero();
        // 사유는 반드시 있어야 한다. 조치가 없는 변동은 거둘 것이 없다.
        assertThatThrownBy(() -> decisions.withdrawForChange(p + "-ev", p + "-admin", " ", WHEN))
            .isInstanceOf(ActionDecisionInputException.class);
        assertThat(decisions.withdrawForChange(p + "-없는 변동", p + "-admin", "없다", WHEN).changed()).isZero();
    }

    @Test
    void 변동의_철회를_되돌리면_그_철회로_거둔_조치만_거두기_전의_상태로_되살아난다() {
        String p = "nt-rs";
        String ga = p + "-ga";
        ActionRecords records = new ActionRecords(RulesTestDatabase.dataSource());
        List<Action> made = makeWith(p, 4, "할 일", ga, true);
        decisions.hold(made.get(0).id(), p + "-a", "미룬다", WHEN);
        decisions.withdraw(made.get(1).id(), p + "-a", "이 조치만 잘못됐다", WHEN);
        decisions.withdrawForChange(p + "-ev", p + "-admin", "잘못 올린 판이다", WHEN.plusSeconds(10));
        long before = notifications.inbox(ga, false, 0, 50).total();

        ActionChangeWithdrawal restored = decisions.restoreForChange(p + "-ev", p + "-admin", "잘못 철회했다", WHEN.plusSeconds(20));

        assertThat(restored.changed()).isEqualTo(3);
        // 보류였던 것은 보류로, 대기였던 것은 대기로 돌아온다. 사람이 철회한 것은 그대로 철회다.
        assertThat(records.find(made.get(0).id()).orElseThrow().status()).isEqualTo(ActionStatus.ON_HOLD);
        assertThat(records.find(made.get(1).id()).orElseThrow().status()).isEqualTo(ActionStatus.WITHDRAWN);
        assertThat(records.find(made.get(2).id()).orElseThrow().status()).isEqualTo(ActionStatus.PENDING);
        assertThat(records.find(made.get(3).id()).orElseThrow().status()).isEqualTo(ActionStatus.PENDING);
        assertThat(records.history(made.get(2).id())).extracting(ActionDecision::fromStatus, ActionDecision::toStatus,
                ActionDecision::cause, ActionDecision::note)
            .containsExactly(
                    tuple(ActionStatus.PENDING, ActionStatus.WITHDRAWN, ActionDecision.Cause.CHANGE_WITHDRAWN, "잘못 올린 판이다"),
                    tuple(ActionStatus.WITHDRAWN, ActionStatus.PENDING, ActionDecision.Cause.CHANGE_RESTORED, "잘못 철회했다"));
        // 바뀐 횟수가 는다: 철회하기 전에 본 조치로 보낸 요청은 늦은 요청이다.
        assertThat(records.find(made.get(2).id()).orElseThrow().revision()).isEqualTo(2);
        // 담당자에게 되살아났다고 알린다.
        assertThat(notifications.inbox(ga, false, 0, 50).total()).isEqualTo(before + 3);
        assertThat(notifications.inbox(ga, false, 0, 3).items()).extracting(ActionNotification::kind)
            .containsOnly(ActionNotification.Kind.RESTORED);
        // 다시 되돌려도 더 되살릴 것이 없다.
        assertThat(decisions.restoreForChange(p + "-ev", p + "-admin", "잘못 철회했다", WHEN.plusSeconds(21)).changed()).isZero();

        // 되살아난 조치는 다시 여느 조치다: 확정하고 완료할 수 있다 (끝나는 줄이 둘이 되어도 된다).
        decisions.transition(made.get(2).id(), 2, ActionStatus.CONFIRMED, p + "-a", null, WHEN.plusSeconds(30));
        decisions.transition(made.get(2).id(), 3, ActionStatus.DONE, p + "-a", null, WHEN.plusSeconds(31));
        // 다시 변동을 철회하고 되돌릴 수 있다: 끝난 것과 사람이 철회한 것은 건드리지 않는다.
        assertThat(decisions.withdrawForChange(p + "-ev", p + "-admin", "또 잘못됐다", WHEN.plusSeconds(40)).changed()).isEqualTo(2);
        assertThat(decisions.restoreForChange(p + "-ev", p + "-admin", "아니다", WHEN.plusSeconds(50)).changed()).isEqualTo(2);
        assertThat(records.find(made.get(2).id()).orElseThrow().status()).isEqualTo(ActionStatus.DONE);
        assertThat(records.find(made.get(0).id()).orElseThrow().status()).isEqualTo(ActionStatus.ON_HOLD);
        // 사람은 철회된 조치를 되살리지 못한다: 표에 없는 바뀜이다.
        assertThatThrownBy(() -> decisions.transition(made.get(1).id(), 1, ActionStatus.PENDING, p + "-a", "되살린다", WHEN))
            .isInstanceOf(ActionDecisionRejectedException.class);
    }

    @Test
    void 변동의_철회로_거둔_조치를_사람이_다시_철회하려_하면_다시_보낸_요청으로_보지_않고_거부한다() {
        String p = "nt-wd-again";
        ActionRecords records = new ActionRecords(RulesTestDatabase.dataSource());
        List<Action> made = makeWith(p, 2, "할 일", p + "-ga", true);
        // 확정했다가 보류로 돌린 조치도 거두고, 되돌리면 보류로 돌아온다.
        decisions.confirm(made.get(1).id(), p + "-a", null, WHEN);
        decisions.hold(made.get(1).id(), p + "-a", "미룬다", WHEN.plusSeconds(1));
        decisions.withdrawForChange(p + "-ev", p + "-admin", "잘못 올린 판이다", WHEN.plusSeconds(10));

        // 변동을 철회한 바로 그 사람이 그 조치를 낱개로 철회한다: "응답을 못 받아 다시 보낸 것"이 아니다.
        assertThatThrownBy(() -> decisions.withdraw(made.get(0).id(), p + "-admin", "이 조치는 되살리지 않는다", WHEN.plusSeconds(11)))
            .isInstanceOf(ActionDecisionRejectedException.class);
        assertThatThrownBy(() -> decisions.transitionAll(List.of(new ActionDecisions.Seen(made.get(0).id(), 1)),
                ActionStatus.WITHDRAWN, p + "-admin", "이 조치는 되살리지 않는다", WHEN.plusSeconds(12)))
            .isInstanceOf(ActionBulkRejectedException.class);
        assertThat(records.history(made.get(0).id())).hasSize(1);

        decisions.restoreForChange(p + "-ev", p + "-admin", "잘못 철회했다", WHEN.plusSeconds(20));
        assertThat(records.find(made.get(0).id()).orElseThrow().status()).isEqualTo(ActionStatus.PENDING);
        assertThat(records.find(made.get(1).id()).orElseThrow().status()).isEqualTo(ActionStatus.ON_HOLD);
        // 되살아난 뒤에 사람이 철회한 조치는, 변동을 다시 철회하고 되돌려도 되살아나지 않는다.
        decisions.transition(made.get(0).id(), 2, ActionStatus.WITHDRAWN, p + "-a", "이 조치만 잘못됐다", WHEN.plusSeconds(30));
        assertThat(decisions.withdrawForChange(p + "-ev", p + "-admin", "또 잘못됐다", WHEN.plusSeconds(40)).changed()).isEqualTo(1);
        assertThat(decisions.restoreForChange(p + "-ev", p + "-admin", "아니다", WHEN.plusSeconds(50)).changed()).isEqualTo(1);
        assertThat(records.find(made.get(0).id()).orElseThrow().status()).isEqualTo(ActionStatus.WITHDRAWN);
        // 되살아난 조치의 담당자를 바꿀 수 있고 한 번에 바꿀 수 있다.
        Action back = records.find(made.get(1).id()).orElseThrow();
        assignments.reassign(back.id(), back.assignmentRevision(), p + "-other", p + "-admin", "넘긴다", WHEN.plusSeconds(60));
        assertThat(decisions.transitionAll(List.of(new ActionDecisions.Seen(back.id(), back.revision())), ActionStatus.CONFIRMED,
                p + "-a", null, WHEN.plusSeconds(61))).hasSize(1);
    }

    @Test
    void 저장소는_까닭이_없는_철회에서_대기로_가는_줄을_받지_않는다() {
        String p = "nt-wd-ck";
        org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(RulesTestDatabase.dataSource());
        List<Action> made = makeWith(p, 1, "할 일", p + "-ga", true);
        String hash = RulesHash.sha256Hex(made.get(0).id());
        decisions.withdraw(made.get(0).id(), p + "-a", "이 조치만 잘못됐다", WHEN);
        java.sql.Timestamp at = java.sql.Timestamp.from(WHEN);
        for (String cause : new String[] { null, "CHANGE_WITHDRAWN" }) {
            assertThatThrownBy(() -> jdbc.update("insert into action_history (action_id_hash, seq, from_status, to_status,"
                    + " decided_by, decided_at, note, cause) values (?, 2, 'WITHDRAWN', 'PENDING', 'x', ?, '되살린다', ?)", hash,
                    at, cause)).as("까닭 " + cause).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        }
        // 까닭이 맞지 않는 줄도 받지 않는다: 되살린 줄의 까닭을 철회로 가는 줄에.
        assertThatThrownBy(() -> jdbc.update("insert into action_history (action_id_hash, seq, from_status, to_status,"
                + " decided_by, decided_at, note, cause) values (?, 2, 'PENDING', 'WITHDRAWN', 'x', ?, '철회', 'CHANGE_RESTORED')",
                hash, at)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void 변동의_철회가_도중에_실패하면_아무_조치도_바뀌지_않는다() {
        String p = "nt-wd-tx";
        org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(RulesTestDatabase.dataSource());
        ActionRecords records = new ActionRecords(RulesTestDatabase.dataSource());
        List<Action> made = makeWith(p, 3, "할 일", p + "-ga", true);
        assignments.reassign(made.get(2).id(), 1, "nt-wd-tx-ok-na", p + "-boss", "넘긴다", WHEN);
        jdbc.execute("alter table action_notification add constraint nt_wd_tx_block check"
                + " (recipient <> 'nt-wd-tx-ok-na' or kind <> 'WITHDRAWN')");
        try {
            assertThatThrownBy(() -> decisions.withdrawForChange(p + "-ev", p + "-admin", "잘못 올린 판이다", WHEN.plusSeconds(1)))
                .isInstanceOf(ActionStorageException.class);
            for (Action action : made) {
                assertThat(records.find(action.id()).orElseThrow().status()).isEqualTo(ActionStatus.PENDING);
                assertThat(records.history(action.id())).isEmpty();
            }
        }
        finally {
            jdbc.execute("alter table action_notification drop constraint nt_wd_tx_block");
        }
        assertThat(decisions.withdrawForChange(p + "-ev", p + "-admin", "잘못 올린 판이다", WHEN.plusSeconds(2)).changed()).isEqualTo(3);
    }

    // ── 수신함: 읽음 표시와 나눠 받기 ────────────────────────────────────

    @Test
    void 자기_알림만_읽음으로_표시하고_안_읽은_것만_거르며_나눠_받은_것을_이으면_한_번에_받은_것과_같다() {
        String p = "nt-read";
        String ga = p + "-ga";
        make(p, 5, ga, true);
        List<ActionNotification> all = notifications.inbox(ga, false, 0, 50).items();
        assertThat(all).hasSize(5);
        // 차례: 만든 때의 내림차순, 같으면 번호의 내림차순. 번호는 겹치지 않는다.
        assertThat(all).extracting(ActionNotification::id).doesNotHaveDuplicates()
            .isSortedAccordingTo((left, right) -> Long.compare(right, left));
        assertThat(notifications.inbox(ga, false, 0, 2).items()).isEqualTo(all.subList(0, 2));
        assertThat(notifications.inbox(ga, false, 2, 2).items()).isEqualTo(all.subList(2, 4));
        assertThat(notifications.inbox(ga, false, 4, 2).items()).isEqualTo(all.subList(4, 5));
        assertThat(notifications.inbox(ga, false, 9, 2).items()).isEmpty();

        // 둘을 읽음으로 표시한다. 남의 것과 없는 번호는 세지 않는다.
        make(p + "-x", 1, p + "-other", true);
        long others = notifications.inbox(p + "-other", false, 0, 1).items().get(0).id();
        int marked = notifications.markRead(ga, List.of(all.get(0).id(), all.get(3).id(), others, 999_999_999L), WHEN);
        assertThat(marked).isEqualTo(2);
        assertThat(notifications.inbox(p + "-other", false, 0, 1).items().get(0).readAt()).isNull();

        NotificationPage after = notifications.inbox(ga, false, 0, 50);
        assertThat(after.total()).isEqualTo(5);
        assertThat(after.unread()).isEqualTo(3);
        assertThat(after.items().get(0).readAt()).isEqualTo(WHEN);
        NotificationPage unread = notifications.inbox(ga, true, 0, 50);
        assertThat(unread.total()).isEqualTo(3);
        assertThat(unread.items()).extracting(ActionNotification::id)
            .containsExactly(all.get(1).id(), all.get(2).id(), all.get(4).id());
        // 이미 읽은 것을 다시 표시해도 읽은 때는 처음 것이다.
        assertThat(notifications.markRead(ga, List.of(all.get(0).id()), WHEN.plusSeconds(60))).isZero();
        assertThat(notifications.inbox(ga, false, 0, 1).items().get(0).readAt()).isEqualTo(WHEN);
        // 모두 읽음.
        assertThat(notifications.markAllRead(ga, WHEN.plusSeconds(120))).isEqualTo(3);
        assertThat(notifications.inbox(ga, false, 0, 50).unread()).isZero();
        assertThat(notifications.inbox(ga, true, 0, 50).items()).isEmpty();
        assertThat(notifications.markAllRead(ga, WHEN.plusSeconds(180))).isZero();
        // 틀린 값.
        assertThatThrownBy(() -> notifications.inbox(ga, false, -1, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> notifications.inbox(ga, false, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> notifications.inbox("", false, 0, 10)).isInstanceOf(IllegalArgumentException.class);
    }

    // ── 도우미 ────────────────────────────────────────────────────

    /**
     * 조치를 만든다: 대상마다 표로 배정되는 조치 하나(규칙 0001)와 미배정인 조치 하나(규칙 0002).
     *
     * @param fresh 개체와 관계를 새로 넣는가. 같은 변동을 다시 돌릴 때는 false
     */
    private List<Action> make(String packId, int targets, String assignee, boolean fresh) {
        EntityRef base = new EntityRef(packId, "Base", "B-1");
        if (fresh) {
            relations.saveEntity(base, AT);
            for (int i = 1; i <= targets; i++) {
                EntityRef other = new EntityRef(packId, "Other", "O-" + i);
                relations.saveEntity(other, AT);
                relations.saveRelation(new NewRelation(base, other, "links", new ValidityPeriod(START, null), SOURCE), AT);
                values.saveAttributeValue(new NewAttributeValue(other, "zone", "가 구역", new ValidityPeriod(START, null), SOURCE), AT);
            }
        }
        PackDefinition pack = new PackDefinition(packId, "이름표", 3, AT,
                List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null),
                        new EntityTypeDefinition("Other", "다른 것", List.of(), null)),
                List.of(new RelationTypeDefinition("links", "잇는다", "Base", "Other", PackImpactDirection.SOURCE_TO_TARGET)),
                List.of(new AttributeDefinition("zone", "구역", "Other", ValueFormat.STRING)), List.of(), List.of(),
                List.of(rule("0001", "점검"), rule("0002", null)), "",
                List.of(new AssignmentDefinition("점검", null, assignee)));
        ImpactScope scope = impact.impactScope(new ImpactRequest(List.of(base.id()), List.of(D.minusDays(1), D),
                Map.of("links", ImpactDirection.SOURCE_TO_TARGET), 3));
        return generator.generate(pack, new RuleChange(packId + "-ev", RuleChangeKind.CHANGED, base.id(), List.of(base.id()), D),
                EDITION, scope, 3, NOW).actions();
    }

    private static RuleDefinition rule(String ruleNo, String role) {
        return rule(ruleNo, role, "할 일 " + ruleNo);
    }

    private static RuleDefinition rule(String ruleNo, String role, String actionText) {
        return new RuleDefinition(ruleNo, "규칙 " + ruleNo, 1, ALL, RuleSubject.IMPACT_TARGET, "Other", List.of(), actionText, 7,
                List.of(), List.of(), List.of(), null, null, true, role, null);
    }

    private List<ActionNotification.Kind> kinds(String recipient) {
        return notifications.inbox(recipient, false, 0, 50).items().stream().map(ActionNotification::kind).toList();
    }

    private ImpactScope scope(EntityRef base) {
        return impact.impactScope(new ImpactRequest(List.of(base.id()), List.of(D.minusDays(1), D),
                Map.of("links", ImpactDirection.SOURCE_TO_TARGET), 3));
    }

    /** 규칙 하나뿐인 Pack: 모든 대상에 배정되는 조치 하나씩. */
    private static PackDefinition pack(String packId, String actionText, String assignee, boolean assigned) {
        return new PackDefinition(packId, "이름표", 3, AT,
                List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null),
                        new EntityTypeDefinition("Other", "다른 것", List.of(), null)),
                List.of(new RelationTypeDefinition("links", "잇는다", "Base", "Other", PackImpactDirection.SOURCE_TO_TARGET)),
                List.of(new AttributeDefinition("zone", "구역", "Other", ValueFormat.STRING)), List.of(), List.of(),
                List.of(rule("0001", assigned ? "점검" : null, actionText)), "",
                List.of(new AssignmentDefinition("점검", null, assignee)));
    }

    /** 대상마다 배정되는 조치 하나씩을 만든다 (규칙 하나). */
    private List<Action> makeWith(String packId, int targets, String actionText, String assignee, boolean fresh) {
        EntityRef base = new EntityRef(packId, "Base", "B-1");
        if (fresh) {
            relations.saveEntity(base, AT);
            for (int i = 1; i <= targets; i++) {
                EntityRef other = new EntityRef(packId, "Other", "O-" + i);
                relations.saveEntity(other, AT);
                relations.saveRelation(new NewRelation(base, other, "links", new ValidityPeriod(START, null), SOURCE), AT);
            }
        }
        return generator.generate(pack(packId, actionText, assignee, true),
                new RuleChange(packId + "-ev", RuleChangeKind.CHANGED, base.id(), List.of(base.id()), D), EDITION, scope(base), 3, NOW)
            .actions();
    }
}
