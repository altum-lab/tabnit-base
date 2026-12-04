package com.altumlab.tabnit.api;

import com.altumlab.tabnit.link.ChangeEvent;
import com.altumlab.tabnit.link.DirectRegistration;
import com.altumlab.tabnit.link.Edition;
import com.altumlab.tabnit.link.EditionIngest;
import com.altumlab.tabnit.link.EditionRecords;
import com.altumlab.tabnit.link.IngestOutcome;
import com.altumlab.tabnit.link.IngestResult;
import com.altumlab.tabnit.link.RelationRegistration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * 관계의 등록에서 요청을 읽고 답을 만드는 일 (D7 4절 "관계 등록", D2 AD-535, 카드 C-27). 관계 하나를 따로 등록하는
 * 길과 개체를 등록하면서 함께 주는 길이 같이 쓴다. 등록의 규칙은 link 의 {@link RelationRegistration} 이 정한다.
 */
final class RelationRegistrations {

	private RelationRegistrations() {
	}

	/** 요청의 관계 하나. */
	record Request(String relationType, String fromType, String fromKey, String toType, String toKey,
			boolean replaceExisting) {
	}

	/** 규격의 EndedRelation: 이 등록이 자동으로 끝낸 관계 하나. */
	record Ended(String relationId, String relationType, String fromEntityId, String toEntityId, LocalDate validFrom,
			LocalDate endedOn, boolean replaced, String inputSourceId, String inputSourceLabel, int editionNo) {
	}

	/**
	 * 규격의 RegisteredRelation: 등록한 관계 하나와 그 근거.
	 *
	 * @param validFrom 그 관계가 유효해지는 날: 등록의 적용일
	 * @param endedRelations 이 등록이 자동으로 끝낸 관계. 관계의 식별자의 글자 코드 순이다
	 */
	record View(String relationType, EntityViews.Item from, EntityViews.Item to, LocalDate validFrom,
			List<Ended> endedRelations, EntityRegistrationController.Basis basis, String editionId, String changeEventId,
			EntityRegistrationController.Processing processing) {
	}

	/**
	 * 요청의 관계 하나를 읽는다. 글자가 아닌 값을 글자로 바꿔 받지 않는다.
	 *
	 * @param prefix 틀린 항목의 이름의 앞머리. 따로 등록하면 빈 글자, 함께 등록하면 "relations[0]." 따위
	 */
	static Request parse(Object given, String prefix) {
		if (!(given instanceof Map<?, ?> body)) {
			// 함께 등록할 때의 자리는 "relations[0]" 의 모양이다 (앞머리의 끝의 점을 뗀다).
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_RELATION",
					prefix.isEmpty() ? "relation" : prefix.substring(0, prefix.length() - 1),
					"관계의 모양이 틀렸습니다. relationType, from, to 를 가진 객체로 넣어 다시 보내세요.");
		}
		if (!(body.get("relationType") instanceof String relationType) || relationType.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_RELATION_TYPE", prefix + "relationType",
					"관계 유형이 없습니다. relationType 에 등록할 관계의 유형을 넣어 다시 보내세요.");
		}
		String[] from = end(body.get("from"), prefix + "from");
		String[] to = end(body.get("to"), prefix + "to");
		Object replace = body.get("replaceExisting");
		if (replace != null && !(replace instanceof Boolean)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_REPLACE_EXISTING", prefix + "replaceExisting",
					"앞의 관계를 바꿀지(replaceExisting)는 true 또는 false 여야 합니다. 값을 고치거나 그 항목을 빼고 다시 보내세요.");
		}
		return new Request(relationType, from[0], from[1], to[0], to[1], Boolean.TRUE.equals(replace));
	}

	private static String[] end(Object given, String field) {
		if (!(given instanceof Map<?, ?> end) || !(end.get("entityType") instanceof String type) || type.isEmpty()
				|| !(end.get("key") instanceof String key) || key.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_RELATION_END", field, "관계의 끝(" + field
					+ ")이 없거나 틀렸습니다. 개체의 유형과 키를 글자로 넣어 다시 보내세요 (예: { \"entityType\": \"유형\", \"key\": \"키\" }).");
		}
		return new String[] { type, key };
	}

	/** link 가 받지 않은 까닭을 HTTP 의 답으로 옮긴다. 문구는 link 가 쓴 사용자 문구다. */
	static ApiProblemException problem(DirectRegistration.RejectedException e, String prefix) {
		HttpStatus status = switch (e.code()) {
			case "RELATION_END_NOT_FOUND", "RELATION_NOT_FOUND" -> HttpStatus.NOT_FOUND;
			case "RELATION_NOT_ENDABLE", "NOTHING_TO_RELEASE" -> HttpStatus.CONFLICT;
			default -> HttpStatus.BAD_REQUEST;
		};
		return new ApiProblemException(status, e.code(), prefix + e.field(), e.getMessage());
	}

	/** 함께 넣은 등록 가운데 하나를 받지 않았다: 판 올리기의 거부와 같은 모양으로 알린다. */
	static RuntimeException notAccepted(EditionIngest.NotAcceptedException e, LocalDate effectiveDate) {
		IngestResult result = e.result();
		if (result.outcome() != IngestOutcome.REJECTED) {
			// link 가 읽고 확인한 등록인데 넣을 것이 없다고 한다. 있을 수 없는 일이다: 등록의 확인과 계획이 어긋났다.
			return new IllegalStateException("등록의 묶음 (" + (e.index() + 1) + "번째)을 넣지 못했습니다: " + result.outcome());
		}
		return new EditionRejectedException(result.reasonCode(), result.reasonDetail(), false,
				"EFFECTIVE_DATE_BEFORE_PREVIOUS".equals(result.reasonCode())
						? "적용일 " + effectiveDate + " 이(가) 같은 종류의 앞 등록의 적용일보다 앞섭니다. 등록은 같은 유형 (관계는 같은 관계"
								+ " 유형과 양 끝의 유형)의 앞 등록과 같거나 늦은 적용일로만 받습니다. effectiveDate 를 그 날이나 그 뒤의"
								+ " 날짜로 넣어 다시 보내세요."
						: EditionRejections.message(result.reasonCode(), result.reasonDetail()));
	}

	/** 등록한 관계 하나의 답. */
	static View view(RelationRegistration.Registration registration, EditionProcessingResult result, LocalDate effectiveDate,
			EditionRecords editions, EntityViews entityViews, InputSourceLabels labels) {
		String editionId = result.ingest().editionId();
		Edition edition = editions.findEdition(editionId)
			.orElseThrow(() -> new IllegalStateException("등록한 판 " + editionId + " 을 읽지 못했습니다."));
		String fromId = registration.source().id();
		String toId = registration.target().id();
		Map<String, EntityViews.Item> items = entityViews.items(List.of(fromId, toId), effectiveDate);
		// 이 등록의 변동 이벤트: 그 판이 만든 것은 이 관계의 항목 하나다.
		ChangeEvent event = result.editionChanges().stream().findFirst().orElse(null);
		EntityRegistrationController.Processing processing = null;
		if (event != null) {
			ProcessedChange change = result.changes()
				.stream()
				.filter(candidate -> candidate.changeEventId().equals(event.id()))
				.findFirst()
				.orElse(null);
			processing = new EntityRegistrationController.Processing(event.status().name(),
					change == null ? null : change.failedStage(), change == null ? null : change.failureCode(),
					change == null ? 0 : change.actionCount());
		}
		List<Ended> ended = new ArrayList<>();
		for (RelationRegistration.Ended end : registration.ended()) {
			ended.add(new Ended(end.relation().id(), end.relation().relationType(), end.relation().sourceEntityId(),
					end.relation().targetEntityId(), end.relation().period().from(), end.endedOn(), end.replaced(),
					end.relation().provenance().inputSourceId(),
					labels.label(registration.source().packId(), end.relation().provenance().inputSourceId()),
					end.relation().provenance().editionNo()));
		}
		return new View(registration.relationType(), EntityViews.require(items, fromId, "관계의 출발 개체"),
				EntityViews.require(items, toId, "관계의 도착 개체"), effectiveDate, ended,
				new EntityRegistrationController.Basis(edition.inputSourceId(), registration.sourceLabel(), edition.editionNo(),
						edition.effectiveDate()),
				edition.id(), event == null ? null : event.id(), processing);
	}
}
