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
            + " extraction, extraction_reason";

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
                        + " sha256, size_bytes, media_type, file_name, registered_at, registered_by, extraction, extraction_reason)"
                        + " values (?, ?, ?, 'DRAFT', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", id, request.revisionNo(), request.validFrom(),
                        this.store.kind(), key, sha256, (long) content.length, request.mediaType(), request.fileName(), utc(at),
                        registeredBy, extraction.outcome().name(), extraction.reason());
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
            this.jdbc.update("update document_revision set status = 'CONFIRMED', confirmed_at = ?, confirmed_by = ?, input_source_id = ?,"
                    + " edition_no = ? where document_id = ? and revision_no = ?", utc(confirmedAt.truncatedTo(ChronoUnit.MICROS)),
                    confirmedBy, inputSourceId, editionNo, documentId, revisionNo);
            return revision(documentId, revisionNo).orElseThrow();
        });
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
                edition, TextExtraction.Outcome.valueOf(row.getString("extraction")), row.getString("extraction_reason"));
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
