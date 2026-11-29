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
 * C-24 수용 기준: 데이터베이스의 표 하나를 읽는다. 같은 표는 언제 읽어도 같은 차례, 같은 글자다 (D2 AD-490, D7 "소스에서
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
