package com.altumlab.tabnit.verify;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 회귀 질문의 제안 (기능 7-7, D4 3절 "회귀 질문"): 모델에게 줄 글을 만들고, 모델의 답에서 물을 수 있는 것만 남긴다.
 *
 * <p><b>모델이 하는 일은 고르는 것뿐이다</b>: 실행기가 정한 종류마다 그 대상 (개체, 날짜, 단계, 변동)을 고른다
 * (종류는 실행기가 정해 하나씩 청한다: {@link #plan}. 제목도 실행기가 만든다: {@link #title}). 답은 모델이 내지 않는다: 엔진이 낸다 ({@link RegressionAnswers}). 모델이 고른 것이 물을 수 있는 것의 목록
 * ({@link RegressionCatalog})에 없으면 버리고, 버린 수를 까닭마다 센다. 조용히 버리지 않는다.
 *
 * <p>이 클래스에는 Pack 의 이름이나 값이 없다.
 */
final class RegressionProposals {

    /** 제목의 길이의 한도 (글자). */
    static final int MAX_TITLE = 120;

    /** 관계 지도의 깊이로 받는 가장 큰 값. */
    static final int MAX_DEPTH = 3;

    /**
     * 모델에 보내는 개체와 변동의 수의 한도. 넘으면 목록에서 고르게 뽑아 이만큼만 보내고 (앞에서 자르지 않는다: 뒤에 모인
     * 유형이 빠진다), 보내지 않은 수를 알린다. 작은 모델의 문맥의 한도 (수천 토큰)에 들어가게 잡은 값이다.
     */
    static final int MAX_LISTED = 100;

    /** 한도를 넘는 목록에서 고르게 뽑는다. 같은 목록이면 늘 같은 것을 뽑는다. 차례는 그대로다. */
    static <T> List<T> spread(List<T> list) {
        if (list.size() <= MAX_LISTED) {
            return list;
        }
        List<T> picked = new ArrayList<>();
        for (int i = 0; i < MAX_LISTED; i++) {
            picked.add(list.get((int) ((long) i * list.size() / MAX_LISTED)));
        }
        return picked;
    }

    /** 질문의 종류. 청하는 차례다. */
    static final List<String> KINDS = List.of(Evaluator.RELATIONS, Evaluator.ATTRIBUTE_VALUES, Evaluator.RELATION_MAP,
            Evaluator.CHANGES, Evaluator.IMPACT, Evaluator.ACTIONS);

    private static final ObjectMapper JSON = new ObjectMapper();

    private RegressionProposals() {
    }

    /** 모델의 답을 질문의 목록으로 읽지 못했다. 까닭에 모델의 글을 옮기지 않는다. */
    static final class UnreadableReply extends RuntimeException {

        private static final long serialVersionUID = 1L;

        UnreadableReply(String message) {
            super(message);
        }
    }

    /**
     * 모델의 답에서 남긴 것.
     *
     * @param questions 물을 수 있는 물음. 모델이 준 차례. 번호는 임시의 것 (N-001 부터)이고 정답은 아직 없다
     * @param dropped 버린 수. 까닭마다
     */
    record Proposed(List<QuestionFile.Question> questions, Map<String, Integer> dropped) {
    }

    /**
     * 종류마다 청할 수. 종류는 실행기가 정하고 모델은 그 종류의 대상을 고른다 (D2 AD-625): 모델에게 종류까지 맡기면 한
     * 종류만 고르는 모델이 있다. 물을 것이 없는 종류 (변동이 없는 시나리오의 영향 범위 따위)는 청하지 않는다. 청한 수는
     * 물을 수 있는 종류에 고르게 나누고, 남는 것은 앞의 종류부터 하나씩 더 준다.
     *
     * @param count 시나리오 하나에 청하는 질문의 수
     * @return 종류와 청할 수. 정해진 종류의 차례. 0 인 종류는 없다
     */
    static Map<String, Integer> plan(RegressionCatalog catalog, int count) {
        List<String> askable = new ArrayList<>();
        for (String kind : KINDS) {
            boolean has = kind.equals(Evaluator.CHANGES) ? !catalog.steps().isEmpty()
                    : kind.equals(Evaluator.IMPACT) || kind.equals(Evaluator.ACTIONS) ? !catalog.changes().isEmpty()
                            : !catalog.entities().isEmpty() && !catalog.dates().isEmpty();
            if (has) {
                askable.add(kind);
            }
        }
        Map<String, Integer> plan = new LinkedHashMap<>();
        for (int i = 0; i < askable.size(); i++) {
            int share = count / askable.size() + (i < count % askable.size() ? 1 : 0);
            if (share > 0) {
                plan.put(askable.get(i), share);
            }
        }
        return plan;
    }

    /**
     * 모델에게 주는 지침. 종류 하나의 것이다.
     *
     * @param kind 청하는 질문의 종류
     */
    static String system(String kind) {
        String what;
        String shape;
        if (kind.equals(Evaluator.CHANGES)) {
            what = "그 단계에서 나온 변동을 묻습니다. 목록의 단계 (steps) 가운데에서 고르세요.";
            shape = "{\"step\": 2}";
        }
        else if (kind.equals(Evaluator.IMPACT) || kind.equals(Evaluator.ACTIONS)) {
            what = (kind.equals(Evaluator.IMPACT) ? "그 변동의 영향 범위를 묻습니다." : "그 변동에서 만들어진 조치를 묻습니다.")
                    + " 목록의 변동 (changes) 가운데에서 고르고, step 과 itemKey 를 목록에 적힌 그대로 옮기세요.";
            shape = "{\"change\": {\"step\": 2, \"itemKey\": [\"...\"]}}";
        }
        else if (kind.equals(Evaluator.RELATION_MAP)) {
            what = "그 날짜에 그 개체를 가운데 둔 관계 지도를 묻습니다. 목록의 개체 (entities)와 날짜 (dates) 가운데에서 고르고,"
                    + " 깊이 (depth)는 1 부터 " + MAX_DEPTH + " 까지에서 고르세요.";
            shape = "{\"entity\": {\"type\": \"...\", \"key\": \"...\"}, \"asOf\": \"2026-01-01\", \"depth\": 2}";
        }
        else {
            what = (kind.equals(Evaluator.RELATIONS) ? "그 날짜에 그 개체의 유효한 관계를 묻습니다." : "그 날짜에 그 개체의 유효한 속성 값을 묻습니다.")
                    + " 목록의 개체 (entities)와 날짜 (dates) 가운데에서 고르세요.";
            shape = "{\"entity\": {\"type\": \"...\", \"key\": \"...\"}, \"asOf\": \"2026-01-01\"}";
        }
        return "당신은 소프트웨어의 회귀 시험에 쓸 질문을 고르는 일을 돕습니다. 사용자가 물을 수 있는 것의 목록을 JSON 으로 줍니다.\n"
                + "이번에 고를 질문의 종류는 하나입니다 (" + kind + "): " + what + "\n"
                + "목록에 있는 것만 쓰세요. 목록에 없는 것을 지어내지 마세요. 답은 계산하지 마세요: 답은 제품이 냅니다.\n"
                + "대상이 고르게 섞이게 하세요: 여러 개체, 여러 날짜 (판이 바뀌는 날과 그 전날), 여러 단계를 두루 쓰세요."
                + " 같은 물음을 두 번 내지 마세요. 청한 수 (wanted)만큼만 내세요.\n"
                + "JSON 의 목록 하나로만 답하세요. 설명을 붙이지 마세요. 항목의 모양:\n" + shape + "\n";
    }

    /**
     * 모델에게 주는 물음: 그 종류에서 물을 수 있는 것의 목록과 청하는 수. 속성의 값과 변동의 내용은 들어 있지 않다.
     *
     * @param count 청하는 질문의 수
     * @param kind 청하는 질문의 종류. 그 종류에 쓰이는 목록만 싣는다
     */
    static String user(RegressionCatalog catalog, int count, String kind) {
        ObjectNode root = JSON.createObjectNode();
        root.put("kind", kind);
        root.put("wanted", count);
        if (kind.equals(Evaluator.CHANGES)) {
            ArrayNode steps = root.putArray("steps");
            catalog.steps().forEach(steps::add);
        }
        else if (kind.equals(Evaluator.IMPACT) || kind.equals(Evaluator.ACTIONS)) {
            ArrayNode changes = root.putArray("changes");
            spread(catalog.changes()).forEach(change -> {
                ObjectNode one = changes.addObject().put("step", change.step());
                ArrayNode itemKey = one.putArray("itemKey");
                change.itemKey().forEach(itemKey::add);
            });
            root.put("changesNotListed", Math.max(0, catalog.changes().size() - MAX_LISTED));
        }
        else {
            ArrayNode entities = root.putArray("entities");
            spread(catalog.entities())
                .forEach(entity -> entities.addObject().put("type", String.valueOf(entity.get("type"))).put("key",
                        String.valueOf(entity.get("key"))));
            root.put("entitiesNotListed", Math.max(0, catalog.entities().size() - MAX_LISTED));
            ArrayNode dates = root.putArray("dates");
            catalog.dates().forEach(dates::add);
        }
        return JSON.writeValueAsString(root);
    }

    /**
     * 모델의 답을 읽어 물을 수 있는 것만 남긴다.
     *
     * @param count 받는 수의 한도. 넘는 것은 버린다
     * @param alreadyFixed 이미 고정한 물음 ({@link #key})
     * @param kind 청한 종류. 항목에 종류가 적혀 있지 않으면 이 종류로 보고, 다른 종류가 적혀 있으면 버린다
     * @param numbered 앞서 받은 물음의 수. 임시 번호를 그 다음부터 매긴다
     * @throws UnreadableReply 답이 JSON 의 목록이 아닐 때
     */
    static Proposed read(String reply, RegressionCatalog catalog, int count, Set<String> alreadyFixed, String kind, int numbered) {
        JsonNode items = items(reply);
        Set<Map<String, Object>> entities = new LinkedHashSet<>(catalog.entities());
        Set<RegressionCatalog.Change> changes = new LinkedHashSet<>(catalog.changes());
        Set<String> seen = new LinkedHashSet<>();
        List<QuestionFile.Question> questions = new ArrayList<>();
        Map<String, Integer> dropped = new TreeMap<>(Evaluator.CODE_POINT_ORDER);
        for (JsonNode item : items) {
            Map<String, Object> asked = new LinkedHashMap<>();
            String given = item.isObject() ? scalar(item.path("kind")) : null;
            String reason = !item.isObject() ? "묶음이 아닌 항목" : given != null && !KINDS.contains(given) ? "없는 종류"
                    : given != null && !given.equals(kind) ? "청하지 않은 종류" : inputs(item, kind, catalog, entities, changes, asked);
            QuestionFile.Question question = null;
            if (reason == null) {
                String id = String.format(java.util.Locale.ROOT, "N-%03d", numbered + questions.size() + 1);
                String title = title(kind, asked);
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("id", id);
                body.put("kind", kind);
                body.put("title", title);
                body.putAll(asked);
                question = new QuestionFile.Question(id, kind, title, body);
                String key = key(question);
                if (alreadyFixed.contains(key)) {
                    reason = "이미 고정한 물음";
                }
                else if (seen.contains(key)) {
                    reason = "같은 물음이 앞에 있다";
                }
                else if (questions.size() >= count) {
                    reason = "청한 수를 넘었다";
                }
                else {
                    seen.add(key);
                }
            }
            if (reason != null) {
                dropped.merge(reason, 1, Integer::sum);
                continue;
            }
            questions.add(question);
        }
        return new Proposed(List.copyOf(questions), java.util.Collections.unmodifiableMap(dropped));
    }

    /**
     * 같은 물음인지 가리는 글: 종류와 대상이 같으면 같다. 제목, 번호, 항목을 적은 차례는 보지 않는다. 값은 식별자의 규칙으로
     * 이어, 값 안의 글자 때문에 다른 물음이 같은 글이 되지 않게 한다.
     */
    static String key(QuestionFile.Question question) {
        Map<String, Object> body = question.body();
        Map<?, ?> entity = body.get("entity") instanceof Map<?, ?> map ? map : Map.of();
        Map<?, ?> change = body.get("change") instanceof Map<?, ?> map ? map : Map.of();
        List<String> itemKey = new ArrayList<>();
        if (change.get("itemKey") instanceof List<?> parts) {
            parts.forEach(part -> itemKey.add(String.valueOf(part)));
        }
        return Ids.join(List.of(question.kind(), text(body.get("asOf")), text(entity.get("type")), text(entity.get("key")),
                text(body.get("depth")), text(body.get("step")), text(change.get("step")), Ids.join(itemKey)));
    }

    private static String text(Object value) {
        // 앞뒤의 빈칸을 떼지 않는다: 빈칸만 다른 키는 다른 개체다.
        return value == null ? "" : String.valueOf(value);
    }

    /** 모델의 답에서 질문의 목록을 찾는다: 목록 하나이거나, 묶음의 questions 다. 코드의 울타리 (```)는 뗀다. */
    private static JsonNode items(String reply) {
        String text = reply == null ? "" : reply.strip();
        text = text.replaceFirst("^```[A-Za-z]*\\s*", "").replaceFirst("\\s*```$", "");
        JsonNode root;
        try {
            root = JSON.readTree(text);
        }
        catch (JacksonException e) {
            throw new UnreadableReply("모델의 답을 JSON 으로 읽지 못했습니다. 모델이 지침대로 JSON 의 목록만 답하는지 확인하세요.");
        }
        if (root != null && root.isObject() && root.path("questions").isArray()) {
            root = root.path("questions");
        }
        if (root == null || !root.isArray()) {
            throw new UnreadableReply("모델의 답이 질문의 목록 (JSON 의 목록)이 아닙니다. 모델이 지침대로 답하는지 확인하세요.");
        }
        return root;
    }

    /**
     * 항목 하나의 대상을 확인해 물음의 항목으로 옮긴다.
     *
     * @param kind 질문의 종류
     * @param asked 옮긴 항목을 담을 곳
     * @return 버릴 까닭. 물을 수 있으면 null
     */
    private static String inputs(JsonNode item, String kind, RegressionCatalog catalog, Set<Map<String, Object>> entities,
            Set<RegressionCatalog.Change> changes, Map<String, Object> asked) {
        if (kind.equals(Evaluator.CHANGES)) {
            Integer step = integer(item.path("step"));
            if (step == null || !catalog.steps().contains(step)) {
                return "판을 올리지 못했거나 없는 단계";
            }
            asked.put("step", String.valueOf(step));
            return null;
        }
        if (kind.equals(Evaluator.IMPACT) || kind.equals(Evaluator.ACTIONS)) {
            Integer step = integer(item.path("change").path("step"));
            List<String> itemKey = new ArrayList<>();
            for (JsonNode part : item.path("change").path("itemKey")) {
                String value = scalar(part);
                if (value == null) {
                    return "자료에 없는 변동";
                }
                itemKey.add(value);
            }
            if (step == null || !changes.contains(new RegressionCatalog.Change(step, itemKey))) {
                return "자료에 없는 변동";
            }
            Map<String, Object> change = new LinkedHashMap<>();
            change.put("step", String.valueOf(step));
            change.put("itemKey", List.copyOf(itemKey));
            asked.put("change", change);
            return null;
        }
        String type = scalar(item.path("entity").path("type"));
        String key = scalar(item.path("entity").path("key"));
        Map<String, Object> entity = new LinkedHashMap<>();
        entity.put("type", type);
        entity.put("key", key);
        if (type == null || key == null || !entities.contains(entity)) {
            return "자료에 없는 개체";
        }
        String asOf = scalar(item.path("asOf"));
        try {
            asOf = asOf == null ? null : LocalDate.parse(asOf.strip()).toString();
        }
        catch (DateTimeParseException e) {
            asOf = null;
        }
        if (asOf == null) {
            return "날짜가 아닌 조회 시점";
        }
        asked.put("asOf", asOf);
        asked.put("entity", entity);
        if (kind.equals(Evaluator.RELATION_MAP)) {
            Integer depth = integer(item.path("depth"));
            if (depth == null || depth < 1 || depth > MAX_DEPTH) {
                return "받지 않는 깊이";
            }
            asked.put("depth", String.valueOf(depth));
        }
        return null;
    }

    /**
     * 질문의 제목. <b>실행기가 물음에서 만든다: 모델의 글을 받지 않는다</b> (D2 AD-625). 모델은 대상의 이름만 알고 내용을
     * 모르므로, 모델이 붙인 제목은 지어낸 말이 된다. 같은 물음이면 늘 같은 제목이다.
     *
     * <p>제목은 한 줄이다: 줄바꿈, 제어 글자, 보이지 않는 글자 (글의 방향을 바꾸는 것 따위), 짝 없는 서러게이트는 빈칸으로 바꾸고
     * 한도에서 자른다 (키에 그런 글자가 들어 있을 수 있다).
     *
     * @param asked 물음의 항목 (asOf, entity, depth, step, change)
     */
    static String title(String kind, Map<String, ?> asked) {
        StringBuilder title = new StringBuilder(Report.kindLabel(kind));
        if (asked.get("asOf") != null) {
            title.append(' ').append(asked.get("asOf"));
        }
        if (asked.get("entity") instanceof Map<?, ?> entity) {
            title.append(' ').append(entity.get("type")).append(' ').append(entity.get("key"));
        }
        if (asked.get("depth") != null) {
            title.append(" 깊이 ").append(asked.get("depth"));
        }
        if (asked.get("step") != null) {
            title.append(' ').append(asked.get("step")).append("단계");
        }
        if (asked.get("change") instanceof Map<?, ?> change) {
            title.append(' ').append(change.get("step")).append("단계");
            if (change.get("itemKey") instanceof List<?> parts) {
                for (int i = 0; i < parts.size(); i++) {
                    title.append(i == 0 ? " " : ", ").append(parts.get(i));
                }
            }
        }
        StringBuilder line = new StringBuilder();
        title.codePoints().limit(MAX_TITLE * 8L)
            .forEach(c -> line.appendCodePoint(Character.isISOControl(c) || Character.isWhitespace(c)
                    || !Character.isDefined(c)
                    || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE
                    || Character.getType(c) == Character.LINE_SEPARATOR || Character.getType(c) == Character.PARAGRAPH_SEPARATOR
                            ? ' ' : c));
        String cleaned = line.toString().replaceAll(" {2,}", " ").strip();
        return cleaned.codePointCount(0, cleaned.length()) <= MAX_TITLE ? cleaned
                : cleaned.substring(0, cleaned.offsetByCodePoints(0, MAX_TITLE)).strip();
    }

    /** 질문의 제목을 실행기가 만든 것으로 바꾼다 ({@link #title}). 후보 파일에 적혀 있던 제목은 쓰지 않는다. */
    static QuestionFile.Question retitled(QuestionFile.Question question) {
        String title = title(question.kind(), question.body());
        Map<String, Object> body = new LinkedHashMap<>(question.body());
        body.put("title", title);
        return new QuestionFile.Question(question.id(), question.kind(), title, body);
    }

    /** 낱값 (글자, 수, 참거짓)을 글자로 읽는다. 그 밖의 것은 null 이다. */
    private static String scalar(JsonNode node) {
        if (node == null || !node.isValueNode() || node.isNull() || node.isMissingNode()) {
            return null;
        }
        return node.isString() ? node.asString() : node.toString();
    }

    private static Integer integer(JsonNode node) {
        String text = scalar(node);
        if (text == null) {
            return null;
        }
        try {
            return Integer.valueOf(text.strip());
        }
        catch (NumberFormatException e) {
            return null;
        }
    }
}
