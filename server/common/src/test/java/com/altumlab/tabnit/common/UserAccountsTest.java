package com.altumlab.tabnit.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * E-02 (common 쪽): 사용자 계정과 로그인의 판단.
 *
 * <p>비밀번호는 해시로만 저장한다. 잇달아 여러 번 틀리면 잠시 막는다 (D2 AD-264, AD-265).
 * 현재 시각을 읽지 않는다: 지금이 언제인지는 밖에서 받는다. 아이디와 비밀번호는 모두 시험용으로 지어낸 값이다.
 */
class UserAccountsTest {

    private static final Instant T0 = Instant.parse("2026-06-01T09:00:00Z");

    /** 시험용으로 지어낸 비밀번호. 실제 계정의 것이 아니다. */
    private static final String PASSWORD = "지어낸-시험용-비밀번호-1";

    private static final String WRONG = "틀린-시험용-비밀번호-9";

    private final JdbcTemplate jdbc = new JdbcTemplate(CommonTestDatabase.dataSource());

    /** 잇달아 5번 틀리면 15분 막는다. */
    private final UserAccounts accounts = new UserAccounts(CommonTestDatabase.dataSource(), 5, Duration.ofMinutes(15));

    // ── 계정 ─────────────────────────────────────────────────────

    @Test
    void 계정을_만들면_비밀번호는_해시로만_저장되고_맞는_비밀번호로_로그인된다() {
        UserAccount created = accounts.create("u-basic", PASSWORD, TestRoles.OFFICER, T0);

        assertThat(created).isEqualTo(new UserAccount("u-basic", TestRoles.OFFICER));
        assertThat(accounts.find("u-basic")).contains(created);
        // 저장된 값은 평문이 아니고, 어떤 방식의 해시인지가 함께 적혀 있다.
        String stored = jdbc.queryForObject("select password_hash from app_user where login_id = ?", String.class, "u-basic");
        assertThat(stored).startsWith("{bcrypt}").doesNotContain(PASSWORD);
        LoginAttempt attempt = accounts.authenticate("u-basic", PASSWORD, T0.plusSeconds(60));
        assertThat(attempt.outcome()).isEqualTo(LoginAttempt.Outcome.SUCCEEDED);
        assertThat(attempt.account()).isEqualTo(created);
        // 같은 비밀번호라도 계정마다 해시가 다르다.
        accounts.create("u-basic-2", PASSWORD, TestRoles.ADMIN, T0);
        assertThat(jdbc.queryForObject("select password_hash from app_user where login_id = ?", String.class, "u-basic-2"))
            .isNotEqualTo(stored);
        assertThat(accounts.find("u-basic-2").orElseThrow().roles()).isEqualTo(TestRoles.ADMIN);
        assertThat(accounts.find("u-없는-사람")).isEmpty();
    }

    @Test
    void 아이디의_목록은_글자_코드_순이고_아이디만_준다() {
        accounts.create("u-list-b", PASSWORD, TestRoles.OFFICER, T0);
        accounts.create("u-list-a", PASSWORD, TestRoles.ADMIN, T0);
        accounts.create("u-list-10", PASSWORD, TestRoles.OFFICER, T0);

        java.util.List<String> ids = accounts.loginIds();

        // 다른 시험이 만든 계정도 함께 있다. 차례는 글자 코드 순이고 겹치지 않는다.
        assertThat(ids).contains("u-list-10", "u-list-a", "u-list-b").doesNotHaveDuplicates().isSorted();
        assertThat(ids.indexOf("u-list-10")).isLessThan(ids.indexOf("u-list-a"));
        assertThat(accounts.loginIds()).isEqualTo(ids);
    }

    @Test
    void 틀린_비밀번호와_없는_아이디는_같은_결과이고_계정이_있는지_알_수_없다() {
        accounts.create("u-wrong", PASSWORD, TestRoles.OFFICER, T0);

        LoginAttempt wrongPassword = accounts.authenticate("u-wrong", WRONG, T0);
        LoginAttempt unknown = accounts.authenticate("u-wrong-없음", PASSWORD, T0);

        assertThat(wrongPassword.outcome()).isEqualTo(LoginAttempt.Outcome.FAILED);
        assertThat(wrongPassword.account()).isNull();
        assertThat(unknown).isEqualTo(wrongPassword);
        // 없는 아이디로 로그인하려 해도 계정이 생기지 않는다.
        assertThat(accounts.find("u-wrong-없음")).isEmpty();
    }

    @Test
    void 같은_아이디로_다시_만들거나_규칙에_맞지_않는_아이디와_비밀번호는_거부한다() {
        accounts.create("u-rules", PASSWORD, TestRoles.OFFICER, T0);

        assertThatThrownBy(() -> accounts.create("u-rules", PASSWORD, TestRoles.ADMIN, T0))
            .isInstanceOf(UserAccountRejectedException.class)
            .hasMessageContaining("u-rules");
        // 앞의 계정은 그대로다.
        assertThat(accounts.find("u-rules").orElseThrow().roles()).isEqualTo(TestRoles.OFFICER);
        // 아이디: 영어 소문자나 숫자로 시작하고 영어 소문자, 숫자, 점, 밑줄, 붙임표만. 3자에서 50자.
        for (String bad : List.of("ab", "A-upper", "-start", "has space", "한글아이디", "a".repeat(51), "a\u0000b")) {
            assertThatThrownBy(() -> accounts.create(bad, PASSWORD, TestRoles.OFFICER, T0))
                .as(bad)
                .isInstanceOf(UserAccountRejectedException.class)
                .hasMessageContaining("아이디");
        }
        accounts.create("a1.b_c-d", PASSWORD, TestRoles.OFFICER, T0);
        accounts.create("u" + "9".repeat(49), PASSWORD, TestRoles.OFFICER, T0);
        // 비밀번호: 12자 이상 (글자의 수), 72바이트 이하.
        assertThatThrownBy(() -> accounts.create("u-short", "열한글자비밀번호입니다".substring(0, 11), TestRoles.OFFICER, T0))
            .isInstanceOf(UserAccountRejectedException.class)
            .hasMessageContaining("12");
        accounts.create("u-twelve", "열두글자인비밀번호입니다", TestRoles.OFFICER, T0);
        assertThat(accounts.authenticate("u-twelve", "열두글자인비밀번호입니다", T0).outcome())
            .isEqualTo(LoginAttempt.Outcome.SUCCEEDED);
        accounts.create("u-72", "a".repeat(72), TestRoles.OFFICER, T0);
        assertThatThrownBy(() -> accounts.create("u-73", "a".repeat(73), TestRoles.OFFICER, T0))
            .isInstanceOf(UserAccountRejectedException.class)
            .hasMessageContaining("72");
        // 한글 25자는 75바이트다.
        assertThatThrownBy(() -> accounts.create("u-ko", "가".repeat(25), TestRoles.OFFICER, T0))
            .isInstanceOf(UserAccountRejectedException.class);
        assertThatThrownBy(() -> accounts.create("u-nul", "비밀번호에-널-글자\u0000-들어감", TestRoles.OFFICER, T0))
            .isInstanceOf(UserAccountRejectedException.class);
        // 거부한 문구에 비밀번호를 담지 않는다.
        assertThatThrownBy(() -> accounts.create("u-leak", "짧은비밀", TestRoles.OFFICER, T0))
            .isInstanceOf(UserAccountRejectedException.class)
            .satisfies(e -> assertThat(e.getMessage()).doesNotContain("짧은비밀"));
        assertThat(accounts.find("u-short")).isEmpty();
        assertThatThrownBy(() -> accounts.create(null, PASSWORD, TestRoles.OFFICER, T0)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> accounts.create("u-null", null, TestRoles.OFFICER, T0)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> accounts.create("u-null", PASSWORD, null, T0)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> accounts.create("u-null", PASSWORD, TestRoles.OFFICER, null))
            .isInstanceOf(NullPointerException.class);
    }

    // ── 여러 번 틀렸을 때 ───────────────────────────────────────────

    @Test
    void 잇달아_다섯_번_틀리면_막히고_막힌_동안에는_맞는_비밀번호도_받지_않는다() {
        accounts.create("u-lock", PASSWORD, TestRoles.OFFICER, T0);

        for (int i = 1; i <= 4; i++) {
            assertThat(accounts.authenticate("u-lock", WRONG, T0.plusSeconds(i)).outcome())
                .isEqualTo(LoginAttempt.Outcome.FAILED);
        }
        // 다섯 번째 틀린 순간에 막힌다.
        Instant fifth = T0.plusSeconds(5);
        assertThat(accounts.authenticate("u-lock", WRONG, fifth).outcome()).isEqualTo(LoginAttempt.Outcome.FAILED);

        LoginAttempt locked = accounts.authenticate("u-lock", PASSWORD, fifth.plusSeconds(1));
        assertThat(locked.outcome()).isEqualTo(LoginAttempt.Outcome.LOCKED);
        assertThat(locked.account()).isNull();
        assertThat(locked.lockedUntil()).isEqualTo(fifth.plus(Duration.ofMinutes(15)));
        // 막힌 동안의 시도는 막힌 시간을 늘리지 않는다.
        assertThat(accounts.authenticate("u-lock", WRONG, fifth.plus(Duration.ofMinutes(14))).lockedUntil())
            .isEqualTo(fifth.plus(Duration.ofMinutes(15)));
        // 끝나는 때 바로 직전까지 막혀 있고, 그때부터 풀린다.
        assertThat(accounts.authenticate("u-lock", PASSWORD, fifth.plus(Duration.ofMinutes(15)).minusMillis(1)).outcome())
            .isEqualTo(LoginAttempt.Outcome.LOCKED);
        assertThat(accounts.authenticate("u-lock", PASSWORD, fifth.plus(Duration.ofMinutes(15))).outcome())
            .isEqualTo(LoginAttempt.Outcome.SUCCEEDED);
    }

    @Test
    void 로그인에_성공하면_틀린_횟수가_처음으로_돌아가고_풀린_뒤에는_다시_다섯_번을_센다() {
        accounts.create("u-reset", PASSWORD, TestRoles.OFFICER, T0);
        for (int i = 0; i < 4; i++) {
            accounts.authenticate("u-reset", WRONG, T0);
        }
        assertThat(accounts.authenticate("u-reset", PASSWORD, T0).outcome()).isEqualTo(LoginAttempt.Outcome.SUCCEEDED);
        // 앞의 네 번은 잊는다. 다시 네 번 틀려도 막히지 않는다.
        for (int i = 0; i < 4; i++) {
            assertThat(accounts.authenticate("u-reset", WRONG, T0).outcome()).isEqualTo(LoginAttempt.Outcome.FAILED);
        }
        assertThat(accounts.authenticate("u-reset", PASSWORD, T0).outcome()).isEqualTo(LoginAttempt.Outcome.SUCCEEDED);

        // 막혔다가 풀린 뒤에도 처음부터 센다: 네 번 틀려도 막히지 않고 다섯 번째에 다시 막힌다.
        for (int i = 0; i < 5; i++) {
            accounts.authenticate("u-reset", WRONG, T0);
        }
        Instant after = T0.plus(Duration.ofMinutes(15));
        for (int i = 0; i < 4; i++) {
            assertThat(accounts.authenticate("u-reset", WRONG, after).outcome()).isEqualTo(LoginAttempt.Outcome.FAILED);
        }
        assertThat(accounts.authenticate("u-reset", PASSWORD, after).outcome()).isEqualTo(LoginAttempt.Outcome.SUCCEEDED);
    }

    @Test
    void 틀린_시도가_함께_몰려도_횟수를_빠뜨리지_않는다() throws Exception {
        accounts.create("u-race", PASSWORD, TestRoles.OFFICER, T0);
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<LoginAttempt.Outcome>> futures = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                futures.add(pool.submit(() -> {
                    go.await();
                    return accounts.authenticate("u-race", WRONG, T0).outcome();
                }));
            }
            go.countDown();
            for (Future<LoginAttempt.Outcome> future : futures) {
                assertThat(future.get()).isEqualTo(LoginAttempt.Outcome.FAILED);
            }
        }
        finally {
            pool.shutdownNow();
        }
        // 다섯 번이 모두 세어져 막혀 있다.
        assertThat(accounts.authenticate("u-race", PASSWORD, T0.plusSeconds(1)).outcome())
            .isEqualTo(LoginAttempt.Outcome.LOCKED);
    }

    @Test
    void 어떤_시도든_해시를_꼭_한_번_견준다_걸린_시간으로_계정이_있는지와_막혔는지를_알_수_없다() {
        java.util.concurrent.atomic.AtomicInteger compared = new java.util.concurrent.atomic.AtomicInteger();
        org.springframework.security.crypto.password.PasswordEncoder real = org.springframework.security.crypto.factory.PasswordEncoderFactories
            .createDelegatingPasswordEncoder();
        org.springframework.security.crypto.password.PasswordEncoder counting = new org.springframework.security.crypto.password.PasswordEncoder() {
            @Override
            public String encode(CharSequence raw) {
                return real.encode(raw);
            }

            @Override
            public boolean matches(CharSequence raw, String encoded) {
                compared.incrementAndGet();
                return real.matches(raw, encoded);
            }
        };
        UserAccounts counted = new UserAccounts(CommonTestDatabase.dataSource(), 2, Duration.ofMinutes(15), counting);
        counted.create("u-time", PASSWORD, TestRoles.OFFICER, T0);
        String tooLong = "a".repeat(73);

        // 맞는 비밀번호, 틀린 비밀번호, 저장할 수 없는 비밀번호(너무 김, 널 글자), 없는 아이디, 규칙에 맞지 않는 아이디.
        String[][] attempts = { { "u-time", PASSWORD }, { "u-time", WRONG }, { "u-time", PASSWORD }, { "u-time", tooLong },
                { "u-time", PASSWORD }, { "u-time", "x\u0000y" }, { "u-time", PASSWORD }, { "u-time-none", PASSWORD },
                { "u-time-none", tooLong }, { "잘못된 아이디", PASSWORD }, { "잘못된 아이디", tooLong } };
        for (String[] attempt : attempts) {
            compared.set(0);
            counted.authenticate(attempt[0], attempt[1], T0);
            assertThat(compared.get()).as(attempt[0] + " / " + attempt[1].length() + "자").isEqualTo(1);
        }
        // 너무 긴 비밀번호는 앞 72바이트가 맞아도 맞는 것이 아니다.
        counted.create("u-time-72", "b".repeat(72), TestRoles.OFFICER, T0);
        assertThat(counted.authenticate("u-time-72", "b".repeat(73), T0).outcome()).isEqualTo(LoginAttempt.Outcome.FAILED);
        // 막힌 계정도 같다.
        counted.authenticate("u-time", WRONG, T0);
        counted.authenticate("u-time", WRONG, T0);
        for (String password : new String[] { PASSWORD, WRONG, tooLong }) {
            compared.set(0);
            assertThat(counted.authenticate("u-time", password, T0.plusSeconds(1)).outcome())
                .isEqualTo(LoginAttempt.Outcome.LOCKED);
            assertThat(compared.get()).isEqualTo(1);
        }
    }

    @Test
    void 막는_횟수와_시간은_정한_값을_따르고_틀린_값은_받지_않는다() {
        UserAccounts strict = new UserAccounts(CommonTestDatabase.dataSource(), 2, Duration.ofSeconds(30));
        strict.create("u-config", PASSWORD, TestRoles.OFFICER, T0);

        strict.authenticate("u-config", WRONG, T0);
        strict.authenticate("u-config", WRONG, T0);

        assertThat(strict.authenticate("u-config", PASSWORD, T0.plusSeconds(29)).outcome())
            .isEqualTo(LoginAttempt.Outcome.LOCKED);
        assertThat(strict.authenticate("u-config", PASSWORD, T0.plusSeconds(30)).outcome())
            .isEqualTo(LoginAttempt.Outcome.SUCCEEDED);
        assertThatThrownBy(() -> new UserAccounts(CommonTestDatabase.dataSource(), 0, Duration.ofMinutes(1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new UserAccounts(CommonTestDatabase.dataSource(), 5, Duration.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new UserAccounts(null, 5, Duration.ofMinutes(1))).isInstanceOf(NullPointerException.class);
        // 로그인의 빈 값과 아주 긴 값은 예외가 아니라 실패다 (아무 글자나 들어온다).
        assertThat(strict.authenticate("", "", T0).outcome()).isEqualTo(LoginAttempt.Outcome.FAILED);
        assertThat(strict.authenticate("u-config-x", "가".repeat(5000), T0).outcome()).isEqualTo(LoginAttempt.Outcome.FAILED);
        assertThat(strict.authenticate("a\u0000b", "x\u0000y", T0).outcome()).isEqualTo(LoginAttempt.Outcome.FAILED);
        assertThatThrownBy(() -> strict.authenticate(null, PASSWORD, T0)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> strict.authenticate("u-config", null, T0)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> strict.authenticate("u-config", PASSWORD, null)).isInstanceOf(NullPointerException.class);
    }

    // ── 계정 관리: 막힘 풀기와 비밀번호 바꾸기 (E-18, D2 AD-320, AD-346) ─────────────

    @Test
    void 막힌_계정을_풀면_바로_로그인할_수_있고_틀린_횟수도_처음으로_돌아간다() {
        accounts.create("u-unlock", PASSWORD, TestRoles.OFFICER, T0);
        for (int i = 0; i < 5; i++) {
            accounts.authenticate("u-unlock", WRONG, T0.plusSeconds(i));
        }
        assertThat(accounts.authenticate("u-unlock", PASSWORD, T0.plusSeconds(10)).outcome())
            .isEqualTo(LoginAttempt.Outcome.LOCKED);

        accounts.unlock("u-unlock");

        assertThat(accounts.authenticate("u-unlock", PASSWORD, T0.plusSeconds(11)).outcome())
            .isEqualTo(LoginAttempt.Outcome.SUCCEEDED);
        // 막히지 않았고 몇 번 틀리기만 한 계정도 처음부터 다시 센다. 풀려 있는 계정을 풀어도 된다.
        for (int i = 0; i < 4; i++) {
            accounts.authenticate("u-unlock", WRONG, T0.plusSeconds(20 + i));
        }
        accounts.unlock("u-unlock");
        accounts.unlock("u-unlock");
        for (int i = 0; i < 4; i++) {
            accounts.authenticate("u-unlock", WRONG, T0.plusSeconds(30 + i));
        }
        assertThat(accounts.authenticate("u-unlock", PASSWORD, T0.plusSeconds(40)).outcome())
            .isEqualTo(LoginAttempt.Outcome.SUCCEEDED);
        // 비밀번호와 역할은 그대로다.
        assertThat(accounts.find("u-unlock")).contains(new UserAccount("u-unlock", TestRoles.OFFICER));
    }

    @Test
    void 비밀번호를_바꾸면_새_비밀번호만_받고_막힘도_함께_풀린다() {
        String next = "지어낸-새-비밀번호-2";
        accounts.create("u-change", PASSWORD, TestRoles.ADMIN, T0);
        for (int i = 0; i < 5; i++) {
            accounts.authenticate("u-change", WRONG, T0.plusSeconds(i));
        }

        accounts.changePassword("u-change", next);

        assertThat(accounts.authenticate("u-change", PASSWORD, T0.plusSeconds(10)).outcome())
            .isEqualTo(LoginAttempt.Outcome.FAILED);
        assertThat(accounts.authenticate("u-change", next, T0.plusSeconds(11)).outcome())
            .isEqualTo(LoginAttempt.Outcome.SUCCEEDED);
        // 해시로만 저장되고 역할은 그대로다.
        String stored = jdbc.queryForObject("select password_hash from app_user where login_id = ?", String.class, "u-change");
        assertThat(stored).startsWith("{bcrypt}").doesNotContain(next);
        assertThat(accounts.find("u-change")).contains(new UserAccount("u-change", TestRoles.ADMIN));
    }

    @Test
    void 없는_아이디와_규칙에_맞지_않는_비밀번호는_거부하고_아무것도_바꾸지_않는다() {
        accounts.create("u-keep", PASSWORD, TestRoles.OFFICER, T0);

        assertThatThrownBy(() -> accounts.unlock("u-없는-아이디")).isInstanceOf(UserAccountRejectedException.class);
        assertThatThrownBy(() -> accounts.unlock("u-none")).isInstanceOf(UserAccountRejectedException.class)
            .hasMessageContaining("u-none");
        assertThatThrownBy(() -> accounts.changePassword("u-none", PASSWORD)).isInstanceOf(UserAccountRejectedException.class);
        // 만들 때와 같은 규칙이다: 너무 짧은 것, 너무 긴 것, 쓸 수 없는 글자. 문구에 비밀번호가 없다.
        for (String bad : new String[] { "짧은-비밀", "가".repeat(25), "지어낸-비밀번호\u0000-123" }) {
            assertThatThrownBy(() -> accounts.changePassword("u-keep", bad)).isInstanceOf(UserAccountRejectedException.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(bad));
        }
        assertThatThrownBy(() -> accounts.changePassword("u-keep", null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> accounts.unlock(null)).isInstanceOf(NullPointerException.class);

        assertThat(accounts.authenticate("u-keep", PASSWORD, T0.plusSeconds(1)).outcome())
            .isEqualTo(LoginAttempt.Outcome.SUCCEEDED);
    }

    // ── E-28: 사용자 관리 (D2 AD-459) ───────────────────────────────────

    private static final String NEW_PASSWORD = "새로-정한-시험용-비밀번호-2";

    @Test
    void 관리자가_만든_계정은_처음_로그인한_뒤_비밀번호를_바꿔야_하고_스스로_바꾸면_풀린다() {
        UserAccount created = accounts.createByAdmin("m-temp", PASSWORD, TestRoles.OFFICER, T0);
        assertThat(created).isEqualTo(new UserAccount("m-temp", TestRoles.OFFICER));
        UserAccountState state = accounts.state("m-temp").orElseThrow();
        assertThat(state.mustChangePassword()).isTrue();
        assertThat(state.active()).isTrue();
        // 임시 비밀번호로 로그인은 된다. 바꿔야 하는지는 상태에 있다.
        assertThat(accounts.authenticate("m-temp", PASSWORD, T0).outcome()).isEqualTo(LoginAttempt.Outcome.SUCCEEDED);

        // 지금의 비밀번호가 틀리면, 새 비밀번호가 지금 것과 같으면, 규칙에 맞지 않으면 바꾸지 않는다.
        assertThatThrownBy(() -> accounts.changeOwnPassword("m-temp", WRONG, NEW_PASSWORD, T0))
            .isInstanceOf(UserAccountRejectedException.class).hasMessageContaining("지금의 비밀번호");
        assertThatThrownBy(() -> accounts.changeOwnPassword("m-temp", PASSWORD, PASSWORD, T0))
            .isInstanceOf(UserAccountRejectedException.class).hasMessageContaining("다른");
        assertThatThrownBy(() -> accounts.changeOwnPassword("m-temp", PASSWORD, "짧다", T0))
            .isInstanceOf(UserAccountRejectedException.class);
        assertThat(accounts.state("m-temp").orElseThrow()).isEqualTo(state);

        int newEpoch = accounts.changeOwnPassword("m-temp", PASSWORD, NEW_PASSWORD, T0.plusSeconds(1));
        // 바꾼 그 로그인이 이어 갈 세대를 돌려준다: 바꾼 것과 함께 읽은 값이다.
        assertThat(newEpoch).isEqualTo(state.sessionEpoch() + 1);
        // 로그인도 그때의 세대를 함께 준다.
        assertThat(accounts.authenticate("m-temp", NEW_PASSWORD, T0.plusSeconds(1)).sessionEpoch()).isEqualTo(newEpoch);

        UserAccountState changed = accounts.state("m-temp").orElseThrow();
        assertThat(changed.mustChangePassword()).isFalse();
        // 비밀번호가 바뀌면 앞서 열린 로그인은 끝난다: 로그인의 세대가 오른다.
        assertThat(changed.sessionEpoch()).isEqualTo(state.sessionEpoch() + 1);
        assertThat(accounts.authenticate("m-temp", PASSWORD, T0.plusSeconds(2)).outcome()).isEqualTo(LoginAttempt.Outcome.FAILED);
        assertThat(accounts.authenticate("m-temp", NEW_PASSWORD, T0.plusSeconds(3)).outcome())
            .isEqualTo(LoginAttempt.Outcome.SUCCEEDED);
        // 예외의 문구에 비밀번호가 없다.
        assertThatThrownBy(() -> accounts.changeOwnPassword("m-temp", WRONG, PASSWORD, T0))
            .hasMessageNotContaining(WRONG).hasMessageNotContaining(PASSWORD);
        // 명령으로 만든 계정은 바꾸라고 하지 않는다.
        accounts.create("m-command", PASSWORD, TestRoles.ADMIN, T0);
        assertThat(accounts.state("m-command").orElseThrow().mustChangePassword()).isFalse();
    }

    @Test
    void 지금의_비밀번호를_잇달아_틀리면_로그인처럼_막힌다() {
        accounts.createByAdmin("m-own-lock", PASSWORD, TestRoles.OFFICER, T0);
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> accounts.changeOwnPassword("m-own-lock", WRONG, NEW_PASSWORD, T0))
                .isInstanceOf(UserAccountRejectedException.class);
        }
        // 막힌 뒤에는 맞는 비밀번호로도 바꾸지 못한다.
        assertThatThrownBy(() -> accounts.changeOwnPassword("m-own-lock", PASSWORD, NEW_PASSWORD, T0.plusSeconds(1)))
            .isInstanceOf(UserAccountRejectedException.class);
        assertThat(accounts.authenticate("m-own-lock", PASSWORD, T0.plusSeconds(2)).outcome())
            .isEqualTo(LoginAttempt.Outcome.LOCKED);
    }

    @Test
    void 관리자가_비밀번호를_다시_정하면_그_사람은_다시_바꿔야_하고_막힘이_풀리고_열린_로그인이_끝난다() {
        accounts.create("m-reset", PASSWORD, TestRoles.OFFICER, T0);
        for (int i = 0; i < 5; i++) {
            accounts.authenticate("m-reset", WRONG, T0);
        }
        int before = accounts.state("m-reset").orElseThrow().sessionEpoch();

        accounts.resetPassword("m-reset", NEW_PASSWORD);

        UserAccountState state = accounts.state("m-reset").orElseThrow();
        assertThat(state.mustChangePassword()).isTrue();
        assertThat(state.sessionEpoch()).isEqualTo(before + 1);
        assertThat(accounts.authenticate("m-reset", NEW_PASSWORD, T0.plusSeconds(1)).outcome())
            .isEqualTo(LoginAttempt.Outcome.SUCCEEDED);
        assertThatThrownBy(() -> accounts.resetPassword("m-없는-사람", NEW_PASSWORD)).isInstanceOf(UserAccountRejectedException.class);
        assertThatThrownBy(() -> accounts.resetPassword("m-reset", "짧다")).isInstanceOf(UserAccountRejectedException.class);
    }

    @Test
    void 역할을_바꾸면_열린_로그인이_끝나고_같은_역할로_바꾸는_것은_아무것도_바꾸지_않는다() {
        accounts.create("m-role-admin", PASSWORD, TestRoles.ADMIN, T0);
        accounts.create("m-role", PASSWORD, TestRoles.OFFICER, T0);
        int before = accounts.state("m-role").orElseThrow().sessionEpoch();

        assertThat(accounts.changeRoles("m-role", TestRoles.ADMIN)).isTrue();

        assertThat(accounts.find("m-role").orElseThrow().roles()).isEqualTo(TestRoles.ADMIN);
        assertThat(accounts.state("m-role").orElseThrow().sessionEpoch()).isEqualTo(before + 1);
        assertThat(accounts.changeRoles("m-role", TestRoles.ADMIN)).isFalse();
        assertThat(accounts.state("m-role").orElseThrow().sessionEpoch()).isEqualTo(before + 1);
        assertThatThrownBy(() -> accounts.changeRoles("m-없는-사람", TestRoles.ADMIN)).isInstanceOf(UserAccountRejectedException.class);
    }

    @Test
    void 쓰지_않음으로_바꾼_계정은_로그인하지_못하고_아이디의_목록에서_빠지며_되돌릴_수_있다() {
        accounts.create("m-off-admin", PASSWORD, TestRoles.ADMIN, T0);
        accounts.create("m-off", PASSWORD, TestRoles.OFFICER, T0);
        int before = accounts.state("m-off").orElseThrow().sessionEpoch();

        assertThat(accounts.setActive("m-off", false)).isTrue();

        // 틀린 비밀번호와 같은 결과다: 계정이 있는지, 쓰지 않는지를 알려 주지 않는다.
        assertThat(accounts.authenticate("m-off", PASSWORD, T0)).isEqualTo(accounts.authenticate("m-없는-사람", PASSWORD, T0));
        assertThat(accounts.state("m-off").orElseThrow().active()).isFalse();
        assertThat(accounts.state("m-off").orElseThrow().sessionEpoch()).isEqualTo(before + 1);
        // 담당자로 고를 사람의 목록에서 빠진다. 계정은 남아 있다 (이력의 아이디가 가리킨다).
        assertThat(accounts.loginIds()).doesNotContain("m-off").contains("m-off-admin");
        assertThat(accounts.find("m-off")).isPresent();
        assertThat(accounts.setActive("m-off", false)).isFalse();
        // 쓰지 않는 계정의 비밀번호를 스스로 바꾸지 못한다.
        assertThatThrownBy(() -> accounts.changeOwnPassword("m-off", PASSWORD, NEW_PASSWORD, T0))
            .isInstanceOf(UserAccountRejectedException.class);

        assertThat(accounts.setActive("m-off", true)).isTrue();
        assertThat(accounts.authenticate("m-off", PASSWORD, T0).outcome()).isEqualTo(LoginAttempt.Outcome.SUCCEEDED);
        assertThat(accounts.loginIds()).contains("m-off");
    }

    @Test
    void 쓰는_관리자가_한_사람뿐이면_그_사람의_역할을_내리거나_쓰지_않음으로_바꾸지_못한다() {
        // 이 시험의 저장소에는 다른 시험이 만든 관리자가 있을 수 있다: 이 시험만의 저장소 대신, 다른 관리자를 모두
        // 쓰지 않음으로 둔 뒤에 본다. 끝나면 되돌린다.
        accounts.create("m-last-admin", PASSWORD, TestRoles.ADMIN, T0);
        List<String> others = jdbc.queryForList(
                "select u.login_id from app_user u where u.active and u.login_id <> 'm-last-admin' and exists (select 1 from"
                        + " app_user_role r where r.login_id = u.login_id and r.role = 'SYSTEM_OPERATOR')",
                String.class);
        others.forEach(other -> jdbc.update("update app_user set active = false where login_id = ?", other));
        try {
            assertThatThrownBy(() -> accounts.changeRoles("m-last-admin", TestRoles.OFFICER))
                .isInstanceOf(UserAccountRejectedException.class).hasMessageContaining("사용자를 관리");
            assertThatThrownBy(() -> accounts.setActive("m-last-admin", false))
                .isInstanceOf(UserAccountRejectedException.class).hasMessageContaining("사용자를 관리");
            assertThat(accounts.find("m-last-admin").orElseThrow().roles()).isEqualTo(TestRoles.ADMIN);
            assertThat(accounts.state("m-last-admin").orElseThrow().active()).isTrue();
            // 관리자가 하나 더 있으면 된다.
            accounts.create("m-last-admin-2", PASSWORD, TestRoles.ADMIN, T0);
            assertThat(accounts.changeRoles("m-last-admin", TestRoles.OFFICER)).isTrue();
            assertThatThrownBy(() -> accounts.setActive("m-last-admin-2", false)).isInstanceOf(UserAccountRejectedException.class);
        }
        finally {
            others.forEach(other -> jdbc.update("update app_user set active = true where login_id = ?", other));
        }
    }

    @Test
    void 계정의_목록은_아이디의_글자_코드_순이고_비밀번호에_관한_것은_없다() {
        accounts.create("m-list-b", PASSWORD, TestRoles.OFFICER, T0);
        accounts.createByAdmin("m-list-a", PASSWORD, TestRoles.ADMIN, T0.plusSeconds(5));
        accounts.setActive("m-list-b", false);
        for (int i = 0; i < 5; i++) {
            accounts.authenticate("m-list-a", WRONG, T0.plusSeconds(10));
        }

        List<UserAccountDetail> listed = accounts.list().stream().filter(one -> one.loginId().startsWith("m-list-")).toList();

        assertThat(listed).containsExactly(
                new UserAccountDetail("m-list-a", TestRoles.ADMIN, true, true, T0.plusSeconds(10).plus(Duration.ofMinutes(15)),
                        T0.plusSeconds(5)),
                new UserAccountDetail("m-list-b", TestRoles.OFFICER, false, false, null, T0));
        assertThat(accounts.list()).extracting(UserAccountDetail::loginId).isSorted();
        assertThat(listed.toString()).doesNotContain("bcrypt").doesNotContain(PASSWORD);
    }

    // ── E-29 수용 기준: 역할은 권한의 묶음이고 한 사람이 여럿을 갖는다 (D2 AD-470, AD-486) ─────────────

    @Test
    void 역할마다의_권한이_정한_표와_같고_권한의_합은_선언한_차례다() {
        assertThat(Role.DATA_MANAGER.permissions()).containsExactly(Permission.READ, Permission.EDITION_WRITE, Permission.SENSITIVE_READ);
        assertThat(Role.RULE_MANAGER.permissions()).containsExactly(Permission.READ, Permission.PACK_MANAGE, Permission.SENSITIVE_READ);
        assertThat(Role.FIELD_OFFICER.permissions()).containsExactly(Permission.READ, Permission.ACTION_DECIDE, Permission.SENSITIVE_READ);
        assertThat(Role.SYSTEM_OPERATOR.permissions()).containsExactly(Permission.READ, Permission.CHANGE_MANAGE,
                Permission.USER_MANAGE, Permission.AUDIT_READ, Permission.SYSTEM, Permission.SENSITIVE_READ);
        // 모든 역할이 보기와 가린 값 보기 (D2 AD-577)를 갖고, 저장된 것을 바꾸는 권한은 역할 하나에만 있다.
        assertThat(Role.holding(Permission.READ)).containsExactly(Role.values());
        assertThat(Role.holding(Permission.SENSITIVE_READ)).containsExactly(Role.values());
        for (Permission permission : Permission.values()) {
            if (permission != Permission.READ && permission != Permission.SENSITIVE_READ) {
                assertThat(Role.holding(permission)).as(permission.name()).hasSize(1);
            }
        }
        assertThat(Role.permissionsOf(java.util.List.of(Role.FIELD_OFFICER, Role.DATA_MANAGER)))
            .containsExactly(Permission.READ, Permission.EDITION_WRITE, Permission.ACTION_DECIDE, Permission.SENSITIVE_READ);
        assertThat(Role.permissionsOf(Role.ALL)).containsExactly(Permission.values());
        assertThat(Role.permissionsOf(java.util.List.of())).isEmpty();
    }

    @Test
    void 한_사람이_역할을_여럿_갖고_바꾸면_준_역할들이_전부가_된다() {
        accounts.create("r-many-keeper", PASSWORD, Role.ALL, T0);
        UserAccount created = accounts.create("r-many", PASSWORD, java.util.Set.of(Role.SYSTEM_OPERATOR, Role.DATA_MANAGER), T0);
        // 준 차례가 아니라 역할을 선언한 차례로 돈다.
        assertThat(created.roles()).containsExactly(Role.DATA_MANAGER, Role.SYSTEM_OPERATOR);
        assertThat(accounts.find("r-many").orElseThrow().roles()).containsExactly(Role.DATA_MANAGER, Role.SYSTEM_OPERATOR);
        assertThat(accounts.authenticate("r-many", PASSWORD, T0).account().roles())
            .containsExactly(Role.DATA_MANAGER, Role.SYSTEM_OPERATOR);
        int epoch = accounts.state("r-many").orElseThrow().sessionEpoch();

        assertThat(accounts.changeRoles("r-many", java.util.Set.of(Role.RULE_MANAGER))).isTrue();
        assertThat(accounts.state("r-many").orElseThrow().roles()).containsExactly(Role.RULE_MANAGER);
        assertThat(accounts.state("r-many").orElseThrow().sessionEpoch()).isEqualTo(epoch + 1);
        // 같은 역할들로 바꾸는 것은 아무것도 바꾸지 않는다 (준 차례가 달라도).
        accounts.changeRoles("r-many", java.util.Set.of(Role.FIELD_OFFICER, Role.RULE_MANAGER));
        int after = accounts.state("r-many").orElseThrow().sessionEpoch();
        assertThat(accounts.changeRoles("r-many", new java.util.LinkedHashSet<>(java.util.List.of(Role.RULE_MANAGER, Role.FIELD_OFFICER))))
            .isFalse();
        assertThat(accounts.state("r-many").orElseThrow().sessionEpoch()).isEqualTo(after);
        assertThat(accounts.list()).filteredOn(one -> one.loginId().equals("r-many")).singleElement()
            .satisfies(one -> assertThat(one.roles()).containsExactly(Role.RULE_MANAGER, Role.FIELD_OFFICER));
    }

    @Test
    void 역할이_하나도_없는_계정은_만들지도_남기지도_못한다() {
        assertThatThrownBy(() -> accounts.create("r-none", PASSWORD, java.util.Set.of(), T0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(accounts.find("r-none")).isEmpty();
        accounts.create("r-some", PASSWORD, java.util.Set.of(Role.FIELD_OFFICER), T0);
        assertThatThrownBy(() -> accounts.changeRoles("r-some", java.util.Set.of())).isInstanceOf(IllegalArgumentException.class);
        assertThat(accounts.find("r-some").orElseThrow().roles()).containsExactly(Role.FIELD_OFFICER);
    }
}
