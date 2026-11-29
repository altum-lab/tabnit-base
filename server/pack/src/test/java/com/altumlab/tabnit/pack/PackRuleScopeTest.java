package com.altumlab.tabnit.pack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-03 (규칙의 형식 넓히기, D2 AD-289 ~ AD-292): 규칙이 걸리는 입력 자료, 바뀐 속성과 관계 유형, 판의 적용일이나 다른
 * 대상의 속성과 견주는 조건을 읽고 저장한다.
 *
 * <p>어느 Pack 과도 무관한 일반 시험이다. 유형과 속성의 이름은 자리만 잡은 것이다.
 */
class PackRuleScopeTest {

    private static final Instant LOADED_AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final String PREFIXES = """
            @prefix rdfs:   <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix owl:    <http://www.w3.org/2002/07/owl#> .
            @prefix xsd:    <http://www.w3.org/2001/XMLSchema#> .
            @prefix tabnit: <urn:tabnit:vocab:> .
            """;

    private static final String ONTOLOGY = """
            ex:Doc a owl:Class ; rdfs:label "문서" .
            ex:Unit a owl:Class ; rdfs:label "단위" .
            ex:covers a owl:ObjectProperty ; rdfs:label "다룬다" ; rdfs:domain ex:Doc ; rdfs:range ex:Unit ;
                tabnit:impactDirection tabnit:SourceToTarget .
            ex:title a owl:DatatypeProperty ; rdfs:label "제목" ; rdfs:domain ex:Doc ; rdfs:range xsd:string .
            ex:revised a owl:DatatypeProperty ; rdfs:label "고친 날" ; rdfs:domain ex:Doc ; rdfs:range xsd:date .
            ex:level a owl:DatatypeProperty ; rdfs:label "등급" ; rdfs:domain ex:Doc ; rdfs:range xsd:integer .
            ex:checked a owl:DatatypeProperty ; rdfs:label "확인한 날" ; rdfs:domain ex:Unit ; rdfs:range xsd:date .
            ex:grade a owl:DatatypeProperty ; rdfs:label "단위의 등급" ; rdfs:domain ex:Unit ; rdfs:range xsd:integer .
            ex:name a owl:DatatypeProperty ; rdfs:label "이름" ; rdfs:domain ex:Unit ; rdfs:range xsd:string .
            """;

    private static final String DOC_MAPPING = """
            ex:m-doc a tabnit:Mapping ;
                tabnit:inputSourceId "doc" ;
                tabnit:fileFormat tabnit:Csv ;
                tabnit:requiredColumns ( "no" "title" "unit" ) ;
                tabnit:itemKeyColumns ( "no" ) ;
                tabnit:primaryEntity [ tabnit:entityType ex:Doc ; tabnit:keyColumn "no" ] ;
                tabnit:entity [ tabnit:entityType ex:Doc ; tabnit:keyColumn "no" ;
                                tabnit:attribute [ tabnit:property ex:title ; tabnit:column "title" ] ] ;
                tabnit:relation [ tabnit:relationType ex:covers ;
                                  tabnit:sourceEntity [ tabnit:entityType ex:Doc ; tabnit:keyColumn "no" ] ;
                                  tabnit:targetEntity [ tabnit:entityType ex:Unit ; tabnit:keyColumn "unit" ] ] .
            """;

    private static final String UNIT_MAPPING = """
            ex:m-unit a tabnit:Mapping ;
                tabnit:inputSourceId "unit" ;
                tabnit:fileFormat tabnit:Csv ;
                tabnit:requiredColumns ( "code" "name" ) ;
                tabnit:itemKeyColumns ( "code" ) ;
                tabnit:primaryEntity [ tabnit:entityType ex:Unit ; tabnit:keyColumn "code" ] ;
                tabnit:entity [ tabnit:entityType ex:Unit ; tabnit:keyColumn "code" ;
                                tabnit:attribute [ tabnit:property ex:name ; tabnit:column "name" ] ] .
            """;

    /** 규칙의 앞부분. 뒤에 항목을 이어 적고 마침표로 끝낸다. */
    private static final String RULE = """
            ex:r%s a tabnit:Rule ;
                tabnit:ruleNo "%s" ;
                rdfs:label "이름" ;
                tabnit:priority 1 ;
                tabnit:appliesTo tabnit:ImpactTarget ;
                tabnit:targetType ex:Unit ;
                tabnit:actionText "할 일" ;
                tabnit:dueInDays 7
            """;

    private final PackLoader loader = new PackLoader(PackTestDatabase.dataSource());

    private final PackDefinitions definitions = new PackDefinitions(PackTestDatabase.dataSource());

    @TempDir
    Path temp;

    @Test
    void 걸리는_입력_자료와_바뀐_것과_견주는_상대를_읽어_저장하고_그대로_읽는다() throws IOException {
        Path dir = pack("s-read", rule("0001") + " .\n" + rule("0002") + """
                    ; tabnit:whenInputSource "unit" , "doc"
                    ; tabnit:whenChanged ex:title , ex:covers , ex:level
                    ; tabnit:condition [ tabnit:subject tabnit:ImpactTarget ; tabnit:property ex:checked ;
                                         tabnit:operator tabnit:LessThan ; tabnit:compareTo tabnit:EffectiveDate ]
                    ; tabnit:condition [ tabnit:subject tabnit:ImpactTarget ; tabnit:property ex:grade ;
                                         tabnit:operator tabnit:LessThan ;
                                         tabnit:compareToSubject tabnit:ChangeTarget ; tabnit:compareToProperty ex:level ]
                    ; tabnit:condition [ tabnit:subject tabnit:ChangeTarget ; tabnit:property ex:level ;
                                         tabnit:operator tabnit:GreaterThan ; tabnit:value 3 ] .
                """);

        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.UNCHANGED);
        List<RuleDefinition> rules = definitions.find("s-read").orElseThrow().rules();

        // 적지 않은 규칙은 지금까지와 같다: 모든 입력 자료, 무엇이 바뀌든.
        RuleDefinition plain = rules.get(0);
        assertThat(plain.inputSources()).isEmpty();
        assertThat(plain.changedAttributes()).isEmpty();
        assertThat(plain.changedRelationTypes()).isEmpty();
        RuleDefinition scoped = rules.get(1);
        // 글자 코드 순으로 둔다. 적은 차례에 달라지지 않는다.
        assertThat(scoped.inputSources()).containsExactly("doc", "unit");
        assertThat(scoped.changedAttributes()).containsExactly("level", "title");
        assertThat(scoped.changedRelationTypes()).containsExactly("covers");
        assertThat(scoped.conditions()).containsExactlyInAnyOrder(
                new RuleCondition(RuleSubject.CHANGE_TARGET, null, "level", RuleOperator.GREATER_THAN, List.of("3")),
                new RuleCondition(RuleSubject.IMPACT_TARGET, null, "checked", RuleOperator.LESS_THAN, List.of(),
                        RuleCompareTo.EFFECTIVE_DATE, null, null),
                new RuleCondition(RuleSubject.IMPACT_TARGET, null, "grade", RuleOperator.LESS_THAN, List.of(),
                        RuleCompareTo.ATTRIBUTE, RuleSubject.CHANGE_TARGET, "level"));
        // 고정 값과 견주는 조건은 지금까지의 모양 그대로다.
        assertThat(scoped.conditions().stream().filter(c -> c.attributeName().equals("level")).findFirst().orElseThrow()
            .compareTo()).isEqualTo(RuleCompareTo.VALUE);
    }

    @Test
    void 적는_차례가_달라도_같은_규칙이고_고친_것은_다시_적재된다() throws IOException {
        Path dir = pack("s-order", rule("0001") + """
                    ; tabnit:whenInputSource "doc" , "unit" ; tabnit:whenChanged ex:covers , ex:title .
                """);
        loader.load(dir, LOADED_AT);
        rules(dir, rule("0001") + """
                    ; tabnit:whenChanged ex:title , ex:covers ; tabnit:whenInputSource "unit" , "doc" , "doc" .
                """);
        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.UNCHANGED);

        rules(dir, rule("0001") + " ; tabnit:whenInputSource \"doc\" .\n");
        PackTestVersions.bump(dir);
        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.UPDATED);
        RuleDefinition changed = definitions.find("s-order").orElseThrow().rules().get(0);
        assertThat(changed.inputSources()).containsExactly("doc");
        assertThat(changed.changedAttributes()).isEmpty();
        assertThat(changed.changedRelationTypes()).isEmpty();
    }

    @Test
    void 없는_입력_자료와_없는_이름과_틀린_모양은_규칙_번호와_함께_거부한다() throws IOException {
        String[][] wrong = {
                // 그 Pack 의 매핑에 없는 입력 자료
                { "; tabnit:whenInputSource \"no-such\"", "no-such" },
                { "; tabnit:whenInputSource \"\"", "whenInputSource" },
                { "; tabnit:whenInputSource ex:doc", "whenInputSource" },
                { "; tabnit:whenInputSource 7", "whenInputSource" },
                // 속성도 관계 유형도 아닌 이름
                { "; tabnit:whenChanged ex:nothing", "nothing" },
                { "; tabnit:whenChanged ex:Doc", "Doc" },
                { "; tabnit:whenChanged \"title\"", "whenChanged" },
                // 적용일과 견주는 것은 날짜 속성만, 크기와 같음의 비교만, 값 없이
                { cond("ex:name", "tabnit:LessThan", "tabnit:compareTo tabnit:EffectiveDate"), "name" },
                { cond("ex:grade", "tabnit:LessThan", "tabnit:compareTo tabnit:EffectiveDate"), "grade" },
                { cond("ex:checked", "tabnit:In", "tabnit:compareTo tabnit:EffectiveDate"), "checked" },
                { cond("ex:checked", "tabnit:HasValue", "tabnit:compareTo tabnit:EffectiveDate"), "checked" },
                { cond("ex:checked", "tabnit:LessThan", "tabnit:compareTo tabnit:EffectiveDate ; tabnit:value \"2026-01-01\"^^xsd:date"),
                        "checked" },
                { cond("ex:checked", "tabnit:LessThan", "tabnit:compareTo tabnit:Today"), "compareTo" },
                { cond("ex:checked", "tabnit:LessThan", "tabnit:compareTo tabnit:EffectiveDate , tabnit:EffectiveDate ; tabnit:compareTo \"x\""),
                        "compareTo" },
                // 다른 대상의 속성과 견주는 것: 둘을 함께 적고, 형식이 같아야 하고, 값이나 적용일과 함께 적지 않는다
                { cond("ex:grade", "tabnit:LessThan", "tabnit:compareToProperty ex:level"), "compareToSubject" },
                { cond("ex:grade", "tabnit:LessThan", "tabnit:compareToSubject tabnit:ChangeTarget"), "compareToProperty" },
                { cond("ex:grade", "tabnit:LessThan", "tabnit:compareToSubject tabnit:ChangeTarget ; tabnit:compareToProperty ex:nothing"),
                        "nothing" },
                { cond("ex:grade", "tabnit:LessThan", "tabnit:compareToSubject tabnit:ChangeTarget ; tabnit:compareToProperty ex:revised"),
                        "revised" },
                { cond("ex:name", "tabnit:LessThan", "tabnit:compareToSubject tabnit:ChangeTarget ; tabnit:compareToProperty ex:title"),
                        "name" },
                { cond("ex:grade", "tabnit:In", "tabnit:compareToSubject tabnit:ChangeTarget ; tabnit:compareToProperty ex:level"), "grade" },
                { cond("ex:grade", "tabnit:LessThan",
                        "tabnit:compareToSubject tabnit:ChangeTarget ; tabnit:compareToProperty ex:level ; tabnit:value 3"), "grade" },
                { cond("ex:checked", "tabnit:LessThan",
                        "tabnit:compareToSubject tabnit:ChangeTarget ; tabnit:compareToProperty ex:revised ; tabnit:compareTo tabnit:EffectiveDate"),
                        "checked" },
                { cond("ex:grade", "tabnit:LessThan", "tabnit:compareToSubject tabnit:Nobody ; tabnit:compareToProperty ex:level"),
                        "compareToSubject" } };
        for (int i = 0; i < wrong.length; i++) {
            Path dir = pack("s-wrong-" + i, rule("0007") + wrong[i][0] + " .\n");
            List<PackProblem> problems = problemsOf(dir);
            assertThat(problems).as(wrong[i][0]).hasSize(1);
            assertThat(problems.get(0).message()).as(wrong[i][0]).contains(wrong[i][1]).contains("0007");
            assertThat(definitions.find("s-wrong-" + i)).isEmpty();
        }
    }

    @Test
    void 글자와_참거짓은_같은지만_다른_대상의_속성과_견줄_수_있다() throws IOException {
        Path dir = pack("s-text", rule("0001") + cond("ex:name", "tabnit:NotEquals",
                "tabnit:compareToSubject tabnit:ChangeTarget ; tabnit:compareToProperty ex:title") + " .\n");

        loader.load(dir, LOADED_AT);

        assertThat(definitions.find("s-text").orElseThrow().rules().get(0).conditions()).containsExactly(
                new RuleCondition(RuleSubject.IMPACT_TARGET, null, "name", RuleOperator.NOT_EQUALS, List.of(),
                        RuleCompareTo.ATTRIBUTE, RuleSubject.CHANGE_TARGET, "title"));
    }

    @Test
    void 대상이_변동_대상인_규칙은_영향_대상의_속성과_견줄_수_없다() throws IOException {
        String rule = """
                ex:r1 a tabnit:Rule ; tabnit:ruleNo "0001" ; rdfs:label "이름" ; tabnit:priority 1 ;
                    tabnit:appliesTo tabnit:ChangeTarget ; tabnit:targetType ex:Doc ;
                    tabnit:condition [ tabnit:subject tabnit:ChangeTarget ; tabnit:property ex:level ;
                                       tabnit:operator tabnit:GreaterThan ;
                                       tabnit:compareToSubject tabnit:ImpactTarget ; tabnit:compareToProperty ex:grade ] ;
                    tabnit:actionText "할 일" ; tabnit:dueInDays 7 .
                """;
        List<PackProblem> problems = problemsOf(pack("s-change-side", rule));

        assertThat(problems).hasSize(1);
        assertThat(problems.get(0).message()).contains("0001").contains("ImpactTarget");
    }

    @Test
    void 규칙의_대상의_속성과_견줄_때도_그_속성은_대상에_값이_있을_수_있는_것이어야_한다() throws IOException {
        // 대상은 Unit 인데 견주는 상대로 Unit 의 것이 아닌 속성(Doc 의 level)을 영향 대상에서 읽으려 한다 (D2 AD-223).
        String rule = """
                ex:r1 a tabnit:Rule ; tabnit:ruleNo "0001" ; rdfs:label "이름" ; tabnit:priority 1 ;
                    tabnit:appliesTo tabnit:ImpactTarget ; tabnit:targetType ex:Unit ;
                    tabnit:condition [ tabnit:subject tabnit:ChangeTarget ; tabnit:property ex:level ;
                                       tabnit:operator tabnit:GreaterThan ;
                                       tabnit:compareToSubject tabnit:ImpactTarget ; tabnit:compareToProperty ex:level ] ;
                    tabnit:actionText "할 일" ; tabnit:dueInDays 7 .
                """;
        List<PackProblem> problems = problemsOf(pack("s-compare-owner", rule));

        assertThat(problems).hasSize(1);
        assertThat(problems.get(0).message()).contains("0001").contains("level").contains("Unit");

        // 다른 쪽(변동 대상)의 속성과 견주는 것은 그 유형을 미리 알 수 없어 받는다.
        Path fine = pack("s-compare-other", rule.replace("tabnit:subject tabnit:ChangeTarget ; tabnit:property ex:level",
                "tabnit:subject tabnit:ImpactTarget ; tabnit:property ex:grade")
            .replace("tabnit:compareToSubject tabnit:ImpactTarget", "tabnit:compareToSubject tabnit:ChangeTarget"));
        assertThat(loader.load(fine, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
    }

    @Test
    void 규칙이_가리키는_입력_자료의_매핑을_빼면_Pack_을_거부한다() throws IOException {
        Path dir = pack("s-mapping", rule("0001") + " ; tabnit:whenInputSource \"unit\" .\n");
        loader.load(dir, LOADED_AT);
        // unit 의 매핑 파일을 지운다.
        Files.delete(dir.resolve("mappings/unit.ttl"));

        // 매핑을 빼는 것 자체가 받지 않는 변경이거나, 규칙이 없는 입력 자료를 가리키는 문제다. 어느 쪽이든 적재되지 않는다.
        Throwable rejected = org.assertj.core.api.Assertions.catchThrowable(() -> loader.load(dir, LOADED_AT));
        assertThat(rejected).isInstanceOfAny(PackInvalidException.class, PackChangeRejectedException.class);
        assertThat(definitions.find("s-mapping").orElseThrow().rules().get(0).inputSources()).containsExactly("unit");
    }

    // ── 적재할 때의 경고 (D2 AD-323) ──────────────────────────────

    /** 영향 대상(Unit)에 거는 규칙의 앞부분. 조건과 그 밖의 항목을 이어 적는다. */
    private static String impactRule(String no, String rest) {
        return rule(no) + rest + " .\n";
    }

    @Test
    void 개체를_여럿_만드는_입력_자료에_걸리는_규칙이_유형을_정하지_않고_변동_대상의_속성을_보면_경고한다() throws IOException {
        // doc 의 행은 Doc 과 Unit 을 만든다. unit 의 행은 Unit 하나만 만든다.
        String changeLevel = "; tabnit:condition [ tabnit:subject tabnit:ChangeTarget ; tabnit:property ex:level ; "
                + "tabnit:operator tabnit:GreaterThan ; tabnit:value 3 ]";
        String compareToChange = "; tabnit:condition [ tabnit:subject tabnit:ImpactTarget ; tabnit:property ex:grade ; "
                + "tabnit:operator tabnit:LessThan ; tabnit:compareToSubject tabnit:ChangeTarget ; tabnit:compareToProperty ex:level ]";
        String typed = "; tabnit:condition [ tabnit:subject tabnit:ChangeTarget ; tabnit:typeIs ex:Doc ]";
        Path dir = pack("s-warn",
                // 입력 자료를 가리지 않는다: doc 에도 걸린다. 유형을 정하지 않았다.
                impactRule("0001", changeLevel)
                        // 견주는 상대가 변동 대상의 속성인 것도 같다.
                        + impactRule("0002", "; tabnit:whenInputSource \"doc\" " + compareToChange)
                        // 변동 대상의 유형을 정했다.
                        + impactRule("0003", changeLevel + typed)
                        // 개체를 하나만 만드는 입력 자료에만 걸린다.
                        + impactRule("0004", "; tabnit:whenInputSource \"unit\" " + changeLevel)
                        // 변동 대상의 속성을 보지 않는다.
                        + impactRule("0005", "; tabnit:condition [ tabnit:subject tabnit:ImpactTarget ; tabnit:property ex:grade ; "
                                + "tabnit:operator tabnit:GreaterThan ; tabnit:value 3 ]")
                        // 이어진 대상의 값을 변동 대상의 속성과 견주는 것도 변동 대상의 속성을 보는 것이다.
                        + impactRule("0006", "; tabnit:condition [ tabnit:subject tabnit:LinkedTarget ; tabnit:linkedBy ex:covers ; "
                                + "tabnit:property ex:level ; tabnit:operator tabnit:LessThan ; "
                                + "tabnit:compareToSubject tabnit:ChangeTarget ; tabnit:compareToProperty ex:level ]"));

        PackLoadResult first = loader.load(dir, LOADED_AT);
        PackLoadResult again = loader.load(dir, LOADED_AT);

        assertThat(first.outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        // 경고는 적재를 막지 않는다. 규칙 번호 순이고, 어느 입력 자료와 어느 속성인지와 무엇을 하면 되는지를 담는다.
        assertThat(first.warnings()).extracting(PackWarning::item).containsExactly("0001", "0002", "0006");
        assertThat(first.warnings().get(0).message()).contains("doc").contains("level").contains("typeIs");
        assertThat(first.warnings().get(0).file()).isEqualTo("rules");
        // 같은 Pack 을 다시 적재해도 같은 경고가 나온다.
        assertThat(again.outcome()).isEqualTo(PackLoadResult.Outcome.UNCHANGED);
        assertThat(again.warnings()).isEqualTo(first.warnings());
    }

    @Test
    void 저장소의_Pack_은_경고_없이_적재된다() throws IOException {
        // 저장소의 Pack 은 본보기다. 경고가 나는 규칙을 두지 않는다. 규칙을 고쳐 경고가 생기면 여기서 드러난다.
        List<Path> packs;
        try (java.util.stream.Stream<Path> children = Files.list(Path.of("../../packs"))) {
            packs = children.filter(dir -> Files.isRegularFile(dir.resolve("pack.ttl"))).sorted().toList();
        }
        assertThat(packs).hasSizeGreaterThanOrEqualTo(3);
        for (Path dir : packs) {
            assertThat(loader.load(dir, LOADED_AT).warnings()).as(dir.getFileName().toString()).isEmpty();
        }
    }

    @Test
    void 같은_유형의_개체만_여럿_만드는_입력_자료는_경고에_들지_않는다() throws IOException {
        Path dir = pack("s-warn-text", impactRule("0001", "; tabnit:condition [ tabnit:subject tabnit:ChangeTarget ; "
                + "tabnit:property ex:level ; tabnit:operator tabnit:GreaterThan ; tabnit:value 3 ]"));
        // 한 행이 Unit 둘을 잇는 입력 자료를 더한다: 유형은 하나이고 개체는 둘이다.
        String ex = "@prefix ex: <urn:tabnit:pack:s-warn-text:> .\n";
        Files.writeString(dir.resolve("ontology.ttl"), Files.readString(dir.resolve("ontology.ttl"), StandardCharsets.UTF_8)
                + "ex:next a owl:ObjectProperty ; rdfs:label \"다음\" ; rdfs:domain ex:Unit ; rdfs:range ex:Unit ; "
                + "tabnit:impactDirection tabnit:None .\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("mappings/pair.ttl"), PREFIXES + ex + """
                ex:m-pair a tabnit:Mapping ;
                    tabnit:inputSourceId "pair" ;
                    tabnit:fileFormat tabnit:Csv ;
                    tabnit:requiredColumns ( "from" "to" ) ;
                    tabnit:itemKeyColumns ( "from" "to" ) ;
                    tabnit:primaryEntity [ tabnit:entityType ex:Unit ; tabnit:keyColumn "from" ] ;
                    tabnit:relation [ tabnit:relationType ex:next ;
                                      tabnit:sourceEntity [ tabnit:entityType ex:Unit ; tabnit:keyColumn "from" ] ;
                                      tabnit:targetEntity [ tabnit:entityType ex:Unit ; tabnit:keyColumn "to" ] ] .
                """, StandardCharsets.UTF_8);

        List<PackWarning> warnings = loader.load(dir, LOADED_AT).warnings();

        // 유형이 다른 개체를 만드는 doc 만 적는다. pair 는 유형 조건으로 가를 수 없어 적지 않는다 (D2 AD-343).
        assertThat(warnings).singleElement()
            .satisfies(warning -> assertThat(warning.message()).contains("doc (Doc, Unit)").doesNotContain("pair"));
    }

    @Test
    void 대상이_변동_대상인_규칙과_경고할_것이_없는_Pack_은_경고가_없다() throws IOException {
        Path dir = pack("s-warn-none", """
                ex:r1 a tabnit:Rule ; tabnit:ruleNo "0001" ; rdfs:label "이름" ; tabnit:priority 1 ;
                    tabnit:appliesTo tabnit:ChangeTarget ; tabnit:targetType ex:Doc ;
                    tabnit:condition [ tabnit:subject tabnit:ChangeTarget ; tabnit:property ex:level ;
                                       tabnit:operator tabnit:GreaterThan ; tabnit:value 3 ] ;
                    tabnit:actionText "할 일" ; tabnit:dueInDays 7 .
                """);

        // 대상이 변동 대상 자신이면 조건이 보는 변동 대상도 그 개체다. 대상 유형이 이미 가린다.
        assertThat(loader.load(dir, LOADED_AT).warnings()).isEmpty();
    }

    // ── 기한을 대상의 날짜 속성에서 센다 (카드 B-20, D2 AD-437) ─────────────────

    /** 기한의 일수를 따로 적는 규칙. 대상과 대상 유형, 일수, 그 밖의 항목을 준다. */
    private static String dueRule(String no, String appliesTo, String targetType, String days, String rest) {
        return """
                ex:r%s a tabnit:Rule ;
                    tabnit:ruleNo "%s" ;
                    rdfs:label "이름" ;
                    tabnit:priority 1 ;
                    tabnit:appliesTo tabnit:%s ;
                    tabnit:targetType ex:%s ;
                    tabnit:actionText "할 일" ;
                    tabnit:dueInDays %s
                %s .
                """.formatted(no, no, appliesTo, targetType, days, rest);
    }

    @Test
    void 기한을_셀_대상과_날짜_속성을_읽어_저장하고_그대로_읽는다() throws IOException {
        Path dir = pack("s-due", rule("0001") + " .\n"
                + dueRule("0002", "ImpactTarget", "Unit", "-45",
                        "; tabnit:dueFromSubject tabnit:ChangeTarget ; tabnit:dueFromProperty ex:revised"
                                + " ; tabnit:condition [ tabnit:subject tabnit:ChangeTarget ; tabnit:typeIs ex:Doc ]")
                + dueRule("0003", "ImpactTarget", "Unit", "0",
                        "; tabnit:dueFromSubject tabnit:ImpactTarget ; tabnit:dueFromProperty ex:checked")
                + dueRule("0004", "ChangeTarget", "Doc", "30",
                        "; tabnit:dueFromProperty ex:revised ; tabnit:dueFromSubject tabnit:ChangeTarget"));

        PackLoadResult first = loader.load(dir, LOADED_AT);
        assertThat(first.outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        assertThat(first.warnings()).isEmpty();
        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.UNCHANGED);
        List<RuleDefinition> rules = definitions.find("s-due").orElseThrow().rules();

        // 적지 않은 규칙은 지금까지와 같다: 판의 적용일에서 센다.
        assertThat(rules.get(0).dueFromSubject()).isNull();
        assertThat(rules.get(0).dueFromAttribute()).isNull();
        assertThat(rules.get(0).dueInDays()).isEqualTo(7);
        // 변동 대상의 날짜에서 45일 전.
        assertThat(rules.get(1).dueFromSubject()).isEqualTo(RuleSubject.CHANGE_TARGET);
        assertThat(rules.get(1).dueFromAttribute()).isEqualTo("revised");
        assertThat(rules.get(1).dueInDays()).isEqualTo(-45);
        // 영향 대상의 날짜 그날.
        assertThat(rules.get(2).dueFromSubject()).isEqualTo(RuleSubject.IMPACT_TARGET);
        assertThat(rules.get(2).dueFromAttribute()).isEqualTo("checked");
        assertThat(rules.get(2).dueInDays()).isZero();
        // 뒤로도 센다.
        assertThat(rules.get(3).dueFromSubject()).isEqualTo(RuleSubject.CHANGE_TARGET);
        assertThat(rules.get(3).dueInDays()).isEqualTo(30);
    }

    @Test
    void 기한을_세는_곳이나_일수를_고친_규칙은_다시_적재된다() throws IOException {
        String from = "; tabnit:dueFromSubject tabnit:ImpactTarget ; tabnit:dueFromProperty ex:checked";
        Path dir = pack("s-due-edit", dueRule("0001", "ImpactTarget", "Unit", "-10", from));
        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);

        rules(dir, dueRule("0001", "ImpactTarget", "Unit", "-20", from));
        PackTestVersions.bump(dir);
        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.UPDATED);
        assertThat(definitions.find("s-due-edit").orElseThrow().rules().get(0).dueInDays()).isEqualTo(-20);

        // 세는 곳을 빼면 판의 적용일에서 센다. 그때는 음수를 받지 않으므로 일수도 고친다.
        rules(dir, dueRule("0001", "ImpactTarget", "Unit", "20", ""));
        PackTestVersions.bump(dir);
        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.UPDATED);
        RuleDefinition plain = definitions.find("s-due-edit").orElseThrow().rules().get(0);
        assertThat(plain.dueFromSubject()).isNull();
        assertThat(plain.dueFromAttribute()).isNull();
    }

    @Test
    void 세는_곳을_적지_않은_규칙의_일수는_음수일_수_없다() throws IOException {
        Path dir = pack("s-due-neg", dueRule("0001", "ImpactTarget", "Unit", "-1", ""));

        assertThat(problemsOf(dir)).singleElement().satisfies(problem -> {
            assertThat(problem.message()).contains("tabnit:dueInDays").contains("-1").contains("tabnit:dueFromProperty");
            assertThat(problem.item()).contains("0001");
        });
    }

    @Test
    void 기한을_세는_곳을_잘못_적은_규칙은_무엇이_틀렸는지_알리고_거부한다() throws IOException {
        // 대상만 적었다, 속성만 적었다.
        assertThat(problemsOf(pack("s-due-a", dueRule("0001", "ImpactTarget", "Unit", "-1",
                "; tabnit:dueFromSubject tabnit:ChangeTarget")))).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("tabnit:dueFromProperty").contains("함께"));
        assertThat(problemsOf(pack("s-due-b", dueRule("0001", "ImpactTarget", "Unit", "-1",
                "; tabnit:dueFromProperty ex:revised")))).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("tabnit:dueFromSubject").contains("함께"));
        // 속성을 둘 적었다.
        assertThat(problemsOf(pack("s-due-c", dueRule("0001", "ImpactTarget", "Unit", "-1",
                "; tabnit:dueFromSubject tabnit:ImpactTarget ; tabnit:dueFromProperty ex:checked , ex:revised"))))
            .singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("하나씩"));
        // 없는 속성이다.
        assertThat(problemsOf(pack("s-due-d", dueRule("0001", "ImpactTarget", "Unit", "-1",
                "; tabnit:dueFromSubject tabnit:ImpactTarget ; tabnit:dueFromProperty ex:none")))).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("none").contains("정의되지 않았습니다"));
        // 날짜가 아닌 속성이다.
        assertThat(problemsOf(pack("s-due-e", dueRule("0001", "ImpactTarget", "Unit", "-1",
                "; tabnit:dueFromSubject tabnit:ImpactTarget ; tabnit:dueFromProperty ex:grade")))).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("grade").contains("날짜"));
        // 이어진 대상에서는 세지 않는다.
        assertThat(problemsOf(pack("s-due-f", dueRule("0001", "ImpactTarget", "Unit", "-1",
                "; tabnit:dueFromSubject tabnit:LinkedTarget ; tabnit:dueFromProperty ex:checked")))).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("tabnit:dueFromSubject")
                .contains("tabnit:ChangeTarget 또는 tabnit:ImpactTarget"));
    }

    @Test
    void 대상이_변동_대상인_규칙은_영향_대상의_날짜에서_세지_못한다() throws IOException {
        Path dir = pack("s-due-side", dueRule("0001", "ChangeTarget", "Doc", "-1",
                "; tabnit:dueFromSubject tabnit:ImpactTarget ; tabnit:dueFromProperty ex:checked"));

        assertThat(problemsOf(dir)).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("tabnit:dueFromSubject tabnit:ImpactTarget")
                .contains("변동 대상"));
    }

    @Test
    void 규칙의_대상에서_세는_날짜_속성은_그_대상에_값이_있을_수_있어야_한다() throws IOException {
        // 대상 유형은 Unit 인데 Doc 의 속성에서 세려 한다.
        Path dir = pack("s-due-owner", dueRule("0001", "ImpactTarget", "Unit", "-1",
                "; tabnit:dueFromSubject tabnit:ImpactTarget ; tabnit:dueFromProperty ex:revised"));

        assertThat(problemsOf(dir)).singleElement()
            // 조건이 없는 규칙이다. 틀린 항목은 기한을 세는 속성이라고 알린다.
            .satisfies(problem -> assertThat(problem.message()).contains("tabnit:dueFromProperty 의 속성 revised")
                .contains("Unit")
                .doesNotContain("조건의 속성"));
    }

    @Test
    void 변동_대상의_유형을_정한_규칙은_그_유형에_값이_있을_수_없는_날짜에서_세지_못한다() throws IOException {
        // 변동 대상은 Doc 이라고 정해 놓고 Unit 의 속성에서 세려 한다: 걸리는 변동이 모두 값이 없어 실패할 규칙이다 (D2 AD-438).
        Path dir = pack("s-due-type", dueRule("0001", "ImpactTarget", "Unit", "-45",
                "; tabnit:dueFromSubject tabnit:ChangeTarget ; tabnit:dueFromProperty ex:checked"
                        + " ; tabnit:condition [ tabnit:subject tabnit:ChangeTarget ; tabnit:typeIs ex:Doc ]"));

        assertThat(problemsOf(dir)).singleElement().satisfies(problem -> {
            assertThat(problem.message()).contains("tabnit:dueFromProperty 의 속성 checked").contains("Unit").contains("Doc");
            assertThat(problem.item()).contains("0001");
        });
    }

    @Test
    void 변동_대상의_유형을_정한_규칙이_그_유형의_날짜에서_세는_것은_된다() throws IOException {
        Path dir = pack("s-due-type-ok", dueRule("0001", "ImpactTarget", "Unit", "-45",
                "; tabnit:dueFromSubject tabnit:ChangeTarget ; tabnit:dueFromProperty ex:revised"
                        + " ; tabnit:condition [ tabnit:subject tabnit:ChangeTarget ; tabnit:typeIs ex:Doc ]")
                // 영향 대상의 유형을 정한 조건은 변동 대상에서 세는 것을 가리지 않는다.
                + dueRule("0002", "ImpactTarget", "Unit", "-45",
                        "; tabnit:dueFromSubject tabnit:ChangeTarget ; tabnit:dueFromProperty ex:revised"
                                + " ; tabnit:whenInputSource \"unit\""
                                + " ; tabnit:condition [ tabnit:subject tabnit:ImpactTarget ; tabnit:typeIs ex:Unit ]"));

        PackLoadResult loaded = loader.load(dir, LOADED_AT);

        assertThat(loaded.outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        assertThat(loaded.warnings()).isEmpty();
    }

    @Test
    void 유형을_정하지_않고_변동_대상의_날짜에서_세는_규칙도_개체를_여럿_만드는_입력_자료에서는_경고한다() throws IOException {
        // doc 의 행은 Doc 과 Unit 을 만든다: 근거 경로가 Unit 에서 시작하면 revised 의 값이 없다.
        Path dir = pack("s-due-warn", dueRule("0001", "ImpactTarget", "Unit", "-45",
                "; tabnit:dueFromSubject tabnit:ChangeTarget ; tabnit:dueFromProperty ex:revised"));

        PackLoadResult loaded = loader.load(dir, LOADED_AT);

        assertThat(loaded.outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        assertThat(loaded.warnings()).singleElement()
            .satisfies(warning -> assertThat(warning.message()).contains("0001").contains("revised").contains("doc"));
    }

    // ── 규칙을 켜고 끈다 (카드 B-22, D2 AD-443) ────────────────────────────

    @Test
    void 꺼_둔_규칙을_읽어_저장하고_적지_않은_규칙은_켜져_있다() throws IOException {
        Path dir = pack("s-enabled", rule("0001") + " .\n" + rule("0002") + " ; tabnit:enabled false .\n" + rule("0003")
                + " ; tabnit:enabled true .\n");

        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.UNCHANGED);
        List<RuleDefinition> rules = definitions.find("s-enabled").orElseThrow().rules();

        // 적지 않으면 켜짐이다: 지금까지의 Pack 은 그대로다.
        assertThat(rules).extracting(RuleDefinition::ruleNo, RuleDefinition::enabled)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("0001", true),
                    org.assertj.core.groups.Tuple.tuple("0002", false), org.assertj.core.groups.Tuple.tuple("0003", true));
    }

    @Test
    void 규칙을_켜거나_끈_Pack_은_다시_적재되고_모두_켠_정의는_켜서_적재한_것과_같다() throws IOException {
        Path dir = pack("s-enabled-edit", rule("0001") + " ; tabnit:enabled false .\n" + rule("0002") + " .\n");
        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        PackDefinition off = definitions.find("s-enabled-edit").orElseThrow();
        assertThat(off.rules().get(0).enabled()).isFalse();
        // 꺼 둔 규칙을 켠 것으로 본 정의. 저장된 것은 바뀌지 않는다.
        List<RuleDefinition> allOn = off.withAllRulesEnabled().rules();
        assertThat(definitions.find("s-enabled-edit").orElseThrow().rules().get(0).enabled()).isFalse();

        rules(dir, rule("0001") + " .\n" + rule("0002") + " .\n");
        PackTestVersions.bump(dir);
        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.UPDATED);

        // Pack 을 고쳐 켠 뒤의 규칙과 같다.
        assertThat(definitions.find("s-enabled-edit").orElseThrow().rules()).isEqualTo(allOn);
        assertThat(allOn).allMatch(RuleDefinition::enabled);
    }

    @Test
    void 켜짐을_잘못_적은_규칙은_거부하고_꺼_둔_규칙도_검증한다() throws IOException {
        // 참·거짓이 아니다, 둘을 적었다.
        assertThat(problemsOf(pack("s-enabled-a", rule("0001") + " ; tabnit:enabled \"아니오\" .\n"))).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("tabnit:enabled").contains("true").contains("false"));
        assertThat(problemsOf(pack("s-enabled-b", rule("0001") + " ; tabnit:enabled 0 .\n"))).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("tabnit:enabled"));
        assertThat(problemsOf(pack("s-enabled-c", rule("0001") + " ; tabnit:enabled true , false .\n"))).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("tabnit:enabled").contains("하나"));
        // 꺼 둔 규칙도 틀리면 거부한다: 켰을 때 드러나지 않게 한다.
        assertThat(problemsOf(pack("s-enabled-d", rule("0001") + " ; tabnit:enabled false"
                + cond("ex:none", "tabnit:Equals", "tabnit:value 1") + " .\n"))).isNotEmpty()
            .anySatisfy(problem -> assertThat(problem.message()).contains("none"));
    }

    // ── B-25: 담당자 배정 (규칙의 역할과 범위 속성, Pack 의 배정 표. D2 AD-450) ───────────────

    private static final String ASSIGNMENTS = """
            ex:a1 a tabnit:Assignment ; tabnit:role "점검" ; tabnit:scopeValue "가 구역" ; tabnit:assignee "user-ga" .
            ex:a2 a tabnit:Assignment ; tabnit:role "점검" ; tabnit:scopeValue "나 구역" ; tabnit:assignee "user-na" .
            ex:a3 a tabnit:Assignment ; tabnit:role "점검" ; tabnit:assignee "user-rest" .
            ex:a4 a tabnit:Assignment ; tabnit:role "검토" ; tabnit:assignee "user-review" .
            """;

    @Test
    void 규칙의_역할과_범위_속성과_배정_표를_읽어_저장하고_그대로_읽는다() throws IOException {
        Path dir = pack("s-assign", rule("0001") + " ; tabnit:assigneeRole \"점검\" ; tabnit:assigneeScopeProperty ex:name .\n"
                + rule("0002") + " ; tabnit:assigneeRole \"검토\" .\n" + rule("0003") + " .\n");
        assignments(dir, ASSIGNMENTS);

        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.UNCHANGED);
        PackDefinition pack = definitions.find("s-assign").orElseThrow();

        assertThat(pack.rules()).extracting(RuleDefinition::ruleNo, RuleDefinition::assigneeRole,
                RuleDefinition::assigneeScopeAttribute)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("0001", "점검", "name"),
                    org.assertj.core.groups.Tuple.tuple("0002", "검토", null),
                    // 적지 않은 규칙의 조치는 미배정이다.
                    org.assertj.core.groups.Tuple.tuple("0003", null, null));
        // 표의 차례는 정해져 있다: 역할, 그 다음 범위 값 (그 밖의 줄이 먼저).
        assertThat(pack.assignments()).containsExactly(new AssignmentDefinition("검토", null, "user-review"),
                new AssignmentDefinition("점검", null, "user-rest"), new AssignmentDefinition("점검", "가 구역", "user-ga"),
                new AssignmentDefinition("점검", "나 구역", "user-na"));

        // 표의 한 줄을 고치면 바뀐 것으로 다시 적재한다.
        assignments(dir, ASSIGNMENTS.replace("user-na", "user-other"));
        PackTestVersions.bump(dir);
        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.UPDATED);
        assertThat(definitions.find("s-assign").orElseThrow().assignments())
            .contains(new AssignmentDefinition("점검", "나 구역", "user-other"));
    }

    @Test
    void 역할이_다른_역할의_앞부분이거나_대소문자와_빈칸이_섞여도_다시_적재하면_바뀐_것이_없다() throws IOException {
        Path dir = pack("s-assign-order", rule("0001") + " .\n");
        // 파일에 적은 차례는 뒤섞여 있다. 읽은 차례와 저장소에서 읽은 차례가 같아야 "바뀐 것 없음"이 맞다.
        assignments(dir, """
                ex:z a tabnit:Assignment ; tabnit:role "점검 2" ; tabnit:assignee "usr-2-rest" .
                ex:y a tabnit:Assignment ; tabnit:role "점검" ; tabnit:scopeValue "b 구역" ; tabnit:assignee "usr-b1" .
                ex:x a tabnit:Assignment ; tabnit:role "점검" ; tabnit:scopeValue "B 구역" ; tabnit:assignee "usr-b2" .
                ex:w a tabnit:Assignment ; tabnit:role "점검 2" ; tabnit:scopeValue "가" ; tabnit:assignee "usr-2-ga" .
                ex:v a tabnit:Assignment ; tabnit:role "점검" ; tabnit:assignee "usr-rest" .
                ex:u a tabnit:Assignment ; tabnit:role "점검" ; tabnit:scopeValue " 가" ; tabnit:assignee "usr-space" .
                ex:t a tabnit:Assignment ; tabnit:role "Aa" ; tabnit:assignee "usr-aa1" .
                ex:s a tabnit:Assignment ; tabnit:role "aA" ; tabnit:assignee "usr-aa2" .
                """);

        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.UNCHANGED);
        // 역할의 글자 코드 순, 그 안에서 그 밖의 줄이 먼저, 그 다음 범위 값의 글자 코드 순.
        assertThat(definitions.find("s-assign-order").orElseThrow().assignments()).extracting(AssignmentDefinition::assignee)
            .containsExactly("usr-aa1", "usr-aa2", "usr-rest", "usr-space", "usr-b2", "usr-b1", "usr-2-rest", "usr-2-ga");
    }

    @Test
    void 배정을_적지_않은_Pack_은_지금까지와_같다() throws IOException {
        Path dir = pack("s-assign-none", rule("0001") + " .\n");

        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        PackDefinition pack = definitions.find("s-assign-none").orElseThrow();

        assertThat(pack.assignments()).isEmpty();
        assertThat(pack.rules().get(0).assigneeRole()).isNull();
        assertThat(pack.rules().get(0).assigneeScopeAttribute()).isNull();
        // 빈 배정 파일도 된다.
        assignments(dir, "");
        assertThat(loader.load(dir, LOADED_AT).outcome()).isEqualTo(PackLoadResult.Outcome.UNCHANGED);
    }

    @Test
    void 잘못_적은_역할과_범위_속성은_어느_항목인지_알리며_거부한다() throws IOException {
        // 역할 없이 범위 속성만.
        assertThat(problemsOf(pack("s-assign-a", rule("0001") + " ; tabnit:assigneeScopeProperty ex:name .\n"))).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("tabnit:assigneeRole").contains("tabnit:assigneeScopeProperty"));
        // 정의되지 않은 속성.
        assertThat(problemsOf(pack("s-assign-b",
                rule("0001") + " ; tabnit:assigneeRole \"점검\" ; tabnit:assigneeScopeProperty ex:nowhere .\n"))).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("nowhere").contains("정의되지 않았습니다"));
        // 대상 유형(Unit)에 있을 수 없는 속성 (Doc 의 속성).
        assertThat(problemsOf(pack("s-assign-c",
                rule("0001") + " ; tabnit:assigneeRole \"점검\" ; tabnit:assigneeScopeProperty ex:title .\n"))).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("tabnit:assigneeScopeProperty").contains("title")
                .contains("Unit"));
        // 빈 역할, 글자가 아닌 역할, 둘 적은 역할.
        assertThat(problemsOf(pack("s-assign-d", rule("0001") + " ; tabnit:assigneeRole \"  \" .\n"))).isNotEmpty()
            .allSatisfy(problem -> assertThat(problem.message()).contains("tabnit:assigneeRole"));
        assertThat(problemsOf(pack("s-assign-e", rule("0001") + " ; tabnit:assigneeRole 3 .\n"))).isNotEmpty()
            .allSatisfy(problem -> assertThat(problem.message()).contains("tabnit:assigneeRole"));
        assertThat(problemsOf(pack("s-assign-f", rule("0001") + " ; tabnit:assigneeRole \"가\", \"나\" .\n"))).isNotEmpty()
            .allSatisfy(problem -> assertThat(problem.message()).contains("tabnit:assigneeRole"));
        // 역할이 틀렸을 때 범위 속성을 "역할과 함께 적으라"고 또 알리지 않는다: 역할은 적혀 있었다.
        assertThat(problemsOf(pack("s-assign-g",
                rule("0001") + " ; tabnit:assigneeRole \"가\", \"나\" ; tabnit:assigneeScopeProperty ex:name .\n"))).isNotEmpty()
            .noneSatisfy(problem -> assertThat(problem.message()).contains("함께 적습니다"));
        // 변동 대상에 거는 규칙도 그 대상(Doc)의 속성이어야 한다.
        String onDoc = RULE.formatted("0001", "0001").stripTrailing().replace("tabnit:ImpactTarget", "tabnit:ChangeTarget")
            .replace("ex:Unit", "ex:Doc");
        assertThat(problemsOf(pack("s-assign-h",
                onDoc + " ; tabnit:assigneeRole \"점검\" ; tabnit:assigneeScopeProperty ex:name .\n"))).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("tabnit:assigneeScopeProperty").contains("Doc"));
        assertThat(loader.load(pack("s-assign-i",
                onDoc + " ; tabnit:assigneeRole \"점검\" ; tabnit:assigneeScopeProperty ex:title .\n"), LOADED_AT).outcome())
            .isEqualTo(PackLoadResult.Outcome.LOADED);
    }

    @Test
    void 잘못_적은_배정_표는_어느_줄의_무엇이_틀렸는지_알리며_거부한다() throws IOException {
        String[][] wrong = {
                // 역할이 없다, 담당자가 없다.
                { "ex:a1 a tabnit:Assignment ; tabnit:assignee \"usr\" .", "tabnit:role" },
                { "ex:a1 a tabnit:Assignment ; tabnit:role \"점검\" .", "tabnit:assignee" },
                // 빈 값.
                { "ex:a1 a tabnit:Assignment ; tabnit:role \"점검\" ; tabnit:assignee \" \" .", "tabnit:assignee" },
                { "ex:a1 a tabnit:Assignment ; tabnit:role \"점검\" ; tabnit:scopeValue \"\" ; tabnit:assignee \"usr\" .",
                        "tabnit:scopeValue" },
                // 같은 (역할, 범위 값)이 둘이다. 그 밖의 줄도 역할마다 하나다.
                { "ex:a1 a tabnit:Assignment ; tabnit:role \"점검\" ; tabnit:scopeValue \"가\" ; tabnit:assignee \"usr1\" .\n"
                        + "ex:a2 a tabnit:Assignment ; tabnit:role \"점검\" ; tabnit:scopeValue \"가\" ; tabnit:assignee \"usr2\" .",
                        "겹칩니다" },
                { "ex:a1 a tabnit:Assignment ; tabnit:role \"점검\" ; tabnit:assignee \"usr1\" .\n"
                        + "ex:a2 a tabnit:Assignment ; tabnit:role \"점검\" ; tabnit:assignee \"usr2\" .", "겹칩니다" },
                // 모르는 항목, 이름 없는 줄, 배정이 아닌 문장.
                { "ex:a1 a tabnit:Assignment ; tabnit:role \"점검\" ; tabnit:assignee \"usr\" ; tabnit:team \"x\" .", "team" },
                { "[] a tabnit:Assignment ; tabnit:role \"점검\" ; tabnit:assignee \"usr\" .", "이름" },
                { "ex:a1 rdfs:label \"x\" .", "tabnit:Assignment" },
                // 로그인 아이디가 될 수 없는 담당자: 대문자, 너무 짧음, 너무 김, 빈칸, 기호로 시작.
                { "ex:a1 a tabnit:Assignment ; tabnit:role \"점검\" ; tabnit:assignee \"User-GA\" .", "로그인 아이디" },
                { "ex:a1 a tabnit:Assignment ; tabnit:role \"점검\" ; tabnit:assignee \"ab\" .", "로그인 아이디" },
                { "ex:a1 a tabnit:Assignment ; tabnit:role \"점검\" ; tabnit:assignee \"" + "u".repeat(51) + "\" .", "로그인 아이디" },
                { "ex:a1 a tabnit:Assignment ; tabnit:role \"점검\" ; tabnit:assignee \"user ga\" .", "로그인 아이디" },
                { "ex:a1 a tabnit:Assignment ; tabnit:role \"점검\" ; tabnit:assignee \"-user\" .", "로그인 아이디" }, };
        for (int i = 0; i < wrong.length; i++) {
            Path dir = pack("s-assign-w" + i, rule("0001") + " .\n");
            assignments(dir, wrong[i][0] + "\n");
            String expected = wrong[i][1];
            assertThat(problemsOf(dir)).as(wrong[i][0]).isNotEmpty()
                .allSatisfy(problem -> assertThat(problem.file()).isEqualTo("assignments.ttl"))
                .anySatisfy(problem -> assertThat(problem.message()).contains(expected));
        }
        // 문법이 틀린 파일.
        Path broken = pack("s-assign-broken", rule("0001") + " .\n");
        Files.writeString(broken.resolve("assignments.ttl"), "이것은 Turtle 이 아니다", StandardCharsets.UTF_8);
        assertThat(problemsOf(broken)).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("Turtle"));
    }

    @Test
    void 표와_규칙이_맞지_않아_조용히_미배정이_될_곳을_경고로_알리고_적재는_한다() throws IOException {
        Path dir = pack("s-assign-warn",
                // 역할이 표에 없다 (오타).
                rule("0001") + " ; tabnit:assigneeRole \"점겸\" .\n"
                        // 표에 있는 역할.
                        + rule("0002") + " ; tabnit:assigneeRole \"점검\" ; tabnit:assigneeScopeProperty ex:name .\n"
                        // 앞에 빈칸이 있는 역할: 표의 "검토" 와 다른 역할이다.
                        + rule("0003") + " ; tabnit:assigneeRole \" 검토\" .\n" + rule("0004") + " .\n");
        assignments(dir, """
                ex:a1 a tabnit:Assignment ; tabnit:role "점검" ; tabnit:scopeValue "가 구역 " ; tabnit:assignee "user-ga" .
                ex:a2 a tabnit:Assignment ; tabnit:role "점검" ; tabnit:assignee "user-rest" .
                ex:a3 a tabnit:Assignment ; tabnit:role "검토" ; tabnit:assignee "user-review" .
                ex:a4 a tabnit:Assignment ; tabnit:role "안 쓰는 역할" ; tabnit:assignee "user-none" .
                """);

        PackLoadResult first = loader.load(dir, LOADED_AT);

        assertThat(first.outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        List<PackWarning> warnings = first.warnings().stream()
            // 담당자 배정의 경고만 본다: 표의 것과, 규칙의 역할에 대한 것.
            .filter(w -> w.file().equals("assignments.ttl") || w.message().contains("tabnit:assigneeRole"))
            .toList();
        // 규칙의 것이 규칙 번호 순으로 먼저, 표의 것이 줄의 이름 순으로 그 다음.
        assertThat(warnings).extracting(PackWarning::file, PackWarning::item)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("rules", "0001"), org.assertj.core.groups.Tuple.tuple("rules", "0003"),
                    org.assertj.core.groups.Tuple.tuple("rules", "0003"), org.assertj.core.groups.Tuple.tuple("assignments.ttl", "a1"),
                    org.assertj.core.groups.Tuple.tuple("assignments.ttl", "a3"),
                    org.assertj.core.groups.Tuple.tuple("assignments.ttl", "a4"));
        assertThat(warnings.get(0).message()).contains("점겸").contains("미배정");
        assertThat(warnings.get(1).message() + warnings.get(2).message()).contains("빈칸").contains("미배정");
        assertThat(warnings.get(3).message()).contains("빈칸").contains("가 구역");
        // 역할 "검토" 와 "안 쓰는 역할" 을 쓰는 규칙이 없다 (규칙 0003 의 역할은 " 검토" 다).
        assertThat(warnings.get(4).message()).contains("검토").contains("쓰는 규칙이 없습니다");
        assertThat(warnings.get(5).message()).contains("안 쓰는 역할");
        // 다시 읽어도 같은 경고가 같은 차례로 나온다.
        assertThat(loader.load(dir, LOADED_AT).warnings()).isEqualTo(first.warnings());

        // 맞는 표와 규칙에는 경고가 없다.
        Path fine = pack("s-assign-fine", rule("0001") + " ; tabnit:assigneeRole \"점검\" .\n");
        assignments(fine, "ex:a1 a tabnit:Assignment ; tabnit:role \"점검\" ; tabnit:assignee \"user-rest\" .\n");
        assertThat(loader.load(fine, LOADED_AT).warnings()).isEmpty();
    }

    private static void assignments(Path dir, String body) throws IOException {
        Files.writeString(dir.resolve("assignments.ttl"),
                PREFIXES + "@prefix ex: <urn:tabnit:pack:" + dir.getFileName() + ":> .\n" + body, StandardCharsets.UTF_8);
    }

    private static String rule(String no) {
        return RULE.formatted(no, no).stripTrailing();
    }

    private static String cond(String property, String operator, String rest) {
        return "; tabnit:condition [ tabnit:subject tabnit:ImpactTarget ; tabnit:property " + property + " ; tabnit:operator "
                + operator + " ; " + rest + " ]";
    }

    /**
     * 이 시험이 그 Pack 에 적을 버전. 내용을 고친 Pack 은 버전을 올려야 다시 적재된다 (D2 AD-458): 앞에 만든 것과 내용이
     * 다르면 하나 올리고, 같으면 그대로 둔다.
     */
    private String versionOf(String packId, String content) {
        if (!content.equals(lastContent.put(packId, content))) {
            lastVersion.merge(packId, 1, Integer::sum);
        }
        return String.valueOf(lastVersion.get(packId));
    }

    private final java.util.Map<String, String> lastContent = new java.util.HashMap<>();

    private final java.util.Map<String, Integer> lastVersion = new java.util.HashMap<>();

    private Path pack(String packId, String ruleBody) throws IOException {
        Path dir = Files.createTempDirectory(temp, "p").resolve(packId);
        Files.createDirectories(dir.resolve("mappings"));
        String ex = "@prefix ex: <urn:tabnit:pack:" + packId + ":> .\n";
        Files.writeString(dir.resolve("pack.ttl"), PREFIXES + "<urn:tabnit:pack:" + packId + ":> a tabnit:Pack ; tabnit:packId \""
                + packId + "\" ; rdfs:label \"이름표\" ; tabnit:packVersion \"" + versionOf(packId, ruleBody) + "\" ; tabnit:formatVersion 1 ; tabnit:defaultMaxDepth 1 .\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("ontology.ttl"), PREFIXES + ex + ONTOLOGY, StandardCharsets.UTF_8);
        // 제약 파일은 반드시 있어야 한다 (D2 AD-393). 제약이 없는 Pack 은 빈 파일을 둔다.
        Files.writeString(dir.resolve("constraints.ttl"), "", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("mappings/doc.ttl"), PREFIXES + ex + DOC_MAPPING, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("mappings/unit.ttl"), PREFIXES + ex + UNIT_MAPPING, StandardCharsets.UTF_8);
        rules(dir, ruleBody);
        return dir;
    }

    private static void rules(Path dir, String body) throws IOException {
        Files.createDirectories(dir.resolve("rules"));
        Files.writeString(dir.resolve("rules/rules.ttl"),
                PREFIXES + "@prefix ex: <urn:tabnit:pack:" + dir.getFileName() + ":> .\n" + body, StandardCharsets.UTF_8);
    }

    private List<PackProblem> problemsOf(Path dir) {
        PackInvalidException e = catchThrowableOfType(PackInvalidException.class, () -> loader.load(dir, LOADED_AT));
        assertThat(e).as("거부돼야 하는 Pack 이 적재됐다: " + dir).isNotNull();
        return e.problems();
    }
}
