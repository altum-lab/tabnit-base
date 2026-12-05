package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.Role;
import com.altumlab.tabnit.common.UserAccounts;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * E-28 수용 기준: 관리자가 화면에서 사용자를 만들고, 역할을 바꾸고, 잠금을 푼다. 감사 기록에 남는다 (D7 9절 "사용자 관리",
 * D2 AD-459). 대표가 더했다: 임시 비밀번호는 처음 로그인한 뒤 바꿔야 한다, 쓰지 않는 사용자는 쓰지 않음으로 바꾼다,
 * 바꾸면 그 사람의 열린 로그인이 바로 끝난다.
 *
 * <p>실제 HTTP 서버를 부른다: 열린 로그인이 끝나는 것은 세션이 있어야 볼 수 있다. 아이디와 비밀번호는 모두 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UsersHttpTests {

	private static final Instant CREATED = Instant.parse("2026-01-01T00:00:00Z");

	/** 관리자가 정해 주는 임시 비밀번호와 사용자가 스스로 정하는 비밀번호. 지어낸 값이다. */
	private static final String TEMPORARY = "지어낸-임시-비밀번호-28";

	private static final String CHOSEN = "스스로-정한-비밀번호-28";

	@Value("${local.server.port}")
	int port;

	@Autowired
	UserAccounts accounts;

	@Autowired
	AuditLog audit;

	private HttpTestSession login(String loginId, String password) throws Exception {
		HttpTestSession session = new HttpTestSession(this.port);
		session.send("GET", "/api/v1/session", null, null);
		HttpResponse<String> response = post(session, "/api/v1/session",
				"{ \"loginId\": \"" + loginId + "\", \"password\": \"" + password + "\" }");
		assertThat(response.statusCode()).as("로그인 " + loginId + ": " + response.body()).isEqualTo(200);
		return session;
	}

	private HttpTestSession admin(String loginId) throws Exception {
		this.accounts.create(loginId, HttpTestSession.PASSWORD, TestRoles.ADMIN, CREATED);
		return login(loginId, HttpTestSession.PASSWORD);
	}

	private static HttpResponse<String> post(HttpTestSession session, String path, String json) throws Exception {
		return session.send("POST", path, "application/json", json.getBytes(StandardCharsets.UTF_8));
	}

	private static HttpResponse<String> get(HttpTestSession session, String path) throws Exception {
		return session.send("GET", path, null, null);
	}

	@Test
	void 관리자가_만든_사용자는_임시_비밀번호로_로그인해_비밀번호를_바꾼_뒤에야_일할_수_있다() throws Exception {
		HttpTestSession admin = admin("um-admin-1");
		long before = this.audit.lastId();

		HttpResponse<String> created = post(admin, "/api/v1/users",
				"{ \"loginId\": \"um-new\", \"password\": \"" + TEMPORARY + "\", \"roles\": [\"FIELD_OFFICER\", \"DATA_MANAGER\"] }");

		assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
		assertThat(created.body()).contains("\"loginId\":\"um-new\"").contains("\"roles\":[\"DATA_MANAGER\",\"FIELD_OFFICER\"]")
			.contains("\"mustChangePassword\":true").contains("\"active\":true").doesNotContain(TEMPORARY);
		// 목록에 보인다. 아이디의 글자 코드 순이다. 비밀번호에 관한 것은 없다.
		String listed = get(admin, "/api/v1/users").body();
		assertThat(listed).contains("\"loginId\":\"um-new\"").doesNotContain("bcrypt").doesNotContain("password\":");
		assertThat(listed.indexOf("\"um-admin-1\"")).isLessThan(listed.indexOf("\"um-new\""));

		// 그 사람이 임시 비밀번호로 로그인한다: 바꿔야 한다고 알린다.
		HttpTestSession user = login("um-new", TEMPORARY);
		assertThat(get(user, "/api/v1/session").body()).contains("\"mustChangePassword\":true");
		// 바꾸기 전에는 다른 일을 하지 못한다.
		HttpResponse<String> blocked = get(user, "/api/v1/packs");
		assertThat(blocked.statusCode()).isEqualTo(403);
		assertThat(blocked.body()).contains("\"code\":\"PASSWORD_CHANGE_REQUIRED\"");
		assertThat(post(user, "/api/v1/action-decisions", "{}").statusCode()).isEqualTo(403);

		// 지금의 비밀번호가 틀리면 바꾸지 않는다. 새 비밀번호가 규칙에 맞지 않아도 그렇다.
		HttpResponse<String> wrong = post(user, "/api/v1/password-changes",
				"{ \"currentPassword\": \"틀린-시험용-비밀번호-0\", \"newPassword\": \"" + CHOSEN + "\" }");
		assertThat(wrong.statusCode()).isEqualTo(400);
		assertThat(wrong.body()).contains("\"code\":\"PASSWORD_CHANGE_REJECTED\"").doesNotContain(CHOSEN);
		assertThat(post(user, "/api/v1/password-changes",
				"{ \"currentPassword\": \"" + TEMPORARY + "\", \"newPassword\": \"짧다\" }").statusCode()).isEqualTo(400);
		assertThat(post(user, "/api/v1/password-changes", "{ \"currentPassword\": \"" + TEMPORARY + "\" }").statusCode())
			.isEqualTo(400);

		HttpResponse<String> changed = post(user, "/api/v1/password-changes",
				"{ \"currentPassword\": \"" + TEMPORARY + "\", \"newPassword\": \"" + CHOSEN + "\" }");

		assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
		assertThat(changed.body()).contains("\"mustChangePassword\":false").doesNotContain(CHOSEN);
		// 바꾼 그 로그인은 이어진다. 이제 일할 수 있다.
		assertThat(get(user, "/api/v1/packs").statusCode()).isEqualTo(200);
		// 새 비밀번호로만 로그인된다.
		HttpTestSession again = new HttpTestSession(this.port);
		again.send("GET", "/api/v1/session", null, null);
		assertThat(post(again, "/api/v1/session", "{ \"loginId\": \"um-new\", \"password\": \"" + TEMPORARY + "\" }").statusCode())
			.isEqualTo(401);
		login("um-new", CHOSEN);

		// 감사 기록: 만든 것과 비밀번호를 바꾼 것이 남고, 비밀번호는 어디에도 없다.
		String rows = this.audit.after(before).toString();
		assertThat(rows).contains("createUser").contains("loginId=um-new").contains("changeOwnPassword")
			.doesNotContain(TEMPORARY).doesNotContain(CHOSEN);
	}

	@Test
	void 역할을_바꾸거나_비밀번호를_다시_정하거나_쓰지_않음으로_바꾸면_그_사람의_열린_로그인이_바로_끝난다() throws Exception {
		HttpTestSession admin = admin("um-admin-2");
		this.accounts.create("um-target", HttpTestSession.PASSWORD, TestRoles.OFFICER, CREATED);
		HttpTestSession target = login("um-target", HttpTestSession.PASSWORD);
		assertThat(get(target, "/api/v1/packs").statusCode()).isEqualTo(200);
		// 담당자는 감사 기록을 보지 못한다.
		assertThat(get(target, "/api/v1/audit-records").statusCode()).isEqualTo(403);

		HttpResponse<String> promoted = post(admin, "/api/v1/user-updates",
				"{ \"loginId\": \"um-target\", \"change\": \"ROLES\", \"roles\": [\"DATA_MANAGER\", \"RULE_MANAGER\", \"FIELD_OFFICER\", \"SYSTEM_OPERATOR\"] }");

		assertThat(promoted.statusCode()).as(promoted.body()).isEqualTo(200);
		assertThat(promoted.body()).contains("\"roles\":[\"DATA_MANAGER\",\"RULE_MANAGER\",\"FIELD_OFFICER\",\"SYSTEM_OPERATOR\"]").contains("\"changed\":true");
		// 열려 있던 로그인은 끝났다. 다시 로그인하면 새 역할이다.
		HttpResponse<String> ended = get(target, "/api/v1/packs");
		assertThat(ended.statusCode()).isEqualTo(401);
		assertThat(ended.body()).contains("\"code\":\"UNAUTHENTICATED\"");
		target = login("um-target", HttpTestSession.PASSWORD);
		assertThat(get(target, "/api/v1/audit-records").statusCode()).isEqualTo(200);
		// 같은 역할로 다시 바꾸는 것은 아무것도 바꾸지 않는다: 로그인도 끝나지 않는다.
		assertThat(post(admin, "/api/v1/user-updates", "{ \"loginId\": \"um-target\", \"change\": \"ROLES\", \"roles\": [\"DATA_MANAGER\", \"RULE_MANAGER\", \"FIELD_OFFICER\", \"SYSTEM_OPERATOR\"] }")
			.body()).contains("\"changed\":false");
		assertThat(get(target, "/api/v1/packs").statusCode()).isEqualTo(200);

		// 비밀번호를 다시 정한다: 열린 로그인이 끝나고, 임시 비밀번호로 로그인하면 바꿔야 한다.
		assertThat(post(admin, "/api/v1/user-updates",
				"{ \"loginId\": \"um-target\", \"change\": \"PASSWORD\", \"password\": \"" + TEMPORARY + "\" }").statusCode())
			.isEqualTo(200);
		assertThat(get(target, "/api/v1/packs").statusCode()).isEqualTo(401);
		target = login("um-target", TEMPORARY);
		assertThat(get(target, "/api/v1/session").body()).contains("\"mustChangePassword\":true");

		// 쓰지 않음으로 바꾼다: 열린 로그인이 끝나고, 로그인하지 못하고, 담당자로 고를 사람의 목록에서 빠진다.
		assertThat(post(admin, "/api/v1/user-updates", "{ \"loginId\": \"um-target\", \"change\": \"DEACTIVATE\" }").body())
			.contains("\"active\":false");
		assertThat(get(target, "/api/v1/session").statusCode()).isEqualTo(401);
		HttpTestSession refused = new HttpTestSession(this.port);
		refused.send("GET", "/api/v1/session", null, null);
		HttpResponse<String> login = post(refused, "/api/v1/session",
				"{ \"loginId\": \"um-target\", \"password\": \"" + TEMPORARY + "\" }");
		assertThat(login.statusCode()).isEqualTo(401);
		// 쓰지 않는 계정이라는 것을 알려 주지 않는다: 틀린 비밀번호와 같은 답이다.
		assertThat(login.body()).contains("\"code\":\"LOGIN_FAILED\"");
		assertThat(get(admin, "/api/v1/assignable-users").body()).doesNotContain("um-target").contains("um-admin-2");
		// 다시 쓴다.
		assertThat(post(admin, "/api/v1/user-updates", "{ \"loginId\": \"um-target\", \"change\": \"ACTIVATE\" }").body())
			.contains("\"active\":true");
		login("um-target", TEMPORARY);
	}

	@Test
	void 막힌_로그인을_풀고_담당자와_틀린_요청과_자기_자신을_막는다() throws Exception {
		HttpTestSession admin = admin("um-admin-3");
		this.accounts.create("um-locked", HttpTestSession.PASSWORD, TestRoles.OFFICER, CREATED);
		HttpTestSession officer = login("um-locked", HttpTestSession.PASSWORD);
		// 담당자는 사용자를 보지도 바꾸지도 못한다.
		assertThat(get(officer, "/api/v1/users").statusCode()).isEqualTo(403);
		assertThat(post(officer, "/api/v1/users", "{}").statusCode()).isEqualTo(403);
		assertThat(post(officer, "/api/v1/user-updates", "{}").statusCode()).isEqualTo(403);

		// 다섯 번 틀려 막힌다. 목록에 막혔다고 보인다.
		for (int i = 0; i < 5; i++) {
			HttpTestSession wrong = new HttpTestSession(this.port);
			wrong.send("GET", "/api/v1/session", null, null);
			post(wrong, "/api/v1/session", "{ \"loginId\": \"um-locked\", \"password\": \"틀린-시험용-비밀번호-0\" }");
		}
		assertThat(get(admin, "/api/v1/users").body()).containsPattern("\"loginId\":\"um-locked\"[^}]*\"locked\":true");
		// 막힌 것을 풀면 바로 로그인된다. 풀어도 열린 로그인은 끝나지 않는다.
		HttpResponse<String> unlocked = post(admin, "/api/v1/user-updates", "{ \"loginId\": \"um-locked\", \"change\": \"UNLOCK\" }");
		assertThat(unlocked.statusCode()).isEqualTo(200);
		assertThat(unlocked.body()).contains("\"locked\":false");
		login("um-locked", HttpTestSession.PASSWORD);
		assertThat(get(officer, "/api/v1/packs").statusCode()).isEqualTo(200);

		// 틀린 요청: 어느 항목인지 알린다.
		assertThat(post(admin, "/api/v1/users", "{ \"password\": \"" + TEMPORARY + "\", \"roles\": [\"FIELD_OFFICER\", \"DATA_MANAGER\"] }").body())
			.contains("\"code\":\"MISSING_LOGIN_ID\"");
		assertThat(post(admin, "/api/v1/users", "{ \"loginId\": \"um-x\", \"password\": \"" + TEMPORARY + "\", \"roles\": [\"KING\"] }")
			.body()).contains("\"code\":\"INVALID_ROLE\"");
		assertThat(post(admin, "/api/v1/users", "{ \"loginId\": \"um-x\", \"password\": \"짧다\", \"roles\": [\"FIELD_OFFICER\", \"DATA_MANAGER\"] }").body())
			.contains("\"code\":\"USER_REJECTED\"");
		assertThat(post(admin, "/api/v1/users", "{ \"loginId\": \"Um X\", \"password\": \"" + TEMPORARY + "\", \"roles\": [\"FIELD_OFFICER\", \"DATA_MANAGER\"] }")
			.body()).contains("\"code\":\"USER_REJECTED\"");
		HttpResponse<String> duplicate = post(admin, "/api/v1/users",
				"{ \"loginId\": \"um-locked\", \"password\": \"" + TEMPORARY + "\", \"roles\": [\"FIELD_OFFICER\", \"DATA_MANAGER\"] }");
		assertThat(duplicate.statusCode()).isEqualTo(409);
		assertThat(duplicate.body()).contains("\"code\":\"USER_EXISTS\"");
		assertThat(post(admin, "/api/v1/user-updates", "{ \"loginId\": \"um-없는-사람\", \"change\": \"UNLOCK\" }").statusCode())
			.isEqualTo(404);
		assertThat(post(admin, "/api/v1/user-updates", "{ \"loginId\": \"um-locked\", \"change\": \"DELETE\" }").body())
			.contains("\"code\":\"INVALID_CHANGE\"");
		assertThat(post(admin, "/api/v1/user-updates", "{ \"loginId\": \"um-locked\", \"change\": \"ROLES\" }").body())
			.contains("\"code\":\"INVALID_ROLE\"");

		// 자기 자신의 역할을 내리거나, 자기를 쓰지 않음으로 바꾸거나, 자기 비밀번호를 이 길로 다시 정하지 못한다.
		for (String change : new String[] { "\"change\": \"ROLES\", \"roles\": [\"FIELD_OFFICER\", \"DATA_MANAGER\"]", "\"change\": \"DEACTIVATE\"",
				"\"change\": \"PASSWORD\", \"password\": \"" + TEMPORARY + "\"" }) {
			HttpResponse<String> self = post(admin, "/api/v1/user-updates", "{ \"loginId\": \"um-admin-3\", " + change + " }");
			assertThat(self.statusCode()).as(change).isEqualTo(409);
			assertThat(self.body()).contains("\"code\":\"USER_CHANGE_REJECTED\"").doesNotContain(TEMPORARY);
		}
		assertThat(get(admin, "/api/v1/users").statusCode()).isEqualTo(200);
	}

	// ── 검토가 짚은 것 ────────────────────────────────────────────

	@Test
	void 임시_비밀번호인_사람은_주소를_다르게_적어도_다른_일을_하지_못하고_막힌_것이_감사_기록에_남는다() throws Exception {
		HttpTestSession admin = admin("um-admin-4");
		post(admin, "/api/v1/users", "{ \"loginId\": \"um-temp-admin\", \"password\": \"" + TEMPORARY + "\", \"roles\": [\"DATA_MANAGER\", \"RULE_MANAGER\", \"FIELD_OFFICER\", \"SYSTEM_OPERATOR\"] }");
		HttpTestSession user = login("um-temp-admin", TEMPORARY);
		long before = this.audit.lastId();

		// 주소의 글자를 퍼센트로 적어도 같은 주소다: 막힌다.
		for (String path : new String[] { "/api/v1/users", "/%61pi/v1/users", "/api/v1/%75sers", "/%61pi/v1/audit-records" }) {
			HttpResponse<String> blocked = get(user, path);
			assertThat(blocked.statusCode()).as(path + ": " + blocked.body()).isEqualTo(403);
			assertThat(blocked.body()).as(path).contains("\"code\":\"PASSWORD_CHANGE_REQUIRED\"");
		}
		assertThat(post(user, "/%61pi/v1/user-updates", "{ \"loginId\": \"um-admin-4\", \"change\": \"DEACTIVATE\" }").statusCode())
			.isEqualTo(403);
		// 허용된 주소를 닮은 주소로도 지나가지 못한다.
		assertThat(get(user, "/api/v1/password-changes/").statusCode()).isNotEqualTo(200);
		assertThat(get(user, "/api/v1/session/x").statusCode()).isNotEqualTo(200);
		// 내 정보는 묻는다.
		assertThat(get(user, "/api/v1/session").statusCode()).isEqualTo(200);
		// 막힌 것이 감사 기록에 남는다: 누가 무엇을 부르려 했는지와 까닭.
		assertThat(this.audit.after(before)).filteredOn(row -> "accessDenied".equals(row.action()))
			.isNotEmpty()
			.allSatisfy(row -> {
				assertThat(row.actor()).isEqualTo("um-temp-admin");
				assertThat(row.detail()).isEqualTo("reason=PASSWORD_CHANGE_REQUIRED");
				assertThat(row.httpStatus()).isEqualTo(403);
			});
	}

	@Test
	void 스스로_비밀번호를_바꾸거나_명령으로_바꾸면_다른_곳에_열린_로그인이_끝나고_바꾼_로그인은_이어진다() throws Exception {
		this.accounts.create("um-two", HttpTestSession.PASSWORD, TestRoles.OFFICER, CREATED);
		HttpTestSession here = login("um-two", HttpTestSession.PASSWORD);
		HttpTestSession elsewhere = login("um-two", HttpTestSession.PASSWORD);
		String oldSession = here.cookie("JSESSIONID");

		assertThat(post(here, "/api/v1/password-changes",
				"{ \"currentPassword\": \"" + HttpTestSession.PASSWORD + "\", \"newPassword\": \"" + CHOSEN + "\" }").statusCode())
			.isEqualTo(200);

		assertThat(get(here, "/api/v1/packs").statusCode()).isEqualTo(200);
		assertThat(get(elsewhere, "/api/v1/packs").statusCode()).isEqualTo(401);
		// 바꾼 로그인의 세션 쿠키는 새것이다.
		assertThat(here.cookie("JSESSIONID")).isNotEqualTo(oldSession);
		// 서버의 명령으로 바꿔도 열린 로그인이 끝난다.
		this.accounts.changePassword("um-two", TEMPORARY);
		assertThat(get(here, "/api/v1/packs").statusCode()).isEqualTo(401);
	}

	// 카드 E-37 (D2 AD-559): 비밀번호를 바꾸는 요청이 가는 동안 같은 로그인의 다른 요청이 와도 그 로그인이 끊기지 않는다.
	// 계정의 세대가 오른 뒤 이 세션에 새 세대가 적히기 전의 틈에 온 요청이 그 세션을 끊던 것을 본다. 틈을 맞추는 시험이라
	// 여러 번 되풀이한다: 한 번이라도 끊기면 실패다.
	@Test
	void 비밀번호를_바꾸는_동안_같은_로그인의_다른_요청이_와도_그_로그인이_끊기지_않는다() throws Exception {
		java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
		for (int round = 0; round < 30; round++) {
			String loginId = "um-race-" + round;
			this.accounts.create(loginId, HttpTestSession.PASSWORD, TestRoles.OFFICER, CREATED);
			HttpTestSession here = login(loginId, HttpTestSession.PASSWORD);
			// 화면이 뒤에서 보내는 요청의 흉내: 바꾸기 전의 세션 쿠키로 쉬지 않고 묻는다.
			String cookie = "JSESSIONID=" + here.cookie("JSESSIONID");
			java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
			java.util.List<Thread> askers = new java.util.ArrayList<>();
			for (int i = 0; i < 6; i++) {
				Thread asker = new Thread(() -> {
					while (!stop.get()) {
						try {
							client.send(java.net.http.HttpRequest
								.newBuilder(java.net.URI.create("http://localhost:" + this.port + "/api/v1/notification-count"))
								.header("Cookie", cookie)
								.GET()
								.build(), HttpResponse.BodyHandlers.discarding());
						}
						catch (Exception e) {
							return;
						}
					}
				});
				asker.start();
				askers.add(asker);
			}
			HttpResponse<String> changed;
			try {
				changed = post(here, "/api/v1/password-changes",
						"{ \"currentPassword\": \"" + HttpTestSession.PASSWORD + "\", \"newPassword\": \"" + CHOSEN + "\" }");
			}
			finally {
				stop.set(true);
				for (Thread asker : askers) {
					asker.join();
				}
			}
			assertThat(changed.statusCode()).as(round + "번째: " + changed.body()).isEqualTo(200);
			// 바꾼 로그인은 이어진다 (새 세션 쿠키로).
			assertThat(get(here, "/api/v1/packs").statusCode()).as(round + "번째의 바꾼 뒤").isEqualTo(200);
		}
	}

	// 카드 E-37 의 보안 검토가 짚은 것: 지금의 비밀번호를 모르는 사람이 (훔친 세션으로) 틀린 비밀번호의 바꾸기 요청을
	// 쉬지 않고 보내고 있어도, 다른 곳에서 비밀번호가 바뀌면 그 세션은 끝난다. 바꾸기 요청이 세션을 살려 두지 못한다.
	@Test
	void 틀린_비밀번호의_바꾸기_요청을_보내고_있는_로그인도_다른_곳에서_비밀번호가_바뀌면_끝난다() throws Exception {
		this.accounts.create("um-stolen", HttpTestSession.PASSWORD, TestRoles.OFFICER, CREATED);
		HttpTestSession stolen = login("um-stolen", HttpTestSession.PASSWORD);
		String cookie = "JSESSIONID=" + stolen.cookie("JSESSIONID") + "; XSRF-TOKEN=" + stolen.cookie("XSRF-TOKEN");
		java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
		java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
		// 틀린 비밀번호라 거부된 답 (400)을 받은 수. 다른 까닭 (위조 요청 방어, 로그인 없음)으로 거부된 것은 세지 않는다.
		java.util.concurrent.atomic.AtomicInteger rejected = new java.util.concurrent.atomic.AtomicInteger();
		java.util.List<Thread> senders = new java.util.ArrayList<>();
		for (int i = 0; i < 4; i++) {
			Thread sender = new Thread(() -> {
				while (!stop.get()) {
					try {
						if (client.send(java.net.http.HttpRequest
							.newBuilder(java.net.URI.create("http://localhost:" + this.port + "/api/v1/password-changes"))
							.header("Cookie", cookie)
							.header("X-XSRF-TOKEN", stolen.cookie("XSRF-TOKEN"))
							.header("Content-Type", "application/json")
							.POST(java.net.http.HttpRequest.BodyPublishers
								.ofString("{ \"currentPassword\": \"모르는-비밀번호-0000\", \"newPassword\": \"" + CHOSEN + "\" }"))
							.build(), HttpResponse.BodyHandlers.ofString())
							.body()
							.contains("\"code\":\"PASSWORD_CHANGE_REJECTED\"")) {
							rejected.incrementAndGet();
						}
					}
					catch (Exception e) {
						return;
					}
				}
			});
			sender.start();
			senders.add(sender);
		}
		try {
			// 틀린 비밀번호의 바꾸기 요청이 실제로 그 까닭으로 거부되고 있는 것을 본 뒤에 한다.
			for (int waited = 0; rejected.get() < 2 && waited < 200; waited++) {
				Thread.sleep(25);
			}
			assertThat(rejected.get()).as("틀린 비밀번호로 거부된 바꾸기 요청").isGreaterThanOrEqualTo(2);
			// 다른 곳에서 비밀번호가 바뀐다 (서버의 명령). 세대가 오른다.
			this.accounts.changePassword("um-stolen", TEMPORARY);
			// 그 뒤로 그 세션의 요청은 받지 않는다. 틀린 바꾸기 요청이 오가는 중에도 그렇다.
			for (int i = 0; i < 20; i++) {
				assertThat(client.send(java.net.http.HttpRequest
					.newBuilder(java.net.URI.create("http://localhost:" + this.port + "/api/v1/packs"))
					.header("Cookie", cookie)
					.GET()
					.build(), HttpResponse.BodyHandlers.discarding()).statusCode()).as(i + "번째").isEqualTo(401);
			}
		}
		finally {
			stop.set(true);
			for (Thread sender : senders) {
				sender.join();
			}
		}
		assertThat(get(stolen, "/api/v1/packs").statusCode()).isEqualTo(401);
	}

	@Test
	void 너무_긴_아이디를_잘라_받지_않고_쓰지_않는_사용자의_로그인은_없는_아이디와_글자까지_같은_답이다() throws Exception {
		HttpTestSession admin = admin("um-admin-5");
		String fifty = "um-long-" + "a".repeat(42);
		this.accounts.create(fifty, HttpTestSession.PASSWORD, TestRoles.OFFICER, CREATED);

		// 앞의 50자가 있는 계정과 같은 51자의 아이디: 그 계정을 바꾸지 않는다. 만들지도 않는다.
		HttpResponse<String> update = post(admin, "/api/v1/user-updates", "{ \"loginId\": \"" + fifty + "b\", \"change\": \"DEACTIVATE\" }");
		assertThat(update.statusCode()).as(update.body()).isEqualTo(404);
		assertThat(this.accounts.state(fifty).orElseThrow().active()).isTrue();
		HttpResponse<String> create = post(admin, "/api/v1/users",
				"{ \"loginId\": \"um-cut-" + "c".repeat(44) + "\", \"password\": \"" + TEMPORARY + "\", \"roles\": [\"FIELD_OFFICER\", \"DATA_MANAGER\"] }");
		assertThat(create.statusCode()).isEqualTo(400);
		assertThat(create.body()).contains("\"code\":\"USER_REJECTED\"");
		assertThat(this.accounts.find("um-cut-" + "c".repeat(43))).isEmpty();
		// 막혀 있지 않은 사용자의 막힘을 풀면 바뀐 것이 없다.
		assertThat(post(admin, "/api/v1/user-updates", "{ \"loginId\": \"" + fifty + "\", \"change\": \"UNLOCK\" }").body())
			.contains("\"changed\":false");

		// 쓰지 않는 사용자와 없는 아이디의 로그인: 본문이 글자까지 같다.
		post(admin, "/api/v1/user-updates", "{ \"loginId\": \"" + fifty + "\", \"change\": \"DEACTIVATE\" }");
		HttpTestSession one = new HttpTestSession(this.port);
		one.send("GET", "/api/v1/session", null, null);
		HttpResponse<String> inactive = post(one, "/api/v1/session",
				"{ \"loginId\": \"" + fifty + "\", \"password\": \"" + HttpTestSession.PASSWORD + "\" }");
		HttpResponse<String> absent = post(one, "/api/v1/session",
				"{ \"loginId\": \"um-없는-사람\", \"password\": \"" + HttpTestSession.PASSWORD + "\" }");
		assertThat(inactive.statusCode()).isEqualTo(401);
		assertThat(inactive.body()).isEqualTo(absent.body());
	}
}
