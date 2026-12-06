package com.altumlab.tabnit.connect;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 소스 하나의 정의 (D5 "소스", D7 "소스", D2 AD-489). 소스 하나는 읽을 것 하나 (표 또는 주소)와 그것이 들어갈 입력 자료
 * 하나다.
 *
 * <p>비밀 값은 없다: 설치 설정에 둔 값의 이름 ({@code secretName})만 적는다.
 *
 * @param packId 어느 Pack 의 소스인가. 그 Pack 이 있는지는 부르는 쪽이 확인한다
 * @param name 화면에 보일 이름. Pack 안에서 하나뿐이다
 * @param databaseKind 데이터베이스의 소스에만 있다
 * @param table 데이터베이스의 소스가 읽을 표. 스키마의 이름을 점으로 붙여 적을 수 있다
 * @param username 데이터베이스에 로그인할 이름. 없어도 된다
 * @param url REST API 의 소스가 읽을 주소
 * @param secretName 설치 설정에 둔 비밀 값의 이름. 없어도 된다. 데이터베이스는 비밀번호, REST API 는 접속 키다
 * @param inputSourceId 읽어 온 것이 들어갈 입력 자료. 그 Pack 에 있는지는 부르는 쪽이 확인한다
 * @param orderColumns 데이터베이스의 소스에서 행의 차례를 정하는 열 (D2 AD-492). 그 열들의 값으로 글자 코드 순으로 놓는다.
 *        비어 있어도 등록은 되지만 읽어 오지는 못한다. REST API 의 소스에는 없다
 */
public record SourceDefinition(String packId, String name, SourceKind kind, DatabaseKind databaseKind, String host, Integer port,
        String database, String table, String username, String url, String secretName, String inputSourceId,
        List<String> orderColumns) {

    /**
     * 차례를 정하는 열의 이름. 표의 열의 이름 그대로다 (한글의 이름도 있다). 읽어 온 표의 열과 견줄 뿐 SQL 에 넣지 않는다.
     * 쉼표는 받지 않는다 (저장할 때 쉼표로 잇는다). 앞뒤에 빈칸이 없다.
     */
    private static final java.util.regex.Pattern ORDER_COLUMN = java.util.regex.Pattern
        .compile("[^\\p{Cntrl},\\s]([^\\p{Cntrl},]{0,61}[^\\p{Cntrl},\\s])?");

    /** 차례를 정하는 열의 수의 한도. */
    private static final int ORDER_COLUMNS_MAX = 8;

    public SourceDefinition {
        orderColumns = orderColumns == null ? List.of() : List.copyOf(orderColumns);
    }

    /** 차례를 정하는 열이 없는 정의. */
    public SourceDefinition(String packId, String name, SourceKind kind, DatabaseKind databaseKind, String host, Integer port,
            String database, String table, String username, String url, String secretName, String inputSourceId) {
        this(packId, name, kind, databaseKind, host, port, database, table, username, url, secretName, inputSourceId, List.of());
    }

    /** 차례를 정하는 열만 바꾼 정의. */
    public SourceDefinition withOrderColumns(List<String> columns) {
        return new SourceDefinition(this.packId, this.name, this.kind, this.databaseKind, this.host, this.port, this.database,
                this.table, this.username, this.url, this.secretName, this.inputSourceId, columns);
    }

    private static final int NAME_MAX = 100;

    private static final int URL_MAX = 2000;

    /** Pack 과 입력 자료의 식별자의 길이의 한도. 있는지는 부르는 쪽이 본다: 여기서는 저장소가 받지 못하는 글자만 막는다. */
    private static final int ID_MAX = 500;

    /** 호스트의 이름이나 IPv4 주소. 주소의 다른 자리로 번지는 글자 (빗금, 물음표, 골뱅이)를 받지 않는다. */
    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?");

    /** 데이터베이스의 이름. 접속 주소의 매개변수로 번지는 글자를 받지 않는다. */
    private static final Pattern DATABASE = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_$-]{0,62}");

    /** Oracle 의 서비스 이름. 점으로 나눈 마디를 받는다 (예: orcl.example.com). 주소의 다른 자리로 번지는 글자는 없다. */
    private static final Pattern ORACLE_SERVICE = Pattern.compile("(?=.{1,128}$)[A-Za-z0-9_][A-Za-z0-9_$-]*(\\.[A-Za-z0-9_][A-Za-z0-9_$-]*)*");

    private static final String IDENTIFIER = "[A-Za-z_][A-Za-z0-9_$]{0,62}";

    /** 표의 이름. 스키마의 이름을 점 하나로 붙일 수 있다. */
    private static final Pattern TABLE = Pattern.compile(IDENTIFIER + "(\\." + IDENTIFIER + ")?");

    private static final Pattern USERNAME = Pattern.compile("[^\\p{Cntrl}]{1,63}");

    /** 비밀 값의 이름. 설치 설정의 환경 변수의 이름에 그대로 붙는다. */
    private static final Pattern SECRET_NAME = Pattern.compile("[A-Z][A-Z0-9_]{0,62}");

    /** 설치 설정에서 비밀 값을 보낼 곳을 적는 이름의 끝. 비밀 값의 이름이 이것으로 끝나면 다른 값의 보낼 곳과 헷갈린다. */
    private static final String TARGET_SUFFIX = "_TARGET";

    /** 데이터베이스의 표 하나를 읽는 소스. */
    public static SourceDefinition database(String packId, String name, DatabaseKind databaseKind, String host, Integer port,
            String database, String table, String username, String secretName, String inputSourceId) {
        return new SourceDefinition(packId, name, SourceKind.DATABASE, databaseKind, host, port, database, table, username, null,
                secretName, inputSourceId);
    }

    /** 주소 하나를 읽는 소스. */
    public static SourceDefinition restApi(String packId, String name, String url, String secretName, String inputSourceId) {
        return new SourceDefinition(packId, name, SourceKind.REST_API, null, null, null, null, null, null, url, secretName,
                inputSourceId);
    }

    /**
     * 항목이 규칙에 맞는지 본다. 맞지 않으면 어느 항목이 왜 틀렸는지 담아 거부한다. 밖의 시스템에는 붙어 보지 않는다.
     *
     * @throws SourceRejectedException 코드는 INVALID_SOURCE
     */
    public void validate() {
        if (this.packId == null || this.packId.isEmpty() || this.packId.length() > ID_MAX
                || this.packId.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid("packId", "Pack 의 식별자가 없거나 틀렸습니다. packId 에 소스를 둘 Pack 을 넣어 다시 보내세요.");
        }
        if (this.name == null || this.name.isBlank() || !this.name.equals(this.name.strip())
                || this.name.codePointCount(0, this.name.length()) > NAME_MAX
                || this.name.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid("name", "소스의 이름이 없거나 틀렸습니다. 앞뒤에 빈칸이 없는 " + NAME_MAX + "자 이내의 이름을 넣어 다시 보내세요.");
        }
        if (this.inputSourceId == null || this.inputSourceId.isEmpty() || this.inputSourceId.length() > ID_MAX
                || this.inputSourceId.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid("inputSourceId", "입력 자료가 없거나 틀렸습니다. inputSourceId 에 읽어 온 것이 들어갈 입력 자료를 넣어 다시 보내세요.");
        }
        if (this.secretName != null && (!SECRET_NAME.matcher(this.secretName).matches() || this.secretName.endsWith(TARGET_SUFFIX))) {
            throw invalid("secretName", "비밀 값의 이름이 틀렸습니다. 영어 대문자로 시작하고 영어 대문자, 숫자, 밑줄로만 된 63자 이내의"
                    + " 이름을 넣으세요 (예: ERP_DB). _TARGET 으로 끝나는 이름은 쓰지 않습니다. 비밀 값 자체를 넣지 않습니다: 값은 설치"
                    + " 설정에 둡니다.");
        }
        if (this.kind == null) {
            throw invalid("kind", "소스의 종류가 없거나 틀렸습니다. DATABASE (데이터베이스), REST_API (REST API) 가운데 하나를 넣어 다시 보내세요.");
        }
        switch (this.kind) {
            case DATABASE -> validateDatabase();
            case REST_API -> validateRestApi();
        }
    }

    private void validateDatabase() {
        if (this.databaseKind == null) {
            throw invalid("databaseKind", "데이터베이스의 종류가 없거나 틀렸습니다. POSTGRESQL, ORACLE 가운데 하나를 넣어 다시 보내세요.");
        }
        if (this.host == null || !HOST.matcher(this.host).matches() || !addressable(this.host)) {
            throw invalid("host", "호스트가 없거나 틀렸습니다. 데이터베이스 서버의 이름이나 IPv4 주소만 넣으세요 (포트와 경로는 넣지 않습니다)."
                    + " 이름은 영어 글자, 숫자, 붙임표, 점으로 적고, 마지막 마디가 숫자로 시작하지 않아야 합니다.");
        }
        if (this.port == null || this.port < 1 || this.port > 65535) {
            throw invalid("port", "포트가 없거나 틀렸습니다. 1 에서 65535 사이의 수를 넣으세요.");
        }
        if (this.databaseKind == DatabaseKind.ORACLE) {
            // Oracle 에서는 서비스 이름이다 (SID 가 아니다).
            if (this.database == null || !ORACLE_SERVICE.matcher(this.database).matches()) {
                throw invalid("database", "서비스 이름이 없거나 틀렸습니다. Oracle 은 데이터베이스의 이름 자리에 서비스 이름을 넣습니다 (예: FREEPDB1,"
                        + " orcl.example.com). 영어 글자, 숫자, 밑줄, 붙임표, 달러 표시와 마디를 나누는 점으로 된 128자 이내의 이름을 넣으세요.");
            }
        }
        else if (this.database == null || !DATABASE.matcher(this.database).matches()) {
            throw invalid("database", "데이터베이스의 이름이 없거나 틀렸습니다. 영어 글자, 숫자, 밑줄, 붙임표, 달러 표시로만 된 63자 이내의 이름을 넣으세요.");
        }
        if (this.table == null || !TABLE.matcher(this.table).matches()) {
            throw invalid("table", "표의 이름이 없거나 틀렸습니다. 표의 이름 하나를 넣으세요. 스키마의 이름은 점 하나로 붙입니다 (예: public.items)."
                    + " 영어 글자, 숫자, 밑줄, 달러 표시만 쓸 수 있습니다.");
        }
        if (this.username != null && !USERNAME.matcher(this.username).matches()) {
            throw invalid("username", "로그인할 이름이 틀렸습니다. 63자 이내로 넣거나 비워 두세요.");
        }
        if (this.url != null) {
            throw invalid("url", "데이터베이스의 소스에는 주소(url)를 넣지 않습니다. 빼고 다시 보내세요.");
        }
        if (this.orderColumns.size() > ORDER_COLUMNS_MAX || new HashSet<>(this.orderColumns).size() != this.orderColumns.size()
                || this.orderColumns.stream().anyMatch(column -> column == null || !ORDER_COLUMN.matcher(column).matches())) {
            throw invalid("orderColumns", "차례를 정하는 열이 틀렸습니다. 표의 열의 이름을 " + ORDER_COLUMNS_MAX + "개까지, 겹치지 않게"
                    + " 넣으세요 (보통 기본 키의 열). 이름은 63자 이내이고 쉼표를 쓸 수 없습니다.");
        }
    }

    private void validateRestApi() {
        if (this.url == null || this.url.isEmpty() || this.url.length() > URL_MAX || address(this.url) == null) {
            throw invalid("url", "주소가 없거나 틀렸습니다. http:// 나 https:// 로 시작하는 주소를 넣으세요. 주소에 아이디와 비밀번호,"
                    + " 물음표 뒤의 값 (?key=…)을 적지 않습니다: 접속 키는 설치 설정에 두고 그 이름을 secretName 에 넣습니다.");
        }
        if (this.databaseKind != null || this.host != null || this.port != null || this.database != null || this.table != null
                || this.username != null || !this.orderColumns.isEmpty()) {
            throw invalid("kind", "REST API 의 소스에는 데이터베이스의 항목 (databaseKind, host, port, database, table, username,"
                    + " orderColumns)을 넣지 않습니다. 빼고 다시 보내세요.");
        }
    }

    /**
     * 주소의 호스트 자리에 적을 수 있는 이름인가. 비밀 값을 보낼 곳을 주소의 꼴로 견주므로 (설치 설정의 보낼 곳), 주소로 읽히지
     * 않는 이름 (마지막 마디가 숫자로 시작하는 이름 등)을 받으면 그 소스에는 비밀 값을 영영 묶지 못한다.
     */
    private static boolean addressable(String host) {
        try {
            return host.equalsIgnoreCase(new URI("x://" + host).getHost());
        }
        catch (URISyntaxException e) {
            return false;
        }
    }

    /** 받을 수 있는 주소이면 그것을, 아니면 null 을 준다. http 와 https 만, 호스트가 있어야 하고, 아이디와 비밀번호, 조각, 물음표 뒤가 없어야 하고, 포트가 범위 안이어야 한다. */
    static URI address(String url) {
        URI uri;
        try {
            uri = new URI(url);
        }
        catch (URISyntaxException e) {
            return null;
        }
        boolean web = "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme());
        if (!web || uri.getHost() == null || uri.getHost().isEmpty() || uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
            return null;
        }
        // 물음표 뒤 (질의 문자열)를 받지 않는다: 거기에 적은 키가 저장되어 목록으로 보인다.
        if (uri.getRawQuery() != null) {
            return null;
        }
        // 포트를 적었으면 범위 안이어야 한다 (적지 않았으면 -1 이다).
        if (uri.getPort() == 0 || uri.getPort() > 65535) {
            return null;
        }
        return uri;
    }

    private static SourceRejectedException invalid(String field, String message) {
        return new SourceRejectedException("INVALID_SOURCE", field, message);
    }
}
