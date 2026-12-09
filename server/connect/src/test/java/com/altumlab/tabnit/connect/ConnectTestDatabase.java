package com.altumlab.tabnit.connect;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * connect 시험이 함께 쓰는 실제 PostgreSQL. 빈 컨테이너에 스키마 변경 파일을 처음부터 적용한다.
 *
 * <p>변경 파일은 api 모듈 한 곳에 있다 (D2 AD-46). connect 는 api 에 의존할 수 없으므로 시험에서만 파일 경로로 읽는다.
 * 같은 컨테이너를 연결 테스트가 붙는 "밖의 데이터베이스"로도 쓴다: 주소, 사용자, 비밀번호는 컨테이너가 준 것이다.
 */
final class ConnectTestDatabase {

    private static final String MIGRATIONS = "filesystem:../api/src/main/resources/db/migration";

    private static final PostgreSQLContainer CONTAINER = start();

    private static final DataSource DATA_SOURCE = new DriverManagerDataSource(CONTAINER.getJdbcUrl(), CONTAINER.getUsername(),
            CONTAINER.getPassword());

    private ConnectTestDatabase() {
    }

    static DataSource dataSource() {
        return DATA_SOURCE;
    }

    static String host() {
        return CONTAINER.getHost();
    }

    static int port() {
        return CONTAINER.getMappedPort(5432);
    }

    static String database() {
        return CONTAINER.getDatabaseName();
    }

    static String username() {
        return CONTAINER.getUsername();
    }

    static String password() {
        return CONTAINER.getPassword();
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer container = new PostgreSQLContainer(com.altumlab.tabnit.common.testing.TestDatabaseImage.get());
        container.start();
        Flyway.configure()
                .dataSource(container.getJdbcUrl(), container.getUsername(), container.getPassword())
                .locations(MIGRATIONS)
                .load()
                .migrate();
        return container;
    }
}
