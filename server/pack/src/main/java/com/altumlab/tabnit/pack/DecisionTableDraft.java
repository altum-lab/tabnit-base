package com.altumlab.tabnit.pack;

import java.util.List;

/**
 * 결정표를 격자로 적은 것 (카드 B-40, B-43, D2 AD-568, AD-571): 열은 조건, 행은 규칙 하나, 칸은 그 열에 견줄 값이다.
 * 규칙의 작업 사본에 넣을 때 쓴다: {@link RuleDrafts#saveTable} 가 행을 규칙으로 푼다.
 *
 * @param appliesTo 행들의 조치의 대상
 * @param targetType 행들의 조치의 대상의 유형
 * @param columns 조건의 열. 적은 차례다
 * @param rows 행. 적은 차례다
 */
public record DecisionTableDraft(String tableNo, String label, boolean uniqueRows, RuleSubject appliesTo, String targetType,
        List<DecisionTableDefinition.Column> columns, List<Row> rows) {

    public DecisionTableDraft {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
        for (Row row : rows) {
            if (row.cells().size() != columns.size()) {
                throw new IllegalArgumentException("행 " + row.ruleNo() + " 의 칸의 수 (" + row.cells().size() + ")가 열의 수 ("
                        + columns.size() + ")와 다릅니다. 열마다 칸 하나를 적으세요.");
            }
        }
    }

    /**
     * 행 하나. 규칙 하나가 된다.
     *
     * @param cells 열의 차례의 칸. 칸은 견줄 값의 목록이다 (빈 목록이면 그 열의 조건이 없다)
     */
    public record Row(String ruleNo, String label, int priority, boolean enabled, List<List<String>> cells, String actionText,
            int dueInDays) {

        public Row {
            cells = cells.stream().map(List::copyOf).toList();
        }
    }
}
