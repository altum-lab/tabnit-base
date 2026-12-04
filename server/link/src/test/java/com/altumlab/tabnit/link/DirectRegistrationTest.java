package com.altumlab.tabnit.link;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.altumlab.tabnit.core.AttributeValue;
import com.altumlab.tabnit.core.AttributeValueQuery;
import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.core.ValidityPeriod;
import com.altumlab.tabnit.pack.AttributeDefinition;
import com.altumlab.tabnit.pack.EntityTypeDefinition;
import com.altumlab.tabnit.pack.MappedAttribute;
import com.altumlab.tabnit.pack.MappedEntity;
import com.altumlab.tabnit.pack.MappedEntityRef;
import com.altumlab.tabnit.pack.MappingDefinition;
import com.altumlab.tabnit.pack.MappingFileFormat;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackImpactDirection;
import com.altumlab.tabnit.pack.RelationTypeDefinition;
import com.altumlab.tabnit.pack.ValueFormat;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * C-20 (link 쪽): 개체를 하나씩 등록한다. 등록 하나는 그 유형의 "직접 등록" 입력 자료의 변경 묶음 하나다
 * (D3 6절 "직접 등록", D6 7절, D2 AD-495).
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
        // 등록의 판은 제 항목만 적는다 (카드 C-35, D2 AD-553): 앞의 등록의 항목을 이어 적지 않는다.
        assertThat(records.items(next.editionId())).extracting(IngestedItem::itemKey).containsExactly("B-2");
        assertThat(values.valuesAsOf("dr-ingest|Base|B-1", D2)).hasSize(4);

        // 같은 키를 다시 넣으면 그 키의 가장 뒤의 항목과 견준다: 사이에 다른 등록이 있어도 변경의 변동이 되고, 앞의 값은
        // 그 날로 끝난다. 다른 개체의 것은 건드리지 않는다.
        DirectRegistration.Registration again = DirectRegistration.read(pack, "Base", "B-1",
                Map.of("title", "첫째 (고침)", "count", "3", "since", "2026-01-15", "flag", "false"));
        IngestResult third = ingest.ingest(withSource, again.inputSourceId(), null, again.content(), D2, AT.plusSeconds(3),
                EditionKind.PARTIAL);
        assertThat(third.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.changeEvents(third.editionId())).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-1", ChangeKind.CHANGED));
        assertThat(records.items(third.editionId())).extracting(IngestedItem::itemKey).containsExactly("B-1");
        assertThat(titles("dr-ingest|Base|B-1", D2)).containsExactly("첫째 (고침) ← direct:Base");
        assertThat(titles("dr-ingest|Base|B-1", D2.minusDays(1))).containsExactly("첫째 ← direct:Base");
        assertThat(values.valuesAsOf("dr-ingest|Base|B-1", D2)).hasSize(4);
        assertThat(titles("dr-ingest|Base|B-2", D2)).containsExactly("둘째 ← direct:Base");
        // 같은 내용을 한 번 더 넣으면 바뀌는 것이 없다: 판을 만들지 않는다.
        IngestResult same = ingest.ingest(withSource, again.inputSourceId(), null, again.content(), D2, AT.plusSeconds(4),
                EditionKind.PARTIAL);
        assertThat(same.outcome()).isEqualTo(IngestOutcome.UNCHANGED);
        // 가장 뒤의 항목과 견준다 (가장 앞의 것이 아니다): 다른 키의 판을 사이에 두고 B-1 을 고친 내용 그대로 다시 넣으면
        // 바뀌는 것이 없다. 처음 등록한 내용과 견줬다면 변경이 된다.
        DirectRegistration.Registration third3 = DirectRegistration.read(pack, "Base", "B-3", Map.of("title", "셋째"));
        assertThat(ingest.ingest(withSource, third3.inputSourceId(), null, third3.content(), D2, AT.plusSeconds(4),
                EditionKind.PARTIAL).outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(ingest.ingest(withSource, again.inputSourceId(), null, again.content(), D2, AT.plusSeconds(4),
                EditionKind.PARTIAL).outcome()).isEqualTo(IngestOutcome.UNCHANGED);
        // 처음의 내용으로 되돌려 넣으면 변경이다 (가장 뒤의 항목은 고친 것이다).
        IngestResult back = ingest.ingest(withSource, first.inputSourceId(), null, first.content(), D2.plusDays(1),
                AT.plusSeconds(4), EditionKind.PARTIAL);
        assertThat(back.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.changeEvents(back.editionId())).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-1", ChangeKind.CHANGED));
        assertThat(titles("dr-ingest|Base|B-1", D2.plusDays(1))).containsExactly("첫째 ← direct:Base");
        // B-2 를 같은 내용으로 다시 넣어도 그렇다 (바로 앞 판은 B-1 의 것이다).
        IngestResult sameSecond = ingest.ingest(withSource, second.inputSourceId(), null, second.content(), D2.plusDays(1),
                AT.plusSeconds(5), EditionKind.PARTIAL);
        assertThat(sameSecond.outcome()).isEqualTo(IngestOutcome.UNCHANGED);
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

    // 카드 C-35: 앞 판의 항목을 모두 이어 적던 때 (D2 AD-553 의 앞)의 판이 남아 있어도 같은 답이다.
    @Test
    void 이어_적던_때의_판이_섞여_있어도_그_키의_가장_뒤의_항목과_견준다() {
        PackDefinition pack = pack("dr-legacy");
        PackDefinition withSource = DirectRegistration.withSource(pack, "Base");
        DirectRegistration.Registration first = DirectRegistration.read(pack, "Base", "B-1", Map.of("title", "첫째"));
        DirectRegistration.Registration second = DirectRegistration.read(pack, "Base", "B-2", Map.of("title", "둘째"));
        IngestResult one = ingest.ingest(withSource, first.inputSourceId(), null, first.content(), D1, AT.plusSeconds(1),
                EditionKind.PARTIAL);
        IngestResult two = ingest.ingest(withSource, second.inputSourceId(), null, second.content(), D1, AT.plusSeconds(2),
                EditionKind.PARTIAL);
        // 옛 판의 모양을 만든다: 둘째 판에 첫째 판의 항목과 그것이 만든 것을 그대로 옮겨 적는다 (그때의 계획이 하던 일이다).
        org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(
                LinkTestDatabase.dataSource());
        jdbc.update("""
                insert into edition_item (edition_id, item_key, row_no, content_hash, primary_entity_id)
                select ?, item_key, row_no, content_hash, primary_entity_id from edition_item where edition_id = ?
                """, two.editionId(), one.editionId());
        jdbc.update("""
                insert into edition_item_output (edition_id, item_key, kind, object_id, object_hash, subject, fact_hash,
                                                 valid_from, valid_to, value)
                select ?, item_key, kind, object_id, object_hash, subject, fact_hash, valid_from, valid_to, value
                  from edition_item_output where edition_id = ?
                """, two.editionId(), one.editionId());
        assertThat(records.items(two.editionId())).extracting(IngestedItem::itemKey).containsExactly("B-1", "B-2");

        // 첫 개체의 값을 고쳐 넣는다: 옛 판 (둘째)에 이어 적힌 그 항목이 앞의 상태다. 새 판은 제 항목만 적는다.
        DirectRegistration.Registration again = DirectRegistration.read(pack, "Base", "B-1", Map.of("title", "첫째 (고침)"));
        IngestResult three = ingest.ingest(withSource, again.inputSourceId(), null, again.content(), D2, AT.plusSeconds(3),
                EditionKind.PARTIAL);
        assertThat(three.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.changeEvents(three.editionId())).extracting(ChangeEvent::itemKey, ChangeEvent::kind)
            .containsExactly(tuple("B-1", ChangeKind.CHANGED));
        assertThat(records.items(three.editionId())).extracting(IngestedItem::itemKey).containsExactly("B-1");
        assertThat(titles("dr-legacy|Base|B-1", D2)).containsExactly("첫째 (고침) ← direct:Base");
        assertThat(titles("dr-legacy|Base|B-1", D2.minusDays(1))).containsExactly("첫째 ← direct:Base");
        // 둘째 개체는 그대로이고, 같은 내용으로 다시 넣으면 바뀌는 것이 없다.
        assertThat(titles("dr-legacy|Base|B-2", D2)).containsExactly("둘째 ← direct:Base");
        assertThat(ingest.ingest(withSource, second.inputSourceId(), null, second.content(), D2, AT.plusSeconds(4),
                EditionKind.PARTIAL).outcome()).isEqualTo(IngestOutcome.UNCHANGED);
    }

    // ── 키와 값을 읽개와 같은 규칙으로 본다 ────────────────────────

    @Test
    void 읽개가_다듬거나_바꿔_읽을_키와_값은_받지_않는다_확인한_개체와_다른_개체에_들어가지_않는다() {
        PackDefinition pack = pack("dr-normalize");
        // 줄 바꿈 없는 빈칸 (U+00A0), 전각 빈칸, 탭: 읽개는 앞뒤의 이런 빈칸을 뗀다. 뗀 키는 다른 개체다.
        for (String key : List.of("B-1 ", " B-1", "B-1　", "\tB-1", "B-1\n", "A\rB", "A\r\nB", "B\ud800",
                "\udc00B")) {
            assertRejected(() -> DirectRegistration.read(pack, "Base", key, Map.of()), "INVALID_KEY", "key");
        }
        // 키를 값보다 먼저 본다: 키에 캐리지 리턴이 들고 속성도 틀렸으면 키를 알린다.
        assertRejected(() -> DirectRegistration.read(pack, "Base", "A\rB", Map.of("nope", "x")), "INVALID_KEY", "key");
        // 값도 속성의 이름의 차례로 본다: 캐리지 리턴이 든 값이 그 뒤의 없는 속성보다 먼저 알려진다.
        java.util.LinkedHashMap<String, String> mixed = new java.util.LinkedHashMap<>();
        mixed.put("zzz", "x");
        mixed.put("title", "첫 줄\r둘째 줄");
        assertRejected(() -> DirectRegistration.read(pack, "Base", "B-1", mixed), "INVALID_VALUE", "values.title");
        // 키의 가운데 줄바꿈 (LF)과 탭은 읽개가 그대로 읽는다: 받는다.
        assertThat(DirectRegistration.read(pack, "Base", "A\nB\tC", Map.of()).entity().entityKey()).isEqualTo("A\nB\tC");
        // 값: 빈칸만 든 값 (줄 바꿈 없는 빈칸 포함)은 값이 없는 것이다. 짝이 맞지 않는 글자 조각과 줄바꿈이 바뀌는 값도.
        for (String value : List.of(" ", "  　 ", "가\ud800", "첫 줄\r둘째 줄")) {
            assertRejected(() -> DirectRegistration.read(pack, "Base", "B-1", Map.of("title", value)), "INVALID_VALUE",
                    "values.title");
        }
        // 앞뒤의 빈칸은 읽개와 같이 뗀다. 가운데의 빈칸과 특수한 글자는 그대로다.
        DirectRegistration.Registration read = DirectRegistration.read(pack, "Base", "B 1|2\\3\"4",
                Map.of("title", "  가 \"나\" \\ 다|라\n마  "));
        assertThat(read.entity().entityKey()).isEqualTo("B 1|2\\3\"4");
        assertThat(read.values()).containsExactly(Map.entry("title", "가 \"나\" \\ 다|라\n마"));
    }

    @Test
    void 값은_글자와_정수와_참_거짓으로_받고_소수점이_있는_수는_글자로만_받는다() {
        PackDefinition pack = wide("dr-types-of-values");
        Map<String, Object> given = new LinkedHashMap<>();
        given.put("count", 12);
        given.put("big", new java.math.BigInteger("123456789012345678901234567890"));
        given.put("flag", Boolean.TRUE);
        given.put("ratio", "0.12345678901234567891");

        DirectRegistration.Registration read = DirectRegistration.read(pack, "Leaf", "L-1", given);

        // 긴 소수도 글자로 받으면 보낸 그대로다.
        assertThat(read.values()).containsExactly(Map.entry("big", "123456789012345678901234567890"), Map.entry("count", "12"),
                Map.entry("flag", "true"), Map.entry("ratio", "0.12345678901234567891"));
        // 소수점이 있는 수 (부동소수로 읽힌 것)는 정밀도를 잃었을 수 있다: 받지 않는다. 목록과 객체, null 도.
        for (Object wrong : new Object[] { 0.5d, 12.0d, 1.0e10f, new java.math.BigDecimal("0.5"), List.of(1), Map.of("a", 1) }) {
            assertRejected(() -> DirectRegistration.read(pack, "Leaf", "L-1", Map.of("ratio", wrong)), "INVALID_VALUE",
                    "values.ratio");
        }
        Map<String, Object> withNull = new LinkedHashMap<>();
        withNull.put("ratio", null);
        assertRejected(() -> DirectRegistration.read(pack, "Leaf", "L-1", withNull), "INVALID_VALUE", "values.ratio");
        assertThatThrownBy(() -> DirectRegistration.read(pack, "Leaf", "L-1", Map.of("ratio", 0.5d)))
            .hasMessageContaining("글자");
    }

    // ── 어떤 Pack 에서도 ─────────────────────────────────────────

    @Test
    void 상위_유형이_여러_단계이거나_여럿이어도_그_속성을_모두_받고_속성이_없는_유형도_등록한다() {
        PackDefinition pack = wide("dr-wide");

        // Leaf 의 상위는 Mid 와 Side, Mid 의 상위는 Root 다: 넷의 속성을 모두 받는다.
        MappingDefinition leaf = DirectRegistration.withSource(pack, "Leaf")
            .mappings()
            .stream()
            .filter(m -> m.inputSourceId().equals("direct:Leaf"))
            .findFirst()
            .orElseThrow();
        assertThat(leaf.entities().get(0).attributes()).extracting(MappedAttribute::attributeName)
            .containsExactly("big", "count", "flag", "leafName", "ratio", "rootName", "sideName");
        // 속성이 하나도 없는 유형: 개체만 등록한다. 값을 주면 그런 속성이 없다고 알린다.
        DirectRegistration.Registration bare = DirectRegistration.read(pack, "Bare", "N-1", Map.of());
        IngestResult result = ingest.ingest(DirectRegistration.withSource(pack, "Bare"), bare.inputSourceId(), null,
                bare.content(), D1, AT.plusSeconds(1), EditionKind.PARTIAL);
        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(records.changeEvents(result.editionId())).extracting(ChangeEvent::primaryEntityId)
            .containsExactly("dr-wide|Bare|N-1");
        assertRejected(() -> DirectRegistration.read(pack, "Bare", "N-1", Map.of("rootName", "x")), "UNKNOWN_ATTRIBUTE",
                "values.rootName");
    }

    @Test
    void 이름에_쌍점과_따옴표와_역빗금과_빈칸이_든_유형과_속성과_키도_넣은_그대로_저장된다() {
        PackDefinition pack = wide("dr-odd");
        String attribute = "속성: \"a\" \\ b";
        String key = "키: \"k\" \\ 1";
        String value = "값: \"v\" \\ {\"k\":1} , [null]";

        DirectRegistration.Registration read = DirectRegistration.read(pack, ODD_TYPE, key, Map.of(attribute, value));
        IngestResult result = ingest.ingest(DirectRegistration.withSource(pack, ODD_TYPE), read.inputSourceId(), null,
                read.content(), D1, AT.plusSeconds(1), EditionKind.PARTIAL);

        assertThat(read.inputSourceId()).isEqualTo("direct:" + ODD_TYPE);
        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(result.mapping().notices()).isEmpty();
        assertThat(records.changeEvents(result.editionId())).extracting(ChangeEvent::primaryEntityId)
            .containsExactly(read.entity().id());
        assertThat(values.valuesAsOf(read.entity().id(), D1)).extracting(AttributeValue::attributeName, AttributeValue::value)
            .containsExactly(tuple(attribute, value));
    }

    // ── 받을 수 있는가: 새 개체, 제약 ─────────────────────────────

    @Test
    void 이미_있는_개체와_제약을_어기는_개체는_받지_않고_제약을_지키는_새_개체만_받는다() {
        String packId = "dr-prepare";
        PackDefinition pack = constrained(packId);
        EntityQuery entities = new EntityQuery(LinkTestDatabase.dataSource());

        // 수는 1 이상이어야 하고 제목이 있어야 한다: 어긴 것을 모두 알린다 (pack 의 검사가 준 차례).
        assertThatThrownBy(() -> DirectRegistration.prepare(pack, "Base", "B-1", Map.of("count", "0"), entities))
            .isInstanceOfSatisfying(DirectRegistration.ConstraintsViolatedException.class, e -> {
                assertThat(e.code()).isEqualTo("CONSTRAINT_VIOLATION");
                assertThat(e.violations()).extracting(v -> v.pathName()).containsExactlyInAnyOrder("count", "title");
                assertThat(e.field()).isEqualTo("values." + e.violations().get(0).pathName());
                assertThat(e.getMessage()).contains("2건");
            });
        // 관계가 하나 이상 있어야 하는 유형: 등록은 관계를 넣지 못하므로 어긴다. 속성에 건 것이 아니라고 알린다.
        assertThatThrownBy(() -> DirectRegistration.prepare(pack, "Linked", "K-1", Map.of("linkedName", "이름"), entities))
            .isInstanceOfSatisfying(DirectRegistration.ConstraintsViolatedException.class, e -> {
                assertThat(e.field()).isEqualTo("values");
                assertThat(e.violations()).hasSize(1);
            });
        // 값을 하나도 주지 않은 등록도 제약에 건다: 등록하려는 개체는 있게 될 개체다. 있어야 하는 속성과 관계의 제약을
        // 값 없이 지나치지 못한다.
        assertThatThrownBy(() -> DirectRegistration.prepare(pack, "Base", "B-0", Map.of(), entities))
            .isInstanceOfSatisfying(DirectRegistration.ConstraintsViolatedException.class, e -> {
                assertThat(e.violations()).extracting(v -> v.pathName()).containsExactly("title");
                assertThat(e.field()).isEqualTo("values.title");
            });
        assertThatThrownBy(() -> DirectRegistration.prepare(pack, "Linked", "K-2", Map.of(), entities))
            .isInstanceOf(DirectRegistration.ConstraintsViolatedException.class);
        // 제약을 지키는 새 개체는 받는다. 넣고 나면 같은 개체는 받지 않는다 (값이 달라도).
        DirectRegistration.Registration ok = DirectRegistration.prepare(pack, "Base", "B-1", Map.of("count", "1", "title", "제목"),
                entities);
        IngestResult result = ingest.ingest(DirectRegistration.withSource(pack, "Base"), ok.inputSourceId(), null,
                ok.content(), D1, AT.plusSeconds(1), EditionKind.PARTIAL);
        assertThat(result.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertRejected(() -> DirectRegistration.prepare(pack, "Base", "B-1", Map.of("count", "5", "title", "다른 제목"), entities),
                "ENTITY_EXISTS", "key");
        // 이미 있는지는 읽을 수 있는 등록에만 묻는다: 틀린 값이 먼저다.
        assertRejected(() -> DirectRegistration.prepare(pack, "Base", "B-1", Map.of("count", "열"), entities), "INVALID_VALUE",
                "values.count");
        // 제약이 없는 Pack 은 무엇이든 받는다.
        assertThat(DirectRegistration.prepare(pack("dr-prepare-free"), "Base", "B-1", Map.of("count", "0"), entities).values())
            .containsExactly(Map.entry("count", "0"));
    }

    // ── 도우미 ──────────────────────────────────────────────────

    /** 이름에 쌍점, 따옴표, 역빗금, 빈칸이 든 유형. */
    private static final String ODD_TYPE = "유형: \"따옴표\" \\ 빈칸";

    // ── 파일의 판과 겹칠 때 (카드 C-28, D3 6절 "직접 등록", D2 AD-468, AD-534) ─────────────────

    @Test
    void 직접_등록한_값과_같은_값을_가져온_판은_조용히_두고_다른_값을_가져오면_그_값만_넣지_않고_알린다() {
        PackDefinition pack = pack("dr-kept");
        DirectRegistration.Registration registered = DirectRegistration.read(pack, "Base", "B-1",
                Map.of("title", "첫째", "count", "3"));
        ingest.ingest(DirectRegistration.withSource(pack, "Base"), registered.inputSourceId(), null, registered.content(), D1,
                AT.plusSeconds(1), EditionKind.PARTIAL);

        // 파일의 판이 같은 값을 가져왔다: 넣지 않고, 알리지도 않는다. 저장된 값은 직접 등록한 것 그대로다.
        IngestResult same = ingest.ingest(pack, "src", "판 1.csv", "code,title\nB-1,첫째\nB-2,둘째\n".getBytes(StandardCharsets.UTF_8),
                D2, AT.plusSeconds(10));
        assertThat(same.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(same.mapping().notices()).isEmpty();
        assertThat(titles("dr-kept|Base|B-1", D2)).containsExactly("첫째 ← direct:Base");
        assertThat(titles("dr-kept|Base|B-2", D2)).containsExactly("둘째 ← src");

        // 다음 판이 다른 값을 가져왔다: 그 값만 넣지 않고 전용 코드로 알린다. 그 판의 다른 행은 들어간다.
        LocalDate d3 = D2.plusMonths(1);
        IngestResult other = ingest.ingest(pack, "src", "판 2.csv",
                "code,title\nB-1,고친 이름\nB-2,둘째 고침\n".getBytes(StandardCharsets.UTF_8), d3, AT.plusSeconds(20));
        assertThat(other.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(other.mapping().notices()).extracting(IngestNotice::kind, IngestNotice::rowNo, IngestNotice::code)
            .containsExactly(tuple("ATTRIBUTE_CONFLICT", 2, "DIRECTLY_REGISTERED_VALUE"));
        assertThat(other.mapping().notices().get(0).detail()).contains("고친 이름").contains("첫째").contains("direct:Base");
        assertThat(titles("dr-kept|Base|B-1", d3)).containsExactly("첫째 ← direct:Base");
        assertThat(titles("dr-kept|Base|B-2", d3)).containsExactly("둘째 고침 ← src");
        // 등록할 때 적은 다른 속성도 그대로다.
        assertThat(values.valuesAsOf("dr-kept|Base|B-1", d3)).extracting(AttributeValue::attributeName)
            .containsExactlyInAnyOrder("count", "title");

        // 같은 판을 다시 돌려도 (다음 판이 여전히 다른 값) 같은 알림이다: 조용히 덮는 날은 오지 않는다.
        IngestResult again = ingest.ingest(pack, "src", "판 3.csv",
                "code,title\nB-1,고친 이름\nB-2,둘째 또 고침\n".getBytes(StandardCharsets.UTF_8), d3.plusMonths(1), AT.plusSeconds(30));
        assertThat(again.mapping().notices()).extracting(IngestNotice::code).containsExactly("DIRECTLY_REGISTERED_VALUE");
        assertThat(titles("dr-kept|Base|B-1", d3.plusMonths(1))).containsExactly("첫째 ← direct:Base");
    }

    @Test
    void 시작일을_적는_매핑에서도_같은_값은_판마다_조용히_두고_기간을_고쳐_넣었다고_알리지_않는다() {
        PackDefinition base = pack("dr-kept-period");
        // 파일의 매핑이 값의 시작일의 열을 읽는다.
        MappingDefinition dated = new MappingDefinition("src", MappingFileFormat.CSV, null, null, List.of(), List.of("code"),
                new MappedEntityRef("Base", "code"),
                List.of(new MappedEntity("Base", "code",
                        List.of(new MappedAttribute("title", "title", "from", null, null, null, null, null)))),
                List.of());
        PackDefinition pack = new PackDefinition(base.packId(), base.label(), base.defaultMaxDepth(), base.loadedAt(),
                base.entityTypes(), base.relationTypes(), base.attributes(), List.of(), List.of(dated));
        DirectRegistration.Registration registered = DirectRegistration.read(pack, "Base", "B-1", Map.of("title", "첫째"));
        ingest.ingest(DirectRegistration.withSource(pack, "Base"), registered.inputSourceId(), null, registered.content(), D1,
                AT.plusSeconds(1), EditionKind.PARTIAL);

        // 첫 판과 둘째 판: 같은 값이고 적힌 시작일이 적용일보다 앞이다. 넣지 않는 값이므로 아무 알림도 없다.
        IngestResult first = ingest.ingest(pack, "src", "판 1.csv",
                "code,title,from\nB-1,첫째,2026-01-01\nB-2,둘째,2026-01-01\n".getBytes(StandardCharsets.UTF_8), D2,
                AT.plusSeconds(10));
        assertThat(first.mapping().notices()).isEmpty();
        IngestResult second = ingest.ingest(pack, "src", "판 2.csv",
                "code,title,from\nB-1,첫째,2026-01-01\nB-2,둘째 고침,2026-07-01\n".getBytes(StandardCharsets.UTF_8),
                D2.plusMonths(1), AT.plusSeconds(20));
        assertThat(second.outcome()).isEqualTo(IngestOutcome.ACCEPTED);
        assertThat(second.mapping().notices()).isEmpty();
        // 다른 값이면 전용 코드의 알림 하나뿐이다: 넣지 않은 값에 "적용일부터 넣었다"고 하지 않는다.
        IngestResult third = ingest.ingest(pack, "src", "판 3.csv",
                "code,title,from\nB-1,고친 이름,2026-01-01\nB-2,둘째 또 고침,2026-08-01\n".getBytes(StandardCharsets.UTF_8),
                D2.plusMonths(2), AT.plusSeconds(30));
        assertThat(third.mapping().notices()).extracting(IngestNotice::kind, IngestNotice::rowNo, IngestNotice::code)
            .containsExactly(tuple("ATTRIBUTE_CONFLICT", 2, "DIRECTLY_REGISTERED_VALUE"));
        assertThat(titles("dr-kept-period|Base|B-1", D2.plusMonths(2))).containsExactly("첫째 ← direct:Base");
    }

    private List<String> titles(String entityId, LocalDate asOf) {
        return values.valuesAsOf(entityId, asOf).stream().filter(value -> value.attributeName().equals("title"))
            .map(value -> value.value() + " ← " + value.provenance().inputSourceId()).toList();
    }

    /**
     * 상위 유형이 여러 단계이고 여럿인 유형 (Leaf → Mid → Root, Leaf → Side), 속성이 없는 유형 (Bare), 이름에 특수한 글자가
     * 든 유형과 속성.
     */
    private static PackDefinition wide(String packId) {
        return new PackDefinition(packId, "이름표", 3, AT,
                List.of(new EntityTypeDefinition("Bare", "속성이 없다", List.of(), null),
                        new EntityTypeDefinition("Leaf", "잎", List.of("Mid", "Side"), null),
                        new EntityTypeDefinition("Mid", "가운데", List.of("Root"), null),
                        new EntityTypeDefinition("Root", "뿌리", List.of(), null),
                        new EntityTypeDefinition("Side", "곁", List.of(), null),
                        new EntityTypeDefinition(ODD_TYPE, "특수한 글자", List.of(), null)),
                List.of(),
                List.of(new AttributeDefinition("big", "큰 수", "Mid", ValueFormat.INTEGER),
                        new AttributeDefinition("count", "수", "Root", ValueFormat.INTEGER),
                        new AttributeDefinition("flag", "표시", "Side", ValueFormat.BOOLEAN),
                        new AttributeDefinition("leafName", "잎의 이름", "Leaf", ValueFormat.STRING),
                        new AttributeDefinition("ratio", "비율", "Mid", ValueFormat.DECIMAL),
                        new AttributeDefinition("rootName", "뿌리의 이름", "Root", ValueFormat.STRING),
                        new AttributeDefinition("sideName", "곁의 이름", "Side", ValueFormat.STRING),
                        new AttributeDefinition("속성: \"a\" \\ b", "특수한 글자", ODD_TYPE, ValueFormat.STRING)),
                List.of(), List.of());
    }

    /** 제약이 있는 Pack: Base 는 제목이 있어야 하고 수가 1 이상이어야 한다. Linked 는 owns 관계가 하나 이상 있어야 한다. */
    private static PackDefinition constrained(String packId) {
        String constraints = """
                @prefix sh:  <http://www.w3.org/ns/shacl#> .
                @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
                @prefix ex:  <urn:tabnit:pack:%s:> .
                ex:BaseShape a sh:NodeShape ; sh:targetClass ex:Base ;
                    sh:property [ sh:path ex:title ; sh:minCount 1 ] ;
                    sh:property [ sh:path ex:count ; sh:datatype xsd:integer ; sh:minInclusive 1 ] .
                ex:LinkedShape a sh:NodeShape ; sh:targetClass ex:Linked ;
                    sh:property [ sh:path ex:owns ; sh:minCount 1 ] .
                """.formatted(packId);
        return new PackDefinition(packId, "이름표", 3, AT,
                List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null),
                        new EntityTypeDefinition("Linked", "이어진 것", List.of(), null)),
                List.of(new RelationTypeDefinition("owns", "가진다", "Linked", "Base", PackImpactDirection.SOURCE_TO_TARGET)),
                List.of(new AttributeDefinition("count", "수", "Base", ValueFormat.INTEGER),
                        new AttributeDefinition("linkedName", "이어진 것의 이름", "Linked", ValueFormat.STRING),
                        new AttributeDefinition("title", "제목", "Base", ValueFormat.STRING)),
                List.of(), List.of(), List.of(), constraints);
    }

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
