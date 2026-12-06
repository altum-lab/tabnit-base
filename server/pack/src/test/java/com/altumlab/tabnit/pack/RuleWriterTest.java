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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 규칙을 규칙 파일의 글로 쓴다 (카드 B-38, D2 AD-566). 쓴 것을 다시 읽으면 같은 규칙이어야 한다: 화면에서 고친 규칙이
 * 파일로 적은 규칙과 같은 길로 읽힌다.
 */
class RuleWriterTest {

    private static final Instant AT = Instant.parse("2026-01-01T00:00:00Z");

    @TempDir
    Path temp;

    @ParameterizedTest
    @ValueSource(strings = { "test-mini", "manufacturing-safety", "retirement-pension" })
    void Pack_의_규칙을_쓴_것을_규칙_파일로_바꿔_다시_읽으면_같은_규칙이다(String packId) throws IOException {
        Path copy = copy(Path.of("../../packs", packId));
        PackReader.Result original = PackReader.read(copy, AT);
        assertThat(original.problems()).isEmpty();

        String text = RuleWriter.write(original.definition());
        replaceRules(copy, text);
        PackReader.Result again = PackReader.read(copy, AT);

        assertThat(again.problems()).isEmpty();
        assertThat(again.definition().rules()).isEqualTo(original.definition().rules());
        // 같은 규칙이면 같은 글이다.
        assertThat(RuleWriter.write(again.definition())).isEqualTo(text);
    }

    @Test
    void 규칙이_없으면_빈_규칙_파일을_쓰고_글자에_든_따옴표와_줄바꿈을_그대로_살린다() throws IOException {
        Path copy = copy(Path.of("../../packs/test-mini"));
        PackDefinition pack = PackReader.read(copy, AT).definition();
        RuleDefinition first = pack.rules().get(0);
        RuleDefinition odd = new RuleDefinition(first.ruleNo(), "이름에 \"따옴표\" 와 \\ 역슬래시", first.priority(),
                first.changeKinds(), first.appliesTo(), first.targetType(), first.conditions(), "첫 줄\n둘째 줄\t탭", first.dueInDays(),
                first.inputSources(), first.changedAttributes(), first.changedRelationTypes(), first.dueFromSubject(),
                first.dueFromAttribute(), false, first.assigneeRole(), first.assigneeScopeAttribute(), 0, 2);

        replaceRules(copy, RuleWriter.write(pack.packId(), List.of(odd), pack));
        PackReader.Result again = PackReader.read(copy, AT);
        assertThat(again.problems()).isEmpty();
        assertThat(again.definition().rules()).containsExactly(odd);

        // 되풀이의 창과 수는 함께 적는다: 하나만 적거나 범위를 벗어나면 읽지 않는다.
        String text = RuleWriter.write(pack.packId(), List.of(odd), pack);
        for (String wrong : List.of(text.replace("tabnit:repeatAtLeast 2", "tabnit:repeatAtLeast 1"),
                text.replace("    tabnit:repeatAtLeast 2 ;\n", ""), text.replace("tabnit:repeatWithinDays 0", "tabnit:repeatWithinDays 3651"))) {
            assertThat(wrong).isNotEqualTo(text);
            replaceRules(copy, wrong);
            assertThat(PackReader.read(copy, AT).problems()).isNotEmpty();
        }

        replaceRules(copy, RuleWriter.write(pack.packId(), List.of(), pack));
        PackReader.Result none = PackReader.read(copy, AT);
        assertThat(none.problems()).isEmpty();
        assertThat(none.definition().rules()).isEmpty();
    }

    private Path copy(Path source) throws IOException {
        Path target = Files.createTempDirectory(this.temp, "rw").resolve(source.getFileName().toString());
        try (Stream<Path> files = Files.walk(source)) {
            for (Path file : files.sorted().toList()) {
                Path to = target.resolve(source.relativize(file).toString());
                if (Files.isDirectory(file)) {
                    Files.createDirectories(to);
                }
                else {
                    Files.copy(file, to);
                }
            }
        }
        return target;
    }

    private static void replaceRules(Path pack, String text) throws IOException {
        Path rules = pack.resolve("rules");
        if (Files.isDirectory(rules)) {
            try (Stream<Path> files = Files.list(rules)) {
                for (Path file : files.toList()) {
                    Files.delete(file);
                }
            }
        }
        Files.createDirectories(rules);
        Files.writeString(rules.resolve(RuleWriter.FILE_NAME), text, StandardCharsets.UTF_8);
    }
}
