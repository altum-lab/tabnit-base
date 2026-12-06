package com.altumlab.tabnit.pack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-30: 두 정의를 견줘 무엇이 무엇에서 무엇으로 바뀌었는지를 낸다 (D2 AD-458). 저장소를 쓰지 않는 일반 시험이다.
 * 유형, 역할, 아이디는 지어낸 것이다. 규칙과 매핑이 바뀐 경우는 시험용 Pack 의 사본을 고쳐 읽어 본다.
 */
class PackItemsTest {

    private static final Instant AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final Path SOURCE = Path.of("../../packs/test-mini");

    @TempDir
    Path temp;

    private static PackDefinition pack(List<EntityTypeDefinition> types, List<LocalizedLabel> labels, String constraints,
            List<AssignmentDefinition> assignments) {
        return new PackDefinition("p-items", "이름표", 2, AT, types, List.of(), List.of(), labels, List.of(), List.of(),
                constraints, assignments);
    }

    private static EntityTypeDefinition type(String name, String... parents) {
        return new EntityTypeDefinition(name, "이름표 " + name, List.of(parents), null);
    }

    @Test
    void 같은_정의는_바뀐_것이_없고_적재한_때와_버전은_견주지_않는다() {
        PackDefinition one = pack(List.of(type("A")), List.of(), "", List.of());
        PackDefinition later = new PackDefinition("p-items", "이름표", 2, AT.plusSeconds(60), List.of(type("A")), List.of(),
                List.of(), List.of(), List.of(), List.of(), "", List.of(), "9.9", PackFormat.SUPPORTED);

        assertThat(PackItems.diff(one, later)).isEmpty();
        assertThat(one.sameContentAs(later)).isTrue();
    }

    @Test
    void 글자의_목록은_값에_쉼표가_있어도_바뀐_것을_놓치지_않는다() {
        // 하나였던 값 "A, B" 를 둘 "A", "B" 로 나눴다: 이어 적으면 같은 글자가 된다.
        PackDefinition before = pack(List.of(type("A"), type("B"), type("C", "A, B")), List.of(), "", List.of());
        PackDefinition after = pack(List.of(type("A"), type("B"), type("C", "A", "B")), List.of(), "", List.of());
        assertThat(before.sameContentAs(after)).isFalse();

        List<PackLoadChange> changes = PackItems.diff(before, after);

        assertThat(changes).isNotEmpty().allSatisfy(change -> {
            assertThat(change.kind()).isEqualTo(PackItemKind.ENTITY_TYPE);
            assertThat(change.name()).isEqualTo("C");
            assertThat(change.field()).startsWith("parents");
        });
        // 쉼표가 없는 목록은 값 하나로 보인다.
        assertThat(PackItems.diff(pack(List.of(type("A"), type("B"), type("C", "A")), List.of(), "", List.of()), after))
            .extracting(PackLoadChange::field, PackLoadChange::before, PackLoadChange::after)
            .containsExactly(tuple("parents", "A", "A, B"));
    }

    @Test
    void 보이는_이름이_겹치는_배정_표의_두_줄을_따로_견준다() {
        // 역할 "안전 / 보건" 의 그 밖의 줄과, 역할 "안전" 의 범위 값 "보건" 의 줄은 보이는 이름이 같다.
        List<AssignmentDefinition> first = List.of(new AssignmentDefinition("안전", "보건", "u-two"),
                new AssignmentDefinition("안전 / 보건", null, "u-one"));
        List<AssignmentDefinition> second = List.of(new AssignmentDefinition("안전", "보건", "u-three"),
                new AssignmentDefinition("안전 / 보건", null, "u-one"));

        List<PackLoadChange> changes = PackItems.diff(pack(List.of(type("A")), List.of(), "", first),
                pack(List.of(type("A")), List.of(), "", second));

        assertThat(changes).extracting(PackLoadChange::kind, PackLoadChange::name, PackLoadChange::change,
                PackLoadChange::field, PackLoadChange::before, PackLoadChange::after)
            .containsExactly(tuple(PackItemKind.ASSIGNMENT, "안전 / 보건", PackLoadChange.Kind.CHANGED, "assignee", "u-two",
                    "u-three"));
        // 한 줄을 빼면 뺀 줄이 그 값과 함께 남는다.
        assertThat(PackItems.diff(pack(List.of(type("A")), List.of(), "", first),
                pack(List.of(type("A")), List.of(), "", first.subList(0, 1))))
            .extracting(PackLoadChange::change, PackLoadChange::before, PackLoadChange::after)
            .containsExactly(tuple(PackLoadChange.Kind.REMOVED, "assignee=u-one", null));
    }

    @Test
    void 언어별_이름표와_제약의_글이_바뀐_것이_남고_줄의_차례가_정해져_있다() {
        PackDefinition before = pack(List.of(type("A")), List.of(new LocalizedLabel("A", "en", "A")), "", List.of());
        PackDefinition after = pack(List.of(type("A")),
                List.of(new LocalizedLabel("A", "en", "Alpha"), new LocalizedLabel("A", "ja", "エー")), "제약의 글", List.of());

        List<PackLoadChange> changes = PackItems.diff(before, after);

        assertThat(changes).extracting(PackLoadChange::position, PackLoadChange::kind, PackLoadChange::name,
                PackLoadChange::change, PackLoadChange::field, PackLoadChange::before, PackLoadChange::after)
            .containsExactly(
                    tuple(1, PackItemKind.LOCALIZED_LABEL, "A@en", PackLoadChange.Kind.CHANGED, "label", "A", "Alpha"),
                    tuple(2, PackItemKind.LOCALIZED_LABEL, "A@ja", PackLoadChange.Kind.ADDED, null, null, "label=エー"),
                    tuple(3, PackItemKind.CONSTRAINTS, "constraints.ttl", PackLoadChange.Kind.ADDED, null, null,
                            "text=제약의 글"));
        // 두 번 견줘도 같다.
        assertThat(PackItems.diff(before, after)).isEqualTo(changes);
    }

    @Test
    void 규칙의_기한과_조건과_매핑의_열이_바뀐_것이_값의_이름과_앞뒤_값으로_남는다() throws IOException {
        PackDefinition before = read("one", text -> text);
        PackDefinition after = read("two", text -> text.replace("tabnit:dueInDays 14 .", "tabnit:dueInDays 21 .")
            .replace("tabnit:value 0.5", "tabnit:value 0.7")
            .replace("( \"지침번호\" \"제목\" \"점검주기일\" )", "( \"지침번호\" \"제목\" )"));
        assertThat(before.sameContentAs(after)).isFalse();

        List<PackLoadChange> changes = PackItems.diff(before, after);

        assertThat(changes).extracting(PackLoadChange::kind).containsOnly(PackItemKind.MAPPING, PackItemKind.RULE);
        assertThat(changes).anySatisfy(change -> {
            assertThat(change.kind()).isEqualTo(PackItemKind.MAPPING);
            assertThat(change.name()).isEqualTo("guideline");
            assertThat(change.field()).isEqualTo("requiredColumns");
            assertThat(change.before()).isEqualTo("지침번호, 제목, 점검주기일");
            assertThat(change.after()).isEqualTo("지침번호, 제목");
        });
        assertThat(changes).anySatisfy(change -> {
            assertThat(change.kind()).isEqualTo(PackItemKind.RULE);
            assertThat(change.field()).isEqualTo("dueInDays");
            assertThat(change.before()).isEqualTo("14");
            assertThat(change.after()).isEqualTo("21");
        });
        // 안쪽의 값은 "목록[차례].이름" 으로 적는다.
        assertThat(changes).anySatisfy(change -> {
            assertThat(change.kind()).isEqualTo(PackItemKind.RULE);
            assertThat(change.field()).matches("conditions\\[[0-9]+\\]\\.[A-Za-z]+(\\[[0-9]+\\])?");
            assertThat(change.before()).contains("0.5");
            assertThat(change.after()).contains("0.7");
        });
        // 예시 Pack 을 그대로 두 번 읽으면 바뀐 것이 없다.
        assertThat(PackItems.diff(before, read("three", text -> text))).isEmpty();
    }

    @Test
    void 정의에_값이_더해지면_견주는_곳도_함께_고치게_이_시험이_알린다() {
        // PackItems.items 가 펼치는 것과 PackDefinition.sameContentAs 가 견주는 것이 같아야 한다. 정의에 값을 더했으면
        // 둘을 고친 뒤 이 목록에 더한다: 빠뜨리면 바뀐 것이 적재 이력에 남지 않는다.
        assertThat(Arrays.stream(PackDefinition.class.getRecordComponents()).map(component -> component.getName()))
            .containsExactly("packId", "label", "defaultMaxDepth", "loadedAt", "entityTypes", "relationTypes", "attributes",
                    "localizedLabels", "mappings", "rules", "constraints", "assignments", "packVersion", "formatVersion",
                    "decisionTables");
    }

    @Test
    void 규칙을_모두_켠_정의는_버전과_형식이_그대로다() {
        PackDefinition versioned = new PackDefinition("p-items", "이름표", 2, AT, List.of(type("A")), List.of(), List.of(),
                List.of(), List.of(), List.of(), "", List.of(), "2.3", PackFormat.SUPPORTED);

        assertThat(versioned.withAllRulesEnabled().packVersion()).isEqualTo("2.3");
        assertThat(versioned.withAllRulesEnabled()).isEqualTo(versioned);
    }

    /** 시험용 Pack 의 사본을 고쳐 읽는다. 적재하지 않는다. */
    private PackDefinition read(String folder, UnaryOperator<String> change) throws IOException {
        Path copy = temp.resolve(folder).resolve("p-copy");
        try (Stream<Path> files = Files.walk(SOURCE)) {
            for (Path source : files.toList()) {
                Path target = copy.resolve(SOURCE.relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                }
                else if (source.toString().endsWith(".ttl")) {
                    Files.writeString(target,
                            change.apply(Files.readString(source, StandardCharsets.UTF_8)).replace("test-mini", "p-copy"),
                            StandardCharsets.UTF_8);
                }
            }
        }
        PackReader.Result result = PackReader.read(copy, AT);
        assertThat(result.problems()).isEmpty();
        return result.definition();
    }

    // ── D-41: 지도를 묶는 속성 (손으로 만든 정의) ────────────────────────────────────

    @Test
    void 손으로_만든_정의에서_단계가_비거나_같은_단계의_속성이_여럿이어도_정해진_답을_준다() {
        List<AttributeDefinition> attributes = List.of(
                new AttributeDefinition("zeta", "가", "Top", ValueFormat.STRING, 1),
                new AttributeDefinition("alpha", "나", "Top", ValueFormat.STRING, 1),
                new AttributeDefinition("deep", "다", "Low", ValueFormat.STRING, 3),
                new AttributeDefinition("plain", "라", "Low", ValueFormat.STRING));
        PackDefinition found = new PackDefinition("p-groups", "이름표", 2, AT, List.of(type("Top"), type("Low", "Top"), type("Other")),
                List.of(), attributes, List.of(), List.of(), List.of(), "", List.of());

        assertThat(found.mapGroupLevels()).isEqualTo(3);
        // 같은 단계에 둘이면 이름의 글자 코드 순으로 앞의 것. 빈 단계는 null 이다.
        assertThat(found.mapGroupAttributesOf("Top")).containsExactly("alpha", null, null);
        assertThat(found.mapGroupAttributesOf("Low")).containsExactly("alpha", null, "deep");
        assertThat(found.mapGroupAttributesOf("Other")).containsExactly(null, null, null);
        assertThat(found.mapGroupAttributesOf("없는유형")).containsExactly(null, null, null);
    }

    @Test
    void 단계의_범위를_벗어난_값은_속성의_정의에_담지_못한다() {
        for (int level : new int[] { 0, -1, 4 }) {
            org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> new AttributeDefinition("a", "가", "Top", ValueFormat.STRING, level))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("1 부터 3");
        }
    }
}
