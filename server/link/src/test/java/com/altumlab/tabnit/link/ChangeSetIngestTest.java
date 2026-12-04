package com.altumlab.tabnit.link;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.altumlab.tabnit.core.AttributeValue;
import com.altumlab.tabnit.core.AttributeValueQuery;
import com.altumlab.tabnit.core.RelationQuery;
import com.altumlab.tabnit.core.ValidityPeriod;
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
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * C-19 수용 기준: "일부만 담은 변경 묶음"을 판의 한 종류로 받는다 (D3 6절 "변경 묶음", D5 5절, D6 7절, D2 AD-494).
 *
 * <p>묶음의 뜻은 등식 하나다: 묶음을 넣은 결과 (저장된 값과 관계, 항목, 변동 이벤트)는 "앞 판의 항목 전체에서 지울 키를
 * 빼고 담긴 행으로 덮은 것"을 전체 판으로 넣은 결과와 같다. 일반 시험이다: 이름과 자료는 모두 지어낸 것이고 시험마다
 * 다른 Pack 식별자를 쓴다.
 */
class ChangeSetIngestTest {

    private static final Instant AT = Instant.parse("2026-03-02T01:00:00Z");

    private static final LocalDate D1 = LocalDate.parse("2026-03-01");

    private static final LocalDate D2 = LocalDate.parse("2026-06-01");

    private static final LocalDate D3 = LocalDate.parse("2026-09-01");

    private static final MappedEntityRef BASE_BY_CODE = new MappedEntityRef("Base", "code");

    private static final String HEADER = "code,title,count,other\n";

    /** 묶음의 머리글: 같은 열에 예약 열 하나. */
    private static final String SET_HEADER = "code,title,count,other,tabnit_change\n";

    private final EditionIngest ingest = new EditionIngest(LinkTestDatabase.dataSource());

    private final EditionRecords records = new EditionRecords(LinkTestDatabase.dataSource());

    private final RelationQuery relations = new RelationQuery(LinkTestDatabase.dataSource());

    private final AttributeValueQuery values = new AttributeValueQuery(LinkTestDatabase.dataSource());

    // ── 등식 ─────────────────────────────────────────────────────

    @Test
    void 묶음을_넣은_결과는_같은_내용을_전체_판으로_넣은_결과와_같다() {
        String first = HEADER + "B-1,첫째,1,O-1\nB-2,둘째,2,O-2\nB-3,셋째,3,O-3\n";
        // 묶음: B-2 를 고치고, B-3 을 지우고, B-4 를 더한다. B-1 은 담지 않는다.
        PackDefinition partial = pack("cs-eq-partial", full());
        put(partial, 1, D1, first);
        IngestResult set = putSet(partial, 2, D2, SET_HEADER + "B-2,고친 둘째,2,O-2,UPSERT\nB-3,,,,REMOVE\nB-4,넷째,4,O-1,\n");
        // 같은 내용의 전체 판: B-1 은 그대로, B-2 는 고친 것, B-3 은 없고, B-4 가 있다.
        PackDefinition whole = pack("cs-eq-full", full());
        put(whole, 1, D1, first);
        IngestResult full = put(whole, 2, D2, HEADER + "B-1,첫째,1,O-1\nB-2,고친 둘째,2,O-2\nB-4,넷째,4,O-1\n");

        assertThat(set.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(set.editionId()).isEqualTo("cs-eq-partial|src|2");
        assertThat(full.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        // 변동 이벤트가 같다: 종류, 주 개체, 변동 대상, 바뀐 속성과 값.
        assertThat(shape(records.changeEvents("cs-eq-partial|src|2"), "cs-eq-partial"))
            .isEqualTo(shape(records.changeEvents("cs-eq-full|src|2"), "cs-eq-full"))
            .hasSize(3);
        // 항목과 그 항목이 만든 것이 같다 (담지 않은 B-1 도 항목으로 이어져 있다).
        assertThat(strip(outputsOf("cs-eq-partial|src|2"), "cs-eq-partial"))
            .isEqualTo(strip(outputsOf("cs-eq-full|src|2"), "cs-eq-full"));
        assertThat(records.items("cs-eq-partial|src|2")).extracting(IngestedItem::itemKey)
            .containsExactly("B-1", "B-2", "B-4");
        // 저장된 값과 관계가 두 날짜에서 같다.
        for (LocalDate asOf : List.of(D2.minusDays(1), D2)) {
            for (String key : List.of("B-1", "B-2", "B-3", "B-4")) {
                assertThat(valuesAt("cs-eq-partial|Base|" + key, asOf)).as(key + " " + asOf)
                    .isEqualTo(valuesAt("cs-eq-full|Base|" + key, asOf));
                assertThat(relations.relationsAsOf("cs-eq-partial|Base|" + key, asOf)).as(key + " " + asOf)
                    .hasSameSizeAs(relations.relationsAsOf("cs-eq-full|Base|" + key, asOf));
            }
        }
        // 묶음이 넣은 것의 출처는 그 묶음 (판 2)이다.
        assertThat(values.valueAsOf("cs-eq-partial|Base|B-2", "title", D2).orElseThrow().provenance().editionNo()).isEqualTo(2);
        // 판의 종류가 남는다.
        assertThat(records.findEdition("cs-eq-partial|src|1").orElseThrow().kind()).isEqualTo(EditionKind.FULL);
        assertThat(records.findEdition("cs-eq-partial|src|2").orElseThrow().kind()).isEqualTo(EditionKind.PARTIAL);
    }

    @Test
    void 담지_않은_항목은_그대로_이어지고_끝나지_않으며_변동도_없다() {
        PackDefinition pack = pack("cs-carry", full());
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,2,O-2\n");

        putSet(pack, 2, D2, SET_HEADER + "B-2,고친 둘째,2,O-2,\n");

        assertThat(records.changeEvents("cs-carry|src|2")).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-2", ChangeKind.CHANGED));
        // B-1 의 값과 관계는 첫 판의 것 그대로다.
        assertThat(values.valueAsOf("cs-carry|Base|B-1", "title", D2).orElseThrow().period())
            .isEqualTo(new ValidityPeriod(D1, null));
        assertThat(relations.relationsAsOf("cs-carry|Base|B-1", D2)).singleElement()
            .satisfies(r -> assertThat(r.period()).isEqualTo(new ValidityPeriod(D1, null)));
        // 이어 둔 항목의 내용 해시와 행 번호는 앞 판의 것이다.
        IngestedItem before = records.items("cs-carry|src|1").get(0);
        IngestedItem after = records.items("cs-carry|src|2").get(0);
        assertThat(after.itemKey()).isEqualTo("B-1");
        assertThat(after.contentHash()).isEqualTo(before.contentHash());
        assertThat(after.rowNo()).isEqualTo(before.rowNo());
        assertThat(after.outputs()).isEqualTo(before.outputs());
    }

    @Test
    void 두_행이_같은_것을_적었으면_한_행만_담아_바꿔도_담지_않은_행이_쥔_것은_끝나지_않는다() {
        // 행의 키 (code)와 개체의 키 (owner)가 다르다: 두 행 R-1, R-2 가 같은 개체 B-1 의 같은 제목을 적는다.
        MappingDefinition shared = new MappingDefinition("src", MappingFileFormat.CSV, null, null, List.of(), List.of("code"),
                new MappedEntityRef("Base", "owner"),
                List.of(new MappedEntity("Base", "owner",
                        List.of(new MappedAttribute("title", "title", null, null, null, null, null, null)))),
                List.of());
        PackDefinition pack = pack("cs-shared", shared);
        IngestResult first = put(pack, 1, D1, "code,owner,title\nR-1,B-1,같은 제목\nR-2,B-1,같은 제목\n");
        assertThat(first.outcome()).isEqualTo(IngestOutcome.ACCEPTED);

        // R-2 만 담아 다른 개체로 옮긴다. R-1 은 담지 않았다: 이어 둔 항목이 B-1 의 제목을 쥐고 있다.
        IngestResult moved = putSet(pack, 2, D2, "code,owner,title,tabnit_change\nR-2,B-9,옮긴 제목,\n");
        assertThat(moved.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        // B-1 의 제목은 끝나지 않는다 (R-1 이 아직 적고 있다). B-9 의 제목이 그 날부터 생긴다.
        assertThat(values.valueAsOf("cs-shared|Base|B-1", "title", D2).orElseThrow().period())
            .isEqualTo(new ValidityPeriod(D1, null));
        assertThat(values.valueAsOf("cs-shared|Base|B-9", "title", D2).orElseThrow().period())
            .isEqualTo(new ValidityPeriod(D2, null));

        // R-1 도 담아 옮기면 이제 아무도 B-1 의 제목을 적지 않는다: 그 날로 끝난다.
        IngestResult last = putSet(pack, 3, D3, "code,owner,title,tabnit_change\nR-1,B-9,옮긴 제목,\n");
        assertThat(last.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(values.valueAsOf("cs-shared|Base|B-1", "title", D3)).isEmpty();
        assertThat(values.valueAsOf("cs-shared|Base|B-1", "title", D2).orElseThrow().period())
            .isEqualTo(new ValidityPeriod(D1, D3));
    }

    @Test
    void 묶음_뒤의_전체_판은_묶음까지_든_바로_앞_판과_견준다() {
        PackDefinition pack = pack("cs-then-full", full());
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,2,O-2\n");
        putSet(pack, 2, D2, SET_HEADER + "B-3,셋째,3,O-3,\n");

        // 전체 판: B-1 과 B-3 만 있다. B-2 가 삭제다. B-3 은 묶음이 넣은 그대로라 변동이 없다.
        IngestResult full = put(pack, 3, D3, HEADER + "B-1,첫째,1,O-1\nB-3,셋째,3,O-3\n");

        assertThat(full.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.changeEvents("cs-then-full|src|3")).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-2", ChangeKind.REMOVED));
        assertThat(values.valueAsOf("cs-then-full|Base|B-3", "title", D3).orElseThrow().period())
            .isEqualTo(new ValidityPeriod(D2, null));
    }

    // ── 지우기 ───────────────────────────────────────────────────

    @Test
    void 지운_행이_넣었던_값과_관계는_묶음의_적용일로_끝나고_삭제_변동이_된다() {
        PackDefinition pack = pack("cs-remove", full());
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,2,O-2\n");

        // 지우는 행은 키 열만 읽는다: 다른 칸에 무엇이 적혀 있어도 본다.
        putSet(pack, 2, D2, SET_HEADER + "B-2,읽지 않는 글,숫자가-아니다,O-9,REMOVE\n");

        assertThat(records.changeEvents("cs-remove|src|2")).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(ChangeKind.REMOVED);
            assertThat(e.itemKey()).isEqualTo("B-2");
            assertThat(e.primaryEntityId()).isEqualTo("cs-remove|Base|B-2");
            assertThat(e.targetEntityIds()).containsExactly("cs-remove|Base|B-2", "cs-remove|Other|O-2");
        });
        // 시작일은 포함, 종료일은 제외다. 지우지 않는다: 적용일 전날에는 그대로 보인다.
        assertThat(relations.relationsAsOf("cs-remove|Base|B-2", D2.minusDays(1))).singleElement()
            .satisfies(r -> assertThat(r.period()).isEqualTo(new ValidityPeriod(D1, D2)));
        assertThat(relations.relationsAsOf("cs-remove|Base|B-2", D2)).isEmpty();
        assertThat(values.valuesAsOf("cs-remove|Base|B-2", D2)).isEmpty();
        assertThat(records.items("cs-remove|src|2")).extracting(IngestedItem::itemKey).containsExactly("B-1");
        assertThat(records.notices("cs-remove|src|2")).isEmpty();
    }

    @Test
    void 앞_판에_없는_키를_지우면_건너뛰고_알리며_나머지는_받는다() {
        PackDefinition pack = pack("cs-remove-unknown", full());
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\n");

        IngestResult result = putSet(pack, 2, D2, SET_HEADER + "B-9,,,,REMOVE\nB-2,둘째,2,O-2,\n");

        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.notices("cs-remove-unknown|src|2"))
            .extracting(IngestNotice::kind, IngestNotice::rowNo, IngestNotice::code, IngestNotice::detail)
            .contains(tuple("SKIPPED_ROW", 2, "REMOVE_UNKNOWN_KEY", "B-9"));
        assertThat(records.changeEvents("cs-remove-unknown|src|2")).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-2", ChangeKind.ADDED));
    }

    @Test
    void 같은_키를_넣기와_지우기에_함께_적으면_그_행들을_건너뛰고_앞_판의_것을_이어_둔다() {
        PackDefinition pack = pack("cs-both", full());
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\n");

        IngestResult result = putSet(pack, 2, D2, SET_HEADER + "B-1,고친 첫째,1,O-1,\nB-1,,,,REMOVE\nB-2,둘째,2,O-2,\n");

        // 키가 겹친 행은 모두 건너뛴다 (전체 판과 같은 규칙이다, D2 AD-157). B-1 은 그대로다.
        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.notices("cs-both|src|2")).filteredOn(n -> n.code().equals("DUPLICATE_ITEM_KEY"))
            .extracting(IngestNotice::rowNo)
            .containsExactly(2, 3);
        assertThat(values.valueAsOf("cs-both|Base|B-1", "title", D2).orElseThrow().value()).isEqualTo("첫째");
        assertThat(records.changeEvents("cs-both|src|2")).extracting(ChangeEvent::itemKey).containsExactly("B-2");
    }

    @Test
    void 모르는_표시를_적은_행은_건너뛰고_앞_판의_것을_이어_둔다() {
        PackDefinition pack = pack("cs-mark", full());
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,2,O-2\n");

        IngestResult result = putSet(pack, 2, D2,
                SET_HEADER + "B-1,고친 첫째,1,O-1,DELETE\nB-2,고친 둘째,2,O-2,remove\nB-3,셋째,3,O-3,UPSERT\n");

        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        // 표시는 글자 그대로 견준다: 작은 글자도 모르는 표시다.
        assertThat(records.notices("cs-mark|src|2")).filteredOn(n -> n.code().equals("INVALID_CHANGE_MARK"))
            .extracting(IngestNotice::rowNo, IngestNotice::subject, IngestNotice::detail)
            .containsExactly(tuple(2, "tabnit_change", "DELETE"), tuple(3, "tabnit_change", "remove"));
        assertThat(values.valueAsOf("cs-mark|Base|B-1", "title", D2).orElseThrow().value()).isEqualTo("첫째");
        assertThat(values.valueAsOf("cs-mark|Base|B-2", "title", D2).orElseThrow().value()).isEqualTo("둘째");
        assertThat(records.changeEvents("cs-mark|src|2")).extracting(ChangeEvent::itemKey).containsExactly("B-3");
    }

    // ── 첫 묶음 ──────────────────────────────────────────────────

    @Test
    void 앞_판이_없는_입력_자료의_첫_묶음은_빈_판과_견줘_담긴_행이_모두_추가의_변동이_된다() {
        PackDefinition pack = pack("cs-first", full());

        IngestResult result = putSet(pack, 1, D1, SET_HEADER + "B-1,첫째,1,O-1,\nB-2,둘째,2,O-2,UPSERT\n");

        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(result.editionId()).isEqualTo("cs-first|src|1");
        assertThat(records.changeEvents("cs-first|src|1"))
            .extracting(ChangeEvent::itemKey, ChangeEvent::kind, ChangeEvent::primaryEntityId)
            .containsExactly(tuple("B-1", ChangeKind.ADDED, "cs-first|Base|B-1"),
                    tuple("B-2", ChangeKind.ADDED, "cs-first|Base|B-2"));
        assertThat(values.valueAsOf("cs-first|Base|B-1", "title", D1).orElseThrow().period())
            .isEqualTo(new ValidityPeriod(D1, null));
        // 전체 판의 첫 판은 지금처럼 변동을 만들지 않는다 (D2 AD-148).
        PackDefinition whole = pack("cs-first-full", full());
        put(whole, 1, D1, HEADER + "B-1,첫째,1,O-1\n");
        assertThat(records.changeEvents("cs-first-full|src|1")).isEmpty();
    }

    @Test
    void 앞_판이_없는데_바꾸는_것도_없는_묶음은_거부한다() {
        PackDefinition pack = pack("cs-first-empty", full());

        IngestResult empty = putSet(pack, 1, D1, SET_HEADER);
        IngestResult onlyUnknown = putSet(pack, 2, D1, SET_HEADER + "B-9,,,,REMOVE\n");

        assertThat(empty.outcome()).isEqualTo(IngestOutcome.REJECTED);
        assertThat(empty.reasonCode()).isEqualTo("NOTHING_TO_CHANGE");
        assertThat(empty.reasonDetail()).isNull();
        assertThat(onlyUnknown.reasonCode()).isEqualTo("NOTHING_TO_CHANGE");
        // 건너뛴 행 때문이면 그 수와 처음 건너뛴 행을 알린다.
        assertThat(onlyUnknown.reasonDetail()).isEqualTo("skipped=1; first=2:REMOVE_UNKNOWN_KEY");
        assertThat(records.latestEdition("cs-first-empty", "src")).isEmpty();
    }

    @Test
    void 받는_범위의_첫_날은_변경_묶음의_적용일로_받지_않는다() {
        PackDefinition pack = pack("cs-earliest", full());
        LocalDate first = LocalDate.of(1, 1, 1);

        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> putSet(pack, 1, first, SET_HEADER + "B-1,첫째,1,O-1,\n"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("0001-01-02");

        // 투입이 아니다: 판도 투입 기록도 남지 않는다. 그 다음 날은 받는다. 전체 판은 첫 날도 받는다.
        assertThat(records.ingestRecords("cs-earliest", "src")).isEmpty();
        assertThat(putSet(pack, 1, first.plusDays(1), SET_HEADER + "B-1,첫째,1,O-1,\n").outcome())
            .isEqualTo(IngestOutcome.ACCEPTED);
        PackDefinition whole = pack("cs-earliest-full", full());
        assertThat(put(whole, 1, first, HEADER + "B-1,첫째,1,O-1\n").outcome()).isEqualTo(IngestOutcome.ACCEPTED);
    }

    // ── 적용일의 차례 ────────────────────────────────────────────

    @Test
    void 묶음은_앞_판과_같은_날에도_받고_앞선_날은_거부한다() {
        PackDefinition pack = pack("cs-same-day", full());
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\n");

        IngestResult sameDay = putSet(pack, 2, D1, SET_HEADER + "B-2,둘째,2,O-2,\n");
        IngestResult again = putSet(pack, 3, D1, SET_HEADER + "B-3,셋째,3,O-3,\n");
        IngestResult earlier = putSet(pack, 4, D1.minusDays(1), SET_HEADER + "B-4,넷째,4,O-1,\n");
        // 전체 판의 규칙은 그대로다: 앞 판 (묶음)보다 하루 이상 뒤여야 한다.
        IngestResult fullSameDay = put(pack, 5, D1, HEADER + "B-1,첫째,1,O-1\n");

        assertThat(sameDay.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(again.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(again.editionId()).isEqualTo("cs-same-day|src|3");
        assertThat(earlier.outcome()).isEqualTo(IngestOutcome.REJECTED);
        assertThat(earlier.reasonCode()).isEqualTo("EFFECTIVE_DATE_BEFORE_PREVIOUS");
        assertThat(earlier.reasonDetail()).isEqualTo(D1.toString());
        assertThat(fullSameDay.reasonCode()).isEqualTo("EFFECTIVE_DATE_NOT_AFTER_PREVIOUS");
        assertThat(values.valueAsOf("cs-same-day|Base|B-3", "title", D1).orElseThrow().period())
            .isEqualTo(new ValidityPeriod(D1, null));
    }

    @Test
    void 같은_날_넣은_것을_같은_날_지우거나_고치는_묶음은_끝낼_수_없어_거부한다() {
        PackDefinition pack = pack("cs-same-day-end", full());
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\n");

        IngestResult remove = putSet(pack, 2, D1, SET_HEADER + "B-1,,,,REMOVE\n");
        IngestResult change = putSet(pack, 2, D1, SET_HEADER + "B-1,고친 첫째,1,O-1,\n");

        // 시작일과 종료일이 같은 기간은 없다 (D2 AD-198). 묶음 전체를 거부하고 아무것도 남지 않는다.
        assertThat(remove.outcome()).isEqualTo(IngestOutcome.REJECTED);
        assertThat(remove.reasonCode()).isEqualTo("CANNOT_END");
        assertThat(change.reasonCode()).isEqualTo("CANNOT_END");
        assertThat(records.latestEdition("cs-same-day-end", "src").orElseThrow().editionNo()).isEqualTo(1);
        assertThat(values.valueAsOf("cs-same-day-end|Base|B-1", "title", D1).orElseThrow().value()).isEqualTo("첫째");
    }

    // ── 바꾸는 것이 없는 묶음, 두 번 넣기 ─────────────────────────

    @Test
    void 바꾸는_것이_없는_묶음은_판을_만들지_않고_같은_묶음을_두_번_넣은_결과는_한_번_넣은_것과_같다() {
        PackDefinition pack = pack("cs-twice", full());
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,2,O-2\n");
        String set = SET_HEADER + "B-2,고친 둘째,2,O-2,\nB-3,셋째,3,O-3,\n";

        IngestResult once = putSet(pack, 2, D2, set);
        // 같은 바이트: 바로 앞 판과 내용이 같다 (D2 AD-155).
        IngestResult twice = putSet(pack, 3, D2, set);
        // 바이트는 다르지만 (행의 차례) 바꾸는 것이 없다.
        IngestResult reordered = putSet(pack, 4, D3, SET_HEADER + "B-3,셋째,3,O-3,\nB-2,고친 둘째,2,O-2,\n");
        // 이미 있는 것과 같은 행만 담은 묶음도 그렇다.
        IngestResult same = putSet(pack, 5, D3, SET_HEADER + "B-1,첫째,1,O-1,\n");

        assertThat(once.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        for (IngestResult result : List.of(twice, reordered, same)) {
            assertThat(result.outcome()).isEqualTo(IngestOutcome.UNCHANGED);
            assertThat(result.editionId()).isEqualTo("cs-twice|src|2");
        }
        assertThat(records.latestEdition("cs-twice", "src").orElseThrow().editionNo()).isEqualTo(2);
        assertThat(records.changeEvents("cs-twice|src|2")).hasSize(2);
        assertThat(values.valueAsOf("cs-twice|Base|B-2", "title", D3).orElseThrow().period())
            .isEqualTo(new ValidityPeriod(D2, null));
        // 투입 기록에는 네 번이 모두 남는다. 종류도 남는다.
        assertThat(records.ingestRecords("cs-twice", "src")).extracting(IngestRecord::outcome, IngestRecord::kind)
            .containsExactly(tuple(IngestOutcome.ACCEPTED, EditionKind.FULL), tuple(IngestOutcome.ACCEPTED, EditionKind.PARTIAL),
                    tuple(IngestOutcome.UNCHANGED, EditionKind.PARTIAL), tuple(IngestOutcome.UNCHANGED, EditionKind.PARTIAL),
                    tuple(IngestOutcome.UNCHANGED, EditionKind.PARTIAL));
    }

    @Test
    void 묶음과_같은_바이트의_파일을_전체_판으로_넣으면_전체_판으로_처리한다() {
        PackDefinition pack = pack("cs-same-bytes", full());
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,2,O-2\nB-3,셋째,3,O-3\n");
        // 예약 열이 없는 파일: 묶음으로는 B-1 만 고친다.
        String file = HEADER + "B-1,고친 첫째,1,O-1\n";
        putSet(pack, 2, D2, file);

        // 같은 바이트를 전체 판으로: 내용이 같다고 넘기지 않는다. 전체 판의 뜻대로 B-2 와 B-3 이 삭제다.
        IngestResult asFull = put(pack, 3, D3, file);

        assertThat(asFull.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(asFull.editionId()).isEqualTo("cs-same-bytes|src|3");
        assertThat(records.changeEvents("cs-same-bytes|src|3")).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-2", ChangeKind.REMOVED), tuple("B-3", ChangeKind.REMOVED));
        // 처음부터 그 파일을 전체 판으로 넣은 것과 같은 결과다.
        PackDefinition direct = pack("cs-same-bytes-direct", full());
        put(direct, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,2,O-2\nB-3,셋째,3,O-3\n");
        put(direct, 2, D2, HEADER + "B-1,고친 첫째,1,O-1\nB-2,둘째,2,O-2\nB-3,셋째,3,O-3\n");
        put(direct, 3, D3, file);
        assertThat(shape(records.changeEvents("cs-same-bytes|src|3"), "cs-same-bytes"))
            .isEqualTo(shape(records.changeEvents("cs-same-bytes-direct|src|3"), "cs-same-bytes-direct"));
        // 거꾸로, 전체 판과 같은 바이트의 묶음은 바꾸는 것이 없다: 판을 만들지 않는다.
        IngestResult asSet = putSet(pack, 4, D3, file);
        assertThat(asSet.outcome()).isEqualTo(IngestOutcome.UNCHANGED);
        assertThat(asSet.editionId()).isEqualTo("cs-same-bytes|src|3");
        // 같은 종류의 같은 바이트는 지금처럼 내용이 같은 것이다 (D2 AD-155).
        assertThat(put(pack, 5, D3.plusDays(1), file).outcome()).isEqualTo(IngestOutcome.UNCHANGED);
    }

    // ── 파일의 종류 ──────────────────────────────────────────────

    @Test
    void 엑셀로_받는_입력_자료의_묶음도_예약_열을_읽는다() {
        MappingDefinition mapping = new MappingDefinition("src", MappingFileFormat.XLSX, "자료", null, List.of(), List.of("code"),
                BASE_BY_CODE,
                List.of(new MappedEntity("Base", "code",
                        List.of(new MappedAttribute("title", "title", null, null, null, null, null, null),
                                new MappedAttribute("count", "count", null, null, null, null, null, null)))),
                List.of(new MappedRelation("links", BASE_BY_CODE, new MappedEntityRef("Other", "other"), null, null)));
        PackDefinition pack = pack("cs-xlsx", mapping);
        ingest.ingest(pack, "src", "판 1.xlsx", sheet(false, new String[][] { { "B-1", "첫째", "1", "O-1" },
                { "B-2", "둘째", "2", "O-2" }, { "B-3", "셋째", "3", "O-3" } }), D1, AT.plusSeconds(1));

        IngestResult set = ingest.ingest(pack, "src", "묶음 2.xlsx", sheet(true, new String[][] {
                { "B-2", "고친 둘째", "2", "O-2", "UPSERT" }, { "B-3", "", "", "", "REMOVE" }, { "B-4", "넷째", "4", "O-1", "" } }),
                D2, AT.plusSeconds(2), EditionKind.PARTIAL);

        // 예약 열이 없는 엑셀 묶음도 받는다: 모든 행이 넣거나 고치는 행이다. 담지 않은 것은 그대로다.
        IngestResult noColumn = ingest.ingest(pack, "src", "묶음 3.xlsx",
                sheet(false, new String[][] { { "B-1", "고친 첫째", "1", "O-1" } }), D3, AT.plusSeconds(3), EditionKind.PARTIAL);
        assertThat(noColumn.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.changeEvents("cs-xlsx|src|3")).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-1", ChangeKind.CHANGED));

        assertThat(set.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.changeEvents("cs-xlsx|src|2")).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-2", ChangeKind.CHANGED), tuple("B-3", ChangeKind.REMOVED), tuple("B-4", ChangeKind.ADDED));
        assertThat(records.items("cs-xlsx|src|2")).extracting(IngestedItem::itemKey).containsExactly("B-1", "B-2", "B-4");
        assertThat(values.valuesAsOf("cs-xlsx|Base|B-3", D2)).isEmpty();
        assertThat(values.valueAsOf("cs-xlsx|Base|B-1", "title", D2).orElseThrow().value()).isEqualTo("첫째");
        assertThat(values.valueAsOf("cs-xlsx|Base|B-1", "title", D3).orElseThrow().value()).isEqualTo("고친 첫째");
    }

    @Test
    void JSON_으로_받는_입력_자료의_묶음도_예약_열을_읽고_지우는_객체는_키만_적어도_된다() {
        MappingDefinition mapping = new MappingDefinition("src", MappingFileFormat.JSON, null, null, List.of(), List.of("code"),
                BASE_BY_CODE,
                List.of(new MappedEntity("Base", "code",
                        List.of(new MappedAttribute("title", "title", null, null, null, null, null, null),
                                new MappedAttribute("count", "count", null, null, null, null, null, null)))),
                List.of(new MappedRelation("links", BASE_BY_CODE, new MappedEntityRef("Other", "other"), null, null)));
        PackDefinition pack = pack("cs-json", mapping);
        ingest.ingest(pack, "src", "판 1.json", ("""
                [ { "code": "B-1", "title": "첫째", "count": 1, "other": "O-1" },
                  { "code": "B-2", "title": "둘째", "count": 2, "other": "O-2" },
                  { "code": "B-3", "title": "셋째", "count": 3, "other": "O-3" } ]
                """).getBytes(StandardCharsets.UTF_8), D1, AT.plusSeconds(1));

        // 넣는 객체와 지우는 객체가 섞인 묶음. 지우는 객체는 키와 표시만 적었다.
        IngestResult mixed = ingest.ingest(pack, "src", "묶음 2.json", ("""
                [ { "code": "B-2", "title": "고친 둘째", "count": 2, "other": "O-2" },
                  { "code": "B-3", "tabnit_change": "REMOVE" } ]
                """).getBytes(StandardCharsets.UTF_8), D2, AT.plusSeconds(2), EditionKind.PARTIAL);
        // 지우는 객체만 든 묶음: 매핑의 다른 열이 파일에 하나도 없어도 받는다 (키 열만 읽는다).
        IngestResult onlyRemove = ingest.ingest(pack, "src", "묶음 3.json", ("""
                [ { "code": "B-1", "tabnit_change": "REMOVE" } ]
                """).getBytes(StandardCharsets.UTF_8), D3, AT.plusSeconds(3), EditionKind.PARTIAL);
        // 넣는 객체가 하나라도 있으면 있어야 하는 열이 있어야 한다. 키 열은 지우는 묶음에도 있어야 한다.
        IngestResult missing = ingest.ingest(pack, "src", "묶음 4.json", ("""
                [ { "code": "B-2", "tabnit_change": "REMOVE" }, { "code": "B-5", "tabnit_change": "UPSERT" } ]
                """).getBytes(StandardCharsets.UTF_8), D3.plusDays(1), AT.plusSeconds(4), EditionKind.PARTIAL);
        IngestResult noKey = ingest.ingest(pack, "src", "묶음 5.json", ("""
                [ { "title": "키가 없다", "tabnit_change": "REMOVE" } ]
                """).getBytes(StandardCharsets.UTF_8), D3.plusDays(1), AT.plusSeconds(5), EditionKind.PARTIAL);

        // 지우는 객체에 모르는 표시가 섞여도 파일을 거부하지 않는다: 그 행만 건너뛰고 나머지는 지운다.
        IngestResult withUnknown = ingest.ingest(pack, "src", "묶음 7.json", ("""
                [ { "code": "B-2", "tabnit_change": "REMOVE" }, { "code": "B-9", "tabnit_change": "remove" } ]
                """).getBytes(StandardCharsets.UTF_8), D3.plusDays(1), AT.plusSeconds(5), EditionKind.PARTIAL);
        assertThat(withUnknown.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.changeEvents(withUnknown.editionId())).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-2", ChangeKind.REMOVED));
        assertThat(records.notices(withUnknown.editionId())).extracting(IngestNotice::rowNo, IngestNotice::code)
            .containsExactly(tuple(2, "INVALID_CHANGE_MARK"));

        assertThat(mixed.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.changeEvents("cs-json|src|2")).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-2", ChangeKind.CHANGED), tuple("B-3", ChangeKind.REMOVED));
        assertThat(onlyRemove.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.changeEvents("cs-json|src|3")).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-1", ChangeKind.REMOVED));
        assertThat(records.items("cs-json|src|3")).extracting(IngestedItem::itemKey).containsExactly("B-2");
        assertThat(missing.outcome()).isEqualTo(IngestOutcome.REJECTED);
        assertThat(missing.reasonCode()).isEqualTo("MISSING_COLUMN");
        assertThat(noKey.outcome()).isEqualTo(IngestOutcome.REJECTED);
        assertThat(noKey.reasonCode()).isEqualTo("MISSING_COLUMN");
        assertThat(noKey.reasonDetail()).isEqualTo("code");
        // 전체 판은 지금처럼 모든 열이 있어야 한다.
        IngestResult full = ingest.ingest(pack, "src", "판 6.json", ("""
                [ { "code": "B-2", "tabnit_change": "REMOVE" } ]
                """).getBytes(StandardCharsets.UTF_8), D3.plusDays(2), AT.plusSeconds(6));
        assertThat(full.reasonCode()).isEqualTo("MISSING_COLUMN");
    }

    // ── 예약 열 ──────────────────────────────────────────────────

    @Test
    void 예약_열이_없는_묶음은_모든_행을_넣거나_고치는_것으로_읽고_전체_판은_그_열을_읽지_않는다() {
        PackDefinition pack = pack("cs-no-column", full());
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\nB-2,둘째,2,O-2\n");

        // 예약 열 없이: B-1 만 고친다. B-2 는 담지 않았으므로 그대로다 (전체 판이었다면 삭제다).
        putSet(pack, 2, D2, HEADER + "B-1,고친 첫째,1,O-1\n");

        assertThat(records.changeEvents("cs-no-column|src|2")).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-1", ChangeKind.CHANGED));
        assertThat(values.valueAsOf("cs-no-column|Base|B-2", "title", D2).orElseThrow().value()).isEqualTo("둘째");
        // 전체 판에 그 열이 있어도 읽지 않는다: REMOVE 라고 적힌 행도 보통의 행이다.
        put(pack, 3, D3, SET_HEADER + "B-1,고친 첫째,1,O-1,REMOVE\nB-2,둘째,2,O-2,\n");
        assertThat(records.changeEvents("cs-no-column|src|3")).isEmpty();
        assertThat(values.valueAsOf("cs-no-column|Base|B-1", "title", D3).orElseThrow().value()).isEqualTo("고친 첫째");
    }

    @Test
    void 매핑이_예약_열의_이름을_읽는_입력_자료에는_변경_묶음을_받지_않는다() {
        // Pack 을 읽을 때 거부하는 매핑이다. 그 검사가 생기기 전에 적재해 저장된 Pack 을 흉내 낸다.
        MappingDefinition reading = new MappingDefinition("src", MappingFileFormat.CSV, null, null, List.of(), List.of("code"),
                BASE_BY_CODE, List.of(new MappedEntity("Base", "code",
                        List.of(new MappedAttribute("title", "tabnit_change", null, null, null, null, null, null)))),
                List.of());
        PackDefinition pack = pack("cs-reserved", reading);
        // 전체 판은 지금처럼 받는다: 그 열을 속성의 값으로 읽는다.
        assertThat(ingest.ingest(pack, "src", "판 1.csv", "code,tabnit_change\nB-1,REMOVE\n".getBytes(StandardCharsets.UTF_8), D1,
                AT.plusSeconds(1)).outcome()).isEqualTo(IngestOutcome.ACCEPTED);

        IngestResult set = ingest.ingest(pack, "src", "묶음 2.csv", "code,tabnit_change\nB-1,REMOVE\n".getBytes(StandardCharsets.UTF_8),
                D2, AT.plusSeconds(2), EditionKind.PARTIAL);

        // 값을 표시로 읽어 지우지 않는다. 묶음을 거부하고 아무것도 바뀌지 않는다.
        assertThat(set.outcome()).isEqualTo(IngestOutcome.REJECTED);
        assertThat(set.reasonCode()).isEqualTo("RESERVED_COLUMN_IN_MAPPING");
        assertThat(set.reasonDetail()).isEqualTo("tabnit_change");
        assertThat(values.valueAsOf("cs-reserved|Base|B-1", "title", D2).orElseThrow().value()).isEqualTo("REMOVE");
    }

    @Test
    void 키가_빈_행과_틀린_행은_묶음에서도_그_행만_건너뛴다() {
        PackDefinition pack = pack("cs-bad-rows", full());
        put(pack, 1, D1, HEADER + "B-1,첫째,1,O-1\n");

        IngestResult result = putSet(pack, 2, D2,
                SET_HEADER + ",키가 없다,1,O-1,\n,,,,REMOVE\nB-1,고친 첫째,숫자가-아니다,O-1,\nB-2,둘째,2,O-2,\n");

        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.notices("cs-bad-rows|src|2")).filteredOn(n -> n.kind().equals("SKIPPED_ROW"))
            .extracting(IngestNotice::rowNo, IngestNotice::code)
            .contains(tuple(2, "BLANK_KEY"), tuple(3, "BLANK_KEY"));
        // 값이 틀려 건너뛴 B-1 은 앞 판의 것이 이어진다.
        assertThat(values.valueAsOf("cs-bad-rows|Base|B-1", "title", D2).orElseThrow().value()).isEqualTo("첫째");
        assertThat(records.changeEvents("cs-bad-rows|src|2")).extracting(ChangeEvent::itemKey).containsExactly("B-2");
    }

    // ── 도우미 ──────────────────────────────────────────────────

    private IngestResult put(PackDefinition pack, int no, LocalDate effectiveDate, String csv) {
        return ingest.ingest(pack, "src", "판 " + no + ".csv", csv.getBytes(StandardCharsets.UTF_8), effectiveDate,
                AT.plusSeconds(no));
    }

    private IngestResult putSet(PackDefinition pack, int no, LocalDate effectiveDate, String csv) {
        return ingest.ingest(pack, "src", "묶음 " + no + ".csv", csv.getBytes(StandardCharsets.UTF_8), effectiveDate,
                AT.plusSeconds(no), EditionKind.PARTIAL);
    }

    /** 시트 "자료" 하나에 표를 적은 엑셀 파일. 칸은 모두 글자로 적는다. */
    private static byte[] sheet(boolean withChangeColumn, String[][] rows) {
        return XlsxFiles.workbook(wb -> {
            org.apache.poi.ss.usermodel.Sheet sheet = wb.createSheet("자료");
            String[] header = withChangeColumn ? new String[] { "code", "title", "count", "other", "tabnit_change" }
                    : new String[] { "code", "title", "count", "other" };
            org.apache.poi.ss.usermodel.Row first = sheet.createRow(0);
            for (int c = 0; c < header.length; c++) {
                first.createCell(c).setCellValue(header[c]);
            }
            for (int r = 0; r < rows.length; r++) {
                org.apache.poi.ss.usermodel.Row row = sheet.createRow(r + 1);
                for (int c = 0; c < rows[r].length; c++) {
                    if (!rows[r][c].isEmpty()) {
                        row.createCell(c).setCellValue(rows[r][c]);
                    }
                }
            }
        });
    }

    private Map<String, String> valuesAt(String entityId, LocalDate asOf) {
        Map<String, String> found = new TreeMap<>();
        for (AttributeValue value : values.valuesAsOf(entityId, asOf)) {
            found.put(value.attributeName(), value.value() + " " + value.period());
        }
        return found;
    }

    private Map<String, List<ItemOutput>> outputsOf(String editionId) {
        Map<String, List<ItemOutput>> outputs = new TreeMap<>();
        records.items(editionId).forEach(item -> outputs.put(item.itemKey(), item.outputs()));
        return outputs;
    }

    /** 변동의 모양: Pack 의 식별자를 뺀 것. 서로 다른 Pack 에 넣은 결과를 견줄 때 쓴다. */
    private static List<String> shape(List<ChangeEvent> events, String packId) {
        return events.stream()
            .map(e -> (e.itemKey() + " " + e.kind() + " " + e.primaryEntityId() + " " + e.targetEntityIds() + " "
                    + e.changedAttributes() + " " + e.changedRelationTypes() + " " + e.changedValues())
                .replace(packId + "|", ""))
            .toList();
    }

    private static Map<String, List<String>> strip(Map<String, List<ItemOutput>> outputs, String packId) {
        Map<String, List<String>> stripped = new TreeMap<>();
        outputs.forEach((key, list) -> stripped.put(key,
                list.stream().map(o -> o.kind() + " " + o.objectId().replace(packId + "|", "")).toList()));
        return stripped;
    }

    /** 유형 Base 의 개체에 제목과 수를 넣고 Other 로 잇는 매핑. 열: code, title, count, other. */
    private static MappingDefinition full() {
        return new MappingDefinition("src", MappingFileFormat.CSV, null, null, List.of(), List.of("code"), BASE_BY_CODE,
                List.of(new MappedEntity("Base", "code",
                        List.of(new MappedAttribute("title", "title", null, null, null, null, null, null),
                                new MappedAttribute("count", "count", null, null, null, null, null, null)))),
                List.of(new MappedRelation("links", BASE_BY_CODE, new MappedEntityRef("Other", "other"), null, null)));
    }

    private static PackDefinition pack(String packId, MappingDefinition mapping) {
        return new PackDefinition(packId, "이름표", 3, AT,
                List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null),
                        new EntityTypeDefinition("Other", "다른 것", List.of(), null)),
                List.of(new RelationTypeDefinition("links", "잇는다", "Base", "Other", PackImpactDirection.SOURCE_TO_TARGET)),
                List.of(new AttributeDefinition("count", "수", "Base", ValueFormat.INTEGER),
                        new AttributeDefinition("title", "제목", "Base", ValueFormat.STRING)),
                List.of(), List.of(mapping));
    }
}
