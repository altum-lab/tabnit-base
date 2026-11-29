package com.altumlab.tabnit.link;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.json.JsonFactory;

/**
 * 표 모양의 JSON 파일을 읽어 행 단위로 넘긴다 (카드 C-18, D6 7절 "JSON 파일", D2 AD-478, AD-482).
 *
 * <p>파일의 맨 위는 객체의 목록이다. 객체 하나가 행 하나이고, 객체의 이름이 열 이름이다. 값은 글자, 수, 참·거짓, null 만
 * 읽는다: 값의 자리에 객체나 목록이 있으면 그 칸은 읽지 못한 칸이다 (겹쳐 들어간 모양은 받지 않는다).
 * UTF-8 만 받는다. JSON 을 읽는 라이브러리는 Jackson 이고 link 안에서만 쓴다.
 *
 * <p>파일 수준의 문제는 파일 전체를 거부하고, 행 수준의 문제는 그 행만 건너뛰며 행 번호와 이유를 남긴다.
 * 특정 파일의 이름을 알지 못한다. 열이 무엇인지는 매핑이 정한다.
 */
final class JsonTableReader {

    /** 읽는 수의 가장 긴 표기 (글자 수). 엑셀의 칸과 같은 한도다 (D6 7절 "엑셀 파일": 64자를 넘는 숫자는 읽지 못한 칸이다). */
    private static final int MAX_NUMBER_LENGTH = 64;

    /** 설정을 바꾸지 않은 읽개다: 표준 JSON 만 받는다 (작은따옴표, 주석, 끝의 쉼표를 받지 않는다). */
    private static final JsonFactory FACTORY = new JsonFactory();

    private JsonTableReader() {
    }

    /** 읽는 중인 객체 하나. 이름이 적힌 차례를 지킨다. */
    private static final class Raw {

        final int rowNo;

        final Map<String, String> values = new LinkedHashMap<>();

        final Set<String> typed = new HashSet<>();

        final Set<String> nested = new HashSet<>();

        final Set<String> tooLong = new HashSet<>();

        Raw(int rowNo) {
            this.rowNo = rowNo;
        }
    }

    /**
     * @param content 파일의 바이트
     * @throws TableFileRejectedException UTF-8 이 아니거나, JSON 이 아니거나, 맨 위가 목록이 아니거나, 읽을 행이 없을 때
     */
    static TableFile read(byte[] content) {
        Objects.requireNonNull(content, "파일의 내용은 반드시 있어야 합니다");
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(content))
                .toString();
        }
        catch (CharacterCodingException e) {
            throw new TableFileRejectedException("NOT_UTF8", "파일이 UTF-8 이 아닙니다. UTF-8 로 저장해 다시 넣으세요.");
        }
        // 맨 앞의 표시(BOM, U+FEFF). 눈에 보이지 않는 글자라 소스에는 글자 코드로 적는다.
        if (!text.isEmpty() && text.charAt(0) == 0xFEFF) {
            text = text.substring(1);
        }
        List<Raw> raws = new ArrayList<>();
        List<SkippedRow> skipped = new ArrayList<>();
        try (JsonParser parser = FACTORY.createParser(text)) {
            JsonToken first = parser.nextToken();
            if (first == null) {
                throw notJson(null);
            }
            if (first != JsonToken.START_ARRAY) {
                throw new TableFileRejectedException("JSON_NOT_A_LIST",
                        "파일의 맨 위가 목록이 아닙니다. 행마다 객체 하나인 목록 ([ {...}, {...} ])으로 적어 다시 넣으세요.");
            }
            int rowNo = 0;
            while (true) {
                JsonToken token = parser.nextToken();
                if (token == null) {
                    throw notJson(null);
                }
                if (token == JsonToken.END_ARRAY) {
                    break;
                }
                rowNo++;
                if (token != JsonToken.START_OBJECT) {
                    // 객체가 아닌 항목 (글자, 수, null, 목록)은 행이 아니다.
                    parser.skipChildren();
                    skipped.add(new SkippedRow(rowNo, "NOT_AN_OBJECT", null));
                    continue;
                }
                row(parser, rowNo, raws, skipped);
            }
            if (parser.nextToken() != null) {
                // 목록 뒤에 다른 것이 이어진다.
                throw notJson(null);
            }
        }
        catch (JacksonException e) {
            throw notJson(e.getLocation() == null ? null : "줄 " + e.getLocation().getLineNr());
        }
        // 열 이름을 알 길이 없는 파일: 객체가 하나도 없거나, 있는 객체에 이름이 하나도 없다.
        if (raws.stream().allMatch(raw -> raw.values.isEmpty())) {
            throw new TableFileRejectedException("JSON_NO_ROWS",
                    "파일에 읽을 행이 하나도 없습니다. 목록 안에 행마다 객체 하나를 적어 다시 넣으세요.");
        }
        // 열 이름은 받아들인 객체에서 처음 나온 차례다. 건너뛴 객체에만 있던 이름은 열이 되지 않는다.
        List<String> columns = new ArrayList<>();
        Map<String, Integer> indexOf = new HashMap<>();
        for (Raw raw : raws) {
            for (String name : raw.values.keySet()) {
                if (!indexOf.containsKey(name)) {
                    indexOf.put(name, columns.size());
                    columns.add(name);
                }
            }
        }
        List<TableRow> rows = new ArrayList<>();
        for (Raw raw : raws) {
            List<String> values = new ArrayList<>();
            Set<Integer> typed = new HashSet<>();
            Map<Integer, UnreadableCell> unreadable = new HashMap<>();
            for (int i = 0; i < columns.size(); i++) {
                String name = columns.get(i);
                // 객체에 없는 이름은 빈 칸이다.
                values.add(raw.values.getOrDefault(name, ""));
                if (raw.typed.contains(name)) {
                    typed.add(i);
                }
                if (raw.nested.contains(name)) {
                    unreadable.put(i, new UnreadableCell("NESTED_VALUE", null));
                }
                if (raw.tooLong.contains(name)) {
                    unreadable.put(i, new UnreadableCell("NUMBER_TOO_LONG", null));
                }
            }
            rows.add(new TableRow(raw.rowNo, values, typed, unreadable));
        }
        return new TableFile(columns, rows, skipped);
    }

    /** 객체 하나를 끝까지 읽는다. 틀린 객체도 끝까지 읽어 넘기고 건너뛴 행으로 남긴다. */
    private static void row(JsonParser parser, int rowNo, List<Raw> raws, List<SkippedRow> skipped) {
        Raw raw = new Raw(rowNo);
        String problem = null;
        String problemDetail = null;
        while (true) {
            JsonToken token = parser.nextToken();
            if (token == null) {
                throw notJson(null);
            }
            if (token == JsonToken.END_OBJECT) {
                break;
            }
            // 이름도 열 이름처럼 앞뒤 빈칸을 떼고 읽는다 (D2 AD-167).
            String name = CsvTableReader.trim(parser.currentName());
            JsonToken value = parser.nextToken();
            if (value == null) {
                throw notJson(null);
            }
            String read = "";
            boolean typed = false;
            boolean nested = false;
            boolean tooLong = false;
            switch (value) {
                case VALUE_STRING -> read = CsvTableReader.trim(parser.getString().replace("\r\n", "\n").replace('\r', '\n'));
                case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> {
                    // 적힌 표기 그대로 읽는다. 지수로 적은 수만 지수 없이 푼다.
                    String written = parser.getString();
                    read = plain(written);
                    typed = true;
                    if (read == null) {
                        // 풀면 터무니없이 길어지는 수다. 풀지 않는다 (지수 하나로 글자가 수억 개가 될 수 있다).
                        read = "";
                        tooLong = true;
                    }
                }
                case VALUE_TRUE, VALUE_FALSE -> {
                    read = value == JsonToken.VALUE_TRUE ? "true" : "false";
                    typed = true;
                }
                case VALUE_NULL -> read = "";
                default -> {
                    // 객체나 목록: 겹쳐 들어간 모양은 읽지 않는다.
                    parser.skipChildren();
                    nested = true;
                }
            }
            if (problem != null) {
                continue;
            }
            if (unstorable(name) || unstorable(read)) {
                problem = "INVALID_CHARACTER";
            }
            else if (name.isEmpty()) {
                problem = "BLANK_NAME";
            }
            else if (raw.values.containsKey(name)) {
                problem = "DUPLICATE_NAME";
                problemDetail = name;
            }
            else {
                raw.values.put(name, read);
                if (typed) {
                    raw.typed.add(name);
                }
                if (nested) {
                    raw.nested.add(name);
                }
                if (tooLong) {
                    raw.tooLong.add(name);
                }
            }
        }
        if (problem != null) {
            skipped.add(new SkippedRow(rowNo, problem, problemDetail));
        }
        else {
            raws.add(raw);
        }
    }

    /**
     * 수의 표기를 지수 없이 적는다. 지수가 없으면 적힌 그대로다.
     *
     * @return 풀어 적은 표기. 가장 긴 표기의 한도를 넘으면 null (풀어 보지 않고 안다)
     */
    private static String plain(String written) {
        if (written.indexOf('e') < 0 && written.indexOf('E') < 0) {
            return written.length() > MAX_NUMBER_LENGTH ? null : written;
        }
        BigDecimal number;
        try {
            number = new BigDecimal(written);
        }
        catch (NumberFormatException e) {
            // 지수가 수의 범위를 넘는다 (1e9999999999). 풀 수 없다: 한도를 넘는 수와 같이 다룬다.
            return null;
        }
        // 풀어 적은 글자 수는 자릿수와 지수의 크기로 정해진다. 풀기 전에 견준다.
        long digits = (long) number.precision() + Math.abs((long) number.scale());
        if (digits > MAX_NUMBER_LENGTH) {
            return null;
        }
        String plain = number.toPlainString();
        return plain.length() > MAX_NUMBER_LENGTH ? null : plain;
    }

    /** 저장소가 받지 않는 글자가 들었는가: NUL, 그리고 짝이 맞지 않는 글자 조각 (JSON 은 \\ud800 처럼 반쪽만 적을 수 있다). */
    private static boolean unstorable(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\u0000') {
                return true;
            }
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))) {
                    return true;
                }
                i++;
            }
            else if (Character.isLowSurrogate(c)) {
                return true;
            }
        }
        return false;
    }

    private static TableFileRejectedException notJson(String where) {
        return new TableFileRejectedException("NOT_JSON", where,
                "파일을 JSON 으로 읽을 수 없습니다" + (where == null ? "" : " (" + where + ")")
                        + ". 행마다 객체 하나인 목록 ([ {...}, {...} ])을 UTF-8 로 저장해 다시 넣으세요.");
    }
}
