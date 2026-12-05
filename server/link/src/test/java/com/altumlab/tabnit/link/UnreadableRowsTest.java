package com.altumlab.tabnit.link;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.altumlab.tabnit.pack.AttributeDefinition;
import com.altumlab.tabnit.pack.EntityTypeDefinition;
import com.altumlab.tabnit.pack.MappedAttribute;
import com.altumlab.tabnit.pack.MappedEntity;
import com.altumlab.tabnit.pack.MappedEntityRef;
import com.altumlab.tabnit.pack.MappingDefinition;
import com.altumlab.tabnit.pack.MappingFileFormat;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.ValueFormat;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * C-37 수용 기준 (D2 AD-558 의 (7), AD-562): 읽지 못해 건너뛴 행을 판정을 기다리는 목록으로 읽는다. 사람이 "확인"으로 닫거나,
 * 같은 입력 자료에 새 판이 들어오면 닫힌다. 넣을 수 있는 행이 아니다: 승인은 없다.
 *
 * <p>어느 Pack 과도 무관한 일반 시험이다. 유형, 속성, 값, 아이디는 모두 지어낸 것이다.
 */
class UnreadableRowsTest {

    private static final Instant AT = Instant.parse("2026-03-02T01:00:00Z");

    private static final Instant WHEN = Instant.parse("2026-03-05T02:03:04.123456Z");

    private static final LocalDate D1 = LocalDate.parse("2026-03-01");

    private static final LocalDate D2 = LocalDate.parse("2026-06-01");

    private static final String HEADER = "code,title,count\n";

    private final EditionIngest ingest = new EditionIngest(LinkTestDatabase.dataSource());

    private final UnreadableRows unreadable = new UnreadableRows(LinkTestDatabase.dataSource());

    @Test
    void 읽지_못한_행은_행마다_하나로_까닭과_함께_읽히고_차례가_정해져_있다() {
        PackDefinition pack = pack("ur-list");
        // src: 2행은 수가 숫자가 아니다, 3행은 키가 비었다, 4행은 읽힌다. other: 2행은 키가 비었다.
        String edition = put(pack, "src", 1, D1, HEADER + "B-1,첫째,많음\n,제목,1\nB-2,둘째,2\n").editionId();
        String other = put(pack, "other", 2, D1, HEADER + ",제목,1\nB-9,아홉째,9\n").editionId();

        List<UnreadableRow> rows = unreadable.list("ur-list", null, 0, 50);

        // 입력 자료의 식별자, 판 번호가 큰 것부터, 행 번호 순이다. 읽힌 행은 없다.
        assertThat(rows).extracting(UnreadableRow::inputSourceId, UnreadableRow::editionId, UnreadableRow::rowNo)
            .containsExactly(tuple("other", other, 2), tuple("src", edition, 2), tuple("src", edition, 3));
        assertThat(unreadable.count("ur-list", null)).isEqualTo(3);
        UnreadableRow second = rows.get(1);
        assertThat(second.id()).isEqualTo(QuarantinedRows.id(edition, 2));
        assertThat(second.packId()).isEqualTo("ur-list");
        assertThat(second.editionNo()).isEqualTo(1);
        assertThat(second.effectiveDate()).isEqualTo(D1);
        assertThat(second.status()).isEqualTo(UnreadableRow.Status.PENDING);
        assertThat(second.acknowledgedBy()).isNull();
        assertThat(second.closedByEditionId()).isNull();
        // 까닭은 그 판의 알림 그대로다: 코드, 걸린 열, 걸린 값.
        assertThat(second.reasons()).extracting(IngestNotice::kind, IngestNotice::code, IngestNotice::subject, IngestNotice::detail)
            .containsExactly(tuple("SKIPPED_ROW", "INVALID_VALUE", "count", "많음"));
        assertThat(rows.get(2).reasons()).extracting(IngestNotice::code).containsExactly("BLANK_KEY");
        // 두 번 읽어도 같다. 나눠 읽어도 같은 차례다.
        assertThat(unreadable.list("ur-list", null, 0, 50)).isEqualTo(rows);
        assertThat(unreadable.list("ur-list", null, 1, 1)).containsExactly(rows.get(1));
        assertThat(unreadable.find(second.id())).contains(second);
        // 다른 Pack, 없는 Pack 은 비어 있다.
        assertThat(unreadable.list("ur-none", null, 0, 50)).isEmpty();
        assertThat(unreadable.count("ur-none", null)).isZero();
        assertThatThrownBy(() -> unreadable.list("ur-list", null, -1, 50)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> unreadable.list("ur-list", null, 0, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 확인하면_닫히고_누가_언제_확인했는지가_남으며_두_번_확인할_수_없다() {
        PackDefinition pack = pack("ur-ack");
        String edition = put(pack, "src", 1, D1, HEADER + "B-1,첫째,많음\n,제목,1\n").editionId();
        String id = QuarantinedRows.id(edition, 2);

        UnreadableRow done = unreadable.acknowledge(id, "ur-reviewer", "원본을 고쳐 다음 판에 넣는다", WHEN);

        assertThat(done.status()).isEqualTo(UnreadableRow.Status.ACKNOWLEDGED);
        assertThat(done.acknowledgedBy()).isEqualTo("ur-reviewer");
        assertThat(done.acknowledgedAt()).isEqualTo(WHEN.truncatedTo(ChronoUnit.MICROS));
        assertThat(done.note()).isEqualTo("원본을 고쳐 다음 판에 넣는다");
        assertThat(unreadable.find(id)).contains(done);
        // 상태로 거른다.
        assertThat(unreadable.list("ur-ack", UnreadableRow.Status.PENDING, 0, 50)).extracting(UnreadableRow::rowNo).containsExactly(3);
        assertThat(unreadable.list("ur-ack", UnreadableRow.Status.ACKNOWLEDGED, 0, 50)).extracting(UnreadableRow::rowNo)
            .containsExactly(2);
        assertThat(unreadable.count("ur-ack", UnreadableRow.Status.PENDING)).isEqualTo(1);
        assertThat(unreadable.count("ur-ack", UnreadableRow.Status.ACKNOWLEDGED)).isEqualTo(1);
        // 사유는 없어도 된다.
        assertThat(unreadable.acknowledge(QuarantinedRows.id(edition, 3), "ur-reviewer", null, WHEN).note()).isNull();

        // 이미 확인한 행, 없는 행, 읽힌 행 (건너뛴 것이 아니다), 모양이 틀린 식별자.
        assertThatThrownBy(() -> unreadable.acknowledge(id, "ur-other", null, WHEN.plusSeconds(1)))
            .isInstanceOfSatisfying(UnreadableRowRejectedException.class, e -> {
                assertThat(e.code()).isEqualTo("ALREADY_CLOSED");
                assertThat(e.detail()).isEqualTo("ACKNOWLEDGED");
            });
        for (String missing : List.of(QuarantinedRows.id(edition, 9), QuarantinedRows.id(edition, 1), "없는-판|1", "모양이-틀림", "")) {
            assertThatThrownBy(() -> unreadable.acknowledge(missing, "ur-reviewer", null, WHEN))
                .as(missing)
                .isInstanceOfSatisfying(UnreadableRowRejectedException.class, e -> assertThat(e.code()).isEqualTo("NOT_FOUND"));
        }
        // 처음 확인한 것이 그대로다.
        assertThat(unreadable.find(id).orElseThrow().acknowledgedBy()).isEqualTo("ur-reviewer");
        // 누가와 언제는 반드시 있어야 한다.
        assertThatThrownBy(() -> unreadable.acknowledge(id, " ", null, WHEN)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> unreadable.acknowledge(id, "ur-reviewer", null, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void 같은_입력_자료에_새_판이_들어오면_닫히고_확인한_것은_확인한_채이며_다른_입력_자료의_판은_닫지_않는다() {
        PackDefinition pack = pack("ur-close");
        String first = put(pack, "src", 1, D1, HEADER + "B-1,첫째,많음\n,제목,1\nB-2,둘째,2\n").editionId();
        String otherFirst = put(pack, "other", 2, D1, HEADER + ",제목,1\nB-9,아홉째,9\n").editionId();
        unreadable.acknowledge(QuarantinedRows.id(first, 3), "ur-reviewer", null, WHEN);

        // src 에 고친 판이 들어온다: 2행은 여전히 읽지 못한다 (새 판의 것으로 다시 생긴다).
        String second = put(pack, "src", 3, D2, HEADER + "B-1,첫째,많음\nB-3,셋째,3\nB-2,둘째,2\n").editionId();

        // 앞 판의 판정하지 않은 행은 닫혔다. 닫은 판은 바로 다음 판이다.
        UnreadableRow closed = unreadable.find(QuarantinedRows.id(first, 2)).orElseThrow();
        assertThat(closed.status()).isEqualTo(UnreadableRow.Status.SUPERSEDED);
        assertThat(closed.closedByEditionId()).isEqualTo(second);
        // 확인한 것은 확인한 채다.
        assertThat(unreadable.find(QuarantinedRows.id(first, 3)).orElseThrow().status()).isEqualTo(UnreadableRow.Status.ACKNOWLEDGED);
        // 새 판의 읽지 못한 행은 기다린다. 다른 입력 자료의 것도 그대로 기다린다.
        assertThat(unreadable.list("ur-close", UnreadableRow.Status.PENDING, 0, 50))
            .extracting(UnreadableRow::editionId, UnreadableRow::rowNo)
            .containsExactly(tuple(otherFirst, 2), tuple(second, 2));
        // 닫힌 행은 확인할 수 없다.
        assertThatThrownBy(() -> unreadable.acknowledge(QuarantinedRows.id(first, 2), "ur-reviewer", null, WHEN))
            .isInstanceOfSatisfying(UnreadableRowRejectedException.class, e -> {
                assertThat(e.code()).isEqualTo("ALREADY_CLOSED");
                assertThat(e.detail()).isEqualTo("SUPERSEDED");
            });
        assertThat(unreadable.count("ur-close", UnreadableRow.Status.SUPERSEDED)).isEqualTo(1);

        // 변경 묶음은 닫지 않는다: 담긴 행만 다시 판단하고, 읽지 못한 행은 키로 맞춰 볼 수 없다. 전체 판이 와야 닫힌다.
        IngestResult partial = ingest.ingest(pack, "other", "묶음.csv", (HEADER + "B-8,여덟째,8\n").getBytes(StandardCharsets.UTF_8), D2,
                AT.plusSeconds(4), EditionKind.PARTIAL);
        assertThat(partial.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(unreadable.find(QuarantinedRows.id(otherFirst, 2)).orElseThrow().status()).isEqualTo(UnreadableRow.Status.PENDING);
        put(pack, "other", 5, LocalDate.parse("2026-09-01"), HEADER + "B-8,여덟째,8\nB-9,아홉째,9\n");
        assertThat(unreadable.find(QuarantinedRows.id(otherFirst, 2)).orElseThrow().status())
            .isEqualTo(UnreadableRow.Status.SUPERSEDED);
    }

    @Test
    void 건너뛴_행이_없는_판과_빈_자료에서는_비어_있다() {
        PackDefinition pack = pack("ur-empty");
        put(pack, "src", 1, D1, HEADER + "B-1,첫째,1\n");

        assertThat(unreadable.list("ur-empty", null, 0, 50)).isEmpty();
        assertThat(unreadable.count("ur-empty", null)).isZero();
        assertThat(unreadable.find("ur-empty|src|1|2")).isEmpty();
    }

    private IngestResult put(PackDefinition pack, String inputSourceId, int no, LocalDate effectiveDate, String csv) {
        IngestResult result = ingest.ingest(pack, inputSourceId, "판 " + no + ".csv", csv.getBytes(StandardCharsets.UTF_8),
                effectiveDate, AT.plusSeconds(no));
        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        return result;
    }

    /** 유형 Base 의 개체에 제목과 수를 넣는 매핑 둘 (src, other). 열: code, title, count. */
    private static PackDefinition pack(String packId) {
        return new PackDefinition(packId, "이름표", 3, AT, List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null)), List.of(),
                List.of(new AttributeDefinition("count", "수", "Base", ValueFormat.INTEGER),
                        new AttributeDefinition("title", "제목", "Base", ValueFormat.STRING)),
                List.of(), List.of(mapping("src"), mapping("other")), List.of(), "");
    }

    private static MappingDefinition mapping(String inputSourceId) {
        return new MappingDefinition(inputSourceId, MappingFileFormat.CSV, null, null, List.of(), List.of("code"),
                new MappedEntityRef("Base", "code"),
                List.of(new MappedEntity("Base", "code",
                        List.of(new MappedAttribute("title", "title", null, null, null, null, null, null),
                                new MappedAttribute("count", "count", null, null, null, null, null, null)))),
                List.of(), null, null);
    }
}
