package com.altumlab.tabnit.link;

import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.core.EntityRef;
import com.altumlab.tabnit.pack.AttributeDefinition;
import com.altumlab.tabnit.pack.ConstraintChecker;
import com.altumlab.tabnit.pack.ConstraintData;
import com.altumlab.tabnit.pack.ConstraintViolation;
import com.altumlab.tabnit.pack.EntityTypeDefinition;
import com.altumlab.tabnit.pack.MappedAttribute;
import com.altumlab.tabnit.pack.MappedEntity;
import com.altumlab.tabnit.pack.MappedEntityRef;
import com.altumlab.tabnit.pack.MappingDefinition;
import com.altumlab.tabnit.pack.MappingFileFormat;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.ValueFormat;
import java.math.BigInteger;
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
 * 개체를 하나씩 등록하는 길 (카드 C-20, D3 6절 "직접 등록", D6 7절, D2 AD-495).
 *
 * <p>파일로 들어오지 않는 개체도 입력 자료와 판을 거쳐 들어온다: 출처, 변동 이벤트, 근거의 판이 그대로 따라온다.
 * 유형마다 "직접 등록"이라는 입력 자료가 하나 있다. Pack 의 매핑 파일에는 없다: 매핑은 Pack 의 온톨로지에서 만든다
 * (키 하나와 그 유형의 속성. 상위 유형의 속성도). 등록 하나는 그 입력 자료의 변경 묶음 하나다
 * ({@link EditionKind#PARTIAL}): 행이 하나인 JSON 이다.
 *
 * <p>등록의 규칙은 여기에 있다: 값을 읽는 법, 새 개체만 받는 것, 제약을 어기면 받지 않는 것 ({@link #prepare}).
 * 묶음을 넣는 것은 {@link EditionIngest} 가 한다: 부르는 쪽 (api)이 그 Pack 의 판 처리를 하나씩 하게 잡은 채로
 * {@link #prepare} 와 투입을 이어 부른다.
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
     * @param inputSourceLabel 그 입력 자료의 이름표 (화면과 답에 보이는 이름)
     */
    public record Registration(String inputSourceId, EntityRef entity, SortedMap<String, String> values, byte[] content,
            String inputSourceLabel) {
    }

    /** 등록할 것이 틀렸다. 아무것도 하지 않았다. */
    public static class RejectedException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final String code;

        private final String field;

        RejectedException(String code, String field, String message) {
            super(message);
            this.code = code;
            this.field = field;
        }

        /**
         * 이유의 코드: UNKNOWN_ENTITY_TYPE, INVALID_KEY, UNKNOWN_ATTRIBUTE, INVALID_VALUE, 그리고 {@link #prepare} 가 내는
         * ENTITY_EXISTS (이미 있는 개체다), CONSTRAINT_VIOLATION (제약을 어긴다).
         */
        public String code() {
            return this.code;
        }

        /** 틀린 항목: entityType, key, values, 또는 values.속성의 이름. */
        public String field() {
            return this.field;
        }
    }

    /** 등록할 개체가 Pack 의 제약을 어긴다. 어긴 것을 모두 담는다. 아무것도 하지 않았다. */
    public static final class ConstraintsViolatedException extends RejectedException {

        private static final long serialVersionUID = 1L;

        private final transient List<ConstraintViolation> violations;

        ConstraintsViolatedException(String field, String message, List<ConstraintViolation> violations) {
            super("CONSTRAINT_VIOLATION", field, message);
            this.violations = List.copyOf(violations);
        }

        /** 어긴 것. pack 의 검사가 준 차례 그대로다. */
        public List<ConstraintViolation> violations() {
            return this.violations;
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
                sourceLabel(pack, entityType));
        List<MappingDefinition> mappings = new ArrayList<>(pack.mappings());
        mappings.add(mapping);
        return new PackDefinition(pack.packId(), pack.label(), pack.defaultMaxDepth(), pack.loadedAt(), pack.entityTypes(),
                pack.relationTypes(), pack.attributes(), pack.localizedLabels(), mappings, pack.rules(), pack.constraints(),
                pack.assignments(), pack.packVersion(), pack.formatVersion());
    }

    /**
     * 등록할 것을 읽고, 받을 수 있는지 본다: 새 개체여야 하고 Pack 의 제약을 어기지 않아야 한다 (D3 6절 "직접 등록",
     * D2 AD-476). 부르는 쪽은 그 Pack 의 판 처리를 하나씩 하게 잡은 채로 이것과 투입을 이어 부른다: 확인한 것과 넣는
     * 것 사이에 다른 등록이나 판이 끼어들지 않는다.
     *
     * <p>이미 있는 개체는 받지 않는다: 파일로 들어왔든, 직접 등록했든, 관계의 끝으로만 만들어졌든 같다. 제약은 등록할
     * 개체 하나와 그 값에 건다 (관계는 없는 것으로 본다: 관계의 등록은 아직 없다). 값을 하나도 주지 않아도 건다:
     * 등록하려는 개체는 있게 될 개체다. 어긴 것 (VIOLATION)만 막고 경고와 알림은 막지 않는다.
     *
     * @param entities 개체가 이미 있는지 묻는 곳 (core)
     * @throws RejectedException 읽을 수 없거나 (읽을 때의 코드), 이미 있는 개체일 때 (ENTITY_EXISTS)
     * @throws ConstraintsViolatedException 제약을 어길 때. 어긴 것을 모두 담는다
     */
    public static Registration prepare(PackDefinition pack, String entityType, String key, Map<String, ?> values,
            EntityQuery entities) {
        return prepare(pack, entityType, key, values, entities, List.of());
    }

    /**
     * 위와 같고, 함께 등록하는 관계를 그 개체의 제약에 센다 (카드 C-27, D2 AD-535): 관계를 세는 제약 (관계가 하나 이상
     * 있어야 한다 따위)이 걸린 유형도 관계와 함께 등록할 수 있다.
     *
     * @param relations 함께 등록하는 관계. 한쪽 끝이 이 개체다
     */
    public static Registration prepare(PackDefinition pack, String entityType, String key, Map<String, ?> values,
            EntityQuery entities, List<RelationRegistration.Registration> relations) {
        Objects.requireNonNull(entities, "개체를 묻는 곳은 반드시 있어야 합니다");
        Objects.requireNonNull(relations, "함께 등록하는 관계는 반드시 있어야 합니다 (없으면 빈 목록)");
        Registration read = read(pack, entityType, key, values);
        String entityId = read.entity().id();
        if (entities.find(entityId).isPresent()) {
            throw new RejectedException("ENTITY_EXISTS", "key", "유형 " + entityType + " 의 키 " + key
                    + " 인 개체가 이미 있습니다. 등록은 새 개체만 받습니다. 키를 확인하세요.");
        }
        List<ConstraintData.Value> candidate = new ArrayList<>();
        read.values().forEach((name, value) -> candidate.add(new ConstraintData.Value(entityId, name, value)));
        List<ConstraintViolation> violated = new ArrayList<>();
        // 등록하려는 개체는 값이 하나도 없어도 있게 될 개체다: 있는 것으로 보고 건다 (있어야 하는 속성의 제약을 값 없이
        // 지나치지 못한다).
        // 함께 등록하는 관계와 그 반대쪽 끝의 개체. 식별자 순으로 담는다.
        TreeMap<String, ConstraintData.Entity> around = new TreeMap<>(LinkOrder.STRINGS);
        around.put(entityId, new ConstraintData.Entity(entityId, entityType));
        List<ConstraintData.Link> links = new ArrayList<>();
        for (RelationRegistration.Registration relation : relations) {
            around.putIfAbsent(relation.source().id(),
                    new ConstraintData.Entity(relation.source().id(), relation.source().entityType()));
            around.putIfAbsent(relation.target().id(),
                    new ConstraintData.Entity(relation.target().id(), relation.target().entityType()));
            links.add(new ConstraintData.Link(relation.source().id(), relation.target().id(), relation.relationType()));
        }
        for (ConstraintViolation found : ConstraintChecker.check(pack,
                new ConstraintData(new ArrayList<>(around.values()), links, candidate), List.of(entityId))) {
            // 거는 것은 등록할 개체 하나다: 반대쪽 끝의 개체는 값을 싣지 않았으므로 그 개체의 것은 보지 않는다.
            if (found.entityId() != null && !found.entityId().equals(entityId)) {
                continue;
            }
            if (found.severity() == ConstraintViolation.Severity.VIOLATION) {
                violated.add(found);
            }
        }
        if (!violated.isEmpty()) {
            ConstraintViolation first = violated.get(0);
            throw new ConstraintsViolatedException(
                    first.pathKind() == ConstraintViolation.PathKind.ATTRIBUTE ? "values." + first.pathName() : "values",
                    "등록할 개체가 Pack 의 제약을 " + violated.size() + "건 어깁니다. 처음 것: " + first.message()
                            + " 값을 고쳐 다시 보내세요.",
                    violated);
        }
        return read;
    }

    /**
     * 등록할 것을 읽는다. 값을 저장하는 표기로 바꾸고 변경 묶음의 내용을 만든다. 저장소를 보지 않는다.
     *
     * <p>키와 값은 link 의 읽개가 묶음을 읽을 때와 같은 규칙으로 본다: 읽개가 앞뒤의 빈칸 (줄 바꿈 없는 빈칸 포함)을
     * 떼거나 글자를 바꿔 읽을 키는 받지 않는다. 확인한 키와 저장되는 키가 달라지지 않게 한다.
     *
     * @param values 속성의 이름에서 값. 값은 글자, 정수, 참·거짓을 받는다. 표준 표기로 받는다: 정수는 숫자, 소수는
     *        숫자와 소수점의 글자 (소수점이 있는 수는 정밀도를 잃을 수 있어 수로 받지 않는다), 날짜는 2026-03-01 의
     *        모양의 글자, 참·거짓은 true 와 false, 글자는 그대로 (앞뒤의 빈칸은 뗀다)
     * @throws RejectedException 그런 유형이나 속성이 없거나, 키나 값이 틀렸을 때. 무엇이 틀렸는지를 담는다
     */
    public static Registration read(PackDefinition pack, String entityType, String key, Map<String, ?> values) {
        Objects.requireNonNull(pack, "Pack 의 정의는 반드시 있어야 합니다");
        Objects.requireNonNull(values, "값은 반드시 있어야 합니다 (없으면 빈 모음)");
        List<AttributeDefinition> attributes = attributesOf(pack, entityType);
        // 읽개는 CR 을 줄바꿈 (LF)으로 바꿔 읽는다: CR 이 든 키는 다른 키로 읽힌다. 값을 보기 전에 여기서 막는다.
        if (key == null || key.isEmpty() || !storable(key) || key.indexOf('\r') >= 0
                || !key.equals(CsvTableReader.trim(key))) {
            throw invalidKey();
        }
        // 길이는 계획기가 보는 것과 같이 본다: 항목의 키로 이은 뒤의 글자 수다 (세로 막대와 역빗금은 이을 때 한 글자씩
        // 는다). 여기서 지난 키를 계획기가 너무 길다고 건너뛰는 일이 없게 한다.
        String itemKey = LinkOrder.join(List.of(key));
        if (itemKey.codePointCount(0, itemKey.length()) > EditionPlanner.MAX_KEY_LENGTH) {
            throw invalidKey();
        }
        TreeMap<String, ValueFormat> formats = new TreeMap<>(LinkOrder.STRINGS);
        attributes.forEach(attribute -> formats.put(attribute.name(), attribute.valueFormat()));
        ValueParser parser = new ValueParser();
        TreeMap<String, String> read = new TreeMap<>(LinkOrder.STRINGS);
        // 속성의 이름의 글자 코드 순으로 본다: 틀린 것이 여럿이어도 알리는 것이 늘 같다.
        TreeSet<String> names = new TreeSet<>(LinkOrder.STRINGS);
        names.addAll(values.keySet());
        for (String name : names) {
            ValueFormat format = formats.get(name);
            if (format == null) {
                throw new RejectedException("UNKNOWN_ATTRIBUTE", "values." + name, "유형 " + entityType + " 에 속성 " + name
                        + " 이(가) 없습니다. 이 유형 (과 그 상위 유형)의 속성은 " + formats.keySet() + " 입니다. 속성의 이름을 확인하세요.");
            }
            String raw = text(values.get(name));
            // 읽개가 떼는 것과 같은 빈칸을 뗀다. 떼고 나서 비면 값이 없는 것이다.
            // 읽개는 CR 을 줄바꿈 (LF)으로 바꿔 읽는다: CR 이 든 값은 다른 값으로 읽힌다. 이 속성의 차례에 막는다.
            String trimmed = raw == null || !storable(raw) || raw.indexOf('\r') >= 0 ? "" : CsvTableReader.trim(raw);
            String canonical = trimmed.isEmpty() ? null : parser.canonical(format, trimmed, null, null, null, null);
            if (canonical == null) {
                throw invalidValue(name, format);
            }
            read.put(name, canonical);
        }
        EntityRef entity = new EntityRef(pack.packId(), entityType, key);
        byte[] content = content(key, formats.keySet(), read);
        requireReadsBack(content, key, read, formats);
        return new Registration(inputSourceId(entityType), entity, Collections.unmodifiableSortedMap(read), content,
                sourceLabel(pack, entityType));
    }

    private static RejectedException invalidKey() {
        return new RejectedException("INVALID_KEY", "key", "개체의 키를 쓸 수 없습니다. 비어 있지 않고, 앞뒤에 빈칸이 없고, "
                + EditionPlanner.MAX_KEY_LENGTH + "자를 넘지 않고 (세로 막대와 역빗금은 두 글자로 센다), 캐리지 리턴 (CR)과"
                + " 저장하지 못하는 글자가 없는 글자로 정하세요.");
    }

    private static RejectedException invalidValue(String name, ValueFormat format) {
        return new RejectedException("INVALID_VALUE", "values." + name,
                "속성 " + name + " 의 값을 읽을 수 없습니다. " + expected(format) + " 값이 없는 속성은 빼고 보내세요.");
    }

    /**
     * 요청의 값 하나를 글자로. 글자, 참·거짓, 정수만 받는다. 소수점이 있는 수 (JSON 의 수를 부동소수로 읽은 것)는
     * 읽는 순간 정밀도를 잃었을 수 있어 받지 않는다: 소수는 글자로 받는다. 받지 못하는 것은 null 이다.
     */
    private static String text(Object value) {
        if (value instanceof String string) {
            return string;
        }
        if (value instanceof Boolean || value instanceof Integer || value instanceof Long || value instanceof Short
                || value instanceof Byte || value instanceof BigInteger) {
            return value.toString();
        }
        return null;
    }

    /** 저장소와 묶음이 그대로 담는 글자인가: NUL 과 짝이 맞지 않는 글자 조각이 없다. */
    /** 읽개가 읽어도 그대로인 키인가: 비지 않고, 저장할 수 있는 글자이고, 줄바꿈 (CR)이 없고, 앞뒤에 빈칸이 없다. */
    static boolean readsBackAsKey(String key) {
        return key != null && !key.isEmpty() && storable(key) && key.indexOf('\r') < 0 && key.equals(CsvTableReader.trim(key));
    }

    static boolean storable(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\u0000') {
                return false;
            }
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))) {
                    return false;
                }
                i++;
            }
            else if (Character.isLowSurrogate(c)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 만든 묶음을 link 의 읽개로 되읽어, 키와 값이 확인한 것 그대로 읽히는지 본다. 읽개가 글자를 다듬거나 바꿔 읽으면
     * (키 가운데의 줄바꿈 따위) 확인한 개체와 다른 개체에 들어간다: 그런 등록은 받지 않는다.
     */
    private static void requireReadsBack(byte[] content, String key, Map<String, String> values,
            Map<String, ValueFormat> formats) {
        TableFile file;
        try {
            file = JsonTableReader.read(content);
        }
        catch (TableFileRejectedException e) {
            // 읽개가 이 묶음을 받지 않는다. 묶음에 든 요청의 글자는 키와 값뿐이고 값은 표준 표기다: 키의 문제로 알린다.
            throw invalidKey();
        }
        if (file.rows().size() != 1 || !file.skipped().isEmpty() || !file.hasColumn(KEY_COLUMN)
                || file.unreadable(file.rows().get(0), KEY_COLUMN) != null
                || !key.equals(file.value(file.rows().get(0), KEY_COLUMN))) {
            throw invalidKey();
        }
        TableRow row = file.rows().get(0);
        for (Map.Entry<String, String> value : values.entrySet()) {
            String column = ATTRIBUTE_PREFIX + value.getKey();
            if (!file.hasColumn(column) || file.unreadable(row, column) != null
                    || !value.getValue().equals(file.value(row, column))) {
                throw invalidValue(value.getKey(), formats.get(value.getKey()));
            }
        }
    }

    /** 그 형식의 값을 어떻게 적는가. */
    private static String expected(ValueFormat format) {
        return switch (format) {
            case INTEGER -> "정수를 숫자로 적으세요 (예: 12).";
            case DECIMAL -> "수를 숫자와 소수점의 글자로 적으세요 (예: \"0.75\". 소수점이 있는 수는 글자로 보냅니다).";
            case DATE -> "날짜를 2026-03-01 의 모양으로 적으세요.";
            case BOOLEAN -> "true 나 false 로 적으세요.";
            case STRING -> "글자로 적으세요. 빈칸만으로는 적을 수 없고, 캐리지 리턴 (CR)과 저장하지 못하는 글자는 쓸 수 없습니다"
                    + " (여러 줄이면 줄바꿈을 LF 로만 적으세요).";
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
        // 속성의 이름은 Pack 안에서 하나다 (D6 5절). 그래도 같은 이름이 둘이면 유형의 이름이 앞선 것으로 정한다.
        List<AttributeDefinition> ordered = new ArrayList<>(pack.attributes());
        ordered.sort((a, b) -> {
            int byName = LinkOrder.compare(a.name(), b.name());
            return byName != 0 ? byName : LinkOrder.compare(a.entityType(), b.entityType());
        });
        TreeMap<String, AttributeDefinition> found = new TreeMap<>(LinkOrder.STRINGS);
        for (AttributeDefinition attribute : ordered) {
            if (lineage.contains(attribute.entityType())) {
                found.putIfAbsent(attribute.name(), attribute);
            }
        }
        return List.copyOf(found.values());
    }

    /** 그 유형의 직접 등록 입력 자료의 이름표: "직접 등록 (유형의 이름표)". */
    private static String sourceLabel(PackDefinition pack, String entityType) {
        String label = entityType;
        for (EntityTypeDefinition type : pack.entityTypes()) {
            if (type.name().equals(entityType) && type.label() != null && !type.label().isBlank()) {
                label = type.label();
            }
        }
        return "직접 등록 (" + label + ")";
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
    static String quoted(String text) {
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
