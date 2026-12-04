package com.altumlab.tabnit.api;

import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.core.RelationQuery;
import com.altumlab.tabnit.link.DirectRegistration;
import com.altumlab.tabnit.link.EditionRecords;
import com.altumlab.tabnit.link.RelationRegistration;
import com.altumlab.tabnit.pack.PackDefinitions;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 관계를 하나씩 등록한다 (규격의 registerRelation. 카드 C-27, D7 4절 "관계 등록", D2 AD-477, AD-535).
 *
 * <p>받고, 확인하고, 넘기고, 돌려준다. 등록 하나는 그 관계의 "직접 등록" 입력 자료의 변경 묶음 하나다. 무엇을 자동으로
 * 끝내는지와 받지 않는 경우는 link 의 {@link RelationRegistration} 이 정하고, 넣고 변동을 처리하는 차례는
 * {@link EditionProcessing} 이 정한다. 판 올리기 권한이 있는 사람만 부른다 (보안 구성이 막는다).
 */
@RestController
class RelationRegistrationController {

	static final String PATH = "/api/v1/relations";

	private final EditionProcessing processing;

	private final EntityQuery entities;

	private final RelationQuery relations;

	private final EditionRecords editions;

	private final EntityViews entityViews;

	private final PackDefinitions packs;

	private final Clock clock;

	private final ZoneId installationZone;

	RelationRegistrationController(EditionProcessing processing, EntityQuery entities, RelationQuery relations,
			EditionRecords editions, EntityViews entityViews, PackDefinitions packs, Clock clock, ZoneId installationZone) {
		this.processing = processing;
		this.entities = entities;
		this.relations = relations;
		this.editions = editions;
		this.entityViews = entityViews;
		this.packs = packs;
		this.clock = clock;
		this.installationZone = installationZone;
	}

	/**
	 * 규격의 RelationRegistration.
	 *
	 * @param asOf 조회 시점: 이 등록의 적용일이다
	 * @param processingNotStarted 등록은 됐는데 변동의 처리를 시작하지 못했는가. 그러면 변동은 대기로 남아 있다
	 */
	record Registered(String packId, String asOf, RelationRegistrations.View relation, boolean processingNotStarted) {
	}

	@PostMapping(PATH)
	@ResponseStatus(HttpStatus.CREATED)
	@Audited(action = "registerRelation")
	Registered register(@RequestBody Map<String, Object> body) {
		if (!(body.get("packId") instanceof String packId) || packId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		AuditTrail.target("packId", packId);
		RelationRegistrations.Request request = RelationRegistrations.parse(body, "");
		AuditTrail.target("relationType", request.relationType());
		AuditTrail.target("from", request.fromType() + " " + request.fromKey());
		AuditTrail.target("to", request.toType() + " " + request.toKey());
		LocalDate given = EntityRegistrationController.effectiveDate(body.get("effectiveDate"));
		if (given != null) {
			AuditTrail.asOf(given);
		}

		EditionProcessing.TogetherDone done = this.processing.registerTogether(packId, () -> {
			// 적용일을 주지 않았으면 오늘이다: 설치 설정의 시간대에서의 날짜. 그 Pack 의 처리 차례를 잡은 뒤에 정한다.
			LocalDate date = given != null ? given : LocalDate.now(this.clock.withZone(this.installationZone));
			AuditTrail.asOf(date);
			return date;
		}, (pack, date) -> {
			try {
				return new EditionProcessing.Together(null,
						List.of(RelationRegistration.prepare(pack, request.relationType(), request.fromType(), request.fromKey(),
								request.toType(), request.toKey(), request.replaceExisting(), date, this.entities, this.relations,
								List.of())));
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
		AuditTrail.detail("replaceExisting", String.valueOf(request.replaceExisting()));
		AuditTrail.detail("ended", String.valueOf(registration.ended().size()));
		return new Registered(packId, done.effectiveDate().toString(),
				RelationRegistrations.view(registration, result, done.effectiveDate(), this.editions, this.entityViews,
						new InputSourceLabels(this.packs)),
				result.processingNotStarted());
	}

}
