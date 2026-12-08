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

	@Autowired
	DocumentBindings bindings;

	@Autowired
	com.altumlab.tabnit.pack.PackDefinitions definitions;

	@Autowired
	EditionProcessing processing;

	@Autowired
	java.time.Clock clock;

	@TempDir
	Path temp;

	/** 시험용 Pack 의 사본에 두는 문서 통합의 선언: 운영지침이 문서이고 의료사업을 가리킨다. 이름은 모두 지어낸 것이다. */
	private static String declaration(String packId) {
		return """
				@prefix doc: <urn:tabnit:documents#> .
				@prefix ex:  <urn:tabnit:pack:%s:> .
				ex:지침묶음 a doc:Binding ;
				    doc:documentType ex:운영지침 ;
				    doc:inputSource "guideline-program" ;
				    doc:titleProperty ex:지침제목 ;
				    doc:target [ doc:entityType ex:의료사업 ; doc:relationType ex:지침적용 ; doc:identifier doc:entityKey ; doc:name ex:사업명 ] .
				""".formatted(packId);
	}

	/** 시험용 Pack 의 사본을 선언과 함께 적재한다: 적재한 뒤에 api 가 하는 것 (선언을 읽힌다)을 그대로 한다. */
	private Path declared(String packId, java.util.function.UnaryOperator<String> change) throws IOException {
		Path copy = PackCopies.load(this.dataSource, this.temp, packId, change);
		Files.writeString(copy.resolve(DocumentBindings.FILE), declaration(packId), StandardCharsets.UTF_8);
		assertThat(this.bindings.refresh(this.definitions.find(packId).orElseThrow(), copy, java.time.Instant.parse("2026-07-01T00:00:00Z")))
			.isEmpty();
		return copy;
	}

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
		declared(packId, text -> text);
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
		declared(packId, text -> text);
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
		declared(packId, text -> text);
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
		declared(packId, text -> text);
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
		declared(packId, text -> text.replace(label, label + "\n    tabnit:sensitive true ;"));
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
		// 연결의 근거 위치의 글자도 조각의 글이다: 함께 가린다 (개체와 자리는 준다).
		new org.springframework.jdbc.core.JdbcTemplate(this.dataSource).update("insert into document_link_proposal (document_id,"
				+ " revision_no, proposal_no, entity_id, fragment_seq, char_start, char_end, matched_text, method, confidence, status)"
				+ " values (?, '1', 1, ?, 1, 3, 7, 'G-01', 'IDENTIFIER', 1, 'CONFIRMED')", id, packId + "|운영지침|G-01");
		this.mvc.perform(get("/api/v1/document-links").param("documentId", id).param("revisionNo", "1").with(token))
			.andExpect(status().isOk()).andExpect(jsonPath("$.links[0].masked").value(true))
			.andExpect(jsonPath("$.links[0].matchedText").doesNotExist()).andExpect(jsonPath("$.links[0].start").value(3));
		this.mvc.perform(get("/api/v1/document-links").param("documentId", id).param("revisionNo", "1").with(READER))
			.andExpect(jsonPath("$.links[0].masked").value(false)).andExpect(jsonPath("$.links[0].matchedText").value("G-01"));
		// 가려서 준 것이 감사 기록에 남는다 (값은 남지 않는다).
		assertThat(this.audit.page(new AuditFilter("token:doc-plain", "listDocumentFragments", null, null, null, null), 0, 5).records())
			.anySatisfy(row -> assertThat(row.detail()).contains("masked=true").doesNotContain("7741001"));
	}

	// ── 카드 M-05: Pack 의 선언과 식별자와 이름의 일치 (기능 6-4. D6 9-1절, D2 AD-602) ─────────────────────

	@Test
	void Pack_을_적재하면_선언을_읽고_틀린_선언은_까닭을_알리며_받지_않되_적재는_된다() throws Exception {
		Path packs = Files.createDirectory(this.temp.resolve("packs"));
		PackLoading loading = new PackLoading(this.dataSource, this.clock, packs.toString(), this.processing).withDocumentBindings(this.bindings);
		String packId = "doc-api-declare";
		Path copy = PackCopies.copyInto(packs, packId, text -> text);
		byte[] content = "글".getBytes(StandardCharsets.UTF_8);

		// 선언이 없는 Pack: 적재는 되고, 문서는 올리지 못한다.
		assertThat(loading.load(packId).warnings()).noneMatch(warning -> warning.file().equals(DocumentBindings.FILE));
		upload(packId, "운영지침", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("DOCUMENT_BINDING_MISSING"));

		// 틀린 선언: 없는 유형, 없는 입력 자료, 맞지 않는 관계 유형. 적재는 되고 (버전을 올렸다) 까닭을 모두 알린다.
		Files.writeString(copy.resolve(DocumentBindings.FILE), declaration(packId).replace("\"guideline-program\"", "\"없는-자료\"")
			.replace("ex:지침적용", "ex:사업참여").replace("doc:name ex:사업명", "doc:name ex:기관명"), StandardCharsets.UTF_8);
		PackCopies.copyInto(packs, packId, text -> text.replace("rdfs:label \"운영지침\"", "rdfs:label \"운영 지침\""));
		com.altumlab.tabnit.pack.PackLoadResult rejected = loading.load(packId);
		assertThat(rejected.outcome()).isEqualTo(com.altumlab.tabnit.pack.PackLoadResult.Outcome.UPDATED);
		assertThat(rejected.warnings()).filteredOn(warning -> warning.file().equals(DocumentBindings.FILE))
			.extracting(com.altumlab.tabnit.pack.PackWarning::message)
			.anyMatch(message -> message.contains("없는-자료")).anyMatch(message -> message.contains("사업참여"))
			.anyMatch(message -> message.contains("기관명")).anyMatch(message -> message.contains("받지 않았습니다"));
		upload(packId, "운영지침", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("DOCUMENT_BINDING_MISSING"));

		// 가릴 속성은 식별자로도 이름으로도 쓸 수 없다 (대표가 정했다).
		Files.writeString(copy.resolve(DocumentBindings.FILE),
				declaration(packId).replace("doc:identifier doc:entityKey", "doc:identifier doc:entityKey , ex:연간목표인원"), StandardCharsets.UTF_8);
		String label = "    rdfs:label \"연간 목표 인원\" ;";
		PackCopies.copyInto(packs, packId, text -> text.replace(label, label + "\n    tabnit:sensitive true ;"));
		assertThat(loading.load(packId).warnings()).extracting(com.altumlab.tabnit.pack.PackWarning::message)
			.anyMatch(message -> message.contains("연간목표인원") && message.contains("가릴 속성"));
		Files.writeString(copy.resolve(DocumentBindings.FILE), declaration(packId), StandardCharsets.UTF_8);

		// 맞는 선언: 알림이 없고 올릴 수 있다. 선언에 없는 문서 유형은 거부한다. (가릴 속성의 표시는 그대로 둔다: 끄는 적재는
		// 가린 값 보기 권한이 있어야 한다.)
		java.util.function.UnaryOperator<String> sensitive = text -> text.replace(label, label + "\n    tabnit:sensitive true ;");
		PackCopies.copyInto(packs, packId, text -> sensitive.apply(text).replace("rdfs:label \"운영지침\"", "rdfs:label \"운영 지침\""));
		assertThat(loading.load(packId).warnings()).noneMatch(warning -> warning.file().equals(DocumentBindings.FILE));
		upload(packId, "운영지침", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated());
		upload(packId, "의료사업", "PR-02", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_DOCUMENT")).andExpect(jsonPath("$.field").value("documentType"));

		// 선언 파일만 고친 폴더는 버전을 올리지 않아도 다시 적재하면 읽는다 (정의는 바뀐 것이 없다).
		Files.writeString(copy.resolve(DocumentBindings.FILE), declaration(packId).replace(" ; doc:name ex:사업명", ""), StandardCharsets.UTF_8);
		assertThat(loading.load(packId).outcome()).isEqualTo(com.altumlab.tabnit.pack.PackLoadResult.Outcome.UNCHANGED);
		assertThat(this.bindings.required(this.definitions.find(packId).orElseThrow(), "운영지침").targets().get(0).names()).isEmpty();

		// 선언 파일을 치우고 다시 적재하면 선언이 없어진다.
		Files.delete(copy.resolve(DocumentBindings.FILE));
		PackCopies.copyInto(packs, packId, text -> sensitive.apply(text).replace("rdfs:label \"운영지침\"", "rdfs:label \"운영  지침\""));
		loading.load(packId);
		upload(packId, "운영지침", "PR-03", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("DOCUMENT_BINDING_MISSING"));
	}

	@Test
	void 올리면_글에서_식별자와_이름의_일치로_개체를_찾아_연결로_두고_확인하고_물리치고_손으로_더한다() throws Exception {
		String packId = "doc-api-links";
		Path copy = declared(packId, text -> text);
		this.processing.submit(packId, "program", "program-v1.csv", Files.readAllBytes(copy.resolve("data/program-v1.csv")),
				java.time.LocalDate.parse("2026-01-01"));
		String id = packId + "|운영지침|PR-01";
		// P-010 은 P-01 이 아니다. 이름은 글자 그대로 나와야 한다.
		byte[] content = "이 절차서는 사업 P-01 을 다룬다. P-010 은 없다.\n\n감염병 대응 교육 사업도 함께 본다.".getBytes(StandardCharsets.UTF_8);

		upload(packId, "운영지침", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated());

		// 보기 권한이면 연결의 목록을 본다. 일치로 하나가 정해진 것은 확정으로 들어가 있다.
		String listed = body(this.mvc.perform(get("/api/v1/document-links").param("documentId", id).param("revisionNo", "1").with(READER))
			.andExpect(status().isOk()).andExpect(jsonPath("$.revisionStatus").value("DRAFT"))
			.andExpect(jsonPath("$.links.length()").value(2))
			.andExpect(jsonPath("$.links[0].proposalNo").value(1))
			.andExpect(jsonPath("$.links[0].entityId").value(packId + "|의료사업|P-01"))
			.andExpect(jsonPath("$.links[0].method").value("IDENTIFIER"))
			.andExpect(jsonPath("$.links[0].matchedAttribute").doesNotExist())
			.andExpect(jsonPath("$.links[0].matchedText").value("P-01"))
			.andExpect(jsonPath("$.links[0].fragmentSeq").value(1))
			.andExpect(jsonPath("$.links[0].status").value("CONFIRMED"))
			.andExpect(jsonPath("$.links[0].masked").value(false))
			.andExpect(jsonPath("$.links[1].entityId").value(packId + "|의료사업|P-02"))
			.andExpect(jsonPath("$.links[1].method").value("NAME"))
			.andExpect(jsonPath("$.links[1].matchedAttribute").value("사업명"))
			.andExpect(jsonPath("$.links[1].matchedText").value("감염병 대응 교육"))
			.andExpect(jsonPath("$.links[1].fragmentSeq").value(2)));
		// 근거 위치는 그 조각의 글의 그 글자를 가리킨다.
		String fragment = JsonPath.read(body(this.mvc.perform(get("/api/v1/document-fragments").param("documentId", id).param("revisionNo", "1")
			.with(READER))), "$.fragments[0].text");
		assertThat(fragment.substring(JsonPath.<Integer>read(listed, "$.links[0].start"), JsonPath.<Integer>read(listed, "$.links[0].end")))
			.isEqualTo("P-01");
		// 두 번 물어도 같다.
		assertThat(body(this.mvc.perform(get("/api/v1/document-links").param("documentId", id).param("revisionNo", "1").with(READER))))
			.isEqualTo(listed);

		// 물리친다. 보기 권한만으로는 하지 못한다.
		String reject = "{\"documentId\":\"" + id + "\",\"revisionNo\":\"1\",\"proposalNo\":2,\"decision\":\"REJECT\",\"comment\":\"다른 사업이다\"}";
		this.mvc.perform(post("/api/v1/document-link-decisions").contentType(MediaType.APPLICATION_JSON).content(reject).with(READER).with(csrf()))
			.andExpect(status().isForbidden());
		this.mvc.perform(post("/api/v1/document-link-decisions").contentType(MediaType.APPLICATION_JSON).content(reject).with(WRITER).with(csrf()))
			.andExpect(status().isOk()).andExpect(jsonPath("$.links[1].status").value("REJECTED"))
			.andExpect(jsonPath("$.links[1].decidedBy").value("doc-writer")).andExpect(jsonPath("$.links[1].comment").value("다른 사업이다"));
		this.mvc.perform(get("/api/v1/document-links").param("documentId", id).param("revisionNo", "1").param("status", "CONFIRMED").with(READER))
			.andExpect(jsonPath("$.links.length()").value(1));

		// 손으로 더한다: 그 Pack 의, 가리킬 수 있다고 선언한 유형의 개체여야 한다.
		String add = "{\"documentId\":\"" + id + "\",\"revisionNo\":\"1\",\"decision\":\"CONFIRM\",\"entityId\":\"%s\"}";
		this.mvc.perform(post("/api/v1/document-link-decisions").contentType(MediaType.APPLICATION_JSON)
			.content(add.formatted(packId + "|의료사업|P-03")).with(WRITER).with(csrf()))
			.andExpect(status().isOk()).andExpect(jsonPath("$.links[2].method").value("MANUAL"))
			.andExpect(jsonPath("$.links[2].status").value("CONFIRMED")).andExpect(jsonPath("$.links[2].entityId").value(packId + "|의료사업|P-03"));
		this.mvc.perform(post("/api/v1/document-link-decisions").contentType(MediaType.APPLICATION_JSON)
			.content(add.formatted(packId + "|의료사업|P-03")).with(WRITER).with(csrf()))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_LINK_EXISTS"));
		this.mvc.perform(post("/api/v1/document-link-decisions").contentType(MediaType.APPLICATION_JSON)
			.content(add.formatted(packId + "|의료사업|P-99")).with(WRITER).with(csrf()))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_DOCUMENT_LINK"))
			.andExpect(jsonPath("$.field").value("entityId"));
		// 문서 자신의 유형은 가리킬 유형이 아니다 (그 개체가 있어도).
		this.processing.submit(packId, "guideline", "guideline-v1.csv", Files.readAllBytes(copy.resolve("data/guideline-v1.csv")),
				java.time.LocalDate.parse("2026-01-01"));
		String guideline = new org.springframework.jdbc.core.JdbcTemplate(this.dataSource).queryForObject(
				"select min(id collate \"C\") from entity where pack_id = ? and entity_type = '운영지침'", String.class, packId);
		this.mvc.perform(post("/api/v1/document-link-decisions").contentType(MediaType.APPLICATION_JSON).content(add.formatted(guideline))
			.with(WRITER).with(csrf())).andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("의료사업")));

		// 틀린 요청은 무엇이 틀렸는지 알린다.
		this.mvc.perform(post("/api/v1/document-link-decisions").contentType(MediaType.APPLICATION_JSON)
			.content(reject.replace("\"REJECT\"", "\"MAYBE\"")).with(WRITER).with(csrf()))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.field").value("decision"));
		this.mvc.perform(post("/api/v1/document-link-decisions").contentType(MediaType.APPLICATION_JSON)
			.content(reject.replace("\"proposalNo\":2", "\"proposalNo\":99")).with(WRITER).with(csrf()))
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENT_LINK_NOT_FOUND"));
		this.mvc.perform(get("/api/v1/document-links").param("documentId", id).param("revisionNo", "없는-개정").with(READER))
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_NOT_FOUND"));
		this.mvc.perform(get("/api/v1/document-links").param("documentId", id).param("revisionNo", "1").param("status", "아무거나").with(READER))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.field").value("status"));
		this.mvc.perform(get("/api/v1/document-links").param("documentId", id).param("revisionNo", "1")).andExpect(status().isUnauthorized());
		// 감사 기록에 판정이 남는다.
		assertThat(this.audit.page(new AuditFilter("doc-writer", "decideDocumentLink", null, null, null, null), 0, 20).records())
			.anySatisfy(row -> assertThat(row.detail()).contains("decision=REJECT").contains("proposalNo=2"));
	}

	@Test
	void 보관한_원문이_달라지면_내려_주지_않고_그렇다고_알린다() throws Exception {
		String packId = "doc-api-missing";
		declared(packId, text -> text);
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
