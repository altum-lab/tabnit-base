package com.altumlab.tabnit.api;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * 밖의 시스템이 쓰는 토큰의 값을 만든다 (D7 9절 "밖의 시스템이 쓰는 토큰", D2 AD-488).
 *
 * <p>값은 암호에 쓰는 무작위 256비트다. 앞에 {@value #PREFIX} 를 붙여, 값이 어디엔가 잘못 적혔을 때 이 제품의 토큰인 것을
 * 알아볼 수 있게 한다. 값은 엔진의 결과에 닿지 않는다: 누가 불렀는지를 가리는 데만 쓴다. 저장은 common 이 해시로만 한다.
 */
class ApiTokenSecrets {

	static final String PREFIX = "tbn_";

	private static final int BYTES = 32;

	private final SecureRandom random = new SecureRandom();

	/** 새 값. 부를 때마다 다르다. */
	String next() {
		byte[] bytes = new byte[BYTES];
		this.random.nextBytes(bytes);
		return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}
}
