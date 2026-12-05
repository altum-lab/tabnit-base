package com.altumlab.tabnit.api;

import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.link.ChangeEvent;
import com.altumlab.tabnit.link.ChangeEventStatus;
import com.altumlab.tabnit.link.ChangeFailureDetail;
import com.altumlab.tabnit.link.EditionComparison;
import com.altumlab.tabnit.link.EditionComparisons;
import com.altumlab.tabnit.link.EditionPage;
import com.altumlab.tabnit.link.ItemChange;
import java.util.ArrayList;
import java.util.TreeSet;
import com.altumlab.tabnit.rules.ActionRecords;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.web.bind.annotation.GetMapping;
import java.util.Map;
import com.altumlab.tabnit.link.Edition;
import com.altumlab.tabnit.link.EditionRecords;
import com.altumlab.tabnit.link.IngestOutcome;
import com.altumlab.tabnit.link.IngestResult;
import com.altumlab.tabnit.pack.PackDefinitions;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 판을 올리는 API. 규격은 docs/api/openapi.yaml 의 submitEdition, 규칙은 D7 5절이다.
 *
 * <p>받고, 확인하고, 넘기고, 돌려준다. 투입과 변동의 처리는 {@link EditionProcessing} 이 순서를 잡아 각 모듈에 맡긴다.
 * 판의 투입은 반드시 그 서비스로 한다 (D2 AD-235).
 */
@RestController
class EditionsController {

	/** `2026-03-01` 모양만 받는다. 없는 날짜(2월 30일)는 받지 않는다. */
	private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuu-MM-dd")
		.withResolverStyle(ResolverStyle.STRICT);

	private static final String FILE_TOO_LARGE = "FILE_TOO_LARGE";

	private final EditionProcessing processing;

	private final EditionRecords editions;

	private final PackDefinitions packs;

	private final EntityViews entityViews;

	private final ActionRecords actions;

	private final EditionComparisons comparisons;

	private final com.altumlab.tabnit.link.QuarantinedRows quarantined;

	private final ChangeNotices changeNotices;

	EditionsController(EditionProcessing processing, EditionRecords editions, PackDefinitions packs,
			EntityViews entityViews, ActionRecords actions, EditionComparisons comparisons,
			com.altumlab.tabnit.link.QuarantinedRows quarantined, ChangeNotices changeNotices) {
		this.changeNotices = changeNotices;
		this.quarantined = quarantined;
		this.comparisons = comparisons;
		this.entityViews = entityViews;
		this.actions = actions;
		this.processing = processing;
		this.editions = editions;
		this.packs = packs;
	}

	/** 규격의 EditionList. 순서는 link 가 준 그대로다. */
	record ListResponse(String packId, int total, int offset, int limit, List<ListItem> editions) {
	}

	/** 규격의 EditionListItem. 수는 link 가 저장된 것을 센 값이다. */
	record ListItem(String editionId, String inputSourceId, String inputSourceLabel, int editionNo, String kind,
			LocalDate effectiveDate, Instant receivedAt, String fileName, String contentHash, int itemCount, int changeCount,
			int noticeCount) {
	}

	/** 지난 판의 목록 (규격의 listEditions, D7 5절 "지난 판", D2 AD-383). 나누는 일과 순서는 link 가 정한다. */
	@GetMapping("/api/v1/editions")
	@Audited(action = "listEditions", params = "packId")
	ListResponse list(@RequestParam(required = false) String packId, @RequestParam(required = false) String offset,
			@RequestParam(required = false) String limit) {
		require(packId, "MISSING_PACK_ID", "packId", "Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		PageRequest page = PageRequest.of(offset, limit);
		// NUL 이 든 식별자의 Pack 은 있을 수 없다. 저장소에 묻지 않고 없는 것으로 답한다.
		Optional<PackDefinition> pack = packId.indexOf('\u0000') >= 0 ? Optional.empty() : this.packs.find(packId);
		if (pack.isEmpty()) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_NOT_FOUND", "packId",
					"Pack " + packId + " 이 적재되어 있지 않습니다. Pack 의 식별자를 확인하세요.");
		}
		InputSourceLabels labels = new InputSourceLabels(this.packs, packId, pack);
		EditionPage found = this.editions.packEditions(packId, page.offset(), page.limit());
		List<ListItem> items = found.editions()
			.stream()
			.map(entry -> new ListItem(entry.edition().id(), entry.edition().inputSourceId(),
					labels.label(packId, entry.edition().inputSourceId()), entry.edition().editionNo(),
					entry.edition().kind().name(), entry.edition().effectiveDate(), entry.edition().receivedAt(),
					entry.edition().fileName(), entry.edition().contentHash(),
					entry.itemCount(), entry.changeCount(), entry.noticeCount()))
			.toList();
		return new ListResponse(packId, found.total(), page.offset(), page.limit(), items);
	}

	/**
	 * 지난 판 하나의 결과 (규격의 getEdition, D7 5절 "지난 판", D2 AD-383). 저장된 것을 읽어 올린 직후의 답과 같은
	 * 모양으로 돌려준다. 다시 계산하지 않는다.
	 */
	@GetMapping("/api/v1/edition")
	@Audited(action = "getEdition", params = "editionId")
	EditionSubmissionResponse stored(@RequestParam(required = false) String editionId) {
		require(editionId, "MISSING_EDITION_ID", "editionId", "판의 식별자가 없습니다. editionId 에 판의 식별자를 넣어 다시 보내세요.");
		// NUL 이 든 식별자의 판은 있을 수 없다. 저장소에 묻지 않고 없는 것으로 답한다.
		Edition edition = (editionId.indexOf('\u0000') >= 0 ? Optional.<Edition>empty() : this.editions.findEdition(editionId))
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "EDITION_NOT_FOUND", "editionId",
					"그런 판이 없습니다. 판의 식별자를 확인하세요."));
		List<ChangeEvent> events = this.editions.changeEvents(edition.id());
		Map<String, EntityViews.Item> entities = this.entityViews.items(EditionSubmissionResponse.entityIdsOf(events),
				edition.effectiveDate());
		// 처리에 실패한 변동의 까닭과, 변동마다의 조치의 수. 찾는 데만 쓴다.
		Map<String, List<ChangeFailureDetail>> failures = new TreeMap<>();
		boolean anyFailed = events.stream().anyMatch(event -> event.status() == ChangeEventStatus.FAILED);
		if (anyFailed) {
			for (EditionProcessing.UnprocessedChange change : this.processing.unprocessed(edition.packId())) {
				failures.put(change.event().id(), change.failures());
			}
		}
		// 수는 rules 가 센다. 처리된 변동의 것을 한 번에 읽는다 (D2 AD-385). 철회된 변동도 센다: 처리됐다가 철회된
		// 변동에는 조치가 있다 (철회된 채로). 처리되지 않았다가 철회된 변동은 0 이다 (D2 AD-460).
		Map<String, Integer> actionCounts = this.actions.actionCounts(edition.packId(),
				events.stream()
					.filter(event -> event.status() == ChangeEventStatus.PROCESSED || event.status() == ChangeEventStatus.WITHDRAWN)
					.map(ChangeEvent::id)
					.toList());
		// 그 판에서 격리한 행. 지금의 상태 (판정했는가)는 격리된 행의 목록에서 본다.
		List<com.altumlab.tabnit.link.QuarantinedRow> held = this.quarantined.ofEdition(edition.id())
			.stream()
			// 그 판을 넣을 때의 모습으로 준다: 자동으로 처리한 행은 그 상태와 남긴 판정의 번호, 그 밖의 행은 기다림이다.
			.map(row -> row.ruleId() == null
					? new com.altumlab.tabnit.link.QuarantinedRow(row.rowNo(), row.itemKey(), row.score(), row.threshold(),
							row.failedAttributes())
					: new com.altumlab.tabnit.link.QuarantinedRow(row.rowNo(), row.itemKey(), row.score(), row.threshold(),
							row.failedAttributes(), row.status(), row.ruleId()))
			.toList();
		return EditionSubmissionResponse.stored(edition, this.editions.items(edition.id()).size(), events,
				this.editions.notices(edition.id()), held, this.packs.find(edition.packId()), entities, failures,
				actionCounts);
	}

	/** 규격의 EditionComparison. 순서는 link 가 준 그대로다 (항목의 키의 글자 코드 순). */
	record ComparisonResponse(String packId, ComparedEdition from, ComparedEdition to, List<ComparedChange> changes) {
	}

	/** 견준 판 하나. */
	record ComparedEdition(String editionId, String inputSourceId, String inputSourceLabel, int editionNo,
			LocalDate effectiveDate) {
	}

	/**
	 * 규격의 ComparedChange. 판 하나의 바뀐 항목(EditionChange)과 같은 항목이고, 변동 이벤트와 처리 결과가 없다:
	 * 견준 것은 저장되지 않는다.
	 *
	 * @param changedValues 그 행에서 바뀐 속성 값. 값을 남기기 전에 들어간 판과 견줬으면 null 이다 (D2 AD-367)
	 */
	record ComparedChange(String itemKey, String kind, String primaryEntityId, EntityViews.Item primaryEntity,
			List<String> targetEntityIds, List<EntityViews.Item> targetEntities, List<String> changedAttributes,
			List<String> changedRelationTypes, List<EditionSubmissionResponse.ChangedValue> changedValues) {
	}

	/**
	 * 같은 입력 자료의 두 판을 견준다 (규격의 compareEditions, D7 5절 "두 판의 비교", D2 AD-418). 읽기만 한다:
	 * 견준 것을 저장하지 않고 변동 이벤트, 영향 범위, 조치를 만들지 않는다. 견주는 일은 link 가 한다.
	 */
	@GetMapping("/api/v1/edition-comparison")
	@Audited(action = "compareEditions", params = { "fromEditionId", "toEditionId" })
	ComparisonResponse compare(@RequestParam(required = false) String fromEditionId,
			@RequestParam(required = false) String toEditionId) {
		require(fromEditionId, "MISSING_FROM_EDITION_ID", "fromEditionId",
				"앞의 판의 식별자가 없습니다. fromEditionId 에 판의 식별자를 넣어 다시 보내세요.");
		require(toEditionId, "MISSING_TO_EDITION_ID", "toEditionId",
				"뒤의 판의 식별자가 없습니다. toEditionId 에 판의 식별자를 넣어 다시 보내세요.");
		Edition from = comparedEdition(fromEditionId, "fromEditionId", "앞의 판");
		Edition to = comparedEdition(toEditionId, "toEditionId", "뒤의 판");
		if (!from.packId().equals(to.packId()) || !from.inputSourceId().equals(to.inputSourceId())) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "DIFFERENT_INPUT_SOURCES", "toEditionId",
					"두 판이 같은 입력 자료의 것이 아닙니다. 같은 Pack 의 같은 입력 자료의 두 판을 골라 다시 보내세요.");
		}
		if (com.altumlab.tabnit.link.EditionComparisons.registration(from.inputSourceId())) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "REGISTRATION_EDITIONS_NOT_COMPARED", "fromEditionId",
					"하나씩 등록한 것의 판은 서로 견주지 않습니다 (판마다 그 등록의 항목만 있습니다). 그 등록이 바꾼 것은 그 판의 결과"
							+ " (GET /api/v1/edition?editionId=…)로 보세요.");
		}
		EditionComparison compared = this.comparisons.compare(from.id(), to.id());
		// 개체는 유형, 키, 표시 이름과 함께 준다. 표시 이름은 뒤에 적은 판의 적용일의 값이다.
		TreeSet<String> ids = new TreeSet<>();
		for (ItemChange change : compared.changes()) {
			ids.add(change.primaryEntityId());
			ids.addAll(change.targetEntityIds());
			if (change.changedValues() != null) {
				change.changedValues().forEach(value -> ids.add(value.entityId()));
			}
		}
		Map<String, EntityViews.Item> entities = this.entityViews.items(ids, compared.to().effectiveDate());
		Optional<PackDefinition> pack = this.packs.find(from.packId());
		InputSourceLabels labels = this.entityViews.inputSourceLabels();
		List<ComparedChange> changes = new ArrayList<>();
		for (ItemChange change : compared.changes()) {
			changes.add(new ComparedChange(change.itemKey(), change.kind().name(), change.primaryEntityId(),
					EntityViews.require(entities, change.primaryEntityId(), "주 개체"), change.targetEntityIds(),
					change.targetEntityIds().stream().map(id -> EntityViews.require(entities, id, "변동 대상")).toList(),
					change.changedAttributes(), change.changedRelationTypes(),
					EditionSubmissionResponse.ChangedValue.of(change.changedValues(), pack, entities)));
		}
		return new ComparisonResponse(from.packId(), comparedEdition(compared.from(), labels),
				comparedEdition(compared.to(), labels), changes);
	}

	private Edition comparedEdition(String editionId, String field, String what) {
		// NUL 이 든 식별자의 판은 있을 수 없다. 저장소에 묻지 않고 없는 것으로 답한다.
		return (editionId.indexOf('\u0000') >= 0 ? Optional.<Edition>empty() : this.editions.findEdition(editionId))
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "EDITION_NOT_FOUND", field,
					what + "이 없습니다. 판의 식별자를 확인하세요."));
	}

	private static ComparedEdition comparedEdition(Edition edition, InputSourceLabels labels) {
		return new ComparedEdition(edition.id(), edition.inputSourceId(),
				labels.label(edition.packId(), edition.inputSourceId()), edition.editionNo(), edition.effectiveDate());
	}

	@PostMapping(path = "/api/v1/editions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@Audited(action = "submitEdition", params = { "packId", "inputSourceId", "effectiveDate" })
	EditionSubmissionResponse submit(@RequestParam(required = false) String packId,
			@RequestParam(required = false) String inputSourceId, @RequestParam(required = false) String effectiveDate,
			@RequestParam(required = false) String kind, @RequestParam(required = false) MultipartFile file) {
		LocalDate date = effectiveDate(packId, inputSourceId, effectiveDate);
		com.altumlab.tabnit.link.EditionKind editionKind = editionKind(kind);
		byte[] content = content(file);
		// 변경 묶음이면 그렇다고 감사 기록에 남긴다 (D2 AD-494). 전체 판의 감사 기록은 앞과 같다.
		if (editionKind == com.altumlab.tabnit.link.EditionKind.PARTIAL) {
			AuditTrail.detail("kind", editionKind.name());
		}
		return submitted(packId, inputSourceId, fileName(file), content, date, editionKind);
	}

	/**
	 * 내용 하나를 새 판으로 투입하고 답을 만든다. 파일로 올린 것과 소스에서 읽어 온 것 (카드 C-24)이 같은 길을 지난다:
	 * 그래서 결과가 같다. 감사 기록에 받아들였는지와 어느 판이 됐는지를 남긴다. 소스에서 읽어 온 것은 전체 판이다.
	 */
	EditionSubmissionResponse submitted(String packId, String inputSourceId, String fileName, byte[] content, LocalDate date) {
		return submitted(packId, inputSourceId, fileName, content, date, com.altumlab.tabnit.link.EditionKind.FULL);
	}

	/** 위와 같고, 판의 종류 (전체 판, 변경 묶음)를 받는다 (카드 C-19). 변동 피드 (카드 C-21)도 이 길을 지난다. */
	EditionSubmissionResponse submitted(String packId, String inputSourceId, String fileName, byte[] content,
			LocalDate date, com.altumlab.tabnit.link.EditionKind editionKind) {
		EditionProcessingResult result = this.processing.submit(packId, inputSourceId, fileName, content, date,
				editionKind);
		IngestResult ingest = result.ingest();
		// 받아들였는지와 어느 판이 됐는지를 감사 기록에 남긴다. 파일의 이름과 내용은 남기지 않는다.
		AuditTrail.detail("outcome", ingest.outcome().name());
		AuditTrail.detail("editionId", ingest.editionId());
		if (ingest.outcome() == IngestOutcome.REJECTED) {
			if (FILE_TOO_LARGE.equals(ingest.reasonCode())) {
				throw new EditionRejectedException(ingest.reasonCode(), ingest.reasonDetail(), true, tooLarge());
			}
			throw new EditionRejectedException(ingest.reasonCode(), ingest.reasonDetail(), false,
					EditionRejections.message(ingest.reasonCode(), ingest.reasonDetail()));
		}
		Edition edition = this.editions.findEdition(ingest.editionId())
			.orElseThrow(() -> new IllegalStateException("투입한 판 " + ingest.editionId() + " 을 읽지 못했습니다."));
		if (ingest.outcome() == IngestOutcome.ACCEPTED) {
			// 새 판에서 변동이 나왔으면 규칙 관리자와 데이터 관리자에게 알린다: 판마다 하나다 (카드 E-35, D2 AD-560).
			// 넣은 사람은 이 요청의 로그인이다. 예약 수집처럼 로그인이 없이 들어온 판이면 없다.
			org.springframework.security.core.Authentication who = org.springframework.security.core.context.SecurityContextHolder
				.getContext().getAuthentication();
			this.changeNotices.detected(edition, result.editionChanges(), who == null ? null : who.getName());
		}
		// 바뀐 값에 붙일 속성의 이름표는 Pack 의 정의에서 읽는다 (D2 AD-367).
		// 개체는 유형, 키, 표시 이름과 함께 준다. 표시 이름은 그 판의 적용일의 값이다 (D2 AD-349, AD-381).
		Map<String, EntityViews.Item> entities = this.entityViews
			.items(EditionSubmissionResponse.entityIdsOf(result.editionChanges()), edition.effectiveDate());
		return EditionSubmissionResponse.of(result, edition, result.editionChanges(), this.packs.find(packId), entities);
	}

	/** 요청의 판의 종류. 없으면 전체 판이다. 모르는 값은 짐작하지 않고 거부한다 (큰 글자와 작은 글자를 가린다). */
	private static com.altumlab.tabnit.link.EditionKind editionKind(String kind) {
		if (kind == null) {
			return com.altumlab.tabnit.link.EditionKind.FULL;
		}
		for (com.altumlab.tabnit.link.EditionKind known : com.altumlab.tabnit.link.EditionKind.values()) {
			if (known.name().equals(kind)) {
				return known;
			}
		}
		throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_EDITION", "kind",
				"판의 종류(kind)가 틀렸습니다. 입력 자료의 모든 행을 담은 전체 판이면 FULL (또는 kind 없이), 바뀐 행만 담은 변경 묶음이면"
						+ " PARTIAL 을 넣어 다시 보내세요.");
	}

	/**
	 * 파일을 올리지 않고 매핑에 돌려 본다 (카드 C-17, D7, D2 AD-440). 지금 올리면 어떻게 되는가를 답한다:
	 * 받아들일 항목의 수, 행마다의 알림, 앞 판과 견줘 바뀐 항목의 수, 거부한다면 그 까닭. 아무것도 저장하지 않는다.
	 * 거부될 파일도 200 으로 답한다: 돌려 보는 일은 됐다.
	 */
	@PostMapping(path = "/api/v1/mapping-tests", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@Audited(action = "testMapping", params = { "packId", "inputSourceId", "effectiveDate" })
	MappingTestResponse test(@RequestParam(required = false) String packId,
			@RequestParam(required = false) String inputSourceId, @RequestParam(required = false) String effectiveDate,
			@RequestParam(required = false) MultipartFile file) {
		LocalDate date = effectiveDate(packId, inputSourceId, effectiveDate);
		byte[] content = content(file);
		com.altumlab.tabnit.link.IngestPreview preview = this.processing.preview(packId, inputSourceId, content, date);
		String outcome = preview.outcome() == IngestOutcome.ACCEPTED ? MappingTestResponse.WOULD_ACCEPT
				: preview.outcome().name();
		// 어떻게 되는지를 감사 기록에 남긴다. 파일의 이름과 내용은 남기지 않는다.
		AuditTrail.detail("outcome", outcome);
		String message = null;
		if (preview.outcome() == IngestOutcome.REJECTED) {
			// 판을 올렸을 때의 문구와 같다.
			message = FILE_TOO_LARGE.equals(preview.reasonCode()) ? tooLarge()
					: EditionRejections.message(preview.reasonCode(), preview.reasonDetail());
		}
		return MappingTestResponse.of(packId, inputSourceId, date, preview, message, this.packs.find(packId));
	}

	/** 올리기와 돌려 보기가 함께 받는 값을 본다. 적용일을 돌려준다. */
	static LocalDate effectiveDate(String packId, String inputSourceId, String effectiveDate) {
		require(packId, "MISSING_PACK_ID", "packId", "Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		require(inputSourceId, "MISSING_INPUT_SOURCE_ID", "inputSourceId",
				"입력 자료의 식별자가 없습니다. inputSourceId 에 입력 자료의 식별자를 넣어 다시 보내세요.");
		return effectiveDate(effectiveDate);
	}

	/** 적용일을 읽는다. 없거나 꼴이 틀리면 거부한다. 판을 올리는 길이 모두 같은 규칙을 쓴다. */
	static LocalDate effectiveDate(String effectiveDate) {
		require(effectiveDate, "MISSING_EFFECTIVE_DATE", "effectiveDate",
				"적용일이 없습니다. effectiveDate 에 2026-03-01 과 같이 적어 다시 보내세요.");
		LocalDate date;
		try {
			date = LocalDate.parse(effectiveDate, DATE);
		}
		catch (DateTimeParseException e) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_EFFECTIVE_DATE", "effectiveDate",
					"적용일의 형식이 틀렸습니다. 2026-03-01 과 같이 적어 다시 보내세요.");
		}
		return date;
	}

	/** 올린 파일의 바이트. 파일이 없으면 거부한다. */
	static byte[] content(MultipartFile file) {
		if (file == null) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_FILE", "file",
					"파일이 없습니다. file 에 올릴 파일을 넣어 다시 보내세요.");
		}
		byte[] content;
		try {
			content = file.getBytes();
		}
		catch (IOException e) {
			throw new IllegalStateException("올린 파일을 읽지 못했습니다.", e);
		}
		return content;
	}

	private String tooLarge() {
		return "파일이 너무 큽니다. 받는 크기의 한도는 " + this.processing.maxFileBytes()
				+ " 바이트입니다. 파일을 나누거나 줄여 다시 올리세요.";
	}

	private static void require(String value, String code, String field, String detail) {
		if (value == null || value.isBlank()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, code, field, detail);
		}
	}

	/** 올린 파일의 이름. 브라우저에 따라 폴더까지 붙여 보내므로 마지막 부분만 남긴다. 없으면 null. */
	static String fileName(MultipartFile file) {
		String name = file.getOriginalFilename();
		if (name == null) {
			return null;
		}
		name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
		return name.isEmpty() ? null : name;
	}
}
