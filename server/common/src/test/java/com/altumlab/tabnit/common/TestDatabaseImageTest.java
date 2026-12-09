package com.altumlab.tabnit.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.altumlab.tabnit.common.testing.TestDatabaseImage;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 제품의 데이터베이스의 이미지 (deploy/db/Dockerfile. 카드 M-13, D2 AD-609): 공식 PostgreSQL 18 이고 pgvector 확장이 들어
 * 있다. 확장은 들어 있을 뿐 켜져 있지 않다 (켜는 것은 그 표를 만드는 스키마 변경 파일이 한다).
 */
class TestDatabaseImageTest {

    @Test
    void 데이터베이스의_이미지는_PostgreSQL_18_이고_pgvector_확장을_켤_수_있다() throws Exception {
        try (PostgreSQLContainer container = new PostgreSQLContainer(TestDatabaseImage.get())) {
            container.start();
            try (Connection connection = DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(), container.getPassword());
                    Statement sql = connection.createStatement()) {
                try (ResultSet version = sql.executeQuery("show server_version_num")) {
                    version.next();
                    assertThat(version.getInt(1) / 10000).isEqualTo(18);
                }
                // 들어 있지만 켜져 있지 않다.
                try (ResultSet available = sql.executeQuery("select default_version, installed_version from pg_available_extensions"
                        + " where name = 'vector'")) {
                    assertThat(available.next()).isTrue();
                    assertThat(available.getString(1)).isEqualTo("1.0.0");
                    assertThat(available.getString(2)).isNull();
                }
                // 켜면 벡터의 형식과 코사인 거리의 셈이 된다: 같은 방향은 0, 직각은 1.
                sql.execute("create extension vector");
                try (ResultSet distance = sql.executeQuery("select '[1,0]'::vector <=> '[2,0]'::vector, '[1,0]'::vector <=> '[0,3]'::vector")) {
                    distance.next();
                    assertThat(distance.getDouble(1)).isZero();
                    assertThat(distance.getDouble(2)).isEqualTo(1.0);
                }
            }
        }
    }
}
