package com.altumlab.tabnit.connect;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Optional;
import java.util.Properties;
import javax.net.ssl.SSLException;

/**
 * 소스의 연결을 시험한다 (카드 C-23, D7 "소스", D2 AD-489). 밖의 시스템에 실제로 붙어 본다: 데이터베이스는 로그인해
 * 표를 읽을 수 있는지, REST API 는 주소가 2xx 로 답하는지 본다. 자료를 읽어 오지는 않는다.
 *
 * <p>실패하면 까닭을 코드와 문구로 알린다. 비밀 값과, 밖의 시스템이 준 문구 (오류의 글, 답의 본문)는 결과에 담지 않는다.
 * 다른 주소로 옮기라는 답은 따라가지 않는다.
 */
public class ConnectionTester {

    private final SecretLookup secrets;

    private final Duration timeout;

    /**
     * @param secrets 설치 설정의 비밀 값을 이름으로 찾는 길
     * @param timeout 붙는 데와 답을 기다리는 데에 저마다 주는 시간
     */
    public ConnectionTester(SecretLookup secrets, Duration timeout) {
        this(secrets, timeout, DatabaseTls.NONE);
    }

    /**
     * @param tls 데이터베이스의 소스에 붙을 때의 TLS (D2 AD-590)
     */
    public ConnectionTester(SecretLookup secrets, Duration timeout, DatabaseTls tls) {
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("연결 테스트의 제한 시간은 0 보다 커야 합니다: " + timeout);
        }
        this.secrets = secrets;
        this.timeout = timeout;
        this.tls = java.util.Objects.requireNonNull(tls, "TLS 의 설정은 반드시 있어야 합니다");
    }

    private final DatabaseTls tls;

    /** PostgreSQL 의 소스에 TLS 를 꼭 쓰게 정했는가 (require, verify-ca, verify-full). */
    private boolean tlsRequired() {
        String mode = this.tls.postgresSslMode();
        return mode != null && (mode.equals("require") || mode.startsWith("verify-"));
    }

    private static boolean causedByTls(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof javax.net.ssl.SSLException) {
                return true;
            }
        }
        return false;
    }

    /** 그 정의대로 붙어 본다. 정의가 틀렸으면 붙어 보지 않는다 (INVALID_SOURCE). */
    public ConnectionTestResult test(SourceDefinition definition) {
        Access access = access(definition);
        if (access.refusal() != null) {
            return access.refusal();
        }
        return switch (definition.kind()) {
            case DATABASE -> testDatabase(definition, access.secret());
            case REST_API -> testRestApi(definition, access.secret());
        };
    }

    /**
     * 붙어 봐도 되는가를 본 결과. 붙으면 안 되면 그 까닭이 있고, 되면 보낼 비밀 값이 있다 (비밀 값이 없는 소스는 null).
     */
    record Access(String secret, ConnectionTestResult refusal) {
    }

    /**
     * 정의가 규칙에 맞는지와, 비밀 값을 이 소스가 붙는 곳으로 보내도 되는지를 본다. 밖의 시스템에는 붙지 않는다.
     * 연결 테스트와 읽어 오기가 같은 확인을 지난다.
     */
    Access access(SourceDefinition definition) {
        try {
            definition.validate();
        }
        catch (SourceRejectedException e) {
            return new Access(null, ConnectionTestResult.failed("INVALID_SOURCE", e.getMessage()));
        }
        ConnectionTestResult refusal = secretRefusal(definition);
        if (refusal != null) {
            return new Access(null, refusal);
        }
        return new Access(definition.secretName() == null ? null : this.secrets.find(definition.secretName()).orElseThrow().value(), null);
    }

    /** 비밀 값을 보내면 안 되는 까닭. 보내도 되거나 비밀 값이 없는 소스이면 null 이다. */
    private ConnectionTestResult secretRefusal(SourceDefinition definition) {
        String secret = null;
        if (definition.secretName() != null) {
            Optional<SourceSecret> found = this.secrets.find(definition.secretName());
            if (found.isEmpty() || found.get().value() == null || found.get().value().isEmpty()) {
                return ConnectionTestResult.failed("SECRET_MISSING", "설치 설정에 비밀 값 " + definition.secretName()
                        + " 이(가) 없습니다. 서버를 운영하는 사람이 설치 설정에 그 이름으로 값을 넣고 앱을 다시 띄운 뒤 다시 시험하세요.");
            }
            // 비밀 값은 설치 설정이 정한 곳 (종류, 방식, 호스트, 포트. REST API 는 경로의 앞머리도 적을 수 있다)에만 보낸다.
            // 붙어 보기 전에 본다: 다른 곳에는 값이 가지 않는다. 적지 않았거나 꼴이 틀린 것도 보내지 않는 쪽으로 닫는다.
            String allowed = found.get().target();
            if (allowed == null || allowed.isBlank()) {
                return ConnectionTestResult.failed("SECRET_NOT_ALLOWED", "설치 설정에 비밀 값 " + definition.secretName()
                        + " 을(를) 보낼 수 있는 곳이 적혀 있지 않아 보내지 않았습니다. 서버를 운영하는 사람이 설치 설정에 그 값을 보낼 곳을"
                        + " 함께 적고 앱을 다시 띄운 뒤 다시 시험하세요.");
            }
            Bound bound = bound(allowed);
            if (bound == null) {
                return ConnectionTestResult.failed("SECRET_NOT_ALLOWED", "설치 설정에 적힌 비밀 값 " + definition.secretName()
                        + " 을(를) 보낼 곳의 꼴이 틀려 보내지 않았습니다. 서버를 운영하는 사람이 postgresql://호스트:포트 또는 oracle://호스트:포트"
                        + " (데이터베이스나 서비스의 이름 없이)나 https://호스트 또는 https://호스트/경로 의 꼴로 고쳐 적고 앱을 다시 띄운 뒤 다시 시험하세요. 경로에는"
                        + " 영어 글자, 숫자, 점, 밑줄, 물결표, 붙임표만 씁니다.");
            }
            if (!targetOf(definition).equals(bound.origin())) {
                return ConnectionTestResult.failed("SECRET_NOT_ALLOWED", "비밀 값 " + definition.secretName()
                        + " 은(는) 이 소스가 붙는 곳으로 보낼 수 없게 설치 설정에 묶여 있어 보내지 않았습니다. 소스의 종류, 주소의 방식"
                        + " (http, https), 호스트, 포트가 맞는지 확인하거나, 서버를 운영하는 사람에게 설치 설정의 그 값을 보낼 곳을 확인해"
                        + " 달라고 하세요.");
            }
            // 경로까지 묶은 값은 그 경로와 그 아래의 주소에만 보낸다. 글자 그대로 견준다: 돌아가는 마디 (. 과 ..), 퍼센트로
            // 적은 글자, 빈 마디가 든 주소는 그 서버가 다른 경로로 읽을 수 있으므로 경로에 묶인 값을 보내지 않는다.
            if (bound.path() != null && !under(bound.path(), SourceDefinition.address(definition.url()).getRawPath())) {
                return ConnectionTestResult.failed("SECRET_NOT_ALLOWED", "비밀 값 " + definition.secretName()
                        + " 은(는) 설치 설정에 정한 경로와 그 아래의 주소에만 보낼 수 있게 묶여 있어 보내지 않았습니다. 소스의 주소의 경로가"
                        + " 맞는지 (경로에는 영어 글자, 숫자, 점, 밑줄, 물결표, 붙임표만 쓰고 . 이나 .. 인 마디가 없어야 합니다) 확인하거나,"
                        + " 서버를 운영하는 사람에게 설치 설정의 그 값을 보낼 곳을 확인해 달라고 하세요.");
            }
            secret = found.get().value();
        }
        return null;
    }

    /** 소스가 붙는 곳을 한 가지 꼴로 적는다: 방식://호스트:포트 (소문자). 정의는 규칙을 지난 것이다. */
    static String targetOf(SourceDefinition definition) {
        if (definition.kind() == SourceKind.DATABASE) {
            return target(definition.databaseKind().scheme(), definition.host(), definition.port());
        }
        URI address = SourceDefinition.address(definition.url());
        return target(address.getScheme(), address.getHost(), address.getPort());
    }

    /**
     * 설치 설정이 비밀 값을 묶은 곳.
     *
     * @param origin 방식://호스트:포트 (소문자)
     * @param path 경로의 앞머리 (빗금으로 시작하고 빗금으로 끝나지 않는다). 적지 않았으면 null: 그 호스트의 어느 경로에든 보낸다
     */
    record Bound(String origin, String path) {
    }

    /** 묶음에 쓸 수 있는 경로: 마디마다 영어 글자, 숫자, 점, 밑줄, 물결표, 붙임표. 퍼센트로 적은 글자와 빈 마디가 없다. */
    private static final java.util.regex.Pattern PLAIN_PATH = java.util.regex.Pattern.compile("(/[A-Za-z0-9._~-]+)+");

    /** 묶음에 쓸 수 있는 경로이고 돌아가는 마디 (. 과 ..)가 없는가. */
    private static boolean plain(String path) {
        if (path == null || !PLAIN_PATH.matcher(path).matches()) {
            return false;
        }
        for (String segment : path.substring(1).split("/")) {
            if (segment.equals(".") || segment.equals("..")) {
                return false;
            }
        }
        return true;
    }

    /** 주소의 경로가 묶은 경로와 같거나 그 아래인가. 마디의 경계에서 견준다 (/rows 는 /rowsx 를 품지 않는다). 끝의 빗금 하나는 뗀다. */
    private static boolean under(String prefix, String path) {
        String trimmed = path != null && path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        return plain(trimmed) && (trimmed.equals(prefix) || trimmed.startsWith(prefix + "/"));
    }

    /**
     * 설치 설정에 적은 보낼 곳을 읽는다. 꼴이 틀리면 null 이다 (어느 소스와도 같지 않다). 방식은 postgresql, oracle, http, https 만이다.
     * 물음표 뒤, 조각, 아이디와 비밀번호를 적지 않는다. 경로는 http 와 https 에만, 묶음에 쓸 수 있는 꼴로만 적는다 (AD-493 의 (사)).
     */
    static Bound bound(String configured) {
        URI uri;
        try {
            uri = new URI(configured.strip());
        }
        catch (java.net.URISyntaxException e) {
            return null;
        }
        if (uri.getScheme() == null || uri.getHost() == null || uri.getHost().isEmpty() || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            return null;
        }
        String origin = target(uri.getScheme(), uri.getHost(), uri.getPort());
        if (origin == null) {
            return null;
        }
        String path = uri.getRawPath();
        if (path == null || path.isEmpty() || path.equals("/")) {
            return new Bound(origin, null);
        }
        String prefix = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        if (databaseKindOf(uri.getScheme()) != null || !plain(prefix)) {
            return null;
        }
        return new Bound(origin, prefix);
    }

    /** 경로 없이 적은 보낼 곳을 한 가지 꼴 (방식://호스트:포트)로 옮긴다. 꼴이 틀렸거나 경로를 적었으면 null 이다. */
    static String canonicalTarget(String configured) {
        Bound bound = bound(configured);
        return bound == null || bound.path() != null ? null : bound.origin();
    }

    /** 포트를 적지 않았으면 그 방식의 기본 포트다. 모르는 방식이나 범위 밖의 포트이면 null 이다. */
    private static String target(String scheme, String host, int port) {
        String lower = scheme.toLowerCase(java.util.Locale.ROOT);
        DatabaseKind database = databaseKindOf(lower);
        int fallback = database != null ? database.defaultPort() : switch (lower) {
            case "http" -> 80;
            case "https" -> 443;
            default -> 0;
        };
        int effective = port < 0 ? fallback : port;
        if (fallback == 0 || effective < 1 || effective > 65535) {
            return null;
        }
        return lower + "://" + host.toLowerCase(java.util.Locale.ROOT) + ":" + effective;
    }

    /** 그 방식으로 적는 데이터베이스의 종류. 데이터베이스의 방식이 아니면 null 이다. */
    private static DatabaseKind databaseKindOf(String scheme) {
        for (DatabaseKind kind : DatabaseKind.values()) {
            if (kind.scheme().equalsIgnoreCase(scheme)) {
                return kind;
            }
        }
        return null;
    }

    // ── 데이터베이스 ─────────────────────────────────────────────────────────────

    private ConnectionTestResult testDatabase(SourceDefinition definition, String password) {
        boolean readable = false;
        try (Connection connection = open(definition, password, "tabnit-connection-test")) {
            try (Statement statement = connection.createStatement()) {
                // 질의의 제한 시간은 따로 두지 않는다: 답을 기다리는 제한 (socketTimeout)이 건다.
                // 행을 읽어 오지 않는다: 표가 있고 읽을 권한이 있는지만 본다.
                // Oracle 은 참·거짓의 값을 조건에 그대로 쓰지 못하는 버전이 있다: 늘 거짓인 견줌으로 적는다.
                statement.execute("select 1 from " + quoted(definition.table())
                        + (definition.databaseKind() == DatabaseKind.ORACLE ? " where 1 = 0" : " where false"));
            }
            readable = true;
        }
        catch (SQLException e) {
            // 표를 읽은 뒤 연결을 닫다가 난 오류는 시험의 결과를 바꾸지 않는다.
            if (!readable) {
                return failure(definition, e);
            }
        }
        return ConnectionTestResult.succeeded("데이터베이스에 붙어 표 " + definition.table() + " 을(를) 읽을 수 있습니다.");
    }

    /** 데이터베이스에 읽기만 하는 연결로 붙는다. 연결 테스트와 읽어 오기가 함께 쓴다. */
    Connection open(SourceDefinition definition, String password, String applicationName) throws SQLException {
        return open(definition, password, applicationName, this.timeout, null);
    }

    /**
     * @param readTimeout 답을 기다리는 데에 주는 시간. 표를 읽어 올 때는 연결 테스트보다 길게 준다 (느린 표와 뷰가 있다)
     * @param maxResultBuffer 드라이버가 한 번에 받아 두는 결과의 크기의 한도 (바이트). 없으면 드라이버의 기본
     */
    Connection open(SourceDefinition definition, String password, String applicationName, Duration readTimeout, Long maxResultBuffer)
            throws SQLException {
        if (definition.databaseKind() == DatabaseKind.ORACLE) {
            return openOracle(definition, password, applicationName, readTimeout);
        }
        // 드라이버는 초로 받는다: 초 아래는 올린다 (500ms 는 1초).
        long seconds = Math.max(1, this.timeout.plusMillis(999).toSeconds());
        long readSeconds = Math.max(1, readTimeout.plusMillis(999).toSeconds());
        Properties properties = new Properties();
        if (definition.username() != null) {
            properties.setProperty("user", definition.username());
        }
        if (password != null) {
            properties.setProperty("password", password);
        }
        // 붙는 데와 답을 기다리는 데의 제한 시간 (초). 어느 쪽이 걸려도 소켓의 시간 초과로 끝난다: 그래서 TIMEOUT 으로 가른다.
        properties.setProperty("connectTimeout", String.valueOf(seconds));
        properties.setProperty("socketTimeout", String.valueOf(readSeconds));
        if (maxResultBuffer != null) {
            // 아주 큰 값이나 아주 큰 묶음을 드라이버가 통째로 메모리에 받지 않게 한다.
            properties.setProperty("maxResultBuffer", String.valueOf(maxResultBuffer));
        }
        // 로그인까지의 전체 시간. 위의 둘보다 먼저 끝나면 까닭을 알 수 없는 오류가 되어 닿지 않음과 섞인다: 그래서 넉넉히
        // 둔다 (붙기, 로그인의 오가는 글마다 위의 제한이 따로 걸린다. 이것은 그 모두의 덮개다).
        properties.setProperty("loginTimeout", String.valueOf(seconds * 4));
        properties.setProperty("ApplicationName", applicationName);
        // 설치 설정이 TLS 를 정했으면 그대로 건다 (D2 AD-590). verify-full 이면 서버의 인증서와 이름을 확인하고, 맞지 않으면
        // 붙지 않는다 (비밀번호를 보내기 전이다).
        if (this.tls.postgresSslMode() != null) {
            properties.setProperty("sslmode", this.tls.postgresSslMode());
            if (this.tls.postgresRootCert() != null) {
                properties.setProperty("sslrootcert", this.tls.postgresRootCert());
            }
        }
        // 호스트와 데이터베이스의 이름은 정의의 규칙이 주소의 다른 자리로 번지는 글자를 막았다.
        String jdbcUrl = "jdbc:postgresql://" + definition.host() + ":" + definition.port() + "/" + definition.database();
        Connection connection = DriverManager.getConnection(jdbcUrl, properties);
        try {
            connection.setReadOnly(true);
        }
        catch (SQLException e) {
            connection.close();
            throw e;
        }
        return connection;
    }

    /**
     * Oracle 에 붙는다 (카드 C-38, D2 AD-563). 주소는 서비스 이름의 꼴이다: jdbc:oracle:thin:@//호스트:포트/서비스.
     *
     * <p>실제 Oracle (Oracle Database Free 23, 드라이버 ojdbc11 23.26)에서 확인한 것:
     * <ul>
     * <li>붙는 데의 제한은 {@code oracle.net.CONNECT_TIMEOUT}, 답을 기다리는 데의 제한은 {@code oracle.jdbc.ReadTimeout} 이다
     * (둘 다 밀리초). 답을 기다리다 걸리면 소켓의 시간 초과가 까닭으로 달려 온다: PostgreSQL 과 같이 TIMEOUT 으로 가른다.
     * <li><b>{@code setReadOnly(true)} 는 쓰기를 막지 않는다</b> (알림일 뿐이다). 읽기 전용 트랜잭션
     * ({@code set transaction read only})은 걸지 않는다: 방금 고친 표를 읽으면 ORA-01466 으로 거부되는 일이 있다. 이 커넥터가
     * 보내는 것은 정해진 조회문 하나뿐이고, Oracle 은 조회문 하나를 한 시점의 것으로 읽는다.
     * <li>드라이버가 받아 두는 결과의 크기를 거는 설정 (PostgreSQL 의 maxResultBuffer)은 없다: 크기는 읽으면서 센다.
     * </ul>
     */
    private Connection openOracle(SourceDefinition definition, String password, String applicationName, Duration readTimeout)
            throws SQLException {
        Properties properties = new Properties();
        if (definition.username() != null) {
            properties.setProperty("user", definition.username());
        }
        if (password != null) {
            properties.setProperty("password", password);
        }
        properties.setProperty("oracle.net.CONNECT_TIMEOUT", String.valueOf(Math.max(1, this.timeout.toMillis())));
        properties.setProperty("oracle.jdbc.ReadTimeout", String.valueOf(Math.max(1, readTimeout.toMillis())));
        // 그 데이터베이스의 세션 목록에 보이는 프로그램의 이름.
        properties.setProperty("v$session.program", applicationName);
        // 호스트와 서비스 이름은 정의의 규칙이 주소의 다른 자리로 번지는 글자를 막았다.
        // 설치 설정이 TLS 를 정했으면 TCPS 로 붙는다 (D2 AD-590): 서버의 인증서를 JVM 이 믿는 인증 기관으로 확인한다.
        String jdbcUrl = "jdbc:oracle:thin:@" + (this.tls.oracleTcps() ? "tcps:" : "") + "//" + definition.host() + ":"
                + definition.port() + "/" + definition.database();
        Connection connection = DriverManager.getConnection(jdbcUrl, properties);
        try {
            connection.setReadOnly(true);
        }
        catch (SQLException e) {
            connection.close();
            throw e;
        }
        return connection;
    }

    /** 표의 이름을 따옴표로 감싼다. 이름의 글자는 정의의 규칙이 이미 좁혔다 (영어 글자, 숫자, 밑줄, 달러, 점 하나). */
    static String quoted(String table) {
        StringBuilder sql = new StringBuilder();
        for (String part : table.split("\\.")) {
            if (!sql.isEmpty()) {
                sql.append('.');
            }
            sql.append('"').append(part.replace("\"", "\"\"")).append('"');
        }
        return sql.toString();
    }

    /** 그 실패를 가려 알린다. 이 설치의 TLS 의 설정을 안다. */
    ConnectionTestResult failure(SourceDefinition definition, SQLException e) {
        return databaseFailure(definition, e, tlsRequired());
    }

    static ConnectionTestResult databaseFailure(SourceDefinition definition, SQLException e) {
        return databaseFailure(definition, e, false);
    }

    private static ConnectionTestResult databaseFailure(SourceDefinition definition, SQLException e, boolean tlsRequired) {
        if (definition.databaseKind() == DatabaseKind.ORACLE) {
            return oracleFailure(definition, e);
        }
        // 드라이버가 준 문구는 담지 않는다: 상태 코드로만 가른다.
        String state = e.getSQLState() == null ? "" : e.getSQLState();
        if (timedOut(e)) {
            return ConnectionTestResult.failed("TIMEOUT", "데이터베이스가 제한 시간 안에 답하지 않았습니다. 호스트와 포트, 방화벽을 확인하세요."
                    + " 붙기는 하는데 표나 뷰가 느린 것이면 서버를 운영하는 사람에게 제한 시간 (설치 설정)을 확인해 달라고 하세요.");
        }

        // 설치 설정이 TLS 를 요구하는데 TLS 로 붙지 못했다 (서버가 TLS 를 받지 않는다, 인증서를 확인하지 못했다): 로그인의
        // 실패와 가려 알린다 (D2 AD-590). 드라이버는 서버가 TLS 를 받지 않는 것을 08004 로, 인증서의 문제를 TLS 의 예외를
        // 품은 오류로 알린다.
        if (tlsRequired && (causedByTls(e) || state.equals("08004") && e.getMessage() != null && e.getMessage().contains("SSL"))) {
            return ConnectionTestResult.failed("FAILED", "데이터베이스에 TLS 로 붙지 못했습니다. 이 설치는 데이터베이스의 소스에 TLS 를"
                    + " 요구합니다 (설치 설정 tabnit.sources.postgresql-sslmode): 그 데이터베이스가 TLS 를 받는지, 인증서를 확인하는"
                    + " 설정이면 믿는 인증 기관의 인증서 (tabnit.sources.postgresql-sslrootcert)와 호스트의 이름이 맞는지 서버를 운영하는"
                    + " 사람에게 확인하세요.");
        }
        // 08004: 서버가 붙는 것을 거부했다. 드라이버는 서버가 비밀번호를 요구했는데 주지 않은 것도 이 코드로 알린다.
        if (state.startsWith("28") || state.equals("08004")) {
            return ConnectionTestResult.failed("AUTH_FAILED", "데이터베이스가 로그인을 받지 않았습니다. 로그인할 이름과, 설치 설정에 둔 비밀 값이"
                    + " 맞는지 확인하세요. 비밀번호가 필요한 데이터베이스이면 소스에 비밀 값의 이름을 적었는지도 확인하세요.");
        }
        if (state.equals("3D000")) {
            return ConnectionTestResult.failed("NOT_FOUND",
                    "데이터베이스 " + definition.database() + " 이(가) 그 서버에 없습니다. 데이터베이스의 이름을 확인하세요.");
        }
        if (state.equals("42P01") || state.equals("3F000")) {
            return ConnectionTestResult.failed("NOT_FOUND",
                    "표 " + definition.table() + " 이(가) 그 데이터베이스에 없습니다. 표와 스키마의 이름을 확인하세요. 이름은 적은"
                            + " 그대로 찾습니다 (대문자와 소문자를 가립니다).");
        }
        if (state.equals("42501")) {
            return ConnectionTestResult.failed("AUTH_FAILED",
                    "표 " + definition.table() + " 을(를) 읽을 권한이 없습니다. 로그인한 이름에 읽을 권한을 주세요.");
        }
        if (state.startsWith("08")) {
            return ConnectionTestResult.failed("UNREACHABLE", "데이터베이스 서버에 닿지 않습니다. 호스트와 포트, 서버가 떠 있는지, 방화벽을 확인하세요.");
        }
        // 상태 코드는 밖의 서버가 준 글자다: 코드의 꼴 (다섯 글자)일 때만 싣는다.
        return ConnectionTestResult.failed("FAILED", "데이터베이스가 오류로 답했습니다 (상태 코드 "
                + (state.matches("[0-9A-Z]{5}") ? state : "없음") + "). 소스의 항목을 확인하세요.");
    }

    /**
     * Oracle 의 오류를 가른다. 드라이버가 준 문구는 담지 않는다: 오류 번호 (ORA-번호)로 가른다. Oracle 의 상태 코드는 거칠다
     * (로그인 실패와 그 밖의 여럿이 같은 코드다). 번호는 실제 Oracle 에서 확인한 것이다 (D2 AD-563).
     */
    private static ConnectionTestResult oracleFailure(SourceDefinition definition, SQLException e) {
        int code = e.getErrorCode();
        // 12170: 붙는 데의 제한 시간. 18730: 답을 기다리는 데의 제한 시간 (소켓의 시간 초과가 까닭으로 달려 온다).
        if (timedOut(e) || e instanceof java.sql.SQLTimeoutException || code == 12170 || code == 18730) {
            return ConnectionTestResult.failed("TIMEOUT", "데이터베이스가 제한 시간 안에 답하지 않았습니다. 호스트와 포트, 방화벽을 확인하세요."
                    + " 붙기는 하는데 표나 뷰가 느린 것이면 서버를 운영하는 사람에게 제한 시간 (설치 설정)을 확인해 달라고 하세요.");
        }
        // 1017: 이름이나 비밀번호가 틀렸다 (비밀번호 없이 붙은 것도 이 번호다). 1005: 비밀번호가 비었다. 28000: 잠긴 계정.
        // 28001: 비밀번호의 기한이 지났다. 1045: 붙을 권한이 없다.
        if (code == 1017 || code == 1005 || code == 28000 || code == 28001 || code == 1045) {
            return ConnectionTestResult.failed("AUTH_FAILED", "데이터베이스가 로그인을 받지 않았습니다. 로그인할 이름과, 설치 설정에 둔 비밀 값이"
                    + " 맞는지 확인하세요. 소스에 비밀 값의 이름을 적었는지, 그 계정이 잠기거나 비밀번호의 기한이 지나지 않았는지도 확인하세요.");
        }
        // 12514, 12505: 그 서버가 그 서비스 (또는 SID)를 모른다.
        if (code == 12514 || code == 12505) {
            return ConnectionTestResult.failed("NOT_FOUND", "서비스 " + definition.database() + " 이(가) 그 서버에 없습니다. Oracle 은"
                    + " 데이터베이스의 이름 자리에 서비스 이름을 넣습니다 (SID 가 아닙니다). 서비스 이름을 확인하세요.");
        }
        // 942: 표나 뷰가 없다. Oracle 은 읽을 권한이 없는 표도 이 번호로 알린다 (있는지를 알려 주지 않는다).
        if (code == 942) {
            return ConnectionTestResult.failed("NOT_FOUND", "표 " + definition.table() + " 이(가) 그 데이터베이스에 없거나, 로그인한 이름에"
                    + " 읽을 권한이 없습니다. 표와 스키마 (소유자)의 이름을 확인하세요. 이름은 적은 그대로 찾습니다 (대문자와 소문자를"
                    + " 가립니다): 따옴표 없이 만든 표는 대문자로 적습니다 (예: HR.EMPLOYEES).");
        }
        if (code == 1031) {
            return ConnectionTestResult.failed("AUTH_FAILED",
                    "표 " + definition.table() + " 을(를) 읽을 권한이 없습니다. 로그인한 이름에 읽을 권한을 주세요.");
        }
        // 12541: 듣는 것이 없다. 17002: 주고받다 끊겼다. 그 밖에 08 로 시작하는 상태 코드와, 붙지 못한 까닭이 달린 것.
        if (code == 12541 || code == 17002 || (e.getSQLState() != null && e.getSQLState().startsWith("08")) || unreachable(e)) {
            return ConnectionTestResult.failed("UNREACHABLE", "데이터베이스 서버에 닿지 않습니다. 호스트와 포트, 서버가 떠 있는지, 방화벽을 확인하세요.");
        }
        // 번호는 밖의 서버가 준 수다: 수만 싣는다.
        return ConnectionTestResult.failed("FAILED", "데이터베이스가 오류로 답했습니다 (오류 번호 "
                + (code > 0 && code < 100000 ? "ORA-" + String.format("%05d", code) : "없음") + "). 소스의 항목을 확인하세요.");
    }

    private static boolean unreachable(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConnectException || cause instanceof UnknownHostException) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    private static boolean timedOut(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    // ── REST API ───────────────────────────────────────────────────────────────

    private ConnectionTestResult testRestApi(SourceDefinition definition, String accessKey) {
        URI address = SourceDefinition.address(definition.url());
        HttpRequest.Builder request = HttpRequest.newBuilder(address).GET().timeout(this.timeout).header("Accept", "application/json");
        if (accessKey != null) {
            try {
                request.header("Authorization", "Bearer " + accessKey);
            }
            catch (IllegalArgumentException e) {
                // 머리말에 실을 수 없는 글자가 든 값이다. 값은 문구에 담지 않는다.
                return ConnectionTestResult.failed("SECRET_INVALID", "설치 설정의 비밀 값 " + definition.secretName()
                        + " 에 접속 키로 보낼 수 없는 글자가 있습니다. 서버를 운영하는 사람이 값을 확인하세요.");
            }
        }
        // 다른 주소로 옮기라는 답은 따라가지 않는다: 등록한 주소만 부른다.
        // 프록시를 거치지 않는다: 접속 키가 묶은 곳이 아닌 곳을 지나가지 않게 한다. HTTP/1.1 로 부른다: 평문 주소에 HTTP/2 로
        // 올리자는 머리말을 붙이지 않는다 (받지 못하는 서버가 있다).
        try (HttpClient client = HttpClient.newBuilder()
            .connectTimeout(this.timeout)
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(HttpClient.Builder.NO_PROXY)
            .version(HttpClient.Version.HTTP_1_1)
            .build()) {
            // 답의 첫머리 (상태 코드)만 본다. 본문은 읽지 않고 닫는다: 표 전체를 답하는 주소여도 자료를 읽어 오지 않고,
            // 본문이 길거나 끝나지 않아도 기다리지 않는다.
            HttpResponse<InputStream> response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            try {
                response.body().close();
            }
            catch (IOException e) {
                // 읽지 않은 본문을 닫다가 난 것이다: 상태 코드는 이미 받았다.
            }
            // 받다 만 연결을 기다리지 않고 끊는다.
            client.shutdownNow();
            return restResult(status);
        }
        catch (HttpTimeoutException e) {
            return ConnectionTestResult.failed("TIMEOUT", "주소가 제한 시간 안에 답하지 않았습니다. 주소와 방화벽을 확인하세요.");
        }
        catch (SSLException e) {
            return ConnectionTestResult.failed("FAILED", "주소와 보안 연결 (TLS)을 맺지 못했습니다. 그 시스템의 인증서를 이 서버가 믿는지,"
                    + " 주소가 https 를 받는지 확인하세요.");
        }
        catch (IllegalArgumentException e) {
            // 주소의 규칙이 막지 못한 꼴이다. 오류로 죽지 않고 실패로 알린다.
            return ConnectionTestResult.failed("INVALID_SOURCE", "주소를 부를 수 없습니다. 소스의 주소를 확인하세요.");
        }
        catch (ConnectException | UnknownHostException e) {
            return ConnectionTestResult.failed("UNREACHABLE", "주소에 닿지 않습니다. 주소의 호스트와 포트, 서버가 떠 있는지, 방화벽을 확인하세요.");
        }
        catch (IOException e) {
            // 붙기는 했는데 HTTP 로 답하지 않았다 (HTTP 가 아닌 포트, 답 없이 끊는 서버).
            return ConnectionTestResult.failed("FAILED", "주소에 붙었으나 HTTP 로 답하지 않았습니다. 주소의 포트가 그 API 의 것인지,"
                    + " http 와 https 가 맞는지 확인하세요.");
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ConnectionTestResult.failed("FAILED", "연결 테스트가 중간에 멈췄습니다. 다시 시험하세요.");
        }
    }

    /** 붙는 데에 주는 시간. 읽어 오기가 같은 값을 쓴다. */
    Duration timeout() {
        return this.timeout;
    }

    static ConnectionTestResult restResult(int status) {
        if (status >= 200 && status < 300) {
            return ConnectionTestResult.succeeded("주소가 답했습니다 (HTTP " + status + ").");
        }
        if (status == 401 || status == 403) {
            return ConnectionTestResult.failed("AUTH_FAILED",
                    "주소가 접속을 받지 않았습니다 (HTTP " + status + "). 설치 설정에 둔 접속 키가 맞는지, 비밀 값의 이름을 적었는지 확인하세요.");
        }
        if (status == 404) {
            return ConnectionTestResult.failed("NOT_FOUND", "그 주소에 아무것도 없습니다 (HTTP 404). 주소의 경로를 확인하세요.");
        }
        if (status >= 300 && status < 400) {
            return ConnectionTestResult.failed("FAILED",
                    "주소가 다른 주소로 옮기라고 답했습니다 (HTTP " + status + "). 따라가지 않습니다: 옮겨진 주소를 소스에 적으세요.");
        }
        return ConnectionTestResult.failed("FAILED", "주소가 오류로 답했습니다 (HTTP " + status + "). 그 시스템을 운영하는 사람에게 확인하세요.");
    }
}
