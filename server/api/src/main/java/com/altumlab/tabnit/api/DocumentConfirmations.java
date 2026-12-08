package com.altumlab.tabnit.api;

import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.core.EntityRef;
import com.altumlab.tabnit.document.Document;
import com.altumlab.tabnit.document.DocumentBinding;
import com.altumlab.tabnit.document.DocumentLinkProposal;
import com.altumlab.tabnit.document.DocumentRejectedException;
import com.altumlab.tabnit.document.DocumentRevision;
import com.altumlab.tabnit.document.Documents;
import com.altumlab.tabnit.link.Edition;
import com.altumlab.tabnit.link.EditionKind;
import com.altumlab.tabnit.link.EditionRecords;
import com.altumlab.tabnit.link.IngestOutcome;
import com.altumlab.tabnit.link.IngestResult;
import com.altumlab.tabnit.pack.MappingDefinition;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackDefinitions;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.http.HttpStatus;

/**
 * 문서의 개정을 확정해 판으로 넘긴다 (기능 6-5. D3 8-1절 "개정이 판이 되는 규칙", D2 AD-595, AD-599, 카드 M-06).
 *
 * <p>문서 모듈은 엔진을 모르고 엔진은 문서를 모른다. 그래서 여기서 잇는다: 그 개정의 확정된 연결을 표 (CSV)로 만들어,
 * Pack 이 선언에 적은 입력 자료의 <b>변경 묶음</b>으로 올린다 (그 문서의 것만 담는다). 판의 적용일은 개정의 유효 시작일이다.
 * 판 올리기가 받으면 개정을 확정으로 적는다. 거부하면 개정은 초안으로 남는다.
 */
final class DocumentConfirmations {

	private final DocumentIntegration integration;

	private final PackDefinitions packs;

	private final DocumentBindings bindings;

	private final EditionProcessing processing;

	private final EditionRecords editions;

	private final EntityQuery entities;

	private final Clock clock;

	/** 확정은 한 번에 하나씩 한다: 확인한 것 (초안인가, 열린 연결)과 넘기는 것 사이에 다른 확정이 끼어들지 않는다. */
	private final ReentrantLock oneAtATime = new ReentrantLock();

	DocumentConfirmations(DocumentIntegration integration, PackDefinitions packs, DocumentBindings bindings, EditionProcessing processing,
			EditionRecords editions, EntityQuery entities, Clock clock) {
		this.integration = integration;
		this.packs = packs;
		this.bindings = bindings;
		this.processing = processing;
		this.editions = editions;
		this.entities = entities;
		this.clock = clock;
	}

	/**
	 * 확정의 결과.
	 *
	 * @param editionId 넘긴 판. 바꾸는 것이 없어 판이 생기지 않았으면 그 입력 자료의 마지막 판이다
	 * @param editionCreated 이 확정이 판을 만들었는가
	 * @param changeCount 그 판에서 나온 변동의 수. 판이 생기지 않았으면 0
	 * @param skippedRows 판 올리기가 건너뛴 행의 알림의 수. 보통은 0 이다
	 */
	record Outcome(Document document, DocumentRevision revision, String editionId, boolean editionCreated, int changeCount,
			int skippedRows) {
	}

	/**
	 * @throws ApiProblemException 문서 통합이 꺼져 있을 때 (404), 그런 개정이 없을 때 (404), 초안이 아닐 때 (409), 확인을
	 *         기다리는 제안이 남았을 때 (409 DOCUMENT_LINKS_PENDING), 선언이 없거나 정의와 맞지 않을 때 (409)
	 * @throws EditionRejectedException 판 올리기가 거부했을 때 (적용일이 앞 판보다 앞일 때 따위). 개정은 초안으로 남는다
	 */
	Outcome confirm(String documentId, String revisionNo, String confirmedBy) {
		Documents documents = this.integration.required();
		this.oneAtATime.lock();
		try {
			DocumentRevision revision = documents.revision(documentId, revisionNo)
				.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "DOCUMENT_REVISION_NOT_FOUND", "revisionNo",
						"그런 개정이 없습니다. 문서의 식별자와 개정 번호를 확인하세요."));
			if (revision.status() != DocumentRevision.Status.DRAFT) {
				throw new ApiProblemException(HttpStatus.CONFLICT, "DOCUMENT_REVISION_NOT_DRAFT", "revisionNo", "개정 " + revisionNo
						+ " 은(는) 초안이 아닙니다 (지금: " + revision.status() + "). 초안인 개정만 확정합니다.");
			}
			Document document = documents.find(documentId, revision.validFrom()).orElseThrow().document();
			PackDefinition definition = this.packs.find(document.packId()).orElseThrow(() -> new ApiProblemException(HttpStatus.CONFLICT,
					"DOCUMENT_BINDING_MISSING", "documentId", "이 문서의 Pack " + document.packId() + " 이 적재되어 있지 않습니다. Pack 을"
							+ " 적재하세요."));
			DocumentBinding binding = this.bindings.required(definition, document.documentType());
			DocumentBindings.Layout layout = DocumentBindings.layout(binding, definition);
			// 확인을 기다리는 제안이 남아 있으면 확정하지 않는다 (대표가 정했다): 확정한 개정은 고치지 못한다.
			int pending = documents.links(documentId, revisionNo, DocumentLinkProposal.Status.PROPOSED).size();
			if (pending > 0) {
				throw new ApiProblemException(HttpStatus.CONFLICT, "DOCUMENT_LINKS_PENDING", "revisionNo", "확인을 기다리는 연결의 제안이 "
						+ pending + "건 남아 있습니다. 연결의 목록에서 확인하거나 물리친 뒤에 확정하세요.");
			}
			TreeSet<String> now = new TreeSet<>();
			for (DocumentLinkProposal link : documents.links(documentId, revisionNo, DocumentLinkProposal.Status.CONFIRMED)) {
				now.add(link.entityId());
			}
			// 앞 개정이 가리켰는데 이 개정이 가리키지 않는 개체의 행은 지울 행이다.
			TreeSet<String> gone = new TreeSet<>(documents.openLinks(documentId));
			gone.removeAll(now);
			byte[] table = table(layout, document, revision, refs(now, layout, document), gone);
			MappingDefinition mapping = definition.mappings().stream()
				.filter(one -> one.inputSourceId().equals(binding.inputSource())).findFirst().orElseThrow();
			EditionProcessingResult result = this.processing.submit(document.packId(), mapping.inputSourceId(),
					// 파일의 이름에 문서의 번호를 쓰지 않는다 (경로의 글자가 들어 있을 수 있다).
					"document-revision.csv", table, revision.validFrom(), EditionKind.PARTIAL);
			IngestResult ingest = result.ingest();
			if (ingest.outcome() == IngestOutcome.REJECTED) {
				throw new EditionRejectedException(ingest.reasonCode(), ingest.reasonDetail(), false,
						"개정을 확정하지 못했습니다 (개정은 초안으로 남았습니다). 판 올리기가 거부했습니다: "
								+ EditionRejections.message(ingest.reasonCode(), ingest.reasonDetail()));
			}
			Edition edition;
			if (ingest.outcome() == IngestOutcome.ACCEPTED) {
				edition = this.editions.findEdition(ingest.editionId()).orElseThrow();
			}
			else {
				// 바꾸는 것이 없다 (앞 개정과 제목도 연결도 같다): 판이 생기지 않는다. 그 내용이 든 마지막 판을 적어 둔다.
				edition = this.editions.latestEdition(document.packId(), mapping.inputSourceId())
					.orElseThrow(() -> new IllegalStateException("바꾸는 것이 없다는데 그 입력 자료에 판이 없습니다: " + mapping.inputSourceId()));
			}
			DocumentRevision confirmed;
			try {
				confirmed = documents.confirmed(documentId, revisionNo, mapping.inputSourceId(), edition.editionNo(), this.clock.instant(),
						confirmedBy);
			}
			catch (DocumentRejectedException e) {
				throw new ApiProblemException(HttpStatus.CONFLICT, e.code(), e.field(), e.getMessage());
			}
			int skipped = ingest.mapping() == null ? 0 : ingest.mapping().notices().size();
			return new Outcome(document, confirmed, edition.id(), ingest.outcome() == IngestOutcome.ACCEPTED,
					ingest.outcome() == IngestOutcome.ACCEPTED ? result.editionChanges().size() : 0, skipped);
		}
		finally {
			this.oneAtATime.unlock();
		}
	}

	/** 지금 가리키는 개체들을 읽는다. 차례는 식별자의 글자 코드 순이다. */
	private Map<String, EntityRef> refs(TreeSet<String> entityIds, DocumentBindings.Layout layout, Document document) {
		Map<String, EntityRef> refs = new TreeMap<>();
		for (EntityRef entity : this.entities.findAll(entityIds)) {
			refs.put(entity.id(), entity);
		}
		for (String entityId : entityIds) {
			EntityRef entity = refs.get(entityId);
			if (entity == null || !entity.packId().equals(document.packId()) || !layout.targetColumns().containsKey(entity.entityType())) {
				// 연결을 둔 뒤에 선언이 바뀌었다 (가리킬 유형이 빠졌다).
				throw new ApiProblemException(HttpStatus.CONFLICT, "INVALID_DOCUMENT_LINK", "revisionNo", "확정된 연결 가운데 지금의 선언이"
						+ " 가리킬 수 없는 개체가 있습니다 (" + (entity == null ? "없는 개체" : "개체 유형 " + entity.entityType())
						+ "). 연결의 목록에서 그 연결을 물리친 뒤에 확정하세요.");
			}
		}
		return refs;
	}

	/**
	 * 확정된 연결의 표 (D6 9-1절): 문서의 행 하나, 가리키는 개체마다 행 하나, 더는 가리키지 않는 개체마다 지울 행 하나.
	 * 같은 개정이면 같은 바이트다.
	 */
	static byte[] table(DocumentBindings.Layout layout, Document document, DocumentRevision revision, Map<String, EntityRef> now,
			TreeSet<String> gone) {
		List<String> headers = new ArrayList<>(layout.headers());
		headers.add(MappingDefinition.CHANGE_COLUMN);
		StringBuilder csv = new StringBuilder();
		line(csv, headers);
		Map<String, String> base = new TreeMap<>();
		base.put(layout.keyColumn(), document.documentNo());
		base.put(layout.titleColumn(), document.title());
		if (layout.revisionColumn() != null) {
			base.put(layout.revisionColumn(), revision.revisionNo());
		}
		Map<String, String> own = new TreeMap<>(base);
		own.put(layout.itemColumn(), document.documentNo());
		line(csv, row(headers, own));
		for (EntityRef entity : now.values()) {
			Map<String, String> link = new TreeMap<>(base);
			link.put(layout.itemColumn(), item(document, entity.id()));
			link.put(layout.targetColumns().get(entity.entityType()), entity.entityKey());
			line(csv, row(headers, link));
		}
		for (String entityId : gone) {
			Map<String, String> removed = new TreeMap<>();
			removed.put(layout.itemColumn(), item(document, entityId));
			removed.put(MappingDefinition.CHANGE_COLUMN, "REMOVE");
			line(csv, row(headers, removed));
		}
		return csv.toString().getBytes(StandardCharsets.UTF_8);
	}

	/** 연결의 행의 항목의 키: 문서의 번호와 개체의 식별자. */
	private static String item(Document document, String entityId) {
		return document.documentNo() + " > " + entityId;
	}

	private static List<String> row(List<String> headers, Map<String, String> values) {
		List<String> row = new ArrayList<>();
		for (String header : headers) {
			row.add(values.getOrDefault(header, ""));
		}
		return row;
	}

	/** CSV 의 한 줄. 값은 모두 큰따옴표로 싼다 (쉼표, 줄바꿈, 따옴표가 든 값). 빈 값은 빈 칸이다. */
	private static void line(StringBuilder csv, List<String> values) {
		for (int i = 0; i < values.size(); i++) {
			if (i > 0) {
				csv.append(',');
			}
			String value = values.get(i);
			if (!value.isEmpty()) {
				csv.append('"').append(value.replace("\"", "\"\"")).append('"');
			}
		}
		csv.append('\n');
	}
}
