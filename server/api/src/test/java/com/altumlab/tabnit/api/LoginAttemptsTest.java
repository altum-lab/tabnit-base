package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

/** 보낸 주소마다의 로그인 시도의 한도 (D2 AD-588, 카드 E-41). 저장소 없이 본다: 때는 시험이 준다. */
class LoginAttemptsTest {

	private static final Instant START = Instant.parse("2026-12-08T00:00:00Z");

	@Test
	void 실패가_한도에_닿으면_막고_세는_시간이_지나면_푼다() {
		LoginAttempts attempts = new LoginAttempts(3, Duration.ofMinutes(5));
		assertThat(attempts.limited("a", START)).isFalse();
		attempts.failed("a", START);
		attempts.failed("a", START.plusSeconds(10));
		assertThat(attempts.limited("a", START.plusSeconds(20))).isFalse();
		attempts.failed("a", START.plusSeconds(20));
		assertThat(attempts.limited("a", START.plusSeconds(21))).isTrue();
		// 다른 주소는 따로 센다.
		assertThat(attempts.limited("b", START.plusSeconds(21))).isFalse();
		// 첫 실패에서 5분이 되는 때에 그 실패를 잊는다 (그 때 포함).
		assertThat(attempts.limited("a", START.plusSeconds(299))).isTrue();
		assertThat(attempts.limited("a", START.plusSeconds(300))).isFalse();
		// 모두 지나면 처음부터 센다.
		assertThat(attempts.limited("a", START.plusSeconds(1000))).isFalse();
		attempts.failed("a", START.plusSeconds(1000));
		assertThat(attempts.limited("a", START.plusSeconds(1001))).isFalse();
	}

	@Test
	void 한도가_0_이면_세지_않고_주소를_모르면_막지_않는다() {
		LoginAttempts off = new LoginAttempts(0, Duration.ofMinutes(5));
		for (int i = 0; i < 100; i++) {
			off.failed("a", START);
		}
		assertThat(off.limited("a", START)).isFalse();
		LoginAttempts on = new LoginAttempts(1, Duration.ofMinutes(5));
		on.failed(null, START);
		assertThat(on.limited(null, START)).isFalse();
	}

	@Test
	void 기억하는_주소의_수에_한도가_있어_오래_전에_본_주소부터_잊는다() {
		LoginAttempts attempts = new LoginAttempts(1, Duration.ofHours(1));
		for (int i = 0; i <= LoginAttempts.MAX_ADDRESSES; i++) {
			attempts.failed("주소-" + i, START.plusMillis(i));
		}
		Instant now = START.plusSeconds(60);
		assertThat(attempts.limited("주소-0", now)).as("가장 오래 전의 주소는 잊었다").isFalse();
		assertThat(attempts.limited("주소-" + LoginAttempts.MAX_ADDRESSES, now)).isTrue();
	}

	@Test
	void 틀린_설정은_무엇이_틀렸는지_알린다() {
		assertThatThrownBy(() -> new LoginAttempts(-1, Duration.ofMinutes(5))).isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("tabnit.login.max-failures-per-address");
		assertThatThrownBy(() -> new LoginAttempts(3, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
	}
}
