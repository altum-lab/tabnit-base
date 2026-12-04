package com.altumlab.tabnit.api;

import com.altumlab.tabnit.core.EntityRef;
import com.altumlab.tabnit.core.NewRelation;
import com.altumlab.tabnit.core.Provenance;
import com.altumlab.tabnit.core.RelationStore;
import com.altumlab.tabnit.core.ValidityPeriod;
import java.time.Instant;
import java.time.LocalDate;
import javax.sql.DataSource;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * 화면 흐름 시험(web/tests)이 보는 지어낸 자료. 시험용 실행(bootTestRun)에서만 넣는다.
 *
 * <p>이 클래스는 시험 쪽 코드라 배포물에 들어가지 않는다. 관계 조회 화면의 자료는 core 에 직접 넣은 지어낸 값이고
 * 어느 Pack 의 것도 아니다. 변동 감지 화면의 자료는 시험용 Pack 의 사본을 적재해 둔다.
 */
@TestConfiguration(proxyBeanMethods = false)
class E2eSeedData {

	/** 기록한 때는 밖에서 받아 넘기는 값이다. 시험 자료에서는 고정한다. */
	private static final Instant RECORDED_AT = Instant.parse("2026-01-01T00:00:00Z");

	private static final String PACK = "e2e";

	/** 화면 시험(web/tests/changes.spec.ts)이 고르는 Pack 의 식별자. */
	private static final String CHANGES_PACK = "e2e-changes";

	/** 품질 게이트의 화면 시험 (web/tests/quarantine.spec.ts)이 고르는 Pack 의 식별자 (카드 C-22). */
	private static final String QUALITY_PACK = "e2e-quality";

	/** 소스에서 읽어 오는 화면 시험이 쓰는 Pack (카드 C-24). */
	private static final String COLLECT_PACK = "e2e-collect";

	/** 화면 시험(web/tests/actions.spec.ts)이 조치를 읽는 Pack 의 식별자. */
	private static final String ACTIONS_PACK = "e2e-actions";

	/** 화면 시험(web/tests/unprocessed.spec.ts)이 처리에 실패한 변동을 읽는 Pack 의 식별자. */
	private static final String FAILED_PACK = "e2e-failed";

	/** 그 Pack 에 올리는 판. 입력 자료, 파일, 적용일. 시험용 Pack 의 시나리오의 차례다. */
	private static final String[][] ACTIONS_EDITIONS = { { "program", "program-v1.csv", "2026-01-01" },
			{ "guideline", "guideline-v1.csv", "2026-01-01" },
			{ "guideline-program", "guideline-program-v1.csv", "2026-01-01" },
			{ "partner-health", "partner-health-v1.csv", "2026-01-01" },
			{ "partner-private", "partner-private-v1.csv", "2026-01-01" }, { "team", "team-v1.csv", "2026-01-01" },
			{ "guideline", "guideline-v2.csv", "2026-03-01" },
			{ "guideline-program", "guideline-program-v2.csv", "2026-03-01" } };

	private static final String COMPARE_PACK = "e2e-compare";

	private static final String[][] COMPARE_EDITIONS = { { "program", "program-v1.csv", "2026-01-01" },
			{ "guideline", "guideline-v1.csv", "2026-01-01" }, { "guideline", "guideline-v2.csv", "2026-03-01" },
			{ "guideline", "guideline-v3.csv", "2026-05-01" } };

	private static final String WIDE_PACK = "e2e-wide";

	/** 적재 이력을 보는 Pack. 두 번 적재되어 있다. */
	private static final String HISTORY_PACK = "e2e-history";

	/** 앞의 적재로 되돌려 보는 Pack (카드 B-36). 두 번 적재되어 있다: 둘째는 개체 유형의 이름표 하나를 고친 것이다. */
	private static final String ROLLBACK_PACK = "e2e-rollback";

	/** 서버의 Pack 폴더에 놓이고, 제 시나리오의 판만 차례대로 올린 Pack. 검증 질문이 모두 통과한다 (E-23). */
	static final String VERIFIED_PACK = "e2e-verified";

	/**
	 * 시연의 S5 (품질 게이트)를 화면으로 지나가는 시험이 쓸 Pack (web/tests/demo-quality-gate.spec.ts, D2 AD-548, AD-550):
	 * 제조 안전 Pack 의 사본에 물질안전자료의 격리의 기준 0.85 를 적고, 그 시나리오의 판을 차례대로 모두 올린 것이다.
	 */
	private static final String DEMO_QUALITY_PACK = "e2e-demo-s5";

	private static final java.util.regex.Pattern SCENARIO_STEP = java.util.regex.Pattern.compile(
			"inputSource:\\s*([^,\\s]+)\\s*,\\s*file:\\s*([^,\\s]+)\\s*,\\s*effectiveDate:\\s*(\\d{4}-\\d{2}-\\d{2})");

	private static final Provenance SRC_1 = new Provenance("src", 1);

	@Bean
	ApplicationRunner e2eSeed(DataSource dataSource, EditionProcessing processing,
			com.altumlab.tabnit.common.UserAccounts accounts) {
		return args -> {
			// 화면 시험이 로그인하는 사용자 (web/tests/fixtures.ts). 아이디와 비밀번호는 지어낸 시험용 값이다.
			accounts.create("e2e-officer", "지어낸-화면-시험-비밀번호-1", TestRoles.OFFICER, RECORDED_AT);
			accounts.create("e2e-admin", "지어낸-화면-시험-비밀번호-2", TestRoles.ADMIN, RECORDED_AT);

			RelationStore store = new RelationStore(dataSource);

			// D3 5절의 예시와 같은 모양: 기준 날짜에 따라 유효한 관계가 달라진다.
			EntityRef ga = entity(store, "ga");
			relation(store, ga, entity(store, "na"), "R", "2026-03-01", "2026-06-01");
			relation(store, ga, entity(store, "da"), "R", "2026-06-01", null);
			relation(store, ga, entity(store, "ra"), "R", "2026-01-01", "2026-03-01");

			// 순서를 보는 자료: 관계 유형, 상대 개체, 관계 식별자 순. 넣는 순서는 일부러 섞는다.
			EntityRef me = entity(store, "me");
			EntityRef x = entity(store, "x");
			EntityRef y = entity(store, "y");
			relation(store, me, y, "b-type", "2020-01-01", null);
			relation(store, me, y, "a-type", "2020-01-01", null);
			relation(store, x, me, "a-type", "2020-01-01", null);
			relation(store, me, x, "a-type", "2020-01-01", null);

			// 관계가 하나도 없는 개체.
			entity(store, "alone");
			// 나눠 주기를 보는 자료: 관계가 한 쪽(50개)을 넘는 개체. 넣는 순서는 일부러 섞는다 (7 은 60 과 서로소다).
			EntityRef many = entity(store, "many");
			for (int i = 0; i < 60; i++) {
				relation(store, many, entity(store, String.format("m%02d", (i * 7) % 60)), "R", "2020-01-01", null);
			}
			// 관계 지도가 잘리는 것을 보는 자료 (D-08): 이웃이 지도의 한도(200개)를 넘는 개체.
			EntityRef crowd = entity(store, "crowd");
			for (int i = 0; i < 250; i++) {
				relation(store, crowd, entity(store, String.format("c%03d", i)), "R", "2020-01-01", null);
			}
			// 변동 감지 화면의 시험이 판을 올릴 Pack: 시험용 Pack 의 사본이다. 판은 시험이 화면으로 올린다.
			PackCopies.load(dataSource, java.nio.file.Files.createTempDirectory("tabnit-e2e-pack"), CHANGES_PACK, text -> text);
			// 품질 게이트의 화면 시험 (카드 C-22)이 쓸 Pack: 운영지침 목록에 격리의 기준 0.85 를 적은 사본이다.
			PackCopies.load(dataSource, java.nio.file.Files.createTempDirectory("tabnit-e2e-pack"), QUALITY_PACK,
					text -> text.replace("tabnit:inputSourceId \"guideline\" ;",
							"tabnit:inputSourceId \"guideline\" ;\n    tabnit:qualityThreshold 0.85 ;"));
			// 소스에서 읽어 오는 화면 시험 (카드 C-24)이 쓸 Pack 과 "밖의 데이터베이스". 밖의 데이터베이스는 이 시험용
			// PostgreSQL 안의 다른 스키마이고, 읽기만 하는 사용자로 붙는다. 표는 시험용 Pack 의 예시 입력 파일과 같은 행이다.
			// 비밀 값과 그것을 보낼 곳은 설치 설정에 두듯 시스템 속성으로 넣는다. 이름과 값은 모두 지어낸 것이다.
			// 입력 자료 guideline 의 매핑만 JSON 을 받게 고친다: REST API 의 소스에서 읽어 오는 시험 (카드 C-25)이 쓴다.
			PackCopies.load(dataSource, java.nio.file.Files.createTempDirectory("tabnit-e2e-pack"), COLLECT_PACK,
					text -> text.contains("tabnit:inputSourceId \"guideline\" ;")
							? text.replace("tabnit:fileFormat tabnit:Csv ;", "tabnit:fileFormat tabnit:Json ;") : text);
			org.springframework.jdbc.core.JdbcTemplate external = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
			external.execute("create schema e2e_ext");
			external.execute("create table e2e_ext.program (\"사업코드\" text, \"사업명\" text, \"운영여부\" text, \"연간목표인원\" text,"
					+ " \"연계사업코드\" text)");
			external.update("insert into e2e_ext.program values ('P-03', '검진 지원', '아니오', '500', 'P-01'),"
					+ " ('P-01', '방문 건강 관리', '예', '1,200', 'P-02'), ('P-02', '감염병 대응 교육', '예', '300', '')");
			external.execute("create role e2e_reader login password '지어낸-읽기-전용-비밀번호-24'");
			external.execute("grant usage on schema e2e_ext to e2e_reader");
			external.execute("grant select on e2e_ext.program to e2e_reader");
			java.net.URI address;
			try (java.sql.Connection connection = dataSource.getConnection()) {
				// jdbc:postgresql://호스트:포트/데이터베이스
				address = java.net.URI.create(connection.getMetaData().getURL().substring("jdbc:".length()).split("\\?")[0]);
			}
			System.setProperty("TABNIT_SOURCE_SECRET_E2E_EXT", "지어낸-읽기-전용-비밀번호-24");
			System.setProperty("TABNIT_SOURCE_SECRET_E2E_EXT_TARGET", "postgresql://" + address.getHost() + ":" + address.getPort());
			new com.altumlab.tabnit.connect.Sources(dataSource).register(com.altumlab.tabnit.connect.SourceDefinition
				.database(COLLECT_PACK, "e2e-program-table", com.altumlab.tabnit.connect.DatabaseKind.POSTGRESQL, address.getHost(),
						address.getPort(), address.getPath().substring(1), "e2e_ext.program", "e2e_reader", "E2E_EXT", "program")
				.withOrderColumns(java.util.List.of("사업코드")), RECORDED_AT);
			// "밖의 REST API": 이 시험용 서버 안에서 따로 띄운 작은 HTTP 서버다. 표 모양의 JSON 을 답한다. 인터넷을 부르지 않는다.
			com.sun.net.httpserver.HttpServer externalApi = com.sun.net.httpserver.HttpServer
				.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
			byte[] guidelines = ("[\n  {\"지침번호\": \"G-01\", \"제목\": \"방문 건강 관리 운영 기준\", \"점검주기일\": \"30\"},\n"
					+ "  {\"지침번호\": \"G-02\", \"제목\": \"감염병 대응 교육 운영 기준\", \"점검주기일\": \"90\"}\n]\n")
				.getBytes(java.nio.charset.StandardCharsets.UTF_8);
			externalApi.createContext("/guidelines", exchange -> {
				exchange.sendResponseHeaders(200, guidelines.length);
				exchange.getResponseBody().write(guidelines);
				exchange.close();
			});
			externalApi.setExecutor(task -> {
				Thread thread = new Thread(task, "e2e-external-api");
				thread.setDaemon(true);
				thread.start();
			});
			externalApi.start();
			new com.altumlab.tabnit.connect.Sources(dataSource).register(com.altumlab.tabnit.connect.SourceDefinition.restApi(COLLECT_PACK,
					"e2e-guideline-api", "http://127.0.0.1:" + externalApi.getAddress().getPort() + "/guidelines", null, "guideline"),
					RECORDED_AT);
			// 조치 화면의 시험이 읽을 Pack: 시험용 Pack 의 사본에 그 시나리오의 판을 차례로 올려 조치까지 만들어 둔다.
			// 화면 시험은 이 Pack 의 조치를 읽기만 한다 (확정과 보류의 시험은 위의 Pack 에 새 판을 올려 만든 조치로 한다).
			java.nio.file.Path actionsPack = PackCopies.load(dataSource,
					java.nio.file.Files.createTempDirectory("tabnit-e2e-pack"), ACTIONS_PACK, text -> text);
			for (String[] edition : ACTIONS_EDITIONS) {
				processing.submit(ACTIONS_PACK, edition[0], edition[1],
						java.nio.file.Files.readAllBytes(actionsPack.resolve("data/" + edition[1])),
						java.time.LocalDate.parse(edition[2]));
			}
			// 두 판의 비교의 시험이 읽을 Pack (C-16, web/tests/edition-comparison.spec.ts): 같은 입력 자료의 판이 셋이다.
			// 이웃하지 않은 두 판(첫째와 셋째)을 견줄 수 있다. 화면 시험은 읽기만 한다.
			java.nio.file.Path comparePack = PackCopies.load(dataSource,
					java.nio.file.Files.createTempDirectory("tabnit-e2e-pack"), COMPARE_PACK, text -> text);
			for (String[] edition : COMPARE_EDITIONS) {
				processing.submit(COMPARE_PACK, edition[0], edition[1],
						java.nio.file.Files.readAllBytes(comparePack.resolve("data/" + edition[1])),
						java.time.LocalDate.parse(edition[2]));
			}
			// 전체 지도가 유형별로 묶이는 것을 보는 Pack (A-20, web/tests/pack-map.spec.ts): 시험용 Pack 의 사본에
			// 이어진 개체가 지도의 한도(200개)를 넘도록 지어낸 개체와 관계를 넣는다 (유형은 그 Pack 의 정의에 있는 것이다). 화면 시험은 읽기만 한다.
			// 적재 이력을 보는 Pack (B-30, web/tests/pack-definition.spec.ts): 처음 적재한 뒤 이름표와 규칙 하나의 기한을
			// 고쳐 버전을 올려 다시 적재한다. 화면 시험은 읽기만 한다.
			java.nio.file.Path historyDir = java.nio.file.Files.createTempDirectory("tabnit-e2e-pack");
			com.altumlab.tabnit.pack.PackLoader historyLoader = new com.altumlab.tabnit.pack.PackLoader(dataSource);
			historyLoader.load(PackCopies.copyInto(historyDir, HISTORY_PACK, text -> text), RECORDED_AT, null, "e2e-admin");
			historyLoader.load(
					PackCopies.copyInto(historyDir, HISTORY_PACK,
							text -> text.replace("시험용 Pack: 공공의료", "고친 시험용 Pack: 공공의료")
								.replace("tabnit:dueInDays 14 .", "tabnit:dueInDays 21 .")),
					RECORDED_AT.plusSeconds(3600), null, "e2e-admin");
			java.nio.file.Path rollbackDir = java.nio.file.Files.createTempDirectory("tabnit-e2e-pack");
			historyLoader.load(PackCopies.copyInto(rollbackDir, ROLLBACK_PACK, text -> text), RECORDED_AT, null, "e2e-admin");
			historyLoader.load(
					PackCopies.copyInto(rollbackDir, ROLLBACK_PACK,
							text -> text.replace("rdfs:label \"운영지침\"", "rdfs:label \"운영지침 (고침)\"")),
					RECORDED_AT.plusSeconds(3600), null, "e2e-admin");
			PackCopies.load(dataSource, java.nio.file.Files.createTempDirectory("tabnit-e2e-pack"), WIDE_PACK, text -> text);
			EntityRef wideHub = new EntityRef(WIDE_PACK, "전담팀", "made-hub");
			store.saveEntity(wideHub, RECORDED_AT);
			for (int i = 0; i < 230; i++) {
				EntityRef leaf = new EntityRef(WIDE_PACK, "민간기관", String.format("made-leaf-%03d", i));
				store.saveEntity(leaf, RECORDED_AT);
				store.saveRelation(new NewRelation(wideHub, leaf, "made-of",
						new ValidityPeriod(java.time.LocalDate.parse("2020-01-01"), null), SRC_1), RECORDED_AT);
			}
			// 검증 질문을 화면에서 돌리는 시험이 읽을 Pack (E-23, web/tests/verification.spec.ts): 서버의 Pack 폴더에 놓인
			// 사본을 적재하고, 그 사본의 시나리오(questions/S-01.yaml 의 steps)의 판을 적힌 차례대로 올린다. 그 뒤로 판을 더
			// 올리지 않는다: 저장소의 판이 시나리오와 꼭 같아야 질문을 묻는다 (D2 AD-422).
			String packsDirectory = System.getProperty("tabnit.packs-dir");
			if (packsDirectory != null && java.nio.file.Files.isDirectory(java.nio.file.Path.of(packsDirectory, VERIFIED_PACK))) {
				java.nio.file.Path verified = java.nio.file.Path.of(packsDirectory, VERIFIED_PACK);
				new com.altumlab.tabnit.pack.PackLoader(dataSource).load(verified, RECORDED_AT);
				java.util.regex.Matcher step = SCENARIO_STEP.matcher(java.nio.file.Files
					.readString(verified.resolve("questions/S-01.yaml"), java.nio.charset.StandardCharsets.UTF_8));
				while (step.find()) {
					java.nio.file.Path file = verified.resolve(step.group(2).trim());
					processing.submit(VERIFIED_PACK, step.group(1).trim(), file.getFileName().toString(),
							java.nio.file.Files.readAllBytes(file), java.time.LocalDate.parse(step.group(3)));
				}
			}
			// 시연의 S5 를 화면으로 지나가는 시험이 쓸 Pack: 제조 안전 Pack 의 사본 (식별자만 바꾼다)에 격리의 기준을 적어
			// 적재하고 시나리오의 판을 모두 올린다. 결함 파일은 그 시험이 화면에서 올린다.
			java.nio.file.Path demoSource = java.nio.file.Path.of("../../packs/manufacturing-safety");
			java.nio.file.Path demoPack = java.nio.file.Files.createTempDirectory("tabnit-e2e-demo").resolve(DEMO_QUALITY_PACK);
			String thresholdAt = "tabnit:inputSourceId \"safety-sheet\" ;";
			try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.walk(demoSource)) {
				for (java.nio.file.Path file : files.sorted().toList()) {
					java.nio.file.Path target = demoPack.resolve(demoSource.relativize(file).toString());
					if (java.nio.file.Files.isDirectory(file)) {
						java.nio.file.Files.createDirectories(target);
					}
					else if (file.toString().endsWith(".ttl")) {
						java.nio.file.Files.writeString(target,
								java.nio.file.Files.readString(file, java.nio.charset.StandardCharsets.UTF_8)
									.replace("manufacturing-safety", DEMO_QUALITY_PACK)
									.replace(thresholdAt, thresholdAt + "\n    tabnit:qualityThreshold 0.85 ;"),
								java.nio.charset.StandardCharsets.UTF_8);
					}
					else {
						java.nio.file.Files.copy(file, target);
					}
				}
			}
			new com.altumlab.tabnit.pack.PackLoader(dataSource).load(demoPack, RECORDED_AT);
			java.util.regex.Matcher demoStep = SCENARIO_STEP.matcher(java.nio.file.Files
				.readString(demoPack.resolve("questions/S-01.yaml"), java.nio.charset.StandardCharsets.UTF_8));
			while (demoStep.find()) {
				java.nio.file.Path file = demoPack.resolve(demoStep.group(2).trim());
				processing.submit(DEMO_QUALITY_PACK, demoStep.group(1).trim(), file.getFileName().toString(),
						java.nio.file.Files.readAllBytes(file), java.time.LocalDate.parse(demoStep.group(3)));
			}
			// 시연 리허설(D-10, web/tests/rehearsal.spec.ts)이 화면으로 판을 올릴 두 예시 Pack. 정의만 적재한다:
			// 판은 그 시험이 시나리오의 차례대로 화면에서 올린다.
			for (String example : java.util.List.of("manufacturing-safety", "retirement-pension")) {
				new com.altumlab.tabnit.pack.PackLoader(dataSource).load(java.nio.file.Path.of("../../packs", example),
						RECORDED_AT);
			}
			// 처리되지 않은 변동의 시험이 읽을 Pack: 규칙 하나의 기한을 날짜로 담을 수 없게 고친 사본이다.
			// 그 규칙에 걸리는 변동이 실패로 남는다. 고치지 않으므로 다시 처리해도 다시 실패한다: 시험을 되풀이할 수 있다.
			PackCopies.requireUnstorableDueDate();
			java.nio.file.Path failedPack = PackCopies.load(dataSource,
					java.nio.file.Files.createTempDirectory("tabnit-e2e-pack"), FAILED_PACK,
					PackCopies::unstorableDueDate);
			for (String[] edition : ACTIONS_EDITIONS) {
				processing.submit(FAILED_PACK, edition[0], edition[1],
						java.nio.file.Files.readAllBytes(failedPack.resolve("data/" + edition[1])),
						java.time.LocalDate.parse(edition[2]));
			}
		};
	}

	/** 화면 시험이 적재할 Pack 의 폴더: 문제없는 것, 경고가 나오는 것, 틀린 것. 모두 시험용 Pack 의 사본이다. */
	static final String LOADABLE_PACK = "e2e-loadable";

	static final String WARNING_PACK = "e2e-warning";

	static final String BROKEN_PACK = "e2e-broken";

	/**
	 * 시험용 서버의 Pack 폴더를 임시 폴더에 만든다 (설치 설정 tabnit.packs-dir 로 쓴다). 적재하지는 않는다:
	 * 화면 시험이 관리자로 골라 적재한다 (web/tests/pack-loading.spec.ts).
	 */
	static java.nio.file.Path preparePacksDirectory() {
		try {
			java.nio.file.Path directory = java.nio.file.Files.createTempDirectory("tabnit-e2e-packs-dir").toRealPath();
			PackCopies.copyInto(directory, LOADABLE_PACK, text -> text);
			// 검증 질문을 화면에서 돌리는 시험이 읽을 Pack (E-23). 적재와 시나리오의 판은 시험용 실행이 넣는다 (e2eSeed).
			PackCopies.copyInto(directory, VERIFIED_PACK, text -> text);
			// 적재는 되지만 뜻대로 걸리지 않을 수 있는 규칙 하나를 더한다: 경고가 하나 나온다 (D2 AD-323).
			String more = """

					ex:규칙-0009 a tabnit:Rule ; tabnit:ruleNo "0009" ; rdfs:label "경고가 나오는 규칙" ; tabnit:priority 9 ;
					    tabnit:appliesTo tabnit:ImpactTarget ; tabnit:targetType ex:의료사업 ;
					    tabnit:condition [ tabnit:subject tabnit:ChangeTarget ; tabnit:property ex:점검주기일 ;
					                       tabnit:operator tabnit:LessThanOrEqual ; tabnit:value 30 ] ;
					    tabnit:actionText "할 일" ; tabnit:dueInDays 1 .
					""";
			PackCopies.copyInto(directory, WARNING_PACK, text -> text.contains("a tabnit:Rule") ? text + more : text);
			// Pack 의 머리에 모르는 항목을 적는다: 검증에서 거부된다.
			PackCopies.copyInto(directory, BROKEN_PACK,
					text -> text.replace("tabnit:defaultMaxDepth 3", "tabnit:noSuchThing 3"));
			return directory;
		}
		catch (java.io.IOException e) {
			throw new java.io.UncheckedIOException("시험용 서버의 Pack 폴더를 만들지 못했습니다", e);
		}
	}

	private static EntityRef entity(RelationStore store, String key) {
		EntityRef ref = new EntityRef(PACK, "T", key);
		store.saveEntity(ref, RECORDED_AT);
		return ref;
	}

	private static void relation(RelationStore store, EntityRef source, EntityRef target, String type, String from,
			String to) {
		ValidityPeriod period = new ValidityPeriod(LocalDate.parse(from), to == null ? null : LocalDate.parse(to));
		store.saveRelation(new NewRelation(source, target, type, period, SRC_1), RECORDED_AT);
	}

}
