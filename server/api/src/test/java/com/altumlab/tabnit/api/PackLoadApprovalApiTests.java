package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.ApiTokens;
import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.Permission;
import com.altumlab.tabnit.common.Role;
import com.altumlab.tabnit.common.UserAccountDetail;
import com.altumlab.tabnit.common.UserAccounts;
import com.altumlab.tabnit.pack.PackLoadRequests;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * B-33: 승인을 요구하는 설치 (설치 설정 tabnit.pack-load.approval-required=true)에서는 Pack 을 올린 사람과 승인한 사람이
 * 달라야 적재된다 (D7 10절 "적재의 승인", D2 AD-498). 승인 전의 Pack 은 적재되지 않은 것이다.
 *
 * <p>모든 이름은 지어낸 것이다. 시험마다 다른 Pack 식별자를 쓴다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class PackLoadApprovalApiTests {

	private static final Path PACKS = createPacksDirectory();

	private static final String UPLOADER = "pla-uploader";

	private static final String APPROVER = "pla-approver";

	@Autowired
	WebApplicationContext context;

	@Autowired
	AuditLog audit;

	@Autowired
	ApiTokens tokens;

	@Autowired
	UserAccounts accounts;

	@Autowired
	PackLoading loading;

	@Autowired
	PackLoadRequests requests;

	MockMvc mvc;

	@DynamicPropertySource
	static void settings(DynamicPropertyRegistry registry) {
		registry.add("tabnit.packs-dir", PACKS::toString);
		registry.add("tabnit.pack-load.approval-required", () -> "true");
	}

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	@Test
	void 올린_사람이_아닌_사람이_승인해야_적재되고_둘이_적재_이력과_감사_기록에_남는다() throws Exception {
		PackCopies.copyInto(PACKS, "pla-first", text -> text);
		long mark = this.audit.lastId();

		// 승인을 요구하는 설치에서는 한 번에 적재하는 길이 닫힌다.
		as(UPLOADER, post("/api/v1/pack-loads"), "{\"packId\":\"pla-first\"}").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("PACK_LOAD_APPROVAL_REQUIRED")));
		// 폴더의 목록이 승인을 요구하는 설치인지 알려 준다.
		this.mvc.perform(get("/api/v1/pack-folders").with(user(UPLOADER).roles("RULE_MANAGER")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.approvalRequired", is(true)));

		request(UPLOADER, "pla-first").andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome", is("REQUESTED")))
			.andExpect(jsonPath("$.request.packId", is("pla-first")))
			.andExpect(jsonPath("$.request.seq", is(1)))
			.andExpect(jsonPath("$.request.status", is("PENDING")))
			.andExpect(jsonPath("$.request.requestedBy", is(UPLOADER)))
			.andExpect(jsonPath("$.request.previousVersion", nullValue()))
			.andExpect(jsonPath("$.request.decidedBy", nullValue()));

		// 승인 전의 Pack 은 적재되지 않은 것이다.
		this.mvc.perform(get("/api/v1/packs").with(user(UPLOADER).roles("RULE_MANAGER")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.packs[?(@.packId == 'pla-first')]", hasSize(0)));
		this.mvc.perform(get("/api/v1/pack-folders").with(user(UPLOADER).roles("RULE_MANAGER")))
			.andExpect(jsonPath("$.folders[?(@.packId == 'pla-first')].loaded", is(List.of(false))));

		// 올린 사람은 자기 요청을 승인하지 못한다. 요청은 그대로 기다린다.
		decide(UPLOADER, "pla-first", 1, "APPROVE").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("PACK_LOAD_SAME_PERSON")));
		this.mvc.perform(get("/api/v1/packs").with(user(UPLOADER).roles("RULE_MANAGER")))
			.andExpect(jsonPath("$.packs[?(@.packId == 'pla-first')]", hasSize(0)));

		// 다른 사람이 승인하면 그때 적재된다.
		decide(APPROVER, "pla-first", 1, "APPROVE").andExpect(status().isOk())
			.andExpect(jsonPath("$.status", is("APPROVED")))
			.andExpect(jsonPath("$.outcome", is("LOADED")));
		this.mvc.perform(get("/api/v1/packs").with(user(UPLOADER).roles("RULE_MANAGER")))
			.andExpect(jsonPath("$.packs[?(@.packId == 'pla-first')]", hasSize(1)));

		// 적재 이력: 누가 올렸고 누가 승인했는가.
		this.mvc.perform(get("/api/v1/pack-loads").param("packId", "pla-first").with(user(UPLOADER).roles("RULE_MANAGER")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.loads", hasSize(1)))
			.andExpect(jsonPath("$.loads[0].loadedBy", is(UPLOADER)))
			.andExpect(jsonPath("$.loads[0].approvedBy", is(APPROVER)));
		// 요청의 목록: 판정한 사람과 그 적재의 차례.
		this.mvc
			.perform(get("/api/v1/pack-load-requests").param("packId", "pla-first").with(user(APPROVER).roles("RULE_MANAGER")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total", is(1)))
			.andExpect(jsonPath("$.requests[0].status", is("APPROVED")))
			.andExpect(jsonPath("$.requests[0].requestedBy", is(UPLOADER)))
			.andExpect(jsonPath("$.requests[0].decidedBy", is(APPROVER)))
			.andExpect(jsonPath("$.requests[0].loadSeq", is(1)));

		// 감사 기록: 요청과 승인이 누구의 것인지 남는다.
		List<String> rows = this.audit.after(mark)
			.stream()
			.filter(row -> row.detail() != null && !row.detail().isEmpty())
			.map(row -> row.actor() + " " + row.action() + " " + row.target() + " " + row.detail())
			.toList();
		// 승인할 다른 사람이 있는지도 남는다. 그 값은 저장소의 계정에 달렸다 (이 시험의 사람들은 계정이 아니다).
		assertThat(rows).anyMatch(row -> row
			.matches(UPLOADER + " requestPackLoad packId=pla-first outcome=REQUESTED; seq=1; approverAvailable=(true|false)"));
		assertThat(rows).contains(
				APPROVER + " decidePackLoad packId=pla-first; seq=1 decision=APPROVE; outcome=LOADED; requestedBy=" + UPLOADER);

		// 이미 판정한 요청은 다시 판정하지 못한다.
		decide(APPROVER, "pla-first", 1, "REJECT").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("PACK_LOAD_REQUEST_NOT_PENDING")));
		// 바뀐 것이 없는 Pack 은 요청을 만들지 않는다.
		request(UPLOADER, "pla-first").andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome", is("UNCHANGED")))
			.andExpect(jsonPath("$.request", nullValue()));
	}

	@Test
	void 반려한_요청은_적재되지_않고_기다리는_요청은_Pack_마다_하나다() throws Exception {
		PackCopies.copyInto(PACKS, "pla-reject", text -> text);

		request(UPLOADER, "pla-reject").andExpect(status().isOk()).andExpect(jsonPath("$.request.seq", is(1)));
		// 기다리는 요청이 있으면 새 요청을 받지 않는다.
		request(APPROVER, "pla-reject").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("PACK_LOAD_REQUEST_PENDING")));

		decide(APPROVER, "pla-reject", 1, "REJECT").andExpect(status().isOk())
			.andExpect(jsonPath("$.status", is("REJECTED")))
			.andExpect(jsonPath("$.outcome", nullValue()));
		this.mvc.perform(get("/api/v1/packs").with(user(UPLOADER).roles("RULE_MANAGER")))
			.andExpect(jsonPath("$.packs[?(@.packId == 'pla-reject')]", hasSize(0)));

		// 반려한 뒤에는 다시 요청할 수 있다. 올린 사람은 자기 요청을 거둘 (반려할) 수 있다.
		request(UPLOADER, "pla-reject").andExpect(status().isOk()).andExpect(jsonPath("$.request.seq", is(2)));
		decide(UPLOADER, "pla-reject", 2, "REJECT").andExpect(status().isOk()).andExpect(jsonPath("$.status", is("REJECTED")));
		this.mvc
			.perform(get("/api/v1/pack-load-requests").param("packId", "pla-reject").with(user(APPROVER).roles("RULE_MANAGER")))
			.andExpect(jsonPath("$.total", is(2)))
			// 새것부터다.
			.andExpect(jsonPath("$.requests[0].seq", is(2)))
			.andExpect(jsonPath("$.requests[0].decidedBy", is(UPLOADER)))
			.andExpect(jsonPath("$.requests[1].seq", is(1)))
			.andExpect(jsonPath("$.requests[1].loadSeq", nullValue()));
		// 기다리는 것만 고른다.
		this.mvc
			.perform(get("/api/v1/pack-load-requests").param("status", "PENDING").param("packId", "pla-reject")
				.with(user(APPROVER).roles("RULE_MANAGER")))
			.andExpect(jsonPath("$.total", is(0)));
	}

	@Test
	void 요청한_뒤에_폴더가_바뀌면_승인을_받지_않는다() throws Exception {
		Path pack = PackCopies.copyInto(PACKS, "pla-changed", text -> text);
		request(UPLOADER, "pla-changed").andExpect(status().isOk());

		// 승인한 것과 적재되는 것이 같아야 한다: 정의 파일이 아닌 파일이 바뀌어도 받지 않는다.
		Path extra = pack.resolve("questions").resolve("added-after-request.txt");
		Files.createDirectories(extra.getParent());
		Files.writeString(extra, "요청한 뒤에 더한 파일", StandardCharsets.UTF_8);
		decide(APPROVER, "pla-changed", 1, "APPROVE").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("PACK_FOLDER_CHANGED")));
		this.mvc.perform(get("/api/v1/packs").with(user(UPLOADER).roles("RULE_MANAGER")))
			.andExpect(jsonPath("$.packs[?(@.packId == 'pla-changed')]", hasSize(0)));
		// 요청은 그대로 기다린다: 폴더를 되돌리면 승인할 수 있다.
		Files.delete(extra);
		// 폴더 안에 바로가기가 생겼다: 가리키는 곳은 승인한 뒤에도 바뀔 수 있어 받지 않는다. 서버의 경로를 담지 않는다.
		Path outside = Files.writeString(PACKS.resolve("pla-changed-outside.txt"), "폴더 밖의 파일", StandardCharsets.UTF_8);
		Path link = Files.createSymbolicLink(pack.resolve("linked.txt"), outside);
		decide(APPROVER, "pla-changed", 1, "APPROVE").andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code", is("PACK_INVALID")))
			.andExpect(jsonPath("$.problems[0].file", is("linked.txt")))
			.andExpect(jsonPath("$.problems[0].message", org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(PACKS.toString()))));
		Files.delete(link);
		decide(APPROVER, "pla-changed", 1, "APPROVE").andExpect(status().isOk()).andExpect(jsonPath("$.outcome", is("LOADED")));
	}

	@Test
	void 고친_Pack_의_요청은_앞의_버전을_알려_주고_승인하면_바뀐다() throws Exception {
		PackCopies.copyInto(PACKS, "pla-update", text -> text);
		request(UPLOADER, "pla-update").andExpect(status().isOk());
		decide(APPROVER, "pla-update", 1, "APPROVE").andExpect(status().isOk());

		PackCopies.copyInto(PACKS, "pla-update", text -> text + "\n# 고친 것\n");
		request(APPROVER, "pla-update").andExpect(status().isOk())
			.andExpect(jsonPath("$.request.seq", is(2)))
			.andExpect(jsonPath("$.request.previousVersion", is("1")))
			.andExpect(jsonPath("$.request.packVersion", is("2")));
		// 승인 전에는 앞의 정의가 그대로 쓰인다.
		this.mvc.perform(get("/api/v1/pack-loads").param("packId", "pla-update").with(user(UPLOADER).roles("RULE_MANAGER")))
			.andExpect(jsonPath("$.loads", hasSize(1)));
		decide(UPLOADER, "pla-update", 2, "APPROVE").andExpect(status().isOk());
		this.mvc.perform(get("/api/v1/pack-loads").param("packId", "pla-update").with(user(UPLOADER).roles("RULE_MANAGER")))
			.andExpect(jsonPath("$.loads", hasSize(2)))
			.andExpect(jsonPath("$.loads[0].loadedBy", is(APPROVER)))
			.andExpect(jsonPath("$.loads[0].approvedBy", is(UPLOADER)));
	}

	@Test
	void 틀린_Pack_은_요청할_때_거부한다() throws Exception {
		PackCopies.copyInto(PACKS, "pla-broken", text -> text.replace("tabnit:packVersion", "tabnit:noSuchThing"));

		request(UPLOADER, "pla-broken").andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code", is("PACK_INVALID")));
		this.mvc
			.perform(get("/api/v1/pack-load-requests").param("packId", "pla-broken").with(user(APPROVER).roles("RULE_MANAGER")))
			.andExpect(jsonPath("$.total", is(0)));
		request(UPLOADER, "없는-폴더").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code", is("INVALID_PACK_ID")));
		request(UPLOADER, "pla-no-such-folder").andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code", is("PACK_FOLDER_NOT_FOUND")));
	}

	@Test
	void 승인을_켠_설치는_토큰의_요청도_판정도_받지_않는다() throws Exception {
		PackCopies.copyInto(PACKS, "pla-token", text -> text);
		// 이 제품의 토큰의 값은 정해진 앞 글자로 시작한다. 지어낸 값이다.
		String secret = ApiTokenSecrets.PREFIX + "pla-token-secret-0123456789-abcdefghij";
		// 토큰은 사용자 관리 권한이 있는 pla-admin 이 만들었다.
		this.tokens.issue("pla-robot", secret, Set.of(Permission.READ, Permission.PACK_MANAGE), "pla-admin",
				Instant.parse("2026-07-01T00:00:00Z"), null);
		long mark = this.audit.lastId();

		// 토큰의 요청은 받지 않는다 (D2 AD-502): 남이 만들어 준 토큰으로 요청하고 자기 로그인으로 승인하는 길을 닫는다.
		this.mvc
			.perform(post("/api/v1/pack-load-requests").header("Authorization", "Bearer " + secret)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"packId\":\"pla-token\"}"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code", is("PACK_LOAD_REQUEST_NEEDS_LOGIN")));
		this.mvc
			.perform(get("/api/v1/pack-load-requests").param("packId", "pla-token").with(user(APPROVER).roles("RULE_MANAGER")))
			.andExpect(jsonPath("$.total", is(0)));
		// 앞서 남은 토큰의 요청 (이 규칙의 앞에 남은 것)은 pack 의 길로 만든다: 그 요청의 규칙은 그대로다.
		this.requests.request(this.loading.check("pla-token"), "token:pla-robot", Instant.parse("2026-07-01T00:00:00Z"));
		for (String decision : new String[] { "APPROVE", "REJECT" }) {
			this.mvc
				.perform(post("/api/v1/pack-load-decisions").header("Authorization", "Bearer " + secret)
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"packId\":\"pla-token\",\"seq\":1,\"decision\":\"" + decision + "\"}"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code", is("PACK_LOAD_DECISION_NEEDS_LOGIN")));
		}
		// 토큰을 만든 사람은 그 토큰이 올린 요청을 승인하지 못한다: 혼자 요청하고 승인하는 길이다. 거둘 수는 있다.
		decide("pla-admin", "pla-token", 1, "APPROVE").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("PACK_LOAD_SAME_PERSON")));
		this.mvc.perform(get("/api/v1/packs").with(user(UPLOADER).roles("RULE_MANAGER")))
			.andExpect(jsonPath("$.packs[?(@.packId == 'pla-token')]", hasSize(0)));
		assertThat(this.audit.after(mark).stream().map(row -> row.actor() + " " + row.action() + " " + row.detail()).toList())
			.contains("pla-admin decidePackLoad decision=APPROVE; rejected=SAME_PERSON");
		// 다른 사람은 승인한다.
		decide(APPROVER, "pla-token", 1, "APPROVE").andExpect(status().isOk());
	}

	@Test
	void 승인할_다른_사람이_있는지를_요청할_때_알려_준다() throws Exception {
		PackCopies.copyInto(PACKS, "pla-alone", text -> text);
		Instant at = Instant.parse("2026-07-01T00:00:00Z");
		// 판단: 쓰는 계정 가운데 요청한 사람이 아니고 Pack 관리 권한이 있는 사람이 있는가.
		UserAccountDetail me = new UserAccountDetail("pla-me", Set.of(Role.RULE_MANAGER), true, false, null, at);
		UserAccountDetail officer = new UserAccountDetail("pla-field", Set.of(Role.FIELD_OFFICER), true, false, null, at);
		UserAccountDetail resting = new UserAccountDetail("pla-resting", Set.of(Role.RULE_MANAGER), false, false, null, at);
		UserAccountDetail other = new UserAccountDetail("pla-other", Set.of(Role.FIELD_OFFICER, Role.RULE_MANAGER), true, false, null, at);
		assertThat(PackLoadRequestsController.approverAvailable(List.of(), "pla-me")).isFalse();
		assertThat(PackLoadRequestsController.approverAvailable(List.of(me, officer, resting), "pla-me")).isFalse();
		assertThat(PackLoadRequestsController.approverAvailable(List.of(me, officer, resting, other), "pla-me")).isTrue();
		assertThat(PackLoadRequestsController.approverAvailable(List.of(me), "pla-somebody")).isTrue();

		// 답에 담긴다. Pack 관리 권한이 있는 다른 계정을 하나 만든 뒤다.
		this.accounts.create("pla-second-manager", "pla-password-0123456789", Set.of(Role.RULE_MANAGER), at);
		request(UPLOADER, "pla-alone").andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome", is("REQUESTED")))
			.andExpect(jsonPath("$.approverAvailable", is(true)));
	}

	@Test
	void 판정의_입력이_틀리면_무엇이_틀렸는지_알려_준다() throws Exception {
		as(APPROVER, post("/api/v1/pack-load-decisions"), "{}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("MISSING_PACK_ID")));
		as(APPROVER, post("/api/v1/pack-load-decisions"), "{\"packId\":\"pla-x\",\"decision\":\"APPROVE\"}")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_SEQ")));
		for (String seq : new String[] { "0", "-1", "1.5", "\"1\"", "99999999999999999999" }) {
			as(APPROVER, post("/api/v1/pack-load-decisions"), "{\"packId\":\"pla-x\",\"seq\":" + seq + ",\"decision\":\"APPROVE\"}")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code", is("INVALID_SEQ")));
		}
		for (String decision : new String[] { "\"approve\"", "\"MAYBE\"", "1", "null" }) {
			as(APPROVER, post("/api/v1/pack-load-decisions"), "{\"packId\":\"pla-x\",\"seq\":1,\"decision\":" + decision + "}")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code", is("INVALID_DECISION")));
		}
		long mark = this.audit.lastId();
		decide(APPROVER, "pla-none", 1, "APPROVE").andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code", is("PACK_LOAD_REQUEST_NOT_FOUND")))
			.andExpect(jsonPath("$.field", is("seq")));
		// 없는 요청의 판정도 까닭과 함께 감사 기록에 남는다.
		assertThat(this.audit.after(mark).stream().map(row -> row.action() + " " + row.detail()).toList())
			.contains("decidePackLoad decision=APPROVE; rejected=NOT_FOUND");
		// 빈 packId 는 "모든 Pack" 이 아니다.
		this.mvc.perform(get("/api/v1/pack-load-requests").param("packId", "").with(user(APPROVER).roles("RULE_MANAGER")))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("MISSING_PACK_ID")));
		this.mvc.perform(get("/api/v1/pack-load-requests").param("status", "WAITING").with(user(APPROVER).roles("RULE_MANAGER")))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_STATUS")));
		// Pack 관리 권한이 없으면 요청도 판정도 목록도 못 한다.
		for (MockHttpServletRequestBuilder call : List.of(post("/api/v1/pack-load-requests"), post("/api/v1/pack-load-decisions"))) {
			this.mvc
				.perform(call.with(user("pla-officer").roles("FIELD_OFFICER")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
					.content("{}"))
				.andExpect(status().isForbidden());
		}
		this.mvc.perform(get("/api/v1/pack-load-requests").with(user("pla-officer").roles("FIELD_OFFICER")))
			.andExpect(status().isForbidden());
	}

	// B-36 (D2 AD-540): 승인을 요구하는 설치에서는 되돌리기도 요청과 승인을 거친다.
	@Test
	void 되돌리기도_요청으로_남고_다른_사람이_승인해야_되돌려진다() throws Exception {
		PackCopies.copyInto(PACKS, "pla-rollback", text -> text);
		request(UPLOADER, "pla-rollback").andExpect(status().isOk());
		decide(APPROVER, "pla-rollback", 1, "APPROVE").andExpect(status().isOk());
		PackCopies.copyInto(PACKS, "pla-rollback", text -> text + "\n# 고친 것\n");
		request(UPLOADER, "pla-rollback").andExpect(status().isOk());
		decide(APPROVER, "pla-rollback", 2, "APPROVE").andExpect(status().isOk());

		// 바로 되돌리지는 못한다.
		as(UPLOADER, post("/api/v1/pack-rollbacks"), "{\"packId\":\"pla-rollback\",\"seq\":1}").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("PACK_LOAD_APPROVAL_REQUIRED")));
		// 되돌리기를 요청한다: 어느 적재로 되돌리려는지가 요청에 남는다.
		as(UPLOADER, post("/api/v1/pack-load-requests"), "{\"packId\":\"pla-rollback\",\"rollbackToSeq\":1}")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome", is("REQUESTED")))
			.andExpect(jsonPath("$.request.seq", is(3)))
			.andExpect(jsonPath("$.request.rollbackToSeq", is(1)))
			.andExpect(jsonPath("$.request.packVersion", is("1")))
			.andExpect(jsonPath("$.request.previousVersion", is("2")));
		as(UPLOADER, post("/api/v1/pack-load-requests"), "{\"packId\":\"pla-rollback\",\"rollbackToSeq\":\"1\"}")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_SEQ")));
		// 올린 사람은 승인하지 못하고, 다른 사람이 승인하면 되돌려진다.
		decide(UPLOADER, "pla-rollback", 3, "APPROVE").andExpect(status().is4xxClientError());
		decide(APPROVER, "pla-rollback", 3, "APPROVE").andExpect(status().isOk())
			.andExpect(jsonPath("$.status", is("APPROVED")))
			.andExpect(jsonPath("$.outcome", is("ROLLED_BACK")));
		this.mvc.perform(get("/api/v1/pack-loads").param("packId", "pla-rollback").with(user(UPLOADER).roles("RULE_MANAGER")))
			.andExpect(jsonPath("$.loads", hasSize(3)))
			.andExpect(jsonPath("$.loads[0].outcome", is("ROLLED_BACK")))
			.andExpect(jsonPath("$.loads[0].rolledBackToSeq", is(1)))
			.andExpect(jsonPath("$.loads[0].loadedBy", is(UPLOADER)))
			.andExpect(jsonPath("$.loads[0].approvedBy", is(APPROVER)));
	}

	// ── 도우미 ──────────────────────────────────────────────────

	private ResultActions request(String who, String packId) throws Exception {
		return as(who, post("/api/v1/pack-load-requests"), "{\"packId\":\"" + packId + "\"}");
	}

	private ResultActions decide(String who, String packId, int seq, String decision) throws Exception {
		return as(who, post("/api/v1/pack-load-decisions"),
				"{\"packId\":\"" + packId + "\",\"seq\":" + seq + ",\"decision\":\"" + decision + "\"}");
	}

	/** Pack 관리 권한만 가진 사람으로 부른다. */
	private ResultActions as(String who, MockHttpServletRequestBuilder call, String body) throws Exception {
		return this.mvc
			.perform(call.with(user(who).roles("RULE_MANAGER")).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private static Path createPacksDirectory() {
		try {
			return Files.createTempDirectory("tabnit-pack-load-approval").toRealPath();
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

}
