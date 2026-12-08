package com.altumlab.tabnit.connect;

import java.util.Set;

/**
 * 데이터베이스의 소스에 붙을 때의 TLS (D2 AD-590, 카드 C-39). 설치 설정이 정한다: 소스마다 정하지 않는다.
 *
 * <p>정하지 않으면 앞과 같다: PostgreSQL 은 드라이버의 기본 (서버가 받으면 암호화하되 인증서를 확인하지 않고, 받지 않으면
 * 평문), Oracle 은 평문 (TCP)이다. 그때는 망의 중간에서 비밀번호와 표의 내용이 보일 수 있다: 믿는 망 안에서만 쓴다.
 *
 * @param postgresSslMode PostgreSQL 드라이버의 sslmode. null 이면 정하지 않는다. {@code verify-full} 이 서버의 인증서와
 *        이름까지 확인한다
 * @param postgresRootCert 서버의 인증서를 확인할 때 믿는 인증 기관의 인증서 파일의 경로. null 이면 드라이버의 기본 자리
 * @param oracleTcps Oracle 에 TLS (TCPS)로 붙는가. 서버의 인증서는 JVM 이 믿는 인증 기관으로 확인한다
 */
public record DatabaseTls(String postgresSslMode, String postgresRootCert, boolean oracleTcps) {

    /** 정하지 않은 것. */
    public static final DatabaseTls NONE = new DatabaseTls(null, null, false);

    private static final Set<String> SSL_MODES = Set.of("disable", "allow", "prefer", "require", "verify-ca", "verify-full");

    public DatabaseTls {
        postgresSslMode = postgresSslMode == null || postgresSslMode.isBlank() ? null : postgresSslMode.strip();
        postgresRootCert = postgresRootCert == null || postgresRootCert.isBlank() ? null : postgresRootCert.strip();
        if (postgresSslMode != null && !SSL_MODES.contains(postgresSslMode)) {
            throw new IllegalArgumentException("PostgreSQL 의 소스의 sslmode 설정이 틀렸습니다: " + postgresSslMode
                    + ". disable, allow, prefer, require, verify-ca, verify-full 가운데 하나를 적으세요.");
        }
    }
}
