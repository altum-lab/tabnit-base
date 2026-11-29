package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.ApiToken;
import com.altumlab.tabnit.common.ApiTokens;
import com.altumlab.tabnit.common.AuditLogException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * 밖의 시스템이 토큰으로 부른 요청을 받는다 (D7 9절 "밖의 시스템이 쓰는 토큰", D2 AD-488).
 *
 * <p>요청이 {@code Authorization: Bearer 값} 으로 이 제품의 토큰 (값이 {@code tbn_} 로 시작한다)을 실었으면 그 요청은 토큰으로만 본다: 값이 맞고 쓸 수 있는 토큰이면 그
 * 토큰의 권한으로 부른 것이고, 아니면 401 이다. 함께 온 세션 쿠키로 넘어가지 않는다. 세션을 만들지 않고 로그인한 상태를
 * 저장하지도 않는다: 요청마다 다시 확인한다. 값이 맞는지는 common 의 {@link ApiTokens} 가 정하고, 지금이 언제인지는
 * 서버의 시계에서 읽어 넘긴다. 토큰의 값은 기록에 남기지 않는다.
 *
 * <p>토큰으로는 세션의 주소 (로그인, 내 정보, 로그아웃, 비밀번호 바꾸기)를 부르지 못한다: 사람의 로그인에 관한 일이다.
 */
final class ApiTokenFilter extends OncePerRequestFilter {

	private static final Logger log = LoggerFactory.getLogger(ApiTokenFilter.class);

	private static final String SCHEME = "Bearer";

	private final ApiTokens tokens;

	private final Clock clock;

	private final HandlerExceptionResolver problems;

	private final AuditTrail audit;

	// 주소는 권한의 규칙과 같은 방법으로 견준다 (퍼센트로 적은 글자를 푼 뒤에).
	private final PathPatternRequestMatcher session = PathPatternRequestMatcher.withDefaults()
		.matcher(SecurityConfiguration.SESSION_PATH);

	private final PathPatternRequestMatcher passwordChanges = PathPatternRequestMatcher.withDefaults()
		.matcher(HttpMethod.POST, SessionController.PASSWORD_CHANGES_PATH);

	ApiTokenFilter(ApiTokens tokens, Clock clock, HandlerExceptionResolver problems, AuditTrail audit) {
		this.tokens = tokens;
		this.clock = clock;
		this.problems = problems;
		this.audit = audit;
	}

	/** 토큰으로 부른 요청. 이름은 "token:이름"이고, 가진 권한이 로그인의 이름으로 적혀 있다. */
	static final class TokenAuthentication extends AbstractAuthenticationToken {

		private static final long serialVersionUID = 1L;

		private final String actor;

		TokenAuthentication(ApiToken token) {
			super(token.permissions()
				.stream()
				.map(permission -> new SimpleGrantedAuthority(SecurityConfiguration.PERMISSION_PREFIX + permission.name()))
				.toList());
			this.actor = token.actor();
			setAuthenticated(true);
		}

		/** 값은 담지 않는다. */
		@Override
		public Object getCredentials() {
			return null;
		}

		@Override
		public Object getPrincipal() {
			return this.actor;
		}

	}

	/**
	 * 요청이 이 제품의 토큰을 실었는가: Authorization 머리글이 "Bearer 값" 이고 (Bearer 는 큰 글자와 작은 글자를 가리지
	 * 않는다) 값이 이 제품의 토큰의 앞 글자 ({@value ApiTokenSecrets#PREFIX})로 시작한다.
	 */
	static boolean carriesToken(HttpServletRequest request) {
		return secret(request) != null;
	}

	/**
	 * 머리글이 실은 이 제품의 토큰의 값. 싣지 않았으면 null.
	 *
	 * <p>앞 글자가 다른 Bearer 값은 이 제품의 토큰이 아니다 (앞단의 인증 프록시가 모든 요청에 실어 보내는 것일 수 있다):
	 * 없는 것으로 보고 사람의 로그인의 길로 간다. 그 길에는 위조 요청 방어가 그대로 걸린다.
	 */
	private static String secret(HttpServletRequest request) {
		String header = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (header == null || header.length() <= SCHEME.length() || !header.regionMatches(true, 0, SCHEME, 0, SCHEME.length())
				|| header.charAt(SCHEME.length()) != ' ') {
			return null;
		}
		String value = header.substring(SCHEME.length()).strip();
		return value.startsWith(ApiTokenSecrets.PREFIX) ? value : null;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String secret = secret(request);
		if (secret == null) {
			chain.doFilter(request, response);
			return;
		}
		// 이 요청은 토큰으로만 본다: 세션에서 읽은 로그인을 쓰지 않는다. 빈 문맥으로 바꿔 둔다 (세션에는 저장하지 않는다).
		SecurityContext context = SecurityContextHolder.createEmptyContext();
		SecurityContextHolder.setContext(context);
		Optional<ApiToken> token;
		try {
			token = this.tokens.authenticate(secret, this.clock.instant());
		}
		catch (RuntimeException e) {
			// 토큰을 확인하지 못했다 (저장소에 닿지 못했다). 받지 않고 공통 오류 형식으로 답한다. 값은 적지 않는다.
			log.error("토큰을 확인하지 못했습니다: {} {}", request.getMethod(), request.getRequestURI(), e);
			if (this.problems.resolveException(request, response, null, e) == null) {
				throw e;
			}
			return;
		}
		if (token.isEmpty()) {
			// 틀렸는지, 만료됐는지, 폐기했는지를 가리지 않는다. 누구인지 모르므로 감사 기록에 남기지 않는다 (D2 AD-274).
			this.problems.resolveException(request, response, null, new ApiProblemException(HttpStatus.UNAUTHORIZED,
					"UNAUTHENTICATED", null, "토큰을 받을 수 없습니다. 값이 틀렸거나, 만료됐거나, 폐기한 토큰입니다. 토큰을 확인하거나"
							+ " 관리자에게 새 토큰을 요청하세요."));
			return;
		}
		context.setAuthentication(new TokenAuthentication(token.get()));
		if (this.session.matches(request) || this.passwordChanges.matches(request)) {
			try {
				this.audit.denied(request, "TOKEN");
			}
			catch (AuditLogException e) {
				log.error("거부한 요청을 감사 기록에 남기지 못했습니다: {} {} ({})", request.getMethod(), request.getRequestURI(),
						token.get().actor(), e);
			}
			this.problems.resolveException(request, response, null, new ApiProblemException(HttpStatus.FORBIDDEN, "FORBIDDEN",
					null, "토큰으로는 로그인, 내 정보, 로그아웃, 비밀번호 바꾸기를 부를 수 없습니다. 사람의 로그인으로 하세요."));
			return;
		}
		chain.doFilter(request, response);
	}

}
