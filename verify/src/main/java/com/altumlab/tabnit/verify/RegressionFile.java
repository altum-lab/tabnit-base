package com.altumlab.tabnit.verify;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.resolver.Resolver;

/**
 * 회귀 질문의 파일을 쓴다 (D4 3절 "회귀 질문"). 두는 곳은 Pack 의 {@code questions/regression/} 이고, 짝이 되는 질문 파일과
 * 같은 이름이다. 읽는 것은 {@link QuestionFile#readRegression} 이 한다.
 *
 * <p>같은 질문이면 늘 같은 글이 나온다: 차례는 준 그대로이고 지금 시각을 적지 않는다.
 */
final class RegressionFile {

    /** 고정한 회귀 질문의 번호의 꼴. */
    private static final Pattern FIXED_ID = Pattern.compile("R-([0-9]{1,9})");

    /** 파일의 글의 한도. 읽는 쪽 (SnakeYAML 의 기본 한도 3MiB)보다 작게 둔다. */
    static final int MAX_CHARS = 3_000_000;

    private static final String HEADER = """
            # 회귀 질문 (D4 3절 "회귀 질문"). "달라지지 않았는가"를 본다: 정답의 자리 (expect)는 고정할 때 엔진이 낸 답이다.
            # 대표가 확정한 정답이 아니다. 검증 질문의 수에 넣지 않는다.
            # 손으로 고치지 않는다. 뜻한 변경으로 답이 달라졌으면 bash verify/regression-fix.sh <Pack> --again 으로 다시 고정하고,
            # 달라진 것을 변경 검토에서 본다. 질문을 빼려면 그 항목을 지운다.
            """;

    private RegressionFile() {
    }

    /** 물음에 기준을 붙인다. 이미 있던 기준은 바뀐다. */
    static QuestionFile.Question withExpect(QuestionFile.Question question, Map<String, Object> expect) {
        Map<String, Object> body = new LinkedHashMap<>(question.body());
        body.remove("expect");
        body.put("expect", expect);
        return new QuestionFile.Question(question.id(), question.kind(), question.title(), body);
    }

    /**
     * 파일의 글.
     *
     * @param questions 적을 질문. 준 차례 그대로 적는다
     */
    static String write(String scenarioId, List<QuestionFile.Question> questions) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("scenario", scenarioId);
        List<Object> items = new ArrayList<>();
        for (QuestionFile.Question question : questions) {
            items.add(texts(question.body()));
        }
        root.put("questions", items);
        String text = HEADER + "\n" + yaml().dump(root);
        if (text.length() > MAX_CHARS) {
            // 읽는 쪽에 크기의 한도가 있다: 넘는 파일을 쓰면 그 뒤로는 돌리지도 고정하지도 못한다.
            throw new QuestionFileException("시나리오 " + scenarioId + " 의 회귀 질문의 파일이 너무 큽니다 (" + text.length() + "자, 한도 "
                    + MAX_CHARS + "자). 쓰지 않았습니다. 질문의 수를 줄이세요: 후보에서 답이 긴 질문의 항목을 지우거나 고정해 둔 질문을 지웁니다.");
        }
        return text;
    }

    /**
     * 이 질문을 파일에 적으면 다시 읽었을 때 같은 값이 되는가. 제어 글자 따위는 다른 모양으로 적히거나 다른 글자로 읽힌다:
     * 그런 것을 기준으로 두면 엔진의 답이 그대로여도 늘 달라졌다고 나온다.
     */
    static boolean writable(QuestionFile.Question question) {
        Object body = texts(question.body());
        try {
            Yaml yaml = yaml();
            return body.equals(yaml.load(yaml.dump(body)));
        }
        catch (YAMLException e) {
            // 쓸 수 없는 글자다 (짝 없는 서러게이트 따위).
            return false;
        }
    }

    /**
     * 고정해 둔 질문에 새 질문을 더한다. 고정해 둔 것은 그대로 둔다. 새 질문에는 번호를 이어 매긴다 (R-0001 부터). 이미 있는
     * 것과 같은 물음은 더하지 않는다.
     *
     * @param existing 고정해 둔 질문. 파일에 적힌 차례
     * @param added 새로 고정할 질문. 기준이 붙어 있다
     */
    static List<QuestionFile.Question> merge(List<QuestionFile.Question> existing, List<QuestionFile.Question> added) {
        List<QuestionFile.Question> merged = new ArrayList<>(existing);
        Set<String> asked = new LinkedHashSet<>();
        int last = 0;
        for (QuestionFile.Question question : existing) {
            asked.add(RegressionProposals.key(question));
            Matcher matcher = FIXED_ID.matcher(question.id());
            if (matcher.matches()) {
                last = Math.max(last, Integer.parseInt(matcher.group(1)));
            }
        }
        for (QuestionFile.Question question : added) {
            if (!asked.add(RegressionProposals.key(question))) {
                continue;
            }
            String id = String.format(java.util.Locale.ROOT, "R-%04d", ++last);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("id", id);
            question.body().forEach((key, value) -> {
                if (!key.equals("id")) {
                    body.put(key, value);
                }
            });
            merged.add(new QuestionFile.Question(id, question.kind(), question.title(), body));
        }
        return merged;
    }

    /** 낱값을 글자로 바꾼다 (비어 있음은 그대로). 읽을 때 모든 값이 글자로 읽히므로 (D4 3절), 다시 써도 같은 글이 되게 한다. */
    private static Object texts(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> result.put(String.valueOf(key), texts(item)));
            return result;
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>();
            for (Object item : list) {
                result.add(texts(item));
            }
            return result;
        }
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 쓰는 YAML. 질문 파일을 읽는 쪽과 같은 규칙이다 (D4 3절: 값은 적힌 글자 그대로 읽고 비어 있음만 따로 본다): 그래서 007,
     * yes, 2026-01-01 은 따옴표 없이 적어도 그 글자로 읽히고, 비어 있음으로 읽힐 글자 (null, ~)만 따옴표로 감싼다.
     */
    private static Yaml yaml() {
        LoaderOptions loading = new LoaderOptions();
        DumperOptions dumping = new DumperOptions();
        dumping.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        dumping.setWidth(4096);
        dumping.setSplitLines(false);
        dumping.setLineBreak(DumperOptions.LineBreak.UNIX);
        return new Yaml(new SafeConstructor(loading), new Representer(dumping), dumping, loading, new Resolver() {
            @Override
            protected void addImplicitResolvers() {
                addImplicitResolver(Tag.NULL, NULL, "~nN\0");
                addImplicitResolver(Tag.NULL, EMPTY, null);
            }
        });
    }
}
