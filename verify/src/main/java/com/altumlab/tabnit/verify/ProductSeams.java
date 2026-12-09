package com.altumlab.tabnit.verify;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 제품에 아직 길이 없는 일을 부르는 자리 (D2 AD-461 의 (2)). 합격 기준의 확인은 입력과 정답을 갖고 있고, 제품을 부르는 곳은
 * 여기 한 군데다. 길이 생긴 일은 그 길로 부르고, 나머지는 "제품에 이 길이 없다"로 끝난다.
 *
 * <p>그 기능을 만드는 카드가 여기에 그 길을 채운다: API 의 이름과 모양은 그 카드가 D7 에 정한다. 이 클래스는 정하지 않는다.
 */
final class ProductSeams {

    /** 제품에 그 일을 시킬 길이 없다. */
    static final class NoProductPath extends RuntimeException {

        private static final long serialVersionUID = 1L;

        NoProductPath(String seam) {
            super("제품에 이 길이 없습니다: " + seam);
        }
    }

    private ProductSeams() {
    }

    /**
     * @param seam 일의 이름 (정답 파일의 seam)
     * @param input 그 일의 입력 (정답 파일의 input)
     * @param context 띄운 제품과 그 Pack 의 사본. 길이 없는 일은 쓰지 않는다
     * @return 제품의 답. 정답 파일의 expect 와 같은 모양이어야 한다
     */
    static Map<String, Object> call(String seam, Map<String, Object> input, AcceptanceChecks.Context context)
            throws IOException {
        if ("load-signed-pack".equals(seam)) {
            return loadSignedPack(input, context);
        }
        if ("read-only-token-write".equals(seam) && context != null && context.admin() != null) {
            return readOnlyTokenWrite(input, context.admin());
        }
        if ("register-entity".equals(seam) && context != null && context.admin() != null) {
            return registerEntity(input, context);
        }
        if ("contract-compatibility".equals(seam) && context != null && context.admin() != null) {
            return contractCompatibility(input, context.admin());
        }
        if ("contract-impact".equals(seam) && context != null && context.admin() != null) {
            return contractImpact(input, context);
        }
        if ("masked-attribute-read".equals(seam) && context != null && context.admin() != null) {
            return maskedAttributeRead(input, context);
        }
        if ("ingest-feed".equals(seam) && context != null && context.admin() != null) {
            return ingestFeed(input, context);
        }
        if ("incremental-ingest".equals(seam) && context != null && context.admin() != null) {
            return incrementalIngest(input, context);
        }
        if ("register-source".equals(seam) && "database".equals(input.get("kind")) && context != null && context.admin() != null) {
            return registerDatabaseSource(input, context.admin(), context.packId(), context.packDir(), null);
        }
        if ("register-source".equals(seam) && "rest-api".equals(input.get("kind")) && context != null && context.admin() != null) {
            return registerRestSource(input, context.admin(), context.packId(), context.packDir(), null);
        }
        if ("original-hash".equals(seam) && context != null && context.steps() != null) {
            return originalHash(input, context);
        }
        if ("source-original-hash".equals(seam) && context != null && context.admin() != null) {
            return sourceOriginalHash(input, context);
        }
        throw new NoProductPath(seam);
    }

    /**
     * 파일로 올린 판의 원본의 해시를 읽는다 (카드 C-30, D2 AD-504). 그 단계에서 올린 판의 답에 제품이 실어 준 값이다.
     *
     * @param input step (시나리오의 단계)
     * @return sha256: 제품이 답한 그 판의 원본의 해시
     */
    private static Map<String, Object> originalHash(Map<String, Object> input, AcceptanceChecks.Context context) {
        Product.Reply reply = context.steps().get(AcceptanceChecks.number(input.get("step")));
        if (reply == null || reply.status() != 200) {
            throw new IllegalStateException("그 단계의 판을 올린 답이 없습니다: " + input.get("step"));
        }
        return Map.of("sha256", String.valueOf(AcceptanceChecks.field(reply.body(), "contentHash")));
    }

    /**
     * 소스에서 읽어 넣은 판의 원본의 해시를 읽는다 (카드 C-30, D2 AD-504).
     *
     * <p>모의 데이터베이스나 모의 REST API 를 소스로 등록하고 읽어 와 판으로 넣은 뒤, 그 답의 해시를 돌려준다. 이 실행의
     * Pack 의 판을 바꾸지 않도록 Pack 의 사본에 넣는다. REST API 의 소스는 JSON 을 받는 매핑이어야 하므로 그 사본에서
     * 입력 자료의 매핑의 형식을 JSON 으로 바꾼다.
     *
     * @param input register-source 의 것과 같다 (kind, rowsFrom, inputSource, orderColumns)
     * @return sha256: 제품이 답한 그 판의 원본의 해시
     */
    private static Map<String, Object> sourceOriginalHash(Map<String, Object> input, AcceptanceChecks.Context context) throws IOException {
        String inputSource = String.valueOf(input.get("inputSource"));
        boolean rest = "rest-api".equals(input.get("kind"));
        if (!rest && !"database".equals(input.get("kind"))) {
            throw new IllegalStateException("source-original-hash 가 모르는 kind 입니다: " + input.get("kind"));
        }
        // 사본에서 그 입력 자료의 매핑이 JSON 을 받게 고친다. 고친 곳이 없으면 (형식을 다른 꼴로 적은 Pack 이다) 읽어 오기가
        // 형식이 맞지 않는다고 거부할 것이므로, 무엇 때문인지 여기서 바로 알린다.
        boolean[] changed = { false };
        PackCopy copy = packCopy(context, rest ? "-hash-rest" : "-hash-db", inputSource, text -> {
            String from = "tabnit:fileFormat tabnit:Csv ;";
            if (!rest || !text.contains("tabnit:inputSourceId \"" + inputSource + "\"") || !text.contains(from)) {
                return text;
            }
            changed[0] = true;
            return text.replace(from, "tabnit:fileFormat tabnit:Json ;");
        });
        if (rest && !changed[0]) {
            throw new IllegalStateException("입력 자료 " + inputSource + " 의 매핑의 형식을 JSON 으로 바꾸지 못했습니다:"
                    + " 매핑 파일에 'tabnit:fileFormat tabnit:Csv ;' 가 없습니다.");
        }
        // 사본에는 판이 없다: 어느 날짜든 첫 판이다.
        String collectOn = "2026-01-01";
        return rest ? registerRestSource(input, context.admin(), copy.packId(), context.packDir(), collectOn)
                : registerDatabaseSource(input, context.admin(), copy.packId(), context.packDir(), collectOn);
    }

    /** 등록한 소스에서 읽어 와 판으로 넣고 그 답의 원본의 해시를 돌려준다. */
    private static Map<String, Object> collectedHash(HttpProduct admin, String sourceId, String effectiveDate) {
        Product.Reply collected = admin.postJson("/api/v1/source-collections",
                "{\"sourceId\":" + HttpProduct.quoted(sourceId) + ",\"effectiveDate\":" + HttpProduct.quoted(effectiveDate) + "}");
        // 판이 생겼거나 (ACCEPTED), 같은 저장소에서 다시 돌아 내용이 앞 판과 같다 (UNCHANGED: 답의 해시는 그 앞 판의 것이고
        // 내용이 같으므로 값도 같다). 둘 다 그 원본의 해시다.
        Object outcome = collected.status() == 200 ? AcceptanceChecks.field(collected.body(), "outcome") : null;
        if (!"ACCEPTED".equals(outcome) && !"UNCHANGED".equals(outcome)) {
            throw new IllegalStateException("소스에서 읽어 와 판으로 넣지 못했습니다: HTTP " + collected.status() + " " + collected.body());
        }
        return Map.of("sha256", String.valueOf(AcceptanceChecks.field(collected.body(), "contentHash")));
    }

    /**
     * 서명이 붙은 변동 피드를 넣는다 (카드 C-21, D7 5절 "변동 피드").
     *
     * <p>피드에 담는 것은 두 입력 파일 사이에 바뀐 항목이다: 뒤의 파일에서 더해지거나 달라진 행과, 앞의 파일에만 있는 행
     * (지운다고 적는다). 그 수를 세려면 앞의 파일만 들어 있는 상태에 넣어야 한다. 이 실행의 Pack 에는 시나리오의 판이 모두
     * 들어 있으므로, Pack 의 사본을 다른 식별자로 하나 더 적재해 거기에 앞의 파일을 첫 판으로 올리고 피드를 넣는다: 이 실행의
     * Pack 의 판을 바꾸지 않는다. 피드의 목록에는 이 실행의 열쇠로 서명한다 (제품은 그 공개 열쇠를 설치 설정으로 받았다).
     *
     * @param input inputSource (입력 자료), before 와 after (Pack 폴더 안의 CSV 파일), signature (VALID: 서명이 맞다,
     *        TAMPERED: 서명한 뒤에 내용을 한 글자 고쳤다)
     * @return accepted: 받아들였는가. eventCount: 피드를 넣은 뒤 그 사본의 변동 이벤트의 수
     */
    private static Map<String, Object> ingestFeed(Map<String, Object> input, AcceptanceChecks.Context context) throws IOException {
        String how = String.valueOf(input.get("signature"));
        if (!how.equals("VALID") && !how.equals("TAMPERED")) {
            throw new IllegalStateException("ingest-feed 가 모르는 signature 입니다: " + how);
        }
        if (context.signer() == null) {
            throw new IllegalStateException("이 실행에는 서명할 열쇠가 없습니다.");
        }
        String inputSource = String.valueOf(input.get("inputSource"));
        HttpProduct admin = context.admin();
        PackCopy made = packCopy(context, "-feed-" + how.toLowerCase(java.util.Locale.ROOT), inputSource);
        String feedPackId = made.packId();
        List<String> keyColumns = made.keyColumns();
        Map<String, Object> beforeInput = new LinkedHashMap<>();
        beforeInput.put("rowsFrom", input.get("before"));
        Map<String, Object> afterInput = new LinkedHashMap<>();
        afterInput.put("rowsFrom", input.get("after"));
        List<List<String>> before = rows(beforeInput, context.packDir());
        List<List<String>> after = rows(afterInput, context.packDir());
        List<String> columns = after.get(0);
        if (!before.get(0).equals(columns) || !columns.containsAll(keyColumns)) {
            throw new IllegalStateException("두 입력 파일의 열이 다르거나 키의 열이 없습니다: " + before.get(0) + " / " + columns);
        }
        // 앞의 파일을 첫 판으로 올린다.
        java.time.LocalDate first = java.time.LocalDate.parse("2026-01-01");
        Path beforeFile = context.packDir().resolve(String.valueOf(input.get("before"))).normalize();
        Product.Reply base = admin.submitEdition(feedPackId, inputSource, first, beforeFile.getFileName().toString(),
                Files.readAllBytes(beforeFile));
        if (base.status() != 200) {
            throw new IllegalStateException("피드의 바탕이 될 판을 올리지 못했습니다: HTTP " + base.status() + " " + base.body());
        }
        // 피드: 더해지거나 달라진 행은 그대로, 앞의 파일에만 있는 행은 키만 적고 지운다고 적는다. 뒤의 파일의 차례, 그 다음에
        // 앞의 파일의 차례다.
        Map<String, List<String>> beforeByKey = new LinkedHashMap<>();
        for (List<String> row : before.subList(1, before.size())) {
            beforeByKey.put(keyOf(row, columns, keyColumns), row);
        }
        StringBuilder feed = new StringBuilder(csvLine(columns, "tabnit_change"));
        java.util.Set<String> kept = new java.util.TreeSet<>();
        for (List<String> row : after.subList(1, after.size())) {
            String key = keyOf(row, columns, keyColumns);
            kept.add(key);
            if (!row.equals(beforeByKey.get(key))) {
                feed.append(csvLine(row, ""));
            }
        }
        for (Map.Entry<String, List<String>> gone : beforeByKey.entrySet()) {
            if (!kept.contains(gone.getKey())) {
                List<String> onlyKey = new ArrayList<>();
                for (int i = 0; i < columns.size(); i++) {
                    onlyKey.add(keyColumns.contains(columns.get(i)) ? gone.getValue().get(i) : "");
                }
                feed.append(csvLine(onlyKey, "REMOVE"));
            }
        }
        byte[] content = feed.toString().getBytes(StandardCharsets.UTF_8);
        java.time.LocalDate day = first.plusDays(1);
        String manifest;
        try {
            manifest = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(content)) + "  "
                    + feedPackId + "/" + inputSource + "/" + day;
        }
        catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 을 쓸 수 없습니다.", e);
        }
        String signature = context.signer().signature(manifest.getBytes(StandardCharsets.UTF_8));
        if (how.equals("TAMPERED")) {
            // 서명한 뒤에 내용의 마지막 글자 하나를 고친다 (줄바꿈의 앞). 서명과 목록은 그대로다.
            content[content.length - 2] = (byte) (content[content.length - 2] == 'X' ? 'Y' : 'X');
        }
        Product.Reply reply = admin.submitChangeFeed(feedPackId, inputSource, day, "feed.csv", content, manifest, signature);
        boolean accepted = reply.status() == 200 && "ACCEPTED".equals(AcceptanceChecks.field(reply.body(), "outcome"));
        if (!accepted && !(how.equals("TAMPERED") && reply.status() == 422 && reply.body() instanceof Map<?, ?> body
                && "FEED_CONTENT_MISMATCH".equals(body.get("reasonCode")))) {
            // 이 확인이 보려는 것은 "내용이 바뀐 피드를 서명으로 알아보고 거부한다"다. 다른 까닭의 거부 (열쇠가 없다, 넣을 곳이
            // 다르다)나 오류, 서명이 맞는 피드의 거부는 견주지 않고 멈춘다.
            throw new IllegalStateException("피드가 기대한 까닭이 아닌 것으로 받아들여지지 않았습니다: HTTP " + reply.status() + " "
                    + reply.body());
        }
        // 변동 이벤트의 수는 저장된 것을 센다 (그 사본에는 이 피드의 것만 있다: 첫 판은 변동을 만들지 않는다).
        Product.Reply events = admin.get("/api/v1/change-events?packId=" + HttpProduct.encoded(feedPackId));
        if (events.status() != 200) {
            throw new IllegalStateException("변동 이벤트의 목록을 읽지 못했습니다: HTTP " + events.status() + " " + events.body());
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("accepted", accepted);
        answer.put("eventCount", AcceptanceChecks.number(AcceptanceChecks.field(events.body(), "total")));
        return answer;
    }

    /** 항목의 키: 키의 열의 값을 열의 차례대로 이은 것. 견주는 데만 쓴다. */
    private static String keyOf(List<String> row, List<String> columns, List<String> keyColumns) {
        StringBuilder key = new StringBuilder();
        for (String column : keyColumns) {
            int index = columns.indexOf(column);
            key.append(index < row.size() ? row.get(index) : "").append('\u0001');
        }
        return key.toString();
    }

    /** CSV 의 한 줄. 쉼표, 큰따옴표, 줄바꿈이 든 칸은 큰따옴표로 감싼다. 끝에 칸 하나를 더한다. */
    private static String csvLine(List<String> cells, String last) {
        List<String> all = new ArrayList<>(cells);
        all.add(last);
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < all.size(); i++) {
            String cell = all.get(i);
            boolean quote = cell.indexOf(',') >= 0 || cell.indexOf('"') >= 0 || cell.indexOf('\n') >= 0;
            line.append(i == 0 ? "" : ",").append(quote ? '"' + cell.replace("\"", "\"\"") + '"' : cell);
        }
        return line.append('\n').toString();
    }

    /**
     * 개체 하나를 등록한다 (카드 C-20, D7 4절 "개체 등록"). 입력의 유형, 키, 값을 그 Pack 에 그대로 보낸다. 적용일은
     * 주지 않는다 (제품이 오늘로 정한다).
     *
     * <p>400 이 제약 때문인지를 가린다: 다른 까닭의 400 (모르는 속성, 틀린 값)이면 견주지 않고 멈춘다. 이 확인이 보려는
     * 것은 "제약을 어겨서 거부한다"이지 "어떤 까닭으로든 거부한다"가 아니다.
     *
     * @return 그 요청의 HTTP 상태 (status)
     */
    private static Map<String, Object> registerEntity(Map<String, Object> input, AcceptanceChecks.Context context) {
        StringBuilder values = new StringBuilder();
        if (input.get("values") instanceof Map<?, ?> given) {
            // 정답 파일에 적힌 차례 그대로 보낸다.
            for (Map.Entry<?, ?> value : given.entrySet()) {
                values.append(values.isEmpty() ? "" : ",")
                    .append(HttpProduct.quoted(String.valueOf(value.getKey())))
                    .append(':')
                    .append(HttpProduct.quoted(String.valueOf(value.getValue())));
            }
        }
        Product.Reply reply = context.admin()
            .postJson("/api/v1/entities",
                    "{\"packId\":" + HttpProduct.quoted(context.packId()) + ",\"entityType\":"
                            + HttpProduct.quoted(String.valueOf(input.get("entityType"))) + ",\"key\":"
                            + HttpProduct.quoted(String.valueOf(input.get("key"))) + ",\"values\":{" + values + "}}");
        if (reply.status() == 400 && !(reply.body() instanceof Map<?, ?> body && "CONSTRAINT_VIOLATION".equals(body.get("code")))) {
            throw new IllegalStateException("등록이 제약이 아닌 까닭으로 거부됐습니다: HTTP 400 " + reply.body());
        }
        return Map.of("status", reply.status());
    }

    /** 지어낸 밖의 규격: 주소 하나가 열을 필드로 가진 객체의 목록을 답한다. */
    private static byte[] externalSpec(String operationId, List<?> columns) {
        StringBuilder spec = new StringBuilder("openapi: 3.0.3\ninfo: { title: 합격 기준의 시험의 규격, version: '1' }\npaths:\n  /rows:\n"
                + "    get:\n      operationId: " + operationId + "\n      responses:\n        '200':\n          description: 됨\n"
                + "          content:\n            application/json:\n              schema:\n                type: array\n"
                + "                items:\n                  type: object\n                  properties:\n");
        for (Object column : columns) {
            spec.append("                    ").append(HttpProduct.quoted(String.valueOf(column))).append(": { type: string }\n");
        }
        return spec.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static Map<?, ?> compared(HttpProduct admin, byte[] after, byte[] before) {
        Product.Reply reply = admin.compareApiContract(after, before);
        if (reply.status() != 200 || !(reply.body() instanceof Map<?, ?> body)) {
            throw new IllegalStateException("규격을 견주지 못했습니다: HTTP " + reply.status() + " " + reply.body());
        }
        return body;
    }

    /**
     * 규격의 두 판을 만들어 견주게 한다 (합격 기준 1-6, D7 9절 "데이터 계약", D2 AD-578). 두 판은 이 확인이 만든다:
     * 앞의 판은 필드 둘의 응답이고, 뒤의 판은 필드 하나를 더했거나 뺐다.
     *
     * @param input change: ADD_RESPONSE_FIELD 또는 REMOVE_RESPONSE_FIELD
     * @return verdict: 제품의 판정
     */
    private static Map<String, Object> contractCompatibility(Map<String, Object> input, HttpProduct admin) {
        String change = String.valueOf(input.get("change"));
        byte[] before = externalSpec("listRows", List.of("id", "name"));
        byte[] after = switch (change) {
            case "ADD_RESPONSE_FIELD" -> externalSpec("listRows", List.of("id", "name", "grade"));
            case "REMOVE_RESPONSE_FIELD" -> externalSpec("listRows", List.of("id"));
            default -> throw new IllegalStateException("모르는 변경입니다: " + change);
        };
        return Map.of("verdict", String.valueOf(compared(admin, after, before).get("verdict")));
    }

    /**
     * 필드를 뺀 규격의 영향 목록을 본다 (합격 기준 1-6 의 "제거는 경고와 영향 목록", D2 AD-578, AD-580).
     * 화면: 제품의 규격을 내려받아 필드 하나를 빼고 제품의 규격과 견준다. Pack: 지어낸 밖의 규격의 두 판 (뒤의 판이 이 Pack 의
     * 매핑이 읽는 열 하나를 뺐다)을 견준다.
     *
     * @param input productField (제품의 규격에서 뺄 필드의 이름), operationId 와 columns 와 removedColumn (밖의 규격)
     * @return verdict (화면 쪽의 판정), screens (영향을 받는 화면의 이름), packs (이 Pack 의 영향을 받는 매핑)
     */
    private static Map<String, Object> contractImpact(Map<String, Object> input, AcceptanceChecks.Context context) {
        HttpProduct admin = context.admin();
        Product.Reply file = admin.get("/api/v1/api-contract-file");
        if (file.status() != 200 || !(file.body() instanceof String product)) {
            throw new IllegalStateException("제품의 규격을 내려받지 못했습니다: HTTP " + file.status());
        }
        String marker = "        " + input.get("productField") + ":\n";
        if (product.indexOf(marker) < 0 || product.indexOf(marker) != product.lastIndexOf(marker)) {
            throw new IllegalStateException("제품의 규격에 필드 " + input.get("productField") + " 의 줄이 하나가 아닙니다. 정답의 입력을 고쳐야 합니다.");
        }
        Map<?, ?> screens = compared(admin, product.replace(marker, "        removedByAcceptance:\n").getBytes(StandardCharsets.UTF_8), null);
        List<String> labels = new ArrayList<>();
        if (screens.get("screens") instanceof List<?> listed) {
            for (Object one : listed) {
                if (one instanceof Map<?, ?> screen) {
                    labels.add(String.valueOf(screen.get("label")));
                }
            }
        }
        List<?> columns = (List<?>) input.get("columns");
        List<Object> kept = new ArrayList<>(columns);
        kept.remove(input.get("removedColumn"));
        Map<?, ?> packs = compared(admin, externalSpec(String.valueOf(input.get("operationId")), kept),
                externalSpec(String.valueOf(input.get("operationId")), columns));
        List<Map<String, Object>> impacted = new ArrayList<>();
        if (packs.get("packs") instanceof List<?> listed) {
            for (Object one : listed) {
                if (one instanceof Map<?, ?> pack && context.packId().equals(pack.get("packId"))) {
                    Map<String, Object> shown = new java.util.LinkedHashMap<>();
                    shown.put("inputSourceId", pack.get("inputSourceId"));
                    shown.put("column", pack.get("column"));
                    shown.put("declared", pack.get("declared"));
                    shown.put("attributes", pack.get("attributes"));
                    impacted.add(shown);
                }
            }
        }
        Map<String, Object> answer = new java.util.LinkedHashMap<>();
        answer.put("verdict", String.valueOf(screens.get("verdict")));
        answer.put("screens", labels);
        answer.put("packs", impacted);
        return answer;
    }

    /**
     * 가릴 속성의 값을 두 토큰으로 읽는다 (합격 기준 5-1 의 "가린 필드 미노출", D7 2절 "속성의 가림", D2 AD-577).
     * 개체 하나를 가릴 속성의 값과 함께 등록하고, 가린 값 보기를 주지 않은 토큰과 준 토큰으로 그 개체의 속성 값을 읽는다.
     * 역할은 모두 가린 값 보기를 가져, 권한 밖의 요청은 그 권한을 주지 않은 토큰의 것이다.
     *
     * @param input entityType, key, values (등록할 값), attribute (가릴 속성의 이름)
     * @return withoutPermission 과 withPermission: 그 속성의 masked 와 value
     */
    private static Map<String, Object> maskedAttributeRead(Map<String, Object> input, AcceptanceChecks.Context context) {
        HttpProduct admin = context.admin();
        int registered = ((Number) registerEntity(input, context).get("status")).intValue();
        if (registered != 200 && registered != 201) {
            throw new IllegalStateException("가릴 속성의 값을 가진 개체를 등록하지 못했습니다: HTTP " + registered);
        }
        String entityId = context.packId() + "|" + input.get("entityType") + "|" + input.get("key");
        String path = "/api/v1/attribute-values?entityId=" + HttpProduct.encoded(entityId);
        Map<String, Object> answer = new java.util.LinkedHashMap<>();
        answer.put("withoutPermission", readAs(admin, "acceptance-masked-plain-", "\"READ\"", path, String.valueOf(input.get("attribute"))));
        answer.put("withPermission",
                readAs(admin, "acceptance-masked-seeing-", "\"READ\",\"SENSITIVE_READ\"", path, String.valueOf(input.get("attribute"))));
        return answer;
    }

    /** 그 권한의 토큰을 만들어 속성 값을 읽고, 그 속성의 masked 와 value 를 준다. 쓴 토큰은 폐기한다. */
    private static Map<String, Object> readAs(HttpProduct admin, String namePrefix, String permissions, String path, String attribute) {
        String token = null;
        String name = null;
        for (int number = 1; number <= MAX_TOKEN_NAMES && token == null; number++) {
            name = namePrefix + number;
            Product.Reply issued = admin.postJson("/api/v1/api-tokens",
                    "{\"name\":" + HttpProduct.quoted(name) + ",\"permissions\":[" + permissions + "]}");
            if (issued.status() == 200 && issued.body() instanceof Map<?, ?> body && body.get("token") instanceof String value) {
                token = value;
            }
            else if (issued.status() != 409) {
                throw new IllegalStateException("토큰을 만들지 못했습니다: HTTP " + issued.status() + " " + issued.body());
            }
        }
        if (token == null) {
            throw new IllegalStateException("토큰을 만들지 못했습니다: 쓸 이름이 남지 않았습니다 (" + namePrefix + "1 ~ " + MAX_TOKEN_NAMES + ")");
        }
        try {
            Product.Reply reply = admin.withToken(token, "GET", path, null);
            if (reply.status() != 200 || !(reply.body() instanceof Map<?, ?> body) || !(body.get("values") instanceof List<?> values)) {
                throw new IllegalStateException("토큰으로 속성 값을 읽지 못했습니다: HTTP " + reply.status() + " " + reply.body());
            }
            for (Object one : values) {
                if (one instanceof Map<?, ?> value && attribute.equals(value.get("attributeName"))) {
                    Map<String, Object> found = new java.util.LinkedHashMap<>();
                    found.put("masked", value.get("masked"));
                    found.put("value", value.get("value"));
                    return found;
                }
            }
            throw new IllegalStateException("속성 " + attribute + " 의 값이 답에 없습니다: " + reply.body());
        }
        finally {
            revoke(admin, name);
        }
    }

    /**
     * 모의 REST API 를 소스로 등록한다 (카드 C-23, C-25, D7 "소스"). 입력 파일의 행을 표 모양의 JSON (행마다 객체 하나)으로
     * 답하는 작은 HTTP 서버를 띄우고, 제품에 그 주소를 소스로 등록한 뒤, 제품이 실제로 그 주소를 불러 답을 받는지 (연결
     * 테스트)까지 본다. 판으로 읽어 넣지는 않는다: 이 확인의 Pack 의 판을 바꾸지 않는다.
     *
     * @param input rowsFrom (Pack 폴더 안의 CSV 파일), inputSource (그 답이 들어갈 입력 자료)
     * @return registered: 등록되고 연결 테스트가 성공했는가
     */
    private static Map<String, Object> registerRestSource(Map<String, Object> input, HttpProduct admin, String packId, Path packDir,
            String collectOn) {
        List<List<String>> lines = rows(input, packDir);
        List<String> columns = lines.get(0);
        StringBuilder json = new StringBuilder("[");
        for (int r = 1; r < lines.size(); r++) {
            json.append(r == 1 ? "" : ",").append("\n  {");
            for (int c = 0; c < columns.size(); c++) {
                json.append(c == 0 ? "" : ", ").append(HttpProduct.quoted(columns.get(c))).append(": ")
                    .append(HttpProduct.quoted(c < lines.get(r).size() ? lines.get(r).get(c) : ""));
            }
            json.append('}');
        }
        byte[] answer = json.append("\n]\n").toString().getBytes(StandardCharsets.UTF_8);
        HttpServer server;
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        }
        catch (IOException e) {
            throw new IllegalStateException("모의 REST API 를 띄우지 못했습니다: " + e.getMessage(), e);
        }
        server.createContext("/rows", exchange -> {
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        try {
            Product.Reply registered = admin.postJson("/api/v1/sources",
                    "{\"packId\":" + HttpProduct.quoted(packId) + ",\"name\":\"acceptance-mock-rest-api\",\"kind\":\"REST_API\","
                            + "\"url\":\"http://127.0.0.1:" + server.getAddress().getPort() + "/rows\",\"inputSourceId\":"
                            + HttpProduct.quoted(String.valueOf(input.get("inputSource"))) + "}");
            if (registered.status() != 200 || !(registered.body() instanceof Map<?, ?> source) || !(source.get("id") instanceof String id)) {
                return Map.of("registered", false);
            }
            Product.Reply tested = admin.postJson("/api/v1/source-connection-tests", "{\"id\":" + HttpProduct.quoted(id) + "}");
            boolean reachable = tested.status() == 200 && tested.body() instanceof Map<?, ?> result && Boolean.TRUE.equals(result.get("ok"));
            if (collectOn != null && reachable) {
                return collectedHash(admin, id, collectOn);
            }
            return Map.of("registered", reachable);
        }
        finally {
            server.stop(0);
        }
    }

    /** 입력의 rowsFrom 이 가리키는 CSV 파일의 줄들. 첫 줄은 열의 이름이다. */
    private static List<List<String>> rows(Map<String, Object> input, Path packDir) {
        Path file = packDir.resolve(String.valueOf(input.get("rowsFrom"))).normalize();
        if (!file.startsWith(packDir) || !Files.isRegularFile(file)) {
            throw new IllegalStateException("모의 소스에 옮길 입력 파일이 Pack 폴더 안에 없습니다: " + input.get("rowsFrom"));
        }
        List<List<String>> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8).stream().filter(line -> !line.isBlank()).map(ProductSeams::cells).toList();
        }
        catch (IOException e) {
            throw new IllegalStateException("입력 파일을 읽지 못했습니다: " + input.get("rowsFrom"), e);
        }
        if (lines.isEmpty()) {
            throw new IllegalStateException("모의 소스에 옮길 입력 파일이 비어 있습니다: " + input.get("rowsFrom"));
        }
        return lines;
    }

    /**
     * @param packId 사본의 식별자
     * @param keyColumns 그 입력 자료의 항목의 키가 되는 열. 제품의 Pack 의 정의에서 읽은 것이다
     */
    private record PackCopy(String packId, List<String> keyColumns) {
    }

    /**
     * 이 실행의 Pack 의 사본을 다른 식별자로 하나 더 적재한다: 판을 넣어 보는 확인이 이 실행의 Pack 의 판을 바꾸지 않는다.
     * 폴더의 이름과 정의 파일 안의 식별자를 바꾼다. 서명 파일은 옮기지 않는다.
     */
    private static PackCopy packCopy(AcceptanceChecks.Context context, String suffix, String inputSource) throws IOException {
        return packCopy(context, suffix, inputSource, text -> text);
    }

    /** @param change 사본의 정의 파일 (.ttl)마다 한 번 더 고치는 것. 고칠 것이 없으면 받은 글자를 그대로 돌려준다 */
    private static PackCopy packCopy(AcceptanceChecks.Context context, String suffix, String inputSource,
            java.util.function.UnaryOperator<String> change) throws IOException {
        HttpProduct admin = context.admin();
        String copyId = context.packId() + suffix;
        Path copy = context.packDir().resolveSibling(copyId);
        try (java.util.stream.Stream<Path> files = Files.walk(context.packDir())) {
            for (Path source : files.sorted().toList()) {
                Path target = copy.resolve(context.packDir().relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                }
                else if (source.getFileName().toString().startsWith("MANIFEST.")) {
                    continue;
                }
                else if (source.toString().endsWith(".ttl")) {
                    // 식별자가 적힌 두 자리만 바꾼다: 주소의 앞머리와 Pack 의 식별자의 값. 다른 낱말의 일부는 바꾸지 않는다.
                    Files.writeString(target, change.apply(Files.readString(source, StandardCharsets.UTF_8)
                        .replace("urn:tabnit:pack:" + context.packId() + ":", "urn:tabnit:pack:" + copyId + ":")
                        .replace("tabnit:packId \"" + context.packId() + "\"", "tabnit:packId \"" + copyId + "\"")),
                            StandardCharsets.UTF_8);
                }
                else {
                    Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        Product.Reply loaded = admin.loadPack(copyId);
        if (loaded.status() != 200) {
            throw new IllegalStateException("Pack 의 사본 " + copyId + " 을 적재하지 못했습니다: HTTP " + loaded.status() + " " + loaded.body());
        }
        // 항목의 키가 되는 열은 제품의 Pack 의 정의에서 읽는다.
        Product.Reply definition = admin.get("/api/v1/pack-definition?packId=" + HttpProduct.encoded(copyId));
        List<String> keyColumns = new ArrayList<>();
        for (Object source : AcceptanceChecks.list(AcceptanceChecks.field(definition.body(), "inputSources"))) {
            if (inputSource.equals(AcceptanceChecks.field(source, "inputSourceId"))) {
                AcceptanceChecks.list(AcceptanceChecks.field(source, "itemKeyColumns")).forEach(column -> keyColumns.add(String.valueOf(column)));
            }
        }
        if (definition.status() != 200 || keyColumns.isEmpty()) {
            throw new IllegalStateException("입력 자료 " + inputSource + " 의 항목의 키를 읽지 못했습니다: HTTP " + definition.status());
        }
        return new PackCopy(copyId, keyColumns);
    }

    /** 예약한 수집이 돌기를 기다리는 한도. 예약을 보는 주기 (이 실행은 짧게 둔다)보다 넉넉하다. */
    private static final long SCHEDULE_WAIT_MILLIS = 60_000;

    /**
     * 원천을 고친 뒤 예약한 수집이 돌아 바뀐 것만 들어오는지 본다 (카드 C-26, D7 "수집의 예약과 증분", D2 AD-499).
     *
     * <p>앞 파일의 행을 옮긴 표를 가진 PostgreSQL 을 띄워 소스로 등록하고, 그 표를 읽어 첫 판으로 넣는다 (Pack 의 사본에).
     * 표를 뒤 파일의 행으로 바꾼 (원천을 고친) 뒤에 그 소스에 예약을 적고, **제품의 예약이 스스로 그 수집을 돌릴 때까지
     * 기다린다**: 이 길이 수집을 직접 돌리지 않는다. 예약이 돌린 수집이 변경 묶음으로 받아들여졌을 때만 그 증분 건수를 답한다.
     *
     * @param input inputSource (입력 자료), before (앞 파일), after (뒤 파일)
     * @return incrementCount: 예약이 돌린 수집의 증분 건수
     */
    private static Map<String, Object> incrementalIngest(Map<String, Object> input, AcceptanceChecks.Context context) throws IOException {
        String inputSource = String.valueOf(input.get("inputSource"));
        HttpProduct admin = context.admin();
        PackCopy made = packCopy(context, "-increment", inputSource);
        List<List<String>> before = tableLines(context.packDir(), input.get("before"));
        List<List<String>> after = tableLines(context.packDir(), input.get("after"));
        try (PostgreSQLContainer database = new PostgreSQLContainer(com.altumlab.tabnit.common.testing.TestDatabaseImage.get())) {
            database.start();
            fillTable(database, before);
            System.setProperty("TABNIT_SOURCE_SECRET_" + MOCK_SECRET, database.getPassword());
            System.setProperty("TABNIT_SOURCE_SECRET_" + MOCK_SECRET + "_TARGET",
                    "postgresql://" + database.getHost() + ":" + database.getMappedPort(5432));
            String sourceId = null;
            // 예약을 적고 지울 때 보내는 소스의 버전 (D2 AD-503). 제품이 준 답에서 읽는다.
            int version = 0;
            try {
                StringBuilder order = new StringBuilder();
                for (String column : made.keyColumns()) {
                    order.append(order.isEmpty() ? "" : ",").append(HttpProduct.quoted(column));
                }
                String definition = "\"packId\":" + HttpProduct.quoted(made.packId()) + ",\"name\":\"acceptance-increment\",\"kind\":\"DATABASE\","
                        + "\"databaseKind\":\"POSTGRESQL\",\"host\":" + HttpProduct.quoted(database.getHost()) + ",\"port\":"
                        + database.getMappedPort(5432) + ",\"database\":" + HttpProduct.quoted(database.getDatabaseName())
                        + ",\"table\":\"acceptance_rows\",\"username\":" + HttpProduct.quoted(database.getUsername())
                        + ",\"secretName\":\"" + MOCK_SECRET + "\",\"inputSourceId\":" + HttpProduct.quoted(inputSource)
                        + ",\"orderColumns\":[" + order + "]";
                Product.Reply registered = admin.postJson("/api/v1/sources", "{" + definition + "}");
                if (registered.status() != 200 || !(AcceptanceChecks.field(registered.body(), "id") instanceof String id)) {
                    throw new IllegalStateException("모의 데이터베이스를 소스로 등록하지 못했습니다: HTTP " + registered.status() + " " + registered.body());
                }
                sourceId = id;
                version = AcceptanceChecks.number(AcceptanceChecks.field(registered.body(), "version"));
                // 첫 판: 표 전체. 적용일은 이 실행의 시계의 날보다 앞이다 (변경 묶음이 같은 날의 것을 고치지 않게).
                Product.Reply base = admin.postJson("/api/v1/source-collections",
                        "{\"sourceId\":" + HttpProduct.quoted(sourceId) + ",\"effectiveDate\":\"2026-01-01\"}");
                if (base.status() != 200 || !"ACCEPTED".equals(AcceptanceChecks.field(base.body(), "outcome"))) {
                    throw new IllegalStateException("첫 판을 읽어 넣지 못했습니다: HTTP " + base.status() + " " + base.body());
                }
                // 원천을 고친다.
                fillTable(database, after);
                // 예약을 적는다. 그 뒤로는 제품이 스스로 돈다.
                Product.Reply scheduled = admin.postJson("/api/v1/source-schedules",
                        "{\"sourceId\":" + HttpProduct.quoted(sourceId) + ",\"version\":" + version + ",\"scheduleMinutes\":1}");
                if (scheduled.status() != 200) {
                    throw new IllegalStateException("소스에 예약을 적지 못했습니다: HTTP " + scheduled.status() + " " + scheduled.body());
                }
                version = AcceptanceChecks.number(AcceptanceChecks.field(scheduled.body(), "version"));
                Object run = waitForScheduledRun(admin, sourceId);
                if (!"ACCEPTED".equals(AcceptanceChecks.field(run, "outcome")) || !"INCREMENT".equals(AcceptanceChecks.field(run, "mode"))
                        || !(AcceptanceChecks.field(run, "incrementCount") instanceof Number)) {
                    // 예약은 돌았으나 바뀐 것만 변경 묶음으로 들어오지 않았다: 이 길로는 통과가 아니다.
                    return Map.of("scheduledRun", String.valueOf(run));
                }
                int increment = AcceptanceChecks.number(AcceptanceChecks.field(run, "incrementCount"));
                // 묶음에 담은 행의 수와 그 묶음으로 생긴 변동의 수가 다르면 담은 것이 다 들어가지 않은 것이다.
                if (!(AcceptanceChecks.field(run, "changeCount") instanceof Number)
                        || AcceptanceChecks.number(AcceptanceChecks.field(run, "changeCount")) != increment) {
                    return Map.of("scheduledRun", String.valueOf(run));
                }
                return Map.of("incrementCount", increment);
            }
            finally {
                // 예약을 지운다: 모의 데이터베이스가 내려간 뒤에 예약이 다시 돌지 않게 한다.
                if (sourceId != null) {
                    admin.postJson("/api/v1/source-schedules",
                            "{\"sourceId\":" + HttpProduct.quoted(sourceId) + ",\"version\":" + version + ",\"scheduleMinutes\":null}");
                }
                System.clearProperty("TABNIT_SOURCE_SECRET_" + MOCK_SECRET);
                System.clearProperty("TABNIT_SOURCE_SECRET_" + MOCK_SECRET + "_TARGET");
            }
        }
    }

    /** 예약이 돌린 첫 수집의 기록을 기다려 읽는다. 한도 안에 돌지 않으면 예약이 돌지 않는 것이다. */
    private static Object waitForScheduledRun(HttpProduct admin, String sourceId) {
        long deadline = System.nanoTime() + SCHEDULE_WAIT_MILLIS * 1_000_000;
        while (System.nanoTime() < deadline) {
            Product.Reply runs = admin.get("/api/v1/source-collection-runs?sourceId=" + HttpProduct.encoded(sourceId));
            // 새것부터 온다: 예약이 돌린 것 가운데 가장 오랜 것 (첫 예약 실행)을 고른다.
            Object first = null;
            for (Object run : AcceptanceChecks.list(AcceptanceChecks.field(runs.body(), "runs"))) {
                if ("SCHEDULED".equals(AcceptanceChecks.field(run, "trigger"))) {
                    first = run;
                }
            }
            if (first != null) {
                return first;
            }
            try {
                Thread.sleep(200);
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("예약한 수집을 기다리다가 멈췄습니다.", e);
            }
        }
        throw new NoProductPath("incremental-ingest (예약한 수집이 " + SCHEDULE_WAIT_MILLIS / 1000 + "초 안에 돌지 않았습니다)");
    }

    /** Pack 폴더 안의 CSV 파일의 줄을 칸으로 나눠 읽는다. 첫 줄은 열의 이름이다. */
    private static List<List<String>> tableLines(Path packDir, Object name) {
        Path file = packDir.resolve(String.valueOf(name)).normalize();
        if (!file.startsWith(packDir) || !Files.isRegularFile(file)) {
            throw new IllegalStateException("모의 데이터베이스에 옮길 입력 파일이 Pack 폴더 안에 없습니다: " + name);
        }
        try {
            List<List<String>> lines = Files.readAllLines(file, StandardCharsets.UTF_8).stream().filter(line -> !line.isBlank())
                .map(ProductSeams::cells).toList();
            if (lines.isEmpty()) {
                throw new IllegalStateException("모의 데이터베이스에 옮길 입력 파일이 비어 있습니다: " + name);
            }
            return lines;
        }
        catch (IOException e) {
            throw new IllegalStateException("입력 파일을 읽지 못했습니다: " + name, e);
        }
    }

    /** 모의 데이터베이스의 표를 그 줄들로 다시 만든다. 열은 모두 글자다. */
    private static void fillTable(PostgreSQLContainer database, List<List<String>> lines) {
        List<String> columns = lines.get(0);
        try (Connection connection = DriverManager.getConnection(database.getJdbcUrl(), database.getUsername(), database.getPassword())) {
            StringBuilder create = new StringBuilder("create table acceptance_rows (");
            StringBuilder marks = new StringBuilder();
            for (String column : columns) {
                create.append(marks.isEmpty() ? "" : ", ").append('"').append(column.replace("\"", "\"\"")).append("\" text");
                marks.append(marks.isEmpty() ? "?" : ", ?");
            }
            try (Statement statement = connection.createStatement()) {
                statement.execute("drop table if exists acceptance_rows");
                statement.execute(create.append(")").toString());
            }
            try (PreparedStatement insert = connection.prepareStatement("insert into acceptance_rows values (" + marks + ")")) {
                for (List<String> row : lines.subList(1, lines.size())) {
                    for (int i = 0; i < columns.size(); i++) {
                        insert.setString(i + 1, i < row.size() ? row.get(i) : "");
                    }
                    insert.executeUpdate();
                }
            }
        }
        catch (SQLException e) {
            throw new IllegalStateException("모의 데이터베이스에 표를 만들지 못했습니다: " + e.getMessage(), e);
        }
    }

    /** 모의 데이터베이스의 비밀번호를 담는 설치 설정의 이름. 제품과 이 실행기가 한 JVM 에서 돈다: 시스템 속성으로 넣는다. */
    private static final String MOCK_SECRET = "ACCEPTANCE_MOCK_DB";

    /**
     * 모의 데이터베이스의 표를 소스로 등록한다 (카드 C-23, C-24, D7 "소스"). 입력 파일의 행을 그대로 옮긴 표를 가진
     * PostgreSQL 을 띄우고, 제품에 그 표를 소스로 등록한 뒤, 제품이 실제로 붙어 표를 읽을 수 있는지 (연결 테스트)까지 본다.
     * 등록만 되고 붙지 못하는 소스는 등록된 것으로 치지 않는다. 판으로 읽어 넣지는 않는다: 이 확인의 Pack 의 판을 바꾸지 않는다.
     *
     * @param input rowsFrom (Pack 폴더 안의 CSV 파일), inputSource (그 표가 들어갈 입력 자료), orderColumns (차례를 정하는 열)
     * @return registered: 등록되고 연결 테스트가 성공했는가
     */
    private static Map<String, Object> registerDatabaseSource(Map<String, Object> input, HttpProduct admin, String packId, Path packDir,
            String collectOn) {
        Path file = packDir.resolve(String.valueOf(input.get("rowsFrom"))).normalize();
        if (!file.startsWith(packDir) || !Files.isRegularFile(file)) {
            throw new IllegalStateException("모의 데이터베이스에 옮길 입력 파일이 Pack 폴더 안에 없습니다: " + input.get("rowsFrom"));
        }
        List<List<String>> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8).stream().filter(line -> !line.isBlank()).map(ProductSeams::cells).toList();
        }
        catch (IOException e) {
            throw new IllegalStateException("입력 파일을 읽지 못했습니다: " + input.get("rowsFrom"), e);
        }
        if (lines.isEmpty()) {
            throw new IllegalStateException("모의 데이터베이스에 옮길 입력 파일이 비어 있습니다: " + input.get("rowsFrom"));
        }
        List<String> columns = lines.get(0);
        try (PostgreSQLContainer database = new PostgreSQLContainer(com.altumlab.tabnit.common.testing.TestDatabaseImage.get())) {
            database.start();
            try (Connection connection = DriverManager.getConnection(database.getJdbcUrl(), database.getUsername(), database.getPassword())) {
                StringBuilder create = new StringBuilder("create table acceptance_rows (");
                StringBuilder marks = new StringBuilder();
                for (String column : columns) {
                    create.append(marks.isEmpty() ? "" : ", ").append('"').append(column.replace("\"", "\"\"")).append("\" text");
                    marks.append(marks.isEmpty() ? "?" : ", ?");
                }
                try (Statement statement = connection.createStatement()) {
                    statement.execute(create.append(")").toString());
                }
                try (PreparedStatement insert = connection.prepareStatement("insert into acceptance_rows values (" + marks + ")")) {
                    for (List<String> row : lines.subList(1, lines.size())) {
                        for (int i = 0; i < columns.size(); i++) {
                            insert.setString(i + 1, i < row.size() ? row.get(i) : "");
                        }
                        insert.executeUpdate();
                    }
                }
            }
            catch (SQLException e) {
                throw new IllegalStateException("모의 데이터베이스에 표를 만들지 못했습니다: " + e.getMessage(), e);
            }
            // 설치 설정에 두듯: 비밀 값과 그것을 보낼 수 있는 곳.
            System.setProperty("TABNIT_SOURCE_SECRET_" + MOCK_SECRET, database.getPassword());
            System.setProperty("TABNIT_SOURCE_SECRET_" + MOCK_SECRET + "_TARGET",
                    "postgresql://" + database.getHost() + ":" + database.getMappedPort(5432));
            try {
                StringBuilder order = new StringBuilder();
                if (input.get("orderColumns") instanceof List<?> given) {
                    for (Object column : given) {
                        order.append(order.isEmpty() ? "" : ",").append(HttpProduct.quoted(String.valueOf(column)));
                    }
                }
                Product.Reply registered = admin.postJson("/api/v1/sources",
                        "{\"packId\":" + HttpProduct.quoted(packId) + ",\"name\":\"acceptance-mock-database\",\"kind\":\"DATABASE\","
                                + "\"databaseKind\":\"POSTGRESQL\",\"host\":" + HttpProduct.quoted(database.getHost()) + ",\"port\":"
                                + database.getMappedPort(5432) + ",\"database\":" + HttpProduct.quoted(database.getDatabaseName())
                                + ",\"table\":\"acceptance_rows\",\"username\":" + HttpProduct.quoted(database.getUsername())
                                + ",\"secretName\":\"" + MOCK_SECRET + "\",\"inputSourceId\":"
                                + HttpProduct.quoted(String.valueOf(input.get("inputSource"))) + ",\"orderColumns\":[" + order + "]}");
                if (registered.status() != 200 || !(registered.body() instanceof Map<?, ?> source) || !(source.get("id") instanceof String id)) {
                    return Map.of("registered", false);
                }
                Product.Reply tested = admin.postJson("/api/v1/source-connection-tests", "{\"id\":" + HttpProduct.quoted(id) + "}");
                boolean reachable = tested.status() == 200 && tested.body() instanceof Map<?, ?> result && Boolean.TRUE.equals(result.get("ok"));
                // 읽어 올 날을 받았으면 (source-original-hash) 읽어 와 판으로 넣고 그 원본의 해시를 답한다.
                if (collectOn != null && reachable) {
                    return collectedHash(admin, id, collectOn);
                }
                return Map.of("registered", reachable);
            }
            finally {
                System.clearProperty("TABNIT_SOURCE_SECRET_" + MOCK_SECRET);
                System.clearProperty("TABNIT_SOURCE_SECRET_" + MOCK_SECRET + "_TARGET");
            }
        }
    }

    /** CSV 의 한 줄을 칸으로 나눈다. 큰따옴표로 감싼 칸의 쉼표와, 둘로 적은 큰따옴표를 안다. 칸 안의 줄바꿈은 다루지 않는다. */
    private static List<String> cells(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                }
                else if (c == '"') {
                    quoted = false;
                }
                else {
                    cell.append(c);
                }
            }
            else if (c == '"') {
                quoted = true;
            }
            else if (c == ',') {
                cells.add(cell.toString());
                cell.setLength(0);
            }
            else {
                cell.append(c);
            }
        }
        cells.add(cell.toString());
        return cells;
    }

    /**
     * 서명한 Pack 을 적재한다 (카드 B-32, D6 9절 "서명", D7 10절 "Pack 의 서명").
     *
     * <p>입력의 signature 가 TAMPERED 면: Pack 의 사본에 서명하고, 서명이 맞는 채로 적재되는 것을 먼저 본 뒤 (제품이 이
     * 실행의 열쇠로 서명을 검증한다는 확인), 정의 파일 (pack.ttl)의 한 글자를 고쳐 (서명은 그대로) 다시 적재한다. 끝나면
     * 고친 글자와 서명 파일을 되돌린다: 뒤의 확인은 서명이 없는 Pack 을 쓴다.
     *
     * @return loaded (적재됐는가), packVersion (그 뒤에 적재되어 있는 Pack 의 버전)
     */
    private static Map<String, Object> loadSignedPack(Map<String, Object> input, AcceptanceChecks.Context context)
            throws IOException {
        if (!"TAMPERED".equals(input.get("signature"))) {
            throw new IllegalStateException("load-signed-pack 이 모르는 입력입니다: " + input);
        }
        if (context == null || context.signer() == null) {
            throw new IllegalStateException("이 실행에는 서명할 열쇠가 없습니다.");
        }
        Path definition = context.packDir().resolve("pack.ttl");
        String before = Files.readString(definition, StandardCharsets.UTF_8);
        try {
            context.signer().sign(context.packDir());
            Product.Reply signed = context.admin().loadPack(context.packId());
            if (signed.status() != 200) {
                throw new IllegalStateException("서명이 맞는 Pack 을 적재하지 못했습니다: HTTP " + signed.status() + " " + signed.body());
            }
            // 한 글자를 고친다: 맨 끝의 줄바꿈을 빈칸으로 (줄바꿈으로 끝나지 않으면 빈칸 하나를 덧붙인다). 어느 Pack 에나
            // 된다. 정의의 뜻은 그대로라, 서명을 보지 않는 제품이면 받는다.
            String kept = before.endsWith("\n") ? before.substring(0, before.length() - 1) : before;
            Files.writeString(definition, kept + " ", StandardCharsets.UTF_8);
            Product.Reply tampered = context.admin().loadPack(context.packId());
            boolean rejectedAsInvalid = tampered.status() == 422
                    && "PACK_INVALID".equals(AcceptanceChecks.field(tampered.body(), "code"));
            if (tampered.status() != 200 && !rejectedAsInvalid) {
                throw new IllegalStateException("훼손된 Pack 의 적재가 뜻밖의 답으로 끝났습니다: HTTP " + tampered.status() + " "
                        + tampered.body());
            }
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("loaded", tampered.status() == 200);
            answer.put("packVersion", AcceptanceChecks.packVersion(context));
            return answer;
        }
        finally {
            // 되돌리기가 실패해도 서명 파일은 치운다: 남으면 뒤의 확인이 모두 서명 때문에 거부된다.
            try {
                Files.writeString(definition, before, StandardCharsets.UTF_8);
            }
            finally {
                PackSigner.remove(context.packDir());
            }
        }
    }

    /** 보기만 가진 토큰이 통하는지 보는 호출: 보기 권한이 지키는 조회 하나 (Pack 의 목록). */
    private static final String READ_PROBE = "/api/v1/packs";

    private static void revoke(HttpProduct admin, String name) {
        Product.Reply revoked = admin.postJson("/api/v1/api-token-revocations", "{\"name\":" + HttpProduct.quoted(name) + "}");
        if (revoked.status() != 200) {
            throw new IllegalStateException("확인에 쓴 토큰 " + name + " 을(를) 폐기하지 못했습니다: HTTP " + revoked.status() + " " + revoked.body());
        }
    }

    /** 이름이 이미 있을 때 번호를 올려 다시 만들어 보는 횟수. 같은 제품에 여러 번 돌려도 돈다. */
    private static final int MAX_TOKEN_NAMES = 50;

    /**
     * 보기만 가진 토큰을 만들어, 그 토큰으로 입력이 적은 요청을 부른다 (카드 E-30, D7 9절 "밖의 시스템이 쓰는 토큰").
     *
     * @param input method 와 path. 바꾸는 요청은 빈 본문으로 보낸다
     * @param admin 토큰을 만들 수 있는 사람의 로그인
     * @return 그 요청의 HTTP 상태 (status)
     */
    private static Map<String, Object> readOnlyTokenWrite(Map<String, Object> input, HttpProduct admin) {
        String token = null;
        String name = null;
        for (int number = 1; number <= MAX_TOKEN_NAMES && token == null; number++) {
            name = "acceptance-read-only-" + number;
            Product.Reply issued = admin.postJson("/api/v1/api-tokens",
                    "{\"name\":" + HttpProduct.quoted(name) + ",\"permissions\":[\"READ\"]}");
            if (issued.status() == 200 && issued.body() instanceof Map<?, ?> body && body.get("token") instanceof String value) {
                token = value;
            }
            else if (issued.status() != 409) {
                throw new IllegalStateException("보기만 가진 토큰을 만들지 못했습니다: HTTP " + issued.status() + " " + issued.body());
            }
        }
        if (token == null) {
            throw new IllegalStateException("보기만 가진 토큰을 만들지 못했습니다: 쓸 이름이 남지 않았습니다 (acceptance-read-only-1 ~ "
                    + MAX_TOKEN_NAMES + ")");
        }
        String method = String.valueOf(input.get("method"));
        Product.Reply reply;
        try {
            // 토큰이 통하는지 먼저 본다: 보는 호출이 되어야 한다. 토큰이 아예 통하지 않아 모든 호출이 거부되는 제품이
            // 이 확인을 통과하지 않게 한다.
            Product.Reply read = admin.withToken(token, "GET", READ_PROBE, null);
            if (read.status() != 200) {
                throw new IllegalStateException("보기만 가진 토큰으로 보는 호출 (GET " + READ_PROBE + ")이 되지 않습니다: HTTP "
                        + read.status() + " " + read.body());
            }
            reply = admin.withToken(token, method, String.valueOf(input.get("path")), "GET".equals(method) ? null : "{}");
        }
        catch (RuntimeException e) {
            // 쓰고 난 토큰을 제품에 쓸 수 있는 채로 남겨 두지 않는다. 부르다 멈췄어도 폐기한다. 폐기하지 못한 것이
            // 멈춘 까닭을 가리지 않게 한다: 처음의 까닭을 그대로 던지고 폐기의 실패는 거기에 붙인다.
            try {
                revoke(admin, name);
            }
            catch (RuntimeException revokeFailure) {
                e.addSuppressed(revokeFailure);
            }
            throw e;
        }
        revoke(admin, name);
        return Map.of("status", reply.status());
    }
}
