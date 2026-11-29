package com.altumlab.tabnit.api;

import com.altumlab.tabnit.connect.CollectedTable;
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
 * 소스에서 읽어 와 판으로 넣는다 (규격의 collectSource. D7 "소스에서 읽어 오기", D2 AD-491, 카드 C-24).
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

	SourceCollectionsController(Sources sources, TableCollector collector, PackDefinitions packs, EditionsController editions) {
		this.sources = sources;
		this.collector = collector;
		this.packs = packs;
		this.editions = editions;
	}

	@PostMapping(PATH)
	@Audited(action = "collectSource")
	EditionSubmissionResponse collect(@RequestBody Map<String, Object> body) {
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
		LocalDate date = EditionsController.effectiveDate(body.get("effectiveDate") instanceof String given ? given : null);
		Source source = this.sources.find(sourceId)
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "SOURCE_NOT_FOUND", "sourceId",
					"그런 소스가 없습니다. 소스의 목록을 다시 읽어 확인하세요."));
		String packId = source.definition().packId();
		String inputSourceId = source.definition().inputSourceId();
		AuditTrail.target("sourceId", source.id());
		AuditTrail.target("effectiveDate", date.toString());
		if (!source.enabled()) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "SOURCE_DISABLED", "sourceId",
					"쓰지 않는 소스입니다. 읽어 오려면 시스템 권한이 있는 사람이 소스 화면에서 다시 씀으로 바꿔야 합니다.");
		}
		if (source.definition().kind() != SourceKind.DATABASE) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "SOURCE_KIND_NOT_COLLECTABLE", "sourceId",
					"이 소스는 데이터베이스의 소스가 아니라 읽어 올 수 없습니다. 지금은 데이터베이스의 소스에서만 읽어 옵니다.");
		}
		PackDefinition pack = this.packs.find(packId)
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_NOT_FOUND", "sourceId",
					"이 소스의 Pack " + packId + " 이 적재되어 있지 않습니다. Pack 을 적재한 뒤 다시 읽어 오세요."));
		MappingDefinition mapping = pack.mappings().stream().filter(one -> one.inputSourceId().equals(inputSourceId)).findFirst()
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "INPUT_SOURCE_NOT_FOUND", "sourceId",
					"이 소스의 입력 자료 " + inputSourceId + " 가 Pack " + packId + " 에 없습니다. Pack 을 다시 적재하면서 없어졌을 수 있습니다:"
							+ " 시스템 권한이 있는 사람이 소스의 입력 자료를 고쳐야 합니다."));
		// 읽어 온 표는 CSV 로 적어 넘긴다. 그 입력 자료의 매핑이 CSV 를 받아야 한다.
		if (mapping.fileFormat() != MappingFileFormat.CSV) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "SOURCE_FORMAT_MISMATCH", "sourceId",
					"입력 자료 " + inputSourceId + " 의 매핑이 CSV 를 받지 않아 소스에서 읽어 온 표를 넣을 수 없습니다. 소스에서 읽어 오는 입력"
							+ " 자료는 매핑의 파일의 종류가 CSV 여야 합니다.");
		}
		CollectedTable table;
		try {
			table = this.collector.collect(source.definition());
		}
		catch (CollectionRejectedException e) {
			// 밖의 데이터베이스에서 읽지 못했다. 판은 만들어지지 않았다. 까닭의 코드를 감사 기록에 남긴다.
			AuditTrail.detail("collection", e.code());
			throw new ApiProblemException(HttpStatus.UNPROCESSABLE_CONTENT, "COLLECTION_" + e.code(), null, e.getMessage());
		}
		AuditTrail.detail("rows", String.valueOf(table.rows().size()));
		// 판의 기록에 남는 이름. 파일이 아니라 소스에서 온 것임을 알 수 있게 소스의 이름을 적는다.
		return this.editions.submitted(packId, inputSourceId, source.definition().name() + ".csv", table.toCsv(), date);
	}
}
