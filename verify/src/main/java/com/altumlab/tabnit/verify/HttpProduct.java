package com.altumlab.tabnit.verify;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.json.JsonParser;
import org.springframework.boot.json.JsonParserFactory;

/**
 * 띄워 둔 제품에 HTTP 로 묻는다 (D2 AD-111, AD-279). 화면이 하는 대로 한다: 로그인하고, 쿠키를 들고 다니고,
 * 바꾸는 요청에 위조 요청 방어의 토큰을 싣는다 (D7 9절).
 *
 * <p>제품이 실제로 내놓는 값을 본다. 모듈의 내부나 테이블은 보지 않는다.
 */
final class HttpProduct implements Product {

    private final HttpClient client = HttpClient.newHttpClient();

    private final JsonParser json = JsonParserFactory.getJsonParser();

    private final String base;

    private final Map<String, String> cookies = new LinkedHashMap<>();

    HttpProduct(int port) {
        this.base = "http://localhost:" + port;
    }

    /** 로그인한다. 먼저 내 정보를 물어 토큰을 받는다. */
    Reply login(String loginId, String password) {
        send("GET", "/api/v1/session", null, null);
        return send("POST", "/api/v1/session", "application/json",
                ("{\"loginId\":" + quote(loginId) + ",\"password\":" + quote(password) + "}").getBytes(StandardCharsets.UTF_8));
    }

    /** 서버의 Pack 폴더에 있는 Pack 을 적재한다. */
    Reply loadPack(String packId) {
        return send("POST", "/api/v1/pack-loads", "application/json",
                ("{\"packId\":" + quote(packId) + "}").getBytes(StandardCharsets.UTF_8));
    }

    /** 판을 올린다. */
    Reply submitEdition(String packId, String inputSourceId, LocalDate effectiveDate, String fileName, byte[] content) {
        return postFile("/api/v1/editions", packId, inputSourceId, effectiveDate, fileName, content);
    }

    /** 파일을 올리지 않고 매핑에 돌려 본다 (D7 5절 "매핑에 돌려 보기"). 보내는 것은 판을 올릴 때와 같다. */
    Reply testMapping(String packId, String inputSourceId, LocalDate effectiveDate, String fileName, byte[] content) {
        return postFile("/api/v1/mapping-tests", packId, inputSourceId, effectiveDate, fileName, content);
    }

    /** 서명이 붙은 변동 피드를 넣는다 (D7 5절 "변동 피드"). 목록과 서명은 폼의 글자 값으로 보낸다: 준 글자 그대로 간다. */
    Reply submitChangeFeed(String packId, String inputSourceId, LocalDate effectiveDate, String fileName, byte[] content,
            String manifest, String signature) {
        return postFile("/api/v1/change-feeds", packId, inputSourceId, effectiveDate, fileName, content,
                Map.of("manifest", manifest, "signature", signature));
    }

    /**
     * API 규격의 두 판을 견주게 한다 (D7 9절 "데이터 계약"). 앞의 판을 주지 않으면 제품의 규격과 견준다.
     *
     * @param before 앞의 판. 제품의 규격과 견주려면 null
     */
    Reply compareApiContract(byte[] after, byte[] before) {
        String boundary = "----tabnit-verify-boundary";
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        try {
            // 이름의 글자 코드 순으로 더한다: 보내는 바이트가 늘 같다.
            Map<String, byte[]> files = new java.util.TreeMap<>();
            files.put("after", after);
            if (before != null) {
                files.put("before", before);
            }
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + file.getKey() + "\"; filename=\""
                        + file.getKey() + ".yaml\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                body.write(file.getValue());
                body.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            body.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return send("POST", "/api/v1/api-contract-comparisons", "multipart/form-data; boundary=" + boundary, body.toByteArray());
    }

    private Reply postFile(String path, String packId, String inputSourceId, LocalDate effectiveDate, String fileName,
            byte[] content) {
        return postFile(path, packId, inputSourceId, effectiveDate, fileName, content, Map.of());
    }

    /**
     * 여러 조각의 요청 (multipart)으로 글자 값들과 파일 하나를 보낸다 (문서 통합의 올리기). 값은 준 차례로 싣는다.
     *
     * @param fileName 파일의 이름. 끝의 글자로 파일의 종류를 가린다: 영문자, 숫자, 점, 밑줄, 붙임표만 남긴다
     */
    Reply postForm(String path, Map<String, String> fields, String fileName, byte[] content) {
        String boundary = "----tabnit-verify-boundary";
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        try {
            for (Map.Entry<String, String> field : fields.entrySet()) {
                body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + field.getKey() + "\"\r\n\r\n"
                        + field.getValue() + "\r\n").getBytes(StandardCharsets.UTF_8));
            }
            String safeName = fileName.replaceAll("[^A-Za-z0-9._-]", "_");
            body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + safeName
                    + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            body.write(content);
            body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return send("POST", path, "multipart/form-data; boundary=" + boundary, body.toByteArray());
    }

    /** 올릴 파일 하나: 이름과 내용. */
    record Upload(String fileName, byte[] content) {
    }

    /**
     * 여러 조각의 요청 (multipart)으로 파일들을 그 조각의 이름으로 보낸다 (데이터 계약의 견주기: after, before). 준 차례로 싣는다.
     */
    Reply postFiles(String path, Map<String, Upload> files) {
        String boundary = "----tabnit-verify-boundary";
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        try {
            for (Map.Entry<String, Upload> file : files.entrySet()) {
                String safeName = file.getValue().fileName().replaceAll("[^A-Za-z0-9._-]", "_");
                body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + file.getKey() + "\"; filename=\"" + safeName
                        + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                body.write(file.getValue().content());
                body.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            body.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return send("POST", path, "multipart/form-data; boundary=" + boundary, body.toByteArray());
    }

    /** 답의 상태와 본문의 바이트 그대로. */
    record Bytes(int status, byte[] body) {
    }

    /** 주소 하나를 묻고 본문을 바이트 그대로 받는다 (원문 내려받기). */
    Bytes getBytes(String pathAndQuery) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(this.base + pathAndQuery)).GET();
        if (!this.cookies.isEmpty()) {
            StringBuilder header = new StringBuilder();
            this.cookies.forEach((name, value) -> header.append(header.isEmpty() ? "" : "; ").append(name).append('=').append(value));
            request.header("Cookie", header.toString());
        }
        try {
            HttpResponse<byte[]> response = this.client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
            return new Bytes(response.statusCode(), response.body());
        }
        catch (IOException e) {
            throw new UncheckedIOException("제품에 연결하지 못했습니다: GET " + pathAndQuery, e);
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("제품의 답을 기다리다 멈췄습니다: GET " + pathAndQuery, e);
        }
    }

    private Reply postFile(String path, String packId, String inputSourceId, LocalDate effectiveDate, String fileName,
            byte[] content, Map<String, String> more) {
        String boundary = "----tabnit-verify-boundary";
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("packId", packId);
        fields.put("inputSourceId", inputSourceId);
        fields.put("effectiveDate", effectiveDate.toString());
        // 이름의 글자 코드 순으로 더한다: 보내는 바이트가 늘 같다.
        fields.putAll(new java.util.TreeMap<>(more));
        try {
            for (Map.Entry<String, String> field : fields.entrySet()) {
                body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + field.getKey() + "\"\r\n\r\n"
                        + field.getValue() + "\r\n").getBytes(StandardCharsets.UTF_8));
            }
            // 파일의 이름은 제품의 결과에 닿지 않는다. 헤더를 깨지 않는 글자만 남긴다.
            String safeName = fileName.replaceAll("[^A-Za-z0-9._-]", "_");
            body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + safeName
                    + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            body.write(content);
            body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return send("POST", path, "multipart/form-data; boundary=" + boundary, body.toByteArray());
    }

    @Override
    public Reply relations(String entityId, LocalDate asOf) {
        return whole("/api/v1/relations?entityId=" + encode(entityId) + "&asOf=" + asOf, "relations");
    }

    @Override
    public Reply relationMap(String entityId, LocalDate asOf, int depth) {
        // 나눠 주지 않는 답이다 (D7 4절).
        return send("GET", "/api/v1/relation-map?entityId=" + encode(entityId) + "&asOf=" + asOf + "&depth=" + depth, null,
                null);
    }

    @Override
    public Reply attributeValues(String entityId, LocalDate asOf) {
        // 나눠 주지 않는 답이다 (D7 4절).
        return send("GET", "/api/v1/attribute-values?entityId=" + encode(entityId) + "&asOf=" + asOf, null, null);
    }

    @Override
    public Reply impactScope(String changeEventId) {
        return whole("/api/v1/impact-scopes?changeEventId=" + encode(changeEventId), "targets");
    }

    @Override
    public Reply actions(String packId, String changeEventId) {
        return whole("/api/v1/actions?packId=" + encode(packId) + "&changeEventId=" + encode(changeEventId), "actions");
    }

    /** JSON 본문 하나를 그대로 보낸다 (재는 일). */
    Reply postJson(String path, String json) {
        return send("POST", path, "application/json", json.getBytes(StandardCharsets.UTF_8));
    }

    static String quoted(String value) {
        return quote(value);
    }

    /**
     * 밖의 시스템처럼 토큰으로 부른다 (D7 9절 "밖의 시스템이 쓰는 토큰"): 세션도 쿠키도 없이 Authorization 머리글 하나로.
     *
     * @param json 보낼 JSON 본문. 없으면 null
     */
    Reply withToken(String token, String method, String path, String json) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(this.base + path))
            .method(method, json == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
            .header("Authorization", "Bearer " + token);
        if (json != null) {
            request.header("Content-Type", "application/json");
        }
        return reply(request, method, path, false);
    }

    /** 주소 하나를 그대로 묻는다. 나눠 주는 목록의 한 쪽만 받을 때 쓴다 (재는 일). */
    Reply get(String pathAndQuery) {
        return send("GET", pathAndQuery, null, null);
    }

    static String encoded(String value) {
        return encode(value);
    }

    /** 한 번에 받는 수. 제품이 받는 가장 큰 값이다 (D7 2절 "나눠 주기"). */
    private static final int PAGE_SIZE = 200;

    /** 나눠 받는 사이에 전체 수가 달라지면 처음부터 다시 받는 횟수. */
    private static final int MAX_ATTEMPTS = 3;

    /**
     * 나눠 주는 목록을 끝까지 받아 하나로 잇는다 (D2 AD-347). 잇는 일은 {@link PagedLists} 가 한다.
     *
     * @param path 나눠 주기의 항목을 뺀 주소. 질의 항목이 이미 하나 이상 있다
     * @param listKey 답에서 목록이 든 항목의 이름
     */
    private Reply whole(String path, String listKey) {
        return PagedLists.whole(offset -> send("GET", path + "&offset=" + offset + "&limit=" + PAGE_SIZE, null, null),
                listKey, PAGE_SIZE, MAX_ATTEMPTS, "GET " + path);
    }

    private Reply send(String method, String path, String contentType, byte[] body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(this.base + path))
            .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        if (!this.cookies.isEmpty()) {
            StringBuilder header = new StringBuilder();
            this.cookies.forEach((name, value) -> header.append(header.isEmpty() ? "" : "; ").append(name).append('=').append(value));
            request.header("Cookie", header.toString());
        }
        if (!method.equals("GET") && this.cookies.containsKey("XSRF-TOKEN")) {
            request.header("X-XSRF-TOKEN", this.cookies.get("XSRF-TOKEN"));
        }
        return reply(request, method, path, true);
    }

    /** @param keepCookies 답이 준 쿠키를 이 로그인에 담아 둘지. 토큰으로 부른 요청의 것은 담지 않는다 */
    private Reply reply(HttpRequest.Builder request, String method, String path, boolean keepCookies) {
        HttpResponse<String> response;
        try {
            response = this.client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }
        catch (IOException e) {
            throw new UncheckedIOException("제품에 연결하지 못했습니다: " + method + " " + path, e);
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("제품의 답을 기다리다 멈췄습니다: " + method + " " + path, e);
        }
        for (String setCookie : keepCookies ? response.headers().allValues("Set-Cookie") : java.util.List.<String>of()) {
            String pair = setCookie.split(";", 2)[0];
            if (pair.indexOf('=') < 0) {
                // 이름과 값의 꼴이 아닌 헤더는 쿠키가 아니다. 넘어간다.
                continue;
            }
            String name = pair.substring(0, pair.indexOf('='));
            String value = pair.substring(pair.indexOf('=') + 1);
            if (value.isEmpty()) {
                this.cookies.remove(name);
            }
            else {
                this.cookies.put(name, value);
            }
        }
        String text = response.body();
        Object parsed = null;
        if (text != null && !text.isBlank()
                && response.headers().firstValue("Content-Type").orElse("").startsWith("application/x-ndjson")) {
            // 줄마다 JSON 하나인 답 (AI 도우미의 답): 줄의 목록으로 준다.
            java.util.List<Object> lines = new java.util.ArrayList<>();
            for (String line : text.split("\n")) {
                if (!line.isBlank()) {
                    lines.add(this.json.parseMap(line.strip()));
                }
            }
            parsed = lines;
        }
        else if (text != null && !text.isBlank()) {
            String trimmed = text.strip();
            parsed = trimmed.startsWith("[") ? this.json.parseList(trimmed) : trimmed.startsWith("{") ? this.json.parseMap(trimmed) : text;
        }
        return new Reply(response.statusCode(), parsed);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String quote(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            }
            else if (c < 0x20) {
                out.append(String.format("\\u%04x", (int) c));
            }
            else {
                out.append(c);
            }
        }
        return out.append('"').toString();
    }
}
