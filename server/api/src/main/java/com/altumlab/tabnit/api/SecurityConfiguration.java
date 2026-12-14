package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.AuditLogException;
import com.altumlab.tabnit.common.LoginAttempt;
import com.altumlab.tabnit.common.Permission;
import com.altumlab.tabnit.common.Role;
import com.altumlab.tabnit.common.UserAccounts;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.authentication.logout.LogoutFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * 로그인하지 않으면 API 를 쓸 수 없게 한다 (E-02, D7 9절).
 *
 * <p>서버 세션과 쿠키로 로그인한 상태를 유지한다 (D2 AD-262). 세션, 쿠키, 위조 요청 방어는 Spring Security 의 것을 쓰고
 * 직접 짜지 않는다 (D2 AD-263). 아이디와 비밀번호가 맞는지, 막혀 있는지는 common 의 {@link UserAccounts} 가 정한다.
 *
 * <p>어느 API 가 어느 권한을 요구하는지도 여기 한 곳에 적는다 (E-06, E-29, D7 2절 "역할과 권한"). API 는 권한의
 * 이름으로 지키고, 사람은 권한의 묶음인 역할을 갖는다 (D2 AD-470, AD-486). 새 API 는 따로 적지 않으면 "보기"의 것이다:
 * 저장된 것을 바꾸는 API 는 여기에 그 권한을 적는다.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

	static final String SESSION_PATH = "/api/v1/session";

	// 저장된 것을 바꾸는 API 가운데 컨트롤러가 주소를 상수로 두지 않은 것. 컨트롤러의 주소와 같아야 한다 (RolesApiTests 가 본다).
	private static final String EDITIONS_PATH = "/api/v1/editions";

	private static final String MAPPING_TESTS_PATH = "/api/v1/mapping-tests";

	private static final String ACTION_DECISIONS_PATH = "/api/v1/action-decisions";

	private static final String ACTION_BULK_DECISIONS_PATH = "/api/v1/action-bulk-decisions";

	private static final String ACTION_ASSIGNMENTS_PATH = "/api/v1/action-assignments";

	/** 토큰이 가진 권한을 로그인에 적는 이름의 앞 글자. 사람의 역할 ({@link SessionController#ROLE_PREFIX})과 겹치지 않는다. */
	static final String PERMISSION_PREFIX = "PERMISSION_";

	/**
	 * 그 권한으로 부를 수 있는 로그인의 이름들. 권한의 규칙은 "이 가운데 하나를 가졌는가"로 적는다: 사람은 그 권한을 가진
	 * 역할로, 밖의 시스템의 토큰은 그 권한의 이름으로 지난다 (D2 AD-488).
	 */
	private static String[] holding(Permission permission) {
		return java.util.stream.Stream
			.concat(Role.holding(permission).stream().map(role -> SessionController.ROLE_PREFIX + role.name()),
					java.util.stream.Stream.of(PERMISSION_PREFIX + permission.name()))
			.toArray(String[]::new);
	}

	private static final Logger log = LoggerFactory.getLogger(SecurityConfiguration.class);

	/** 로그인한 사람을 세션에 담고 읽는 곳. 로그인 API 와 필터가 같은 것을 쓴다. */
	/**
	 * 세션마다 자물쇠 하나를 정해 둔다 (카드 E-37, D2 AD-559). 스스로 비밀번호를 바꾸는 일과 로그인을 확인하는 일이 같은
	 * 세션에서 겹칠 때 같은 것을 잡게 한다: 이것이 없으면 자물쇠는 세션의 객체 자체이고, 요청마다 같은 객체인지는 서버의
	 * 구현에 달려 있다.
	 */
	@Bean
	org.springframework.web.util.HttpSessionMutexListener sessionMutexListener() {
		return new org.springframework.web.util.HttpSessionMutexListener();
	}

	@Bean
	SecurityContextRepository securityContextRepository() {
		return new HttpSessionSecurityContextRepository();
	}

	/**
	 * 아이디와 비밀번호를 확인한다. 판단은 common 이 하고, 지금이 언제인지는 서버의 시계에서 읽어 넘긴다.
	 *
	 * <p>없는 아이디, 틀린 비밀번호, 막힌 계정을 가리지 않고 같은 실패로 낸다 (D7 9절).
	 */
	@Bean
	AuthenticationManager authenticationManager(UserAccounts accounts, Clock clock) {
		return authentication -> {
			LoginAttempt attempt = accounts.authenticate(authentication.getName(), (String) authentication.getCredentials(),
					clock.instant());
			if (attempt.outcome() == LoginAttempt.Outcome.LOCKED) {
				// 답은 틀린 비밀번호와 같다. 감사 기록에만 가려 남긴다 (SessionController).
				throw new org.springframework.security.authentication.LockedException("로그인하지 못했습니다");
			}
			if (attempt.outcome() != LoginAttempt.Outcome.SUCCEEDED) {
				throw new BadCredentialsException("로그인하지 못했습니다");
			}
			// 비밀번호는 담지 않는다.
			UsernamePasswordAuthenticationToken token = UsernamePasswordAuthenticationToken.authenticated(
					attempt.account().loginId(), null,
					attempt.account().roles().stream()
						.map(role -> new SimpleGrantedAuthority(SessionController.ROLE_PREFIX + role.name()))
						.toList());
			// 역할과 같은 때에 읽은 로그인의 세대. 로그인 API 가 세션에 적는다 (D2 AD-459).
			token.setDetails(attempt.sessionEpoch());
			return token;
		};
	}

	/** HTTP 서버로 뜰 때만 있다. 사용자를 만드는 실행은 HTTP 없이 뜬다 (D7 9절). */
	@Bean
	@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
	SecurityFilterChain securityFilterChain(HttpSecurity http, SecurityContextRepository contexts,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver problems, AuditTrail audit, UserAccounts accounts,
			com.altumlab.tabnit.common.ApiTokens tokens, Clock clock) throws Exception {
		http.authorizeHttpRequests(requests -> requests
			// 오류를 그리는 내부 전달.
			.dispatcherTypeMatchers(DispatcherType.ERROR)
			.permitAll()
			.requestMatchers(HttpMethod.POST, SESSION_PATH)
			.permitAll()
			// 서버가 떠 있는지는 로그인 없이 볼 수 있다. 그 밖의 운영 주소는 로그인해야 한다.
			.requestMatchers("/actuator/health", "/actuator/health/**")
			.permitAll()
			// 로그아웃은 로그아웃 필터가 맡아 여기까지 오지 않는다: 역할이 무엇이든 로그아웃한다.
			// Pack 관리: 적재, 서버에 놓인 Pack 의 폴더 보기 (D2 AD-416), 검증 질문 돌리기 (D2 AD-422).
			.requestMatchers(HttpMethod.POST, PackLoadsController.PATH, PackLoadsController.ROLLBACKS_PATH)
			.hasAnyAuthority(holding(Permission.PACK_MANAGE))
			.requestMatchers(PackLoadsController.FOLDERS_PATH, PackLoadsController.ARCHIVES_PATH)
			.hasAnyAuthority(holding(Permission.PACK_MANAGE))
			// 적재의 요청, 요청의 목록, 승인과 반려 (D2 AD-498).
			.requestMatchers(PackLoadRequestsController.PATH, PackLoadRequestsController.DECISIONS_PATH)
			.hasAnyAuthority(holding(Permission.PACK_MANAGE))
			.requestMatchers(VerificationController.PATH)
			.hasAnyAuthority(holding(Permission.PACK_MANAGE))
			// 규칙 워크벤치: 작업 사본을 보고, 고치고, 검토하고, 배포한다 (D2 AD-566). 방식을 가리지 않고 묶는다.
			.requestMatchers(RuleDraftsController.PATHS)
			.hasAnyAuthority(holding(Permission.PACK_MANAGE))
			// 변동 관리: 다시 처리, 변동 이벤트의 철회와 되돌리기 (D2 AD-460). 철회의 차례를 보는 것은 "보기"다.
			.requestMatchers(HttpMethod.POST, UnprocessedChangesController.REPROCESS_PATH)
			.hasAnyAuthority(holding(Permission.CHANGE_MANAGE))
			.requestMatchers(HttpMethod.POST, ChangeEventWithdrawalsController.PATH)
			.hasAnyAuthority(holding(Permission.CHANGE_MANAGE))
			// 감사 보기: 감사 기록 (D2 AD-414), 해시 체인의 검증 (D2 AD-445). 방식을 가리지 않고 묶는다.
			.requestMatchers(AuditRecordsController.PATH, AuditRecordsController.EXPORTS_PATH)
			.hasAnyAuthority(holding(Permission.AUDIT_READ))
			.requestMatchers(AuditChainController.PATH)
			.hasAnyAuthority(holding(Permission.AUDIT_READ))
			// 사용자 관리 (D2 AD-459). 밖의 시스템이 쓰는 토큰을 만들고 폐기하는 것도 여기다 (D2 AD-488).
			.requestMatchers(UsersController.PATH, UsersController.UPDATES_PATH, ApiTokensController.PATH,
					ApiTokensController.REVOCATIONS_PATH)
			.hasAnyAuthority(holding(Permission.USER_MANAGE))
			.requestMatchers("/actuator/**")
			.hasAnyAuthority(holding(Permission.SYSTEM))
			// 문서 통합의 모델 자리의 연결 시험 (카드 M-14, D2 AD-608): 서버를 운영하는 사람의 일이다. 소스의 연결 테스트와 같다.
			.requestMatchers(ModelController.TESTS_PATH)
			.hasAnyAuthority(holding(Permission.SYSTEM))
			// 시스템: 모의 발송함 (D2 AD-508). 모든 사람의 알림의 내용이 들어 있다.
			.requestMatchers(MockMailsController.PATH)
			.hasAnyAuthority(holding(Permission.SYSTEM))
			// 시스템: 백업을 보고, 뜨고, 내려받고, 올리고, 복원한다 (D2 AD-564). 백업은 저장소의 모든 자료다.
			.requestMatchers(BackupsController.PATH, BackupsController.FILES_PATH, BackupsController.SUMMARY_UPLOADS_PATH,
					BackupsController.UPLOADS_PATH, BackupsController.RESTORES_PATH)
			.hasAnyAuthority(holding(Permission.SYSTEM))
			// 시스템: 소스를 등록하고, 고치고, 연결을 시험한다 (D2 AD-489). 소스의 목록을 보는 것은 "보기"다.
			.requestMatchers(HttpMethod.POST, SourcesController.PATH, SourcesController.UPDATES_PATH,
					SourcesController.CONNECTION_TESTS_PATH)
			.hasAnyAuthority(holding(Permission.SYSTEM))
			// 판 올리기: 판을 올린다, 올리지 않고 매핑에 돌려 본다, 소스에서 읽어 온다, 개체를 하나씩 등록한다 (변경 묶음
			// 하나다, D2 AD-495), 격리된 행을 판정한다 (승인은 행을 넣는 일이다, D2 AD-496),
			// 읽지 못한 행을 확인해 닫는다 (판을 올린 사람의 일이다, D2 AD-562),
			// 서명이 붙은 변동 피드를 넣는다 (변경 묶음이다, D2 AD-497).
			.requestMatchers(HttpMethod.POST, EDITIONS_PATH, MAPPING_TESTS_PATH, SourceCollectionsController.PATH,
					SourceCollectionRunsController.PATH, SourceCollectionRunsController.SCHEDULES_PATH,
					EntityRegistrationController.PATH, QuarantinedRowsController.DECISIONS_PATH,
					UnreadableRowsController.ACKNOWLEDGEMENTS_PATH,
					QuarantineRulesController.UPDATES_PATH, ChangeFeedsController.PATH,
					RelationRegistrationController.PATH, RelationEndsController.PATH, RelationEndsController.RELEASES_PATH,
					// 문서 통합: 문서의 개정을 올리고 거둔다 (확정하면 판이 된다. D7 10-1절, D2 AD-599).
					DocumentsController.PATH, DocumentsController.WITHDRAWALS_PATH, DocumentsController.LINK_DECISIONS_PATH,
					DocumentsController.CONFIRMATIONS_PATH, DocumentsController.LINK_SUGGESTIONS_PATH,
					DocumentsController.EMBEDDINGS_PATH,
					// 관계의 제안: 모델에게 청하고, 확인하거나 물리친다 (확인하면 관계의 등록이 된다. D7 10-2절). 보는 것은 "보기"다.
					RelationSuggestionsController.PATH, RelationSuggestionsController.DECISIONS_PATH)
			.hasAnyAuthority(holding(Permission.EDITION_WRITE))
			// 조치 결정: 상태를 바꾼다 (하나씩, 묶어서), 담당자를 바꾼다.
			.requestMatchers(HttpMethod.POST, ACTION_DECISIONS_PATH, ACTION_BULK_DECISIONS_PATH, ACTION_ASSIGNMENTS_PATH)
			.hasAnyAuthority(holding(Permission.ACTION_DECIDE))
			// 그 밖의 API 는 "보기"다 (자기 수신함의 읽음 표시 포함). 역할이 하나도 없는 사람은 아무것도 부르지 못한다.
			.requestMatchers("/api/**")
			.hasAnyAuthority(holding(Permission.READ))
			// 화면의 파일. 화면이 떠야 로그인할 수 있다.
			.requestMatchers(HttpMethod.GET, "/**")
			.permitAll()
			.requestMatchers(HttpMethod.HEAD, "/**")
			.permitAll()
			.anyRequest()
			.denyAll());
		http.securityContext(context -> context.securityContextRepository(contexts));
		// 위조 요청 방어: 서버가 XSRF-TOKEN 쿠키로 준 값을 화면이 X-XSRF-TOKEN 헤더에 실어 보낸다 (D2 AD-267).
		// 이 제품의 토큰을 실은 요청에는 위조 요청 방어를 걸지 않는다 (D2 AD-488): 그 요청은 쿠키가 아니라 머리글의
		// 토큰으로만 받고, 브라우저는 다른 곳의 화면이 그 머리글을 싣게 두지 않는다. 토큰이 틀리면 세션이 있어도 401 이다
		// (아래의 필터). 앞 글자가 다른 Bearer 값은 토큰으로 보지 않는다: 세션의 길로 가고 방어가 그대로 걸린다.
		http.csrf(csrf -> csrf.spa().ignoringRequestMatchers(ApiTokenFilter::carriesToken));
		http.addFilterBefore(new ApiTokenFilter(tokens, clock, problems, audit), CsrfFilter.class);
		http.addFilterAfter(new CsrfCookieFilter(), CsrfFilter.class);
		http.logout(logout -> logout
			.logoutRequestMatcher(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.DELETE, SESSION_PATH))
			// 로그아웃을 감사 기록에 남긴다. 세션을 끝내기 전에 남기고, 남기지 못하면 로그아웃하지 않는다.
			// 로그인하지 않은 채로 부른 로그아웃은 남기지 않는다 (누구인지 모른다).
			.addLogoutHandler((request, response, authentication) -> {
				if (authentication != null) {
					audit.logout(authentication.getName());
				}
			})
			.logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)));
		// 로그아웃을 남기지 못했을 때 공통 오류 형식으로 답한다. 로그아웃 필터는 오류를 처리하는 곳보다 앞에 있다.
		http.addFilterBefore(new OncePerRequestFilter() {
			@Override
			protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
					throws ServletException, IOException {
				try {
					chain.doFilter(request, response);
				}
				catch (AuditLogException e) {
					if (response.isCommitted()) {
						throw e;
					}
					problems.resolveException(request, response, null, e);
				}
			}
		}, LogoutFilter.class);
		PathPatternRequestMatcher api = PathPatternRequestMatcher.withDefaults().matcher("/api/**");
		PathPatternRequestMatcher session_ = PathPatternRequestMatcher.withDefaults().matcher(SESSION_PATH);
		PathPatternRequestMatcher passwordChanges = PathPatternRequestMatcher.withDefaults()
			.matcher(HttpMethod.POST, SessionController.PASSWORD_CHANGES_PATH);
		// 로그인해 있는 사람의 계정이 그 사이에 바뀌었는지를 요청마다 본다 (D2 AD-459).
		http.addFilterBefore(new OncePerRequestFilter() {
			@Override
			protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
					throws ServletException, IOException {
				jakarta.servlet.http.HttpSession session = request.getSession(false);
				Object opened = session == null ? null : session.getAttribute(SessionController.SESSION_EPOCH);
				org.springframework.security.core.Authentication who = org.springframework.security.core.context.SecurityContextHolder
					.getContext()
					.getAuthentication();
				// 로그인 API 로 열린 로그인만 본다. 세대가 적혀 있지 않은 것은 이 서버가 연 로그인이 아니다.
				// 토큰으로 온 요청은 사람의 로그인이 아니다: 함께 온 세션 쿠키가 있어도 그 세션을 보지도 끝내지도 않는다.
				if (opened instanceof Integer epoch && who != null && who.isAuthenticated()
						&& !(who instanceof ApiTokenFilter.TokenAuthentication)) {
					java.util.Optional<com.altumlab.tabnit.common.UserAccountState> state = accounts.state(who.getName());
					// 로그인할 때의 역할들과 지금의 역할들이 꼭 같은가.
					java.util.Set<String> held = who.getAuthorities()
						.stream()
						.map(org.springframework.security.core.GrantedAuthority::getAuthority)
						.filter(authority -> authority.startsWith(SessionController.ROLE_PREFIX))
						.collect(java.util.stream.Collectors.toSet());
					boolean sameRole = state.map(found -> found.roles()
						.stream()
						.map(role -> SessionController.ROLE_PREFIX + role.name())
						.collect(java.util.stream.Collectors.toSet())
						.equals(held)).orElse(false);
					// 세대가 같아도 역할이 다르면 끝낸다: 세대만으로 놓치는 틈이 있어도 옛 역할로 일하지 못한다.
					// 세대가 다르면 이 세션의 자물쇠를 잡고 세션의 세대를 한 번 다시 읽는다 (카드 E-37, D2 AD-559): 이 세션이
					// 스스로 비밀번호를 바꾸는 중이면 계정의 세대가 먼저 오르고 세션의 세대는 같은 자물쇠 안에서 바로 뒤에
					// 적힌다. 그 사이의 요청이 이 로그인을 끊지 않게 한다. 다른 까닭으로 세대가 오른 세션은 다시 읽어도 옛
					// 세대라 그대로 끝난다.
					boolean sameEpoch = state.isPresent() && state.get().sessionEpoch() == epoch;
					if (state.isPresent() && !sameEpoch) {
						try {
							synchronized (org.springframework.web.util.WebUtils.getSessionMutex(session)) {
								sameEpoch = session.getAttribute(SessionController.SESSION_EPOCH) instanceof Integer written
										&& written == state.get().sessionEpoch();
							}
						}
						catch (IllegalStateException e) {
							// 그 사이에 세션이 끝났다: 아래에서 끝난 것으로 답한다.
							sameEpoch = false;
						}
					}
					if (state.isEmpty() || !state.get().active() || !sameEpoch || !sameRole) {
						// 역할이나 비밀번호가 바뀌었거나 쓰지 않음으로 바뀌었다. 이 로그인을 끝낸다.
						try {
							session.invalidate();
						}
						catch (IllegalStateException e) {
							// 같은 로그인의 다른 요청이 방금 끝냈다. 끝난 것은 같다: 아래의 답 (401)을 그대로 준다.
							// (잡지 않으면 함께 온 요청 가운데 뒤의 것이 500 으로 답했다. 카드 E-37.)
						}
						org.springframework.security.core.context.SecurityContextHolder.clearContext();
						problems.resolveException(request, response, null, new ApiProblemException(HttpStatus.UNAUTHORIZED,
								"UNAUTHENTICATED", null, "로그인이 끝났습니다. 계정이 바뀌었을 수 있습니다. 다시 로그인하세요."));
						return;
					}
					// 주소는 권한의 규칙과 같은 방법으로 견준다 (퍼센트로 적은 글자를 푼 뒤에). 글자 그대로 견주면
					// "/%61pi/…" 처럼 적어 지나갈 수 있다.
					if (state.get().mustChangePassword() && api.matches(request) && !session_.matches(request)
							&& !passwordChanges.matches(request)) {
						// 임시 비밀번호다. 바꾸기 전에는 내 정보를 묻는 것, 로그아웃, 비밀번호 바꾸기만 한다.
						// 막은 것을 감사 기록에 남긴다.
						try {
							audit.denied(request, "PASSWORD_CHANGE_REQUIRED");
						}
						catch (AuditLogException e) {
							log.error("거부한 요청을 감사 기록에 남기지 못했습니다: {} {} (아이디 {})", request.getMethod(),
									request.getRequestURI(), who.getName(), e);
						}
						problems.resolveException(request, response, null, new ApiProblemException(HttpStatus.FORBIDDEN,
								"PASSWORD_CHANGE_REQUIRED", null, "비밀번호를 먼저 바꿔야 합니다. 관리자가 정해 준 임시 비밀번호를 새"
										+ " 비밀번호로 바꾼 뒤 다시 시도하세요."));
						return;
					}
				}
				chain.doFilter(request, response);
			}
		}, org.springframework.security.web.access.intercept.AuthorizationFilter.class);
		// 로그인 화면으로 보내지 않는다. 공통 오류 형식으로 답한다 (D7 2절).
		http.exceptionHandling(handling -> handling
			.authenticationEntryPoint((request, response, e) -> problems.resolveException(request, response, null,
					new ApiProblemException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", null,
							"로그인이 필요합니다. 로그인한 뒤 다시 시도하세요.")))
			.accessDeniedHandler((request, response, e) -> {
				if (e instanceof CsrfException) {
					// 위조 요청 방어의 토큰이 없거나 틀렸다.
					denied(audit, request, true);
					problems.resolveException(request, response, null, new ApiProblemException(HttpStatus.FORBIDDEN,
							"FORBIDDEN", null, "요청을 받을 수 없습니다. 화면을 새로 고친 뒤 다시 시도하세요."));
					return;
				}
				denied(audit, request, false);
				problems.resolveException(request, response, null, new ApiProblemException(HttpStatus.FORBIDDEN,
						"FORBIDDEN", null, "이 일을 할 권한이 없습니다. 필요하면 관리자에게 요청하세요."));
			}));
		// 로그인하지 않은 요청 때문에 세션을 만들지 않는다.
		http.requestCache(cache -> cache.disable());
		return http.build();
	}

	/**
	 * 거부한 요청을 감사 기록에 남긴다 (common 지침: 권한이 없는 요청은 거부하고 그 사실도 남긴다).
	 * 남기지 못해도 거부는 한다: 그 사실은 서버의 로그에 적는다.
	 */
	private static void denied(AuditTrail audit, HttpServletRequest request, boolean csrf) {
		try {
			audit.denied(request, csrf);
		}
		catch (AuditLogException e) {
			log.error("거부한 요청을 감사 기록에 남기지 못했습니다: {} {} (아이디 {})", request.getMethod(),
					request.getRequestURI(), request.getUserPrincipal() == null ? "-" : request.getUserPrincipal().getName(), e);
		}
	}

	/**
	 * 화면이 내 정보를 물을 때 위조 요청 방어의 토큰을 쿠키로 내보낸다.
	 *
	 * <p>토큰은 누가 읽을 때에야 만들어진다. 화면은 처음 열릴 때 내 정보를 묻고, 그 응답의 쿠키로 토큰을 받는다 (D7 9절).
	 */
	private static final class CsrfCookieFilter extends OncePerRequestFilter {

		@Override
		protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
				throws ServletException, IOException {
			if (HttpMethod.GET.matches(request.getMethod()) && SESSION_PATH.equals(request.getRequestURI())
					&& request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken token) {
				token.getToken();
			}
			chain.doFilter(request, response);
		}

	}

}
