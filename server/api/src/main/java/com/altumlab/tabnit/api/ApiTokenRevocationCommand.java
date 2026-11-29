package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.ApiTokens;
import com.altumlab.tabnit.common.AuditLog;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * 밖의 시스템이 쓰는 토큰을 폐기하는 명령 (D7 9절 "밖의 시스템이 쓰는 토큰", D2 AD-488).
 *
 * <p>서버를 {@code --tabnit.revoke-token.name=이름} 으로 띄우면 그 토큰을 폐기하고 끝난다. 그때부터 그 토큰은 쓰지 못한다.
 * 이미 폐기한 토큰이면 바뀌는 것이 없다. 감사 기록에 남는다.
 */
class ApiTokenRevocationCommand implements ApplicationRunner, AccountCommands.Command {

	private static final Logger log = LoggerFactory.getLogger(ApiTokenRevocationCommand.class);

	private final ApiTokens tokens;

	private final AuditLog audit;

	private final Clock clock;

	private final String name;

	ApiTokenRevocationCommand(ApiTokens tokens, AuditLog audit, Clock clock, String name) {
		this.tokens = tokens;
		this.audit = audit;
		this.clock = clock;
		this.name = name;
	}

	@Override
	public void run(ApplicationArguments args) {
		boolean changed = AccountCommands.auditedTarget(this.audit, this.clock, "revokeApiToken", "name=" + this.name, null,
				() -> {
					if (this.tokens.find(this.name).isEmpty()) {
						throw new IllegalStateException("토큰을 폐기하지 못했습니다. 이름 " + this.name
								+ " 의 토큰이 없습니다. 이름을 확인해 다시 실행하세요.");
					}
					return this.tokens.revoke(this.name, this.clock.instant());
				});
		if (changed) {
			log.info("토큰을 폐기했습니다: 이름 {}", this.name);
		}
		else {
			log.info("이미 폐기한 토큰입니다. 바뀐 것이 없습니다: 이름 {}", this.name);
		}
	}

}
