package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditRecord;
import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * N-07 (둘째 조각): 온톨로지의 초안의 제안 (규격의 suggestRuleDraftOntology. 기능 7-6, D2 AD-620).
 *
 * <p>모델은 이 시험이 띄우는 흉내 낸 모델 서버 (이 PC 안에서만 뜬다)다: 적어 둔 답을 준다. 실제 모델을 부르지 않는다.
 * 제안이 작업 사본에 들어가지 않는 것, 받을 수 없는 줄만 걸러지는 것, 준 글이 감사 기록에 남지 않는 것을 본다.
 * 시험용 Pack 의 사본을 쓴다. 모든 이름과 글은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RuleDraftSuggestionsApiTests {

	private static final ObjectMapper JSON = new ObjectMapper();

	private static final String PATH = "/api/v1/rule-draft-ontology-suggestions";

	private static final RequestPostProcessor AUTHOR = user("rs-author").roles("RULE_MANAGER");

	private static final RequestPostProcessor OFFICER = user("rs-officer").roles(TestRoles.OFFICER_NAMES);

	/** 모델이 받은 요청의 본문들과, 다음에 줄 답의 글과 상태. */
	private static final List<JsonNode> ASKED = new CopyOnWriteArrayList<>();

	private static volatile String reply = "{}";

	private static volatile int modelStatus = 200;

	private static final HttpServer MODEL = model();

	private static HttpServer model() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/", RuleDraftSuggestionsApiTests::answer);
			server.start();
			return server;
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	private static synchronized void answer(HttpExchange exchange) throws IOException {
		ASKED.add(JSON.readTree(exchange.getRequestBody().readAllBytes()));
		byte[] body = JSON.writeValueAsBytes(Map.of("choices", List.of(Map.of("message", Map.of("role", "assistant", "content", reply)))));
		exchange.sendResponseHeaders(modelStatus, body.length);
		exchange.getResponseBody().write(body);
		exchange.close();
	}

	@AfterAll
	static void stop() {
		MODEL.stop(0);
	}

	@DynamicPropertySource
	static void enable(DynamicPropertyRegistry registry) {
		registry.add("tabnit.model.enabled", () -> "true");
		registry.add("tabnit.model.base-url", () -> "http://127.0.0.1:" + MODEL.getAddress().getPort() + "/v1");
		registry.add("tabnit.model.chat-model", () -> "made-up-chat");
	}

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	ObjectMapper json;

	@Autowired
	AuditLog audit;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		ASKED.clear();
		reply = "{}";
		modelStatus = 200;
	}

	@Test
	void 글을_주면_초안을_돌려주고_받을_수_없는_줄만_거르며_작업_사본과_감사_기록에_글이_남지_않는다() throws Exception {
		String packId = "rs-flow";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		String created = body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		String untouched = JsonPath.read(created, "$.draft.contentHash");
		String loadedType = JsonPath.<List<String>>read(created, "$.draft.ontology.entityTypes[*].name").get(0);
		// 이 작업 사본에서 손으로 더한 유형도 "있는 것"이다: 그 이름의 제안은 거르고, 그 유형을 가리키는 제안은 받는다.
		body(call("/api/v1/rule-draft-entity-types", Map.of("packId", packId, "name", "손으로더한유형", "label", "손으로 더한 유형")), AUTHOR);
		String edited = JsonPath.read(body(get("/api/v1/rule-draft").param("packId", packId), AUTHOR), "$.draft.contentHash");
		reply = this.json.writeValueAsString(Map.of(
				"entityTypes", List.of(Map.of("name", "제안유형", "label", "제안 유형", "parents", List.of(loadedType)),
						Map.of("name", "손으로더한유형", "label", "겹친다"), Map.of("name", loadedType, "label", "겹친다")),
				"relationTypes", List.of(Map.of("name", "제안관계", "label", "제안 관계", "sourceType", "제안유형", "targetType",
						"손으로더한유형", "impactDirection", "BOTH"),
						Map.of("name", "틀린관계", "label", "틀린 관계", "sourceType", "없는유형", "targetType", loadedType,
								"impactDirection", "BOTH")),
				"attributes", List.of(Map.of("name", "제안속성", "label", "제안 속성", "entityType", "제안유형", "valueFormat", "DATE"))));
		long mark = this.audit.lastId();
		String material = "지어낸 업무의 글 8842: 제안 유형은 손으로 더한 유형과 이어진다.";

		String suggested = body(call(PATH, Map.of("packId", packId, "text", material)), AUTHOR);

		assertThat(JsonPath.<List<String>>read(suggested, "$.entityTypes[*].name")).containsExactly("제안유형");
		assertThat(JsonPath.<List<List<String>>>read(suggested, "$.entityTypes[*].parents")).containsExactly(List.of(loadedType));
		assertThat(JsonPath.<List<Map<String, Object>>>read(suggested, "$.relationTypes")).singleElement()
			.satisfies(one -> assertThat(one).containsEntry("name", "제안관계")
				.containsEntry("sourceType", "제안유형")
				.containsEntry("targetType", "손으로더한유형")
				.containsEntry("impactDirection", "BOTH"));
		assertThat(JsonPath.<List<Map<String, Object>>>read(suggested, "$.attributes")).singleElement()
			.satisfies(one -> assertThat(one).containsEntry("name", "제안속성").containsEntry("valueFormat", "DATE"));
		assertThat(JsonPath.<List<String>>read(suggested, "$.skipped[*].kind")).containsExactly("ENTITY_TYPE", "ENTITY_TYPE",
				"RELATION_TYPE");
		assertThat(JsonPath.<List<String>>read(suggested, "$.skipped[*].name")).containsExactly("손으로더한유형", loadedType, "틀린관계");
		// 모델에게는 작업 사본의 정의의 이름과 준 글이 갔다.
		assertThat(ASKED).hasSize(1);
		String asked = ASKED.get(0).path("messages").path(1).path("content").asString();
		assertThat(asked).contains(loadedType, "손으로더한유형", material);
		// 제안은 작업 사본에 들어가지 않았다.
		String after = body(get("/api/v1/rule-draft").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<String>read(after, "$.draft.contentHash")).isEqualTo(edited).isNotEqualTo(untouched);
		assertThat(JsonPath.<List<String>>read(after, "$.draft.ontology.entityTypes[*].name")).doesNotContain("제안유형");
		// 감사 기록: 누가 어느 Pack 에 청했고 몇 줄을 받았는지. 준 글과 제안의 이름은 남지 않는다.
		List<AuditRecord> rows = this.audit.after(mark).stream().filter(row -> row.action().equals("suggestRuleDraftOntology")).toList();
		assertThat(rows).isNotEmpty();
		AuditRecord finished = rows.get(rows.size() - 1);
		assertThat(finished.actor()).isEqualTo("rs-author");
		assertThat(finished.target()).contains("packId=rs-flow");
		assertThat(finished.detail()).contains("model=made-up-chat").contains("entityTypes=1").contains("relationTypes=1")
			.contains("attributes=1").contains("skipped=3");
		assertThat(String.valueOf(finished.detail()) + finished.target()).doesNotContain("8842").doesNotContain("제안유형");

		// 사람이 고른 것은 손으로 더하는 길로 들어간다.
		String added = body(call("/api/v1/rule-draft-entity-types",
				Map.of("packId", packId, "name", "제안유형", "label", "고친 이름표", "parents", List.of(loadedType))), AUTHOR);
		assertThat(JsonPath.<List<String>>read(added, "$.draft.ontology.entityTypes[?(@.name == '제안유형')].state")).containsExactly("ADDED");
	}

	@Test
	void 틀린_청은_모델을_부르기_전에_거부하고_모델이_답하지_않거나_읽을_수_없는_답을_주면_까닭을_알린다() throws Exception {
		String packId = "rs-reject";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		// 작업 사본이 없다.
		send(call(PATH, Map.of("packId", packId, "text", "지어낸 글")), AUTHOR).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_NOT_FOUND")));
		body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		// 빈 글, 글이 아닌 것, 너무 긴 글.
		for (Object text : new Object[] { " ", 7, "글".repeat(20_001) }) {
			send(call(PATH, Map.of("packId", packId, "text", text)), AUTHOR).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code", is("INVALID_SUGGESTION_MATERIAL")))
				.andExpect(jsonPath("$.field", is("text")));
		}
		send(call(PATH, Map.of("packId", packId)), AUTHOR).andExpect(status().isBadRequest());
		assertThat(ASKED).isEmpty();

		// 모델이 초안이 아닌 글을 줬다, 모델이 오류로 답했다.
		reply = "초안을 만들지 못했습니다.";
		send(call(PATH, Map.of("packId", packId, "text", "지어낸 글")), AUTHOR).andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code", is("DOCUMENT_MODEL_UNAVAILABLE")));
		modelStatus = 500;
		send(call(PATH, Map.of("packId", packId, "text", "지어낸 글")), AUTHOR).andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code", is("DOCUMENT_MODEL_UNAVAILABLE")));

		// 작업 사본을 만든 뒤에 Pack 이 다시 적재됐다: 작업 사본의 다른 주소와 같은 오류로 알리고 모델을 부르지 않는다.
		modelStatus = 200;
		reply = "{}";
		int askedBefore = ASKED.size();
		PackCopies.load(this.dataSource, this.temp, packId, text -> text.replace("rdfs:label \"의료사업\"", "rdfs:label \"의료 사업\""));
		send(call(PATH, Map.of("packId", packId, "text", "지어낸 글")), AUTHOR).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_PACK_CHANGED")));
		assertThat(ASKED).hasSize(askedBefore);
	}

	@Test
	void Pack_관리_권한이_없거나_로그인하지_않았으면_청하지_못한다() throws Exception {
		send(call(PATH, Map.of("packId", "rs-any", "text", "지어낸 글")), OFFICER).andExpect(status().isForbidden());
		this.mvc.perform(call(PATH, Map.of("packId", "rs-any", "text", "지어낸 글")).with(csrf())).andExpect(status().isUnauthorized());
		assertThat(ASKED).isEmpty();
	}

	private MockHttpServletRequestBuilder call(String path, Map<String, Object> body) {
		return post(path).contentType(MediaType.APPLICATION_JSON).content(this.json.writeValueAsString(body));
	}

	private ResultActions send(MockHttpServletRequestBuilder request, RequestPostProcessor who) throws Exception {
		return this.mvc.perform(request.with(who).with(csrf()));
	}

	private String body(MockHttpServletRequestBuilder request, RequestPostProcessor who) throws Exception {
		return send(request, who).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
	}
}
