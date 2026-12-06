package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.List;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 카드 C-23 수용 기준: 시스템 권한이 있는 사람이 소스 (데이터베이스, REST API)를 등록하고 연결을 시험한다. 실패하면 까닭을
 * 알린다 (늘 성공하는 시험이 아니다: 실패의 경우를 시험한다). 접속 정보의 비밀 값은 받지도 저장하지도 돌려주지도 않는다
 * (D7 "소스", D2 AD-485, AD-489). 규격은 docs/api/openapi.yaml 의 listSources, createSource, updateSource,
 * testSourceConnection 이다.
 *
 * <p>밖의 데이터베이스는 시험의 PostgreSQL 컨테이너이고, 밖의 REST API 는 이 시험이 띄운 작은 HTTP 서버다. 인터넷을 부르지
 * 않는다. 시험용 Pack 의 사본을 쓴다. 모든 이름, 주소, 비밀 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class SourcesApiTests {

	private static final RequestPostProcessor OPERATOR = user("src-operator").roles("SYSTEM_OPERATOR");

	private static final RequestPostProcessor DATA_MANAGER = user("src-data").roles("DATA_MANAGER");

	private static final String ACCESS_KEY = "made-up-access-key-23";

	private static HttpServer api;

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	AuditLog audit;

	@Autowired
	PostgreSQLContainer postgres;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeAll
	static void startApi() throws IOException {
		api = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		api.createContext("/rows", exchange -> {
			boolean allowed = ("Bearer " + ACCESS_KEY).equals(exchange.getRequestHeaders().getFirst("Authorization"));
			exchange.sendResponseHeaders(allowed ? 204 : 401, -1);
			exchange.close();
		});
		api.start();
		// 설치 설정의 비밀 값. 실제 설치에서는 환경 변수다: 시험은 같은 이름의 시스템 속성으로 넣는다.
		// 값마다 그것을 보낼 수 있는 곳을 함께 적는다 (이름 뒤에 _TARGET).
		String target = "http://127.0.0.1:" + api.getAddress().getPort();
		System.setProperty("TABNIT_SOURCE_SECRET_EXT_API", ACCESS_KEY);
		System.setProperty("TABNIT_SOURCE_SECRET_EXT_API_TARGET", target);
		System.setProperty("TABNIT_SOURCE_SECRET_EXT_WRONG", "wrong-made-up-secret-23");
		System.setProperty("TABNIT_SOURCE_SECRET_EXT_WRONG_TARGET", target);
		// 자리 표시자처럼 생긴 값도 글자 그대로 읽는다.
		System.setProperty("TABNIT_SOURCE_SECRET_EXT_PLACEHOLDER", "made-up-${no.such.property}-23");
		System.setProperty("TABNIT_SOURCE_SECRET_EXT_PLACEHOLDER_TARGET", target);
		// 다른 호스트에 묶인 값과, 호스트를 적지 않은 값.
		System.setProperty("TABNIT_SOURCE_SECRET_EXT_ELSEWHERE", ACCESS_KEY);
		System.setProperty("TABNIT_SOURCE_SECRET_EXT_ELSEWHERE_TARGET", "https://127.0.0.1:" + api.getAddress().getPort());
		System.setProperty("TABNIT_SOURCE_SECRET_EXT_UNBOUND", ACCESS_KEY);
	}

	@AfterAll
	static void stopApi() {
		api.stop(0);
		for (String name : new String[] { "EXT_API", "EXT_API_TARGET", "EXT_WRONG", "EXT_WRONG_TARGET", "EXT_PLACEHOLDER",
				"EXT_PLACEHOLDER_TARGET", "EXT_ELSEWHERE", "EXT_ELSEWHERE_TARGET", "EXT_UNBOUND" }) {
			System.clearProperty("TABNIT_SOURCE_SECRET_" + name);
		}
	}

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	private String loadPack(String packId) throws Exception {
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		return packId;
	}

	private static String restBody(String packId, String name, String path, String secretName) {
		return "{ \"packId\": \"" + packId + "\", \"name\": \"" + name + "\", \"kind\": \"REST_API\", \"url\": \"http://127.0.0.1:"
				+ api.getAddress().getPort() + path + "\", " + (secretName == null ? "" : "\"secretName\": \"" + secretName + "\", ")
				+ "\"inputSourceId\": \"program\" }";
	}

	private String databaseBody(String packId, String name, String table, String secretName) {
		return "{ \"packId\": \"" + packId + "\", \"name\": \"" + name + "\", \"kind\": \"DATABASE\", \"databaseKind\": \"POSTGRESQL\","
				+ " \"host\": \"" + this.postgres.getHost() + "\", \"port\": " + this.postgres.getMappedPort(5432) + ", \"database\": \""
				+ this.postgres.getDatabaseName() + "\", \"table\": \"" + table + "\", \"username\": \"" + this.postgres.getUsername()
				+ "\", \"secretName\": \"" + secretName + "\", \"inputSourceId\": \"program\" }";
	}

	private ResultActions create(String json) throws Exception {
		return this.mvc.perform(post("/api/v1/sources").contentType(MediaType.APPLICATION_JSON).content(json).with(OPERATOR).with(csrf()));
	}

	private String createdId(String json) throws Exception {
		String body = create(json).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.id");
	}

	private ResultActions connectionTest(String id) throws Exception {
		return this.mvc.perform(post("/api/v1/source-connection-tests").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"id\": \"" + id + "\" }")
			.with(OPERATOR)
			.with(csrf()));
	}

	private static void expectProblem(ResultActions result, int status, String code, String field) throws Exception {
		result.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
		if (field != null) {
			result.andExpect(jsonPath("$.field").value(field));
		}
	}

	private static int closedPort() throws IOException {
		try (ServerSocket socket = new ServerSocket(0)) {
			return socket.getLocalPort();
		}
	}

	// ── 수용 기준: 소스를 등록한다 ──────────────────────────────────────────────

	@Test
	void 소스_둘을_등록하면_목록에_이름의_글자_코드_순으로_보이고_비밀_값은_어디에도_없다() throws Exception {
		String packId = loadPack("src-list");
		this.mvc.perform(get("/api/v1/sources").param("packId", packId).with(DATA_MANAGER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.sources.length()").value(0));

		create(restBody(packId, "b-rest", "/rows", "EXT_API")).andExpect(status().isOk())
			.andExpect(jsonPath("$.kind").value("REST_API"))
			.andExpect(jsonPath("$.secretName").value("EXT_API"))
			.andExpect(jsonPath("$.enabled").value(true))
			.andExpect(jsonPath("$.version").value(0))
			.andExpect(jsonPath("$.inputSourceId").value("program"))
			// 그 종류에 없는 항목은 빠지지 않고 null 로 실린다 (규격의 Source 는 모든 항목이 있다).
			.andExpect(result -> assertThat(result.getResponse().getContentAsString()).contains("\"host\":null")
				.contains("\"port\":null")
				.contains("\"table\":null")
				.contains("\"username\":null"));
		create(databaseBody(packId, "a-database", "connect_source", "EXT_DB")).andExpect(status().isOk())
			.andExpect(jsonPath("$.kind").value("DATABASE"))
			.andExpect(jsonPath("$.databaseKind").value("POSTGRESQL"))
			.andExpect(jsonPath("$.table").value("connect_source"))
			.andExpect(result -> assertThat(result.getResponse().getContentAsString()).contains("\"url\":null"));

		// 보기 권한만 있는 사람도 목록을 읽는다. 두 번 읽어도 같다.
		String listed = this.mvc.perform(get("/api/v1/sources").param("packId", packId).with(DATA_MANAGER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.sources[0].name").value("a-database"))
			.andExpect(jsonPath("$.sources[1].name").value("b-rest"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		String again = this.mvc.perform(get("/api/v1/sources").param("packId", packId).with(DATA_MANAGER))
			.andReturn()
			.getResponse()
			.getContentAsString();
		assertThat(again).isEqualTo(listed);
		// 비밀 값은 답에도 저장소에도 없다: 이름만 있다. (컨테이너의 비밀번호는 사용자 이름과 같은 글자라 견주지 않는다.)
		assertThat(listed).doesNotContain(ACCESS_KEY);
		String stored = new JdbcTemplate(this.dataSource)
			.queryForList("select row_to_json(s)::text from connect_source s where pack_id = ?", String.class, packId)
			.toString();
		assertThat(stored).contains("EXT_API").doesNotContain(ACCESS_KEY);
	}

	@Test
	void 등록은_시스템_권한이_있는_사람만_하고_감사_기록에_남는다() throws Exception {
		String packId = loadPack("src-audit");
		long before = this.audit.lastId();

		this.mvc.perform(post("/api/v1/sources").contentType(MediaType.APPLICATION_JSON)
			.content(restBody(packId, "denied", "/rows", null))
			.with(DATA_MANAGER)
			.with(csrf())).andExpect(status().isForbidden());
		create(restBody(packId, "audited", "/rows", "EXT_API")).andExpect(status().isOk());

		List<AuditRecord> rows = this.audit.after(before).stream().filter(row -> "createSource".equals(row.action())).toList();
		assertThat(rows).extracting(AuditRecord::outcome).contains(AuditOutcome.SUCCESS);
		AuditRecord done = rows.stream().filter(row -> row.outcome() == AuditOutcome.SUCCESS).findFirst().orElseThrow();
		assertThat(done.actor()).isEqualTo("src-operator");
		assertThat(done.target()).contains("packId=" + packId).contains("name=audited");
		// 어디에 어느 비밀 값의 이름으로 붙는 소스인지가 남는다. 주소의 경로는 남지 않는다.
		assertThat(done.detail()).contains("endpoint=http://127.0.0.1:" + api.getAddress().getPort()).contains("secretName=EXT_API")
			.doesNotContain("/rows");
		assertThat(done.target() + done.detail()).doesNotContain(ACCESS_KEY);
		// 거부된 요청도 남는다.
		assertThat(this.audit.after(before)).anyMatch(row -> "src-data".equals(row.actor()) && row.outcome() == AuditOutcome.DENIED);
		assertThat(new JdbcTemplate(this.dataSource).queryForObject("select count(*) from connect_source where pack_id = ?",
				Integer.class, packId)).isEqualTo(1);
	}

	@Test
	void 틀린_요청은_어느_항목인지_알리며_거부한다() throws Exception {
		String packId = loadPack("src-invalid");

		expectProblem(create("{}"), 400, "INVALID_SOURCE", "packId");
		expectProblem(create("[1, 2]"), 400, "INVALID_BODY", null);
		expectProblem(create(restBody("src-없는-pack", "n", "/rows", null)), 404, "PACK_NOT_FOUND", "packId");
		expectProblem(create(restBody(packId, "n", "/rows", null).replace("\"program\"", "\"없는-입력-자료\"")), 400,
				"UNKNOWN_INPUT_SOURCE", "inputSourceId");
		expectProblem(create(restBody(packId, "n", "/rows", null).replace("\"REST_API\"", "\"FTP\"")), 400, "INVALID_SOURCE", "kind");
		expectProblem(create(restBody(packId, "n", "/rows", null).replace("http://", "ftp://")), 400, "INVALID_SOURCE", "url");
		// 주소의 포트가 범위 밖이다.
		expectProblem(create(restBody(packId, "n", "/rows", null).replace(":" + api.getAddress().getPort() + "/", ":99999/")), 400,
				"INVALID_SOURCE", "url");
		expectProblem(create(restBody(packId, "n", "/rows", "소문자-이름")), 400, "INVALID_SOURCE", "secretName");
		// 주소의 물음표 뒤를 받지 않는다. 답에 그 값이 없다.
		ResultActions query = create(restBody(packId, "n", "/rows?apikey=made-up-key-in-url-23", null));
		expectProblem(query, 400, "INVALID_SOURCE", "url");
		assertThat(query.andReturn().getResponse().getContentAsString()).doesNotContain("made-up-key-in-url-23");
		expectProblem(create(databaseBody(packId, "n", "a; drop table connect_source", "EXT_DB")), 400, "INVALID_SOURCE", "table");
		expectProblem(create(databaseBody(packId, "n", "t", "EXT_DB").replace("\"POSTGRESQL\"", "\"DB2\"")), 400, "INVALID_SOURCE",
				"databaseKind");
		// 수가 와야 할 자리에 글자가 왔다.
		expectProblem(create(databaseBody(packId, "n", "t", "EXT_DB").replaceFirst("\"port\": \\d+", "\"port\": \"5432\"")), 400,
				"INVALID_SOURCE", "port");
		// 비밀 값을 받는 항목은 없다: 모르는 항목은 거부한다 (조용히 버리면 저장된 줄로 안다).
		expectProblem(create(restBody(packId, "n", "/rows", null).replace("{ ", "{ \"password\": \"made-up-password-23\", ")), 400,
				"INVALID_SOURCE", "password");
		// 같은 이름.
		create(restBody(packId, "same", "/rows", null)).andExpect(status().isOk());
		expectProblem(create(restBody(packId, "same", "/rows", null)), 409, "SOURCE_NAME_TAKEN", "name");
		expectProblem(this.mvc.perform(get("/api/v1/sources").with(OPERATOR)), 400, "MISSING_PACK_ID", "packId");

		assertThat(new JdbcTemplate(this.dataSource).queryForObject("select count(*) from connect_source where pack_id = ?",
				Integer.class, packId)).isEqualTo(1);
	}

	// ── 수용 기준: 연결을 시험한다. 실패하면 까닭을 알린다 ─────────────────────────────

	@Test
	void REST_API_소스의_연결_테스트는_성공과_실패를_까닭과_함께_알린다() throws Exception {
		String packId = loadPack("src-rest-test");
		String good = createdId(restBody(packId, "good", "/rows", "EXT_API"));
		String wrongKey = createdId(restBody(packId, "wrong-key", "/rows", "EXT_WRONG"));
		String noKey = createdId(restBody(packId, "no-key", "/rows", null));
		String missingSecret = createdId(restBody(packId, "missing-secret", "/rows", "NOT_CONFIGURED"));
		String missingPath = createdId(restBody(packId, "missing-path", "/no-such-path", null));
		String closed = createdId(restBody(packId, "closed", "/rows", null).replace(":" + api.getAddress().getPort() + "/",
				":" + closedPort() + "/"));

		connectionTest(good).andExpect(status().isOk())
			.andExpect(jsonPath("$.sourceId").value(good))
			.andExpect(jsonPath("$.ok").value(true))
			.andExpect(jsonPath("$.code").value("OK"));
		String wrong = connectionTest(wrongKey).andExpect(status().isOk())
			.andExpect(jsonPath("$.ok").value(false))
			.andExpect(jsonPath("$.code").value("AUTH_FAILED"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		assertThat(wrong).doesNotContain("wrong-made-up-secret-23");
		connectionTest(noKey).andExpect(jsonPath("$.code").value("AUTH_FAILED"));
		connectionTest(missingSecret).andExpect(jsonPath("$.ok").value(false)).andExpect(jsonPath("$.code").value("SECRET_MISSING"));
		connectionTest(missingPath).andExpect(jsonPath("$.code").value("NOT_FOUND"));
		connectionTest(closed).andExpect(jsonPath("$.ok").value(false)).andExpect(jsonPath("$.code").value("UNREACHABLE"));
		// 자리 표시자처럼 생긴 비밀 값: 풀지 않고 그대로 보낸다 (틀린 키라 인증 실패다). 오류가 되지 않고 값이 답에 없다.
		String placeholder = connectionTest(createdId(restBody(packId, "placeholder", "/rows", "EXT_PLACEHOLDER")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("AUTH_FAILED"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		assertThat(placeholder).doesNotContain("no.such.property");
		// 비밀 값은 설치 설정이 묶은 곳 (종류, 방식, 호스트, 포트)에만 보낸다: 같은 호스트와 포트여도 방식이 다른 곳 (https)에
		// 묶인 값과, 보낼 곳을 적지 않은 값은 보내지 않고 알린다.
		// (보냈다면 맞는 키라 성공했을 것이다.)
		connectionTest(createdId(restBody(packId, "elsewhere", "/rows", "EXT_ELSEWHERE"))).andExpect(status().isOk())
			.andExpect(jsonPath("$.ok").value(false))
			.andExpect(jsonPath("$.code").value("SECRET_NOT_ALLOWED"));
		connectionTest(createdId(restBody(packId, "unbound", "/rows", "EXT_UNBOUND"))).andExpect(jsonPath("$.ok").value(false))
			.andExpect(jsonPath("$.code").value("SECRET_NOT_ALLOWED"));
	}

	@Test
	void 데이터베이스_소스의_연결_테스트는_로그인해_표를_읽을_수_있는지_본다() throws Exception {
		String packId = loadPack("src-db-test");
		// 데이터베이스의 비밀번호는 컨테이너가 준 것이라 시험이 도는 동안에만 안다: 설치 설정에 넣듯 속성으로 넣는다.
		System.setProperty("TABNIT_SOURCE_SECRET_EXT_DB", this.postgres.getPassword());
		String databaseTarget = "postgresql://" + this.postgres.getHost() + ":" + this.postgres.getMappedPort(5432);
		System.setProperty("TABNIT_SOURCE_SECRET_EXT_DB_TARGET", databaseTarget);
		System.setProperty("TABNIT_SOURCE_SECRET_EXT_DB_WRONG", "wrong-made-up-secret-23");
		System.setProperty("TABNIT_SOURCE_SECRET_EXT_DB_WRONG_TARGET", databaseTarget);
		try {
			String good = createdId(databaseBody(packId, "good", "connect_source", "EXT_DB"));
			String wrongPassword = createdId(databaseBody(packId, "wrong-password", "connect_source", "EXT_DB_WRONG"));
			String missingTable = createdId(databaseBody(packId, "missing-table", "no_such_table_23", "EXT_DB"));

			connectionTest(good).andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true)).andExpect(jsonPath("$.code").value("OK"));
			String wrong = connectionTest(wrongPassword).andExpect(status().isOk())
				.andExpect(jsonPath("$.ok").value(false))
				.andExpect(jsonPath("$.code").value("AUTH_FAILED"))
				.andReturn()
				.getResponse()
				.getContentAsString();
			assertThat(wrong).doesNotContain("wrong-made-up-secret-23");
			connectionTest(missingTable).andExpect(jsonPath("$.ok").value(false)).andExpect(jsonPath("$.code").value("NOT_FOUND"));
			// 비밀번호가 필요한 데이터베이스에 비밀 값의 이름 없이 붙는다: 닿지 않음이 아니라 인증 실패다.
			String noSecret = createdId(databaseBody(packId, "no-secret", "connect_source", "EXT_DB").replace("\"secretName\": \"EXT_DB\", ", ""));
			connectionTest(noSecret).andExpect(jsonPath("$.ok").value(false)).andExpect(jsonPath("$.code").value("AUTH_FAILED"));
		}
		finally {
			System.clearProperty("TABNIT_SOURCE_SECRET_EXT_DB");
			System.clearProperty("TABNIT_SOURCE_SECRET_EXT_DB_TARGET");
			System.clearProperty("TABNIT_SOURCE_SECRET_EXT_DB_WRONG");
			System.clearProperty("TABNIT_SOURCE_SECRET_EXT_DB_WRONG_TARGET");
		}
	}

	// ── C-38: Oracle 의 소스 (D2 AD-563). 실제 Oracle 에 붙는 것은 connect 의 OracleConnectorTest 가 야간 실행에서 본다 ──

	@Test
	void Oracle_의_소스를_등록하면_서비스_이름과_함께_목록에_보이고_닿지_않는_곳의_연결_테스트는_까닭을_알린다() throws Exception {
		String packId = loadPack("src-oracle");
		int closed = closedPort();
		String body = "{ \"packId\": \"" + packId + "\", \"name\": \"ora\", \"kind\": \"DATABASE\", \"databaseKind\": \"ORACLE\","
				+ " \"host\": \"127.0.0.1\", \"port\": " + closed + ", \"database\": \"orcl.example.invalid\", \"table\": \"HR.EMPLOYEES\","
				+ " \"username\": \"reader\", \"secretName\": null, \"inputSourceId\": \"program\" }";

		String created = create(body).andExpect(status().isOk())
			.andExpect(jsonPath("$.databaseKind").value("ORACLE"))
			// 서비스 이름에는 점을 쓸 수 있다.
			.andExpect(jsonPath("$.database").value("orcl.example.invalid"))
			.andExpect(jsonPath("$.table").value("HR.EMPLOYEES"))
			.andReturn().getResponse().getContentAsString();
		this.mvc.perform(get("/api/v1/sources").param("packId", packId).with(DATA_MANAGER)).andExpect(status().isOk())
			.andExpect(jsonPath("$.sources[0].databaseKind").value("ORACLE"));
		// 드라이버가 들어 있다: 아무도 듣지 않는 포트는 "드라이버가 없다"가 아니라 닿지 않음이다.
		connectionTest(JsonPath.read(created, "$.id")).andExpect(status().isOk())
			.andExpect(jsonPath("$.ok").value(false))
			.andExpect(jsonPath("$.code").value("UNREACHABLE"));
		// 틀린 서비스 이름. PostgreSQL 의 데이터베이스의 이름에는 여전히 점을 받지 않는다.
		expectProblem(create(body.replace("\"ora\"", "\"ora-2\"").replace("orcl.example.invalid", "orcl/x")), 400, "INVALID_SOURCE",
				"database");
		expectProblem(create(body.replace("\"ora\"", "\"ora-3\"").replace("\"ORACLE\"", "\"POSTGRESQL\"")), 400, "INVALID_SOURCE",
				"database");
	}

	@Test
	void 연결_테스트는_시스템_권한이_있어야_하고_결과가_감사_기록에_남고_없는_소스는_404_다() throws Exception {
		String packId = loadPack("src-test-audit");
		String id = createdId(restBody(packId, "audited-test", "/rows", "EXT_WRONG"));
		long before = this.audit.lastId();

		this.mvc.perform(post("/api/v1/source-connection-tests").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"id\": \"" + id + "\" }")
			.with(DATA_MANAGER)
			.with(csrf())).andExpect(status().isForbidden());
		connectionTest(id).andExpect(status().isOk());
		expectProblem(connectionTest("999999997"), 404, "SOURCE_NOT_FOUND", "id");
		expectProblem(connectionTest("수가-아니다"), 404, "SOURCE_NOT_FOUND", "id");
		expectProblem(this.mvc.perform(post("/api/v1/source-connection-tests").contentType(MediaType.APPLICATION_JSON)
			.content("{}")
			.with(OPERATOR)
			.with(csrf())), 400, "MISSING_SOURCE_ID", "id");

		AuditRecord done = this.audit.after(before)
			.stream()
			.filter(row -> "testSourceConnection".equals(row.action()) && row.outcome() == AuditOutcome.SUCCESS)
			.findFirst()
			.orElseThrow();
		assertThat(done.target()).contains("sourceId=" + id);
		assertThat(done.detail()).contains("ok=false").contains("code=AUTH_FAILED").contains("secretName=EXT_WRONG")
			.contains("endpoint=http://127.0.0.1:" + api.getAddress().getPort());
		assertThat(done.target() + done.detail()).doesNotContain("wrong-made-up-secret-23");
	}

	// ── 고치기와 쓰지 않음 ────────────────────────────────────────────────────

	@Test
	void 소스를_고치고_쓰지_않음으로_바꾸며_본_버전이_다르면_409_다() throws Exception {
		String packId = loadPack("src-update");
		String id = createdId(restBody(packId, "before", "/no-such-path", null));
		String update = restBody(packId, "after", "/rows", "EXT_API").replace("{ ", "{ \"id\": \"" + id + "\", \"version\": 0, \"enabled\": false, ");

		this.mvc.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON).content(update).with(DATA_MANAGER).with(csrf()))
			.andExpect(status().isForbidden());
		this.mvc.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON).content(update).with(OPERATOR).with(csrf()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(id))
			.andExpect(jsonPath("$.name").value("after"))
			.andExpect(jsonPath("$.enabled").value(false))
			.andExpect(jsonPath("$.version").value(1));
		// 같은 요청을 다시 보내면 본 버전이 낡았다. 낡은 버전은 다른 것 (없는 입력 자료)보다 먼저 알린다.
		expectProblem(this.mvc.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON)
			.content(update.replace("\"program\"", "\"없는-입력-자료\""))
			.with(OPERATOR)
			.with(csrf())), 409, "SOURCE_CHANGED", "version");
		expectProblem(this.mvc.perform(
				post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON).content(update).with(OPERATOR).with(csrf())),
				409, "SOURCE_CHANGED", "version");
		// 쓰지 않는 소스도 목록에 있고 연결을 시험할 수 있다. 고친 주소로 붙는다.
		this.mvc.perform(get("/api/v1/sources").param("packId", packId).with(OPERATOR))
			.andExpect(jsonPath("$.sources.length()").value(1))
			.andExpect(jsonPath("$.sources[0].enabled").value(false));
		connectionTest(id).andExpect(jsonPath("$.ok").value(true));
		// 항목은 그대로 두고 쓰지 않음으로만 바꾸는 요청은 입력 자료를 확인하지 않는다: Pack 을 다시 적재해 입력 자료가 없어진
		// 소스도 끌 수 있다. 켜는 요청은 확인한다.
		String orphanId = createdId(restBody(packId, "orphan", "/rows", null));
		new JdbcTemplate(this.dataSource).update("update connect_source set input_source_id = '없어진-입력-자료' where id = ?",
				Long.valueOf(orphanId));
		String orphan = restBody(packId, "orphan", "/rows", null).replace("\"program\"", "\"없어진-입력-자료\"");
		this.mvc.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON)
			.content(orphan.replace("{ ", "{ \"id\": \"" + orphanId + "\", \"version\": 0, \"enabled\": false, "))
			.with(OPERATOR)
			.with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false));
		expectProblem(this.mvc.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON)
			.content(orphan.replace("{ ", "{ \"id\": \"" + orphanId + "\", \"version\": 1, \"enabled\": true, "))
			.with(OPERATOR)
			.with(csrf())), 400, "UNKNOWN_INPUT_SOURCE", "inputSourceId");
		// 종류는 바꾸지 못한다. 없는 소스는 404, 항목이 빠지면 400.
		expectProblem(this.mvc.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON)
			.content(databaseBody(packId, "after", "t", "EXT_DB").replace("{ ", "{ \"id\": \"" + id + "\", \"version\": 1, \"enabled\": true, "))
			.with(OPERATOR)
			.with(csrf())), 409, "SOURCE_KIND_FIXED", "kind");
		// Pack 도 바꾸지 못한다: 적재되어 있지 않은 Pack 을 적어도 "그 Pack 이 없다"가 아니라 "바꿀 수 없다"고 답한다.
		expectProblem(this.mvc.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON)
			.content(update.replace("\"version\": 0", "\"version\": 1").replace("\"packId\": \"" + packId + "\"", "\"packId\": \"src-다른-pack\""))
			.with(OPERATOR)
			.with(csrf())), 409, "SOURCE_PACK_FIXED", "packId");
		// 받지 않는 항목, 식별자가 없는 요청, 식별자의 꼴이 아닌 것.
		expectProblem(this.mvc.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON)
			.content(update.replace("{ ", "{ \"password\": \"made-up-password-23\", "))
			.with(OPERATOR)
			.with(csrf())), 400, "INVALID_SOURCE", "password");
		expectProblem(this.mvc.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON)
			.content(update.replace("\"id\": \"" + id + "\", ", ""))
			.with(OPERATOR)
			.with(csrf())), 400, "MISSING_SOURCE_ID", "id");
		expectProblem(this.mvc.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON)
			.content(update.replace("\"id\": \"" + id + "\"", "\"id\": \"0" + id + "\""))
			.with(OPERATOR)
			.with(csrf())), 404, "SOURCE_NOT_FOUND", "id");
		expectProblem(this.mvc.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON)
			.content(update.replace("\"id\": \"" + id + "\"", "\"id\": \"999999996\""))
			.with(OPERATOR)
			.with(csrf())), 404, "SOURCE_NOT_FOUND", "id");
		expectProblem(this.mvc.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON)
			.content(update.replace("\"version\": 0, ", ""))
			.with(OPERATOR)
			.with(csrf())), 400, "MISSING_VERSION", "version");
		expectProblem(this.mvc.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON)
			.content(update.replace("\"enabled\": false, ", ""))
			.with(OPERATOR)
			.with(csrf())), 400, "MISSING_ENABLED", "enabled");
	}
}
