package com.altumlab.tabnit.pack;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 결정표 (카드 B-40, D2 AD-568, D6 8절 "결정표"): 표는 규칙을 묶는 틀이다. 행은 규칙 하나를 가리키고 그 규칙의 조건은
 * 표의 열에 든다. 시험용 Pack 의 사본에 결정표의 파일을 더해 본다. 모든 이름과 값은 지어낸 것이다.
 */
class DecisionTableTest {

    private static final Instant AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final String HEAD = """
            @prefix rdfs:   <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix tabnit: <urn:tabnit:vocab:> .
            @prefix ex:     <urn:tabnit:pack:%s:> .
            """;

    /** 분담률을 보는 열 하나, 행 하나 (규칙 0002: 분담률이 0.5 이상인 협력기관). */
    private static final String TABLE = """
            ex:표-하나 a tabnit:DecisionTable ;
                tabnit:tableNo "T01" ;
                rdfs:label "분담률에 따른 안내" ;
                tabnit:uniqueRows true ;
                tabnit:column [ tabnit:position 1 ; tabnit:subject tabnit:ImpactTarget ; tabnit:property ex:분담률 ;
                                tabnit:operator tabnit:GreaterThanOrEqual ] ;
                tabnit:row [ tabnit:position 1 ; tabnit:ruleNo "0002" ] .
            """;

    private final PackLoader loader = new PackLoader(PackTestDatabase.dataSource());

    private final PackDefinitions definitions = new PackDefinitions(PackTestDatabase.dataSource());

    private final PackLoads loads = new PackLoads(PackTestDatabase.dataSource());

    @TempDir
    Path temp;

    @Test
    void 결정표를_읽어_저장하고_다시_읽으면_같고_적재_이력과_보관에_담긴다() throws IOException {
        Path pack = copy("dt-basic", TABLE);
        PackReader.Result read = PackReader.read(pack, AT);
        assertThat(read.problems()).isEmpty();
        assertThat(read.definition().decisionTables()).containsExactly(new DecisionTableDefinition("T01", "분담률에 따른 안내", true,
                List.of(new DecisionTableDefinition.Column(RuleSubject.IMPACT_TARGET, null, "분담률",
                        RuleOperator.GREATER_THAN_OR_EQUAL)),
                List.of("0002")));

        loader.load(pack, AT, null, "dt-loader");

        PackDefinition stored = definitions.find("dt-basic").orElseThrow();
        assertThat(stored.decisionTables()).isEqualTo(read.definition().decisionTables());
        assertThat(stored.rules()).isEqualTo(read.definition().rules());
        // 표를 고쳐 버전을 올려 다시 적재하면 적재 이력에 결정표가 바뀐 것으로 남는다. 앞의 적재로 되돌리면 표도 돌아온다.
        Files.writeString(pack.resolve("decision-tables.ttl"),
                HEAD.formatted("dt-basic") + TABLE.replace("분담률에 따른 안내", "고친 이름"), StandardCharsets.UTF_8);
        Path packFile = pack.resolve("pack.ttl");
        Files.writeString(packFile, Files.readString(packFile).replace("tabnit:packVersion \"1.0.0\"", "tabnit:packVersion \"1.1.0\""));
        loader.load(pack, AT.plusSeconds(1), null, "dt-loader");
        assertThat(definitions.find("dt-basic").orElseThrow().decisionTables().get(0).label()).isEqualTo("고친 이름");
        assertThat(loads.changes("dt-basic", 2, 0, 50).changes()).extracting(PackLoadChange::kind, PackLoadChange::name)
            .containsExactly(org.assertj.core.api.Assertions.tuple(PackItemKind.DECISION_TABLE, "T01"));
        loader.rollback("dt-basic", 1, AT.plusSeconds(2), null, "dt-loader");
        assertThat(definitions.find("dt-basic").orElseThrow().decisionTables()).isEqualTo(read.definition().decisionTables());
    }

    @Test
    void 결정표의_파일이_없는_Pack_은_표가_없다() throws IOException {
        assertThat(PackReader.read(copy("dt-none", null), AT).definition().decisionTables()).isEmpty();
    }

    @Test
    void 표에_맞지_않는_것은_어느_표의_무엇이_틀렸는지_알리며_읽지_않는다() throws IOException {
        // 없는 규칙, 열에 없는 조건이 든 규칙 (0001), 빠진 자리, 모르는 문장, 없는 속성, 값이 있는지를 보는 열.
        assertThat(problems("dt-missing-rule", TABLE.replace("\"0002\"", "\"0999\""))).anyMatch(m -> m.contains("0999"));
        assertThat(problems("dt-other-condition", TABLE.replace("\"0002\"", "\"0001\""))).anyMatch(m -> m.contains("열에 없는 조건"));
        assertThat(problems("dt-gap", TABLE.replace("tabnit:row [ tabnit:position 1", "tabnit:row [ tabnit:position 2")))
            .anyMatch(m -> m.contains("1 부터 빠짐없이"));
        assertThat(problems("dt-unknown", TABLE.replace("tabnit:uniqueRows true", "tabnit:hitPolicy \"first\"")))
            .anyMatch(m -> m.contains("D6 에 없는 문장"));
        assertThat(problems("dt-attribute", TABLE.replace("ex:분담률", "ex:없는속성"))).anyMatch(m -> m.contains("없는속성"));
        assertThat(problems("dt-presence", TABLE.replace("tabnit:GreaterThanOrEqual", "tabnit:HasValue")))
            .anyMatch(m -> m.contains("값이 있는지를 보는 비교"));
        // 한 규칙이 두 표에: 같은 표를 번호만 바꿔 한 번 더 적는다.
        assertThat(problems("dt-twice", TABLE + TABLE.replace("ex:표-하나", "ex:표-둘").replace("\"T01\"", "\"T02\"")))
            .anyMatch(m -> m.contains("규칙 하나는 행 하나"));
        // 같은 열을 두 번: 어느 열이 어느 열과 같은지를 자리의 차례로 알린다.
        assertThat(problems("dt-same-column", TABLE.replace("tabnit:row [", """
                tabnit:column [ tabnit:position 2 ; tabnit:subject tabnit:ImpactTarget ; tabnit:property ex:분담률 ;
                                tabnit:operator tabnit:GreaterThanOrEqual ] ;
                    tabnit:row ["""))).anyMatch(m -> m.contains("열 2 이(가) 열 1 와(과) 같습니다"));
        // 번호가 같은 두 표.
        assertThat(problems("dt-same-no", TABLE + TABLE.replace("ex:표-하나", "ex:표-둘"))).isNotEmpty();
        // 문제의 차례는 읽을 때마다 같다.
        assertThat(problems("dt-twice", TABLE + TABLE.replace("ex:표-하나", "ex:표-둘").replace("\"T01\"", "\"T02\"")))
            .isEqualTo(problems("dt-twice", TABLE + TABLE.replace("ex:표-하나", "ex:표-둘").replace("\"T01\"", "\"T02\"")));
    }

    private List<String> problems(String packId, String tables) throws IOException {
        PackReader.Result read = PackReader.read(copy(packId, tables), AT);
        assertThat(read.definition()).isNull();
        assertThat(read.problems()).allMatch(problem -> problem.file().equals("decision-tables.ttl"));
        return read.problems().stream().map(PackProblem::message).toList();
    }

    private Path copy(String packId, String tables) throws IOException {
        Path source = Path.of("../../packs/test-mini");
        Path target = Files.createTempDirectory(this.temp, "dt").resolve(packId);
        try (Stream<Path> files = Files.walk(source)) {
            for (Path file : files.sorted().toList()) {
                Path to = target.resolve(source.relativize(file).toString());
                if (Files.isDirectory(file)) {
                    Files.createDirectories(to);
                }
                else if (file.toString().endsWith(".ttl")) {
                    Files.writeString(to, Files.readString(file, StandardCharsets.UTF_8).replace("test-mini", packId),
                            StandardCharsets.UTF_8);
                }
                else {
                    Files.copy(file, to);
                }
            }
        }
        if (tables != null) {
            Files.writeString(target.resolve("decision-tables.ttl"), HEAD.formatted(packId) + tables, StandardCharsets.UTF_8);
        }
        return target;
    }
}
