package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 카드 M-15 수용 기준 (D2 AD-610, AD-611): 가릴 속성이 있는 Pack 의 문서의 글을 모델에 보내는 것을 설치 설정으로 연 서버.
 * 열어도 청하는 사람은 가린 값 보기 권한이 있어야 한다. 모델의 주소는 아무것도 듣지 않는 이 PC 의 주소다: 문을 지난 요청은
 * 모델에 닿지 못해 502 로 끝난다 (문을 지났다는 뜻이다).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class DocumentModelSensitiveApiTests {

	private static final Path ORIGINALS = originals();

	private static Path originals() {
		try {
			return Files.createTempDirectory("tabnit-model-sensitive-originals");
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	@DynamicPropertySource
	static void enable(DynamicPropertyRegistry registry) {
		registry.add("tabnit.documents.enabled", () -> "true");
		registry.add("tabnit.documents.volume-dir", ORIGINALS::toString);
		registry.add("tabnit.documents.model.enabled", () -> "true");
		registry.add("tabnit.documents.model.base-url", () -> "http://127.0.0.1:9/v1");
		registry.add("tabnit.documents.model.chat-model", () -> "made-up-chat");
		registry.add("tabnit.documents.model.embedding-model", () -> "made-up-embedding");
		registry.add("tabnit.documents.model.timeout", () -> "3s");
		registry.add("tabnit.documents.model.allow-sensitive", () -> "true");
	}

	@Autowired
	WebApplicationContext context;

	@Autowired
	javax.sql.DataSource dataSource;

	@Autowired
	DocumentBindings bindings;

	@Autowired
	com.altumlab.tabnit.pack.PackDefinitions definitions;

	@Autowired
	EditionProcessing processing;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	@Test
	void 열어_둔_서버에서도_가린_값_보기_권한이_없으면_모델에_보내지_못한다() throws Exception {
		String packId = "doc-model-open";
		String label = "    rdfs:label \"점검 주기 (일)\" ;";
		Path copy = PackCopies.copyInto(this.temp.resolve("packs"), packId, text -> text.replace(label, label + "\n    tabnit:sensitive true ;"));
		Instant at = Instant.parse("2026-07-01T00:00:00Z");
		new com.altumlab.tabnit.pack.PackLoader(this.dataSource).load(copy, at);
		assertThat(this.bindings.refresh(this.definitions.find(packId).orElseThrow(), copy, at)).isEmpty();
		this.processing.submit(packId, "program", "program-v1.csv", Files.readAllBytes(copy.resolve("data/program-v1.csv")),
				java.time.LocalDate.parse("2026-01-01"));
		RequestPostProcessor writer = user("sensitive-writer").roles("DATA_MANAGER");
		this.mvc.perform(multipart("/api/v1/documents")
			.file(new MockMultipartFile("file", "PR-01.txt", "text/plain", "검진을 돕는 일을 본다.".getBytes(StandardCharsets.UTF_8)))
			.param("packId", packId).param("documentType", "절차서").param("documentNo", "PR-01").param("title", "지어낸 절차서")
			.param("revisionNo", "1").param("validFrom", "2026-02-01").with(writer).with(csrf())).andExpect(status().isCreated());
		String body = "{\"documentId\":\"" + packId + "|절차서|PR-01\",\"revisionNo\":\"1\"}";

		// 판 올리기 권한은 있지만 가린 값 보기 권한이 없는 토큰: 403.
		RequestPostProcessor plain = user("token:plain-writer").authorities(new SimpleGrantedAuthority("PERMISSION_READ"),
				new SimpleGrantedAuthority("PERMISSION_EDITION_WRITE"));
		this.mvc.perform(post("/api/v1/document-link-suggestions").contentType(MediaType.APPLICATION_JSON).content(body).with(plain)
			.with(csrf())).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SENSITIVE_READ_REQUIRED"));
		this.mvc.perform(post("/api/v1/document-embeddings").contentType(MediaType.APPLICATION_JSON)
			.content("{\"packId\":\"" + packId + "\"}").with(plain).with(csrf())).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("SENSITIVE_READ_REQUIRED"));
		// 둘 다 있는 사람은 문을 지난다: 모델의 주소가 듣지 않아 502 다 (409 나 403 이 아니다).
		this.mvc.perform(post("/api/v1/document-link-suggestions").contentType(MediaType.APPLICATION_JSON).content(body).with(writer)
			.with(csrf())).andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_UNAVAILABLE"));
	}
}
