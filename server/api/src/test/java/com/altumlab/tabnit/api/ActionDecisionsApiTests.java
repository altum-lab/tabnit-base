package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.rules.Action;
import com.altumlab.tabnit.rules.ActionDecision;
import com.altumlab.tabnit.rules.ActionRecords;
import com.altumlab.tabnit.rules.ActionStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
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
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * D-07 (서버 쪽): 확정과 보류의 API 와 조치 하나를 읽는 API 가 규격(docs/api/openapi.yaml 의 decideAction,
 * getAction)대로 답한다.
 *
 * <p>D7 7절: 확정하거나 보류하면 상태와 이력이 바뀐다. 누가 했는지와 언제 했는지는 요청에서 받지 않고 서버가 채운다.
 * 누가는 로그인한 사람의 아이디다.
 * 시험용 Pack 의 사본에 판을 올려 만든 조치를 쓴다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ActionDecisionsApiTests {

	/** 로그인한 사람. 이력의 "누가"에 이 아이디가 적힌다. */
	private static final String ACTOR = "dec-officer";

	/** 다른 담당자. 다른 사람이 먼저 바꾼 조치를 바꾸려는 경우에 쓴다. */
	private static final String OTHER = "dec-officer-2";

	private static final String[][] EDITIONS = { { "program", "program-v1.csv", "2026-01-01" },
			{ "guideline", "guideline-v1.csv", "2026-01-01" },
			{ "guideline-program", "guideline-program-v1.csv", "2026-01-01" },
			{ "partner-health", "partner-health-v1.csv", "2026-01-01" },
			{ "partner-private", "partner-private-v1.csv", "2026-01-01" }, { "team", "team-v1.csv", "2026-01-01" },
			{ "guideline", "guideline-v2.csv", "2026-03-01" } };

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	EditionProcessing processing;

	/** 서버의 시계. 확정한 때가 여기서 오는지 본다. */
	@Autowired
	java.time.Clock clock;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		// 모든 요청을 로그인한 사람의 것으로 보낸다. 위조 요청 방어의 토큰도 함께 싣는다.
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context)
			.apply(springSecurity())
			.defaultRequest(get("/").with(user(ACTOR).roles(TestRoles.OFFICER_NAMES)).with(csrf()))
			.build();
	}

	// ── 수용 기준: 확정하면 상태와 이력이 바뀐다 ────────────────────────

	@Test
	void 보류한_뒤_확정하면_상태가_바뀌고_이력에_서버가_채운_누가와_언제가_남는다() throws Exception {
		List<Action> actions = prepare("dec-flow");
		Action action = actions.get(0);
		ActionRecords records = new ActionRecords(this.dataSource);

		// 아직 아무도 바꾸지 않은 조치.
		this.mvc.perform(get("/api/v1/action").param("actionId", action.id()))
			.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith("application/json"))
			.andExpect(jsonPath("$.action.id").value(action.id()))
			.andExpect(jsonPath("$.action.status").value("PENDING"))
			.andExpect(jsonPath("$.action.ruleNo").value(action.ruleNo()))
			.andExpect(jsonPath("$.action.target.entityId").value(action.targetEntityId()))
			.andExpect(jsonPath("$.action.basis.entity.entityId").value(action.basisEntityId()))
			.andExpect(jsonPath("$.action.basis.entity.entityType").isString())
			.andExpect(jsonPath("$.history", hasSize(0)));

		Instant before = this.clock.instant().minusSeconds(1);
		// 요청에 누가와 언제를 넣어 보내도 쓰지 않는다.
		decide("""
				{ "actionId": %s, "decision": "HOLD", "expectedRevision": 0, "note": "담당 부서의 답을 기다린다",
				  "decidedBy": "남의 이름", "decidedAt": "2000-01-01T00:00:00Z" }
				""".formatted(json(action.id()))).andExpect(status().isOk())
			.andExpect(jsonPath("$.action.id").value(action.id()))
			.andExpect(jsonPath("$.action.status").value("ON_HOLD"))
			.andExpect(jsonPath("$.history", hasSize(1)))
			.andExpect(jsonPath("$.history[0].seq").value(1))
			.andExpect(jsonPath("$.history[0].fromStatus").value("PENDING"))
			.andExpect(jsonPath("$.history[0].toStatus").value("ON_HOLD"))
			.andExpect(jsonPath("$.history[0].decidedBy").value(ACTOR))
			.andExpect(jsonPath("$.history[0].note").value("담당 부서의 답을 기다린다"));
		// 저장된 이력의 누가는 본문에 적어 보낸 이름이 아니라 서버가 채운 값이다.
		assertThat(new ActionRecords(this.dataSource).history(action.id())).extracting(ActionDecision::decidedBy)
			.containsExactly(ACTOR);
		decide("""
				{ "actionId": %s, "decision": "CONFIRM", "expectedRevision": 1 }
				""".formatted(json(action.id()))).andExpect(status().isOk())
			.andExpect(jsonPath("$.action.status").value("CONFIRMED"))
			.andExpect(jsonPath("$.history", hasSize(2)))
			.andExpect(jsonPath("$.history[1].seq").value(2))
			.andExpect(jsonPath("$.history[1].fromStatus").value("ON_HOLD"))
			.andExpect(jsonPath("$.history[1].toStatus").value("CONFIRMED"))
			.andExpect(jsonPath("$.history[1].decidedBy").value(ACTOR))
			// 사유가 없으면 항목을 빼지 않고 null 로 적는다.
			.andExpect(jsonPath("$.history[1]").value(org.hamcrest.Matchers.hasKey("note")))
			.andExpect(jsonPath("$.history[1].note").value(nullValue()));
		Instant after = this.clock.instant().plusSeconds(1);

		// 저장된 것이 같다. 언제는 서버의 시각이다 (요청에 적은 2000년이 아니다).
		assertThat(records.find(action.id()).orElseThrow().status()).isEqualTo(ActionStatus.CONFIRMED);
		List<ActionDecision> history = records.history(action.id());
		assertThat(history).hasSize(2).allSatisfy(decision -> {
			assertThat(decision.decidedBy()).isEqualTo(ACTOR);
			assertThat(decision.decidedAt()).isBetween(before, after);
		});
		// 읽는 API 도 같은 것을 준다. 조치 목록의 상태도 바뀌어 있다.
		this.mvc.perform(get("/api/v1/action").param("actionId", action.id()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.action.status").value("CONFIRMED"))
			.andExpect(jsonPath("$.history[*].toStatus", org.hamcrest.Matchers.contains("ON_HOLD", "CONFIRMED")));
		this.mvc.perform(get("/api/v1/actions").param("packId", "dec-flow").param("status", "CONFIRMED"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.actions[0].id").value(action.id()));
		// 다른 조치는 그대로 대기다.
		assertThat(records.find(actions.get(1).id()).orElseThrow().status()).isEqualTo(ActionStatus.PENDING);
	}

	// ── 거부 ─────────────────────────────────────────────────────

	@Test
	void 갈_수_없는_바뀜은_409_로_지금의_상태와_마지막_이력을_알리고_아무것도_바꾸지_않는다() throws Exception {
		Action action = prepare("dec-conflict").get(0);
		String confirm = """
				{ "actionId": %s, "decision": "CONFIRM", "expectedRevision": 0, "note": "확인했다" }
				""".formatted(json(action.id()));
		decide(confirm).andExpect(status().isOk());

		// 다른 사람이 뒤에 보낸 것은 거부다. 같은 사람이 다시 보낸 것은 아래의 시험이 본다 (D2 AD-325).
		decideAs(OTHER, confirm).andExpect(status().isConflict())
			.andExpect(content().contentTypeCompatibleWith("application/problem+json"))
			.andExpect(jsonPath("$.status").value(409))
			.andExpect(jsonPath("$.code").value("ACTION_DECISION_CONFLICT"))
			.andExpect(jsonPath("$.title").value("지금은 할 수 없는 요청"))
			.andExpect(jsonPath("$.detail").isString())
			.andExpect(jsonPath("$.currentStatus").value("CONFIRMED"))
			.andExpect(jsonPath("$.lastDecision.seq").value(1))
			.andExpect(jsonPath("$.lastDecision.toStatus").value("CONFIRMED"))
			.andExpect(jsonPath("$.lastDecision.decidedBy").value(ACTOR))
			.andExpect(jsonPath("$.lastDecision.note").value("확인했다"))
			// 을은 바뀌기 전의 것을 봤다: 본 뒤에 바뀌었다고 알린다.
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("보신 뒤에 바뀌었습니다")));
		// 을이 지금의 것(확정)을 보고 같은 확정을 보내면 표의 까닭으로 거부한다. 성공으로 새지 않는다.
		decideAs(OTHER, """
				{ "actionId": %s, "decision": "CONFIRM", "expectedRevision": 1 }
				""".formatted(json(action.id()))).andExpect(status().isConflict())
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("완료, 보류 가운데 하나로")));
		// 확정은 완료나 보류로만 간다 (AD-447). 반려는 거부다.
		decide("""
				{ "actionId": %s, "decision": "REJECT", "expectedRevision": 1, "note": "할 필요가 없다" }
				""".formatted(json(action.id()))).andExpect(status().isConflict())
			.andExpect(jsonPath("$.currentStatus").value("CONFIRMED"))
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("완료, 보류 가운데 하나로")));

		assertThat(new ActionRecords(this.dataSource).history(action.id())).hasSize(1);

		// 보류된 조치를 다시 보류: 지금의 상태와 마지막 이력이 서로 맞는다. 사유 없는 확정의 note 는 null 로 남는다.
		Action other = new ActionRecords(this.dataSource).packActions("dec-conflict", ActionStatus.PENDING, null).get(0);
		String hold = """
				{ "actionId": %s, "decision": "HOLD", "expectedRevision": 0, "note": "미룬다" }
				""".formatted(json(other.id()));
		decide(hold).andExpect(status().isOk());
		decideAs(OTHER, hold).andExpect(status().isConflict())
			.andExpect(jsonPath("$.currentStatus").value("ON_HOLD"))
			.andExpect(jsonPath("$.lastDecision.toStatus").value("ON_HOLD"))
			// 문구에 조치의 식별자를 되돌려 담지 않는다.
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(other.id()))));
		decide("""
				{ "actionId": %s, "decision": "CONFIRM", "expectedRevision": 1 }
				""".formatted(json(other.id()))).andExpect(status().isOk());
		decide("""
				{ "actionId": %s, "decision": "WITHDRAW", "expectedRevision": 2, "note": "잘못 들어왔다" }
				""".formatted(json(other.id()))).andExpect(status().isConflict())
			.andExpect(jsonPath("$.currentStatus").value("CONFIRMED"))
			.andExpect(jsonPath("$.lastDecision.seq").value(2))
			.andExpect(jsonPath("$.lastDecision").value(org.hamcrest.Matchers.hasKey("note")))
			.andExpect(jsonPath("$.lastDecision.note").value(nullValue()));
	}

	// ── B-23 수용 기준: 상태 여섯과 전이의 표 (D2 AD-447) ────────────────────────

	@Test
	void 확정한_조치를_보류로_돌렸다가_다시_확정해_완료하고_그때마다_할_수_있는_일이_답에_온다() throws Exception {
		Action action = prepare("dec-states").get(0);
		this.mvc.perform(get("/api/v1/action").param("actionId", action.id()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.action.status").value("PENDING"))
			.andExpect(jsonPath("$.action.allowedDecisions").value(contains("CONFIRM", "HOLD", "REJECT", "WITHDRAW")));

		step(action, "CONFIRM", null).andExpect(jsonPath("$.action.status").value("CONFIRMED"))
			.andExpect(jsonPath("$.action.allowedDecisions").value(contains("COMPLETE", "HOLD")));
		stepAs(OTHER, action, "HOLD", "지금은 할 수 없어 미룬다").andExpect(jsonPath("$.action.status").value("ON_HOLD"))
			.andExpect(jsonPath("$.action.allowedDecisions").value(contains("CONFIRM", "REJECT", "WITHDRAW")));
		step(action, "CONFIRM", "다시 열렸다").andExpect(jsonPath("$.action.status").value("CONFIRMED"));
		step(action, "COMPLETE", null).andExpect(jsonPath("$.action.status").value("DONE"))
			.andExpect(jsonPath("$.action.allowedDecisions").isEmpty())
			// 모든 바뀜에 누가, 언제, 앞뒤, 사유가 남는다.
			.andExpect(jsonPath("$.history[*].seq").value(contains(1, 2, 3, 4)))
			.andExpect(jsonPath("$.history[*].fromStatus").value(contains("PENDING", "CONFIRMED", "ON_HOLD", "CONFIRMED")))
			.andExpect(jsonPath("$.history[*].toStatus").value(contains("CONFIRMED", "ON_HOLD", "CONFIRMED", "DONE")))
			.andExpect(jsonPath("$.history[*].decidedBy").value(contains(ACTOR, OTHER, ACTOR, ACTOR)))
			.andExpect(jsonPath("$.history[1].note").value("지금은 할 수 없어 미룬다"))
			.andExpect(jsonPath("$.history[3].decidedAt").isString());

		// 끝난 조치는 무엇으로도 바꿀 수 없다.
		for (String decision : List.of("CONFIRM", "COMPLETE", "HOLD", "REJECT", "WITHDRAW")) {
			stepAs(OTHER, action, decision, "늦었다").andExpect(status().isConflict())
				.andExpect(jsonPath("$.currentStatus").value("DONE"))
				.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("완료 상태의 조치는 바꿀 수 없습니다")));
		}
		assertThat(new ActionRecords(this.dataSource).history(action.id())).hasSize(4);
		// 목록에서도 그 상태로 걸러지고 할 수 있는 일이 온다.
		this.mvc.perform(get("/api/v1/actions").param("packId", "dec-states").param("status", "DONE"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.actions[0].id").value(action.id()))
			.andExpect(jsonPath("$.actions[0].allowedDecisions").isEmpty());
	}

	@Test
	void 반려와_철회는_사유가_있어야_하고_하고_나면_끝이다() throws Exception {
		List<Action> actions = prepare("dec-ends");
		Action rejected = actions.get(0);
		Action withdrawn = actions.get(1);

		for (String decision : List.of("REJECT", "WITHDRAW")) {
			expectProblem(step(rejected, decision, null), 400, "INVALID_NOTE", "note");
			expectProblem(step(rejected, decision, "  "), 400, "INVALID_NOTE", "note");
		}
		assertThat(new ActionRecords(this.dataSource).history(rejected.id())).isEmpty();

		step(rejected, "REJECT", "이미 처리한 대상이다").andExpect(status().isOk())
			.andExpect(jsonPath("$.action.status").value("REJECTED"))
			.andExpect(jsonPath("$.action.allowedDecisions").isEmpty())
			.andExpect(jsonPath("$.history[0].note").value("이미 처리한 대상이다"));
		// 보류한 것도 철회할 수 있다.
		step(withdrawn, "HOLD", "확인 중").andExpect(status().isOk());
		stepAs(OTHER, withdrawn, "WITHDRAW", "판이 잘못 올라왔다").andExpect(status().isOk())
			.andExpect(jsonPath("$.action.status").value("WITHDRAWN"))
			.andExpect(jsonPath("$.history[1].fromStatus").value("ON_HOLD"));
		// 끝이다. 같은 사람이 같은 것을 다시 보낸 것만 성공으로 답하고 이력은 늘지 않는다 (AD-325).
		stepAs(OTHER, withdrawn, "WITHDRAW", "판이 잘못 올라왔다").andExpect(status().isOk())
			.andExpect(jsonPath("$.history.length()").value(2));
		step(withdrawn, "CONFIRM", null).andExpect(status().isConflict()).andExpect(jsonPath("$.currentStatus").value("WITHDRAWN"));
		step(rejected, "CONFIRM", null).andExpect(status().isConflict()).andExpect(jsonPath("$.currentStatus").value("REJECTED"));
		// 무엇을 할지의 값이 틀리면 받는 값 다섯을 알린다.
		expectProblem(step(rejected, "CANCEL", "x"), 400, "INVALID_DECISION", "decision")
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("WITHDRAW")));
		this.mvc.perform(get("/api/v1/actions").param("packId", "dec-ends").param("status", "CANCELLED"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("WITHDRAWN")));
	}

	private ResultActions step(Action action, String decision, String note) throws Exception {
		return decide(body(action, decision, note));
	}

	private ResultActions stepAs(String loginId, Action action, String decision, String note) throws Exception {
		return decideAs(loginId, body(action, decision, note));
	}

	/** 지금의 조치를 본 사람이 보내는 요청. 본 것(expectedRevision)은 저장소에서 읽은 지금의 바뀐 횟수다. */
	private String body(Action action, String decision, String note) {
		return body(action, decision, new ActionRecords(this.dataSource).find(action.id()).orElseThrow().revision(), note);
	}

	private static String body(Action action, String decision, Integer seen, String note) {
		return "{ \"actionId\": %s, \"decision\": %s, \"expectedRevision\": %s, \"note\": %s }".formatted(json(action.id()),
				json(decision), seen, note == null ? "null" : json(note));
	}

	// ── B-24 수용 기준: 본 뒤에 조치가 바뀌었으면 바꾸지 않는다 (D2 AD-449) ────────────────

	@Test
	void 늦게_다시_온_요청은_남이_바꾼_것을_되돌리지_못하고_409_로_지금의_상태를_알린다() throws Exception {
		Action action = prepare("dec-seen").get(0);
		this.mvc.perform(get("/api/v1/action").param("actionId", action.id())).andExpect(jsonPath("$.action.revision").value(0));
		// 갑이 한 번도 안 바뀐 조치를 보고 보류했다. 을이 그것을 보고 확정했다.
		String held = body(action, "HOLD", 0, "기다린다");
		decide(held).andExpect(status().isOk()).andExpect(jsonPath("$.action.revision").value(1));
		decideAs(OTHER, body(action, "CONFIRM", 1, null)).andExpect(status().isOk())
			.andExpect(jsonPath("$.action.revision").value(2));

		// 갑의 보류가 늦게 다시 온다. 확정 → 보류는 표에 있는 바뀜이지만 하지 않는다.
		decide(held).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ACTION_DECISION_CONFLICT"))
			.andExpect(jsonPath("$.currentStatus").value("CONFIRMED"))
			.andExpect(jsonPath("$.lastDecision.decidedBy").value(OTHER))
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("보신 뒤에 바뀌었습니다")))
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(action.id()))));
		assertThat(new ActionRecords(this.dataSource).history(action.id())).hasSize(2);

		// 갑이 지금의 것(확정, 2번 바뀜)을 보고 보류로 돌린다. 을이 다시 확정한다. 갑의 그 보류가 늦게 다시 온다:
		// 갑이 본 상태도 지금의 상태도 확정이지만 그 사이에 바뀌었다. 을의 확정을 되돌리지 않는다.
		String heldAgain = body(action, "HOLD", 2, "다시 미룬다");
		decide(heldAgain).andExpect(status().isOk()).andExpect(jsonPath("$.action.status").value("ON_HOLD"));
		// 같은 사람이 그 요청을 그대로 다시 보낸 것은 성공이고 이력은 늘지 않는다 (AD-325).
		decide(heldAgain).andExpect(status().isOk()).andExpect(jsonPath("$.history.length()").value(3));
		decideAs(OTHER, body(action, "CONFIRM", 3, null)).andExpect(status().isOk());
		decide(heldAgain).andExpect(status().isConflict())
			.andExpect(jsonPath("$.currentStatus").value("CONFIRMED"))
			.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("보신 뒤에 바뀌었습니다")));
		// 끝나는 바뀜도 옛것을 본 채로는 못 한다.
		decide(body(action, "COMPLETE", 2, null)).andExpect(status().isConflict());
		assertThat(new ActionRecords(this.dataSource).history(action.id())).hasSize(4);
		assertThat(new ActionRecords(this.dataSource).find(action.id()).orElseThrow().status()).isEqualTo(ActionStatus.CONFIRMED);
		// 목록에도 바뀐 횟수가 온다.
		this.mvc.perform(get("/api/v1/actions").param("packId", "dec-seen").param("status", "CONFIRMED"))
			.andExpect(jsonPath("$.actions[0].revision").value(4));
	}

	@Test
	void 본_횟수가_없거나_틀리면_400_이고_아무것도_바뀌지_않는다() throws Exception {
		Action action = prepare("dec-seen-input").get(0);
		String id = json(action.id());

		expectProblem(decide("{ \"actionId\": " + id + ", \"decision\": \"CONFIRM\" }"), 400, "MISSING_EXPECTED_REVISION",
				"expectedRevision");
		expectProblem(decide(body(action, "CONFIRM", (Integer) null, null)), 400, "MISSING_EXPECTED_REVISION", "expectedRevision");
		for (String wrong : List.of("-1", "\"0\"", "0.5", "true", "99999999999", "\"PENDING\"")) {
			expectProblem(decide("{ \"actionId\": " + id + ", \"decision\": \"CONFIRM\", \"expectedRevision\": " + wrong + " }"),
					400, "INVALID_EXPECTED_REVISION", "expectedRevision");
		}
		// 있지도 않은 앞날의 횟수를 보냈다: 본 것이 지금의 것이 아니다.
		decide(body(action, "CONFIRM", 7, null)).andExpect(status().isConflict());
		assertThat(new ActionRecords(this.dataSource).history(action.id())).isEmpty();
	}

	// ── 틀린 요청 ──────────────────────────────────────────────────

	@Test
	void 틀린_요청은_어느_항목인지_알리고_아무것도_바꾸지_않는다() throws Exception {
		Action action = prepare("dec-bad").get(0);
		String id = json(action.id());

		expectProblem(decide("이것은 JSON 이 아니다"), 400, "INVALID_BODY", null);
		expectProblem(decide(""), 400, "INVALID_BODY", null);
		// JSON 이지만 항목을 담은 객체가 아닌 본문.
		for (String notObject : List.of("null", "[]", "\"글자\"", "12")) {
			expectProblem(decide(notObject), 400, "INVALID_BODY", null)
				.andExpect(jsonPath("$.detail").value("요청의 본문을 읽지 못했습니다. 항목을 담은 JSON 객체로 적어 다시 보내세요."));
		}
		// 항목의 형식이 글자가 아니면 글자로 바꿔 받지 않는다.
		expectProblem(decide("{ \"actionId\": 12, \"decision\": \"CONFIRM\", \"expectedRevision\": 0 }"), 400, "INVALID_ACTION_ID", "actionId");
		expectProblem(decide("{ \"actionId\": " + id + ", \"decision\": 1 }"), 400, "INVALID_DECISION", "decision");
		expectProblem(decide("{ \"actionId\": " + id + ", \"decision\": \"HOLD\", \"expectedRevision\": 0, \"note\": true }"), 400, "INVALID_NOTE",
				"note");
		expectProblem(decide("{ \"actionId\": " + id + ", \"decision\": \"CONFIRM\", \"expectedRevision\": 0, \"note\": 123 }"), 400, "INVALID_NOTE",
				"note");
		expectProblem(decide("{ \"actionId\": " + id + ", \"decision\": \"CONFIRM\", \"expectedRevision\": 0, \"note\": {} }"), 400, "INVALID_NOTE",
				"note");
		// 공백뿐인 사유도 한도를 넘으면 받지 않는다.
		expectProblem(decide("{ \"actionId\": " + id + ", \"decision\": \"CONFIRM\", \"expectedRevision\": 0, \"note\": \"" + " ".repeat(1001) + "\" }"),
				400, "INVALID_NOTE", "note");
		expectProblem(decide("{ \"decision\": \"CONFIRM\", \"expectedRevision\": 0 }"), 400, "MISSING_ACTION_ID", "actionId");
		expectProblem(decide("{ \"actionId\": \"\", \"decision\": \"CONFIRM\", \"expectedRevision\": 0 }"), 400, "MISSING_ACTION_ID", "actionId");
		expectProblem(decide("{ \"actionId\": \"a\\u0000\", \"decision\": \"CONFIRM\", \"expectedRevision\": 0 }"), 400, "INVALID_ACTION_ID", "actionId");
		expectProblem(decide("{ \"actionId\": " + id + " }"), 400, "MISSING_DECISION", "decision");
		expectProblem(decide("{ \"actionId\": " + id + ", \"decision\": \"confirm\", \"expectedRevision\": 0 }"), 400, "INVALID_DECISION", "decision");
		expectProblem(decide("{ \"actionId\": " + id + ", \"decision\": \"REOPEN\", \"expectedRevision\": 0 }"), 400, "INVALID_DECISION", "decision");
		// 보류에는 사유가 반드시 있어야 한다. 눈에 보이는 글자가 없는 사유도 없는 것이다.
		expectProblem(decide("{ \"actionId\": " + id + ", \"decision\": \"HOLD\", \"expectedRevision\": 0 }"), 400, "INVALID_NOTE", "note");
		expectProblem(decide("{ \"actionId\": " + id + ", \"decision\": \"HOLD\", \"expectedRevision\": 0, \"note\": \" \\n\\u00A0\" }"), 400,
				"INVALID_NOTE", "note");
		expectProblem(decide("{ \"actionId\": " + id + ", \"decision\": \"CONFIRM\", \"expectedRevision\": 0, \"note\": \"" + "가".repeat(1001) + "\" }"),
				400, "INVALID_NOTE", "note");
		expectProblem(decide("{ \"actionId\": \"dec-없는 조치\", \"decision\": \"CONFIRM\", \"expectedRevision\": 0 }"), 404, "ACTION_NOT_FOUND",
				"actionId");

		expectProblem(this.mvc.perform(get("/api/v1/action")), 400, "MISSING_ACTION_ID", "actionId");
		expectProblem(this.mvc.perform(get("/api/v1/action").param("actionId", "")), 400, "MISSING_ACTION_ID", "actionId");
		expectProblem(this.mvc.perform(get("/api/v1/action").param("actionId", "a\u0000")), 400, "INVALID_ACTION_ID",
				"actionId");
		expectProblem(this.mvc.perform(get("/api/v1/action").param("actionId", "dec-없는 조치")), 404, "ACTION_NOT_FOUND",
				"actionId");

		ActionRecords records = new ActionRecords(this.dataSource);
		assertThat(records.find(action.id()).orElseThrow().status()).isEqualTo(ActionStatus.PENDING);
		assertThat(records.history(action.id())).isEmpty();
	}

	// ── 도우미 ──────────────────────────────────────────────────

	@Test
	void 같은_사람이_같은_요청을_다시_보내면_성공으로_답하고_이력은_늘지_않는다() throws Exception {
		Action action = prepare("dec-again").get(0);
		String confirm = """
				{ "actionId": %s, "decision": "CONFIRM", "expectedRevision": 0, "note": "확인했다" }
				""".formatted(json(action.id()));
		decide(confirm).andExpect(status().isOk());

		// 응답을 받지 못해 다시 누른 것이다. 성공한 일이 실패로 보이지 않는다 (D2 AD-325).
		decide("""
				{ "actionId": %s, "decision": "CONFIRM", "expectedRevision": 0, "note": "다시 누름" }
				""".formatted(json(action.id()))).andExpect(status().isOk())
			.andExpect(jsonPath("$.action.status").value("CONFIRMED"))
			.andExpect(jsonPath("$.history", hasSize(1)))
			.andExpect(jsonPath("$.history[0].decidedBy").value(ACTOR))
			.andExpect(jsonPath("$.history[0].note").value("확인했다"));

		assertThat(new ActionRecords(this.dataSource).history(action.id())).hasSize(1);
	}

	private ResultActions decideAs(String loginId, String body) throws Exception {
		return this.mvc.perform(post("/api/v1/action-decisions").with(user(loginId).roles(TestRoles.OFFICER_NAMES))
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	private ResultActions decide(String body) throws Exception {
		return this.mvc.perform(post("/api/v1/action-decisions").contentType(MediaType.APPLICATION_JSON).content(body));
	}

	/** 시험용 Pack 의 사본에 판을 차례로 올려 조치를 만든다. 대기인 조치 둘 이상을 돌려준다. */
	private List<Action> prepare(String packId) throws Exception {
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		for (String[] edition : EDITIONS) {
			this.processing.submit(packId, edition[0], edition[1], Files.readAllBytes(pack.resolve("data/" + edition[1])),
					LocalDate.parse(edition[2]));
		}
		List<Action> actions = new ActionRecords(this.dataSource).packActions(packId, null, null);
		assertThat(actions).hasSizeGreaterThan(1);
		return actions;
	}

	/** JSON 의 글자 값으로 적는다. 조치의 식별자에는 역슬래시와 세로 막대가 들어 있다. */
	private static String json(String text) {
		return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
	}

	private static ResultActions expectProblem(ResultActions result, int status, String code, String field)
			throws Exception {
		result.andExpect(status().is(status))
			.andExpect(content().contentTypeCompatibleWith("application/problem+json"))
			.andExpect(jsonPath("$.status").value(status))
			.andExpect(jsonPath("$.code").value(code))
			.andExpect(jsonPath("$.detail").isString());
		if (field != null) {
			result.andExpect(jsonPath("$.field").value(field));
		}
		return result;
	}
}
