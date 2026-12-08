package com.altumlab.tabnit.connect;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import javax.net.ssl.SSLException;

/**
 * 데이터베이스의 소스에서 표 하나를 읽어 온다 (카드 C-24, D2 AD-492, D7 "소스에서 읽어 오기").
 *
 * <p>같은 표는 언제 읽어도 같은 결과다. 행의 차례를 밖의 데이터베이스에 맡기지 않는다 (정렬 규칙이 데이터베이스마다
 * 다르다): 모두 읽은 뒤 소스에 적은 열의 값으로 글자 코드 순으로 놓는다. 그 값이 같은 행이 있으면 차례를 정할 수 없으므로
 * 읽지 않는다. 행이 한도를 넘으면 일부만 읽지 않고 거부한다.
 *
 * <p>연결 테스트와 같은 확인을 지난다: 정의의 규칙, 비밀 값을 붙는 곳에 묶은 것. 붙지 못하면 연결 테스트와 같은 코드로
 * 까닭을 알린다. 비밀 값과 밖의 시스템이 준 문구는 담지 않는다. 읽기만 하는 연결로 붙는다.
 */
public class TableCollector {

    /** 한 번에 가져오는 행의 수. 표 전체를 한꺼번에 메모리에 받지 않게 한다. */
    private static final int FETCH_SIZE = 1000;

    /** 문구에 옮기는 값의 길이의 한도. */
    private static final int SHOWN_VALUE_MAX = 30;

    /** 열의 수와 열의 이름의 길이의 한도. 밖의 데이터베이스가 준 것이다: 그대로 믿지 않는다. */
    private static final int MAX_COLUMNS = 1000;

    private static final int MAX_COLUMN_NAME = 200;

    /** 크기를 셀 때 칸마다 더하는 것. 값이 한 글자여도 칸 하나에 이만큼은 메모리가 든다 (어림). */
    private static final int CELL_OVERHEAD = 48;

    /** 읽어 오기의 마감을 지키는 일꾼. 마감에 연결을 끊는 일만 한다. 앱이 내려갈 때 막지 않는다. */
    private static final ScheduledExecutorService WATCHDOG = watchdog();

    private static ScheduledExecutorService watchdog() {
        ScheduledThreadPoolExecutor watchdog = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "tabnit-collection-deadline");
            thread.setDaemon(true);
            return thread;
        });
        // 거둔 마감은 바로 치운다: 끝난 읽어 오기의 연결을 마감까지 붙들지 않는다.
        watchdog.setRemoveOnCancelPolicy(true);
        return watchdog;
    }

    private final ConnectionTester access;

    private final int maxRows;

    private final long maxBytes;

    private final Duration readTimeout;

    /** 동시에 도는 읽어 오기의 수를 묶는다: 읽은 표를 메모리에 두므로 여럿이 함께 돌면 메모리를 다 쓴다. */
    private final Semaphore running;

    /**
     * 크기의 한도 20MB, 읽는 제한 시간 60초, 동시에 둘까지로 만든다.
     *
     * @param secrets 설치 설정의 비밀 값을 이름으로 찾는 길
     * @param timeout 붙는 데에 주는 시간
     * @param maxRows 한 번에 읽는 행의 한도
     */
    public TableCollector(SecretLookup secrets, Duration timeout, int maxRows) {
        this(secrets, timeout, maxRows, 20L * 1024 * 1024, Duration.ofSeconds(60), 2);
    }

    /**
     * @param secrets 설치 설정의 비밀 값을 이름으로 찾는 길
     * @param timeout 붙는 데에 주는 시간
     * @param maxRows 한 번에 읽는 행의 한도
     * @param maxBytes 읽는 값의 크기를 모두 더한 것의 한도. 판으로 받는 파일의 크기의 한도와 같게 준다: 어차피 그보다 큰
     *        것은 판이 되지 못한다. 넘는 순간 읽기를 멈춘다
     * @param readTimeout 표 하나를 읽는 데에 주는 전체 시간. 답 하나를 기다리는 데에도 같은 시간을 준다
     * @param maxConcurrent 동시에 도는 읽어 오기의 수의 한도
     */
    public TableCollector(SecretLookup secrets, Duration timeout, int maxRows, long maxBytes, Duration readTimeout, int maxConcurrent) {
        this(secrets, timeout, maxRows, maxBytes, readTimeout, maxConcurrent, DatabaseTls.NONE);
    }

    /**
     * @param tls 데이터베이스의 소스에 붙을 때의 TLS (D2 AD-590). 연결 테스트와 같은 것을 준다
     */
    public TableCollector(SecretLookup secrets, Duration timeout, int maxRows, long maxBytes, Duration readTimeout, int maxConcurrent,
            DatabaseTls tls) {
        if (maxRows < 1 || maxBytes < 1 || maxConcurrent < 1 || readTimeout.isNegative() || readTimeout.isZero()) {
            throw new IllegalArgumentException("읽어 오기의 한도 (행, 크기, 제한 시간, 동시에 도는 수)는 모두 0 보다 커야 합니다");
        }
        this.access = new ConnectionTester(secrets, timeout, tls);
        this.maxRows = maxRows;
        this.maxBytes = maxBytes;
        this.readTimeout = readTimeout;
        this.running = new Semaphore(maxConcurrent);
    }

    /**
     * 그 소스의 표를 읽는다.
     *
     * @throws CollectionRejectedException 읽지 못했을 때. 코드와 문구가 까닭을 알린다
     */
    public CollectedTable collect(SourceDefinition definition) {
        return collect(definition, table -> table);
    }

    /**
     * 그 소스의 표를 읽어 넘겨받은 일에 준다. **그 일이 끝날 때까지 읽어 오기의 자리를 쥔다**: 읽은 표를 판으로 넣는 동안에도
     * 표가 메모리에 있으므로, 표를 쥔 일의 수가 동시에 도는 수의 한도를 넘지 않게 한다.
     *
     * @param use 읽은 표로 할 일 (CSV 로 적어 판으로 넣는 일)
     * @throws CollectionRejectedException 읽지 못했을 때. 코드와 문구가 까닭을 알린다
     */
    public <T> T collect(SourceDefinition definition, Function<CollectedTable, T> use) {
        ConnectionTester.Access allowed = this.access.access(definition);
        if (allowed.refusal() != null) {
            throw new CollectionRejectedException(allowed.refusal().code(), allowed.refusal().message());
        }
        if (definition.kind() != SourceKind.DATABASE) {
            throw new CollectionRejectedException("UNSUPPORTED_SOURCE_KIND", "이 소스는 데이터베이스의 소스가 아니라 표를 읽어 올 수 없습니다.");
        }
        if (definition.orderColumns().isEmpty()) {
            throw new CollectionRejectedException("ORDER_COLUMNS_MISSING", "이 소스에 차례를 정하는 열이 적혀 있지 않아 읽어 올 수 없습니다."
                    + " 소스를 고쳐 행마다 값이 다른 열 (보통 기본 키의 열)을 적은 뒤 다시 읽어 오세요.");
        }
        if (!this.running.tryAcquire()) {
            throw new CollectionRejectedException("BUSY", "다른 읽어 오기가 돌고 있어 지금은 읽어 오지 않았습니다. 잠시 뒤에 다시 읽어 오세요.");
        }
        try {
            return use.apply(read(definition, allowed.secret()));
        }
        finally {
            this.running.release();
        }
    }

    /**
     * REST API 의 소스의 주소가 답한 것을 그대로 읽어 넘겨받은 일에 준다 (카드 C-25, D2 AD-493). 답을 고치지 않는다: 그 바이트가
     * 판의 원본이 된다. 표를 읽는 것과 같은 확인 (정의의 규칙, 비밀 값을 붙는 곳에 묶은 것), 같은 한도 (크기, 전체 시간의 마감,
     * 동시에 도는 수)를 지난다. 요청은 GET 하나다: 다른 주소로 옮기라는 답은 따라가지 않고, 프록시를 거치지 않는다.
     *
     * @param use 읽은 답으로 할 일 (판으로 넣는 일). 그 일이 끝날 때까지 읽어 오기의 자리를 쥔다
     * @throws CollectionRejectedException 읽지 못했을 때. 코드와 문구가 까닭을 알린다
     */
    public <T> T collectDocument(SourceDefinition definition, Function<byte[], T> use) {
        ConnectionTester.Access allowed = this.access.access(definition);
        if (allowed.refusal() != null) {
            throw new CollectionRejectedException(allowed.refusal().code(), allowed.refusal().message());
        }
        if (definition.kind() != SourceKind.REST_API) {
            throw new CollectionRejectedException("UNSUPPORTED_SOURCE_KIND", "이 소스는 REST API 의 소스가 아니라 주소의 답을 읽어 올 수 없습니다.");
        }
        if (!this.running.tryAcquire()) {
            throw new CollectionRejectedException("BUSY", "다른 읽어 오기가 돌고 있어 지금은 읽어 오지 않았습니다. 잠시 뒤에 다시 읽어 오세요.");
        }
        try {
            return use.apply(readDocument(definition, allowed.secret()));
        }
        finally {
            this.running.release();
        }
    }

    private byte[] readDocument(SourceDefinition definition, String accessKey) {
        URI address = SourceDefinition.address(definition.url());
        HttpRequest.Builder request = HttpRequest.newBuilder(address).GET().timeout(this.readTimeout).header("Accept", "application/json");
        if (accessKey != null) {
            try {
                request.header("Authorization", "Bearer " + accessKey);
            }
            catch (IllegalArgumentException e) {
                // 머리말에 실을 수 없는 글자가 든 값이다. 값은 문구에 담지 않는다.
                throw new CollectionRejectedException("SECRET_INVALID", "설치 설정의 비밀 값 " + definition.secretName()
                        + " 에 접속 키로 보낼 수 없는 글자가 있습니다. 서버를 운영하는 사람이 값을 확인하세요.");
            }
        }
        AtomicBoolean aborted = new AtomicBoolean();
        ScheduledFuture<?> deadline = null;
        // 연결 테스트와 같다: 옮기라는 답을 따라가지 않고, 프록시를 거치지 않고, HTTP/1.1 로 부른다.
        try (HttpClient client = HttpClient.newBuilder()
            .connectTimeout(this.access.timeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(HttpClient.Builder.NO_PROXY)
            .version(HttpClient.Version.HTTP_1_1)
            .build()) {
            // 답 전체를 읽는 시간의 마감. 그 서버에 기대지 않는다: 마감이 되면 이쪽에서 끊는다 (요청의 제한 시간은 답의
            // 첫머리까지만 걸린다. 본문을 조금씩 흘려 주는 서버가 읽어 오기를 끝없이 잡지 못하게 한다).
            deadline = WATCHDOG.schedule(() -> {
                aborted.set(true);
                client.shutdownNow();
            }, this.readTimeout.toMillis(), TimeUnit.MILLISECONDS);
            HttpResponse<InputStream> response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    ConnectionTestResult failure = ConnectionTester.restResult(response.statusCode());
                    client.shutdownNow();
                    throw new CollectionRejectedException(failure.code(), failure.message());
                }
                // 한도보다 한 바이트 더 읽어 본다: 넘는지를 알 수 있고, 넘는 답을 다 받지 않는다.
                // (배열 하나에 담을 수 있는 크기보다 큰 한도를 적은 설치에서도 잘린 답을 넘기지 않는다.)
                long cap = Math.min(this.maxBytes, Integer.MAX_VALUE - 16);
                byte[] read = body.readNBytes((int) (cap + 1));
                if (read.length > cap) {
                    client.shutdownNow();
                    throw new CollectionRejectedException("TOO_LARGE", "주소가 답한 것이 한 번에 읽는 크기의 한도 ("
                            + cap / (1024 * 1024) + "MB)를 넘습니다. 일부만 읽지 않습니다: 더 적게 답하는 주소를 소스로"
                            + " 등록하거나, 서버를 운영하는 사람에게 한도 (설치 설정의 파일의 크기)를 올려 달라고 하세요.");
                }
                return read;
            }
        }
        catch (HttpTimeoutException e) {
            throw new CollectionRejectedException("TIMEOUT", "주소가 제한 시간 안에 답하지 않았습니다. 주소와 방화벽을 확인하세요.");
        }
        catch (SSLException e) {
            if (aborted.get()) {
                throw timedOut();
            }
            throw new CollectionRejectedException("FAILED", "주소와 보안 연결 (TLS)을 맺지 못했습니다. 그 시스템의 인증서를 이 서버가 믿는지,"
                    + " 주소가 https 를 받는지 확인하세요.");
        }
        catch (ConnectException | UnknownHostException e) {
            if (aborted.get()) {
                throw timedOut();
            }
            throw new CollectionRejectedException("UNREACHABLE", "주소에 닿지 않습니다. 주소의 호스트와 포트, 서버가 떠 있는지, 방화벽을 확인하세요.");
        }
        catch (IOException e) {
            if (aborted.get()) {
                throw timedOut();
            }
            throw new CollectionRejectedException("FAILED", "주소의 답을 읽다가 끊겼습니다. 주소의 포트가 그 API 의 것인지, http 와 https 가"
                    + " 맞는지, 그 시스템의 상태를 확인하세요.");
        }
        catch (IllegalArgumentException e) {
            // 주소의 규칙이 막지 못한 꼴이다. 오류로 죽지 않고 실패로 알린다.
            throw new CollectionRejectedException("INVALID_SOURCE", "주소를 부를 수 없습니다. 소스의 주소를 확인하세요.");
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CollectionRejectedException("FAILED", "읽어 오기가 중간에 멈췄습니다. 다시 읽어 오세요.");
        }
        finally {
            if (deadline != null) {
                deadline.cancel(false);
            }
        }
    }

    private static CollectionRejectedException timedOut() {
        return new CollectionRejectedException("TIMEOUT", "주소의 답을 읽는 데 제한 시간을 넘겨 그만뒀습니다. 답이 크거나 느립니다: 더 적게"
                + " 답하는 주소를 소스로 등록하거나, 서버를 운영하는 사람에게 읽어 오기의 제한 시간 (설치 설정)을 올려 달라고 하세요.");
    }

    private CollectedTable read(SourceDefinition definition, String secret) {
        List<String> columns = new ArrayList<>();
        List<List<String>> rows = new ArrayList<>();
        // 둘을 센다: 메모리에 잡히는 크기의 어림과, CSV 로 적었을 때의 바이트. 어느 쪽이든 한도를 넘는 순간 멈춘다.
        long size = 0;
        long csvBytes = 0;
        boolean read = false;
        // 마감에 이쪽에서 연결을 끊었는가. 그때 난 오류는 시간 초과다.
        AtomicBoolean aborted = new AtomicBoolean();
        // 연결을 열었는가. 그 뒤에 끊긴 것은 닿지 않음이 아니다.
        boolean connected = false;
        ScheduledFuture<?> deadline = null;
        // 드라이버가 한 묶음으로 받아 두는 결과의 한도. 아주 큰 행 하나가 통째로 메모리에 올라오지 않게 한다.
        try (Connection connection = this.access.open(definition, secret, "tabnit-collection", this.readTimeout,
                Math.max(this.maxBytes, 1024L * 1024))) {
            // 표 하나를 읽는 전체 시간의 마감. 밖의 데이터베이스에 기대지 않는다: 마감이 되면 이쪽에서 연결을 끊는다.
            // (드라이버의 질의 제한 시간은 첫 묶음에만 걸리고, 거두는 것도 서버가 들어 줘야 한다. 조금씩 흘려 주는 서버는
            // 답 하나를 기다리는 제한에도 걸리지 않는다.)
            connected = true;
            deadline = WATCHDOG.schedule(() -> {
                aborted.set(true);
                try {
                    // 끊는 일은 따로 띄운다: 끊는 것이 막혀도 뒤의 마감들이 밀리지 않는다.
                    connection.abort(command -> {
                        Thread closer = new Thread(command, "tabnit-collection-abort");
                        closer.setDaemon(true);
                        closer.start();
                    });
                }
                catch (SQLException e) {
                    // 이미 닫힌 연결이다: 끊을 것이 없다.
                }
            }, this.readTimeout.toMillis(), TimeUnit.MILLISECONDS);
            // 자동 확정을 끄면 드라이버가 행을 나눠 가져온다.
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                boolean oracle = definition.databaseKind() == DatabaseKind.ORACLE;
                if (!oracle) {
                    // 값을 글자로 적는 법을 고정한다: 앱이 도는 곳의 시간대나 밖의 데이터베이스의 사용자별 설정에 따라 같은 값이
                    // 다른 글자가 되면, 표가 그대로인데 새 판이 생긴다.
                    statement.execute("set time zone 'UTC'");
                    statement.execute("set datestyle to 'ISO, YMD'");
                    statement.execute("set intervalstyle to 'iso_8601'");
                    statement.execute("set bytea_output to 'hex'");
                    statement.execute("set extra_float_digits to 1");
                    // 표나 뷰가 내는 알림을 받지 않는다 (크기의 셈 밖에서 메모리에 쌓인다).
                    statement.execute("set client_min_messages to error");
                }
                // Oracle 은 세션의 설정으로 고정하지 않는다: 값을 읽을 때 이쪽에서 정해진 꼴로 적는다 (아래의 OracleValues).
                statement.setFetchSize(FETCH_SIZE);
                // 표 하나를 읽는 전체 시간의 덮개. 조금씩 흘려 주는 데이터베이스가 요청을 끝없이 잡지 못한다.
                statement.setQueryTimeout((int) Math.min(Integer.MAX_VALUE, Math.max(1, this.readTimeout.plusMillis(999).toSeconds())));
                try (ResultSet result = statement.executeQuery("select * from " + ConnectionTester.quoted(definition.table()))) {
                    ResultSetMetaData meta = result.getMetaData();
                    if (meta.getColumnCount() > MAX_COLUMNS) {
                        throw new CollectionRejectedException("UNSUPPORTED_TABLE", "표 " + definition.table() + " 의 열이 " + MAX_COLUMNS
                                + "개를 넘어 읽어 오지 않았습니다. 필요한 열만 고른 뷰를 소스로 등록하세요.");
                    }
                    int[] types = new int[meta.getColumnCount() + 1];
                    String[] typeNames = new String[meta.getColumnCount() + 1];
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        types[i] = meta.getColumnType(i);
                        typeNames[i] = meta.getColumnTypeName(i);
                        String column = meta.getColumnLabel(i);
                        if (column == null || column.isEmpty() || column.length() > MAX_COLUMN_NAME || columns.contains(column)) {
                            throw new CollectionRejectedException("UNSUPPORTED_TABLE", "표 " + definition.table() + " 의 " + i
                                    + "번째 열의 이름이 없거나, " + MAX_COLUMN_NAME + "자를 넘거나, 앞의 열과 같아 읽어 오지 않았습니다."
                                    + " 열의 이름을 고친 뷰를 소스로 등록하세요.");
                        }
                        columns.add(column);
                        // 열 이름의 줄도 CSV 의 크기에 든다.
                        csvBytes += CollectedTable.cellBytes(column);
                    }
                    while (result.next()) {
                        if (rows.size() == this.maxRows) {
                            throw new CollectionRejectedException("TOO_MANY_ROWS", "표 " + definition.table() + " 의 행이 한 번에 읽는 한도 "
                                    + this.maxRows + "행을 넘습니다. 일부만 읽지 않습니다: 행이 적은 표나 뷰를 소스로 등록하거나, 서버를"
                                    + " 운영하는 사람에게 한도 (설치 설정)를 올려 달라고 하세요.");
                        }
                        List<String> row = new ArrayList<>(columns.size());
                        for (int i = 1; i <= columns.size(); i++) {
                            // Oracle 의 큰 값 (LOB)은 통째로 받기 전에 길이를 본다: 남은 한도를 넘으면 받지 않는다.
                            String value = oracle ? OracleValues.text(result, i, types[i], typeNames[i], this.maxBytes - size)
                                    : result.getString(i);
                            if (oracle && value == OracleValues.TOO_LARGE) {
                                throw new CollectionRejectedException("TOO_LARGE", "표 " + definition.table() + " 이(가) 한 번에 읽는 크기의"
                                        + " 한도 (" + this.maxBytes / (1024 * 1024) + "MB)를 넘습니다 (큰 값 하나가 넘습니다). 일부만 읽지"
                                        + " 않습니다: 그 열을 뺀 뷰를 소스로 등록하세요.");
                            }
                            row.add(value == null ? "" : value);
                            // 메모리에 잡히는 크기를 어림해 센다: 글자의 수 (글자 하나에 두 바이트까지)와, 값이 짧아도 칸마다
                            // 드는 것 (객체와 참조). 글자의 수만 세면 짧은 값이 아주 많은 표가 한도를 한참 넘겨 잡힌다.
                            size += (value == null ? 0 : value.length()) + CELL_OVERHEAD;
                            // CSV 로 적힐 바이트를 그대로 센다 (한글은 글자 하나가 세 바이트다): 글자의 수만 세면 한도의 몇 배가
                            // 되는 CSV 를 다 만든 뒤에야 판 올리기가 거부한다.
                            csvBytes += CollectedTable.cellBytes(value == null ? "" : value);
                        }
                        // 알림 (NOTICE)을 쌓아 두지 않는다: 드라이버는 받은 알림을 끝없이 이어 둔다.
                        if (rows.size() % FETCH_SIZE == 0) {
                            statement.clearWarnings();
                            result.clearWarnings();
                        }
                        if (size > this.maxBytes || csvBytes > this.maxBytes) {
                            throw new CollectionRejectedException("TOO_LARGE", "표 " + definition.table() + " 이(가) 한 번에 읽는 크기의"
                                    + " 한도 (" + this.maxBytes / (1024 * 1024) + "MB)를 넘습니다. 일부만 읽지 않습니다: 행이나 열을 줄인 뷰를"
                                    + " 소스로 등록하거나, 서버를 운영하는 사람에게 한도 (설치 설정의 파일의 크기)를 올려 달라고 하세요.");
                        }
                        rows.add(row);
                    }
                }
            }
            read = true;
        }
        catch (SQLException e) {
            // 다 읽은 뒤 연결을 닫다가 난 오류는 결과를 바꾸지 않는다.
            if (!read) {
                // 마감이 연결을 끊었거나, 답 하나를 기다리는 제한 (같은 제한 시간이다)이 먼저 걸렸다. 둘은 거의 같은 때에
                // 걸리므로 어느 것이 먼저든 시간 초과다: 뒤의 것으로 두면 "연결이 끊겼다"로 틀리게 알린다.
                if (aborted.get() || waitedTooLong(e)) {
                    throw new CollectionRejectedException("TIMEOUT", "표 " + definition.table() + " 을(를) 읽는 데 제한 시간을 넘겨"
                            + " 그만뒀습니다. 표나 뷰가 느리거나 큽니다: 더 작은 표나 뷰를 소스로 등록하거나, 서버를 운영하는 사람에게"
                            + " 읽어 오기의 제한 시간 (설치 설정)을 올려 달라고 하세요.");
                }
                String state = e.getSQLState() == null ? "" : e.getSQLState();
                // 57014: 질의가 거둬졌다. 이쪽의 제한 시간일 수도, 그 데이터베이스의 제한 (사용자별 설정)이나 관리자일 수도 있다.
                if (state.equals("57014")) {
                    throw new CollectionRejectedException("TIMEOUT", "표 " + definition.table() + " 을(를) 읽는 질의가 제한 시간에 걸려"
                            + " 거둬졌습니다. 표나 뷰가 느리거나 큽니다: 더 작은 표나 뷰를 소스로 등록하세요. 그래도 같으면 서버를 운영하는"
                            + " 사람에게 읽어 오기의 제한 시간 (설치 설정)과, 그 데이터베이스가 이 사용자에게 건 질의의 제한 시간을 확인해"
                            + " 달라고 하세요.");
                }
                // 연결을 연 뒤에 끊긴 것 (08 로 시작하는 코드)은 닿지 않음이 아니다. 드라이버는 받아 둔 결과가 크기의 한도를
                // 넘은 것도 이렇게 끊는다 (받아 둔 것을 연결마다 더해 센다. 1,000 행을 미리 받으므로 이쪽의 셈보다 먼저 걸릴 수
                // 있다). 망이 끊긴 것과 코드로 다 가를 수는 없어 두 경우를 함께 알린다.
                if (connected && state.startsWith("08")) {
                    throw new CollectionRejectedException("FAILED", "표 " + definition.table() + " 을(를) 읽는 도중에 연결이 끊겼습니다."
                            + " 표가 한 번에 읽는 크기의 한도 (" + this.maxBytes / (1024 * 1024) + "MB)를 넘으면 이렇게 될 수 있습니다:"
                            + " 행이나 열을 줄인 뷰를 소스로 등록하세요. 표가 작다면 망과 그 데이터베이스의 상태를 확인하세요.");
                }
                ConnectionTestResult failure = this.access.failure(definition, e);
                throw new CollectionRejectedException(failure.code(), failure.message());
            }
        }
        finally {
            if (deadline != null) {
                deadline.cancel(false);
            }
        }
        return new CollectedTable(columns, ordered(definition, columns, rows));
    }

    /** 답을 기다리다 제한 시간에 걸린 오류인가. 드라이버는 이것을 연결이 끊긴 오류 (08 로 시작하는 코드)에 싸서 준다. */
    private static boolean waitedTooLong(SQLException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.net.SocketTimeoutException) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    /** 행을 차례를 정하는 열의 값으로 글자 코드 순으로 놓는다. 그 값이 같은 행이 있으면 거부한다. */
    private static List<List<String>> ordered(SourceDefinition definition, List<String> columns, List<List<String>> rows) {
        int[] key = new int[definition.orderColumns().size()];
        for (int i = 0; i < key.length; i++) {
            String column = definition.orderColumns().get(i);
            key[i] = columns.indexOf(column);
            if (key[i] < 0) {
                throw new CollectionRejectedException("ORDER_COLUMN_NOT_FOUND", "차례를 정하는 열 " + column + " 이(가) 표 "
                        + definition.table() + " 에 없습니다. 소스의 차례를 정하는 열을 표의 열의 이름 그대로 (대문자와 소문자를 가립니다)"
                        + " 고쳐 적으세요.");
            }
        }
        Comparator<List<String>> byKey = (left, right) -> {
            for (int index : key) {
                int compared = compareCodePoints(left.get(index), right.get(index));
                if (compared != 0) {
                    return compared;
                }
            }
            return 0;
        };
        List<List<String>> sorted = new ArrayList<>(rows);
        sorted.sort(byKey);
        for (int i = 1; i < sorted.size(); i++) {
            if (byKey.compare(sorted.get(i - 1), sorted.get(i)) == 0) {
                StringBuilder values = new StringBuilder();
                for (int k = 0; k < key.length; k++) {
                    values.append(k == 0 ? "" : ", ").append(definition.orderColumns().get(k)).append(" = ").append(shown(sorted.get(i).get(key[k])));
                }
                throw new CollectionRejectedException("DUPLICATE_ORDER_KEY", "차례를 정하는 열의 값이 같은 행이 둘 이상 있어 행의 차례를 정할"
                        + " 수 없습니다 (" + values + "). 소스의 차례를 정하는 열을 행마다 값이 다르게 (보통 기본 키의 열로) 고쳐 적으세요.");
            }
        }
        return sorted;
    }

    /** 글자 코드 (코드 포인트)의 차례로 견준다. 글자를 둘로 나눠 담는 문자 (보충 문자)도 코드의 차례대로 놓인다. */
    static int compareCodePoints(String left, String right) {
        int i = 0;
        int j = 0;
        while (i < left.length() && j < right.length()) {
            int a = left.codePointAt(i);
            int b = right.codePointAt(j);
            if (a != b) {
                return Integer.compare(a, b);
            }
            i += Character.charCount(a);
            j += Character.charCount(b);
        }
        return Integer.compare(left.length() - i, right.length() - j);
    }

    private static String shown(String value) {
        // 제어 글자와 서식 글자 (글의 방향을 바꾸는 것, 폭이 없는 것)는 빈칸으로 바꾼다: 밖의 값이 문구의 모양을 흐트러뜨리지 않게 한다.
        String plain = value.codePoints().map(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT ? ' ' : c)
            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
            .toString();
        // 글자를 둘로 나눠 담는 문자의 가운데를 자르지 않는다.
        return plain.codePointCount(0, plain.length()) > SHOWN_VALUE_MAX
                ? plain.substring(0, plain.offsetByCodePoints(0, SHOWN_VALUE_MAX)) + "…" : plain;
    }
}
