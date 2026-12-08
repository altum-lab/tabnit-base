package com.altumlab.tabnit.connect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.net.ServerSocket;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.testcontainers.oracle.OracleContainer;

/**
 * C-38 수용 기준 (D2 AD-558 의 (8), AD-563): Oracle 의 표를 소스로 등록해 연결을 시험하고 읽어 온다. 같은 표를 두 번 읽은
 * 결과가 같다.
 *
 * <p><b>실제 Oracle 에 붙는 시험이다</b> (Oracle Database Free 의 컨테이너). 평소의 빌드에서는 돌지 않는다: 이미지가 크고
 * 뜨는 데 오래 걸린다. 환경 변수 {@code TABNIT_ORACLE_TESTS=yes} 를 준 야간 실행이 돌린다. Oracle 없이 도는 것
 * (정의의 규칙, 비밀 값을 보낼 곳)은 {@link OracleSourceRulesTest} 가 늘 본다. 표와 값은 모두 지어낸 것이다.
 */
@EnabledIfEnvironmentVariable(named = "TABNIT_ORACLE_TESTS", matches = "yes")
class OracleConnectorTest {

    private static OracleContainer oracle;

    @BeforeAll
    static void start() throws Exception {
        oracle = new OracleContainer("gvenzl/oracle-free:23-slim-faststart");
        oracle.start();
        try (Connection connection = DriverManager.getConnection(oracle.getJdbcUrl(), oracle.getUsername(), oracle.getPassword());
                Statement statement = connection.createStatement()) {
            // 이름을 따옴표로 감싸 적은 그대로 (소문자로) 만든 표와, 감싸지 않아 대문자가 된 표.
            statement.execute("create table \"items\" (\"code\" varchar2(20), \"n\" number, \"amount\" number(10,2), \"ratio\" binary_double,"
                    + " \"day\" date, \"moment\" date, \"ts\" timestamp, \"tz\" timestamp with time zone,"
                    + " \"ltz\" timestamp with local time zone, \"note\" clob, \"raw\" raw(8), \"name\" nvarchar2(20), \"flag\" char(3))");
            statement.execute("insert into \"items\" values ('B-2', 1.50, 12.3, 0.1, date '2026-03-01',"
                    + " to_date('2026-03-01 13:14:15', 'YYYY-MM-DD HH24:MI:SS'), timestamp '2026-03-01 12:34:56.789',"
                    + " timestamp '2026-03-01 12:34:56.789 +09:00', timestamp '2026-03-01 12:34:56 +09:00', '긴 글', hextoraw('0AFF'),"
                    + " '한글', 'ab')");
            statement.execute("insert into \"items\" (\"code\") values ('B-1')");
            statement.execute("insert into \"items\" (\"code\", \"n\", \"ts\") values ('B-3', 12345678901234567890.000001,"
                    + " timestamp '2026-03-01 00:00:00')");
            statement.execute("create table upper_items (code varchar2(20), title varchar2(50))");
            statement.execute("insert into upper_items values ('U-1', '첫째')");
            statement.execute("create table \"empty_items\" (\"code\" varchar2(20))");
        }
    }

    @AfterAll
    static void stop() {
        if (oracle != null) {
            oracle.stop();
        }
    }

    private static SourceDefinition source(String table, String username, String secretName, String... orderColumns) {
        return source(oracle.getHost(), oracle.getOraclePort(), oracle.getDatabaseName(), table, username, secretName, orderColumns);
    }

    private static SourceDefinition source(String host, int port, String service, String table, String username, String secretName,
            String... orderColumns) {
        return SourceDefinition.database("ora-pack", "ora", DatabaseKind.ORACLE, host, port, service, table, username, secretName, "in")
            .withOrderColumns(List.of(orderColumns));
    }

    private static SecretLookup secrets() {
        String target = "oracle://" + oracle.getHost() + ":" + oracle.getOraclePort();
        return name -> switch (name) {
            case "ORA_DB" -> Optional.of(new SourceSecret(oracle.getPassword(), target));
            case "ORA_DB_WRONG" -> Optional.of(new SourceSecret("wrong-made-up-password-38", target));
            case "ORA_DB_ELSEWHERE" -> Optional.of(new SourceSecret(oracle.getPassword(), "postgresql://" + oracle.getHost() + ":" + oracle.getOraclePort()));
            default -> Optional.empty();
        };
    }

    private final ConnectionTester tester = new ConnectionTester(secrets(), Duration.ofSeconds(5));

    private final TableCollector collector = new TableCollector(secrets(), Duration.ofSeconds(5), 1000);

    // ── 연결 테스트 ─────────────────────────────────────────────────────────────

    @Test
    void 로그인해_표를_읽을_수_있으면_성공이고_이름은_적은_그대로_찾는다() {
        ConnectionTestResult result = this.tester.test(source("items", oracle.getUsername(), "ORA_DB"));
        assertThat(result.ok()).as(result.message()).isTrue();
        assertThat(result.code()).isEqualTo("OK");
        // 따옴표 없이 만든 표는 대문자로 적어야 찾는다. 스키마 (사용자)의 이름을 붙여 적어도 된다.
        assertThat(this.tester.test(source("UPPER_ITEMS", oracle.getUsername(), "ORA_DB")).ok()).isTrue();
        assertThat(this.tester.test(source(oracle.getUsername().toUpperCase() + ".UPPER_ITEMS", oracle.getUsername(), "ORA_DB")).ok()).isTrue();
        assertThat(this.tester.test(source("upper_items", oracle.getUsername(), "ORA_DB")).code()).isEqualTo("NOT_FOUND");
        // 두 번 시험한 결과가 같다.
        assertThat(this.tester.test(source("items", oracle.getUsername(), "ORA_DB"))).isEqualTo(result);
    }

    @Test
    void 틀린_비밀번호와_비밀_값이_없는_로그인은_인증_실패이고_문구에_비밀_값이_없다() {
        ConnectionTestResult wrong = this.tester.test(source("items", oracle.getUsername(), "ORA_DB_WRONG"));
        assertThat(wrong.code()).isEqualTo("AUTH_FAILED");
        assertThat(wrong.message()).isNotBlank().doesNotContain("wrong-made-up-password-38").doesNotContain(oracle.getPassword());
        assertThat(this.tester.test(source("items", oracle.getUsername(), null)).code()).isEqualTo("AUTH_FAILED");
    }

    @Test
    void 없는_표와_없는_서비스는_찾지_못함이고_닿지_않는_곳은_닿지_않음이다() throws IOException {
        ConnectionTestResult table = this.tester.test(source("no_such_table", oracle.getUsername(), "ORA_DB"));
        assertThat(table.code()).isEqualTo("NOT_FOUND");
        assertThat(table.message()).contains("no_such_table");
        ConnectionTestResult service = this.tester
            .test(source(oracle.getHost(), oracle.getOraclePort(), "NOSUCHSERVICE", "items", oracle.getUsername(), "ORA_DB"));
        assertThat(service.code()).isEqualTo("NOT_FOUND");
        assertThat(service.message()).contains("NOSUCHSERVICE");
        int closed;
        try (ServerSocket socket = new ServerSocket(0)) {
            closed = socket.getLocalPort();
        }
        SourceDefinition unreachable = source("127.0.0.1", closed, oracle.getDatabaseName(), "items", oracle.getUsername(), null);
        assertThat(this.tester.test(unreachable).code()).isEqualTo("UNREACHABLE");
    }

    @Test
    void 비밀_값은_oracle_로_묶은_곳에만_보낸다() {
        ConnectionTestResult result = this.tester.test(source("items", oracle.getUsername(), "ORA_DB_ELSEWHERE"));
        assertThat(result.code()).isEqualTo("SECRET_NOT_ALLOWED");
    }

    @Test
    void 붙기는_하지만_답하지_않는_곳은_닿지_않음이_아니라_시간_초과다() throws IOException {
        // 붙는 것은 받지만 아무 답도 하지 않는 포트.
        try (ServerSocket silent = new ServerSocket(0)) {
            ConnectionTester quick = new ConnectionTester(secrets(), Duration.ofSeconds(1));
            ConnectionTestResult result = quick
                .test(source("127.0.0.1", silent.getLocalPort(), oracle.getDatabaseName(), "items", oracle.getUsername(), null));
            assertThat(result.code()).isEqualTo("TIMEOUT");
        }
    }

    // ── 읽어 오기 ───────────────────────────────────────────────────────────────

    @Test
    void 표를_읽어_오면_열은_표의_차례이고_값은_정해진_꼴의_글자이며_두_번_읽은_결과가_같다() {
        CollectedTable table = this.collector.collect(source("items", oracle.getUsername(), "ORA_DB", "code"));

        assertThat(table.columns()).containsExactly("code", "n", "amount", "ratio", "day", "moment", "ts", "tz", "ltz", "note", "raw",
                "name", "flag");
        // 행은 차례를 정하는 열의 글자 코드 순이다. 비어 있는 값은 빈 글자다.
        assertThat(table.rows()).hasSize(3);
        assertThat(table.rows().get(0)).containsExactly("B-1", "", "", "", "", "", "", "", "", "", "", "", "");
        // 수는 지수 없이, 날짜는 ISO 의 꼴로 (자정인 DATE 는 날짜만), 시간대가 있는 때는 협정 세계시로, 바이트는 16진수로 적는다.
        assertThat(table.rows().get(1)).containsExactly("B-2", "1.5", "12.3", "0.1", "2026-03-01", "2026-03-01 13:14:15",
                "2026-03-01 12:34:56.789", "2026-03-01 03:34:56.789+00", "2026-03-01 03:34:56+00", "긴 글", "\\x0aff", "한글", "ab ");
        assertThat(table.rows().get(2).get(1)).isEqualTo("12345678901234567890.000001");
        assertThat(table.rows().get(2).get(6)).isEqualTo("2026-03-01 00:00:00");
        assertThat(this.collector.collect(source("items", oracle.getUsername(), "ORA_DB", "code"))).isEqualTo(table);
        // 앱이 도는 곳의 시간대가 달라도 같은 글자다.
        java.util.TimeZone before = java.util.TimeZone.getDefault();
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"));
            assertThat(this.collector.collect(source("items", oracle.getUsername(), "ORA_DB", "code"))).isEqualTo(table);
        }
        finally {
            java.util.TimeZone.setDefault(before);
        }
    }

    @Test
    void 빈_표와_대문자_이름의_표를_읽는다() {
        CollectedTable empty = this.collector.collect(source("empty_items", oracle.getUsername(), "ORA_DB", "code"));
        assertThat(empty.columns()).containsExactly("code");
        assertThat(empty.rows()).isEmpty();
        CollectedTable upper = this.collector.collect(source("UPPER_ITEMS", oracle.getUsername(), "ORA_DB", "CODE"));
        assertThat(upper.columns()).containsExactly("CODE", "TITLE");
        assertThat(upper.rows()).containsExactly(List.of("U-1", "첫째"));
    }

    @Test
    void 읽지_못하는_까닭을_가려_알린다() {
        assertThat(rejected(source("no_such_table", oracle.getUsername(), "ORA_DB", "code")).code()).isEqualTo("NOT_FOUND");
        assertThat(rejected(source("items", oracle.getUsername(), "ORA_DB_WRONG", "code")).code()).isEqualTo("AUTH_FAILED");
        // 차례를 정하는 열의 이름은 적은 그대로 찾는다.
        assertThat(rejected(source("items", oracle.getUsername(), "ORA_DB", "CODE")).code()).isEqualTo("ORDER_COLUMN_NOT_FOUND");
        // 행의 한도.
        TableCollector small = new TableCollector(secrets(), Duration.ofSeconds(5), 2);
        assertThat(catchThrowableOfType(CollectionRejectedException.class,
                () -> small.collect(source("items", oracle.getUsername(), "ORA_DB", "code"))).code()).isEqualTo("TOO_MANY_ROWS");
    }

    @Test
    void 큰_값은_길이를_먼저_보아_한도를_넘으면_받지_않고_한도_안의_값은_그대로_읽는다() throws Exception {
        // 카드 C-39 (D2 AD-590): CLOB 과 BLOB 의 칸. 작은 값은 앞과 같은 글자로 읽힌다 (CLOB 은 글자 그대로, BLOB 은 \x 와 16진수).
        try (Connection connection = DriverManager.getConnection(oracle.getJdbcUrl(), oracle.getUsername(), oracle.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("create table \"lobs\" (\"code\" varchar2(10) primary key, \"body\" clob, \"raw\" blob)");
            statement.execute("insert into \"lobs\" values ('A', to_clob('지어낸 글'), hextoraw('0A0B'))");
            statement.execute("insert into \"lobs\" values ('B', null, null)");
        }
        CollectedTable read = this.collector.collect(source("lobs", oracle.getUsername(), "ORA_DB", "code"));
        assertThat(read.rows()).containsExactly(List.of("A", "지어낸 글", "\\x0a0b"), List.of("B", "", ""));
        // 한도를 넘는 CLOB 하나: 통째로 받기 전에 거부한다.
        try (Connection connection = DriverManager.getConnection(oracle.getJdbcUrl(), oracle.getUsername(), oracle.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("create table \"big_lobs\" (\"code\" varchar2(10) primary key, \"body\" clob)");
            statement.execute("insert into \"big_lobs\" select 'A', to_clob(rpad('x', 4000, 'x')) || to_clob(rpad('x', 4000, 'x')) from dual");
        }
        TableCollector small = new TableCollector(secrets(), Duration.ofSeconds(5), 1000, 4096, Duration.ofSeconds(30), 2);
        assertThat(catchThrowableOfType(CollectionRejectedException.class,
                () -> small.collect(source("big_lobs", oracle.getUsername(), "ORA_DB", "code"))).code()).isEqualTo("TOO_LARGE");
    }

    @Test
    void 읽는_데_제한_시간을_넘기면_시간_초과로_그만둔다() throws Exception {
        // 행마다 1초씩 걸리는 뷰.
        try (Connection connection = DriverManager.getConnection(oracle.getJdbcUrl(), oracle.getUsername(), oracle.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("create or replace function slow_one return number is begin dbms_session.sleep(2); return 1; end;");
            statement.execute("create or replace view \"slow_items\" as select \"code\", slow_one() as \"n\" from \"items\"");
        }
        TableCollector quick = new TableCollector(secrets(), Duration.ofSeconds(5), 1000, 20L * 1024 * 1024, Duration.ofSeconds(2), 2);
        long started = System.nanoTime();

        CollectionRejectedException rejected = catchThrowableOfType(CollectionRejectedException.class,
                () -> quick.collect(source("slow_items", oracle.getUsername(), "ORA_DB", "code")));

        assertThat(rejected).isNotNull();
        assertThat(rejected.code()).isEqualTo("TIMEOUT");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(20));
    }

    private CollectionRejectedException rejected(SourceDefinition definition) {
        return catchThrowableOfType(CollectionRejectedException.class, () -> this.collector.collect(definition));
    }
}
