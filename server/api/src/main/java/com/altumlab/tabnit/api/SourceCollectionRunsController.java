package com.altumlab.tabnit.api;

import com.altumlab.tabnit.connect.CollectionRun;
import com.altumlab.tabnit.connect.CollectionRunPage;
import com.altumlab.tabnit.connect.CollectionRuns;
import com.altumlab.tabnit.connect.Source;
import com.altumlab.tabnit.connect.Sources;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 수집의 이력을 보고, 예약을 기다리지 않고 수집을 지금 돌린다 (규격의 listSourceCollectionRuns, runSourceCollection.
 * D7 "수집의 예약과 증분", D2 AD-499, 카드 C-26). 이력은 보기 권한, 돌리는 것은 판 올리기 권한이다 (보안 구성이 막는다).
 *
 * <p>받고, 확인하고, 넘기고, 돌려준다. 수집을 돌리는 것은 {@link SourceCollectionRuns} 가, 이력의 저장과 차례는 connect 가 한다.
 */
@RestController
class SourceCollectionRunsController {

	static final String PATH = "/api/v1/source-collection-runs";

	static final String SCHEDULES_PATH = "/api/v1/source-schedules";

	private final Sources sources;

	private final CollectionRuns history;

	private final SourceCollectionRuns runs;

	private final Clock clock;

	SourceCollectionRunsController(Sources sources, CollectionRuns history, SourceCollectionRuns runs, Clock clock) {
		this.sources = sources;
		this.history = history;
		this.runs = runs;
		this.clock = clock;
	}

	/** 규격의 SourceCollectionRun. */
	record Run(String sourceId, int seq, String trigger, String startedAt, String outcome, String mode, Integer rowCount,
			Integer incrementCount, Integer changeCount, Integer deferredCount, String editionId, String reasonCode, String actor) {

		static Run of(CollectionRun run) {
			return new Run(run.sourceId(), run.seq(), run.trigger().name(), run.startedAt().toString(), run.outcome().name(),
					run.mode() == null ? null : run.mode().name(), run.rowCount(), run.incrementCount(), run.changeCount(),
					run.deferredCount(), run.editionId(), run.reasonCode(), run.actor());
		}
	}

	/** 규격의 SourceCollectionRunList. 순서는 connect 가 준 그대로다 (새것부터). */
	record RunList(String sourceId, int total, int offset, int limit, List<Run> runs) {
	}

	@GetMapping(PATH)
	@Audited(action = "listSourceCollectionRuns", params = "sourceId")
	RunList list(@RequestParam(required = false) String sourceId, @RequestParam(required = false) String offset,
			@RequestParam(required = false) String limit) {
		if (sourceId == null || sourceId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_SOURCE_ID", "sourceId",
					"소스의 식별자가 없습니다. sourceId 에 목록에서 본 그 소스의 식별자를 넣어 다시 보내세요.");
		}
		Source source = this.sources.find(sourceId).orElseThrow(SourceCollectionRunsController::notFound);
		PageRequest page = PageRequest.of(offset, limit);
		CollectionRunPage found = this.history.list(source.id(), page.offset(), page.limit());
		return new RunList(source.id(), found.total(), page.offset(), page.limit(), found.runs().stream().map(Run::of).toList());
	}

	@PostMapping(PATH)
	@Audited(action = "runSourceCollection")
	Run run(@RequestBody Map<String, Object> body, Authentication authentication) {
		for (String field : new TreeSet<>(body.keySet())) {
			if (!field.equals("sourceId")) {
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_COLLECTION", null,
						"받지 않는 항목이 있습니다. sourceId (소스의 식별자)만 넣어 다시 보내세요. 적용일은 받지 않습니다: 수집이 돈 날입니다."
								+ " 적용일을 정해 읽어 오려면 source-collections 를 쓰세요.");
			}
		}
		if (!(body.get("sourceId") instanceof String sourceId) || sourceId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_SOURCE_ID", "sourceId",
					"소스의 식별자가 없습니다. sourceId 에 목록에서 본 그 소스의 식별자를 넣어 다시 보내세요.");
		}
		// 없는 소스를 찾는 요청도 무엇을 찾았는지 남긴다. 식별자의 꼴 (수)일 때만 적는다.
		if (sourceId.matches("[1-9][0-9]{0,17}")) {
			AuditTrail.target("sourceId", sourceId);
		}
		Source source = this.sources.find(sourceId).orElseThrow(SourceCollectionRunsController::notFound);
		if (!source.enabled()) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "SOURCE_DISABLED", "sourceId",
					"쓰지 않는 소스입니다. 수집하려면 시스템 권한이 있는 사람이 소스 화면에서 다시 씀으로 바꿔야 합니다.");
		}
		// 판 올리기가 남기는 세부 (outcome, editionId)는 이 요청의 것으로 두지 않는다: 수집의 결과를 한 번에 적는다.
		CollectionRun run = AuditTrail
			.keeping(() -> this.runs.run(source, CollectionRun.Trigger.MANUAL, authentication.getName(), this.clock.instant()));
		for (String[] pair : SourceCollectionRuns.details(run)) {
			AuditTrail.detail(pair[0], pair[1]);
		}
		return Run.of(run);
	}

	/**
	 * 소스에 예약을 적거나 지운다 (규격의 scheduleSource). **판 올리기 권한의 일이다**: 예약은 그 소스에서 읽어 온 것을 사람의
	 * 요청 없이 판으로 넣게 하는 것이다. 소스를 등록하고 고치는 것 (시스템 권한)과 나눈다 (D2 AD-499).
	 */
	@PostMapping(SCHEDULES_PATH)
	@Audited(action = "scheduleSource")
	SourcesController.SourceView schedule(@RequestBody Map<String, Object> body, Authentication authentication) {
		for (String field : new TreeSet<>(body.keySet())) {
			if (!field.equals("sourceId") && !field.equals("scheduleMinutes") && !field.equals("version")) {
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_SCHEDULE", null,
						"받지 않는 항목이 있습니다. sourceId (소스의 식별자), version (본 소스의 버전), scheduleMinutes (몇 분마다)만 넣어"
								+ " 다시 보내세요.");
			}
		}
		if (!(body.get("sourceId") instanceof String sourceId) || sourceId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_SOURCE_ID", "sourceId",
					"소스의 식별자가 없습니다. sourceId 에 목록에서 본 그 소스의 식별자를 넣어 다시 보내세요.");
		}
		if (sourceId.matches("[1-9][0-9]{0,17}")) {
			AuditTrail.target("sourceId", sourceId);
		}
		// 본 소스의 버전 (D2 AD-503): 본 뒤에 소스가 달라졌으면 예약하지 않는다. 고칠 때의 것과 같은 코드다.
		if (!(body.get("version") instanceof Integer version)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_VERSION", "version",
					"소스의 버전이 없거나 틀렸습니다. version 에 목록에서 본 그 소스의 버전을 넣어 다시 보내세요.");
		}
		// 없거나 null 이면 예약을 지운다. 수여야 한다: 글자, 소수, 참·거짓을 수로 바꿔 받지 않는다. 범위는 connect 가 본다.
		Object given = body.get("scheduleMinutes");
		if (given != null && !(given instanceof Integer)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_SOURCE", "scheduleMinutes",
					"예약의 간격(scheduleMinutes)이 틀렸습니다. 몇 분마다 수집할지를 1 에서 " + Source.SCHEDULE_MINUTES_MAX
							+ " 사이의 수로 따옴표 없이 넣거나, 예약을 지우려면 빼고 다시 보내세요.");
		}
		Integer minutes = (Integer) given;
		AuditTrail.detail("scheduleMinutes", minutes == null ? "" : minutes.toString());
		try {
			return SourcesController.view(this.sources.schedule(sourceId, minutes, authentication.getName(), version));
		}
		catch (com.altumlab.tabnit.connect.SourceRejectedException e) {
			throw SourcesController.problem(e);
		}
	}

	private static ApiProblemException notFound() {
		return new ApiProblemException(HttpStatus.NOT_FOUND, "SOURCE_NOT_FOUND", "sourceId",
				"그런 소스가 없습니다. 소스의 목록을 다시 읽어 확인하세요.");
	}
}
