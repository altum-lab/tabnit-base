package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.AuditChainCheck;
import com.altumlab.tabnit.common.AuditEntry;
import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * 화면에서 하는 백업과 복원 (카드 E-36, D2 AD-564). 설치 스크립트의 백업과 복원 (카드 E-13, D2 AD-434, AD-435)과 같은 파일을
 * 쓰고 같은 것을 확인한다: 어느 쪽으로 뜬 것이든 어느 쪽으로든 복원한다.
 *
 * <p><b>백업</b>은 앱이 켜진 채로 뜬다. 한 시점을 쥔 트랜잭션에서 표마다의 행의 수를 세고, 같은 시점을 pg_dump 에 넘겨 뜬다:
 * 센 수와 뜬 파일이 어긋나지 않는다 (스크립트는 그러려고 앱을 내린다).
 *
 * <p><b>복원</b>은 따로 만든 데이터베이스에 넣어 표마다의 행의 수가 백업할 때와 같은지, 지켜지지 않은 제약이 없는지, 이 버전의
 * 앱이 그것으로 뜨는지 (스키마 변경 파일을 적용한다)를 본 뒤에만 이름을 바꿔 끼운다. 하나라도 틀리면 쓰던 데이터는 그대로다.
 * <b>백업 파일을 믿지 않는다</b>: 권한 낮은 임시 계정으로 넣어 보고, 거기에서 표의 자료만 꺼내 스키마 변경 파일만으로 만든
 * 깨끗한 데이터베이스에 옮겨 담아 그것을 끼운다. 백업 안의 함수, 트리거, 설정 따위는 들어오지 못한다.
 * 쓰던 데이터베이스는 이름을 바꿔 하나 남겨 둔다 (다음 복원이 지운다). 끼운 뒤에는 앱이 다시 뜬다: 로그인이 모두 끊긴다.
 *
 * <p>한 번에 하나만 한다 (백업, 복원, 올리기). 현재 시각은 받은 시계에서 읽는다.
 */
class BackupService {

	private static final Logger log = LoggerFactory.getLogger(BackupService.class);

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss");

	private static final Pattern JDBC_URL = Pattern.compile("jdbc:postgresql://([A-Za-z0-9.-]+)(?::([0-9]{1,5}))?/([A-Za-z_][A-Za-z0-9_]{0,39})(\\?.*)?");

	/** 올리다 만 곁의 파일의 꼬리. 백업 파일이 마저 오면 제 이름을 얻는다. */
	private static final String PENDING_SUFFIX = ".upload";

	/**
	 * 앱의 데이터베이스가 있는 곳.
	 *
	 * @param password 비밀번호. 없으면 null
	 */
	record Address(String host, int port, String database, String username, String password) {

		/**
		 * @throws IllegalStateException 주소의 꼴을 읽지 못했을 때 (PostgreSQL 의 주소 하나만 받는다)
		 */
		static Address of(String jdbcUrl, String username, String password) {
			Matcher matcher = JDBC_URL.matcher(jdbcUrl == null ? "" : jdbcUrl);
			if (!matcher.matches()) {
				// 이름은 40자까지만 받는다: 넣어 볼 것과 남겨 둘 것의 이름을 덧붙여 짓는데, 데이터베이스는 이름을 63바이트에서
				// 자른다. 길면 덧붙인 이름이 서로, 또는 쓰던 것과 겹친다.
				throw new IllegalStateException("데이터베이스의 주소를 읽지 못했습니다. 화면의 백업은 jdbc:postgresql://호스트:포트/이름 의 꼴만"
						+ " 받습니다 (이름은 영어 글자, 숫자, 밑줄로 된 40자 이내). 설치 설정의 데이터베이스의 주소를 확인하세요.");
			}
			return new Address(matcher.group(1), matcher.group(2) == null ? 5432 : Integer.parseInt(matcher.group(2)),
					matcher.group(3), username, password);
		}

		String url(String database) {
			return "jdbc:postgresql://" + this.host + ":" + this.port + "/" + database;
		}

		@Override
		public String toString() {
			// 비밀번호를 글자로 옮기지 않는다.
			return "Address[" + this.host + ":" + this.port + "/" + this.database + "]";
		}
	}

	/** 하지 않았다. 사용자에게 알릴 코드와 문구. */
	static final class Refused extends RuntimeException {

		private static final long serialVersionUID = 1L;

		private final String code;

		private final String field;

		Refused(String code, String field, String message) {
			super(message);
			this.code = code;
			this.field = field;
		}

		String code() {
			return this.code;
		}

		String field() {
			return this.field;
		}
	}

	/**
	 * 복원한 결과.
	 *
	 * @param restarting 앱이 곧 다시 뜨는가
	 */
	record Restored(String name, int tables, long rows, boolean restarting, OriginalsOutcome originals) {
	}

	/**
	 * 복원하며 문서의 원문을 어떻게 했는가 (D2 AD-615).
	 *
	 * @param code RESTORED (곁의 묶음을 풀었다), NONE (묶음이 없고 데이터에도 문서의 원문이 적혀 있지 않다), NOT_IN_BACKUP (데이터에는
	 *        문서의 원문이 적혀 있는데 곁에 묶음이 없다), DOCUMENTS_DISABLED (곁에 묶음이 있는데 이 설치는 문서 통합을 켜지 않아
	 *        풀지 않았다)
	 * @param extracted 새로 푼 원문의 수
	 * @param present 이미 있어 건드리지 않은 원문의 수
	 * @param recorded 복원한 데이터에 적힌 문서의 개정의 수 (원문이 있어야 하는 것)
	 */
	record OriginalsOutcome(String code, int extracted, int present, long recorded) {
	}

	/** 문서의 원문을 둔 곳 (문서 통합을 켠 설치에서만 있다). 있으면 백업의 곁에 원문의 묶음을 만들고 복원할 때 푼다. */
	private volatile com.altumlab.tabnit.document.VolumeOriginalStore originals;

	/** 그 백업의 곁의 원문의 묶음. 없으면 비어 있다. */
	java.util.Optional<BackupFiles.Originals> originalsOf(String name) {
		return this.files.originals(name);
	}

	/** 이 설치가 백업의 곁에 원문의 묶음을 만드는가 (문서 통합을 켰는가). */
	boolean bundlesOriginals() {
		return this.originals != null;
	}

	/** 문서의 원문을 둔 곳을 알린다 (문서 통합을 켠 설치). */
	void originals(com.altumlab.tabnit.document.VolumeOriginalStore store) {
		this.originals = store;
	}

	private final DataSource dataSource;

	private final Address address;

	private final BackupFiles files;

	private final PgTools tools;

	private final AuditLog audit;

	private final Clock clock;

	private final ZoneId zone;

	private final String version;

	private final long maxUploadBytes;

	/** 복원한 뒤에 할 일 (앱을 다시 띄운다). 없으면 null. */
	private final Runnable afterRestore;

	private final ReentrantLock busy = new ReentrantLock();

	/** 넣어 본 데이터베이스에 임시 계정으로 붙은 연결의 문장 하나의 시간의 한도. 넣는 도구의 한도와 같다. */
	private static final Duration STAGED_STATEMENT_LIMIT = Duration.ofMinutes(30);

	private final AtomicBoolean restoring = new AtomicBoolean();

	/** 돌고 있는 요청과 예약 수집. 복원은 끼우기 전에 이것들이 끝나기를 기다린다 (D2 AD-589). */
	private final ApiActivity activity = new ApiActivity();

	/** 복원이 돌고 있는 일을 기다리는 한도. 넘으면 복원하지 않는다. */
	private Duration drainLimit = Duration.ofSeconds(60);

	ApiActivity activity() {
		return this.activity;
	}

	/** 기다리는 한도를 바꾼다 (설치 설정 tabnit.backups.restore-drain-limit, 시험). */
	void drainLimit(Duration limit) {
		this.drainLimit = Objects.requireNonNull(limit);
	}

	BackupService(DataSource dataSource, Address address, BackupFiles files, PgTools tools, AuditLog audit, Clock clock, ZoneId zone,
			String version, long maxUploadBytes, Runnable afterRestore) {
		this.dataSource = Objects.requireNonNull(dataSource);
		this.address = address;
		this.files = Objects.requireNonNull(files);
		this.tools = tools;
		this.audit = Objects.requireNonNull(audit);
		this.clock = Objects.requireNonNull(clock);
		this.zone = Objects.requireNonNull(zone);
		this.version = version == null || version.isBlank() ? "unknown" : version.strip();
		this.maxUploadBytes = maxUploadBytes;
		this.afterRestore = afterRestore;
	}

	/** 화면의 백업을 쓸 수 있는가: 폴더를 정했고 데이터베이스의 주소를 읽었다. */
	boolean enabled() {
		return this.files.configured() && this.address != null && this.tools != null;
	}

	/** 복원하는 중인가. 그 동안 다른 요청은 받지 않는다. */
	boolean restoring() {
		return this.restoring.get();
	}

	List<BackupFiles.Entry> list() {
		return this.files.list();
	}

	BackupFiles files() {
		return this.files;
	}

	// ── 백업 ───────────────────────────────────────────────────────────────────

	/**
	 * 지금 백업한다. 앱이 켜진 채로 뜬다.
	 *
	 * @param actor 누가 하는가
	 * @return 뜬 백업
	 * @throws Refused BACKUP_NOT_CONFIGURED, BACKUP_BUSY, BACKUP_FAILED
	 */
	BackupFiles.Entry backup(String actor) {
		requireEnabled();
		return oneAtATime(() -> {
			String name = freeName();
			String target = "file=" + name;
			// 시작의 줄은 뜨기 전에 남긴다: 그 줄은 백업 파일에 담긴다.
			long started = record(this.audit, actor, "backup", target, AuditOutcome.STARTED, null, null);
			Path file = this.files.path(name);
			Path summaryFile = this.files.summaryPath(name);
			Path partial = sibling(file, BackupFiles.PARTIAL_SUFFIX);
			Path partialSummary = sibling(summaryFile, BackupFiles.PARTIAL_SUFFIX);
			// 문서 통합을 켠 설치: 원문의 묶음과 그 요약을 곁에 함께 만든다 (넷이 한 벌이다. 설치 스크립트와 같다).
			com.altumlab.tabnit.document.VolumeOriginalStore store = this.originals;
			Path bundle = this.files.originalsPath(name);
			Path bundleSummary = this.files.originalsSummaryPath(name);
			Path partialBundle = sibling(bundle, BackupFiles.PARTIAL_SUFFIX);
			Path partialBundleSummary = sibling(bundleSummary, BackupFiles.PARTIAL_SUFFIX);
			try {
				Files.createDirectories(file.getParent());
				TreeMap<String, Long> counts;
				// 한 시점을 쥔다: 센 수와 뜬 파일이 같은 시점의 것이다.
				try (Connection snapshot = open(this.address.database())) {
					snapshot.setAutoCommit(false);
					String snapshotId;
					try (Statement statement = snapshot.createStatement()) {
						statement.execute("set transaction isolation level repeatable read read only");
						try (ResultSet exported = statement.executeQuery("select pg_export_snapshot()")) {
							exported.next();
							snapshotId = exported.getString(1);
						}
					}
					counts = counts(snapshot);
					this.tools.dump(this.address.database(), snapshotId, partial);
					snapshot.rollback();
				}
				if (!Files.isRegularFile(partial) || Files.size(partial) == 0) {
					throw new PgTools.Failure("뜬 파일이 비어 있습니다");
				}
				// 뜬 파일을 한 번 읽어 본다: 잘린 파일을 백업으로 남기지 않는다.
				this.tools.check(partial);
				protect(partial);
				BackupFiles.Summary summary = new BackupFiles.Summary(this.version, BackupFiles.sha256(partial), counts);
				Files.writeString(partialSummary, summary.format(), StandardCharsets.UTF_8);
				protect(partialSummary);
				String originalsDetail = "";
				if (store != null) {
					// 데이터를 뜬 뒤에 묶는다: 원문은 지워지지 않고 쌓이기만 하므로, 뜬 데이터에 적힌 원문은 모두 묶음에 들어 있다
					// (그 사이에 올라온 원문이 더 들어 있을 수 있다: 해가 없다).
					int bundled;
					try (java.io.OutputStream out = new java.io.BufferedOutputStream(Files.newOutputStream(partialBundle))) {
						bundled = store.archiveTo(out);
					}
					protect(partialBundle);
					// 묶은 것을 한 번 읽어 본다: 수가 같아야 한다.
					try (java.io.InputStream in = new java.io.BufferedInputStream(Files.newInputStream(partialBundle))) {
						if (com.altumlab.tabnit.document.OriginalsArchive.check(in).originals() != bundled) {
							throw new IOException("묶은 원문의 수가 다릅니다");
						}
					}
					Files.writeString(partialBundleSummary, BackupFiles.Originals.format(bundled, BackupFiles.sha256(partialBundle)),
							StandardCharsets.UTF_8);
					protect(partialBundleSummary);
					Files.move(partialBundleSummary, bundleSummary, StandardCopyOption.ATOMIC_MOVE);
					Files.move(partialBundle, bundle, StandardCopyOption.ATOMIC_MOVE);
					originalsDetail = "; originals=" + bundled;
				}
				// 다 된 뒤에 이름을 준다: 곁의 파일이 없는 백업이 남지 않게 곁의 파일을 먼저 옮긴다.
				Files.move(partialSummary, summaryFile, StandardCopyOption.ATOMIC_MOVE);
				Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE);
				try {
					record(this.audit, actor, "backup", target, AuditOutcome.SUCCESS,
							"tables=" + summary.tables() + "; rows=" + summary.rows() + "; sha256=" + summary.sha256() + originalsDetail,
							started);
				}
				catch (RuntimeException e) {
					// 성공의 줄을 남기지 못했다: 뜬 파일을 남기지 않는다 (아래의 답 "아무것도 남기지 않았습니다"와 맞춘다).
					remove(file, summaryFile, bundle, bundleSummary);
					throw e;
				}
				return this.files.find(name).orElseThrow(() -> new IllegalStateException("방금 뜬 백업을 읽지 못했습니다"));
			}
			catch (PgTools.Failure | SQLException | IOException | RuntimeException e) {
				log.error("백업 {} 을(를) 뜨지 못했습니다.", name, e);
				remove(partial, partialSummary, partialBundle, partialBundleSummary);
				// 곁의 파일만 옮겨지고 끝난 것도 지운다.
				if (!Files.exists(file)) {
					remove(summaryFile, bundle, bundleSummary);
				}
				recordFailure(this.audit, actor, "backup", target, "dumpFailed", started);
				throw new Refused("BACKUP_FAILED", null, "백업하지 못했습니다. 아무것도 남기지 않았습니다. 서버의 디스크의 빈 곳과 데이터베이스의"
						+ " 상태를 확인한 뒤 다시 시도하세요. 까닭은 서버의 기록 (bash install.sh logs)에 있습니다.");
			}
		});
	}

	// ── 올리기 ─────────────────────────────────────────────────────────────────

	/**
	 * 다른 곳에서 뜬 백업을 올리는 첫 걸음: 곁의 파일 (.summary)의 글을 받아 둔다. 백업 파일이 마저 와야 목록에 보인다.
	 *
	 * @throws Refused BACKUP_NOT_CONFIGURED, BACKUP_BUSY, INVALID_BACKUP_NAME, BACKUP_EXISTS, INVALID_BACKUP_SUMMARY
	 */
	void acceptSummary(String name, String summaryText) {
		requireEnabled();
		requireName(name);
		if (summaryText == null || summaryText.length() > 1024 * 1024) {
			throw invalidSummary();
		}
		try {
			BackupFiles.Summary.parse(summaryText);
		}
		catch (BackupFiles.InvalidSummaryException e) {
			throw invalidSummary();
		}
		oneAtATime(() -> {
			requireAbsent(name);
			try {
				Path pending = sibling(this.files.summaryPath(name), PENDING_SUFFIX);
				Files.createDirectories(pending.getParent());
				// 새 파일로만 쓴다 (앞서 올리다 만 것이나 링크가 있으면 지우고 새로 만든다).
				Files.deleteIfExists(pending);
				Files.writeString(pending, summaryText, StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE_NEW,
						java.nio.file.StandardOpenOption.WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS);
				protect(pending);
			}
			catch (IOException e) {
				log.error("올린 백업 {} 의 곁의 파일을 받아 두지 못했습니다.", name, e);
				throw new Refused("BACKUP_FAILED", null, "올린 것을 받아 두지 못했습니다. 서버의 디스크의 빈 곳을 확인한 뒤 다시 올리세요.");
			}
			return null;
		});
	}

	/**
	 * 올리는 둘째 걸음: 백업 파일의 내용을 받는다. 앞에 받아 둔 곁의 파일의 지문과 같고 도구가 읽을 수 있는 파일일 때만 목록에
	 * 넣는다. 틀리면 받은 것을 모두 지운다.
	 *
	 * @throws Refused BACKUP_NOT_CONFIGURED, BACKUP_BUSY, INVALID_BACKUP_NAME, BACKUP_EXISTS, BACKUP_SUMMARY_MISSING,
	 *         BACKUP_TOO_LARGE, BACKUP_FILE_MISMATCH, BACKUP_FILE_UNREADABLE
	 */
	BackupFiles.Entry acceptDump(String name, InputStream body, String actor) {
		requireEnabled();
		requireName(name);
		return oneAtATime(() -> {
			requireAbsent(name);
			Path file = this.files.path(name);
			Path summaryFile = this.files.summaryPath(name);
			Path pending = sibling(summaryFile, PENDING_SUFFIX);
			Path partial = sibling(file, BackupFiles.PARTIAL_SUFFIX);
			if (!Files.isRegularFile(pending)) {
				throw new Refused("BACKUP_SUMMARY_MISSING", "name", "이 이름으로 받아 둔 .summary 가 없습니다. 백업 파일과 그 곁의 .summary 를"
						+ " 함께 골라 다시 올리세요.");
			}
			Refused refused = null;
			try {
				BackupFiles.Summary summary = BackupFiles.Summary.parse(Files.readString(pending, StandardCharsets.UTF_8));
				MessageDigest digest = MessageDigest.getInstance("SHA-256");
				long received = 0;
				// 새 파일로만 쓴다: 그 자리에 무엇이 있으면 (다른 곳을 가리키는 링크일 수 있다) 지우고 새로 만든다.
				Files.deleteIfExists(partial);
				try (OutputStream out = new DigestOutputStream(Files.newOutputStream(partial, java.nio.file.StandardOpenOption.CREATE_NEW,
						java.nio.file.StandardOpenOption.WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS), digest)) {
					byte[] buffer = new byte[1 << 16];
					for (int read = body.read(buffer); read >= 0; read = body.read(buffer)) {
						received += read;
						if (received > this.maxUploadBytes) {
							refused = new Refused("BACKUP_TOO_LARGE", null, "백업 파일이 화면으로 올릴 수 있는 크기의 한도 ("
									+ this.maxUploadBytes / (1024 * 1024) + "MB)를 넘습니다. 서버를 운영하는 사람이 서버의 backups 폴더에"
									+ " 백업 파일과 .summary 를 직접 복사해 두면 목록에 보입니다.");
							break;
						}
						out.write(buffer, 0, read);
					}
				}
				if (refused == null && !HexFormat.of().formatHex(digest.digest()).equals(summary.sha256())) {
					refused = new Refused("BACKUP_FILE_MISMATCH", null, "올린 백업 파일이 .summary 에 적힌 지문과 다릅니다 (다른 파일이거나"
							+ " 옮기다 상했습니다). 받지 않았습니다. 한 벌인 두 파일을 다시 골라 올리세요.");
				}
				if (refused == null) {
					try {
						this.tools.check(partial);
					}
					catch (PgTools.Failure e) {
						refused = new Refused("BACKUP_FILE_UNREADABLE", null, "올린 파일을 백업 파일로 읽지 못했습니다. 받지 않았습니다."
								+ " bash install.sh backup 이나 이 화면의 백업으로 뜬 .dump 파일을 올리세요.");
					}
				}
				if (refused == null) {
					protect(partial);
					Files.move(pending, summaryFile, StandardCopyOption.ATOMIC_MOVE);
					Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE);
					try {
						record(this.audit, actor, "uploadBackup", "file=" + name, AuditOutcome.SUCCESS,
								"tables=" + summary.tables() + "; rows=" + summary.rows() + "; sha256=" + summary.sha256(), null);
					}
					catch (RuntimeException e) {
						// 감사 기록에 남기지 못한 올리기는 받지 않는다: 기록 없는 백업 파일이 목록에 남지 않는다.
						remove(file, summaryFile);
						throw e;
					}
					return this.files.find(name).orElseThrow(() -> new IllegalStateException("방금 올린 백업을 읽지 못했습니다"));
				}
			}
			catch (BackupFiles.InvalidSummaryException e) {
				refused = invalidSummary();
			}
			catch (IOException | NoSuchAlgorithmException e) {
				log.error("올린 백업 {} 을(를) 받지 못했습니다.", name, e);
				refused = new Refused("BACKUP_FAILED", null, "올린 것을 받지 못했습니다. 서버의 디스크의 빈 곳을 확인한 뒤 다시 올리세요.");
			}
			remove(partial, pending);
			// 받지 않은 올리기도 감사 기록에 남긴다 (D2 AD-589): 지문이 다른 것, 읽지 못하는 것, 한도를 넘은 것.
			recordFailure(this.audit, actor, "uploadBackup", "file=" + name, refused.code(), null);
			throw refused;
		});
	}

	// ── 복원 ───────────────────────────────────────────────────────────────────

	/**
	 * 그 백업으로 복원한다. 쓰던 자료가 모두 백업할 때의 것으로 바뀐다.
	 *
	 * @param confirmName 확인으로 입력한 파일의 이름. name 과 글자 그대로 같아야 한다
	 * @throws Refused BACKUP_NOT_CONFIGURED, BACKUP_BUSY, INVALID_BACKUP_NAME, BACKUP_NOT_FOUND, RESTORE_NOT_CONFIRMED,
	 *         BACKUP_NOT_RESTORABLE, RESTORE_FAILED (쓰던 데이터는 그대로다)
	 */
	Restored restore(String name, String confirmName, String actor) {
		requireEnabled();
		requireName(name);
		// 거부한 복원도 감사 기록에 남긴다 (D2 AD-589): 누가 무엇을 복원하려 했는지 되짚을 수 있다.
		if (!name.equals(confirmName)) {
			recordFailure(this.audit, actor, "restore", "file=" + name, "RESTORE_NOT_CONFIRMED", null);
			throw new Refused("RESTORE_NOT_CONFIRMED", "confirmName", "확인으로 입력한 이름이 복원할 백업 파일의 이름과 다릅니다. 복원하지"
					+ " 않았습니다. 파일의 이름을 그대로 입력하세요.");
		}
		return oneAtATime(() -> {
			BackupFiles.Entry entry = this.files.find(name).orElse(null);
			if (entry == null) {
				recordFailure(this.audit, actor, "restore", "file=" + name, "BACKUP_NOT_FOUND", null);
				throw new Refused("BACKUP_NOT_FOUND", "name", "그런 백업 파일이 없습니다. 목록을 새로 고쳐 확인하세요.");
			}
			if (entry.summary() == null) {
				recordFailure(this.audit, actor, "restore", "file=" + name, "BACKUP_NOT_RESTORABLE", null);
				throw new Refused("BACKUP_NOT_RESTORABLE", "name", "이 백업은 복원할 수 없습니다: 곁의 .summary 파일이 없거나 꼴이 틀렸습니다."
						+ " 백업할 때 함께 만든 파일을 같은 폴더에 두세요.");
			}
			BackupFiles.Summary summary = entry.summary();
			Path file = this.files.path(name);
			String target = "file=" + name;
			// 곁의 원문의 묶음: 묶음과 요약은 한 벌이다. 하나만 있거나 요약을 읽지 못하면 복원하지 않는다 (설치 스크립트와 같다).
			BackupFiles.Originals bundle = this.files.originals(name).orElse(null);
			if (bundle != null && bundle.problem() != null) {
				recordFailure(this.audit, actor, "restore", target, "BACKUP_NOT_RESTORABLE", null);
				throw new Refused("BACKUP_NOT_RESTORABLE", "name", "이 백업은 복원할 수 없습니다: 곁의 문서의 원문의 묶음 (.originals.tar)과"
						+ " 그 요약 (.originals.summary)이 한 벌이 아니거나 요약의 꼴이 틀렸습니다. 백업할 때 함께 만든 파일을 같은 폴더에"
						+ " 두세요.");
			}
			OriginalsOutcome[] restoredOriginals = { null };
			this.restoring.set(true);
			// 새 요청과 예약 수집을 받지 않고, 이미 돌고 있는 것이 끝나기를 기다린다: 끼우는 사이에 쓴 것은 말없이 사라진다.
			// 남아도 되는 하나는 이 복원의 요청 자신이다. 한도 안에 끝나지 않으면 복원하지 않는다.
			this.activity.pause();
			if (!this.activity.awaitAtMost(1, this.drainLimit)) {
				this.activity.resume();
				this.restoring.set(false);
				recordFailure(this.audit, actor, "restore", target, "RESTORE_BUSY", null);
				throw new Refused("RESTORE_BUSY", null, "돌고 있는 다른 일 (판 올리기, Pack 의 적재, 예약한 수집)이 " + this.drainLimit.toSeconds()
						+ "초 안에 끝나지 않아 복원하지 않았습니다. 지금의 데이터는 그대로입니다. 그 일이 끝난 뒤에 다시 시도하세요.");
			}
			// 끼운 뒤 앱이 다시 뜨는 설치에서는 뜰 때까지 다른 요청을 받지 않는다: 그때는 풀지 않는다.
			boolean keepRefusing = false;
			String current = this.address.database();
			String staged = current + "_restore";
			String kept = current + "_before_restore";
			String reference = current + "_reference";
			// 넣어 보는 일만 하는 권한 낮은 임시 계정 (D2 AD-564 의 (자)). 복원마다 새로 만들고 비밀번호도 새로 짓는다.
			String loader = current + "_restore_loader";
			String loaderPassword = randomSecret();
			try {
				String reason = "restoreFailed";
				try {
					if (!BackupFiles.sha256(file).equals(summary.sha256())) {
						throw new Stop("restoreFailed", "백업 파일이 상했습니다 (.summary 에 적힌 지문과 다릅니다).");
					}
					if (bundle != null) {
						// 묶음의 지문과 꼴을 본다: 상했거나 풀어서는 안 되는 것 (링크 따위)이 들어 있으면 아무것도 바꾸지 않는다.
						Path bundleFile = this.files.originalsPath(name);
						if (!BackupFiles.sha256(bundleFile).equals(bundle.sha256())) {
							throw new Stop("originalsInvalid", "원문의 묶음이 상했습니다 (.originals.summary 에 적힌 지문과 다릅니다).");
						}
						try (java.io.InputStream in = new java.io.BufferedInputStream(Files.newInputStream(bundleFile))) {
							// 요약의 수는 묶음에 든 보통 파일 모두의 수다 (설치 스크립트는 원문의 꼴이 아닌 파일도 센다).
							if (com.altumlab.tabnit.document.OriginalsArchive.check(in).files() != bundle.files()) {
								throw new Stop("originalsInvalid", "원문의 묶음에 든 원문의 수가 요약에 적힌 것과 다릅니다.");
							}
						}
						catch (IOException e) {
							log.error("백업 {} 의 원문의 묶음을 읽지 못했습니다.", name, e);
							throw new Stop("originalsInvalid", "원문의 묶음을 읽지 못했습니다 (꼴이 틀렸거나 풀 수 없는 것이 들어 있습니다).");
						}
					}
					try (Connection maintenance = open("postgres"); Statement sql = maintenance.createStatement()) {
						dropDatabase(sql, staged);
						dropDatabase(sql, reference);
						dropLoader(sql, loader);
						// 백업 파일 안의 SQL 은 이 계정의 권한으로 실행된다: 서버의 명령을 부르거나 서버의 파일을 읽고 쓸 수 없고,
						// 다른 데이터베이스의 것에 손대지 못한다. 넣어 볼 데이터베이스만 이 계정의 것이다.
						sql.execute("create role " + quoted(loader) + " login nosuperuser nocreatedb nocreaterole noinherit noreplication"
								+ " nobypassrls password '" + loaderPassword + "'");
						sql.execute("create database " + quoted(staged) + " owner " + quoted(loader));
					}
					// 제품이 쓰는 확장 (pgvector)은 권한 낮은 계정이 켜지 못한다: 아무것도 넣기 전의 빈 데이터베이스에 앱의
					// 계정으로 먼저 켜 둔다 (D2 AD-612). 백업 안의 "없으면 켠다"는 문장과 스키마 변경 파일의 같은 문장은 이미 있어
					// 지나간다. 켜는 것은 지금 쓰는 데이터베이스에 켜져 있는 것뿐이다: 백업이 고르지 못한다.
					List<String> extensions = new ArrayList<>();
					try (Connection now = open(current); Statement sql = now.createStatement();
							ResultSet found = sql.executeQuery("select extname from pg_catalog.pg_extension where extname <> 'plpgsql'"
									+ " order by extname collate \"C\"")) {
						while (found.next()) {
							extensions.add(found.getString(1));
						}
					}
					if (!extensions.isEmpty()) {
						try (Connection empty = open(staged); Statement sql = empty.createStatement()) {
							for (String extension : extensions) {
								sql.execute("create extension if not exists " + quoted(extension));
							}
						}
					}
					this.tools.restore(staged, file, loader, loaderPassword);
					// 여기까지는 넣은 것에 최고 권한으로 손대지 않는다: 확인도 그 계정으로 한다 (넣은 것에 심어 둔 것이 있어도
					// 그 계정의 권한으로만 돈다).
					try (Connection restored = open(staged, loader, loaderPassword)) {
						// 넣은 것을 확인한다: 표마다의 행의 수, 지켜지는지 확인되지 않은 제약.
						if (!counts(restored).equals(summary.counts())) {
							reason = "countMismatch";
							throw new Stop("countMismatch", "넣은 것이 백업할 때와 다릅니다 (표마다의 행의 수).");
						}
						try (Statement sql = restored.createStatement();
								ResultSet unchecked = sql.executeQuery("select count(*) from pg_constraint where not convalidated")) {
							unchecked.next();
							if (unchecked.getLong(1) != 0) {
								reason = "constraintNotValidated";
								throw new Stop("constraintNotValidated", "넣은 것에 지켜지는지 확인되지 않은 제약이 있습니다.");
							}
						}
					}
					// 이 버전의 앱이 넣은 것으로 뜨는지 본다 (스키마 변경 파일을 적용한다). 이것도 그 계정으로 한다.
					reason = "startFailed";
					Flyway.configure()
						.dataSource(this.address.url(staged) + "?options=-c%20statement_timeout%3D" + STAGED_STATEMENT_LIMIT.toMillis(),
								loader, loaderPassword)
						.load()
						.migrate();
					// 넣은 것의 구조가 이 버전의 스키마 변경 파일만으로 만든 데이터베이스의 구조와 같은지 본다. 제품의 것이 아닌
					// 것 (함수, 트리거, 규칙, 뷰, 확장, 다른 스키마, 달라진 기본값이나 제약)이 하나라도 있으면 복원하지 않는다:
					// 그런 것은 끼운 뒤에 앱의 권한 (최고 권한)으로 돌게 된다.
					reason = "schemaMismatch";
					try (Connection maintenance = open("postgres"); Statement sql = maintenance.createStatement()) {
						sql.execute("create database " + quoted(reference) + " owner " + quoted(this.address.username()));
					}
					Flyway.configure()
						.dataSource(this.address.url(reference), this.address.username(), this.address.password())
						.load()
						.migrate();
					List<String> expected;
					List<String> found;
					try (Connection clean = open(reference)) {
						expected = structure(clean);
					}
					// 구조는 목록의 표 (카탈로그)에서 읽는다: 넣은 것의 표를 읽거나 그 안의 것을 부르지 않는다.
					try (Connection restored = open(staged, loader, loaderPassword)) {
						found = structure(restored);
					}
					if (!expected.equals(found)) {
						List<String> extra = new ArrayList<>(found);
						extra.removeAll(expected);
						List<String> missing = new ArrayList<>(expected);
						missing.removeAll(found);
						// 이름은 백업을 만든 사람이 지은 글자다: 기록의 줄을 흩뜨리는 글자 (줄바꿈 따위)를 빼고 적는다.
						log.error("백업 {} 의 구조가 이 버전의 것과 다릅니다. 더 있는 것 {}개 (앞의 몇 개: {}), 없는 것 {}개 (앞의 몇 개: {}).", name,
								extra.size(), plain(extra.subList(0, Math.min(5, extra.size()))), missing.size(),
								plain(missing.subList(0, Math.min(5, missing.size()))));
						throw new Stop("schemaMismatch", "그 백업의 데이터베이스의 구조가 이 제품의 것과 다릅니다 (제품에 없는 함수, 트리거, 규칙,"
								+ " 뷰 따위가 있거나 표의 모양이 다릅니다). 이 제품으로 뜬 백업만 복원합니다.");
					}
					// 넣어 본 데이터베이스는 끼우지 않는다 (D2 AD-564 의 (자)): 거기에서 표의 자료만 꺼내, 스키마 변경 파일만으로 만든
					// 깨끗한 데이터베이스에 옮겨 담는다. 백업 안의 함수, 트리거, 설정, 통계 따위는 어떤 경우에도 들어오지 못한다.
					// 구조를 견주는 것 (위)은 손댄 백업을 알아보는 표시일 뿐이고, 막는 것은 이것이다.
					reason = "restoreFailed";
					try (Connection from = open(staged, loader, loaderPassword); Connection into = open(reference)) {
						copyData(from, into);
					}
					catch (IllegalStateException e) {
						// 어느 표에서 왜 걸렸는지는 기록에 남긴다 (사용자의 문구에는 싣지 않는다).
						log.error("백업 {} 의 자료를 옮겨 담지 못했습니다.", name, e);
						throw new Stop("copyFailed", "그 백업의 자료를 이 제품의 표에 옮겨 담지 못했습니다 (표나 열이 맞지 않습니다).");
					}
					// 이 설치가 감사 기록을 열쇠로 서명하면 (D2 AD-575), 백업 안의 감사 기록이 이 설치의 열쇠로 맞고 마지막 줄이
					// 서명한 줄일 때만 받는다. 백업 안의 줄을 고치고 열쇠 없는 해시를 다시 계산해 넣은 것은 여기서 걸린다:
					// 열쇠는 백업에 들어 있지 않다.
					// 열쇠가 없는 설치는 서명한 줄이 든 백업을 받지 않는다: 그 뒤에 줄을 이을 수 없다.
					reason = "auditCheckFailed";
					AuditChainCheck check;
					try (Connection into = open(reference)) {
						check = this.audit.on(new SingleConnectionDataSource(into, true)).verify();
					}
					Stop refusal = auditRefusal(check, this.audit.signs());
					if (refusal != null) {
						throw refusal;
					}
					reason = "restoreFailed";
					try (Connection maintenance = open("postgres"); Statement sql = maintenance.createStatement()) {
						dropDatabase(sql, staged);
						dropLoader(sql, loader);
					}
					// 문서의 원문: 바꿔 끼우기 전에 푼다. 풀지 못하면 복원하지 않는다 (데이터만 돌아오고 원문이 없는 상태를 만들지
					// 않는다). 푸는 것은 없는 파일을 더할 뿐이다: 그 뒤에 끼우지 못해도 쓰던 것에 해가 없다.
					long recorded;
					try (Connection restored = open(reference); Statement sql = restored.createStatement();
							// 서버의 폴더에 원문을 둔 개정의 수다 (설치 스크립트가 세는 것과 같다).
							ResultSet counted = sql.executeQuery("select count(*) from public.document_revision where store_kind = 'VOLUME'")) {
						counted.next();
						recorded = counted.getLong(1);
					}
					com.altumlab.tabnit.document.VolumeOriginalStore store = this.originals;
					if (bundle == null) {
						restoredOriginals[0] = new OriginalsOutcome(recorded == 0 ? "NONE" : "NOT_IN_BACKUP", 0, 0, recorded);
					}
					else if (store == null) {
						restoredOriginals[0] = new OriginalsOutcome("DOCUMENTS_DISABLED", 0, 0, recorded);
					}
					else {
						reason = "originalsFailed";
						try (java.io.InputStream in = new java.io.BufferedInputStream(Files.newInputStream(this.files.originalsPath(name)))) {
							com.altumlab.tabnit.document.OriginalsArchive.Extracted extracted = store.restoreFrom(in);
							restoredOriginals[0] = new OriginalsOutcome("RESTORED", extracted.extracted(), extracted.present(), recorded);
						}
						catch (IOException e) {
							log.error("백업 {} 의 원문을 풀지 못했습니다.", name, e);
							throw new Stop("originalsFailed", "문서의 원문을 원문 폴더에 풀지 못했습니다: 서버의 디스크의 빈 곳과 원문 폴더의"
									+ " 권한을 확인하세요.");
						}
					}
					reason = "restoreFailed";
					// 복원한 것을 그 안의 감사 기록에 남긴다.
					try (Connection restored = open(reference)) {
						AuditLog inside = this.audit.on(new SingleConnectionDataSource(restored, true));
						long started = record(inside, actor, "restore", target, AuditOutcome.STARTED, null, null);
						OriginalsOutcome outcome = restoredOriginals[0];
						record(inside, actor, "restore", target, AuditOutcome.SUCCESS,
								"tables=" + summary.tables() + "; rows=" + summary.rows() + "; sha256=" + summary.sha256() + "; originals="
										+ outcome.code() + "/" + outcome.extracted() + "/" + outcome.present(),
								started);
					}
					reason = "swapFailed";
					swap(current, reference, kept);
				}
				catch (Stop | PgTools.Failure | SQLException | RuntimeException e) {
					if (e instanceof Refused refused) {
						throw refused;
					}
					String why = e instanceof Stop stop ? stop.reason : reason;
					log.error("백업 {} 으로 복원하지 못했습니다 ({}).", name, why, e);
					dropStaged(staged, reference, loader);
					recordFailure(this.audit, actor, "restore", target, why, null);
					throw new Refused("RESTORE_FAILED", null, "복원하지 않았습니다. 지금의 데이터는 그대로입니다. "
							+ (e instanceof Stop stop ? stop.getMessage() : switch (why) {
								case "startFailed" -> "이 버전의 앱이 그 백업으로 뜨지 않습니다: 이 제품보다 새 버전에서 뜬 백업이면 그 버전에서"
										+ " 복원하세요.";
								case "auditCheckFailed" -> "그 백업의 감사 기록을 검증하지 못했습니다.";
								case "swapFailed" -> "확인한 것으로 바꿔 끼우지 못했습니다: 데이터베이스에 다른 것이 붙어 있지 않은지 확인하세요.";
								default -> "백업을 넣어 보지 못했습니다: 백업 파일과 서버의 디스크의 빈 곳을 확인하세요.";
							}) + " 까닭은 서버의 기록 (bash install.sh logs)에도 있습니다.");
				}
				// 끼웠다. 풀의 연결은 옛 데이터베이스의 것이다: 모두 버리게 한다.
				if (this.dataSource instanceof com.zaxxer.hikari.HikariDataSource pool && pool.getHikariPoolMXBean() != null) {
					pool.getHikariPoolMXBean().softEvictConnections();
				}
				if (this.afterRestore != null) {
					keepRefusing = true;
					this.afterRestore.run();
				}
				return new Restored(name, summary.tables(), summary.rows(), this.afterRestore != null, restoredOriginals[0]);
			}
			finally {
				if (!keepRefusing) {
					this.activity.resume();
					this.restoring.set(false);
				}
			}
		});
	}

	/**
	 * 그 백업의 감사 기록을 받지 않는 까닭. 받으면 null (D2 AD-575).
	 *
	 * <p>열쇠가 없는 설치 (signs 가 false)는 서명한 줄이 든 백업만 받지 않는다 (그 뒤에 줄을 잇지 못한다). 그 밖의 것은
	 * 앞서와 같이 받는다. 아래는 열쇠로 서명하는 설치의 것이다.
	 *
	 * <p>어긋난 줄이 있으면 받지 않는다 (다른 설치의 열쇠로 서명한 것도 여기에 든다). 이어져 있어도 마지막 줄이 서명한 줄이
	 * 아니면 받지 않는다: 서명한 줄을 모두 떼고 열쇠 없는 해시로 다시 이은 것과, 열쇠를 넣기 전에 뜬 백업을 가를 수 없다.
	 */
	static Stop auditRefusal(AuditChainCheck check, boolean signs) {
		if (!signs) {
			return check.brokenReason() == com.altumlab.tabnit.common.AuditChainBreak.KEY_MISSING
					? new Stop("auditKeyMissing", "그 백업의 감사 기록은 열쇠로 서명되어 있는데 이 설치에 감사 기록의 열쇠가 없습니다. 그 백업을"
							+ " 뜬 설치의 .env 를 이 서버로 옮긴 뒤에 복원하세요.")
					: null;
		}
		if (!check.intact()) {
			return new Stop("auditBroken", "그 백업의 감사 기록이 이 설치의 열쇠로 맞지 않습니다 (" + check.brokenId()
					+ "번 줄에서 어긋났습니다). 백업 파일이 고쳐졌거나 다른 설치에서 뜬 백업입니다. 다른 설치의 백업이면 그 설치의"
					+ " .env 를 이 서버로 옮긴 뒤에 복원하세요.");
		}
		if (!check.lastSigned()) {
			return new Stop("auditUnsigned", "그 백업의 감사 기록의 끝이 이 설치의 열쇠로 서명되어 있지 않습니다. 감사 기록의 열쇠를"
					+ " 넣기 전에 뜬 백업이거나 서명한 줄을 뗀 백업입니다. 믿을 수 있는 백업이면 서버에서 bash install.sh restore 로"
					+ " 복원하세요.");
		}
		return null;
	}

	/** 복원을 그만둔다는 표시. 까닭의 코드와 사용자에게 보일 문구. */
	static final class Stop extends Exception {

		private static final long serialVersionUID = 1L;

		private final String reason;

		Stop(String reason, String message) {
			super(message);
			this.reason = reason;
		}
	}

	/** 쓰던 것의 이름을 바꿔 남기고, 확인한 것에 그 이름을 준다. 두 이름을 한 번에 바꾼다. */
	private void swap(String current, String staged, String kept) throws SQLException {
		try (Connection maintenance = open("postgres"); Statement sql = maintenance.createStatement()) {
			sql.execute("drop database if exists " + quoted(kept));
			// 새로 붙지 못하게 막고, 붙어 있는 것을 끊는다. 앱의 풀이 다시 붙는 것도 막힌다.
			sql.execute("alter database " + quoted(current) + " with allow_connections false");
			try {
				sql.execute("select pg_terminate_backend(pid) from pg_stat_activity where datname in ('" + current + "', '" + staged
						+ "') and pid <> pg_backend_pid()");
				maintenance.setAutoCommit(false);
				sql.execute("alter database " + quoted(current) + " rename to " + quoted(kept));
				sql.execute("alter database " + quoted(staged) + " rename to " + quoted(current));
				maintenance.commit();
			}
			catch (SQLException e) {
				try {
					maintenance.rollback();
					maintenance.setAutoCommit(true);
					sql.execute("alter database " + quoted(current) + " with allow_connections true");
				}
				catch (SQLException again) {
					log.error("바꿔 끼우지 못한 뒤, 쓰던 데이터베이스에 다시 붙을 수 있게 되돌리지 못했습니다. 손으로 되돌려야 합니다:"
							+ " alter database {} with allow_connections true", current, again);
				}
				throw e;
			}
		}
	}

	private void dropStaged(String staged, String reference, String loader) {
		try (Connection maintenance = open("postgres"); Statement sql = maintenance.createStatement()) {
			// 붙어 있는 것이 남아 있으면 지우지 못한다: 끊고 지운다.
			sql.execute("select pg_terminate_backend(pid) from pg_stat_activity where datname in ('" + staged + "', '" + reference
					+ "') and pid <> pg_backend_pid()");
			dropDatabase(sql, staged);
			dropDatabase(sql, reference);
			dropLoader(sql, loader);
		}
		catch (SQLException e) {
			log.warn("넣어 본 데이터베이스 {} 나 임시 계정 {} 을(를) 지우지 못했습니다: 다음에 복원할 때 지워집니다.", staged, loader, e);
		}
	}

	/**
	 * 넣어 보거나 견주려고 만든 데이터베이스를 지운다. 넣어 본 것은 그 주인 (임시 계정)이 백업 안의 문장으로 "틀로 쓰는
	 * 데이터베이스"로 바꿔 둘 수 있다: 그러면 지워지지 않아 그 뒤의 복원이 모두 막힌다. 그 표시를 먼저 풀고, 붙어 있는 것이
	 * 있어도 지운다. 없는 데이터베이스면 아무 일도 하지 않는다.
	 */
	private static void dropDatabase(Statement sql, String database) throws SQLException {
		boolean exists;
		try (ResultSet found = sql.executeQuery("select 1 from pg_catalog.pg_database where datname = '" + database + "'")) {
			exists = found.next();
		}
		if (exists) {
			sql.execute("alter database " + quoted(database) + " with is_template false");
			sql.execute("drop database " + quoted(database) + " with (force)");
		}
	}

	/** 임시 계정을 지운다. 그 계정의 것이 남아 있는 데이터베이스는 이미 지웠거나 다른 계정의 것으로 돌린 뒤다. */
	private static void dropLoader(Statement sql, String loader) throws SQLException {
		sql.execute("drop role if exists " + quoted(loader));
	}

	/** 임시 계정의 비밀번호. 복원마다 새로 짓고 어디에도 남기지 않는다. 16진수라 SQL 의 글자에 그대로 넣어도 된다. */
	private static String randomSecret() {
		byte[] bytes = new byte[24];
		new java.security.SecureRandom().nextBytes(bytes);
		return HexFormat.of().formatHex(bytes);
	}

	/**
	 * 데이터베이스의 구조를 줄의 목록으로 적는다: 스키마, 표와 그 밖의 것 (종류와 함께), 열 (형식, 기본값, 만들어지는 식),
	 * 제약의 정의, 색인의 정의, 함수, 트리거, 규칙, 행의 보안 규칙, 확장, 이벤트 트리거, 언어, 형식. 정렬해 준다. 주인과 권한은
	 * 적지 않는다 (넣어 본 것은 임시 계정의 것이다). 목록의 표만 읽는다.
	 */
	private static List<String> structure(Connection connection) throws SQLException {
		String user = "n.nspname !~ '^pg_' and n.nspname <> 'information_schema'";
		List<String> lines = new ArrayList<>();
		// 두 쪽을 같은 길로 읽는다: 이름을 찾는 길이 다르면 데이터베이스가 같은 정의를 스키마의 이름을 붙이거나 떼어 적는다.
		try (Statement path = connection.createStatement()) {
			path.execute("set search_path = pg_catalog, pg_temp");
		}
		try (Statement sql = connection.createStatement(); ResultSet found = sql.executeQuery("""
				select 'schema|' || n.nspname from pg_namespace n where %1$s
				union all
				select 'relation|' || n.nspname || '.' || c.relname || '|' || c.relkind::text || '|' || c.relpersistence::text || '|'
				       || c.relrowsecurity || '|' || c.relforcerowsecurity
				  from pg_class c join pg_namespace n on n.oid = c.relnamespace where %1$s
				union all
				select 'column|' || n.nspname || '.' || c.relname || '.' || a.attname || '|' || format_type(a.atttypid, a.atttypmod)
				       || '|' || a.attnotnull || '|' || a.attidentity::text || '|' || a.attgenerated::text || '|'
				       || coalesce(pg_get_expr(d.adbin, d.adrelid), '') || '|'
				       || coalesce((select l.collname from pg_collation l where l.oid = a.attcollation), '')
				  from pg_attribute a join pg_class c on c.oid = a.attrelid join pg_namespace n on n.oid = c.relnamespace
				  left join pg_attrdef d on d.adrelid = a.attrelid and d.adnum = a.attnum
				 where %1$s and a.attnum > 0 and not a.attisdropped and c.relkind in ('r', 'p', 'v', 'm', 'f')
				union all
				select 'constraint|' || n.nspname || '|' || coalesce(c.relname, '') || '|' || o.conname || '|' || pg_get_constraintdef(o.oid)
				  from pg_constraint o join pg_namespace n on n.oid = o.connamespace left join pg_class c on c.oid = o.conrelid where %1$s
				union all
				select 'index|' || i.indexdef from pg_indexes i join pg_namespace n on n.nspname = i.schemaname where %1$s
				union all
				select 'function|' || n.nspname || '.' || p.proname || '|' || p.prokind::text
				  from pg_proc p join pg_namespace n on n.oid = p.pronamespace where %1$s
				union all
				select 'trigger|' || c.relname || '|' || t.tgname from pg_trigger t join pg_class c on c.oid = t.tgrelid where not t.tgisinternal
				union all
				select 'rule|' || r.schemaname || '.' || r.tablename || '|' || r.rulename
				  from pg_rules r join pg_namespace n on n.nspname = r.schemaname where %1$s
				union all
				select 'policy|' || p.polname from pg_policy p
				union all
				select 'extension|' || e.extname from pg_extension e
				union all
				select 'event-trigger|' || e.evtname from pg_event_trigger e
				union all
				select 'language|' || l.lanname from pg_language l
				union all
				select 'type|' || n.nspname || '.' || t.typname || '|' || t.typtype::text
				  from pg_type t join pg_namespace n on n.oid = t.typnamespace where %1$s
				union all
				select 'foreign-server|' || s.srvname from pg_foreign_server s
				union all
				select 'publication|' || p.pubname from pg_publication p
				""".formatted(user))) {
			while (found.next()) {
				String line = found.getString(1);
				// 식 (제약, 기본값, 색인)은 괄호와 빈칸을 떼고 견준다: 파일로 떴다가 넣으면 데이터베이스가 같은 식을 괄호를
				// 다르게 쳐서 적는다 (여러 조건을 그리고로 이은 것). 괄호만 다른 것은 제품의 것이 아닌 것을 들이지 못한다:
				// 부르는 함수와 견주는 값이 같아야 한다.
				lines.add(line.startsWith("constraint|") || line.startsWith("column|") || line.startsWith("index|")
						? line.replace("(", "").replace(")", "").replace(" ", "") : line);
			}
		}
		java.util.Collections.sort(lines);
		return lines;
	}

	// ── 도우미 ─────────────────────────────────────────────────────────────────

	/** 표마다의 행의 수. public 의 표를 모두 센다: 표의 이름을 코드에 적지 않는다 (스크립트와 같다, D2 AD-435). */
	private static TreeMap<String, Long> counts(Connection connection) throws SQLException {
		List<String> tables = new ArrayList<>();
		try (Statement sql = connection.createStatement();
				ResultSet found = sql.executeQuery("select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace"
						+ " where n.nspname = 'public' and c.relkind = 'r' order by c.relname collate \"C\"")) {
			while (found.next()) {
				tables.add(found.getString(1));
			}
		}
		TreeMap<String, Long> counts = new TreeMap<>();
		for (String table : tables) {
			try (Statement sql = connection.createStatement();
					ResultSet counted = sql.executeQuery("select count(*) from public." + quoted(table))) {
				counted.next();
				counts.put(table, counted.getLong(1));
			}
		}
		return counts;
	}

	private Connection open(String database) throws SQLException {
		return open(database, this.address.username(), this.address.password());
	}

	/**
	 * 넣어 본 데이터베이스의 표의 자료를 깨끗한 데이터베이스의 같은 이름의 표로 옮긴다. 무엇을 옮길지 (표, 열, 차례, 번호의
	 * 열쇠)는 깨끗한 쪽의 목록에서 읽는다: 넣어 본 쪽에서는 자료만 읽는다. 스키마 변경 파일의 적용 기록의 표는 옮기지 않는다
	 * (깨끗한 쪽의 것이 이 버전의 기록이다). 한 트랜잭션으로 옮기고, 옮긴 뒤 표마다의 행의 수가 같은지 본다.
	 *
	 * @param from 넣어 본 데이터베이스에 권한 낮은 임시 계정으로 붙은 연결
	 * @param into 깨끗한 데이터베이스에 앱의 계정으로 붙은 연결
	 * @throws IllegalStateException 옮길 수 없을 때 (넣어 본 쪽에 표나 열이 없다, 행의 수가 다르다, 가리키는 줄이 없는 줄이 있다)
	 */
	private static void copyData(Connection from, Connection into) throws SQLException {
		org.postgresql.copy.CopyManager out = from.unwrap(org.postgresql.PGConnection.class).getCopyAPI();
		org.postgresql.copy.CopyManager in = into.unwrap(org.postgresql.PGConnection.class).getCopyAPI();
		into.setAutoCommit(false);
		from.setAutoCommit(false);
		try (Statement clean = into.createStatement(); Statement source = from.createStatement()) {
			// 넣어 본 쪽은 한 시점으로 읽는다. 읽기만 한다.
			source.execute("set transaction isolation level repeatable read read only");
			List<String> tables = new ArrayList<>();
			try (ResultSet found = clean.executeQuery("select c.relname from pg_catalog.pg_class c join pg_catalog.pg_namespace n"
					+ " on n.oid = c.relnamespace where n.nspname = 'public' and c.relkind = 'r' and c.relname <> 'flyway_schema_history'"
					+ " order by c.relname collate \"C\"")) {
				while (found.next()) {
					tables.add(found.getString(1));
				}
			}
			// 표들이 서로를 참조한다 (고리도 있다): 넣는 동안에는 외래 키를 보지 않게 하고, 다 넣은 뒤에 모두 다시 본다 (아래).
			// 이 설정은 이 트랜잭션에만 걸린다. 깨끗한 쪽의 트리거는 제품의 것뿐이다.
			clean.execute("set local session_replication_role = replica");
			List<String> ordered = tables;
			// 깨끗한 쪽에 스키마 변경 파일이 넣어 둔 줄이 있으면 비운다 (백업의 것으로 채운다).
			for (String table : ordered) {
				clean.execute("delete from public." + quoted(table));
			}
			for (String table : ordered) {
				List<String> columns = new ArrayList<>();
				try (java.sql.PreparedStatement ask = into.prepareStatement("select a.attname from pg_catalog.pg_attribute a"
						+ " join pg_catalog.pg_class c on c.oid = a.attrelid join pg_catalog.pg_namespace n on n.oid = c.relnamespace"
						+ " where n.nspname = 'public' and c.relname = ? and a.attnum > 0 and not a.attisdropped and a.attgenerated = ''"
						+ " order by a.attnum")) {
					ask.setString(1, table);
					try (ResultSet found = ask.executeQuery()) {
						while (found.next()) {
							columns.add(quoted(found.getString(1)));
						}
					}
				}
				String list = String.join(", ", columns);
				long copied = 0;
				try {
					org.postgresql.copy.CopyOut reading = out.copyOut("copy (select " + list + " from public." + quoted(table) + ") to stdout");
					org.postgresql.copy.CopyIn writing = in.copyIn("copy public." + quoted(table) + " (" + list + ") from stdin");
					try {
						for (byte[] row = reading.readFromCopy(); row != null; row = reading.readFromCopy()) {
							writing.writeToCopy(row, 0, row.length);
							copied++;
						}
						writing.endCopy();
					}
					finally {
						if (writing.isActive()) {
							writing.cancelCopy();
						}
						if (reading.isActive()) {
							reading.cancelCopy();
						}
					}
				}
				catch (SQLException e) {
					throw new IllegalStateException("표 " + table + " 의 자료를 옮기지 못했습니다", e);
				}
				try (ResultSet counted = clean.executeQuery("select count(*) from public." + quoted(table))) {
					counted.next();
					if (counted.getLong(1) != copied) {
						throw new IllegalStateException("표 " + table + " 의 옮긴 행의 수가 다릅니다");
					}
				}
			}
			// 외래 키를 모두 다시 본다: 가리키는 줄이 없는 줄이 하나라도 있으면 옮기지 않는다. 무엇을 볼지는 깨끗한 쪽의
			// 목록에서 읽는다 (열이 여럿인 것도 차례대로 맞춘다).
			clean.execute("set local session_replication_role = origin");
			TreeMap<String, List<String[]>> keys = new TreeMap<>();
			try (ResultSet found = clean.executeQuery("""
					select o.conname, c.relname, p.relname, ca.attname, pa.attname
					  from pg_catalog.pg_constraint o
					  join pg_catalog.pg_class c on c.oid = o.conrelid
					  join pg_catalog.pg_class p on p.oid = o.confrelid
					  join pg_catalog.pg_namespace n on n.oid = c.relnamespace
					  join lateral unnest(o.conkey, o.confkey) with ordinality as k(child, parent, position) on true
					  join pg_catalog.pg_attribute ca on ca.attrelid = o.conrelid and ca.attnum = k.child
					  join pg_catalog.pg_attribute pa on pa.attrelid = o.confrelid and pa.attnum = k.parent
					 where o.contype = 'f' and n.nspname = 'public'
					 order by c.relname collate "C", o.conname collate "C", k.position
					""")) {
				while (found.next()) {
					keys.computeIfAbsent(found.getString(2) + "\u0000" + found.getString(1) + "\u0000" + found.getString(3), key -> new ArrayList<>())
						.add(new String[] { found.getString(4), found.getString(5) });
				}
			}
			for (java.util.Map.Entry<String, List<String[]>> key : keys.entrySet()) {
				String[] names = key.getKey().split("\u0000");
				StringBuilder present = new StringBuilder();
				StringBuilder matched = new StringBuilder();
				for (String[] pair : key.getValue()) {
					present.append(present.isEmpty() ? "" : " and ").append("c.").append(quoted(pair[0])).append(" is not null");
					matched.append(matched.isEmpty() ? "" : " and ").append("p.").append(quoted(pair[1])).append(" = c.").append(quoted(pair[0]));
				}
				// 값이 다 있는 줄만 본다 (하나라도 비면 외래 키는 보지 않는다: 기본의 규칙).
				try (ResultSet dangling = clean.executeQuery("select exists (select 1 from public." + quoted(names[0]) + " c where " + present
						+ " and not exists (select 1 from public." + quoted(names[2]) + " p where " + matched + "))")) {
					dangling.next();
					if (dangling.getBoolean(1)) {
						throw new IllegalStateException("표 " + names[0] + " 에 가리키는 줄이 없는 줄이 있습니다 (외래 키 " + names[1] + ")");
					}
				}
			}
			// 번호를 매기는 열쇠 (시퀀스)의 자리를 백업할 때의 것으로 맞춘다: 새 줄의 번호가 있던 것과 겹치지 않는다.
			List<String> sequences = new ArrayList<>();
			try (ResultSet found = clean.executeQuery("select c.relname from pg_catalog.pg_class c join pg_catalog.pg_namespace n"
					+ " on n.oid = c.relnamespace where n.nspname = 'public' and c.relkind = 'S' order by c.relname collate \"C\"")) {
				while (found.next()) {
					sequences.add(found.getString(1));
				}
			}
			for (String sequence : sequences) {
				long last;
				boolean called;
				try (ResultSet found = source.executeQuery("select last_value, is_called from public." + quoted(sequence))) {
					found.next();
					last = found.getLong(1);
					called = found.getBoolean(2);
				}
				catch (SQLException e) {
					throw new IllegalStateException("번호의 열쇠 " + sequence + " 을(를) 읽지 못했습니다", e);
				}
				try (java.sql.PreparedStatement set = into.prepareStatement("select pg_catalog.setval(?::regclass, ?, ?)")) {
					set.setString(1, "public." + quoted(sequence));
					set.setLong(2, last);
					set.setBoolean(3, called);
					set.execute();
				}
			}
			into.commit();
			from.rollback();
		}
		catch (SQLException | RuntimeException e) {
			into.rollback();
			throw e;
		}
		finally {
			into.setAutoCommit(true);
		}
	}

	private Connection open(String database, String username, String password) throws SQLException {
		Properties properties = new Properties();
		properties.setProperty("user", username);
		if (password != null) {
			properties.setProperty("password", password);
		}
		properties.setProperty("ApplicationName", "tabnit-backup");
		Connection connection = DriverManager.getConnection(this.address.url(database), properties);
		if (username.equals(this.address.username())) {
			// 앱의 계정으로는 넣어 본 데이터베이스에 붙지 않는다: 쓰던 것, 깨끗한 것, 관리용 데이터베이스에만 붙는다.
			return connection;
		}
		// 넣어 본 데이터베이스에 임시 계정으로 붙은 연결이다. 이름을 찾는 길을 고정한다: 데이터베이스나 계정에 걸어 둔 설정
		// (넣어 본 것에 심을 수 있다)을 따르지 않는다. 목록의 표와 내장 함수를 같은 이름의 다른 것으로 가리지 못한다. 표는 늘
		// 스키마의 이름을 붙여 부른다.
		// 문장마다 시간의 한도를 건다 (D2 AD-589): 넣어 본 것에 심어 둔 것 (끝나지 않는 함수를 부르는 정책 따위)이 행의 수를
		// 세는 문장을 붙들어 복원이 끝나지 않게 (그 동안 모든 요청이 거부된다) 하지 못한다.
		try (Statement sql = connection.createStatement()) {
			sql.execute("set search_path = pg_catalog, pg_temp");
			sql.execute("set statement_timeout = " + STAGED_STATEMENT_LIMIT.toMillis());
			sql.execute("set lock_timeout = " + STAGED_STATEMENT_LIMIT.toMillis());
		}
		catch (SQLException e) {
			connection.close();
			throw e;
		}
		return connection;
	}

	private static String quoted(String identifier) {
		return '"' + identifier.replace("\"", "\"\"") + '"';
	}

	private String freeName() {
		String base = "tabnit-" + STAMP.format(this.clock.instant().atZone(this.zone));
		String name = base + ".dump";
		// 같은 초에 두 번 뜨면 번호를 붙인다. 덮어쓰지 않는다.
		for (int i = 2; Files.exists(this.files.path(name)) || Files.exists(this.files.summaryPath(name)); i++) {
			name = base + "-" + i + ".dump";
		}
		return name;
	}

	private void requireEnabled() {
		if (!enabled()) {
			throw new Refused("BACKUP_NOT_CONFIGURED", null, "이 서버는 화면의 백업을 쓰도록 설정되어 있지 않습니다 (백업 파일의 폴더가"
					+ " 없습니다). 서버를 운영하는 사람이 bash install.sh 로 다시 띄우거나, 백업과 복원을 bash install.sh backup,"
					+ " bash install.sh restore 로 하세요.");
		}
	}

	private static void requireName(String name) {
		if (!BackupFiles.acceptableName(name)) {
			throw new Refused("INVALID_BACKUP_NAME", "name", "백업 파일의 이름이 없거나 틀렸습니다. 영어 글자와 숫자로 시작하고 영어 글자, 숫자, 점,"
					+ " 밑줄, 붙임표로 된, .dump 로 끝나는 100자 이내의 이름이어야 합니다.");
		}
	}

	private void requireAbsent(String name) {
		if (Files.exists(this.files.path(name)) || Files.exists(this.files.summaryPath(name))) {
			throw new Refused("BACKUP_EXISTS", "name", "그 이름의 백업 파일이 이미 있습니다. 덮어쓰지 않습니다. 파일의 이름을 바꿔 다시 올리세요.");
		}
	}

	private static Refused invalidSummary() {
		return new Refused("INVALID_BACKUP_SUMMARY", "summary", ".summary 파일을 읽지 못했습니다 (버전, 지문, 표마다의 행의 수가 있어야"
				+ " 합니다). 백업할 때 함께 만든 .summary 파일을 고르세요. 앞 판의 형식의 백업은 받지 않습니다.");
	}

	private <T> T oneAtATime(java.util.function.Supplier<T> work) {
		if (!this.busy.tryLock()) {
			throw new Refused("BACKUP_BUSY", null, "다른 백업이나 복원, 올리기가 돌고 있습니다. 끝난 뒤에 다시 시도하세요.");
		}
		try {
			return work.get();
		}
		finally {
			this.busy.unlock();
		}
	}

	private long record(AuditLog log, String actor, String action, String target, AuditOutcome outcome, String detail, Long started) {
		return log.record(new AuditEntry(this.clock.instant(), actor, action, target, null, outcome, null, detail, started));
	}

	/** 실패를 쓰던 저장소의 감사 기록에 남긴다. 남기지 못해도 실패의 까닭을 덮지 않는다. */
	private void recordFailure(AuditLog log, String actor, String action, String target, String reason, Long started) {
		try {
			Long from = started != null ? started : record(log, actor, action, target, AuditOutcome.STARTED, null, null);
			record(log, actor, action, target, AuditOutcome.FAILED, "reason=" + reason, from);
		}
		catch (RuntimeException e) {
			BackupService.log.error("{} 의 실패를 감사 기록에 남기지 못했습니다: {}", action, target, e);
		}
	}

	/** 기록에 적을 글에서 제어 글자를 빈칸으로 바꾸고 너무 긴 것은 자른다. */
	private static List<String> plain(List<String> lines) {
		List<String> cleaned = new ArrayList<>();
		for (String line : lines) {
			String text = line.codePoints().map(c -> Character.isISOControl(c) ? ' ' : c)
				.collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
			cleaned.add(text.length() > 200 ? text.substring(0, 200) + "…" : text);
		}
		return cleaned;
	}

	private static Path sibling(Path file, String suffix) {
		return file.resolveSibling(file.getFileName() + suffix);
	}

	/** 주인과 그 묶음만 읽고 쓰게 한다 (설치 스크립트와 같은 사람들이 쓴다). 권한을 다루지 못하는 파일 시스템이면 둔다. */
	private static void protect(Path file) {
		try {
			Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-rw----"));
		}
		catch (UnsupportedOperationException | IOException e) {
			log.debug("백업 파일의 권한을 좁히지 못했습니다: {}", file.getFileName());
		}
	}

	private static void remove(Path... paths) {
		for (Path path : paths) {
			try {
				Files.deleteIfExists(path);
			}
			catch (IOException e) {
				log.warn("하다 만 파일을 지우지 못했습니다: {}", path.getFileName());
			}
		}
	}

}
