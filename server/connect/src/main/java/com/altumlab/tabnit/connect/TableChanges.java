package com.altumlab.tabnit.connect;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 앞에 읽은 표와 지금 읽은 표를 견줘 바뀐 행만 담은 표를 만든다 (카드 C-26, D2 AD-499). 이것이 증분이다.
 *
 * <p>행은 키 열의 값으로 맞춘다. 지금의 표에만 있는 행 (더한 행)과 값이 하나라도 다른 행 (바뀐 행)은 지금의 행 그대로
 * 담고, 앞의 표에만 있는 행 (없어진 행)은 키 열의 값만 담아 지운다고 표시한다. 담는 차례는 정해져 있다: 지금의 표의
 * 차례대로 더한 행과 바뀐 행, 그 뒤에 앞의 표의 차례대로 없어진 행. 저장소도 밖의 시스템도 쓰지 않는다.
 *
 * <p>표시를 어느 열에 무슨 글자로 적는지는 부르는 쪽이 준다 (변경 묶음의 형식은 엔진의 것이다: 이 모듈은 엔진을 모른다).
 */
public final class TableChanges {

    private TableChanges() {
    }

    /**
     * 증분.
     *
     * @param bundle 바뀐 행만 담은 표. 지금의 표의 열에 표시의 열 하나를 끝에 더한 것이다. 바뀐 것이 없으면 행이 없다
     * @param added 더한 행의 수
     * @param changed 바뀐 행의 수
     * @param removed 없어진 행의 수
     */
    public record Increment(CollectedTable bundle, int added, int changed, int removed) {

        /** 증분 건수: 묶음에 담긴 행의 수. */
        public int count() {
            return added + changed + removed;
        }
    }

    /**
     * 두 표를 견준다.
     *
     * @param previous 앞에 읽은 표
     * @param current 지금 읽은 표
     * @param keyColumns 행을 맞추는 키 열의 이름. 하나 이상
     * @param markColumn 표시를 적을 열의 이름
     * @param removeMark 없어진 행에 적을 표시. 더한 행과 바뀐 행의 표시는 빈 글자다
     * @return 증분. 견줄 수 없으면 비어 있다: 두 표의 열이 다르다, 키 열이 표에 없다, 키가 비었거나 겹치는 행이 있다, 표에
     *         이미 표시의 열과 같은 이름의 열이 있다. 그때는 부르는 쪽이 표 전체를 넣는다
     */
    public static Optional<Increment> between(CollectedTable previous, CollectedTable current, List<String> keyColumns,
            String markColumn, String removeMark) {
        List<String> columns = current.columns();
        if (keyColumns.isEmpty() || !columns.equals(previous.columns()) || columns.contains(markColumn)) {
            return Optional.empty();
        }
        int[] keyAt = new int[keyColumns.size()];
        for (int i = 0; i < keyAt.length; i++) {
            keyAt[i] = columns.indexOf(keyColumns.get(i));
            if (keyAt[i] < 0) {
                return Optional.empty();
            }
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
        Map<List<String>, List<String>> now = new LinkedHashMap<>();
        int added = 0;
        int changed = 0;
        for (List<String> row : current.rows()) {
            List<String> key = keyOf(row, keyAt);
            if (key == null || now.put(key, row) != null) {
                return Optional.empty();
            }
            List<String> old = before.get(key);
            if (old == null) {
                added++;
            }
            else if (old.equals(row)) {
                continue;
            }
            else {
                changed++;
            }
            List<String> marked = new ArrayList<>(row);
            marked.add("");
            bundle.add(List.copyOf(marked));
        }
        int removed = 0;
        for (Map.Entry<List<String>, List<String>> gone : before.entrySet()) {
            if (now.containsKey(gone.getKey())) {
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
        }
        List<String> bundleColumns = new ArrayList<>(columns);
        bundleColumns.add(markColumn);
        return Optional.of(new Increment(new CollectedTable(bundleColumns, bundle), added, changed, removed));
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
        return key;
    }
}
