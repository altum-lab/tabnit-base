package com.altumlab.tabnit.api;

import com.altumlab.tabnit.link.UnreadableRow;
import com.altumlab.tabnit.link.UnreadableRowRejectedException;
import com.altumlab.tabnit.link.UnreadableRows;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackDefinitions;
import java.time.Clock;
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
 * 읽지 못한 행의 목록과 확인 (카드 C-37, D7 5절 "읽지 못한 행", D2 AD-562). link 의 {@link UnreadableRows} 를 연다:
 * 무엇이 읽지 못한 행이고 지금 어떤 상태인지는 link 가 정한다. 여기서는 받고, 확인하고, 넘기고, 문구를 붙여 돌려준다.
 */
@RestController
class UnreadableRowsController {

	static final String PATH = "/api/v1/unreadable-rows";

	static final String ACKNOWLEDGEMENTS_PATH = "/api/v1/unreadable-row-acknowledgements";

	private final UnreadableRows rows;

	private final PackDefinitions packs;

	private final Clock clock;

	UnreadableRowsController(UnreadableRows rows, PackDefinitions packs, Clock clock) {
		this.rows = rows;
		this.packs = packs;
		this.clock = clock;
	}

	/** 규격의 UnreadableRow. 까닭의 문구는 판의 알림과 같은 것이다. */
	record Row(String id, String packId, String inputSourceId, String inputSourceLabel, String editionId, int editionNo,
			LocalDate effectiveDate, int rowNo, List<EditionSubmissionResponse.Notice> reasons, String status,
			String acknowledgedBy, Instant acknowledgedAt, String note, String closedByEditionId, boolean canAcknowledge) {
	}

	/** 규격의 UnreadableRowList. 순서는 link 가 준 그대로다. */
	record ListResponse(String packId, String status, int total, int offset, int limit, List<Row> rows) {
	}

	@GetMapping(PATH)
	@Audited(action = "listUnreadableRows", params = { "packId", "status" })
	ListResponse list(@RequestParam(required = false) String packId, @RequestParam(required = false) String status,
			@RequestParam(required = false) String offset, @RequestParam(required = false) String limit) {
		if (packId == null || packId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		UnreadableRow.Status only = null;
		if (status != null) {
			only = java.util.Arrays.stream(UnreadableRow.Status.values())
				.filter(value -> value.name().equals(status))
				.findFirst()
				.orElseThrow(() -> new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "status",
						"상태(status)의 값이 틀렸습니다. PENDING, ACKNOWLEDGED, SUPERSEDED 가운데 하나를 넣거나 빼고 다시 보내세요."));
		}
		PageRequest page = PageRequest.of(offset, limit);
		// NUL 이 든 식별자의 Pack 은 있을 수 없다. 저장소에 묻지 않고 없는 것으로 답한다.
		Optional<PackDefinition> pack = packId.indexOf('\u0000') >= 0 ? Optional.empty() : this.packs.find(packId);
		if (pack.isEmpty()) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_NOT_FOUND", "packId",
					"그런 Pack 이 없습니다. Pack 의 식별자를 확인하세요.");
		}
		InputSourceLabels sources = new InputSourceLabels(this.packs, packId, pack);
		List<Row> shown = this.rows.list(packId, only, page.offset(), page.limit()).stream().map(row -> row(row, sources, Masking.hidesText(pack))).toList();
		return new ListResponse(packId, only == null ? null : only.name(), this.rows.count(packId, only), page.offset(),
				page.limit(), shown);
	}

	@PostMapping(ACKNOWLEDGEMENTS_PATH)
	@Audited(action = "acknowledgeUnreadableRow")
	Row acknowledge(@RequestBody Map<String, Object> body, Authentication authentication) {
		if (authentication == null) {
			throw new IllegalStateException("로그인한 사람 없이 읽지 못한 행을 확인하는 요청이 들어왔습니다");
		}
		if (!(body.get("unreadableRowId") instanceof String id) || id.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_UNREADABLE_ROW_ID", "unreadableRowId",
					"읽지 못한 행의 id 가 없습니다. unreadableRowId 에 서버가 준 id 를 넣어 다시 보내세요.");
		}
		// 감사 기록에는 규칙을 지난 값만 적는다: 저장할 수 없는 글자가 든 식별자의 행은 있을 수 없다.
		if (!storable(id) || id.codePointCount(0, id.length()) > 1000) {
			throw notFound();
		}
		AuditTrail.target("unreadableRowId", id);
		// 사유는 감사 기록에 남기지 않는다. 그 행에 남는다.
		Object given = body.get("note");
		if (given != null && !(given instanceof String)) {
			throw invalidNote();
		}
		String note = given == null || ((String) given).isBlank() ? null : (String) given;
		if (note != null && (note.codePointCount(0, note.length()) > 1000 || !storable(note))) {
			throw invalidNote();
		}
		UnreadableRow done;
		try {
			done = this.rows.acknowledge(id, authentication.getName(), note, this.clock.instant());
		}
		catch (UnreadableRowRejectedException e) {
			throw switch (e.code()) {
				case "NOT_FOUND" -> notFound();
				// 이미 확인했거나 뒤의 전체 판이 들어와 닫혔다. 아무것도 바뀌지 않았다.
				default -> new ApiProblemException(HttpStatus.CONFLICT, "UNREADABLE_ROW_ALREADY_CLOSED", "unreadableRowId",
						"이미 확인했거나, 그 입력 자료에 뒤의 전체 판이 들어와 닫힌 행입니다 (지금의 상태: " + e.detail()
								+ "). 목록을 새로 고쳐 지금의 상태를 확인하세요.");
			};
		}
		AuditTrail.target("packId", done.packId());
		AuditTrail.detail("status", done.status().name());
		Optional<PackDefinition> donePack = this.packs.find(done.packId());
		return row(done, new InputSourceLabels(this.packs, done.packId(), donePack), Masking.hidesText(donePack));
	}

	private static Row row(UnreadableRow row, InputSourceLabels sources, boolean hide) {
		return new Row(row.id(), row.packId(), row.inputSourceId(), sources.label(row.packId(), row.inputSourceId()), row.editionId(),
				row.editionNo(), row.effectiveDate(), row.rowNo(),
				row.reasons().stream()
					.map(notice -> EditionSubmissionResponse.Notice.of(notice, hide))
					.toList(),
				row.status().name(), row.acknowledgedBy(), row.acknowledgedAt(), row.note(), row.closedByEditionId(),
				row.status() == UnreadableRow.Status.PENDING);
	}

	private static ApiProblemException notFound() {
		return new ApiProblemException(HttpStatus.NOT_FOUND, "UNREADABLE_ROW_NOT_FOUND", "unreadableRowId",
				"그런 읽지 못한 행이 없습니다. 목록을 새로 고쳐 id 를 확인하세요.");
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
