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

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * N-04 (규칙 워크벤치 화면과 문서 화면의 조각): AI 도우미가 그 두 화면에서 답한다 (규격의 askAssistant. D2 AD-618, AD-624).
 *
 * <p>문서 통합을 켠 서버로 본다 (문서 화면은 켠 설치에만 있다): 그래서 {@link AssistantApiTests} 와 따로 둔다. 모델은 이 시험이
 * 띄우는 흉내 낸 모델 서버다: 적어 둔 답을 차례로 준다. 답의 글은 견주지 않는다: 서버가 정한 대로 읽는가, 자료의 카드가 화면이
 * 부르는 조회의 답과 같은 값, 같은 수, 같은 차례인가, 화면을 볼 수 없는 사람에게 거부하는가를 본다. 모든 이름과 값은 지어낸
 * 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class AssistantRuleScreensApiTests {

	private static final ObjectMapper JSON = new ObjectMapper();

	/** 모델이 받은 요청의 본문들과, 차례로 줄 답 (choices[0].message 의 JSON). */
	private static final List<JsonNode> ASKED = new CopyOnWriteArrayList<>();

	private static final Deque<String> REPLIES = new ArrayDeque<>();

	private static final HttpServer MODEL = model();

	/** 원문을 둘 폴더. 설정을 읽을 때 있어야 해서 시험의 임시 폴더보다 먼저 만든다. */
	private static final Path ORIGINALS = originals();

	private static HttpServer model() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/", AssistantRuleScreensApiTests::answer);
			server.start();
			return server;
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	private static Path originals() {
		try {
			return Files.createTempDirectory("tabnit-assistant-documents-test");
		}
		catch (IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	private static synchronized void answer(HttpExchange exchange) throws IOException {
		ASKED.add(JSON.readTree(exchange.getRequestBody().readAllBytes()));
		String message = REPLIES.isEmpty() ? "{\"content\":\"적어 둔 답이 더 없다\"}" : REPLIES.poll();
		byte[] body = ("{\"choices\":[{\"message\":" + message + "}]}").getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(200, body.length);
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
		registry.add("tabnit.assistant.enabled", () -> "true");
		registry.add("tabnit.documents.enabled", () -> "true");
		registry.add("tabnit.documents.volume-dir", ORIGINALS::toString);
	}

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	EditionProcessing processing;

	@Autowired
	DocumentBindings bindings;

	@Autowired
	com.altumlab.tabnit.pack.PackDefinitions definitions;

	@TempDir
	Path temp;

	MockMvc mvc;

	/** 규칙 워크벤치를 보는 사람 둘 (쓴 사람은 스스로 승인하지 못한다)과, 그 화면을 보지 못하는 사람. */
	private static final RequestPostProcessor AUTHOR = user("ars-author").roles("RULE_MANAGER");

	private static final RequestPostProcessor OFFICER = user("ars-officer").roles(TestRoles.OFFICER_NAMES);

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		ASKED.clear();
		synchronized (AssistantRuleScreensApiTests.class) {
			REPLIES.clear();
		}
	}

	private static synchronized void reply(String message) {
		REPLIES.add(message);
	}

	private Path submit(Path pack, String packId, String inputSource, String file, String effectiveDate) throws Exception {
		this.processing.submit(packId, inputSource, file, Files.readAllBytes(pack.resolve("data/" + file)), LocalDate.parse(effectiveDate));
		return pack;
	}

	private static String question(String screen, String packId, String focusId, String asOf, String question, String questionId) {
		ObjectNode body = JSON.createObjectNode().put("screen", screen).put("packId", packId).put("focusId", focusId).put("question", question)
			.put("questionId", questionId);
		if (asOf != null) {
			body.put("asOf", asOf);
		}
		return body.toString();
	}

	private MockHttpServletRequestBuilder asking(RequestPostProcessor who, String body) {
		return post("/api/v1/assistant-answers").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body);
	}

	/** 묻고, 답의 줄들을 읽는다. */
	private List<JsonNode> ask(RequestPostProcessor who, String body) throws Exception {
		String text = this.mvc.perform(asking(who, body)).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		List<JsonNode> lines = new ArrayList<>();
		for (String line : text.split("\n")) {
			if (!line.isBlank()) {
				lines.add(JSON.readTree(line));
			}
		}
		return lines;
	}

	private JsonNode read(RequestPostProcessor who, String path, String... params) throws Exception {
		MockHttpServletRequestBuilder request = get(path).with(who);
		for (int i = 0; i < params.length; i += 2) {
			request = request.param(params[i], params[i + 1]);
		}
		return JSON.readTree(this.mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8));
	}

	private JsonNode send(RequestPostProcessor who, String path, ObjectNode body) throws Exception {
		return JSON.readTree(this.mvc.perform(post(path).with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(body.toString())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
	}

	private static String fieldOf(JsonNode fact, String label) {
		for (JsonNode field : fact.path("fields")) {
			if (field.path("label").asString().equals(label)) {
				return field.path("value").asString();
			}
		}
		return null;
	}

	/** 카드의 줄 가운데 그 머리로 시작하는 것들. 차례는 카드의 것 그대로다. */
	private static List<String> linesOf(JsonNode fact, String head) {
		List<String> lines = new ArrayList<>();
		fact.path("lines").forEach(line -> {
			if (line.asString().startsWith(head)) {
				lines.add(line.asString());
			}
		});
		return lines;
	}

	private static List<String> tools(List<JsonNode> lines) {
		return lines.stream().map(line -> line.path("tool").asString("")).toList();
	}

	@Test
	void 규칙_워크벤치_화면의_정해진_물음은_작업_사본과_그_규칙의_조치를_화면의_조회와_같게_싣는다() throws Exception {
		String packId = "ars-bench";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		for (String[] edition : new String[][] { { "program", "program-v1.csv", "2026-01-01" }, { "guideline", "guideline-v1.csv", "2026-01-01" },
				{ "guideline-program", "guideline-program-v1.csv", "2026-01-01" }, { "guideline", "guideline-v2.csv", "2026-03-01" } }) {
			submit(pack, packId, edition[0], edition[1], edition[2]);
		}
		JsonNode actions = read(AUTHOR, "/api/v1/actions", "packId", packId);
		assertThat(actions.path("actions")).isNotEmpty();
		String ruleNo = actions.path("actions").get(0).path("ruleNo").asString();
		JsonNode definition = read(AUTHOR, "/api/v1/pack-definition", "packId", packId);

		// 작업 사본이 없을 때: 검토의 물음은 없다고 싣고, 이 규칙은 적재된 Pack 의 것으로 답한다.
		reply("{\"content\":\"작업 사본의 설명입니다.\"}");
		List<JsonNode> none = ask(AUTHOR, question("workbench", packId, null, null, "이 검토에서 무엇이 걸렸나요?", "workbench.review"));
		assertThat(tools(none)).containsExactly("get_rule_draft", "");
		JsonNode absent = none.get(1).path("facts").get(0);
		assertThat(absent.path("kind").asString()).isEqualTo("ruleDraft");
		assertThat(absent.path("refused").asBoolean()).isFalse();
		assertThat(fieldOf(absent, "작업 사본")).isEqualTo("없음");
		assertThat(fieldOf(absent, "상태")).isNull();
		assertThat(ASKED.get(0).has("tools")).isFalse();
		reply("{\"content\":\"규칙의 설명입니다.\"}");
		List<JsonNode> loaded = ask(AUTHOR, question("workbench", packId, ruleNo, null, "이 규칙은 언제 무엇을 만드나요?", "workbench.rule"));
		assertThat(tools(loaded)).containsExactly("get_workbench_rule", "");
		JsonNode loadedRule = loaded.get(1).path("facts").get(0);
		assertThat(loadedRule.path("kind").asString()).isEqualTo("workbenchRule");
		assertThat(loadedRule.path("id").asString()).isEqualTo(ruleNo);
		assertThat(fieldOf(loadedRule, "어디의 것")).isEqualTo("적재된 Pack");
		assertThat(fieldOf(loadedRule, "켜져 있는가")).isEqualTo("true");

		// 작업 사본을 만들어 그 규칙을 끄고 검토를 청한다.
		send(AUTHOR, "/api/v1/rule-drafts", JSON.createObjectNode().put("packId", packId));
		ObjectNode rule = null;
		for (JsonNode one : definition.path("rules")) {
			if (one.path("ruleNo").asString().equals(ruleNo)) {
				rule = ((ObjectNode) one.deepCopy()).put("enabled", false);
			}
		}
		assertThat(rule).isNotNull();
		ObjectNode edit = JSON.createObjectNode().put("packId", packId);
		edit.set("rule", rule);
		send(AUTHOR, "/api/v1/rule-draft-rules", edit);
		send(AUTHOR, "/api/v1/rule-draft-submissions", JSON.createObjectNode().put("packId", packId).put("note", "현장 요청"));
		JsonNode draft = read(AUTHOR, "/api/v1/rule-draft", "packId", packId).path("draft");

		// 이 검토에서 무엇이 걸렸나: 작업 사본의 상태, 청한 말, 규칙마다의 상태, 고친 것. 조회가 준 값과 수와 차례 그대로다.
		reply("{\"content\":\"검토의 설명입니다.\"}");
		List<JsonNode> review = ask(AUTHOR, question("workbench", packId, null, null, "이 검토에서 무엇이 걸렸나요?", "workbench.review"));
		JsonNode card = review.get(1).path("facts").get(0);
		assertThat(fieldOf(card, "작업 사본")).isNull();
		assertThat(fieldOf(card, "상태")).isEqualTo("REVIEW").isEqualTo(draft.path("status").asString());
		assertThat(fieldOf(card, "검토를 청한 사람")).isEqualTo("ars-author");
		assertThat(fieldOf(card, "검토를 청한 말")).isEqualTo("현장 요청");
		assertThat(fieldOf(card, "바탕의 버전")).isEqualTo(draft.path("baseVersion").asString());
		List<String> ruleLines = linesOf(card, "규칙 ");
		assertThat(ruleLines).hasSize(draft.path("rules").size());
		for (int i = 0; i < ruleLines.size(); i++) {
			JsonNode one = draft.path("rules").get(i);
			assertThat(ruleLines.get(i)).startsWith("규칙 " + one.path("rule").path("ruleNo").asString() + " ")
				.endsWith(": " + one.path("state").asString());
		}
		assertThat(ruleLines).filteredOn(line -> line.endsWith(": CHANGED")).singleElement().asString().startsWith("규칙 " + ruleNo + " ");
		assertThat(linesOf(card, "고친 것 ")).hasSize(draft.path("changes").size()).isNotEmpty();
		// 같은 물음에는 같은 자료다.
		reply("{\"content\":\"다른 글의 설명입니다.\"}");
		assertThat(ask(AUTHOR, question("workbench", packId, null, null, "이 검토에서 무엇이 걸렸나요?", "workbench.review")).get(1)
			.path("facts")).isEqualTo(review.get(1).path("facts"));

		// 이 규칙: 작업 사본이 있으면 작업 사본의 것 (화면이 보이는 것)이다.
		reply("{\"content\":\"규칙의 설명입니다.\"}");
		JsonNode drafted = ask(AUTHOR, question("workbench", packId, ruleNo, null, "이 규칙은 언제 무엇을 만드나요?", "workbench.rule")).get(1)
			.path("facts").get(0);
		assertThat(fieldOf(drafted, "어디의 것")).isEqualTo("작업 사본");
		assertThat(fieldOf(drafted, "작업 사본에서의 상태")).isEqualTo("CHANGED");
		assertThat(fieldOf(drafted, "켜져 있는가")).isEqualTo("false");
		assertThat(fieldOf(drafted, "할 일")).isEqualTo(rule.path("actionText").asString());

		// 이 규칙으로 지금까지 어떤 조치가 나왔나: 조치 화면의 조회를 규칙으로 거른 것과 같다.
		JsonNode byRule = read(AUTHOR, "/api/v1/actions", "packId", packId, "ruleNo", ruleNo, "limit", "20");
		reply("{\"content\":\"조치의 설명입니다.\"}");
		List<JsonNode> made = ask(AUTHOR, question("workbench", packId, ruleNo, null, "이 규칙으로 어떤 조치가 나왔나요?", "workbench.actions"));
		assertThat(tools(made)).containsExactly("list_actions", "");
		JsonNode listed = made.get(1).path("facts").get(0);
		assertThat(fieldOf(listed, "규칙으로 거름")).isEqualTo(ruleNo);
		assertThat(fieldOf(listed, "거른 전체의 수")).isEqualTo(byRule.path("total").asString());
		assertThat(listed.path("lines")).hasSize(byRule.path("actions").size());
		for (int i = 0; i < byRule.path("actions").size(); i++) {
			assertThat(listed.path("lines").get(i).asString()).endsWith("[" + byRule.path("actions").get(i).path("id").asString() + "]");
		}

		// 직접 적은 물음에서는 이 화면의 도구 넷을 모델이 고른다 ("비슷한 규칙이 이미 있나"는 규칙의 목록으로 본다).
		reply("{\"content\":\"읽지 않은 답\"}");
		ask(AUTHOR, question("workbench", packId, ruleNo, null, "비슷한 규칙이 이미 있나요?", null));
		assertThat(ASKED.get(ASKED.size() - 1).path("tools").findValuesAsString("name")).containsExactly("get_workbench_rule", "get_rule_draft",
				"list_rules", "list_actions", "search_manual");
		int before = ASKED.size();
		// 이 화면을 볼 수 없는 사람 (Pack 관리 권한이 없다)에게는 답하지 않는다. 열어 둔 규칙이 없으면 "이 규칙"을 묻지 못한다.
		this.mvc.perform(asking(OFFICER, question("workbench", packId, null, null, "물음", "workbench.review"))).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"));
		this.mvc.perform(asking(AUTHOR, question("workbench", packId, null, null, "물음", "workbench.rule"))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("ASSISTANT_FOCUS_REQUIRED"));
		assertThat(ASKED).hasSize(before);
		// 없는 규칙을 열어 두었다고 하면 읽지 못한 카드가 오고 설명은 없다.
		List<JsonNode> missing = ask(AUTHOR, question("workbench", packId, "없는-규칙", null, "이 규칙은 언제 무엇을 만드나요?", "workbench.rule"));
		assertThat(missing.get(1).path("facts").get(0).path("refused").asBoolean()).isTrue();
		assertThat(missing.get(1).path("text").isNull()).isTrue();
	}

	@Test
	void 문서_화면의_정해진_물음은_문서와_조각을_조회_시점으로_읽어_화면의_조회와_같게_싣는다() throws Exception {
		String packId = "ars-docs";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		assertThat(this.bindings.refresh(this.definitions.find(packId).orElseThrow(), pack, Instant.parse("2026-07-01T00:00:00Z"))).isEmpty();
		submit(pack, packId, "program", "program-v1.csv", "2026-01-01");
		String id = packId + "|절차서|PR-01";
		this.mvc.perform(multipart("/api/v1/documents")
			.file(new MockMultipartFile("file", "PR-01.txt", "text/plain", "사업 P-01 과 P-03 을 다룬다".getBytes(StandardCharsets.UTF_8)))
			.param("packId", packId).param("documentType", "절차서").param("documentNo", "PR-01").param("title", "첫 절차서")
			.param("revisionNo", "1").param("validFrom", "2026-02-01").with(OFFICER).with(csrf())).andExpect(status().isCreated());
		send(OFFICER, "/api/v1/document-revision-confirmations", JSON.createObjectNode().put("documentId", id).put("revisionNo", "1"));
		// 가리키는 개체의 값이 바뀐다: 그 날부터 문서가 낡았다.
		submit(pack, packId, "program", "program-v2.csv", "2026-03-01");
		JsonNode detail = read(OFFICER, "/api/v1/document", "documentId", id, "asOf", "2026-03-15");
		assertThat(detail.path("stale").asBoolean()).isTrue();

		// 이 문서는 왜 낡았다고 나오나: 문서 하나. 개정, 연결, 낡은 근거가 조회가 준 수와 차례 그대로다.
		reply("{\"content\":\"낡은 까닭의 설명입니다.\"}");
		List<JsonNode> stale = ask(OFFICER, question("documents", packId, id, "2026-03-15", "이 문서는 왜 낡았다고 나오나요?", "documents.stale"));
		assertThat(tools(stale)).containsExactly("get_document", "");
		JsonNode answer = stale.get(1);
		assertThat(answer.path("basis").path("asOf").asString()).isEqualTo("2026-03-15");
		JsonNode card = answer.path("facts").get(0);
		assertThat(card.path("kind").asString()).isEqualTo("document");
		assertThat(card.path("id").asString()).isEqualTo(id);
		assertThat(card.path("title").asString()).contains("첫 절차서");
		assertThat(fieldOf(card, "조회 시점")).isEqualTo("2026-03-15");
		assertThat(fieldOf(card, "낡았는가")).isEqualTo("true");
		assertThat(fieldOf(card, "낡은 근거의 수")).isEqualTo(detail.path("staleReasonTotal").asString());
		assertThat(linesOf(card, "개정 ")).hasSize(detail.path("revisions").size());
		List<String> links = linesOf(card, "연결 ");
		assertThat(links).hasSize(detail.path("links").size()).isNotEmpty();
		for (int i = 0; i < links.size(); i++) {
			assertThat(links.get(i)).contains("[" + detail.path("links").get(i).path("entityId").asString() + "]");
		}
		List<String> reasons = linesOf(card, "낡은 근거 ");
		assertThat(reasons).hasSize(detail.path("staleReasons").size()).isNotEmpty();
		for (int i = 0; i < reasons.size(); i++) {
			JsonNode reason = detail.path("staleReasons").get(i);
			assertThat(reasons.get(i)).startsWith("낡은 근거 " + reason.path("changedOn").asString() + ": ")
				.contains(reason.path("entityId").asString()).contains(reason.path("name").asString());
		}
		assertThat(ASKED.get(0).has("tools")).isFalse();
		// 낡기 전의 날로 물으면 그 날의 자료다.
		reply("{\"content\":\"낡지 않았다는 설명입니다.\"}");
		JsonNode earlier = ask(OFFICER, question("documents", packId, id, "2026-02-15", "이 문서는 왜 낡았다고 나오나요?", "documents.stale")).get(1)
			.path("facts").get(0);
		assertThat(fieldOf(earlier, "낡았는가")).isEqualTo("false");
		assertThat(linesOf(earlier, "낡은 근거 ")).isEmpty();

		// 이 문서는 무엇을 다루나: 문서 → 조회 시점에 유효한 개정의 조각.
		JsonNode fragments = read(OFFICER, "/api/v1/document-fragments", "documentId", id, "revisionNo", "1", "limit", "10");
		reply("{\"content\":\"문서의 설명입니다.\"}");
		List<JsonNode> about = ask(OFFICER, question("documents", packId, id, "2026-03-15", "이 문서는 무엇을 다루나요?", "documents.about"));
		assertThat(tools(about)).containsExactly("get_document", "list_document_fragments", "");
		assertThat(about.get(2).path("facts").get(0)).isEqualTo(card);
		JsonNode pieces = about.get(2).path("facts").get(1);
		assertThat(pieces.path("kind").asString()).isEqualTo("documentFragments");
		assertThat(fieldOf(pieces, "개정")).isEqualTo("1");
		assertThat(fieldOf(pieces, "전체의 수")).isEqualTo(fragments.path("total").asString());
		assertThat(pieces.path("lines")).hasSize(fragments.path("fragments").size()).isNotEmpty();
		assertThat(pieces.path("lines").get(0).asString()).endsWith(fragments.path("fragments").get(0).path("text").asString());
		// 유효한 개정이 없는 날에는 조각을 읽지 않는다.
		reply("{\"content\":\"개정이 없다는 설명입니다.\"}");
		assertThat(tools(ask(OFFICER, question("documents", packId, id, "2026-01-15", "이 문서는 무엇을 다루나요?", "documents.about"))))
			.containsExactly("get_document", "");
		// 개정 사이에 무엇이 달라졌나: 문서 하나 (개정의 줄).
		reply("{\"content\":\"개정의 설명입니다.\"}");
		assertThat(tools(ask(OFFICER, question("documents", packId, id, "2026-03-15", "개정 사이에 무엇이 달라졌나요?", "documents.revisions"))))
			.containsExactly("get_document", "");

		// 직접 적은 물음 ("이 내용이 어느 문서에 있나")에서는 모델이 문서의 도구 넷에서 고른다. 찾기는 글자로 찾는다.
		JsonNode found = read(OFFICER, "/api/v1/document-search", "packId", packId, "q", "P-03", "asOf", "2026-03-15");
		reply("{\"content\":null,\"tool_calls\":[{\"id\":\"c1\",\"type\":\"function\",\"function\":{\"name\":\"search_documents\",\"arguments\":"
				+ JSON.valueToTree("{\"packId\":\"" + packId + "\",\"q\":\"P-03\"}") + "}}]}");
		reply("{\"content\":\"찾은 것의 설명입니다.\"}");
		List<JsonNode> searched = ask(OFFICER, question("documents", packId, null, "2026-03-15", "P-03 이 어느 문서에 있나요?", null));
		assertThat(ASKED.get(ASKED.size() - 2).path("tools").findValuesAsString("name")).containsExactly("list_documents", "get_document",
				"list_document_fragments", "search_documents", "search_manual");
		JsonNode hits = searched.get(searched.size() - 1).path("facts").get(0);
		assertThat(hits.path("kind").asString()).isEqualTo("documentSearch");
		// 모델이 조회 시점을 적지 않아도 화면의 조회 시점으로 찾는다.
		assertThat(fieldOf(hits, "조회 시점")).isEqualTo("2026-03-15");
		assertThat(fieldOf(hits, "전체의 수")).isEqualTo(found.path("total").asString());
		assertThat(hits.path("lines")).hasSize(found.path("hits").size()).isNotEmpty();

		int before = ASKED.size();
		// 열어 둔 문서가 이 Pack 의 것이 아니거나 없으면 거부한다. 열어 둔 문서가 없으면 "이 문서"를 묻지 못한다.
		PackCopies.load(this.dataSource, this.temp, "ars-docs-other", text -> text);
		this.mvc.perform(asking(OFFICER, question("documents", "ars-docs-other", id, null, "물음", "documents.stale")))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("ASSISTANT_FOCUS_MISMATCH"));
		this.mvc.perform(asking(OFFICER, question("documents", packId, packId + "|절차서|없는-문서", null, "물음", "documents.stale")))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("ASSISTANT_FOCUS_MISMATCH"));
		this.mvc.perform(asking(OFFICER, question("documents", packId, null, null, "물음", "documents.about"))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("ASSISTANT_FOCUS_REQUIRED"));
		assertThat(ASKED).hasSize(before);
	}

	@Test
	void 가릴_속성이_있는_Pack_의_문서의_글은_가린_값_보기_권한이_있는_사람이_물어도_가린_채로_싣고_모델에_보내지_않는다() throws Exception {
		String packId = "ars-masked";
		String label = "    rdfs:label \"점검 주기 (일)\" ;";
		Path pack = PackCopies.copyInto(this.temp.resolve("packs"), packId, text -> text.replace(label, label + "\n    tabnit:sensitive true ;"));
		Instant at = Instant.parse("2026-07-01T00:00:00Z");
		new com.altumlab.tabnit.pack.PackLoader(this.dataSource).load(pack, at);
		assertThat(this.bindings.refresh(this.definitions.find(packId).orElseThrow(), pack, at)).isEmpty();
		submit(pack, packId, "program", "program-v1.csv", "2026-01-01");
		String id = packId + "|절차서|PR-01";
		String secret = "숨겨야-하는-글-7731";
		this.mvc.perform(multipart("/api/v1/documents")
			.file(new MockMultipartFile("file", "PR-01.txt", "text/plain", ("사업 P-01 을 다룬다 " + secret).getBytes(StandardCharsets.UTF_8)))
			.param("packId", packId).param("documentType", "절차서").param("documentNo", "PR-01").param("title", "가린 절차서")
			.param("revisionNo", "1").param("validFrom", "2026-02-01").with(OFFICER).with(csrf())).andExpect(status().isCreated());
		send(OFFICER, "/api/v1/document-revision-confirmations", JSON.createObjectNode().put("documentId", id).put("revisionNo", "1"));
		// 이 사람은 가린 값 보기 권한이 있다: 화면의 조회에서는 조각의 글과 연결의 근거의 글을 본다.
		JsonNode seen = read(OFFICER, "/api/v1/document-fragments", "documentId", id, "revisionNo", "1");
		assertThat(seen.path("fragments").get(0).path("masked").asBoolean()).isFalse();
		assertThat(seen.path("fragments").get(0).path("text").asString()).contains(secret);
		JsonNode detail = read(OFFICER, "/api/v1/document", "documentId", id, "asOf", "2026-03-15");
		assertThat(detail.path("links")).isNotEmpty();
		assertThat(detail.path("links").get(0).path("masked").asBoolean()).isFalse();

		// 같은 사람이 AI 도우미에게 물으면 가린 채다: 카드에도, 모델이 받은 글에도 그 글이 없다.
		reply("{\"content\":\"가린 문서의 설명입니다.\"}");
		List<JsonNode> about = ask(OFFICER, question("documents", packId, id, "2026-03-15", "이 문서는 무엇을 다루나요?", "documents.about"));
		assertThat(tools(about)).containsExactly("get_document", "list_document_fragments", "");
		JsonNode facts = about.get(2).path("facts");
		List<String> links = linesOf(facts.get(0), "연결 ");
		assertThat(links).hasSize(detail.path("links").size()).allSatisfy(line -> assertThat(line).endsWith("근거의 글 (가린 값)"));
		assertThat(facts.get(1).path("lines")).hasSize(seen.path("fragments").size()).isNotEmpty();
		facts.get(1).path("lines").forEach(line -> assertThat(line.asString()).endsWith(": (가린 값)"));
		assertThat(about.toString()).doesNotContain(secret);
		assertThat(ASKED).hasSize(1);
		assertThat(ASKED.get(0).toString()).doesNotContain(secret);

		// 글에서 찾기는 거부된다 (찾아지는가로 글을 알아낼 수 있다): 읽지 못한 카드가 온다.
		reply("{\"content\":null,\"tool_calls\":[{\"id\":\"c1\",\"type\":\"function\",\"function\":{\"name\":\"search_documents\",\"arguments\":"
				+ JSON.valueToTree("{\"packId\":\"" + packId + "\",\"q\":\"7731\"}") + "}}]}");
		reply("{\"content\":\"찾지 못했다는 설명입니다.\"}");
		List<JsonNode> searched = ask(OFFICER, question("documents", packId, null, "2026-03-15", "7731 이 어느 문서에 있나요?", null));
		JsonNode refused = searched.get(searched.size() - 1).path("facts").get(0);
		assertThat(refused.path("kind").asString()).isEqualTo("documentSearch");
		assertThat(refused.path("refused").asBoolean()).isTrue();
		assertThat(refused.path("lines")).isEmpty();
		assertThat(ASKED.toString()).doesNotContain(secret);
	}
}
