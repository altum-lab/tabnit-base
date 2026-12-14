package com.altumlab.tabnit.api;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 카드 M-03 수용 기준 (D2 AD-592, AD-599): 문서 통합은 기본이 꺼짐이고, 꺼져 있으면 그 주소는 모두 404
 * (DOCUMENTS_DISABLED)다. 기본 설정의 서버에서 본다: 다른 시험과 같은 설정이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class DocumentsDisabledApiTests {

	private static final RequestPostProcessor ADMIN = user("doc-off-admin").roles(TestRoles.ADMIN_NAMES);

	@Autowired
	WebApplicationContext context;

	@Autowired
	DocumentIntegration integration;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	@Test
	void 기본_설정에서는_꺼져_있고_문서의_주소는_모두_404_다() throws Exception {
		org.assertj.core.api.Assertions.assertThat(this.integration.enabled()).isFalse();
		org.assertj.core.api.Assertions.assertThat(this.integration.documents()).isNull();
		this.mvc.perform(get("/api/v1/documents").param("packId", "아무-Pack").with(ADMIN)).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("DOCUMENTS_DISABLED"));
		this.mvc.perform(get("/api/v1/document").param("documentId", "a|b|c").with(ADMIN)).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("DOCUMENTS_DISABLED"));
		this.mvc.perform(get("/api/v1/document-file").param("documentId", "a|b|c").param("revisionNo", "1").with(ADMIN))
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENTS_DISABLED"));
		this.mvc.perform(multipart("/api/v1/documents").file(new MockMultipartFile("file", "a.txt", "text/plain", "글".getBytes(StandardCharsets.UTF_8)))
			.param("packId", "아무-Pack").param("documentType", "유형").param("documentNo", "1").param("title", "제목").param("revisionNo", "1")
			.param("validFrom", "2026-02-01").with(ADMIN).with(csrf())).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("DOCUMENTS_DISABLED"));
		this.mvc.perform(post("/api/v1/document-revision-withdrawals").contentType(MediaType.APPLICATION_JSON)
			.content("{\"documentId\":\"a|b|c\",\"revisionNo\":\"1\"}").with(ADMIN).with(csrf())).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("DOCUMENTS_DISABLED"));
		this.mvc.perform(get("/api/v1/document-fragments").param("documentId", "a|b|c").param("revisionNo", "1").with(ADMIN))
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENTS_DISABLED"));
		this.mvc.perform(get("/api/v1/document-links").param("documentId", "a|b|c").param("revisionNo", "1").with(ADMIN))
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENTS_DISABLED"));
		this.mvc.perform(post("/api/v1/document-link-decisions").contentType(MediaType.APPLICATION_JSON)
			.content("{\"documentId\":\"a|b|c\",\"revisionNo\":\"1\",\"proposalNo\":1,\"decision\":\"REJECT\"}").with(ADMIN).with(csrf()))
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENTS_DISABLED"));
		this.mvc.perform(post("/api/v1/document-revision-confirmations").contentType(MediaType.APPLICATION_JSON)
			.content("{\"documentId\":\"a|b|c\",\"revisionNo\":\"1\"}").with(ADMIN).with(csrf())).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("DOCUMENTS_DISABLED"));
		this.mvc.perform(get("/api/v1/document-search").param("packId", "아무-Pack").param("q", "글").with(ADMIN)).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("DOCUMENTS_DISABLED"));
		this.mvc.perform(post("/api/v1/document-embeddings").contentType(MediaType.APPLICATION_JSON).content("{\"packId\":\"아무-Pack\"}")
			.with(ADMIN).with(csrf())).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENTS_DISABLED"));
		// MCP 의 주소도 문서 통합의 것이다 (카드 M-17).
		this.mvc.perform(post("/api/v1/mcp").contentType(MediaType.APPLICATION_JSON).content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}")
			.with(ADMIN).with(csrf())).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENTS_DISABLED"));
		this.mvc.perform(get("/api/v1/mcp").with(ADMIN)).andExpect(status().isNotFound());
		// 모델 자리는 문서 통합과 따로 켠다 (D2 AD-619): 그 연결 시험은 문서 통합이 꺼져 있어도 답하고, 모델 자리가 꺼져 있으면
		// (기본) 409 다.
		this.mvc.perform(post("/api/v1/document-model-tests").with(ADMIN).with(csrf())).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_DISABLED"));
		// 꺼져 있는 것은 내 정보의 답에도 그렇게 실린다: 화면이 메뉴를 가린다.
		this.mvc.perform(get("/api/v1/session").with(ADMIN)).andExpect(status().isOk()).andExpect(jsonPath("$.documentsEnabled").value(false))
			.andExpect(jsonPath("$.documentModelEnabled").value(false));
		// 꺼져 있어도 권한이 먼저다: 로그인하지 않으면 401 이다 (주소가 있는지를 알려 주지 않는다).
		this.mvc.perform(get("/api/v1/documents").param("packId", "아무-Pack")).andExpect(status().isUnauthorized());
	}
}
