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
