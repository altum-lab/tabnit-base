package com.altumlab.tabnit.link;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * C-18 수용 기준: 표 모양의 JSON 파일을 읽어 행 단위로 넘긴다 (D6 7절 "JSON 파일", D2 AD-478, AD-482).
 *
 * <p>일반 시험이다 (지어낸 값: 빈 파일, 경계, 큰 입력, 잘못된 입력). 어느 Pack 과도 무관하다.
 */
class JsonTableReaderTest {

    private static TableFile read(String text) {
        return JsonTableReader.read(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String rejected(String text) {
        return catchThrowableOfType(TableFileRejectedException.class, () -> read(text)).code();
    }

    // ── 읽기 ────────────────────────────────────────────────────

    @Test
    void 맨_위는_객체의_목록이고_객체_하나가_행_하나다() {
        TableFile file = read("[{\"code\":\"A-1\",\"name\":\"first\"},{\"code\":\"A-2\",\"name\":\"second\"}]");

        assertThat(file.columns()).containsExactly("code", "name");
        assertThat(file.rows()).containsExactly(new TableRow(1, List.of("A-1", "first")), new TableRow(2, List.of("A-2", "second")));
        assertThat(file.skipped()).isEmpty();
    }

    @Test
    void 열_이름은_처음_나온_차례이고_객체에_없는_이름은_빈_칸이다() {
        TableFile file = read("[{\"b\":\"1\"},{\"a\":\"2\",\"b\":\"3\"},{\"c\":\"4\"}]");

        assertThat(file.columns()).containsExactly("b", "a", "c");
        assertThat(file.rows()).extracting(TableRow::values)
            .containsExactly(List.of("1", "", ""), List.of("3", "2", ""), List.of("", "", "4"));
    }

    @Test
    void 글자는_앞뒤_빈칸을_떼고_줄바꿈은_하나로_읽으며_null_은_빈_칸이다() {
        TableFile file = read("[{\" code \":\"  A-1\\u00a0\",\"memo\":\"첫 줄\\r\\n둘째 줄\",\"none\":null}]");

        assertThat(file.columns()).containsExactly("code", "memo", "none");
        assertThat(file.rows().get(0).values()).containsExactly("A-1", "첫 줄\n둘째 줄", "");
        assertThat(file.rows().get(0).typed()).isEmpty();
    }

    @Test
    void 수와_참거짓은_형식을_아는_칸이고_적힌_표기_그대로_읽는다() {
        TableFile file = read("[{\"n\":6,\"d\":0.50,\"neg\":-12,\"t\":true,\"f\":false,\"s\":\"6\"}]");

        TableRow row = file.rows().get(0);
        assertThat(row.values()).containsExactly("6", "0.50", "-12", "true", "false", "6");
        // 글자로 적은 "6" 은 CSV 의 칸과 같다: 형식을 아는 칸이 아니다.
        assertThat(row.typed()).isEqualTo(Set.of(0, 1, 2, 3, 4));
    }

    @Test
    void 지수로_적은_수는_지수_없이_읽는다() {
        TableFile file = read("[{\"a\":1.5e3,\"b\":2E-2,\"c\":12345678901234567890}]");

        assertThat(file.rows().get(0).values()).containsExactly("1500", "0.02", "12345678901234567890");
    }

    @Test
    void 풀면_터무니없이_길어지는_수는_풀지_않고_읽지_못한_칸으로_남긴다() {
        // 검토가 짚었다: 지수가 큰 수를 풀면 글자가 수억 개가 되거나 풀지 못해 멈춘다. 엑셀의 64자를 넘는 숫자와 같이 다룬다.
        TableFile file = read("[{\"code\":\"A-1\",\"a\":1e999999999,\"b\":1e-999999999,\"c\":1e9999999999,\"d\":1e63,\"e\":1e64,"
                + "\"f\":" + "9".repeat(64) + ",\"g\":" + "9".repeat(65) + "}]");

        TableRow row = file.rows().get(0);
        assertThat(row.values().get(4)).isEqualTo("1" + "0".repeat(63));
        assertThat(row.values().get(6)).isEqualTo("9".repeat(64));
        assertThat(row.unreadable().keySet()).containsExactlyInAnyOrder(1, 2, 3, 5, 7);
        assertThat(row.unreadable().get(1)).isEqualTo(new UnreadableCell("NUMBER_TOO_LONG", null));
        assertThat(row.values().get(1)).isEmpty();
    }

    @Test
    void 값의_자리에_객체나_목록이_있으면_그_칸은_읽지_못한_칸이다() {
        TableFile file = read("[{\"code\":\"A-1\",\"tags\":[\"x\",\"y\"],\"more\":{\"k\":1}},{\"code\":\"A-2\",\"tags\":\"x\"}]");

        assertThat(file.rows()).hasSize(2);
        TableRow first = file.rows().get(0);
        assertThat(first.values()).containsExactly("A-1", "", "");
        // 매핑이 그 칸을 읽으려 할 때 그 행을 건너뛴다. 쓰지 않는 열이면 보지 않는다.
        assertThat(first.unreadable()).isEqualTo(Map.of(1, new UnreadableCell("NESTED_VALUE", null), 2, new UnreadableCell("NESTED_VALUE", null)));
        assertThat(file.rows().get(1).unreadable()).isEmpty();
    }

    @Test
    void 맨_앞의_표시는_떼고_앞뒤의_빈칸과_줄바꿈은_있어도_된다() {
        TableFile file = read("﻿ \n[ { \"code\" : \"A-1\" } ]\n\n");

        assertThat(file.rows()).containsExactly(new TableRow(1, List.of("A-1")));
    }

    // ── 건너뛴 행 ─────────────────────────────────────────────────

    @Test
    void 객체가_아닌_항목은_건너뛰고_차례를_남긴다() {
        TableFile file = read("[{\"code\":\"A-1\"},\"글자\",7,null,[1],{\"code\":\"A-6\"}]");

        assertThat(file.rows()).extracting(TableRow::rowNo).containsExactly(1, 6);
        assertThat(file.skipped()).containsExactly(new SkippedRow(2, "NOT_AN_OBJECT", null), new SkippedRow(3, "NOT_AN_OBJECT", null),
                new SkippedRow(4, "NOT_AN_OBJECT", null), new SkippedRow(5, "NOT_AN_OBJECT", null));
    }

    @Test
    void 이름이_겹치거나_빈_객체는_건너뛴다() {
        TableFile file = read("[{\"code\":\"A-1\",\"code\":\"A-9\"},{\"code\":\"A-2\",\" code \":\"A-8\"},{\"\":\"x\",\"code\":\"A-3\"},"
                + "{\"code\":\"A-4\"}]");

        assertThat(file.rows()).extracting(TableRow::rowNo).containsExactly(4);
        assertThat(file.skipped()).containsExactly(new SkippedRow(1, "DUPLICATE_NAME", "code"), new SkippedRow(2, "DUPLICATE_NAME", "code"),
                new SkippedRow(3, "BLANK_NAME", null));
        // 건너뛴 객체에만 있던 이름은 열이 되지 않는다.
        assertThat(file.columns()).containsExactly("code");
    }

    @Test
    void 저장소가_받지_않는_글자가_든_객체는_건너뛴다() {
        TableFile file = read("[{\"code\":\"A\\u00001\"},{\"co\\u0000de\":\"A-2\"},{\"code\":\"A-3\"}]");

        assertThat(file.rows()).extracting(TableRow::rowNo).containsExactly(3);
        assertThat(file.skipped()).containsExactly(new SkippedRow(1, "INVALID_CHARACTER", null), new SkippedRow(2, "INVALID_CHARACTER", null));
    }

    @Test
    void 짝이_맞지_않는_글자_조각이_든_객체는_건너뛴다() {
        // JSON 은 \\ud800 처럼 반쪽만 적을 수 있다. 저장소가 받지 않는 글자다 (CSV 는 UTF-8 을 엄격하게 풀어 이런 값이 없다).
        TableFile file = read("[{\"code\":\"A\\ud800\"},{\"code\":\"\\udc00B\"},{\"co\\ud83dde\":\"A-3\"},{\"code\":\"\\ud83d\\ude00\"}]");

        assertThat(file.rows()).extracting(TableRow::rowNo).containsExactly(4);
        assertThat(file.skipped()).extracting(SkippedRow::code).containsExactly("INVALID_CHARACTER", "INVALID_CHARACTER", "INVALID_CHARACTER");
    }

    @Test
    void 항목이_없는_객체도_행이다() {
        TableFile file = read("[{\"code\":\"A-1\"},{}]");

        assertThat(file.rows()).containsExactly(new TableRow(1, List.of("A-1")), new TableRow(2, List.of("")));
    }

    @Test
    void 이름이_하나도_없는_객체뿐이면_열_이름이_없어_거부한다() {
        assertThat(rejected("[{}]")).isEqualTo("JSON_NO_ROWS");
        assertThat(rejected("[{},{}]")).isEqualTo("JSON_NO_ROWS");
    }

    // ── 파일 전체를 거부한다 ─────────────────────────────────────────

    @Test
    void JSON_이_아니거나_끝나지_않은_파일은_거부한다() {
        assertThat(rejected("code,name\nA-1,first\n")).isEqualTo("NOT_JSON");
        assertThat(rejected("[{\"code\":\"A-1\"}")).isEqualTo("NOT_JSON");
        assertThat(rejected("[{\"code\":\"A-1\",}]")).isEqualTo("NOT_JSON");
        assertThat(rejected("[{'code':'A-1'}]")).isEqualTo("NOT_JSON");
        assertThat(rejected("")).isEqualTo("NOT_JSON");
        assertThat(rejected("   ")).isEqualTo("NOT_JSON");
    }

    @Test
    void 목록_뒤에_다른_것이_이어지면_거부한다() {
        assertThat(rejected("[{\"code\":\"A-1\"}] [{\"code\":\"A-2\"}]")).isEqualTo("NOT_JSON");
        assertThat(rejected("[{\"code\":\"A-1\"}] x")).isEqualTo("NOT_JSON");
    }

    @Test
    void 맨_위가_목록이_아니면_거부한다() {
        assertThat(rejected("{\"items\":[{\"code\":\"A-1\"}]}")).isEqualTo("JSON_NOT_A_LIST");
        assertThat(rejected("\"글자\"")).isEqualTo("JSON_NOT_A_LIST");
        assertThat(rejected("7")).isEqualTo("JSON_NOT_A_LIST");
        assertThat(rejected("null")).isEqualTo("JSON_NOT_A_LIST");
    }

    @Test
    void 읽을_행이_하나도_없는_목록은_거부한다() {
        // 열 이름을 알 길이 없다: 빈 표를 판으로 받지 않는다.
        assertThat(rejected("[]")).isEqualTo("JSON_NO_ROWS");
        assertThat(rejected("[7,\"x\"]")).isEqualTo("JSON_NO_ROWS");
    }

    @Test
    void UTF_8_이_아닌_파일은_거부한다() {
        byte[] bytes = "[{\"이름\":\"값\"}]".getBytes(Charset.forName("EUC-KR"));

        assertThat(catchThrowableOfType(TableFileRejectedException.class, () -> JsonTableReader.read(bytes)).code()).isEqualTo("NOT_UTF8");
    }

    // ── 큰 입력, 같은 입력 ─────────────────────────────────────────

    @Test
    void 행이_많아도_차례대로_읽는다() {
        StringBuilder text = new StringBuilder("[");
        for (int i = 1; i <= 20_000; i++) {
            text.append(i == 1 ? "" : ",").append("{\"code\":\"K-").append(i).append("\",\"n\":").append(i).append('}');
        }
        TableFile file = read(text.append(']').toString());

        assertThat(file.rows()).hasSize(20_000);
        assertThat(file.rows().get(19_999)).isEqualTo(new TableRow(20_000, List.of("K-20000", "20000"), Set.of(1)));
    }

    @Test
    void 깊게_겹친_값은_읽지_못한_칸으로_남기고_멈추지_않는다() {
        String deep = "[".repeat(200) + "]".repeat(200);
        TableFile file = read("[{\"code\":\"A-1\",\"deep\":" + deep + "}]");

        assertThat(file.rows().get(0).unreadable()).containsKey(1);
    }

    @Test
    void 같은_파일을_두_번_읽은_결과가_같다() {
        String text = "[{\"b\":1,\"a\":\"x\"},{\"a\":\"y\",\"c\":true},7]";

        assertThat(read(text)).isEqualTo(read(text));
    }
}
