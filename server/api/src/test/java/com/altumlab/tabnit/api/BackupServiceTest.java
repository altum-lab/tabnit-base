package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import com.altumlab.tabnit.common.AuditRecord;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * E-36 수용 기준 (D2 AD-558 의 (9), AD-564): 화면에서 백업을 뜨고, 그 백업으로 복원하면 자료가 백업할 때로 돌아온다. 확인이
 * 틀리면 쓰던 자료는 그대로다.
 *
 * <p>제 PostgreSQL 컨테이너를 따로 띄운다: 복원은 데이터베이스를 바꿔 끼우는 일이라 다른 시험과 저장소를 나눠 쓰지 않는다.
 * pg_dump 와 pg_restore 는 그 컨테이너 안의 것을 부른다 (시험을 돌리는 PC 에는 없을 수 있다): 제품이 쓰는 것과 같은 도구,
 * 같은 인자다. 제품의 이미지에 든 도구를 부르는 길은 설치한 제품으로 돌려 보는 점검 (tools/backup-restore-check.sh)이 본다.
 * 값은 모두 지어낸 것이다.
 */
class BackupServiceTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-06T01:02:03Z"), ZoneId.of("UTC"));

	private static PostgreSQLContainer postgres;

	private static HikariDataSource pool;

	private static JdbcTemplate jdbc;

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
		jdbc = new JdbcTemplate(pool);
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

	private BackupService service(Runnable afterRestore) {
		return new BackupService(pool, BackupService.Address.of(postgres.getJdbcUrl().replaceFirst("\\?.*$", ""), postgres.getUsername(),
				postgres.getPassword()), new BackupFiles(Optional.of(this.dir)), new ContainerPgTools(), new AuditLog(pool), CLOCK,
				ZoneId.of("Asia/Seoul"), "0.0.0-test", 10L * 1024 * 1024, afterRestore);
	}

	/** 시험이 넣은 표시의 줄의 수. 자료가 바뀌었는지와 되돌아왔는지를 이것으로 본다 (감사 기록의 줄이다: 공개 API 로 넣는다). */
	private static int users() {
		return (int) new AuditLog(pool).after(0).stream().filter(row -> "bkMarker".equals(row.action())).count();
	}

	private static void addUser(String mark) {
		new AuditLog(pool).record(new com.altumlab.tabnit.common.AuditEntry(CLOCK.instant(), "bk-test", "bkMarker", "mark=" + mark, null,
				AuditOutcome.SUCCESS, null, null, null));
	}

	@Test
	void 백업하면_한_벌의_파일과_감사_기록이_남고_그것으로_복원하면_백업할_때로_돌아온다() throws Exception {
		BackupService service = service(null);
		AuditLog audit = new AuditLog(pool);
		addUser("bk-before");
		int before = users();
		long mark = audit.lastId();

		BackupFiles.Entry made = service.backup("bk-operator");

		// 이름은 설치의 시간대의 때로 짓는다. 곁의 파일은 스크립트와 같은 꼴이고 지문이 맞는다.
		assertThat(made.name()).isEqualTo("tabnit-20261206-100203.dump");
		assertThat(made.problem()).isNull();
		assertThat(made.summary().version()).isEqualTo("0.0.0-test");
		assertThat(made.summary().sha256()).isEqualTo(BackupFiles.sha256(this.dir.resolve(made.name())));
		assertThat(made.summary().counts()).containsKey("app_user").containsKey("flyway_schema_history");
		assertThat(Files.readString(this.dir.resolve(made.name() + ".summary"))).isEqualTo(made.summary().format());
		assertThat(this.dir.toFile().list()).containsExactlyInAnyOrder(made.name(), made.name() + ".summary");
		assertThat(service.list()).containsExactly(made);
		// 감사 기록: 시작과 성공. 시작의 줄은 백업에 담긴다 (행의 수에 들어 있다).
		List<AuditRecord> lines = audit.after(mark).stream().filter(row -> "backup".equals(row.action())).toList();
		assertThat(lines).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.STARTED, AuditOutcome.SUCCESS);
		assertThat(lines).allSatisfy(row -> {
			assertThat(row.actor()).isEqualTo("bk-operator");
			assertThat(row.target()).isEqualTo("file=" + made.name());
		});
		assertThat(lines.get(1).detail()).contains("tables=" + made.summary().tables()).contains("sha256=" + made.summary().sha256());
		// 같은 초에 한 번 더 뜨면 덮어쓰지 않고 다른 이름이 된다.
		assertThat(service.backup("bk-operator").name()).isEqualTo("tabnit-20261206-100203-2.dump");

		// 백업한 뒤에 자료가 바뀐다.
		addUser("bk-after-1");
		addUser("bk-after-2");
		assertThat(users()).isEqualTo(before + 2);

		// 확인의 이름이 다르면 하지 않는다.
		assertThatThrownBy(() -> service.restore(made.name(), "다른-이름.dump", "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("RESTORE_NOT_CONFIRMED"));
		assertThat(users()).isEqualTo(before + 2);
		// 거부한 복원도 감사 기록에 남는다 (카드 E-42, D2 AD-589).
		assertThat(new AuditLog(pool).after(0)).anySatisfy(row -> {
			assertThat(row.action()).isEqualTo("restore");
			assertThat(row.outcome()).isEqualTo(AuditOutcome.FAILED);
			assertThat(row.detail()).contains("RESTORE_NOT_CONFIRMED");
		});

		// 돌고 있는 다른 일이 한도 안에 끝나지 않으면 복원하지 않는다. 그 뒤에 새 일을 다시 받는다.
		service.drainLimit(java.time.Duration.ofMillis(200));
		service.activity().enter();
		service.activity().enter();
		assertThatThrownBy(() -> service.restore(made.name(), made.name(), "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("RESTORE_BUSY"));
		assertThat(service.restoring()).isFalse();
		assertThat(users()).isEqualTo(before + 2);
		service.activity().leave();
		service.activity().leave();
		assertThat(service.activity().tryEnter()).as("거부한 뒤에는 새 일을 받는다").isTrue();
		service.activity().leave();
		service.drainLimit(java.time.Duration.ofSeconds(60));

		BackupService.Restored restored = service.restore(made.name(), made.name(), "bk-operator");

		assertThat(restored.tables()).isEqualTo(made.summary().tables());
		assertThat(restored.rows()).isEqualTo(made.summary().rows());
		assertThat(restored.restarting()).isFalse();
		assertThat(service.restoring()).isFalse();
		// 같은 풀로 다시 읽는다: 백업할 때의 자료다. 뒤에 넣은 둘이 없다.
		assertThat(users()).isEqualTo(before);
		assertThat(new AuditLog(pool).after(0)).noneMatch(row -> "mark=bk-after-1".equals(row.target()));
		// 복원한 것이 복원한 저장소의 감사 기록에 남았다. 쓰던 것은 이름을 바꿔 남아 있다.
		List<AuditRecord> restoredLines = new AuditLog(pool).after(0).stream().filter(row -> "restore".equals(row.action())).toList();
		// (같은 저장소를 쓰는 다른 시험의 줄이 앞에 있을 수 있다: 마지막 둘이 이번 것이다.)
		assertThat(restoredLines.subList(restoredLines.size() - 2, restoredLines.size())).extracting(AuditRecord::outcome)
			.containsExactly(AuditOutcome.STARTED, AuditOutcome.SUCCESS);
		assertThat(restoredLines.get(restoredLines.size() - 1).actor()).isEqualTo("bk-operator");
		assertThat(restoredLines.get(restoredLines.size() - 1).detail()).contains("sha256=" + made.summary().sha256());
		assertThat(jdbc.queryForList("select datname from pg_database where datname like ?", String.class, postgres.getDatabaseName() + "\\_%"))
			.containsExactly(postgres.getDatabaseName() + "_before_restore");
		// 넣어 보는 데 쓴 임시 계정과 견준 데이터베이스는 남지 않는다. 복원한 표는 앱의 계정의 것이다.
		assertThat(jdbc.queryForList("select rolname from pg_roles where rolname like '%restore_loader'", String.class)).isEmpty();
		assertThat(jdbc.queryForList("select tableowner from pg_tables where schemaname = 'public'", String.class))
			.isNotEmpty().containsOnly(postgres.getUsername());
		assertThat(jdbc.queryForObject("select pg_catalog.pg_get_userbyid(datdba) from pg_database where datname = current_database()",
				String.class)).isEqualTo(postgres.getUsername());
		// 한 번 더 복원해도 된다 (남겨 둔 것은 지워지고 새로 남는다).
		service.restore(made.name(), made.name(), "bk-operator");
		assertThat(users()).isEqualTo(before);
	}

	@Test
	void 확장의_형식을_쓰는_표의_자료도_백업과_복원을_지난다() throws Exception {
		// 문서 통합의 조각의 벡터 (카드 M-16, D2 AD-612): pgvector 확장의 형식 (vector)의 열이다. 권한 낮은 임시 계정은 확장을 켜지
		// 못한다: 넣어 볼 데이터베이스에 앱이 먼저 켜 둔다. 값은 모두 지어낸 것이다.
		String id = "bk-vector|절차서|PR-01";
		jdbc.update("insert into document (id, pack_id, document_type, document_no, title, created_at, created_by) values (?, 'bk-vector',"
				+ " '절차서', 'PR-01', '지어낸 절차서', now(), 'bk-test')", id);
		jdbc.update("insert into document_revision (document_id, revision_no, valid_from, status, store_kind, storage_key, sha256,"
				+ " size_bytes, file_name, registered_at, registered_by, title) values (?, '1', date '2026-02-01', 'DRAFT', 'VOLUME', 'k', ?,"
				+ " 1, 'a.txt', now(), 'bk-test', '지어낸 절차서')", id, "0".repeat(64));
		jdbc.update("insert into document_fragment (document_id, revision_no, seq, kind, locator, text) values (?, '1', 1, 'TEXT', '줄 1',"
				+ " '지어낸 글')", id);
		jdbc.update("insert into document_embedding (document_id, revision_no, seq, model_name, embedding, embedded_at) values (?, '1', 1,"
				+ " '지어낸-모델', '[0.25,-1.5,3]'::vector, now())", id);
		BackupService service = service(null);

		BackupFiles.Entry made = service.backup("bk-operator");
		assertThat(made.summary().counts()).containsEntry("document_embedding", 1L);
		// 백업한 뒤에 벡터가 바뀐다.
		jdbc.update("update document_embedding set embedding = '[9,9,9]'::vector where document_id = ?", id);

		service.restore(made.name(), made.name(), "bk-operator");

		assertThat(jdbc.queryForObject("select embedding::text from document_embedding where document_id = ?", String.class, id))
			.isEqualTo("[0.25,-1.5,3]");
		// 복원한 데이터베이스에서 그 형식의 셈이 된다 (확장이 켜져 있다).
		assertThat(jdbc.queryForObject("select vector_dims(embedding) from document_embedding where document_id = ?", Integer.class, id))
			.isEqualTo(3);
		assertThat(jdbc.queryForList("select extname from pg_extension where extname = 'vector'", String.class)).containsExactly("vector");
	}

	@Test
	void 문서_통합을_켠_설치에서는_백업의_곁에_원문의_묶음을_만들고_복원할_때_푼다() throws Exception {
		// 카드 M-20, D2 AD-615: 화면의 백업과 복원이 문서의 원문을 담는다 (설치 스크립트와 같은 한 벌). 내용은 지어낸 것이다.
		Path originals = this.dir.resolve("originals-store");
		com.altumlab.tabnit.document.VolumeOriginalStore store = new com.altumlab.tabnit.document.VolumeOriginalStore(originals);
		byte[] one = "지어낸 원문 하나".getBytes(java.nio.charset.StandardCharsets.UTF_8);
		byte[] two = "지어낸 원문 둘".getBytes(java.nio.charset.StandardCharsets.UTF_8);
		store.put("ab/cd01", one);
		store.put("ab/cd02", two);
		BackupService service = service(null);
		service.originals(store);
		assertThat(service.bundlesOriginals()).isTrue();

		BackupFiles.Entry made = service.backup("bk-operator");

		// 넷이 한 벌이다. 원문의 요약은 설치 스크립트의 것과 같은 꼴이다 (원문의 수와 묶음의 지문).
		String name = made.name();
		assertThat(this.dir.toFile().list((folder, file) -> file.startsWith(name))).containsExactlyInAnyOrder(name, name + ".summary",
				name + ".originals.tar", name + ".originals.summary");
		assertThat(Files.readString(this.dir.resolve(name + ".originals.summary")))
			.isEqualTo("files=2\nsha256=" + BackupFiles.sha256(this.dir.resolve(name + ".originals.tar")) + "\n");
		assertThat(service.originalsOf(name)).hasValueSatisfying(bundle -> {
			assertThat(bundle.files()).isEqualTo(2);
			assertThat(bundle.problem()).isNull();
		});
		// 목록에는 백업 하나로 보인다 (곁의 파일은 따로 나오지 않는다).
		assertThat(service.list()).extracting(BackupFiles.Entry::name).containsOnlyOnce(name).noneMatch(file -> file.contains("originals"));
		assertThat(new AuditLog(pool).after(0)).anySatisfy(row -> {
			assertThat(row.action()).isEqualTo("backup");
			assertThat(String.valueOf(row.detail())).contains("originals=2");
		});

		// 백업한 뒤: 원문 하나가 없어지고, 새 원문 하나가 올라왔다.
		Files.delete(originals.resolve("ab/cd01"));
		byte[] later = "백업한 뒤에 올라온 원문".getBytes(java.nio.charset.StandardCharsets.UTF_8);
		store.put("ff/ee03", later);

		BackupService.Restored restored = service.restore(name, name, "bk-operator");

		// 없어진 것이 돌아오고, 있던 것은 건드리지 않고, 백업한 뒤에 올라온 것은 지우지 않는다.
		assertThat(restored.originals().code()).isEqualTo("RESTORED");
		assertThat(restored.originals().extracted()).isEqualTo(1);
		assertThat(restored.originals().present()).isEqualTo(1);
		assertThat(store.get("ab/cd01")).hasValue(one);
		assertThat(store.get("ab/cd02")).hasValue(two);
		assertThat(store.get("ff/ee03")).hasValue(later);

		// 복원의 감사 기록에 원문을 어떻게 했는지가 남는다.
		assertThat(new AuditLog(pool).after(0)).anySatisfy(row -> {
			assertThat(row.action()).isEqualTo("restore");
			assertThat(String.valueOf(row.detail())).contains("originals=RESTORED/1/1");
		});
		// 묶음이 상했으면 (지문이 다르다) 복원하지 않고 아무것도 풀지 않는다.
		Files.delete(originals.resolve("ab/cd01"));
		Path bundle = this.dir.resolve(name + ".originals.tar");
		byte[] good = Files.readAllBytes(bundle);
		byte[] broken = good.clone();
		broken[600] ^= 0x01;
		Files.write(bundle, broken);
		addUser("bk-originals-kept");
		int before = users();
		assertThatThrownBy(() -> service.restore(name, name, "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("RESTORE_FAILED"));
		assertThat(originals.resolve("ab/cd01")).doesNotExist();
		assertThat(users()).isEqualTo(before);
		// 묶음과 요약은 한 벌이다: 하나만 있으면 복원할 수 없는 백업이다.
		Files.write(bundle, good);
		Path bundleSummary = this.dir.resolve(name + ".originals.summary");
		String summaryText = Files.readString(bundleSummary);
		Files.delete(bundleSummary);
		assertThat(service.originalsOf(name)).hasValueSatisfying(left -> assertThat(left.problem()).isEqualTo("ORIGINALS_INCOMPLETE"));
		assertThatThrownBy(() -> service.restore(name, name, "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("BACKUP_NOT_RESTORABLE"));
		Files.writeString(bundleSummary, "files=둘\n");
		assertThat(service.originalsOf(name)).hasValueSatisfying(left -> assertThat(left.problem()).isEqualTo("ORIGINALS_INVALID"));
		Files.writeString(bundleSummary, summaryText);

		// 문서 통합을 켜지 않은 설치에서 그 백업을 복원하면: 데이터는 복원하고 원문은 풀지 않았다고 알린다.
		BackupService plain = service(null);
		assertThat(plain.bundlesOriginals()).isFalse();
		BackupService.Restored without = plain.restore(name, name, "bk-operator");
		assertThat(without.originals().code()).isEqualTo("DOCUMENTS_DISABLED");
		assertThat(originals.resolve("ab/cd01")).doesNotExist();
	}

	@Test
	void 원문_없이_뜬_백업을_복원하면_데이터에_적힌_원문이_묶음에_없다고_알린다() throws Exception {
		// 문서 통합을 켜지 않은 채 뜬 백업 (또는 화면으로 올린 백업): 곁에 묶음이 없다. 데이터에는 문서의 개정이 있다.
		String id = "bk-no-bundle|절차서|PR-01";
		jdbc.update("insert into document (id, pack_id, document_type, document_no, title, created_at, created_by) values (?, 'bk-no-bundle',"
				+ " '절차서', 'PR-01', '지어낸 절차서', now(), 'bk-test')", id);
		jdbc.update("insert into document_revision (document_id, revision_no, valid_from, status, store_kind, storage_key, sha256,"
				+ " size_bytes, file_name, registered_at, registered_by, title) values (?, '1', date '2026-02-01', 'DRAFT', 'VOLUME', 'k', ?,"
				+ " 1, 'a.txt', now(), 'bk-test', '지어낸 절차서')", id, "1".repeat(64));
		BackupService plain = service(null);
		BackupFiles.Entry made = plain.backup("bk-operator");
		assertThat(this.dir.toFile().list((folder, file) -> file.startsWith(made.name()))).containsExactlyInAnyOrder(made.name(),
				made.name() + ".summary");
		assertThat(plain.originalsOf(made.name())).isEmpty();

		BackupService.Restored restored = plain.restore(made.name(), made.name(), "bk-operator");

		assertThat(restored.originals().code()).isEqualTo("NOT_IN_BACKUP");
		assertThat(restored.originals().recorded()).isGreaterThanOrEqualTo(1);
	}

	@Test
	void 넣은_것이_백업할_때와_다르면_복원하지_않고_쓰던_자료는_그대로다() throws Exception {
		BackupService service = service(null);
		BackupFiles.Entry made = service.backup("bk-operator");
		addUser("bk-kept");
		int now = users();
		// 곁의 파일의 수를 고친다 (지문은 그대로): 넣은 것과 맞지 않게 된다.
		Path summaryFile = this.dir.resolve(made.name() + ".summary");
		BackupFiles.Summary summary = made.summary();
		java.util.TreeMap<String, Long> wrong = new java.util.TreeMap<>(summary.counts());
		wrong.put("app_user", wrong.get("app_user") + 7);
		// (수를 고칠 표는 어느 것이든 된다.)
		Files.writeString(summaryFile, new BackupFiles.Summary(summary.version(), summary.sha256(), wrong).format());
		long mark = new AuditLog(pool).lastId();

		assertThatThrownBy(() -> service.restore(made.name(), made.name(), "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> {
				assertThat(e.code()).isEqualTo("RESTORE_FAILED");
				assertThat(e.getMessage()).contains("지금의 데이터는 그대로");
			});

		assertThat(users()).isEqualTo(now);
		assertThat(service.restoring()).isFalse();
		// 넣어 본 것은 지웠다. 실패가 쓰던 저장소의 감사 기록에 까닭과 함께 남았다.
		assertThat(jdbc.queryForList("select datname from pg_database where datname = ?", String.class, postgres.getDatabaseName() + "_restore"))
			.isEmpty();
		List<AuditRecord> lines = new AuditLog(pool).after(mark).stream().filter(row -> "restore".equals(row.action())).toList();
		assertThat(lines).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.STARTED, AuditOutcome.FAILED);
		assertThat(lines.get(1).detail()).contains("reason=countMismatch");

		// 상한 파일 (지문이 다르다), 곁의 파일이 없는 것, 없는 파일, 틀린 이름.
		Files.writeString(summaryFile, summary.format());
		Files.write(this.dir.resolve(made.name()), new byte[] { 1, 2, 3 });
		assertThatThrownBy(() -> service.restore(made.name(), made.name(), "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("RESTORE_FAILED"));
		Files.delete(summaryFile);
		assertThatThrownBy(() -> service.restore(made.name(), made.name(), "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("BACKUP_NOT_RESTORABLE"));
		assertThatThrownBy(() -> service.restore("nope.dump", "nope.dump", "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("BACKUP_NOT_FOUND"));
		assertThatThrownBy(() -> service.restore("../x.dump", "../x.dump", "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("INVALID_BACKUP_NAME"));
		assertThat(users()).isEqualTo(now);
	}

	@Test
	void 복원한_뒤에_앱을_다시_띄우는_설치에서는_그_일을_부르고_뜰_때까지_다른_요청을_받지_않는다() {
		AtomicInteger restarted = new AtomicInteger();
		BackupService service = service(restarted::incrementAndGet);
		BackupFiles.Entry made = service.backup("bk-operator");

		BackupService.Restored restored = service.restore(made.name(), made.name(), "bk-operator");

		assertThat(restored.restarting()).isTrue();
		assertThat(restarted).hasValue(1);
		assertThat(service.restoring()).isTrue();
	}

	@Test
	void 다른_곳에서_뜬_백업을_올리면_지문과_꼴을_확인한_뒤에만_목록에_넣는다() throws Exception {
		// 다른 폴더에서 뜬 것을 이 폴더로 올린다.
		Path elsewhere = Files.createDirectory(this.dir.resolve("elsewhere"));
		BackupService source = new BackupService(pool, BackupService.Address.of(postgres.getJdbcUrl().replaceFirst("\\?.*$", ""),
				postgres.getUsername(), postgres.getPassword()), new BackupFiles(Optional.of(elsewhere)), new ContainerPgTools(),
				new AuditLog(pool), CLOCK, ZoneId.of("UTC"), "0.0.0-other", 10L * 1024 * 1024, null);
		BackupFiles.Entry made = source.backup("bk-operator");
		byte[] dump = Files.readAllBytes(elsewhere.resolve(made.name()));
		String summary = Files.readString(elsewhere.resolve(made.name() + ".summary"));
		Path target = Files.createDirectory(this.dir.resolve("target"));
		BackupService service = new BackupService(pool, BackupService.Address.of(postgres.getJdbcUrl().replaceFirst("\\?.*$", ""),
				postgres.getUsername(), postgres.getPassword()), new BackupFiles(Optional.of(target)), new ContainerPgTools(),
				new AuditLog(pool), CLOCK, ZoneId.of("UTC"), "0.0.0-test", dump.length + 10L, null);

		// 곁의 파일 없이 백업 파일만 올 수 없다.
		assertThatThrownBy(() -> service.acceptDump("moved.dump", new ByteArrayInputStream(dump), "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("BACKUP_SUMMARY_MISSING"));
		// 꼴이 틀린 곁의 파일, 틀린 이름.
		assertThatThrownBy(() -> service.acceptSummary("moved.dump", "이것은 summary 가 아니다"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("INVALID_BACKUP_SUMMARY"));
		assertThatThrownBy(() -> service.acceptSummary("../moved.dump", summary))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("INVALID_BACKUP_NAME"));

		// 지문이 다른 파일: 받지 않고 받은 것을 모두 지운다 (곁의 파일도 다시 올려야 한다).
		service.acceptSummary("moved.dump", summary);
		assertThat(service.list()).isEmpty();
		byte[] other = dump.clone();
		other[other.length - 1] ^= 1;
		assertThatThrownBy(() -> service.acceptDump("moved.dump", new ByteArrayInputStream(other), "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("BACKUP_FILE_MISMATCH"));
		assertThat(target.toFile().list()).isEmpty();
		// 받지 않은 올리기도 감사 기록에 남는다 (카드 E-42).
		assertThat(new AuditLog(pool).after(0)).anySatisfy(row -> {
			assertThat(row.action()).isEqualTo("uploadBackup");
			assertThat(row.outcome()).isEqualTo(AuditOutcome.FAILED);
			assertThat(row.detail()).contains("BACKUP_FILE_MISMATCH");
		});
		// 한도를 넘는 파일.
		service.acceptSummary("moved.dump", summary);
		byte[] large = new byte[dump.length + 11];
		assertThatThrownBy(() -> service.acceptDump("moved.dump", new ByteArrayInputStream(large), "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("BACKUP_TOO_LARGE"));
		assertThat(target.toFile().list()).isEmpty();
		// 지문은 맞지만 백업 파일이 아닌 것.
		byte[] text = "백업 파일이 아니다".getBytes(StandardCharsets.UTF_8);
		Path fake = Files.write(this.dir.resolve("fake.bin"), text);
		service.acceptSummary("fake.dump",
				new BackupFiles.Summary("1", BackupFiles.sha256(fake), new java.util.TreeMap<>(java.util.Map.of("a", 1L))).format());
		assertThatThrownBy(() -> service.acceptDump("fake.dump", new ByteArrayInputStream(text), "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("BACKUP_FILE_UNREADABLE"));
		assertThat(target.toFile().list()).isEmpty();

		// 맞는 한 벌.
		service.acceptSummary("moved.dump", summary);
		BackupFiles.Entry accepted = service.acceptDump("moved.dump", new ByteArrayInputStream(dump), "bk-operator");
		assertThat(accepted.name()).isEqualTo("moved.dump");
		assertThat(accepted.summary().version()).isEqualTo("0.0.0-other");
		assertThat(accepted.summary().sha256()).isEqualTo(made.summary().sha256());
		assertThat(service.list()).containsExactly(accepted);
		// 같은 이름으로 다시 올릴 수 없다.
		assertThatThrownBy(() -> service.acceptSummary("moved.dump", summary))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("BACKUP_EXISTS"));
		// 올린 것으로 복원한다.
		int before = users();
		addUser("bk-upload-after");
		service.restore("moved.dump", "moved.dump", "bk-operator");
		assertThat(users()).isLessThanOrEqualTo(before);
	}

	// ── 다른 곳에서 온 백업을 믿지 않는다 (D2 AD-564 의 (자)) ─────────────────────────

	/**
	 * 제품의 스키마 변경 파일로 만든 데이터베이스에 문장을 더 돌린 뒤, 그것을 제품의 백업으로 뜬다 (한 벌). 손으로 만든 백업을
	 * 흉내 낸다: 지문과 표마다의 행의 수는 맞다.
	 */
	private BackupFiles.Entry foreignBackup(String database, Path into, String... statements) throws Exception {
		jdbc.execute("create database " + database);
		String url = postgres.getJdbcUrl().replaceFirst("\\?.*$", "").replaceFirst("/[^/]+$", "/" + database);
		Flyway.configure().dataSource(url, postgres.getUsername(), postgres.getPassword()).load().migrate();
		try (HikariDataSource other = new HikariDataSource()) {
			other.setJdbcUrl(url);
			other.setUsername(postgres.getUsername());
			other.setPassword(postgres.getPassword());
			other.setMaximumPoolSize(2);
			JdbcTemplate there = new JdbcTemplate(other);
			for (String statement : statements) {
				there.execute(statement);
			}
			return new BackupService(other, BackupService.Address.of(url, postgres.getUsername(), postgres.getPassword()),
					new BackupFiles(Optional.of(into)), new ContainerPgTools(), new AuditLog(other), CLOCK, ZoneId.of("UTC"), "0.0.0-foreign",
					10L * 1024 * 1024, null)
				.backup("bk-someone");
		}
	}

	@Test
	void 제품에_없는_함수와_트리거가_든_백업은_복원하지_않고_쓰던_자료는_그대로다() throws Exception {
		BackupService service = service(null);
		addUser("bk-safe");
		int now = users();
		// 감사 기록에 줄이 들어올 때마다 도는 함수를 심은 백업. 끼우면 앱의 권한 (최고 권한)으로 돌게 된다.
		BackupFiles.Entry planted = foreignBackup("bk_planted", this.dir,
				"create function bk_planted_fn() returns trigger language plpgsql as 'begin return new; end'",
				"create trigger bk_planted_trg before insert on audit_log for each row execute function bk_planted_fn()");
		long mark = new AuditLog(pool).lastId();

		assertThatThrownBy(() -> service.restore(planted.name(), planted.name(), "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> {
				assertThat(e.code()).isEqualTo("RESTORE_FAILED");
				assertThat(e.getMessage()).contains("지금의 데이터는 그대로").contains("구조가 이 제품의 것과 다릅니다");
			});

		assertThat(users()).isEqualTo(now);
		List<AuditRecord> lines = new AuditLog(pool).after(mark).stream().filter(row -> "restore".equals(row.action())).toList();
		assertThat(lines).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.STARTED, AuditOutcome.FAILED);
		assertThat(lines.get(1).detail()).contains("reason=schemaMismatch");
		// 넣어 본 것, 견준 것, 임시 계정이 남지 않았다.
		// (앞의 복원이 남겨 둔 "…_before_restore" 는 따로다: 그것은 남는 것이 맞다.)
		assertThat(jdbc.queryForList("select datname from pg_database where datname in (?, ?)", String.class,
				postgres.getDatabaseName() + "_restore", postgres.getDatabaseName() + "_reference")).isEmpty();
		assertThat(jdbc.queryForList("select rolname from pg_roles where rolname like '%restore_loader'", String.class)).isEmpty();
	}

	@Test
	void 제품의_함수의_이름은_두고_본문만_바꾼_백업으로_복원해도_바꾼_본문은_들어오지_않는다() throws Exception {
		// 구조를 견주는 것으로는 알아보지 못하는 손댄 백업이다 (이름과 종류가 제품의 것과 같다). 그래도 끼우는 것은 스키마 변경
		// 파일만으로 만든 데이터베이스이고 백업에서는 자료만 옮긴다: 바꾼 본문은 어디에도 남지 않는다.
		BackupService service = service(null);
		String function = jdbc.queryForObject("select p.proname from pg_proc p join pg_namespace n on n.oid = p.pronamespace"
				+ " where n.nspname = 'public' and p.prorettype = 'trigger'::regtype order by p.proname limit 1", String.class);
		String original = jdbc.queryForObject("select prosrc from pg_proc where proname = ?", String.class, function);
		BackupFiles.Entry swapped = foreignBackup("bk_swapped", this.dir, "create or replace function " + function
				+ "() returns trigger language plpgsql as 'begin /* bk-swapped-body */ return new; end'");

		service.restore(swapped.name(), swapped.name(), "bk-operator");

		assertThat(jdbc.queryForObject("select prosrc from pg_proc where proname = ?", String.class, function))
			.isEqualTo(original).doesNotContain("bk-swapped-body");
		// 데이터베이스에 걸어 둔 설정도 따라오지 않는다.
		assertThat(jdbc.queryForObject("select count(*) from pg_db_role_setting s join pg_database d on d.oid = s.setdatabase"
				+ " where d.datname = current_database()", Integer.class)).isZero();
		// 복원한 자료는 그 백업의 것이다: 그 백업을 뜰 때 남긴 줄이 있다.
		assertThat(new AuditLog(pool).after(0)).anyMatch(row -> "backup".equals(row.action()) && "bk-someone".equals(row.actor()));
		// 복원한 뒤에도 감사 기록에 새 줄이 들어간다 (번호가 있던 것과 겹치지 않는다).
		addUser("bk-after-swapped");
		assertThat(new AuditLog(pool).verify().intact()).isTrue();
	}

	@Test
	void 앞의_복원이_남긴_넣어_본_데이터베이스가_틀로_표시되어_있어도_다음_복원이_된다() throws Exception {
		// 손댄 백업은 넣어 본 데이터베이스를 "틀로 쓰는 데이터베이스"로 바꿔 지워지지 않게 할 수 있다. 그런 것이 남아 있는 꼴을
		// 만들어 둔다: 다음 복원은 그것을 풀어 지우고 진행한다.
		BackupService service = service(null);
		BackupFiles.Entry made = service.backup("bk-operator");
		String staged = postgres.getDatabaseName() + "_restore";
		jdbc.execute("create database " + staged);
		jdbc.execute("alter database " + staged + " with is_template true");

		service.restore(made.name(), made.name(), "bk-operator");

		assertThat(jdbc.queryForList("select datname from pg_database where datname = ?", String.class, staged)).isEmpty();
	}

	@Test
	void 달라진_기본값이나_뷰가_든_백업도_복원하지_않는다() throws Exception {
		BackupService service = service(null);
		int now = users();
		Path views = Files.createDirectory(this.dir.resolve("views"));
		BackupFiles.Entry withView = foreignBackup("bk_view", views, "create view bk_everything as select * from app_user");
		Path defaults = Files.createDirectory(this.dir.resolve("defaults"));
		// 기본값의 식은 줄을 넣는 계정의 권한으로 계산된다: 서버의 파일을 읽는 함수를 심을 수 있다.
		BackupFiles.Entry withDefault = foreignBackup("bk_default", defaults,
				"alter table audit_log alter column detail set default pg_read_file('/etc/hostname')");
		for (Path from : List.of(views, defaults)) {
			try (var files = Files.list(from)) {
				for (Path file : (Iterable<Path>) files::iterator) {
					Files.copy(file, this.dir.resolve(from.getFileName() + "-" + file.getFileName()));
				}
			}
		}

		for (String name : List.of("views-" + withView.name(), "defaults-" + withDefault.name())) {
			assertThatThrownBy(() -> service.restore(name, name, "bk-operator")).as(name)
				.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.getMessage()).contains("구조가 이 제품의 것과 다릅니다"));
		}
		assertThat(users()).isEqualTo(now);
	}

	@Test
	void 백업_안의_문장은_권한_낮은_계정으로_실행된다() throws Exception {
		BackupService service = service(null);
		int now = users();
		// 최고 권한이 있어야 만들 수 있는 것 (이벤트 트리거)이 든 백업: 넣는 계정에 그 권한이 없어 넣다가 멈춘다.
		BackupFiles.Entry privileged = foreignBackup("bk_privileged", this.dir,
				"create function bk_event_fn() returns event_trigger language plpgsql as 'begin end'",
				"create event trigger bk_event_trg on ddl_command_start execute function bk_event_fn()");
		long mark = new AuditLog(pool).lastId();

		assertThatThrownBy(() -> service.restore(privileged.name(), privileged.name(), "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("RESTORE_FAILED"));

		assertThat(users()).isEqualTo(now);
		assertThat(new AuditLog(pool).after(mark).stream().filter(row -> "restore".equals(row.action())).map(AuditRecord::detail).toList())
			.contains("reason=restoreFailed");
		// 그 이벤트 트리거는 이 서버 어디에도 생기지 않았다.
		assertThat(jdbc.queryForObject("select count(*) from pg_event_trigger", Integer.class)).isZero();
	}

	@Test
	void 폴더를_정하지_않았으면_아무것도_하지_않고_그렇다고_알린다() {
		BackupService off = new BackupService(pool, null, new BackupFiles(Optional.empty()), null, new AuditLog(pool), CLOCK,
				ZoneId.of("UTC"), "x", 1, null);
		assertThat(off.enabled()).isFalse();
		assertThat(off.list()).isEmpty();
		assertThatThrownBy(() -> off.backup("bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("BACKUP_NOT_CONFIGURED"));
		assertThatThrownBy(() -> off.restore("a.dump", "a.dump", "bk-operator"))
			.isInstanceOfSatisfying(BackupService.Refused.class, e -> assertThat(e.code()).isEqualTo("BACKUP_NOT_CONFIGURED"));
	}

	@Test
	void 데이터베이스의_주소는_PostgreSQL_의_꼴만_읽는다() {
		BackupService.Address address = BackupService.Address.of("jdbc:postgresql://db:5432/tabnit", "tabnit", "지어낸-비밀번호");
		assertThat(address.host()).isEqualTo("db");
		assertThat(address.port()).isEqualTo(5432);
		assertThat(address.database()).isEqualTo("tabnit");
		assertThat(address.toString()).doesNotContain("지어낸-비밀번호");
		assertThat(BackupService.Address.of("jdbc:postgresql://db/tabnit", "u", null).port()).isEqualTo(5432);
		for (String bad : List.of("", "jdbc:oracle:thin:@//db:1521/x", "jdbc:postgresql://db:5432/", "jdbc:postgresql://a,b/tabnit")) {
			assertThatThrownBy(() -> BackupService.Address.of(bad, "u", "p")).as(bad).isInstanceOf(IllegalStateException.class);
		}
	}
}
