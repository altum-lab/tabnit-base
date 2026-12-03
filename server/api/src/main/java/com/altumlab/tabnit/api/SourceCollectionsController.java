package com.altumlab.tabnit.api;

import com.altumlab.tabnit.connect.CollectionRejectedException;
import com.altumlab.tabnit.connect.Source;
import com.altumlab.tabnit.connect.SourceKind;
import com.altumlab.tabnit.connect.Sources;
import com.altumlab.tabnit.connect.TableCollector;
import com.altumlab.tabnit.pack.MappingDefinition;
import com.altumlab.tabnit.pack.MappingFileFormat;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackDefinitions;
import java.time.LocalDate;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 소스에서 읽어 와 판으로 넣는다 (규격의 collectSource. D7 "소스에서 읽어 오기", D2 AD-492, 카드 C-24).
 * 판을 올리는 일이라 판 올리기 권한이 지킨다 (보안 구성이 막는다).
 *
 * <p>받고, 확인하고, 넘기고, 돌려준다. 밖의 데이터베이스에 붙어 표를 읽는 일은 connect 가 하고, 읽은 것을 판으로 넣는 일은
 * 파일로 올린 것과 같은 길 ({@link EditionsController#submitted})이 한다: 읽어 온 표를 CSV 로 적은 것이 그 판의 원본이다.
 * 엔진 (link)은 그것이 소스에서 온 것인지 모른다. 여기서는 그 둘을 잇고, connect 가 모르는 것 (입력 자료의 매핑이 CSV 를
 * 받는가)만 확인한다.
 */
@RestController
class SourceCollectionsController {

	static final String PATH = "/api/v1/source-collections";

	private final Sources sources;

	private final TableCollector collector;

	private final PackDefinitions packs;

	private final EditionsController editions;

	/** 수집의 이력 (카드 C-26). 읽어 와 판이 된 것을 남기고, 그 표를 다음 수집이 견줄 표로 둔다. */
	private final SourceCollectionRuns runs;

	private final java.time.Clock clock;

	SourceCollectionsController(Sources sources, TableCollector collector, PackDefinitions packs, EditionsController editions,
			SourceCollectionRuns runs, java.time.Clock clock) {
		this.sources = sources;
		this.collector = collector;
		this.packs = packs;
		this.editions = editions;
		this.runs = runs;
		this.clock = clock;
	}

	@PostMapping(PATH)
	@Audited(action = "collectSource")
	EditionSubmissionResponse collect(@RequestBody Map<String, Object> body,
			org.springframework.security.core.Authentication authentication) {
		String actor = authentication.getName();
		for (String field : new TreeSet<>(body.keySet())) {
			if (!field.equals("sourceId") && !field.equals("effectiveDate")) {
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_COLLECTION", null,
						"받지 않는 항목이 있습니다. sourceId (소스의 식별자)와 effectiveDate (적용일)만 넣어 다시 보내세요.");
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
		LocalDate date = EditionsController.effectiveDate(body.get("effectiveDate") instanceof String given ? given : null);
		Source source = this.sources.find(sourceId)
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "SOURCE_NOT_FOUND", "sourceId",
					"그런 소스가 없습니다. 소스의 목록을 다시 읽어 확인하세요."));
		String packId = source.definition().packId();
		String inputSourceId = source.definition().inputSourceId();
		AuditTrail.target("effectiveDate", date.toString());
		if (!source.enabled()) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "SOURCE_DISABLED", "sourceId",
					"쓰지 않는 소스입니다. 읽어 오려면 시스템 권한이 있는 사람이 소스 화면에서 다시 씀으로 바꿔야 합니다.");
		}
		PackDefinition pack = this.packs.find(packId)
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_NOT_FOUND", "sourceId",
					"이 소스의 Pack " + packId + " 이 적재되어 있지 않습니다. Pack 을 적재한 뒤 다시 읽어 오세요."));
		MappingDefinition mapping = pack.mappings().stream().filter(one -> one.inputSourceId().equals(inputSourceId)).findFirst()
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "INPUT_SOURCE_NOT_FOUND", "sourceId",
					"이 소스의 입력 자료 " + inputSourceId + " 가 Pack " + packId + " 에 없습니다. Pack 을 다시 적재하면서 없어졌을 수 있습니다:"
							+ " 시스템 권한이 있는 사람이 소스의 입력 자료를 고쳐야 합니다."));
		// 데이터베이스의 소스는 읽은 표를 CSV 로 적어 넘기고, REST API 의 소스는 주소가 답한 JSON 을 그대로 넘긴다 (카드 C-25).
		// 그 입력 자료의 매핑이 그 종류를 받아야 한다.
		boolean database = source.definition().kind() == SourceKind.DATABASE;
		// 종류가 늘면 여기서 컴파일이 멈춘다: 새 종류가 말없이 다른 종류의 길로 가지 않는다.
		MappingFileFormat wanted = switch (source.definition().kind()) {
			case DATABASE -> MappingFileFormat.CSV;
			case REST_API -> MappingFileFormat.JSON;
		};
		if (mapping.fileFormat() != wanted) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "SOURCE_FORMAT_MISMATCH", "sourceId",
					"입력 자료 " + inputSourceId + " 의 매핑이 " + wanted + " 을 받지 않아 이 소스에서 읽어 온 것을 넣을 수 없습니다. 데이터베이스의"
							+ " 소스에서 읽어 오는 입력 자료는 매핑의 파일의 종류가 CSV, REST API 의 소스는 JSON 이어야 합니다.");
		}
		// 판의 기록에 남는 이름. 파일이 아니라 소스에서 온 것임을 알 수 있게 소스의 이름을 적는다.
		String fileName = source.definition().name() + (database ? ".csv" : ".json");
		try {
			// 읽은 것을 판으로 넣는 일까지를 읽어 오기의 자리를 쥔 채로 한다 (connect 가 동시에 도는 수를 묶는다): 읽은 것이
			// 메모리에 있는 동안에는 다른 읽어 오기가 그 수를 넘겨 들어오지 못한다.
			// 같은 소스의 수집은 한 번에 하나만 돈다 (카드 C-26): 예약 수집과 겹쳐 돌면 마지막으로 읽어 넣은 표가 어긋난다.
			java.util.Optional<EditionSubmissionResponse> done = this.runs.exclusively(source.id(), () -> {
				if (database) {
					return this.collector.collect(source.definition(), table -> {
						AuditTrail.detail("rows", String.valueOf(table.rows().size()));
						EditionSubmissionResponse answer = submit(source, packId, inputSourceId, fileName, table.toCsv(), date);
						this.runs.collected(source, table, mapping.itemKeyColumns(), answer, date, actor, this.clock.instant());
						return answer;
					});
				}
				// 주소가 답한 바이트를 고치지 않는다: 그것이 판의 원본이다. 행의 수는 link 가 읽어야 안다 (답에 있다).
				return this.collector.collectDocument(source.definition(), document -> {
					AuditTrail.detail("bytes", String.valueOf(document.length));
					EditionSubmissionResponse answer = submit(source, packId, inputSourceId, fileName, document, date);
					this.runs.collected(source, null, mapping.itemKeyColumns(), answer, date, actor, this.clock.instant());
					return answer;
				});
			});
			if (done.isEmpty()) {
				AuditTrail.detail("collection", "BUSY");
				throw new ApiProblemException(HttpStatus.CONFLICT, "COLLECTION_BUSY", null,
						"이 소스의 다른 수집 (예약한 수집이나 다른 사람의 읽어 오기)이 돌고 있습니다. 잠시 뒤에 다시 읽어 오세요.");
			}
			return done.get();
		}
		catch (CollectionRejectedException e) {
			// 밖의 시스템에서 읽지 못했다. 판은 만들어지지 않았다. 까닭의 코드를 감사 기록에 남긴다.
			AuditTrail.detail("collection", e.code());
			// 다른 읽어 오기가 돌고 있는 것은 이 소스의 문제가 아니다: 잠시 뒤에 다시 하면 된다.
			HttpStatus status = e.code().equals("BUSY") ? HttpStatus.CONFLICT : HttpStatus.UNPROCESSABLE_CONTENT;
			throw new ApiProblemException(status, "COLLECTION_" + e.code(), null, e.getMessage());
		}
	}

	private EditionSubmissionResponse submit(Source source, String packId, String inputSourceId, String fileName, byte[] content,
			LocalDate date) {
		try {
			return this.editions.submitted(packId, inputSourceId, fileName, content, date);
		}
		catch (EditionRejectedException e) {
			// 판 올리기의 문구는 파일을 올린 사람에게 하는 말이다 ("파일을 고쳐 다시 올리세요"). 읽어 온 사람이 고칠 것은 파일이
			// 아니라 소스의 표다: 그것을 앞에 알린다. 까닭의 코드와 값은 그대로다.
			throw new EditionRejectedException(e.reasonCode(), e.reasonDetail(), e.tooLarge(),
					"소스 " + source.definition().name() + " 에서 읽어 온 것을 판으로 받아들이지 않았습니다. 올린 파일이 아니라 그 소스의 표"
							+ " (또는 뷰)나 그 주소가 답하는 것을 고쳐야 합니다. 까닭: " + e.getMessage());
		}
	}
}
