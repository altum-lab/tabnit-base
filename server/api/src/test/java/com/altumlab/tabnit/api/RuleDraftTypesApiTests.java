package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

/**
 * N-07: 작업 사본에서 개체 유형과 관계 유형을 더하고 지우는 API (docs/api/openapi.yaml 의 addRuleDraftEntityType,
 * removeRuleDraftEntityType, addRuleDraftRelationType, removeRuleDraftRelationType. D7 10절 "규칙 워크벤치").
 *
 * <p>시험용 Pack 의 사본을 쓴다. 더하는 이름은 모두 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RuleDraftTypesApiTests {

	private static final RequestPostProcessor AUTHOR = user("rt-author").roles("RULE_MANAGER");

	private static final RequestPostProcessor REVIEWER = user("rt-reviewer").roles("RULE_MANAGER");

	private static final RequestPostProcessor OFFICER = user("rt-officer").roles(TestRoles.OFFICER_NAMES);

	private static final List<String> PATHS = List.of("/api/v1/rule-draft-entity-types", "/api/v1/rule-draft-entity-type-removals",
			"/api/v1/rule-draft-relation-types", "/api/v1/rule-draft-relation-type-removals");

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
	void 유형과_관계_유형을_더하면_작업_사본에_더한_것으로_보이고_승인을_지나_배포하면_적재된_정의에_있다() throws Exception {
		String packId = "rt-flow";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		String created = body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		String loadedType = JsonPath.<List<String>>read(created, "$.draft.ontology.entityTypes[*].name").get(0);
		// 있던 것에도 상위 유형과 출발·도착이 실린다.
		assertThat(JsonPath.<List<Object>>read(created, "$.draft.ontology.entityTypes[?(@.parents == null)]")).isEmpty();
		assertThat(JsonPath.<List<Object>>read(created, "$.draft.ontology.relationTypes[?(@.sourceType == null)]")).isEmpty();

		body(call("/api/v1/rule-draft-entity-types", Map.of("packId", packId, "name", "지어낸유형", "label", "지어낸 유형")), AUTHOR);
		body(call("/api/v1/rule-draft-entity-types",
				Map.of("packId", packId, "name", "지어낸하위", "label", "지어낸 하위 유형", "parents", List.of("지어낸유형"))), AUTHOR);
		String added = body(call("/api/v1/rule-draft-relation-types", Map.of("packId", packId, "name", "지어낸관계", "label", "지어낸 관계",
				"sourceType", "지어낸하위", "targetType", loadedType, "impactDirection", "TARGET_TO_SOURCE")), AUTHOR);

		assertThat(JsonPath.<Boolean>read(added, "$.draft.ontology.changed")).isTrue();
		assertThat(JsonPath.<List<String>>read(added, "$.draft.ontology.entityTypes[?(@.state == 'ADDED')].name"))
			.containsExactly("지어낸유형", "지어낸하위");
		assertThat(JsonPath.<List<List<String>>>read(added, "$.draft.ontology.entityTypes[?(@.name == '지어낸하위')].parents"))
			.containsExactly(List.of("지어낸유형"));
		assertThat(JsonPath.<List<Map<String, Object>>>read(added, "$.draft.ontology.relationTypes[?(@.state == 'ADDED')]"))
			.singleElement()
			.satisfies(one -> assertThat(one).containsEntry("name", "지어낸관계")
				.containsEntry("label", "지어낸 관계")
				.containsEntry("sourceType", "지어낸하위")
				.containsEntry("targetType", loadedType)
				.containsEntry("impactDirection", "TARGET_TO_SOURCE"));
		assertThat(JsonPath.<List<String>>read(added, "$.draft.changes[*].kind"))
			.containsExactly("ENTITY_TYPE_ADDED", "ENTITY_TYPE_ADDED", "RELATION_TYPE_ADDED");
		assertThat(JsonPath.<List<String>>read(added, "$.draft.changes[*].ruleNo")).containsExactly("지어낸유형", "지어낸하위", "지어낸관계");
		// 적재된 정의는 아직 그대로다.
		assertThat(JsonPath.<List<String>>read(body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR),
				"$.entityTypes[*].name")).doesNotContain("지어낸유형");

		// 검토와 승인, 배포: 쓴 사람이 아닌 사람이 정의의 변경까지 든 지문으로 승인한다.
		String hash = JsonPath.read(body(call("/api/v1/rule-draft-submissions", Map.of("packId", packId)), AUTHOR), "$.draft.contentHash");
		body(call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE", "contentHash", hash)), REVIEWER);
		send(call("/api/v1/rule-draft-deployments", Map.of("packId", packId)), REVIEWER).andExpect(status().isOk());

		String definition = body(get("/api/v1/pack-definition").param("packId", packId), AUTHOR);
		assertThat(JsonPath.<List<String>>read(definition, "$.entityTypes[*].name")).contains("지어낸유형", "지어낸하위");
		assertThat(JsonPath.<List<String>>read(definition, "$.relationTypes[*].name")).contains("지어낸관계");
		// 배포한 뒤의 작업 사본에서는 적재된 것이다: 지우지 못한다.
		String again = body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		assertThat(JsonPath.<List<String>>read(again, "$.draft.ontology.entityTypes[?(@.name == '지어낸유형')].state")).containsExactly("SAME");
		send(call("/api/v1/rule-draft-relation-type-removals", Map.of("packId", packId, "name", "지어낸관계")), AUTHOR)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_DEFINITION_EDIT")))
			.andExpect(jsonPath("$.detail", containsString("적재된")));
	}

	@Test
	void 받을_수_없는_것은_까닭과_함께_거부하고_더한_것은_쓰는_것부터_지운다() throws Exception {
		String packId = "rt-reject";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		String created = body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);
		String untouched = JsonPath.read(created, "$.draft.contentHash");
		String loadedType = JsonPath.<List<String>>read(created, "$.draft.ontology.entityTypes[*].name").get(0);
		String loadedRelation = JsonPath.<List<String>>read(created, "$.draft.ontology.relationTypes[*].name").get(0);

		// 모양이 틀린 것: 빈 이름표, 이름에 쓸 수 없는 글자, 목록이 아닌 상위 유형, 틀린 방향.
		send(call("/api/v1/rule-draft-entity-types", Map.of("packId", packId, "name", "지어낸유형", "label", " ")), AUTHOR)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field", is("label")));
		send(call("/api/v1/rule-draft-entity-types", Map.of("packId", packId, "name", "지어낸 유형", "label", "이름표")), AUTHOR)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field", is("name")));
		send(call("/api/v1/rule-draft-entity-types", Map.of("packId", packId, "name", "지어낸유형", "label", "이름표", "parents", "하나")),
				AUTHOR)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field", is("parents")));
		send(call("/api/v1/rule-draft-relation-types", Map.of("packId", packId, "name", "지어낸관계", "label", "이름표", "sourceType",
				loadedType, "targetType", loadedType, "impactDirection", "SIDEWAYS")), AUTHOR)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field", is("impactDirection")));
		send(call("/api/v1/rule-draft-relation-types", Map.of("packId", packId, "name", "지어낸<관계", "label", "이름표", "sourceType",
				loadedType, "targetType", loadedType, "impactDirection", "BOTH")), AUTHOR)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field", is("name")));
		// 뜻이 틀린 것: 있는 이름, 없는 상위 유형, 없는 도착 유형.
		send(call("/api/v1/rule-draft-entity-types", Map.of("packId", packId, "name", loadedRelation, "label", "이름표")), AUTHOR)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_DEFINITION_EDIT")))
			.andExpect(jsonPath("$.detail", containsString("이미")));
		send(call("/api/v1/rule-draft-entity-types",
				Map.of("packId", packId, "name", "지어낸유형", "label", "이름표", "parents", List.of("없는유형"))), AUTHOR)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_DEFINITION_EDIT")));
		send(call("/api/v1/rule-draft-relation-types", Map.of("packId", packId, "name", "지어낸관계", "label", "이름표", "sourceType",
				loadedType, "targetType", "없는유형", "impactDirection", "BOTH")), AUTHOR)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_DEFINITION_EDIT")));
		// 적재된 것과 없는 것은 지우지 못한다.
		send(call("/api/v1/rule-draft-entity-type-removals", Map.of("packId", packId, "name", loadedType)), AUTHOR)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.detail", containsString("적재된")));
		send(call("/api/v1/rule-draft-entity-type-removals", Map.of("packId", packId, "name", "없는유형")), AUTHOR)
			.andExpect(status().isBadRequest());
		send(call("/api/v1/rule-draft-relation-type-removals", Map.of("packId", packId, "name", "없는관계")), AUTHOR)
			.andExpect(status().isBadRequest());
		// 거부된 것들은 작업 사본을 바꾸지 않았다.
		assertThat(JsonPath.<String>read(body(get("/api/v1/rule-draft").param("packId", packId), AUTHOR), "$.draft.contentHash"))
			.isEqualTo(untouched);

		// 더한 것은 지운다. 쓰는 것이 있으면 그것부터다.
		body(call("/api/v1/rule-draft-entity-types", Map.of("packId", packId, "name", "지어낸유형", "label", "지어낸 유형")), AUTHOR);
		body(call("/api/v1/rule-draft-relation-types", Map.of("packId", packId, "name", "지어낸관계", "label", "지어낸 관계", "sourceType",
				loadedType, "targetType", "지어낸유형", "impactDirection", "NONE")), AUTHOR);
		send(call("/api/v1/rule-draft-entity-type-removals", Map.of("packId", packId, "name", "지어낸유형")), AUTHOR)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.detail", containsString("지어낸관계")));
		body(call("/api/v1/rule-draft-relation-type-removals", Map.of("packId", packId, "name", "지어낸관계")), AUTHOR);
		String removed = body(call("/api/v1/rule-draft-entity-type-removals", Map.of("packId", packId, "name", "지어낸유형")), AUTHOR);
		assertThat(JsonPath.<Boolean>read(removed, "$.draft.ontology.changed")).isFalse();
		assertThat(JsonPath.<String>read(removed, "$.draft.contentHash")).isEqualTo(untouched);
		assertThat(JsonPath.<List<String>>read(removed, "$.draft.changes[*].kind")).containsExactly("ENTITY_TYPE_ADDED",
				"RELATION_TYPE_ADDED", "RELATION_TYPE_REMOVED", "ENTITY_TYPE_REMOVED");
	}

	@Test
	void Pack_관리_권한이_없거나_로그인하지_않았으면_더하지도_지우지도_못한다() throws Exception {
		for (String path : PATHS) {
			send(call(path, Map.of("packId", "rt-any")), OFFICER).andExpect(status().isForbidden());
			this.mvc.perform(call(path, Map.of("packId", "rt-any")).with(csrf())).andExpect(status().isUnauthorized());
		}
	}

	@Test
	void 모델_자리가_꺼져_있으면_초안의_제안은_409_이고_손으로_더하는_것은_그대로_된다() throws Exception {
		String packId = "rt-off";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		body(call("/api/v1/rule-drafts", Map.of("packId", packId)), AUTHOR);

		// 기본 설정이다: 모델 자리를 켜지 않았다.
		send(call("/api/v1/rule-draft-ontology-suggestions", Map.of("packId", packId, "text", "지어낸 업무의 글")), AUTHOR)
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code", is("DOCUMENT_MODEL_DISABLED")));
		body(call("/api/v1/rule-draft-entity-types", Map.of("packId", packId, "name", "지어낸유형", "label", "지어낸 유형")), AUTHOR);
	}

	private MockHttpServletRequestBuilder call(String path, Map<String, Object> body) {
		return post(path).contentType(MediaType.APPLICATION_JSON).content(this.json.writeValueAsString(body));
	}

	private ResultActions send(MockHttpServletRequestBuilder request, RequestPostProcessor who) throws Exception {
		return this.mvc.perform(request.with(who).with(csrf()));
	}

	private String body(MockHttpServletRequestBuilder request, RequestPostProcessor who) throws Exception {
		return send(request, who).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
	}
}
