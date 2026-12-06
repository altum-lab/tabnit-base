package com.altumlab.tabnit.pack;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.apache.jena.graph.Graph;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.Triple;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.riot.RiotException;
import org.apache.jena.sparql.graph.GraphFactory;

/**
 * Pack 폴더의 규칙 정의(rules/*.ttl)를 읽어 내부 모델로 만들고, 온톨로지와 맞는지 확인한다 (D8 2절 ~ 3절, D2 AD-213).
 *
 * <p>읽기만 한다. 규칙을 실행하지 않는다 (rules 모듈). 읽는 것은 D8 에 적힌 낱말뿐이다. 그 밖의 문장은 규칙 안쪽에
 * 있어도 문제로 알린다. 조건은 안쪽 정의(이름 없는 정의)로 적는다. 그 라벨은 읽을 때마다 달라지므로 문구와 차례에
 * 쓰지 않는다. 특정 규칙의 내용을 알지 못한다.
 */
final class RuleReader {

    static final String FOLDER = "rules";

    private static final String RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#";

    private static final String RDFS = "http://www.w3.org/2000/01/rdf-schema#";

    private static final String V = PackReader.VOCAB;

    private static final String XSD = PackReader.XSD;

    private static final String XSD_STRING = PackReader.XSD + "string";

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT);

    /** 조건의 정해진 차례: 대상, 유형을 보는 것이 먼저, 유형, 속성, 비교, 값. */
    private static final Comparator<RuleCondition> CONDITIONS = Comparator.comparing(RuleCondition::subject)
        .thenComparing((RuleCondition c) -> c.typeIs() == null)
        .thenComparing(RuleCondition::typeIs, Comparator.nullsFirst(PackOrder.STRINGS))
        .thenComparing(RuleCondition::attributeName, Comparator.nullsFirst(PackOrder.STRINGS))
        .thenComparing(RuleCondition::operator, Comparator.nullsFirst(Comparator.naturalOrder()))
        .thenComparing((RuleCondition c) -> String.join("\u0000", c.values()), PackOrder.STRINGS)
        .thenComparing(RuleCondition::compareTo)
        .thenComparing(RuleCondition::compareSubject, Comparator.nullsFirst(Comparator.naturalOrder()))
        .thenComparing(RuleCondition::compareAttributeName, Comparator.nullsFirst(PackOrder.STRINGS))
        .thenComparing(RuleCondition::linkedBy, Comparator.nullsFirst(PackOrder.STRINGS));

    private final Path directory;

    private final String prefix;

    private final Map<String, EntityTypeDefinition> entityTypes;

    private final Map<String, AttributeDefinition> attributes;

    private final List<PackProblem> problems;

    /** 그 Pack 의 관계 유형의 이름. 규칙이 "바뀐 것"으로 가리킬 수 있다. */
    private final Map<String, RelationTypeDefinition> relationTypes;

    /** 그 Pack 의 매핑이 받는 입력 자료의 식별자. 규칙이 "걸리는 입력 자료"로 가리킬 수 있다. */
    private final Set<String> inputSources;

    /** 규칙 번호마다 그것을 적은 파일. 겹치는지 보는 데 쓴다. */
    private final TreeMap<String, List<String>> filesByRuleNo = new TreeMap<>(PackOrder.STRINGS);

    // 파일 하나를 읽는 동안의 상태.
    private String file;

    private Map<Node, List<Triple>> bySubject;

    /** 읽은 문장. 들어 있는지만 본다. 순회하지 않는다. */
    private Set<Triple> consumed;

    /** 이미 연 안쪽 정의. 들어 있는지만 본다. */
    private Set<Node> opened;

    /** 지금 읽는 규칙의 번호. 문제를 알릴 때 함께 적는다. 아직 모르면 null. */
    private String ruleNo;

    private RuleReader(Path directory, String prefix, Map<String, EntityTypeDefinition> entityTypes,
            Map<String, AttributeDefinition> attributes, Map<String, RelationTypeDefinition> relationTypes,
            Set<String> inputSources, List<PackProblem> problems) {
        this.relationTypes = relationTypes;
        this.inputSources = inputSources;
        this.directory = directory;
        this.prefix = prefix;
        this.entityTypes = entityTypes;
        this.attributes = attributes;
        this.problems = problems;
    }

    /** 규칙을 모두 읽는다. 문제는 problems 에 더한다. 돌려주는 목록은 규칙 번호의 글자 코드 순이다. */
    static List<RuleDefinition> read(Path directory, String prefix, Map<String, EntityTypeDefinition> entityTypes,
            Map<String, AttributeDefinition> attributes, Map<String, RelationTypeDefinition> relationTypes,
            Set<String> inputSources, List<PackProblem> problems) {
        return new RuleReader(directory, prefix, entityTypes, attributes, relationTypes, inputSources, problems).readAll();
    }

    private List<RuleDefinition> readAll() {
        Path folder = directory.resolve(FOLDER);
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        List<String> names;
        try (Stream<Path> list = Files.list(folder)) {
            names = list.filter(Files::isRegularFile)
                .map(p -> p.getFileName().toString())
                .filter(n -> n.endsWith(".ttl"))
                .sorted(PackOrder.STRINGS)
                .toList();
        }
        catch (IOException | UncheckedIOException e) {
            problems.add(new PackProblem(FOLDER + "/", "", "규칙 폴더를 읽지 못했습니다: " + e.getMessage()
                    + ". 폴더의 권한을 확인하세요."));
            return List.of();
        }
        TreeMap<String, RuleDefinition> byRuleNo = new TreeMap<>(PackOrder.STRINGS);
        for (String name : names) {
            for (RuleDefinition rule : readFile(name)) {
                byRuleNo.putIfAbsent(rule.ruleNo(), rule);
            }
        }
        // 규칙 번호는 Pack 안에서 겹치지 않는다 (D8 2절).
        filesByRuleNo.forEach((no, files) -> {
            if (files.size() > 1) {
                TreeSet<String> distinct = new TreeSet<>(PackOrder.STRINGS);
                distinct.addAll(files);
                problems.add(new PackProblem(FOLDER + "/" + distinct.first(), no, "규칙 번호 \"" + no + "\" 이(가) 규칙 "
                        + files.size() + "개에 적혀 있습니다 (" + String.join(", ", distinct)
                        + "). 규칙 번호는 Pack 안에서 겹치지 않습니다. 번호를 다르게 적으세요."));
            }
        });
        // 규칙 번호는 글자 코드 순으로 견준다. 자릿수가 서로 다르면 뜻한 차례가 아닐 수 있어 받지 않는다
        // (D2 AD-103, AD-215).
        TreeMap<Integer, List<String>> byLength = new TreeMap<>();
        for (String no : filesByRuleNo.keySet()) {
            byLength.computeIfAbsent(no.codePointCount(0, no.length()), k -> new ArrayList<>()).add(no);
        }
        if (byLength.size() > 1) {
            List<String> shown = new ArrayList<>();
            byLength.forEach((length, numbers) -> shown.add(length + "자: " + String.join(", ",
                    numbers.stream().limit(3).map(no -> "\"" + no + "\"").toList()) + (numbers.size() > 3 ? " 등" : "")));
            problems.add(new PackProblem(FOLDER + "/", "", "규칙 번호의 자릿수가 서로 다릅니다 (" + String.join(" / ", shown)
                    + "). 규칙 번호는 글자 코드 순으로 견주므로 \"10\" 이 \"2\" 보다 앞섭니다. \"0002\", \"0010\" 처럼 자릿수를 맞춰 적으세요."));
        }
        return List.copyOf(byRuleNo.values());
    }

    private List<RuleDefinition> readFile(String name) {
        file = FOLDER + "/" + name;
        ruleNo = null;
        Graph graph = GraphFactory.createDefaultGraph();
        try {
            RDFParser.source(directory.resolve(FOLDER).resolve(name)).lang(Lang.TURTLE)
                .errorHandler(new PackReader.StopAtFirst()).parse(graph);
        }
        catch (RiotException e) {
            problem("", "Turtle 문법이 틀렸습니다: " + e.getMessage() + ". 그 줄을 고치세요.");
            return List.of();
        }
        bySubject = new HashMap<>();
        consumed = new HashSet<>();
        opened = new HashSet<>();
        List<Triple> all = new ArrayList<>();
        TreeMap<String, Node> ruleSubjects = new TreeMap<>(PackOrder.STRINGS);
        graph.find().forEachRemaining(triple -> {
            all.add(triple);
            bySubject.computeIfAbsent(triple.getSubject(), k -> new ArrayList<>()).add(triple);
            if (triple.getSubject().isURI() && isRuleType(triple)) {
                ruleSubjects.put(triple.getSubject().getURI(), triple.getSubject());
            }
        });
        // 이름 없이 적은 규칙. 같은 문구는 한 번만 남는다.
        TreeSet<String> unnamed = new TreeSet<>(PackOrder.STRINGS);
        for (Triple triple : all) {
            if (triple.getSubject().isBlank() && isRuleType(triple)) {
                discard(triple.getSubject());
                unnamed.add("규칙에는 이름(주소)을 붙여 적습니다. <" + prefix + "이름> a tabnit:Rule 의 꼴로 적으세요.");
            }
        }
        unnamed.forEach(message -> problem(PackReader.UNNAMED, message));
        List<RuleDefinition> rules = new ArrayList<>();
        for (Node subject : ruleSubjects.values()) {
            RuleDefinition rule = readRule(subject);
            if (rule != null) {
                rules.add(rule);
            }
        }
        ruleNo = null;
        // 어느 규칙에도 속하지 않은 문장. 문제는 끝에서 정렬하고 같은 것은 한 번만 남으므로 읽는 차례와 무관하다.
        for (Triple triple : all) {
            if (!consumed.contains(triple)) {
                Node subject = triple.getSubject();
                String item = subject.isURI() ? itemOf(subject.getURI()) : PackReader.UNNAMED;
                problem(item, "D8 에 없는 문장입니다: " + PackReader.show(triple.getPredicate())
                        + ". 이 파일에는 tabnit:Rule 과 그 안쪽의 항목만 적습니다. 빼세요.");
            }
        }
        return rules;
    }

    private static boolean isRuleType(Triple triple) {
        return isUri(triple.getPredicate(), RDF + "type") && isUri(triple.getObject(), V + "Rule");
    }

    /** 규칙 하나를 읽는다. 문제가 하나라도 있으면 null. */
    private RuleDefinition readRule(Node subject) {
        int before = problems.size();
        String item = itemOf(subject.getURI());
        ruleNo = null;
        Block top = new Block(subject);
        // 규칙 번호를 먼저 읽는다. 이 규칙의 다른 문제에 번호를 함께 적기 위해서다.
        String number = text(top, V + "ruleNo", "tabnit:ruleNo", item, true);
        if (number != null && !number.matches("[A-Za-z0-9-]{1,50}")) {
            // 규칙 번호는 사람이 읽고 글자 코드 순으로 견주는 값이다. 눈에 보이지 않는 글자가 들지 않게 한다 (D2 AD-217).
            String shown = number.length() > 60 ? number.substring(0, 60) + "…" : number;
            problem(item, "tabnit:ruleNo \"" + shown + "\" 을(를) 쓸 수 없습니다 (" + number.length()
                    + "자). 영어 대소문자, 숫자, 붙임표(-)만 써서 50자 안으로 적으세요.");
            number = null;
        }
        if (number != null) {
            ruleNo = number;
            filesByRuleNo.computeIfAbsent(number, k -> new ArrayList<>()).add(file.substring(FOLDER.length() + 1));
        }
        if (!subject.getURI().startsWith(prefix) || subject.getURI().length() == prefix.length()) {
            problem(item, "이 Pack 의 주소로 시작하지 않는 규칙입니다. <" + prefix + "이름> 의 꼴로 적으세요.");
        }
        for (Node type : top.take(RDF + "type")) {
            if (!isUri(type, V + "Rule")) {
                problem(item, "D8 에 없는 문장입니다: a " + PackReader.show(type) + ". 빼세요.");
            }
        }
        String label = text(top, RDFS + "label", "rdfs:label", item, true);
        Integer priority = integer(top, V + "priority", "tabnit:priority", item, 1, "1 이상의 정수를 적으세요. 수가 작을수록 먼저입니다.");
        // 켜져 있는가 (D2 AD-443). 적지 않으면 켜짐이다.
        boolean enabled = true;
        List<Node> enabledNodes = top.take(V + "enabled");
        if (enabledNodes.size() > 1) {
            problem(item, "tabnit:enabled 는 하나만 적습니다 (지금 " + enabledNodes.size() + "개). true 또는 false 하나를 적으세요.");
        }
        else if (enabledNodes.size() == 1) {
            Node node = enabledNodes.get(0);
            String lexical = node.isLiteral() && (XSD + "boolean").equals(node.getLiteralDatatypeURI())
                    ? node.getLiteralLexicalForm() : null;
            if ("true".equals(lexical) || "false".equals(lexical)) {
                enabled = "true".equals(lexical);
            }
            else {
                problem(item, "tabnit:enabled 의 값 " + PackReader.show(node)
                        + " 을(를) 쓸 수 없습니다. true (켜짐) 또는 false (꺼짐)를 따옴표 없이 적으세요. 적지 않으면 켜짐입니다.");
            }
        }
        // 기한을 세는 곳 (D2 AD-437). 적지 않으면 판의 적용일에서 센다.
        List<Node> dueSubjects = top.take(V + "dueFromSubject");
        List<Node> dueProperties = top.take(V + "dueFromProperty");
        boolean dueFrom = !dueSubjects.isEmpty() || !dueProperties.isEmpty();
        Integer dueInDays = dueFrom
                ? integer(top, V + "dueInDays", "tabnit:dueInDays", item, Integer.MIN_VALUE,
                        "정수를 적으세요. tabnit:dueFromProperty 의 날짜에서 센 일수입니다 (-45 는 45일 전).")
                : integer(top, V + "dueInDays", "tabnit:dueInDays", item, 0, "0 이상의 정수를 적으세요. 기한까지의 일수입니다. "
                        + "어떤 날짜의 앞을 기한으로 삼으려면 tabnit:dueFromSubject 와 tabnit:dueFromProperty 로 세는 곳을 적으세요.");
        RuleSubject dueFromSubject = null;
        String dueFromAttribute = null;
        if (dueSubjects.isEmpty() && dueFrom) {
            problem(item, "기한을 날짜 속성에서 세려면 tabnit:dueFromSubject (변동 대상인가 영향 대상인가)를 tabnit:dueFromProperty 와 함께 적으세요.");
        }
        else if (dueProperties.isEmpty() && dueFrom) {
            problem(item, "기한을 날짜 속성에서 세려면 tabnit:dueFromProperty (날짜 속성)를 tabnit:dueFromSubject 와 함께 적으세요.");
        }
        else if (dueFrom && (dueSubjects.size() != 1 || dueProperties.size() != 1)) {
            problem(item, "tabnit:dueFromSubject 와 tabnit:dueFromProperty 는 하나씩만 적습니다 (지금 " + dueSubjects.size() + "개, "
                    + dueProperties.size() + "개).");
        }
        else if (dueFrom) {
            if (isUri(dueSubjects.get(0), V + "ChangeTarget")) {
                dueFromSubject = RuleSubject.CHANGE_TARGET;
            }
            else if (isUri(dueSubjects.get(0), V + "ImpactTarget")) {
                dueFromSubject = RuleSubject.IMPACT_TARGET;
            }
            else {
                problem(item, "tabnit:dueFromSubject 의 값 " + PackReader.show(dueSubjects.get(0))
                        + " 을(를) 모릅니다. tabnit:ChangeTarget 또는 tabnit:ImpactTarget 을 적으세요.");
            }
            String dueName = localName(dueProperties.get(0), "tabnit:dueFromProperty", item);
            if (dueName != null) {
                AttributeDefinition dueAttribute = attributes.get(dueName);
                if (dueAttribute == null) {
                    problem(item, "tabnit:dueFromProperty 의 속성 " + dueName + " 이(가) 정의되지 않았습니다. 그 속성을 정의하거나 이름을 고치세요.");
                }
                else if (dueAttribute.valueFormat() != ValueFormat.DATE) {
                    problem(item, "tabnit:dueFromProperty 의 속성 " + dueName + " 은(는) 날짜 속성이 아닙니다 ("
                            + shown(dueAttribute.valueFormat()) + "). 기한은 날짜 속성(xsd:date)에서만 셉니다.");
                }
                else {
                    dueFromAttribute = dueName;
                }
            }
        }
        String actionText = text(top, V + "actionText", "tabnit:actionText", item, true);

        // 어떤 종류의 변동에 걸리는가. 적지 않으면 모든 종류다.
        TreeSet<RuleChangeKind> kinds = new TreeSet<>();
        for (Node node : top.take(V + "whenChangeKind")) {
            RuleChangeKind kind = isUri(node, V + "Added") ? RuleChangeKind.ADDED
                    : isUri(node, V + "Changed") ? RuleChangeKind.CHANGED
                            : isUri(node, V + "Removed") ? RuleChangeKind.REMOVED : null;
            if (kind == null) {
                problem(item, "tabnit:whenChangeKind 의 값 " + PackReader.show(node)
                        + " 을(를) 모릅니다. tabnit:Added, tabnit:Changed, tabnit:Removed 가운데서 적으세요.");
            }
            else {
                kinds.add(kind);
            }
        }
        if (kinds.isEmpty()) {
            kinds.addAll(List.of(RuleChangeKind.values()));
        }
        // 어느 입력 자료에서 나온 변동에 걸리는가. 적지 않으면 모든 입력 자료다 (D2 AD-290).
        TreeSet<String> sources = new TreeSet<>(PackOrder.STRINGS);
        for (Node node : top.take(V + "whenInputSource")) {
            String source = node.isLiteral() && XSD_STRING.equals(node.getLiteralDatatypeURI())
                    && node.getLiteralLanguage().isEmpty() ? node.getLiteralLexicalForm() : null;
            if (source == null || source.isEmpty()) {
                problem(item, "tabnit:whenInputSource 의 값 " + PackReader.show(node)
                        + " 을(를) 쓸 수 없습니다. 입력 자료의 식별자를 따옴표로 감싼 글자로 적으세요 (예: \"source-a\").");
            }
            else if (!inputSources.contains(source)) {
                problem(item, "tabnit:whenInputSource 의 입력 자료 " + source
                        + " 이(가) 이 Pack 의 매핑에 없습니다. 매핑의 tabnit:inputSourceId 와 같게 적거나 그 매핑을 더하세요.");
            }
            else {
                sources.add(source);
            }
        }
        // 그 행에서 무엇이 바뀐 변동에 걸리는가. 속성이나 관계 유형의 이름이다. 적지 않으면 무엇이 바뀌든 걸린다 (D2 AD-291).
        TreeSet<String> changedAttributes = new TreeSet<>(PackOrder.STRINGS);
        TreeSet<String> changedRelationTypes = new TreeSet<>(PackOrder.STRINGS);
        for (Node node : top.take(V + "whenChanged")) {
            String name = localName(node, "tabnit:whenChanged", item);
            if (name == null) {
                continue;
            }
            if (attributes.containsKey(name)) {
                changedAttributes.add(name);
            }
            else if (relationTypes.containsKey(name)) {
                changedRelationTypes.add(name);
            }
            else {
                problem(item, "tabnit:whenChanged 의 " + name
                        + " 은(는) 이 Pack 의 속성도 관계 유형도 아닙니다. 속성이나 관계 유형의 이름을 적으세요.");
            }
        }
        RuleSubject appliesTo = subject(top, V + "appliesTo", "tabnit:appliesTo", item, false);
        String targetType = name(top, V + "targetType", "tabnit:targetType", item);
        if (targetType != null && !entityTypes.containsKey(targetType)) {
            problem(item, "tabnit:targetType 의 개체 유형 " + targetType + " 이(가) 정의되지 않았습니다. 그 유형을 정의하거나 이름을 고치세요.");
        }

        TreeSet<RuleCondition> conditions = new TreeSet<>(CONDITIONS);
        for (Node node : top.take(V + "condition")) {
            RuleCondition condition = condition(node, item);
            if (condition != null) {
                conditions.add(condition);
            }
        }
        // 대상이 변동 대상 자신이면 영향 대상이 없다. 영향 대상의 날짜에서 기한을 셀 수 없다 (D2 AD-118, AD-437).
        if (appliesTo == RuleSubject.CHANGE_TARGET && dueFromSubject == RuleSubject.IMPACT_TARGET) {
            problem(item, "대상이 변동 대상인 규칙(tabnit:appliesTo tabnit:ChangeTarget)이 영향 대상의 날짜에서 기한을 셉니다 "
                    + "(tabnit:dueFromSubject tabnit:ImpactTarget). 변동 대상의 날짜에서 세거나 규칙의 대상을 영향 대상으로 바꾸세요.");
        }
        // 변동 대상의 날짜에서 세는데 조건이 변동 대상의 유형을 정했으면, 그 유형에 그 속성의 값이 있을 수 있어야 한다.
        // 없으면 걸리는 변동이 모두 값이 없어 실패한다: 적재할 때 알린다 (D2 AD-438).
        if (dueFromSubject == RuleSubject.CHANGE_TARGET && dueFromAttribute != null) {
            String owner = attributes.get(dueFromAttribute).entityType();
            for (RuleCondition condition : conditions) {
                if (condition.subject() == RuleSubject.CHANGE_TARGET && condition.typeIs() != null
                        && entityTypes.containsKey(condition.typeIs()) && !compatible(owner, condition.typeIs())) {
                    problem(item, "tabnit:dueFromProperty 의 속성 " + dueFromAttribute + " 은(는) 유형 " + owner
                            + " 의 속성인데 조건이 변동 대상의 유형을 " + condition.typeIs() + " (으)로 정했습니다. 그 변동 대상에는 이 속성의 값이 "
                            + "있을 수 없어 기한을 셀 수 없습니다. 그 유형의 날짜 속성을 적거나 조건의 유형을 고치세요.");
                }
            }
        }
        // 대상이 변동 대상 자신이면 영향 대상이 없다. 영향 대상의 속성과 견주는 조건도 둘 수 없다 (D2 AD-118, AD-292).
        if (appliesTo == RuleSubject.CHANGE_TARGET
                && conditions.stream().anyMatch(c -> c.subject() != RuleSubject.IMPACT_TARGET
                        && c.compareSubject() == RuleSubject.IMPACT_TARGET)) {
            problem(item, "대상이 변동 대상인 규칙(tabnit:appliesTo tabnit:ChangeTarget)의 조건이 영향 대상의 속성과 견줍니다 "
                    + "(tabnit:compareToSubject tabnit:ImpactTarget). 그 조건을 빼거나 규칙의 대상을 영향 대상으로 바꾸세요.");
        }
        // 대상이 변동 대상 자신이면 영향 대상이 없다. 영향 대상을 보는 조건을 둘 수 없다 (D2 AD-118).
        if (appliesTo == RuleSubject.CHANGE_TARGET
                && conditions.stream().anyMatch(c -> c.subject() == RuleSubject.IMPACT_TARGET)) {
            problem(item, "대상이 변동 대상인 규칙(tabnit:appliesTo tabnit:ChangeTarget)의 조건이 영향 대상을 봅니다 "
                    + "(tabnit:subject tabnit:ImpactTarget). 그 조건을 빼거나 규칙의 대상을 영향 대상으로 바꾸세요.");
        }
        if (targetType != null && entityTypes.containsKey(targetType)) {
            checkLinked(item, targetType, conditions);
        }
        // 규칙의 대상을 보는 조건의 속성은 그 대상에 값이 있을 수 있는 것이어야 한다: 대상 유형에도 해당하고 속성의
        // 유형에도 해당하는 유형이 하나는 있어야 한다 (같은 유형, 위아래인 유형, 둘 모두의 하위인 유형이 있는 경우).
        // 그런 유형이 없으면 그 대상에 값이 있을 수 없어, 규칙이 조용히 아무 데도 걸리지 않는다 (D2 AD-223).
        // 조건이 다른 쪽을 보면 (영향 대상에 거는 규칙이 변동 대상을 보는 조건) 그 유형을 미리 알 수 없어 보지 않는다.
        if (appliesTo != null && targetType != null && entityTypes.containsKey(targetType)) {
            // 조건이 보는 속성과, 견주는 상대의 속성(D2 AD-292) 가운데 규칙의 대상에서 읽는 것을 모은다.
            TreeSet<String> onTarget = new TreeSet<>(PackOrder.STRINGS);
            for (RuleCondition condition : conditions) {
                if (condition.attributeName() != null && condition.subject() == appliesTo) {
                    onTarget.add(condition.attributeName());
                }
                if (condition.compareAttributeName() != null && condition.compareSubject() == appliesTo) {
                    onTarget.add(condition.compareAttributeName());
                }
            }
            // 기한을 세는 날짜 속성도 규칙의 대상에서 읽는 것이면 같은 검사를 한다 (D2 AD-437).
            // 조건이 보지 않는 속성이면 어느 항목이 틀렸는지를 그 항목의 이름으로 알린다.
            String dueOnly = null;
            if (dueFromAttribute != null && dueFromSubject == appliesTo && onTarget.add(dueFromAttribute)) {
                dueOnly = dueFromAttribute;
            }
            for (String name : onTarget) {
                AttributeDefinition attribute = attributes.get(name);
                if (attribute == null) {
                    continue;
                }
                String owner = attribute.entityType();
                boolean possible = false;
                for (String type : entityTypes.keySet()) {
                    if (PackReader.isSameOrAncestor(owner, type, entityTypes)
                            && PackReader.isSameOrAncestor(targetType, type, entityTypes)) {
                        possible = true;
                        break;
                    }
                }
                if (!possible) {
                    problem(item, (name.equals(dueOnly) ? "tabnit:dueFromProperty 의 속성 " : "조건의 속성 ") + name
                            + " 은(는) 유형 " + owner + " 의 속성인데 이 규칙의 대상 유형은 "
                            + targetType + " 입니다. 그 대상에는 이 속성의 값이 있을 수 없습니다. 대상 유형의 속성을 적거나 대상 유형을 고치세요.");
                }
            }
        }
        // 담당자를 정하는 역할과, 배정 표의 범위 값과 견줄 대상의 속성 (D2 AD-450). 둘 다 없어도 된다.
        int beforeRole = problems.size();
        String assigneeRole = text(top, V + "assigneeRole", "tabnit:assigneeRole", item, false);
        if (assigneeRole != null && (assigneeRole.isBlank() || assigneeRole.codePointCount(0, assigneeRole.length())
                > AssignmentReader.MAX_ROLE_LENGTH)) {
            problem(item, "tabnit:assigneeRole 의 값이 비었거나 너무 깁니다. 배정 표(assignments.ttl)의 tabnit:role 과 같은 이름을 "
                    + AssignmentReader.MAX_ROLE_LENGTH + "자 안으로 적으세요.");
            assigneeRole = null;
        }
        String assigneeScope = null;
        List<Node> scopeProperties = top.take(V + "assigneeScopeProperty");
        if (scopeProperties.size() > 1) {
            problem(item, "tabnit:assigneeScopeProperty 는 하나만 적습니다 (지금 " + scopeProperties.size() + "개). 하나를 남기세요.");
        }
        else if (scopeProperties.size() == 1) {
            String scopeName = localName(scopeProperties.get(0), "tabnit:assigneeScopeProperty", item);
            if (assigneeRole == null && problems.size() > beforeRole) {
                // 역할을 적었는데 그것이 틀렸다. 그 문제는 이미 알렸다: "함께 적으라"고 또 알리지 않는다.
            }
            else if (assigneeRole == null) {
                problem(item, "tabnit:assigneeScopeProperty 는 tabnit:assigneeRole 과 함께 적습니다. 담당자를 정할 역할을"
                        + " tabnit:assigneeRole 로 적거나 tabnit:assigneeScopeProperty 를 빼세요.");
            }
            else if (scopeName != null) {
                AttributeDefinition scopeAttribute = attributes.get(scopeName);
                if (scopeAttribute == null) {
                    problem(item, "tabnit:assigneeScopeProperty 의 속성 " + scopeName
                            + " 이(가) 정의되지 않았습니다. 그 속성을 정의하거나 이름을 고치세요.");
                }
                else {
                    // 조치의 대상에서 읽는 속성이다: 대상 유형에 그 속성의 값이 있을 수 있어야 한다.
                    boolean possible = false;
                    for (String type : entityTypes.keySet()) {
                        if (PackReader.isSameOrAncestor(scopeAttribute.entityType(), type, entityTypes)
                                // 대상 유형이 없거나 정의되지 않았으면 (그 문제는 따로 알린다) 유형으로 거르지 않는다.
                                && (targetType == null || !entityTypes.containsKey(targetType)
                                        || PackReader.isSameOrAncestor(targetType, type, entityTypes))) {
                            possible = true;
                            break;
                        }
                    }
                    if (possible) {
                        assigneeScope = scopeName;
                    }
                    else {
                        problem(item, "tabnit:assigneeScopeProperty 의 속성 " + scopeName + " 은(는) 유형 "
                                + scopeAttribute.entityType() + " 의 속성인데 이 규칙의 대상 유형은 " + targetType
                                + " 입니다. 그 대상에는 이 속성의 값이 있을 수 없습니다. 대상 유형의 속성을 적거나 대상 유형을 고치세요.");
                    }
                }
            }
        }
        // 되풀이된 변동에만 걸리는 규칙 (D8 3절 "되풀이된 변동", D2 AD-570). 둘을 함께 적거나 함께 뺀다.
        Integer repeatWithinDays = optionalInteger(top, V + "repeatWithinDays", "tabnit:repeatWithinDays", item, 0,
                RuleDefinition.MAX_REPEAT_WITHIN_DAYS);
        Integer repeatAtLeast = optionalInteger(top, V + "repeatAtLeast", "tabnit:repeatAtLeast", item,
                RuleDefinition.MIN_REPEAT_AT_LEAST, RuleDefinition.MAX_REPEAT_AT_LEAST);
        if ((repeatWithinDays == null) != (repeatAtLeast == null) && problems.size() == before) {
            problem(item, "tabnit:repeatWithinDays (창의 길이)와 tabnit:repeatAtLeast (변동의 수)는 함께 적거나 함께 뺍니다.");
        }
        top.rejectOthers(item);
        if (problems.size() > before) {
            return null;
        }
        return new RuleDefinition(number, label, priority, List.copyOf(kinds), appliesTo, targetType,
                List.copyOf(conditions), actionText, dueInDays, List.copyOf(sources), List.copyOf(changedAttributes),
                List.copyOf(changedRelationTypes), dueFromAttribute == null ? null : dueFromSubject,
                dueFromSubject == null ? null : dueFromAttribute, enabled, assigneeRole, assigneeScope, repeatWithinDays,
                repeatAtLeast);
    }

    /** 조건 하나를 읽는다. 문제가 있으면 알리고 null. */
    private RuleCondition condition(Node node, String item) {
        int before = problems.size();
        Block block = block(node, "tabnit:condition", item);
        if (block == null) {
            return null;
        }
        RuleSubject subject = subject(block, V + "subject", "조건의 tabnit:subject", item, true);
        // 이어진 대상을 볼 때, 규칙의 대상과 그 대상을 잇는 관계 유형 (D2 AD-338).
        List<Node> linkedNodes = block.take(V + "linkedBy");
        String linkedBy = null;
        if (subject == RuleSubject.LINKED_TARGET) {
            if (linkedNodes.size() != 1) {
                problem(item, "이어진 대상을 보는 조건(tabnit:subject tabnit:LinkedTarget)에는 tabnit:linkedBy 를 반드시 하나 적습니다 (지금 "
                        + linkedNodes.size() + "개). 규칙의 대상과 그 대상을 잇는 관계 유형을 적으세요.");
            }
            else {
                String name = localName(linkedNodes.get(0), "조건의 tabnit:linkedBy", item);
                if (name != null && !relationTypes.containsKey(name)) {
                    problem(item, "조건의 tabnit:linkedBy 의 " + name + " 은(는) 이 Pack 의 관계 유형이 아닙니다. 관계 유형의 이름을 적으세요.");
                }
                else {
                    linkedBy = name;
                }
            }
        }
        else if (subject != null && !linkedNodes.isEmpty()) {
            problem(item, "tabnit:linkedBy 는 이어진 대상을 보는 조건(tabnit:subject tabnit:LinkedTarget)에만 적습니다. "
                    + "빼거나 조건의 대상을 tabnit:LinkedTarget 으로 바꾸세요.");
        }
        List<Node> types = block.take(V + "typeIs");
        List<Node> properties = block.take(V + "property");
        List<Node> operators = block.take(V + "operator");
        List<Node> values = block.take(V + "value");
        // 고정 값 대신 견줄 상대: 판의 적용일, 다른 대상의 속성 (D2 AD-292).
        List<Node> compareTo = block.take(V + "compareTo");
        List<Node> compareSubjects = block.take(V + "compareToSubject");
        List<Node> compareProperties = block.take(V + "compareToProperty");
        boolean other = !compareTo.isEmpty() || !compareSubjects.isEmpty() || !compareProperties.isEmpty();
        RuleCondition condition = null;
        if (!types.isEmpty()) {
            if (other) {
                problem(item, "유형을 보는 조건(tabnit:typeIs)에는 tabnit:compareTo, tabnit:compareToSubject, "
                        + "tabnit:compareToProperty 를 함께 적지 않습니다. 속성 값을 보는 조건은 따로 적으세요.");
            }
            else {
                condition = typeCondition(subject, types, properties, operators, values, item);
            }
        }
        else if (other) {
            condition = otherCondition(subject, properties, operators, values, compareTo, compareSubjects, compareProperties,
                    item);
        }
        else if (properties.isEmpty() && operators.isEmpty() && values.isEmpty()) {
            problem(item, "조건이 아무것도 보지 않습니다. 유형을 보려면 tabnit:typeIs 를, 속성 값을 보려면 tabnit:property 와 "
                    + "tabnit:operator 를 적으세요.");
        }
        else {
            condition = attributeCondition(subject, properties, operators, values, item);
        }
        block.rejectOthers(item);
        if (problems.size() > before) {
            // 이 조건은 이미 틀렸다고 알렸다. 값의 자리에 겹쳐 적은 안쪽 정의는 따로 알리지 않는다.
            values.stream().filter(Node::isBlank).forEach(this::discard);
            return null;
        }
        if (condition != null && linkedBy != null) {
            return new RuleCondition(condition.subject(), condition.typeIs(), condition.attributeName(), condition.operator(),
                    condition.values(), condition.compareTo(), condition.compareSubject(), condition.compareAttributeName(),
                    linkedBy);
        }
        return condition;
    }

    /**
     * 속성 값을 판의 적용일이나 다른 대상의 속성과 견주는 조건 (D2 AD-292).
     *
     * <p>적용일과는 날짜 속성만, 다른 속성과는 형식이 같은 것끼리만 견준다. 비교는 같다·다르다와 크기의 여섯이다.
     * 글자와 참·거짓은 같다·다르다만 쓴다. 고정 값(tabnit:value)을 함께 적지 않는다.
     */
    private RuleCondition otherCondition(RuleSubject subject, List<Node> properties, List<Node> operators, List<Node> values,
            List<Node> compareTo, List<Node> compareSubjects, List<Node> compareProperties, String item) {
        if (properties.size() != 1) {
            problem(item, "조건의 tabnit:property 는 반드시 하나 적습니다 (지금 " + properties.size() + "개).");
            return null;
        }
        String name = localName(properties.get(0), "조건의 tabnit:property", item);
        if (name == null) {
            return null;
        }
        AttributeDefinition attribute = attributes.get(name);
        if (attribute == null) {
            problem(item, "조건의 tabnit:property 의 속성 " + name + " 이(가) 정의되지 않았습니다. 그 속성을 정의하거나 이름을 고치세요.");
            return null;
        }
        if (!values.isEmpty()) {
            problem(item, "고정 값(tabnit:value)과 다른 상대(tabnit:compareTo, tabnit:compareToProperty)를 함께 적을 수 없습니다 (속성 "
                    + name + "). 하나만 적으세요.");
            return null;
        }
        boolean date = !compareTo.isEmpty();
        boolean property = !compareSubjects.isEmpty() || !compareProperties.isEmpty();
        if (date && property) {
            problem(item, "판의 적용일(tabnit:compareTo)과 다른 대상의 속성(tabnit:compareToProperty)을 함께 적을 수 없습니다 (속성 "
                    + name + "). 하나만 적으세요.");
            return null;
        }
        if (operators.size() != 1) {
            problem(item, "조건의 tabnit:operator 는 반드시 하나 적습니다 (속성 " + name + ", 지금 " + operators.size() + "개).");
            return null;
        }
        RuleOperator operator = operator(operators.get(0));
        boolean ordering = operator == RuleOperator.GREATER_THAN || operator == RuleOperator.GREATER_THAN_OR_EQUAL
                || operator == RuleOperator.LESS_THAN || operator == RuleOperator.LESS_THAN_OR_EQUAL;
        if (operator == null || !(ordering || operator == RuleOperator.EQUALS || operator == RuleOperator.NOT_EQUALS)) {
            problem(item, "판의 적용일이나 다른 속성과 견줄 때의 tabnit:operator 는 tabnit:Equals, tabnit:NotEquals, "
                    + "tabnit:GreaterThan, tabnit:GreaterThanOrEqual, tabnit:LessThan, tabnit:LessThanOrEqual 가운데 하나입니다 (속성 "
                    + name + ").");
            return null;
        }
        ValueFormat format = attribute.valueFormat();
        if (date) {
            if (compareTo.size() != 1 || !isUri(compareTo.get(0), V + "EffectiveDate")) {
                compareTo.stream().filter(Node::isBlank).forEach(this::discard);
                problem(item, "조건의 tabnit:compareTo 에는 tabnit:EffectiveDate (그 변동이 나온 판의 적용일) 하나만 적습니다 (속성 "
                        + name + ").");
                return null;
            }
            if (format != ValueFormat.DATE) {
                problem(item, "판의 적용일과는 날짜 속성만 견줍니다. 속성 " + name + " 은(는) 날짜가 아닙니다 (" + shown(format) + ").");
                return null;
            }
            return subject == null ? null
                    : new RuleCondition(subject, null, name, operator, List.of(), RuleCompareTo.EFFECTIVE_DATE, null, null);
        }
        if (compareSubjects.isEmpty()) {
            problem(item, "다른 대상의 속성과 견주려면 tabnit:compareToSubject (변동 대상인가 영향 대상인가)를 함께 적으세요 (속성 " + name
                    + ").");
            return null;
        }
        if (compareProperties.isEmpty()) {
            problem(item, "다른 대상의 속성과 견주려면 tabnit:compareToProperty (견줄 속성)를 함께 적으세요 (속성 " + name + ").");
            return null;
        }
        if (compareSubjects.size() != 1 || compareProperties.size() != 1) {
            problem(item, "조건의 tabnit:compareToSubject 와 tabnit:compareToProperty 는 하나씩만 적습니다 (속성 " + name + ").");
            return null;
        }
        Node subjectNode = compareSubjects.get(0);
        RuleSubject compareSubject = isUri(subjectNode, V + "ChangeTarget") ? RuleSubject.CHANGE_TARGET
                : isUri(subjectNode, V + "ImpactTarget") ? RuleSubject.IMPACT_TARGET : null;
        if (compareSubject == null) {
            problem(item, "조건의 tabnit:compareToSubject 의 값 " + PackReader.show(subjectNode)
                    + " 을(를) 모릅니다. tabnit:ChangeTarget 이나 tabnit:ImpactTarget 을 적으세요.");
            return null;
        }
        String otherName = localName(compareProperties.get(0), "조건의 tabnit:compareToProperty", item);
        if (otherName == null) {
            return null;
        }
        AttributeDefinition otherAttribute = attributes.get(otherName);
        if (otherAttribute == null) {
            problem(item, "조건의 tabnit:compareToProperty 의 속성 " + otherName + " 이(가) 정의되지 않았습니다. 그 속성을 정의하거나 이름을 고치세요.");
            return null;
        }
        if (otherAttribute.valueFormat() != format) {
            problem(item, "견주는 두 속성의 형식이 다릅니다: " + name + " 은(는) " + shown(format) + ", " + otherName + " 은(는) "
                    + shown(otherAttribute.valueFormat()) + ". 형식이 같은 속성끼리 견주세요.");
            return null;
        }
        if (ordering && format != ValueFormat.INTEGER && format != ValueFormat.DECIMAL && format != ValueFormat.DATE) {
            problem(item, "크기를 견주는 비교는 정수, 소수, 날짜 속성에만 씁니다. 속성 " + name + " 은(는) 그 형식이 아닙니다. "
                    + "tabnit:Equals 나 tabnit:NotEquals 를 쓰세요.");
            return null;
        }
        return subject == null ? null
                : new RuleCondition(subject, null, name, operator, List.of(), RuleCompareTo.ATTRIBUTE, compareSubject, otherName);
    }

    private RuleCondition typeCondition(RuleSubject subject, List<Node> types, List<Node> properties,
            List<Node> operators, List<Node> values, String item) {
        if (!properties.isEmpty() || !operators.isEmpty() || !values.isEmpty()) {
            problem(item, "유형을 보는 조건(tabnit:typeIs)에는 tabnit:property, tabnit:operator, tabnit:value 를 함께 적지 않습니다. "
                    + "속성 값을 보는 조건은 따로 적으세요.");
            return null;
        }
        if (types.size() != 1) {
            problem(item, "조건의 tabnit:typeIs 는 하나만 적습니다 (지금 " + types.size() + "개).");
            return null;
        }
        String type = localName(types.get(0), "조건의 tabnit:typeIs", item);
        if (type == null) {
            return null;
        }
        if (!entityTypes.containsKey(type)) {
            problem(item, "조건의 tabnit:typeIs 의 개체 유형 " + type + " 이(가) 정의되지 않았습니다. 그 유형을 정의하거나 이름을 고치세요.");
            return null;
        }
        return subject == null ? null : new RuleCondition(subject, type, null, null, List.of());
    }

    private RuleCondition attributeCondition(RuleSubject subject, List<Node> properties, List<Node> operators,
            List<Node> values, String item) {
        if (properties.size() != 1) {
            problem(item, "조건의 tabnit:property 는 반드시 하나 적습니다 (지금 " + properties.size() + "개).");
            return null;
        }
        String name = localName(properties.get(0), "조건의 tabnit:property", item);
        if (name == null) {
            return null;
        }
        AttributeDefinition attribute = attributes.get(name);
        if (attribute == null) {
            problem(item, "조건의 tabnit:property 의 속성 " + name + " 이(가) 정의되지 않았습니다. 그 속성을 정의하거나 이름을 고치세요.");
            return null;
        }
        if (operators.size() != 1) {
            problem(item, "조건의 tabnit:operator 는 반드시 하나 적습니다 (속성 " + name + ", 지금 " + operators.size() + "개).");
            return null;
        }
        RuleOperator operator = operator(operators.get(0));
        if (operator == null) {
            problem(item, "조건의 tabnit:operator 의 값 " + PackReader.show(operators.get(0)) + " 을(를) 모릅니다 (속성 " + name
                    + "). tabnit:Equals, tabnit:NotEquals, tabnit:GreaterThan, tabnit:GreaterThanOrEqual, tabnit:LessThan, "
                    + "tabnit:LessThanOrEqual, tabnit:In, tabnit:HasValue, tabnit:HasNoValue 가운데서 적으세요.");
            return null;
        }
        ValueFormat format = attribute.valueFormat();
        boolean ordering = operator == RuleOperator.GREATER_THAN || operator == RuleOperator.GREATER_THAN_OR_EQUAL
                || operator == RuleOperator.LESS_THAN || operator == RuleOperator.LESS_THAN_OR_EQUAL;
        if (ordering && format != ValueFormat.INTEGER && format != ValueFormat.DECIMAL && format != ValueFormat.DATE) {
            problem(item, "크기를 견주는 비교는 정수, 소수, 날짜 속성에만 씁니다. 속성 " + name + " 은(는) 그 형식이 아닙니다. "
                    + "tabnit:Equals 나 tabnit:In 을 쓰세요.");
            return null;
        }
        boolean none = operator == RuleOperator.HAS_VALUE || operator == RuleOperator.HAS_NO_VALUE;
        if (none && !values.isEmpty()) {
            problem(item, "값이 있는지를 보는 비교에는 tabnit:value 를 적지 않습니다 (속성 " + name + "). 빼세요.");
            return null;
        }
        if (!none && values.isEmpty()) {
            problem(item, "조건의 tabnit:value 가 없습니다 (속성 " + name + "). 견줄 값을 적으세요.");
            return null;
        }
        if (!none && operator != RuleOperator.IN && values.size() != 1) {
            problem(item, "조건의 tabnit:value 는 하나만 적습니다 (속성 " + name + ", 지금 " + values.size()
                    + "개). 여러 값 가운데 하나인지를 보려면 tabnit:In 을 쓰세요.");
            return null;
        }
        TreeSet<String> canonical = new TreeSet<>(PackOrder.STRINGS);
        TreeSet<String> wrong = new TreeSet<>(PackOrder.STRINGS);
        for (Node value : values) {
            String read = canonical(value, format);
            if (read == null) {
                wrong.add(PackReader.show(value));
                // 값의 자리에 안쪽 정의를 적었으면 그 안쪽은 따로 알리지 않는다.
                if (value.isBlank()) {
                    discard(value);
                }
            }
            else {
                canonical.add(read);
            }
        }
        if (!wrong.isEmpty()) {
            problem(item, "조건의 tabnit:value " + String.join(", ", wrong) + " 이(가) 속성 " + name + " 의 형식(" + shown(format)
                    + ")과 맞지 않습니다. " + hint(format));
            return null;
        }
        return subject == null ? null : new RuleCondition(subject, null, name, operator, List.copyOf(canonical));
    }

    private static RuleOperator operator(Node node) {
        if (!node.isURI() || !node.getURI().startsWith(V)) {
            return null;
        }
        return switch (node.getURI().substring(V.length())) {
            case "Equals" -> RuleOperator.EQUALS;
            case "NotEquals" -> RuleOperator.NOT_EQUALS;
            case "GreaterThan" -> RuleOperator.GREATER_THAN;
            case "GreaterThanOrEqual" -> RuleOperator.GREATER_THAN_OR_EQUAL;
            case "LessThan" -> RuleOperator.LESS_THAN;
            case "LessThanOrEqual" -> RuleOperator.LESS_THAN_OR_EQUAL;
            case "In" -> RuleOperator.IN;
            case "HasValue" -> RuleOperator.HAS_VALUE;
            case "HasNoValue" -> RuleOperator.HAS_NO_VALUE;
            default -> null;
        };
    }

    /**
     * 값을 속성의 형식에 맞는 정해진 표기로 읽는다. 저장된 속성 값과 같은 표기다 (D6 7절 "값을 읽는 법", D2 AD-176).
     *
     * @return 정해진 표기. 형식과 맞지 않으면 null
     */
    private static String canonical(Node node, ValueFormat format) {
        if (!node.isLiteral()) {
            return null;
        }
        String type = node.getLiteralDatatypeURI();
        String text = node.getLiteralLexicalForm();
        try {
            return switch (format) {
                case STRING -> (XSD + "string").equals(type) && !text.isEmpty() && text.indexOf('\u0000') < 0 ? text : null;
                case INTEGER -> (XSD + "integer").equals(type) ? new BigInteger(unsigned(text)).toString() : null;
                case DECIMAL -> {
                    if (!(XSD + "decimal").equals(type) && !(XSD + "integer").equals(type)) {
                        yield null;
                    }
                    BigDecimal value = new BigDecimal(unsigned(text));
                    yield value.signum() == 0 ? "0" : value.stripTrailingZeros().toPlainString();
                }
                case DATE -> {
                    if (!(XSD + "date").equals(type)) {
                        yield null;
                    }
                    LocalDate date = LocalDate.parse(text, DATE);
                    yield date.getYear() < 1 || date.getYear() > 9999 ? null : date.toString();
                }
                case BOOLEAN -> (XSD + "boolean").equals(type) && (text.equals("true") || text.equals("false")) ? text
                        : null;
            };
        }
        catch (NumberFormatException | DateTimeParseException e) {
            return null;
        }
    }

    /** 더하기 부호를 뗀다. 지수 표기와 숫자가 아닌 글자는 받지 않는다. */
    private static String unsigned(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean sign = (c == '+' || c == '-') && i == 0;
            if (!sign && c != '.' && (c < '0' || c > '9')) {
                throw new NumberFormatException(text);
            }
        }
        return text.startsWith("+") ? text.substring(1) : text;
    }

    private static String shown(ValueFormat format) {
        return switch (format) {
            case STRING -> "글자";
            case INTEGER -> "정수";
            case DECIMAL -> "소수";
            case DATE -> "날짜";
            case BOOLEAN -> "참·거짓";
        };
    }

    private static String hint(ValueFormat format) {
        return switch (format) {
            case STRING -> "따옴표로 감싼 비어 있지 않은 글자를 적으세요.";
            case INTEGER -> "따옴표 없이 정수를 적으세요 (예: 10).";
            case DECIMAL -> "따옴표 없이 수를 적으세요 (예: 0.5). 지수 표기는 받지 않습니다.";
            case DATE -> "\"2026-03-01\"^^xsd:date 의 꼴로 적으세요.";
            case BOOLEAN -> "따옴표 없이 true 나 false 를 적으세요.";
        };
    }

    // ── 값 읽기 ─────────────────────────────────────────────────

    /** 변동 대상인가 영향 대상인가를 읽는다. 반드시 하나다. */
    /**
     * 대상을 가리키는 값을 읽는다.
     *
     * @param allowLinked 이어진 대상(tabnit:LinkedTarget)도 받는가. 조건이 보는 것에만 받는다
     */
    private RuleSubject subject(Block block, String predicate, String shown, String item, boolean allowLinked) {
        List<Node> nodes = block.take(predicate);
        String choices = allowLinked ? "tabnit:ChangeTarget, tabnit:ImpactTarget, tabnit:LinkedTarget 가운데 하나를"
                : "tabnit:ChangeTarget 또는 tabnit:ImpactTarget 을";
        if (nodes.size() != 1) {
            problem(item, shown + " 은(는) 반드시 하나 적습니다 (지금 " + nodes.size() + "개). " + choices + " 적으세요.");
            return null;
        }
        if (allowLinked && isUri(nodes.get(0), V + "LinkedTarget")) {
            return RuleSubject.LINKED_TARGET;
        }
        if (isUri(nodes.get(0), V + "ChangeTarget")) {
            return RuleSubject.CHANGE_TARGET;
        }
        if (isUri(nodes.get(0), V + "ImpactTarget")) {
            return RuleSubject.IMPACT_TARGET;
        }
        problem(item, shown + " 의 값 " + PackReader.show(nodes.get(0)) + " 을(를) 모릅니다. " + choices + " 적으세요.");
        return null;
    }

    /** 두 유형 모두에 해당하는 유형이 하나는 있는가 (같은 유형, 위아래인 유형, 둘 모두의 하위인 유형이 있는 경우). */
    private boolean compatible(String one, String other) {
        for (String type : entityTypes.keySet()) {
            if (PackReader.isSameOrAncestor(one, type, entityTypes) && PackReader.isSameOrAncestor(other, type, entityTypes)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 이어진 대상을 보는 조건을 확인한다 (D2 AD-338). 규칙의 대상이 그 관계의 한쪽 끝일 수 있어야 하고, 조건이 보는 유형과
     * 속성은 반대쪽 끝에 있을 수 있는 것이어야 한다. 아니면 규칙이 조용히 아무 데도 걸리지 않는다 (D2 AD-223 과 같은 뜻).
     */
    private void checkLinked(String item, String targetType, Set<RuleCondition> conditions) {
        for (RuleCondition condition : conditions) {
            if (condition.subject() != RuleSubject.LINKED_TARGET) {
                continue;
            }
            RelationTypeDefinition relation = relationTypes.get(condition.linkedBy());
            TreeSet<String> otherEnds = new TreeSet<>(PackOrder.STRINGS);
            if (compatible(targetType, relation.sourceType())) {
                otherEnds.add(relation.targetType());
            }
            if (compatible(targetType, relation.targetType())) {
                otherEnds.add(relation.sourceType());
            }
            if (otherEnds.isEmpty()) {
                problem(item, "조건의 tabnit:linkedBy 의 관계 유형 " + relation.name() + " 은(는) " + relation.sourceType() + " 와(과) "
                        + relation.targetType() + " 를 잇습니다. 이 규칙의 대상 유형 " + targetType
                        + " 은(는) 어느 쪽도 아니라 이어진 대상이 있을 수 없습니다. 대상 유형에 닿는 관계 유형을 적으세요.");
                continue;
            }
            String shownEnds = String.join(", ", otherEnds);
            if (condition.typeIs() != null && otherEnds.stream().noneMatch(end -> compatible(end, condition.typeIs()))) {
                problem(item, "조건의 tabnit:typeIs 의 유형 " + condition.typeIs() + " 은(는) 관계 유형 " + relation.name()
                        + " 로 이어진 대상(" + shownEnds + ")의 유형일 수 없습니다. 그 유형이나 그 하위 유형을 적으세요.");
            }
            AttributeDefinition attribute = condition.attributeName() == null ? null : attributes.get(condition.attributeName());
            if (attribute != null && otherEnds.stream().noneMatch(end -> compatible(end, attribute.entityType()))) {
                problem(item, "조건의 속성 " + condition.attributeName() + " 은(는) 유형 " + attribute.entityType() + " 의 속성인데, 관계 유형 "
                        + relation.name() + " 로 이어진 대상은 " + shownEnds + " 입니다. 그 대상에는 이 속성의 값이 있을 수 없습니다. "
                        + "이어진 대상의 속성을 적으세요.");
            }
        }
    }

    /** 이 Pack 의 정의를 가리키는 값 하나를 읽어 이름을 돌려준다. */
    private String name(Block block, String predicate, String shown, String item) {
        List<Node> nodes = block.take(predicate);
        if (nodes.size() != 1) {
            problem(item, shown + " 은(는) 반드시 하나 적습니다 (지금 " + nodes.size() + "개).");
            return null;
        }
        return localName(nodes.get(0), shown, item);
    }

    private String localName(Node node, String shown, String item) {
        if (!node.isURI() || !node.getURI().startsWith(prefix) || node.getURI().length() == prefix.length()) {
            problem(item, shown + " 의 값 " + PackReader.show(node) + " 이(가) 이 Pack 의 정의가 아닙니다. <" + prefix
                    + "이름> 의 꼴로 적으세요.");
            return null;
        }
        return node.getURI().substring(prefix.length());
    }

    /** 비어 있지 않은 글자 값 하나를 읽는다. 없거나, 여럿이거나, 글자가 아니면 문제를 남기고 null. */
    private String text(Block block, String predicate, String shown, String item, boolean required) {
        List<Node> nodes = block.take(predicate);
        if (nodes.isEmpty()) {
            if (required) {
                problem(item, shown + " 이(가) 없습니다. 따옴표로 감싼 글자 하나를 적으세요.");
            }
            return null;
        }
        if (nodes.size() > 1) {
            problem(item, shown + " 은(는) 하나만 적습니다 (지금 " + nodes.size() + "개).");
            return null;
        }
        Node node = nodes.get(0);
        boolean text = node.isLiteral() && (XSD + "string").equals(node.getLiteralDatatypeURI())
                && !node.getLiteralLexicalForm().isEmpty() && node.getLiteralLexicalForm().indexOf('\u0000') < 0;
        if (!text) {
            problem(item, shown + " 은(는) 비어 있지 않은 글자 값이어야 합니다 (지금 " + PackReader.show(node)
                    + "). 따옴표로 감싼 글자를 적으세요. NUL 글자는 쓸 수 없습니다.");
            return null;
        }
        return node.getLiteralLexicalForm();
    }

    /** 정수 값 하나를 읽는다. 없거나, 여럿이거나, 정수가 아니거나, 가장 작은 값보다 작으면 문제를 남기고 null. */
    private Integer integer(Block block, String predicate, String shown, String item, int least, String hint) {
        List<Node> nodes = block.take(predicate);
        if (nodes.size() != 1) {
            problem(item, shown + " 은(는) 반드시 하나 적습니다 (지금 " + nodes.size() + "개). " + hint);
            return null;
        }
        Node node = nodes.get(0);
        if (node.isLiteral() && (XSD + "integer").equals(node.getLiteralDatatypeURI())) {
            try {
                int value = Integer.parseInt(unsigned(node.getLiteralLexicalForm()));
                if (value >= least) {
                    return value;
                }
            }
            catch (NumberFormatException e) {
                // 아래에서 문제로 알린다. 너무 큰 수도 여기로 온다.
            }
        }
        problem(item, shown + " 의 값 " + PackReader.show(node) + " 을(를) 쓸 수 없습니다. " + hint);
        return null;
    }

    /** 없어도 되는 정수 하나. 없으면 null. 틀렸으면 문제를 남기고 null. */
    private Integer optionalInteger(Block block, String predicate, String shown, String item, int least, int most) {
        List<Node> nodes = block.take(predicate);
        if (nodes.isEmpty()) {
            return null;
        }
        String hint = least + " 부터 " + most + " 까지의 정수를 하나 적으세요.";
        if (nodes.size() > 1) {
            problem(item, shown + " 은(는) 하나만 적습니다 (지금 " + nodes.size() + "개). " + hint);
            return null;
        }
        Node node = nodes.get(0);
        if (node.isLiteral() && (XSD + "integer").equals(node.getLiteralDatatypeURI())) {
            try {
                int value = Integer.parseInt(unsigned(node.getLiteralLexicalForm()));
                if (value >= least && value <= most) {
                    return value;
                }
            }
            catch (NumberFormatException e) {
                // 아래에서 문제로 알린다. 너무 큰 수도 여기로 온다.
            }
        }
        problem(item, shown + " 의 값 " + PackReader.show(node) + " 을(를) 쓸 수 없습니다. " + hint);
        return null;
    }

    private Block block(Node node, String shown, String item) {
        if (!node.isBlank() || !bySubject.containsKey(node)) {
            problem(item, shown + " 은(는) [ … ] 로 감싼 안쪽 정의로 적습니다 (지금 " + PackReader.show(node) + ").");
            // 이름 붙은 것을 가리켰으면 그쪽의 문장은 건드리지 않는다. 그것은 따로 읽고 따로 알린다.
            if (node.isBlank()) {
                discard(node);
            }
            return null;
        }
        if (!opened.add(node)) {
            // 어느 쪽을 먼저 읽는지에 결과가 달라지지 않도록, 함께 가리키는 것 자체를 받지 않는다.
            problem(item, "한 안쪽 정의를 두 곳에서 가리킵니다. 안쪽 정의는 쓰는 곳마다 [ … ] 로 따로 적으세요.");
            return null;
        }
        return new Block(node);
    }

    /** 그 값에서 이름 없는 안쪽 정의를 따라 닿는 문장을 모두 읽은 것으로 표시한다. 이미 문제 하나로 알린 것의 안쪽이다. */
    private void discard(Node start) {
        ArrayList<Node> open = new ArrayList<>(List.of(start));
        Set<Node> seen = new HashSet<>();
        while (!open.isEmpty()) {
            Node node = open.remove(open.size() - 1);
            if (node.isLiteral() || !seen.add(node)) {
                continue;
            }
            // 이름 붙은 주어의 문장은 건드리지 않는다. 그것은 따로 읽거나 "D8 에 없는 문장"으로 알린다.
            if (node.isURI() && node != start) {
                continue;
            }
            for (Triple triple : bySubject.getOrDefault(node, List.of())) {
                if (node.isBlank()) {
                    consumed.add(triple);
                }
                if (triple.getObject().isBlank()) {
                    open.add(triple.getObject());
                }
            }
        }
    }

    private static boolean isUri(Node node, String uri) {
        return node.isURI() && node.getURI().equals(uri);
    }

    /** 문제의 항목으로 적을 이름. 이 Pack 의 주소면 그 뒤의 이름, 아니면 주소 그대로. */
    private String itemOf(String uri) {
        return uri.startsWith(prefix) && uri.length() > prefix.length() ? uri.substring(prefix.length()) : uri;
    }

    /** 문제를 알린다. 규칙 번호를 알면 함께 적는다 (D8 2절). */
    private void problem(String item, String message) {
        problems.add(new PackProblem(file, item, ruleNo == null ? message : message + " (규칙 번호 " + ruleNo + ")"));
    }

    /** 주어 하나의 문장들. 읽은 문장을 표시해 두고, 끝에 남은 것을 D8 에 없는 문장으로 알린다. */
    private final class Block {

        private final List<Triple> triples;

        Block(Node subject) {
            this.triples = bySubject.getOrDefault(subject, List.of());
        }

        /** 그 술어의 값들을 돌려주고 읽은 것으로 표시한다. 돌려주는 차례에 결과가 달라지지 않게 쓴다. */
        List<Node> take(String predicate) {
            List<Node> objects = new ArrayList<>();
            for (Triple triple : triples) {
                if (isUri(triple.getPredicate(), predicate)) {
                    consumed.add(triple);
                    objects.add(triple.getObject());
                }
            }
            return objects;
        }

        /** 읽지 않은 문장을 D8 에 없는 문장으로 알린다. */
        void rejectOthers(String item) {
            TreeSet<String> others = new TreeSet<>(PackOrder.STRINGS);
            for (Triple triple : triples) {
                if (consumed.add(triple)) {
                    others.add(PackReader.show(triple.getPredicate()));
                    // 그 문장의 안쪽에 겹쳐 적은 것은 따로 알리지 않는다. 틀린 곳은 이 문장 하나다.
                    if (triple.getObject().isBlank()) {
                        discard(triple.getObject());
                    }
                }
            }
            for (String predicate : others) {
                problem(item, "D8 에 없는 문장입니다: " + predicate + ". 엔진은 이 문장을 읽지 않습니다. 빼세요.");
            }
        }
    }
}
