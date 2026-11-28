package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import com.altumlab.tabnit.common.AuditRecord;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * E-13 수용 기준 가운데 "감사 기록에 남는다" (D2 AD-434, AD-435, D7 9절). 파일을 뜨고, 되돌리고, 표마다 행의 수를 세어
 * 견주는 일은 설치 스크립트가 데이터베이스의 도구로 한다. 서버의 명령은 그 앞과 뒤에서 감사 기록의 줄을 남긴다.
 *
 * <p>파일 이름, 수, 지문은 모두 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class BackupCommandTests {

	private static final String SHA = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

	@Autowired
	AuditLog audit;

	@Autowired
	Clock clock;

	private final ByteArrayOutputStream printed = new ByteArrayOutputStream();

	private BackupRecordCommand command(String action, String file, String stage, String startedId, String tables,
			String rows, String sha256, String reason) {
		return new BackupRecordCommand(this.audit, this.clock, action, file, stage, startedId, tables, rows, sha256,
				reason, new PrintStream(this.printed, true, StandardCharsets.UTF_8));
	}

	// ── 백업: 뜨기 전의 줄, 뜬 뒤의 줄 ────────────────────────────────────

	@Test
	void 백업을_시작하면_시작의_줄만_남기고_그_번호를_알린다() {
		long before = this.audit.lastId();

		command("backup", "tabnit-시험.dump", "started", "", "", "", "", "").run(null);

		List<AuditRecord> rows = rows(before, "backup");
		assertThat(rows).hasSize(1);
		assertThat(rows.get(0).outcome()).isEqualTo(AuditOutcome.STARTED);
		assertThat(rows.get(0).actor()).isNull();
		assertThat(rows.get(0).target()).isEqualTo("file=tabnit-시험.dump");
		assertThat(rows.get(0).detail()).isEqualTo("via=command");
		// 설치 스크립트가 이 줄을 읽어 뜬 뒤의 줄에 잇는다.
		assertThat(this.printed.toString(StandardCharsets.UTF_8)).contains("TABNIT_AUDIT_STARTED id=" + rows.get(0).id());
	}

	@Test
	void 파일을_뜬_뒤에_성공의_줄을_시작의_줄에_이어_남긴다() {
		long before = this.audit.lastId();
		command("backup", "a.dump", "started", "", "", "", "", "").run(null);
		long started = rows(before, "backup").get(0).id();

		command("backup", "a.dump", "succeeded", Long.toString(started), "21", "340", SHA, "").run(null);

		List<AuditRecord> rows = rows(before, "backup");
		assertThat(rows).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.STARTED, AuditOutcome.SUCCESS);
		assertThat(rows.get(1).startedId()).isEqualTo(started);
		assertThat(rows.get(1).target()).isEqualTo("file=a.dump");
		assertThat(rows.get(1).detail()).isEqualTo("via=command; tables=21; rows=340; sha256=" + SHA);
	}

	@Test
	void 뜨다_실패하면_실패의_줄을_까닭과_함께_남긴다() {
		long before = this.audit.lastId();
		command("backup", "b.dump", "started", "", "", "", "", "").run(null);
		long started = rows(before, "backup").get(0).id();

		command("backup", "b.dump", "failed", Long.toString(started), "", "", "", "dumpFailed").run(null);

		List<AuditRecord> rows = rows(before, "backup");
		assertThat(rows).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.STARTED, AuditOutcome.FAILED);
		assertThat(rows.get(1).startedId()).isEqualTo(started);
		assertThat(rows.get(1).detail()).isEqualTo("via=command; reason=dumpFailed");
	}

	// ── 복원: 시작의 줄 없이 부르면 두 줄을 한 번에 남긴다 ───────────────────────

	@Test
	void 복원을_확인한_뒤에는_시작과_성공의_두_줄을_한_번에_남긴다() {
		long before = this.audit.lastId();

		command("restore", "tabnit-시험.dump", "succeeded", "", "21", "340", SHA, "").run(null);

		List<AuditRecord> rows = rows(before, "restore");
		assertThat(rows).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.STARTED, AuditOutcome.SUCCESS);
		assertThat(rows.get(1).startedId()).isEqualTo(rows.get(0).id());
		assertThat(rows.get(1).target()).isEqualTo("file=tabnit-시험.dump");
		assertThat(rows.get(1).detail()).isEqualTo("via=command; tables=21; rows=340; sha256=" + SHA);
	}

	@Test
	void 복원의_확인이_틀리면_시작과_실패의_두_줄을_남긴다() {
		long before = this.audit.lastId();

		command("restore", "c.dump", "failed", "", "", "", "", "countMismatch").run(null);

		List<AuditRecord> rows = rows(before, "restore");
		assertThat(rows).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.STARTED, AuditOutcome.FAILED);
		assertThat(rows.get(1).startedId()).isEqualTo(rows.get(0).id());
		assertThat(rows.get(1).detail()).isEqualTo("via=command; reason=countMismatch");
	}

	@Test
	void 지문이_없어도_남긴다() {
		long before = this.audit.lastId();

		// 지문을 만드는 도구가 없는 서버다.
		command("restore", "d.dump", "succeeded", "", "3", "0", "", "").run(null);

		assertThat(rows(before, "restore").get(1).detail()).isEqualTo("via=command; tables=3; rows=0");
	}

	// ── 잘못 부른 것은 아무것도 남기지 않고 거부한다 ──────────────────────────

	@Test
	void 모르는_일이나_단계는_거부한다() {
		long before = this.audit.lastId();

		assertRejected(command("delete", "a.dump", "started", "", "", "", "", ""), "backup 또는 restore");
		assertRejected(command("", "a.dump", "started", "", "", "", "", ""), "backup 또는 restore");
		assertRejected(command("backup", "a.dump", "done", "", "", "", "", ""), "started, succeeded, failed");
		assertRejected(command("backup", "a.dump", "", "", "", "", "", ""), "started, succeeded, failed");
		assertRejected(command("backup", " ", "started", "", "", "", "", ""), "파일의 이름");

		assertThat(this.audit.lastId()).isEqualTo(before);
	}

	@Test
	void 읽지_못하는_수와_지문과_까닭은_거부한다() {
		long before = this.audit.lastId();

		for (String wrong : new String[] { "일곱", "-1", "7.0", "+7", "99999999999999999999" }) {
			assertRejected(command("restore", "a.dump", "succeeded", "", wrong, "1", SHA, ""), "표의 수");
			assertRejected(command("restore", "a.dump", "succeeded", "", "1", wrong, SHA, ""), "행의 수");
		}
		// 성공의 줄에는 표와 행의 수가 반드시 있다.
		assertRejected(command("restore", "a.dump", "succeeded", "", "", "1", SHA, ""), "표의 수");
		assertRejected(command("restore", "a.dump", "succeeded", "", "1", "", SHA, ""), "행의 수");
		assertRejected(command("restore", "a.dump", "succeeded", "", "1", "1", "abc", ""), "지문");
		assertRejected(command("restore", "a.dump", "succeeded", "", "1", "1", SHA.toUpperCase(), ""), "지문");
		// 실패의 줄에는 정해 둔 까닭 가운데 하나가 반드시 있다.
		assertRejected(command("restore", "a.dump", "failed", "", "", "", "", ""), "까닭");
		assertRejected(command("restore", "a.dump", "failed", "", "", "", "", "지어낸 까닭; via=web"), "까닭");

		assertThat(this.audit.lastId()).isEqualTo(before);
	}

	@Test
	void 이을_시작의_줄이_맞지_않으면_거부한다() {
		long before = this.audit.lastId();
		command("backup", "e.dump", "started", "", "", "", "", "").run(null);
		long started = rows(before, "backup").get(0).id();
		long afterStart = this.audit.lastId();

		// 숫자가 아니다, 없는 줄이다, 다른 파일의 줄이다, 다른 일의 줄이다.
		assertRejected(command("backup", "e.dump", "succeeded", "첫째", "1", "1", SHA, ""), "시작의 줄");
		assertRejected(command("backup", "e.dump", "succeeded", Long.toString(started + 100000), "1", "1", SHA, ""),
				"시작의 줄");
		assertRejected(command("backup", "다른.dump", "succeeded", Long.toString(started), "1", "1", SHA, ""), "시작의 줄");
		assertRejected(command("restore", "e.dump", "succeeded", Long.toString(started), "1", "1", SHA, ""), "시작의 줄");
		assertThat(this.audit.lastId()).isEqualTo(afterStart);

		// 맞는 줄에는 이어진다. 한 번 이은 줄에 다시 잇지 않는다.
		command("backup", "e.dump", "succeeded", Long.toString(started), "1", "1", SHA, "").run(null);
		assertRejected(command("backup", "e.dump", "failed", Long.toString(started), "", "", "", "dumpFailed"), "시작의 줄");
	}

	@Test
	void 시작의_단계에는_이을_줄을_주지_않는다() {
		long before = this.audit.lastId();

		assertRejected(command("backup", "a.dump", "started", "12", "", "", "", ""), "시작의 줄");

		assertThat(this.audit.lastId()).isEqualTo(before);
	}

	// ── 명령으로 띄운 것을 알아본다 ─────────────────────────────────────────

	@Test
	void 백업과_복원의_실행_인자를_명령으로_알아본다() {
		assertThat(AccountCommands.requested(new String[] { "--tabnit.backup-record.action=backup" })).isTrue();
		// 일을 주지 않고 다른 것만 준 것은 명령이 아니다: 서버가 그대로 뜨지 않게 스크립트가 일을 반드시 준다.
		assertThat(AccountCommands.requested(new String[] { "--tabnit.backup-record.file=a.dump" })).isFalse();
	}

	private void assertRejected(BackupRecordCommand wrong, String expected) {
		assertThatThrownBy(() -> wrong.run(null)).isInstanceOf(BackupRejectedException.class)
			.hasMessageContaining(expected);
	}

	private List<AuditRecord> rows(long after, String action) {
		return this.audit.after(after).stream().filter(row -> action.equals(row.action())).toList();
	}

}
