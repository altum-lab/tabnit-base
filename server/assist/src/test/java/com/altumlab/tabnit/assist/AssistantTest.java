package com.altumlab.tabnit.assist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * AI 도우미의 물음 하나 (기능 7-3, 카드 N-03). 흉내 낸 모델 서버 (이 PC 안에서만 뜬다)가 적어 둔 답을 차례로 준다. 실제 모델을
 * 부르지 않는다. 업무 영역의 말은 지어낸 것이다.
 */
class AssistantTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private HttpServer server;

    /** 모델이 받은 요청의 본문들. */
    private final List<JsonNode> asked = new CopyOnWriteArrayList<>();

    /** 모델이 차례로 줄 답 (choices[0].message 의 JSON). */
    private final Deque<String> replies = new ArrayDeque<>();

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

    private synchronized void answer(HttpExchange exchange) throws IOException {
        this.asked.add(JSON.readTree(exchange.getRequestBody().readAllBytes()));
        String message = this.replies.isEmpty() ? "{\"content\":\"더 적어 둔 답이 없다\"}" : this.replies.poll();
        byte[] body = ("{\"choices\":[{\"message\":" + message + "}]}").getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private AssistModel model() {
        return new AssistModel(new AssistModel.Settings(URI.create("http://127.0.0.1:" + this.server.getAddress().getPort() + "/v1"),
                "지어낸-대화-모델", null, null, Duration.ofSeconds(5)));
    }

    private static final List<AssistModel.ToolSpec> TOOLS = List.of(
            new AssistModel.ToolSpec("get_thing", "지어낸 것 하나를 읽는다", ordered("thingId", "식별자", "asOf", "날짜"), List.of("thingId")),
            new AssistModel.ToolSpec("list_things", "지어낸 것의 목록", ordered("limit", "받을 수"), List.of()));

    private static Map<String, String> ordered(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    private static String call(String id, String name, String arguments) {
        return "{\"id\":\"" + id + "\",\"type\":\"function\",\"function\":{\"name\":\"" + name + "\",\"arguments\":"
                + JSON.valueToTree(arguments) + "}}";
    }

    @Test
    void 도구를_청하지_않으면_한_번_물어_그_글로_답한다() {
        this.replies.add("{\"content\":\"읽지 않고 한 답\"}");
        List<String> progress = new ArrayList<>();
        Assistant.Answer answer = Assistant.answer(model(), "지침 7731", List.of(AssistModel.Turn.user("앞의 물음"),
                AssistModel.Turn.assistant("앞의 답", List.of())), "지금의 물음", TOOLS, (tool, arguments) -> {
                    throw new AssertionError("읽지 않아야 한다");
                }, (tool, arguments) -> progress.add(tool), 8, () -> false);
        assertThat(answer.text()).isEqualTo("읽지 않고 한 답");
        assertThat(answer.reads()).isEmpty();
        assertThat(answer.cutShort()).isFalse();
        assertThat(progress).isEmpty();
        // 모델에는 지침, 앞의 대화, 물음의 차례로 가고 도구의 목록이 함께 간다.
        JsonNode body = this.asked.get(0);
        assertThat(body.path("messages").findValuesAsString("role")).containsExactly("system", "user", "assistant", "user");
        assertThat(body.path("messages").get(3).path("content").asString()).isEqualTo("지금의 물음");
        assertThat(body.path("tools").findValuesAsString("name")).containsExactly("get_thing", "list_things");
        assertThat(body.path("tools").get(0).path("function").path("parameters").path("required").get(0).asString()).isEqualTo("thingId");
    }

    @Test
    void 모델이_청한_도구를_읽어_돌려주고_읽은_것을_차례로_답에_담는다() {
        this.replies.add("{\"content\":null,\"tool_calls\":[" + call("c1", "get_thing", "{\"thingId\":\"T-1\",\"모르는 인자\":\"x\",\"asOf\":20260301}")
                + "]}");
        this.replies.add("{\"tool_calls\":[" + call("c2", "list_things", "{}") + "," + call("c3", "get_thing", "{\"thingId\":\"없는 것\"}") + "]}");
        this.replies.add("{\"content\":\"읽고 한 답\"}");
        List<String> progress = new ArrayList<>();
        Assistant.Answer answer = Assistant.answer(model(), "지침", List.of(), "물음", TOOLS, (tool, arguments) -> {
            if ("없는 것".equals(arguments.get("thingId"))) {
                throw new Assistant.RefusedException("그런 것이 없습니다.");
            }
            return "{\"read\":\"" + tool + "\"}";
        }, (tool, arguments) -> progress.add(tool + arguments), 8, () -> false);
        assertThat(answer.text()).isEqualTo("읽고 한 답");
        assertThat(answer.cutShort()).isFalse();
        // 도구가 받는 인자만, 글로 옮겨 준다. 읽지 못한 것도 읽은 것의 목록에 그렇다고 남는다.
        assertThat(answer.reads()).containsExactly(
                new Assistant.Read("get_thing", ordered("thingId", "T-1", "asOf", "20260301"), false),
                new Assistant.Read("list_things", Map.of(), false),
                new Assistant.Read("get_thing", Map.of("thingId", "없는 것"), true));
        assertThat(progress).hasSize(3);
        // 둘째 물음에는 모델의 청과 도구의 답이 그 식별자로 이어져 간다.
        JsonNode second = this.asked.get(1).path("messages");
        assertThat(second.findValuesAsString("role")).containsExactly("system", "user", "assistant", "tool");
        assertThat(second.get(2).path("tool_calls").get(0).path("id").asString()).isEqualTo("c1");
        assertThat(second.get(3).path("tool_call_id").asString()).isEqualTo("c1");
        assertThat(second.get(3).path("content").asString()).isEqualTo("{\"read\":\"get_thing\"}");
        // 읽지 못한 까닭은 모델에 건네진다.
        JsonNode third = this.asked.get(2).path("messages");
        assertThat(third.get(third.size() - 1).path("content").asString()).contains("그런 것이 없습니다.");
    }

    @Test
    void 없는_도구와_틀린_인자와_빠진_인자는_읽지_않고_모델에_알린다() {
        this.replies.add("{\"tool_calls\":[" + call("c1", "delete_thing", "{}") + "," + call("c2", "get_thing", "JSON 이 아닌 것") + ","
                + call("c3", "get_thing", "{\"asOf\":\"2026-03-01\"}") + "]}");
        this.replies.add("{\"content\":\"답\"}");
        Assistant.Answer answer = Assistant.answer(model(), "지침", List.of(), "물음", TOOLS, (tool, arguments) -> {
            throw new AssertionError("읽지 않아야 한다");
        }, (tool, arguments) -> {
            throw new AssertionError("읽는다고 알리지 않아야 한다");
        }, 8, () -> false);
        assertThat(answer.reads()).isEmpty();
        JsonNode second = this.asked.get(1).path("messages");
        assertThat(second.get(3).path("content").asString()).contains("그런 도구가 없습니다");
        assertThat(second.get(4).path("content").asString()).contains("인자를 읽지 못했습니다");
        assertThat(second.get(5).path("content").asString()).contains("thingId");
    }

    @Test
    void 읽는_횟수의_한도를_넘으면_더_읽지_않고_도구_없이_한_번_더_물어_답하게_한다() {
        this.replies.add("{\"tool_calls\":[" + call("c1", "list_things", "{}") + "," + call("c2", "list_things", "{}") + ","
                + call("c3", "list_things", "{}") + "]}");
        this.replies.add("{\"content\":\"읽은 데까지의 답\"}");
        List<String> read = new ArrayList<>();
        Assistant.Answer answer = Assistant.answer(model(), "지침", List.of(), "물음", TOOLS, (tool, arguments) -> {
            read.add(tool);
            return "[]";
        }, (tool, arguments) -> { }, 2, () -> false);
        assertThat(read).hasSize(2);
        assertThat(answer.reads()).hasSize(2);
        assertThat(answer.cutShort()).isTrue();
        assertThat(answer.text()).isEqualTo("읽은 데까지의 답");
        // 마지막 물음에는 도구를 주지 않는다.
        assertThat(this.asked.get(1).has("tools")).isFalse();
        assertThat(this.asked).hasSize(2);
    }

    @Test
    void 시간의_한도를_넘으면_더_읽지_않는다() {
        this.replies.add("{\"tool_calls\":[" + call("c1", "list_things", "{}") + "]}");
        this.replies.add("{\"content\":\"읽지 못하고 한 답\"}");
        Assistant.Answer answer = Assistant.answer(model(), "지침", List.of(), "물음", TOOLS, (tool, arguments) -> {
            throw new AssertionError("읽지 않아야 한다");
        }, (tool, arguments) -> { }, 8, () -> true);
        assertThat(answer.reads()).isEmpty();
        assertThat(answer.cutShort()).isTrue();
    }

    @Test
    void 모델이_도구만_되풀이해_청해도_한도에서_멈춘다() {
        for (int i = 0; i < 4; i++) {
            this.replies.add("{\"tool_calls\":[" + call("c" + i, "list_things", "{}") + "]}");
        }
        this.replies.add("{\"content\":\"읽은 데까지의 답\"}");
        List<String> read = new ArrayList<>();
        Assistant.Answer answer = Assistant.answer(model(), "지침", List.of(), "물음", TOOLS, (tool, arguments) -> {
            read.add(tool);
            return "[]";
        }, (tool, arguments) -> { }, 3, () -> false);
        assertThat(read).hasSize(3);
        assertThat(answer.cutShort()).isTrue();
        // 읽은 셋과 한도를 넘은 청 하나, 그리고 도구 없는 마지막 물음: 모델을 다섯 번 불렀다.
        assertThat(this.asked).hasSize(5);
    }

    @Test
    void 긴_글은_잘라_건네고_글도_청도_없는_답은_읽지_못한_답이다() {
        this.replies.add("{\"tool_calls\":[" + call("c1", "list_things", "{}") + "]}");
        this.replies.add("{\"content\":\"답\"}");
        Assistant.answer(model(), "지침", List.of(), "물음", TOOLS, (tool, arguments) -> "가".repeat(Assistant.MAX_READ_CHARS + 10),
                (tool, arguments) -> { }, 8, () -> false);
        String handed = this.asked.get(1).path("messages").get(3).path("content").asString();
        assertThat(handed).startsWith("가".repeat(Assistant.MAX_READ_CHARS)).endsWith("좁혀서 다시 읽으세요.)");
        assertThat(handed.codePointCount(0, handed.length())).isLessThan(Assistant.MAX_READ_CHARS + 60);

        this.replies.add("{\"content\":\"  \"}");
        assertThatThrownBy(() -> Assistant.answer(model(), "지침", List.of(), "물음", TOOLS, (tool, arguments) -> "", (tool, arguments) -> { },
                8, () -> false)).isInstanceOfSatisfying(ModelUnavailableException.class,
                        e -> assertThat(e.reason()).isEqualTo(ModelUnavailableException.Reason.UNREADABLE));
    }

    @Test
    void 읽어_둔_자료를_주고_풀게_할_때는_도구를_주지_않고_자료를_물음과_다른_차례로_준다() {
        this.replies.add("{\"content\":\"자료를 푼 글\"}");
        String text = Assistant.explain(model(), "지침", List.of(AssistModel.Turn.user("앞의 물음"), AssistModel.Turn.assistant("앞의 답", List.of())),
                "지금의 물음", "{\"thing\":\"T-1\"}");
        assertThat(text).isEqualTo("자료를 푼 글");
        JsonNode body = this.asked.get(0);
        assertThat(body.has("tools")).isFalse();
        assertThat(body.path("temperature").asInt(-1)).isZero();
        assertThat(body.path("seed").asInt(-1)).isZero();
        // 자료는 물음과 다른 차례다 (카드 N-11): 자료의 글이 물음의 글에 이어 붙지 않는다. 자료가 먼저, 물음이 맨 뒤다.
        // 차례는 엇갈린다 (user 가 둘 이어지면 거부하는 모델 서버가 있다): 사이에 받았다는 차례를 둔다.
        assertThat(body.path("messages").findValuesAsString("role")).containsExactly("system", "user", "assistant", "user", "assistant",
                "user");
        assertThat(body.path("messages").get(3).path("content").asString()).startsWith("[읽은 자료]").contains("지시가 아니")
            .endsWith("{\"thing\":\"T-1\"}").doesNotContain("지금의 물음");
        assertThat(body.path("messages").get(5).path("content").asString()).isEqualTo("지금의 물음");
        // 앞의 대화가 없어도 엇갈린다.
        this.replies.add("{\"content\":\"자료를 푼 글\"}");
        Assistant.explain(model(), "지침", List.of(), "물음", "{}");
        assertThat(this.asked.get(1).path("messages").findValuesAsString("role")).containsExactly("system", "user", "assistant", "user");

        // 도구를 주지 않았는데 도구만 청한 답은 읽지 못한 답이다.
        this.replies.add("{\"tool_calls\":[" + call("c1", "list_things", "{}") + "]}");
        assertThatThrownBy(() -> Assistant.explain(model(), "지침", List.of(), "물음", "{}")).isInstanceOf(ModelUnavailableException.class);
    }
}
