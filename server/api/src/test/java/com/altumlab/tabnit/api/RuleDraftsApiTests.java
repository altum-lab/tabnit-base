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

	// ── 정의를 고친다 (카드 B-47, D7 10절 "규칙 워크벤치", D2 AD-582) ──────────────

	@Test
	void 작업_사본에서_속성을_더하고_이름표를_고치고_가릴_속성을_켜서_배포하면_Pack_의_정의가_그렇게_된다() throws Exception {
		String packId = "rw-ontology";
		load(packId);
		String created = body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		// 처음에는 적재된 정의 그대로다.
		assertThat(JsonPath.<Boolean>read(created, "$.draft.ontology.changed")).isFalse();
		assertThat(JsonPath.<List<String>>read(created, "$.draft.ontology.attributes[*].state")).containsOnly("SAME");
		String before = JsonPath.read(created, "$.draft.contentHash");

		// 속성을 더한다.
		String added = body(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "name", "지어낸메모", "label", "지어낸 메모",
				"entityType", "운영지침", "valueFormat", "STRING")), AUTHOR);
		assertThat(JsonPath.<Boolean>read(added, "$.draft.ontology.changed")).isTrue();
		assertThat(JsonPath.<List<String>>read(added, "$.draft.ontology.attributes[?(@.name == '지어낸메모')].state")).containsExactly("ADDED");
		assertThat(JsonPath.<String>read(added, "$.draft.contentHash")).isNotEqualTo(before);
		assertThat(JsonPath.<List<String>>read(added, "$.draft.changes[*].kind")).containsExactly("ATTRIBUTE_SAVED");
		// 있는 속성의 이름표를 고치고 가릴 속성으로 켠다.
		String changed = body(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "name", "점검주기일", "label", "점검의 주기 (일)",
				"entityType", "운영지침", "valueFormat", "INTEGER", "sensitive", true)), AUTHOR);
		assertThat(JsonPath.<List<String>>read(changed, "$.draft.ontology.attributes[?(@.name == '점검주기일')].state")).containsExactly("CHANGED");
		assertThat(JsonPath.<List<Boolean>>read(changed, "$.draft.ontology.attributes[?(@.name == '점검주기일')].sensitive")).containsExactly(true);
		// 개체 유형과 관계 유형의 이름표를 고친다.
		String relation = JsonPath.<List<String>>read(changed, "$.draft.ontology.relationTypes[*].name").get(0);
		body(call("/api/v1/rule-draft-labels", Map.of("packId", packId, "kind", "ENTITY_TYPE", "name", "운영지침", "label", "운영 지침서")), AUTHOR);
		String labeled = body(call("/api/v1/rule-draft-labels",
				Map.of("packId", packId, "kind", "RELATION_TYPE", "name", relation, "label", "고친 관계의 이름표")), AUTHOR);
		assertThat(JsonPath.<List<String>>read(labeled, "$.draft.ontology.entityTypes[?(@.name == '운영지침')].label")).containsExactly("운영 지침서");
		assertThat(JsonPath.<List<String>>read(labeled, "$.draft.changes[*].kind"))
			.containsExactly("ATTRIBUTE_SAVED", "ATTRIBUTE_SAVED", "LABEL_CHANGED", "LABEL_CHANGED");
		// 같은 값으로 다시 넣으면 바뀐 것이 없다.
		assertThat(JsonPath.<List<Object>>read(body(call("/api/v1/rule-draft-labels",
				Map.of("packId", packId, "kind", "ENTITY_TYPE", "name", "운영지침", "label", "운영 지침서")), AUTHOR), "$.draft.changes")).hasSize(4);
		// 적재된 정의는 아직 그대로다.
		assertThat(JsonPath.<List<String>>read(body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR),
				"$.attributes[*].name")).doesNotContain("지어낸메모");

		// 받지 않는 것: 있는 속성의 형식을 바꾼다, 없는 이름의 이름표, 없는 유형의 속성, 표시 이름으로 쓰는 속성을 가린다.
		send(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "name", "점검주기일", "label", "주기", "entityType", "운영지침",
				"valueFormat", "STRING")), AUTHOR).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_DEFINITION_EDIT")));
		send(call("/api/v1/rule-draft-labels", Map.of("packId", packId, "kind", "ATTRIBUTE", "name", "없는속성", "label", "이름표")), AUTHOR)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_DEFINITION_EDIT")));
		send(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "name", "다른메모", "label", "다른 메모", "entityType", "없는유형",
				"valueFormat", "STRING")), AUTHOR).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.code", is("PACK_INVALID")));
		send(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "name", "지침제목", "label", "지침 제목", "entityType", "운영지침",
				"valueFormat", "STRING", "sensitive", true)), AUTHOR).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.code", is("PACK_INVALID")));
		send(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "name", "빈것", "label", " ", "entityType", "운영지침",
				"valueFormat", "STRING")), AUTHOR).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field", is("label")));
		// 거부된 것들은 작업 사본을 바꾸지 않았다.
		String kept = body(get("/api/v1/rule-draft").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<List<Object>>read(kept, "$.draft.changes")).hasSize(4);

		// 검토와 승인, 배포: 쓴 사람이 아닌 사람이 정의의 변경까지 든 지문으로 승인한다.
		String hash = JsonPath.read(body(call("/api/v1/rule-draft-submissions", Map.of("packId", packId)), AUTHOR), "$.draft.contentHash");
		body(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE", "contentHash", hash)), REVIEWER);
		send(call("/api/v1/rule-draft-deployments", Map.of("packId", packId)), REVIEWER).andExpect(status().isOk());

		String definition = body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<List<String>>read(definition, "$.attributes[?(@.name == '지어낸메모')].label")).containsExactly("지어낸 메모");
		assertThat(JsonPath.<List<String>>read(definition, "$.attributes[?(@.name == '지어낸메모')].entityType")).containsExactly("운영지침");
		assertThat(JsonPath.<List<String>>read(definition, "$.attributes[?(@.name == '점검주기일')].label")).containsExactly("점검의 주기 (일)");
		assertThat(JsonPath.<List<Boolean>>read(definition, "$.attributes[?(@.name == '점검주기일')].sensitive")).containsExactly(true);
		assertThat(JsonPath.<List<String>>read(definition, "$.entityTypes[?(@.name == '운영지침')].label")).containsExactly("운영 지침서");
		assertThat(JsonPath.<List<String>>read(definition, "$.relationTypes[?(@.name == '" + relation + "')].label"))
			.containsExactly("고친 관계의 이름표");
		// 적재 이력에 바뀐 것이 남는다. 작업 사본은 없어졌다.
		String loads = body(get("/api/v1/pack-loads").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<String>read(loads, "$.loads[0].loadedBy")).isEqualTo("rw-author");
		assertThat(JsonPath.<String>read(loads, "$.loads[0].approvedBy")).isEqualTo("rw-reviewer");
		send(get("/api/v1/rule-draft").param("packId", packId), AUTHOR).andExpect(jsonPath("$.draft").doesNotExist());
		// 더한 속성에 값을 하나씩 등록해 넣을 수 있다.
		this.mvc
			.perform(post("/api/v1/entities").with(user("rw-loader").roles(TestRoles.ADMIN_NAMES)).with(csrf())
				.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
				.content("{ \"packId\": \"" + packId + "\", \"entityType\": \"운영지침\", \"key\": \"G-95\", \"effectiveDate\": \"2026-05-01\","
						+ " \"values\": { \"지침제목\": \"지어낸 지침\", \"지어낸메모\": \"화면에서 더한 속성의 값\" } }"))
			.andExpect(status().is2xxSuccessful());
	}

	@Test
	@SuppressWarnings("unchecked")
	void 더한_속성을_같은_작업_사본의_규칙이_쓰고_가림을_켜고_끈_것은_기록에_적히며_되돌리면_고치지_않은_것이_된다() throws Exception {
		String packId = "rw-ontology-rule";
		load(packId);
		String before = body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR);
		String created = body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		String untouched = JsonPath.read(created, "$.draft.contentHash");

		// 속성을 더하고, 그 속성으로 조건을 건 규칙을 같은 작업 사본에 넣는다 (규칙 0003 의 조건의 속성을 새 속성으로 바꾼다).
		body(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "name", "지어낸수", "label", "지어낸 수", "entityType", "운영지침",
				"valueFormat", "INTEGER")), AUTHOR);
		Map<String, Object> rule = new LinkedHashMap<>(
				JsonPath.<List<Map<String, Object>>>read(before, "$.rules[?(@.ruleNo == '0003')]").get(0));
		List<Map<String, Object>> conditions = new java.util.ArrayList<>();
		for (Map<String, Object> condition : (List<Map<String, Object>>) rule.get("conditions")) {
			Map<String, Object> copy = new LinkedHashMap<>(condition);
			if ("점검주기일".equals(copy.get("attributeName"))) {
				copy.put("attributeName", "지어낸수");
			}
			conditions.add(copy);
		}
		rule.put("conditions", conditions);
		String withRule = body(call("/api/v1/rule-draft-rules", Map.of("packId", packId, "rule", rule)), AUTHOR);
		assertThat(JsonPath.<List<String>>read(withRule, "$.draft.rules[?(@.rule.ruleNo == '0003')].state")).containsExactly("CHANGED");
		assertThat(JsonPath.<List<String>>read(withRule, "$.draft.rules[?(@.rule.ruleNo == '0003')].rule.conditions[*].attributeName"))
			.contains("지어낸수");

		// 가림을 켠다: 기록의 이름표에 켰다고 적힌다. 가릴 속성의 표시를 빼고 이름표만 고치면 가림은 그대로다.
		String on = body(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "name", "지어낸수", "label", "지어낸 수",
				"entityType", "운영지침", "valueFormat", "INTEGER", "sensitive", true)), AUTHOR);
		assertThat(JsonPath.<List<String>>read(on, "$.draft.changes[*].label")).last().isEqualTo("지어낸 수 (가릴 속성: 켬)");
		String relabeled = body(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "name", "지어낸수", "label", "지어낸 수 (고침)",
				"entityType", "운영지침", "valueFormat", "INTEGER")), AUTHOR);
		assertThat(JsonPath.<List<Boolean>>read(relabeled, "$.draft.ontology.attributes[?(@.name == '지어낸수')].sensitive")).containsExactly(true);
		assertThat(JsonPath.<List<String>>read(relabeled, "$.draft.changes[*].label")).last().isEqualTo("지어낸 수 (고침)");
		String off = body(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "name", "지어낸수", "label", "지어낸 수 (고침)",
				"entityType", "운영지침", "valueFormat", "INTEGER", "sensitive", false)), AUTHOR);
		assertThat(JsonPath.<List<String>>read(off, "$.draft.changes[*].label")).last().isEqualTo("지어낸 수 (고침) (가릴 속성: 끔)");

		// 받지 않는 이름: 주소에 쓸 수 없는 글자, 이미 유형의 이름인 것.
		for (String bad : List.of("빈칸 든 이름", "꺾쇠<든>이름", " 앞에빈칸", "퍼센트%zz든이름")) {
			send(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "name", bad, "label", "이름표", "entityType", "운영지침",
					"valueFormat", "STRING")), AUTHOR).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code", is("INVALID_DEFINITION_EDIT")))
				.andExpect(jsonPath("$.field", is("name")));
		}
		send(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "name", "의료사업", "label", "이름표", "entityType", "운영지침",
				"valueFormat", "STRING")), AUTHOR).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.detail", org.hamcrest.Matchers.containsString("이미 개체 유형이나 관계 유형의 이름")));

		// 배포하면 새 속성과 그 속성을 쓰는 규칙이 함께 들어간다.
		String hash = JsonPath.read(body(call("/api/v1/rule-draft-submissions", Map.of("packId", packId)), AUTHOR), "$.draft.contentHash");
		body(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE", "contentHash", hash)), REVIEWER);
		send(call("/api/v1/rule-draft-deployments", Map.of("packId", packId)), REVIEWER).andExpect(status().isOk());
		String after = body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<List<String>>read(after, "$.attributes[*].name")).contains("지어낸수");
		assertThat(JsonPath.<List<String>>read(after, "$.rules[?(@.ruleNo == '0003')].conditions[*].attributeName")).contains("지어낸수");

		// 이름표를 고쳤다가 되돌리면 정의를 고치지 않은 작업 사본이 된다 (지문도 처음과 같다).
		String again = body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		String fresh = JsonPath.read(again, "$.draft.contentHash");
		assertThat(fresh).isNotEqualTo(untouched);
		String label = JsonPath.<List<String>>read(again, "$.draft.ontology.entityTypes[?(@.name == '운영지침')].label").get(0);
		String changed = body(call("/api/v1/rule-draft-labels", Map.of("packId", packId, "kind", "ENTITY_TYPE", "name", "운영지침", "label", "잠깐 고침")),
				AUTHOR);
		assertThat(JsonPath.<Boolean>read(changed, "$.draft.ontology.changed")).isTrue();
		String reverted = body(call("/api/v1/rule-draft-labels", Map.of("packId", packId, "kind", "ENTITY_TYPE", "name", "운영지침", "label", label)),
				AUTHOR);
		assertThat(JsonPath.<Boolean>read(reverted, "$.draft.ontology.changed")).isFalse();
		assertThat(JsonPath.<String>read(reverted, "$.draft.contentHash")).isEqualTo(fresh);
		send(call("/api/v1/rule-draft-submissions", Map.of("packId", packId)), AUTHOR).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_NOTHING_CHANGED")));
	}

	// ── 정의 고치기의 두 번째 검토 (카드 B-50, D2 AD-587. 승인의 문은 B-49, AD-586) ──────────

	@Test
	void 더하기는_있는_이름을_거부하고_더한_속성은_고치고_지우며_가림을_끄는_작업_사본은_가린_값_보기가_있어야_승인한다() throws Exception {
		String packId = "rw-ontology-intent";
		String flag = "    rdfs:label \"점검 주기 (일)\" ;";
		// 적재된 Pack 에 가릴 속성이 하나 있다.
		PackCopies.load(this.dataSource, this.temp, packId, text -> text.replace(flag, flag + "\n    tabnit:sensitive true ;"));
		String created = body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		String untouched = JsonPath.read(created, "$.draft.contentHash");

		// 더하기에 있는 속성의 이름을 적으면 거부한다: 이름표도 가림도 바뀌지 않는다.
		send(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "intent", "ADD", "name", "점검주기일", "label", "덮어쓴 이름표",
				"entityType", "운영지침", "valueFormat", "INTEGER", "sensitive", false)), AUTHOR).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_DEFINITION_EDIT")))
			.andExpect(jsonPath("$.detail", org.hamcrest.Matchers.containsString("이미 있습니다")));
		String same = body(get("/api/v1/rule-draft").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<String>read(same, "$.draft.contentHash")).isEqualTo(untouched);
		assertThat(JsonPath.<List<Boolean>>read(same, "$.draft.ontology.attributes[?(@.name == '점검주기일')].sensitive")).containsExactly(true);
		// 고치기에 없는 이름, 틀린 뜻.
		send(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "intent", "UPDATE", "name", "없는속성", "label", "이름표",
				"entityType", "운영지침", "valueFormat", "STRING")), AUTHOR).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_DEFINITION_EDIT")));
		send(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "intent", "REPLACE", "name", "새속성", "label", "이름표",
				"entityType", "운영지침", "valueFormat", "STRING")), AUTHOR).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field", is("intent")));

		// 이 작업 사본에서 더한 속성은 형식을 바꾸고 지운다. 지우면 고치지 않은 작업 사본이다.
		body(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "intent", "ADD", "name", "지어낸글", "label", "지어낸 글",
				"entityType", "운영지침", "valueFormat", "STRING")), AUTHOR);
		String retyped = body(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "intent", "UPDATE", "name", "지어낸글", "label",
				"지어낸 글", "entityType", "운영지침", "valueFormat", "INTEGER")), AUTHOR);
		assertThat(JsonPath.<List<String>>read(retyped, "$.draft.ontology.attributes[?(@.name == '지어낸글')].valueFormat"))
			.containsExactly("INTEGER");
		assertThat(JsonPath.<List<String>>read(retyped, "$.draft.ontology.attributes[?(@.name == '지어낸글')].state")).containsExactly("ADDED");
		String removed = body(call("/api/v1/rule-draft-attribute-removals", Map.of("packId", packId, "name", "지어낸글")), AUTHOR);
		assertThat(JsonPath.<List<String>>read(removed, "$.draft.ontology.attributes[*].name")).doesNotContain("지어낸글");
		assertThat(JsonPath.<List<String>>read(removed, "$.draft.changes[*].kind")).last().isEqualTo("ATTRIBUTE_REMOVED");
		assertThat(JsonPath.<Boolean>read(removed, "$.draft.ontology.changed")).isFalse();
		assertThat(JsonPath.<String>read(removed, "$.draft.contentHash")).isEqualTo(untouched);
		// 적재된 속성은 형식을 바꾸지도 지우지도 못한다. 없는 속성도 지우지 못한다.
		send(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "intent", "UPDATE", "name", "점검주기일", "label", "점검 주기 (일)",
				"entityType", "운영지침", "valueFormat", "STRING")), AUTHOR).andExpect(status().isBadRequest());
		send(call("/api/v1/rule-draft-attribute-removals", Map.of("packId", packId, "name", "점검주기일")), AUTHOR)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.detail", org.hamcrest.Matchers.containsString("적재된 속성")));
		send(call("/api/v1/rule-draft-attribute-removals", Map.of("packId", packId, "name", "없는속성")), AUTHOR)
			.andExpect(status().isBadRequest());

		// 적재된 가릴 속성의 가림을 끈다: 답이 그 변화를 따로 준다.
		String off = body(call("/api/v1/rule-draft-attributes", Map.of("packId", packId, "intent", "UPDATE", "name", "점검주기일", "label",
				"점검 주기 (일)", "entityType", "운영지침", "valueFormat", "INTEGER", "sensitive", false)), AUTHOR);
		assertThat(JsonPath.<List<String>>read(off, "$.draft.ontology.attributes[?(@.name == '점검주기일')].sensitiveChange"))
			.containsExactly("OFF");
		assertThat(JsonPath.<List<String>>read(off, "$.draft.ontology.attributes[?(@.sensitiveChange == 'OFF')].name")).containsExactly("점검주기일");
		String hash = JsonPath.read(body(call("/api/v1/rule-draft-submissions", Map.of("packId", packId)), AUTHOR), "$.draft.contentHash");
		// 가린 값 보기가 없는 사람은 승인하지 못한다. 반려는 한다 (값이 드러나지 않는다).
		RequestPostProcessor narrow = user("rw-narrow").authorities(
				new org.springframework.security.core.authority.SimpleGrantedAuthority("PERMISSION_READ"),
				new org.springframework.security.core.authority.SimpleGrantedAuthority("PERMISSION_PACK_MANAGE"));
		send(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE", "contentHash", hash)), narrow)
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code", is("SENSITIVE_READ_REQUIRED")))
			.andExpect(jsonPath("$.detail", org.hamcrest.Matchers.containsString("점검주기일")));
		// 가린 값 보기가 있는 다른 사람이 승인해 배포하면 가림이 풀린다.
		send(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE", "contentHash", hash)), REVIEWER)
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.draft.status", is("APPROVED")));
		send(call("/api/v1/rule-draft-deployments", Map.of("packId", packId)), REVIEWER).andExpect(status().isOk());
		assertThat(JsonPath.<List<Boolean>>read(body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR),
				"$.attributes[?(@.name == '점검주기일')].sensitive")).containsExactly(false);
	}

	@Test
	void 결정표를_격자로_넣으면_행이_규칙으로_풀리고_배포하면_Pack_의_정의에_표가_있다() throws Exception {
		String packId = "rw-tables";
		load(packId);
		String before = body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<List<Object>>read(before, "$.decisionTables")).isEmpty();
		// 0002 는 영향 대상 (협력기관)의 분담률 >= 0.5 를 보는 규칙이다: 그 규칙을 첫 행으로, 값만 다른 새 행을 더한다.
		Map<String, Object> second = JsonPath.read(before, "$.rules[1]");
		Map<String, Object> cell = JsonPath.read(before, "$.rules[1].conditions[0]");
		body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		Map<String, Object> table = new LinkedHashMap<>();
		table.put("tableNo", "T01");
		table.put("label", "분담률의 표");
		table.put("uniqueRows", true);
		table.put("appliesTo", second.get("appliesTo"));
		table.put("targetType", second.get("targetType"));
		Map<String, Object> column = new LinkedHashMap<>();
		column.put("subject", cell.get("subject"));
		column.put("linkedBy", null);
		column.put("attributeName", cell.get("attributeName"));
		column.put("operator", cell.get("operator"));
		table.put("columns", List.of(column));
		table.put("rows", List.of(
				Map.of("ruleNo", second.get("ruleNo"), "label", second.get("label"), "priority", second.get("priority"), "enabled", true,
						"cells", List.of(cell.get("values")), "actionText", second.get("actionText"), "dueInDays", second.get("dueInDays")),
				Map.of("ruleNo", "9001", "label", "새 행", "priority", 2, "enabled", true, "cells", List.of(List.of("0.9")),
						"actionText", "더 높은 분담률의 기관에 알린다", "dueInDays", 3)));

		String saved = body(call("/api/v1/rule-draft-tables", Map.of("packId", packId, "table", table)), AUTHOR);

		// 격자 그대로 돌아온다. 있던 규칙은 표에 없는 것 (걸리는 변동 따위)이 그대로라 "같음"이고, 새 행은 "더함"이다.
		assertThat(JsonPath.<Object>read(saved, "$.draft.decisionTables[0].rows[*].ruleNo").toString())
			.isEqualTo("[\"" + second.get("ruleNo") + "\",\"9001\"]");
		assertThat(JsonPath.<List<String>>read(saved, "$.draft.decisionTables[0].rows[1].cells[0]")).containsExactly("0.9");
		assertThat(JsonPath.<List<String>>read(saved, "$.draft.rules[?(@.rule.ruleNo == '" + second.get("ruleNo") + "')].state"))
			.containsExactly("SAME");
		assertThat(JsonPath.<List<String>>read(saved, "$.draft.rules[?(@.rule.ruleNo == '9001')].state")).containsExactly("ADDED");
		assertThat(JsonPath.<List<String>>read(saved, "$.draft.changes[*].kind")).containsExactly("TABLE_SAVED");
		// 행인 규칙은 규칙을 지우는 호출로 지우지 못한다. 열로 적을 수 없는 조건이 든 규칙 (첫 규칙: 유형을 보는 조건)의 번호를
		// 행으로 넣으면 조건을 잃게 되므로 거부한다.
		send(call("/api/v1/rule-draft-rule-removals", Map.of("packId", packId, "ruleNo", "9001")), AUTHOR)
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_IN_DECISION_TABLE")));
		Map<String, Object> taking = new LinkedHashMap<>(table);
		taking.put("rows", List.of(Map.of("ruleNo", JsonPath.<String>read(before, "$.rules[0].ruleNo"), "label", "가", "priority", 2,
				"enabled", true, "cells", List.of(List.of("0.9")), "actionText", "x", "dueInDays", 3)));
		send(call("/api/v1/rule-draft-tables", Map.of("packId", packId, "table", taking)), AUTHOR).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_RULE")));
		// 칸의 수가 열의 수와 다르면 400, 표에 맞지 않으면 (조건이 같은 두 행) 422.
		Map<String, Object> ragged = new LinkedHashMap<>(table);
		ragged.put("rows", List.of(Map.of("ruleNo", "9001", "label", "새 행", "priority", 2, "enabled", true, "cells", List.of(),
				"actionText", "x", "dueInDays", 3)));
		send(call("/api/v1/rule-draft-tables", Map.of("packId", packId, "table", ragged)), AUTHOR).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_RULE")));
		Map<String, Object> twin = new LinkedHashMap<>(table);
		twin.put("rows", List.of(
				Map.of("ruleNo", "9001", "label", "가", "priority", 2, "enabled", true, "cells", List.of(List.of("0.9")), "actionText", "x",
						"dueInDays", 3),
				Map.of("ruleNo", "9002", "label", "나", "priority", 2, "enabled", true, "cells", List.of(List.of("0.9")), "actionText", "y",
						"dueInDays", 3)));
		send(call("/api/v1/rule-draft-tables", Map.of("packId", packId, "table", twin)), AUTHOR)
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code", is("PACK_INVALID")));

		String hash = JsonPath.read(body(call("/api/v1/rule-draft-submissions", Map.of("packId", packId)), AUTHOR),
				"$.draft.contentHash");
		send(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE", "contentHash", hash)), REVIEWER)
			.andExpect(status().isOk());
		send(call("/api/v1/rule-draft-deployments", Map.of("packId", packId)), REVIEWER).andExpect(status().isOk());
		String after = body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<Object>read(after, "$.decisionTables").toString())
			.isEqualTo(JsonPath.<Object>read(saved, "$.draft.decisionTables").toString());
		// 적재 이력의 바뀐 것에 결정표가 있다.
		String changes = body(get("/api/v1/pack-load-changes").param("packId", packId).param("seq", "2"), AUTHOR);
		assertThat(JsonPath.<List<String>>read(changes, "$.changes[*].kind")).contains("DECISION_TABLE", "RULE");
		// 다음 작업 사본에서 표를 지우면 행의 규칙도 없어진다.
		body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		String removed = body(call("/api/v1/rule-draft-table-removals", Map.of("packId", packId, "tableNo", "T01")), AUTHOR);
		assertThat(JsonPath.<List<Object>>read(removed, "$.draft.decisionTables")).isEmpty();
		assertThat(JsonPath.<List<String>>read(removed, "$.draft.removedRules[*].ruleNo")).contains("9001");
		send(call("/api/v1/rule-draft-table-removals", Map.of("packId", packId, "tableNo", "T01")), AUTHOR)
			.andExpect(status().isNotFound());
	}

	@Test
	void 섀도로_걸면_새_변동을_적재된_규칙으로_처리하고_작업_사본의_규칙으로는_평가만_해_차이를_적는다() throws Exception {
		String packId = "rw-shadow";
		// 첫 판들만 올려 둔다: 섀도를 건 뒤에 올리는 판의 변동이 섀도 평가의 대상이다.
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		for (String[] edition : EDITIONS) {
			if (edition[2].equals("2026-01-01")) {
				upload(pack, packId, edition);
			}
		}
		String before = body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR);
		// 작업 사본: 규칙을 모두 끈다. 섀도의 규칙으로는 조치가 하나도 생기지 않는다.
		body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		for (Map<String, Object> rule : JsonPath.<List<Map<String, Object>>>read(before, "$.rules")) {
			Map<String, Object> off = new LinkedHashMap<>(rule);
			off.put("enabled", false);
			body(call("/api/v1/rule-draft-rules", Map.of("packId", packId, "rule", off)), AUTHOR);
		}
		// 승인 전에는 걸지 못한다.
		send(call("/api/v1/rule-draft-shadows", Map.of("packId", packId)), REVIEWER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_NOT_APPROVED")));
		String hash = JsonPath.read(body(call("/api/v1/rule-draft-submissions", Map.of("packId", packId)), AUTHOR),
				"$.draft.contentHash");
		body(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE", "contentHash", hash)), REVIEWER);
		send(call("/api/v1/rule-draft-shadows", Map.of("packId", packId)), REVIEWER).andExpect(status().isOk())
			.andExpect(jsonPath("$.draft.status", is("SHADOW")));
		// 섀도인 동안에는 고치지 못한다. 아직 처리한 변동이 없어 평가도 없다.
		send(call("/api/v1/rule-draft-rule-removals", Map.of("packId", packId, "ruleNo", "0001")), AUTHOR)
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_NOT_EDITABLE")));
		assertThat(JsonPath.<Integer>read(body(get("/api/v1/rule-draft-shadow-evaluations").param("packId", packId), AUTHOR),
				"$.total")).isZero();

		// 새 판을 올린다: 적재된 규칙이 조치를 만든다 (섀도는 조치를 만들지 않는다).
		for (String[] edition : EDITIONS) {
			if (edition[2].equals("2026-03-01")) {
				upload(pack, packId, edition);
			}
		}
		String actions = body(get("/api/v1/actions").param("packId", packId), AUTHOR);
		int created = JsonPath.<Integer>read(actions, "$.total");
		assertThat(created).isPositive();
		String evaluations = body(get("/api/v1/rule-draft-shadow-evaluations").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<Integer>read(evaluations, "$.total")).isPositive();
		assertThat(JsonPath.<List<String>>read(evaluations, "$.evaluations[*].outcome")).containsOnly("EVALUATED");
		assertThat(JsonPath.<List<Integer>>read(evaluations, "$.evaluations[*].shadowCount")).containsOnly(0);
		// 섀도의 규칙으로는 생기지 않는 조치만 차이로 남는다. 그 수는 섀도인 동안 실제로 만든 조치의 수와 같다.
		List<String> kinds = JsonPath.read(evaluations, "$.evaluations[*].differences[*].kind");
		assertThat(kinds).isNotEmpty().containsOnly("REMOVED");
		int actual = JsonPath.<List<Integer>>read(evaluations, "$.evaluations[*].actualCount").stream().mapToInt(Integer::intValue).sum();
		assertThat(kinds).hasSize(actual);
		// 두 번 물어도 같다.
		assertThat(body(get("/api/v1/rule-draft-shadow-evaluations").param("packId", packId), AUTHOR)).isEqualTo(evaluations);

		// 거두면 승인된 상태로 돌아가고 기록이 지워진다. 다시 걸어 그 상태에서 배포한다 (정식 전환).
		send(call("/api/v1/rule-draft-shadow-stops", Map.of("packId", packId)), AUTHOR).andExpect(status().isOk())
			.andExpect(jsonPath("$.draft.status", is("APPROVED")));
		assertThat(JsonPath.<Integer>read(body(get("/api/v1/rule-draft-shadow-evaluations").param("packId", packId), AUTHOR),
				"$.total")).isZero();
		send(call("/api/v1/rule-draft-shadow-stops", Map.of("packId", packId)), AUTHOR).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_NOT_SHADOW")));
		body(call("/api/v1/rule-draft-shadows", Map.of("packId", packId)), REVIEWER);
		send(call("/api/v1/rule-draft-deployments", Map.of("packId", packId)), REVIEWER).andExpect(status().isOk());
		assertThat(JsonPath.<List<Boolean>>read(body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR),
				"$.rules[*].enabled")).containsOnly(false);
		// 이미 만들어진 조치는 그대로다.
		assertThat(JsonPath.<Integer>read(body(get("/api/v1/actions").param("packId", packId), AUTHOR), "$.total")).isEqualTo(created);
	}

	@Test
	void 섀도의_규칙으로만_달라지는_조치는_생김과_없어짐으로_적히고_Pack_이_다시_적재되면_평가를_멈추며_버리면_기록이_없다()
			throws Exception {
		String packId = "rw-shadow-stale";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		for (String[] edition : EDITIONS) {
			if (edition[2].equals("2026-01-01")) {
				upload(pack, packId, edition);
			}
		}
		String before = body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR);
		// 작업 사본: 규칙마다 기한을 하루씩 늘린다. 같은 규칙이 같은 대상에 만드는 조치가 기한만 달라진다.
		body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		for (Map<String, Object> rule : JsonPath.<List<Map<String, Object>>>read(before, "$.rules")) {
			Map<String, Object> later = new LinkedHashMap<>(rule);
			later.put("dueInDays", (Integer) rule.get("dueInDays") + 1);
			body(call("/api/v1/rule-draft-rules", Map.of("packId", packId, "rule", later)), AUTHOR);
		}
		String hash = JsonPath.read(body(call("/api/v1/rule-draft-submissions", Map.of("packId", packId)), AUTHOR),
				"$.draft.contentHash");
		body(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE", "contentHash", hash)), REVIEWER);
		body(call("/api/v1/rule-draft-shadows", Map.of("packId", packId)), REVIEWER);

		upload(pack, packId, EDITIONS[4]);

		String evaluations = body(get("/api/v1/rule-draft-shadow-evaluations").param("packId", packId), AUTHOR);
		int total = JsonPath.<Integer>read(evaluations, "$.total");
		assertThat(total).isPositive();
		// 조치의 수는 같고, 달라진 조치마다 없어짐 하나와 생김 하나다.
		List<String> kinds = JsonPath.read(evaluations, "$.evaluations[*].differences[*].kind");
		assertThat(kinds).isNotEmpty();
		assertThat(kinds.stream().filter("ADDED"::equals).count()).isEqualTo(kinds.stream().filter("REMOVED"::equals).count());
		assertThat(JsonPath.<List<Integer>>read(evaluations, "$.evaluations[*].actualCount"))
			.isEqualTo(JsonPath.<List<Integer>>read(evaluations, "$.evaluations[*].shadowCount"));

		// Pack 이 폴더로 다시 적재됐다 (버전이 올랐다): 낡은 섀도는 그 뒤의 변동을 평가하지 않는다. 변동의 처리는 그대로 된다.
		Path packFile = pack.resolve("pack.ttl");
		String text = Files.readString(packFile, StandardCharsets.UTF_8);
		java.util.regex.Matcher version = java.util.regex.Pattern.compile("tabnit:packVersion \"([^\"]+)\"").matcher(text);
		assertThat(version.find()).isTrue();
		Files.writeString(packFile, text.replace(version.group(0), "tabnit:packVersion \"99.0.0\"")
			.replace("tabnit:defaultMaxDepth 3", "tabnit:defaultMaxDepth 4"), StandardCharsets.UTF_8);
		new com.altumlab.tabnit.pack.PackLoader(this.dataSource).load(pack, java.time.Instant.parse("2026-03-02T00:00:00Z"), null,
				"rw-loader");
		upload(pack, packId, EDITIONS[5]);
		// 낡은 섀도는 평가하지 않고, 그동안 처리한 변동마다 그 까닭을 실패의 줄로 남긴다 (D2 AD-571). 앞의 줄은 그대로다.
		String stale = body(get("/api/v1/rule-draft-shadow-evaluations").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<Integer>read(stale, "$.total")).isGreaterThan(total);
		assertThat(JsonPath.<List<String>>read(stale, "$.evaluations[?(@.outcome == 'FAILED')].failureCode"))
			.hasSize(JsonPath.<Integer>read(stale, "$.total") - total)
			.containsOnly("SHADOW_STALE");
		assertThat(JsonPath.<List<String>>read(stale, "$.evaluations[?(@.outcome == 'EVALUATED')].changeEventId")).hasSize(total);
		assertThat(JsonPath.<List<Object>>read(body(get("/api/v1/unprocessed-changes").param("packId", packId), AUTHOR),
				"$.changes")).isEmpty();

		// 낡은 섀도를 거둔다: 거둬지고 기록이 지워진다. 답은 낡았다는 것이다 (카드 B-48, D2 AD-584).
		send(call("/api/v1/rule-draft-shadow-stops", Map.of("packId", packId)), AUTHOR).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_PACK_CHANGED")));
		org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(this.dataSource);
		assertThat(jdbc.queryForObject("select status from rule_draft where pack_id = ?", String.class, packId)).isEqualTo("APPROVED");
		assertThat(jdbc.queryForObject("select count(*) from shadow_evaluation where pack_id = ?", Integer.class, packId)).isZero();
		// 낡은 작업 사본은 다시 걸지도 배포하지도 못한다.
		send(call("/api/v1/rule-draft-shadows", Map.of("packId", packId)), REVIEWER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_PACK_CHANGED")));
		send(call("/api/v1/rule-draft-deployments", Map.of("packId", packId)), REVIEWER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_PACK_CHANGED")));

		// 버리면 섀도의 기록이 없다.
		send(call("/api/v1/rule-draft-discards", Map.of("packId", packId)), AUTHOR).andExpect(status().isOk());
		assertThat(JsonPath.<Integer>read(body(get("/api/v1/rule-draft-shadow-evaluations").param("packId", packId), AUTHOR),
				"$.total")).isZero();
	}

	// ── 낡은 작업 사본 (카드 B-48) ─────────────────────────────────────────────

	@Test
	void 작업_사본을_만든_뒤에_Pack_이_다시_적재되면_열거나_고칠_때_그렇다고_알리고_버릴_수_있다() throws Exception {
		String packId = "rw-stale-draft";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		// 정의를 고친 작업 사본: 낡은 온톨로지의 글을 담고 있다.
		body(call("/api/v1/rule-draft-labels", Map.of("packId", packId, "kind", "ENTITY_TYPE", "name", "운영지침", "label", "고친 이름표")),
				AUTHOR);

		// 폴더로 다시 적재한다: 속성 하나를 더하고 버전을 올린다. 낡은 온톨로지의 글에는 그 속성이 없다.
		Path ontology = pack.resolve("ontology.ttl");
		Files.writeString(ontology, Files.readString(ontology, StandardCharsets.UTF_8)
				+ "\nex:폴더로더한속성 a owl:DatatypeProperty ; rdfs:label \"폴더로 더한 속성\" ; rdfs:domain ex:운영지침 ; rdfs:range xsd:string .\n",
				StandardCharsets.UTF_8);
		Path packFile = pack.resolve("pack.ttl");
		String text = Files.readString(packFile, StandardCharsets.UTF_8);
		java.util.regex.Matcher version = java.util.regex.Pattern.compile("tabnit:packVersion \"([^\"]+)\"").matcher(text);
		assertThat(version.find()).isTrue();
		Files.writeString(packFile, text.replace(version.group(0), "tabnit:packVersion \"99.0.0\""), StandardCharsets.UTF_8);
		new com.altumlab.tabnit.pack.PackLoader(this.dataSource).load(pack, java.time.Instant.parse("2026-03-02T00:00:00Z"), null,
				"rw-loader");

		// 열 때, 고칠 때, 검토를 청할 때, 사전 점검을 볼 때 모두 같은 까닭이다.
		send(call("/api/v1/rule-draft-checks", Map.of("packId", packId)), AUTHOR).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_PACK_CHANGED")));
		send(get("/api/v1/rule-draft").param("packId", packId), AUTHOR).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_PACK_CHANGED")))
			.andExpect(jsonPath("$.detail", org.hamcrest.Matchers.containsString("99.0.0")));
		send(call("/api/v1/rule-draft-labels", Map.of("packId", packId, "kind", "ENTITY_TYPE", "name", "운영지침", "label", "또 고침")), AUTHOR)
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_PACK_CHANGED")));
		send(call("/api/v1/rule-draft-submissions", Map.of("packId", packId)), AUTHOR).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_PACK_CHANGED")));
		// 버리면 새로 만들 수 있고, 새 작업 사본은 지금의 정의에서 시작한다.
		send(call("/api/v1/rule-draft-discards", Map.of("packId", packId)), AUTHOR).andExpect(status().isOk());
		String fresh = body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		assertThat(JsonPath.<List<String>>read(fresh, "$.draft.ontology.attributes[*].name")).contains("폴더로더한속성");
		assertThat(JsonPath.<String>read(fresh, "$.draft.baseVersion")).isEqualTo("99.0.0");
	}

	// ── 섀도의 남은 경우 (카드 B-48, D8 10절 "섀도 평가", D2 AD-569, AD-571) ──────────

	/** 승인을 받아 섀도로 건 작업 사본을 만든다. 첫 판들은 올려 둔다. 규칙을 고치는 법을 받는다. */
	private Path shadowed(String packId, java.util.function.UnaryOperator<Map<String, Object>> change) throws Exception {
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		for (String[] edition : EDITIONS) {
			if (edition[2].equals("2026-01-01")) {
				upload(pack, packId, edition);
			}
		}
		String before = body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR);
		body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		for (Map<String, Object> rule : JsonPath.<List<Map<String, Object>>>read(before, "$.rules")) {
			body(call("/api/v1/rule-draft-rules", Map.of("packId", packId, "rule", change.apply(new LinkedHashMap<>(rule)))), AUTHOR);
		}
		String hash = JsonPath.read(body(call("/api/v1/rule-draft-submissions", Map.of("packId", packId)), AUTHOR), "$.draft.contentHash");
		body(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE", "contentHash", hash)), REVIEWER);
		body(call("/api/v1/rule-draft-shadows", Map.of("packId", packId)), REVIEWER);
		return pack;
	}

	@Test
	void 섀도의_규칙이_평가에_실패해도_변동은_적재된_규칙으로_처리되고_실패가_변동마다_적힌다() throws Exception {
		String packId = "rw-shadow-rule-fails";
		// 섀도의 규칙: 기한을 날짜로 담을 수 없게 한다. 그 규칙에 걸리는 변동의 섀도 평가가 실패한다.
		Path pack = shadowed(packId, rule -> {
			rule.put("dueInDays", Integer.MAX_VALUE);
			return rule;
		});

		upload(pack, packId, EDITIONS[4]);

		// 변동은 적재된 규칙으로 끝까지 처리됐다: 조치가 생겼고 처리되지 않은 변동이 없다.
		assertThat(JsonPath.<Integer>read(body(get("/api/v1/actions").param("packId", packId), AUTHOR), "$.total")).isPositive();
		assertThat(JsonPath.<List<Object>>read(body(get("/api/v1/unprocessed-changes").param("packId", packId), AUTHOR), "$.changes"))
			.isEmpty();
		// 섀도의 평가는 변동마다 적혔고, 규칙에 걸린 변동의 것은 실패다 (조치가 생긴 변동이 있으므로 하나 이상이다).
		String evaluations = body(get("/api/v1/rule-draft-shadow-evaluations").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<Integer>read(evaluations, "$.total")).isPositive();
		List<String> failed = JsonPath.read(evaluations, "$.evaluations[?(@.outcome == 'FAILED')].failureCode");
		assertThat(failed).isNotEmpty().containsOnly("RULE_FAILED");
		// 실패한 평가는 차이를 적지 않는다 (견줄 섀도의 조치가 없다). 실제의 조치의 수는 적힌다.
		assertThat(JsonPath.<List<Object>>read(evaluations, "$.evaluations[?(@.outcome == 'FAILED')].differences[*]")).isEmpty();
		assertThat(JsonPath.<List<Integer>>read(evaluations, "$.evaluations[*].actualCount").stream().mapToInt(Integer::intValue).sum())
			.isEqualTo(JsonPath.<Integer>read(body(get("/api/v1/actions").param("packId", packId), AUTHOR), "$.total"));
		// 섀도에서 배포하려 하면 사전 점검이 막는다 (그 규칙으로는 저장된 변동이 실패한다): 적재된 규칙은 그대로다.
		send(call("/api/v1/rule-draft-deployments", Map.of("packId", packId)), REVIEWER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_CHECK_FAILED")));
		assertThat(JsonPath.<List<Integer>>read(body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR), "$.rules[*].dueInDays"))
			.doesNotContain(Integer.MAX_VALUE);
	}

	@Test
	void 섀도로_건_작업_사본을_읽지_못해도_변동은_처리되고_까닭이_적히며_섀도를_거둘_수_있다() throws Exception {
		String packId = "rw-shadow-unreadable";
		Path pack = shadowed(packId, rule -> {
			rule.put("dueInDays", (Integer) rule.get("dueInDays") + 1);
			return rule;
		});
		// 저장소의 작업 사본의 규칙의 글이 깨졌다 (읽히지 않는 Turtle).
		new org.springframework.jdbc.core.JdbcTemplate(this.dataSource)
			.update("update rule_draft set rules_text = ? where pack_id = ?", "이것은 규칙 파일이 아니다 <<<", packId);

		upload(pack, packId, EDITIONS[4]);

		// 변동의 처리는 그대로 됐다.
		assertThat(JsonPath.<Integer>read(body(get("/api/v1/actions").param("packId", packId), AUTHOR), "$.total")).isPositive();
		assertThat(JsonPath.<List<Object>>read(body(get("/api/v1/unprocessed-changes").param("packId", packId), AUTHOR), "$.changes"))
			.isEmpty();
		// 평가하지 못한 까닭이 변동마다 적혔다.
		String evaluations = body(get("/api/v1/rule-draft-shadow-evaluations").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<Integer>read(evaluations, "$.total")).isPositive();
		assertThat(JsonPath.<List<String>>read(evaluations, "$.evaluations[*].outcome")).containsOnly("FAILED");
		assertThat(JsonPath.<List<String>>read(evaluations, "$.evaluations[*].failureCode")).containsOnly("SHADOW_UNREADABLE");
		// 읽지 못하는 작업 사본의 섀도도 거둘 수 있다: 기록이 지워지고 그 뒤의 변동은 평가하지 않는다.
		// 거둔 답에 넣을 작업 사본은 읽히지 않는다: 고치다 틀린 것과 가려 알린다. 거둔 것은 그대로다.
		send(call("/api/v1/rule-draft-shadow-stops", Map.of("packId", packId)), AUTHOR).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_UNREADABLE")))
			.andExpect(jsonPath("$.detail", org.hamcrest.Matchers.containsString("버리고 새로 만드세요")));
		send(get("/api/v1/rule-draft").param("packId", packId), AUTHOR).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_UNREADABLE")));
		assertThat(new org.springframework.jdbc.core.JdbcTemplate(this.dataSource)
			.queryForObject("select status from rule_draft where pack_id = ?", String.class, packId)).isEqualTo("APPROVED");
		assertThat(JsonPath.<Integer>read(body(get("/api/v1/rule-draft-shadow-evaluations").param("packId", packId), AUTHOR), "$.total"))
			.isZero();
		org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(this.dataSource);
		assertThat(jdbc.queryForObject("select count(*) from shadow_evaluation where pack_id = ?", Integer.class, packId)).isZero();
		upload(pack, packId, EDITIONS[5]);
		assertThat(jdbc.queryForObject("select count(*) from shadow_evaluation where pack_id = ?", Integer.class, packId)).isZero();
		// 읽지 못하는 작업 사본은 버릴 수 있다.
		send(call("/api/v1/rule-draft-discards", Map.of("packId", packId)), AUTHOR).andExpect(status().isOk());
	}

	@Test
	void 되풀이를_적은_규칙은_그_대상에_창_안의_변동이_적은_수_이상일_때만_조치를_만든다() throws Exception {
		// 첫 판은 변동을 만들지 않는다 (D2 AD-148). 시험용 Pack 의 운영지침 G-01 은 2026-03-01 의 판에서 바뀐다. 거기에
		// 2026-03-20 의 판을 하나 더 올려 한 번 더 바꾼다 (19일 뒤). 첫 규칙 (지침이 바뀌면 사업의 운영 계획을 점검한다)에
		// 되풀이를 적는다: 30일의 창이면 03-20 의 변동에서 둘이라 걸리고, 10일의 창이면 하나라 걸리지 않는다.
		Map<String, Integer> created = new LinkedHashMap<>();
		for (int days : new int[] { 30, 10 }) {
			String packId = "rw-repeat-" + days;
			Path pack = PackCopies.load(this.dataSource, this.temp, packId,
					text -> text.replace("tabnit:ruleNo \"0001\" ;", "tabnit:ruleNo \"0001\" ;\n    tabnit:repeatWithinDays " + days
							+ " ;\n    tabnit:repeatAtLeast 2 ;"));
			for (String[] edition : EDITIONS) {
				upload(pack, packId, edition);
			}
			String definition = body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR);
			assertThat(JsonPath.<List<Integer>>read(definition, "$.rules[?(@.ruleNo == '0001')].repeatWithinDays")).containsExactly(days);
			assertThat(JsonPath.<List<Integer>>read(definition, "$.rules[?(@.ruleNo == '0001')].repeatAtLeast")).containsExactly(2);
			assertThat(JsonPath.<List<Integer>>read(definition, "$.rules[?(@.ruleNo == '0002')].repeatWithinDays"))
				.containsExactly((Integer) null);
			int before = ruleActions(packId, "0001");
			// 지어낸 셋째 판: G-01 의 점검 주기만 다시 바꾼다.
			String third = Files.readString(pack.resolve("data/guideline-v2.csv"), StandardCharsets.UTF_8)
				.replace("G-01,방문 건강 관리 운영 기준,14", "G-01,방문 건강 관리 운영 기준,7");
			this.mvc.perform(multipart("/api/v1/editions").with(user("rw-loader").roles(TestRoles.ADMIN_NAMES)).with(csrf())
					.param("packId", packId).param("inputSourceId", "guideline").param("effectiveDate", "2026-03-20")
					.file(new MockMultipartFile("file", "guideline-v3.csv", "text/csv", third.getBytes(StandardCharsets.UTF_8))))
				.andExpect(status().isOk());
			created.put(packId, ruleActions(packId, "0001") - before);
			// 처리되지 않은 변동이 없다: 되풀이를 가리는 규칙이 지난 변동을 몰라 실패하지 않았다.
			assertThat(JsonPath.<List<Object>>read(body(get("/api/v1/unprocessed-changes").param("packId", packId), AUTHOR),
					"$.changes")).isEmpty();
		}
		// 셋째 판의 변동에서: 30일의 창은 걸려 조치가 생기고, 10일의 창은 걸리지 않는다.
		assertThat(created.get("rw-repeat-30")).isPositive();
		assertThat(created.get("rw-repeat-10")).isZero();
	}

	@Test
	void 되풀이는_서로_다른_판을_센다_한_판에서_같은_대상의_행_여럿이_바뀐_것은_한_번이다() throws Exception {
		// 관계의 표 (지침과 사업)는 한 지침에 행이 여럿이다. 2026-04-15 의 판에서 G-01 의 행 둘을 한꺼번에 뺀다: 변동 이벤트는
		// 둘이지만 판은 하나다. 규칙에 넘기는 "그 대상의 지난 변동"은 판마다 하나다 (D8 3절 "되풀이된 변동", D2 AD-574):
		// 그 지침이 바뀐 03-01 의 판 (운영지침의 표)과 이 판, 둘이다. 창 안의 것을 세는 것은 rules 의 시험이 본다.
		String packId = "rw-repeat-one-edition";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		for (String[] edition : EDITIONS) {
			upload(pack, packId, edition);
		}
		String without = Files.readString(pack.resolve("data/guideline-program-v2.csv"), StandardCharsets.UTF_8)
			.replace("G-01,P-01\n", "").replace("G-01,P-02\n", "");
		this.mvc
			.perform(multipart("/api/v1/editions").with(user("rw-loader").roles(TestRoles.ADMIN_NAMES)).with(csrf())
				.param("packId", packId).param("inputSourceId", "guideline-program").param("effectiveDate", "2026-04-15")
				.file(new MockMultipartFile("file", "guideline-program-v3.csv", "text/csv", without.getBytes(StandardCharsets.UTF_8))))
			.andExpect(status().isOk());
		String edition = body(get("/api/v1/edition").param("editionId", packId + "|guideline-program|3"), AUTHOR);
		List<String> events = JsonPath.read(edition, "$.changes[*].changeEventId");
		assertThat(events).as(edition).hasSize(2);
		assertThat(JsonPath.<List<String>>read(edition, "$.changes[*].primaryEntityId")).containsOnly(packId + "|운영지침|G-01");

		List<java.time.LocalDate> dates = new com.altumlab.tabnit.link.ChangeEvents(this.dataSource).changeDatesOf(packId,
				packId + "|운영지침|G-01", java.time.LocalDate.parse("2026-04-15"), events.get(0));

		assertThat(dates).containsExactly(java.time.LocalDate.parse("2026-03-01"), java.time.LocalDate.parse("2026-04-15"));
	}

	private int ruleActions(String packId, String ruleNo) throws Exception {
		String actions = body(get("/api/v1/actions").param("packId", packId).param("limit", "200"), AUTHOR);
		return JsonPath.<List<String>>read(actions, "$.actions[?(@.ruleNo == '" + ruleNo + "')].ruleNo").size();
	}

	@Test
	void 되풀이의_창과_수를_작업_사본의_규칙에_넣고_글로_옮기고_틀린_것은_거부한다() throws Exception {
		String packId = "rw-repeat-draft";
		load(packId);
		String before = body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR);
		body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		Map<String, Object> rule = new LinkedHashMap<>(JsonPath.<Map<String, Object>>read(before, "$.rules[0]"));
		rule.put("repeatWithinDays", 30);
		rule.put("repeatAtLeast", 3);
		String saved = body(call("/api/v1/rule-draft-rules", Map.of("packId", packId, "rule", rule)), AUTHOR);
		assertThat(JsonPath.<List<Integer>>read(saved, "$.draft.rules[?(@.rule.ruleNo == '" + rule.get("ruleNo") + "')].rule.repeatAtLeast"))
			.containsExactly(3);
		String text = JsonPath.read(body(call("/api/v1/rule-dsl-texts", Map.of("rule", rule)), AUTHOR), "$.text");
		assertThat(text).contains("되풀이 30일 3번");
		assertThat(JsonPath.<Integer>read(body(call("/api/v1/rule-dsl-rules", Map.of("text", text)), AUTHOR), "$.rule.repeatWithinDays"))
			.isEqualTo(30);
		// 하나만 적거나 범위를 벗어나면 400.
		Map<String, Object> half = new LinkedHashMap<>(rule);
		half.put("repeatAtLeast", null);
		send(call("/api/v1/rule-draft-rules", Map.of("packId", packId, "rule", half)), AUTHOR).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_RULE")));
		Map<String, Object> once = new LinkedHashMap<>(rule);
		once.put("repeatAtLeast", 1);
		send(call("/api/v1/rule-draft-rules", Map.of("packId", packId, "rule", once)), AUTHOR).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field", is("rule.repeatAtLeast")));
	}

	@Test
	void 섀도의_규칙이_조치를_더_만들었을_것이어도_조치와_알림은_적재된_규칙의_것뿐이다() throws Exception {
		// 같은 Pack 둘: 둘 다 첫 규칙을 꺼 둔 채 적재한다. 하나는 그대로 두고, 하나는 그 규칙을 켠 작업 사본을 섀도로 건다.
		// 같은 판을 올리면 섀도의 규칙은 조치를 더 만들었을 것이지만 (생김), 저장된 조치와 알림의 수는 둘이 같아야 한다.
		org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(this.dataSource);
		Map<String, Integer> actions = new LinkedHashMap<>();
		Map<String, Integer> notifications = new LinkedHashMap<>();
		for (String packId : List.of("rw-quiet-plain", "rw-quiet-shadow")) {
			Path pack = PackCopies.load(this.dataSource, this.temp, packId,
					text -> text.replace("tabnit:ruleNo \"0001\" ;", "tabnit:ruleNo \"0001\" ;\n    tabnit:enabled false ;"));
			for (String[] edition : EDITIONS) {
				if (edition[2].equals("2026-01-01")) {
					upload(pack, packId, edition);
				}
			}
			if (packId.endsWith("shadow")) {
				String definition = body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR);
				Map<String, Object> on = new LinkedHashMap<>(JsonPath.<Map<String, Object>>read(definition, "$.rules[0]"));
				assertThat(on.get("enabled")).isEqualTo(false);
				on.put("enabled", true);
				body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
				body(call("/api/v1/rule-draft-rules", Map.of("packId", packId, "rule", on)), AUTHOR);
				String hash = JsonPath.read(body(call("/api/v1/rule-draft-submissions", Map.of("packId", packId)), AUTHOR),
						"$.draft.contentHash");
				body(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE", "contentHash", hash)),
						REVIEWER);
				body(call("/api/v1/rule-draft-shadows", Map.of("packId", packId)), REVIEWER);
			}
			int before = jdbc.queryForObject("select count(*) from action_notification", Integer.class);
			for (String[] edition : EDITIONS) {
				if (edition[2].equals("2026-03-01")) {
					upload(pack, packId, edition);
				}
			}
			notifications.put(packId, jdbc.queryForObject("select count(*) from action_notification", Integer.class) - before);
			actions.put(packId, JsonPath.<Integer>read(body(get("/api/v1/actions").param("packId", packId), AUTHOR), "$.total"));
		}
		// 섀도의 규칙은 조치를 더 만들었을 것이다.
		String evaluations = body(get("/api/v1/rule-draft-shadow-evaluations").param("packId", "rw-quiet-shadow"), AUTHOR);
		assertThat(JsonPath.<List<String>>read(evaluations, "$.evaluations[*].differences[*].kind")).isNotEmpty().containsOnly("ADDED");
		// 그러나 저장된 조치와 알림은 섀도가 없는 Pack 과 같다: 섀도는 조치도 알림도 만들지 않는다.
		assertThat(actions.get("rw-quiet-shadow")).isEqualTo(actions.get("rw-quiet-plain"));
		assertThat(notifications.get("rw-quiet-shadow")).isEqualTo(notifications.get("rw-quiet-plain"));
	}

	private void upload(Path pack, String packId, String[] edition) throws Exception {
		Path file = pack.resolve("data/" + edition[1]);
		this.mvc.perform(multipart("/api/v1/editions").with(user("rw-loader").roles(TestRoles.ADMIN_NAMES)).with(csrf())
				.param("packId", packId).param("inputSourceId", edition[0]).param("effectiveDate", edition[2])
				.file(new MockMultipartFile("file", edition[1], "text/csv", Files.readAllBytes(file))))
			.andExpect(status().isOk());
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

	@Autowired
	com.altumlab.tabnit.common.ApiTokens tokens;

	@Test
	void 토큰으로는_작업_사본을_보지도_다루지도_못한다() throws Exception {
		// 쓴 사람과 승인한 사람이 사람 둘이게, 로그인한 사용자만 받는다. Pack 관리 권한이 있는 토큰도 받지 않는다. 지어낸 값이다.
		String secret = ApiTokenSecrets.PREFIX + "rw-token-secret-0123456789-abcdefghij";
		this.tokens.issue("rw-robot", secret, java.util.Set.of(com.altumlab.tabnit.common.Permission.READ,
				com.altumlab.tabnit.common.Permission.PACK_MANAGE), "rw-admin", java.time.Instant.parse("2026-07-01T00:00:00Z"), null);
		this.mvc.perform(get("/api/v1/rule-draft").param("packId", "rw-any").header("Authorization", "Bearer " + secret))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code", is("RULE_DRAFT_NEEDS_LOGIN")));
		for (String path : List.of("/api/v1/rule-drafts", "/api/v1/rule-draft-rules", "/api/v1/rule-draft-rule-removals",
				"/api/v1/rule-draft-tables", "/api/v1/rule-draft-table-removals", "/api/v1/rule-draft-submissions",
				"/api/v1/rule-draft-decisions", "/api/v1/rule-draft-discards", "/api/v1/rule-draft-checks",
				"/api/v1/rule-draft-deployments", "/api/v1/rule-draft-shadows", "/api/v1/rule-draft-shadow-stops")) {
			this.mvc.perform(call(path, Map.of("packId", "rw-any")).header("Authorization", "Bearer " + secret))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code", is("RULE_DRAFT_NEEDS_LOGIN")));
		}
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
