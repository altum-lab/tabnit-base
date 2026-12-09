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
		int status = chat ? 200 : embeddingStatus;
		byte[] body = (chat ? "{\"choices\":[{\"message\":{\"content\":\"모델의 답의 글 4417\"}}]}"
				: "{\"data\":[{\"index\":0,\"embedding\":[0.1,0.2,0.3,0.4]}]}").getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(status, body.length);
		exchange.getResponseBody().write(body);
		exchange.close();
	}

	@AfterAll
	static void stop() {
		MODEL.stop(0);
	}

	@DynamicPropertySource
	static void enable(DynamicPropertyRegistry registry) {
		registry.add("tabnit.documents.enabled", () -> "true");
		registry.add("tabnit.documents.volume-dir", ORIGINALS::toString);
		registry.add("tabnit.documents.model.enabled", () -> "true");
		registry.add("tabnit.documents.model.base-url", () -> "http://127.0.0.1:" + MODEL.getAddress().getPort() + "/v1");
		registry.add("tabnit.documents.model.chat-model", () -> "made-up-chat");
		registry.add("tabnit.documents.model.embedding-model", () -> "made-up-embedding");
		registry.add("tabnit.documents.model.api-key", () -> "made-up-key-5523");
	}

	@Autowired
	WebApplicationContext context;

	@Autowired
	AuditLog audit;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		ASKED.clear();
		embeddingStatus = 200;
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
		assertThat(ASKED.get(1).body()).contains(DocumentModelController.PROBE);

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
	void 틀린_설정은_받지_않고_그_문구에_주소와_키를_싣지_않는다() {
		Duration wait = Duration.ofSeconds(5);
		// 꺼져 있으면 (기본) 다른 값이 무엇이든 모델을 만들지 않는다.
		DocumentModelSlot off = DocumentModelSlot.of(false, false, "주소가 아닌 것", "", "", "키", wait, true);
		assertThat(off.enabled()).isFalse();
		assertThat(off.model()).isNull();
		assertThat(off.allowSensitive()).isFalse();
		// 문서 통합이 꺼져 있는데 켰다, 주소가 없다, 모델의 이름이 없다.
		assertThatThrownBy(() -> DocumentModelSlot.of(true, false, "http://m.example/v1", "c", "", "", wait, false))
			.isInstanceOf(IllegalStateException.class).hasMessageContaining("tabnit.documents.enabled");
		assertThatThrownBy(() -> DocumentModelSlot.of(true, true, " ", "c", "", "", wait, false)).isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("base-url");
		assertThatThrownBy(() -> DocumentModelSlot.of(true, true, "http://m.example/v1", "", " ", "", wait, false))
			.isInstanceOf(IllegalStateException.class).hasMessageContaining("chat-model");
		// 읽지 못하는 주소, 키를 실은 주소, 머리에 실을 수 없는 키.
		for (String url : List.of("http://m.example/v1 a?key=secret-9931", "https://u:secret-9931@m.example/v1",
				"ftp://m.example/secret-9931")) {
			assertThatThrownBy(() -> DocumentModelSlot.of(true, true, url, "c", "", "", wait, false)).as(url)
				.isInstanceOf(IllegalStateException.class).hasMessageNotContaining("9931");
		}
		assertThatThrownBy(() -> DocumentModelSlot.of(true, true, "http://m.example/v1", "c", "", "키 secret-9931", wait, false))
			.isInstanceOf(IllegalStateException.class).hasMessageNotContaining("9931");
		// 가릴 속성의 Pack 의 글은 알고 열어야 보낸다.
		assertThat(DocumentModelSlot.of(true, true, "http://m.example/v1", "c", "", "", wait, false).allowSensitive()).isFalse();
		assertThat(DocumentModelSlot.of(true, true, "http://m.example/v1", "c", "", "", wait, true).allowSensitive()).isTrue();
	}
}
