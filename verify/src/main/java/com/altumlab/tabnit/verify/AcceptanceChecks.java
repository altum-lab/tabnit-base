package com.altumlab.tabnit.verify;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * 합격 기준의 확인을 종류마다 제품에 묻고 정답과 견준다 (D4 3절 "합격 기준의 정답", D2 AD-461).
 *
 * <p>묻는 길은 모두 HTTP 다. 정답은 정답 파일의 것이다: 이 클래스에는 Pack 의 값이 없다.
 */
final class AcceptanceChecks {

    /** 저장된 것을 바꾸는 확인. 다른 확인이 끝난 뒤에 돌린다. */
    static final Set<String> MUTATING = Set.of("load-history", "load-rejected", "load-rollback", "transitions");

    /**
     * 확인 하나의 결과.
     *
     * @param passed 통과했는가
     * @param detail 통과하지 못한 까닭. 통과했으면 null
     * @param broken 견주지도 못했는가 (정답 파일이 틀렸다, 제품이 뜻밖의 오류를 답했다, 실행기가 멈췄다). 견줘서 달랐거나
     *        제품에 그 길이 없는 것은 아니다. '아직 통과하지 않음'으로 표시한 확인도 이것은 실패다
     * @param deferred 이 실행에서는 보지 않았는가 (야간에서만 도는 확인인데 야간의 결과를 주지 않았다). 실패가 아니다
     */
    record Outcome(boolean passed, String detail, boolean broken, boolean deferred) {

        static Outcome pass() {
            return new Outcome(true, null, false, false);
        }

        /** 이 실행에서는 보지 않았다: 야간의 결과를 주지 않았다. */
        static Outcome deferred(String detail) {
            return new Outcome(false, detail, false, true);
        }

        /** 견줬는데 정답과 다르다. 또는 제품에 그 길이 없다. */
        static Outcome fail(String detail) {
            return new Outcome(false, detail, false, false);
        }

        /** 견주지 못했다. */
        static Outcome broken(String detail) {
            return new Outcome(false, detail, true, false);
        }
    }

    /** 확인의 표시와 결과로 정해지는 것. */
    enum Verdict {
        /** 통과해야 하고 통과했다. */
        OK,
        /** 아직 통과하지 않는 것으로 표시했고, 견줘서 달랐거나 제품에 길이 없다. 실행은 통과한다. */
        NOT_YET,
        /** 통과해야 하는데 실패했다. 실행이 실패로 끝난다. */
        REGRESSED,
        /** 아직 통과하지 않는 것으로 표시했는데 통과했다. 표시를 떼어야 한다. 실행이 실패로 끝난다. */
        UNEXPECTED_PASS,
        /** 견주지 못했다. 표시가 무엇이든 실행이 실패로 끝난다. */
        BROKEN,
        /** 야간에서만 도는 확인이고 이 실행에는 야간의 결과를 주지 않았다. 실행은 통과하고 그 기능은 통과로 세지 않는다. */
        DEFERRED
    }

    static Verdict verdict(String status, Outcome outcome) {
        if (outcome.deferred()) {
            // 미룰 수 있는 것은 야간의 확인뿐이다.
            return AcceptanceFile.NIGHTLY.equals(status) ? Verdict.DEFERRED : Verdict.BROKEN;
        }
        // 야간의 확인은 결과를 받았으면 통과해야 한다.
        boolean expected = AcceptanceFile.PASS.equals(status) || AcceptanceFile.NIGHTLY.equals(status);
        if (outcome.passed()) {
            return expected ? Verdict.OK : Verdict.UNEXPECTED_PASS;
        }
        if (outcome.broken()) {
            return Verdict.BROKEN;
        }
        return expected ? Verdict.REGRESSED : Verdict.NOT_YET;
    }

    /**
     * 확인이 기대는 것.
     *
     * @param packDir 제품이 읽는 Pack 폴더 (사본). 고쳐 다시 적재하는 확인이 여기를 고친다
     * @param steps 시나리오의 단계마다 판을 올렸을 때의 제품의 답
     * @param results 검증 질문과 전수 대조의 결과. 번호로 찾는다
     * @param as 그 사용자로 로그인한 연결
     * @param baseline 고치지 않은 Pack 으로 돌린 실행의 결과. 그 실행 자신이면 results 와 같다
     * @param signer 이 실행의 열쇠로 Pack 의 사본에 서명한다. 제품은 그 공개 열쇠를 설치 설정으로 받았다 (카드 B-32)
     */
    record Context(String packId, Path packDir, HttpProduct admin, Map<Integer, Product.Reply> steps,
            Map<String, Evaluator.Result> results, QuestionFile checksFile, QuestionFile questions,
            Function<String, HttpProduct> as, OpenApiShape openApi, Map<String, Evaluator.Result> baseline,
            PackSigner signer) {
    }

    private AcceptanceChecks() {
    }

    static Outcome run(AcceptanceFile.Check check, Context context) {
        try {
            return switch (check.kind()) {
                case "questions" -> questions(check, context);
                case "edition-accepted" -> editionAccepted(check, context);
                case "editions-registered" -> editionsRegistered(check, context);
                case "seam" -> seam(check, context);
                case "mapping-test" -> mappingTest(check, context);
                case "quarantine-remember" -> quarantineRemember(check, context);
                case "pack-loaded" -> packLoaded(check, context);
                case "load-history" -> loadHistory(check, context);
                case "load-rejected" -> loadRejected(check, context);
                case "load-rollback" -> loadRollback(check, context);
                case "entity-search" -> entitySearch(check, context);
                case "relation-path" -> relationPath(check, context);
                case "schema" -> schema(check, context);
                case "export-count" -> exportCount(check, context);
                case "impact-history" -> impactHistory(check, context);
                case "notifications" -> notifications(check, context);
                case "notification-mail" -> notificationMail(check, context);
                case "transitions" -> transitions(check, context);
                case "simulation" -> simulation(check, context);
                case "role-table" -> roleTable(check, context);
                case "audit-complete" -> auditComplete(check, context);
                case AcceptanceFile.NIGHTLY_KIND -> nightlyResult(check, nightlyResults(), System.getenv(NIGHTLY_COMMIT));
                default -> Outcome.broken("모르는 종류의 확인입니다: " + check.kind());
            };
        }
        catch (ProductSeams.NoProductPath e) {
            return Outcome.fail(e.getMessage());
        }
        catch (IOException | RuntimeException e) {
            // 견주기 전에 멈췄다. 정답과 다른 것이 아니다: '아직 통과하지 않음'으로 넘기지 않는다.
            return Outcome.broken("확인을 돌리지 못했습니다: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    // ── 야간에서만 도는 확인: 설치한 제품으로 따로 돌린 결과의 파일을 읽는다 (카드 T-12, D2 AD-520) ─────────

    /** 야간의 결과 파일을 둔 폴더를 주는 환경 변수. 주지 않으면 야간의 확인은 미뤄진다. */
    static final String NIGHTLY_RESULTS = "TABNIT_NIGHTLY_RESULTS";

    /** 그 결과가 이 커밋의 것이어야 한다고 주는 환경 변수. 주지 않으면 커밋을 견주지 않는다. */
    static final String NIGHTLY_COMMIT = "TABNIT_NIGHTLY_COMMIT";

    private static Path nightlyResults() {
        String given = System.getenv(NIGHTLY_RESULTS);
        return given == null || given.isBlank() ? null : Path.of(given);
    }

    /**
     * 야간의 결과 파일 ({@code <result>-result.json})을 읽어 판정한다. 이 실행기는 그 일을 하지 않는다: 스크립트가
     * 설치한 제품으로 돌려 남긴 것을 읽는다 (tools/backup-restore-check.sh).
     *
     * @param resultsDir 결과 파일을 둔 폴더. null 이면 이 실행에서는 보지 않는다 (미룬다)
     * @param commit 그 결과가 이 커밋의 것이어야 한다. null 이거나 비었으면 견주지 않는다
     */
    static Outcome nightlyResult(AcceptanceFile.Check check, Path resultsDir, String commit) {
        String name = String.valueOf(check.body().get("result"));
        if (resultsDir == null) {
            return Outcome.deferred("이 실행에는 야간의 결과를 주지 않았습니다 (" + NIGHTLY_RESULTS
                    + " 가 없습니다). 야간 실행에서 확인합니다.");
        }
        Path file = resultsDir.resolve(name + "-result.json");
        if (!Files.isRegularFile(file)) {
            return Outcome.fail("야간의 결과 파일이 없습니다: " + file + ". 그 확인의 스크립트가 끝까지 돌지 못했습니다.");
        }
        Object loaded;
        try {
            loaded = new org.yaml.snakeyaml.Yaml(new org.yaml.snakeyaml.constructor.SafeConstructor(
                    new org.yaml.snakeyaml.LoaderOptions())).load(Files.readString(file, StandardCharsets.UTF_8));
        }
        catch (IOException | RuntimeException e) {
            return Outcome.broken("야간의 결과 파일을 읽지 못했습니다: " + file + ": " + e.getMessage());
        }
        if (!(loaded instanceof Map<?, ?> result)) {
            return Outcome.broken("야간의 결과 파일의 맨 위가 이름과 값의 묶음이 아닙니다: " + file);
        }
        if (!name.equals(result.get("check"))) {
            return Outcome.broken("야간의 결과 파일이 다른 확인의 것입니다: " + file + " (check " + result.get("check") + ").");
        }
        String ran = "커밋 " + result.get("commit") + (Boolean.TRUE.equals(result.get("dirty")) ? " (올리지 않은 변경이 있었다)" : "")
                + ", " + result.get("ranAt");
        if (commit != null && !commit.isBlank() && !commit.equals(result.get("commit"))) {
            return Outcome.fail("야간의 결과가 이 커밋의 것이 아닙니다: 결과는 " + result.get("commit") + ", 지금은 " + commit + ".");
        }
        List<?> differences = list(result.get("differences"));
        String wanted = String.valueOf(map(check.body().get("expect")).get("result"));
        if (!wanted.equals(result.get("result"))) {
            StringBuilder detail = new StringBuilder("야간의 결과가 " + result.get("result") + " 입니다 (" + ran + ").");
            for (Object difference : differences) {
                detail.append(' ').append(field(difference, "table")).append(": ").append(field(difference, "what")).append('.');
            }
            return Outcome.fail(detail.toString());
        }
        // 통과라고 적힌 결과가 스스로 맞는지 본다: 다른 것이 없고, 백업한 뒤에 바꾼 것이 있었다.
        if (!differences.isEmpty() || list(result.get("changedTables")).isEmpty()) {
            return Outcome.fail("야간의 결과가 통과라고 적혔지만 다른 것이 적혀 있거나 백업한 뒤에 바꾼 표가 없습니다 (" + ran + ").");
        }
        return Outcome.pass();
    }

    // ── 이미 있는 검증 질문과 전수 대조를 가리킨다 ─────────────────────────────

    private static Outcome questions(AcceptanceFile.Check check, Context context) {
        List<?> ids = list(check.body().get("ids"));
        if (ids.isEmpty()) {
            return Outcome.fail("가리키는 질문의 번호(ids)가 없습니다.");
        }
        for (Object id : ids) {
            Evaluator.Result result = context.results().get(String.valueOf(id));
            if (result == null) {
                return Outcome.fail("그 번호의 질문이나 대조가 없습니다: " + id);
            }
            if (!result.passed()) {
                return Outcome.fail(id + " 이(가) 통과하지 못했습니다: "
                        + (result.reason() != null ? result.reason() : "정답 " + cut(result.expected()) + " / 제품 " + cut(result.actual())));
            }
        }
        return Outcome.pass();
    }

    private static Outcome editionAccepted(AcceptanceFile.Check check, Context context) {
        for (Object step : list(check.body().get("steps"))) {
            Product.Reply reply = context.steps().get(number(step));
            if (reply == null || reply.status() != 200 || !"ACCEPTED".equals(field(reply.body(), "outcome"))) {
                return Outcome.fail(step + "단계의 판을 받아들이지 않았습니다: " + (reply == null ? "올리지 않았다" : "HTTP " + reply.status()));
            }
        }
        return Outcome.pass();
    }

    /** 그 단계들의 판이 받아들여졌고 판의 번호가 정답과 같다. */
    private static Outcome editionsRegistered(AcceptanceFile.Check check, Context context) {
        List<?> steps = list(check.body().get("steps"));
        List<?> wanted = list(map(check.body().get("expect")).get("editionNos"));
        if (steps.size() != wanted.size()) {
            throw new IllegalStateException(check.id() + " 의 단계의 수와 판의 번호의 수가 다릅니다.");
        }
        for (int i = 0; i < steps.size(); i++) {
            Product.Reply reply = context.steps().get(number(steps.get(i)));
            if (reply == null || reply.status() != 200 || !"ACCEPTED".equals(field(reply.body(), "outcome"))) {
                return Outcome.fail(steps.get(i) + "단계의 판을 받아들이지 않았습니다: "
                        + (reply == null ? "올리지 않았다" : "HTTP " + reply.status() + " " + reply.body()));
            }
            if (number(field(reply.body(), "editionNo")) != number(wanted.get(i))) {
                return Outcome.fail(steps.get(i) + "단계의 판의 번호: 정답 " + wanted.get(i) + " / 제품 " + field(reply.body(), "editionNo"));
            }
        }
        return Outcome.pass();
    }

    private static Outcome seam(AcceptanceFile.Check check, Context context) throws IOException {
        Map<String, Object> answer = ProductSeams.call(text(check, "seam"), map(check.body().get("input")), context);
        Map<String, Object> expect = map(check.body().get("expect"));
        return Objects.equals(answer, expect) ? Outcome.pass() : Outcome.fail("정답 " + expect + " / 제품 " + answer);
    }

    // ── 1-3 매핑 ──────────────────────────────────────────────────

    /**
     * 격리된 행을 견줄 모양으로 옮긴다: 받은 차례 그대로, 행마다 "행 번호 점수 [어긴 속성의 이름]". 차례를 고치지 않는다:
     * 행은 행 번호 순, 어긴 속성은 이름의 글자 코드 순이어야 하고 (D7 5절), 겹치거나 차례가 다르면 다른 답이다.
     *
     * @param product 제품의 답인가. 제품은 어긴 속성을 이름과 이름표의 객체로 준다. 정답 파일은 이름만 적는다
     */
    private static List<String> quarantined(List<?> rows, boolean product) {
        List<String> shown = new ArrayList<>();
        for (Object row : rows) {
            List<String> failed = new ArrayList<>();
            for (Object attribute : list(field(row, "failedAttributes"))) {
                failed.add(String.valueOf(product ? field(attribute, "name") : attribute));
            }
            shown.add(number(field(row, "rowNo")) + " "
                    + new java.math.BigDecimal(String.valueOf(field(row, "score"))).stripTrailingZeros().toPlainString() + " " + failed);
        }
        return shown;
    }

    // ── 1-4 남긴 판정 (카드 C-29) ─────────────────────────────────────────────

    /** 올린 답이나 돌려 본 답의 기준에 못 미친 행을 "행 번호 상태 남긴 판정의 번호"로 적는다. 차례는 제품이 준 그대로다. */
    private static List<String> decidedRows(Object reply, Map<Integer, Long> ruleOfRow) {
        List<String> shown = new ArrayList<>();
        for (Object row : list(field(reply, "quarantinedRows"))) {
            Object ruleId = field(row, "ruleId");
            Integer from = null;
            for (Map.Entry<Integer, Long> known : ruleOfRow.entrySet()) {
                if (ruleId != null && known.getValue() == ((Number) ruleId).longValue()) {
                    from = known.getKey();
                }
            }
            shown.add(number(field(row, "rowNo")) + " " + field(row, "status")
                    + (ruleId == null ? "" : " (판정한 행 " + (from == null ? "모르는 번호 " + ruleId : from) + ")"));
        }
        return shown;
    }

    private static List<String> wantedRows(Object rows) {
        List<String> shown = new ArrayList<>();
        for (Object row : list(rows)) {
            Object from = map(row).get("fromDecisionOfRow");
            shown.add(number(field(row, "rowNo")) + " " + field(row, "status") + (from == null ? "" : " (판정한 행 " + number(from) + ")"));
        }
        return shown;
    }

    /**
     * 파일을 올려 격리된 행의 판정을 남기고, 다음 파일을 올려 그 판정대로 처리됐는지와 어느 판정에서 왔는지를 보고, 남긴 판정을
     * 끈 뒤 첫 파일을 돌려 본다. Pack 을 고쳐 처음부터 넣은 실행 (variant)에서 돈다: 이 확인은 그 실행에 판을 더한다.
     */
    private static Outcome quarantineRemember(AcceptanceFile.Check check, Context context) throws IOException {
        Path file = context.packDir().resolve(text(check, "file")).normalize();
        Path nextFile = context.packDir().resolve(text(check, "nextFile")).normalize();
        for (Path given : List.of(file, nextFile)) {
            if (!given.startsWith(context.packDir()) || !Files.isRegularFile(given)) {
                return Outcome.fail("입력 파일이 Pack 폴더 안에 없습니다: " + given.getFileName());
            }
        }
        String inputSource = text(check, "inputSource");
        Map<String, Object> expect = map(check.body().get("expect"));
        HttpProduct admin = context.admin();
        // (가) 올린다: 격리된 행이 정답과 같다.
        Product.Reply first = admin.submitEdition(context.packId(), inputSource, LocalDate.parse(text(check, "effectiveDate")),
                file.getFileName().toString(), Files.readAllBytes(file));
        if (first.status() != 200 || !"ACCEPTED".equals(field(first.body(), "outcome"))) {
            return Outcome.fail("첫 파일의 판을 받아들이지 않았습니다: HTTP " + first.status() + " " + first.body());
        }
        Map<Integer, Long> ruleOfRow = new java.util.TreeMap<>();
        if (!wantedRows(expect.get("first")).equals(decidedRows(first.body(), ruleOfRow))) {
            return Outcome.fail("첫 판의 격리된 행: 정답 " + wantedRows(expect.get("first")) + " / 제품 " + decidedRows(first.body(), ruleOfRow));
        }
        // (나) 판정을 남긴다. 격리된 행의 id 는 목록에서 그 판과 행 번호로 찾는다.
        String editionId = String.valueOf(field(first.body(), "editionId"));
        Product.Reply pending = admin.get("/api/v1/quarantined-rows?packId=" + HttpProduct.encoded(context.packId()) + "&status=PENDING&limit=200");
        if (pending.status() != 200) {
            return Outcome.fail("격리된 행의 목록: HTTP " + pending.status() + " " + pending.body());
        }
        for (Object decision : list(check.body().get("decisions"))) {
            int rowNo = number(map(decision).get("rowNo"));
            String id = null;
            for (Object row : list(field(pending.body(), "rows"))) {
                if (editionId.equals(field(row, "editionId")) && number(field(row, "rowNo")) == rowNo) {
                    id = String.valueOf(field(row, "id"));
                }
            }
            if (id == null) {
                return Outcome.fail(rowNo + "행이 판정을 기다리는 격리된 행의 목록에 없습니다.");
            }
            Product.Reply decided = admin.postJson("/api/v1/quarantine-decisions", "{\"quarantinedRowId\":" + HttpProduct.quoted(id)
                    + ",\"decision\":" + HttpProduct.quoted(String.valueOf(map(decision).get("decision"))) + ",\"remember\":true}");
            if (decided.status() != 200 || field(decided.body(), "rule") == null) {
                return Outcome.fail(rowNo + "행의 판정을 남기지 못했습니다: HTTP " + decided.status() + " " + decided.body());
            }
            ruleOfRow.put(rowNo, ((Number) field(field(decided.body(), "rule"), "id")).longValue());
        }
        // (다) 다음 파일을 올린다: 같은 값으로 다시 온 행은 남긴 판정대로, 그 판정의 번호와 함께.
        Product.Reply next = admin.submitEdition(context.packId(), inputSource, LocalDate.parse(text(check, "nextEffectiveDate")),
                nextFile.getFileName().toString(), Files.readAllBytes(nextFile));
        if (next.status() != 200 || !"ACCEPTED".equals(field(next.body(), "outcome"))) {
            return Outcome.fail("다음 파일의 판을 받아들이지 않았습니다: HTTP " + next.status() + " " + next.body());
        }
        if (!wantedRows(expect.get("next")).equals(decidedRows(next.body(), ruleOfRow))) {
            return Outcome.fail("다음 판의 행: 정답 " + wantedRows(expect.get("next")) + " / 제품 " + decidedRows(next.body(), ruleOfRow));
        }
        // (라) 남긴 판정의 목록. 항목의 키의 순으로 놓고 견준다 (목록의 차례는 이 확인이 보는 것이 아니다).
        Product.Reply rules = admin.get("/api/v1/quarantine-rules?packId=" + HttpProduct.encoded(context.packId()) + "&limit=200");
        if (rules.status() != 200) {
            return Outcome.fail("남긴 판정의 목록: HTTP " + rules.status() + " " + rules.body());
        }
        List<String> actualRules = new ArrayList<>();
        for (Object rule : list(field(rules.body(), "rules"))) {
            actualRules.add(field(rule, "itemKey") + " " + field(rule, "decision") + " " + number(field(rule, "appliedCount"))
                    + (Boolean.TRUE.equals(field(rule, "active")) ? "" : " 꺼짐"));
        }
        java.util.Collections.sort(actualRules);
        List<String> wantedRules = new ArrayList<>();
        for (Object rule : list(expect.get("rules"))) {
            wantedRules.add(field(rule, "itemKey") + " " + field(rule, "decision") + " " + number(field(rule, "appliedCount")));
        }
        java.util.Collections.sort(wantedRules);
        if (!wantedRules.equals(actualRules)) {
            return Outcome.fail("남긴 판정: 정답 " + wantedRules + " / 제품 " + actualRules);
        }
        // (마) 하나를 끄고 돌려 본다: 그 행은 다시 격리될 행이다.
        Long off = ruleOfRow.get(number(check.body().get("disableDecisionOfRow")));
        if (off == null) {
            return Outcome.fail("끌 판정이 남긴 것 가운데 없습니다: " + check.body().get("disableDecisionOfRow") + "행");
        }
        Product.Reply disabled = admin.postJson("/api/v1/quarantine-rule-updates", "{\"ruleId\":" + off + ",\"active\":false}");
        if (disabled.status() != 200 || !Boolean.FALSE.equals(field(disabled.body(), "active"))) {
            return Outcome.fail("남긴 판정을 끄지 못했습니다: HTTP " + disabled.status() + " " + disabled.body());
        }
        // 첫 파일로 돌려 본다: 바로 앞 판 (다음 파일)과 같은 바이트의 파일은 바뀐 것이 없다는 답만 온다.
        Product.Reply trial = admin.testMapping(context.packId(), inputSource, LocalDate.parse(text(check, "trialEffectiveDate")),
                file.getFileName().toString(), Files.readAllBytes(file));
        if (trial.status() != 200) {
            return Outcome.fail("끈 뒤의 돌려 보기: HTTP " + trial.status() + " " + trial.body());
        }
        // 끈 뒤에는 어느 판정에서 왔는지를 견주지 않는다: 상태만 본다.
        List<String> wantedAfter = wantedRows(expect.get("afterDisable"));
        List<String> actualAfter = new ArrayList<>();
        for (Object row : list(field(trial.body(), "quarantinedRows"))) {
            actualAfter.add(number(field(row, "rowNo")) + " " + field(row, "status"));
        }
        return wantedAfter.equals(actualAfter) ? Outcome.pass() : Outcome.fail("끈 뒤의 행: 정답 " + wantedAfter + " / 제품 " + actualAfter);
    }

    private static Outcome mappingTest(AcceptanceFile.Check check, Context context) throws IOException {
        Path file = context.packDir().resolve(text(check, "file")).normalize();
        if (!file.startsWith(context.packDir()) || !Files.isRegularFile(file)) {
            return Outcome.fail("입력 파일이 Pack 폴더 안에 없습니다: " + text(check, "file"));
        }
        Product.Reply reply = context.admin().testMapping(context.packId(), text(check, "inputSource"),
                LocalDate.parse(text(check, "effectiveDate")), file.getFileName().toString(), Files.readAllBytes(file));
        if (reply.status() != 200) {
            return Outcome.fail("HTTP " + reply.status() + " " + reply.body());
        }
        Map<String, Object> expect = map(check.body().get("expect"));
        Set<Integer> skipped = new TreeSet<>();
        for (Object notice : list(field(reply.body(), "notices"))) {
            if ("SKIPPED_ROW".equals(field(notice, "kind"))) {
                skipped.add(number(field(notice, "rowNo")));
            }
        }
        if (!Objects.equals(expect.get("outcome"), field(reply.body(), "outcome"))) {
            return Outcome.fail("받아들이는가: 정답 " + expect.get("outcome") + " / 제품 " + field(reply.body(), "outcome"));
        }
        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("itemCount", number(field(reply.body(), "itemCount")));
        actual.put("added", number(field(field(reply.body(), "changeCounts"), "added")));
        actual.put("changed", number(field(field(reply.body(), "changeCounts"), "changed")));
        actual.put("removed", number(field(field(reply.body(), "changeCounts"), "removed")));
        actual.put("skippedRows", new ArrayList<>(skipped));
        Map<String, Object> wanted = new LinkedHashMap<>();
        for (String key : actual.keySet()) {
            wanted.put(key, key.equals("skippedRows") ? list(expect.get(key)).stream().map(AcceptanceChecks::number).sorted().toList()
                    : number(expect.get(key)));
        }
        if (expect.containsKey("quarantinedRows")) {
            // 격리될 행의 집합과 점수와 어긴 속성 (카드 C-22). 차례까지 견준다. 점수는 수로 견준다 (0.5 와 0.50 은 같다).
            actual.put("quarantinedRows", quarantined(list(field(reply.body(), "quarantinedRows")), true));
            wanted.put("quarantinedRows", quarantined(list(expect.get("quarantinedRows")), false));
        }
        return wanted.equals(actual) ? Outcome.pass() : Outcome.fail("정답 " + wanted + " / 제품 " + actual);
    }

    // ── 1-5, 5-4 Pack 의 적재 ────────────────────────────────────────────

    private static Outcome packLoaded(AcceptanceFile.Check check, Context context) {
        String version = packVersion(context);
        String wanted = String.valueOf(map(check.body().get("expect")).get("packVersion"));
        return wanted.equals(version) ? Outcome.pass() : Outcome.fail("적재된 Pack 의 버전: 정답 " + wanted + " / 제품 " + version);
    }

    static String packVersion(Context context) {
        Product.Reply packs = context.admin().get("/api/v1/packs");
        if (packs.status() != 200) {
            throw new IllegalStateException("적재된 Pack 의 목록을 읽지 못했습니다: HTTP " + packs.status());
        }
        for (Object pack : list(field(packs.body(), "packs"))) {
            if (context.packId().equals(field(pack, "packId"))) {
                return String.valueOf(field(pack, "packVersion"));
            }
        }
        throw new IllegalStateException("적재된 Pack 의 목록에 이 Pack 이 없습니다: " + context.packId());
    }

    private static Outcome loadHistory(AcceptanceFile.Check check, Context context) throws IOException {
        // 고친 것은 그대로 둔다: 제품에 적재된 것과 폴더가 같아야 뒤의 확인이 헷갈리지 않는다.
        applyEdits(check, context);
        {
            Product.Reply loaded = context.admin().loadPack(context.packId());
            if (loaded.status() != 200) {
                return Outcome.fail("고친 Pack 을 적재하지 못했습니다: HTTP " + loaded.status() + " " + loaded.body());
            }
            Map<String, Object> expect = map(check.body().get("expect"));
            String pack = "packId=" + HttpProduct.encoded(context.packId());
            Product.Reply history = context.admin().get("/api/v1/pack-loads?" + pack + "&limit=200");
            Object latest = null;
            for (Object load : list(field(history.body(), "loads"))) {
                if (latest == null || number(field(load, "seq")) > number(field(latest, "seq"))) {
                    latest = load;
                }
            }
            if (history.status() != 200 || latest == null) {
                return Outcome.fail("적재 이력을 읽지 못했거나 비어 있습니다: HTTP " + history.status());
            }
            if (!Objects.equals(expect.get("packVersion"), field(latest, "packVersion"))
                    || !Objects.equals(expect.get("previousVersion"), field(latest, "previousVersion"))) {
                return Outcome.fail("버전: 정답 " + expect.get("previousVersion") + " → " + expect.get("packVersion") + " / 제품 "
                        + field(latest, "previousVersion") + " → " + field(latest, "packVersion"));
            }
            Product.Reply changes = context.admin()
                .get("/api/v1/pack-load-changes?" + pack + "&seq=" + number(field(latest, "seq")) + "&limit=200");
            if (changes.status() != 200) {
                return Outcome.fail("바뀐 것을 읽지 못했습니다: HTTP " + changes.status());
            }
            List<Map<String, Object>> actual = new ArrayList<>();
            List<?> wanted = list(expect.get("changes"));
            for (Object change : list(field(changes.body(), "changes"))) {
                // 정답이 적은 항목만 견준다 (종류, 바뀜, 앞뒤 값). 이름과 항목의 표기는 제품의 것이다.
                Map<String, Object> row = new LinkedHashMap<>();
                for (Object key : wanted.isEmpty() ? List.of() : map(wanted.get(0)).keySet()) {
                    row.put(String.valueOf(key), field(change, String.valueOf(key)));
                }
                actual.add(row);
            }
            List<Map<String, Object>> expected = wanted.stream().map(AcceptanceChecks::map).map(LinkedHashMap::new)
                .map(row -> (Map<String, Object>) row).toList();
            return expected.equals(actual) ? Outcome.pass() : Outcome.fail("바뀐 것: 정답 " + expected + " / 제품 " + actual);
        }
    }

    /**
     * 적재된 Pack 을 바로 앞의 적재로 되돌린 뒤의 버전과 규칙 하나의 이름표 (D4 3절의 load-rollback, 기능 4-1, D2 AD-557).
     * 앞에서 Pack 을 고쳐 다시 적재한 확인 (load-history)의 뒤에 돈다: 적재가 둘 이상 있어야 한다. 폴더는 건드리지 않는다
     * (되돌리기는 보관한 정의로 한다).
     */
    private static Outcome loadRollback(AcceptanceFile.Check check, Context context) {
        String pack = "packId=" + HttpProduct.encoded(context.packId());
        Product.Reply history = context.admin().get("/api/v1/pack-loads?" + pack + "&limit=200");
        if (history.status() != 200) {
            return Outcome.fail("적재 이력을 읽지 못했습니다: HTTP " + history.status());
        }
        // 가장 뒤의 적재와 그 바로 앞의 적재. 차례 (seq)로 가린다.
        int latest = 0;
        for (Object load : list(field(history.body(), "loads"))) {
            latest = Math.max(latest, number(field(load, "seq")));
        }
        if (latest < 2) {
            return Outcome.fail("되돌릴 앞의 적재가 없습니다: 적재가 " + latest + "번뿐입니다.");
        }
        int target = latest - 1;
        Product.Reply rolled = context.admin().postJson("/api/v1/pack-rollbacks",
                "{\"packId\":" + HttpProduct.quoted(context.packId()) + ",\"seq\":" + target + "}");
        if (rolled.status() != 200 || !"ROLLED_BACK".equals(field(rolled.body(), "outcome"))) {
            return Outcome.fail("되돌리지 못했습니다: HTTP " + rolled.status() + " " + rolled.body());
        }
        Map<String, Object> expect = map(check.body().get("expect"));
        String version = packVersion(context);
        if (!Objects.equals(expect.get("packVersion"), version)) {
            return Outcome.fail("되돌린 뒤의 버전: 정답 " + expect.get("packVersion") + " / 제품 " + version);
        }
        Product.Reply definition = context.admin().get("/api/v1/pack-definition?" + pack);
        if (definition.status() != 200) {
            return Outcome.fail("Pack 의 정의를 읽지 못했습니다: HTTP " + definition.status());
        }
        Object label = null;
        for (Object rule : list(field(definition.body(), "rules"))) {
            if (text(check, "ruleNo").equals(field(rule, "ruleNo"))) {
                label = field(rule, "label");
            }
        }
        if (!Objects.equals(expect.get("ruleLabel"), label)) {
            return Outcome.fail("되돌린 뒤의 규칙 " + text(check, "ruleNo") + " 의 이름표: 정답 " + expect.get("ruleLabel") + " / 제품 " + label);
        }
        // 이력의 가장 뒤의 줄이 되돌리기이고 어느 적재로 되돌렸는지가 남는다.
        Product.Reply after = context.admin().get("/api/v1/pack-loads?" + pack + "&limit=200");
        Object last = null;
        for (Object load : list(field(after.body(), "loads"))) {
            if (last == null || number(field(load, "seq")) > number(field(last, "seq"))) {
                last = load;
            }
        }
        if (last == null || !"ROLLED_BACK".equals(field(last, "outcome")) || number(field(last, "rolledBackToSeq")) != target) {
            return Outcome.fail("이력의 가장 뒤의 줄이 그 적재로의 되돌리기가 아닙니다: " + last);
        }
        return Outcome.pass();
    }

    private static Outcome loadRejected(AcceptanceFile.Check check, Context context) throws IOException {
        String versionBefore = packVersion(context);
        Map<String, String> before = applyEdits(check, context);
        try {
            Product.Reply loaded = context.admin().loadPack(context.packId());
            int wanted = number(map(check.body().get("expect")).get("status"));
            if (loaded.status() != wanted) {
                return Outcome.fail("정답 HTTP " + wanted + " / 제품 HTTP " + loaded.status() + " " + loaded.body());
            }
            String versionAfter = packVersion(context);
            return Objects.equals(versionBefore, versionAfter) ? Outcome.pass()
                    : Outcome.fail("거부한 뒤에 적재된 Pack 의 버전이 달라졌습니다: " + versionBefore + " → " + versionAfter);
        }
        finally {
            // 거부된 Pack 을 폴더에 남기지 않는다.
            for (Map.Entry<String, String> file : before.entrySet()) {
                Files.writeString(context.packDir().resolve(file.getKey()), file.getValue(), StandardCharsets.UTF_8);
            }
        }
    }

    /** 정답 파일이 적은 대로 Pack 의 사본을 고친다. @return 고치기 전의 글 (파일의 이름으로 찾는다) */
    static Map<String, String> applyEdits(AcceptanceFile.Check check, Context context) throws IOException {
        return applyEdits(list(check.body().get("edits")), context.packDir());
    }

    static Map<String, String> applyEdits(List<?> edits, Path packDir) throws IOException {
        Map<String, String> before = new LinkedHashMap<>();
        for (Object item : edits) {
            Map<String, Object> edit = map(item);
            String name = String.valueOf(edit.get("file"));
            Path file = packDir.resolve(name).normalize();
            if (!file.startsWith(packDir) || !Files.isRegularFile(file)) {
                throw new IOException("고칠 파일이 Pack 폴더 안에 없습니다: " + name);
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            before.putIfAbsent(name, text);
            String find = String.valueOf(edit.get("find"));
            int at = text.indexOf(find);
            if (at < 0 || text.indexOf(find, at + 1) >= 0) {
                throw new IOException(name + " 에 고칠 글이 없거나 둘 이상입니다: " + find);
            }
            Files.writeString(file, text.replace(find, String.valueOf(edit.get("replace"))), StandardCharsets.UTF_8);
        }
        return before;
    }

    // ── 2-2, 2-3, 2-5, 2-6 ─────────────────────────────────────────────

    private static Outcome entitySearch(AcceptanceFile.Check check, Context context) {
        String path = "/api/v1/entities?packId=" + HttpProduct.encoded(context.packId()) + "&entityType="
                + HttpProduct.encoded(text(check, "entityType")) + "&asOf=" + text(check, "asOf");
        // 속성으로 거르기 (D2 AD-506)는 정답 파일이 적었을 때만 보낸다. 둘은 함께 적는다.
        if (check.body().containsKey("attribute") || check.body().containsKey("attributeValue")) {
            path += "&attribute=" + HttpProduct.encoded(text(check, "attribute")) + "&attributeValue="
                    + HttpProduct.encoded(text(check, "attributeValue"));
        }
        List<Object> found = whole(context.admin(), path, "entities");
        Set<String> actual = new TreeSet<>();
        for (Object entity : found) {
            actual.add(String.valueOf(field(entity, "entityKey")));
        }
        Set<String> wanted = new TreeSet<>();
        list(map(check.body().get("expect")).get("keys")).forEach(key -> wanted.add(String.valueOf(key)));
        if (actual.size() != found.size()) {
            return Outcome.fail("제품의 답에 같은 개체가 두 번 있습니다.");
        }
        return wanted.equals(actual) ? Outcome.pass() : Outcome.fail(difference(wanted, actual));
    }

    private static Outcome relationPath(AcceptanceFile.Check check, Context context) {
        Product.Reply reply = context.admin()
            .get("/api/v1/relation-path?fromEntityId=" + HttpProduct.encoded(entityId(context, check.body().get("from")))
                    + "&toEntityId=" + HttpProduct.encoded(entityId(context, check.body().get("to"))) + "&asOf=" + text(check, "asOf"));
        if (reply.status() != 200) {
            return Outcome.fail("HTTP " + reply.status() + " " + reply.body());
        }
        Map<String, Object> expect = map(check.body().get("expect"));
        boolean sameFound = Objects.equals(expect.get("found"), field(reply.body(), "found"));
        Object length = field(reply.body(), "length");
        boolean sameLength = expect.get("length") == null ? length == null : length != null && number(expect.get("length")) == number(length);
        // 가장 짧은 경로의 수 (D2 AD-507)는 정답 파일이 적었을 때만 견준다. 글자 그대로 견준다 (제품이 10진수의 글자로 준다).
        Object count = field(reply.body(), "shortestPathCount");
        boolean sameCount = !expect.containsKey("shortestPathCount")
                || (count instanceof String && count.equals(String.valueOf(expect.get("shortestPathCount"))));
        return sameFound && sameLength && sameCount ? Outcome.pass()
                : Outcome.fail("정답 found=" + expect.get("found") + " length=" + expect.get("length")
                        + (expect.containsKey("shortestPathCount") ? " shortestPathCount=" + expect.get("shortestPathCount") : "")
                        + " / 제품 found=" + field(reply.body(), "found") + " length=" + length + " shortestPathCount=" + count);
    }

    private static Outcome schema(AcceptanceFile.Check check, Context context) {
        StringBuilder path = new StringBuilder(text(check, "path"));
        char join = '?';
        for (Map.Entry<String, Object> item : map(check.body().get("query")).entrySet()) {
            Object value = item.getValue() instanceof Map<?, ?> ? entityId(context, item.getValue()) : item.getValue();
            path.append(join).append(item.getKey()).append('=').append(HttpProduct.encoded(String.valueOf(value)));
            join = '&';
        }
        Product.Reply reply = context.admin().get(path.toString());
        if (reply.status() != 200) {
            return Outcome.fail("HTTP " + reply.status() + " " + reply.body());
        }
        List<String> problems = new ArrayList<>(context.openApi().mismatches(text(check, "operationId"), reply.body()));
        // 기준이 따로 적은 것: 조회 시점과 근거가 답에 있다.
        for (Object name : list(check.body().get("present"))) {
            if (field(reply.body(), String.valueOf(name)) == null) {
                problems.add("답에 " + name + " 이(가) 없습니다.");
            }
        }
        for (Map.Entry<String, Object> same : map(check.body().get("equal")).entrySet()) {
            if (!Objects.equals(String.valueOf(same.getValue()), String.valueOf(field(reply.body(), same.getKey())))) {
                problems.add("답의 " + same.getKey() + ": 물은 값 " + same.getValue() + " / 제품 " + field(reply.body(), same.getKey()));
            }
        }
        List<?> items = list(field(reply.body(), String.valueOf(check.body().getOrDefault("each", "targets"))));
        int least = number(check.body().getOrDefault("atLeast", 1));
        if (items.size() < least) {
            problems.add("답의 대상이 " + items.size() + "개입니다. " + least + "개 이상이어야 근거를 볼 수 있습니다.");
        }
        for (Object item : items) {
            for (Object name : list(check.body().get("eachPresent"))) {
                // 점으로 안쪽을 가리킨다. 있어야 하고, 목록이면 비어 있지 않아야 한다 (빈 경로는 근거가 아니다).
                Object at = item;
                for (String part : String.valueOf(name).split("\\.")) {
                    at = field(at, part);
                }
                if (at == null || (at instanceof List<?> inner && inner.isEmpty())) {
                    problems.add("대상 " + field(item, "entityId") + " 에 " + name + " 이(가) 없거나 비어 있습니다.");
                }
            }
        }
        return problems.isEmpty() ? Outcome.pass() : Outcome.fail(String.join(" / ", problems.subList(0, Math.min(5, problems.size()))));
    }

    private static Outcome exportCount(AcceptanceFile.Check check, Context context) {
        String query = query(check, context);
        int wanted = number(map(check.body().get("expect")).get("total"));
        Product.Reply listed = context.admin().get(text(check, "list") + "?" + query + "&limit=1");
        if (listed.status() != 200) {
            return Outcome.fail("목록: HTTP " + listed.status() + " " + listed.body());
        }
        int total = number(field(listed.body(), "total"));
        Product.Reply file = context.admin().get(text(check, "export") + "?" + query + "&format=csv");
        if (file.status() != 200 || !(file.body() instanceof String csv)) {
            return Outcome.fail("파일: HTTP " + file.status() + " " + cut(String.valueOf(file.body())));
        }
        int rows = csvRecords(csv) - 1;
        return total == wanted && rows == wanted ? Outcome.pass()
                : Outcome.fail("정답 " + wanted + "건 / 목록의 전체 수 " + total + "건 / 파일의 행 " + rows + "건");
    }

    /** CSV 의 줄의 수 (머리 줄 포함). 따옴표 안의 줄바꿈은 줄을 나누지 않는다. */
    static int csvRecords(String csv) {
        int records = 0;
        boolean quoted = false;
        boolean any = false;
        for (int i = 0; i < csv.length(); i++) {
            char c = csv.charAt(i);
            if (c == '"') {
                quoted = !quoted;
            }
            if (c == '\n' && !quoted) {
                records += any ? 1 : 0;
                any = false;
            }
            else if (c != '\r' && c != '﻿') {
                any = true;
            }
        }
        return records + (any ? 1 : 0);
    }

    private static String query(AcceptanceFile.Check check, Context context) {
        StringBuilder query = new StringBuilder();
        for (Map.Entry<String, Object> item : map(check.body().get("query")).entrySet()) {
            Object value = item.getValue();
            if (value instanceof Map<?, ?> change && change.containsKey("step")) {
                value = changeEventId(context, change);
            }
            else if ("$packId".equals(value)) {
                value = context.packId();
            }
            query.append(query.isEmpty() ? "" : "&").append(item.getKey()).append('=').append(HttpProduct.encoded(String.valueOf(value)));
        }
        return query.toString();
    }

    // ── 3-6 영향 범위의 이력 ───────────────────────────────────────────

    private static Outcome impactHistory(AcceptanceFile.Check check, Context context) {
        Map<String, Object> expect = map(check.body().get("expect"));
        List<Object> listed = whole(context.admin(), "/api/v1/change-events?packId=" + HttpProduct.encoded(context.packId()), "changes");
        if (listed.size() != number(expect.get("total"))) {
            return Outcome.fail("변동 이벤트의 수: 정답 " + expect.get("total") + " / 제품 " + listed.size());
        }
        for (Object item : list(expect.get("changes"))) {
            Map<String, Object> wanted = map(item);
            String id = changeEventId(context, wanted);
            Object found = listed.stream().filter(change -> id.equals(field(change, "changeEventId"))).findFirst().orElse(null);
            if (found == null) {
                return Outcome.fail("목록에 그 변동이 없습니다: " + wanted);
            }
            Object count = field(found, "impactTargetCount");
            Product.Reply scope = context.admin().get("/api/v1/impact-scopes?changeEventId=" + HttpProduct.encoded(id) + "&limit=1");
            if (count == null || number(count) != number(wanted.get("targets")) || scope.status() != 200
                    || number(field(scope.body(), "total")) != number(wanted.get("targets"))) {
                return Outcome.fail(wanted.get("step") + "단계 " + wanted.get("itemKey") + ": 정답 " + wanted.get("targets")
                        + " / 목록의 수 " + count + " / 영향 범위 HTTP " + scope.status() + " " + field(scope.body(), "total"));
            }
        }
        return Outcome.pass();
    }

    // ── 4-4 알림 ──────────────────────────────────────────────────

    private static Outcome notifications(AcceptanceFile.Check check, Context context) {
        List<Object> all = whole(context.as().apply(text(check, "user")), "/api/v1/notifications?unreadOnly=false", "notifications");
        String kind = text(check, "notificationKind");
        long actual = all.stream().filter(item -> kind.equals(field(item, "kind"))).count();
        int wanted = number(map(check.body().get("expect")).get("count"));
        return actual == wanted ? Outcome.pass() : Outcome.fail("알림 (" + kind + "): 정답 " + wanted + " / 제품 " + actual);
    }

    private static Outcome notificationMail(AcceptanceFile.Check check, Context context) {
        List<Object> all = whole(context.as().apply(text(check, "user")), "/api/v1/notifications?unreadOnly=false", "notifications");
        // 보낸 기록의 값의 이름은 그 기능의 카드가 규격에 정한다. 여기서는 "보내지 않았다"가 아닌 것만 요구한다.
        String unsent = String.valueOf(map(check.body().get("expect")).get("mailStatusIsNot"));
        long still = all.stream().filter(item -> field(item, "mailStatus") == null || unsent.equals(field(item, "mailStatus"))).count();
        if (all.isEmpty()) {
            return Outcome.fail("알림이 하나도 없습니다.");
        }
        return still == 0 ? Outcome.pass()
                : Outcome.fail("메일의 기록이 없거나 " + unsent + " 인 알림이 " + still + " / " + all.size() + " 건입니다.");
    }

    // ── 4-5 전이와 이력 ───────────────────────────────────────────────

    private static Outcome transitions(AcceptanceFile.Check check, Context context) {
        String user = text(check, "user");
        HttpProduct http = context.as().apply(user);
        String changeEventId = changeEventId(context, map(check.body().get("change")));
        Map<String, Object> target = map(check.body().get("target"));
        String actionId = null;
        for (Object action : list(field(context.admin().actions(context.packId(), changeEventId).body(), "actions"))) {
            if (text(check, "ruleNo").equals(field(action, "ruleNo"))
                    && Objects.equals(target.get("type"), field(field(action, "target"), "entityType"))
                    && Objects.equals(String.valueOf(target.get("key")), field(field(action, "target"), "entityKey"))) {
                actionId = String.valueOf(field(action, "id"));
            }
        }
        if (actionId == null) {
            return Outcome.fail("그 조치가 없습니다: 규칙 " + text(check, "ruleNo") + " 대상 " + target);
        }
        String asked = "/api/v1/action?actionId=" + HttpProduct.encoded(actionId);
        for (Object item : list(check.body().get("decisions"))) {
            Map<String, Object> decision = map(item);
            int revision = number(field(field(http.get(asked).body(), "action"), "revision"));
            Product.Reply decided = http.postJson("/api/v1/action-decisions",
                    "{\"actionId\":" + HttpProduct.quoted(actionId) + ",\"decision\":" + HttpProduct.quoted(String.valueOf(decision.get("decision")))
                            + ",\"expectedRevision\":" + revision + ",\"note\":"
                            + (decision.get("note") == null ? "null" : HttpProduct.quoted(String.valueOf(decision.get("note")))) + "}");
            if (decided.status() != 200) {
                return Outcome.fail(decision.get("decision") + ": HTTP " + decided.status() + " " + decided.body());
            }
        }
        List<?> history = list(field(http.get(asked).body(), "history"));
        List<?> wanted = list(map(check.body().get("expect")).get("history"));
        List<String> actual = new ArrayList<>();
        String last = "";
        for (int i = 0; i < history.size(); i++) {
            Object line = history.get(i);
            String at = String.valueOf(field(line, "decidedAt"));
            // 누가, 언제, 앞뒤가 차례대로 남는다. 때는 정답에 적지 않는다: 있고, 뒤로 가지 않는 것만 본다.
            if (number(field(line, "seq")) != i + 1 || !user.equals(field(line, "decidedBy")) || field(line, "decidedAt") == null
                    || at.compareTo(last) < 0) {
                return Outcome.fail("이력의 " + (i + 1) + "째 줄의 차례, 누가, 언제가 맞지 않습니다: " + line);
            }
            last = at;
            // 정답이 그 줄의 사유를 적었으면 사유도 견준다 (기능 4-7, D2 AD-557). 적지 않은 줄은 앞뒤만 본다.
            boolean noted = i < wanted.size() && map(wanted.get(i)).containsKey("note");
            actual.add(field(line, "fromStatus") + " → " + field(line, "toStatus") + (noted ? " (" + field(line, "note") + ")" : ""));
        }
        List<String> expected = wanted.stream()
            .map(line -> map(line).get("from") + " → " + map(line).get("to")
                    + (map(line).containsKey("note") ? " (" + map(line).get("note") + ")" : ""))
            .toList();
        return expected.equals(actual) ? Outcome.pass() : Outcome.fail("이력: 정답 " + expected + " / 제품 " + actual);
    }

    // ── 4-6 규칙 돌려 보기 ─────────────────────────────────────────────

    /** 규칙을 꺼 둔 Pack 의 실행에서 돈다 (정답 파일의 variant). 정답은 전수 대조의 그 변동의 조치다. */
    private static Outcome simulation(AcceptanceFile.Check check, Context context) {
        String reference = text(check, "expectFrom");
        QuestionFile.Question question = context.checksFile().questions().stream().filter(q -> q.id().equals(reference)).findFirst()
            .orElse(null);
        if (question == null) {
            return Outcome.fail("정답으로 가리킨 대조가 없습니다: " + reference);
        }
        // (가) 활성화한 뒤의 실제: 고치지 않은 Pack 의 실행에서 저장된 조치가 정답과 같다.
        Evaluator.Result enabled = context.baseline().get(reference);
        if (enabled == null || !enabled.passed()) {
            return Outcome.fail("켜 둔 Pack 의 저장된 조치가 정답과 다릅니다: " + reference);
        }
        // (나) 꺼 둔 Pack 에서는 그 규칙의 조치가 저장되지 않았다.
        String changeEventId = changeEventId(context, map(question.body().get("change")));
        String ruleNo = text(check, "ruleNo");
        Product.Reply before = context.admin().actions(context.packId(), changeEventId);
        if (before.status() != 200) {
            return Outcome.fail("저장된 조치를 읽지 못했습니다: HTTP " + before.status());
        }
        List<?> stored = list(field(before.body(), "actions"));
        if (stored.stream().anyMatch(action -> ruleNo.equals(field(action, "ruleNo")))) {
            return Outcome.fail("꺼 둔 규칙 " + ruleNo + " 의 조치가 저장되어 있습니다.");
        }
        // (다) 꺼 둔 규칙을 켠 것으로 돌려 본 조치가 정답과 같다. 견주는 것은 질문과 같다 (규칙, 우선순위, 대상, 기한, 담당자, 근거).
        Product.Reply simulated = context.admin()
            .get("/api/v1/rule-simulation?changeEventId=" + HttpProduct.encoded(changeEventId) + "&includeDisabled=true");
        if (simulated.status() != 200) {
            return Outcome.fail("돌려 보기: HTTP " + simulated.status() + " " + simulated.body());
        }
        List<Object> candidates = new ArrayList<>();
        boolean fromDisabled = false;
        for (Object item : list(field(simulated.body(), "actions"))) {
            candidates.add(field(item, "action"));
            fromDisabled |= Boolean.TRUE.equals(field(item, "fromDisabledRule")) && ruleNo.equals(field(field(item, "action"), "ruleNo"));
        }
        if (!fromDisabled) {
            return Outcome.fail("돌려 본 조치에 꺼 둔 규칙 " + ruleNo + " 에서 나온 것이 없습니다.");
        }
        // 돌려 본 조치는 만드는 차례로 온다 (우선순위, 규칙 번호, 대상. 규격의 simulateRules). 정답은 조치의 목록의 차례다
        // (기한, 우선순위, 규칙 번호, 대상. D2 AD-243). 기준은 두 결과가 같은가이므로 목록의 차례로 놓고 견준다.
        candidates.sort(java.util.Comparator.comparing((Object action) -> String.valueOf(field(action, "dueDate")))
            .thenComparing(action -> number(field(action, "priority")))
            .thenComparing(action -> String.valueOf(field(action, "ruleNo")), Evaluator.CODE_POINT_ORDER)
            .thenComparing(action -> String.valueOf(field(field(action, "target"), "entityId")), Evaluator.CODE_POINT_ORDER));
        Product answering = new SimulatedActions(context.admin(), candidates);
        QuestionFile single = new QuestionFile(context.checksFile().fileName(), context.checksFile().scenarioId(),
                context.checksFile().title(), context.checksFile().steps(), List.of(question));
        Evaluator.Result result = new Evaluator(context.packId(), answering).evaluate(single, context.steps()).get(0);
        // (라) 돌려 본 뒤에도 저장된 조치는 그대로다.
        Product.Reply afterwards = context.admin().actions(context.packId(), changeEventId);
        if (afterwards.status() != 200 || !Objects.equals(stored, list(field(afterwards.body(), "actions")))) {
            return Outcome.fail("돌려 본 뒤에 그 변동의 저장된 조치가 달라졌습니다 (HTTP " + afterwards.status() + ").");
        }
        return result.passed() ? Outcome.pass()
                : Outcome.fail("돌려 본 조치가 정답과 다릅니다: "
                        + (result.reason() != null ? result.reason() : "정답 " + cut(result.expected()) + " / 제품 " + cut(result.actual())));
    }

    /** 조치를 물으면 돌려 본 조치를 답한다. 그 밖의 것은 제품에 그대로 묻는다. */
    private record SimulatedActions(HttpProduct product, List<Object> candidates) implements Product {

        @Override
        public Reply relations(String entityId, LocalDate asOf) {
            return this.product.relations(entityId, asOf);
        }

        @Override
        public Reply relationMap(String entityId, LocalDate asOf, int depth) {
            return this.product.relationMap(entityId, asOf, depth);
        }

        @Override
        public Reply attributeValues(String entityId, LocalDate asOf) {
            return this.product.attributeValues(entityId, asOf);
        }

        @Override
        public Reply impactScope(String changeEventId) {
            return this.product.impactScope(changeEventId);
        }

        @Override
        public Reply actions(String packId, String changeEventId) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("total", this.candidates.size());
            body.put("actions", this.candidates);
            return new Reply(200, body);
        }
    }

    // ── 5-1 역할별 허용 ───────────────────────────────────────────────

    private static Outcome roleTable(AcceptanceFile.Check check, Context context) {
        Map<String, Object> users = map(check.body().get("usersByRole"));
        List<String> wrong = new ArrayList<>();
        for (Object item : list(check.body().get("rows"))) {
            Map<String, Object> row = map(item);
            String path = String.valueOf(row.get("path")).replace("{packId}", HttpProduct.encoded(context.packId()));
            for (Map.Entry<String, Object> user : users.entrySet()) {
                HttpProduct http = context.as().apply(String.valueOf(user.getValue()));
                Product.Reply reply = "GET".equals(row.get("method")) ? http.get(path)
                        : http.postJson(path, String.valueOf(row.getOrDefault("body", "{}")).replace("{packId}", context.packId()));
                // 허용은 "권한 때문에 막히지 않는다"다: 처리했거나 (200), 권한을 지난 뒤에 입력이나 상태나 본문의 형식 때문에
                // 거부했다 (400, 409, 415, 422). 거부는 403 이다. 그 밖의 답 (401, 404, 405, 500 따위)은 어느 쪽으로도 치지 않는다.
                String seen = reply.status() == 403 ? "forbidden"
                        : List.of(200, 400, 409, 415, 422).contains(reply.status()) ? "allowed" : "뜻밖의 답";
                if (!seen.equals(row.get(user.getKey()))) {
                    wrong.add(user.getKey() + " " + row.get("method") + " " + row.get("path") + ": 정답 " + row.get(user.getKey())
                            + " / 제품 HTTP " + reply.status());
                }
            }
        }
        return wrong.isEmpty() ? Outcome.pass() : Outcome.fail(String.join(" / ", wrong));
    }

    // ── 5-2 감사 기록 ────────────────────────────────────────────────

    private static Outcome auditComplete(AcceptanceFile.Check check, Context context) {
        String actor = text(check, "user");
        HttpProduct http = context.as().apply(actor);
        String asked = "/api/v1/audit-records?actor=" + HttpProduct.encoded(actor);
        int highest = 0;
        for (Object record : whole(context.admin(), asked, "records")) {
            highest = Math.max(highest, number(field(record, "id")));
        }
        List<?> requests = list(check.body().get("requests"));
        List<Integer> sent = new ArrayList<>();
        for (Object item : requests) {
            Map<String, Object> request = map(item);
            String path = String.valueOf(request.get("path")).replace("{packId}", HttpProduct.encoded(context.packId()));
            Product.Reply reply = "GET".equals(request.get("method")) ? http.get(path)
                    : http.postJson(path, String.valueOf(request.getOrDefault("body", "{}")));
            // 요청마다 정답 파일이 적은 답이어야 한다: 성공, 틀린 입력, 권한 없음을 섞어 보낸 것이 맞는지 본다.
            if (reply.status() != number(request.get("status"))) {
                return Outcome.fail(request.get("method") + " " + request.get("path") + ": 정답 HTTP " + request.get("status")
                        + " / 제품 HTTP " + reply.status());
            }
            sent.add(reply.status());
        }
        // 요청 하나는 "시작과 결과의 두 줄"이거나 "권한이 없어 거부된 한 줄"이다 (D7 9절). 보낸 수만큼 있어야 한다.
        int started = 0;
        int finished = 0;
        int denied = 0;
        Set<Integer> startedIds = new TreeSet<>();
        Set<Integer> pointed = new TreeSet<>();
        List<Integer> recorded = new ArrayList<>();
        for (Object record : whole(context.admin(), asked, "records")) {
            if (number(field(record, "id")) <= highest) {
                continue;
            }
            if ("STARTED".equals(field(record, "outcome"))) {
                started++;
                startedIds.add(number(field(record, "id")));
            }
            else if (field(record, "startedId") != null) {
                finished++;
                pointed.add(number(field(record, "startedId")));
                recorded.add(field(record, "httpStatus") == null ? -1 : number(field(record, "httpStatus")));
            }
            else if ("DENIED".equals(field(record, "outcome"))) {
                denied++;
                recorded.add(field(record, "httpStatus") == null ? -1 : number(field(record, "httpStatus")));
            }
            else {
                return Outcome.fail("시작의 줄도 결과의 줄도 거부의 줄도 아닌 줄이 있습니다: " + record);
            }
        }
        // 결과의 줄과 거부의 줄에 적힌 응답의 상태가, 보낸 요청이 받은 응답의 상태와 하나씩 짝이 맞아야 한다.
        boolean complete = started + denied == requests.size() && finished == started && startedIds.equals(pointed)
                && sent.stream().sorted().toList().equals(recorded.stream().sorted().toList());
        return complete ? Outcome.pass()
                : Outcome.fail("보낸 요청 " + requests.size() + "건 (응답 " + sent + ") / 감사 기록: 시작 " + started + ", 결과 " + finished
                        + ", 거부 " + denied + " (응답 " + recorded + ")");
    }

    // ── 함께 쓰는 것 ────────────────────────────────────────────────

    /** 나눠 주는 목록을 끝까지 받는다. */
    static List<Object> whole(HttpProduct http, String path, String listKey) {
        List<Object> all = new ArrayList<>();
        while (true) {
            Product.Reply page = http.get(path + (path.contains("?") ? "&" : "?") + "offset=" + all.size() + "&limit=200");
            if (page.status() != 200) {
                throw new IllegalStateException("HTTP " + page.status() + " " + path + " " + page.body());
            }
            List<?> items = list(field(page.body(), listKey));
            all.addAll(items);
            if (items.isEmpty() || all.size() >= number(field(page.body(), "total"))) {
                return all;
            }
        }
    }

    /** 시나리오의 단계와 항목의 키로 그 변동 이벤트의 식별자를 찾는다. */
    static String changeEventId(Context context, Map<?, ?> change) {
        Product.Reply reply = context.steps().get(number(change.get("step")));
        String key = change.get("itemKey") instanceof List<?> parts
                ? String.join("|", parts.stream().map(String::valueOf).toList()) : String.valueOf(change.get("itemKey"));
        if (reply != null) {
            for (Object item : list(field(reply.body(), "changes"))) {
                if (key.equals(field(item, "itemKey"))) {
                    return String.valueOf(field(item, "changeEventId"));
                }
            }
        }
        throw new IllegalStateException(change.get("step") + "단계에 그 항목의 변동이 없습니다: " + key);
    }

    private static String entityId(Context context, Object ref) {
        return Ids.entity(context.packId(), ref);
    }

    private static String difference(Set<String> wanted, Set<String> actual) {
        Set<String> missing = new TreeSet<>(wanted);
        missing.removeAll(actual);
        Set<String> extra = new TreeSet<>(actual);
        extra.removeAll(wanted);
        return "누락 " + missing.size() + "건 " + cut(missing.toString()) + " / 과잉 " + extra.size() + "건 " + cut(extra.toString());
    }

    private static String cut(String text) {
        return text == null ? "null" : text.length() <= 300 ? text : text.substring(0, 300) + "…";
    }

    private static String text(AcceptanceFile.Check check, String name) {
        Object value = check.body().get(name);
        if (value == null) {
            throw new IllegalStateException(check.id() + " 에 " + name + " 이(가) 없습니다.");
        }
        return String.valueOf(value);
    }

    static Object field(Object from, String name) {
        return from instanceof Map<?, ?> map ? map.get(name) : null;
    }

    static List<?> list(Object value) {
        return value instanceof List<?> items ? items : List.of();
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    static int number(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        // 질문 파일은 수를 글자로 읽는다 (정답을 적힌 글자 그대로 견주려는 것이다).
        if (value instanceof String text && text.matches("-?\\d{1,9}")) {
            return Integer.parseInt(text);
        }
        throw new IllegalStateException("수가 아닙니다: " + value);
    }
}
