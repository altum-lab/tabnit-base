package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditRecord;
import com.altumlab.tabnit.connect.CollectionRun;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 카드 C-26 수용 기준: 예약한 때에 수집이 돈다. 바뀐 것만 변경 묶음으로 들어온다. 수집의 이력 (때, 건수, 결과)이 남는다.
 * 같은 것을 두 번 돌려도 결과가 같다. 지금 시각은 밖에서 받는다 (D7 "수집의 예약과 증분", D2 AD-499).
 *
 * <p>밖의 데이터베이스는 시험의 PostgreSQL 컨테이너다: 시험용 Pack 의 예시 입력 파일의 행을 옮긴 표를 둔다. 예약을 보는
 * 일꾼은 꺼 두고 (설치 설정), 시험이 지금 시각을 주어 직접 돌린다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ScheduledCollectionApiTests {

	private static final RequestPostProcessor OPERATOR = user("sch-operator").roles("SYSTEM_OPERATOR");

	private static final RequestPostProcessor DATA_MANAGER = user("sch-data").roles("DATA_MANAGER");

	private static final RequestPostProcessor OFFICER = user("sch-officer").roles("FIELD_OFFICER");

	private static final String SECRET = "TABNIT_SOURCE_SECRET_";

	/** 설치 설정의 시간대 (Asia/Seoul)에서 2026-03-01 낮이다. */
	private static final Instant MARCH = Instant.parse("2026-03-01T03:00:00Z");

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	AuditLog audit;

	@Autowired
	PostgreSQLContainer postgres;

	@Autowired
	SourceCollectionScheduler scheduler;

	@TempDir
	Path temp;

	MockMvc mvc;

	JdbcTemplate jdbc;

	@DynamicPropertySource
	static void settings(DynamicPropertyRegistry registry) {
		// 예약을 보는 일꾼을 띄우지 않는다: 시험이 때를 주어 직접 돌린다.
		registry.add("tabnit.sources.schedule-tick", () -> "0s");
	}

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		this.jdbc = new JdbcTemplate(this.dataSource);
		this.jdbc.execute("create schema if not exists c26api");
		String target = "postgresql://" + this.postgres.getHost() + ":" + this.postgres.getMappedPort(5432);
		System.setProperty(SECRET + "SCH_DB", this.postgres.getPassword());
		System.setProperty(SECRET + "SCH_DB_TARGET", target);
		System.setProperty(SECRET + "SCH_DB_WRONG", "wrong-made-up-secret-26");
		System.setProperty(SECRET + "SCH_DB_WRONG_TARGET", target);
		// 다른 시험이 남긴 소스의 예약이 이 시험에서 돌지 않게, 예약을 모두 지운다 (이 시험의 것은 시험마다 다시 적는다).
		// (예약의 열이 늘어 함께 비운다: 카드 C-36, V48 의 제약.)
		this.jdbc.update("""
				update connect_source
				   set schedule_minutes = null, scheduled_by = null, schedule_kind = null, schedule_weekday = null,
				       schedule_hour = null, schedule_minute = null, scheduled_at = null
				 where schedule_kind is not null
				""");
	}

	@AfterEach
	void clearSecrets() {
		for (String name : new String[] { "SCH_DB", "SCH_DB_TARGET", "SCH_DB_WRONG", "SCH_DB_WRONG_TARGET" }) {
			System.clearProperty(SECRET + name);
		}
	}

	// ── 수용 기준 ───────────────────────────────────────────────────

	@Test
	void 예약한_때에_수집이_돌고_바뀐_것만_변경_묶음으로_들어오며_이력이_남는다() throws Exception {
		String byFile = "sch-file";
		String bySource = "sch-source";
		Path pack = PackCopies.load(this.dataSource, this.temp.resolve("a"), byFile, text -> text);
		PackCopies.load(this.dataSource, this.temp.resolve("b"), bySource, text -> text);
		tableFrom("program_inc", pack.resolve("data/program-v1.csv"));
		String sourceId = register(sourceBody(bySource, "program-table", "program_inc", "SCH_DB"));
		schedule(sourceId, "60", DATA_MANAGER).andExpect(status().isOk())
			.andExpect(jsonPath("$.scheduleMinutes").value(60))
			.andExpect(jsonPath("$.scheduledBy").value("sch-data"));
		this.mvc.perform(get("/api/v1/sources").param("packId", bySource).with(OFFICER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.sources[0].scheduleMinutes").value(60))
			.andExpect(jsonPath("$.sources[0].scheduledBy").value("sch-data"));

		// 첫 판: 사람이 읽어 온다 (전체 판). 이것이 그 소스에서 마지막으로 읽은 표가 된다.
		upload(byFile, "2026-01-01", pack.resolve("data/program-v1.csv"));
		collect(sourceId, "2026-01-01").andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("ACCEPTED"));
		long mark = this.audit.lastId();

		// 예약한 때: 표가 그대로다. 바뀐 것이 없어 판이 생기지 않고, 이력에 증분 0건으로 남는다.
		List<CollectionRun> nothing = this.scheduler.runDue(MARCH);
		assertThat(nothing).hasSize(1);
		assertThat(nothing.get(0).outcome()).isEqualTo(CollectionRun.Outcome.UNCHANGED);
		assertThat(nothing.get(0).incrementCount()).isZero();
		assertThat(nothing.get(0).editionId()).isNull();
		// 간격이 차기 전에는 돌지 않는다. 지금 시각은 밖에서 받는다: 같은 때를 다시 줘도 돌지 않는다.
		assertThat(this.scheduler.runDue(MARCH)).isEmpty();
		assertThat(this.scheduler.runDue(MARCH.plusSeconds(59 * 60))).isEmpty();

		// 원천을 고친다. 다음 예약한 때에 바뀐 행만 변경 묶음으로 들어온다.
		tableFrom("program_inc", pack.resolve("data/program-v2.csv"));
		String uploaded = upload(byFile, "2026-03-01", pack.resolve("data/program-v2.csv"));
		int changed = JsonPath.<List<?>>read(uploaded, "$.changes").size();
		assertThat(changed).isPositive();
		List<CollectionRun> ran = this.scheduler.runDue(MARCH.plusSeconds(60 * 60));
		assertThat(ran).hasSize(1);
		CollectionRun run = ran.get(0);
		assertThat(run.outcome()).isEqualTo(CollectionRun.Outcome.ACCEPTED);
		assertThat(run.trigger()).isEqualTo(CollectionRun.Trigger.SCHEDULED);
		assertThat(run.mode()).isEqualTo(CollectionRun.Mode.INCREMENT);
		assertThat(run.startedAt()).isEqualTo(MARCH.plusSeconds(60 * 60));
		assertThat(run.actor()).isEqualTo("system:scheduler");
		// 증분 건수 = 바뀐 건수: 같은 파일을 전체 판으로 올렸을 때의 변동의 수와 같다.
		assertThat(run.incrementCount()).isEqualTo(changed);
		assertThat(run.changeCount()).isEqualTo(changed);
		// 읽은 행은 표 전체다.
		assertThat(run.rowCount()).isEqualTo(Files.readAllLines(pack.resolve("data/program-v2.csv")).size() - 1);
		// 들어온 것은 변경 묶음이고, 적용일은 수집이 돈 날 (설치 설정의 시간대)이다.
		this.mvc.perform(get("/api/v1/editions").param("packId", bySource).with(DATA_MANAGER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.editions[0].editionId").value(run.editionId()))
			.andExpect(jsonPath("$.editions[0].kind").value("PARTIAL"))
			.andExpect(jsonPath("$.editions[0].effectiveDate").value("2026-03-01"));
		// 저장된 개체, 속성 값, 관계가 같은 파일을 전체 판으로 올린 것과 같다.
		assertThat(stored(bySource)).isNotEmpty().isEqualTo(stored(byFile));

		// 같은 것을 다시 돌려도 결과가 같다: 판이 더 생기지 않는다.
		List<CollectionRun> again = this.scheduler.runDue(MARCH.plusSeconds(120 * 60));
		assertThat(again).hasSize(1);
		assertThat(again.get(0).outcome()).isEqualTo(CollectionRun.Outcome.UNCHANGED);
		assertThat(again.get(0).incrementCount()).isZero();
		this.mvc.perform(get("/api/v1/editions").param("packId", bySource).with(DATA_MANAGER))
			.andExpect(jsonPath("$.editions.length()").value(2));
		assertThat(stored(bySource)).isEqualTo(stored(byFile));

		// 수집의 이력: 새것부터. 때, 건수, 결과. 보기 권한이 있으면 본다.
		this.mvc.perform(get("/api/v1/source-collection-runs").param("sourceId", sourceId).with(OFFICER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.sourceId").value(sourceId))
			.andExpect(jsonPath("$.total").value(4))
			.andExpect(jsonPath("$.runs[0].seq").value(4))
			.andExpect(jsonPath("$.runs[0].outcome").value("UNCHANGED"))
			.andExpect(jsonPath("$.runs[1].seq").value(3))
			.andExpect(jsonPath("$.runs[1].trigger").value("SCHEDULED"))
			.andExpect(jsonPath("$.runs[1].startedAt").value("2026-03-01T04:00:00Z"))
			.andExpect(jsonPath("$.runs[1].outcome").value("ACCEPTED"))
			.andExpect(jsonPath("$.runs[1].mode").value("INCREMENT"))
			.andExpect(jsonPath("$.runs[1].incrementCount").value(changed))
			.andExpect(jsonPath("$.runs[1].changeCount").value(changed))
			.andExpect(jsonPath("$.runs[1].editionId").value(run.editionId()))
			.andExpect(jsonPath("$.runs[1].actor").value("system:scheduler"))
			.andExpect(jsonPath("$.runs[3].seq").value(1))
			.andExpect(jsonPath("$.runs[3].trigger").value("MANUAL"))
			.andExpect(jsonPath("$.runs[3].mode").value("FULL"))
			.andExpect(jsonPath("$.runs[3].incrementCount").doesNotExist())
			.andExpect(jsonPath("$.runs[3].actor").value("sch-data"));
		this.mvc.perform(get("/api/v1/source-collection-runs").param("sourceId", sourceId).param("offset", "1").param("limit", "1")
			.with(OFFICER)).andExpect(jsonPath("$.runs.length()").value(1)).andExpect(jsonPath("$.runs[0].seq").value(3));

		// 감사 기록: 예약이 돌린 수집은 누가 시킨 요청이 아니다. 행위자는 system:scheduler 이고 하기 전과 뒤의 두 줄이다.
		List<AuditRecord> rows = this.audit.after(mark).stream().filter(row -> "runScheduledCollection".equals(row.action())).toList();
		assertThat(rows).hasSize(6).allSatisfy(row -> {
			assertThat(row.actor()).isEqualTo("system:scheduler");
			assertThat(row.target()).isEqualTo("sourceId=" + sourceId);
		});
		// 누가 예약했는지가 그 수집의 줄에 함께 남는다.
		assertThat(rows.get(3).detail()).isEqualTo("outcome=ACCEPTED; mode=INCREMENT; rows=" + run.rowCount() + "; increment=" + changed
				+ "; editionId=" + run.editionId() + "; scheduledBy=sch-data");
	}

	@Test
	void 예약을_기다리지_않고_지금_돌리면_처음은_전체_판이고_다음부터는_바뀐_것만이다() throws Exception {
		String packId = "sch-now";
		Path pack = PackCopies.load(this.dataSource, this.temp.resolve("a"), packId, text -> text);
		tableFrom("program_now", pack.resolve("data/program-v1.csv"));
		String sourceId = register(sourceBody(packId, "program-table", "program_now", "SCH_DB"));

		// 앞에 읽은 표가 없다: 전체 판으로 넣는다.
		runNow(sourceId, DATA_MANAGER).andExpect(status().isOk())
			.andExpect(jsonPath("$.seq").value(1))
			.andExpect(jsonPath("$.trigger").value("MANUAL"))
			.andExpect(jsonPath("$.outcome").value("ACCEPTED"))
			.andExpect(jsonPath("$.mode").value("FULL"))
			.andExpect(jsonPath("$.incrementCount").doesNotExist())
			.andExpect(jsonPath("$.actor").value("sch-data"));
		// 표가 그대로다.
		runNow(sourceId, DATA_MANAGER).andExpect(status().isOk())
			.andExpect(jsonPath("$.seq").value(2))
			.andExpect(jsonPath("$.outcome").value("UNCHANGED"))
			.andExpect(jsonPath("$.mode").value("INCREMENT"))
			.andExpect(jsonPath("$.incrementCount").value(0));
		this.mvc.perform(get("/api/v1/editions").param("packId", packId).with(DATA_MANAGER))
			.andExpect(jsonPath("$.editions.length()").value(1));

		// 입력이 틀렸다, 없는 소스다, 쓰지 않는 소스다, 권한이 없다.
		runWith("{}", DATA_MANAGER).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_SOURCE_ID"));
		runWith("{ \"sourceId\": 7 }", DATA_MANAGER).andExpect(status().isBadRequest());
		runWith("{ \"sourceId\": \"" + sourceId + "\", \"effectiveDate\": \"2026-01-01\" }", DATA_MANAGER)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_COLLECTION"));
		runNow("999999999", DATA_MANAGER).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SOURCE_NOT_FOUND"));
		runNow(sourceId, OPERATOR).andExpect(status().isForbidden());
		runNow(sourceId, OFFICER).andExpect(status().isForbidden());
		this.mvc.perform(get("/api/v1/source-collection-runs").with(OFFICER))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_SOURCE_ID"));
		this.mvc.perform(get("/api/v1/source-collection-runs").param("sourceId", "999999999").with(OFFICER))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("SOURCE_NOT_FOUND"));
		disable(sourceId, 0);
		runNow(sourceId, DATA_MANAGER).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SOURCE_DISABLED"));
		// 받지 않은 요청은 이력에 남지 않는다 (감사 기록에 남는다).
		this.mvc.perform(get("/api/v1/source-collection-runs").param("sourceId", sourceId).with(OFFICER))
			.andExpect(jsonPath("$.total").value(2));
	}

	@Test
	void 읽지_못한_예약_수집은_이력에_남고_다음_때에_다시_돌며_쓰지_않는_소스와_예약이_없는_소스는_돌지_않는다() throws Exception {
		String packId = "sch-fail";
		Path pack = PackCopies.load(this.dataSource, this.temp.resolve("a"), packId, text -> text);
		tableFrom("program_fail", pack.resolve("data/program-v1.csv"));
		String wrong = register(sourceBody(packId, "wrong-secret", "program_fail", "SCH_DB_WRONG"));
		String missing = register(sourceBody(packId, "no-table", "no_such_table", "SCH_DB"));
		String unscheduled = register(sourceBody(packId, "unscheduled", "program_fail", "SCH_DB"));
		String off = register(sourceBody(packId, "off", "program_fail", "SCH_DB"));
		for (String scheduled : new String[] { wrong, missing, off }) {
			schedule(scheduled, "5", DATA_MANAGER).andExpect(status().isOk());
		}
		disable(off, 1);

		List<CollectionRun> first = this.scheduler.runDue(MARCH);

		// 식별자의 차례로 돈다. 하나가 실패해도 다음 소스는 돈다.
		assertThat(first).extracting(CollectionRun::sourceId).containsExactly(wrong, missing);
		assertThat(first).allSatisfy(run -> {
			assertThat(run.outcome()).isEqualTo(CollectionRun.Outcome.FAILED);
			assertThat(run.reasonCode()).startsWith("COLLECTION_");
			assertThat(run.editionId()).isNull();
			assertThat(run.mode()).isNull();
		});
		// 실패한 수집을 곧바로 되풀이하지 않는다: 다음 예약한 때에 다시 돈다.
		assertThat(this.scheduler.runDue(MARCH.plusSeconds(4 * 60))).isEmpty();
		assertThat(this.scheduler.runDue(MARCH.plusSeconds(5 * 60))).extracting(CollectionRun::sourceId).containsExactly(wrong, missing);
		for (String never : new String[] { unscheduled, off }) {
			this.mvc.perform(get("/api/v1/source-collection-runs").param("sourceId", never).with(OFFICER))
				.andExpect(jsonPath("$.total").value(0));
		}
		// 판은 하나도 생기지 않았다.
		this.mvc.perform(get("/api/v1/editions").param("packId", packId).with(DATA_MANAGER))
			.andExpect(jsonPath("$.editions.length()").value(0));
		// 이력의 답에 밖의 시스템의 문구나 비밀 값이 없다: 까닭은 코드다.
		String history = this.mvc.perform(get("/api/v1/source-collection-runs").param("sourceId", wrong).with(OFFICER))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
		assertThat(history).doesNotContain("wrong-made-up-secret-26").doesNotContain(this.postgres.getPassword());
	}

	@Test
	void 예약은_판_올리기_권한이_적고_소스가_읽는_곳을_고치면_지워진다() throws Exception {
		String packId = "sch-edit";
		PackCopies.load(this.dataSource, this.temp.resolve("a"), packId, text -> text);
		// 소스의 등록과 수정은 예약을 받지 않는다: 시스템 권한만으로 판이 올라가게 하지 않는다.
		this.mvc
			.perform(post("/api/v1/sources").contentType(MediaType.APPLICATION_JSON)
				.content(sourceBody(packId, "bad", "program_edit", "SCH_DB").replace(" }", ", \"scheduleMinutes\": 60 }"))
				.with(OPERATOR)
				.with(csrf()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_SOURCE"));
		String sourceId = register(sourceBody(packId, "edit", "program_edit", "SCH_DB"));
		this.mvc.perform(get("/api/v1/sources").param("packId", packId).with(OFFICER))
			.andExpect(jsonPath("$.sources[0].scheduleMinutes").doesNotExist())
			.andExpect(jsonPath("$.sources[0].scheduledBy").doesNotExist());

		// 시스템 운영자와 현업 담당자는 예약하지 못한다. 데이터 관리자가 예약한다.
		schedule(sourceId, "60", OPERATOR).andExpect(status().isForbidden());
		schedule(sourceId, "60", OFFICER).andExpect(status().isForbidden());
		for (String bad : new String[] { "0", "-1", "525601", "\"60\"", "1.5", "true", "[60]" }) {
			schedule(sourceId, bad, DATA_MANAGER).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_SOURCE"))
				.andExpect(jsonPath("$.field").value("scheduleMinutes"));
		}
		long mark = this.audit.lastId();
		schedule(sourceId, "1440", DATA_MANAGER).andExpect(status().isOk())
			.andExpect(jsonPath("$.scheduleMinutes").value(1440))
			.andExpect(jsonPath("$.scheduledBy").value("sch-data"))
			.andExpect(jsonPath("$.version").value(1));
		// 누가 무엇을 예약했는지가 감사 기록에 남는다.
		assertThat(this.audit.after(mark).stream().map(row -> row.actor() + " " + row.action() + " " + row.target() + " " + row.detail())
			.toList()).contains("sch-data scheduleSource sourceId=" + sourceId + " scheduleMinutes=1440");
		// 입력이 틀렸다, 없는 소스다.
		raw("/api/v1/source-schedules", "{}", DATA_MANAGER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_SOURCE_ID"));
		raw("/api/v1/source-schedules", "{ \"sourceId\": \"" + sourceId + "\", \"scheduleMinutes\": 5, \"enabled\": true }", DATA_MANAGER)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_SCHEDULE"));
		schedule("999999999", "5", DATA_MANAGER).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SOURCE_NOT_FOUND"));

		// 시스템 운영자가 소스의 이름만 고친다: 예약은 그대로다.
		update(sourceId, 1, sourceBody(packId, "edit-renamed", "program_edit", "SCH_DB")).andExpect(status().isOk())
			.andExpect(jsonPath("$.scheduleMinutes").value(1440))
			.andExpect(jsonPath("$.scheduledBy").value("sch-data"));
		// 읽는 표를 고친다: 예약이 지워진다. 판 올리기 권한이 있는 사람이 다시 예약해야 돈다.
		mark = this.audit.lastId();
		update(sourceId, 2, sourceBody(packId, "edit-renamed", "program_other", "SCH_DB")).andExpect(status().isOk())
			.andExpect(jsonPath("$.scheduleMinutes").doesNotExist())
			.andExpect(jsonPath("$.scheduledBy").doesNotExist());
		assertThat(this.audit.after(mark).stream().filter(row -> "updateSource".equals(row.action())).toList().get(1).detail())
			.contains("scheduleCleared=true");
		assertThat(this.scheduler.runDue(MARCH)).isEmpty();
		// 비밀 값의 이름만 고쳐도 지워진다: 다른 접속 키로는 같은 표에서 다른 자료가 읽힐 수 있다.
		schedule(sourceId, "5", DATA_MANAGER).andExpect(status().isOk());
		update(sourceId, 4, sourceBody(packId, "edit-renamed", "program_other", "SCH_DB_WRONG")).andExpect(status().isOk())
			.andExpect(jsonPath("$.scheduleMinutes").doesNotExist());
		// 예약을 지운다 (항목을 빼거나 null 로 보낸다).
		schedule(sourceId, "5", DATA_MANAGER).andExpect(status().isOk());
		schedule(sourceId, "null", DATA_MANAGER).andExpect(status().isOk()).andExpect(jsonPath("$.scheduleMinutes").doesNotExist());
		schedule(sourceId, "5", DATA_MANAGER).andExpect(status().isOk());
		raw("/api/v1/source-schedules", "{ \"sourceId\": \"" + sourceId + "\", \"version\": " + versionOf(sourceId) + " }",
				DATA_MANAGER)
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.scheduleMinutes").doesNotExist());

		// 본 소스의 버전을 함께 보낸다 (D2 AD-503). 없거나 수가 아니면 400 이다.
		for (String missing : new String[] { "", ", \"version\": \"3\"", ", \"version\": 1.5", ", \"version\": null" }) {
			raw("/api/v1/source-schedules", "{ \"sourceId\": \"" + sourceId + "\"" + missing + ", \"scheduleMinutes\": 5 }", DATA_MANAGER)
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("MISSING_VERSION"))
				.andExpect(jsonPath("$.field").value("version"));
		}
		// 목록을 본 뒤에 시스템 운영자가 소스를 고쳤다: 낡은 버전의 예약은 받지 않고, 예약은 그대로 없다.
		int seen = versionOf(sourceId);
		update(sourceId, seen, sourceBody(packId, "edit-renamed", "program_third", "SCH_DB")).andExpect(status().isOk());
		schedule(sourceId, seen, "5", DATA_MANAGER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("SOURCE_CHANGED"))
			.andExpect(jsonPath("$.field").value("version"));
		schedule(sourceId, seen, "null", DATA_MANAGER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("SOURCE_CHANGED"));
		assertThat(versionOf(sourceId)).isEqualTo(seen + 1);
		// 다시 읽은 버전으로는 된다.
		schedule(sourceId, seen + 1, "5", DATA_MANAGER).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(seen + 2));
	}

	// ── C-36: 매시, 매일, 매주의 예약 (D2 AD-561) ───────────────────────────

	@Test
	void 매시_매일_매주로_예약하면_그_때가_지나야_돌고_틀린_값은_어느_항목인지와_함께_거부한다() throws Exception {
		String packId = "sch-calendar";
		Path pack = PackCopies.load(this.dataSource, this.temp.resolve("cal"), packId, text -> text);
		tableFrom("program_cal", pack.resolve("data/program-v1.csv"));
		String sourceId = register(sourceBody(packId, "calendar-table", "program_cal", "SCH_DB"));

		long mark = this.audit.lastId();
		calendar(sourceId, "\"scheduleKind\": \"DAILY\", \"scheduleHour\": 2, \"scheduleMinute\": 0").andExpect(status().isOk())
			.andExpect(jsonPath("$.scheduleKind").value("DAILY"))
			.andExpect(jsonPath("$.scheduleHour").value(2))
			.andExpect(jsonPath("$.scheduleMinute").value(0))
			.andExpect(jsonPath("$.scheduleWeekday").doesNotExist())
			// 간격의 예약이 아니다.
			.andExpect(jsonPath("$.scheduleMinutes").doesNotExist())
			.andExpect(jsonPath("$.scheduledBy").value("sch-data"));
		assertThat(this.audit.after(mark).stream().map(row -> row.action() + " " + row.detail()).toList())
			.anySatisfy(line -> assertThat(line).startsWith("scheduleSource").contains("scheduleKind=DAILY").contains("scheduleHour=2")
				.contains("scheduleMinute=0"));
		this.mvc.perform(get("/api/v1/sources").param("packId", packId).with(OFFICER)).andExpect(status().isOk())
			.andExpect(jsonPath("$.sources[0].scheduleKind").value("DAILY"));

		// 설치의 시간대 (Asia/Seoul)의 02:00 이 지나야 돈다. 예약하기 전에 지나간 오늘의 02:00 으로는 돌지 않는다.
		java.time.ZoneId seoul = java.time.ZoneId.of("Asia/Seoul");
		java.time.ZonedDateTime now = Instant.now().atZone(seoul);
		java.time.ZonedDateTime first = now.toLocalDate().atTime(2, 0).atZone(seoul);
		if (!first.isAfter(now)) {
			first = first.plusDays(1);
		}
		assertThat(this.scheduler.runDue(first.toInstant().minusSeconds(1))).extracting(CollectionRun::sourceId).doesNotContain(sourceId);
		assertThat(this.scheduler.runDue(first.toInstant())).extracting(CollectionRun::sourceId).containsExactly(sourceId);
		// 돌았으면 다음 날의 02:00 까지 돌지 않는다.
		assertThat(this.scheduler.runDue(first.toInstant().plusSeconds(23 * 3600))).isEmpty();
		assertThat(this.scheduler.runDue(first.plusDays(1).toInstant())).extracting(CollectionRun::sourceId).containsExactly(sourceId);

		// 매시와 매주도 받는다. 간격으로 되돌릴 수 있다.
		calendar(sourceId, "\"scheduleKind\": \"HOURLY\", \"scheduleMinute\": 0").andExpect(status().isOk())
			.andExpect(jsonPath("$.scheduleKind").value("HOURLY"))
			.andExpect(jsonPath("$.scheduleHour").doesNotExist());
		calendar(sourceId, "\"scheduleKind\": \"WEEKLY\", \"scheduleWeekday\": 1, \"scheduleHour\": 6, \"scheduleMinute\": 0")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.scheduleKind").value("WEEKLY"))
			.andExpect(jsonPath("$.scheduleWeekday").value(1))
			.andExpect(jsonPath("$.scheduleHour").value(6));
		schedule(sourceId, "10", DATA_MANAGER).andExpect(status().isOk())
			.andExpect(jsonPath("$.scheduleKind").value("INTERVAL"))
			.andExpect(jsonPath("$.scheduleMinutes").value(10))
			.andExpect(jsonPath("$.scheduleMinute").doesNotExist());
		calendar(sourceId, "\"scheduleKind\": \"INTERVAL\", \"scheduleMinutes\": 15").andExpect(status().isOk())
			.andExpect(jsonPath("$.scheduleMinutes").value(15));

		// 틀린 값: 어느 항목인지와 함께 거부한다. 예약은 그대로다.
		String[][] bad = { { "\"scheduleKind\": \"MONTHLY\"", "scheduleKind" }, { "\"scheduleKind\": 3", "scheduleKind" },
				{ "\"scheduleKind\": \"DAILY\", \"scheduleMinute\": 0", "scheduleHour" },
				{ "\"scheduleKind\": \"DAILY\", \"scheduleHour\": 24, \"scheduleMinute\": 0", "scheduleHour" },
				{ "\"scheduleKind\": \"DAILY\", \"scheduleHour\": \"2\", \"scheduleMinute\": 0", "scheduleHour" },
				{ "\"scheduleKind\": \"HOURLY\", \"scheduleMinute\": 60", "scheduleMinute" },
				{ "\"scheduleKind\": \"HOURLY\"", "scheduleMinute" },
				{ "\"scheduleKind\": \"HOURLY\", \"scheduleMinute\": 0, \"scheduleMinutes\": 5", "scheduleMinutes" },
				{ "\"scheduleKind\": \"WEEKLY\", \"scheduleWeekday\": 8, \"scheduleHour\": 6, \"scheduleMinute\": 0", "scheduleWeekday" },
				{ "\"scheduleKind\": \"INTERVAL\"", "scheduleMinutes" },
				{ "\"scheduleHour\": 2, \"scheduleMinute\": 0", "scheduleKind" } };
		for (String[] one : bad) {
			calendar(sourceId, one[0]).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_SOURCE"))
				.andExpect(jsonPath("$.field").value(one[1]));
		}
		this.mvc.perform(get("/api/v1/sources").param("packId", packId).with(OFFICER)).andExpect(status().isOk())
			.andExpect(jsonPath("$.sources[0].scheduleMinutes").value(15));
	}

	/** 달력의 예약을 적는다. fields 는 JSON 의 항목들 그대로다. */
	private ResultActions calendar(String sourceId, String fields) throws Exception {
		return raw("/api/v1/source-schedules",
				"{ \"sourceId\": \"" + sourceId + "\", \"version\": " + versionOf(sourceId) + ", " + fields + " }", DATA_MANAGER);
	}

	@Test
	void 그_날_이미_넣은_행이_다시_바뀌면_다음_날로_미루고_다른_행은_그_날에도_들어간다() throws Exception {
		String byFile = "sch-day-file";
		String bySource = "sch-day-source";
		Path pack = PackCopies.load(this.dataSource, this.temp.resolve("a"), byFile, text -> text);
		PackCopies.load(this.dataSource, this.temp.resolve("b"), bySource, text -> text);
		tableFrom("program_day", pack.resolve("data/program-v1.csv"));
		String sourceId = register(sourceBody(bySource, "program-table", "program_day", "SCH_DB"));
		schedule(sourceId, "60", DATA_MANAGER).andExpect(status().isOk());

		// 첫 수집이 그 날 (2026-03-01)의 전체 판으로 들어간다: 그 날 넣은 값이다.
		List<CollectionRun> first = this.scheduler.runDue(MARCH);
		assertThat(first).hasSize(1);
		assertThat(first.get(0).outcome()).isEqualTo(CollectionRun.Outcome.ACCEPTED);
		assertThat(first.get(0).mode()).isEqualTo(CollectionRun.Mode.FULL);
		upload(byFile, "2026-03-01", pack.resolve("data/program-v1.csv"));

		// 같은 날 원천이 바뀐다. 같은 날 넣은 값을 같은 날 다시 고치는 묶음은 받아들여지지 않으므로, 이미 넣은 행은 미룬다.
		// 새로 더한 행이 있으면 그 날에도 들어간다 (그 날 넣은 적이 없는 키다).
		tableFrom("program_day", pack.resolve("data/program-v2.csv"));
		this.jdbc.update("insert into c26api.program_day (\"사업코드\") values ('P-NEW-26')");
		List<CollectionRun> sameDay = this.scheduler.runDue(MARCH.plusSeconds(60 * 60));
		assertThat(sameDay).hasSize(1);
		CollectionRun held = sameDay.get(0);
		assertThat(held.mode()).isEqualTo(CollectionRun.Mode.INCREMENT);
		assertThat(held.deferredCount()).isPositive();
		// 거부되지 않았다: 묶음 전체가 같은 날의 규칙에 걸려 버려지지 않는다.
		assertThat(held.outcome()).isNotEqualTo(CollectionRun.Outcome.REJECTED).isNotEqualTo(CollectionRun.Outcome.FAILED);
		assertThat(held.incrementCount()).isEqualTo(1);
		this.jdbc.update("delete from c26api.program_day where \"사업코드\" = 'P-NEW-26'");
		// 다시 돌려도 미룬 행은 그 날에는 들어가지 않는다 (없어진 새 행도 그 날 넣은 키라 미룬다).
		List<CollectionRun> again = this.scheduler.runDue(MARCH.plusSeconds(120 * 60));
		assertThat(again.get(0).incrementCount()).isZero();
		assertThat(again.get(0).deferredCount()).isEqualTo(held.deferredCount() + 1);
		assertThat(again.get(0).outcome()).isEqualTo(CollectionRun.Outcome.UNCHANGED);

		// 다음 날의 수집에 미룬 행이 모두 들어간다. 저장된 것이 같은 파일을 그 날의 전체 판으로 올린 것과 같다.
		String uploaded = upload(byFile, "2026-03-02", pack.resolve("data/program-v2.csv"));
		List<CollectionRun> nextDay = this.scheduler.runDue(MARCH.plusSeconds(24 * 60 * 60));
		assertThat(nextDay).hasSize(1);
		assertThat(nextDay.get(0).outcome()).isEqualTo(CollectionRun.Outcome.ACCEPTED);
		assertThat(nextDay.get(0).deferredCount()).isZero();
		assertThat(nextDay.get(0).incrementCount()).isEqualTo(held.deferredCount() + 1);
		this.mvc.perform(get("/api/v1/editions").param("packId", bySource).with(DATA_MANAGER))
			.andExpect(jsonPath("$.editions[0].effectiveDate").value("2026-03-02"));
		assertThat(JsonPath.<List<?>>read(uploaded, "$.changes")).isNotEmpty();
		// 그 날 더했다가 다음 날 지운 행 (P-NEW-26)은 파일로 올린 쪽에는 없던 것이다: 그 개체와 그것의 값을 빼고 견준다.
		assertThat(stored(bySource).stream().filter(line -> !line.contains("P-NEW-26")).toList()).isEqualTo(stored(byFile));
		// 이력의 답에 미룬 수가 온다.
		this.mvc.perform(get("/api/v1/source-collection-runs").param("sourceId", sourceId).with(OFFICER))
			.andExpect(jsonPath("$.runs[2].deferredCount").value(held.deferredCount()))
			.andExpect(jsonPath("$.runs[3].deferredCount").doesNotExist());
	}

	// ── 도우미 ──────────────────────────────────────────────────

	private String sourceBody(String packId, String name, String table, String secretName) {
		return "{ \"packId\": \"" + packId + "\", \"name\": \"" + name + "\", \"kind\": \"DATABASE\", \"databaseKind\": \"POSTGRESQL\","
				+ " \"host\": \"" + this.postgres.getHost() + "\", \"port\": " + this.postgres.getMappedPort(5432) + ", \"database\": \""
				+ this.postgres.getDatabaseName() + "\", \"table\": \"c26api." + table + "\", \"username\": \"" + this.postgres.getUsername()
				+ "\", \"secretName\": \"" + secretName + "\", \"inputSourceId\": \"program\", \"orderColumns\": [\"사업코드\"] }";
	}

	private String register(String json) throws Exception {
		String body = this.mvc
			.perform(post("/api/v1/sources").contentType(MediaType.APPLICATION_JSON).content(json).with(OPERATOR).with(csrf()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
		return JsonPath.read(body, "$.id");
	}

	private ResultActions update(String sourceId, int version, String definition) throws Exception {
		String body = definition.replace(" }", ", \"id\": \"" + sourceId + "\", \"version\": " + version + ", \"enabled\": true }");
		return this.mvc
			.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON).content(body).with(OPERATOR).with(csrf()));
	}

	/** 쓰지 않음으로 바꾼다. 항목은 저장된 것 그대로 보낸다. */
	private void disable(String sourceId, int version) {
		// 시험의 준비다: 저장소에서 바로 끈다 (끄는 API 는 소스의 시험이 본다).
		assertThat(this.jdbc.update("update connect_source set enabled = false, version = version + 1 where id = ? and version = ?",
				Long.valueOf(sourceId), version))
			.isEqualTo(1);
	}

	private ResultActions collect(String sourceId, String effectiveDate) throws Exception {
		return this.mvc.perform(post("/api/v1/source-collections").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"sourceId\": \"" + sourceId + "\", \"effectiveDate\": \"" + effectiveDate + "\" }")
			.with(DATA_MANAGER)
			.with(csrf()));
	}

	/** 예약을 적는다. minutes 는 JSON 의 값 그대로다 (수, null, 틀린 값). */
	private ResultActions schedule(String sourceId, String minutes, RequestPostProcessor who) throws Exception {
		return schedule(sourceId, versionOf(sourceId), minutes, who);
	}

	/** 그 버전을 보고 예약을 적는다. */
	private ResultActions schedule(String sourceId, int version, String minutes, RequestPostProcessor who) throws Exception {
		return raw("/api/v1/source-schedules",
				"{ \"sourceId\": \"" + sourceId + "\", \"version\": " + version + ", \"scheduleMinutes\": " + minutes + " }", who);
	}

	/** 그 소스의 지금의 버전. 없는 소스면 0 이다. */
	private int versionOf(String sourceId) {
		return new org.springframework.jdbc.core.JdbcTemplate(this.dataSource)
			.queryForList("select version from connect_source where id = ?", Integer.class, Long.valueOf(sourceId))
			.stream()
			.findFirst()
			.orElse(0);
	}

	private ResultActions raw(String path, String json, RequestPostProcessor who) throws Exception {
		return this.mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json).with(who).with(csrf()));
	}

	private ResultActions runNow(String sourceId, RequestPostProcessor who) throws Exception {
		return runWith("{ \"sourceId\": \"" + sourceId + "\" }", who);
	}

	private ResultActions runWith(String json, RequestPostProcessor who) throws Exception {
		return this.mvc
			.perform(post("/api/v1/source-collection-runs").contentType(MediaType.APPLICATION_JSON).content(json).with(who).with(csrf()));
	}

	private String upload(String packId, String effectiveDate, Path file) throws Exception {
		return this.mvc
			.perform(multipart("/api/v1/editions")
				.file(new MockMultipartFile("file", file.getFileName().toString(), "text/csv", Files.readAllBytes(file)))
				.param("packId", packId)
				.param("inputSourceId", "program")
				.param("effectiveDate", effectiveDate)
				.with(DATA_MANAGER)
				.with(csrf()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
	}

	/** CSV 파일의 행을 표로 옮긴다. 열은 모두 글자이고 열의 이름은 파일의 것 그대로다. 행을 넣는 차례는 파일과 거꾸로다. */
	private void tableFrom(String table, Path csv) throws Exception {
		List<String> lines = Files.readAllLines(csv, StandardCharsets.UTF_8);
		List<String> columns = cells(lines.get(0));
		StringBuilder create = new StringBuilder("create table c26api." + table + " (");
		StringBuilder marks = new StringBuilder();
		for (String column : columns) {
			create.append(marks.isEmpty() ? "" : ", ").append('"').append(column).append("\" text");
			marks.append(marks.isEmpty() ? "?" : ", ?");
		}
		this.jdbc.execute("drop table if exists c26api." + table);
		this.jdbc.execute(create.append(")").toString());
		for (int i = lines.size() - 1; i >= 1; i--) {
			if (!lines.get(i).isBlank()) {
				this.jdbc.update("insert into c26api." + table + " values (" + marks + ")", cells(lines.get(i)).toArray());
			}
		}
	}

	/** CSV 의 한 줄을 칸으로 나눈다. 큰따옴표로 감싼 칸의 쉼표와, 둘로 적은 큰따옴표를 안다. 시험의 파일에는 칸 안의 줄바꿈이 없다. */
	private static List<String> cells(String line) {
		List<String> cells = new java.util.ArrayList<>();
		StringBuilder cell = new StringBuilder();
		boolean quoted = false;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (quoted && c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
				cell.append('"');
				i++;
			}
			else if (c == '"') {
				quoted = !quoted;
			}
			else if (c == ',' && !quoted) {
				cells.add(cell.toString());
				cell.setLength(0);
			}
			else {
				cell.append(c);
			}
		}
		cells.add(cell.toString());
		return cells;
	}

	/** 그 Pack 에 저장된 것을 Pack 의 이름과 무관하게 적는다: 개체의 키와 유형, 속성 값, 관계. 차례가 정해져 있다. */
	private List<String> stored(String packId) {
		List<String> all = new java.util.ArrayList<>(this.jdbc.queryForList("""
				select 'entity ' || e.entity_type || ' ' || e.entity_key from entity e where e.pack_id = ? order by 1
				""", String.class, packId));
		all.addAll(this.jdbc.queryForList("""
				select 'value ' || e.entity_key || ' ' || v.attribute_name || ' = ' || v.value || ' [' || v.valid_from || ', ' || coalesce(v.valid_to::text, '') || ')'
				  from attribute_value v join entity e on e.id = v.entity_id
				 where e.pack_id = ? order by 1
				""", String.class, packId));
		all.addAll(this.jdbc.queryForList("""
				select 'relation ' || s.entity_key || ' -' || r.relation_type || '-> ' || t.entity_key || ' [' || r.valid_from || ', ' || coalesce(r.valid_to::text, '') || ')'
				  from relation r join entity s on s.id = r.source_entity_id join entity t on t.id = r.target_entity_id
				 where s.pack_id = ? order by 1
				""", String.class, packId));
		return all.stream().map(line -> line.replace(packId, "PACK")).toList();
	}

}
