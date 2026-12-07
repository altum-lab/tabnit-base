package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.ApiToken;
import com.altumlab.tabnit.common.ApiTokenRejectedException;
import com.altumlab.tabnit.common.ApiTokens;
import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.Permission;
import java.io.PrintStream;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.EnumSet;
import java.util.Set;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * 밖의 시스템이 쓰는 토큰을 만드는 명령 (D7 9절 "밖의 시스템이 쓰는 토큰", D2 AD-488).
 *
 * <p>서버를 {@code --tabnit.create-token.name=이름 --tabnit.create-token.permissions=권한,권한} 으로 띄우면 토큰 하나를
 * 만들고 끝난다. 만료일은 {@code --tabnit.create-token.expires-at=2027-01-01T00:00:00Z} 로 줄 수 있다. 토큰의 값은
 * 서버가 만들어 표준 출력에 한 번만 낸다: 로그와 감사 기록에는 적지 않는다. 받은 사람이 안전한 곳에 둔다.
 */
class ApiTokenCreationCommand implements ApplicationRunner, AccountCommands.Command {

	private final ApiTokens tokens;

	private final ApiTokenSecrets secrets;

	private final AuditLog audit;

	private final Clock clock;

	private final String name;

	private final String permissions;

	private final String expiresAt;

	private final PrintStream out;

	/**
	 * @param permissions 권한의 이름을 쉼표로 이은 것
	 * @param expiresAt 만료일. 없으면 빈 글
	 * @param out 토큰의 값을 내는 곳
	 */
	ApiTokenCreationCommand(ApiTokens tokens, ApiTokenSecrets secrets, AuditLog audit, Clock clock, String name,
			String permissions, String expiresAt, PrintStream out) {
		this.tokens = tokens;
		this.secrets = secrets;
		this.audit = audit;
		this.clock = clock;
		this.name = name;
		this.permissions = permissions;
		this.expiresAt = expiresAt;
		this.out = out;
	}

	@Override
	public void run(ApplicationArguments args) {
		Set<Permission> parsed = parse(this.permissions);
		Instant now = this.clock.instant();
		Instant expires = expires(this.expiresAt, now);
		String secret = this.secrets.next();
		String detail = "permissions=" + String.join(",", parsed.stream().map(Enum::name).toList())
				+ (expires == null ? "" : "; expiresAt=" + expires);
		ApiToken[] made = new ApiToken[1];
		ApiToken issued;
		try {
			// 명령은 감사 기록에 남는다 (D2 AD-329). 이름과 권한을 적는다. 값은 적지 않는다.
			issued = AccountCommands.auditedTarget(this.audit, this.clock, "createApiToken", "name=" + this.name, detail,
					() -> {
						made[0] = this.tokens.issue(this.name, secret, parsed, null, now, expires);
						return made[0];
					});
		}
		catch (ApiTokenRejectedException e) {
			throw new IllegalStateException("토큰을 만들지 못했습니다. " + e.getMessage(), e);
		}
		catch (RuntimeException e) {
			if (made[0] == null) {
				throw e;
			}
			// 토큰은 만들어졌는데 결과를 감사 기록에 남기지 못했다. 값을 내지 않았으므로 아무도 쓸 수 없는 토큰이다:
			// 쓸 수 있는 채로 남기지 않고 폐기한다. 폐기도 못 하면 그 사실을 함께 알린다.
			String left;
			try {
				this.tokens.revoke(this.name, this.clock.instant());
				left = "만들어진 토큰 " + this.name + " 은(는) 폐기했습니다. 그 이름은 다시 쓸 수 없습니다: 까닭을 고친 뒤 다른 이름으로 다시"
						+ " 실행하세요.";
			}
			catch (RuntimeException revokeFailure) {
				e.addSuppressed(revokeFailure);
				left = "만들어진 토큰 " + this.name + " 을(를) 폐기하지도 못했습니다. 까닭을 고친 뒤 bash install.sh revoke-token "
						+ this.name + " 으로 폐기하고 다른 이름으로 다시 실행하세요.";
			}
			throw new IllegalStateException("토큰을 만들었으나 감사 기록에 결과를 남기지 못해 값을 내지 않았습니다. " + left, e);
		}
		this.out.println("토큰을 만들었습니다: 이름 " + issued.name() + ", 권한 " + issued.permissions()
				+ (issued.expiresAt() == null ? ", 만료일 없음" : ", 만료일 " + issued.expiresAt()));
		this.out.println("토큰의 값 (다시 볼 수 없습니다. 안전한 곳에 두고, 코드나 설정 파일에 적지 마세요):");
		this.out.println(secret);
	}

	/** 실행 인자의 권한을 읽는다: 토큰에 줄 수 있는 권한의 이름을 쉼표로 이은 것. */
	static Set<Permission> parse(String given) {
		EnumSet<Permission> permissions = EnumSet.noneOf(Permission.class);
		for (String name : given == null ? new String[0] : given.split(",", -1)) {
			Permission found = null;
			for (Permission known : ApiTokens.GRANTABLE) {
				if (known.name().equals(name)) {
					found = known;
				}
			}
			if (found == null) {
				permissions.clear();
				break;
			}
			permissions.add(found);
		}
		if (permissions.isEmpty()) {
			throw new IllegalStateException("토큰을 만들지 못했습니다. 권한은 READ (보기), EDITION_WRITE (판 올리기), ACTION_DECIDE (조치 결정),"
					+ " PACK_MANAGE (Pack 관리), CHANGE_MANAGE (변동 관리), AUDIT_READ (감사 보기), SENSITIVE_READ (가린 값 보기) 가운데 하나 이상을 쉼표로 이어"
					+ " 적습니다. 사용자 관리와 시스템은 토큰에 주지 않습니다. --tabnit.create-token.permissions 를 고쳐 다시"
					+ " 실행하세요.");
		}
		return permissions;
	}

	private static Instant expires(String given, Instant now) {
		if (given == null || given.isEmpty()) {
			return null;
		}
		Instant expires;
		try {
			expires = Instant.parse(given);
		}
		catch (DateTimeParseException e) {
			expires = null;
		}
		// 저장하는 단위 (마이크로초)로 자른 뒤에 견준다: common 이 같은 방법으로 다시 본다.
		if (expires == null || expires.isAfter(ApiTokens.MAX_EXPIRES_AT)
				|| !expires.truncatedTo(java.time.temporal.ChronoUnit.MICROS)
					.isAfter(now.truncatedTo(java.time.temporal.ChronoUnit.MICROS))) {
			throw new IllegalStateException("토큰을 만들지 못했습니다. 만료일이 틀렸습니다: " + given
					+ ". 지금보다 뒤이고 9999년까지인 때를 2027-01-01T00:00:00Z 처럼 적거나, --tabnit.create-token.expires-at 을 빼고 다시 실행하세요.");
		}
		return expires;
	}

}
