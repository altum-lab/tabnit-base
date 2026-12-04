package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.pack.PackLoader;
import com.altumlab.tabnit.rules.Action;
import com.altumlab.tabnit.rules.ActionRecords;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * B-25: 조치의 담당자 (docs/api/openapi.yaml 의 Action.assignee, listActions 의 assignee 와 unassigned, PackAssignment.
 * D7 6절, D2 AD-450). 표로 담당자를 고르는 일의 시험은 rules 의 ActionAssigneeTest 에 있다.
 *
 * <p>시험용 Pack 의 사본에 배정 표를 더하고 규칙 하나에 역할을 적어 쓴다. 아이디는 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ActionAssigneeApiTests {

	private static final String[][] EDITIONS = { { "program", "program-v1.csv", "2026-01-01" },
			{ "guideline", "guideline-v1.csv", "2026-01-01" },
			{ "guideline-program", "guideline-program-v1.csv", "2026-01-01" },
			{ "partner-health", "partner-health-v1.csv", "2026-01-01" },
			{ "partner-private", "partner-private-v1.csv", "2026-01-01" }, { "team", "team-v1.csv", "2026-01-01" },
			{ "guideline", "guideline-v2.csv", "2026-03-01" } };

	/** 규칙 0001 (대상: 의료사업)에 역할을 적고 사업명으로 가른다. */
	private static final String RULE_END = "tabnit:dueInDays 14 .";

	private static final String RULE_WITH_ROLE = "tabnit:dueInDays 14 ;\n    tabnit:assigneeRole \"사업 점검\" ;\n"
			+ "    tabnit:assigneeScopeProperty ex:사업명 .";

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	EditionProcessing processing;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context)
			.apply(springSecurity())
			.defaultRequest(get("/").with(user("asg-officer").roles(TestRoles.OFFICER_NAMES)))
			.build();
	}

	@Test
	void 조치의_답에_표로_정해진_담당자가_오고_담당자와_미배정으로_거른다() throws Exception {
		String packId = "asg-list";
		List<Action> stored = prepare(packId);
		// 규칙 0001 의 조치는 사업명이 표에 있으면 그 줄의 사람, 아니면 그 밖의 줄의 사람이다. 다른 규칙의 조치는 미배정이다.
		List<Action> visit = stored.stream().filter(a -> "asg-user-visit".equals(a.assignee())).toList();
		List<Action> rest = stored.stream().filter(a -> "asg-user-rest".equals(a.assignee())).toList();
		List<Action> none = stored.stream().filter(a -> a.assignee() == null).toList();
		assertThat(visit).isNotEmpty().allSatisfy(a -> {
			assertThat(a.ruleNo()).isEqualTo("0001");
			assertThat(a.targetEntityId()).endsWith("|P-01");
		});
		assertThat(rest).isNotEmpty().allSatisfy(a -> {
			assertThat(a.ruleNo()).isEqualTo("0001");
			assertThat(a.targetEntityId()).doesNotEndWith("|P-01");
		});
		assertThat(none).isNotEmpty().allSatisfy(a -> assertThat(a.ruleNo()).isNotEqualTo("0001"));
		assertThat(visit.size() + rest.size() + none.size()).isEqualTo(stored.size());

		// 목록: 가리지 않으면 모두 오고 조치마다 담당자가 있다 (미배정은 null).
		String all = this.mvc.perform(get("/api/v1/actions").param("packId", packId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.assignee").value(nullValue()))
			.andExpect(jsonPath("$.unassigned").value(false))
			.andExpect(jsonPath("$.total").value(stored.size()))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		for (Action action : stored) {
			List<Object> shown = JsonPath.read(all, "$.actions[?(@.id == '" + action.id().replace("\\", "\\\\") + "')].assignee");
			assertThat(shown).as(action.id()).hasSize(1);
			assertThat(shown.get(0)).as(action.id()).isEqualTo(action.assignee());
		}
		// 담당자로 거른다.
		this.mvc.perform(get("/api/v1/actions").param("packId", packId).param("assignee", "asg-user-visit"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.assignee").value("asg-user-visit"))
			.andExpect(jsonPath("$.total").value(visit.size()))
			.andExpect(jsonPath("$.actions[*].assignee").value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("asg-user-visit"))));
		// 미배정만.
		this.mvc.perform(get("/api/v1/actions").param("packId", packId).param("unassigned", "true"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.unassigned").value(true))
			.andExpect(jsonPath("$.total").value(none.size()))
			.andExpect(jsonPath("$.actions[*].assignee").value(org.hamcrest.Matchers.everyItem(nullValue())));
		// unassigned=false 는 가리지 않는다. 아무에게도 없는 아이디는 빈 목록이다.
		this.mvc.perform(get("/api/v1/actions").param("packId", packId).param("unassigned", "false"))
			.andExpect(jsonPath("$.total").value(stored.size()));
		this.mvc.perform(get("/api/v1/actions").param("packId", packId).param("assignee", "asg-nobody"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(0));
		// 상태와 함께 걸린다.
		this.mvc.perform(get("/api/v1/actions").param("packId", packId).param("status", "PENDING").param("assignee", "asg-user-rest"))
			.andExpect(jsonPath("$.total").value(rest.size()));
		// 조치 하나에도 온다.
		this.mvc.perform(get("/api/v1/action").param("actionId", visit.get(0).id()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.action.assignee").value("asg-user-visit"));
	}

	@Test
	void 거르는_값이_틀리면_어느_항목인지_알리고_내보낸_파일에_담당자가_있다() throws Exception {
		String packId = "asg-export";
		List<Action> stored = prepare(packId);
		for (Map.Entry<String, String[]> wrong : Map.of("INVALID_UNASSIGNED", new String[] { "unassigned", "yes" },
				"INVALID_ASSIGNEE", new String[] { "assignee", "" }).entrySet()) {
			this.mvc.perform(get("/api/v1/actions").param("packId", packId).param(wrong.getValue()[0], wrong.getValue()[1]))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value(wrong.getKey()))
				.andExpect(jsonPath("$.field").value(wrong.getValue()[0]));
		}
		this.mvc.perform(get("/api/v1/actions").param("packId", packId).param("assignee", "u".repeat(201)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_ASSIGNEE"));
		// 둘을 함께 줄 수 없다.
		this.mvc.perform(get("/api/v1/actions").param("packId", packId).param("assignee", "asg-user-rest").param("unassigned", "true"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_ASSIGNEE"));

		// CSV: 머리 행에 담당자가 있고, 미배정은 빈 칸이다. 거르는 인자는 목록과 같다.
		String csv = this.mvc.perform(get("/api/v1/action-exports").param("packId", packId).param("format", "csv"))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		String[] lines = csv.strip().split("\r?\n");
		assertThat(lines[0]).contains("상태,담당자,대상 개체 id");
		assertThat(lines).hasSize(stored.size() + 1);
		assertThat(csv).contains(",asg-user-visit,").contains(",asg-user-rest,");
		String filtered = this.mvc
			.perform(get("/api/v1/action-exports").param("packId", packId).param("format", "csv").param("unassigned", "true"))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(filtered).doesNotContain("asg-user-");
		assertThat(filtered.strip().split("\r?\n")).hasSize((int) stored.stream().filter(a -> a.assignee() == null).count() + 1);
		this.mvc.perform(get("/api/v1/action-exports").param("packId", packId).param("format", "json").param("assignee", "asg-user-visit"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.actions[*].assignee").value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("asg-user-visit"))));
	}

	@Test
	void Pack_의_정의에_규칙의_역할과_배정_표가_보인다() throws Exception {
		String packId = "asg-definition";
		prepare(packId);

		this.mvc.perform(get("/api/v1/pack-definition").param("packId", packId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.rules[?(@.ruleNo == '0001')].assigneeRole").value(contains("사업 점검")))
			.andExpect(jsonPath("$.rules[?(@.ruleNo == '0001')].assigneeScopeProperty").value(contains("사업명")))
			.andExpect(jsonPath("$.rules[?(@.ruleNo == '0002')].assigneeRole").value(contains(nullValue())))
			// 표의 차례: 역할, 그 밖의 줄이 먼저.
			.andExpect(jsonPath("$.assignments[*].scopeValue").value(contains(nullValue(), org.hamcrest.Matchers.is("방문 건강 관리"))))
			.andExpect(jsonPath("$.assignments[*].assignee").value(contains("asg-user-rest", "asg-user-visit")))
			.andExpect(jsonPath("$.assignments[0].role").value("사업 점검"));
		// 배정을 적지 않은 Pack 은 표가 비어 있고 역할이 null 이다.
		PackCopies.load(this.dataSource, this.temp, "asg-plain", text -> text);
		this.mvc.perform(get("/api/v1/pack-definition").param("packId", "asg-plain"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.assignments").isEmpty())
			.andExpect(jsonPath("$.rules[0].assigneeRole").value(nullValue()));
	}

	// ── B-26 수용 기준: 손으로 바꾸면 자동 배정의 이력이 남는다 (D2 AD-451) ────────────────

	@Autowired
	com.altumlab.tabnit.common.UserAccounts accounts;

	@Autowired
	com.altumlab.tabnit.common.AuditLog audit;

	/** 담당자로 삼을 사용자를 만든다 (이미 있으면 그대로). 비밀번호는 시험용으로 지어낸 것이다. */
	private void users(String... loginIds) {
		for (String loginId : loginIds) {
			if (this.accounts.find(loginId).isEmpty()) {
				this.accounts.create(loginId, "지어낸-비밀번호-0001!", TestRoles.OFFICER,
						Instant.parse("2026-07-01T00:00:00Z"));
			}
		}
	}

	private org.springframework.test.web.servlet.ResultActions assign(String body) throws Exception {
		return this.mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/action-assignments")
			.with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
			.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content(body));
	}

	private static String q(String text) {
		return text == null ? "null" : "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
	}

	/** @param seen 보낸 사람이 본 조치의 배정이 바뀐 횟수 */
	private static String assignment(String actionId, String assignee, Integer seen, String note) {
		return "{ \"actionId\": %s, \"assignee\": %s, \"expectedAssignmentRevision\": %s, \"note\": %s }".formatted(q(actionId),
				q(assignee), seen, q(note));
	}

	@Test
	void 담당자를_손으로_바꾸면_조치의_담당자가_바뀌고_표가_정한_것과_사람이_바꾼_것이_이력에_차례로_남는다() throws Exception {
		String packId = "asg-reassign";
		List<Action> stored = prepare(packId);
		users("asg-user-visit", "asg-user-rest", "asg-user-new");
		Action assigned = stored.stream().filter(a -> "asg-user-visit".equals(a.assignee())).findFirst().orElseThrow();
		Action unassigned = stored.stream().filter(a -> a.assignee() == null).findFirst().orElseThrow();
		// 조치 하나에 배정의 이력이 온다: 표가 정한 것이 첫 줄이다.
		this.mvc.perform(get("/api/v1/action").param("actionId", assigned.id()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.assignments.length()").value(1))
			.andExpect(jsonPath("$.assignments[0].kind").value("AUTO"))
			.andExpect(jsonPath("$.assignments[0].fromAssignee").value(nullValue()))
			.andExpect(jsonPath("$.assignments[0].toAssignee").value("asg-user-visit"))
			.andExpect(jsonPath("$.assignments[0].assignedBy").value(nullValue()));
		long before = this.audit.lastId();

		assign(assignment(assigned.id(), "asg-user-new", 1, "휴가라 넘긴다")).andExpect(status().isOk())
			.andExpect(jsonPath("$.action.assignee").value("asg-user-new"))
			.andExpect(jsonPath("$.action.assignmentRevision").value(2))
			// 상태와 바뀐 횟수는 그대로다.
			.andExpect(jsonPath("$.action.status").value("PENDING"))
			.andExpect(jsonPath("$.action.revision").value(0))
			.andExpect(jsonPath("$.history").isEmpty())
			.andExpect(jsonPath("$.assignments[*].seq").value(contains(1, 2)))
			.andExpect(jsonPath("$.assignments[1].kind").value("MANUAL"))
			.andExpect(jsonPath("$.assignments[1].fromAssignee").value("asg-user-visit"))
			.andExpect(jsonPath("$.assignments[1].toAssignee").value("asg-user-new"))
			// 누가와 언제는 서버가 채운다.
			.andExpect(jsonPath("$.assignments[1].assignedBy").value("asg-officer"))
			.andExpect(jsonPath("$.assignments[1].assignedAt").isString())
			.andExpect(jsonPath("$.assignments[1].note").value("휴가라 넘긴다"));
		// 감사 기록: 누가 어느 조치의 담당자를 누구로 바꿨는지 남고 사유는 남지 않는다.
		List<com.altumlab.tabnit.common.AuditRecord> rows = this.audit.after(before).stream()
			.filter(row -> "assignAction".equals(row.action())).toList();
		assertThat(rows).hasSize(2);
		assertThat(rows.get(1).target()).isEqualTo("actionId=" + assigned.id());
		assertThat(rows.get(1).detail()).isEqualTo("assignee=asg-user-new; expectedAssignmentRevision=1");
		assertThat(rows.get(1).actor()).isEqualTo("asg-officer");
		assertThat(rows.toString()).doesNotContain("휴가라");

		// 미배정인 조치를 맡긴다: 본 담당자는 null 이다.
		assign(assignment(unassigned.id(), "asg-user-rest", 0, "맡을 사람을 정했다")).andExpect(status().isOk())
			.andExpect(jsonPath("$.action.assignee").value("asg-user-rest"))
			.andExpect(jsonPath("$.assignments.length()").value(1))
			.andExpect(jsonPath("$.assignments[0].kind").value("MANUAL"))
			.andExpect(jsonPath("$.assignments[0].fromAssignee").value(nullValue()));
		// 같은 사람이 같은 요청을 다시 보낸 것은 성공이고 이력은 늘지 않는다.
		assign(assignment(assigned.id(), "asg-user-new", 1, "휴가라 넘긴다")).andExpect(status().isOk())
			.andExpect(jsonPath("$.assignments.length()").value(2));
		// 다른 사람이 되돌렸다 (3). 처음 요청이 늦게 다시 온다: 지금의 담당자가 처음 본 담당자와 같아 보여도 거부한다.
		this.mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/action-assignments")
			.with(user("asg-officer-2").roles(TestRoles.OFFICER_NAMES))
			.with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
			.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content(assignment(assigned.id(), "asg-user-visit", 2, "되돌린다"))).andExpect(status().isOk());
		long mark = this.audit.lastId();
		assign(assignment(assigned.id(), "asg-user-new", 1, "휴가라 넘긴다")).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ACTION_ASSIGNMENT_CONFLICT"))
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("보신 뒤에")));
		assertThat(new ActionRecords(this.dataSource).find(assigned.id()).orElseThrow().assignee()).isEqualTo("asg-user-visit");
		// 거부된 요청도 감사 기록에 남는다: 누구로 바꾸려 했는지와 실패(409).
		List<com.altumlab.tabnit.common.AuditRecord> refused = this.audit.after(mark).stream()
			.filter(row -> "assignAction".equals(row.action())).toList();
		assertThat(refused.get(refused.size() - 1).outcome()).isEqualTo(com.altumlab.tabnit.common.AuditOutcome.FAILED);
		assertThat(refused.get(refused.size() - 1).httpStatus()).isEqualTo(409);
		assertThat(refused.get(refused.size() - 1).detail()).isEqualTo("assignee=asg-user-new; expectedAssignmentRevision=1");
		// 지금의 것(3)을 보고 다시 넘긴다.
		assign(assignment(assigned.id(), "asg-user-new", 3, "다시 넘긴다")).andExpect(status().isOk())
			.andExpect(jsonPath("$.assignments.length()").value(4));
		// 목록의 거르기가 따라간다.
		this.mvc.perform(get("/api/v1/actions").param("packId", packId).param("assignee", "asg-user-new"))
			.andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.actions[0].id").value(assigned.id()));
	}

	@Test
	void 틀린_요청과_없는_사용자와_본_뒤에_바뀐_담당자와_끝난_조치는_까닭을_알리고_아무것도_바꾸지_않는다() throws Exception {
		String packId = "asg-refuse";
		List<Action> stored = prepare(packId);
		users("asg-user-visit", "asg-user-rest", "asg-user-new");
		Action action = stored.stream().filter(a -> "asg-user-rest".equals(a.assignee())).findFirst().orElseThrow();
		String id = q(action.id());

		assign("{ \"assignee\": \"asg-user-new\", \"expectedAssignmentRevision\": 0, \"note\": \"x\" }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_ACTION_ID"));
		assign("{ \"actionId\": " + id + ", \"expectedAssignmentRevision\": 1, \"note\": \"x\" }")
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_ASSIGNEE"));
		assign("{ \"actionId\": " + id + ", \"assignee\": 3, \"expectedAssignmentRevision\": 1, \"note\": \"x\" }")
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ASSIGNEE"));
		// 본 횟수가 없다, 틀렸다.
		assign("{ \"actionId\": " + id + ", \"assignee\": \"asg-user-new\", \"note\": \"x\" }")
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_EXPECTED_ASSIGNMENT_REVISION"))
			.andExpect(jsonPath("$.field").value("expectedAssignmentRevision"));
		for (String wrong : new String[] { "-1", "\"1\"", "1.5", "true", "\"asg-user-rest\"" }) {
			assign("{ \"actionId\": " + id + ", \"assignee\": \"asg-user-new\", \"expectedAssignmentRevision\": " + wrong
					+ ", \"note\": \"x\" }").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_EXPECTED_ASSIGNMENT_REVISION"));
		}
		// 사유가 없다.
		for (String note : new String[] { "null", "\"\"", "\"  \"" }) {
			assign("{ \"actionId\": " + id + ", \"assignee\": \"asg-user-new\", \"expectedAssignmentRevision\": 1, \"note\": "
					+ note + " }").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_NOTE"));
		}
		// 등록되지 않은 사용자, 로그인 아이디가 될 수 없는 모양.
		for (String nobody : new String[] { "asg-user-nobody", "Asg-User-New", "a" }) {
			assign(assignment(action.id(), nobody, 1, "넘긴다")).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("UNKNOWN_ASSIGNEE"))
				.andExpect(jsonPath("$.field").value("assignee"));
		}
		// 없는 조치.
		assign(assignment("asg-없는 조치", "asg-user-new", 0, "넘긴다")).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("ACTION_NOT_FOUND"));
		// 본 담당자가 지금의 담당자와 다르다, 지금의 담당자와 같은 사람이다.
		assign(assignment(action.id(), "asg-user-new", 0, "넘긴다")).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ACTION_ASSIGNMENT_CONFLICT"))
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("보신 뒤에")))
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(action.id()))));
		assign(assignment(action.id(), "asg-user-new", 5, "넘긴다")).andExpect(status().isConflict());
		assign(assignment(action.id(), "asg-user-rest", 1, "넘긴다")).andExpect(status().isConflict())
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("이미 그 사람")));
		assertThat(new ActionRecords(this.dataSource).find(action.id()).orElseThrow().assignee()).isEqualTo("asg-user-rest");
		assertThat(new ActionRecords(this.dataSource).assignments(action.id())).hasSize(1);

		// 끝난 조치의 담당자는 바꾸지 못한다.
		new com.altumlab.tabnit.rules.ActionDecisions(this.dataSource).reject(action.id(), "asg-officer", "할 필요가 없다",
				Instant.parse("2026-07-02T00:00:00Z"));
		assign(assignment(action.id(), "asg-user-new", 1, "넘긴다")).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ACTION_ASSIGNMENT_CONFLICT"))
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("끝난 조치")));
		assertThat(new ActionRecords(this.dataSource).find(action.id()).orElseThrow().assignee()).isEqualTo("asg-user-rest");
	}

	@Test
	void 담당자로_고를_사용자의_아이디가_글자_코드_순으로_오고_로그인하지_않으면_받지_못한다() throws Exception {
		users("asg-list-b", "asg-list-a");

		String body = this.mvc.perform(get("/api/v1/assignable-users")).andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

		List<String> ids = JsonPath.read(body, "$.users");
		assertThat(ids).contains("asg-list-a", "asg-list-b").isSorted().doesNotHaveDuplicates();
		// 아이디만 온다.
		assertThat(body).doesNotContain("role").doesNotContain("password").doesNotContain("OFFICER");
		// 로그인하지 않으면 받지 못한다.
		MockMvc anonymous = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		anonymous.perform(get("/api/v1/assignable-users")).andExpect(status().isUnauthorized());
	}

	// ── B-28 수용 기준: 배정, 담당자 바뀜, 상태 변화 때 받는 사람의 수신함에 알림이 생긴다 (D2 AD-455) ─────

	private org.springframework.test.web.servlet.ResultActions as(String loginId,
			org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) throws Exception {
		return this.mvc.perform(request.with(user(loginId).roles(TestRoles.OFFICER_NAMES))
			.with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()));
	}

	@Test
	void 알림은_받는_사람의_수신함에만_보이고_읽음으로_표시하면_안_읽은_수가_준다() throws Exception {
		String packId = "asg-notify";
		// 수신함은 Pack 과 무관하게 사람마다 하나다. 다른 시험과 섞이지 않게 이 시험만의 아이디로 배정한다.
		List<Action> stored = prepare(packId, "ntf-visit", "ntf-rest");
		long visit = stored.stream().filter(a -> "ntf-visit".equals(a.assignee())).count();
		long rest = stored.stream().filter(a -> "ntf-rest".equals(a.assignee())).count();
		assertThat(visit).isPositive();
		assertThat(rest).isPositive();

		// 조치가 배정되어 만들어지면 담당자마다 조치마다 알림이 하나다. 메일은 보내지 않았고 보낼 내용이 남아 있다.
		String mine = as("ntf-visit", get("/api/v1/notifications")).andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value((int) visit))
			.andExpect(jsonPath("$.unread").value((int) visit))
			.andExpect(jsonPath("$.unreadOnly").value(false))
			.andExpect(jsonPath("$.notifications[0].kind").value("ASSIGNED"))
			.andExpect(jsonPath("$.notifications[0].packId").value(packId))
			.andExpect(jsonPath("$.notifications[0].changeEventId").isString())
			.andExpect(jsonPath("$.notifications[0].actor").value(nullValue()))
			.andExpect(jsonPath("$.notifications[0].readAt").value(nullValue()))
			.andExpect(jsonPath("$.notifications[0].mailStatus").value("NOT_SENT"))
			// 모의 발송을 켜지 않았다 (설치 설정을 적지 않았다): 보낸 때가 없다 (D2 AD-508).
			.andExpect(jsonPath("$.notifications[0].mailSentAt").value(nullValue()))
			.andExpect(jsonPath("$.notifications[0].title").value(org.hamcrest.Matchers.containsString("배정")))
			.andExpect(jsonPath("$.notifications[0].body").value(org.hamcrest.Matchers.containsString("기한")))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		List<String> actionIds = JsonPath.read(mine, "$.notifications[*].actionId");
		assertThat(actionIds).containsExactlyInAnyOrderElementsOf(
				stored.stream().filter(a -> "ntf-visit".equals(a.assignee())).map(Action::id).toList());
		// 남의 수신함은 보이지 않는다: 받는 사람은 로그인한 사람이다. 받은 것이 없는 사람은 비어 있다.
		as("ntf-rest", get("/api/v1/notifications")).andExpect(jsonPath("$.total").value((int) rest));
		as("ntf-nobody", get("/api/v1/notifications")).andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(0))
			.andExpect(jsonPath("$.unread").value(0))
			.andExpect(jsonPath("$.notifications").isEmpty());

		// 다른 사람이 확정하면 담당자에게, 완료하면 담당자와 확정한 사람에게 알린다. 자기가 한 일은 자기에게 알리지 않는다.
		Action action = stored.stream().filter(a -> "ntf-visit".equals(a.assignee())).findFirst().orElseThrow();
		as("ntf-boss", org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/action-decisions")
			.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content("{ \"actionId\": " + q(action.id()) + ", \"decision\": \"CONFIRM\", \"expectedRevision\": 0 }"))
			.andExpect(status().isOk());
		as("ntf-visit", get("/api/v1/notifications").param("limit", "1"))
			.andExpect(jsonPath("$.unread").value((int) visit + 1))
			.andExpect(jsonPath("$.notifications[0].kind").value("CONFIRMED"))
			.andExpect(jsonPath("$.notifications[0].actor").value("ntf-boss"))
			.andExpect(jsonPath("$.notifications[0].actionId").value(action.id()));
		as("ntf-boss", get("/api/v1/notifications")).andExpect(jsonPath("$.total").value(0));
		as("ntf-visit", org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/action-decisions")
			.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content("{ \"actionId\": " + q(action.id()) + ", \"decision\": \"COMPLETE\", \"expectedRevision\": 1 }"))
			.andExpect(status().isOk());
		as("ntf-boss", get("/api/v1/notifications")).andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.notifications[0].kind").value("DONE"))
			.andExpect(jsonPath("$.notifications[0].actor").value("ntf-visit"));
		as("ntf-visit", get("/api/v1/notifications")).andExpect(jsonPath("$.total").value((int) visit + 1));

		// 읽음으로 표시: 내 것 하나와 남의 것 하나를 적는다. 내 것만 바뀐다.
		List<Integer> myIds = JsonPath.read(mine, "$.notifications[*].id");
		String others = as("ntf-rest", get("/api/v1/notifications").param("limit", "1")).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		Integer othersId = JsonPath.read(others, "$.notifications[0].id");
		as("ntf-visit", org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/notification-reads")
			.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content("{ \"ids\": [" + myIds.get(0) + ", " + othersId + "] }")).andExpect(status().isOk())
			.andExpect(jsonPath("$.marked").value(1))
			.andExpect(jsonPath("$.unread").value((int) visit));
		as("ntf-rest", get("/api/v1/notifications")).andExpect(jsonPath("$.unread").value((int) rest));
		as("ntf-visit", get("/api/v1/notifications").param("unreadOnly", "true"))
			.andExpect(jsonPath("$.unreadOnly").value(true))
			.andExpect(jsonPath("$.total").value((int) visit))
			.andExpect(jsonPath("$.notifications[*].id").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem(myIds.get(0)))));
		// 모두 읽음.
		as("ntf-visit", org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/notification-reads")
			.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content("{ \"all\": true }")).andExpect(status().isOk())
			.andExpect(jsonPath("$.marked").value((int) visit))
			.andExpect(jsonPath("$.unread").value(0));
		as("ntf-visit", get("/api/v1/notifications")).andExpect(jsonPath("$.unread").value(0))
			.andExpect(jsonPath("$.total").value((int) visit + 1))
			.andExpect(jsonPath("$.notifications[0].readAt").isString());
	}

	// ── B-29: 조치를 묶어 보고 묶음을 한 번에 확정한다 (D7 7절 "묶어 보기", D2 AD-457) ─────────────

	private static String bulk(String decision, List<Action> actions, String note) {
		StringBuilder items = new StringBuilder();
		for (Action action : actions) {
			items.append(items.isEmpty() ? "" : ", ").append("{ \"actionId\": ").append(q(action.id()))
				.append(", \"expectedRevision\": ").append(action.revision()).append(" }");
		}
		return "{ \"decision\": \"" + decision + "\", " + (note == null ? "" : "\"note\": " + q(note) + ", ") + "\"items\": ["
				+ items + "] }";
	}

	private org.springframework.test.web.servlet.ResultActions decideAll(String body) throws Exception {
		return this.mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/action-bulk-decisions")
			.with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
			.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content(body));
	}

	@Test
	void 조치를_변동과_규칙으로_묶어_보고_묶음에_든_조치를_규칙_번호로_걸러_본다() throws Exception {
		String packId = "asg-groups";
		List<Action> stored = prepare(packId);
		Map<String, List<Action>> expected = new java.util.TreeMap<>();
		for (Action action : stored) {
			expected.computeIfAbsent(action.changeEventId() + "\n" + action.ruleNo(), key -> new java.util.ArrayList<>()).add(action);
		}
		// 대상이 여럿인 묶음이 있어야 묶는 뜻이 있다.
		assertThat(expected.values()).anySatisfy(group -> assertThat(group.size()).isGreaterThan(1));

		String all = this.mvc.perform(get("/api/v1/action-groups").param("packId", packId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.packId").value(packId))
			.andExpect(jsonPath("$.total").value(expected.size()))
			.andExpect(jsonPath("$.groups.length()").value(expected.size()))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		int sum = 0;
		for (List<Action> group : expected.values()) {
			Action first = group.get(0);
			List<Map<String, Object>> shown = JsonPath.read(all, "$.groups[?(@.ruleNo == '" + first.ruleNo() + "' && @.changeEventId == '"
					+ first.changeEventId().replace("\\", "\\\\") + "')]");
			assertThat(shown).as(first.ruleNo()).hasSize(1);
			assertThat(shown.get(0).get("total")).isEqualTo(group.size());
			assertThat(shown.get(0).get("ruleLabel")).isEqualTo(first.ruleLabel());
			assertThat(shown.get(0).get("actionText")).isEqualTo(first.actionText());
			assertThat(shown.get(0).get("earliestDueDate"))
				.isEqualTo(group.stream().map(Action::dueDate).min(LocalDate::compareTo).orElseThrow().toString());
			// 모두 대기다: 상태마다의 수는 대기 하나뿐이다.
			assertThat(shown.get(0).get("counts").toString()).contains("PENDING").doesNotContain("CONFIRMED");
			sum += group.size();
			// 묶음에 든 조치: 변동과 규칙 번호로 거른 조치의 목록이다.
			this.mvc.perform(get("/api/v1/actions").param("packId", packId).param("changeEventId", first.changeEventId())
					.param("ruleNo", first.ruleNo()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.ruleNo").value(first.ruleNo()))
				.andExpect(jsonPath("$.total").value(group.size()));
			// 그 목록을 내보낸 파일의 행의 수도 같다 (머리 행 하나를 뺀다).
			String csv = this.mvc.perform(get("/api/v1/action-exports").param("packId", packId)
					.param("changeEventId", first.changeEventId()).param("ruleNo", first.ruleNo()).param("format", "json"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
			assertThat((List<?>) JsonPath.read(csv, "$.actions")).hasSize(group.size());
		}
		// 묶음의 수를 더하면 조치의 전체 수다.
		assertThat(sum).isEqualTo(stored.size());
		// 거르는 것은 조치의 목록과 같다: 담당자로 거르면 그 사람의 조치만 묶고 센다.
		long visit = stored.stream().filter(a -> "asg-user-visit".equals(a.assignee())).count();
		this.mvc.perform(get("/api/v1/action-groups").param("packId", packId).param("assignee", "asg-user-visit"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.assignee").value("asg-user-visit"))
			.andExpect(jsonPath("$.groups.length()").value((int) stored.stream()
				.filter(a -> "asg-user-visit".equals(a.assignee())).map(Action::changeEventId).distinct().count()))
			.andExpect(jsonPath("$.groups[*].ruleNo").value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("0001"))))
			.andExpect(jsonPath("$.groups[*].total").value(new org.hamcrest.TypeSafeMatcher<List<Integer>>() {
				@Override
				protected boolean matchesSafely(List<Integer> totals) {
					return totals.stream().mapToInt(Integer::intValue).sum() == visit;
				}

				@Override
				public void describeTo(org.hamcrest.Description description) {
					description.appendText("묶음의 수를 더하면 " + visit);
				}
			}));
		// 나눠 받는다.
		this.mvc.perform(get("/api/v1/action-groups").param("packId", packId).param("limit", "1").param("offset", "1"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(expected.size()))
			.andExpect(jsonPath("$.offset").value(1))
			.andExpect(jsonPath("$.groups.length()").value(1));
		// 틀린 요청.
		this.mvc.perform(get("/api/v1/action-groups")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_PACK_ID"));
		this.mvc.perform(get("/api/v1/action-groups").param("packId", "asg-없는-pack")).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PACK_NOT_FOUND"));
		this.mvc.perform(get("/api/v1/action-groups").param("packId", packId).param("status", "FINISHED"))
			.andExpect(status().isBadRequest());
		this.mvc.perform(get("/api/v1/actions").param("packId", packId).param("ruleNo", ""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_RULE_NO"));
	}

	@Test
	void 묶음의_조치를_한_번에_확정하고_완료하며_하나라도_안_되면_아무것도_바꾸지_않는다() throws Exception {
		String packId = "asg-bulk";
		List<Action> stored = prepare(packId);
		List<Action> group = stored.stream().filter(a -> "0001".equals(a.ruleNo())).toList();
		assertThat(group.size()).isGreaterThan(1);
		ActionRecords records = new ActionRecords(this.dataSource);

		// 그 사이 다른 사람이 하나를 보류했다: 본 것이 옛것이라 모두 안 된다.
		as("asg-other", org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/action-decisions")
			.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content("{ \"actionId\": " + q(group.get(1).id()) + ", \"decision\": \"HOLD\", \"expectedRevision\": 0,"
					+ " \"note\": \"미룬다\" }")).andExpect(status().isOk());
		long before = this.audit.lastId();
		decideAll(bulk("CONFIRM", group, null)).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ACTION_BULK_DECISION_CONFLICT"))
			.andExpect(jsonPath("$.requested").value(group.size()))
			.andExpect(jsonPath("$.refusals.length()").value(1))
			.andExpect(jsonPath("$.refusals[0].actionId").value(group.get(1).id()))
			.andExpect(jsonPath("$.refusals[0].reason").value("STALE"))
			.andExpect(jsonPath("$.refusals[0].currentStatus").value("ON_HOLD"))
			.andExpect(jsonPath("$.refusals[0].currentRevision").value(1));
		assertThat(records.find(group.get(0).id()).orElseThrow().status().name()).isEqualTo("PENDING");
		// 거부된 요청도 감사 기록에 남는다: 무엇을 몇 건에 하려 했는지.
		List<com.altumlab.tabnit.common.AuditRecord> refused = this.audit.after(before).stream()
			.filter(row -> "decideActions".equals(row.action())).toList();
		assertThat(refused).hasSize(2);
		assertThat(refused.get(1).outcome()).isEqualTo(com.altumlab.tabnit.common.AuditOutcome.FAILED);
		assertThat(refused.get(1).httpStatus()).isEqualTo(409);
		assertThat(refused.get(1).detail()).isEqualTo("decision=CONFIRM; count=" + group.size());

		// 지금의 것을 다시 받아 보내면 모두 확정된다 (보류한 것도 확정할 수 있다).
		List<Action> current = group.stream().map(a -> records.find(a.id()).orElseThrow()).toList();
		decideAll(bulk("CONFIRM", current, null)).andExpect(status().isOk())
			.andExpect(jsonPath("$.decision").value("CONFIRM"))
			.andExpect(jsonPath("$.changed").value(group.size()))
			.andExpect(jsonPath("$.actions.length()").value(group.size()))
			.andExpect(jsonPath("$.actions[0].id").value(current.get(0).id()))
			.andExpect(jsonPath("$.actions[*].status").value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("CONFIRMED"))));
		// 이어서 한 번에 완료한다. 이력은 조치마다 남는다.
		List<Action> confirmed = group.stream().map(a -> records.find(a.id()).orElseThrow()).toList();
		decideAll(bulk("COMPLETE", confirmed, "모두 끝냈다")).andExpect(status().isOk())
			.andExpect(jsonPath("$.actions[*].status").value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("DONE"))));
		assertThat(records.history(group.get(0).id())).extracting(d -> d.toStatus().name()).containsExactly("CONFIRMED", "DONE");
		assertThat(records.history(group.get(0).id()).get(1).note()).isEqualTo("모두 끝냈다");
		assertThat(records.history(group.get(0).id()).get(1).decidedBy()).isEqualTo("asg-officer");

		// 한 번에 할 수 있는 것은 확정과 완료뿐이다. 그 밖의 틀린 요청은 어느 항목인지 알린다.
		List<Action> other = stored.stream().filter(a -> !"0001".equals(a.ruleNo())).limit(1).toList();
		decideAll(bulk("HOLD", other, "미룬다")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_DECISION")).andExpect(jsonPath("$.field").value("decision"));
		decideAll("{ \"decision\": \"CONFIRM\", \"items\": [] }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_ITEMS")).andExpect(jsonPath("$.field").value("items"));
		decideAll("{ \"decision\": \"CONFIRM\" }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_ITEMS"));
		// 한도를 하나 넘겼다.
		StringBuilder tooMany = new StringBuilder();
		for (int i = 0; i <= 500; i++) {
			tooMany.append(i == 0 ? "" : ", ").append("{ \"actionId\": \"asg-bulk-없는-").append(i).append("\", \"expectedRevision\": 0 }");
		}
		decideAll("{ \"decision\": \"CONFIRM\", \"items\": [" + tooMany + "] }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_ITEMS"));
		decideAll("{ \"decision\": \"CONFIRM\", \"items\": [ { \"actionId\": " + q(other.get(0).id()) + " } ] }")
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ITEMS"));
		decideAll("{ \"decision\": \"CONFIRM\", \"items\": [ { \"actionId\": " + q(other.get(0).id())
				+ ", \"expectedRevision\": 0 }, { \"actionId\": " + q(other.get(0).id()) + ", \"expectedRevision\": 0 } ] }")
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ITEMS"));
		decideAll("{ \"decision\": \"CONFIRM\", \"items\": [ { \"actionId\": \"asg-bulk-없는 조치\", \"expectedRevision\": 0 } ] }")
			.andExpect(status().isConflict()).andExpect(jsonPath("$.refusals[0].reason").value("NOT_FOUND"))
			.andExpect(jsonPath("$.refusals[0].currentStatus").value(nullValue()));
		assertThat(records.find(other.get(0).id()).orElseThrow().status().name()).isEqualTo("PENDING");
		MockMvc anonymous = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		anonymous.perform(get("/api/v1/action-groups").param("packId", packId)).andExpect(status().isUnauthorized());
	}

	// ── B-31: 변동 이벤트의 철회와 그 되돌리기 (D7 5절 "변동 이벤트의 철회", D2 AD-460) ─────────────────

	private org.springframework.test.web.servlet.ResultActions withdrawal(String loginId, String role, String body) throws Exception {
		return this.mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/change-event-withdrawals")
			.with(user(loginId).roles("ADMIN".equals(role) ? TestRoles.ADMIN_NAMES : TestRoles.OFFICER_NAMES))
			.with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
			.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content(body));
	}

	@Test
	void 관리자가_변동을_철회하면_대기인_조치가_거둬지고_되돌리면_되살아나며_차례가_남는다() throws Exception {
		String packId = "asg-wd";
		List<Action> stored = prepare(packId, "wd-visit", "wd-rest");
		String event = stored.get(0).changeEventId();
		List<Action> ofEvent = stored.stream().filter(a -> a.changeEventId().equals(event)).toList();
		assertThat(ofEvent.size()).isGreaterThan(1);
		ActionRecords records = new ActionRecords(this.dataSource);
		// 하나는 확정해 둔다: 철회해도 그대로 남는다.
		as("wd-visit", org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/action-decisions")
			.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content("{ \"actionId\": " + q(ofEvent.get(0).id()) + ", \"decision\": \"CONFIRM\", \"expectedRevision\": 0 }"))
			.andExpect(status().isOk());
		String withdraw = "{ \"changeEventId\": " + q(event) + ", \"change\": \"WITHDRAW\", \"note\": \"잘못 올린 판이다\" }";
		String restore = "{ \"changeEventId\": " + q(event) + ", \"change\": \"RESTORE\", \"note\": \"잘못 철회했다\" }";

		// 담당자는 하지 못한다.
		withdrawal("wd-officer", "OFFICER", withdraw).andExpect(status().isForbidden());
		long before = this.audit.lastId();

		withdrawal("wd-admin", "ADMIN", withdraw).andExpect(status().isOk())
			.andExpect(jsonPath("$.changeEventId").value(event))
			.andExpect(jsonPath("$.status").value("WITHDRAWN"))
			.andExpect(jsonPath("$.changedActions").value(ofEvent.size() - 1))
			.andExpect(jsonPath("$.actionCounts[?(@.status == 'CONFIRMED')].count").value(1))
			.andExpect(jsonPath("$.actionCounts[?(@.status == 'WITHDRAWN')].count").value(ofEvent.size() - 1));

		// 조치: 확정한 것은 그대로, 나머지는 철회. 이력에 변동의 철회 때문이라는 것이 온다.
		assertThat(records.find(ofEvent.get(0).id()).orElseThrow().status().name()).isEqualTo("CONFIRMED");
		this.mvc.perform(get("/api/v1/action").param("actionId", ofEvent.get(1).id()))
			.andExpect(jsonPath("$.action.status").value("WITHDRAWN"))
			.andExpect(jsonPath("$.action.allowedDecisions.length()").value(0))
			.andExpect(jsonPath("$.history[0].cause").value("CHANGE_WITHDRAWN"))
			.andExpect(jsonPath("$.history[0].decidedBy").value("wd-admin"))
			.andExpect(jsonPath("$.history[0].note").value("잘못 올린 판이다"));
		// 변동의 목록에 철회됨으로 보이고 그 상태로 거른다.
		this.mvc.perform(get("/api/v1/change-events").param("packId", packId).param("status", "WITHDRAWN"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.changes[0].changeEventId").value(event))
			.andExpect(jsonPath("$.changes[0].status").value("WITHDRAWN"));
		// 이미 철회된 것을 다시 철회하면 알린다.
		withdrawal("wd-admin", "ADMIN", withdraw).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CHANGE_EVENT_WITHDRAWAL_REJECTED"));

		withdrawal("wd-admin-2", "ADMIN", restore).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PROCESSED"))
			.andExpect(jsonPath("$.changedActions").value(ofEvent.size() - 1));

		// 되살아난 조치는 대기이고 다시 할 수 있다. 바뀐 횟수는 둘이다.
		this.mvc.perform(get("/api/v1/action").param("actionId", ofEvent.get(1).id()))
			.andExpect(jsonPath("$.action.status").value("PENDING"))
			.andExpect(jsonPath("$.action.revision").value(2))
			.andExpect(jsonPath("$.history[1].cause").value("CHANGE_RESTORED"));
		// 철회되어 있지 않은 것을 되돌리면 알린다.
		withdrawal("wd-admin", "ADMIN", restore).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CHANGE_EVENT_WITHDRAWAL_REJECTED"));
		// 철회하고 되돌린 차례를 담당자도 본다.
		this.mvc.perform(get("/api/v1/change-event-withdrawals").param("changeEventId", event))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PROCESSED"))
			.andExpect(jsonPath("$.withdrawals.length()").value(2))
			.andExpect(jsonPath("$.withdrawals[0].kind").value("WITHDRAWN"))
			.andExpect(jsonPath("$.withdrawals[0].decidedBy").value("wd-admin"))
			.andExpect(jsonPath("$.withdrawals[0].note").value("잘못 올린 판이다"))
			.andExpect(jsonPath("$.withdrawals[1].kind").value("RESTORED"))
			.andExpect(jsonPath("$.withdrawals[1].decidedBy").value("wd-admin-2"));
		// 감사 기록: 무엇을 했는지와 몇 건이 바뀌었는지. 사유는 남기지 않는다.
		List<com.altumlab.tabnit.common.AuditRecord> rows = this.audit.after(before).stream()
			.filter(row -> "withdrawChangeEvent".equals(row.action())).toList();
		assertThat(rows).isNotEmpty();
		assertThat(rows.get(1).target()).isEqualTo("changeEventId=" + event);
		assertThat(rows.get(1).detail()).isEqualTo("change=WITHDRAW; changedActions=" + (ofEvent.size() - 1));
		assertThat(rows.toString()).doesNotContain("잘못 올린 판이다");

		// 틀린 요청.
		withdrawal("wd-admin", "ADMIN", "{ \"changeEventId\": " + q(event) + ", \"change\": \"WITHDRAW\" }")
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_NOTE"));
		withdrawal("wd-admin", "ADMIN", "{ \"changeEventId\": " + q(event) + ", \"change\": \"DELETE\", \"note\": \"x\" }")
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CHANGE"));
		withdrawal("wd-admin", "ADMIN", "{ \"change\": \"WITHDRAW\", \"note\": \"x\" }")
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_CHANGE_EVENT_ID"));
		withdrawal("wd-admin", "ADMIN", "{ \"changeEventId\": \"asg-wd|없는 변동\", \"change\": \"WITHDRAW\", \"note\": \"x\" }")
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CHANGE_EVENT_NOT_FOUND"));
		this.mvc.perform(get("/api/v1/change-event-withdrawals").param("changeEventId", "asg-wd|없는 변동"))
			.andExpect(status().isNotFound());
	}

	@Test
	void 안_읽은_수만_묻는_것은_내_것의_수만_주고_감사_기록에_남지_않는다() throws Exception {
		String packId = "asg-count";
		List<Action> stored = prepare(packId, "ntc-visit", "ntc-rest");
		long visit = stored.stream().filter(a -> "ntc-visit".equals(a.assignee())).count();
		long before = this.audit.lastId();

		// 화면의 위 띠가 화면을 옮길 때마다 묻는다. 수 하나만 온다: 알림의 내용은 없다.
		String body = as("ntc-visit", get("/api/v1/notification-count")).andExpect(status().isOk())
			.andExpect(jsonPath("$.unread").value((int) visit))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(body).doesNotContain("title").doesNotContain("actionId");
		as("ntc-nobody", get("/api/v1/notification-count")).andExpect(jsonPath("$.unread").value(0));
		// 감사 기록에 남지 않는다 (내 정보를 묻는 것과 같다, D2 AD-274, AD-455).
		assertThat(this.audit.after(before)).isEmpty();
		// 수신함을 보는 것과 읽음으로 표시하는 것은 남는다.
		as("ntc-visit", get("/api/v1/notifications")).andExpect(status().isOk());
		as("ntc-visit", org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/notification-reads")
			.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content("{ \"all\": true }")).andExpect(status().isOk());
		assertThat(this.audit.after(before)).extracting(com.altumlab.tabnit.common.AuditRecord::action)
			.containsOnly("listNotifications", "markNotificationsRead");
		as("ntc-visit", get("/api/v1/notification-count")).andExpect(jsonPath("$.unread").value(0));
		// 로그인하지 않으면 받지 못한다.
		MockMvc anonymous = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		anonymous.perform(get("/api/v1/notification-count")).andExpect(status().isUnauthorized());
	}

	@Test
	void 수신함의_틀린_요청은_어느_항목인지_알리고_로그인하지_않으면_받지_못한다() throws Exception {
		as("ntf-input", get("/api/v1/notifications").param("unreadOnly", "yes")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_UNREAD_ONLY"));
		as("ntf-input", get("/api/v1/notifications").param("limit", "0")).andExpect(status().isBadRequest());
		for (String body : new String[] { "{}", "{ \"ids\": [] }", "{ \"ids\": [\"1\"] }", "{ \"ids\": [0] }", "{ \"ids\": [1.5] }",
				"{ \"ids\": 3 }", "{ \"all\": \"true\" }", "{ \"all\": true, \"ids\": [1] }", "{ \"all\": false }" }) {
			as("ntf-input", org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/notification-reads")
				.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
				.content(body)).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_NOTIFICATION_IDS"));
		}
		// 없는 번호는 오류가 아니다: 바뀐 것이 없다.
		as("ntf-input", org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/notification-reads")
			.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
			.content("{ \"ids\": [999999999] }")).andExpect(status().isOk()).andExpect(jsonPath("$.marked").value(0));
		MockMvc anonymous = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		anonymous.perform(get("/api/v1/notifications")).andExpect(status().isUnauthorized());
	}

	private List<Action> prepare(String packId) throws Exception {
		return prepare(packId, "asg-user-visit", "asg-user-rest");
	}

	/** 시험용 Pack 의 사본에 배정 표와 역할을 더해 적재하고 판을 올려 조치를 만든다. */
	private List<Action> prepare(String packId, String visit, String rest) throws Exception {
		Path pack = PackCopies.copyInto(this.temp.resolve(packId + "-copy"), packId, text -> text.replace(RULE_END, RULE_WITH_ROLE));
		assertThat(Files.readString(pack.resolve("rules/rules.ttl"), StandardCharsets.UTF_8)).contains("tabnit:assigneeRole");
		Files.writeString(pack.resolve("assignments.ttl"), """
				@prefix tabnit: <urn:tabnit:vocab:> .
				@prefix ex: <urn:tabnit:pack:%s:> .
				ex:배정-1 a tabnit:Assignment ; tabnit:role "사업 점검" ; tabnit:scopeValue "방문 건강 관리" ; tabnit:assignee "%s" .
				ex:배정-2 a tabnit:Assignment ; tabnit:role "사업 점검" ; tabnit:assignee "%s" .
				""".formatted(packId, visit, rest), StandardCharsets.UTF_8);
		new PackLoader(this.dataSource).load(pack, Instant.parse("2026-07-01T00:00:00Z"));
		for (String[] edition : EDITIONS) {
			this.processing.submit(packId, edition[0], edition[1], Files.readAllBytes(pack.resolve("data/" + edition[1])),
					LocalDate.parse(edition[2]));
		}
		List<Action> actions = new ActionRecords(this.dataSource).packActions(packId, null, null);
		assertThat(actions).hasSizeGreaterThan(2);
		return actions;
	}
}
