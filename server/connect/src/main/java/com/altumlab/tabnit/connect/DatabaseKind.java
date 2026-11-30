package com.altumlab.tabnit.connect;

/**
 * 받는 데이터베이스의 종류 (D2 AD-489). 지금은 PostgreSQL 하나다: 드라이버를 제품이 이미 쓴다.
 * 다른 종류 (SQL Server, Oracle, MariaDB, MySQL)는 드라이버를 들이는 카드 (C-24)에서 더한다.
 */
public enum DatabaseKind {

    POSTGRESQL
}
