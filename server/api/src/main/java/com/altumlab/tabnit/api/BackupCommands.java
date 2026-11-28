package com.altumlab.tabnit.api;

/**
 * 백업과 복원을 감사 기록에 남기는 명령의 실행 인자 (카드 E-13, D2 AD-434, AD-435, D7 9절).
 *
 * <p>파일을 뜨고, 되돌리고, 표마다 행의 수를 세어 견주는 일은 설치 스크립트가 데이터베이스의 도구로 한다. 서버의
 * 명령은 그 앞과 뒤에서 감사 기록의 줄을 남긴다. 계정 관리 명령과 같은 방식이다: 서버를 HTTP 없이 띄워 일 하나를
 * 하고 끝낸다.
 */
final class BackupCommands {

	/** 무엇을 남기는가: {@code backup} 또는 {@code restore}. 이 인자가 있으면 명령으로 띄운 것이다. */
	static final String ACTION_PROPERTY = "tabnit.backup-record.action";

	static final String FILE_PROPERTY = "tabnit.backup-record.file";

	/** 단계: {@code started}, {@code succeeded}, {@code failed}. */
	static final String STAGE_PROPERTY = "tabnit.backup-record.stage";

	/** 결과의 줄을 이을 시작의 줄의 번호. 없으면 시작의 줄과 결과의 줄을 한 번에 남긴다. */
	static final String STARTED_ID_PROPERTY = "tabnit.backup-record.started-id";

	static final String TABLES_PROPERTY = "tabnit.backup-record.tables";

	static final String ROWS_PROPERTY = "tabnit.backup-record.rows";

	static final String SHA256_PROPERTY = "tabnit.backup-record.sha256";

	static final String REASON_PROPERTY = "tabnit.backup-record.reason";

	/** 설치 스크립트가 찾아 읽는 줄의 머리. 뒤에 {@code id=번호} 가 온다. */
	static final String STARTED_PREFIX = "TABNIT_AUDIT_STARTED";

	private BackupCommands() {
	}

}
