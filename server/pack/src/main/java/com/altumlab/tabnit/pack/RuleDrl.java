package com.altumlab.tabnit.pack;

import java.util.ArrayList;
import java.util.List;

/**
 * 규칙을 Drools 의 규칙 글 (DRL)의 모양으로 쓴다 (카드 B-39, D2 AD-567 의 (1)).
 *
 * <p><b>내보내기와 검토에만 쓴다.</b> 제품은 DRL 을 읽거나 실행하지 않는다: 규칙의 실행은 D8 이 정한 것 그대로다.
 * 이 글은 Drools 에 익숙한 사람이 규칙을 읽거나, 다른 도구로 옮길 때의 바탕으로 쓴다. Change, ChangeTarget,
 * ImpactTarget, LinkedTarget, createAction 은 이 글에서만 쓰는 이름이고 그런 자바 클래스가 제품에 있는 것이 아니다.
 * 같은 규칙이면 같은 글이다.
 */
public final class RuleDrl {

    private RuleDrl() {
    }

    /** @param rules 쓸 규칙. 받은 차례대로 쓴다 */
    public static String write(String packId, List<RuleDefinition> rules) {
        StringBuilder out = new StringBuilder();
        out.append("// Tabnit Base 가 내보낸 규칙의 글 (DRL 의 모양). Pack: ").append(packId).append('\n');
        out.append("// 제품은 이 글을 읽거나 실행하지 않는다: 검토하거나 다른 도구로 옮길 때의 바탕이다.\n");
        out.append("// 평가의 차례는 우선순위 (수가 작을수록 먼저), 그다음 규칙 번호다. salience 는 그 차례를 옮긴 것이다.\n");
        out.append("package tabnit.rules;\n");
        for (RuleDefinition rule : rules) {
            out.append('\n');
            out.append("rule ").append(text(rule.ruleNo() + " " + rule.label())).append('\n');
            out.append("    salience ").append(-rule.priority()).append('\n');
            if (!rule.enabled()) {
                out.append("    enabled false\n");
            }
            out.append("when\n");
            List<String> change = new ArrayList<>();
            if (rule.changeKinds().size() < RuleChangeKind.values().length) {
                change.add("kind in (" + join(rule.changeKinds().stream().map(Enum::name).toList()) + ")");
            }
            if (!rule.inputSources().isEmpty()) {
                change.add("inputSource in (" + join(rule.inputSources()) + ")");
            }
            List<String> changed = new ArrayList<>(rule.changedAttributes());
            changed.addAll(rule.changedRelationTypes());
            if (!changed.isEmpty()) {
                change.add("changedItems containsAny (" + join(changed) + ")");
            }
            if (rule.limitsRepeats()) {
                change.add("repeatedOnTarget(withinDays " + rule.repeatWithinDays() + ") >= " + rule.repeatAtLeast());
            }
            out.append("    $change : Change( ").append(String.join(", ", change)).append(change.isEmpty() ? ")\n" : " )\n");
            out.append("    $target : ").append(subject(rule.appliesTo())).append("( type == ").append(text(rule.targetType()))
                .append(" )\n");
            for (RuleCondition condition : rule.conditions()) {
                out.append("    ").append(subject(condition.subject())).append("( ");
                List<String> parts = new ArrayList<>();
                if (condition.linkedBy() != null) {
                    parts.add("linkedBy == " + text(condition.linkedBy()));
                }
                if (condition.attributeName() == null) {
                    parts.add("type == " + text(condition.typeIs()));
                }
                else {
                    String left = "attribute[" + text(condition.attributeName()) + "]";
                    parts.add(switch (condition.operator()) {
                        case HAS_VALUE -> left + " != null";
                        case HAS_NO_VALUE -> left + " == null";
                        case IN -> left + " in (" + join(condition.values()) + ")";
                        default -> left + " " + symbol(condition.operator()) + " " + right(condition);
                    });
                }
                out.append(String.join(", ", parts)).append(" )\n");
            }
            out.append("then\n");
            out.append("    createAction( $target, ").append(text(rule.actionText())).append(", dueInDays(").append(rule.dueInDays());
            if (rule.dueFromSubject() != null) {
                out.append(", from ").append(subject(rule.dueFromSubject())).append(".attribute[").append(text(rule.dueFromAttribute()))
                    .append("]");
            }
            out.append(")");
            if (rule.assigneeRole() != null) {
                out.append(", assigneeRole(").append(text(rule.assigneeRole()));
                if (rule.assigneeScopeAttribute() != null) {
                    out.append(", scope $target.attribute[").append(text(rule.assigneeScopeAttribute())).append("]");
                }
                out.append(")");
            }
            out.append(" );\n");
            out.append("end\n");
        }
        return out.toString();
    }

    private static String right(RuleCondition condition) {
        if (condition.compareTo() == RuleCompareTo.EFFECTIVE_DATE) {
            return "$change.effectiveDate";
        }
        if (condition.compareTo() == RuleCompareTo.ATTRIBUTE) {
            return subject(condition.compareSubject()) + ".attribute[" + text(condition.compareAttributeName()) + "]";
        }
        return condition.values().isEmpty() ? "null" : text(condition.values().get(0));
    }

    private static String symbol(RuleOperator operator) {
        return switch (operator) {
            case EQUALS -> "==";
            case NOT_EQUALS -> "!=";
            case GREATER_THAN -> ">";
            case GREATER_THAN_OR_EQUAL -> ">=";
            case LESS_THAN -> "<";
            case LESS_THAN_OR_EQUAL -> "<=";
            default -> throw new IllegalStateException("기호로 적지 않는 비교입니다: " + operator);
        };
    }

    private static String subject(RuleSubject subject) {
        return switch (subject) {
            case CHANGE_TARGET -> "ChangeTarget";
            case IMPACT_TARGET -> "ImpactTarget";
            case LINKED_TARGET -> "LinkedTarget";
        };
    }

    private static String join(List<String> values) {
        return String.join(", ", values.stream().map(RuleDrl::text).toList());
    }

    private static String text(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\"";
    }
}
