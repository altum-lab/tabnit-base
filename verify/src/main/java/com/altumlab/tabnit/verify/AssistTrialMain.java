package com.altumlab.tabnit.verify;

import com.altumlab.tabnit.api.TabnitApiApplication;
import com.altumlab.tabnit.common.Role;
import com.altumlab.tabnit.common.UserAccounts;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * AI 도우미를 <b>실제 모델</b>로 돌려 본다 (D4 3절 "실제 모델로 돌려 보기", D2 AD-637, 카드 N-14). 명령은
 * {@code bash verify/assist-trial.sh <Pack>} 이다.
 *
 * <p><b>합격 기준이 아니다</b>: 통과와 실패가 없고 CI 에서 돌지 않는다. 모델의 글은 모델마다, 때마다 다르다. 모델을 고를 때와
 * 대조·지침을 다듬을 때, 물음마다 걸린 시간, 읽은 도구, 설명이 실렸는가, 대조에서 걸린 값을 보려고 쓴다. 정답과 견주는 것은
 * {@link AssistAcceptanceMain} (흉내 낸 모델)이 한다.
 *
 * <p>빈 저장소와 제품을 따로 띄우고 (모델 자리와 AI 도우미를 켠다. 모델의 주소와 이름은 환경 변수로 받는다), Pack 을 적재하고,
 * Pack 의 물음의 파일 ({@code questions/assist/trial.yaml})이 가리킨 시나리오의 판을 차례로 넣은 뒤, 물음마다 HTTP 로 묻는다.
 * 걸린 값은 제품의 설정 {@code tabnit.assistant.log-unverified} 를 켜서 서버의 기록에서 읽는다. Pack 을 가리지 않는다.
 */
public final class AssistTrialMain {

    /** 제품의 "오늘"의 날짜. 흐르는 시간은 진짜다 (기다리는 한도가 진짜로 걸린다). 합격 기준의 실행기의 날짜와 같다. */
    private static final Instant START = Instant.parse("2026-07-01T00:00:00Z");

    /** 물음의 파일. AI 기능의 합격 기준의 폴더 (questions/assist/)에 함께 둔다: 그 실행기는 7-N.yaml 만 읽는다. */
    static final String FILE = "trial.yaml";

    /** 서버의 기록에서 걸린 값의 줄을 알아보는 글 (제품이 적는 글이다: 카드 N-13). */
    private static final String CAUGHT = "AI 도우미의 설명을 대조에서 버렸습니다";

    private AssistTrialMain() {
    }

    /**
     * 물음 하나.
     *
     * @param as 묻는 사람의 로그인 이름 (파일의 users 에 있다)
     * @param body AI 도우미의 물음의 본문. focusId 는 글이거나, 제품에서 찾을 것 ({@code {action: first}} 따위)이다
     */
    record Ask(String as, Map<String, Object> body) {
    }

    /** 물음의 파일. */
    record Trial(String scenario, Map<String, List<String>> users, List<Ask> asks) {
    }

    /**
     * 물음의 파일을 읽는다.
     *
     * @throws IllegalStateException 꼴이 틀렸을 때 (어느 물음의 무엇이 틀렸는지를 담는다)
     */
    static Trial read(Path file) {
        Object root;
        try {
            root = new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(file, StandardCharsets.UTF_8));
        }
        catch (IOException | RuntimeException e) {
            throw new IllegalStateException("물음의 파일을 읽지 못했습니다 (" + file + "): " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        String name = file.getFileName().toString();
        if (!(root instanceof Map<?, ?>) || !(AcceptanceChecks.field(root, "scenario") instanceof String scenario) || scenario.isBlank()) {
            throw new IllegalStateException(name + ": scenario (판을 넣을 시나리오의 이름)가 없습니다.");
        }
        Map<String, List<String>> users = new LinkedHashMap<>();
        for (Object user : AcceptanceChecks.list(AcceptanceChecks.field(root, "users"))) {
            Object loginId = AcceptanceChecks.field(user, "loginId");
            List<String> roles = AcceptanceChecks.list(AcceptanceChecks.field(user, "roles")).stream().map(String::valueOf).toList();
            if (!(loginId instanceof String) || roles.isEmpty()) {
                throw new IllegalStateException(name + ": users 의 항목에 loginId 와 roles 가 있어야 합니다: " + user);
            }
            for (String role : roles) {
                try {
                    Role.valueOf(role);
                }
                catch (IllegalArgumentException e) {
                    throw new IllegalStateException(name + ": " + loginId + " 의 역할 " + role + " 은 없는 역할입니다.");
                }
            }
            users.put((String) loginId, roles);
        }
        List<Ask> asks = new ArrayList<>();
        int number = 0;
        for (Object one : AcceptanceChecks.list(AcceptanceChecks.field(root, "asks"))) {
            number++;
            String where = name + ": " + number + "째 물음";
            if (!(one instanceof Map<?, ?>)) {
                throw new IllegalStateException(where + "이 이름과 값의 묶음이 아닙니다.");
            }
            Map<String, Object> body = new LinkedHashMap<>(AcceptanceChecks.map(one));
            Object as = body.remove("as");
            if (!(as instanceof String) || !users.containsKey(as)) {
                throw new IllegalStateException(where + "의 as (묻는 사람)가 users 에 없습니다: " + as);
            }
            for (String needed : List.of("screen", "question")) {
                if (!(body.get(needed) instanceof String text) || text.isBlank()) {
                    throw new IllegalStateException(where + "에 " + needed + " 이(가) 없습니다.");
                }
            }
            for (String key : body.keySet()) {
                if (!List.of("screen", "packId", "focusId", "asOf", "question", "questionId").contains(key)) {
                    throw new IllegalStateException(where + "에 모르는 항목이 있습니다: " + key);
                }
            }
            Object focus = body.get("focusId");
            if (focus instanceof Map<?, ?> found && (found.size() != 1
                    || !List.of("action", "change", "notification").contains(String.valueOf(found.keySet().iterator().next()))
                    || !"first".equals(found.values().iterator().next()))) {
                throw new IllegalStateException(where + "의 focusId 는 글이거나 {action: first}, {change: first}, {notification: first} 입니다.");
            }
            asks.add(new Ask((String) as, body));
        }
        if (asks.isEmpty()) {
            throw new IllegalStateException(name + ": asks (물음)가 없습니다.");
        }
        return new Trial(scenario, users, asks);
    }

    /** @param args 저장소의 Pack 폴더 (packs/), Pack 의 폴더 이름, 보고를 적을 폴더 */
    public static void main(String[] args) throws IOException {
        if (args.length != 3 || args[1].isBlank()) {
            System.err.println("쓰는 법: AssistTrialMain <Pack 폴더> <Pack 의 폴더 이름> <보고를 적을 폴더>. 보통은 bash verify/assist-trial.sh 로 돌린다.");
            System.exit(2);
        }
        String baseUrl = System.getenv("TABNIT_MODEL_BASE_URL");
        String modelName = System.getenv("TABNIT_MODEL_CHAT_MODEL");
        if (baseUrl == null || baseUrl.isBlank() || modelName == null || modelName.isBlank()) {
            System.err.println("[실패] 모델의 주소와 이름이 없습니다. 환경 변수 TABNIT_MODEL_BASE_URL (예: http://localhost:11434/v1)과"
                    + " TABNIT_MODEL_CHAT_MODEL 을 주세요.");
            System.exit(2);
        }
        String packId = args[1];
        Path pack = Path.of(args[0]).toRealPath().resolve(packId);
        Trial trial;
        QuestionFile scenario;
        try {
            trial = read(pack.resolve("questions").resolve(AssistAcceptanceMain.FOLDER).resolve(FILE));
            scenario = QuestionFile.read(pack.resolve("questions").resolve(trial.scenario() + ".yaml"));
        }
        catch (IllegalStateException | QuestionFileException e) {
            System.err.println("[실패] " + e.getMessage());
            System.exit(1);
            return;
        }
        Path out = Path.of(args[2]).resolve("assist-trial-" + packId + "-" + modelName.replaceAll("[^A-Za-z0-9.-]", "_") + ".txt");
        Files.createDirectories(out.toAbsolutePath().getParent());
        String report = run(pack, packId, trial, scenario, baseUrl, modelName, out);
        Files.writeString(out, report, StandardCharsets.UTF_8);
        System.out.println(report);
        System.out.println("보고: " + out);
        System.out.flush();
        System.exit(0);
    }

    private static String run(Path pack, String packId, Trial trial, QuestionFile scenario, String baseUrl, String modelName, Path out)
            throws IOException {
        String timeout = blankTo(System.getenv("TABNIT_MODEL_TIMEOUT"), "180s");
        StringBuilder report = new StringBuilder("AI 도우미를 실제 모델로 돌려 본 것 (합격 기준이 아니다)\n모델 " + modelName + " (" + baseUrl
                + "), 모델을 한 번 부르는 한도 " + timeout + ", Pack " + packId + ", 시나리오 " + trial.scenario() + "\n\n");
        Path work = Files.createTempDirectory("tabnit-assist-trial-");
        Path copy = work.resolve("packs").resolve(packId);
        try (Stream<Path> files = Files.walk(pack)) {
            for (Path from : files.toList()) {
                Path to = copy.resolve(pack.relativize(from).toString());
                if (Files.isDirectory(from)) {
                    Files.createDirectories(to);
                }
                else {
                    Files.createDirectories(to.getParent());
                    Files.copy(from, to);
                }
            }
        }
        long began = System.nanoTime();
        Clock clock = new Clock() {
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
                return START.plusNanos(System.nanoTime() - began);
            }
        };
        // 제품의 기록을 받아 본다: 걸린 값의 줄을 물음마다 읽는다. 실행기들의 기록은 표준 오류로 나간다 (이 모듈의 logback.xml).
        PrintStream console = System.err;
        ByteArrayOutputStream logged = new ByteArrayOutputStream();
        System.setErr(new PrintStream(new Tee(console, logged), true, StandardCharsets.UTF_8));
        try (PostgreSQLContainer database = new PostgreSQLContainer(com.altumlab.tabnit.common.testing.TestDatabaseImage.get())) {
            database.start();
            Map<String, Object> settings = new LinkedHashMap<>();
            settings.put("spring.datasource.url", database.getJdbcUrl());
            settings.put("spring.datasource.username", database.getUsername());
            settings.put("spring.datasource.password", database.getPassword());
            settings.put("server.port", "0");
            settings.put("tabnit.packs-dir", work.resolve("packs").toString());
            settings.put("tabnit.model.enabled", "true");
            settings.put("tabnit.model.base-url", baseUrl);
            settings.put("tabnit.model.chat-model", modelName);
            settings.put("tabnit.model.timeout", timeout);
            if (System.getenv("TABNIT_MODEL_API_KEY") != null && !System.getenv("TABNIT_MODEL_API_KEY").isBlank()) {
                settings.put("tabnit.model.api-key", System.getenv("TABNIT_MODEL_API_KEY"));
            }
            settings.put("tabnit.assistant.enabled", "true");
            settings.put("tabnit.assistant.timeout", blankTo(System.getenv("TABNIT_ASSISTANT_TIMEOUT"), "8m"));
            // 설명이 대조에서 버려지면 걸린 값을 서버의 기록에 남기게 한다 (카드 N-13).
            settings.put("tabnit.assistant.log-unverified", "true");
            settings.put("spring.main.banner-mode", "off");
            settings.put("logging.level.root", "WARN");
            settings.put("logging.level.com.altumlab.tabnit.api.AssistantController", "INFO");
            try (ConfigurableApplicationContext product = new SpringApplicationBuilder(TabnitApiApplication.class).properties(settings)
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
                String admin = "assist-trial-admin";
                passwords.put(admin, UUID.randomUUID().toString());
                accounts.create(admin, passwords.get(admin), Role.ALL, START);
                for (Map.Entry<String, List<String>> user : trial.users().entrySet()) {
                    EnumSet<Role> roles = EnumSet.noneOf(Role.class);
                    user.getValue().forEach(role -> roles.add(Role.valueOf(role)));
                    passwords.put(user.getKey(), UUID.randomUUID().toString());
                    accounts.create(user.getKey(), passwords.get(user.getKey()), roles, START);
                }
                HttpProduct http = new HttpProduct(port);
                http.login(admin, passwords.get(admin));
                Product.Reply loaded = http.loadPack(packId);
                if (loaded.status() != 200) {
                    throw new IllegalStateException("Pack 을 적재하지 못했습니다: HTTP " + loaded.status() + " " + loaded.body());
                }
                for (QuestionFile.Step step : scenario.steps()) {
                    Path data = copy.resolve(step.file()).normalize();
                    Product.Reply reply = http.submitEdition(packId, step.inputSource(), step.effectiveDate(), data.getFileName().toString(),
                            Files.readAllBytes(data));
                    if (reply.status() != 200) {
                        throw new IllegalStateException("시나리오의 " + step.step() + "단계를 넣지 못했습니다: HTTP " + reply.status() + " " + reply.body());
                    }
                }
                int number = 0;
                int explained = 0;
                int withheld = 0;
                int nothing = 0;
                int failed = 0;
                long total = 0;
                for (Ask ask : trial.asks()) {
                    number++;
                    // 물음마다 새로 로그인한다 (모델이 느리면 세션이 끝난다).
                    HttpProduct asker = new HttpProduct(port);
                    asker.login(ask.as(), passwords.get(ask.as()));
                    Map<String, Object> body = new LinkedHashMap<>();
                    for (Map.Entry<String, Object> entry : ask.body().entrySet()) {
                        Object value = entry.getValue() instanceof String text ? text.replace("{pack}", packId) : entry.getValue();
                        body.put(entry.getKey(), value);
                    }
                    report.append("── ").append(number).append(". [").append(body.get("screen")).append("] ")
                        .append(body.get("questionId") == null ? "직접 적은 물음" : body.get("questionId")).append(": ")
                        .append(body.get("question")).append('\n');
                    if (body.get("focusId") instanceof Map<?, ?> wanted) {
                        String found = focus(String.valueOf(wanted.keySet().iterator().next()), http, asker, packId);
                        if (found == null) {
                            failed++;
                            report.append("   묻지 못함: 열어 둘 것 (").append(wanted).append(")이 제품에 없습니다.\n\n");
                            continue;
                        }
                        body.put("focusId", found);
                    }
                    int before = logged.size();
                    long from = System.nanoTime();
                    Product.Reply reply = asker.postJson("/api/v1/assistant-answers", DocumentAcceptanceMain.json(body));
                    long millis = (System.nanoTime() - from) / 1_000_000;
                    total += millis;
                    report.append("   걸린 시간 ").append(millis / 1000.0).append("초, HTTP ").append(reply.status()).append('\n');
                    List<?> lines = AcceptanceChecks.list(reply.body());
                    if (!(reply.body() instanceof List<?>) || lines.isEmpty()) {
                        failed++;
                        report.append("   답: ").append(reply.body()).append("\n\n");
                    }
                    else {
                        Object last = lines.get(lines.size() - 1);
                        report.append("   읽은 도구 ").append(lines.stream().filter(line -> "reading".equals(AcceptanceChecks.field(line, "type")))
                            .map(line -> String.valueOf(AcceptanceChecks.field(line, "tool"))).toList()).append('\n');
                        if (!"answer".equals(AcceptanceChecks.field(last, "type"))) {
                            failed++;
                            report.append("   실패: ").append(AcceptanceChecks.field(last, "code")).append(' ')
                                .append(AcceptanceChecks.field(last, "message")).append("\n\n");
                        }
                        else {
                            List<?> facts = AcceptanceChecks.list(AcceptanceChecks.field(last, "facts"));
                            long refused = facts.stream().filter(fact -> Boolean.TRUE.equals(AcceptanceChecks.field(fact, "refused"))).count();
                            Object text = AcceptanceChecks.field(last, "text");
                            boolean held = Boolean.TRUE.equals(AcceptanceChecks.field(last, "textWithheld"));
                            if (text != null) {
                                explained++;
                            }
                            else if (held) {
                                withheld++;
                            }
                            else {
                                nothing++;
                            }
                            report.append("   자료 ").append(facts.size()).append("개 (읽지 못한 것 ").append(refused).append("), 한도를 넘음 ")
                                .append(AcceptanceChecks.field(last, "cutShort")).append(", 설명 ")
                                .append(text != null ? "실림" : held ? "대조에서 버림" : "없음").append('\n');
                            // 이 물음 동안 새로 적힌 기록만 본다 (바이트의 자리에서 뗀다: 글자의 수가 아니다).
                            byte[] all = logged.toByteArray();
                            for (String line : new String(all, before, all.length - before, StandardCharsets.UTF_8).lines()
                                .filter(one -> one.contains(CAUGHT)).toList()) {
                                report.append("   ").append(line.substring(line.indexOf(CAUGHT))).append('\n');
                            }
                            report.append("   이어서 물을 것 ").append(AcceptanceChecks.field(last, "followUps")).append('\n');
                            report.append("   설명: ").append(text == null ? "(없음)" : String.valueOf(text).replace("\n", "\n         "))
                                .append("\n\n");
                        }
                    }
                    // 도중에 끊겨도 그때까지의 것이 남게 물음마다 적는다.
                    Files.writeString(out, report.toString(), StandardCharsets.UTF_8);
                }
                report.append("합계: 물음 ").append(number).append(", 설명이 실림 ").append(explained).append(", 대조에서 버림 ").append(withheld)
                    .append(", 설명 없음 (읽은 것이 없음 따위) ").append(nothing).append(", 실패 ").append(failed).append(", 걸린 시간의 합 ")
                    .append(total / 1000.0).append("초\n");
            }
        }
        catch (RuntimeException e) {
            report.append("\n[실패] 제품을 띄우거나 시나리오를 넣거나 묻다가 멈췄습니다: ").append(e.getClass().getSimpleName()).append(": ")
                .append(e.getMessage()).append('\n');
        }
        finally {
            System.setErr(console);
            deleteFolder(work);
        }
        return report.toString();
    }

    /** 열어 둘 것을 제품에서 찾는다: 첫 조치, 첫 조치의 변동, 묻는 사람의 안 읽은 첫 알림. 없으면 null. */
    private static String focus(String kind, HttpProduct admin, HttpProduct asker, String packId) {
        if (kind.equals("notification")) {
            List<?> notes = AcceptanceChecks.list(AcceptanceChecks.field(asker.get("/api/v1/notifications?unreadOnly=true&limit=1").body(),
                    "notifications"));
            return notes.isEmpty() ? null : String.valueOf(AcceptanceChecks.field(notes.get(0), "id"));
        }
        List<?> actions = AcceptanceChecks.list(AcceptanceChecks.field(admin.get("/api/v1/actions?packId=" + packId + "&limit=1").body(),
                "actions"));
        if (actions.isEmpty()) {
            return null;
        }
        return String.valueOf(AcceptanceChecks.field(actions.get(0), kind.equals("action") ? "id" : "changeEventId"));
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static void deleteFolder(Path folder) {
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path path : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
        catch (IOException e) {
            // 임시 폴더를 지우지 못했다: 보고는 이미 만들었다. 알리고 넘어간다.
            System.err.println("임시 폴더를 지우지 못했습니다: " + folder + " (" + e.getMessage() + ")");
        }
    }

    /** 쓴 것을 두 곳에 함께 쓴다. */
    private static final class Tee extends OutputStream {

        private final OutputStream first;

        private final OutputStream second;

        Tee(OutputStream first, OutputStream second) {
            this.first = first;
            this.second = second;
        }

        @Override
        public void write(int b) throws IOException {
            this.first.write(b);
            this.second.write(b);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            this.first.write(bytes, offset, length);
            this.second.write(bytes, offset, length);
        }

        @Override
        public void flush() throws IOException {
            this.first.flush();
            this.second.flush();
        }
    }
}
