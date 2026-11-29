package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.UserAccounts;
import com.altumlab.tabnit.rules.ActionAssignmentRejectedException;
import com.altumlab.tabnit.rules.ActionAssignments;
import com.altumlab.tabnit.rules.ActionDecisionInputException;
import com.altumlab.tabnit.rules.ActionNotFoundException;
import com.altumlab.tabnit.rules.ActionWithHistory;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 조치의 담당자를 손으로 바꾸는 API 와, 담당자로 고를 사용자의 목록 (규격의 assignAction, listAssignableUsers.
 * D7 7절 "담당자 바꾸기", D2 AD-451). 조치 결정 권한이 있는 사람이 부른다.
 *
 * <p>받고, 확인하고, 넘기고, 돌려준다. 바꿀 수 있는지(끝난 조치, 본 뒤에 바뀐 담당자)는 rules 가 정한다. 새 담당자가
 * 등록된 사용자인지는 여기서 본다: rules 는 사용자를 모른다 (D2 AD-246). 누가와 언제는 서버가 채운다.
 */
@RestController
class ActionAssignmentsController {

	private final ActionAssignments assignments;

	private final UserAccounts accounts;

	private final ActionViews views;

	private final Clock clock;

	ActionAssignmentsController(ActionAssignments assignments, UserAccounts accounts, ActionViews views, Clock clock) {
		this.assignments = assignments;
		this.accounts = accounts;
		this.views = views;
		this.clock = clock;
	}

	/** 규격의 AssignableUsers. 아이디만 준다. */
	record AssignableUsersResponse(List<String> users) {
	}

	@GetMapping("/api/v1/assignable-users")
	@Audited(action = "listAssignableUsers")
	AssignableUsersResponse users() {
		// 글자 코드 순으로 common 이 준다.
		return new AssignableUsersResponse(this.accounts.loginIds());
	}

	@PostMapping("/api/v1/action-assignments")
	@Audited(action = "assignAction")
	ActionDetailResponse assign(@RequestBody Map<String, Object> request, Authentication authentication) {
		if (authentication == null) {
			// 로그인하지 않은 요청은 여기까지 오지 않는다. 누가 했는지 없이 이력을 남기지 않는다.
			throw new IllegalStateException("로그인한 사람 없이 담당자를 바꾸는 요청이 들어왔습니다");
		}
		String actor = authentication.getName();
		String actionId = text(request.get("actionId"), ActionAssignmentsController::invalidActionId);
		// 어느 조치의 담당자를 바꾸려 했는지를 감사 기록에 남긴다. 사유는 남기지 않는다.
		AuditTrail.target("actionId", actionId);
		if (actionId == null || actionId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_ACTION_ID", "actionId",
					"조치의 식별자가 없습니다. actionId 에 조치의 id 를 넣어 다시 보내세요.");
		}
		String assignee = text(request.get("assignee"), () -> new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_ASSIGNEE",
				"assignee", "새 담당자(assignee)는 글자로 적어야 합니다. 사용자의 아이디를 넣어 다시 보내세요."));
		if (assignee == null || assignee.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_ASSIGNEE", "assignee",
					"새 담당자가 없습니다. assignee 에 담당자로 삼을 사용자의 아이디를 넣어 다시 보내세요.");
		}
		// 보낸 사람이 본 조치의 배정이 바뀐 횟수. 반드시 있어야 한다: 본 뒤에 배정이 바뀌었으면 (갔다가 같은 사람으로
		// 돌아왔어도) 바꾸지 않는다 (D2 AD-451). 정수만 받는다.
		Object seenValue = request.get("expectedAssignmentRevision");
		if (seenValue == null) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_EXPECTED_ASSIGNMENT_REVISION",
					"expectedAssignmentRevision", "보신 조치의 배정이 바뀐 횟수가 없습니다. expectedAssignmentRevision 에 서버가 준"
							+ " 조치의 assignmentRevision 을 그대로 넣어 다시 보내세요.");
		}
		if (!(seenValue instanceof Integer seen) || seen < 0) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_EXPECTED_ASSIGNMENT_REVISION",
					"expectedAssignmentRevision", "보신 조치의 배정이 바뀐 횟수(expectedAssignmentRevision)의 값이 틀렸습니다. 서버가"
							+ " 준 조치의 assignmentRevision (0 이상의 정수)을 그대로 넣어 다시 보내세요.");
		}
		String note = text(request.get("note"), () -> new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_NOTE", "note",
				"사유는 글자로 적어야 합니다. 사유를 글자로 적어 다시 보내세요."));
		// 등록된 사용자로만 바꾼다. 규칙에 맞지 않는 아이디는 없는 아이디다. 받은 값을 문구에 되돌려 담지 않는다.
		if (this.accounts.find(assignee).isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "UNKNOWN_ASSIGNEE", "assignee",
					"새 담당자로 적은 아이디의 사용자가 없습니다. 담당자로 고를 수 있는 사용자의 목록에서 골라 다시 보내세요.");
		}
		// 누구로 바꾸려 했는지와 무엇을 보고 보냈는지를 남긴다. 거부된 요청에도 남는다 (결과가 실패로 남는다).
		AuditTrail.detail("assignee", assignee);
		AuditTrail.detail("expectedAssignmentRevision", String.valueOf(seen));
		try {
			ActionWithHistory changed = this.assignments.reassign(actionId, seen, assignee, actor, note, this.clock.instant());
			return ActionDetailResponse.of(this.views.item(changed.action()), changed.history(), changed.assignments());
		}
		catch (ActionNotFoundException e) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "ACTION_NOT_FOUND", "actionId",
					"그런 조치가 없습니다. 조치의 식별자를 확인하세요.");
		}
		catch (ActionAssignmentRejectedException e) {
			// 문구에 조치의 식별자를 되돌려 담지 않는다.
			throw new ApiProblemException(HttpStatus.CONFLICT, "ACTION_ASSIGNMENT_CONFLICT", "assignee", switch (e.reason()) {
				case FINISHED -> "이 조치는 " + e.currentStatus().label() + " 상태의 끝난 조치라 담당자를 바꿀 수 없습니다.";
				case STALE -> "이 조치의 담당자가 보신 뒤에 바뀌었습니다. 지금의 담당자는 "
						+ (e.currentAssignee() == null ? "없습니다 (미배정)" : e.currentAssignee() + " 입니다")
						+ ". 지금의 담당자와 배정의 이력을 확인한 뒤 다시 하세요.";
				case SAME_ASSIGNEE -> "이 조치의 담당자는 이미 그 사람입니다. 다른 사람을 골라 다시 하세요.";
			});
		}
		catch (ActionDecisionInputException e) {
			switch (e.field()) {
				case NOTE -> throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_NOTE", "note", e.getMessage());
				case ACTION_ID -> throw invalidActionId();
				// 새 담당자는 위에서 등록된 사용자인지 확인했다 (아이디의 규칙에 맞는다). 여기 오면 서버 쪽의 문제다.
				// 누가와 언제는 서버가 채운 값이다. 틀렸다면 요청이 아니라 서버 쪽의 문제다.
				default -> throw new IllegalStateException("서버가 채운 값을 rules 가 받지 않았습니다: " + e.field(), e);
			}
		}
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

	private static ApiProblemException invalidActionId() {
		return new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_ACTION_ID", "actionId",
				"조치의 식별자가 틀렸습니다. 서버가 준 조치의 id 를 그대로 넣어 다시 보내세요.");
	}
}
