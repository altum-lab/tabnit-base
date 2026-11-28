package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.core.StoredCounts;
import java.io.PrintStream;
import java.time.Clock;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * 백업하기 전에 수를 세어 알리는 명령 (카드 E-13, D2 AD-434, D7 9절).
 *
 * <p>서버를 {@code --tabnit.backup-summary.file=파일의 이름} 으로 띄우면 저장소의 개체와 관계의 수를 세어 한 줄로 알리고
 * 끝난다. 설치 스크립트가 그 줄을 읽어 백업 파일의 곁에 적어 두고, 이어서 데이터베이스를 파일로 뜬다. 이 명령이 남긴
 * 감사 기록은 그 파일에 함께 담긴다. 끝이 없는 관계가 있으면 백업하지 않는다: 복원해도 확인을 지나지 못하는 것이다.
 */
class BackupSummaryCommand implements ApplicationRunner, AccountCommands.Command {

	private static final Logger log = LoggerFactory.getLogger(BackupSummaryCommand.class);

	private final Supplier<StoredCounts> counts;

	private final AuditLog audit;

	private final Clock clock;

	private final String file;

	private final PrintStream out;

	BackupSummaryCommand(Supplier<StoredCounts> counts, AuditLog audit, Clock clock, String file, PrintStream out) {
		this.counts = counts;
		this.audit = audit;
		this.clock = clock;
		this.file = file;
		this.out = out;
	}

	@Override
	public void run(ApplicationArguments args) {
		String name = BackupCommands.requireFileName(this.file);
		StoredCounts[] counted = new StoredCounts[1];
		BackupCommands.audited(this.audit, this.clock, "backup", name, () -> {
			StoredCounts now = this.counts.get();
			if (now.danglingRelations() > 0) {
				throw new BackupRejectedException("백업하지 않았습니다. 끝이 없는 관계가 " + now.danglingRelations()
						+ "개 있습니다 (출발이나 도착의 개체가 저장소에 없습니다). 이대로 백업하면 복원한 뒤의 확인을 지나지 못합니다."
						+ " 저장소의 상태를 확인하세요.", BackupCommands.detail(now));
			}
			counted[0] = now;
			return BackupCommands.detail(now);
		});
		// 감사 기록까지 남긴 뒤에 알린다: 이 줄이 있어야 스크립트가 파일을 뜬다.
		this.out.println(BackupCommands.SUMMARY_PREFIX + " entities=" + counted[0].entities() + " relations="
				+ counted[0].relations());
		log.info("백업할 것을 셌습니다: 개체 {}개, 관계 {}개. 파일 {}", counted[0].entities(), counted[0].relations(), name);
	}

}
