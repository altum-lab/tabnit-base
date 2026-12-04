package com.altumlab.tabnit.link;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.altumlab.tabnit.core.AttributeValue;
import com.altumlab.tabnit.core.AttributeValueQuery;
import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.pack.AttributeDefinition;
import com.altumlab.tabnit.pack.EntityTypeDefinition;
import com.altumlab.tabnit.pack.MappedAttribute;
import com.altumlab.tabnit.pack.MappedEntity;
import com.altumlab.tabnit.pack.MappedEntityRef;
import com.altumlab.tabnit.pack.MappedRelation;
import com.altumlab.tabnit.pack.MappingDefinition;
import com.altumlab.tabnit.pack.MappingFileFormat;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackImpactDirection;
import com.altumlab.tabnit.pack.RelationTypeDefinition;
import com.altumlab.tabnit.pack.ValueFormat;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * C-22 수용 기준: Pack 이 정한 산식으로 점수를 매겨 기준에 못 미치는 행은 넣지 않고 격리한다. 관리자가 판정한다. 풀린
 * 행은 변경 묶음으로 들어온다 (D3 6절 "품질 게이트", D5 5절 quarantined_row, D2 AD-471, AD-496).
 *
 * <p>일반 시험이다: 이름과 자료는 모두 지어낸 것이고 시험마다 다른 Pack 식별자를 쓴다.
 */
class QualityGateTest {

    private static final Instant AT = Instant.parse("2026-03-02T01:00:00Z");

    private static final LocalDate D1 = LocalDate.parse("2026-03-01");

    private static final LocalDate D2 = LocalDate.parse("2026-06-01");

    private static final LocalDate D3 = LocalDate.parse("2026-09-01");

    private static final MappedEntityRef BASE_BY_CODE = new MappedEntityRef("Base", "code");

    private static final String HEADER = "code,title,count,other\n";

    /** 제목이 있어야 하고, 수는 1 이상이다. Base 는 Other 를 하나 이상 이어야 한다 (행의 점수에 들지 않는다). */
    private static final String CONSTRAINTS = """
            @prefix sh:  <http://www.w3.org/ns/shacl#> .
            @prefix ex:  <urn:tabnit:pack:%s:> .
            ex:BaseShape a sh:NodeShape ;
                sh:targetClass ex:Base ;
                sh:property [ sh:path ex:title ; sh:minCount 1 ] ;
                sh:property [ sh:path ex:count ; sh:minInclusive 1 ] ;
                sh:property [ sh:path ex:links ; sh:minCount 1 ] .
            """;

    private final EditionIngest ingest = new EditionIngest(LinkTestDatabase.dataSource());

    private final EditionRecords records = new EditionRecords(LinkTestDatabase.dataSource());

    private final QuarantinedRows quarantined = new QuarantinedRows(LinkTestDatabase.dataSource());

    private final AttributeValueQuery values = new AttributeValueQuery(LinkTestDatabase.dataSource());

    private final EntityQuery entities = new EntityQuery(LinkTestDatabase.dataSource());

    // ── 격리 ─────────────────────────────────────────────────────

    @Test
    void 기준에_못_미치는_행은_넣지_않고_격리하고_알림과_점수를_남긴다() {
        PackDefinition pack = pack("qg-basic", "0.85");

        // 2행: 모두 지켰다. 3행: 수가 0 이다 (둘 가운데 하나: 0.50). 4행: 제목이 없고 수가 0 이다 (0.00). 5행: 관계가
        // 없지만 속성은 지켰다 (관계의 제약은 점수에 들지 않는다).
        IngestResult result = put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-1\nB-3,,0,O-1\nB-4,넷째,4,\n");

        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(result.mapping().items()).extracting(IngestedItem::itemKey).containsExactly("B-1", "B-4");
        assertThat(result.mapping().quarantined()).containsExactly(
                new QuarantinedRow(3, "B-2", new BigDecimal("0.50"), new BigDecimal("0.85"), List.of("count")),
                new QuarantinedRow(4, "B-3", new BigDecimal("0.00"), new BigDecimal("0.85"), List.of("count", "title")));
        assertThat(result.mapping().notices())
            .extracting(IngestNotice::kind, IngestNotice::rowNo, IngestNotice::code, IngestNotice::subject, IngestNotice::detail)
            .containsExactly(tuple("QUARANTINED_ROW", 3, "BELOW_THRESHOLD", "B-2", "score=0.50; threshold=0.85; failed=count"),
                    tuple("QUARANTINED_ROW", 4, "BELOW_THRESHOLD", "B-3", "score=0.00; threshold=0.85; failed=count|title"));
        // 격리한 행의 개체와 값은 들어가지 않았다.
        assertThat(entities.find("qg-basic|Base|B-2")).isEmpty();
        assertThat(entities.find("qg-basic|Base|B-3")).isEmpty();
        assertThat(values.valuesAsOf("qg-basic|Base|B-1", D1)).hasSize(2);
        // 저장된 알림과 격리된 행.
        assertThat(records.notices("qg-basic|src|1")).isEqualTo(result.mapping().notices());
        List<QuarantinedRowRecord> held = quarantined.list("qg-basic", null, 0, 10);
        assertThat(held).extracting(QuarantinedRowRecord::id, QuarantinedRowRecord::rowNo, QuarantinedRowRecord::itemKey,
                QuarantinedRowRecord::score, QuarantinedRowRecord::failedAttributes, QuarantinedRowRecord::status)
            .containsExactly(
                    tuple("qg-basic|src|1|3", 3, "B-2", new BigDecimal("0.50"), List.of("count"), QuarantineStatus.PENDING),
                    tuple("qg-basic|src|1|4", 4, "B-3", new BigDecimal("0.00"), List.of("count", "title"),
                            QuarantineStatus.PENDING));
        assertThat(held.get(0).editionId()).isEqualTo("qg-basic|src|1");
        assertThat(held.get(0).effectiveDate()).isEqualTo(D1);
        assertThat(held.get(0).threshold()).isEqualByComparingTo("0.85");
        assertThat(held.get(0).cells()).containsExactly(new QuarantinedRowRecord.Cell("code", "B-2"),
                new QuarantinedRowRecord.Cell("title", "둘째"), new QuarantinedRowRecord.Cell("count", "0"),
                new QuarantinedRowRecord.Cell("other", "O-1"));
        assertThat(quarantined.count("qg-basic", QuarantineStatus.PENDING)).isEqualTo(2);
        assertThat(quarantined.list("qg-basic", QuarantineStatus.APPROVED, 0, 10)).isEmpty();
        assertThat(quarantined.ofEdition("qg-basic|src|1")).isEqualTo(held);
    }

    @Test
    void 기준이_없는_입력_자료는_격리하지_않고_기준이_낮으면_그만큼만_격리한다() {
        String rows = HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-1\nB-3,,0,O-1\n";

        // 기준이 없다: 제약을 어긴 행도 지금처럼 들어간다 (D2 AD-92).
        IngestResult open = put(pack("qg-open", null), 1, D1, rows);
        assertThat(open.mapping().items()).hasSize(3);
        assertThat(open.mapping().quarantined()).isEmpty();
        assertThat(open.mapping().notices()).isEmpty();
        assertThat(quarantined.count("qg-open", null)).isZero();
        // 기준 0.50: 0.50 은 기준에 미친다 (못 미치는 것만 격리한다). 0.00 만 격리한다.
        IngestResult half = put(pack("qg-half", "0.50"), 1, D1, rows);
        assertThat(half.mapping().quarantined()).extracting(QuarantinedRow::itemKey).containsExactly("B-3");
        // 기준 1: 하나라도 어기면 격리한다.
        assertThat(put(pack("qg-one", "1.00"), 1, D1, rows).mapping().quarantined()).extracting(QuarantinedRow::itemKey)
            .containsExactly("B-2", "B-3");
        // 제약이 없는 Pack: 기준이 있어도 모든 행이 1 이다.
        PackDefinition bare = pack("qg-bare", "1.00", "");
        assertThat(put(bare, 1, D1, rows).mapping().quarantined()).isEmpty();
    }

    @Test
    void 읽지_못하는_행은_지금처럼_건너뛰고_점수를_매기지_않는다() {
        PackDefinition pack = pack("qg-skip", "0.85");

        // 2행: 수가 숫자가 아니다 (건너뛴다). 3행: 키가 비었다 (건너뛴다). 4행, 5행: 키가 겹친다 (둘 다 건너뛴다. 하나는
        // 점수가 낮지만 격리하지 않는다). 6행: 격리한다.
        IngestResult result = put(pack, 1, D1,
                HEADER + "B-1,첫째,많음,O-1\n,제목,1,O-1\nB-2,둘째,1,O-1\nB-2,,0,O-1\nB-3,셋째,0,O-1\n");

        assertThat(result.mapping().notices()).extracting(IngestNotice::rowNo, IngestNotice::kind, IngestNotice::code)
            .containsExactly(tuple(2, "SKIPPED_ROW", "INVALID_VALUE"), tuple(3, "SKIPPED_ROW", "BLANK_KEY"),
                    tuple(4, "SKIPPED_ROW", "DUPLICATE_ITEM_KEY"), tuple(5, "SKIPPED_ROW", "DUPLICATE_ITEM_KEY"),
                    tuple(6, "QUARANTINED_ROW", "BELOW_THRESHOLD"));
        assertThat(result.mapping().quarantined()).extracting(QuarantinedRow::rowNo).containsExactly(6);
        assertThat(result.mapping().items()).isEmpty();
    }

    @Test
    void 앞_판에_있던_항목의_행이_격리되면_그_항목은_그대로_이어지고_삭제가_아니다() {
        PackDefinition pack = pack("qg-carry", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,2,O-1\n");

        // B-1 의 수가 0 으로 바뀌어 왔다: 격리한다. 앞 판의 B-1 이 그대로다. B-2 는 고쳐졌다.
        IngestResult second = put(pack, 2, D2, HEADER + "B-1,첫째,0,O-1\nB-2,고친 둘째,2,O-1\n");

        assertThat(second.mapping().quarantined()).extracting(QuarantinedRow::itemKey).containsExactly("B-1");
        assertThat(second.mapping().items()).extracting(IngestedItem::itemKey).containsExactly("B-1", "B-2");
        assertThat(second.mapping().changes()).extracting(ItemChange::itemKey, ItemChange::kind)
            .containsExactly(tuple("B-2", ChangeKind.CHANGED));
        assertThat(values.valueAsOf("qg-carry|Base|B-1", "count", D2).orElseThrow().value()).isEqualTo("1");
        // 다음 판에서 그 행이 고쳐져 오면 들어간다.
        IngestResult third = put(pack, 3, D3, HEADER + "B-1,첫째,5,O-1\nB-2,고친 둘째,2,O-1\n");
        assertThat(third.mapping().quarantined()).isEmpty();
        assertThat(third.mapping().changes()).extracting(ItemChange::itemKey).containsExactly("B-1");
        assertThat(values.valueAsOf("qg-carry|Base|B-1", "count", D3).orElseThrow().value()).isEqualTo("5");
    }

    @Test
    void 같은_파일을_두_번_넣은_결과는_한_번_넣은_것과_같고_돌려_보기도_같은_행을_격리한다() {
        PackDefinition pack = pack("qg-twice", "0.85");
        byte[] content = (HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-1\n").getBytes(StandardCharsets.UTF_8);

        // 돌려 보기: 넣지 않고 격리될 행과 점수를 본다. 저장하지 않는다.
        IngestPreview preview = ingest.preview(pack, "src", content, D1, AT);
        assertThat(preview.mapping().quarantined())
            .containsExactly(new QuarantinedRow(3, "B-2", new BigDecimal("0.50"), new BigDecimal("0.85"), List.of("count")));
        assertThat(quarantined.count("qg-twice", null)).isZero();

        IngestResult first = ingest.ingest(pack, "src", "판.csv", content, D1, AT);
        IngestResult again = ingest.ingest(pack, "src", "판.csv", content, D2, AT.plusSeconds(5));

        assertThat(first.mapping().quarantined()).isEqualTo(preview.mapping().quarantined());
        assertThat(again.outcome()).isEqualTo(IngestOutcome.UNCHANGED);
        assertThat(quarantined.list("qg-twice", null, 0, 10)).extracting(QuarantinedRowRecord::id)
            .containsExactly("qg-twice|src|1|3");
    }

    // ── 판정 ─────────────────────────────────────────────────────

    @Test
    void 승인한_행은_그_판의_적용일로_변경_묶음_하나가_되어_들어오고_변동이_생긴다() {
        PackDefinition pack = pack("qg-approve", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-2\nB-3,,0,O-1\n");

        QuarantineDecision decision = ingest.approve(pack, "qg-approve|src|1|3", "reviewer-1", "현장에서 확인했다", AT.plusSeconds(60));

        assertThat(decision.ingest().outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(decision.ingest().editionId()).isEqualTo("qg-approve|src|2");
        assertThat(decision.row().status()).isEqualTo(QuarantineStatus.APPROVED);
        assertThat(decision.row().decidedBy()).isEqualTo("reviewer-1");
        assertThat(decision.row().decidedAt()).isEqualTo(AT.plusSeconds(60));
        assertThat(decision.row().note()).isEqualTo("현장에서 확인했다");
        assertThat(decision.row().releasedEditionId()).isEqualTo("qg-approve|src|2");
        // 넣은 판: 변경 묶음이고 적용일은 격리된 판의 것이다. 격리할 때 읽은 값 그대로 들어간다 (점수를 다시 매기지 않는다).
        Edition released = records.findEdition("qg-approve|src|2").orElseThrow();
        assertThat(released.kind()).isEqualTo(EditionKind.PARTIAL);
        assertThat(released.effectiveDate()).isEqualTo(D1);
        assertThat(records.items("qg-approve|src|2")).extracting(IngestedItem::itemKey).containsExactly("B-1", "B-2");
        assertThat(valuesAt("qg-approve|Base|B-2", D1)).containsOnlyKeys("count", "title");
        assertThat(values.valueAsOf("qg-approve|Base|B-2", "count", D1).orElseThrow().value()).isEqualTo("0");
        assertThat(values.valueAsOf("qg-approve|Base|B-2", "count", D1).orElseThrow().provenance().editionNo()).isEqualTo(2);
        assertThat(records.changeEvents("qg-approve|src|2")).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-2", ChangeKind.ADDED));
        assertThat(records.notices("qg-approve|src|2")).isEmpty();
        // 함께 격리된 다른 행은 판정을 기다린 채다: 승인한 행을 넣은 판이 닫지 않는다. 그것도 승인할 수 있다.
        assertThat(quarantined.find("qg-approve|src|1|4").orElseThrow().status()).isEqualTo(QuarantineStatus.PENDING);
        QuarantineDecision other = ingest.approve(pack, "qg-approve|src|1|4", "reviewer-1", null, AT.plusSeconds(120));
        assertThat(other.ingest().editionId()).isEqualTo("qg-approve|src|3");
        assertThat(other.row().note()).isNull();
        assertThat(records.items("qg-approve|src|3")).extracting(IngestedItem::itemKey).containsExactly("B-1", "B-2", "B-3");
        assertThat(valuesAt("qg-approve|Base|B-3", D1)).containsOnlyKeys("count");
    }

    @Test
    void 반려한_행은_들어오지_않고_두_번_판정하지_못한다() {
        PackDefinition pack = pack("qg-reject", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-2\n");

        QuarantineDecision decision = ingest.reject("qg-reject|src|1|3", "reviewer-2", "잘못 온 행이다", AT.plusSeconds(60));

        assertThat(decision.ingest()).isNull();
        assertThat(decision.row().status()).isEqualTo(QuarantineStatus.REJECTED);
        assertThat(decision.row().releasedEditionId()).isNull();
        assertThat(records.latestEdition("qg-reject", "src").orElseThrow().editionNo()).isEqualTo(1);
        assertThat(entities.find("qg-reject|Base|B-2")).isEmpty();
        // 이미 판정한 행, 없는 행.
        assertThatThrownBy(() -> ingest.approve(pack, "qg-reject|src|1|3", "reviewer-2", null, AT.plusSeconds(90)))
            .isInstanceOfSatisfying(QuarantineDecisionRejectedException.class, e -> {
                assertThat(e.code()).isEqualTo("ALREADY_DECIDED");
                assertThat(e.detail()).isEqualTo("REJECTED");
            });
        assertThatThrownBy(() -> ingest.reject("qg-reject|src|1|3", "reviewer-2", null, AT.plusSeconds(90)))
            .isInstanceOfSatisfying(QuarantineDecisionRejectedException.class,
                    e -> assertThat(e.code()).isEqualTo("ALREADY_DECIDED"));
        for (String missing : List.of("qg-reject|src|1|9", "없는 것", "", "qg\u0000")) {
            assertThatThrownBy(() -> ingest.reject(missing, "reviewer-2", null, AT.plusSeconds(90)))
                .isInstanceOfSatisfying(QuarantineDecisionRejectedException.class,
                        e -> assertThat(e.code()).isEqualTo("NOT_FOUND"));
        }
        // 판정한 사람이 없으면 받지 않는다.
        put(pack, 2, D2, HEADER + "B-1,첫째,1,O-1\nB-3,셋째,0,O-2\n");
        for (String nobody : new String[] { null, "", "  " }) {
            assertThatThrownBy(() -> ingest.reject("qg-reject|src|2|3", nobody, null, AT.plusSeconds(90)))
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(quarantined.find("qg-reject|src|2|3").orElseThrow().status()).isEqualTo(QuarantineStatus.PENDING);
    }

    @Test
    void 새_판이_들어오면_앞_판의_판정하지_않은_격리는_닫히고_승인할_수_없다() {
        PackDefinition pack = pack("qg-supersede", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-2\nB-3,셋째,0,O-2\nB-4,넷째,0,O-2\n");
        ingest.reject("qg-supersede|src|1|5", "reviewer-3", null, AT.plusSeconds(30));

        // 새 판: B-2 는 고쳐져 왔고, B-3 은 그대로다 (새로 격리된다).
        put(pack, 2, D2, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,7,O-2\nB-3,셋째,0,O-2\n");

        assertThat(quarantined.list("qg-supersede", null, 0, 10))
            .extracting(QuarantinedRowRecord::id, QuarantinedRowRecord::status, QuarantinedRowRecord::closedByEditionId)
            .containsExactly(tuple("qg-supersede|src|2|4", QuarantineStatus.PENDING, null),
                    tuple("qg-supersede|src|1|3", QuarantineStatus.SUPERSEDED, "qg-supersede|src|2"),
                    tuple("qg-supersede|src|1|4", QuarantineStatus.SUPERSEDED, "qg-supersede|src|2"),
                    // 이미 판정한 것은 그대로다.
                    tuple("qg-supersede|src|1|5", QuarantineStatus.REJECTED, null));
        assertThatThrownBy(() -> ingest.approve(pack, "qg-supersede|src|1|3", "reviewer-3", null, AT.plusSeconds(90)))
            .isInstanceOfSatisfying(QuarantineDecisionRejectedException.class, e -> {
                assertThat(e.code()).isEqualTo("ALREADY_DECIDED");
                assertThat(e.detail()).isEqualTo("SUPERSEDED");
            });
        // 낡은 행이 새 값을 덮지 않았다.
        assertThat(values.valueAsOf("qg-supersede|Base|B-2", "count", D2).orElseThrow().value()).isEqualTo("7");
        // 새로 격리된 것은 그 판의 적용일로 승인된다.
        QuarantineDecision decision = ingest.approve(pack, "qg-supersede|src|2|4", "reviewer-3", null, AT.plusSeconds(120));
        assertThat(records.findEdition(decision.ingest().editionId()).orElseThrow().effectiveDate()).isEqualTo(D2);
        // 다른 입력 자료의 판은 닫지 않는다.
        PackDefinition two = pack("qg-two-sources", "0.85");
        put(two, 1, D1, HEADER + "B-1,첫째,0,O-1\n");
        ingest.ingest(two, "other-src", "다른 것.csv", (HEADER + "B-9,아홉째,9,O-1\n").getBytes(StandardCharsets.UTF_8), D2,
                AT.plusSeconds(10));
        assertThat(quarantined.find("qg-two-sources|src|1|2").orElseThrow().status()).isEqualTo(QuarantineStatus.PENDING);
    }

    @Test
    void 앞_판이_이어_둔_항목의_행을_승인하면_그_항목이_고쳐진다() {
        PackDefinition pack = pack("qg-approve-change", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\n");
        put(pack, 2, D2, HEADER + "B-1,첫째,0,O-1\n");

        QuarantineDecision decision = ingest.approve(pack, "qg-approve-change|src|2|2", "reviewer-4", null, AT.plusSeconds(60));

        assertThat(records.changeEvents(decision.ingest().editionId())).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-1", ChangeKind.CHANGED));
        assertThat(values.valueAsOf("qg-approve-change|Base|B-1", "count", D2.minusDays(1)).orElseThrow().value()).isEqualTo("1");
        assertThat(values.valueAsOf("qg-approve-change|Base|B-1", "count", D2).orElseThrow().value()).isEqualTo("0");
    }

    @Test
    void 변경_묶음의_행도_격리하고_지우는_행은_점수를_매기지_않는다() {
        PackDefinition pack = pack("qg-partial", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,2,O-1\n");

        // 묶음: B-1 을 지우고, B-2 를 나쁜 값으로 고치고, B-3 을 더한다.
        IngestResult set = ingest.ingest(pack, "src", "묶음.csv",
                ("code,title,count,other,tabnit_change\nB-1,,,,REMOVE\nB-2,둘째,0,O-1,\nB-3,셋째,3,O-1,\n")
                    .getBytes(StandardCharsets.UTF_8),
                D2, AT.plusSeconds(2), EditionKind.PARTIAL);

        assertThat(set.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(set.mapping().quarantined()).extracting(QuarantinedRow::itemKey).containsExactly("B-2");
        assertThat(set.mapping().items()).extracting(IngestedItem::itemKey).containsExactly("B-2", "B-3");
        assertThat(set.mapping().changes()).extracting(ItemChange::itemKey, ItemChange::kind)
            .containsExactly(tuple("B-1", ChangeKind.REMOVED), tuple("B-3", ChangeKind.ADDED));
        assertThat(values.valueAsOf("qg-partial|Base|B-2", "count", D2).orElseThrow().value()).isEqualTo("2");
        // 격리한 행만 든 첫 묶음: 넣을 것이 없지만 격리한 것을 남겨야 하므로 판이 된다.
        PackDefinition only = pack("qg-partial-only", "0.85");
        IngestResult alone = ingest.ingest(only, "src", "묶음.csv", (HEADER + "B-1,첫째,0,O-1\n").getBytes(StandardCharsets.UTF_8),
                D2, AT, EditionKind.PARTIAL);
        assertThat(alone.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(alone.mapping().items()).isEmpty();
        assertThat(quarantined.count("qg-partial-only", QuarantineStatus.PENDING)).isEqualTo(1);
    }

    @Test
    void 엑셀의_수와_날짜의_칸도_격리할_때_읽은_값_그대로_들어온다() {
        // 날짜의 모양이 매핑에 따로 있는 입력 자료: 글자로 적은 날짜는 그 모양으로, 엑셀의 날짜 칸은 표준 표기로 읽힌다.
        MappingDefinition mapping = new MappingDefinition("src", MappingFileFormat.XLSX, "자료", "yyyy.M.d", List.of(),
                List.of("code"), BASE_BY_CODE,
                List.of(new MappedEntity("Base", "code",
                        List.of(new MappedAttribute("title", "title", null, null, null, null, null, null),
                                new MappedAttribute("count", "count", null, null, null, null, null, null),
                                new MappedAttribute("since", "since", null, null, null, null, null, null)))),
                List.of(), null, new BigDecimal("0.85"));
        PackDefinition pack = pack("qg-xlsx", mapping, CONSTRAINTS.formatted("qg-xlsx"));
        byte[] workbook = XlsxFiles.workbook(wb -> {
            org.apache.poi.ss.usermodel.Sheet sheet = wb.createSheet("자료");
            org.apache.poi.ss.usermodel.Row header = sheet.createRow(0);
            String[] names = { "code", "title", "count", "since" };
            for (int c = 0; c < names.length; c++) {
                header.createCell(c).setCellValue(names[c]);
            }
            // 수의 칸에 0, 날짜는 글자로 적었다.
            org.apache.poi.ss.usermodel.Row one = sheet.createRow(1);
            one.createCell(0).setCellValue("B-1");
            one.createCell(1).setCellValue("첫째");
            one.createCell(2).setCellValue(0);
            one.createCell(3).setCellValue("2026.3.5");
            // 날짜의 칸.
            org.apache.poi.ss.usermodel.Row two = sheet.createRow(2);
            two.createCell(0).setCellValue("B-2");
            two.createCell(2).setCellValue(0);
            org.apache.poi.ss.usermodel.Cell date = two.createCell(3);
            org.apache.poi.ss.usermodel.CellStyle style = wb.createCellStyle();
            style.setDataFormat(wb.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd"));
            date.setCellStyle(style);
            date.setCellValue(java.time.LocalDate.parse("2026-04-07"));
        });
        IngestResult first = ingest.ingest(pack, "src", "판.xlsx", workbook, D1, AT);
        assertThat(first.mapping().quarantined()).extracting(QuarantinedRow::itemKey).containsExactly("B-1", "B-2");

        ingest.approve(pack, "qg-xlsx|src|1|2", "reviewer-5", null, AT.plusSeconds(10));
        ingest.approve(pack, "qg-xlsx|src|1|3", "reviewer-5", null, AT.plusSeconds(20));

        assertThat(valuesNow("qg-xlsx|Base|B-1", D1)).containsExactlyInAnyOrderEntriesOf(
                Map.of("title", "첫째", "count", "0", "since", "2026-03-05"));
        assertThat(valuesNow("qg-xlsx|Base|B-2", D1)).containsExactlyInAnyOrderEntriesOf(Map.of("count", "0", "since", "2026-04-07"));
    }

    @Test
    void 값에_특수한_글자가_든_행도_적어_둔_그대로_들어온다() {
        PackDefinition pack = pack("qg-chars", "0.85");
        String title = "쉼표, \"따옴표\" \\ 역빗금 | 막대\t탭";
        put(pack, 1, D1, HEADER + "\"B|1\",\"쉼표, \"\"따옴표\"\" \\ 역빗금 | 막대\t탭\",0,O-1\n");

        assertThat(quarantined.list("qg-chars", null, 0, 10)).singleElement().satisfies(row -> {
            assertThat(row.itemKey()).isEqualTo("B\\|1");
            assertThat(row.cells().get(1).value()).isEqualTo(title);
        });
        String id = quarantined.list("qg-chars", null, 0, 10).get(0).id();
        ingest.approve(pack, id, "reviewer-6", null, AT.plusSeconds(10));

        assertThat(values.valueAsOf("qg-chars|Base|B\\|1", "title", D1).orElseThrow().value()).isEqualTo(title);
    }

    // ── 검토가 짚은 것 ────────────────────────────────────────────

    @Test
    void 승인한_행의_값이_이미_있는_값과_부딪혀_들어가지_못하면_승인하지_않고_아무것도_바뀌지_않는다() {
        PackDefinition pack = pack("qg-conflict", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,0,O-1\n");
        // 그 사이에 다른 입력 자료가 같은 개체의 같은 속성에 값을 넣었다.
        assertThat(ingest.ingest(pack, "other-src", "다른 것.csv", (HEADER + "B-1,다른 제목,5,O-1\n").getBytes(StandardCharsets.UTF_8),
                D1, AT.plusSeconds(5)).outcome()).isEqualTo(IngestOutcome.ACCEPTED);

        assertThatThrownBy(() -> ingest.approve(pack, "qg-conflict|src|1|2", "reviewer-10", null, AT.plusSeconds(60)))
            .isInstanceOfSatisfying(QuarantineDecisionRejectedException.class, e -> {
                assertThat(e.code()).isEqualTo("RELEASE_REJECTED");
                assertThat(e.detail()).isEqualTo("OVERLAPS_STORED_VALUE");
                assertThat(e.getMessage()).contains("부딪혀");
            });

        // 아무것도 바뀌지 않았다: 판이 생기지 않았고, 그 행은 판정을 기다리고, 다른 입력 자료의 값이 그대로다.
        assertThat(records.latestEdition("qg-conflict", "src").orElseThrow().editionNo()).isEqualTo(1);
        assertThat(quarantined.find("qg-conflict|src|1|2").orElseThrow().status()).isEqualTo(QuarantineStatus.PENDING);
        assertThat(values.valueAsOf("qg-conflict|Base|B-1", "count", D1).orElseThrow().value()).isEqualTo("5");
        // 반려는 된다.
        assertThat(ingest.reject("qg-conflict|src|1|2", "reviewer-10", null, AT.plusSeconds(70)).row().status())
            .isEqualTo(QuarantineStatus.REJECTED);
    }

    @Test
    void 승인한_행에_적힌_기간이_이미_지났으면_그_값이_들어가지_못하므로_승인하지_않는다() {
        // 수의 유효기간을 열에서 읽는 매핑.
        MappingDefinition periods = new MappingDefinition("src", MappingFileFormat.CSV, null, null, List.of(), List.of("code"),
                BASE_BY_CODE,
                List.of(new MappedEntity("Base", "code",
                        List.of(new MappedAttribute("title", "title", null, null, null, null, null, null),
                                new MappedAttribute("count", "count", "from", "to", null, null, null, null)))),
                List.of(), null, new BigDecimal("0.85"));
        PackDefinition pack = pack("qg-past", periods, CONSTRAINTS.formatted("qg-past"));
        // 첫 전체 판: 수의 적힌 기간이 적용일보다 앞에서 끝난다. 수가 0 이라 격리된다.
        assertThat(put(pack, 1, D2, "code,title,count,from,to\nB-1,첫째,0,2020-01-01,2021-01-01\n").mapping().quarantined())
            .extracting(QuarantinedRow::itemKey)
            .containsExactly("B-1");

        assertThatThrownBy(() -> ingest.approve(pack, "qg-past|src|1|2", "reviewer-11", null, AT.plusSeconds(60)))
            .isInstanceOfSatisfying(QuarantineDecisionRejectedException.class, e -> {
                assertThat(e.code()).isEqualTo("RELEASE_REJECTED");
                assertThat(e.detail()).isEqualTo("ALREADY_PAST");
            });

        assertThat(records.latestEdition("qg-past", "src").orElseThrow().editionNo()).isEqualTo(1);
        assertThat(quarantined.find("qg-past|src|1|2").orElseThrow().status()).isEqualTo(QuarantineStatus.PENDING);
        assertThat(entities.find("qg-past|Base|B-1")).isEmpty();
    }

    @Test
    void 변경_묶음은_담긴_키의_격리만_닫고_남은_행은_그_뒤에도_승인할_수_있다() {
        PackDefinition pack = pack("qg-partial-close", "0.85");
        // 전체 판: B-2, B-3, B-4 가 격리된다.
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-1\nB-3,셋째,0,O-1\nB-4,넷째,0,O-1\n");

        // 더 늦은 날의 묶음: B-3 을 고쳐 담고, B-4 를 지운다고 적고 (앞 판에 없는 키라 건너뛴다), B-9 를 더한다. B-2 는 담지 않았다.
        IngestResult set = ingest.ingest(pack, "src", "묶음.csv",
                ("code,title,count,other,tabnit_change\nB-3,셋째,3,O-1,\nB-4,,,,REMOVE\nB-9,아홉째,9,O-1,\n")
                    .getBytes(StandardCharsets.UTF_8),
                D2, AT.plusSeconds(2), EditionKind.PARTIAL);

        assertThat(set.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        // 다시 판단한 키 (B-3)의 격리만 닫혔다. 담지 않은 B-2 와, 건너뛴 행의 B-4 (판단되지 않았다)는 판정을 기다린다.
        assertThat(quarantined.list("qg-partial-close", null, 0, 10))
            .extracting(QuarantinedRowRecord::itemKey, QuarantinedRowRecord::status, QuarantinedRowRecord::closedByEditionId)
            .containsExactly(tuple("B-2", QuarantineStatus.PENDING, null),
                    tuple("B-3", QuarantineStatus.SUPERSEDED, "qg-partial-close|src|2"),
                    tuple("B-4", QuarantineStatus.PENDING, null));
        assertThatThrownBy(() -> ingest.approve(pack, "qg-partial-close|src|1|4", "reviewer-9", null, AT.plusSeconds(30)))
            .isInstanceOfSatisfying(QuarantineDecisionRejectedException.class,
                    e -> assertThat(e.code()).isEqualTo("ALREADY_DECIDED"));

        // 남은 B-2 를 승인한다: 마지막 판 (묶음)이 더 늦은 날이므로 그 날로 들어간다 (앞선 날로는 넣을 수 없다).
        QuarantineDecision decision = ingest.approve(pack, "qg-partial-close|src|1|3", "reviewer-9", null, AT.plusSeconds(60));

        assertThat(decision.ingest().outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.findEdition(decision.ingest().editionId()).orElseThrow().effectiveDate()).isEqualTo(D2);
        assertThat(values.valueAsOf("qg-partial-close|Base|B-2", "count", D2).orElseThrow().value()).isEqualTo("0");
        assertThat(values.valueAsOf("qg-partial-close|Base|B-2", "count", D2.minusDays(1))).isEmpty();
        assertThat(records.items(decision.ingest().editionId())).extracting(IngestedItem::itemKey)
            .containsExactly("B-1", "B-2", "B-3", "B-9");
        // 판이 되지 않는 묶음 (지금의 자료와 같다)도 담긴 키의 격리를 닫는다: 닫히는가가 다른 행이 바뀌었는가에 달려 있지 않다.
        PackDefinition same = pack("qg-partial-same", "0.85");
        put(same, 1, D1, HEADER + "B-1,첫째,1,O-1\n");
        put(same, 2, D2, HEADER + "B-1,첫째,0,O-1\n");
        assertThat(quarantined.find("qg-partial-same|src|2|2").orElseThrow().status()).isEqualTo(QuarantineStatus.PENDING);
        IngestResult unchanged = ingest.ingest(same, "src", "묶음.csv", (HEADER + "B-1,첫째,1,O-1\n").getBytes(StandardCharsets.UTF_8),
                D2, AT.plusSeconds(3), EditionKind.PARTIAL);
        assertThat(unchanged.outcome()).isEqualTo(IngestOutcome.UNCHANGED);
        assertThat(quarantined.find("qg-partial-same|src|2|2").orElseThrow())
            .extracting(QuarantinedRowRecord::status, QuarantinedRowRecord::closedByEditionId)
            .containsExactly(QuarantineStatus.SUPERSEDED, "qg-partial-same|src|2");
        assertThat(values.valueAsOf("qg-partial-same|Base|B-1", "count", D2).orElseThrow().value()).isEqualTo("1");
        // 건너뛴 행의 키는 닫지 않는다: 그 행은 판단되지 않았다. 판이 되지 않는 묶음에서도, 판이 되는 묶음에서도 같다.
        PackDefinition skipped = pack("qg-partial-skip", "0.85");
        put(skipped, 1, D1, HEADER + "B-1,첫째,1,O-1\n");
        put(skipped, 2, D2, HEADER + "B-1,첫째,0,O-1\n");
        IngestResult nothing = ingest.ingest(skipped, "src", "묶음.csv",
                (HEADER + "B-1,첫째,많음,O-1\n").getBytes(StandardCharsets.UTF_8), D2, AT.plusSeconds(3), EditionKind.PARTIAL);
        assertThat(nothing.outcome()).isEqualTo(IngestOutcome.UNCHANGED);
        assertThat(nothing.mapping().notices()).extracting(IngestNotice::code).containsExactly("INVALID_VALUE");
        assertThat(quarantined.find("qg-partial-skip|src|2|2").orElseThrow().status()).isEqualTo(QuarantineStatus.PENDING);
        IngestResult withOther = ingest.ingest(skipped, "src", "묶음 2.csv",
                (HEADER + "B-1,첫째,많음,O-1\nB-7,일곱째,7,O-1\n").getBytes(StandardCharsets.UTF_8), D2, AT.plusSeconds(4),
                EditionKind.PARTIAL);
        assertThat(withOther.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(quarantined.find("qg-partial-skip|src|2|2").orElseThrow().status()).isEqualTo(QuarantineStatus.PENDING);
        // 앞 판의 항목을 지우는 행은 판단한 것이다: 그 키의 격리를 닫는다.
        ingest.ingest(skipped, "src", "묶음 3.csv", ("code,title,count,other,tabnit_change\nB-1,,,,REMOVE\n").getBytes(StandardCharsets.UTF_8),
                D2, AT.plusSeconds(5), EditionKind.PARTIAL);
        assertThat(quarantined.find("qg-partial-skip|src|2|2").orElseThrow().status()).isEqualTo(QuarantineStatus.SUPERSEDED);
        // 승인한 행도 다음 전체 판에서 다시 판단된다: 같은 파일을 승인한 뒤에 다시 올리면 새 판이 되고 다시 격리된다.
        PackDefinition again = pack("qg-again", "0.85");
        String file = HEADER + "B-1,첫째,0,O-1\n";
        put(again, 1, D1, file);
        ingest.approve(again, "qg-again|src|1|2", "reviewer-9", null, AT.plusSeconds(30));
        IngestResult repeated = put(again, 100, D2, file);
        assertThat(repeated.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(repeated.mapping().changes()).isEmpty();
        assertThat(repeated.mapping().quarantined()).extracting(QuarantinedRow::itemKey).containsExactly("B-1");
        assertThat(values.valueAsOf("qg-again|Base|B-1", "count", D2).orElseThrow().value()).isEqualTo("0");
        // 그 뒤의 전체 판은 남은 것을 모두 닫는다 (그 판에 없는 키의 것도).
        // (받은 때는 앞의 승인보다 뒤여야 한다.)
        assertThat(put(pack, 105, D3, HEADER + "B-1,첫째,1,O-1\nB-5,다섯째,0,O-1\n").outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(quarantined.list("qg-partial-close", QuarantineStatus.PENDING, 0, 10)).extracting(QuarantinedRowRecord::itemKey)
            .containsExactly("B-5");
        assertThat(ingest.ingest(pack, "src", "묶음 2.csv", ("code,title,count,other\nB-6,여섯째,0,O-1\n").getBytes(StandardCharsets.UTF_8),
                D3, AT.plusSeconds(106), EditionKind.PARTIAL).outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(quarantined.count("qg-partial-close", QuarantineStatus.PENDING)).isEqualTo(2);
        assertThat(put(pack, 107, D3.plusDays(1), HEADER + "B-1,첫째,1,O-1\n").outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(quarantined.count("qg-partial-close", QuarantineStatus.PENDING)).isZero();
    }

    @Test
    void 매핑이_읽는_열의_칸만_적어_두고_전체_판의_예약_열은_승인할_때_지우기가_되지_않는다() {
        PackDefinition pack = pack("qg-kept", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\n");

        // 전체 판에 매핑이 읽지 않는 열 (memo)과 변경 묶음의 예약 열이 있다. 전체 판은 예약 열을 읽지 않는다: B-1 의 행은
        // 점수로 격리된다 (지워지지 않는다).
        IngestResult second = put(pack, 2, D2, "code,memo,title,count,other,tabnit_change\nB-1,남기지 않을 메모,첫째,0,O-1,REMOVE\n");

        assertThat(second.mapping().quarantined()).extracting(QuarantinedRow::itemKey).containsExactly("B-1");
        assertThat(second.mapping().changes()).isEmpty();
        QuarantinedRowRecord held = quarantined.find("qg-kept|src|2|2").orElseThrow();
        // 적어 둔 칸: 매핑이 읽는 열만, 파일의 열의 차례대로. 메모와 예약 열은 없다.
        assertThat(held.cells()).containsExactly(new QuarantinedRowRecord.Cell("code", "B-1"),
                new QuarantinedRowRecord.Cell("title", "첫째"), new QuarantinedRowRecord.Cell("count", "0"),
                new QuarantinedRowRecord.Cell("other", "O-1"));

        // 승인은 넣는 것이다: 그 항목이 고쳐진다. 지워지지 않는다.
        QuarantineDecision decision = ingest.approve(pack, held.id(), "reviewer-7", null, AT.plusSeconds(60));

        assertThat(records.changeEvents(decision.ingest().editionId())).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-1", ChangeKind.CHANGED));
        assertThat(values.valueAsOf("qg-kept|Base|B-1", "count", D2).orElseThrow().value()).isEqualTo("0");
        assertThat(values.valueAsOf("qg-kept|Base|B-1", "title", D2).orElseThrow().value()).isEqualTo("첫째");
    }

    @Test
    void 같은_개체를_두_번_적는_매핑에서도_걸린_속성을_한_번씩만_세고_아주_긴_칸도_되읽는다() {
        // 같은 유형과 같은 키 열의 개체 정의가 둘이다: 하나는 제목을, 하나는 수를 적는다.
        MappingDefinition twice = new MappingDefinition("src", MappingFileFormat.CSV, null, null, List.of(), List.of("code"),
                BASE_BY_CODE,
                List.of(new MappedEntity("Base", "code", List.of(new MappedAttribute("title", "title", null, null, null, null, null, null))),
                        new MappedEntity("Base", "code", List.of(new MappedAttribute("count", "count", null, null, null, null, null, null)))),
                List.of(), null, new BigDecimal("0.85"));
        PackDefinition pack = pack("qg-twice-entity", twice, CONSTRAINTS.formatted("qg-twice-entity"));
        String longTitle = "가".repeat(300_000);

        // 걸린 속성은 둘 (제목, 수)이다. 넷이 아니다: 수 하나를 어기면 0.50 이다.
        IngestResult result = put(pack, 1, D1, "code,title,count\nB-1," + longTitle + ",0\nB-2,둘째,2\n");

        assertThat(result.mapping().quarantined())
            .containsExactly(new QuarantinedRow(2, "B-1", new BigDecimal("0.50"), new BigDecimal("0.85"), List.of("count")));
        assertThat(quarantined.find("qg-twice-entity|src|1|2").orElseThrow().cells().get(1).value()).isEqualTo(longTitle);
        ingest.approve(pack, "qg-twice-entity|src|1|2", "reviewer-8", null, AT.plusSeconds(60));
        assertThat(values.valueAsOf("qg-twice-entity|Base|B-1", "title", D1).orElseThrow().value()).isEqualTo(longTitle);
    }

    // ── 도우미 ──────────────────────────────────────────────────

    // ── 판정을 남겨 다음에 자동으로 처리한다 (카드 C-29, D3 6절 "품질 게이트", D2 AD-531) ─────────────────

    private final QuarantineRules rules = new QuarantineRules(LinkTestDatabase.dataSource());

    @Test
    void 승인을_남기면_같은_키의_행이_같은_값으로_다시_왔을_때_격리하지_않고_넣으며_어느_판정에서_왔는지_남는다() {
        PackDefinition pack = pack("qr-approve", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-2\n");

        QuarantineDecision decision = ingest.approve(pack, "qr-approve|src|1|3", "reviewer-1", "늘 이렇다", AT.plusSeconds(60), true);

        // 판정과 함께 규칙이 남는다: 누가 언제 어느 행을 보고 남겼는지.
        QuarantineRule rule = decision.rule();
        assertThat(rule.decision()).isEqualTo(QuarantineStatus.APPROVED);
        assertThat(rule.packId()).isEqualTo("qr-approve");
        assertThat(rule.inputSourceId()).isEqualTo("src");
        assertThat(rule.itemKey()).isEqualTo("B-2");
        assertThat(rule.sourceRowId()).isEqualTo("qr-approve|src|1|3");
        assertThat(rule.createdBy()).isEqualTo("reviewer-1");
        assertThat(rule.createdAt()).isEqualTo(AT.plusSeconds(60));
        assertThat(rule.active()).isTrue();
        assertThat(rules.list("qr-approve", 0, 10)).containsExactly(rule);
        // 다음 전체 판: 같은 행이 그대로 왔고 (올린 파일을 고치지 않았다) 새 행 하나가 같은 결함으로 왔다.
        IngestResult next = later(pack, D2, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-2\nB-3,셋째,0,O-2\n");

        assertThat(next.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        // B-2 는 격리되지 않고 그 판에 들어 있다. B-3 은 처음 본 행이라 판정을 기다린다.
        assertThat(next.mapping().items()).extracting(IngestedItem::itemKey).containsExactly("B-1", "B-2");
        assertThat(next.mapping().quarantined()).extracting(QuarantinedRow::rowNo, QuarantinedRow::itemKey, QuarantinedRow::status,
                QuarantinedRow::ruleId)
            .containsExactly(tuple(3, "B-2", QuarantineStatus.AUTO_APPROVED, rule.id()),
                    tuple(4, "B-3", QuarantineStatus.PENDING, null));
        assertThat(next.mapping().notices())
            .extracting(IngestNotice::kind, IngestNotice::rowNo, IngestNotice::code, IngestNotice::subject)
            .containsExactly(tuple("AUTO_DECIDED_ROW", 3, "RULE_APPROVED", "B-2"),
                    tuple("QUARANTINED_ROW", 4, "BELOW_THRESHOLD", "B-3"));
        // 승인해 넣어 둔 값이 그대로 이어진다: 바뀐 것이 없다.
        assertThat(records.changeEvents(next.editionId())).isEmpty();
        assertThat(values.valueAsOf("qr-approve|Base|B-2", "count", D2).orElseThrow().value()).isEqualTo("0");
        // 저장된 줄: 자동 승인이고 어느 규칙에서 왔는지가 있다. 사람이 판정한 것이 아니다.
        QuarantinedRowRecord auto = quarantined.find(next.editionId() + "|3").orElseThrow();
        assertThat(auto.status()).isEqualTo(QuarantineStatus.AUTO_APPROVED);
        assertThat(auto.ruleId()).isEqualTo(rule.id());
        assertThat(auto.decidedBy()).isNull();
        // 판정한 때는 그 판을 받은 때다.
        assertThat(auto.decidedAt()).isEqualTo(AT.plusSeconds(300));
        assertThat(quarantined.find(next.editionId() + "|4").orElseThrow().ruleId()).isNull();
        assertThat(quarantined.count("qr-approve", QuarantineStatus.PENDING)).isEqualTo(1);
        assertThat(rules.list("qr-approve", 0, 10).get(0).appliedCount()).isEqualTo(1);
    }

    @Test
    void 값이_하나라도_달라진_행과_다른_키의_행에는_남긴_판정을_적용하지_않는다() {
        PackDefinition pack = pack("qr-narrow", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-2\n");
        ingest.approve(pack, "qr-narrow|src|1|3", "reviewer-1", null, AT.plusSeconds(60), true);

        // B-2 의 제목이 달라졌다 (어긴 속성은 같다). B-9 는 키만 다르고 나머지 칸이 같다.
        IngestResult next = later(pack, D2, HEADER + "B-1,첫째,1,O-1\nB-2,고친 둘째,0,O-2\nB-9,둘째,0,O-2\n");

        assertThat(next.mapping().quarantined()).extracting(QuarantinedRow::itemKey, QuarantinedRow::status)
            .containsExactly(tuple("B-2", QuarantineStatus.PENDING), tuple("B-9", QuarantineStatus.PENDING));
        // 승인해 넣어 둔 B-2 의 값은 그대로 이어진다 (격리된 행은 그 판에서 뺀 것이다).
        assertThat(values.valueAsOf("qr-narrow|Base|B-2", "title", D2).orElseThrow().value()).isEqualTo("둘째");
    }

    @Test
    void 반려를_남기면_같은_행이_다시_와도_넣지_않고_판정을_기다리는_줄에_쌓이지_않는다() {
        PackDefinition pack = pack("qr-reject", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-2\n");

        QuarantineDecision decision = ingest.reject("qr-reject|src|1|3", "reviewer-2", "잘못 오는 행이다", AT.plusSeconds(60), true);
        assertThat(decision.rule().decision()).isEqualTo(QuarantineStatus.REJECTED);

        IngestResult next = later(pack, D2, HEADER + "B-1,고친 첫째,1,O-1\nB-2,둘째,0,O-2\n");

        assertThat(next.mapping().items()).extracting(IngestedItem::itemKey).containsExactly("B-1");
        assertThat(next.mapping().quarantined()).extracting(QuarantinedRow::itemKey, QuarantinedRow::status, QuarantinedRow::ruleId)
            .containsExactly(tuple("B-2", QuarantineStatus.AUTO_REJECTED, decision.rule().id()));
        assertThat(next.mapping().notices()).extracting(IngestNotice::kind, IngestNotice::code, IngestNotice::subject)
            .containsExactly(tuple("AUTO_DECIDED_ROW", "RULE_REJECTED", "B-2"));
        assertThat(entities.find("qr-reject|Base|B-2")).isEmpty();
        assertThat(quarantined.count("qr-reject", QuarantineStatus.PENDING)).isZero();
        assertThat(quarantined.find("qr-reject|src|2|3").orElseThrow().status()).isEqualTo(QuarantineStatus.AUTO_REJECTED);
        // 자동으로 반려한 줄은 사람이 다시 판정할 수 없다.
        assertThatThrownBy(() -> ingest.approve(pack, "qr-reject|src|2|3", "reviewer-2", null, AT.plusSeconds(90)))
            .isInstanceOfSatisfying(QuarantineDecisionRejectedException.class,
                    e -> assertThat(e.code()).isEqualTo("ALREADY_DECIDED"));
    }

    @Test
    void 남긴_판정을_끄면_다음부터는_다시_격리해_사람이_본다() {
        PackDefinition pack = pack("qr-off", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-2\n");
        QuarantineRule rule = ingest.reject("qr-off|src|1|3", "reviewer-1", null, AT.plusSeconds(60), true).rule();

        QuarantineRule off = rules.disable(rule.id(), "reviewer-9", AT.plusSeconds(120));

        assertThat(off.active()).isFalse();
        assertThat(off.disabledBy()).isEqualTo("reviewer-9");
        assertThat(off.disabledAt()).isEqualTo(AT.plusSeconds(120));
        assertThat(rules.find(rule.id()).orElseThrow()).isEqualTo(off);
        // 이미 끈 것을 다시 끄지 못한다. 없는 것도.
        assertThatThrownBy(() -> rules.disable(rule.id(), "reviewer-9", AT.plusSeconds(130)))
            .isInstanceOfSatisfying(QuarantineDecisionRejectedException.class,
                    e -> assertThat(e.code()).isEqualTo("RULE_ALREADY_DISABLED"));
        assertThatThrownBy(() -> rules.disable(999_999_999L, "reviewer-9", AT.plusSeconds(130)))
            .isInstanceOfSatisfying(QuarantineDecisionRejectedException.class,
                    e -> assertThat(e.code()).isEqualTo("RULE_NOT_FOUND"));

        IngestResult next = later(pack, D2, HEADER + "B-1,고친 첫째,1,O-1\nB-2,둘째,0,O-2\n");
        assertThat(next.mapping().quarantined()).extracting(QuarantinedRow::itemKey, QuarantinedRow::status)
            .containsExactly(tuple("B-2", QuarantineStatus.PENDING));
        // 끈 뒤에 같은 행을 다시 판정해 남길 수 있다: 새 규칙이 생기고 옛것은 꺼진 채 남는다.
        QuarantineRule again = ingest.reject("qr-off|src|2|3", "reviewer-1", null, AT.plusSeconds(200), true).rule();
        assertThat(again.id()).isNotEqualTo(rule.id());
        assertThat(rules.list("qr-off", 0, 10)).extracting(QuarantineRule::id, QuarantineRule::active)
            .containsExactly(tuple(again.id(), true), tuple(rule.id(), false));
        assertThat(rules.count("qr-off")).isEqualTo(2);
    }

    @Test
    void 돌려_보기도_남긴_판정대로_가리고_같은_판을_두_번_넣은_결과는_한_번_넣은_것과_같다() {
        PackDefinition pack = pack("qr-preview", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-2\nB-3,,0,O-1\n");
        ingest.approve(pack, "qr-preview|src|1|3", "reviewer-1", null, AT.plusSeconds(60), true);
        ingest.reject("qr-preview|src|1|4", "reviewer-1", null, AT.plusSeconds(70), true);
        byte[] content = (HEADER + "B-1,고친 첫째,1,O-1\nB-2,둘째,0,O-2\nB-3,,0,O-1\n").getBytes(StandardCharsets.UTF_8);

        IngestPreview preview = ingest.preview(pack, "src", content, D2, AT.plusSeconds(100));
        int before = quarantined.count("qr-preview", null);
        IngestResult first = ingest.ingest(pack, "src", "판.csv", content, D2, AT.plusSeconds(100));
        IngestResult again = ingest.ingest(pack, "src", "판.csv", content, D3, AT.plusSeconds(110));

        assertThat(preview.mapping().quarantined()).extracting(QuarantinedRow::itemKey, QuarantinedRow::status)
            .containsExactly(tuple("B-2", QuarantineStatus.AUTO_APPROVED), tuple("B-3", QuarantineStatus.AUTO_REJECTED));
        assertThat(first.mapping().quarantined()).isEqualTo(preview.mapping().quarantined());
        assertThat(first.mapping().notices()).isEqualTo(preview.mapping().notices());
        // 돌려 보기는 아무것도 남기지 않았다. 넣은 것은 두 줄을 남겼고, 같은 파일을 다시 넣으면 판이 생기지 않는다.
        assertThat(before).isEqualTo(2);
        assertThat(again.outcome()).isEqualTo(IngestOutcome.UNCHANGED);
        assertThat(quarantined.count("qr-preview", null)).isEqualTo(4);
    }

    @Test
    void 남긴_판정은_그_입력_자료의_것이고_틀린_값은_거부한다() {
        PackDefinition pack = pack("qr-input", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-2\n");
        QuarantineRule rule = ingest.approve(pack, "qr-input|src|1|3", "reviewer-1", null, AT.plusSeconds(60), true).rule();

        // 다른 Pack 의 같은 키, 같은 칸의 행에는 닿지 않는다.
        PackDefinition other = pack("qr-input-other", "0.85");
        IngestResult elsewhere = ingest.ingest(other, "src", "판.csv",
                (HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-2\n").getBytes(StandardCharsets.UTF_8), D1, AT);
        assertThat(elsewhere.mapping().quarantined()).extracting(QuarantinedRow::status).containsExactly(QuarantineStatus.PENDING);
        assertThat(rules.list("qr-input-other", 0, 10)).isEmpty();

        assertThatThrownBy(() -> rules.list("qr-input", -1, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> rules.list("qr-input", 0, 0)).isInstanceOf(IllegalArgumentException.class);
        for (String nobody : new String[] { null, "", "  " }) {
            assertThatThrownBy(() -> rules.disable(rule.id(), nobody, AT)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(rules.find(rule.id()).orElseThrow().active()).isTrue();
    }

    @Test
    void 변경_묶음의_행도_남긴_판정대로_처리하고_지운다고_적은_행에는_쓰지_않는다() {
        PackDefinition pack = pack("qr-partial", "0.85");
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,0,O-2\n");
        QuarantineRule rule = ingest.approve(pack, "qr-partial|src|1|3", "reviewer-1", null, AT.plusSeconds(60), true).rule();

        // 같은 값의 행이 변경 묶음에 담겨 왔다: 격리하지 않고 넣는다. 바뀌는 것이 없어도 그 줄을 남기려고 판이 된다.
        IngestResult set = ingest.ingest(pack, "src", "묶음 가.csv",
                "code,title,count,other,tabnit_change\nB-2,둘째,0,O-2,\n".getBytes(StandardCharsets.UTF_8), D2,
                AT.plusSeconds(300), EditionKind.PARTIAL);
        assertThat(set.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(set.mapping().changes()).isEmpty();
        assertThat(set.mapping().quarantined()).extracting(QuarantinedRow::status, QuarantinedRow::ruleId)
            .containsExactly(org.assertj.core.groups.Tuple.tuple(QuarantineStatus.AUTO_APPROVED, rule.id()));

        // 같은 칸에 지운다고 적은 행: 점수를 매기지 않으므로 남긴 판정도 쓰이지 않는다. 그 항목이 지워진다.
        IngestResult removal = ingest.ingest(pack, "src", "묶음 나.csv",
                "code,title,count,other,tabnit_change\nB-2,둘째,0,O-2,REMOVE\n".getBytes(StandardCharsets.UTF_8), D3,
                AT.plusSeconds(400), EditionKind.PARTIAL);
        assertThat(removal.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(removal.mapping().quarantined()).isEmpty();
        assertThat(removal.mapping().changes()).hasSize(1);
        assertThat(rules.find(rule.id()).orElseThrow().appliedCount()).isEqualTo(1);
    }

    /** 판정한 뒤에 받은 판 (받은 때가 판정한 때보다 뒤다). */
    private IngestResult later(PackDefinition pack, LocalDate effectiveDate, String csv) {
        return ingest.ingest(pack, "src", "뒤의 판.csv", csv.getBytes(StandardCharsets.UTF_8), effectiveDate, AT.plusSeconds(300));
    }

    private IngestResult put(PackDefinition pack, int no, LocalDate effectiveDate, String csv) {
        return ingest.ingest(pack, "src", "판 " + no + ".csv", csv.getBytes(StandardCharsets.UTF_8), effectiveDate,
                AT.plusSeconds(no));
    }

    private Map<String, String> valuesAt(String entityId, LocalDate asOf) {
        return valuesNow(entityId, asOf);
    }

    private Map<String, String> valuesNow(String entityId, LocalDate asOf) {
        Map<String, String> found = new TreeMap<>();
        for (AttributeValue value : values.valuesAsOf(entityId, asOf)) {
            found.put(value.attributeName(), value.value());
        }
        return found;
    }

    private static PackDefinition pack(String packId, String threshold) {
        return pack(packId, threshold, CONSTRAINTS.formatted(packId));
    }

    private static PackDefinition pack(String packId, String threshold, String constraints) {
        return pack(packId, mapping("src", threshold), constraints);
    }

    /** 유형 Base 의 개체에 제목과 수를 넣고 Other 로 잇는 매핑. 열: code, title, count, other. */
    private static MappingDefinition mapping(String inputSourceId, String threshold) {
        return new MappingDefinition(inputSourceId, MappingFileFormat.CSV, null, null, List.of(), List.of("code"), BASE_BY_CODE,
                List.of(new MappedEntity("Base", "code",
                        List.of(new MappedAttribute("title", "title", null, null, null, null, null, null),
                                new MappedAttribute("count", "count", null, null, null, null, null, null)))),
                List.of(new MappedRelation("links", BASE_BY_CODE, new MappedEntityRef("Other", "other"), null, null)), null,
                threshold == null ? null : new BigDecimal(threshold));
    }

    private static PackDefinition pack(String packId, MappingDefinition mapping, String constraints) {
        return new PackDefinition(packId, "이름표", 3, AT,
                List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null),
                        new EntityTypeDefinition("Other", "다른 것", List.of(), null)),
                List.of(new RelationTypeDefinition("links", "잇는다", "Base", "Other", PackImpactDirection.SOURCE_TO_TARGET)),
                List.of(new AttributeDefinition("count", "수", "Base", ValueFormat.INTEGER),
                        new AttributeDefinition("since", "부터", "Base", ValueFormat.DATE),
                        new AttributeDefinition("title", "제목", "Base", ValueFormat.STRING)),
                List.of(), List.of(mapping, mapping("other-src", null)), List.of(), constraints);
    }
}
