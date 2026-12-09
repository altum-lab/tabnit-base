package com.altumlab.tabnit.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 문서와 개정의 등록과 조회 (기능 6-1, 6-2. D3 8-1절). Pack 과 무관한 일반 시험이다: 이름과 값은 모두 지어낸 것이고, 시험마다
 * Pack 의 식별자를 달리해 서로 닿지 않는다.
 */
class DocumentsTest {

    private static final Instant AT = Instant.parse("2026-12-08T01:02:03.456789Z");

    @TempDir
    Path dir;

    private VolumeOriginalStore store;

    private Documents documents;

    @BeforeEach
    void setUp() {
        this.store = new VolumeOriginalStore(this.dir);
        this.documents = new Documents(DocumentTestDatabase.dataSource(), this.store);
    }

    private static Documents.NewRevision revision(String packId, String documentNo, String revisionNo, String validFrom) {
        return new Documents.NewRevision(packId, "절차서", documentNo, "지어낸 절차서 " + documentNo, revisionNo, LocalDate.parse(validFrom),
                documentNo + "-" + revisionNo + ".txt", "text/plain");
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void 개정을_올리면_문서가_생기고_원문이_지문과_함께_보관되며_초안이다() {
        Documents.Registered first = this.documents.register(revision("doc-reg", "PR-01", "1", "2026-02-01"), bytes("첫 개정의 글"), AT,
                "doc-writer");

        assertThat(first.documentCreated()).isTrue();
        assertThat(first.document().id()).isEqualTo("doc-reg|절차서|PR-01");
        assertThat(first.document().createdBy()).isEqualTo("doc-writer");
        DocumentRevision revision = first.revision();
        assertThat(revision.status()).isEqualTo(DocumentRevision.Status.DRAFT);
        assertThat(revision.storeKind()).isEqualTo("VOLUME");
        assertThat(revision.sha256()).isEqualTo(Documents.sha256(bytes("첫 개정의 글"))).hasSize(64);
        assertThat(revision.sizeBytes()).isEqualTo(bytes("첫 개정의 글").length);
        assertThat(revision.registeredAt()).isEqualTo(AT);
        assertThat(revision.inputSourceId()).isNull();
        assertThat(revision.editionNo()).isNull();
        // 열쇠는 제품이 지은 것이다: 올린 파일의 이름이 들어 있지 않다.
        assertThat(revision.storageKey()).doesNotContain("PR-01").matches("[0-9a-f]{32}/[0-9a-f]{64}");
        assertThat(this.documents.original(first.document().id(), "1")).hasValue(bytes("첫 개정의 글"));

        // 둘째 개정: 문서는 새로 만들지 않고 제목은 뒤의 것이 된다.
        Documents.NewRevision second = new Documents.NewRevision("doc-reg", "절차서", "PR-01", "고친 제목", "2", LocalDate.parse("2026-04-01"),
                "b.txt", null);
        Documents.Registered again = this.documents.register(second, bytes("둘째 개정의 글"), AT.plusSeconds(60), "doc-writer");
        assertThat(again.documentCreated()).isFalse();
        assertThat(again.document().title()).isEqualTo("고친 제목");
        assertThat(again.document().createdAt()).isEqualTo(AT);
        assertThat(again.revision().mediaType()).isNull();
    }

    @Test
    void 올리면_원문의_글자가_조각으로_들어가고_뽑지_못한_원문도_받되_그렇다고_적는다() {
        String id = "doc-frag|절차서|PR-01";
        Documents.Registered text = this.documents.register(revision("doc-frag", "PR-01", "1", "2026-02-01"),
                bytes("첫 문단: 사업 P-01\n\n둘째 문단\n\n셋째 문단"), AT, "doc-writer");

        assertThat(text.revision().extraction()).isEqualTo(TextExtraction.Outcome.DONE);
        assertThat(text.revision().extractionReason()).isNull();
        Documents.FragmentPage all = this.documents.fragments(id, "1", 0, 50);
        assertThat(all.total()).isEqualTo(3);
        assertThat(all.fragments()).extracting(DocumentFragment::seq, DocumentFragment::text).containsExactly(
                org.assertj.core.api.Assertions.tuple(1, "첫 문단: 사업 P-01"), org.assertj.core.api.Assertions.tuple(2, "둘째 문단"),
                org.assertj.core.api.Assertions.tuple(3, "셋째 문단"));
        // 나눠 받아도 조각의 차례다.
        assertThat(this.documents.fragments(id, "1", 1, 1).fragments()).extracting(DocumentFragment::seq).containsExactly(2);
        assertThat(this.documents.fragments(id, "1", 3, 10).fragments()).isEmpty();

        // 글자를 뽑지 않는 종류와 깨진 파일: 원문은 보관하고 조각이 없다.
        Documents.NewRevision image = new Documents.NewRevision("doc-frag", "절차서", "PR-02", "그림", "1", LocalDate.parse("2026-02-01"),
                "도면.png", "image/png");
        Documents.Registered unsupported = this.documents.register(image, bytes("그림의 바이트"), AT, "doc-writer");
        assertThat(unsupported.revision().extraction()).isEqualTo(TextExtraction.Outcome.UNSUPPORTED);
        assertThat(this.documents.fragments(unsupported.document().id(), "1", 0, 50).total()).isZero();
        assertThat(this.documents.original(unsupported.document().id(), "1")).hasValue(bytes("그림의 바이트"));
        Documents.NewRevision broken = new Documents.NewRevision("doc-frag", "절차서", "PR-03", "깨진 것", "1", LocalDate.parse("2026-02-01"),
                "깨진.pdf", "application/pdf");
        Documents.Registered failed = this.documents.register(broken, bytes("PDF 가 아니다"), AT, "doc-writer");
        assertThat(failed.revision().extraction()).isEqualTo(TextExtraction.Outcome.FAILED);
        assertThat(failed.revision().extractionReason()).isEqualTo("UNREADABLE_FILE");
        assertThatThrownBy(() -> this.documents.fragments(id, "없는-개정", 0, 50)).isInstanceOf(DocumentRejectedException.class);
    }

    @Test
    void 조회_시점에_유효한_개정은_유효_시작일이_그_날이거나_앞인_확정된_개정_가운데_가장_뒤의_것이다() {
        String id = "doc-asof|절차서|PR-01";
        this.documents.register(revision("doc-asof", "PR-01", "1", "2026-02-01"), bytes("하나"), AT, "doc-writer");
        this.documents.register(revision("doc-asof", "PR-01", "2", "2026-04-01"), bytes("둘"), AT, "doc-writer");
        // 초안은 유효한 개정이 아니다.
        assertThat(this.documents.find(id, LocalDate.parse("2026-12-31")).orElseThrow().effective()).isNull();

        this.documents.confirmed(id, "1", "지어낸-입력자료", 3, AT.plusSeconds(1), "doc-checker");
        this.documents.confirmed(id, "2", "지어낸-입력자료", 4, AT.plusSeconds(2), "doc-checker");

        // 경계: 시작일은 포함한다. 다음 개정의 시작일부터는 다음 개정이다.
        assertThat(this.documents.find(id, LocalDate.parse("2026-01-31")).orElseThrow().effective()).isNull();
        assertThat(this.documents.find(id, LocalDate.parse("2026-02-01")).orElseThrow().effective().revisionNo()).isEqualTo("1");
        assertThat(this.documents.find(id, LocalDate.parse("2026-03-31")).orElseThrow().effective().revisionNo()).isEqualTo("1");
        assertThat(this.documents.find(id, LocalDate.parse("2026-04-01")).orElseThrow().effective().revisionNo()).isEqualTo("2");
        DocumentView view = this.documents.find(id, LocalDate.parse("9999-12-31")).orElseThrow();
        assertThat(view.effective().revisionNo()).isEqualTo("2");
        assertThat(view.effective().inputSourceId()).isEqualTo("지어낸-입력자료");
        assertThat(view.effective().editionNo()).isEqualTo(4);
        assertThat(view.effective().confirmedBy()).isEqualTo("doc-checker");
        // 개정의 차례는 유효 시작일의 순이다.
        assertThat(view.revisions()).extracting(DocumentRevision::revisionNo).containsExactly("1", "2");
        // 두 번 물어도 같다.
        assertThat(this.documents.find(id, LocalDate.parse("9999-12-31"))).hasValue(view);
        assertThat(this.documents.find("doc-asof|절차서|없는-문서", LocalDate.parse("2026-04-01"))).isEmpty();
    }

    @Test
    void 겹치는_개정과_앞선_날짜의_개정과_틀린_항목은_까닭과_함께_거부하고_아무것도_남기지_않는다() {
        this.documents.register(revision("doc-bad", "PR-01", "1", "2026-02-01"), bytes("하나"), AT, "doc-writer");
        // 같은 개정 번호, 같은 유효 시작일, 앞 개정보다 앞선 날짜.
        assertThatThrownBy(() -> this.documents.register(revision("doc-bad", "PR-01", "1", "2026-03-01"), bytes("x"), AT, "doc-writer"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> {
                assertThat(e.code()).isEqualTo("DOCUMENT_REVISION_EXISTS");
                assertThat(e.field()).isEqualTo("revisionNo");
            });
        assertThatThrownBy(() -> this.documents.register(revision("doc-bad", "PR-01", "2", "2026-02-01"), bytes("x"), AT, "doc-writer"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> {
                assertThat(e.code()).isEqualTo("DOCUMENT_REVISION_EXISTS");
                assertThat(e.field()).isEqualTo("validFrom");
            });
        assertThatThrownBy(() -> this.documents.register(revision("doc-bad", "PR-01", "2", "2026-01-31"), bytes("x"), AT, "doc-writer"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> {
                assertThat(e.code()).isEqualTo("INVALID_DOCUMENT");
                assertThat(e.field()).isEqualTo("validFrom");
                assertThat(e.getMessage()).contains("2026-02-01");
            });
        // 틀린 항목: 빈 파일, 세로줄이 든 번호, 빈 제목, 날짜 없음, 줄바꿈이 든 번호.
        assertThatThrownBy(() -> this.documents.register(revision("doc-bad", "PR-02", "1", "2026-02-01"), new byte[0], AT, "doc-writer"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.field()).isEqualTo("file"));
        assertThatThrownBy(() -> this.documents.register(revision("doc-bad", "PR|02", "1", "2026-02-01"), bytes("x"), AT, "doc-writer"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.field()).isEqualTo("documentNo"));
        assertThatThrownBy(() -> this.documents.register(revision("doc-bad", "PR-02", "1\n2", "2026-02-01"), bytes("x"), AT, "doc-writer"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.field()).isEqualTo("revisionNo"));
        assertThatThrownBy(() -> this.documents.register(new Documents.NewRevision("doc-bad", "절차서", "PR-02", " ", "1",
                LocalDate.parse("2026-02-01"), "a.txt", null), bytes("x"), AT, "doc-writer"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.field()).isEqualTo("title"));
        assertThatThrownBy(() -> this.documents.register(new Documents.NewRevision("doc-bad", "절차서", "PR-02", "제목", "1", null, "a.txt",
                null), bytes("x"), AT, "doc-writer"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.field()).isEqualTo("validFrom"));

        // 거부한 것은 문서도 개정도 원문도 남기지 않았다.
        DocumentPage page = this.documents.list("doc-bad", LocalDate.parse("2026-12-31"), null, null, 0, 50);
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.documents().get(0).revisions()).hasSize(1);
        try (java.util.stream.Stream<Path> files = java.nio.file.Files.walk(this.dir)) {
            assertThat(files.filter(java.nio.file.Files::isRegularFile)).hasSize(1);
        }
        catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Test
    void 초안은_거둘_수_있고_거둔_날짜는_다시_쓰며_확정한_개정은_거두지_못한다() {
        String id = "doc-withdraw|절차서|PR-01";
        this.documents.register(revision("doc-withdraw", "PR-01", "1", "2026-02-01"), bytes("하나"), AT, "doc-writer");

        DocumentRevision withdrawn = this.documents.withdraw(id, "1", AT.plusSeconds(5), "doc-writer");

        assertThat(withdrawn.status()).isEqualTo(DocumentRevision.Status.WITHDRAWN);
        // 원문은 남는다 (지우지 않는다).
        assertThat(this.documents.original(id, "1")).hasValue(bytes("하나"));
        // 거둔 개정의 날짜는 다시 쓸 수 있다. 번호는 다시 쓰지 않는다.
        assertThatThrownBy(() -> this.documents.register(revision("doc-withdraw", "PR-01", "1", "2026-02-01"), bytes("x"), AT, "doc-writer"))
            .isInstanceOf(DocumentRejectedException.class);
        this.documents.register(revision("doc-withdraw", "PR-01", "1a", "2026-02-01"), bytes("다시"), AT, "doc-writer");
        this.documents.confirmed(id, "1a", "지어낸-입력자료", 1, AT, "doc-checker");
        // 거둔 것과 확정한 것은 거두지도 확정하지도 못한다. 없는 개정은 없다고 알린다.
        for (String revisionNo : List.of("1", "1a")) {
            assertThatThrownBy(() -> this.documents.withdraw(id, revisionNo, AT, "doc-writer"))
                .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("DOCUMENT_REVISION_NOT_DRAFT"));
            assertThatThrownBy(() -> this.documents.confirmed(id, revisionNo, "x", 2, AT, "doc-checker"))
                .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("DOCUMENT_REVISION_NOT_DRAFT"));
        }
        assertThatThrownBy(() -> this.documents.withdraw(id, "없는-개정", AT, "doc-writer"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("DOCUMENT_REVISION_NOT_FOUND"));
        // 거둔 개정은 유효한 개정으로 치지 않는다.
        assertThat(this.documents.find(id, LocalDate.parse("2026-12-31")).orElseThrow().effective().revisionNo()).isEqualTo("1a");
    }

    @Test
    void 목록은_문서_번호의_글자_코드_순이고_유형과_글자로_거르며_나눠_준다() {
        for (String no : List.of("PR-10", "PR-02", "pr-01", "가-01")) {
            this.documents.register(revision("doc-list", no, "1", "2026-02-01"), bytes("글 " + no), AT, "doc-writer");
        }
        this.documents.register(new Documents.NewRevision("doc-list", "지침서", "GD-01", "100%_확인 지침", "1", LocalDate.parse("2026-02-01"),
                "g.txt", null), bytes("지침"), AT, "doc-writer");
        LocalDate asOf = LocalDate.parse("2026-03-01");

        DocumentPage all = this.documents.list("doc-list", asOf, null, null, 0, 50);

        assertThat(all.total()).isEqualTo(5);
        assertThat(all.documents()).extracting(view -> view.document().documentNo()).containsExactly("GD-01", "PR-02", "PR-10", "pr-01", "가-01");
        // 나눠 받아 이으면 같다.
        assertThat(this.documents.list("doc-list", asOf, null, null, 1, 2).documents()).extracting(view -> view.document().documentNo())
            .containsExactly("PR-02", "PR-10");
        assertThat(this.documents.list("doc-list", asOf, null, null, 5, 2).documents()).isEmpty();
        // 유형으로, 글자로 (큰 글자와 작은 글자를 가리지 않는다. % 와 _ 는 글자 그대로다).
        assertThat(this.documents.list("doc-list", asOf, "지침서", null, 0, 50).total()).isEqualTo(1);
        assertThat(this.documents.list("doc-list", asOf, null, "pr-", 0, 50).total()).isEqualTo(3);
        assertThat(this.documents.list("doc-list", asOf, null, "%_", 0, 50).documents()).extracting(view -> view.document().documentNo())
            .containsExactly("GD-01");
        assertThat(this.documents.list("doc-list", asOf, null, "_", 0, 50).total()).isEqualTo(1);
        // 다른 Pack 의 것은 섞이지 않고, 빈 Pack 은 비어 있다.
        assertThat(this.documents.list("doc-list-empty", asOf, null, null, 0, 50).total()).isZero();
    }

    @Test
    void Pack_의_선언을_적어_두면_읽어_주고_바꾸고_지울_수_있다() {
        String declaration = """
                @prefix doc: <urn:tabnit:documents#> .
                @prefix ex:  <urn:tabnit:pack:doc-bind:> .
                ex:묶음 a doc:Binding ; doc:documentType ex:절차서 ; doc:inputSource "procedure-links" ; doc:titleProperty ex:제목 ;
                    doc:target [ doc:entityType ex:사업 ; doc:relationType ex:다룸 ; doc:identifier doc:entityKey ] .
                """;
        assertThat(this.documents.bindings("doc-bind")).isEmpty();

        this.documents.saveBinding("doc-bind", "1.0.0", declaration, AT);

        assertThat(this.documents.bindings("doc-bind")).extracting(DocumentBinding::documentType).containsExactly("절차서");
        this.documents.saveBinding("doc-bind", "1.1.0", declaration.replace("ex:절차서 ;", "ex:지침서 ;"), AT.plusSeconds(1));
        assertThat(this.documents.bindings("doc-bind")).extracting(DocumentBinding::documentType).containsExactly("지침서");
        // 다른 Pack 의 것은 닿지 않는다.
        assertThat(this.documents.bindings("doc-bind-other")).isEmpty();
        this.documents.removeBinding("doc-bind");
        this.documents.removeBinding("doc-bind");
        assertThat(this.documents.bindings("doc-bind")).isEmpty();
    }

    private static LinkMatcher.Candidate key(String entityId, String value) {
        return new LinkMatcher.Candidate(entityId, LinkMatcher.Method.IDENTIFIER, DocumentBinding.ENTITY_KEY, value);
    }

    private static LinkMatcher.Candidate name(String entityId, String value) {
        return new LinkMatcher.Candidate(entityId, LinkMatcher.Method.NAME, "이름", value);
    }

    @Test
    void 일치로_하나가_정해진_연결은_확정으로_들어가고_여럿인_것은_사람이_골라_확인한다() {
        String id = "doc-link|절차서|PR-01";
        this.documents.register(revision("doc-link", "PR-01", "1", "2026-02-01"), bytes("사업 P-01 을 본다.\n\n건강 교육 사업도 본다."), AT,
                "doc-writer");
        List<LinkMatcher.Candidate> candidates = List.of(key("e|P-01", "P-01"), key("e|P-02", "P-02"), name("e|P-03", "건강 교육"),
                name("e|P-08", "건강 교육"));

        assertThat(this.documents.proposeLinks(id, "1", candidates, AT)).isEqualTo(2);

        List<DocumentLinkProposal> links = this.documents.links(id, "1", null);
        assertThat(links).extracting(DocumentLinkProposal::proposalNo).containsExactly(1, 2);
        DocumentLinkProposal settled = links.get(0);
        assertThat(settled.entityId()).isEqualTo("e|P-01");
        assertThat(settled.status()).isEqualTo(DocumentLinkProposal.Status.CONFIRMED);
        assertThat(settled.method()).isEqualTo(DocumentLinkProposal.Method.IDENTIFIER);
        assertThat(settled.matchedText()).isEqualTo("P-01");
        assertThat(settled.fragmentSeq()).isEqualTo(1);
        assertThat(settled.decidedBy()).isNull();
        assertThat(settled.confidence()).isEqualByComparingTo("1");
        DocumentLinkProposal open = links.get(1);
        assertThat(open.entityId()).isNull();
        assertThat(open.candidates()).containsExactly("e|P-03", "e|P-08");
        assertThat(open.status()).isEqualTo(DocumentLinkProposal.Status.PROPOSED);
        assertThat(this.documents.links(id, "1", DocumentLinkProposal.Status.PROPOSED)).containsExactly(open);
        // 다시 찾아도 더 적지 않는다.
        assertThat(this.documents.proposeLinks(id, "1", candidates, AT)).isZero();
        assertThat(this.documents.links(id, "1", null)).isEqualTo(links);

        // 여럿인 것은 후보 가운데 하나를 골라야 확인된다.
        assertThatThrownBy(() -> this.documents.decide(id, "1", 2, true, null, null, AT, "doc-checker"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("INVALID_DOCUMENT_LINK"));
        assertThatThrownBy(() -> this.documents.decide(id, "1", 2, true, "e|P-99", null, AT, "doc-checker"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("INVALID_DOCUMENT_LINK"));
        // 이미 확정한 개체를 고르면 두 번 잇지 않는다.
        this.documents.addLink(id, "1", "e|P-08", "손으로 더했다", AT, "doc-checker");
        assertThatThrownBy(() -> this.documents.decide(id, "1", 2, true, "e|P-08", null, AT, "doc-checker"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("DOCUMENT_LINK_EXISTS"));
        DocumentLinkProposal decided = this.documents.decide(id, "1", 2, true, "e|P-03", "앞의 것이다", AT.plusSeconds(3), "doc-checker");
        assertThat(decided.entityId()).isEqualTo("e|P-03");
        assertThat(decided.status()).isEqualTo(DocumentLinkProposal.Status.CONFIRMED);
        assertThat(decided.decidedBy()).isEqualTo("doc-checker");
        assertThat(decided.decidedAt()).isEqualTo(AT.plusSeconds(3));
        assertThat(decided.comment()).isEqualTo("앞의 것이다");
        // 물리쳤다가 다른 후보를 골라 다시 확인할 수 있다: 앞에 고른 것을 다시 쓰지 않는다.
        DocumentLinkProposal undone = this.documents.decide(id, "1", 2, false, null, null, AT, "doc-checker");
        assertThat(undone.entityId()).isNull();
        assertThat(undone.candidates()).containsExactly("e|P-03", "e|P-08");
        assertThatThrownBy(() -> this.documents.decide(id, "1", 2, true, null, null, AT, "doc-checker"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("INVALID_DOCUMENT_LINK"));
        this.documents.decide(id, "1", 3, false, null, null, AT, "doc-checker");
        assertThat(this.documents.decide(id, "1", 2, true, "e|P-08", null, AT, "doc-checker").entityId()).isEqualTo("e|P-08");
        assertThat(this.documents.decide(id, "1", 2, true, "e|P-03", null, AT, "doc-checker").entityId()).isEqualTo("e|P-03");
        this.documents.decide(id, "1", 3, true, null, null, AT, "doc-checker");
        // 개체가 정해진 제안에 다른 개체를 주면 조용히 지나가지 않는다.
        assertThatThrownBy(() -> this.documents.decide(id, "1", 1, true, "e|P-02", null, AT, "doc-checker"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("INVALID_DOCUMENT_LINK"));
        // 자동으로 확정한 것을 물리칠 수 있다.
        assertThat(this.documents.decide(id, "1", 1, false, null, "다른 것을 말한다", AT, "doc-checker").status())
            .isEqualTo(DocumentLinkProposal.Status.REJECTED);
        assertThat(this.documents.links(id, "1", DocumentLinkProposal.Status.CONFIRMED)).extracting(DocumentLinkProposal::entityId)
            .containsExactly("e|P-03", "e|P-08");
        assertThatThrownBy(() -> this.documents.decide(id, "1", 99, true, null, null, AT, "doc-checker"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("DOCUMENT_LINK_NOT_FOUND"));
    }

    @Test
    void 손으로_더한_연결은_확정으로_들어가고_초안이_아닌_개정의_연결은_고치지_못한다() {
        String id = "doc-manual|절차서|PR-01";
        this.documents.register(revision("doc-manual", "PR-01", "1", "2026-02-01"), bytes("찾을 것이 없는 글"), AT, "doc-writer");
        assertThat(this.documents.proposeLinks(id, "1", List.of(key("e|P-01", "P-01")), AT)).isZero();
        assertThat(this.documents.links(id, "1", null)).isEmpty();

        DocumentLinkProposal added = this.documents.addLink(id, "1", "e|P-01", null, AT, "doc-checker");

        assertThat(added.proposalNo()).isEqualTo(1);
        assertThat(added.method()).isEqualTo(DocumentLinkProposal.Method.MANUAL);
        assertThat(added.status()).isEqualTo(DocumentLinkProposal.Status.CONFIRMED);
        assertThat(added.fragmentSeq()).isNull();
        assertThat(added.candidates()).isEmpty();
        assertThatThrownBy(() -> this.documents.addLink(id, "1", "e|P-01", null, AT, "doc-checker"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("DOCUMENT_LINK_EXISTS"));
        // 확정한 개정은 고치지 않는다. 없는 개정은 없다고 알린다.
        this.documents.confirmed(id, "1", "지어낸-입력자료", 1, AT, "doc-checker");
        assertThatThrownBy(() -> this.documents.addLink(id, "1", "e|P-02", null, AT, "doc-checker"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("DOCUMENT_REVISION_NOT_DRAFT"));
        assertThatThrownBy(() -> this.documents.decide(id, "1", 1, false, null, null, AT, "doc-checker"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("DOCUMENT_REVISION_NOT_DRAFT"));
        assertThatThrownBy(() -> this.documents.proposeLinks(id, "1", List.of(), AT))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("DOCUMENT_REVISION_NOT_DRAFT"));
        assertThat(this.documents.links(id, "1", null)).hasSize(1);
        assertThatThrownBy(() -> this.documents.links(id, "없는-개정", null))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("DOCUMENT_REVISION_NOT_FOUND"));
    }

    @Test
    void 확정하면_확정된_연결에_유효기간이_붙고_다음_개정이_가리키지_않는_것은_그_날로_끝난다() {
        String id = "doc-period|절차서|PR-01";
        this.documents.register(revision("doc-period", "PR-01", "1", "2026-02-01"), bytes("하나"), AT, "doc-writer");
        this.documents.addLink(id, "1", "e|P-01", null, AT, "doc-checker");
        this.documents.addLink(id, "1", "e|P-02", null, AT, "doc-checker");
        // 물리친 것과 확인을 기다리는 것은 연결이 아니다.
        this.documents.addLink(id, "1", "e|P-09", null, AT, "doc-checker");
        this.documents.decide(id, "1", 3, false, null, null, AT, "doc-checker");
        // 확정하기 전에는 연결이 없다.
        assertThat(this.documents.openLinks(id)).isEmpty();

        this.documents.confirmed(id, "1", "지어낸-입력자료", 1, AT, "doc-checker");

        assertThat(this.documents.openLinks(id)).containsExactly("e|P-01", "e|P-02");
        // 시작일은 포함이다.
        assertThat(this.documents.linkedEntities(id, LocalDate.parse("2026-01-31"))).isEmpty();
        assertThat(this.documents.linkedEntities(id, LocalDate.parse("2026-02-01"))).containsExactly("e|P-01", "e|P-02");

        this.documents.register(revision("doc-period", "PR-01", "2", "2026-03-01"), bytes("둘"), AT, "doc-writer");
        this.documents.addLink(id, "2", "e|P-03", null, AT, "doc-checker");
        this.documents.addLink(id, "2", "e|P-01", null, AT, "doc-checker");
        this.documents.confirmed(id, "2", "지어낸-입력자료", 2, AT, "doc-checker");

        assertThat(this.documents.openLinks(id)).containsExactly("e|P-01", "e|P-03");
        // 종료일은 제외다: 끝난 날에는 이미 가리키지 않는다. 지우지 않았으므로 앞의 날로 물으면 그대로다.
        assertThat(this.documents.linkedEntities(id, LocalDate.parse("2026-02-28"))).containsExactly("e|P-01", "e|P-02");
        assertThat(this.documents.linkedEntities(id, LocalDate.parse("2026-03-01"))).containsExactly("e|P-01", "e|P-03");
        // 아무것도 가리키지 않는 개정을 확정하면 모두 끝난다. 다시 가리키면 새 기간이 열린다.
        this.documents.register(revision("doc-period", "PR-01", "3", "2026-04-01"), bytes("셋"), AT, "doc-writer");
        this.documents.confirmed(id, "3", "지어낸-입력자료", 3, AT, "doc-checker");
        assertThat(this.documents.openLinks(id)).isEmpty();
        this.documents.register(revision("doc-period", "PR-01", "4", "2026-05-01"), bytes("넷"), AT, "doc-writer");
        this.documents.addLink(id, "4", "e|P-01", null, AT, "doc-checker");
        this.documents.confirmed(id, "4", "지어낸-입력자료", 4, AT, "doc-checker");
        assertThat(this.documents.linkedEntities(id, LocalDate.parse("2026-04-15"))).isEmpty();
        assertThat(this.documents.linkedEntities(id, LocalDate.parse("2026-05-01"))).containsExactly("e|P-01");
        // 다른 문서의 것은 닿지 않는다.
        assertThat(this.documents.openLinks("doc-period|절차서|PR-99")).isEmpty();

        // 더 뒤의 확정된 개정이 있으면 앞의 개정은 확정하지 못한다. 확인을 기다리는 제안이 남은 개정도 그렇다.
        String other = "doc-period|절차서|PR-02";
        this.documents.register(revision("doc-period", "PR-02", "1", "2026-02-01"), bytes("건강 교육"), AT, "doc-writer");
        this.documents.register(revision("doc-period", "PR-02", "2", "2026-03-01"), bytes("건강 교육"), AT, "doc-writer");
        this.documents.proposeLinks(other, "2", List.of(name("e|P-03", "건강 교육"), name("e|P-08", "건강 교육")), AT);
        assertThatThrownBy(() -> this.documents.confirmed(other, "2", "지어낸-입력자료", 5, AT, "doc-checker"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("DOCUMENT_LINKS_PENDING"));
        this.documents.decide(other, "2", 1, false, null, null, AT, "doc-checker");
        this.documents.confirmed(other, "2", "지어낸-입력자료", 5, AT, "doc-checker");
        assertThatThrownBy(() -> this.documents.confirmed(other, "1", "지어낸-입력자료", 6, AT, "doc-checker"))
            .isInstanceOfSatisfying(DocumentRejectedException.class, e -> assertThat(e.code()).isEqualTo("DOCUMENT_REVISION_OUT_OF_ORDER"));
        assertThat(this.documents.previousConfirmed(this.documents.revision(id, "4").orElseThrow()).orElseThrow().revisionNo()).isEqualTo("3");
        assertThat(this.documents.previousConfirmed(this.documents.revision(id, "1").orElseThrow())).isEmpty();
        assertThat(this.documents.revision(id, "4").orElseThrow().title()).isEqualTo("지어낸 절차서 PR-01");
    }

    @Test
    void 검색은_기준_날짜에_유효한_개정의_조각에서_글자로_찾고_문서_번호와_조각의_차례로_준다() {
        this.documents.register(revision("doc-search", "PR-02", "1", "2026-02-01"), bytes("둘째 문서의 Alpha 점검\n\n다른 덩이"), AT, "doc-writer");
        this.documents.register(revision("doc-search", "PR-01", "1", "2026-02-01"), bytes("첫 개정의 글\n\nalpha 를 본다\n\nALPHA 를 또 본다"), AT,
                "doc-writer");
        this.documents.register(revision("doc-search", "PR-01", "2", "2026-03-01"), bytes("둘째 개정에는 beta 100%_만 있다"), AT, "doc-writer");
        this.documents.register(new Documents.NewRevision("doc-search", "지침서", "GD-01", "지침", "1", LocalDate.parse("2026-02-01"), "g.txt",
                "text/plain"), bytes("지침의 alpha"), AT, "doc-writer");
        // 확정하지 않은 개정의 조각은 찾지 않는다.
        assertThat(this.documents.search("doc-search", LocalDate.parse("2026-12-31"), null, "alpha", 0, 50).total()).isZero();
        this.documents.confirmed("doc-search|절차서|PR-02", "1", "지어낸-입력자료", 1, AT, "doc-checker");
        this.documents.confirmed("doc-search|절차서|PR-01", "1", "지어낸-입력자료", 2, AT, "doc-checker");
        this.documents.confirmed("doc-search|절차서|PR-01", "2", "지어낸-입력자료", 3, AT, "doc-checker");
        this.documents.confirmed("doc-search|지침서|GD-01", "1", "지어낸-입력자료", 4, AT, "doc-checker");

        // 영어의 큰 글자와 작은 글자를 가리지 않는다. 순서는 문서 번호, 조각의 차례다.
        Documents.SearchPage found = this.documents.search("doc-search", LocalDate.parse("2026-02-15"), null, "Alpha", 0, 50);
        assertThat(found.total()).isEqualTo(4);
        assertThat(found.hits()).extracting(hit -> hit.document().documentNo() + " " + hit.revisionNo() + " " + hit.fragment().seq())
            .containsExactly("GD-01 1 1", "PR-01 1 2", "PR-01 1 3", "PR-02 1 1");
        assertThat(this.documents.search("doc-search", LocalDate.parse("2026-02-15"), null, "Alpha", 0, 50)).isEqualTo(found);
        // 유형으로 거르고 나눠 준다.
        assertThat(this.documents.search("doc-search", LocalDate.parse("2026-02-15"), "절차서", "alpha", 1, 1).hits())
            .extracting(hit -> hit.document().documentNo() + " " + hit.fragment().seq()).containsExactly("PR-01 3");
        assertThat(this.documents.search("doc-search", LocalDate.parse("2026-02-15"), "절차서", "alpha", 1, 1).total()).isEqualTo(3);
        // 기준 날짜에 유효한 개정만 본다: 시작일은 포함이다. 앞 개정의 글은 그 날부터 찾지 않는다.
        assertThat(this.documents.search("doc-search", LocalDate.parse("2026-03-01"), "절차서", "alpha", 0, 50).hits())
            .extracting(hit -> hit.document().documentNo()).containsExactly("PR-02");
        assertThat(this.documents.search("doc-search", LocalDate.parse("2026-02-28"), null, "beta", 0, 50).total()).isZero();
        assertThat(this.documents.search("doc-search", LocalDate.parse("2026-01-31"), null, "alpha", 0, 50).total()).isZero();
        // % 와 _ 는 글자 그대로다. 다른 Pack 의 것은 찾지 않는다.
        assertThat(this.documents.search("doc-search", LocalDate.parse("2026-03-01"), null, "100%_", 0, 50).total()).isEqualTo(1);
        assertThat(this.documents.search("doc-search", LocalDate.parse("2026-03-01"), null, "1%0", 0, 50).total()).isZero();
        assertThat(this.documents.search("doc-search-other", LocalDate.parse("2026-03-01"), null, "beta", 0, 50).total()).isZero();
        assertThatThrownBy(() -> this.documents.search("doc-search", LocalDate.parse("2026-03-01"), null, "", 0, 50))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 보관한_원문이_없어지거나_달라지면_내용을_주지_않는다() throws Exception {
        String id = "doc-missing|절차서|PR-01";
        Documents.Registered made = this.documents.register(revision("doc-missing", "PR-01", "1", "2026-02-01"), bytes("원래의 글"), AT,
                "doc-writer");
        Path file = this.dir.resolve(made.revision().storageKey());

        java.nio.file.Files.writeString(file, "손댄 글");
        assertThat(this.documents.original(id, "1")).isEmpty();
        java.nio.file.Files.delete(file);
        assertThat(this.documents.original(id, "1")).isEmpty();
        assertThatThrownBy(() -> this.documents.original(id, "없는-개정")).isInstanceOf(DocumentRejectedException.class);
    }

    @Test
    void 모델의_제안은_제안의_상태로만_들어가고_이미_있는_개체는_다시_넣지_않는다() {
        this.documents.register(revision("doc-model", "PR-01", "1", "2026-02-01"),
                bytes("사업 P-01 을 본다.\n\n건강 교육 사업도 본다.\n\n검진을 돕는 일도 본다."), AT, "doc-writer");
        String id = "doc-model|절차서|PR-01";
        // 일치로 P-01 은 확정, 이름이 같은 둘 (N-1, N-2)은 정하지 못한 제안이다.
        assertThat(this.documents.proposeLinks(id, "1",
                List.of(key("e|P-01", "P-01"), name("e|N-1", "건강 교육"), name("e|N-2", "건강 교육")), AT)).isEqualTo(2);
        java.math.BigDecimal sure = new java.math.BigDecimal("0.800");
        List<LinkSuggestions.Suggested> suggested = List.of(
                // 이미 확정한 개체, 정하지 못한 제안의 후보, 새 개체 (둘: 뒤의 것은 겹친다).
                new LinkSuggestions.Suggested("e|P-01", 1, 3, 7, "P-01", sure), new LinkSuggestions.Suggested("e|N-2", 2, 0, 5, "건강 교육", sure),
                new LinkSuggestions.Suggested("e|P-03", 3, 0, 7, "검진을 돕는 일", sure),
                new LinkSuggestions.Suggested("e|P-03", 3, 0, 3, "검진을", sure));
        assertThat(this.documents.suggestLinks(id, "1", suggested, "지어낸-모델")).isEqualTo(3);

        List<DocumentLinkProposal> links = this.documents.links(id, "1", null);
        assertThat(links).hasSize(3);
        DocumentLinkProposal model = links.get(2);
        assertThat(model.proposalNo()).isEqualTo(3);
        assertThat(model.entityId()).isEqualTo("e|P-03");
        assertThat(model.method()).isEqualTo(DocumentLinkProposal.Method.MODEL);
        // 자동으로 확정하지 않는다.
        assertThat(model.status()).isEqualTo(DocumentLinkProposal.Status.PROPOSED);
        assertThat(model.modelName()).isEqualTo("지어낸-모델");
        assertThat(model.confidence()).isEqualByComparingTo("0.8");
        assertThat(model.fragmentSeq()).isEqualTo(3);
        assertThat(model.charStart()).isZero();
        assertThat(model.charEnd()).isEqualTo(7);
        assertThat(model.matchedText()).isEqualTo("검진을 돕는 일");
        // 다시 청해 같은 것이 와도 쌓이지 않는다. 물리친 뒤에도 되살아나지 않는다.
        assertThat(this.documents.suggestLinks(id, "1", suggested.subList(2, 3), "지어낸-모델")).isEqualTo(1);
        this.documents.decide(id, "1", 3, false, null, "아니다", AT, "doc-writer");
        assertThat(this.documents.suggestLinks(id, "1", suggested.subList(2, 3), "지어낸-모델")).isEqualTo(1);
        assertThat(this.documents.links(id, "1", null)).hasSize(3);
        assertThat(this.documents.allFragments(id, "1")).extracting(DocumentFragment::seq).containsExactly(1, 2, 3);
        assertThat(this.documents.allFragments(id, "없는 개정")).isEmpty();

        // 사람이 확인하면 확정이 된다. 확정한 개정에는 넣지 못한다.
        this.documents.register(revision("doc-model", "PR-02", "1", "2026-02-01"), bytes("검진을 돕는 일을 본다."), AT, "doc-writer");
        String other = "doc-model|절차서|PR-02";
        assertThat(this.documents.suggestLinks(other, "1", List.of(new LinkSuggestions.Suggested("e|P-03", 1, 0, 7, "검진을 돕는 일", sure)),
                "지어낸-모델")).isZero();
        DocumentLinkProposal confirmed = this.documents.decide(other, "1", 1, true, null, null, AT, "doc-writer");
        assertThat(confirmed.status()).isEqualTo(DocumentLinkProposal.Status.CONFIRMED);
        assertThat(confirmed.method()).isEqualTo(DocumentLinkProposal.Method.MODEL);
        assertThatThrownBy(() -> this.documents.suggestLinks("doc-model|절차서|없음", "1", suggested, "지어낸-모델"))
            .isInstanceOf(DocumentRejectedException.class);
    }

    @Test
    void 확정한_개정의_조각의_벡터를_적고_기준_날짜에_유효한_개정에서_가까운_차례로_찾는다() {
        String pack = "doc-embed";
        // PR-01: 개정 1 (2 월부터) 조각 둘, 개정 2 (4 월부터) 조각 하나. PR-02: 조각 둘 (하나는 빈 글이 아니다). PR-03 은 초안이다.
        this.documents.register(revision(pack, "PR-01", "1", "2026-02-01"), bytes("가 조각\n\n나 조각"), AT, "doc-writer");
        this.documents.register(revision(pack, "PR-01", "2", "2026-04-01"), bytes("다 조각"), AT, "doc-writer");
        this.documents.register(revision(pack, "PR-02", "1", "2026-02-01"), bytes("라 조각\n\n마 조각"), AT, "doc-writer");
        this.documents.register(revision(pack, "PR-03", "1", "2026-02-01"), bytes("초안의 조각"), AT, "doc-writer");
        String one = pack + "|절차서|PR-01";
        String two = pack + "|절차서|PR-02";
        this.documents.confirmed(one, "1", "지어낸-입력자료", 1, AT, "doc-checker");
        this.documents.confirmed(two, "1", "지어낸-입력자료", 2, AT, "doc-checker");
        this.documents.confirmed(one, "2", "지어낸-입력자료", 3, AT, "doc-checker");

        // 벡터가 없는 조각: 확정한 개정의 것만, 식별자와 개정과 차례의 순으로. 초안의 것은 없다.
        Documents.EmbeddingBacklog backlog = this.documents.embeddingBacklog(pack, "모델-가", 3);
        assertThat(backlog.total()).isEqualTo(5);
        assertThat(backlog.targets()).extracting(t -> t.documentId() + " " + t.revisionNo() + " " + t.seq() + " " + t.text())
            .containsExactly(one + " 1 1 가 조각", one + " 1 2 나 조각", one + " 2 1 다 조각");
        List<Documents.EmbeddingTarget> all = this.documents.embeddingBacklog(pack, "모델-가", 100).targets();
        assertThat(all).hasSize(5);
        // 가: (1,0) 나: (0,1) 다: (1,1) 라: (1,0) 마: 길이가 0 (견주지 않는다).
        List<float[]> vectors = List.of(new float[] { 1, 0 }, new float[] { 0, 1 }, new float[] { 1, 1 }, new float[] { 1, 0 },
                new float[] { 0, 0 });
        assertThat(this.documents.saveEmbeddings("모델-가", all, vectors, AT)).isEqualTo(5);
        // 다시 적어도 늘지 않고, 남은 것이 없다. 다른 모델에는 모두 남아 있다.
        assertThat(this.documents.saveEmbeddings("모델-가", all, vectors, AT)).isZero();
        assertThat(this.documents.embeddingBacklog(pack, "모델-가", 100).total()).isZero();
        assertThat(this.documents.embeddingBacklog(pack, "모델-나", 100).total()).isEqualTo(5);
        assertThat(this.documents.embeddingBacklog("없는-Pack", "모델-가", 100).total()).isZero();

        // 3 월: PR-01 의 개정 1 (가, 나)과 PR-02 (라, 마)가 유효하다. 물음 (1,0)에 가와 라가 같이 가깝다: 문서 번호의 순이다.
        float[] query = { 1, 0 };
        Documents.SemanticPage march = this.documents.searchSemantic(pack, LocalDate.parse("2026-03-15"), null, query, "모델-가", 0, 10);
        assertThat(march.hits()).extracting(h -> h.hit().document().documentNo() + " " + h.hit().fragment().text())
            .containsExactly("PR-01 가 조각", "PR-02 라 조각", "PR-01 나 조각");
        assertThat(march.hits().get(0).score()).isEqualTo(1.0);
        assertThat(march.hits().get(2).score()).isEqualTo(0.0);
        // 견준 것은 셋, 길이가 0 인 벡터의 조각 하나는 견주지 못한 것이다.
        assertThat(march.total()).isEqualTo(3);
        assertThat(march.notEmbedded()).isEqualTo(1);
        assertThat(this.documents.searchSemantic(pack, LocalDate.parse("2026-03-15"), null, query, "모델-가", 0, 10)).isEqualTo(march);
        // 4 월 1 일부터 (시작일 포함) PR-01 은 개정 2 (다)다. 3 월 31 일에는 아직 개정 1 이다.
        assertThat(this.documents.searchSemantic(pack, LocalDate.parse("2026-04-01"), null, query, "모델-가", 0, 10).hits())
            .extracting(h -> h.hit().fragment().text()).containsExactly("라 조각", "다 조각");
        assertThat(this.documents.searchSemantic(pack, LocalDate.parse("2026-03-31"), null, query, "모델-가", 0, 10).hits()).hasSize(3);
        // 쪽으로 나눠도 같은 차례다. 첫 개정보다 앞의 날에는 없다.
        assertThat(this.documents.searchSemantic(pack, LocalDate.parse("2026-03-15"), null, query, "모델-가", 1, 1).hits())
            .extracting(h -> h.hit().fragment().text()).containsExactly("라 조각");
        assertThat(this.documents.searchSemantic(pack, LocalDate.parse("2026-01-31"), null, query, "모델-가", 0, 10).total()).isZero();
        // 다른 모델의 벡터나 차원이 다른 물음과는 견주지 않는다: 모두 견주지 못한 것이다.
        Documents.SemanticPage other = this.documents.searchSemantic(pack, LocalDate.parse("2026-03-15"), null, query, "모델-나", 0, 10);
        assertThat(other.hits()).isEmpty();
        assertThat(other.notEmbedded()).isEqualTo(4);
        assertThat(this.documents.searchSemantic(pack, LocalDate.parse("2026-03-15"), null, new float[] { 1, 0, 0 }, "모델-가", 0, 10).total())
            .isZero();
        assertThat(this.documents.searchSemantic(pack, LocalDate.parse("2026-03-15"), "없는 유형", query, "모델-가", 0, 10).total()).isZero();
        // 틀린 벡터는 받지 않는다.
        assertThatThrownBy(() -> this.documents.saveEmbeddings("모델-다", all.subList(0, 1), List.of(new float[] { Float.NaN }), AT))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> this.documents.saveEmbeddings("모델-다", all, vectors.subList(0, 2), AT))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> this.documents.searchSemantic(pack, LocalDate.parse("2026-03-15"), null, new float[0], "모델-가", 0, 10))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
