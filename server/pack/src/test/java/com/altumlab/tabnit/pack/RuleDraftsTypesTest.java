package com.altumlab.tabnit.pack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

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
 * 작업 사본에서 개체 유형과 관계 유형을 더하고 지운다 (카드 N-07). 더한 것은 지금의 검토, 승인, 사전 점검, 배포를 그대로
 * 지난다. 적재된 유형과 관계 유형은 지우지 못한다.
 *
 * <p>시험용 Pack 의 사본을 쓴다 (식별자만 바꾼다). 더하는 이름은 모두 지어낸 것이고, 있는 유형은 적재된 정의에서 읽어 쓴다.
 */
class RuleDraftsTypesTest {

    private static final Instant AT = Instant.parse("2026-03-01T00:00:00Z");

    private final PackLoader loader = new PackLoader(PackTestDatabase.dataSource());

    private final PackDefinitions definitions = new PackDefinitions(PackTestDatabase.dataSource());

    private final RuleDrafts drafts = new RuleDrafts(PackTestDatabase.dataSource());

    @TempDir
    Path temp;

    @Test
    void 유형과_관계_유형을_더하면_작업_사본의_정의에_보이고_기록에_종류가_남으며_적재된_정의는_그대로다() throws IOException {
        load("ty-add");
        PackDefinition before = definitions.find("ty-add").orElseThrow();
        String loadedType = before.entityTypes().get(0).name();
        drafts.create("ty-add", "ty-author", AT);

        drafts.addEntityType("ty-add", "새유형", "새 유형", List.of(), "ty-author", AT.plusSeconds(1));
        drafts.addEntityType("ty-add", "새하위", "새 하위 유형", List.of(loadedType), "ty-author", AT.plusSeconds(2));
        // 이 작업 사본에서 더한 유형을 출발로 쓴다.
        RuleDraft draft = drafts.addRelationType("ty-add", "새관계", "새 관계", "새유형", loadedType,
                PackImpactDirection.SOURCE_TO_TARGET, "ty-author", AT.plusSeconds(3));

        assertThat(draft.ontology().changed()).isTrue();
        assertThat(draft.ontology().entityTypes()).contains(new EntityTypeDefinition("새유형", "새 유형", List.of(), null),
                new EntityTypeDefinition("새하위", "새 하위 유형", List.of(loadedType), null));
        assertThat(draft.ontology().relationTypes()).contains(
                new RelationTypeDefinition("새관계", "새 관계", "새유형", loadedType, PackImpactDirection.SOURCE_TO_TARGET));
        // 있던 것은 그대로다.
        assertThat(draft.ontology().entityTypes()).containsAll(before.entityTypes());
        assertThat(draft.ontology().relationTypes()).containsAll(before.relationTypes());
        assertThat(draft.ontology().attributes()).isEqualTo(before.attributes());
        assertThat(draft.changes()).extracting(RuleDraft.Change::kind, RuleDraft.Change::ruleNo, RuleDraft.Change::label)
            .containsExactly(tuple(RuleDraft.ChangeKind.ENTITY_TYPE_ADDED, "새유형", "새 유형"),
                    tuple(RuleDraft.ChangeKind.ENTITY_TYPE_ADDED, "새하위", "새 하위 유형"),
                    tuple(RuleDraft.ChangeKind.RELATION_TYPE_ADDED, "새관계", "새 관계"));
        // 다시 읽어도 같다 (온톨로지의 글을 다시 읽은 것이다).
        assertThat(drafts.find("ty-add", AT.plusSeconds(4)).orElseThrow().ontology()).isEqualTo(draft.ontology());
        assertThat(definitions.find("ty-add").orElseThrow()).isEqualTo(before);
    }

    @Test
    void 받을_수_없는_유형은_까닭을_알리며_받지_않고_작업_사본은_그대로다() throws IOException {
        load("ty-bad");
        PackDefinition before = definitions.find("ty-bad").orElseThrow();
        String loadedType = before.entityTypes().get(0).name();
        String loadedRelation = before.relationTypes().get(0).name();
        String loadedAttribute = before.attributes().get(0).name();
        RuleDraft created = drafts.create("ty-bad", "ty-author", AT);

        // 빈 이름, 빈 이름표.
        assertNotEditable(() -> drafts.addEntityType("ty-bad", " ", "이름표", List.of(), "ty-author", AT.plusSeconds(1)));
        assertNotEditable(() -> drafts.addEntityType("ty-bad", "새유형", " ", List.of(), "ty-author", AT.plusSeconds(1)));
        // 주소에 쓸 수 없는 글자가 든 이름: 빈칸, 꺾쇠, 줄바꿈.
        for (String bad : List.of("새 유형", "새<유형", "새유형\n", "새%유형")) {
            assertNotEditable(() -> drafts.addEntityType("ty-bad", bad, "이름표", List.of(), "ty-author", AT.plusSeconds(1)));
            assertNotEditable(() -> drafts.addRelationType("ty-bad", bad, "이름표", loadedType, loadedType,
                    PackImpactDirection.NONE, "ty-author", AT.plusSeconds(1)));
        }
        // 상위 유형에 빈 이름.
        assertNotEditable(() -> drafts.addEntityType("ty-bad", "새유형", "이름표", List.of(""), "ty-author", AT.plusSeconds(1)));
        // 온톨로지의 이름은 한 공간이다: 유형, 관계 유형, 속성의 이름과 겹치면 받지 않는다.
        for (String taken : List.of(loadedType, loadedRelation, loadedAttribute)) {
            assertNotEditable(() -> drafts.addEntityType("ty-bad", taken, "이름표", List.of(), "ty-author", AT.plusSeconds(1)));
            assertNotEditable(() -> drafts.addRelationType("ty-bad", taken, "이름표", loadedType, loadedType,
                    PackImpactDirection.NONE, "ty-author", AT.plusSeconds(1)));
        }
        // 없는 상위 유형, 스스로를 상위 유형으로.
        assertNotEditable(() -> drafts.addEntityType("ty-bad", "새유형", "이름표", List.of("없는유형"), "ty-author", AT.plusSeconds(1)));
        assertNotEditable(() -> drafts.addEntityType("ty-bad", "새유형", "이름표", List.of("새유형"), "ty-author", AT.plusSeconds(1)));
        // 없는 출발 유형, 없는 도착 유형, 빈 이름.
        assertNotEditable(() -> drafts.addRelationType("ty-bad", "새관계", "이름표", "없는유형", loadedType,
                PackImpactDirection.BOTH, "ty-author", AT.plusSeconds(1)));
        assertNotEditable(() -> drafts.addRelationType("ty-bad", "새관계", "이름표", loadedType, "없는유형",
                PackImpactDirection.BOTH, "ty-author", AT.plusSeconds(1)));
        assertNotEditable(() -> drafts.addRelationType("ty-bad", "", "이름표", loadedType, loadedType,
                PackImpactDirection.BOTH, "ty-author", AT.plusSeconds(1)));

        RuleDraft after = drafts.find("ty-bad", AT.plusSeconds(2)).orElseThrow();
        assertThat(after.ontology().changed()).isFalse();
        assertThat(after.changes()).isEmpty();
        assertThat(after.contentHash()).isEqualTo(created.contentHash());
    }

    @Test
    void 이_작업_사본에서_더한_것만_지우고_적재된_것과_쓰이는_것은_지우지_못한다() throws IOException {
        load("ty-remove");
        PackDefinition before = definitions.find("ty-remove").orElseThrow();
        String loadedType = before.entityTypes().get(0).name();
        String loadedRelation = before.relationTypes().get(0).name();
        RuleDraft created = drafts.create("ty-remove", "ty-author", AT);
        drafts.addEntityType("ty-remove", "새유형", "새 유형", List.of(), "ty-author", AT.plusSeconds(1));
        drafts.addEntityType("ty-remove", "새하위", "새 하위 유형", List.of("새유형"), "ty-author", AT.plusSeconds(2));
        drafts.addRelationType("ty-remove", "새관계", "새 관계", loadedType, "새하위", PackImpactDirection.TARGET_TO_SOURCE,
                "ty-author", AT.plusSeconds(3));
        drafts.saveAttribute("ty-remove", "새속성", "새 속성", "새유형", ValueFormat.STRING, false, "ty-author", AT.plusSeconds(4));

        // 적재된 것, 없는 것.
        assertNotEditable(() -> drafts.removeEntityType("ty-remove", loadedType, "ty-author", AT.plusSeconds(5)));
        assertNotEditable(() -> drafts.removeRelationType("ty-remove", loadedRelation, "ty-author", AT.plusSeconds(5)));
        assertNotEditable(() -> drafts.removeEntityType("ty-remove", "없는유형", "ty-author", AT.plusSeconds(5)));
        assertNotEditable(() -> drafts.removeRelationType("ty-remove", "없는관계", "ty-author", AT.plusSeconds(5)));
        // 쓰이는 것: 하위 유형이 있는 유형, 관계 유형의 끝인 유형.
        assertNotEditable(() -> drafts.removeEntityType("ty-remove", "새유형", "ty-author", AT.plusSeconds(5)));
        assertNotEditable(() -> drafts.removeEntityType("ty-remove", "새하위", "ty-author", AT.plusSeconds(5)));

        // 쓰는 것부터 지우면 된다. 속성이 걸린 유형은 속성을 지운 뒤에 지운다.
        drafts.removeRelationType("ty-remove", "새관계", "ty-author", AT.plusSeconds(6));
        drafts.removeEntityType("ty-remove", "새하위", "ty-author", AT.plusSeconds(7));
        assertNotEditable(() -> drafts.removeEntityType("ty-remove", "새유형", "ty-author", AT.plusSeconds(8)));
        drafts.removeAttribute("ty-remove", "새속성", "ty-author", AT.plusSeconds(9));
        RuleDraft draft = drafts.removeEntityType("ty-remove", "새유형", "ty-author", AT.plusSeconds(10));

        // 다 지우면 적재된 정의와 같다: 고치지 않은 작업 사본으로 돌아간다.
        assertThat(draft.ontology().changed()).isFalse();
        assertThat(draft.contentHash()).isEqualTo(created.contentHash());
        assertThat(draft.changes()).extracting(RuleDraft.Change::kind, RuleDraft.Change::ruleNo)
            .endsWith(tuple(RuleDraft.ChangeKind.RELATION_TYPE_REMOVED, "새관계"),
                    tuple(RuleDraft.ChangeKind.ENTITY_TYPE_REMOVED, "새하위"),
                    tuple(RuleDraft.ChangeKind.ATTRIBUTE_REMOVED, "새속성"),
                    tuple(RuleDraft.ChangeKind.ENTITY_TYPE_REMOVED, "새유형"));
    }

    @Test
    void 더한_차례가_달라도_같은_정의면_지문이_같다() throws IOException {
        load("ty-order");
        String loadedType = definitions.find("ty-order").orElseThrow().entityTypes().get(0).name();
        drafts.create("ty-order", "ty-author", AT);
        drafts.addEntityType("ty-order", "가유형", "가 유형", List.of(), "ty-author", AT.plusSeconds(1));
        drafts.addEntityType("ty-order", "나유형", "나 유형", List.of(), "ty-author", AT.plusSeconds(2));
        drafts.addRelationType("ty-order", "가관계", "가 관계", "가유형", loadedType, PackImpactDirection.BOTH, "ty-author",
                AT.plusSeconds(3));
        RuleDraft first = drafts.addRelationType("ty-order", "나관계", "나 관계", "나유형", "가유형", PackImpactDirection.NONE,
                "ty-author", AT.plusSeconds(4));

        drafts.removeRelationType("ty-order", "가관계", "ty-author", AT.plusSeconds(5));
        drafts.removeRelationType("ty-order", "나관계", "ty-author", AT.plusSeconds(6));
        drafts.removeEntityType("ty-order", "가유형", "ty-author", AT.plusSeconds(7));
        drafts.removeEntityType("ty-order", "나유형", "ty-author", AT.plusSeconds(8));
        drafts.addEntityType("ty-order", "나유형", "나 유형", List.of(), "ty-author", AT.plusSeconds(9));
        drafts.addEntityType("ty-order", "가유형", "가 유형", List.of(), "ty-author", AT.plusSeconds(10));
        drafts.addRelationType("ty-order", "나관계", "나 관계", "나유형", "가유형", PackImpactDirection.NONE, "ty-author",
                AT.plusSeconds(11));
        RuleDraft second = drafts.addRelationType("ty-order", "가관계", "가 관계", "가유형", loadedType, PackImpactDirection.BOTH,
                "ty-author", AT.plusSeconds(12));

        assertThat(second.ontology()).isEqualTo(first.ontology());
        assertThat(second.contentHash()).isEqualTo(first.contentHash());
    }

    @Test
    void 더한_유형과_관계_유형은_승인과_사전_점검을_지나_새_버전의_정의에_들어간다() throws IOException {
        load("ty-deploy");
        PackDefinition before = definitions.find("ty-deploy").orElseThrow();
        String loadedType = before.entityTypes().get(0).name();
        drafts.create("ty-deploy", "ty-author", AT);
        drafts.addEntityType("ty-deploy", "새유형", "새 유형", List.of(), "ty-author", AT.plusSeconds(1));
        drafts.addRelationType("ty-deploy", "새관계", "새 관계", loadedType, "새유형", PackImpactDirection.SOURCE_TO_TARGET,
                "ty-author", AT.plusSeconds(2));
        // 더한 유형의 이름표는 지금의 이름표 고치기로 고친다.
        RuleDraft draft = drafts.saveLabel("ty-deploy", RuleDraft.Labeled.ENTITY_TYPE, "새유형", "고친 이름표", "ty-author",
                AT.plusSeconds(3));

        drafts.submit("ty-deploy", "유형을 더했다", "ty-author", AT.plusSeconds(4));
        drafts.decide("ty-deploy", true, "확인했다", draft.contentHash(), "ty-reviewer", AT.plusSeconds(5));
        RuleDrafts.Preview preview = drafts.preview("ty-deploy", AT.plusSeconds(6), null);
        assertThat(preview.check().outcome()).isEqualTo(PackLoadResult.Outcome.UPDATED);
        assertThat(definitions.find("ty-deploy").orElseThrow()).isEqualTo(before);

        PackLoadResult result = drafts.deploy("ty-deploy", AT.plusSeconds(7), null);

        assertThat(result.outcome()).isEqualTo(PackLoadResult.Outcome.UPDATED);
        PackDefinition now = definitions.find("ty-deploy").orElseThrow();
        assertThat(now.entityTypes()).contains(new EntityTypeDefinition("새유형", "고친 이름표", List.of(), null))
            .containsAll(before.entityTypes());
        assertThat(now.relationTypes())
            .contains(new RelationTypeDefinition("새관계", "새 관계", loadedType, "새유형", PackImpactDirection.SOURCE_TO_TARGET))
            .containsAll(before.relationTypes());
        // 유형과 관계 유형 말고는 그대로다.
        assertThat(now.attributes()).isEqualTo(before.attributes());
        assertThat(now.rules()).isEqualTo(before.rules());
        assertThat(now.mappings()).isEqualTo(before.mappings());
        assertThat(now.constraints()).isEqualTo(before.constraints());
        // 유형을 더한 배포는 앞의 적재로 되돌리지 못한다 (유형이 없어지는 되돌리기는 받지 않는다): 속성을 더한 배포와 같다.
        assertThatThrownBy(() -> loader.rollback("ty-deploy", 1, AT.plusSeconds(8), null, "ty-reviewer"))
            .isInstanceOf(PackChangeRejectedException.class);
        assertThat(definitions.find("ty-deploy").orElseThrow()).isEqualTo(now);
    }

    @Test
    void 상위_유형을_겹쳐_적어도_하나로_담고_출발과_도착이_같은_관계_유형과_긴_이름도_받는다() throws IOException {
        load("ty-edge");
        String loadedType = definitions.find("ty-edge").orElseThrow().entityTypes().get(0).name();
        drafts.create("ty-edge", "ty-author", AT);
        String longName = "긴".repeat(200);

        drafts.addEntityType("ty-edge", longName, "긴 이름의 유형", List.of(loadedType, loadedType), "ty-author", AT.plusSeconds(1));
        RuleDraft draft = drafts.addRelationType("ty-edge", "스스로", "스스로 잇는 관계", longName, longName, PackImpactDirection.BOTH,
                "ty-author", AT.plusSeconds(2));

        assertThat(draft.ontology().entityTypes()).contains(new EntityTypeDefinition(longName, "긴 이름의 유형", List.of(loadedType), null));
        assertThat(draft.ontology().relationTypes())
            .contains(new RelationTypeDefinition("스스로", "스스로 잇는 관계", longName, longName, PackImpactDirection.BOTH));
    }

    @Test
    void 작업_사본의_규칙이_쓰는_관계_유형은_지우지_못하고_작업_사본은_그대로다() throws IOException {
        load("ty-used");
        PackDefinition before = definitions.find("ty-used").orElseThrow();
        String loadedType = before.entityTypes().get(0).name();
        drafts.create("ty-used", "ty-author", AT);
        drafts.addRelationType("ty-used", "새관계", "새 관계", loadedType, loadedType, PackImpactDirection.NONE, "ty-author",
                AT.plusSeconds(1));
        // 더한 관계 유형이 바뀌었을 때 걸리는 규칙을 넣는다.
        RuleDefinition like = before.rules().get(0);
        RuleDefinition uses = new RuleDefinition("9001", "새 관계를 보는 규칙", like.priority(), like.changeKinds(), like.appliesTo(),
                like.targetType(), like.conditions(), like.actionText(), like.dueInDays(), like.inputSources(), List.of(),
                List.of("새관계"), like.dueFromSubject(), like.dueFromAttribute(), true, like.assigneeRole(),
                like.assigneeScopeAttribute());
        RuleDraft saved = drafts.saveRule("ty-used", uses, "ty-author", AT.plusSeconds(2));

        assertThatThrownBy(() -> drafts.removeRelationType("ty-used", "새관계", "ty-author", AT.plusSeconds(3)))
            .isInstanceOf(PackInvalidException.class);
        RuleDraft after = drafts.find("ty-used", AT.plusSeconds(4)).orElseThrow();
        assertThat(after.contentHash()).isEqualTo(saved.contentHash());
        assertThat(after.changes()).hasSize(2);
        // 규칙을 지운 뒤에는 지운다.
        drafts.removeRule("ty-used", "9001", "ty-author", AT.plusSeconds(5));
        assertThat(drafts.removeRelationType("ty-used", "새관계", "ty-author", AT.plusSeconds(6)).ontology().changed()).isFalse();
    }

    private static void assertNotEditable(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(RuleDraftRejectedException.class,
                e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.DEFINITION_NOT_EDITABLE));
    }

    /** 시험용 Pack 의 사본을 그 식별자로 적재한다. */
    private void load(String packId) throws IOException {
        Path source = Path.of("../../packs/test-mini");
        Path target = Files.createTempDirectory(this.temp, "ty").resolve(packId);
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
        loader.load(target, AT.minusSeconds(60), null, "ty-loader");
    }
}
