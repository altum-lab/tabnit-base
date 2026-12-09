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

    /** 정해진 답. 임베딩은 글마다 같은 네 차원의 벡터다. */
    private static final String CHAT_REPLY = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"확인\"}}]}";

    private static final String VECTOR = "[1,0,0,0]";

    private final HttpServer server;

    private final List<String> calls = new CopyOnWriteArrayList<>();

    private volatile boolean down;

    /** 대화의 답의 글. 정하지 않았으면 정해진 답이다. */
    private volatile String chatContent;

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

    /** 답하지 않는 모델을 흉내 낸다 (HTTP 503). */
    void down(boolean value) {
        this.down = value;
    }

    private void answer(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String asked = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        this.calls.add(path);
        int status = 200;
        String reply;
        if (this.down) {
            status = 503;
            reply = "{}";
        }
        else if (path.equals("/v1/chat/completions")) {
            String content = this.chatContent;
            reply = content == null ? CHAT_REPLY : "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":" + quoted(content) + "}}]}";
        }
        else if (path.equals("/v1/embeddings")) {
            // 보낸 글의 수만큼 벡터를 준다: 본문의 input 의 글의 수를 센다 (글 안의 따옴표는 \" 로 적혀 있다).
            int from = asked.indexOf("\"input\":[");
            int count = 0;
            boolean inside = false;
            for (int i = Math.max(from, 0); i < asked.length(); i++) {
                char c = asked.charAt(i);
                if (c == '\\') {
                    i++;
                }
                else if (c == '"') {
                    inside = !inside;
                    if (!inside && from >= 0 && i > from + 8) {
                        count++;
                    }
                }
                else if (c == ']' && !inside && i > from + 8) {
                    break;
                }
            }
            StringBuilder data = new StringBuilder("{\"data\":[");
            for (int i = 0; i < count; i++) {
                data.append(i == 0 ? "" : ",").append("{\"index\":").append(i).append(",\"embedding\":").append(VECTOR).append('}');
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
    private static String quoted(String text) {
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
