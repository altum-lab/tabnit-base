package com.altumlab.tabnit.connect;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 앞에 읽은 표와 지금 읽은 표를 견줘 바뀐 행만 담은 표를 만든다 (카드 C-26, D2 AD-499). 이것이 증분이다.
 *
 * <p>행은 키 열의 값으로 맞춘다. 지금의 표에만 있는 행 (더한 행)과 값이 하나라도 다른 행 (바뀐 행)은 지금의 행 그대로
 * 담고, 앞의 표에만 있는 행 (없어진 행)은 키 열의 값만 담아 지운다고 표시한다. 담는 차례는 정해져 있다: 지금의 표의
 * 차례대로 더한 행과 바뀐 행, 그 뒤에 앞의 표의 차례대로 없어진 행. 저장소도 밖의 시스템도 쓰지 않는다.
 *
 * <p>미루라고 받은 키의 행은 바뀌었어도 담지 않는다 (그 날 이미 넣은 행이다: 같은 날 다시 고치는 묶음은 받아들여지지
 * 않는다). 미룬 행은 "넣은 것"으로 치지 않는다: 다음에 견줄 표에 앞의 값 그대로 남겨, 다음 수집이 다시 고른다.
 *
 * <p>표시를 어느 열에 무슨 글자로 적는지는 부르는 쪽이 준다 (변경 묶음의 형식은 엔진의 것이다: 이 모듈은 엔진을 모른다).
 */
public final class TableChanges {

    private TableChanges() {
    }

    /**
     * 증분.
     *
     * @param bundle 바뀐 행만 담은 표. 지금의 표의 열에 표시의 열 하나를 끝에 더한 것이다. 넣을 것이 없으면 행이 없다
     * @param added 묶음에 담은 더한 행의 수
     * @param changed 묶음에 담은 바뀐 행의 수
     * @param removed 묶음에 담은 없어진 행의 수
     * @param deferred 바뀌었으나 미룬 행의 수. 묶음에 없다
     * @param delivered 이 묶음이 받아들여진 뒤에 "마지막으로 읽어 넣은 표"로 둘 표: 지금의 표에서 미룬 행만 앞의 값으로
     *        되돌린 것이다 (미룬 더한 행은 없고, 미룬 없어진 행은 남아 있다)
     * @param deliveredKeys 묶음에 담은 행의 키. 열은 키 열이다
     */
    public record Increment(CollectedTable bundle, int added, int changed, int removed, int deferred, CollectedTable delivered,
            CollectedTable deliveredKeys) {

        /** 증분 건수: 묶음에 담긴 행의 수. */
        public int count() {
            return added + changed + removed;
        }
    }

    /** 미루는 키 없이 견준다. */
    public static Optional<Increment> between(CollectedTable previous, CollectedTable current, List<String> keyColumns,
            String markColumn, String removeMark) {
        return between(previous, current, keyColumns, markColumn, removeMark, null);
    }

    /**
     * 두 표를 견준다.
     *
     * @param previous 앞에 읽어 넣은 표
     * @param current 지금 읽은 표
     * @param keyColumns 행을 맞추는 키 열의 이름. 하나 이상
     * @param markColumn 표시를 적을 열의 이름
     * @param removeMark 없어진 행에 적을 표시. 더한 행과 바뀐 행의 표시는 빈 글자다
     * @param heldKeys 미루는 키. 열은 키 열 (같은 차례)이다. 없으면 null. 열이 키 열과 다르면 미루는 키가 없는 것으로 본다
     * @return 증분. 견줄 수 없으면 비어 있다: 두 표의 열이 다르다, 키 열이 표에 없다, 키가 비었거나 겹치는 행이 있다, 표에
     *         이미 표시의 열과 같은 이름의 열이 있다. 그때는 부르는 쪽이 표 전체를 넣는다
     */
    public static Optional<Increment> between(CollectedTable previous, CollectedTable current, List<String> keyColumns,
            String markColumn, String removeMark, CollectedTable heldKeys) {
        List<String> columns = current.columns();
        if (!columns.equals(previous.columns()) || columns.contains(markColumn)) {
            return Optional.empty();
        }
        int[] keyAt = keyAt(columns, keyColumns);
        if (keyAt == null) {
            return Optional.empty();
        }
        Set<List<String>> held = new LinkedHashSet<>();
        if (heldKeys != null && heldKeys.columns().equals(keyColumns)) {
            held.addAll(heldKeys.rows());
        }
        // 키로 찾는 데만 쓴다. 담는 차례는 표의 차례다.
        Map<List<String>, List<String>> before = new LinkedHashMap<>();
        for (List<String> row : previous.rows()) {
            List<String> key = keyOf(row, keyAt);
            if (key == null || before.put(key, row) != null) {
                return Optional.empty();
            }
        }
        List<List<String>> bundle = new ArrayList<>();
        List<List<String>> delivered = new ArrayList<>();
        List<List<String>> deliveredKeys = new ArrayList<>();
        Map<List<String>, List<String>> now = new LinkedHashMap<>();
        int added = 0;
        int changed = 0;
        int deferred = 0;
        for (List<String> row : current.rows()) {
            List<String> key = keyOf(row, keyAt);
            if (key == null || now.put(key, row) != null) {
                return Optional.empty();
            }
            List<String> old = before.get(key);
            if (old != null && old.equals(row)) {
                delivered.add(row);
                continue;
            }
            if (held.contains(key)) {
                // 미룬다. 넣은 것으로 치지 않는다: 앞의 값이 있으면 그대로 두고, 더한 행이면 두지 않는다.
                deferred++;
                if (old != null) {
                    delivered.add(old);
                }
                continue;
            }
            if (old == null) {
                added++;
            }
            else {
                changed++;
            }
            List<String> marked = new ArrayList<>(row);
            marked.add("");
            bundle.add(List.copyOf(marked));
            delivered.add(row);
            deliveredKeys.add(key);
        }
        int removed = 0;
        for (Map.Entry<List<String>, List<String>> gone : before.entrySet()) {
            if (now.containsKey(gone.getKey())) {
                continue;
            }
            if (held.contains(gone.getKey())) {
                deferred++;
                delivered.add(gone.getValue());
                continue;
            }
            removed++;
            // 지우는 행은 키 열만 읽힌다: 다른 칸은 비운다.
            List<String> marked = new ArrayList<>();
            for (int i = 0; i < columns.size(); i++) {
                marked.add("");
            }
            for (int at : keyAt) {
                marked.set(at, gone.getValue().get(at));
            }
            marked.add(removeMark);
            bundle.add(List.copyOf(marked));
            deliveredKeys.add(gone.getKey());
        }
        List<String> bundleColumns = new ArrayList<>(columns);
        bundleColumns.add(markColumn);
        return Optional.of(new Increment(new CollectedTable(bundleColumns, bundle), added, changed, removed, deferred,
                new CollectedTable(columns, delivered), new CollectedTable(keyColumns, deliveredKeys)));
    }

    /**
     * 표의 모든 행의 키. 열은 키 열이다.
     *
     * @return 키의 표. 키 열이 표에 없거나, 키가 비었거나 겹치는 행이 있으면 비어 있다
     */
    public static Optional<CollectedTable> keysOf(CollectedTable table, List<String> keyColumns) {
        int[] keyAt = keyAt(table.columns(), keyColumns);
        if (keyAt == null) {
            return Optional.empty();
        }
        Set<List<String>> keys = new LinkedHashSet<>();
        for (List<String> row : table.rows()) {
            List<String> key = keyOf(row, keyAt);
            if (key == null || !keys.add(key)) {
                return Optional.empty();
            }
        }
        return Optional.of(new CollectedTable(keyColumns, new ArrayList<>(keys)));
    }

    /** 두 키의 표를 합친다. 앞의 것의 차례 뒤에 뒤의 것에만 있는 키가 온다. 열이 다르면 뒤의 것만 남는다. */
    public static CollectedTable unionKeys(CollectedTable first, CollectedTable second) {
        if (first == null || !first.columns().equals(second.columns())) {
            return second;
        }
        Set<List<String>> keys = new LinkedHashSet<>(first.rows());
        keys.addAll(second.rows());
        return new CollectedTable(second.columns(), new ArrayList<>(keys));
    }

    private static int[] keyAt(List<String> columns, List<String> keyColumns) {
        if (keyColumns.isEmpty()) {
            return null;
        }
        int[] keyAt = new int[keyColumns.size()];
        for (int i = 0; i < keyAt.length; i++) {
            keyAt[i] = columns.indexOf(keyColumns.get(i));
            if (keyAt[i] < 0) {
                return null;
            }
        }
        return keyAt;
    }

    /** 행의 키. 키 열의 값이 하나라도 비었으면 (또는 행이 짧으면) null: 그런 행은 맞출 수 없다. */
    private static List<String> keyOf(List<String> row, int[] keyAt) {
        List<String> key = new ArrayList<>(keyAt.length);
        for (int at : keyAt) {
            if (at >= row.size() || row.get(at).isEmpty()) {
                return null;
            }
            key.add(row.get(at));
        }
        return List.copyOf(key);
    }
}
