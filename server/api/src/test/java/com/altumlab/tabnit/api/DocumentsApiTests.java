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

import com.altumlab.tabnit.common.AuditFilter;
import com.altumlab.tabnit.common.AuditLog;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import javax.sql.DataSource;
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
 * 카드 M-03 수용 기준 (문서 통합의 기능 6-1 원문 보관, 6-2 문서와 개정의 등록. D7 10-1절, D3 8-1절, D2 AD-591 ~ AD-600):
 * 문서 통합을 켠 서버에서 문서의 개정을 원문과 함께 올리고, 목록과 상세를 조회 시점으로 보고, 원문을 그대로 내려받고,
 * 초안을 거둔다. 꺼져 있을 때의 것은 {@link DocumentsDisabledApiTests} 가 본다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class DocumentsApiTests {

	private static final RequestPostProcessor WRITER = user("doc-writer").roles("DATA_MANAGER");

	private static final RequestPostProcessor READER = user("doc-reader").roles("FIELD_OFFICER");

	/** 원문을 둘 폴더. 설정을 읽을 때 있어야 해서 시험의 임시 폴더보다 먼저 만든다. */
	private static final Path ORIGINALS = originals();

	@DynamicPropertySource
	static void enable(DynamicPropertyRegistry registry) {
		registry.add("tabnit.documents.enabled", () -> "true");
		registry.add("tabnit.documents.volume-dir", ORIGINALS::toString);
	}

	private static Path originals() {
		try {
			return Files.createTempDirectory("tabnit-documents-test");
		}
		catch (IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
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
	}

	private ResultActions upload(String packId, String documentType, String documentNo, String title, String revisionNo, String validFrom,
			byte[] content, RequestPostProcessor who) throws Exception {
		return this.mvc.perform(multipart("/api/v1/documents")
			.file(new MockMultipartFile("file", "C:\\폴더\\" + documentNo + ".txt", "text/plain", content))
			.param("packId", packId).param("documentType", documentType).param("documentNo", documentNo).param("title", title)
			.param("revisionNo", revisionNo).param("validFrom", validFrom).with(who).with(csrf()));
	}

	private String body(ResultActions result) throws Exception {
		return result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private static String sha256(byte[] content) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
	}

	@Test
	void 개정을_올리면_초안으로_등록되고_원문을_그대로_내려받으며_지문이_같다() throws Exception {
		String packId = "doc-api";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		byte[] content = "지어낸 절차서의 글\n둘째 줄".getBytes(StandardCharsets.UTF_8);

		String made = body(upload(packId, "운영지침", "PR-01", "지어낸 점검 절차서", "1", "2026-02-01", content, WRITER)
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.document.documentId").value(packId + "|운영지침|PR-01"))
			.andExpect(jsonPath("$.document.title").value("지어낸 점검 절차서"))
			.andExpect(jsonPath("$.document.revisionCount").value(1))
			// 초안은 유효한 개정이 아니다.
			.andExpect(jsonPath("$.document.effectiveRevision").doesNotExist())
			.andExpect(jsonPath("$.revisions[0].status").value("DRAFT"))
			.andExpect(jsonPath("$.revisions[0].validFrom").value("2026-02-01"))
			.andExpect(jsonPath("$.revisions[0].storeKind").value("VOLUME"))
			.andExpect(jsonPath("$.revisions[0].sizeBytes").value(content.length))
			// 폴더의 이름은 떼고 파일의 이름만 남긴다.
			.andExpect(jsonPath("$.revisions[0].fileName").value("PR-01.txt"))
			.andExpect(jsonPath("$.revisions[0].registeredBy").value("doc-writer"))
			.andExpect(jsonPath("$.revisions[0].editionId").doesNotExist()));
		assertThat(JsonPath.<String>read(made, "$.revisions[0].sha256")).isEqualTo(sha256(content));

		// 원문을 그대로 내려받는다 (보기 권한이면 된다).
		byte[] downloaded = this.mvc.perform(get("/api/v1/document-file").param("documentId", packId + "|운영지침|PR-01").param("revisionNo", "1")
			.with(READER)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
		assertThat(downloaded).isEqualTo(content);
		// 원문은 원문 보관에 있다: 데이터베이스가 아니다.
		try (Stream<Path> files = Files.walk(ORIGINALS)) {
			assertThat(files.filter(Files::isRegularFile).map(file -> {
				try {
					return sha256(Files.readAllBytes(file));
				}
				catch (Exception e) {
					throw new IllegalStateException(e);
				}
			})).contains(sha256(content));
		}
		// 감사 기록에 올린 것이 지문과 함께 남고 원문의 글은 없다.
		assertThat(this.audit.page(new AuditFilter("doc-writer", "uploadDocument", null, null, null, null), 0, 5).records())
			.anySatisfy(row -> {
				assertThat(row.target()).contains("PR-01");
				assertThat(row.detail()).contains("sha256=" + sha256(content)).doesNotContain("지어낸 절차서의 글");
			});
	}

	@Test
	void 목록과_상세는_조회_시점을_받고_문서_번호의_차례이며_겹치는_개정은_거부한다() throws Exception {
		String packId = "doc-api-list";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		byte[] content = "글".getBytes(StandardCharsets.UTF_8);
		upload(packId, "운영지침", "PR-02", "둘째 절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated());
		upload(packId, "운영지침", "PR-01", "첫째 절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated());
		upload(packId, "운영지침", "PR-01", "첫째 절차서", "2", "2026-04-01", content, WRITER).andExpect(status().isCreated());

		String listed = body(this.mvc.perform(get("/api/v1/documents").param("packId", packId).param("asOf", "2026-03-15").with(READER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.asOf").value("2026-03-15"))
			.andExpect(jsonPath("$.total").value(2)));
		assertThat(JsonPath.<List<String>>read(listed, "$.documents[*].documentNo")).containsExactly("PR-01", "PR-02");
		assertThat(JsonPath.<List<Integer>>read(listed, "$.documents[*].revisionCount")).containsExactly(2, 1);
		// 조회 시점을 주지 않으면 서버가 정하고 어느 날로 답했는지 싣는다. 두 번 물어도 같다.
		assertThat(JsonPath.<String>read(body(this.mvc.perform(get("/api/v1/documents").param("packId", packId).with(READER))), "$.asOf"))
			.matches("\\d{4}-\\d{2}-\\d{2}");
		assertThat(body(this.mvc.perform(get("/api/v1/documents").param("packId", packId).param("asOf", "2026-03-15").with(READER))))
			.isEqualTo(listed);
		// 글자로 찾고 나눠 받는다.
		this.mvc.perform(get("/api/v1/documents").param("packId", packId).param("q", "둘째").with(READER))
			.andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.documents[0].documentNo").value("PR-02"));
		this.mvc.perform(get("/api/v1/documents").param("packId", packId).param("offset", "1").param("limit", "1").with(READER))
			.andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.documents[0].documentNo").value("PR-02"));
		// 상세: 개정은 유효 시작일의 차례다.
		String detail = body(this.mvc.perform(get("/api/v1/document").param("documentId", packId + "|운영지침|PR-01").param("asOf", "2026-03-15")
			.with(READER)).andExpect(status().isOk()));
		assertThat(JsonPath.<List<String>>read(detail, "$.revisions[*].validFrom")).containsExactly("2026-02-01", "2026-04-01");

		// 같은 개정 번호, 같은 유효 시작일: 409. 앞 개정보다 앞선 날짜: 400. 무엇이 틀렸는지 알린다.
		upload(packId, "운영지침", "PR-01", "첫째 절차서", "2", "2026-05-01", content, WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_EXISTS")).andExpect(jsonPath("$.field").value("revisionNo"));
		upload(packId, "운영지침", "PR-01", "첫째 절차서", "3", "2026-04-01", content, WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_EXISTS")).andExpect(jsonPath("$.field").value("validFrom"));
		upload(packId, "운영지침", "PR-01", "첫째 절차서", "3", "2026-03-01", content, WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_DOCUMENT")).andExpect(jsonPath("$.field").value("validFrom"));
		this.mvc.perform(get("/api/v1/documents").param("packId", packId).with(READER)).andExpect(jsonPath("$.documents[0].revisionCount").value(2));
	}

	@Test
	void 초안은_거두고_틀린_요청은_무엇이_틀렸는지_알리며_권한이_없으면_거부한다() throws Exception {
		String packId = "doc-api-bad";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		byte[] content = "글".getBytes(StandardCharsets.UTF_8);
		String id = packId + "|운영지침|PR-01";
		upload(packId, "운영지침", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated());

		// 보기 권한만으로는 올리지도 거두지도 못한다. 로그인하지 않으면 401 이다.
		upload(packId, "운영지침", "PR-09", "절차서", "1", "2026-02-01", content, READER).andExpect(status().isForbidden());
		String withdrawal = "{\"documentId\":\"" + id + "\",\"revisionNo\":\"1\"}";
		this.mvc.perform(post("/api/v1/document-revision-withdrawals").contentType(MediaType.APPLICATION_JSON).content(withdrawal).with(READER)
			.with(csrf())).andExpect(status().isForbidden());
		this.mvc.perform(get("/api/v1/documents").param("packId", packId)).andExpect(status().isUnauthorized());

		this.mvc.perform(post("/api/v1/document-revision-withdrawals").contentType(MediaType.APPLICATION_JSON).content(withdrawal).with(WRITER)
			.with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.revisions[0].status").value("WITHDRAWN"));
		// 거둔 것은 다시 거두지 못한다. 원문은 남아 있다.
		this.mvc.perform(post("/api/v1/document-revision-withdrawals").contentType(MediaType.APPLICATION_JSON).content(withdrawal).with(WRITER)
			.with(csrf())).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_NOT_DRAFT"));
		this.mvc.perform(get("/api/v1/document-file").param("documentId", id).param("revisionNo", "1").with(READER)).andExpect(status().isOk());

		// 틀린 요청.
		this.mvc.perform(get("/api/v1/documents").with(READER)).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_PACK_ID"));
		this.mvc.perform(get("/api/v1/documents").param("packId", "doc-api-no-such-pack").with(READER)).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PACK_NOT_FOUND"));
		this.mvc.perform(get("/api/v1/documents").param("packId", packId).param("asOf", "어제").with(READER)).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_AS_OF"));
		this.mvc.perform(get("/api/v1/document").param("documentId", packId + "|운영지침|없는-문서").with(READER)).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("DOCUMENT_NOT_FOUND"));
		this.mvc.perform(get("/api/v1/document-file").param("documentId", id).param("revisionNo", "없는-개정").with(READER))
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_NOT_FOUND"));
		// 그 Pack 의 개체 유형이 아닌 문서 유형, 틀린 날짜, 빠진 파일, 세로줄이 든 번호.
		upload(packId, "없는유형", "PR-02", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field").value("documentType"));
		upload(packId, "운영지침", "PR-02", "절차서", "1", "2월 1일", content, WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field").value("validFrom"));
		upload(packId, "운영지침", "PR|02", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field").value("documentNo"));
		this.mvc.perform(multipart("/api/v1/documents").param("packId", packId).param("documentType", "운영지침").param("documentNo", "PR-02")
			.param("title", "절차서").param("revisionNo", "1").param("validFrom", "2026-02-01").with(WRITER).with(csrf()))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_FILE"));
	}

	// ── 글자 추출과 조각 (기능 6-3, 카드 M-04, D2 AD-601) ─────────────────────────

	@Test
	void 올린_원문의_글자가_조각으로_나뉘어_차례대로_보이고_뽑지_못한_원문도_받는다() throws Exception {
		String packId = "doc-api-frag";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		String id = packId + "|운영지침|PR-01";
		byte[] content = "첫 문단: 사업 P-01 을 점검한다\n\n둘째 문단\n\n셋째 문단".getBytes(StandardCharsets.UTF_8);

		upload(packId, "운영지침", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated())
			.andExpect(jsonPath("$.revisions[0].extraction").value("DONE"))
			.andExpect(jsonPath("$.revisions[0].extractionReason").doesNotExist())
			.andExpect(jsonPath("$.revisions[0].fragmentCount").value(3));

		String listed = body(this.mvc.perform(get("/api/v1/document-fragments").param("documentId", id).param("revisionNo", "1").with(READER))
			.andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3)));
		assertThat(JsonPath.<List<Integer>>read(listed, "$.fragments[*].seq")).containsExactly(1, 2, 3);
		assertThat(JsonPath.<List<String>>read(listed, "$.fragments[*].text")).containsExactly("첫 문단: 사업 P-01 을 점검한다", "둘째 문단", "셋째 문단");
		assertThat(JsonPath.<List<Boolean>>read(listed, "$.fragments[*].masked")).containsOnly(false);
		assertThat(JsonPath.<List<String>>read(listed, "$.fragments[*].locator")).containsExactly("줄 1", "줄 3", "줄 5");
		// 나눠 받고, 두 번 물어도 같다.
		this.mvc.perform(get("/api/v1/document-fragments").param("documentId", id).param("revisionNo", "1").param("offset", "2").param("limit", "5")
			.with(READER)).andExpect(jsonPath("$.total").value(3)).andExpect(jsonPath("$.fragments[0].seq").value(3));
		assertThat(body(this.mvc.perform(get("/api/v1/document-fragments").param("documentId", id).param("revisionNo", "1").with(READER))))
			.isEqualTo(listed);
		// 글자를 뽑지 않는 종류: 받되 그렇다고 적고 조각이 없다. 올린 파일의 이름의 끝으로 가린다.
		this.mvc.perform(multipart("/api/v1/documents").file(new MockMultipartFile("file", "도면.png", "image/png", new byte[] { 1, 2, 3 }))
			.param("packId", packId).param("documentType", "운영지침").param("documentNo", "PR-02").param("title", "그림").param("revisionNo", "1")
			.param("validFrom", "2026-02-01").with(WRITER).with(csrf())).andExpect(status().isCreated())
			.andExpect(jsonPath("$.revisions[0].extraction").value("UNSUPPORTED"))
			.andExpect(jsonPath("$.revisions[0].extractionReason").value("UNSUPPORTED_FILE_KIND"))
			.andExpect(jsonPath("$.revisions[0].fragmentCount").value(0));
		this.mvc.perform(get("/api/v1/document-fragments").param("documentId", id).param("revisionNo", "없는-개정").with(READER))
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_NOT_FOUND"));
	}

	@Test
	void 가릴_속성이_있는_Pack_의_원문과_조각의_글은_가린_값_보기_권한이_없는_토큰에_주지_않는다() throws Exception {
		String packId = "doc-api-masked";
		String label = "    rdfs:label \"점검 주기 (일)\" ;";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text.replace(label, label + "\n    tabnit:sensitive true ;"));
		String id = packId + "|운영지침|PR-01";
		// 원문에 가릴 속성의 값이 그대로 적혀 있다.
		byte[] content = "지침 G-01 의 점검 주기는 7741001 일이다".getBytes(StandardCharsets.UTF_8);
		upload(packId, "운영지침", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated());
		RequestPostProcessor token = user("token:doc-plain").authorities(
				new org.springframework.security.core.authority.SimpleGrantedAuthority("PERMISSION_READ"));

		// 가린 값 보기가 없는 토큰: 원문은 403, 조각은 글 없이.
		this.mvc.perform(get("/api/v1/document-file").param("documentId", id).param("revisionNo", "1").with(token))
			.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SENSITIVE_READ_REQUIRED"));
		String masked = body(this.mvc.perform(get("/api/v1/document-fragments").param("documentId", id).param("revisionNo", "1").with(token))
			.andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.fragments[0].masked").value(true))
			.andExpect(jsonPath("$.fragments[0].text").doesNotExist())
			.andExpect(jsonPath("$.fragments[0].locator").value("줄 1")));
		assertThat(masked).doesNotContain("7741001");
		// 문서의 번호와 제목은 준다. 목록과 상세에는 원문의 글이 없다.
		assertThat(body(this.mvc.perform(get("/api/v1/document").param("documentId", id).with(token)).andExpect(status().isOk())))
			.contains("PR-01").doesNotContain("7741001");
		// 사람 (역할은 모두 가린 값 보기를 갖는다)은 그대로 본다.
		this.mvc.perform(get("/api/v1/document-fragments").param("documentId", id).param("revisionNo", "1").with(READER))
			.andExpect(jsonPath("$.fragments[0].masked").value(false))
			.andExpect(jsonPath("$.fragments[0].text").value("지침 G-01 의 점검 주기는 7741001 일이다"));
		this.mvc.perform(get("/api/v1/document-file").param("documentId", id).param("revisionNo", "1").with(READER)).andExpect(status().isOk());
		// 가려서 준 것이 감사 기록에 남는다 (값은 남지 않는다).
		assertThat(this.audit.page(new AuditFilter("token:doc-plain", "listDocumentFragments", null, null, null, null), 0, 5).records())
			.anySatisfy(row -> assertThat(row.detail()).contains("masked=true").doesNotContain("7741001"));
	}

	@Test
	void 보관한_원문이_달라지면_내려_주지_않고_그렇다고_알린다() throws Exception {
		String packId = "doc-api-missing";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		byte[] content = "달라질 원문의 글 (doc-api-missing)".getBytes(StandardCharsets.UTF_8);
		upload(packId, "운영지침", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated());
		Path stored;
		try (Stream<Path> files = Files.walk(ORIGINALS)) {
			stored = files.filter(Files::isRegularFile).filter(file -> {
				try {
					return java.util.Arrays.equals(Files.readAllBytes(file), content);
				}
				catch (IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
			}).findFirst().orElseThrow();
		}

		Files.writeString(stored, "손댄 글");

		this.mvc.perform(get("/api/v1/document-file").param("documentId", packId + "|운영지침|PR-01").param("revisionNo", "1").with(READER))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_FILE_MISSING"));
	}
}
