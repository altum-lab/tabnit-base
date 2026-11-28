package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.AuditEntry;
import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import com.altumlab.tabnit.core.StoredCounts;
import java.time.Clock;
import java.util.function.Supplier;

/**
 * 백업과 복원의 명령 둘이 함께 쓰는 것 (카드 E-13, D2 AD-434, D7 9절).
 *
 * <p>파일을 뜨고 되돌리는 일은 설치 스크립트가 데이터베이스의 도구로 한다. 서버의 명령은 그 앞과 뒤에서 수를 세고,
 * 견주고, 감사 기록에 남긴다. 계정 관리 명령과 같은 방식이다: 서버를 HTTP 없이 띄워 일 하나를 하고 끝낸다.
 */
final class BackupCommands {

	static final String BACKUP_FILE_PROPERTY = "tabnit.backup-summary.file";

	static final String RESTORE_FILE_PROPERTY = "tabnit.restore-check.file";

	static final String RESTORE_ENTITIES_PROPERTY = "tabnit.restore-check.entities";

	static final String RESTORE_RELATIONS_PROPERTY = "tabnit.restore-check.relations";

	/** 설치 스크립트가 찾아 읽는 줄의 머리. 뒤에 {@code entities=수 relations=수} 가 온다. */
	static final String SUMMARY_PREFIX = "TABNIT_BACKUP_SUMMARY";

	private BackupCommands() {
	}

	/** 파일의 이름을 본다. 감사 기록에 적는 이름이다: 파일을 열지 않는다. */
	static String requireFileName(String file) {
		if (file == null || file.isBlank()) {
			throw new BackupRejectedException("파일의 이름이 없습니다. 아무것도 하지 않았습니다. 백업과 복원은 bash install.sh backup,"
					+ " bash install.sh restore 로 실행하세요.");
		}
		return file.strip();
	}

	static String detail(StoredCounts counts) {
		return "entities=" + counts.entities() + "; relations=" + counts.relations() + "; danglingRelations="
				+ counts.danglingRelations();
	}

	/**
	 * 일을 감사 기록과 함께 한다. 하기 전에 시작의 줄을 남기고 (남기지 못하면 하지 않는다), 끝나면 결과의 줄을 남긴다.
	 * 실패하면 실패의 줄을 남기고 그 까닭을 그대로 던진다.
	 *
	 * @param action 무엇을 했는가. 기능의 이름
	 * @param file 백업 파일의 이름
	 * @param work 할 일. 결과의 줄에 적을 그 밖의 내용을 돌려준다
	 */
	static void audited(AuditLog audit, Clock clock, String action, String file, Supplier<String> work) {
		String target = "file=" + file;
		long started = audit.record(new AuditEntry(clock.instant(), null, action, target, null, AuditOutcome.STARTED,
				null, AccountCommands.VIA_COMMAND, null));
		String detail;
		try {
			detail = work.get();
		}
		catch (RuntimeException e) {
			String failed = e instanceof BackupRejectedException rejected && rejected.auditDetail() != null
					? AccountCommands.VIA_COMMAND + "; " + rejected.auditDetail() : AccountCommands.VIA_COMMAND;
			try {
				audit.record(new AuditEntry(clock.instant(), null, action, target, null, AuditOutcome.FAILED, null,
						failed, started));
			}
			catch (RuntimeException recordFailure) {
				e.addSuppressed(recordFailure);
			}
			throw e;
		}
		// 일은 이미 됐다. 결과의 줄을 남기지 못하면 그 사실을 알린다: 시작의 줄만 남아 있다.
		audit.record(new AuditEntry(clock.instant(), null, action, target, null, AuditOutcome.SUCCESS, null,
				AccountCommands.VIA_COMMAND + "; " + detail, started));
	}

}
