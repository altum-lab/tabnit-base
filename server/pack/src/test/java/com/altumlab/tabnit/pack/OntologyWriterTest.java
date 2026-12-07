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
 * 카드 B-47 (D2 AD-582): 정의에서 다시 쓴 온톨로지 파일을 읽으면 같은 정의가 된다. 화면에서 정의를 고친 작업 사본은 이
 * 글로 배포된다: 쓰다가 잃거나 달라지는 것이 있으면 안 된다. 저장소 없이 돈다.
 */
class OntologyWriterTest {

    private static final Instant AT = Instant.parse("2026-07-01T00:00:00Z");

    @TempDir
    Path temp;

    @Test
    void 저장소의_Pack_셋의_온톨로지를_다시_써서_읽으면_같은_정의다() throws IOException {
        for (String packId : List.of("test-mini", "manufacturing-safety", "retirement-pension")) {
            Path copy = copy(Path.of("../../packs").resolve(packId), packId);
            PackReader.Result before = PackReader.read(copy, AT);
            assertThat(before.problems()).as(packId).isEmpty();

            String written = OntologyWriter.write(before.definition());
            Files.writeString(copy.resolve("ontology.ttl"), written, StandardCharsets.UTF_8);
            PackReader.Result after = PackReader.read(copy, AT);

            assertThat(after.problems()).as(packId).isEmpty();
            assertThat(after.definition()).as(packId).isEqualTo(before.definition());
            // 같은 정의면 같은 글이다.
            assertThat(OntologyWriter.write(after.definition())).as(packId).isEqualTo(written);
        }
    }

    @Test
    void 이름표의_글자와_언어를_적은_이름표와_선택_항목을_잃지_않는다() throws IOException {
        Path copy = copy(Path.of("../../packs/test-mini"), "test-mini");
        PackDefinition base = PackReader.read(copy, AT).definition();
        List<AttributeDefinition> attributes = new java.util.ArrayList<>(base.attributes());
        String type = base.entityTypes().get(0).name();
        // 따옴표, 역빗금, 줄바꿈이 든 이름표와 가릴 속성, 한글의 이름.
        attributes.add(new AttributeDefinition("지어낸-속성", "따옴표 \" 와 역빗금 \\ 와\n줄바꿈", type, ValueFormat.DATE, null, true));
        List<LocalizedLabel> localized = new java.util.ArrayList<>(base.localizedLabels());
        localized.add(new LocalizedLabel("지어낸-속성", "en", "Made-up \"attribute\""));
        localized.add(new LocalizedLabel(type, "en-us", "Made-up type"));

        Files.writeString(copy.resolve("ontology.ttl"),
                OntologyWriter.write("test-mini", base.entityTypes(), base.relationTypes(), attributes, localized), StandardCharsets.UTF_8);
        PackReader.Result read = PackReader.read(copy, AT);

        assertThat(read.problems()).isEmpty();
        assertThat(read.definition().attributes()).containsExactlyInAnyOrderElementsOf(attributes);
        assertThat(read.definition().localizedLabels()).containsExactlyInAnyOrderElementsOf(localized);
        assertThat(read.definition().sensitiveAttributes()).containsExactly("지어낸-속성");
    }

    private Path copy(Path source, String packId) throws IOException {
        Path target = this.temp.resolve(String.valueOf(System.nanoTime())).resolve(packId);
        try (Stream<Path> files = Files.walk(source)) {
            for (Path file : files.toList()) {
                Path to = target.resolve(source.relativize(file).toString());
                if (Files.isDirectory(file)) {
                    Files.createDirectories(to);
                }
                else if (!source.relativize(file).toString().startsWith("questions") && !source.relativize(file).toString().startsWith("data")) {
                    Files.createDirectories(to.getParent());
                    Files.copy(file, to);
                }
            }
        }
        return target;
    }
}
