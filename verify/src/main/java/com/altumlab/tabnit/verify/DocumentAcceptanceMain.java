package com.altumlab.tabnit.verify;

import com.altumlab.tabnit.api.TabnitApiApplication;
import com.altumlab.tabnit.common.Role;
import com.altumlab.tabnit.common.UserAccounts;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * 문서 통합 (30 기능 밖의 여섯째 묶음)의 합격 기준의 시험을 돌린다 (D4 3절 "여섯째 묶음의 합격 기준", D2 AD-599, 카드 M-10).
 * 명령은 {@code bash verify/documents.sh} 다. <b>30 기능의 합격 기준 ({@link AcceptanceMain})과 따로다</b>: 읽는 폴더도,
 * 세는 수도 따로다.
 *
 * <p>Pack 의 {@code questions/documents/} 에 기능마다 정답 파일이 하나씩 있고 ({@code 6-1.yaml} …), 그 확인들이 함께 쓰는
 * 차례가 {@code scenario.yaml} 에 있다 (올릴 판, 올릴 문서의 개정, 확정할 개정). 빈 저장소로 <b>문서 통합을 켠</b> 제품을
 * 띄우고, Pack 을 적재하고, 그 차례대로 넣은 뒤, 확인마다 제품에 HTTP 로 묻고 정답과 견준다. 정답 파일의 꼴과 표시
 * (통과해야 하는 확인, 아직 통과하지 않는 확인, 쓰지 못한 부분)는 30 기능의 것과 같다. Pack 을 가리지 않는다.
 */
public final class DocumentAcceptanceMain {

    private static final Instant START = Instant.parse("2026-07-01T00:00:00Z");

    /** 여섯째 묶음의 기능 (D1 3절 "여섯째 묶음: 문서 통합"). 정답 파일이 없는 기능은 그렇다고 보고한다. */
    static final List<String> FEATURES = List.of("6-1", "6-2", "6-3", "6-4", "6-5", "6-6", "6-7", "6-8", "6-9", "6-10", "6-11", "6-12",
            "6-13");

    /** 저장된 것을 바꾸는 확인. 읽는 확인을 모두 돌린 뒤에 적힌 차례로 돌린다. (document-model-calls 는 읽는 확인이다.) */
    private static final Set<String> MUTATING = Set.of("document-original-removed", "document-upload", "document-post",
            "document-model-test", "document-get-after");

    private DocumentAcceptanceMain() {
    }

    /** @param args 저장소의 Pack 폴더 (packs/), 보고를 적을 파일 */
    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            System.err.println("쓰는 법: DocumentAcceptanceMain <Pack 폴더> <보고를 적을 파일>. 보통은 bash verify/documents.sh 로 돌린다.");
            System.exit(2);
        }
        Path packs = Path.of(args[0]).toRealPath();
        StringBuilder report = new StringBuilder();
        boolean failed = false;
        int ran = 0;
        for (Path pack : VerifyMain.packFolders(packs)) {
            Path folder = pack.resolve("questions").resolve("documents");
            if (!Files.isDirectory(folder)) {
                continue;
            }
            ran++;
            failed |= runPack(pack, folder, report);
        }
        if (ran == 0) {
            failed = true;
            report.append("실패  문서 통합의 합격 기준의 정답 폴더 (questions/documents/)가 있는 Pack 이 없습니다: ").append(packs).append('\n');
        }
        report.append(failed ? "결과: 실패\n" : "결과: 통과 (통과해야 하는 확인이 모두 통과했고, 아직 통과하지 않는 확인은 그대로입니다)\n");
        Path out = Path.of(args[1]);
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.writeString(out, report.toString(), StandardCharsets.UTF_8);
        System.out.print(report);
        System.out.flush();
        System.exit(failed ? 1 : 0);
    }

    /** @return 실패했는가 */
    private static boolean runPack(Path pack, Path folder, StringBuilder report) throws IOException {
        String packId = pack.getFileName().toString();
        report.append("Pack: ").append(packId).append("   문서 통합 (여섯째 묶음)의 합격 기준의 시험\n");
        List<AcceptanceFile> files = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        try (Stream<Path> children = Files.list(folder)) {
            for (Path path : children.filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().matches("6-\\d+\\.yaml"))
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
        for (AcceptanceFile file : files) {
            if (!FEATURES.contains(file.feature())) {
                problems.add(file.fileName() + ": 여섯째 묶음의 기능의 번호가 아닙니다: " + file.feature());
            }
            for (AcceptanceFile.Check check : file.checks()) {
                if (!check.kind().startsWith("document-")) {
                    problems.add(file.fileName() + ": " + check.id() + " 의 종류 " + check.kind() + " 는 이 실행기가 돌리지 않습니다"
                            + " (document- 로 시작하는 종류만 돌린다).");
                }
            }
        }
        List<String> ids = files.stream().flatMap(file -> file.checks().stream()).map(AcceptanceFile.Check::id).toList();
        ids.stream().filter(id -> ids.indexOf(id) != ids.lastIndexOf(id)).distinct()
            .forEach(id -> problems.add("확인의 번호 " + id + " 이(가) 겹칩니다."));
        List<Map<String, Object>> steps = List.of();
        try {
            steps = scenario(folder.resolve("scenario.yaml"));
        }
        catch (QuestionFileException e) {
            problems.add(e.getMessage());
        }
        for (String problem : problems) {
            report.append("  실패  ").append(problem).append('\n');
        }
        if (!problems.isEmpty() || files.isEmpty()) {
            if (files.isEmpty() && problems.isEmpty()) {
                report.append("  실패  정답 파일 (6-1.yaml …)이 없습니다: ").append(folder).append('\n');
            }
            report.append('\n');
            return true;
        }
        Map<String, AcceptanceFile.User> users = new LinkedHashMap<>();
        files.forEach(file -> file.users().forEach(user -> users.putIfAbsent(user.loginId(), user)));
        List<AcceptanceFile.Check> checks = new ArrayList<>(files.stream().flatMap(file -> file.checks().stream()).toList());
        checks.sort(Comparator.comparing(check -> MUTATING.contains(check.kind())));
        Map<String, AcceptanceChecks.Outcome> outcomes = new LinkedHashMap<>();
        try {
            run(pack, steps, users, checks, outcomes);
        }
        catch (RuntimeException | IOException e) {
            // 제품을 띄우거나 차례대로 넣지 못했다: 돌리지 못한 확인은 모두 견주지 못한 것이다.
            String reason = "제품을 띄우거나 시나리오를 넣지 못했습니다: " + e.getClass().getSimpleName() + ": " + e.getMessage();
            checks.forEach(check -> outcomes.putIfAbsent(check.id(), AcceptanceChecks.Outcome.broken(reason)));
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
        report.append("\n여섯째 묶음 (문서 통합) 기능 ").append(FEATURES.size()).append("개 가운데 통과 ").append(passedFeatures).append("개\n");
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

    /** 시나리오 파일의 차례. 걸음마다 edition, upload, confirm 가운데 하나를 적는다. */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> scenario(Path path) {
        String name = "questions/documents/" + path.getFileName();
        Object loaded;
        try {
            loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(path, StandardCharsets.UTF_8));
        }
        catch (IOException | RuntimeException e) {
            throw new QuestionFileException(name + ": 읽지 못했습니다: " + e.getMessage());
        }
        if (!(loaded instanceof Map<?, ?> top) || !(top.get("steps") instanceof List<?> steps) || steps.isEmpty()) {
            throw new QuestionFileException(name + ": steps (넣을 차례)가 없습니다.");
        }
        List<Map<String, Object>> read = new ArrayList<>();
        for (Object step : steps) {
            if (!(step instanceof Map<?, ?> one) || one.size() != 1 || !Set.of("edition", "upload", "confirm").containsAll(one.keySet())
                    || !(one.values().iterator().next() instanceof Map<?, ?>)) {
                throw new QuestionFileException(name + ": 걸음마다 edition, upload, confirm 가운데 하나를 이름과 값의 묶음으로 적습니다: " + step);
            }
            read.add((Map<String, Object>) one);
        }
        return read;
    }

    private static void run(Path pack, List<Map<String, Object>> steps, Map<String, AcceptanceFile.User> users,
            List<AcceptanceFile.Check> checks, Map<String, AcceptanceChecks.Outcome> outcomes) throws IOException {
        String packId = pack.getFileName().toString();
        Path work = Files.createTempDirectory("tabnit-documents-acceptance-");
        try (PostgreSQLContainer database = new PostgreSQLContainer(com.altumlab.tabnit.common.testing.TestDatabaseImage.get());
                FakeModel model = new FakeModel()) {
            // 제품은 사본을 읽는다. 원문은 이 실행의 임시 폴더에 둔다.
            Path copy = work.resolve("packs").resolve(packId);
            copyFolder(pack, copy);
            Path originals = Files.createDirectories(work.resolve("originals"));
            database.start();
            Map<String, Object> settings = new LinkedHashMap<>();
            settings.put("spring.datasource.url", database.getJdbcUrl());
            settings.put("spring.datasource.username", database.getUsername());
            settings.put("spring.datasource.password", database.getPassword());
            settings.put("server.port", "0");
            settings.put("tabnit.packs-dir", work.resolve("packs").toString());
            // 문서 통합을 켠다 (기본은 꺼짐이다). 30 기능의 실행기는 켜지 않는다.
            settings.put("tabnit.documents.enabled", "true");
            settings.put("tabnit.documents.volume-dir", originals.toString());
            // 모델 자리를 켠다 (기본은 꺼짐이다). 모델은 이 실행기가 띄운 흉내 낸 모델이다: 실제 모델을 부르지 않는다 (D4 3절).
            // MCP 서버는 따로 연다 (D2 AD-619). 6-7 이 묻는다.
            settings.put("tabnit.mcp.enabled", "true");
            settings.put("tabnit.model.enabled", "true");
            settings.put("tabnit.model.base-url", model.baseUrl());
            settings.put("tabnit.model.chat-model", FakeModel.CHAT_MODEL);
            settings.put("tabnit.model.embedding-model", FakeModel.EMBEDDING_MODEL);
            // 흉내 낸 임베딩의 규칙은 시나리오의 파일에 있다 (modelVectors). 없으면 정해진 벡터 하나다.
            vectors(pack.resolve("questions/documents/scenario.yaml"), model);
            settings.put("spring.main.banner-mode", "off");
            settings.put("logging.level.root", "WARN");
            // 시각은 고정한다: 조회 시점은 확인마다 준다 (오늘에 기대는 확인이 없다).
            Clock fixed = Clock.fixed(START, ZoneOffset.UTC);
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
                UserAccounts accounts = product.getBean(UserAccounts.class);
                Map<String, String> passwords = new LinkedHashMap<>();
                String admin = "documents-acceptance-admin";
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
                // 문서 통합의 선언이 받아들여졌는지 본다: 받지 않았으면 그 까닭이 적재의 알림에 있다.
                for (Object warning : list(field(loaded.body(), "warnings"))) {
                    if ("documents.ttl".equals(field(warning, "file"))) {
                        throw new IllegalStateException("Pack 의 문서 통합의 선언을 받지 않았습니다: " + field(warning, "message"));
                    }
                }
                for (Map<String, Object> step : steps) {
                    String kind = step.keySet().iterator().next();
                    Map<String, Object> body = map(step.get(kind));
                    Product.Reply reply = switch (kind) {
                        case "edition" -> http.submitEdition(packId, text(body, "inputSource"), LocalDate.parse(text(body, "effectiveDate")),
                                text(body, "file"), read(copy, text(body, "file")));
                        case "upload" -> http.postForm("/api/v1/documents", fields(body, packId), fileName(text(body, "file")),
                                read(copy, text(body, "file")));
                        default -> http.postJson("/api/v1/document-revision-confirmations", json(Map.of("documentId",
                                resolve(text(body, "documentId"), packId), "revisionNo", text(body, "revisionNo"))));
                    };
                    boolean accepted = switch (kind) {
                        case "edition" -> reply.status() == 200 && "ACCEPTED".equals(field(reply.body(), "outcome"));
                        case "upload" -> reply.status() == 201;
                        default -> reply.status() == 200;
                    };
                    if (!accepted) {
                        throw new IllegalStateException("시나리오의 걸음을 넣지 못했습니다 (" + kind + " " + body + "): HTTP " + reply.status() + " "
                                + reply.body());
                    }
                }
                for (AcceptanceFile.Check check : checks) {
                    AcceptanceChecks.Outcome outcome;
                    try {
                        // 확인에 model: down 이 있으면 그 확인을 돌리는 동안 흉내 낸 모델이 답하지 않는다.
                        model.down("down".equals(check.body().get("model")));
                        // 확인에 modelReply 가 있으면 그 확인을 돌리는 동안 흉내 낸 모델의 대화의 답이 그 글이다 ({pack} 은 Pack 의 식별자).
                        model.chatContent(check.body().get("modelReply") == null ? null
                                : resolve(String.valueOf(check.body().get("modelReply")), packId));
                        int before = model.calls().size();
                        outcome = check.kind().equals("document-model-calls") ? modelCalls(check, model.calls())
                                : evaluate(check, packId, copy, originals, as, admin);
                        // expectModelCalls 가 있으면 그 확인을 돌리는 동안 흉내 낸 모델이 받은 호출이 그것과 같아야 한다.
                        if (!check.kind().equals("document-model-calls") && check.body().get("expectModelCalls") != null
                                && outcome.passed()) {
                            List<String> during = model.calls().subList(before, model.calls().size());
                            outcome = modelCalls(check, during);
                        }
                    }
                    catch (RuntimeException e) {
                        outcome = AcceptanceChecks.Outcome.broken("확인을 돌리다 오류가 났습니다: " + e.getClass().getSimpleName() + ": " + e.getMessage());
                    }
                    finally {
                        model.chatContent(null);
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
     * 시나리오의 파일의 modelVectors (글에 그 글자가 있으면 그 벡터)와 modelDefaultVector 를 흉내 낸 모델에 준다. 없으면
     * 그대로 둔다.
     */
    static void vectors(Path scenario, FakeModel model) throws IOException {
        Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(scenario, StandardCharsets.UTF_8));
        if (!(loaded instanceof Map<?, ?> top) || !(top.get("modelVectors") instanceof List<?> rules)) {
            return;
        }
        List<FakeModel.VectorRule> read = new ArrayList<>();
        for (Object rule : rules) {
            if (!(rule instanceof Map<?, ?> one) || !(one.get("contains") instanceof String contains) || contains.isEmpty()
                    || !(one.get("vector") instanceof List<?> vector) || vector.isEmpty()) {
                throw new QuestionFileException("questions/documents/scenario.yaml: modelVectors 의 줄마다 contains (글자)와 vector (수의"
                        + " 목록)를 적습니다: " + rule);
            }
            read.add(new FakeModel.VectorRule(contains, json(vector)));
        }
        if (!(top.get("modelDefaultVector") instanceof List<?> otherwise) || otherwise.isEmpty()) {
            throw new QuestionFileException("questions/documents/scenario.yaml: modelVectors 를 적었으면 modelDefaultVector (맞는 규칙이"
                    + " 없을 때의 벡터)도 적습니다.");
        }
        model.vectors(read, json(otherwise));
    }

    /** 흉내 낸 모델이 받은 호출의 경로가 정답 (expectModelCalls)과 같은가. 차례까지 본다. */
    static AcceptanceChecks.Outcome modelCalls(AcceptanceFile.Check check, List<String> calls) {
        if (!(check.body().get("expectModelCalls") instanceof List<?>)) {
            return AcceptanceChecks.Outcome.broken("expectModelCalls (흉내 낸 모델이 받을 호출의 경로의 목록)가 없습니다.");
        }
        List<String> wanted = list(check.body().get("expectModelCalls")).stream().map(String::valueOf).toList();
        return wanted.equals(calls) ? AcceptanceChecks.Outcome.pass()
                : AcceptanceChecks.Outcome.fail("흉내 낸 모델이 받은 호출 " + calls + " (정답: " + wanted + ")");
    }

    private static AcceptanceChecks.Outcome evaluate(AcceptanceFile.Check check, String packId, Path copy, Path originals,
            java.util.function.Function<String, HttpProduct> as, String admin) {
        Map<String, Object> body = check.body();
        HttpProduct http = as.apply(body.get("as") == null ? admin : String.valueOf(body.get("as")));
        int expectedStatus = body.get("expectStatus") == null ? 200 : ((Number) body.get("expectStatus")).intValue();
        Map<String, Object> expect = body.get("expect") == null ? Map.of() : map(body.get("expect"));
        switch (check.kind()) {
            case "document-get", "document-get-after" -> {
                return compare(http.get(address(body, packId)), expectedStatus, expect, packId);
            }
            case "document-post" -> {
                return compare(http.postJson(resolve(text(body, "path"), packId), json(resolved(map(body.get("json")), packId))),
                        expectedStatus, expect, packId);
            }
            case "document-mcp-same" -> {
                // 앞 판 (2025-11-25)의 도구 부르기로 묻고, 같은 사람이 API 에 물은 답과 견준다.
                Map<String, Object> message = new LinkedHashMap<>();
                message.put("jsonrpc", "2.0");
                message.put("id", 1);
                message.put("method", "tools/call");
                message.put("params", Map.of("name", text(body, "tool"), "arguments", resolved(map(body.get("arguments")), packId)));
                Product.Reply called = http.postJson("/api/v1/mcp", json(message));
                Product.Reply asked = http.get(address(body, packId));
                if (called.status() != 200 || asked.status() != 200) {
                    return AcceptanceChecks.Outcome.fail("MCP 는 HTTP " + called.status() + ", API 는 HTTP " + asked.status() + " (둘 다 200 이어야 한다)");
                }
                Object structured = at(called.body(), "result.structuredContent");
                if (!Boolean.FALSE.equals(at(called.body(), "result.isError")) || structured == null) {
                    return AcceptanceChecks.Outcome.fail("도구의 답이 오류이거나 구조가 있는 내용이 없습니다: " + called.body());
                }
                // 견줄 것이 비어 있지 않은지도 본다 (expect).
                AcceptanceChecks.Outcome expected = compare(asked, 200, expect, packId);
                if (!expected.passed()) {
                    return expected;
                }
                return json(structured).equals(json(asked.body())) ? AcceptanceChecks.Outcome.pass()
                        : AcceptanceChecks.Outcome.fail("도구의 답이 API 의 답과 다릅니다. 도구: " + json(structured) + " API: " + json(asked.body()));
            }
            case "document-model-test" -> {
                return compare(http.postJson("/api/v1/document-model-tests", "{}"), expectedStatus, expect, packId);
            }
            case "document-upload" -> {
                return compare(http.postForm("/api/v1/documents", fields(map(body.get("upload")), packId), fileName(text(body, "file")),
                        read(copy, text(body, "file"))), expectedStatus, expect, packId);
            }
            case "document-download", "document-original-removed" -> {
                byte[] original = read(copy, text(body, "file"));
                String address = "/api/v1/document-file?documentId=" + HttpProduct.encoded(resolve(text(body, "documentId"), packId))
                        + "&revisionNo=" + HttpProduct.encoded(text(body, "revisionNo"));
                if (check.kind().equals("document-original-removed")) {
                    // 보관한 원문을 지운다: 원문 보관은 내용의 지문을 파일의 이름으로 쓴다 (D5 6-2절).
                    int removed = removeOriginal(originals, sha256(original));
                    if (removed == 0) {
                        return AcceptanceChecks.Outcome.broken("보관한 원문을 찾지 못해 지우지 못했습니다 (지문 " + sha256(original) + ").");
                    }
                    Product.Reply reply = http.get(address);
                    return compare(reply, expectedStatus, expect, packId);
                }
                HttpProduct.Bytes downloaded = http.getBytes(address);
                if (downloaded.status() != expectedStatus) {
                    return AcceptanceChecks.Outcome.fail("HTTP " + downloaded.status() + " (정답: " + expectedStatus + ")");
                }
                if (expectedStatus != 200) {
                    return AcceptanceChecks.Outcome.pass();
                }
                String sent = sha256(original);
                String received = sha256(downloaded.body());
                return sent.equals(received) ? AcceptanceChecks.Outcome.pass()
                        : AcceptanceChecks.Outcome.fail("내려받은 파일의 지문 " + received + " 이(가) 올린 파일의 지문 " + sent + " 과(와) 다릅니다.");
            }
            default -> {
                return AcceptanceChecks.Outcome.broken("이 실행기가 모르는 종류입니다: " + check.kind());
            }
        }
    }

    /** 물을 주소: path 와, query 에 적은 이름과 값 (적힌 차례. 값의 {pack} 은 그 Pack 의 식별자다). */
    private static String address(Map<String, Object> body, String packId) {
        StringBuilder address = new StringBuilder(text(body, "path"));
        if (body.get("query") != null) {
            char joiner = '?';
            for (Map.Entry<String, Object> entry : map(body.get("query")).entrySet()) {
                address.append(joiner).append(HttpProduct.encoded(entry.getKey())).append('=')
                    .append(HttpProduct.encoded(resolve(String.valueOf(entry.getValue()), packId)));
                joiner = '&';
            }
        }
        return address.toString();
    }

    /** 답의 상태와, 정답에 적은 자리마다의 값을 견준다. 다른 것을 모두 적는다. */
    static AcceptanceChecks.Outcome compare(Product.Reply reply, int expectedStatus, Map<String, Object> expect, String packId) {
        List<String> differences = new ArrayList<>();
        if (reply.status() != expectedStatus) {
            differences.add("HTTP " + reply.status() + " (정답: " + expectedStatus + ") " + reply.body());
        }
        else {
            for (Map.Entry<String, Object> entry : expect.entrySet()) {
                Object actual = at(reply.body(), entry.getKey());
                Object wanted = resolved(entry.getValue(), packId);
                if (!same(wanted, actual)) {
                    differences.add(entry.getKey() + ": " + actual + " (정답: " + wanted + ")");
                }
            }
        }
        return differences.isEmpty() ? AcceptanceChecks.Outcome.pass() : AcceptanceChecks.Outcome.fail(String.join("; ", differences));
    }

    /**
     * 답에서 자리 하나의 값을 읽는다. 자리는 점으로 잇는다: {@code document.effectiveRevision.revisionNo}. 목록은
     * {@code links[0].entityKey} (몇째)나 {@code documents[*].documentNo} (모두: 값의 목록이 된다)로 적는다. 목록의 길이는
     * {@code links[#]} 다. 없는 자리는 null 이다.
     */
    static Object at(Object body, String place) {
        List<Object> current = List.of(body == null ? Map.of() : body);
        boolean many = false;
        for (String part : place.split("\\.")) {
            String name = part.contains("[") ? part.substring(0, part.indexOf('[')) : part;
            String index = part.contains("[") ? part.substring(part.indexOf('[') + 1, part.length() - 1) : null;
            List<Object> next = new ArrayList<>();
            for (Object one : current) {
                Object value = one instanceof Map<?, ?> inner ? inner.get(name) : null;
                if (index == null) {
                    next.add(value);
                }
                else if (index.equals("#")) {
                    next.add(value instanceof List<?> items ? items.size() : null);
                }
                else if (index.equals("*")) {
                    many = true;
                    next.addAll(value instanceof List<?> items ? items : List.of());
                }
                else {
                    int at = Integer.parseInt(index);
                    next.add(value instanceof List<?> items && at < items.size() ? items.get(at) : null);
                }
            }
            current = next;
        }
        return many ? current : current.isEmpty() ? null : current.get(0);
    }

    /** 정답과 답이 같은가. 수는 값으로 견준다 (1 과 1.0 은 같다). 목록은 차례까지 같아야 한다. */
    static boolean same(Object wanted, Object actual) {
        if (wanted == null || actual == null) {
            return wanted == null && actual == null;
        }
        if (wanted instanceof Number left && actual instanceof Number right) {
            return new BigDecimal(left.toString()).compareTo(new BigDecimal(right.toString())) == 0;
        }
        if (wanted instanceof List<?> left && actual instanceof List<?> right) {
            if (left.size() != right.size()) {
                return false;
            }
            for (int i = 0; i < left.size(); i++) {
                if (!same(left.get(i), right.get(i))) {
                    return false;
                }
            }
            return true;
        }
        if (wanted instanceof Map<?, ?> left && actual instanceof Map<?, ?> right) {
            return left.keySet().equals(right.keySet()) && left.keySet().stream().allMatch(key -> same(left.get(key), right.get(key)));
        }
        return wanted.equals(actual);
    }

    /** 글자 안의 {pack} 을 그 Pack 의 식별자로 바꾼다 (정답 파일은 Pack 의 식별자를 적지 않는다: 사본의 이름이 달라도 된다). */
    private static String resolve(String text, String packId) {
        return text.replace("{pack}", packId);
    }

    private static Object resolved(Object value, String packId) {
        if (value instanceof String text) {
            return resolve(text, packId);
        }
        if (value instanceof List<?> items) {
            return items.stream().map(item -> resolved(item, packId)).toList();
        }
        if (value instanceof Map<?, ?> inner) {
            Map<String, Object> changed = new LinkedHashMap<>();
            inner.forEach((key, item) -> changed.put(String.valueOf(key), resolved(item, packId)));
            return changed;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> resolved(Map<String, Object> value, String packId) {
        return (Map<String, Object>) resolved((Object) value, packId);
    }

    /** 올리기의 글자 값들. 차례는 정해져 있다. */
    private static Map<String, String> fields(Map<String, Object> upload, String packId) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("packId", packId);
        for (String name : List.of("documentType", "documentNo", "title", "revisionNo", "validFrom")) {
            fields.put(name, text(upload, name));
        }
        return fields;
    }

    private static String fileName(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private static byte[] read(Path copy, String relative) {
        Path file = copy.resolve(relative).normalize();
        if (!file.startsWith(copy) || !Files.isRegularFile(file)) {
            throw new IllegalStateException("Pack 의 폴더에 그 파일이 없습니다: " + relative);
        }
        try {
            return Files.readAllBytes(file);
        }
        catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static int removeOriginal(Path originals, String sha256) {
        try (Stream<Path> files = Files.walk(originals)) {
            int removed = 0;
            for (Path file : files.filter(Files::isRegularFile).filter(path -> path.getFileName().toString().equals(sha256)).toList()) {
                Files.delete(file);
                removed++;
            }
            return removed;
        }
        catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 이름과 값의 묶음을 JSON 의 글로 적는다 (글자, 수, 참·거짓, 목록, 묶음). */
    static String json(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String text) {
            return HttpProduct.quoted(text);
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        if (value instanceof List<?> items) {
            return items.stream().map(DocumentAcceptanceMain::json).collect(java.util.stream.Collectors.joining(",", "[", "]"));
        }
        if (value instanceof Map<?, ?> inner) {
            return inner.entrySet().stream().map(entry -> HttpProduct.quoted(String.valueOf(entry.getKey())) + ":" + json(entry.getValue()))
                .collect(java.util.stream.Collectors.joining(",", "{", "}"));
        }
        throw new IllegalArgumentException("JSON 으로 적지 못하는 값입니다: " + value.getClass());
    }

    private static String text(Map<String, Object> body, String name) {
        Object value = body.get(name);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalStateException(name + " 이(가) 없습니다: " + body);
        }
        return String.valueOf(value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalStateException("이름과 값의 묶음이 아닙니다: " + value);
        }
        return (Map<String, Object>) map;
    }

    private static List<?> list(Object value) {
        return value instanceof List<?> items ? items : List.of();
    }

    private static Object field(Object body, String name) {
        return body instanceof Map<?, ?> map ? map.get(name) : null;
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
}
