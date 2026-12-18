package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditLog;
import com.jayway.jsonpath.JsonPath;
import org.springframework.http.MediaType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 카드 B-46 수용 기준 (D7 2절 "속성의 가림", D2 AD-577): Pack 이 가릴 속성으로 적은 속성의 값은 가린 값 보기 권한이 없는 요청의
 * 어느 답에도 나오지 않는다. 권한이 있는 요청에는 그대로 나온다. 가릴 속성이 없는 Pack 의 답은 앞과 같다.
 *
 * <p>시험용 Pack 의 사본에서 속성 하나 (점검 주기)를 가릴 속성으로 적는다. 그 값은 다른 곳에 나오지 않는 수로 넣는다
 * (7741001, 7742001. 일곱 자리다: 답에 실리는 때의 마이크로초 여섯 자리에 우연히 들어 있을 수 없다): 어느 답에든 그 글자가 있으면 샌 것이다. 가린 값 보기가 없는 요청은 그 권한을 주지 않은 밖의 시스템의 토큰의
 * 것이다 (역할 넷은 모두 그 권한을 갖는다). 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class AttributeMaskingApiTests {

	private static final String SENSITIVE = "점검주기일";

	private static final String FIRST = "7741001";

	private static final String SECOND = "7742001";

	/** 가린 값 보기를 주지 않은 토큰: 보기, 판 올리기, Pack 관리. */
	private static final RequestPostProcessor TOKEN = user("token:mk-plain").authorities(new SimpleGrantedAuthority("PERMISSION_READ"),
			new SimpleGrantedAuthority("PERMISSION_EDITION_WRITE"), new SimpleGrantedAuthority("PERMISSION_PACK_MANAGE"));

	/** 가린 값 보기를 준 토큰. */
	private static final RequestPostProcessor SEEING_TOKEN = user("token:mk-seeing")
		.authorities(new SimpleGrantedAuthority("PERMISSION_READ"), new SimpleGrantedAuthority("PERMISSION_SENSITIVE_READ"));

	/** 사람: 역할은 모두 가린 값 보기를 갖는다. */
	private static final RequestPostProcessor PERSON = user("mk-manager").roles("DATA_MANAGER");

	private static final RequestPostProcessor ADMIN = user("mk-admin").roles(TestRoles.ADMIN_NAMES);

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	AuditLog audit;

	@TempDir
	Path temp;

	/** 관계의 제안의 저장 (모듈 assist). 근거의 글이 실리는 답을 훑으려고 제안을 직접 넣는다: 모델을 부르지 않는다. */
	@Autowired
	com.altumlab.tabnit.assist.RelationSuggestions relationSuggestions;

	/**
	 * 모델 자리를 켠다: 꺼져 있으면 관계의 제안의 주소가 409 라 그 답을 훑을 수 없다 (카드 N-06). 이 시험은 모델을 부르지
	 * 않는다: 주소는 아무도 듣지 않는 이 PC 의 포트다.
	 */
	@org.springframework.test.context.DynamicPropertySource
	static void enableModelSlot(org.springframework.test.context.DynamicPropertyRegistry registry) {
		registry.add("tabnit.model.enabled", () -> "true");
		registry.add("tabnit.model.base-url", () -> "http://127.0.0.1:9/v1");
		registry.add("tabnit.model.chat-model", () -> "made-up-chat");
	}

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	@Test
	void 가릴_속성의_값은_권한이_없는_토큰의_어느_답에도_나오지_않고_권한이_있으면_그대로_나온다() throws Exception {
		String packId = "mk-masked";
		Path pack = load(packId, true);
		String entity = packId + "|운영지침|G-01";

		// 판 올리기: 토큰이 값을 바꿔 올린다. 값을 넣는 쪽도 권한을 따른다: 답의 바뀐 값의 앞뒤가 가려진다.
		String uploaded = submit(packId, "guideline", "2026-03-01", guidelines(SECOND), TOKEN);
		assertThat(uploaded).doesNotContain(FIRST).doesNotContain(SECOND);
		List<Boolean> masked = JsonPath.read(uploaded, "$.changes[*].changedValues[?(@.attributeName == '" + SENSITIVE + "')].masked");
		assertThat(masked).isNotEmpty().containsOnly(true);
		assertThat(JsonPath.<List<Object>>read(uploaded, "$.changes[*].changedValues[?(@.attributeName == '" + SENSITIVE + "')].after"))
			.containsOnlyNulls();
		String editionId = JsonPath.read(uploaded, "$.editionId");
		String changeEventId = JsonPath.<List<String>>read(uploaded, "$.changes[*].changeEventId").get(0);

		// 속성 값: 그 속성에 값이 있다는 것과 유효기간은 주고, 값은 주지 않는다.
		String values = body(get("/api/v1/attribute-values").param("entityId", entity).param("asOf", "2026-03-01"), TOKEN);
		assertThat(values).doesNotContain(SECOND);
		assertThat(JsonPath.<List<Boolean>>read(values, "$.values[?(@.attributeName == '" + SENSITIVE + "')].masked")).containsExactly(true);
		assertThat(JsonPath.<List<Object>>read(values, "$.values[?(@.attributeName == '" + SENSITIVE + "')].value")).containsOnlyNulls();
		assertThat(JsonPath.<List<String>>read(values, "$.values[?(@.attributeName == '" + SENSITIVE + "')].validFrom"))
			.containsExactly("2026-03-01");
		// 다른 속성은 그대로다.
		assertThat(JsonPath.<List<Boolean>>read(values, "$.values[?(@.attributeName != '" + SENSITIVE + "')].masked")).isNotEmpty()
			.containsOnly(false);
		// 가려서 준 것이 감사 기록에 남는다 (값은 남지 않는다).
		assertThat(this.audit.page(new com.altumlab.tabnit.common.AuditFilter("token:mk-plain", "getAttributeValuesAsOf", null, null,
				null, null), 0, 5).records()).anySatisfy(row -> assertThat(row.detail()).contains("masked=true").doesNotContain(SECOND));

		// 권한이 있으면 그대로 나온다: 사람 (역할)과, 그 권한을 준 토큰.
		for (RequestPostProcessor seeing : List.of(PERSON, SEEING_TOKEN)) {
			String seen = body(get("/api/v1/attribute-values").param("entityId", entity).param("asOf", "2026-03-01"), seeing);
			assertThat(JsonPath.<List<String>>read(seen, "$.values[?(@.attributeName == '" + SENSITIVE + "')].value")).containsExactly(SECOND);
			assertThat(JsonPath.<List<Boolean>>read(seen, "$.values[*].masked")).containsOnly(false);
		}
		String edition = body(get("/api/v1/edition").param("editionId", editionId), PERSON);
		assertThat(edition).contains(FIRST).contains(SECOND);

		// 찾기: 권한이 없으면 가릴 속성의 값으로는 찾아지지 않고, 그 속성으로 거르지 못한다. 키와 다른 속성으로는 찾는다.
		assertThat(JsonPath.<Integer>read(body(get("/api/v1/entities").param("packId", packId).param("q", SECOND), TOKEN), "$.total"))
			.isZero();
		assertThat(JsonPath.<Integer>read(body(get("/api/v1/entities").param("packId", packId).param("q", SECOND), PERSON), "$.total"))
			.isEqualTo(1);
		assertThat(JsonPath.<Integer>read(body(get("/api/v1/entities").param("packId", packId).param("q", "G-01"), TOKEN), "$.total"))
			.isPositive();
		this.mvc
			.perform(get("/api/v1/entities").param("packId", packId).param("attribute", SENSITIVE).param("attributeValue", SECOND)
				.with(TOKEN))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("SENSITIVE_READ_REQUIRED"));
		this.mvc
			.perform(get("/api/v1/entities").param("packId", packId).param("attribute", SENSITIVE).param("attributeValue", SECOND)
				.with(PERSON))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(1));

		// 검증 질문의 결과: 가릴 속성이 있는 Pack 의 것은 권한이 있어야 본다.
		this.mvc.perform(get("/api/v1/verification-results").param("packId", packId).with(TOKEN))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("SENSITIVE_READ_REQUIRED"));

		// Pack 의 정의에는 가릴 속성이라는 것이 보인다 (값이 아니다).
		String definition = body(get("/api/v1/pack-definition").param("packId", packId), TOKEN);
		assertThat(JsonPath.<List<String>>read(definition, "$.attributes[?(@.sensitive == true)].name")).containsExactly(SENSITIVE);

		// 관계의 제안 (카드 N-06): 근거가 가릴 속성의 글인 제안. 제안한 뒤에 그 속성이 가릴 속성이 된 경우와 같다.
		this.relationSuggestions.add(packId, "지침적용", java.time.LocalDate.parse("2026-03-01"),
				List.of(new com.altumlab.tabnit.assist.RelationSuggestions.New(entity, packId + "|운영지침|G-02", entity, SENSITIVE,
						"주기는 " + FIRST + " 이다", new java.math.BigDecimal("0.500"))),
				"made-up-chat", "mk-manager", java.time.Instant.parse("2026-03-02T00:00:00Z"));
		String suggestions = body(get("/api/v1/relation-suggestions").param("packId", packId), TOKEN);
		assertThat(JsonPath.<List<Boolean>>read(suggestions, "$.suggestions[*].evidence.masked")).containsExactly(true);
		assertThat(body(get("/api/v1/relation-suggestions").param("packId", packId), PERSON)).contains(FIRST);

		// 훑기: 값이 실릴 수 있는 조회들을 토큰으로 불러, 두 값의 글자가 어디에도 없는지 본다.
		List<MockHttpServletRequestBuilder> sweep = List.of(
				get("/api/v1/edition").param("editionId", editionId),
				get("/api/v1/edition-comparison").param("fromEditionId", packId + "|guideline|1").param("toEditionId", editionId),
				get("/api/v1/change-events").param("packId", packId),
				get("/api/v1/unprocessed-changes").param("packId", packId),
				get("/api/v1/rule-simulation").param("changeEventId", changeEventId),
				get("/api/v1/attribute-values").param("entityId", entity).param("asOf", "2026-01-01"),
				get("/api/v1/entities").param("packId", packId),
				get("/api/v1/relations").param("entityId", entity).param("asOf", "2026-03-01"),
				get("/api/v1/relation-map").param("entityId", entity).param("asOf", "2026-03-01"),
				get("/api/v1/pack-relation-map").param("packId", packId).param("asOf", "2026-03-01"),
				get("/api/v1/impact").param("entityId", entity).param("asOf", "2026-03-01"),
				get("/api/v1/actions").param("packId", packId),
				get("/api/v1/constraint-violations").param("packId", packId).param("asOf", "2026-03-01"),
				get("/api/v1/quarantined-rows").param("packId", packId),
				get("/api/v1/unreadable-rows").param("packId", packId),
				get("/api/v1/pack-definition").param("packId", packId),
				// 카드 T-13: 값의 곁을 지나는 나머지 조회와 내보내기. 뒤에 값이 더해지면 여기서 잡힌다.
				get("/api/v1/editions").param("packId", packId),
				get("/api/v1/action-groups").param("packId", packId),
				get("/api/v1/action-exports").param("packId", packId).param("format", "csv"),
				get("/api/v1/impact-target-exports").param("changeEventId", changeEventId).param("format", "csv"),
				get("/api/v1/relation-exports").param("entityId", entity).param("asOf", "2026-03-01").param("format", "csv"),
				get("/api/v1/relation-map-node-exports").param("entityId", entity).param("asOf", "2026-03-01").param("format", "csv"),
				get("/api/v1/impact-scopes").param("changeEventId", changeEventId),
				get("/api/v1/relation-path").param("fromEntityId", entity).param("toEntityId", entity).param("asOf", "2026-03-01"),
				get("/api/v1/notifications"),
				// 카드 N-06: 관계의 제안의 근거의 글.
				get("/api/v1/relation-suggestions").param("packId", packId));
		for (MockHttpServletRequestBuilder request : sweep) {
			String answer = body(request, TOKEN);
			assertThat(answer).as("토큰의 답에 가릴 속성의 값이 있다").doesNotContain(FIRST).doesNotContain(SECOND);
		}
		// 같은 조회를 사람이 부르면 값이 나오는 곳이 있다: 훑는 것이 값이 실리는 조회를 실제로 지난다.
		assertThat(body(sweep.get(0), PERSON)).contains(SECOND);
		assertThat(body(sweep.get(1), PERSON)).contains(SECOND);
		assertThat(body(sweep.get(5), PERSON)).contains(FIRST);
		assertThat(pack).isNotNull();
	}

	@Test
	void 가릴_속성이_없는_Pack_의_답은_권한이_없는_토큰에도_앞과_같다() throws Exception {
		String packId = "mk-plain";
		load(packId, false);

		String uploaded = submit(packId, "guideline", "2026-03-01", guidelines(SECOND), TOKEN);
		assertThat(uploaded).contains(FIRST).contains(SECOND);
		assertThat(JsonPath.<List<Boolean>>read(uploaded, "$.changes[*].changedValues[*].masked")).isNotEmpty().containsOnly(false);
		String values = body(
				get("/api/v1/attribute-values").param("entityId", packId + "|운영지침|G-01").param("asOf", "2026-03-01"), TOKEN);
		assertThat(JsonPath.<List<String>>read(values, "$.values[?(@.attributeName == '" + SENSITIVE + "')].value")).containsExactly(SECOND);
		assertThat(JsonPath.<Integer>read(body(get("/api/v1/entities").param("packId", packId).param("q", SECOND), TOKEN), "$.total"))
			.isEqualTo(1);
		this.mvc.perform(get("/api/v1/verification-results").param("packId", packId).with(TOKEN)).andExpect(status().isOk());
	}

	@Test
	void 가릴_속성을_값이_드러나는_자리에_쓴_Pack_은_적재하지_않는다() throws Exception {
		String flag = "    rdfs:label \"점검 주기 (일)\" ;\n    tabnit:sensitive true ;";
		String label = "    rdfs:label \"점검 주기 (일)\" ;";
		// 키의 열에서 읽는다.
		assertThat(rejected("mk-bad-key", text -> text.replace(label, flag)
			.replace("tabnit:property ex:점검주기일 ; tabnit:column \"점검주기일\"", "tabnit:property ex:점검주기일 ; tabnit:column \"지침번호\"")))
			.anySatisfy(message -> assertThat(message).contains("키의 열").contains("지침번호"));
		// 가리지 않는 속성과 같은 열에서 읽는다.
		assertThat(rejected("mk-bad-shared", text -> text.replace(label, flag)
			.replace("tabnit:property ex:점검주기일 ; tabnit:column \"점검주기일\"", "tabnit:property ex:점검주기일 ; tabnit:column \"제목\"")))
			.anySatisfy(message -> assertThat(message).contains("같은 열").contains("제목").contains("지침제목"));
		// 조치의 기한을 세는 속성, 담당자 배정의 범위 속성.
		String partner = "    rdfs:label \"협약일\" ;";
		assertThat(PackCopies.SOURCE.resolve("ontology.ttl")).content(StandardCharsets.UTF_8).contains(partner);
		assertThat(rejected("mk-bad-due", text -> text.replace(partner, partner + "\n    tabnit:sensitive true ;")
			.replace("tabnit:ruleNo \"0002\" ;",
					"tabnit:ruleNo \"0002\" ;\n    tabnit:dueFromSubject tabnit:ImpactTarget ;\n    tabnit:dueFromProperty ex:협약일 ;")))
			.anySatisfy(message -> assertThat(message).contains("기한을 세는 속성").contains("0002"));
		assertThat(rejected("mk-bad-scope", text -> text.replace(partner, partner + "\n    tabnit:sensitive true ;")
			.replace("tabnit:ruleNo \"0002\" ;",
					"tabnit:ruleNo \"0002\" ;\n    tabnit:assigneeRole \"지어낸-역할\" ;\n    tabnit:assigneeScopeProperty ex:협약일 ;")))
			.anySatisfy(message -> assertThat(message).contains("담당자 배정의 범위 속성").contains("0002"));
		// 유효기간의 열로도 읽는다: 유효기간은 가리지 않아 값이 날짜로 드러난다 (카드 B-49, D2 AD-586).
		String mapped = "tabnit:property ex:협약일 ; tabnit:column \"협약일\" ;";
		assertThat(rejected("mk-bad-period", text -> text.replace(partner, partner + "\n    tabnit:sensitive true ;")
			.replace(mapped, mapped + " tabnit:validFromColumn \"협약일\" ;")))
			.anySatisfy(message -> assertThat(message).contains("유효기간의 열").contains("협약일"));
	}

	// ── 가릴 속성의 표시를 끄는 변경 (카드 B-49, D2 AD-586) ─────────────────────────

	@Test
	void 가릴_속성의_표시를_끄는_되돌리기는_가린_값_보기_권한이_없으면_거부하고_있으면_된다() throws Exception {
		String packId = "mk-unmask";
		String label = "    rdfs:label \"점검 주기 (일)\" ;";
		// 첫 적재: 표시가 없다. 둘째 적재: 표시를 켠다. 첫 적재로 되돌리면 표시가 꺼진다.
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		PackCopies.load(this.dataSource, this.temp, packId, text -> text.replace(label, label + "\n    tabnit:sensitive true ;"));
		String rollback = "{ \"packId\": \"" + packId + "\", \"seq\": 1 }";

		this.mvc.perform(post("/api/v1/pack-rollbacks").contentType(MediaType.APPLICATION_JSON).content(rollback).with(TOKEN).with(csrf()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code", is("SENSITIVE_READ_REQUIRED")))
			.andExpect(jsonPath("$.detail", org.hamcrest.Matchers.containsString(SENSITIVE)));
		// 바뀌지 않았다: 표시는 그대로다.
		assertThat(JsonPath.<List<Boolean>>read(body(get("/api/v1/pack-definition").param("packId", packId), PERSON),
				"$.attributes[?(@.name == '" + SENSITIVE + "')].sensitive")).containsExactly(true);

		// 가린 값 보기가 있는 사람은 된다.
		this.mvc.perform(post("/api/v1/pack-rollbacks").contentType(MediaType.APPLICATION_JSON).content(rollback).with(ADMIN).with(csrf()))
			.andExpect(status().isOk());
		assertThat(JsonPath.<List<Boolean>>read(body(get("/api/v1/pack-definition").param("packId", packId), PERSON),
				"$.attributes[?(@.name == '" + SENSITIVE + "')].sensitive")).containsExactly(false);
		// 표시를 켜는 쪽 (둘째 적재로 되돌리기)은 그 권한이 없어도 된다.
		this.mvc.perform(post("/api/v1/pack-rollbacks").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"packId\": \"" + packId + "\", \"seq\": 2 }").with(TOKEN).with(csrf())).andExpect(status().isOk());
	}

	/** 그 사본을 적재하면 거부되는가. 거부의 문제의 문구들을 준다. */
	private List<String> rejected(String packId, java.util.function.UnaryOperator<String> change) throws Exception {
		Path copy = PackCopies.copyInto(this.temp.resolve(packId + "-dir"), packId, change);
		try {
			new com.altumlab.tabnit.pack.PackLoader(this.dataSource).load(copy, java.time.Instant.parse("2026-07-01T00:00:00Z"));
		}
		catch (com.altumlab.tabnit.pack.PackInvalidException e) {
			return e.problems().stream().map(com.altumlab.tabnit.pack.PackProblem::message).toList();
		}
		throw new AssertionError("Pack " + packId + " 이 적재됐다: 거부되어야 한다");
	}

	@Test
	void 등록이_가릴_속성의_제약을_어기면_답의_어느_글에도_넣은_값이_없다() throws Exception {
		String packId = "mk-register";
		// 가릴 속성에 제약을 건다: 점검 주기는 1 이상이다.
		PackCopies.load(this.dataSource, this.temp, packId,
				text -> text.replace("    rdfs:label \"점검 주기 (일)\" ;", "    rdfs:label \"점검 주기 (일)\" ;\n    tabnit:sensitive true ;"));
		// 시험용 Pack 의 제약에 점검 주기의 제약이 있어야 이 시험이 볼 것이 있다.
		assertThat(PackCopies.SOURCE.resolve("constraints.ttl")).content(StandardCharsets.UTF_8).contains("ex:점검주기일");
		String sent = "-7743";
		String answer = this.mvc
			.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/entities").with(TOKEN).with(csrf())
				.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
				.content("{ \"packId\": \"" + packId + "\", \"entityType\": \"운영지침\", \"key\": \"G-91\", \"effectiveDate\": \"2026-05-01\","
						+ " \"values\": { \"지침제목\": \"지어낸 지침\", \"" + SENSITIVE + "\": " + sent + " } }"))
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		assertThat(answer).contains("CONSTRAINT").doesNotContain("7743");
		assertThat(JsonPath.<List<Boolean>>read(answer, "$.violations[*].masked")).isNotEmpty().contains(true);
	}

	/** 지침의 판: 점검 주기에 다른 곳에 나오지 않는 수를 넣는다. */
	private static String guidelines(String cycle) {
		return "지침번호,제목,점검주기일\nG-01,방문 건강 관리 운영 기준," + cycle + "\nG-02,감염병 대응 교육 운영 기준,90\n";
	}

	private Path load(String packId, boolean sensitive) throws Exception {
		Path pack = PackCopies.load(this.dataSource, this.temp, packId,
				text -> sensitive ? text.replace("    rdfs:label \"점검 주기 (일)\" ;", "    rdfs:label \"점검 주기 (일)\" ;\n    tabnit:sensitive true ;")
						: text);
		submit(packId, "program", "2026-01-01", Files.readString(pack.resolve("data/program-v1.csv"), StandardCharsets.UTF_8), ADMIN);
		submit(packId, "guideline", "2026-01-01", guidelines(FIRST), ADMIN);
		submit(packId, "guideline-program", "2026-01-01",
				Files.readString(pack.resolve("data/guideline-program-v1.csv"), StandardCharsets.UTF_8), ADMIN);
		return pack;
	}

	private String submit(String packId, String source, String date, String csv, RequestPostProcessor who) throws Exception {
		return this.mvc
			.perform(multipart("/api/v1/editions").with(who).with(csrf()).param("packId", packId).param("inputSourceId", source)
				.param("effectiveDate", date)
				.file(new MockMultipartFile("file", source + ".csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8))))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
	}

	private String body(MockHttpServletRequestBuilder request, RequestPostProcessor who) throws Exception {
		return this.mvc.perform(request.with(who)).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
	}
}
