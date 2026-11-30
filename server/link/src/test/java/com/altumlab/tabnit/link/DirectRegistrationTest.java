package com.altumlab.tabnit.link;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.altumlab.tabnit.core.AttributeValue;
import com.altumlab.tabnit.core.AttributeValueQuery;
import com.altumlab.tabnit.core.ValidityPeriod;
import com.altumlab.tabnit.pack.AttributeDefinition;
import com.altumlab.tabnit.pack.EntityTypeDefinition;
import com.altumlab.tabnit.pack.MappedAttribute;
import com.altumlab.tabnit.pack.MappedEntity;
import com.altumlab.tabnit.pack.MappedEntityRef;
import com.altumlab.tabnit.pack.MappingDefinition;
import com.altumlab.tabnit.pack.MappingFileFormat;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.ValueFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * C-20 (link 쪽): 개체를 하나씩 등록한다. 등록 하나는 그 유형의 "직접 등록" 입력 자료의 변경 묶음 하나다
 * (D3 6절 "직접 등록", D6 7절, D2 AD-493).
 *
 * <p>일반 시험이다: 이름과 자료는 모두 지어낸 것이고 시험마다 다른 Pack 식별자를 쓴다. 직접 등록의 입력 자료는 Pack 의
 * 매핑에 없다: 온톨로지에서 만든다 (키 하나와 그 유형의 속성. 상위 유형의 속성도).
 */
class DirectRegistrationTest {

    private static final Instant AT = Instant.parse("2026-03-02T01:00:00Z");

    private static final LocalDate D1 = LocalDate.parse("2026-03-01");

    private static final LocalDate D2 = LocalDate.parse("2026-06-01");

    private final EditionIngest ingest = new EditionIngest(LinkTestDatabase.dataSource());

    private final EditionRecords records = new EditionRecords(LinkTestDatabase.dataSource());

    private final AttributeValueQuery values = new AttributeValueQuery(LinkTestDatabase.dataSource());

    // ── 입력 자료와 매핑 ─────────────────────────────────────────

    @Test
    void 직접_등록의_입력_자료는_유형마다_하나이고_Pack_의_매핑의_이름과_겹칠_수_없는_이름이다() {
        assertThat(DirectRegistration.inputSourceId("Base")).isEqualTo("direct:Base");
        assertThat(DirectRegistration.inputSourceId("지어낸 유형")).isEqualTo("direct:지어낸 유형");
        assertThat(DirectRegistration.isDirect("direct:Base")).isTrue();
        // Pack 의 매핑의 이름은 영어 소문자, 숫자, 붙임표뿐이다 (D6 7절): 쌍점이 든 이름과 겹치지 않는다.
        assertThat(DirectRegistration.isDirect("direct")).isFalse();
        assertThat(DirectRegistration.isDirect("src")).isFalse();
    }

    @Test
    void 매핑은_온톨로지에서_만든다_키_하나와_그_유형과_상위_유형의_속성이다() {
        PackDefinition pack = pack("dr-mapping");

        PackDefinition withSource = DirectRegistration.withSource(pack, "Sub");

        // 있던 매핑은 그대로이고 하나가 더해진다. 받은 정의는 바뀌지 않는다.
        assertThat(pack.mappings()).hasSize(1);
        assertThat(withSource.mappings()).hasSize(2).contains(pack.mappings().get(0));
        MappingDefinition mapping = withSource.mappings()
            .stream()
            .filter(m -> m.inputSourceId().equals("direct:Sub"))
            .findFirst()
            .orElseThrow();
        assertThat(mapping.fileFormat()).isEqualTo(MappingFileFormat.JSON);
        assertThat(mapping.itemKeyColumns()).hasSize(1);
        assertThat(mapping.primaryEntity().entityType()).isEqualTo("Sub");
        assertThat(mapping.relations()).isEmpty();
        // 속성은 그 유형의 것 (extra)과 상위 유형의 것 (count, flag, since, title)이다. 다른 유형의 것 (otherName)은 없다.
        assertThat(mapping.entities()).singleElement()
            .satisfies(entity -> assertThat(entity.attributes()).extracting(MappedAttribute::attributeName)
                .containsExactly("count", "extra", "flag", "since", "title"));
        // 두 번 만들어도 같다. 이미 더해진 정의에 다시 더하지 않는다.
        assertThat(DirectRegistration.withSource(pack, "Sub")).isEqualTo(withSource);
        assertThat(DirectRegistration.withSource(withSource, "Sub").mappings()).hasSize(2);
    }

    // ── 값을 읽는 법 ─────────────────────────────────────────────

    @Test
    void 값은_저장하는_표기로_읽고_속성의_이름의_글자_코드_순으로_담는다() {
        PackDefinition pack = pack("dr-read");
        Map<String, String> given = new LinkedHashMap<>();
        given.put("title", "  지어낸 제목  ");
        given.put("count", "007");
        given.put("since", "2026-02-03");
        given.put("flag", "true");

        DirectRegistration.Registration read = DirectRegistration.read(pack, "Base", "B-1", given);

        assertThat(read.inputSourceId()).isEqualTo("direct:Base");
        assertThat(read.entity().id()).isEqualTo("dr-read|Base|B-1");
        assertThat(read.values()).containsExactly(Map.entry("count", "7"), Map.entry("flag", "true"),
                Map.entry("since", "2026-02-03"), Map.entry("title", "지어낸 제목"));
        // 같은 것을 다른 차례로 줘도 묶음의 내용 (바이트)이 같다.
        Map<String, String> reordered = new TreeMap<>(given);
        assertThat(DirectRegistration.read(pack, "Base", "B-1", reordered).content()).isEqualTo(read.content());
        // 값이 하나도 없는 등록도 읽는다 (개체만 만든다).
        assertThat(DirectRegistration.read(pack, "Base", "B-2", Map.of()).values()).isEmpty();
    }

    @Test
    void 모르는_유형과_속성과_틀린_값과_키는_무엇이_틀렸는지와_함께_거부한다() {
        PackDefinition pack = pack("dr-reject");

        assertRejected(() -> DirectRegistration.read(pack, "없는 유형", "B-1", Map.of()), "UNKNOWN_ENTITY_TYPE", "entityType");
        // 다른 유형의 속성, 없는 속성.
        assertRejected(() -> DirectRegistration.read(pack, "Base", "B-1", Map.of("otherName", "x")), "UNKNOWN_ATTRIBUTE",
                "values.otherName");
        assertRejected(() -> DirectRegistration.read(pack, "Base", "B-1", Map.of("없는 속성", "x")), "UNKNOWN_ATTRIBUTE",
                "values.없는 속성");
        // 형식이 틀린 값: 수가 아닌 것, 날짜가 아닌 것, 참·거짓이 아닌 것, 빈 값.
        for (Map.Entry<String, String> wrong : List.of(Map.entry("count", "열둘"), Map.entry("count", "1.5"),
                Map.entry("since", "2026-02-30"), Map.entry("since", "20260203"), Map.entry("flag", "예"),
                Map.entry("title", ""), Map.entry("title", "   "))) {
            assertRejected(() -> DirectRegistration.read(pack, "Base", "B-1", Map.of(wrong.getKey(), wrong.getValue())),
                    "INVALID_VALUE", "values." + wrong.getKey());
        }
        // 키: 빈 것, 앞뒤에 빈칸이 있는 것, 너무 긴 것, 저장하지 못하는 글자.
        for (String key : List.of("", " ", " B-1", "B-1 ", "가".repeat(201), "B\u0000")) {
            assertRejected(() -> DirectRegistration.read(pack, "Base", key, Map.of()), "INVALID_KEY", "key");
        }
        // 문구에 무엇을 하면 되는지가 있다.
        assertThatThrownBy(() -> DirectRegistration.read(pack, "Base", "B-1", Map.of("count", "열둘")))
            .hasMessageContaining("count")
            .hasMessageContaining("정수");
    }

    // ── 묶음으로 넣는다 ──────────────────────────────────────────

    @Test
    void 등록_하나는_직접_등록_입력_자료의_변경_묶음_하나이고_추가의_변동이_된다() {
        PackDefinition pack = pack("dr-ingest");
        DirectRegistration.Registration first = DirectRegistration.read(pack, "Base", "B-1",
                Map.of("title", "첫째", "count", "3", "since", "2026-01-15", "flag", "false"));
        PackDefinition withSource = DirectRegistration.withSource(pack, "Base");

        IngestResult result = ingest.ingest(withSource, first.inputSourceId(), null, first.content(), D1, AT.plusSeconds(1),
                EditionKind.PARTIAL);

        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(result.editionId()).isEqualTo("dr-ingest|direct:Base|1");
        assertThat(result.mapping().notices()).isEmpty();
        // 앞 판이 없어도 변동이 생긴다 (변경 묶음이다). 주 개체는 등록한 개체다.
        assertThat(records.changeEvents(result.editionId()))
            .extracting(ChangeEvent::itemKey, ChangeEvent::kind, ChangeEvent::primaryEntityId)
            .containsExactly(tuple("B-1", ChangeKind.ADDED, "dr-ingest|Base|B-1"));
        // 값은 읽은 표기로, 적용일부터, 그 묶음을 출처로 들어간다.
        Map<String, String> stored = new TreeMap<>();
        for (AttributeValue value : values.valuesAsOf("dr-ingest|Base|B-1", D1)) {
            stored.put(value.attributeName(), value.value());
            assertThat(value.period()).isEqualTo(new ValidityPeriod(D1, null));
            assertThat(value.provenance().inputSourceId()).isEqualTo("direct:Base");
            assertThat(value.provenance().editionNo()).isEqualTo(1);
        }
        assertThat(stored).isEqualTo(first.values());
        assertThat(values.valuesAsOf("dr-ingest|Base|B-1", D1.minusDays(1))).isEmpty();

        // 같은 날의 다른 개체의 등록: 앞의 등록은 그대로다.
        DirectRegistration.Registration second = DirectRegistration.read(pack, "Base", "B-2", Map.of("title", "둘째"));
        IngestResult next = ingest.ingest(withSource, second.inputSourceId(), null, second.content(), D1, AT.plusSeconds(2),
                EditionKind.PARTIAL);
        assertThat(next.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.changeEvents(next.editionId())).extracting(ChangeEvent::itemKey).containsExactly("B-2");
        assertThat(records.items(next.editionId())).extracting(IngestedItem::itemKey).containsExactly("B-1", "B-2");
        assertThat(values.valuesAsOf("dr-ingest|Base|B-1", D2)).hasSize(4);
    }

    @Test
    void 유형마다_입력_자료가_따로이고_값이_없는_등록은_개체만_만든다() {
        PackDefinition pack = pack("dr-types");
        DirectRegistration.Registration base = DirectRegistration.read(pack, "Base", "X-1", Map.of());
        DirectRegistration.Registration sub = DirectRegistration.read(pack, "Sub", "X-1",
                Map.of("extra", "하위 유형의 값", "title", "상위 유형의 속성"));

        IngestResult one = ingest.ingest(DirectRegistration.withSource(pack, "Base"), base.inputSourceId(), null,
                base.content(), D1, AT.plusSeconds(1), EditionKind.PARTIAL);
        IngestResult two = ingest.ingest(DirectRegistration.withSource(pack, "Sub"), sub.inputSourceId(), null, sub.content(),
                D1, AT.plusSeconds(2), EditionKind.PARTIAL);

        assertThat(one.editionId()).isEqualTo("dr-types|direct:Base|1");
        assertThat(two.editionId()).isEqualTo("dr-types|direct:Sub|1");
        assertThat(records.changeEvents(one.editionId())).extracting(ChangeEvent::primaryEntityId)
            .containsExactly("dr-types|Base|X-1");
        assertThat(values.valuesAsOf("dr-types|Base|X-1", D1)).isEmpty();
        assertThat(values.valuesAsOf("dr-types|Sub|X-1", D1)).extracting(AttributeValue::attributeName)
            .containsExactlyInAnyOrder("extra", "title");
    }

    // ── 도우미 ──────────────────────────────────────────────────

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String code, String field) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DirectRegistration.RejectedException.class, e -> {
            assertThat(e.code()).isEqualTo(code);
            assertThat(e.field()).isEqualTo(field);
            assertThat(e.getMessage()).isNotBlank();
        });
    }

    /** 유형 Base 와 그 하위 유형 Sub, 무관한 유형 Other. Pack 의 매핑은 CSV 하나 (src). */
    private static PackDefinition pack(String packId) {
        MappedEntityRef base = new MappedEntityRef("Base", "code");
        MappingDefinition file = new MappingDefinition("src", MappingFileFormat.CSV, null, null, List.of(), List.of("code"), base,
                List.of(new MappedEntity("Base", "code",
                        List.of(new MappedAttribute("title", "title", null, null, null, null, null, null)))),
                List.of());
        return new PackDefinition(packId, "이름표", 3, AT,
                List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null),
                        new EntityTypeDefinition("Other", "다른 것", List.of(), null),
                        new EntityTypeDefinition("Sub", "하위", List.of("Base"), null)),
                List.of(),
                List.of(new AttributeDefinition("count", "수", "Base", ValueFormat.INTEGER),
                        new AttributeDefinition("extra", "더한 것", "Sub", ValueFormat.STRING),
                        new AttributeDefinition("flag", "표시", "Base", ValueFormat.BOOLEAN),
                        new AttributeDefinition("otherName", "다른 이름", "Other", ValueFormat.STRING),
                        new AttributeDefinition("since", "날짜", "Base", ValueFormat.DATE),
                        new AttributeDefinition("title", "제목", "Base", ValueFormat.STRING)),
                List.of(), List.of(file));
    }
}
