package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

/**
 * B-38: 규칙 워크벤치의 API (docs/api/openapi.yaml 의 getRuleDraft 부터 deployRuleDraft, D7 10절 "규칙 워크벤치",
 * D2 AD-566). 작업 사본을 만들고, 규칙을 고치고, 검토와 승인을 거쳐, 사전 점검을 통과하면 새 버전으로 배포한다.
 *
 * <p>시험용 Pack 의 사본을 쓴다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RuleDraftsApiTests {

	private static final String[][] EDITIONS = { { "program", "program-v1.csv", "2026-01-01" },
			{ "guideline", "guideline-v1.csv", "2026-01-01" },
			{ "guideline-program", "guideline-program-v1.csv", "2026-01-01" }, { "team", "team-v1.csv", "2026-01-01" },
			{ "guideline", "guideline-v2.csv", "2026-03-01" },
			{ "guideline-program", "guideline-program-v2.csv", "2026-03-01" } };

	private static final RequestPostProcessor AUTHOR = user("rw-author").roles("RULE_MANAGER");

	private static final RequestPostProcessor REVIEWER = user("rw-reviewer").roles("RULE_MANAGER");

	private static final RequestPostProcessor OFFICER = user("rw-officer").roles(TestRoles.OFFICER_NAMES);

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	ObjectMapper json;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	@Test
	void 작업_사본을_만들어_고치고_승인을_받아_배포하면_Pack_의_새_버전이_되고_다음_변동부터_걸린다() throws Exception {
		String packId = "rw-flow";
		load(packId);
		String before = body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR);
		String version = JsonPath.read(before, "$.packVersion");

		// 없을 때는 draft 가 null 이다.
		send(get("/api/v1/rule-draft").param("packId", packId), AUTHOR).andExpect(status().isOk())
			.andExpect(jsonPath("$.packVersion", is(version)))
			.andExpect(jsonPath("$.draft").doesNotExist());
		String created = body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		assertThat(JsonPath.<String>read(created, "$.draft.status")).isEqualTo("DRAFT");
		assertThat(JsonPath.<List<String>>read(created, "$.draft.rules[*].state")).containsOnly("SAME");
		assertThat(JsonPath.<Object>read(created, "$.draft.rules[*].rule").toString())
			.isEqualTo(JsonPath.<Object>read(before, "$.rules").toString());
		send(call("/api/v1/rule-drafts", Map.of("packId", packId)), REVIEWER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_EXISTS")));

		// 첫 규칙을 끈다. 받은 규칙을 그대로 고쳐 보낸다.
		Map<String, Object> first = new LinkedHashMap<>(JsonPath.<Map<String, Object>>read(before, "$.rules[0]"));
		String ruleNo = (String) first.get("ruleNo");
		first.put("enabled", false);
		String edited = body(call("/api/v1/rule-draft-rules", Map.of("packId", packId, "rule", first)), AUTHOR);
		assertThat(JsonPath.<List<String>>read(edited, "$.draft.rules[?(@.rule.ruleNo == '" + ruleNo + "')].state"))
			.containsExactly("CHANGED");
		assertThat(JsonPath.<List<String>>read(edited, "$.draft.changes[*].kind")).containsExactly("DISABLED");
		// 틀린 규칙은 무엇이 틀렸는지와 함께 거부된다.
		Map<String, Object> wrong = new LinkedHashMap<>(first);
		wrong.put("ruleNo", "9001");
		wrong.put("targetType", "없는유형");
		send(call("/api/v1/rule-draft-rules", Map.of("packId", packId, "rule", wrong)), AUTHOR)
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code", is("PACK_INVALID")))
			.andExpect(jsonPath("$.problems[0].message").exists());
		// 서로 어긋나는 것을 말없이 버리지 않는다: 켜짐이 글자다, 속성 없는 조건에 값이 있다.
		Map<String, Object> odd = new LinkedHashMap<>(first);
		odd.put("enabled", "false");
		send(call("/api/v1/rule-draft-rules", Map.of("packId", packId, "rule", odd)), AUTHOR).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field", is("rule.enabled")));
		Map<String, Object> stray = new LinkedHashMap<>(first);
		stray.put("conditions", List.of(Map.of("subject", "IMPACT_TARGET", "values", List.of("x"))));
		send(call("/api/v1/rule-draft-rules", Map.of("packId", packId, "rule", stray)), AUTHOR).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_RULE")));
		// 모양이 틀린 규칙 (필드가 없다)은 400 이다.
		send(call("/api/v1/rule-draft-rules", Map.of("packId", packId, "rule", Map.of("ruleNo", "9002"))), AUTHOR)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_RULE")));

		// 사전 점검: 승인 전에도 돈다. 저장된 변동을 작업 사본의 규칙으로 다시 평가한 것이 담긴다.
		String checks = body(call("/api/v1/rule-draft-checks", Map.of("packId", packId)), AUTHOR);
		assertThat(JsonPath.<List<String>>read(checks, "$.checks[*].key")).containsExactly("LOADABLE", "VERIFICATION", "REPLAY");
		assertThat(JsonPath.<String>read(checks, "$.nextVersion")).isNotEqualTo(version);
		assertThat(JsonPath.<Integer>read(checks, "$.evaluatedChangeEvents")).isPositive();
		// 첫 규칙을 껐으니 그 규칙이 만들던 조치가 없어진다: 달라지는 변동이 있고, 없어지는 수만 있다.
		List<Integer> removed = JsonPath.read(checks, "$.actionDifferences[*].removed");
		List<Integer> added = JsonPath.read(checks, "$.actionDifferences[*].added");
		assertThat(removed).isNotEmpty().allMatch(count -> count > 0);
		assertThat(added).containsOnly(0);
		// 이 설치에는 검증 질문의 폴더가 없다: 달라지는 것은 알리기만 하고 막지 않는다.
		assertThat(JsonPath.<Boolean>read(checks, "$.deployable")).isTrue();

		// 승인 전에는 배포하지 못한다. 쓴 사람은 스스로 승인하지 못한다.
		send(call("/api/v1/rule-draft-deployments", Map.of("packId", packId)), AUTHOR).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_NOT_APPROVED")));
		String submitted = body(call("/api/v1/rule-draft-submissions", Map.of("packId", packId, "note", "현장 요청")), AUTHOR);
		assertThat(JsonPath.<String>read(submitted, "$.draft.status")).isEqualTo("REVIEW");
		String hash = JsonPath.read(submitted, "$.draft.contentHash");
		// 본 것의 지문이 없거나 다르면 판정을 받지 않는다.
		send(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE")), REVIEWER)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field", is("contentHash")));
		send(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE", "contentHash", "0".repeat(64))),
				REVIEWER)
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_PACK_CHANGED")));
		send(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE", "contentHash", hash)), AUTHOR)
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_SAME_PERSON")));
		send(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "MAYBE", "contentHash", hash)), REVIEWER)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_DECISION")));
		send(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE", "comment", "확인", "contentHash", hash)), REVIEWER)
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.draft.status", is("APPROVED")))
			.andExpect(jsonPath("$.draft.decidedBy", is("rw-reviewer")));

		send(call("/api/v1/rule-draft-deployments", Map.of("packId", packId)), REVIEWER).andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome", is("UPDATED")));
		String after = body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<String>read(after, "$.packVersion")).isEqualTo(JsonPath.<String>read(checks, "$.nextVersion"));
		assertThat(JsonPath.<List<Boolean>>read(after, "$.rules[?(@.ruleNo == '" + ruleNo + "')].enabled")).containsExactly(false);
		// 적재 이력에 남는다: 올린 사람은 쓴 사람, 승인한 사람이 따로.
		String loads = body(get("/api/v1/pack-loads").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<String>read(loads, "$.loads[0].loadedBy")).isEqualTo("rw-author");
		assertThat(JsonPath.<String>read(loads, "$.loads[0].approvedBy")).isEqualTo("rw-reviewer");
		assertThat(JsonPath.<Boolean>read(loads, "$.loads[0].archived")).isTrue();
		// 작업 사본은 없어졌다.
		send(get("/api/v1/rule-draft").param("packId", packId), AUTHOR).andExpect(jsonPath("$.draft").doesNotExist());
	}

	@Test
	void 규칙을_지우고_반려하고_버리는_길과_틀린_요청() throws Exception {
		String packId = "rw-states";
		load(packId);
		send(call("/api/v1/rule-draft-rule-removals", Map.of("packId", packId, "ruleNo", "0001")), AUTHOR)
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_NOT_FOUND")));
		send(call("/api/v1/rule-drafts", Map.of("packId", "rw-none")), AUTHOR).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code", is("PACK_NOT_FOUND")));
		send(call("/api/v1/rule-drafts", Map.of()), AUTHOR).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("MISSING_PACK_ID")));
		String created = body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		String ruleNo = JsonPath.read(created, "$.draft.rules[0].rule.ruleNo");
		send(call("/api/v1/rule-draft-submissions", Map.of("packId", packId)), AUTHOR).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_NOTHING_CHANGED")));
		send(call("/api/v1/rule-draft-rule-removals", Map.of("packId", packId, "ruleNo", "없는번호")), AUTHOR)
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code", is("RULE_NOT_FOUND")));
		String removed = body(call("/api/v1/rule-draft-rule-removals", Map.of("packId", packId, "ruleNo", ruleNo)), AUTHOR);
		assertThat(JsonPath.<List<String>>read(removed, "$.draft.removedRules[*].ruleNo")).containsExactly(ruleNo);
		String hash = JsonPath.read(body(call("/api/v1/rule-draft-submissions", Map.of("packId", packId)), AUTHOR),
				"$.draft.contentHash");
		send(call("/api/v1/rule-draft-rule-removals", Map.of("packId", packId, "ruleNo", ruleNo)), AUTHOR)
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_NOT_EDITABLE")));
		send(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "REJECT", "comment", "지우지 않는다", "contentHash", hash)),
				REVIEWER)
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.draft.status", is("REJECTED")))
			.andExpect(jsonPath("$.draft.decisionComment", is("지우지 않는다")));
		send(call("/api/v1/rule-draft-discards", Map.of("packId", packId)), AUTHOR).andExpect(status().isOk())
			.andExpect(jsonPath("$.draft").doesNotExist());
		send(call("/api/v1/rule-draft-discards", Map.of("packId", packId)), AUTHOR).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_NOT_FOUND")));
	}

	@Test
	void 버전을_올릴_수_없는_Pack_은_작업_사본을_만들_때_까닭을_알린다() throws Exception {
		String packId = "rw-version";
		// 버전의 줄을 온전한 주소로 적은 Pack: 읽히지만 제품이 그 줄을 찾아 올리지 못한다.
		PackCopies.load(this.dataSource, this.temp, packId,
				text -> text.replace("tabnit:packVersion \"", "<urn:tabnit:vocab:packVersion> \""));
		send(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("PACK_CHANGE_REJECTED")))
			.andExpect(jsonPath("$.reasons[0]").exists());
		send(get("/api/v1/rule-draft").param("packId", packId), AUTHOR).andExpect(jsonPath("$.draft").doesNotExist());
	}

	@Test
	void Pack_관리_권한이_없으면_보지도_고치지도_못한다() throws Exception {
		send(get("/api/v1/rule-draft").param("packId", "rw-any"), OFFICER).andExpect(status().isForbidden());
		for (String path : List.of("/api/v1/rule-drafts", "/api/v1/rule-draft-rules", "/api/v1/rule-draft-rule-removals",
				"/api/v1/rule-draft-submissions", "/api/v1/rule-draft-decisions", "/api/v1/rule-draft-discards",
				"/api/v1/rule-draft-checks", "/api/v1/rule-draft-deployments")) {
			send(call(path, Map.of("packId", "rw-any")), OFFICER).andExpect(status().isForbidden());
			this.mvc.perform(call(path, Map.of("packId", "rw-any")).with(csrf())).andExpect(status().isUnauthorized());
		}
	}

	private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder call(String path, Map<String, Object> body) {
		return post(path).contentType(MediaType.APPLICATION_JSON).content(this.json.writeValueAsString(body));
	}

	private ResultActions send(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
			RequestPostProcessor who) throws Exception {
		return this.mvc.perform(request.with(who).with(csrf()));
	}

	private String body(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
			RequestPostProcessor who) throws Exception {
		return send(request, who).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private void load(String packId) throws Exception {
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		for (String[] edition : EDITIONS) {
			Path file = pack.resolve("data/" + edition[1]);
			this.mvc.perform(multipart("/api/v1/editions").with(user("rw-loader").roles(TestRoles.ADMIN_NAMES)).with(csrf())
					.param("packId", packId).param("inputSourceId", edition[0]).param("effectiveDate", edition[2])
					.file(new MockMultipartFile("file", edition[1], "text/csv", Files.readAllBytes(file))))
				.andExpect(status().isOk());
		}
	}
}
