package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.Role;
import com.altumlab.tabnit.common.UserAccounts;
import com.altumlab.tabnit.pack.PackDefinitions;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * E-06 수용 기준: 담당자는 확정만, 관리자는 Pack 적재까지 할 수 있다. 규격은 docs/api/openapi.yaml 의 loadPack,
 * 규칙은 D7 2절(역할)과 10절(Pack 적재)이다.
 *
 * <p>관리자는 담당자의 일을 모두 한다 (D2 AD-270). Pack 은 서버의 Pack 폴더에서 이름으로 골라 적재한다 (D2 AD-272).
 * 이 시험의 Pack 폴더는 임시 폴더이고, 그 안의 Pack 은 시험용 Pack 의 사본이다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RolesApiTests {

	/** 시험용으로 지어낸 비밀번호. 실제 계정의 것이 아니다. */
	private static final String PASSWORD = "지어낸-시험용-비밀번호-4";

	/** 서버의 Pack 폴더. 설치 설정 tabnit.packs-dir 로 넘긴다. */
	private static final Path PACKS = createPacksDirectory();

	private static final RequestPostProcessor OFFICER = user("role-officer").roles(TestRoles.OFFICER_NAMES);

	private static final RequestPostProcessor ADMIN = user("role-admin").roles(TestRoles.ADMIN_NAMES);

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	UserAccounts accounts;

	@Autowired
	PackDefinitions definitions;

	@Autowired
	Clock clock;

	@Autowired
	EditionProcessing processing;

	MockMvc mvc;

	@DynamicPropertySource
	static void packsDirectory(DynamicPropertyRegistry registry) {
		registry.add("tabnit.packs-dir", PACKS::toString);
	}

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	// ── E-29 수용 기준: API 는 권한의 이름으로 지키고, 네 역할의 허용 표가 정한 것과 같다 (D2 AD-470, AD-486) ───

	/** 요청 하나와, 그것을 부를 수 있는 역할. 비어 있으면 모든 역할이다 (보기). */
	private record Guarded(String what, org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder<?> request,
			com.altumlab.tabnit.common.Role only) {
	}

	private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder json(String path) {
		return post(path).contentType(MediaType.APPLICATION_JSON).content("{}");
	}

	@Test
	void 네_역할이_부를_수_있는_API_가_허용_표와_같다() throws Exception {
		com.altumlab.tabnit.common.Role data = com.altumlab.tabnit.common.Role.DATA_MANAGER;
		com.altumlab.tabnit.common.Role rule = com.altumlab.tabnit.common.Role.RULE_MANAGER;
		com.altumlab.tabnit.common.Role field = com.altumlab.tabnit.common.Role.FIELD_OFFICER;
		com.altumlab.tabnit.common.Role operator = com.altumlab.tabnit.common.Role.SYSTEM_OPERATOR;
		java.util.List<Guarded> table = java.util.List.of(
				// 보기: 모든 역할.
				new Guarded("Pack 의 목록", get("/api/v1/packs"), null),
				new Guarded("제품의 API 규격", get("/api/v1/api-contract"), null),
				new Guarded("수집의 이력", get("/api/v1/source-collection-runs").param("sourceId", "999999999"), null),
				new Guarded("조치의 목록", get("/api/v1/actions").param("packId", "없는-pack"), null),
				new Guarded("규칙 돌려 보기", get("/api/v1/rule-simulation").param("changeEventId", "없는-변동"), null),
				new Guarded("철회의 차례 보기", get("/api/v1/change-event-withdrawals").param("changeEventId", "없는-변동"), null),
				new Guarded("자기 수신함", get("/api/v1/notifications"), null),
				new Guarded("모의 발송함", get("/api/v1/mock-mails"), operator),
				// 백업 (카드 E-36): 모두 시스템 권한이다. 백업은 저장소의 모든 자료다.
				new Guarded("백업의 목록", get("/api/v1/backups"), operator),
				new Guarded("지금 백업", post("/api/v1/backups"), operator),
				new Guarded("모델 자리의 연결 시험", post("/api/v1/document-model-tests"), operator),
				new Guarded("백업 파일 내려받기", get("/api/v1/backup-files"), operator),
				new Guarded("백업의 곁의 파일 올리기", json("/api/v1/backup-summary-uploads"), operator),
				new Guarded("백업 파일 올리기",
						post("/api/v1/backup-uploads").contentType(MediaType.APPLICATION_OCTET_STREAM).content(new byte[] { 1 }), operator),
				new Guarded("백업으로 복원", json("/api/v1/backup-restores"), operator),
				new Guarded("소스의 목록", get("/api/v1/sources").param("packId", "없는-pack"), null),
				new Guarded("수신함의 읽음 표시", json("/api/v1/notification-reads"), null),
				// 판 올리기: 데이터 관리자.
				new Guarded("판 올리기", multipart("/api/v1/editions"), data),
				new Guarded("매핑에 돌려 보기", multipart("/api/v1/mapping-tests"), data),
				new Guarded("개체 등록", json("/api/v1/entities"), data),
				new Guarded("격리된 행의 판정", json("/api/v1/quarantine-decisions"), data),
				new Guarded("읽지 못한 행의 확인", json("/api/v1/unreadable-row-acknowledgements"), data),
				new Guarded("남긴 판정 끄기", json("/api/v1/quarantine-rule-updates"), data),
				new Guarded("관계 등록", json("/api/v1/relations"), data),
				new Guarded("관계 끝내기", json("/api/v1/relation-ends"), data),
				// 문서 통합 (꺼져 있어도 권한이 먼저다: 권한이 없으면 403, 있으면 그 뒤의 확인으로 간다).
				new Guarded("문서의 개정 올리기", multipart("/api/v1/documents"), data),
				new Guarded("문서의 개정 거두기", json("/api/v1/document-revision-withdrawals"), data),
				new Guarded("문서의 연결 확인", json("/api/v1/document-link-decisions"), data),
				new Guarded("문서의 개정 확정", json("/api/v1/document-revision-confirmations"), data),
				new Guarded("모델의 연결 제안", json("/api/v1/document-link-suggestions"), data),
				new Guarded("조각의 벡터 만들기", json("/api/v1/document-embeddings"), data),
				new Guarded("관계를 파일에 맡기기", json("/api/v1/relation-releases"), data),
				new Guarded("변동 피드", multipart("/api/v1/change-feeds"), data),
				new Guarded("소스에서 읽어 오기", json("/api/v1/source-collections"), data),
				new Guarded("소스의 수집을 지금 돌리기", json("/api/v1/source-collection-runs"), data),
				new Guarded("소스에 예약 적기", json("/api/v1/source-schedules"), data),
				// 조치 결정: 현업 담당자.
				new Guarded("조치의 결정", json("/api/v1/action-decisions"), field),
				new Guarded("조치를 한 번에 바꾸기", json("/api/v1/action-bulk-decisions"), field),
				new Guarded("담당자 바꾸기", json("/api/v1/action-assignments"), field),
				// Pack 관리: 규칙 관리자.
				new Guarded("Pack 적재", json("/api/v1/pack-loads"), rule),
				new Guarded("Pack 되돌리기", json("/api/v1/pack-rollbacks"), rule),
				new Guarded("규칙의 작업 사본 보기", get("/api/v1/rule-draft"), rule),
				new Guarded("규칙의 작업 사본 만들기", json("/api/v1/rule-drafts"), rule),
				new Guarded("규칙의 작업 사본에 규칙 넣기", json("/api/v1/rule-draft-rules"), rule),
				new Guarded("규칙의 작업 사본에서 규칙 지우기", json("/api/v1/rule-draft-rule-removals"), rule),
				new Guarded("작업 사본의 정의에 속성 넣기", json("/api/v1/rule-draft-attributes"), rule),
				new Guarded("작업 사본의 정의의 이름표 고치기", json("/api/v1/rule-draft-labels"), rule),
				new Guarded("작업 사본에서 더한 속성 지우기", json("/api/v1/rule-draft-attribute-removals"), rule),
				new Guarded("작업 사본의 정의에 개체 유형 더하기", json("/api/v1/rule-draft-entity-types"), rule),
				new Guarded("작업 사본에서 더한 개체 유형 지우기", json("/api/v1/rule-draft-entity-type-removals"), rule),
				new Guarded("작업 사본의 정의에 관계 유형 더하기", json("/api/v1/rule-draft-relation-types"), rule),
				new Guarded("작업 사본에서 더한 관계 유형 지우기", json("/api/v1/rule-draft-relation-type-removals"), rule),
				new Guarded("작업 사본의 온톨로지의 초안 청하기", json("/api/v1/rule-draft-ontology-suggestions"), rule),
				new Guarded("규칙의 작업 사본의 검토 요청", json("/api/v1/rule-draft-submissions"), rule),
				new Guarded("규칙의 작업 사본의 판정", json("/api/v1/rule-draft-decisions"), rule),
				new Guarded("규칙의 작업 사본 버리기", json("/api/v1/rule-draft-discards"), rule),
				new Guarded("규칙의 작업 사본의 사전 점검", json("/api/v1/rule-draft-checks"), rule),
				new Guarded("규칙의 작업 사본의 배포", json("/api/v1/rule-draft-deployments"), rule),
				new Guarded("규칙의 작업 사본에 결정표 넣기", json("/api/v1/rule-draft-tables"), rule),
				new Guarded("규칙의 작업 사본에서 결정표 지우기", json("/api/v1/rule-draft-table-removals"), rule),
				new Guarded("섀도로 걸기", json("/api/v1/rule-draft-shadows"), rule),
				new Guarded("섀도 거두기", json("/api/v1/rule-draft-shadow-stops"), rule),
				new Guarded("섀도 평가의 목록", get("/api/v1/rule-draft-shadow-evaluations"), rule),
				new Guarded("규칙을 글로 옮기기", json("/api/v1/rule-dsl-texts"), rule),
				new Guarded("규칙의 글을 읽기", json("/api/v1/rule-dsl-rules"), rule),
				new Guarded("규칙을 DRL 의 모양으로 내려받기", get("/api/v1/rule-drl-exports"), rule),
				new Guarded("서버에 놓인 Pack 의 폴더", get("/api/v1/pack-folders"), rule),
				new Guarded("적재의 정의 파일 내려받기", get("/api/v1/pack-load-archives"), rule),
				new Guarded("Pack 적재의 요청", json("/api/v1/pack-load-requests"), rule),
				new Guarded("Pack 적재 요청의 목록", get("/api/v1/pack-load-requests"), rule),
				new Guarded("Pack 적재 요청의 판정", json("/api/v1/pack-load-decisions"), rule),
				new Guarded("검증 질문 돌리기", get("/api/v1/verification-results").param("packId", "없는-pack"), rule),
				// 변동 관리, 사용자 관리, 감사 보기, 시스템: 시스템 운영자.
				new Guarded("다시 처리", json("/api/v1/change-reprocessings"), operator),
				new Guarded("변동의 철회", json("/api/v1/change-event-withdrawals"), operator),
				new Guarded("사용자의 목록", get("/api/v1/users"), operator),
				new Guarded("사용자 만들기", json("/api/v1/users"), operator),
				new Guarded("사용자 바꾸기", json("/api/v1/user-updates"), operator),
				new Guarded("감사 기록", get("/api/v1/audit-records"), operator),
				new Guarded("감사 기록의 내보내기", get("/api/v1/audit-record-exports").param("format", "json"), operator),
				new Guarded("해시 체인의 검증", get("/api/v1/audit-chain-check"), operator),
				new Guarded("소스의 등록", json("/api/v1/sources"), operator),
				new Guarded("소스 고치기", json("/api/v1/source-updates"), operator),
				new Guarded("소스의 연결 테스트", json("/api/v1/source-connection-tests"), operator),
				new Guarded("운영용 상태 주소", get("/actuator/info"), operator));
		for (com.altumlab.tabnit.common.Role role : com.altumlab.tabnit.common.Role.values()) {
			RequestPostProcessor who = user("matrix-" + role.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-')).roles(role.name());
			for (Guarded row : table) {
				int status = this.mvc.perform(row.request().with(who).with(csrf())).andReturn().getResponse().getStatus();
				boolean allowed = row.only() == null || row.only() == role;
				// 허용은 권한 때문에 막히지 않는 것이다: 항목이 없거나 대상이 없어 400, 404 여도 권한은 지났다.
				assertThat(status == 403).as(role.name() + " 이(가) " + row.what() + " (HTTP " + status + ")").isEqualTo(!allowed);
				assertThat(status).as(role.name() + " 이(가) " + row.what()).isNotEqualTo(401).isLessThan(500);
			}
		}
	}

	@Test
	void 역할을_여럿_가진_사람은_그_권한의_합만큼_한다() throws Exception {
		RequestPostProcessor both = user("matrix-both").roles("FIELD_OFFICER", "RULE_MANAGER");
		this.mvc.perform(json("/api/v1/action-decisions").with(both).with(csrf())).andExpect(status().isBadRequest());
		this.mvc.perform(json("/api/v1/pack-loads").with(both).with(csrf())).andExpect(status().isBadRequest());
		// 가진 역할의 어느 것에도 없는 권한은 없다.
		this.mvc.perform(multipart("/api/v1/editions").with(both).with(csrf())).andExpect(status().isForbidden());
		this.mvc.perform(get("/api/v1/users").with(both)).andExpect(status().isForbidden());
		// 내 정보에 가진 역할과 권한의 합이 정해진 차례로 나온다.
		this.mvc.perform(get("/api/v1/session").with(both))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.roles", org.hamcrest.Matchers.contains("RULE_MANAGER", "FIELD_OFFICER")))
			.andExpect(jsonPath("$.permissions", org.hamcrest.Matchers.contains("READ", "ACTION_DECIDE", "PACK_MANAGE", "SENSITIVE_READ")));
	}

	// ── 수용 기준 ─────────────────────────────────────────────────

	@Test
	void 담당자는_보고_올리고_확정하는_API_를_부를_수_있지만_Pack_적재는_403_이다() throws Exception {
		PackCopies.copyInto(PACKS, "role-officer-pack", text -> text);

		// 보는 것.
		this.mvc.perform(get("/api/v1/session").with(OFFICER)).andExpect(status().isOk());
		this.mvc.perform(get("/api/v1/packs").with(OFFICER)).andExpect(status().isOk());
		// 확정과 판 올리기: 역할의 확인을 지나 항목의 확인까지 간다 (항목이 없어 400).
		this.mvc.perform(post("/api/v1/action-decisions").with(OFFICER).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_ACTION_ID"));
		this.mvc.perform(multipart("/api/v1/editions").with(OFFICER).with(csrf())).andExpect(status().isBadRequest());

		// Pack 적재는 관리자만 한다.
		this.mvc.perform(load("role-officer-pack").with(OFFICER))
			.andExpect(status().isForbidden())
			.andExpect(content().contentTypeCompatibleWith("application/problem+json"))
			.andExpect(jsonPath("$.code").value("FORBIDDEN"))
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("권한")));
		// 거부한 요청은 아무것도 적재하지 않는다. 항목이 틀려도 권한이 먼저다.
		assertThat(this.definitions.find("role-officer-pack")).isEmpty();
		this.mvc.perform(post("/api/v1/pack-loads").with(OFFICER).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isForbidden());
	}

	@Test
	void 적재는_되지만_뜻대로_걸리지_않을_수_있는_규칙은_경고로_알린다() throws Exception {
		// 규칙 하나를 더한다: 영향 대상에 걸면서 변동 대상의 속성을 보는데 변동 대상의 유형을 정하지 않았다.
		// 이 Pack 에는 한 행이 개체를 여럿 만드는 입력 자료가 있다 (D2 AD-323).
		String more = """

				ex:규칙-0009 a tabnit:Rule ; tabnit:ruleNo "0009" ; rdfs:label "경고가 나오는 규칙" ; tabnit:priority 9 ;
				    tabnit:appliesTo tabnit:ImpactTarget ; tabnit:targetType ex:의료사업 ;
				    tabnit:condition [ tabnit:subject tabnit:ChangeTarget ; tabnit:property ex:점검주기일 ;
				                       tabnit:operator tabnit:LessThanOrEqual ; tabnit:value 30 ] ;
				    tabnit:actionText "할 일" ; tabnit:dueInDays 1 .
				""";
		PackCopies.copyInto(PACKS, "role-warn-pack", text -> text.contains("a tabnit:Rule") ? text + more : text);

		this.mvc.perform(load("role-warn-pack").with(ADMIN))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("LOADED"))
			.andExpect(jsonPath("$.warnings.length()").value(1))
			.andExpect(jsonPath("$.warnings[0].file").value("rules"))
			.andExpect(jsonPath("$.warnings[0].item").value("0009"))
			.andExpect(jsonPath("$.warnings[0].message", org.hamcrest.Matchers.containsString("점검주기일")));
		assertThat(this.definitions.find("role-warn-pack")).isPresent();
		// 다시 적재해도 같은 경고가 나온다.
		this.mvc.perform(load("role-warn-pack").with(ADMIN))
			.andExpect(jsonPath("$.outcome").value("UNCHANGED"))
			.andExpect(jsonPath("$.warnings[0].item").value("0009"));
	}

	@Test
	void 관리자는_Pack_을_적재하고_담당자의_일도_모두_한다() throws Exception {
		PackCopies.copyInto(PACKS, "role-admin-pack", text -> text);

		this.mvc.perform(load("role-admin-pack").with(ADMIN))
			.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith("application/json"))
			.andExpect(jsonPath("$.packId").value("role-admin-pack"))
			.andExpect(jsonPath("$.outcome").value("LOADED"))
			// 경고할 것이 없으면 빈 목록이다 (항목이 빠지지 않는다).
			.andExpect(jsonPath("$.warnings").isArray())
			.andExpect(jsonPath("$.warnings.length()").value(0));
		assertThat(this.definitions.find("role-admin-pack")).isPresent();
		// 적재한 Pack 이 목록에 나온다.
		this.mvc.perform(get("/api/v1/packs").with(ADMIN))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.packs[*].packId", hasItem("role-admin-pack")));
		// 같은 것을 다시 넣으면 바꾸지 않는다.
		this.mvc.perform(load("role-admin-pack").with(ADMIN))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("UNCHANGED"));
		// 담당자의 일.
		this.mvc.perform(post("/api/v1/action-decisions").with(ADMIN).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_ACTION_ID"));
		this.mvc.perform(multipart("/api/v1/editions").with(ADMIN).with(csrf())).andExpect(status().isBadRequest());
	}

	@Test
	void 실제로_로그인한_사람의_역할로_가른다() throws Exception {
		PackCopies.copyInto(PACKS, "role-real-pack", text -> text);
		this.accounts.create("role-real-officer", PASSWORD, TestRoles.OFFICER, this.clock.instant());
		this.accounts.create("role-real-admin", PASSWORD, TestRoles.ADMIN, this.clock.instant());

		MockHttpSession officer = login("role-real-officer");
		MockHttpSession admin = login("role-real-admin");

		this.mvc.perform(load("role-real-pack").session(officer)).andExpect(status().isForbidden());
		assertThat(this.definitions.find("role-real-pack")).isEmpty();
		// 막힌 뒤에도 로그인은 그대로다.
		this.mvc.perform(get("/api/v1/packs").session(officer)).andExpect(status().isOk());
		this.mvc.perform(load("role-real-pack").session(admin))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("LOADED"));
	}

	@Test
	void 로그인하지_않았거나_토큰이_없거나_아는_역할이_없으면_막는다() throws Exception {
		this.mvc.perform(load("role-none"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
		this.mvc.perform(post("/api/v1/pack-loads").with(ADMIN)
			.contentType(MediaType.APPLICATION_JSON)
			.content("{ \"packId\": \"role-none\" }")).andExpect(status().isForbidden());
		// 역할이 관리자도 담당자도 아닌 사람은 아무 API 도 부르지 못한다.
		RequestPostProcessor stranger = user("role-stranger").roles("GUEST");
		this.mvc.perform(get("/api/v1/packs").with(stranger))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"));
		this.mvc.perform(get("/api/v1/actions").param("packId", "p").with(stranger)).andExpect(status().isForbidden());
		this.mvc.perform(load("role-none").with(stranger)).andExpect(status().isForbidden());
		// 로그아웃은 누구나 한다.
		this.mvc.perform(delete("/api/v1/session").with(stranger).with(csrf())).andExpect(status().isNoContent());
	}

	// ── Pack 적재의 입력과 거부 ───────────────────────────────────────

	@Test
	void Pack_의_이름이_없거나_폴더_밖을_가리키면_400_이고_없는_폴더는_404_다() throws Exception {
		expectProblem(this.mvc.perform(post("/api/v1/pack-loads").with(ADMIN).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{}")), 400, "MISSING_PACK_ID", "packId");
		expectProblem(loadAsAdmin("\"\""), 400, "MISSING_PACK_ID", "packId");
		for (String bad : new String[] { "\"../role-admin-pack\"", "\"..\"", "\".\"", "\"a/b\"", "\"a\\\\b\"", "\"/etc\"",
				"\"A-upper\"", "\"한글\"", "\"a b\"", "\"a\\u0000\"", "\"" + "a".repeat(101) + "\"", "7", "[\"a\"]" }) {
			expectProblem(loadAsAdmin(bad), 400, "INVALID_PACK_ID", "packId");
		}
		expectProblem(loadAsAdmin("\"role-no-such-folder\""), 404, "PACK_FOLDER_NOT_FOUND", "packId");
		// 폴더가 아니라 파일이면 없는 것이다.
		Files.writeString(PACKS.resolve("role-a-file"), "폴더가 아니다");
		expectProblem(loadAsAdmin("\"role-a-file\""), 404, "PACK_FOLDER_NOT_FOUND", "packId");
		// Pack 폴더 밖을 가리키는 바로가기는 따라가지 않는다.
		Path outside = Files.createTempDirectory("tabnit-roles-outside");
		PackCopies.copyInto(outside, "role-linked", text -> text);
		Files.createSymbolicLink(PACKS.resolve("role-linked"), outside.resolve("role-linked"));
		expectProblem(loadAsAdmin("\"role-linked\""), 404, "PACK_FOLDER_NOT_FOUND", "packId");
		assertThat(this.definitions.find("role-linked")).isEmpty();
		// 본문이 틀리면 400 이다.
		this.mvc.perform(post("/api/v1/pack-loads").with(ADMIN).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("JSON 이 아니다")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_BODY"));
	}

	@Test
	void 틀린_Pack_은_422_로_문제를_모두_알리고_아무것도_적재하지_않는다() throws Exception {
		PackCopies.copyInto(PACKS, "role-broken", text -> text.replace("tabnit:defaultMaxDepth 3", "tabnit:noSuchThing 3"));

		loadAsAdmin("\"role-broken\"").andExpect(status().isUnprocessableContent())
			.andExpect(content().contentTypeCompatibleWith("application/problem+json"))
			.andExpect(jsonPath("$.code").value("PACK_INVALID"))
			.andExpect(jsonPath("$.detail").isString())
			.andExpect(jsonPath("$.problems", hasSize(greaterThanOrEqualTo(1))))
			.andExpect(jsonPath("$.problems[0].file").value("pack.ttl"))
			.andExpect(jsonPath("$.problems[0].item").isString())
			.andExpect(jsonPath("$.problems[0].message").isString())
			// 서버의 폴더 경로를 응답에 담지 않는다.
			.andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(PACKS.toString()))));
		assertThat(this.definitions.find("role-broken")).isEmpty();
	}

	@Test
	void Pack_의_문제를_알리는_문구에_서버의_폴더_경로가_섞여도_응답에는_담지_않는다() throws Exception {
		// 상대 주소로 적은 정의는 읽는 쪽이 파일의 자리를 붙여 푼다. 그 주소가 문제의 문구에 들어간다.
		PackCopies.copyInto(PACKS, "role-relative",
				text -> text.contains("owl:Class") ? text + "\n<relative-name> a owl:Class .\n" : text);

		String body = loadAsAdmin("\"role-relative\"").andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("PACK_INVALID"))
			.andExpect(jsonPath("$.problems", hasSize(greaterThanOrEqualTo(1))))
			.andReturn()
			.getResponse()
			.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

		// 무엇이 틀렸는지는 남는다.
		assertThat(body).contains("relative-name");
		assertThat(body).doesNotContain(PACKS.toString()).doesNotContain(PACKS.getFileName().toString());
		assertThat(this.definitions.find("role-relative")).isEmpty();
	}

	@Test
	void 본문이_null_이거나_객체가_아니면_400_이다() throws Exception {
		for (String body : new String[] { "null", "[]", "\"role-x\"", "" }) {
			this.mvc.perform(post("/api/v1/pack-loads").with(ADMIN).with(csrf())
				.contentType(MediaType.APPLICATION_JSON)
				.content(body)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_BODY"));
		}
	}

	// ── B-30: Pack 의 버전과 적재 이력 (D7 8절 "Pack 의 적재 이력", 10절, D2 AD-458) ─────────────────

	@Test
	void 적재할_때마다_누가_무엇을_어떻게_바꿨는지가_적재_이력에_남고_담당자도_읽는다() throws Exception {
		String packId = "role-history";
		PackCopies.copyInto(PACKS, packId, text -> text);
		loadAsAdmin("\"" + packId + "\"").andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("LOADED"));
		// 같은 것을 다시 적재한다: 이력에 남지 않는다.
		loadAsAdmin("\"" + packId + "\"").andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("UNCHANGED"));
		PackCopies.copyInto(PACKS, packId, text -> text.replace("시험용 Pack: 공공의료", "고친 시험용 Pack: 공공의료")
			.replace("tabnit:dueInDays 14 .", "tabnit:dueInDays 21 ."));
		loadAsAdmin("\"" + packId + "\"").andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("UPDATED"));

		// 정의와 Pack 의 목록에 버전이 온다.
		this.mvc.perform(get("/api/v1/pack-definition").param("packId", packId).with(OFFICER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.packVersion").value("2"))
			.andExpect(jsonPath("$.formatVersion").value(1));
		this.mvc.perform(get("/api/v1/packs").with(OFFICER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.packs[?(@.packId == '" + packId + "')].packVersion").value("2"));

		// 적재 이력: 새것부터. 누가 했는지와 앞의 버전이 있다.
		this.mvc.perform(get("/api/v1/pack-loads").param("packId", packId).with(OFFICER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.packId").value(packId))
			.andExpect(jsonPath("$.total").value(2))
			.andExpect(jsonPath("$.loads[0].seq").value(2))
			.andExpect(jsonPath("$.loads[0].outcome").value("UPDATED"))
			.andExpect(jsonPath("$.loads[0].packVersion").value("2"))
			.andExpect(jsonPath("$.loads[0].previousVersion").value("1"))
			.andExpect(jsonPath("$.loads[0].loadedBy").value("role-admin"))
			// 승인을 거치지 않은 적재에는 승인한 사람이 없다 (B-33).
			.andExpect(jsonPath("$.loads[0].approvedBy").value(org.hamcrest.Matchers.nullValue()))
			.andExpect(jsonPath("$.loads[0].changeCount").value(2))
			.andExpect(jsonPath("$.loads[1].seq").value(1))
			.andExpect(jsonPath("$.loads[1].outcome").value("LOADED"))
			.andExpect(jsonPath("$.loads[1].previousVersion").value(org.hamcrest.Matchers.nullValue()))
			.andExpect(jsonPath("$.loads[1].changeCount").value(0));
		// 바뀐 것: 앞의 값과 뒤의 값.
		this.mvc.perform(get("/api/v1/pack-load-changes").param("packId", packId).param("seq", "2").with(OFFICER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(2))
			.andExpect(jsonPath("$.changes[0].kind").value("PACK"))
			.andExpect(jsonPath("$.changes[0].change").value("CHANGED"))
			.andExpect(jsonPath("$.changes[0].field").value("label"))
			.andExpect(jsonPath("$.changes[0].before").value(org.hamcrest.Matchers.startsWith("시험용 Pack")))
			.andExpect(jsonPath("$.changes[0].after").value(org.hamcrest.Matchers.startsWith("고친 시험용 Pack")))
			.andExpect(jsonPath("$.changes[1].kind").value("RULE"))
			.andExpect(jsonPath("$.changes[1].field").value("dueInDays"))
			.andExpect(jsonPath("$.changes[1].before").value("14"))
			.andExpect(jsonPath("$.changes[1].after").value("21"));
		this.mvc.perform(get("/api/v1/pack-load-changes").param("packId", packId).param("seq", "1").with(OFFICER))
			.andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));

		// 틀린 요청.
		expectProblem(this.mvc.perform(get("/api/v1/pack-loads").with(OFFICER)), 400, "MISSING_PACK_ID", "packId");
		expectProblem(this.mvc.perform(get("/api/v1/pack-loads").param("packId", "role-없는-pack").with(OFFICER)), 404,
				"PACK_NOT_FOUND", "packId");
		expectProblem(this.mvc.perform(get("/api/v1/pack-load-changes").param("packId", packId).with(OFFICER)), 400,
				"INVALID_SEQ", "seq");
		expectProblem(this.mvc.perform(get("/api/v1/pack-load-changes").param("packId", packId).param("seq", "0").with(OFFICER)),
				400, "INVALID_SEQ", "seq");
		expectProblem(this.mvc.perform(get("/api/v1/pack-load-changes").param("packId", packId).param("seq", "x").with(OFFICER)),
				400, "INVALID_SEQ", "seq");
		expectProblem(this.mvc.perform(get("/api/v1/pack-load-changes").param("packId", packId).param("seq", "9").with(OFFICER)),
				404, "PACK_LOAD_NOT_FOUND", "seq");
		// 아주 큰 수도 1 이상의 정수다: 그런 적재가 없다.
		expectProblem(this.mvc.perform(get("/api/v1/pack-load-changes").param("packId", packId)
			.param("seq", "12345678901234567890").with(OFFICER)), 404, "PACK_LOAD_NOT_FOUND", "seq");
		this.mvc.perform(get("/api/v1/pack-loads").param("packId", packId)).andExpect(status().isUnauthorized());
	}

	@Test
	void 내용을_고치고_버전을_올리지_않은_Pack_과_형식이_맞지_않는_Pack_은_까닭을_알리며_거부한다() throws Exception {
		String packId = "role-version";
		Path folder = PackCopies.copyInto(PACKS, packId, text -> text);
		loadAsAdmin("\"" + packId + "\"").andExpect(status().isOk());
		Path packFile = folder.resolve("pack.ttl");

		// 내용을 고쳤는데 버전이 그대로다.
		PackCopies.copyInto(PACKS, packId, text -> text.replace("시험용 Pack: 공공의료", "고친 시험용 Pack: 공공의료"));
		java.nio.file.Files.writeString(packFile,
				java.nio.file.Files.readString(packFile).replace("tabnit:packVersion \"2\"", "tabnit:packVersion \"1\""));
		loadAsAdmin("\"" + packId + "\"").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("PACK_CHANGE_REJECTED"))
			.andExpect(jsonPath("$.reasons[0]").value(org.hamcrest.Matchers.containsString("버전을 올려")));
		assertThat(this.definitions.find(packId).orElseThrow().label()).startsWith("시험용 Pack");

		// 이 제품이 읽지 못하는 형식의 Pack.
		java.nio.file.Files.writeString(packFile,
				java.nio.file.Files.readString(packFile).replace("tabnit:formatVersion 1", "tabnit:formatVersion 2"));
		loadAsAdmin("\"" + packId + "\"").andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.problems.length()").value(1))
			.andExpect(jsonPath("$.problems[0].file").value("pack.ttl"))
			.andExpect(jsonPath("$.problems[0].message").value(org.hamcrest.Matchers.containsString("형식의 버전 불일치")));
		// 거부된 적재는 이력에 남지 않는다.
		this.mvc.perform(get("/api/v1/pack-loads").param("packId", packId).with(OFFICER))
			.andExpect(jsonPath("$.total").value(1));
	}

	@Test
	void 적재된_Pack_을_받을_수_없게_고치면_409_로_까닭을_알리고_저장된_것은_그대로다() throws Exception {
		PackCopies.copyInto(PACKS, "role-changed", text -> text);
		loadAsAdmin("\"role-changed\"").andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("LOADED"));
		var before = this.definitions.find("role-changed").orElseThrow();

		// 이름만 고치면 받는다.
		PackCopies.copyInto(PACKS, "role-changed", text -> text.replace("시험용 Pack: 공공의료", "고친 시험용 Pack: 공공의료"));
		loadAsAdmin("\"role-changed\"").andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("UPDATED"));
		var renamed = this.definitions.find("role-changed").orElseThrow();
		assertThat(renamed.label()).startsWith("고친 시험용 Pack");

		// 적재한 속성을 지우면 받지 않는다. 매핑을 바꾸는 것은 판이 들어오기 전에는 받으므로 (D2 AD-142,
		// PackMappingReloadTests 가 본다) 여기서는 언제나 거부되는 변경을 쓴다: 쓰는 곳이 없는 속성을 더했다가 지운다.
		String marker = "ex:지침제목 a owl:DatatypeProperty ;";
		assertThat(java.nio.file.Files.readString(PackCopies.SOURCE.resolve("ontology.ttl"))).contains(marker);
		PackCopies.copyInto(PACKS, "role-changed",
				text -> text.contains(marker) ? text + "\nex:지어낸속성 a owl:DatatypeProperty ;\n    rdfs:label \"지어낸 속성\" ;\n"
						+ "    rdfs:domain ex:운영지침 ;\n    rdfs:range  xsd:string .\n" : text);
		loadAsAdmin("\"role-changed\"").andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("UPDATED"));
		before = this.definitions.find("role-changed").orElseThrow();
		PackCopies.copyInto(PACKS, "role-changed", text -> text);
		loadAsAdmin("\"role-changed\"").andExpect(status().isConflict())
			.andExpect(content().contentTypeCompatibleWith("application/problem+json"))
			.andExpect(jsonPath("$.code").value("PACK_CHANGE_REJECTED"))
			.andExpect(jsonPath("$.reasons", hasSize(greaterThanOrEqualTo(1))))
			.andExpect(jsonPath("$.reasons[0]").isString());
		assertThat(this.definitions.find("role-changed").orElseThrow().attributes()).isEqualTo(before.attributes());
	}

	@Test
	void Pack_폴더를_정하지_않은_설치에서는_적재할_수_없고_무엇을_하면_되는지_알린다() {
		PackLoading unconfigured = new PackLoading(this.dataSource, this.clock, "", this.processing);

		assertThatThrownBy(() -> unconfigured.load("role-admin-pack")).isInstanceOfSatisfying(ApiProblemException.class, e -> {
			assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND);
			assertThat(e.code()).isEqualTo("PACK_FOLDER_NOT_FOUND");
			assertThat(e.getMessage()).contains("tabnit.packs-dir");
		});
		// 없는 폴더를 Pack 폴더로 정해도 같다.
		PackLoading missing = new PackLoading(this.dataSource, this.clock, PACKS.resolve("no-such-directory").toString(),
				this.processing);
		assertThatThrownBy(() -> missing.load("role-admin-pack")).isInstanceOf(ApiProblemException.class);
	}

	private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder load(String packId) {
		return post("/api/v1/pack-loads").with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{ \"packId\": \"" + packId + "\" }");
	}

	/** @param packIdJson packId 항목에 넣을 JSON 값 그대로 */
	private ResultActions loadAsAdmin(String packIdJson) throws Exception {
		return this.mvc.perform(post("/api/v1/pack-loads").with(ADMIN).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{ \"packId\": " + packIdJson + " }"));
	}

	private MockHttpSession login(String loginId) throws Exception {
		return (MockHttpSession) this.mvc
			.perform(post("/api/v1/session").with(csrf())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{ \"loginId\": \"" + loginId + "\", \"password\": \"" + PASSWORD + "\" }"))
			.andExpect(status().isOk())
			.andReturn()
			.getRequest()
			.getSession(false);
	}

	private static void expectProblem(ResultActions result, int status, String code, String field) throws Exception {
		result.andExpect(status().is(status))
			.andExpect(content().contentTypeCompatibleWith("application/problem+json"))
			.andExpect(jsonPath("$.code").value(code))
			.andExpect(jsonPath("$.field").value(field))
			.andExpect(jsonPath("$.detail").isString());
	}

	private static Path createPacksDirectory() {
		try {
			return Files.createTempDirectory("tabnit-roles-packs").toRealPath();
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

}
