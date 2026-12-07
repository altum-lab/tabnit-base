package com.altumlab.tabnit.api;

import java.util.List;
import org.springframework.http.HttpStatus;

/**
 * 등록하려는 개체가 Pack 의 제약을 어긴다 (D7 4절 "개체 등록", D2 AD-476). 400 `CONSTRAINT_VIOLATION` 으로 답하고,
 * 어긴 것을 모두 `violations` 에 담는다. 아무것도 넣지 않았다.
 */
class ConstraintViolationProblem extends ApiProblemException {

	private static final long serialVersionUID = 1L;

	private final transient List<Violation> violations;

	/**
	 * 어긴 것 하나 (규격의 EntityRegistrationViolation).
	 *
	 * @param attribute 어긴 속성의 이름. 속성에 건 제약이 아니면 null
	 * @param value 걸린 값. 값이 없어서 어긴 것이면 null
	 * @param constraintKind 제약의 종류 (예: MinInclusive, MinCount)
	 * @param constraintName 그 제약이 딸린, 이름 있는 제약의 이름. 없으면 null
	 * @param message 알리는 문구
	 */
	record Violation(String attribute, String value, String constraintKind, String constraintName, String message,
			boolean masked) {
	}

	ConstraintViolationProblem(String field, String detail, List<Violation> violations) {
		super(HttpStatus.BAD_REQUEST, "CONSTRAINT_VIOLATION", field, detail);
		this.violations = List.copyOf(violations);
	}

	List<Violation> violations() {
		return this.violations;
	}

}
