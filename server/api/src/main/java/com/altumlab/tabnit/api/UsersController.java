package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.Role;
import com.altumlab.tabnit.common.UserAccountDetail;
import com.altumlab.tabnit.common.UserAccountRejectedException;
import com.altumlab.tabnit.common.UserAccounts;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 사용자를 보고, 만들고, 바꾼다 (규격의 listUsers, createUser, updateUser. D7 9절 "사용자 관리", D2 AD-459, AD-486).
 * 사용자 관리 권한이 있는 사람만 부른다 (보안 구성이 막는다).
 *
 * <p>받고, 확인하고, 넘기고, 돌려준다. 계정의 규칙 (아이디와 비밀번호의 모양, 사용자를 관리할 마지막 사람)은 common 이 정한다.
 * 비밀번호는 응답에도, 감사 기록에도, 오류의 문구에도 담지 않는다.
 */
@RestController
class UsersController {

	static final String PATH = "/api/v1/users";

	static final String UPDATES_PATH = "/api/v1/user-updates";

	private final UserAccounts accounts;

	private final Clock clock;

	UsersController(UserAccounts accounts, Clock clock) {
		this.accounts = accounts;
		this.clock = clock;
	}

	/**
	 * 규격의 User.
	 *
	 * @param locked 지금 로그인이 막혀 있는가 (서버의 시계로 본다)
	 * @param lockedUntil 막혀 있으면 언제까지인가. 아니면 null
	 */
	record User(String loginId, List<String> roles, boolean active, boolean locked, String lockedUntil, boolean mustChangePassword,
			String createdAt) {
	}

	/** 규격의 UserList. 아이디의 글자 코드 순이다. */
	record UserList(List<User> users) {
	}

	/** 규격의 UserUpdate. @param changed 무엇이 바뀌었는가. 이미 그 상태였으면 거짓 */
	record Updated(User user, boolean changed) {
	}

	@GetMapping(PATH)
	@Audited(action = "listUsers")
	UserList list() {
		Instant now = this.clock.instant();
		return new UserList(this.accounts.list().stream().map(one -> user(one, now)).toList());
	}

	@PostMapping(PATH)
	@Audited(action = "createUser")
	User create(@RequestBody Map<String, Object> body) {
		String loginId = loginId(body);
		AuditTrail.target("loginId", loginId);
		java.util.Set<Role> roles = roles(body);
		AuditTrail.detail("roles", names(roles));
		String password = password(body);
		if (this.accounts.find(loginId).isPresent()) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "USER_EXISTS", "loginId",
					"그 아이디의 사용자가 이미 있습니다. 다른 아이디로 정하세요.");
		}
		try {
			// 관리자가 정한 것은 임시 비밀번호다: 그 사람은 처음 로그인한 뒤 바꿔야 한다.
			this.accounts.createByAdmin(loginId, password, roles, this.clock.instant());
		}
		catch (UserAccountRejectedException e) {
			if (this.accounts.find(loginId).isPresent()) {
				// 확인한 뒤에 다른 요청이 같은 아이디로 먼저 만들었다.
				throw new ApiProblemException(HttpStatus.CONFLICT, "USER_EXISTS", "loginId",
						"그 아이디의 사용자가 이미 있습니다. 다른 아이디로 정하세요.");
			}
			// 아이디나 비밀번호가 규칙에 맞지 않는다. 문구는 common 이 쓴 사용자 문구다: 비밀번호는 담기지 않는다.
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "USER_REJECTED", null, e.getMessage());
		}
		return one(loginId);
	}

	@PostMapping(UPDATES_PATH)
	@Audited(action = "updateUser")
	Updated update(@RequestBody Map<String, Object> body, Authentication authentication) {
		String loginId = loginId(body);
		AuditTrail.target("loginId", loginId);
		if (!(body.get("change") instanceof String change)
				|| !List.of("ROLES", "UNLOCK", "PASSWORD", "DEACTIVATE", "ACTIVATE").contains(change)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_CHANGE", "change",
					"무엇을 바꿀지(change)가 없거나 틀렸습니다. ROLES (역할), UNLOCK (로그인 막힘 풀기), PASSWORD (비밀번호 다시"
							+ " 정하기), DEACTIVATE (쓰지 않음), ACTIVATE (다시 씀) 가운데 하나를 넣어 다시 보내세요.");
		}
		AuditTrail.detail("change", change);
		java.util.Set<Role> roles = change.equals("ROLES") ? roles(body) : null;
		if (roles != null) {
			AuditTrail.detail("roles", names(roles));
		}
		String password = change.equals("PASSWORD") ? password(body) : null;
		if (this.accounts.find(loginId).isEmpty()) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "loginId",
					"그런 아이디의 사용자가 없습니다. 아이디를 확인하세요.");
		}
		boolean self = authentication != null && loginId.equals(authentication.getName());
		// 자기에게서 사용자를 관리하는 역할을 빼거나, 자기를 쓰지 않음으로 바꾸거나, 자기 비밀번호를 임시로 다시 정하면 하던
		// 일이 끊긴다.
		boolean dropsOwnManagement = roles != null
				&& !Role.permissionsOf(roles).contains(com.altumlab.tabnit.common.Permission.USER_MANAGE);
		if (self && (change.equals("DEACTIVATE") || change.equals("PASSWORD") || dropsOwnManagement)) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "USER_CHANGE_REJECTED", "loginId",
					"자기에게서 사용자를 관리하는 역할을 빼거나, 자기를 쓰지 않음으로 바꾸거나, 자기 비밀번호를 여기서 다시 정할 수"
							+ " 없습니다. 사용자를 관리하는 다른 사람에게 요청하세요. 자기 비밀번호는 위 띠의 \"비밀번호 바꾸기\"에서"
							+ " 바꿉니다.");
		}
		boolean changed = true;
		try {
			switch (change) {
				case "ROLES" -> changed = this.accounts.changeRoles(loginId, roles);
				case "UNLOCK" -> {
					// 막혀 있지 않았으면 바뀐 것이 없다 (풀어도 된다: 틀린 횟수가 처음으로 돌아간다).
					changed = one(loginId).locked();
					this.accounts.unlock(loginId);
				}
				case "PASSWORD" -> this.accounts.resetPassword(loginId, password);
				case "DEACTIVATE" -> changed = this.accounts.setActive(loginId, false);
				default -> changed = this.accounts.setActive(loginId, true);
			}
		}
		catch (UserAccountRejectedException e) {
			if (change.equals("PASSWORD")) {
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, "USER_REJECTED", "password", e.getMessage());
			}
			// 사용자를 관리할 마지막 사람에게서 그 역할을 빼거나 그 사람을 쓰지 않음으로 바꾸려 했다.
			throw new ApiProblemException(HttpStatus.CONFLICT, "USER_CHANGE_REJECTED", "loginId", e.getMessage());
		}
		AuditTrail.detail("changed", String.valueOf(changed));
		return new Updated(one(loginId), changed);
	}

	private User one(String loginId) {
		Instant now = this.clock.instant();
		return this.accounts.list()
			.stream()
			.filter(one -> one.loginId().equals(loginId))
			.map(one -> user(one, now))
			.findFirst()
			.orElseThrow(() -> new IllegalStateException("방금 바꾼 사용자를 읽지 못했습니다"));
	}

	private static User user(UserAccountDetail one, Instant now) {
		boolean locked = one.lockedUntil() != null && now.isBefore(one.lockedUntil());
		return new User(one.loginId(), one.roles().stream().map(Enum::name).toList(), one.active(), locked, locked ? one.lockedUntil().toString() : null,
				one.mustChangePassword(), one.createdAt().toString());
	}

	private static String loginId(Map<String, Object> body) {
		// 글자가 아닌 값(수, 목록)을 글자로 바꿔 받지 않는다.
		if (!(body.get("loginId") instanceof String loginId) || loginId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_LOGIN_ID", "loginId",
					"아이디가 없습니다. loginId 에 사용자의 아이디를 넣어 다시 보내세요.");
		}
		// 받은 그대로 쓴다. 잘라 받으면 요청한 것과 다른 계정을 만들거나 바꾼다: 너무 긴 아이디는 규칙이 거부하고,
		// 그런 계정은 없다.
		return loginId;
	}

	/** 요청의 역할들. 하나 이상이고 모두 아는 이름이어야 한다. 겹친 이름은 한 번으로 본다. */
	private static java.util.Set<Role> roles(Map<String, Object> body) {
		if (body.get("roles") instanceof List<?> given && !given.isEmpty()) {
			java.util.EnumSet<Role> roles = java.util.EnumSet.noneOf(Role.class);
			for (Object name : given) {
				Role found = null;
				for (Role known : Role.values()) {
					if (known.name().equals(name)) {
						found = known;
					}
				}
				if (found == null) {
					roles = null;
					break;
				}
				roles.add(found);
			}
			if (roles != null) {
				return roles;
			}
		}
		throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_ROLE", "roles",
				"역할(roles)이 없거나 틀렸습니다. DATA_MANAGER (데이터 관리자), RULE_MANAGER (규칙 관리자), FIELD_OFFICER (현업 담당자),"
						+ " SYSTEM_OPERATOR (시스템 운영자) 가운데 하나 이상을 목록으로 넣어 다시 보내세요.");
	}

	/** 역할의 이름을 선언한 차례로 쉼표로 잇는다 (감사 기록에 적는다). */
	private static String names(java.util.Set<Role> roles) {
		return String.join(",", java.util.EnumSet.copyOf(roles).stream().map(Enum::name).toList());
	}

	private static String password(Map<String, Object> body) {
		if (!(body.get("password") instanceof String password) || password.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PASSWORD", "password",
					"비밀번호가 없습니다. password 에 그 사람에게 알려 줄 임시 비밀번호를 넣어 다시 보내세요.");
		}
		return password;
	}
}
