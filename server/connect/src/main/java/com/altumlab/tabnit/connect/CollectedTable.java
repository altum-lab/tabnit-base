package com.altumlab.tabnit.connect;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

/**
 * 소스에서 읽어 온 표 (카드 C-24, D2 AD-492). 열은 표에 놓인 차례이고, 행은 소스에 적은 열의 값의 글자 코드 순이다.
 * 값은 밖의 데이터베이스가 글자로 적어 준 그대로이고, 없는 값은 빈 글자다.
 *
 * @param columns 열의 이름
 * @param rows 행마다 열의 차례대로의 값
 */
public record CollectedTable(List<String> columns, List<List<String>> rows) {

    public CollectedTable {
        // 행은 다시 베끼지 않는다 (큰 표가 메모리에 두 벌이 되지 않게): 고치지 못하게 감싸기만 한다. 만든 쪽이 넘긴 뒤에
        // 고치지 않는다.
        columns = List.copyOf(columns);
        rows = Collections.unmodifiableList(rows);
    }

    /**
     * 표를 CSV 로 적는다. 같은 표는 한 글자까지 같게 적힌다: 이것이 그 판의 원본이고 해시도 여기서 난다.
     *
     * <p>UTF-8 이고 맨 앞의 표시 (BOM)가 없다. 첫 줄은 열의 이름이다. 칸마다 큰따옴표로 감싸고 값 안의 큰따옴표는 둘로
     * 적는다 (RFC 4180 의 적는 법). 줄의 끝은 \n 이다. 모든 칸을 감싸므로 빈 값뿐인 행도 빈 줄이 되지 않는다.
     */
    public byte[] toCsv() {
        // 크기를 먼저 세어 꼭 그만큼의 바이트에 바로 적는다: 늘려 가며 베끼는 사본을 만들지 않는다.
        long total = lineBytes(this.columns);
        for (List<String> row : this.rows) {
            total += lineBytes(row);
        }
        if (total > Integer.MAX_VALUE - 8) {
            throw new IllegalStateException("읽어 온 표가 너무 커서 CSV 로 적을 수 없습니다");
        }
        byte[] csv = new byte[(int) total];
        int at = line(csv, 0, this.columns);
        for (List<String> row : this.rows) {
            at = line(csv, at, row);
        }
        return csv;
    }

    /**
     * {@link #toCsv()} 가 적은 것을 다시 표로 읽는다 (카드 C-26: 보관해 둔 앞의 표). 그 꼴만 읽는다: 모든 칸이 큰따옴표로
     * 감싸여 있고, 줄의 끝이 \n 이고, 첫 줄이 열의 이름이다. 다른 꼴이면 읽지 않는다.
     *
     * @throws IllegalArgumentException 그 꼴이 아닐 때
     */
    public static CollectedTable fromCsv(byte[] csv) {
        String text = new String(csv, StandardCharsets.UTF_8);
        List<List<String>> lines = new java.util.ArrayList<>();
        List<String> line = new java.util.ArrayList<>();
        int at = 0;
        while (at < text.length()) {
            if (text.charAt(at) == '\n' && line.isEmpty()) {
                // 칸이 하나도 없는 줄 (열이 없는 표의 줄).
                lines.add(List.of());
                at++;
                continue;
            }
            if (text.charAt(at) != '"') {
                throw new IllegalArgumentException("읽어 온 표를 적은 꼴이 아닙니다: 큰따옴표로 감싸지 않은 칸이 있습니다");
            }
            StringBuilder cell = new StringBuilder();
            at++;
            while (true) {
                if (at >= text.length()) {
                    throw new IllegalArgumentException("읽어 온 표를 적은 꼴이 아닙니다: 닫지 않은 칸이 있습니다");
                }
                char c = text.charAt(at++);
                if (c != '"') {
                    cell.append(c);
                }
                else if (at < text.length() && text.charAt(at) == '"') {
                    cell.append('"');
                    at++;
                }
                else {
                    break;
                }
            }
            line.add(cell.toString());
            if (at >= text.length() || (text.charAt(at) != ',' && text.charAt(at) != '\n')) {
                throw new IllegalArgumentException("읽어 온 표를 적은 꼴이 아닙니다: 칸의 뒤에 쉼표나 줄의 끝이 없습니다");
            }
            if (text.charAt(at) == '\n') {
                lines.add(List.copyOf(line));
                line = new java.util.ArrayList<>();
            }
            at++;
        }
        if (!line.isEmpty() || lines.isEmpty()) {
            throw new IllegalArgumentException("읽어 온 표를 적은 꼴이 아닙니다: 줄의 끝이 없거나 열의 이름의 줄이 없습니다");
        }
        return new CollectedTable(lines.get(0), new java.util.ArrayList<>(lines.subList(1, lines.size())));
    }

    /** 칸 하나가 CSV 에서 차지하는 바이트: 값의 UTF-8 길이, 둘로 적는 큰따옴표, 감싸는 큰따옴표 둘, 구분자나 줄의 끝 하나. */
    static long cellBytes(String value) {
        long bytes = 3;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"') {
                bytes += 2;
            }
            else if (c < 0x80) {
                bytes += 1;
            }
            else if (c < 0x800) {
                bytes += 2;
            }
            else if (Character.isHighSurrogate(c) && i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1))) {
                bytes += 4;
                i++;
            }
            else if (Character.isSurrogate(c)) {
                // 짝이 없는 대리 글자는 물음표 한 바이트로 적힌다.
                bytes += 1;
            }
            else {
                bytes += 3;
            }
        }
        return bytes;
    }

    private static long lineBytes(List<String> cells) {
        long bytes = cells.isEmpty() ? 1 : 0;
        for (String cell : cells) {
            bytes += cellBytes(cell);
        }
        return bytes;
    }

    private static int line(byte[] csv, int from, List<String> cells) {
        int at = from;
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                csv[at++] = ',';
            }
            csv[at++] = '"';
            byte[] value = cells.get(i).replace("\"", "\"\"").getBytes(StandardCharsets.UTF_8);
            System.arraycopy(value, 0, csv, at, value.length);
            at += value.length;
            csv[at++] = '"';
        }
        csv[at++] = '\n';
        return at;
    }
}
