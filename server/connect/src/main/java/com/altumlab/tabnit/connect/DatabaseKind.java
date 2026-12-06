package com.altumlab.tabnit.connect;

/**
 * 받는 데이터베이스의 종류 (D2 AD-489, AD-563). PostgreSQL 과 Oracle 이다. PostgreSQL 의 드라이버는 제품이 이미 쓰는 것이고,
 * Oracle 의 드라이버 (ojdbc11)는 카드 C-38 에서 들였다. 다른 종류 (SQL Server, MariaDB, MySQL)는 받지 않는다.
 *
 * <p>종류마다 다른 것 (붙는 주소, 제한 시간을 거는 법, 오류를 가리는 법, 값을 글자로 적는 법)은 {@link ConnectionTester} 와
 * {@link TableCollector} 가 종류로 갈라 한다. Oracle 에서 확인한 동작은 그 자리에 적혀 있다.
 */
public enum DatabaseKind {

    POSTGRESQL("postgresql", 5432),

    ORACLE("oracle", 1521);

    private final String scheme;

    private final int defaultPort;

    DatabaseKind(String scheme, int defaultPort) {
        this.scheme = scheme;
        this.defaultPort = defaultPort;
    }

    /** 비밀 값을 보낼 곳을 적을 때의 방식 (예: oracle://호스트:포트). 소문자다. */
    String scheme() {
        return this.scheme;
    }

    /** 보낼 곳에 포트를 적지 않았을 때의 포트. */
    int defaultPort() {
        return this.defaultPort;
    }
}
