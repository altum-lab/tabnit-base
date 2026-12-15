package com.altumlab.tabnit.verify;

import static org.assertj.core.api.Assertions.assertThat;

import com.altumlab.tabnit.assist.AssistModel;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BinaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * N-08: 회귀 질문을 만들고, 고정하고, 돌리는 것을 제품을 실제로 띄워 본다 (기능 7-7, D4 3절 "회귀 질문").
 *
 * <p>빈 PostgreSQL 과 제품을 띄운다. Docker 가 켜져 있어야 한다. 시험용 Pack 의 사본에 한다: 저장소의 Pack 은 건드리지
 * 않는다. <b>실제 모델을 부르지 않는다</b>: 모델의 자리에는 받은 목록에서 정해진 차례로 고르는 흉내 낸 모델을 둔다 (이 시험의
 * 코드에 Pack 의 값 (유형, 키, 시나리오의 번호와 파일의 이름)을 적지 않는다: 질문 파일에서 읽는다).
 */
class RegressionRunTest {

    private static final String PACK = "test-mini";

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path temp;

    /**
     * 저장소의 시험용 Pack 을 빈 폴더에 옮겨 둔다. 그 폴더가 이 시험의 packs/ 다. 저장소에 고정해 둔 회귀 질문
     * (questions/regression/)은 옮기지 않는다: 이 시험은 고정한 것이 없는 Pack 에서 시작해 만들기부터 본다.
     */
    private Path packs() throws IOException {
        Path source = Path.of("..", "packs", PACK).toRealPath();
        Path fixed = source.resolve("questions").resolve("regression");
        Path packs = Files.createDirectories(this.temp.resolve("packs")).toRealPath();
        Path target = packs.resolve(PACK);
        try (Stream<Path> files = Files.walk(source)) {
            for (Path file : files.toList()) {
                if (file.startsWith(fixed)) {
                    continue;
                }
                Path copy = target.resolve(source.relativize(file).toString());
                if (Files.isDirectory(file)) {
                    Files.createDirectories(copy);
                }
                else {
                    Files.copy(file, copy);
                }
            }
        }
        return packs;
    }

    /** Pack 의 첫 질문 파일 (이름의 차례). 시나리오의 번호와 파일의 이름은 여기에서 받는다. */
    private static QuestionFile parent(Path pack) throws IOException {
        try (Stream<Path> files = Files.list(pack.resolve("questions"))) {
            Path first = files.filter(path -> path.getFileName().toString().endsWith(".yaml")).sorted().findFirst().orElseThrow();
            return QuestionFile.read(first);
        }
    }

    /**
     * 흉내 낸 모델: 받은 목록에서 정해진 차례로 고른다. 앞의 개체 둘에 날짜마다 세 종류를, 단계마다 변동을, 변동마다 영향 범위와
     * 조치를 묻고, 끝에 자료에 없는 것을 하나 섞는다.
     */
    private static String pick(String system, String user) {
        JsonNode catalog = JSON.readTree(user);
        ArrayNode picked = JSON.createArrayNode();
        for (int i = 0; i < Math.min(2, catalog.path("entities").size()); i++) {
            JsonNode entity = catalog.path("entities").get(i);
            for (JsonNode date : catalog.path("dates")) {
                for (String kind : List.of(Evaluator.RELATIONS, Evaluator.ATTRIBUTE_VALUES, Evaluator.RELATION_MAP)) {
                    ObjectNode one = picked.addObject().put("kind", kind).put("asOf", date.asString());
                    one.set("entity", entity);
                    if (kind.equals(Evaluator.RELATION_MAP)) {
                        one.put("depth", 2);
                    }
                    one.put("title", "흉내 낸 모델이 고른 물음 " + picked.size());
                }
            }
        }
        for (JsonNode step : catalog.path("steps")) {
            picked.addObject().put("kind", Evaluator.CHANGES).set("step", step);
        }
        for (JsonNode change : catalog.path("changes")) {
            picked.addObject().put("kind", Evaluator.IMPACT).set("change", change);
            picked.addObject().put("kind", Evaluator.ACTIONS).set("change", change);
        }
        ObjectNode missing = picked.addObject().put("kind", Evaluator.RELATIONS).put("asOf", "2026-01-01");
        missing.putObject("entity").put("type", "no-such-type").put("key", "no-such-key");
        return JSON.writeValueAsString(picked);
    }

    @Test
    void 모델이_고른_물음에_엔진의_답을_붙여_고정하면_통과하고_답이_달라지면_실패하며_다시_고정하면_되돌아온다() throws IOException {
        Path packs = packs();
        Path pack = packs.resolve(PACK);
        Path candidates = this.temp.resolve("candidates");
        QuestionFile parent = parent(pack);
        Path fixedFile = pack.resolve("questions").resolve("regression").resolve(parent.fileName());
        String questionsBefore = Files.readString(pack.resolve("questions").resolve(parent.fileName()));

        // 만들기: 후보는 따로 둔 폴더에만 쓴다. Pack 은 그대로다.
        RegressionMain.Outcome made = RegressionMain.make(packs, PACK, RegressionMain.MAX_COUNT, candidates, RegressionRunTest::pick);

        assertThat(made.failed()).as(made.text()).isFalse();
        assertThat(made.lines()).anyMatch(line -> line.equals("  버림  자료에 없는 개체: 1건"));
        assertThat(Files.exists(fixedFile.getParent())).isFalse();
        Path candidate = candidates.resolve(PACK).resolve(parent.fileName());
        List<QuestionFile.Question> proposed = QuestionFile.readRegression(candidate, "후보", parent).questions();
        assertThat(proposed).extracting(QuestionFile.Question::kind).contains(Evaluator.RELATIONS, Evaluator.ATTRIBUTE_VALUES,
                Evaluator.RELATION_MAP, Evaluator.CHANGES, Evaluator.IMPACT, Evaluator.ACTIONS);

        // 후보의 제목을 손으로 고쳐 둔다: 고정할 때 제목은 물음에서 다시 만들므로 이 글은 Pack 에 남지 않는다.
        String edited = Files.readString(candidate);
        assertThat(edited).contains("\n  title: ");
        Files.writeString(candidate, edited.replaceAll("(?m)^  title: .*$", "  title: 손으로 고친 제목"), StandardCharsets.UTF_8);

        // 고정하기: 엔진의 답을 다시 받아 Pack 의 questions/regression/ 에 적는다. 번호는 R-0001 부터다.
        RegressionMain.Outcome fixed = RegressionMain.fix(packs, PACK, candidates, false);

        assertThat(fixed.failed()).as(fixed.text()).isFalse();
        String baseline = Files.readString(fixedFile);
        List<QuestionFile.Question> questions = QuestionFile.readRegression(fixedFile, "regression/" + parent.fileName(), parent).questions();
        assertThat(questions).hasSameSizeAs(proposed);
        assertThat(questions.get(0).id()).isEqualTo("R-0001");
        // 모델이 적은 제목은 Pack 에 남지 않는다: 제목은 실행기가 물음에서 만든다.
        assertThat(questions).extracting(QuestionFile.Question::title).allSatisfy(title -> assertThat(title).isNotBlank()
            .doesNotContain("흉내 낸 모델"));
        assertThat(baseline).doesNotContain("흉내 낸 모델").doesNotContain("손으로 고친 제목");
        // 검증 질문의 파일은 바뀌지 않는다.
        assertThat(Files.readString(pack.resolve("questions").resolve(parent.fileName()))).isEqualTo(questionsBefore);
        // 같은 후보로 한 번 더 고정해도 더해지는 것이 없다.
        assertThat(RegressionMain.fix(packs, PACK, candidates, false).lines()).anyMatch(line -> line.contains("새로 고정할 후보가 없습니다"))
            .contains("결과: 고정한 것이 없습니다.");
        assertThat(Files.readString(fixedFile)).isEqualTo(baseline);

        // 돌리기: 고정한 그대로면 모두 통과다. 두 번 돌린 결과가 같다.
        RegressionMain.Outcome passed = RegressionMain.run(packs);

        assertThat(passed.failed()).as(passed.text()).isFalse();
        assertThat(passed.lines()).contains("회귀: 통과 " + questions.size() + " / " + questions.size()
                + "   (고정할 때의 엔진의 답과 견준 것이다. 검증 질문의 수에 넣지 않는다)", "결과: 통과");
        assertThat(passed.lines().get(0)).endsWith("두 번 실행: 같음");

        // 엔진의 답이 기준과 달라졌다 (기준 쪽을 고쳐 흉내 낸다): 그 질문이 실패하고 앞뒤의 답이 나온다. 기준은 그대로다.
        QuestionFile.Question changes = questions.stream().filter(question -> question.kind().equals(Evaluator.CHANGES)
                && !((List<?>) ((Map<?, ?>) question.body().get("expect")).get("changes")).isEmpty()).findFirst().orElseThrow();
        List<QuestionFile.Question> tampered = new ArrayList<>();
        for (QuestionFile.Question question : questions) {
            tampered.add(question == changes ? RegressionFile.withExpect(question, Map.of("changes", List.of())) : question);
        }
        Files.writeString(fixedFile, RegressionFile.write(parent.scenarioId(), tampered), StandardCharsets.UTF_8);
        String tamperedText = Files.readString(fixedFile);

        RegressionMain.Outcome caught = RegressionMain.run(packs);

        assertThat(caught.failed()).isTrue();
        assertThat(caught.lines()).anyMatch(line -> line.startsWith("  실패  " + changes.id() + "  "))
            .anyMatch(line -> line.equals("        기대: []")).anyMatch(line -> line.startsWith("        실제: [{itemKey: "))
            .contains("회귀: 통과 " + (questions.size() - 1) + " / " + questions.size()
                    + "   (고정할 때의 엔진의 답과 견준 것이다. 검증 질문의 수에 넣지 않는다)", "결과: 실패");
        assertThat(Files.readString(fixedFile)).isEqualTo(tamperedText);

        // 다시 고정하기: 달라진 질문만 바뀌었다고 알리고, 기준은 엔진의 지금의 답으로 돌아온다.
        RegressionMain.Outcome again = RegressionMain.fix(packs, PACK, candidates, true);

        assertThat(again.failed()).as(again.text()).isFalse();
        assertThat(again.lines().stream().filter(line -> line.startsWith("  바뀜  ")).toList()).hasSize(1)
            .allMatch(line -> line.startsWith("  바뀜  " + changes.id() + "  "));
        assertThat(Files.readString(fixedFile)).isEqualTo(baseline);
    }

    @Test
    void 모델_자리로_물어_받은_답도_같은_길로_걸러_후보가_되고_답하지_않는_모델은_실패로_알린다() throws IOException {
        Path packs = packs();
        Path candidates = this.temp.resolve("candidates");
        QuestionFile parent = parent(packs.resolve(PACK));
        Path candidate = candidates.resolve(PACK).resolve(parent.fileName());
        int firstStep = parent.steps().get(0).step();
        try (FakeModel fake = new FakeModel()) {
            AssistModel model = new AssistModel(new AssistModel.Settings(URI.create(fake.baseUrl()), FakeModel.CHAT_MODEL, null, null,
                    Duration.ofSeconds(20)));
            BinaryOperator<String> chat = model::chat;
            fake.chatContent("[{\"kind\": \"changes\", \"step\": " + firstStep + ", \"title\": \"첫 단계의 변동\"},"
                    + " {\"kind\": \"changes\", \"step\": 987654}]");

            RegressionMain.Outcome made = RegressionMain.make(packs, PACK, 5, candidates, chat);

            assertThat(made.failed()).as(made.text()).isFalse();
            // 종류마다 한 번씩 묻는다.
            assertThat(fake.calls()).hasSizeGreaterThan(1).containsOnly("/v1/chat/completions");
            assertThat(made.lines()).contains("  버림  판을 올리지 못했거나 없는 단계: 1건");
            assertThat(Files.readString(candidate)).contains("kind: changes").doesNotContain("첫 단계의 변동");

            // 질문의 목록이 아닌 답, 답하지 않는 모델: 후보를 쓰지 않고 실패로 알린다. 앞의 실행이 남긴 후보도 치운다
            // (사람이 보지 않은 옛 후보가 고정되지 않게).
            fake.chatContent("질문을 만들 수 없습니다.");
            RegressionMain.Outcome unreadable = RegressionMain.make(packs, PACK, 5, candidates, chat);
            assertThat(unreadable.failed()).isTrue();
            assertThat(Files.exists(candidate)).isFalse();
            assertThat(unreadable.text()).contains("JSON").doesNotContain("만들 수 없습니다");
            fake.down(true);
            RegressionMain.Outcome down = RegressionMain.make(packs, PACK, 5, candidates, chat);
            assertThat(down.failed()).isTrue();
            assertThat(down.text()).contains("AI 모델에게 묻지 못했습니다").contains("503");
            assertThat(Files.exists(candidate)).isFalse();
        }
        // 없는 Pack 과 폴더 밖을 가리키는 이름은 받지 않는다.
        for (String wrong : List.of("no-such-pack", "../" + PACK, "")) {
            assertThat(RegressionMain.fix(packs, wrong, candidates, false).failed()).as(wrong).isTrue();
        }
        // 고정한 것이 없는 Pack 뿐이면 돌릴 것이 없다: 실패가 아니다.
        RegressionMain.Outcome nothing = RegressionMain.run(packs);
        assertThat(nothing.failed()).isFalse();
        assertThat(nothing.lines()).contains("회귀: 통과 0 / 0   (고정할 때의 엔진의 답과 견준 것이다. 검증 질문의 수에 넣지 않는다)",
                "고정한 회귀 질문이 없는 Pack 1개 (" + PACK + "): 돌리지 않았습니다.");
    }
}
