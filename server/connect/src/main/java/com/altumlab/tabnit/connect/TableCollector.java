package com.altumlab.tabnit.connect;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 데이터베이스의 소스에서 표 하나를 읽어 온다 (카드 C-24, D2 AD-490, D7 "소스에서 읽어 오기").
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
    private static final int SHOWN_VALUE_MAX = 60;

    private final ConnectionTester access;

    private final int maxRows;

    /**
     * @param secrets 설치 설정의 비밀 값을 이름으로 찾는 길
     * @param timeout 붙는 데와 답을 기다리는 데에 저마다 주는 시간
     * @param maxRows 한 번에 읽는 행의 한도
     */
    public TableCollector(SecretLookup secrets, Duration timeout, int maxRows) {
        if (maxRows < 1) {
            throw new IllegalArgumentException("읽어 오는 행의 한도는 1 이상이어야 합니다: " + maxRows);
        }
        this.access = new ConnectionTester(secrets, timeout);
        this.maxRows = maxRows;
    }

    /**
     * 그 소스의 표를 읽는다.
     *
     * @throws CollectionRejectedException 읽지 못했을 때. 코드와 문구가 까닭을 알린다
     */
    public CollectedTable collect(SourceDefinition definition) {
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
        List<String> columns = new ArrayList<>();
        List<List<String>> rows = new ArrayList<>();
        boolean read = false;
        try (Connection connection = this.access.open(definition, allowed.secret(), "tabnit-collection")) {
            // 자동 확정을 끄면 드라이버가 행을 나눠 가져온다.
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.setFetchSize(FETCH_SIZE);
                try (ResultSet result = statement.executeQuery("select * from " + ConnectionTester.quoted(definition.table()))) {
                    ResultSetMetaData meta = result.getMetaData();
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        columns.add(meta.getColumnLabel(i));
                    }
                    while (result.next()) {
                        if (rows.size() == this.maxRows) {
                            throw new CollectionRejectedException("TOO_MANY_ROWS", "표 " + definition.table() + " 의 행이 한 번에 읽는 한도 "
                                    + this.maxRows + "행을 넘습니다. 일부만 읽지 않습니다: 행이 적은 표나 뷰를 소스로 등록하거나, 서버를"
                                    + " 운영하는 사람에게 한도 (설치 설정)를 올려 달라고 하세요.");
                        }
                        List<String> row = new ArrayList<>(columns.size());
                        for (int i = 1; i <= columns.size(); i++) {
                            String value = result.getString(i);
                            row.add(value == null ? "" : value);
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
                ConnectionTestResult failure = ConnectionTester.databaseFailure(definition, e);
                throw new CollectionRejectedException(failure.code(), failure.message());
            }
        }
        return new CollectedTable(columns, ordered(definition, columns, rows));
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
        String plain = value.codePoints().map(c -> Character.isISOControl(c) ? ' ' : c)
            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
            .toString();
        return plain.length() > SHOWN_VALUE_MAX ? plain.substring(0, SHOWN_VALUE_MAX) + "…" : plain;
    }
}
