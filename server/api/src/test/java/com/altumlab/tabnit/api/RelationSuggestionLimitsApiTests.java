package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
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
 * 카드 N-06 의 미진한 것 (D2 AD-631): 관계의 제안의 한도는 설치 설정이다. 설정에 적은 값으로 청을 거부하고, 붙여 넣은 글의
 * 청도 모델에 보내는 글 (그 글과 양 끝의 개체의 이름)이 한도를 넘으면 모델을 부르지 않고 거부한다.
 *
 * <p>한도를 작게 적은 서버에 묻는다. 모델은 흉내 낸 서버다 (이 PC 안에서만 뜬다). 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RelationSuggestionLimitsApiTests {

	private static final RequestPostProcessor WRITER = user("n6-limit-writer").roles("DATA_MANAGER");

	private static final String PROGRAMS = "사업코드,사업명,운영여부,연간목표인원,연계사업코드\nP-01,새벽 사업,예,100,\nP-02,한낮 사업,예,200,\n";

	private static final String TWO_GUIDELINES = "지침번호,제목,점검주기일\nG-01,새벽 지침,30\nG-02,한낮 지침,90\n";

	private static final List<String> ASKED = new CopyOnWriteArrayList<>();

	private static volatile String reply = "{\"pairs\":[]}";

	private static final tools.jackson.databind.ObjectMapper JSON = new tools.jackson.databind.ObjectMapper();

	private static final HttpServer MODEL = model();

	private static HttpServer model() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/", RelationSuggestionLimitsApiTests::answer);
			server.start();
			return server;
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void answer(HttpExchange exchange) throws IOException {
		ASKED.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
		tools.jackson.databind.node.ObjectNode answer = JSON.createObjectNode();
		answer.putArray("choices").addObject().putObject("message").put("content", reply);
		byte[] body = JSON.writeValueAsString(answer).getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(200, body.length);
		exchange.getResponseBody().write(body);
		exchange.close();
	}

	@AfterAll
	static void stop() {
		MODEL.stop(0);
	}

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) {
		registry.add("tabnit.model.enabled", () -> "true");
		registry.add("tabnit.model.base-url", () -> "http://127.0.0.1:" + MODEL.getAddress().getPort() + "/v1");
		registry.add("tabnit.model.chat-model", () -> "made-up-chat");
		// 한도를 작게 적는다.
		registry.add("tabnit.relation-suggestions.max-entities-per-end", () -> "2");
		registry.add("tabnit.relation-suggestions.chunk-chars", () -> "10");
		registry.add("tabnit.relation-suggestions.max-chars", () -> "600");
		registry.add("tabnit.relation-suggestions.pasted-max-chars", () -> "30");
		registry.add("tabnit.relation-suggestions.max-pairs-per-reply", () -> "1");
	}

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		ASKED.clear();
		reply = "{\"pairs\":[]}";
	}

	@Test
	void 한쪽_끝의_개체의_한도는_설정에_적은_값이다() throws Exception {
		String packId = pack("n6-limit-ends", "지침번호,제목,점검주기일\nG-01,가,30\nG-02,나,90\nG-03,다,60\n");

		suggest(packId, null).andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("RELATION_SUGGESTION_INPUT_TOO_LARGE"))
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("한도 (2개)")));
		assertThat(ASKED).isEmpty();
	}

	@Test
	void 붙여_넣은_글의_한도와_한_번의_답의_쌍의_한도는_설정에_적은_값이다() throws Exception {
		String packId = pack("n6-limit-text", TWO_GUIDELINES);

		suggest(packId, "가".repeat(31)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_TEXT"))
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("30자")));
		assertThat(ASKED).isEmpty();

		// 한도 안의 글은 묻는다. 한 번의 답에 쌍이 한도 (1개)를 넘으면 읽을 수 없는 답이다.
		String first = "{\"from\":\"" + packId + "|운영지침|G-01\",\"to\":\"" + packId + "|의료사업|P-01\",\"evidence\":\"G-01 은 P-01\",\"confidence\":0.5}";
		reply = "{\"pairs\":[" + first + "," + first + "]}";
		suggest(packId, "G-01 은 P-01").andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_UNAVAILABLE"));
		reply = "{\"pairs\":[" + first + "]}";
		suggest(packId, "G-01 은 P-01").andExpect(status().isOk()).andExpect(jsonPath("$.acceptedCount").value(1));
	}

	@Test
	void 붙여_넣은_글의_청이_모델에_보내는_물음이_한도를_넘으면_모델을_부르지_않는다() throws Exception {
		// 이름이 긴 지침 둘: 글은 한도 (30자) 안이지만, 모델에 보내는 물음 (그 글과 양 끝의 개체의 식별자, 키, 이름)은 청 하나의
		// 한도 (600자)를 넘는다.
		String packId = pack("n6-limit-names", "지침번호,제목,점검주기일\nG-01," + "가".repeat(200) + ",30\nG-02," + "나".repeat(200) + ",90\n");

		suggest(packId, "G-01 은 P-01").andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("RELATION_SUGGESTION_INPUT_TOO_LARGE"))
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("600자")));
		assertThat(ASKED).isEmpty();
	}

	@Test
	void 개체의_글은_설정에_적은_묶음의_한도로_나눠_묻는다() throws Exception {
		// 지침의 제목이 6자씩이다: 한 묶음의 한도 (10자)로는 한 번에 하나씩 둘로 나뉜다. 사업의 이름은 5자씩이라 한 묶음이다.
		String packId = pack("n6-limit-chunks", "지침번호,제목,점검주기일\nG-01,새벽의 지침,30\nG-02,한낮의 지침,90\n");

		suggest(packId, null).andExpect(status().isOk()).andExpect(jsonPath("$.requestCount").value(3));
		assertThat(ASKED).hasSize(3);
	}

	private String pack(String packId, String guidelines) throws Exception {
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		upload(packId, "program", PROGRAMS);
		upload(packId, "guideline", guidelines);
		return packId;
	}

	private void upload(String packId, String inputSourceId, String csv) throws Exception {
		this.mvc.perform(multipart("/api/v1/editions")
			.file(new MockMultipartFile("file", "자료.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)))
			.param("packId", packId).param("inputSourceId", inputSourceId).param("effectiveDate", "2026-01-01")
			.with(WRITER).with(csrf())).andExpect(status().isOk());
	}

	private ResultActions suggest(String packId, String text) throws Exception {
		tools.jackson.databind.node.ObjectNode body = JSON.createObjectNode();
		body.put("packId", packId).put("relationType", "지침적용").put("asOf", "2026-03-01");
		if (text != null) {
			body.put("text", text);
		}
		return this.mvc.perform(post("/api/v1/relation-suggestions").contentType(MediaType.APPLICATION_JSON)
			.content(JSON.writeValueAsString(body)).with(WRITER).with(csrf()));
	}
}
