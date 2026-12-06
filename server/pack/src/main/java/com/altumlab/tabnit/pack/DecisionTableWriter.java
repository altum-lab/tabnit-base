package com.altumlab.tabnit.pack;

import java.util.ArrayList;
import java.util.List;

/**
 * 결정표를 결정표의 파일 (D6 8절 "decision-tables.ttl")의 글로 쓴다 (카드 B-40, D2 AD-568). 규칙의 작업 사본이 쓴다:
 * 쓴 글을 Pack 을 읽는 길로 다시 읽으므로 화면에서 고친 표도 파일의 표와 같은 검증을 거친다. 같은 표면 같은 글이다.
 */
final class DecisionTableWriter {

    private DecisionTableWriter() {
    }

    /** @return 결정표의 파일의 글. 표가 없으면 빈 글자 (파일을 두지 않는다) */
    static String write(String packId, List<DecisionTableDefinition> tables) {
        if (tables.isEmpty()) {
            return "";
        }
        String prefix = "urn:tabnit:pack:" + packId + ":";
        StringBuilder out = new StringBuilder();
        out.append("# 결정표. 형식은 D6 8절이다. 제품의 규칙 워크벤치가 쓴 파일이다.\n");
        out.append("@prefix rdfs:   <http://www.w3.org/2000/01/rdf-schema#> .\n");
        out.append("@prefix tabnit: <urn:tabnit:vocab:> .\n");
        for (DecisionTableDefinition table : tables) {
            List<String> lines = new ArrayList<>();
            lines.add("tabnit:tableNo " + RuleWriter.text(table.tableNo()));
            lines.add("rdfs:label " + RuleWriter.text(table.label()));
            if (table.uniqueRows()) {
                lines.add("tabnit:uniqueRows true");
            }
            for (int i = 0; i < table.columns().size(); i++) {
                DecisionTableDefinition.Column column = table.columns().get(i);
                lines.add("tabnit:column [ tabnit:position " + (i + 1) + " ; tabnit:subject " + RuleWriter.subject(column.subject())
                        + (column.linkedBy() == null ? "" : " ; tabnit:linkedBy " + RuleWriter.iri(prefix, column.linkedBy()))
                        + " ; tabnit:property " + RuleWriter.iri(prefix, column.attributeName()) + " ; tabnit:operator tabnit:"
                        + RuleWriter.operator(column.operator()) + " ]");
            }
            for (int i = 0; i < table.rowRuleNos().size(); i++) {
                lines.add("tabnit:row [ tabnit:position " + (i + 1) + " ; tabnit:ruleNo " + RuleWriter.text(table.rowRuleNos().get(i))
                        + " ]");
            }
            out.append('\n').append(RuleWriter.iri(prefix, "table-" + table.tableNo())).append(" a tabnit:DecisionTable ;\n    ");
            out.append(String.join(" ;\n    ", lines)).append(" .\n");
        }
        return out.toString();
    }
}
