package com.altumlab.tabnit.connect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * C-25 수용 기준: REST API 의 주소 하나가 답한 것을 읽는다. 답을 고치지 않는다: 그 바이트가 판의 원본이 된다 (D2 AD-493,
 * D7 "소스에서 읽어 오기"). 읽은 것을 판으로 넣는 일은 api 가 한다.
 *
 * <p>Pack 과 무관한 일반 시험이다: 빈 답, 한도의 경계, 실패의 경우. 밖의 REST API 는 이 시험이 띄운 작은 HTTP 서버다.
 * 인터넷을 부르지 않는다. 답과 접속 키는 지어낸 것이다.
 */
class DocumentCollectorTest {

    private static final String TOKEN = "made-up-access-key-25";

    private static final byte[] ROWS = "[\n  {\"code\": \"A-01\", \"label\": \"첫째\"},\n  {\"code\": \"B-02\", \"label\": \"둘째\"}\n]\n"
        .getBytes(StandardCharsets.UTF_8);

    private static HttpServer api;

    private static final AtomicReference<String> AUTHORIZATION = new AtomicReference<>();

    @BeforeAll
    static void startApi() throws IOException {
        api = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        api.createContext("/rows", exchange -> {
            AUTHORIZATION.set(exchange.getRequestHeaders().getFirst("Authorization"));
            boolean allowed = ("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = allowed ? ROWS : "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(allowed ? 200 : 401, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        api.createContext("/open", exchange -> {
            exchange.sendResponseHeaders(200, ROWS.length);
            exchange.getResponseBody().write(ROWS);
            exchange.close();
        });
        api.createContext("/empty", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        // 정한 크기의 답: /sized/1000 은 천 바이트를 답한다.
        api.createContext("/sized", exchange -> {
            int size = Integer.parseInt(exchange.getRequestURI().getPath().substring("/sized/".length()));
            exchange.sendResponseHeaders(200, size);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write(new byte[size]);
            }
        });
        api.createContext("/moved", exchange -> {
            exchange.getResponseHeaders().add("Location", "/open");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        api.createContext("/broken", exchange -> {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        // 첫머리는 바로 주고 본문을 조금씩 끝없이 흘린다: 답 하나를 기다리는 제한에는 걸리지 않는다.
        api.createContext("/dripping", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream body = exchange.getResponseBody()) {
                for (int i = 0; i < 400; i++) {
                    body.write("{\"code\":\"A\"},".getBytes(StandardCharsets.UTF_8));
                    body.flush();
                    Thread.sleep(50);
                }
            }
            catch (IOException | InterruptedException e) {
                // 받는 쪽이 끊었다: 시험이 바라는 것이다.
            }
        });
        api.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        api.start();
    }

    @AfterAll
    static void stopApi() {
        api.stop(0);
    }

    private static String target() {
        return "http://127.0.0.1:" + api.getAddress().getPort();
    }

    private static TableCollector collector(long maxBytes, Duration readTimeout, int maxConcurrent) {
        return new TableCollector(name -> switch (name) {
            case "EXT_API" -> Optional.of(new SourceSecret(TOKEN, target()));
            case "EXT_API_WRONG" -> Optional.of(new SourceSecret("wrong-made-up-key-25", target()));
            case "EXT_ROWS_ONLY" -> Optional.of(new SourceSecret(TOKEN, target() + "/rows"));
            case "EXT_ELSEWHERE" -> Optional.of(new SourceSecret(TOKEN, "https://127.0.0.1:" + api.getAddress().getPort()));
            default -> Optional.empty();
        }, Duration.ofSeconds(3), 1000, maxBytes, readTimeout, maxConcurrent);
    }

    private final TableCollector collector = collector(1_000_000, Duration.ofSeconds(10), 2);

    private static SourceDefinition rest(String path, String secretName) {
        return SourceDefinition.restApi("c25-pack", "rest", target() + path, secretName, "in");
    }

    /** 답을 그대로 받는다. (형을 적어 준다: 같음을 보는 식 안에서는 컴파일러가 스스로 정하지 못한다.) */
    private static byte[] read(TableCollector with, SourceDefinition definition) {
        return with.<byte[]>collectDocument(definition, body -> body);
    }

    private CollectionRejectedException rejected(TableCollector with, SourceDefinition definition) {
        return catchThrowableOfType(CollectionRejectedException.class, () -> with.collectDocument(definition, body -> body));
    }

    @Test
    void 주소가_답한_바이트를_한_글자도_고치지_않고_준다() {
        byte[] first = read(this.collector, rest("/rows", "EXT_API"));
        byte[] second = read(this.collector, rest("/rows", "EXT_API"));

        assertThat(first).isEqualTo(ROWS);
        assertThat(second).isEqualTo(first);
        assertThat(AUTHORIZATION.get()).isEqualTo("Bearer " + TOKEN);
        // 비밀 값의 이름이 없는 소스는 머리말 없이 부른다.
        assertThat(read(this.collector, rest("/open", null))).isEqualTo(ROWS);
    }

    @Test
    void 빈_답은_빈_바이트다() {
        assertThat(read(this.collector, rest("/empty", null))).isEmpty();
    }

    @Test
    void 크기의_한도와_같은_답은_읽고_한_바이트라도_넘으면_일부만_읽지_않고_거부한다() {
        TableCollector small = collector(1000, Duration.ofSeconds(10), 2);

        assertThat(read(small, rest("/sized/1000", null))).hasSize(1000);
        CollectionRejectedException tooLarge = rejected(small, rest("/sized/1001", null));
        assertThat(tooLarge.code()).isEqualTo("TOO_LARGE");
        assertThat(rejected(small, rest("/sized/500000", null)).code()).isEqualTo("TOO_LARGE");
    }

    @Test
    void 읽지_못하면_연결_테스트와_같은_코드로_까닭을_알린다() throws IOException {
        assertThat(rejected(this.collector, rest("/rows", "EXT_API_WRONG")).code()).isEqualTo("AUTH_FAILED");
        assertThat(rejected(this.collector, rest("/rows", null)).code()).isEqualTo("AUTH_FAILED");
        assertThat(rejected(this.collector, rest("/no-such-path", null)).code()).isEqualTo("NOT_FOUND");
        assertThat(rejected(this.collector, rest("/broken", null)).code()).isEqualTo("FAILED");
        // 다른 주소로 옮기라는 답은 따라가지 않는다.
        assertThat(rejected(this.collector, rest("/moved", null)).code()).isEqualTo("FAILED");
        assertThat(rejected(this.collector, rest("/rows", "NOT_CONFIGURED")).code()).isEqualTo("SECRET_MISSING");
        int closed;
        try (ServerSocket socket = new ServerSocket(0)) {
            closed = socket.getLocalPort();
        }
        assertThat(rejected(this.collector, SourceDefinition.restApi("c25-pack", "rest", "http://127.0.0.1:" + closed + "/rows", null, "in"))
            .code()).isEqualTo("UNREACHABLE");
        // 문구에 비밀 값이 없다.
        assertThat(rejected(this.collector, rest("/rows", "EXT_API_WRONG")).getMessage()).doesNotContain("wrong-made-up-key-25");
    }

    @Test
    void 다른_곳에_묶인_접속_키는_보내지_않는다() {
        AUTHORIZATION.set("아직-부르지-않았다");

        assertThat(rejected(this.collector, rest("/rows", "EXT_ELSEWHERE")).code()).isEqualTo("SECRET_NOT_ALLOWED");
        assertThat(AUTHORIZATION.get()).isEqualTo("아직-부르지-않았다");
        // 경로에 묶인 접속 키로는 그 호스트의 다른 경로를 읽어 오지 못한다 (AD-493 의 (사)).
        assertThat(rejected(this.collector, rest("/open", "EXT_ROWS_ONLY")).code()).isEqualTo("SECRET_NOT_ALLOWED");
        assertThat(rejected(this.collector, rest("/rows/../open", "EXT_ROWS_ONLY")).code()).isEqualTo("SECRET_NOT_ALLOWED");
        assertThat(read(this.collector, rest("/rows", "EXT_ROWS_ONLY"))).isEqualTo(ROWS);
    }

    @Test
    void 본문을_조금씩_흘려_주는_주소도_전체_제한_시간에_이쪽에서_끊는다() {
        TableCollector quick = collector(1_000_000, Duration.ofSeconds(2), 1);
        long started = System.nanoTime();

        CollectionRejectedException timedOut = rejected(quick, rest("/dripping", null));

        // 다 받으려면 스무 초가 걸린다. 두 초의 마감에 그만둔다.
        assertThat(timedOut.code()).isEqualTo("TIMEOUT");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(8));
        // 자리를 놓았다.
        assertThat(read(quick, rest("/open", null))).isEqualTo(ROWS);
    }

    @Test
    void 읽은_답으로_하는_일이_끝날_때까지_자리를_쥐고_표를_읽는_것과_자리를_함께_쓴다() {
        TableCollector one = collector(1_000_000, Duration.ofSeconds(10), 1);

        String inside = one.collectDocument(rest("/open", null),
                body -> catchThrowableOfType(CollectionRejectedException.class, () -> one.collectDocument(rest("/open", null), again -> again))
                    .code());

        assertThat(inside).isEqualTo("BUSY");
        assertThat(read(one, rest("/open", null))).isEqualTo(ROWS);
    }

    @Test
    void 데이터베이스의_소스와_틀린_정의는_이_길로_읽지_않는다() {
        SourceDefinition database = SourceDefinition.database("c25-pack", "db", DatabaseKind.POSTGRESQL, "127.0.0.1", 5432, "erp", "items",
                "reader", null, "in");

        assertThat(rejected(this.collector, database).code()).isEqualTo("UNSUPPORTED_SOURCE_KIND");
        assertThat(rejected(this.collector, SourceDefinition.restApi("c25-pack", "rest", "file:///etc/hosts", null, "in")).code())
            .isEqualTo("INVALID_SOURCE");
        // 표를 읽는 길은 REST API 의 소스를 받지 않는다.
        assertThat(catchThrowableOfType(CollectionRejectedException.class, () -> this.collector.collect(rest("/open", null))).code())
            .isEqualTo("UNSUPPORTED_SOURCE_KIND");
    }
}
