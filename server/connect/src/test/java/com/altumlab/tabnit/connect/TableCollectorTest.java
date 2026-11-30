package com.altumlab.tabnit.connect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * C-24 수용 기준: 데이터베이스의 표 하나를 읽는다. 같은 표는 언제 읽어도 같은 차례, 같은 글자다 (D2 AD-492, D7 "소스에서
 * 읽어 오기"). 읽은 것을 판으로 넣는 일은 api 가 한다: 여기서는 읽은 표와 그것을 CSV 로 적은 것을 본다.
 *
 * <p>Pack 과 무관한 일반 시험이다: 빈 표, 경계, 틀린 입력, 실패의 경우. 밖의 데이터베이스는 시험의 PostgreSQL 컨테이너다.
 * 표와 값은 지어낸 것이다.
 */
class TableCollectorTest {

    private static final JdbcTemplate JDBC = new JdbcTemplate(ConnectTestDatabase.dataSource());

    private static final String TARGET = "postgresql://" + ConnectTestDatabase.host() + ":" + ConnectTestDatabase.port();

    private final TableCollector collector = collector(1000);

    private static TableCollector collector(int maxRows) {
        return new TableCollector(name -> switch (name) {
            case "EXT_DB" -> Optional.of(new SourceSecret(ConnectTestDatabase.password(), TARGET));
            case "EXT_DB_WRONG" -> Optional.of(new SourceSecret("wrong-made-up-password-24", TARGET));
            case "EXT_ELSEWHERE" -> Optional.of(new SourceSecret(ConnectTestDatabase.password(), "postgresql://other.example.invalid:5432"));
            default -> Optional.empty();
        }, Duration.ofSeconds(3), maxRows);
    }

    @BeforeAll
    static void tables() {
        JDBC.execute("create schema if not exists c24");
        JDBC.execute("drop table if exists c24.items");
        JDBC.execute("create table c24.items (code text, label text, amount integer, noted_on date, note text)");
        // 넣는 차례를 일부러 섞는다. 쉼표, 큰따옴표, 줄바꿈, 빈 값, 앞뒤 빈칸이 든 값이 있다.
        JDBC.update("insert into c24.items values ('B-02', '둘째, 쉼표', 20, '2026-02-01', null)");
        JDBC.update("insert into c24.items values ('a-10', '소문자', 5, null, '')");
        JDBC.update("insert into c24.items values ('A-01', '첫째 \"따옴표\"', 100, '2026-01-01', E'두 줄\\n메모')");
        JDBC.update("insert into c24.items values ('B-10', ' 앞뒤 빈칸 ', 3, '2026-03-01', '끝')");
        JDBC.execute("drop table if exists c24.empty_items");
        JDBC.execute("create table c24.empty_items (code text, label text)");
        JDBC.execute("drop table if exists c24.pairs");
        JDBC.execute("create table c24.pairs (left_code text, right_code text, label text)");
        JDBC.update("insert into c24.pairs values ('b', '1', '셋'), ('a', '2', '둘'), ('a', '1', '하나'), ('a', '1', '겹침')");
        // 값을 글자로 적는 법이 설정에 따라 달라지는 형들.
        JDBC.execute("drop table if exists c24.typed");
        JDBC.execute("create table c24.typed (code text, at timestamptz, on_day date, took interval, raw bytea, ratio double precision, ok boolean)");
        JDBC.update("insert into c24.typed values ('T-1', '2026-03-01 09:00:00+09', '2026-03-01', '1 day 2 hours', '\\x0a0b', 0.1, true)");
        // 느린 뷰 (행 하나에 두 초)와 큰 값.
        JDBC.execute("create or replace view c24.slow as select 'S-1'::text as code, pg_sleep(2)::text as waited");
        // 처음 1,500 행은 바로 주고 그 뒤의 행마다 조금씩 늦는 뷰: 첫 묶음 (1,000 행)은 바로 오고 둘째 묶음에서 느려진다.
        // 느린 행마다 9 KB 의 값을 준다: 데이터베이스가 행마다 바로 내보내므로 바이트는 끊이지 않고 온다. 답 하나를 기다리는
        // 제한 (소켓)에는 걸리지 않고, 전체 시간의 마감만이 잡는다.
        JDBC.execute("create or replace view c24.dripping as select g::text as code,"
                + " case when g > 1500 then pg_sleep(0.05)::text || repeat('x', 9000) else '' end as waited"
                + " from generate_series(1, 1700) g");
        JDBC.execute("drop table if exists c24.tiny_cells");
        JDBC.execute("create table c24.tiny_cells as select g::text as code, 'a'::text as a, 'b'::text as b, 'c'::text as c"
                + " from generate_series(1, 400) g");
        JDBC.execute("drop table if exists c24.wide");
        JDBC.execute("create table c24.wide as select g::text as code, repeat('가', 1000) as body from generate_series(1, 20) g");
        JDBC.execute("drop table if exists c24.many");
        JDBC.execute("create table c24.many as select g::text as code from generate_series(1, 12) g");
    }

    private static SourceDefinition source(String table, String secretName, String... orderColumns) {
        return SourceDefinition
            .database("c24-pack", "db", DatabaseKind.POSTGRESQL, ConnectTestDatabase.host(), ConnectTestDatabase.port(),
                    ConnectTestDatabase.database(), table, ConnectTestDatabase.username(), secretName, "in")
            .withOrderColumns(List.of(orderColumns));
    }

    private CollectionRejectedException rejected(SourceDefinition definition) {
        return catchThrowableOfType(CollectionRejectedException.class, () -> this.collector.collect(definition));
    }

    @Test
    void 표를_읽으면_열은_표의_차례이고_행은_적어_둔_열의_글자_코드_순이다() {
        CollectedTable table = this.collector.collect(source("c24.items", "EXT_DB", "code"));

        assertThat(table.columns()).containsExactly("code", "label", "amount", "noted_on", "note");
        // 글자 코드 순이다: 대문자가 소문자보다 앞이고, 데이터베이스의 정렬 규칙을 따르지 않는다.
        assertThat(table.rows()).extracting(row -> row.get(0)).containsExactly("A-01", "B-02", "B-10", "a-10");
        // 값은 데이터베이스가 글자로 적어 준 그대로이고, 없는 값은 빈 글자다.
        assertThat(table.rows().get(0)).containsExactly("A-01", "첫째 \"따옴표\"", "100", "2026-01-01", "두 줄\n메모");
        assertThat(table.rows().get(1)).containsExactly("B-02", "둘째, 쉼표", "20", "2026-02-01", "");
        assertThat(table.rows().get(3)).containsExactly("a-10", "소문자", "5", "", "");
    }

    @Test
    void 같은_표를_두_번_읽은_것은_같고_CSV_로_적은_것도_한_글자까지_같다() {
        CollectedTable first = this.collector.collect(source("c24.items", "EXT_DB", "code"));
        CollectedTable second = this.collector.collect(source("c24.items", "EXT_DB", "code"));

        assertThat(second).isEqualTo(first);
        assertThat(second.toCsv()).isEqualTo(first.toCsv());
        // 칸마다 큰따옴표로 감싸고, 값 안의 큰따옴표는 둘로 적는다. 줄의 끝은 \n 이다. UTF-8 이고 맨 앞의 표시가 없다.
        String q = "\"";
        assertThat(new String(first.toCsv(), StandardCharsets.UTF_8)).isEqualTo(String.join("\n",
                "\"code\",\"label\",\"amount\",\"noted_on\",\"note\"",
                "\"A-01\",\"첫째 " + q + q + "따옴표" + q + q + "\",\"100\",\"2026-01-01\",\"두 줄", "메모\"",
                "\"B-02\",\"둘째, 쉼표\",\"20\",\"2026-02-01\",\"\"",
                "\"B-10\",\" 앞뒤 빈칸 \",\"3\",\"2026-03-01\",\"끝\"",
                "\"a-10\",\"소문자\",\"5\",\"\",\"\"", ""));
    }

    @Test
    void 빈_표는_열_이름의_줄만_있다() {
        CollectedTable table = this.collector.collect(source("c24.empty_items", "EXT_DB", "code"));

        assertThat(table.rows()).isEmpty();
        assertThat(new String(table.toCsv(), StandardCharsets.UTF_8)).isEqualTo("\"code\",\"label\"\n");
    }

    @Test
    void 차례를_정하는_열이_둘이면_앞의_열부터_견준다() {
        JDBC.update("delete from c24.pairs where label = '겹침'");
        try {
            CollectedTable table = this.collector.collect(source("c24.pairs", "EXT_DB", "left_code", "right_code"));

            assertThat(table.rows()).extracting(row -> row.get(2)).containsExactly("하나", "둘", "셋");
            // 열의 차례를 바꾸면 행의 차례도 바뀐다.
            assertThat(this.collector.collect(source("c24.pairs", "EXT_DB", "right_code", "left_code")).rows())
                .extracting(row -> row.get(2))
                .containsExactly("하나", "셋", "둘");
        }
        finally {
            JDBC.update("insert into c24.pairs values ('a', '1', '겹침')");
        }
    }

    @Test
    void 차례를_정하는_열의_값이_같은_행이_있으면_차례를_정할_수_없어_거부한다() {
        CollectionRejectedException duplicate = rejected(source("c24.pairs", "EXT_DB", "left_code", "right_code"));
        CollectionRejectedException partial = rejected(source("c24.pairs", "EXT_DB", "left_code"));

        assertThat(duplicate.code()).isEqualTo("DUPLICATE_ORDER_KEY");
        // 어느 값이 겹쳤는지 알린다.
        assertThat(duplicate.getMessage()).contains("left_code").contains("right_code").contains("a").contains("1");
        assertThat(partial.code()).isEqualTo("DUPLICATE_ORDER_KEY");
    }

    @Test
    void 차례를_정하는_열을_적지_않았거나_표에_없는_열이면_거부한다() {
        assertThat(rejected(source("c24.items", "EXT_DB")).code()).isEqualTo("ORDER_COLUMNS_MISSING");
        CollectionRejectedException unknown = rejected(source("c24.items", "EXT_DB", "code", "no_such_column"));
        assertThat(unknown.code()).isEqualTo("ORDER_COLUMN_NOT_FOUND");
        assertThat(unknown.getMessage()).contains("no_such_column");
        // 열의 이름은 적은 그대로 찾는다 (대문자와 소문자를 가린다).
        assertThat(rejected(source("c24.items", "EXT_DB", "CODE")).code()).isEqualTo("ORDER_COLUMN_NOT_FOUND");
    }

    @Test
    void 행이_한도를_넘으면_일부만_읽지_않고_거부한다() {
        CollectionRejectedException tooMany = catchThrowableOfType(CollectionRejectedException.class,
                () -> collector(11).collect(source("c24.many", "EXT_DB", "code")));

        assertThat(tooMany.code()).isEqualTo("TOO_MANY_ROWS");
        assertThat(tooMany.getMessage()).contains("11");
        // 한도와 같은 수는 읽는다. 수로 된 글자도 글자 코드 순이다 ("10" 이 "2" 보다 앞이다).
        assertThat(collector(12).collect(source("c24.many", "EXT_DB", "code")).rows()).extracting(row -> row.get(0))
            .containsExactly("1", "10", "11", "12", "2", "3", "4", "5", "6", "7", "8", "9");
    }

    @Test
    void 붙지_못하면_연결_테스트와_같은_코드로_까닭을_알린다() throws IOException {
        assertThat(rejected(source("c24.items", "EXT_DB_WRONG", "code")).code()).isEqualTo("AUTH_FAILED");
        assertThat(rejected(source("c24.no_such_table", "EXT_DB", "code")).code()).isEqualTo("NOT_FOUND");
        assertThat(rejected(source("c24.items", "NOT_CONFIGURED", "code")).code()).isEqualTo("SECRET_MISSING");
        // 다른 곳에 묶인 비밀 값은 보내지 않는다.
        assertThat(rejected(source("c24.items", "EXT_ELSEWHERE", "code")).code()).isEqualTo("SECRET_NOT_ALLOWED");
        int closed;
        try (ServerSocket socket = new ServerSocket(0)) {
            closed = socket.getLocalPort();
        }
        SourceDefinition unreachable = SourceDefinition
            .database("c24-pack", "db", DatabaseKind.POSTGRESQL, "127.0.0.1", closed, "erp", "items", "reader", null, "in")
            .withOrderColumns(List.of("code"));
        assertThat(rejected(unreachable).code()).isEqualTo("UNREACHABLE");
        // 문구에 비밀 값이 없다.
        assertThat(rejected(source("c24.items", "EXT_DB_WRONG", "code")).getMessage()).doesNotContain("wrong-made-up-password-24");
    }

    @Test
    void 값을_글자로_적는_법은_앱이_도는_곳의_시간대에_따라_달라지지_않는다() {
        java.util.TimeZone before = java.util.TimeZone.getDefault();
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Seoul"));
            CollectedTable seoul = this.collector.collect(source("c24.typed", "EXT_DB", "code"));
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"));
            CollectedTable newYork = this.collector.collect(source("c24.typed", "EXT_DB", "code"));

            assertThat(newYork).isEqualTo(seoul);
            // 시각은 UTC 로, 날짜는 ISO 의 꼴로 적힌다.
            assertThat(seoul.rows().get(0)).containsExactly("T-1", "2026-03-01 00:00:00+00", "2026-03-01", "P1DT2H", "\\x0a0b", "0.1", "t");
        }
        finally {
            java.util.TimeZone.setDefault(before);
        }
    }

    @Test
    void 크기의_한도를_넘으면_일부만_읽지_않고_거부한다() {
        TableCollector small = new TableCollector(name -> Optional.of(new SourceSecret(ConnectTestDatabase.password(), TARGET)),
                Duration.ofSeconds(3), 1000, 10_000, Duration.ofSeconds(10), 2);
        TableCollector roomy = new TableCollector(name -> Optional.of(new SourceSecret(ConnectTestDatabase.password(), TARGET)),
                Duration.ofSeconds(3), 1000, 1_000_000, Duration.ofSeconds(10), 2);

        CollectionRejectedException tooLarge = catchThrowableOfType(CollectionRejectedException.class,
                () -> small.collect(source("c24.wide", "EXT_DB", "code")));

        assertThat(tooLarge.code()).isEqualTo("TOO_LARGE");
        // 한도 안의 표는 읽는다.
        assertThat(small.collect(source("c24.items", "EXT_DB", "code")).rows()).hasSize(4);
        assertThat(roomy.collect(source("c24.wide", "EXT_DB", "code")).rows()).hasSize(20);
    }

    @Test
    void 표를_읽는_전체_시간이_제한을_넘으면_시간_초과이고_제한_안의_느린_뷰는_읽는다() {
        TableCollector quick = new TableCollector(name -> Optional.of(new SourceSecret(ConnectTestDatabase.password(), TARGET)),
                Duration.ofSeconds(3), 1000, 1_000_000, Duration.ofSeconds(1), 2);
        TableCollector patient = new TableCollector(name -> Optional.of(new SourceSecret(ConnectTestDatabase.password(), TARGET)),
                Duration.ofSeconds(1), 1000, 1_000_000, Duration.ofSeconds(20), 2);
        // (붙는 데의 제한은 붙는 데에만 걸린다: 이 PC 의 컨테이너에는 그 안에 붙는다.)

        CollectionRejectedException timedOut = catchThrowableOfType(CollectionRejectedException.class,
                () -> quick.collect(source("c24.slow", "EXT_DB", "code")));

        assertThat(timedOut.code()).isEqualTo("TIMEOUT");
        // 붙는 데의 제한 (1초)보다 오래 걸리는 뷰도 읽는 제한 안이면 읽는다.
        assertThat(patient.collect(source("c24.slow", "EXT_DB", "code")).rows()).hasSize(1);
    }

    @Test
    void 첫_묶음_뒤에_느려지는_데이터베이스도_전체_제한_시간에_이쪽에서_끊는다() {
        TableCollector quick = new TableCollector(name -> Optional.of(new SourceSecret(ConnectTestDatabase.password(), TARGET)),
                Duration.ofSeconds(3), 10_000, 10_000_000, Duration.ofSeconds(2), 1);
        long started = System.nanoTime();

        CollectionRejectedException timedOut = catchThrowableOfType(CollectionRejectedException.class,
                () -> quick.collect(source("c24.dripping", "EXT_DB", "code")));

        // 다 읽으려면 열 초가 걸린다. 두 초의 마감에 그만둔다 (드라이버의 질의 제한 시간은 첫 묶음 뒤에는 걸리지 않는다).
        assertThat(timedOut.code()).isEqualTo("TIMEOUT");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(7));
        // 자리를 놓았다: 뒤의 읽어 오기가 된다.
        assertThat(quick.collect(source("c24.items", "EXT_DB", "code")).rows()).hasSize(4);
    }

    @Test
    void 짧은_값이_아주_많은_표도_크기의_한도에_걸린다() {
        // 글자로는 3 KB 쯤이지만 칸이 1,600 개다: 칸마다 드는 것을 세면 한도 (40 KB)를 넘는다.
        TableCollector small = new TableCollector(name -> Optional.of(new SourceSecret(ConnectTestDatabase.password(), TARGET)),
                Duration.ofSeconds(3), 10_000, 40_000, Duration.ofSeconds(10), 2);

        assertThat(catchThrowableOfType(CollectionRejectedException.class,
                () -> small.collect(source("c24.tiny_cells", "EXT_DB", "code"))).code()).isEqualTo("TOO_LARGE");
    }

    @Test
    void 크기는_CSV_로_적힐_바이트로도_센다() {
        // 한글 2만 자: 글자로는 한도 (4만) 안이지만 CSV 로는 6만 바이트다. 다 읽어 CSV 를 만든 뒤가 아니라 읽는 중에 멈춘다.
        TableCollector small = new TableCollector(name -> Optional.of(new SourceSecret(ConnectTestDatabase.password(), TARGET)),
                Duration.ofSeconds(3), 10_000, 40_000, Duration.ofSeconds(10), 2);

        assertThat(catchThrowableOfType(CollectionRejectedException.class,
                () -> small.collect(source("c24.wide", "EXT_DB", "code"))).code()).isEqualTo("TOO_LARGE");
        // 센 바이트와 적은 바이트가 같다: 큰따옴표, 쉼표, 줄바꿈, 한글, 글자를 둘로 나눠 담는 문자.
        CollectedTable table = new CollectedTable(List.of("a", "나"), List.of(List.of("\"q\"", "가,나\n다"), List.of("", "😀é")));
        long counted = 0;
        for (String cell : List.of("a", "나", "\"q\"", "가,나\n다", "", "😀é")) {
            counted += CollectedTable.cellBytes(cell);
        }
        // 짝이 없는 대리 글자와 U+0000: 세는 것과 적는 것이 갈릴 수 있는 갈래다.
        String odd = "\uD83D" + "x" + "\u0000" + "\uDE00";
        assertThat((long) new CollectedTable(List.of(odd), List.of()).toCsv().length).isEqualTo(CollectedTable.cellBytes(odd));
        assertThat((long) table.toCsv().length).isEqualTo(counted);
        assertThat(new String(table.toCsv(), StandardCharsets.UTF_8))
            .isEqualTo("\"a\",\"나\"\n\"\"\"q\"\"\",\"가,나\n다\"\n\"\",\"😀é\"\n");
    }

    @Test
    void 한_묶음이_드라이버가_받아_두는_한도를_넘으면_닿지_않음이_아니라_읽는_도중의_실패로_알린다() {
        // 한도 1 MB (드라이버의 바닥). 행 스무 개가 저마다 100 KB 다: 첫 묶음에서 드라이버가 끊는다.
        JDBC.execute("drop table if exists c24.huge_rows");
        JDBC.execute("create table c24.huge_rows as select g::text as code, repeat('y', 100000) as body from generate_series(1, 20) g");
        TableCollector small = new TableCollector(name -> Optional.of(new SourceSecret(ConnectTestDatabase.password(), TARGET)),
                Duration.ofSeconds(3), 10_000, 100_000, Duration.ofSeconds(10), 2);

        CollectionRejectedException rejected = catchThrowableOfType(CollectionRejectedException.class,
                () -> small.collect(source("c24.huge_rows", "EXT_DB", "code")));

        assertThat(rejected.code()).isEqualTo("FAILED");
        assertThat(rejected.getMessage()).contains("크기의 한도");
    }

    @Test
    void 읽은_표로_하는_일이_끝날_때까지_자리를_쥔다() {
        TableCollector one = new TableCollector(name -> Optional.of(new SourceSecret(ConnectTestDatabase.password(), TARGET)),
                Duration.ofSeconds(3), 1000, 1_000_000, Duration.ofSeconds(20), 1);

        String inside = one.collect(source("c24.items", "EXT_DB", "code"), table -> catchThrowableOfType(
                CollectionRejectedException.class, () -> one.collect(source("c24.items", "EXT_DB", "code"))).code());

        // 표를 쥔 일 안에서는 다른 읽어 오기가 들어오지 못한다. 일이 실패해도 자리를 놓는다.
        assertThat(inside).isEqualTo("BUSY");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> one.collect(source("c24.items", "EXT_DB", "code"), table -> {
            throw new IllegalStateException("지어낸 실패");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(one.collect(source("c24.items", "EXT_DB", "code")).rows()).hasSize(4);
    }

    @Test
    void 동시에_도는_읽어_오기가_한도에_차면_기다리지_않고_알린다() throws Exception {
        TableCollector one = new TableCollector(name -> Optional.of(new SourceSecret(ConnectTestDatabase.password(), TARGET)),
                Duration.ofSeconds(3), 1000, 1_000_000, Duration.ofSeconds(20), 1);
        java.util.concurrent.CompletableFuture<CollectedTable> slow = java.util.concurrent.CompletableFuture
            .supplyAsync(() -> one.collect(source("c24.slow", "EXT_DB", "code")));
        // 느린 읽기가 밖의 데이터베이스에서 돌기 시작할 때까지 기다린다 (자리를 잡은 뒤다. 뷰는 두 초 걸린다).
        for (int i = 0; i < 100 && Boolean.FALSE.equals(JDBC.queryForObject(
                "select exists (select 1 from pg_stat_activity where application_name = 'tabnit-collection' and query like '%c24%slow%')",
                Boolean.class)); i++) {
            Thread.sleep(20);
        }

        CollectionRejectedException busy = catchThrowableOfType(CollectionRejectedException.class,
                () -> one.collect(source("c24.items", "EXT_DB", "code")));

        assertThat(busy.code()).isEqualTo("BUSY");
        assertThat(slow.get(20, java.util.concurrent.TimeUnit.SECONDS).rows()).hasSize(1);
        // 끝나면 자리가 난다.
        assertThat(one.collect(source("c24.items", "EXT_DB", "code")).rows()).hasSize(4);
    }

    @Test
    void REST_API_소스와_틀린_정의는_읽지_않는다() {
        assertThat(rejected(SourceDefinition.restApi("c24-pack", "rest", "https://api.example.invalid/items", null, "in")).code())
            .isEqualTo("UNSUPPORTED_SOURCE_KIND");
        assertThat(rejected(source("items; drop table x", "EXT_DB", "code")).code()).isEqualTo("INVALID_SOURCE");
        // 차례를 정하는 열의 이름도 규칙을 지난다: 쉼표, 앞뒤의 빈칸, 빈 이름은 받지 않는다. 이름은 SQL 에 넣지 않는다:
        // 이상한 이름은 표에 없는 열일 뿐이다.
        assertThat(rejected(source("c24.items", "EXT_DB", "code,label")).code()).isEqualTo("INVALID_SOURCE");
        assertThat(rejected(source("c24.items", "EXT_DB", " code")).code()).isEqualTo("INVALID_SOURCE");
        assertThat(rejected(source("c24.items", "EXT_DB", "")).code()).isEqualTo("INVALID_SOURCE");
        assertThat(rejected(source("c24.items", "EXT_DB", "code; drop table x")).code()).isEqualTo("ORDER_COLUMN_NOT_FOUND");
        assertThat(rejected(source("c24.items", "EXT_DB", "code", "code")).code()).isEqualTo("INVALID_SOURCE");
    }
}
