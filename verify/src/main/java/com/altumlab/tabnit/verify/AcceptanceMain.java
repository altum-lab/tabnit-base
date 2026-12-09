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
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 합격 기준의 시험을 돌린다 (D4 3절 "합격 기준의 정답", 5절 "합격 기준의 시험", D2 AD-461, 카드 T-11). 명령은 {@code bash verify/acceptance.sh} 다.
 *
 * <p>Pack 의 {@code questions/acceptance/} 에 기능마다 정답 파일이 하나씩 있다. 빈 저장소로 제품을 띄우고, Pack 을 적재하고,
 * 시나리오대로 판을 올린 뒤, 확인마다 제품에 HTTP 로 묻고 정답과 견준다. 기능별 결과와 "몇 개 가운데 몇 개 통과"를 낸다.
 *
 * <p>확인에는 표시가 있다. 통과해야 하는 확인이 실패하면 실패로 끝난다. 아직 통과하지 않는 확인은 실패해도 되지만,
 * <b>통과하게 되면 실패로 끝난다</b>: 표시를 떼라는 뜻이다. Pack 을 가리지 않는다: 정답은 Pack 안에만 있다.
 */
public final class AcceptanceMain {

    private static final Instant START = Instant.parse("2026-07-01T00:00:00Z");

    private AcceptanceMain() {
    }

    /** 기능 하나의 결과의 갈래. 보고에 이 차례로 센다. */
    enum State {
        PASSED("통과"), NOT_YET("아직 통과하지 않음"), PARTIAL("일부만 시험함"), UNWRITTEN("쓰지 못함"),
        NO_CRITERION("기준의 줄이 없음"), NIGHTLY("야간에서 확인함"), FAILED("실패");

        final String label;

        State(String label) {
            this.label = label;
        }
    }

    /** @param args 저장소의 Pack 폴더(packs/), API 규격 파일, 보고를 적을 파일 */
    public static void main(String[] args) throws IOException {
        if (args.length != 3) {
            System.err.println("쓰는 법: AcceptanceMain <Pack 폴더> <API 규격 파일> <보고를 적을 파일>. 보통은 bash verify/acceptance.sh 로 돌린다.");
            System.exit(2);
        }
        Path packs = Path.of(args[0]).toRealPath();
        OpenApiShape openApi = new OpenApiShape(Path.of(args[1]));
        StringBuilder report = new StringBuilder();
        boolean failed = false;
        int ran = 0;
        for (Path pack : VerifyMain.packFolders(packs)) {
            Path folder = pack.resolve("questions").resolve("acceptance");
            if (!Files.isDirectory(folder)) {
                continue;
            }
            ran++;
            failed |= runPack(pack, folder, openApi, report);
        }
        if (ran == 0) {
            failed = true;
            report.append("실패  합격 기준의 정답 폴더 (questions/acceptance/)가 있는 Pack 이 없습니다: ").append(packs).append('\n');
        }
        report.append(failed ? "결과: 실패\n" : "결과: 통과 (통과해야 하는 확인이 모두 통과했고, 아직 통과하지 않는 확인은 그대로입니다)\n");
        Path out = Path.of(args[2]);
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.writeString(out, report.toString(), StandardCharsets.UTF_8);
        System.out.print(report);
        System.out.flush();
        System.exit(failed ? 1 : 0);
    }

    /** @return 실패했는가 */
    private static boolean runPack(Path pack, Path folder, OpenApiShape openApi, StringBuilder report) throws IOException {
        String packId = pack.getFileName().toString();
        report.append("Pack: ").append(packId).append("   합격 기준의 시험\n");
        List<AcceptanceFile> files = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        try (Stream<Path> children = Files.list(folder)) {
            for (Path path : children.filter(Files::isRegularFile).filter(p -> p.getFileName().toString().endsWith(".yaml"))
                .sorted(Comparator.comparing(p -> p.getFileName().toString(), Evaluator.CODE_POINT_ORDER)).toList()) {
                try {
                    files.add(AcceptanceFile.read(path));
                }
                catch (QuestionFileException e) {
                    problems.add(e.getMessage());
                }
            }
        }
        files.sort(Comparator.comparing(AcceptanceFile::feature, AcceptanceMain::byFeatureNumber));
        List<String> ids = files.stream().flatMap(file -> file.checks().stream()).map(AcceptanceFile.Check::id).toList();
        ids.stream().filter(id -> ids.indexOf(id) != ids.lastIndexOf(id)).distinct()
            .forEach(id -> problems.add("확인의 번호 " + id + " 이(가) 겹칩니다."));
        List<String> numbers = files.stream().map(AcceptanceFile::feature).toList();
        numbers.stream().filter(no -> numbers.indexOf(no) != numbers.lastIndexOf(no)).distinct()
            .forEach(no -> problems.add("기능의 번호 " + no + " 의 정답 파일이 둘 이상입니다."));
        for (AcceptanceFile file : files) {
            for (AcceptanceFile.User user : file.users()) {
                files.stream().flatMap(other -> other.users().stream())
                    .filter(other -> other.loginId().equals(user.loginId()) && !other.roles().equals(user.roles())).findFirst()
                    .ifPresent(other -> problems.add(file.fileName() + ": 사용자 " + user.loginId() + " 의 역할이 파일마다 다릅니다."));
            }
        }
        List<String> scenarios = files.stream().map(AcceptanceFile::scenario).distinct().toList();
        if (scenarios.size() > 1) {
            problems.add("정답 파일들이 서로 다른 시나리오를 가리킵니다: " + scenarios);
        }
        QuestionFile questions = null;
        QuestionFile checks = null;
        if (scenarios.size() == 1) {
            try {
                Path asked = pack.resolve("questions").resolve(scenarios.get(0) + ".yaml");
                questions = QuestionFile.read(asked);
                Path crosscheck = pack.resolve("questions").resolve("crosscheck").resolve(scenarios.get(0) + ".yaml");
                checks = Files.isRegularFile(crosscheck)
                        ? QuestionFile.readChecks(crosscheck, "crosscheck/" + crosscheck.getFileName(), questions) : null;
            }
            catch (QuestionFileException e) {
                problems.add(e.getMessage());
            }
        }
        for (String problem : problems) {
            report.append("  실패  ").append(problem).append('\n');
        }
        if (questions == null || files.isEmpty()) {
            report.append("  실패  돌릴 것이 없습니다.\n\n");
            return true;
        }
        Map<String, AcceptanceFile.User> users = new LinkedHashMap<>();
        files.forEach(file -> file.users().forEach(user -> users.putIfAbsent(user.loginId(), user)));

        // 확인을 실행마다 나눈다: 고치지 않은 Pack 의 실행 하나, 그리고 Pack 을 고쳐 처음부터 넣는 실행 (variant) 들.
        Map<String, AcceptanceChecks.Outcome> outcomes = new LinkedHashMap<>();
        List<AcceptanceFile.Check> plain = new ArrayList<>();
        Map<String, List<AcceptanceFile.Check>> variants = new LinkedHashMap<>();
        for (AcceptanceFile file : files) {
            for (AcceptanceFile.Check check : file.checks()) {
                Object variant = check.body().get("variant");
                if (variant == null) {
                    plain.add(check);
                }
                else {
                    variants.computeIfAbsent(String.valueOf(variant), key -> new ArrayList<>()).add(check);
                }
            }
        }
        // 저장된 것을 바꾸는 확인은 뒤에 돌린다. 그 안에서는 적힌 차례다.
        plain.sort(Comparator.comparing(check -> AcceptanceChecks.MUTATING.contains(check.kind())));
        Map<String, Evaluator.Result> baseline = runOnce(pack, List.of(), Map.of(), users, questions, checks, plain, openApi, null,
                outcomes);
        for (Map.Entry<String, List<AcceptanceFile.Check>> variant : variants.entrySet()) {
            // 고침의 목록이거나, 고침 (edits)과 단계마다 올릴 파일 (stepFiles)을 적은 묶음이다.
            Object spec = variant.getValue().get(0).body().get("variant");
            List<?> edits = spec instanceof Map<?, ?> given ? AcceptanceChecks.list(given.get("edits")) : AcceptanceChecks.list(spec);
            Map<String, Object> stepFiles = spec instanceof Map<?, ?> given ? AcceptanceChecks.map(given.get("stepFiles")) : Map.of();
            runOnce(pack, edits, stepFiles, users, questions, checks, variant.getValue(), openApi, baseline, outcomes);
        }

        // 기능마다의 결과.
        boolean failed = !problems.isEmpty();
        Map<State, List<String>> byState = new LinkedHashMap<>();
        for (State state : State.values()) {
            byState.put(state, new ArrayList<>());
        }
        List<String> waiting = new ArrayList<>();
        for (AcceptanceFile file : files) {
            List<String> lines = new ArrayList<>();
            int ok = 0;
            int notYet = 0;
            int deferred = 0;
            boolean broken = false;
            for (AcceptanceFile.Check check : file.checks()) {
                AcceptanceChecks.Outcome outcome = outcomes.getOrDefault(check.id(),
                        AcceptanceChecks.Outcome.broken("돌리지 못했습니다."));
                // 대표가 확정한 정답인지, 초안인지를 줄마다 보인다 (D4 4절).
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
                    case DEFERRED -> {
                        deferred++;
                        lines.add("    야간에서 확인함     " + check.id() + "  " + check.title() + mark + "\n        까닭: " + check.reason()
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
                String asked = part.questions().isEmpty() ? "질문 번호 없음" : "질문 " + part.questions();
                lines.add("    쓰지 못함           " + part.part() + ": " + part.reason() + " (" + asked + ")");
                waiting.add(file.feature() + " " + part.part() + ": " + part.reason() + " (" + asked + ")");
            }
            State state = state(file.criterion() != null, ok, notYet, file.unwritten().size(), deferred, broken);
            failed |= broken;
            byState.get(state).add(file.feature());
            report.append("  ").append(file.feature()).append(' ').append(file.title()).append("  →  ").append(state.label).append('\n');
            if (file.criterion() != null) {
                report.append("    기준: ").append(file.criterion()).append('\n');
            }
            lines.forEach(line -> report.append(line).append('\n'));
        }
        report.append("\n기능 ").append(files.size()).append("개 가운데 통과 ").append(byState.get(State.PASSED).size()).append("개\n");
        for (State state : State.values()) {
            List<String> features = byState.get(state);
            if (!features.isEmpty() || state == State.PASSED) {
                report.append("  ").append(state.label).append(' ').append(features.size()).append(": ").append(String.join(", ", features))
                    .append('\n');
            }
        }
        long all = files.stream().mapToLong(file -> file.checks().size()).sum();
        long confirmed = files.stream().flatMap(file -> file.checks().stream()).filter(check -> check.confirmed() != null).count();
        report.append("확인 ").append(all).append("개 가운데 대표가 정답을 확정한 것 ").append(confirmed).append("개, 초안 ").append(all - confirmed)
            .append("개\n");
        if (!waiting.isEmpty()) {
            report.append("정해지지 않아 쓰지 못한 것 ").append(waiting.size()).append("건:\n");
            waiting.forEach(line -> report.append("  ").append(line).append('\n'));
        }
        report.append('\n');
        return failed;
    }

    /**
     * 기능 하나의 결과. 기능은 그 기준의 모든 부분에 확인이 있고 모두 통과할 때만 통과다.
     *
     * @param hasCriterion 합격 기준의 글이 있는가
     * @param ok 통과해야 하고 통과한 확인의 수
     * @param notYet 아직 통과하지 않는 것으로 표시했고 통과하지 않은 확인의 수
     * @param unwritten 쓰지 못한 부분의 수
     * @param broken 통과해야 하는 확인이 실패했거나, 아직 통과하지 않는 것으로 표시한 확인이 통과했는가
     */
    static State state(boolean hasCriterion, int ok, int notYet, int unwritten, boolean broken) {
        return state(hasCriterion, ok, notYet, unwritten, 0, broken);
    }

    /**
     * @param deferred 야간에서만 도는 확인인데 이 실행에는 야간의 결과를 주지 않아 미뤄진 확인의 수. 하나라도 있으면 그 기능은
     *        통과로 세지 않는다 (실패도 아니다): 야간 실행에서 확인한다 (D2 AD-520)
     */
    static State state(boolean hasCriterion, int ok, int notYet, int unwritten, int deferred, boolean broken) {
        if (broken) {
            return State.FAILED;
        }
        if (!hasCriterion) {
            return State.NO_CRITERION;
        }
        if (deferred > 0) {
            return State.NIGHTLY;
        }
        if (ok + notYet == 0) {
            return State.UNWRITTEN;
        }
        if (unwritten == 0 && notYet == 0) {
            return State.PASSED;
        }
        if (unwritten == 0 && ok == 0) {
            return State.NOT_YET;
        }
        return State.PARTIAL;
    }

    /** 기능의 번호 (1-10 이 1-9 뒤에 오게 수로 견준다). */
    private static int byFeatureNumber(String left, String right) {
        String[] a = left.split("-");
        String[] b = right.split("-");
        for (int i = 0; i < Math.min(a.length, b.length); i++) {
            int compared = a[i].matches("\\d+") && b[i].matches("\\d+") ? Integer.compare(Integer.parseInt(a[i]), Integer.parseInt(b[i]))
                    : Evaluator.CODE_POINT_ORDER.compare(a[i], b[i]);
            if (compared != 0) {
                return compared;
            }
        }
        return Integer.compare(a.length, b.length);
    }

    /**
     * 빈 저장소로 제품을 띄워 시나리오를 넣고 확인을 돌린다.
     *
     * @param edits Pack 의 사본에 먼저 할 고침. 없으면 고치지 않은 Pack 이다
     * @param stepFiles 시나리오의 단계 (번호)마다 그 단계의 파일 대신 올릴 파일 (Pack 폴더 안의 경로). 없으면 시나리오의 파일이다
     * @param baseline 고치지 않은 Pack 의 실행에서 나온 질문의 결과. 이 실행이 그것이면 null
     * @return 이 실행의 질문과 대조의 결과
     */
    private static Map<String, Evaluator.Result> runOnce(Path pack, List<?> edits, Map<String, Object> stepFiles,
            Map<String, AcceptanceFile.User> users,
            QuestionFile questions, QuestionFile checks, List<AcceptanceFile.Check> toRun, OpenApiShape openApi,
            Map<String, Evaluator.Result> baseline, Map<String, AcceptanceChecks.Outcome> outcomes) {
        String packId = pack.getFileName().toString();
        Path copyRoot = null;
        try (PostgreSQLContainer database = new PostgreSQLContainer(com.altumlab.tabnit.common.testing.TestDatabaseImage.get())) {
            // 제품은 사본을 읽는다: 고쳐 다시 적재하는 확인이 저장소의 Pack 을 건드리지 않는다.
            copyRoot = Files.createTempDirectory("tabnit-acceptance-");
            Path copy = copyRoot.resolve(packId);
            copyFolder(pack, copy);
            AcceptanceChecks.applyEdits(edits, copy);
            database.start();
            Map<String, Object> settings = new LinkedHashMap<>();
            settings.put("spring.datasource.url", database.getJdbcUrl());
            settings.put("spring.datasource.username", database.getUsername());
            settings.put("spring.datasource.password", database.getPassword());
            settings.put("server.port", "0");
            settings.put("tabnit.packs-dir", copyRoot.toString());
            // 서명한 Pack 을 보는 확인 (5-4-c)이 쓴다. 서명을 요구하지는 않는다: 그 밖의 확인은 서명이 없는 Pack 을 적재한다.
            PackSigner signer = new PackSigner();
            settings.put("tabnit.pack-signature.public-keys", signer.publicKeySetting());
            // 서명한 변동 피드를 넣는 확인 (3-3)이 쓴다: 같은 열쇠로 피드에 서명한다 (설정은 따로다, D2 AD-497).
            settings.put("tabnit.feed-signature.public-keys", signer.publicKeySetting());
            // 예약한 수집을 보는 확인 (1-2)이 쓴다: 예약을 보는 주기를 짧게 둔다 (기본은 30초다).
            settings.put("tabnit.sources.schedule-tick", "200ms");
            // 메일의 모의 발송을 보는 확인 (4-4-b)이 쓴다: 설치 설정으로 켠다 (기본은 꺼져 있다, D2 AD-508).
            settings.put("tabnit.mail.mock-delivery", "true");
            settings.put("spring.main.banner-mode", "off");
            settings.put("logging.level.root", "WARN");
            AtomicLong seconds = new AtomicLong();
            Clock fixed = new TickingClock(seconds);
            try (ConfigurableApplicationContext product = new SpringApplicationBuilder(TabnitApiApplication.class)
                .properties(settings)
                .initializers(context -> context.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
                    @Override
                    public Object postProcessAfterInitialization(Object bean, String beanName) {
                        return bean instanceof Clock ? fixed : bean;
                    }
                }))
                .run()) {
                int port = Integer.parseInt(product.getEnvironment().getProperty("local.server.port"));
                // 사용자는 common 의 공개 API 로 만든다. 비밀번호는 실행마다 새로 만들고 이 실행의 저장소와 함께 사라진다.
                UserAccounts accounts = product.getBean(UserAccounts.class);
                Map<String, String> passwords = new LinkedHashMap<>();
                String admin = "acceptance-admin";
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
                Map<Integer, Product.Reply> steps = new LinkedHashMap<>();
                for (QuestionFile.Step step : questions.steps()) {
                    Object other = stepFiles.get(String.valueOf(step.step()));
                    Path data = copy.resolve(other == null ? step.file() : String.valueOf(other)).normalize();
                    if (!data.startsWith(copy) || !Files.isRegularFile(data)) {
                        throw new IllegalStateException("시나리오 " + step.step() + "단계의 파일이 Pack 폴더 안에 없습니다: "
                                + (other == null ? step.file() : other));
                    }
                    steps.put(step.step(), http.submitEdition(packId, step.inputSource(), step.effectiveDate(),
                            data.getFileName().toString(), Files.readAllBytes(data)));
                }
                Map<String, Evaluator.Result> results = new LinkedHashMap<>();
                // 고친 Pack 의 실행에서는 질문을 모두 다시 묻지 않는다: 확인이 가리킨 질문과 대조만 묻는다.
                if (baseline != null) {
                    List<String> asked = toRun.stream().filter(check -> check.kind().equals("questions"))
                        .flatMap(check -> AcceptanceChecks.list(check.body().get("ids")).stream()).map(String::valueOf).distinct().toList();
                    for (QuestionFile source : checks == null ? List.of(questions) : List.of(questions, checks)) {
                        List<QuestionFile.Question> picked = source.questions().stream().filter(q -> asked.contains(q.id())).toList();
                        if (!picked.isEmpty()) {
                            new Evaluator(packId, http)
                                .evaluate(new QuestionFile(source.fileName(), source.scenarioId(), source.title(), source.steps(), picked),
                                        steps)
                                .forEach(result -> results.put(result.id(), result));
                        }
                    }
                }
                if (baseline == null) {
                    Evaluator evaluator = new Evaluator(packId, http);
                    evaluator.evaluate(questions, steps).forEach(result -> results.put(result.id(), result));
                    if (checks != null) {
                        evaluator.evaluate(checks, steps).forEach(result -> results.put(result.id(), result));
                    }
                }
                AcceptanceChecks.Context context = new AcceptanceChecks.Context(packId, copy, http, steps, results, checks, questions,
                        as, openApi, baseline == null ? results : baseline, signer);
                for (AcceptanceFile.Check check : toRun) {
                    outcomes.put(check.id(), AcceptanceChecks.run(check, context));
                }
                return results;
            }
        }
        catch (IOException | RuntimeException e) {
            String reason = "제품을 띄우거나 시나리오를 넣지 못했습니다: " + e.getClass().getSimpleName() + ": " + e.getMessage();
            for (AcceptanceFile.Check check : toRun) {
                outcomes.putIfAbsent(check.id(), AcceptanceChecks.Outcome.broken(reason));
            }
            return Map.of();
        }
        finally {
            deleteFolder(copyRoot);
        }
    }

    private static void copyFolder(Path from, Path to) throws IOException {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path source : walk.sorted().toList()) {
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
        if (folder == null) {
            return;
        }
        try (Stream<Path> walk = Files.walk(folder)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
        catch (IOException e) {
            // 임시 폴더다. 지우지 못해도 결과에 닿지 않는다. 어디에 남았는지만 알린다.
            System.err.println("임시 폴더를 지우지 못했습니다: " + folder + " (" + e.getMessage() + ")");
        }
    }

    /** 읽을 때마다 1초씩 가는 시계. 실행한 날에 결과가 달라지지 않는다. */
    private static final class TickingClock extends Clock {

        private final AtomicLong seconds;

        TickingClock(AtomicLong seconds) {
            this.seconds = seconds;
        }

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
            return START.plusSeconds(this.seconds.incrementAndGet());
        }
    }
}
