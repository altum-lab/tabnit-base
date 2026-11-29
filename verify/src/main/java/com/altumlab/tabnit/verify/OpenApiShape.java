package com.altumlab.tabnit.verify;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * 제품의 답을 API 규격 파일의 모양과 대조한다 (D2 AD-461 의 (4)). 새 라이브러리를 쓰지 않는 작은 대조다.
 *
 * <p>보는 것: 형식 (type. 여럿을 적은 것과 null 포함), 필수 항목 (required), 항목마다의 모양 (properties), 목록의 항목
 * (items), 열거 값 (enum), 가리킴 ($ref), 여럿 가운데 하나 (oneOf: 하나라도 맞으면 된다), 날짜와 시각의 꼴 (format: date,
 * date-time). 보지 않는 것: 규격에 없는 항목이 답에 있는지, 길이와 크기의 한도, 글자의 꼴 (pattern), allOf 와 anyOf.
 */
final class OpenApiShape {

    private final Map<?, ?> document;

    OpenApiShape(Path file) throws IOException {
        LoaderOptions options = new LoaderOptions();
        options.setCodePointLimit(64 * 1024 * 1024);
        Object loaded = new Yaml(new SafeConstructor(options)).load(Files.readString(file, StandardCharsets.UTF_8));
        if (!(loaded instanceof Map<?, ?> map)) {
            throw new IOException("규격 파일의 맨 위가 이름과 값의 묶음이 아닙니다: " + file);
        }
        this.document = map;
    }

    /**
     * @return 그 operationId 의 200 응답 (application/json)에 답이 맞지 않는 곳. 맞으면 비어 있다
     */
    List<String> mismatches(String operationId, Object reply) {
        Object schema = responseSchema(operationId);
        if (schema == null) {
            return List.of("규격 파일에 " + operationId + " 의 200 응답 (application/json)이 없습니다.");
        }
        List<String> found = new ArrayList<>();
        check("$", reply, schema, found);
        return found;
    }

    private Object responseSchema(String operationId) {
        if (!(this.document.get("paths") instanceof Map<?, ?> paths)) {
            return null;
        }
        for (Object item : paths.values()) {
            if (!(item instanceof Map<?, ?> methods)) {
                continue;
            }
            for (Object operation : methods.values()) {
                if (operation instanceof Map<?, ?> op && operationId.equals(op.get("operationId"))) {
                    return dig(op, "responses", "200", "content", "application/json", "schema");
                }
            }
        }
        return null;
    }

    private static Object dig(Object from, String... keys) {
        Object at = from;
        for (String key : keys) {
            if (!(at instanceof Map<?, ?> map)) {
                return null;
            }
            // 응답의 상태는 규격 파일에 글자로도 수로도 적힌다.
            Object next = map.get(key);
            if (next == null && key.chars().allMatch(Character::isDigit)) {
                next = map.get(Integer.valueOf(key));
            }
            at = next;
        }
        return at;
    }

    private void check(String where, Object value, Object schemaObject, List<String> found) {
        if (found.size() >= 20 || !(schemaObject instanceof Map<?, ?> given)) {
            return;
        }
        Map<?, ?> schema = given;
        if (schema.get("$ref") instanceof String ref) {
            String[] parts = ref.split("/");
            Object target = dig(this.document, "components", "schemas", parts[parts.length - 1]);
            if (target == null) {
                found.add(where + ": 규격이 가리키는 " + ref + " 이(가) 없습니다.");
                return;
            }
            check(where, value, target, found);
            return;
        }
        if (schema.get("oneOf") instanceof List<?> options) {
            for (Object option : options) {
                List<String> inner = new ArrayList<>();
                check(where, value, option, inner);
                if (inner.isEmpty()) {
                    return;
                }
            }
            found.add(where + ": 규격이 적은 여럿 (oneOf) 가운데 어느 것과도 맞지 않습니다.");
            return;
        }
        List<?> types = schema.get("type") instanceof List<?> many ? many
                : schema.get("type") == null ? List.of() : List.of(schema.get("type"));
        if (!types.isEmpty() && types.stream().noneMatch(type -> isType(String.valueOf(type), value))) {
            found.add(where + ": 형식이 " + types + " 이어야 하는데 " + describe(value) + " 입니다.");
            return;
        }
        if (value == null) {
            return;
        }
        if (schema.get("enum") instanceof List<?> allowed && !allowed.contains(value)) {
            found.add(where + ": 열거 값 " + allowed + " 가운데 하나여야 하는데 " + value + " 입니다.");
        }
        if (value instanceof String text && schema.get("format") instanceof String format) {
            if (format.equals("date") && !text.matches("\\d{4}-\\d{2}-\\d{2}")) {
                found.add(where + ": 날짜 (2026-03-01 의 꼴)여야 하는데 " + text + " 입니다.");
            }
            if (format.equals("date-time") && !text.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}.*")) {
                found.add(where + ": 날짜와 시각이어야 하는데 " + text + " 입니다.");
            }
        }
        if (value instanceof Map<?, ?> object) {
            if (schema.get("required") instanceof List<?> required) {
                for (Object name : required) {
                    if (!object.containsKey(name)) {
                        found.add(where + ": 필수 항목 " + name + " 이(가) 없습니다.");
                    }
                }
            }
            if (schema.get("properties") instanceof Map<?, ?> properties) {
                for (Map.Entry<?, ?> property : properties.entrySet()) {
                    if (object.containsKey(property.getKey())) {
                        check(where + "." + property.getKey(), object.get(property.getKey()), property.getValue(), found);
                    }
                }
            }
        }
        if (value instanceof List<?> items && schema.get("items") != null) {
            for (int i = 0; i < items.size(); i++) {
                check(where + "[" + i + "]", items.get(i), schema.get("items"), found);
            }
        }
    }

    private static boolean isType(String type, Object value) {
        return switch (type) {
            case "null" -> value == null;
            case "string" -> value instanceof String;
            case "boolean" -> value instanceof Boolean;
            case "integer" -> value instanceof Integer || value instanceof Long || value instanceof java.math.BigInteger;
            case "number" -> value instanceof Number;
            case "array" -> value instanceof List<?>;
            case "object" -> value instanceof Map<?, ?>;
            default -> false;
        };
    }

    private static String describe(Object value) {
        return value == null ? "null" : value instanceof Map<?, ?> ? "객체" : value instanceof List<?> ? "목록"
                : value.getClass().getSimpleName() + " " + value;
    }
}
