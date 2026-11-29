package com.altumlab.tabnit.pack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.apache.jena.graph.Graph;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.Triple;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.riot.RiotException;
import org.apache.jena.sparql.graph.GraphFactory;

/**
 * 담당자 배정 표(assignments.ttl)를 읽고 검증한다 (D6 "assignments.ttl", D2 AD-450).
 *
 * <p>파일은 없어도 된다: 없으면 표가 비어 있다. 한 줄은 이름을 붙인 {@code tabnit:Assignment} 하나다. 역할
 * ({@code tabnit:role})과 담당자({@code tabnit:assignee})는 반드시 하나씩, 범위 값({@code tabnit:scopeValue})은 없거나
 * 하나다. 범위 값이 없는 줄은 그 역할의 "그 밖"의 줄이다. (역할, 범위 값)은 겹치지 않는다. 그 밖의 문장은 받지 않는다.
 */
final class AssignmentReader {

    static final String FILE = "assignments.ttl";

    private static final String V = "urn:tabnit:vocab:";

    private static final String RDF_TYPE = "http://www.w3.org/1999/02/22-rdf-syntax-ns#type";

    private static final String XSD_STRING = "http://www.w3.org/2001/XMLSchema#string";

    static final int MAX_ROLE_LENGTH = 100;

    static final int MAX_SCOPE_VALUE_LENGTH = 1000;

    /**
     * 담당자의 아이디의 길이의 한도. 조치의 이력이 "누가"로 담는 길이와 같다. 실제 로그인 아이디의 모양(더 짧고 소문자)은
     * 여기서 보지 않는다: pack 은 사용자를 모른다.
     */
    static final int MAX_ASSIGNEE_LENGTH = 200;

    /**
     * 제품의 로그인 아이디의 모양 (D5 7절 app_user: 영문 소문자나 숫자로 시작하고, 영문 소문자·숫자·마침표·밑줄·붙임표로
     * 3자에서 50자). 이 모양이 아닌 아이디의 사용자는 있을 수 없다: 그런 담당자의 조치는 아무도 "내 조치"로 보지 못한다.
     * 그 아이디의 사용자가 실제로 있는지는 보지 않는다 (D2 AD-450).
     */
    private static final java.util.regex.Pattern LOGIN_ID = java.util.regex.Pattern.compile("[a-z0-9][a-z0-9._-]{2,49}");

    /**
     * 읽은 표와, 줄마다의 이름.
     *
     * @param rows 역할, 범위 값 순의 표 ("그 밖"의 줄이 그 역할의 맨 앞)
     * @param items 줄의 이름. rows 와 같은 차례다. 경고가 어느 줄인지 알리는 데 쓴다
     */
    record Read(List<AssignmentDefinition> rows, List<String> items) {

        static final Read EMPTY = new Read(List.of(), List.of());
    }

    private AssignmentReader() {
    }

    /** @return 읽은 표. 문제가 있으면 problems 에 더하고 읽은 데까지 돌려준다 */
    static Read read(Path directory, String prefix, List<PackProblem> problems) {
        Path path = directory.resolve(FILE);
        if (!Files.isRegularFile(path)) {
            return Read.EMPTY;
        }
        Graph graph = GraphFactory.createDefaultGraph();
        try {
            RDFParser.source(path).lang(Lang.TURTLE).errorHandler(new PackReader.StopAtFirst()).parse(graph);
        }
        catch (RiotException e) {
            problems.add(new PackProblem(FILE, "", "Turtle 문법이 틀렸습니다: " + e.getMessage() + ". 그 줄을 고치세요."));
            return Read.EMPTY;
        }
        // 줄의 이름(주소) 순으로 읽는다: 읽는 차례가 문제의 문구나 결과에 닿지 않게 한다.
        TreeMap<String, List<Triple>> named = new TreeMap<>(PackOrder.STRINGS);
        boolean[] unnamed = { false };
        graph.find().forEachRemaining(triple -> {
            Node subject = triple.getSubject();
            if (subject.isURI()) {
                named.computeIfAbsent(subject.getURI(), k -> new ArrayList<>()).add(triple);
            }
            else {
                unnamed[0] = true;
            }
        });
        if (unnamed[0]) {
            problems.add(new PackProblem(FILE, PackReader.UNNAMED, "배정의 줄에는 이름(주소)을 붙여 적습니다. <" + prefix
                    + "이름> a tabnit:Assignment 의 꼴로 적으세요."));
        }
        TreeMap<String, AssignmentDefinition> rows = new TreeMap<>(PackOrder.STRINGS);
        TreeMap<String, String> firstItem = new TreeMap<>(PackOrder.STRINGS);
        TreeMap<String, String> itemOfKey = new TreeMap<>(PackOrder.STRINGS);
        named.forEach((uri, triples) -> {
            String item = uri.startsWith(prefix) ? uri.substring(prefix.length()) : uri;
            int before = problems.size();
            List<Node> roles = new ArrayList<>();
            List<Node> scopes = new ArrayList<>();
            List<Node> assignees = new ArrayList<>();
            boolean typed = false;
            for (Triple triple : triples) {
                String predicate = triple.getPredicate().isURI() ? triple.getPredicate().getURI() : "";
                if (predicate.equals(RDF_TYPE) && triple.getObject().isURI() && triple.getObject().getURI().equals(V + "Assignment")) {
                    typed = true;
                }
                else if (predicate.equals(V + "role")) {
                    roles.add(triple.getObject());
                }
                else if (predicate.equals(V + "scopeValue")) {
                    scopes.add(triple.getObject());
                }
                else if (predicate.equals(V + "assignee")) {
                    assignees.add(triple.getObject());
                }
                else {
                    problems.add(new PackProblem(FILE, item, "D6 에 없는 문장입니다: " + PackReader.show(triple.getPredicate())
                            + ". 이 파일에는 tabnit:Assignment 와 그 항목(tabnit:role, tabnit:scopeValue, tabnit:assignee)만 적습니다."
                            + " 빼세요."));
                }
            }
            if (!typed) {
                problems.add(new PackProblem(FILE, item, "이 줄이 무엇인지 적혀 있지 않습니다. a tabnit:Assignment 를 적으세요."
                        + " 이 파일에는 tabnit:Assignment 만 적습니다."));
            }
            String role = one(roles, "tabnit:role", "역할", true, MAX_ROLE_LENGTH, item, problems);
            String scope = one(scopes, "tabnit:scopeValue", "범위 값", false, MAX_SCOPE_VALUE_LENGTH, item, problems);
            String assignee = one(assignees, "tabnit:assignee", "담당자의 아이디", true, MAX_ASSIGNEE_LENGTH, item, problems);
            if (assignee != null && !LOGIN_ID.matcher(assignee).matches()) {
                problems.add(new PackProblem(FILE, item, "tabnit:assignee 의 값이 로그인 아이디가 될 수 없는 모양입니다. 로그인 아이디는"
                        + " 영문 소문자나 숫자로 시작하고 영문 소문자, 숫자, 마침표, 밑줄, 붙임표로 3자에서 50자입니다."
                        + " 담당자로 삼을 사용자의 아이디를 그대로 적으세요."));
            }
            if (problems.size() > before) {
                return;
            }
            // 역할과 범위 값이 같은 줄은 하나뿐이다. 범위 값이 없는 줄("그 밖")도 역할마다 하나다.
            String key = role + "\u0000" + (scope == null ? "" : "=" + scope);
            String earlier = firstItem.putIfAbsent(key, item);
            if (earlier != null) {
                problems.add(new PackProblem(FILE, item, "역할 \"" + role + "\" 의 " + (scope == null ? "그 밖의 줄" : "범위 값 \""
                        + scope + "\" 의 줄") + "이 " + earlier + " 와(과) 겹칩니다. 같은 역할과 범위 값의 줄은 하나만 적으세요."));
                return;
            }
            rows.put(key, new AssignmentDefinition(role, scope, assignee));
            itemOfKey.put(key, item);
        });
        return new Read(List.copyOf(rows.values()), List.copyOf(itemOfKey.values()));
    }

    /** 항목 하나를 글자로 읽는다. 없어도 되는 항목이 없으면 null. 틀렸으면 문제를 더하고 null. */
    private static String one(List<Node> nodes, String shown, String name, boolean required, int maxLength, String item,
            List<PackProblem> problems) {
        if (nodes.isEmpty()) {
            if (required) {
                problems.add(new PackProblem(FILE, item, shown + " (" + name + ")이 없습니다. " + shown + " \"값\" 의 꼴로 적으세요."));
            }
            return null;
        }
        if (nodes.size() > 1) {
            problems.add(new PackProblem(FILE, item, shown + " 는 하나만 적습니다 (지금 " + nodes.size() + "개). 하나를 남기세요."));
            return null;
        }
        Node node = nodes.get(0);
        if (!node.isLiteral() || !XSD_STRING.equals(node.getLiteralDatatypeURI())) {
            problems.add(new PackProblem(FILE, item, shown + " 의 값 " + PackReader.show(node) + " 은(는) 글자가 아닙니다. " + shown
                    + " \"값\" 의 꼴로 적으세요."));
            return null;
        }
        String text = node.getLiteralLexicalForm();
        if (text.isBlank() || text.indexOf('\u0000') >= 0) {
            problems.add(new PackProblem(FILE, item, shown + " (" + name + ")이 비어 있거나 쓸 수 없는 글자가 있습니다. 값을 적으세요."
                    + (required ? "" : " 그 역할의 그 밖의 줄이면 " + shown + " 를 빼세요.")));
            return null;
        }
        if (text.codePointCount(0, text.length()) > maxLength) {
            problems.add(new PackProblem(FILE, item, shown + " (" + name + ")이 너무 깁니다. " + maxLength + "자까지 적습니다."));
            return null;
        }
        return text;
    }
}
