package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.altumlab.tabnit.common.AuditChainBreak;
import com.altumlab.tabnit.common.AuditChainCheck;
import com.altumlab.tabnit.common.AuditEntry;
import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * 카드 E-39 수용 기준 (D2 AD-575): 감사 기록을 열쇠로 서명하는 설치는, 감사 기록의 끝이 그 열쇠로 서명되지 않은 백업을
 * 화면의 복원으로 받지 않는다. 쓰던 자료는 그대로다. 서명된 백업은 받는다.
 *
 * <p>제 PostgreSQL 컨테이너를 따로 띄운다 ({@link BackupServiceTest} 와 같은 까닭이고, 서명한 줄이 생기면 열쇠 없는
 * 다른 시험이 줄을 남기지 못한다). 열쇠와 값은 모두 지어낸 것이다.
 */
class BackupSignedAuditTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-07T01:02:03Z"), ZoneId.of("UTC"));

	/** 지어낸 열쇠. 시험에만 쓴다. */
	private static final byte[] KEY = "지어낸-감사-열쇠-복원-시험-0123456789-abcdef".getBytes(StandardCharsets.UTF_8);

	private static PostgreSQLContainer postgres;

	private static HikariDataSource pool;

	@TempDir
	Path dir;

	@BeforeAll
	static void start() {
		postgres = new PostgreSQLContainer(com.altumlab.tabnit.common.testing.TestDatabaseImage.get());
		postgres.start();
		Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).load().migrate();
		pool = new HikariDataSource();
		pool.setJdbcUrl(postgres.getJdbcUrl());
		pool.setUsername(postgres.getUsername());
		pool.setPassword(postgres.getPassword());
		pool.setMaximumPoolSize(3);
	}

	@AfterAll
	static void stop() {
		if (pool != null) {
			pool.close();
		}
		if (postgres != null) {
			postgres.stop();
		}
	}

	/** 컨테이너 안의 도구를 부른다. 파일은 컨테이너와 주고받는다. */
	private static final class ContainerPgTools implements PgTools {

		@Override
		public void dump(String database, String snapshotId, Path target) throws Failure {
			run("pg_dump", "-U", postgres.getUsername(), "-d", database, "--format=custom", "--snapshot=" + snapshotId, "--file=/tmp/out.dump");
			postgres.copyFileFromContainer("/tmp/out.dump", target.toString());
		}

		@Override
		public void check(Path file) throws Failure {
			postgres.copyFileToContainer(MountableFile.forHostPath(file), "/tmp/check.dump");
			run("pg_restore", "--list", "/tmp/check.dump");
		}

		@Override
		public void restore(String database, Path file, String username, String password) throws Failure {
			postgres.copyFileToContainer(MountableFile.forHostPath(file), "/tmp/in.dump");
			// 제품과 같게 그 계정으로, 비밀번호를 주고 붙는다 (컨테이너 안의 소켓은 비밀번호 없이 받으므로 주소로 붙는다).
			run("env", "PGPASSWORD=" + password, "pg_restore", "-h", "127.0.0.1", "-U", username, "-d", database, "--no-password",
					"--no-owner", "--no-acl", "--no-comments", "--exit-on-error", "--single-transaction", "/tmp/in.dump");
		}

		private static void run(String... command) throws Failure {
			try {
				org.testcontainers.containers.Container.ExecResult result = postgres.execInContainer(command);
				if (result.getExitCode() != 0) {
					throw new Failure(command[0] + " 가 실패로 끝났습니다: " + result.getStderr());
				}
			}
			catch (java.io.IOException e) {
				throw new Failure(command[0] + " 를 실행하지 못했습니다", e);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new Failure(command[0] + " 를 기다리다 멈췄습니다", e);
			}
		}
	}

	private BackupService service(AuditLog audit) {
		return new BackupService(pool, BackupService.Address.of(postgres.getJdbcUrl().replaceFirst("\\?.*$", ""), postgres.getUsername(),
				postgres.getPassword()), new BackupFiles(Optional.of(this.dir)), new ContainerPgTools(), audit, CLOCK,
				ZoneId.of("Asia/Seoul"), "0.0.0-test", 10L * 1024 * 1024, null);
	}

	private static long markers(AuditLog audit) {
		return audit.after(0).stream().filter(row -> "bsMarker".equals(row.action())).count();
	}

	private static void mark(AuditLog audit, String mark) {
		audit.record(new AuditEntry(CLOCK.instant(), "bs-test", "bsMarker", "mark=" + mark, null, AuditOutcome.SUCCESS, null,
				null, null));
	}

	@Test
	void 열쇠로_서명하는_설치는_서명되지_않은_백업을_받지_않고_서명된_백업은_받는다() throws Exception {
		AuditLog plain = new AuditLog(pool);
		AuditLog keyed = new AuditLog(pool, KEY);
		// 열쇠를 넣기 전에 뜬 백업: 감사 기록의 끝이 서명한 줄이 아니다. 손댄 사람이 서명한 줄을 떼고 다시 이은 백업도 이 꼴이다.
		mark(plain, "bs-before-key");
		BackupFiles.Entry unsigned = service(plain).backup("bs-operator");
		// 열쇠를 넣었다: 그 뒤의 줄은 서명한다.
		mark(keyed, "bs-signed");
		long now = markers(keyed);
		long last = keyed.lastId();

		assertThatThrownBy(() -> service(keyed).restore(unsigned.name(), unsigned.name(), "bs-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> {
				assertThat(e.code()).isEqualTo("RESTORE_FAILED");
				assertThat(e.getMessage()).contains("지금의 데이터는 그대로입니다").contains("서명되어 있지 않습니다");
			});
		// 쓰던 자료는 그대로다. 거부한 것이 감사 기록에 까닭과 함께 남는다.
		assertThat(markers(keyed)).isEqualTo(now);
		assertThat(keyed.after(last).stream().filter(row -> "restore".equals(row.action())).map(row -> row.outcome() + " " + row.detail()))
			.containsExactly("STARTED null", "FAILED reason=auditUnsigned");
		assertThat(keyed.verify().intact()).isTrue();

		// 서명하는 설치가 뜬 백업은 받는다: 시작의 줄이 서명한 줄로 백업에 담긴다.
		BackupFiles.Entry signed = service(keyed).backup("bs-operator");
		mark(keyed, "bs-after");
		service(keyed).restore(signed.name(), signed.name(), "bs-operator");

		assertThat(markers(keyed)).isEqualTo(now);
		AuditChainCheck check = keyed.verify();
		assertThat(check.intact()).isTrue();
		assertThat(check.lastSigned()).isTrue();
		// 복원한 것이 복원한 저장소의 감사 기록에 서명한 줄로 남았다.
		assertThat(keyed.after(0).stream().filter(row -> "restore".equals(row.action())).reduce((a, b) -> b).orElseThrow().outcome())
			.isEqualTo(AuditOutcome.SUCCESS);
		assertThat(check.firstSignedId()).isNotNull();

		// 열쇠가 없는 설치는 서명한 줄이 든 백업을 받지 않는다.
		assertThatThrownBy(() -> service(plain).restore(signed.name(), signed.name(), "bs-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.getMessage()).contains("열쇠가 없습니다"));
		// 다른 열쇠의 설치도 받지 않는다: 그 열쇠로는 서명한 줄이 맞지 않는다 (백업 안의 줄을 고친 것과 같은 길이다).
		AuditLog other = new AuditLog(pool, "다른-지어낸-열쇠-복원-시험-9876543210-zyxwvu".getBytes(StandardCharsets.UTF_8));
		assertThatThrownBy(() -> service(other).restore(signed.name(), signed.name(), "bs-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.getMessage()).contains("이 설치의 열쇠로 맞지 않습니다"));
		assertThat(markers(keyed)).isEqualTo(now);
	}

	@Test
	void 받지_않는_까닭은_어긋난_줄과_서명되지_않은_끝이다() {
		assertThat(BackupService.auditRefusal(new AuditChainCheck(true, 5, 5L, "a".repeat(64), null, null, 2, true, 4L), true)).isNull();
		assertThat(BackupService.auditRefusal(new AuditChainCheck(true, 5, 5L, "a".repeat(64), null, null, 0, false, null), true).getMessage())
			.contains("서명되어 있지 않습니다").contains("install.sh restore");
		// 한 줄도 없는 감사 기록도 서명된 끝이 없다.
		assertThat(BackupService.auditRefusal(new AuditChainCheck(true, 0, null, null, null, null, 0, false, null), true)).isNotNull();
		assertThat(BackupService.auditRefusal(
				new AuditChainCheck(false, 3, 3L, "a".repeat(64), 4L, AuditChainBreak.CONTENT_MISMATCH, 1, true, 3L), true).getMessage())
			.contains("4번 줄").contains("맞지 않습니다");
		// 열쇠가 없는 설치: 서명한 줄이 든 백업만 받지 않는다. 그 밖의 것은 앞서와 같이 받는다.
		assertThat(BackupService.auditRefusal(
				new AuditChainCheck(false, 3, 3L, "a".repeat(64), 4L, AuditChainBreak.KEY_MISSING, 0, false, null), false).getMessage())
			.contains("열쇠가 없습니다");
		assertThat(BackupService.auditRefusal(new AuditChainCheck(true, 5, 5L, "a".repeat(64), null, null, 0, false, null), false))
			.isNull();
		assertThat(BackupService.auditRefusal(
				new AuditChainCheck(false, 3, 3L, "a".repeat(64), 4L, AuditChainBreak.CONTENT_MISMATCH, 0, false, null), false)).isNull();
	}

}
