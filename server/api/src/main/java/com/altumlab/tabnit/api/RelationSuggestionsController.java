package com.altumlab.tabnit.api;

import com.altumlab.tabnit.assist.AssistModel;
import com.altumlab.tabnit.assist.ModelUnavailableException;
import com.altumlab.tabnit.assist.RelationSuggester;
import com.altumlab.tabnit.assist.RelationSuggestions;
import com.altumlab.tabnit.assist.UnreadableSuggestionException;
import com.altumlab.tabnit.core.AttributeValue;
import com.altumlab.tabnit.core.AttributeValueQuery;
import com.altumlab.tabnit.core.EntityPage;
import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.core.EntityRef;
import com.altumlab.tabnit.core.EntitySearchQuery;
import com.altumlab.tabnit.core.Relation;
import com.altumlab.tabnit.core.RelationQuery;
import com.altumlab.tabnit.link.DirectRegistration;
import com.altumlab.tabnit.link.EditionRecords;
import com.altumlab.tabnit.link.RelationRegistration;
import com.altumlab.tabnit.pack.AttributeDefinition;
import com.altumlab.tabnit.pack.EntityTypeDefinition;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackDefinitions;
import com.altumlab.tabnit.pack.RelationTypeDefinition;
import com.altumlab.tabnit.pack.ValueFormat;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 관계의 제안 (AI 기능의 7-5, 카드 N-06. D7 10-3절, 설계 문서 4절의 둘째 바탕): 사람이 청하면 개체의 글 (속성의 값)에서
 * 관계로 보이는 쌍을 모델에게 물어 제안으로 저장하고, 사람이 확인한 것만 관계의 등록으로 엔진에 넘긴다. 청에 글을 실으면
 * (셋째 바탕: 사람이 붙여 넣은 글) 개체의 글이 아니라 그 글에서 찾는다: 그 글은 저장하지 않고 근거의 구절만 제안에 남는다.
 *
 * <p>받고, 확인하고, 넘기고, 돌려준다. 제품의 자료를 읽어 모델에 건네는 일과 권한의 확인은 여기서 한다 (모듈 assist 는 자료를
 * 읽지 않는다). 물음을 만들고 답에서 받을 것을 고르는 규칙은 assist 의 {@link RelationSuggester}, 저장은
 * {@link RelationSuggestions}, 확인한 쌍을 관계로 넣는 규칙은 link 의 {@link RelationRegistration} 이 정한다: 엔진에 새
 * 입력 길을 만들지 않는다. <b>모델 자리가 꺼져 있으면 (기본) 세 주소 모두 409 로 답하고 아무것도 읽지 않는다.</b>
 *
 * <p>가릴 속성의 값은 모델에 보내지 않는다 (D7 2절 "속성의 가림"): 읽을 글과 이름에서 뺀다.
 */
@RestController
class RelationSuggestionsController {

	static final String PATH = "/api/v1/relation-suggestions";

	static final String DECISIONS_PATH = "/api/v1/relation-suggestion-decisions";

	/** 한 번에 읽는 개체의 수. */
	private static final int PAGE = 200;

	/** 근거의 바탕: 개체의 글 (속성의 값), 사람이 붙여 넣은 글. 규격의 RelationSuggestionEvidence.basis. */
	static final String BASIS_ENTITY_TEXT = "ENTITY_TEXT";

	static final String BASIS_PASTED_TEXT = "PASTED_TEXT";

	private final ModelSlot modelSlot;

	/** 모델에 보내고 받는 것의 한도. 설치 설정이다 (D2 AD-631). */
	private final RelationSuggestionLimits limits;

	/**
	 * 청이 돌고 있는 Pack. 같은 Pack 에 청이 도는 동안의 청은 받지 않는다 (D2 AD-631): 청 하나가 모델을 여러 번 불러 오래
	 * 걸리는데, 겹치면 모델을 두 배로 부르고 같은 쌍을 두 번 묻는다. 앱은 하나다.
	 */
	private final Set<String> suggesting = java.util.concurrent.ConcurrentHashMap.newKeySet();

	private final RelationSuggestions store;

	private final PackDefinitions packs;

	private final EntitySearchQuery search;

	private final EntityQuery entities;

	private final AttributeValueQuery values;

	private final RelationQuery relations;

	private final EditionProcessing processing;

	private final EditionRecords editions;

	private final EntityViews entityViews;

	private final Clock clock;

	private final ZoneId installationZone;

	/**
	 * 제안 하나를 정하는 일은 한 번에 하나씩 한다. 확인 (관계를 등록하고 그 뒤에 제안을 적는다)과 물리침이 겹쳐, 관계는
	 * 등록됐는데 제안은 물리친 것으로 남는 일이 없게 한다. 제안의 식별자로 가른 잠금이다 (앱은 하나다).
	 */
	private final java.util.concurrent.locks.ReentrantLock[] deciding = new java.util.concurrent.locks.ReentrantLock[64];

	RelationSuggestionsController(ModelSlot modelSlot, RelationSuggestionLimits limits, RelationSuggestions store, PackDefinitions packs,
			EntitySearchQuery search, EntityQuery entities, AttributeValueQuery values, RelationQuery relations,
			EditionProcessing processing, EditionRecords editions, EntityViews entityViews, Clock clock, ZoneId installationZone) {
		this.modelSlot = modelSlot;
		this.limits = limits;
		this.store = store;
		this.packs = packs;
		this.search = search;
		this.entities = entities;
		this.values = values;
		this.relations = relations;
		this.processing = processing;
		this.editions = editions;
		this.entityViews = entityViews;
		this.clock = clock;
		this.installationZone = installationZone;
		for (int i = 0; i < this.deciding.length; i++) {
			this.deciding[i] = new java.util.concurrent.locks.ReentrantLock();
		}
	}

	// ── 답의 모양 ───────────────────────────────────────────────────

	/**
	 * 규격의 RelationSuggestionEvidence: 근거. 어느 개체의 어느 속성의 글의 어느 구절인가. 붙여 넣은 글에서 찾은 것은
	 * 구절뿐이다 (개체와 속성이 null).
	 *
	 * @param basis 근거의 바탕
	 * @param text 근거의 글. 가렸으면 null
	 * @param masked 가릴 속성의 글이라 이 요청에 주지 않았는가
	 */
	record Evidence(String basis, String entityId, String attribute, String attributeLabel, String text, boolean masked) {
	}

	/** 규격의 RelationSuggestion. */
	record Item(String id, String relationType, String relationTypeLabel, EntityViews.Item from, EntityViews.Item to,
			LocalDate asOf, Evidence evidence, BigDecimal confidence, String modelName, String status, String requestedBy,
			Instant requestedAt, String decidedBy, Instant decidedAt, String decisionNote, String editionId) {
	}

	/** 규격의 RelationSuggestionList. */
	record Listed(String packId, int total, int offset, int limit, List<Item> suggestions) {
	}

	/**
	 * 규격의 RelationSuggestionResult: 모델에게 청한 결과와 그 Pack 의 제안 모두.
	 *
	 * @param requestCount 모델에 물은 횟수
	 * @param acceptedCount 제안으로 넣은 수
	 * @param discardedExisting 이미 관계로 있거나 앞서 제안된 쌍이어서 넣지 않은 수
	 */
	record Suggested(String packId, String relationType, LocalDate asOf, String modelName, int requestCount, int acceptedCount,
			int discardedUnknownEntity, int discardedMissingEvidence, int discardedExisting, int discardedMalformed, int total,
			int offset, int limit, List<Item> suggestions) {
	}

	/**
	 * 규격의 RelationSuggestionDecision.
	 *
	 * @param relation 확인해서 등록한 관계. 물리쳤거나 이미 등록되어 있던 것으로 닫았으면 null
	 * @param alreadyRegistered 확인했는데 그 관계가 직접 등록의 판으로 이미 있어, 다시 등록하지 않고 그 판으로 제안을 닫았는가
	 */
	record Decided(Item suggestion, RelationRegistrations.View relation, boolean processingNotStarted, boolean alreadyRegistered) {
	}

	// ── 청하기 ─────────────────────────────────────────────────────

	/**
	 * 모델에게 관계로 보이는 쌍을 제안받는다 (규격의 suggestRelations). 사람이 청할 때만 모델을 부른다. 받은 것은 제안의 상태로만
	 * 저장한다: 사람이 확인해야 관계가 된다.
	 */
	@PostMapping(PATH)
	@Audited(action = "suggestRelations")
	Suggested suggest(@RequestBody Map<String, Object> request, Authentication authentication) {
		RelationSuggestions suggestions = required();
		AssistModel model = this.modelSlot.required();
		if (model.chatModel() == null) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "DOCUMENT_MODEL_DISABLED", null,
					"이 서버에는 대화의 모델이 정해져 있지 않습니다. 서버를 운영하는 사람이 설치 설정에 대화의 모델의 이름을 적어야 합니다.");
		}
		String packId = text(request.get("packId"), "MISSING_PACK_ID", "packId", "Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를"
				+ " 넣어 다시 보내세요.");
		AuditTrail.target("packId", packId);
		String relationType = text(request.get("relationType"), "MISSING_RELATION_TYPE", "relationType",
				"관계 유형이 없습니다. relationType 에 제안받을 관계의 유형을 넣어 다시 보내세요.");
		AuditTrail.target("relationType", relationType);
		LocalDate asOf = asOf(request.get("asOf"));
		AuditTrail.asOf(asOf);
		String pasted = pasted(request);
		PackDefinition pack = pack(packId);
		RelationTypeDefinition relation = pack.relationTypes().stream().filter(one -> one.name().equals(relationType)).findFirst()
			.orElseThrow(() -> new ApiProblemException(HttpStatus.BAD_REQUEST, "UNKNOWN_RELATION_TYPE", "relationType",
					"Pack " + packId + " 에 관계 유형 " + relationType + " 이(가) 없습니다. Pack 정의 화면에서 관계 유형의 이름을 확인하세요."));

		// 같은 Pack 에 청이 도는 동안의 청은 받지 않는다 (모델을 부르지 않는다). 끝나면 (실패로 끝나도) 자리를 내놓는다.
		if (!this.suggesting.add(packId)) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "RELATION_SUGGESTION_IN_PROGRESS", "packId",
					"Pack " + packId + " 에 관계의 제안을 받는 청이 이미 돌고 있습니다. 그 청이 끝난 뒤에 다시 청하세요.");
		}
		try {
			return suggestOnce(suggestions, model, pack, relation, asOf, pasted, authentication.getName());
		}
		finally {
			this.suggesting.remove(packId);
		}
	}

	private Suggested suggestOnce(RelationSuggestions suggestions, AssistModel model, PackDefinition pack,
			RelationTypeDefinition relation, LocalDate asOf, String pasted, String actor) {
		String packId = pack.packId();
		String relationType = relation.name();
		// 관계의 양 끝에 올 수 있는, 그 날에 유효한 개체. 하위 유형의 개체도 든다.
		List<EntityRef> sources = endsOf(pack, relation.sourceType(), asOf, "출발");
		List<EntityRef> targets = endsOf(pack, relation.targetType(), asOf, "도착");
		Map<String, List<RelationSuggester.Text>> texts = new LinkedHashMap<>();
		Map<String, List<String>> names = new LinkedHashMap<>();
		readTexts(pack, sources, asOf, texts, names);
		readTexts(pack, targets, asOf, texts, names);
		if (pasted != null) {
			return suggestFromText(suggestions, model, pack, relation, asOf, pasted, sources, named(sources, names), named(targets, names),
					actor);
		}
		List<RelationSuggester.Reader> sourceReaders = readers(sources, texts);
		List<RelationSuggester.Reader> targetReaders = readers(targets, texts);
		// 양 끝에 올 수 있는 유형이 같은 관계 유형 (같은 유형끼리 잇는 관계)은 한 번만 묻는다: 글도 한 번만 센다.
		boolean sameEnds = withSubtypes(pack, relation.sourceType()).equals(withSubtypes(pack, relation.targetType()));
		long chars = RelationSuggester.textChars(sourceReaders) + (sameEnds ? 0 : RelationSuggester.textChars(targetReaders));
		if (chars > this.limits.maxChars()) {
			throw new ApiProblemException(HttpStatus.UNPROCESSABLE_CONTENT, "RELATION_SUGGESTION_INPUT_TOO_LARGE", "relationType",
					"이 관계 유형의 양 끝의 개체의 글이 " + chars + "자로, 모델에 보내는 한도 (" + this.limits.maxChars() + "자)를 넘습니다. 제안을 받지"
							+ " 못합니다. 관계는 손으로 등록할 수 있습니다.");
		}
		Set<RelationSuggester.Pair> related = related(relationType, sources, asOf);
		Set<RelationSuggester.Pair> known = known(suggestions, packId, relationType, related);
		Set<RelationSuggester.Pair> blocking = reverseBlocking(suggestions, packId, relationType, related);

		// 두 갈래로 묻는다: 출발 쪽의 글이 도착 쪽을 가리키는가, 도착 쪽의 글이 출발 쪽을 가리키는가.
		// 양 끝에 올 수 있는 유형이 같은 관계 유형 (같은 유형끼리 잇는 관계)은 한 번만 묻는다: 글을 가진 쪽이 출발이다.
		// 둘째 갈래를 물으면 같은 글에서 방향만 뒤집힌 제안이 하나 더 나온다.
		// 모델은 저장의 밖에서 부른다 (오래 걸린다). 한 묶음이라도 답하지 않으면 아무것도 저장하지 않는다.
		RelationSuggester.Sought sought = new RelationSuggester.Sought(relation.name(), relation.label(), relation.sourceType(),
				relation.targetType());
		List<RelationSuggestions.New> accepted = new ArrayList<>();
		Set<RelationSuggester.Pair> seen = new LinkedHashSet<>(known);
		// 양 끝 어느 쪽에도 올 수 있는 개체. 이런 두 개체의 쌍은 이미 있는 쌍의 거꾸로를 받지 않는다 (붙여 넣은 글의 청과 같다).
		Set<String> targetIds = new LinkedHashSet<>();
		targets.forEach(target -> targetIds.add(target.id()));
		Set<String> bothEnds = new LinkedHashSet<>();
		for (EntityRef source : sources) {
			if (targetIds.contains(source.id())) {
				bothEnds.add(source.id());
			}
		}
		int[] discarded = new int[4];
		int requests = 0;
		try {
			requests += ask(model, sought, sourceReaders, named(targets, names), false, seen, Set.of(), bothEnds, blocking, accepted,
					discarded);
			if (!sameEnds) {
				// 양 끝의 유형이 일부만 겹치면 (한쪽이 다른 쪽의 하위 유형) 겹치는 개체는 두 갈래에서 모두 읽힌다. 첫 갈래에서
				// 받은 쌍 (읽은 개체, 가리킨 개체)을 둘째 갈래에서 같은 모양으로 다시 받지 않는다: 같은 글에서 방향만 뒤집힌 제안이다.
				Set<RelationSuggester.Pair> first = new LinkedHashSet<>();
				accepted.forEach(one -> first.add(new RelationSuggester.Pair(one.sourceEntityId(), one.targetEntityId())));
				requests += ask(model, sought, targetReaders, named(sources, names), true, seen, first, bothEnds, blocking, accepted,
						discarded);
			}
		}
		catch (ModelUnavailableException e) {
			AuditTrail.detail("model", model.chatModel());
			AuditTrail.detail("modelFailure", e.reason().name());
			throw unavailable(e.getMessage());
		}
		catch (UnreadableSuggestionException e) {
			AuditTrail.detail("model", model.chatModel());
			AuditTrail.detail("modelFailure", ModelUnavailableException.Reason.UNREADABLE.name());
			throw unavailable(e.getMessage());
		}
		int added = suggestions.add(packId, relationType, asOf, accepted, model.chatModel(), actor, this.clock.instant());
		// 그 사이 다른 사람이 같은 쌍을 넣었으면 넣지 않은 것이다.
		int existing = discarded[2] + (accepted.size() - added);
		// 감사 기록에는 누가 무엇을 청했는지와 모델의 이름과 수가 남는다. 글은 남기지 않는다.
		AuditTrail.detail("model", model.chatModel());
		AuditTrail.detail("requests", Integer.toString(requests));
		AuditTrail.detail("accepted", Integer.toString(added));
		AuditTrail.detail("discarded", Integer.toString(discarded[0] + discarded[1] + existing + discarded[3]));
		return new Suggested(packId, relationType, asOf, model.chatModel(), requests, added, discarded[0], discarded[1], existing,
				discarded[3], suggestions.count(packId, null), 0, PageRequest.DEFAULT_LIMIT,
				items(pack, suggestions.list(packId, null, 0, PageRequest.DEFAULT_LIMIT)));
	}

	/** 그 날에 그 관계로 이어져 있는 쌍 (출발, 도착). 출발 개체를 준 차례대로 본다. */
	private Set<RelationSuggester.Pair> related(String relationType, List<EntityRef> sources, LocalDate asOf) {
		Set<RelationSuggester.Pair> related = new LinkedHashSet<>();
		for (EntityRef source : sources) {
			for (Relation existing : this.relations.relationsAsOf(source.id(), asOf)) {
				if (existing.relationType().equals(relationType) && existing.sourceEntityId().equals(source.id())) {
					related.add(new RelationSuggester.Pair(existing.sourceEntityId(), existing.targetEntityId()));
				}
			}
		}
		return related;
	}

	/** 이미 있는 쌍 (출발, 도착): 앞서 제안된 것 (확인한 것, 물리친 것 포함)과 그 날에 그 관계로 이어져 있는 것. 다시 넣지 않는다. */
	private static Set<RelationSuggester.Pair> known(RelationSuggestions suggestions, String packId, String relationType,
			Set<RelationSuggester.Pair> related) {
		Set<RelationSuggester.Pair> known = new LinkedHashSet<>(suggestions.knownPairs(packId, relationType));
		known.addAll(related);
		return known;
	}

	/**
	 * 거꾸로를 막는 쌍 (출발, 도착): 대기 중이거나 확인한 제안과 그 날에 그 관계로 이어져 있는 것. <b>물리친 제안은 들지 않는다</b>
	 * (대표가 정했다, D2 AD-631: 방향이 틀려 물리친 쌍의 맞는 방향은 다시 제안될 수 있다).
	 */
	private static Set<RelationSuggester.Pair> reverseBlocking(RelationSuggestions suggestions, String packId, String relationType,
			Set<RelationSuggester.Pair> related) {
		Set<RelationSuggester.Pair> blocking = new LinkedHashSet<>(suggestions.openPairs(packId, relationType));
		blocking.addAll(related);
		return blocking;
	}

	/**
	 * 붙여 넣은 글에서 찾는다 (설계 문서 4절의 셋째 바탕). 그 글과 양 끝의 개체의 이름을 모델에 한 번 보낸다: 개체의 글은
	 * 보내지 않는다. 그 글은 저장하지 않고 감사 기록에도 옮기지 않는다: 받은 제안의 근거의 구절만 남는다.
	 */
	private Suggested suggestFromText(RelationSuggestions suggestions, AssistModel model, PackDefinition pack,
			RelationTypeDefinition relation, LocalDate asOf, String pasted, List<EntityRef> sources,
			List<RelationSuggester.Named> sourceNamed, List<RelationSuggester.Named> targetNamed, String actor) {
		AuditTrail.detail("basis", BASIS_PASTED_TEXT);
		Set<RelationSuggester.Pair> related = related(relation.name(), sources, asOf);
		Set<RelationSuggester.Pair> known = known(suggestions, pack.packId(), relation.name(), related);
		Set<RelationSuggester.Pair> blocking = reverseBlocking(suggestions, pack.packId(), relation.name(), related);
		RelationSuggester.Sought sought = new RelationSuggester.Sought(relation.name(), relation.label(), relation.sourceType(),
				relation.targetType());
		// 모델에 보내는 물음: 그 글과 양 끝의 개체의 식별자, 키, 이름. 물음의 글자가 청 하나의 한도를 넘으면 모델을 부르지
		// 않는다: 개체가 많고 이름이 길면 모델이 읽지 못해 답하지 않는다. 보내는 것 그대로를 잰다.
		String question = RelationSuggester.questionFromText(sought, pasted, sourceNamed, targetNamed);
		if (question.length() > this.limits.maxChars()) {
			throw new ApiProblemException(HttpStatus.UNPROCESSABLE_CONTENT, "RELATION_SUGGESTION_INPUT_TOO_LARGE", "relationType",
					"붙여 넣은 글과 이 관계 유형의 양 끝의 개체의 이름을 담은 물음이 " + question.length() + "자로, 모델에 보내는 한도 ("
							+ this.limits.maxChars() + "자)를 넘습니다. 제안을 받지 못합니다. 글을 줄여 다시 청하거나 관계를 손으로 등록하세요.");
		}
		RelationSuggester.Picked picked;
		int requests = 0;
		if (sourceNamed.isEmpty() || targetNamed.isEmpty()) {
			// 한쪽 끝에 올 개체가 없으면 찾을 쌍이 없다: 글을 모델에 보내지 않는다.
			picked = new RelationSuggester.Picked(List.of(), 0, 0, 0, 0);
		}
		else {
			requests = 1;
			try {
				picked = RelationSuggester.pickFromText(model.chat(RelationSuggester.TEXT_INSTRUCTIONS, question), pasted, sourceNamed,
						targetNamed, known, blocking, this.limits.maxPairsPerReply());
			}
			catch (ModelUnavailableException e) {
				AuditTrail.detail("model", model.chatModel());
				AuditTrail.detail("modelFailure", e.reason().name());
				throw unavailable(e.getMessage());
			}
			catch (UnreadableSuggestionException e) {
				AuditTrail.detail("model", model.chatModel());
				AuditTrail.detail("modelFailure", ModelUnavailableException.Reason.UNREADABLE.name());
				throw unavailable(e.getMessage());
			}
		}
		List<RelationSuggestions.New> accepted = picked.accepted().stream()
			.map(one -> new RelationSuggestions.New(one.readerId(), one.namedId(), null, null, one.evidence(), one.confidence()))
			.toList();
		int added = suggestions.add(pack.packId(), relation.name(), asOf, accepted, model.chatModel(), actor, this.clock.instant());
		// 그 사이 다른 사람이 같은 쌍을 넣었으면 넣지 않은 것이다.
		int existing = picked.existing() + (accepted.size() - added);
		AuditTrail.detail("model", model.chatModel());
		AuditTrail.detail("requests", Integer.toString(requests));
		AuditTrail.detail("accepted", Integer.toString(added));
		AuditTrail.detail("discarded", Integer.toString(picked.unknownEntity() + picked.missingEvidence() + existing + picked.malformed()));
		return new Suggested(pack.packId(), relation.name(), asOf, model.chatModel(), requests, added, picked.unknownEntity(),
				picked.missingEvidence(), existing, picked.malformed(), suggestions.count(pack.packId(), null), 0,
				PageRequest.DEFAULT_LIMIT, items(pack, suggestions.list(pack.packId(), null, 0, PageRequest.DEFAULT_LIMIT)));
	}

	/** 청에 실린 붙여 넣은 글. 싣지 않았으면 null (개체의 글에서 찾는다). 글자가 아니거나 비었거나 한도를 넘으면 받지 않는다. */
	private String pasted(Map<String, Object> request) {
		// 항목이 없을 때만 개체의 글에서 찾는다. 적어 보낸 null 은 틀린 글이다: 조용히 개체의 글의 청으로 바꾸지 않는다.
		if (!request.containsKey("text")) {
			return null;
		}
		if (!(request.get("text") instanceof String text) || text.isBlank() || text.indexOf('\u0000') >= 0
				|| text.codePointCount(0, text.length()) > this.limits.pastedMaxChars() || unpaired(text)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_TEXT", "text", "붙여 넣은 글 (text)은 비어 있지 않은, "
					+ this.limits.pastedMaxChars() + "자까지의 글자입니다. 글을 줄이거나 나눠, 깨진 글자가 있으면 빼고 다시 청하세요. 개체의 글에서 찾으려면 text 를 빼고 보내세요.");
		}
		return text;
	}

	/** 짝이 없는 대행 글자 (반으로 잘린 글자)가 들어 있는가. 그런 글은 저장소에 담지 못한다. */
	private static boolean unpaired(String text) {
		for (int i = 0; i < text.length(); i++) {
			char one = text.charAt(i);
			if (Character.isHighSurrogate(one) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
				i++;
			}
			else if (Character.isSurrogate(one)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 읽을 개체를 묶음으로 나눠 모델에게 묻고, 받은 것을 관계의 방향 (출발, 도착)으로 옮겨 모은다.
	 *
	 * @param readersAreTargets 읽는 쪽이 관계의 도착 쪽인가. 그러면 쌍을 뒤집어 적는다
	 * @param seen 이미 있는 쌍 (출발, 도착). 이번에 받은 것을 더한다
	 * @param readAlready 앞의 갈래에서 이미 받은 쌍 (읽은 개체, 가리킨 개체). 같은 모양으로 다시 받지 않는다
	 * @param bothEnds 양 끝 어느 쪽에도 올 수 있는 개체. 둘 다 여기에 든 쌍은 거꾸로를 막는 쌍의 거꾸로를 받지 않는다
	 * @param blocking 거꾸로를 막는 쌍 (출발, 도착): 이어져 있는 것과 대기 중이거나 확인한 제안. 이번에 받은 것을 더한다
	 * @param discarded 버린 수: 없는 개체, 없는 근거, 이미 있는 쌍, 틀린 꼴
	 * @return 물은 횟수
	 */
	private int ask(AssistModel model, RelationSuggester.Sought sought, List<RelationSuggester.Reader> readers,
			List<RelationSuggester.Named> named, boolean readersAreTargets, Set<RelationSuggester.Pair> seen,
			Set<RelationSuggester.Pair> readAlready, Set<String> bothEnds, Set<RelationSuggester.Pair> blocking,
			List<RelationSuggestions.New> accepted, int[] discarded) {
		if (named.isEmpty()) {
			return 0;
		}
		// 고르는 쪽은 읽은 개체와 가리킨 개체의 쌍으로 본다: 이미 있는 쌍을 그 모양으로 건넨다.
		Set<RelationSuggester.Pair> existing = new LinkedHashSet<>(readAlready);
		for (RelationSuggester.Pair pair : seen) {
			existing.add(readersAreTargets ? new RelationSuggester.Pair(pair.namedId(), pair.readerId()) : pair);
		}
		int requests = 0;
		for (List<RelationSuggester.Reader> chunk : RelationSuggester.chunks(readers, this.limits.chunkChars())) {
			requests++;
			RelationSuggester.Picked picked = RelationSuggester.pick(model.chat(RelationSuggester.INSTRUCTIONS,
					RelationSuggester.question(sought, readersAreTargets, chunk, named)), chunk, named, existing,
					this.limits.maxPairsPerReply());
			for (RelationSuggester.Suggested one : picked.accepted()) {
				String source = readersAreTargets ? one.namedId() : one.readerId();
				String target = readersAreTargets ? one.readerId() : one.namedId();
				// 거꾸로를 막는 쌍 (관계로 있거나, 대기 중이거나 확인한 제안이거나, 이 청에서 앞서 받았다)을 방향만 뒤집은 것은 같은
				// 쌍이다. 두 개체가 양 끝 어느 쪽에도 올 수 있을 때만 그렇다 (같은 유형끼리 잇는 관계). 물리친 제안은 막지 않는다.
				if (bothEnds.contains(source) && bothEnds.contains(target) && blocking.contains(new RelationSuggester.Pair(target, source))) {
					discarded[2]++;
					continue;
				}
				blocking.add(new RelationSuggester.Pair(source, target));
				existing.add(new RelationSuggester.Pair(one.readerId(), one.namedId()));
				seen.add(new RelationSuggester.Pair(source, target));
				accepted.add(new RelationSuggestions.New(source, target, one.readerId(), one.attribute(), one.evidence(),
						one.confidence()));
			}
			discarded[0] += picked.unknownEntity();
			discarded[1] += picked.missingEvidence();
			discarded[2] += picked.existing();
			discarded[3] += picked.malformed();
		}
		return requests;
	}

	/** 그 유형과 그 하위 유형의, 그 날에 유효한 개체. 식별자의 순이다 (찾기가 준 차례). */
	private List<EntityRef> endsOf(PackDefinition pack, String entityType, LocalDate asOf, String end) {
		List<String> types = withSubtypes(pack, entityType);
		List<EntityRef> found = new ArrayList<>();
		for (int offset = 0;; offset += PAGE) {
			EntityPage page = this.search.search(pack.packId(), "", types, asOf, offset, PAGE);
			if (page.total() > this.limits.maxEntitiesPerEnd()) {
				throw new ApiProblemException(HttpStatus.UNPROCESSABLE_CONTENT, "RELATION_SUGGESTION_INPUT_TOO_LARGE", "relationType",
						"이 관계 유형의 " + end + " 쪽의 개체가 " + page.total() + "개로, 한도 (" + this.limits.maxEntitiesPerEnd() + "개)를 넘어 제안을"
								+ " 받지 못합니다. 관계는 손으로 등록할 수 있습니다.");
			}
			found.addAll(page.entities());
			if (offset + PAGE >= page.total() || page.entities().isEmpty()) {
				return found;
			}
		}
	}

	/** 그 유형과, 그 유형을 상위 유형으로 (몇 단을 거쳐서든) 가진 유형들. 이름의 순이다. */
	private static List<String> withSubtypes(PackDefinition pack, String entityType) {
		SortedSet<String> types = new TreeSet<>();
		types.add(entityType);
		boolean grew = true;
		while (grew) {
			grew = false;
			for (EntityTypeDefinition type : pack.entityTypes()) {
				if (!types.contains(type.name()) && type.parents().stream().anyMatch(types::contains)) {
					types.add(type.name());
					grew = true;
				}
			}
		}
		return List.copyOf(types);
	}

	/**
	 * 개체들의 그 날의 글과 이름을 읽는다. 글은 글자 형식의 속성의 값이고, 이름은 그 유형의 표시 이름의 속성의 값이다.
	 * <b>가릴 속성의 값은 읽지 않는다</b> (권한이 있는 사람이 청해도 모델에는 보내지 않는다).
	 */
	private void readTexts(PackDefinition pack, List<EntityRef> ends, LocalDate asOf, Map<String, List<RelationSuggester.Text>> texts,
			Map<String, List<String>> names) {
		Set<String> textAttributes = new TreeSet<>();
		for (AttributeDefinition attribute : pack.attributes()) {
			if (attribute.valueFormat() == ValueFormat.STRING && !attribute.sensitive()) {
				textAttributes.add(attribute.name());
			}
		}
		Map<String, EntityRef> byId = new LinkedHashMap<>();
		ends.forEach(entity -> byId.put(entity.id(), entity));
		List<String> ids = byId.keySet().stream().filter(id -> !texts.containsKey(id)).toList();
		ids.forEach(id -> {
			texts.put(id, new ArrayList<>());
			names.put(id, new ArrayList<>());
		});
		for (int from = 0; from < ids.size(); from += PAGE) {
			List<String> page = ids.subList(from, Math.min(ids.size(), from + PAGE));
			// 속성의 이름의 순으로 둔다: 같은 자료에는 같은 물음이다.
			Map<String, Map<String, String>> found = new TreeMap<>();
			for (AttributeValue value : this.values.valuesAsOf(page, asOf)) {
				if (textAttributes.contains(value.attributeName()) && !value.value().isBlank()) {
					found.computeIfAbsent(value.entityId(), id -> new TreeMap<>()).put(value.attributeName(), value.value());
				}
			}
			for (String id : page) {
				Map<String, String> mine = found.getOrDefault(id, Map.of());
				mine.forEach((attribute, value) -> texts.get(id).add(new RelationSuggester.Text(attribute, value)));
				pack.displayNameAttributeOf(byId.get(id).entityType()).map(mine::get).ifPresent(names.get(id)::add);
			}
		}
	}

	private static List<RelationSuggester.Reader> readers(List<EntityRef> ends, Map<String, List<RelationSuggester.Text>> texts) {
		return ends.stream().map(entity -> new RelationSuggester.Reader(entity.id(), entity.entityKey(), texts.get(entity.id())))
			.toList();
	}

	private static List<RelationSuggester.Named> named(List<EntityRef> ends, Map<String, List<String>> names) {
		return ends.stream().map(entity -> new RelationSuggester.Named(entity.id(), entity.entityKey(), names.get(entity.id())))
			.toList();
	}

	// ── 보기 ───────────────────────────────────────────────────────

	/** 그 Pack 의 제안을 넣은 차례대로 본다 (규격의 listRelationSuggestions). 보기 권한이면 본다. */
	@GetMapping(PATH)
	@Audited(action = "listRelationSuggestions", params = { "packId", "status", "offset", "limit" })
	Listed list(@RequestParam(required = false) String packId, @RequestParam(required = false) String status,
			@RequestParam(required = false) String offset, @RequestParam(required = false) String limit) {
		RelationSuggestions suggestions = required();
		if (packId == null || packId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		RelationSuggestions.Status wanted = null;
		if (status != null && !status.isEmpty()) {
			try {
				wanted = RelationSuggestions.Status.valueOf(status);
			}
			catch (IllegalArgumentException e) {
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "status",
						"상태는 PENDING, CONFIRMED, REJECTED 가운데 하나입니다. 값을 고치거나 빼고 다시 보내세요.");
			}
		}
		PageRequest page = PageRequest.of(offset, limit);
		PackDefinition pack = pack(packId);
		return new Listed(packId, suggestions.count(packId, wanted), page.offset(), page.limit(),
				items(pack, suggestions.list(packId, wanted, page.offset(), page.limit())));
	}

	// ── 정하기 ─────────────────────────────────────────────────────

	/**
	 * 제안을 확인하거나 물리친다 (규격의 decideRelationSuggestion). 확인하면 그 쌍을 관계로 등록한다: 지금의 관계 등록
	 * (registerRelation)과 같은 길이고, 그 뒤는 지금의 흐름이다 (판 비교, 영향 범위, 조치).
	 */
	@PostMapping(DECISIONS_PATH)
	@Audited(action = "decideRelationSuggestion")
	Decided decide(@RequestBody Map<String, Object> request, Authentication authentication) {
		RelationSuggestions suggestions = required();
		String given = text(request.get("suggestionId"), "MISSING_SUGGESTION_ID", "suggestionId",
				"제안의 식별자가 없습니다. suggestionId 에 제안의 id 를 넣어 다시 보내세요.");
		AuditTrail.target("suggestionId", given);
		Object decision = request.get("decision");
		if (!"CONFIRM".equals(decision) && !"REJECT".equals(decision)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DECISION", "decision",
					"정하는 것 (decision)은 CONFIRM (확인) 또는 REJECT (물리침)입니다. 값을 고쳐 다시 보내세요.");
		}
		AuditTrail.detail("decision", (String) decision);
		Object note = request.get("note");
		if (note != null && (!(note instanceof String written)
				|| written.codePointCount(0, written.length()) > RelationSuggestions.MAX_NOTE_CHARS || written.indexOf('\u0000') >= 0)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_NOTE", "note",
					"사유 (note)는 " + RelationSuggestions.MAX_NOTE_CHARS + "자까지의 글자입니다. 줄이거나 빼고 다시 보내세요.");
		}
		String reason = note == null || ((String) note).isBlank() ? null : (String) note;
		LocalDate givenDate = EntityRegistrationController.effectiveDate(request.get("effectiveDate"));
		// 잠금은 글자가 아니라 읽은 수로 고른다: "7" 과 "07" 은 같은 제안이고 같은 잠금이다.
		long suggestionId = idOf(given);
		java.util.concurrent.locks.ReentrantLock one = this.deciding[Math.floorMod(Long.hashCode(suggestionId), this.deciding.length)];
		one.lock();
		try {
			return decideOne(suggestions, suggestionId, (String) decision, reason, givenDate, authentication.getName());
		}
		finally {
			one.unlock();
		}
	}

	private Decided decideOne(RelationSuggestions suggestions, long given, String decision, String reason, LocalDate givenDate,
			String actor) {
		RelationSuggestions.Suggestion suggestion = find(suggestions, given);
		PackDefinition pack = pack(suggestion.packId());
		AuditTrail.target("packId", suggestion.packId());
		if (suggestion.status() != RelationSuggestions.Status.PENDING) {
			throw decided(suggestion);
		}
		if ("REJECT".equals(decision)) {
			return new Decided(item(pack, decide(suggestions, suggestion.id(), RelationSuggestions.Status.REJECTED, actor, reason, null)),
					null, false, false);
		}

		// 확인: 그 쌍을 관계로 등록한다. 개체의 유형과 키는 저장소에서 읽는다 (제안이 든 것은 식별자다).
		EntityRef source = end(suggestion.sourceEntityId(), "출발");
		EntityRef target = end(suggestion.targetEntityId(), "도착");
		if (givenDate != null) {
			AuditTrail.asOf(givenDate);
		}
		// 그 관계가 직접 등록의 판으로 이미 있으면 다시 등록하지 않고 그 판으로 제안을 닫는다 (D2 AD-631). 그 판단은 아래에서
		// 그 Pack 의 처리 차례를 잡은 뒤에 한다 (그 사이 도는 등록과 엇갈리지 않게): 여기서는 닫을 판을 받아 제안을 적는다.
		EditionProcessing.TogetherDone done;
		try {
			done = register(suggestions, suggestion, given, source, target, givenDate);
		}
		catch (AlreadyRegistered already) {
			AuditTrail.asOf(already.date);
			AuditTrail.detail("outcome", "ALREADY_REGISTERED");
			AuditTrail.detail("editionId", already.editionId);
			return new Decided(item(pack, decide(suggestions, suggestion.id(), RelationSuggestions.Status.CONFIRMED, actor, reason,
					already.editionId)), null, false, true);
		}
		if (done.notAccepted() != null) {
			AuditTrail.detail("outcome", done.notAccepted().result().outcome().name());
			throw RelationRegistrations.notAccepted(done.notAccepted(), done.effectiveDate());
		}
		EditionProcessingResult result = done.results().get(0);
		RelationRegistration.Registration registration = done.registrations().relations().get(0);
		AuditTrail.detail("outcome", result.ingest().outcome().name());
		AuditTrail.detail("editionId", result.ingest().editionId());
		RelationSuggestions.Suggestion confirmed = decide(suggestions, suggestion.id(), RelationSuggestions.Status.CONFIRMED, actor,
				reason, result.ingest().editionId());
		return new Decided(item(pack, confirmed), RelationRegistrations.view(registration, result, done.effectiveDate(), this.editions,
				this.entityViews, new InputSourceLabels(this.packs)), result.processingNotStarted(), false);
	}

	/** 그 관계가 직접 등록의 판으로 이미 있어 다시 등록하지 않는다. 그 판으로 제안을 닫으라고 밖에 알린다. */
	private static final class AlreadyRegistered extends RuntimeException {

		private static final long serialVersionUID = 1L;

		private final String editionId;

		private final LocalDate date;

		AlreadyRegistered(String editionId, LocalDate date) {
			super("이미 직접 등록의 판으로 이어져 있습니다: " + editionId, null, false, false);
			this.editionId = editionId;
			this.date = date;
		}
	}

	/** 그 Pack 의 처리 차례를 잡고 제안의 쌍을 관계로 등록한다. 이미 정했거나 이미 이어져 있으면 등록하지 않고 알린다. */
	private EditionProcessing.TogetherDone register(RelationSuggestions suggestions, RelationSuggestions.Suggestion suggestion,
			long given, EntityRef source, EntityRef target, LocalDate givenDate) {
		return this.processing.registerTogether(suggestion.packId(), () -> {
			// 적용일을 주지 않았으면 오늘이다: 설치 설정의 시간대에서의 날짜. 그 Pack 의 처리 차례를 잡은 뒤에 정한다.
			LocalDate date = givenDate != null ? givenDate : LocalDate.now(this.clock.withZone(this.installationZone));
			AuditTrail.asOf(date);
			return date;
		}, (definition, date) -> {
			// 차례를 잡은 뒤에 다시 본다: 그 사이 다른 사람이 정했으면 등록하지 않는다.
			RelationSuggestions.Suggestion current = find(suggestions, given);
			if (current.status() != RelationSuggestions.Status.PENDING) {
				throw decided(current);
			}
			// 그 적용일에 두 개체가 이미 이 관계로 이어져 있으면 확인을 받지 않는다 (대표가 정했다): 관계의 등록은 그런
			// 관계를 끝내고 다시 넣는데, 바뀐 것이 없는데 변동과 조치가 나온다. 제안한 뒤에 손으로 등록했거나 청한 날보다
			// 뒤에 생긴 관계가 그렇다.
			for (Relation existing : this.relations.relationsAsOf(source.id(), date)) {
				if (existing.relationType().equals(suggestion.relationType()) && existing.sourceEntityId().equals(source.id())
						&& existing.targetEntityId().equals(target.id())) {
					// 직접 등록의 판으로 들어온 것이면 그 판으로 제안을 닫는다: 확인이 관계를 등록한 뒤 제안을 적기 전에 서버가
					// 멈췄거나, 사람이 같은 관계를 손으로 등록한 경우다. 다른 길 (파일의 판 따위)로 들어온 관계는 받지 않는다.
					if (existing.provenance().inputSourceId().startsWith(RelationRegistration.SOURCE_PREFIX)) {
						Optional<com.altumlab.tabnit.link.Edition> edition = editionOf(suggestion.packId(),
								existing.provenance().inputSourceId(), existing.provenance().editionNo());
						if (edition.isPresent()) {
							throw new AlreadyRegistered(edition.get().id(), date);
						}
					}
					throw new ApiProblemException(HttpStatus.CONFLICT, "RELATION_SUGGESTION_ALREADY_RELATED", "suggestionId",
							"적용일 " + date + " 에 두 개체는 이미 이 관계로 이어져 있습니다. 관계를 다시 등록하지 않았습니다. 이 제안은"
									+ " 물리치세요.");
				}
			}
			try {
				return new EditionProcessing.Together(null,
						List.of(RelationRegistration.prepare(definition, suggestion.relationType(), source.entityType(),
								source.entityKey(), target.entityType(), target.entityKey(), false, date, this.entities, this.relations,
								List.of())));
			}
			catch (DirectRegistration.RejectedException e) {
				throw RelationRegistrations.problem(e, "");
			}
		});
	}

	/**
	 * 그 입력 자료의 그 번호의 판. 판의 식별자를 여기서 지어내지 않는다 (식별자의 꼴은 link 의 것이다): link 가 준 기록에서
	 * 찾는다. 가장 최근의 판부터 본다 (멈춘 확인이 남긴 판은 대개 가장 최근의 것이다).
	 */
	private Optional<com.altumlab.tabnit.link.Edition> editionOf(String packId, String inputSourceId, int editionNo) {
		Optional<com.altumlab.tabnit.link.Edition> latest = this.editions.latestEdition(packId, inputSourceId);
		if (latest.isPresent() && latest.get().editionNo() == editionNo) {
			return latest;
		}
		for (com.altumlab.tabnit.link.IngestRecord record : this.editions.ingestRecords(packId, inputSourceId)) {
			if (record.editionId() != null) {
				Optional<com.altumlab.tabnit.link.Edition> found = this.editions.findEdition(record.editionId());
				if (found.isPresent() && found.get().editionNo() == editionNo) {
					return found;
				}
			}
		}
		return Optional.empty();
	}

	private RelationSuggestions.Suggestion decide(RelationSuggestions suggestions, long id, RelationSuggestions.Status to, String actor,
			String note, String editionId) {
		try {
			return suggestions.decide(id, to, actor, this.clock.instant(), note, editionId);
		}
		catch (RelationSuggestions.AlreadyDecidedException e) {
			throw decided(e.current());
		}
	}

	/** 제안의 식별자를 수로 읽는다. 식별자는 수다: 수가 아닌 글자는 없는 제안이다. */
	private static long idOf(String given) {
		if (!given.matches("[0-9]{1,18}")) {
			throw notFound();
		}
		return Long.parseLong(given);
	}

	private static RelationSuggestions.Suggestion find(RelationSuggestions suggestions, long id) {
		return suggestions.find(id).orElseThrow(RelationSuggestionsController::notFound);
	}

	private static ApiProblemException notFound() {
		return new ApiProblemException(HttpStatus.NOT_FOUND, "RELATION_SUGGESTION_NOT_FOUND", "suggestionId",
				"그 제안이 없습니다. 제안의 목록을 다시 받아 id 를 확인하세요.");
	}

	private EntityRef end(String entityId, String end) {
		return this.entities.find(entityId).orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "RELATION_END_NOT_FOUND",
				"suggestionId", "제안의 " + end + " 개체 " + entityId + " 이(가) 저장소에 없습니다. 이 제안은 확인할 수 없습니다: 물리치세요."));
	}

	private static ApiProblemException decided(RelationSuggestions.Suggestion current) {
		return new ApiProblemException(HttpStatus.CONFLICT, "RELATION_SUGGESTION_DECIDED", "suggestionId",
				"이 제안은 이미 " + (current.status() == RelationSuggestions.Status.CONFIRMED ? "확인" : "물리침") + "으로 정해졌습니다 ("
						+ current.decidedBy() + "). 제안의 목록을 다시 받아 확인하세요.");
	}

	// ── 함께 쓰는 것 ─────────────────────────────────────────────────

	/** 켜져 있을 때의 저장. 꺼져 있으면 409 다: 모델 자리가 꺼진 서버는 제안을 읽지도 쓰지도 않는다. */
	private RelationSuggestions required() {
		this.modelSlot.required();
		return this.store;
	}

	private PackDefinition pack(String packId) {
		// NUL 이 든 식별자의 Pack 은 있을 수 없다. 저장소에 묻지 않고 없는 것으로 답한다.
		return (packId.indexOf('\u0000') >= 0 ? Optional.<PackDefinition>empty() : this.packs.find(packId))
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_NOT_FOUND", "packId",
					"Pack " + packId + " 이 적재되어 있지 않습니다. Pack 의 식별자를 확인하세요."));
	}

	private static String text(Object given, String code, String field, String message) {
		if (!(given instanceof String text) || text.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, code, field, message);
		}
		return text;
	}

	/** 조회 시점. 없으면 설치 설정의 시간대에서의 오늘이다. */
	private LocalDate asOf(Object given) {
		if (given == null) {
			return LocalDate.now(this.clock.withZone(this.installationZone));
		}
		LocalDate date = null;
		if (given instanceof String text) {
			try {
				date = LocalDate.parse(text);
			}
			catch (DateTimeParseException e) {
				date = null;
			}
		}
		// 받는 날짜는 0001-01-01 부터 9999-12-31 까지다 (D7 2절, D2 AD-370).
		if (date == null || date.getYear() < 1 || date.getYear() > 9999) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_AS_OF", "asOf",
					"조회 시점의 형식이 틀렸습니다. 2026-03-01 과 같이 적어 다시 보내세요.");
		}
		return date;
	}

	private static ApiProblemException unavailable(String why) {
		return new ApiProblemException(HttpStatus.BAD_GATEWAY, "DOCUMENT_MODEL_UNAVAILABLE", null,
				"모델이 답하지 않았거나 읽을 수 없는 답을 줬습니다 (" + why + "). 아무것도 바뀌지 않았습니다. 잠시 뒤 다시 청하거나 서버를"
						+ " 운영하는 사람에게 모델의 연결을 확인해 달라고 하세요.");
	}

	private Item item(PackDefinition pack, RelationSuggestions.Suggestion suggestion) {
		return items(pack, List.of(suggestion)).get(0);
	}

	/** 제안을 답의 모양으로 옮긴다. 준 차례 그대로다. 개체의 표시 이름은 제안을 청한 조회 시점의 것이다. */
	private List<Item> items(PackDefinition pack, List<RelationSuggestions.Suggestion> suggestions) {
		SortedSet<String> hidden = Masking.hidden(pack);
		Map<String, String> relationLabels = new TreeMap<>();
		pack.relationTypes().forEach(type -> relationLabels.put(type.name(), type.label()));
		Map<String, String> attributeLabels = new TreeMap<>();
		pack.attributes().forEach(attribute -> attributeLabels.put(attribute.name(), attribute.label()));
		List<Item> items = new ArrayList<>();
		// 표시 이름은 조회 시점마다 읽는다: 제안마다 청한 날이 다를 수 있다.
		Map<LocalDate, Map<String, EntityViews.Item>> views = new TreeMap<>();
		for (RelationSuggestions.Suggestion one : suggestions) {
			views.computeIfAbsent(one.asOf(), date -> this.entityViews.items(suggestions.stream()
				.filter(same -> same.asOf().equals(date))
				.flatMap(same -> java.util.stream.Stream.of(same.sourceEntityId(), same.targetEntityId()))
				.toList(), date));
		}
		for (RelationSuggestions.Suggestion one : suggestions) {
			Map<String, EntityViews.Item> shown = views.get(one.asOf());
			// 가릴 속성이 된 속성의 근거는 가린 값 보기 권한이 없는 요청에 주지 않는다 (제안한 뒤에 Pack 이 바뀐 경우다).
			// 붙여 넣은 글에서 찾은 것에는 근거의 속성이 없다: 가릴 것이 없다.
			boolean masked = one.evidenceAttribute() != null && hidden.contains(one.evidenceAttribute());
			if (masked) {
				Masking.noteMasked();
			}
			items.add(new Item(Long.toString(one.id()), one.relationType(),
					relationLabels.getOrDefault(one.relationType(), one.relationType()),
					EntityViews.require(shown, one.sourceEntityId(), "제안의 출발 개체"),
					EntityViews.require(shown, one.targetEntityId(), "제안의 도착 개체"), one.asOf(),
					new Evidence(one.evidenceAttribute() == null ? BASIS_PASTED_TEXT : BASIS_ENTITY_TEXT, one.evidenceEntityId(),
							one.evidenceAttribute(), one.evidenceAttribute() == null ? null
									: attributeLabels.getOrDefault(one.evidenceAttribute(), one.evidenceAttribute()),
							masked ? null : one.evidence(), masked),
					one.confidence(), one.modelName(), one.status().name(), one.requestedBy(), one.requestedAt(), one.decidedBy(),
					one.decidedAt(), one.decisionNote(), one.editionId()));
		}
		return items;
	}
}
