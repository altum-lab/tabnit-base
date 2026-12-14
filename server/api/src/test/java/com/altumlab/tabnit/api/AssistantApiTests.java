package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditRecord;
import com.altumlab.tabnit.rules.Action;
import com.altumlab.tabnit.rules.ActionRecords;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * N-03 (서버 쪽): AI 도우미의 물음 (규격의 askAssistant. D2 AD-618, AD-622, AD-623).
 *
 * <p>모델은 이 시험이 띄우는 흉내 낸 모델 서버 (이 PC 안에서만 뜬다)다: 적어 둔 답을 차례로 준다. 실제 모델을 부르지 않는다.
 * 답의 글은 견주지 않는다 (모델마다 다르다): 어느 도구를 누구의 권한으로 불렀는가, 근거가 읽은 것과 같은가, 감사 기록에 무엇이
 * 남는가를 본다. 시험용 Pack 의 사본에 판을 올려 만든 조치를 쓴다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class AssistantApiTests {

	private static final ObjectMapper JSON = new ObjectMapper();

	private static final String[][] EDITIONS = { { "program", "program-v1.csv", "2026-01-01" },
			{ "guideline", "guideline-v1.csv", "2026-01-01" }, { "guideline-program", "guideline-program-v1.csv", "2026-01-01" },
			{ "partner-health", "partner-health-v1.csv", "2026-01-01" }, { "partner-private", "partner-private-v1.csv", "2026-01-01" },
			{ "team", "team-v1.csv", "2026-01-01" }, { "guideline", "guideline-v2.csv", "2026-03-01" } };

	/** 모델이 받은 요청의 본문들과, 차례로 줄 답 (choices[0].message 의 JSON). */
	private static final List<JsonNode> ASKED = new CopyOnWriteArrayList<>();

	private static final Deque<String> REPLIES = new ArrayDeque<>();

	private static volatile int modelStatus = 200;

	private static final HttpServer MODEL = model();

	private static HttpServer model() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/", AssistantApiTests::answer);
			server.start();
			return server;
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	private static synchronized void answer(HttpExchange exchange) throws IOException {
		ASKED.add(JSON.readTree(exchange.getRequestBody().readAllBytes()));
		String message = REPLIES.isEmpty() ? "{\"content\":\"적어 둔 답이 더 없다\"}" : REPLIES.poll();
		byte[] body = ("{\"choices\":[{\"message\":" + message + "}]}").getBytes(StandardCharsets.UTF_8);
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
		// 문서 통합은 켜지 않는다: 모델 자리와 AI 도우미는 그것과 따로 켠다 (D2 AD-619).
		registry.add("tabnit.model.enabled", () -> "true");
		registry.add("tabnit.model.base-url", () -> "http://127.0.0.1:" + MODEL.getAddress().getPort() + "/v1");
		registry.add("tabnit.model.chat-model", () -> "made-up-chat");
		registry.add("tabnit.assistant.enabled", () -> "true");
		registry.add("tabnit.assistant.max-reads", () -> "3");
	}

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	EditionProcessing processing;

	@Autowired
	AuditLog audit;

	@TempDir
	Path temp;

	MockMvc mvc;

	private static final RequestPostProcessor OFFICER = user("ast-officer").roles(TestRoles.OFFICER_NAMES);

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		ASKED.clear();
		synchronized (AssistantApiTests.class) {
			REPLIES.clear();
		}
		modelStatus = 200;
	}

	private List<Action> prepare(String packId) throws Exception {
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		for (String[] edition : EDITIONS) {
			this.processing.submit(packId, edition[0], edition[1], Files.readAllBytes(pack.resolve("data/" + edition[1])),
					LocalDate.parse(edition[2]));
		}
		List<Action> actions = new ActionRecords(this.dataSource).packActions(packId, null, null);
		assertThat(actions).isNotEmpty();
		return actions;
	}

	private static String call(String id, String name, String arguments) {
		return "{\"id\":\"" + id + "\",\"type\":\"function\",\"function\":{\"name\":\"" + name + "\",\"arguments\":"
				+ JSON.valueToTree(arguments) + "}}";
	}

	private static synchronized void reply(String message) {
		REPLIES.add(message);
	}

	/** 묻고, 답의 줄들을 읽는다. */
	private List<JsonNode> ask(RequestPostProcessor who, String body) throws Exception {
		String text = this.mvc.perform(post("/api/v1/assistant-answers").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
				.content(body)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		List<JsonNode> lines = new ArrayList<>();
		for (String line : text.split("\n")) {
			if (!line.isBlank()) {
				lines.add(JSON.readTree(line));
			}
		}
		return lines;
	}

	private static String question(String packId, String focusId, String question) {
		return JSON.createObjectNode().put("screen", "actions").put("packId", packId).put("focusId", focusId).put("question", question)
			.toString();
	}

	@Test
	void 모델이_청한_조치를_묻는_사람의_권한으로_읽어_건네고_읽은_것을_근거로_돌려주며_감사_기록에는_글을_남기지_않는다() throws Exception {
		List<Action> actions = prepare("ast-flow");
		Action action = actions.get(0);
		reply("{\"tool_calls\":[" + call("c1", "get_action", JSON.createObjectNode().put("actionId", action.id()).toString()) + "]}");
		reply("{\"tool_calls\":[" + call("c2", "get_rule",
				JSON.createObjectNode().put("packId", "ast-flow").put("ruleNo", action.ruleNo()).toString()) + ","
				+ call("c3", "get_action", "{\"actionId\":\"없는 조치 5519\"}") + "]}");
		reply("{\"content\":\"지어낸 답의 글 7731\\n\\n→ 이 규칙으로 나온 다른 조치는?\\n→ 기한은 어떻게 정해졌나요?\"}");
		long mark = this.audit.lastId();

		List<JsonNode> lines = ask(OFFICER, question("ast-flow", action.id(), "이 조치는 왜 생겼나요? 물음의 글 8842"));

		// 읽는 동안의 줄 셋과 답의 줄 하나. 차례는 읽은 차례다.
		assertThat(lines).extracting(line -> line.path("type").asString()).containsExactly("reading", "reading", "reading", "answer");
		assertThat(lines.get(0).path("label").asString()).isEqualTo("조치를 읽는 중");
		assertThat(lines.get(1).path("tool").asString()).isEqualTo("get_rule");
		JsonNode answer = lines.get(3);
		assertThat(answer.path("text").asString()).isEqualTo("지어낸 답의 글 7731");
		assertThat(answer.path("followUps")).extracting(JsonNode::asString)
			.containsExactly("이 규칙으로 나온 다른 조치는?", "기한은 어떻게 정해졌나요?");
		assertThat(answer.path("cutShort").asBoolean()).isFalse();
		assertThat(answer.path("modelName").asString()).isEqualTo("made-up-chat");
		assertThat(answer.path("notice").isNull()).isTrue();
		// 근거: 실제로 읽은 것 그대로다. 읽지 못한 것은 그렇다고 적힌다.
		JsonNode sources = answer.path("sources");
		assertThat(sources).hasSize(3);
		assertThat(sources.get(0).path("kind").asString()).isEqualTo("action");
		assertThat(sources.get(0).path("id").asString()).isEqualTo(action.id());
		assertThat(sources.get(0).path("refused").asBoolean()).isFalse();
		assertThat(sources.get(1).path("kind").asString()).isEqualTo("rule");
		assertThat(sources.get(1).path("id").asString()).isEqualTo(action.ruleNo());
		assertThat(sources.get(2).path("refused").asBoolean()).isTrue();

		// 모델에는: 지침에 화면과 Pack 과 열어 둔 조치와 묻는 사람이 있고, 도구는 읽는 것 다섯뿐이다.
		JsonNode first = ASKED.get(0);
		String instructions = first.path("messages").get(0).path("content").asString();
		assertThat(instructions).contains("ast-flow").contains(action.id()).contains("ast-officer").contains("조치 화면");
		assertThat(first.path("tools").findValuesAsString("name")).containsExactly("get_action", "list_actions", "get_impact_scope",
				"list_change_events", "get_rule");
		// 도구의 답은 화면의 API 의 답과 같은 꼴이다 (조치와 이력).
		JsonNode handed = JSON.readTree(ASKED.get(1).path("messages").get(3).path("content").asString());
		assertThat(handed.path("action").path("id").asString()).isEqualTo(action.id());
		assertThat(handed.path("action").path("ruleNo").asString()).isEqualTo(action.ruleNo());
		assertThat(handed.has("history")).isTrue();
		// 없는 조치는 화면의 API 가 거부하는 까닭으로 모델에 건네진다.
		JsonNode third = ASKED.get(2).path("messages");
		assertThat(third.get(third.size() - 1).path("content").asString()).contains("ACTION_NOT_FOUND");

		// 감사 기록: 물음 하나에 시작과 끝의 줄. 화면, Pack, 읽은 도구와 식별자가 남고 물음과 답의 글은 남지 않는다.
		List<AuditRecord> rows = this.audit.after(mark);
		assertThat(rows).extracting(AuditRecord::action).containsOnly("askAssistant");
		AuditRecord finished = rows.get(rows.size() - 1);
		assertThat(finished.actor()).isEqualTo("ast-officer");
		assertThat(finished.target()).contains("packId=ast-flow");
		assertThat(finished.detail()).contains("screen=actions").contains("model=made-up-chat").contains("get_action:").contains("get_rule:")
			.contains("cutShort=false");
		assertThat(String.valueOf(finished.detail()) + finished.target()).doesNotContain("8842").doesNotContain("7731");
	}

	@Test
	void 읽는_횟수의_한도를_넘으면_그때까지_읽은_것으로_답하고_읽은_것이_없는_답에는_알림이_붙는다() throws Exception {
		prepare("ast-limit");
		String list = call("c", "list_actions", "{\"packId\":\"ast-limit\",\"limit\":\"2\"}");
		reply("{\"tool_calls\":[" + list + "," + list + "," + list + "," + list + "]}");
		reply("{\"content\":\"읽은 데까지의 답\"}");
		List<JsonNode> lines = ask(OFFICER, question("ast-limit", null, "내가 먼저 처리할 조치는?"));
		JsonNode answer = lines.get(lines.size() - 1);
		// 이 시험의 서버의 한도는 3 번이다.
		assertThat(answer.path("sources")).hasSize(3);
		assertThat(answer.path("sources").get(0).path("kind").asString()).isEqualTo("actions");
		assertThat(answer.path("sources").get(0).path("id").isNull()).isTrue();
		assertThat(answer.path("cutShort").asBoolean()).isTrue();
		assertThat(answer.path("followUps")).isEmpty();

		// 아무것도 읽지 않은 답: 글은 그대로 주고, 자료에 근거하지 않았다는 알림을 곁에 싣는다.
		reply("{\"content\":\"읽지 않고 한 답\"}");
		JsonNode unread = ask(OFFICER, question("ast-limit", null, "안녕하세요")).get(0);
		assertThat(unread.path("type").asString()).isEqualTo("answer");
		assertThat(unread.path("sources")).isEmpty();
		assertThat(unread.path("notice").asString()).isEqualTo(AssistantController.NOTHING_READ);
	}

	@Test
	void 모델이_답하지_않으면_마지막_줄로_까닭을_알리고_틀린_물음은_묻기_전에_거부한다() throws Exception {
		modelStatus = 503;
		List<JsonNode> lines = ask(OFFICER, question("ast-down", null, "이 조치는 왜 생겼나요?"));
		assertThat(lines).hasSize(1);
		assertThat(lines.get(0).path("type").asString()).isEqualTo("failed");
		assertThat(lines.get(0).path("code").asString()).isEqualTo("ASSISTANT_MODEL_UNAVAILABLE");
		modelStatus = 200;
		int before = ASKED.size();

		// 틀린 물음: 모델을 부르지 않는다.
		for (String[] wrong : new String[][] { { "{\"screen\":\"audit\",\"packId\":\"p\",\"question\":\"q\"}", "ASSISTANT_SCREEN_UNSUPPORTED" },
				{ "{\"screen\":\"actions\",\"question\":\"q\"}", "MISSING_PACK_ID" },
				{ "{\"screen\":\"actions\",\"packId\":\"p\",\"question\":\" \"}", "INVALID_ASSISTANT_QUESTION" },
				{ "{\"screen\":\"actions\",\"packId\":\"p\",\"question\":\"q\",\"asOf\":\"어제\"}", "INVALID_AS_OF" },
				{ "{\"screen\":\"actions\",\"packId\":\"p\",\"question\":\"q\",\"history\":[{\"role\":\"system\",\"content\":\"x\"}]}",
						"INVALID_ASSISTANT_QUESTION" } }) {
			this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
				.content(wrong[0])).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(wrong[1]));
		}
		assertThat(ASKED).hasSize(before);
		// 로그인하지 않으면 401 이다.
		this.mvc.perform(post("/api/v1/assistant-answers").with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(question("p", null, "q"))).andExpect(status().isUnauthorized());
		// 켜져 있는 것은 내 정보의 답에 실린다: 화면이 단추를 보인다.
		this.mvc.perform(get("/api/v1/session").with(OFFICER)).andExpect(status().isOk())
			.andExpect(jsonPath("$.assistantEnabled").value(true)).andExpect(jsonPath("$.documentsEnabled").value(false));
	}

	@Test
	void 앞의_대화는_모델에_차례대로_가고_답의_끝의_줄만_이어서_물을_것으로_뗀다() throws Exception {
		reply("{\"content\":\"답\"}");
		ask(OFFICER, JSON.createObjectNode().put("screen", "actions").put("packId", "ast-history").put("question", "셋째 물음")
			.set("history", JSON.createArrayNode().add(JSON.createObjectNode().put("role", "user").put("content", "첫 물음"))
				.add(JSON.createObjectNode().put("role", "assistant").put("content", "첫 답")))
			.toString());
		assertThat(ASKED.get(0).path("messages").findValuesAsString("role")).containsExactly("system", "user", "assistant", "user");
		assertThat(ASKED.get(0).path("messages").get(3).path("content").asString()).isEqualTo("셋째 물음");

		assertThat(AssistantController.split("글\n→ 가운데의 줄\n끝")).isEqualTo(new AssistantController.Split("글\n→ 가운데의 줄\n끝", List.of()));
		assertThat(AssistantController.split("글\n\n→ 하나\n→  둘 \n")).isEqualTo(new AssistantController.Split("글", List.of("하나", "둘")));
		assertThat(AssistantController.split("→ 하나\n→ 둘").followUps()).isEmpty();
		assertThat(AssistantController.split("글\n→ 1\n→ 2\n→ 3\n→ 4").followUps()).hasSize(3);
	}

	@Test
	void 가릴_값을_주지_않기로_한_동안에는_그_권한이_있는_요청도_가린_값을_보지_못한다() {
		org.springframework.mock.web.MockHttpServletRequest request = new org.springframework.mock.web.MockHttpServletRequest();
		org.springframework.web.context.request.RequestContextHolder
			.setRequestAttributes(new org.springframework.web.context.request.ServletRequestAttributes(request));
		org.springframework.security.core.context.SecurityContextHolder.getContext()
			.setAuthentication(new org.springframework.security.authentication.TestingAuthenticationToken("ast-seer", "x",
					SecurityConfiguration.PERMISSION_PREFIX + "SENSITIVE_READ"));
		try {
			assertThat(Masking.sees()).isTrue();
			assertThat(Masking.withheld(Masking::sees)).isFalse();
			// 안에서 한 번 더 감싸도 바깥이 끝날 때까지 가린다. 끝나면 돌아온다.
			assertThat(Masking.withheld(() -> Masking.withheld(Masking::sees) || Masking.sees())).isFalse();
			assertThat(Masking.sees()).isTrue();
		}
		finally {
			org.springframework.security.core.context.SecurityContextHolder.clearContext();
			org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
		}
	}
}
