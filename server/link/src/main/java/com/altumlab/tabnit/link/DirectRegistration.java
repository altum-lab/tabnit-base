package com.altumlab.tabnit.link;

import com.altumlab.tabnit.core.EntityRef;
import com.altumlab.tabnit.pack.AttributeDefinition;
import com.altumlab.tabnit.pack.EntityTypeDefinition;
import com.altumlab.tabnit.pack.MappedAttribute;
import com.altumlab.tabnit.pack.MappedEntity;
import com.altumlab.tabnit.pack.MappedEntityRef;
import com.altumlab.tabnit.pack.MappingDefinition;
import com.altumlab.tabnit.pack.MappingFileFormat;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.ValueFormat;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 개체를 하나씩 등록하는 길 (카드 C-20, D3 6절 "직접 등록", D6 7절, D2 AD-493).
 *
 * <p>파일로 들어오지 않는 개체도 입력 자료와 판을 거쳐 들어온다: 출처, 변동 이벤트, 근거의 판이 그대로 따라온다.
 * 유형마다 "직접 등록"이라는 입력 자료가 하나 있다. Pack 의 매핑 파일에는 없다: 매핑은 Pack 의 온톨로지에서 만든다
 * (키 하나와 그 유형의 속성. 상위 유형의 속성도). 등록 하나는 그 입력 자료의 변경 묶음 하나다
 * ({@link EditionKind#PARTIAL}): 행이 하나인 JSON 이다.
 *
 * <p>이 클래스는 저장소를 모른다. 등록할 것을 읽어 묶음의 내용을 만들고, Pack 의 정의에 그 입력 자료의 매핑을 더해 준다.
 * 넣는 것은 {@link EditionIngest} 가 한다. 개체가 이미 있는지와 제약에 맞는지는 부르는 쪽이 본다.
 */
public final class DirectRegistration {

    /**
     * 직접 등록의 입력 자료의 식별자의 앞 글자. Pack 의 매핑의 식별자는 영어 소문자, 숫자, 붙임표뿐이라 (D6 7절)
     * 쌍점이 든 이 이름과 겹칠 수 없다.
     */
    public static final String SOURCE_PREFIX = "direct:";

    /** 묶음의 행에서 개체의 키를 담는 열의 이름. 속성의 열은 모두 {@link #ATTRIBUTE_PREFIX} 로 시작하므로 겹치지 않는다. */
    static final String KEY_COLUMN = "k";

    /** 묶음의 행에서 속성의 값을 담는 열의 이름의 앞 글자. 뒤에 속성의 이름이 온다. */
    static final String ATTRIBUTE_PREFIX = "a:";

    private DirectRegistration() {
    }

    /**
     * 읽은 등록 하나.
     *
     * @param inputSourceId 그 유형의 직접 등록 입력 자료
     * @param entity 등록할 개체
     * @param values 속성의 이름에서 값. 값은 저장하는 표기다. 속성의 이름의 글자 코드 순이다
     * @param content 변경 묶음의 내용. 행이 하나인 JSON 이다
     */
    public record Registration(String inputSourceId, EntityRef entity, SortedMap<String, String> values, byte[] content) {
    }

    /** 등록할 것이 틀렸다. 아무것도 하지 않았다. */
    public static final class RejectedException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final String code;

        private final String field;

        RejectedException(String code, String field, String message) {
            super(message);
            this.code = code;
            this.field = field;
        }

        /** 이유의 코드: UNKNOWN_ENTITY_TYPE, INVALID_KEY, UNKNOWN_ATTRIBUTE, INVALID_VALUE. */
        public String code() {
            return this.code;
        }

        /** 틀린 항목: entityType, key, 또는 values.속성의 이름. */
        public String field() {
            return this.field;
        }
    }

    /** 그 유형의 직접 등록 입력 자료의 식별자. */
    public static String inputSourceId(String entityType) {
        Objects.requireNonNull(entityType, "개체 유형은 반드시 있어야 합니다");
        return SOURCE_PREFIX + entityType;
    }

    /** 직접 등록의 입력 자료인가. */
    public static boolean isDirect(String inputSourceId) {
        return inputSourceId != null && inputSourceId.startsWith(SOURCE_PREFIX);
    }

    /**
     * Pack 의 정의에 그 유형의 직접 등록 입력 자료의 매핑을 더한 정의. 받은 정의는 바꾸지 않는다. 이미 더해져 있으면
     * 그대로 돌려준다. link 의 투입 ({@link EditionIngest})에 이 정의를 넘긴다.
     *
     * @throws RejectedException 그 Pack 에 그런 유형이 없을 때
     */
    public static PackDefinition withSource(PackDefinition pack, String entityType) {
        Objects.requireNonNull(pack, "Pack 의 정의는 반드시 있어야 합니다");
        List<AttributeDefinition> attributes = attributesOf(pack, entityType);
        String sourceId = inputSourceId(entityType);
        if (pack.mappings().stream().anyMatch(mapping -> mapping.inputSourceId().equals(sourceId))) {
            return pack;
        }
        List<MappedAttribute> mapped = new ArrayList<>();
        for (AttributeDefinition attribute : attributes) {
            // 값은 저장하는 표기로 적어 넣는다: 날짜의 모양이나 참·거짓의 글자를 따로 정하지 않는다.
            mapped.add(new MappedAttribute(attribute.name(), ATTRIBUTE_PREFIX + attribute.name(), null, null, null, null, null,
                    null));
        }
        MappedEntityRef entity = new MappedEntityRef(entityType, KEY_COLUMN);
        MappingDefinition mapping = new MappingDefinition(sourceId, MappingFileFormat.JSON, null, null, List.of(),
                List.of(KEY_COLUMN), entity, List.of(new MappedEntity(entityType, KEY_COLUMN, mapped)), List.of(),
                "직접 등록 (" + labelOf(pack, entityType) + ")");
        List<MappingDefinition> mappings = new ArrayList<>(pack.mappings());
        mappings.add(mapping);
        return new PackDefinition(pack.packId(), pack.label(), pack.defaultMaxDepth(), pack.loadedAt(), pack.entityTypes(),
                pack.relationTypes(), pack.attributes(), pack.localizedLabels(), mappings, pack.rules(), pack.constraints(),
                pack.assignments(), pack.packVersion(), pack.formatVersion());
    }

    /**
     * 등록할 것을 읽는다. 값을 저장하는 표기로 바꾸고 변경 묶음의 내용을 만든다.
     *
     * @param values 속성의 이름에서 값. 값은 표준 표기로 받는다: 정수와 소수는 숫자, 날짜는 2026-03-01 의 모양,
     *        참·거짓은 true 와 false, 글자는 그대로 (앞뒤의 빈칸은 뗀다)
     * @throws RejectedException 그런 유형이나 속성이 없거나, 키나 값이 틀렸을 때. 무엇이 틀렸는지를 담는다
     */
    public static Registration read(PackDefinition pack, String entityType, String key, Map<String, String> values) {
        Objects.requireNonNull(pack, "Pack 의 정의는 반드시 있어야 합니다");
        Objects.requireNonNull(values, "값은 반드시 있어야 합니다 (없으면 빈 모음)");
        List<AttributeDefinition> attributes = attributesOf(pack, entityType);
        if (key == null || key.isEmpty() || !key.equals(key.strip()) || key.indexOf('\u0000') >= 0
                || key.codePointCount(0, key.length()) > EditionPlanner.MAX_KEY_LENGTH) {
            throw new RejectedException("INVALID_KEY", "key", "개체의 키를 쓸 수 없습니다. 비어 있지 않고, 앞뒤에 빈칸이 없고, "
                    + EditionPlanner.MAX_KEY_LENGTH + "자를 넘지 않는 글자로 정하세요.");
        }
        TreeMap<String, ValueFormat> formats = new TreeMap<>(LinkOrder.STRINGS);
        attributes.forEach(attribute -> formats.put(attribute.name(), attribute.valueFormat()));
        ValueParser parser = new ValueParser();
        TreeMap<String, String> read = new TreeMap<>(LinkOrder.STRINGS);
        // 속성의 이름의 글자 코드 순으로 본다: 틀린 것이 여럿이어도 알리는 것이 늘 같다.
        for (String name : new TreeSet<>(values.keySet())) {
            ValueFormat format = formats.get(name);
            if (format == null) {
                throw new RejectedException("UNKNOWN_ATTRIBUTE", "values." + name, "유형 " + entityType + " 에 속성 " + name
                        + " 이(가) 없습니다. 이 유형 (과 그 상위 유형)의 속성은 " + formats.keySet() + " 입니다. 속성의 이름을 확인하세요.");
            }
            String raw = values.get(name);
            String canonical = raw == null || raw.isBlank() || raw.indexOf('\u0000') >= 0 ? null
                    : parser.canonical(format, raw.strip(), null, null, null, null);
            if (canonical == null) {
                throw new RejectedException("INVALID_VALUE", "values." + name, "속성 " + name + " 의 값을 읽을 수 없습니다. "
                        + expected(format) + " 값이 없는 속성은 빼고 보내세요.");
            }
            read.put(name, canonical);
        }
        EntityRef entity = new EntityRef(pack.packId(), entityType, key);
        return new Registration(inputSourceId(entityType), entity, Collections.unmodifiableSortedMap(read),
                content(key, formats.keySet(), read));
    }

    /** 그 형식의 값을 어떻게 적는가. */
    private static String expected(ValueFormat format) {
        return switch (format) {
            case INTEGER -> "정수를 숫자로 적으세요 (예: 12).";
            case DECIMAL -> "수를 숫자와 소수점으로 적으세요 (예: 0.75).";
            case DATE -> "날짜를 2026-03-01 의 모양으로 적으세요.";
            case BOOLEAN -> "true 나 false 로 적으세요.";
            case STRING -> "빈칸만으로는 적을 수 없습니다.";
        };
    }

    /**
     * 그 유형의 속성: 그 유형과 그 상위 유형에 정의된 것. 속성의 이름의 글자 코드 순이다.
     *
     * @throws RejectedException 그 Pack 에 그런 유형이 없을 때
     */
    private static List<AttributeDefinition> attributesOf(PackDefinition pack, String entityType) {
        TreeMap<String, EntityTypeDefinition> types = new TreeMap<>(LinkOrder.STRINGS);
        pack.entityTypes().forEach(type -> types.put(type.name(), type));
        if (entityType == null || !types.containsKey(entityType)) {
            throw new RejectedException("UNKNOWN_ENTITY_TYPE", "entityType", "Pack " + pack.packId() + " 에 개체 유형 " + entityType
                    + " 이(가) 없습니다. 이 Pack 의 유형은 " + types.keySet() + " 입니다. 유형의 이름을 확인하세요.");
        }
        // 그 유형과 상위 유형을 따라 올라간다. 본 유형은 다시 보지 않는다.
        TreeSet<String> lineage = new TreeSet<>(LinkOrder.STRINGS);
        List<String> queue = new ArrayList<>(List.of(entityType));
        while (!queue.isEmpty()) {
            String current = queue.remove(queue.size() - 1);
            if (lineage.add(current) && types.containsKey(current)) {
                queue.addAll(types.get(current).parents());
            }
        }
        TreeMap<String, AttributeDefinition> found = new TreeMap<>(LinkOrder.STRINGS);
        for (AttributeDefinition attribute : pack.attributes()) {
            if (lineage.contains(attribute.entityType())) {
                found.putIfAbsent(attribute.name(), attribute);
            }
        }
        return List.copyOf(found.values());
    }

    private static String labelOf(PackDefinition pack, String entityType) {
        for (EntityTypeDefinition type : pack.entityTypes()) {
            if (type.name().equals(entityType) && type.label() != null && !type.label().isBlank()) {
                return type.label();
            }
        }
        return entityType;
    }

    /**
     * 행이 하나인 JSON 의 묶음. 그 유형의 속성의 열을 모두 적는다 (값이 없는 속성은 null: 값이 없는 칸이다). 열의 차례는
     * 키, 그리고 속성의 이름의 글자 코드 순이다: 같은 등록은 같은 바이트가 된다.
     */
    private static byte[] content(String key, Iterable<String> attributeNames, Map<String, String> values) {
        StringBuilder json = new StringBuilder("[{");
        json.append(quoted(KEY_COLUMN)).append(':').append(quoted(key));
        for (String name : attributeNames) {
            String value = values.get(name);
            json.append(',').append(quoted(ATTRIBUTE_PREFIX + name)).append(':').append(value == null ? "null" : quoted(value));
        }
        return json.append("}]").toString().getBytes(StandardCharsets.UTF_8);
    }

    /** JSON 의 글자 값으로 적는다. */
    private static String quoted(String text) {
        StringBuilder quoted = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                quoted.append('\\').append(c);
            }
            else if (c < 0x20) {
                quoted.append(String.format("\\u%04x", (int) c));
            }
            else {
                quoted.append(c);
            }
        }
        return quoted.append('"').toString();
    }
}
