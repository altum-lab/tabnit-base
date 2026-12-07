package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.ApiToken;
import com.altumlab.tabnit.common.ApiTokenRejectedException;
import com.altumlab.tabnit.common.ApiTokens;
import com.altumlab.tabnit.common.Permission;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 밖의 시스템이 쓰는 토큰을 보고, 만들고, 폐기한다 (규격의 listApiTokens, createApiToken, revokeApiToken. D7 9절
 * "밖의 시스템이 쓰는 토큰", D2 AD-488). 사용자 관리 권한이 있는 사람만 부른다 (보안 구성이 막는다).
 *
 * <p>받고, 확인하고, 넘기고, 돌려준다. 토큰의 규칙 (이름의 모양, 줄 수 있는 권한, 만료)은 common 이 정한다. 토큰의 값은
 * 만든 답에 한 번만 담는다: 목록에도, 감사 기록에도, 오류의 문구에도 담지 않는다.
 */
@RestController
class ApiTokensController {

	static final String PATH = "/api/v1/api-tokens";

	static final String REVOCATIONS_PATH = "/api/v1/api-token-revocations";

	private final ApiTokens tokens;

	private final ApiTokenSecrets secrets;

	private final Clock clock;

	ApiTokensController(ApiTokens tokens, ApiTokenSecrets secrets, Clock clock) {
		this.tokens = tokens;
		this.secrets = secrets;
		this.clock = clock;
	}

	/** 규격의 ApiToken. @param active 지금 쓸 수 있는가 (서버의 시계로 본다) */
	record Token(String name, List<String> permissions, boolean active, String createdAt, String createdBy, String expiresAt,
			String revokedAt) {
	}

	/** 규격의 ApiTokenList. 이름의 글자 코드 순이다. */
	record TokenList(List<Token> tokens) {
	}

	/** 규격의 ApiTokenIssued. @param token 토큰의 값. 이 답에만 있다 */
	record Issued(String name, List<String> permissions, boolean active, String createdAt, String createdBy, String expiresAt,
			String revokedAt, String token) {
	}

	/** 규격의 ApiTokenRevocation. @param changed 이 요청으로 폐기했는가 */
	record Revocation(Token token, boolean changed) {
	}

	@GetMapping(PATH)
	@Audited(action = "listApiTokens")
	TokenList list() {
		Instant now = this.clock.instant();
		return new TokenList(this.tokens.list().stream().map(one -> token(one, now)).toList());
	}

	@PostMapping(PATH)
	@Audited(action = "createApiToken")
	Issued create(@RequestBody Map<String, Object> body, Authentication authentication) {
		String name = name(body);
		AuditTrail.target("name", name);
		Set<Permission> permissions = permissions(body);
		AuditTrail.detail("permissions", String.join(",", permissions.stream().map(Enum::name).toList()));
		Instant now = this.clock.instant();
		Instant expiresAt = expiresAt(body, now);
		if (expiresAt != null) {
			AuditTrail.detail("expiresAt", expiresAt.toString());
		}
		if (this.tokens.find(name).isPresent()) {
			throw exists();
		}
		String secret = this.secrets.next();
		ApiToken issued;
		try {
			issued = this.tokens.issue(name, secret, permissions, authentication == null ? null : authentication.getName(),
					now, expiresAt);
		}
		catch (ApiTokenRejectedException e) {
			if (this.tokens.find(name).isPresent()) {
				// 확인한 뒤에 다른 요청이 같은 이름으로 먼저 만들었다.
				throw exists();
			}
			// 이름이 규칙에 맞지 않는다. 문구는 common 이 쓴 사용자 문구다: 토큰의 값은 담기지 않는다.
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "TOKEN_REJECTED", "name", e.getMessage());
		}
		Token made = token(issued, now);
		return new Issued(made.name(), made.permissions(), made.active(), made.createdAt(), made.createdBy(),
				made.expiresAt(), made.revokedAt(), secret);
	}

	@PostMapping(REVOCATIONS_PATH)
	@Audited(action = "revokeApiToken")
	Revocation revoke(@RequestBody Map<String, Object> body) {
		String name = name(body);
		AuditTrail.target("name", name);
		if (this.tokens.find(name).isEmpty()) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "TOKEN_NOT_FOUND", "name",
					"그런 이름의 토큰이 없습니다. 이름을 확인하세요.");
		}
		Instant now = this.clock.instant();
		boolean changed = this.tokens.revoke(name, now);
		AuditTrail.detail("changed", String.valueOf(changed));
		ApiToken after = this.tokens.find(name)
			.orElseThrow(() -> new IllegalStateException("방금 폐기한 토큰을 읽지 못했습니다"));
		return new Revocation(token(after, now), changed);
	}

	private static ApiProblemException exists() {
		return new ApiProblemException(HttpStatus.CONFLICT, "TOKEN_EXISTS", "name",
				"그 이름의 토큰이 이미 있습니다. 폐기한 토큰의 이름도 다시 쓰지 않습니다. 다른 이름으로 정하세요.");
	}

	private static Token token(ApiToken one, Instant now) {
		return new Token(one.name(), one.permissions().stream().map(Enum::name).toList(), one.usableAt(now),
				one.createdAt().toString(), one.createdBy(), one.expiresAt() == null ? null : one.expiresAt().toString(),
				one.revokedAt() == null ? null : one.revokedAt().toString());
	}

	private static String name(Map<String, Object> body) {
		// 글자가 아닌 값(수, 목록)을 글자로 바꿔 받지 않는다. 받은 그대로 쓴다: 잘라 받지 않는다.
		if (!(body.get("name") instanceof String name) || name.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_TOKEN_NAME", "name",
					"토큰의 이름이 없습니다. name 에 토큰의 이름을 넣어 다시 보내세요.");
		}
		return name;
	}

	/** 요청의 권한들. 하나 이상이고 모두 토큰에 줄 수 있는 것이어야 한다. 겹친 이름은 한 번으로 본다. */
	private static Set<Permission> permissions(Map<String, Object> body) {
		if (body.get("permissions") instanceof List<?> given && !given.isEmpty()) {
			EnumSet<Permission> permissions = EnumSet.noneOf(Permission.class);
			for (Object name : given) {
				Permission found = null;
				for (Permission known : ApiTokens.GRANTABLE) {
					if (known.name().equals(name)) {
						found = known;
					}
				}
				if (found == null) {
					permissions = null;
					break;
				}
				permissions.add(found);
			}
			if (permissions != null) {
				return permissions;
			}
		}
		throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_PERMISSION", "permissions",
				"권한(permissions)이 없거나 틀렸습니다. READ (보기), EDITION_WRITE (판 올리기), ACTION_DECIDE (조치 결정), PACK_MANAGE"
						+ " (Pack 관리), CHANGE_MANAGE (변동 관리), AUDIT_READ (감사 보기), SENSITIVE_READ (가린 값 보기) 가운데 하나 이상을 목록으로 넣어 다시"
						+ " 보내세요. 사용자 관리와 시스템은 토큰에 주지 않습니다.");
	}

	/** 요청의 만료일. 없으면 null. 지금보다 뒤여야 한다. */
	private static Instant expiresAt(Map<String, Object> body, Instant now) {
		Object given = body.get("expiresAt");
		if (given == null) {
			return null;
		}
		Instant expiresAt = null;
		if (given instanceof String text) {
			try {
				expiresAt = Instant.parse(text);
			}
			catch (DateTimeParseException e) {
				// 아래에서 거부한다.
				expiresAt = null;
			}
		}
		// 저장하는 단위 (마이크로초)로 자른 뒤에 견준다: common 이 같은 방법으로 다시 본다.
		if (expiresAt == null || expiresAt.isAfter(ApiTokens.MAX_EXPIRES_AT)
				|| !expiresAt.truncatedTo(ChronoUnit.MICROS).isAfter(now.truncatedTo(ChronoUnit.MICROS))) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_EXPIRES_AT", "expiresAt",
					"만료일(expiresAt)이 틀렸습니다. 지금보다 뒤이고 9999년까지인 때를 2027-01-01T00:00:00Z 처럼 적거나, 만료일 없이 다시 보내세요.");
		}
		return expiresAt;
	}
}
