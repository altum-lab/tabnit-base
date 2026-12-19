package com.altumlab.tabnit.verify;

import com.altumlab.tabnit.api.TabnitApiApplication;
import com.altumlab.tabnit.common.Role;
import com.altumlab.tabnit.common.UserAccounts;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * AI 기능 (30 기능 밖의 일곱째 묶음)의 합격 기준의 시험을 돌린다 (D4 3절 "일곱째 묶음의 합격 기준", D2 AD-621, 카드 N-05).
 * 명령은 {@code bash verify/assist.sh} 다. <b>30 기능의 합격 기준 ({@link AcceptanceMain})과도, 문서 통합의 것
 * ({@link DocumentAcceptanceMain})과도 따로다</b>: 읽는 폴더도, 세는 수도 따로다.
 *
 * <p>Pack 의 {@code questions/assist/} 에 기능마다 정답 파일이 하나씩 있다 ({@code 7-1.yaml} …). 빈 저장소로 <b>모델 자리와
 * AI 도우미를 켠</b> 제품을 띄우고 (문서 통합은 켜지 않는다), Pack 을 적재하고, 정답 파일이 가리킨 시나리오 (검증 질문의 것)의
 * 판을 차례로 넣은 뒤, 확인마다 제품에 HTTP 로 묻고 정답과 견준다. 확인은 기능의 번호의 차례, 그 안에서는 적힌 차례로 돈다. 모델은 이 실행기가 띄우는 흉내 낸 모델이다
 * ({@link FakeModel}): 확인이 적어 둔 답을 차례로 준다. <b>모델의 글은 정답이 아니다</b>: 견주는 것은 제품이 읽어 실은 자료,
 * 모델에 나간 것, 감사 기록이다. 확인이 {@code product: default} 로 가리키면 <b>기본 설정의 제품</b> (AI 기능이 꺼져 있다)을
 * 따로 띄워 묻는다: 꺼져 있으면 화면과 API 가 지금과 같고 모델을 부르지 않는 것을 본다. {@code product: documents} 로 가리키면
 * <b>문서 통합까지 켠 제품</b>을 따로 띄워 묻는다 (카드 N-12): 문서 화면을 보고, 저장된 것을 바꾸는 확인을 여기에 둔다.
 * 끝에, API 규격이 약속한 AI 도우미의 화면과 정해진 물음 가운데 어느 Pack 의 정답 파일도 답을 받는 확인으로 묻지 않는 것이
 * 있으면 실패로 알린다. Pack 을 가리지 않는다.
 */
public final class AssistAcceptanceMain {

    private static final Instant START = Instant.parse("2026-07-01T00:00:00Z");

    /** 일곱째 묶음의 기능 (D1 3절 "일곱째 묶음: AI 기능"). 정답 파일이 없는 기능은 그렇다고 보고한다. */
    static final List<String> FEATURES = List.of("7-1", "7-2", "7-3", "7-4", "7-5", "7-6", "7-7");

    /** 정답 파일의 폴더 (Pack 의 questions/ 아래). */
    static final String FOLDER = "assist";

    /** 확인의 product 에 적는 값: 기본 설정 (AI 기능이 꺼짐)의 제품에 묻는다. 적지 않으면 AI 기능을 켠 제품에 묻는다. */
    static final String DEFAULT_PRODUCT = "default";

    /** 확인이 문서 통합까지 켠 제품 (모델 자리, AI 도우미, 문서 통합)에 묻는다고 적는 값 (카드 N-12). */
    static final String DOCUMENTS_PRODUCT = "documents";

    /** 문서의 개정을 올리는 확인이 적는 항목 (문서 통합의 합격 기준의 차례의 upload 와 같다). */
    private static final Set<String> UPLOAD = Set.of("documentType", "documentNo", "title", "revisionNo", "validFrom", "file");

    /**
     * API 규격이 약속한 AI 도우미의 화면과 정해진 물음.
     *
     * @param screens {@code AssistantQuestion.screen} 의 값 (규격에 적힌 차례)
     * @param questionIds {@code AssistantQuestion.questionId} 의 값 (null 은 뺀다)
     */
    record Promised(List<String> screens, List<String> questionIds) {
    }

    /** 글자 안의 {이름}. 이름은 영어 글자, 숫자, 밑줄, 붙임표다. */
    private static final Pattern NAME = Pattern.compile("\\{([A-Za-z][A-Za-z0-9_-]*)}");

    private AssistAcceptanceMain() {
    }

    /** @param args 저장소의 Pack 폴더 (packs/), 보고를 적을 파일, API 규격의 파일 (docs/api/openapi.yaml) */
    public static void main(String[] args) throws IOException {
        if (args.length != 3) {
            System.err.println("쓰는 법: AssistAcceptanceMain <Pack 폴더> <보고를 적을 파일> <API 규격의 파일>. 보통은 bash verify/assist.sh 로"
                    + " 돌린다.");
            System.exit(2);
        }
        Path packs = Path.of(args[0]).toRealPath();
        StringBuilder report = new StringBuilder();
        boolean failed = false;
        int ran = 0;
        List<AcceptanceFile> all = new ArrayList<>();
        for (Path pack : VerifyMain.packFolders(packs)) {
            Path folder = pack.resolve("questions").resolve(FOLDER);
            if (!Files.isDirectory(folder)) {
                continue;
            }
            ran++;
            failed |= runPack(pack, folder, report, all);
        }
        if (ran == 0) {
            failed = true;
            report.append("실패  AI 기능의 합격 기준의 정답 폴더 (questions/").append(FOLDER).append("/)가 있는 Pack 이 없습니다: ").append(packs)
                .append('\n');
        }
        // 규격이 약속한 화면과 정해진 물음 가운데 어느 Pack 의 정답 파일도 묻지 않는 것은 실패다 (카드 N-12): 화면을 붙인 변경이
        // 확인을 더하지 않으면 여기서 걸린다.
        if (ran > 0) {
            List<String> missing;
            try {
                missing = uncovered(promised(Path.of(args[2])), all);
            }
            catch (IllegalStateException e) {
                missing = List.of(e.getMessage());
            }
            for (String line : missing) {
                failed = true;
                report.append("실패  ").append(line).append('\n');
            }
            if (missing.isEmpty()) {
                report.append("API 규격의 AI 도우미의 화면과 정해진 물음마다 답을 받는 확인이 있습니다.\n");
            }
        }
        report.append(failed ? "결과: 실패\n" : "결과: 통과 (통과해야 하는 확인이 모두 통과했고, 아직 통과하지 않는 확인은 그대로입니다)\n");
        Path out = Path.of(args[1]);
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.writeString(out, report.toString(), StandardCharsets.UTF_8);
        System.out.print(report);
        System.out.flush();
        System.exit(failed ? 1 : 0);
    }

    /**
     * API 규격에서 AI 도우미의 화면과 정해진 물음을 읽는다.
     *
     * @throws IllegalStateException 규격을 읽지 못하거나 그 자리가 없을 때 (빈 목록으로 읽어 "빠진 것이 없다"고 하지 않는다)
     */
    static Promised promised(Path spec) {
        Object root;
        try {
            LoaderOptions options = new LoaderOptions();
            options.setCodePointLimit(64 * 1024 * 1024);
            root = new Yaml(new SafeConstructor(options)).load(Files.readString(spec, StandardCharsets.UTF_8));
        }
        catch (IOException | RuntimeException e) {
            throw new IllegalStateException("API 규격을 읽지 못했습니다 (" + spec + "): " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        Object properties = DocumentAcceptanceMain.at(root, "components.schemas.AssistantQuestion.properties");
        List<String> screens = AcceptanceChecks.list(AcceptanceChecks.field(AcceptanceChecks.field(properties, "screen"), "enum")).stream()
            .filter(java.util.Objects::nonNull).map(String::valueOf).toList();
        List<String> questionIds = AcceptanceChecks.list(AcceptanceChecks.field(AcceptanceChecks.field(properties, "questionId"), "enum"))
            .stream().filter(java.util.Objects::nonNull).map(String::valueOf).toList();
        if (screens.isEmpty() || questionIds.isEmpty()) {
            throw new IllegalStateException("API 규격 (" + spec + ")에 AssistantQuestion 의 screen 이나 questionId 의 값이 없습니다."
                    + " 규격의 그 자리가 바뀌었으면 이 실행기를 맞춥니다.");
        }
        return new Promised(screens, questionIds);
    }

    /**
     * 규격이 약속한 화면과 정해진 물음 가운데 정답 파일들이 묻지 않는 것. <b>답을 받는 확인만 친다</b>: AI 기능을 켠 제품에 묻고
     * 흐름이 시작되는 (상태 200 을 기다리는) 물음이고, 통과해야 하는 확인이며, 모델이 답하는 확인이다. 거부를 보는 확인, 기본 설정의
     * 제품에 묻는 확인, '아직 통과하지 않음'으로 표시한 확인, 모델이 답하지 않는 동안의 확인은 그 물음이 자료를 읽는 것을 보지 않는다.
     * 모든 Pack 의 정답 파일을 합쳐 본다: 어느 물음을 어느 Pack 에 두는가는 D4 가 정한다.
     *
     * @return 빠진 것을 알리는 줄 (화면, 정해진 물음의 차례). 없으면 빈 목록
     */
    static List<String> uncovered(Promised promised, List<AcceptanceFile> files) {
        Set<String> screens = new java.util.HashSet<>();
        Set<String> questionIds = new java.util.HashSet<>();
        for (AcceptanceFile file : files) {
            for (AcceptanceFile.Check check : file.checks()) {
                Map<String, Object> body = check.body();
                boolean answered = check.kind().equals("assist-ask") && AcceptanceFile.PASS.equals(check.status())
                        && body.get("model") == null && !DEFAULT_PRODUCT.equals(body.get("product"))
                        && (body.get("expectStatus") == null || AcceptanceChecks.number(body.get("expectStatus")) == 200)
                        && body.get("ask") instanceof Map<?, ?>;
                if (!answered) {
                    continue;
                }
                Map<String, Object> ask = AcceptanceChecks.map(body.get("ask"));
                if (ask.get("screen") != null) {
                    screens.add(String.valueOf(ask.get("screen")));
                }
                if (ask.get("questionId") != null) {
                    questionIds.add(String.valueOf(ask.get("questionId")));
                }
            }
        }
        List<String> lines = new ArrayList<>();
        List<String> noScreen = promised.screens().stream().filter(screen -> !screens.contains(screen)).toList();
        if (!noScreen.isEmpty()) {
            lines.add("API 규격의 AI 도우미의 화면 가운데 답을 받는 확인이 없는 것 " + noScreen.size() + ": " + String.join(", ", noScreen)
                    + ". 그 화면의 확인을 정답 파일 (questions/" + FOLDER + "/)에 더합니다.");
        }
        List<String> noQuestion = promised.questionIds().stream().filter(id -> !questionIds.contains(id)).toList();
        if (!noQuestion.isEmpty()) {
            lines.add("API 규격의 정해진 물음 가운데 답을 받는 확인이 없는 것 " + noQuestion.size() + ": " + String.join(", ", noQuestion)
                    + ". 그 물음의 확인을 정답 파일 (questions/" + FOLDER + "/)에 더합니다.");
        }
        return lines;
    }

    /**
     * @param read 읽은 정답 파일을 모으는 곳 (규격의 화면과 물음이 빠졌는지를 모든 Pack 의 것으로 본다)
     * @return 실패했는가
     */
    private static boolean runPack(Path pack, Path folder, StringBuilder report, List<AcceptanceFile> read) throws IOException {
        String packId = pack.getFileName().toString();
        report.append("Pack: ").append(packId).append("   AI 기능 (일곱째 묶음)의 합격 기준의 시험\n");
        List<AcceptanceFile> files = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        try (Stream<Path> children = Files.list(folder)) {
            for (Path path : children.filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().matches("7-\\d+\\.yaml"))
                .sorted(Comparator.comparing(p -> p.getFileName().toString(), Evaluator.CODE_POINT_ORDER)).toList()) {
                try {
                    files.add(AcceptanceFile.read(path));
                }
                catch (QuestionFileException e) {
                    problems.add(e.getMessage());
                }
            }
        }
        files.sort(Comparator.comparingInt(file -> FEATURES.indexOf(file.feature())));
        problems.addAll(problems(files));
        QuestionFile scenario = null;
        List<QuestionFile.Step> steps = List.of();
        if (problems.isEmpty() && !files.isEmpty()) {
            try {
                scenario = QuestionFile.read(pack.resolve("questions").resolve(files.get(0).scenario() + ".yaml"));
                steps = scenario.steps();
            }
            catch (QuestionFileException e) {
                problems.add(e.getMessage());
            }
        }
        for (String problem : problems) {
            report.append("  실패  ").append(problem).append('\n');
        }
        if (!problems.isEmpty() || files.isEmpty()) {
            if (files.isEmpty() && problems.isEmpty()) {
                report.append("  실패  정답 파일 (7-1.yaml …)이 없습니다: ").append(folder).append('\n');
            }
            report.append('\n');
            return true;
        }
        read.addAll(files);
        Map<String, AcceptanceFile.User> users = new LinkedHashMap<>();
        files.forEach(file -> file.users().forEach(user -> users.putIfAbsent(user.loginId(), user)));
        List<AcceptanceFile.Check> checks = new ArrayList<>(files.stream().flatMap(file -> file.checks().stream()).toList());
        // 확인은 기능의 번호의 차례, 그 안에서는 적힌 차례로 돈다. 저장된 것을 바꾸는 확인은 뒤의 확인에 닿는다: 정답 파일이
        // 그 차례를 따져 적는다 (바꾸는 확인은 맨 뒤의 기능에 둔다).
        Map<String, AcceptanceChecks.Outcome> outcomes = new LinkedHashMap<>();
        // 제품은 셋까지 띄운다: AI 기능을 켠 것, 확인이 product: default 로 가리킨 기본 설정의 것 (AI 기능이 꺼져 있다), 확인이
        // product: documents 로 가리킨 문서 통합까지 켠 것 (카드 N-12). 그 제품의 확인이 없으면 그 제품은 띄우지 않는다.
        for (String product : java.util.Arrays.asList(null, DEFAULT_PRODUCT, DOCUMENTS_PRODUCT)) {
            List<AcceptanceFile.Check> mine = checks.stream()
                .filter(check -> java.util.Objects.equals(product, check.body().get("product"))).toList();
            if (mine.isEmpty()) {
                continue;
            }
            try {
                run(pack, steps, users, mine, outcomes, product);
            }
            catch (RuntimeException | IOException e) {
                // 제품을 띄우거나 차례대로 넣지 못했다: 돌리지 못한 확인은 모두 견주지 못한 것이다.
                String reason = "제품을 띄우거나 시나리오를 넣지 못했습니다: " + e.getClass().getSimpleName() + ": " + e.getMessage();
                mine.forEach(check -> outcomes.putIfAbsent(check.id(), AcceptanceChecks.Outcome.broken(reason)));
            }
        }

        boolean failed = false;
        int passedFeatures = 0;
        List<String> waiting = new ArrayList<>();
        for (AcceptanceFile file : files) {
            List<String> lines = new ArrayList<>();
            int ok = 0;
            int notYet = 0;
            boolean broken = false;
            for (AcceptanceFile.Check check : file.checks()) {
                AcceptanceChecks.Outcome outcome = outcomes.getOrDefault(check.id(), AcceptanceChecks.Outcome.broken("돌리지 못했습니다."));
                String mark = check.confirmed() == null ? "  [초안]" : "  [확정 " + check.confirmed() + "]";
                switch (AcceptanceChecks.verdict(check.status(), outcome)) {
                    case OK -> {
                        ok++;
                        lines.add("    통과                " + check.id() + "  " + check.title() + mark);
                    }
                    case NOT_YET -> {
                        notYet++;
                        lines.add("    아직 통과하지 않음  " + check.id() + "  " + check.title() + mark + "\n        까닭: " + check.reason()
                                + "\n        지금: " + outcome.detail());
                    }
                    case UNEXPECTED_PASS -> {
                        broken = true;
                        lines.add("    실패                " + check.id() + "  " + check.title()
                                + "\n        '아직 통과하지 않음'으로 표시한 확인이 통과했습니다. 정답 파일에서 표시를 떼세요 (status: pass).");
                    }
                    default -> {
                        broken = true;
                        lines.add("    실패                " + check.id() + "  " + check.title() + "\n        " + outcome.detail());
                    }
                }
            }
            for (AcceptanceFile.Unwritten part : file.unwritten()) {
                lines.add("    쓰지 못함           " + part.part() + ": " + part.reason());
                waiting.add(file.feature() + " " + part.part() + ": " + part.reason());
            }
            // 기능은 그 기준의 모든 부분에 확인이 있고 모두 통과할 때만 통과다 (30 기능의 것과 같은 규칙).
            String state = broken ? "실패" : notYet > 0 ? "아직 통과하지 않음"
                    : !file.unwritten().isEmpty() ? (ok > 0 ? "일부만 시험함" : "쓰지 못함") : ok > 0 ? "통과" : "쓰지 못함";
            failed |= broken;
            if (state.equals("통과")) {
                passedFeatures++;
            }
            report.append("  ").append(file.feature()).append(' ').append(file.title()).append("  →  ").append(state).append('\n');
            if (file.criterion() != null) {
                report.append("    기준: ").append(file.criterion()).append('\n');
            }
            lines.forEach(line -> report.append(line).append('\n'));
        }
        List<String> written = files.stream().map(AcceptanceFile::feature).toList();
        List<String> absent = FEATURES.stream().filter(feature -> !written.contains(feature)).toList();
        report.append("\n일곱째 묶음 (AI 기능) 기능 ").append(FEATURES.size()).append("개 가운데 통과 ").append(passedFeatures).append("개\n");
        if (!absent.isEmpty()) {
            report.append("  정답 파일이 없는 기능 ").append(absent.size()).append(": ").append(String.join(", ", absent)).append('\n');
        }
        long all = files.stream().mapToLong(file -> file.checks().size()).sum();
        long confirmed = files.stream().flatMap(file -> file.checks().stream()).filter(check -> check.confirmed() != null).count();
        report.append("확인 ").append(all).append("개 가운데 대표가 정답을 확정한 것 ").append(confirmed).append("개, 초안 ").append(all - confirmed)
            .append("개\n");
        if (!waiting.isEmpty()) {
            report.append("쓰지 못한 것 ").append(waiting.size()).append("건:\n");
            waiting.forEach(line -> report.append("  ").append(line).append('\n'));
        }
        report.append('\n');
        return failed;
    }

    /** 정답 파일들의 꼴에서 틀린 것. 틀린 것이 있으면 돌리지 않는다. */
    static List<String> problems(List<AcceptanceFile> files) {
        List<String> problems = new ArrayList<>();
        for (AcceptanceFile file : files) {
            if (!FEATURES.contains(file.feature())) {
                problems.add(file.fileName() + ": 일곱째 묶음의 기능의 번호가 아닙니다: " + file.feature());
            }
            if (!file.scenario().equals(files.get(0).scenario())) {
                problems.add(file.fileName() + ": 시나리오가 " + files.get(0).fileName() + " 의 것 (" + files.get(0).scenario() + ")과 다릅니다: "
                        + file.scenario() + ". 이 실행기는 Pack 마다 시나리오 하나를 넣는다.");
            }
            for (AcceptanceFile.Check check : file.checks()) {
                if (!check.kind().startsWith("assist-")) {
                    problems.add(file.fileName() + ": " + check.id() + " 의 종류 " + check.kind() + " 는 이 실행기가 돌리지 않습니다"
                            + " (assist- 로 시작하는 종류만 돌린다).");
                }
                problems.addAll(bodyProblems(file.fileName(), check));
                // 모델에 나간 것이 없어야 하는 확인은 호출의 수를 적어야 한다 (0 이 정답일 수 있다).
                if (check.kind().equals("assist-model-calls")
                        && !(AcceptanceChecks.map(check.body().get("expectModel")).get("calls") instanceof Number)) {
                    problems.add(file.fileName() + ": " + check.id() + " 에 expectModel.calls (모델이 받을 호출의 수)가 없습니다.");
                }
            }
        }
        List<String> ids = files.stream().flatMap(file -> file.checks().stream()).map(AcceptanceFile.Check::id).toList();
        ids.stream().filter(id -> ids.indexOf(id) != ids.lastIndexOf(id)).distinct()
            .forEach(id -> problems.add("확인의 번호 " + id + " 이(가) 겹칩니다."));
        return problems;
    }

    /** 어느 종류의 확인에나 적을 수 있는 항목. */
    private static final Set<String> COMMON = Set.of("id", "title", "kind", "status", "reason", "sources", "confirmed", "as", "product",
            "model", "names", "expectStatus", "expect", "expectModel", "expectAudit");

    /** 종류마다 더 적을 수 있는 항목. */
    private static final Map<String, Set<String>> MORE = Map.of(
            "assist-ask", Set.of("ask", "modelReplies", "expectReading", "expectLines", "sameAs"),
            "assist-get", Set.of("path", "query", "remember", "modelReplies"),
            "assist-post", Set.of("path", "query", "json", "remember", "modelReplies"),
            "assist-edition", Set.of("edition"),
            "assist-upload", Set.of("upload"),
            "assist-compare", Set.of("compare", "remember"),
            "assist-model-calls", Set.of());

    /**
     * 확인 하나의 항목에서 틀린 것. <b>모르는 항목은 틀린 정답 파일이다</b>: 이름을 잘못 적은 항목 (expectLine 따위)이 말없이
     * 빠져 그 확인이 견주지 않고 통과하는 일이 없게 한다. 견줄 것을 하나도 적지 않은 확인도 받지 않는다.
     */
    static List<String> bodyProblems(String fileName, AcceptanceFile.Check check) {
        List<String> problems = new ArrayList<>();
        String where = fileName + ": " + check.id();
        Map<String, Object> body = check.body();
        Set<String> more = MORE.get(check.kind());
        if (more == null) {
            return problems;
        }
        unknown(where, body, COMMON, more, problems);
        if (body.get("product") != null && !DEFAULT_PRODUCT.equals(body.get("product"))
                && !DOCUMENTS_PRODUCT.equals(body.get("product"))) {
            problems.add(where + " 의 product 는 " + DEFAULT_PRODUCT + " 나 " + DOCUMENTS_PRODUCT
                    + " 만 적습니다 (적지 않으면 AI 기능만 켠 제품이다): " + body.get("product"));
        }
        if (check.kind().equals("assist-compare")) {
            // 데이터 계약의 견주기: 올릴 규격의 파일은 Pack 의 폴더 안의 것이다. after 는 꼭 있어야 한다.
            if (!(body.get("compare") instanceof Map<?, ?> compare) || !(compare.get("after") instanceof String)) {
                problems.add(where + " 에 compare 의 after (뒤의 판의 규격의 파일)가 없습니다.");
            }
            else {
                unknown(where + " 의 compare", AcceptanceChecks.map(compare), Set.of("after", "before"), Set.of("after"), problems);
            }
        }
        if (check.kind().equals("assist-upload")) {
            // 문서의 개정은 문서 통합을 켠 제품에만 올린다. 올릴 것의 항목은 정해져 있다.
            if (!DOCUMENTS_PRODUCT.equals(body.get("product"))) {
                problems.add(where + " 는 문서를 올리는 확인입니다: product: documents 를 적습니다 (문서 통합을 켠 제품에만 올린다).");
            }
            if (!(body.get("upload") instanceof Map<?, ?>)) {
                problems.add(where + " 에 upload (올릴 문서의 개정)가 없습니다.");
            }
            else {
                Map<String, Object> upload = AcceptanceChecks.map(body.get("upload"));
                unknown(where + " 의 upload", upload, UPLOAD, Set.of(), problems);
                List<String> absent = UPLOAD.stream().sorted().filter(name -> upload.get(name) == null
                        || String.valueOf(upload.get(name)).isBlank()).toList();
                if (!absent.isEmpty()) {
                    problems.add(where + " 의 upload 에 없는 항목: " + String.join(", ", absent));
                }
            }
        }
        if (body.get("model") != null && !"down".equals(body.get("model"))) {
            problems.add(where + " 의 model 은 down 만 적습니다 (적지 않으면 모델이 답한다): " + body.get("model"));
        }
        unknown(where + " 의 expectModel", AcceptanceChecks.map(body.get("expectModel")),
                Set.of("calls", "tools", "contains", "neverContains"), Set.of(), problems);
        if (body.get("expectModel") != null) {
            Map<String, Object> model = AcceptanceChecks.map(body.get("expectModel"));
            // 견줄 것이 없는 expectModel 은 받지 않는다. 도구만 적으면 요청이 없을 때 빈 목록과 같아 보인다: 호출의 수를 함께 적는다.
            if (model.get("calls") == null && model.get("tools") == null && AcceptanceChecks.list(model.get("contains")).isEmpty()
                    && AcceptanceChecks.list(model.get("neverContains")).isEmpty()) {
                problems.add(where + " 의 expectModel 에 견줄 것 (calls, tools, contains, neverContains)이 없습니다.");
            }
            if (model.get("tools") != null && model.get("calls") == null) {
                problems.add(where + " 의 expectModel 에 tools 를 적었으면 calls (호출의 수)도 적습니다.");
            }
        }
        // expectAudit 는 묶음 하나나 그 목록이다 (기능의 이름마다 하나: 묻기의 줄과 읽기의 줄을 함께 볼 때. 카드 N-10).
        for (Object one : audits(body.get("expectAudit"))) {
            if (!(one instanceof Map<?, ?>)) {
                problems.add(where + " 의 expectAudit 는 이름과 값의 묶음이나 그 목록으로 적습니다.");
                continue;
            }
            Map<String, Object> audit = AcceptanceChecks.map(one);
            unknown(where + " 의 expectAudit", audit, Set.of("action", "contains", "neverContains"), Set.of(), problems);
            // 기능의 이름이 없으면 감사 기록을 읽는 조회 자신의 줄이 섞여 "줄이 없다"를 잡지 못한다.
            if (audit.get("action") == null || String.valueOf(audit.get("action")).isBlank()) {
                problems.add(where + " 의 expectAudit 에 action (볼 기능의 이름)이 없습니다.");
            }
            if (audit.get("contains") == null && audit.get("neverContains") == null) {
                problems.add(where + " 의 expectAudit 에 견줄 것 (contains, neverContains)이 없습니다.");
            }
        }
        for (Object item : AcceptanceChecks.list(body.get("sameAs"))) {
            unknown(where + " 의 sameAs", AcceptanceChecks.map(item), Set.of("fact", "path", "query", "count", "order", "fields"), Set.of(),
                    problems);
        }
        for (Object item : AcceptanceChecks.list(body.get("expectLines"))) {
            unknown(where + " 의 expectLines", AcceptanceChecks.map(item), Set.of("fact", "lines"), Set.of(), problems);
        }
        for (String list : List.of("sameAs", "expectLines", "expectReading", "modelReplies")) {
            if (body.get(list) != null && !(body.get(list) instanceof List<?>)) {
                problems.add(where + " 의 " + list + " 는 목록으로 적습니다.");
            }
        }
        if (body.get("expectAudit") instanceof List<?> many && many.isEmpty()) {
            problems.add(where + " 의 expectAudit 의 목록이 비어 있습니다.");
        }
        for (String map : List.of("expect", "expectModel", "names", "remember", "query")) {
            if (body.get(map) != null && !(body.get(map) instanceof Map<?, ?>)) {
                problems.add(where + " 의 " + map + " 는 이름과 값의 묶음으로 적습니다.");
            }
        }
        // 묻기만 하고 견줄 것이 없는 확인은 받지 않는다: AI 도우미의 답은 실패해도 상태가 200 이다.
        // 상태만 적은 것은 견줄 것으로 친다. AI 도우미의 물음의 200 은 아니다 (흐름이 시작되면 늘 200 이다).
        boolean statusSays = body.get("expectStatus") instanceof Number status
                && !(check.kind().equals("assist-ask") && status.intValue() == 200);
        if (Set.of("assist-ask", "assist-get").contains(check.kind()) && !statusSays
                && AcceptanceChecks.map(body.get("expect")).isEmpty() && body.get("expectReading") == null
                && AcceptanceChecks.list(body.get("expectLines")).isEmpty() && AcceptanceChecks.list(body.get("sameAs")).isEmpty()
                && body.get("expectModel") == null && body.get("expectAudit") == null) {
            problems.add(where + " 에 견줄 것이 없습니다 (expect, expectStatus, expectReading, expectLines, sameAs, expectModel, expectAudit"
                    + " 가운데 하나 이상을 적습니다).");
        }
        return problems;
    }

    /** expectAudit 에 적은 것들: 묶음 하나면 그것 하나, 목록이면 그 항목들, 없으면 빈 목록. */
    static List<?> audits(Object expectAudit) {
        return expectAudit == null ? List.of() : expectAudit instanceof List<?> many ? many : List.of(expectAudit);
    }

    private static void unknown(String where, Map<String, Object> body, Set<String> known, Set<String> more, List<String> problems) {
        for (String name : body.keySet()) {
            if (!known.contains(name) && !more.contains(name)) {
                problems.add(where + " 에 모르는 항목이 있습니다: " + name + ". 이름을 잘못 적었는지 봅니다.");
            }
        }
    }

    /**
     * @param which 띄울 제품: null 이면 모델 자리와 AI 도우미를 켠 것, {@value #DEFAULT_PRODUCT} 이면 기본 설정의 것 (모두 꺼져
     *        있다), {@value #DOCUMENTS_PRODUCT} 이면 모델 자리와 AI 도우미에 문서 통합까지 켠 것
     */
    private static void run(Path pack, List<QuestionFile.Step> steps, Map<String, AcceptanceFile.User> users,
            List<AcceptanceFile.Check> checks, Map<String, AcceptanceChecks.Outcome> outcomes, String which) throws IOException {
        boolean enabled = !DEFAULT_PRODUCT.equals(which);
        String packId = pack.getFileName().toString();
        Path work = Files.createTempDirectory("tabnit-assist-acceptance-");
        try (PostgreSQLContainer database = new PostgreSQLContainer(com.altumlab.tabnit.common.testing.TestDatabaseImage.get());
                FakeModel model = new FakeModel()) {
            Path copy = work.resolve("packs").resolve(packId);
            copyFolder(pack, copy);
            database.start();
            Map<String, Object> settings = new LinkedHashMap<>();
            settings.put("spring.datasource.url", database.getJdbcUrl());
            settings.put("spring.datasource.username", database.getUsername());
            settings.put("spring.datasource.password", database.getPassword());
            settings.put("server.port", "0");
            settings.put("tabnit.packs-dir", work.resolve("packs").toString());
            // 모델 자리와 AI 도우미를 켠다 (둘 다 기본은 꺼짐이다). 문서 통합은 켜지 않는다: 따로 켜는 것이다 (D2 AD-619).
            // 모델은 이 실행기가 띄운 흉내 낸 모델이다: 실제 모델을 부르지 않는다.
            // 기본 설정의 제품에는 아무것도 적지 않는다: 흉내 낸 모델은 떠 있지만 제품이 그 주소를 모른다.
            if (enabled) {
                settings.put("tabnit.model.enabled", "true");
                settings.put("tabnit.model.base-url", model.baseUrl());
                settings.put("tabnit.model.chat-model", FakeModel.CHAT_MODEL);
                settings.put("tabnit.assistant.enabled", "true");
            }
            // 문서 통합까지 켠 제품: 문서의 원문은 이 실행의 임시 폴더에 둔다 (끝나면 지운다).
            if (DOCUMENTS_PRODUCT.equals(which)) {
                settings.put("tabnit.documents.enabled", "true");
                settings.put("tabnit.documents.volume-dir", Files.createDirectories(work.resolve("originals")).toString());
            }
            settings.put("spring.main.banner-mode", "off");
            settings.put("logging.level.root", "WARN");
            Clock clock = new SteppingClock();
            try (ConfigurableApplicationContext product = new SpringApplicationBuilder(TabnitApiApplication.class)
                .properties(settings)
                .initializers(context -> context.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
                    @Override
                    public Object postProcessAfterInitialization(Object bean, String beanName) {
                        return bean instanceof Clock ? clock : bean;
                    }
                }))
                .run()) {
                int port = Integer.parseInt(product.getEnvironment().getProperty("local.server.port"));
                UserAccounts accounts = product.getBean(UserAccounts.class);
                Map<String, String> passwords = new LinkedHashMap<>();
                String admin = "assist-acceptance-admin";
                passwords.put(admin, UUID.randomUUID().toString());
                accounts.create(admin, passwords.get(admin), Role.ALL, START);
                for (AcceptanceFile.User user : users.values()) {
                    passwords.put(user.loginId(), UUID.randomUUID().toString());
                    java.util.EnumSet<Role> roles = java.util.EnumSet.noneOf(Role.class);
                    user.roles().forEach(name -> roles.add(Role.valueOf(name)));
                    accounts.create(user.loginId(), passwords.get(user.loginId()), roles, START);
                }
                Map<String, HttpProduct> sessions = new LinkedHashMap<>();
                java.util.function.Function<String, HttpProduct> as = loginId -> sessions.computeIfAbsent(loginId, id -> {
                    if (!passwords.containsKey(id)) {
                        throw new IllegalStateException("정답 파일의 users 에 없는 사용자입니다: " + id);
                    }
                    HttpProduct http = new HttpProduct(port);
                    Product.Reply login = http.login(id, passwords.get(id));
                    if (login.status() != 200) {
                        throw new IllegalStateException(id + " 로 로그인하지 못했습니다: HTTP " + login.status());
                    }
                    return http;
                });
                HttpProduct http = as.apply(admin);
                Product.Reply loaded = http.loadPack(packId);
                if (loaded.status() != 200) {
                    throw new IllegalStateException("Pack 을 적재하지 못했습니다: HTTP " + loaded.status() + " " + loaded.body());
                }
                Map<Integer, Product.Reply> replies = new LinkedHashMap<>();
                for (QuestionFile.Step step : steps) {
                    Path data = copy.resolve(step.file()).normalize();
                    if (!data.startsWith(copy) || !Files.isRegularFile(data)) {
                        throw new IllegalStateException("시나리오 " + step.step() + "단계의 파일이 Pack 폴더 안에 없습니다: " + step.file());
                    }
                    Product.Reply reply = http.submitEdition(packId, step.inputSource(), step.effectiveDate(),
                            data.getFileName().toString(), Files.readAllBytes(data));
                    if (reply.status() != 200 || !"ACCEPTED".equals(AcceptanceChecks.field(reply.body(), "outcome"))) {
                        throw new IllegalStateException("시나리오의 " + step.step() + "단계를 넣지 못했습니다: HTTP " + reply.status() + " "
                                + reply.body());
                    }
                    replies.put(step.step(), reply);
                }
                // 확인들이 함께 쓰는 이름: {pack} 과, 확인이 remember 로 적어 둔 것.
                Map<String, String> remembered = new LinkedHashMap<>();
                remembered.put("pack", packId);
                Run context = new Run(packId, copy, http, admin, as, replies, model, remembered);
                for (AcceptanceFile.Check check : checks) {
                    AcceptanceChecks.Outcome outcome;
                    try {
                        outcome = evaluate(check, context);
                    }
                    catch (RuntimeException e) {
                        outcome = AcceptanceChecks.Outcome.broken("확인을 돌리다 오류가 났습니다: " + e.getClass().getSimpleName() + ": " + e.getMessage());
                    }
                    finally {
                        model.chatMessages(List.of());
                        model.down(false);
                    }
                    outcomes.put(check.id(), outcome);
                }
            }
        }
        finally {
            deleteFolder(work);
        }
    }

    /**
     * 확인이 쓰는 것.
     *
     * @param packDir 제품이 읽는 Pack 의 사본
     * @param steps 시나리오의 단계마다 판 올리기의 답
     * @param remembered 확인들이 함께 쓰는 이름과 값
     */
    private record Run(String packId, Path packDir, HttpProduct adminHttp, String admin, java.util.function.Function<String, HttpProduct> as,
            Map<Integer, Product.Reply> steps, FakeModel model, Map<String, String> remembered) {
    }

    private static AcceptanceChecks.Outcome evaluate(AcceptanceFile.Check check, Run run) {
        Map<String, Object> body = check.body();
        String who = body.get("as") == null ? run.admin() : String.valueOf(body.get("as"));
        HttpProduct http = run.as().apply(who);
        // 이 확인의 이름: 함께 쓰는 것에, 이 확인이 names 로 적은 것 (변동, 조치, 판을 시나리오의 말로 가리킨 것)을 더한다.
        Map<String, String> names = new LinkedHashMap<>(run.remembered());
        for (Map.Entry<String, Object> entry : AcceptanceChecks.map(body.get("names")).entrySet()) {
            names.put(entry.getKey(), pointed(entry.getValue(), names, run));
        }
        run.model().down("down".equals(body.get("model")));
        run.model().chatMessages(messages(AcceptanceChecks.list(body.get("modelReplies")), names));
        int askedBefore = run.model().asked().size();
        int callsBefore = run.model().calls().size();
        int auditBefore = body.get("expectAudit") == null ? 0 : highestAudit(run, who);
        int expectedStatus = body.get("expectStatus") == null ? 200 : ((Number) body.get("expectStatus")).intValue();
        Map<String, Object> expect = AcceptanceChecks.map(filled(body.get("expect") == null ? Map.of() : body.get("expect"), names));
        List<String> differences = new ArrayList<>();
        switch (check.kind()) {
            case "assist-model-calls" -> {
                // 이 확인보다 먼저 돈 것 (시나리오의 판 올리기와 앞의 확인들) 동안 모델이 받은 호출을 본다.
                callsBefore = 0;
                askedBefore = 0;
            }
            case "assist-edition" -> {
                // 시나리오의 뒤에 판 하나를 더 올린다 (저장된 것을 바꾼다). 파일은 Pack 의 폴더 안의 것이다.
                Map<String, Object> edition = AcceptanceChecks.map(body.get("edition"));
                Path data = run.packDir().resolve(String.valueOf(edition.get("file"))).normalize();
                if (!data.startsWith(run.packDir()) || !Files.isRegularFile(data)) {
                    return AcceptanceChecks.Outcome.broken("올릴 파일이 Pack 폴더 안에 없습니다: " + edition.get("file"));
                }
                Product.Reply reply;
                try {
                    reply = http.submitEdition(run.packId(), String.valueOf(edition.get("inputSource")),
                            java.time.LocalDate.parse(String.valueOf(edition.get("effectiveDate"))), data.getFileName().toString(),
                            Files.readAllBytes(data));
                }
                catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
                differences.addAll(differences(reply.status(), reply.body(), expectedStatus, expect));
            }
            case "assist-upload" -> {
                // 문서의 개정 하나를 올린다 (초안). 파일은 Pack 의 폴더 안의 것이다. 확정은 assist-post 로 한다.
                Map<String, Object> upload = AcceptanceChecks.map(filled(body.get("upload"), names));
                Path data = run.packDir().resolve(String.valueOf(upload.get("file"))).normalize();
                if (!data.startsWith(run.packDir()) || !Files.isRegularFile(data)) {
                    return AcceptanceChecks.Outcome.broken("올릴 파일이 Pack 폴더 안에 없습니다: " + upload.get("file"));
                }
                Map<String, String> fields = new LinkedHashMap<>();
                fields.put("packId", run.packId());
                for (String name : List.of("documentType", "documentNo", "title", "revisionNo", "validFrom")) {
                    fields.put(name, String.valueOf(upload.get(name)));
                }
                Product.Reply reply;
                try {
                    reply = http.postForm("/api/v1/documents", fields, data.getFileName().toString(), Files.readAllBytes(data));
                }
                catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
                differences.addAll(differences(reply.status(), reply.body(), expectedStatus, expect));
            }
            case "assist-compare" -> {
                // 데이터 계약의 견주기 (compareApiContract): Pack 의 폴더 안의 규격의 파일을 올려 견준다. before 가 없으면 제품의 규격과 견준다.
                Map<String, Object> compare = AcceptanceChecks.map(filled(body.get("compare"), names));
                Map<String, HttpProduct.Upload> files = new LinkedHashMap<>();
                for (String part : List.of("after", "before")) {
                    if (compare.get(part) == null) {
                        continue;
                    }
                    Path data = run.packDir().resolve(String.valueOf(compare.get(part))).normalize();
                    if (!data.startsWith(run.packDir()) || !Files.isRegularFile(data)) {
                        return AcceptanceChecks.Outcome.broken("견줄 파일이 Pack 폴더 안에 없습니다: " + compare.get(part));
                    }
                    try {
                        files.put(part, new HttpProduct.Upload(data.getFileName().toString(), Files.readAllBytes(data)));
                    }
                    catch (IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                }
                Product.Reply reply = http.postFiles("/api/v1/api-contract-comparisons", files);
                differences.addAll(differences(reply.status(), reply.body(), expectedStatus, expect));
                if (differences.isEmpty()) {
                    for (Map.Entry<String, Object> entry : AcceptanceChecks.map(body.get("remember")).entrySet()) {
                        Object value = DocumentAcceptanceMain.at(reply.body(), String.valueOf(entry.getValue()));
                        if (value == null) {
                            return AcceptanceChecks.Outcome.broken("remember 의 " + entry.getKey() + " 이(가) 답의 " + entry.getValue() + " 에 없습니다.");
                        }
                        run.remembered().put(entry.getKey(), String.valueOf(value));
                    }
                }
            }
            case "assist-get", "assist-post" -> {
                String address = address(body, names);
                Product.Reply reply = check.kind().equals("assist-get") ? http.get(address)
                        : http.postJson(address, DocumentAcceptanceMain.json(filled(body.get("json") == null ? Map.of() : body.get("json"), names)));
                differences.addAll(differences(reply.status(), reply.body(), expectedStatus, expect));
                if (differences.isEmpty()) {
                    for (Map.Entry<String, Object> entry : AcceptanceChecks.map(body.get("remember")).entrySet()) {
                        Object value = DocumentAcceptanceMain.at(reply.body(), String.valueOf(entry.getValue()));
                        if (value == null) {
                            return AcceptanceChecks.Outcome.broken("remember 의 " + entry.getKey() + " 이(가) 답의 " + entry.getValue() + " 에 없습니다.");
                        }
                        run.remembered().put(entry.getKey(), String.valueOf(value));
                    }
                }
            }
            case "assist-ask" -> {
                Map<String, Object> ask = AcceptanceChecks.map(filled(body.get("ask"), names));
                Product.Reply reply = http.postJson("/api/v1/assistant-answers", DocumentAcceptanceMain.json(ask));
                // 흐름이 시작된 답은 줄의 목록이다: 마지막 줄 (answer 나 failed)을 정답과 견준다. 그 전에 끝난 답은 Problem 이다.
                List<?> lines = AcceptanceChecks.list(reply.body());
                Object last = byLabel(
                        reply.body() instanceof List<?> ? (lines.isEmpty() ? Map.of() : lines.get(lines.size() - 1)) : reply.body());
                differences.addAll(differences(reply.status(), last, expectedStatus, expect));
                if (body.get("expectReading") != null) {
                    List<String> wanted = AcceptanceChecks.list(body.get("expectReading")).stream().map(String::valueOf).toList();
                    List<String> read = lines.stream().filter(line -> "reading".equals(AcceptanceChecks.field(line, "type")))
                        .map(line -> String.valueOf(AcceptanceChecks.field(line, "tool"))).toList();
                    if (!wanted.equals(read)) {
                        differences.add("읽은 도구의 차례 " + read + " (정답: " + wanted + ")");
                    }
                }
                for (Object item : AcceptanceChecks.list(body.get("expectLines"))) {
                    Map<String, Object> wanted = AcceptanceChecks.map(filled(item, names));
                    differences.addAll(linesDifferences(
                            DocumentAcceptanceMain.at(last, "facts[" + AcceptanceChecks.number(wanted.get("fact")) + "]"), wanted));
                }
                for (Object item : AcceptanceChecks.list(body.get("sameAs"))) {
                    Map<String, Object> same = AcceptanceChecks.map(filled(item, names));
                    Object fact = DocumentAcceptanceMain.at(last, "facts[" + AcceptanceChecks.number(same.get("fact")) + "]");
                    Product.Reply asked = http.get(address(same, names));
                    if (asked.status() != 200) {
                        differences.add("견줄 조회 " + same.get("path") + " 이(가) HTTP " + asked.status() + " 입니다.");
                        continue;
                    }
                    differences.addAll(sameAs(fact, asked.body(), same));
                }
            }
            default -> {
                return AcceptanceChecks.Outcome.broken("이 실행기가 모르는 종류입니다: " + check.kind());
            }
        }
        if (body.get("expectModel") != null) {
            List<String> asked = run.model().asked();
            List<String> calls = run.model().calls();
            differences.addAll(modelDifferences(AcceptanceChecks.map(filled(body.get("expectModel"), names)),
                    calls.subList(callsBefore, calls.size()), asked.subList(askedBefore, asked.size())));
        }
        if (body.get("expectAudit") != null) {
            List<?> since = auditSince(run, who, auditBefore);
            for (Object one : audits(body.get("expectAudit"))) {
                differences.addAll(auditDifferences(AcceptanceChecks.map(filled(one, names)), since));
            }
        }
        return differences.isEmpty() ? AcceptanceChecks.Outcome.pass() : AcceptanceChecks.Outcome.fail(String.join("; ", differences));
    }

    /** 답의 상태와, 정답에 적은 자리마다의 값을 견준다. 다른 것을 모두 적는다. */
    static List<String> differences(int status, Object reply, int expectedStatus, Map<String, Object> expect) {
        List<String> differences = new ArrayList<>();
        if (status != expectedStatus) {
            differences.add("HTTP " + status + " (정답: " + expectedStatus + ") " + reply);
            return differences;
        }
        for (Map.Entry<String, Object> entry : expect.entrySet()) {
            Object actual = DocumentAcceptanceMain.at(reply, entry.getKey());
            if (!DocumentAcceptanceMain.same(entry.getValue(), actual)) {
                differences.add(entry.getKey() + ": " + actual + " (정답: " + entry.getValue() + ")");
            }
            else if (entry.getValue() == null && !holds(reply, entry.getKey())) {
                // 정답이 null 인 자리: 답에 그 자리가 null 로 있어야 한다. 없는 자리 (잘못 적은 이름)는 같다고 보지 않는다.
                differences.add(entry.getKey() + ": 답에 그 자리가 없습니다 (정답: null 로 있어야 한다)");
            }
            else if (entry.getValue() instanceof List<?> && entry.getKey().contains("[*]") && !holdsEach(reply, entry.getKey())) {
                // 모두를 가리키는 자리 ([*]): 그 목록이 답에 있고 항목마다 그 자리가 있어야 한다. 잘못 적은 이름은 빈 목록이나
                // null 의 목록으로 읽혀 빈 목록, null 의 목록인 정답과 같아 보인다.
                differences.add(entry.getKey() + ": 답에 그 목록이나 항목의 그 자리가 없습니다");
            }
        }
        return differences;
    }

    /** 모두를 가리키는 자리 (이름[*].자리)에서, 그 목록이 답에 있고 항목마다 뒤의 자리가 있는가. [*] 가 여럿이면 안쪽까지 본다. */
    static boolean holdsEach(Object reply, String place) {
        int star = place.indexOf("[*]");
        if (star < 0) {
            return holds(reply, place);
        }
        String before = place.substring(0, star);
        String after = place.length() > star + 3 ? place.substring(star + 4) : "";
        if (!holds(reply, before) || !(DocumentAcceptanceMain.at(reply, before) instanceof List<?> items)) {
            return false;
        }
        return after.isEmpty() || items.stream().allMatch(item -> holdsEach(item, after));
    }

    /** 답에 그 자리가 있는가 (값이 null 이어도 있으면 있는 것이다). 마지막 토막이 목록의 자리이면 그 목록의 그 자리가 있는가다. */
    static boolean holds(Object reply, String place) {
        int cut = place.lastIndexOf('.');
        Object parent = cut < 0 ? reply : DocumentAcceptanceMain.at(reply, place.substring(0, cut));
        String last = place.substring(cut + 1);
        if (!(parent instanceof Map<?, ?> map)) {
            return false;
        }
        if (!last.contains("[")) {
            return map.containsKey(last);
        }
        Object items = map.get(last.substring(0, last.indexOf('[')));
        String index = last.substring(last.indexOf('[') + 1, last.length() - 1);
        return items instanceof List<?> list && index.matches("\\d+") && Integer.parseInt(index) < list.size();
    }

    /**
     * 답의 자료의 카드마다 항목을 이름으로 읽을 수 있게 field (이름과 값의 묶음)를 더한다: 정답이 {@code facts[0].field.기한} 으로
     * 적는다. 항목의 차례는 fields 에 그대로 있다. 카드가 없는 답은 그대로다.
     */
    static Object byLabel(Object answer) {
        if (!(answer instanceof Map<?, ?> map) || !(map.get("facts") instanceof List<?> facts)) {
            return answer;
        }
        List<Object> changed = new ArrayList<>();
        for (Object fact : facts) {
            Map<String, Object> one = new LinkedHashMap<>(AcceptanceChecks.map(fact));
            Map<String, Object> field = new LinkedHashMap<>();
            for (Object item : AcceptanceChecks.list(one.get("fields"))) {
                field.put(String.valueOf(AcceptanceChecks.field(item, "label")), AcceptanceChecks.field(item, "value"));
            }
            one.put("field", field);
            changed.add(one);
        }
        Map<String, Object> whole = new LinkedHashMap<>(AcceptanceChecks.map(answer));
        whole.put("facts", changed);
        return whole;
    }

    /**
     * 자료의 카드 하나의 줄을 정답과 견준다. lines 는 줄마다 그 줄에 들어 있어야 하는 글자들이다: 줄의 수가 같아야 하고, i 째
     * 줄에 i 째 글자들이 모두 글자 그대로 있어야 한다 (줄의 식별자처럼 실행마다 다른 것은 적지 않는다).
     */
    static List<String> linesDifferences(Object fact, Map<String, Object> wanted) {
        if (!(fact instanceof Map<?, ?>) || !(wanted.get("lines") instanceof List<?> expected)) {
            return List.of("견줄 자료의 카드 (facts[" + wanted.get("fact") + "])나 정답의 lines 가 없습니다.");
        }
        List<?> lines = AcceptanceChecks.list(AcceptanceChecks.field(fact, "lines"));
        if (lines.size() != expected.size()) {
            return List.of("카드 " + wanted.get("fact") + " 의 줄의 수 " + lines.size() + " (정답: " + expected.size() + ") " + lines);
        }
        List<String> differences = new ArrayList<>();
        for (int i = 0; i < expected.size(); i++) {
            for (Object text : expected.get(i) instanceof List<?> many ? many : List.of(expected.get(i))) {
                if (!String.valueOf(lines.get(i)).contains(String.valueOf(text))) {
                    differences.add("카드 " + wanted.get("fact") + " 의 " + (i + 1) + "째 줄에 " + text + " 이(가) 없습니다: " + lines.get(i));
                }
            }
        }
        return differences;
    }

    /**
     * 자료의 카드 하나가 화면이 부르는 조회의 답과 같은 수와 차례인가 (D2 AD-624: 화면과 AI 도우미의 답이 같은 자료에서 나온다).
     * count 는 그 조회의 답에서 줄의 수가 되는 자리 (예: relations[#])다. order 는 줄마다 들어 있어야 하는 값들의 자리 (예:
     * relations[*].target.entityKey)다: i 째 줄에 i 째 값이 글자 그대로 있어야 한다. 자리를 목록으로 여럿 적으면 그 차례로 이어
     * 붙인 것과 견준다. fields 는 카드의 항목의 이름마다 그 조회의
     * 답의 자리다 (예: 전체의 수 → total).
     */
    static List<String> sameAs(Object fact, Object asked, Map<String, Object> same) {
        List<String> differences = new ArrayList<>();
        if (!(fact instanceof Map<?, ?>)) {
            return List.of("견줄 자료의 카드 (facts[" + same.get("fact") + "])가 없습니다.");
        }
        if (same.get("count") == null && same.get("order") == null && same.get("fields") == null) {
            return List.of("sameAs 에 견줄 것 (count, order, fields)이 없습니다.");
        }
        List<?> lines = AcceptanceChecks.list(AcceptanceChecks.field(fact, "lines"));
        if (same.get("count") != null) {
            Object wanted = DocumentAcceptanceMain.at(asked, String.valueOf(same.get("count")));
            if (!DocumentAcceptanceMain.same(wanted, lines.size())) {
                differences.add("카드의 줄의 수 " + lines.size() + " (조회의 " + same.get("count") + ": " + wanted + ")");
            }
        }
        if (same.get("order") != null) {
            // 자리를 여럿 적으면 (목록) 그 차례로 이어 붙인 것이 줄의 차례다 (예: 유형들, 관계 유형들, 속성들이 한 카드에 차례로 실린다).
            List<Object> wanted = new ArrayList<>();
            boolean placed = true;
            for (Object place : same.get("order") instanceof List<?> places ? places : List.of(same.get("order"))) {
                // 그 목록이 조회의 답에 있어야 한다: 잘못 적은 이름은 빈 목록으로 읽혀, 자리를 여럿 적었을 때 다른 자리의 값이 수를
                // 채우고 넘어간다.
                String at = String.valueOf(place);
                int star = at.indexOf("[*]");
                if (star < 0 || !(DocumentAcceptanceMain.at(asked, at.substring(0, star)) instanceof List<?>)) {
                    differences.add("조회의 답에 order 의 자리 " + at + " 의 목록이 없습니다 (자리는 이름[*].자리 로 적는다).");
                    placed = false;
                    continue;
                }
                wanted.addAll(AcceptanceChecks.list(DocumentAcceptanceMain.at(asked, at)));
            }
            // 자리가 틀렸으면 수와 차례는 견주지 않는다 (위에서 알렸다).
            if (placed && wanted.size() != lines.size()) {
                differences.add("카드의 줄의 수 " + lines.size() + " (조회의 " + same.get("order") + " 의 수: " + wanted.size() + ")");
            }
            else if (placed) {
                for (int i = 0; i < wanted.size(); i++) {
                    if (wanted.get(i) == null || !String.valueOf(lines.get(i)).contains(String.valueOf(wanted.get(i)))) {
                        differences.add("카드의 " + (i + 1) + "째 줄에 조회의 " + (i + 1) + "째 값 " + wanted.get(i) + " 이(가) 없습니다: " + lines.get(i));
                    }
                }
            }
        }
        for (Map.Entry<String, Object> entry : AcceptanceChecks.map(same.get("fields")).entrySet()) {
            Object wanted = DocumentAcceptanceMain.at(asked, String.valueOf(entry.getValue()));
            String shown = null;
            for (Object field : AcceptanceChecks.list(AcceptanceChecks.field(fact, "fields"))) {
                if (entry.getKey().equals(AcceptanceChecks.field(field, "label"))) {
                    shown = String.valueOf(AcceptanceChecks.field(field, "value"));
                }
            }
            if (wanted == null || !String.valueOf(wanted).equals(shown)) {
                differences.add("카드의 항목 " + entry.getKey() + ": " + shown + " (조회의 " + entry.getValue() + ": " + wanted + ")");
            }
        }
        return differences;
    }

    /**
     * 흉내 낸 모델이 이 확인 동안 받은 것을 정답과 견준다. calls: 받은 호출의 수 (대화와 임베딩 모두). tools: 처음 받은 대화의
     * 요청에 든 도구의 이름 (적힌 차례. 도구를 주지 않았으면 빈 목록). contains: 받은 요청 가운데 어딘가에 있어야 하는 글자.
     * neverContains: 어느 요청에도 없어야 하는 글자.
     */
    static List<String> modelDifferences(Map<String, Object> expect, List<String> calls, List<String> asked) {
        List<String> differences = new ArrayList<>();
        if (expect.get("calls") != null && AcceptanceChecks.number(expect.get("calls")) != calls.size()) {
            differences.add("모델이 받은 호출의 수 " + calls.size() + " " + calls + " (정답: " + expect.get("calls") + ")");
        }
        if (expect.get("tools") != null) {
            List<String> wanted = AcceptanceChecks.list(expect.get("tools")).stream().map(String::valueOf).toList();
            List<String> offered = new ArrayList<>();
            if (!asked.isEmpty()) {
                // 요청의 본문 (JSON)은 YAML 로 읽힌다.
                Object first = new Yaml(new SafeConstructor(new LoaderOptions())).load(asked.get(0));
                for (Object tool : AcceptanceChecks.list(AcceptanceChecks.field(first, "tools"))) {
                    offered.add(String.valueOf(AcceptanceChecks.field(AcceptanceChecks.field(tool, "function"), "name")));
                }
            }
            if (!wanted.equals(offered)) {
                differences.add("모델에 준 도구 " + offered + " (정답: " + wanted + ")");
            }
        }
        String all = String.join("\n", asked);
        // 요청의 본문은 JSON 이라 글자가 역빗금으로 적혀 있을 수 있다: 풀어 놓은 글에서도 찾는다.
        String plain = unescaped(all);
        for (Object text : AcceptanceChecks.list(expect.get("contains"))) {
            if (!all.contains(String.valueOf(text)) && !plain.contains(String.valueOf(text))) {
                differences.add("모델에 나간 것에 " + text + " 이(가) 없습니다.");
            }
        }
        for (Object text : AcceptanceChecks.list(expect.get("neverContains"))) {
            if (all.contains(String.valueOf(text)) || plain.contains(String.valueOf(text))) {
                differences.add("모델에 나가면 안 되는 " + text + " 이(가) 나갔습니다.");
            }
        }
        return differences;
    }

    /** JSON 의 글 안의 역빗금 표기 (\" \\ \n \\uXXXX)를 푼다. 틀린 표기는 그대로 둔다. */
    static String unescaped(String text) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != '\\' || i + 1 >= text.length()) {
                out.append(c);
                continue;
            }
            char next = text.charAt(++i);
            switch (next) {
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case 'r' -> out.append('\r');
                case 'u' -> {
                    if (i + 4 < text.length() && text.substring(i + 1, i + 5).matches("[0-9a-fA-F]{4}")) {
                        out.append((char) Integer.parseInt(text.substring(i + 1, i + 5), 16));
                        i += 4;
                    }
                    else {
                        out.append("\\u");
                    }
                }
                default -> out.append(next);
            }
        }
        return out.toString();
    }

    /**
     * 이 확인 동안 그 사람의 이름으로 남은 감사 기록을 정답과 견준다. action: 그 이름의 줄만 본다. contains: 그 줄들의 대상과
     * 세부 어딘가에 있어야 하는 글자. neverContains: 어디에도 없어야 하는 글자. 줄이 하나도 없으면 다르다.
     */
    static List<String> auditDifferences(Map<String, Object> expect, List<?> records) {
        List<String> differences = new ArrayList<>();
        StringBuilder all = new StringBuilder();
        int found = 0;
        for (Object record : records) {
            if (expect.get("action") != null && !String.valueOf(expect.get("action")).equals(AcceptanceChecks.field(record, "action"))) {
                continue;
            }
            found++;
            all.append(AcceptanceChecks.field(record, "target")).append('\n').append(AcceptanceChecks.field(record, "detail")).append('\n');
        }
        if (found == 0) {
            return List.of("이 확인 동안 남은 감사 기록이 없습니다" + (expect.get("action") == null ? "." : " (" + expect.get("action") + ")."));
        }
        for (Object text : AcceptanceChecks.list(expect.get("contains"))) {
            if (all.indexOf(String.valueOf(text)) < 0) {
                differences.add("감사 기록에 " + text + " 이(가) 없습니다: " + all.toString().strip());
            }
        }
        for (Object text : AcceptanceChecks.list(expect.get("neverContains"))) {
            if (all.indexOf(String.valueOf(text)) >= 0) {
                differences.add("감사 기록에 남으면 안 되는 " + text + " 이(가) 남았습니다.");
            }
        }
        return differences;
    }

    private static List<?> audit(Run run, String actor) {
        Product.Reply reply = run.adminHttp().get("/api/v1/audit-records?actor=" + HttpProduct.encoded(actor) + "&limit=200");
        if (reply.status() != 200) {
            throw new IllegalStateException("감사 기록을 읽지 못했습니다: HTTP " + reply.status());
        }
        return AcceptanceChecks.list(AcceptanceChecks.field(reply.body(), "records"));
    }

    private static int highestAudit(Run run, String actor) {
        int highest = 0;
        for (Object record : audit(run, actor)) {
            highest = Math.max(highest, AcceptanceChecks.number(AcceptanceChecks.field(record, "id")));
        }
        return highest;
    }

    private static List<?> auditSince(Run run, String actor, int highest) {
        return audit(run, actor).stream().filter(record -> AcceptanceChecks.number(AcceptanceChecks.field(record, "id")) > highest).toList();
    }

    /**
     * 확인이 시나리오의 말로 가리킨 것의 식별자. change: {step, itemKey} (그 단계의 그 항목의 변동 이벤트), edition: {step}
     * (그 단계의 판), action: {change, ruleNo, target} (그 변동에서 그 규칙이 그 대상에 만든 조치. target 은 개체의 식별자다).
     */
    private static String pointed(Object reference, Map<String, String> names, Run run) {
        Map<String, Object> one = AcceptanceChecks.map(reference);
        if (one.size() == 1 && one.get("change") != null) {
            return changeEventId(run, AcceptanceChecks.map(one.get("change")));
        }
        if (one.size() == 1 && one.get("edition") != null) {
            Product.Reply reply = run.steps().get(AcceptanceChecks.number(AcceptanceChecks.map(one.get("edition")).get("step")));
            Object id = reply == null ? null : AcceptanceChecks.field(reply.body(), "editionId");
            if (id == null) {
                throw new IllegalStateException("그 단계의 판이 없습니다: " + reference);
            }
            return String.valueOf(id);
        }
        if (one.size() == 1 && one.get("action") != null) {
            Map<String, Object> action = AcceptanceChecks.map(one.get("action"));
            String change = changeEventId(run, AcceptanceChecks.map(action.get("change")));
            String target = fill(String.valueOf(action.get("target")), names);
            for (Object listed : AcceptanceChecks.list(AcceptanceChecks.field(run.adminHttp().actions(run.packId(), change).body(), "actions"))) {
                if (String.valueOf(action.get("ruleNo")).equals(AcceptanceChecks.field(listed, "ruleNo"))
                        && target.equals(AcceptanceChecks.field(AcceptanceChecks.field(listed, "target"), "entityId"))) {
                    return String.valueOf(AcceptanceChecks.field(listed, "id"));
                }
            }
            throw new IllegalStateException("그 변동에 그 규칙과 대상의 조치가 없습니다: " + reference);
        }
        throw new IllegalStateException("names 의 값은 change, edition, action 가운데 하나를 적습니다: " + reference);
    }

    private static String changeEventId(Run run, Map<String, Object> change) {
        Product.Reply reply = run.steps().get(AcceptanceChecks.number(change.get("step")));
        if (reply != null) {
            for (Object item : AcceptanceChecks.list(AcceptanceChecks.field(reply.body(), "changes"))) {
                if (String.valueOf(change.get("itemKey")).equals(AcceptanceChecks.field(item, "itemKey"))) {
                    return String.valueOf(AcceptanceChecks.field(item, "changeEventId"));
                }
            }
        }
        throw new IllegalStateException(change.get("step") + "단계에 그 항목의 변동이 없습니다: " + change.get("itemKey"));
    }

    /**
     * 확인이 적어 둔 모델의 답을 choices[0].message 의 JSON 들로 옮긴다. 답 하나는 셋 가운데 하나다: content (글),
     * json (JSON 으로 적어 글로 줄 것), toolCalls (청할 도구들: name 과 arguments).
     */
    static List<String> messages(List<?> replies, Map<String, String> names) {
        List<String> messages = new ArrayList<>();
        int call = 0;
        for (Object item : replies) {
            Map<String, Object> reply = AcceptanceChecks.map(filled(item, names));
            if (reply.size() != 1 || !Set.of("content", "json", "toolCalls").containsAll(reply.keySet())) {
                throw new IllegalStateException("modelReplies 의 답마다 content, json, toolCalls 가운데 하나를 적습니다: " + item);
            }
            if (reply.get("content") != null) {
                messages.add("{\"role\":\"assistant\",\"content\":" + FakeModel.quoted(String.valueOf(reply.get("content"))) + "}");
            }
            else if (reply.get("json") != null) {
                messages.add("{\"role\":\"assistant\",\"content\":" + FakeModel.quoted(DocumentAcceptanceMain.json(reply.get("json"))) + "}");
            }
            else {
                StringBuilder calls = new StringBuilder();
                for (Object wanted : AcceptanceChecks.list(reply.get("toolCalls"))) {
                    Map<String, Object> tool = AcceptanceChecks.map(wanted);
                    if (tool.get("name") == null) {
                        throw new IllegalStateException("toolCalls 의 항목에 name 이 없습니다: " + wanted);
                    }
                    calls.append(calls.isEmpty() ? "" : ",").append("{\"id\":\"call-").append(++call)
                        .append("\",\"type\":\"function\",\"function\":{\"name\":").append(FakeModel.quoted(String.valueOf(tool.get("name"))))
                        .append(",\"arguments\":")
                        .append(FakeModel.quoted(DocumentAcceptanceMain.json(tool.get("arguments") == null ? Map.of() : tool.get("arguments"))))
                        .append("}}");
                }
                messages.add("{\"role\":\"assistant\",\"content\":null,\"tool_calls\":[" + calls + "]}");
            }
        }
        return messages;
    }

    /** 물을 주소: path 와, query 에 적은 이름과 값 (적힌 차례). */
    private static String address(Map<String, Object> body, Map<String, String> names) {
        if (body.get("path") == null) {
            throw new IllegalStateException("path 가 없습니다: " + body);
        }
        StringBuilder address = new StringBuilder(fill(String.valueOf(body.get("path")), names));
        char joiner = '?';
        for (Map.Entry<String, Object> entry : AcceptanceChecks.map(body.get("query")).entrySet()) {
            address.append(joiner).append(HttpProduct.encoded(entry.getKey())).append('=')
                .append(HttpProduct.encoded(fill(String.valueOf(entry.getValue()), names)));
            joiner = '&';
        }
        return address.toString();
    }

    /** 글자 안의 {이름}을 그 값으로 바꾼다. 모르는 이름은 틀린 정답 파일이다 (그대로 두고 지나가지 않는다). */
    static String fill(String text, Map<String, String> names) {
        Matcher matcher = NAME.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String value = names.get(matcher.group(1));
            if (value == null) {
                throw new IllegalStateException("모르는 이름입니다: {" + matcher.group(1) + "}. names 나 앞의 확인의 remember 에 적습니다.");
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /** 값 안의 모든 글자에서 {이름}을 바꾼다 (목록과 묶음의 안까지. 묶음의 이름은 바꾸지 않는다). */
    static Object filled(Object value, Map<String, String> names) {
        if (value instanceof String text) {
            return fill(text, names);
        }
        if (value instanceof List<?> items) {
            return items.stream().map(item -> filled(item, names)).toList();
        }
        if (value instanceof Map<?, ?> inner) {
            Map<String, Object> changed = new LinkedHashMap<>();
            inner.forEach((key, item) -> changed.put(String.valueOf(key), filled(item, names)));
            return changed;
        }
        return value;
    }

    private static void copyFolder(Path from, Path to) throws IOException {
        try (Stream<Path> files = Files.walk(from)) {
            for (Path source : files.toList()) {
                Path target = to.resolve(from.relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                }
                else {
                    Files.copy(source, target);
                }
            }
        }
    }

    private static void deleteFolder(Path folder) {
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path path : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
        catch (IOException e) {
            // 임시 폴더를 지우지 못해도 결과는 그대로다. 운영체제가 치운다.
            System.err.println("(주의) 임시 폴더를 지우지 못했습니다: " + folder + " (" + e.getMessage() + ")");
        }
    }

    /**
     * 읽을 때마다 천분의 일 초씩 가는 시계. 실행한 날에 결과가 달라지지 않고 (오늘은 늘 시작한 날이다), 받은 때가 판마다 달라
     * "최근에 받은 것부터"의 차례가 넣은 차례로 정해진다.
     */
    private static final class SteppingClock extends Clock {

        private final AtomicLong millis = new AtomicLong();

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return START.plusMillis(this.millis.incrementAndGet());
        }
    }
}
