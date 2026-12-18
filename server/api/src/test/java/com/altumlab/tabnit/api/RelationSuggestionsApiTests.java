package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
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
import com.altumlab.tabnit.core.Relation;
import com.altumlab.tabnit.core.RelationQuery;
import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 카드 N-06 수용 기준 (AI 기능의 7-5 "관계의 제안", D7 10-3절): 사람이 청하면 개체의 글에서 관계로 보이는 쌍을 모델에게
 * 물어 제안으로 저장하고, 사람이 확인한 것만 관계의 등록 (직접 등록의 판)으로 엔진에 넘어간다.
 *
 * <p>모델은 흉내 낸 서버다 (이 PC 안에서만 뜬다): 실제 모델을 부르지 않는다. 시험용 Pack 의 사본에 지어낸 판을 올린다.
 * 그 Pack 의 관계 유형 "지침적용"은 운영지침에서 의료사업으로 간다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RelationSuggestionsApiTests {

	private static final RequestPostProcessor WRITER = user("n6-writer").roles("DATA_MANAGER");

	private static final RequestPostProcessor OTHER_WRITER = user("n6-other").roles("DATA_MANAGER");

	private static final RequestPostProcessor READER = user("n6-reader").roles("FIELD_OFFICER");

	private static final String PROGRAMS = "사업코드,사업명,운영여부,연간목표인원,연계사업코드\nP-01,새벽 검진 사업,예,100,\nP-02,한낮 상담 사업,예,200,\n";

	private static final String GUIDELINES = "지침번호,제목,점검주기일\nG-01,새벽 검진 사업의 운영 지침,30\nG-02,한낮 상담 사업 안내,90\n"
			+ "G-03,따로 가는 지침,60\n";

	private static final String DIRECT_SOURCE = "direct-relation:지침적용|운영지침|의료사업";

	/** 흉내 낸 모델 서버가 받은 본문. */
	private static final List<String> ASKED = new CopyOnWriteArrayList<>();

	/** 대화의 주소가 줄 상태와 답의 글. 차례로 하나씩 쓰고, 마지막 것은 되풀이한다. */
	private static volatile int chatStatus = 200;

	private static final List<String> CHAT_REPLIES = new CopyOnWriteArrayList<>();

	private static final tools.jackson.databind.ObjectMapper JSON = new tools.jackson.databind.ObjectMapper();

	/** 있으면 흉내 낸 모델이 답하기 전에 이것이 풀리기를 기다린다 (청이 도는 동안을 만든다). */
	private static volatile java.util.concurrent.CountDownLatch hold;

	private static final HttpServer MODEL = model();

	private static HttpServer model() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/", RelationSuggestionsApiTests::answer);
			server.start();
			return server;
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void answer(HttpExchange exchange) throws IOException {
		ASKED.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
		java.util.concurrent.CountDownLatch waiting = hold;
		if (waiting != null) {
			try {
				waiting.await(20, java.util.concurrent.TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		String content = CHAT_REPLIES.isEmpty() ? "{\"pairs\":[]}" : CHAT_REPLIES.get(Math.min(ASKED.size(), CHAT_REPLIES.size()) - 1);
		tools.jackson.databind.node.ObjectNode reply = JSON.createObjectNode();
		reply.putArray("choices").addObject().putObject("message").put("content", content);
		byte[] body = JSON.writeValueAsString(reply).getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(chatStatus, body.length);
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
		registry.add("tabnit.model.api-key", () -> "made-up-key-6606");
	}

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	AuditLog audit;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		ASKED.clear();
		CHAT_REPLIES.clear();
		chatStatus = 200;
		hold = null;
	}

	// ── 청하고, 확인하고, 엔진에 넘긴다 ───────────────────────────────────

	@Test
	void 청하면_받을_것만_제안으로_저장하고_확인한_것만_관계로_등록된다() throws Exception {
		String packId = pack("n6-ok", text -> text);
		upload(packId, "guideline-program", "2026-01-01", "지침번호,사업코드\nG-02,P-02\n");
		// 첫 물음 (지침의 글이 사업을 가리키는가)의 답과 둘째 물음 (사업의 글이 지침을 가리키는가)의 답.
		CHAT_REPLIES.add(pairs(pair(id(packId, "운영지침", "G-01"), id(packId, "의료사업", "P-01"), "새벽 검진 사업의 운영", "0.9"),
				// 이미 관계로 있는 쌍.
				pair(id(packId, "운영지침", "G-02"), id(packId, "의료사업", "P-02"), "한낮 상담 사업", "0.8"),
				// 글에는 있으나 가리킨 사업의 이름이 없다.
				pair(id(packId, "운영지침", "G-03"), id(packId, "의료사업", "P-01"), "따로 가는 지침", "0.7"),
				// 준 것에 없는 개체.
				pair(id(packId, "운영지침", "G-99"), id(packId, "의료사업", "P-01"), "새벽 검진 사업", "0.7")));
		CHAT_REPLIES.add(pairs());
		long mark = this.audit.lastId();

		String asked = suggest(packId, "지침적용", "2026-03-01").andExpect(status().isOk())
			.andExpect(jsonPath("$.packId").value(packId))
			.andExpect(jsonPath("$.relationType").value("지침적용"))
			.andExpect(jsonPath("$.asOf").value("2026-03-01"))
			.andExpect(jsonPath("$.modelName").value("made-up-chat"))
			.andExpect(jsonPath("$.requestCount").value(2))
			.andExpect(jsonPath("$.acceptedCount").value(1))
			.andExpect(jsonPath("$.discardedExisting").value(1))
			.andExpect(jsonPath("$.discardedMissingEvidence").value(1))
			.andExpect(jsonPath("$.discardedUnknownEntity").value(1))
			.andExpect(jsonPath("$.discardedMalformed").value(0))
			.andExpect(jsonPath("$.suggestions", hasSize(1)))
			.andExpect(jsonPath("$.suggestions[0].status").value("PENDING"))
			.andExpect(jsonPath("$.suggestions[0].relationType").value("지침적용"))
			.andExpect(jsonPath("$.suggestions[0].relationTypeLabel").isString())
			.andExpect(jsonPath("$.suggestions[0].from.entityId").value(id(packId, "운영지침", "G-01")))
			.andExpect(jsonPath("$.suggestions[0].to.entityId").value(id(packId, "의료사업", "P-01")))
			.andExpect(jsonPath("$.suggestions[0].to.displayName").value("새벽 검진 사업"))
			.andExpect(jsonPath("$.suggestions[0].asOf").value("2026-03-01"))
			.andExpect(jsonPath("$.suggestions[0].evidence.entityId").value(id(packId, "운영지침", "G-01")))
			.andExpect(jsonPath("$.suggestions[0].evidence.attribute").value("지침제목"))
			.andExpect(jsonPath("$.suggestions[0].evidence.text").value("새벽 검진 사업의 운영"))
			.andExpect(jsonPath("$.suggestions[0].evidence.masked").value(false))
			.andExpect(jsonPath("$.suggestions[0].confidence").value(0.9))
			.andExpect(jsonPath("$.suggestions[0].modelName").value("made-up-chat"))
			.andExpect(jsonPath("$.suggestions[0].requestedBy").value("n6-writer"))
			.andExpect(jsonPath("$.suggestions[0].editionId").doesNotExist())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		String suggestionId = JsonPath.read(asked, "$.suggestions[0].id");

		// 모델에는 그 날에 유효한 개체의 글과 이름이 갔다. 두 번 물었다: 지침의 글, 사업의 글.
		assertThat(ASKED).hasSize(2);
		assertThat(ASKED.get(0)).contains("새벽 검진 사업의 운영 지침").contains("따로 가는 지침").contains("지침적용");
		// 제안은 관계가 아니다: 확인하기 전에는 엔진에 아무것도 없다.
		assertThat(targets(id(packId, "운영지침", "G-01"), "2026-12-31")).isEmpty();
		// 감사 기록에는 누가 무엇을 청했는지와 모델의 이름과 수가 남는다. 글은 남지 않는다.
		AuditRecord done = this.audit.after(mark).stream().filter(row -> "suggestRelations".equals(row.action())).toList().get(1);
		assertThat(done.actor()).isEqualTo("n6-writer");
		assertThat(done.target()).contains("packId=" + packId).contains("relationType=지침적용");
		assertThat(done.detail()).isEqualTo("model=made-up-chat; requests=2; accepted=1; discarded=3");

		// 보기만 하는 사람도 제안의 목록을 본다. 상태로 거른다.
		this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId).with(READER)).andExpect(status().isOk())
			.andExpect(jsonPath("$.suggestions", hasSize(1)))
			.andExpect(jsonPath("$.suggestions[0].id").value(suggestionId));
		this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId).param("status", "CONFIRMED").with(READER))
			.andExpect(status().isOk()).andExpect(jsonPath("$.suggestions", hasSize(0)));

		// 다시 청해도 쌓이지 않는다: 앞서 제안된 쌍은 넣지 않는다.
		ASKED.clear();
		suggest(packId, "지침적용", "2026-03-01").andExpect(status().isOk())
			.andExpect(jsonPath("$.acceptedCount").value(0))
			.andExpect(jsonPath("$.discardedExisting").value(2))
			.andExpect(jsonPath("$.suggestions", hasSize(1)));

		// 확인하면 관계의 등록 (직접 등록의 판)으로 엔진에 넘어간다. 그 뒤는 지금의 흐름이다.
		decide(suggestionId, "CONFIRM", "\"effectiveDate\": \"2026-05-01\"", OTHER_WRITER).andExpect(status().isOk())
			.andExpect(jsonPath("$.suggestion.id").value(suggestionId))
			.andExpect(jsonPath("$.suggestion.status").value("CONFIRMED"))
			.andExpect(jsonPath("$.suggestion.decidedBy").value("n6-other"))
			.andExpect(jsonPath("$.suggestion.decidedAt").isString())
			.andExpect(jsonPath("$.suggestion.editionId").isString())
			.andExpect(jsonPath("$.relation.relationType").value("지침적용"))
			.andExpect(jsonPath("$.relation.from.entityId").value(id(packId, "운영지침", "G-01")))
			.andExpect(jsonPath("$.relation.to.entityId").value(id(packId, "의료사업", "P-01")))
			.andExpect(jsonPath("$.relation.validFrom").value("2026-05-01"))
			.andExpect(jsonPath("$.relation.basis.inputSourceId").value(DIRECT_SOURCE))
			.andExpect(jsonPath("$.relation.changeEventId").isString())
			.andExpect(jsonPath("$.relation.processing.status").value("PROCESSED"))
			.andExpect(jsonPath("$.processingNotStarted").value(false));
		assertThat(targets(id(packId, "운영지침", "G-01"), "2026-05-01")).containsExactly(id(packId, "의료사업", "P-01") + " ← " + DIRECT_SOURCE);
		assertThat(targets(id(packId, "운영지침", "G-01"), "2026-04-30")).isEmpty();

		// 이미 정한 제안은 다시 정하지 못한다. 관계가 하나 더 생기지 않는다.
		decide(suggestionId, "CONFIRM", "\"effectiveDate\": \"2026-06-01\"", WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("RELATION_SUGGESTION_DECIDED"));
		decide(suggestionId, "REJECT", null, WRITER).andExpect(status().isConflict());
		assertThat(targets(id(packId, "운영지침", "G-01"), "2026-12-31")).hasSize(1);
	}

	@Test
	void 물리친_제안은_관계가_되지_않고_다시_청해도_되살아나지_않는다() throws Exception {
		String packId = pack("n6-reject", text -> text);
		CHAT_REPLIES.add(pairs(pair(id(packId, "운영지침", "G-01"), id(packId, "의료사업", "P-01"), "새벽 검진 사업", "0.6")));
		CHAT_REPLIES.add(pairs());
		String asked = suggest(packId, "지침적용", "2026-03-01").andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		String suggestionId = JsonPath.read(asked, "$.suggestions[0].id");

		decide(suggestionId, "REJECT", "\"note\": \"이름만 같다\"", WRITER).andExpect(status().isOk())
			.andExpect(jsonPath("$.suggestion.status").value("REJECTED"))
			.andExpect(jsonPath("$.suggestion.decisionNote").value("이름만 같다"))
			.andExpect(jsonPath("$.suggestion.editionId").doesNotExist())
			.andExpect(jsonPath("$.relation").doesNotExist());

		assertThat(targets(id(packId, "운영지침", "G-01"), "2026-12-31")).isEmpty();
		ASKED.clear();
		suggest(packId, "지침적용", "2026-03-01").andExpect(status().isOk())
			.andExpect(jsonPath("$.acceptedCount").value(0))
			.andExpect(jsonPath("$.discardedExisting").value(1))
			.andExpect(jsonPath("$.suggestions", hasSize(1)))
			.andExpect(jsonPath("$.suggestions[0].status").value("REJECTED"));
	}

	@Test
	void 사업의_글이_지침을_가리켜도_관계의_방향은_관계_유형이_정한_대로다() throws Exception {
		String packId = pack("n6-reverse", text -> text);
		// 사업의 이름에 지침의 키가 들어 있다.
		upload(packId, "program", "2026-02-01",
				"사업코드,사업명,운영여부,연간목표인원,연계사업코드\nP-01,새벽 검진 사업,예,100,\nP-02,한낮 상담 사업,예,200,\nP-03,G-03 을 따르는 사업,예,10,\n");
		CHAT_REPLIES.add(pairs());
		// 둘째 물음: 읽은 개체가 사업이고 가리킨 개체가 지침이다.
		CHAT_REPLIES.add(pairs(pair(id(packId, "의료사업", "P-03"), id(packId, "운영지침", "G-03"), "G-03 을 따르는", "0.5")));

		suggest(packId, "지침적용", "2026-03-01").andExpect(status().isOk())
			.andExpect(jsonPath("$.acceptedCount").value(1))
			.andExpect(jsonPath("$.suggestions[0].from.entityId").value(id(packId, "운영지침", "G-03")))
			.andExpect(jsonPath("$.suggestions[0].to.entityId").value(id(packId, "의료사업", "P-03")))
			.andExpect(jsonPath("$.suggestions[0].evidence.entityId").value(id(packId, "의료사업", "P-03")))
			.andExpect(jsonPath("$.suggestions[0].evidence.attribute").value("사업명"));
	}

	@Test
	void 같은_유형끼리_잇는_관계는_한_번만_묻고_글을_가진_쪽이_출발이다() throws Exception {
		String packId = pack("n6-same", text -> text);
		// 사업의 이름에 다른 사업의 키가 들어 있다. 시험용 Pack 의 "사업연계"는 의료사업에서 의료사업으로 간다.
		upload(packId, "program", "2026-02-01",
				"사업코드,사업명,운영여부,연간목표인원,연계사업코드\nP-01,새벽 검진 사업,예,100,\nP-02,한낮 상담 사업,예,200,\nP-03,P-01 과 잇는 사업,예,10,\n");
		// 같은 답을 되풀이하는 모델: 두 번 물으면 같은 글에서 방향만 뒤집힌 제안이 하나 더 나올 것이다.
		CHAT_REPLIES.add(pairs(pair(id(packId, "의료사업", "P-03"), id(packId, "의료사업", "P-01"), "P-01 과 잇는", "0.5")));

		suggest(packId, "사업연계", "2026-03-01").andExpect(status().isOk())
			.andExpect(jsonPath("$.requestCount").value(1))
			.andExpect(jsonPath("$.acceptedCount").value(1))
			.andExpect(jsonPath("$.suggestions", hasSize(1)))
			.andExpect(jsonPath("$.suggestions[0].from.entityId").value(id(packId, "의료사업", "P-03")))
			.andExpect(jsonPath("$.suggestions[0].to.entityId").value(id(packId, "의료사업", "P-01")))
			.andExpect(jsonPath("$.suggestions[0].evidence.entityId").value(id(packId, "의료사업", "P-03")));

		// 모델에는 관계의 양 끝의 유형과, 읽는 쪽이 어느 쪽인지가 갔다.
		assertThat(ASKED).hasSize(1);
		String asked = JSON.readTree(JSON.readTree(ASKED.get(0)).path("messages").get(1).path("content").asString()).toString();
		assertThat(asked).contains("\"from\":\"의료사업\"").contains("\"to\":\"의료사업\"").contains("\"readersAre\":\"from\"");
	}

	@Test
	void 하위_유형의_개체도_관계의_끝으로_묻는다() throws Exception {
		String packId = pack("n6-sub", text -> text);
		// 시험용 Pack 의 "사업참여"는 협력기관에서 의료사업으로 간다. 보건기관은 협력기관의 하위 유형이다.
		upload(packId, "partner-health", "2026-01-01",
				"기관코드,기관명,협약일,분담률,참여사업코드,연락팀코드\nH-01,새벽 검진 사업을 돕는 지소,2025.4.1,0.5,P-02,T-01\n");
		CHAT_REPLIES.add(pairs(pair(id(packId, "보건기관", "H-01"), id(packId, "의료사업", "P-01"), "새벽 검진 사업을 돕는", "0.7"),
				// 이미 그 관계로 이어진 쌍 (그 기관은 P-02 에 참여한다).
				pair(id(packId, "보건기관", "H-01"), id(packId, "의료사업", "P-02"), "새벽 검진 사업", "0.7")));
		CHAT_REPLIES.add(pairs());

		suggest(packId, "사업참여", "2026-03-01").andExpect(status().isOk())
			.andExpect(jsonPath("$.acceptedCount").value(1))
			.andExpect(jsonPath("$.suggestions[0].from.entityId").value(id(packId, "보건기관", "H-01")))
			.andExpect(jsonPath("$.suggestions[0].from.entityType").value("보건기관"))
			.andExpect(jsonPath("$.suggestions[0].to.entityId").value(id(packId, "의료사업", "P-01")));
	}

	@Test
	void 양_끝의_유형이_일부만_겹쳐도_같은_글에서_방향만_뒤집힌_제안은_나오지_않는다() throws Exception {
		// 지어낸 관계 유형: 협력기관에서 보건기관으로 간다. 보건기관은 협력기관의 하위 유형이라 두 갈래에서 모두 읽힌다.
		String packId = pack("n6-part", text -> text.replace("# 연락 창구일 뿐이다.",
				"ex:기관연계 a owl:ObjectProperty ;\n    rdfs:label \"기관 연계\" ;\n    rdfs:domain ex:협력기관 ;\n"
						+ "    rdfs:range  ex:보건기관 ;\n    tabnit:impactDirection tabnit:None .\n\n# 연락 창구일 뿐이다."));
		upload(packId, "partner-health", "2026-01-01", "기관코드,기관명,협약일,분담률,참여사업코드,연락팀코드\n"
				+ "H-01,H-02 를 돕는 지소,2025.4.1,0.5,P-01,T-01\nH-02,한낮 지소,2025.4.1,0.5,P-02,T-01\n");
		// 같은 답을 되풀이하는 모델: 둘째 갈래에서도 H-01 의 글이 H-02 를 가리킨다고 답한다.
		String same = pairs(pair(id(packId, "보건기관", "H-01"), id(packId, "보건기관", "H-02"), "H-02 를 돕는", "0.6"));
		CHAT_REPLIES.add(same);
		CHAT_REPLIES.add(same);

		suggest(packId, "기관연계", "2026-03-01").andExpect(status().isOk())
			.andExpect(jsonPath("$.requestCount").value(2))
			.andExpect(jsonPath("$.acceptedCount").value(1))
			.andExpect(jsonPath("$.discardedExisting").value(1))
			.andExpect(jsonPath("$.suggestions", hasSize(1)))
			.andExpect(jsonPath("$.suggestions[0].from.entityId").value(id(packId, "보건기관", "H-01")))
			.andExpect(jsonPath("$.suggestions[0].to.entityId").value(id(packId, "보건기관", "H-02")));
	}

	@Test
	void 적용일에_이미_이어진_쌍의_확인은_받지_않고_앞에_0_이_붙은_식별자도_같은_제안이다() throws Exception {
		String packId = pack("n6-already", text -> text);
		CHAT_REPLIES.add(pairs(pair(id(packId, "운영지침", "G-01"), id(packId, "의료사업", "P-01"), "새벽 검진 사업의 운영", "0.9")));
		CHAT_REPLIES.add(pairs());
		String asked = suggest(packId, "지침적용", "2026-03-01").andExpect(status().isOk())
			.andExpect(jsonPath("$.acceptedCount").value(1))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		String suggestionId = JSON.readTree(asked).path("suggestions").get(0).path("id").asString();
		// 제안한 뒤에 그 관계가 다른 길 (파일의 판)로 들어왔다.
		upload(packId, "guideline-program", "2026-04-01", "지침번호,사업코드\nG-01,P-01\n");
		List<String> before = targets(id(packId, "운영지침", "G-01"), "2026-05-01");
		assertThat(before).hasSize(1);

		// 있던 관계를 끝내고 다시 넣지 않는다: 받지 않고, 제안은 대기로 남는다.
		decide(suggestionId, "CONFIRM", "\"effectiveDate\": \"2026-05-01\"", WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("RELATION_SUGGESTION_ALREADY_RELATED"));
		assertThat(targets(id(packId, "운영지침", "G-01"), "2026-05-01")).isEqualTo(before);
		assertThat(targets(id(packId, "운영지침", "G-01"), "2026-12-31")).isEqualTo(before);

		// 앞에 0 이 붙은 식별자도 같은 제안이다 (같은 잠금, 같은 줄).
		decide("0" + suggestionId, "REJECT", null, WRITER).andExpect(status().isOk())
			.andExpect(jsonPath("$.suggestion.id").value(suggestionId))
			.andExpect(jsonPath("$.suggestion.status").value("REJECTED"));
		decide(suggestionId, "CONFIRM", null, WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("RELATION_SUGGESTION_DECIDED"));
	}

	@Test
	void 한쪽_끝의_개체가_한도를_넘으면_청을_받지_않고_모델을_부르지_않는다() throws Exception {
		String packId = pack("n6-many", text -> text);
		StringBuilder programs = new StringBuilder("사업코드,사업명,운영여부,연간목표인원,연계사업코드\n");
		for (int i = 0; i <= RelationSuggestionLimits.DEFAULT_MAX_ENTITIES_PER_END; i++) {
			programs.append("M-").append(i).append(",지어낸 사업 ").append(i).append(",예,10,\n");
		}
		upload(packId, "program", "2026-02-01", programs.toString());

		suggest(packId, "지침적용", "2026-03-01").andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("RELATION_SUGGESTION_INPUT_TOO_LARGE"));

		assertThat(ASKED).isEmpty();
	}

	// ── 모델이 답하지 않을 때, 가릴 속성 ──────────────────────────────────

	@Test
	void 모델이_답하지_않거나_읽을_수_없는_답을_주면_아무것도_저장하지_않는다() throws Exception {
		String packId = pack("n6-down", text -> text);
		chatStatus = 500;
		suggest(packId, "지침적용", "2026-03-01").andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_UNAVAILABLE"));

		chatStatus = 200;
		// 첫 답은 읽을 수 있고 둘째 답은 읽을 수 없다: 한 묶음이라도 읽지 못하면 아무것도 넣지 않는다.
		CHAT_REPLIES.add(pairs(pair(id(packId, "운영지침", "G-01"), id(packId, "의료사업", "P-01"), "새벽 검진 사업", "0.6")));
		CHAT_REPLIES.add("모델의 말");
		ASKED.clear();
		suggest(packId, "지침적용", "2026-03-01").andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_UNAVAILABLE"));

		this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId).with(READER)).andExpect(status().isOk())
			.andExpect(jsonPath("$.suggestions", hasSize(0)));
	}

	@Test
	void 가릴_속성의_값은_모델에_보내지_않는다() throws Exception {
		// 지침의 제목을 가릴 속성으로 적은 Pack. 가릴 속성은 표시 이름으로 쓸 수 없어, 그 유형의 표시 이름의 줄을 뺀다.
		String label = "rdfs:label \"지침 제목\" ;";
		String displayName = " ;\n    tabnit:displayNameProperty ex:지침제목 .";
		assertThat(java.nio.file.Files.readString(PackCopies.SOURCE.resolve("ontology.ttl"))).contains(label).contains(displayName);
		String packId = pack("n6-masked",
				text -> text.replace(displayName, " .").replace(label, label + "\n    tabnit:sensitive true ;"));
		CHAT_REPLIES.add(pairs());

		suggest(packId, "지침적용", "2026-03-01").andExpect(status().isOk()).andExpect(jsonPath("$.acceptedCount").value(0));

		// 지침의 글은 가지 않았다 (읽을 글이 없어 그 물음은 하지 않는다). 사업의 글은 갔다.
		assertThat(ASKED).isNotEmpty();
		assertThat(String.join("\n", ASKED)).doesNotContain("운영 지침").doesNotContain("따로 가는").contains("새벽 검진 사업");
	}

	@Test
	void 제안한_뒤에_가릴_속성이_된_글의_근거는_가린_값_보기_권한이_없는_요청에_주지_않는다() throws Exception {
		// 지침의 제목이 표시 이름이 아닌 Pack (가릴 속성은 표시 이름으로 쓸 수 없다). 처음에는 가릴 속성이 아니다.
		String label = "rdfs:label \"지침 제목\" ;";
		String displayName = " ;\n    tabnit:displayNameProperty ex:지침제목 .";
		String packId = pack("n6-later", text -> text.replace(displayName, " ."));
		CHAT_REPLIES.add(pairs(pair(id(packId, "운영지침", "G-01"), id(packId, "의료사업", "P-01"), "새벽 검진 사업의 운영", "0.9")));
		CHAT_REPLIES.add(pairs());
		suggest(packId, "지침적용", "2026-03-01").andExpect(status().isOk()).andExpect(jsonPath("$.acceptedCount").value(1));

		// Pack 을 고쳐 그 속성을 가릴 속성으로 적는다.
		PackCopies.load(this.dataSource, this.temp, packId,
				text -> text.replace(displayName, " .").replace(label, label + "\n    tabnit:sensitive true ;"));

		RequestPostProcessor token = user("token:n6-plain")
			.authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("PERMISSION_READ"));
		long mark = this.audit.lastId();
		this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId).with(token)).andExpect(status().isOk())
			.andExpect(jsonPath("$.suggestions", hasSize(1)))
			.andExpect(jsonPath("$.suggestions[0].evidence.masked").value(true))
			.andExpect(jsonPath("$.suggestions[0].evidence.text").doesNotExist())
			.andExpect(jsonPath("$.suggestions[0].evidence.attribute").value("지침제목"))
			.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
				.string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("새벽 검진 사업의 운영"))));
		// 가려서 준 것이 감사 기록에 남는다.
		assertThat(this.audit.after(mark).stream().filter(row -> "listRelationSuggestions".equals(row.action())).toList().get(1).detail())
			.contains("masked=true");
		// 사람 (역할은 가린 값 보기를 갖는다)에게는 그대로 나온다.
		this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId).with(READER)).andExpect(status().isOk())
			.andExpect(jsonPath("$.suggestions[0].evidence.masked").value(false))
			.andExpect(jsonPath("$.suggestions[0].evidence.text").value("새벽 검진 사업의 운영"));
	}

	// ── 틀린 청 ────────────────────────────────────────────────────

	@Test
	void 틀린_청은_무엇이_틀렸는지_알리고_모델을_부르지_않는다() throws Exception {
		String packId = pack("n6-bad", text -> text);

		post("/api/v1/relation-suggestions", "{ \"relationType\": \"지침적용\" }", WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_PACK_ID"));
		post("/api/v1/relation-suggestions", "{ \"packId\": \"" + packId + "\" }", WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_RELATION_TYPE"));
		suggest("n6-no-such-pack", "지침적용", "2026-03-01").andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PACK_NOT_FOUND"));
		suggest(packId, "없는관계", "2026-03-01").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("UNKNOWN_RELATION_TYPE"));
		post("/api/v1/relation-suggestions", "{ \"packId\": \"" + packId + "\", \"relationType\": \"지침적용\", \"asOf\": \"어제\" }", WRITER)
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_AS_OF"));
		assertThat(ASKED).isEmpty();

		// 정하는 청.
		post("/api/v1/relation-suggestion-decisions", "{ \"decision\": \"CONFIRM\" }", WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_SUGGESTION_ID"));
		decide("999999999", "CONFIRM", null, WRITER).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("RELATION_SUGGESTION_NOT_FOUND"));
		decide("제안", "CONFIRM", null, WRITER).andExpect(status().isNotFound());
		CHAT_REPLIES.add(pairs(pair(id(packId, "운영지침", "G-01"), id(packId, "의료사업", "P-01"), "새벽 검진 사업", "0.6")));
		CHAT_REPLIES.add(pairs());
		String asked = suggest(packId, "지침적용", "2026-03-01").andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		String suggestionId = JsonPath.read(asked, "$.suggestions[0].id");
		decide(suggestionId, "나중에", null, WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_DECISION"));
		decide(suggestionId, "REJECT", "\"note\": \"" + "가".repeat(1001) + "\"", WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_NOTE"));
		// 받지 못한 확인 (틀린 적용일)은 제안을 그대로 둔다.
		decide(suggestionId, "CONFIRM", "\"effectiveDate\": \"어제\"", WRITER).andExpect(status().isBadRequest());
		this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId).param("status", "PENDING").with(READER))
			.andExpect(status().isOk()).andExpect(jsonPath("$.suggestions", hasSize(1)));
	}

	@Test
	void 청하고_정하는_것은_판_올리기_권한이_있어야_한다() throws Exception {
		String packId = pack("n6-roles", text -> text);

		post("/api/v1/relation-suggestions", "{ \"packId\": \"" + packId + "\", \"relationType\": \"지침적용\" }", READER)
			.andExpect(status().isForbidden());
		post("/api/v1/relation-suggestion-decisions", "{ \"suggestionId\": \"1\", \"decision\": \"REJECT\" }", READER)
			.andExpect(status().isForbidden());
		this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId)).andExpect(status().isUnauthorized());
		assertThat(ASKED).isEmpty();
	}

	// ── 붙여 넣은 글 (셋째 바탕) ──────────────────────────────────────

	@Test
	void 붙여_넣은_글에서_청하면_구절에_양_끝이_모두_든_것만_제안이_되고_글은_남지_않는다() throws Exception {
		String packId = pack("n6-text", text -> text);
		String pasted = "모임에서 정한 것 7741. G-03 은 한낮 상담 사업에도 건다. G-01 은 그대로 둔다.";
		CHAT_REPLIES.add(pairs(textPair(id(packId, "운영지침", "G-03"), id(packId, "의료사업", "P-02"), "G-03 은 한낮 상담 사업에도 건다", "0.7"),
				// 구절에 도착의 이름이 없다.
				textPair(id(packId, "운영지침", "G-01"), id(packId, "의료사업", "P-01"), "G-01 은 그대로 둔다", "0.7"),
				// 출발과 도착이 뒤바뀌었다.
				textPair(id(packId, "의료사업", "P-02"), id(packId, "운영지침", "G-03"), "G-03 은 한낮 상담 사업에도 건다", "0.7")));
		long mark = this.audit.lastId();

		String asked = suggestFromText(packId, "지침적용", "2026-03-01", pasted).andExpect(status().isOk())
			.andExpect(jsonPath("$.requestCount").value(1))
			.andExpect(jsonPath("$.acceptedCount").value(1))
			.andExpect(jsonPath("$.discardedMissingEvidence").value(1))
			.andExpect(jsonPath("$.discardedUnknownEntity").value(1))
			.andExpect(jsonPath("$.suggestions", hasSize(1)))
			.andExpect(jsonPath("$.suggestions[0].status").value("PENDING"))
			.andExpect(jsonPath("$.suggestions[0].from.entityId").value(id(packId, "운영지침", "G-03")))
			.andExpect(jsonPath("$.suggestions[0].to.entityId").value(id(packId, "의료사업", "P-02")))
			.andExpect(jsonPath("$.suggestions[0].evidence.basis").value("PASTED_TEXT"))
			.andExpect(jsonPath("$.suggestions[0].evidence.entityId").doesNotExist())
			.andExpect(jsonPath("$.suggestions[0].evidence.attribute").doesNotExist())
			.andExpect(jsonPath("$.suggestions[0].evidence.text").value("G-03 은 한낮 상담 사업에도 건다"))
			.andExpect(jsonPath("$.suggestions[0].evidence.masked").value(false))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		String suggestionId = JsonPath.read(asked, "$.suggestions[0].id");

		// 모델에는 한 번, 그 글과 양 끝의 개체의 이름이 갔다. 개체의 글 (속성의 값)을 읽을 글로 보내지 않는다.
		assertThat(ASKED).hasSize(1);
		assertThat(ASKED.get(0)).contains("모임에서 정한 것 7741").contains("한낮 상담 사업").contains("G-03").doesNotContain("readers");
		// 글은 남지 않는다: 감사 기록에는 바탕과 모델의 이름과 수만, 저장소에는 근거의 구절만 있다.
		AuditRecord done = this.audit.after(mark).stream().filter(row -> "suggestRelations".equals(row.action())).toList().get(1);
		assertThat(done.detail()).isEqualTo("basis=PASTED_TEXT; model=made-up-chat; requests=1; accepted=1; discarded=2");
		assertThat(this.audit.after(mark)).noneMatch(row -> (row.target() + row.detail()).contains("7741"));
		assertThat(new org.springframework.jdbc.core.JdbcTemplate(this.dataSource).queryForObject(
				"select count(*) from relation_suggestion s where s.pack_id = ? and row_to_json(s)::text like '%7741%'", Integer.class,
				packId)).isZero();
		// 제안은 관계가 아니다.
		assertThat(targets(id(packId, "운영지침", "G-03"), "2026-12-31")).isEmpty();

		// 같은 글로 다시 청해도 쌓이지 않는다.
		suggestFromText(packId, "지침적용", "2026-03-01", pasted).andExpect(status().isOk())
			.andExpect(jsonPath("$.acceptedCount").value(0))
			.andExpect(jsonPath("$.discardedExisting").value(1))
			.andExpect(jsonPath("$.suggestions", hasSize(1)));

		// 확인하면 지금의 길 (관계의 등록)로 엔진에 넘어간다.
		decide(suggestionId, "CONFIRM", "\"effectiveDate\": \"2026-05-01\"", OTHER_WRITER).andExpect(status().isOk())
			.andExpect(jsonPath("$.suggestion.status").value("CONFIRMED"))
			.andExpect(jsonPath("$.suggestion.evidence.basis").value("PASTED_TEXT"))
			.andExpect(jsonPath("$.relation.basis.inputSourceId").value(DIRECT_SOURCE));
		assertThat(targets(id(packId, "운영지침", "G-03"), "2026-05-01")).containsExactly(id(packId, "의료사업", "P-02") + " ← " + DIRECT_SOURCE);
	}

	@Test
	void 붙여_넣은_글의_제안도_물리치면_관계가_되지_않고_같은_글로_다시_청해도_되살아나지_않는다() throws Exception {
		String packId = pack("n6-text-reject", text -> text);
		String pasted = "G-03 은 한낮 상담 사업에도 건다.";
		CHAT_REPLIES.add(pairs(textPair(id(packId, "운영지침", "G-03"), id(packId, "의료사업", "P-02"), "G-03 은 한낮 상담 사업에도 건다", "0.7")));
		String asked = suggestFromText(packId, "지침적용", "2026-03-01", pasted).andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		String suggestionId = JsonPath.read(asked, "$.suggestions[0].id");

		decide(suggestionId, "REJECT", "\"note\": \"모임에서 정하지 않았다\"", WRITER).andExpect(status().isOk())
			.andExpect(jsonPath("$.suggestion.status").value("REJECTED"))
			.andExpect(jsonPath("$.suggestion.evidence.basis").value("PASTED_TEXT"))
			.andExpect(jsonPath("$.suggestion.editionId").doesNotExist())
			.andExpect(jsonPath("$.relation").doesNotExist());

		assertThat(targets(id(packId, "운영지침", "G-03"), "2026-12-31")).isEmpty();
		// 붙여 넣은 글로도, 개체의 글로도 그 쌍은 다시 제안되지 않는다.
		suggestFromText(packId, "지침적용", "2026-03-01", pasted).andExpect(status().isOk())
			.andExpect(jsonPath("$.acceptedCount").value(0))
			.andExpect(jsonPath("$.discardedExisting").value(1))
			.andExpect(jsonPath("$.suggestions", hasSize(1)))
			.andExpect(jsonPath("$.suggestions[0].status").value("REJECTED"));
	}

	@Test
	void 개체의_글에서_찾은_제안의_근거의_바탕은_개체의_글이다() throws Exception {
		String packId = pack("n6-basis", text -> text);
		CHAT_REPLIES.add(pairs(pair(id(packId, "운영지침", "G-01"), id(packId, "의료사업", "P-01"), "새벽 검진 사업", "0.6")));
		CHAT_REPLIES.add(pairs());

		suggest(packId, "지침적용", "2026-03-01").andExpect(status().isOk())
			.andExpect(jsonPath("$.suggestions[0].evidence.basis").value("ENTITY_TEXT"))
			.andExpect(jsonPath("$.suggestions[0].evidence.attribute").value("지침제목"));
	}

	@Test
	void 붙여_넣은_글이_틀렸으면_모델을_부르지_않고_모델이_답하지_않으면_아무것도_저장하지_않는다() throws Exception {
		String packId = pack("n6-text-bad", text -> text);

		// 빈 글, 빈칸뿐인 글, 글자가 아닌 것, 적어 보낸 null, 짝이 없는 대행 글자 (반으로 잘린 글자), 한도를 넘는 글.
		for (String given : List.of("\"\"", "\"  \\n \"", "7", "[\"글\"]", "null", "\"G-03 은 \\ud83d 건다\"",
				"\"" + "가".repeat(20001) + "\"")) {
			post("/api/v1/relation-suggestions",
					"{ \"packId\": \"" + packId + "\", \"relationType\": \"지침적용\", \"asOf\": \"2026-03-01\", \"text\": " + given + " }",
					WRITER).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_TEXT"))
				.andExpect(jsonPath("$.field").value("text"));
		}
		assertThat(ASKED).isEmpty();
		// 한도의 끝 (20,000자)은 받는다.
		suggestFromText(packId, "지침적용", "2026-03-01", "가".repeat(20000)).andExpect(status().isOk())
			.andExpect(jsonPath("$.requestCount").value(1));

		CHAT_REPLIES.add("모델의 말");
		suggestFromText(packId, "지침적용", "2026-03-01", "G-03 은 한낮 상담 사업에도 건다").andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_UNAVAILABLE"));
		chatStatus = 500;
		suggestFromText(packId, "지침적용", "2026-03-01", "G-03 은 한낮 상담 사업에도 건다").andExpect(status().isBadGateway());
		this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId).with(READER)).andExpect(status().isOk())
			.andExpect(jsonPath("$.suggestions", hasSize(0)));
	}

	// ── 미진한 것의 정리 (AD-631): 멈춘 확인의 마무리, 나눠 주기, 겹친 청, 거꾸로의 쌍 ───────────────

	@Test
	void 직접_등록으로_이미_이어진_쌍을_확인하면_다시_등록하지_않고_그_판으로_제안을_닫는다() throws Exception {
		String packId = pack("n6-resume", text -> text);
		CHAT_REPLIES.add(pairs(pair(id(packId, "운영지침", "G-01"), id(packId, "의료사업", "P-01"), "새벽 검진 사업의 운영", "0.9")));
		CHAT_REPLIES.add(pairs());
		String asked = suggest(packId, "지침적용", "2026-03-01").andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		String suggestionId = JsonPath.read(asked, "$.suggestions[0].id");
		// 확인이 관계를 등록한 뒤 제안을 적기 전에 멈춘 것과 같은 상태: 그 관계가 직접 등록의 판으로 이미 있고 제안은 대기다.
		String registered = post("/api/v1/relations", "{ \"packId\": \"" + packId + "\", \"relationType\": \"지침적용\","
				+ " \"from\": { \"entityType\": \"운영지침\", \"key\": \"G-01\" }, \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-01\" },"
				+ " \"effectiveDate\": \"2026-05-01\" }", WRITER).andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		String editionId = JsonPath.read(registered, "$.relation.editionId");
		List<String> before = targets(id(packId, "운영지침", "G-01"), "2026-12-31");
		assertThat(before).hasSize(1);

		decide(suggestionId, "CONFIRM", "\"effectiveDate\": \"2026-06-01\"", OTHER_WRITER).andExpect(status().isOk())
			.andExpect(jsonPath("$.suggestion.status").value("CONFIRMED"))
			.andExpect(jsonPath("$.suggestion.decidedBy").value("n6-other"))
			.andExpect(jsonPath("$.suggestion.editionId").value(editionId))
			.andExpect(jsonPath("$.alreadyRegistered").value(true))
			.andExpect(jsonPath("$.relation").doesNotExist())
			.andExpect(jsonPath("$.processingNotStarted").value(false));

		// 관계를 끝내고 다시 넣지 않았다: 있던 것 그대로다.
		assertThat(targets(id(packId, "운영지침", "G-01"), "2026-12-31")).isEqualTo(before);
		decide(suggestionId, "REJECT", null, WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("RELATION_SUGGESTION_DECIDED"));
	}

	@Test
	void 제안의_목록은_넣은_차례대로_나눠_주고_전체_수를_함께_준다() throws Exception {
		String packId = pack("n6-pages", text -> text);
		CHAT_REPLIES.add(pairs(textPair(id(packId, "운영지침", "G-01"), id(packId, "의료사업", "P-01"), "G-01 은 P-01 에 건다", "0.7"),
				textPair(id(packId, "운영지침", "G-02"), id(packId, "의료사업", "P-01"), "G-02 는 P-01 에 건다", "0.7"),
				textPair(id(packId, "운영지침", "G-03"), id(packId, "의료사업", "P-02"), "G-03 은 P-02 에 건다", "0.7")));

		// 청한 답은 전체 수와 첫 쪽을 준다.
		String asked = suggestFromText(packId, "지침적용", "2026-03-01", "G-01 은 P-01 에 건다. G-02 는 P-01 에 건다. G-03 은 P-02 에 건다.")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.acceptedCount").value(3))
			.andExpect(jsonPath("$.total").value(3))
			.andExpect(jsonPath("$.offset").value(0))
			.andExpect(jsonPath("$.limit").value(50))
			.andExpect(jsonPath("$.suggestions", hasSize(3)))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		List<String> ids = JsonPath.read(asked, "$.suggestions[*].id");
		decide(ids.get(0), "REJECT", null, WRITER).andExpect(status().isOk());

		this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId).param("limit", "2").with(READER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(3))
			.andExpect(jsonPath("$.offset").value(0))
			.andExpect(jsonPath("$.limit").value(2))
			.andExpect(jsonPath("$.suggestions[*].id").value(org.hamcrest.Matchers.contains(ids.get(0), ids.get(1))));
		this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId).param("limit", "2").param("offset", "2").with(READER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(3))
			.andExpect(jsonPath("$.suggestions[*].id").value(org.hamcrest.Matchers.contains(ids.get(2))));
		// 끝을 넘은 자리는 빈 목록이고 전체 수는 그대로다. 상태로 거르면 전체 수는 거른 뒤의 수다.
		this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId).param("offset", "9").with(READER))
			.andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3)).andExpect(jsonPath("$.suggestions", hasSize(0)));
		this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId).param("status", "PENDING").param("limit", "1")
			.with(READER))
			.andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2))
			.andExpect(jsonPath("$.suggestions[*].id").value(org.hamcrest.Matchers.contains(ids.get(1))));
		// 틀린 값은 다른 목록과 같이 알린다.
		this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId).param("limit", "0").with(READER))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_LIMIT"));
		this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId).param("offset", "-1").with(READER))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_OFFSET"));
	}

	@Test
	void 같은_Pack_에_청이_도는_동안의_청은_받지_않고_끝나면_다시_받는다() throws Exception {
		String packId = pack("n6-busy", text -> text);
		String other = pack("n6-busy-other", text -> text);
		java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
		hold = release;
		java.util.concurrent.ExecutorService runner = java.util.concurrent.Executors.newSingleThreadExecutor();
		try {
			java.util.concurrent.Future<Integer> first = runner
				.submit(() -> suggest(packId, "지침적용", "2026-03-01").andReturn().getResponse().getStatus());
			// 첫 청이 모델을 부르고 기다리는 동안이다.
			for (int i = 0; i < 200 && ASKED.isEmpty(); i++) {
				Thread.sleep(50);
			}
			assertThat(ASKED).hasSize(1);

			suggest(packId, "지침적용", "2026-03-01").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("RELATION_SUGGESTION_IN_PROGRESS"));
			suggestFromText(packId, "지침적용", "2026-03-01", "G-01 은 P-01 에 건다").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("RELATION_SUGGESTION_IN_PROGRESS"));
			// 거부한 청은 모델을 부르지 않았다. 보는 것과 다른 Pack 의 청은 막지 않는다.
			assertThat(ASKED).hasSize(1);
			this.mvc.perform(get("/api/v1/relation-suggestions").param("packId", packId).with(READER)).andExpect(status().isOk());
			hold = null;
			suggest(other, "지침적용", "2026-03-01").andExpect(status().isOk());

			release.countDown();
			assertThat(first.get(30, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(200);
			// 끝나면 다시 받는다. 실패로 끝난 청도 자리를 내놓는다.
			suggest(packId, "지침적용", "2026-03-01").andExpect(status().isOk());
			chatStatus = 500;
			suggest(packId, "지침적용", "2026-03-01").andExpect(status().isBadGateway());
			chatStatus = 200;
			suggest(packId, "지침적용", "2026-03-01").andExpect(status().isOk());
		}
		finally {
			release.countDown();
			runner.shutdownNow();
		}
	}

	@Test
	void 같은_유형끼리_잇는_관계에서_이미_이어진_쌍의_거꾸로는_개체의_글에서도_제안이_되지_않는다() throws Exception {
		String packId = pack("n6-reversed-pair", text -> text);
		// P-03 은 자료에서 이미 P-01 로 이어져 있다 (연계사업코드). P-01 의 이름은 P-03 을 가리킨다.
		upload(packId, "program", "2026-02-01", "사업코드,사업명,운영여부,연간목표인원,연계사업코드\nP-01,P-03 을 잇는 새벽 사업,예,100,\n"
				+ "P-02,한낮 상담 사업,예,200,\nP-03,저녁 방문 사업,예,10,P-01\n");
		CHAT_REPLIES.add(pairs(pair(id(packId, "의료사업", "P-01"), id(packId, "의료사업", "P-03"), "P-03 을 잇는", "0.5"),
				// 거꾸로가 없는 쌍은 받는다.
				pair(id(packId, "의료사업", "P-01"), id(packId, "의료사업", "P-02"), "P-03 을 잇는 새벽 사업", "0.5")));

		suggest(packId, "사업연계", "2026-03-01").andExpect(status().isOk())
			.andExpect(jsonPath("$.acceptedCount").value(0))
			.andExpect(jsonPath("$.discardedExisting").value(1))
			.andExpect(jsonPath("$.discardedMissingEvidence").value(1))
			.andExpect(jsonPath("$.suggestions", hasSize(0)));
	}

	@Test
	void 방향이_틀려_물리친_쌍의_거꾸로는_다시_제안될_수_있다() throws Exception {
		String packId = pack("n6-rejected-reverse", text -> text);
		// 사업의 이름이 서로를 가리킨다. "사업연계"는 의료사업에서 의료사업으로 간다.
		upload(packId, "program", "2026-02-01", "사업코드,사업명,운영여부,연간목표인원,연계사업코드\nP-01,P-03 과 잇는 새벽 사업,예,100,\n"
				+ "P-02,한낮 상담 사업,예,200,\nP-03,P-01 과 잇는 저녁 사업,예,10,\n");

		// 개체의 글: P-03 → P-01 이 제안됐고, 방향이 틀려 물리쳤다.
		CHAT_REPLIES.add(pairs(pair(id(packId, "의료사업", "P-03"), id(packId, "의료사업", "P-01"), "P-01 과 잇는", "0.5")));
		String first = suggest(packId, "사업연계", "2026-03-01").andExpect(status().isOk())
			.andExpect(jsonPath("$.acceptedCount").value(1))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		decide(JsonPath.read(first, "$.suggestions[0].id"), "REJECT", "\"note\": \"방향이 거꾸로다\"", WRITER).andExpect(status().isOk());
		// 다시 청하면 맞는 방향 (P-01 → P-03)은 제안이 된다. 물리친 그 방향은 여전히 다시 제안되지 않는다.
		CHAT_REPLIES.clear();
		ASKED.clear();
		CHAT_REPLIES.add(pairs(pair(id(packId, "의료사업", "P-01"), id(packId, "의료사업", "P-03"), "P-03 과 잇는", "0.5"),
				pair(id(packId, "의료사업", "P-03"), id(packId, "의료사업", "P-01"), "P-01 과 잇는", "0.5")));
		suggest(packId, "사업연계", "2026-03-01").andExpect(status().isOk())
			.andExpect(jsonPath("$.acceptedCount").value(1))
			.andExpect(jsonPath("$.discardedExisting").value(1))
			.andExpect(jsonPath("$.suggestions[1].from.entityId").value(id(packId, "의료사업", "P-01")))
			.andExpect(jsonPath("$.suggestions[1].to.entityId").value(id(packId, "의료사업", "P-03")))
			.andExpect(jsonPath("$.suggestions[1].status").value("PENDING"));
		// 대기인 제안 (P-01 → P-03)의 거꾸로는 막는다: 위에서 물리친 것과 같은 쌍이라 어차피 다시 들어오지 않는다.

		// 붙여 넣은 글: P-02 → P-01 을 물리친 뒤, 맞는 방향 (P-01 → P-02)은 제안이 된다.
		CHAT_REPLIES.clear();
		CHAT_REPLIES.add(pairs(textPair(id(packId, "의료사업", "P-02"), id(packId, "의료사업", "P-01"), "P-02 는 P-01 로 잇는다", "0.5")));
		String pasted = suggestFromText(packId, "사업연계", "2026-03-01", "P-02 는 P-01 로 잇는다.").andExpect(status().isOk())
			.andExpect(jsonPath("$.acceptedCount").value(1))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		decide(JsonPath.read(pasted, "$.suggestions[2].id"), "REJECT", null, WRITER).andExpect(status().isOk());
		CHAT_REPLIES.clear();
		CHAT_REPLIES.add(pairs(textPair(id(packId, "의료사업", "P-01"), id(packId, "의료사업", "P-02"), "P-02 는 P-01 로 잇는다", "0.5")));
		suggestFromText(packId, "사업연계", "2026-03-01", "P-02 는 P-01 로 잇는다.").andExpect(status().isOk())
			.andExpect(jsonPath("$.acceptedCount").value(1))
			.andExpect(jsonPath("$.suggestions[3].from.entityId").value(id(packId, "의료사업", "P-01")))
			.andExpect(jsonPath("$.suggestions[3].to.entityId").value(id(packId, "의료사업", "P-02")));
	}

	// ── 도우미 ─────────────────────────────────────────────────────

	private ResultActions suggestFromText(String packId, String relationType, String asOf, String text) throws Exception {
		tools.jackson.databind.node.ObjectNode body = JSON.createObjectNode();
		body.put("packId", packId).put("relationType", relationType).put("asOf", asOf).put("text", text);
		return post("/api/v1/relation-suggestions", JSON.writeValueAsString(body), WRITER);
	}

	private static String textPair(String from, String to, String evidence, String confidence) {
		return "{\"from\":\"" + from + "\",\"to\":\"" + to + "\",\"evidence\":\"" + evidence + "\",\"confidence\":" + confidence + "}";
	}

	/** 시험용 Pack 의 사본을 적재하고 사업과 지침의 판을 넣는다. */
	private String pack(String packId, java.util.function.UnaryOperator<String> change) throws Exception {
		PackCopies.load(this.dataSource, this.temp, packId, change);
		upload(packId, "program", "2026-01-01", PROGRAMS);
		upload(packId, "guideline", "2026-01-01", GUIDELINES);
		return packId;
	}

	private void upload(String packId, String inputSourceId, String effectiveDate, String csv) throws Exception {
		this.mvc.perform(multipart("/api/v1/editions")
			.file(new MockMultipartFile("file", "자료.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)))
			.param("packId", packId).param("inputSourceId", inputSourceId).param("effectiveDate", effectiveDate)
			.with(WRITER).with(csrf())).andExpect(status().isOk());
	}

	private ResultActions suggest(String packId, String relationType, String asOf) throws Exception {
		return post("/api/v1/relation-suggestions",
				"{ \"packId\": \"" + packId + "\", \"relationType\": \"" + relationType + "\", \"asOf\": \"" + asOf + "\" }", WRITER);
	}

	private ResultActions decide(String suggestionId, String decision, String more, RequestPostProcessor who) throws Exception {
		return post("/api/v1/relation-suggestion-decisions", "{ \"suggestionId\": \"" + suggestionId + "\", \"decision\": \"" + decision
				+ "\"" + (more == null ? "" : ", " + more) + " }", who);
	}

	private ResultActions post(String path, String body, RequestPostProcessor who) throws Exception {
		return this.mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
			.contentType(MediaType.APPLICATION_JSON).content(body).with(who).with(csrf()));
	}

	private static String id(String packId, String type, String key) {
		return packId + "|" + type + "|" + key;
	}

	private static String pairs(String... pairs) {
		return "{\"pairs\":[" + String.join(",", pairs) + "]}";
	}

	private static String pair(String reader, String named, String evidence, String confidence) {
		return "{\"reader\":\"" + reader + "\",\"named\":\"" + named + "\",\"evidence\":\"" + evidence + "\",\"confidence\":"
				+ confidence + "}";
	}

	/** 그 개체에서 나가는 "지침적용"의, 그 날 유효한 관계의 도착과 그것을 넣은 입력 자료. */
	private List<String> targets(String entityId, String asOf) {
		return new RelationQuery(this.dataSource).relationsAsOf(entityId, LocalDate.parse(asOf))
			.stream()
			.filter(relation -> relation.sourceEntityId().equals(entityId) && relation.relationType().equals("지침적용"))
			.sorted(java.util.Comparator.comparing(Relation::targetEntityId).thenComparing(Relation::id))
			.map(relation -> relation.targetEntityId() + " ← " + relation.provenance().inputSourceId())
			.toList();
	}
}
