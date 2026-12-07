package com.altumlab.tabnit.api;

import com.altumlab.tabnit.link.IngestOutcome;
import com.altumlab.tabnit.link.QuarantineDecisionRejectedException;
import com.altumlab.tabnit.link.QuarantineStatus;
import com.altumlab.tabnit.link.QuarantinedRowRecord;
import com.altumlab.tabnit.link.QuarantinedRows;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackDefinitions;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 격리된 행의 목록과 판정 (규격의 listQuarantinedRows, decideQuarantinedRow. D7 5절 "품질 게이트와 격리", D2 AD-471, AD-496).
 *
 * <p>행을 격리하는 것 (점수, 기준)과 승인한 행을 넣는 것은 link 가 한다. 여기서는 받고, 확인하고, 넘기고, 돌려준다.
 * 판정은 판 올리기 권한이 있는 사람만 한다 (보안 구성이 막는다): 승인은 행을 넣는 일이다.
 */
@RestController
class QuarantinedRowsController {

	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(QuarantinedRowsController.class);

	static final String PATH = "/api/v1/quarantined-rows";

	static final String DECISIONS_PATH = "/api/v1/quarantine-decisions";

	private static final List<String> DECISIONS = List.of("APPROVE", "REJECT");

	private final QuarantinedRows rows;

	private final PackDefinitions packs;

	private final EditionProcessing processing;

	private final com.altumlab.tabnit.link.EditionRecords editions;

	private final ChangeNotices changeNotices;

	QuarantinedRowsController(QuarantinedRows rows, PackDefinitions packs, EditionProcessing processing,
			com.altumlab.tabnit.link.EditionRecords editions, ChangeNotices changeNotices) {
		this.editions = editions;
		this.changeNotices = changeNotices;
		this.rows = rows;
		this.packs = packs;
		this.processing = processing;
	}

	/** 규격의 QuarantinedRow 의 칸 하나. */
	record Cell(String column, String value, boolean masked) {
	}

	/** 규격의 QuarantinedRow. */
	record Row(String id, String packId, String inputSourceId, String inputSourceLabel, String editionId, int editionNo,
			LocalDate effectiveDate, int rowNo, String itemKey, BigDecimal score, BigDecimal threshold,
			List<QuarantinedRowSummary.FailedAttribute> failedAttributes, List<Cell> cells, String status, String decidedBy,
			Instant decidedAt, String note, String releasedEditionId, String closedByEditionId, Long ruleId,
			List<String> allowedDecisions) {
	}

	/** 규격의 QuarantinedRowList. 순서는 link 가 준 그대로다. */
	record ListResponse(String packId, String status, int total, int offset, int limit, List<Row> rows) {
	}

	/** 규격의 QuarantineDecisionResult 의 released. */
	record Released(String outcome, String editionId, List<String> changeEventIds, boolean processingNotStarted) {
	}

	/** 규격의 QuarantineDecisionResult. */
	record DecisionResponse(Row row, Released released, QuarantineRulesController.Rule rule) {
	}

	@GetMapping(PATH)
	@Audited(action = "listQuarantinedRows", params = { "packId", "status" })
	ListResponse list(@RequestParam(required = false) String packId, @RequestParam(required = false) String status,
			@RequestParam(required = false) String offset, @RequestParam(required = false) String limit) {
		if (packId == null || packId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		QuarantineStatus only = null;
		if (status != null) {
			only = java.util.Arrays.stream(QuarantineStatus.values())
				.filter(value -> value.name().equals(status))
				.findFirst()
				.orElseThrow(() -> new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "status",
						"상태(status)의 값이 틀렸습니다. PENDING, APPROVED, REJECTED, SUPERSEDED, AUTO_APPROVED, AUTO_REJECTED 가운데 하나를 넣거나 빼고 다시"
								+ " 보내세요."));
		}
		PageRequest page = PageRequest.of(offset, limit);
		// NUL 이 든 식별자의 Pack 은 있을 수 없다. 저장소에 묻지 않고 없는 것으로 답한다.
		Optional<PackDefinition> pack = packId.indexOf('\u0000') >= 0 ? Optional.empty() : this.packs.find(packId);
		if (pack.isEmpty()) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_NOT_FOUND", "packId",
					"그런 Pack 이 없습니다. Pack 의 식별자를 확인하세요.");
		}
		Map<String, String> labels = QuarantinedRowSummary.labels(pack);
		InputSourceLabels sources = new InputSourceLabels(this.packs, packId, pack);
		List<Row> shown = this.rows.list(packId, only, page.offset(), page.limit())
			.stream()
			.map(row -> row(row, labels, sources, Masking.hidesText(pack)))
			.toList();
		return new ListResponse(packId, only == null ? null : only.name(), this.rows.count(packId, only), page.offset(),
				page.limit(), shown);
	}

	@PostMapping(DECISIONS_PATH)
	@Audited(action = "decideQuarantinedRow")
	DecisionResponse decide(@RequestBody Map<String, Object> body, Authentication authentication) {
		if (authentication == null) {
			throw new IllegalStateException("로그인한 사람 없이 격리된 행을 판정하는 요청이 들어왔습니다");
		}
		if (!(body.get("quarantinedRowId") instanceof String id) || id.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_QUARANTINED_ROW_ID", "quarantinedRowId",
					"격리된 행의 id 가 없습니다. quarantinedRowId 에 서버가 준 id 를 넣어 다시 보내세요.");
		}
		// 감사 기록에는 규칙을 지난 값만 적는다: 저장할 수 없는 글자가 든 식별자의 행은 있을 수 없다.
		if (!storable(id) || id.codePointCount(0, id.length()) > 1000) {
			throw notFound();
		}
		AuditTrail.target("quarantinedRowId", id);
		if (!(body.get("decision") instanceof String decision) || !DECISIONS.contains(decision)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DECISION", "decision",
					"판정(decision)이 없거나 틀렸습니다. APPROVE (승인해 넣는다) 또는 REJECT (반려한다)를 넣어 다시 보내세요.");
		}
		AuditTrail.detail("decision", decision);
		// 사유는 감사 기록에 남기지 않는다. 격리된 행에 남는다.
		Object given = body.get("note");
		if (given != null && !(given instanceof String)) {
			throw invalidNote();
		}
		String note = given == null || ((String) given).isBlank() ? null : (String) given;
		if (note != null && (note.codePointCount(0, note.length()) > 1000 || !storable(note))) {
			throw invalidNote();
		}
		// 다음에도 이렇게 (카드 C-29): 참·거짓이다. 없으면 남기지 않는다.
		Object asked = body.get("remember");
		if (asked != null && !(asked instanceof Boolean)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_REMEMBER", "remember",
					"다음에도 이 판정을 쓸지(remember)는 true 또는 false 여야 합니다. 값을 고치거나 그 항목을 빼고 다시 보내세요.");
		}
		boolean remember = Boolean.TRUE.equals(asked);
		// 남길 때만 감사 기록에 적는다: 남기지 않는 판정의 기록은 앞과 같다.
		if (remember) {
			AuditTrail.detail("remember", "true");
		}
		QuarantinedRowRecord before = this.rows.find(id).orElseThrow(QuarantinedRowsController::notFound);
		AuditTrail.target("packId", before.packId());
		EditionProcessing.QuarantineOutcome outcome;
		try {
			outcome = this.processing.decideQuarantined(before.packId(), id, "APPROVE".equals(decision),
					authentication.getName(), note, remember);
		}
		catch (QuarantineDecisionRejectedException e) {
			throw switch (e.code()) {
				case "NOT_FOUND" -> notFound();
				// 이미 판정했거나 새 판이 들어와 닫혔다. 아무것도 바뀌지 않았다.
				case "ALREADY_DECIDED" -> new ApiProblemException(HttpStatus.CONFLICT, "QUARANTINE_ALREADY_DECIDED",
						"quarantinedRowId", "이미 판정했거나, 그 입력 자료의 뒤의 투입이 다시 판단해 닫힌 행입니다 (지금의 상태: " + e.detail()
								+ "). 목록을 새로 고쳐 지금의 상태를 확인하세요.");
				// 승인한 행을 넣지 못했다. 문구는 link 가 쓴 사용자 문구다: 무엇을 하면 되는지가 있다.
				default -> new ApiProblemException(HttpStatus.CONFLICT, "QUARANTINE_RELEASE_REJECTED", "quarantinedRowId",
						e.getMessage());
			};
		}
		Optional<PackDefinition> pack = this.packs.find(before.packId());
		Row row = row(outcome.decision().row(), QuarantinedRowSummary.labels(pack),
				new InputSourceLabels(this.packs, before.packId(), pack), Masking.hidesText(pack));
		AuditTrail.detail("status", row.status());
		InputSourceLabels sourceLabels = new InputSourceLabels(this.packs, before.packId(), pack);
		QuarantineRulesController.Rule rule = outcome.decision().rule() == null ? null
				: QuarantineRulesController.Rule.of(outcome.decision().rule(), sourceLabels);
		if (rule != null) {
			AuditTrail.detail("ruleId", String.valueOf(rule.id()));
		}
		if (outcome.result() == null) {
			return new DecisionResponse(row, null, rule);
		}
		boolean accepted = outcome.result().ingest().outcome() == IngestOutcome.ACCEPTED;
		AuditTrail.detail("outcome", outcome.result().ingest().outcome().name());
		if (accepted) {
			AuditTrail.detail("editionId", outcome.result().ingest().editionId());
			// 승인해 넣은 행도 판이다: 변동이 나왔으면 판 올리기와 같게 알린다 (카드 E-35, D2 AD-560).
			this.editions.findEdition(outcome.result().ingest().editionId())
				.ifPresentOrElse(edition -> this.changeNotices.detected(edition, outcome.result().editionChanges(),
						authentication.getName()),
						() -> log.error("승인해 넣은 판 {} 을 읽지 못해 변동을 알리지 못했습니다. 판과 변동의 처리는 저장되어 있습니다.",
								outcome.result().ingest().editionId()));
		}
		return new DecisionResponse(row,
				new Released(outcome.result().ingest().outcome().name(), accepted ? outcome.result().ingest().editionId() : null,
						outcome.result().editionChanges().stream().map(event -> event.id()).toList(),
						outcome.result().processingNotStarted()),
				rule);
	}

	/**
	 * @param hide 칸의 값을 가리는가 (D2 AD-577). 칸은 원본의 행 그대로라 어느 칸이 어느 속성의 값인지 여기서 가르지 않는다:
	 *        그 Pack 에 가릴 속성이 있고 가린 값 보기 권한이 없으면 모든 칸의 값을 가린다. 열의 이름과 점수, 어긴 속성은 준다
	 */
	private static Row row(QuarantinedRowRecord row, Map<String, String> labels, InputSourceLabels sources, boolean hide) {
		if (hide) {
			Masking.noteMasked();
		}
		return new Row(row.id(), row.packId(), row.inputSourceId(), sources.label(row.packId(), row.inputSourceId()),
				row.editionId(), row.editionNo(), row.effectiveDate(), row.rowNo(), row.itemKey(), row.score(), row.threshold(),
				QuarantinedRowSummary.failed(row.failedAttributes(), labels),
				row.cells().stream().map(cell -> new Cell(cell.column(), hide ? null : cell.value(), hide)).toList(), row.status().name(),
				row.decidedBy(), row.decidedAt(), row.note(), row.releasedEditionId(), row.closedByEditionId(), row.ruleId(),
				row.status() == QuarantineStatus.PENDING ? DECISIONS : List.of());
	}

	private static ApiProblemException notFound() {
		return new ApiProblemException(HttpStatus.NOT_FOUND, "QUARANTINED_ROW_NOT_FOUND", "quarantinedRowId",
				"그런 격리된 행이 없습니다. 목록을 새로 고쳐 id 를 확인하세요.");
	}

	private static ApiProblemException invalidNote() {
		return new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_NOTE", "note",
				"사유가 글자가 아니거나, 너무 길거나 (1,000자까지), 쓸 수 없는 글자가 있습니다. 고쳐 다시 보내세요.");
	}

	/** 저장할 수 있는 글자인가: NUL 과 짝이 맞지 않는 글자 조각이 없다. */
	private static boolean storable(String text) {
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\u0000') {
				return false;
			}
			if (Character.isHighSurrogate(c)) {
				if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))) {
					return false;
				}
				i++;
			}
			else if (Character.isLowSurrogate(c)) {
				return false;
			}
		}
		return true;
	}
}
