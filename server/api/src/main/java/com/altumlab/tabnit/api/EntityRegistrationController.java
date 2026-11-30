package com.altumlab.tabnit.api;

import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.link.ChangeEvent;
import com.altumlab.tabnit.link.DirectRegistration;
import com.altumlab.tabnit.link.Edition;
import com.altumlab.tabnit.link.EditionRecords;
import com.altumlab.tabnit.link.IngestOutcome;
import com.altumlab.tabnit.link.IngestResult;
import com.altumlab.tabnit.pack.ConstraintChecker;
import com.altumlab.tabnit.pack.ConstraintData;
import com.altumlab.tabnit.pack.ConstraintViolation;
import com.altumlab.tabnit.pack.PackDefinition;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 개체를 하나씩 등록한다 (규격의 registerEntity. 카드 C-20, D7 4절 "개체 등록", D2 AD-476, AD-493).
 *
 * <p>받고, 확인하고, 넘기고, 돌려준다. 등록 하나는 그 유형의 "직접 등록" 입력 자료의 변경 묶음 하나다: 무엇이 그 묶음에
 * 담기는지와 값을 읽는 법은 link ({@link DirectRegistration})가, 제약은 pack ({@link ConstraintChecker})이, 넣고 변동을
 * 처리하는 차례는 {@link EditionProcessing} 이 정한다. 판 올리기와 달리 제약을 어긴 개체는 받지 않는다 (400).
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

	EntityRegistrationController(EditionProcessing processing, EntityQuery entities, EditionRecords editions,
			EntityViews entityViews, Clock clock, ZoneId installationZone) {
		this.processing = processing;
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
			Processing processing, boolean processingNotStarted) {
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
		Map<String, String> values = values(body.get("values"));
		LocalDate effectiveDate = effectiveDate(body.get("effectiveDate"));
		AuditTrail.asOf(effectiveDate);

		EditionProcessing.Registration done = this.processing.register(packId, effectiveDate, pack -> {
			DirectRegistration.Registration read;
			try {
				read = DirectRegistration.read(pack, entityType, key, values);
			}
			catch (DirectRegistration.RejectedException e) {
				// 문구는 link 가 쓴 사용자 문구다: 무엇이 틀렸고 무엇을 하면 되는지가 있다.
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, e.code(), e.field(), e.getMessage());
			}
			// 이미 있는 개체는 등록하지 않는다. 파일로 들어왔든, 직접 등록했든, 관계의 끝으로만 만들어졌든 같다.
			if (this.entities.find(read.entity().id()).isPresent()) {
				throw new ApiProblemException(HttpStatus.CONFLICT, "ENTITY_EXISTS", "key", "유형 " + entityType + " 의 키 " + key
						+ " 인 개체가 이미 있습니다. 등록은 새 개체만 받습니다. 키를 확인하세요.");
			}
			requireConstraintsMet(pack, read);
			return read;
		});

		IngestResult ingest = done.result().ingest();
		AuditTrail.detail("outcome", ingest.outcome().name());
		AuditTrail.detail("editionId", ingest.editionId());
		if (ingest.outcome() == IngestOutcome.REJECTED) {
			// 묶음을 받지 않았다 (예: 같은 유형의 앞 등록보다 앞선 적용일). 판 올리기의 거부와 같은 모양으로 알린다.
			throw new EditionRejectedException(ingest.reasonCode(), ingest.reasonDetail(), false,
					EditionRejections.message(ingest.reasonCode(), ingest.reasonDetail()));
		}
		if (ingest.outcome() != IngestOutcome.ACCEPTED) {
			// 넣을 것이 없었다: 그 사이에 같은 개체가 같은 값으로 등록됐다.
			throw new ApiProblemException(HttpStatus.CONFLICT, "ENTITY_EXISTS", "key",
					"유형 " + entityType + " 의 키 " + key + " 인 개체가 이미 있습니다. 등록은 새 개체만 받습니다. 키를 확인하세요.");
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
				new Basis(edition.inputSourceId(), done.inputSourceLabel(), edition.editionNo(), edition.effectiveDate()),
				edition.id(), event == null ? null : event.id(), processing, done.result().processingNotStarted());
	}

	/**
	 * 등록할 개체를 Pack 의 제약에 건다. 어기면 받지 않는다 (D2 AD-476). 판으로 올리는 자료는 지금처럼 받고 보고한다.
	 * 거는 것은 등록할 개체 하나와 그 값이다: 관계를 세는 제약은 관계가 없는 것으로 본다.
	 */
	private static void requireConstraintsMet(PackDefinition pack, DirectRegistration.Registration read) {
		String entityId = read.entity().id();
		List<ConstraintData.Value> values = new ArrayList<>();
		read.values().forEach((name, value) -> values.add(new ConstraintData.Value(entityId, name, value)));
		List<ConstraintViolation> found = ConstraintChecker.check(pack, new ConstraintData(
				List.of(new ConstraintData.Entity(entityId, read.entity().entityType())), List.of(), values));
		List<ConstraintViolationProblem.Violation> violations = new ArrayList<>();
		for (ConstraintViolation violation : found) {
			// 경고와 알림은 막지 않는다. 어긴 것 (VIOLATION)만 막는다.
			if (violation.severity() == ConstraintViolation.Severity.VIOLATION) {
				violations.add(new ConstraintViolationProblem.Violation(
						violation.pathKind() == ConstraintViolation.PathKind.ATTRIBUTE ? violation.pathName() : null,
						violation.value(), violation.constraintKind(), violation.constraintName(), violation.message()));
			}
		}
		if (!violations.isEmpty()) {
			String attribute = violations.get(0).attribute();
			throw new ConstraintViolationProblem(attribute == null ? "values" : "values." + attribute,
					"등록할 개체가 Pack 의 제약을 " + violations.size() + "건 어깁니다. 처음 것: " + violations.get(0).message()
							+ " 값을 고쳐 다시 보내세요 (어긴 것은 violations 에 모두 있습니다).",
					violations);
		}
	}

	/** 요청의 값들: 속성의 이름에서 값. 값은 글자, 수, 참·거짓을 받아 글자로 넘긴다. 없으면 빈 모음이다. */
	private static Map<String, String> values(Object given) {
		if (given == null) {
			return Map.of();
		}
		if (!(given instanceof Map<?, ?> map)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_VALUES", "values",
					"값(values)의 모양이 틀렸습니다. 속성의 이름에서 값으로 가는 객체로 넣어 다시 보내세요 (예: { \"속성\": \"값\" }).");
		}
		Map<String, String> values = new TreeMap<>();
		for (Map.Entry<?, ?> entry : map.entrySet()) {
			String name = String.valueOf(entry.getKey());
			Object value = entry.getValue();
			String text;
			if (value instanceof String string) {
				text = string;
			}
			else if (value instanceof Boolean || value instanceof Integer || value instanceof Long
					|| value instanceof BigInteger) {
				text = value.toString();
			}
			else if (value instanceof BigDecimal decimal) {
				text = decimal.toPlainString();
			}
			else if (value instanceof Double || value instanceof Float) {
				double number = ((Number) value).doubleValue();
				// 지수 표기 없이 적는다. 수가 아닌 값 (무한대 따위)은 받지 않는다.
				text = Double.isFinite(number) ? BigDecimal.valueOf(number).toPlainString() : null;
			}
			else {
				text = null;
			}
			if (text == null) {
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_VALUE", "values." + name, "속성 " + name
						+ " 의 값을 읽을 수 없습니다. 글자, 수, true 나 false 가운데 하나로 넣으세요. 값이 없는 속성은 빼고 보내세요.");
			}
			values.put(name, text);
		}
		return values;
	}

	/**
	 * 요청의 적용일. 없으면 오늘이다: 설치 설정의 시간대에서의 날짜다 (조회 시점의 기본값과 같다, D2 AD-40).
	 * 변경 묶음의 적용일이므로 받는 범위의 첫 날은 받지 않는다 (D3 6절 "변경 묶음").
	 */
	private LocalDate effectiveDate(Object given) {
		if (given == null) {
			return LocalDate.now(this.clock.withZone(this.installationZone));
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
