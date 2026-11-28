package com.altumlab.tabnit.link;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 카드 C-17 수용 기준: 파일을 쓰기 없이 매핑에 돌려 본다. 결과가 실제로 넣었을 때와 같다 (D2 AD-440, D7).
 *
 * <p>어느 Pack 과도 무관한 일반 시험이다. 유형과 속성의 이름, 값은 지어낸 것이다. 시험마다 다른 Pack 식별자를 쓴다.
 */
class EditionPreviewTest {

    private static final Instant RECEIVED_AT = Instant.parse("2026-03-02T01:00:00Z");

    private static final LocalDate EFFECTIVE = LocalDate.parse("2026-03-01");

    private static final MappedEntityRef BASE_BY_CODE = new MappedEntityRef("Base", "code");

    private static final String FIRST = "code,title,other\nB-2,둘째,O-1\nB-1,첫째,O-1\nB-3,셋째,O-2\n";

    /** 둘째 판: B-1 의 제목이 바뀌고, B-3 이 없어지고, B-4 가 생기고, 한 행은 칸 수가 틀렸다. */
    private static final String SECOND = "code,title,other\nB-2,둘째,O-1\nB-1,첫째 고침,O-1\nB-4,넷째,O-9\nB-5,칸이 모자란다\n";

    private final EditionIngest ingest = new EditionIngest(LinkTestDatabase.dataSource());

    private final JdbcTemplate jdbc = new JdbcTemplate(LinkTestDatabase.dataSource());

    @Test
    void 첫_판을_돌려_보면_받아들일_항목을_답하고_아무것도_남기지_않는다() {
        PackDefinition pack = pack("pv-first");

        IngestPreview preview = ingest.preview(pack, "src", bytes(FIRST), EFFECTIVE, RECEIVED_AT);

        assertThat(preview.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(preview.editionNo()).isEqualTo(1);
        assertThat(preview.previousEditionId()).isNull();
        assertThat(preview.reasonCode()).isNull();
        assertThat(preview.mapping().items()).extracting(IngestedItem::itemKey).containsExactly("B-1", "B-2", "B-3");
        // 첫 판에는 앞 판과 견줄 것이 없다.
        assertThat(preview.mapping().changes()).isEmpty();
        // 판, 투입 기록, 개체, 관계, 속성 값 어느 것도 남지 않았다.
        assertThat(stored("pv-first")).isEqualTo(List.of(0, 0, 0, 0, 0));
    }

    @Test
    void 돌려_본_결과는_실제로_넣은_결과와_같다() {
        PackDefinition pack = pack("pv-same");
        // 첫 판도, 둘째 판도 돌려 본 것과 넣은 것이 같다.
        IngestPreview first = ingest.preview(pack, "src", bytes(FIRST), EFFECTIVE, RECEIVED_AT);
        IngestResult firstIngest = ingest.ingest(pack, "src", "첫 판.csv", bytes(FIRST), EFFECTIVE, RECEIVED_AT);
        assertThat(first.mapping()).isEqualTo(firstIngest.mapping());
        List<Integer> afterFirst = stored("pv-same");

        IngestPreview second = ingest.preview(pack, "src", bytes(SECOND), EFFECTIVE.plusDays(30), RECEIVED_AT.plusSeconds(60));

        // 돌려 본 것은 저장소를 바꾸지 않는다.
        assertThat(stored("pv-same")).isEqualTo(afterFirst);
        assertThat(second.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(second.editionNo()).isEqualTo(2);
        assertThat(second.previousEditionId()).isEqualTo("pv-same|src|1");
        // 추가, 변경, 삭제와 건너뛴 행이 모두 들어 있는 판이다.
        assertThat(second.mapping().changes()).extracting(ItemChange::itemKey, ItemChange::kind)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("B-1", ChangeKind.CHANGED),
                    org.assertj.core.groups.Tuple.tuple("B-3", ChangeKind.REMOVED),
                    org.assertj.core.groups.Tuple.tuple("B-4", ChangeKind.ADDED));
        assertThat(second.mapping().notices()).extracting(IngestNotice::kind).contains("SKIPPED_ROW");

        IngestResult secondIngest = ingest.ingest(pack, "src", "둘째 판.csv", bytes(SECOND), EFFECTIVE.plusDays(30),
                RECEIVED_AT.plusSeconds(60));

        assertThat(secondIngest.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(secondIngest.editionId()).isEqualTo("pv-same|src|2");
        // 항목, 알림, 바뀐 항목이 모두 같다.
        assertThat(second.mapping()).isEqualTo(secondIngest.mapping());
    }

    @Test
    void 두_번_돌려_봐도_결과가_같다() {
        PackDefinition pack = pack("pv-twice");
        ingest.ingest(pack, "src", null, bytes(FIRST), EFFECTIVE, RECEIVED_AT);

        IngestPreview once = ingest.preview(pack, "src", bytes(SECOND), EFFECTIVE.plusDays(1), RECEIVED_AT.plusSeconds(1));

        assertThat(ingest.preview(pack, "src", bytes(SECOND), EFFECTIVE.plusDays(1), RECEIVED_AT.plusSeconds(1)))
            .isEqualTo(once);
    }

    @Test
    void 바로_앞_판과_내용이_같으면_바뀐_것이_없다고_답한다() {
        PackDefinition pack = pack("pv-unchanged");
        ingest.ingest(pack, "src", null, bytes(FIRST), EFFECTIVE, RECEIVED_AT);
        List<Integer> before = stored("pv-unchanged");

        // 적용일이 달라도 내용이 같으면 판을 만들지 않는다 (D2 AD-155).
        IngestPreview preview = ingest.preview(pack, "src", bytes(FIRST), EFFECTIVE.plusDays(10), RECEIVED_AT.plusSeconds(1));

        assertThat(preview.outcome()).isEqualTo(IngestOutcome.UNCHANGED);
        assertThat(preview.previousEditionId()).isEqualTo("pv-unchanged|src|1");
        assertThat(preview.editionNo()).isNull();
        assertThat(preview.mapping()).isNull();
        // 실제로 넣으면 투입 기록이 한 줄 더 남지만 돌려 본 것은 남지 않는다.
        assertThat(stored("pv-unchanged")).isEqualTo(before);
    }

    @Test
    void 거부될_파일은_실제로_넣었을_때와_같은_이유로_거부된다고_답하고_투입_기록을_남기지_않는다() {
        PackDefinition pack = pack("pv-reject");
        ingest.ingest(pack, "src", null, bytes(FIRST), EFFECTIVE, RECEIVED_AT);
        List<Integer> before = stored("pv-reject");

        // 적용일이 앞 판보다 뒤가 아니다, 받은 때가 앞 판보다 이르다, 열이 빠졌다.
        Object[][] cases = { { bytes(SECOND), EFFECTIVE, RECEIVED_AT.plusSeconds(1) },
                { bytes(SECOND), EFFECTIVE.plusDays(1), RECEIVED_AT.minusSeconds(1) },
                { bytes("code,title\nB-1,첫째\n"), EFFECTIVE.plusDays(1), RECEIVED_AT.plusSeconds(1) } };
        List<IngestPreview> previews = new java.util.ArrayList<>();
        for (Object[] one : cases) {
            previews.add(ingest.preview(pack, "src", (byte[]) one[0], (LocalDate) one[1], (Instant) one[2]));
        }
        assertThat(stored("pv-reject")).isEqualTo(before);

        assertThat(previews).extracting(IngestPreview::reasonCode)
            .containsExactly("EFFECTIVE_DATE_NOT_AFTER_PREVIOUS", "RECEIVED_BEFORE_PREVIOUS", "MISSING_COLUMN");
        for (int i = 0; i < cases.length; i++) {
            IngestPreview preview = previews.get(i);
            assertThat(preview.outcome()).isEqualTo(IngestOutcome.REJECTED);
            assertThat(preview.mapping()).isNull();
            IngestResult real = ingest.ingest(pack, "src", null, (byte[]) cases[i][0], (LocalDate) cases[i][1],
                    (Instant) cases[i][2]);
            assertThat(real.outcome()).isEqualTo(IngestOutcome.REJECTED);
            assertThat(preview.reasonCode()).isEqualTo(real.reasonCode());
            assertThat(preview.reasonDetail()).isEqualTo(real.reasonDetail());
        }
    }

    @Test
    void 받는_크기를_넘는_파일은_너무_크다고_답한다() {
        EditionIngest small = new EditionIngest(LinkTestDatabase.dataSource(), 10);

        IngestPreview preview = small.preview(pack("pv-large"), "src", bytes(FIRST), EFFECTIVE, RECEIVED_AT);

        assertThat(preview.outcome()).isEqualTo(IngestOutcome.REJECTED);
        assertThat(preview.reasonCode()).isEqualTo("FILE_TOO_LARGE");
        assertThat(preview.reasonDetail()).isEqualTo(Integer.toString(bytes(FIRST).length));
        assertThat(stored("pv-large")).isEqualTo(List.of(0, 0, 0, 0, 0));
    }

    @Test
    void 빈_파일과_머리글만_있는_파일도_실제와_같이_답한다() {
        PackDefinition pack = pack("pv-empty");

        for (String text : new String[] { "", "code,title,other\n" }) {
            IngestPreview preview = ingest.preview(pack, "src", bytes(text), EFFECTIVE, RECEIVED_AT);
            IngestResult real = new EditionIngest(LinkTestDatabase.dataSource()).ingest(pack("pv-empty-real-" + text.length()),
                    "src", null, bytes(text), EFFECTIVE, RECEIVED_AT);
            assertThat(preview.outcome()).as("파일 [%s]", text).isEqualTo(real.outcome());
            assertThat(preview.reasonCode()).isEqualTo(real.reasonCode());
            assertThat(preview.mapping()).isEqualTo(real.mapping());
        }
        assertThat(stored("pv-empty")).isEqualTo(List.of(0, 0, 0, 0, 0));
    }

    @Test
    void 잘못_부른_것은_실제로_넣을_때와_같이_거부한다() {
        PackDefinition pack = pack("pv-wrong");

        assertThatThrownBy(() -> ingest.preview(pack, "none", bytes(FIRST), EFFECTIVE, RECEIVED_AT))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("none");
        assertThatThrownBy(() -> ingest.preview(pack, "src", bytes(FIRST), LocalDate.of(10000, 1, 1), RECEIVED_AT))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("적용일");
        assertThatThrownBy(() -> ingest.preview(pack, "src", null, EFFECTIVE, RECEIVED_AT))
            .isInstanceOf(NullPointerException.class);
    }

    /** 그 Pack 의 판, 투입 기록, 개체, 관계, 속성 값의 수. */
    private List<Integer> stored(String packId) {
        return List.of(count("edition", packId), count("ingest_record", packId), count("entity", packId),
                count("relation", packId), count("attribute_value", packId));
    }

    private int count(String table, String packId) {
        return jdbc.queryForObject("select count(*) from " + table + " where pack_id = ?", Integer.class, packId);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** 지어낸 작은 Pack 의 정의. 입력 자료 src 는 Base 의 개체를 만들고 제목을 넣고 Other 로 잇는다. 열: code, title, other. */
    private static PackDefinition pack(String packId) {
        MappingDefinition mapping = new MappingDefinition("src", MappingFileFormat.CSV, null, null, List.of(), List.of("code"),
                BASE_BY_CODE,
                List.of(new MappedEntity("Base", "code",
                        List.of(new MappedAttribute("title", "title", null, null, null, null, null, null)))),
                List.of(new MappedRelation("links", BASE_BY_CODE, new MappedEntityRef("Other", "other"), null, null)));
        return new PackDefinition(packId, "이름표", 3, RECEIVED_AT,
                List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null),
                        new EntityTypeDefinition("Other", "다른 것", List.of(), null)),
                List.of(new RelationTypeDefinition("links", "잇는다", "Base", "Other", PackImpactDirection.SOURCE_TO_TARGET)),
                List.of(new AttributeDefinition("title", "제목", "Base", ValueFormat.STRING)), List.of(), List.of(mapping));
    }
}
