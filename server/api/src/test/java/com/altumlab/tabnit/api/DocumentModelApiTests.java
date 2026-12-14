package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditFilter;
import com.altumlab.tabnit.common.AuditLog;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 카드 M-14 수용 기준 (문서 통합의 기능 6-8, D2 AD-608, AD-610): 모델 자리를 켠 서버가 설치 설정에 적은 주소를 OpenAI
 * 규격으로 부른다. 모델은 흉내 낸 서버다 (이 PC 안에서만 뜬다): 실제 모델을 부르지 않는다. 키는 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class DocumentModelApiTests {

	private static final RequestPostProcessor OPERATOR = user("model-operator").roles("SYSTEM_OPERATOR");

	/** 흉내 낸 모델 서버가 받은 요청: 경로, 접속 키의 머리, 본문. */
	private record Asked(String path, String authorization, String body) {
	}

	private static final List<Asked> ASKED = new CopyOnWriteArrayList<>();

	/** 임베딩의 주소가 줄 상태. */
	private static volatile int embeddingStatus = 200;

	/** 대화의 주소가 줄 상태와 답의 글 (모델의 답의 content). 차례로 하나씩 쓰고, 마지막 것은 되풀이한다. */
	private static volatile int chatStatus = 200;

	private static final List<String> CHAT_REPLIES = new CopyOnWriteArrayList<>();

	private static final tools.jackson.databind.ObjectMapper JSON = new tools.jackson.databind.ObjectMapper();

	private static final HttpServer MODEL = model();

	private static final Path ORIGINALS = originals();

	private static HttpServer model() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/", DocumentModelApiTests::answer);
			server.start();
			return server;
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static Path originals() {
		try {
			return Files.createTempDirectory("tabnit-model-originals");
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void answer(HttpExchange exchange) throws IOException {
		String path = exchange.getRequestURI().getPath();
		ASKED.add(new Asked(path, exchange.getRequestHeaders().getFirst("Authorization"),
				new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
		boolean chat = path.endsWith("/chat/completions");
		int status = chat ? chatStatus : embeddingStatus;
		long chats = ASKED.stream().filter(one -> one.path().endsWith("/chat/completions")).count();
		String content = CHAT_REPLIES.isEmpty() ? "모델의 답의 글 4417" : CHAT_REPLIES.get((int) Math.min(chats, CHAT_REPLIES.size()) - 1);
		tools.jackson.databind.node.ObjectNode reply = JSON.createObjectNode();
		reply.putArray("choices").addObject().putObject("message").put("content", content);
		byte[] body = (chat ? JSON.writeValueAsString(reply) : embeddings(ASKED.get(ASKED.size() - 1).body()))
			.getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(status, body.length);
		exchange.getResponseBody().write(body);
		exchange.close();
	}

	/**
	 * 흉내 낸 임베딩: 글마다 네 차원의 벡터를 준다. 글에 "검진", "교육", "점검"이 나온 횟수와 0.1 이다 (지어낸 규칙이다: 시험이
	 * 가까운 차례를 손으로 따질 수 있게 한다).
	 */
	private static String embeddings(String asked) {
		tools.jackson.databind.node.ObjectNode reply = JSON.createObjectNode();
		tools.jackson.databind.node.ArrayNode data = reply.putArray("data");
		int index = 0;
		for (tools.jackson.databind.JsonNode input : JSON.readTree(asked).path("input")) {
			tools.jackson.databind.node.ObjectNode one = data.addObject();
			one.put("index", index++);
			tools.jackson.databind.node.ArrayNode vector = one.putArray("embedding");
			// "영벡터"가 든 글에는 길이가 0 인 벡터를 준다 (틀린 모델을 흉내 낸다).
			boolean zero = input.asString().contains("영벡터");
			for (String word : List.of("검진", "교육", "점검")) {
				vector.add(zero ? 0 : input.asString().split(word, -1).length - 1);
			}
			vector.add(zero ? 0 : 0.1);
		}
		return JSON.writeValueAsString(reply);
	}

	@AfterAll
	static void stop() {
		MODEL.stop(0);
	}

	@DynamicPropertySource
	static void enable(DynamicPropertyRegistry registry) {
		registry.add("tabnit.documents.enabled", () -> "true");
		registry.add("tabnit.documents.volume-dir", ORIGINALS::toString);
		registry.add("tabnit.model.enabled", () -> "true");
		registry.add("tabnit.model.base-url", () -> "http://127.0.0.1:" + MODEL.getAddress().getPort() + "/v1");
		registry.add("tabnit.model.chat-model", () -> "made-up-chat");
		registry.add("tabnit.model.embedding-model", () -> "made-up-embedding");
		registry.add("tabnit.model.api-key", () -> "made-up-key-5523");
		// 조각 둘이 한 묶음에 들지 않게 한다: 여러 번 묻는 것을 본다.
		registry.add("tabnit.documents.suggestions.chunk-chars", () -> "40");
		registry.add("tabnit.documents.suggestions.max-chars", () -> "300");
	}

	@Autowired
	WebApplicationContext context;

	@Autowired
	AuditLog audit;

	@Autowired
	javax.sql.DataSource dataSource;

	@Autowired
	DocumentBindings bindings;

	@Autowired
	com.altumlab.tabnit.pack.PackDefinitions definitions;

	@Autowired
	EditionProcessing processing;

	@org.junit.jupiter.api.io.TempDir
	Path temp;

	private static final RequestPostProcessor WRITER = user("model-writer").roles("DATA_MANAGER");

	/** 시험용 Pack 의 사본을 문서 통합의 선언과 함께 적재하고 사업의 판을 넣는다. 절차서가 의료사업을 가리킨다. */
	private String pack(String packId, java.util.function.UnaryOperator<String> change) throws Exception {
		Path copy = PackCopies.copyInto(this.temp.resolve(String.valueOf(System.nanoTime())), packId, change);
		java.time.Instant at = java.time.Instant.parse("2026-07-01T00:00:00Z");
		new com.altumlab.tabnit.pack.PackLoader(this.dataSource).load(copy, at);
		assertThat(this.bindings.refresh(this.definitions.find(packId).orElseThrow(), copy, at)).isEmpty();
		this.processing.submit(packId, "program", "program-v1.csv", Files.readAllBytes(copy.resolve("data/program-v1.csv")),
				java.time.LocalDate.parse("2026-01-01"));
		return packId;
	}

	private void upload(String packId, String documentNo, String text) throws Exception {
		this.mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/v1/documents")
			.file(new org.springframework.mock.web.MockMultipartFile("file", documentNo + ".txt", "text/plain",
					text.getBytes(StandardCharsets.UTF_8)))
			.param("packId", packId).param("documentType", "절차서").param("documentNo", documentNo).param("title", "지어낸 절차서")
			.param("revisionNo", "1").param("validFrom", "2026-02-01").with(WRITER).with(csrf())).andExpect(status().isCreated());
	}

	private void upload(String packId, String documentNo, String validFrom, String text, boolean confirm) throws Exception {
		this.mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/v1/documents")
			.file(new org.springframework.mock.web.MockMultipartFile("file", documentNo + ".txt", "text/plain",
					text.getBytes(StandardCharsets.UTF_8)))
			.param("packId", packId).param("documentType", "절차서").param("documentNo", documentNo).param("title", "지어낸 절차서")
			.param("revisionNo", "1").param("validFrom", validFrom).with(WRITER).with(csrf())).andExpect(status().isCreated());
		if (confirm) {
			this.mvc.perform(post("/api/v1/document-revision-confirmations").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(java.util.Map.of("documentId", packId + "|절차서|" + documentNo, "revisionNo", "1")))
				.with(WRITER).with(csrf())).andExpect(status().isOk());
		}
	}

	private org.springframework.test.web.servlet.ResultActions embed(String packId, RequestPostProcessor who) throws Exception {
		return this.mvc.perform(post("/api/v1/document-embeddings").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content(JSON.writeValueAsString(java.util.Map.of("packId", packId))).with(who).with(csrf()));
	}

	private org.springframework.test.web.servlet.ResultActions semantic(String packId, String q, String asOf) throws Exception {
		return this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", q).param("asOf", asOf)
			.param("mode", "semantic").with(user("model-reader").roles("FIELD_OFFICER")));
	}

	@Test
	void 사람이_청하면_확정한_개정의_조각의_벡터를_만들고_뜻으로_찾으면_가까운_차례로_준다() throws Exception {
		String packId = pack("doc-model-embed", text -> text);
		// 흉내 낸 벡터: (검진의 수, 교육의 수, 점검의 수, 0.1). PR-01 (2,0,0), PR-02 의 조각 1 (0,1,0), 조각 2 (1,1,0). PR-03 은 초안이다.
		upload(packId, "PR-01", "2026-02-01", "검진 그리고 검진 이야기", true);
		upload(packId, "PR-02", "2026-02-01", "교육 이야기\n\n검진 과 교육 이야기", true);
		upload(packId, "PR-03", "2026-02-01", "검진 의 초안 6612", false);

		// 벡터를 만들기 전: 견줄 것이 없고, 견주지 못한 조각이 셋이다. 글자로 찾기는 그대로다.
		semantic(packId, "검진", "2026-03-01").andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("semantic"))
			.andExpect(jsonPath("$.total").value(0)).andExpect(jsonPath("$.notEmbeddedCount").value(3))
			.andExpect(jsonPath("$.hits.length()").value(0));
		this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", "검진").param("asOf", "2026-03-01")
			.with(WRITER)).andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("text")).andExpect(jsonPath("$.total").value(2))
			.andExpect(jsonPath("$.notEmbeddedCount").doesNotExist()).andExpect(jsonPath("$.hits[0].score").doesNotExist());

		ASKED.clear();
		embed(packId, WRITER).andExpect(status().isOk()).andExpect(jsonPath("$.modelName").value("made-up-embedding"))
			.andExpect(jsonPath("$.embeddedCount").value(3)).andExpect(jsonPath("$.remainingCount").value(0))
			.andExpect(jsonPath("$.dimensions").value(4));
		// 모델에는 확정한 개정의 조각 셋이 한 번에 갔다. 초안의 글은 가지 않았다.
		assertThat(ASKED).extracting(Asked::path).containsExactly("/v1/embeddings");
		assertThat(ASKED.get(0).body()).contains("검진 그리고 검진 이야기").contains("교육 이야기").doesNotContain("6612");
		// 다시 청하면 만들 것이 없고 모델을 부르지 않는다.
		ASKED.clear();
		embed(packId, WRITER).andExpect(status().isOk()).andExpect(jsonPath("$.embeddedCount").value(0))
			.andExpect(jsonPath("$.remainingCount").value(0)).andExpect(jsonPath("$.dimensions").doesNotExist());
		assertThat(ASKED).isEmpty();

		// 물음 "검진"의 벡터는 (1,0,0,0.1): PR-01 이 가장 가깝고, PR-02 의 조각 2, 조각 1 의 차례다.
		semantic(packId, "검진", "2026-03-01").andExpect(status().isOk()).andExpect(jsonPath("$.modelName").value("made-up-embedding"))
			.andExpect(jsonPath("$.total").value(3)).andExpect(jsonPath("$.notEmbeddedCount").value(0))
			.andExpect(jsonPath("$.hits[0].documentNo").value("PR-01")).andExpect(jsonPath("$.hits[0].fragmentSeq").value(1))
			.andExpect(jsonPath("$.hits[0].score").value(org.hamcrest.Matchers.closeTo(0.998764, 0.00001)))
			.andExpect(jsonPath("$.hits[0].snippet").value("검진 그리고 검진 이야기")).andExpect(jsonPath("$.hits[0].matchEnd").value(0))
			.andExpect(jsonPath("$.hits[1].documentNo").value("PR-02")).andExpect(jsonPath("$.hits[1].fragmentSeq").value(2))
			.andExpect(jsonPath("$.hits[1].score").value(org.hamcrest.Matchers.closeTo(0.708863, 0.00001)))
			.andExpect(jsonPath("$.hits[2].documentNo").value("PR-02")).andExpect(jsonPath("$.hits[2].fragmentSeq").value(1))
			.andExpect(jsonPath("$.hits[2].score").value(org.hamcrest.Matchers.closeTo(0.009901, 0.00001)));
		// 물음의 글만 모델로 갔다.
		assertThat(ASKED).extracting(Asked::path).containsExactly("/v1/embeddings");
		assertThat(ASKED.get(0).body()).contains("\"input\":[\"검진\"]");
		// 쪽으로 나눠도 같은 차례다. 유효 시작일의 앞의 날에는 견줄 것이 없다 (시작일 포함).
		this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", "검진").param("asOf", "2026-03-01")
			.param("mode", "semantic").param("offset", "1").param("limit", "1").with(WRITER)).andExpect(status().isOk())
			.andExpect(jsonPath("$.hits.length()").value(1)).andExpect(jsonPath("$.hits[0].fragmentSeq").value(2));
		semantic(packId, "검진", "2026-02-01").andExpect(jsonPath("$.total").value(3));
		semantic(packId, "검진", "2026-01-31").andExpect(jsonPath("$.total").value(0)).andExpect(jsonPath("$.notEmbeddedCount").value(0));
		this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", "검진").param("mode", "가까이").with(WRITER))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.field").value("mode"));
		// 감사 기록에는 모델의 이름과 수만 남는다.
		assertThat(this.audit.page(new AuditFilter("model-writer", "embedDocuments", null, null, null, null), 0, 20).records()).isNotEmpty()
			.allSatisfy(row -> assertThat(String.valueOf(row.detail())).doesNotContain("이야기"))
			.anySatisfy(row -> assertThat(String.valueOf(row.detail())).contains("model=made-up-embedding").contains("embedded=3")
				.contains("remaining=0"));

		// 모델이 답하지 않으면 502 이고 아무것도 저장하지 않는다: 초안을 확정해 만들 것을 하나 만든 뒤에 본다.
		this.mvc.perform(post("/api/v1/document-revision-confirmations").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content(JSON.writeValueAsString(java.util.Map.of("documentId", packId + "|절차서|PR-03", "revisionNo", "1"))).with(WRITER)
			.with(csrf())).andExpect(status().isOk());
		embeddingStatus = 503;
		embed(packId, WRITER).andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_UNAVAILABLE"));
		semantic(packId, "검진", "2026-03-01").andExpect(status().isBadGateway());
		embeddingStatus = 200;
		semantic(packId, "검진", "2026-03-01").andExpect(jsonPath("$.total").value(3)).andExpect(jsonPath("$.notEmbeddedCount").value(1));
		embed(packId, WRITER).andExpect(status().isOk()).andExpect(jsonPath("$.embeddedCount").value(1));
		// 모델이 길이가 0 인 벡터를 주면 받지 않는다: 저장하면 그 조각을 다시 만들지도 찾지도 못한다.
		upload(packId, "PR-04", "2026-02-01", "영벡터 를 받을 글", true);
		embed(packId, WRITER).andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_UNAVAILABLE"));
		semantic(packId, "검진", "2026-03-01").andExpect(jsonPath("$.total").value(4)).andExpect(jsonPath("$.notEmbeddedCount").value(1));
		semantic(packId, "영벡터", "2026-03-01").andExpect(status().isBadGateway());
		// 판 올리기 권한이 없으면 만들지 못한다. 없는 Pack 은 404.
		embed(packId, user("model-reader").roles("FIELD_OFFICER")).andExpect(status().isForbidden());
		embed("없는-Pack", WRITER).andExpect(status().isNotFound());
	}

	private org.springframework.test.web.servlet.ResultActions suggest(String documentId, RequestPostProcessor who) throws Exception {
		return this.mvc.perform(post("/api/v1/document-link-suggestions").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content(JSON.writeValueAsString(java.util.Map.of("documentId", documentId, "revisionNo", "1"))).with(who).with(csrf()));
	}

	private static String links(String... items) {
		return "{\"links\":[" + String.join(",", items) + "]}";
	}

	private static String link(String entityId, int seq, String evidence, String confidence) {
		return "{\"id\":\"" + entityId + "\",\"seq\":" + seq + ",\"evidence\":\"" + evidence + "\",\"confidence\":" + confidence + "}";
	}

	@Test
	void 모델의_제안은_후보의_개체이고_근거가_글에_그대로_있을_때만_제안으로_들어가고_확인해야_확정된다() throws Exception {
		String packId = pack("doc-model-suggest", text -> text);
		String id = packId + "|절차서|PR-01";
		// 조각 둘. P-01 은 식별자의 일치로 확정된다. 검진을 돕는 일 (P-03: 검진 지원)은 글자로는 찾지 못한다.
		upload(packId, "PR-01", "이 절차서는 사업 P-01 을 다룬다.\n\n검진을 돕는 일과 7719 건의 기록을 본다.");
		String p = packId + "|의료사업|";
		// 첫 묶음의 답: 이미 확정된 P-01. 둘째 묶음의 답: 받을 것 하나, 없는 개체, 글에 없는 근거, 꼴이 틀린 것, 겹치는 것.
		CHAT_REPLIES.add(links(link(p + "P-01", 1, "사업 P-01", "0.9")));
		CHAT_REPLIES.add("```json\n" + links(link(p + "P-03", 2, "검진을 돕는 일", "0.8125"), link(p + "P-99", 2, "검진을 돕는 일", "0.9"),
				link(p + "P-02", 2, "감염병 교육", "0.9"), link(p + "P-02", 2, "기록", "2"), link(p + "P-03", 2, "검진", "0.5")) + "\n```");

		String answer = suggest(id, WRITER).andExpect(status().isOk()).andExpect(jsonPath("$.modelName").value("made-up-chat"))
			.andExpect(jsonPath("$.requestCount").value(2)).andExpect(jsonPath("$.acceptedCount").value(1))
			.andExpect(jsonPath("$.discardedUnknownEntity").value(1)).andExpect(jsonPath("$.discardedMissingEvidence").value(1))
			.andExpect(jsonPath("$.discardedMalformed").value(1)).andExpect(jsonPath("$.discardedExisting").value(2))
			.andExpect(jsonPath("$.revisionStatus").value("DRAFT")).andExpect(jsonPath("$.links.length()").value(2))
			.andExpect(jsonPath("$.links[0].method").value("IDENTIFIER")).andExpect(jsonPath("$.links[0].status").value("CONFIRMED"))
			.andExpect(jsonPath("$.links[1].entityId").value(p + "P-03")).andExpect(jsonPath("$.links[1].method").value("MODEL"))
			.andExpect(jsonPath("$.links[1].status").value("PROPOSED")).andExpect(jsonPath("$.links[1].modelName").value("made-up-chat"))
			.andExpect(jsonPath("$.links[1].confidence").value(0.813)).andExpect(jsonPath("$.links[1].fragmentSeq").value(2))
			.andExpect(jsonPath("$.links[1].start").value(0)).andExpect(jsonPath("$.links[1].end").value(8))
			.andExpect(jsonPath("$.links[1].matchedText").value("검진을 돕는 일")).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		assertThat(answer).doesNotContain("5523");

		// 모델에는 그 묶음의 조각과 후보 (키와 이름)만 갔다. 가릴 속성이 아닌 다른 속성의 값도 가지 않는다.
		List<Asked> chats = ASKED.stream().filter(one -> one.path().equals("/v1/chat/completions")).toList();
		assertThat(chats).hasSize(2);
		assertThat(chats.get(0).body()).contains("사업 P-01 을 다룬다").doesNotContain("검진을 돕는 일").contains("감염병 대응 교육")
			.contains("\\\"key\\\":\\\"P-03\\\"").doesNotContain("1,200");
		assertThat(chats.get(1).body()).contains("검진을 돕는 일").doesNotContain("사업 P-01 을 다룬다");
		// 감사 기록에는 모델의 이름과 수만 남는다: 글은 없다.
		assertThat(this.audit.page(new AuditFilter("model-writer", "suggestDocumentLinks", null, null, null, null), 0, 20).records())
			.isNotEmpty().allSatisfy(row -> assertThat(String.valueOf(row.detail())).doesNotContain("검진").doesNotContain("7719"))
			.anySatisfy(row -> assertThat(String.valueOf(row.detail())).contains("model=made-up-chat").contains("accepted=1")
				.contains("discarded=5").contains("requests=2"));

		// 확인을 기다리는 제안이 있으면 확정되지 않는다. 엔진에는 아무것도 넘어가지 않았다.
		String confirm = JSON.writeValueAsString(java.util.Map.of("documentId", id, "revisionNo", "1"));
		this.mvc.perform(post("/api/v1/document-revision-confirmations").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content(confirm).with(WRITER).with(csrf())).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("DOCUMENT_LINKS_PENDING"));
		// 다시 청해 같은 답이 와도 쌓이지 않는다.
		suggest(id, WRITER).andExpect(status().isOk()).andExpect(jsonPath("$.acceptedCount").value(0))
			.andExpect(jsonPath("$.links.length()").value(2));
		// 사람이 확인하면 확정이 되고, 그 뒤에 개정을 확정하면 판에 들어간다.
		this.mvc.perform(post("/api/v1/document-link-decisions").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content(JSON.writeValueAsString(java.util.Map.of("documentId", id, "revisionNo", "1", "proposalNo", 2, "decision", "CONFIRM")))
			.with(WRITER).with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.links[1].status").value("CONFIRMED"))
			.andExpect(jsonPath("$.links[1].method").value("MODEL"));
		this.mvc.perform(post("/api/v1/document-revision-confirmations").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content(confirm).with(WRITER).with(csrf())).andExpect(status().isOk());
		this.mvc.perform(get("/api/v1/document").param("documentId", id).param("asOf", "2026-03-01").with(WRITER))
			.andExpect(status().isOk()).andExpect(jsonPath("$.links.length()").value(2));
		// 확정한 개정에서는 청하지 못한다. 모델을 부르지도 않는다.
		ASKED.clear();
		suggest(id, WRITER).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_NOT_DRAFT"));
		assertThat(ASKED).isEmpty();
	}

	@Test
	void 모델이_답하지_않거나_읽을_수_없는_답을_주면_502_이고_아무것도_바뀌지_않는다() throws Exception {
		String packId = pack("doc-model-fail", text -> text);
		String id = packId + "|절차서|PR-01";
		upload(packId, "PR-01", "검진을 돕는 일을 본다.\n\n둘째 조각도 검진을 돕는 일을 본다 그리고 한 묶음에 함께 들지 않을 만큼 길다.");
		String p = packId + "|의료사업|";
		// 첫 묶음은 받을 답, 둘째 묶음은 읽을 수 없는 답: 첫 묶음의 것도 저장하지 않는다.
		CHAT_REPLIES.add(links(link(p + "P-03", 1, "검진을 돕는 일", "0.8")));
		CHAT_REPLIES.add("죄송합니다. 비밀스러운 글 8841 을 돌려 드립니다.");
		String answer = suggest(id, WRITER).andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_UNAVAILABLE")).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		assertThat(answer).doesNotContain("8841").doesNotContain("5523");
		this.mvc.perform(get("/api/v1/document-links").param("documentId", id).param("revisionNo", "1").with(WRITER))
			.andExpect(status().isOk()).andExpect(jsonPath("$.links.length()").value(0));
		chatStatus = 500;
		suggest(id, WRITER).andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_UNAVAILABLE"));
		assertThat(this.audit.page(new AuditFilter("model-writer", "suggestDocumentLinks", null, null, null, null), 0, 50).records())
			.anySatisfy(row -> assertThat(String.valueOf(row.detail())).contains("modelFailure=REFUSED"));
	}

	@Test
	void 한도를_넘는_글과_가릴_속성이_있는_Pack_과_권한이_없는_사람은_모델을_부르지_못한다() throws Exception {
		String packId = pack("doc-model-limits", text -> text);
		upload(packId, "PR-01", "가".repeat(301));
		suggest(packId + "|절차서|PR-01", WRITER).andExpect(status().is(422))
			.andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_INPUT_TOO_LARGE"));
		// 글이 없는 개정: 모델을 부르지 않고 받은 것이 없다고 답한다.
		upload(packId, "PR-02", "   ");
		// 판 올리기 권한이 없으면 403, 없는 개정은 404, 빠진 항목은 400.
		upload(packId, "PR-03", "검진을 돕는 일을 본다.");
		suggest(packId + "|절차서|PR-03", user("model-reader").roles("FIELD_OFFICER")).andExpect(status().isForbidden());
		suggest(packId + "|절차서|없음", WRITER).andExpect(status().isNotFound());
		this.mvc.perform(post("/api/v1/document-link-suggestions").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content("{\"documentId\":\"" + packId + "|절차서|PR-03\"}").with(WRITER).with(csrf())).andExpect(status().isBadRequest());

		// 가릴 속성이 있는 Pack: 설치 설정으로 열지 않았으면 (기본) 누구도 청하지 못한다.
		String label = "    rdfs:label \"점검 주기 (일)\" ;";
		String masked = pack("doc-model-masked", text -> text.replace(label, label + "\n    tabnit:sensitive true ;"));
		upload(masked, "PR-01", "검진을 돕는 일을 본다.");
		suggest(masked + "|절차서|PR-01", WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_SENSITIVE_BLOCKED"));
		embed(masked, WRITER).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_SENSITIVE_BLOCKED"));
		assertThat(ASKED).isEmpty();
	}

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		ASKED.clear();
		embeddingStatus = 200;
		chatStatus = 200;
		CHAT_REPLIES.clear();
	}

	@Test
	void 켠_서버는_설정의_주소에_물어_결과를_알리고_모델의_답의_글과_키는_돌려주지도_남기지도_않는다() throws Exception {
		String answer = this.mvc.perform(post("/api/v1/document-model-tests").with(OPERATOR).with(csrf())).andExpect(status().isOk())
			.andExpect(jsonPath("$.chat.outcome").value("OK")).andExpect(jsonPath("$.chat.model").value("made-up-chat"))
			.andExpect(jsonPath("$.embedding.outcome").value("OK")).andExpect(jsonPath("$.embedding.model").value("made-up-embedding"))
			.andExpect(jsonPath("$.embedding.dimensions").value(4)).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(answer).doesNotContain("4417").doesNotContain("5523");

		// 설정의 주소 하나만, 설정의 키로 불렀다. 보낸 글은 정해진 연결 시험의 글이다.
		assertThat(ASKED).extracting(Asked::path).containsExactly("/v1/chat/completions", "/v1/embeddings");
		assertThat(ASKED).extracting(Asked::authorization).containsOnly("Bearer made-up-key-5523");
		assertThat(ASKED.get(1).body()).contains(ModelController.PROBE);

		// 감사 기록에는 결과만 남는다.
		assertThat(this.audit.page(new AuditFilter("model-operator", "testDocumentModel", null, null, null, null), 0, 20).records())
			.isNotEmpty().allSatisfy(row -> assertThat(String.valueOf(row.detail())).doesNotContain("4417").doesNotContain("5523"))
			.anySatisfy(row -> assertThat(String.valueOf(row.detail())).contains("chat=OK").contains("embedding=OK"));
		// 켜져 있는 것은 내 정보의 답에 있다.
		this.mvc.perform(get("/api/v1/session").with(OPERATOR)).andExpect(status().isOk())
			.andExpect(jsonPath("$.documentModelEnabled").value(true));
	}

	@Test
	void 모델이_실패로_답해도_200_이고_결과에_까닭이_있다() throws Exception {
		embeddingStatus = 503;
		this.mvc.perform(post("/api/v1/document-model-tests").with(OPERATOR).with(csrf())).andExpect(status().isOk())
			.andExpect(jsonPath("$.chat.outcome").value("OK")).andExpect(jsonPath("$.embedding.outcome").value("FAILED"))
			.andExpect(jsonPath("$.embedding.reason").value("REFUSED")).andExpect(jsonPath("$.embedding.status").value(503))
			.andExpect(jsonPath("$.embedding.dimensions").doesNotExist());
	}

	@Test
	void 시스템_권한이_없으면_부르지_못한다() throws Exception {
		this.mvc.perform(post("/api/v1/document-model-tests").with(user("model-data").roles("DATA_MANAGER")).with(csrf()))
			.andExpect(status().isForbidden());
		this.mvc.perform(post("/api/v1/document-model-tests").with(csrf())).andExpect(status().isUnauthorized());
		assertThat(ASKED).isEmpty();
	}

	@Test
	void MCP_서버는_따로_열어야_열린다() throws Exception {
		// 이 시험의 서버는 문서 통합과 모델 자리를 켰지만 MCP 서버는 열지 않았다 (기본. D2 AD-619).
		this.mvc.perform(post("/api/v1/mcp").contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}")
			.with(WRITER).with(csrf())).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MCP_DISABLED"));
		this.mvc.perform(get("/api/v1/mcp").with(WRITER)).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("MCP_DISABLED"));
	}

	@Test
	void 틀린_설정은_받지_않고_그_문구에_주소와_키를_싣지_않는다() {
		Duration wait = Duration.ofSeconds(5);
		// 꺼져 있으면 (기본) 다른 값이 무엇이든 모델을 만들지 않는다.
		ModelSlot off = ModelSlot.of(false, "주소가 아닌 것", "", "", "키", wait, true);
		assertThat(off.enabled()).isFalse();
		assertThat(off.model()).isNull();
		assertThat(off.allowSensitive()).isFalse();
		// 주소가 없다, 모델의 이름이 없다. (문서 통합과는 따로 켠다: 문서 통합이 꺼져 있어도 켜진다. D2 AD-619)
		assertThatThrownBy(() -> ModelSlot.of(true, " ", "c", "", "", wait, false)).isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("base-url");
		assertThatThrownBy(() -> ModelSlot.of(true, "http://m.example/v1", "", " ", "", wait, false))
			.isInstanceOf(IllegalStateException.class).hasMessageContaining("chat-model");
		// 읽지 못하는 주소, 키를 실은 주소, 머리에 실을 수 없는 키.
		for (String url : List.of("http://m.example/v1 a?key=secret-9931", "https://u:secret-9931@m.example/v1",
				"ftp://m.example/secret-9931")) {
			assertThatThrownBy(() -> ModelSlot.of(true, url, "c", "", "", wait, false)).as(url)
				.isInstanceOf(IllegalStateException.class).hasMessageNotContaining("9931");
		}
		assertThatThrownBy(() -> ModelSlot.of(true, "http://m.example/v1", "c", "", "키 secret-9931", wait, false))
			.isInstanceOf(IllegalStateException.class).hasMessageNotContaining("9931");
		// 가릴 속성의 Pack 의 글은 알고 열어야 보낸다.
		assertThat(ModelSlot.of(true, "http://m.example/v1", "c", "", "", wait, false).allowSensitive()).isFalse();
		assertThat(ModelSlot.of(true, "http://m.example/v1", "c", "", "", wait, true).allowSensitive()).isTrue();
	}
}
