package com.altumlab.tabnit.connect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * C-26 가운데 저장소를 쓰지 않는 일: 앞에 읽은 표와 지금 읽은 표를 견줘 바뀐 행만 담는다 (D2 AD-499).
 *
 * <p>Pack 과 무관한 일반 시험이다: 빈 표, 경계, 견줄 수 없는 표. 모든 이름과 값은 지어낸 것이다.
 */
class TableChangesTest {

    private static final String MARK = "change_mark";

    private static CollectedTable table(List<String> columns, String... rows) {
        List<List<String>> all = new ArrayList<>();
        for (String row : rows) {
            all.add(List.of(row.split("\\|", -1)));
        }
        return new CollectedTable(columns, all);
    }

    private static Optional<TableChanges.Increment> between(CollectedTable before, CollectedTable now, String... keys) {
        return TableChanges.between(before, now, List.of(keys), MARK, "GONE");
    }

    @Test
    void 더한_행과_바뀐_행은_그대로_없어진_행은_키만_담는다() {
        List<String> columns = List.of("code", "name", "size");
        CollectedTable before = table(columns, "a|가|1", "b|나|2", "c|다|3", "d|라|4");
        CollectedTable now = table(columns, "a|가|1", "b|나나|2", "d|라|40", "e|마|5");

        TableChanges.Increment increment = between(before, now, "code").orElseThrow();

        assertThat(increment.added()).isEqualTo(1);
        assertThat(increment.changed()).isEqualTo(2);
        assertThat(increment.removed()).isEqualTo(1);
        assertThat(increment.count()).isEqualTo(4);
        assertThat(increment.bundle().columns()).containsExactly("code", "name", "size", MARK);
        // 지금의 표의 차례대로 더한 행과 바뀐 행, 그 뒤에 없어진 행. 없어진 행은 키 열만 값이 있다.
        assertThat(increment.bundle().rows()).containsExactly(List.of("b", "나나", "2", ""), List.of("d", "라", "40", ""),
                List.of("e", "마", "5", ""), List.of("c", "", "", "GONE"));
        // 같은 입력에는 같은 결과.
        assertThat(between(before, now, "code")).contains(increment);
    }

    @Test
    void 바뀐_것이_없으면_묶음에_행이_없고_행의_차례만_바뀐_것은_바뀐_것이_아니다() {
        List<String> columns = List.of("code", "name");
        CollectedTable before = table(columns, "a|가", "b|나");

        TableChanges.Increment same = between(before, table(columns, "a|가", "b|나"), "code").orElseThrow();
        assertThat(same.count()).isZero();
        assertThat(same.bundle().rows()).isEmpty();
        assertThat(same.bundle().columns()).containsExactly("code", "name", MARK);

        assertThat(between(before, table(columns, "b|나", "a|가"), "code").orElseThrow().count()).isZero();
        // 빈 표끼리, 빈 표에서 채워진 표로, 채워진 표에서 빈 표로.
        assertThat(between(table(columns), table(columns), "code").orElseThrow().count()).isZero();
        TableChanges.Increment filled = between(table(columns), before, "code").orElseThrow();
        assertThat(filled.added()).isEqualTo(2);
        assertThat(filled.bundle().rows()).containsExactly(List.of("a", "가", ""), List.of("b", "나", ""));
        TableChanges.Increment emptied = between(before, table(columns), "code").orElseThrow();
        assertThat(emptied.removed()).isEqualTo(2);
        assertThat(emptied.bundle().rows()).containsExactly(List.of("a", "", "GONE"), List.of("b", "", "GONE"));
    }

    @Test
    void 키_열이_여럿이면_모두가_같아야_같은_행이다() {
        List<String> columns = List.of("site", "no", "note");
        CollectedTable before = table(columns, "s1|1|가", "s1|2|나", "s2|1|다");
        CollectedTable now = table(columns, "s1|1|가", "s2|1|다다", "s2|2|라");

        TableChanges.Increment increment = between(before, now, "site", "no").orElseThrow();

        assertThat(increment.bundle().rows()).containsExactly(List.of("s2", "1", "다다", ""), List.of("s2", "2", "라", ""),
                List.of("s1", "2", "", "GONE"));
        // 값을 이어 붙여 같아 보이는 키는 같은 행이 아니다.
        CollectedTable joinedBefore = table(columns, "ab|c|가");
        CollectedTable joinedNow = table(columns, "a|bc|가");
        assertThat(between(joinedBefore, joinedNow, "site", "no").orElseThrow().count()).isEqualTo(2);
    }

    @Test
    void 견줄_수_없으면_증분을_내지_않는다() {
        List<String> columns = List.of("code", "name");
        CollectedTable before = table(columns, "a|가", "b|나");
        CollectedTable now = table(columns, "a|가", "b|나나");

        // 열이 달라졌다 (더했다, 뺐다, 차례가 바뀌었다, 이름이 바뀌었다).
        assertThat(between(before, table(List.of("code", "name", "more"), "a|가|x"), "code")).isEmpty();
        assertThat(between(before, table(List.of("code"), "a"), "code")).isEmpty();
        assertThat(between(before, table(List.of("name", "code"), "가|a"), "code")).isEmpty();
        assertThat(between(before, table(List.of("code", "title"), "a|가"), "code")).isEmpty();
        // 키 열이 표에 없다, 키 열을 주지 않았다.
        assertThat(between(before, now, "id")).isEmpty();
        assertThat(between(before, now)).isEmpty();
        // 키가 겹친다 (지금의 표, 앞의 표), 키가 비었다.
        assertThat(between(before, table(columns, "a|가", "a|나"), "code")).isEmpty();
        assertThat(between(table(columns, "a|가", "a|나"), now, "code")).isEmpty();
        assertThat(between(before, table(columns, "a|가", "|나"), "code")).isEmpty();
        // 표에 이미 표시의 열과 같은 이름의 열이 있다.
        List<String> marked = List.of("code", MARK);
        assertThat(between(table(marked, "a|x"), table(marked, "a|y"), "code")).isEmpty();
    }

    @Test
    void 미루는_키의_행은_담지_않고_넣은_것으로_치지_않는다() {
        List<String> columns = List.of("code", "name");
        CollectedTable before = table(columns, "a|가", "b|나", "c|다", "d|라");
        // a 는 바뀌었고 (미룬다), b 는 바뀌었고 (넣는다), c 는 없어졌고 (미룬다), d 는 없어졌고 (넣는다), e 는 더했고 (미룬다),
        // f 는 더했다 (넣는다).
        CollectedTable now = table(columns, "a|가가", "b|나나", "e|마", "f|바");
        CollectedTable held = new CollectedTable(List.of("code"), new ArrayList<>(List.of(List.of("a"), List.of("c"), List.of("e"),
                List.of("z"))));

        TableChanges.Increment increment = TableChanges.between(before, now, List.of("code"), MARK, "GONE", held).orElseThrow();

        assertThat(increment.bundle().rows()).containsExactly(List.of("b", "나나", ""), List.of("f", "바", ""), List.of("d", "", "GONE"));
        assertThat(increment.count()).isEqualTo(3);
        assertThat(List.of(increment.added(), increment.changed(), increment.removed(), increment.deferred())).containsExactly(1, 1, 1, 3);
        // 넣은 뒤에 둘 표: 미룬 a 는 앞의 값, 미룬 c 는 남아 있고, 미룬 e 는 없다. 넣은 b, f 는 지금의 값이고 d 는 없다.
        assertThat(increment.delivered().columns()).isEqualTo(columns);
        assertThat(increment.delivered().rows()).containsExactly(List.of("a", "가"), List.of("b", "나나"), List.of("f", "바"),
                List.of("c", "다"));
        assertThat(increment.deliveredKeys().columns()).containsExactly("code");
        assertThat(increment.deliveredKeys().rows()).containsExactly(List.of("b"), List.of("f"), List.of("d"));
        // 그 표와 지금의 표를 미루는 키 없이 다시 견주면 미룬 것만 나온다: 미룬 행은 다음에 다시 고른다.
        TableChanges.Increment later = between(increment.delivered(), now, "code").orElseThrow();
        assertThat(later.bundle().rows()).containsExactly(List.of("a", "가가", ""), List.of("e", "마", ""), List.of("c", "", "GONE"));
        assertThat(later.deferred()).isZero();
        assertThat(later.delivered().rows()).containsExactlyInAnyOrderElementsOf(now.rows());
        // 미루는 키가 없거나 그 열이 키 열과 다르면 미루지 않는다. 바뀐 것이 모두 미룬 행이면 묶음이 비고 표는 앞의 것이다.
        assertThat(between(before, now, "code").orElseThrow().deferred()).isZero();
        CollectedTable otherColumns = new CollectedTable(List.of("name"), new ArrayList<>(List.of(List.of("a"))));
        assertThat(TableChanges.between(before, now, List.of("code"), MARK, "GONE", otherColumns).orElseThrow().deferred()).isZero();
        CollectedTable all = new CollectedTable(List.of("code"), new ArrayList<>(List.of(List.of("a"), List.of("b"), List.of("c"),
                List.of("d"), List.of("e"), List.of("f"))));
        TableChanges.Increment nothing = TableChanges.between(before, now, List.of("code"), MARK, "GONE", all).orElseThrow();
        assertThat(nothing.count()).isZero();
        assertThat(nothing.deferred()).isEqualTo(6);
        assertThat(nothing.delivered().rows()).containsExactlyInAnyOrderElementsOf(before.rows());
    }

    @Test
    void 표의_키를_모으고_합친다() {
        List<String> columns = List.of("site", "no", "note");
        CollectedTable table = table(columns, "s1|1|가", "s1|2|나", "s2|1|다");

        CollectedTable keys = TableChanges.keysOf(table, List.of("site", "no")).orElseThrow();
        assertThat(keys.columns()).containsExactly("site", "no");
        assertThat(keys.rows()).containsExactly(List.of("s1", "1"), List.of("s1", "2"), List.of("s2", "1"));
        assertThat(TableChanges.keysOf(table(columns), List.of("site")).orElseThrow().rows()).isEmpty();
        // 키 열이 없다, 주지 않았다, 키가 겹친다, 키가 비었다.
        assertThat(TableChanges.keysOf(table, List.of("id"))).isEmpty();
        assertThat(TableChanges.keysOf(table, List.of())).isEmpty();
        assertThat(TableChanges.keysOf(table, List.of("site"))).isEmpty();
        assertThat(TableChanges.keysOf(table(columns, "|1|가"), List.of("site", "no"))).isEmpty();

        CollectedTable more = new CollectedTable(List.of("site", "no"), new ArrayList<>(List.of(List.of("s2", "1"), List.of("s3", "1"))));
        assertThat(TableChanges.unionKeys(keys, more).rows()).containsExactly(List.of("s1", "1"), List.of("s1", "2"), List.of("s2", "1"),
                List.of("s3", "1"));
        // 앞의 것이 없거나 열이 다르면 뒤의 것만 남는다.
        assertThat(TableChanges.unionKeys(null, more)).isEqualTo(more);
        assertThat(TableChanges.unionKeys(new CollectedTable(List.of("site"), new ArrayList<>(List.of(List.of("s9")))), more))
            .isEqualTo(more);
    }

    @Test
    void 적은_표를_다시_읽으면_같은_표다() {
        CollectedTable table = new CollectedTable(List.of("code", "이름, 쉼표", "따\"옴표"),
                new ArrayList<>(List.of(List.of("a", "줄\n바꿈", "\"\""), List.of("", "", ""), List.of("한글", ",", "끝\r"))));

        CollectedTable read = CollectedTable.fromCsv(table.toCsv());

        assertThat(read).isEqualTo(table);
        assertThat(read.toCsv()).isEqualTo(table.toCsv());
        // 행이 없는 표, 열이 없는 표.
        CollectedTable empty = new CollectedTable(List.of("code"), new ArrayList<>());
        assertThat(CollectedTable.fromCsv(empty.toCsv())).isEqualTo(empty);
        CollectedTable noColumns = new CollectedTable(List.of(), new ArrayList<>());
        assertThat(CollectedTable.fromCsv(noColumns.toCsv())).isEqualTo(noColumns);
        // 그 꼴이 아닌 것은 읽지 않는다.
        for (String bad : new String[] { "", "code\n", "\"code\"", "\"code\n", "\"a\"x\n", "\"a\",\n" }) {
            assertThatThrownBy(() -> CollectedTable.fromCsv(bad.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .as(bad)
                .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
