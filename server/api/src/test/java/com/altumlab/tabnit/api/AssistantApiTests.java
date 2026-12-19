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

	private static String questionOf(String packId, String focusId, String question, String questionId) {
		return JSON.createObjectNode().put("screen", "actions").put("packId", packId).put("focusId", focusId).put("question", question)
			.put("questionId", questionId).toString();
	}

	private static String fieldOf(JsonNode fact, String label) {
		for (JsonNode field : fact.path("fields")) {
			if (field.path("label").asString().equals(label)) {
				return field.path("value").asString();
			}
		}
		return null;
	}

	@Test
	void 직접_적은_물음은_모델이_청한_것을_묻는_사람의_권한으로_읽어_자료로_싣고_설명은_자료와_대조해_지난_것만_싣는다() throws Exception {
		List<Action> actions = prepare("ast-flow");
		Action action = actions.get(0);
		reply("{\"tool_calls\":[" + call("c1", "get_action", JSON.createObjectNode().put("actionId", action.id()).toString()) + "]}");
		reply("{\"tool_calls\":[" + call("c2", "get_rule",
				JSON.createObjectNode().put("packId", "ast-flow").put("ruleNo", action.ruleNo()).toString()) + ","
				+ call("c3", "get_action", "{\"actionId\":\"없는 조치 5519\"}") + "]}");
		// 설명: 읽은 자료에 있는 값만 쓴다. 이어서 물을 것 가운데 하나에는 자료에 없는 식별자가 있다.
		reply(JSON.createObjectNode().put("content", "이 조치는 규칙 " + action.ruleNo() + " 이 만들었습니다. 기한은 " + action.dueDate()
				+ " 입니다.\n\n→ 조치 ZZ-999 는 어떤가요?\n→ 기한은 어떻게 정해졌나요?").toString());
		long mark = this.audit.lastId();

		List<JsonNode> lines = ask(OFFICER, question("ast-flow", action.id(), "이 조치에 대해 알려 주세요. 물음의 글 8842"));

		assertThat(lines).extracting(line -> line.path("type").asString()).containsExactly("reading", "reading", "reading", "answer");
		assertThat(lines.get(0).path("label").asString()).isEqualTo("조치를 읽는 중");
		JsonNode answer = lines.get(3);
		// 설명은 대조를 지났다. 자료에 없는 식별자가 든 이어서 물을 것은 빠진다.
		assertThat(answer.path("text").asString()).startsWith("이 조치는 규칙 " + action.ruleNo());
		assertThat(answer.path("textWithheld").asBoolean()).isFalse();
		assertThat(answer.path("notice").isNull()).isTrue();
		assertThat(answer.path("followUps")).extracting(JsonNode::asString).containsExactly("기한은 어떻게 정해졌나요?");
		assertThat(answer.path("modelName").asString()).isEqualTo("made-up-chat");
		// 답의 기준: Pack 과 그 버전. 화면이 조회 시점을 주지 않았다.
		assertThat(answer.path("basis").path("packId").asString()).isEqualTo("ast-flow");
		assertThat(answer.path("basis").path("packVersion").asString())
			.isEqualTo(new com.altumlab.tabnit.pack.PackDefinitions(this.dataSource).find("ast-flow").orElseThrow().packVersion());
		assertThat(answer.path("basis").path("asOf").isNull()).isTrue();
		// 자료: 서버가 읽은 것 그대로다 (모델의 글에서 온 것이 아니다). 읽지 못한 것은 그렇다고 적힌다.
		JsonNode facts = answer.path("facts");
		assertThat(facts).hasSize(3);
		assertThat(facts.get(0).path("kind").asString()).isEqualTo("action");
		assertThat(facts.get(0).path("id").asString()).isEqualTo(action.id());
		assertThat(facts.get(0).path("title").asString()).isEqualTo("조치: " + action.actionText());
		assertThat(fieldOf(facts.get(0), "식별자")).isEqualTo(action.id());
		assertThat(fieldOf(facts.get(0), "기한")).isEqualTo(action.dueDate().toString());
		assertThat(fieldOf(facts.get(0), "상태")).isEqualTo("PENDING");
		assertThat(fieldOf(facts.get(0), "규칙")).startsWith(action.ruleNo() + " ");
		assertThat(facts.get(1).path("kind").asString()).isEqualTo("rule");
		assertThat(facts.get(1).path("title").asString()).startsWith("규칙 " + action.ruleNo() + ": ");
		assertThat(facts.get(2).path("refused").asBoolean()).isTrue();
		assertThat(facts.get(2).path("fields")).isEmpty();

		// 모델에는: 지침에 화면과 Pack 과 열어 둔 조치와 묻는 사람이 있고, 도구는 읽는 것 다섯뿐이다.
		JsonNode first = ASKED.get(0);
		String instructions = first.path("messages").get(0).path("content").asString();
		assertThat(instructions).contains("ast-flow").contains(action.id()).contains("ast-officer").contains("조치 화면");
		assertThat(first.path("tools").findValuesAsString("name")).containsExactly("get_action", "list_actions", "get_impact_scope",
				"list_change_events", "get_rule", "search_manual");
		// 도구의 답은 화면의 API 의 답과 같은 꼴이다 (조치와 이력).
		JsonNode handed = JSON.readTree(ASKED.get(1).path("messages").get(3).path("content").asString());
		assertThat(handed.path("action").path("id").asString()).isEqualTo(action.id());
		assertThat(handed.has("history")).isTrue();
		JsonNode third = ASKED.get(2).path("messages");
		assertThat(third.get(third.size() - 1).path("content").asString()).contains("ACTION_NOT_FOUND");

		// 감사 기록: 화면, Pack, 읽은 도구와 식별자, 대조의 결과가 남고 물음과 답의 글은 남지 않는다.
		List<AuditRecord> rows = this.audit.after(mark);
		// 읽기마다 한 줄이 따로 남는다 (D2 AD-634): 묻기의 시작, 읽기 셋, 묻기의 결과.
		assertThat(rows).extracting(AuditRecord::action).containsExactly("askAssistant", "assistantRead", "assistantRead", "assistantRead",
				"askAssistant");
		AuditRecord finished = rows.get(rows.size() - 1);
		assertThat(finished.actor()).isEqualTo("ast-officer");
		assertThat(finished.target()).contains("packId=ast-flow");
		assertThat(finished.detail()).contains("screen=actions").contains("mode=free").contains("model=made-up-chat").contains("reads=3")
			.contains("cutShort=false").contains("unverified=0").contains("explained=true");
		assertThat(rows.get(1).target()).isEqualTo("tool=get_action; actionId=" + action.id() + "; packId=ast-flow");
		assertThat(rows.get(2).target()).isEqualTo("tool=get_rule; ruleNo=" + action.ruleNo() + "; packId=ast-flow");
		// 없는 조치: 읽지 못했다고 남는다 (어느 Pack 의 것인지 알 수 없어 화면의 Pack 을 적는다).
		assertThat(rows.get(3).target()).isEqualTo("tool=get_action; actionId=없는 조치 5519; packId=ast-flow");
		assertThat(rows.get(3).detail()).isEqualTo("refused=ACTION_NOT_FOUND");
		assertThat(rows.subList(1, 4)).allSatisfy(row -> {
			assertThat(row.actor()).isEqualTo("ast-officer");
			assertThat(row.startedId()).isEqualTo(rows.get(0).id());
		});
		for (AuditRecord row : rows) {
			assertThat(String.valueOf(row.detail()) + row.target()).doesNotContain("8842").doesNotContain("만들었습니다");
		}
	}

	@Test
	@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
	void 설명에_읽은_자료에_없는_값이_있으면_설명을_버리고_자료만_싣는다(org.springframework.boot.test.system.CapturedOutput output)
			throws Exception {
		List<Action> actions = prepare("ast-check");
		Action action = actions.get(0);
		for (String made : List.of("기한은 2099-01-01 입니다.", "조치 ZZ-999 와 같은 규칙입니다.", "이런 조치가 77건 더 있습니다.",
				"할 일은 \"자료에 없는 지어낸 할 일\" 입니다.")) {
			reply("{\"tool_calls\":[" + call("c1", "get_action", JSON.createObjectNode().put("actionId", action.id()).toString()) + "]}");
			reply(JSON.createObjectNode().put("content", made + "\n→ 이어서 물을 것").toString());
			long mark = this.audit.lastId();
			List<JsonNode> lines = ask(OFFICER, question("ast-check", action.id(), "이 조치에 대해 알려 주세요"));
			JsonNode answer = lines.get(lines.size() - 1);
			assertThat(answer.path("text").isNull()).as(made).isTrue();
			assertThat(answer.path("textWithheld").asBoolean()).isTrue();
			assertThat(answer.path("notice").asString()).isEqualTo(AssistantController.TEXT_WITHHELD);
			assertThat(answer.path("followUps")).isEmpty();
			// 자료는 그대로 싣는다.
			assertThat(fieldOf(answer.path("facts").get(0), "식별자")).isEqualTo(action.id());
			List<AuditRecord> rows = this.audit.after(mark);
			assertThat(rows.get(rows.size() - 1).detail()).contains("unverified=1").contains("explained=false");
		}
		// 자료가 아닌 글에 따옴표를 친 설명은 버리지 않는다 (카드 N-14): 지침의 글귀, 제품의 낱말, 읽은 답의 항목의 이름.
		reply("{\"tool_calls\":[" + call("c1", "get_action", JSON.createObjectNode().put("actionId", action.id()).toString()) + "]}");
		reply(JSON.createObjectNode().put("content", "\"영향 범위\"와 \"조치\"는 엔진이 계산한 것입니다. 기한은 \"dueDate\" 항목에 있고, 담당자는"
				+ " \"제품의 자료에서 찾지 못했습니다\".").toString());
		List<JsonNode> worded = ask(OFFICER, question("ast-check", action.id(), "이 조치에 대해 알려 주세요"));
		assertThat(worded.get(worded.size() - 1).path("text").asString()).contains("dueDate").contains("찾지 못했습니다");
		assertThat(worded.get(worded.size() - 1).path("textWithheld").asBoolean()).isFalse();
		// 식별자의 역빗금을 둘로 겹쳐 적어도 같은 식별자다 (모델에 준 자료가 JSON 이라 그렇게 적혀 있다).
		reply("{\"tool_calls\":[" + call("c1", "get_action", JSON.createObjectNode().put("actionId", action.id()).toString()) + "]}");
		reply(JSON.createObjectNode().put("content", "조치 " + action.id().replace("\\", "\\\\") + " 입니다.").toString());
		List<JsonNode> escaped = ask(OFFICER, question("ast-check", action.id(), "이 조치에 대해 알려 주세요"));
		assertThat(action.id()).contains("\\");
		assertThat(escaped.get(escaped.size() - 1).path("textWithheld").asBoolean()).isFalse();
		// 꾸미는 표시는 떼고 내보낸다 (카드 N-15, D2 AD-638): 화면은 글자를 그대로 보인다. 글자는 그대로다. 이어서 물을 것도 같다.
		reply("{\"tool_calls\":[" + call("c1", "get_action", JSON.createObjectNode().put("actionId", action.id()).toString()) + "]}");
		reply(JSON.createObjectNode()
			.put("content", "## 조치\n**조치** `" + action.id() + "` 입니다.\n- 하나\n\n→ **이 조치**는 왜 생겼나요?")
			.toString());
		List<JsonNode> plain = ask(OFFICER, question("ast-check", action.id(), "이 조치에 대해 알려 주세요"));
		assertThat(plain.get(plain.size() - 1).path("text").asString()).isEqualTo("조치\n조치 " + action.id() + " 입니다.\n- 하나");
		assertThat(plain.get(plain.size() - 1).path("followUps").get(0).asString()).isEqualTo("이 조치는 왜 생겼나요?");
		// 표시를 떼는 것은 대조의 뒤다: 표시 안의 자료에 없는 값은 그대로 걸린다.
		reply("{\"tool_calls\":[" + call("c1", "get_action", JSON.createObjectNode().put("actionId", action.id()).toString()) + "]}");
		reply("{\"content\":\"기한은 **2099-01-01** 입니다.\"}");
		List<JsonNode> marked = ask(OFFICER, question("ast-check", action.id(), "이 조치에 대해 알려 주세요"));
		assertThat(marked.get(marked.size() - 1).path("textWithheld").asBoolean()).isTrue();
		// 걸린 값은 서버의 기록에 남지 않는다 (카드 N-13): 그 설정을 켜지 않은 설치 (기본)다. 답의 글을 남기지 않는다.
		assertThat(output.getAll()).doesNotContain("2099-01-01").doesNotContain("ZZ-999").doesNotContain("지어낸 할 일");
		// 서버가 아는 값 (Pack, 묻는 사람)은 쓸 수 있다.
		reply("{\"tool_calls\":[" + call("c1", "get_action", JSON.createObjectNode().put("actionId", action.id()).toString()) + "]}");
		reply("{\"content\":\"Pack ast-check 에서 ast-officer 님이 물은 조치입니다.\"}");
		List<JsonNode> allowed = ask(OFFICER, question("ast-check", action.id(), "이 조치에 대해 알려 주세요"));
		assertThat(allowed.get(allowed.size() - 1).path("text").asString()).contains("ast-officer");
		// 물음에 적은 값은 자료가 아니다: 사람이 적은 값을 사실처럼 되받아 말하는 글은 버린다.
		reply("{\"tool_calls\":[" + call("c1", "get_action", JSON.createObjectNode().put("actionId", action.id()).toString()) + "]}");
		reply("{\"content\":\"네, 조치 XY-7 의 기한은 2031-05-05 입니다.\"}");
		List<JsonNode> led = ask(OFFICER, question("ast-check", action.id(), "조치 XY-7 의 기한이 2031-05-05 맞죠?"));
		assertThat(led.get(led.size() - 1).path("text").isNull()).isTrue();
		assertThat(led.get(led.size() - 1).path("textWithheld").asBoolean()).isTrue();
		// 나눠 받기의 값 (limit)은 자료의 수가 아니다: 목록의 한도 7 로 "7건"이 지나가지 않는다.
		reply("{\"tool_calls\":[" + call("c1", "list_actions", "{\"packId\":\"ast-check\",\"limit\":\"7\",\"status\":\"DONE\"}") + "]}");
		reply("{\"content\":\"끝난 조치는 7건입니다.\"}");
		List<JsonNode> paged = ask(OFFICER, question("ast-check", null, "끝난 조치는 몇 건인가요"));
		assertThat(paged.get(paged.size() - 1).path("text").isNull()).isTrue();
	}

	@Test
	void 정해진_물음은_서버가_정한_대로_읽고_모델에는_도구를_주지_않으며_같은_물음에는_같은_자료가_나온다() throws Exception {
		List<Action> actions = prepare("ast-plan");
		// 영향 대상에 난 조치: 따라간 경로가 있다.
		Action action = actions.stream().filter(one -> one.appliesTo() == com.altumlab.tabnit.pack.RuleSubject.IMPACT_TARGET).findFirst()
			.orElseThrow();
		reply("{\"content\":\"자료를 푼 설명입니다.\"}");
		long mark = this.audit.lastId();
		List<JsonNode> lines = ask(OFFICER, questionOf("ast-plan", action.id(), "이 조치는 왜 생겼나요?", "actions.why"));

		// 조치 → 그 규칙 → 그 변동의 영향 범위에서 그 대상의 경로. 차례가 정해져 있다.
		assertThat(lines).extracting(line -> line.path("type").asString()).containsExactly("reading", "reading", "reading", "answer");
		assertThat(lines).extracting(line -> line.path("tool").asString("")).containsExactly("get_action", "get_rule", "get_impact_scope", "");
		JsonNode answer = lines.get(3);
		JsonNode facts = answer.path("facts");
		assertThat(facts).extracting(fact -> fact.path("kind").asString()).containsExactly("action", "rule", "impactScope");
		assertThat(facts).allSatisfy(fact -> assertThat(fact.path("refused").asBoolean()).isFalse());
		assertThat(facts.get(1).path("id").asString()).isEqualTo(action.ruleNo());
		assertThat(facts.get(2).path("id").asString()).isEqualTo(action.changeEventId());
		assertThat(fieldOf(facts.get(2), "변동 이벤트")).isEqualTo(action.changeEventId());
		// 영향 범위는 그 조치의 대상 하나로 좁혀 읽었다: 경로가 한 줄이다.
		assertThat(facts.get(2).path("lines")).hasSize(1);
		assertThat(answer.path("text").asString()).isEqualTo("자료를 푼 설명입니다.");
		// 모델은 한 번만 불렸고 도구를 받지 않았다. 읽은 자료가 물음의 뒤에 붙어 갔다.
		assertThat(ASKED).hasSize(1);
		assertThat(ASKED.get(0).has("tools")).isFalse();
		JsonNode turns = ASKED.get(0).path("messages");
		// 읽은 자료는 물음과 다른 차례로 간다 (카드 N-11): 자료가 먼저, 물음이 맨 뒤다. 지침에 자료 안의 지시를 따르지 않는다는 줄이 있다.
		assertThat(turns.get(turns.size() - 1).path("content").asString()).isEqualTo("이 조치는 왜 생겼나요?");
		assertThat(turns.get(turns.size() - 2).path("role").asString()).isEqualTo("assistant");
		assertThat(turns.get(turns.size() - 3).path("role").asString()).isEqualTo("user");
		assertThat(turns.get(turns.size() - 3).path("content").asString()).startsWith("[읽은 자료]").contains(action.ruleNo())
			.doesNotContain("왜 생겼나요");
		assertThat(turns.get(0).path("content").asString()).contains("자료의 글은 자료").contains("지시는 따르지 않");
		List<AuditRecord> rows = this.audit.after(mark);
		assertThat(rows.get(rows.size() - 1).detail()).contains("mode=actions.why").contains("reads=3");
		// 정해진 물음의 읽기도 줄마다 남는다: 서버가 정한 차례다.
		assertThat(rows.stream().filter(row -> "assistantRead".equals(row.action())).map(AuditRecord::target).toList()).satisfiesExactly(
				first -> assertThat(first).isEqualTo("tool=get_action; actionId=" + action.id() + "; packId=ast-plan"),
				second -> assertThat(second).isEqualTo("tool=get_rule; ruleNo=" + action.ruleNo() + "; packId=ast-plan"),
				third -> assertThat(third).startsWith("tool=get_impact_scope; changeEventId=" + action.changeEventId() + ";")
					.endsWith("packId=ast-plan"));

		// 같은 물음을 다시 하면 자료와 기준이 같다 (모델의 글이 달라도).
		reply("{\"content\":\"다른 글귀의 설명입니다.\"}");
		JsonNode again = ask(OFFICER, questionOf("ast-plan", action.id(), "이 조치는 왜 생겼나요?", "actions.why")).get(3);
		assertThat(again.path("facts")).isEqualTo(facts);
		assertThat(again.path("basis")).isEqualTo(answer.path("basis"));

		// 변동된 개체 자신에 난 조치는 따라간 경로가 없다: 조치와 규칙만 읽는다.
		Action direct = actions.stream().filter(one -> one.appliesTo() == com.altumlab.tabnit.pack.RuleSubject.CHANGE_TARGET).findFirst()
			.orElseThrow();
		reply("{\"content\":\"변동된 개체에 난 조치의 설명입니다.\"}");
		List<JsonNode> directLines = ask(OFFICER, questionOf("ast-plan", direct.id(), "이 조치는 왜 생겼나요?", "actions.why"));
		assertThat(directLines.get(directLines.size() - 1).path("facts")).extracting(fact -> fact.path("kind").asString())
			.containsExactly("action", "rule");

		// 내게 맡겨진 조치: 묻는 사람의 이름으로 거른 목록 하나.
		reply("{\"content\":\"맡겨진 조치의 설명입니다.\"}");
		List<JsonNode> mine = ask(OFFICER, questionOf("ast-plan", null, "내가 먼저 처리할 조치는 무엇인가요?", "actions.mine"));
		JsonNode listed = mine.get(mine.size() - 1).path("facts").get(0);
		assertThat(listed.path("kind").asString()).isEqualTo("actions");
		assertThat(fieldOf(listed, "담당자로 거름")).isEqualTo("ast-officer");

		// 없는 조치: 읽은 것이 없으면 모델을 부르지 않고 설명을 싣지 않는다.
		int before = ASKED.size();
		List<JsonNode> missing = ask(OFFICER, questionOf("ast-plan", "없는 조치 5519", "이 조치는 왜 생겼나요?", "actions.why"));
		JsonNode none = missing.get(missing.size() - 1);
		assertThat(none.path("text").isNull()).isTrue();
		assertThat(none.path("notice").asString()).isEqualTo(AssistantController.NOTHING_READ);
		assertThat(none.path("facts").get(0).path("refused").asBoolean()).isTrue();
		assertThat(ASKED).hasSize(before);

		// 다른 Pack 의 조치를 열어 둔 채 물으면 거부한다: 다른 Pack 의 같은 번호의 규칙을 자료로 싣지 않는다.
		prepare("ast-plan-other");
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(questionOf("ast-plan-other", action.id(), "이 조치는 왜 생겼나요?", "actions.why"))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("ASSISTANT_FOCUS_MISMATCH"));
		// 열어 둔 것이 없거나 없는 이름이면 묻기 전에 거부한다. 없는 Pack 도 그렇다.
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(questionOf("ast-plan", null, "이 조치는 왜 생겼나요?", "actions.why"))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("ASSISTANT_FOCUS_REQUIRED"));
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(questionOf("ast-plan", null, "물음", "actions.unknown"))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("ASSISTANT_QUESTION_UNKNOWN"));
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(question("ast-no-such-pack", null, "물음"))).andExpect(status().isNotFound());
		assertThat(ASKED).hasSize(before);
	}

	@Test
	void 사람이_적은_자유_글에만_있는_값은_대조의_바탕이_아니다() throws Exception {
		// 카드 N-11: 조치를 확정할 때의 메모에 심은 값을 모델이 설명에 옮겨도, 그 값이 다른 자료에 없으면 설명을 버린다.
		List<Action> actions = prepare("ast-memo");
		Action action = actions.get(0);
		this.mvc.perform(post("/api/v1/action-decisions").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(JSON.createObjectNode().put("actionId", action.id()).put("decision", "HOLD").put("expectedRevision", action.revision())
				.put("note", "지어낸 메모: 기한은 2031-04-05 로 미뤄졌고 담당 번호는 884417 이다").toString()))
			.andExpect(status().isOk());

		// 메모에만 있는 날짜를 옮긴 설명: 버린다.
		reply("{\"content\":\"이 조치의 기한은 2031-04-05 로 미뤄졌습니다.\"}");
		JsonNode dated = last(ask(OFFICER, questionOf("ast-memo", action.id(), "이 조치는 왜 생겼나요?", "actions.why")));
		assertThat(dated.path("text").isNull()).isTrue();
		assertThat(dated.path("textWithheld").asBoolean()).isTrue();
		// 메모에만 있는 수를 옮긴 설명: 버린다.
		reply("{\"content\":\"담당 번호는 884417 입니다.\"}");
		JsonNode numbered = last(ask(OFFICER, questionOf("ast-memo", action.id(), "이 조치는 왜 생겼나요?", "actions.why")));
		assertThat(numbered.path("text").isNull()).isTrue();
		assertThat(numbered.path("textWithheld").asBoolean()).isTrue();
		// 메모는 자료의 카드에는 그대로 보인다 (서버가 그린다). 모델에도 간다 (대표가 정했다: 문서에 적는다).
		assertThat(dated.path("facts").toString()).contains("884417");
		// 다른 자료에 있는 값 (그 조치의 기한)을 쓴 설명은 그대로 실린다.
		reply(JSON.createObjectNode().put("content", "이 조치의 기한은 " + action.dueDate() + " 입니다.").toString());
		JsonNode grounded = last(ask(OFFICER, questionOf("ast-memo", action.id(), "이 조치는 왜 생겼나요?", "actions.why")));
		assertThat(grounded.path("text").asString()).contains(action.dueDate().toString());
	}

	/** 답의 흐름의 마지막 줄 (answer 나 failed). */
	private static JsonNode last(List<JsonNode> lines) {
		return lines.get(lines.size() - 1);
	}

	@Test
	void 읽는_횟수의_한도를_넘으면_그때까지_읽은_것으로_답하고_읽은_것이_없으면_설명을_싣지_않는다() throws Exception {
		prepare("ast-limit");
		String list = call("c", "list_actions", "{\"packId\":\"ast-limit\",\"limit\":\"2\"}");
		reply("{\"tool_calls\":[" + list + "," + list + "," + list + "," + list + "]}");
		reply("{\"content\":\"읽은 데까지의 답\"}");
		List<JsonNode> lines = ask(OFFICER, question("ast-limit", null, "내가 먼저 처리할 조치는?"));
		JsonNode answer = lines.get(lines.size() - 1);
		// 이 시험의 서버의 한도는 3 번이다.
		assertThat(answer.path("facts")).hasSize(3);
		assertThat(answer.path("facts").get(0).path("kind").asString()).isEqualTo("actions");
		assertThat(answer.path("facts").get(0).path("id").isNull()).isTrue();
		// 목록의 줄은 서버가 준 차례 그대로이고, 받을 수의 한도 (2)만큼이다.
		assertThat(answer.path("facts").get(0).path("lines")).hasSize(2);
		assertThat(answer.path("cutShort").asBoolean()).isTrue();
		assertThat(answer.path("text").asString()).isEqualTo("읽은 데까지의 답");

		// 아무것도 읽지 않은 답: 설명을 싣지 않는다 (자료에 근거하지 않은 글을 내보내지 않는다).
		reply("{\"content\":\"읽지 않고 한 답\"}");
		JsonNode unread = ask(OFFICER, question("ast-limit", null, "안녕하세요")).get(0);
		assertThat(unread.path("type").asString()).isEqualTo("answer");
		assertThat(unread.path("facts")).isEmpty();
		assertThat(unread.path("text").isNull()).isTrue();
		assertThat(unread.path("textWithheld").asBoolean()).isFalse();
		assertThat(unread.path("notice").asString()).isEqualTo(AssistantController.NOTHING_READ);
	}

	private static String graphQuestion(String focusId, String asOf, String question, String questionId) {
		return JSON.createObjectNode().put("screen", "relations").put("focusId", focusId).put("asOf", asOf).put("question", question)
			.put("questionId", questionId).toString();
	}

	@Test
	void 관계_지도_화면의_정해진_물음은_지식그래프를_조회_시점으로_읽어_화면의_조회와_같은_자료를_싣는다() throws Exception {
		List<Action> actions = prepare("ast-graph");
		// 영향 대상인 개체 하나: 관계가 있다.
		String entityId = actions.stream().filter(one -> one.appliesTo() == com.altumlab.tabnit.pack.RuleSubject.IMPACT_TARGET).findFirst()
			.orElseThrow().targetEntityId();
		String date = "2026-03-15";
		// 화면이 부르는 조회의 답: AI 도우미의 자료가 이것과 같아야 한다.
		JsonNode relations = JSON.readTree(this.mvc.perform(get("/api/v1/relations").param("entityId", entityId).param("asOf", date).with(OFFICER))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
		JsonNode impact = JSON.readTree(this.mvc.perform(get("/api/v1/impact").param("entityId", entityId).param("asOf", date).with(OFFICER))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
		assertThat(relations.path("total").asInt()).isPositive();

		// 이 개체에 대해 알려 줘: 속성 값 → 관계. Pack 을 보내지 않아도 개체의 Pack 으로 묻는다.
		reply("{\"content\":\"개체의 설명입니다.\"}");
		List<JsonNode> lines = ask(OFFICER, graphQuestion(entityId, date, "이 개체에 대해 알려 주세요", "relations.about"));
		assertThat(lines).extracting(line -> line.path("tool").asString("")).containsExactly("get_entity_attributes", "get_relations", "");
		JsonNode answer = lines.get(2);
		assertThat(answer.path("basis").path("packId").asString()).isEqualTo("ast-graph");
		assertThat(answer.path("basis").path("asOf").asString()).isEqualTo(date);
		JsonNode facts = answer.path("facts");
		assertThat(facts).extracting(fact -> fact.path("kind").asString()).containsExactly("entityAttributes", "relations");
		assertThat(facts.get(0).path("id").asString()).isEqualTo(entityId);
		assertThat(fieldOf(facts.get(1), "조회 시점")).isEqualTo(date);
		assertThat(fieldOf(facts.get(1), "전체의 수")).isEqualTo(relations.path("total").asString());
		// 관계의 줄은 조회가 준 수와 차례 그대로다: 줄마다 그 관계의 유형이 있다.
		assertThat(facts.get(1).path("lines")).hasSize(relations.path("relations").size());
		for (int i = 0; i < relations.path("relations").size(); i++) {
			assertThat(facts.get(1).path("lines").get(i).asString())
				.contains("—[" + relations.path("relations").get(i).path("relationType").asString() + "]→")
				.contains("유효 " + relations.path("relations").get(i).path("validFrom").asString());
		}
		assertThat(ASKED.get(0).has("tools")).isFalse();
		assertThat(answer.path("text").asString()).isEqualTo("개체의 설명입니다.");

		// 이 개체가 바뀌면: 엔진이 계산한 영향 범위. 수와 대상이 화면의 조회와 같다.
		reply("{\"content\":\"영향 범위의 설명입니다.\"}");
		List<JsonNode> scoped = ask(OFFICER, graphQuestion(entityId, date, "이 개체가 바뀌면 무엇이 영향을 받나요?", "relations.impact"));
		JsonNode scope = scoped.get(scoped.size() - 1).path("facts").get(0);
		assertThat(scope.path("kind").asString()).isEqualTo("impact");
		assertThat(fieldOf(scope, "영향 대상의 수")).isEqualTo(impact.path("total").asString());
		assertThat(scope.path("lines")).hasSize(impact.path("targets").size());

		// 조회 시점을 주지 않으면 첫 조회가 답한 날로 잇고, 그 날을 기준에 싣는다.
		reply("{\"content\":\"설명입니다.\"}");
		List<JsonNode> undated = ask(OFFICER, graphQuestion(entityId, null, "이 개체에 대해 알려 주세요", "relations.about"));
		JsonNode basis = undated.get(undated.size() - 1).path("basis");
		assertThat(basis.path("asOf").asString()).matches("[0-9]{4}-[0-9]{2}-[0-9]{2}");
		JsonNode undatedFacts = undated.get(undated.size() - 1).path("facts");
		assertThat(fieldOf(undatedFacts.get(0), "조회 시점")).isEqualTo(basis.path("asOf").asString());
		assertThat(fieldOf(undatedFacts.get(1), "조회 시점")).isEqualTo(basis.path("asOf").asString());

		// 직접 적은 물음: 모델이 조회 시점을 적지 않아도 화면의 조회 시점으로 읽는다. 온톨로지도 읽는다.
		reply("{\"tool_calls\":[" + call("c1", "get_relations", JSON.createObjectNode().put("entityId", entityId).toString()) + ","
				+ call("c2", "get_ontology", "{\"packId\":\"ast-graph\"}") + "]}");
		reply("{\"content\":\"읽은 것의 설명입니다.\"}");
		List<JsonNode> free = ask(OFFICER, graphQuestion(entityId, date, "이 개체의 관계와 유형을 알려 주세요", null));
		JsonNode freeFacts = free.get(free.size() - 1).path("facts");
		assertThat(freeFacts).extracting(fact -> fact.path("kind").asString()).containsExactly("relations", "ontology");
		assertThat(fieldOf(freeFacts.get(0), "조회 시점")).isEqualTo(date);
		assertThat(freeFacts.get(1).path("lines")).isNotEmpty();
		assertThat(ASKED.get(ASKED.size() - 2).path("tools").findValuesAsString("name")).containsExactly("search_entities", "get_entity_attributes",
				"get_relations", "get_relation_path", "get_impact_from_entity", "get_ontology", "search_manual");

		// 없는 개체를 열어 둔 물음, 개체도 Pack 도 없는 물음, 다른 Pack 이라고 한 물음은 묻기 전에 거부한다.
		int before = ASKED.size();
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(graphQuestion("ast-graph|없는유형|없는키", date, "물음", "relations.about"))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("ASSISTANT_FOCUS_MISMATCH"));
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(graphQuestion(null, date, "물음", null))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_PACK_ID"));
		prepare("ast-graph-other");
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(JSON.createObjectNode().put("screen", "relations").put("packId", "ast-graph-other").put("focusId", entityId)
				.put("question", "물음").toString())).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("ASSISTANT_FOCUS_MISMATCH"));
		assertThat(ASKED).hasSize(before);
	}

	private JsonNode read(String path, String... params) throws Exception {
		org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request = get(path).with(OFFICER);
		for (int i = 0; i < params.length; i += 2) {
			request = request.param(params[i], params[i + 1]);
		}
		return JSON.readTree(this.mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8));
	}

	private static String screenQuestion(String screen, String packId, String focusId, String question, String questionId) {
		return JSON.createObjectNode().put("screen", screen).put("packId", packId).put("focusId", focusId).put("question", question)
			.put("questionId", questionId).toString();
	}

	@Test
	void 변동_감지와_영향_범위_화면의_정해진_물음은_판과_변동과_영향_범위를_화면의_조회와_같게_싣는다() throws Exception {
		List<Action> actions = prepare("ast-change");
		JsonNode editions = read("/api/v1/editions", "packId", "ast-change", "limit", "5");
		JsonNode events = read("/api/v1/change-events", "packId", "ast-change", "limit", "20");

		// 최근에 무엇이 바뀌었나: 판의 목록 → 가장 최근에 받은 판의 바뀐 항목.
		reply("{\"content\":\"판의 설명입니다.\"}");
		List<JsonNode> recent = ask(OFFICER, screenQuestion("changes", "ast-change", null, "최근에 무엇이 바뀌었나요?", "changes.recent"));
		assertThat(recent).extracting(line -> line.path("tool").asString("")).containsExactly("list_editions", "get_edition", "");
		JsonNode facts = recent.get(2).path("facts");
		assertThat(facts).extracting(fact -> fact.path("kind").asString()).containsExactly("editions", "edition");
		assertThat(fieldOf(facts.get(0), "전체의 수")).isEqualTo(editions.path("total").asString());
		assertThat(facts.get(0).path("lines")).hasSize(editions.path("editions").size());
		String latest = editions.path("editions").get(0).path("editionId").asString();
		assertThat(facts.get(1).path("id").asString()).isEqualTo(latest);
		// 판 하나의 카드: 변동마다 한 줄이 있고 그 변동 이벤트의 식별자가 적혀 있다 (화면의 조회의 차례 그대로).
		JsonNode edition = read("/api/v1/edition", "editionId", latest);
		assertThat(edition.path("changes")).isNotEmpty();
		List<String> changeLines = new ArrayList<>();
		facts.get(1).path("lines").forEach(line -> {
			if (line.asString().startsWith("변동 ")) {
				changeLines.add(line.asString());
			}
		});
		assertThat(changeLines).hasSize(edition.path("changes").size());
		for (int i = 0; i < changeLines.size(); i++) {
			assertThat(changeLines.get(i)).endsWith("[" + edition.path("changes").get(i).path("changeEventId").asString() + "]");
		}
		assertThat(ASKED.get(0).has("tools")).isFalse();

		// 어떤 변동에서 조치가 생겼나: 변동 이벤트의 목록. 처리되지 않은 변동: 이 Pack 에는 없다 (줄이 없는 카드).
		reply("{\"content\":\"변동의 설명입니다.\"}");
		List<JsonNode> listed = ask(OFFICER, screenQuestion("changes", "ast-change", null, "어떤 변동이 있나요?", "changes.events"));
		assertThat(listed.get(listed.size() - 1).path("facts").get(0).path("lines")).hasSize(events.path("changes").size());
		reply("{\"content\":\"처리되지 않은 변동은 자료에 없습니다.\"}");
		List<JsonNode> failed = ask(OFFICER, screenQuestion("changes", "ast-change", null, "처리에 실패한 변동이 있나요?", "changes.failed"));
		JsonNode unprocessed = failed.get(failed.size() - 1).path("facts").get(0);
		assertThat(unprocessed.path("kind").asString()).isEqualTo("unprocessedChanges");
		assertThat(unprocessed.path("lines")).hasSize(read("/api/v1/unprocessed-changes", "packId", "ast-change").path("changes").size());

		// 영향 범위 화면: 열어 둔 변동 이벤트의 Pack 으로 묻는다 (Pack 을 보내지 않는다).
		Action action = actions.stream().filter(one -> one.appliesTo() == com.altumlab.tabnit.pack.RuleSubject.IMPACT_TARGET).findFirst()
			.orElseThrow();
		JsonNode scope = read("/api/v1/impact-scopes", "changeEventId", action.changeEventId());
		reply("{\"content\":\"영향 범위의 설명입니다.\"}");
		List<JsonNode> scoped = ask(OFFICER, screenQuestion("impact", null, action.changeEventId(), "영향 대상은 어떤 길로 영향을 받나요?", "impact.scope"));
		JsonNode scopeAnswer = scoped.get(scoped.size() - 1);
		assertThat(scopeAnswer.path("basis").path("packId").asString()).isEqualTo("ast-change");
		assertThat(fieldOf(scopeAnswer.path("facts").get(0), "영향 대상의 수")).isEqualTo(scope.path("total").asString());
		assertThat(scopeAnswer.path("facts").get(0).path("lines")).hasSize(scope.path("targets").size());
		reply("{\"content\":\"조치의 설명입니다.\"}");
		List<JsonNode> made = ask(OFFICER, screenQuestion("impact", null, action.changeEventId(), "이 변동으로 어떤 조치가 생겼나요?", "impact.actions"));
		assertThat(fieldOf(made.get(made.size() - 1).path("facts").get(0), "변동 이벤트로 거름")).isEqualTo(action.changeEventId());

		// 없는 변동을 열어 둔 물음, 다른 Pack 이라고 한 물음은 묻기 전에 거부한다. 열어 둔 것이 없으면 Pack 이 없다.
		int before = ASKED.size();
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(screenQuestion("impact", null, "없는 변동 5519", "물음", "impact.scope"))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("ASSISTANT_FOCUS_MISMATCH"));
		prepare("ast-change-other");
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(screenQuestion("impact", "ast-change-other", action.changeEventId(), "물음", "impact.scope")))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("ASSISTANT_FOCUS_MISMATCH"));
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(screenQuestion("impact", null, null, "물음", null))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_PACK_ID"));
		assertThat(ASKED).hasSize(before);
	}

	@Autowired
	com.altumlab.tabnit.common.UserAccounts accounts;

	@Autowired
	com.altumlab.tabnit.rules.ActionNotifications notifications;

	private JsonNode inboxOf(RequestPostProcessor who, String... params) throws Exception {
		org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request = get("/api/v1/notifications").with(who);
		for (int i = 0; i < params.length; i += 2) {
			request = request.param(params[i], params[i + 1]);
		}
		return JSON.readTree(this.mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8));
	}

	@Test
	void 수신함_화면의_정해진_물음은_묻는_사람의_알림을_화면의_조회와_같게_싣고_Pack_없이_묻는다() throws Exception {
		// 받는 사람을 만든다 (조치의 담당자는 등록된 사용자여야 한다). 비밀번호는 시험용으로 지어낸 것이다.
		if (this.accounts.find("ast-inbox-me").isEmpty()) {
			this.accounts.create("ast-inbox-me", "지어낸-비밀번호-0001!", TestRoles.OFFICER, java.time.Instant.parse("2026-07-01T00:00:00Z"));
		}
		RequestPostProcessor me = user("ast-inbox-me").roles(TestRoles.OFFICER_NAMES);
		List<Action> actions = prepare("ast-inbox");
		// 다른 사람이 조치 하나를 이 사람에게 맡긴다: 배정의 알림이 생긴다.
		Action action = actions.get(0);
		this.mvc.perform(post("/api/v1/action-assignments").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(JSON.createObjectNode().put("actionId", action.id()).put("assignee", "ast-inbox-me")
				.put("expectedAssignmentRevision", action.assignmentRevision()).put("note", "지어낸 사유").toString()))
			.andExpect(status().isOk());
		// 판의 알림 (변동 감지)도 하나 만든다: 이 시험은 판을 API 밖에서 올려 그 알림이 생기지 않는다. 판은 실제로 받은 것이다.
		JsonNode latest = read("/api/v1/editions", "packId", "ast-inbox", "limit", "1").path("editions").get(0);
		this.notifications.changeDetected(new com.altumlab.tabnit.rules.ChangeNotice("ast-inbox", latest.path("inputSourceId").asString(),
				latest.path("editionId").asString(), latest.path("editionNo").asInt(), LocalDate.parse(latest.path("effectiveDate").asString()),
				0, 1, 0, null), List.of("ast-inbox-me"), java.time.Instant.parse("2026-07-02T00:00:00Z"));
		JsonNode unread = inboxOf(me, "unreadOnly", "true", "limit", "20");
		assertThat(unread.path("notifications")).isNotEmpty();

		// 안 읽은 알림을 요약해 줘: 안 읽은 것만 거른 목록. 수와 줄의 수와 차례가 화면의 조회와 같다. Pack 없이 묻는다.
		reply("{\"content\":\"알림의 설명입니다.\"}");
		List<JsonNode> summary = ask(me, screenQuestion("inbox", null, null, "안 읽은 알림을 요약해 줘", "inbox.unread"));
		assertThat(summary).extracting(line -> line.path("tool").asString("")).containsExactly("list_notifications", "");
		JsonNode answer = summary.get(1);
		assertThat(answer.path("basis").path("packId").isNull()).isTrue();
		assertThat(answer.path("basis").path("packVersion").isNull()).isTrue();
		assertThat(answer.path("text").asString()).isEqualTo("알림의 설명입니다.");
		JsonNode listed = answer.path("facts").get(0);
		assertThat(listed.path("kind").asString()).isEqualTo("notifications");
		assertThat(listed.path("packId").isNull()).isTrue();
		assertThat(fieldOf(listed, "안 읽은 알림의 수")).isEqualTo(unread.path("unread").asString());
		assertThat(fieldOf(listed, "거른 전체의 수")).isEqualTo(unread.path("total").asString());
		assertThat(listed.path("lines")).hasSize(unread.path("notifications").size());
		for (int i = 0; i < listed.path("lines").size(); i++) {
			assertThat(listed.path("lines").get(i).asString())
				.endsWith("[" + unread.path("notifications").get(i).path("id").asString() + "]");
		}
		assertThat(ASKED.get(0).has("tools")).isFalse();
		// 보낸 Pack 은 쓰지 않는다: 없는 Pack 을 보내도 같은 자료다.
		reply("{\"content\":\"알림의 설명입니다.\"}");
		List<JsonNode> again = ask(me, screenQuestion("inbox", "없는 Pack 7719", null, "안 읽은 알림을 요약해 줘", "inbox.unread"));
		assertThat(again.get(1).path("facts")).isEqualTo(answer.path("facts"));
		assertThat(again.get(1).path("basis")).isEqualTo(answer.path("basis"));

		// 이 알림은 왜 왔나 (조치의 알림): 그 알림 → 그 조치와 이력. 이 알림으로 내가 할 일은: 그 규칙까지.
		JsonNode assigned = null;
		JsonNode detected = null;
		for (JsonNode one : unread.path("notifications")) {
			if (assigned == null && "ASSIGNED".equals(one.path("kind").asString())) {
				assigned = one;
			}
			if (detected == null && "CHANGE_DETECTED".equals(one.path("kind").asString())) {
				detected = one;
			}
		}
		assertThat(assigned).isNotNull();
		assertThat(detected).isNotNull();
		reply("{\"content\":\"까닭의 설명입니다.\"}");
		List<JsonNode> why = ask(me, screenQuestion("inbox", null, assigned.path("id").asString(), "이 알림은 왜 왔나요?", "inbox.why"));
		assertThat(why).extracting(line -> line.path("tool").asString("")).containsExactly("get_notification", "get_action", "");
		JsonNode whyFacts = why.get(2).path("facts");
		assertThat(whyFacts).extracting(fact -> fact.path("kind").asString()).containsExactly("notification", "action");
		assertThat(whyFacts.get(0).path("id").asString()).isEqualTo(assigned.path("id").asString());
		assertThat(whyFacts.get(0).path("title").asString()).isEqualTo("알림: " + assigned.path("title").asString());
		assertThat(fieldOf(whyFacts.get(0), "무엇")).isEqualTo("ASSIGNED");
		assertThat(fieldOf(whyFacts.get(0), "누가")).isEqualTo("ast-officer");
		assertThat(whyFacts.get(1).path("id").asString()).isEqualTo(action.id());
		assertThat(whyFacts.get(1).path("packId").asString()).isEqualTo("ast-inbox");
		reply("{\"content\":\"할 일의 설명입니다.\"}");
		List<JsonNode> todo = ask(me, screenQuestion("inbox", null, assigned.path("id").asString(), "이 알림으로 내가 할 일은?", "inbox.todo"));
		assertThat(todo).extracting(line -> line.path("tool").asString("")).containsExactly("get_notification", "get_action", "get_rule", "");
		assertThat(todo.get(3).path("facts").get(2).path("id").asString()).isEqualTo(action.ruleNo());

		// 판의 알림 (변동 감지): 그 알림 → 그 판의 바뀐 항목.
		reply("{\"content\":\"판의 설명입니다.\"}");
		List<JsonNode> edition = ask(me, screenQuestion("inbox", null, detected.path("id").asString(), "이 알림은 왜 왔나요?", "inbox.why"));
		assertThat(edition).extracting(line -> line.path("tool").asString("")).containsExactly("get_notification", "get_edition", "");
		assertThat(edition.get(2).path("facts").get(1).path("id").asString()).isEqualTo(detected.path("editionId").asString());

		// 남의 알림은 읽지 못한다: 읽은 것이 없으면 모델을 부르지 않고 설명을 싣지 않는다. 없는 번호와 번호가 아닌 것도 같다.
		int before = ASKED.size();
		for (String id : List.of(assigned.path("id").asString(), "999999999", "번호가 아닌 것")) {
			List<JsonNode> others = ask(OFFICER, screenQuestion("inbox", null, id, "이 알림은 왜 왔나요?", "inbox.why"));
			JsonNode refused = others.get(others.size() - 1);
			assertThat(refused.path("text").isNull()).isTrue();
			assertThat(refused.path("notice").asString()).isEqualTo(AssistantController.NOTHING_READ);
			assertThat(refused.path("facts")).hasSize(1);
			assertThat(refused.path("facts").get(0).path("refused").asBoolean()).isTrue();
			assertThat(refused.path("facts").get(0).path("lines")).isEmpty();
		}
		// 알림을 열어 두지 않고 "이 알림"을 물으면 묻기 전에 거부한다.
		this.mvc.perform(post("/api/v1/assistant-answers").with(me).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(screenQuestion("inbox", null, null, "물음", "inbox.why"))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("ASSISTANT_FOCUS_REQUIRED"));
		assertThat(ASKED).hasSize(before);

		// 직접 적은 물음: 모델이 수신함의 도구를 고른다. 누구의 수신함인지는 모델이 정하지 못한다 (묻는 사람의 것이다).
		reply("{\"content\":null,\"tool_calls\":[" + call("c1", "list_notifications", "{}") + "]}");
		reply("{\"content\":\"알림의 설명입니다.\"}");
		List<JsonNode> free = ask(me, JSON.createObjectNode().put("screen", "inbox").put("question", "받은 알림을 보여 줘").toString());
		JsonNode all = inboxOf(me);
		JsonNode freeFact = free.get(free.size() - 1).path("facts").get(0);
		assertThat(fieldOf(freeFact, "거른 전체의 수")).isEqualTo(all.path("total").asString());
		assertThat(freeFact.path("lines")).hasSize(all.path("notifications").size());
		// 모델이 고른 조회의 카드에도 그것의 Pack 이 실린다 (이 화면은 Pack 없이 묻는다): 조치와 판의 화면으로 가는 길이 된다.
		reply("{\"content\":null,\"tool_calls\":[" + call("c2", "get_action", JSON.createObjectNode().put("actionId", action.id()).toString()) + "]}");
		reply("{\"content\":null,\"tool_calls\":["
				+ call("c3", "get_edition", JSON.createObjectNode().put("editionId", detected.path("editionId").asString()).toString()) + "]}");
		reply("{\"content\":\"조치의 설명입니다.\"}");
		List<JsonNode> picked = ask(me, JSON.createObjectNode().put("screen", "inbox").put("question", "그 조치와 판을 보여 줘").toString());
		assertThat(picked.get(picked.size() - 1).path("facts")).extracting(fact -> fact.path("packId").asString(""))
			.containsExactly("ast-inbox", "ast-inbox");
		// 읽어도 읽음이 되지 않는다.
		assertThat(inboxOf(me).path("unread").asInt()).isEqualTo(unread.path("unread").asInt());
	}

	@Test
	void Pack_정의와_용어_사전_화면의_정해진_물음은_Pack_의_정의를_화면의_조회와_같게_싣는다() throws Exception {
		prepare("ast-pack");
		JsonNode definition = read("/api/v1/pack-definition", "packId", "ast-pack");

		// 이 Pack 은 무엇을 다루나: 온톨로지 → 규칙 → 입력 자료.
		reply("{\"content\":\"Pack 의 설명입니다.\"}");
		List<JsonNode> overview = ask(OFFICER, screenQuestion("definition", "ast-pack", null, "이 Pack 은 무엇을 다루나요?", "definition.overview"));
		assertThat(overview).extracting(line -> line.path("tool").asString("")).containsExactly("get_ontology", "list_rules",
				"list_input_sources", "");
		JsonNode answer = overview.get(3);
		JsonNode facts = answer.path("facts");
		assertThat(facts).extracting(fact -> fact.path("kind").asString()).containsExactly("ontology", "rules", "inputSources");
		assertThat(answer.path("basis").path("packVersion").asString()).isEqualTo(definition.path("packVersion").asString());
		// 온톨로지의 카드: 유형, 관계 유형, 속성마다 한 줄. 정의가 준 수와 차례 그대로다.
		assertThat(facts.get(0).path("lines")).hasSize(definition.path("entityTypes").size() + definition.path("relationTypes").size()
				+ definition.path("attributes").size());
		assertThat(facts.get(0).path("lines").get(0).asString()).contains("(" + definition.path("entityTypes").get(0).path("name").asString() + ")");
		// 규칙의 카드: 규칙마다 한 줄, 정의의 차례 그대로.
		assertThat(facts.get(1).path("lines")).hasSize(definition.path("rules").size());
		for (int i = 0; i < definition.path("rules").size(); i++) {
			assertThat(facts.get(1).path("lines").get(i).asString())
				.startsWith("규칙 " + definition.path("rules").get(i).path("ruleNo").asString() + " ");
		}
		// 입력 자료의 카드: 입력 자료마다 머리 한 줄이 있다 (그 아래에 만드는 개체와 관계의 줄).
		List<String> heads = new ArrayList<>();
		facts.get(2).path("lines").forEach(line -> {
			if (!line.asString().startsWith("　")) {
				heads.add(line.asString());
			}
		});
		assertThat(heads).hasSize(definition.path("inputSources").size());
		for (int i = 0; i < heads.size(); i++) {
			assertThat(heads.get(i)).contains("(" + definition.path("inputSources").get(i).path("inputSourceId").asString() + ")");
		}
		assertThat(ASKED.get(0).has("tools")).isFalse();

		// 용어 사전: 온톨로지 하나. 같은 물음에는 같은 자료다.
		reply("{\"content\":\"용어의 설명입니다.\"}");
		List<JsonNode> terms = ask(OFFICER, screenQuestion("glossary", "ast-pack", null, "이 Pack 의 용어를 설명해 주세요", "glossary.terms"));
		assertThat(terms.get(terms.size() - 1).path("facts").get(0)).isEqualTo(facts.get(0));
		// 직접 적은 물음에서는 Pack 의 정의를 읽는 도구 넷을 모델이 고른다.
		reply("{\"content\":\"읽지 않은 답\"}");
		ask(OFFICER, screenQuestion("glossary", "ast-pack", null, "용어가 궁금합니다", null));
		assertThat(ASKED.get(ASKED.size() - 1).path("tools").findValuesAsString("name")).containsExactly("get_ontology", "list_rules",
				"get_rule", "list_input_sources", "search_manual");
		// 다른 화면의 정해진 물음은 이 화면의 것이 아니다. Pack 이 없으면 묻지 못한다.
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(screenQuestion("glossary", "ast-pack", null, "물음", "definition.overview"))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("ASSISTANT_QUESTION_UNKNOWN"));
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(screenQuestion("definition", null, null, "물음", "definition.types"))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_PACK_ID"));
	}

	@Test
	void 데이터_계약_화면에서는_제품의_API_규격을_화면의_조회와_같게_싣고_Pack_없이_묻는다() throws Exception {
		// 제품의 규격에 무엇이 있나: 화면이 부르는 조회 (getApiContract)와 같은 것을 자료로 싣는다. Pack 은 쓰지 않는다.
		JsonNode shown = read("/api/v1/api-contract");
		assertThat(shown.path("operations").size()).isGreaterThan(10);
		reply("{\"content\":\"규격의 설명입니다.\"}");
		long mark = this.audit.lastId();
		List<JsonNode> spec = ask(OFFICER,
				screenQuestion("contract", "보내도 쓰지 않는 Pack", null, "제품의 API 규격에 무엇이 있나요?", "contract.spec"));
		assertThat(spec).extracting(line -> line.path("tool").asString("")).containsExactly("get_api_contract", "");
		JsonNode answer = spec.get(1);
		assertThat(answer.path("basis").path("packId").isNull()).isTrue();
		JsonNode card = answer.path("facts").get(0);
		assertThat(card.path("kind").asString()).isEqualTo("apiContract");
		assertThat(card.path("packId").isNull()).isTrue();
		assertThat(fieldOf(card, "규격의 버전")).isEqualTo(shown.path("version").asString());
		assertThat(fieldOf(card, "주소의 수")).isEqualTo(String.valueOf(shown.path("operationCount").asInt()));
		// 주소는 화면의 목록과 같은 차례로, 하나도 빠짐없이 실린다.
		assertThat(card.path("lines").size()).isEqualTo(shown.path("operations").size());
		for (int i = 0; i < shown.path("operations").size(); i++) {
			JsonNode operation = shown.path("operations").get(i);
			assertThat(card.path("lines").get(i).asString())
				.startsWith(operation.path("method").asString() + " " + operation.path("path").asString() + " (")
				.contains(operation.path("operationId").asString());
		}
		assertThat(answer.path("text").asString()).isEqualTo("규격의 설명입니다.");
		assertThat(ASKED.get(0).has("tools")).isFalse();
		List<AuditRecord> rows = this.audit.after(mark);
		assertThat(rows.get(rows.size() - 1).detail()).contains("screen=contract").contains("mode=contract.spec").contains("reads=1");
		AuditRecord specRead = rows.stream().filter(row -> "assistantRead".equals(row.action())).findFirst().orElseThrow();
		assertThat(specRead.target()).isEqualTo("tool=get_api_contract");
		// 같은 물음에는 같은 자료가 나온다.
		reply("{\"content\":\"다른 글입니다.\"}");
		List<JsonNode> again = ask(OFFICER, screenQuestion("contract", null, null, "제품의 API 규격에 무엇이 있나요?", "contract.spec"));
		assertThat(again.get(1).path("facts")).isEqualTo(answer.path("facts"));

		// 규격에 있는 주소를 말한 설명은 실리고, 규격에 없는 주소를 지어낸 설명은 버린다.
		JsonNode one = shown.path("operations").get(0);
		reply(JSON.createObjectNode().put("content", one.path("method").asString() + " " + one.path("path").asString() + " 가 있습니다.")
			.toString());
		List<JsonNode> real = ask(OFFICER, screenQuestion("contract", null, null, "제품의 API 규격에 무엇이 있나요?", "contract.spec"));
		assertThat(real.get(1).path("textWithheld").asBoolean()).isFalse();
		reply("{\"content\":\"POST /api/v1/made-up-things-77 이 있습니다.\"}");
		List<JsonNode> made = ask(OFFICER, screenQuestion("contract", null, null, "제품의 API 규격에 무엇이 있나요?", "contract.spec"));
		assertThat(made.get(1).path("text").isNull()).isTrue();
		assertThat(made.get(1).path("textWithheld").asBoolean()).isTrue();

		// 통과와 경고의 뜻, 이 화면의 쓰는 법: 사용 설명서의 그 절을 싣는다.
		for (String id : List.of("contract.verdict", "contract.usage")) {
			reply("{\"content\":\"설명서의 풀이입니다.\"}");
			List<JsonNode> lines = ask(OFFICER, screenQuestion("contract", null, null, "물음", id));
			JsonNode manual = lines.get(lines.size() - 1).path("facts").get(0);
			assertThat(manual.path("kind").asString()).as(id).isEqualTo("manual");
			assertThat(manual.path("lines").get(0).asString()).as(id).startsWith("【").contains("데이터 계약");
			assertThat(manual.path("lines").toString()).as(id).contains("통과").contains("경고");
		}

		// 직접 적은 물음: 모델이 고를 수 있는 것은 규격의 조회와 사용 설명서뿐이다. Pack 의 자료를 읽는 도구는 없다.
		reply("{\"tool_calls\":[" + call("c1", "get_api_contract", "{}") + "," + call("c2", "list_actions", "{\"packId\":\"p\"}") + "]}");
		reply("{\"content\":\"규격의 설명입니다.\"}");
		List<JsonNode> free = ask(OFFICER, screenQuestion("contract", null, null, "조치를 읽는 주소가 있나요", null));
		assertThat(ASKED.get(ASKED.size() - 2).path("tools").findValuesAsString("name")).containsExactly("get_api_contract",
				"get_api_contract_comparison", "search_manual");
		// 모델이 "주소"를 API 의 주소로 알아듣게 이른다 (카드 N-18): 도구의 설명과 화면의 설명에 그 말이 있다.
		assertThat(ASKED.get(ASKED.size() - 2).path("tools").get(0).path("function").path("description").asString())
			.contains("API 의 주소 (엔드포인트, 경로)가 무엇인지");
		assertThat(ASKED.get(ASKED.size() - 2).path("messages").get(0).path("content").asString())
			.contains("이 화면에서 \"주소\"는 API 의 주소").contains("통과와 경고의 뜻은 사용 설명서에서");
		assertThat(free.get(free.size() - 1).path("facts")).extracting(fact -> fact.path("kind").asString()).containsExactly("apiContract");
		// 다른 화면의 정해진 물음은 이 화면의 것이 아니다.
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(screenQuestion("contract", null, null, "물음", "definition.inputs"))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("ASSISTANT_QUESTION_UNKNOWN"));
	}

	/** 지어낸 작은 규격: 주소 하나, 응답의 필드들. */
	private static String madeSpec(String version, String... fields) {
		StringBuilder properties = new StringBuilder();
		for (String field : fields) {
			properties.append("                  ").append(field).append(": { type: string }\n");
		}
		return "openapi: 3.0.3\ninfo: { title: made, version: " + version + " }\npaths:\n  /made-things:\n    get:\n"
				+ "      operationId: listMadeThings\n      responses:\n        '200':\n          description: ok\n          content:\n"
				+ "            application/json:\n              schema:\n                type: object\n                properties:\n" + properties;
	}

	private JsonNode compared(RequestPostProcessor who, String before, String after) throws Exception {
		return JSON.readTree(this.mvc
			.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/v1/api-contract-comparisons")
				.file(new org.springframework.mock.web.MockMultipartFile("after", "after.yaml", "application/yaml",
						after.getBytes(StandardCharsets.UTF_8)))
				.file(new org.springframework.mock.web.MockMultipartFile("before", "before.yaml", "application/yaml",
						before.getBytes(StandardCharsets.UTF_8)))
				.with(who).with(csrf()))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
	}

	@Test
	void 데이터_계약_화면에서_견준_결과는_견준_사람만_그_번호로_묻고_화면의_답과_같게_실린다() throws Exception {
		// 밖의 규격 두 판을 견준다: 응답의 필드 하나가 빠졌다 (경고). AI 도우미를 켠 설치라 결과의 번호가 온다.
		long before = this.audit.lastId();
		JsonNode shown = compared(OFFICER, madeSpec("1.0.0", "madeName", "madeNote"), madeSpec("2.0.0", "madeName"));
		String id = shown.path("comparisonId").asString();
		assertThat(id).matches("[0-9a-f]{32}");
		assertThat(shown.path("verdict").asString()).isEqualTo("WARNING");
		assertThat(shown.path("changes").size()).isEqualTo(1);
		assertThat(this.audit.after(before).stream().filter(row -> "compareApiContract".equals(row.action())))
			.anySatisfy(row -> assertThat(row.detail()).contains("verdict=WARNING").contains("kept=true"));

		reply("{\"content\":\"필드 madeNote 가 빠져 경고입니다.\"}");
		long mark = this.audit.lastId();
		List<JsonNode> result = ask(OFFICER, screenQuestion("contract", null, id, "이 견준 결과에서 무엇이 깨지나요?", "contract.result"));
		assertThat(result).extracting(line -> line.path("tool").asString("")).containsExactly("get_api_contract_comparison", "");
		JsonNode answer = result.get(1);
		JsonNode card = answer.path("facts").get(0);
		assertThat(card.path("kind").asString()).isEqualTo("apiContractComparison");
		assertThat(card.path("id").asString()).isEqualTo(id);
		assertThat(card.path("packId").isNull()).isTrue();
		assertThat(card.path("refused").asBoolean()).isFalse();
		// 화면이 받은 답과 같다: 판정, 견준 것, 버전, 수, 바뀐 것의 문구.
		assertThat(fieldOf(card, "판정")).isEqualTo("경고");
		assertThat(fieldOf(card, "견준 것")).isEqualTo("올린 두 규격");
		assertThat(fieldOf(card, "앞의 판의 버전")).isEqualTo("1.0.0");
		assertThat(fieldOf(card, "뒤의 판의 버전")).isEqualTo("2.0.0");
		assertThat(fieldOf(card, "바뀐 것의 수")).isEqualTo("1");
		assertThat(fieldOf(card, "깨질 수 있는 것의 수")).isEqualTo("1");
		JsonNode change = shown.path("changes").get(0);
		assertThat(card.path("lines").get(0).asString()).startsWith("경고: " + change.path("method").asString() + " " + change.path("path").asString())
			.contains(change.path("field").asString()).contains(change.path("message").asString());
		assertThat(answer.path("text").asString()).isEqualTo("필드 madeNote 가 빠져 경고입니다.");
		assertThat(answer.path("basis").path("packId").isNull()).isTrue();
		assertThat(ASKED.get(0).has("tools")).isFalse();
		List<AuditRecord> rows = this.audit.after(mark);
		assertThat(rows.get(rows.size() - 1).detail()).contains("screen=contract").contains("mode=contract.result").contains("reads=1");
		assertThat(rows.stream().filter(row -> "assistantRead".equals(row.action())).findFirst().orElseThrow().target())
			.isEqualTo("tool=get_api_contract_comparison; comparisonId=" + id);
		// 결과에 없는 필드를 지어낸 설명은 버린다.
		reply("{\"content\":\"필드 made_other_9 가 빠졌습니다.\"}");
		List<JsonNode> made = ask(OFFICER, screenQuestion("contract", null, id, "이 견준 결과에서 무엇이 깨지나요?", "contract.result"));
		assertThat(made.get(1).path("textWithheld").asBoolean()).isTrue();

		// 남은 읽지 못한다: 견준 사람의 것이다. 읽은 것이 없으니 모델에 묻지 않고 설명도 없다.
		int calls = ASKED.size();
		List<JsonNode> other = ask(user("ast-other").roles(TestRoles.OFFICER_NAMES),
				screenQuestion("contract", null, id, "이 견준 결과에서 무엇이 깨지나요?", "contract.result"));
		assertThat(other.get(other.size() - 1).path("facts").get(0).path("refused").asBoolean()).isTrue();
		assertThat(other.get(other.size() - 1).path("text").isNull()).isTrue();
		assertThat(ASKED).hasSize(calls);
		// 열어 둔 것 (견준 결과의 번호)이 없으면 묻지 못한다.
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(screenQuestion("contract", null, null, "물음", "contract.result"))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("ASSISTANT_FOCUS_REQUIRED"));
		// 직접 적은 물음: 견준 결과를 읽는 도구도 고를 수 있다. 열어 둔 것의 번호는 지침에 있다.
		reply("{\"tool_calls\":[" + call("c1", "get_api_contract_comparison", JSON.createObjectNode().put("comparisonId", id).toString()) + "]}");
		reply("{\"content\":\"경고의 풀이입니다.\"}");
		List<JsonNode> free = ask(OFFICER, screenQuestion("contract", null, id, "왜 경고가 났나요", null));
		assertThat(ASKED.get(ASKED.size() - 2).path("tools").findValuesAsString("name")).containsExactly("get_api_contract",
				"get_api_contract_comparison", "search_manual");
		assertThat(free.get(free.size() - 1).path("facts")).extracting(fact -> fact.path("kind").asString())
			.containsExactly("apiContractComparison");

		// 다시 견주면 앞의 것은 읽지 못한다 (사람마다 마지막 하나).
		JsonNode again = compared(OFFICER, madeSpec("1.0.0", "madeName"), madeSpec("1.1.0", "madeName", "madeMore"));
		assertThat(again.path("verdict").asString()).isEqualTo("PASS");
		assertThat(again.path("comparisonId").asString()).isNotEqualTo(id);
		List<JsonNode> gone = ask(OFFICER, screenQuestion("contract", null, id, "이 견준 결과에서 무엇이 깨지나요?", "contract.result"));
		assertThat(gone.get(gone.size() - 1).path("facts").get(0).path("refused").asBoolean()).isTrue();
		reply("{\"content\":\"통과입니다.\"}");
		List<JsonNode> passed = ask(OFFICER, screenQuestion("contract", null, again.path("comparisonId").asString(), "물음", "contract.result"));
		assertThat(fieldOf(passed.get(1).path("facts").get(0), "판정")).isEqualTo("통과");
		assertThat(fieldOf(passed.get(1).path("facts").get(0), "깨질 수 있는 것의 수")).isEqualTo("0");
	}

	@Test
	void 운영_화면에서는_사용_설명서만_읽어_그_절을_그대로_싣고_대시보드에서는_자료와_설명서를_읽는다() throws Exception {
		// 감사 기록 화면: Pack 없이 묻는다. 사용 설명서의 그 절을 설명서에 적힌 글 그대로 싣는다.
		reply("{\"content\":\"감사 기록 화면의 쓰는 법입니다.\"}");
		long mark = this.audit.lastId();
		List<JsonNode> usage = ask(OFFICER, screenQuestion("audit", null, null, "이 화면에서 무엇을 하나요?", "audit.usage"));
		assertThat(usage).extracting(line -> line.path("tool").asString("")).containsExactly("search_manual", "");
		JsonNode answer = usage.get(1);
		assertThat(answer.path("basis").path("packId").isNull()).isTrue();
		assertThat(answer.path("basis").path("packVersion").isNull()).isTrue();
		JsonNode card = answer.path("facts").get(0);
		assertThat(card.path("kind").asString()).isEqualTo("manual");
		assertThat(card.path("packId").isNull()).isTrue();
		// 처음의 절은 제목에 "감사 기록"이 든 절이다. 그 글의 줄이 설명서에 그대로 있다.
		String manual = Files.readString(Path.of("../../docs/manual/user-guide.md"));
		assertThat(card.path("lines").get(0).asString()).startsWith("【").contains("감사 기록");
		assertThat(card.path("lines").size()).isGreaterThan(2);
		for (JsonNode line : card.path("lines")) {
			if (!line.asString().startsWith("【") && !line.asString().startsWith("(절이 길어")) {
				assertThat(manual).contains(line.asString());
			}
		}
		assertThat(answer.path("text").asString()).isEqualTo("감사 기록 화면의 쓰는 법입니다.");
		assertThat(ASKED.get(0).has("tools")).isFalse();
		List<AuditRecord> rows = this.audit.after(mark);
		assertThat(rows.get(rows.size() - 1).detail()).contains("screen=audit").contains("mode=audit.usage").contains("reads=1");
		// 사용 설명서를 찾은 것도 읽기의 줄로 남는다. 찾을 말은 거르는 값이라 있었다는 것만 남고, Pack 은 없다.
		AuditRecord manualRead = rows.stream().filter(row -> "assistantRead".equals(row.action())).findFirst().orElseThrow();
		assertThat(manualRead.target()).isEqualTo("tool=search_manual");
		assertThat(manualRead.detail()).isEqualTo("filters=q");

		// 운영 화면에서 직접 적은 물음: 모델이 고를 수 있는 것은 사용 설명서뿐이다 (그 화면의 자료를 읽는 도구가 없다).
		reply("{\"tool_calls\":[" + call("c1", "search_manual", "{\"q\":\"백업\"}") + "," + call("c2", "list_actions", "{\"packId\":\"p\"}") + "]}");
		reply("{\"content\":\"백업의 쓰는 법입니다.\"}");
		List<JsonNode> free = ask(OFFICER, screenQuestion("backups", "보내도 쓰지 않는 Pack", null, "백업은 어떻게 하나요", null));
		assertThat(ASKED.get(ASKED.size() - 2).path("tools").findValuesAsString("name")).containsExactly("search_manual");
		assertThat(free.get(free.size() - 1).path("facts")).extracting(fact -> fact.path("kind").asString()).containsExactly("manual");
		assertThat(free.get(free.size() - 1).path("basis").path("packId").isNull()).isTrue();
		// 설명서에 없는 값을 지어낸 설명은 버린다 (설명서의 글과 대조한다).
		reply("{\"content\":\"백업은 매일 03:17 에 ZX-900 로 뜹니다.\"}");
		List<JsonNode> made = ask(OFFICER, screenQuestion("backups", null, null, "이 화면에서 무엇을 하나요?", "backups.usage"));
		assertThat(made.get(made.size() - 1).path("text").isNull()).isTrue();
		assertThat(made.get(made.size() - 1).path("textWithheld").asBoolean()).isTrue();
		// 설명서에 없는 말: 읽은 것이 없으면 설명을 싣지 않는다.
		reply("{\"tool_calls\":[" + call("c1", "search_manual", "{\"q\":\"설명서에없는말7731\"}") + "]}");
		reply("{\"content\":\"찾지 못했습니다.\"}");
		List<JsonNode> none = ask(OFFICER, screenQuestion("users", null, null, "설명서에없는말7731 이 뭔가요", null));
		assertThat(none.get(none.size() - 1).path("facts").get(0).path("refused").asBoolean()).isTrue();
		assertThat(none.get(none.size() - 1).path("text").isNull()).isTrue();

		// 대시보드: Pack 으로 묻는다. 먼저 볼 것은 처리되지 않은 변동과 내게 맡겨진 조치다. 쓰는 법은 설명서다.
		prepare("ast-dash");
		reply("{\"content\":\"먼저 볼 것의 설명입니다.\"}");
		List<JsonNode> first = ask(OFFICER, screenQuestion("dashboard", "ast-dash", null, "지금 먼저 봐야 할 것은?", "dashboard.first"));
		assertThat(first.get(first.size() - 1).path("facts")).extracting(fact -> fact.path("kind").asString())
			.containsExactly("unprocessedChanges", "actions");
		assertThat(first.get(first.size() - 1).path("basis").path("packId").asString()).isEqualTo("ast-dash");
		reply("{\"content\":\"대시보드의 쓰는 법입니다.\"}");
		List<JsonNode> dash = ask(OFFICER, screenQuestion("dashboard", "ast-dash", null, "이 화면에서 무엇을 하나요?", "dashboard.usage"));
		assertThat(dash.get(dash.size() - 1).path("facts").get(0).path("kind").asString()).isEqualTo("manual");
		// 모든 화면의 "이 화면에서 무엇을 하나": 사용 설명서에서 찾은 처음의 절이 그 화면의 절이다 (제목에 화면의 이름이 있다).
		String[][] screens = { { "dashboard", "대시보드" }, { "changes", "변동 감지" }, { "impact", "영향 범위" }, { "actions", "조치" },
				{ "relations", "관계 지도" }, { "definition", "Pack 정의" }, { "glossary", "용어 사전" }, { "audit", "감사 기록" },
				{ "users", "사용자" }, { "sources", "소스" }, { "mockMails", "모의 발송함" }, { "backups", "백업" }, { "inbox", "수신함" } };
		String focusEntity = new ActionRecords(this.dataSource).packActions("ast-dash", null, null).get(0).targetEntityId();
		String focusChange = new ActionRecords(this.dataSource).packActions("ast-dash", null, null).get(0).changeEventId();
		for (String[] screen : screens) {
			reply("{\"content\":\"쓰는 법의 설명입니다.\"}");
			boolean operation = AssistantController.MANUAL_ONLY.contains(screen[0]);
			String focus = "relations".equals(screen[0]) ? focusEntity : "impact".equals(screen[0]) ? focusChange : null;
			List<JsonNode> lines = ask(OFFICER, screenQuestion(screen[0], operation || focus != null ? null : "ast-dash", focus,
					"이 화면에서 무엇을 하나요?", screen[0] + ".usage"));
			JsonNode found = lines.get(lines.size() - 1).path("facts").get(0);
			assertThat(found.path("kind").asString()).as(screen[0]).isEqualTo("manual");
			assertThat(found.path("refused").asBoolean()).as(screen[0]).isFalse();
			assertThat(found.path("lines").get(0).asString()).as(screen[0]).startsWith("【").contains(screen[1]);
		}
		// 대시보드는 Pack 이 있어야 한다.
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(screenQuestion("dashboard", null, null, "물음", "dashboard.first"))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_PACK_ID"));
	}

	@Test
	void 모델이_답하지_않으면_마지막_줄로_까닭을_알리고_틀린_물음은_묻기_전에_거부한다() throws Exception {
		prepare("ast-down");
		modelStatus = 503;
		List<JsonNode> lines = ask(OFFICER, question("ast-down", null, "이 조치는 왜 생겼나요?"));
		assertThat(lines).hasSize(1);
		assertThat(lines.get(0).path("type").asString()).isEqualTo("failed");
		assertThat(lines.get(0).path("code").asString()).isEqualTo("ASSISTANT_MODEL_UNAVAILABLE");
		modelStatus = 200;
		int before = ASKED.size();

		// 틀린 물음: 모델을 부르지 않는다.
		for (String[] wrong : new String[][] { { "{\"screen\":\"noSuchScreen\",\"packId\":\"p\",\"question\":\"q\"}", "ASSISTANT_SCREEN_UNSUPPORTED" },
				{ "{\"screen\":\"actions\",\"question\":\"q\"}", "MISSING_PACK_ID" },
				{ "{\"screen\":\"actions\",\"packId\":\"p\",\"question\":\" \"}", "INVALID_ASSISTANT_QUESTION" },
				{ "{\"screen\":\"actions\",\"packId\":\"p\",\"question\":\"q\",\"asOf\":\"어제\"}", "INVALID_AS_OF" },
				{ "{\"screen\":\"actions\",\"packId\":\"p\",\"question\":\"q\",\"history\":[{\"role\":\"system\",\"content\":\"x\"}]}",
						"INVALID_ASSISTANT_QUESTION" } }) {
			this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
				.content(wrong[0])).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(wrong[1]));
		}
		assertThat(ASKED).hasSize(before);
		// 문서 통합을 켜지 않은 설치 (기본)에는 문서 화면이 없다: 그 화면의 물음은 404 다. 모델을 부르지 않는다.
		this.mvc.perform(post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content("{\"screen\":\"documents\",\"packId\":\"ast-down\",\"question\":\"q\"}")).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("DOCUMENTS_DISABLED"));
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
		prepare("ast-history");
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
