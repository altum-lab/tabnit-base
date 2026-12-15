package com.altumlab.tabnit.assist;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 온톨로지의 초안 (기능 7-6, D2 AD-620, 카드 N-07): 사람이 준 업무 자료의 글을 보고 개체 유형, 관계 유형, 속성의 초안을
 * 모델에게 묻고, 답을 읽어 받을 수 있는 줄과 거른 줄로 가른다.
 *
 * <p><b>초안은 제안일 뿐이다.</b> 어디에도 저장하지 않고 엔진에 넘기지 않는다: 사람이 고르고 고친 것만 부른 쪽이 작업 사본의
 * 길로 넣는다. 지금의 정의 (있는 이름)는 부른 쪽이 읽어 준다: 이 모듈은 제품의 자료를 읽지 않는다. 준 자료의 글을 기록
 * (로그)과 오류의 문구에 옮기지 않는다.
 *
 * <p>답을 읽는 것은 모델을 부르지 않는다: 같은 답과 같은 정의에는 같은 초안이다. 줄의 차례는 답의 차례다.
 */
public final class OntologyDrafter {

    /** 한 번에 줄 수 있는 자료의 글의 길이 (글자). */
    public static final int MAX_MATERIAL = 20_000;

    /** 종류마다 받는 줄의 수. 넘는 줄은 거른다. */
    public static final int MAX_ITEMS = 50;

    private static final int MAX_NAME = 200;

    private static final List<String> DIRECTIONS = List.of("SOURCE_TO_TARGET", "TARGET_TO_SOURCE", "BOTH", "NONE");

    private static final List<String> FORMATS = List.of("STRING", "INTEGER", "DECIMAL", "DATE", "BOOLEAN");

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String SYSTEM = """
            너는 업무 자료를 읽고 온톨로지의 초안을 제안한다. 사람이 검토해 고르므로 자료에 근거가 있는 것만 제안한다.
            답은 JSON 객체 하나만 적는다. 설명의 글을 붙이지 않는다. 꼴:
            {"entityTypes": [{"name": "이름", "label": "화면에 보일 이름표", "parents": ["상위 유형의 이름"]}],
             "relationTypes": [{"name": "이름", "label": "이름표", "sourceType": "출발 개체 유형의 이름",
                                "targetType": "도착 개체 유형의 이름", "impactDirection": "SOURCE_TO_TARGET"}],
             "attributes": [{"name": "이름", "label": "이름표", "entityType": "개체 유형의 이름", "valueFormat": "STRING"}]}
            규칙:
            - 이름은 빈칸 없이 적고, 이미 있는 이름과 겹치지 않게 한다. 이미 있는 것은 다시 제안하지 않는다.
            - parents 는 없으면 빈 목록이다. 상위 유형, 출발과 도착의 유형, 속성의 개체 유형은 이미 있는 유형이거나 이 답에서
              제안하는 유형이어야 한다.
            - impactDirection 은 한쪽이 바뀌면 다른 쪽이 영향을 받는 방향이다: SOURCE_TO_TARGET, TARGET_TO_SOURCE, BOTH, NONE.
            - valueFormat 은 STRING, INTEGER, DECIMAL, DATE, BOOLEAN 가운데 하나다.
            - 종류마다 %d개까지만 적는다. 제안할 것이 없으면 빈 목록을 적는다.
            """.formatted(MAX_ITEMS);

    private OntologyDrafter() {
    }

    /** 개체 유형 하나: 지금 있는 것이거나 제안된 것. */
    public record EntityType(String name, String label, List<String> parents) {

        public EntityType {
            parents = List.copyOf(parents);
        }
    }

    /** 관계 유형 하나. 영향의 방향은 SOURCE_TO_TARGET, TARGET_TO_SOURCE, BOTH, NONE 가운데 하나다. */
    public record RelationType(String name, String label, String sourceType, String targetType, String impactDirection) {
    }

    /** 속성 하나. 값의 형식은 STRING, INTEGER, DECIMAL, DATE, BOOLEAN 가운데 하나다. */
    public record Attribute(String name, String label, String entityType, String valueFormat) {
    }

    /** 지금의 정의. 부른 쪽이 읽어 준다. 이름이 겹치는지와 가리키는 유형이 있는지를 보는 데 쓰고, 물음에 실어 모델에 알린다. */
    public record Known(List<EntityType> entityTypes, List<RelationType> relationTypes, List<Attribute> attributes) {

        public Known {
            entityTypes = List.copyOf(entityTypes);
            relationTypes = List.copyOf(relationTypes);
            attributes = List.copyOf(attributes);
        }
    }

    /**
     * 거른 줄 하나.
     *
     * @param kind ENTITY_TYPE, RELATION_TYPE, ATTRIBUTE
     * @param name 모델이 적은 이름 (길면 자른다). 읽지 못했으면 빈 글자
     * @param reason 거른 까닭
     */
    public record Skipped(String kind, String name, String reason) {
    }

    /** 읽은 초안. 줄의 차례는 답의 차례다. 거른 줄은 종류의 차례 (유형, 관계 유형, 속성), 그 안에서 답의 차례다. */
    public record Draft(List<EntityType> entityTypes, List<RelationType> relationTypes, List<Attribute> attributes,
            List<Skipped> skipped) {

        public Draft {
            entityTypes = List.copyOf(entityTypes);
            relationTypes = List.copyOf(relationTypes);
            attributes = List.copyOf(attributes);
            skipped = List.copyOf(skipped);
        }
    }

    /**
     * 모델에게 초안을 묻고 읽는다.
     *
     * @param material 사람이 준 업무 자료의 글. 저장하지 않는다
     * @throws IllegalArgumentException 자료가 비었거나 한도 ({@link #MAX_MATERIAL})를 넘을 때. 모델을 부르지 않는다
     * @throws ModelUnavailableException 모델이 답하지 않았거나 답을 초안으로 읽지 못했을 때
     */
    public static Draft draft(AssistModel model, Known known, String material) {
        Objects.requireNonNull(model, "모델은 반드시 있어야 합니다");
        String question = question(known, material);
        return read(known, model.chat(SYSTEM, question));
    }

    /** 모델에게 줄 물음: 지금의 정의와 준 자료. */
    static String question(Known known, String material) {
        Objects.requireNonNull(known, "지금의 정의는 반드시 있어야 합니다");
        if (material == null || material.isBlank()) {
            throw new IllegalArgumentException("업무 자료의 글이 비어 있습니다. 글을 넣어 다시 청하세요.");
        }
        if (material.codePointCount(0, material.length()) > MAX_MATERIAL) {
            throw new IllegalArgumentException("업무 자료의 글이 너무 깁니다. " + MAX_MATERIAL + "자까지 넣어 다시 청하세요.");
        }
        StringBuilder out = new StringBuilder("이미 있는 개체 유형:\n");
        for (EntityType type : known.entityTypes()) {
            out.append("- ").append(type.name()).append(" (").append(type.label()).append(")");
            if (!type.parents().isEmpty()) {
                out.append(" 상위 유형: ").append(String.join(", ", type.parents()));
            }
            out.append('\n');
        }
        out.append("이미 있는 관계 유형:\n");
        for (RelationType relation : known.relationTypes()) {
            out.append("- ").append(relation.name()).append(" (").append(relation.label()).append("): ")
                .append(relation.sourceType()).append(" → ").append(relation.targetType()).append('\n');
        }
        out.append("이미 있는 속성:\n");
        for (Attribute attribute : known.attributes()) {
            out.append("- ").append(attribute.name()).append(" (").append(attribute.label()).append("): ")
                .append(attribute.entityType()).append(", ").append(attribute.valueFormat()).append('\n');
        }
        return out.append("\n업무 자료:\n").append(material).toString();
    }

    /**
     * 모델의 답을 초안으로 읽는다. 받을 수 없는 줄은 그 줄만 까닭과 함께 거른다.
     *
     * @throws ModelUnavailableException 답이 초안의 꼴 (JSON 객체, 종류마다 목록)이 아닐 때
     */
    static Draft read(Known known, String answer) {
        Objects.requireNonNull(known, "지금의 정의는 반드시 있어야 합니다");
        JsonNode root = parse(answer);
        Set<String> taken = new LinkedHashSet<>();
        Set<String> types = new LinkedHashSet<>();
        known.entityTypes().forEach(one -> {
            taken.add(one.name());
            types.add(one.name());
        });
        known.relationTypes().forEach(one -> taken.add(one.name()));
        known.attributes().forEach(one -> taken.add(one.name()));
        List<Skipped> skipped = new ArrayList<>();

        // 개체 유형: 상위 유형이 답의 뒤쪽에 적혀 있어도 받도록, 받을 것이 더 없을 때까지 되풀이해 본다.
        List<JsonNode> typeItems = items(root, "entityTypes");
        Map<Integer, EntityType> accepted = new LinkedHashMap<>();
        Map<Integer, Skipped> rejected = new LinkedHashMap<>();
        Map<Integer, EntityType> waiting = new LinkedHashMap<>();
        for (int i = 0; i < typeItems.size(); i++) {
            JsonNode item = typeItems.get(i);
            String problem = named("ENTITY_TYPE", item, taken, accepted.size() + waiting.size());
            if (problem != null) {
                rejected.put(i, new Skipped("ENTITY_TYPE", shown(item), problem));
                continue;
            }
            String name = item.path("name").asString();
            List<String> parents = parents(item);
            if (parents == null) {
                rejected.put(i, new Skipped("ENTITY_TYPE", name, "상위 유형 (parents)이 이름의 목록이 아닙니다."));
                continue;
            }
            taken.add(name);
            waiting.put(i, new EntityType(name, label(item, name), parents));
        }
        boolean progressed = true;
        while (progressed && !waiting.isEmpty()) {
            progressed = false;
            for (Map.Entry<Integer, EntityType> entry : List.copyOf(waiting.entrySet())) {
                EntityType type = entry.getValue();
                if (!type.parents().contains(type.name()) && types.containsAll(type.parents())) {
                    accepted.put(entry.getKey(), type);
                    types.add(type.name());
                    waiting.remove(entry.getKey());
                    progressed = true;
                }
            }
        }
        waiting.forEach((index, type) -> {
            taken.remove(type.name());
            rejected.put(index, new Skipped("ENTITY_TYPE", type.name(),
                    "상위 유형이 있는 개체 유형도 이 초안의 받은 유형도 아닙니다: " + String.join(", ", type.parents())));
        });
        List<EntityType> entityTypes = new ArrayList<>();
        for (int i = 0; i < typeItems.size(); i++) {
            if (accepted.containsKey(i)) {
                entityTypes.add(accepted.get(i));
            }
            else {
                skipped.add(rejected.get(i));
            }
        }

        List<RelationType> relationTypes = new ArrayList<>();
        for (JsonNode item : items(root, "relationTypes")) {
            String problem = named("RELATION_TYPE", item, taken, relationTypes.size());
            String source = text(item, "sourceType");
            String target = text(item, "targetType");
            String direction = text(item, "impactDirection");
            if (problem == null && (!types.contains(source) || !types.contains(target))) {
                problem = "출발이나 도착의 유형이 있는 개체 유형도 이 초안의 받은 유형도 아닙니다.";
            }
            if (problem == null && !DIRECTIONS.contains(direction)) {
                problem = "영향의 방향이 SOURCE_TO_TARGET, TARGET_TO_SOURCE, BOTH, NONE 가운데 하나가 아닙니다.";
            }
            if (problem != null) {
                skipped.add(new Skipped("RELATION_TYPE", shown(item), problem));
                continue;
            }
            String name = item.path("name").asString();
            taken.add(name);
            relationTypes.add(new RelationType(name, label(item, name), source, target, direction));
        }

        List<Attribute> attributes = new ArrayList<>();
        for (JsonNode item : items(root, "attributes")) {
            String problem = named("ATTRIBUTE", item, taken, attributes.size());
            String entityType = text(item, "entityType");
            String format = text(item, "valueFormat");
            if (problem == null && !types.contains(entityType)) {
                problem = "개체 유형이 있는 개체 유형도 이 초안의 받은 유형도 아닙니다.";
            }
            if (problem == null && !FORMATS.contains(format)) {
                problem = "값의 형식이 STRING, INTEGER, DECIMAL, DATE, BOOLEAN 가운데 하나가 아닙니다.";
            }
            if (problem != null) {
                skipped.add(new Skipped("ATTRIBUTE", shown(item), problem));
                continue;
            }
            String name = item.path("name").asString();
            taken.add(name);
            attributes.add(new Attribute(name, label(item, name), entityType, format));
        }
        return new Draft(entityTypes, relationTypes, attributes, skipped);
    }

    /** 답에서 JSON 객체를 찾아 읽는다. 앞뒤에 붙은 글과 코드 울타리는 버린다. */
    private static JsonNode parse(String answer) {
        int from = answer == null ? -1 : answer.indexOf('{');
        int to = answer == null ? -1 : answer.lastIndexOf('}');
        if (from < 0 || to < from) {
            throw unreadable();
        }
        try {
            JsonNode root = JSON.readTree(answer.substring(from, to + 1));
            if (root == null || !root.isObject()) {
                throw unreadable();
            }
            return root;
        }
        catch (JacksonException e) {
            // 모델의 답의 글을 문구에 옮기지 않는다.
            throw unreadable();
        }
    }

    private static ModelUnavailableException unreadable() {
        return new ModelUnavailableException(ModelUnavailableException.Reason.UNREADABLE, 200,
                "모델의 답을 온톨로지의 초안으로 읽지 못했습니다. 다시 청하거나 자료를 줄여 보세요.", null);
    }

    /** 그 종류의 줄들. 항목이 없으면 빈 목록이고, 목록이 아니면 초안으로 읽지 못한 것이다. */
    private static List<JsonNode> items(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw unreadable();
        }
        List<JsonNode> items = new ArrayList<>();
        node.forEach(items::add);
        return items;
    }

    /** 줄의 이름을 본다. 받을 수 없으면 까닭, 받을 수 있으면 null. */
    private static String named(String kind, JsonNode item, Set<String> taken, int acceptedSoFar) {
        if (!item.isObject()) {
            return "줄의 꼴이 틀렸습니다 (이름과 항목을 적은 객체가 아닙니다).";
        }
        String name = text(item, "name");
        if (name == null || name.isBlank()) {
            return "이름이 없습니다.";
        }
        if (name.codePointCount(0, name.length()) > MAX_NAME) {
            return "이름이 너무 깁니다 (" + MAX_NAME + "자까지).";
        }
        if (name.codePoints().anyMatch(c -> c <= 0x20 || c == 0x7F || "<>\"{}|^`\\%".indexOf(c) >= 0
                || (c >= 0xD800 && c <= 0xDFFF))) {
            return "이름에 쓸 수 없는 글자가 있습니다 (빈칸, < > \" { } | ^ ` \\ %).";
        }
        if (taken.contains(name)) {
            return "이미 있는 이름입니다 (개체 유형, 관계 유형, 속성의 이름은 한 공간입니다).";
        }
        if (acceptedSoFar >= MAX_ITEMS) {
            return "한 번에 받는 수 (" + MAX_ITEMS + "개)를 넘었습니다.";
        }
        return null;
    }

    /** 상위 유형의 이름들 (parents 의 목록이나 parent 하나). 글자 코드 순으로 겹치지 않게. 꼴이 틀렸으면 null. */
    private static List<String> parents(JsonNode item) {
        java.util.TreeSet<String> names = new java.util.TreeSet<>();
        JsonNode many = item.get("parents");
        if (many != null && !many.isNull()) {
            if (!many.isArray()) {
                return null;
            }
            for (JsonNode one : many) {
                if (!one.isString() || one.asString().isBlank()) {
                    return null;
                }
                names.add(one.asString());
            }
        }
        String single = text(item, "parent");
        if (single != null && !single.isBlank()) {
            names.add(single);
        }
        return List.copyOf(names);
    }

    private static String label(JsonNode item, String name) {
        String label = text(item, "label");
        if (label == null || label.isBlank() || label.codePointCount(0, label.length()) > MAX_NAME || label.indexOf('\u0000') >= 0) {
            return name;
        }
        return label.strip();
    }

    private static String text(JsonNode item, String field) {
        JsonNode node = item.isObject() ? item.get(field) : null;
        return node != null && node.isString() ? node.asString() : null;
    }

    /** 거른 줄에 실을 이름: 모델이 적은 이름을 길면 잘라 싣는다. 읽지 못했으면 빈 글자다. */
    private static String shown(JsonNode item) {
        String name = text(item, "name");
        if (name == null) {
            return "";
        }
        return name.codePointCount(0, name.length()) > MAX_NAME ? name.substring(0, name.offsetByCodePoints(0, MAX_NAME)) : name;
    }
}
