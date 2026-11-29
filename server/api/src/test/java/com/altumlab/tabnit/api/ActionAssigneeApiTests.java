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
			.defaultRequest(get("/").with(user("asg-officer").roles("OFFICER")))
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
				this.accounts.create(loginId, "지어낸-비밀번호-0001!", com.altumlab.tabnit.common.Role.OFFICER,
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
			.with(user("asg-officer-2").roles("OFFICER"))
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

	/** 시험용 Pack 의 사본에 배정 표와 역할을 더해 적재하고 판을 올려 조치를 만든다. */
	private List<Action> prepare(String packId) throws Exception {
		Path pack = PackCopies.copyInto(this.temp.resolve(packId + "-copy"), packId, text -> text.replace(RULE_END, RULE_WITH_ROLE));
		assertThat(Files.readString(pack.resolve("rules/rules.ttl"), StandardCharsets.UTF_8)).contains("tabnit:assigneeRole");
		Files.writeString(pack.resolve("assignments.ttl"), """
				@prefix tabnit: <urn:tabnit:vocab:> .
				@prefix ex: <urn:tabnit:pack:%s:> .
				ex:배정-1 a tabnit:Assignment ; tabnit:role "사업 점검" ; tabnit:scopeValue "방문 건강 관리" ; tabnit:assignee "asg-user-visit" .
				ex:배정-2 a tabnit:Assignment ; tabnit:role "사업 점검" ; tabnit:assignee "asg-user-rest" .
				""".formatted(packId), StandardCharsets.UTF_8);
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
