package com.altumlab.tabnit.api;

import com.altumlab.tabnit.assist.AssistModel;
import com.altumlab.tabnit.assist.Assistant;
import com.altumlab.tabnit.assist.ModelUnavailableException;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * AI 도우미 (규격의 askAssistant. 기능 7-2 ~ 7-4, D7 10-2절, D2 AD-618, AD-622, AD-623, 카드 N-03).
 *
 * <p>화면에서 받은 물음 하나를 설치 설정의 모델에 묻는다. 모델이 청한 자료는 <b>묻는 사람의 권한으로, 화면이 부르는 조회와
 * 같은 코드로</b> 읽어 건넨다: 그 사람이 화면에서 볼 수 없는 것은 모델도 받지 못한다. <b>읽기만 한다</b>: 바꾸는 도구가 없다.
 * 가릴 속성의 값은 그 권한이 있는 사람의 물음에서도 가린 채로 건넨다 (설치 설정으로 연 설치만 그대로 건넨다).
 *
 * <p>답은 줄마다 JSON 하나인 흐름이다 (application/x-ndjson): 읽는 동안 무엇을 읽는지를 한 줄씩 보내고, 마지막 줄이 답이거나
 * 실패다. 대화를 저장하지 않는다. 감사 기록에는 어느 화면에서 물었고 무엇을 읽었는지만 남긴다: 물음과 답의 글은 남기지 않는다.
 */
@RestController
class AssistantController {

	private static final Logger log = LoggerFactory.getLogger(AssistantController.class);

	static final String PATH = "/api/v1/assistant-answers";

	/** 물음과 앞의 대화의 한도. */
	static final int MAX_QUESTION_CHARS = 2000;

	static final int MAX_HISTORY_TURNS = 20;

	static final int MAX_HISTORY_CHARS = 8000;

	/** 답의 끝에서 이어서 물을 것으로 읽는 줄의 머리. 지침이 모델에게 이렇게 적으라고 한다. */
	static final String FOLLOW_UP_MARK = "→";

	private static final int MAX_FOLLOW_UPS = 3;

	/** 읽은 것이 없는 답에 붙이는 알림. 모델의 글을 고치지 않고 곁에 싣는다. */
	static final String NOTHING_READ = "제품의 자료를 읽지 않고 한 답입니다. 자료에 근거한 답이 아닙니다.";

	/**
	 * 규격의 AssistantQuestion.
	 *
	 * @param screen 묻는 화면의 이름 (화면의 주소의 이름)
	 * @param focusId 그 화면에서 열어 둔 것의 식별자 (조치 화면이면 조치). 없으면 null
	 * @param history 앞의 대화. 화면이 들고 있다가 함께 보낸다 (서버는 저장하지 않는다)
	 */
	record Question(String screen, String packId, String asOf, String focusId, List<Said> history, String question) {
	}

	/** 앞의 대화의 한 마디. role 은 user (사람)이거나 assistant (AI 도우미)다. */
	record Said(String role, String content) {
	}

	/**
	 * 화면 하나에서 쓰는 도구 하나.
	 *
	 * @param reading 읽는 동안 화면에 보일 말
	 * @param kind 근거의 갈래. 화면이 그 화면으로 가는 길을 만든다
	 * @param idArgument 근거의 식별자가 되는 인자의 이름. 목록을 읽는 도구면 null
	 * @param call 인자로 부르는 것. 화면이 부르는 API 와 같은 코드다
	 */
	private record Tool(AssistModel.ToolSpec spec, String reading, String kind, String idArgument,
			Function<Map<String, String>, Object> call) {
	}

	private final AssistantSlot slot;

	private final ObjectMapper json;

	private final Clock clock;

	/** 화면의 이름마다 쓰는 도구. 적힌 차례다. */
	private final Map<String, List<Tool>> tools;

	/** 화면의 이름마다 모델에게 알려 주는 그 화면의 설명. */
	private final Map<String, String> screens;

	AssistantController(AssistantSlot slot, ObjectMapper json, Clock clock, ActionsController actions, ActionDecisionsController decisions,
			ChangeEventsController changes, PacksController packs) {
		this.slot = slot;
		this.json = json;
		this.clock = clock;
		String paging = "건너뛸 수 (기본 0)";
		String limit = "받을 수의 한도 (기본은 서버가 정한다)";
		List<Tool> actionTools = List.of(
				new Tool(new AssistModel.ToolSpec("get_action", "조치 하나: 할 일의 글, 기한, 우선순위, 상태, 담당자, 대상 개체, 근거 (어느 변동, 어느"
						+ " 규칙, 따라간 경로), 확정과 배정의 이력.", ordered("actionId", "조치의 식별자"), List.of("actionId")), "조치를 읽는 중", "action",
						"actionId", a -> decisions.get(a.get("actionId"))),
				new Tool(new AssistModel.ToolSpec("list_actions", "Pack 의 조치의 목록. 순서는 서버가 정한 것이다 (우선순위와 기한): 다시 줄 세우지"
						+ " 않는다. total 이 거른 전체의 수다.",
						ordered("packId", "Pack 의 식별자", "status", "상태로 거른다 (조치의 status 에 나오는 값)", "assignee", "담당자의 로그인 이름으로 거른다",
								"changeEventId", "변동 이벤트로 거른다", "ruleNo", "규칙의 번호로 거른다", "offset", paging, "limit", limit),
						List.of("packId")), "조치의 목록을 읽는 중", "actions", null,
						a -> actions.list(a.get("packId"), a.get("status"), a.get("changeEventId"), a.get("assignee"), null, a.get("ruleNo"),
								a.get("offset"), a.get("limit"))),
				new Tool(new AssistModel.ToolSpec("get_impact_scope", "변동 이벤트 하나의 영향 범위: 엔진이 계산한 영향 대상과, 대상마다 따라간"
						+ " 경로. entityId 를 주면 그 대상 하나만 본다.",
						ordered("changeEventId", "변동 이벤트의 식별자", "entityId", "영향 대상의 개체의 식별자", "offset", paging, "limit", limit),
						List.of("changeEventId")), "영향 범위를 읽는 중", "impactScope", "changeEventId",
						a -> actions.impactScope(a.get("changeEventId"), a.get("entityId"), a.get("offset"), a.get("limit"))),
				new Tool(new AssistModel.ToolSpec("list_change_events", "Pack 의 변동 이벤트의 목록 (어느 판에서 무엇이 바뀌었는가).",
						ordered("packId", "Pack 의 식별자", "status", "처리 상태로 거른다", "offset", paging, "limit", limit), List.of("packId")),
						"변동을 읽는 중", "changeEvents", null,
						a -> changes.list(a.get("packId"), a.get("status"), a.get("offset"), a.get("limit"))),
				new Tool(new AssistModel.ToolSpec("get_rule", "Pack 의 규칙 하나의 정의: 언제 (변동의 종류, 조건) 누구에게 (대상) 무엇을 (할 일)"
						+ " 만드는가, 우선순위, 기한의 셈 (dueInDays 와 기준).",
						ordered("packId", "Pack 의 식별자", "ruleNo", "규칙의 번호"), List.of("packId", "ruleNo")), "규칙을 읽는 중", "rule", "ruleNo",
						a -> packs.definition(a.get("packId")).rules().stream().filter(rule -> rule.ruleNo().equals(a.get("ruleNo")))
							.findFirst()
							.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "RULE_NOT_FOUND", "ruleNo",
									"그 번호의 규칙이 이 Pack 에 없습니다."))));
		Map<String, List<Tool>> byScreen = new LinkedHashMap<>();
		byScreen.put("actions", actionTools);
		this.tools = Map.copyOf(byScreen);
		this.screens = Map.of("actions", "조치 화면: 변동에서 규칙이 만든 조치 (해야 할 일)의 목록과, 조치 하나의 근거와 이력을 보고 확정, 완료, 반려를 하는"
				+ " 화면이다.");
	}

	private static Map<String, String> ordered(String... pairs) {
		Map<String, String> map = new LinkedHashMap<>();
		for (int i = 0; i < pairs.length; i += 2) {
			map.put(pairs[i], pairs[i + 1]);
		}
		return map;
	}

	@PostMapping(path = PATH, produces = "application/x-ndjson")
	@Audited(action = "askAssistant")
	void ask(@RequestBody(required = false) Question body, Authentication authentication, HttpServletResponse response)
			throws IOException {
		// 꺼져 있으면 (기본) 이 주소는 404 다.
		this.slot.required();
		Question asked = validated(body);
		List<Tool> offered = this.tools.get(asked.screen());
		Map<String, Tool> byName = new LinkedHashMap<>();
		offered.forEach(tool -> byName.put(tool.spec().name(), tool));
		AuditTrail.detail("screen", asked.screen());
		AuditTrail.target("packId", asked.packId());
		AuditTrail.detail("model", this.slot.model().chatModel());

		// 여기부터 답은 줄마다 JSON 하나다. 상태는 200 으로 정해진다: 그 뒤의 실패는 마지막 줄로 알린다.
		response.setStatus(HttpStatus.OK.value());
		response.setContentType("application/x-ndjson");
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.setHeader("Cache-Control", "no-store");
		// 앞에 프록시가 있어도 모아 두지 않고 줄마다 넘기게 한다.
		response.setHeader("X-Accel-Buffering", "no");
		OutputStream out = response.getOutputStream();

		Instant deadline = this.clock.instant().plus(this.slot.timeout());
		List<AssistModel.Turn> history = new ArrayList<>();
		for (Said said : asked.history()) {
			history.add("user".equals(said.role()) ? AssistModel.Turn.user(said.content())
					: AssistModel.Turn.assistant(said.content(), List.of()));
		}
		List<String> read = new ArrayList<>();
		Assistant.Answer answer;
		try {
			answer = Assistant.answer(this.slot.model(), instructions(asked, authentication.getName()), history, asked.question(),
					offered.stream().map(Tool::spec).toList(), (name, arguments) -> read(byName.get(name), arguments, read),
					(name, arguments) -> line(out, this.json.createObjectNode().put("type", "reading").put("tool", name).put("label",
							byName.get(name).reading())),
					this.slot.maxReads(), () -> !this.clock.instant().isBefore(deadline));
		}
		catch (ModelUnavailableException e) {
			AuditTrail.detail("read", String.join(",", read));
			AuditTrail.detail("modelFailure", e.reason().name());
			try {
				line(out, this.json.createObjectNode().put("type", "failed").put("code", "ASSISTANT_MODEL_UNAVAILABLE").put("message",
						"모델이 답하지 않았거나 읽을 수 없는 답을 줬습니다 (" + e.getMessage() + "). 잠시 뒤 다시 묻거나 서버를 운영하는 사람에게 모델의"
								+ " 연결을 확인해 달라고 하세요."));
			}
			catch (UncheckedIOException gone) {
				// 화면이 이미 끊었다: 알릴 곳이 없다.
				AuditTrail.detail("outcome", "abandoned");
			}
			return;
		}
		catch (UncheckedIOException e) {
			// 화면이 기다리다 끊었다 (그만두기). 남길 것만 남기고 끝낸다.
			AuditTrail.detail("read", String.join(",", read));
			AuditTrail.detail("outcome", "abandoned");
			return;
		}
		AuditTrail.detail("read", String.join(",", read));
		AuditTrail.detail("cutShort", String.valueOf(answer.cutShort()));

		ObjectNode last = this.json.createObjectNode().put("type", "answer");
		Split split = split(answer.text());
		last.put("text", split.text());
		ArrayNode followUps = last.putArray("followUps");
		split.followUps().forEach(followUps::add);
		ArrayNode sources = last.putArray("sources");
		for (Assistant.Read one : answer.reads()) {
			Tool tool = byName.get(one.tool());
			ObjectNode source = sources.addObject().put("kind", tool.kind());
			String id = tool.idArgument() == null ? null : one.arguments().get(tool.idArgument());
			if (id == null) {
				source.putNull("id");
			}
			else {
				source.put("id", id);
			}
			String pack = one.arguments().get("packId");
			source.put("packId", pack == null ? asked.packId() : pack);
			source.put("label", tool.reading().replace("를 읽는 중", "").replace("을 읽는 중", "") + (id == null ? "" : " " + id));
			source.put("refused", one.refused());
		}
		last.put("cutShort", answer.cutShort());
		last.put("modelName", this.slot.model().chatModel());
		if (answer.reads().stream().allMatch(Assistant.Read::refused)) {
			last.put("notice", NOTHING_READ);
		}
		else {
			last.putNull("notice");
		}
		try {
			line(out, last);
		}
		catch (UncheckedIOException e) {
			AuditTrail.detail("outcome", "abandoned");
		}
	}

	/** 도구 하나를 묻는 사람의 권한으로 부른다. 화면의 API 가 거부하는 것은 모델에 까닭으로 건넨다. */
	private String read(Tool tool, Map<String, String> arguments, List<String> read) {
		// 감사 기록에는 도구와 식별자만 남긴다 (거르는 값의 글은 남기지 않는다).
		String id = tool.idArgument() == null ? null : arguments.get(tool.idArgument());
		read.add(id == null ? tool.spec().name() : tool.spec().name() + ":" + id);
		try {
			// 그 조회가 알리는 대상과 세부는 이 요청의 감사 기록에 섞지 않는다.
			Object answer = AuditTrail.keeping(() -> this.slot.allowSensitive() ? tool.call().apply(arguments)
					: Masking.withheld(() -> tool.call().apply(arguments)));
			return this.json.writeValueAsString(answer);
		}
		catch (ApiProblemException e) {
			throw new Assistant.RefusedException(e.code() + ": " + e.getMessage());
		}
		catch (com.altumlab.tabnit.core.EntityNotFoundException e) {
			throw new Assistant.RefusedException("ENTITY_NOT_FOUND: " + e.getMessage());
		}
		catch (RuntimeException e) {
			if (e instanceof Assistant.RefusedException || e instanceof ModelUnavailableException) {
				throw e;
			}
			log.error("AI 도우미의 도구 {} 를 부르다 오류가 났습니다.", tool.spec().name(), e);
			throw new Assistant.RefusedException("서버의 오류로 읽지 못했습니다.");
		}
	}

	private void line(OutputStream out, ObjectNode event) {
		try {
			out.write((this.json.writeValueAsString(event) + "\n").getBytes(StandardCharsets.UTF_8));
			out.flush();
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** 답의 글과, 그 끝에 모델이 적은 이어서 물을 것. */
	record Split(String text, List<String> followUps) {
	}

	/** 답의 끝의 "→ " 로 시작하는 줄들을 이어서 물을 것으로 떼어 낸다. 없으면 글 그대로다. */
	static Split split(String text) {
		List<String> lines = new ArrayList<>(List.of(text.strip().split("\n", -1)));
		List<String> followUps = new ArrayList<>();
		while (!lines.isEmpty()) {
			String last = lines.get(lines.size() - 1).strip();
			if (last.isEmpty() && !followUps.isEmpty()) {
				lines.remove(lines.size() - 1);
				continue;
			}
			if (!last.startsWith(FOLLOW_UP_MARK)) {
				break;
			}
			String one = last.substring(FOLLOW_UP_MARK.length()).strip();
			if (!one.isEmpty()) {
				followUps.add(0, one);
			}
			lines.remove(lines.size() - 1);
		}
		if (lines.isEmpty()) {
			// 이어서 물을 것만 적은 답이다: 떼어 내지 않고 글 그대로 준다.
			return new Split(text.strip(), List.of());
		}
		return new Split(String.join("\n", lines).strip(),
				List.copyOf(followUps.subList(0, Math.min(MAX_FOLLOW_UPS, followUps.size()))));
	}

	/** 모델에게 주는 지침. 화면의 설명, 지금 보는 것, 지킬 것. */
	static String instructions(Question asked, String loginId, String screen) {
		StringBuilder text = new StringBuilder();
		text.append("당신은 Tabnit Base 의 AI 도우미입니다. Tabnit Base 는 문서나 규정이 바뀌면 (변동) 그 영향이 닿는 대상을 관계를 따라 찾고"
				+ " (영향 범위) 규칙으로 해야 할 일 (조치)을 만들어 담당자가 확정하게 하는 제품입니다. 영향 범위와 조치는 제품의 엔진이 계산한"
				+ " 것입니다: 당신은 그것을 읽어 설명합니다.\n\n");
		text.append("지킬 것:\n");
		text.append("1. 제품의 자료에 대한 물음에는 도구로 읽은 것으로만 답합니다. 수, 날짜, 식별자, 이름은 읽은 자료에 있는 것만 씁니다. 짐작으로"
				+ " 채우지 않습니다.\n");
		text.append("2. 읽은 자료에 답이 없으면 \"제품의 자료에서 찾지 못했습니다\"라고 하고, 무엇을 찾지 못했는지 말합니다.\n");
		text.append("3. 목록의 순서와 수는 도구가 준 그대로 씁니다. 다시 줄 세우거나 세지 않습니다.\n");
		text.append("4. 읽기만 합니다. 조치를 확정하거나 자료를 바꾸는 일은 사람이 화면에서 합니다: 청을 받으면 어느 화면에서 하는지 알려 줍니다.\n");
		text.append("5. \"가린 값\"으로 온 것은 보여 줄 수 없는 값입니다. 짐작하지 않습니다.\n");
		text.append("6. 한국어로, 짧고 분명하게 답합니다. 식별자는 그대로 적습니다.\n");
		text.append("7. 답의 맨 끝에, 이어서 물을 만한 것 두 개를 한 줄에 하나씩 \"").append(FOLLOW_UP_MARK).append(" \" 로 시작해 적습니다.\n\n");
		text.append("지금 보는 화면: ").append(screen).append('\n');
		text.append("Pack 의 식별자 (packId): ").append(asked.packId()).append('\n');
		if (asked.asOf() != null) {
			text.append("조회 시점: ").append(asked.asOf()).append('\n');
		}
		if (asked.focusId() != null) {
			text.append("화면에 열어 둔 것의 식별자: ").append(asked.focusId()).append(" (\"이 조치\" 같은 말은 이것을 가리킵니다)\n");
		}
		text.append("묻는 사람의 로그인 이름: ").append(loginId).append(" (\"내\", \"나에게 맡겨진\"은 이 사람입니다)\n");
		return text.toString();
	}

	private String instructions(Question asked, String loginId) {
		return instructions(asked, loginId, this.screens.get(asked.screen()));
	}

	/**
	 * 물음을 확인한다. 틀리면 무엇이 틀렸는지 알린다.
	 *
	 * @throws ApiProblemException 본문이 없거나 항목이 틀렸을 때 (400)
	 */
	private Question validated(Question body) {
		if (body == null) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_BODY", null, "물음이 없습니다. 본문에 screen, packId, question 을 넣어"
					+ " 다시 보내세요.");
		}
		if (body.screen() == null || !this.tools.containsKey(body.screen())) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "ASSISTANT_SCREEN_UNSUPPORTED", "screen",
					"AI 도우미가 아직 답하지 않는 화면입니다. 답하는 화면: " + String.join(", ", this.tools.keySet().stream().sorted().toList())
							+ ".");
		}
		if (body.packId() == null || body.packId().isBlank()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		if (body.question() == null || body.question().isBlank() || body.question().length() > MAX_QUESTION_CHARS) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_ASSISTANT_QUESTION", "question",
					"물음이 없거나 너무 깁니다. 1 ~ " + MAX_QUESTION_CHARS + "자로 적어 다시 보내세요.");
		}
		if (body.asOf() != null) {
			try {
				java.time.LocalDate.parse(body.asOf());
			}
			catch (java.time.format.DateTimeParseException e) {
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_AS_OF", "asOf",
						"조회 시점을 날짜로 읽을 수 없습니다. YYYY-MM-DD 로 적어 다시 보내세요.");
			}
		}
		if (body.focusId() != null && (body.focusId().isBlank() || body.focusId().length() > 500)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_ASSISTANT_QUESTION", "focusId",
					"열어 둔 것의 식별자가 비었거나 너무 깁니다. 빼거나 고쳐 다시 보내세요.");
		}
		List<Said> history = body.history() == null ? List.of() : body.history();
		if (history.size() > MAX_HISTORY_TURNS) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_ASSISTANT_QUESTION", "history",
					"앞의 대화가 너무 깁니다. 마지막 " + MAX_HISTORY_TURNS + "마디까지만 보내세요.");
		}
		for (Said said : history) {
			if (said == null || said.content() == null || said.content().isBlank() || said.content().length() > MAX_HISTORY_CHARS
					|| !("user".equals(said.role()) || "assistant".equals(said.role()))) {
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_ASSISTANT_QUESTION", "history",
						"앞의 대화의 마디가 틀렸습니다. role 은 user 나 assistant, content 는 1 ~ " + MAX_HISTORY_CHARS + "자로 보내세요.");
			}
		}
		return new Question(body.screen(), body.packId().strip(), body.asOf(), body.focusId(), history, body.question().strip());
	}
}
