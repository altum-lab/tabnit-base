package com.altumlab.tabnit.api;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 지금 돌고 있는 일의 수 (API 의 요청, 예약한 수집의 주기). 복원이 쓰던 데이터베이스를 바꿔 끼우기 전에, 돌고 있는 일이
 * 끝나기를 기다리는 데 쓴다 (D2 AD-589, 카드 E-42): 끼우는 사이에 쓴 것은 말없이 사라지기 때문이다.
 *
 * <p>멈춘 동안에는 새 일이 들어오지 못한다 ({@link #tryEnter} 가 거짓). 이미 들어온 일은 끝까지 돈다.
 */
final class ApiActivity {

	private final AtomicInteger active = new AtomicInteger();

	private final AtomicBoolean paused = new AtomicBoolean();

	/**
	 * 일을 시작한다. 멈춘 동안이면 시작하지 못한다.
	 *
	 * @return 시작했으면 참. 참이면 끝날 때 {@link #leave} 를 꼭 부른다
	 */
	boolean tryEnter() {
		// 먼저 세고 나서 멈췄는지 본다: 멈추는 쪽이 "멈춤을 적은 뒤에 센 수"만 기다리면 빠지는 일이 없다.
		this.active.incrementAndGet();
		if (this.paused.get()) {
			this.active.decrementAndGet();
			return false;
		}
		return true;
	}

	/** 멈춘 동안에도 세기만 한다 (복원의 요청 자신처럼, 멈춘 뒤에도 끝까지 가야 하는 일). */
	void enter() {
		this.active.incrementAndGet();
	}

	void leave() {
		this.active.decrementAndGet();
	}

	/** 새 일을 받지 않는다. */
	void pause() {
		this.paused.set(true);
	}

	void resume() {
		this.paused.set(false);
	}

	/** 지금 돌고 있는 일의 수. */
	int active() {
		return this.active.get();
	}

	/**
	 * 돌고 있는 일이 그 수 이하가 되기를 기다린다.
	 *
	 * @param allowed 남아 있어도 되는 수 (기다리는 쪽 자신)
	 * @return 한도 안에 그렇게 됐으면 참
	 */
	boolean awaitAtMost(int allowed, Duration limit) {
		long until = System.nanoTime() + limit.toNanos();
		while (this.active.get() > allowed) {
			if (System.nanoTime() - until >= 0) {
				return false;
			}
			try {
				Thread.sleep(50);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
		return true;
	}
}
