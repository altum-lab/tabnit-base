package com.altumlab.tabnit.api;

import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.core.RelationQuery;
import com.altumlab.tabnit.link.ChangeEvent;
import com.altumlab.tabnit.link.DirectRegistration;
import com.altumlab.tabnit.link.Edition;
import com.altumlab.tabnit.link.EditionRecords;
import com.altumlab.tabnit.link.IngestOutcome;
import com.altumlab.tabnit.link.IngestResult;
import com.altumlab.tabnit.link.RelationRegistration;
import com.altumlab.tabnit.pack.PackDefinitions;
import com.altumlab.tabnit.pack.ConstraintViolation;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 개체를 하나씩 등록한다 (규격의 registerEntity. 카드 C-20, D7 4절 "개체 등록", D2 AD-476, AD-495).
 *
 * <p>받고, 확인하고, 넘기고, 돌려준다. 등록 하나는 그 유형의 "직접 등록" 입력 자료의 변경 묶음 하나다. 등록의 규칙
 * (값을 읽는 법, 새 개체만 받는 것, 제약을 어기면 받지 않는 것)은 link 의 {@link DirectRegistration} 이 정하고, 넣고
 * 변동을 처리하는 차례는 {@link EditionProcessing} 이 정한다. 여기서는 요청의 모양을 보고, link 가 알린 까닭을 HTTP 의
 * 답으로 옮긴다.
 */
@RestController
class EntityRegistrationController {

	static final String PATH = "/api/v1/entities";

	private final EditionProcessing processing;

	private final EntityQuery entities;

	private final EditionRecords editions;

	private final EntityViews entityViews;

	private final Clock clock;

	private final ZoneId installationZone;

	private final RelationQuery relations;

	private final PackDefinitions packs;

	EntityRegistrationController(EditionProcessing processing, EntityQuery entities, RelationQuery relations,
			EditionRecords editions, EntityViews entityViews, PackDefinitions packs, Clock clock, ZoneId installationZone) {
		this.processing = processing;
		this.relations = relations;
		this.packs = packs;
		this.entities = entities;
		this.editions = editions;
		this.entityViews = entityViews;
		this.clock = clock;
		this.installationZone = installationZone;
	}

	/**
	 * 규격의 EntityRegistration.
	 *
	 * @param asOf 조회 시점: 이 등록의 적용일이다. 답의 개체는 그 날의 것이다
	 * @param basis 근거: 어느 입력 자료의 어느 판으로 들어갔는가
	 * @param processingNotStarted 등록은 됐는데 변동의 처리를 시작하지 못했는가. 그러면 변동은 대기로 남아 있다
	 */
	record Registered(String packId, String asOf, EntityViews.Item entity, Basis basis, String editionId, String changeEventId,
			Processing processing, boolean processingNotStarted, List<RelationRegistrations.View> relations) {
	}

	/** 규격의 EntityRegistration.basis. */
	record Basis(String inputSourceId, String inputSourceLabel, int editionNo, LocalDate effectiveDate) {
	}

	/** 그 변동 이벤트의 처리 결과. 상태는 변동 이벤트의 상태다 (PROCESSED, FAILED, PENDING). */
	record Processing(String status, String failedStage, String failureCode, int actionCount) {
	}

	@PostMapping(PATH)
	@ResponseStatus(HttpStatus.CREATED)
	@Audited(action = "registerEntity")
	Registered register(@RequestBody Map<String, Object> body) {
		// 글자가 아닌 값(수, 목록)을 글자로 바꿔 받지 않는다.
		if (!(body.get("packId") instanceof String packId) || packId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		AuditTrail.target("packId", packId);
		if (!(body.get("entityType") instanceof String entityType) || entityType.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_ENTITY_TYPE", "entityType",
					"개체 유형이 없습니다. entityType 에 등록할 개체의 유형을 넣어 다시 보내세요.");
		}
		AuditTrail.target("entityType", entityType);
		if (!(body.get("key") instanceof String key) || key.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_KEY", "key",
					"개체의 키가 없습니다. key 에 등록할 개체의 키를 글자로 넣어 다시 보내세요.");
		}
		AuditTrail.target("key", key);
		Map<String, ?> values = values(body.get("values"));
		List<RelationRegistrations.Request> requested = relations(body.get("relations"));
		LocalDate given = effectiveDate(body.get("effectiveDate"));
		if (given != null) {
			// 요청이 준 적용일은 처리 전에 남긴다: 거부된 요청의 감사 기록에도 있다. 주지 않은 것 (오늘)은 정하는 자리에서
			// 남긴다.
			AuditTrail.asOf(given);
		}

		if (!requested.isEmpty()) {
			return registerWithRelations(packId, entityType, key, values, requested, given);
		}

		// 적용일을 주지 않았으면 오늘이다: 설치 설정의 시간대에서의 날짜 (조회 시점의 기본값과 같다, D2 AD-40). 그 Pack 의
		// 처리 차례를 잡은 뒤에 정한다.
		EditionProcessing.Registration done = this.processing.register(packId, () -> {
			LocalDate date = given != null ? given : LocalDate.now(this.clock.withZone(this.installationZone));
			// 그 뒤에 거부돼도 (이미 있는 개체, 제약) 감사 기록에 적용일이 있다.
			AuditTrail.asOf(date);
			return date;
		}, pack -> {
			try {
				return DirectRegistration.prepare(pack, entityType, key, values, this.entities);
			}
			catch (DirectRegistration.ConstraintsViolatedException e) {
				// 제약을 어긴다 (D2 AD-476). 어긴 것을 모두 담아 알린다.
				throw violated(e, Masking.hidden(pack));
			}
			catch (DirectRegistration.RejectedException e) {
				// 문구는 link 가 쓴 사용자 문구다: 무엇이 틀렸고 무엇을 하면 되는지가 있다. 이미 있는 개체만 409 다.
				throw new ApiProblemException("ENTITY_EXISTS".equals(e.code()) ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST,
						e.code(), e.field(), e.getMessage());
			}
		});

		LocalDate effectiveDate = done.effectiveDate();
		IngestResult ingest = done.result().ingest();
		AuditTrail.detail("outcome", ingest.outcome().name());
		AuditTrail.detail("editionId", ingest.editionId());
		if (ingest.outcome() == IngestOutcome.REJECTED && !"NOTHING_TO_CHANGE".equals(ingest.reasonCode())) {
			// 묶음을 받지 않았다 (예: 같은 유형의 앞 등록보다 앞선 적용일). 판 올리기의 거부와 같은 모양으로 알린다.
			throw new EditionRejectedException(ingest.reasonCode(), ingest.reasonDetail(), false,
					"EFFECTIVE_DATE_BEFORE_PREVIOUS".equals(ingest.reasonCode())
							? "적용일 " + effectiveDate + " 이(가) 유형 " + entityType + " 의 앞 등록의 적용일보다 앞섭니다. 같은 유형의"
									+ " 등록은 앞 등록과 같거나 늦은 적용일로만 받습니다. effectiveDate 를 앞 등록의 적용일이나 그"
									+ " 뒤의 날짜로 넣어 다시 보내세요."
							: EditionRejections.message(ingest.reasonCode(), ingest.reasonDetail()));
		}
		if (ingest.outcome() != IngestOutcome.ACCEPTED) {
			// link 가 읽고 확인한 새 개체의 행인데 넣을 것이 없다고 한다 (행을 건너뛰었다). 있을 수 없는 일이다: 등록의
			// 확인과 묶음을 읽는 규칙이 어긋났다. "이미 있다"나 "전체 판을 먼저 올리라"로 잘못 알리지 않는다.
			throw new IllegalStateException("등록한 개체 " + done.registration().entity().id() + " 의 묶음을 넣지 못했습니다: "
					+ ingest.outcome() + " " + ingest.reasonCode() + " " + ingest.reasonDetail());
		}
		Edition edition = this.editions.findEdition(ingest.editionId())
			.orElseThrow(() -> new IllegalStateException("등록한 판 " + ingest.editionId() + " 을 읽지 못했습니다."));
		String entityId = done.registration().entity().id();
		EntityViews.Item entity = EntityViews.require(this.entityViews.items(List.of(entityId), effectiveDate), entityId,
				"등록한 개체");
		// 이 등록의 변동 이벤트: 그 판에서 이 개체의 항목 하나다.
		ChangeEvent event = done.result()
			.editionChanges()
			.stream()
			.filter(candidate -> candidate.primaryEntityId().equals(entityId))
			.findFirst()
			.orElse(null);
		Processing processing = null;
		if (event != null) {
			ProcessedChange change = done.result()
				.changes()
				.stream()
				.filter(candidate -> candidate.changeEventId().equals(event.id()))
				.findFirst()
				.orElse(null);
			processing = new Processing(event.status().name(), change == null ? null : change.failedStage(),
					change == null ? null : change.failureCode(), change == null ? 0 : change.actionCount());
		}
		return new Registered(packId, effectiveDate.toString(), entity,
				new Basis(edition.inputSourceId(), done.registration().inputSourceLabel(), edition.editionNo(),
						edition.effectiveDate()),
				edition.id(), event == null ? null : event.id(), processing, done.result().processingNotStarted(), List.of());
	}

	/**
	 * 개체 하나를 그 관계들과 함께 등록한다 (카드 C-27, D2 AD-535). 개체가 한 판, 관계마다 한 판이다. 모두 되거나 모두
	 * 안 된다. 관계는 한쪽 끝이 이 개체여야 한다. 함께 주는 관계는 이 개체의 제약에 센다.
	 */
	private Registered registerWithRelations(String packId, String entityType, String key, Map<String, ?> values,
			List<RelationRegistrations.Request> requested, LocalDate given) {
		AuditTrail.detail("relations", String.valueOf(requested.size()));
		EditionProcessing.TogetherDone done = this.processing.registerTogether(packId, () -> {
			LocalDate date = given != null ? given : LocalDate.now(this.clock.withZone(this.installationZone));
			AuditTrail.asOf(date);
			return date;
		}, (pack, date) -> {
			DirectRegistration.Registration read;
			try {
				read = DirectRegistration.read(pack, entityType, key, values);
			}
			catch (DirectRegistration.RejectedException e) {
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, e.code(), e.field(), e.getMessage());
			}
			String entityId = read.entity().id();
			List<RelationRegistration.Registration> prepared = new ArrayList<>();
			for (int i = 0; i < requested.size(); i++) {
				RelationRegistrations.Request request = requested.get(i);
				String prefix = "relations[" + i + "].";
				try {
					RelationRegistration.Registration relation = RelationRegistration.prepare(pack, request.relationType(),
							request.fromType(), request.fromKey(), request.toType(), request.toKey(), request.replaceExisting(),
							date, this.entities, this.relations, List.of(entityId));
					if (!relation.source().id().equals(entityId) && !relation.target().id().equals(entityId)) {
						throw new ApiProblemException(HttpStatus.BAD_REQUEST, "RELATION_NOT_OF_ENTITY", prefix + "from",
								"함께 등록하는 관계의 한쪽 끝은 등록하는 개체여야 합니다. from 이나 to 에 이 개체의 유형과 키를 넣거나,"
										+ " 다른 개체 사이의 관계는 관계 등록으로 따로 보내세요.");
					}
					prepared.add(relation);
				}
				catch (DirectRegistration.RejectedException e) {
					throw RelationRegistrations.problem(e, prefix);
				}
			}
			try {
				return new EditionProcessing.Together(
						DirectRegistration.prepare(pack, entityType, key, values, this.entities, prepared), prepared);
			}
			catch (DirectRegistration.ConstraintsViolatedException e) {
				throw violated(e, Masking.hidden(pack));
			}
			catch (DirectRegistration.RejectedException e) {
				throw new ApiProblemException("ENTITY_EXISTS".equals(e.code()) ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST,
						e.code(), e.field(), e.getMessage());
			}
		});
		LocalDate effectiveDate = done.effectiveDate();
		if (done.notAccepted() != null) {
			AuditTrail.detail("outcome", done.notAccepted().result().outcome().name());
			throw RelationRegistrations.notAccepted(done.notAccepted(), effectiveDate);
		}
		EditionProcessingResult first = done.results().get(0);
		AuditTrail.detail("outcome", first.ingest().outcome().name());
		AuditTrail.detail("editionId", first.ingest().editionId());
		Edition edition = this.editions.findEdition(first.ingest().editionId())
			.orElseThrow(() -> new IllegalStateException("등록한 판 " + first.ingest().editionId() + " 을 읽지 못했습니다."));
		String entityId = done.registrations().entity().entity().id();
		EntityViews.Item entity = EntityViews.require(this.entityViews.items(List.of(entityId), effectiveDate), entityId,
				"등록한 개체");
		ChangeEvent event = first.editionChanges()
			.stream()
			.filter(candidate -> candidate.primaryEntityId().equals(entityId))
			.findFirst()
			.orElse(null);
		Processing processing = null;
		if (event != null) {
			ProcessedChange change = first.changes()
				.stream()
				.filter(candidate -> candidate.changeEventId().equals(event.id()))
				.findFirst()
				.orElse(null);
			processing = new Processing(event.status().name(), change == null ? null : change.failedStage(),
					change == null ? null : change.failureCode(), change == null ? 0 : change.actionCount());
		}
		InputSourceLabels labels = new InputSourceLabels(this.packs);
		List<RelationRegistrations.View> views = new ArrayList<>();
		for (int i = 0; i < done.registrations().relations().size(); i++) {
			views.add(RelationRegistrations.view(done.registrations().relations().get(i), done.results().get(i + 1),
					effectiveDate, this.editions, this.entityViews, labels));
		}
		return new Registered(packId, effectiveDate.toString(), entity,
				new Basis(edition.inputSourceId(), done.registrations().entity().inputSourceLabel(), edition.editionNo(),
						edition.effectiveDate()),
				edition.id(), event == null ? null : event.id(), processing, first.processingNotStarted(), views);
	}

	/** 요청의 관계들. 없으면 빈 목록이다. 하나하나는 {@link RelationRegistrations#parse} 가 읽는다. */
	private static List<RelationRegistrations.Request> relations(Object given) {
		if (given == null) {
			return List.of();
		}
		if (!(given instanceof List<?> list)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_RELATIONS", "relations",
					"관계(relations)의 모양이 틀렸습니다. 관계의 목록으로 넣거나 그 항목을 빼고 다시 보내세요.");
		}
		if (list.size() > MAX_RELATIONS) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_RELATIONS", "relations", "한 번에 함께 등록하는 관계는 "
					+ MAX_RELATIONS + "개까지입니다. 나눠서 관계 등록으로 보내세요.");
		}
		List<RelationRegistrations.Request> requests = new ArrayList<>();
		for (int i = 0; i < list.size(); i++) {
			RelationRegistrations.Request request = RelationRegistrations.parse(list.get(i), "relations[" + i + "].");
			// 한 요청의 관계는 서로 겹치지 않아야 한다: 저장소를 보고 끝낼 것을 가릴 때 같은 요청의 앞 관계는 아직 없다.
			for (RelationRegistrations.Request before : requests) {
				boolean sameStart = before.relationType().equals(request.relationType())
						&& before.fromType().equals(request.fromType()) && before.fromKey().equals(request.fromKey());
				if (sameStart && before.toType().equals(request.toType()) && before.toKey().equals(request.toKey())) {
					throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_RELATIONS", "relations[" + i + "]",
							"같은 관계를 두 번 적었습니다. 하나만 남기고 다시 보내세요.");
				}
				if (sameStart && (before.replaceExisting() || request.replaceExisting())) {
					throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_RELATIONS", "relations[" + i + "]",
							"같은 출발의 같은 유형의 관계를 여럿 적으면서 앞의 것을 바꾼다 (replaceExisting)고 적었습니다. 바꾸는 등록은 그"
									+ " 출발과 유형에 관계 하나만 남깁니다. 하나만 적거나 replaceExisting 을 빼고 다시 보내세요.");
				}
			}
			requests.add(request);
		}
		return requests;
	}

	/** 한 번에 함께 등록하는 관계의 수의 한도. 관계마다 판이 하나다. */
	static final int MAX_RELATIONS = 50;

	/** 어긴 것 하나를 답의 모양으로. 속성에 건 제약이 아니면 속성의 이름은 없다. */
	/**
	 * 제약을 어겼다는 답. link 의 문구에는 처음 어긴 것의 문구 (값이 들어 있다)가 실린다: 어긴 것 가운데 가리는 것이 하나라도
	 * 있으면 맨 위의 문구에는 건수만 적는다 (D2 AD-577). 어긴 것은 violations 에 하나씩 (가릴 것은 가려서) 있다.
	 */
	private static ConstraintViolationProblem violated(DirectRegistration.ConstraintsViolatedException e,
			java.util.SortedSet<String> hidden) {
		boolean any = e.violations().stream().anyMatch(violation -> masks(violation, hidden));
		String detail = any
				? "등록할 개체가 Pack 의 제약을 " + e.violations().size() + "건 어깁니다. 값을 고쳐 다시 보내세요."
				: e.getMessage();
		return new ConstraintViolationProblem(any ? "values" : e.field(), detail + " 어긴 것은 violations 에 모두 있습니다.",
				e.violations().stream().map(violation -> violation(violation, hidden)).toList());
	}

	private static ConstraintViolationProblem.Violation violation(ConstraintViolation violation, java.util.SortedSet<String> hidden) {
		boolean attribute = violation.pathKind() == ConstraintViolation.PathKind.ATTRIBUTE;
		// 가릴 속성 (D2 AD-577): 값을 넣은 사람도 권한을 따른다. 어느 속성이 어느 제약을 어겼는지는 준다.
		if (masks(violation, hidden)) {
			Masking.noteMasked();
			return new ConstraintViolationProblem.Violation(attribute ? violation.pathName() : null, null,
					violation.constraintKind(), violation.constraintName(), Masking.MASKED_TEXT, true);
		}
		return new ConstraintViolationProblem.Violation(attribute ? violation.pathName() : null, violation.value(),
				violation.constraintKind(), violation.constraintName(), violation.message(), false);
	}

	/**
	 * 그 위반의 값과 문구를 가리는가. 가릴 속성에 건 제약이면 가린다. 속성이나 관계에 걸지 않은 제약 (여러 값을 함께 보는 것)은
	 * 어느 속성의 값이 문구에 실리는지 가를 수 없어, 가릴 속성이 하나라도 있으면 가린다. 두 속성을 견주는 제약도 그렇다.
	 * 관계에 건 제약의 값은 개체다.
	 */
	/** 두 속성을 견주는 제약의 종류 (SHACL 의 이름). */
	private static final java.util.Set<String> PAIR_CONSTRAINTS = java.util.Set.of("Equals", "Disjoint", "LessThan", "LessThanOrEquals");

	static boolean masks(ConstraintViolation violation, java.util.SortedSet<String> hidden) {
		if (hidden.isEmpty()) {
			return false;
		}
		// 두 속성을 견주는 제약 (같다, 겹치지 않는다, 작다)은 어긴 값에 상대 속성의 값이 실릴 수 있다: 상대가 가릴 속성인지
		// 여기서 알 수 없어, 가릴 속성이 하나라도 있으면 가린다.
		if (PAIR_CONSTRAINTS.contains(violation.constraintKind())) {
			return true;
		}
		return switch (violation.pathKind()) {
			case ATTRIBUTE -> hidden.contains(violation.pathName());
			case RELATION -> false;
			default -> true;
		};
	}

	/** 요청의 값들: 속성의 이름에서 값으로 가는 객체다. 없으면 빈 모음이다. 값 하나하나는 link 가 읽는다. */
	private static Map<String, ?> values(Object given) {
		if (given == null) {
			return Map.of();
		}
		if (!(given instanceof Map<?, ?> map) || map.keySet().stream().anyMatch(name -> !(name instanceof String))) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_VALUES", "values",
					"값(values)의 모양이 틀렸습니다. 속성의 이름에서 값으로 가는 객체로 넣어 다시 보내세요 (예: { \"속성\": \"값\" }).");
		}
		// 값이 null 인 속성도 그대로 넘긴다: link 가 "값이 없는 속성은 빼고 보내라"고 알린다.
		Map<String, Object> values = new java.util.LinkedHashMap<>();
		map.forEach((name, value) -> values.put((String) name, value));
		return values;
	}

	/**
	 * 요청의 적용일. 주지 않았으면 null 이다 (오늘로 등록한다: 부르는 쪽이 차례를 잡은 뒤에 정한다).
	 * 변경 묶음의 적용일이므로 받는 범위의 첫 날은 받지 않는다 (D3 6절 "변경 묶음").
	 */
	static LocalDate effectiveDate(Object given) {
		if (given == null) {
			return null;
		}
		LocalDate date = null;
		if (given instanceof String text) {
			try {
				date = LocalDate.parse(text);
			}
			catch (DateTimeParseException e) {
				// 아래에서 거부한다.
				date = null;
			}
		}
		if (date == null || !date.isAfter(LocalDate.of(1, 1, 1)) || date.getYear() > 9999) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_EFFECTIVE_DATE", "effectiveDate",
					"적용일(effectiveDate)이 틀렸습니다. 0001-01-02 부터 9999-12-31 까지의 날짜를 2026-03-01 과 같이 적거나, 적용일 없이"
							+ " 보내세요 (오늘로 등록합니다).");
		}
		return date;
	}

}
