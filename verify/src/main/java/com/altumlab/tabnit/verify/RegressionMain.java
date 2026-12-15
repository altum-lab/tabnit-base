package com.altumlab.tabnit.verify;

import com.altumlab.tabnit.assist.AssistModel;
import com.altumlab.tabnit.assist.ModelUnavailableException;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BinaryOperator;
import java.util.stream.Stream;

/**
 * 회귀 질문의 실행기 (기능 7-7, D4 3절 "회귀 질문"). 하는 일은 셋이고 명령도 셋이다.
 *
 * <ul>
 * <li><b>만들기</b> ({@code bash verify/regression-make.sh <Pack> [수]}): 시나리오를 올린 제품에서 물을 수 있는 것의 목록을
 * 만들어 AI 모델에게 주고, 모델이 고른 물음 가운데 자료에 실제로 있는 것에 엔진의 답을 붙여 후보 파일로 낸다. 후보는 빌드
 * 폴더에 둔다: Pack 은 건드리지 않는다.
 * <li><b>고정하기</b> ({@code bash verify/regression-fix.sh <Pack>}): 사람이 훑어본 후보에 엔진의 답을 다시 받아 Pack 의
 * {@code questions/regression/} 에 기준으로 적는다. {@code --again} 은 고정해 둔 질문의 기준을 지금의 답으로 다시 적는다.
 * <li><b>돌리기</b> ({@code bash verify/regression.sh}): 고정한 질문을 물어 기준과 견준다. 달라졌으면 앞뒤의 답을 보이고
 * 실패로 끝난다. 스스로 기준을 바꾸지 않는다.
 * </ul>
 *
 * <p>검증 질문 ({@link VerifyMain})과 따로다: 읽는 폴더도 세는 수도 따로이고, 검증 질문과 합격 기준의 정답은 바꾸지 않는다.
 * 모델을 부르는 것은 만들기뿐이다. 모델은 대상만 고른다: 모델의 글은 기준에도 제목에도 남지 않는다.
 */
public final class RegressionMain {

    /** 한 번에 청하는 질문의 수의 한도. */
    static final int MAX_COUNT = 500;

    /** 개체 찾기에서 한 번에 받는 수 (D7 2절 "나눠 주기"). */
    private static final int PAGE_SIZE = 200;

    /** 답을 파일에 그대로 적을 수 없을 때의 문구 ({@link RegressionFile#writable}). */
    private static final String UNWRITABLE = "엔진의 답이나 제목에 파일에 그대로 적을 수 없는 글자 (제어 글자 따위)가 있습니다";

    private RegressionMain() {
    }

    /**
     * 한 일의 보고.
     *
     * @param failed 실패로 끝나는가
     */
    record Outcome(List<String> lines, boolean failed) {

        String text() {
            return String.join("\n", this.lines) + "\n";
        }
    }

    /**
     * @param args 하는 일 (run, make, fix)과 그 인자. 보통은 verify/ 의 스크립트로 돌린다
     */
    public static void main(String[] args) throws IOException {
        Outcome outcome;
        Path report = null;
        if (args.length == 3 && args[0].equals("run")) {
            outcome = run(Path.of(args[1]).toRealPath());
            report = Path.of(args[2]);
        }
        else if (args.length == 5 && args[0].equals("make")) {
            outcome = make(Path.of(args[1]).toRealPath(), args[2], count(args[3]), Path.of(args[4]), model());
        }
        else if (args.length == 5 && args[0].equals("fix")) {
            outcome = fix(Path.of(args[1]).toRealPath(), args[2], Path.of(args[3]), Boolean.parseBoolean(args[4]));
        }
        else {
            System.err.println("쓰는 법: bash verify/regression.sh | bash verify/regression-make.sh <Pack> [수] |"
                    + " bash verify/regression-fix.sh <Pack> [--again]");
            System.exit(2);
            return;
        }
        if (report != null) {
            Files.createDirectories(report.toAbsolutePath().getParent());
            Files.writeString(report, outcome.text(), StandardCharsets.UTF_8);
        }
        System.out.print(outcome.text());
        System.out.flush();
        // 띄웠던 것들의 남은 스레드를 기다리지 않고 끝낸다.
        System.exit(outcome.failed() ? 1 : 0);
    }

    private static int count(String text) {
        try {
            int count = Integer.parseInt(text.strip());
            if (count >= 1 && count <= MAX_COUNT) {
                return count;
            }
        }
        catch (NumberFormatException e) {
            // 아래에서 알린다.
        }
        System.err.println("[실패] 만들 질문의 수는 1 부터 " + MAX_COUNT + " 까지의 수로 적으세요: " + text);
        System.exit(2);
        return 0;
    }

    /**
     * 모델 자리. 설정은 제품의 것과 같은 이름의 환경 변수에서 받는다 (D2 AD-619, AD-622). 접속 키는 환경 변수에만 둔다.
     * 없으면 모델을 부르지 않고 끝낸다: 이 명령을 돌리는 것이 모델을 쓰겠다는 뜻이지만, 어디에 물을지는 사람이 정한다.
     */
    private static BinaryOperator<String> model() {
        String baseUrl = System.getenv("TABNIT_MODEL_BASE_URL");
        String chatModel = System.getenv("TABNIT_MODEL_CHAT_MODEL");
        if (baseUrl == null || baseUrl.isBlank() || chatModel == null || chatModel.isBlank()) {
            System.err.println("[실패] 회귀 질문을 만들려면 AI 모델의 주소와 이름이 있어야 합니다. 환경 변수 TABNIT_MODEL_BASE_URL"
                    + " (OpenAI 규격의 주소, 예: http://모델서버:8000/v1)과 TABNIT_MODEL_CHAT_MODEL 을 정한 뒤 다시 실행하세요."
                    + " 접속 키가 필요하면 TABNIT_MODEL_API_KEY 에 둡니다.");
            System.exit(2);
        }
        String timeout = System.getenv("TABNIT_MODEL_TIMEOUT");
        try {
            AssistModel model = new AssistModel(new AssistModel.Settings(URI.create(baseUrl.strip()), chatModel, null,
                    System.getenv("TABNIT_MODEL_API_KEY"), timeout == null || timeout.isBlank() ? Duration.ofSeconds(60)
                            : org.springframework.boot.convert.DurationStyle.detectAndParse(timeout.strip())));
            return model::chat;
        }
        catch (IllegalArgumentException e) {
            // 받은 값을 옮기지 않는다: 주소에 접속 정보가 들어 있을 수 있다.
            System.err.println("[실패] AI 모델의 설정이 틀렸습니다. TABNIT_MODEL_BASE_URL 이 http:// 나 https:// 로 시작하는 주소인지"
                    + " (빈칸이 없어야 합니다), TABNIT_MODEL_TIMEOUT 이 60s 같은 꼴인지 확인하세요.");
            System.exit(2);
            return null;
        }
    }

    // ── 돌리기 ────────────────────────────────────────────────────

    /** 모든 Pack 의 고정한 회귀 질문을 두 번 물어 기준과 견준다. */
    static Outcome run(Path packs) throws IOException {
        List<String> lines = new ArrayList<>();
        boolean failed = false;
        int asked = 0;
        int passed = 0;
        List<String> none = new ArrayList<>();
        for (Path pack : VerifyMain.packFolders(packs)) {
            String packId = pack.getFileName().toString();
            List<Path> files = regressionFiles(pack);
            if (files.isEmpty()) {
                none.add(packId);
                continue;
            }
            Map<String, QuestionFile> parents = parents(pack);
            for (Path path : files) {
                String shown = "regression/" + path.getFileName();
                QuestionFile file;
                try {
                    file = read(path, shown, parents);
                }
                catch (QuestionFileException e) {
                    failed = true;
                    lines.add("Pack: " + packId + "   회귀 질문의 문제");
                    lines.add("  실패  " + e.getMessage());
                    continue;
                }
                List<Evaluator.Result> first = evaluate(packs, pack, file);
                List<Evaluator.Result> second = evaluate(packs, pack, file);
                List<String> differences = Report.differences(first, second);
                lines.addAll(report(packId, file.scenarioId(), first, differences).lines().toList());
                asked += first.size();
                passed += (int) first.stream().filter(Evaluator.Result::passed).count();
                failed |= !differences.isEmpty() || first.stream().anyMatch(result -> !result.passed());
            }
        }
        lines.add("");
        lines.add("회귀: 통과 " + passed + " / " + asked + "   (고정할 때의 엔진의 답과 견준 것이다. 검증 질문의 수에 넣지 않는다)");
        if (!none.isEmpty()) {
            lines.add("고정한 회귀 질문이 없는 Pack " + none.size() + "개 (" + String.join(", ", none) + "): 돌리지 않았습니다.");
        }
        if (failed) {
            lines.add("달라진 것이 뜻한 변경이면 bash verify/regression-fix.sh <Pack> --again 으로 다시 고정하고, 달라진 기준을 변경"
                    + " 검토에서 보세요. 뜻하지 않은 것이면 코드를 고칩니다.");
        }
        lines.add(failed ? "결과: 실패" : "결과: 통과");
        return new Outcome(lines, failed);
    }

    /**
     * 시나리오 하나의 회귀 질문의 보고. 통과한 것은 한 줄씩 적지 않는다: 수와, 달라진 것의 앞뒤의 답을 적는다.
     *
     * @param differences 두 번 돌린 결과가 달랐던 질문의 번호
     */
    static String report(String packId, String scenarioId, List<Evaluator.Result> results, List<String> differences) {
        long passed = results.stream().filter(Evaluator.Result::passed).count();
        StringBuilder text = new StringBuilder();
        text.append("Pack: ").append(packId).append("   시나리오 ").append(scenarioId).append("   회귀 통과 ").append(passed)
            .append(" / ").append(results.size()).append("   두 번 실행: ")
            .append(differences.isEmpty() ? "같음" : "다름 (" + String.join(", ", differences) + ")").append('\n');
        for (Evaluator.Result result : results) {
            if (result.passed()) {
                continue;
            }
            text.append("  실패  ").append(result.id()).append("  ").append(Report.kindLabel(result.kind())).append("  ")
                .append(result.label()).append('\n');
            if (result.reason() != null) {
                text.append("        ").append(result.reason()).append('\n');
            }
            else {
                text.append("        기대: ").append(result.expected()).append('\n');
                text.append("        실제: ").append(result.actual()).append('\n');
            }
        }
        return text.toString();
    }

    private static List<Evaluator.Result> evaluate(Path packs, Path pack, QuestionFile file) {
        String packId = pack.getFileName().toString();
        String reason;
        try {
            return VerifyMain.withProduct(packs, pack, file, (http, steps) -> new Evaluator(packId, http).evaluate(file, steps));
        }
        catch (VerifyMain.NotStarted e) {
            reason = e.getMessage();
        }
        catch (IOException | RuntimeException e) {
            reason = "제품을 띄우거나 시나리오를 돌리지 못했습니다: " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        // 묻기 전에 막혔다. 건너뛰지 않고 모든 질문을 실패로 낸다.
        List<QuestionFile.Question> ordered = new ArrayList<>(file.questions());
        ordered.sort(java.util.Comparator.comparing(QuestionFile.Question::id, Evaluator.CODE_POINT_ORDER));
        List<Evaluator.Result> results = new ArrayList<>();
        for (QuestionFile.Question question : ordered) {
            results.add(new Evaluator.Result(question.id(), question.kind(), "", false, null, null, reason));
        }
        return results;
    }

    // ── 만들기 ────────────────────────────────────────────────────

    /**
     * Pack 하나의 시나리오마다 모델에게 물음을 고르게 하고, 엔진의 답을 붙여 후보 파일로 낸다.
     *
     * @param count 시나리오마다 청하는 질문의 수
     * @param out 후보를 둘 폴더. 그 아래 Pack 의 이름의 폴더에 질문 파일과 같은 이름으로 쓴다
     * @param chat 모델에게 묻는 길: 지침과 물음을 주면 답의 글을 준다
     */
    static Outcome make(Path packs, String packId, int count, Path out, BinaryOperator<String> chat) throws IOException {
        List<String> lines = new ArrayList<>();
        Path pack = packFolder(packs, packId, lines);
        if (pack == null) {
            return new Outcome(lines, true);
        }
        boolean failed = false;
        Map<String, QuestionFile> parents = parents(pack);
        if (parents.isEmpty()) {
            lines.add("[실패] Pack " + packId + " 에 읽을 수 있는 질문 파일 (questions/*.yaml)이 없습니다. 회귀 질문은 그 시나리오의"
                    + " 자료에 묻습니다.");
            return new Outcome(lines, true);
        }
        failed |= unreadable(pack, lines);
        // 앞의 실행이 남긴 후보를 먼저 모두 치운다: 이번에 실패하거나 끊겨도 사람이 보지 않은 옛 후보가 고정되지 않게 한다.
        try {
            for (QuestionFile parent : parents.values()) {
                Files.deleteIfExists(out.resolve(packId).resolve(parent.fileName()));
            }
        }
        catch (IOException e) {
            lines.add("[실패] 앞의 후보 파일을 치우지 못했습니다 (" + e.getClass().getSimpleName() + "). 폴더 " + out.resolve(packId)
                    + " 를 지운 뒤 다시 실행하세요.");
            return new Outcome(lines, true);
        }
        for (QuestionFile parent : parents.values()) {
            Set<String> fixed = new LinkedHashSet<>();
            Path file = out.resolve(packId).resolve(parent.fileName());
            Path existing = pack.resolve("questions").resolve("regression").resolve(parent.fileName());
            if (Files.isRegularFile(existing)) {
                try {
                    read(existing, "regression/" + parent.fileName(), parents).questions()
                        .forEach(question -> fixed.add(RegressionProposals.key(question)));
                }
                catch (QuestionFileException e) {
                    failed = true;
                    lines.add("[실패] " + e.getMessage());
                    continue;
                }
            }
            lines.add("Pack: " + packId + "   시나리오 " + parent.scenarioId() + "   청한 수 " + count + "   이미 고정한 것 " + fixed.size());
            try {
                List<QuestionFile.Question> candidates = VerifyMain.withProduct(packs, pack, parent, (http, steps) -> {
                    RegressionCatalog catalog = RegressionCatalog.of(parent.steps(), steps, entities(http, packId, parent));
                    lines.add("  물을 수 있는 것: 개체 " + catalog.entities().size() + ", 날짜 " + catalog.dates().size() + ", 단계 "
                            + catalog.steps().size() + ", 변동 " + catalog.changes().size());
                    if (catalog.entities().size() > RegressionProposals.MAX_LISTED
                            || catalog.changes().size() > RegressionProposals.MAX_LISTED) {
                        // 보내지 않은 것은 모델이 고를 수 없다. 만드는 사람이 알게 한다.
                        lines.add("  알림  개체와 변동은 목록에서 고르게 뽑은 " + RegressionProposals.MAX_LISTED + "개씩만 모델에 보냅니다:"
                                + " 뽑히지 않은 것은 질문이 되지 않습니다.");
                    }
                    // 종류는 실행기가 정해 하나씩 청한다: 모델은 그 종류의 대상을 고른다.
                    List<QuestionFile.Question> picked = new ArrayList<>();
                    Map<String, Integer> dropped = new java.util.TreeMap<>(Evaluator.CODE_POINT_ORDER);
                    for (Map.Entry<String, Integer> part : RegressionProposals.plan(catalog, count).entrySet()) {
                        String kind = part.getKey();
                        RegressionProposals.Proposed proposed = RegressionProposals.read(
                                chat.apply(RegressionProposals.system(kind), RegressionProposals.user(catalog, part.getValue(), kind)),
                                catalog, part.getValue(), fixed, kind, picked.size());
                        lines.add("  " + Report.kindLabel(kind) + ": 청한 수 " + part.getValue() + ", 받은 물음 "
                                + proposed.questions().size());
                        proposed.dropped().forEach((reason, number) -> dropped.merge(reason, number, Integer::sum));
                        picked.addAll(proposed.questions());
                    }
                    dropped.forEach((reason, number) -> lines.add("  버림  " + reason + ": " + number + "건"));
                    List<QuestionFile.Question> answered = new ArrayList<>();
                    for (QuestionFile.Question question : picked) {
                        try {
                            QuestionFile.Question candidate = RegressionFile.withExpect(question,
                                    RegressionAnswers.expect(packId, http, question, steps));
                            if (RegressionFile.writable(candidate)) {
                                answered.add(candidate);
                            }
                            else {
                                lines.add("  버림  " + UNWRITABLE + " (" + Report.kindLabel(question.kind()) + ")");
                            }
                        }
                        catch (RegressionAnswers.Unanswerable e) {
                            lines.add("  버림  엔진이 답하지 못한 물음 (" + Report.kindLabel(question.kind()) + "): " + e.getMessage());
                        }
                    }
                    return answered;
                });
                if (candidates.isEmpty()) {
                    lines.add("  후보가 없습니다: 후보 파일을 쓰지 않았습니다.");
                    continue;
                }
                Files.createDirectories(file.getParent());
                Files.writeString(file, RegressionFile.write(parent.scenarioId(), candidates), StandardCharsets.UTF_8);
                lines.add("  후보 " + candidates.size() + "개: " + file);
            }
            catch (VerifyMain.NotStarted | RegressionProposals.UnreadableReply | QuestionFileException e) {
                failed = true;
                lines.add("  [실패] " + e.getMessage());
            }
            catch (ModelUnavailableException e) {
                failed = true;
                // 까닭의 갈래와 상태만 옮긴다 (모델 서버의 글은 옮기지 않는다).
                lines.add("  [실패] AI 모델에게 묻지 못했습니다: " + e.getMessage());
            }
            catch (IOException | RuntimeException e) {
                // 앞의 시나리오에서 한 일의 보고를 잃지 않는다. 오류의 글은 옮기지 않는다 (모델의 글이 섞였을 수 있다).
                failed = true;
                lines.add("  [실패] 제품을 띄우거나 시나리오를 돌리거나 후보를 쓰지 못했습니다: " + e.getClass().getSimpleName());
            }
        }
        lines.add(failed ? "결과: 실패" : "후보 파일을 훑어보고, 두지 않을 질문은 그 항목을 지운 뒤 bash verify/regression-fix.sh " + packId
                + " 로 고정하세요. 고정할 때 엔진의 답을 다시 받습니다: 후보의 expect 를 손으로 고쳐도 기준이 되지 않습니다.");
        return new Outcome(lines, failed);
    }

    /** 시나리오를 올린 제품에 있는 개체 전부. 개체에는 유효기간이 없다 (D2 AD-218): 조회 시점은 마지막 판의 적용일로 준다. */
    private static List<Map<?, ?>> entities(HttpProduct http, String packId, QuestionFile file) {
        String asOf = file.steps().stream().map(QuestionFile.Step::effectiveDate).max(java.util.Comparator.naturalOrder())
            .orElseThrow().toString();
        String path = "/api/v1/entities?packId=" + HttpProduct.encoded(packId) + "&asOf=" + asOf;
        Product.Reply reply = PagedLists.whole(offset -> http.get(path + "&offset=" + offset + "&limit=" + PAGE_SIZE), "entities",
                PAGE_SIZE, 3, "GET " + path);
        if (reply.status() != 200 || !(reply.body() instanceof Map<?, ?> body) || !(body.get("entities") instanceof List<?> items)) {
            throw new VerifyMain.NotStarted("개체의 목록을 받지 못했습니다: HTTP " + reply.status());
        }
        List<Map<?, ?>> entities = new ArrayList<>();
        for (Object item : items) {
            if (item instanceof Map<?, ?> entity) {
                entities.add(entity);
            }
        }
        return entities;
    }

    // ── 고정하기 ───────────────────────────────────────────────────

    /**
     * 후보를 기준으로 고정하거나 (again 이 거짓), 고정해 둔 질문의 기준을 지금의 답으로 다시 적는다 (again 이 참).
     *
     * <p>기준은 늘 엔진에게 다시 물어 받는다: 파일에 적혀 있던 expect 는 쓰지 않는다. 두 번 물어 답이 같은 것만 적는다.
     *
     * @param candidates 후보를 둔 폴더 ({@link #make} 의 out)
     */
    static Outcome fix(Path packs, String packId, Path candidates, boolean again) throws IOException {
        List<String> lines = new ArrayList<>();
        Path pack = packFolder(packs, packId, lines);
        if (pack == null) {
            return new Outcome(lines, true);
        }
        boolean failed = false;
        int written = 0;
        Map<String, QuestionFile> parents = parents(pack);
        failed |= unreadable(pack, lines);
        // 짝이 되는 질문 파일이 없는 회귀 질문의 파일도 건너뛰지 않고 알린다.
        for (Path path : regressionFiles(pack)) {
            if (!parents.containsKey(path.getFileName().toString())) {
                failed = true;
                lines.add("[실패] regression/" + path.getFileName() + ": 이름이 같은 질문 파일이 없습니다 (읽지 못했거나 없다). 이 파일의"
                        + " 질문은 고정하지 못했습니다.");
            }
        }
        for (QuestionFile parent : parents.values()) {
            Path target = pack.resolve("questions").resolve("regression").resolve(parent.fileName());
            Path candidate = candidates.resolve(packId).resolve(parent.fileName());
            List<QuestionFile.Question> existing = List.of();
            List<QuestionFile.Question> added = List.of();
            try {
                if (Files.isRegularFile(target)) {
                    existing = read(target, "regression/" + parent.fileName(), parents).questions();
                }
                if (!again && Files.isRegularFile(candidate)) {
                    // 후보에 적힌 제목은 쓰지 않는다: 제목은 물음에서 다시 만든다 (모델의 글이나 손으로 고친 글이 남지 않는다).
                    added = read(candidate, "후보 " + parent.fileName(), parents).questions().stream()
                        .map(RegressionProposals::retitled).toList();
                }
            }
            catch (QuestionFileException e) {
                failed = true;
                lines.add("[실패] " + e.getMessage());
                continue;
            }
            // 새로 고정할 것에는 번호를 이어 매긴다. 고정해 둔 것과 같은 물음은 빠진다.
            List<QuestionFile.Question> merged = RegressionFile.merge(existing, added);
            List<QuestionFile.Question> asking = again ? existing : merged.subList(existing.size(), merged.size());
            if (asking.isEmpty()) {
                continue;
            }
            lines.add("Pack: " + packId + "   시나리오 " + parent.scenarioId() + "   " + (again ? "다시 고정할 것 " : "새로 고정할 것 ")
                    + asking.size() + "   고정해 둔 것 " + existing.size());
            Map<String, Object> first;
            Map<String, Object> second;
            try {
                first = answers(packs, pack, parent, asking);
                second = answers(packs, pack, parent, asking);
            }
            catch (VerifyMain.NotStarted e) {
                failed = true;
                lines.add("  [실패] " + e.getMessage());
                continue;
            }
            catch (IOException | RuntimeException e) {
                // 앞의 시나리오에서 이미 쓴 파일의 보고를 잃지 않는다.
                failed = true;
                lines.add("  [실패] 제품을 띄우거나 시나리오를 돌리지 못했습니다: " + e.getClass().getSimpleName() + ": " + e.getMessage());
                continue;
            }
            List<QuestionFile.Question> result = new ArrayList<>(again ? List.of() : existing);
            int changed = 0;
            for (QuestionFile.Question question : asking) {
                Object answer = first.get(question.id());
                String problem = answer instanceof String reason ? "엔진이 답하지 못했습니다: " + reason
                        : !Objects.equals(Evaluator.normalize(answer), Evaluator.normalize(second.get(question.id())))
                                ? "두 번 물은 답이 서로 달라 기준으로 둘 수 없습니다 (같은 입력에 같은 결과가 아닙니다)." : null;
                if (problem == null && answer instanceof Map<?, ?> expect) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> typed = (Map<String, Object>) expect;
                    if (!RegressionFile.writable(RegressionFile.withExpect(question, typed))) {
                        problem = UNWRITABLE + ": 기준으로 둘 수 없습니다.";
                    }
                }
                if (problem != null) {
                    failed = true;
                    lines.add("  실패  " + question.id() + "  " + Report.kindLabel(question.kind()) + "  " + problem);
                    if (again) {
                        // 앞의 기준을 그대로 둔다. 지울지는 사람이 정한다.
                        result.add(question);
                    }
                    continue;
                }
                @SuppressWarnings("unchecked")
                QuestionFile.Question fixed = RegressionFile.withExpect(question, (Map<String, Object>) answer);
                if (again && !Objects.equals(Evaluator.normalize(question.body().get("expect")), Evaluator.normalize(answer))) {
                    changed++;
                    lines.add("  바뀜  " + question.id() + "  " + Report.kindLabel(question.kind()) + "  " + question.title());
                }
                result.add(fixed);
            }
            if (result.isEmpty() || (!again && result.size() == existing.size())) {
                continue;
            }
            String text;
            try {
                text = RegressionFile.write(parent.scenarioId(), result);
            }
            catch (QuestionFileException e) {
                failed = true;
                lines.add("  [실패] " + e.getMessage());
                continue;
            }
            try {
                Files.createDirectories(target.getParent());
                Files.writeString(target, text, StandardCharsets.UTF_8);
            }
            catch (IOException e) {
                // 앞의 시나리오에서 이미 쓴 파일의 보고를 잃지 않는다.
                failed = true;
                lines.add("  [실패] 기준 파일을 쓰지 못했습니다 (" + e.getClass().getSimpleName() + "): " + packs.relativize(target)
                        + ". 쓸 권한이 있는지 확인하세요.");
                continue;
            }
            written++;
            lines.add("  " + (again ? "기준이 바뀐 질문 " + changed + "개" : "새로 고정한 질문 " + (result.size() - existing.size()) + "개")
                    + ", 모두 " + result.size() + "개: " + packs.relativize(target));
        }
        if (written == 0 && !failed) {
            lines.add(again ? "Pack " + packId + " 에 고정해 둔 회귀 질문이 없습니다."
                    : "Pack " + packId + " 에 새로 고정할 후보가 없습니다. 먼저 bash verify/regression-make.sh " + packId + " 로 후보를 만드세요.");
        }
        lines.add(failed ? "결과: 실패" : written == 0 ? "결과: 고정한 것이 없습니다."
                : "결과: 고정했습니다. 바뀐 파일을 변경 검토에서 보고 올리세요.");
        return new Outcome(lines, failed);
    }

    /**
     * 제품을 한 번 띄워 물음마다 엔진의 답을 받는다.
     *
     * @return 질문의 번호마다: 기준으로 적을 것 (묶음)이거나, 답하지 못한 까닭 (글자)
     */
    private static Map<String, Object> answers(Path packs, Path pack, QuestionFile parent, List<QuestionFile.Question> asking)
            throws IOException {
        String packId = pack.getFileName().toString();
        return VerifyMain.withProduct(packs, pack, parent, (http, steps) -> {
            Map<String, Object> answers = new LinkedHashMap<>();
            for (QuestionFile.Question question : asking) {
                try {
                    answers.put(question.id(), RegressionAnswers.expect(packId, http, question, steps));
                }
                catch (RegressionAnswers.Unanswerable e) {
                    answers.put(question.id(), e.getMessage());
                }
            }
            return answers;
        });
    }

    // ── 도우미 ────────────────────────────────────────────────────

    /** Pack 의 이름으로 그 폴더를 찾는다. 이름은 packs/ 바로 아래의 폴더의 이름이어야 한다. */
    private static Path packFolder(Path packs, String packId, List<String> lines) throws IOException {
        for (Path pack : VerifyMain.packFolders(packs)) {
            if (pack.getFileName().toString().equals(packId) && Files.isRegularFile(pack.resolve("pack.ttl"))) {
                return pack;
            }
        }
        lines.add("[실패] Pack " + packId + " 이(가) 없습니다. packs/ 바로 아래의 폴더의 이름을 적으세요 (정의 파일 pack.ttl 이 있어야 합니다).");
        return null;
    }

    /** Pack 의 질문 파일. 이름으로 찾는다. 읽지 못한 파일은 없다 (그 문제는 bash verify/run.sh 가 알린다). */
    private static Map<String, QuestionFile> parents(Path pack) throws IOException {
        Map<String, QuestionFile> parents = new LinkedHashMap<>();
        for (QuestionFile file : VerifyMain.readPack(pack).files()) {
            parents.put(file.fileName(), file);
        }
        return parents;
    }

    /**
     * Pack 의 질문 파일 가운데 읽지 못한 것을 알린다. 그 시나리오의 회귀 질문은 만들지도 고정하지도 못한다: 말없이 건너뛰지 않는다.
     *
     * @return 읽지 못한 것이 있는가
     */
    private static boolean unreadable(Path pack, List<String> lines) throws IOException {
        List<String> problems = VerifyMain.readPack(pack).problems();
        for (String problem : problems) {
            lines.add("[실패] 질문 파일의 문제 (그 시나리오의 회귀 질문은 다루지 못했습니다): " + problem);
        }
        return !problems.isEmpty();
    }

    private static QuestionFile read(Path path, String shown, Map<String, QuestionFile> parents) {
        QuestionFile parent = parents.get(path.getFileName().toString());
        if (parent == null) {
            throw new QuestionFileException(shown + ": 이름이 같은 질문 파일이 없습니다 (읽지 못했거나 없다). 회귀 질문의 파일은 questions/ 의"
                    + " 질문 파일과 같은 이름으로 둡니다.");
        }
        return QuestionFile.readRegression(path, shown, parent);
    }

    /** Pack 의 questions/regression/ 에 있는 파일 (yaml, yml). 이름의 글자 코드 순. 폴더가 없으면 비어 있다. */
    private static List<Path> regressionFiles(Path pack) throws IOException {
        Path folder = pack.resolve("questions").resolve("regression");
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> children = Files.list(folder)) {
            return children.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".yaml") || path.getFileName().toString().endsWith(".yml"))
                .sorted(java.util.Comparator.comparing(path -> path.getFileName().toString(), Evaluator.CODE_POINT_ORDER))
                .toList();
        }
    }
}
