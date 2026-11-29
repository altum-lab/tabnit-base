package com.altumlab.tabnit.api;

import com.altumlab.tabnit.link.ChangeEvent;
import com.altumlab.tabnit.link.ChangeEventRejectedException;
import com.altumlab.tabnit.link.ChangeEventStatus;
import com.altumlab.tabnit.link.ChangeEvents;
import com.altumlab.tabnit.link.EditionRecords;
import com.altumlab.tabnit.rules.ActionChangeWithdrawal;
import com.altumlab.tabnit.rules.ActionDecisions;
import com.altumlab.tabnit.rules.ActionRecords;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 변동 이벤트를 철회하고 그 철회를 되돌린다 (규격의 withdrawChangeEvent, listChangeEventWithdrawals. D7 5절 "변동 이벤트의
 * 철회", D2 AD-460). 철회와 되돌리기는 변동 관리 권한이 있는 사람만 한다 (보안 구성이 막는다).
 *
 * <p>변동 이벤트의 표시는 link 가, 그 변동의 조치를 거두고 되살리는 것은 rules 가 한다. 여기서는 둘을 한 트랜잭션으로
 * 묶는다: 변동은 철회됐는데 조치는 그대로인 일이 없다. 그 Pack 의 판 처리와 차례를 지킨다 (D2 AD-331): 처리하는 도중에
 * 철회하지 않는다.
 */
@RestController
class ChangeEventWithdrawalsController {

	static final String PATH = "/api/v1/change-event-withdrawals";

	private final ChangeEvents changeEvents;

	private final EditionRecords editions;

	private final ActionDecisions decisions;

	private final EditionProcessing processing;

	private final Clock clock;

	private final TransactionTemplate together;

	ChangeEventWithdrawalsController(ChangeEvents changeEvents, EditionRecords editions, ActionDecisions decisions,
			EditionProcessing processing, Clock clock, DataSource dataSource) {
		this.changeEvents = changeEvents;
		this.editions = editions;
		this.decisions = decisions;
		this.processing = processing;
		this.clock = clock;
		// link 와 rules 는 부르는 쪽의 트랜잭션에 든다 (같은 데이터 원본이다).
		this.together = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
	}

	/** 그 상태의 조치의 수. */
	record Count(String status, int count) {
	}

	/**
	 * 규격의 ChangeEventWithdrawalResult.
	 *
	 * @param status 바꾼 뒤의 변동 이벤트의 상태
	 * @param changedActions 이번에 거두거나 되살린 조치의 수
	 * @param actionCounts 그 변동의 조치의 지금 상태마다의 수. 상태의 차례대로
	 */
	record Result(String changeEventId, String status, int changedActions, List<Count> actionCounts) {
	}

	/** 규격의 ChangeEventWithdrawal. */
	record Withdrawal(int seq, String kind, String decidedBy, Instant decidedAt, String note) {
	}

	/** 규격의 ChangeEventWithdrawalList. */
	record History(String changeEventId, String status, List<Withdrawal> withdrawals) {
	}

	@PostMapping(PATH)
	@Audited(action = "withdrawChangeEvent")
	Result change(@RequestBody Map<String, Object> body, Authentication authentication) {
		if (authentication == null) {
			throw new IllegalStateException("로그인한 사람 없이 변동을 철회하는 요청이 들어왔습니다");
		}
		String changeEventId = changeEventId(body.get("changeEventId"));
		AuditTrail.target("changeEventId", changeEventId);
		if (!(body.get("change") instanceof String change) || !(change.equals("WITHDRAW") || change.equals("RESTORE"))) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_CHANGE", "change",
					"무엇을 할지(change)가 없거나 틀렸습니다. WITHDRAW (철회) 또는 RESTORE (철회를 되돌리기)를 넣어 다시 보내세요.");
		}
		AuditTrail.detail("change", change);
		// 사유는 감사 기록에 남기지 않는다. 변동의 철회의 차례와 조치의 이력에 남는다.
		if (!(body.get("note") instanceof String note) || note.isBlank()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_NOTE", "note",
					"사유가 없습니다. 왜 철회하는지 (또는 왜 되돌리는지)를 note 에 적어 다시 보내세요.");
		}
		// 사유의 모양은 여기서 본다: 뒤의 두 모듈이 같은 까닭으로 거부하지 않는다.
		if (note.codePointCount(0, note.length()) > 1000 || !ActionRecords.isReadableChangeEventId(note)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_NOTE", "note",
					"사유가 너무 길거나 (1,000자까지) 쓸 수 없는 글자가 있습니다. 고쳐 다시 보내세요.");
		}
		boolean withdraw = change.equals("WITHDRAW");
		String actor = authentication.getName();
		String packId = packOf(changeEventId);
		try {
			Result result = this.processing.inTurn(packId, () -> this.together.execute(tx -> {
				Instant now = this.clock.instant();
				ChangeEventStatus after;
				ActionChangeWithdrawal actions;
				if (withdraw) {
					this.changeEvents.withdraw(changeEventId, actor, now, note);
					after = ChangeEventStatus.WITHDRAWN;
					actions = this.decisions.withdrawForChange(changeEventId, actor, note, now);
				}
				else {
					after = this.changeEvents.restore(changeEventId, actor, now, note);
					actions = this.decisions.restoreForChange(changeEventId, actor, note, now);
				}
				List<Count> counts = new ArrayList<>();
				actions.countsByStatus().forEach((state, count) -> counts.add(new Count(state.name(), count)));
				return new Result(changeEventId, after.name(), actions.changed(), counts);
			}));
			AuditTrail.detail("changedActions", String.valueOf(result.changedActions()));
			return result;
		}
		catch (ChangeEventRejectedException e) {
			// 이미 철회됐거나 철회되어 있지 않다. 아무것도 바뀌지 않았다.
			throw new ApiProblemException(HttpStatus.CONFLICT, "CHANGE_EVENT_WITHDRAWAL_REJECTED", "changeEventId",
					withdraw ? "이 변동은 이미 철회되어 있습니다. 목록을 새로 고쳐 지금의 상태를 확인하세요."
							: "이 변동은 철회되어 있지 않아 되돌릴 것이 없습니다. 목록을 새로 고쳐 지금의 상태를 확인하세요.");
		}
		catch (com.altumlab.tabnit.rules.ActionDecisionInputException e) {
			if (e.field() != com.altumlab.tabnit.rules.ActionDecisionInputException.Field.NOTE) {
				// 누가와 언제는 서버가 채운 값이다. 틀렸다면 요청이 아니라 서버 쪽의 문제다.
				throw new IllegalStateException("서버가 채운 값을 rules 가 받지 않았습니다: " + e.field(), e);
			}
			// 사유를 rules 가 받지 않았다 (눈에 보이는 글자가 없다).
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_NOTE", "note",
					"사유가 너무 길거나 (1,000자까지) 쓸 수 없는 글자가 있습니다. 고쳐 다시 보내세요.");
		}
	}

	@GetMapping(PATH)
	@Audited(action = "listChangeEventWithdrawals", params = "changeEventId")
	History list(@RequestParam(required = false) String changeEventId) {
		String id = changeEventId(changeEventId);
		ChangeEvent event = this.changeEvents.find(id).orElseThrow(ChangeEventWithdrawalsController::notFound);
		return new History(id, event.status().name(),
				this.changeEvents.withdrawals(id)
					.stream()
					.map(one -> new Withdrawal(one.seq(), one.kind().name(), one.decidedBy(), one.decidedAt(), one.note()))
					.toList());
	}

	/** 그 변동 이벤트의 Pack. 없는 변동이면 404 다. */
	private String packOf(String changeEventId) {
		ChangeEvent event = this.changeEvents.find(changeEventId).orElseThrow(ChangeEventWithdrawalsController::notFound);
		return this.editions.findEdition(event.editionId())
			.orElseThrow(() -> new IllegalStateException("변동 이벤트의 판을 읽지 못했습니다"))
			.packId();
	}

	private static String changeEventId(Object value) {
		if (!(value instanceof String id) || id.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_CHANGE_EVENT_ID", "changeEventId",
					"변동 이벤트의 id 가 없습니다. changeEventId 에 서버가 준 id 를 넣어 다시 보내세요.");
		}
		if (!ActionRecords.isReadableChangeEventId(id)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_CHANGE_EVENT_ID", "changeEventId",
					"변동 이벤트의 id 에 쓸 수 없는 글자가 있습니다. 서버가 준 id 를 그대로 넣어 다시 보내세요.");
		}
		return id;
	}

	private static ApiProblemException notFound() {
		return new ApiProblemException(HttpStatus.NOT_FOUND, "CHANGE_EVENT_NOT_FOUND", "changeEventId",
				"그런 변동 이벤트가 없습니다. 변동 이벤트의 id 를 확인하세요.");
	}
}
