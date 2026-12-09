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

	/** 시험용 Pack 의 사본에 두는 문서 통합의 선언: 절차서가 문서이고 의료사업을 가리킨다. 이름은 모두 지어낸 것이다. */
	private static String declaration(String packId) {
		return """
				@prefix doc: <urn:tabnit:documents#> .
				@prefix ex:  <urn:tabnit:pack:%s:> .
				ex:절차서묶음 a doc:Binding ;
				    doc:documentType ex:절차서 ;
				    doc:inputSource "procedure-links" ;
				    doc:titleProperty ex:절차서제목 ;
				    doc:revisionProperty ex:절차서개정 ;
				    doc:target [ doc:entityType ex:의료사업 ; doc:relationType ex:절차서가다룸 ; doc:identifier doc:entityKey ; doc:name ex:사업명 ] .
				""".formatted(packId);
	}

	/** 사본의 온톨로지에 더하는 것: 문서의 유형과 그 속성, 문서가 개체를 가리키는 관계 유형. */
	private static final String ONTOLOGY_MORE = """

			ex:절차서 a owl:Class ;
			    rdfs:label "절차서" ;
			    tabnit:displayNameProperty ex:절차서제목 .
			ex:절차서제목 a owl:DatatypeProperty ;
			    rdfs:label "절차서 제목" ;
			    rdfs:domain ex:절차서 ;
			    rdfs:range  xsd:string .
			ex:절차서개정 a owl:DatatypeProperty ;
			    rdfs:label "절차서 개정" ;
			    rdfs:domain ex:절차서 ;
			    rdfs:range  xsd:string .
			ex:절차서가다룸 a owl:ObjectProperty ;
			    rdfs:label "절차서가 다룸" ;
			    rdfs:domain ex:절차서 ;
			    rdfs:range  ex:의료사업 ;
			    tabnit:impactDirection tabnit:TargetToSource .
			""";

	/** 사본에 더하는 매핑: 확정된 연결의 표를 읽는 입력 자료 (D6 9-1절). */
	private static String mapping(String packId) {
		return """
				@prefix rdfs:   <http://www.w3.org/2000/01/rdf-schema#> .
				@prefix tabnit: <urn:tabnit:vocab:> .
				@prefix ex:     <urn:tabnit:pack:%s:> .
				ex:매핑-procedure-links a tabnit:Mapping ;
				    tabnit:inputSourceId "procedure-links" ;
				    rdfs:label "절차서의 연결" ;
				    tabnit:fileFormat tabnit:Csv ;
				    tabnit:requiredColumns ( "항목" "절차서번호" "제목" "개정" "사업코드" ) ;
				    tabnit:itemKeyColumns ( "항목" ) ;
				    tabnit:primaryEntity [ tabnit:entityType ex:절차서 ; tabnit:keyColumn "절차서번호" ] ;
				    tabnit:entity [
				        tabnit:entityType ex:절차서 ;
				        tabnit:keyColumn "절차서번호" ;
				        tabnit:attribute [ tabnit:property ex:절차서제목 ; tabnit:column "제목" ] ;
				        tabnit:attribute [ tabnit:property ex:절차서개정 ; tabnit:column "개정" ]
				    ] ;
				    tabnit:relation [
				        tabnit:relationType ex:절차서가다룸 ;
				        tabnit:sourceEntity [ tabnit:entityType ex:절차서 ; tabnit:keyColumn "절차서번호" ] ;
				        tabnit:targetEntity [ tabnit:entityType ex:의료사업 ; tabnit:keyColumn "사업코드" ]
				    ] .
				""".formatted(packId);
	}

	/** 시험용 Pack 의 사본을 만들고 문서 통합의 것 (유형, 관계 유형, 매핑)을 더한다. 적재하지 않는다. */
	private static Path copyWithDocuments(Path parent, String packId, java.util.function.UnaryOperator<String> change) throws IOException {
		return copyWithDocuments(parent, packId, change, mapping(packId));
	}

	private static Path copyWithDocuments(Path parent, String packId, java.util.function.UnaryOperator<String> change, String mapping)
			throws IOException {
		Path copy = PackCopies.copyInto(parent, packId,
				text -> text.contains("ex:운영지침 a owl:Class") ? change.apply(text) + ONTOLOGY_MORE : change.apply(text));
		Files.writeString(copy.resolve("mappings/procedure-links.ttl"), mapping, StandardCharsets.UTF_8);
		return copy;
	}

	/** 사본을 그 매핑과 그 선언으로 적재하고, 선언을 읽힌 알림의 문구를 돌려준다. */
	private List<String> declaredWith(String packId, String mapping, String declaration) throws IOException {
		Path copy = copyWithDocuments(this.temp.resolve(String.valueOf(System.nanoTime())), packId, text -> text, mapping);
		new com.altumlab.tabnit.pack.PackLoader(this.dataSource).load(copy, java.time.Instant.parse("2026-07-01T00:00:00Z"));
		Files.writeString(copy.resolve(DocumentBindings.FILE), declaration, StandardCharsets.UTF_8);
		return this.bindings.refresh(this.definitions.find(packId).orElseThrow(), copy, java.time.Instant.parse("2026-07-01T00:00:00Z"))
			.stream().map(com.altumlab.tabnit.pack.PackWarning::message).toList();
	}

	/** 개정 번호의 속성을 읽지 않는 매핑과 그것을 적지 않은 선언: 제목도 연결도 같은 개정은 바꾸는 것이 없다. */
	private static String mappingWithoutRevision(String packId) {
		return mapping(packId).replace("\"제목\" \"개정\" \"사업코드\"", "\"제목\" \"사업코드\"").replace(" ;\n        tabnit:attribute [ tabnit:property ex:절차서개정 ; tabnit:column \"개정\" ]", "");
	}

	private static String declarationWithoutRevision(String packId) {
		return declaration(packId).replace("    doc:revisionProperty ex:절차서개정 ;\n", "");
	}

	/** 시험용 Pack 의 사본을 선언과 함께 적재한다: 적재한 뒤에 api 가 하는 것 (선언을 읽힌다)을 그대로 한다. */
	private Path declared(String packId, java.util.function.UnaryOperator<String> change) throws IOException {
		Path copy = copyWithDocuments(this.temp.resolve(String.valueOf(System.nanoTime())), packId, change);
		new com.altumlab.tabnit.pack.PackLoader(this.dataSource).load(copy, java.time.Instant.parse("2026-07-01T00:00:00Z"));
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

		String made = body(upload(packId, "절차서", "PR-01", "지어낸 점검 절차서", "1", "2026-02-01", content, WRITER)
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.document.documentId").value(packId + "|절차서|PR-01"))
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
		byte[] downloaded = this.mvc.perform(get("/api/v1/document-file").param("documentId", packId + "|절차서|PR-01").param("revisionNo", "1")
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
		upload(packId, "절차서", "PR-02", "둘째 절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated());
		upload(packId, "절차서", "PR-01", "첫째 절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated());
		upload(packId, "절차서", "PR-01", "첫째 절차서", "2", "2026-04-01", content, WRITER).andExpect(status().isCreated());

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
		String detail = body(this.mvc.perform(get("/api/v1/document").param("documentId", packId + "|절차서|PR-01").param("asOf", "2026-03-15")
			.with(READER)).andExpect(status().isOk()));
		assertThat(JsonPath.<List<String>>read(detail, "$.revisions[*].validFrom")).containsExactly("2026-02-01", "2026-04-01");

		// 같은 개정 번호, 같은 유효 시작일: 409. 앞 개정보다 앞선 날짜: 400. 무엇이 틀렸는지 알린다.
		upload(packId, "절차서", "PR-01", "첫째 절차서", "2", "2026-05-01", content, WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_EXISTS")).andExpect(jsonPath("$.field").value("revisionNo"));
		upload(packId, "절차서", "PR-01", "첫째 절차서", "3", "2026-04-01", content, WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_EXISTS")).andExpect(jsonPath("$.field").value("validFrom"));
		upload(packId, "절차서", "PR-01", "첫째 절차서", "3", "2026-03-01", content, WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_DOCUMENT")).andExpect(jsonPath("$.field").value("validFrom"));
		this.mvc.perform(get("/api/v1/documents").param("packId", packId).with(READER)).andExpect(jsonPath("$.documents[0].revisionCount").value(2));
	}

	@Test
	void 초안은_거두고_틀린_요청은_무엇이_틀렸는지_알리며_권한이_없으면_거부한다() throws Exception {
		String packId = "doc-api-bad";
		declared(packId, text -> text);
		byte[] content = "글".getBytes(StandardCharsets.UTF_8);
		String id = packId + "|절차서|PR-01";
		upload(packId, "절차서", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated());

		// 보기 권한만으로는 올리지도 거두지도 못한다. 로그인하지 않으면 401 이다.
		upload(packId, "절차서", "PR-09", "절차서", "1", "2026-02-01", content, READER).andExpect(status().isForbidden());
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
		this.mvc.perform(get("/api/v1/document").param("documentId", packId + "|절차서|없는-문서").with(READER)).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("DOCUMENT_NOT_FOUND"));
		this.mvc.perform(get("/api/v1/document-file").param("documentId", id).param("revisionNo", "없는-개정").with(READER))
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_NOT_FOUND"));
		// 그 Pack 의 개체 유형이 아닌 문서 유형, 틀린 날짜, 빠진 파일, 세로줄이 든 번호.
		upload(packId, "없는유형", "PR-02", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field").value("documentType"));
		upload(packId, "절차서", "PR-02", "절차서", "1", "2월 1일", content, WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field").value("validFrom"));
		upload(packId, "절차서", "PR|02", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field").value("documentNo"));
		this.mvc.perform(multipart("/api/v1/documents").param("packId", packId).param("documentType", "절차서").param("documentNo", "PR-02")
			.param("title", "절차서").param("revisionNo", "1").param("validFrom", "2026-02-01").with(WRITER).with(csrf()))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_FILE"));
	}

	// ── 글자 추출과 조각 (기능 6-3, 카드 M-04, D2 AD-601) ─────────────────────────

	@Test
	void 올린_원문의_글자가_조각으로_나뉘어_차례대로_보이고_뽑지_못한_원문도_받는다() throws Exception {
		String packId = "doc-api-frag";
		declared(packId, text -> text);
		String id = packId + "|절차서|PR-01";
		byte[] content = "첫 문단: 사업 P-01 을 점검한다\n\n둘째 문단\n\n셋째 문단".getBytes(StandardCharsets.UTF_8);

		upload(packId, "절차서", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated())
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
			.param("packId", packId).param("documentType", "절차서").param("documentNo", "PR-02").param("title", "그림").param("revisionNo", "1")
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
		String id = packId + "|절차서|PR-01";
		// 원문에 가릴 속성의 값이 그대로 적혀 있다.
		byte[] content = "지침 G-01 의 점검 주기는 7741001 일이다".getBytes(StandardCharsets.UTF_8);
		upload(packId, "절차서", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated());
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
		// 글에서 찾는 것도 막는다: 앞뒤 글만 가려서는 "그 글자가 있는가"로 글을 알아낼 수 있다.
		this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", "7741001").with(token))
			.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SENSITIVE_READ_REQUIRED"));
		this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", "7741001").with(READER)).andExpect(status().isOk());
		// 연결의 근거 위치의 글자도 조각의 글이다: 함께 가린다 (개체와 자리는 준다).
		new org.springframework.jdbc.core.JdbcTemplate(this.dataSource).update("insert into document_link_proposal (document_id,"
				+ " revision_no, proposal_no, entity_id, fragment_seq, char_start, char_end, matched_text, method, confidence, status)"
				+ " values (?, '1', 1, ?, 1, 3, 7, 'G-01', 'IDENTIFIER', 1, 'CONFIRMED')", id, packId + "|절차서|G-01");
		this.mvc.perform(get("/api/v1/document-links").param("documentId", id).param("revisionNo", "1").with(token))
			.andExpect(status().isOk()).andExpect(jsonPath("$.links[0].masked").value(true))
			.andExpect(jsonPath("$.links[0].matchedText").doesNotExist()).andExpect(jsonPath("$.links[0].start").value(3));
		this.mvc.perform(get("/api/v1/document-links").param("documentId", id).param("revisionNo", "1").with(READER))
			.andExpect(jsonPath("$.links[0].masked").value(false)).andExpect(jsonPath("$.links[0].matchedText").value("G-01"));
		// 상세의 연결의 근거 위치도 그렇다 (확정된 개정의 연결로 만들어 본다).
		org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(this.dataSource);
		jdbc.update("update document_revision set status = 'CONFIRMED', confirmed_at = registered_at, confirmed_by = 'doc-writer',"
				+ " input_source_id = '지어낸-입력자료', edition_no = 1 where document_id = ?", id);
		jdbc.update("insert into document_link (document_id, entity_id, valid_from, first_revision_no, last_revision_no) values (?, ?,"
				+ " '2026-02-01', '1', '1')", id, packId + "|절차서|G-01");
		this.mvc.perform(get("/api/v1/document").param("documentId", id).param("asOf", "2026-02-01").with(token)).andExpect(status().isOk())
			.andExpect(jsonPath("$.links[0].masked").value(true)).andExpect(jsonPath("$.links[0].matchedText").doesNotExist())
			.andExpect(jsonPath("$.links[0].entityId").value(packId + "|절차서|G-01")).andExpect(jsonPath("$.links[0].start").value(3));
		this.mvc.perform(get("/api/v1/document").param("documentId", id).param("asOf", "2026-02-01").with(READER))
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
		Path copy = copyWithDocuments(packs, packId, text -> text);
		byte[] content = "글".getBytes(StandardCharsets.UTF_8);

		// 선언이 없는 Pack: 적재는 되고, 문서는 올리지 못한다.
		assertThat(loading.load(packId).warnings()).noneMatch(warning -> warning.file().equals(DocumentBindings.FILE));
		upload(packId, "절차서", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("DOCUMENT_BINDING_MISSING"));

		// 틀린 선언: 없는 유형, 없는 입력 자료, 맞지 않는 관계 유형. 적재는 되고 (버전을 올렸다) 까닭을 모두 알린다.
		Files.writeString(copy.resolve(DocumentBindings.FILE), declaration(packId).replace("\"procedure-links\"", "\"없는-자료\"")
			.replace("ex:절차서가다룸", "ex:사업참여").replace("doc:name ex:사업명", "doc:name ex:기관명"), StandardCharsets.UTF_8);
		copyWithDocuments(packs, packId, text -> text.replace("rdfs:label \"운영지침\"", "rdfs:label \"운영 지침\""));
		com.altumlab.tabnit.pack.PackLoadResult rejected = loading.load(packId);
		assertThat(rejected.outcome()).isEqualTo(com.altumlab.tabnit.pack.PackLoadResult.Outcome.UPDATED);
		assertThat(rejected.warnings()).filteredOn(warning -> warning.file().equals(DocumentBindings.FILE))
			.extracting(com.altumlab.tabnit.pack.PackWarning::message)
			.anyMatch(message -> message.contains("없는-자료")).anyMatch(message -> message.contains("사업참여"))
			.anyMatch(message -> message.contains("기관명")).anyMatch(message -> message.contains("받지 않았습니다"));
		upload(packId, "절차서", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("DOCUMENT_BINDING_MISSING"));

		// 가릴 속성은 식별자로도 이름으로도 쓸 수 없다 (대표가 정했다).
		Files.writeString(copy.resolve(DocumentBindings.FILE),
				declaration(packId).replace("doc:identifier doc:entityKey", "doc:identifier doc:entityKey , ex:연간목표인원"), StandardCharsets.UTF_8);
		String label = "    rdfs:label \"연간 목표 인원\" ;";
		copyWithDocuments(packs, packId, text -> text.replace(label, label + "\n    tabnit:sensitive true ;"));
		assertThat(loading.load(packId).warnings()).extracting(com.altumlab.tabnit.pack.PackWarning::message)
			.anyMatch(message -> message.contains("연간목표인원") && message.contains("가릴 속성"));
		Files.writeString(copy.resolve(DocumentBindings.FILE), declaration(packId), StandardCharsets.UTF_8);

		// 맞는 선언: 알림이 없고 올릴 수 있다. 선언에 없는 문서 유형은 거부한다. (가릴 속성의 표시는 그대로 둔다: 끄는 적재는
		// 가린 값 보기 권한이 있어야 한다.)
		java.util.function.UnaryOperator<String> sensitive = text -> text.replace(label, label + "\n    tabnit:sensitive true ;");
		copyWithDocuments(packs, packId, text -> sensitive.apply(text).replace("rdfs:label \"운영지침\"", "rdfs:label \"운영 지침\""));
		assertThat(loading.load(packId).warnings()).noneMatch(warning -> warning.file().equals(DocumentBindings.FILE));
		upload(packId, "절차서", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated());
		upload(packId, "의료사업", "PR-02", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_DOCUMENT")).andExpect(jsonPath("$.field").value("documentType"));

		// 선언 파일만 고친 폴더는 버전을 올리지 않아도 다시 적재하면 읽는다 (정의는 바뀐 것이 없다).
		Files.writeString(copy.resolve(DocumentBindings.FILE), declaration(packId).replace(" ; doc:name ex:사업명", ""), StandardCharsets.UTF_8);
		assertThat(loading.load(packId).outcome()).isEqualTo(com.altumlab.tabnit.pack.PackLoadResult.Outcome.UNCHANGED);
		assertThat(this.bindings.required(this.definitions.find(packId).orElseThrow(), "절차서").targets().get(0).names()).isEmpty();

		// 선언 파일을 치우고 다시 적재하면 선언이 없어진다.
		Files.delete(copy.resolve(DocumentBindings.FILE));
		copyWithDocuments(packs, packId, text -> sensitive.apply(text).replace("rdfs:label \"운영지침\"", "rdfs:label \"운영  지침\""));
		loading.load(packId);
		upload(packId, "절차서", "PR-03", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("DOCUMENT_BINDING_MISSING"));
	}

	@Test
	void 올리면_글에서_식별자와_이름의_일치로_개체를_찾아_연결로_두고_확인하고_물리치고_손으로_더한다() throws Exception {
		String packId = "doc-api-links";
		Path copy = declared(packId, text -> text);
		this.processing.submit(packId, "program", "program-v1.csv", Files.readAllBytes(copy.resolve("data/program-v1.csv")),
				java.time.LocalDate.parse("2026-01-01"));
		String id = packId + "|절차서|PR-01";
		// P-010 은 P-01 이 아니다. 이름은 글자 그대로 나와야 한다.
		byte[] content = "이 절차서는 사업 P-01 을 다룬다. P-010 은 없다.\n\n감염병 대응 교육 사업도 함께 본다.".getBytes(StandardCharsets.UTF_8);

		upload(packId, "절차서", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated());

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

	// ── 카드 M-06: 개정을 확정해 판으로 넘긴다 (기능 6-5. D3 8-1절) ─────────────────────────────────────

	private ResultActions confirm(String documentId, String revisionNo, RequestPostProcessor who) throws Exception {
		return this.mvc.perform(post("/api/v1/document-revision-confirmations").contentType(MediaType.APPLICATION_JSON)
			.content("{\"documentId\":\"" + documentId + "\",\"revisionNo\":\"" + revisionNo + "\"}").with(who).with(csrf()));
	}

	/** 엔진에 든 관계: 그 문서 개체에서 나가는 것. "도착의 키 시작일~종료일" 의 글자 코드 순. */
	private List<String> engineRelations(String packId, String documentNo) {
		return new org.springframework.jdbc.core.JdbcTemplate(this.dataSource).queryForList(
				"select split_part(target_entity_id, '|', 3) || ' ' || valid_from || '~' || coalesce(valid_to::text, '') from relation"
						+ " where pack_id = ? and source_entity_id = ? and relation_type = '절차서가다룸' order by 1",
				String.class, packId, packId + "|절차서|" + documentNo);
	}

	/** 문서 모듈에 든 확정된 연결. 위와 같은 꼴이다: 둘은 같아야 한다. */
	private List<String> documentLinks(String documentId) {
		return new org.springframework.jdbc.core.JdbcTemplate(this.dataSource).queryForList(
				"select split_part(entity_id, '|', 3) || ' ' || valid_from || '~' || coalesce(valid_to::text, '') from document_link"
						+ " where document_id = ? order by 1", String.class, documentId);
	}

	@Test
	void 개정을_확정하면_그_문서의_연결만_담은_판이_되고_다음_개정이_가리키지_않는_개체의_관계는_그_날로_끝난다() throws Exception {
		String packId = "doc-api-confirm";
		Path copy = declared(packId, text -> text);
		this.processing.submit(packId, "program", "program-v1.csv", Files.readAllBytes(copy.resolve("data/program-v1.csv")),
				java.time.LocalDate.parse("2026-01-01"));
		String id = packId + "|절차서|PR-01";
		// 제목에 쉼표와 따옴표가 있어도 그대로 들어간다.
		String title = "지어낸, \"점검\" 절차서";
		this.mvc.perform(multipart("/api/v1/documents").file(new MockMultipartFile("file", "PR-01.txt", "text/plain",
				"사업 P-01 과 감염병 대응 교육 사업을 다룬다".getBytes(StandardCharsets.UTF_8))).param("packId", packId).param("documentType", "절차서")
			.param("documentNo", "PR-01").param("title", title).param("revisionNo", "1").param("validFrom", "2026-02-01").with(WRITER).with(csrf()))
			.andExpect(status().isCreated()).andExpect(jsonPath("$.revisions[0].title").value(title));
		// 뒤 개정의 초안을 먼저 올려 문서의 제목이 바뀌어도, 확정하는 개정의 제목이 들어간다.
		upload(packId, "절차서", "PR-01", "훗날의 제목", "9", "2026-09-01", "훗날의 글".getBytes(StandardCharsets.UTF_8), WRITER)
			.andExpect(status().isCreated());

		// 보기 권한만으로는 확정하지 못한다.
		confirm(id, "1", READER).andExpect(status().isForbidden());
		confirm(id, "1", WRITER).andExpect(status().isOk())
			.andExpect(jsonPath("$.editionId").value(packId + "|procedure-links|1"))
			.andExpect(jsonPath("$.editionCreated").value(true))
			// 문서의 행 하나와 연결의 행 둘이 변동이다. 건너뛴 행은 없다.
			.andExpect(jsonPath("$.changeCount").value(3))
			.andExpect(jsonPath("$.noticeCount").value(0))
			.andExpect(jsonPath("$.asOf").value("2026-02-01"))
			.andExpect(jsonPath("$.document.effectiveRevision.revisionNo").value("1"))
			.andExpect(jsonPath("$.revisions[0].status").value("CONFIRMED"))
			.andExpect(jsonPath("$.revisions[0].confirmedBy").value("doc-writer"))
			.andExpect(jsonPath("$.revisions[0].editionId").value(packId + "|procedure-links|1"));

		// 엔진에 문서가 개체로, 연결이 관계로 들어갔다: 시작일은 개정의 유효 시작일이다. 문서 모듈의 연결과 기간이 같다.
		assertThat(engineRelations(packId, "PR-01")).containsExactly("P-01 2026-02-01~", "P-02 2026-02-01~");
		assertThat(documentLinks(id)).isEqualTo(engineRelations(packId, "PR-01"));
		assertThat(new org.springframework.jdbc.core.JdbcTemplate(this.dataSource).queryForList("select attribute_name || '=' || value"
				+ " from attribute_value where pack_id = ? and entity_id = ? and valid_to is null order by 1", String.class, packId, id))
			.containsExactly("절차서개정=1", "절차서제목=" + title);
		// 그 판은 변경 묶음이다.
		assertThat(new org.springframework.jdbc.core.JdbcTemplate(this.dataSource).queryForObject("select kind from edition where"
				+ " pack_id = ? and input_source_id = 'procedure-links' and edition_no = 1", String.class, packId)).isEqualTo("PARTIAL");

		// 훗날의 초안은 거둔다 (그보다 앞선 날의 개정을 이어서 올린다).
		this.mvc.perform(post("/api/v1/document-revision-withdrawals").contentType(MediaType.APPLICATION_JSON)
			.content("{\"documentId\":\"" + id + "\",\"revisionNo\":\"9\"}").with(WRITER).with(csrf())).andExpect(status().isOk());
		// 확정한 개정은 다시 확정하지도, 연결을 고치지도 못한다.
		confirm(id, "1", WRITER).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_NOT_DRAFT"));
		this.mvc.perform(post("/api/v1/document-link-decisions").contentType(MediaType.APPLICATION_JSON)
			.content("{\"documentId\":\"" + id + "\",\"revisionNo\":\"1\",\"proposalNo\":1,\"decision\":\"REJECT\"}").with(WRITER).with(csrf()))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_NOT_DRAFT"));

		// 다음 개정: P-02 를 더는 가리키지 않고 P-03 을 새로 가리킨다. 제목도 바뀐다.
		upload(packId, "절차서", "PR-01", "고친 점검 절차서", "2", "2026-03-01", "사업 P-01 과 P-03 을 다룬다".getBytes(StandardCharsets.UTF_8), WRITER)
			.andExpect(status().isCreated());
		// 확인을 기다리는 제안이 남아 있으면 확정하지 않는다.
		org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(this.dataSource);
		jdbc.update("insert into document_link_proposal (document_id, revision_no, proposal_no, candidates, method, confidence, status)"
				+ " values (?, '2', 9, ?, 'NAME', 1, 'PROPOSED')", id, packId + "|의료사업|P-01\n" + packId + "|의료사업|P-02");
		confirm(id, "2", WRITER).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_LINKS_PENDING"));
		assertThat(engineRelations(packId, "PR-01")).containsExactly("P-01 2026-02-01~", "P-02 2026-02-01~");
		this.mvc.perform(post("/api/v1/document-link-decisions").contentType(MediaType.APPLICATION_JSON)
			.content("{\"documentId\":\"" + id + "\",\"revisionNo\":\"2\",\"proposalNo\":9,\"decision\":\"REJECT\"}").with(WRITER).with(csrf()))
			.andExpect(status().isOk());

		confirm(id, "2", WRITER).andExpect(status().isOk()).andExpect(jsonPath("$.editionId").value(packId + "|procedure-links|2"))
			.andExpect(jsonPath("$.document.effectiveRevision.revisionNo").value("2"))
			.andExpect(jsonPath("$.document.effectiveRevision.title").value("고친 점검 절차서"))
			// 문서의 행 (제목과 개정 번호), 끝난 연결, 새 연결이 변동이다. 이어지는 연결은 변동이 아니다.
			.andExpect(jsonPath("$.changeCount").value(3)).andExpect(jsonPath("$.noticeCount").value(0));
		assertThat(jdbc.queryForList("select value || ' ' || valid_from || '~' || coalesce(valid_to::text, '') from attribute_value where"
				+ " pack_id = ? and entity_id = ? and attribute_name = '절차서제목' order by valid_from", String.class, packId, id))
			.containsExactly(title + " 2026-02-01~2026-03-01", "고친 점검 절차서 2026-03-01~");
		// 이어지는 관계는 그대로, 끝난 관계는 새 개정의 유효 시작일이 종료일 (지우지 않는다), 새 관계는 그 날부터.
		assertThat(engineRelations(packId, "PR-01")).containsExactly("P-01 2026-02-01~", "P-02 2026-02-01~2026-03-01", "P-03 2026-03-01~");
		assertThat(documentLinks(id)).isEqualTo(engineRelations(packId, "PR-01"));

		// 다른 문서: 그 입력 자료의 마지막 판 (2026-03-01)보다 앞선 날의 개정은 확정하지 못하고 초안으로 남는다.
		String other = packId + "|절차서|PR-02";
		upload(packId, "절차서", "PR-02", "둘째 절차서", "1", "2026-02-15", "사업 P-02 를 다룬다".getBytes(StandardCharsets.UTF_8), WRITER)
			.andExpect(status().isCreated());
		confirm(other, "1", WRITER).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("EDITION_REJECTED"))
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("초안으로 남았습니다")));
		this.mvc.perform(get("/api/v1/document").param("documentId", other).with(READER))
			.andExpect(jsonPath("$.revisions[0].status").value("DRAFT"));
		assertThat(engineRelations(packId, "PR-02")).isEmpty();
		// 첫 문서의 것은 그대로다: 다른 문서의 확정이 건드리지 않는다.
		assertThat(engineRelations(packId, "PR-01")).hasSize(3);

		// 연결이 하나도 없는 개정도 확정한다 (대표가 정했다): 문서 개체만 들어간다.
		String empty = packId + "|절차서|PR-03";
		upload(packId, "절차서", "PR-03", "가리키는 것이 없는 절차서", "1", "2026-04-01", "아무 사업도 적지 않은 글".getBytes(StandardCharsets.UTF_8), WRITER)
			.andExpect(status().isCreated());
		confirm(empty, "1", WRITER).andExpect(status().isOk()).andExpect(jsonPath("$.editionId").value(packId + "|procedure-links|3"));
		assertThat(engineRelations(packId, "PR-03")).isEmpty();
		assertThat(jdbc.queryForObject("select count(*) from entity where id = ?", Integer.class, empty)).isEqualTo(1);
		// 앞 개정이 가리키던 것을 모두 놓는 개정: 관계가 모두 그 날로 끝난다.
		upload(packId, "절차서", "PR-01", "고친 점검 절차서", "3", "2026-05-01", "이제 아무 사업도 다루지 않는다".getBytes(StandardCharsets.UTF_8), WRITER)
			.andExpect(status().isCreated());
		confirm(id, "3", WRITER).andExpect(status().isOk());
		assertThat(engineRelations(packId, "PR-01")).containsExactly("P-01 2026-02-01~2026-05-01", "P-02 2026-02-01~2026-03-01",
				"P-03 2026-03-01~2026-05-01");
		assertThat(documentLinks(id)).isEqualTo(engineRelations(packId, "PR-01"));

		// 틀린 요청과 감사 기록.
		confirm(id, "없는-개정", WRITER).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_NOT_FOUND"));
		this.mvc.perform(post("/api/v1/document-revision-confirmations").contentType(MediaType.APPLICATION_JSON).content("{}").with(WRITER)
			.with(csrf())).andExpect(status().isBadRequest()).andExpect(jsonPath("$.field").value("documentId"));
		this.mvc.perform(post("/api/v1/document-revision-confirmations").contentType(MediaType.APPLICATION_JSON)
			.content("{\"documentId\":\"" + id + "\",\"revisionNo\":\"1\"}").with(csrf())).andExpect(status().isUnauthorized());
		assertThat(this.audit.page(new AuditFilter("doc-writer", "confirmDocumentRevision", null, null, null, null), 0, 20).records())
			.anySatisfy(row -> assertThat(row.detail()).contains("editionId=" + packId + "|procedure-links|2").contains("editionCreated=true"));
	}

	@Test
	void 앞_개정과_제목도_연결도_같은_개정은_판을_만들지_않고_그_문서의_앞_개정의_판을_적는다() throws Exception {
		String packId = "doc-api-same";
		assertThat(declaredWith(packId, mappingWithoutRevision(packId), declarationWithoutRevision(packId))).isEmpty();
		this.processing.submit(packId, "program", "program-v1.csv", Files.readAllBytes(PackCopies.SOURCE.resolve("data/program-v1.csv")),
				java.time.LocalDate.parse("2026-01-01"));
		String id = packId + "|절차서|PR-01";
		byte[] text = "사업 P-01 을 다룬다".getBytes(StandardCharsets.UTF_8);
		upload(packId, "절차서", "PR-01", "같은 제목", "1", "2026-02-01", text, WRITER).andExpect(status().isCreated());
		confirm(id, "1", WRITER).andExpect(status().isOk()).andExpect(jsonPath("$.editionId").value(packId + "|procedure-links|1"));
		// 그 사이에 다른 문서가 그 입력 자료의 판을 만든다.
		upload(packId, "절차서", "PR-02", "다른 문서", "1", "2026-02-10", "사업 P-02 를 다룬다".getBytes(StandardCharsets.UTF_8), WRITER)
			.andExpect(status().isCreated());
		confirm(packId + "|절차서|PR-02", "1", WRITER).andExpect(status().isOk())
			.andExpect(jsonPath("$.editionId").value(packId + "|procedure-links|2"));

		upload(packId, "절차서", "PR-01", "같은 제목", "2", "2026-03-01", text, WRITER).andExpect(status().isCreated());
		upload(packId, "절차서", "PR-01", "같은 제목", "3", "2026-04-01", text, WRITER).andExpect(status().isCreated());
		// 뒤의 개정을 먼저 확정한다: 바꾸는 것이 없어 판이 생기지 않고, 적는 판은 이 문서의 앞 개정의 것이다 (다른 문서의 것이 아니다).
		confirm(id, "3", WRITER).andExpect(status().isOk()).andExpect(jsonPath("$.editionCreated").value(false))
			.andExpect(jsonPath("$.changeCount").value(0)).andExpect(jsonPath("$.editionId").value(packId + "|procedure-links|1"))
			.andExpect(jsonPath("$.document.effectiveRevision.revisionNo").value("3"));
		assertThat(engineRelations(packId, "PR-01")).containsExactly("P-01 2026-02-01~");
		assertThat(documentLinks(id)).isEqualTo(engineRelations(packId, "PR-01"));
		// 그 뒤에 앞선 날의 개정은 확정하지 못한다: 연결의 기간이 거꾸로 닫히지 않는다.
		confirm(id, "2", WRITER).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_REVISION_OUT_OF_ORDER"));
		assertThat(documentLinks(id)).containsExactly("P-01 2026-02-01~");
	}

	// ── 카드 M-07: 검색, 상세의 연결, 낡은 문서 (기능 6-6. D3 8-1절) ─────────────────────────────────────

	@Test
	void 가리키는_개체가_개정의_유효_시작일_뒤에_바뀌면_그_날부터_낡았고_근거가_붙으며_새_개정을_확정하면_다시_본다() throws Exception {
		String packId = "doc-api-stale";
		Path copy = declared(packId, text -> text);
		this.processing.submit(packId, "program", "program-v1.csv", Files.readAllBytes(copy.resolve("data/program-v1.csv")),
				java.time.LocalDate.parse("2026-01-01"));
		String id = packId + "|절차서|PR-01";
		String other = packId + "|절차서|PR-02";
		upload(packId, "절차서", "PR-01", "첫 절차서", "1", "2026-02-01", "사업 P-01 과 P-03 을 다룬다".getBytes(StandardCharsets.UTF_8), WRITER)
			.andExpect(status().isCreated());
		upload(packId, "절차서", "PR-02", "둘째 절차서", "1", "2026-02-01", "사업 P-02 만 다룬다".getBytes(StandardCharsets.UTF_8), WRITER)
			.andExpect(status().isCreated());
		// 확정하기 전에는 연결도 없고 낡지도 않았다.
		this.mvc.perform(get("/api/v1/document").param("documentId", id).param("asOf", "2026-12-31").with(READER))
			.andExpect(jsonPath("$.links.length()").value(0)).andExpect(jsonPath("$.stale").value(false))
			.andExpect(jsonPath("$.document.linkCount").value(0));
		confirm(id, "1", WRITER).andExpect(status().isOk());
		confirm(other, "1", WRITER).andExpect(status().isOk());

		// 상세: 그 날 유효한 개정의 연결이 개체의 식별자 순으로, 근거 위치와 함께 보인다.
		this.mvc.perform(get("/api/v1/document").param("documentId", id).param("asOf", "2026-02-15").with(READER)).andExpect(status().isOk())
			.andExpect(jsonPath("$.links.length()").value(2))
			.andExpect(jsonPath("$.links[0].entityId").value(packId + "|의료사업|P-01"))
			.andExpect(jsonPath("$.links[0].entityType").value("의료사업")).andExpect(jsonPath("$.links[0].entityKey").value("P-01"))
			.andExpect(jsonPath("$.links[0].method").value("IDENTIFIER")).andExpect(jsonPath("$.links[0].matchedText").value("P-01"))
			.andExpect(jsonPath("$.links[0].fragmentSeq").value(1)).andExpect(jsonPath("$.links[0].masked").value(false))
			.andExpect(jsonPath("$.links[1].entityKey").value("P-03"))
			.andExpect(jsonPath("$.document.linkCount").value(2))
			.andExpect(jsonPath("$.stale").value(false)).andExpect(jsonPath("$.staleReasons.length()").value(0));
		// 유효한 개정이 없는 날에는 연결이 없다.
		this.mvc.perform(get("/api/v1/document").param("documentId", id).param("asOf", "2026-01-31").with(READER))
			.andExpect(jsonPath("$.links.length()").value(0)).andExpect(jsonPath("$.stale").value(false));

		// 가리키는 개체의 값이 바뀐다 (2026-03-01: P-01 의 목표 인원, P-03 의 운영 여부. P-02 는 그대로다).
		this.processing.submit(packId, "program", "program-v2.csv", Files.readAllBytes(copy.resolve("data/program-v2.csv")),
				java.time.LocalDate.parse("2026-03-01"));

		// 그 날부터 낡았다 (시작일 포함). 그 앞의 날로 물으면 낡지 않았다. 근거는 바뀐 날, 개체, 이름의 순이다.
		this.mvc.perform(get("/api/v1/document").param("documentId", id).param("asOf", "2026-02-28").with(READER))
			.andExpect(jsonPath("$.stale").value(false));
		String stale = body(this.mvc.perform(get("/api/v1/document").param("documentId", id).param("asOf", "2026-03-01").with(READER))
			.andExpect(status().isOk()).andExpect(jsonPath("$.stale").value(true)).andExpect(jsonPath("$.document.stale").value(true))
			.andExpect(jsonPath("$.staleReasonTotal").value(4))
			.andExpect(jsonPath("$.staleReasons[0].changedOn").value("2026-03-01"))
			.andExpect(jsonPath("$.staleReasons[0].entityId").value(packId + "|의료사업|P-01"))
			.andExpect(jsonPath("$.staleReasons[0].kind").value("ATTRIBUTE"))
			.andExpect(jsonPath("$.staleReasons[0].name").value("연간목표인원"))
			.andExpect(jsonPath("$.staleReasons[0].change").value("ENDED"))
			.andExpect(jsonPath("$.staleReasons[1].change").value("STARTED"))
			.andExpect(jsonPath("$.staleReasons[2].entityId").value(packId + "|의료사업|P-03"))
			.andExpect(jsonPath("$.staleReasons[2].name").value("운영여부")));
		// 근거에 값은 없다 (이름과 날짜만). 두 번 물어도 같다.
		assertThat(stale).doesNotContain("1,500").doesNotContain("1500");
		assertThat(body(this.mvc.perform(get("/api/v1/document").param("documentId", id).param("asOf", "2026-03-01").with(READER))))
			.isEqualTo(stale);
		// 바뀌지 않은 개체만 가리키는 문서는 낡지 않았다. 문서가 개체를 가리키는 관계 (문서 통합이 넣은 것)는 세지 않는다.
		this.mvc.perform(get("/api/v1/document").param("documentId", other).param("asOf", "2026-12-31").with(READER))
			.andExpect(jsonPath("$.stale").value(false));

		// 목록: 낡았는가와 연결의 수가 보이고, 낡은 것만 (또는 낡지 않은 것만) 거른다.
		this.mvc.perform(get("/api/v1/documents").param("packId", packId).param("asOf", "2026-03-15").with(READER)).andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.documents[0].documentNo").value("PR-01"))
			.andExpect(jsonPath("$.documents[0].stale").value(true)).andExpect(jsonPath("$.documents[0].linkCount").value(2))
			.andExpect(jsonPath("$.documents[1].stale").value(false)).andExpect(jsonPath("$.documents[1].linkCount").value(1));
		this.mvc.perform(get("/api/v1/documents").param("packId", packId).param("asOf", "2026-03-15").param("stale", "true").with(READER))
			.andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.documents[0].documentNo").value("PR-01"));
		this.mvc.perform(get("/api/v1/documents").param("packId", packId).param("asOf", "2026-03-15").param("stale", "false").with(READER))
			.andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.documents[0].documentNo").value("PR-02"));
		this.mvc.perform(get("/api/v1/documents").param("packId", packId).param("asOf", "2026-02-15").param("stale", "true").with(READER))
			.andExpect(jsonPath("$.total").value(0));
		this.mvc.perform(get("/api/v1/documents").param("packId", packId).param("stale", "true").param("offset", "1").with(READER))
			.andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.documents.length()").value(0));
		this.mvc.perform(get("/api/v1/documents").param("packId", packId).param("stale", "어쩌면").with(READER))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.field").value("stale"));

		// 다른 문서가 같은 개체를 뒤에 가리키게 된 것은 세지 않는다 (문서 통합이 넣은 관계다): PR-02 는 P-02 를 가리키고,
		// 셋째 문서가 2026-03-05 부터 P-02 를 가리켜도 PR-02 는 낡지 않았다.
		upload(packId, "절차서", "PR-03", "셋째 절차서", "1", "2026-03-05", "사업 P-02 를 다룬다".getBytes(StandardCharsets.UTF_8), WRITER)
			.andExpect(status().isCreated());
		confirm(packId + "|절차서|PR-03", "1", WRITER).andExpect(status().isOk());
		this.mvc.perform(get("/api/v1/document").param("documentId", other).param("asOf", "2026-03-31").with(READER))
			.andExpect(jsonPath("$.stale").value(false)).andExpect(jsonPath("$.staleReasonTotal").value(0));
		// 가리키는 개체의 관계가 바뀌어도 낡는다: 2026-03-10 부터 기관들이 사업에 참여한다 (가리키는 개체는 그 관계의 도착이다).
		this.processing.submit(packId, "partner-health", "partner-health-v1.csv", Files.readAllBytes(copy.resolve("data/partner-health-v1.csv")),
				java.time.LocalDate.parse("2026-03-10"));
		this.mvc.perform(get("/api/v1/document").param("documentId", other).param("asOf", "2026-03-09").with(READER))
			.andExpect(jsonPath("$.stale").value(false));
		this.mvc.perform(get("/api/v1/document").param("documentId", other).param("asOf", "2026-03-10").with(READER))
			.andExpect(jsonPath("$.stale").value(true)).andExpect(jsonPath("$.staleReasonTotal").value(1))
			.andExpect(jsonPath("$.staleReasons[0].changedOn").value("2026-03-10"))
			.andExpect(jsonPath("$.staleReasons[0].entityId").value(packId + "|의료사업|P-02"))
			.andExpect(jsonPath("$.staleReasons[0].kind").value("RELATION")).andExpect(jsonPath("$.staleReasons[0].name").value("사업참여"))
			.andExpect(jsonPath("$.staleReasons[0].change").value("STARTED"));
		// 개정의 유효 시작일 당일에 바뀐 것은 그 개정이 본 것이다: 셋째 문서 (2026-03-05)는 03-10 의 관계로만 낡는다.
		// 2026-03-10 에 시작하는 개정은 그 날의 관계를 본 것이라 낡지 않았다.
		upload(packId, "절차서", "PR-04", "넷째 절차서", "1", "2026-03-10", "사업 P-02 를 다룬다".getBytes(StandardCharsets.UTF_8), WRITER)
			.andExpect(status().isCreated());
		confirm(packId + "|절차서|PR-04", "1", WRITER).andExpect(status().isOk());
		this.mvc.perform(get("/api/v1/document").param("documentId", packId + "|절차서|PR-04").param("asOf", "2026-12-31").with(READER))
			.andExpect(jsonPath("$.document.linkCount").value(1)).andExpect(jsonPath("$.stale").value(false));
		// 조회 시점이 개정의 유효 시작일과 같으면 낡을 것이 없다.
		this.mvc.perform(get("/api/v1/document").param("documentId", id).param("asOf", "2026-02-01").with(READER))
			.andExpect(jsonPath("$.stale").value(false));
		// 목록의 답은 문서 여럿이 같은 개체를 가리켜도 문서마다 맞다.
		this.mvc.perform(get("/api/v1/documents").param("packId", packId).param("asOf", "2026-03-31").param("stale", "true").with(READER))
			.andExpect(jsonPath("$.total").value(3)).andExpect(jsonPath("$.documents[0].documentNo").value("PR-01"))
			.andExpect(jsonPath("$.documents[1].documentNo").value("PR-02")).andExpect(jsonPath("$.documents[2].documentNo").value("PR-03"));

		// 새 개정을 확정하면 그 개정의 유효 시작일부터는 그 개정으로 다시 본다: 그 날까지 바뀐 것은 그 개정이 본 것이다.
		upload(packId, "절차서", "PR-01", "첫 절차서", "2", "2026-04-01", "사업 P-01 과 P-03 을 다시 봤다".getBytes(StandardCharsets.UTF_8), WRITER)
			.andExpect(status().isCreated());
		confirm(id, "2", WRITER).andExpect(status().isOk());
		this.mvc.perform(get("/api/v1/document").param("documentId", id).param("asOf", "2026-04-15").with(READER))
			.andExpect(jsonPath("$.stale").value(false)).andExpect(jsonPath("$.document.effectiveRevision.revisionNo").value("2"));
		// 앞의 날로 물으면 그 날의 답 그대로다.
		this.mvc.perform(get("/api/v1/document").param("documentId", id).param("asOf", "2026-03-15").with(READER))
			.andExpect(jsonPath("$.stale").value(true)).andExpect(jsonPath("$.document.effectiveRevision.revisionNo").value("1"));
	}

	@Test
	void 조각의_글에서_글자로_찾으면_조회_시점에_유효한_개정의_것만_문서_번호와_조각의_차례로_나온다() throws Exception {
		String packId = "doc-api-search";
		declared(packId, text -> text);
		upload(packId, "절차서", "PR-02", "둘째 절차서", "1", "2026-02-01", "둘째 문서도 Alpha 점검을 한다".getBytes(StandardCharsets.UTF_8), WRITER)
			.andExpect(status().isCreated());
		upload(packId, "절차서", "PR-01", "첫 절차서", "1", "2026-02-01", ("머리말\n\n" + "가".repeat(100) + " alpha 점검 " + "나".repeat(100)
				+ "\n\n맺음말의 ALPHA").getBytes(StandardCharsets.UTF_8), WRITER).andExpect(status().isCreated());
		// 확정하지 않은 개정의 글은 찾지 않는다.
		this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", "alpha").with(READER)).andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(0));
		confirm(packId + "|절차서|PR-01", "1", WRITER).andExpect(status().isOk());
		confirm(packId + "|절차서|PR-02", "1", WRITER).andExpect(status().isOk());
		// 뒤 개정의 초안이 문서의 제목을 바꿔도, 검색의 제목은 조회 시점에 유효한 개정의 것이다.
		upload(packId, "절차서", "PR-02", "훗날의 제목", "2", "2026-09-01", "훗날의 글".getBytes(StandardCharsets.UTF_8), WRITER)
			.andExpect(status().isCreated());
		// 풀어 쓴 한글 (NFD)로 적힌 원문도 모아 쓴 글자로 찾는다. 찾을 글자를 풀어 써도 같다.
		upload(packId, "절차서", "PR-09", "풀어 쓴 글", "1", "2026-02-01",
				java.text.Normalizer.normalize("감염병 대응 절차", java.text.Normalizer.Form.NFD).getBytes(StandardCharsets.UTF_8), WRITER)
			.andExpect(status().isCreated());
		confirm(packId + "|절차서|PR-09", "1", WRITER).andExpect(status().isOk());
		this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", "감염병").param("asOf", "2026-02-15").with(READER))
			.andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.hits[0].snippet").value("감염병 대응 절차"));
		this.mvc.perform(get("/api/v1/document-search").param("packId", packId)
			.param("q", java.text.Normalizer.normalize("감염병", java.text.Normalizer.Form.NFD)).param("asOf", "2026-02-15").with(READER))
			.andExpect(jsonPath("$.total").value(1));

		String found = body(this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", " Alpha ").param("asOf", "2026-02-15")
			.with(READER)).andExpect(status().isOk()).andExpect(jsonPath("$.q").value("Alpha")).andExpect(jsonPath("$.asOf").value("2026-02-15"))
			.andExpect(jsonPath("$.total").value(3))
			.andExpect(jsonPath("$.hits[0].documentNo").value("PR-01")).andExpect(jsonPath("$.hits[0].fragmentSeq").value(2))
			.andExpect(jsonPath("$.hits[0].revisionNo").value("1")).andExpect(jsonPath("$.hits[0].locator").value("줄 3"))
			.andExpect(jsonPath("$.hits[1].documentNo").value("PR-01")).andExpect(jsonPath("$.hits[1].fragmentSeq").value(3))
			.andExpect(jsonPath("$.hits[2].documentNo").value("PR-02")).andExpect(jsonPath("$.hits[2].title").value("둘째 절차서")));
		// 앞뒤 글은 맞은 곳의 앞뒤 60자다. 자리는 그 조각의 글에서의 자리다.
		String snippet = JsonPath.read(found, "$.hits[0].snippet");
		int snippetStart = JsonPath.<Integer>read(found, "$.hits[0].snippetStart");
		int matchStart = JsonPath.<Integer>read(found, "$.hits[0].matchStart");
		int matchEnd = JsonPath.<Integer>read(found, "$.hits[0].matchEnd");
		assertThat(snippet).hasSize(60 + 5 + 60).startsWith("가").endsWith("나");
		assertThat(snippet.substring(matchStart - snippetStart, matchEnd - snippetStart)).isEqualTo("alpha");
		assertThat(matchStart).isEqualTo(101);
		// 두 번 물어도 같다. 나눠 준다. 유효한 개정이 없는 날에는 없다.
		assertThat(body(this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", "Alpha").param("asOf", "2026-02-15")
			.with(READER)))).isEqualTo(found);
		this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", "alpha").param("offset", "2").param("limit", "5")
			.with(READER)).andExpect(jsonPath("$.total").value(3)).andExpect(jsonPath("$.hits.length()").value(1))
			.andExpect(jsonPath("$.hits[0].documentNo").value("PR-02"));
		this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", "alpha").param("asOf", "2026-01-31").with(READER))
			.andExpect(jsonPath("$.total").value(0));
		this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", "alpha").param("documentType", "없는유형").with(READER))
			.andExpect(jsonPath("$.total").value(0));
		// 틀린 요청, 권한, 감사 기록 (찾은 글자는 남기지 않는다).
		this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", "  ").with(READER)).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field").value("q"));
		this.mvc.perform(get("/api/v1/document-search").param("packId", packId).with(READER)).andExpect(status().isBadRequest());
		this.mvc.perform(get("/api/v1/document-search").param("q", "alpha").with(READER)).andExpect(status().isBadRequest());
		this.mvc.perform(get("/api/v1/document-search").param("packId", packId).param("q", "alpha")).andExpect(status().isUnauthorized());
		assertThat(this.audit.page(new AuditFilter("doc-reader", "searchDocuments", null, null, null, null), 0, 20).records())
			.isNotEmpty().allSatisfy(row -> assertThat(String.valueOf(row.detail())).doesNotContainIgnoringCase("alpha"));
		// 켜져 있는지는 내 정보의 답에 있다.
		this.mvc.perform(get("/api/v1/session").with(READER)).andExpect(status().isOk()).andExpect(jsonPath("$.documentsEnabled").value(true));
	}

	@Test
	void 확정된_연결의_표를_읽을_수_없는_매핑의_선언은_받지_않는다() throws Exception {
		String packId = "doc-api-layout";
		Path copy = declared(packId, text -> text);
		com.altumlab.tabnit.pack.PackDefinition definition = this.definitions.find(packId).orElseThrow();
		com.altumlab.tabnit.document.DocumentBinding good = this.bindings.required(definition, "절차서");
		assertThat(DocumentBindings.check(good, definition)).isEmpty();
		DocumentBindings.Layout layout = DocumentBindings.layout(good, definition);
		assertThat(layout.headers()).containsExactly("항목", "절차서번호", "제목", "개정", "사업코드");
		assertThat(layout.itemColumn()).isEqualTo("항목");
		assertThat(layout.targetColumns()).containsExactly(java.util.Map.entry("의료사업", "사업코드"));

		// 주 개체가 문서 유형이 아닌 입력 자료, 없는 입력 자료.
		java.util.function.Function<String, List<String>> problems = source -> DocumentBindings
			.check(new com.altumlab.tabnit.document.DocumentBinding(good.documentType(), source, good.titleProperty(), good.revisionProperty(),
					good.targets()), definition)
			.stream().map(com.altumlab.tabnit.document.BindingInvalidException.Problem::message).toList();
		assertThat(problems.apply("guideline-program")).anyMatch(message -> message.contains("주 개체"));
		assertThat(problems.apply("없는-자료")).anyMatch(message -> message.contains("매핑에 없는"));

		// 매핑이 표에 없는 것을 읽으면 받지 않는다: 확정마다 판 올리기가 거부하거나 행을 건너뛰게 된다.
		assertThat(declaredWith("doc-api-layout-a", mapping("doc-api-layout-a").replace("\"사업코드\" )", "\"사업코드\" \"비고\" )"),
				declaration("doc-api-layout-a"))).anyMatch(message -> message.contains("\"비고\""));
		assertThat(declaredWith("doc-api-layout-b", mapping("doc-api-layout-b").replace("tabnit:itemKeyColumns ( \"항목\" )",
				"tabnit:itemKeyColumns ( \"절차서번호\" )"), declaration("doc-api-layout-b"))).anyMatch(message -> message.contains("항목의 키"));
		// 선언에 없는 속성을 읽는 매핑 (개정 번호를 선언하지 않았는데 매핑은 읽는다).
		assertThat(declaredWith("doc-api-layout-c", mapping("doc-api-layout-c"), declarationWithoutRevision("doc-api-layout-c")))
			.anyMatch(message -> message.contains("선언에 없는 속성 절차서개정"));
		// 선언한 개정 번호의 속성을 읽지 않는 매핑.
		assertThat(declaredWith("doc-api-layout-d", mappingWithoutRevision("doc-api-layout-d"), declaration("doc-api-layout-d")))
			.anyMatch(message -> message.contains("절차서개정") && message.contains("읽지 않습니다"));
		// 맞는 짝은 알림이 없다.
		assertThat(declaredWith("doc-api-layout-e", mappingWithoutRevision("doc-api-layout-e"), declarationWithoutRevision("doc-api-layout-e")))
			.isEmpty();
		assertThat(copy).exists();
	}

	@Test
	void 보관한_원문이_달라지면_내려_주지_않고_그렇다고_알린다() throws Exception {
		String packId = "doc-api-missing";
		declared(packId, text -> text);
		byte[] content = "달라질 원문의 글 (doc-api-missing)".getBytes(StandardCharsets.UTF_8);
		upload(packId, "절차서", "PR-01", "절차서", "1", "2026-02-01", content, WRITER).andExpect(status().isCreated());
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

		this.mvc.perform(get("/api/v1/document-file").param("documentId", packId + "|절차서|PR-01").param("revisionNo", "1").with(READER))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_FILE_MISSING"));
	}
}
