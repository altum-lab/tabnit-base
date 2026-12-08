package com.altumlab.tabnit.connect;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;

/**
 * Oracle 의 값을 정해진 꼴의 글자로 적는다 (카드 C-38, D2 AD-563).
 *
 * <p>드라이버가 글자로 준 것을 그대로 쓰지 않는다: 실제 Oracle 에서 보니 날짜와 시간대가 있는 때의 글자가 드라이버 고유의
 * 꼴이고 (시간대가 "+9:00" 으로 적힌다), 세션의 시간대에 따라 달라지는 것도 있다 (TIMESTAMP WITH LOCAL TIME ZONE). 같은
 * 값이 앱이 도는 곳에 따라 다른 글자가 되면 표가 그대로인데 새 판이 생긴다. 그래서 유형마다 값으로 읽어 이쪽에서 적는다.
 * 꼴은 PostgreSQL 의 소스가 적는 것과 맞춘다.
 *
 * <ul>
 * <li>DATE: 시각이 자정이면 날짜만 (2026-03-01), 아니면 날짜와 시각 (2026-03-01 13:14:15). Oracle 의 DATE 는 늘 시각을
 * 함께 담는다: 날짜로만 쓰는 열이 날짜로 읽히게 한다.
 * <li>TIMESTAMP: 날짜와 시각 (2026-03-01 12:34:56.789). 초 아래는 있을 때만, 끝의 0 은 뗀다.
 * <li>TIMESTAMP WITH TIME ZONE, TIMESTAMP WITH LOCAL TIME ZONE: 협정 세계시로 옮겨 적는다 (2026-03-01 03:34:56.789+00).
 * <li>NUMBER: 지수 없이 적는다.
 * <li>RAW, BLOB: 16진수 (\\x0aff).
 * <li>그 밖 (글자, CLOB, BINARY_FLOAT, BINARY_DOUBLE, INTERVAL 따위): 드라이버가 준 글자.
 * </ul>
 */
final class OracleValues {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("uuuu-MM-dd");

    private static final DateTimeFormatter SECOND = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss");

    /** 드라이버가 알리는 유형의 번호 (java.sql.Types 에 없는 Oracle 의 것). */
    private static final int TIMESTAMP_TZ = -101;

    private static final int TIMESTAMP_LTZ = -102;

    private OracleValues() {
    }

    /** 큰 값 (LOB)이 남은 한도를 넘는다는 표시. 값이 아니다: 같은 객체인지로 견준다. */
    @SuppressWarnings("StringOperationCanBeSimplified")
    static final String TOO_LARGE = new String("too-large");

    /** 그 칸의 값. 비어 있으면 null. */
    static String text(ResultSet result, int column, int type, String typeName) throws SQLException {
        return text(result, column, type, typeName, Long.MAX_VALUE);
    }

    /**
     * 위와 같고, 큰 값 (CLOB, NCLOB, BLOB)은 통째로 받기 전에 길이를 본다 (D2 AD-590): 남은 한도를 넘으면 받지 않고
     * {@link #TOO_LARGE} 를 준다. 드라이버가 수백 MB 의 값을 메모리에 올리기 전에 끊는다.
     *
     * @param remaining 더 받아도 되는 크기 (글자 수의 어림). 넘는 값은 받지 않는다
     */
    static String text(ResultSet result, int column, int type, String typeName, long remaining) throws SQLException {
        switch (type) {
            case Types.CLOB, Types.NCLOB -> {
                java.sql.Clob value = result.getClob(column);
                if (value == null) {
                    return null;
                }
                try {
                    long length = value.length();
                    if (length > remaining) {
                        return TOO_LARGE;
                    }
                    return length == 0 ? "" : value.getSubString(1, (int) length);
                }
                finally {
                    value.free();
                }
            }
            case Types.BLOB -> {
                java.sql.Blob value = result.getBlob(column);
                if (value == null) {
                    return null;
                }
                try {
                    long length = value.length();
                    // 16진수 글자로 적으면 두 배다.
                    if (length > remaining / 2) {
                        return TOO_LARGE;
                    }
                    return "\\x" + HexFormat.of().formatHex(length == 0 ? new byte[0] : value.getBytes(1, (int) length));
                }
                finally {
                    value.free();
                }
            }
            case Types.TIMESTAMP, Types.DATE -> {
                LocalDateTime value = result.getObject(column, LocalDateTime.class);
                if (value == null) {
                    return null;
                }
                boolean dateColumn = "DATE".equals(typeName);
                return dateColumn && value.toLocalTime().toNanoOfDay() == 0 ? DAY.format(value) : moment(value);
            }
            case TIMESTAMP_TZ, TIMESTAMP_LTZ, Types.TIMESTAMP_WITH_TIMEZONE -> {
                OffsetDateTime value = result.getObject(column, OffsetDateTime.class);
                return value == null ? null : moment(value.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime()) + "+00";
            }
            case Types.NUMERIC, Types.DECIMAL -> {
                BigDecimal value = result.getBigDecimal(column);
                return value == null ? null : value.toPlainString();
            }
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY -> {
                byte[] value = result.getBytes(column);
                return value == null ? null : "\\x" + HexFormat.of().formatHex(value);
            }
            default -> {
                return result.getString(column);
            }
        }
    }

    /** 날짜와 시각. 초 아래는 있을 때만 적고 끝의 0 은 뗀다. */
    private static String moment(LocalDateTime value) {
        String text = SECOND.format(value);
        int nanos = value.getNano();
        if (nanos == 0) {
            return text;
        }
        String fraction = String.format("%09d", nanos);
        int end = fraction.length();
        while (fraction.charAt(end - 1) == '0') {
            end--;
        }
        return text + "." + fraction.substring(0, end);
    }
}
