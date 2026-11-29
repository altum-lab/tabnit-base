package com.altumlab.tabnit.api;

import com.altumlab.tabnit.rules.ActionStatus;
import java.util.List;

/**
 * 조치에 하는 일 (규격의 ActionDecisionKind, D7 7절, D2 AD-447). 요청의 decision 과 답의 allowedDecisions 에 쓰는 이름이다.
 *
 * <p>일마다 바뀌는 상태가 하나다. 어느 상태에서 무엇을 할 수 있는지는 rules 의 전이의 표({@link ActionStatus#next})가
 * 정한다: 여기서는 이름을 옮길 뿐이다.
 */
enum ActionDecisionKind {

	CONFIRM(ActionStatus.CONFIRMED), COMPLETE(ActionStatus.DONE), HOLD(ActionStatus.ON_HOLD), REJECT(ActionStatus.REJECTED),
	WITHDRAW(ActionStatus.WITHDRAWN);

	private final ActionStatus to;

	/** 틀린 값을 알릴 때 보이는 받는 값의 목록. 선언한 차례대로이고 이름은 rules 의 것이다: "CONFIRM (확정), …". */
	static final String CHOICES = java.util.Arrays.stream(values())
		.map(kind -> kind.name() + " (" + kind.to.label() + ")")
		.collect(java.util.stream.Collectors.joining(", "));

	ActionDecisionKind(ActionStatus to) {
		this.to = to;
	}

	/** 이 일을 하면 조치가 되는 상태. */
	ActionStatus to() {
		return this.to;
	}

	/** 요청의 값에 맞는 일. 없으면 null. 글자 그대로 견준다. */
	static ActionDecisionKind of(String value) {
		for (ActionDecisionKind kind : values()) {
			if (kind.name().equals(value)) {
				return kind;
			}
		}
		return null;
	}

	/** 그 상태의 조치에 할 수 있는 일의 이름. 전이의 표의 차례 그대로다. 끝난 상태면 비어 있다. */
	static List<String> allowedFor(ActionStatus status) {
		return status.next().stream().map(ActionDecisionKind::toward).map(Enum::name).toList();
	}

	private static ActionDecisionKind toward(ActionStatus to) {
		for (ActionDecisionKind kind : values()) {
			if (kind.to == to) {
				return kind;
			}
		}
		throw new IllegalStateException("상태 " + to + " (으)로 바꾸는 일의 이름이 없습니다. ActionDecisionKind 에 더해야 합니다.");
	}
}
