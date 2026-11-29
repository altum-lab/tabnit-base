package com.altumlab.tabnit.api;

import com.altumlab.tabnit.rules.ActionBulkRejectedException;
import java.util.List;

/**
 * 여러 조치를 한 번에 바꾸려다 하나라도 안 되어 모두 하지 않았다 (D7 7절 "묶어 보기", D2 AD-457). 409 로 안 된 조치를
 * 모두 알린다.
 */
class ActionBulkDecisionConflictException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	/** 규격의 ActionBulkDecisionRefusal. */
	record Refusal(String actionId, String reason, String currentStatus, Integer currentRevision, String detail) {
	}

	private final int requested;

	private final transient List<Refusal> refusals;

	ActionBulkDecisionConflictException(ActionBulkRejectedException e) {
		super(e.getMessage());
		this.requested = e.requested();
		this.refusals = e.refusals().stream()
			.map(refusal -> new Refusal(refusal.actionId(), refusal.reason().name(),
					refusal.currentStatus() == null ? null : refusal.currentStatus().name(), refusal.currentRevision(),
					refusal.message()))
			.toList();
	}

	int requested() {
		return this.requested;
	}

	List<Refusal> refusals() {
		return this.refusals;
	}
}
