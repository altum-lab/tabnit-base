package com.altumlab.tabnit.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 모델 자리 (기능 6-8, D2 AD-608). 흉내 낸 모델 서버 (이 PC 안에서만 뜬다)에 OpenAI 규격으로 묻는 것을 본다. 실제 모델을
 * 부르지 않는다. 글과 키는 모두 지어낸 것이다.
 */
class DocumentModelTest {

    /** 흉내 낸 모델 서버가 받은 요청 하나. */
    private record Asked(String path, String authorization, String body) {
    }

    private HttpServer server;

    private final List<Asked> asked = new CopyOnWriteArrayList<>();

    /** 다음 요청에 줄 답: 상태와 본문. */
    private volatile int status = 200;

    private volatile String reply = "{}";

    private volatile long delayMillis;

    /** 답의 머리를 보낸 뒤 본문을 보내기 전에 멈추는 시간. */
    private volatile long stallBodyMillis;

    @BeforeEach
    void start() throws IOException {
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/", this::answer);
        this.server.start();
    }

    @AfterEach
    void stop() {
        this.server.stop(0);
    }

    private void answer(HttpExchange exchange) throws IOException {
        this.asked.add(new Asked(exchange.getRequestURI().getPath(), exchange.getRequestHeaders().getFirst("Authorization"),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
        try {
            Thread.sleep(this.delayMillis);
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (this.status / 100 == 3) {
            exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + this.server.getAddress().getPort() + "/elsewhere");
        }
        byte[] body = this.reply.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(this.status, body.length);
        exchange.getResponseBody().flush();
        try {
            Thread.sleep(this.stallBodyMillis);
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            exchange.getResponseBody().write(body);
        }
        catch (IOException e) {
            // 제품이 기다리다 끊었다: 시험이 바라는 일이다.
        }
        exchange.close();
    }

    private DocumentModel model(String key, Duration timeout) {
        return new DocumentModel(new DocumentModel.Settings(URI.create("http://127.0.0.1:" + this.server.getAddress().getPort() + "/v1/"),
                "지어낸-대화-모델", "지어낸-임베딩-모델", key, timeout));
    }

    @Test
    void 대화를_OpenAI_규격으로_묻고_답의_글을_돌려준다() {
        this.reply = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"지어낸 답\"}}]}";

        assertThat(model("made-up-key-7741", Duration.ofSeconds(5)).chat("지침", "물음 \"따옴표\"")).isEqualTo("지어낸 답");

        assertThat(this.asked).hasSize(1);
        Asked request = this.asked.get(0);
        // 주소의 끝의 빗금은 겹치지 않는다. 접속 키는 Bearer 로 싣는다. 온도는 0 이다.
        assertThat(request.path()).isEqualTo("/v1/chat/completions");
        assertThat(request.authorization()).isEqualTo("Bearer made-up-key-7741");
        assertThat(request.body()).contains("\"model\":\"지어낸-대화-모델\"").contains("\"temperature\":0")
            .contains("{\"role\":\"system\",\"content\":\"지침\"}").contains("{\"role\":\"user\",\"content\":\"물음 \\\"따옴표\\\"\"}");
    }

    @Test
    void 접속_키가_없으면_싣지_않는다() {
        this.reply = "{\"choices\":[{\"message\":{\"content\":\"답\"}}]}";
        model(null, Duration.ofSeconds(5)).chat("지침", "물음");
        model("  ", Duration.ofSeconds(5)).chat("지침", "물음");
        assertThat(this.asked).extracting(Asked::authorization).containsOnlyNulls();
    }

    @Test
    void 임베딩은_답의_차례를_index_로_맞춰_준_차례로_돌려준다() {
        this.reply = "{\"data\":[{\"index\":1,\"embedding\":[0,1,0]},{\"index\":0,\"embedding\":[1,0,0.5]}]}";

        List<float[]> vectors = model(null, Duration.ofSeconds(5)).embed(List.of("첫 글", "둘째 글"));

        assertThat(vectors).hasSize(2);
        assertThat(vectors.get(0)).containsExactly(1f, 0f, 0.5f);
        assertThat(vectors.get(1)).containsExactly(0f, 1f, 0f);
        assertThat(this.asked.get(0).path()).isEqualTo("/v1/embeddings");
        assertThat(this.asked.get(0).body()).contains("\"model\":\"지어낸-임베딩-모델\"").contains("\"input\":[\"첫 글\",\"둘째 글\"]");
    }

    @Test
    void 수나_차원이나_차례가_틀린_임베딩의_답은_읽지_못한_답이다() {
        DocumentModel model = model(null, Duration.ofSeconds(5));
        List<String> replies = new ArrayList<>(List.of(
                // 수가 모자란다, 차원이 다르다, 차례가 겹친다, 수가 아니다, 비었다.
                "{\"data\":[{\"index\":0,\"embedding\":[1,0]}]}",
                "{\"data\":[{\"index\":0,\"embedding\":[1,0]},{\"index\":1,\"embedding\":[1,0,0]}]}",
                "{\"data\":[{\"index\":0,\"embedding\":[1,0]},{\"index\":0,\"embedding\":[0,1]}]}",
                "{\"data\":[{\"index\":0,\"embedding\":[1,\"x\"]},{\"index\":1,\"embedding\":[0,1]}]}",
                "{\"data\":[{\"index\":0,\"embedding\":[]},{\"index\":1,\"embedding\":[0,1]}]}",
                // 벡터의 값으로 옮기지 못할 만큼 큰 수.
                "{\"data\":[{\"index\":0,\"embedding\":[1e60,0]},{\"index\":1,\"embedding\":[0,1]}]}", "{}"));
        for (String one : replies) {
            this.reply = one;
            assertThatThrownBy(() -> model.embed(List.of("가", "나"))).as(one).isInstanceOfSatisfying(ModelUnavailableException.class,
                    e -> assertThat(e.reason()).isEqualTo(ModelUnavailableException.Reason.UNREADABLE));
        }
        assertThatThrownBy(() -> model.embed(List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 모델이_실패로_답하거나_읽을_수_없는_답을_주면_까닭과_함께_알리고_보낸_글과_키를_문구에_싣지_않는다() {
        DocumentModel model = model("made-up-key-7741", Duration.ofSeconds(5));
        // 모델 서버가 보낸 글을 되돌려 실어도 문구에 옮기지 않는다.
        this.status = 500;
        this.reply = "{\"error\":\"비밀스러운 글 7742001 을 받았습니다\"}";
        assertThatThrownBy(() -> model.chat("지침", "비밀스러운 글 7742001")).isInstanceOfSatisfying(ModelUnavailableException.class, e -> {
            assertThat(e.reason()).isEqualTo(ModelUnavailableException.Reason.REFUSED);
            assertThat(e.status()).isEqualTo(500);
            assertThat(e.getMessage()).contains("500").doesNotContain("7742001").doesNotContain("7741");
        });
        // 다른 주소로 넘겨 보내는 답은 따르지 않는다: 한 번만 묻고 실패로 알린다.
        this.asked.clear();
        this.status = 302;
        assertThatThrownBy(() -> model.chat("지침", "물음")).isInstanceOfSatisfying(ModelUnavailableException.class,
                e -> assertThat(e.reason()).isEqualTo(ModelUnavailableException.Reason.REFUSED));
        assertThat(this.asked).extracting(Asked::path).containsExactly("/v1/chat/completions");
        // JSON 이 아닌 답, 글이 없는 답.
        this.status = 200;
        for (String one : List.of("모델이 아닌 무엇", "[1,2]", "{\"choices\":[]}", "{\"choices\":[{\"message\":{\"content\":3}}]}")) {
            this.reply = one;
            assertThatThrownBy(() -> model.chat("지침", "물음")).as(one).isInstanceOfSatisfying(ModelUnavailableException.class,
                    e -> assertThat(e.reason()).isEqualTo(ModelUnavailableException.Reason.UNREADABLE));
        }
    }

    @Test
    void 한도_안에_답하지_않거나_주소에_닿지_못하면_그렇다고_알린다() {
        this.delayMillis = 1500;
        this.reply = "{\"choices\":[{\"message\":{\"content\":\"늦은 답\"}}]}";
        assertThatThrownBy(() -> model(null, Duration.ofMillis(200)).chat("지침", "물음"))
            .isInstanceOfSatisfying(ModelUnavailableException.class,
                    e -> assertThat(e.reason()).isEqualTo(ModelUnavailableException.Reason.TIMED_OUT));
        // 답의 머리만 보내고 본문을 끌어도 한도 안에 끊는다.
        this.delayMillis = 0;
        this.stallBodyMillis = 3000;
        long began = System.nanoTime();
        assertThatThrownBy(() -> model(null, Duration.ofMillis(300)).chat("지침", "물음"))
            .isInstanceOfSatisfying(ModelUnavailableException.class,
                    e -> assertThat(e.reason()).isEqualTo(ModelUnavailableException.Reason.TIMED_OUT));
        assertThat(Duration.ofNanos(System.nanoTime() - began)).isLessThan(Duration.ofMillis(2500));
        this.stallBodyMillis = 0;
        // 한도를 넘는 답은 다 받지 않고 읽지 못한 답으로 알린다.
        this.reply = "{\"choices\":[{\"message\":{\"content\":\"" + "가".repeat(DocumentModel.MAX_REPLY_BYTES / 3 + 10) + "\"}}]}";
        assertThatThrownBy(() -> model(null, Duration.ofSeconds(20)).chat("지침", "물음"))
            .isInstanceOfSatisfying(ModelUnavailableException.class,
                    e -> assertThat(e.reason()).isEqualTo(ModelUnavailableException.Reason.UNREADABLE));
        // 아무것도 듣지 않는 주소.
        int port = this.server.getAddress().getPort();
        this.server.stop(0);
        DocumentModel gone = new DocumentModel(new DocumentModel.Settings(URI.create("http://127.0.0.1:" + port + "/v1"), "모델", null, null,
                Duration.ofSeconds(2)));
        assertThatThrownBy(() -> gone.chat("지침", "물음")).isInstanceOfSatisfying(ModelUnavailableException.class,
                e -> assertThat(e.reason()).isEqualTo(ModelUnavailableException.Reason.UNREACHABLE));
        // 임베딩의 모델을 정하지 않았으면 부르지 않고 알린다.
        assertThatThrownBy(() -> gone.embed(List.of("글"))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 틀린_설정은_받지_않고_설정의_글에_접속_키를_싣지_않는다() {
        Duration wait = Duration.ofSeconds(5);
        assertThatThrownBy(() -> new DocumentModel.Settings(URI.create("ftp://모델/v1"), "m", null, null, wait))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DocumentModel.Settings(URI.create("/v1"), "m", null, null, wait))
            .isInstanceOf(IllegalArgumentException.class);
        // 호스트 이름에 밑줄이 있으면 읽지 못한다: 그렇다고 알린다.
        assertThatThrownBy(() -> new DocumentModel.Settings(URI.create("http://model_server:8000/v1"), "m", null, null, wait))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("밑줄");
        // 주소에 아이디와 비밀번호나 물음표 뒤의 값을 적지 못한다 (키가 주소에 실려 기록에 남는다).
        assertThatThrownBy(() -> new DocumentModel.Settings(URI.create("https://user:pw@model.example/v1"), "m", null, null, wait))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DocumentModel.Settings(URI.create("https://model.example/v1?key=x"), "m", null, null, wait))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DocumentModel.Settings(URI.create("https://model.example/v1"), "m", null, null, Duration.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
        // 머리에 실을 수 없는 글자가 든 키는 받지 않는다. 그 문구에 키를 싣지 않는다.
        for (String key : List.of("지어낸-키-7741", "made up 7741", "made-up\n7741")) {
            assertThatThrownBy(() -> new DocumentModel.Settings(URI.create("https://model.example/v1"), "m", null, key, wait))
                .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("7741");
        }
        DocumentModel.Settings settings = new DocumentModel.Settings(URI.create("https://model.example/v1"), " 대화 ", " ", "made-up-key-7741",
                wait);
        assertThat(settings.chatModel()).isEqualTo("대화");
        assertThat(settings.embeddingModel()).isNull();
        assertThat(settings.toString()).doesNotContain("7741").contains("있음");
    }
}
