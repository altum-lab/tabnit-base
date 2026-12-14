package com.altumlab.tabnit.verify;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 회귀 질문의 기준 (D4 3절 "회귀 질문"): 물음 하나에 엔진이 지금 내는 답을, 질문 파일의 정답 (expect)의 모양으로 옮긴다.
 *
 * <p>기준은 제품의 답 그대로다: 여기서 고르거나 줄 세우거나 고치지 않는다. 모델의 글은 여기에 닿지 않는다. 적었을 때만
 * 견주는 항목 (수, 한계, 바뀐 값)도 모두 적는다: 달라지면 잡혀야 한다. 옮긴 것은 {@link Evaluator} 가 같은 답과 견주면
 * 통과한다.
 *
 * <p>이 클래스에는 Pack 의 이름이나 값이 없다.
 */
final class RegressionAnswers {

    private RegressionAnswers() {
    }

    /** 엔진이 답하지 못했거나, 답을 정답의 모양으로 옮길 수 없다. 그 물음은 기준으로 두지 않는다. */
    static final class Unanswerable extends RuntimeException {

        private static final long serialVersionUID = 1L;

        Unanswerable(String message) {
            super(message);
        }
    }

    /**
     * @param question 물음. 정답 (expect)은 없어도 된다: 있어도 보지 않는다
     * @param steps 시나리오의 단계마다 판을 올렸을 때의 제품의 답
     * @return 정답의 자리에 적을 것
     * @throws Unanswerable 엔진이 답하지 못했거나 옮길 수 없을 때
     */
    static Map<String, Object> expect(String packId, Product product, QuestionFile.Question question,
            Map<Integer, Product.Reply> steps) {
        try {
            return switch (question.kind()) {
                case Evaluator.RELATIONS -> relations(packId, product, question);
                case Evaluator.ATTRIBUTE_VALUES -> attributeValues(packId, product, question);
                case Evaluator.RELATION_MAP -> relationMap(packId, product, question);
                case Evaluator.CHANGES -> changes(packId, question, steps);
                case Evaluator.IMPACT -> impact(packId, product, question, steps);
                case Evaluator.ACTIONS -> actions(packId, product, question, steps);
                default -> throw new Unanswerable("물을 수 없는 종류입니다: " + question.kind());
            };
        }
        catch (QuestionFileException e) {
            throw new Unanswerable(e.getMessage());
        }
        catch (ClassCastException | NullPointerException e) {
            // 답의 모양이 계약 (D7)과 다르다. 추측으로 메우지 않는다.
            throw new Unanswerable("제품의 답을 정답의 모양으로 옮기지 못했습니다 (" + e.getClass().getSimpleName() + "). 답이 계약(D7)과"
                    + " 다릅니다.");
        }
    }

    private static Map<String, Object> relations(String packId, Product product, QuestionFile.Question question) {
        Map<?, ?> body = ok(product.relations(Ids.entity(packId, question.body().get("entity")), asOf(question)), "시점 조회");
        List<Object> relations = new ArrayList<>();
        for (Object item : (List<?>) body.get("relations")) {
            relations.add(relation(packId, (Map<?, ?>) item, true));
        }
        Map<String, Object> expect = new LinkedHashMap<>();
        expect.put("relations", relations);
        return expect;
    }

    private static Map<String, Object> attributeValues(String packId, Product product, QuestionFile.Question question) {
        Map<?, ?> body = ok(product.attributeValues(Ids.entity(packId, question.body().get("entity")), asOf(question)),
                "속성 값의 시점 조회");
        List<Object> values = new ArrayList<>();
        for (Object item : (List<?>) body.get("values")) {
            Map<?, ?> value = (Map<?, ?>) item;
            if (value.get("attributeName") == null || value.get("value") == null) {
                throw new Unanswerable("속성 값의 답에 속성의 이름이나 값이 비어 있는 줄이 있습니다.");
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("attribute", value.get("attributeName"));
            row.put("value", value.get("value"));
            row.put("validFrom", date(value.get("validFrom"), "값의 시작일"));
            row.put("validTo", value.get("validTo"));
            values.add(row);
        }
        Map<String, Object> expect = new LinkedHashMap<>();
        expect.put("values", values);
        return expect;
    }

    private static Map<String, Object> relationMap(String packId, Product product, QuestionFile.Question question) {
        int depth = QuestionFile.integer(question.body().get("depth"), "질문 " + question.id() + " 의 depth (깊이)");
        Map<?, ?> body = ok(product.relationMap(Ids.entity(packId, question.body().get("entity")), asOf(question), depth), "관계 지도");
        List<Object> nodes = new ArrayList<>();
        for (Object item : (List<?>) body.get("nodes")) {
            Map<?, ?> node = (Map<?, ?>) item;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("entity", entity(packId, node.get("entityId")));
            row.put("depth", present(node.get("depth"), "노드의 깊이"));
            nodes.add(row);
        }
        List<Object> edges = new ArrayList<>();
        for (Object item : (List<?>) body.get("edges")) {
            edges.add(relation(packId, (Map<?, ?>) item, true));
        }
        Map<String, Object> expect = new LinkedHashMap<>();
        expect.put("nodes", nodes);
        expect.put("edges", edges);
        for (String extra : List.of("totalNodes", "truncated", "reachedDepth")) {
            expect.put(extra, body.get(extra));
        }
        return expect;
    }

    private static Map<String, Object> changes(String packId, QuestionFile.Question question, Map<Integer, Product.Reply> steps) {
        List<Map<?, ?>> given = stepChanges(step(question.body().get("step"), question), steps);
        // 바뀐 값은 모든 항목에 적거나 하나도 적지 않는다 (D4 3절). 제품이 모든 항목에 줬을 때만 적는다.
        boolean values = given.stream().allMatch(change -> change.containsKey("changedValues"));
        List<Object> changes = new ArrayList<>();
        for (Map<?, ?> change : given) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemKey", split(String.valueOf(present(change.get("itemKey"), "항목의 키"))));
            row.put("kind", present(change.get("kind"), "변동의 종류"));
            if (values) {
                row.put("changedValues", changedValues(packId, change.get("changedValues")));
            }
            changes.add(row);
        }
        Map<String, Object> expect = new LinkedHashMap<>();
        expect.put("changes", changes);
        return expect;
    }

    /** 제품이 모른다고 답했으면 (비어 있음) 그대로 모른다로 적는다. */
    private static List<Object> changedValues(String packId, Object given) {
        if (!(given instanceof List<?> items)) {
            return null;
        }
        List<Object> values = new ArrayList<>();
        for (Object item : items) {
            Map<?, ?> value = (Map<?, ?>) item;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("entity", entity(packId, value.get("entityId")));
            row.put("attribute", present(value.get("attributeName"), "바뀐 속성의 이름"));
            row.put("before", value.get("before"));
            row.put("after", value.get("after"));
            values.add(row);
        }
        return values;
    }

    private static Map<String, Object> impact(String packId, Product product, QuestionFile.Question question,
            Map<Integer, Product.Reply> steps) {
        Map<?, ?> body = ok(product.impactScope(changeEventId(question, steps)), "영향 범위");
        List<Object> targets = new ArrayList<>();
        for (Object item : (List<?>) body.get("targets")) {
            Map<?, ?> target = (Map<?, ?>) item;
            Map<?, ?> path = (Map<?, ?>) target.get("path");
            List<Object> relations = new ArrayList<>();
            for (Object step : (List<?>) path.get("steps")) {
                relations.add(relation(packId, (Map<?, ?>) step, false));
            }
            Map<String, Object> way = new LinkedHashMap<>();
            way.put("from", entity(packId, path.get("startEntityId")));
            way.put("asOf", date(path.get("asOf"), "근거 경로의 날짜"));
            way.put("relations", relations);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("entity", entity(packId, target.get("entityId")));
            row.put("depth", present(target.get("depth"), "영향 대상의 깊이"));
            row.put("path", way);
            targets.add(row);
        }
        Map<String, Object> expect = new LinkedHashMap<>();
        expect.put("targets", targets);
        expect.put("countsByType", counts((List<?>) body.get("countsByType"), "entityType"));
        expect.put("countsByDepth", counts((List<?>) body.get("countsByDepth"), "depth"));
        expect.put("truncated", body.get("truncated"));
        return expect;
    }

    /** 제품이 준 차례 그대로 적는다. 이름이 겹치면 묶음으로 적을 수 없다. */
    private static Map<String, Object> counts(List<?> given, String nameKey) {
        Map<String, Object> counts = new LinkedHashMap<>();
        for (Object item : given) {
            Map<?, ?> count = (Map<?, ?>) item;
            String name = String.valueOf(present(count.get(nameKey), "수의 이름"));
            if (counts.put(name, count.get("count")) != null) {
                throw new Unanswerable("영향 범위의 수에 같은 이름 (" + name + ")이 두 번 있습니다.");
            }
        }
        return counts;
    }

    private static Map<String, Object> actions(String packId, Product product, QuestionFile.Question question,
            Map<Integer, Product.Reply> steps) {
        Map<?, ?> body = ok(product.actions(packId, changeEventId(question, steps)), "조치");
        List<Object> actions = new ArrayList<>();
        for (Object item : (List<?>) body.get("actions")) {
            Map<?, ?> action = (Map<?, ?>) item;
            Map<?, ?> basis = (Map<?, ?>) action.get("basis");
            Map<String, Object> ground = new LinkedHashMap<>();
            ground.put("entity", entity(packId, ((Map<?, ?>) basis.get("entity")).get("entityId")));
            ground.put("inputSource", present(basis.get("inputSourceId"), "근거의 입력 자료"));
            ground.put("edition", basis.get("editionNo"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rule", present(action.get("ruleNo"), "근거 규칙"));
            row.put("priority", action.get("priority"));
            row.put("target", entity(packId, ((Map<?, ?>) action.get("target")).get("entityId")));
            row.put("dueDate", date(action.get("dueDate"), "조치의 기한"));
            row.put("assignee", action.get("assignee"));
            row.put("basis", ground);
            actions.add(row);
        }
        Map<String, Object> expect = new LinkedHashMap<>();
        expect.put("actions", actions);
        return expect;
    }

    // ── 도우미 ────────────────────────────────────────────────────

    /** 관계 하나. 영향 범위의 근거 경로에는 유효기간을 적지 않는다 (D4 3절). */
    private static Map<String, Object> relation(String packId, Map<?, ?> relation, boolean withPeriod) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("type", present(relation.get("relationType"), "관계 유형"));
        row.put("source", entity(packId, relation.get("sourceEntityId")));
        row.put("target", entity(packId, relation.get("targetEntityId")));
        if (withPeriod) {
            row.put("validFrom", date(relation.get("validFrom"), "관계의 시작일"));
            row.put("validTo", relation.get("validTo"));
        }
        return row;
    }

    /** 개체의 식별자를 유형과 키로 적는다 (D4 3절: Pack 의 식별자는 적지 않는다). 다른 Pack 의 개체는 적을 수 없다. */
    private static Map<String, Object> entity(String packId, Object entityId) {
        List<String> parts = split(String.valueOf(present(entityId, "개체의 식별자")));
        if (parts.size() != 3 || !parts.get(0).equals(packId)) {
            throw new Unanswerable("제품의 답에 이 Pack 의 개체가 아닌 것이 있습니다: " + entityId);
        }
        Map<String, Object> entity = new LinkedHashMap<>();
        entity.put("type", parts.get(1));
        entity.put("key", parts.get(2));
        return entity;
    }

    /** 식별자의 규칙 ({@link Ids#join})을 거꾸로 푼다: 세로 막대에서 가르고, 역빗금 뒤의 글자는 그대로 둔다. */
    static List<String> split(String joined) {
        List<String> parts = new ArrayList<>();
        StringBuilder part = new StringBuilder();
        for (int i = 0; i < joined.length(); i++) {
            char c = joined.charAt(i);
            if (c == '\\' && i + 1 < joined.length()) {
                part.append(joined.charAt(++i));
            }
            else if (c == '|') {
                parts.add(part.toString());
                part.setLength(0);
            }
            else {
                part.append(c);
            }
        }
        parts.add(part.toString());
        return parts;
    }

    private static LocalDate asOf(QuestionFile.Question question) {
        return QuestionFile.date(question.body().get("asOf"), "질문 " + question.id() + " 의 asOf");
    }

    private static Object present(Object value, String what) {
        if (value == null) {
            throw new Unanswerable("제품의 답에 " + what + " 이(가) 비어 있습니다.");
        }
        return value;
    }

    /** 정답의 날짜의 자리에 적을 것. 날짜가 아니면 견줄 때 형식이 틀린 정답이 된다: 기준으로 두지 않는다. */
    private static String date(Object value, String what) {
        return QuestionFile.date(present(value, what), "제품의 답의 " + what).toString();
    }

    private static int step(Object value, QuestionFile.Question question) {
        if (value == null) {
            throw new Unanswerable("질문 " + question.id() + " 에 단계의 번호(step)가 없습니다.");
        }
        return QuestionFile.integer(value, "질문 " + question.id() + " 의 step (단계의 번호)");
    }

    /** 그 단계에서 나온 변동. 판을 올리지 못한 단계는 물을 수 없다. */
    static List<Map<?, ?>> stepChanges(int step, Map<Integer, Product.Reply> steps) {
        Product.Reply reply = steps.get(step);
        if (reply == null) {
            throw new Unanswerable("시나리오에 " + step + "단계가 없습니다.");
        }
        Map<?, ?> body = ok(reply, step + "단계의 판 올리기");
        List<Map<?, ?>> changes = new ArrayList<>();
        if (body.get("changes") instanceof List<?> items) {
            for (Object item : items) {
                changes.add((Map<?, ?>) item);
            }
        }
        return changes;
    }

    private static String changeEventId(QuestionFile.Question question, Map<Integer, Product.Reply> steps) {
        if (!(question.body().get("change") instanceof Map<?, ?> change) || !(change.get("itemKey") instanceof List<?> parts)) {
            throw new Unanswerable("질문 " + question.id() + " 의 change 는 { step: 단계, itemKey: [키 열의 값] } 로 적어야 합니다.");
        }
        int step = step(change.get("step"), question);
        String itemKey = Ids.join(parts.stream().map(String::valueOf).toList());
        for (Map<?, ?> candidate : stepChanges(step, steps)) {
            if (itemKey.equals(candidate.get("itemKey"))) {
                return String.valueOf(present(candidate.get("changeEventId"), "변동의 식별자"));
            }
        }
        throw new Unanswerable(step + "단계에서 항목 " + itemKey + " 의 변동이 나오지 않았습니다.");
    }

    private static Map<?, ?> ok(Product.Reply reply, String what) {
        if (reply.status() == 200 && reply.body() instanceof Map<?, ?> body) {
            return body;
        }
        Object code = reply.body() instanceof Map<?, ?> problem ? problem.get("code") : null;
        throw new Unanswerable(what + " 의 답이 정상이 아닙니다: HTTP " + reply.status() + (code == null ? "" : " " + code));
    }
}
