package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditFilter;
import com.altumlab.tabnit.common.AuditLog;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 카드 I-12 수용 기준 (합격 기준 1-6, D7 9절 "데이터 계약", D2 AD-578, AD-580): 제품의 API 규격을 보고 내려받는다. 올린
 * 규격과 견줘 필드를 더한 것은 통과, 뺀 것은 경고와 영향 목록 (그 주소를 부르는 화면, 그 필드를 열로 읽는 Pack 의 매핑)을
 * 낸다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ApiContractApiTests {

	private static final RequestPostProcessor READER = user("ac-reader").roles("FIELD_OFFICER");

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	AuditLog audit;

	@TempDir
	Path temp;

	MockMvc mvc;

	String product;

	@BeforeEach
	void setUp() throws Exception {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		this.product = Files.readString(Path.of("../../docs/api/openapi.yaml"), StandardCharsets.UTF_8);
	}

	@Test
	void 제품의_규격의_주소를_보고_파일을_내려받으면_저장소의_규격_그대로다() throws Exception {
		String overview = this.mvc.perform(get("/api/v1/api-contract").with(READER)).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		assertThat(JsonPath.<Integer>read(overview, "$.operationCount")).isGreaterThan(50)
			.isEqualTo(JsonPath.<List<Object>>read(overview, "$.operations").size());
		assertThat(JsonPath.<List<String>>read(overview, "$.operations[*].operationId")).contains("compareApiContract", "getRelationsAsOf")
			.doesNotHaveDuplicates();
		// 주소는 경로, 메서드의 차례다.
		List<String> paths = JsonPath.read(overview, "$.operations[*].path");
		assertThat(paths).isSorted();

		byte[] file = this.mvc.perform(get("/api/v1/api-contract-file").with(READER)).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsByteArray();
		assertThat(new String(file, StandardCharsets.UTF_8)).isEqualTo(this.product);
		// 로그인하지 않으면 보지 못한다.
		this.mvc.perform(get("/api/v1/api-contract")).andExpect(status().isUnauthorized());
	}

	@Test
	void 응답에_필드를_더한_규격은_통과이고_뺀_규격은_경고와_그_주소를_부르는_화면을_낸다() throws Exception {
		// 같은 규격: 바뀐 것이 없다.
		compare(this.product, null).andExpect(status().isOk())
			.andExpect(jsonPath("$.verdict").value("PASS"))
			.andExpect(jsonPath("$.comparedWith").value("PRODUCT"))
			.andExpect(jsonPath("$.changeCount").value(0));

		// 감사 기록의 검증의 답에 필드를 하나 더한다.
		String marker = "        firstSignedId:\n";
		assertThat(this.product).contains(marker);
		String added = this.product.replace(marker, "        addedByTest:\n          type: string\n" + marker);
		compare(added, null).andExpect(status().isOk())
			.andExpect(jsonPath("$.verdict").value("PASS"))
			.andExpect(jsonPath("$.breakingCount").value(0))
			.andExpect(jsonPath("$.changes[0].kind").value("RESPONSE_FIELD_ADDED"))
			.andExpect(jsonPath("$.changes[0].path").value("/api/v1/audit-chain-check"))
			.andExpect(jsonPath("$.changes[0].field").value("addedByTest"))
			.andExpect(jsonPath("$.screens").isEmpty())
			.andExpect(jsonPath("$.packs").isEmpty());

		// 그 필드를 뺀다 (이름을 바꾼다): 경고이고, 그 주소를 부르는 화면 (감사 기록)이 영향에 나온다.
		String removed = this.product.replace(marker, "        renamedByTest:\n");
		String answer = compare(removed, null).andExpect(status().isOk())
			.andExpect(jsonPath("$.verdict").value("WARNING"))
			.andExpect(jsonPath("$.breakingCount").value(1))
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		assertThat(JsonPath.<List<String>>read(answer, "$.changes[?(@.breaking == true)].kind")).containsExactly("RESPONSE_FIELD_REMOVED");
		assertThat(JsonPath.<List<String>>read(answer, "$.changes[?(@.breaking == true)].field")).containsExactly("firstSignedId");
		assertThat(JsonPath.<List<String>>read(answer, "$.changes[?(@.breaking == true)].message")).allSatisfy(
				message -> assertThat(message).contains("GET /api/v1/audit-chain-check").contains("firstSignedId").contains("뺐습니다"));
		assertThat(JsonPath.<List<String>>read(answer, "$.screens[*].label")).containsExactly("감사 기록");
		assertThat(JsonPath.<List<String>>read(answer, "$.screens[0].operations[*].path")).containsExactly("/api/v1/audit-chain-check");
		// 두 번 견줘도 같다.
		assertThat(compare(removed, null).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).isEqualTo(answer);
		// 판정이 감사 기록에 남는다.
		assertThat(this.audit.page(new AuditFilter("ac-reader", "compareApiContract", null, null, null, null), 0, 3).records())
			.anySatisfy(row -> assertThat(row.detail()).contains("verdict=WARNING").contains("comparedWith=PRODUCT").contains("breaking=1")
				// 무엇을 견줬는지: 올린 파일의 지문 (16진 64자)과 규격의 버전 (카드 T-13).
				.containsPattern("afterSha256=[0-9a-f]{64}").contains("afterVersion="));
	}

	@Test
	void 빠진_필드를_열로_읽는_Pack_의_매핑을_꼽는다_적은_매핑은_그_주소의_것만_적지_않은_매핑은_이름이_같은_것을() throws Exception {
		// 지침의 입력 자료가 밖의 주소 listGuidelines 에서 온다고 적은 Pack 과, 적지 않은 Pack.
		PackCopies.load(this.dataSource, this.temp, "ac-declared", text -> text.replace("tabnit:inputSourceId \"guideline\" ;",
				"tabnit:inputSourceId \"guideline\" ;\n    tabnit:contractOperation \"listGuidelines\" ;"));
		PackCopies.load(this.dataSource, this.temp, "ac-plain", text -> text);
		this.mvc.perform(get("/api/v1/pack-definition").param("packId", "ac-declared").with(READER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.inputSources[?(@.inputSourceId == 'guideline')].contractOperation").value("listGuidelines"));

		// 밖의 시스템의 규격 두 판: 뒤의 판이 지침의 목록의 응답에서 점검주기일을 뺐고, 다른 주소에서도 같은 이름의 필드를 뺐다.
		String before = """
				openapi: 3.0.3
				info: { title: 지어낸 밖의 규격, version: '1' }
				paths:
				  /guidelines:
				    get:
				      operationId: listGuidelines
				      responses:
				        '200':
				          description: 됨
				          content:
				            application/json:
				              schema:
				                type: array
				                items:
				                  type: object
				                  properties:
				                    지침번호: { type: string }
				                    제목: { type: string }
				                    점검주기일: { type: integer }
				  /others:
				    get:
				      operationId: listOthers
				      responses:
				        '200':
				          description: 됨
				          content:
				            application/json:
				              schema:
				                type: object
				                properties:
				                  점검주기일: { type: integer }
				""";
		String after = before.replace("                    점검주기일: { type: integer }\n", "").replace("                  점검주기일: { type: integer }\n",
				"                  다른것: { type: integer }\n");

		String answer = compare(after, before).andExpect(status().isOk())
			.andExpect(jsonPath("$.verdict").value("WARNING"))
			.andExpect(jsonPath("$.comparedWith").value("UPLOADED"))
			.andExpect(jsonPath("$.beforeVersion").value("1"))
			// 올린 두 규격은 제품의 화면이 부르는 것이 아니다.
			.andExpect(jsonPath("$.screens").isEmpty())
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		// 적은 매핑: 그 주소 (listGuidelines)의 것만. 다른 주소의 같은 이름의 필드로는 꼽히지 않는다.
		assertThat(JsonPath.<List<String>>read(answer, "$.packs[?(@.packId == 'ac-declared')].operationId")).containsExactly("listGuidelines");
		assertThat(JsonPath.<List<Boolean>>read(answer, "$.packs[?(@.packId == 'ac-declared')].declared")).containsExactly(true);
		assertThat(JsonPath.<List<String>>read(answer, "$.packs[?(@.packId == 'ac-declared')].column")).containsExactly("점검주기일");
		assertThat(JsonPath.<List<List<String>>>read(answer, "$.packs[?(@.packId == 'ac-declared')].attributes"))
			.containsExactly(List.of("점검주기일"));
		assertThat(JsonPath.<List<String>>read(answer, "$.packs[?(@.packId == 'ac-declared')].inputSourceId")).containsExactly("guideline");
		// 적지 않은 매핑: 이름이 같은 것을 주소마다 꼽고, 이름으로 꼽았다고 알린다.
		assertThat(JsonPath.<List<String>>read(answer, "$.packs[?(@.packId == 'ac-plain')].operationId"))
			.containsExactly("listGuidelines", "listOthers");
		assertThat(JsonPath.<List<Boolean>>read(answer, "$.packs[?(@.packId == 'ac-plain')].declared")).containsOnly(false);

		assertThat(JsonPath.<List<String>>read(answer, "$.packs[?(@.packId == 'ac-declared')].path")).containsExactly("/guidelines");
		// 제품의 규격과 견줄 때는 적지 않은 매핑을 이름으로 꼽지 않는다: Pack 의 입력 자료는 제품의 API 에서 오지 않는다.
		// 제품의 응답에서 Pack 의 열과 이름이 같은 필드 (label)를 빼도 Pack 은 꼽히지 않는다.
		String label = "        label:\n";
		assertThat(this.product.indexOf(label)).isPositive();
		String withoutLabel = this.product.substring(0, this.product.indexOf(label)) + "        labelRenamed:\n"
				+ this.product.substring(this.product.indexOf(label) + label.length());
		compare(withoutLabel, null).andExpect(status().isOk())
			.andExpect(jsonPath("$.verdict").value("WARNING"))
			.andExpect(jsonPath("$.packs").isEmpty());

		// 주소를 빼면 그 주소를 적은 매핑을 꼽는다.
		String dropped = before.substring(0, before.indexOf("  /guidelines:")) + before.substring(before.indexOf("  /others:"));
		String gone = compare(dropped, before).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		// AI 도우미를 켜지 않은 설치 (기본)에서는 견준 결과를 기억하지 않는다: 번호가 없다 (D2 AD-641).
		assertThat(JsonPath.<Object>read(gone, "$.comparisonId")).isNull();
		assertThat(JsonPath.<List<String>>read(gone, "$.changes[*].kind")).containsExactly("OPERATION_REMOVED");
		assertThat(JsonPath.<List<String>>read(gone, "$.packs[*].packId")).containsExactly("ac-declared");
		assertThat(JsonPath.<List<Object>>read(gone, "$.packs[*].column")).containsOnlyNulls();
	}

	@Test
	void 파일이_없거나_규격이_아니면_어느_것이_왜_틀렸는지_알린다() throws Exception {
		this.mvc.perform(multipart("/api/v1/api-contract-comparisons").with(READER).with(csrf()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_FILE"))
			.andExpect(jsonPath("$.field").value("after"));
		compare("이것은 규격이 아니다", null).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_API_CONTRACT"))
			.andExpect(jsonPath("$.field").value("after"));
		compare(this.product, "swagger: '2.0'\npaths: {}\n").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_API_CONTRACT"))
			.andExpect(jsonPath("$.field").value("before"));
		// 깨진 글자의 파일.
		this.mvc
			.perform(multipart("/api/v1/api-contract-comparisons")
				.file(new MockMultipartFile("after", "a.yaml", "application/yaml", new byte[] { (byte) 0xff, (byte) 0xfe, 0x00 })).with(READER)
				.with(csrf()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_API_CONTRACT"));
	}

	private org.springframework.test.web.servlet.ResultActions compare(String after, String before) throws Exception {
		MockMultipartHttpServletRequestBuilder request = multipart("/api/v1/api-contract-comparisons")
			.file(new MockMultipartFile("after", "after.yaml", "application/yaml", after.getBytes(StandardCharsets.UTF_8)));
		if (before != null) {
			request.file(new MockMultipartFile("before", "before.yaml", "application/yaml", before.getBytes(StandardCharsets.UTF_8)));
		}
		return this.mvc.perform(request.with(READER).with(csrf()));
	}
}
