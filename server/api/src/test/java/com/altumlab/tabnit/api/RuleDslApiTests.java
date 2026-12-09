package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

/**
 * B-39: 규칙의 한국어 DSL 과 DRL 내보내기의 API (규격의 renderRuleDsl, parseRuleDsl, exportRuleDrl. D7 10절 "규칙
 * 워크벤치", D2 AD-567). 시험용 Pack 의 사본을 쓴다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RuleDslApiTests {

	private static final RequestPostProcessor MANAGER = user("dsl-manager").roles("RULE_MANAGER");

	private static final RequestPostProcessor OFFICER = user("dsl-officer").roles(TestRoles.OFFICER_NAMES);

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
	void 규칙을_글로_옮기고_그_글을_다시_읽으면_같은_규칙이고_틀린_글은_줄마다_알린다() throws Exception {
		String packId = "dsl-flow";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		String definition = this.mvc.perform(get("/api/v1/pack-definition").param("packId", packId).with(MANAGER))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		List<Map<String, Object>> rules = JsonPath.read(definition, "$.rules");
		assertThat(rules).isNotEmpty();
		for (Map<String, Object> rule : rules) {
			String rendered = body("/api/v1/rule-dsl-texts", Map.of("rule", rule));
			String text = JsonPath.read(rendered, "$.text");
			assertThat(text).startsWith("규칙 " + rule.get("ruleNo") + " ");
			String parsed = body("/api/v1/rule-dsl-rules", Map.of("text", text));
			assertThat(JsonPath.<Object>read(parsed, "$.rule").toString()).isEqualTo(rule.toString());
		}
		send("/api/v1/rule-dsl-rules", Map.of("text", "규칙 0001 \"이름\"\n우선순위 높음\n조치 \"할 일\""), MANAGER)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_RULE_DSL")))
			.andExpect(jsonPath("$.lines[0].line", is(2)))
			.andExpect(jsonPath("$.lines[1].line", is(0)));
		send("/api/v1/rule-dsl-rules", Map.of(), MANAGER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.field", is("text")));
		send("/api/v1/rule-dsl-texts", Map.of("rule", Map.of("ruleNo", "1")), MANAGER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_RULE")));
		// 모양이 어긋난 조건은 글로 옮기지 않고 어느 항목인지 알린다: 유형도 속성도 없다, 비교가 없다, 값이 없다,
		// 값이 있는지를 보는데 값이 있다, 이어진 대상인데 관계 유형이 없다.
		for (Map<String, Object> condition : List.<Map<String, Object>>of(Map.of("subject", "IMPACT_TARGET"),
				Map.of("subject", "IMPACT_TARGET", "attributeName", "a"),
				Map.of("subject", "IMPACT_TARGET", "attributeName", "a", "operator", "EQUALS"),
				Map.of("subject", "IMPACT_TARGET", "attributeName", "a", "operator", "HAS_VALUE", "values", List.of("x")),
				Map.of("subject", "IMPACT_TARGET", "attributeName", "a", "operator", "EQUALS", "compareTo", "ATTRIBUTE"),
				Map.of("subject", "LINKED_TARGET", "typeIs", "t"))) {
			Map<String, Object> odd = new java.util.LinkedHashMap<>(rules.get(0));
			odd.put("conditions", List.of(condition));
			send("/api/v1/rule-dsl-texts", Map.of("rule", odd), MANAGER).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code", is("INVALID_RULE")));
		}
	}

	@Test
	void 적재된_규칙과_작업_사본의_규칙을_DRL_의_모양으로_내려받는다() throws Exception {
		String packId = "dsl-drl";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		MockHttpServletResponse loaded = this.mvc.perform(get("/api/v1/rule-drl-exports").param("packId", packId).with(MANAGER))
			.andExpect(status().isOk()).andReturn().getResponse();
		assertThat(loaded.getContentType()).startsWith("text/plain");
		assertThat(loaded.getHeader("Content-Disposition")).contains(packId).contains(".drl");
		String drl = loaded.getContentAsString(StandardCharsets.UTF_8);
		assertThat(drl).contains("제품은 이 글을 읽거나 실행하지 않는다");
		// 시험용 Pack 의 규칙은 넷이다 (0001 ~ 0003 과 절차서의 규칙 0010: 카드 M-19).
		assertThat(drl.lines().filter(line -> line.startsWith("rule \"")).count()).isEqualTo(4);
		// 작업 사본이 없으면 DRAFT 는 없다고 답한다. 만들면 그 규칙이다.
		this.mvc.perform(get("/api/v1/rule-drl-exports").param("packId", packId).param("source", "DRAFT").with(MANAGER))
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code", is("RULE_DRAFT_NOT_FOUND")));
		send("/api/v1/rule-drafts", Map.of("packId", packId), MANAGER).andExpect(status().isOk());
		send("/api/v1/rule-draft-rule-removals", Map.of("packId", packId, "ruleNo", "0001"), MANAGER).andExpect(status().isOk());
		String draft = this.mvc
			.perform(get("/api/v1/rule-drl-exports").param("packId", packId).param("source", "DRAFT").with(MANAGER))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(draft.lines().filter(line -> line.startsWith("rule \"")).count()).isEqualTo(3);
		this.mvc.perform(get("/api/v1/rule-drl-exports").param("packId", packId).param("source", "OTHER").with(MANAGER))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.field", is("source")));
		this.mvc.perform(get("/api/v1/rule-drl-exports").param("packId", "dsl-none").with(MANAGER))
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code", is("PACK_NOT_FOUND")));
	}

	@Test
	void Pack_관리_권한이_없으면_부르지_못한다() throws Exception {
		send("/api/v1/rule-dsl-texts", Map.of(), OFFICER).andExpect(status().isForbidden());
		send("/api/v1/rule-dsl-rules", Map.of(), OFFICER).andExpect(status().isForbidden());
		this.mvc.perform(get("/api/v1/rule-drl-exports").param("packId", "x").with(OFFICER)).andExpect(status().isForbidden());
	}

	private org.springframework.test.web.servlet.ResultActions send(String path, Map<String, Object> body, RequestPostProcessor who)
			throws Exception {
		return this.mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(this.json.writeValueAsString(body))
			.with(who).with(csrf()));
	}

	private String body(String path, Map<String, Object> body) throws Exception {
		return send(path, body, MANAGER).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
	}
}
