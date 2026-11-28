package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import com.altumlab.tabnit.common.AuditRecord;
import com.altumlab.tabnit.core.StoredCounts;
import com.altumlab.tabnit.core.StoredCountsQuery;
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
 * E-13 수용 기준: 백업과 복원이 감사 기록에 남고, 복원한 뒤 정합성을 확인해 (개체와 관계의 수, 끝이 없는 관계 0)
 * 틀리면 실패로 끝낸다 (D2 AD-434, D7 9절). 파일을 뜨고 되돌리는 일은 설치 스크립트가 한다: 여기서는 서버의 명령 둘을 본다.
 *
 * <p>파일 이름과 수는 모두 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class BackupCommandTests {

	@Autowired
	AuditLog audit;

	@Autowired
	Clock clock;

	@Autowired
	StoredCountsQuery counts;

	// ── 백업: 수를 세어 알리고 감사 기록에 남긴다 ─────────────────────────────

	@Test
	void 백업의_명령은_지금의_수를_한_줄로_알리고_감사_기록에_남긴다() {
		long before = this.audit.lastId();
		ByteArrayOutputStream printed = new ByteArrayOutputStream();

		new BackupSummaryCommand(() -> new StoredCounts(7, 5, 0), this.audit, this.clock, "tabnit-시험.dump",
				new PrintStream(printed, true, StandardCharsets.UTF_8))
			.run(null);

		// 설치 스크립트가 이 줄을 읽어 백업 파일의 곁에 적어 둔다.
		assertThat(printed.toString(StandardCharsets.UTF_8)).contains("TABNIT_BACKUP_SUMMARY entities=7 relations=5");
		List<AuditRecord> rows = rows(before, "backup");
		assertThat(rows).hasSize(2);
		assertThat(rows.get(0).outcome()).isEqualTo(AuditOutcome.STARTED);
		assertThat(rows.get(1).outcome()).isEqualTo(AuditOutcome.SUCCESS);
		assertThat(rows.get(1).startedId()).isEqualTo(rows.get(0).id());
		assertThat(rows.get(1).actor()).isNull();
		assertThat(rows.get(1).target()).isEqualTo("file=tabnit-시험.dump");
		assertThat(rows.get(1).detail()).contains("via=command").contains("entities=7").contains("relations=5");
	}

	@Test
	void 백업의_명령은_저장소의_수를_그대로_센다() {
		StoredCounts now = this.counts.count();
		ByteArrayOutputStream printed = new ByteArrayOutputStream();

		new BackupSummaryCommand(this.counts::count, this.audit, this.clock, "tabnit-real.dump",
				new PrintStream(printed, true, StandardCharsets.UTF_8))
			.run(null);

		assertThat(printed.toString(StandardCharsets.UTF_8))
			.contains("TABNIT_BACKUP_SUMMARY entities=" + now.entities() + " relations=" + now.relations());
	}

	@Test
	void 끝이_없는_관계가_있으면_백업하지_않는다() {
		long before = this.audit.lastId();
		ByteArrayOutputStream printed = new ByteArrayOutputStream();

		assertThatThrownBy(() -> new BackupSummaryCommand(() -> new StoredCounts(7, 5, 2), this.audit, this.clock,
				"tabnit-broken.dump", new PrintStream(printed, true, StandardCharsets.UTF_8))
			.run(null)).isInstanceOf(BackupRejectedException.class).hasMessageContaining("끝이 없는 관계가 2개");

		// 스크립트가 읽는 줄을 내지 않는다: 줄이 없으면 스크립트는 파일을 뜨지 않는다.
		assertThat(printed.toString(StandardCharsets.UTF_8)).doesNotContain("TABNIT_BACKUP_SUMMARY");
		List<AuditRecord> rows = rows(before, "backup");
		assertThat(rows).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.STARTED, AuditOutcome.FAILED);
	}

	// ── 복원한 뒤의 확인 ───────────────────────────────────────────────

	@Test
	void 복원한_뒤_수가_백업할_때와_같으면_성공이고_감사_기록에_남는다() {
		long before = this.audit.lastId();

		new RestoreCheckCommand(() -> new StoredCounts(7, 5, 0), this.audit, this.clock, "tabnit-시험.dump", "7", "5")
			.run(null);

		List<AuditRecord> rows = rows(before, "restore");
		assertThat(rows).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.STARTED, AuditOutcome.SUCCESS);
		assertThat(rows.get(1).startedId()).isEqualTo(rows.get(0).id());
		assertThat(rows.get(1).target()).isEqualTo("file=tabnit-시험.dump");
		assertThat(rows.get(1).detail()).contains("via=command").contains("entities=7").contains("relations=5");
	}

	@Test
	void 복원한_뒤_개체의_수가_다르면_실패로_끝난다() {
		long before = this.audit.lastId();

		assertThatThrownBy(
				() -> new RestoreCheckCommand(() -> new StoredCounts(6, 5, 0), this.audit, this.clock, "t.dump", "7", "5")
					.run(null))
			.isInstanceOf(BackupRejectedException.class)
			.hasMessageContaining("개체")
			.hasMessageContaining("7")
			.hasMessageContaining("6");

		List<AuditRecord> rows = rows(before, "restore");
		assertThat(rows).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.STARTED, AuditOutcome.FAILED);
		// 무엇이 달랐는지 감사 기록에도 남는다.
		assertThat(rows.get(1).detail()).contains("expectedEntities=7").contains("entities=6");
	}

	@Test
	void 복원한_뒤_관계의_수가_다르면_실패로_끝난다() {
		assertThatThrownBy(
				() -> new RestoreCheckCommand(() -> new StoredCounts(7, 9, 0), this.audit, this.clock, "t.dump", "7", "5")
					.run(null))
			.isInstanceOf(BackupRejectedException.class)
			.hasMessageContaining("관계")
			.hasMessageContaining("5")
			.hasMessageContaining("9");
	}

	@Test
	void 복원한_뒤_끝이_없는_관계가_있으면_수가_같아도_실패로_끝난다() {
		long before = this.audit.lastId();

		assertThatThrownBy(
				() -> new RestoreCheckCommand(() -> new StoredCounts(7, 5, 1), this.audit, this.clock, "t.dump", "7", "5")
					.run(null))
			.isInstanceOf(BackupRejectedException.class)
			.hasMessageContaining("끝이 없는 관계가 1개");

		assertThat(rows(before, "restore")).extracting(AuditRecord::outcome)
			.containsExactly(AuditOutcome.STARTED, AuditOutcome.FAILED);
	}

	@Test
	void 빈_저장소를_복원한_것도_확인한다() {
		new RestoreCheckCommand(() -> new StoredCounts(0, 0, 0), this.audit, this.clock, "empty.dump", "0", "0").run(null);
	}

	@Test
	void 견줄_수를_읽지_못하면_확인하지_않고_실패로_끝난다() {
		long before = this.audit.lastId();

		for (String wrong : new String[] { "", " ", "일곱", "-1", "7.0", "+7", "99999999999999999999" }) {
			assertThatThrownBy(() -> new RestoreCheckCommand(() -> new StoredCounts(7, 5, 0), this.audit, this.clock,
					"t.dump", wrong, "5")
				.run(null)).as("개체의 수 [%s]", wrong)
				.isInstanceOf(BackupRejectedException.class)
				.hasMessageContaining("개체의 수");
			assertThatThrownBy(() -> new RestoreCheckCommand(() -> new StoredCounts(7, 5, 0), this.audit, this.clock,
					"t.dump", "7", wrong)
				.run(null)).as("관계의 수 [%s]", wrong)
				.isInstanceOf(BackupRejectedException.class)
				.hasMessageContaining("관계의 수");
		}
		// 읽지 못한 것은 확인을 시작하지도 않았다.
		assertThat(rows(before, "restore")).isEmpty();
	}

	@Test
	void 파일의_이름이_비면_하지_않는다() {
		assertThatThrownBy(() -> new BackupSummaryCommand(() -> new StoredCounts(1, 0, 0), this.audit, this.clock, " ",
				new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8))
			.run(null)).isInstanceOf(BackupRejectedException.class).hasMessageContaining("파일의 이름");
		assertThatThrownBy(
				() -> new RestoreCheckCommand(() -> new StoredCounts(1, 0, 0), this.audit, this.clock, "", "1", "0")
					.run(null))
			.isInstanceOf(BackupRejectedException.class)
			.hasMessageContaining("파일의 이름");
	}

	@Test
	void 수를_세지_못하면_그_까닭을_그대로_던지고_실패로_남긴다() {
		long before = this.audit.lastId();
		IllegalStateException cause = new IllegalStateException("지어낸 실패");

		assertThatThrownBy(() -> new RestoreCheckCommand(() -> {
			throw cause;
		}, this.audit, this.clock, "t.dump", "7", "5").run(null)).isSameAs(cause);

		assertThat(rows(before, "restore")).extracting(AuditRecord::outcome)
			.containsExactly(AuditOutcome.STARTED, AuditOutcome.FAILED);
	}

	// ── 명령으로 띄운 것을 알아본다 ─────────────────────────────────────────

	@Test
	void 백업과_복원의_실행_인자를_명령으로_알아본다() {
		assertThat(AccountCommands.requested(new String[] { "--tabnit.backup-summary.file=a.dump" })).isTrue();
		assertThat(AccountCommands.requested(new String[] { "--tabnit.restore-check.file=a.dump" })).isTrue();
		// 견줄 수만 주고 파일을 주지 않은 것은 명령이 아니다: 서버가 그대로 뜨지 않게 스크립트가 파일을 반드시 준다.
		assertThat(AccountCommands.requested(new String[] { "--tabnit.restore-check.entities=1" })).isFalse();
	}

	private List<AuditRecord> rows(long after, String action) {
		return this.audit.after(after).stream().filter(row -> action.equals(row.action())).toList();
	}

}
