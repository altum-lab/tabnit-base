package com.altumlab.tabnit.connect;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 소스에서 읽어 온 표 (카드 C-24, D2 AD-490). 열은 표에 놓인 차례이고, 행은 소스에 적은 열의 값의 글자 코드 순이다.
 * 값은 밖의 데이터베이스가 글자로 적어 준 그대로이고, 없는 값은 빈 글자다.
 *
 * @param columns 열의 이름
 * @param rows 행마다 열의 차례대로의 값
 */
public record CollectedTable(List<String> columns, List<List<String>> rows) {

    public CollectedTable {
        columns = List.copyOf(columns);
        rows = rows.stream().map(List::copyOf).toList();
    }

    /**
     * 표를 CSV 로 적는다. 같은 표는 한 글자까지 같게 적힌다: 이것이 그 판의 원본이고 해시도 여기서 난다.
     *
     * <p>UTF-8 이고 맨 앞의 표시 (BOM)가 없다. 첫 줄은 열의 이름이다. 칸마다 큰따옴표로 감싸고 값 안의 큰따옴표는 둘로
     * 적는다 (RFC 4180 의 적는 법). 줄의 끝은 \n 이다. 모든 칸을 감싸므로 빈 값뿐인 행도 빈 줄이 되지 않는다.
     */
    public byte[] toCsv() {
        StringBuilder csv = new StringBuilder();
        line(csv, this.columns);
        for (List<String> row : this.rows) {
            line(csv, row);
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void line(StringBuilder csv, List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                csv.append(',');
            }
            csv.append('"').append(cells.get(i).replace("\"", "\"\"")).append('"');
        }
        csv.append('\n');
    }
}
