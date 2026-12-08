package com.altumlab.tabnit.pack;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 규칙의 한국어 DSL (카드 B-39, D2 AD-567 의 (1), D8 의 부록 "한국어 DSL").
 *
 * <p>규칙 하나를 사람이 읽고 쓰는 글로 옮긴다. 한 줄이 한 절이다. 규칙의 폼과 같은 것을 담는다: 쓴 것을 다시 읽으면
 * 같은 규칙이다. 여기서는 글의 모양만 본다: 유형과 속성이 있는지, 값의 형식이 맞는지는 Pack 을 읽는 길이 본다
 * ({@link RuleDrafts#saveRule}).
 *
 * <pre>
 * 규칙 0001 "이름"
 * 우선순위 1
 * 꺼짐
 * 변동 변경, 삭제
 * 입력자료 "guideline"
 * 바뀐속성 속성하나, 속성둘
 * 바뀐관계 관계유형
 * 되풀이 30일 3번
 * 대상 영향대상 유형
 * 만약 변동대상 유형 유형이름
 * 만약 영향대상 속성 >= "0.5"
 * 만약 이어진대상(관계유형) 속성 포함 "가", "나"
 * 만약 영향대상 속성 값없음
 * 만약 영향대상 날짜속성 < 적용일
 * 만약 영향대상 속성 = 변동대상 다른속성
 * 조치 "해야 할 일"
 * 기한 14일
 * 기한 -45일 기준 영향대상 날짜속성
 * 담당 "역할" 범위 속성
 * </pre>
 */
public final class RuleDsl {

    private static final Map<RuleOperator, String> OPERATORS = new java.util.EnumMap<>(RuleOperator.class);

    private static final Map<RuleSubject, String> SUBJECTS = new java.util.EnumMap<>(RuleSubject.class);

    private static final Map<RuleChangeKind, String> KINDS = new java.util.EnumMap<>(RuleChangeKind.class);

    static {
        OPERATORS.put(RuleOperator.EQUALS, "=");
        OPERATORS.put(RuleOperator.NOT_EQUALS, "!=");
        OPERATORS.put(RuleOperator.GREATER_THAN, ">");
        OPERATORS.put(RuleOperator.GREATER_THAN_OR_EQUAL, ">=");
        OPERATORS.put(RuleOperator.LESS_THAN, "<");
        OPERATORS.put(RuleOperator.LESS_THAN_OR_EQUAL, "<=");
        OPERATORS.put(RuleOperator.IN, "포함");
        OPERATORS.put(RuleOperator.HAS_VALUE, "값있음");
        OPERATORS.put(RuleOperator.HAS_NO_VALUE, "값없음");
        SUBJECTS.put(RuleSubject.CHANGE_TARGET, "변동대상");
        SUBJECTS.put(RuleSubject.IMPACT_TARGET, "영향대상");
        SUBJECTS.put(RuleSubject.LINKED_TARGET, "이어진대상");
        KINDS.put(RuleChangeKind.ADDED, "추가");
        KINDS.put(RuleChangeKind.CHANGED, "변경");
        KINDS.put(RuleChangeKind.REMOVED, "삭제");
    }

    private RuleDsl() {
    }

    /** 규칙을 글로 쓴다. 절의 차례는 정해져 있고, 기본값인 절 (우선순위 1 은 적는다. 켜짐, 모든 변동, 기한 0일)은 적지 않는다. */
    public static String write(RuleDefinition rule) {
        List<String> lines = new ArrayList<>();
        lines.add("규칙 " + name(rule.ruleNo()) + " " + quoted(rule.label()));
        lines.add("우선순위 " + rule.priority());
        if (!rule.enabled()) {
            lines.add("꺼짐");
        }
        if (rule.changeKinds().size() < RuleChangeKind.values().length) {
            lines.add("변동 " + String.join(", ", rule.changeKinds().stream().map(KINDS::get).toList()));
        }
        if (!rule.inputSources().isEmpty()) {
            lines.add("입력자료 " + String.join(", ", rule.inputSources().stream().map(RuleDsl::quoted).toList()));
        }
        if (!rule.changedAttributes().isEmpty()) {
            lines.add("바뀐속성 " + String.join(", ", rule.changedAttributes().stream().map(RuleDsl::name).toList()));
        }
        if (!rule.changedRelationTypes().isEmpty()) {
            lines.add("바뀐관계 " + String.join(", ", rule.changedRelationTypes().stream().map(RuleDsl::name).toList()));
        }
        if (rule.limitsRepeats()) {
            lines.add("되풀이 " + rule.repeatWithinDays() + "일 " + rule.repeatAtLeast() + "번");
        }
        lines.add("대상 " + SUBJECTS.get(rule.appliesTo()) + " " + name(rule.targetType()));
        for (RuleCondition condition : rule.conditions()) {
            StringBuilder line = new StringBuilder("만약 ").append(SUBJECTS.get(condition.subject()));
            if (condition.linkedBy() != null) {
                line.append('(').append(name(condition.linkedBy())).append(')');
            }
            if (condition.attributeName() == null) {
                line.append(" 유형 ").append(name(condition.typeIs()));
            }
            else {
                line.append(' ').append(name(condition.attributeName())).append(' ').append(OPERATORS.get(condition.operator()));
                if (condition.compareTo() == RuleCompareTo.EFFECTIVE_DATE) {
                    line.append(" 적용일");
                }
                else if (condition.compareTo() == RuleCompareTo.ATTRIBUTE) {
                    line.append(' ').append(SUBJECTS.get(condition.compareSubject())).append(' ')
                        .append(name(condition.compareAttributeName()));
                }
                else if (!condition.values().isEmpty()) {
                    line.append(' ').append(String.join(", ", condition.values().stream().map(RuleDsl::quoted).toList()));
                }
            }
            lines.add(line.toString());
        }
        lines.add("조치 " + quoted(rule.actionText()));
        if (rule.dueFromSubject() != null) {
            lines.add("기한 " + rule.dueInDays() + "일 기준 " + SUBJECTS.get(rule.dueFromSubject()) + " " + name(rule.dueFromAttribute()));
        }
        else if (rule.dueInDays() != 0) {
            lines.add("기한 " + rule.dueInDays() + "일");
        }
        if (rule.assigneeRole() != null) {
            lines.add("담당 " + quoted(rule.assigneeRole())
                    + (rule.assigneeScopeAttribute() == null ? "" : " 범위 " + name(rule.assigneeScopeAttribute())));
        }
        return String.join("\n", lines) + "\n";
    }

    /**
     * 글을 규칙 하나로 읽는다. 빈 줄과 # 으로 시작하는 줄은 건너뛴다.
     *
     * @throws RuleDslException 글의 모양이 틀렸을 때. 어느 줄이 왜 틀렸는지를 모두 담는다
     */
    public static RuleDefinition parse(String text) {
        java.util.Objects.requireNonNull(text, "규칙의 글은 반드시 있어야 합니다");
        Reading reading = new Reading();
        int number = 0;
        // 줄은 \n, \r\n, \r 로 가른다. 맨 앞의 BOM 은 버린다.
        String body = text.startsWith("\uFEFF") ? text.substring(1) : text;
        for (String raw : body.split("\r\n|\r|\n", -1)) {
            number++;
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            try {
                reading.readLine(new Tokens(line));
            }
            catch (Wrong e) {
                // 문제는 한도까지만 모은다: 틀린 줄이 아주 많은 글의 답이 끝없이 커지지 않는다.
                if (reading.problems.size() < MAX_PROBLEMS) {
                    reading.problems.add(new RuleDslException.Problem(number, e.getMessage()));
                }
                else {
                    reading.dropped++;
                }
            }
        }
        return reading.finish();
    }

    /** 한 번에 알리는 문제의 한도. 넘는 것은 그 수만 알린다. */
    static final int MAX_PROBLEMS = 50;

    /** 글자 코드 순으로 늘어놓고 겹친 것을 뺀다: 규칙의 정의가 담는 차례다. */
    private static List<String> ordered(List<String> items) {
        return List.copyOf(new java.util.TreeSet<>(PackOrder.STRINGS) {
            private static final long serialVersionUID = 1L;
            {
                addAll(items);
            }
        });
    }

    /** 글의 한 줄이 틀렸다. 줄 번호는 부르는 쪽이 붙인다. */
    private static final class Wrong extends RuntimeException {

        private static final long serialVersionUID = 1L;

        Wrong(String message) {
            super(message);
        }
    }

    /** 읽어 가며 모은 것. */
    private static final class Reading {

        final List<RuleDslException.Problem> problems = new ArrayList<>();

        final EnumSet<Seen> seen = EnumSet.noneOf(Seen.class);

        int dropped;

        String ruleNo;

        String label;

        int priority = 1;

        boolean enabled = true;

        List<RuleChangeKind> kinds = List.of(RuleChangeKind.values());

        List<String> inputSources = List.of();

        List<String> changedAttributes = List.of();

        List<String> changedRelationTypes = List.of();

        RuleSubject appliesTo;

        String targetType;

        final List<RuleCondition> conditions = new ArrayList<>();

        String actionText;

        int dueInDays;

        RuleSubject dueFromSubject;

        String dueFromAttribute;

        String assigneeRole;

        String assigneeScope;

        Integer repeatWithinDays;

        Integer repeatAtLeast;

        void readLine(Tokens tokens) {
            String word = tokens.word("절의 이름");
            switch (word) {
                case "규칙" -> {
                    once(Seen.RULE, "규칙");
                    ruleNo = tokens.name("규칙 번호");
                    label = tokens.quoted("규칙의 이름");
                }
                case "우선순위" -> {
                    once(Seen.PRIORITY, "우선순위");
                    priority = tokens.integer("우선순위");
                }
                // 켜고 끈 것은 한 번만 적는다: 꺼짐 뒤에 켜짐을 적어 뒤의 것이 말없이 이기지 않게 한다 (D8 부록).
                case "꺼짐" -> {
                    once(Seen.ENABLED, "꺼짐·켜짐");
                    enabled = false;
                }
                case "켜짐" -> {
                    once(Seen.ENABLED, "꺼짐·켜짐");
                    enabled = true;
                }
                case "변동" -> {
                    once(Seen.KINDS, "변동");
                    List<RuleChangeKind> read = new ArrayList<>();
                    for (String name : tokens.names("변동의 종류")) {
                        read.add(keyOf(KINDS, name, "변동의 종류"));
                    }
                    kinds = read.stream().distinct().sorted().toList();
                }
                case "입력자료" -> {
                    once(Seen.SOURCES, "입력자료");
                    inputSources = ordered(tokens.quotedList("입력 자료"));
                }
                case "바뀐속성" -> {
                    once(Seen.CHANGED_ATTRIBUTES, "바뀐속성");
                    changedAttributes = ordered(tokens.names("바뀐 속성"));
                }
                case "바뀐관계" -> {
                    once(Seen.CHANGED_RELATIONS, "바뀐관계");
                    changedRelationTypes = ordered(tokens.names("바뀐 관계 유형"));
                }
                case "되풀이" -> {
                    once(Seen.REPEAT, "되풀이");
                    String days = tokens.word("창의 길이");
                    String times = tokens.word("변동의 수");
                    if (!days.matches("[0-9]{1,9}일") || !times.matches("[0-9]{1,9}번")) {
                        throw new Wrong("되풀이는 \"되풀이 30일 3번\" 처럼 창의 길이에 \"일\", 변동의 수에 \"번\"을 붙여 적으세요.");
                    }
                    repeatWithinDays = Integer.parseInt(days.substring(0, days.length() - 1));
                    repeatAtLeast = Integer.parseInt(times.substring(0, times.length() - 1));
                    if (repeatWithinDays > RuleDefinition.MAX_REPEAT_WITHIN_DAYS || repeatAtLeast < RuleDefinition.MIN_REPEAT_AT_LEAST
                            || repeatAtLeast > RuleDefinition.MAX_REPEAT_AT_LEAST) {
                        throw new Wrong("되풀이의 창은 0 부터 " + RuleDefinition.MAX_REPEAT_WITHIN_DAYS + "일, 수는 "
                                + RuleDefinition.MIN_REPEAT_AT_LEAST + " 부터 " + RuleDefinition.MAX_REPEAT_AT_LEAST + "번까지 적습니다.");
                    }
                }
                case "대상" -> {
                    once(Seen.TARGET, "대상");
                    appliesTo = keyOf(SUBJECTS, tokens.word("조치의 대상"), "조치의 대상");
                    if (appliesTo == RuleSubject.LINKED_TARGET) {
                        throw new Wrong("조치의 대상은 변동대상이나 영향대상입니다.");
                    }
                    targetType = tokens.name("대상의 유형");
                }
                case "만약" -> conditions.add(condition(tokens));
                case "조치" -> {
                    once(Seen.ACTION, "조치");
                    actionText = tokens.quoted("해야 할 일");
                }
                case "기한" -> {
                    once(Seen.DUE, "기한");
                    String days = tokens.word("기한의 일수");
                    if (!days.matches("-?[0-9]{1,9}일")) {
                        throw new Wrong("기한은 \"14일\" 처럼 일수에 \"일\"을 붙여 적으세요. 받은 것: " + days);
                    }
                    dueInDays = Integer.parseInt(days.substring(0, days.length() - 1));
                    if (tokens.more()) {
                        tokens.expect("기준");
                        dueFromSubject = keyOf(SUBJECTS, tokens.word("기한을 세는 대상"), "기한을 세는 대상");
                        dueFromAttribute = tokens.name("기한을 세는 날짜 속성");
                    }
                }
                case "담당" -> {
                    once(Seen.ASSIGNEE, "담당");
                    assigneeRole = tokens.quoted("담당자를 정하는 역할");
                    if (tokens.more()) {
                        tokens.expect("범위");
                        assigneeScope = tokens.name("범위를 견줄 속성");
                    }
                }
                default -> throw new Wrong("모르는 절입니다: " + word + ". 쓸 수 있는 절: 규칙, 우선순위, 꺼짐, 켜짐, 변동, 입력자료, 바뀐속성,"
                        + " 바뀐관계, 되풀이, 대상, 만약, 조치, 기한, 담당.");
            }
            tokens.end();
        }

        private RuleCondition condition(Tokens tokens) {
            RuleSubject subject = keyOf(SUBJECTS, tokens.word("조건의 대상"), "조건의 대상");
            String linkedBy = null;
            if (subject == RuleSubject.LINKED_TARGET) {
                tokens.expect("(");
                linkedBy = tokens.name("이어진 관계 유형");
                tokens.expect(")");
            }
            if (tokens.peekIs("유형")) {
                tokens.expect("유형");
                return new RuleCondition(subject, tokens.name("유형"), null, null, List.of(), RuleCompareTo.VALUE, null, null,
                        linkedBy);
            }
            String attribute = tokens.name("속성");
            RuleOperator operator = keyOf(OPERATORS, tokens.word("비교"), "비교");
            if (operator == RuleOperator.HAS_VALUE || operator == RuleOperator.HAS_NO_VALUE) {
                return new RuleCondition(subject, null, attribute, operator, List.of(), RuleCompareTo.VALUE, null, null, linkedBy);
            }
            if (tokens.peekIs("적용일")) {
                tokens.expect("적용일");
                return new RuleCondition(subject, null, attribute, operator, List.of(), RuleCompareTo.EFFECTIVE_DATE, null, null,
                        linkedBy);
            }
            if (!tokens.peekQuoted()) {
                RuleSubject other = keyOf(SUBJECTS, tokens.word("견줄 대상"), "견줄 값 (따옴표로 감싼 글자), 적용일, 견줄 대상");
                return new RuleCondition(subject, null, attribute, operator, List.of(), RuleCompareTo.ATTRIBUTE, other,
                        tokens.name("견줄 속성"), linkedBy);
            }
            List<String> values = ordered(tokens.quotedList("견줄 값"));
            if (operator != RuleOperator.IN && values.size() != 1) {
                throw new Wrong("견줄 값은 하나만 적습니다. 여러 값 가운데 하나인지를 보려면 \"포함\" 을 쓰세요.");
            }
            return new RuleCondition(subject, null, attribute, operator, values, RuleCompareTo.VALUE, null, null, linkedBy);
        }

        private void once(Seen part, String shown) {
            if (!seen.add(part)) {
                throw new Wrong("\"" + shown + "\" 절이 두 번 나옵니다. 글 하나에는 규칙 하나를 적고, 이 절은 한 번만 적으세요.");
            }
        }

        RuleDefinition finish() {
            List<String> missing = new ArrayList<>();
            if (!seen.contains(Seen.RULE)) {
                missing.add("규칙 (번호와 이름)");
            }
            if (!seen.contains(Seen.TARGET)) {
                missing.add("대상 (조치의 대상과 유형)");
            }
            if (!seen.contains(Seen.ACTION)) {
                missing.add("조치 (해야 할 일)");
            }
            if (!missing.isEmpty()) {
                problems.add(new RuleDslException.Problem(0, "반드시 있어야 하는 절이 없습니다: " + String.join(", ", missing) + "."));
            }
            if (dropped > 0) {
                problems.add(new RuleDslException.Problem(0, "문제가 더 있습니다: 그 밖에 " + dropped + "건. 위의 것을 고친 뒤 다시 읽으세요."));
            }
            if (!problems.isEmpty()) {
                throw new RuleDslException(problems);
            }
            return new RuleDefinition(ruleNo, label, priority, kinds, appliesTo, targetType, conditions, actionText, dueInDays,
                    inputSources, changedAttributes, changedRelationTypes, dueFromSubject, dueFromAttribute, enabled, assigneeRole,
                    assigneeScope, repeatWithinDays, repeatAtLeast);
        }
    }

    private enum Seen {
        RULE, PRIORITY, ENABLED, KINDS, SOURCES, CHANGED_ATTRIBUTES, CHANGED_RELATIONS, REPEAT, TARGET, ACTION, DUE, ASSIGNEE
    }

    private static <K> K keyOf(Map<K, String> words, String word, String shown) {
        for (Map.Entry<K, String> entry : words.entrySet()) {
            if (entry.getValue().equals(word)) {
                return entry.getKey();
            }
        }
        throw new Wrong(shown + "의 자리에 모르는 낱말이 있습니다: " + word + ". 쓸 수 있는 낱말: " + String.join(", ", words.values()) + ".");
    }

    /** 한 줄을 낱말로 가른 것: 따옴표로 감싼 글자, 쉼표와 괄호, 그 밖의 낱말. */
    private static final class Tokens {

        private record Token(String text, boolean quoted) {
        }

        private final List<Token> tokens = new ArrayList<>();

        private int at;

        Tokens(String line) {
            int i = 0;
            while (i < line.length()) {
                char c = line.charAt(i);
                if (Character.isWhitespace(c)) {
                    i++;
                }
                else if (c == ',' || c == '(' || c == ')') {
                    tokens.add(new Token(String.valueOf(c), false));
                    i++;
                }
                else if (c == '"') {
                    StringBuilder text = new StringBuilder();
                    i++;
                    boolean closed = false;
                    while (i < line.length()) {
                        char d = line.charAt(i++);
                        if (d == '"') {
                            closed = true;
                            break;
                        }
                        if (d == '\\' && i < line.length()) {
                            char e = line.charAt(i++);
                            text.append(e == 'n' ? '\n' : e == 't' ? '\t' : e == 'r' ? '\r' : e);
                        }
                        else {
                            text.append(d);
                        }
                    }
                    if (!closed) {
                        throw new Wrong("따옴표가 닫히지 않았습니다. 글자를 큰따옴표로 감싸세요 (글자 안의 큰따옴표는 \\\" 로 적습니다).");
                    }
                    tokens.add(new Token(text.toString(), true));
                }
                else {
                    int start = i;
                    while (i < line.length() && !Character.isWhitespace(line.charAt(i)) && ",()\"".indexOf(line.charAt(i)) < 0) {
                        i++;
                    }
                    tokens.add(new Token(line.substring(start, i), false));
                }
            }
        }

        boolean more() {
            return at < tokens.size();
        }

        boolean peekIs(String word) {
            return more() && !tokens.get(at).quoted() && tokens.get(at).text().equals(word);
        }

        boolean peekQuoted() {
            return more() && tokens.get(at).quoted();
        }

        private Token next(String shown) {
            if (!more()) {
                throw new Wrong(shown + "이(가) 없습니다. 줄이 끝났습니다.");
            }
            return tokens.get(at++);
        }

        /** 따옴표 없는 낱말. */
        String word(String shown) {
            Token token = next(shown);
            if (token.quoted()) {
                throw new Wrong(shown + "의 자리에는 따옴표 없이 적습니다. 받은 것: \"" + token.text() + "\"");
            }
            return token.text();
        }

        /** 이름: 따옴표 없는 낱말이거나 (빈칸이나 쉼표가 든 이름이면) 따옴표로 감싼 글자. */
        String name(String shown) {
            Token token = next(shown);
            if (token.text().isEmpty() || (!token.quoted() && ",()".contains(token.text()))) {
                throw new Wrong(shown + "의 자리에 이름이 없습니다.");
            }
            return token.text();
        }

        String quoted(String shown) {
            Token token = next(shown);
            if (!token.quoted() || token.text().isEmpty()) {
                throw new Wrong(shown + "은(는) 큰따옴표로 감싼, 비어 있지 않은 글자로 적으세요. 받은 것: " + token.text());
            }
            return token.text();
        }

        int integer(String shown) {
            String word = word(shown);
            if (!word.matches("-?[0-9]{1,9}")) {
                throw new Wrong(shown + "은(는) 정수로 적으세요. 받은 것: " + word);
            }
            return Integer.parseInt(word);
        }

        void expect(String word) {
            Token token = next("\"" + word + "\"");
            if (token.quoted() || !token.text().equals(word)) {
                throw new Wrong("\"" + word + "\" 이(가) 와야 하는 자리에 다른 것이 있습니다: " + token.text());
            }
        }

        List<String> names(String shown) {
            List<String> names = new ArrayList<>();
            names.add(name(shown));
            while (peekIs(",")) {
                at++;
                names.add(name(shown));
            }
            return names;
        }

        List<String> quotedList(String shown) {
            List<String> values = new ArrayList<>();
            values.add(quoted(shown));
            while (peekIs(",")) {
                at++;
                values.add(quoted(shown));
            }
            return values;
        }

        void end() {
            if (more()) {
                throw new Wrong("줄의 끝에 남는 것이 있습니다: " + tokens.get(at).text() + ". 한 줄에는 절 하나만 적으세요.");
            }
        }
    }

    /** 따옴표로 감싼 글자. 한 줄에 들어가게 줄바꿈을 \\n 으로 적는다. */
    private static String quoted(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c);
            }
        }
        return out.append('"').toString();
    }

    /** 이름. 빈칸, 쉼표, 괄호, 따옴표, 역슬래시가 없고 절의 낱말과 헷갈리지 않으면 그대로, 아니면 따옴표로 감싼다. */
    private static String name(String value) {
        boolean plain = !value.isEmpty() && !RESERVED.containsKey(value);
        for (int i = 0; plain && i < value.length(); i++) {
            char c = value.charAt(i);
            plain = !Character.isWhitespace(c) && ",()\"\\#".indexOf(c) < 0;
        }
        return plain ? value : quoted(value);
    }

    /** 이름의 자리에서 다른 뜻으로 읽힐 수 있는 낱말. 이런 이름은 따옴표로 감싸 쓴다. */
    private static final Map<String, Boolean> RESERVED = new TreeMap<>(Map.of("유형", true, "적용일", true, "변동대상", true, "영향대상",
            true, "이어진대상", true));
}
