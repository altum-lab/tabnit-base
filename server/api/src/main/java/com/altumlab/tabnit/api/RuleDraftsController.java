package com.altumlab.tabnit.api;

import com.altumlab.tabnit.link.ChangeEventPage;
import com.altumlab.tabnit.link.ChangeEventStatus;
import com.altumlab.tabnit.link.ChangeEventSummary;
import com.altumlab.tabnit.link.ChangeEvents;
import com.altumlab.tabnit.pack.PackChangeRejectedException;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackDefinitions;
import com.altumlab.tabnit.pack.PackInvalidException;
import com.altumlab.tabnit.pack.PackLoadResult;
import com.altumlab.tabnit.pack.RuleChangeKind;
import com.altumlab.tabnit.pack.RuleCompareTo;
import com.altumlab.tabnit.pack.RuleCondition;
import com.altumlab.tabnit.pack.RuleDefinition;
import com.altumlab.tabnit.pack.RuleDraft;
import com.altumlab.tabnit.pack.RuleDraftRejectedException;
import com.altumlab.tabnit.pack.RuleDrafts;
import com.altumlab.tabnit.pack.RuleOperator;
import com.altumlab.tabnit.pack.RuleSubject;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 규칙 워크벤치 (규격의 getRuleDraft 부터 deployRuleDraft, D7 10절 "규칙 워크벤치", D2 AD-566, 카드 B-38).
 *
 * <p>작업 사본의 규칙과 상태, 누가 승인할 수 있는지, 배포할 수 있는지는 pack 이 정한다 ({@link RuleDrafts}). 여기서는 받고,
 * 확인하고, 넘기고, 사전 점검의 차례를 잡는다: 적재할 수 있는가 (pack), 검증 질문 ({@link VerificationRuns}), 저장된 변동을
 * 작업 사본의 규칙으로 다시 평가한 것 ({@link EditionProcessing#simulateWith}). 조치를 만드는 판단은 rules 가 한다.
 */
@RestController
class RuleDraftsController {

	static final String PATH = "/api/v1/rule-draft";

	static final String[] PATHS = { PATH, "/api/v1/rule-drafts", "/api/v1/rule-draft-rules", "/api/v1/rule-draft-rule-removals",
			"/api/v1/rule-draft-submissions", "/api/v1/rule-draft-decisions", "/api/v1/rule-draft-discards",
			"/api/v1/rule-draft-checks", "/api/v1/rule-draft-deployments", "/api/v1/rule-draft-tables",
			"/api/v1/rule-draft-table-removals", "/api/v1/rule-draft-shadows", "/api/v1/rule-draft-shadow-stops",
			"/api/v1/rule-draft-shadow-evaluations", "/api/v1/rule-dsl-texts", "/api/v1/rule-dsl-rules",
			"/api/v1/rule-drl-exports", "/api/v1/rule-draft-attributes", "/api/v1/rule-draft-labels",
			"/api/v1/rule-draft-attribute-removals", "/api/v1/rule-draft-entity-types", "/api/v1/rule-draft-entity-type-removals",
			"/api/v1/rule-draft-relation-types", "/api/v1/rule-draft-relation-type-removals",
			RuleDraftSuggestionsController.PATH };

	/** 사전 점검에서 다시 평가하는 저장된 변동의 한도. 가장 최근의 것부터 이만큼이다. */
	static final int MAX_REPLAYED = 500;

	private final RuleDrafts drafts;

	private final PackDefinitions packs;

	private final PackLoading loading;

	private final VerificationRuns verification;

	private final ChangeEvents changeEvents;

	private final EditionProcessing processing;

	private final Clock clock;

	private final com.altumlab.tabnit.rules.ShadowEvaluations shadows;

	RuleDraftsController(RuleDrafts drafts, PackDefinitions packs, PackLoading loading, VerificationRuns verification,
			ChangeEvents changeEvents, EditionProcessing processing, Clock clock,
			com.altumlab.tabnit.rules.ShadowEvaluations shadows) {
		this.shadows = shadows;
		this.drafts = drafts;
		this.packs = packs;
		this.loading = loading;
		this.verification = verification;
		this.changeEvents = changeEvents;
		this.processing = processing;
		this.clock = clock;
	}

	/** 규격의 RuleDraftState. */
	record State(String packId, String packVersion, Draft draft) {
	}

	/** 규격의 RuleDraft. */
	record Draft(String baseVersion, String status, String contentHash, String createdBy, String createdAt, String note,
			String submittedBy, String submittedAt, String decidedBy, String decidedAt, String decisionComment, List<DraftRule> rules,
			List<PackDefinitionResponse.Rule> removedRules, List<Change> changes,
			List<PackDefinitionResponse.DecisionTable> decisionTables, Ontology ontology) {
	}

	/** 규격의 RuleDraftOntology: 작업 사본의 정의 (D2 AD-582). 저마다 적재된 것과 견준 상태 (SAME, CHANGED, ADDED)가 붙는다. */
	record Ontology(boolean changed, List<Labeled> entityTypes, List<Labeled> relationTypes, List<DraftAttribute> attributes) {
	}

	/**
	 * 규격의 RuleDraftLabeled. 개체 유형이면 상위 유형이, 관계 유형이면 출발과 도착의 유형과 영향의 방향이 실린다 (카드 N-07):
	 * 더한 것이 무엇인지 검토하는 사람이 본다. 제 것이 아닌 항목은 null 이다.
	 */
	record Labeled(String name, String label, String state, List<String> parents, String sourceType, String targetType,
			String impactDirection) {
	}

	record DraftAttribute(String name, String label, String entityType, String valueFormat, boolean sensitive, String state,
			String sensitiveChange) {
	}

	record DraftRule(String state, PackDefinitionResponse.Rule rule) {
	}

	record Change(int position, String changedAt, String changedBy, String kind, String ruleNo, String label) {
	}

	/** 규격의 RuleDraftChecks. */
	record Checks(String packId, boolean deployable, String nextVersion, Integer changeCount, List<Check> checks,
			int evaluatedChangeEvents, boolean truncated, List<ActionDifference> actionDifferences) {
	}

	record Check(String key, String title, boolean ok, boolean blocking, String detail) {
	}

	record ActionDifference(String changeEventId, int added, int removed) {
	}

	@GetMapping(PATH)
	@Audited(action = "getRuleDraft", params = "packId")
	State get(@RequestParam(required = false) String packId, Authentication authentication) {
		String name = requirePackId(packId);
		actor(authentication);
		PackDefinition stored = stored(name);
		return state(stored, read(name));
	}

	/**
	 * 답에 넣을 작업 사본을 읽는다. 저장된 작업 사본이 읽히지 않으면 (저장소의 글이 깨졌다) 고치다 틀린 것과 가려 알린다
	 * (카드 B-48): 409 RULE_DRAFT_UNREADABLE. 그 작업 사본은 버릴 수 있다.
	 */
	private Optional<RuleDraft> read(String packId) {
		try {
			return this.drafts.find(packId, this.clock.instant());
		}
		catch (PackInvalidException e) {
			// 까닭 (어느 파일의 무엇이 읽히지 않는가)은 답에 싣지 않고 기록 (로그)에 남긴다: 화면에서 고칠 수 있는 것이 아니다.
			org.slf4j.LoggerFactory.getLogger(RuleDraftsController.class)
				.warn("Pack {} 의 저장된 작업 사본을 읽지 못했습니다: {}", packId, e.problems(), e);
			throw new ApiProblemException(HttpStatus.CONFLICT, "RULE_DRAFT_UNREADABLE", null, "Pack " + packId
					+ " 의 작업 사본을 읽지 못합니다 (저장된 글이 Pack 으로 읽히지 않습니다). 이 작업 사본은 버리고 새로 만드세요."
					+ " 까닭은 서버의 기록에 있습니다.");
		}
		catch (RuntimeException e) {
			return guarded(() -> {
				throw e;
			});
		}
	}

	@PostMapping("/api/v1/rule-drafts")
	@Audited(action = "createRuleDraft")
	State create(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		stored(packId);
		RuleDraft draft = guarded(() -> this.drafts.create(packId, actor, this.clock.instant()));
		return state(stored(packId), Optional.of(draft));
	}

	@PostMapping("/api/v1/rule-draft-rules")
	@Audited(action = "saveRuleDraftRule")
	State saveRule(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		RuleDefinition rule = RuleRequests.rule(request.get("rule"));
		AuditTrail.target("ruleNo", rule.ruleNo());
		RuleDraft draft = guarded(() -> this.drafts.saveRule(packId, rule, actor, this.clock.instant()));
		return state(stored(packId), Optional.of(draft));
	}

	@PostMapping("/api/v1/rule-draft-rule-removals")
	@Audited(action = "removeRuleDraftRule")
	State removeRule(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		if (!(request.get("ruleNo") instanceof String ruleNo) || ruleNo.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_RULE", "ruleNo",
					"지울 규칙의 번호가 없습니다. ruleNo 에 규칙 번호를 넣어 다시 보내세요.");
		}
		AuditTrail.target("ruleNo", ruleNo);
		RuleDraft draft = guarded(() -> this.drafts.removeRule(packId, ruleNo, actor, this.clock.instant()));
		return state(stored(packId), Optional.of(draft));
	}

	/**
	 * 속성 하나를 작업 사본의 정의에 넣는다 (규격의 saveRuleDraftAttribute, D2 AD-582, 카드 B-47). 없는 이름이면 더하고,
	 * 있는 속성이면 이름표와 가릴 속성의 표시를 바꾼다. 모양만 보고 pack 에 넘긴다: 형식과 유형을 바꾸지 못하는 것과
	 * 그 정의로 Pack 이 읽히는지는 pack 이 본다.
	 */
	@PostMapping("/api/v1/rule-draft-attributes")
	@Audited(action = "saveRuleDraftAttribute")
	State saveAttribute(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		String name = text(request, "name", 200);
		String label = text(request, "label", 200);
		String entityType = text(request, "entityType", 200);
		com.altumlab.tabnit.pack.ValueFormat format = java.util.Arrays.stream(com.altumlab.tabnit.pack.ValueFormat.values())
			.filter(one -> one.name().equals(request.get("valueFormat")))
			.findFirst()
			.orElseThrow(() -> new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DEFINITION_EDIT", "valueFormat",
					"값의 형식 (valueFormat)이 없거나 틀렸습니다. STRING, INTEGER, DECIMAL, DATE, BOOLEAN 가운데 하나를 넣어 다시 보내세요."));
		Object sensitive = request.get("sensitive");
		if (sensitive != null && !(sensitive instanceof Boolean)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DEFINITION_EDIT", "sensitive",
					"가릴 속성의 표시 (sensitive)는 true 나 false 여야 합니다.");
		}
		// 이름은 온톨로지의 주소의 끝이 된다: 주소에 쓸 수 없는 글자를 먼저 걸러 까닭을 알린다.
		if (!name.equals(name.strip()) || name.codePoints().anyMatch(c -> c <= 0x20 || c == 0x7F || "<>\"{}|^`\\%".indexOf(c) >= 0)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DEFINITION_EDIT", "name",
					"속성의 이름에 쓸 수 없는 글자가 있습니다 (빈칸, < > \" { } | ^ ` \\ %). 그런 글자 없이 다시 보내세요.");
		}
		// 뜻을 적으면 가른다: 더하기는 있는 이름을, 고치기는 없는 이름을 거부한다 (D2 AD-587).
		Object given = request.get("intent");
		RuleDraft.AttributeIntent intent = given == null ? null
				: java.util.Arrays.stream(RuleDraft.AttributeIntent.values())
					.filter(one -> one.name().equals(given))
					.findFirst()
					.orElseThrow(() -> new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DEFINITION_EDIT", "intent",
							"뜻 (intent)이 틀렸습니다. ADD (새로 더한다)나 UPDATE (있는 것을 고친다)를 넣거나 빼고 다시 보내세요."));
		AuditTrail.target("attribute", name);
		if (intent != null) {
			AuditTrail.detail("intent", intent.name());
		}
		if (sensitive != null) {
			AuditTrail.detail("sensitive", String.valueOf(sensitive));
		}
		// 가릴 속성의 표시를 주지 않으면 있는 속성은 지금의 표시 그대로 둔다 (이름표만 고치려다 가림이 풀리지 않는다).
		RuleDraft draft = guarded(() -> this.drafts.saveAttribute(packId, intent, name, label, entityType, format, (Boolean) sensitive,
				actor, this.clock.instant()));
		return state(stored(packId), Optional.of(draft));
	}

	/**
	 * 이 작업 사본에서 더한 속성을 지운다 (규격의 removeRuleDraftAttribute, D2 AD-587, 카드 B-50). 적재된 속성은 지우지 못한다.
	 */
	@PostMapping("/api/v1/rule-draft-attribute-removals")
	@Audited(action = "removeRuleDraftAttribute")
	State removeAttribute(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		String name = text(request, "name", 200);
		AuditTrail.target("attribute", name);
		RuleDraft draft = guarded(() -> this.drafts.removeAttribute(packId, name, actor, this.clock.instant()));
		return state(stored(packId), Optional.of(draft));
	}

	/**
	 * 개체 유형이나 관계 유형, 속성의 이름표를 고친다 (규격의 saveRuleDraftLabel, D2 AD-582, 카드 B-47). 이름은 바꾸지 못한다.
	 */
	@PostMapping("/api/v1/rule-draft-labels")
	@Audited(action = "saveRuleDraftLabel")
	State saveLabel(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		RuleDraft.Labeled kind = java.util.Arrays.stream(RuleDraft.Labeled.values())
			.filter(one -> one.name().equals(request.get("kind")))
			.findFirst()
			.orElseThrow(() -> new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DEFINITION_EDIT", "kind",
					"종류 (kind)가 없거나 틀렸습니다. ENTITY_TYPE, RELATION_TYPE, ATTRIBUTE 가운데 하나를 넣어 다시 보내세요."));
		String name = text(request, "name", 200);
		String label = text(request, "label", 200);
		AuditTrail.target("kind", kind.name());
		AuditTrail.target("name", name);
		RuleDraft draft = guarded(() -> this.drafts.saveLabel(packId, kind, name, label, actor, this.clock.instant()));
		return state(stored(packId), Optional.of(draft));
	}

	/**
	 * 개체 유형 하나를 작업 사본의 정의에 더한다 (규격의 addRuleDraftEntityType, 카드 N-07). 모양만 보고 pack 에 넘긴다:
	 * 이름이 겹치는지, 상위 유형이 있는지, 그 정의로 Pack 이 읽히는지는 pack 이 본다.
	 */
	@PostMapping("/api/v1/rule-draft-entity-types")
	@Audited(action = "addRuleDraftEntityType")
	State addEntityType(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		String name = identifier(request, "name");
		String label = text(request, "label", 200);
		List<String> parents = new ArrayList<>();
		Object given = request.get("parents");
		if (given != null) {
			if (!(given instanceof List<?> list) || list.size() > 20) {
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DEFINITION_EDIT", "parents",
						"상위 유형 (parents)은 개체 유형의 이름의 목록이어야 합니다 (스무 개까지). 목록으로 다시 보내세요.");
			}
			for (Object one : list) {
				if (!(one instanceof String parent) || parent.isBlank() || parent.codePointCount(0, parent.length()) > 200) {
					throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DEFINITION_EDIT", "parents",
							"상위 유형 (parents)의 항목은 비어 있지 않은 200자까지의 개체 유형의 이름이어야 합니다.");
				}
				parents.add(parent);
			}
		}
		AuditTrail.target("entityType", name);
		RuleDraft draft = guarded(() -> this.drafts.addEntityType(packId, name, label, parents, actor, this.clock.instant()));
		return state(stored(packId), Optional.of(draft));
	}

	/** 이 작업 사본에서 더한 개체 유형을 지운다 (규격의 removeRuleDraftEntityType, 카드 N-07). 적재된 유형은 지우지 못한다. */
	@PostMapping("/api/v1/rule-draft-entity-type-removals")
	@Audited(action = "removeRuleDraftEntityType")
	State removeEntityType(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		String name = text(request, "name", 200);
		AuditTrail.target("entityType", name);
		RuleDraft draft = guarded(() -> this.drafts.removeEntityType(packId, name, actor, this.clock.instant()));
		return state(stored(packId), Optional.of(draft));
	}

	/** 관계 유형 하나를 작업 사본의 정의에 더한다 (규격의 addRuleDraftRelationType, 카드 N-07). 모양만 보고 pack 에 넘긴다. */
	@PostMapping("/api/v1/rule-draft-relation-types")
	@Audited(action = "addRuleDraftRelationType")
	State addRelationType(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		String name = identifier(request, "name");
		String label = text(request, "label", 200);
		String sourceType = text(request, "sourceType", 200);
		String targetType = text(request, "targetType", 200);
		com.altumlab.tabnit.pack.PackImpactDirection direction = java.util.Arrays
			.stream(com.altumlab.tabnit.pack.PackImpactDirection.values())
			.filter(one -> one.name().equals(request.get("impactDirection")))
			.findFirst()
			.orElseThrow(() -> new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DEFINITION_EDIT", "impactDirection",
					"영향의 방향 (impactDirection)이 없거나 틀렸습니다. SOURCE_TO_TARGET, TARGET_TO_SOURCE, BOTH, NONE 가운데 하나를"
							+ " 넣어 다시 보내세요."));
		AuditTrail.target("relationType", name);
		RuleDraft draft = guarded(() -> this.drafts.addRelationType(packId, name, label, sourceType, targetType, direction, actor,
				this.clock.instant()));
		return state(stored(packId), Optional.of(draft));
	}

	/** 이 작업 사본에서 더한 관계 유형을 지운다 (규격의 removeRuleDraftRelationType, 카드 N-07). 적재된 것은 지우지 못한다. */
	@PostMapping("/api/v1/rule-draft-relation-type-removals")
	@Audited(action = "removeRuleDraftRelationType")
	State removeRelationType(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		String name = text(request, "name", 200);
		AuditTrail.target("relationType", name);
		RuleDraft draft = guarded(() -> this.drafts.removeRelationType(packId, name, actor, this.clock.instant()));
		return state(stored(packId), Optional.of(draft));
	}

	/** 새로 더할 이름 하나. 온톨로지의 주소의 끝이 된다: 주소에 쓸 수 없는 글자를 먼저 걸러 까닭을 알린다. */
	private static String identifier(Map<String, Object> request, String field) {
		String name = text(request, field, 200);
		if (!name.equals(name.strip()) || name.codePoints().anyMatch(c -> c <= 0x20 || c == 0x7F || "<>\"{}|^`\\%".indexOf(c) >= 0)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DEFINITION_EDIT", field,
					"이름에 쓸 수 없는 글자가 있습니다 (빈칸, < > \" { } | ^ ` \\ %). 그런 글자 없이 다시 보내세요.");
		}
		return name;
	}

	/** 요청의 글자 항목 하나. 없거나 비었거나 너무 길거나 저장할 수 없는 글자가 들었으면 거부한다. */
	private static String text(Map<String, Object> request, String field, int max) {
		// 짝 없는 서로게이트는 UTF-8 로 쓸 수 없다: 파일로 쓰다 실패하기 전에 여기서 거른다.
		if (!(request.get(field) instanceof String value) || value.isBlank() || value.codePointCount(0, value.length()) > max
				|| value.indexOf('\u0000') >= 0 || value.codePoints().anyMatch(c -> c >= 0xD800 && c <= 0xDFFF)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DEFINITION_EDIT", field,
					field + " 이(가) 없거나 틀렸습니다. 비어 있지 않은 " + max + "자까지의 글자를 넣어 다시 보내세요.");
		}
		return value;
	}

	/**
	 * 결정표 하나를 그 행의 규칙과 함께 넣는다 (규격의 saveRuleDraftTable, D2 AD-568, 카드 B-40). 격자의 모양만 보고 pack 에
	 * 넘긴다: 행을 규칙으로 푸는 것 (표에 없는 것은 그 번호의 규칙의 것을 그대로 둔다)과 맞는지는 pack 이 한다 (D2 AD-571).
	 */
	@PostMapping("/api/v1/rule-draft-tables")
	@Audited(action = "saveRuleDraftTable")
	State saveTable(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		com.altumlab.tabnit.pack.DecisionTableDraft grid = TableRequests.table(request.get("table"));
		AuditTrail.target("tableNo", grid.tableNo());
		RuleDraft draft = guarded(() -> this.drafts.saveTable(packId, grid, actor, this.clock.instant()));
		return state(stored(packId), Optional.of(draft));
	}

	@PostMapping("/api/v1/rule-draft-table-removals")
	@Audited(action = "removeRuleDraftTable")
	State removeTable(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		if (!(request.get("tableNo") instanceof String tableNo) || tableNo.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_RULE", "tableNo",
					"지울 결정표의 번호가 없습니다. tableNo 에 표의 번호를 넣어 다시 보내세요.");
		}
		AuditTrail.target("tableNo", tableNo);
		RuleDraft draft = guarded(() -> this.drafts.removeTable(packId, tableNo, actor, this.clock.instant()));
		return state(stored(packId), Optional.of(draft));
	}

	@PostMapping("/api/v1/rule-draft-submissions")
	@Audited(action = "submitRuleDraft")
	State submit(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		String note = text(request, "note");
		RuleDraft draft = guarded(() -> this.drafts.submit(packId, note, actor, this.clock.instant()));
		return state(stored(packId), Optional.of(draft));
	}

	@PostMapping("/api/v1/rule-draft-decisions")
	@Audited(action = "decideRuleDraft")
	State decide(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		Object decision = request.get("decision");
		if (decision == null || "".equals(decision)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_DECISION", "decision",
					"판정이 없습니다. decision 에 APPROVE (승인)나 REJECT (반려)를 넣어 다시 보내세요.");
		}
		if (!"APPROVE".equals(decision) && !"REJECT".equals(decision)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DECISION", "decision",
					"판정의 값이 틀렸습니다. decision 에 APPROVE (승인)나 REJECT (반려)를 넣어 다시 보내세요.");
		}
		AuditTrail.detail("decision", (String) decision);
		String comment = text(request, "comment");
		// 판정하는 사람이 본 작업 사본의 지문: 본 것과 판정되는 것이 같아야 한다.
		if (!(request.get("contentHash") instanceof String contentHash) || !contentHash.matches("[0-9a-f]{64}")) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_BODY", "contentHash",
					"본 작업 사본의 지문 (contentHash)이 없거나 틀렸습니다. 작업 사본의 답이 준 contentHash 를 그대로 넣어 다시 보내세요.");
		}
		if ("APPROVE".equals(decision)) {
			// 가릴 속성의 표시를 끄는 작업 사본의 승인은 가린 값 보기 권한이 있어야 한다 (D2 AD-586).
			PackDefinition stored = stored(packId);
			List<String> unmasked = read(packId).filter(found -> found.ontology() != null)
				.map(found -> found.ontology().attributes().stream()
					.filter(attribute -> !attribute.sensitive() && stored.sensitiveAttributes().contains(attribute.name()))
					.map(com.altumlab.tabnit.pack.AttributeDefinition::name)
					.toList())
				.orElse(List.of());
			if (!unmasked.isEmpty() && !Masking.sees()) {
				throw new ApiProblemException(HttpStatus.FORBIDDEN, "SENSITIVE_READ_REQUIRED", "packId",
						"이 작업 사본은 가릴 속성의 표시를 끕니다 (" + String.join(", ", unmasked)
								+ "): 그 값이 가린 값 보기 권한이 없는 요청에도 보이게 됩니다. 가린 값 보기 권한이 있는 사람이 승인하세요.");
			}
		}
		RuleDraft draft = guarded(
				() -> this.drafts.decide(packId, "APPROVE".equals(decision), comment, contentHash, actor, this.clock.instant()));
		return state(stored(packId), Optional.of(draft));
	}

	@PostMapping("/api/v1/rule-draft-discards")
	@Audited(action = "discardRuleDraft")
	State discard(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		actor(authentication);
		// 변동의 처리와 같은 차례로 한다: 처리 도중에 버려 주인 없는 섀도의 기록이 남지 않게 한다.
		this.loading.storedTurn(packId, () -> {
			guarded(() -> {
				this.drafts.discard(packId);
				return null;
			});
			// 작업 사본이 끝났다: 섀도의 기록도 지운다. 차례를 놓기 전에 지운다.
			clearShadows(packId);
			return null;
		});
		return state(stored(packId), Optional.empty());
	}

	@PostMapping("/api/v1/rule-draft-checks")
	@Audited(action = "checkRuleDraft")
	Checks check(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		actor(authentication);
		requireSensitiveRead(packId);
		Checks checks = checks(packId, this.verification.run(packId));
		AuditTrail.detail("deployable", Boolean.toString(checks.deployable()));
		return checks;
	}

	@PostMapping("/api/v1/rule-draft-deployments")
	@Audited(action = "deployRuleDraft")
	PackLoadResponse deploy(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		actor(authentication);
		// 승인되지 않은 것은 점검을 돌리기 전에 알린다.
		RuleDraft draft = guarded(() -> this.drafts.find(packId, this.clock.instant()))
			.orElseThrow(() -> rejected(new RuleDraftRejectedException(RuleDraftRejectedException.Reason.NOT_FOUND,
					"Pack " + packId + " 의 작업 사본이 없습니다. 작업 사본을 먼저 만드세요.")));
		if (draft.status() != RuleDraft.Status.APPROVED && draft.status() != RuleDraft.Status.SHADOW) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "RULE_DRAFT_NOT_APPROVED", null,
					"Pack " + packId + " 의 작업 사본은 승인되지 않았습니다. 검토를 청해 다른 사람의 승인을 받은 뒤에 배포하세요.");
		}
		requireSensitiveRead(packId);
		// 검증 질문은 차례를 잡기 전에 돌린다: 적재된 것을 읽을 뿐이고 오래 걸릴 수 있어, 다른 Pack 의 적재를 그동안 막지 않는다.
		VerificationRuns.Results verified = this.verification.run(packId);
		// 적재와 같은 차례로 한다: 그 Pack 의 판 처리가 끝난 뒤에. 다시 평가와 배포 사이에 판이 처리되지 않는다.
		PackLoadResult result = this.loading.storedTurn(packId, () -> {
			Checks checks = checks(packId, verified);
			if (!checks.deployable()) {
				List<String> failed = checks.checks().stream().filter(one -> one.blocking() && !one.ok()).map(Check::title).toList();
				throw new ApiProblemException(HttpStatus.CONFLICT, "RULE_DRAFT_CHECK_FAILED", null,
						"사전 점검을 통과하지 못해 배포하지 않았습니다: " + String.join(", ", failed)
								+ ". 사전 점검의 결과를 보고 규칙을 고치거나, 정답이 바뀌어야 하는 변경이면 Pack 을 파일로 고쳐 다시 적재하세요.");
			}
			PackLoadResult deployed = guarded(
					() -> this.drafts.deploy(packId, this.clock.instant(), this.loading.inputSourcesWithEditions(packId)));
			// 배포했다 (섀도였으면 정식 전환이다): 섀도의 기록을 지운다. 차례를 놓기 전에 지운다.
			clearShadows(packId);
			return deployed;
		});
		AuditTrail.detail("outcome", result.outcome().name());
		return new PackLoadResponse(result.packId(), result.outcome().name(),
				result.warnings()
					.stream()
					.map(warning -> new PackLoadResponse.Warning(warning.file(), warning.item(), warning.message()))
					.toList());
	}

	// ── 섀도 배포 (카드 B-41, D2 AD-569) ──────────────────────────────────────────

	/** 규격의 ShadowEvaluationList. */
	record ShadowList(String packId, int total, int offset, int limit, List<ShadowItem> evaluations) {
	}

	record ShadowItem(String changeEventId, String evaluatedAt, String outcome, String failureCode, int actualCount,
			int shadowCount, List<ShadowDifference> differences) {
	}

	record ShadowDifference(String kind, String ruleNo, String ruleLabel, String actionText, String targetEntityId,
			String dueDate, int priority, String assignee) {
	}

	/**
	 * 섀도의 기록을 지운다. 걸기, 거두기, 배포, 버리기는 이미 끝난 뒤다: 지우지 못해도 그 일은 된 것이므로 실패로 답하지 않고
	 * 기록 (로그)에 남긴다. 남은 줄은 해가 없다: 목록은 지금 섀도로 걸린 작업 사본의 것만 주고, 다음에 걸 때 다시 지운다.
	 */
	private void clearShadows(String packId) {
		try {
			this.shadows.clear(packId);
		}
		catch (RuntimeException e) {
			org.slf4j.LoggerFactory.getLogger(RuleDraftsController.class)
				.warn("Pack {} 의 섀도 평가의 기록을 지우지 못했습니다. 다음에 섀도를 걸 때 다시 지웁니다.", packId, e);
		}
	}

	/** 승인된 작업 사본을 섀도로 건다 (규격의 startRuleDraftShadow). 걸 수 있는지는 pack 이 정한다. */
	@PostMapping("/api/v1/rule-draft-shadows")
	@Audited(action = "startRuleDraftShadow")
	State startShadow(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		String actor = actor(authentication);
		// 거는 것과 앞의 섀도가 남긴 기록을 지우는 것을 변동의 처리와 같은 차례 안에서 한다: 걸자마자 처리된 변동의 평가를
		// 뒤따르는 지우기가 지우지 않는다.
		RuleDraft draft = this.loading.storedTurn(packId, () -> {
			RuleDraft started = guarded(() -> this.drafts.startShadow(packId, actor, this.clock.instant()));
			clearShadows(packId);
			return started;
		});
		return state(stored(packId), Optional.of(draft));
	}

	/** 섀도를 거둔다 (규격의 stopRuleDraftShadow): 작업 사본은 승인된 상태로 돌아가고 섀도의 기록은 지운다. */
	@PostMapping("/api/v1/rule-draft-shadow-stops")
	@Audited(action = "stopRuleDraftShadow")
	State stopShadow(@RequestBody Map<String, Object> request, Authentication authentication) {
		String packId = packId(request);
		actor(authentication);
		// 거두고 기록을 지우는 것까지를 차례 안에서 한다. 답에 넣을 작업 사본은 그 뒤에 따로 읽는다: 작업 사본의 규칙을 읽지
		// 못하는 때에도 거둬지고 기록이 지워진다 (그때 답은 조회와 같은 실패다. D2 AD-571).
		this.loading.storedTurn(packId, () -> {
			guarded(() -> {
				this.drafts.stopShadow(packId);
				return null;
			});
			clearShadows(packId);
			return null;
		});
		// 섀도는 거뒀다. 작업 사본을 읽지 못하거나 (RULE_DRAFT_UNREADABLE) 낡았으면 (RULE_DRAFT_PACK_CHANGED) 그렇다고
		// 알린다: 거둔 것은 그대로다 (D2 AD-584).
		return state(stored(packId), read(packId));
	}

	/** 섀도 평가의 목록 (규격의 listRuleDraftShadowEvaluations). 차례와 수는 rules 가 준 그대로다. */
	@GetMapping("/api/v1/rule-draft-shadow-evaluations")
	@Audited(action = "listRuleDraftShadowEvaluations", params = "packId")
	ShadowList shadowEvaluations(@RequestParam(required = false) String packId, @RequestParam(required = false) String offset,
			@RequestParam(required = false) String limit, Authentication authentication) {
		String name = requirePackId(packId);
		actor(authentication);
		stored(name);
		// 쪽을 나누는 값의 확인은 다른 목록과 같다 (INVALID_OFFSET, INVALID_LIMIT).
		PageRequest paging = PageRequest.of(offset, limit);
		// 지금 섀도로 걸린 작업 사본의 것만 준다. 섀도가 없으면 빈 목록이다 (앞의 섀도가 남긴 것을 보이지 않는다).
		com.altumlab.tabnit.rules.ShadowEvaluationPage page = guarded(() -> this.drafts.shadowHash(name))
			.map(hash -> this.shadows.list(name, hash, paging.offset(), paging.limit()))
			.orElse(new com.altumlab.tabnit.rules.ShadowEvaluationPage(List.of(), 0));
		return new ShadowList(name, page.total(), paging.offset(), paging.limit(),
				page.evaluations()
					.stream()
					.map(one -> new ShadowItem(one.changeEventId(), one.evaluatedAt().toString(), one.outcome().name(),
							one.failureCode(), one.actualCount(), one.shadowCount(),
							one.differences()
								.stream()
								.map(d -> new ShadowDifference(d.kind().name(), d.ruleNo(), d.ruleLabel(), d.actionText(),
										d.targetEntityId(), d.dueDate() == null ? null : d.dueDate().toString(), d.priority(),
										d.assignee()))
								.toList()))
					.toList());
	}

	// ── 한국어 DSL 과 DRL 내보내기 (카드 B-39, D2 AD-567) ────────────────────────────────

	/** 규격의 RuleDslText. */
	record DslText(String text) {
	}

	record DslRule(PackDefinitionResponse.Rule rule) {
	}

	/** 규칙 하나를 한국어 DSL 의 글로 옮긴다 (규격의 renderRuleDsl). 글의 모양은 pack 이 정한다. 저장하지 않는다. */
	@PostMapping("/api/v1/rule-dsl-texts")
	@Audited(action = "renderRuleDsl")
	DslText renderDsl(@RequestBody Map<String, Object> request) {
		return new DslText(com.altumlab.tabnit.pack.RuleDsl.write(RuleRequests.rule(request.get("rule"))));
	}

	/** 한국어 DSL 의 글을 규칙 하나로 읽는다 (규격의 parseRuleDsl). 저장하지 않는다. */
	@PostMapping("/api/v1/rule-dsl-rules")
	@Audited(action = "parseRuleDsl")
	DslRule parseDsl(@RequestBody Map<String, Object> request) {
		if (!(request.get("text") instanceof String text) || text.length() > 20000) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_BODY", "text",
					"규칙의 글 (text)이 없거나 너무 깁니다. 20000자 이하의 글을 넣어 다시 보내세요.");
		}
		try {
			return new DslRule(PackDefinitionResponse.rule(com.altumlab.tabnit.pack.RuleDsl.parse(text)));
		}
		catch (com.altumlab.tabnit.pack.RuleDslException e) {
			throw new RuleDslProblem(e.problems());
		}
	}

	/** 규칙의 글을 읽지 못했다. 어느 줄이 왜 틀렸는지를 응답에 함께 담는다. */
	static final class RuleDslProblem extends ApiProblemException {

		private static final long serialVersionUID = 1L;

		private final transient List<com.altumlab.tabnit.pack.RuleDslException.Problem> lines;

		RuleDslProblem(List<com.altumlab.tabnit.pack.RuleDslException.Problem> lines) {
			super(HttpStatus.BAD_REQUEST, "INVALID_RULE_DSL", "text", "규칙의 글을 읽지 못했습니다. 문제 " + lines.size()
					+ "건을 고친 뒤 다시 보내세요: " + String.join(" ", lines.stream()
						.map(line -> (line.line() > 0 ? line.line() + "번째 줄: " : "") + line.message())
						.toList()));
			this.lines = List.copyOf(lines);
		}

		List<com.altumlab.tabnit.pack.RuleDslException.Problem> lines() {
			return this.lines;
		}
	}

	/** Pack 의 규칙을 DRL 의 모양의 글로 내려받는다 (규격의 exportRuleDrl). 제품은 DRL 을 읽거나 실행하지 않는다. */
	@GetMapping("/api/v1/rule-drl-exports")
	@Audited(action = "exportRuleDrl", params = { "packId", "source" })
	org.springframework.http.ResponseEntity<byte[]> exportDrl(@RequestParam(required = false) String packId,
			@RequestParam(required = false) String source) {
		String name = requirePackId(packId);
		if (source != null && !source.equals("LOADED") && !source.equals("DRAFT")) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_SOURCE", "source",
					"source 의 값이 틀렸습니다. LOADED (지금 적재된 규칙)나 DRAFT (작업 사본의 규칙)를 넣어 다시 보내세요.");
		}
		PackDefinition stored = stored(name);
		boolean draft = "DRAFT".equals(source);
		List<RuleDefinition> rules = !draft ? stored.rules()
				: guarded(() -> this.drafts.find(name, this.clock.instant()))
					.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "RULE_DRAFT_NOT_FOUND", null,
							"Pack " + name + " 의 작업 사본이 없습니다. 작업 사본을 먼저 만들거나 source 를 LOADED 로 보내세요."))
					.rules();
		byte[] body = com.altumlab.tabnit.pack.RuleDrl.write(name, rules).getBytes(java.nio.charset.StandardCharsets.UTF_8);
		String file = name + (draft ? "-draft" : "-v" + stored.packVersion()) + ".drl";
		return org.springframework.http.ResponseEntity.ok()
			.contentType(new org.springframework.http.MediaType("text", "plain", java.nio.charset.StandardCharsets.UTF_8))
			.header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
					org.springframework.http.ContentDisposition.attachment().filename(file, java.nio.charset.StandardCharsets.UTF_8)
						.build().toString())
			.body(body);
	}

	// ── 사전 점검 ─────────────────────────────────────────────────────────────

	/**
	 * 사전 점검의 결과에는 검증 질문의 정답과 제품의 답이 글로 실린다. 가릴 속성이 있는 Pack 의 것은 가린 값 보기 권한이
	 * 있어야 본다 (D2 AD-577. 검증 질문 돌리기와 같다).
	 */
	private void requireSensitiveRead(String packId) {
		if (Masking.hidesText(this.packs.find(packId))) {
			throw new ApiProblemException(HttpStatus.FORBIDDEN, "SENSITIVE_READ_REQUIRED", "packId",
					"이 Pack 에는 가릴 속성이 있습니다. 사전 점검과 배포는 가린 값 보기 권한이 있어야 합니다.");
		}
	}

	private Checks checks(String packId, VerificationRuns.Results results) {
		PackDefinition stored = stored(packId);
		List<Check> checks = new ArrayList<>();
		// (1) Pack 으로 읽히고 새 버전으로 적재할 수 있는가.
		RuleDrafts.Preview preview = null;
		String loadable;
		try {
			preview = previewOf(packId);
			loadable = "버전 " + preview.check().previousVersion() + " → " + preview.check().packVersion() + ". 정의에서 바뀌는 것 "
					+ preview.check().changeCount() + "건.";
		}
		catch (PackChangeRejectedException e) {
			loadable = String.join(" ", e.reasons());
		}
		checks.add(new Check("LOADABLE", "Pack 으로 읽히고 새 버전으로 적재할 수 있다", preview != null, true, loadable));

		// (2) 지금 적재된 Pack 의 검증 질문.
		boolean matched = results.available() && results.scenarios().stream().anyMatch(VerificationRuns.ScenarioResult::matched);
		int asked = 0;
		int passed = 0;
		for (VerificationRuns.ScenarioResult scenario : results.scenarios()) {
			if (scenario.matched()) {
				asked += scenario.results().size();
				passed += scenario.passedCount();
			}
		}
		String verified = !results.available() ? "검증 질문을 돌리지 못했습니다 (막지 않습니다): " + results.unavailableReason()
				: !matched ? "저장소의 판이 검증 질문의 시나리오와 달라 묻지 않았습니다 (막지 않습니다)."
						: "검증 질문 " + asked + "개 가운데 " + passed + "개 통과.";
		checks.add(new Check("VERIFICATION", "지금 적재된 Pack 의 검증 질문이 통과한다", !matched || asked == passed, true, verified));

		// (3) 저장된 변동을 작업 사본의 규칙으로 다시 평가한다 (저장하지 않는다).
		List<ActionDifference> differences = new ArrayList<>();
		int evaluated = 0;
		boolean truncated = false;
		int unevaluated = 0;
		// 지금의 규칙으로도 다시 평가하지 못하는 변동: 작업 사본의 탓이 아니다. 알리기만 한다.
		int alreadyFailing = 0;
		if (preview != null) {
			ChangeEventPage page = this.changeEvents.packChangeEvents(packId, ChangeEventStatus.PROCESSED, 0, MAX_REPLAYED);
			truncated = page.total() > page.events().size();
			// 변동이 일어난 차례로 답한다: 받은 것은 최근 것부터다.
			List<ChangeEventSummary> events = new ArrayList<>(page.events());
			java.util.Collections.reverse(events);
			for (ChangeEventSummary event : events) {
				EditionProcessing.Simulated now = this.processing.simulateWith(event.id(), stored);
				EditionProcessing.Simulated next = this.processing.simulateWith(event.id(), preview.definition());
				boolean nowFailed = now.simulation() == null || now.failedStage() != null;
				boolean nextFailed = next.simulation() == null || next.failedStage() != null;
				if (nowFailed) {
					alreadyFailing++;
					continue;
				}
				if (nextFailed) {
					unevaluated++;
					continue;
				}
				evaluated++;
				// 견주는 것은 rules 가 한다: 섀도 평가와 같은 기준에, 둘 다 돌려 본 것이라 담당자도 본다 (D2 AD-571).
				com.altumlab.tabnit.rules.ActionDifferences found = com.altumlab.tabnit.rules.ActionDifferences
					.betweenEvaluations(now.simulation().actions(), next.simulation().actions());
				if (!found.none()) {
					differences.add(new ActionDifference(event.id(), found.added().size(), found.removed().size()));
				}
			}
		}
		// 검증 질문의 시나리오와 같은 저장소에서 조치가 달라지면 검증 질문의 정답이 달라진다: 막는다 (D2 AD-566 의 (3)).
		// 한도에 잘려 다 보지 못했으면 "달라지는 것이 없다"고 말할 수 없다: 시나리오와 같은 저장소에서는 그때도 막는다.
		boolean unseen = matched && truncated;
		boolean replayOk = preview != null && unevaluated == 0 && (differences.isEmpty() || !matched) && !unseen;
		String replayed = preview == null ? "적재할 수 없어 다시 평가하지 않았습니다."
				: "저장된 변동 " + evaluated + "건을 다시 평가했습니다" + (truncated ? " (가장 최근의 " + MAX_REPLAYED + "건만)" : "") + ". 조치가 달라지는 변동 "
						+ differences.size() + "건."
						+ (unevaluated > 0 ? " 지금의 규칙으로는 평가되는데 작업 사본의 규칙으로는 실패하는 변동 " + unevaluated + "건: 배포를 막습니다." : "")
						+ (alreadyFailing > 0 ? " 지금의 규칙으로도 다시 평가하지 못해 견주지 않은 변동 " + alreadyFailing + "건 (막지 않습니다)." : "")
						+ (unseen && differences.isEmpty() ? " 이 저장소는 검증 질문의 시나리오와 같은데 저장된 변동이 " + MAX_REPLAYED
								+ "건을 넘어 다 보지 못했습니다: 조치가 달라지지 않는다고 확인할 수 없어 배포를 막습니다. Pack 을 파일로 고쳐 다시"
								+ " 적재하세요." : "")
						+ (differences.isEmpty() ? ""
								: matched ? " 이 저장소는 검증 질문의 시나리오와 같아, 조치가 달라지면 확정된 정답과 달라집니다: 배포를 막습니다."
										+ " 정답이 바뀌어야 하는 변경이면 Pack 을 파일로 고쳐 다시 적재하세요."
										: " 이미 만들어진 조치는 그대로이고 다음 변동부터 새 규칙이 걸립니다.");
		checks.add(new Check("REPLAY", "저장된 변동을 작업 사본의 규칙으로 다시 평가한다", replayOk, true, replayed));

		boolean deployable = checks.stream().allMatch(one -> one.ok() || !one.blocking());
		return new Checks(packId, deployable, preview == null ? null : preview.check().packVersion(),
				preview == null ? null : preview.check().changeCount(), checks, evaluated, truncated, differences);
	}

	/** 배포하면 될 것. 적재가 받지 않는 변경이면 pack 의 거부를 그대로 던진다: 점검이 그 까닭을 적는다. */
	private RuleDrafts.Preview previewOf(String packId) {
		try {
			return this.drafts.preview(packId, this.clock.instant(), this.loading.inputSourcesWithEditions(packId));
		}
		catch (RuleDraftRejectedException e) {
			throw rejected(e);
		}
		catch (PackInvalidException e) {
			throw PackLoadRejectedException.invalidRule(e.problems());
		}
	}

	// ── 옮겨 담기와 확인 ────────────────────────────────────────────────────────

	private State state(PackDefinition stored, Optional<RuleDraft> found) {
		if (found.isEmpty()) {
			return new State(stored.packId(), stored.packVersion(), null);
		}
		RuleDraft draft = found.get();
		List<DraftRule> rules = new ArrayList<>();
		for (RuleDefinition rule : draft.rules()) {
			Optional<RuleDefinition> before = stored.rules().stream().filter(one -> one.ruleNo().equals(rule.ruleNo())).findFirst();
			rules.add(new DraftRule(before.isEmpty() ? "ADDED" : before.get().equals(rule) ? "SAME" : "CHANGED",
					PackDefinitionResponse.rule(rule)));
		}
		List<PackDefinitionResponse.Rule> removed = stored.rules()
			.stream()
			.filter(before -> draft.rules().stream().noneMatch(rule -> rule.ruleNo().equals(before.ruleNo())))
			.map(PackDefinitionResponse::rule)
			.toList();
		return new State(stored.packId(), stored.packVersion(),
				new Draft(draft.baseVersion(), draft.status().name(), draft.contentHash(), draft.createdBy(),
						draft.createdAt().toString(), draft.note(), draft.submittedBy(),
						draft.submittedAt() == null ? null : draft.submittedAt().toString(), draft.decidedBy(),
						draft.decidedAt() == null ? null : draft.decidedAt().toString(), draft.decisionComment(), rules, removed,
						draft.changes()
							.stream()
							.map(change -> new Change(change.position(), change.changedAt().toString(), change.changedBy(),
									change.kind().name(), change.ruleNo(), change.label()))
							.toList(),
						draft.decisionTables().stream()
							.map(table -> PackDefinitionResponse.DecisionTable.of(table, draft.rules()))
							.toList(),
						ontology(stored, draft.ontology())));
	}

	/** 작업 사본의 정의를 적재된 정의와 견줘 상태를 붙인다. 이름의 글자 코드 순이다 (pack 이 준 차례). */
	private static Ontology ontology(PackDefinition stored, RuleDraft.Ontology draft) {
		Map<String, String> typeLabels = new java.util.TreeMap<>();
		stored.entityTypes().forEach(type -> typeLabels.put(type.name(), type.label()));
		Map<String, String> relationLabels = new java.util.TreeMap<>();
		stored.relationTypes().forEach(relation -> relationLabels.put(relation.name(), relation.label()));
		Map<String, com.altumlab.tabnit.pack.AttributeDefinition> attributes = new java.util.TreeMap<>();
		stored.attributes().forEach(attribute -> attributes.put(attribute.name(), attribute));
		return new Ontology(draft.changed(),
				draft.entityTypes().stream()
					.map(type -> new Labeled(type.name(), type.label(), state(typeLabels.get(type.name()), type.label()),
							type.parents(), null, null, null))
					.toList(),
				draft.relationTypes().stream()
					.map(relation -> new Labeled(relation.name(), relation.label(),
							state(relationLabels.get(relation.name()), relation.label()), null, relation.sourceType(),
							relation.targetType(), relation.impactDirection().name()))
					.toList(),
				draft.attributes().stream().map(attribute -> {
					com.altumlab.tabnit.pack.AttributeDefinition before = attributes.get(attribute.name());
					return new DraftAttribute(attribute.name(), attribute.label(), attribute.entityType(), attribute.valueFormat().name(),
							attribute.sensitive(), before == null ? "ADDED" : before.equals(attribute) ? "SAME" : "CHANGED",
							// 적재된 것과 견준 가림의 변화: 승인하는 사람이 가림이 풀리는 것을 알아보게 한다 (D2 AD-587).
							before == null || before.sensitive() == attribute.sensitive() ? null : attribute.sensitive() ? "ON" : "OFF");
				}).toList());
	}

	private static String state(String before, String now) {
		return before == null ? "ADDED" : before.equals(now) ? "SAME" : "CHANGED";
	}

	private PackDefinition stored(String packId) {
		return (packId.indexOf('\u0000') >= 0 ? Optional.<PackDefinition>empty() : this.packs.find(packId))
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_NOT_FOUND", "packId",
					"Pack " + packId + " 이 적재되어 있지 않습니다. Pack 의 식별자를 확인하세요."));
	}

	private static String requirePackId(String packId) {
		if (packId == null || packId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		return packId;
	}

	private static String packId(Map<String, Object> request) {
		Object packId = request.get("packId");
		if (!(packId instanceof String name) || name.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		if (!PackLoading.isAcceptableName(name)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_PACK_ID", "packId",
					"Pack 의 이름에 쓸 수 없는 글자가 있거나 너무 깁니다. 영어 소문자, 숫자, 붙임표(-)만 써서 100자 이하로 적어 다시 보내세요.");
		}
		AuditTrail.target("packId", name);
		return name;
	}

	/** 쓴 사람과 승인한 사람이 사람 둘이게, 로그인한 사용자만 받는다 (Pack 적재의 승인과 같다: D2 AD-502). */
	private static String actor(Authentication authentication) {
		if (authentication == null || authentication instanceof ApiTokenFilter.TokenAuthentication) {
			throw new ApiProblemException(HttpStatus.FORBIDDEN, "RULE_DRAFT_NEEDS_LOGIN", null,
					"규칙의 작업 사본은 로그인한 사용자만 다룹니다. 토큰으로는 할 수 없습니다. Pack 관리 권한이 있는 사용자가 로그인해 하세요.");
		}
		return authentication.getName();
	}

	private static String text(Map<String, Object> request, String field) {
		Object value = request.get(field);
		if (value == null) {
			return null;
		}
		if (!(value instanceof String text) || text.codePointCount(0, text.length()) > 1000 || text.indexOf('\u0000') >= 0) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_BODY", field,
					field + " 은(는) 1000자 이하의 글자로 적어 다시 보내세요.");
		}
		return text;
	}

	/** pack 의 거부를 응답의 모양으로 바꾼다. */
	/** pack 이 거부한 것을 작업 사본의 주소들이 쓰는 오류로 바꾼다. 초안을 청하는 주소도 같은 것을 쓴다 (카드 N-07). */
	static <T> T guarded(Supplier<T> work) {
		try {
			return work.get();
		}
		catch (RuleDraftRejectedException e) {
			throw rejected(e);
		}
		catch (PackInvalidException e) {
			throw PackLoadRejectedException.invalidRule(e.problems());
		}
		catch (PackChangeRejectedException e) {
			// 적재가 받지 않는 것 (버전을 올릴 수 없는 Pack 따위): pack 이 준 까닭을 그대로 알린다.
			throw PackLoadRejectedException.changeRejected(e.reasons());
		}
	}

	private static ApiProblemException rejected(RuleDraftRejectedException e) {
		return switch (e.reason()) {
			case NO_PACK -> new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_NOT_FOUND", "packId", e.getMessage());
			case NOT_FOUND -> new ApiProblemException(HttpStatus.NOT_FOUND, "RULE_DRAFT_NOT_FOUND", null, e.getMessage());
			case RULE_NOT_FOUND -> new ApiProblemException(HttpStatus.NOT_FOUND, "RULE_NOT_FOUND", "ruleNo", e.getMessage());
			case DEFINITION_NOT_EDITABLE ->
				new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DEFINITION_EDIT", "name", e.getMessage());
			case ROW_LOSES_CONDITIONS -> new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_RULE", "table.rows", e.getMessage());
			case RULE_IN_TABLE -> new ApiProblemException(HttpStatus.CONFLICT, "RULE_IN_DECISION_TABLE", "ruleNo", e.getMessage());
			case NO_ARCHIVE -> new ApiProblemException(HttpStatus.CONFLICT, "RULE_DRAFT_NO_ARCHIVE", null, e.getMessage());
			case EXISTS -> new ApiProblemException(HttpStatus.CONFLICT, "RULE_DRAFT_EXISTS", null, e.getMessage());
			case NOT_EDITABLE -> new ApiProblemException(HttpStatus.CONFLICT, "RULE_DRAFT_NOT_EDITABLE", null, e.getMessage());
			case NOTHING_CHANGED -> new ApiProblemException(HttpStatus.CONFLICT, "RULE_DRAFT_NOTHING_CHANGED", null, e.getMessage());
			case NOT_IN_REVIEW -> new ApiProblemException(HttpStatus.CONFLICT, "RULE_DRAFT_NOT_IN_REVIEW", null, e.getMessage());
			case SAME_PERSON -> new ApiProblemException(HttpStatus.CONFLICT, "RULE_DRAFT_SAME_PERSON", null, e.getMessage());
			case NOT_APPROVED -> new ApiProblemException(HttpStatus.CONFLICT, "RULE_DRAFT_NOT_APPROVED", null, e.getMessage());
			case NOT_SHADOW -> new ApiProblemException(HttpStatus.CONFLICT, "RULE_DRAFT_NOT_SHADOW", null, e.getMessage());
			case PACK_CHANGED -> new ApiProblemException(HttpStatus.CONFLICT, "RULE_DRAFT_PACK_CHANGED", null, e.getMessage());
		};
	}

	/** 요청의 결정표 (규격의 DecisionTable, 격자의 모양)를 pack 의 표와 행의 규칙으로 옮긴다. 모양만 본다. */
	static final class TableRequests {

		private TableRequests() {
		}

		static com.altumlab.tabnit.pack.DecisionTableDraft table(Object value) {
			if (!(value instanceof Map<?, ?> table)) {
				throw invalid("table", "결정표가 없거나 모양이 틀렸습니다. 규격의 DecisionTable 의 모양으로 넣어 다시 보내세요.");
			}
			String tableNo = text(table, "tableNo", "table.tableNo");
			String label = text(table, "label", "table.label");
			if (!(table.get("uniqueRows") instanceof Boolean uniqueRows)) {
				throw invalid("table.uniqueRows", "조건이 같은 행을 두지 않는지를 true 나 false 로 적으세요.");
			}
			RuleSubject appliesTo = subject(text(table, "appliesTo", "table.appliesTo"), "table.appliesTo", false);
			String targetType = text(table, "targetType", "table.targetType");
			List<com.altumlab.tabnit.pack.DecisionTableDefinition.Column> columns = new ArrayList<>();
			int index = 0;
			for (Object item : list(table, "columns", "table.columns")) {
				String at = "table.columns[" + index++ + "]";
				if (!(item instanceof Map<?, ?> column)) {
					throw invalid(at, "열의 모양이 틀렸습니다.");
				}
				RuleSubject subject = subject(text(column, "subject", at + ".subject"), at + ".subject", true);
				Object linkedBy = column.get("linkedBy");
				if (linkedBy != null && !(linkedBy instanceof String)) {
					throw invalid(at + ".linkedBy", "관계 유형의 이름을 글자로 적으세요.");
				}
				RuleOperator operator = null;
				String name = text(column, "operator", at + ".operator");
				for (RuleOperator candidate : RuleOperator.values()) {
					if (candidate.name().equals(name)) {
						operator = candidate;
					}
				}
				if (operator == null) {
					throw invalid(at + ".operator", "모르는 비교입니다: " + name + ".");
				}
				columns.add(new com.altumlab.tabnit.pack.DecisionTableDefinition.Column(subject,
						"".equals(linkedBy) ? null : (String) linkedBy, text(column, "attributeName", at + ".attributeName"), operator));
			}
			List<com.altumlab.tabnit.pack.DecisionTableDraft.Row> rows = new ArrayList<>();
			index = 0;
			for (Object item : list(table, "rows", "table.rows")) {
				String at = "table.rows[" + index++ + "]";
				if (!(item instanceof Map<?, ?> row)) {
					throw invalid(at, "행의 모양이 틀렸습니다.");
				}
				List<?> cells = list(row, "cells", at + ".cells");
				if (cells.size() != columns.size()) {
					throw invalid(at + ".cells", "칸의 수 (" + cells.size() + ")가 열의 수 (" + columns.size() + ")와 다릅니다. 열마다 칸 하나를"
							+ " 적으세요 (조건이 없는 칸은 빈 목록).");
				}
				List<List<String>> read = new ArrayList<>();
				for (int c = 0; c < cells.size(); c++) {
					if (!(cells.get(c) instanceof List<?> values)) {
						throw invalid(at + ".cells[" + c + "]", "칸은 값의 목록입니다.");
					}
					List<String> cell = new ArrayList<>();
					for (Object one : values) {
						if (!(one instanceof String text) || text.isEmpty() || text.indexOf('\u0000') >= 0
								|| text.codePointCount(0, text.length()) > 2000
								|| !java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
							throw invalid(at + ".cells[" + c + "]", "값은 비어 있지 않은 2000자 이하의 글자입니다.");
						}
						cell.add(text);
					}
					read.add(cell);
				}
				if (!(row.get("priority") instanceof Integer priority) || !(row.get("dueInDays") instanceof Integer dueInDays)
						|| !(row.get("enabled") instanceof Boolean enabled)) {
					throw invalid(at, "우선순위 (priority)와 기한 (dueInDays)은 정수로, 켜짐 (enabled)은 true 나 false 로 적으세요.");
				}
				rows.add(new com.altumlab.tabnit.pack.DecisionTableDraft.Row(text(row, "ruleNo", at + ".ruleNo"),
						text(row, "label", at + ".label"), priority, enabled, read, text(row, "actionText", at + ".actionText"),
						dueInDays));
			}
			return new com.altumlab.tabnit.pack.DecisionTableDraft(tableNo, label, uniqueRows, appliesTo, targetType, columns, rows);
		}

		private static RuleSubject subject(String name, String field, boolean linkedAllowed) {
			for (RuleSubject subject : RuleSubject.values()) {
				if (subject.name().equals(name) && (linkedAllowed || subject != RuleSubject.LINKED_TARGET)) {
					return subject;
				}
			}
			throw invalid(field, "모르는 대상입니다: " + name + ".");
		}

		private static List<?> list(Map<?, ?> from, String key, String field) {
			if (!(from.get(key) instanceof List<?> list) || list.isEmpty()) {
				throw invalid(field, "하나 이상의 목록이어야 합니다.");
			}
			return list;
		}

		private static String text(Map<?, ?> from, String key, String field) {
			if (!(from.get(key) instanceof String text) || text.isEmpty() || text.indexOf('\u0000') >= 0
					|| text.codePointCount(0, text.length()) > 2000
					|| !java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
				throw invalid(field, "비어 있지 않은 2000자 이하의 글자를 넣어 다시 보내세요.");
			}
			return text;
		}

		private static ApiProblemException invalid(String field, String message) {
			return new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_RULE", field, "결정표의 " + field + ": " + message);
		}
	}

	/** 요청의 규칙 (규격의 PackRule)을 pack 의 규칙으로 옮긴다. 뜻이 맞는지는 pack 이 본다: 여기서는 모양만 본다. */
	static final class RuleRequests {

		private RuleRequests() {
		}

		static RuleDefinition rule(Object value) {
			Map<?, ?> rule = map(value, "rule");
			List<RuleCondition> conditions = new ArrayList<>();
			int index = 0;
			for (Object item : list(rule, "conditions", "rule.conditions")) {
				String at = "rule.conditions[" + index++ + "]";
				Map<?, ?> condition = map(item, at);
				String compareTo = optional(condition, "compareTo", at + ".compareTo");
				// 서로 어긋나는 것은 말없이 버리지 않고 거부한다: 넣은 것과 저장되는 것이 같아야 한다.
				boolean onAttribute = optional(condition, "attributeName", at + ".attributeName") != null;
				boolean hasValues = !strings(condition, "values", at + ".values").isEmpty();
				if (!onAttribute && (optional(condition, "operator", at + ".operator") != null || hasValues
						|| (compareTo != null && !"VALUE".equals(compareTo)))) {
					throw invalid(at, "속성을 보지 않는 조건에는 비교 (operator), 값 (values), 견줄 것 (compareTo)을 적지 않습니다.");
				}
				if (hasValues && compareTo != null && !"VALUE".equals(compareTo)) {
					throw invalid(at + ".values", "판의 적용일이나 다른 속성과 견주는 조건에는 값을 적지 않습니다.");
				}
				String operator = optional(condition, "operator", at + ".operator");
				String typeIs = optional(condition, "typeIs", at + ".typeIs");
				String subject = required(condition, "subject", at + ".subject");
				boolean linked = optional(condition, "linkedBy", at + ".linkedBy") != null;
				if (onAttribute == (typeIs != null)) {
					throw invalid(at, "조건은 유형을 보거나 (typeIs) 속성을 보거나 (attributeName) 둘 가운데 하나입니다. 하나만 적으세요.");
				}
				if (onAttribute && operator == null) {
					throw invalid(at + ".operator", "속성을 보는 조건에는 비교 (operator)를 적으세요.");
				}
				boolean presence = "HAS_VALUE".equals(operator) || "HAS_NO_VALUE".equals(operator);
				boolean toValue = compareTo == null || "VALUE".equals(compareTo);
				if (presence && (hasValues || !toValue)) {
					throw invalid(at, "값이 있는지를 보는 비교에는 값도 견줄 것도 적지 않습니다.");
				}
				if (onAttribute && !presence && toValue && !hasValues) {
					throw invalid(at + ".values", "견줄 값을 적으세요.");
				}
				if ("ATTRIBUTE".equals(compareTo) && (optional(condition, "compareSubject", at + ".compareSubject") == null
						|| optional(condition, "compareAttributeName", at + ".compareAttributeName") == null)) {
					throw invalid(at, "다른 속성과 견줄 때는 견줄 대상 (compareSubject)과 견줄 속성 (compareAttributeName)을 함께 적으세요.");
				}
				if ("LINKED_TARGET".equals(subject) != linked) {
					throw invalid(at + ".linkedBy", "이어진 관계 유형 (linkedBy)은 이어진 대상 (LINKED_TARGET)을 보는 조건에만, 반드시 적습니다.");
				}
				if (!"ATTRIBUTE".equals(compareTo) && (optional(condition, "compareSubject", at + ".compareSubject") != null
						|| optional(condition, "compareAttributeName", at + ".compareAttributeName") != null)) {
					throw invalid(at, "견줄 대상과 견줄 속성은 다른 속성과 견줄 때 (compareTo 가 ATTRIBUTE)만 적습니다.");
				}
				conditions.add(new RuleCondition(named(RuleSubject.class, required(condition, "subject", at + ".subject"), at + ".subject"),
						optional(condition, "typeIs", at + ".typeIs"), optional(condition, "attributeName", at + ".attributeName"),
						optionalNamed(RuleOperator.class, optional(condition, "operator", at + ".operator"), at + ".operator"),
						strings(condition, "values", at + ".values"),
						compareTo == null ? RuleCompareTo.VALUE : named(RuleCompareTo.class, compareTo, at + ".compareTo"),
						optionalNamed(RuleSubject.class, optional(condition, "compareSubject", at + ".compareSubject"),
								at + ".compareSubject"),
						optional(condition, "compareAttributeName", at + ".compareAttributeName"),
						optional(condition, "linkedBy", at + ".linkedBy")));
			}
			List<RuleChangeKind> kinds = strings(rule, "changeKinds", "rule.changeKinds").stream()
				.map(kind -> named(RuleChangeKind.class, kind, "rule.changeKinds"))
				.distinct()
				.sorted()
				.toList();
			if (kinds.isEmpty()) {
				throw invalid("rule.changeKinds", "어떤 종류의 변동에 걸리는지를 하나 이상 적으세요 (ADDED, CHANGED, REMOVED).");
			}
			if ((optional(rule, "dueFromSubject", "rule.dueFromSubject") == null) != (optional(rule, "dueFromProperty",
					"rule.dueFromProperty") == null)) {
				throw invalid("rule.dueFromSubject", "기한을 세는 대상 (dueFromSubject)과 날짜 속성 (dueFromProperty)은 함께 적거나 함께 비웁니다.");
			}
			if ("LINKED_TARGET".equals(rule.get("appliesTo"))) {
				throw invalid("rule.appliesTo", "조치의 대상은 변동 대상 (CHANGE_TARGET)이나 영향 대상 (IMPACT_TARGET)입니다.");
			}
			if (optional(rule, "assigneeRole", "rule.assigneeRole") == null
					&& optional(rule, "assigneeScopeProperty", "rule.assigneeScopeProperty") != null) {
				throw invalid("rule.assigneeScopeProperty", "범위를 견줄 속성은 담당자를 정하는 역할 (assigneeRole)과 함께 적습니다.");
			}
			if (!(rule.get("enabled") instanceof Boolean)) {
				throw invalid("rule.enabled", "켜져 있는지를 true 나 false 로 적으세요.");
			}
			// 되풀이의 창과 수 (D2 AD-570): 함께 적거나 함께 비우고, 범위 안의 정수다.
			Integer repeatWithinDays = optionalInteger(rule, "repeatWithinDays", "rule.repeatWithinDays", 0,
					RuleDefinition.MAX_REPEAT_WITHIN_DAYS);
			Integer repeatAtLeast = optionalInteger(rule, "repeatAtLeast", "rule.repeatAtLeast", RuleDefinition.MIN_REPEAT_AT_LEAST,
					RuleDefinition.MAX_REPEAT_AT_LEAST);
			if ((repeatWithinDays == null) != (repeatAtLeast == null)) {
				throw invalid("rule.repeatWithinDays", "되풀이의 창의 길이 (repeatWithinDays)와 변동의 수 (repeatAtLeast)는 함께 적거나 함께 비웁니다.");
			}
			return new RuleDefinition(required(rule, "ruleNo", "rule.ruleNo"), required(rule, "label", "rule.label"),
					integer(rule, "priority", "rule.priority"), kinds,
					named(RuleSubject.class, required(rule, "appliesTo", "rule.appliesTo"), "rule.appliesTo"),
					required(rule, "targetType", "rule.targetType"), conditions, required(rule, "actionText", "rule.actionText"),
					integer(rule, "dueInDays", "rule.dueInDays"), strings(rule, "inputSources", "rule.inputSources"),
					strings(rule, "changedAttributes", "rule.changedAttributes"),
					strings(rule, "changedRelationTypes", "rule.changedRelationTypes"),
					optionalNamed(RuleSubject.class, optional(rule, "dueFromSubject", "rule.dueFromSubject"), "rule.dueFromSubject"),
					optional(rule, "dueFromProperty", "rule.dueFromProperty"),
					!(rule.get("enabled") instanceof Boolean enabled) || enabled, optional(rule, "assigneeRole", "rule.assigneeRole"),
					optional(rule, "assigneeScopeProperty", "rule.assigneeScopeProperty"), repeatWithinDays, repeatAtLeast);
		}

		private static Map<?, ?> map(Object value, String field) {
			if (!(value instanceof Map<?, ?> map)) {
				throw invalid(field, "규칙의 정의가 없거나 모양이 틀렸습니다. 규격의 PackRule 의 모양으로 넣어 다시 보내세요.");
			}
			return map;
		}

		private static List<?> list(Map<?, ?> from, String key, String field) {
			Object value = from.get(key);
			if (value == null) {
				return List.of();
			}
			if (!(value instanceof List<?> list)) {
				throw invalid(field, "목록이어야 합니다. 대괄호로 감싼 목록으로 넣어 다시 보내세요.");
			}
			return list;
		}

		private static List<String> strings(Map<?, ?> from, String key, String field) {
			List<String> out = new ArrayList<>();
			for (Object item : list(from, key, field)) {
				if (!(item instanceof String text) || text.isEmpty() || text.indexOf('\u0000') >= 0
						|| text.codePointCount(0, text.length()) > 2000
						|| !java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
					throw invalid(field, "비어 있지 않은, 2000자 이하의 읽을 수 있는 글자의 목록이어야 합니다.");
				}
				out.add(text);
			}
			return out;
		}

		private static String required(Map<?, ?> from, String key, String field) {
			String value = optional(from, key, field);
			if (value == null) {
				throw invalid(field, "값이 없습니다. 비어 있지 않은 글자를 넣어 다시 보내세요.");
			}
			return value;
		}

		private static String optional(Map<?, ?> from, String key, String field) {
			Object value = from.get(key);
			if (value == null || "".equals(value)) {
				return null;
			}
			if (!(value instanceof String text) || text.indexOf('\u0000') >= 0 || text.codePointCount(0, text.length()) > 2000) {
				throw invalid(field, "2000자 이하의 글자여야 합니다.");
			}
			// 짝이 없는 대리 글자는 파일로 쓸 수 없다: 입력의 문제로 알린다.
			if (!java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
				throw invalid(field, "글자로 읽을 수 없는 값이 들어 있습니다. 다시 적어 보내세요.");
			}
			return text;
		}

		private static int integer(Map<?, ?> from, String key, String field) {
			if (!(from.get(key) instanceof Integer number)) {
				throw invalid(field, "정수가 없거나 틀렸습니다. 정수를 넣어 다시 보내세요.");
			}
			return number;
		}

		private static Integer optionalInteger(Map<?, ?> from, String key, String field, int least, int most) {
			Object value = from.get(key);
			if (value == null) {
				return null;
			}
			if (!(value instanceof Integer number) || number < least || number > most) {
				throw invalid(field, least + " 부터 " + most + " 까지의 정수를 넣거나 비워 다시 보내세요.");
			}
			return number;
		}

		private static <E extends Enum<E>> E optionalNamed(Class<E> type, String name, String field) {
			return name == null ? null : named(type, name, field);
		}

		private static <E extends Enum<E>> E named(Class<E> type, String name, String field) {
			for (E value : type.getEnumConstants()) {
				if (value.name().equals(name)) {
					return value;
				}
			}
			List<String> names = new ArrayList<>();
			for (E value : type.getEnumConstants()) {
				names.add(value.name());
			}
			throw invalid(field, "모르는 값입니다: " + name + ". 쓸 수 있는 값: " + String.join(", ", names) + ".");
		}

		private static ApiProblemException invalid(String field, String message) {
			return new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_RULE", field, "규칙의 " + field + ": " + message);
		}
	}
}
