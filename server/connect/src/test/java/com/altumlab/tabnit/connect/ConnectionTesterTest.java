package com.altumlab.tabnit.connect;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * C-23 수용 기준: 등록한 소스의 연결을 시험한다. 실패하면 까닭을 알린다. 늘 성공하는 시험이 아니다: 실패의 경우를 시험한다
 * (D2 AD-489, D7 "소스").
 *
 * <p>밖의 데이터베이스는 시험의 PostgreSQL 컨테이너이고, 밖의 REST API 는 이 시험이 띄운 작은 HTTP 서버다. 인터넷을 부르지
 * 않는다. 비밀 값은 지어낸 것이다.
 */
class ConnectionTesterTest {

    private static final String TOKEN = "made-up-access-key-23";

    private static HttpServer api;

    /** 마지막 요청의 Authorization 머리말. */
    private static final AtomicReference<String> AUTHORIZATION = new AtomicReference<>();

    /** 밖의 데이터베이스 (시험의 컨테이너)와 밖의 REST API (이 시험의 HTTP 서버)가 붙는 곳. */
    private static final String DB_TARGET = "postgresql://" + ConnectTestDatabase.host() + ":" + ConnectTestDatabase.port();

    private final String apiTarget = "http://127.0.0.1:" + api.getAddress().getPort();

    /** 설치 설정의 비밀 값과 그것을 보낼 수 있는 곳. */
    private final Map<String, SourceSecret> secrets = Map.of("EXT_DB", new SourceSecret(ConnectTestDatabase.password(), DB_TARGET),
            "EXT_DB_WRONG", new SourceSecret("wrong-made-up-password-23", DB_TARGET), "EXT_API",
            new SourceSecret(TOKEN, this.apiTarget), "EXT_API_WRONG", new SourceSecret("wrong-made-up-password-23", this.apiTarget),
            "EXT_API_KOREAN", new SourceSecret("머리말에-실을-수-없는-값-23", this.apiTarget), "EXT_ELSEWHERE",
            new SourceSecret(TOKEN, "https://other.example.invalid"), "EXT_UNBOUND", new SourceSecret(TOKEN, null));

    /** 붙는 곳이 시험마다 다른 소스의 비밀 값: 어느 곳이든 그 소스가 붙는 곳에 묶인 것으로 준다. */
    private static ConnectionTester boundTo(SourceDefinition definition, String value) {
        return new ConnectionTester(name -> Optional.of(new SourceSecret(value, ConnectionTester.targetOf(definition))),
                Duration.ofSeconds(3));
    }

    private final ConnectionTester tester = new ConnectionTester(name -> Optional.ofNullable(this.secrets.get(name)),
            Duration.ofSeconds(3));

    @BeforeAll
    static void startApi() throws IOException {
        api = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        api.createContext("/rows", exchange -> {
            AUTHORIZATION.set(exchange.getRequestHeaders().getFirst("Authorization"));
            boolean allowed = ("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = (allowed ? "[{\"code\":\"A\"}]" : "{}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(allowed ? 200 : 401, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        api.createContext("/open", exchange -> {
            AUTHORIZATION.set(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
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
        // 머리말은 바로 주고 본문은 끝나지 않는다 (표 전체를 흘려 주는 주소처럼).
        api.createContext("/endless", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (java.io.OutputStream body = exchange.getResponseBody()) {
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
        api.createContext("/slow", exchange -> {
            try {
                Thread.sleep(6000);
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        api.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        api.start();
    }

    @AfterAll
    static void stopApi() {
        api.stop(0);
    }

    private static String url(String path) {
        return "http://127.0.0.1:" + api.getAddress().getPort() + path;
    }

    private static SourceDefinition rest(String path, String secretName) {
        return SourceDefinition.restApi("ct-pack", "rest", url(path), secretName, "in");
    }

    private static SourceDefinition database(String host, int port, String database, String table, String username, String secretName) {
        return SourceDefinition.database("ct-pack", "db", DatabaseKind.POSTGRESQL, host, port, database, table, username, secretName,
                "in");
    }

    private static SourceDefinition database(String table, String username, String secretName) {
        return database(ConnectTestDatabase.host(), ConnectTestDatabase.port(), ConnectTestDatabase.database(), table, username,
                secretName);
    }

    /** 아무도 듣지 않는 포트. 열었다 닫아 얻는다. */
    private static int closedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    // ── 데이터베이스 ─────────────────────────────────────────────────────────────

    @Test
    void 데이터베이스에_로그인해_표를_읽을_수_있으면_성공이다() {
        ConnectionTestResult result = this.tester.test(database("connect_source", ConnectTestDatabase.username(), "EXT_DB"));

        assertThat(result.ok()).as(result.message()).isTrue();
        assertThat(result.code()).isEqualTo("OK");
        // 스키마의 이름을 붙여 적어도 된다.
        assertThat(this.tester.test(database("public.connect_source", ConnectTestDatabase.username(), "EXT_DB")).ok()).isTrue();
    }

    @Test
    void 설치_설정이_TLS_를_요구하면_TLS_를_받지_않는_데이터베이스에는_붙지_않고_비밀번호를_보내지_않는다() {
        // 시험의 데이터베이스는 TLS 를 받지 않는다. 요구하지 않으면 (앞과 같다) 붙고, 요구하면 붙지 않는다 (D2 AD-590).
        java.util.function.Function<DatabaseTls, ConnectionTester> with = tls -> new ConnectionTester(
                name -> Optional.ofNullable(this.secrets.get(name)), Duration.ofSeconds(3), tls);
        SourceDefinition source = database("connect_source", ConnectTestDatabase.username(), "EXT_DB");
        assertThat(with.apply(new DatabaseTls("disable", null, false)).test(source).ok()).isTrue();
        assertThat(with.apply(DatabaseTls.NONE).test(source).ok()).isTrue();
        for (String mode : new String[] { "require", "verify-full" }) {
            ConnectionTestResult refused = with.apply(new DatabaseTls(mode, null, false)).test(source);
            assertThat(refused.ok()).as(mode).isFalse();
            // 로그인의 실패와 가려 알린다: 고칠 곳은 비밀 값이 아니라 TLS 다.
            assertThat(refused.code()).as(mode).isEqualTo("FAILED");
            assertThat(refused.message()).as(mode).contains("TLS");
            assertThat(refused.message()).doesNotContain(ConnectTestDatabase.password());
        }
        // 틀린 설정은 무엇이 틀렸는지 알린다. 빈 글자는 정하지 않은 것이다.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new DatabaseTls("강제", null, false))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("verify-full");
        assertThat(new DatabaseTls(" ", " ", false)).isEqualTo(DatabaseTls.NONE);
    }

    @Test
    void 비밀번호가_틀리면_인증_실패이고_문구에_비밀_값이_없다() {
        ConnectionTestResult result = this.tester.test(database("connect_source", ConnectTestDatabase.username(), "EXT_DB_WRONG"));

        assertThat(result.ok()).isFalse();
        assertThat(result.code()).isEqualTo("AUTH_FAILED");
        assertThat(result.message()).isNotBlank().doesNotContain("wrong-made-up-password-23").doesNotContain(ConnectTestDatabase.password());
    }

    @Test
    void 없는_표와_없는_데이터베이스는_찾지_못함이다() {
        ConnectionTestResult table = this.tester.test(database("no_such_table_23", ConnectTestDatabase.username(), "EXT_DB"));
        ConnectionTestResult database = this.tester.test(database(ConnectTestDatabase.host(), ConnectTestDatabase.port(),
                "no_such_database_23", "connect_source", ConnectTestDatabase.username(), "EXT_DB"));

        assertThat(table.ok()).isFalse();
        assertThat(table.code()).isEqualTo("NOT_FOUND");
        assertThat(table.message()).contains("no_such_table_23");
        assertThat(database.ok()).isFalse();
        assertThat(database.code()).isEqualTo("NOT_FOUND");
    }

    @Test
    void 닿지_않는_데이터베이스는_닿지_않음이다() throws IOException {
        SourceDefinition definition = database("127.0.0.1", closedPort(), "erp", "items", ConnectTestDatabase.username(), "EXT_DB");

        ConnectionTestResult result = boundTo(definition, ConnectTestDatabase.password()).test(definition);

        assertThat(result.ok()).isFalse();
        assertThat(result.code()).isEqualTo("UNREACHABLE");
    }

    @Test
    void 적어_둔_이름의_비밀_값이_설치_설정에_없으면_붙어_보지_않고_알린다() throws IOException {
        // 닿지 않는 주소다: 붙어 봤다면 UNREACHABLE 이었을 것이다.
        ConnectionTestResult result = this.tester
            .test(database("127.0.0.1", closedPort(), "erp", "items", ConnectTestDatabase.username(), "NOT_CONFIGURED"));

        assertThat(result.ok()).isFalse();
        assertThat(result.code()).isEqualTo("SECRET_MISSING");
        assertThat(result.message()).contains("NOT_CONFIGURED");
    }

    // ── REST API ───────────────────────────────────────────────────────────────

    @Test
    void REST_API_가_2xx_로_답하면_성공이고_접속_키를_Bearer_로_보낸다() {
        ConnectionTestResult result = this.tester.test(rest("/rows", "EXT_API"));

        assertThat(result.ok()).as(result.message()).isTrue();
        assertThat(result.code()).isEqualTo("OK");
        // 비밀 값의 이름이 없는 소스는 머리말 없이 부른다.
        assertThat(this.tester.test(rest("/open", null)).ok()).isTrue();
        assertThat(AUTHORIZATION.get()).isNull();
    }

    @Test
    void 접속_키가_틀리거나_없으면_인증_실패다() {
        ConnectionTestResult wrong = this.tester.test(rest("/rows", "EXT_API_WRONG"));
        ConnectionTestResult none = this.tester.test(rest("/rows", null));

        assertThat(wrong.code()).isEqualTo("AUTH_FAILED");
        assertThat(wrong.message()).doesNotContain("wrong-made-up-password-23");
        assertThat(none.code()).isEqualTo("AUTH_FAILED");
        assertThat(none.ok()).isFalse();
        // 머리말에 실을 수 없는 글자가 든 값은 보내지 않고 알린다. 값은 문구에 없다.
        ConnectionTestResult unsendable = this.tester.test(rest("/rows", "EXT_API_KOREAN"));
        assertThat(unsendable.code()).isEqualTo("SECRET_INVALID");
        assertThat(unsendable.message()).contains("EXT_API_KOREAN").doesNotContain("머리말에-실을-수-없는-값-23");
    }

    @Test
    void 없는_주소는_찾지_못함이고_서버의_오류는_실패다() {
        assertThat(this.tester.test(rest("/no-such-path", null)).code()).isEqualTo("NOT_FOUND");
        ConnectionTestResult broken = this.tester.test(rest("/broken", null));
        assertThat(broken.code()).isEqualTo("FAILED");
        assertThat(broken.message()).contains("500");
    }

    @Test
    void 다른_주소로_옮기라는_답은_따라가지_않고_실패로_알린다() {
        ConnectionTestResult moved = this.tester.test(rest("/moved", null));

        assertThat(moved.ok()).isFalse();
        assertThat(moved.code()).isEqualTo("FAILED");
        assertThat(moved.message()).contains("302");
    }

    @Test
    void 닿지_않는_주소는_닿지_않음이고_늦는_답은_시간_초과다() throws IOException {
        ConnectionTestResult closed = this.tester
            .test(SourceDefinition.restApi("ct-pack", "rest", "http://127.0.0.1:" + closedPort() + "/rows", null, "in"));
        ConnectionTestResult slow = this.tester.test(rest("/slow", null));

        assertThat(closed.code()).isEqualTo("UNREACHABLE");
        assertThat(slow.code()).isEqualTo("TIMEOUT");
        assertThat(slow.ok()).isFalse();
    }

    @Test
    void 본문이_끝나지_않는_답도_첫머리만_보고_기다리지_않는다() {
        long started = System.nanoTime();

        ConnectionTestResult result = this.tester.test(rest("/endless", null));

        assertThat(result.ok()).as(result.message()).isTrue();
        // 본문은 스무 초 동안 흐른다. 읽어 오지 않으므로 그 전에 끝난다.
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void 비밀번호가_필요한_데이터베이스에_비밀_값_없이_붙으면_닿지_않음이_아니라_인증_실패다() {
        ConnectionTestResult result = this.tester.test(database("connect_source", ConnectTestDatabase.username(), null));

        assertThat(result.ok()).isFalse();
        assertThat(result.code()).isEqualTo("AUTH_FAILED");
    }

    @Test
    void 붙기는_하지만_답하지_않는_데이터베이스는_닿지_않음이_아니라_시간_초과이고_두_번_돌려도_같다() throws IOException {
        // 붙는 것은 받고 아무 말도 하지 않는 서버.
        try (ServerSocket silent = new ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))) {
            SourceDefinition definition = database("127.0.0.1", silent.getLocalPort(), "erp", "items", "reader", "EXT_DB");
            ConnectionTester bound = boundTo(definition, ConnectTestDatabase.password());

            ConnectionTestResult first = bound.test(definition);
            ConnectionTestResult second = bound.test(definition);

            assertThat(first.code()).isEqualTo("TIMEOUT");
            assertThat(second).isEqualTo(first);
        }
    }

    @Test
    void 제한_시간의_초_아래는_올려서_쓴다() throws IOException {
        // 붙는 것은 받고 아무 말도 하지 않는 서버. 초 아래를 버리면 0 초가 되고 드라이버는 그것을 제한 없음으로 본다:
        // 그러면 이 시험은 끝나지 않는다.
        try (ServerSocket silent = new ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))) {
            SourceDefinition definition = database("127.0.0.1", silent.getLocalPort(), "erp", "items", "reader", null);
            ConnectionTester quick = new ConnectionTester(name -> Optional.empty(), Duration.ofMillis(300));
            long started = System.nanoTime();

            ConnectionTestResult result = quick.test(definition);

            assertThat(result.code()).isEqualTo("TIMEOUT");
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(8));
        }
    }

    @Test
    void 비밀_값은_설치_설정이_묶은_곳에만_보낸다() {
        AUTHORIZATION.set("아직-부르지-않았다");

        // 다른 곳에 묶인 값, 보낼 곳을 적지 않은 값: 붙어 보지 않고 알린다. 값이 가지 않는다.
        ConnectionTestResult other = this.tester.test(rest("/rows", "EXT_ELSEWHERE"));
        ConnectionTestResult unbound = this.tester.test(rest("/rows", "EXT_UNBOUND"));

        assertThat(other.ok()).isFalse();
        assertThat(other.code()).isEqualTo("SECRET_NOT_ALLOWED");
        assertThat(other.message()).contains("EXT_ELSEWHERE").doesNotContain(TOKEN).doesNotContain("other.example.invalid");
        assertThat(unbound.code()).isEqualTo("SECRET_NOT_ALLOWED");
        assertThat(AUTHORIZATION.get()).isEqualTo("아직-부르지-않았다");
        // 호스트가 같아도 종류, 방식, 포트가 다르면 보내지 않는다.
        // 종류: 데이터베이스의 비밀번호를 같은 호스트의 REST 소스의 접속 키로 적는다.
        assertThat(this.tester.test(SourceDefinition.restApi("ct-pack", "rest",
                "http://" + ConnectTestDatabase.host() + ":" + ConnectTestDatabase.port() + "/x", "EXT_DB", "in")).code())
            .isEqualTo("SECRET_NOT_ALLOWED");
        // 종류: 접속 키를 같은 호스트와 포트의 데이터베이스 소스의 비밀번호로 적는다.
        assertThat(this.tester.test(database("127.0.0.1", api.getAddress().getPort(), "erp", "items", "reader", "EXT_API")).code())
            .isEqualTo("SECRET_NOT_ALLOWED");
        // 방식: https 에 묶인 값을 http 로 보내게 한다.
        ConnectionTester https = new ConnectionTester(name -> Optional.of(new SourceSecret(TOKEN, "https://127.0.0.1")),
                Duration.ofSeconds(3));
        assertThat(https.test(SourceDefinition.restApi("ct-pack", "rest", "http://127.0.0.1/rows", "EXT_API", "in")).code())
            .isEqualTo("SECRET_NOT_ALLOWED");
        assertThat(https.test(SourceDefinition.restApi("ct-pack", "rest", "http://127.0.0.1:443/rows", "EXT_API", "in")).code())
            .isEqualTo("SECRET_NOT_ALLOWED");
        // 포트: 같은 호스트의 다른 포트.
        assertThat(this.tester.test(SourceDefinition.restApi("ct-pack", "rest", "http://127.0.0.1:" + (api.getAddress().getPort() == 9
                ? 10 : 9) + "/rows", "EXT_API", "in")).code()).isEqualTo("SECRET_NOT_ALLOWED");
        assertThat(this.tester
            .test(database(ConnectTestDatabase.host(), ConnectTestDatabase.port() == 9 ? 10 : 9, "erp", "items", "reader", "EXT_DB"))
            .code()).isEqualTo("SECRET_NOT_ALLOWED");
        assertThat(AUTHORIZATION.get()).isEqualTo("아직-부르지-않았다");
        // 꼴이 틀린 설정 (돌아가는 경로, 퍼센트로 적은 경로, 데이터베이스에 적은 경로, 모르는 방식, 주소가 아니다)은 어느
        // 소스와도 같지 않다: 보내지 않는다.
        for (String malformed : new String[] { this.apiTarget + "/rows/../rows", this.apiTarget + "/r%6Fws", this.apiTarget + "//rows",
                "postgresql://127.0.0.1:5432/erp", "ftp://127.0.0.1", "127.0.0.1", "주소가 아니다",
                this.apiTarget + "?x=1", "http://user@127.0.0.1:" + api.getAddress().getPort() }) {
            ConnectionTester wrong = new ConnectionTester(name -> Optional.of(new SourceSecret(TOKEN, malformed)), Duration.ofSeconds(3));
            ConnectionTestResult refused = wrong.test(rest("/rows", "EXT_API"));
            assertThat(refused.code()).as(malformed).isEqualTo("SECRET_NOT_ALLOWED");
            // 꼴이 틀렸다고 알린다: 운영하는 사람이 무엇을 고칠지 안다. 적힌 값은 문구에 옮기지 않는다.
            assertThat(refused.message()).as(malformed).contains("꼴이 틀려").doesNotContain(malformed);
        }
        assertThat(AUTHORIZATION.get()).isEqualTo("아직-부르지-않았다");
        // 같은 곳을 다르게 적은 것은 같다: 대문자, 끝의 빗금, 적지 않은 기본 포트.
        assertThat(ConnectionTester.canonicalTarget(" HTTPS://ERP-API.Example.Invalid/ ")).isEqualTo("https://erp-api.example.invalid:443");
        assertThat(ConnectionTester.canonicalTarget("postgresql://db.example.invalid")).isEqualTo("postgresql://db.example.invalid:5432");
        assertThat(ConnectionTester.targetOf(SourceDefinition.restApi("p", "n", "https://ERP-API.example.invalid/v1/items", null, "in")))
            .isEqualTo("https://erp-api.example.invalid:443");
        ConnectionTester upper = new ConnectionTester(
                name -> Optional.of(new SourceSecret(TOKEN, "HTTP://LOCALHOST:" + api.getAddress().getPort() + "/")), Duration.ofSeconds(3));
        assertThat(upper.test(SourceDefinition.restApi("ct-pack", "rest", "http://localhost:" + api.getAddress().getPort() + "/rows",
                "EXT_API", "in")).code()).isNotEqualTo("SECRET_NOT_ALLOWED");
        // 비밀 값을 글자로 옮겨도 값은 나오지 않는다.
        assertThat(new SourceSecret(TOKEN, this.apiTarget).toString()).doesNotContain(TOKEN);
    }

    @Test
    void 붙기는_하지만_HTTP_로_답하지_않는_주소는_닿지_않음이_아니라_실패다() throws Exception {
        // 붙으면 바로 끊는 서버.
        try (ServerSocket rude = new ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))) {
            Thread closer = Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        rude.accept().close();
                    }
                }
                catch (IOException e) {
                    // 시험이 끝나 서버를 닫았다.
                }
            });

            ConnectionTestResult result = this.tester
                .test(SourceDefinition.restApi("ct-pack", "rest", "http://127.0.0.1:" + rude.getLocalPort() + "/rows", null, "in"));

            assertThat(result.ok()).isFalse();
            assertThat(result.code()).isEqualTo("FAILED");
            rude.close();
            closer.join(2000);
        }
    }

    @Test
    void 틀린_정의는_붙어_보지_않고_거부한다() {
        ConnectionTestResult result = this.tester.test(SourceDefinition.restApi("ct-pack", "rest", "file:///etc/hosts", null, "in"));

        assertThat(result.ok()).isFalse();
        assertThat(result.code()).isEqualTo("INVALID_SOURCE");
    }

    @Test
    void 같은_소스를_두_번_시험한_결과가_같다() {
        assertThat(this.tester.test(rest("/rows", "EXT_API"))).isEqualTo(this.tester.test(rest("/rows", "EXT_API")));
        assertThat(this.tester.test(rest("/no-such-path", null))).isEqualTo(this.tester.test(rest("/no-such-path", null)));
    }

    // ── 비밀 값을 경로의 앞머리에 묶는다 (카드 C-25, D2 AD-493 의 (사)) ─────────────────────────

    private ConnectionTester boundTo(String target) {
        return new ConnectionTester(name -> Optional.of(new SourceSecret(TOKEN, target)), Duration.ofSeconds(3));
    }

    @Test
    void 보낼_곳에_경로를_적으면_그_경로와_그_아래의_주소에만_비밀_값을_보낸다() {
        ConnectionTester bound = boundTo(this.apiTarget + "/rows");

        assertThat(bound.test(rest("/rows", "EXT_API")).code()).isEqualTo("OK");
        // 끝의 빗금 하나는 같은 곳이다 (설정에도, 소스의 주소에도).
        assertThat(boundTo(this.apiTarget + "/rows/").test(rest("/rows", "EXT_API")).code()).isEqualTo("OK");
        // 그 아래의 주소에는 보낸다: 묶음이 막지 않는다 (그 주소가 무엇을 답하는지는 다른 일이다).
        assertThat(bound.test(rest("/rows/2026", "EXT_API")).code()).isNotEqualTo("SECRET_NOT_ALLOWED");
        assertThat(bound.test(rest("/rows/", "EXT_API")).code()).isNotEqualTo("SECRET_NOT_ALLOWED");

        AUTHORIZATION.set("아직-부르지-않았다");
        // 다른 경로, 앞 글자만 같은 경로, 위의 경로, 돌아가는 경로, 퍼센트로 적은 경로, 빈 마디, 대소문자가 다른 경로.
        for (String path : new String[] { "/other", "/rowsx", "/rows.json", "", "/", "/rows/../other", "/rows/./x", "/rows/%2e%2e/other",
                "/r%6Fws", "/rows//x", "//rows", "/Rows", "/other/rows" }) {
            ConnectionTestResult refused = bound.test(rest(path, "EXT_API"));
            assertThat(refused.code()).as(path).isEqualTo("SECRET_NOT_ALLOWED");
            assertThat(refused.message()).as(path).contains("경로").doesNotContain(TOKEN);
        }
        assertThat(AUTHORIZATION.get()).isEqualTo("아직-부르지-않았다");
        // 경로를 적지 않은 설정은 그 호스트의 어느 경로에든 보낸다 (지금까지와 같다).
        assertThat(boundTo(this.apiTarget).test(rest("/rows", "EXT_API")).code()).isEqualTo("OK");
        // 경로를 적은 설정도 호스트와 포트가 다르면 보내지 않는다.
        assertThat(boundTo("https://other.example.invalid/rows").test(rest("/rows", "EXT_API")).code()).isEqualTo("SECRET_NOT_ALLOWED");
    }
}
