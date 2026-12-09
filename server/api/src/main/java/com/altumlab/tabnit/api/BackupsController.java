package com.altumlab.tabnit.api;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 화면의 백업과 복원 (카드 E-36, D7 9절 "화면의 백업과 복원", D2 AD-564). 일은 {@link BackupService} 가 한다: 여기서는 받고,
 * 확인하고, 넘기고, 돌려준다. 모두 시스템 권한의 일이다.
 *
 * <p>백업과 복원과 올리기는 감사 기록의 줄을 서비스가 직접 남긴다 (시작과 결과. 복원한 것은 복원한 저장소에 남는다): 요청을
 * 감사하는 길에 맡기면 복원의 결과의 줄이 바꿔 끼우기 전의 저장소의 시작의 줄을 가리키게 된다.
 */
@RestController
class BackupsController {

	static final String PATH = "/api/v1/backups";

	static final String FILES_PATH = "/api/v1/backup-files";

	static final String SUMMARY_UPLOADS_PATH = "/api/v1/backup-summary-uploads";

	static final String UPLOADS_PATH = "/api/v1/backup-uploads";

	static final String RESTORES_PATH = "/api/v1/backup-restores";

	private final BackupService backups;

	private final boolean restoresRestart;

	private final long maxUploadBytes;

	BackupsController(BackupService backups, BackupSettings settings) {
		this.backups = backups;
		this.restoresRestart = settings.restartAfterRestore();
		this.maxUploadBytes = settings.maxUploadBytes();
	}

	/** 설치 설정에서 읽은 것 가운데 화면에 알릴 것. */
	record BackupSettings(boolean restartAfterRestore, long maxUploadBytes) {
	}

	/** 규격의 Backup. */
	record Item(String name, long sizeBytes, Instant modifiedAt, String version, String sha256, Integer tables, Long rows,
			boolean restorable, String problem, Integer originalFiles) {

		/**
		 * @param originals 곁의 문서의 원문의 묶음. 없으면 null (원문 없이 뜬 백업이다)
		 */
		static Item of(BackupFiles.Entry entry, BackupFiles.Originals originals) {
			BackupFiles.Summary summary = entry.summary();
			// 원문의 묶음과 그 요약이 한 벌이 아니면 복원하지 못한다: 그 까닭을 알린다 (곁의 파일의 문제가 먼저다).
			String problem = entry.problem() != null || originals == null ? entry.problem() : originals.problem();
			return new Item(entry.name(), entry.sizeBytes(), entry.modifiedAt(), summary == null ? null : summary.version(),
					summary == null ? null : summary.sha256(), summary == null ? null : summary.tables(),
					summary == null ? null : summary.rows(), summary != null && problem == null, problem,
					originals == null ? null : originals.files());
		}
	}

	private Item item(BackupFiles.Entry entry) {
		return Item.of(entry, this.backups.originalsOf(entry.name()).orElse(null));
	}

	/** 규격의 BackupList. 순서는 서비스가 준 그대로다. */
	record ListResponse(boolean enabled, boolean restoresRestart, long maxUploadBytes, boolean bundlesOriginals, List<Item> backups) {
	}

	/** 규격의 BackupRestoreResult. */
	record RestoreResponse(String name, int tables, long rows, boolean restarting, BackupService.OriginalsOutcome originals) {
	}

	@GetMapping(PATH)
	@Audited(action = "listBackups")
	ListResponse list() {
		return new ListResponse(this.backups.enabled(), this.restoresRestart, this.maxUploadBytes, this.backups.bundlesOriginals(),
				this.backups.list().stream().map(this::item).toList());
	}

	@PostMapping(PATH)
	@NotAudited(reason = "백업의 시작과 결과의 줄을 서비스가 직접 남긴다 (action 은 backup. 시작의 줄이 백업에 담겨야 한다, D2 AD-564)")
	Item create(Authentication authentication) {
		try {
			return item(this.backups.backup(me(authentication)));
		}
		catch (BackupService.Refused e) {
			throw problem(e);
		}
	}

	@GetMapping(FILES_PATH)
	@Audited(action = "downloadBackupFile", params = { "name", "part" })
	ResponseEntity<Resource> download(@RequestParam(required = false) String name, @RequestParam(required = false) String part) {
		if (!this.backups.enabled()) {
			throw notConfigured();
		}
		if (!BackupFiles.acceptableName(name)) {
			throw invalidName();
		}
		if (!"DUMP".equals(part) && !"SUMMARY".equals(part)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_BACKUP_PART", "part",
					"받을 것(part)이 없거나 틀렸습니다. DUMP (백업 파일) 또는 SUMMARY (그 곁의 파일)를 넣어 다시 보내세요.");
		}
		Path file = "DUMP".equals(part) ? this.backups.files().path(name) : this.backups.files().summaryPath(name);
		// 다른 곳을 가리키는 것 (심볼릭 링크)은 내주지 않는다.
		if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "BACKUP_NOT_FOUND", "name",
					"그런 백업 파일이 없습니다. 목록을 새로 고쳐 확인하세요.");
		}
		long size;
		try {
			size = Files.size(file);
		}
		catch (IOException e) {
			throw new IllegalStateException("백업 파일의 크기를 읽지 못했습니다: " + file.getFileName(), e);
		}
		return ResponseEntity.ok()
			.contentType(MediaType.APPLICATION_OCTET_STREAM)
			.contentLength(size)
			.header(HttpHeaders.CONTENT_DISPOSITION,
					ContentDisposition.attachment().filename(file.getFileName().toString()).build().toString())
			// 백업은 저장소의 모든 자료다: 브라우저와 중간의 것이 남겨 두지 않게 한다.
			.header(HttpHeaders.CACHE_CONTROL, "no-store")
			.body(new FileSystemResource(file));
	}

	@PostMapping(SUMMARY_UPLOADS_PATH)
	@Audited(action = "uploadBackupSummary")
	ResponseEntity<Void> uploadSummary(@RequestBody Map<String, Object> body) {
		if (!(body.get("name") instanceof String name)) {
			throw invalidName();
		}
		if (BackupFiles.acceptableName(name)) {
			AuditTrail.target("file", name);
		}
		if (!(body.get("summary") instanceof String summary)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_BACKUP_SUMMARY", "summary",
					".summary 파일의 글이 없습니다. summary 에 백업할 때 함께 만든 .summary 파일의 글을 그대로 넣어 다시 보내세요.");
		}
		try {
			this.backups.acceptSummary(name, summary);
		}
		catch (BackupService.Refused e) {
			throw problem(e);
		}
		return ResponseEntity.noContent().build();
	}

	@PostMapping(path = UPLOADS_PATH, consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
	@NotAudited(reason = "올린 것을 받아들였을 때 서비스가 감사 기록에 남긴다 (action 은 uploadBackup. 표와 행의 수, 지문과 함께)")
	Item upload(@RequestParam(required = false) String name, HttpServletRequest request, Authentication authentication)
			throws IOException {
		try {
			return item(this.backups.acceptDump(name, request.getInputStream(), me(authentication)));
		}
		catch (BackupService.Refused e) {
			throw problem(e);
		}
	}

	@PostMapping(RESTORES_PATH)
	@NotAudited(reason = "복원의 줄을 서비스가 직접 남긴다 (action 은 restore): 복원한 것은 복원한 저장소에, 하지 못한 것은 쓰던"
			+ " 저장소에 남는다. 요청을 감사하는 길에 맡기면 결과의 줄이 바꿔 끼우기 전의 저장소의 줄을 가리킨다 (D2 AD-564)")
	RestoreResponse restore(@RequestBody Map<String, Object> body, Authentication authentication) {
		if (!(body.get("name") instanceof String name)) {
			throw invalidName();
		}
		String confirm = body.get("confirmName") instanceof String given ? given : null;
		try {
			BackupService.Restored done = this.backups.restore(name, confirm, me(authentication));
			return new RestoreResponse(done.name(), done.tables(), done.rows(), done.restarting(), done.originals());
		}
		catch (BackupService.Refused e) {
			throw problem(e);
		}
	}

	private static String me(Authentication authentication) {
		if (authentication == null) {
			throw new IllegalStateException("로그인한 사람 없이 백업의 요청이 들어왔습니다");
		}
		return authentication.getName();
	}

	private static ApiProblemException notConfigured() {
		return new ApiProblemException(HttpStatus.CONFLICT, "BACKUP_NOT_CONFIGURED", null,
				"이 서버는 화면의 백업을 쓰도록 설정되어 있지 않습니다 (백업 파일의 폴더가 없습니다). 서버를 운영하는 사람이"
						+ " bash install.sh 로 다시 띄우거나, 백업과 복원을 bash install.sh backup, bash install.sh restore 로 하세요.");
	}

	private static ApiProblemException invalidName() {
		return new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_BACKUP_NAME", "name",
				"백업 파일의 이름이 없거나 틀렸습니다. 영어 글자와 숫자로 시작하고 영어 글자, 숫자, 점, 밑줄, 붙임표로 된, .dump 로 끝나는"
						+ " 100자 이내의 이름이어야 합니다.");
	}

	/** 서비스가 하지 않은 까닭을 HTTP 의 답으로 옮긴다. 문구는 서비스의 것이다. */
	private static ApiProblemException problem(BackupService.Refused e) {
		HttpStatus status = switch (e.code()) {
			case "BACKUP_NOT_FOUND" -> HttpStatus.NOT_FOUND;
			case "BACKUP_TOO_LARGE" -> HttpStatus.CONTENT_TOO_LARGE;
			case "BACKUP_FAILED" -> HttpStatus.INTERNAL_SERVER_ERROR;
			case "BACKUP_NOT_CONFIGURED", "BACKUP_BUSY", "BACKUP_EXISTS", "RESTORE_FAILED" -> HttpStatus.CONFLICT;
			default -> HttpStatus.BAD_REQUEST;
		};
		return new ApiProblemException(status, e.code(), e.field(), e.getMessage());
	}

}
