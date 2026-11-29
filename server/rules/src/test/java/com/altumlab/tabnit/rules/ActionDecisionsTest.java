package com.altumlab.tabnit.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.altumlab.tabnit.core.EntityRef;
import com.altumlab.tabnit.core.ImpactDirection;
import com.altumlab.tabnit.core.ImpactQuery;
import com.altumlab.tabnit.core.ImpactRequest;
import com.altumlab.tabnit.core.RelationStore;
import com.altumlab.tabnit.pack.EntityTypeDefinition;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.RuleChangeKind;
import com.altumlab.tabnit.pack.RuleDefinition;
import com.altumlab.tabnit.pack.RuleSubject;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * B-07 수용 기준: 조치를 확정하거나 보류하면 누가 언제 했는지 남는다.
 *
 * <p>상태는 전이의 표대로만 바뀐다 (D2 AD-47, AD-447 이 표를 넓혔다: 상태 여섯, 확정은 완료나 보류로 간다).
 * B-23 의 수용 기준(상태 여섯과 전이의 표)은 아래쪽에 있다.
 * 모든 이름과 값은 지어낸 것이다. 시험마다 다른 Pack 식별자를 쓴다.
 */
class ActionDecisionsTest {

    private static final Instant AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final Instant CREATED = Instant.parse("2026-06-02T00:00:00Z");

    private static final Instant WHEN = Instant.parse("2026-06-03T09:10:11.123456Z");

    private static final LocalDate D = LocalDate.parse("2026-06-01");

    private final JdbcTemplate jdbc = new JdbcTemplate(RulesTestDatabase.dataSource());

    private final RelationStore relations = new RelationStore(RulesTestDatabase.dataSource());

    private final ImpactQuery impact = new ImpactQuery(RulesTestDatabase.dataSource());

    private final ActionGenerator generator = new ActionGenerator(RulesTestDatabase.dataSource());

    private final ActionRecords records = new ActionRecords(RulesTestDatabase.dataSource());

    private final ActionDecisions decisions = new ActionDecisions(RulesTestDatabase.dataSource());

    // ── 수용 기준 ────────────────────────────────────────────────

    @Test
    void 확정하면_상태가_바뀌고_누가_언제_했는지_이력에_남는다() {
        Action action = actions("d-confirm", 2).get(0);

        ActionWithHistory done = decisions.confirm(action.id(), "officer-1", null, WHEN);
        Action confirmed = done.action();

        // 돌려주는 이력은 저장된 것과 같고 마지막 줄이 방금 한 것이다.
        assertThat(done.history()).isEqualTo(records.history(action.id())).hasSize(1);
        assertThat(records.detail(action.id())).contains(done);
        assertThat(confirmed.status()).isEqualTo(ActionStatus.CONFIRMED);
        assertThat(confirmed.id()).isEqualTo(action.id());
        // 상태와 바뀐 횟수 말고는 바뀌지 않는다. 바뀐 횟수는 0 에서 1 이 된다 (B-24, D2 AD-449).
        assertThat(confirmed).usingRecursiveComparison().ignoringFields("status", "revision").isEqualTo(action);
        assertThat(action.revision()).isZero();
        assertThat(confirmed.revision()).isEqualTo(1);
        assertThat(records.find(action.id())).contains(confirmed);
        assertThat(records.history(action.id())).containsExactly(new ActionDecision(1, ActionStatus.PENDING,
                ActionStatus.CONFIRMED, "officer-1", WHEN, null));
    }

    @Test
    void 보류한_뒤_확정하면_이력이_차례로_둘_남는다() {
        Action action = actions("d-hold", 1).get(0);

        Action held = decisions.hold(action.id(), "officer-1", "담당 부서의 답을 기다린다", WHEN).action();
        Action confirmed = decisions.confirm(action.id(), "officer-2", "답을 받았다", WHEN.plusSeconds(3600)).action();

        assertThat(held.status()).isEqualTo(ActionStatus.ON_HOLD);
        assertThat(confirmed.status()).isEqualTo(ActionStatus.CONFIRMED);
        assertThat(records.history(action.id())).containsExactly(
                new ActionDecision(1, ActionStatus.PENDING, ActionStatus.ON_HOLD, "officer-1", WHEN, "담당 부서의 답을 기다린다"),
                new ActionDecision(2, ActionStatus.ON_HOLD, ActionStatus.CONFIRMED, "officer-2", WHEN.plusSeconds(3600),
                        "답을 받았다"));
    }

    // ── 일반 시험 ────────────────────────────────────────────────

    @Test
    void 갈_수_없는_바뀜은_지금의_상태를_알리며_거부하고_이력이_늘지_않는다() {
        List<Action> all = actions("d-rejected", 2);
        String confirmed = all.get(0).id();
        String held = all.get(1).id();
        decisions.confirm(confirmed, "officer-1", null, WHEN);
        decisions.hold(held, "officer-1", "기다린다", WHEN);

        // 확정된 것을 다른 사람이 다시 확정할 수 없고, 반려하거나 철회할 수도 없다 (확정은 완료나 보류로만 간다, AD-447).
        assertThatThrownBy(() -> decisions.confirm(confirmed, "officer-2", null, WHEN.plusSeconds(1)))
            .isInstanceOf(ActionDecisionRejectedException.class)
            .hasMessageContaining("확정")
            .satisfies(e -> assertThat(((ActionDecisionRejectedException) e).currentStatus()).isEqualTo(ActionStatus.CONFIRMED));
        assertThatThrownBy(() -> decisions.reject(confirmed, "officer-2", "할 필요가 없다", WHEN.plusSeconds(1)))
            .isInstanceOf(ActionDecisionRejectedException.class);
        assertThatThrownBy(() -> decisions.withdraw(confirmed, "officer-2", "잘못 들어왔다", WHEN.plusSeconds(1)))
            .isInstanceOf(ActionDecisionRejectedException.class);
        // 보류된 것을 다시 보류할 수 없다.
        assertThatThrownBy(() -> decisions.hold(held, "officer-2", "또 미룬다", WHEN.plusSeconds(1)))
            .isInstanceOf(ActionDecisionRejectedException.class)
            .satisfies(e -> {
                ActionDecisionRejectedException rejected = (ActionDecisionRejectedException) e;
                assertThat(rejected.currentStatus()).isEqualTo(ActionStatus.ON_HOLD);
                // 누가 언제 지금의 상태로 바꿨는지를 함께 알린다.
                assertThat(rejected.lastDecision()).isEqualTo(new ActionDecision(1, ActionStatus.PENDING, ActionStatus.ON_HOLD,
                        "officer-1", WHEN, "기다린다"));
            });

        assertThat(records.history(confirmed)).hasSize(1);
        assertThat(records.history(held)).hasSize(1);
        assertThat(records.find(confirmed).orElseThrow().status()).isEqualTo(ActionStatus.CONFIRMED);
        assertThat(records.find(held).orElseThrow().status()).isEqualTo(ActionStatus.ON_HOLD);
    }

    @Test
    void 같은_사람이_같은_동작을_다시_보내면_새_이력_없이_지금의_조치를_돌려준다() {
        List<Action> all = actions("d-resend", 2);
        String confirmed = all.get(0).id();
        String held = all.get(1).id();
        ActionWithHistory first = decisions.confirm(confirmed, "officer-1", "확인했다", WHEN);
        ActionWithHistory firstHold = decisions.hold(held, "officer-1", "기다린다", WHEN);

        // 응답을 받지 못해 다시 보낸 것이다 (D2 AD-325). 사유와 시각이 달라도 처음 것이 남는다.
        ActionWithHistory again = decisions.confirm(confirmed, "officer-1", "다시 누름", WHEN.plusSeconds(5));
        ActionWithHistory againHold = decisions.hold(held, "officer-1", "또 기다린다", WHEN.plusSeconds(5));

        assertThat(again).isEqualTo(first);
        assertThat(againHold).isEqualTo(firstHold);
        assertThat(records.history(confirmed)).containsExactly(
                new ActionDecision(1, ActionStatus.PENDING, ActionStatus.CONFIRMED, "officer-1", WHEN, "확인했다"));
        assertThat(records.history(held)).containsExactly(
                new ActionDecision(1, ActionStatus.PENDING, ActionStatus.ON_HOLD, "officer-1", WHEN, "기다린다"));
        // 다시 보낸 것도 입력은 확인한다: 사유 없는 보류는 여전히 틀린 요청이다.
        assertThatThrownBy(() -> decisions.hold(held, "officer-1", null, WHEN.plusSeconds(6)))
            .isInstanceOf(ActionDecisionInputException.class);
    }

    @Test
    void 같은_사람이_여러_번_다시_보내도_함께_보내도_이력은_하나이고_답은_같다() throws Exception {
        Action action = actions("d-resend-many", 1).get(0);
        ActionWithHistory first = decisions.confirm(action.id(), "officer-1", "확인했다", WHEN);
        for (int i = 1; i <= 3; i++) {
            assertThat(decisions.confirm(action.id(), "officer-1", "다시 " + i, WHEN.plusSeconds(i))).isEqualTo(first);
        }
        // 확정한 사람이라도 다른 동작(반려)은 다시 보낸 것이 아니다: 확정에서 반려로는 가지 못한다.
        assertThatThrownBy(() -> decisions.reject(action.id(), "officer-1", "할 필요가 없다", WHEN.plusSeconds(9)))
            .isInstanceOf(ActionDecisionRejectedException.class);

        // 아직 대기인 조치에 같은 사람의 같은 확정이 함께 온다: 하나가 바꾸고 나머지는 그 결과를 받는다.
        Action together = actions("d-resend-race", 1).get(0);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<ActionWithHistory>> futures = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                futures.add(pool.submit(() -> {
                    go.await();
                    return decisions.confirm(together.id(), "officer-1", null, WHEN);
                }));
            }
            go.countDown();
            for (Future<ActionWithHistory> future : futures) {
                assertThat(future.get().history()).extracting(ActionDecision::seq, ActionDecision::decidedBy)
                    .containsExactly(tuple(1, "officer-1"));
            }
        }
        finally {
            pool.shutdownNow();
        }
        assertThat(records.history(action.id())).hasSize(1);
        assertThat(records.history(together.id())).hasSize(1);
    }

    @Test
    void 다른_사람이_했거나_지금의_상태가_그_동작의_것이_아니면_다시_보낸_것으로_보지_않는다() {
        List<Action> all = actions("d-resend-other", 2);
        String first = all.get(0).id();
        String second = all.get(1).id();
        decisions.hold(first, "officer-1", "기다린다", WHEN);
        decisions.confirm(first, "officer-2", null, WHEN.plusSeconds(1));
        decisions.confirm(second, "officer-1", null, WHEN);

        // 지금의 상태(확정)로 바꾼 사람은 officer-2 다. officer-1 이 확정을 보내면 거부한다.
        assertThatThrownBy(() -> decisions.confirm(first, "officer-1", null, WHEN.plusSeconds(2)))
            .isInstanceOf(ActionDecisionRejectedException.class)
            .satisfies(e -> assertThat(((ActionDecisionRejectedException) e).lastDecision().decidedBy()).isEqualTo("officer-2"));
        // 아이디는 글자 그대로 견준다. 대소문자가 다르면 다른 사람이다.
        assertThatThrownBy(() -> decisions.confirm(second, "Officer-1", null, WHEN.plusSeconds(2)))
            .isInstanceOf(ActionDecisionRejectedException.class);
        // 그 사람이 지금의 상태로 바꿨으면, 앞의 이력에 다른 사람이 있어도 다시 보낸 것이다.
        assertThat(decisions.confirm(first, "officer-2", null, WHEN.plusSeconds(3)).history()).hasSize(2);

        assertThat(records.history(first)).hasSize(2);
        assertThat(records.history(second)).hasSize(1);
        // officer-1 이 앞서 보류했지만 그 뒤에 officer-2 가 확정했다. 지금의 상태는 보류가 아니므로 officer-1 의 보류는
        // 다시 보낸 것이 아니다: 확정에서 보류로 가는 새 바뀜이고 (AD-447) 이력이 한 줄 는다.
        assertThat(decisions.hold(first, "officer-1", "기다린다", WHEN.plusSeconds(4)).history())
            .extracting(ActionDecision::seq, ActionDecision::fromStatus, ActionDecision::toStatus)
            .containsExactly(tuple(1, ActionStatus.PENDING, ActionStatus.ON_HOLD), tuple(2, ActionStatus.ON_HOLD, ActionStatus.CONFIRMED),
                    tuple(3, ActionStatus.CONFIRMED, ActionStatus.ON_HOLD));
    }

    @Test
    void 보류에는_사유가_반드시_있어야_하고_확정에는_없어도_된다() {
        Action action = actions("d-note", 1).get(0);

        // 눈에 보이는 글자가 없으면 빈 것이다: 끊지 않는 공백(U+00A0), 폭 없는 공백(U+200B)도 같다.
        for (String blank : java.util.Arrays.asList(null, "", "  \n", "\u00A0", "\u200B \u00A0", "\u0085", "\u0001\t")) {
            assertThatThrownBy(() -> decisions.hold(action.id(), "officer-1", blank, WHEN))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("사유");
        }
        assertThat(records.history(action.id())).isEmpty();
        assertThat(records.find(action.id()).orElseThrow().status()).isEqualTo(ActionStatus.PENDING);
        // 확정의 빈 사유는 없는 것으로 남는다.
        decisions.confirm(action.id(), "officer-1", "   ", WHEN);
        assertThat(records.history(action.id()).get(0).note()).isNull();
    }

    @Test
    void 사유와_아이디의_경계() {
        List<Action> all = actions("d-limits", 3);
        String longest = "가".repeat(1000);
        String id200 = "나".repeat(200);

        // 사유는 1,000자까지, 아이디는 200자까지 받는다. 글자의 수로 센다 (바이트가 아니다).
        decisions.hold(all.get(0).id(), id200, longest, WHEN);
        assertThat(records.history(all.get(0).id()).get(0)).extracting(ActionDecision::decidedBy, ActionDecision::note)
            .containsExactly(id200, longest);
        assertThatThrownBy(() -> decisions.hold(all.get(1).id(), "officer-1", longest + "가", WHEN))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("1000");
        assertThatThrownBy(() -> decisions.confirm(all.get(1).id(), id200 + "나", null, WHEN))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("200");
        // 글자의 수는 바이트도 char 도 아니다: 이모지 하나가 한 글자다.
        String emoji = "\uD83D\uDE00".repeat(1000);
        decisions.hold(all.get(1).id(), "officer-1", emoji, WHEN);
        assertThat(records.history(all.get(1).id()).get(0).note()).isEqualTo(emoji);
        assertThatThrownBy(() -> decisions.confirm(all.get(1).id(), "officer-1", emoji + "\uD83D\uDE00", WHEN))
            .isInstanceOf(IllegalArgumentException.class);
        // 저장소가 담지 못하는 시각. 무엇이 틀렸는지 알린다.
        for (Instant far : List.of(Instant.MAX, Instant.MIN, Instant.parse("+300000-01-01T00:00:00Z"))) {
            assertThatThrownBy(() -> decisions.confirm(all.get(1).id(), "officer-1", null, far))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("언제");
        }
        // 누가 했는지가 없으면 받지 않는다.
        for (String blank : java.util.Arrays.asList("", " ", "\u200B")) {
            assertThatThrownBy(() -> decisions.confirm(all.get(1).id(), blank, null, WHEN))
                .isInstanceOf(IllegalArgumentException.class);
        }
        // 저장소가 담지 못하는 글자.
        assertThatThrownBy(() -> decisions.confirm(all.get(1).id(), "officer\u0000", null, WHEN))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> decisions.confirm(all.get(1).id(), "officer-1", "사유\uD800", WHEN))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> decisions.confirm(null, "officer-1", null, WHEN)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> decisions.confirm(all.get(1).id(), null, null, WHEN)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> decisions.confirm(all.get(1).id(), "officer-1", null, null))
            .isInstanceOf(NullPointerException.class);
        assertThat(records.history(all.get(1).id())).hasSize(1);
        // 마이크로초보다 세밀한 시각은 잘라 남긴다. 이모지와 줄바꿈이 든 사유는 그대로 남는다.
        String odd = "첫 줄\n둘째 줄 😀 | \\";
        decisions.confirm(all.get(2).id(), "officer-1", odd, Instant.parse("2026-06-03T09:10:11.123456789Z"));
        assertThat(records.history(all.get(2).id())).containsExactly(new ActionDecision(1, ActionStatus.PENDING,
                ActionStatus.CONFIRMED, "officer-1", WHEN, odd));
    }

    @Test
    void 없는_조치는_오류로_알리고_다른_조치는_바뀌지_않는다() {
        List<Action> all = actions("d-missing", 2);

        assertThatThrownBy(() -> decisions.confirm(all.get(0).id() + "-없음", "officer-1", null, WHEN))
            .isInstanceOf(ActionNotFoundException.class)
            .hasMessageContaining(all.get(0).id())
            .hasMessageContaining("없습니다");
        assertThatThrownBy(() -> decisions.hold("없는 조치", "officer-1", "미룬다", WHEN))
            .isInstanceOf(ActionNotFoundException.class);
        assertThat(records.find("없는 조치")).isEmpty();
        assertThat(records.history("없는 조치")).isEmpty();
        assertThatThrownBy(() -> records.find("조치\uD800")).isInstanceOf(IllegalArgumentException.class);

        decisions.confirm(all.get(0).id(), "officer-1", null, WHEN);
        // 같은 변동의 다른 조치는 그대로 대기다. 상태로 거른 목록에도 그대로 나온다.
        assertThat(records.find(all.get(1).id()).orElseThrow().status()).isEqualTo(ActionStatus.PENDING);
        assertThat(records.packActions("d-missing", ActionStatus.CONFIRMED, null)).extracting(Action::id)
            .containsExactly(all.get(0).id());
        assertThat(records.packActions("d-missing", ActionStatus.PENDING, null)).extracting(Action::id)
            .containsExactly(all.get(1).id());
    }

    @Test
    void 여러_사람이_함께_확정해도_한_사람만_되고_이력은_하나다() throws Exception {
        List<Action> all = actions("d-race", 10);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            for (Action action : all) {
                CountDownLatch go = new CountDownLatch(1);
                List<Future<String>> futures = new ArrayList<>();
                for (int i = 0; i < 6; i++) {
                    String who = "officer-" + i;
                    futures.add(pool.submit(() -> {
                        go.await();
                        try {
                            decisions.confirm(action.id(), who, null, WHEN);
                            return who;
                        }
                        catch (ActionDecisionRejectedException e) {
                            return null;
                        }
                    }));
                }
                go.countDown();
                List<String> winners = new ArrayList<>();
                for (Future<String> future : futures) {
                    String who = future.get();
                    if (who != null) {
                        winners.add(who);
                    }
                }
                assertThat(winners).hasSize(1);
                // 이력에 남은 사람이 실제로 된 사람이다.
                assertThat(records.history(action.id())).extracting(ActionDecision::seq, ActionDecision::decidedBy)
                    .containsExactly(tuple(1, winners.get(0)));
            }
        }
        finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 확정과_보류가_함께_와도_돌려주는_조치는_자기가_바꾼_상태이고_상태는_이력의_마지막_줄과_같다() throws Exception {
        List<Action> all = actions("d-mixed", 20);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (Action action : all) {
                CountDownLatch go = new CountDownLatch(1);
                Future<ActionWithHistory> held = pool.submit(() -> {
                    go.await();
                    return decisions.hold(action.id(), "officer-hold", "미룬다", WHEN);
                });
                Future<ActionWithHistory> confirmed = pool.submit(() -> {
                    go.await();
                    return decisions.confirm(action.id(), "officer-confirm", null, WHEN);
                });
                go.countDown();
                // 둘 다 된다: 먼저 온 것이 대기에서 바꾸고, 뒤에 온 것은 그 상태에서 바꾼다 (보류 → 확정, 확정 → 보류. AD-447).
                // 저마다 자기가 바꾼 상태를 돌려받고, 함께 돌려받는 이력의 마지막 줄이 자기가 한 것이다.
                assertThat(confirmed.get().action().status()).isEqualTo(ActionStatus.CONFIRMED);
                assertThat(confirmed.get().history().get(confirmed.get().history().size() - 1).decidedBy())
                    .isEqualTo("officer-confirm");
                assertThat(held.get().action().status()).isEqualTo(ActionStatus.ON_HOLD);
                assertThat(held.get().history().get(held.get().history().size() - 1).decidedBy()).isEqualTo("officer-hold");
                List<ActionDecision> history = records.history(action.id());
                assertThat(history).hasSize(2);
                // 이력은 이어져 있고, 조치의 상태는 이력의 마지막 줄과 같다.
                assertThat(history.get(0).fromStatus()).isEqualTo(ActionStatus.PENDING);
                assertThat(history.get(1).fromStatus()).isEqualTo(history.get(0).toStatus());
                assertThat(records.find(action.id()).orElseThrow().status()).isEqualTo(history.get(1).toStatus());
            }
        }
        finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 확정한_뒤에_같은_변동을_다시_실행해도_상태와_이력은_그대로이고_이력은_시각이_아니라_차례로_나온다() {
        String packId = "d-again";
        Action action = actions(packId, 1).get(0);
        // 보류한 때보다 확정한 때가 이르게 넘어와도 받는다. 이력의 차례는 바꾼 차례다.
        decisions.hold(action.id(), "officer-1", "미룬다", WHEN);
        decisions.confirm(action.id(), "officer-1", null, WHEN.minusSeconds(3600));

        List<Action> again = actions(packId, 1);

        assertThat(again.get(0).status()).isEqualTo(ActionStatus.CONFIRMED);
        assertThat(records.history(action.id())).extracting(ActionDecision::seq, ActionDecision::toStatus)
            .containsExactly(tuple(1, ActionStatus.ON_HOLD), tuple(2, ActionStatus.CONFIRMED));
    }

    @Test
    void 거부를_잡고_계속해도_부르는_쪽의_트랜잭션이_깨지지_않고_되돌리면_확정도_사라진다() {
        List<Action> all = actions("d-outer", 2);
        decisions.confirm(all.get(0).id(), "officer-1", null, WHEN);
        TransactionTemplate outer = new TransactionTemplate(new DataSourceTransactionManager(RulesTestDatabase.dataSource()));

        // 부르는 쪽이 자기 트랜잭션 안에서 거부를 잡고 다른 일을 이어 한다.
        outer.executeWithoutResult(status -> {
            assertThatThrownBy(() -> decisions.confirm(all.get(0).id(), "officer-2", null, WHEN))
                .isInstanceOf(ActionDecisionRejectedException.class);
            assertThatThrownBy(() -> decisions.confirm("없는 조치", "officer-2", null, WHEN))
                .isInstanceOf(ActionNotFoundException.class);
            decisions.confirm(all.get(1).id(), "officer-2", null, WHEN);
        });
        assertThat(records.find(all.get(1).id()).orElseThrow().status()).isEqualTo(ActionStatus.CONFIRMED);

        // 부르는 쪽이 되돌리면 상태와 이력이 함께 사라진다.
        List<Action> more = actions("d-outer-2", 1);
        outer.executeWithoutResult(status -> {
            decisions.confirm(more.get(0).id(), "officer-1", null, WHEN);
            status.setRollbackOnly();
        });
        assertThat(records.find(more.get(0).id()).orElseThrow().status()).isEqualTo(ActionStatus.PENDING);
        assertThat(records.history(more.get(0).id())).isEmpty();
    }

    @Test
    void 이력은_데이터베이스에서도_갈_수_있는_바뀜만_받는다() {
        Action action = actions("d-db", 1).get(0);
        String hash = RulesHash.sha256Hex(action.id());

        // 확정에서 대기로, 사유 없는 보류, 누가 했는지 없는 것은 저장소가 받지 않는다.
        for (String[] row : new String[][] { { "CONFIRMED", "PENDING", "who", "x" }, { "PENDING", "ON_HOLD", "who", null },
                { "PENDING", "CONFIRMED", "", null }, { "ON_HOLD", "ON_HOLD", "who", "x" }, { "ON_HOLD", "PENDING", "who", "x" },
                { "CONFIRMED", "ON_HOLD", "who", "x" }, { "CONFIRMED", "CONFIRMED", "who", null },
                { "PENDING", "CONFIRMED", "who", "" }, { "PENDING", "CONFIRMED", " \n", null },
                { "PENDING", "ON_HOLD", "who", "  " }, { "PENDING", "CONFIRMED", "가".repeat(201), null },
                { "PENDING", "CONFIRMED", "who", "가".repeat(1001) },
                // 첫 줄은 대기에서 시작한다.
                { "ON_HOLD", "CONFIRMED", "who", null } }) {
            assertThatThrownBy(() -> jdbc.update("""
                    insert into action_history (action_id_hash, seq, from_status, to_status, decided_by, decided_at, note)
                    values (?, 1, ?, ?, ?, ?, ?)
                    """, hash, row[0], row[1], row[2], java.time.OffsetDateTime.ofInstant(WHEN, java.time.ZoneOffset.UTC),
                    row[3])).isInstanceOf(org.springframework.dao.DataAccessException.class);
        }
        assertThat(records.history(action.id())).isEmpty();
        // 같은 차례를 두 번 쓰는 것을 저장소가 받지 않는다. ("조치마다 확정은 한 번"은 없어졌다: 확정한 조치를 보류로
        // 돌렸다가 다시 확정할 수 있다, D2 AD-447. 끝나는 줄이 하나뿐인 것은 아래쪽의 시험이 본다.)
        decisions.confirm(action.id(), "officer-1", null, WHEN);
        assertThatThrownBy(() -> jdbc.update("""
                insert into action_history (action_id_hash, seq, from_status, to_status, decided_by, decided_at, note)
                values (?, 1, 'PENDING', 'CONFIRMED', 'who', ?, null)
                """, hash, java.time.OffsetDateTime.ofInstant(WHEN, java.time.ZoneOffset.UTC)))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(records.history(action.id())).hasSize(1);
    }

    @Test
    void 틀린_입력은_어느_항목이_틀렸는지를_함께_알린다() {
        Action action = actions("d-fields", 1).get(0);

        // 부르는 쪽(api)이 이것으로 오류의 항목을 가린다.
        assertField(() -> decisions.hold(action.id(), "officer-1", null, WHEN), ActionDecisionInputException.Field.NOTE);
        assertField(() -> decisions.confirm(action.id(), "officer-1", "가".repeat(1001), WHEN),
                ActionDecisionInputException.Field.NOTE);
        assertField(() -> decisions.confirm(action.id(), "officer-1", "사유\u0000", WHEN),
                ActionDecisionInputException.Field.NOTE);
        assertField(() -> decisions.confirm(action.id(), " ", null, WHEN), ActionDecisionInputException.Field.DECIDED_BY);
        assertField(() -> decisions.confirm(action.id(), "가".repeat(201), null, WHEN),
                ActionDecisionInputException.Field.DECIDED_BY);
        assertField(() -> decisions.confirm(action.id(), "officer-1", null, Instant.MAX),
                ActionDecisionInputException.Field.DECIDED_AT);
        assertField(() -> decisions.confirm("조치\uD800", "officer-1", null, WHEN),
                ActionDecisionInputException.Field.ACTION_ID);
        // 조치의 식별자로 읽을 수 있는 글자인지는 부르기 전에 물어볼 수 있다.
        assertThat(ActionRecords.isReadableActionId(action.id())).isTrue();
        assertThat(ActionRecords.isReadableActionId("조치\uD800")).isFalse();
        assertThat(ActionRecords.isReadableActionId("a\u0000")).isFalse();
        assertThat(ActionRecords.isReadableActionId("")).isFalse();
        assertThat(ActionRecords.isReadableActionId(null)).isFalse();
        // 누가로 받을 수 있는 값인지도 미리 물어볼 수 있다.
        assertThat(ActionDecisions.isAcceptableDecidedBy("officer-1")).isTrue();
        assertThat(ActionDecisions.isAcceptableDecidedBy("가".repeat(200))).isTrue();
        for (String bad : java.util.Arrays.asList(null, "", " ", "\u200B", "\u00A0", "가".repeat(201), "a\u0000", "a\uD800")) {
            assertThat(ActionDecisions.isAcceptableDecidedBy(bad)).isFalse();
        }
        // 공백뿐인 사유도 한도를 넘으면 받지 않는다.
        assertField(() -> decisions.confirm(action.id(), "officer-1", " ".repeat(1001), WHEN),
                ActionDecisionInputException.Field.NOTE);
        assertThat(records.detail("없는 조치")).isEmpty();
        assertThat(records.history(action.id())).isEmpty();
    }

    // ── B-23 수용 기준: 상태 여섯과 전이의 표 (D2 AD-447) ──────────────────────────

    /** 전이의 표. 여기에 없는 바뀜은 거부한다. 완료, 반려, 철회는 끝이다. */
    private static final Map<ActionStatus, List<ActionStatus>> TABLE = Map.of(
            ActionStatus.PENDING, List.of(ActionStatus.CONFIRMED, ActionStatus.ON_HOLD, ActionStatus.REJECTED, ActionStatus.WITHDRAWN),
            ActionStatus.CONFIRMED, List.of(ActionStatus.DONE, ActionStatus.ON_HOLD),
            ActionStatus.ON_HOLD, List.of(ActionStatus.CONFIRMED, ActionStatus.REJECTED, ActionStatus.WITHDRAWN),
            ActionStatus.DONE, List.of(), ActionStatus.REJECTED, List.of(), ActionStatus.WITHDRAWN, List.of());

    @Test
    void 전이의_표에_있는_바뀜만_되고_표_밖의_바뀜은_지금의_상태를_알리며_거부한다() {
        ActionStatus[] all = ActionStatus.values();
        assertThat(all).containsExactly(ActionStatus.PENDING, ActionStatus.CONFIRMED, ActionStatus.DONE, ActionStatus.ON_HOLD,
                ActionStatus.REJECTED, ActionStatus.WITHDRAWN);
        List<Action> made = actions("d-table", all.length * all.length);
        int next = 0;
        for (ActionStatus from : all) {
            for (ActionStatus to : all) {
                String id = made.get(next++).id();
                int before = bring(id, from);
                String what = from + " → " + to;
                if (TABLE.get(from).contains(to)) {
                    ActionWithHistory changed = decisions.transition(id, to, "officer-2", "까닭", WHEN.plusSeconds(100));
                    assertThat(changed.action().status()).as(what).isEqualTo(to);
                    assertThat(changed.history()).as(what).hasSize(before + 1);
                    // 누가, 언제, 앞뒤, 사유가 남는다.
                    assertThat(changed.history().get(before)).as(what).isEqualTo(new ActionDecision(before + 1, from, to,
                            "officer-2", WHEN.plusSeconds(100), "까닭"));
                }
                else {
                    assertThatThrownBy(() -> decisions.transition(id, to, "officer-2", "까닭", WHEN.plusSeconds(100))).as(what)
                        .isInstanceOf(ActionDecisionRejectedException.class)
                        .satisfies(e -> {
                            ActionDecisionRejectedException rejected = (ActionDecisionRejectedException) e;
                            assertThat(rejected.currentStatus()).isEqualTo(from);
                            assertThat(rejected.requestedStatus()).isEqualTo(to);
                        });
                    assertThat(records.history(id)).as(what).hasSize(before);
                    assertThat(records.find(id).orElseThrow().status()).as(what).isEqualTo(from);
                }
            }
        }
    }

    @Test
    void 확정한_조치를_보류로_돌렸다가_다시_확정해_완료하면_이력이_차례로_넷_남는다() {
        String id = actions("d-round", 1).get(0).id();

        decisions.confirm(id, "officer-1", null, WHEN);
        decisions.hold(id, "officer-2", "지금은 할 수 없어 미룬다", WHEN.plusSeconds(1));
        decisions.confirm(id, "officer-1", "다시 열렸다", WHEN.plusSeconds(2));
        ActionWithHistory done = decisions.complete(id, "officer-3", null, WHEN.plusSeconds(3));

        assertThat(done.action().status()).isEqualTo(ActionStatus.DONE);
        assertThat(done.history()).containsExactly(
                new ActionDecision(1, ActionStatus.PENDING, ActionStatus.CONFIRMED, "officer-1", WHEN, null),
                new ActionDecision(2, ActionStatus.CONFIRMED, ActionStatus.ON_HOLD, "officer-2", WHEN.plusSeconds(1), "지금은 할 수 없어 미룬다"),
                new ActionDecision(3, ActionStatus.ON_HOLD, ActionStatus.CONFIRMED, "officer-1", WHEN.plusSeconds(2), "다시 열렸다"),
                new ActionDecision(4, ActionStatus.CONFIRMED, ActionStatus.DONE, "officer-3", WHEN.plusSeconds(3), null));
        // 끝난 조치는 바꿀 수 없다고 알린다.
        assertThatThrownBy(() -> decisions.hold(id, "officer-1", "늦었다", WHEN.plusSeconds(4)))
            .isInstanceOf(ActionDecisionRejectedException.class)
            .hasMessageContaining("완료")
            .hasMessageContaining("바꿀 수 없습니다");
    }

    @Test
    void 보류와_반려와_철회에는_사유가_반드시_있고_확정과_완료에는_없어도_된다() {
        List<Action> made = actions("d-notes", 4);
        for (ActionStatus to : List.of(ActionStatus.ON_HOLD, ActionStatus.REJECTED, ActionStatus.WITHDRAWN)) {
            String id = made.get(0).id();
            for (String note : new String[] { null, "", "  \n" }) {
                assertField(() -> decisions.transition(id, to, "officer-1", note, WHEN), ActionDecisionInputException.Field.NOTE);
                assertThatThrownBy(() -> decisions.transition(id, to, "officer-1", note, WHEN))
                    .hasMessageContaining(to.label() + "에는 사유가 반드시 있어야 합니다");
            }
        }
        assertThat(records.history(made.get(0).id())).isEmpty();
        assertThat(decisions.reject(made.get(1).id(), "officer-1", "할 필요가 없다", WHEN).action().status())
            .isEqualTo(ActionStatus.REJECTED);
        assertThat(decisions.withdraw(made.get(2).id(), "officer-1", "변동이 잘못 들어왔다", WHEN).action().status())
            .isEqualTo(ActionStatus.WITHDRAWN);
        decisions.confirm(made.get(3).id(), "officer-1", null, WHEN);
        assertThat(decisions.complete(made.get(3).id(), "officer-1", null, WHEN.plusSeconds(1)).history().get(1).note()).isNull();
        // 대기로 되돌리는 길은 없다.
        assertThatThrownBy(() -> decisions.transition(made.get(1).id(), ActionStatus.PENDING, "officer-1", "x", WHEN))
            .isInstanceOf(ActionDecisionRejectedException.class);
    }

    @Test
    void 데이터베이스는_표_밖의_바뀜과_사유_없는_반려와_철회와_끝나는_줄_둘을_받지_않는다() {
        Action action = actions("d-db-states", 1).get(0);
        String hash = RulesHash.sha256Hex(action.id());
        java.time.OffsetDateTime when = java.time.OffsetDateTime.ofInstant(WHEN, java.time.ZoneOffset.UTC);
        String insert = """
                insert into action_history (action_id_hash, seq, from_status, to_status, decided_by, decided_at, note)
                values (?, ?, ?, ?, 'who', ?, ?)
                """;
        decisions.confirm(action.id(), "officer-1", null, WHEN);
        // 표 밖의 바뀜, 사유 없는 보류와 반려와 철회, 여섯 밖의 상태.
        Object[][] refused = { { "CONFIRMED", "REJECTED", "x" }, { "CONFIRMED", "WITHDRAWN", "x" }, { "CONFIRMED", "PENDING", "x" },
                { "CONFIRMED", "CONFIRMED", null }, { "CONFIRMED", "ON_HOLD", null }, { "ON_HOLD", "REJECTED", null },
                { "ON_HOLD", "WITHDRAWN", "  " }, { "ON_HOLD", "DONE", null }, { "DONE", "ON_HOLD", "x" },
                { "REJECTED", "CONFIRMED", null }, { "WITHDRAWN", "CONFIRMED", null }, { "CONFIRMED", "CANCELLED", "x" } };
        for (Object[] row : refused) {
            assertThatThrownBy(() -> jdbc.update(insert, hash, 2, row[0], row[1], when, row[2])).as(java.util.Arrays.toString(row))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        }
        assertThat(records.history(action.id())).hasSize(1);
        // 조치의 상태도 여섯 밖의 값을 받지 않는다.
        assertThatThrownBy(() -> jdbc.update("update action set status = 'CANCELLED' where id_hash = ?", hash))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
        // 조치마다 끝나는 줄은 하나뿐이다: 완료한 조치에 끝나는 줄을 하나 더 넣을 수 없다.
        decisions.complete(action.id(), "officer-1", null, WHEN.plusSeconds(1));
        assertThatThrownBy(() -> jdbc.update(insert, hash, 3, "CONFIRMED", "DONE", when, null))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(insert, hash, 3, "ON_HOLD", "REJECTED", when, "x"))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(records.history(action.id())).hasSize(2);
        // 줄이 앞 줄에 이어지는지는 데이터베이스가 보지 않는다 (트리거를 쓰지 않는다, D2 AD-249): rules 의 코드가 지킨다.
    }

    @Test
    void 반려와_철회가_함께_와도_하나만_되고_이력은_한_줄이다() throws Exception {
        List<Action> all = actions("d-ends-race", 20);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (Action action : all) {
                CountDownLatch go = new CountDownLatch(1);
                List<Future<ActionWithHistory>> futures = new ArrayList<>();
                for (ActionStatus to : List.of(ActionStatus.REJECTED, ActionStatus.WITHDRAWN)) {
                    futures.add(pool.submit(() -> {
                        go.await();
                        try {
                            return decisions.transition(action.id(), to, "officer-" + to, "까닭", WHEN);
                        }
                        catch (ActionDecisionRejectedException e) {
                            return null;
                        }
                    }));
                }
                go.countDown();
                List<ActionWithHistory> won = new ArrayList<>();
                for (Future<ActionWithHistory> future : futures) {
                    if (future.get() != null) {
                        won.add(future.get());
                    }
                }
                // 둘 다 끝이라 먼저 온 것만 된다. 진 쪽은 거부를 받는다.
                assertThat(won).hasSize(1);
                List<ActionDecision> history = records.history(action.id());
                assertThat(history).hasSize(1);
                assertThat(records.find(action.id()).orElseThrow().status()).isEqualTo(history.get(0).toStatus())
                    .isEqualTo(won.get(0).action().status());
            }
        }
        finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 끝난_조치에_같은_사람이_같은_동작을_다시_보내면_이력_없이_성공이고_다른_사람이면_거부다() {
        List<Action> made = actions("d-ends-resend", 3);
        ActionStatus[] ends = { ActionStatus.DONE, ActionStatus.REJECTED, ActionStatus.WITHDRAWN };
        for (int i = 0; i < ends.length; i++) {
            String id = made.get(i).id();
            ActionStatus end = ends[i];
            int before = bring(id, end);
            ActionWithHistory first = records.detail(id).orElseThrow();

            // 끝낸 사람(officer-1)이 다시 보낸 것은 응답을 못 받아 다시 누른 것이다 (D2 AD-325).
            assertThat(decisions.transition(id, end, "officer-1", "다시 보낸다", WHEN.plusSeconds(50))).as(end.name()).isEqualTo(first);
            assertThatThrownBy(() -> decisions.transition(id, end, "officer-2", "까닭", WHEN.plusSeconds(51))).as(end.name())
                .isInstanceOf(ActionDecisionRejectedException.class)
                .hasMessageContaining(end.label() + " 상태의 조치는 바꿀 수 없습니다");
            assertThat(records.history(id)).as(end.name()).hasSize(before);
        }
    }

    // ── B-24 수용 기준: 본 뒤에 조치가 바뀌었으면 바꾸지 않는다 (D2 AD-449) ────────────────

    @Test
    void 본_뒤에_조치가_바뀌었으면_표에_있는_바뀜이어도_거부하고_아무것도_바뀌지_않는다() {
        List<Action> made = actions("d-seen", 3);
        String first = made.get(0).id();
        String second = made.get(1).id();
        assertThat(records.find(first).orElseThrow().revision()).isZero();

        // 갑이 한 번도 안 바뀐 조치를 보고 보류했다. 을이 그것을 보고 확정했다. 갑의 보류가 늦게 다시 온다.
        assertThat(decisions.transition(first, 0, ActionStatus.ON_HOLD, "officer-1", "기다린다", WHEN).action().revision()).isEqualTo(1);
        assertThat(decisions.transition(first, 1, ActionStatus.CONFIRMED, "officer-2", null, WHEN.plusSeconds(1)).action().revision())
            .isEqualTo(2);
        assertThatThrownBy(() -> decisions.transition(first, 0, ActionStatus.ON_HOLD, "officer-1", "기다린다", WHEN.plusSeconds(2)))
            .isInstanceOf(ActionDecisionRejectedException.class)
            .hasMessageContaining("보신 뒤에 바뀌었습니다")
            .hasMessageContaining("확정")
            .satisfies(e -> {
                ActionDecisionRejectedException rejected = (ActionDecisionRejectedException) e;
                assertThat(rejected.stale()).isTrue();
                assertThat(rejected.currentStatus()).isEqualTo(ActionStatus.CONFIRMED);
                assertThat(rejected.expectedRevision()).isZero();
                assertThat(rejected.requestedStatus()).isEqualTo(ActionStatus.ON_HOLD);
                // 누가 지금의 상태로 바꿨는지를 알린다.
                assertThat(rejected.lastDecision().decidedBy()).isEqualTo("officer-2");
            });
        assertThat(records.history(first)).hasSize(2);
        assertThat(records.find(first).orElseThrow().status()).isEqualTo(ActionStatus.CONFIRMED);

        // 거꾸로: 갑이 확정했고 을이 보류로 돌렸다. 갑의 확정이 늦게 다시 온다.
        decisions.transition(second, 0, ActionStatus.CONFIRMED, "officer-1", null, WHEN);
        decisions.transition(second, 1, ActionStatus.ON_HOLD, "officer-2", "미룬다", WHEN.plusSeconds(1));
        assertThatThrownBy(() -> decisions.transition(second, 0, ActionStatus.CONFIRMED, "officer-1", null, WHEN.plusSeconds(2)))
            .isInstanceOf(ActionDecisionRejectedException.class);
        assertThat(records.history(second)).hasSize(2);
        assertThat(records.find(second).orElseThrow().status()).isEqualTo(ActionStatus.ON_HOLD);

        // 지금의 것을 다시 보고 보내면 된다.
        assertThat(decisions.transition(second, 2, ActionStatus.CONFIRMED, "officer-1", null, WHEN.plusSeconds(3)).history())
            .hasSize(3);
        assertThatThrownBy(() -> decisions.transition(second, -1, ActionStatus.ON_HOLD, "officer-1", "x", WHEN))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 상태가_갔다가_같은_상태로_돌아왔어도_그_사이에_바뀐_것을_못_본_요청은_거부한다() {
        List<Action> made = actions("d-seen-back", 2);
        String first = made.get(0).id();
        String second = made.get(1).id();

        // 확정인 조치(1번 바뀜)를 갑이 보고 보류로 돌렸다. 을이 다시 확정했다. 갑의 보류가 늦게 다시 온다:
        // 갑이 본 상태(확정)와 지금의 상태(확정)는 같지만, 그 사이에 두 번 바뀌었다. 을의 확정을 되돌리지 않는다.
        decisions.transition(first, 0, ActionStatus.CONFIRMED, "officer-0", null, WHEN);
        decisions.transition(first, 1, ActionStatus.ON_HOLD, "officer-1", "미룬다", WHEN.plusSeconds(1));
        decisions.transition(first, 2, ActionStatus.CONFIRMED, "officer-2", null, WHEN.plusSeconds(2));
        assertThatThrownBy(() -> decisions.transition(first, 1, ActionStatus.ON_HOLD, "officer-1", "미룬다", WHEN.plusSeconds(3)))
            .isInstanceOf(ActionDecisionRejectedException.class)
            .satisfies(e -> assertThat(((ActionDecisionRejectedException) e).stale()).isTrue());
        assertThat(records.find(first).orElseThrow().status()).isEqualTo(ActionStatus.CONFIRMED);
        assertThat(records.history(first)).hasSize(3);

        // 끝나는 바뀜도 같다. 갑이 "을이 보류한 것"(1번 바뀜)을 띄워 둔 사이 병이 확정하고 정이 다른 사유로 다시 보류했다.
        // 갑의 반려와 철회는 병의 확정과 정의 사유를 못 본 것이라 거부한다. 끝난 뒤에는 되돌릴 수 없다.
        decisions.transition(second, 0, ActionStatus.ON_HOLD, "officer-2", "사유 하나", WHEN);
        decisions.transition(second, 1, ActionStatus.CONFIRMED, "officer-3", null, WHEN.plusSeconds(1));
        decisions.transition(second, 2, ActionStatus.ON_HOLD, "officer-4", "사유 둘", WHEN.plusSeconds(2));
        for (ActionStatus end : List.of(ActionStatus.REJECTED, ActionStatus.WITHDRAWN)) {
            assertThatThrownBy(() -> decisions.transition(second, 1, end, "officer-1", "까닭", WHEN.plusSeconds(3))).as(end.name())
                .isInstanceOf(ActionDecisionRejectedException.class);
        }
        assertThat(records.find(second).orElseThrow().status()).isEqualTo(ActionStatus.ON_HOLD);
        assertThat(records.history(second)).hasSize(3);
    }

    @Test
    void 같은_사람이_같은_동작을_다시_보낸_것은_본_것이_옛것이어도_성공이고_이력은_늘지_않는다() {
        String id = actions("d-seen-resend", 1).get(0).id();
        ActionWithHistory first = decisions.transition(id, 0, ActionStatus.CONFIRMED, "officer-1", null, WHEN);

        // 응답을 받지 못해 같은 요청을 그대로 다시 보냈다: 본 것은 여전히 바뀌기 전의 것이다 (D2 AD-325).
        assertThat(decisions.transition(id, 0, ActionStatus.CONFIRMED, "officer-1", null, WHEN.plusSeconds(1))).isEqualTo(first);
        // 다른 사람이 옛것을 보고 보낸 것은 본 것 때문에 거부다.
        assertThatThrownBy(() -> decisions.transition(id, 0, ActionStatus.CONFIRMED, "officer-2", null, WHEN.plusSeconds(2)))
            .isInstanceOf(ActionDecisionRejectedException.class)
            .satisfies(e -> assertThat(((ActionDecisionRejectedException) e).stale()).isTrue());
        // 다른 사람이 지금의 것을 보고 같은 확정을 보내면 표의 까닭으로 거부다 (성공으로 새지 않는다).
        assertThatThrownBy(() -> decisions.transition(id, 1, ActionStatus.CONFIRMED, "officer-2", null, WHEN.plusSeconds(2)))
            .isInstanceOf(ActionDecisionRejectedException.class)
            .hasMessageContaining("완료, 보류 가운데 하나로")
            .satisfies(e -> assertThat(((ActionDecisionRejectedException) e).stale()).isFalse());
        // 본 것이 맞아도 표 밖의 바뀜은 표의 까닭으로 거부한다.
        assertThatThrownBy(() -> decisions.transition(id, 1, ActionStatus.REJECTED, "officer-2", "까닭", WHEN.plusSeconds(3)))
            .isInstanceOf(ActionDecisionRejectedException.class)
            .hasMessageContaining("완료, 보류 가운데 하나로");
        assertThat(records.history(id)).hasSize(1);
    }

    @Test
    void 같은_것을_본_두_사람이_함께_바꾸면_하나만_되고_이력은_한_줄이다() throws Exception {
        List<Action> all = actions("d-seen-race", 20);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (Action action : all) {
                CountDownLatch go = new CountDownLatch(1);
                List<Future<ActionWithHistory>> futures = new ArrayList<>();
                // 확정과 보류는 서로 이어 갈 수 있는 바뀜이다. 본 것 없이 부르면 둘 다 된다. 본 것을 실으면 하나만 된다.
                for (ActionStatus to : List.of(ActionStatus.CONFIRMED, ActionStatus.ON_HOLD)) {
                    futures.add(pool.submit(() -> {
                        go.await();
                        try {
                            return decisions.transition(action.id(), 0, to, "officer-" + to, "까닭", WHEN);
                        }
                        catch (ActionDecisionRejectedException e) {
                            assertThat(e.stale()).isTrue();
                            return null;
                        }
                    }));
                }
                go.countDown();
                List<ActionWithHistory> won = new ArrayList<>();
                for (Future<ActionWithHistory> future : futures) {
                    if (future.get() != null) {
                        won.add(future.get());
                    }
                }
                assertThat(won).hasSize(1);
                assertThat(records.history(action.id())).hasSize(1);
                assertThat(records.find(action.id()).orElseThrow().status()).isEqualTo(won.get(0).action().status());
                assertThat(records.find(action.id()).orElseThrow().revision()).isEqualTo(1);
            }
        }
        finally {
            pool.shutdownNow();
        }
    }

    // ── B-29 수용 기준: 묶음을 한 번에 확정한다. 하나라도 안 되면 모두 안 한다 (D2 AD-457) ─────────

    private static List<ActionDecisions.Seen> seen(List<Action> actions) {
        return actions.stream().map(action -> new ActionDecisions.Seen(action.id(), action.revision())).toList();
    }

    @Test
    void 여러_조치를_한_번에_확정하고_완료하면_조치마다_이력이_한_줄씩_남고_준_차례대로_돌려준다() {
        List<Action> made = actions("d-bulk", 6);
        // 준 차례는 뒤섞여 있다: 돌려주는 차례는 준 차례 그대로다.
        List<Action> given = List.of(made.get(4), made.get(0), made.get(5), made.get(2), made.get(1), made.get(3));

        List<ActionWithHistory> confirmed = decisions.transitionAll(seen(given), ActionStatus.CONFIRMED, "officer-1", null, WHEN);

        assertThat(confirmed).extracting(result -> result.action().id()).containsExactlyElementsOf(given.stream().map(Action::id).toList());
        assertThat(confirmed).allSatisfy(result -> {
            assertThat(result.action().status()).isEqualTo(ActionStatus.CONFIRMED);
            assertThat(result.action().revision()).isEqualTo(1);
            assertThat(result.history()).containsExactly(new ActionDecision(1, ActionStatus.PENDING, ActionStatus.CONFIRMED,
                    "officer-1", WHEN, null));
        });
        // 이어서 한 번에 완료한다: 방금 받은 것(한 번 바뀐 것)을 본 것으로 싣는다.
        List<ActionWithHistory> done = decisions.transitionAll(
                confirmed.stream().map(result -> new ActionDecisions.Seen(result.action().id(), result.action().revision())).toList(),
                ActionStatus.DONE, "officer-2", "모두 끝냈다", WHEN.plusSeconds(1));
        assertThat(done).allSatisfy(result -> {
            assertThat(result.action().status()).isEqualTo(ActionStatus.DONE);
            assertThat(result.history()).hasSize(2);
            assertThat(result.history().get(1).note()).isEqualTo("모두 끝냈다");
        });
        // 같은 사람이 같은 묶음을 그대로 다시 보낸 것은 성공이고 이력은 늘지 않는다 (D2 AD-325).
        List<ActionWithHistory> again = decisions.transitionAll(
                confirmed.stream().map(result -> new ActionDecisions.Seen(result.action().id(), result.action().revision())).toList(),
                ActionStatus.DONE, "officer-2", "모두 끝냈다", WHEN.plusSeconds(2));
        assertThat(again).isEqualTo(done);
    }

    @Test
    void 한_번에_바꾸다가_하나라도_안_되면_아무것도_바꾸지_않고_어느_조치가_왜_안_됐는지_모두_알린다() {
        List<Action> made = actions("d-bulk-refuse", 5);
        // 둘째는 그 사이 다른 사람이 보류했다 (본 것이 옛것이다). 넷째는 반려되어 끝났다 (본 것이 옛것이다).
        decisions.hold(made.get(1).id(), "officer-9", "미룬다", WHEN);
        decisions.reject(made.get(3).id(), "officer-9", "할 필요가 없다", WHEN);
        List<ActionDecisions.Seen> given = new ArrayList<>(seen(made));
        given.add(new ActionDecisions.Seen("d-bulk-refuse-없는 조치", 0));

        assertThatThrownBy(() -> decisions.transitionAll(given, ActionStatus.CONFIRMED, "officer-1", null, WHEN.plusSeconds(1)))
            .isInstanceOf(ActionBulkRejectedException.class)
            .satisfies(e -> {
                ActionBulkRejectedException rejected = (ActionBulkRejectedException) e;
                assertThat(rejected.requested()).isEqualTo(6);
                // 안 된 것을 준 차례대로 모두 알린다.
                assertThat(rejected.refusals()).extracting(ActionBulkRejectedException.Refusal::actionId,
                        ActionBulkRejectedException.Refusal::reason, ActionBulkRejectedException.Refusal::currentStatus)
                    .containsExactly(
                            tuple(made.get(1).id(), ActionBulkRejectedException.Reason.STALE, ActionStatus.ON_HOLD),
                            tuple(made.get(3).id(), ActionBulkRejectedException.Reason.STALE, ActionStatus.REJECTED),
                            tuple("d-bulk-refuse-없는 조치", ActionBulkRejectedException.Reason.NOT_FOUND, null));
            });
        // 될 수 있던 것도 바뀌지 않았다.
        for (int i : new int[] { 0, 2, 4 }) {
            assertThat(records.find(made.get(i).id()).orElseThrow().status()).isEqualTo(ActionStatus.PENDING);
            assertThat(records.history(made.get(i).id())).isEmpty();
        }
        assertThat(records.history(made.get(1).id())).hasSize(1);

        // 지금의 것을 보고 보내도 표 밖의 바뀜이 하나라도 있으면 모두 안 한다 (반려된 조치는 확정할 수 없다).
        List<ActionDecisions.Seen> current = made.stream()
            .map(action -> records.find(action.id()).orElseThrow())
            .map(action -> new ActionDecisions.Seen(action.id(), action.revision()))
            .toList();
        assertThatThrownBy(() -> decisions.transitionAll(current, ActionStatus.CONFIRMED, "officer-1", null, WHEN.plusSeconds(2)))
            .isInstanceOf(ActionBulkRejectedException.class)
            .satisfies(e -> assertThat(((ActionBulkRejectedException) e).refusals())
                .extracting(ActionBulkRejectedException.Refusal::actionId, ActionBulkRejectedException.Refusal::reason)
                .containsExactly(tuple(made.get(3).id(), ActionBulkRejectedException.Reason.NOT_ALLOWED)));
        assertThat(records.find(made.get(0).id()).orElseThrow().status()).isEqualTo(ActionStatus.PENDING);
        // 안 되는 것을 빼고 보내면 된다 (보류한 것은 확정할 수 있다).
        List<ActionDecisions.Seen> fine = current.stream().filter(item -> !item.actionId().equals(made.get(3).id())).toList();
        assertThat(decisions.transitionAll(fine, ActionStatus.CONFIRMED, "officer-1", null, WHEN.plusSeconds(3))).hasSize(4);
    }

    @Test
    void 한_번에_바꾸는_요청의_틀린_입력은_무엇이_틀렸는지_알리고_아무것도_바꾸지_않는다() {
        List<Action> made = actions("d-bulk-input", 2);
        assertThatThrownBy(() -> decisions.transitionAll(List.of(), ActionStatus.CONFIRMED, "officer-1", null, WHEN))
            .isInstanceOf(IllegalArgumentException.class);
        // 같은 조치를 두 번 적었다.
        assertThatThrownBy(() -> decisions.transitionAll(List.of(new ActionDecisions.Seen(made.get(0).id(), 0),
                new ActionDecisions.Seen(made.get(0).id(), 0)), ActionStatus.CONFIRMED, "officer-1", null, WHEN))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("두 번");
        // 너무 많다.
        List<ActionDecisions.Seen> many = new ArrayList<>();
        for (int i = 0; i <= ActionDecisions.MAX_BULK; i++) {
            many.add(new ActionDecisions.Seen("d-bulk-input-" + i, 0));
        }
        assertThatThrownBy(() -> decisions.transitionAll(many, ActionStatus.CONFIRMED, "officer-1", null, WHEN))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining(String.valueOf(ActionDecisions.MAX_BULK));
        // 꼭 한도만큼은 받는다 (없는 조치라 모두 거부된다: 수를 세는 데까지 갔다).
        assertThatThrownBy(() -> decisions.transitionAll(many.subList(0, ActionDecisions.MAX_BULK), ActionStatus.CONFIRMED,
                "officer-1", null, WHEN)).isInstanceOf(ActionBulkRejectedException.class)
            .satisfies(e -> assertThat(((ActionBulkRejectedException) e).refusals()).hasSize(ActionDecisions.MAX_BULK));
        assertThatThrownBy(() -> decisions.transitionAll(List.of(new ActionDecisions.Seen(made.get(0).id(), -1)),
                ActionStatus.CONFIRMED, "officer-1", null, WHEN)).isInstanceOf(IllegalArgumentException.class);
        // 사유가 있어야 하는 바뀜에 사유가 없다.
        assertField(() -> decisions.transitionAll(seen(made), ActionStatus.ON_HOLD, "officer-1", null, WHEN),
                ActionDecisionInputException.Field.NOTE);
        assertThat(records.history(made.get(0).id())).isEmpty();
        assertThat(records.history(made.get(1).id())).isEmpty();
    }

    @Test
    void 조치를_변동과_규칙으로_묶어_상태별_수와_함께_돌려주고_거르는_것은_조치의_목록과_같다() {
        // 규칙 셋, 변동 하나: 묶음 셋이다 (규칙마다 조치 하나). 대상이 여럿인 묶음은 ActionAssigneeTest 가 쓰는 꼴과 같다.
        List<Action> made = actions("d-groups", 3);
        decisions.confirm(made.get(1).id(), "officer-1", null, WHEN);
        decisions.confirm(made.get(2).id(), "officer-1", null, WHEN);
        decisions.complete(made.get(2).id(), "officer-1", null, WHEN.plusSeconds(1));

        ActionGroupPage all = records.packActionGroups("d-groups", null, null, ActionAssigneeFilter.ANY, 0, 50);

        assertThat(all.total()).isEqualTo(3);
        // 차례: 가장 이른 기한, 우선순위, 규칙 번호, 변동 이벤트.
        assertThat(all.groups()).extracting(ActionGroup::ruleNo).containsExactly("0001", "0002", "0003");
        assertThat(all.groups()).allSatisfy(group -> {
            assertThat(group.changeEventId()).isEqualTo("d-groups-ev");
            assertThat(group.total()).isEqualTo(1);
            assertThat(group.earliestDueDate()).isEqualTo(group.latestDueDate());
        });
        assertThat(all.groups().get(0).ruleLabel()).isEqualTo("규칙 1");
        assertThat(all.groups().get(0).actionText()).isEqualTo("할 일 1");
        // 상태별 수는 상태의 차례대로이고 0 인 상태는 없다.
        assertThat(all.groups().get(0).countsByStatus()).containsExactly(Map.entry(ActionStatus.PENDING, 1));
        assertThat(all.groups().get(1).countsByStatus()).containsExactly(Map.entry(ActionStatus.CONFIRMED, 1));
        assertThat(all.groups().get(2).countsByStatus()).containsExactly(Map.entry(ActionStatus.DONE, 1));
        // 상태로 거르면 그 상태의 조치만 센다: 조치가 하나도 남지 않는 묶음은 빠진다.
        ActionGroupPage pending = records.packActionGroups("d-groups", ActionStatus.PENDING, null, ActionAssigneeFilter.ANY, 0, 50);
        assertThat(pending.groups()).extracting(ActionGroup::ruleNo).containsExactly("0001");
        assertThat(pending.total()).isEqualTo(1);
        // 나눠 받은 것을 이으면 한 번에 받은 것과 같다.
        assertThat(records.packActionGroups("d-groups", null, null, ActionAssigneeFilter.ANY, 0, 2).groups())
            .isEqualTo(all.groups().subList(0, 2));
        assertThat(records.packActionGroups("d-groups", null, null, ActionAssigneeFilter.ANY, 2, 2).groups())
            .isEqualTo(all.groups().subList(2, 3));
        assertThat(records.packActionGroups("d-groups", null, "d-groups-ev", ActionAssigneeFilter.UNASSIGNED, 0, 50).total()).isEqualTo(3);
        assertThat(records.packActionGroups("d-groups", null, "없는 변동", ActionAssigneeFilter.ANY, 0, 50).groups()).isEmpty();
        // 조치의 목록을 규칙 번호로 거른다: 묶음을 펼칠 때 쓴다.
        assertThat(records.packActions("d-groups", null, "d-groups-ev", ActionAssigneeFilter.ANY, "0002", 0, 50).actions())
            .extracting(Action::id).containsExactly(made.get(1).id());
        assertThat(records.packActions("d-groups", null, null, ActionAssigneeFilter.ANY, "9999", 0, 50).total()).isZero();
    }

    /** 조치를 그 상태로 데려간다. 남긴 이력의 수를 돌려준다. */
    private int bring(String id, ActionStatus status) {
        switch (status) {
            case PENDING -> {
                return 0;
            }
            case CONFIRMED -> decisions.confirm(id, "officer-1", null, WHEN);
            case ON_HOLD -> decisions.hold(id, "officer-1", "기다린다", WHEN);
            case REJECTED -> decisions.reject(id, "officer-1", "할 필요가 없다", WHEN);
            case WITHDRAWN -> decisions.withdraw(id, "officer-1", "변동이 잘못 들어왔다", WHEN);
            case DONE -> {
                decisions.confirm(id, "officer-1", null, WHEN);
                decisions.complete(id, "officer-1", null, WHEN.plusSeconds(1));
                return 2;
            }
        }
        return 1;
    }

    private static void assertField(org.assertj.core.api.ThrowableAssert.ThrowingCallable call,
            ActionDecisionInputException.Field field) {
        assertThatThrownBy(call).isInstanceOf(ActionDecisionInputException.class)
            // 지금까지처럼 IllegalArgumentException 으로도 잡힌다.
            .isInstanceOf(IllegalArgumentException.class)
            .satisfies(e -> assertThat(((ActionDecisionInputException) e).field()).isEqualTo(field));
    }

    // ── 도우미 ──────────────────────────────────────────────────

    /** 지어낸 Pack 에 변동 하나를 처리해 대기인 조치를 만든다. 규칙마다 조치 하나다. */
    private List<Action> actions(String packId, int count) {
        EntityRef start = new EntityRef(packId, "Base", "B-1");
        relations.saveEntity(start, AT);
        List<RuleDefinition> rules = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            rules.add(new RuleDefinition(String.format("%04d", i), "규칙 " + i, 1, List.of(RuleChangeKind.values()),
                    RuleSubject.CHANGE_TARGET, "Base", List.of(), "할 일 " + i, 7));
        }
        PackDefinition pack = new PackDefinition(packId, "이름표", 3, AT,
                List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null)), List.of(), List.of(), List.of(), List.of(),
                rules);
        ActionGeneration generation = generator.generate(pack,
                new RuleChange(packId + "-ev", RuleChangeKind.CHANGED, start.id(), List.of(start.id()), D),
                new BasisEdition("src", 2),
                impact.impactScope(new ImpactRequest(List.of(start.id()), List.of(D.minusDays(1), D),
                        Map.<String, ImpactDirection>of(), 3)),
                3, CREATED);
        assertThat(generation.actions()).hasSize(count);
        return generation.actions();
    }
}
