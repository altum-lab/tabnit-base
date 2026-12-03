package com.altumlab.tabnit.pack;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * C-22 가운데 pack 의 일: 행 하나가 만드는 개체와 그 값에 Pack 의 제약을 걸어 점수를 낸다 (D6 6절 "행의 점수", D2 AD-496).
 *
 * <p>점수 = 제약을 지킨 속성의 수 ÷ 제약이 걸린 속성의 수. 저장소를 쓰지 않는다. 지어낸 이름의 작은 Pack 을 쓴다.
 */
class RowQualityTest {

    private static final String PREFIXES = """
            @prefix sh:  <http://www.w3.org/ns/shacl#> .
            @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
            @prefix ex:  <urn:tabnit:pack:rq:> .
            """;

    /** Base: 제목이 있어야 하고, 수는 1 이상, 등급은 정해진 값. Sub: 덤은 10 까지. Other 에는 제약이 없다. */
    private static final String BASIC = """
            ex:BaseShape a sh:NodeShape ;
                sh:targetClass ex:Base ;
                sh:property [ sh:path ex:title ; sh:minCount 1 ; sh:maxLength 5 ] ;
                sh:property [ sh:path ex:count ; sh:minInclusive 1 ] ;
                sh:property [ sh:path ex:count ; sh:maxInclusive 100 ] ;
                sh:property [ sh:path ex:grade ; sh:in ( "A" "B" ) ] ;
                sh:property [ sh:path ex:links ; sh:minCount 1 ] .
            ex:SubShape a sh:NodeShape ;
                sh:targetClass ex:Sub ;
                sh:property [ sh:path ex:extra ; sh:maxInclusive 10 ] .
            """;

    @Test
    void 제약이_없거나_행이_없으면_점수는_1_이고_걸린_속성이_없다() {
        assertThat(RowQuality.score(pack(""), List.of())).isEmpty();
        assertThat(RowQuality.score(pack(PREFIXES + BASIC), List.of())).isEmpty();
        // 제약이 없는 Pack, 제약이 없는 유형, 개체를 만들지 않는 행.
        assertThat(RowQuality.score(pack(""), List.of(row(entity("Base", Set.of("title"), Map.of())))))
            .containsExactly(new RowQuality.Score(new BigDecimal("1.00"), 0, List.of()));
        assertThat(RowQuality.score(pack(PREFIXES + BASIC),
                List.of(row(entity("Other", Set.of("otherName"), Map.of("otherName", "이름"))), row())))
            .containsExactly(new RowQuality.Score(new BigDecimal("1.00"), 0, List.of()),
                    new RowQuality.Score(new BigDecimal("1.00"), 0, List.of()));
    }

    @Test
    void 점수는_제약을_지킨_속성의_수를_제약이_걸린_속성의_수로_나눈_것이다() {
        Set<String> all = Set.of("title", "count", "grade");
        List<RowQuality.Score> scores = RowQuality.score(pack(PREFIXES + BASIC), List.of(
                // 모두 지켰다.
                row(entity("Base", all, Map.of("title", "제목", "count", "3", "grade", "A"))),
                // 수가 범위 밖이다: 셋 가운데 둘.
                row(entity("Base", all, Map.of("title", "제목", "count", "0", "grade", "B"))),
                // 제목이 없고 (있어야 한다) 등급이 정해진 값이 아니다: 셋 가운데 하나.
                row(entity("Base", all, Map.of("count", "100", "grade", "C"))),
                // 셋 다 어겼다. 제목은 제약 하나 (길이)를, 수는 다른 제약 (위의 끝)을 어겼다.
                row(entity("Base", all, Map.of("title", "아주 긴 제목이다", "count", "101", "grade", "가")))));

        assertThat(scores).containsExactly(new RowQuality.Score(new BigDecimal("1.00"), 3, List.of()),
                new RowQuality.Score(new BigDecimal("0.67"), 3, List.of("count")),
                new RowQuality.Score(new BigDecimal("0.33"), 3, List.of("grade", "title")),
                new RowQuality.Score(new BigDecimal("0.00"), 3, List.of("count", "grade", "title")));
    }

    @Test
    void 한_속성이_제약_둘을_함께_어겨도_한_번만_세고_관계의_제약은_세지_않는다() {
        // count 에는 제약이 둘 (아래 끝, 위의 끝) 걸려 있지만 걸린 속성은 하나다. 값이 숫자가 아니면 둘 다 어긴다.
        // links (관계)의 "하나 이상"은 행의 점수에 들지 않는다: 관계가 없어도 감점이 없다.
        List<RowQuality.Score> scores = RowQuality.score(pack(PREFIXES + BASIC),
                List.of(row(entity("Base", Set.of("count"), Map.of("count", "많음")))));

        assertThat(scores).containsExactly(new RowQuality.Score(new BigDecimal("0.00"), 1, List.of("count")));
    }

    @Test
    void 행이_적지_않는_속성은_세지_않는다() {
        // 이 입력 자료는 수만 적는다 (제목은 다른 입력 자료가 적는다): 제목이 없다고 감점하지 않는다.
        assertThat(RowQuality.score(pack(PREFIXES + BASIC), List.of(row(entity("Base", Set.of("count"), Map.of("count", "5"))),
                row(entity("Base", Set.of("count", "title"), Map.of("count", "5"))))))
            .containsExactly(new RowQuality.Score(new BigDecimal("1.00"), 1, List.of()),
                    new RowQuality.Score(new BigDecimal("0.50"), 2, List.of("title")));
    }

    @Test
    void 상위_유형의_제약도_걸리고_개체가_여럿인_행은_모두_합쳐_센다() {
        Set<String> sub = Set.of("title", "count", "extra");
        List<RowQuality.Score> scores = RowQuality.score(pack(PREFIXES + BASIC), List.of(
                // Sub 는 Base 의 제약 (제목, 수)과 자기 제약 (덤)이 걸린다: 덤이 범위 밖이다.
                row(entity("Sub", sub, Map.of("title", "제목", "count", "2", "extra", "11"))),
                // 개체 둘: Base 는 제목이 없고, Sub 는 모두 지켰다. 걸린 속성은 2 + 3, 어긴 것은 1.
                row(entity("Base", Set.of("title", "count"), Map.of("count", "2")),
                        entity("Sub", sub, Map.of("title", "제목", "count", "2", "extra", "1"))),
                // 같은 속성을 두 개체가 어겼다: 둘로 센다. 어긴 속성의 이름은 한 번만 적는다.
                row(entity("Base", Set.of("title"), Map.of()), entity("Sub", Set.of("title"), Map.of()))));

        assertThat(scores).containsExactly(new RowQuality.Score(new BigDecimal("0.67"), 3, List.of("extra")),
                new RowQuality.Score(new BigDecimal("0.80"), 5, List.of("title")),
                new RowQuality.Score(new BigDecimal("0.00"), 2, List.of("title")));
    }

    @Test
    void 유형을_겨냥하지_않은_제약과_경고와_꺼_둔_제약과_경로가_식인_제약은_세지_않는다() {
        String constraints = PREFIXES + """
                # 속성을 가진 것을 겨냥한다: 세지 않는다.
                ex:ByProperty a sh:NodeShape ;
                    sh:targetSubjectsOf ex:title ;
                    sh:property [ sh:path ex:title ; sh:maxLength 1 ] .
                ex:BaseShape a sh:NodeShape ;
                    sh:targetClass ex:Base ;
                    # 경고다: 세지 않는다.
                    sh:property [ sh:path ex:count ; sh:minInclusive 1 ; sh:severity sh:Warning ] ;
                    # 꺼 두었다: 세지 않는다.
                    sh:property [ sh:path ex:grade ; sh:in ( "A" ) ; sh:deactivated true ] ;
                    sh:property [ sh:path ex:grade ; sh:in ( "Z" ) ; sh:deactivated "1"^^xsd:boolean ] ;
                    # 경로가 식이다: 세지 않는다.
                    sh:property [ sh:path [ sh:inversePath ex:links ] ; sh:minCount 1 ] ;
                    # 이것만 센다.
                    sh:property [ sh:path ex:title ; sh:minCount 1 ] .
                """;

        assertThat(RowQuality.constrainedAttributes(pack(constraints)))
            .containsExactly(Map.entry("Base", Set.of("title")), Map.entry("Sub", Set.of("title")));
        // 제목이 길어 ByProperty 를 어기지만, 그 속성은 Base 를 겨냥한 제약으로도 걸려 있어 어긴 것으로 센다.
        // 수와 등급은 걸린 속성이 아니다.
        assertThat(RowQuality.score(pack(constraints),
                List.of(row(entity("Base", Set.of("title", "count", "grade"), Map.of("title", "긴 제목", "count", "0", "grade", "B"))))))
            .containsExactly(new RowQuality.Score(new BigDecimal("0.00"), 1, List.of("title")));
    }

    @Test
    void 행이_아주_많아도_행마다_따로_매기고_두_번_매겨도_같다() {
        List<List<RowQuality.Entity>> rows = new java.util.ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            // 세 행에 하나는 수가 0 이다.
            rows.add(row(entity("Base", Set.of("title", "count"), Map.of("title", "제목", "count", String.valueOf(i % 3)))));
        }
        List<RowQuality.Score> scores = RowQuality.score(pack(PREFIXES + BASIC), rows);

        assertThat(scores).hasSize(2000);
        for (int i = 0; i < 2000; i++) {
            assertThat(scores.get(i).score()).isEqualByComparingTo(i % 3 == 0 ? "0.50" : "1.00");
        }
        assertThat(RowQuality.score(pack(PREFIXES + BASIC), rows)).isEqualTo(scores);
    }

    @Test
    void 반올림은_소수_둘째_자리까지_반은_올린다() {
        // 여덟 가운데 일곱: 0.875 → 0.88. 여덟 가운데 하나: 0.125 → 0.13.
        StringBuilder shape = new StringBuilder("ex:WideShape a sh:NodeShape ; sh:targetClass ex:Wide");
        List<AttributeDefinition> attributes = new java.util.ArrayList<>();
        java.util.TreeSet<String> names = new java.util.TreeSet<>();
        for (int i = 1; i <= 8; i++) {
            shape.append(" ;\n sh:property [ sh:path ex:w").append(i).append(" ; sh:minCount 1 ]");
            attributes.add(new AttributeDefinition("w" + i, "칸 " + i, "Wide", ValueFormat.STRING));
            names.add("w" + i);
        }
        PackDefinition pack = new PackDefinition("rq", "이름표", 1, Instant.parse("2026-01-01T00:00:00Z"),
                List.of(new EntityTypeDefinition("Wide", "넓은 것", List.of(), null)), List.of(), attributes, List.of(), List.of(),
                List.of(), PREFIXES + shape + " .\n");
        java.util.TreeMap<String, String> seven = new java.util.TreeMap<>();
        names.stream().limit(7).forEach(name -> seven.put(name, "값"));

        assertThat(RowQuality.score(pack, List.of(row(entity("Wide", names, seven)), row(entity("Wide", names, Map.of("w1", "값"))))))
            .extracting(RowQuality.Score::score)
            .containsExactly(new BigDecimal("0.88"), new BigDecimal("0.13"));
    }

    @Test
    void 날짜와_소수와_참_거짓의_속성에_건_제약도_값의_형식대로_걸린다() {
        String constraints = PREFIXES + """
                ex:FormShape a sh:NodeShape ;
                    sh:targetClass ex:Form ;
                    sh:property [ sh:path ex:since ; sh:minInclusive "2026-01-01"^^xsd:date ] ;
                    sh:property [ sh:path ex:rate ; sh:minInclusive 0 ; sh:maxInclusive 1 ] ;
                    sh:property [ sh:path ex:active ; sh:hasValue true ] .
                """;
        PackDefinition pack = new PackDefinition("rq", "이름표", 1, Instant.parse("2026-01-01T00:00:00Z"),
                List.of(new EntityTypeDefinition("Form", "꼴", List.of(), null)), List.of(),
                List.of(new AttributeDefinition("since", "부터", "Form", ValueFormat.DATE),
                        new AttributeDefinition("rate", "비율", "Form", ValueFormat.DECIMAL),
                        new AttributeDefinition("active", "쓰는가", "Form", ValueFormat.BOOLEAN)),
                List.of(), List.of(), List.of(), constraints);
        Set<String> all = Set.of("since", "rate", "active");

        assertThat(RowQuality.score(pack, List.of(
                row(entity("Form", all, Map.of("since", "2026-01-01", "rate", "0.5", "active", "true"))),
                // 날짜가 앞서고, 비율이 1 을 넘고 (글자가 아니라 수로 견준다: 10 은 9 보다 크다), 쓰지 않는다.
                row(entity("Form", all, Map.of("since", "2025-12-31", "rate", "10", "active", "false"))),
                row(entity("Form", all, Map.of("since", "2026-12-31", "rate", "0.05", "active", "false"))))))
            .extracting(RowQuality.Score::score, RowQuality.Score::failedAttributes)
            .containsExactly(org.assertj.core.groups.Tuple.tuple(new BigDecimal("1.00"), List.of()),
                    org.assertj.core.groups.Tuple.tuple(new BigDecimal("0.00"), List.of("active", "rate", "since")),
                    org.assertj.core.groups.Tuple.tuple(new BigDecimal("0.67"), List.of("active")));
    }

    @Test
    void 상위_유형이_여러_단계이거나_여럿이거나_한_조상으로_모여도_걸린_속성을_한_번씩_센다() {
        // Top ← Left ← Leaf, Top ← Right ← Leaf: Leaf 는 상위가 둘이고 둘이 같은 조상을 갖는다. 이름에 빈칸이 든 유형도 있다.
        String constraints = PREFIXES + """
                ex:TopShape a sh:NodeShape ; sh:targetClass ex:Top ; sh:property [ sh:path ex:top ; sh:minCount 1 ] .
                ex:LeftShape a sh:NodeShape ; sh:targetClass ex:Left ; sh:property [ sh:path ex:left ; sh:minCount 1 ] .
                ex:RightShape a sh:NodeShape ; sh:targetClass ex:Right ; sh:property [ sh:path ex:right ; sh:minCount 1 ] ;
                    sh:property [ sh:path ex:top ; sh:maxLength 3 ] .
                """;
        PackDefinition pack = new PackDefinition("rq", "이름표", 1, Instant.parse("2026-01-01T00:00:00Z"),
                List.of(new EntityTypeDefinition("Top", "위", List.of(), null),
                        new EntityTypeDefinition("Left", "왼쪽", List.of("Top"), null),
                        new EntityTypeDefinition("Right", "오른쪽", List.of("Top"), null),
                        new EntityTypeDefinition("Leaf", "잎", List.of("Left", "Right"), null),
                        new EntityTypeDefinition("Twig", "잔가지", List.of("Leaf"), null)),
                List.of(),
                List.of(new AttributeDefinition("top", "위의 것", "Top", ValueFormat.STRING),
                        new AttributeDefinition("left", "왼쪽의 것", "Left", ValueFormat.STRING),
                        new AttributeDefinition("right", "오른쪽의 것", "Right", ValueFormat.STRING)),
                List.of(), List.of(), List.of(), constraints);

        assertThat(RowQuality.constrainedAttributes(pack)).containsExactly(Map.entry("Leaf", Set.of("left", "right", "top")),
                Map.entry("Left", Set.of("left", "top")), Map.entry("Right", Set.of("right", "top")),
                Map.entry("Top", Set.of("top")), Map.entry("Twig", Set.of("left", "right", "top")));
        Set<String> all = Set.of("top", "left", "right");
        // 잔가지 (세 단계 아래): 위의 것이 길고 (오른쪽의 제약) 왼쪽의 것이 없다. 셋 가운데 하나를 지켰다.
        assertThat(RowQuality.score(pack, List.of(row(entity("Twig", all, Map.of("top", "긴 이름이다", "right", "값"))))))
            .containsExactly(new RowQuality.Score(new BigDecimal("0.33"), 3, List.of("left", "top")));
    }

    // ── 도우미 ──────────────────────────────────────────────────

    private static PackDefinition pack(String constraints) {
        return new PackDefinition("rq", "이름표", 1, Instant.parse("2026-01-01T00:00:00Z"),
                List.of(new EntityTypeDefinition("Base", "바탕", List.of(), null),
                        new EntityTypeDefinition("Sub", "아래", List.of("Base"), null),
                        new EntityTypeDefinition("Other", "다른 것", List.of(), null)),
                List.of(new RelationTypeDefinition("links", "잇는다", "Base", "Other", PackImpactDirection.SOURCE_TO_TARGET)),
                List.of(new AttributeDefinition("title", "제목", "Base", ValueFormat.STRING),
                        new AttributeDefinition("count", "수", "Base", ValueFormat.INTEGER),
                        new AttributeDefinition("grade", "등급", "Base", ValueFormat.STRING),
                        new AttributeDefinition("extra", "덤", "Sub", ValueFormat.INTEGER),
                        new AttributeDefinition("otherName", "다른 이름", "Other", ValueFormat.STRING)),
                List.of(), List.of(), List.of(), constraints);
    }

    private static List<RowQuality.Entity> row(RowQuality.Entity... entities) {
        return List.of(entities);
    }

    private static RowQuality.Entity entity(String type, Set<String> written, Map<String, String> values) {
        return new RowQuality.Entity(type, written, values);
    }
}
