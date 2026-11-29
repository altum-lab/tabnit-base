package com.altumlab.tabnit.api;

import com.altumlab.tabnit.rules.ActionWithHistory;
import com.altumlab.tabnit.rules.ActionBulkRejectedException;
import com.altumlab.tabnit.rules.ActionDecisionInputException;
import com.altumlab.tabnit.rules.ActionDecisionRejectedException;
import com.altumlab.tabnit.rules.ActionDecisions;
import com.altumlab.tabnit.rules.ActionNotFoundException;
import com.altumlab.tabnit.rules.ActionRecords;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.security.core.Authentication;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 조치의 확정과 보류, 조치 하나와 그 이력을 읽는 API. 규격은 docs/api/openapi.yaml 의 decideAction 과 getAction,
 * 규칙은 D7 7절이다.
 *
 * <p>받고, 확인하고, 넘기고, 돌려준다. 어떤 바뀜이 되는지, 사유가 맞는지는 rules 가 정한다.
 *
 * <p>누가 했는지와 언제 했는지는 요청에서 받지 않는다 (D2 AD-251). 언제는 서버의 시계에서 읽는다. 누가는 로그인한
 * 사람의 아이디다.
 * 확정과 보류는 트랜잭션 밖에서 부른다: rules 가 자기 트랜잭션을 연다.
 */
@RestController
class ActionDecisionsController {

	private final ActionDecisions decisions;

	private final ActionRecords records;

	private final ActionViews views;

	private final Clock clock;

	ActionDecisionsController(ActionDecisions decisions, ActionRecords records, ActionViews views, Clock clock) {
		this.decisions = decisions;
		this.records = records;
		this.views = views;
		this.clock = clock;
	}

	@GetMapping("/api/v1/action")
	@Audited(action = "getAction", params = "actionId")
	ActionDetailResponse get(@RequestParam(required = false) String actionId) {
		requireActionId(actionId);
		// 조치와 이력은 rules 가 한 시점의 것으로 함께 읽어 준다.
		return detail(this.records.detail(actionId).orElseThrow(ActionDecisionsController::notFound));
	}

	@PostMapping("/api/v1/action-decisions")
	@Audited(action = "decideAction")
	ActionDetailResponse decide(@RequestBody Map<String, Object> request, Authentication authentication) {
		if (authentication == null) {
			// 로그인하지 않은 요청은 여기까지 오지 않는다. 왔다면 서버 쪽의 문제다. 누가 했는지 없이 이력을 남기지 않는다.
			throw new IllegalStateException("로그인한 사람 없이 확정이나 보류의 요청이 들어왔습니다");
		}
		String actor = authentication.getName();
		// 항목의 형식은 여기서 본다. 글자가 아닌 값(수, 참거짓, 객체)을 글자로 바꿔 받지 않는다.
		String actionId = text(request.get("actionId"), ActionDecisionsController::invalidActionId);
		// 어느 조치에 무엇을 하려 했는지를 감사 기록에 남긴다. 사유는 남기지 않는다.
		AuditTrail.target("actionId", actionId);
		requireActionId(actionId);
		String decision = text(request.get("decision"), ActionDecisionsController::invalidDecision);
		if (decision == null || decision.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_DECISION", "decision",
					"무엇을 할지가 없습니다. decision 에 " + ActionDecisionKind.CHOICES + " 가운데 하나를 넣어 다시 보내세요.");
		}
		ActionDecisionKind kind = ActionDecisionKind.of(decision);
		if (kind == null) {
			throw invalidDecision();
		}
		AuditTrail.detail("decision", decision);
		// 보낸 사람이 본 조치의 바뀐 횟수. 반드시 있어야 한다: 없으면 늦게 다시 온 요청이 남이 바꾼 것을 되돌리거나, 남이
		// 바꾼 것을 모른 채 끝낼 수 있다 (D2 AD-449). 정수만 받는다: 글자나 소수를 정수로 바꿔 받지 않는다.
		Object seenValue = request.get("expectedRevision");
		if (seenValue == null) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_EXPECTED_REVISION", "expectedRevision",
					"보신 조치의 바뀐 횟수가 없습니다. expectedRevision 에 서버가 준 조치의 revision 을 그대로 넣어 다시 보내세요.");
		}
		if (!(seenValue instanceof Integer seen) || seen < 0) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_EXPECTED_REVISION", "expectedRevision",
					"보신 조치의 바뀐 횟수(expectedRevision)의 값이 틀렸습니다. 서버가 준 조치의 revision (0 이상의 정수)을 그대로"
							+ " 넣어 다시 보내세요.");
		}
		AuditTrail.detail("expectedRevision", String.valueOf(seen));
		String note = text(request.get("note"), () -> new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_NOTE", "note",
				"사유는 글자로 적어야 합니다. 사유를 글자로 적어 다시 보내세요."));
		try {
			// 그 상태로 갈 수 있는지는 rules 의 전이의 표가 정한다.
			return detail(this.decisions.transition(actionId, seen, kind.to(), actor, note, this.clock.instant()));
		}
		catch (ActionNotFoundException e) {
			throw notFound();
		}
		catch (ActionDecisionRejectedException e) {
			// 지금의 상태와 마지막 이력은 rules 가 같은 때에 읽어 준 것이다. 누가 먼저 했는지는 화면이 마지막 이력으로
			// 보여 준다 (D2 AD-253). 자기가 한 것을 다시 보낸 경우는 여기로 오지 않는다: rules 가 성공으로 답한다 (D2 AD-325).
			if (e.stale()) {
				// 본 뒤에 조치가 바뀌었다 (D2 AD-449).
				throw new ActionDecisionConflictException(e.currentStatus(), e.lastDecision(),
						"이 조치는 보신 뒤에 바뀌었습니다. 지금은 " + e.currentStatus().label()
								+ " 상태입니다. 목록을 새로 고쳐 지금의 상태와 이력을 확인한 뒤 다시 하세요.");
			}
			throw new ActionDecisionConflictException(e.currentStatus(), e.lastDecision(),
					"이 조치는 지금 " + e.currentStatus().label() + " 상태라 " + e.requestedStatus().label()
							+ "(으)로 바꿀 수 없습니다. " + e.currentStatus().describeNext()
							+ " 목록을 새로 고쳐 지금의 상태를 확인하세요.");
		}
		catch (ActionDecisionInputException e) {
			if (e.field() == ActionDecisionInputException.Field.NOTE) {
				// 사유가 틀렸다 (보류·반려·철회인데 없음, 너무 김, 쓸 수 없는 글자). 문구는 rules 가 쓴 사용자 문구다. 요청의 값은 담기지 않는다.
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_NOTE", "note", e.getMessage());
			}
			if (e.field() == ActionDecisionInputException.Field.ACTION_ID) {
				throw invalidActionId();
			}
			// 누가와 언제는 서버가 채운 값이다. 틀렸다면 요청이 아니라 서버 쪽의 문제다.
			throw new IllegalStateException("서버가 채운 값을 rules 가 받지 않았습니다: " + e.field(), e);
		}
	}

	/** 규격의 ActionBulkDecisionResult. */
	record BulkResponse(String decision, int changed, List<ActionListResponse.Item> actions) {
	}

	/** 한 번에 할 수 있는 일: 사유가 없어도 되는 둘뿐이다 (D2 AD-457). */
	private static final List<ActionDecisionKind> BULK_KINDS = List.of(ActionDecisionKind.CONFIRM, ActionDecisionKind.COMPLETE);

	/**
	 * 여러 조치를 한 번에 확정하거나 완료한다 (규격의 decideActions, D7 7절 "묶어 보기", D2 AD-457). 모두 되거나 모두 안
	 * 된다: 그것은 rules 가 지킨다.
	 */
	@PostMapping("/api/v1/action-bulk-decisions")
	@Audited(action = "decideActions")
	BulkResponse decideAll(@RequestBody Map<String, Object> request, Authentication authentication) {
		if (authentication == null) {
			throw new IllegalStateException("로그인한 사람 없이 조치를 바꾸는 요청이 들어왔습니다");
		}
		String decision = text(request.get("decision"), ActionDecisionsController::invalidBulkDecision);
		ActionDecisionKind kind = decision == null ? null : ActionDecisionKind.of(decision);
		if (kind == null || !BULK_KINDS.contains(kind)) {
			throw invalidBulkDecision();
		}
		AuditTrail.detail("decision", decision);
		if (!(request.get("items") instanceof List<?> items) || items.isEmpty() || items.size() > ActionDecisions.MAX_BULK) {
			throw invalidItems("바꿀 조치(items)가 없거나 너무 많습니다. 1 개부터 " + ActionDecisions.MAX_BULK
					+ " 개까지, 조치의 id 와 보신 바뀐 횟수를 넣어 다시 보내세요.");
		}
		// 몇 건에 하려 했는지를 감사 기록에 남긴다. 조치마다 누가 언제 했는지는 조치의 이력에 남는다.
		AuditTrail.detail("count", String.valueOf(items.size()));
		List<ActionDecisions.Seen> seen = new ArrayList<>();
		Set<String> ids = new HashSet<>();
		int position = 0;
		for (Object item : items) {
			position++;
			if (!(item instanceof Map<?, ?> entry) || !(entry.get("actionId") instanceof String actionId) || actionId.isEmpty()
					|| !ActionRecords.isReadableActionId(actionId)
					|| !(entry.get("expectedRevision") instanceof Integer revision) || revision < 0) {
				throw invalidItems("바꿀 조치(items)의 " + position + "번째 값이 틀렸습니다. 조치마다 서버가 준 id (actionId)와"
						+ " revision (expectedRevision, 0 이상의 정수)을 그대로 넣어 다시 보내세요.");
			}
			if (!ids.add(actionId)) {
				throw invalidItems("바꿀 조치(items)의 " + position + "번째 조치가 앞에도 들어 있습니다. 조치마다 한 번만 넣어 다시 보내세요.");
			}
			seen.add(new ActionDecisions.Seen(actionId, revision));
		}
		String note = text(request.get("note"), () -> new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_NOTE", "note",
				"사유는 글자로 적어야 합니다. 사유를 글자로 적어 다시 보내세요."));
		try {
			List<ActionWithHistory> changed = this.decisions.transitionAll(seen, kind.to(), authentication.getName(), note,
					this.clock.instant());
			// 준 차례대로 돌려준다.
			List<ActionListResponse.Item> views = this.views.items(changed.stream().map(ActionWithHistory::action).toList());
			return new BulkResponse(kind.name(), views.size(), views);
		}
		catch (ActionBulkRejectedException e) {
			throw new ActionBulkDecisionConflictException(e);
		}
		catch (ActionDecisionInputException e) {
			if (e.field() == ActionDecisionInputException.Field.NOTE) {
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_NOTE", "note", e.getMessage());
			}
			if (e.field() == ActionDecisionInputException.Field.ACTION_ID) {
				throw invalidItems("바꿀 조치(items)에 쓸 수 없는 글자가 든 id 가 있습니다. 서버가 준 id 를 그대로 넣어 다시 보내세요.");
			}
			throw new IllegalStateException("서버가 채운 값을 rules 가 받지 않았습니다: " + e.field(), e);
		}
	}

	private static ApiProblemException invalidBulkDecision() {
		return new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DECISION", "decision",
				"무엇을 할지의 값이 틀렸습니다. 한 번에 할 수 있는 것은 CONFIRM (확정)과 COMPLETE (완료)입니다. 보류, 반려, 철회는"
						+ " 조치마다 사유를 적어 따로 하세요.");
	}

	private static ApiProblemException invalidItems(String message) {
		return new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_ITEMS", "items", message);
	}

	private ActionDetailResponse detail(ActionWithHistory found) {
		return ActionDetailResponse.of(this.views.item(found.action()), found.history(), found.assignments());
	}

	/** 항목의 값을 글자로 읽는다. 없거나 null 이면 null. 글자가 아니면 그 항목의 오류다. */
	private static String text(Object value, Supplier<ApiProblemException> wrongType) {
		if (value == null) {
			return null;
		}
		if (value instanceof String text) {
			return text;
		}
		throw wrongType.get();
	}

	private static ApiProblemException invalidDecision() {
		return new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DECISION", "decision",
				"무엇을 할지의 값이 틀렸습니다. " + ActionDecisionKind.CHOICES + " 가운데 하나를 넣어 다시 보내세요.");
	}

	private static void requireActionId(String actionId) {
		if (actionId == null || actionId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_ACTION_ID", "actionId",
					"조치의 id 가 없습니다. actionId 에 조치의 id 를 넣어 다시 보내세요.");
		}
		// 무엇이 조치의 식별자가 될 수 있는지는 rules 가 정한다.
		if (!ActionRecords.isReadableActionId(actionId)) {
			throw invalidActionId();
		}
	}

	private static ApiProblemException invalidActionId() {
		return new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_ACTION_ID", "actionId",
				"조치의 id 에 쓸 수 없는 글자가 있습니다. 서버가 준 id 를 그대로 넣어 다시 보내세요.");
	}

	private static ApiProblemException notFound() {
		// 요청의 값을 문구에 되돌려 담지 않는다. 길이의 한도가 없고 줄바꿈이 들 수 있다.
		return new ApiProblemException(HttpStatus.NOT_FOUND, "ACTION_NOT_FOUND", "actionId",
				"그런 조치가 없습니다. 조치의 id 를 확인하세요.");
	}
}
