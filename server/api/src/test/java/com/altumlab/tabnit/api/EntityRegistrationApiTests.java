package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.core.AttributeValue;
import com.altumlab.tabnit.core.AttributeValueQuery;
import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.link.ChangeEvent;
import com.altumlab.tabnit.link.ChangeEventStatus;
import com.altumlab.tabnit.link.ChangeKind;
import com.altumlab.tabnit.link.EditionKind;
import com.altumlab.tabnit.link.EditionRecords;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * C-20 수용 기준: 개체를 하나씩 등록한다. 등록되면 201 이고 변동 이벤트가 생긴다. 이미 있으면 409, 제약을 어기면 400 이다
 * (합격 기준 1-5-b). 응답에 조회 시점과 근거가 있다 (D7 4절 "개체 등록", D2 AD-476, AD-495).
 *
 * <p>시험용 Pack 의 사본에 등록한다. 등록하는 개체의 키와 값은 모두 지어낸 것이다. 권한은 RolesApiTests 가 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class EntityRegistrationApiTests {

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).build();
	}

	// ── 등록 ─────────────────────────────────────────────────────

	@Test
	void 등록하면_201_이고_개체와_값이_들어가고_변동_이벤트가_처리되며_답에_조회_시점과_근거가_있다() throws Exception {
		String packId = "reg-ok";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);

		register("{ \"packId\": \"reg-ok\", \"entityType\": \"운영지침\", \"key\": \"G-90\","
				+ " \"values\": { \"지침제목\": \"지어낸 새 지침\", \"점검주기일\": 45 }, \"effectiveDate\": \"2026-05-01\" }")
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.packId").value(packId))
			// 조회 시점: 이 등록의 적용일이다. 답의 개체는 그 날의 것이다.
			.andExpect(jsonPath("$.asOf").value("2026-05-01"))
			.andExpect(jsonPath("$.entity.entityId").value("reg-ok|운영지침|G-90"))
			.andExpect(jsonPath("$.entity.entityType").value("운영지침"))
			.andExpect(jsonPath("$.entity.entityKey").value("G-90"))
			.andExpect(jsonPath("$.entity.displayName").value("지어낸 새 지침"))
			// 근거: 어느 입력 자료의 어느 판으로 들어갔는가.
			.andExpect(jsonPath("$.basis.inputSourceId").value("direct:운영지침"))
			.andExpect(jsonPath("$.basis.editionNo").value(1))
			.andExpect(jsonPath("$.basis.effectiveDate").value("2026-05-01"))
			.andExpect(jsonPath("$.editionId").value("reg-ok|direct:운영지침|1"))
			.andExpect(jsonPath("$.changeEventId").value("reg-ok|direct:운영지침|1|G-90"))
			.andExpect(jsonPath("$.processing.status").value("PROCESSED"))
			.andExpect(jsonPath("$.processing.actionCount").isNumber());

		// 저장된 것: 개체가 있고, 값이 적용일부터 그 판을 출처로 들어가 있다.
		assertThat(new EntityQuery(this.dataSource).find("reg-ok|운영지침|G-90")).isPresent();
		AttributeValueQuery values = new AttributeValueQuery(this.dataSource);
		assertThat(values.valuesAsOf("reg-ok|운영지침|G-90", LocalDate.parse("2026-05-01")))
			.extracting(AttributeValue::attributeName, AttributeValue::value)
			.containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("지침제목", "지어낸 새 지침"),
					org.assertj.core.groups.Tuple.tuple("점검주기일", "45"));
		assertThat(values.valuesAsOf("reg-ok|운영지침|G-90", LocalDate.parse("2026-04-30"))).isEmpty();
		// 변동 이벤트: 추가이고 처리됐다. 판은 변경 묶음이다.
		EditionRecords editions = new EditionRecords(this.dataSource);
		assertThat(editions.findEdition("reg-ok|direct:운영지침|1").orElseThrow().kind()).isEqualTo(EditionKind.PARTIAL);
		assertThat(editions.changeEvents("reg-ok|direct:운영지침|1")).singleElement().satisfies(event -> {
			ChangeEvent e = event;
			assertThat(e.kind()).isEqualTo(ChangeKind.ADDED);
			assertThat(e.primaryEntityId()).isEqualTo("reg-ok|운영지침|G-90");
			assertThat(e.status()).isEqualTo(ChangeEventStatus.PROCESSED);
		});
		// 등록한 개체가 개체 찾기와 속성 값의 조회에 보인다 (다른 API 가 그대로 읽는다).
		this.mvc.perform(get("/api/v1/entities").param("packId", packId).param("q", "G-90").param("asOf", "2026-05-01"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.entities[0].entityId").value("reg-ok|운영지침|G-90"));
		// 같은 날 다른 개체를 또 등록할 수 있다. 판 번호가 이어진다.
		register("{ \"packId\": \"reg-ok\", \"entityType\": \"운영지침\", \"key\": \"G-91\","
				+ " \"values\": { \"지침제목\": \"지어낸 둘째 지침\" }, \"effectiveDate\": \"2026-05-01\" }")
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.basis.editionNo").value(2));
		assertThat(values.valuesAsOf("reg-ok|운영지침|G-90", LocalDate.parse("2026-05-01"))).hasSize(2);
	}

	@Test
	void 적용일을_주지_않으면_오늘이고_하위_유형에는_상위_유형의_속성도_등록한다() throws Exception {
		String packId = "reg-today";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		String today = LocalDate.now(java.time.Clock.systemUTC().withZone(java.time.ZoneId.of("Asia/Seoul"))).toString();

		String body = register("{ \"packId\": \"reg-today\", \"entityType\": \"보건기관\", \"key\": \"H-90\","
				+ " \"values\": { \"기관명\": \"지어낸 보건기관\", \"분담률\": \"0.50\", \"협약일\": \"2026-02-03\" } }")
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.entity.entityType").value("보건기관"))
			.andExpect(jsonPath("$.basis.inputSourceId").value("direct:보건기관"))
			.andReturn()
			.getResponse()
			.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

		// 설치 설정의 시간대에서의 오늘 (자정 무렵에 돌면 하루가 어긋날 수 있어 답이 준 날짜로 저장된 것을 본다).
		String asOf = com.jayway.jsonpath.JsonPath.read(body, "$.asOf");
		assertThat(asOf).isIn(today, LocalDate.parse(today).plusDays(1).toString(), LocalDate.parse(today).minusDays(1).toString());
		assertThat(new AttributeValueQuery(this.dataSource).valuesAsOf("reg-today|보건기관|H-90", LocalDate.parse(asOf)))
			.extracting(AttributeValue::attributeName, AttributeValue::value)
			.containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("기관명", "지어낸 보건기관"),
					org.assertj.core.groups.Tuple.tuple("분담률", "0.5"), org.assertj.core.groups.Tuple.tuple("협약일", "2026-02-03"));
	}

	// ── 이미 있는 개체 ───────────────────────────────────────────

	@Test
	void 이미_있는_개체는_409_이고_아무것도_바뀌지_않는다() throws Exception {
		String packId = "reg-exists";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		// 파일로 들어온 개체 (G-01).
		this.mvc.perform(multipart("/api/v1/editions")
			.file(new MockMultipartFile("file", "guideline-v1.csv", "text/csv",
					Files.readAllBytes(pack.resolve("data/guideline-v1.csv"))))
			.param("packId", packId)
			.param("inputSourceId", "guideline")
			.param("effectiveDate", "2026-01-01")).andExpect(status().isOk());

		register("{ \"packId\": \"reg-exists\", \"entityType\": \"운영지침\", \"key\": \"G-01\","
				+ " \"values\": { \"지침제목\": \"덮으려는 제목\" }, \"effectiveDate\": \"2026-05-01\" }")
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ENTITY_EXISTS"))
			.andExpect(jsonPath("$.field").value("key"))
			.andExpect(jsonPath("$.detail").isNotEmpty());

		// 직접 등록한 개체를 다시 등록해도 409 다 (값이 달라도 고치지 않는다).
		String body = "{ \"packId\": \"reg-exists\", \"entityType\": \"운영지침\", \"key\": \"G-92\","
				+ " \"values\": { \"지침제목\": \"처음 제목\" }, \"effectiveDate\": \"2026-05-01\" }";
		register(body).andExpect(status().isCreated());
		register(body).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ENTITY_EXISTS"));
		register(body.replace("처음 제목", "고친 제목").replace("2026-05-01", "2026-06-01")).andExpect(status().isConflict());

		AttributeValueQuery values = new AttributeValueQuery(this.dataSource);
		assertThat(values.valueAsOf("reg-exists|운영지침|G-01", "지침제목", LocalDate.parse("2026-06-01")).orElseThrow().value())
			.isEqualTo("방문 건강 관리 운영 기준");
		assertThat(values.valueAsOf("reg-exists|운영지침|G-92", "지침제목", LocalDate.parse("2026-06-01")).orElseThrow().value())
			.isEqualTo("처음 제목");
		assertThat(new EditionRecords(this.dataSource).latestEdition(packId, "direct:운영지침").orElseThrow().editionNo())
			.isEqualTo(1);
	}

	// ── 제약 ─────────────────────────────────────────────────────

	@Test
	void 제약을_어기는_개체는_400_으로_거부하고_무엇을_어겼는지_알리며_아무것도_넣지_않는다() throws Exception {
		String packId = "reg-constraint";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);

		// 점검 주기는 1일 이상이어야 한다 (시험용 Pack 의 제약).
		register("{ \"packId\": \"reg-constraint\", \"entityType\": \"운영지침\", \"key\": \"G-93\","
				+ " \"values\": { \"지침제목\": \"지어낸 지침\", \"점검주기일\": \"0\" }, \"effectiveDate\": \"2026-05-01\" }")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CONSTRAINT_VIOLATION"))
			.andExpect(jsonPath("$.field").value("values.점검주기일"))
			.andExpect(jsonPath("$.violations", hasSize(1)))
			.andExpect(jsonPath("$.violations[0].attribute").value("점검주기일"))
			.andExpect(jsonPath("$.violations[0].value").value("0"))
			.andExpect(jsonPath("$.violations[0].message").isNotEmpty());
		// 제목이 있어야 한다: 값을 주지 않은 것도 위반이다. 어긴 것을 모두 알린다.
		register("{ \"packId\": \"reg-constraint\", \"entityType\": \"운영지침\", \"key\": \"G-93\","
				+ " \"values\": { \"점검주기일\": \"0\" }, \"effectiveDate\": \"2026-05-01\" }")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CONSTRAINT_VIOLATION"))
			.andExpect(jsonPath("$.violations", hasSize(2)));
		// 상위 유형에 건 제약은 하위 유형에도 걸린다.
		register("{ \"packId\": \"reg-constraint\", \"entityType\": \"민간기관\", \"key\": \"C-93\","
				+ " \"values\": { \"기관명\": \"지어낸 기관\", \"분담률\": \"1.5\" }, \"effectiveDate\": \"2026-05-01\" }")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CONSTRAINT_VIOLATION"))
			.andExpect(jsonPath("$.violations[0].attribute").value("분담률"));

		assertThat(new EntityQuery(this.dataSource).find("reg-constraint|운영지침|G-93")).isEmpty();
		assertThat(new EntityQuery(this.dataSource).find("reg-constraint|민간기관|C-93")).isEmpty();
		assertThat(new EditionRecords(this.dataSource).latestEdition(packId, "direct:운영지침")).isEmpty();
		// 제약에 맞게 고치면 등록된다.
		register("{ \"packId\": \"reg-constraint\", \"entityType\": \"운영지침\", \"key\": \"G-93\","
				+ " \"values\": { \"지침제목\": \"지어낸 지침\", \"점검주기일\": \"1\" }, \"effectiveDate\": \"2026-05-01\" }")
			.andExpect(status().isCreated());
	}

	// ── 틀린 요청 ────────────────────────────────────────────────

	@Test
	void 틀린_요청은_무엇이_틀렸는지와_함께_거부한다() throws Exception {
		String packId = "reg-bad";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		String[][] cases = {
				{ "{ \"entityType\": \"운영지침\", \"key\": \"G-1\" }", "400", "MISSING_PACK_ID", "packId" },
				{ "{ \"packId\": \"없는-pack\", \"entityType\": \"운영지침\", \"key\": \"G-1\" }", "404", "PACK_NOT_FOUND", "packId" },
				{ "{ \"packId\": \"reg-bad\", \"key\": \"G-1\" }", "400", "MISSING_ENTITY_TYPE", "entityType" },
				{ "{ \"packId\": \"reg-bad\", \"entityType\": \"없는 유형\", \"key\": \"G-1\" }", "400", "UNKNOWN_ENTITY_TYPE",
						"entityType" },
				{ "{ \"packId\": \"reg-bad\", \"entityType\": \"운영지침\" }", "400", "MISSING_KEY", "key" },
				{ "{ \"packId\": \"reg-bad\", \"entityType\": \"운영지침\", \"key\": 7 }", "400", "MISSING_KEY", "key" },
				{ "{ \"packId\": \"reg-bad\", \"entityType\": \"운영지침\", \"key\": \" G-1\" }", "400", "INVALID_KEY", "key" },
				{ "{ \"packId\": \"reg-bad\", \"entityType\": \"운영지침\", \"key\": \"G-1\", \"values\": [1] }", "400",
						"INVALID_VALUES", "values" },
				{ "{ \"packId\": \"reg-bad\", \"entityType\": \"운영지침\", \"key\": \"G-1\", \"values\": { \"사업명\": \"x\" } }",
						"400", "UNKNOWN_ATTRIBUTE", "values.사업명" },
				{ "{ \"packId\": \"reg-bad\", \"entityType\": \"운영지침\", \"key\": \"G-1\", \"values\": { \"점검주기일\": \"열흘\" } }",
						"400", "INVALID_VALUE", "values.점검주기일" },
				{ "{ \"packId\": \"reg-bad\", \"entityType\": \"운영지침\", \"key\": \"G-1\", \"values\": { \"점검주기일\": [1] } }",
						"400", "INVALID_VALUE", "values.점검주기일" },
				{ "{ \"packId\": \"reg-bad\", \"entityType\": \"운영지침\", \"key\": \"G-1\", \"values\": { \"지침제목\": null } }",
						"400", "INVALID_VALUE", "values.지침제목" },
				{ "{ \"packId\": \"reg-bad\", \"entityType\": \"운영지침\", \"key\": \"G-1\", \"effectiveDate\": \"내일\" }", "400",
						"INVALID_EFFECTIVE_DATE", "effectiveDate" },
				{ "{ \"packId\": \"reg-bad\", \"entityType\": \"운영지침\", \"key\": \"G-1\", \"effectiveDate\": \"0001-01-01\" }",
						"400", "INVALID_EFFECTIVE_DATE", "effectiveDate" } };
		for (String[] one : cases) {
			register(one[0]).andExpect(status().is(Integer.parseInt(one[1])))
				.andExpect(jsonPath("$.code").value(one[2]))
				.andExpect(jsonPath("$.field").value(one[3]))
				.andExpect(jsonPath("$.detail").isNotEmpty());
		}
		assertThat(new EntityQuery(this.dataSource).find("reg-bad|운영지침|G-1")).isEmpty();
		// 앞의 등록보다 앞선 적용일은 거부한다 (변경 묶음의 규칙).
		register("{ \"packId\": \"reg-bad\", \"entityType\": \"운영지침\", \"key\": \"G-1\","
				+ " \"values\": { \"지침제목\": \"첫 등록\" }, \"effectiveDate\": \"2026-05-01\" }").andExpect(status().isCreated());
		register("{ \"packId\": \"reg-bad\", \"entityType\": \"운영지침\", \"key\": \"G-2\","
				+ " \"values\": { \"지침제목\": \"앞선 날의 등록\" }, \"effectiveDate\": \"2026-04-30\" }")
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.code").value("EDITION_REJECTED"))
			.andExpect(jsonPath("$.reasonCode").value("EFFECTIVE_DATE_BEFORE_PREVIOUS"))
			// 등록하는 쪽이 고칠 것을 알린다: 올린 파일이 아니라 effectiveDate 다.
			.andExpect(jsonPath("$.detail", org.hamcrest.Matchers.containsString("effectiveDate")));
		assertThat(new EntityQuery(this.dataSource).find("reg-bad|운영지침|G-2")).isEmpty();
	}

	// ── 검토가 짚은 것 ────────────────────────────────────────────

	@Test
	void 읽개가_다듬어_읽을_키로는_이미_있는_개체를_덮지_못하고_값_없는_등록도_제약에_걸린다() throws Exception {
		String packId = "reg-review";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		register("{ \"packId\": \"reg-review\", \"entityType\": \"운영지침\", \"key\": \"G-94\","
				+ " \"values\": { \"지침제목\": \"처음 제목\", \"점검주기일\": 30 }, \"effectiveDate\": \"2026-05-01\" }")
			.andExpect(status().isCreated());

		// 뒤에 줄 바꿈 없는 빈칸 (U+00A0)이 붙은 키: 읽개는 그 빈칸을 떼어 G-94 로 읽는다. 받지 않는다 (409 를 지나 덮지 않는다).
		// 가운데에 줄바꿈이 든 키, 짝이 맞지 않는 글자 조각이 든 키도 받지 않는다.
		for (String key : new String[] { "G-94\\u00a0", "\\u00a0G-94", "G\\r94", "G\\ud800" }) {
			register("{ \"packId\": \"reg-review\", \"entityType\": \"운영지침\", \"key\": \"" + key + "\","
					+ " \"values\": { \"지침제목\": \"덮으려는 제목\" }, \"effectiveDate\": \"2026-06-01\" }")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_KEY"))
				.andExpect(jsonPath("$.field").value("key"));
		}
		AttributeValueQuery values = new AttributeValueQuery(this.dataSource);
		assertThat(values.valuesAsOf("reg-review|운영지침|G-94", LocalDate.parse("2026-06-01")))
			.extracting(AttributeValue::attributeName, AttributeValue::value)
			.containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("지침제목", "처음 제목"),
					org.assertj.core.groups.Tuple.tuple("점검주기일", "30"));
		assertThat(new EditionRecords(this.dataSource).latestEdition(packId, "direct:운영지침").orElseThrow().editionNo())
			.isEqualTo(1);

		// 값을 하나도 주지 않은 등록도 제약에 건다: 제목이 있어야 한다.
		for (String body : new String[] {
				"{ \"packId\": \"reg-review\", \"entityType\": \"운영지침\", \"key\": \"G-95\", \"effectiveDate\": \"2026-06-01\" }",
				"{ \"packId\": \"reg-review\", \"entityType\": \"운영지침\", \"key\": \"G-95\", \"values\": {},"
						+ " \"effectiveDate\": \"2026-06-01\" }" }) {
			register(body).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("CONSTRAINT_VIOLATION"))
				.andExpect(jsonPath("$.field").value("values.지침제목"))
				.andExpect(jsonPath("$.violations", hasSize(1)))
				.andExpect(jsonPath("$.violations[0].value").doesNotExist())
				// 규격대로다: 없는 것은 빠지지 않고 null 로 나간다.
				.andExpect(jsonPath("$.violations[0]", org.hamcrest.Matchers.hasKey("value")))
				.andExpect(jsonPath("$.violations[0]", org.hamcrest.Matchers.hasKey("constraintName")))
				.andExpect(jsonPath("$.violations[0].attribute").value("지침제목"));
		}
		// 빈칸만 든 값은 값이 없는 것이다: 있어야 하는 속성을 채우지 못한다 (줄 바꿈 없는 빈칸도).
		register("{ \"packId\": \"reg-review\", \"entityType\": \"운영지침\", \"key\": \"G-95\","
				+ " \"values\": { \"지침제목\": \"\\u00a0 \" }, \"effectiveDate\": \"2026-06-01\" }")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_VALUE"))
			.andExpect(jsonPath("$.field").value("values.지침제목"));
		assertThat(new EntityQuery(this.dataSource).find("reg-review|운영지침|G-95")).isEmpty();
		// 제약이 없는 유형은 값 없이도 등록된다.
		register("{ \"packId\": \"reg-review\", \"entityType\": \"전담팀\", \"key\": \"T-95\", \"effectiveDate\": \"2026-06-01\" }")
			.andExpect(status().isCreated());

		// 소수점이 있는 수는 글자로만 받는다 (수로 읽으면 정밀도를 잃을 수 있다). 글자로 보낸 긴 소수는 보낸 그대로 저장된다.
		register("{ \"packId\": \"reg-review\", \"entityType\": \"보건기관\", \"key\": \"H-95\","
				+ " \"values\": { \"기관명\": \"지어낸 기관\", \"분담률\": 0.5 }, \"effectiveDate\": \"2026-06-01\" }")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_VALUE"))
			.andExpect(jsonPath("$.field").value("values.분담률"));
		register("{ \"packId\": \"reg-review\", \"entityType\": \"보건기관\", \"key\": \"H-95\","
				+ " \"values\": { \"기관명\": \"지어낸 기관\", \"분담률\": \"0.12345678901234567891\" },"
				+ " \"effectiveDate\": \"2026-06-01\" }")
			.andExpect(status().isCreated());
		assertThat(values.valueAsOf("reg-review|보건기관|H-95", "분담률", LocalDate.parse("2026-06-01")).orElseThrow().value())
			.isEqualTo("0.12345678901234567891");

		// 세로 막대와 역빗금이 든 키: 길이는 이은 뒤의 글자 수로 본다. 200자를 넘으면 받지 않고, 안이면 그대로 저장된다.
		register("{ \"packId\": \"reg-review\", \"entityType\": \"전담팀\", \"key\": \"A|" + "x".repeat(198) + "\","
				+ " \"effectiveDate\": \"2026-06-01\" }")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_KEY"));
		register("{ \"packId\": \"reg-review\", \"entityType\": \"전담팀\", \"key\": \"A|B\\\\C \\\"D\\\"\","
				+ " \"values\": { \"팀명\": \"지어낸 팀\" }, \"effectiveDate\": \"2026-06-01\" }")
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.entity.entityKey").value("A|B\\C \"D\""));
	}

	private ResultActions register(String body) throws Exception {
		return this.mvc.perform(post("/api/v1/entities").contentType(MediaType.APPLICATION_JSON).content(body));
	}
}
