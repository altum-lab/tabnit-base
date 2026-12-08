package com.altumlab.tabnit.api;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 보낸 주소마다의 로그인 시도의 한도 (D7 9절 "로그인의 한도", D2 AD-588, 카드 E-41).
 *
 * <p>계정의 막힘 (틀린 비밀번호 다섯 번에 15분)은 아이디마다다: 아이디를 바꿔 가며 보내는 시도와, 남의 아이디를 계속 막아
 * 두는 시도에는 닿지 않는다. 여기서는 같은 주소에서 온 실패한 시도를 정한 시간 안에 정한 수까지만 받는다. 넘으면 비밀번호를
 * 견주지 않고 거부한다 (해시의 계산과 감사 기록의 줄을 쓰게 하지 못한다).
 *
 * <p>서버의 메모리에만 둔다: 앱이 다시 뜨면 처음부터 센다. 서버가 둘 이상이면 서버마다 센다. 지금이 언제인지는 부르는
 * 쪽이 준다.
 */
@Component
class LoginAttempts {

	/** 기억하는 주소의 수의 한도. 넘으면 가장 오래 전에 본 주소부터 잊는다 (메모리가 끝없이 늘지 않는다). */
	static final int MAX_ADDRESSES = 10_000;

	private final int maxFailures;

	private final Duration window;

	/** 주소마다의 실패한 시도의 때. 마지막으로 본 차례로 둔다. */
	private final LinkedHashMap<String, ArrayDeque<Instant>> failures = new LinkedHashMap<>(16, 0.75f, true);

	/**
	 * @param maxFailures 같은 주소에서 그 시간 안에 받는 실패한 시도의 수. 0 이면 한도를 두지 않는다
	 * @param window 세는 시간
	 */
	LoginAttempts(@Value("${tabnit.login.max-failures-per-address:30}") int maxFailures,
			@Value("${tabnit.login.address-window:5m}") Duration window) {
		if (maxFailures < 0 || window.isNegative() || window.isZero()) {
			throw new IllegalArgumentException("로그인의 한도의 설정이 틀렸습니다: tabnit.login.max-failures-per-address 는 0 이상,"
					+ " tabnit.login.address-window 는 0 보다 길어야 합니다.");
		}
		this.maxFailures = maxFailures;
		this.window = window;
	}

	/** 그 주소가 지금 한도를 넘었는가. 넘었으면 로그인을 시도하지 않고 거부한다. */
	synchronized boolean limited(String address, Instant now) {
		if (this.maxFailures == 0 || address == null) {
			return false;
		}
		ArrayDeque<Instant> seen = this.failures.get(address);
		if (seen == null) {
			return false;
		}
		forget(seen, now);
		if (seen.isEmpty()) {
			this.failures.remove(address);
			return false;
		}
		return seen.size() >= this.maxFailures;
	}

	/** 그 주소에서 온 시도가 실패했다. */
	synchronized void failed(String address, Instant now) {
		if (this.maxFailures == 0 || address == null) {
			return;
		}
		ArrayDeque<Instant> seen = this.failures.computeIfAbsent(address, key -> new ArrayDeque<>());
		forget(seen, now);
		seen.addLast(now);
		Iterator<Map.Entry<String, ArrayDeque<Instant>>> oldest = this.failures.entrySet().iterator();
		while (this.failures.size() > MAX_ADDRESSES && oldest.hasNext()) {
			oldest.next();
			oldest.remove();
		}
	}

	/** 세는 시간이 지난 시도를 잊는다. */
	private void forget(ArrayDeque<Instant> seen, Instant now) {
		Instant from = now.minus(this.window);
		while (!seen.isEmpty() && !seen.peekFirst().isAfter(from)) {
			seen.removeFirst();
		}
	}
}
