package com.altumlab.tabnit.api;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.UserAccounts;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.resource.PathResourceResolver;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import com.altumlab.tabnit.core.EntityQuery;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import com.altumlab.tabnit.pack.PackDefinitions;
import com.altumlab.tabnit.pack.PackSignaturePolicy;
import com.altumlab.tabnit.rules.ActionDecisions;
import com.altumlab.tabnit.rules.MailDelivery;
import com.altumlab.tabnit.rules.ActionRecords;
import com.altumlab.tabnit.link.EditionRecords;
import org.springframework.util.unit.DataSize;
import com.altumlab.tabnit.core.PackDataQuery;
import com.altumlab.tabnit.core.RelationMapQuery;
import com.altumlab.tabnit.core.RelationQuery;
import java.time.Clock;
import java.time.ZoneId;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** api 가 쓰는 것들을 잇는다. 계산과 판단은 각 모듈이 하고, api 는 부르기만 한다. */
@Configuration(proxyBeanMethods = false)
class ApiConfiguration implements WebMvcConfigurer {

	/** 소스의 비밀 값을 담는 설치 설정의 이름의 앞말. */
	static final String SOURCE_SECRET_PREFIX = "TABNIT_SOURCE_SECRET_";

	/** 서버의 시계. 현재 시각은 api 층에서만 읽고, 엔진에는 날짜로 넘긴다 (D2 AD-23, AD-26). */
	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

	/**
	 * "오늘"을 정하는 시간대. 설치 설정에서 받고, 적지 않으면 Asia/Seoul 이다.
	 * 서버 운영체제의 시간대에 기대지 않는다 (D2 AD-40).
	 */
	@Bean
	ZoneId installationZone(@Value("${tabnit.time-zone:Asia/Seoul}") String zoneId) {
		return ZoneId.of(zoneId);
	}

	/**
	 * 사용자 계정과 로그인의 판단 (D7 9절). 잇달아 몇 번 틀리면 얼마 동안 막는지는 설치 설정에서 받는다.
	 * 적지 않으면 5번, 15분이다 (D2 AD-265).
	 */
	@Bean
	UserAccounts userAccounts(DataSource dataSource, @Value("${tabnit.login.max-failures:5}") int maxFailures,
			@Value("${tabnit.login.lock-duration:15m}") Duration lockDuration) {
		return new UserAccounts(dataSource, maxFailures, lockDuration);
	}

	/** 사용자를 만드는 명령. 실행 인자로 아이디를 줬을 때만 있다 (D2 AD-268). */
	@Bean
	@ConditionalOnProperty(UserCreationCommand.LOGIN_ID_PROPERTY)
	UserCreationCommand userCreationCommand(UserAccounts accounts, AuditLog audit, Clock clock,
			@Value("${" + UserCreationCommand.LOGIN_ID_PROPERTY + "}") String loginId,
			@Value("${tabnit.create-user.role:}") String role) {
		return new UserCreationCommand(accounts, audit, clock, loginId, role, System::getenv);
	}

	/** 밖의 시스템이 쓰는 토큰 (D7 9절, D2 AD-488). */
	@Bean
	com.altumlab.tabnit.common.ApiTokens apiTokens(DataSource dataSource) {
		return new com.altumlab.tabnit.common.ApiTokens(dataSource);
	}

	/** 토큰의 값을 만드는 곳. */
	@Bean
	ApiTokenSecrets apiTokenSecrets() {
		return new ApiTokenSecrets();
	}

	/** 토큰을 만드는 명령. 실행 인자로 이름을 줬을 때만 있다 (D2 AD-488). 값은 표준 출력에 한 번만 낸다. */
	@Bean
	@ConditionalOnProperty(AccountCommands.CREATE_TOKEN_PROPERTY)
	ApiTokenCreationCommand apiTokenCreationCommand(com.altumlab.tabnit.common.ApiTokens tokens, ApiTokenSecrets secrets,
			AuditLog audit, Clock clock, @Value("${" + AccountCommands.CREATE_TOKEN_PROPERTY + "}") String name,
			@Value("${tabnit.create-token.permissions:}") String permissions,
			@Value("${tabnit.create-token.expires-at:}") String expiresAt) {
		return new ApiTokenCreationCommand(tokens, secrets, audit, clock, name, permissions, expiresAt, System.out);
	}

	/** 토큰을 폐기하는 명령. 실행 인자로 이름을 줬을 때만 있다 (D2 AD-488). */
	@Bean
	@ConditionalOnProperty(AccountCommands.REVOKE_TOKEN_PROPERTY)
	ApiTokenRevocationCommand apiTokenRevocationCommand(com.altumlab.tabnit.common.ApiTokens tokens, AuditLog audit,
			Clock clock, @Value("${" + AccountCommands.REVOKE_TOKEN_PROPERTY + "}") String name) {
		return new ApiTokenRevocationCommand(tokens, audit, clock, name);
	}

	/** 로그인 막힘을 푸는 명령. 실행 인자로 아이디를 줬을 때만 있다 (D2 AD-320). */
	@Bean
	@ConditionalOnProperty(AccountCommands.UNLOCK_USER_PROPERTY)
	UserUnlockCommand userUnlockCommand(UserAccounts accounts, AuditLog audit, Clock clock,
			@Value("${" + AccountCommands.UNLOCK_USER_PROPERTY + "}") String loginId) {
		return new UserUnlockCommand(accounts, audit, clock, loginId);
	}

	/** 비밀번호를 바꾸는 명령. 실행 인자로 아이디를 줬을 때만 있다 (D2 AD-320). */
	@Bean
	@ConditionalOnProperty(AccountCommands.CHANGE_PASSWORD_PROPERTY)
	PasswordChangeCommand passwordChangeCommand(UserAccounts accounts, AuditLog audit, Clock clock,
			@Value("${" + AccountCommands.CHANGE_PASSWORD_PROPERTY + "}") String loginId) {
		return new PasswordChangeCommand(accounts, audit, clock, loginId, System::getenv);
	}

	/** 백업과 복원을 감사 기록에 남기는 명령. 실행 인자로 무엇을 남길지를 줬을 때만 있다 (D2 AD-434, AD-435). */
	@Bean
	@ConditionalOnProperty(BackupCommands.ACTION_PROPERTY)
	BackupRecordCommand backupRecordCommand(AuditLog audit, Clock clock,
			@Value("${" + BackupCommands.ACTION_PROPERTY + "}") String action,
			@Value("${" + BackupCommands.FILE_PROPERTY + ":}") String file,
			@Value("${" + BackupCommands.STAGE_PROPERTY + ":}") String stage,
			@Value("${" + BackupCommands.STARTED_ID_PROPERTY + ":}") String startedId,
			@Value("${" + BackupCommands.TABLES_PROPERTY + ":}") String tables,
			@Value("${" + BackupCommands.ROWS_PROPERTY + ":}") String rows,
			@Value("${" + BackupCommands.SHA256_PROPERTY + ":}") String sha256,
			@Value("${" + BackupCommands.REASON_PROPERTY + ":}") String reason) {
		return new BackupRecordCommand(audit, clock, action, file, stage, startedId, tables, rows, sha256, reason,
				System.out);
	}

	/** 서버의 Pack 폴더에서 Pack 을 적재한다. 폴더는 설치 설정에서 받는다. 정하지 않으면 적재할 수 없다 (D2 AD-272). */
	@Bean
	PackLoading packLoading(DataSource dataSource, Clock clock, @Value("${tabnit.packs-dir:}") String packsDirectory,
			EditionProcessing processing, @Value("${tabnit.pack-signature.public-keys:}") String signatureKeys,
			@Value("${tabnit.pack-signature.required:false}") boolean signatureRequired,
			@Value("${tabnit.pack-load.approval-required:false}") boolean approvalRequired, DocumentBindings documentBindings) {
		// Pack 의 서명을 검증할 공개 열쇠와, 서명이 없는 Pack 을 거부할지는 설치 설정에서 받는다 (D2 AD-472, AD-490).
		// 열쇠를 읽지 못하면 서버가 뜨지 않는다: 틀린 설정으로 서명을 보지 않은 채 돌지 않는다.
		PackSignaturePolicy signaturePolicy;
		try {
			signaturePolicy = PackSignaturePolicy.of(signatureKeys, signatureRequired);
		}
		catch (IllegalArgumentException e) {
			throw new IllegalStateException("설치 설정 tabnit.pack-signature.public-keys 와 tabnit.pack-signature.required 를"
					+ " 확인하세요. " + e.getMessage(), e);
		}
		return new PackLoading(dataSource, clock, packsDirectory, processing, signaturePolicy, approvalRequired)
			.withDocumentBindings(documentBindings);
	}

	/** 감사 기록의 저장 (common). */
	@Bean
	AuditLog auditLog(DataSource dataSource, @Value("${tabnit.audit.key:}") String auditKey) {
		// 감사 기록의 열쇠 (D2 AD-575). 설치 스크립트가 만들어 환경 변수 TABNIT_AUDIT_KEY 로 준다: 설정 파일에 적지 않는다.
		// 없으면 새 줄을 서명하지 않는다 (개발용 실행). 서명한 줄이 이미 있는 저장소에는 열쇠 없이 줄을 남기지 못한다.
		String trimmed = auditKey == null ? "" : auditKey.trim();
		if (trimmed.isEmpty()) {
			return new AuditLog(dataSource);
		}
		byte[] key = trimmed.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		if (key.length < AuditLog.MIN_KEY_BYTES) {
			throw new IllegalStateException("설치 설정 tabnit.audit.key (환경 변수 TABNIT_AUDIT_KEY)가 너무 짧습니다: "
					+ AuditLog.MIN_KEY_BYTES + "바이트 (영문과 숫자로 " + AuditLog.MIN_KEY_BYTES + "자) 이상이어야 합니다. 설치 폴더의 .env 를 확인하세요.");
		}
		return new AuditLog(dataSource, key);
	}

	/** 요청을 감사 기록에 남긴다 (D7 2절). */
	@Bean
	AuditTrail auditTrail(AuditLog auditLog, Clock clock) {
		return new AuditTrail(auditLog, clock);
	}

	private final ObjectProvider<AuditTrail> auditTrail;

	/** 화면의 파일을 둔 폴더. 설치 설정 tabnit.web-dir. 정하지 않으면 서버는 화면을 내주지 않는다. */
	private final String webDirectory;

	ApiConfiguration(ObjectProvider<AuditTrail> auditTrail, @Value("${tabnit.web-dir:}") String webDirectory) {
		this.auditTrail = auditTrail;
		this.webDirectory = webDirectory;
	}

	/**
	 * 화면의 파일을 서버가 함께 내준다 (D2 AD-277). 화면과 API 가 같은 주소에서 나간다.
	 *
	 * <p>화면의 주소(/changes 같은 것)는 파일이 아니다. 새로 고쳐도 화면이 뜨도록 화면의 첫 파일로 답한다 (D2 AD-257).
	 * API 와 운영 주소는 그렇게 답하지 않는다: 없으면 없다고 답한다. 파일의 이름으로 보이는 주소(마지막 마디에 점이 있다)도
	 * 없으면 없다고 답한다.
	 */
	@Override
	public void addResourceHandlers(ResourceHandlerRegistry registry) {
		if (this.webDirectory.isBlank()) {
			return;
		}
		String location = Path.of(this.webDirectory).toUri().toString();
		registry.addResourceHandler("/**")
			.addResourceLocations(location.endsWith("/") ? location : location + "/")
			// 찾은 결과를 기억해 두지 않는다. 화면의 주소는 끝없이 지어낼 수 있어, 기억해 두면 끝없이 쌓인다.
			.resourceChain(false)
			.addResolver(new PathResourceResolver() {
				@Override
				protected Resource getResource(String resourcePath, Resource base) throws IOException {
					Resource found = super.getResource(resourcePath, base);
					if (found != null || !isScreenAddress(resourcePath)) {
						return found;
					}
					return super.getResource("index.html", base);
				}
			});
	}

	/** 맨 위 주소(/)는 화면의 첫 파일로 넘긴다. 파일의 경로가 비어 있어 위의 길로는 가지 않는다. */
	@Override
	public void addViewControllers(ViewControllerRegistry registry) {
		if (!this.webDirectory.isBlank()) {
			registry.addViewController("/").setViewName("forward:/index.html");
		}
	}

	/** 화면의 주소로 볼 것인가. API 와 운영 주소, 파일의 이름으로 보이는 주소는 아니다. */
	static boolean isScreenAddress(String path) {
		// 대문자로 잘못 적은 것도 화면의 주소로 보지 않는다.
		String lower = path.toLowerCase(Locale.ROOT);
		if (lower.equals("api") || lower.startsWith("api/") || lower.equals("actuator") || lower.startsWith("actuator/")) {
			return false;
		}
		String last = path.substring(path.lastIndexOf('/') + 1);
		return !last.contains(".");
	}

	/** 모든 API 의 요청 앞뒤에 감사 기록을 남긴다. */
	@Override
	public void addInterceptors(InterceptorRegistry registry) {
		registry.addInterceptor(new AuditInterceptor(this.auditTrail.getObject())).addPathPatterns("/api/**");
	}

	@Bean
	RelationQuery relationQuery(DataSource dataSource) {
		return new RelationQuery(dataSource);
	}

	/** 관계 지도용 조회 (D2 AD-352). */
	@Bean
	RelationMapQuery relationMapQuery(DataSource dataSource) {
		return new RelationMapQuery(dataSource);
	}

	/** Pack 의 자료를 조회 시점으로 통째로 읽는 조회 (D2 AD-391). 제약의 위반을 보는 API 가 쓴다. */
	@Bean
	PackDataQuery packDataQuery(DataSource dataSource) {
		return new PackDataQuery(dataSource);
	}

	/** 같은 입력 자료의 두 판을 견준다 (카드 C-16, D2 AD-418). */
	@Bean
	com.altumlab.tabnit.link.EditionComparisons editionComparisons(DataSource dataSource) {
		return new com.altumlab.tabnit.link.EditionComparisons(dataSource);
	}

	/** 변동 이벤트를 읽는다. 목록의 API 가 쓴다 (카드 C-15, D2 AD-417). 판을 처리하는 쪽은 제 것을 따로 든다. */
	@Bean
	com.altumlab.tabnit.link.ChangeEvents changeEvents(DataSource dataSource) {
		return new com.altumlab.tabnit.link.ChangeEvents(dataSource);
	}

	/** 검증 질문을 지금의 저장소에 묻는다 (카드 E-23, D2 AD-422). */
	@Bean
	VerificationRuns verificationRuns(PackLoading packs, EditionRecords editions, RelationsController relations,
			RelationMapController relationMaps, AttributeValuesController attributeValues, ActionsController actions,
			EditionsController editionResults, tools.jackson.databind.ObjectMapper json) {
		return new VerificationRuns(packs, editions, relations, relationMaps, attributeValues, actions, editionResults, json);
	}

	/** 속성 값을 조회 시점으로 읽는 조회 (A-13). 속성 값의 시점 조회 API 가 쓴다 (카드 A-19, D2 AD-420). */
	@Bean
	com.altumlab.tabnit.core.AttributeValueQuery attributeValueQuery(DataSource dataSource) {
		return new com.altumlab.tabnit.core.AttributeValueQuery(dataSource);
	}

	/** Pack 의 전체 지도용 조회 (카드 A-20, D2 AD-419). */
	@Bean
	com.altumlab.tabnit.core.PackRelationMapQuery packRelationMapQuery(DataSource dataSource) {
		return new com.altumlab.tabnit.core.PackRelationMapQuery(dataSource);
	}

	/** 출발 개체로 영향을 묻는 조회가 쓴다 (D2 AD-429). 판을 처리할 때의 계산(EditionProcessing)은 제 것을 따로 든다. */
	@Bean
	com.altumlab.tabnit.core.ImpactQuery impactQuery(DataSource dataSource) {
		return new com.altumlab.tabnit.core.ImpactQuery(dataSource);
	}

	/** 두 개체 사이의 가장 짧은 경로를 찾는 조회 (카드 A-18, D2 AD-413). */
	@Bean
	com.altumlab.tabnit.core.RelationPathQuery relationPathQuery(DataSource dataSource) {
		return new com.altumlab.tabnit.core.RelationPathQuery(dataSource);
	}

	/** 개체를 글자로 찾는 조회 (카드 A-17, D2 AD-411). */
	@Bean
	com.altumlab.tabnit.core.EntitySearchQuery entitySearchQuery(DataSource dataSource) {
		return new com.altumlab.tabnit.core.EntitySearchQuery(dataSource);
	}

	/** 판을 투입하고 그 변동을 조치까지 잇는다 (D2 AD-233). */
	@Bean
	EditionProcessing editionProcessing(DataSource dataSource, Clock clock, MailDelivery mailDelivery,
			@Value("${spring.servlet.multipart.max-file-size:20MB}") DataSize maxFileSize) {
		// 파일 크기의 한도는 설정 하나로 정한다. 서버가 요청을 받을 때와 link 가 투입할 때 같은 값을 쓴다 (D7 5절).
		if (maxFileSize.toBytes() <= 0) {
			// "한도 없음"(-1)은 받지 않는다. 판의 원본을 저장소에 담으므로 한도가 반드시 있어야 한다.
			throw new IllegalStateException("spring.servlet.multipart.max-file-size 는 0 보다 커야 합니다: " + maxFileSize
					+ ". 올리는 파일 크기의 한도를 정해 다시 실행하세요 (예: 20MB).");
		}
		return new EditionProcessing(dataSource, clock, maxFileSize.toBytes(), mailDelivery);
	}

	@Bean
	EditionRecords editionRecords(DataSource dataSource) {
		return new EditionRecords(dataSource);
	}

	/**
	 * 변동 피드의 서명을 검증할 공개 열쇠 (카드 C-21, D2 AD-472, AD-497). Pack 의 서명의 열쇠와 따로 둔다: 피드를 보내는
	 * 쪽의 열쇠로 Pack 을 적재할 수 없고 그 반대도 안 된다. 적지 않으면 피드를 받지 않는다. 열쇠를 읽지 못하면 서버가 뜨지
	 * 않는다: 틀린 설정으로 서명을 보지 않은 채 돌지 않는다.
	 */
	@Bean
	ChangeFeedsController.TrustedKeys changeFeedKeys(@Value("${tabnit.feed-signature.public-keys:}") String publicKeys) {
		try {
			return new ChangeFeedsController.TrustedKeys(PackSignaturePolicy.of(publicKeys, false).trustedKeys());
		}
		catch (IllegalArgumentException e) {
			// 열쇠의 글을 읽는 것은 pack 의 것을 쓴다: 그 문구는 Pack 의 서명을 말한다. 어느 설정인지를 앞에 밝힌다.
			throw new IllegalStateException("설치 설정 tabnit.feed-signature.public-keys (변동 피드의 서명을 검증할 공개 열쇠)를"
					+ " 읽지 못했습니다. ECDSA P-256 의 공개 열쇠를 PEM 이나 그 안의 base64 로 적어야 합니다. 읽는 쪽이 알린 까닭: "
					+ e.getMessage(), e);
		}
	}

	// ── 화면의 백업과 복원 (카드 E-36, D2 AD-564) ──────────────────────────────────

	/** 백업 파일을 두는 폴더. 적지 않으면 화면의 백업을 쓸 수 없다 (설치 구성이 정한다). */
	@Bean
	BackupFiles backupFiles(@Value("${tabnit.backups.dir:}") String dir) {
		return new BackupFiles(dir == null || dir.isBlank() ? java.util.Optional.empty() : java.util.Optional.of(java.nio.file.Path.of(dir.strip())));
	}

	@Bean
	BackupsController.BackupSettings backupSettings(@Value("${tabnit.backups.restart-after-restore:false}") boolean restart,
			@Value("${tabnit.backups.max-upload-bytes:2147483648}") long maxUploadBytes) {
		if (maxUploadBytes < 1) {
			throw new IllegalStateException("설치 설정 tabnit.backups.max-upload-bytes 는 0 보다 커야 합니다: " + maxUploadBytes);
		}
		return new BackupsController.BackupSettings(restart, maxUploadBytes);
	}

	/**
	 * 앱의 데이터베이스에 pg_dump, pg_restore 로 붙는다. 주소와 로그인은 앱이 쓰는 연결의 것이다. 주소를 읽지 못하면 (PostgreSQL 의
	 * 주소 하나의 꼴이 아니다) 화면의 백업을 쓸 수 없다: 서버는 뜬다.
	 */
	@Bean
	BackupService backupService(DataSource dataSource, com.altumlab.tabnit.common.AuditLog audit, Clock clock, ZoneId installationZone,
			BackupFiles files, BackupsController.BackupSettings settings, org.springframework.beans.factory.ObjectProvider<PgTools> given,
			@Value("${tabnit.backups.pg-bin-dir:}") String binDir, @Value("${tabnit.backups.tool-timeout:30m}") java.time.Duration toolTimeout,
			@Value("${tabnit.version:}") String version, org.springframework.context.ConfigurableApplicationContext context,
			DocumentIntegration documents) {
		BackupService.Address address = null;
		if (files.configured() && dataSource instanceof com.zaxxer.hikari.HikariDataSource pool) {
			try {
				address = BackupService.Address.of(pool.getJdbcUrl(), pool.getUsername(), pool.getPassword());
			}
			catch (IllegalStateException e) {
				org.slf4j.LoggerFactory.getLogger(ApiConfiguration.class).warn("화면의 백업을 쓸 수 없습니다: {}", e.getMessage());
			}
		}
		PgTools tools = address == null ? null : given.getIfAvailable();
		if (address != null && tools == null) {
			tools = new ProcessPgTools(address, binDir, Math.max(1, toolTimeout.toSeconds()));
		}
		Runnable afterRestore = !settings.restartAfterRestore() ? null : () -> {
			// 답을 보낼 틈을 준 뒤에 끝낸다. 설치 구성이 앱을 다시 띄운다 (restart: unless-stopped).
			Thread exit = new Thread(() -> {
				try {
					Thread.sleep(2000);
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				System.exit(org.springframework.boot.SpringApplication.exit(context));
			}, "tabnit-restart-after-restore");
			exit.setDaemon(false);
			exit.start();
		};
		BackupService service = new BackupService(dataSource, address, files, tools, audit, clock, installationZone, version,
				settings.maxUploadBytes(), afterRestore);
		// 문서 통합을 켠 설치: 화면의 백업이 원문의 묶음을 곁에 만들고 화면의 복원이 푼다 (D2 AD-615).
		service.originals(documents.originals());
		return service;
	}

	@Bean
	com.altumlab.tabnit.link.UnreadableRows unreadableRows(DataSource dataSource) {
		return new com.altumlab.tabnit.link.UnreadableRows(dataSource);
	}

	@Bean
	com.altumlab.tabnit.link.QuarantinedRows quarantinedRows(DataSource dataSource) {
		return new com.altumlab.tabnit.link.QuarantinedRows(dataSource);
	}

	/** 등록이 끝내 막아 둔 관계의 대상과 파일에 맡기기 (카드 C-33). */
	@Bean
	com.altumlab.tabnit.link.RegisteredRelationEnds registeredRelationEnds(DataSource dataSource) {
		return new com.altumlab.tabnit.link.RegisteredRelationEnds(dataSource);
	}

	/** 남긴 판정 (카드 C-29). */
	@Bean
	com.altumlab.tabnit.link.QuarantineRules quarantineRules(DataSource dataSource) {
		return new com.altumlab.tabnit.link.QuarantineRules(dataSource);
	}

	/**
	 * 알림의 메일을 어떻게 다루는가 (D2 AD-508). 설치 설정 tabnit.mail.mock-delivery 가 true 이면 모의 발송이다: 알림마다
	 * 보낸 것으로 적는다. 실제 메일 서버로 보내는 길은 없다. 적지 않으면 보내지 않는다 (앞과 같다).
	 */
	@Bean
	MailDelivery mailDelivery(@Value("${tabnit.mail.mock-delivery:false}") boolean mockDelivery) {
		return mockDelivery ? MailDelivery.MOCK : MailDelivery.NONE;
	}

	@Bean
	ActionRecords actionRecords(DataSource dataSource) {
		return new ActionRecords(dataSource);
	}

	@Bean
	ActionDecisions actionDecisions(DataSource dataSource, MailDelivery mailDelivery, ChangeNotices changeNotices) {
		// 조치가 완료되면 규칙 관리자에게도 알린다 (D2 AD-560). 누구인지는 완료할 때마다 묻는다.
		return new ActionDecisions(dataSource, mailDelivery, changeNotices::completionWatchers);
	}

	@Bean
	com.altumlab.tabnit.rules.ActionNotifications actionNotifications(DataSource dataSource, MailDelivery mailDelivery) {
		return new com.altumlab.tabnit.rules.ActionNotifications(dataSource, mailDelivery);
	}

	/** 변동이 감지된 판의 알림과 완료의 알림을 누가 받는지 (카드 E-35, D2 AD-560). */
	@Bean
	ChangeNotices changeNotices(UserAccounts accounts, com.altumlab.tabnit.rules.ActionNotifications notifications) {
		return new ChangeNotices(accounts, notifications);
	}

	@Bean
	com.altumlab.tabnit.rules.ActionAssignments actionAssignments(DataSource dataSource, MailDelivery mailDelivery) {
		return new com.altumlab.tabnit.rules.ActionAssignments(dataSource, mailDelivery);
	}

	@Bean
	ActionViews actionViews(EntityViews entityViews) {
		return new ActionViews(entityViews);
	}

	/** 개체를 유형, 키, 표시 이름과 함께 옮긴다 (D2 AD-349). */
	@Bean
	EntityViews entityViews(EntityQuery entityQuery, DataSource dataSource, PackDefinitions packDefinitions) {
		return new EntityViews(entityQuery, new com.altumlab.tabnit.core.AttributeValueQuery(dataSource), packDefinitions);
	}

	@Bean
	com.altumlab.tabnit.pack.PackLoadRequests packLoadRequests(DataSource dataSource) {
		return new com.altumlab.tabnit.pack.PackLoadRequests(dataSource);
	}

	/** 섀도 평가의 기록 (카드 B-41, D2 AD-569). */
	@Bean
	com.altumlab.tabnit.rules.ShadowEvaluations shadowEvaluations(DataSource dataSource) {
		return new com.altumlab.tabnit.rules.ShadowEvaluations(dataSource);
	}

	/** 규칙의 작업 사본 (카드 B-38, D2 AD-566). */
	@Bean
	com.altumlab.tabnit.pack.RuleDrafts ruleDrafts(DataSource dataSource) {
		return new com.altumlab.tabnit.pack.RuleDrafts(dataSource);
	}

	@Bean
	com.altumlab.tabnit.pack.PackLoads packLoads(DataSource dataSource) {
		return new com.altumlab.tabnit.pack.PackLoads(dataSource);
	}

	/** 등록한 소스의 저장 (카드 C-23, D2 AD-489). */
	@Bean
	com.altumlab.tabnit.connect.Sources sources(DataSource dataSource) {
		return new com.altumlab.tabnit.connect.Sources(dataSource);
	}

	/**
	 * 소스의 연결 테스트. 비밀 값은 설치 설정에서 이름으로 찾는다: 환경 변수 {@code TABNIT_SOURCE_SECRET_} 뒤에 소스에 적은
	 * 이름을 붙인 것이다 (D2 AD-489). 앞말을 붙여서만 찾으므로 소스에 적은 이름으로 다른 설정 값 (데이터베이스의 비밀번호
	 * 같은 것)을 읽지 못한다. 값은 저장하지도 기록하지도 않는다.
	 */
	@Bean
	com.altumlab.tabnit.connect.ConnectionTester connectionTester(
			@Value("${tabnit.sources.connection-timeout:5s}") java.time.Duration timeout, com.altumlab.tabnit.connect.DatabaseTls tls) {
		return new com.altumlab.tabnit.connect.ConnectionTester(ApiConfiguration::sourceSecret, timeout, tls);
	}

	/**
	 * 데이터베이스의 소스에 붙을 때의 TLS (D2 AD-590, 카드 C-39). 정하지 않으면 앞과 같다 (PostgreSQL 은 드라이버의 기본,
	 * Oracle 은 평문). 틀린 값이면 뜨지 않는다.
	 */
	@Bean
	com.altumlab.tabnit.connect.DatabaseTls sourceDatabaseTls(@Value("${tabnit.sources.postgresql-sslmode:}") String sslMode,
			@Value("${tabnit.sources.postgresql-sslrootcert:}") String rootCert,
			@Value("${tabnit.sources.oracle-tcps:false}") boolean oracleTcps) {
		return new com.altumlab.tabnit.connect.DatabaseTls(sslMode, rootCert, oracleTcps);
	}

	/** 소스에서 표를 읽어 오는 것 (카드 C-24, D2 AD-492). 연결 테스트와 같은 비밀 값의 길과 제한 시간을 쓴다. */
	@Bean
	com.altumlab.tabnit.connect.TableCollector tableCollector(
			@Value("${tabnit.sources.connection-timeout:5s}") java.time.Duration timeout,
			@Value("${tabnit.sources.max-rows:200000}") int maxRows,
			@Value("${spring.servlet.multipart.max-file-size:20MB}") DataSize maxFileSize,
			@Value("${tabnit.sources.collection-timeout:60s}") java.time.Duration collectionTimeout,
			@Value("${tabnit.sources.max-concurrent-collections:2}") int maxConcurrent, com.altumlab.tabnit.connect.DatabaseTls tls) {
		// 읽는 크기의 한도는 판으로 받는 파일의 크기의 한도와 같다: 그보다 큰 것은 어차피 판이 되지 못한다.
		return new com.altumlab.tabnit.connect.TableCollector(ApiConfiguration::sourceSecret, timeout, maxRows, maxFileSize.toBytes(),
				collectionTimeout, maxConcurrent, tls);
	}

	/**
	 * 문서 통합 (30 기능 밖의 여섯째 묶음. 카드 M-03, D2 AD-592, AD-594). **기본은 꺼짐이다**: 꺼져 있으면 문서의 저장소도
	 * 원문을 둘 폴더도 만들지 않고, 문서의 주소는 404 로 답한다. 켜면 원문 보관을 정해야 뜬다 (지금은 서버 볼륨 하나다:
	 * 원문을 둘 폴더).
	 */
	@Bean
	DocumentIntegration documentIntegration(DataSource dataSource, @Value("${tabnit.documents.enabled:false}") boolean enabled,
			@Value("${tabnit.documents.volume-dir:}") String volumeDir) {
		if (!enabled) {
			return DocumentIntegration.off();
		}
		if (volumeDir == null || volumeDir.isBlank()) {
			throw new IllegalStateException("문서 통합을 켰는데 (tabnit.documents.enabled) 원문을 둘 폴더가 없습니다."
					+ " 설치 설정 tabnit.documents.volume-dir (환경 변수 TABNIT_DOCUMENTS_VOLUME_DIR)에 폴더의 경로를 적으세요.");
		}
		com.altumlab.tabnit.document.VolumeOriginalStore originals = new com.altumlab.tabnit.document.VolumeOriginalStore(
				java.nio.file.Path.of(volumeDir.strip()));
		return new DocumentIntegration(true, new com.altumlab.tabnit.document.Documents(dataSource, originals), originals);
	}

	/**
	 * 모델 자리 (AI 기능의 7-1: 앞의 6-8. 카드 M-14, N-02, D2 AD-608, AD-619). 문서 통합과 따로 켠다. 기본은 꺼짐이다:
	 * 꺼져 있으면 모델을 부르는 것을 만들지 않는다.
	 * 접속 키는 설치 설정에만 둔다 (설치한 서버에서는 소스의 비밀 값의 파일: 환경 변수 TABNIT_MODEL_API_KEY).
	 */
	@Bean
	ModelSlot modelSlot(@Value("${tabnit.model.enabled:false}") boolean enabled,
			@Value("${tabnit.model.base-url:}") String baseUrl, @Value("${tabnit.model.chat-model:}") String chatModel,
			@Value("${tabnit.model.embedding-model:}") String embeddingModel,
			@Value("${tabnit.model.api-key:}") String apiKey,
			@Value("${tabnit.model.timeout:60s}") java.time.Duration timeout,
			@Value("${tabnit.model.allow-sensitive:false}") boolean allowSensitive) {
		return ModelSlot.of(enabled, baseUrl, chatModel, embeddingModel, apiKey, timeout, allowSensitive);
	}

	/**
	 * AI 도우미 (기능 7-2 ~ 7-4, 카드 N-03, D2 AD-618, AD-622, AD-623). 모델 자리 위에 따로 켠다. 기본은 꺼짐이다.
	 */
	@Bean
	AssistantSlot assistantSlot(ModelSlot model, @Value("${tabnit.assistant.enabled:false}") boolean enabled,
			@Value("${tabnit.assistant.max-reads:8}") int maxReads,
			@Value("${tabnit.assistant.timeout:2m}") java.time.Duration timeout) {
		return AssistantSlot.of(enabled, model, maxReads, timeout);
	}

	/**
	 * 관계의 제안의 저장 (AI 기능의 7-5, 카드 N-06). 모듈 assist 의 테이블이다. 모델 자리가 꺼져 있으면 (기본) 이것을 부르는
	 * 주소가 모두 409 로 답해 읽지도 쓰지도 않는다.
	 */
	@Bean
	com.altumlab.tabnit.assist.RelationSuggestions relationSuggestions(DataSource dataSource) {
		return new com.altumlab.tabnit.assist.RelationSuggestions(dataSource);
	}

	/** 모델의 연결 제안에서 모델에 보내는 글의 한도 (카드 M-15, D2 AD-611). */
	@Bean
	DocumentSuggestionLimits documentSuggestionLimits(@Value("${tabnit.documents.suggestions.chunk-chars:12000}") int chunkChars,
			@Value("${tabnit.documents.suggestions.max-chars:400000}") int maxChars) {
		return new DocumentSuggestionLimits(chunkChars, maxChars);
	}

	/** 관계의 제안에서 모델에 보내고 받는 것의 한도 (카드 N-06, D2 AD-631). */
	@Bean
	RelationSuggestionLimits relationSuggestionLimits(
			@Value("${tabnit.relation-suggestions.max-entities-per-end:" + RelationSuggestionLimits.DEFAULT_MAX_ENTITIES_PER_END
					+ "}") int maxEntitiesPerEnd,
			@Value("${tabnit.relation-suggestions.chunk-chars:" + RelationSuggestionLimits.DEFAULT_CHUNK_CHARS + "}") int chunkChars,
			@Value("${tabnit.relation-suggestions.max-chars:" + RelationSuggestionLimits.DEFAULT_MAX_CHARS + "}") int maxChars,
			@Value("${tabnit.relation-suggestions.pasted-max-chars:" + RelationSuggestionLimits.DEFAULT_PASTED_MAX_CHARS
					+ "}") int pastedMaxChars,
			@Value("${tabnit.relation-suggestions.max-pairs-per-reply:" + RelationSuggestionLimits.DEFAULT_MAX_PAIRS_PER_REPLY
					+ "}") int maxPairsPerReply) {
		return new RelationSuggestionLimits(maxEntitiesPerEnd, chunkChars, maxChars, pastedMaxChars, maxPairsPerReply);
	}

	/** 문서 통합의 Pack 의 선언을 문서 모듈과 Pack 의 정의 사이에서 잇는다 (카드 M-05, D6 9-1절). */
	@Bean
	DocumentBindings documentBindings(DocumentIntegration integration, com.altumlab.tabnit.core.EntitySearchQuery entitySearchQuery,
			com.altumlab.tabnit.core.AttributeValueQuery attributeValueQuery) {
		return new DocumentBindings(integration, entitySearchQuery, attributeValueQuery);
	}

	/** 문서가 낡았는가를 엔진의 자료에서 본다 (카드 M-07, D3 8-1절 "낡은 문서"). */
	@Bean
	DocumentStaleness documentStaleness(com.altumlab.tabnit.core.AttributeValueQuery attributeValueQuery, DataSource dataSource) {
		return new DocumentStaleness(attributeValueQuery, new com.altumlab.tabnit.core.RelationQuery(dataSource));
	}

	/** 문서의 개정을 확정해 판으로 넘긴다 (카드 M-06, D3 8-1절). */
	@Bean
	DocumentConfirmations documentConfirmations(DocumentIntegration integration, com.altumlab.tabnit.pack.PackDefinitions packDefinitions,
			DocumentBindings documentBindings, EditionProcessing processing, EditionRecords editionRecords,
			com.altumlab.tabnit.core.EntityQuery entityQuery, Clock clock) {
		return new DocumentConfirmations(integration, packDefinitions, documentBindings, processing, editionRecords, entityQuery, clock);
	}

	/** 수집의 이력과 소스마다 마지막으로 읽은 표 (카드 C-26, D2 AD-499). */
	@Bean
	com.altumlab.tabnit.connect.CollectionRuns collectionRuns(DataSource dataSource) {
		return new com.altumlab.tabnit.connect.CollectionRuns(dataSource);
	}

	/** 소스 하나의 수집을 돌리는 일. 예약이 돌리는 것과 사람이 지금 돌리는 것이 함께 쓴다. */
	@Bean
	SourceCollectionRuns sourceCollectionRuns(com.altumlab.tabnit.connect.TableCollector collector,
			com.altumlab.tabnit.connect.CollectionRuns runs, com.altumlab.tabnit.pack.PackDefinitions packs,
			EditionsController editions, AuditLog auditLog, ZoneId installationZone) {
		return new SourceCollectionRuns(collector, runs, packs, editions, auditLog, installationZone);
	}

	/**
	 * 예약한 수집을 돌리는 일꾼. 예약을 보는 주기는 설치 설정 tabnit.sources.schedule-tick 이다 (기본 30초. 0 이면 일꾼을
	 * 띄우지 않아 예약이 돌지 않는다). 지금 시각은 서버의 시계에서 읽어 넘긴다.
	 */
	@Bean
	SourceCollectionScheduler sourceCollectionScheduler(com.altumlab.tabnit.connect.Sources sources, SourceCollectionRuns runs,
			Clock clock, @Value("${tabnit.sources.schedule-tick:30s}") java.time.Duration tick, ZoneId installationZone,
			BackupService backups) {
		SourceCollectionScheduler scheduler = new SourceCollectionScheduler(sources, runs, clock, tick, installationZone);
		scheduler.pausedBy(backups.activity());
		return scheduler;
	}

	/**
	 * 환경 변수에서 읽고, 없으면 JVM 의 시스템 속성에서 읽는다 (시험과, 환경 변수를 줄 수 없는 실행). 값을 글자 그대로
	 * 읽는다: 설정 값을 푸는 길 (자리 표시자 풀이)을 거치지 않으므로 값에 <code>${</code> 가 있어도 달라지거나 오류의
	 * 문구에 실리지 않는다.
	 */
	private static java.util.Optional<com.altumlab.tabnit.connect.SourceSecret> sourceSecret(String name) {
		String value = setting(SOURCE_SECRET_PREFIX + name);
		if (value == null) {
			return java.util.Optional.empty();
		}
		// 그 값을 보낼 수 있는 곳. 값의 이름 뒤에 _TARGET 을 붙인 것이다. 없으면 어디에도 보내지 않는다 (connect 가 정한다).
		return java.util.Optional.of(new com.altumlab.tabnit.connect.SourceSecret(value, setting(SOURCE_SECRET_PREFIX + name + "_TARGET")));
	}

	private static String setting(String key) {
		String value = System.getenv(key);
		return value != null ? value : System.getProperty(key);
	}

	@Bean
	PackDefinitions packDefinitions(DataSource dataSource) {
		return new PackDefinitions(dataSource);
	}

	@Bean
	EntityQuery entityQuery(DataSource dataSource) {
		return new EntityQuery(dataSource);
	}

}
