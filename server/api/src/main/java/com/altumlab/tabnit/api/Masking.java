package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.Permission;
import com.altumlab.tabnit.common.Role;
import com.altumlab.tabnit.pack.PackDefinition;
import java.util.Collections;
import java.util.Optional;
import java.util.SortedSet;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 속성의 가림 (카드 B-46, D7 2절 "속성의 가림", D2 AD-577).
 *
 * <p>Pack 이 가릴 속성으로 적은 속성의 값은 "가린 값 보기" 권한 ({@link Permission#SENSITIVE_READ})이 있는 요청에만 준다.
 * 가리는 일은 api 가 한다: 엔진 (pack, core, link, rules)은 누가 묻는지 모르고 값을 그대로 읽는다. 답을 만드는 곳은
 * 이 클래스에 묻는다: 이 요청에 가릴 속성이 무엇인가.
 *
 * <p><b>두 가지로 가린다.</b> 어느 속성의 값인지가 분명한 자리 (속성 값, 바뀐 값의 앞뒤, 제약의 위반)는 그 속성의 것만
 * 가린다. 원본의 글이 통째로 실리는 자리 (판의 알림의 세부, 격리된 행의 칸, 규칙이 실패한 값)는 그 Pack 에 가릴 속성이
 * 하나라도 있으면 통째로 가린다: 어느 글이 어느 속성의 값인지 따지지 않아 빠지는 길이 없다. 검증 질문의 결과와 규칙
 * 워크벤치의 사전 점검은 가리지 않고 거부한다 (403).
 * 가린 자리에는 값 대신 null 을 주고 {@code masked: true} 를 함께 준다 ("없다"와 "가렸다"를 가른다).
 *
 * <p>요청이 아닌 실행 (예약된 수집, 명령)은 가리지 않는다: 답을 받는 사람이 없다. 요청을 처리하는 중에는 로그인이 없거나
 * 로그인하지 않은 것이면 가린다.
 */
final class Masking {

	/** 가린 자리의 문구. 값이 실리던 글의 자리에 쓴다. */
	static final String MASKED_TEXT = "가린 값 보기 권한이 없어 내용을 가렸습니다.";

	private Masking() {
	}

	/** 이 요청에서 가린 값을 주지 않기로 한 동안의 표시 (요청의 속성). */
	private static final String WITHHELD = Masking.class.getName() + ".withheld";

	/**
	 * 일을 하는 동안에는 이 요청이 가린 값을 보지 못하는 것으로 한다: 그 권한이 있는 사람의 요청이어도 그렇다. AI 도우미가
	 * 모델에 건넬 자료를 읽을 때 쓴다 (가릴 값은 모델에 가린 채로만 보낸다: D2 AD-618).
	 */
	static <T> T withheld(java.util.function.Supplier<T> work) {
		org.springframework.web.context.request.RequestAttributes request = org.springframework.web.context.request.RequestContextHolder
			.getRequestAttributes();
		if (request == null) {
			throw new IllegalStateException("요청을 처리하는 중이 아닙니다: 가린 값을 주지 않는 표시를 둘 곳이 없습니다.");
		}
		Object before = request.getAttribute(WITHHELD, org.springframework.web.context.request.RequestAttributes.SCOPE_REQUEST);
		request.setAttribute(WITHHELD, Boolean.TRUE, org.springframework.web.context.request.RequestAttributes.SCOPE_REQUEST);
		try {
			return work.get();
		}
		finally {
			if (before == null) {
				request.removeAttribute(WITHHELD, org.springframework.web.context.request.RequestAttributes.SCOPE_REQUEST);
			}
		}
	}

	/** 이 요청이 가린 값을 보는가. */
	static boolean sees() {
		org.springframework.web.context.request.RequestAttributes current = org.springframework.web.context.request.RequestContextHolder
			.getRequestAttributes();
		if (current != null
				&& current.getAttribute(WITHHELD, org.springframework.web.context.request.RequestAttributes.SCOPE_REQUEST) != null) {
			return false;
		}
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication == null) {
			// 요청을 처리하는 중인데 로그인이 없으면 가린다 (닫힌 쪽이 기본이다). 가리지 않는 것은 요청이 아닌 실행뿐이다:
			// 예약된 수집, 명령. 그 실행의 답은 밖으로 나가지 않는다.
			return org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() == null;
		}
		if (authentication instanceof AnonymousAuthenticationToken || !authentication.isAuthenticated()) {
			return false;
		}
		for (GrantedAuthority granted : authentication.getAuthorities()) {
			String name = granted.getAuthority();
			if (name == null) {
				continue;
			}
			if (name.equals(SecurityConfiguration.PERMISSION_PREFIX + Permission.SENSITIVE_READ.name())) {
				return true;
			}
			if (name.startsWith(SessionController.ROLE_PREFIX)) {
				for (Role role : Role.holding(Permission.SENSITIVE_READ)) {
					if (name.equals(SessionController.ROLE_PREFIX + role.name())) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/** 이 요청에 가릴 그 Pack 의 속성의 이름들. 가린 값을 보는 요청이면 비어 있다. */
	static SortedSet<String> hidden(PackDefinition pack) {
		if (pack == null || sees()) {
			return Collections.emptySortedSet();
		}
		return pack.sensitiveAttributes();
	}

	static SortedSet<String> hidden(Optional<PackDefinition> pack) {
		return hidden(pack.orElse(null));
	}

	/** 이 요청에 그 Pack 의 원본의 글을 통째로 가리는가: 가릴 속성이 하나라도 있고 권한이 없을 때다. */
	static boolean hidesText(PackDefinition pack) {
		return !hidden(pack).isEmpty();
	}

	static boolean hidesText(Optional<PackDefinition> pack) {
		return hidesText(pack.orElse(null));
	}

	/** 가려서 준 것을 이 요청의 감사 기록에 남긴다 (값은 남기지 않는다). 여러 번 불러도 된다. */
	static void noteMasked() {
		org.springframework.web.context.request.RequestAttributes request = org.springframework.web.context.request.RequestContextHolder
			.getRequestAttributes();
		if (request != null && request.getAttribute(NOTED, org.springframework.web.context.request.RequestAttributes.SCOPE_REQUEST) == null) {
			request.setAttribute(NOTED, Boolean.TRUE, org.springframework.web.context.request.RequestAttributes.SCOPE_REQUEST);
			AuditTrail.detail("masked", "true");
		}
	}

	private static final String NOTED = Masking.class.getName() + ".noted";

	/**
	 * 일을 하는 동안 가려서 준 것이 있었는지를 새로 본다: 이 요청이 앞서 가린 것을 이미 남겼어도 그 일 안에서 가리면 다시 알린다.
	 * 일이 끝나면 앞의 표시로 되돌린다. 한 요청이 서버 안에서 조회를 여러 번 하고 조회마다의 줄을 남길 때 쓴다 (D2 AD-634).
	 */
	static <T> T notingAfresh(java.util.function.Supplier<T> work) {
		org.springframework.web.context.request.RequestAttributes request = org.springframework.web.context.request.RequestContextHolder
			.getRequestAttributes();
		if (request == null) {
			return work.get();
		}
		Object before = request.getAttribute(NOTED, org.springframework.web.context.request.RequestAttributes.SCOPE_REQUEST);
		request.removeAttribute(NOTED, org.springframework.web.context.request.RequestAttributes.SCOPE_REQUEST);
		try {
			return work.get();
		}
		finally {
			if (before == null) {
				request.removeAttribute(NOTED, org.springframework.web.context.request.RequestAttributes.SCOPE_REQUEST);
			}
			else {
				request.setAttribute(NOTED, before, org.springframework.web.context.request.RequestAttributes.SCOPE_REQUEST);
			}
		}
	}
}
