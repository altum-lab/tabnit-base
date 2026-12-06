package com.altumlab.tabnit.pack;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Pack 의 정의를 항목과 값으로 펼쳐 두 정의를 견준다 (D2 AD-458). 적재 이력에 "무엇이 무엇에서 무엇으로 바뀌었는지"를
 * 남기는 데 쓴다.
 *
 * <p>값의 이름은 정의의 값의 이름 그대로다. 정의에 값이 더해지면 여기를 고치지 않아도 견줘진다. 안쪽의 정의는
 * "이름.이름", 목록은 "이름[차례]" 로 펼친다. 글자나 수의 목록은 쉼표로 이어 값 하나로 본다. 없는 값과 빈 목록은 없는
 * 것으로 본다.
 */
final class PackItems {

    /**
     * 항목 하나: 종류, 이름, 값들 (정의에 적힌 차례).
     *
     * @param key 같은 종류 안에서 항목을 가리는 값. 보이는 이름이 겹칠 수 있는 종류 (배정 표의 줄, 언어별 이름표)는
     *        이름과 다르다: 이름의 마디를 NUL 로 나눠 적는다 (NUL 은 정의의 값에 들 수 없다)
     * @param name 사람에게 보이는 이름
     */
    record Item(PackItemKind kind, String key, String name, Map<String, String> values) {
    }

    private PackItems() {
    }

    /** 앞의 정의에서 뒤의 정의로 가며 바뀐 것. 종류의 차례, 이름의 글자 코드 순, 값의 차례다. */
    static List<PackLoadChange> diff(PackDefinition before, PackDefinition after) {
        Map<PackItemKind, Map<String, Item>> old = byKind(items(before));
        Map<PackItemKind, Map<String, Item>> now = byKind(items(after));
        List<PackLoadChange> changes = new ArrayList<>();
        for (PackItemKind kind : PackItemKind.values()) {
            Map<String, Item> left = old.getOrDefault(kind, Map.of());
            Map<String, Item> right = now.getOrDefault(kind, Map.of());
            TreeMap<String, Boolean> names = new TreeMap<>(PackOrder.STRINGS);
            left.keySet().forEach(name -> names.put(name, true));
            right.keySet().forEach(name -> names.put(name, true));
            for (String key : names.keySet()) {
                Item was = left.get(key);
                Item is = right.get(key);
                String name = (was == null ? is : was).name();
                if (was == null) {
                    changes.add(new PackLoadChange(changes.size() + 1, kind, name, PackLoadChange.Kind.ADDED, null, null,
                            summary(is)));
                }
                else if (is == null) {
                    changes.add(new PackLoadChange(changes.size() + 1, kind, name, PackLoadChange.Kind.REMOVED, null,
                            summary(was), null));
                }
                else {
                    // 앞의 값의 차례대로 보고, 새로 생긴 값은 뒤의 차례대로 잇는다.
                    Map<String, Boolean> fields = new LinkedHashMap<>();
                    was.values().keySet().forEach(field -> fields.put(field, true));
                    is.values().keySet().forEach(field -> fields.put(field, true));
                    for (String field : fields.keySet()) {
                        String from = was.values().get(field);
                        String to = is.values().get(field);
                        if (!Objects.equals(from, to)) {
                            changes.add(new PackLoadChange(changes.size() + 1, kind, name, PackLoadChange.Kind.CHANGED, field,
                                    from, to));
                        }
                    }
                }
            }
        }
        return changes;
    }

    private static Map<PackItemKind, Map<String, Item>> byKind(List<Item> items) {
        Map<PackItemKind, Map<String, Item>> found = new java.util.EnumMap<>(PackItemKind.class);
        for (Item item : items) {
            if (found.computeIfAbsent(item.kind(), kind -> new TreeMap<>(PackOrder.STRINGS)).put(item.key(), item) != null) {
                // 읽는 쪽이 겹치는 정의를 거부하므로 여기까지 오지 않는다. 왔다면 한쪽을 조용히 버리지 않는다.
                throw new IllegalStateException("Pack 의 정의에 같은 항목이 둘입니다: " + item.kind() + " " + item.name());
            }
        }
        return found;
    }

    private static String summary(Item item) {
        StringBuilder text = new StringBuilder();
        item.values().forEach((field, value) -> text.append(text.isEmpty() ? "" : "; ").append(field).append('=').append(value));
        return text.toString();
    }

    /** 정의를 항목으로 펼친다. 적재한 때와 버전은 항목이 아니다. */
    static List<Item> items(PackDefinition pack) {
        List<Item> items = new ArrayList<>();
        Map<String, String> own = new LinkedHashMap<>();
        own.put("label", pack.label());
        own.put("defaultMaxDepth", String.valueOf(pack.defaultMaxDepth()));
        items.add(new Item(PackItemKind.PACK, pack.packId(), pack.packId(), own));
        // 이름이 되는 앞의 값은 값으로 펼치지 않는다.
        pack.entityTypes().forEach(type -> items.add(item(PackItemKind.ENTITY_TYPE, type.name(), type, 1)));
        pack.relationTypes().forEach(type -> items.add(item(PackItemKind.RELATION_TYPE, type.name(), type, 1)));
        pack.attributes().forEach(attribute -> items.add(item(PackItemKind.ATTRIBUTE, attribute.name(), attribute, 1)));
        pack.localizedLabels().forEach(label -> items.add(item(PackItemKind.LOCALIZED_LABEL,
                label.name() + "\u0000" + label.language(), label.name() + "@" + label.language(), label, 2)));
        if (!pack.constraints().isEmpty()) {
            Map<String, String> text = new LinkedHashMap<>();
            text.put("text", pack.constraints());
            items.add(new Item(PackItemKind.CONSTRAINTS, "constraints.ttl", "constraints.ttl", text));
        }
        pack.mappings().forEach(mapping -> items.add(item(PackItemKind.MAPPING, mapping.inputSourceId(), mapping, 1)));
        pack.rules().forEach(rule -> items.add(item(PackItemKind.RULE, rule.ruleNo(), rule, 1)));
        pack.decisionTables().forEach(table -> items.add(item(PackItemKind.DECISION_TABLE, table.tableNo(), table, 1)));
        // 범위 값이 없는 "그 밖"의 줄과 범위 값이 빈 글자인 줄을 가린다.
        pack.assignments().forEach(row -> items.add(item(PackItemKind.ASSIGNMENT,
                row.scopeValue() == null ? row.role() : row.role() + "\u0000" + row.scopeValue(),
                row.scopeValue() == null ? row.role() : row.role() + " / " + row.scopeValue(), row, 2)));
        return items;
    }

    private static Item item(PackItemKind kind, String name, Record definition, int nameComponents) {
        return item(kind, name, name, definition, nameComponents);
    }

    private static Item item(PackItemKind kind, String key, String name, Record definition, int nameComponents) {
        Map<String, String> values = new LinkedHashMap<>();
        RecordComponent[] components = definition.getClass().getRecordComponents();
        for (int i = nameComponents; i < components.length; i++) {
            flatten(components[i].getName(), read(definition, components[i]), values);
        }
        return new Item(kind, key, name, values);
    }

    private static void flatten(String path, Object value, Map<String, String> out) {
        if (value == null) {
            return;
        }
        if (value instanceof Record inner) {
            for (RecordComponent component : inner.getClass().getRecordComponents()) {
                flatten(path + "." + component.getName(), read(inner, component), out);
            }
        }
        else if (value instanceof List<?> list) {
            if (list.isEmpty()) {
                return;
            }
            // 글자나 수의 목록은 쉼표로 이어 값 하나로 본다. 값에 쉼표가 있으면 잇지 않는다: "가, 나" 하나와 "가", "나" 둘이
            // 같은 글자가 되어 바뀐 것을 놓친다. 그때는 차례로 펼친다.
            if (list.stream().noneMatch(element -> element instanceof Record || element instanceof List<?>
                    || String.valueOf(element).indexOf(',') >= 0)) {
                StringBuilder joined = new StringBuilder();
                list.forEach(element -> joined.append(joined.isEmpty() ? "" : ", ").append(element));
                out.put(path, joined.toString());
                return;
            }
            for (int i = 0; i < list.size(); i++) {
                flatten(path + "[" + (i + 1) + "]", list.get(i), out);
            }
        }
        else {
            out.put(path, String.valueOf(value));
        }
    }

    private static Object read(Record owner, RecordComponent component) {
        try {
            return component.getAccessor().invoke(owner);
        }
        catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Pack 의 정의에서 " + owner.getClass().getSimpleName() + " 의 " + component.getName()
                    + " 을(를) 읽지 못했습니다.", e);
        }
    }
}
