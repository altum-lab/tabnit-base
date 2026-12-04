package com.altumlab.tabnit.link;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.core.Relation;
import com.altumlab.tabnit.core.RelationQuery;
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
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * C-27 (link 쪽): 관계를 하나씩 등록하고, 겹치는 관계를 자동으로 끝낸다. 그 뒤의 파일의 판은 등록이 끝낸 것을 되살리지
 * 않고, 직접 등록한 것과 같은 관계는 조용히 둔다 (D3 6절 "직접 등록", D2 AD-477, AD-535).
 *
 * <p>일반 시험이다: 이름과 자료는 모두 지어낸 것이고 시험마다 다른 Pack 식별자를 쓴다. 파일의 입력 자료 "src" 는 행마다
 * 바탕 개체 하나와, 그 개체에서 다른 개체로 가는 관계 하나를 적는다.
 */
class RelationRegistrationTest {

    private static final Instant AT = Instant.parse("2026-03-02T01:00:00Z");

    private static final LocalDate D1 = LocalDate.parse("2026-03-01");

    private static final LocalDate D2 = LocalDate.parse("2026-06-01");

    private static final LocalDate D3 = LocalDate.parse("2026-07-01");

    private static final LocalDate D4 = LocalDate.parse("2026-08-01");

    private static final LocalDate D5 = LocalDate.parse("2026-09-01");

    private static final String HEADER = "code,title,other\n";

    private final EditionIngest ingest = new EditionIngest(LinkTestDatabase.dataSource());

    private final EditionRecords records = new EditionRecords(LinkTestDatabase.dataSource());

    private final EntityQuery entities = new EntityQuery(LinkTestDatabase.dataSource());

    private final RelationQuery relations = new RelationQuery(LinkTestDatabase.dataSource());

    private final RegisteredRelationEnds ends = new RegisteredRelationEnds(LinkTestDatabase.dataSource());

    @Test
    void 관계_하나의_등록은_그_관계의_직접_등록_입력_자료의_변경_묶음_하나이고_추가의_변동이_된다() {
        PackDefinition pack = pack("rr-add");
        file(pack, 1, D1, "B-1,첫째,O-1\nB-2,둘째,O-2\n");

        RelationRegistration.Registration registration = prepare(pack, "B-1", "O-2", false, D2);
        assertThat(registration.inputSourceId()).isEqualTo("direct-relation:uses|Base|Other");
        // 도착이 다른 관계는 바꾸는 등록이 아니면 그대로 둔다.
        assertThat(registration.ended()).isEmpty();
        IngestResult result = together(registration, D2, 100).get(0);

        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(result.editionId()).isEqualTo("rr-add|direct-relation:uses\\|Base\\|Other|1");
        assertThat(result.mapping().notices()).isEmpty();
        assertThat(records.changeEvents(result.editionId()))
            .extracting(ChangeEvent::kind, ChangeEvent::primaryEntityId)
            .containsExactly(tuple(ChangeKind.ADDED, "rr-add|Base|B-1"));
        assertThat(targets("rr-add|Base|B-1", D2)).containsExactly("rr-add|Other|O-1 ← src", "rr-add|Other|O-2 ← "
                + registration.inputSourceId());
        // 등록의 적용일부터다.
        assertThat(targets("rr-add|Base|B-1", D2.minusDays(1))).containsExactly("rr-add|Other|O-1 ← src");
    }

    @Test
    void 바꾸는_등록은_같은_출발의_같은_유형의_관계를_누가_넣었든_적용일로_끝내고_알린다() {
        PackDefinition pack = pack("rr-replace");
        file(pack, 1, D1, "B-1,첫째,O-1\nB-2,둘째,O-2\n");

        RelationRegistration.Registration registration = prepare(pack, "B-1", "O-2", true, D2);
        assertThat(registration.ended()).extracting(end -> end.relation().targetEntityId(), RelationRegistration.Ended::endedOn,
                RelationRegistration.Ended::replaced, end -> end.relation().provenance().inputSourceId())
            .containsExactly(tuple("rr-replace|Other|O-1", D2, true, "src"));
        IngestResult result = together(registration, D2, 100).get(0);

        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(result.mapping().notices()).extracting(IngestNotice::kind, IngestNotice::code)
            .containsExactly(tuple("ENDED_RELATION", "REPLACED"));
        assertThat(result.mapping().notices().get(0).detail()).contains("2026-03-01~2026-06-01").contains("입력 자료 src 의 1번째 판");
        // 종료일은 제외다: 전날까지는 앞의 관계, 그 날부터는 새 관계. 하루도 비지 않고 겹치지 않는다.
        assertThat(targets("rr-replace|Base|B-1", D2.minusDays(1))).containsExactly("rr-replace|Other|O-1 ← src");
        assertThat(targets("rr-replace|Base|B-1", D2)).containsExactly("rr-replace|Other|O-2 ← " + registration.inputSourceId());
        // 다른 개체의 관계는 그대로다.
        assertThat(targets("rr-replace|Base|B-2", D2)).containsExactly("rr-replace|Other|O-2 ← src");
    }

    @Test
    void 등록이_끝낸_관계를_파일의_다음_판이_여전히_적으면_되살리지_않고_알리며_판은_받는다() {
        PackDefinition pack = pack("rr-file-after");
        file(pack, 1, D1, "B-1,첫째,O-1\nB-2,둘째,O-2\n");
        together(prepare(pack, "B-1", "O-2", true, D2), D2, 100);

        // 파일은 여전히 B-1 → O-1 을 적는다 (다른 행이 바뀌었다).
        IngestResult still = file(pack, 2, D3, "B-1,첫째,O-1\nB-2,둘째 고침,O-2\n");
        assertThat(still.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(still.mapping().notices()).extracting(IngestNotice::kind, IngestNotice::rowNo, IngestNotice::code)
            .containsExactly(tuple("RELATION_CONFLICT", 2, "ENDED_BY_REGISTRATION"));
        assertThat(still.mapping().notices().get(0).detail()).contains("2026-06-01").contains("번째 등록이 끝냈다");
        assertThat(targets("rr-file-after|Base|B-1", D3)).hasSize(1).first().asString().startsWith("rr-file-after|Other|O-2 ← direct-relation:");
        // 그 행은 바뀐 것이 없다: 변동은 고친 행 하나뿐이다.
        assertThat(records.changeEvents(still.editionId())).extracting(ChangeEvent::itemKey).containsExactly("B-2");

        // 파일이 따라왔다: 직접 등록한 것과 같은 관계를 적는다. 판을 거부하지 않고, 넣지 않고, 알리지도 않는다.
        IngestResult caught = file(pack, 3, D4, "B-1,첫째,O-2\nB-2,둘째 고침,O-2\n");
        assertThat(caught.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(caught.mapping().notices()).isEmpty();
        assertThat(targets("rr-file-after|Base|B-1", D4)).hasSize(1).first().asString().startsWith("rr-file-after|Other|O-2 ← direct-relation:");

        // 파일에서 그 행이 빠졌다: 이미 끝난 관계를 다시 끝내려다 실패하지 않는다. 직접 등록한 관계는 그대로다.
        IngestResult removed = file(pack, 4, D5, "B-2,둘째 고침,O-2\n");
        assertThat(removed.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(targets("rr-file-after|Base|B-1", D5)).hasSize(1).first().asString().startsWith("rr-file-after|Other|O-2 ← direct-relation:");
        assertThat(targets("rr-file-after|Base|B-1", D2.minusDays(1))).containsExactly("rr-file-after|Other|O-1 ← src");
    }

    @Test
    void 등록이_끝낸_관계를_파일의_판이_기간을_고쳐_다시_적어도_그_판과_그_뒤의_판에서_되살아나지_않는다() {
        // 파일의 매핑이 관계의 시작일의 열을 읽는다: 그 칸이 바뀌면 같은 관계를 새 줄로 적은 것이다.
        PackDefinition pack = pack("rr-restated", "since");
        dated(pack, 1, D1, "B-1,첫째,O-1,\nB-2,둘째,O-2,\n");
        together(pack, prepare(pack, "B-1", "O-2", true, D2), D2, 100);

        IngestResult restated = dated(pack, 2, D3, "B-1,첫째,O-1,2026-06-15\nB-2,둘째,O-2,\n");
        assertThat(restated.mapping().notices()).extracting(IngestNotice::rowNo, IngestNotice::code)
            .containsExactly(tuple(2, "ENDED_BY_REGISTRATION"));
        // 넣지 않았다. 그 행은 바뀐 것이 없는 것으로 친다 (저장된 것이 그대로다).
        assertThat(targets("rr-restated|Base|B-1", D3)).hasSize(1).first().asString().startsWith("rr-restated|Other|O-2");
        // 다음 판 (다른 행이 바뀌었다): 여전히 되살리지 않고 알린다.
        IngestResult after = dated(pack, 3, D4, "B-1,첫째,O-1,2026-06-15\nB-2,둘째 고침,O-2,\n");
        assertThat(after.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(after.mapping().notices()).extracting(IngestNotice::rowNo, IngestNotice::code)
            .containsExactly(tuple(2, "ENDED_BY_REGISTRATION"));
        assertThat(records.changeEvents(after.editionId())).extracting(ChangeEvent::itemKey).containsExactly("B-2");
        assertThat(targets("rr-restated|Base|B-1", D4)).hasSize(1).first().asString().startsWith("rr-restated|Other|O-2");
    }

    @Test
    void 직접_등록한_관계를_다른_등록이_끝내면_그것을_조용히_지나던_파일의_판이_되살리지_않는다() {
        PackDefinition pack = pack("rr-ended-direct");
        file(pack, 1, D1, "B-1,첫째,O-1\nB-2,둘째,O-2\nB-3,셋째,O-3\n");
        // B-2 → O-1 을 직접 등록한다. 파일이 따라와 같은 관계를 적는다: 조용히 지난다.
        together(pack, prepare(pack, "B-2", "O-1", false, D2), D2, 100);
        IngestResult caught = file(pack, 2, D3, "B-1,첫째,O-1\nB-2,둘째,O-1\nB-3,셋째,O-3\n");
        assertThat(caught.mapping().notices()).isEmpty();
        assertThat(targets("rr-ended-direct|Base|B-2", D3)).hasSize(1).first().asString()
            .startsWith("rr-ended-direct|Other|O-1 ← direct-relation:");

        // 바꾸는 등록이 그 직접 등록한 관계를 끝낸다.
        together(pack, prepare(pack, "B-2", "O-3", true, D4), D4, 200);
        assertThat(targets("rr-ended-direct|Base|B-2", D4)).hasSize(1).first().asString().startsWith("rr-ended-direct|Other|O-3");

        // 파일은 여전히 B-2 → O-1 을 적는다 (다른 행이 바뀌었다): 넣지 않고 알린다.
        IngestResult still = file(pack, 3, D5, "B-1,첫째 고침,O-1\nB-2,둘째,O-1\nB-3,셋째,O-3\n");
        assertThat(still.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(still.mapping().notices()).extracting(IngestNotice::rowNo, IngestNotice::code)
            .containsExactly(tuple(3, "ENDED_BY_REGISTRATION"));
        assertThat(targets("rr-ended-direct|Base|B-2", D5)).hasSize(1).first().asString().startsWith("rr-ended-direct|Other|O-3");
    }

    @Test
    void 적용일_뒤에_시작하는_같은_관계가_이미_있으면_등록을_받지_않는다() {
        // 파일의 판이 뒤의 날에 시작하는 관계를 넣어 두었다.
        PackDefinition pack = pack("rr-later", "since");
        dated(pack, 1, D1, "B-1,첫째,O-1,2026-08-01\nB-2,둘째,O-2,\n");
        assertThat(targets("rr-later|Base|B-1", D2)).isEmpty();

        // 그 앞의 날로 같은 관계를 등록하면 그 날부터 두 줄이 된다: 받지 않고 무엇과 겹치는지 알린다.
        assertThatThrownBy(() -> prepare(pack, "B-1", "O-1", false, D2))
            .isInstanceOfSatisfying(DirectRegistration.RejectedException.class, e -> {
                assertThat(e.code()).isEqualTo("RELATION_NOT_ENDABLE");
                assertThat(e.field()).isEqualTo("effectiveDate");
                assertThat(e.getMessage()).contains("2026-08-01").contains("src");
            });
        // 그 관계가 시작한 날에도 받지 않는다 (그 날 시작한 관계는 끝낼 수 없다). 그 뒤의 날에는 끝내고 넣는다.
        assertRejected(() -> prepare(pack, "B-1", "O-1", false, D4), "RELATION_NOT_ENDABLE", "effectiveDate");
        assertThat(prepare(pack, "B-1", "O-1", false, D5).ended()).hasSize(1);
        // 도착이 다른 관계는 겹침이 아니다: 바꾸는 등록이어도 뒤에 시작할 관계는 건드리지 않는다.
        RelationRegistration.Registration other = prepare(pack, "B-1", "O-2", true, D2);
        assertThat(other.ended()).isEmpty();
        assertThat(together(pack, other, D2, 100).get(0).outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(targets("rr-later|Base|B-1", D2)).hasSize(1).first().asString().startsWith("rr-later|Other|O-2");
    }

    // ── 끝내기와 파일에 맡기기 (카드 C-33, D3 6절 "직접 등록", D2 AD-537) ─────────────────

    @Test
    void 관계를_끝내면_누가_넣은_것이든_적용일로_끝나고_파일의_판이_되살리지_않으며_파일에_맡기면_다시_들어온다() {
        PackDefinition pack = pack("rr-end");
        file(pack, 1, D1, "B-1,첫째,O-1\nB-2,둘째,O-2\n");

        RelationRegistration.Registration end = RelationRegistration.prepareEnd(pack, "uses", "Base", "B-1", "Other", "O-1", D2,
                entities, relations);
        assertThat(end.ended()).extracting(e -> e.relation().provenance().inputSourceId(), RelationRegistration.Ended::endedOn)
            .containsExactly(tuple("src", D2));
        IngestResult result = together(pack, end, D2, 100).get(0);
        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(result.mapping().notices()).extracting(IngestNotice::kind, IngestNotice::code)
            .containsExactly(tuple("ENDED_RELATION", "ENDED"));
        // 종료일은 제외다. 변동 이벤트가 하나 생긴다 (주 개체는 출발 개체).
        assertThat(targets("rr-end|Base|B-1", D2.minusDays(1))).containsExactly("rr-end|Other|O-1 ← src");
        assertThat(targets("rr-end|Base|B-1", D2)).isEmpty();
        assertThat(records.changeEvents(result.editionId())).extracting(ChangeEvent::primaryEntityId)
            .containsExactly("rr-end|Base|B-1");

        // 파일은 여전히 그 관계를 적는다: 되살리지 않고 알린다. 막힌 대상의 목록에 보인다.
        IngestResult still = file(pack, 2, D3, "B-1,첫째,O-1\nB-2,둘째 고침,O-2\n");
        assertThat(still.mapping().notices()).extracting(IngestNotice::code).containsExactly("ENDED_BY_REGISTRATION");
        assertThat(targets("rr-end|Base|B-1", D3)).isEmpty();
        assertThat(ends.blockedOf("rr-end", "rr-end|Base|B-1")).extracting(RegisteredRelationEnds.Blocked::targetEntityId,
                RegisteredRelationEnds.Blocked::relationType, RegisteredRelationEnds.Blocked::endedOn)
            .containsExactly(tuple("rr-end|Other|O-1", "uses", D2));

        // 파일에 맡긴다: 누가 언제 풀었는지가 남고, 목록에서 빠지고, 다음 판부터 파일이 적은 대로 들어간다.
        assertThat(ends.release(pack, "uses", "Base", "B-1", "Other", "O-1", "reviewer-1", AT.plusSeconds(5000))).isEqualTo(1);
        assertThat(ends.blockedOf("rr-end", "rr-end|Base|B-1")).isEmpty();
        IngestResult back = file(pack, 3, D4, "B-1,첫째,O-1\nB-2,둘째 또 고침,O-2\n");
        assertThat(back.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(back.mapping().notices()).isEmpty();
        assertThat(targets("rr-end|Base|B-1", D4)).containsExactly("rr-end|Other|O-1 ← src");
        assertThat(targets("rr-end|Base|B-1", D4.minusDays(1))).isEmpty();
        // 그 뒤의 판에서도 그대로다 (다시 끝내거나 다시 넣지 않는다).
        IngestResult after = file(pack, 4, D5, "B-1,첫째,O-1\nB-2,둘째 세 번째 고침,O-2\n");
        assertThat(after.mapping().notices()).isEmpty();
        assertThat(relations.relationsAsOf("rr-end|Base|B-1", D5)).hasSize(1).first()
            .satisfies(relation -> assertThat(relation.period().from()).isEqualTo(D4));
        // 맡길 것이 없으면 받지 않는다.
        assertThatThrownBy(() -> ends.release(pack, "uses", "Base", "B-1", "Other", "O-1", "reviewer-1", AT.plusSeconds(6000)))
            .isInstanceOfSatisfying(DirectRegistration.RejectedException.class,
                    e -> assertThat(e.code()).isEqualTo("NOTHING_TO_RELEASE"));
    }

    @Test
    void 파일에_맡긴_뒤에는_같은_파일을_그대로_다시_올려도_들어오고_그_관계를_또_끝내면_다시_막힌다() {
        PackDefinition pack = pack("rr-end-again");
        String rows = "B-1,첫째,O-1\nB-2,둘째,O-2\n";
        file(pack, 1, D1, rows);
        together(pack, RelationRegistration.prepareEnd(pack, "uses", "Base", "B-1", "Other", "O-1", D2, entities, relations), D2,
                100);
        ends.release(pack, "uses", "Base", "B-1", "Other", "O-1", "reviewer-1", AT.plusSeconds(1500));

        // 같은 파일을 그대로 다시 올린다 (바이트가 앞 판과 같다): 맡긴 관계가 있으므로 "내용이 같다"로 끝내지 않는다.
        IngestResult back = file(pack, 2, D3, rows);
        assertThat(back.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(targets("rr-end-again|Base|B-1", D3)).containsExactly("rr-end-again|Other|O-1 ← src");
        // 한 번 더 그대로 올리면 이제는 내용이 같다.
        assertThat(file(pack, 3, D4, rows).outcome()).isEqualTo(IngestOutcome.UNCHANGED);

        // 다시 끝낸다: 끝나고, 변동 이벤트가 생기고, 다시 막힌다.
        RelationRegistration.Registration again = RelationRegistration.prepareEnd(pack, "uses", "Base", "B-1", "Other", "O-1", D4,
                entities, relations);
        IngestResult ended = together(pack, again, D4, 5000).get(0);
        assertThat(ended.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.changeEvents(ended.editionId())).extracting(ChangeEvent::primaryEntityId)
            .containsExactly("rr-end-again|Base|B-1");
        assertThat(targets("rr-end-again|Base|B-1", D4)).isEmpty();
        assertThat(ends.blockedOf("rr-end-again", "rr-end-again|Base|B-1")).extracting(RegisteredRelationEnds.Blocked::endedOn)
            .containsExactly(D4);
        IngestResult still = file(pack, 4, D5, "B-1,첫째,O-1\nB-2,둘째 고침,O-2\n");
        assertThat(still.mapping().notices()).extracting(IngestNotice::code).containsExactly("ENDED_BY_REGISTRATION");
        assertThat(targets("rr-end-again|Base|B-1", D5)).isEmpty();
    }

    @Test
    void 맡긴_관계의_행이_건너뛰어_이어_둔_것이어도_같은_파일을_올릴_때마다_판이_생기지_않는다() {
        PackDefinition pack = pack("rr-end-carried");
        file(pack, 1, D1, "B-1,첫째,O-1\nB-2,둘째,O-2\n");
        together(pack, RelationRegistration.prepareEnd(pack, "uses", "Base", "B-1", "Other", "O-1", D2, entities, relations), D2,
                100);
        ends.release(pack, "uses", "Base", "B-1", "Other", "O-1", "reviewer-1", AT.plusSeconds(1500));

        // B-1 의 행이 두 번 나와 건너뛴다 (키가 겹친다): 그 항목은 앞 판의 것을 이어 둔다. 맡긴 관계는 다시 들어가지 않는다.
        String duplicated = "B-1,첫째,O-1\nB-1,첫째,O-1\nB-2,둘째 고침,O-2\n";
        IngestResult skipped = file(pack, 2, D3, duplicated);
        assertThat(skipped.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(targets("rr-end-carried|Base|B-1", D3)).isEmpty();
        // 같은 파일을 그대로 다시 올리면 내용이 같다: 올릴 때마다 판이 생기지 않는다.
        assertThat(file(pack, 3, D4, duplicated).outcome()).isEqualTo(IngestOutcome.UNCHANGED);
        // 파일을 바로잡으면 그 관계가 들어간다.
        IngestResult fixed = file(pack, 4, D5, "B-1,첫째,O-1\nB-2,둘째 고침,O-2\n");
        assertThat(fixed.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(targets("rr-end-carried|Base|B-1", D5)).containsExactly("rr-end-carried|Other|O-1 ← src");
    }

    @Test
    void 직접_등록한_관계도_끝내고_다시_등록할_수_있으며_끝낼_것이_없거나_끝낼_수_없으면_받지_않는다() {
        PackDefinition pack = pack("rr-end-direct");
        file(pack, 1, D1, "B-1,첫째,O-1\nB-2,둘째,O-2\n");
        together(pack, prepare(pack, "B-1", "O-2", false, D2), D2, 100);

        // 그 날 시작한 관계는 끝낼 수 없다. 그 날 유효한 관계가 없으면 끝낼 것이 없다.
        assertRejected(() -> RelationRegistration.prepareEnd(pack, "uses", "Base", "B-1", "Other", "O-2", D2, entities, relations),
                "RELATION_NOT_ENDABLE", "effectiveDate");
        assertRejected(() -> RelationRegistration.prepareEnd(pack, "uses", "Base", "B-2", "Other", "O-1", D3, entities, relations),
                "RELATION_NOT_FOUND", "to.key");
        assertRejected(() -> RelationRegistration.prepareEnd(pack, "uses", "Base", "B-9", "Other", "O-1", D3, entities, relations),
                "RELATION_END_NOT_FOUND", "from.key");

        RelationRegistration.Registration end = RelationRegistration.prepareEnd(pack, "uses", "Base", "B-1", "Other", "O-2", D3,
                entities, relations);
        IngestResult result = together(pack, end, D3, 200).get(0);
        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(targets("rr-end-direct|Base|B-1", D3)).containsExactly("rr-end-direct|Other|O-1 ← src");
        // 변동 이벤트에 바뀐 관계 유형이 적힌다: 그 유형으로 가리는 규칙이 이 끝내기에 돈다.
        assertThat(records.changeEvents(result.editionId())).extracting(ChangeEvent::changedRelationTypes)
            .containsExactly(List.of("uses"));
        // 이미 끝난 것을 또 끝낼 수는 없다.
        assertRejected(() -> RelationRegistration.prepareEnd(pack, "uses", "Base", "B-1", "Other", "O-2", D4, entities, relations),
                "RELATION_NOT_FOUND", "to.key");
        // 다시 등록한다: 새로 들어간다. 막힌 대상의 목록에서도 빠진다 (같은 관계가 다시 열려 있다).
        assertThat(ends.blockedOf("rr-end-direct", "rr-end-direct|Base|B-1")).hasSize(1);
        assertThat(together(pack, prepare(pack, "B-1", "O-2", false, D4), D4, 300).get(0).outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(targets("rr-end-direct|Base|B-1", D4)).hasSize(2);
        assertThat(ends.blockedOf("rr-end-direct", "rr-end-direct|Base|B-1")).isEmpty();
    }

    @Test
    void 같은_관계를_등록하면_앞의_것을_끝내고_그_날부터_새로_넣으며_파일의_판은_조용히_지난다() {
        PackDefinition pack = pack("rr-same");
        file(pack, 1, D1, "B-1,첫째,O-1\n");

        RelationRegistration.Registration first = prepare(pack, "B-1", "O-1", false, D2);
        assertThat(first.ended()).extracting(RelationRegistration.Ended::replaced).containsExactly(false);
        IngestResult result = together(first, D2, 100).get(0);
        assertThat(result.mapping().notices()).extracting(IngestNotice::kind, IngestNotice::code)
            .containsExactly(tuple("ENDED_RELATION", "SAME_RELATION"));
        assertThat(targets("rr-same|Base|B-1", D2.minusDays(1))).containsExactly("rr-same|Other|O-1 ← src");
        assertThat(targets("rr-same|Base|B-1", D2)).containsExactly("rr-same|Other|O-1 ← " + first.inputSourceId());

        // 파일은 그 관계를 그대로 적는다: 같은 관계가 직접 등록되어 있으므로 알리지 않는다.
        IngestResult next = file(pack, 2, D3, "B-1,첫째 고침,O-1\n");
        assertThat(next.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(next.mapping().notices()).isEmpty();
        assertThat(targets("rr-same|Base|B-1", D3)).containsExactly("rr-same|Other|O-1 ← " + first.inputSourceId());

        // 직접 등록한 같은 관계를 다시 등록한다: 앞의 등록의 것을 끝내고 새로 넣는다.
        RelationRegistration.Registration again = prepare(pack, "B-1", "O-1", false, D4);
        assertThat(again.ended()).extracting(end -> end.relation().provenance().inputSourceId())
            .containsExactly(first.inputSourceId());
        IngestResult second = together(again, D4, 200).get(0);
        assertThat(second.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(targets("rr-same|Base|B-1", D4)).hasSize(1);
        assertThat(relations.relationsAsOf("rr-same|Base|B-1", D4).get(0).period().from()).isEqualTo(D4);

        // 그 날 시작한 관계는 끝낼 수 없다: 같은 날 다시 등록하면 받지 않는다.
        assertThatThrownBy(() -> prepare(pack, "B-1", "O-1", false, D4))
            .isInstanceOfSatisfying(DirectRegistration.RejectedException.class, e -> {
                assertThat(e.code()).isEqualTo("RELATION_NOT_ENDABLE");
                assertThat(e.field()).isEqualTo("effectiveDate");
            });
    }

    @Test
    void 끝낸_관계를_다시_등록하면_새로_넣고_같은_두_번의_실행은_같은_결과다() {
        for (String packId : List.of("rr-again-a", "rr-again-b")) {
            PackDefinition pack = pack(packId);
            file(pack, 1, D1, "B-1,첫째,O-1\nB-2,둘째,O-2\n");
            together(prepare(pack, "B-1", "O-1", false, D2), D2, 100);
            // O-2 로 바꾼다: 직접 등록한 O-1 의 관계가 끝난다.
            together(prepare(pack, "B-1", "O-2", true, D3), D3, 200);
            assertThat(targets(packId + "|Base|B-1", D3)).hasSize(1).first().asString().startsWith(packId + "|Other|O-2");
            // O-1 을 다시 등록한다 (바꾸지 않는다): 끝난 것을 이은 것으로 보지 않고 새로 넣는다.
            RelationRegistration.Registration back = prepare(pack, "B-1", "O-1", false, D4);
            assertThat(back.ended()).isEmpty();
            assertThat(together(back, D4, 300).get(0).outcome()).isEqualTo(IngestOutcome.ACCEPTED);
            assertThat(targets(packId + "|Base|B-1", D4)).hasSize(2);
            assertThat(targets(packId + "|Base|B-1", D3)).hasSize(1);
        }
        // 두 Pack 의 결과가 식별자의 앞머리만 다르다.
        assertThat(targets("rr-again-a|Base|B-1", D4).stream().map(text -> text.replace("rr-again-a", "P")).toList())
            .isEqualTo(targets("rr-again-b|Base|B-1", D4).stream().map(text -> text.replace("rr-again-b", "P")).toList());
    }

    @Test
    void 틀린_등록은_무엇이_틀렸는지와_함께_거부한다() {
        PackDefinition pack = pack("rr-bad");
        file(pack, 1, D1, "B-1,첫째,O-1\n");

        assertRejected(() -> RelationRegistration.read(pack, "없는 관계", "Base", "B-1", "Other", "O-1", false),
                "UNKNOWN_RELATION_TYPE", "relationType");
        assertRejected(() -> RelationRegistration.read(pack, "uses", "없는 유형", "B-1", "Other", "O-1", false),
                "UNKNOWN_ENTITY_TYPE", "from.entityType");
        // 출발과 도착의 유형이 그 관계 유형의 것이어야 한다. 하위 유형은 받는다.
        assertRejected(() -> RelationRegistration.read(pack, "uses", "Other", "O-1", "Other", "O-2", false),
                "RELATION_TYPE_MISMATCH", "from.entityType");
        assertRejected(() -> RelationRegistration.read(pack, "uses", "Base", "B-1", "Base", "B-2", false),
                "RELATION_TYPE_MISMATCH", "to.entityType");
        assertThat(RelationRegistration.read(pack, "uses", "Sub", "S-1", "Other", "O-1", false).inputSourceId())
            .isEqualTo("direct-relation:uses|Sub|Other");
        for (String key : new String[] { null, "", " B-1", "B\r1", "B\u0000" }) {
            assertRejected(() -> RelationRegistration.read(pack, "uses", "Base", key, "Other", "O-1", false), "INVALID_KEY",
                    "from.key");
            assertRejected(() -> RelationRegistration.read(pack, "uses", "Base", "B-1", "Other", key, false), "INVALID_KEY",
                    "to.key");
        }
        assertRejected(() -> RelationRegistration.read(pack, "self", "Base", "B-1", "Base", "B-1", false), "SELF_RELATION",
                "to.key");
        // 관계는 있는 개체 사이에만 등록한다. 함께 등록하는 개체는 있는 것으로 본다.
        assertRejected(() -> prepare(pack, "B-9", "O-1", false, D2), "RELATION_END_NOT_FOUND", "from.key");
        assertRejected(() -> prepare(pack, "B-1", "O-9", false, D2), "RELATION_END_NOT_FOUND", "to.key");
        assertThat(RelationRegistration.prepare(pack, "uses", "Base", "B-9", "Other", "O-1", false, D2, entities, relations,
                Set.of("rr-bad|Base|B-9")).ended()).isEmpty();
        // 거부한 등록은 아무것도 남기지 않았다.
        assertThat(targets("rr-bad|Base|B-1", D2)).containsExactly("rr-bad|Other|O-1 ← src");
    }

    @Test
    void 함께_넣는_등록은_하나라도_받지_않으면_앞의_것까지_남지_않는다() {
        PackDefinition pack = pack("rr-together");
        file(pack, 1, D1, "B-1,첫째,O-1\nB-2,둘째,O-2\n");
        // B-1 → O-2 의 입력 자료에 뒤의 날의 등록이 이미 있다.
        together(prepare(pack, "B-1", "O-2", false, D3), D3, 100);

        // 개체 하나와 관계 하나를 그보다 앞선 날로 함께 넣는다: 관계의 묶음이 거부되므로 개체도 남지 않는다.
        DirectRegistration.Registration entity = DirectRegistration.read(pack, "Base", "B-7", java.util.Map.of("title", "일곱째"));
        RelationRegistration.Registration relation = RelationRegistration.prepare(pack, "uses", "Base", "B-7", "Other", "O-2",
                false, D2, entities, relations, Set.of(entity.entity().id()));
        List<EditionIngest.Submission> both = List.of(
                new EditionIngest.Submission(DirectRegistration.withSource(pack, "Base"), entity.inputSourceId(), entity.content(),
                        List.of()),
                new EditionIngest.Submission(RelationRegistration.withSource(pack, relation), relation.inputSourceId(),
                        relation.content(), relation.ended()));
        assertThatThrownBy(() -> ingest.ingestTogether(both, D2, AT.plusSeconds(200)))
            .isInstanceOfSatisfying(EditionIngest.NotAcceptedException.class, e -> {
                assertThat(e.index()).isEqualTo(1);
                assertThat(e.result().reasonCode()).isEqualTo("EFFECTIVE_DATE_BEFORE_PREVIOUS");
            });
        assertThat(entities.find("rr-together|Base|B-7")).isEmpty();

        // 받을 수 있는 날이면 둘 다 들어간다: 판이 둘이다.
        RelationRegistration.Registration later = RelationRegistration.prepare(pack, "uses", "Base", "B-7", "Other", "O-2",
                false, D4, entities, relations, Set.of(entity.entity().id()));
        List<IngestResult> done = ingest.ingestTogether(List.of(
                new EditionIngest.Submission(DirectRegistration.withSource(pack, "Base"), entity.inputSourceId(), entity.content(),
                        List.of()),
                new EditionIngest.Submission(RelationRegistration.withSource(pack, later), later.inputSourceId(), later.content(),
                        later.ended())),
                D4, AT.plusSeconds(300));
        assertThat(done).extracting(IngestResult::outcome).containsExactly(IngestOutcome.ACCEPTED, IngestOutcome.ACCEPTED);
        assertThat(targets("rr-together|Base|B-7", D4)).hasSize(1).first().asString().startsWith("rr-together|Other|O-2");
    }

    // 카드 C-35 (D2 AD-553): 등록의 판은 제 항목만 적는다. 앞의 상태는 같은 키의 가장 뒤의 항목에서 찾는다.
    @Test
    void 등록과_끝내기의_판은_제_항목만_적고_사이에_다른_등록이_있어도_같은_관계의_앞의_상태를_찾는다() {
        PackDefinition pack = pack("rr-own-items");
        file(pack, 1, D1, "B-1,첫째,O-1\nB-2,둘째,O-2\n");

        // 서로 다른 관계 둘을 등록한다.
        IngestResult first = together(prepare(pack, "B-1", "O-2", false, D2), D2, 100).get(0);
        IngestResult second = together(prepare(pack, "B-2", "O-1", false, D2), D2, 200).get(0);
        assertThat(records.items(first.editionId())).hasSize(1);
        assertThat(records.items(second.editionId())).hasSize(1);
        assertThat(records.items(second.editionId()).get(0).itemKey())
            .isNotEqualTo(records.items(first.editionId()).get(0).itemKey());

        // 첫 관계를 끝낸다: 사이에 다른 등록의 판이 있어도 그 관계를 넣어 둔 항목을 찾아 끝낸다.
        RelationRegistration.Registration ending = RelationRegistration.prepareEnd(pack, "uses", "Base", "B-1", "Other", "O-2",
                D3, entities, relations);
        IngestResult ended = together(ending, D3, 300).get(0);
        assertThat(ended.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.items(ended.editionId())).hasSize(1);
        assertThat(records.items(ended.editionId()).get(0).itemKey())
            .isEqualTo(records.items(first.editionId()).get(0).itemKey());
        assertThat(records.changeEvents(ended.editionId())).extracting(ChangeEvent::kind).containsExactly(ChangeKind.CHANGED);
        assertThat(targets("rr-own-items|Base|B-1", D3)).containsExactly("rr-own-items|Other|O-1 ← src");
        assertThat(targets("rr-own-items|Base|B-1", D3.minusDays(1))).hasSize(2);
        // 다른 등록의 관계는 그대로다.
        assertThat(targets("rr-own-items|Base|B-2", D3)).containsExactly("rr-own-items|Other|O-1 ← " + ending.inputSourceId(),
                "rr-own-items|Other|O-2 ← src");

        // 끝낸 관계를 다시 등록한다: 새로 넣는다.
        IngestResult again = together(prepare(pack, "B-1", "O-2", false, D4), D4, 400).get(0);
        assertThat(again.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.items(again.editionId())).hasSize(1);
        assertThat(targets("rr-own-items|Base|B-1", D4)).hasSize(2);
        assertThat(targets("rr-own-items|Base|B-1", D4.minusDays(1))).hasSize(1);

        // 열려 있는 같은 관계를 다시 등록한다 (사이에 다른 키의 판이 있다): 앞의 것을 그 날로 끝내고 새로 넣는다.
        together(prepare(pack, "B-2", "O-1", false, D4), D4, 450);
        RelationRegistration.Registration same = prepare(pack, "B-1", "O-2", false, D5);
        assertThat(same.ended()).extracting(end -> end.relation().targetEntityId(), RelationRegistration.Ended::replaced)
            .containsExactly(tuple("rr-own-items|Other|O-2", false));
        IngestResult sameResult = together(same, D5, 500).get(0);
        assertThat(sameResult.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.items(sameResult.editionId())).hasSize(1);
        assertThat(targets("rr-own-items|Base|B-1", D5)).containsExactly("rr-own-items|Other|O-1 ← src",
                "rr-own-items|Other|O-2 ← " + same.inputSourceId());

        // 바꾸는 등록: 다른 키로 등록해 둔 관계 (B-2 → O-1)와 파일의 같은 관계 (B-2 → O-2)를 끝내고 하나만 남긴다.
        RelationRegistration.Registration replacing = prepare(pack, "B-2", "O-2", true, D5);
        assertThat(replacing.ended()).extracting(end -> end.relation().targetEntityId())
            .containsExactlyInAnyOrder("rr-own-items|Other|O-1", "rr-own-items|Other|O-2");
        IngestResult replaced = together(replacing, D5, 600).get(0);
        assertThat(replaced.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.items(replaced.editionId())).hasSize(1);
        assertThat(targets("rr-own-items|Base|B-2", D5)).containsExactly("rr-own-items|Other|O-2 ← " + replacing.inputSourceId());
        // B-1 의 관계는 그대로다.
        assertThat(targets("rr-own-items|Base|B-1", D5)).hasSize(2);
    }

    // ── 도우미 ──────────────────────────────────────────────────

    private RelationRegistration.Registration prepare(PackDefinition pack, String sourceKey, String targetKey, boolean replace,
            LocalDate effectiveDate) {
        return RelationRegistration.prepare(pack, "uses", "Base", sourceKey, "Other", targetKey, replace, effectiveDate, entities,
                relations, Set.of());
    }

    private List<IngestResult> together(RelationRegistration.Registration registration, LocalDate effectiveDate, int seconds) {
        return together(pack(registration.source().packId()), registration, effectiveDate, seconds);
    }

    private List<IngestResult> together(PackDefinition pack, RelationRegistration.Registration registration,
            LocalDate effectiveDate, int seconds) {
        return ingest.ingestTogether(
                List.of(new EditionIngest.Submission(RelationRegistration.withSource(pack, registration),
                        registration.inputSourceId(), registration.content(), registration.ended())),
                effectiveDate, AT.plusSeconds(seconds));
    }

    /** 관계의 시작일의 열 (since)이 있는 파일의 판. */
    private IngestResult dated(PackDefinition pack, int no, LocalDate effectiveDate, String rows) {
        return ingest.ingest(pack, "src", "판 " + no + ".csv", ("code,title,other,since\n" + rows).getBytes(StandardCharsets.UTF_8),
                effectiveDate, AT.plusSeconds(no * 1000L));
    }

    private IngestResult file(PackDefinition pack, int no, LocalDate effectiveDate, String rows) {
        return ingest.ingest(pack, "src", "판 " + no + ".csv", (HEADER + rows).getBytes(StandardCharsets.UTF_8), effectiveDate,
                AT.plusSeconds(no * 1000L));
    }

    /** 그 개체에서 나가는, 그 날 유효한 관계의 도착과 그것을 넣은 입력 자료. 도착의 글자 코드 순이다. */
    private List<String> targets(String entityId, LocalDate asOf) {
        return relations.relationsAsOf(entityId, asOf)
            .stream()
            .filter(relation -> relation.sourceEntityId().equals(entityId))
            .sorted(java.util.Comparator.comparing(Relation::targetEntityId).thenComparing(Relation::id))
            .map(relation -> relation.targetEntityId() + " ← " + relation.provenance().inputSourceId())
            .toList();
    }

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String code, String field) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DirectRegistration.RejectedException.class, e -> {
            assertThat(e.code()).isEqualTo(code);
            assertThat(e.field()).isEqualTo(field);
            assertThat(e.getMessage()).isNotBlank();
        });
    }

    private static PackDefinition pack(String packId) {
        return pack(packId, null);
    }

    /** @param sinceColumn 파일의 매핑이 관계의 시작일을 읽을 열. 없으면 null */
    private static PackDefinition pack(String packId, String sinceColumn) {
        MappedEntityRef base = new MappedEntityRef("Base", "code");
        MappingDefinition file = new MappingDefinition("src", MappingFileFormat.CSV, null, null, List.of(), List.of("code"), base,
                List.of(new MappedEntity("Base", "code",
                        List.of(new MappedAttribute("title", "title", null, null, null, null, null, null)))),
                List.of(new MappedRelation("uses", base, new MappedEntityRef("Other", "other"), sinceColumn, null)));
        return new PackDefinition(packId, "이름표", 3, AT,
                List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null),
                        new EntityTypeDefinition("Other", "다른 것", List.of(), null),
                        new EntityTypeDefinition("Sub", "하위", List.of("Base"), null)),
                List.of(new RelationTypeDefinition("self", "스스로", "Base", "Base", PackImpactDirection.BOTH),
                        new RelationTypeDefinition("uses", "쓴다", "Base", "Other", PackImpactDirection.SOURCE_TO_TARGET)),
                List.of(new AttributeDefinition("title", "제목", "Base", ValueFormat.STRING)), List.of(), List.of(file));
    }
}
