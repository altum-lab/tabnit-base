package com.altumlab.tabnit.document;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 문서와 개정의 등록과 조회 (기능 6-1, 6-2. D3 8-1절, D5 6-2절, D2 AD-591 ~ AD-600).
 *
 * <p>엔진을 모른다 (AD-593): Pack 과 문서 유형이 있는지는 부르는 쪽 (api)이 확인하고 넘긴다. 지금이 언제인지와 누가
 * 했는지도 부르는 쪽이 준다. 개정을 지우지 않는다: 초안은 거두고, 확정한 개정은 그대로 둔다.
 */
public class Documents {

    /** 문서 번호와 개정 번호의 길이의 한도. */
    static final int MAX_NO_LENGTH = 100;

    static final int MAX_TITLE_LENGTH = 300;

    private static final String REVISION_COLUMNS = "document_id, revision_no, valid_from, status, store_kind, storage_key, sha256,"
            + " size_bytes, media_type, file_name, registered_at, registered_by, confirmed_at, confirmed_by, input_source_id, edition_no,"
            + " extraction, extraction_reason, title";

    private final JdbcTemplate jdbc;

    private final TransactionTemplate transaction;

    private final OriginalStore store;

    public Documents(DataSource dataSource, OriginalStore store) {
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "저장소는 반드시 있어야 합니다"));
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.store = Objects.requireNonNull(store, "원문 보관은 반드시 있어야 합니다");
    }

    /**
     * 올릴 개정.
     *
     * @param title 문서의 제목. 그 문서가 이미 있으면 이 값으로 고친다
     * @param mediaType 올린 파일의 종류. 모르면 null
     */
    public record NewRevision(String packId, String documentType, String documentNo, String title, String revisionNo,
            LocalDate validFrom, String fileName, String mediaType) {
    }

    /** 등록한 것. */
    public record Registered(Document document, DocumentRevision revision, boolean documentCreated) {
    }

    /** 문서의 식별자. */
    public static String idOf(String packId, String documentType, String documentNo) {
        return packId + "|" + documentType + "|" + documentNo;
    }

    /**
     * 문서의 개정을 초안으로 등록한다. 그 번호의 문서가 없으면 만든다. 원문을 보관하고 지문을 적는다.
     *
     * @param content 원문의 바이트
     * @throws DocumentRejectedException 항목이 틀렸거나, 같은 개정 번호나 유효 시작일의 개정이 있거나, 유효 시작일이 앞
     *         개정보다 앞일 때
     * @throws OriginalStoreException 원문을 두지 못했을 때 (아무것도 등록하지 않는다)
     */
    public Registered register(NewRevision request, byte[] content, Instant registeredAt, String registeredBy) {
        Objects.requireNonNull(request, "올릴 개정은 반드시 있어야 합니다");
        Objects.requireNonNull(content, "원문은 반드시 있어야 합니다");
        Objects.requireNonNull(registeredAt, "올린 때는 반드시 있어야 합니다");
        requireText(registeredBy, "registeredBy", "올린 사람", MAX_NO_LENGTH);
        requireText(request.packId(), "packId", "Pack 의 식별자", MAX_NO_LENGTH);
        requireText(request.documentType(), "documentType", "문서 유형", 200);
        requireNo(request.documentNo(), "documentNo", "문서 번호");
        requireText(request.title(), "title", "제목", MAX_TITLE_LENGTH);
        requireNo(request.revisionNo(), "revisionNo", "개정 번호");
        requireText(request.fileName(), "file", "파일의 이름", 255);
        if (request.validFrom() == null) {
            throw new DocumentRejectedException("INVALID_DOCUMENT", "validFrom", "유효 시작일이 없습니다. validFrom 에 그 개정이 유효해지는"
                    + " 날짜를 2026-03-01 과 같이 넣어 다시 보내세요.");
        }
        if (content.length == 0) {
            throw new DocumentRejectedException("INVALID_DOCUMENT", "file", "올린 파일이 비어 있습니다. 원문 파일을 다시 골라 올리세요.");
        }
        String id = idOf(request.packId(), request.documentType(), request.documentNo());
        String sha256 = sha256(content);
        // 열쇠는 제품이 짓는다: 문서와 개정에서 나온 글자와 원문의 지문. 올린 파일의 이름을 쓰지 않는다.
        String key = sha256((id + "\n" + request.revisionNo()).getBytes(StandardCharsets.UTF_8)).substring(0, 32) + "/" + sha256;
        Instant at = registeredAt.truncatedTo(ChronoUnit.MICROS);
        // 원문에서 글자를 뽑아 조각으로 나눈다 (기능 6-3). 뽑지 못해도 원문은 받는다: 그렇다고 적는다.
        TextExtraction extraction = TextExtractor.extract(content, request.fileName());
        // 받을 수 있는지를 먼저 본다 (원문을 두기 전에). 그 뒤의 넣기에서 다시 본다: 그 사이에 다른 요청이 넣었을 수 있다.
        this.transaction.executeWithoutResult(status -> check(id, request));
        this.store.put(key, content);
        try {
            return this.transaction.execute(status -> {
                // 같은 문서에 개정을 넣는 일을 하나씩 한다.
                this.jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {
                }, "document:" + id);
                check(id, request);
                boolean created = this.jdbc.update("insert into document (id, pack_id, document_type, document_no, title, created_at,"
                        + " created_by) values (?, ?, ?, ?, ?, ?, ?) on conflict (id) do nothing", id, request.packId(),
                        request.documentType(), request.documentNo(), request.title(), utc(at), registeredBy) == 1;
                if (!created) {
                    this.jdbc.update("update document set title = ? where id = ?", request.title(), id);
                }
                this.jdbc.update("insert into document_revision (document_id, revision_no, valid_from, status, store_kind, storage_key,"
                        + " sha256, size_bytes, media_type, file_name, registered_at, registered_by, extraction, extraction_reason, title)"
                        + " values (?, ?, ?, 'DRAFT', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", id, request.revisionNo(), request.validFrom(),
                        this.store.kind(), key, sha256, (long) content.length, request.mediaType(), request.fileName(), utc(at),
                        registeredBy, extraction.outcome().name(), extraction.reason(), request.title());
                List<Object[]> rows = new ArrayList<>();
                for (DocumentFragment fragment : extraction.fragments()) {
                    rows.add(new Object[] { id, request.revisionNo(), fragment.seq(), fragment.kind().name(), fragment.pageNo(),
                            fragment.locator(), fragment.text() });
                }
                this.jdbc.batchUpdate("insert into document_fragment (document_id, revision_no, seq, kind, page_no, locator, text)"
                        + " values (?, ?, ?, ?, ?, ?, ?)", rows);
                return new Registered(document(id).orElseThrow(), revision(id, request.revisionNo()).orElseThrow(), created);
            });
        }
        catch (RuntimeException e) {
            // 등록하지 못했다: 둔 원문을 치운다. 치우지 못해도 등록의 실패를 덮지 않는다.
            try {
                this.store.remove(key);
            }
            catch (RuntimeException again) {
                e.addSuppressed(again);
            }
            throw e;
        }
    }

    /** 그 개정을 받을 수 있는가: 같은 번호나 같은 날의 개정이 없고, 유효 시작일이 앞의 개정들보다 뒤다. */
    private void check(String id, NewRevision request) {
        List<DocumentRevision> existing = revisions(id);
        for (DocumentRevision one : existing) {
            if (one.revisionNo().equals(request.revisionNo())) {
                throw new DocumentRejectedException("DOCUMENT_REVISION_EXISTS", "revisionNo", "이 문서에 개정 번호 " + request.revisionNo()
                        + " 이(가) 이미 있습니다 (거둔 개정의 번호도 다시 쓰지 않습니다). 다른 개정 번호로 올리세요.");
            }
            if (one.status() == DocumentRevision.Status.WITHDRAWN) {
                continue;
            }
            if (one.validFrom().equals(request.validFrom())) {
                throw new DocumentRejectedException("DOCUMENT_REVISION_EXISTS", "validFrom", "이 문서에 유효 시작일이 " + request.validFrom()
                        + " 인 개정 (" + one.revisionNo() + ")이 이미 있습니다. 그 개정을 거두거나 다른 날짜로 올리세요.");
            }
            if (one.validFrom().isAfter(request.validFrom())) {
                throw new DocumentRejectedException("INVALID_DOCUMENT", "validFrom", "유효 시작일 " + request.validFrom() + " 이(가) 이 문서의"
                        + " 앞의 개정 (" + one.revisionNo() + ", " + one.validFrom() + ")보다 앞입니다. 개정은 유효 시작일의 차례로 올립니다:"
                        + " 그 뒤의 날짜로 올리세요.");
            }
        }
    }

    /**
     * 초안인 개정을 거둔다. 원문은 남는다 (지우지 않는다).
     *
     * @throws DocumentRejectedException 그런 개정이 없거나 초안이 아닐 때
     */
    public DocumentRevision withdraw(String documentId, String revisionNo, Instant withdrawnAt, String withdrawnBy) {
        Objects.requireNonNull(withdrawnAt, "거둔 때는 반드시 있어야 합니다");
        return this.transaction.execute(status -> {
            DocumentRevision found = locked(documentId, revisionNo);
            if (found.status() != DocumentRevision.Status.DRAFT) {
                throw new DocumentRejectedException("DOCUMENT_REVISION_NOT_DRAFT", "revisionNo", "개정 " + revisionNo
                        + " 은(는) 초안이 아닙니다 (지금: " + found.status() + "). 초안인 개정만 거둡니다. 확정한 개정은 고치지 않습니다:"
                        + " 새 개정을 올리세요.");
            }
            this.jdbc.update("update document_revision set status = 'WITHDRAWN', withdrawn_at = ?, withdrawn_by = ? where document_id = ?"
                    + " and revision_no = ?", utc(withdrawnAt.truncatedTo(ChronoUnit.MICROS)), withdrawnBy, documentId, revisionNo);
            return revision(documentId, revisionNo).orElseThrow();
        });
    }

    /**
     * 초안인 개정을 확정으로 적는다: 부르는 쪽이 확정된 연결을 판으로 넘긴 뒤에 부른다 (D3 8-1절, D2 AD-595).
     *
     * @param inputSourceId 넘긴 판의 입력 자료
     * @param editionNo 그 판의 번호
     * @throws DocumentRejectedException 그런 개정이 없거나 초안이 아닐 때
     */
    public DocumentRevision confirmed(String documentId, String revisionNo, String inputSourceId, int editionNo, Instant confirmedAt,
            String confirmedBy) {
        Objects.requireNonNull(inputSourceId, "넘긴 판의 입력 자료는 반드시 있어야 합니다");
        Objects.requireNonNull(confirmedAt, "확정한 때는 반드시 있어야 합니다");
        return this.transaction.execute(status -> {
            DocumentRevision found = locked(documentId, revisionNo);
            if (found.status() != DocumentRevision.Status.DRAFT) {
                throw new DocumentRejectedException("DOCUMENT_REVISION_NOT_DRAFT", "revisionNo", "개정 " + revisionNo
                        + " 은(는) 초안이 아닙니다 (지금: " + found.status() + "). 초안인 개정만 확정합니다.");
            }
            requireInOrder(found);
            Integer pending = this.jdbc.queryForObject("select count(*) from document_link_proposal where document_id = ? and"
                    + " revision_no = ? and status = 'PROPOSED'", Integer.class, documentId, revisionNo);
            if (pending != null && pending > 0) {
                throw new DocumentRejectedException("DOCUMENT_LINKS_PENDING", "revisionNo", "확인을 기다리는 연결의 제안이 " + pending
                        + "건 남아 있습니다. 연결의 목록에서 확인하거나 물리친 뒤에 확정하세요.");
            }
            this.jdbc.update("update document_revision set status = 'CONFIRMED', confirmed_at = ?, confirmed_by = ?, input_source_id = ?,"
                    + " edition_no = ? where document_id = ? and revision_no = ?", utc(confirmedAt.truncatedTo(ChronoUnit.MICROS)),
                    confirmedBy, inputSourceId, editionNo, documentId, revisionNo);
            // 확정된 연결의 유효기간 (D3 8-1절): 이 개정이 가리키지 않는 개체의 연결은 이 개정의 유효 시작일로 끝내고 (지우지
            // 않는다), 새로 가리키는 개체의 연결은 그 날부터 연다. 이어지는 연결은 마지막 개정만 고쳐 적는다.
            java.util.TreeSet<String> now = new java.util.TreeSet<>();
            for (DocumentLinkProposal link : links(documentId, revisionNo, DocumentLinkProposal.Status.CONFIRMED)) {
                now.add(link.entityId());
            }
            java.util.TreeSet<String> open = new java.util.TreeSet<>(openLinks(documentId));
            for (String entityId : open) {
                if (now.contains(entityId)) {
                    this.jdbc.update("update document_link set last_revision_no = ? where document_id = ? and entity_id = ? and valid_to"
                            + " is null", revisionNo, documentId, entityId);
                }
                else {
                    this.jdbc.update("update document_link set valid_to = ? where document_id = ? and entity_id = ? and valid_to is null",
                            found.validFrom(), documentId, entityId);
                }
            }
            for (String entityId : now) {
                if (!open.contains(entityId)) {
                    this.jdbc.update("insert into document_link (document_id, entity_id, valid_from, first_revision_no, last_revision_no)"
                            + " values (?, ?, ?, ?, ?)", documentId, entityId, found.validFrom(), revisionNo, revisionNo);
                }
            }
            return revision(documentId, revisionNo).orElseThrow();
        });
    }

    /**
     * 그 개정을 확정해도 되는 차례인가: 그 문서에 더 뒤의 유효 시작일의 확정된 개정이 있으면 안 된다 (연결의 유효기간이
     * 거꾸로 닫힌다).
     *
     * @throws DocumentRejectedException 더 뒤의 확정된 개정이 있을 때 (DOCUMENT_REVISION_OUT_OF_ORDER)
     */
    public void requireInOrder(DocumentRevision revision) {
        List<String> later = this.jdbc.queryForList("select revision_no from document_revision where document_id = ? and status ="
                + " 'CONFIRMED' and valid_from > ? order by valid_from, revision_no collate \"C\"", String.class, revision.documentId(),
                revision.validFrom());
        if (!later.isEmpty()) {
            throw new DocumentRejectedException("DOCUMENT_REVISION_OUT_OF_ORDER", "revisionNo", "이 문서에는 더 뒤의 유효 시작일의"
                    + " 확정된 개정이 있습니다 (개정 " + later.get(0) + "). 개정은 유효 시작일의 차례로 확정합니다: 이 개정은 거두세요.");
        }
    }

    /**
     * 그 문서의 그 개정보다 앞의 확정된 개정 가운데 가장 뒤의 것. 없으면 비어 있다.
     */
    public Optional<DocumentRevision> previousConfirmed(DocumentRevision revision) {
        List<DocumentRevision> found = this.jdbc.query("select " + REVISION_COLUMNS + " from document_revision where document_id = ?"
                + " and status = 'CONFIRMED' and valid_from < ? order by valid_from desc, revision_no collate \"C\" desc limit 1",
                Documents::revisionRow, revision.documentId(), revision.validFrom());
        return found.stream().findFirst();
    }

    /**
     * 그 문서의 열린 연결 (종료일이 없는 것)이 가리키는 개체들: 마지막으로 확정한 개정이 가리키는 것이다. 식별자의 글자 코드 순.
     */
    public List<String> openLinks(String documentId) {
        return this.jdbc.queryForList("select entity_id from document_link where document_id = ? and valid_to is null order by"
                + " entity_id collate \"C\"", String.class, documentId);
    }

    /**
     * 기준 날짜에 유효한 연결이 가리키는 개체들 (시작일 포함, 종료일 제외). 식별자의 글자 코드 순.
     */
    public List<String> linkedEntities(String documentId, LocalDate asOf) {
        Objects.requireNonNull(asOf, "기준 날짜는 반드시 있어야 합니다");
        return this.jdbc.queryForList("select entity_id from document_link where document_id = ? and valid_from <= ? and (valid_to is"
                + " null or ? < valid_to) order by entity_id collate \"C\"", String.class, documentId, asOf, asOf);
    }

    private DocumentRevision locked(String documentId, String revisionNo) {
        List<DocumentRevision> found = this.jdbc.query("select " + REVISION_COLUMNS + " from document_revision where document_id = ?"
                + " and revision_no = ? for update", Documents::revisionRow, documentId, revisionNo);
        if (found.isEmpty()) {
            throw new DocumentRejectedException("DOCUMENT_REVISION_NOT_FOUND", "revisionNo", "그런 개정이 없습니다. 문서의 식별자와 개정"
                    + " 번호를 확인하세요.");
        }
        return found.get(0);
    }

    /**
     * 그 Pack 의 문서의 목록.
     *
     * @param asOf 기준 날짜. 문서마다 그 날 유효한 개정을 함께 준다
     * @param documentType 문서 유형으로 거른다. 거르지 않으면 null
     * @param text 문서 번호와 제목에서 찾을 글자 (큰 글자와 작은 글자를 가리지 않는다). 찾지 않으면 null
     */
    public DocumentPage list(String packId, LocalDate asOf, String documentType, String text, int offset, int limit) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(asOf, "기준 날짜는 반드시 있어야 합니다");
        StringBuilder where = new StringBuilder(" from document d where d.pack_id = ?");
        List<Object> arguments = new ArrayList<>();
        arguments.add(packId);
        if (documentType != null) {
            where.append(" and d.document_type = ?");
            arguments.add(documentType);
        }
        if (text != null && !text.isEmpty()) {
            // 찾는 글자의 % 와 _ 는 글자 그대로 찾는다.
            where.append(" and (lower(d.document_no) like ? escape '\\' or lower(d.title) like ? escape '\\')");
            String pattern = "%" + text.toLowerCase(java.util.Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            arguments.add(pattern);
            arguments.add(pattern);
        }
        Integer total = this.jdbc.queryForObject("select count(*)" + where, Integer.class, arguments.toArray());
        List<Object> paged = new ArrayList<>(arguments);
        paged.add(limit);
        paged.add(offset);
        List<Document> documents = this.jdbc.query("select d.id, d.pack_id, d.document_type, d.document_no, d.title, d.created_at,"
                + " d.created_by" + where + " order by d.document_no collate \"C\", d.id collate \"C\" limit ? offset ?",
                Documents::documentRow, paged.toArray());
        List<DocumentView> views = new ArrayList<>();
        for (Document document : documents) {
            views.add(view(document, asOf));
        }
        return new DocumentPage(total == null ? 0 : total, views);
    }

    /** 검색에서 맞은 조각 하나: 어느 문서의 어느 개정의 어느 조각인가. 제목은 그 개정의 것이다. */
    public record SearchHit(Document document, String revisionNo, String revisionTitle, DocumentFragment fragment) {
    }

    /** 검색의 한 쪽. 순서는 문서 번호의 글자 코드 순, 같으면 문서의 식별자, 그 안은 조각의 차례다. */
    public record SearchPage(int total, List<SearchHit> hits) {

        public SearchPage {
            hits = List.copyOf(hits);
        }
    }

    /** 영어의 큰 글자만 작은 글자로 바꾼다: 저장소의 "C" 순서의 lower 와 같다 (설정에 따라 결과가 달라지지 않는다). */
    public static String lowerAscii(String text) {
        StringBuilder lowered = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            lowered.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
        }
        return lowered.toString();
    }

    /**
     * 조각의 글에서 글자로 찾는다 (기능 6-6). 기준 날짜에 유효한 개정의 조각만 본다. 영어의 큰 글자와 작은 글자를 가리지
     * 않고, 그 밖의 글자는 적힌 그대로 견준다. 점수로 줄 세우지 않는다: 같은 입력에 같은 순서다.
     *
     * @param text 찾을 글자. 비어 있으면 안 된다
     * @param documentType 문서 유형으로 거른다. 거르지 않으면 null
     */
    public SearchPage search(String packId, LocalDate asOf, String documentType, String text, int offset, int limit) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(asOf, "기준 날짜는 반드시 있어야 합니다");
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("찾을 글자는 반드시 있어야 합니다");
        }
        // 기준 날짜에 유효한 개정: 유효 시작일이 그 날과 같거나 앞인 확정된 개정 가운데 가장 뒤의 것 (시작일 포함).
        StringBuilder from = new StringBuilder(" from document d join document_revision r on r.document_id = d.id and r.status ="
                + " 'CONFIRMED' and r.valid_from <= ? and not exists (select 1 from document_revision n where n.document_id = d.id and"
                + " n.status = 'CONFIRMED' and n.valid_from <= ? and n.valid_from > r.valid_from) join document_fragment f on"
                + " f.document_id = r.document_id and f.revision_no = r.revision_no where d.pack_id = ? and"
                + " position(? in lower(f.text collate \"C\")) > 0");
        // 조각의 글은 한 꼴 (NFC)로 적혀 있다: 찾을 글자도 맞춘다.
        List<Object> arguments = new ArrayList<>(List.of(asOf, asOf, packId,
                lowerAscii(java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFC))));
        if (documentType != null) {
            from.append(" and d.document_type = ?");
            arguments.add(documentType);
        }
        Integer total = this.jdbc.queryForObject("select count(*)" + from, Integer.class, arguments.toArray());
        List<Object> paged = new ArrayList<>(arguments);
        paged.add(limit);
        paged.add(offset);
        List<SearchHit> hits = this.jdbc.query("select d.id, d.pack_id, d.document_type, d.document_no, d.title, d.created_at, d.created_by,"
                + " r.revision_no, r.title as revision_title, f.seq, f.kind, f.page_no, f.locator, f.text" + from + " order by d.document_no collate \"C\","
                + " d.id collate \"C\", f.seq limit ? offset ?",
                (row, index) -> new SearchHit(documentRow(row, index), row.getString("revision_no"), row.getString("revision_title"),
                        fragmentRow(row, index)), paged.toArray());
        return new SearchPage(total == null ? 0 : total, hits);
    }

    // ── 조각의 벡터와 뜻으로 찾기 (기능 6-9) ─────────────────────────────────

    /** 벡터를 만들 조각 하나. */
    public record EmbeddingTarget(String documentId, String revisionNo, int seq, String text) {
    }

    /**
     * 벡터가 없는 조각.
     *
     * @param total 그 모델로 만든 벡터가 없는 조각의 수 (모두)
     * @param targets 그 가운데 앞의 것들. 문서의 식별자, 개정 번호, 조각의 차례의 순이다
     */
    public record EmbeddingBacklog(int total, List<EmbeddingTarget> targets) {

        public EmbeddingBacklog {
            targets = List.copyOf(targets);
        }
    }

    /**
     * 그 Pack 의 확정한 개정의 조각 가운데 그 모델로 만든 벡터가 없는 것 (D2 AD-612). 글이 빈 조각은 세지 않는다.
     *
     * @param limit 돌려줄 조각의 수의 한도
     */
    public EmbeddingBacklog embeddingBacklog(String packId, String modelName, int limit) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(modelName, "모델의 이름은 반드시 있어야 합니다");
        String from = " from document d join document_revision r on r.document_id = d.id and r.status = 'CONFIRMED' join"
                + " document_fragment f on f.document_id = r.document_id and f.revision_no = r.revision_no where d.pack_id = ? and"
                + " f.text ~ '\\S' and not exists (select 1 from document_embedding e where e.document_id = f.document_id and"
                + " e.revision_no = f.revision_no and e.seq = f.seq and e.model_name = ?)";
        Integer total = this.jdbc.queryForObject("select count(*)" + from, Integer.class, packId, modelName);
        List<EmbeddingTarget> targets = this.jdbc.query("select f.document_id, f.revision_no, f.seq, f.text" + from
                + " order by f.document_id collate \"C\", f.revision_no collate \"C\", f.seq limit ?",
                (row, index) -> new EmbeddingTarget(row.getString("document_id"), row.getString("revision_no"), row.getInt("seq"),
                        row.getString("text")),
                packId, modelName, limit);
        return new EmbeddingBacklog(total == null ? 0 : total, targets);
    }

    /**
     * 조각의 벡터를 적는다. 이미 그 모델의 벡터가 있는 조각은 건드리지 않는다 (둘이 함께 청했을 때).
     *
     * @param vectors 조각마다의 벡터. targets 와 같은 차례, 같은 수다
     * @return 새로 적은 수
     */
    public int saveEmbeddings(String modelName, List<EmbeddingTarget> targets, List<float[]> vectors, Instant embeddedAt) {
        Objects.requireNonNull(embeddedAt, "만든 때는 반드시 있어야 합니다");
        if (targets.size() != vectors.size()) {
            throw new IllegalArgumentException("조각의 수와 벡터의 수가 다릅니다.");
        }
        return this.transaction.execute(status -> {
            int saved = 0;
            for (int i = 0; i < targets.size(); i++) {
                EmbeddingTarget target = targets.get(i);
                saved += this.jdbc.update("insert into document_embedding (document_id, revision_no, seq, model_name, embedding,"
                        + " embedded_at) values (?, ?, ?, ?, ?::vector, ?) on conflict do nothing", target.documentId(),
                        target.revisionNo(), target.seq(), modelName, vectorLiteral(vectors.get(i)),
                        utc(embeddedAt.truncatedTo(ChronoUnit.MICROS)));
            }
            return saved;
        });
    }

    /** pgvector 가 읽는 꼴의 글: [1.0,0.5]. 수가 아닌 값 (NaN, 무한)은 받지 않는다. */
    static String vectorLiteral(float[] vector) {
        if (vector.length == 0) {
            throw new IllegalArgumentException("벡터가 비어 있습니다.");
        }
        StringBuilder text = new StringBuilder("[");
        for (int i = 0; i < vector.length; i++) {
            if (!Float.isFinite(vector[i])) {
                throw new IllegalArgumentException("벡터에 수가 아닌 값이 있습니다.");
            }
            text.append(i == 0 ? "" : ",").append(vector[i]);
        }
        return text.append(']').toString();
    }

    /**
     * 뜻으로 찾은 것 하나.
     *
     * @param score 가까움: 1 에서 코사인 거리를 뺀 것. 1 이 가장 가깝다
     */
    public record SemanticHit(SearchHit hit, double score) {
    }

    /**
     * 뜻으로 찾은 것의 한 쪽.
     *
     * @param total 견준 조각의 수 (기준 날짜에 유효한 개정의, 그 모델의 벡터가 있는 조각)
     * @param notEmbedded 그 모델의 벡터가 없어 견주지 못한 조각의 수
     */
    public record SemanticPage(int total, int notEmbedded, List<SemanticHit> hits) {

        public SemanticPage {
            hits = List.copyOf(hits);
        }
    }

    /**
     * 뜻으로 찾는다 (기능 6-9, D2 AD-612): 기준 날짜에 유효한 개정의 조각 가운데 물음의 벡터와 가까운 것. 색인 없이 모두
     * 견준다 (코사인 거리). 같은 모델의, 물음과 같은 차원의 벡터끼리만 견준다. 순서는 가까운 차례, 같으면 문서 번호, 문서의
     * 식별자, 조각의 차례다: 같은 자료와 같은 물음의 벡터에는 같은 순서다.
     *
     * @param query 물음의 벡터. 길이가 0 이 아니어야 한다
     * @param documentType 문서 유형으로 거른다. 거르지 않으면 null
     */
    public SemanticPage searchSemantic(String packId, LocalDate asOf, String documentType, float[] query, String modelName, int offset,
            int limit) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(asOf, "기준 날짜는 반드시 있어야 합니다");
        String vector = vectorLiteral(query);
        StringBuilder effective = new StringBuilder(" from document d join document_revision r on r.document_id = d.id and r.status ="
                + " 'CONFIRMED' and r.valid_from <= ? and not exists (select 1 from document_revision n where n.document_id = d.id and"
                + " n.status = 'CONFIRMED' and n.valid_from <= ? and n.valid_from > r.valid_from) join document_fragment f on"
                + " f.document_id = r.document_id and f.revision_no = r.revision_no");
        // 길이가 0 인 벡터는 코사인 거리가 없다: 견주지 않는다.
        String embedded = " join document_embedding e on e.document_id = f.document_id and e.revision_no = f.revision_no and"
                + " e.seq = f.seq and e.model_name = ? and vector_dims(e.embedding) = ? and vector_norm(e.embedding) > 0";
        StringBuilder where = new StringBuilder(" where d.pack_id = ?");
        List<Object> filter = new ArrayList<>(List.of(packId));
        if (documentType != null) {
            where.append(" and d.document_type = ?");
            filter.add(documentType);
        }
        List<Object> counted = new ArrayList<>(List.of(asOf, asOf, modelName, query.length));
        counted.addAll(filter);
        Integer total = this.jdbc.queryForObject("select count(*)" + effective + embedded + where, Integer.class, counted.toArray());
        List<Object> all = new ArrayList<>(List.of(asOf, asOf));
        all.addAll(filter);
        Integer fragments = this.jdbc.queryForObject("select count(*)" + effective + where + " and f.text ~ '\\S'", Integer.class,
                all.toArray());
        List<Object> paged = new ArrayList<>();
        paged.add(vector);
        paged.addAll(counted);
        paged.add(limit);
        paged.add(offset);
        List<SemanticHit> hits = this.jdbc.query("select d.id, d.pack_id, d.document_type, d.document_no, d.title, d.created_at,"
                + " d.created_by, r.revision_no, r.title as revision_title, f.seq, f.kind, f.page_no, f.locator, f.text,"
                + " e.embedding <=> ?::vector as distance" + effective + embedded + where
                + " order by distance, d.document_no collate \"C\", d.id collate \"C\", f.seq limit ? offset ?",
                (row, index) -> new SemanticHit(new SearchHit(documentRow(row, index), row.getString("revision_no"),
                        row.getString("revision_title"), fragmentRow(row, index)), 1 - row.getDouble("distance")),
                paged.toArray());
        int compared = total == null ? 0 : total;
        return new SemanticPage(compared, Math.max(0, (fragments == null ? 0 : fragments) - compared), hits);
    }

    /** 문서 하나를 기준 날짜로 본 것. 없으면 비어 있다. */
    public Optional<DocumentView> find(String documentId, LocalDate asOf) {
        Objects.requireNonNull(asOf, "기준 날짜는 반드시 있어야 합니다");
        return document(documentId).map(document -> view(document, asOf));
    }

    private DocumentView view(Document document, LocalDate asOf) {
        List<DocumentRevision> revisions = revisions(document.id());
        DocumentRevision effective = null;
        for (DocumentRevision one : revisions) {
            // 유효 시작일은 포함한다. 차례가 유효 시작일의 순이라 뒤의 것이 이긴다.
            if (one.status() == DocumentRevision.Status.CONFIRMED && !one.validFrom().isAfter(asOf)) {
                effective = one;
            }
        }
        java.util.Map<String, Integer> counts = new java.util.TreeMap<>();
        this.jdbc.query("select revision_no, count(*) as fragments from document_fragment where document_id = ? group by revision_no",
                row -> {
                    counts.put(row.getString("revision_no"), row.getInt("fragments"));
                }, document.id());
        return new DocumentView(document, effective, revisions, counts);
    }

    /**
     * 그 개정의 원문.
     *
     * @return 보관한 원문. 원문이 없거나 지문이 적어 둔 것과 다르면 비어 있다 (내용을 주지 않는다)
     * @throws DocumentRejectedException 그런 개정이 없을 때
     */
    public Optional<byte[]> original(String documentId, String revisionNo) {
        DocumentRevision found = revision(documentId, revisionNo)
            .orElseThrow(() -> new DocumentRejectedException("DOCUMENT_REVISION_NOT_FOUND", "revisionNo", "그런 개정이 없습니다. 문서의"
                    + " 식별자와 개정 번호를 확인하세요."));
        return this.store.get(found.storageKey()).filter(content -> sha256(content).equals(found.sha256()));
    }

    /**
     * 그 문서의 개정 가운데 보관한 원문 파일이 없는 것의 개정 번호들 (기능 6-1. D2 AD-614). 파일이 있는지만 본다: 내용의
     * 지문은 내려받을 때 본다. 순서는 개정의 차례다. 그런 문서가 없으면 비어 있다.
     */
    public List<String> revisionsWithoutOriginal(String documentId) {
        List<String> missing = new ArrayList<>();
        for (DocumentRevision revision : revisions(documentId)) {
            if (!this.store.exists(revision.storageKey())) {
                missing.add(revision.revisionNo());
            }
        }
        return missing;
    }

    // ── Pack 의 선언 (D6 9-1절) ──────────────────────────────────────────────

    /**
     * 그 Pack 의 문서 통합의 선언의 글을 적어 둔다. 앞의 것을 바꾼다. 글은 읽히는 것이어야 한다 (부르는 쪽이 읽어 보고 준다).
     */
    public void saveBinding(String packId, String packVersion, String declaration, Instant readAt) {
        Objects.requireNonNull(declaration, "선언의 글은 반드시 있어야 합니다");
        this.jdbc.update("insert into document_binding (pack_id, pack_version, declaration, read_at) values (?, ?, ?, ?)"
                + " on conflict (pack_id) do update set pack_version = excluded.pack_version, declaration = excluded.declaration,"
                + " read_at = excluded.read_at", packId, packVersion, declaration, utc(readAt.truncatedTo(ChronoUnit.MICROS)));
    }

    /** 그 Pack 의 선언을 지운다 (Pack 에 선언 파일이 없어졌다). 없으면 아무 일도 없다. */
    public void removeBinding(String packId) {
        this.jdbc.update("delete from document_binding where pack_id = ?", packId);
    }

    /** 그 Pack 의 선언들. 선언이 없으면 비어 있다. 문서 유형의 글자 코드 순이다. */
    public List<DocumentBinding> bindings(String packId) {
        List<String> stored = this.jdbc.queryForList("select declaration from document_binding where pack_id = ?", String.class, packId);
        return stored.isEmpty() ? List.of() : BindingReader.read(stored.get(0), packId);
    }

    // ── 연결의 제안 (기능 6-4) ───────────────────────────────────────────────

    /**
     * 그 개정의 조각에서 후보를 찾아 제안으로 적는다. 식별자와 이름의 일치로 개체 하나가 정해진 것은 자동으로 확정한다
     * (D2 AD-596). 같은 값의 개체가 여럿이면 제안으로 두고 사람이 고른다. 이미 제안이 있는 개정에는 하지 않는다.
     *
     * @param candidates 찾을 값들: 그 개정의 유효 시작일에 유효한 개체의 키와 속성 값. 부르는 쪽이 엔진에서 읽어 준다
     * @return 적은 제안의 수
     * @throws DocumentRejectedException 그런 개정이 없거나 초안이 아닐 때
     */
    public int proposeLinks(String documentId, String revisionNo, List<LinkMatcher.Candidate> candidates, Instant proposedAt) {
        Objects.requireNonNull(proposedAt, "제안한 때는 반드시 있어야 합니다");
        return this.transaction.execute(status -> {
            DocumentRevision revision = locked(documentId, revisionNo);
            requireDraft(revision);
            Integer existing = this.jdbc.queryForObject("select count(*) from document_link_proposal where document_id = ? and"
                    + " revision_no = ?", Integer.class, documentId, revisionNo);
            if (existing != null && existing > 0) {
                return 0;
            }
            List<DocumentFragment> all = this.jdbc.query("select seq, kind, page_no, locator, text from document_fragment where"
                    + " document_id = ? and revision_no = ? order by seq", Documents::fragmentRow, documentId, revisionNo);
            List<LinkMatcher.Match> matches = LinkMatcher.match(all, candidates);
            int no = 0;
            for (LinkMatcher.Match match : matches) {
                no++;
                boolean settled = match.entityId() != null;
                this.jdbc.update("insert into document_link_proposal (document_id, revision_no, proposal_no, entity_id, candidates,"
                        + " fragment_seq, char_start, char_end, matched_text, method, matched_attribute, confidence, status, decided_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)", documentId, revisionNo, no, match.entityId(),
                        settled ? null : String.join("\n", match.candidates()), match.fragmentSeq(), match.start(), match.end(),
                        match.matchedText(), match.method().name(), match.attribute(), settled ? "CONFIRMED" : "PROPOSED",
                        settled ? utc(proposedAt.truncatedTo(ChronoUnit.MICROS)) : null);
            }
            return no;
        });
    }

    /**
     * 모델의 제안을 적는다 (기능 6-11, D2 AD-611). 제안의 상태로만 적는다: 자동으로 확정하지 않는다. 초안인 개정에서만 한다.
     * 이미 그 개정에 있는 개체 (확정한 것, 앞서 제안된 것, 물리친 것, 정하지 못한 제안의 후보)는 다시 넣지 않는다. 준 것
     * 가운데 같은 개체가 여럿이면 앞의 것만 넣는다.
     *
     * @param suggested 받은 제안. 준 차례로 적는다
     * @return 넣지 않은 수 (이미 있는 개체)
     * @throws DocumentRejectedException 그런 개정이 없거나 초안이 아닐 때
     */
    public int suggestLinks(String documentId, String revisionNo, List<LinkSuggestions.Suggested> suggested, String modelName) {
        Objects.requireNonNull(modelName, "모델의 이름은 반드시 있어야 합니다");
        return this.transaction.execute(status -> {
            requireDraft(locked(documentId, revisionNo));
            java.util.Set<String> present = new java.util.HashSet<>();
            for (DocumentLinkProposal existing : this.jdbc.query("select * from document_link_proposal where document_id = ? and"
                    + " revision_no = ?", Documents::proposalRow, documentId, revisionNo)) {
                if (existing.entityId() != null) {
                    present.add(existing.entityId());
                }
                present.addAll(existing.candidates());
            }
            Integer last = this.jdbc.queryForObject("select coalesce(max(proposal_no), 0) from document_link_proposal where"
                    + " document_id = ? and revision_no = ?", Integer.class, documentId, revisionNo);
            int no = last == null ? 0 : last;
            int skipped = 0;
            for (LinkSuggestions.Suggested one : suggested) {
                if (!present.add(one.entityId())) {
                    skipped++;
                    continue;
                }
                no++;
                this.jdbc.update("insert into document_link_proposal (document_id, revision_no, proposal_no, entity_id, fragment_seq,"
                        + " char_start, char_end, matched_text, method, confidence, model_name, status) values (?, ?, ?, ?, ?, ?, ?, ?,"
                        + " 'MODEL', ?, ?, 'PROPOSED')", documentId, revisionNo, no, one.entityId(), one.fragmentSeq(), one.start(),
                        one.end(), one.evidence(), one.confidence(), modelName);
            }
            return skipped;
        });
    }

    /** 그 개정의 조각 모두. 순서는 조각의 차례다. 그런 개정이 없으면 비어 있다. */
    public List<DocumentFragment> allFragments(String documentId, String revisionNo) {
        return this.jdbc.query("select seq, kind, page_no, locator, text from document_fragment where document_id = ? and"
                + " revision_no = ? order by seq", Documents::fragmentRow, documentId, revisionNo);
    }

    /**
     * 그 개정의 연결의 제안. 순서는 제안의 차례다.
     *
     * @param status 그 상태의 것만. 모두면 null
     * @throws DocumentRejectedException 그런 개정이 없을 때
     */
    public List<DocumentLinkProposal> links(String documentId, String revisionNo, DocumentLinkProposal.Status status) {
        if (revision(documentId, revisionNo).isEmpty()) {
            throw new DocumentRejectedException("DOCUMENT_REVISION_NOT_FOUND", "revisionNo", "그런 개정이 없습니다. 문서의 식별자와 개정"
                    + " 번호를 확인하세요.");
        }
        return this.jdbc.query("select proposal_no, entity_id, candidates, fragment_seq, char_start, char_end, matched_text, method,"
                + " matched_attribute, confidence, model_name, status, decided_at, decided_by, comment from document_link_proposal"
                + " where document_id = ? and revision_no = ? and (?::text is null or status = ?) order by proposal_no",
                Documents::proposalRow, documentId, revisionNo, status == null ? null : status.name(), status == null ? null : status.name());
    }

    /**
     * 제안 하나를 확인하거나 물리친다. 초안인 개정에서만 한다.
     *
     * @param confirm 확인하는가 (아니면 물리친다)
     * @param chosenEntityId 후보가 여럿이던 제안을 확인할 때 고른 개체. 후보 가운데 하나여야 한다. 그 밖에는 null
     * @throws DocumentRejectedException 그런 제안이 없거나, 개정이 초안이 아니거나, 고른 개체가 후보가 아니거나, 그 개체를 이
     *         개정에서 이미 확정했을 때
     */
    public DocumentLinkProposal decide(String documentId, String revisionNo, int proposalNo, boolean confirm, String chosenEntityId,
            String comment, Instant decidedAt, String decidedBy) {
        Objects.requireNonNull(decidedAt, "판정한 때는 반드시 있어야 합니다");
        return this.transaction.execute(status -> {
            requireDraft(locked(documentId, revisionNo));
            DocumentLinkProposal found = links(documentId, revisionNo, null).stream().filter(one -> one.proposalNo() == proposalNo).findFirst()
                .orElseThrow(() -> new DocumentRejectedException("DOCUMENT_LINK_NOT_FOUND", "proposalNo", "그런 제안이 없습니다. 연결의"
                        + " 목록에서 차례를 확인하세요."));
            // 후보가 여럿이던 제안은 확인할 때마다 고른 개체를 받는다 (앞에 고른 것을 다시 쓰지 않는다). 물리치면 고른 것을 비운다.
            boolean ambiguous = !found.candidates().isEmpty();
            String entityId = ambiguous ? null : found.entityId();
            if (confirm && ambiguous) {
                if (chosenEntityId == null || !found.candidates().contains(chosenEntityId)) {
                    throw new DocumentRejectedException("INVALID_DOCUMENT_LINK", "entityId", "이 제안은 같은 값을 가진 개체가 여럿입니다."
                            + " entityId 에 후보 가운데 하나를 골라 넣어 다시 보내세요.");
                }
                entityId = chosenEntityId;
            }
            else if (confirm && chosenEntityId != null && !chosenEntityId.equals(entityId)) {
                throw new DocumentRejectedException("INVALID_DOCUMENT_LINK", "entityId", "이 제안의 개체는 정해져 있습니다. entityId 를"
                        + " 빼고 다시 보내세요. 다른 개체를 이으려면 이 제안을 물리치고 그 개체를 손으로 더하세요.");
            }
            if (confirm) {
                requireNotConfirmed(documentId, revisionNo, entityId, proposalNo);
            }
            this.jdbc.update("update document_link_proposal set status = ?, entity_id = ?, decided_at = ?, decided_by = ?, comment = ?"
                    + " where document_id = ? and revision_no = ? and proposal_no = ?", confirm ? "CONFIRMED" : "REJECTED",
                    entityId, utc(decidedAt.truncatedTo(ChronoUnit.MICROS)), decidedBy, comment, documentId,
                    revisionNo, proposalNo);
            return links(documentId, revisionNo, null).stream().filter(one -> one.proposalNo() == proposalNo).findFirst().orElseThrow();
        });
    }

    /**
     * 제안에 없는 연결을 손으로 더한다 (확정으로 들어간다). 초안인 개정에서만 한다. 그 개체가 있는지와 가리킬 수 있는 유형인지는
     * 부르는 쪽이 본다.
     *
     * @throws DocumentRejectedException 개정이 초안이 아니거나 그 개체를 이 개정에서 이미 확정했을 때
     */
    public DocumentLinkProposal addLink(String documentId, String revisionNo, String entityId, String comment, Instant addedAt,
            String addedBy) {
        Objects.requireNonNull(entityId, "개체의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(addedAt, "더한 때는 반드시 있어야 합니다");
        return this.transaction.execute(status -> {
            requireDraft(locked(documentId, revisionNo));
            requireNotConfirmed(documentId, revisionNo, entityId, 0);
            Integer next = this.jdbc.queryForObject("select coalesce(max(proposal_no), 0) + 1 from document_link_proposal where"
                    + " document_id = ? and revision_no = ?", Integer.class, documentId, revisionNo);
            this.jdbc.update("insert into document_link_proposal (document_id, revision_no, proposal_no, entity_id, method, confidence,"
                    + " status, decided_at, decided_by, comment) values (?, ?, ?, ?, 'MANUAL', 1, 'CONFIRMED', ?, ?, ?)", documentId,
                    revisionNo, next, entityId, utc(addedAt.truncatedTo(ChronoUnit.MICROS)), addedBy, comment);
            int proposalNo = next == null ? 1 : next;
            return links(documentId, revisionNo, null).stream().filter(one -> one.proposalNo() == proposalNo).findFirst().orElseThrow();
        });
    }

    private void requireNotConfirmed(String documentId, String revisionNo, String entityId, int exceptProposalNo) {
        Integer same = this.jdbc.queryForObject("select count(*) from document_link_proposal where document_id = ? and revision_no = ?"
                + " and entity_id = ? and status = 'CONFIRMED' and proposal_no <> ?", Integer.class, documentId, revisionNo, entityId,
                exceptProposalNo);
        if (same != null && same > 0) {
            throw new DocumentRejectedException("DOCUMENT_LINK_EXISTS", "entityId", "이 개정은 그 개체를 이미 가리키고 있습니다 (확정된"
                    + " 연결이 있습니다). 두 번 잇지 않습니다.");
        }
    }

    private static void requireDraft(DocumentRevision revision) {
        if (revision.status() != DocumentRevision.Status.DRAFT) {
            throw new DocumentRejectedException("DOCUMENT_REVISION_NOT_DRAFT", "revisionNo", "개정 " + revision.revisionNo()
                    + " 은(는) 초안이 아닙니다 (지금: " + revision.status() + "). 연결은 초안인 개정에서만 고칩니다. 확정한 개정은"
                    + " 고치지 않습니다: 새 개정을 올리세요.");
        }
    }

    private static DocumentFragment fragmentRow(ResultSet row, int index) throws SQLException {
        int page = row.getInt("page_no");
        Integer pageNo = row.wasNull() ? null : page;
        return new DocumentFragment(row.getInt("seq"), DocumentFragment.Kind.valueOf(row.getString("kind")), pageNo, row.getString("locator"),
                row.getString("text"));
    }

    private static DocumentLinkProposal proposalRow(ResultSet row, int index) throws SQLException {
        String candidates = row.getString("candidates");
        OffsetDateTime decidedAt = row.getObject("decided_at", OffsetDateTime.class);
        return new DocumentLinkProposal(row.getInt("proposal_no"), row.getString("entity_id"),
                candidates == null || candidates.isEmpty() ? List.of() : List.of(candidates.split("\n")), nullable(row, "fragment_seq"),
                nullable(row, "char_start"), nullable(row, "char_end"), row.getString("matched_text"),
                DocumentLinkProposal.Method.valueOf(row.getString("method")), row.getString("matched_attribute"),
                row.getBigDecimal("confidence"), row.getString("model_name"), DocumentLinkProposal.Status.valueOf(row.getString("status")),
                decidedAt == null ? null : decidedAt.toInstant(), row.getString("decided_by"), row.getString("comment"));
    }

    private static Integer nullable(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }

    /** 조각의 목록의 한 쪽. 순서는 조각의 차례다. */
    public record FragmentPage(int total, List<DocumentFragment> fragments) {

        public FragmentPage {
            fragments = List.copyOf(fragments);
        }
    }

    /**
     * 그 개정의 조각. 순서는 조각의 차례 (원문에 나온 차례)다.
     *
     * @throws DocumentRejectedException 그런 개정이 없을 때
     */
    public FragmentPage fragments(String documentId, String revisionNo, int offset, int limit) {
        if (revision(documentId, revisionNo).isEmpty()) {
            throw new DocumentRejectedException("DOCUMENT_REVISION_NOT_FOUND", "revisionNo", "그런 개정이 없습니다. 문서의 식별자와 개정"
                    + " 번호를 확인하세요.");
        }
        Integer total = this.jdbc.queryForObject("select count(*) from document_fragment where document_id = ? and revision_no = ?",
                Integer.class, documentId, revisionNo);
        List<DocumentFragment> fragments = this.jdbc.query("select seq, kind, page_no, locator, text from document_fragment where"
                + " document_id = ? and revision_no = ? order by seq limit ? offset ?", (row, index) -> {
                    int page = row.getInt("page_no");
                    Integer pageNo = row.wasNull() ? null : page;
                    return new DocumentFragment(row.getInt("seq"), DocumentFragment.Kind.valueOf(row.getString("kind")), pageNo,
                            row.getString("locator"), row.getString("text"));
                }, documentId, revisionNo, limit, offset);
        return new FragmentPage(total == null ? 0 : total, fragments);
    }

    /** 그 개정. 없으면 비어 있다. */
    public Optional<DocumentRevision> revision(String documentId, String revisionNo) {
        return this.jdbc.query("select " + REVISION_COLUMNS + " from document_revision where document_id = ? and revision_no = ?",
                Documents::revisionRow, documentId, revisionNo).stream().findFirst();
    }

    private Optional<Document> document(String documentId) {
        if (documentId == null || documentId.indexOf('\u0000') >= 0) {
            return Optional.empty();
        }
        return this.jdbc.query("select id, pack_id, document_type, document_no, title, created_at, created_by from document where id = ?",
                Documents::documentRow, documentId).stream().findFirst();
    }

    private List<DocumentRevision> revisions(String documentId) {
        return this.jdbc.query("select " + REVISION_COLUMNS + " from document_revision where document_id = ? order by valid_from,"
                + " revision_no collate \"C\"", Documents::revisionRow, documentId);
    }

    private static Document documentRow(ResultSet row, int index) throws SQLException {
        return new Document(row.getString("id"), row.getString("pack_id"), row.getString("document_type"), row.getString("document_no"),
                row.getString("title"), row.getObject("created_at", OffsetDateTime.class).toInstant(), row.getString("created_by"));
    }

    private static DocumentRevision revisionRow(ResultSet row, int index) throws SQLException {
        OffsetDateTime confirmedAt = row.getObject("confirmed_at", OffsetDateTime.class);
        int editionNo = row.getInt("edition_no");
        Integer edition = row.wasNull() ? null : editionNo;
        return new DocumentRevision(row.getString("document_id"), row.getString("revision_no"), row.getObject("valid_from", LocalDate.class),
                DocumentRevision.Status.valueOf(row.getString("status")), row.getString("store_kind"), row.getString("storage_key"),
                row.getString("sha256"), row.getLong("size_bytes"), row.getString("media_type"), row.getString("file_name"),
                row.getObject("registered_at", OffsetDateTime.class).toInstant(), row.getString("registered_by"),
                confirmedAt == null ? null : confirmedAt.toInstant(), row.getString("confirmed_by"), row.getString("input_source_id"),
                edition, TextExtraction.Outcome.valueOf(row.getString("extraction")), row.getString("extraction_reason"),
                row.getString("title"));
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    /** 번호의 글자: 식별자에 들어가므로 구분자 (|)와 보이지 않는 글자를 받지 않는다. */
    private static void requireNo(String value, String field, String what) {
        requireText(value, field, what, MAX_NO_LENGTH);
        if (value.indexOf('|') >= 0 || !value.equals(value.strip())) {
            throw new DocumentRejectedException("INVALID_DOCUMENT", field, what + "에 쓸 수 없는 글자가 있습니다 (세로줄 | 이나 앞뒤의 빈칸)."
                    + " 그런 글자 없이 다시 보내세요.");
        }
    }

    private static void requireText(String value, String field, String what, int max) {
        if (value == null || value.isBlank() || value.codePointCount(0, value.length()) > max
                || value.codePoints().anyMatch(c -> c < 0x20 || c == 0x7F || (c >= 0xD800 && c <= 0xDFFF))) {
            throw new DocumentRejectedException("INVALID_DOCUMENT", field, what + "이(가) 없거나 틀렸습니다. 비어 있지 않은 " + max
                    + "자까지의 글자를 넣어 다시 보내세요 (줄바꿈 같은 보이지 않는 글자는 받지 않습니다).");
        }
    }

    static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 을 쓸 수 없습니다", e);
        }
    }
}
