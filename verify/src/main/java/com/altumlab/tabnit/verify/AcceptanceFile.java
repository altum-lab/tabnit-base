package com.altumlab.tabnit.verify;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * 합격 기준의 정답 파일 하나 (D4 3절 "합격 기준의 정답", D2 AD-461). Pack 의 {@code questions/acceptance/} 에 기능마다 하나씩 있다.
 *
 * <p>이 클래스는 형식만 본다. 값은 Pack 의 것이고 실행기의 코드에는 들어가지 않는다.
 *
 * @param fileName 파일의 이름
 * @param feature 기능의 번호 (예: 2-6)
 * @param title 기능의 이름
 * @param criterion 합격 기준의 글. 기준의 줄이 없으면 null
 * @param scenario 정답이 기대는 시나리오의 번호 (questions/ 의 질문 파일)
 * @param users 확인이 쓰는 사용자와 그 역할. 실행기가 시나리오를 넣기 전에 만든다
 * @param checks 확인. 적힌 차례
 * @param unwritten 쓰지 못한 부분. 까닭과 기다리는 질문의 번호
 */
record AcceptanceFile(String fileName, String feature, String title, String criterion, String scenario, List<User> users,
        List<Check> checks, List<Unwritten> unwritten) {

    /** 통과해야 하는 확인. */
    static final String PASS = "pass";

    /** 아직 통과하지 않는 확인. 통과하게 되면 이 표시를 떼어야 한다. */
    static final String NOT_YET = "not-yet";

    /**
     * 야간에서만 도는 확인 (D4 3절 "야간의 확인", D2 AD-520). 설치한 제품으로 따로 돌린 결과의 파일을 읽는다: 결과를 주지
     * 않은 실행에서는 미뤄지고 (실패가 아니다) 그 기능은 통과로 세지 않는다. 종류 {@link #NIGHTLY_KIND} 와 함께만 쓴다.
     */
    static final String NIGHTLY = "nightly";

    /** 야간의 결과 파일을 읽는 확인의 종류. */
    static final String NIGHTLY_KIND = "nightly-result";

    /**
     * 확인의 종류마다 반드시 있어야 하는 항목 (점으로 안쪽을 가리킨다). 없거나 비어 있으면 틀린 정답 파일이다: 빈 목록끼리
     * 같다고 통과하는 확인을 받지 않는다.
     */
    static final Map<String, List<String>> REQUIRED = Map.ofEntries(
            Map.entry("questions", List.of("ids")),
            Map.entry("edition-accepted", List.of("steps")),
            Map.entry("editions-registered", List.of("steps", "expect.editionNos")),
            Map.entry("seam", List.of("seam", "input", "expect")),
            Map.entry("mapping-test", List.of("inputSource", "effectiveDate", "file", "expect.outcome", "expect.itemCount",
                    "expect.added", "expect.changed", "expect.removed", "expect.skippedRows")),
            Map.entry("quarantine-remember", List.of("variant", "inputSource", "effectiveDate", "file", "decisions", "nextFile",
                    "nextEffectiveDate", "disableDecisionOfRow", "trialEffectiveDate", "expect.first", "expect.next", "expect.rules",
                    "expect.afterDisable")),
            Map.entry("pack-loaded", List.of("expect.packVersion")),
            Map.entry("load-history", List.of("edits", "expect.packVersion", "expect.previousVersion", "expect.changes")),
            Map.entry("load-rejected", List.of("edits", "expect.status")),
            Map.entry("load-rollback", List.of("ruleNo", "expect.packVersion", "expect.ruleLabel")),
            Map.entry("entity-search", List.of("entityType", "asOf", "expect.keys")),
            Map.entry("relation-path", List.of("from", "to", "asOf", "expect.found")),
            Map.entry("schema", List.of("path", "operationId", "query")),
            Map.entry("export-count", List.of("list", "export", "query", "expect.total")),
            Map.entry("impact-history", List.of("expect.total", "expect.changes")),
            Map.entry("notifications", List.of("user", "notificationKind", "expect.count")),
            Map.entry("notification-mail", List.of("user", "expect.mailStatusIsNot")),
            Map.entry("transitions", List.of("user", "change", "ruleNo", "target", "decisions", "expect.history")),
            Map.entry("simulation", List.of("variant", "expectFrom", "ruleNo")),
            Map.entry("role-table", List.of("usersByRole", "rows")),
            Map.entry("audit-complete", List.of("user", "requests")),
            // 문서 통합 (30 기능 밖의 여섯째 묶음)의 확인. 그 실행기 (DocumentAcceptanceMain)만 돌린다: 30 기능의 실행기가
            // 읽는 폴더 (questions/acceptance/)에는 두지 않는다 (D4 3절 "여섯째 묶음의 합격 기준", D2 AD-599).
            Map.entry("document-get", List.of("path", "expect")),
            Map.entry("document-download", List.of("documentId", "revisionNo", "file")),
            Map.entry("document-original-removed", List.of("documentId", "revisionNo", "file", "expectStatus")),
            Map.entry("document-upload", List.of("upload", "file", "expectStatus")),
            // expectModelCalls 가 있어야 한다. 빈 목록 (호출이 없다)이 정답일 수 있어 여기서는 보지 않고 실행기가 본다.
            Map.entry("document-model-calls", List.of()),
            // MCP 의 도구의 답 (구조가 있는 내용)이 같은 물음의 API 의 답과 같은가 (기능 6-7).
            Map.entry("document-mcp-same", List.of("tool", "arguments", "path")),
            // 모델 자리의 연결 시험 (본문이 없는 주소다).
            Map.entry("document-model-test", List.of("expectStatus")),
            // 저장된 것을 바꾸는 확인의 뒤에, 적힌 차례에서 다시 읽는다 (document-get 은 바꾸는 확인보다 먼저 돈다).
            Map.entry("document-get-after", List.of("path", "expect")),
            Map.entry("document-post", List.of("path", "json", "expectStatus")),
            // AI 기능 (30 기능 밖의 일곱째 묶음)의 확인. 그 실행기 (AssistAcceptanceMain)만 돌린다: 읽는 폴더는
            // questions/assist/ 다 (D4 3절 "일곱째 묶음의 합격 기준", 카드 N-05).
            // 물음의 글은 여기서 보지 않는다: 빈 물음을 거부하는지 묻는 확인이 있다.
            Map.entry("assist-ask", List.of("ask.screen")),
            Map.entry("assist-get", List.of("path")),
            // 본문 (json)은 없어도 된다: 본문이 없는 주소가 있다. 없으면 빈 묶음을 보낸다.
            Map.entry("assist-post", List.of("path", "expectStatus")),
            // 시나리오의 뒤에 판 하나를 더 올린다.
            Map.entry("assist-edition", List.of("edition.inputSource", "edition.file", "edition.effectiveDate", "expect")),
            // 문서 통합까지 켠 제품에 문서의 개정 하나를 올린다 (카드 N-12). 올릴 것 (upload)의 항목은 실행기가 본다.
            Map.entry("assist-upload", List.of("expectStatus")),
            Map.entry("assist-compare", List.of("compare")),
            // expectModel.calls 가 있어야 한다. 0 (호출이 없다)이 정답일 수 있어 실행기가 본다.
            Map.entry("assist-model-calls", List.of("expectModel")),
            Map.entry(NIGHTLY_KIND, List.of("result", "expect.result")));

    /** @param roles 가진 역할의 이름 (common 의 Role). 하나 이상이고 이름의 글자 코드 순으로 둔다 */
    record User(String loginId, List<String> roles) {
    }

    /**
     * 확인 하나.
     *
     * @param id 확인의 번호. 기능의 번호로 시작한다
     * @param status {@link #PASS}, {@link #NOT_YET} 또는 {@link #NIGHTLY}
     * @param reason 아직 통과하지 않는 까닭. 통과해야 하는 확인은 null
     * @param sources 정답의 출처: 어느 입력 파일의 어느 행에서 어떻게 나왔는가
     * @param body 종류마다의 내용 (입력과 정답)
     */
    record Check(String id, String title, String kind, String status, String reason, List<String> sources,
            Map<String, Object> body) {

        /** 대표가 입력과 정답을 확정한 날 (D4 4절). 확정하지 않은 초안이면 null */
        String confirmed() {
            return this.body.get("confirmed") == null ? null : String.valueOf(this.body.get("confirmed"));
        }
    }

    /** @param questions 기다리는 질문의 번호 (범위 대조 문서 5절). 번호가 없는 것은 비어 있다 */
    record Unwritten(String part, String reason, List<Object> questions) {
    }

    static AcceptanceFile read(Path path) {
        String name = path.getFileName().toString();
        Object loaded;
        try {
            loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(path, StandardCharsets.UTF_8));
        }
        catch (IOException | RuntimeException e) {
            throw new QuestionFileException(name + ": 읽지 못했습니다: " + e.getMessage());
        }
        if (!(loaded instanceof Map<?, ?> top)) {
            throw new QuestionFileException(name + ": 맨 위가 이름과 값의 묶음이 아닙니다.");
        }
        String feature = text(top.get("feature"), name, "feature");
        if (!name.equals(feature + ".yaml")) {
            throw new QuestionFileException(name + ": 파일의 이름이 기능의 번호 (" + feature + ".yaml)가 아닙니다.");
        }
        List<User> users = new ArrayList<>();
        for (Object item : list(top.get("users"))) {
            Map<?, ?> user = map(item, name, "users 의 항목");
            List<String> roles = list(user.get("roles")).stream().map(String::valueOf).sorted().toList();
            if (roles.isEmpty()) {
                throw new QuestionFileException(name + ": users 의 " + user.get("loginId") + " 에 역할 (roles)이 없습니다.");
            }
            users.add(new User(text(user.get("loginId"), name, "users 의 loginId"), roles));
        }
        List<Check> checks = new ArrayList<>();
        for (Object item : list(top.get("checks"))) {
            Map<String, Object> body = map(item, name, "checks 의 항목");
            String id = text(body.get("id"), name, "checks 의 id");
            if (!id.startsWith(feature + "-")) {
                throw new QuestionFileException(name + ": 확인의 번호 " + id + " 이(가) 기능의 번호 " + feature + " 로 시작하지 않습니다.");
            }
            String status = text(body.get("status"), name, id + " 의 status");
            if (!status.equals(PASS) && !status.equals(NOT_YET) && !status.equals(NIGHTLY)) {
                throw new QuestionFileException(name + ": " + id + " 의 status 는 " + PASS + " 나 " + NOT_YET + " 나 " + NIGHTLY
                        + " 여야 합니다: " + status);
            }
            String reason = body.get("reason") == null ? null : String.valueOf(body.get("reason"));
            if (status.equals(NOT_YET) && (reason == null || reason.isBlank())) {
                throw new QuestionFileException(name + ": " + id + " 은(는) 아직 통과하지 않는 까닭(reason)을 적어야 합니다.");
            }
            if (status.equals(NIGHTLY) && (reason == null || reason.isBlank())) {
                throw new QuestionFileException(name + ": " + id + " 은(는) 야간에서만 도는 까닭(reason)을 적어야 합니다.");
            }
            List<String> sources = list(body.get("sources")).stream().map(String::valueOf).toList();
            if (sources.isEmpty()) {
                throw new QuestionFileException(name + ": " + id + " 에 정답의 출처(sources)가 없습니다. 어느 파일의 어느 행에서 나왔는지 적습니다.");
            }
            if (body.get("confirmed") != null && !String.valueOf(body.get("confirmed")).matches("\\d{4}-\\d{2}-\\d{2}")) {
                throw new QuestionFileException(name + ": " + id + " 의 confirmed 는 확정한 날 (2026-03-01 의 꼴)이어야 합니다: " + body.get("confirmed"));
            }
            String kind = text(body.get("kind"), name, id + " 의 kind");
            if (!REQUIRED.containsKey(kind)) {
                throw new QuestionFileException(name + ": " + id + " 의 종류를 모릅니다: " + kind);
            }
            if (kind.equals(NIGHTLY_KIND) != status.equals(NIGHTLY)) {
                throw new QuestionFileException(name + ": " + id + " 의 status " + NIGHTLY + " 와 kind " + NIGHTLY_KIND
                        + " 는 함께만 씁니다 (status " + status + ", kind " + kind + ").");
            }
            for (String needed : REQUIRED.get(kind)) {
                Object at = body;
                for (String part : needed.split("\\.")) {
                    at = at instanceof Map<?, ?> inner ? inner.get(part) : null;
                }
                boolean empty = at == null || (at instanceof List<?> items && items.isEmpty())
                        || (at instanceof Map<?, ?> inner && inner.isEmpty()) || (at instanceof String text && text.isBlank());
                // 빈 목록이 정답인 항목이 하나 있다: 건너뛴 행이 없는 것.
                if (empty && !(at instanceof List<?> && needed.equals("expect.skippedRows"))) {
                    throw new QuestionFileException(name + ": " + id + " (" + kind + ")에 " + needed + " 이(가) 없거나 비어 있습니다.");
                }
            }
            checks.add(new Check(id, text(body.get("title"), name, id + " 의 title"), kind, status, reason, sources, body));
        }
        List<Unwritten> unwritten = new ArrayList<>();
        for (Object item : list(top.get("unwritten"))) {
            Map<?, ?> entry = map(item, name, "unwritten 의 항목");
            unwritten.add(new Unwritten(text(entry.get("part"), name, "unwritten 의 part"),
                    text(entry.get("reason"), name, "unwritten 의 reason"), List.copyOf(list(entry.get("questions")))));
        }
        String criterion = top.get("criterion") == null ? null : String.valueOf(top.get("criterion"));
        if (criterion == null && !checks.isEmpty()) {
            throw new QuestionFileException(name + ": 합격 기준의 글(criterion)이 없는데 확인이 있습니다.");
        }
        return new AcceptanceFile(name, feature, text(top.get("title"), name, "title"), criterion,
                text(top.get("scenario"), name, "scenario"), List.copyOf(users), List.copyOf(checks), List.copyOf(unwritten));
    }

    private static String text(Object value, String name, String what) {
        if (value == null || String.valueOf(value).isBlank()) {
            throw new QuestionFileException(name + ": " + what + " 이(가) 없습니다.");
        }
        return String.valueOf(value);
    }

    private static List<?> list(Object value) {
        return value instanceof List<?> items ? items : List.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value, String name, String what) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new QuestionFileException(name + ": " + what + " 이(가) 이름과 값의 묶음이 아닙니다.");
        }
        return (Map<String, Object>) map;
    }
}
