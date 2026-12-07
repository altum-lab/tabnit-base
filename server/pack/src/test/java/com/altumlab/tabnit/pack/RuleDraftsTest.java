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
 * 규칙의 작업 사본 (카드 B-38, D2 AD-566): 만들고, 규칙을 고치고, 검토를 청하고, 다른 사람이 승인하고, 배포한다.
 * 배포는 Pack 의 새 버전의 적재다: 적재 이력에 남고 그 적재로 되돌릴 수 있다. 서버의 Pack 폴더를 보지 않는다.
 *
 * <p>시험용 Pack 의 사본을 쓴다 (식별자만 바꾼다). 모든 이름과 값은 지어낸 것이다.
 */
class RuleDraftsTest {

    private static final Instant AT = Instant.parse("2026-03-01T00:00:00Z");

    private final PackLoader loader = new PackLoader(PackTestDatabase.dataSource());

    private final PackDefinitions definitions = new PackDefinitions(PackTestDatabase.dataSource());

    private final PackLoads loads = new PackLoads(PackTestDatabase.dataSource());

    private final RuleDrafts drafts = new RuleDrafts(PackTestDatabase.dataSource());

    @TempDir
    Path temp;

    @Test
    void 작업_사본을_만들어_규칙을_고치고_다른_사람이_승인하면_새_버전으로_배포되고_폴더가_없어도_된다() throws IOException {
        Path folder = load("rd-flow");
        PackDefinition before = definitions.find("rd-flow").orElseThrow();
        deleteAll(folder);

        RuleDraft created = drafts.create("rd-flow", "rd-author", AT);
        assertThat(created.status()).isEqualTo(RuleDraft.Status.DRAFT);
        assertThat(created.baseVersion()).isEqualTo(before.packVersion());
        assertThat(created.rules()).isEqualTo(before.rules());
        assertThat(created.changes()).isEmpty();

        // 고치기: 첫 규칙의 기한과 문구를 바꾼다. 더하기: 새 번호의 규칙. 끄기. 지우기.
        RuleDefinition first = before.rules().get(0);
        RuleDefinition edited = copy(first, first.ruleNo(), "고친 이름", first.dueInDays() + 7, true);
        drafts.saveRule("rd-flow", edited, "rd-author", AT.plusSeconds(1));
        RuleDefinition added = copy(first, "9001", "새 규칙", 3, true);
        drafts.saveRule("rd-flow", added, "rd-author", AT.plusSeconds(2));
        RuleDefinition second = before.rules().get(1);
        drafts.saveRule("rd-flow", copy(second, second.ruleNo(), second.label(), second.dueInDays(), false), "rd-author",
                AT.plusSeconds(3));
        RuleDefinition third = before.rules().get(2);
        RuleDraft draft = drafts.removeRule("rd-flow", third.ruleNo(), "rd-author", AT.plusSeconds(4));

        assertThat(draft.rules()).extracting(RuleDefinition::ruleNo).contains("9001").doesNotContain(third.ruleNo());
        assertThat(draft.changes()).extracting(RuleDraft.Change::kind, RuleDraft.Change::ruleNo, RuleDraft.Change::changedBy)
            .containsExactly(tuple(RuleDraft.ChangeKind.CHANGED, first.ruleNo(), "rd-author"),
                    tuple(RuleDraft.ChangeKind.ADDED, "9001", "rd-author"),
                    tuple(RuleDraft.ChangeKind.DISABLED, second.ruleNo(), "rd-author"),
                    tuple(RuleDraft.ChangeKind.REMOVED, third.ruleNo(), "rd-author"));
        // 적재된 정의는 그대로다: 작업 사본은 엔진이 보지 않는다.
        assertThat(definitions.find("rd-flow").orElseThrow()).isEqualTo(before);

        // 승인 전에는 배포하지 못한다. 쓴 사람은 스스로 승인하지 못한다.
        assertThatThrownBy(() -> drafts.deploy("rd-flow", AT.plusSeconds(5), null))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.NOT_APPROVED));
        drafts.submit("rd-flow", "현장 요청", "rd-author", AT.plusSeconds(6));
        assertThatThrownBy(() -> drafts.saveRule("rd-flow", edited, "rd-author", AT.plusSeconds(7)))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.NOT_EDITABLE));
        assertThatThrownBy(() -> drafts.decide("rd-flow", true, "", hashOf("rd-flow"), "rd-author", AT.plusSeconds(8)))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.SAME_PERSON));
        RuleDraft approved = drafts.decide("rd-flow", true, "확인했다", hashOf("rd-flow"), "rd-reviewer", AT.plusSeconds(9));
        assertThat(approved.status()).isEqualTo(RuleDraft.Status.APPROVED);
        assertThat(approved.decidedBy()).isEqualTo("rd-reviewer");

        // 저장하지 않고 본다: 다음 버전과 바뀌는 것의 수, 배포하면 될 정의.
        RuleDrafts.Preview preview = drafts.preview("rd-flow", AT.plusSeconds(10), null);
        assertThat(preview.check().outcome()).isEqualTo(PackLoadResult.Outcome.UPDATED);
        assertThat(preview.check().packVersion()).isEqualTo("1.0.1");
        assertThat(preview.definition().rules()).isEqualTo(draft.rules());
        assertThat(definitions.find("rd-flow").orElseThrow()).isEqualTo(before);

        PackLoadResult result = drafts.deploy("rd-flow", AT.plusSeconds(11), null);

        assertThat(result.outcome()).isEqualTo(PackLoadResult.Outcome.UPDATED);
        PackDefinition now = definitions.find("rd-flow").orElseThrow();
        assertThat(now.packVersion()).isEqualTo("1.0.1");
        assertThat(now.rules()).isEqualTo(draft.rules());
        // 규칙 말고는 그대로다.
        assertThat(now.entityTypes()).isEqualTo(before.entityTypes());
        assertThat(now.mappings()).isEqualTo(before.mappings());
        assertThat(now.constraints()).isEqualTo(before.constraints());
        // 적재 이력: 쓴 사람이 올린 사람, 승인한 사람이 따로 남는다. 보관되어 그 적재로 되돌릴 수 있다.
        PackLoad latest = loads.history("rd-flow", 0, 1).loads().get(0);
        assertThat(latest).extracting(PackLoad::seq, PackLoad::outcome, PackLoad::packVersion, PackLoad::previousVersion,
                PackLoad::loadedBy, PackLoad::approvedBy, PackLoad::archived)
            .containsExactly(2, PackLoadResult.Outcome.UPDATED, "1.0.1", before.packVersion(), "rd-author", "rd-reviewer", true);
        assertThat(latest.changeCount()).isPositive();
        // 배포하면 작업 사본은 없어진다.
        assertThat(drafts.find("rd-flow", AT.plusSeconds(12))).isEmpty();
        // 앞의 적재로 되돌리면 규칙이 처음의 것이다. 그 뒤의 작업 사본의 다음 버전은 가장 높았던 버전보다 높다.
        loader.rollback("rd-flow", 1, AT.plusSeconds(13), null, "rd-reviewer");
        assertThat(definitions.find("rd-flow").orElseThrow().rules()).isEqualTo(before.rules());
        drafts.create("rd-flow", "rd-author", AT.plusSeconds(14));
        drafts.saveRule("rd-flow", edited, "rd-author", AT.plusSeconds(15));
        assertThat(drafts.preview("rd-flow", AT.plusSeconds(16), null).check().packVersion()).isEqualTo("1.0.2");
    }

    @Test
    void 틀린_규칙은_어디가_틀렸는지_알리며_받지_않고_작업_사본은_그대로다() throws IOException {
        load("rd-invalid");
        RuleDraft created = drafts.create("rd-invalid", "rd-author", AT);
        RuleDefinition first = created.rules().get(0);
        // 없는 유형을 대상으로 한 규칙, 자릿수가 다른 번호.
        RuleDefinition unknownType = new RuleDefinition("9002", "이름", 1, first.changeKinds(), first.appliesTo(), "없는유형", List.of(),
                "문구", 1);
        assertThatThrownBy(() -> drafts.saveRule("rd-invalid", unknownType, "rd-author", AT.plusSeconds(1)))
            .isInstanceOfSatisfying(PackInvalidException.class, e -> {
                assertThat(e.problems()).isNotEmpty();
                assertThat(e.problems().toString()).contains("없는유형").doesNotContain("tabnit-pack-archive");
            });
        RuleDefinition otherWidth = copy(first, "90", "이름", 1, true);
        assertThatThrownBy(() -> drafts.saveRule("rd-invalid", otherWidth, "rd-author", AT.plusSeconds(2)))
            .isInstanceOf(PackInvalidException.class);
        assertThatThrownBy(() -> drafts.removeRule("rd-invalid", "없는번호", "rd-author", AT.plusSeconds(3)))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.RULE_NOT_FOUND));

        RuleDraft after = drafts.find("rd-invalid", AT.plusSeconds(4)).orElseThrow();
        assertThat(after.rules()).isEqualTo(created.rules());
        assertThat(after.changes()).isEmpty();
    }

    @Test
    void 작업_사본은_Pack_마다_하나이고_반려하면_다시_고치고_버리면_없어진다() throws IOException {
        load("rd-states");
        assertThat(drafts.find("rd-states", AT)).isEmpty();
        assertThatThrownBy(() -> drafts.create("rd-none", "rd-author", AT))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.NO_PACK));
        drafts.create("rd-states", "rd-author", AT);
        assertThatThrownBy(() -> drafts.create("rd-states", "rd-other", AT.plusSeconds(1)))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.EXISTS));
        // 바꾼 것이 없는 작업 사본은 검토를 청하지 못한다.
        assertThatThrownBy(() -> drafts.submit("rd-states", "", "rd-author", AT.plusSeconds(2)))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.NOTHING_CHANGED));
        RuleDefinition first = drafts.find("rd-states", AT).orElseThrow().rules().get(0);
        drafts.saveRule("rd-states", copy(first, first.ruleNo(), "고친 이름", 30, true), "rd-author", AT.plusSeconds(3));
        // 검토를 청하지 않은 것은 판정하지 못한다.
        assertThatThrownBy(() -> drafts.decide("rd-states", true, "", hashOf("rd-states"), "rd-reviewer", AT.plusSeconds(4)))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.NOT_IN_REVIEW));
        drafts.submit("rd-states", "봐 주세요", "rd-author", AT.plusSeconds(5));
        RuleDraft rejected = drafts.decide("rd-states", false, "기한이 길다", hashOf("rd-states"), "rd-reviewer", AT.plusSeconds(6));
        assertThat(rejected.status()).isEqualTo(RuleDraft.Status.REJECTED);
        assertThat(rejected.decisionComment()).isEqualTo("기한이 길다");
        // 반려된 것은 다시 고친다: 고치면 초안으로 돌아간다.
        RuleDraft again = drafts.saveRule("rd-states", copy(first, first.ruleNo(), "고친 이름", 10, true), "rd-author",
                AT.plusSeconds(7));
        assertThat(again.status()).isEqualTo(RuleDraft.Status.DRAFT);

        drafts.discard("rd-states");
        assertThat(drafts.find("rd-states", AT.plusSeconds(8))).isEmpty();
        assertThatThrownBy(() -> drafts.discard("rd-states"))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.NOT_FOUND));
    }

    @Test
    void 작업_사본을_만든_뒤에_Pack_이_다시_적재되면_배포하지_않는다() throws IOException {
        Path folder = load("rd-moved");
        drafts.create("rd-moved", "rd-author", AT);
        RuleDefinition first = drafts.find("rd-moved", AT).orElseThrow().rules().get(0);
        drafts.saveRule("rd-moved", copy(first, first.ruleNo(), "고친 이름", 30, true), "rd-author", AT.plusSeconds(1));
        drafts.submit("rd-moved", "", "rd-author", AT.plusSeconds(2));
        drafts.decide("rd-moved", true, "", hashOf("rd-moved"), "rd-reviewer", AT.plusSeconds(3));
        // 그 사이에 폴더로 새 버전이 적재됐다.
        Path packFile = folder.resolve("pack.ttl");
        Files.writeString(packFile, Files.readString(packFile, StandardCharsets.UTF_8)
            .replace("tabnit:packVersion \"1.0.0\"", "tabnit:packVersion \"2.0.0\"").replace("tabnit:defaultMaxDepth 3", "tabnit:defaultMaxDepth 4"),
                StandardCharsets.UTF_8);
        loader.load(folder, AT.plusSeconds(4), null, "rd-other");

        assertThatThrownBy(() -> drafts.deploy("rd-moved", AT.plusSeconds(5), null))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.PACK_CHANGED));
        assertThat(definitions.find("rd-moved").orElseThrow().packVersion()).isEqualTo("2.0.0");
    }

    @Test
    void 만든_사람이_아니어도_규칙을_고쳤거나_검토를_청한_사람은_승인하지_못하고_본_것과_다르면_판정을_받지_않는다() throws IOException {
        load("rd-authors");
        RuleDraft created = drafts.create("rd-authors", "rd-creator", AT);
        RuleDefinition first = created.rules().get(0);
        // 만든 사람이 아닌 사람이 고치고, 또 다른 사람이 검토를 청한다.
        drafts.saveRule("rd-authors", copy(first, first.ruleNo(), "고친 이름", 30, true), "rd-editor", AT.plusSeconds(1));
        RuleDraft submitted = drafts.submit("rd-authors", "", "rd-submitter", AT.plusSeconds(2));
        assertThat(submitted.submittedBy()).isEqualTo("rd-submitter");
        for (String author : List.of("rd-creator", "rd-editor", "rd-submitter")) {
            assertThatThrownBy(() -> drafts.decide("rd-authors", true, "", submitted.contentHash(), author, AT.plusSeconds(3)))
                .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                        e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.SAME_PERSON));
        }
        // 본 것의 지문이 지금의 것과 다르면 받지 않는다.
        assertThatThrownBy(() -> drafts.decide("rd-authors", true, "", created.contentHash(), "rd-reviewer", AT.plusSeconds(4)))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.PACK_CHANGED));
        assertThat(created.contentHash()).isNotEqualTo(submitted.contentHash());
        drafts.decide("rd-authors", true, "", submitted.contentHash(), "rd-reviewer", AT.plusSeconds(5));
        drafts.deploy("rd-authors", AT.plusSeconds(6), null);
        // 적재 이력의 올린 사람은 검토를 청한 사람이다.
        assertThat(loads.history("rd-authors", 0, 1).loads().get(0)).extracting(PackLoad::loadedBy, PackLoad::approvedBy)
            .containsExactly("rd-submitter", "rd-reviewer");
    }

    @Test
    void 결정표를_행의_규칙과_함께_넣고_고치고_지우며_배포하면_적재된_정의에_표가_있다() throws IOException {
        load("rd-tables");
        PackDefinition before = definitions.find("rd-tables").orElseThrow();
        // 0002 는 영향 대상의 분담률 >= 0.5 를 보는 규칙이다. 같은 열에 값만 다른 행을 하나 더 둔다.
        RuleDefinition second = before.rules().get(1);
        RuleCondition cell = second.conditions().get(0);
        DecisionTableDefinition.Column column = new DecisionTableDefinition.Column(cell.subject(), cell.linkedBy(),
                cell.attributeName(), cell.operator());
        RuleDefinition extra = new RuleDefinition("9001", "새 행", 2, second.changeKinds(), second.appliesTo(), second.targetType(),
                List.of(new RuleCondition(cell.subject(), null, cell.attributeName(), cell.operator(), List.of("0.9"))), "더 높은 분담률의 기관에 알린다",
                3);
        drafts.create("rd-tables", "rd-author", AT);

        RuleDraft saved = drafts.saveTable("rd-tables", grid(second, column, row(second), row(extra)), "rd-author",
                AT.plusSeconds(1));

        assertThat(saved.decisionTables()).extracting(DecisionTableDefinition::tableNo, DecisionTableDefinition::rowRuleNos)
            .containsExactly(tuple("T01", List.of(second.ruleNo(), "9001")));
        assertThat(saved.rules()).contains(extra);
        assertThat(saved.changes()).extracting(RuleDraft.Change::kind, RuleDraft.Change::ruleNo)
            .containsExactly(tuple(RuleDraft.ChangeKind.TABLE_SAVED, "T01"));
        // 행을 하나 빼면 그 규칙도 작업 사본에서 없어진다. 조건이 같은 두 행은 받지 않는다 (같은 행의 표).
        RuleDefinition same = new RuleDefinition("9002", "같은 조건", 2, second.changeKinds(), second.appliesTo(), second.targetType(),
                second.conditions(), "같은 조건의 행", 3);
        assertThatThrownBy(() -> drafts.saveTable("rd-tables", grid(second, column, row(second), row(same)), "rd-author",
                AT.plusSeconds(2)))
            .isInstanceOfSatisfying(PackInvalidException.class, e -> assertThat(e.problems().toString()).contains("조건이 같은 행"));
        RuleDraft shrunk;
        // 표에 없는 것 (걸리는 변동의 종류 따위)은 그 번호의 규칙의 것이 그대로다: 있던 규칙 0002 는 표에 넣어도 같은 규칙이다.
        assertThat(saved.rules()).contains(second);
        // 열로 적을 수 없는 조건이 든 규칙 (첫 규칙: 유형을 보는 조건)의 번호를 행으로 넣으면 조건을 잃게 되므로 받지 않는다.
        RuleDefinition typed = before.rules().get(0);
        assertThatThrownBy(() -> drafts.saveTable("rd-tables", grid(second, column, row(extra), row(typed)), "rd-author",
                AT.plusSeconds(2)))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.ROW_LOSES_CONDITIONS));
        shrunk = drafts.saveTable("rd-tables", grid(second, column, row(extra)), "rd-author", AT.plusSeconds(3));
        assertThat(shrunk.rules()).extracting(RuleDefinition::ruleNo).contains("9001").doesNotContain(second.ruleNo());
        // 행인 규칙은 규칙을 지우는 길로 지우지 못한다: 표에서 뺀다. 켜고 끄는 것은 된다.
        assertThatThrownBy(() -> drafts.removeRule("rd-tables", "9001", "rd-author", AT.plusSeconds(4)))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.RULE_IN_TABLE));
        assertThat(drafts.saveRule("rd-tables", copy(extra, "9001", extra.label(), extra.dueInDays(), false), "rd-author",
                AT.plusSeconds(4)).rules()).filteredOn(rule -> rule.ruleNo().equals("9001")).extracting(RuleDefinition::enabled)
            .containsExactly(false);
        shrunk = drafts.find("rd-tables", AT.plusSeconds(4)).orElseThrow();
        // 행인 규칙을 표에 맞지 않게 고치면 받지 않는다.
        assertThatThrownBy(() -> drafts.saveRule("rd-tables", copy(before.rules().get(0), "9001", "유형 조건이 든 규칙", 1, true),
                "rd-author", AT.plusSeconds(4))).isInstanceOf(PackInvalidException.class);

        drafts.submit("rd-tables", "", "rd-author", AT.plusSeconds(5));
        drafts.decide("rd-tables", true, "", hashOf("rd-tables"), "rd-reviewer", AT.plusSeconds(6));
        drafts.deploy("rd-tables", AT.plusSeconds(7), null);
        PackDefinition now = definitions.find("rd-tables").orElseThrow();
        assertThat(now.decisionTables()).isEqualTo(shrunk.decisionTables());
        assertThat(now.rules()).isEqualTo(shrunk.rules());
        // 다음 작업 사본은 그 표에서 시작한다. 표를 지우면 행의 규칙도 함께 지워진다.
        RuleDraft again = drafts.create("rd-tables", "rd-author", AT.plusSeconds(8));
        assertThat(again.decisionTables()).isEqualTo(now.decisionTables());
        RuleDraft removed = drafts.removeTable("rd-tables", "T01", "rd-author", AT.plusSeconds(9));
        assertThat(removed.decisionTables()).isEmpty();
        assertThat(removed.rules()).extracting(RuleDefinition::ruleNo).doesNotContain("9001");
        assertThatThrownBy(() -> drafts.removeTable("rd-tables", "T01", "rd-author", AT.plusSeconds(10)))
            .isInstanceOf(RuleDraftRejectedException.class);
    }

    @Test
    void 승인된_작업_사본을_섀도로_걸고_거두고_섀도에서_배포한다() throws IOException {
        load("rd-shadow");
        PackDefinition before = definitions.find("rd-shadow").orElseThrow();
        drafts.create("rd-shadow", "rd-author", AT);
        RuleDefinition first = before.rules().get(0);
        RuleDraft edited = drafts.saveRule("rd-shadow", copy(first, first.ruleNo(), first.label(), first.dueInDays(), false),
                "rd-author", AT.plusSeconds(1));
        // 승인 전에는 섀도로 걸지 못한다. 섀도가 없으면 섀도의 정의도 없다.
        assertThatThrownBy(() -> drafts.startShadow("rd-shadow", "rd-reviewer", AT.plusSeconds(2)))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.NOT_APPROVED));
        assertThat(drafts.shadow("rd-shadow", AT.plusSeconds(2))).isEmpty();
        assertThat(drafts.shadowHash("rd-shadow")).isEmpty();
        drafts.submit("rd-shadow", "", "rd-author", AT.plusSeconds(3));
        drafts.decide("rd-shadow", true, "", hashOf("rd-shadow"), "rd-reviewer", AT.plusSeconds(4));

        RuleDraft shadowed = drafts.startShadow("rd-shadow", "rd-reviewer", AT.plusSeconds(5));

        assertThat(shadowed.status()).isEqualTo(RuleDraft.Status.SHADOW);
        RuleDrafts.Shadow shadow = drafts.shadow("rd-shadow", AT.plusSeconds(6)).orElseThrow();
        assertThat(shadow.definition().rules()).isEqualTo(edited.rules());
        assertThat(shadow.contentHash()).isEqualTo(shadowed.contentHash());
        assertThat(drafts.shadowHash("rd-shadow")).contains(shadowed.contentHash());
        // 적재된 규칙은 그대로다. 섀도인 동안에는 고치지 못한다.
        assertThat(definitions.find("rd-shadow").orElseThrow()).isEqualTo(before);
        assertThatThrownBy(() -> drafts.saveRule("rd-shadow", first, "rd-author", AT.plusSeconds(7)))
            .isInstanceOfSatisfying(RuleDraftRejectedException.class,
                    e -> assertThat(e.reason()).isEqualTo(RuleDraftRejectedException.Reason.NOT_EDITABLE));
        // 거두면 승인된 상태로 돌아가고, 다시 걸어 그 상태에서 배포한다 (정식 전환).
        drafts.stopShadow("rd-shadow");
        assertThat(drafts.find("rd-shadow", AT.plusSeconds(8)).orElseThrow().status()).isEqualTo(RuleDraft.Status.APPROVED);
        assertThat(drafts.shadowStale("rd-shadow")).isFalse();
        assertThat(drafts.shadow("rd-shadow", AT.plusSeconds(8))).isEmpty();
        assertThatThrownBy(() -> drafts.stopShadow("rd-shadow")).isInstanceOf(RuleDraftRejectedException.class);
        drafts.startShadow("rd-shadow", "rd-reviewer", AT.plusSeconds(10));
        drafts.deploy("rd-shadow", AT.plusSeconds(11), null);
        assertThat(definitions.find("rd-shadow").orElseThrow().rules()).isEqualTo(edited.rules());
        assertThat(drafts.find("rd-shadow", AT.plusSeconds(12))).isEmpty();
    }

    /** 열 하나의 격자. 조치의 대상은 그 규칙의 것이다. */
    private static DecisionTableDraft grid(RuleDefinition like, DecisionTableDefinition.Column column, DecisionTableDraft.Row... rows) {
        return new DecisionTableDraft("T01", "분담률의 표", true, like.appliesTo(), like.targetType(), List.of(column), List.of(rows));
    }

    /** 규칙 하나를 행으로: 칸은 그 규칙의 첫 조건의 값이다 (조건이 없거나 값이 없으면 빈 칸). */
    private static DecisionTableDraft.Row row(RuleDefinition rule) {
        List<String> cell = rule.conditions().isEmpty() ? List.of() : rule.conditions().get(0).values();
        return new DecisionTableDraft.Row(rule.ruleNo(), rule.label(), rule.priority(), rule.enabled(), List.of(cell),
                rule.actionText(), rule.dueInDays());
    }

    private String hashOf(String packId) {
        return drafts.find(packId, AT).orElseThrow().contentHash();
    }

    private static RuleDefinition copy(RuleDefinition rule, String ruleNo, String label, int dueInDays, boolean enabled) {
        return new RuleDefinition(ruleNo, label, rule.priority(), rule.changeKinds(), rule.appliesTo(), rule.targetType(),
                rule.conditions(), rule.actionText(), dueInDays, rule.inputSources(), rule.changedAttributes(),
                rule.changedRelationTypes(), rule.dueFromSubject(), rule.dueFromAttribute(), enabled, rule.assigneeRole(),
                rule.assigneeScopeAttribute());
    }

    /** 시험용 Pack 의 사본을 그 식별자로 적재한다. */
    private Path load(String packId) throws IOException {
        Path source = Path.of("../../packs/test-mini");
        Path target = Files.createTempDirectory(this.temp, "rd").resolve(packId);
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
        loader.load(target, AT.minusSeconds(60), null, "rd-loader");
        return target;
    }

    private static void deleteAll(Path folder) throws IOException {
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }
}
