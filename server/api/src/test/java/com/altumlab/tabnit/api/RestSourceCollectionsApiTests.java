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

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import com.altumlab.tabnit.common.AuditRecord;
import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 카드 C-25 수용 기준: 표 모양의 JSON 을 답하는 주소 하나를 읽어 판으로 넣는다. 파일로 넣은 것과 결과가 같다 (D7 "소스에서
 * 읽어 오기", D2 AD-493). 규격은 docs/api/openapi.yaml 의 collectSource 다.
 *
 * <p>밖의 REST API 는 이 시험이 띄운 작은 HTTP 서버다: 시험용 Pack 의 예시 입력 파일의 행을 JSON 으로 옮긴 것을 답한다. 같은
 * 바이트를 다른 Pack 의 사본에 파일로 올린 것과 견준다. 인터넷을 부르지 않는다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RestSourceCollectionsApiTests {

	private static final RequestPostProcessor OPERATOR = user("rest-operator").roles("SYSTEM_OPERATOR");

	private static final RequestPostProcessor DATA_MANAGER = user("rest-data").roles("DATA_MANAGER");

	private static final String ACCESS_KEY = "made-up-access-key-25";

	private static HttpServer api;

	/** 주소마다 답할 것. 시험이 바꿔 가며 쓴다. */
	private static final Map<String, byte[]> ANSWERS = new ConcurrentHashMap<>();

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	AuditLog audit;

	@TempDir
	Path temp;

	MockMvc mvc;

	JdbcTemplate jdbc;

	@BeforeAll
	static void startApi() throws IOException {
		api = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		api.createContext("/", exchange -> {
			byte[] answer = ANSWERS.get(exchange.getRequestURI().getPath());
			boolean keyed = exchange.getRequestURI().getPath().startsWith("/keyed/");
			boolean allowed = !keyed || ("Bearer " + ACCESS_KEY).equals(exchange.getRequestHeaders().getFirst("Authorization"));
			if (answer == null || !allowed) {
				exchange.sendResponseHeaders(answer == null ? 404 : 401, -1);
			}
			else {
				exchange.sendResponseHeaders(200, answer.length == 0 ? -1 : answer.length);
				exchange.getResponseBody().write(answer);
			}
			exchange.close();
		});
		api.start();
		// 설치 설정의 비밀 값과 그것을 보낼 수 있는 곳. 실제 설치에서는 환경 변수다.
		String target = "http://127.0.0.1:" + api.getAddress().getPort();
		System.setProperty("TABNIT_SOURCE_SECRET_REST_API", ACCESS_KEY);
		System.setProperty("TABNIT_SOURCE_SECRET_REST_API_TARGET", target);
		System.setProperty("TABNIT_SOURCE_SECRET_REST_WRONG", "wrong-made-up-secret-25");
		System.setProperty("TABNIT_SOURCE_SECRET_REST_WRONG_TARGET", target);
	}

	@AfterAll
	static void stopApi() {
		api.stop(0);
		for (String name : new String[] { "REST_API", "REST_API_TARGET", "REST_WRONG", "REST_WRONG_TARGET" }) {
			System.clearProperty("TABNIT_SOURCE_SECRET_" + name);
		}
	}

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		this.jdbc = new JdbcTemplate(this.dataSource);
	}

	/** 시험용 Pack 의 사본. 입력 자료 guideline 의 매핑만 JSON 을 받게 고친다. */
	private Path loadWithJsonGuideline(String folder, String packId) throws IOException {
		String csv = "tabnit:fileFormat tabnit:Csv ;";
		return PackCopies.load(this.dataSource, this.temp.resolve(folder), packId, text -> {
			if (!text.contains("tabnit:inputSourceId \"guideline\" ;")) {
				return text;
			}
			if (!text.contains(csv)) {
				throw new IllegalStateException("시험용 Pack 의 guideline 매핑에 \"" + csv + "\" 가 없습니다. 이 시험이 고칠 곳이 없어졌습니다.");
			}
			return text.replace(csv, "tabnit:fileFormat tabnit:Json ;");
		});
	}

	/** CSV 파일의 행을 표 모양의 JSON 으로 옮긴다: 행마다 객체 하나. 값은 모두 글자다. 시험의 파일에는 따옴표로 감싼 칸이 없다. */
	private static byte[] fromCsv(Path csv) throws IOException {
		List<String> lines = Files.readAllLines(csv, StandardCharsets.UTF_8).stream().filter(line -> !line.isBlank()).toList();
		String[] names = lines.get(0).split(",", -1);
		StringBuilder out = new StringBuilder("[");
		for (int r = 1; r < lines.size(); r++) {
			String[] cells = lines.get(r).split(",", -1);
			out.append(r == 1 ? "" : ",").append("\n  {");
			for (int c = 0; c < names.length; c++) {
				out.append(c == 0 ? "" : ", ").append('"').append(names[c]).append("\": \"").append(cells[c]).append('"');
			}
			out.append('}');
		}
		return out.append("\n]\n").toString().getBytes(StandardCharsets.UTF_8);
	}

	private String register(String packId, String name, String path, String secretName, String inputSourceId) throws Exception {
		String body = this.mvc
			.perform(post("/api/v1/sources").contentType(MediaType.APPLICATION_JSON)
				.content("{ \"packId\": \"" + packId + "\", \"name\": \"" + name + "\", \"kind\": \"REST_API\", \"url\": \"http://127.0.0.1:"
						+ api.getAddress().getPort() + path + "\", " + (secretName == null ? "" : "\"secretName\": \"" + secretName + "\", ")
						+ "\"inputSourceId\": \"" + inputSourceId + "\" }")
				.with(OPERATOR)
				.with(csrf()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
		return JsonPath.read(body, "$.id");
	}

	private ResultActions collect(String sourceId, String effectiveDate) throws Exception {
		return this.mvc.perform(post("/api/v1/source-collections").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"sourceId\": \"" + sourceId + "\", \"effectiveDate\": \"" + effectiveDate + "\" }")
			.with(DATA_MANAGER)
			.with(csrf()));
	}

	private String upload(String packId, String effectiveDate, String fileName, byte[] content) throws Exception {
		return this.mvc
			.perform(multipart("/api/v1/editions").file(new MockMultipartFile("file", fileName, "application/json", content))
				.param("packId", packId)
				.param("inputSourceId", "guideline")
				.param("effectiveDate", effectiveDate)
				.with(DATA_MANAGER)
				.with(csrf()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
	}

	/** 그 Pack 에 저장된 것을 Pack 의 이름과 무관하게 적는다: 개체, 속성 값, 관계. 차례가 정해져 있다. */
	private List<String> stored(String packId) {
		List<String> all = new java.util.ArrayList<>(this.jdbc.queryForList(
				"select 'entity ' || e.entity_type || ' ' || e.entity_key from entity e where e.pack_id = ? order by 1", String.class, packId));
		all.addAll(this.jdbc.queryForList("""
				select 'value ' || e.entity_key || ' ' || v.attribute_name || ' = ' || v.value || ' [' || v.valid_from || ', ' || coalesce(v.valid_to::text, '') || ')'
				  from attribute_value v join entity e on e.id = v.entity_id
				 where e.pack_id = ? order by 1
				""", String.class, packId));
		all.addAll(this.jdbc.queryForList("""
				select 'relation ' || s.entity_key || ' -' || r.relation_type || '-> ' || t.entity_key || ' [' || r.valid_from || ', ' || coalesce(r.valid_to::text, '') || ')'
				  from relation r join entity s on s.id = r.source_entity_id join entity t on t.id = r.target_entity_id
				 where s.pack_id = ? order by 1
				""", String.class, packId));
		return all.stream().map(line -> line.replace(packId, "PACK")).toList();
	}

	// ── 수용 기준: 주소 하나를 읽어 판으로 넣는다. 파일로 넣은 것과 결과가 같다 ──────────────

	@Test
	void 주소에서_읽어_넣은_판은_같은_JSON_을_파일로_올린_판과_결과가_같다() throws Exception {
		String byFile = "rest-file";
		String bySource = "rest-source";
		Path pack = loadWithJsonGuideline("a", byFile);
		loadWithJsonGuideline("b", bySource);
		byte[] first = fromCsv(pack.resolve("data/guideline-v1.csv"));
		byte[] second = fromCsv(pack.resolve("data/guideline-v2.csv"));
		ANSWERS.put("/keyed/guideline", first);
		String sourceId = register(bySource, "guideline-api", "/keyed/guideline", "REST_API", "guideline");
		long before = this.audit.lastId();

		String uploaded = upload(byFile, "2026-01-01", "guideline-v1.json", first);
		String collected = collect(sourceId, "2026-01-01").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

		assertThat(JsonPath.<String>read(collected, "$.outcome")).isEqualTo("ACCEPTED").isEqualTo(JsonPath.read(uploaded, "$.outcome"));
		assertThat(JsonPath.<Integer>read(collected, "$.editionNo")).isEqualTo(1);
		assertThat(JsonPath.<Integer>read(collected, "$.itemCount")).isEqualTo(JsonPath.<Integer>read(uploaded, "$.itemCount")).isPositive();
		assertThat(JsonPath.<List<?>>read(collected, "$.notices")).isEqualTo(JsonPath.<List<?>>read(uploaded, "$.notices"));
		assertThat(stored(bySource)).isNotEmpty().isEqualTo(stored(byFile));
		// 판의 기록에 소스의 이름이 남는다. 감사 기록에 읽은 크기와 결과가 남고 읽어 온 값은 없다.
		this.mvc.perform(get("/api/v1/editions").param("packId", bySource).with(DATA_MANAGER))
			.andExpect(jsonPath("$.editions[0].fileName").value("guideline-api.json"));
		AuditRecord done = this.audit.after(before)
			.stream()
			.filter(row -> "collectSource".equals(row.action()) && row.outcome() == AuditOutcome.SUCCESS)
			.findFirst()
			.orElseThrow();
		assertThat(done.detail()).contains("bytes=" + first.length).contains("outcome=ACCEPTED");
		assertThat(done.target() + done.detail()).doesNotContain(ACCESS_KEY).doesNotContain("G-01");

		// 답이 그대로이면 다시 읽어 와도 판이 생기지 않는다: 답한 바이트가 판의 원본이다.
		collect(sourceId, "2026-02-01").andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("UNCHANGED"));

		// 둘째 판: 주소가 둘째 파일의 내용을 답하면 읽어 온 것이 둘째 파일을 올린 것과 같다.
		ANSWERS.put("/keyed/guideline", second);
		String uploaded2 = upload(byFile, "2026-03-01", "guideline-v2.json", second);
		String collected2 = collect(sourceId, "2026-03-01").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertThat(JsonPath.<Integer>read(collected2, "$.editionNo")).isEqualTo(2);
		assertThat(JsonPath.<List<String>>read(collected2, "$.changes[*].itemKey")).isNotEmpty()
			.isEqualTo(JsonPath.<List<String>>read(uploaded2, "$.changes[*].itemKey"));
		assertThat(stored(bySource)).isEqualTo(stored(byFile));
	}

	// ── 읽어 오지 못하는 경우 ───────────────────────────────────────────────

	@Test
	void 읽어_오지_못하거나_판으로_받지_못하면_까닭을_알리고_판을_만들지_않는다() throws Exception {
		String packId = "rest-fail";
		Path pack = loadWithJsonGuideline("fail", packId);
		ANSWERS.put("/keyed/fail", fromCsv(pack.resolve("data/guideline-v1.csv")));
		ANSWERS.put("/not-json", "사업코드,사업명\nP-01,방문 건강 관리\n".getBytes(StandardCharsets.UTF_8));
		ANSWERS.put("/not-a-list", "{\"items\": []}".getBytes(StandardCharsets.UTF_8));
		String wrongKey = register(packId, "wrong-key", "/keyed/fail", "REST_WRONG", "guideline");
		String noKey = register(packId, "no-key", "/keyed/fail", null, "guideline");
		String missing = register(packId, "missing", "/no-such-path", null, "guideline");
		String notJson = register(packId, "not-json", "/not-json", null, "guideline");
		String notAList = register(packId, "not-a-list", "/not-a-list", null, "guideline");
		// 매핑이 CSV 인 입력 자료에는 주소의 답을 넣지 못한다.
		String csvMapping = register(packId, "csv-mapping", "/keyed/fail", "REST_API", "program");

		String wrong = collect(wrongKey, "2026-01-01").andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("COLLECTION_AUTH_FAILED"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		assertThat(wrong).doesNotContain("wrong-made-up-secret-25");
		collect(noKey, "2026-01-01").andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("COLLECTION_AUTH_FAILED"));
		collect(missing, "2026-01-01").andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("COLLECTION_NOT_FOUND"));
		// 답은 왔으나 표 모양의 JSON 이 아니다: 판 올리기와 같은 까닭의 코드이고, 문구는 고칠 것이 파일이 아니라 소스라고 알린다.
		collect(notJson, "2026-01-01").andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("EDITION_REJECTED"))
			.andExpect(jsonPath("$.reasonCode").value("NOT_JSON"))
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("소스 not-json")));
		collect(notAList, "2026-01-01").andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.reasonCode").value("JSON_NOT_A_LIST"));
		collect(csvMapping, "2026-01-01").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SOURCE_FORMAT_MISMATCH"));

		this.mvc.perform(get("/api/v1/editions").param("packId", packId).with(DATA_MANAGER))
			.andExpect(jsonPath("$.editions.length()").value(0));
	}
}
