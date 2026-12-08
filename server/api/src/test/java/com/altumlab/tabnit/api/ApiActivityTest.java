package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

/** 돌고 있는 일을 세고 멈추는 것 (D2 AD-589, 카드 E-42). */
class ApiActivityTest {

	@Test
	void 멈춘_동안에는_새_일을_받지_않고_돌던_일이_끝나면_기다림이_끝난다() throws Exception {
		ApiActivity activity = new ApiActivity();
		assertThat(activity.tryEnter()).isTrue();
		activity.pause();
		assertThat(activity.tryEnter()).as("멈춘 동안").isFalse();
		assertThat(activity.active()).as("받지 않은 일은 세지 않는다").isEqualTo(1);
		// 돌던 일이 남아 있으면 한도까지 기다리고 거짓이다.
		assertThat(activity.awaitAtMost(0, Duration.ofMillis(120))).isFalse();
		// 다른 쪽에서 그 일이 끝나면 참이다.
		Thread other = new Thread(() -> {
			try {
				Thread.sleep(100);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			activity.leave();
		});
		other.start();
		assertThat(activity.awaitAtMost(0, Duration.ofSeconds(10))).isTrue();
		other.join();
		activity.resume();
		assertThat(activity.tryEnter()).isTrue();
	}
}
