package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.altumlab.tabnit.common.ApiTokens;
import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditRecord;
import com.altumlab.tabnit.common.Permission;
import com.altumlab.tabnit.common.UserAccounts;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * E-30 수용 기준: 사람의 세션이 아닌 길로 API 를 부른다. 토큰에 권한이 있다. 읽기만 하는 토큰으로 쓰는 호출을 하면 403
 * 이다 (합격 기준 5-1-b). 토큰으로 한 일이 감사 기록에 남는다 (D7 9절 "밖의 시스템이 쓰는 토큰", D2 AD-488).
 *
 * <p>실제 HTTP 서버를 부른다: 세션도 쿠키도 없이 머리글 하나로 부르는 것을 본다. 이름과 비밀번호는 모두 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiTokensHttpTests {

	private static final Instant CREATED = Instant.parse("2026-01-01T00:00:00Z");

	private static final Pattern TOKEN = Pattern.compile("\"token\":\"([^\"]+)\"");

	private final HttpClient client = HttpClient.newHttpClient();

	@Value("${local.server.port}")
	int port;

	@Autowired
	UserAccounts accounts;

	@Autowired
	ApiTokens tokens;

	@Autowired
	AuditLog audit;

	@Autowired
	JdbcTemplate jdbc;

	private HttpTestSession login(String loginId, Set<com.altumlab.tabnit.common.Role> roles) throws Exception {
		this.accounts.create(loginId, HttpTestSession.PASSWORD, roles, CREATED);
		HttpTestSession session = new HttpTestSession(this.port);
		session.send("GET", "/api/v1/session", null, null);
		HttpResponse<String> response = post(session, "/api/v1/session",
				"{ \"loginId\": \"" + loginId + "\", \"password\": \"" + HttpTestSession.PASSWORD + "\" }");
		assertThat(response.statusCode()).as("로그인 " + loginId + ": " + response.body()).isEqualTo(200);
		return session;
	}

	private static HttpResponse<String> post(HttpTestSession session, String path, String json) throws Exception {
		return session.send("POST", path, "application/json", json.getBytes(StandardCharsets.UTF_8));
	}

	/** 세션도 쿠키도 없이 머리글 하나로 부른다. */
	private HttpResponse<String> bearer(String authorization, String method, String path, String json) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + this.port + path))
			.method(method, json == null ? HttpRequest.BodyPublishers.noBody()
					: HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
		if (json != null) {
			request.header("Content-Type", "application/json");
		}
		if (authorization != null) {
			request.header("Authorization", authorization);
		}
		return this.client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
	}

	/** 관리자가 토큰을 만들고 그 값을 돌려준다. */
	private String issue(HttpTestSession admin, String name, String permissions) throws Exception {
		HttpResponse<String> issued = post(admin, "/api/v1/api-tokens",
				"{ \"name\": \"" + name + "\", \"permissions\": [" + permissions + "] }");
		assertThat(issued.statusCode()).as(issued.body()).isEqualTo(200);
		Matcher value = TOKEN.matcher(issued.body());
		assertThat(value.find()).as(issued.body()).isTrue();
		return value.group(1);
	}

	// ── 합격 기준 5-1-b ───────────────────────────────────────────

	@Test
	void 읽기만_하는_토큰은_보는_호출은_되고_쓰는_호출은_403_이며_감사_기록에_남는다() throws Exception {
		HttpTestSession admin = login("tk-admin-1", TestRoles.ADMIN);
		String token = issue(admin, "tk-read-only", "\"READ\"");
		long before = this.audit.lastId();

		HttpResponse<String> read = bearer("Bearer " + token, "GET", "/api/v1/packs", null);
		HttpResponse<String> write = bearer("Bearer " + token, "POST", "/api/v1/pack-loads", "{}");

		assertThat(read.statusCode()).as(read.body()).isEqualTo(200);
		assertThat(write.statusCode()).as(write.body()).isEqualTo(403);
		assertThat(write.body()).contains("\"code\":\"FORBIDDEN\"");
		// 쓰는 호출은 어느 것이든 403 이다: 판 올리기, 조치 결정, 다시 처리, 사용자, 감사 기록.
		for (String path : new String[] { "/api/v1/editions", "/api/v1/action-decisions", "/api/v1/users",
				"/api/v1/api-tokens", "/api/v1/api-token-revocations" }) {
			assertThat(bearer("Bearer " + token, "POST", path, "{}").statusCode()).as(path).isEqualTo(403);
		}
		assertThat(bearer("Bearer " + token, "GET", "/api/v1/audit-records", null).statusCode()).isEqualTo(403);
		// 세션을 만들지 않는다.
		// 세션의 쿠키를 주지 않는다: 보는 호출에도 거부한 호출에도. (위조 요청 방어의 쿠키 XSRF-TOKEN 은 다른 요청과 같이
		// 실린다: 토큰으로 부르는 쪽은 쓰지 않는다. D7 9절)
		assertThat(read.headers().allValues("Set-Cookie")).noneMatch(cookie -> cookie.startsWith("JSESSIONID"));
		assertThat(write.headers().allValues("Set-Cookie")).noneMatch(cookie -> cookie.startsWith("JSESSIONID"));
		// 토큰으로 한 일이 감사 기록에 남는다: 누가는 token:이름 이다. 값은 남지 않는다.
		List<AuditRecord> rows = this.audit.after(before);
		assertThat(rows).filteredOn(row -> "listPacks".equals(row.action()))
			.isNotEmpty()
			.allSatisfy(row -> assertThat(row.actor()).isEqualTo("token:tk-read-only"));
		assertThat(rows).filteredOn(row -> "accessDenied".equals(row.action()))
			.hasSizeGreaterThanOrEqualTo(7)
			.allSatisfy(row -> {
				assertThat(row.actor()).isEqualTo("token:tk-read-only");
				assertThat(row.httpStatus()).isEqualTo(403);
			});
		assertThat(rows.toString()).doesNotContain(token);
	}

	@Test
	void 토큰은_가진_권한의_일만_한다() throws Exception {
		HttpTestSession admin = login("tk-admin-2", TestRoles.ADMIN);
		String token = issue(admin, "tk-audit", "\"READ\", \"AUDIT_READ\"");

		// 감사 보기는 된다. Pack 관리는 안 된다.
		assertThat(bearer("Bearer " + token, "GET", "/api/v1/audit-records", null).statusCode()).isEqualTo(200);
		assertThat(bearer("Bearer " + token, "POST", "/api/v1/pack-loads", "{}").statusCode()).isEqualTo(403);
		// 모의 발송함은 시스템 권한이다: 토큰에는 그 권한을 줄 수 없으므로 토큰으로는 볼 수 없다 (D2 AD-508).
		assertThat(bearer("Bearer " + token, "GET", "/api/v1/mock-mails", null).statusCode()).isEqualTo(403);
		// 조치 결정만 가진 토큰: 권한을 지나 입력 때문에 거부된다 (403 이 아니다). 위조 요청 방어의 토큰은 필요 없다.
		String decide = issue(admin, "tk-decide", "\"READ\", \"ACTION_DECIDE\"");
		HttpResponse<String> decided = bearer("Bearer " + decide, "POST", "/api/v1/action-decisions", "{}");
		assertThat(decided.statusCode()).as(decided.body()).isEqualTo(400);
		// 보기가 없는 토큰은 보는 호출을 하지 못한다.
		String noRead = issue(admin, "tk-no-read", "\"AUDIT_READ\"");
		assertThat(bearer("Bearer " + noRead, "GET", "/api/v1/packs", null).statusCode()).isEqualTo(403);
		assertThat(bearer("Bearer " + noRead, "GET", "/api/v1/audit-records", null).statusCode()).isEqualTo(200);
	}

	// ── 틀린 토큰, 만료, 폐기 ─────────────────────────────────────

	@Test
	void 틀린_토큰과_만료된_토큰과_폐기한_토큰은_401_이다() throws Exception {
		HttpTestSession admin = login("tk-admin-3", TestRoles.ADMIN);
		String token = issue(admin, "tk-to-revoke", "\"READ\"");

		assertThat(bearer(null, "GET", "/api/v1/packs", null).statusCode()).isEqualTo(401);
		for (String wrong : new String[] { "Bearer " + token + "x", "Bearer ", "Bearer", "Bearer tk-to-revoke",
				"Bearer tbn_", "Bearer" + token, "Basic " + token }) {
			HttpResponse<String> refused = bearer(wrong, "GET", "/api/v1/packs", null);
			assertThat(refused.statusCode()).as(wrong).isEqualTo(401);
			assertThat(refused.body()).contains("\"code\":\"UNAUTHENTICATED\"").doesNotContain(token);
		}
		// 머리글의 방식 이름은 큰 글자와 작은 글자를 가리지 않는다.
		assertThat(bearer("bearer " + token, "GET", "/api/v1/packs", null).statusCode()).isEqualTo(200);

		// 만료된 토큰: 만료일이 이미 지난 토큰을 common 으로 직접 만든다 (API 는 지난 만료일을 받지 않는다).
		String expired = "tbn_made-up-expired-test-token-value-0000000001";
		this.tokens.issue("tk-expired", expired, Set.of(Permission.READ), null, CREATED, CREATED.plusSeconds(60));
		assertThat(bearer("Bearer " + expired, "GET", "/api/v1/packs", null).statusCode()).isEqualTo(401);

		// 폐기하면 바로 쓰지 못한다.
		assertThat(bearer("Bearer " + token, "GET", "/api/v1/packs", null).statusCode()).isEqualTo(200);
		HttpResponse<String> revoked = post(admin, "/api/v1/api-token-revocations", "{ \"name\": \"tk-to-revoke\" }");
		assertThat(revoked.statusCode()).as(revoked.body()).isEqualTo(200);
		assertThat(revoked.body()).contains("\"changed\":true").contains("\"active\":false").doesNotContain(token);
		assertThat(bearer("Bearer " + token, "GET", "/api/v1/packs", null).statusCode()).isEqualTo(401);
		// 다시 폐기하면 바뀐 것이 없다. 없는 이름은 404 다.
		assertThat(post(admin, "/api/v1/api-token-revocations", "{ \"name\": \"tk-to-revoke\" }").body())
			.contains("\"changed\":false");
		HttpResponse<String> missing = post(admin, "/api/v1/api-token-revocations", "{ \"name\": \"tk-none\" }");
		assertThat(missing.statusCode()).isEqualTo(404);
		assertThat(missing.body()).contains("\"code\":\"TOKEN_NOT_FOUND\"");
	}

	@Test
	void 틀린_토큰을_실은_요청은_로그인한_세션이_있어도_그_세션으로_받지_않고_세션을_끝내지도_않는다() throws Exception {
		HttpTestSession admin = login("tk-admin-4", TestRoles.ADMIN);
		String token = issue(admin, "tk-with-cookie", "\"READ\"");
		String cookie = "JSESSIONID=" + admin.cookie("JSESSIONID");

		// 세션 쿠키와 틀린 토큰: 401. 세션 쿠키와 읽기만 하는 토큰으로 쓰는 호출: 토큰의 권한으로 본다 (403).
		HttpRequest wrong = HttpRequest.newBuilder(URI.create("http://localhost:" + this.port + "/api/v1/packs"))
			.header("Cookie", cookie)
			.header("Authorization", "Bearer tbn_made-up-wrong-value")
			.GET()
			.build();
		assertThat(this.client.send(wrong, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
		// 앞 글자가 다른 Bearer 값은 이 제품의 토큰이 아니다 (앞단의 프록시가 실은 것일 수 있다): 사람의 로그인으로 본다.
		HttpRequest foreign = HttpRequest.newBuilder(URI.create("http://localhost:" + this.port + "/api/v1/packs"))
			.header("Cookie", cookie)
			.header("Authorization", "Bearer made-up-value-of-another-system")
			.GET()
			.build();
		assertThat(this.client.send(foreign, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
		// 그 길에는 위조 요청 방어가 그대로 걸린다: 방어의 헤더 없이 바꾸는 요청은 거부하고 사용자를 만들지 않는다.
		HttpRequest foreignWrite = HttpRequest.newBuilder(URI.create("http://localhost:" + this.port + "/api/v1/users"))
			.header("Cookie", cookie)
			.header("Authorization", "Bearer made-up-value-of-another-system")
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString("{ \"loginId\": \"tk-forged\", \"password\": \""
					+ HttpTestSession.PASSWORD + "\", \"roles\": [\"FIELD_OFFICER\"] }"))
			.build();
		assertThat(this.client.send(foreignWrite, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
		assertThat(this.accounts.find("tk-forged")).isEmpty();
		// 로그인 없이 열리는 주소도 다른 시스템의 Bearer 값으로는 그대로 열리고, 틀린 토큰으로는 401 이다.
		assertThat(bearer("Bearer made-up-value-of-another-system", "GET", "/actuator/health", null).statusCode()).isEqualTo(200);
		assertThat(bearer("Bearer tbn_made-up-wrong-value", "GET", "/actuator/health", null).statusCode()).isEqualTo(401);
		HttpRequest write = HttpRequest.newBuilder(URI.create("http://localhost:" + this.port + "/api/v1/users"))
			.header("Cookie", cookie)
			.header("Authorization", "Bearer " + token)
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString("{}"))
			.build();
		assertThat(this.client.send(write, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
		// 관리자의 로그인은 그대로다.
		assertThat(admin.send("GET", "/api/v1/users", null, null).statusCode()).isEqualTo(200);
	}

	@Test
	void 토큰으로는_로그인과_내_정보와_비밀번호_바꾸기와_로그아웃을_부르지_못한다() throws Exception {
		HttpTestSession admin = login("tk-admin-5", TestRoles.ADMIN);
		String token = issue(admin, "tk-session", "\"READ\"");

		assertThat(bearer("Bearer " + token, "GET", "/api/v1/session", null).statusCode()).isEqualTo(403);
		assertThat(bearer("Bearer " + token, "DELETE", "/api/v1/session", null).statusCode()).isEqualTo(403);
		assertThat(bearer("Bearer " + token, "POST", "/api/v1/session",
				"{ \"loginId\": \"tk-admin-5\", \"password\": \"" + HttpTestSession.PASSWORD + "\" }").statusCode())
			.isEqualTo(403);
		assertThat(bearer("Bearer " + token, "POST", "/api/v1/password-changes", "{}").statusCode()).isEqualTo(403);
		// 관리자의 로그인은 그대로다.
		assertThat(admin.send("GET", "/api/v1/session", null, null).statusCode()).isEqualTo(200);
	}

	// ── 만들기와 목록 ────────────────────────────────────────────

	@Test
	void 토큰의_값은_만들_때_한_번만_주고_해시로만_저장하며_목록은_이름의_글자_코드_순이다() throws Exception {
		HttpTestSession admin = login("tk-admin-6", TestRoles.ADMIN);
		long before = this.audit.lastId();

		HttpResponse<String> issued = post(admin, "/api/v1/api-tokens",
				"{ \"name\": \"tk-list-b\", \"permissions\": [\"EDITION_WRITE\", \"READ\", \"READ\"],"
						+ " \"expiresAt\": \"2999-01-01T00:00:00Z\" }");

		assertThat(issued.statusCode()).as(issued.body()).isEqualTo(200);
		assertThat(issued.body()).contains("\"name\":\"tk-list-b\"")
			.contains("\"permissions\":[\"READ\",\"EDITION_WRITE\"]")
			.contains("\"createdBy\":\"tk-admin-6\"")
			.contains("\"expiresAt\":\"2999-01-01T00:00:00Z\"")
			.contains("\"revokedAt\":null")
			.contains("\"active\":true");
		Matcher value = TOKEN.matcher(issued.body());
		assertThat(value.find()).isTrue();
		String token = value.group(1);
		// 값은 무작위 256비트를 적은 것이다: 앞 글자와 43자.
		assertThat(token).matches("tbn_[A-Za-z0-9_-]{43}");
		String other = issue(admin, "tk-list-a", "\"READ\"");
		assertThat(other).isNotEqualTo(token);
		// 저장된 것에 값이 없다.
		assertThat(this.jdbc.queryForList("select token_hash from api_token", String.class)).doesNotContain(token, other);
		// 목록에는 값이 없다. 이름의 글자 코드 순이다.
		HttpResponse<String> listed = admin.send("GET", "/api/v1/api-tokens", null, null);
		assertThat(listed.statusCode()).isEqualTo(200);
		assertThat(listed.body()).contains("\"name\":\"tk-list-a\"").contains("\"name\":\"tk-list-b\"")
			.doesNotContain(token).doesNotContain(other).doesNotContain("\"token\":");
		assertThat(listed.body().indexOf("\"tk-list-a\"")).isLessThan(listed.body().indexOf("\"tk-list-b\""));
		assertThat(admin.send("GET", "/api/v1/api-tokens", null, null).body()).isEqualTo(listed.body());
		// 감사 기록에 누가 어떤 이름과 권한으로 만들었는지 남는다. 값은 남지 않는다.
		List<AuditRecord> rows = this.audit.after(before);
		assertThat(rows).filteredOn(row -> "createApiToken".equals(row.action()) && row.httpStatus() != null)
			.first()
			.satisfies(row -> {
				assertThat(row.actor()).isEqualTo("tk-admin-6");
				assertThat(row.target()).isEqualTo("name=tk-list-b");
				assertThat(row.detail()).contains("permissions=READ,EDITION_WRITE");
			});
		assertThat(rows.toString()).doesNotContain(token).doesNotContain(other);
	}

	@Test
	void 틀린_입력으로는_토큰을_만들지_않는다() throws Exception {
		HttpTestSession admin = login("tk-admin-7", TestRoles.ADMIN);
		issue(admin, "tk-dup", "\"READ\"");

		String[][] cases = {
				{ "{ \"permissions\": [\"READ\"] }", "400", "MISSING_TOKEN_NAME" },
				{ "{ \"name\": 7, \"permissions\": [\"READ\"] }", "400", "MISSING_TOKEN_NAME" },
				{ "{ \"name\": \"tk-bad-1\" }", "400", "INVALID_PERMISSION" },
				{ "{ \"name\": \"tk-bad-1\", \"permissions\": [] }", "400", "INVALID_PERMISSION" },
				{ "{ \"name\": \"tk-bad-1\", \"permissions\": [\"WRITE\"] }", "400", "INVALID_PERMISSION" },
				{ "{ \"name\": \"tk-bad-1\", \"permissions\": [\"READ\", \"USER_MANAGE\"] }", "400", "INVALID_PERMISSION" },
				{ "{ \"name\": \"tk-bad-1\", \"permissions\": [\"SYSTEM\"] }", "400", "INVALID_PERMISSION" },
				{ "{ \"name\": \"tk-bad-1\", \"permissions\": [\"READ\"], \"expiresAt\": \"내일\" }", "400", "INVALID_EXPIRES_AT" },
				{ "{ \"name\": \"tk-bad-1\", \"permissions\": [\"READ\"], \"expiresAt\": \"2000-01-01T00:00:00Z\" }", "400",
						"INVALID_EXPIRES_AT" },
				{ "{ \"name\": \"tk-bad-1\", \"permissions\": [\"READ\"], \"expiresAt\": \"+300000-01-01T00:00:00Z\" }", "400",
						"INVALID_EXPIRES_AT" },
				{ "{ \"name\": \"tk-bad-1\", \"permissions\": [\"READ\"], \"expiresAt\": \"+1000000000-12-31T23:59:59Z\" }", "400",
						"INVALID_EXPIRES_AT" },
				{ "{ \"name\": \"TK 큰 글자\", \"permissions\": [\"READ\"] }", "400", "TOKEN_REJECTED" },
				{ "{ \"name\": \"tk-dup\", \"permissions\": [\"READ\"] }", "409", "TOKEN_EXISTS" } };
		for (String[] one : cases) {
			HttpResponse<String> refused = post(admin, "/api/v1/api-tokens", one[0]);
			assertThat(refused.statusCode()).as(one[0] + ": " + refused.body()).isEqualTo(Integer.parseInt(one[1]));
			assertThat(refused.body()).as(one[0]).contains("\"code\":\"" + one[2] + "\"").doesNotContain("\"token\":");
			if (one[2].equals("TOKEN_REJECTED")) {
				assertThat(refused.body()).contains("\"field\":\"name\"");
			}
		}
		assertThat(this.tokens.find("tk-bad-1")).isEmpty();
		assertThat(post(admin, "/api/v1/api-token-revocations", "{}").body()).contains("\"code\":\"MISSING_TOKEN_NAME\"");
	}

	// ── 명령 ─────────────────────────────────────────────────────

	@Test
	void 명령으로_만든_토큰의_값은_한_번만_나오고_그_값으로_부를_수_있으며_명령으로_폐기한다() throws Exception {
		java.io.ByteArrayOutputStream printed = new java.io.ByteArrayOutputStream();
		java.io.PrintStream out = new java.io.PrintStream(printed, true, StandardCharsets.UTF_8);
		java.time.Clock clock = java.time.Clock.systemUTC();
		long before = this.audit.lastId();

		new ApiTokenCreationCommand(this.tokens, new ApiTokenSecrets(), this.audit, clock, "tk-cmd", "READ,AUDIT_READ", "", out)
			.run(null);

		String[] lines = printed.toString(StandardCharsets.UTF_8).strip().split("\\R");
		String token = lines[lines.length - 1];
		assertThat(token).matches("tbn_[A-Za-z0-9_-]{43}");
		assertThat(bearer("Bearer " + token, "GET", "/api/v1/audit-records", null).statusCode()).isEqualTo(200);
		assertThat(this.tokens.find("tk-cmd").orElseThrow().createdBy()).isNull();
		// 감사 기록에 남는다: 누가는 비어 있고 명령으로 했다고 적는다. 값은 없다.
		List<AuditRecord> rows = this.audit.after(before);
		assertThat(rows).filteredOn(row -> "createApiToken".equals(row.action()))
			.hasSize(2)
			.allSatisfy(row -> {
				assertThat(row.actor()).isNull();
				assertThat(row.target()).isEqualTo("name=tk-cmd");
				assertThat(row.detail()).isEqualTo("via=command; permissions=READ,AUDIT_READ");
			});
		assertThat(rows.toString()).doesNotContain(token);
		// 틀린 권한, 줄 수 없는 권한, 틀린 만료일, 이미 있는 이름으로는 만들지 않는다.
		for (String[] wrong : new String[][] { { "tk-cmd-2", "", "" }, { "tk-cmd-2", "READ,WRITE", "" },
				{ "tk-cmd-2", "READ,USER_MANAGE", "" }, { "tk-cmd-2", "READ", "내일" },
				{ "tk-cmd-2", "READ", "2000-01-01T00:00:00Z" }, { "tk-cmd-2", "READ", "+300000-01-01T00:00:00Z" },
				{ "tk-cmd", "READ", "" } }) {
			org.assertj.core.api.Assertions
				.assertThatThrownBy(() -> new ApiTokenCreationCommand(this.tokens, new ApiTokenSecrets(), this.audit, clock,
						wrong[0], wrong[1], wrong[2], out).run(null))
				.as(String.join("/", wrong))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("토큰을 만들지 못했습니다");
		}
		assertThat(this.tokens.find("tk-cmd-2")).isEmpty();

		new ApiTokenRevocationCommand(this.tokens, this.audit, clock, "tk-cmd").run(null);

		assertThat(bearer("Bearer " + token, "GET", "/api/v1/audit-records", null).statusCode()).isEqualTo(401);
		// 다시 폐기해도 된다 (바뀌는 것이 없다). 없는 이름은 알린다.
		new ApiTokenRevocationCommand(this.tokens, this.audit, clock, "tk-cmd").run(null);
		org.assertj.core.api.Assertions
			.assertThatThrownBy(() -> new ApiTokenRevocationCommand(this.tokens, this.audit, clock, "tk-cmd-none").run(null))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("tk-cmd-none");
		// 실행 인자가 명령인 것을 알아본다: HTTP 없이 띄운다.
		assertThat(AccountCommands.requested(new String[] { "--tabnit.create-token.name=tk-x" })).isTrue();
		assertThat(AccountCommands.requested(new String[] { "--tabnit.revoke-token.name=tk-x" })).isTrue();
	}

	@Test
	void 토큰을_만들고_보고_폐기하는_것은_사용자_관리_권한이_있는_사람만_한다() throws Exception {
		HttpTestSession officer = login("tk-officer", TestRoles.OFFICER);

		assertThat(post(officer, "/api/v1/api-tokens", "{ \"name\": \"tk-by-officer\", \"permissions\": [\"READ\"] }")
			.statusCode()).isEqualTo(403);
		assertThat(officer.send("GET", "/api/v1/api-tokens", null, null).statusCode()).isEqualTo(403);
		assertThat(post(officer, "/api/v1/api-token-revocations", "{ \"name\": \"tk-by-officer\" }").statusCode())
			.isEqualTo(403);
		assertThat(this.tokens.find("tk-by-officer")).isEmpty();
	}
}
