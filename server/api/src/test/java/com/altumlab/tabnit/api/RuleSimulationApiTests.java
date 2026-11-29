package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import com.altumlab.tabnit.common.AuditRecord;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 카드 B-21 수용 기준: 변동 하나에 지금의 규칙을 쓰기 없이 돌려 조치의 후보를 본다. 그 결과와 실제로 만든 조치가 규칙,
 * 대상, 기한, 우선순위, 근거까지 같다. 조치, 이력, 변동의 상태, 영향 범위가 바뀌지 않는다 (D7, D2 AD-441).
 * 규격은 docs/api/openapi.yaml 의 simulateRules 다.
 *
 * <p>시험용 Pack 의 사본을 쓴다. 돌려 본 답을 저장된 조치(조치 목록 API)와 견준다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RuleSimulationApiTests {

	private static final RequestPostProcessor OFFICER = user("rs-officer").roles(TestRoles.OFFICER_NAMES);

	private static final RequestPostProcessor ADMIN = user("rs-admin").roles(TestRoles.ADMIN_NAMES);

	/** 시험용 Pack 의 처음 자료. 시나리오의 앞 여섯 단계와 같다. */
	private static final String[][] FIRST = { { "program", "program-v1.csv" }, { "guideline", "guideline-v1.csv" },
			{ "guideline-program", "guideline-program-v1.csv" }, { "partner-health", "partner-health-v1.csv" },
			{ "partner-private", "partner-private-v1.csv" }, { "team", "team-v1.csv" } };

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	AuditLog audit;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	// ── 수용 기준: 돌려 본 것이 실제로 만든 것과 같다 ─────────────────────────────

	@Test
	void 처리된_변동을_돌려_보면_저장된_조치와_모두_같고_아무것도_바뀌지_않는다() throws Exception {
		String packId = "rs-same";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		List<String> events = uploadScenario(packId, pack);
		assertThat(events).isNotEmpty();
		List<Object> before = stored(packId);
		int withActions = 0;

		for (String eventId : events) {
			String simulated = simulate(eventId, OFFICER);
			List<List<Object>> storedActions = actionRows(json(get("/api/v1/actions").param("packId", packId)
				.param("changeEventId", eventId)
				.param("limit", "200")), "$.actions[*]");

			assertThat(JsonPath.<String>read(simulated, "$.outcome")).isEqualTo("WOULD_CREATE");
			assertThat(JsonPath.<String>read(simulated, "$.changeEventId")).isEqualTo(eventId);
			assertThat(JsonPath.<String>read(simulated, "$.packId")).isEqualTo(packId);
			assertThat(JsonPath.<String>read(simulated, "$.changeStatus")).isEqualTo("PROCESSED");
			// 규칙, 문구, 우선순위, 기한, 대상, 근거가 같다.
			assertThat(actionRows(simulated, "$.actions[*].action")).as("변동 %s", eventId).isEqualTo(storedActions);
			// 저장된 것과 견준 결과: 모두 같고, 지금의 규칙으로 나오지 않는 저장된 조치는 없다.
			assertThat(JsonPath.<Boolean>read(simulated, "$.stored.compared")).isTrue();
			assertThat(JsonPath.<Integer>read(simulated, "$.stored.actionCount")).isEqualTo(storedActions.size());
			assertThat(JsonPath.<Integer>read(simulated, "$.stored.onlyStoredCount")).isZero();
			assertThat(JsonPath.<List<String>>read(simulated, "$.actions[*].storedState")).allMatch("SAME"::equals);
			assertThat(JsonPath.<List<Object>>read(simulated, "$.failures")).isEmpty();
			// 영향 대상의 수는 저장된 영향 범위의 것과 같다.
			String scope = json(get("/api/v1/impact-scopes").param("changeEventId", eventId).param("limit", "1"));
			assertThat(JsonPath.<Integer>read(simulated, "$.impact.targetCount"))
				.isEqualTo(JsonPath.<Integer>read(scope, "$.total"));
			withActions += storedActions.isEmpty() ? 0 : 1;
		}
		// 조치가 있는 변동이 하나는 있어야 이 시험에 뜻이 있다.
		assertThat(withActions).isPositive();
		// 조치, 조치의 이력, 영향 범위, 변동 이벤트 어느 것도 늘거나 바뀌지 않았다.
		assertThat(stored(packId)).isEqualTo(before);
	}

	@Test
	void 실패한_변동은_실패의_까닭을_알리고_규칙을_고친_뒤_돌려_본_것이_다시_처리한_결과와_같다() throws Exception {
		String packId = "rs-failed";
		PackCopies.requireUnstorableDueDate();
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, PackCopies::unstorableDueDate);
		for (String[] first : FIRST) {
			upload(packId, first[0], "2026-01-01", pack.resolve("data/" + first[1]));
		}
		upload(packId, "guideline", "2026-03-01", pack.resolve("data/guideline-v2.csv"));
		String unprocessed = json(get("/api/v1/unprocessed-changes").param("packId", packId));
		List<String> failed = JsonPath.read(unprocessed, "$.changes[?(@.processing.status == 'FAILED')].changeEventId");
		assertThat(failed).isNotEmpty();

		// 규칙이 실패하는 동안: 처리할 때 남은 실패와 같은 실패를 알리고 조치의 후보는 없다.
		for (String eventId : failed) {
			String simulated = simulate(eventId, OFFICER);
			// 처리할 때 변동 이벤트에 남는 것과 같은 단계와 코드다.
			assertThat(JsonPath.<String>read(simulated, "$.outcome")).isEqualTo("WOULD_FAIL");
			assertThat(JsonPath.<String>read(simulated, "$.failedStage")).isEqualTo("RULES");
			assertThat(JsonPath.<String>read(simulated, "$.failureCode")).isEqualTo("RULE_FAILED");
			assertThat(JsonPath.<String>read(simulated, "$.changeStatus")).isEqualTo("FAILED");
			assertThat(JsonPath.<List<Object>>read(simulated, "$.actions")).isEmpty();
			List<Map<String, Object>> expected = JsonPath.read(unprocessed,
					"$.changes[?(@.changeEventId == '" + eventId + "')].processing.failures[*]");
			assertThat(JsonPath.<List<Map<String, Object>>>read(simulated, "$.failures")).isEqualTo(expected);
			assertThat(JsonPath.<Boolean>read(simulated, "$.stored.compared")).isFalse();
		}

		// 규칙을 고쳐 다시 적재한다. 아직 다시 처리하지 않았다.
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		List<Object> before = stored(packId);
		List<List<List<Object>>> simulatedActions = new ArrayList<>();
		for (String eventId : failed) {
			String simulated = simulate(eventId, ADMIN);
			assertThat(JsonPath.<String>read(simulated, "$.outcome")).isEqualTo("WOULD_CREATE");
			// 저장된 것이 없으므로 모두 새로 생길 조치다.
			assertThat(JsonPath.<List<String>>read(simulated, "$.actions[*].storedState")).allMatch("NEW"::equals);
			simulatedActions.add(actionRows(simulated, "$.actions[*].action"));
		}
		assertThat(simulatedActions.stream().mapToInt(List::size).sum()).isPositive();
		// 돌려 본 것은 변동을 처리하지 않았다: 여전히 실패로 남아 있고 조치가 없다.
		assertThat(stored(packId)).isEqualTo(before);
		assertThat(JsonPath.<List<String>>read(json(get("/api/v1/unprocessed-changes").param("packId", packId)),
				"$.changes[*].changeEventId"))
			.containsAll(failed);

		// 관리자가 다시 처리한다.
		this.mvc
			.perform(post("/api/v1/change-reprocessings").with(ADMIN)
				.with(csrf())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"packId\": \"" + packId + "\"}"))
			.andExpect(status().isOk());

		// 실제로 만들어진 조치가 돌려 본 것과 같다.
		for (int i = 0; i < failed.size(); i++) {
			List<List<Object>> real = actionRows(json(get("/api/v1/actions").param("packId", packId)
				.param("changeEventId", failed.get(i))
				.param("limit", "200")), "$.actions[*]");
			assertThat(real).as("변동 %s", failed.get(i)).isEqualTo(simulatedActions.get(i));
		}
	}

	@Test
	void 규칙을_고친_뒤_돌려_보면_저장된_조치와_무엇이_다른지_알린다() throws Exception {
		String packId = "rs-edited";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		List<String> events = uploadScenario(packId, pack);
		String actions = json(get("/api/v1/actions").param("packId", packId).param("limit", "200"));
		// 규칙 0001 과 0002 의 조치가 함께 있는 변동을 고른다.
		String eventId = events.stream()
			.filter(id -> !JsonPath.<List<Object>>read(actions,
					"$.actions[?(@.changeEventId == '" + id + "' && @.ruleNo == '0001')]").isEmpty()
					&& !JsonPath.<List<Object>>read(actions,
							"$.actions[?(@.changeEventId == '" + id + "' && @.ruleNo == '0002')]").isEmpty())
			.findFirst()
			.orElseThrow(() -> new AssertionError("규칙 0001 과 0002 의 조치가 함께 있는 변동이 없다. 시험용 Pack 이 바뀌었다."));
		int rule1 = JsonPath.<List<Object>>read(actions,
				"$.actions[?(@.changeEventId == '" + eventId + "' && @.ruleNo == '0001')]").size();
		List<Object> before = stored(packId);

		// 규칙 0001 의 기한을 고치고 (14일 → 21일), 규칙 0002 를 걸리지 않게 한다 (분담률 0.5 이상 → 5 이상).
		String rules = Files.readString(PackCopies.SOURCE.resolve("rules/rules.ttl"), StandardCharsets.UTF_8);
		assertThat(rules).containsOnlyOnce("tabnit:dueInDays 14 .").containsOnlyOnce("tabnit:value 0.5");
		PackCopies.load(this.dataSource, this.temp, packId, text -> text.replace("tabnit:dueInDays 14 .", "tabnit:dueInDays 21 .")
			.replace("tabnit:value 0.5", "tabnit:value 5"));

		String simulated = simulate(eventId, OFFICER);

		assertThat(JsonPath.<String>read(simulated, "$.outcome")).isEqualTo("WOULD_CREATE");
		// 규칙 0001 의 조치는 기한이 달라 저장된 것과 다르다.
		List<Map<String, Object>> first = JsonPath.read(simulated, "$.actions[?(@.action.ruleNo == '0001')]");
		assertThat(first).hasSize(rule1);
		assertThat(JsonPath.<List<String>>read(simulated, "$.actions[?(@.action.ruleNo == '0001')].storedState"))
			.containsOnly("DIFFERENT");
		assertThat(JsonPath.<List<String>>read(simulated, "$.actions[?(@.action.ruleNo == '0001')].action.dueDate"))
			.containsOnly("2026-03-22");
		// 규칙 0002 는 지금의 규칙으로는 걸리지 않는다. 고치지 않은 규칙의 조치는 저장된 것과 같다.
		assertThat(JsonPath.<List<String>>read(simulated, "$.actions[*].action.ruleNo")).doesNotContain("0002");
		assertThat(JsonPath.<List<String>>read(simulated, "$.actions[?(@.action.ruleNo != '0001')].storedState"))
			.allMatch("SAME"::equals);
		// 규칙 0002 의 저장된 조치는 지금의 규칙으로는 나오지 않는다: 그 수를 알린다.
		int storedHere = JsonPath
			.<List<Object>>read(actions, "$.actions[?(@.changeEventId == '" + eventId + "')]")
			.size();
		int rule2 = JsonPath.<List<Object>>read(actions,
				"$.actions[?(@.changeEventId == '" + eventId + "' && @.ruleNo == '0002')]").size();
		assertThat(JsonPath.<Integer>read(simulated, "$.stored.actionCount")).isEqualTo(storedHere);
		assertThat(JsonPath.<Integer>read(simulated, "$.stored.onlyStoredCount")).isEqualTo(rule2).isPositive();
		// 저장된 조치는 그대로다: 기한도 수도 바뀌지 않았다.
		assertThat(stored(packId)).isEqualTo(before);
		assertThat(json(get("/api/v1/actions").param("packId", packId).param("limit", "200"))).isEqualTo(actions);
	}

	// ── 꺼 둔 규칙 (카드 B-22, D2 AD-443) ────────────────────────────────

	@Test
	void 꺼_둔_규칙을_켠_것으로_미리_본_조치가_Pack_을_고쳐_켠_뒤_다시_처리한_결과와_같다() throws Exception {
		String packId = "rs-disabled";
		PackCopies.requireUnstorableDueDate();
		String rules = Files.readString(PackCopies.SOURCE.resolve("rules/rules.ttl"), StandardCharsets.UTF_8);
		assertThat(rules).containsOnlyOnce("tabnit:dueInDays 30 .");
		java.util.function.UnaryOperator<String> off = text -> text.replace("tabnit:dueInDays 30 .",
				"tabnit:dueInDays 30 ;\n    tabnit:enabled false .");
		// 규칙 0002 를 꺼 두고, 규칙 0001 은 기한을 담을 수 없게 해 변동이 실패로 남게 한다 (아직 조치가 없는 변동이 필요하다).
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> off.apply(PackCopies.unstorableDueDate(text)));
		for (String[] first : FIRST) {
			upload(packId, first[0], "2026-01-01", pack.resolve("data/" + first[1]));
		}
		upload(packId, "guideline", "2026-03-01", pack.resolve("data/guideline-v2.csv"));
		List<String> failed = JsonPath.read(json(get("/api/v1/unprocessed-changes").param("packId", packId)),
				"$.changes[?(@.processing.status == 'FAILED')].changeEventId");
		assertThat(failed).isNotEmpty();

		// 규칙 0001 을 고친다. 규칙 0002 는 꺼 둔 채다.
		PackCopies.load(this.dataSource, this.temp, packId, off);
		this.mvc.perform(get("/api/v1/pack-definition").param("packId", packId).with(OFFICER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.rules[?(@.ruleNo == '0002')].enabled").value(false))
			.andExpect(jsonPath("$.rules[?(@.ruleNo == '0001')].enabled").value(true));
		List<Object> before = stored(packId);
		List<List<List<Object>>> previews = new ArrayList<>();
		int fromDisabled = 0;
		for (String eventId : failed) {
			// 끈 채로 돌리면 꺼 둔 규칙의 조치는 나오지 않는다. 꺼 둔 규칙이 몇인지는 알린다.
			String plain = simulate(eventId, OFFICER);
			assertThat(JsonPath.<Boolean>read(plain, "$.includeDisabled")).isFalse();
			assertThat(JsonPath.<Integer>read(plain, "$.disabledRuleCount")).isEqualTo(1);
			assertThat(JsonPath.<List<String>>read(plain, "$.actions[*].action.ruleNo")).doesNotContain("0002");
			assertThat(JsonPath.<List<Boolean>>read(plain, "$.actions[*].fromDisabledRule")).doesNotContain(true);

			// 켠 것으로 돌린다.
			String preview = this.mvc
				.perform(get("/api/v1/rule-simulation").param("changeEventId", eventId)
					.param("includeDisabled", "true")
					.with(OFFICER))
				.andExpect(status().isOk())
				.andReturn()
				.getResponse()
				.getContentAsString(StandardCharsets.UTF_8);
			assertThat(JsonPath.<String>read(preview, "$.outcome")).isEqualTo("WOULD_CREATE");
			assertThat(JsonPath.<Boolean>read(preview, "$.includeDisabled")).isTrue();
			// 꺼 둔 규칙에서 나온 조치만 그렇게 표시된다.
			assertThat(JsonPath.<List<String>>read(preview, "$.actions[?(@.fromDisabledRule == true)].action.ruleNo"))
				.allMatch("0002"::equals);
			assertThat(JsonPath.<List<String>>read(preview, "$.actions[?(@.fromDisabledRule == false)].action.ruleNo"))
				.doesNotContain("0002");
			fromDisabled += JsonPath.<List<Object>>read(preview, "$.actions[?(@.fromDisabledRule == true)]").size();
			previews.add(actionRows(preview, "$.actions[*].action"));
		}
		// 꺼 둔 규칙에서 나오는 조치가 하나는 있어야 이 시험에 뜻이 있다.
		assertThat(fromDisabled).isPositive();
		assertThat(stored(packId)).isEqualTo(before);

		// Pack 을 고쳐 규칙 0002 를 켜고, 관리자가 다시 처리한다.
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		this.mvc
			.perform(post("/api/v1/change-reprocessings").with(ADMIN)
				.with(csrf())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"packId\": \"" + packId + "\"}"))
			.andExpect(status().isOk());

		// 실제로 만들어진 조치가 미리 본 것과 같다.
		for (int i = 0; i < failed.size(); i++) {
			List<List<Object>> real = actionRows(json(get("/api/v1/actions").param("packId", packId)
				.param("changeEventId", failed.get(i))
				.param("limit", "200")), "$.actions[*]");
			assertThat(real).as("변동 %s", failed.get(i)).isEqualTo(previews.get(i));
		}
	}

	@Test
	void 꺼_둔_규칙은_판을_올려도_조치를_만들지_않는다() throws Exception {
		String packId = "rs-off";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text.replace("tabnit:dueInDays 30 .",
				"tabnit:dueInDays 30 ;\n    tabnit:enabled false ."));
		uploadScenario(packId, pack);

		String actions = json(get("/api/v1/actions").param("packId", packId).param("limit", "200"));

		assertThat(JsonPath.<List<String>>read(actions, "$.actions[*].ruleNo")).isNotEmpty().doesNotContain("0002");
		// 처리는 실패하지 않았다.
		assertThat(JsonPath.<List<Object>>read(json(get("/api/v1/unprocessed-changes").param("packId", packId)), "$.changes"))
			.isEmpty();
	}

	@Test
	void 켠_것으로_돌릴지는_true_나_false_로만_받는다() throws Exception {
		this.mvc
			.perform(get("/api/v1/rule-simulation").param("changeEventId", "rs-none|src|1|X")
				.param("includeDisabled", "yes")
				.with(OFFICER))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_INCLUDE_DISABLED"));
		// 켠 것으로 돌리려 했다는 것은 요청이 없는 변동으로 끝나도 감사 기록에 남는다.
		long before = this.audit.lastId();
		this.mvc
			.perform(get("/api/v1/rule-simulation").param("changeEventId", "rs-none|src|1|X")
				.param("includeDisabled", "true")
				.with(OFFICER))
			.andExpect(status().isNotFound());
		List<AuditRecord> rows = this.audit.after(before).stream().filter(row -> "simulateRules".equals(row.action())).toList();
		assertThat(rows).isNotEmpty().allSatisfy(row -> assertThat(row.target()).contains("includeDisabled=true"));
	}

	// ── 감사 기록, 잘못 부른 것 ──────────────────────────────────────────

	@Test
	void 돌려_본_것은_감사_기록에_남는다() throws Exception {
		String packId = "rs-audit";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		String eventId = uploadScenario(packId, pack).get(0);
		long before = this.audit.lastId();

		simulate(eventId, OFFICER);

		List<AuditRecord> rows = this.audit.after(before).stream().filter(row -> "simulateRules".equals(row.action())).toList();
		assertThat(rows).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.STARTED, AuditOutcome.SUCCESS);
		assertThat(rows.get(1).actor()).isEqualTo("rs-officer");
		assertThat(rows.get(1).target()).contains("changeEventId=" + eventId);
		assertThat(rows.get(1).detail()).contains("outcome=WOULD_CREATE");
	}

	@Test
	void 식별자가_없거나_없는_변동이면_거부하고_로그인해야_부른다() throws Exception {
		this.mvc.perform(get("/api/v1/rule-simulation").with(OFFICER))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_CHANGE_EVENT_ID"));
		this.mvc.perform(get("/api/v1/rule-simulation").param("changeEventId", " ").with(OFFICER))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_CHANGE_EVENT_ID"));
		this.mvc.perform(get("/api/v1/rule-simulation").param("changeEventId", "rs-none|src|1|X").with(OFFICER))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("CHANGE_EVENT_NOT_FOUND"));
		this.mvc.perform(get("/api/v1/rule-simulation").param("changeEventId", "a\u0000b").with(OFFICER))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("CHANGE_EVENT_NOT_FOUND"));
		this.mvc.perform(get("/api/v1/rule-simulation").param("changeEventId", "rs-none|src|1|X"))
			.andExpect(status().isUnauthorized());
	}

	// ── 도우미 ──────────────────────────────────────────────────────

	/** 처음 자료와 지침의 둘째 판을 올린다. 둘째 판에서 나온 변동 이벤트의 식별자를 돌려준다. */
	private List<String> uploadScenario(String packId, Path pack) throws Exception {
		for (String[] first : FIRST) {
			upload(packId, first[0], "2026-01-01", pack.resolve("data/" + first[1]));
		}
		String uploaded = upload(packId, "guideline", "2026-03-01", pack.resolve("data/guideline-v2.csv"));
		return JsonPath.read(uploaded, "$.changes[*].changeEventId");
	}

	private String simulate(String changeEventId, RequestPostProcessor who) throws Exception {
		return this.mvc.perform(get("/api/v1/rule-simulation").param("changeEventId", changeEventId).with(who))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
	}

	/**
	 * 조치마다 견줄 것: 식별자, 규칙, 문구, 우선순위, 기한, 대상, 근거. 만든 때는 뺀다 (돌려 본 때와 저장한 때는 다르다).
	 * 식별자 순으로 놓는다: 조치 목록은 기한 순이고 돌려 본 것은 엔진이 만든 차례(우선순위, 규칙 번호, 대상)라 차례가 다르다.
	 * 엔진의 차례가 실제로 만들 때와 같은 것은 rules 의 시험(ActionSimulationTest)이 본다.
	 */
	private static List<List<Object>> actionRows(String body, String path) {
		List<Map<String, Object>> actions = JsonPath.read(body, path);
		List<List<Object>> rows = new ArrayList<>();
		for (Map<String, Object> action : actions) {
			@SuppressWarnings("unchecked")
			Map<String, Object> basis = (Map<String, Object>) action.get("basis");
			rows.add(java.util.Arrays.asList(action.get("id"), action.get("changeEventId"), action.get("ruleNo"),
					action.get("ruleLabel"), action.get("actionText"), action.get("priority"), action.get("dueDate"),
					action.get("appliesTo"), action.get("target"), basis.get("entity"), basis.get("inputSourceId"),
					basis.get("editionNo"), basis.get("effectiveDate")));
		}
		rows.sort(java.util.Comparator.comparing(row -> (String) row.get(0)));
		return rows;
	}

	private String json(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) throws Exception {
		return this.mvc.perform(request.with(OFFICER))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
	}

	private String upload(String packId, String inputSourceId, String effectiveDate, Path file) throws Exception {
		return this.mvc
			.perform(multipart("/api/v1/editions")
				.file(new MockMultipartFile("file", file.getFileName().toString(), "text/csv", Files.readAllBytes(file)))
				.param("packId", packId)
				.param("inputSourceId", inputSourceId)
				.param("effectiveDate", effectiveDate)
				.with(OFFICER)
				.with(csrf()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
	}

	/** 그 Pack 의 조치, 조치의 이력, 영향 범위, 영향 대상의 수와, 변동 이벤트의 상태마다의 수. */
	private List<Object> stored(String packId) {
		JdbcTemplate jdbc = new JdbcTemplate(this.dataSource);
		return List.of(jdbc.queryForObject("select count(*) from action where pack_id = ?", Integer.class, packId),
				jdbc.queryForObject("select count(*) from action_history h join action a on a.id_hash = h.action_id_hash"
						+ " where a.pack_id = ?", Integer.class, packId),
				jdbc.queryForObject("select count(*) from impact_scope where pack_id = ?", Integer.class, packId),
				jdbc.queryForObject("select count(*) from impact_target t join impact_scope s"
						+ " on s.change_event_hash = t.change_event_hash where s.pack_id = ?", Integer.class, packId),
				jdbc.queryForList("select c.status || ':' || count(*) from change_event c join edition e on e.id = c.edition_id"
						+ " where e.pack_id = ? group by c.status order by c.status", String.class, packId));
	}

}
