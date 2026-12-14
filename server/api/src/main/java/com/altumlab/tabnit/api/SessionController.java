package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.UserAccounts;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 로그인과 내 정보. 규격은 docs/api/openapi.yaml 의 login 과 getSession, 규칙은 D7 9절이다.
 * 로그아웃(logout)은 보안 설정이 맡는다.
 *
 * <p>받고, 확인을 맡기고, 세션에 담는다. 비밀번호를 기록이나 응답에 남기지 않는다.
 */
@RestController
class SessionController {

	static final String ROLE_PREFIX = "ROLE_";

	private final AuthenticationManager authentications;

	private final SecurityContextRepository contexts;

	private final UserAccounts accounts;

	/** 설치 설정의 시간대 (tabnit.time-zone). 조회 시점의 "오늘"을 정하는 것과 같은 값이다. */
	private final java.time.ZoneId installationZone;

	private final java.time.Clock clock;

	private final LoginAttempts attempts;

	/** 문서 통합이 켜져 있는가를 답에 싣는다. */
	private final DocumentIntegration documents;

	/** 모델 자리가 켜져 있는가를 답에 싣는다. */
	private final ModelSlot documentModel;

	/** AI 도우미가 켜져 있는가를 답에 싣는다. */
	private final AssistantSlot assistant;

	SessionController(AuthenticationManager authentications, SecurityContextRepository contexts, UserAccounts accounts,
			java.time.ZoneId installationZone, java.time.Clock clock, LoginAttempts attempts, DocumentIntegration documents,
			ModelSlot documentModel, AssistantSlot assistant) {
		this.documentModel = documentModel;
		this.assistant = assistant;
		this.documents = documents;
		this.attempts = attempts;
		this.clock = clock;
		this.installationZone = installationZone;
		this.accounts = accounts;
		this.authentications = authentications;
		this.contexts = contexts;
	}

	@GetMapping(SecurityConfiguration.SESSION_PATH)
	@NotAudited(reason = "화면이 열릴 때마다 묻는다. 자기가 누구인지만 답한다 (D2 AD-274)")
	SessionResponse get(Authentication authentication) {
		return response(authentication);
	}

	@PostMapping(SecurityConfiguration.SESSION_PATH)
	@Audited(action = "login")
	SessionResponse login(@RequestBody Map<String, Object> body, HttpServletRequest request,
			HttpServletResponse response) {
		// 글자가 아닌 값(수, 목록)을 글자로 바꿔 받지 않는다.
		if (!(body.get("loginId") instanceof String loginId) || loginId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_LOGIN_ID", "loginId",
					"아이디가 없습니다. 아이디를 넣어 다시 시도하세요.");
		}
		if (!(body.get("password") instanceof String password) || password.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PASSWORD", "password",
					"비밀번호가 없습니다. 비밀번호를 넣어 다시 시도하세요.");
		}
		// 같은 주소에서 실패한 시도가 한도를 넘었으면 비밀번호를 견주지 않고 거부한다 (D2 AD-588). 아이디를 가리지 않는다:
		// 아이디를 바꿔 가며 보내는 시도와 남의 계정을 계속 막아 두는 시도를 늦춘다.
		String address = request.getRemoteAddr();
		if (this.attempts.limited(address, this.clock.instant())) {
			AuditTrail.detail("limited", "true");
			throw new ApiProblemException(HttpStatus.TOO_MANY_REQUESTS, "LOGIN_RATE_LIMITED", null,
					"이 주소에서 로그인에 너무 여러 번 실패했습니다. 몇 분 뒤에 다시 시도하세요.");
		}
		// 어느 아이디로 하려 했는지는 그 아이디가 있을 때만 감사 기록에 남긴다: 없는 아이디는 아이디 칸에 비밀번호를 잘못 넣은
		// 것일 수 있다. 응답에는 드러나지 않는다.
		if (this.accounts.find(loginId).isPresent()) {
			AuditTrail.target("loginId", loginId);
		}
		Authentication authentication;
		try {
			authentication = this.authentications
				.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(loginId, password));
		}
		catch (AuthenticationException e) {
			this.attempts.failed(address, this.clock.instant());
			// 막힌 계정에 온 시도는 감사 기록에 그렇다고 남긴다 (답은 가리지 않는다): 누가 계정을 막아 두는지 되짚을 수 있다.
			if (e instanceof org.springframework.security.authentication.LockedException) {
				AuditTrail.detail("locked", "true");
			}
			// 없는 아이디, 틀린 비밀번호, 막힌 계정을 가리지 않는다. 계정이 있는지를 알려 주지 않는다.
			throw new ApiProblemException(HttpStatus.UNAUTHORIZED, "LOGIN_FAILED", null,
					"로그인하지 못했습니다. 아이디와 비밀번호를 확인하세요. 여러 번 틀렸다면 잠시 막혀 있을 수 있으니 조금 뒤에 다시 시도하세요.");
		}
		// 로그인 전의 세션을 이어 쓰지 않는다. 남이 심어 둔 세션으로 로그인되는 일을 막는다.
		HttpSession old = request.getSession(false);
		if (old != null) {
			old.invalidate();
		}
		// 이 로그인이 열린 때의 세대를 세션에 적어 둔다. 역할, 비밀번호, 쓰는지가 바뀌면 세대가 올라 이 로그인이 끝난다
		// (D2 AD-459). 요청마다 견주는 일은 필터가 한다. 로그인한 사람을 세션에 담기 전에 적는다: 세대가 없는 로그인이
		// 생기지 않는다. 세대는 역할과 같은 때에 읽은 것이다 (그 사이에 역할이 바뀌었으면 세대가 달라 끝난다).
		if (!(authentication.getDetails() instanceof Integer epoch)) {
			throw new IllegalStateException("로그인한 계정의 로그인의 세대를 받지 못했습니다");
		}
		request.getSession(true).setAttribute(SESSION_EPOCH, epoch);
		SecurityContext context = SecurityContextHolder.createEmptyContext();
		context.setAuthentication(authentication);
		SecurityContextHolder.setContext(context);
		this.contexts.saveContext(context, request, response);
		return response(authentication);
	}

	/** 세션에 적어 두는, 로그인이 열린 때의 세대의 이름. */
	static final String SESSION_EPOCH = "tabnit.sessionEpoch";

	/** 자기 비밀번호를 스스로 바꾸는 주소. 비밀번호를 바꿔야 하는 사람도 부를 수 있다. */
	static final String PASSWORD_CHANGES_PATH = "/api/v1/password-changes";

	/**
	 * 자기 비밀번호를 스스로 바꾼다 (규격의 changeOwnPassword, D7 9절 "사용자 관리", D2 AD-459). 누구의 것인지는 요청에서
	 * 받지 않는다: 로그인한 사람이다. 바꾸면 다른 곳에 열린 로그인은 끝나고 이 로그인은 이어진다.
	 */
	@PostMapping(PASSWORD_CHANGES_PATH)
	@Audited(action = "changeOwnPassword")
	SessionResponse changeOwnPassword(@RequestBody Map<String, Object> body, Authentication authentication,
			HttpServletRequest request) {
		// 비밀번호는 감사 기록에도, 오류의 문구에도 담지 않는다.
		if (!(body.get("currentPassword") instanceof String current) || current.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PASSWORD", "currentPassword",
					"지금의 비밀번호가 없습니다. 지금의 비밀번호를 넣어 다시 시도하세요.");
		}
		if (!(body.get("newPassword") instanceof String chosen) || chosen.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PASSWORD", "newPassword",
					"새 비밀번호가 없습니다. 새 비밀번호를 넣어 다시 시도하세요.");
		}
		AuditTrail.target("loginId", authentication.getName());
		HttpSession session = request.getSession(false);
		// 계정의 세대를 올리는 것과 이 세션에 새 세대를 적는 것을 이 세션의 자물쇠 하나로 묶는다 (카드 E-37, D2 AD-559).
		// 묶지 않으면 그 사이의 틈에 온 같은 로그인의 다른 요청 (화면이 뒤에서 보내는 것)이 세대가 다르다고 이 로그인을
		// 끊었다. 로그인을 확인하는 쪽은 세대가 다르면 같은 자물쇠를 잡고 세션의 세대를 다시 읽는다. 지금의 비밀번호가
		// 틀린 요청은 세대를 올리지 못하므로 아무것도 적지 않는다: 다른 곳에서 세대가 오르면 이 세션은 그대로 끝난다.
		Object mutex;
		try {
			mutex = session == null ? new Object() : org.springframework.web.util.WebUtils.getSessionMutex(session);
		}
		catch (IllegalStateException e) {
			// 로그인을 확인한 뒤 여기까지 오는 사이에 이 세션이 끝났다 (다른 곳에서 계정이 바뀌었다).
			throw new ApiProblemException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", null,
					"로그인이 끝났습니다. 계정이 바뀌었을 수 있습니다. 다시 로그인하세요.");
		}
		synchronized (mutex) {
			int epoch;
			try {
				epoch = this.accounts.changeOwnPassword(authentication.getName(), current, chosen, this.clock.instant());
			}
			catch (com.altumlab.tabnit.common.UserAccountRejectedException e) {
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, "PASSWORD_CHANGE_REJECTED", null, e.getMessage());
			}
			// 이 로그인은 이어 간다: 바꾼 것과 함께 읽은 새 세대를 적는다. 다른 곳에 열린 로그인은 옛 세대라 끝난다.
			// 세션의 번호도 새로 받는다: 비밀번호를 바꾸기 전의 세션 쿠키는 더 쓰이지 않는다.
			if (session != null) {
				try {
					session.setAttribute(SESSION_EPOCH, epoch);
					request.changeSessionId();
				}
				catch (IllegalStateException e) {
					// 그 사이에 이 세션이 끝났다 (다른 곳에서 계정이 바뀌었다). 비밀번호는 바뀌었다: 다음 요청이 다시
					// 로그인하라고 답한다.
				}
			}
		}
		return response(authentication);
	}

	private SessionResponse response(Authentication authentication) {
		// 로그인에 적힌 역할 가운데 제품이 아는 것. 역할을 선언한 차례다.
		java.util.Set<String> held = authentication.getAuthorities()
			.stream()
			.map(GrantedAuthority::getAuthority)
			.filter(authority -> authority.startsWith(ROLE_PREFIX))
			.map(authority -> authority.substring(ROLE_PREFIX.length()))
			.collect(java.util.stream.Collectors.toSet());
		java.util.List<com.altumlab.tabnit.common.Role> roles = java.util.Arrays.stream(com.altumlab.tabnit.common.Role.values())
			.filter(role -> held.contains(role.name()))
			.toList();
		if (roles.isEmpty()) {
			throw new IllegalStateException("로그인한 사람에게 역할이 없습니다");
		}
		// 계정이 없는 사람 (시험이 지어낸 로그인)은 바꿀 것이 없다.
		boolean mustChange = this.accounts.state(authentication.getName())
			.map(com.altumlab.tabnit.common.UserAccountState::mustChangePassword)
			.orElse(false);
		return new SessionResponse(authentication.getName(), roles.stream().map(Enum::name).toList(),
				com.altumlab.tabnit.common.Role.permissionsOf(roles).stream().map(Enum::name).toList(), this.installationZone.getId(),
				mustChange, this.documents.enabled(), this.documentModel.enabled(), this.assistant.enabled());
	}

}
