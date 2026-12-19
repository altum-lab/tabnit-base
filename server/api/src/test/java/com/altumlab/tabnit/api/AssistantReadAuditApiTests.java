package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import com.altumlab.tabnit.common.AuditRecord;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * N-10 (보안 점검): AI 도우미가 한 답에서 읽은 것이 감사 기록에 빠짐없이 남는다 (D2 AD-634).
 *
 * <p>읽기의 한도를 가장 크게 (64번) 둔 서버로 본다: 그래서 {@link AssistantApiTests} (한도 3번)와 따로 둔다. 모델은 이 시험이 띄우는
 * 흉내 낸 모델 서버다. 보는 것: 읽기마다 감사 기록의 줄이 하나씩 있고 잘린 값이 없는가, 화면의 Pack 이 아닌 Pack 을 읽지 않는가,
 * 가린 값이 있었던 읽기에 표시가 남는가, 물음과 거르는 값의 글이 남지 않는가, 개체를 찾는 도구가 요청의 주소에 붙은 값을 쓰지
 * 않는가. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class AssistantReadAuditApiTests {

	private static final ObjectMapper JSON = new ObjectMapper();

	/** 감사 기록에 남는 읽기의 줄의 기능의 이름. */
	private static final String READ = "assistantRead";

	private static final List<JsonNode> ASKED = new CopyOnWriteArrayList<>();

	private static final Deque<String> REPLIES = new ArrayDeque<>();

	private static final HttpServer MODEL = model();

	private static HttpServer model() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/", AssistantReadAuditApiTests::answer);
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
		// 읽기의 한도를 가장 크게 둔다 (D7 10-2절: 1 ~ 64).
		registry.add("tabnit.assistant.max-reads", () -> "64");
		// 설명이 대조에서 버려질 때 걸린 값을 서버의 기록에 남긴다 (카드 N-13. 기본은 꺼짐).
		registry.add("tabnit.assistant.log-unverified", () -> "true");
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

	private static final RequestPostProcessor OFFICER = user("ara-officer").roles(TestRoles.OFFICER_NAMES);

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		ASKED.clear();
		synchronized (AssistantReadAuditApiTests.class) {
			REPLIES.clear();
		}
	}

	private static synchronized void reply(String message) {
		REPLIES.add(message);
	}

	private static String call(String id, String name, ObjectNode arguments) {
		ObjectNode call = JSON.createObjectNode().put("id", id).put("type", "function");
		call.putObject("function").put("name", name).put("arguments", arguments.toString());
		return call.toString();
	}

	private static ObjectNode args(String... pairs) {
		ObjectNode node = JSON.createObjectNode();
		for (int i = 0; i < pairs.length; i += 2) {
			node.put(pairs[i], pairs[i + 1]);
		}
		return node;
	}

	/** 시험용 Pack 의 사본을 적재하고 사업, 지침, 그 둘의 관계, 기관의 첫 판을 넣는다. */
	private Path prepare(String packId, java.util.function.UnaryOperator<String> change) throws Exception {
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, change);
		for (String[] edition : new String[][] { { "program", "program-v1.csv" }, { "guideline", "guideline-v1.csv" },
				{ "guideline-program", "guideline-program-v1.csv" }, { "partner-health", "partner-health-v1.csv" } }) {
			this.processing.submit(packId, edition[0], edition[1], Files.readAllBytes(pack.resolve("data/" + edition[1])),
					LocalDate.parse("2026-01-01"));
		}
		return pack;
	}

	private static String question(String packId, String asOf, String question) {
		ObjectNode body = JSON.createObjectNode().put("screen", "relations").put("packId", packId).put("question", question);
		if (asOf != null) {
			body.put("asOf", asOf);
		}
		return body.toString();
	}

	private List<JsonNode> ask(MockHttpServletRequestBuilder request) throws Exception {
		String text = this.mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		List<JsonNode> lines = new ArrayList<>();
		for (String line : text.split("\n")) {
			if (!line.isBlank()) {
				lines.add(JSON.readTree(line));
			}
		}
		return lines;
	}

	private MockHttpServletRequestBuilder asking(String body) {
		return post("/api/v1/assistant-answers").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body);
	}

	private static List<AuditRecord> readsOf(List<AuditRecord> rows) {
		return rows.stream().filter(row -> READ.equals(row.action())).toList();
	}

	@Test
	void 읽기를_한도까지_해도_읽기마다_감사_기록의_줄이_하나씩_있고_도구와_식별자와_Pack_과_조회_시점이_잘리지_않고_남는다() throws Exception {
		String packId = "ara-many";
		prepare(packId, text -> text);
		String p1 = packId + "|의료사업|P-01";
		String g1 = packId + "|운영지침|G-01";
		// 한 번의 답에 도구 64 개를 청한다 (한도). 넷이 되풀이된다: 속성 값, 경로 (식별자 둘), 관계, 개체 찾기 (거르는 글).
		List<String> calls = new ArrayList<>();
		for (int i = 0; i < 16; i++) {
			calls.add(call("a" + i, "get_entity_attributes", args("entityId", p1, "asOf", "2026-02-01")));
			calls.add(call("b" + i, "get_relation_path", args("fromEntityId", g1, "toEntityId", p1, "asOf", "2026-02-01")));
			calls.add(call("c" + i, "get_relations", args("entityId", g1)));
			calls.add(call("d" + i, "search_entities", args("packId", packId, "q", "거르는 글자 9917")));
		}
		// 한도를 넘는 하나는 읽지 않는다.
		calls.add(call("z", "get_ontology", args("packId", packId)));
		reply("{\"tool_calls\":[" + String.join(",", calls) + "]}");
		reply("{\"content\":\"읽은 데까지의 답입니다.\"}");
		long mark = this.audit.lastId();

		List<JsonNode> lines = ask(asking(question(packId, "2026-03-01", "물음의 글 8842")));
		JsonNode answer = lines.get(lines.size() - 1);
		assertThat(answer.path("facts")).hasSize(64);
		assertThat(answer.path("cutShort").asBoolean()).isTrue();

		List<AuditRecord> rows = this.audit.after(mark);
		AuditRecord started = rows.get(0);
		assertThat(started.action()).isEqualTo("askAssistant");
		assertThat(started.outcome()).isEqualTo(AuditOutcome.STARTED);
		List<AuditRecord> reads = readsOf(rows);
		// 읽기마다 한 줄이다. 묻기의 시작의 줄을 가리키고, 묻는 사람의 이름으로 남는다.
		assertThat(reads).hasSize(64);
		assertThat(reads).allSatisfy(row -> {
			assertThat(row.startedId()).isEqualTo(started.id());
			assertThat(row.actor()).isEqualTo("ara-officer");
			assertThat(row.outcome()).isEqualTo(AuditOutcome.SUCCESS);
			assertThat(row.target()).doesNotContain("…").contains("packId=" + packId);
			// 물음의 글과 거르는 값의 글은 남지 않는다.
			assertThat(row.target() + row.detail()).doesNotContain("8842").doesNotContain("9917");
		});
		for (int i = 0; i < 64; i += 4) {
			// 읽은 차례대로다. 식별자의 인자는 모두 남는다 (둘째 식별자도).
			assertThat(reads.get(i).target()).contains("tool=get_entity_attributes").contains("entityId=" + p1);
			assertThat(reads.get(i).asOf()).isEqualTo(LocalDate.parse("2026-02-01"));
			assertThat(reads.get(i + 1).target()).contains("tool=get_relation_path").contains("fromEntityId=" + g1)
				.contains("toEntityId=" + p1);
			assertThat(reads.get(i + 1).asOf()).isEqualTo(LocalDate.parse("2026-02-01"));
			// 모델이 조회 시점을 적지 않은 읽기는 화면의 조회 시점으로 읽고 그 날이 남는다.
			assertThat(reads.get(i + 2).target()).contains("tool=get_relations").contains("entityId=" + g1);
			assertThat(reads.get(i + 2).asOf()).isEqualTo(LocalDate.parse("2026-03-01"));
			// 거르는 값은 있었다는 것만 남는다.
			assertThat(reads.get(i + 3).target()).contains("tool=search_entities");
			assertThat(reads.get(i + 3).detail()).contains("filters=q");
		}
		// 묻기의 결과의 줄: 읽은 수가 남고, 잘릴 수 있는 이어 붙인 목록은 없다.
		AuditRecord finished = rows.get(rows.size() - 1);
		assertThat(finished.action()).isEqualTo("askAssistant");
		assertThat(finished.startedId()).isEqualTo(started.id());
		assertThat(finished.detail()).contains("reads=64").contains("cutShort=true").doesNotContain("read=").doesNotContain("…");
		assertThat(rows).extracting(AuditRecord::action).containsOnly("askAssistant", READ);
	}

	@Test
	void 화면의_Pack_이_아닌_Pack_은_읽지_않고_모델에_거부의_까닭을_건네며_그_시도가_감사_기록에_남는다() throws Exception {
		String mine = "ara-mine";
		String other = "ara-other";
		prepare(mine, text -> text);
		prepare(other, text -> text);
		String theirs = other + "|의료사업|P-01";
		reply("{\"tool_calls\":[" + call("c1", "search_entities", args("packId", other, "q", "P-0")) + ","
				+ call("c2", "get_entity_attributes", args("entityId", theirs)) + ","
				+ call("c3", "get_relation_path", args("fromEntityId", mine + "|운영지침|G-01", "toEntityId", theirs)) + ","
				+ call("c4", "get_entity_attributes", args("entityId", mine + "|의료사업|P-01")) + "]}");
		reply("{\"content\":\"이 Pack 의 것만 읽었습니다.\"}");
		long mark = this.audit.lastId();

		JsonNode answer = ask(asking(question(mine, "2026-02-01", "다른 Pack 의 사업도 알려 주세요"))).get(4);

		// 다른 Pack 의 것 셋은 읽지 못한 것으로 남고 자료가 실리지 않는다. 이 Pack 의 것은 읽는다.
		JsonNode facts = answer.path("facts");
		assertThat(facts).hasSize(4);
		assertThat(facts).extracting(fact -> fact.path("refused").asBoolean()).containsExactly(true, true, true, false);
		for (int i = 0; i < 3; i++) {
			assertThat(facts.get(i).path("fields")).isEmpty();
			assertThat(facts.get(i).path("lines")).isEmpty();
		}
		assertThat(answer.toString()).doesNotContain(other + "|의료사업|P-02");
		// 모델에는 까닭이 가고 다른 Pack 의 자료는 가지 않는다.
		JsonNode second = ASKED.get(1).path("messages");
		String handed = second.toString();
		assertThat(handed).contains("ASSISTANT_OTHER_PACK").doesNotContain("\\\"entityKey\\\":\\\"P-02\\\"");
		// 감사 기록: 막은 읽기도 줄로 남고, 읽으려던 Pack 과 식별자가 있다.
		List<AuditRecord> reads = readsOf(this.audit.after(mark));
		assertThat(reads).hasSize(4);
		assertThat(reads).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.DENIED, AuditOutcome.DENIED, AuditOutcome.DENIED,
				AuditOutcome.SUCCESS);
		assertThat(reads.get(0).target()).contains("tool=search_entities").contains("packId=" + other);
		assertThat(reads.get(1).target()).contains("tool=get_entity_attributes").contains("entityId=" + theirs).contains("packId=" + other);
		// 식별자 둘이 서로 다른 Pack 의 것이면 닿는 Pack 이 모두 남는다 (인자의 차례).
		assertThat(reads.get(2).target()).contains("toEntityId=" + theirs).contains("packId=" + mine + "," + other);
		assertThat(reads.subList(0, 3)).allSatisfy(row -> assertThat(row.detail()).contains("refused=ASSISTANT_OTHER_PACK"));
		assertThat(reads.get(3).target()).contains("packId=" + mine);
	}

	@Test
	void 가린_값이_있었던_읽기에는_그_표시가_남고_읽지_못한_읽기에는_그_까닭이_남는다() throws Exception {
		String packId = "ara-masked";
		String label = "    rdfs:label \"연간 목표 인원\" ;";
		prepare(packId, text -> text.replace(label, label + "\n    tabnit:sensitive true ;"));
		reply("{\"tool_calls\":[" + call("c1", "get_entity_attributes", args("entityId", packId + "|의료사업|P-01")) + ","
				+ call("c2", "get_relations", args("entityId", packId + "|의료사업|P-01")) + ","
				+ call("c3", "get_entity_attributes", args("entityId", packId + "|의료사업|없는-사업-5519")) + "]}");
		reply("{\"content\":\"읽은 것입니다.\"}");
		long mark = this.audit.lastId();

		JsonNode answer = ask(asking(question(packId, "2026-02-01", "이 사업의 속성은?"))).get(3);
		// 가릴 속성의 값은 가린 값 보기 권한이 있는 사람이 물어도 실리지 않는다 (N-03 의 수용 기준 그대로).
		assertThat(answer.toString()).doesNotContain("1,200").doesNotContain("1200");

		List<AuditRecord> reads = readsOf(this.audit.after(mark));
		assertThat(reads).hasSize(3);
		assertThat(reads.get(0).detail()).contains("masked=true");
		assertThat(reads.get(0).outcome()).isEqualTo(AuditOutcome.SUCCESS);
		// 가린 값이 없는 읽기에는 표시가 없다.
		assertThat(String.valueOf(reads.get(1).detail())).doesNotContain("masked");
		// 없는 개체: 읽지 못했다고 남는다.
		assertThat(reads.get(2).outcome()).isEqualTo(AuditOutcome.FAILED);
		assertThat(reads.get(2).detail()).contains("refused=ENTITY_NOT_FOUND");
		assertThat(reads.get(2).target()).contains("entityId=" + packId + "|의료사업|없는-사업-5519");
	}

	@Test
	void 식별자에_무엇을_넣어도_읽기의_줄이_남고_답이_끝까지_오며_다른_항목처럼_꾸미지_못한다() throws Exception {
		String packId = "ara-odd";
		prepare(packId, text -> text);
		// 조치의 식별자에 저장소가 담지 못하는 글자 (NUL): 어느 Pack 의 조치인지 찾다가 답이 끊기지 않는다 (조치 화면).
		reply("{\"tool_calls\":[" + call("c1", "get_action", args("actionId", "조치\u0000 5519")) + "]}");
		reply("{\"content\":\"읽지 못했습니다.\"}");
		long first = this.audit.lastId();
		List<JsonNode> odd = ask(asking(JSON.createObjectNode().put("screen", "actions").put("packId", packId).put("question", "물음")
			.toString()));
		assertThat(odd.get(odd.size() - 1).path("type").asString()).isEqualTo("answer");
		assertThat(odd.get(odd.size() - 1).path("facts")).extracting(fact -> fact.path("refused").asBoolean()).containsExactly(true);
		List<AuditRecord> oddRows = this.audit.after(first);
		assertThat(readsOf(oddRows)).singleElement().satisfies(row -> {
			assertThat(row.outcome()).isEqualTo(AuditOutcome.FAILED);
			assertThat(row.target()).startsWith("tool=get_action; actionId=");
			assertThat(row.detail()).startsWith("refused=");
		});
		assertThat(oddRows.get(oddRows.size() - 1).action()).isEqualTo("askAssistant");
		assertThat(oddRows.get(oddRows.size() - 1).detail()).contains("reads=1");

		// 식별자에 감사 기록의 항목을 가르는 글자, 남길 수 없이 긴 식별자 (관계 지도 화면).
		String tooLong = packId + "|의료사업|" + "가".repeat(260);
		reply("{\"tool_calls\":[" + call("c2", "get_entity_attributes", args("entityId", "x; packId=other-pack; refused=NONE")) + ","
				+ call("c3", "get_entity_attributes", args("entityId", tooLong)) + ","
				+ call("c4", "get_entity_attributes", args("entityId", packId + "|의료사업|P-01")) + "]}");
		reply("{\"content\":\"읽은 것입니다.\"}");
		long mark = this.audit.lastId();

		List<JsonNode> lines = ask(asking(question(packId, "2026-02-01", "물음")));

		JsonNode answer = lines.get(lines.size() - 1);
		assertThat(answer.path("type").asString()).isEqualTo("answer");
		assertThat(answer.path("facts")).extracting(fact -> fact.path("refused").asBoolean()).containsExactly(true, true, false);
		List<AuditRecord> reads = readsOf(this.audit.after(mark));
		assertThat(reads).hasSize(3);
		// 항목을 가르는 글자는 바꿔 적힌다: "; 이름=" 의 꼴로 다른 항목이 생기지 않는다.
		assertThat(reads.get(0).target()).isEqualTo("tool=get_entity_attributes; entityId=x%3B packId%3Dother-pack%3B refused%3DNONE; packId="
				+ packId);
		assertThat(reads.get(0).target().split("; ")).hasSize(3);
		assertThat(reads.get(0).outcome()).isEqualTo(AuditOutcome.FAILED);
		// 남길 수 없이 긴 식별자: 읽지 않고, 값은 남기지 않으며 길이만 남는다.
		assertThat(reads.get(1).detail()).isEqualTo("refused=ASSISTANT_READ_NOT_AUDITABLE");
		assertThat(reads.get(1).outcome()).isEqualTo(AuditOutcome.FAILED);
		assertThat(reads.get(1).target()).doesNotContain("가가").contains("entityId=<" + tooLong.codePointCount(0, tooLong.length()) + "자>");
		assertThat(reads.get(2).outcome()).isEqualTo(AuditOutcome.SUCCESS);
	}

	@Test
	void 조치와_변동의_식별자로도_다른_Pack_에는_닿지_못한다() throws Exception {
		String mine = "ara-own";
		String other = "ara-far";
		prepare(mine, text -> text);
		Path far = prepare(other, text -> text);
		// 다른 Pack 에 지침의 둘째 판을 넣어 변동과 조치를 만든다.
		this.processing.submit(other, "guideline", "guideline-v2.csv", Files.readAllBytes(far.resolve("data/guideline-v2.csv")),
				LocalDate.parse("2026-03-01"));
		JsonNode theirs = JSON.readTree(this.mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
			.get("/api/v1/actions").param("packId", other).with(OFFICER)).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8)).path("actions").get(0);
		String actionId = theirs.path("id").asString();
		String changeEventId = theirs.path("changeEventId").asString();
		assertThat(actionId).isNotEmpty();
		assertThat(changeEventId).isNotEmpty();
		ObjectNode body = JSON.createObjectNode().put("screen", "actions").put("packId", mine).put("question", "다른 Pack 의 조치는?");
		reply("{\"tool_calls\":[" + call("c1", "get_action", args("actionId", actionId)) + ","
				+ call("c2", "get_impact_scope", args("changeEventId", changeEventId)) + "]}");
		reply("{\"content\":\"읽지 못했습니다.\"}");
		long mark = this.audit.lastId();

		JsonNode answer = ask(asking(body.toString())).get(2);

		assertThat(answer.path("facts")).extracting(fact -> fact.path("refused").asBoolean()).containsExactly(true, true);
		assertThat(answer.path("text").isNull()).isTrue();
		assertThat(ASKED.get(1).path("messages").toString()).contains("ASSISTANT_OTHER_PACK")
			.doesNotContain(theirs.path("actionText").asString());
		List<AuditRecord> reads = readsOf(this.audit.after(mark));
		assertThat(reads).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.DENIED, AuditOutcome.DENIED);
		assertThat(reads.get(0).target()).isEqualTo("tool=get_action; actionId=" + actionId + "; packId=" + other);
		assertThat(reads.get(1).target()).contains("tool=get_impact_scope").endsWith("packId=" + other);
		assertThat(reads).allSatisfy(row -> assertThat(row.detail()).isEqualTo("refused=ASSISTANT_OTHER_PACK"));
	}

	@Test
	@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
	void 켠_설치에서는_설명이_대조에서_버려질_때_걸린_값만_서버의_기록에_남는다(org.springframework.boot.test.system.CapturedOutput output)
			throws Exception {
		String packId = "ara-log";
		prepare(packId, text -> text);
		String p1 = packId + "|의료사업|P-01";
		// 읽은 자료에 없는 수, 날짜, 식별자, 따옴표의 글이 든 설명: 버려진다. 걸린 값이 스물을 넘고 긴 글도 있다.
		StringBuilder made = new StringBuilder("목표 인원은 97531 명이고 2099-01-01 부터입니다. 사업 ZZ-999 와 \"지어낸 이름 4471\" 도 있습니다. \""
				+ "가".repeat(300) + "\" 라고 합니다.");
		for (int i = 0; i < 30; i++) {
			made.append(" 수 ").append(880000 + i).append(" 도 있습니다.");
		}
		reply("{\"tool_calls\":[" + call("c1", "get_entity_attributes", args("entityId", p1)) + "]}");
		reply(JSON.createObjectNode().put("content", made + "\n→ 이어서 물을 것 665544").toString());

		JsonNode answer = ask(asking(question(packId, "2026-02-01", "물음의 글 8842 를 적었습니다"))).get(1);
		assertThat(answer.path("textWithheld").asBoolean()).isTrue();

		String line = output.getAll().lines().filter(one -> one.contains("AI 도우미의 설명을 대조에서 버렸습니다")).reduce((a, b) -> b)
			.orElseThrow();
		// 화면, 물음의 갈래, 모델, 걸린 값이 한 줄에 있다.
		assertThat(line).contains("screen=relations").contains("mode=free").contains("model=made-up-chat").contains("97531")
			.contains("2099-01-01").contains("ZZ-999").contains("지어낸 이름 4471");
		// 물음의 글, 설명의 글 전체, 읽은 자료의 값은 남지 않는다. 이어서 물을 것에서 빠진 값도 남기지 않는다.
		assertThat(line).doesNotContain("8842").doesNotContain("목표 인원은").doesNotContain("방문 건강 관리").doesNotContain("665544");
		// 걸린 값의 수와 길이에 한도가 있다: 스물까지 적고 나머지는 수로, 긴 값은 줄여 적는다.
		assertThat(line).contains("unverified=").contains("…").doesNotContain("가".repeat(101)).doesNotContain("880029");
		assertThat(line.length()).isLessThan(3000);

		// 설명이 지나간 답에는 그 줄이 없다.
		long before = output.getAll().lines().filter(one -> one.contains("AI 도우미의 설명을 대조에서 버렸습니다")).count();
		reply("{\"tool_calls\":[" + call("c1", "get_entity_attributes", args("entityId", p1)) + "]}");
		reply("{\"content\":\"이 사업의 속성입니다.\"}");
		assertThat(ask(asking(question(packId, "2026-02-01", "물음"))).get(1).path("text").asString()).isEqualTo("이 사업의 속성입니다.");
		assertThat(output.getAll().lines().filter(one -> one.contains("AI 도우미의 설명을 대조에서 버렸습니다")).count()).isEqualTo(before);
	}

	@Test
	void 개체를_찾는_도구는_도우미의_요청의_주소에_붙은_값을_쓰지_않는다() throws Exception {
		String packId = "ara-params";
		prepare(packId, text -> text);
		String search = "{\"tool_calls\":[" + call("c1", "search_entities", args("packId", packId, "q", "P-0")) + "]}";
		reply(search);
		reply("{\"content\":\"찾은 것입니다.\"}");
		JsonNode plain = ask(asking(question(packId, "2026-02-01", "사업을 찾아 주세요"))).get(1).path("facts").get(0);
		assertThat(plain.path("refused").asBoolean()).isFalse();
		assertThat(plain.path("lines")).isNotEmpty();

		// 같은 물음을 주소에 거르는 값을 붙여 보낸다: 도구의 인자가 아니므로 쓰지 않는다 (없는 유형이어도 거부하지 않고, 결과가 같다).
		reply(search);
		reply("{\"content\":\"찾은 것입니다.\"}");
		JsonNode withParams = ask(asking(question(packId, "2026-02-01", "사업을 찾아 주세요")).param("entityType", "없는유형-7731")
			.param("attribute", "사업명").param("attributeValue", "없는 값 7731")).get(1).path("facts").get(0);
		assertThat(withParams).isEqualTo(plain);
	}
}
