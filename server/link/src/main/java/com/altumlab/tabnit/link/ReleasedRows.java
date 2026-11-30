package com.altumlab.tabnit.link;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.json.JsonFactory;

/**
 * 격리된 행의 칸을 적어 두고, 승인했을 때 그대로 다시 읽는다 (카드 C-22, D5 5절 quarantined_row 의 cells, D2 AD-496).
 *
 * <p><b>매핑이 읽는 열의 칸만</b> 적는다. 매핑이 읽지 않는 열의 값은 남기지 않는다 (Pack 이 읽지 않기로 한 값이 격리된
 * 행의 목록에 보이지 않는다). 변경 묶음의 예약 열도 매핑이 읽는 열이 아니라 남지 않는다: 승인한 행은 언제나 넣는 행이다.
 *
 * <p>칸은 읽개가 읽은 그대로 적는다: 열의 이름, 읽은 글자, 파일이 형식을 아는 칸의 자리 (엑셀의 수와 날짜). 승인한 행은 이
 * 글에서 표 한 줄로 되살려 넣는다: 파일을 다시 읽지 않으므로 입력 자료의 파일 형식 (CSV, 엑셀, JSON)에 닿지 않고, 격리할
 * 때 읽은 값과 넣는 값이 같다. 이 글이 승인한 행을 넣은 판의 원본이다.
 *
 * <p>모양: {@code {"columns":["열",…],"values":["값",…],"typed":[자리,…]}}. 값을 읽지 못한 칸은 빈 글자로 적는다 (매핑이 읽는
 * 열에 그런 칸이 있는 행은 격리되기 전에 건너뛴다).
 */
final class ReleasedRows {

    /** link 가 스스로 적은 글을 읽는다: 받은 파일의 크기 한도 안에서 칸이 아무리 길어도 되읽는다. */
    private static final JsonFactory JSON = JsonFactory.builder()
        .streamReadConstraints(tools.jackson.core.StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build())
        .build();

    /** 되살린 행의 번호: 열 이름의 줄 바로 다음 줄이다. */
    static final int ROW_NO = 2;

    private ReleasedRows() {
    }

    /**
     * 행 하나의 칸을 적는다.
     *
     * @param kept 적어 둘 열: 매핑이 읽는 열이다. 파일의 열의 차례대로 적는다
     */
    static String cells(TableFile file, TableRow row, Set<String> kept) {
        // 적어 둘 열의 파일에서의 자리. 파일의 열의 차례 그대로다.
        List<Integer> places = new ArrayList<>();
        for (int i = 0; i < file.columns().size(); i++) {
            if (kept.contains(file.columns().get(i))) {
                places.add(i);
            }
        }
        StringBuilder text = new StringBuilder("{\"columns\":[");
        for (int n = 0; n < places.size(); n++) {
            text.append(n == 0 ? "" : ",").append(quoted(file.columns().get(places.get(n))));
        }
        text.append("],\"values\":[");
        for (int n = 0; n < places.size(); n++) {
            int i = places.get(n);
            boolean readable = i < row.values().size() && !row.unreadable().containsKey(i);
            text.append(n == 0 ? "" : ",").append(quoted(readable ? row.values().get(i) : ""));
        }
        // 형식을 아는 칸의 자리는 적어 둔 열 안에서의 자리다.
        text.append("],\"typed\":[");
        boolean first = true;
        for (int n = 0; n < places.size(); n++) {
            int i = places.get(n);
            if (row.typed().contains(i) && !row.unreadable().containsKey(i)) {
                text.append(first ? "" : ",").append(n);
                first = false;
            }
        }
        return text.append("]}").toString();
    }

    /** 승인한 행을 넣는 판의 원본: 적어 둔 칸의 글 그대로다. */
    static byte[] content(String cells) {
        return cells.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 적어 둔 칸에서 표 한 줄을 되살린다.
     *
     * @throws IllegalStateException 적어 둔 글을 읽을 수 없을 때 (link 가 적은 글이라 일어나지 않아야 한다)
     */
    static TableFile read(byte[] content) {
        Parsed parsed = parse(new String(content, StandardCharsets.UTF_8));
        return new TableFile(parsed.columns, List.of(new TableRow(ROW_NO, parsed.values, parsed.typed)), List.of());
    }

    /** 적어 둔 칸을 열의 차례대로 돌려준다. */
    static List<QuarantinedRowRecord.Cell> cellsOf(String cells) {
        Parsed parsed = parse(cells);
        List<QuarantinedRowRecord.Cell> list = new ArrayList<>();
        for (int i = 0; i < parsed.columns.size(); i++) {
            list.add(new QuarantinedRowRecord.Cell(parsed.columns.get(i), parsed.values.get(i)));
        }
        return list;
    }

    private record Parsed(List<String> columns, List<String> values, Set<Integer> typed) {
    }

    private static Parsed parse(String text) {
        List<String> columns = new ArrayList<>();
        List<String> values = new ArrayList<>();
        Set<Integer> typed = new TreeSet<>();
        try (JsonParser parser = JSON.createParser(text)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw unreadable(null);
            }
            while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                String name = parser.currentName();
                if (parser.nextToken() != JsonToken.START_ARRAY) {
                    throw unreadable(null);
                }
                JsonToken token;
                while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
                    if ("columns".equals(name) && token == JsonToken.VALUE_STRING) {
                        columns.add(parser.getString());
                    }
                    else if ("values".equals(name) && token == JsonToken.VALUE_STRING) {
                        values.add(parser.getString());
                    }
                    else if ("typed".equals(name) && token == JsonToken.VALUE_NUMBER_INT) {
                        typed.add(parser.getIntValue());
                    }
                    else {
                        throw unreadable(null);
                    }
                }
            }
        }
        catch (JacksonException e) {
            throw unreadable(e);
        }
        if (columns.isEmpty() || columns.size() != values.size()
                || typed.stream().anyMatch(index -> index < 0 || index >= columns.size())) {
            throw unreadable(null);
        }
        return new Parsed(columns, values, typed);
    }

    private static IllegalStateException unreadable(Exception cause) {
        return new IllegalStateException("격리된 행의 적어 둔 칸을 읽을 수 없습니다. 저장된 자료가 상했습니다: 관리자에게 알려 주세요.", cause);
    }

    private static String quoted(String text) {
        StringBuilder quoted = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                quoted.append('\\').append(c);
            }
            else if (c < 0x20) {
                quoted.append(String.format("\\u%04x", (int) c));
            }
            else {
                quoted.append(c);
            }
        }
        return quoted.append('"').toString();
    }
}
