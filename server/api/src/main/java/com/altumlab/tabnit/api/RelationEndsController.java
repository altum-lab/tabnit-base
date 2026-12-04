package com.altumlab.tabnit.api;

import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.core.EntityRef;
import com.altumlab.tabnit.core.RelationQuery;
import com.altumlab.tabnit.link.DirectRegistration;
import com.altumlab.tabnit.link.EditionRecords;
import com.altumlab.tabnit.link.RegisteredRelationEnds;
import com.altumlab.tabnit.link.RelationRegistration;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackDefinitions;
import com.altumlab.tabnit.rules.ActionRecords;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 관계를 끝내고, 등록이 끝내 막아 둔 대상을 보고, 파일에 맡긴다 (규격의 endRelation, listRelationEnds, releaseRelation.
 * 카드 C-33, D7 4절 "관계 끝내기", D2 AD-537).
 *
 * <p>받고, 확인하고, 넘기고, 돌려준다. 무엇을 끝내는지와 받지 않는 경우, 막힌 대상과 맡기기는 link 가 정한다
 * ({@link RelationRegistration#prepareEnd}, {@link RegisteredRelationEnds}). 끝내기와 맡기기는 판 올리기 권한이 있는
 * 사람만 한다 (보안 구성이 막는다).
 */
@RestController
class RelationEndsController {

	static final String PATH = "/api/v1/relation-ends";

	static final String RELEASES_PATH = "/api/v1/relation-releases";

	private final EditionProcessing processing;

	private final EntityQuery entities;

	private final RelationQuery relations;

	private final EditionRecords editions;

	private final EntityViews entityViews;

	private final PackDefinitions packs;

	private final RegisteredRelationEnds ends;

	private final Clock clock;

	private final ZoneId installationZone;

	RelationEndsController(EditionProcessing processing, EntityQuery entities, RelationQuery relations, EditionRecords editions,
			EntityViews entityViews, PackDefinitions packs, RegisteredRelationEnds ends, Clock clock, ZoneId installationZone) {
		this.processing = processing;
		this.entities = entities;
		this.relations = relations;
		this.editions = editions;
		this.entityViews = entityViews;
		this.packs = packs;
		this.ends = ends;
		this.clock = clock;
		this.installationZone = installationZone;
	}

	/**
	 * 규격의 RelationEnd: 관계를 끝낸 결과.
	 *
	 * @param asOf 조회 시점: 끝낸 날이다. 그 날부터 그 관계는 유효하지 않다
	 * @param endedRelations 끝낸 관계. 같은 관계를 여러 입력 자료가 넣어 두었으면 여럿이다
	 */
	record Ended(String packId, String asOf, String relationType, EntityViews.Item from, EntityViews.Item to,
			List<RelationRegistrations.Ended> endedRelations, EntityRegistrationController.Basis basis, String editionId,
			String changeEventId, EntityRegistrationController.Processing processing, boolean processingNotStarted) {
	}

	/** 규격의 BlockedRelation: 등록이 끝내 막아 둔 대상 하나. */
	record Blocked(String relationId, String relationType, EntityViews.Item from, EntityViews.Item to, LocalDate endedOn,
			String endedByInputSourceId, String endedByInputSourceLabel, int endedByEditionNo) {
	}

	/** 규격의 BlockedRelationList. 순서는 link 가 준 그대로다. */
	record BlockedList(String packId, String entityId, EntityViews.Item entity, String asOf, List<Blocked> blocked) {
	}

	/** 규격의 RelationRelease. */
	record Released(String packId, String relationType, String fromEntityId, String toEntityId, int released) {
	}

	@PostMapping(PATH)
	@ResponseStatus(HttpStatus.CREATED)
	@Audited(action = "endRelation")
	Ended end(@RequestBody Map<String, Object> body) {
		String packId = packId(body);
		RelationRegistrations.Request request = RelationRegistrations.parse(body, "");
		target(request);
		LocalDate given = EntityRegistrationController.effectiveDate(body.get("effectiveDate"));
		if (given != null) {
			AuditTrail.asOf(given);
		}
		EditionProcessing.TogetherDone done = this.processing.registerTogether(packId, () -> {
			// 끝내는 날을 주지 않았으면 오늘이다: 설치 설정의 시간대에서의 날짜. 그 Pack 의 처리 차례를 잡은 뒤에 정한다.
			LocalDate date = given != null ? given : LocalDate.now(this.clock.withZone(this.installationZone));
			AuditTrail.asOf(date);
			return date;
		}, (pack, date) -> {
			try {
				return new EditionProcessing.Together(null, List.of(RelationRegistration.prepareEnd(pack, request.relationType(),
						request.fromType(), request.fromKey(), request.toType(), request.toKey(), date, this.entities,
						this.relations)));
			}
			catch (DirectRegistration.RejectedException e) {
				throw RelationRegistrations.problem(e, "");
			}
		});
		if (done.notAccepted() != null) {
			AuditTrail.detail("outcome", done.notAccepted().result().outcome().name());
			throw RelationRegistrations.notAccepted(done.notAccepted(), done.effectiveDate());
		}
		EditionProcessingResult result = done.results().get(0);
		RelationRegistration.Registration registration = done.registrations().relations().get(0);
		AuditTrail.detail("outcome", result.ingest().outcome().name());
		AuditTrail.detail("editionId", result.ingest().editionId());
		AuditTrail.detail("ended", String.valueOf(registration.ended().size()));
		RelationRegistrations.View view = RelationRegistrations.view(registration, result, done.effectiveDate(), this.editions,
				this.entityViews, new InputSourceLabels(this.packs));
		return new Ended(packId, done.effectiveDate().toString(), view.relationType(), view.from(), view.to(),
				view.endedRelations(), view.basis(), view.editionId(), view.changeEventId(), view.processing(),
				result.processingNotStarted());
	}

	@GetMapping(PATH)
	@Audited(action = "listRelationEnds", params = "entityId")
	BlockedList list(@RequestParam(required = false) String entityId, @RequestParam(required = false) String asOf) {
		if (entityId == null || entityId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_ENTITY_ID", "entityId",
					"개체의 id 가 없습니다. entityId 에 개체의 id 를 넣어 다시 보내세요.");
		}
		if (!ActionRecords.isReadableEntityId(entityId)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_ENTITY_ID", "entityId",
					"개체의 id 에 쓸 수 없는 글자가 있습니다. 서버가 준 id 를 그대로 넣어 다시 보내세요.");
		}
		// 조회 시점은 표시 이름을 읽는 날이다. 주지 않았으면 오늘이고 답에 담는다.
		LocalDate date = asOf(asOf);
		AuditTrail.asOf(date);
		EntityRef entity = this.entities.find(entityId)
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "ENTITY_NOT_FOUND", "entityId",
					"그런 개체가 없습니다. 개체의 id 를 확인하세요."));
		List<RegisteredRelationEnds.Blocked> found = this.ends.blockedOf(entity.packId(), entityId);
		List<String> ids = new ArrayList<>();
		ids.add(entityId);
		for (RegisteredRelationEnds.Blocked blocked : found) {
			ids.add(blocked.sourceEntityId());
			ids.add(blocked.targetEntityId());
		}
		Map<String, EntityViews.Item> items = this.entityViews.items(ids, date);
		InputSourceLabels labels = new InputSourceLabels(this.packs);
		List<Blocked> blocked = new ArrayList<>();
		for (RegisteredRelationEnds.Blocked one : found) {
			blocked.add(new Blocked(one.relationId(), one.relationType(),
					EntityViews.require(items, one.sourceEntityId(), "관계의 출발 개체"),
					EntityViews.require(items, one.targetEntityId(), "관계의 도착 개체"), one.endedOn(), one.endedByInputSourceId(),
					labels.label(entity.packId(), one.endedByInputSourceId()), one.endedByEditionNo()));
		}
		// 그 개체의 Pack 과 유형과 키를 함께 준다: 화면이 그 개체의 관계를 등록하고 끝낼 때 쓴다.
		return new BlockedList(entity.packId(), entityId, EntityViews.require(items, entityId, "개체"), date.toString(), blocked);
	}

	@PostMapping(RELEASES_PATH)
	@Audited(action = "releaseRelation")
	Released release(@RequestBody Map<String, Object> body, Authentication authentication) {
		if (authentication == null) {
			throw new IllegalStateException("로그인한 사람 없이 관계를 파일에 맡기는 요청이 들어왔습니다");
		}
		String packId = packId(body);
		RelationRegistrations.Request request = RelationRegistrations.parse(body, "");
		target(request);
		// NUL 이 든 식별자의 Pack 은 있을 수 없다. 저장소에 묻지 않고 없는 것으로 답한다.
		PackDefinition pack = (packId.indexOf('\u0000') >= 0 ? java.util.Optional.<PackDefinition>empty() : this.packs.find(packId))
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_NOT_FOUND", "packId",
					"그런 Pack 이 없습니다. Pack 의 식별자를 확인하세요."));
		int released;
		try {
			released = this.ends.release(pack, request.relationType(), request.fromType(), request.fromKey(), request.toType(),
					request.toKey(), authentication.getName(), this.clock.instant());
		}
		catch (DirectRegistration.RejectedException e) {
			throw RelationRegistrations.problem(e, "");
		}
		AuditTrail.detail("released", String.valueOf(released));
		return new Released(packId, request.relationType(), new EntityRef(packId, request.fromType(), request.fromKey()).id(),
				new EntityRef(packId, request.toType(), request.toKey()).id(), released);
	}

	private static String packId(Map<String, Object> body) {
		if (!(body.get("packId") instanceof String packId) || packId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		AuditTrail.target("packId", packId);
		return packId;
	}

	private static void target(RelationRegistrations.Request request) {
		AuditTrail.target("relationType", request.relationType());
		AuditTrail.target("from", request.fromType() + " " + request.fromKey());
		AuditTrail.target("to", request.toType() + " " + request.toKey());
	}

	private LocalDate asOf(String asOf) {
		if (asOf == null) {
			return LocalDate.now(this.clock.withZone(this.installationZone));
		}
		LocalDate date;
		try {
			date = LocalDate.parse(asOf);
		}
		catch (DateTimeParseException e) {
			date = null;
		}
		if (date == null || date.getYear() < 1 || date.getYear() > 9999) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_AS_OF", "asOf",
					"조회 시점이 틀렸습니다. 0001-01-01 부터 9999-12-31 까지의 날짜를 2026-03-01 과 같이 적어 다시 보내세요.");
		}
		return date;
	}

}
