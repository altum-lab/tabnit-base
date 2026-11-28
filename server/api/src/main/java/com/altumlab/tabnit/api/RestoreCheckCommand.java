package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.core.StoredCounts;
import java.time.Clock;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * 복원한 뒤 정합성을 확인하는 명령 (카드 E-13, D2 AD-434, D7 9절).
 *
 * <p>서버를 {@code --tabnit.restore-check.file=파일의 이름 --tabnit.restore-check.entities=수
 * --tabnit.restore-check.relations=수} 로 띄우면 저장소의 개체와 관계의 수를 세어 백업할 때 적어 둔 수와 견주고, 끝이
 * 없는 관계가 없는지 본다. 하나라도 틀리면 무엇이 다른지 알리고 실패로 끝난다. 감사 기록에 남는다: 이 명령이 붙은
 * 저장소, 곧 백업을 넣어 본 저장소에 남는다. 설치 스크립트는 확인이 틀리면 그 저장소를 버리고 쓰던 것을 그대로 둔다.
 */
class RestoreCheckCommand implements ApplicationRunner, AccountCommands.Command {

	private static final Logger log = LoggerFactory.getLogger(RestoreCheckCommand.class);

	/** 부호 없는 숫자만. long 에 들어가는 자릿수까지다. */
	private static final Pattern COUNT = Pattern.compile("[0-9]{1,18}");

	private final Supplier<StoredCounts> counts;

	private final AuditLog audit;

	private final Clock clock;

	private final String file;

	private final String expectedEntities;

	private final String expectedRelations;

	RestoreCheckCommand(Supplier<StoredCounts> counts, AuditLog audit, Clock clock, String file, String expectedEntities,
			String expectedRelations) {
		this.counts = counts;
		this.audit = audit;
		this.clock = clock;
		this.file = file;
		this.expectedEntities = expectedEntities;
		this.expectedRelations = expectedRelations;
	}

	@Override
	public void run(ApplicationArguments args) {
		String name = BackupCommands.requireFileName(this.file);
		long entities = requireCount(this.expectedEntities, "개체의 수");
		long relations = requireCount(this.expectedRelations, "관계의 수");
		BackupCommands.audited(this.audit, this.clock, "restore", name, () -> {
			StoredCounts now = this.counts.get();
			String detail = "expectedEntities=" + entities + "; expectedRelations=" + relations + "; "
					+ BackupCommands.detail(now);
			if (now.entities() != entities) {
				throw new BackupRejectedException("복원한 것이 백업과 다릅니다. 개체가 백업할 때는 " + entities + "개였는데 지금은 "
						+ now.entities() + "개입니다. 이 백업 파일로는 되돌릴 수 없습니다: 다른 백업 파일을 쓰세요.", detail);
			}
			if (now.relations() != relations) {
				throw new BackupRejectedException("복원한 것이 백업과 다릅니다. 관계가 백업할 때는 " + relations + "개였는데 지금은 "
						+ now.relations() + "개입니다. 이 백업 파일로는 되돌릴 수 없습니다: 다른 백업 파일을 쓰세요.", detail);
			}
			if (now.danglingRelations() > 0) {
				throw new BackupRejectedException("복원한 것이 온전하지 않습니다. 끝이 없는 관계가 " + now.danglingRelations()
						+ "개 있습니다 (출발이나 도착의 개체가 저장소에 없습니다). 이 백업 파일로는 되돌릴 수 없습니다: 다른 백업 파일을 쓰세요.",
						detail);
			}
			return detail;
		});
		log.info("복원한 것을 확인했습니다: 개체 {}개, 관계 {}개, 끝이 없는 관계 0개. 파일 {}", entities, relations, name);
	}

	private static long requireCount(String value, String what) {
		if (value == null || !COUNT.matcher(value).matches()) {
			throw new BackupRejectedException("백업할 때 적어 둔 " + what + "를 읽지 못했습니다. 받은 값: [" + value
					+ "]. 확인하지 않았습니다. 백업 파일의 곁에 있는 .summary 파일이 상하지 않았는지 확인하세요.");
		}
		return Long.parseLong(value);
	}

}
