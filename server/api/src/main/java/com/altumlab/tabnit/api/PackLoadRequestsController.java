package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.ApiToken;
import com.altumlab.tabnit.common.ApiTokens;
import com.altumlab.tabnit.common.Permission;
import com.altumlab.tabnit.common.UserAccountDetail;
import com.altumlab.tabnit.common.UserAccounts;
import com.altumlab.tabnit.pack.PackLoadCheck;
import com.altumlab.tabnit.pack.PackLoadRequestRejectedException;
import com.altumlab.tabnit.pack.PackLoadRequest;
import com.altumlab.tabnit.pack.PackLoadRequestPage;
import com.altumlab.tabnit.pack.PackLoadRequests;
import com.altumlab.tabnit.pack.PackLoadResult;
import com.altumlab.tabnit.pack.PackWarning;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pack 의 적재를 요청하고 승인하는 API (규격의 requestPackLoad, listPackLoadRequests, decidePackLoad. D7 10절 "적재의 승인",
 * D2 AD-498).
 *
 * <p>Pack 관리 권한이 있는 사람만 부른다 (보안 설정이 본다). 받고, 넘기고, 돌려준다: Pack 을 읽어 검증하는 것, 요청을
 * 남기는 것, 올린 사람과 승인한 사람이 다른지와 폴더가 그대로인지 보는 것, 적재는 pack 이 한다. 여기서 정하는 것은 둘이다:
 * 승인을 요구하는 설치인가 (설치 설정), 요청과 판정은 로그인한 사용자만 한다는 것 (D2 AD-502).
 */
@RestController
class PackLoadRequestsController {

	static final String PATH = "/api/v1/pack-load-requests";

	static final String DECISIONS_PATH = "/api/v1/pack-load-decisions";

	private final PackLoading loading;

	private final PackLoadRequests requests;

	private final Clock clock;

	/** 토큰의 기록. 토큰이 올린 요청을 그 토큰을 만든 사람이 승인하지 못하게 하는 데 쓴다. */
	private final ApiTokens tokens;

	/** 계정. 승인할 다른 사람이 있는지를 요청할 때 알리는 데 쓴다. */
	private final UserAccounts accounts;

	PackLoadRequestsController(PackLoading loading, PackLoadRequests requests, Clock clock, ApiTokens tokens,
			UserAccounts accounts) {
		this.loading = loading;
		this.requests = requests;
		this.clock = clock;
		this.tokens = tokens;
		this.accounts = accounts;
	}

	/** 규격의 PackLoadRequestRecord. */
	record Request(String packId, int seq, String status, String packVersion, String previousVersion, int changeCount,
			String requestedAt, String requestedBy, String decidedAt, String decidedBy, Integer loadSeq, Integer rollbackToSeq) {

		static Request of(PackLoadRequest request) {
			return new Request(request.packId(), request.seq(), request.status().name(), request.packVersion(),
					request.previousVersion(), request.changeCount(), request.requestedAt().toString(), request.requestedBy(),
					request.decidedAt() == null ? null : request.decidedAt().toString(), request.decidedBy(), request.loadSeq(),
					request.rollbackToSeq());
		}
	}

	/** 규격의 PackLoadRequested. */
	record Requested(String packId, String outcome, Request request, List<PackLoadResponse.Warning> warnings,
			boolean approverAvailable) {
	}

	/**
	 * 이 요청을 승인할 수 있는 다른 사람이 있는가: 쓰는 계정 가운데 요청한 사람이 아니고 Pack 관리 권한이 있는 사람
	 * (D2 AD-502). 없으면 요청은 남기되 답으로 알린다. 로그인이 막힌 계정과 비밀번호를 바꿔야 하는 계정은 가리지 않는다.
	 */
	static boolean approverAvailable(List<UserAccountDetail> accounts, String requester) {
		return accounts.stream()
			.anyMatch(account -> account.active() && !account.loginId().equals(requester)
					&& account.roles().stream().anyMatch(role -> role.permissions().contains(Permission.PACK_MANAGE)));
	}

	/** 규격의 PackLoadRequestList. */
	record RequestList(int total, int offset, int limit, List<Request> requests) {
	}

	/** 규격의 PackLoadDecision. */
	record Decision(String packId, int seq, String status, String outcome, List<PackLoadResponse.Warning> warnings) {
	}

	@PostMapping(PATH)
	@Audited(action = "requestPackLoad")
	Requested request(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packIdOf(request, "적재를 요청할 Pack 의 이름이 없습니다. packId 에 서버의 Pack 폴더에 있는 폴더의 이름을 넣어 다시 보내세요.");
		AuditTrail.target("packId", packId);
		if (!this.loading.approvalRequired()) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "PACK_LOAD_APPROVAL_NOT_REQUIRED", null,
					"이 설치는 Pack 을 적재할 때 승인을 요구하지 않습니다. 요청하지 않고 바로 적재하세요 (pack-loads).");
		}
		// 요청도 로그인한 사용자만 한다 (D2 AD-502): 토큰의 값은 여러 사람이 가질 수 있어, 토큰으로 요청하고 자기
		// 로그인으로 승인하면 올린 사람과 승인한 사람이 한 사람일 수 있다.
		if (authentication instanceof ApiTokenFilter.TokenAuthentication) {
			throw new ApiProblemException(HttpStatus.FORBIDDEN, "PACK_LOAD_REQUEST_NEEDS_LOGIN", null,
					"승인을 요구하는 설치에서는 Pack 의 적재를 로그인한 사용자만 요청할 수 있습니다. 토큰으로는 할 수 없습니다."
							+ " Pack 관리 권한이 있는 사용자가 로그인해 요청하세요.");
		}
		// 되돌리기의 요청 (카드 B-36, D2 AD-540): 폴더가 아니라 적재 이력의 그 적재로 되돌리려는 것이다.
		Object rollbackTo = request.get("rollbackToSeq");
		if (rollbackTo != null && (!(rollbackTo instanceof Integer to) || to < 1)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_SEQ", "rollbackToSeq",
					"되돌릴 적재의 차례(rollbackToSeq)가 틀렸습니다. 적재 이력이 준 seq (1 이상의 정수)를 그대로 넣거나, 폴더의 적재를"
							+ " 요청하려면 그 항목을 빼고 다시 보내세요.");
		}
		if (rollbackTo != null) {
			AuditTrail.detail("rollbackToSeq", String.valueOf(rollbackTo));
		}
		PackLoadCheck check = rollbackTo == null ? this.loading.check(packId)
				: this.loading.checkRollback(packId, (Integer) rollbackTo);
		// 가릴 속성의 표시를 끄는 변경은 요청하는 사람도 승인하는 사람도 가린 값 보기 권한이 있어야 한다 (D2 AD-586).
		PackLoading.requireUnmaskingAllowed(check);
		List<PackLoadResponse.Warning> warnings = warnings(check.warnings());
		if (check.signatureVerified()) {
			AuditTrail.detail("signature", "VERIFIED");
		}
		if (check.outcome() == PackLoadResult.Outcome.UNCHANGED) {
			AuditTrail.detail("outcome", "UNCHANGED");
			return new Requested(check.packId(), "UNCHANGED", null, warnings, true);
		}
		// 누가 올렸는지는 요청에서 받지 않는다: 로그인한 사람이다.
		PackLoadRequest made = this.requests.request(check, authentication.getName(), this.clock.instant());
		boolean approverAvailable = approverAvailable(this.accounts.list(), authentication.getName());
		AuditTrail.detail("outcome", "REQUESTED");
		AuditTrail.detail("seq", Integer.toString(made.seq()));
		AuditTrail.detail("approverAvailable", Boolean.toString(approverAvailable));
		return new Requested(made.packId(), "REQUESTED", Request.of(made), warnings, approverAvailable);
	}

	@GetMapping(PATH)
	@Audited(action = "listPackLoadRequests", params = { "packId", "status" })
	RequestList list(@RequestParam(required = false) String packId, @RequestParam(required = false) String status,
			@RequestParam(required = false) String offset, @RequestParam(required = false) String limit) {
		PackLoadRequest.Status wanted = null;
		if (status != null) {
			wanted = java.util.Arrays.stream(PackLoadRequest.Status.values())
				.filter(value -> value.name().equals(status))
				.findFirst()
				.orElseThrow(() -> new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "status",
						"요청의 상태(status)가 틀렸습니다. PENDING, APPROVED, REJECTED 가운데 하나를 넣거나 빼고 다시 보내세요."));
		}
		if (packId != null && packId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자(packId)가 비었습니다. Pack 의 식별자를 넣거나, 모든 Pack 의 요청을 받으려면 빼고 다시 보내세요.");
		}
		PageRequest page = PageRequest.of(offset, limit);
		PackLoadRequestPage found = this.requests.list(packId, wanted, page.offset(), page.limit());
		return new RequestList(found.total(), page.offset(), page.limit(),
				found.requests().stream().map(Request::of).toList());
	}

	@PostMapping(DECISIONS_PATH)
	@Audited(action = "decidePackLoad")
	Decision decide(@RequestBody Map<String, Object> request, Authentication authentication) {
		// 판정은 로그인한 사용자만 한다: 올린 사람과 승인한 사람이 사람 둘이게 한다. 요청도 그렇다.
		if (authentication instanceof ApiTokenFilter.TokenAuthentication) {
			throw new ApiProblemException(HttpStatus.FORBIDDEN, "PACK_LOAD_DECISION_NEEDS_LOGIN", null,
					"적재 요청의 승인과 반려는 로그인한 사용자만 할 수 있습니다. 토큰으로는 할 수 없습니다. Pack 관리 권한이 있는"
							+ " 사용자가 로그인해 판정하세요.");
		}
		String packId = packIdOf(request, "판정할 요청의 Pack 이 없습니다. packId 에 요청의 Pack 의 식별자를 넣어 다시 보내세요.");
		AuditTrail.target("packId", packId);
		// 수가 아닌 값 (글자, 소수), 1 보다 작은 수, 아주 큰 수는 차례가 아니다.
		if (!(request.get("seq") instanceof Integer seq) || seq < 1) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_SEQ", "seq",
					"요청의 차례(seq)가 없거나 틀렸습니다. 요청의 목록이 준 seq (1 이상의 정수)를 그대로 넣어 다시 보내세요.");
		}
		AuditTrail.target("seq", Integer.toString(seq));
		Object decision = request.get("decision");
		if (!"APPROVE".equals(decision) && !"REJECT".equals(decision)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DECISION", "decision",
					"판정(decision)이 없거나 틀렸습니다. APPROVE (승인) 나 REJECT (반려)를 넣어 다시 보내세요.");
		}
		AuditTrail.detail("decision", (String) decision);
		String actor = authentication.getName();
		// 요청을 먼저 찾는다: 없는 요청은 Pack 의 폴더가 있든 없든 없는 요청이다.
		// 없다는 것도 pack 의 거부와 같은 길로 알린다: 감사 기록에 까닭이 남는다.
		PackLoadRequest found = this.requests.find(packId, seq)
			.orElseThrow(() -> new PackLoadRequestRejectedException(PackLoadRequestRejectedException.Reason.NOT_FOUND,
					"그런 적재 요청이 없습니다. 요청의 목록을 다시 받아 packId 와 seq 를 확인하세요."));
		if ("REJECT".equals(decision)) {
			PackLoadRequest rejected = this.requests.reject(packId, seq, actor, this.clock.instant());
			AuditTrail.detail("requestedBy", rejected.requestedBy());
			return new Decision(packId, seq, rejected.status().name(), null, List.of());
		}
		requireNotOwnToken(found, actor);
		PackLoading.requireUnmaskingAllowed(found.rollbackToSeq() != null ? this.loading.checkRollback(packId, found.rollbackToSeq())
				: this.loading.check(packId));
		// 되돌리기의 요청은 보관한 정의로 되돌린다. 폴더의 적재의 요청은 폴더를 적재한다.
		PackLoadResult result = found.rollbackToSeq() != null ? this.loading.rollbackApproved(packId, seq, actor)
				: this.loading.loadApproved(packId, seq, actor);
		AuditTrail.detail("outcome", result.outcome().name());
		// 누가 올린 것을 승인했는지를 함께 남긴다: 올린 사람과 승인한 사람이 한 줄에 있다.
		AuditTrail.detail("requestedBy", found.requestedBy());
		if (result.signatureVerified()) {
			AuditTrail.detail("signature", "VERIFIED");
		}
		return new Decision(packId, seq, PackLoadRequest.Status.APPROVED.name(), result.outcome().name(),
				warnings(result.warnings()));
	}

	/**
	 * 토큰이 올린 요청은 그 토큰을 만든 사람이 승인하지 못한다 (D7 10절 "적재의 승인", D2 AD-498): 토큰을 만들어 요청하고
	 * 자기 로그인으로 승인하면 혼자 적재하는 것이다. 이름이 다른지는 pack 이 본다. 여기서는 토큰의 뒤에 있는 사람을 본다.
	 * 명령으로 만든 토큰 (만든 사람이 없다)과 기록이 없는 토큰의 요청은 여기서 막지 않는다. 토큰의 요청은 더 받지 않는다
	 * (D2 AD-502): 이 규칙은 그 앞에 남은 요청에 걸린다.
	 */
	private void requireNotOwnToken(PackLoadRequest request, String actor) {
		if (request.status() != PackLoadRequest.Status.PENDING || !request.requestedBy().startsWith(ApiToken.ACTOR_PREFIX)) {
			return;
		}
		String name = request.requestedBy().substring(ApiToken.ACTOR_PREFIX.length());
		boolean own = this.tokens.find(name).map(token -> actor.equals(token.createdBy())).orElse(false);
		if (own) {
			throw new PackLoadRequestRejectedException(PackLoadRequestRejectedException.Reason.SAME_PERSON,
					"이 요청은 내가 만든 토큰이 올렸습니다. 내가 만든 토큰의 요청은 내가 승인할 수 없습니다. Pack 관리 권한이 있는"
							+ " 다른 사람이 승인해야 합니다.");
		}
	}

	/** 글자가 아닌 값(수, 목록)은 글자로 바꿔 받지 않는다. */
	private static String packIdOf(Map<String, Object> request, String missing) {
		Object packId = request.get("packId");
		if (packId == null || "".equals(packId)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId", missing);
		}
		if (!(packId instanceof String text)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_PACK_ID", "packId",
					"Pack 의 이름이 글자가 아닙니다. 영어 소문자, 숫자, 붙임표(-)만 써서 100자 이하로 적어 다시 보내세요.");
		}
		return text;
	}

	private static List<PackLoadResponse.Warning> warnings(List<PackWarning> warnings) {
		return warnings.stream()
			.map(warning -> new PackLoadResponse.Warning(warning.file(), warning.item(), warning.message()))
			.toList();
	}

}
