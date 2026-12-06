package com.altumlab.tabnit.pack;

import java.util.List;

/**
 * 결정표 (D6 8절 "결정표", D2 AD-568, 카드 B-40).
 *
 * <p>표는 규칙을 묶어 보이고 고치는 틀이다. 행은 규칙 하나를 가리키고, 그 규칙의 조건은 표의 열에 든다 (열마다 많아야 하나).
 * 평가는 규칙이 한다: 맞는 행마다 조치가 생긴다 (D8 은 그대로다).
 *
 * @param tableNo 표의 번호. Pack 안에서 겹치지 않는다
 * @param label 화면에 보일 이름
 * @param uniqueRows 조건이 같은 행을 둘 수 없는 표인가
 * @param columns 조건의 열. 적은 차례다
 * @param rowRuleNos 행의 규칙 번호. 행의 차례다
 */
public record DecisionTableDefinition(String tableNo, String label, boolean uniqueRows, List<Column> columns,
        List<String> rowRuleNos) {

    public DecisionTableDefinition {
        columns = List.copyOf(columns);
        rowRuleNos = List.copyOf(rowRuleNos);
    }

    /**
     * 조건의 열: 어느 대상의 어느 속성을 어떻게 견주는가. 행은 이 열에 견줄 값을 적거나 비워 둔다.
     *
     * @param linkedBy 이어진 대상을 보는 열이면 그 관계 유형. 아니면 null
     */
    public record Column(RuleSubject subject, String linkedBy, String attributeName, RuleOperator operator) {

        /** 그 조건이 이 열의 것인가. */
        public boolean holds(RuleCondition condition) {
            return condition.attributeName() != null && condition.compareTo() == RuleCompareTo.VALUE
                    && condition.subject() == subject && java.util.Objects.equals(condition.linkedBy(), linkedBy)
                    && condition.attributeName().equals(attributeName) && condition.operator() == operator;
        }
    }
}
