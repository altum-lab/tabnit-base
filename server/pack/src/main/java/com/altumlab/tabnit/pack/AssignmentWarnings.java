package com.altumlab.tabnit.pack;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 담당자 배정에서 찾는 경고 (D6 "assignments.ttl", D2 AD-450).
 *
 * <p>표와 규칙이 맞지 않아도 틀린 Pack 은 아니다: 그 조치가 "그 밖"의 줄이나 미배정이 될 뿐이다. 다만 오타 하나로 그렇게
 * 되면 아무 말 없이 지나간다. 그런 곳을 경고로 알린다: 규칙이 적은 역할이 표에 없다, 표의 역할을 쓰는 규칙이 없다,
 * 역할이나 범위 값의 앞뒤에 빈칸이 있다 (저장된 값은 앞뒤 빈칸이 없어 어떤 값과도 같지 않다).
 */
final class AssignmentWarnings {

    private AssignmentWarnings() {
    }

    /** 경고를 찾는다. 규칙의 것이 규칙 번호 순으로 먼저, 표의 것이 줄의 이름 순으로 그 다음이다. */
    static List<PackWarning> find(List<RuleDefinition> rules, AssignmentReader.Read table) {
        TreeSet<String> tableRoles = new TreeSet<>(PackOrder.STRINGS);
        table.rows().forEach(row -> tableRoles.add(row.role()));
        TreeSet<String> ruleRoles = new TreeSet<>(PackOrder.STRINGS);
        List<PackWarning> warnings = new ArrayList<>();
        // 넘겨받는 규칙은 규칙 번호 순이다.
        for (RuleDefinition rule : rules) {
            String role = rule.assigneeRole();
            if (role == null) {
                continue;
            }
            ruleRoles.add(role);
            if (padded(role)) {
                warnings.add(new PackWarning("rules", rule.ruleNo(), "tabnit:assigneeRole \"" + role + "\" 의 앞이나 뒤에 빈칸이"
                        + " 있습니다. 역할은 글자 그대로 견주므로 빈칸이 없는 이름과 다른 역할입니다. 빈칸을 뗀 이름과 같은 줄이"
                        + " 표에 있어도 걸리지 않아 조치가 미배정이 될 수 있습니다. 빈칸을 떼세요."));
            }
            if (!tableRoles.contains(role)) {
                warnings.add(new PackWarning("rules", rule.ruleNo(), "tabnit:assigneeRole \"" + role + "\" 의 줄이 배정 표("
                        + AssignmentReader.FILE + ")에 없습니다. 이 규칙의 조치는 모두 미배정이 됩니다. 표에 그 역할의 줄을 더하거나"
                        + " 역할의 이름을 고치세요."));
            }
        }
        // 표의 것은 줄의 이름 순으로 낸다.
        TreeMap<String, List<String>> byItem = new TreeMap<>(PackOrder.STRINGS);
        for (int i = 0; i < table.rows().size(); i++) {
            AssignmentDefinition row = table.rows().get(i);
            List<String> messages = new ArrayList<>();
            if (padded(row.role())) {
                messages.add("tabnit:role \"" + row.role() + "\" 의 앞이나 뒤에 빈칸이 있습니다. 역할은 글자 그대로 견주므로 빈칸이 없는"
                        + " 이름과 다른 역할입니다. 빈칸을 떼세요.");
            }
            if (row.scopeValue() != null && padded(row.scopeValue())) {
                messages.add("tabnit:scopeValue \"" + row.scopeValue() + "\" 의 앞이나 뒤에 빈칸이 있습니다. 저장된 속성 값은 앞뒤"
                        + " 빈칸이 없어 이 줄은 어떤 값과도 같지 않습니다. 빈칸을 떼세요.");
            }
            if (!ruleRoles.contains(row.role())) {
                messages.add("역할 \"" + row.role() + "\" 을(를) 쓰는 규칙이 없습니다 (tabnit:assigneeRole 로 이 역할을 적은 규칙이"
                        + " 없습니다). 이 줄은 쓰이지 않습니다. 규칙에 역할을 적거나 역할의 이름을 고치세요.");
            }
            if (!messages.isEmpty()) {
                byItem.put(table.items().get(i), messages);
            }
        }
        byItem.forEach((item, messages) -> messages
            .forEach(message -> warnings.add(new PackWarning(AssignmentReader.FILE, item, message))));
        return warnings;
    }

    /** 앞이나 뒤에 빈칸(끊지 않는 빈칸 포함)이 있는가. */
    private static boolean padded(String text) {
        int first = text.codePointAt(0);
        int last = text.codePointBefore(text.length());
        return Character.isWhitespace(first) || Character.isSpaceChar(first) || Character.isWhitespace(last)
                || Character.isSpaceChar(last);
    }
}
