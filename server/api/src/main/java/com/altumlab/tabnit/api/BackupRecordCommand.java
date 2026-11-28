package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.AuditEntry;
import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import com.altumlab.tabnit.common.AuditRecord;
import java.io.PrintStream;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * 백업과 복원을 감사 기록에 남기는 명령 (카드 E-13, D2 AD-434, AD-435, D7 9절).
 *
 * <p>서버를 {@code --tabnit.backup-record.action=backup|restore} 와 파일의 이름, 단계로 띄우면 감사 기록의 줄을 남기고
 * 끝난다. 설치 스크립트가 부른다.
 *
 * <ul>
 * <li>{@code started}: 시작의 줄을 남기고 그 번호를 한 줄로 알린다. 백업은 이 줄을 남긴 뒤에 파일을 뜬다: 이 줄은 그
 * 백업 파일에 함께 담긴다.</li>
 * <li>{@code succeeded}, {@code failed}: 결과의 줄을 남긴다. 시작의 줄의 번호를 받으면 그 줄에 잇고, 받지 않으면 시작의
 * 줄과 결과의 줄을 한 번에 남긴다 (복원은 일이 끝난 뒤에 남긴다: 하기 전에 남긴 줄은 복원이 지운다).</li>
 * </ul>
 *
 * <p>이 명령은 파일을 열지 않고 수를 세지 않는다. 받은 값은 모양을 본 뒤에 적는다: 정해 둔 모양이 아니면 아무것도
 * 남기지 않고 거부한다.
 */
class BackupRecordCommand implements ApplicationRunner, AccountCommands.Command {

	private static final Logger log = LoggerFactory.getLogger(BackupRecordCommand.class);

	private static final Set<String> ACTIONS = Set.of("backup", "restore");

	/** 실패의 까닭. 스크립트가 이 가운데 하나를 준다. */
	private static final Set<String> REASONS = Set.of("dumpFailed", "restoreFailed", "countMismatch",
			"constraintNotValidated", "startFailed", "swapFailed");

	/** 부호 없는 숫자만. long 에 들어가는 자릿수까지다. */
	private static final Pattern NUMBER = Pattern.compile("[0-9]{1,18}");

	private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

	private final AuditLog audit;

	private final Clock clock;

	private final String action;

	private final String file;

	private final String stage;

	private final String startedId;

	private final String tables;

	private final String rows;

	private final String sha256;

	private final String reason;

	private final PrintStream out;

	BackupRecordCommand(AuditLog audit, Clock clock, String action, String file, String stage, String startedId,
			String tables, String rows, String sha256, String reason, PrintStream out) {
		this.audit = audit;
		this.clock = clock;
		this.action = action;
		this.file = file;
		this.stage = stage;
		this.startedId = startedId;
		this.tables = tables;
		this.rows = rows;
		this.sha256 = sha256;
		this.reason = reason;
		this.out = out;
	}

	@Override
	public void run(ApplicationArguments args) {
		if (!ACTIONS.contains(this.action)) {
			throw rejected("무엇을 남길지는 backup 또는 restore 여야 합니다. 받은 값: [" + this.action + "].");
		}
		if (this.file == null || this.file.isBlank()) {
			throw rejected("파일의 이름이 없습니다.");
		}
		String target = "file=" + this.file.strip();
		switch (this.stage == null ? "" : this.stage) {
			case "started" -> start(target);
			case "succeeded" -> finish(target, AuditOutcome.SUCCESS, successDetail());
			case "failed" -> finish(target, AuditOutcome.FAILED, failureDetail());
			default -> throw rejected("단계는 started, succeeded, failed 가운데 하나여야 합니다. 받은 값: [" + this.stage + "].");
		}
	}

	private void start(String target) {
		if (!blank(this.startedId)) {
			throw rejected("시작의 단계에는 이을 시작의 줄을 주지 않습니다. 받은 값: [" + this.startedId + "].");
		}
		long started = record(target, AuditOutcome.STARTED, AccountCommands.VIA_COMMAND, null);
		this.out.println(BackupCommands.STARTED_PREFIX + " id=" + started);
		log.info("{} 의 시작을 감사 기록에 남겼습니다: {}", this.action, target);
	}

	private void finish(String target, AuditOutcome outcome, String detail) {
		// 모양을 다 본 뒤에 남긴다: 틀린 것은 한 줄도 남기지 않는다.
		Long started = blank(this.startedId) ? null : requireStarted(target);
		if (started == null) {
			started = record(target, AuditOutcome.STARTED, AccountCommands.VIA_COMMAND, null);
		}
		record(target, outcome, detail, started);
		log.info("{} 의 결과를 감사 기록에 남겼습니다: {} {}", this.action, target, outcome);
	}

	private String successDetail() {
		String tableCount = requireNumber(this.tables, "표의 수");
		String rowCount = requireNumber(this.rows, "행의 수");
		String detail = AccountCommands.VIA_COMMAND + "; tables=" + tableCount + "; rows=" + rowCount;
		if (blank(this.sha256)) {
			return detail;
		}
		if (!SHA256.matcher(this.sha256).matches()) {
			throw rejected("파일의 지문을 읽지 못했습니다 (소문자 16진수 64자여야 합니다). 받은 값: [" + this.sha256 + "].");
		}
		return detail + "; sha256=" + this.sha256;
	}

	private String failureDetail() {
		if (this.reason == null || !REASONS.contains(this.reason)) {
			throw rejected("실패의 까닭을 읽지 못했습니다. 정해 둔 까닭 가운데 하나여야 합니다. 받은 값: [" + this.reason + "].");
		}
		return AccountCommands.VIA_COMMAND + "; reason=" + this.reason;
	}

	/** 이을 시작의 줄이 이 일, 이 파일의 것이고 아직 결과의 줄이 없는지 본다. */
	private long requireStarted(String target) {
		if (!NUMBER.matcher(this.startedId).matches()) {
			throw rejected("이을 시작의 줄의 번호를 읽지 못했습니다. 받은 값: [" + this.startedId + "].");
		}
		long id = Long.parseLong(this.startedId);
		List<AuditRecord> from = this.audit.after(id - 1);
		boolean found = !from.isEmpty() && from.get(0).id() == id && from.get(0).outcome() == AuditOutcome.STARTED
				&& this.action.equals(from.get(0).action()) && target.equals(from.get(0).target());
		boolean finished = from.stream().anyMatch(row -> row.startedId() != null && row.startedId() == id);
		if (!found || finished) {
			throw rejected("이을 시작의 줄이 맞지 않습니다 (번호 " + id + "): 그런 줄이 없거나, 다른 일이나 다른 파일의 줄이거나, 이미"
					+ " 결과의 줄이 있습니다.");
		}
		return id;
	}

	private long record(String target, AuditOutcome outcome, String detail, Long started) {
		return this.audit
			.record(new AuditEntry(this.clock.instant(), null, this.action, target, null, outcome, null, detail, started));
	}

	private String requireNumber(String value, String what) {
		if (value == null || !NUMBER.matcher(value).matches()) {
			throw rejected(what + "를 읽지 못했습니다 (부호 없는 숫자여야 합니다). 받은 값: [" + value + "].");
		}
		return value;
	}

	private static boolean blank(String value) {
		return value == null || value.isBlank();
	}

	private static BackupRejectedException rejected(String what) {
		return new BackupRejectedException(what + " 감사 기록에 아무것도 남기지 않았습니다. 백업과 복원은 bash install.sh backup,"
				+ " bash install.sh restore 로 실행하세요.");
	}

}
