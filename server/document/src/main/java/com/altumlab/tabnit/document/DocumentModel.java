package com.altumlab.tabnit.document;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 모델 자리 (기능 6-8, D2 AD-596, AD-608): AI 모델을 부르는 한 곳. <b>제품이 모델을 부르는 곳은 여기뿐이다.</b>
 *
 * <p>OpenAI 규격의 HTTP 주소 하나를 부른다 (대화: {@code /chat/completions}, 임베딩: {@code /embeddings}). 주소와 모델의
 * 이름과 접속 키는 설치 설정이다: 고객의 망 안에 둔 모델 서버와 밖의 서비스 둘 다 이 규격으로 붙는다. JDK 의 HTTP
 * 클라이언트로 부른다. <b>기본은 꺼짐이다</b>: 켜지 않은 설치는 이 클래스를 만들지 않는다.
 *
 * <p>지키는 것:
 * <ul>
 * <li>설정에 적은 주소 하나만 부른다. 다른 주소로 넘겨 보내는 답 (리다이렉트)은 따르지 않는다.
 * <li>보내는 글 (문서의 글, 물음)과 접속 키를 기록 (로그)이나 오류의 문구에 옮기지 않는다.
 * <li>모델이 답하지 않거나 읽을 수 없는 답을 주면 {@link ModelUnavailableException} 으로 알린다. 조용히 빈 답으로 바꾸지 않는다.
 * <li>대화는 온도 0 으로 청한다. 그래도 같은 글에 같은 답이 온다고 약속하지 못한다 (모델의 답이다): 모델의 답은 제안으로만
 * 저장되고 사람이 확인해야 엔진으로 넘어간다.
 * </ul>
 */
public final class DocumentModel {

    /** 모델의 답의 크기의 한도 (바이트). 넘으면 읽지 못한 답이다. */
    static final int MAX_REPLY_BYTES = 8 * 1024 * 1024;

    /**
     * 모델 자리의 설정.
     *
     * @param baseUrl OpenAI 규격의 주소 (예: {@code http://모델서버:8000/v1}). 끝의 빗금은 뗀다
     * @param chatModel 대화의 모델의 이름. 정하지 않았으면 null (대화를 부르지 못한다)
     * @param embeddingModel 임베딩의 모델의 이름. 정하지 않았으면 null (임베딩을 부르지 못한다)
     * @param apiKey 접속 키. 필요 없는 모델 서버면 null
     * @param timeout 답을 기다리는 한도
     */
    public record Settings(URI baseUrl, String chatModel, String embeddingModel, String apiKey, Duration timeout) {

        public Settings {
            Objects.requireNonNull(baseUrl, "모델의 주소는 반드시 있어야 합니다");
            Objects.requireNonNull(timeout, "기다리는 한도는 반드시 있어야 합니다");
            if (!"http".equals(baseUrl.getScheme()) && !"https".equals(baseUrl.getScheme())) {
                throw new IllegalArgumentException("모델의 주소는 http 나 https 로 시작하는 주소여야 합니다.");
            }
            if (baseUrl.getHost() == null) {
                throw new IllegalArgumentException("모델의 주소의 호스트 이름이나 포트를 읽지 못했습니다. 호스트 이름에는 영문자, 숫자, - 와 . 만"
                        + " 쓸 수 있습니다 (밑줄은 쓸 수 없습니다).");
            }
            if (baseUrl.getUserInfo() != null || baseUrl.getQuery() != null || baseUrl.getFragment() != null) {
                throw new IllegalArgumentException("모델의 주소에 아이디와 비밀번호, 물음표 뒤의 값, # 뒤의 값을 적을 수 없습니다."
                        + " 접속 키는 따로 둔 설정에 적으세요.");
            }
            if (timeout.isZero() || timeout.isNegative()) {
                throw new IllegalArgumentException("모델의 답을 기다리는 한도는 0 보다 커야 합니다.");
            }
            chatModel = blankToNull(chatModel);
            embeddingModel = blankToNull(embeddingModel);
            apiKey = blankToNull(apiKey);
            // 키는 요청의 머리에 싣는다: 거기에 실을 수 없는 글자 (빈칸, 한글, 제어 글자)가 있으면 여기서 막는다. 보낼 때
            // 걸리면 HTTP 클라이언트의 오류의 문구에 키가 그대로 실린다. 이 문구에는 키를 싣지 않는다.
            if (apiKey != null && !apiKey.chars().allMatch(c -> c > 0x20 && c < 0x7F)) {
                throw new IllegalArgumentException("모델의 접속 키에 쓸 수 없는 글자가 있습니다 (빈칸, 한글, 제어 글자). 설치 설정의 값을"
                        + " 확인하세요.");
            }
        }

        private static String blankToNull(String value) {
            return value == null || value.isBlank() ? null : value.strip();
        }

        /** 설정을 글로 적을 때 접속 키를 싣지 않는다. */
        @Override
        public String toString() {
            return "Settings[baseUrl=" + baseUrl + ", chatModel=" + chatModel + ", embeddingModel=" + embeddingModel + ", apiKey="
                    + (apiKey == null ? "없음" : "있음") + ", timeout=" + timeout + "]";
        }
    }

    private final Settings settings;

    private final HttpClient client;

    private final ObjectMapper json = new ObjectMapper();

    public DocumentModel(Settings settings) {
        this.settings = Objects.requireNonNull(settings, "모델 자리의 설정은 반드시 있어야 합니다");
        // 다른 주소로 넘겨 보내는 답은 따르지 않는다: 적은 주소 하나만 부른다.
        this.client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(settings.timeout()).build();
    }

    /** 대화의 모델의 이름. 정하지 않았으면 null. */
    public String chatModel() {
        return this.settings.chatModel();
    }

    /** 임베딩의 모델의 이름. 정하지 않았으면 null. */
    public String embeddingModel() {
        return this.settings.embeddingModel();
    }

    /**
     * 대화의 모델에게 묻는다.
     *
     * @param system 모델에게 주는 지침
     * @param user 물음
     * @return 모델의 답의 글
     * @throws IllegalStateException 대화의 모델을 정하지 않았을 때
     * @throws ModelUnavailableException 모델이 답하지 않았거나 읽을 수 없는 답을 줬을 때
     */
    public String chat(String system, String user) {
        if (this.settings.chatModel() == null) {
            throw new IllegalStateException("대화의 모델의 이름을 정하지 않았습니다 (설치 설정 tabnit.documents.model.chat-model).");
        }
        ObjectNode body = this.json.createObjectNode();
        body.put("model", this.settings.chatModel());
        body.put("temperature", 0);
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", Objects.requireNonNull(system, "지침은 반드시 있어야 합니다"));
        messages.addObject().put("role", "user").put("content", Objects.requireNonNull(user, "물음은 반드시 있어야 합니다"));
        JsonNode reply = post("/chat/completions", body);
        JsonNode content = reply.path("choices").path(0).path("message").path("content");
        if (!content.isString()) {
            throw new ModelUnavailableException(ModelUnavailableException.Reason.UNREADABLE, 200,
                    "모델의 답에 글 (choices[0].message.content)이 없습니다.", null);
        }
        return content.asString();
    }

    /**
     * 글들을 임베딩의 모델로 벡터로 바꾼다.
     *
     * @param inputs 바꿀 글들. 하나 이상
     * @return 벡터들. 준 차례 그대로다. 모두 같은 차원이다
     * @throws IllegalStateException 임베딩의 모델을 정하지 않았을 때
     * @throws ModelUnavailableException 모델이 답하지 않았거나, 수나 차원이 맞지 않는 답을 줬을 때
     */
    public List<float[]> embed(List<String> inputs) {
        if (this.settings.embeddingModel() == null) {
            throw new IllegalStateException("임베딩의 모델의 이름을 정하지 않았습니다 (설치 설정 tabnit.documents.model.embedding-model).");
        }
        if (inputs.isEmpty()) {
            throw new IllegalArgumentException("바꿀 글이 없습니다.");
        }
        ObjectNode body = this.json.createObjectNode();
        body.put("model", this.settings.embeddingModel());
        ArrayNode input = body.putArray("input");
        inputs.forEach(input::add);
        JsonNode data = post("/embeddings", body).path("data");
        if (!data.isArray() || data.size() != inputs.size()) {
            throw new ModelUnavailableException(ModelUnavailableException.Reason.UNREADABLE, 200,
                    "모델이 준 벡터의 수가 보낸 글의 수와 다릅니다.", null);
        }
        // 답의 차례는 index 가 정한다 (규격). 준 차례로 놓는다.
        float[][] vectors = new float[inputs.size()][];
        for (JsonNode one : data) {
            int index = one.path("index").asInt(-1);
            JsonNode embedding = one.path("embedding");
            if (index < 0 || index >= vectors.length || vectors[index] != null || !embedding.isArray() || embedding.isEmpty()) {
                throw new ModelUnavailableException(ModelUnavailableException.Reason.UNREADABLE, 200,
                        "모델이 준 벡터의 차례 (index)나 값이 틀렸습니다.", null);
            }
            float[] vector = new float[embedding.size()];
            for (int i = 0; i < vector.length; i++) {
                JsonNode value = embedding.get(i);
                if (!value.isNumber() || !Double.isFinite(value.asDouble(Double.NaN))) {
                    throw new ModelUnavailableException(ModelUnavailableException.Reason.UNREADABLE, 200,
                            "모델이 준 벡터에 수가 아닌 값이 있습니다.", null);
                }
                vector[i] = (float) value.asDouble();
                // 너무 큰 수는 벡터의 값 (float)으로 옮기면 무한이 된다: 읽지 못한 답이다.
                if (!Float.isFinite(vector[i])) {
                    throw new ModelUnavailableException(ModelUnavailableException.Reason.UNREADABLE, 200,
                            "모델이 준 벡터에 너무 큰 수가 있습니다.", null);
                }
            }
            vectors[index] = vector;
        }
        List<float[]> result = new ArrayList<>();
        for (float[] vector : vectors) {
            if (vector.length != vectors[0].length) {
                throw new ModelUnavailableException(ModelUnavailableException.Reason.UNREADABLE, 200,
                        "모델이 준 벡터의 차원이 서로 다릅니다.", null);
            }
            result.add(vector);
        }
        return result;
    }

    private ModelUnavailableException timedOut(Throwable cause) {
        return new ModelUnavailableException(ModelUnavailableException.Reason.TIMED_OUT, 0,
                "모델이 " + this.settings.timeout().toSeconds() + "초 안에 답하지 않았습니다.", cause);
    }

    /** 답의 본문이 한도를 넘었다. */
    private static final class TooLargeException extends IOException {

        private static final long serialVersionUID = 1L;
    }

    /** 답의 본문을 한도까지만 받는다. 넘으면 더 받지 않고 실패로 끝낸다. */
    private static final class Limited implements HttpResponse.BodySubscriber<byte[]> {

        private final int limit;

        private final ByteArrayOutputStream received = new ByteArrayOutputStream();

        private final CompletableFuture<byte[]> body = new CompletableFuture<>();

        private Flow.Subscription subscription;

        Limited(int limit) {
            this.limit = limit;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return this.body;
        }

        @Override
        public void onSubscribe(Flow.Subscription given) {
            this.subscription = given;
            given.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            for (ByteBuffer item : items) {
                if (this.received.size() + item.remaining() > this.limit) {
                    this.subscription.cancel();
                    this.body.completeExceptionally(new TooLargeException());
                    return;
                }
                byte[] bytes = new byte[item.remaining()];
                item.get(bytes);
                this.received.writeBytes(bytes);
            }
        }

        @Override
        public void onError(Throwable error) {
            this.body.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            this.body.complete(this.received.toByteArray());
        }
    }

    private JsonNode post(String path, ObjectNode body) {
        String base = this.settings.baseUrl().toString();
        URI address = URI.create((base.endsWith("/") ? base.substring(0, base.length() - 1) : base) + path);
        HttpRequest.Builder request = HttpRequest.newBuilder(address).timeout(this.settings.timeout())
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(this.json.writeValueAsString(body), StandardCharsets.UTF_8));
        if (this.settings.apiKey() != null) {
            request.header("Authorization", "Bearer " + this.settings.apiKey());
        }
        HttpResponse<byte[]> response;
        // 기다리는 한도는 답의 본문을 다 받을 때까지다 (요청의 한도는 답의 머리까지만 본다: 머리만 보내고 멈추는 모델 서버에
        // 붙들리지 않게 한다). 본문은 한도까지만 받는다.
        CompletableFuture<HttpResponse<byte[]>> pending;
        try {
            pending = this.client.sendAsync(request.build(), info -> new Limited(MAX_REPLY_BYTES));
        }
        catch (IllegalArgumentException e) {
            throw new ModelUnavailableException(ModelUnavailableException.Reason.UNREACHABLE, 0, "모델의 주소로 요청을 만들지 못했습니다.", null);
        }
        try {
            response = pending.get(this.settings.timeout().toMillis(), TimeUnit.MILLISECONDS);
        }
        catch (TimeoutException e) {
            pending.cancel(true);
            throw timedOut(e);
        }
        catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof HttpTimeoutException) {
                throw timedOut(cause);
            }
            if (cause instanceof TooLargeException) {
                throw new ModelUnavailableException(ModelUnavailableException.Reason.UNREADABLE, 0, "모델의 답이 너무 큽니다.", null);
            }
            // 까닭의 글에 주소의 뒤 (경로)나 보낸 글이 섞이지 않게 예외의 종류만 적는다.
            throw new ModelUnavailableException(ModelUnavailableException.Reason.UNREACHABLE, 0,
                    "모델의 주소에 닿지 못했습니다 (" + (cause == null ? e : cause).getClass().getSimpleName() + ").", cause);
        }
        catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new ModelUnavailableException(ModelUnavailableException.Reason.TIMED_OUT, 0, "모델의 답을 기다리다 멈췄습니다.", e);
        }
        if (response.statusCode() / 100 != 2) {
            // 모델 서버가 준 본문은 싣지 않는다 (보낸 글이 되돌아와 있을 수 있다).
            throw new ModelUnavailableException(ModelUnavailableException.Reason.REFUSED, response.statusCode(),
                    "모델 서버가 HTTP " + response.statusCode() + " 로 답했습니다.", null);
        }
        try {
            JsonNode parsed = this.json.readTree(response.body());
            if (parsed == null || !parsed.isObject()) {
                throw new ModelUnavailableException(ModelUnavailableException.Reason.UNREADABLE, response.statusCode(),
                        "모델의 답이 JSON 의 묶음이 아닙니다.", null);
            }
            return parsed;
        }
        catch (JacksonException e) {
            throw new ModelUnavailableException(ModelUnavailableException.Reason.UNREADABLE, response.statusCode(),
                    "모델의 답을 JSON 으로 읽지 못했습니다.", null);
        }
    }
}
