package com.altumlab.tabnit.api;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.altumlab.tabnit.document.Document;
import com.altumlab.tabnit.document.DocumentLinkProposal;
import com.altumlab.tabnit.document.DocumentBinding;
import com.altumlab.tabnit.document.DocumentPage;
import com.altumlab.tabnit.document.DocumentRejectedException;
import com.altumlab.tabnit.document.DocumentRevision;
import com.altumlab.tabnit.document.DocumentView;
import com.altumlab.tabnit.document.Documents;
import com.altumlab.tabnit.document.LinkSuggestions;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackDefinitions;

import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 문서 통합의 문서와 개정 (규격의 uploadDocument, listDocuments, getDocument, downloadDocumentFile,
 * withdrawDocumentRevision. D7 10-1절, D2 AD-591 ~ AD-600, 카드 M-03. 기능 6-1, 6-2).
 *
 * <p>받고, 확인하고, 문서 모듈에 넘기고, 돌려준다. 문서 모듈은 엔진을 모른다 (AD-593): Pack 이 적재되어 있는지와 문서
 * 유형이 그 Pack 의 개체 유형인지는 여기서 pack 의 공개 API 로 본다. 문서 통합이 꺼져 있으면 모든 주소가 404 다 (AD-592).
 */
@RestController
class DocumentsController {

	static final String PATH = "/api/v1/documents";

	static final String DOCUMENT_PATH = "/api/v1/document";

	static final String FILE_PATH = "/api/v1/document-file";

	static final String WITHDRAWALS_PATH = "/api/v1/document-revision-withdrawals";

	static final String FRAGMENTS_PATH = "/api/v1/document-fragments";

	static final String LINKS_PATH = "/api/v1/document-links";

	static final String SEARCH_PATH = "/api/v1/document-search";

	static final String LINK_DECISIONS_PATH = "/api/v1/document-link-decisions";

	static final String CONFIRMATIONS_PATH = "/api/v1/document-revision-confirmations";

	static final String LINK_SUGGESTIONS_PATH = "/api/v1/document-link-suggestions";

	static final String EMBEDDINGS_PATH = "/api/v1/document-embeddings";

	/** 설명의 길이의 한도 (글자). */
	static final int MAX_COMMENT = 500;

	private final DocumentIntegration integration;

	private final PackDefinitions packs;

	private final Clock clock;

	private final ZoneId installationZone;

	private final DocumentBindings bindings;

	private final DocumentConfirmations confirmations;

	private final DocumentStaleness staleness;

	private final com.altumlab.tabnit.core.EntityQuery entities;

	private final ModelSlot modelSlot;

	private final DocumentSuggestionLimits suggestionLimits;

	DocumentsController(DocumentIntegration integration, PackDefinitions packs, Clock clock, ZoneId installationZone,
			DocumentBindings bindings, com.altumlab.tabnit.core.EntityQuery entities, DocumentConfirmations confirmations,
			DocumentStaleness staleness, ModelSlot modelSlot, DocumentSuggestionLimits suggestionLimits) {
		this.modelSlot = modelSlot;
		this.suggestionLimits = suggestionLimits;
		this.staleness = staleness;
		this.confirmations = confirmations;
		this.bindings = bindings;
		this.entities = entities;
		this.integration = integration;
		this.packs = packs;
		this.clock = clock;
		this.installationZone = installationZone;
	}

	/** 규격의 DocumentRevision. */
	record Revision(String revisionNo, String validFrom, String status, String storeKind, String sha256, long sizeBytes, String mediaType,
			String fileName, String registeredAt, String registeredBy, String confirmedAt, String confirmedBy, String editionId,
			String extraction, String extractionReason, int fragmentCount, String title, Boolean originalMissing) {

		static Revision of(DocumentView view, DocumentRevision revision) {
			return of(view, revision, null);
		}

		/** @param originalMissing 보관한 원문 파일이 없는가. 보지 않았으면 (목록) null */
		static Revision of(DocumentView view, DocumentRevision revision, Boolean originalMissing) {
			Document document = view.document();
			return new Revision(revision.revisionNo(), revision.validFrom().toString(), revision.status().name(), revision.storeKind(),
					revision.sha256(), revision.sizeBytes(), revision.mediaType(), revision.fileName(), revision.registeredAt().toString(),
					revision.registeredBy(), revision.confirmedAt() == null ? null : revision.confirmedAt().toString(),
					revision.confirmedBy(),
					// 판의 식별자의 꼴은 다른 답과 같다: Pack|입력 자료|판 번호.
					revision.editionNo() == null ? null
							: document.packId() + "|" + revision.inputSourceId() + "|" + revision.editionNo(),
					revision.extraction().name(), revision.extractionReason(), view.fragmentCount(revision.revisionNo()),
					revision.title(), originalMissing);
		}
	}

	/** 규격의 Document. */
	record Item(String documentId, String packId, String documentType, String documentNo, String title, Revision effectiveRevision,
			int revisionCount, int linkCount, boolean stale) {
	}

	/** 규격의 DocumentLinkedEntity: 조회 시점에 유효한 개정이 가리키는 개체 하나와 그 근거 위치. */
	record Linked(String entityId, String entityType, String entityKey, String method, Integer fragmentSeq, Integer start, Integer end,
			String matchedText, boolean masked) {
	}

	/** 규격의 DocumentStaleReason. */
	record StaleReason(String changedOn, String entityId, String kind, String name, String change) {
	}

	/** 문서 하나를 조회 시점으로 본 것에, 그 날의 연결과 낡았는가를 더한 것. */
	private record Seen(DocumentView view, List<String> linked, List<DocumentStaleness.Reason> reasons) {

		Item item() {
			Document document = this.view.document();
			return new Item(document.id(), document.packId(), document.documentType(), document.documentNo(), document.title(),
					this.view.effective() == null ? null : Revision.of(this.view, this.view.effective()), this.view.revisions().size(),
					this.linked.size(), !this.reasons.isEmpty());
		}
	}

	/** 그 문서의 그 날의 연결과 낡았는가를 읽는다. 선언은 Pack 마다 한 번 읽어 넘긴다. */
	private Seen seen(Documents documents, DocumentView view, LocalDate asOf, List<DocumentBinding> bindings,
			DocumentStaleness.Read read) {
		List<String> linked = documents.linkedEntities(view.document().id(), asOf);
		return new Seen(view, linked, this.staleness.reasons(view.document(), view.effective(), linked, bindings, asOf, read));
	}

	private Detail detail(Documents documents, LocalDate asOf, DocumentView view) {
		Seen seen = seen(documents, view, asOf, documents.bindings(view.document().packId()), new DocumentStaleness.Read());
		// 연결의 근거 위치는 그 날 유효한 개정의 확정된 제안에서 읽는다. 차례는 개체의 식별자 순이다.
		List<Linked> links = new ArrayList<>();
		if (view.effective() != null && !seen.linked().isEmpty()) {
			boolean hide = hidesText(view.document().id());
			java.util.Map<String, DocumentLinkProposal> evidence = new java.util.TreeMap<>();
			for (DocumentLinkProposal link : documents.links(view.document().id(), view.effective().revisionNo(),
					DocumentLinkProposal.Status.CONFIRMED)) {
				evidence.put(link.entityId(), link);
			}
			java.util.Map<String, com.altumlab.tabnit.core.EntityRef> refs = new java.util.TreeMap<>();
			for (com.altumlab.tabnit.core.EntityRef entity : this.entities.findAll(seen.linked())) {
				refs.put(entity.id(), entity);
			}
			for (String entityId : seen.linked()) {
				DocumentLinkProposal link = evidence.get(entityId);
				com.altumlab.tabnit.core.EntityRef entity = refs.get(entityId);
				boolean masked = hide && link != null && link.matchedText() != null;
				links.add(new Linked(entityId, entity == null ? null : entity.entityType(), entity == null ? null : entity.entityKey(),
						link == null ? null : link.method().name(), link == null ? null : link.fragmentSeq(),
						link == null ? null : link.charStart(), link == null ? null : link.charEnd(),
						link == null || masked ? null : link.matchedText(), masked));
			}
			if (links.stream().anyMatch(Linked::masked)) {
				Masking.noteMasked();
			}
		}
		// 상세에서만 개정마다 보관한 원문 파일이 있는지를 본다 (D2 AD-614): 없으면 내려받기 전에 알린다.
		List<String> missing = documents.revisionsWithoutOriginal(view.document().id());
		return new Detail(asOf.toString(), seen.item(),
				view.revisions().stream().map(revision -> Revision.of(view, revision, missing.contains(revision.revisionNo()))).toList(),
				links, !seen.reasons().isEmpty(), seen.reasons().size(),
				DocumentStaleness.head(seen.reasons()).stream().map(reason -> new StaleReason(reason.changedOn().toString(),
						reason.entityId(), reason.kind(), reason.name(), reason.change())).toList());
	}

	/** 규격의 DocumentList. 순서는 문서 모듈이 준 그대로다. */
	record ListResponse(String packId, String asOf, int total, int offset, int limit, List<Item> documents) {
	}

	/** 규격의 DocumentDetail. */
	record Detail(String asOf, Item document, List<Revision> revisions, List<Linked> links, boolean stale, int staleReasonTotal,
			List<StaleReason> staleReasons) {
	}

	@GetMapping(PATH)
	@Audited(action = "listDocuments", params = { "packId", "documentType" })
	ListResponse list(@RequestParam(required = false) String packId, @RequestParam(required = false) String asOf,
			@RequestParam(required = false) String documentType, @RequestParam(required = false) String q,
			@RequestParam(required = false) String stale, @RequestParam(required = false) String offset,
			@RequestParam(required = false) String limit) {
		Documents documents = this.integration.required();
		String pack = packId(packId);
		LocalDate date = asOf(asOf);
		if (q != null && q.codePointCount(0, q.length()) > 200) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", "q", "찾을 글자 (q)가 너무 깁니다. 200자까지 넣어 다시 보내세요.");
		}
		if (stale != null && !stale.isEmpty() && !stale.equals("true") && !stale.equals("false")) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", "stale",
					"stale 은 true (낡은 문서만)나 false (낡지 않은 문서만)여야 합니다. 고쳐 다시 보내세요.");
		}
		PageRequest page = PageRequest.of(offset, limit);
		List<DocumentBinding> bindings = documents.bindings(pack);
		// 한 요청 안에서는 같은 개체의 같은 날부터의 값과 관계를 한 번만 읽는다 (문서 여럿이 같은 개체를 가리킨다).
		DocumentStaleness.Read read = new DocumentStaleness.Read();
		if (stale == null || stale.isEmpty()) {
			DocumentPage found = documents.list(pack, date, blankToNull(documentType), blankToNull(q), page.offset(), page.limit());
			return new ListResponse(pack, date.toString(), found.total(), page.offset(), page.limit(),
					found.documents().stream().map(view -> seen(documents, view, date, bindings, read).item()).toList());
		}
		// 낡았는가로 거를 때는 그 Pack 의 (다른 조건에 맞는) 문서를 모두 보고 나서 나눈다: 낡았는가는 엔진의 자료에서 나온다.
		boolean wanted = stale.equals("true");
		List<Item> matching = new ArrayList<>();
		for (int from = 0;; from += STALE_SCAN) {
			DocumentPage part = documents.list(pack, date, blankToNull(documentType), blankToNull(q), from, STALE_SCAN);
			for (DocumentView view : part.documents()) {
				Item item = seen(documents, view, date, bindings, read).item();
				if (item.stale() == wanted) {
					matching.add(item);
				}
			}
			if (from + STALE_SCAN >= part.total() || part.documents().isEmpty()) {
				break;
			}
		}
		return new ListResponse(pack, date.toString(), matching.size(), page.offset(), page.limit(),
				matching.stream().skip(page.offset()).limit(page.limit()).toList());
	}

	/** 낡았는가로 거를 때 문서를 한 번에 읽는 수. */
	private static final int STALE_SCAN = 200;

	// ── 검색 (기능 6-6) ─────────────────────────────────────────────────────

	/** 맞은 곳의 앞뒤로 싣는 글자의 수. */
	static final int SNIPPET_AROUND = 60;

	/** 규격의 DocumentSearchHit. */
	record SearchHit(String documentId, String documentType, String documentNo, String title, String revisionNo, int fragmentSeq,
			String kind, Integer pageNo, String locator, String snippet, int snippetStart, int matchStart, int matchEnd,
			java.math.BigDecimal score) {
	}

	/**
	 * 규격의 DocumentSearchResult. 순서는 문서 모듈이 준 그대로다 (글자로 찾기: 문서 번호, 조각의 차례. 뜻으로 찾기: 가까운 차례).
	 *
	 * @param mode 찾은 방식: text (글자로), semantic (뜻으로)
	 * @param modelName 뜻으로 찾을 때 쓴 임베딩의 모델의 이름. 글자로 찾을 때는 null
	 * @param notEmbeddedCount 뜻으로 찾을 때, 그 모델의 벡터가 없어 견주지 못한 조각의 수. 글자로 찾을 때는 null
	 */
	record SearchResponse(String packId, String asOf, String q, String mode, String modelName, int total, Integer notEmbeddedCount,
			int offset, int limit, List<SearchHit> hits) {
	}

	/** 뜻으로 찾은 조각에서 보이는 글의 길이 (글자). 조각의 앞에서부터다. */
	static final int SEMANTIC_SNIPPET = 160;

	/** 한 번 청할 때 벡터를 만드는 조각의 수의 한도, 모델에 한 번에 보내는 조각의 수. */
	static final int EMBED_PER_CALL = 256;

	static final int EMBED_PER_REQUEST = 32;

	@GetMapping(SEARCH_PATH)
	@Audited(action = "searchDocuments", params = { "packId", "documentType" })
	SearchResponse search(@RequestParam(required = false) String packId, @RequestParam(required = false) String q,
			@RequestParam(required = false) String asOf, @RequestParam(required = false) String documentType,
			@RequestParam(required = false) String offset, @RequestParam(required = false) String limit,
			@RequestParam(required = false) String mode) {
		Documents documents = this.integration.required();
		String pack = packId(packId);
		boolean semantic = "semantic".equals(mode);
		if (mode != null && !mode.isEmpty() && !semantic && !"text".equals(mode)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", "mode",
					"mode 는 text (글자로 찾기)나 semantic (뜻으로 찾기)이어야 합니다. 고쳐 다시 보내세요.");
		}
		String text = q == null ? "" : q.strip();
		if (text.isEmpty() || text.codePointCount(0, text.length()) > 200 || text.indexOf('\u0000') >= 0) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", "q",
					"찾을 글자 (q)가 없거나 너무 깁니다. 1자에서 200자까지 넣어 다시 보내세요.");
		}
		// 조각의 글은 값이다 (D2 AD-601). 가릴 속성이 있는 Pack 에서는 가린 값 보기 권한이 없으면 찾지 못한다: 앞뒤 글만
		// 가려서는 "그 글자가 있는가"로 글을 알아낼 수 있다.
		if (Masking.hidesText(this.packs.find(pack))) {
			throw new ApiProblemException(HttpStatus.FORBIDDEN, "SENSITIVE_READ_REQUIRED", "packId", "이 Pack 에는 가릴 속성이 있어, 문서의"
					+ " 글에서 찾으려면 가린 값 보기 권한이 있어야 합니다. 그 권한이 있는 사람이 찾으세요.");
		}
		LocalDate date = asOf(asOf);
		PageRequest page = PageRequest.of(offset, limit);
		if (semantic) {
			return semantic(documents, pack, date, blankToNull(documentType), text, page);
		}
		Documents.SearchPage found = documents.search(pack, date, blankToNull(documentType), text, page.offset(), page.limit());
		String wanted = Documents.lowerAscii(java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFC));
		List<SearchHit> hits = new ArrayList<>();
		for (Documents.SearchHit hit : found.hits()) {
			String body = hit.fragment().text();
			int at = Math.max(0, Documents.lowerAscii(body).indexOf(wanted));
			int end = Math.min(body.length(), at + wanted.length());
			// 앞뒤 글은 글자 (코드 포인트)의 가운데를 자르지 않는다.
			int from = Math.max(0, at - SNIPPET_AROUND);
			int to = Math.min(body.length(), end + SNIPPET_AROUND);
			if (from > 0 && Character.isLowSurrogate(body.charAt(from))) {
				from--;
			}
			if (to < body.length() && Character.isLowSurrogate(body.charAt(to))) {
				to++;
			}
			hits.add(new SearchHit(hit.document().id(), hit.document().documentType(), hit.document().documentNo(),
					// 제목은 조회 시점에 유효한 그 개정의 것이다 (문서의 제목은 마지막으로 올린 개정의 것이다).
					hit.revisionTitle(), hit.revisionNo(), hit.fragment().seq(), hit.fragment().kind().name(), hit.fragment().pageNo(), hit.fragment().locator(),
					body.substring(from, to), from, at, end, null));
		}
		return new SearchResponse(pack, date.toString(), text, "text", null, found.total(), null, page.offset(), page.limit(), hits);
	}

	/**
	 * 뜻으로 찾는다 (기능 6-9, D2 AD-612): 물음을 임베딩의 모델로 벡터로 바꿔, 조회 시점에 유효한 개정의 조각 가운데 가까운
	 * 것을 준다. 물음의 글이 모델로 나간다. 조각의 글은 나가지 않는다 (벡터는 앞서 만들어 둔 것이다).
	 */
	private SearchResponse semantic(Documents documents, String pack, LocalDate date, String documentType, String text, PageRequest page) {
		com.altumlab.tabnit.assist.AssistModel model = embeddingModel();
		float[] query;
		try {
			query = model.embed(List.of(text)).get(0);
		}
		catch (com.altumlab.tabnit.assist.ModelUnavailableException e) {
			AuditTrail.detail("modelFailure", e.reason().name());
			throw modelUnavailable(e.getMessage());
		}
		if (zero(query)) {
			throw modelUnavailable("모델이 길이가 0 인 벡터를 줬습니다");
		}
		Documents.SemanticPage found = documents.searchSemantic(pack, date, documentType, query, model.embeddingModel(), page.offset(),
				page.limit());
		List<SearchHit> hits = new ArrayList<>();
		for (Documents.SemanticHit one : found.hits()) {
			Documents.SearchHit hit = one.hit();
			String body = hit.fragment().text();
			int to = Math.min(body.length(), SEMANTIC_SNIPPET);
			if (to < body.length() && Character.isLowSurrogate(body.charAt(to))) {
				to++;
			}
			// 맞은 글자가 없다: 조각의 앞을 보이고 맞은 자리는 비워 둔다. 가까움은 소수 여섯째 자리까지 적는다.
			hits.add(new SearchHit(hit.document().id(), hit.document().documentType(), hit.document().documentNo(), hit.revisionTitle(),
					hit.revisionNo(), hit.fragment().seq(), hit.fragment().kind().name(), hit.fragment().pageNo(), hit.fragment().locator(),
					body.substring(0, to), 0, 0, 0,
					// 수가 아닌 가까움 (값이 아주 큰 벡터)은 가장 먼 것으로 적는다.
					java.math.BigDecimal.valueOf(Double.isFinite(one.score()) ? one.score() : -1).setScale(6,
							java.math.RoundingMode.HALF_UP)));
		}
		AuditTrail.detail("mode", "semantic");
		AuditTrail.detail("model", model.embeddingModel());
		return new SearchResponse(pack, date.toString(), text, "semantic", model.embeddingModel(), found.total(), found.notEmbedded(),
				page.offset(), page.limit(), hits);
	}

	private static boolean zero(float[] vector) {
		for (float value : vector) {
			if (value != 0) {
				return false;
			}
		}
		return true;
	}

	/** 켜져 있고 임베딩의 모델이 정해진 모델 자리. 아니면 409 다. */
	private com.altumlab.tabnit.assist.AssistModel embeddingModel() {
		com.altumlab.tabnit.assist.AssistModel model = this.modelSlot.required();
		if (model.embeddingModel() == null) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "DOCUMENT_MODEL_DISABLED", null,
					"이 서버에는 임베딩의 모델이 정해져 있지 않습니다. 서버를 운영하는 사람이 설치 설정에 임베딩의 모델의 이름을 적어야 합니다."
							+ " 글자로 찾기는 그대로 쓸 수 있습니다.");
		}
		return model;
	}

	private static ApiProblemException modelUnavailable(String reason) {
		return new ApiProblemException(HttpStatus.BAD_GATEWAY, "DOCUMENT_MODEL_UNAVAILABLE", null,
				"모델이 답하지 않았거나 읽을 수 없는 답을 줬습니다 (" + reason + "). 아무것도 바뀌지 않았습니다. 잠시 뒤 다시 청하거나"
						+ " 서버를 운영하는 사람에게 모델의 연결을 확인해 달라고 하세요.");
	}

	/**
	 * 가릴 속성이 있는 Pack 의 문서의 글을 모델에 보내도 되는가를 본다 (D2 AD-610, AD-611): 설치 설정으로 열지 않았으면 409,
	 * 열었어도 이 요청에 가린 값 보기 권한이 없으면 403 이다. 가릴 속성이 없는 Pack 은 그대로 지난다.
	 */
	private void requireSendable(PackDefinition definition, String field) {
		if (definition.sensitiveAttributes().isEmpty()) {
			return;
		}
		if (!this.modelSlot.allowSensitive()) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "DOCUMENT_MODEL_SENSITIVE_BLOCKED", field,
					"이 Pack 에는 가릴 속성이 있어 문서의 글을 모델에 보내지 않습니다. 모델이 망 안에 있어 보내도 되면 서버를 운영하는"
							+ " 사람이 설치 설정에서 열 수 있습니다.");
		}
		if (Masking.hidesText(definition)) {
			throw new ApiProblemException(HttpStatus.FORBIDDEN, "SENSITIVE_READ_REQUIRED", field,
					"이 Pack 에는 가릴 속성이 있어, 문서의 글을 모델에 보내려면 가린 값 보기 권한이 있어야 합니다. 권한이 있는 사람에게"
							+ " 청하세요.");
		}
	}

	/**
	 * 규격의 DocumentEmbeddingResult.
	 *
	 * @param embeddedCount 이번에 벡터를 만든 조각의 수
	 * @param remainingCount 아직 그 모델의 벡터가 없는 조각의 수. 0 이 될 때까지 다시 청한다
	 * @param dimensions 이번에 만든 벡터의 차원. 만든 것이 없으면 null
	 */
	record EmbeddingResult(String packId, String modelName, int embeddedCount, int remainingCount, Integer dimensions) {
	}

	/**
	 * 조각의 벡터를 만든다 (규격의 embedDocuments. D7 10-1절, D2 AD-612). 사람이 청할 때만 한다. 그 Pack 의 확정한 개정의 조각
	 * 가운데 지금의 임베딩의 모델로 만든 벡터가 없는 것을, 한 번에 한도까지 만든다. 조각의 글이 모델로 나간다.
	 */
	@PostMapping(EMBEDDINGS_PATH)
	@Audited(action = "embedDocuments")
	EmbeddingResult embed(@RequestBody Map<String, Object> request) {
		Documents documents = this.integration.required();
		com.altumlab.tabnit.assist.AssistModel model = embeddingModel();
		String pack = packId(request.get("packId") instanceof String text ? text : null);
		AuditTrail.target("packId", pack);
		requireSendable(this.packs.find(pack).orElseThrow(), "packId");
		String name = model.embeddingModel();
		Documents.EmbeddingBacklog backlog = documents.embeddingBacklog(pack, name, EMBED_PER_CALL);
		// 모델은 저장의 밖에서 부른다. 하나라도 답하지 않으면 이번에 만든 것을 아무것도 저장하지 않는다.
		List<float[]> vectors = new ArrayList<>();
		try {
			for (int from = 0; from < backlog.targets().size(); from += EMBED_PER_REQUEST) {
				List<String> texts = backlog.targets().subList(from, Math.min(backlog.targets().size(), from + EMBED_PER_REQUEST)).stream()
					.map(Documents.EmbeddingTarget::text).toList();
				vectors.addAll(model.embed(texts));
			}
		}
		catch (com.altumlab.tabnit.assist.ModelUnavailableException e) {
			AuditTrail.detail("model", name);
			AuditTrail.detail("modelFailure", e.reason().name());
			throw modelUnavailable(e.getMessage());
		}
		// 한 번에 만든 벡터의 차원은 같아야 한다 (한 모델이다). 다르면 모델의 답이 틀린 것이다.
		Integer dimensions = vectors.isEmpty() ? null : vectors.get(0).length;
		// 길이가 0 인 벡터는 견주지 못한다: 저장하면 그 조각이 "만든 것"이 되어 다시 만들지도 찾지도 못한다. 받지 않는다.
		for (float[] vector : vectors) {
			if (vector.length != dimensions || zero(vector)) {
				AuditTrail.detail("model", name);
				AuditTrail.detail("modelFailure", "UNREADABLE");
				throw modelUnavailable(vector.length != dimensions ? "모델이 준 벡터의 차원이 서로 다릅니다" : "모델이 길이가 0 인 벡터를 줬습니다");
			}
		}
		int saved = documents.saveEmbeddings(name, backlog.targets(), vectors, this.clock.instant());
		int remaining = documents.embeddingBacklog(pack, name, 1).total();
		// 감사 기록에는 모델의 이름과 수만 남는다. 글과 벡터는 남기지 않는다.
		AuditTrail.detail("model", name);
		AuditTrail.detail("embedded", Integer.toString(saved));
		AuditTrail.detail("remaining", Integer.toString(remaining));
		return new EmbeddingResult(pack, name, saved, remaining, dimensions);
	}

	@GetMapping(DOCUMENT_PATH)
	@Audited(action = "getDocument", params = "documentId")
	Detail get(@RequestParam(required = false) String documentId, @RequestParam(required = false) String asOf) {
		Documents documents = this.integration.required();
		String id = required(documentId, "documentId", "문서의 식별자");
		LocalDate date = asOf(asOf);
		return detail(documents, date, documents.find(id, date).orElseThrow(DocumentsController::notFound));
	}

	@PostMapping(PATH)
	@ResponseStatus(HttpStatus.CREATED)
	@Audited(action = "uploadDocument")
	Detail upload(@RequestParam(required = false) String packId, @RequestParam(required = false) String documentType,
			@RequestParam(required = false) String documentNo, @RequestParam(required = false) String title,
			@RequestParam(required = false) String revisionNo, @RequestParam(required = false) String validFrom,
			@RequestParam(required = false) MultipartFile file, Authentication authentication) {
		Documents documents = this.integration.required();
		String pack = packId(packId);
		String type = required(documentType, "documentType", "문서 유형");
		// 문서 유형은 그 Pack 의 개체 유형이어야 한다: 확정하면 그 유형의 개체가 된다 (D3 8-1절).
		PackDefinition definition = this.packs.find(pack).orElseThrow();
		if (definition.entityTypeLabelOf(type).isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT", "documentType",
					"문서 유형 " + type + " 은(는) Pack " + pack + " 의 개체 유형이 아닙니다. Pack 정의 화면에서 개체 유형의 이름을 확인해 다시"
							+ " 보내세요.");
		}
		// 그 Pack 이 문서 통합을 선언했고 이 유형이 선언한 문서 유형이어야 한다 (D6 9-1절).
		DocumentBinding binding = this.bindings.required(definition, type);
		LocalDate from = date(validFrom, "validFrom", "유효 시작일");
		byte[] content = EditionsController.content(file);
		AuditTrail.target("packId", pack);
		AuditTrail.target("documentNo", documentNo);
		AuditTrail.target("revisionNo", revisionNo);
		String fileName = file.getOriginalFilename() == null || file.getOriginalFilename().isBlank() ? "원문" : file.getOriginalFilename();
		// 후보는 등록하기 전에 읽는다: 엔진에서 읽다 실패하면 아무것도 남기지 않는다 (연결 없는 초안이 남지 않게).
		List<com.altumlab.tabnit.document.LinkMatcher.Candidate> candidates = this.bindings.candidates(definition, binding, from);
		Documents.Registered registered;
		try {
			registered = documents.register(new Documents.NewRevision(pack, type, documentNo, title, revisionNo, from,
					// 폴더의 이름이 붙어 오면 파일의 이름만 남긴다.
					fileName.substring(Math.max(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\')) + 1), file.getContentType()), content,
					this.clock.instant(), authentication.getName());
		}
		catch (DocumentRejectedException e) {
			throw rejected(e);
		}
		// 감사 기록에는 지문만 남긴다: 원문의 내용은 남기지 않는다.
		AuditTrail.detail("sha256", registered.revision().sha256());
		AuditTrail.detail("documentCreated", Boolean.toString(registered.documentCreated()));
		// 글에서 식별자와 이름의 일치로 개체를 찾아 연결을 제안한다 (기능 6-4). 후보는 유효 시작일의 것을 엔진에서 읽는다.
		if (registered.revision().extraction() == com.altumlab.tabnit.document.TextExtraction.Outcome.DONE) {
			int proposed = documents.proposeLinks(registered.document().id(), registered.revision().revisionNo(),
					candidates, this.clock.instant());
			AuditTrail.detail("links", Integer.toString(proposed));
		}
		LocalDate today = LocalDate.now(this.clock.withZone(this.installationZone));
		return detail(documents, today, documents.find(registered.document().id(), today).orElseThrow());
	}

	@GetMapping(FILE_PATH)
	@Audited(action = "downloadDocumentFile", params = { "documentId", "revisionNo" })
	ResponseEntity<byte[]> download(@RequestParam(required = false) String documentId, @RequestParam(required = false) String revisionNo) {
		Documents documents = this.integration.required();
		String id = required(documentId, "documentId", "문서의 식별자");
		String no = required(revisionNo, "revisionNo", "개정 번호");
		DocumentRevision revision = documents.revision(id, no).orElseThrow(DocumentsController::revisionNotFound);
		// 원문은 값이다: 그 Pack 에 가릴 속성이 있으면 가린 값 보기 권한이 있어야 내려받는다 (D7 10-1절, D2 AD-601).
		if (hidesText(id)) {
			throw new ApiProblemException(HttpStatus.FORBIDDEN, "SENSITIVE_READ_REQUIRED", "documentId",
					"이 Pack 에는 가릴 속성이 있습니다. 문서의 원문에는 그 값이 적혀 있을 수 있어, 가린 값 보기 권한이 있어야 내려받습니다.");
		}
		byte[] content;
		try {
			content = documents.original(id, no)
				.orElseThrow(() -> new ApiProblemException(HttpStatus.CONFLICT, "DOCUMENT_FILE_MISSING", null,
						"이 개정의 원문이 보관한 곳에 없거나 올린 때와 달라졌습니다. 내려 주지 않습니다. 서버를 운영하는 사람에게 원문 보관의"
								+ " 상태를 확인해 달라고 하세요."));
		}
		catch (DocumentRejectedException e) {
			throw rejected(e);
		}
		return ResponseEntity.ok()
			.contentType(MediaType.APPLICATION_OCTET_STREAM)
			.contentLength(content.length)
			.header(HttpHeaders.CONTENT_DISPOSITION,
					ContentDisposition.attachment().filename(revision.fileName(), java.nio.charset.StandardCharsets.UTF_8).build().toString())
			.cacheControl(CacheControl.noStore())
			.body(content);
	}

	/** 규격의 DocumentFragment. */
	record Fragment(int seq, String kind, Integer pageNo, String locator, String text, boolean masked) {
	}

	/** 규격의 DocumentFragmentList. 순서는 문서 모듈이 준 그대로다 (조각의 차례). */
	record FragmentList(String documentId, String revisionNo, int total, int offset, int limit, List<Fragment> fragments) {
	}

	@GetMapping(FRAGMENTS_PATH)
	@Audited(action = "listDocumentFragments", params = { "documentId", "revisionNo" })
	FragmentList fragments(@RequestParam(required = false) String documentId, @RequestParam(required = false) String revisionNo,
			@RequestParam(required = false) String offset, @RequestParam(required = false) String limit) {
		Documents documents = this.integration.required();
		String id = required(documentId, "documentId", "문서의 식별자");
		String no = required(revisionNo, "revisionNo", "개정 번호");
		PageRequest page = PageRequest.of(offset, limit);
		Documents.FragmentPage found;
		try {
			found = documents.fragments(id, no, page.offset(), page.limit());
		}
		catch (DocumentRejectedException e) {
			throw rejected(e);
		}
		// 조각의 글은 값이다: 가릴 속성이 있는 Pack 의 것은 가린 값 보기 권한이 없으면 글을 주지 않는다 (D2 AD-601).
		boolean hide = hidesText(id);
		if (hide && !found.fragments().isEmpty()) {
			Masking.noteMasked();
		}
		return new FragmentList(id, no, found.total(), page.offset(), page.limit(), found.fragments().stream()
			.map(fragment -> new Fragment(fragment.seq(), fragment.kind().name(), fragment.pageNo(), fragment.locator(),
					hide ? null : fragment.text(), hide))
			.toList());
	}

	/** 그 문서의 Pack 에 가릴 속성이 있고, 이 요청에 가린 값 보기 권한이 없는가. 문서의 식별자의 앞머리가 Pack 이다. */
	private boolean hidesText(String documentId) {
		int cut = documentId.indexOf('|');
		String packId = cut < 0 ? documentId : documentId.substring(0, cut);
		return packId.indexOf('\u0000') < 0 && Masking.hidesText(this.packs.find(packId));
	}

	// ── 연결의 확인 (기능 6-4) ───────────────────────────────────────────────

	/** 규격의 DocumentLink. */
	record Link(int proposalNo, String entityId, List<String> candidates, Integer fragmentSeq, Integer start, Integer end,
			String matchedText, boolean masked, String method, String matchedAttribute, java.math.BigDecimal confidence, String modelName,
			String status, String decidedAt, String decidedBy, String comment) {

		static Link of(DocumentLinkProposal link, boolean hide) {
			// 근거 위치의 글자는 조각의 글이다: 가릴 때는 함께 가린다 (D2 AD-601).
			boolean masked = hide && link.matchedText() != null;
			return new Link(link.proposalNo(), link.entityId(), link.candidates(), link.fragmentSeq(), link.charStart(), link.charEnd(),
					masked ? null : link.matchedText(), masked, link.method().name(),
					// 개체의 키로 찾은 것은 속성의 이름이 없다.
					DocumentBinding.ENTITY_KEY.equals(link.matchedAttribute()) ? null : link.matchedAttribute(), link.confidence(),
					link.modelName(), link.status().name(), link.decidedAt() == null ? null : link.decidedAt().toString(), link.decidedBy(),
					link.comment());
		}
	}

	/** 규격의 DocumentLinkList. 순서는 제안의 차례다. */
	record LinkList(String documentId, String revisionNo, String revisionStatus, List<Link> links) {
	}

	@GetMapping(LINKS_PATH)
	@Audited(action = "listDocumentLinks", params = { "documentId", "revisionNo" })
	LinkList links(@RequestParam(required = false) String documentId, @RequestParam(required = false) String revisionNo,
			@RequestParam(required = false) String status) {
		Documents documents = this.integration.required();
		String id = required(documentId, "documentId", "문서의 식별자");
		String no = required(revisionNo, "revisionNo", "개정 번호");
		DocumentLinkProposal.Status wanted = null;
		if (status != null && !status.isEmpty()) {
			wanted = java.util.Arrays.stream(DocumentLinkProposal.Status.values()).filter(one -> one.name().equals(status)).findFirst()
				.orElseThrow(() -> new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "status",
						"status 는 PROPOSED, CONFIRMED, REJECTED 가운데 하나여야 합니다. 고쳐 다시 보내세요."));
		}
		return linkList(documents, id, no, wanted);
	}

	private LinkList linkList(Documents documents, String id, String no, DocumentLinkProposal.Status wanted) {
		DocumentRevision revision = documents.revision(id, no).orElseThrow(DocumentsController::revisionNotFound);
		boolean hide = hidesText(id);
		List<Link> links = documents.links(id, no, wanted).stream().map(link -> Link.of(link, hide)).toList();
		if (links.stream().anyMatch(Link::masked)) {
			Masking.noteMasked();
		}
		return new LinkList(id, no, revision.status().name(), links);
	}

	@PostMapping(LINK_DECISIONS_PATH)
	@Audited(action = "decideDocumentLink")
	LinkList decide(@RequestBody Map<String, Object> request, Authentication authentication) {
		Documents documents = this.integration.required();
		String id = required(request.get("documentId") instanceof String text ? text : null, "documentId", "문서의 식별자");
		String no = required(request.get("revisionNo") instanceof String text ? text : null, "revisionNo", "개정 번호");
		AuditTrail.target("documentId", id);
		AuditTrail.target("revisionNo", no);
		String decision = request.get("decision") instanceof String text ? text : null;
		if (!"CONFIRM".equals(decision) && !"REJECT".equals(decision)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT_LINK", "decision",
					"decision 은 CONFIRM (확인)이나 REJECT (물리침)여야 합니다. 고쳐 다시 보내세요.");
		}
		String entityId = blankToNull(request.get("entityId") instanceof String text ? text : null);
		String comment = blankToNull(request.get("comment") instanceof String text ? text : null);
		if (comment != null && (comment.length() > MAX_COMMENT || comment.indexOf('\u0000') >= 0)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT_LINK", "comment",
					"설명은 " + MAX_COMMENT + "자까지입니다. 줄여 다시 보내세요.");
		}
		Object proposal = request.get("proposalNo");
		if (proposal != null && !(proposal instanceof Integer)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT_LINK", "proposalNo",
					"proposalNo 는 연결의 목록에 있는 차례 (1 이상의 정수)여야 합니다. 고쳐 다시 보내세요.");
		}
		AuditTrail.detail("decision", decision);
		try {
			if (proposal == null) {
				// 제안에 없는 연결을 손으로 더한다.
				if (!"CONFIRM".equals(decision) || entityId == null) {
					throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT_LINK", "proposalNo",
							"proposalNo 가 없습니다. 제안을 확인하거나 물리치려면 그 차례를 넣고, 연결을 손으로 더하려면 decision 을 CONFIRM"
									+ " 으로 하고 entityId 에 가리킬 개체의 식별자를 넣어 다시 보내세요.");
				}
				requireTarget(documents, id, entityId);
				AuditTrail.detail("entityId", entityId);
				// 확정이 판을 처리하는 사이에 연결이 바뀌지 않게, 확정과 같은 차례로 한다.
				this.confirmations.exclusively(
						() -> documents.addLink(id, no, entityId, comment, this.clock.instant(), authentication.getName()));
			}
			else {
				AuditTrail.detail("proposalNo", proposal.toString());
				this.confirmations.exclusively(() -> documents.decide(id, no, (Integer) proposal, "CONFIRM".equals(decision), entityId,
						comment, this.clock.instant(), authentication.getName()));
			}
		}
		catch (DocumentRejectedException e) {
			throw rejected(e);
		}
		return linkList(documents, id, no, null);
	}

	// ── 모델의 연결 제안 (기능 6-11) ─────────────────────────────────────────

	/**
	 * 규격의 DocumentLinkSuggestionResult: 모델에게 청한 결과와 그 개정의 연결 모두.
	 *
	 * @param requestCount 모델에 물은 횟수 (조각의 묶음의 수)
	 * @param acceptedCount 제안으로 넣은 수
	 * @param discardedUnknownEntity 후보에 없는 개체를 가리켜 버린 수
	 * @param discardedMissingEvidence 근거의 글이 그 조각에 그대로 없어 버린 수
	 * @param discardedExisting 이미 그 개정에 있는 개체여서 넣지 않은 수
	 * @param discardedMalformed 꼴이 틀려 버린 수
	 */
	record SuggestionResult(String documentId, String revisionNo, String revisionStatus, String modelName, int requestCount,
			int acceptedCount, int discardedUnknownEntity, int discardedMissingEvidence, int discardedExisting, int discardedMalformed,
			List<Link> links) {
	}

	/**
	 * 모델에게 그 개정의 연결을 제안받는다 (규격의 suggestDocumentLinks. D7 10-1절, D3 8-1절 "모델의 제안", D2 AD-608, AD-611).
	 * 사람이 청할 때만 모델을 부른다. 받은 것은 제안의 상태로만 저장한다: 사람이 확인해야 확정이 된다.
	 */
	@PostMapping(LINK_SUGGESTIONS_PATH)
	@Audited(action = "suggestDocumentLinks")
	SuggestionResult suggest(@RequestBody Map<String, Object> request) {
		Documents documents = this.integration.required();
		com.altumlab.tabnit.assist.AssistModel model = this.modelSlot.required();
		if (model.chatModel() == null) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "DOCUMENT_MODEL_DISABLED", null,
					"이 서버에는 대화의 모델이 정해져 있지 않습니다. 서버를 운영하는 사람이 설치 설정에 대화의 모델의 이름을 적어야 합니다.");
		}
		String id = required(request.get("documentId") instanceof String text ? text : null, "documentId", "문서의 식별자");
		String no = required(request.get("revisionNo") instanceof String text ? text : null, "revisionNo", "개정 번호");
		AuditTrail.target("documentId", id);
		AuditTrail.target("revisionNo", no);
		DocumentRevision revision = documents.revision(id, no).orElseThrow(DocumentsController::revisionNotFound);
		if (revision.status() != DocumentRevision.Status.DRAFT) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "DOCUMENT_REVISION_NOT_DRAFT", "revisionNo",
					"개정 " + no + " 은(는) 초안이 아닙니다. 모델의 제안은 초안인 개정에서만 받습니다.");
		}
		Document document = documents.find(id, revision.validFrom()).orElseThrow(DocumentsController::revisionNotFound).document();
		PackDefinition definition = this.packs.find(document.packId()).orElseThrow(() -> new ApiProblemException(HttpStatus.CONFLICT,
				"DOCUMENT_BINDING_MISSING", "documentId", "이 문서의 Pack " + document.packId() + " 이 적재되어 있지 않습니다. Pack 을 적재하세요."));
		// 가릴 속성이 있는 Pack 의 문서의 글은 기본으로 모델에 보내지 않는다. 설치 설정으로 열어도 청하는 사람은 가린 값 보기
		// 권한이 있어야 한다 (D2 AD-610, AD-611).
		requireSendable(definition, "documentId");
		DocumentBinding binding = this.bindings.required(definition, document.documentType());
		List<com.altumlab.tabnit.document.DocumentFragment> fragments = documents.allFragments(id, no);
		long chars = LinkSuggestions.textChars(fragments);
		if (chars > this.suggestionLimits.maxChars()) {
			throw new ApiProblemException(HttpStatus.UNPROCESSABLE_CONTENT, "DOCUMENT_MODEL_INPUT_TOO_LARGE", "revisionNo",
					"이 개정의 글이 " + chars + "자로, 모델에 보내는 한도 (" + this.suggestionLimits.maxChars() + "자)를 넘습니다. 모델의 제안을"
							+ " 받지 못합니다. 연결은 손으로 더할 수 있습니다.");
		}
		List<LinkSuggestions.Entity> candidates = this.bindings.modelCandidates(definition, binding, revision.validFrom())
			.orElseThrow(() -> new ApiProblemException(HttpStatus.UNPROCESSABLE_CONTENT, "DOCUMENT_MODEL_INPUT_TOO_LARGE", "documentId",
					"가리킬 수 있는 개체가 " + DocumentBindings.MAX_MODEL_CANDIDATES + "개를 넘어 모델의 제안을 받지 못합니다. 연결은 손으로"
							+ " 더할 수 있습니다."));
		List<LinkSuggestions.Chunk> chunks = candidates.isEmpty() ? List.of()
				: LinkSuggestions.chunks(fragments, this.suggestionLimits.chunkChars());
		// 모델은 저장의 밖에서 부른다 (오래 걸린다). 한 묶음이라도 답하지 않으면 아무것도 저장하지 않는다.
		List<LinkSuggestions.Suggested> accepted = new java.util.ArrayList<>();
		int unknown = 0;
		int missing = 0;
		int malformed = 0;
		try {
			for (LinkSuggestions.Chunk chunk : chunks) {
				LinkSuggestions.Picked picked = LinkSuggestions
					.pick(model.chat(LinkSuggestions.INSTRUCTIONS, LinkSuggestions.question(candidates, chunk)), candidates, chunk);
				accepted.addAll(picked.accepted());
				unknown += picked.unknownEntity();
				missing += picked.missingEvidence();
				malformed += picked.malformed();
			}
		}
		catch (com.altumlab.tabnit.assist.ModelUnavailableException e) {
			AuditTrail.detail("model", model.chatModel());
			AuditTrail.detail("modelFailure", e.reason().name());
			throw new ApiProblemException(HttpStatus.BAD_GATEWAY, "DOCUMENT_MODEL_UNAVAILABLE", null,
					"모델이 답하지 않았거나 읽을 수 없는 답을 줬습니다 (" + e.getMessage() + "). 아무것도 바뀌지 않았습니다. 잠시 뒤 다시 청하거나"
							+ " 서버를 운영하는 사람에게 모델의 연결을 확인해 달라고 하세요.");
		}
		catch (com.altumlab.tabnit.document.UnreadableReplyException e) {
			// 모델은 답했으나 연결의 제안으로 읽지 못했다: 모델이 읽을 수 없는 답을 준 것과 같이 알린다.
			AuditTrail.detail("model", model.chatModel());
			AuditTrail.detail("modelFailure", com.altumlab.tabnit.assist.ModelUnavailableException.Reason.UNREADABLE.name());
			throw new ApiProblemException(HttpStatus.BAD_GATEWAY, "DOCUMENT_MODEL_UNAVAILABLE", null,
					"모델이 답하지 않았거나 읽을 수 없는 답을 줬습니다 (" + e.getMessage() + "). 아무것도 바뀌지 않았습니다. 잠시 뒤 다시 청하거나"
							+ " 서버를 운영하는 사람에게 모델의 연결을 확인해 달라고 하세요.");
		}
		int existing;
		try {
			// 확정이 판을 처리하는 사이에 연결이 바뀌지 않게, 확정과 같은 차례로 한다. 그 사이 개정이 확정됐으면 넣지 않는다.
			existing = this.confirmations.exclusively(() -> documents.suggestLinks(id, no, accepted, model.chatModel()));
		}
		catch (DocumentRejectedException e) {
			throw rejected(e);
		}
		// 감사 기록에는 누가 어느 개정에 청했는지와 모델의 이름과 수가 남는다. 글은 남기지 않는다.
		AuditTrail.detail("model", model.chatModel());
		AuditTrail.detail("requests", Integer.toString(chunks.size()));
		AuditTrail.detail("accepted", Integer.toString(accepted.size() - existing));
		AuditTrail.detail("discarded", Integer.toString(unknown + missing + malformed + existing));
		LinkList list = linkList(documents, id, no, null);
		return new SuggestionResult(id, no, list.revisionStatus(), model.chatModel(), chunks.size(), accepted.size() - existing, unknown,
				missing, existing, malformed, list.links());
	}

	/** 손으로 더할 개체가 그 Pack 에 있고, 그 문서 유형이 가리킬 수 있다고 선언한 유형의 것인가. */
	private void requireTarget(Documents documents, String documentId, String entityId) {
		LocalDate today = LocalDate.now(this.clock.withZone(this.installationZone));
		Document document = documents.find(documentId, today).orElseThrow(DocumentsController::revisionNotFound).document();
		PackDefinition definition = this.packs.find(document.packId()).orElseThrow(() -> new ApiProblemException(HttpStatus.CONFLICT,
				"DOCUMENT_BINDING_MISSING", "documentId", "이 문서의 Pack " + document.packId() + " 이 적재되어 있지 않습니다. Pack 을 적재하세요."));
		DocumentBinding binding = this.bindings.required(definition, document.documentType());
		java.util.Optional<com.altumlab.tabnit.core.EntityRef> entity = entityId.indexOf('\u0000') >= 0 ? java.util.Optional.empty()
				: this.entities.find(entityId);
		if (entity.isEmpty() || !entity.get().packId().equals(document.packId())) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT_LINK", "entityId",
					"그런 개체가 이 Pack 에 없습니다. 개체의 식별자를 확인해 다시 보내세요.");
		}
		boolean allowed = binding.targets().stream()
			.anyMatch(target -> target.entityType().equals(entity.get().entityType()));
		if (!allowed) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT_LINK", "entityId",
					"문서 유형 " + document.documentType() + " 은(는) 개체 유형 " + entity.get().entityType() + " 을(를) 가리킨다고 선언하지"
							+ " 않았습니다. 가리킬 수 있는 유형: "
							+ String.join(", ", binding.targets().stream().map(DocumentBinding.Target::entityType).toList()) + ".");
		}
	}

	// ── 개정의 확정 (기능 6-5) ───────────────────────────────────────────────

	/** 규격의 DocumentRevisionConfirmation. */
	record Confirmation(String asOf, Item document, List<Revision> revisions, String editionId, boolean editionCreated, int changeCount,
			int noticeCount) {
	}

	@PostMapping(CONFIRMATIONS_PATH)
	@Audited(action = "confirmDocumentRevision")
	Confirmation confirm(@RequestBody Map<String, Object> request, Authentication authentication) {
		Documents documents = this.integration.required();
		String id = required(request.get("documentId") instanceof String text ? text : null, "documentId", "문서의 식별자");
		String no = required(request.get("revisionNo") instanceof String text ? text : null, "revisionNo", "개정 번호");
		AuditTrail.target("documentId", id);
		AuditTrail.target("revisionNo", no);
		DocumentConfirmations.Outcome outcome = this.confirmations.confirm(id, no, authentication.getName());
		AuditTrail.detail("editionId", outcome.editionId());
		AuditTrail.detail("editionCreated", Boolean.toString(outcome.editionCreated()));
		AuditTrail.detail("changes", Integer.toString(outcome.changeCount()));
		if (outcome.skippedRows() > 0) {
			AuditTrail.detail("notices", Integer.toString(outcome.skippedRows()));
		}
		// 답은 확정한 개정의 유효 시작일로 본 문서다: 그 날부터 이 개정이 유효하다.
		LocalDate asOf = outcome.revision().validFrom();
		Detail detail = detail(documents, asOf, documents.find(id, asOf).orElseThrow(DocumentsController::notFound));
		return new Confirmation(detail.asOf(), detail.document(), detail.revisions(), outcome.editionId(), outcome.editionCreated(),
				outcome.changeCount(), outcome.skippedRows());
	}

	@PostMapping(WITHDRAWALS_PATH)
	@Audited(action = "withdrawDocumentRevision")
	Detail withdraw(@RequestBody Map<String, Object> request, Authentication authentication) {
		Documents documents = this.integration.required();
		String id = required(request.get("documentId") instanceof String text ? text : null, "documentId", "문서의 식별자");
		String no = required(request.get("revisionNo") instanceof String text ? text : null, "revisionNo", "개정 번호");
		AuditTrail.target("documentId", id);
		AuditTrail.target("revisionNo", no);
		try {
			// 확정하는 도중의 개정을 거두지 못하게, 확정과 같은 차례로 한다.
			this.confirmations.exclusively(() -> documents.withdraw(id, no, this.clock.instant(), authentication.getName()));
		}
		catch (DocumentRejectedException e) {
			throw rejected(e);
		}
		LocalDate today = LocalDate.now(this.clock.withZone(this.installationZone));
		return detail(documents, today, documents.find(id, today).orElseThrow(DocumentsController::notFound));
	}

	// ── 확인과 옮겨 담기 ────────────────────────────────────────────────────────

	/** 문서 모듈의 거부를 응답으로 바꾼다. 없는 것은 404, 겹치거나 상태가 맞지 않는 것은 409, 틀린 항목은 400 이다. */
	private static ApiProblemException rejected(DocumentRejectedException e) {
		HttpStatus status = switch (e.code()) {
			case "DOCUMENT_REVISION_NOT_FOUND", "DOCUMENT_LINK_NOT_FOUND" -> HttpStatus.NOT_FOUND;
			case "DOCUMENT_REVISION_EXISTS", "DOCUMENT_REVISION_NOT_DRAFT", "DOCUMENT_LINK_EXISTS", "DOCUMENT_LINKS_PENDING",
					"DOCUMENT_REVISION_OUT_OF_ORDER" ->
				HttpStatus.CONFLICT;
			default -> HttpStatus.BAD_REQUEST;
		};
		return new ApiProblemException(status, e.code(), e.field(), e.getMessage());
	}

	private static ApiProblemException notFound() {
		return new ApiProblemException(HttpStatus.NOT_FOUND, "DOCUMENT_NOT_FOUND", "documentId",
				"그런 문서가 없습니다. 문서의 목록에서 식별자를 확인하세요.");
	}

	private static ApiProblemException revisionNotFound() {
		return new ApiProblemException(HttpStatus.NOT_FOUND, "DOCUMENT_REVISION_NOT_FOUND", "revisionNo",
				"그런 개정이 없습니다. 문서의 식별자와 개정 번호를 확인하세요.");
	}

	/** Pack 의 식별자. 없으면 400, 적재되지 않은 Pack 이면 404 다. */
	private String packId(String packId) {
		if (packId == null || packId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		// NUL 이 든 식별자의 Pack 은 있을 수 없다. 저장소에 묻지 않고 없는 것으로 답한다.
		if (packId.indexOf('\u0000') >= 0 || this.packs.find(packId).isEmpty()) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_NOT_FOUND", "packId",
					"Pack " + packId + " 이 적재되어 있지 않습니다. Pack 의 식별자를 확인하세요.");
		}
		return packId;
	}

	private static String required(String value, String field, String what) {
		if (value == null || value.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT", field,
					what + "이(가) 없습니다. " + field + " 에 넣어 다시 보내세요.");
		}
		return value;
	}

	private static String blankToNull(String value) {
		return value == null || value.isEmpty() ? null : value;
	}

	/** 조회 시점. 없으면 설치 설정의 시간대에서의 오늘이다. */
	private LocalDate asOf(String asOf) {
		if (asOf == null) {
			return LocalDate.now(this.clock.withZone(this.installationZone));
		}
		LocalDate date = parsed(asOf);
		if (date == null) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_AS_OF", "asOf",
					"조회 시점이 틀렸습니다. 0001-01-01 부터 9999-12-31 까지의 날짜를 2026-03-01 과 같이 적어 다시 보내세요.");
		}
		return date;
	}

	private static LocalDate date(String value, String field, String what) {
		LocalDate date = value == null ? null : parsed(value);
		if (date == null) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT", field,
					what + "이(가) 없거나 틀렸습니다. " + field + " 에 0001-01-01 부터 9999-12-31 까지의 날짜를 2026-03-01 과 같이 적어 다시 보내세요.");
		}
		return date;
	}

	private static LocalDate parsed(String value) {
		try {
			LocalDate date = LocalDate.parse(value);
			return date.getYear() < 1 || date.getYear() > 9999 ? null : date;
		}
		catch (DateTimeParseException e) {
			return null;
		}
	}
}
