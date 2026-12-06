package com.altumlab.tabnit.pack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.apache.jena.graph.Graph;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.Triple;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.riot.RiotException;
import org.apache.jena.sparql.graph.GraphFactory;

/**
 * 결정표의 파일 (decision-tables.ttl)을 읽는다 (D6 8절 "결정표", D2 AD-568). 없어도 되는 파일이다.
 *
 * <p>표는 이미 읽은 규칙을 묶는다: 행은 규칙 번호로 규칙을 가리킨다. 여기서는 표의 모양과, 행의 규칙이 표에 맞는지를 본다.
 * 읽는 차례가 문제의 문구나 결과에 닿지 않게 이름과 자리의 차례로 읽는다.
 */
final class DecisionTableReader {

    static final String FILE = "decision-tables.ttl";

    private static final String V = PackReader.VOCAB;

    private static final String RDF_TYPE = "http://www.w3.org/1999/02/22-rdf-syntax-ns#type";

    private static final String RDFS_LABEL = "http://www.w3.org/2000/01/rdf-schema#label";

    static final int MAX_COLUMNS = 20;

    static final int MAX_ROWS = 500;

    private DecisionTableReader() {
    }

    /** @return 표의 번호 순의 결정표. 문제가 있으면 problems 에 더한다 */
    static List<DecisionTableDefinition> read(Path directory, String prefix, Map<String, AttributeDefinition> attributes,
            Map<String, RelationTypeDefinition> relationTypes, List<RuleDefinition> rules, List<PackProblem> problems) {
        Path path = directory.resolve(FILE);
        if (!Files.isRegularFile(path)) {
            return List.of();
        }
        Graph graph = GraphFactory.createDefaultGraph();
        try {
            RDFParser.source(path).lang(Lang.TURTLE).errorHandler(new PackReader.StopAtFirst()).parse(graph);
        }
        catch (RiotException e) {
            problems.add(new PackProblem(FILE, "", "Turtle 문법이 틀렸습니다: " + e.getMessage() + ". 그 줄을 고치세요."));
            return List.of();
        }
        Map<Node, List<Triple>> bySubject = new java.util.HashMap<>();
        TreeMap<String, Node> named = new TreeMap<>(PackOrder.STRINGS);
        graph.find().forEachRemaining(triple -> {
            bySubject.computeIfAbsent(triple.getSubject(), k -> new ArrayList<>()).add(triple);
            if (triple.getSubject().isURI()) {
                named.put(triple.getSubject().getURI(), triple.getSubject());
            }
        });
        Map<String, RuleDefinition> rulesByNo = new TreeMap<>(PackOrder.STRINGS);
        rules.forEach(rule -> rulesByNo.put(rule.ruleNo(), rule));
        TreeMap<String, DecisionTableDefinition> tables = new TreeMap<>(PackOrder.STRINGS);
        TreeMap<String, String> tableOfRule = new TreeMap<>(PackOrder.STRINGS);
        java.util.Set<Node> used = new java.util.HashSet<>();
        named.forEach((uri, subject) -> {
            String item = uri.startsWith(prefix) ? uri.substring(prefix.length()) : uri;
            int before = problems.size();
            Fields top = new Fields(bySubject.get(subject), item, problems, "tabnit:DecisionTable 과 그 항목 (tabnit:tableNo, rdfs:label,"
                    + " tabnit:uniqueRows, tabnit:column, tabnit:row)");
            if (!top.typed(V + "DecisionTable")) {
                problems.add(new PackProblem(FILE, item, "이것이 무엇인지 적혀 있지 않습니다. a tabnit:DecisionTable 을 적으세요."
                        + " 이 파일에는 결정표만 적습니다."));
            }
            String tableNo = top.text(V + "tableNo", "tabnit:tableNo", true);
            if (tableNo != null && !tableNo.matches("[A-Za-z0-9-]{1,50}")) {
                problems.add(new PackProblem(FILE, item, "tabnit:tableNo \"" + tableNo + "\" 에 쓸 수 없는 글자가 있거나 너무 깁니다."
                        + " 영문자, 숫자, 붙임표로 50자까지 적으세요."));
            }
            String label = top.text(RDFS_LABEL, "rdfs:label", true);
            Boolean unique = top.flag(V + "uniqueRows", "tabnit:uniqueRows");
            // 열: 자리의 차례.
            TreeMap<Integer, DecisionTableDefinition.Column> columns = new TreeMap<>();
            for (Node node : top.all(V + "column")) {
                Fields inner = inner(node, bySubject, used, item, problems,
                        "열의 항목 (tabnit:position, tabnit:subject, tabnit:linkedBy, tabnit:property, tabnit:operator)");
                if (inner == null) {
                    continue;
                }
                Integer position = inner.position();
                RuleSubject subjectOf = inner.subject();
                String linkedBy = inner.name(V + "linkedBy", "tabnit:linkedBy", prefix, false);
                String attribute = inner.name(V + "property", "tabnit:property", prefix, true);
                RuleOperator operator = inner.operator();
                inner.finish();
                if (position == null || subjectOf == null || attribute == null || operator == null) {
                    continue;
                }
                if (!attributes.containsKey(attribute)) {
                    problems.add(new PackProblem(FILE, item, "열 " + position + " 의 tabnit:property 의 속성 " + attribute
                            + " 이(가) 정의되지 않았습니다. 그 속성을 정의하거나 이름을 고치세요."));
                }
                if ((subjectOf == RuleSubject.LINKED_TARGET) != (linkedBy != null)) {
                    problems.add(new PackProblem(FILE, item, "열 " + position + ": tabnit:linkedBy 는 이어진 대상 (tabnit:LinkedTarget)을"
                            + " 보는 열에만, 반드시 적습니다."));
                }
                else if (linkedBy != null && !relationTypes.containsKey(linkedBy)) {
                    problems.add(new PackProblem(FILE, item, "열 " + position + " 의 tabnit:linkedBy 의 관계 유형 " + linkedBy
                            + " 이(가) 정의되지 않았습니다. 그 관계 유형을 정의하거나 이름을 고치세요."));
                }
                if (operator == RuleOperator.HAS_VALUE || operator == RuleOperator.HAS_NO_VALUE) {
                    problems.add(new PackProblem(FILE, item, "열 " + position + ": 값이 있는지를 보는 비교는 열에 쓰지 않습니다 (행이 적을"
                            + " 값이 없습니다). 값을 견주는 비교를 쓰세요."));
                }
                DecisionTableDefinition.Column column = new DecisionTableDefinition.Column(subjectOf, linkedBy, attribute, operator);
                if (columns.putIfAbsent(position, column) != null) {
                    problems.add(new PackProblem(FILE, item, "열의 자리 " + position + " 이(가) 두 번 나옵니다. 자리는 겹치지 않게 적으세요."));
                }
            }
            // 같은 열은 자리의 차례로 본다: 읽는 차례 (이름 없는 항목의 차례는 읽을 때마다 다르다)가 문구에 닿지 않는다.
            List<DecisionTableDefinition.Column> inOrder = new ArrayList<>();
            columns.forEach((position, column) -> {
                if (inOrder.contains(column)) {
                    problems.add(new PackProblem(FILE, item, "열 " + position + " 이(가) 열 " + (inOrder.indexOf(column) + 1)
                            + " 와(과) 같습니다 (대상, 속성, 비교가 같다). 같은 열은 하나만 적으세요."));
                }
                inOrder.add(column);
            });
            // 행: 자리의 차례.
            TreeMap<Integer, String> rows = new TreeMap<>();
            for (Node node : top.all(V + "row")) {
                Fields inner = inner(node, bySubject, used, item, problems, "행의 항목 (tabnit:position, tabnit:ruleNo)");
                if (inner == null) {
                    continue;
                }
                Integer position = inner.position();
                String ruleNo = inner.text(V + "ruleNo", "tabnit:ruleNo", true);
                inner.finish();
                if (position == null || ruleNo == null) {
                    continue;
                }
                if (rows.putIfAbsent(position, ruleNo) != null) {
                    problems.add(new PackProblem(FILE, item, "행의 자리 " + position + " 이(가) 두 번 나옵니다. 자리는 겹치지 않게 적으세요."));
                }
            }
            top.finish();
            contiguous(columns.keySet(), "열", MAX_COLUMNS, item, problems);
            contiguous(rows.keySet(), "행", MAX_ROWS, item, problems);
            if (problems.size() > before || tableNo == null || label == null) {
                return;
            }
            if (tables.containsKey(tableNo)) {
                problems.add(new PackProblem(FILE, item, "표의 번호 \"" + tableNo + "\" 이(가) 두 표에 적혀 있습니다. 번호를 다르게 적으세요."));
                return;
            }
            DecisionTableDefinition table = new DecisionTableDefinition(tableNo, label, unique != null && unique,
                    List.copyOf(columns.values()), List.copyOf(rows.values()));
            check(table, item, rulesByNo, tableOfRule, problems);
            tables.put(tableNo, table);
        });
        // 어느 표에도 들지 않은 이름 없는 것.
        bySubject.forEach((subject, triples) -> {
            if (subject.isBlank() && !used.contains(subject)) {
                problems.add(new PackProblem(FILE, PackReader.UNNAMED, "어느 표에도 들지 않은 이름 없는 항목이 있습니다. 결정표에는"
                        + " 이름(주소)을 붙여 적습니다: <" + prefix + "이름> a tabnit:DecisionTable 의 꼴로 적으세요."));
            }
        });
        return List.copyOf(tables.values());
    }

    /** 행의 규칙이 있는가, 한 표에만 드는가, 조치의 대상이 같은가, 조건이 표의 열에 드는가, 조건이 같은 행이 없는가. */
    static void check(DecisionTableDefinition table, String item, Map<String, RuleDefinition> rulesByNo,
            Map<String, String> tableOfRule, List<PackProblem> problems) {
        RuleDefinition first = null;
        // 조건이 같은 행: 열의 차례로 칸의 값을 뽑아 견준다 (규칙 파일에 조건을 적은 차례에 달리지 않는다). 꺼 둔 행도 센다.
        Map<List<List<String>>, String> seen = new java.util.LinkedHashMap<>();
        for (String ruleNo : table.rowRuleNos()) {
            RuleDefinition rule = rulesByNo.get(ruleNo);
            if (rule == null) {
                problems.add(new PackProblem(FILE, item, "행의 규칙 " + ruleNo + " 이(가) 규칙에 없습니다. 그 번호의 규칙을 적거나 행을"
                        + " 빼세요."));
                continue;
            }
            String other = tableOfRule.putIfAbsent(ruleNo, table.tableNo());
            if (other != null) {
                problems.add(new PackProblem(FILE, item, "규칙 " + ruleNo + " 이(가) " + (other.equals(table.tableNo()) ? "이 표의 두 행"
                        : "표 " + other + " 와(과) 이 표") + "에 들어 있습니다. 규칙 하나는 행 하나입니다."));
                continue;
            }
            if (first == null) {
                first = rule;
            }
            else if (first.appliesTo() != rule.appliesTo() || !first.targetType().equals(rule.targetType())) {
                problems.add(new PackProblem(FILE, item, "행의 규칙 " + ruleNo + " 의 조치의 대상 (" + rule.targetType() + ")이 첫 행의"
                        + " 규칙 " + first.ruleNo() + " 의 것 (" + first.targetType() + ")과 다릅니다. 한 표의 행은 조치의 대상이 같습니다."));
            }
            for (RuleCondition condition : rule.conditions()) {
                long held = table.columns().stream().filter(column -> column.holds(condition)).count();
                if (held == 0) {
                    problems.add(new PackProblem(FILE, item, "행의 규칙 " + ruleNo + " 에 이 표의 열에 없는 조건이 있습니다 ("
                            + (condition.attributeName() == null ? "유형 " + condition.typeIs() : "속성 " + condition.attributeName())
                            + "). 그 조건의 열을 표에 더하거나 조건을 빼세요."));
                }
            }
            for (DecisionTableDefinition.Column column : table.columns()) {
                if (rule.conditions().stream().filter(column::holds).count() > 1) {
                    problems.add(new PackProblem(FILE, item, "행의 규칙 " + ruleNo + " 에 같은 열 (속성 " + column.attributeName()
                            + ")의 조건이 둘 이상 있습니다. 열마다 조건은 하나입니다."));
                }
            }
            if (table.uniqueRows()) {
                List<List<String>> cells = table.columns().stream()
                    .map(column -> rule.conditions().stream().filter(column::holds).findFirst().map(RuleCondition::values)
                        .orElse(List.of()))
                    .toList();
                String same = seen.putIfAbsent(cells, ruleNo);
                if (same != null) {
                    problems.add(new PackProblem(FILE, item, "행의 규칙 " + ruleNo + " 의 조건이 규칙 " + same + " 의 것과 같습니다."
                            + " 이 표는 조건이 같은 행을 두지 않습니다 (tabnit:uniqueRows). 한 행을 빼거나 조건을 다르게 적으세요."));
                }
            }
        }
    }

    private static void contiguous(java.util.Set<Integer> positions, String shown, int max, String item, List<PackProblem> problems) {
        if (positions.isEmpty()) {
            problems.add(new PackProblem(FILE, item, shown + "이 하나도 없습니다. " + shown + "을 하나 이상 적으세요."));
            return;
        }
        if (positions.size() > max) {
            problems.add(new PackProblem(FILE, item, shown + "이 너무 많습니다 (" + positions.size() + "개). " + max + "개까지 적습니다."));
        }
        int expected = 1;
        for (int position : positions) {
            if (position != expected) {
                problems.add(new PackProblem(FILE, item, shown + "의 자리는 1 부터 빠짐없이 적습니다. " + expected + " 이(가) 없습니다."));
                return;
            }
            expected++;
        }
    }

    private static Fields inner(Node node, Map<Node, List<Triple>> bySubject, java.util.Set<Node> used, String item,
            List<PackProblem> problems, String allowed) {
        if (!node.isBlank() || !bySubject.containsKey(node)) {
            problems.add(new PackProblem(FILE, item, "열과 행은 대괄호 [ … ] 안에 항목을 적습니다. 받은 것: " + PackReader.show(node)));
            return null;
        }
        used.add(node);
        return new Fields(bySubject.get(node), item, problems, allowed);
    }

    /** 한 주어의 문장들. 읽은 것을 덜어 가고, 남은 것은 모르는 문장으로 알린다. */
    private static final class Fields {

        private final List<Triple> left;

        private final String item;

        private final List<PackProblem> problems;

        private final String allowed;

        Fields(List<Triple> triples, String item, List<PackProblem> problems, String allowed) {
            this.left = new ArrayList<>(triples);
            // 읽는 차례를 정해 둔다.
            this.left.sort(java.util.Comparator.comparing((Triple t) -> t.getPredicate().toString(), PackOrder.STRINGS)
                .thenComparing(t -> t.getObject().toString(), PackOrder.STRINGS));
            this.item = item;
            this.problems = problems;
            this.allowed = allowed;
        }

        List<Node> all(String predicate) {
            List<Node> found = new ArrayList<>();
            left.removeIf(triple -> {
                if (triple.getPredicate().isURI() && triple.getPredicate().getURI().equals(predicate)) {
                    found.add(triple.getObject());
                    return true;
                }
                return false;
            });
            return found;
        }

        boolean typed(String type) {
            return all(RDF_TYPE).stream().anyMatch(node -> node.isURI() && node.getURI().equals(type));
        }

        private Node one(String predicate, String shown, boolean required) {
            List<Node> nodes = all(predicate);
            if (nodes.isEmpty()) {
                if (required) {
                    problems.add(new PackProblem(FILE, item, shown + " 이(가) 없습니다. 적으세요."));
                }
                return null;
            }
            if (nodes.size() > 1) {
                problems.add(new PackProblem(FILE, item, shown + " 는 하나만 적습니다 (지금 " + nodes.size() + "개). 하나를 남기세요."));
                return null;
            }
            return nodes.get(0);
        }

        String text(String predicate, String shown, boolean required) {
            Node node = one(predicate, shown, required);
            if (node == null) {
                return null;
            }
            if (!node.isLiteral() || !(PackReader.XSD + "string").equals(node.getLiteralDatatypeURI())
                    || node.getLiteralLexicalForm().isBlank() || node.getLiteralLexicalForm().indexOf('\u0000') >= 0
                    || node.getLiteralLexicalForm().codePointCount(0, node.getLiteralLexicalForm().length()) > 200) {
                problems.add(new PackProblem(FILE, item, shown + " 의 값 " + PackReader.show(node)
                        + " 은(는) 비어 있지 않은 200자 이하의 글자여야 합니다. " + shown + " \"값\" 의 꼴로 적으세요."));
                return null;
            }
            return node.getLiteralLexicalForm();
        }

        Boolean flag(String predicate, String shown) {
            Node node = one(predicate, shown, false);
            if (node == null) {
                return null;
            }
            if (!node.isLiteral() || !(PackReader.XSD + "boolean").equals(node.getLiteralDatatypeURI())
                    || !(node.getLiteralLexicalForm().equals("true") || node.getLiteralLexicalForm().equals("false"))) {
                problems.add(new PackProblem(FILE, item, shown + " 의 값 " + PackReader.show(node) + " 은(는) true 나 false 여야 합니다."));
                return null;
            }
            return node.getLiteralLexicalForm().equals("true");
        }

        Integer position() {
            Node node = one(V + "position", "tabnit:position", true);
            if (node == null) {
                return null;
            }
            if (!node.isLiteral() || !(PackReader.XSD + "integer").equals(node.getLiteralDatatypeURI())
                    || !node.getLiteralLexicalForm().matches("[1-9][0-9]{0,3}")) {
                problems.add(new PackProblem(FILE, item, "tabnit:position 의 값 " + PackReader.show(node)
                        + " 은(는) 1 이상의 정수여야 합니다."));
                return null;
            }
            return Integer.valueOf(node.getLiteralLexicalForm());
        }

        RuleSubject subject() {
            Node node = one(V + "subject", "tabnit:subject", true);
            if (node == null) {
                return null;
            }
            String uri = node.isURI() ? node.getURI() : "";
            RuleSubject subject = uri.equals(V + "ChangeTarget") ? RuleSubject.CHANGE_TARGET
                    : uri.equals(V + "ImpactTarget") ? RuleSubject.IMPACT_TARGET
                            : uri.equals(V + "LinkedTarget") ? RuleSubject.LINKED_TARGET : null;
            if (subject == null) {
                problems.add(new PackProblem(FILE, item, "tabnit:subject 의 값 " + PackReader.show(node) + " 을(를) 모릅니다."
                        + " tabnit:ChangeTarget, tabnit:ImpactTarget, tabnit:LinkedTarget 가운데 하나를 적으세요."));
            }
            return subject;
        }

        RuleOperator operator() {
            Node node = one(V + "operator", "tabnit:operator", true);
            if (node == null) {
                return null;
            }
            String uri = node.isURI() ? node.getURI() : "";
            for (RuleOperator operator : RuleOperator.values()) {
                if (uri.equals(V + RuleWriter.operator(operator))) {
                    return operator;
                }
            }
            problems.add(new PackProblem(FILE, item, "tabnit:operator 의 값 " + PackReader.show(node) + " 을(를) 모릅니다. D8 3절의"
                    + " 비교 가운데 하나를 적으세요."));
            return null;
        }

        String name(String predicate, String shown, String prefix, boolean required) {
            Node node = one(predicate, shown, required);
            if (node == null) {
                return null;
            }
            if (!node.isURI() || !node.getURI().startsWith(prefix) || node.getURI().length() == prefix.length()) {
                problems.add(new PackProblem(FILE, item, shown + " 의 값 " + PackReader.show(node) + " 이(가) 이 Pack 의 정의가 아닙니다. <"
                        + prefix + "이름> 의 꼴로 적으세요."));
                return null;
            }
            return node.getURI().substring(prefix.length());
        }

        void finish() {
            for (Triple triple : left) {
                problems.add(new PackProblem(FILE, item, "D6 에 없는 문장입니다: " + PackReader.show(triple.getPredicate())
                        + ". 여기에는 " + allowed + "만 적습니다. 빼세요."));
            }
        }
    }
}
