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
 * <p><b>모델이 하는 일은 고르는 것뿐이다</b>: 질문의 종류 하나와 그 대상 (개체, 날짜, 단계, 변동)을 고르고 한 줄의 제목을
 * 붙인다. 답은 모델이 내지 않는다: 엔진이 낸다 ({@link RegressionAnswers}). 모델이 고른 것이 물을 수 있는 것의 목록
 * ({@link RegressionCatalog})에 없으면 버리고, 버린 수를 까닭마다 센다. 조용히 버리지 않는다.
 *
 * <p>이 클래스에는 Pack 의 이름이나 값이 없다.
 */
final class RegressionProposals {

    /** 제목의 길이의 한도 (글자). */
    static final int MAX_TITLE = 120;

    /** 관계 지도의 깊이로 받는 가장 큰 값. */
    static final int MAX_DEPTH = 3;

    /** 모델에 보내는 개체와 변동의 수의 한도. 넘는 것은 보내지 않고 그 수를 알린다. */
    static final int MAX_LISTED = 300;

    private static final List<String> KINDS = List.of(Evaluator.RELATIONS, Evaluator.ATTRIBUTE_VALUES, Evaluator.RELATION_MAP,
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

    /** 모델에게 주는 지침. */
    static String system() {
        return """
                당신은 소프트웨어의 회귀 시험에 쓸 질문을 고르는 일을 돕습니다. 사용자가 물을 수 있는 것의 목록 (개체, 날짜, 단계, 변동)을
                JSON 으로 줍니다. 그 목록에 있는 것만 써서 질문을 고르세요. 목록에 없는 개체, 단계, 변동을 지어내지 마세요.
                답은 계산하지 마세요: 답은 제품이 냅니다. 종류와 대상이 고르게 섞이게 하고, 날짜는 경계 (판이 바뀌는 날과 그 전날)를
                두루 쓰세요. 같은 물음을 두 번 내지 마세요.

                질문의 종류와 적을 항목:
                - relations-as-of: 그 날짜에 그 개체의 유효한 관계. entity, asOf
                - attribute-values-as-of: 그 날짜에 그 개체의 유효한 속성 값. entity, asOf
                - relation-map: 그 날짜에 그 개체를 가운데 둔 관계 지도. entity, asOf, depth (1 ~ 3)
                - changes: 그 단계에서 나온 변동. step
                - impact: 그 변동의 영향 범위. change (step 과 itemKey)
                - actions: 그 변동에서 만들어진 조치. change (step 과 itemKey)

                JSON 의 목록 하나로만 답하세요. 설명을 붙이지 마세요. 항목의 모양:
                {"kind": "relations-as-of", "entity": {"type": "...", "key": "..."}, "asOf": "2026-01-01", "title": "질문을 한 줄로"}
                {"kind": "relation-map", "entity": {"type": "...", "key": "..."}, "asOf": "2026-01-01", "depth": 2, "title": "..."}
                {"kind": "changes", "step": 2, "title": "..."}
                {"kind": "impact", "change": {"step": 2, "itemKey": ["..."]}, "title": "..."}
                """;
    }

    /**
     * 모델에게 주는 물음: 물을 수 있는 것의 목록과 청하는 수. 속성의 값과 변동의 내용은 들어 있지 않다.
     *
     * @param count 청하는 질문의 수
     */
    static String user(RegressionCatalog catalog, int count) {
        ObjectNode root = JSON.createObjectNode();
        root.put("wanted", count);
        ArrayNode entities = root.putArray("entities");
        catalog.entities().stream().limit(MAX_LISTED)
            .forEach(entity -> entities.addObject().put("type", String.valueOf(entity.get("type"))).put("key",
                    String.valueOf(entity.get("key"))));
        root.put("entitiesNotListed", Math.max(0, catalog.entities().size() - MAX_LISTED));
        ArrayNode dates = root.putArray("dates");
        catalog.dates().forEach(dates::add);
        ArrayNode steps = root.putArray("steps");
        catalog.steps().forEach(steps::add);
        ArrayNode changes = root.putArray("changes");
        catalog.changes().stream().limit(MAX_LISTED).forEach(change -> {
            ObjectNode one = changes.addObject().put("step", change.step());
            ArrayNode itemKey = one.putArray("itemKey");
            change.itemKey().forEach(itemKey::add);
        });
        root.put("changesNotListed", Math.max(0, catalog.changes().size() - MAX_LISTED));
        return JSON.writeValueAsString(root);
    }

    /**
     * 모델의 답을 읽어 물을 수 있는 것만 남긴다.
     *
     * @param count 받는 수의 한도. 넘는 것은 버린다
     * @param alreadyFixed 이미 고정한 물음 ({@link #key})
     * @throws UnreadableReply 답이 JSON 의 목록이 아닐 때
     */
    static Proposed read(String reply, RegressionCatalog catalog, int count, Set<String> alreadyFixed) {
        JsonNode items = items(reply);
        Set<Map<String, Object>> entities = new LinkedHashSet<>(catalog.entities());
        Set<RegressionCatalog.Change> changes = new LinkedHashSet<>(catalog.changes());
        Set<String> seen = new LinkedHashSet<>();
        List<QuestionFile.Question> questions = new ArrayList<>();
        Map<String, Integer> dropped = new TreeMap<>(Evaluator.CODE_POINT_ORDER);
        for (JsonNode item : items) {
            Map<String, Object> asked = new LinkedHashMap<>();
            String reason = inputs(item, catalog, entities, changes, asked);
            QuestionFile.Question question = null;
            if (reason == null) {
                String kind = scalar(item.path("kind"));
                String id = String.format(java.util.Locale.ROOT, "N-%03d", questions.size() + 1);
                String title = title(item.path("title"), kind, asked);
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
     * 항목 하나의 종류와 대상을 확인해 물음의 항목으로 옮긴다.
     *
     * @param asked 옮긴 항목을 담을 곳
     * @return 버릴 까닭. 물을 수 있으면 null
     */
    private static String inputs(JsonNode item, RegressionCatalog catalog, Set<Map<String, Object>> entities,
            Set<RegressionCatalog.Change> changes, Map<String, Object> asked) {
        if (!item.isObject()) {
            return "묶음이 아닌 항목";
        }
        String kind = scalar(item.path("kind"));
        if (kind == null || !KINDS.contains(kind)) {
            return "없는 종류";
        }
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
     * 제목은 한 줄이다: 줄바꿈, 제어 글자, 보이지 않는 글자 (글의 방향을 바꾸는 것 따위), 짝 없는 서러게이트는 빈칸으로 바꾸고
     * 한도에서 자른다. 모델이 적지 않았으면 물음으로 만든다.
     */
    private static String title(JsonNode given, String kind, Map<String, Object> asked) {
        String title = scalar(given);
        StringBuilder line = new StringBuilder();
        if (title != null) {
            title.codePoints().limit(MAX_TITLE * 8L)
                .forEach(c -> line.appendCodePoint(Character.isISOControl(c) || Character.isWhitespace(c)
                        || !Character.isDefined(c)
                        || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE
                        || Character.getType(c) == Character.LINE_SEPARATOR || Character.getType(c) == Character.PARAGRAPH_SEPARATOR
                                ? ' ' : c));
        }
        String cleaned = line.toString().replaceAll(" {2,}", " ").strip();
        if (cleaned.isEmpty()) {
            cleaned = Report.kindLabel(kind) + " " + Evaluator.render(asked);
        }
        return cleaned.codePointCount(0, cleaned.length()) <= MAX_TITLE ? cleaned
                : cleaned.substring(0, cleaned.offsetByCodePoints(0, MAX_TITLE)).strip();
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
