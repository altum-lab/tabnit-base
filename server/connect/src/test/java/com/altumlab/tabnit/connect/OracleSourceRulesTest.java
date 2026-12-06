package com.altumlab.tabnit.connect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * C-38 (D2 AD-563): Oracle 의 소스의 정의의 규칙과 비밀 값을 보낼 곳. Oracle 없이 돈다: 늘 도는 시험이다. 실제 Oracle 에
 * 붙는 것은 {@link OracleConnectorTest} 가 야간 실행에서 본다. 이름과 값은 지어낸 것이다.
 */
class OracleSourceRulesTest {

    private static SourceDefinition oracle(String host, int port, String service, String table) {
        return SourceDefinition.database("ora-rules", "ora", DatabaseKind.ORACLE, host, port, service, table, "reader", "ORA_DB", "in");
    }

    @Test
    void 서비스_이름에는_점을_쓸_수_있고_표의_이름의_규칙은_다른_데이터베이스와_같다() {
        oracle("db.example.invalid", 1521, "FREEPDB1", "HR.EMPLOYEES").validate();
        oracle("db.example.invalid", 1521, "orcl.example.invalid", "items").validate();
        for (String service : new String[] { "", ".orcl", "orcl.", "orcl..x", "orcl/x", "orcl x", "orcl?x", "orcl@x", "a".repeat(129) }) {
            assertThatThrownBy(() -> oracle("db.example.invalid", 1521, service, "items").validate()).as(service)
                .isInstanceOfSatisfying(SourceRejectedException.class, e -> assertThat(e.field()).isEqualTo("database"));
        }
        assertThatThrownBy(() -> oracle("db.example.invalid", 1521, "FREEPDB1", "a.b.c").validate())
            .isInstanceOfSatisfying(SourceRejectedException.class, e -> assertThat(e.field()).isEqualTo("table"));
        // PostgreSQL 의 데이터베이스의 이름에는 점을 받지 않는다 (앞과 같다).
        assertThatThrownBy(() -> SourceDefinition
            .database("ora-rules", "pg", DatabaseKind.POSTGRESQL, "db.example.invalid", 5432, "erp.x", "items", "reader", "PG_DB", "in")
            .validate()).isInstanceOf(SourceRejectedException.class);
    }

    @Test
    void 붙는_곳은_oracle_의_방식으로_적고_기본_포트는_1521_이다() {
        assertThat(ConnectionTester.targetOf(oracle("DB.Example.Invalid", 1521, "FREEPDB1", "items"))).isEqualTo("oracle://db.example.invalid:1521");
        assertThat(ConnectionTester.canonicalTarget("oracle://db.example.invalid")).isEqualTo("oracle://db.example.invalid:1521");
        assertThat(ConnectionTester.canonicalTarget("ORACLE://db.example.invalid:1522")).isEqualTo("oracle://db.example.invalid:1522");
        // 데이터베이스의 보낼 곳에는 경로 (서비스 이름)를 적지 않는다.
        assertThat(ConnectionTester.canonicalTarget("oracle://db.example.invalid:1521/FREEPDB1")).isNull();
        // 같은 호스트와 포트여도 종류가 다르면 다른 곳이다.
        assertThat(ConnectionTester.targetOf(oracle("db.example.invalid", 5432, "FREEPDB1", "items")))
            .isNotEqualTo(ConnectionTester.canonicalTarget("postgresql://db.example.invalid:5432"));
    }

    @Test
    void 비밀_값이_다른_종류의_곳에_묶여_있으면_붙어_보지_않고_알린다() {
        ConnectionTester tester = new ConnectionTester(
                name -> Optional.of(new SourceSecret("made-up-password-38", "postgresql://db.example.invalid:1521")), Duration.ofSeconds(1));

        ConnectionTestResult result = tester.test(oracle("db.example.invalid", 1521, "FREEPDB1", "items"));

        assertThat(result.code()).isEqualTo("SECRET_NOT_ALLOWED");
        assertThat(result.message()).doesNotContain("made-up-password-38");
    }
}
