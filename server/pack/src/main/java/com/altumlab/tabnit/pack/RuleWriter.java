package com.altumlab.tabnit.pack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 규칙을 규칙 파일 (D8 2절의 형식)의 글로 쓴다 (카드 B-38, D2 AD-566).
 *
 * <p>화면에서 고친 규칙을 배포할 때 쓴다: 쓴 글을 보관한 정의 파일의 규칙 파일 자리에 넣고 Pack 을 읽는 길
 * ({@link PackReader})로 다시 읽는다. 그래서 화면에서 고친 규칙도 파일로 적은 규칙과 같은 검증을 거친다.
 * 같은 규칙이면 같은 글이다 (규칙은 받은 차례대로, 조건과 값은 정의에 담긴 차례대로 쓴다).
 */
final class RuleWriter {

    /** 쓴 규칙을 담는 파일의 이름. 규칙의 폴더 (rules/)에 이 파일 하나만 둔다. */
    static final String FILE_NAME = "rules.ttl";

    private static final String V = "tabnit:";

    private RuleWriter() {
    }

    /** 그 정의의 규칙을 쓴다. */
    static String write(PackDefinition pack) {
        return write(pack.packId(), pack.rules(), pack);
    }

    /**
     * @param rules 쓸 규칙. 받은 차례대로 쓴다
     * @param pack 조건의 값의 형식을 찾을 정의 (속성의 형식). 규칙이 가리키는 속성이 정의에 없으면 글자로 쓴다: 읽을 때 걸린다
     */
    static String write(String packId, List<RuleDefinition> rules, PackDefinition pack) {
        String prefix = "urn:tabnit:pack:" + packId + ":";
        Map<String, ValueFormat> formats = new TreeMap<>(PackOrder.STRINGS);
        pack.attributes().forEach(attribute -> formats.put(attribute.name(), attribute.valueFormat()));
        StringBuilder out = new StringBuilder();
        out.append("# 규칙. 형식은 D8 2절이다. 제품의 규칙 워크벤치가 쓴 파일이다.\n");
        out.append("@prefix rdfs:   <http://www.w3.org/2000/01/rdf-schema#> .\n");
        out.append("@prefix xsd:    <http://www.w3.org/2001/XMLSchema#> .\n");
        out.append("@prefix tabnit: <urn:tabnit:vocab:> .\n");
        for (RuleDefinition rule : rules) {
            out.append('\n');
            List<String> lines = new ArrayList<>();
            lines.add(V + "ruleNo " + text(rule.ruleNo()));
            lines.add("rdfs:label " + text(rule.label()));
            lines.add(V + "priority " + rule.priority());
            if (!rule.enabled()) {
                lines.add(V + "enabled false");
            }
            if (rule.changeKinds().size() < RuleChangeKind.values().length) {
                lines.add(V + "whenChangeKind " + join(rule.changeKinds().stream().map(RuleWriter::changeKind).toList()));
            }
            if (!rule.inputSources().isEmpty()) {
                lines.add(V + "whenInputSource " + join(rule.inputSources().stream().map(RuleWriter::text).toList()));
            }
            List<String> changed = new ArrayList<>();
            rule.changedAttributes().forEach(name -> changed.add(iri(prefix, name)));
            rule.changedRelationTypes().forEach(name -> changed.add(iri(prefix, name)));
            if (!changed.isEmpty()) {
                lines.add(V + "whenChanged " + join(changed));
            }
            if (rule.limitsRepeats()) {
                lines.add(V + "repeatWithinDays " + rule.repeatWithinDays());
                lines.add(V + "repeatAtLeast " + rule.repeatAtLeast());
            }
            lines.add(V + "appliesTo " + subject(rule.appliesTo()));
            lines.add(V + "targetType " + iri(prefix, rule.targetType()));
            for (RuleCondition condition : rule.conditions()) {
                lines.add(V + "condition " + condition(prefix, condition, formats));
            }
            lines.add(V + "actionText " + text(rule.actionText()));
            lines.add(V + "dueInDays " + rule.dueInDays());
            if (rule.dueFromSubject() != null) {
                lines.add(V + "dueFromSubject " + subject(rule.dueFromSubject()));
                lines.add(V + "dueFromProperty " + iri(prefix, rule.dueFromAttribute()));
            }
            if (rule.assigneeRole() != null) {
                lines.add(V + "assigneeRole " + text(rule.assigneeRole()));
            }
            if (rule.assigneeScopeAttribute() != null) {
                lines.add(V + "assigneeScopeProperty " + iri(prefix, rule.assigneeScopeAttribute()));
            }
            out.append(iri(prefix, "rule-" + rule.ruleNo())).append(" a ").append(V).append("Rule ;\n    ");
            out.append(String.join(" ;\n    ", lines)).append(" .\n");
        }
        return out.toString();
    }

    private static String condition(String prefix, RuleCondition condition, Map<String, ValueFormat> formats) {
        List<String> parts = new ArrayList<>();
        parts.add(V + "subject " + subject(condition.subject()));
        if (condition.linkedBy() != null) {
            parts.add(V + "linkedBy " + iri(prefix, condition.linkedBy()));
        }
        if (condition.typeIs() != null) {
            parts.add(V + "typeIs " + iri(prefix, condition.typeIs()));
        }
        if (condition.attributeName() != null) {
            parts.add(V + "property " + iri(prefix, condition.attributeName()));
            parts.add(V + "operator " + V + operator(condition.operator()));
            RuleCompareTo compareTo = condition.compareTo() == null ? RuleCompareTo.VALUE : condition.compareTo();
            if (compareTo == RuleCompareTo.EFFECTIVE_DATE) {
                parts.add(V + "compareTo " + V + "EffectiveDate");
            }
            else if (compareTo == RuleCompareTo.ATTRIBUTE) {
                parts.add(V + "compareToSubject " + subject(condition.compareSubject()));
                parts.add(V + "compareToProperty " + iri(prefix, condition.compareAttributeName()));
            }
            else if (!condition.values().isEmpty()) {
                ValueFormat format = formats.getOrDefault(condition.attributeName(), ValueFormat.STRING);
                parts.add(V + "value " + join(condition.values().stream().map(value -> literal(value, format)).toList()));
            }
        }
        return "[\n        " + String.join(" ;\n        ", parts) + "\n    ]";
    }

    private static String literal(String value, ValueFormat format) {
        return switch (format) {
            case STRING -> text(value);
            case INTEGER -> text(value) + "^^xsd:integer";
            case DECIMAL -> text(value) + "^^xsd:decimal";
            case DATE -> text(value) + "^^xsd:date";
            case BOOLEAN -> text(value) + "^^xsd:boolean";
        };
    }

    static String subject(RuleSubject subject) {
        return V + switch (subject) {
            case CHANGE_TARGET -> "ChangeTarget";
            case IMPACT_TARGET -> "ImpactTarget";
            case LINKED_TARGET -> "LinkedTarget";
        };
    }

    private static String changeKind(RuleChangeKind kind) {
        return V + switch (kind) {
            case ADDED -> "Added";
            case CHANGED -> "Changed";
            case REMOVED -> "Removed";
        };
    }

    static String operator(RuleOperator operator) {
        return switch (operator) {
            case EQUALS -> "Equals";
            case NOT_EQUALS -> "NotEquals";
            case GREATER_THAN -> "GreaterThan";
            case GREATER_THAN_OR_EQUAL -> "GreaterThanOrEqual";
            case LESS_THAN -> "LessThan";
            case LESS_THAN_OR_EQUAL -> "LessThanOrEqual";
            case IN -> "In";
            case HAS_VALUE -> "HasValue";
            case HAS_NO_VALUE -> "HasNoValue";
        };
    }

    private static String join(List<String> items) {
        return String.join(" , ", items);
    }

    /** 따옴표로 감싼 글자. 따옴표, 역슬래시, 줄바꿈 따위를 Turtle 의 표기로 바꾼다. */
    static String text(String value) {
        StringBuilder out = new StringBuilder("\"");
        value.codePoints().forEach(c -> {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04X", c));
                    }
                    else {
                        out.appendCodePoint(c);
                    }
                }
            }
        });
        return out.append('"').toString();
    }

    /** 이 Pack 의 이름 하나의 주소. 주소에 그대로 쓸 수 없는 글자는 \\u 표기로 바꾼다. */
    static String iri(String prefix, String name) {
        StringBuilder out = new StringBuilder("<");
        (prefix + name).codePoints().forEach(c -> {
            if (c <= 0x20 || "<>\"{}|^`\\".indexOf(c) >= 0) {
                out.append(String.format("\\u%04X", c));
            }
            else {
                out.appendCodePoint(c);
            }
        });
        return out.append('>').toString();
    }
}
