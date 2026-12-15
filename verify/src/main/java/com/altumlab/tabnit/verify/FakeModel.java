package com.altumlab.tabnit.verify;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 흉내 낸 모델 (D4 3절 "걸음 2 의 합격 기준", D2 AD-608): 문서 통합의 합격 기준의 실행기가 이 PC 안에 띄운다. OpenAI 규격의
 * 주소를 흉내 내 정해진 답과 정해진 벡터를 준다. 실제 모델이 아니다: 정답은 "흉내 낸 모델이 이 답을 주면 제품이 이렇게
 * 한다"다. 받은 호출의 경로를 차례로 적어 둔다: 제품이 언제 모델을 부르는지를 확인이 본다.
 */
final class FakeModel implements AutoCloseable {

    /** 대화의 모델과 임베딩의 모델의 이름. 지어낸 것이다. */
    static final String CHAT_MODEL = "fake-chat";

    static final String EMBEDDING_MODEL = "fake-embedding";

    /** 정해진 답. */
    private static final String CHAT_REPLY = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"확인\"}}]}";

    /**
     * 임베딩의 규칙 하나: 글에 그 글자가 있으면 그 벡터를 준다. 규칙은 시나리오의 파일에 적는다 (실행기의 코드에 Pack 의
     * 글자를 두지 않는다).
     *
     * @param vector JSON 의 목록의 글 (예: [1,0,0])
     */
    record VectorRule(String contains, String vector) {
    }

    /** 규칙이 없을 때와 맞는 규칙이 없을 때의 벡터. */
    private volatile String defaultVector = "[1,0,0,0]";

    private volatile List<VectorRule> vectorRules = List.of();

    private final HttpServer server;

    private final List<String> calls = new CopyOnWriteArrayList<>();

    private volatile boolean down;

    /** 대화의 답의 글. 정하지 않았으면 정해진 답이다. */
    private volatile String chatContent;

    /** 차례로 줄 대화의 답 (choices[0].message 의 JSON). 다 주면 대화의 답의 글이나 정해진 답으로 돌아간다. */
    private final java.util.Deque<String> chatMessages = new java.util.concurrent.ConcurrentLinkedDeque<>();

    /** 대화의 주소가 받은 요청의 본문. 받은 차례다. */
    private final List<String> asked = new CopyOnWriteArrayList<>();

    FakeModel() {
        try {
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        }
        catch (IOException e) {
            throw new UncheckedIOException("흉내 낸 모델을 띄우지 못했습니다.", e);
        }
        this.server.createContext("/", this::answer);
        this.server.start();
    }

    /** 제품의 설치 설정에 적을 주소. */
    String baseUrl() {
        return "http://127.0.0.1:" + this.server.getAddress().getPort() + "/v1";
    }

    /** 지금까지 받은 호출의 경로. 받은 차례다. */
    List<String> calls() {
        return List.copyOf(this.calls);
    }

    /** 대화의 답의 글 (모델의 답의 content)을 정한다. null 이면 정해진 답으로 돌아간다. */
    void chatContent(String content) {
        this.chatContent = content;
    }

    /**
     * 차례로 줄 대화의 답을 정한다 (AI 기능의 합격 기준의 실행기가 쓴다: 도구를 청하는 답과 글의 답을 차례로 준다). 앞에 정한
     * 것은 버린다.
     *
     * @param messages choices[0].message 의 JSON 들
     */
    void chatMessages(List<String> messages) {
        this.chatMessages.clear();
        this.chatMessages.addAll(messages);
    }

    /** 대화의 주소가 지금까지 받은 요청의 본문. 받은 차례다. */
    List<String> asked() {
        return List.copyOf(this.asked);
    }

    /** 임베딩의 규칙을 정한다. 앞의 규칙이 먼저다. */
    void vectors(List<VectorRule> rules, String otherwise) {
        this.vectorRules = List.copyOf(rules);
        this.defaultVector = otherwise;
    }

    /** 요청의 본문 (JSON)의 input 의 글들. JSON 은 YAML 로 읽힌다. */
    private static List<String> inputs(String asked) {
        Object loaded = new org.yaml.snakeyaml.Yaml(new org.yaml.snakeyaml.constructor.SafeConstructor(new org.yaml.snakeyaml.LoaderOptions()))
            .load(asked);
        if (loaded instanceof java.util.Map<?, ?> body && body.get("input") instanceof List<?> input) {
            return input.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    /** 답하지 않는 모델을 흉내 낸다 (HTTP 503). */
    void down(boolean value) {
        this.down = value;
    }

    private void answer(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String asked = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        this.calls.add(path);
        // 대화의 주소가 받은 본문은 답하지 않는 동안에도 적어 둔다: 제품이 무엇을 보냈는지는 답과 무관하게 본다.
        if (path.equals("/v1/chat/completions")) {
            this.asked.add(asked);
        }
        int status = 200;
        String reply;
        if (this.down) {
            status = 503;
            reply = "{}";
        }
        else if (path.equals("/v1/chat/completions")) {
            String message = this.chatMessages.poll();
            String content = this.chatContent;
            reply = message != null ? "{\"choices\":[{\"message\":" + message + "}]}" : content == null ? CHAT_REPLY : "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":" + quoted(content) + "}}]}";
        }
        else if (path.equals("/v1/embeddings")) {
            // 보낸 글마다 벡터를 준다: 글에 맞는 첫 규칙의 벡터, 맞는 것이 없으면 정해진 벡터다.
            StringBuilder data = new StringBuilder("{\"data\":[");
            int index = 0;
            for (String input : inputs(asked)) {
                String vector = this.defaultVector;
                for (VectorRule rule : this.vectorRules) {
                    if (input.contains(rule.contains())) {
                        vector = rule.vector();
                        break;
                    }
                }
                data.append(index == 0 ? "" : ",").append("{\"index\":").append(index).append(",\"embedding\":").append(vector).append('}');
                index++;
            }
            reply = data.append("]}").toString();
        }
        else {
            status = 404;
            reply = "{}";
        }
        byte[] body = reply.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    /** JSON 의 글로 적는다. */
    static String quoted(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    }
                    else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    @Override
    public void close() {
        this.server.stop(0);
    }
}
