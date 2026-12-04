package com.altumlab.tabnit.link;

import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.core.EntityRef;
import com.altumlab.tabnit.core.Relation;
import com.altumlab.tabnit.core.RelationQuery;
import com.altumlab.tabnit.pack.EntityTypeDefinition;
import com.altumlab.tabnit.pack.MappedEntityRef;
import com.altumlab.tabnit.pack.MappedRelation;
import com.altumlab.tabnit.pack.MappingDefinition;
import com.altumlab.tabnit.pack.MappingFileFormat;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.RelationTypeDefinition;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 관계를 하나씩 등록한다 (카드 C-27, D3 6절 "직접 등록", D7 4절 "관계 등록", D2 AD-477, AD-535).
 *
 * <p>개체의 등록 ({@link DirectRegistration})과 같은 길이다: 저장소에 바로 쓰지 않고, 엔진이 만든 입력 자료의 변경 묶음
 * 하나로 넣는다. 입력 자료는 관계 유형과 양 끝의 개체 유형마다 하나다. 출처, 변동 이벤트, 근거의 판이 그대로 따라온다.
 *
 * <p>겹치는 관계는 여기서만 자동으로 끝낸다 (판 올리기는 겹치면 거부한다). 같은 관계 (출발, 도착, 유형이 같다)가 그
 * 날에 유효하면 그것을 등록의 적용일로 끝내고 새 관계를 그 날부터 넣는다. 바꾸는 등록이면 도착이 달라도 같은 출발의 같은
 * 유형의 관계를 끝낸다. 누가 넣은 관계든 끝낸다. 끝내는 날은 새 관계의 시작일이다: 종료일은 제외이므로 하루도 비지 않는다.
 *
 * <p>이 묶음의 열 이름과 입력 자료의 이름은 엔진의 것이다: Pack 의 것과 겹치지 않는다 (Pack 의 매핑의 식별자에는 쌍점을
 * 쓸 수 없다).
 */
public final class RelationRegistration {

    /** 관계의 직접 등록 입력 자료의 식별자의 앞머리. */
    public static final String SOURCE_PREFIX = "direct-relation:";

    static final String SOURCE_COLUMN = "f";

    static final String TARGET_COLUMN = "t";

    /**
     * 관계의 도착을 읽는 열. 등록의 줄에는 도착의 키가 있고, 끝내기의 줄에는 비어 있다: 매핑은 끝이 빈 관계를 만들지 않는다.
     * 항목의 키는 두 경우 모두 출발과 도착의 키다 ({@link #SOURCE_COLUMN}, {@link #TARGET_COLUMN}).
     */
    static final String RELATION_TARGET_COLUMN = "o";

    private RelationRegistration() {
    }

    /**
     * 이 등록이 끝낼 관계 하나.
     *
     * @param relation 끝낼 관계. 저장된 그대로다 (기간은 끝내기 전의 것)
     * @param endedOn 끝내는 날: 등록의 적용일
     * @param replaced 도착이 다른 관계를 바꾸느라 끝내는가. 아니면 같은 관계를 다시 등록해 끝내는 것이다
     * @param subject 그 관계의 대상: 출발, 도착, 유형을 이은 글자 (판의 항목이 만든 것의 대상과 같다)
     * @param explicit 끝내기로 끝내는가 (카드 C-33). 아니면 등록이 겹치는 것을 자동으로 끝내는 것이다
     */
    public record Ended(Relation relation, LocalDate endedOn, boolean replaced, String subject, boolean explicit) {
    }

    /**
     * 읽은 등록.
     *
     * @param inputSourceId 그 관계의 직접 등록 입력 자료
     * @param sourceLabel 그 입력 자료의 이름표
     * @param content 변경 묶음의 내용 (행이 하나인 JSON)
     * @param ended 이 등록이 끝낼 관계. 식별자의 글자 코드 순이다. {@link #read} 가 만든 것에는 비어 있다
     */
    public record Registration(String inputSourceId, String sourceLabel, String relationType, EntityRef source,
            EntityRef target, boolean replaceExisting, byte[] content, List<Ended> ended) {

        public Registration {
            content = content.clone();
            ended = List.copyOf(ended);
        }

        @Override
        public byte[] content() {
            return this.content.clone();
        }
    }

    /** 그 관계 유형과 양 끝의 유형의 직접 등록 입력 자료의 식별자. 같은 셋은 늘 같은 식별자다. */
    public static String inputSourceId(String relationType, String sourceType, String targetType) {
        Objects.requireNonNull(relationType, "관계 유형은 반드시 있어야 합니다");
        Objects.requireNonNull(sourceType, "출발 개체의 유형은 반드시 있어야 합니다");
        Objects.requireNonNull(targetType, "도착 개체의 유형은 반드시 있어야 합니다");
        return SOURCE_PREFIX + LinkOrder.join(List.of(relationType, sourceType, targetType));
    }

    /** 관계의 직접 등록 입력 자료인가. */
    public static boolean isDirectRelation(String inputSourceId) {
        return inputSourceId != null && inputSourceId.startsWith(SOURCE_PREFIX);
    }

    /**
     * Pack 의 정의에 그 등록의 입력 자료의 매핑을 더한 정의. 받은 정의는 바꾸지 않는다. 이미 더해져 있으면 그대로 준다.
     * 매핑은 저장하지 않는다: 등록할 때마다 지금의 온톨로지에서 만든다.
     */
    public static PackDefinition withSource(PackDefinition pack, Registration registration) {
        Objects.requireNonNull(pack, "Pack 의 정의는 반드시 있어야 합니다");
        Objects.requireNonNull(registration, "등록은 반드시 있어야 합니다");
        String sourceId = registration.inputSourceId();
        if (pack.mappings().stream().anyMatch(mapping -> mapping.inputSourceId().equals(sourceId))) {
            return pack;
        }
        MappedEntityRef source = new MappedEntityRef(registration.source().entityType(), SOURCE_COLUMN);
        MappedEntityRef target = new MappedEntityRef(registration.target().entityType(), RELATION_TARGET_COLUMN);
        MappingDefinition mapping = new MappingDefinition(sourceId, MappingFileFormat.JSON, null, null, List.of(),
                List.of(SOURCE_COLUMN, TARGET_COLUMN), source, List.of(),
                List.of(new MappedRelation(registration.relationType(), source, target, null, null)),
                registration.sourceLabel());
        List<MappingDefinition> mappings = new ArrayList<>(pack.mappings());
        mappings.add(mapping);
        return new PackDefinition(pack.packId(), pack.label(), pack.defaultMaxDepth(), pack.loadedAt(), pack.entityTypes(),
                pack.relationTypes(), pack.attributes(), pack.localizedLabels(), mappings, pack.rules(), pack.constraints(),
                pack.assignments(), pack.packVersion(), pack.formatVersion());
    }

    /**
     * 등록할 관계를 읽는다. 저장소를 보지 않는다: 유형과 키만 본다.
     *
     * @throws DirectRegistration.RejectedException 그런 관계 유형이나 개체 유형이 없거나, 양 끝의 유형이 그 관계 유형에
     *         맞지 않거나, 키가 틀렸거나, 출발과 도착이 같은 개체일 때. 무엇이 틀렸는지를 담는다
     */
    public static Registration read(PackDefinition pack, String relationType, String sourceType, String sourceKey,
            String targetType, String targetKey, boolean replaceExisting) {
        Objects.requireNonNull(pack, "Pack 의 정의는 반드시 있어야 합니다");
        RelationTypeDefinition definition = pack.relationTypes()
            .stream()
            .filter(type -> type.name().equals(relationType))
            .findFirst()
            .orElseThrow(() -> new DirectRegistration.RejectedException("UNKNOWN_RELATION_TYPE", "relationType",
                    "이 Pack 에 관계 유형 " + relationType + " 이(가) 없습니다. 관계 유형의 이름을 확인하세요."));
        requireType(pack, sourceType, definition.sourceType(), "from.entityType", "출발");
        requireType(pack, targetType, definition.targetType(), "to.entityType", "도착");
        if (!DirectRegistration.readsBackAsKey(sourceKey)) {
            throw invalidKey("from.key");
        }
        if (!DirectRegistration.readsBackAsKey(targetKey)) {
            throw invalidKey("to.key");
        }
        // 길이는 계획기가 보는 것과 같이 본다: 두 키를 항목의 키로 이은 뒤의 글자 수다.
        String itemKey = LinkOrder.join(List.of(sourceKey, targetKey));
        if (itemKey.codePointCount(0, itemKey.length()) > EditionPlanner.MAX_KEY_LENGTH) {
            throw new DirectRegistration.RejectedException("INVALID_KEY", "to.key", "출발과 도착의 키를 이은 글자가 "
                    + EditionPlanner.MAX_KEY_LENGTH + "자를 넘습니다. 키를 확인하세요.");
        }
        EntityRef source = new EntityRef(pack.packId(), sourceType, sourceKey);
        EntityRef target = new EntityRef(pack.packId(), targetType, targetKey);
        if (source.id().equals(target.id())) {
            throw new DirectRegistration.RejectedException("SELF_RELATION", "to.key",
                    "출발과 도착이 같은 개체입니다. 자기 자신과의 관계는 받지 않습니다.");
        }
        byte[] content = content(sourceKey, targetKey, true);
        String label = definition.label() == null || definition.label().isBlank() ? relationType : definition.label();
        return new Registration(inputSourceId(relationType, sourceType, targetType),
                "직접 등록 (관계 " + label + ": " + typeLabel(pack, sourceType) + " → " + typeLabel(pack, targetType) + ")",
                relationType, source, target, replaceExisting, content, List.of());
    }

    /**
     * 등록할 관계를 읽고, 받을 수 있는지 보고, 끝낼 관계를 가린다. 부르는 쪽은 그 Pack 의 판 처리를 하나씩 하게 잡은
     * 채로 이것과 투입을 이어 부른다.
     *
     * <p>양 끝의 개체는 있어야 한다 (관계의 끝으로 개체를 만들지 않는다: 등록은 있는 개체를 잇는다). 함께 등록하는
     * 개체는 있는 것으로 본다.
     *
     * <p>끝낼 관계: 등록의 적용일에 유효한, 같은 출발의 같은 유형의 관계 가운데 도착이 같은 것 (같은 관계). 바꾸는
     * 등록이면 도착이 다른 것도. 그 날 시작한 관계는 끝낼 수 없다 (종료일은 시작일보다 뒤여야 한다): 같은 관계이면
     * 등록을 받지 않고, 바꾸는 등록의 도착이 다른 관계이면 그것도 받지 않는다. 종료일이 이미 적힌 관계는 건드리지
     * 않는다 (한 번 넣은 종료일은 바꾸지 않는다): 같은 관계이면 겹치므로 등록을 받지 않는다. **적용일 뒤에 시작하는 같은
     * 관계가 이미 있으면 등록을 받지 않는다** (그 날부터 같은 관계가 둘이 된다. 카드 C-32).
     *
     * @param effectiveDate 등록의 적용일. 새 관계는 이 날부터 유효하다
     * @param pendingEntityIds 이 요청이 함께 등록하는 개체의 식별자
     * @throws DirectRegistration.RejectedException 읽을 수 없거나 (읽을 때의 코드), 끝의 개체가 없거나
     *         (RELATION_END_NOT_FOUND), 끝낼 수 없는 관계와 겹칠 때 (RELATION_NOT_ENDABLE)
     */
    public static Registration prepare(PackDefinition pack, String relationType, String sourceType, String sourceKey,
            String targetType, String targetKey, boolean replaceExisting, LocalDate effectiveDate, EntityQuery entities,
            RelationQuery relations, Collection<String> pendingEntityIds) {
        Objects.requireNonNull(effectiveDate, "적용일은 반드시 있어야 합니다");
        Objects.requireNonNull(entities, "개체를 묻는 곳은 반드시 있어야 합니다");
        Objects.requireNonNull(relations, "관계를 묻는 곳은 반드시 있어야 합니다");
        Objects.requireNonNull(pendingEntityIds, "함께 등록하는 개체의 모음은 반드시 있어야 합니다 (없으면 빈 모음)");
        Registration read = read(pack, relationType, sourceType, sourceKey, targetType, targetKey, replaceExisting);
        boolean sourceStored = entities.find(read.source().id()).isPresent();
        if (!sourceStored && !pendingEntityIds.contains(read.source().id())) {
            throw missingEnd("from.key", sourceType, sourceKey);
        }
        if (entities.find(read.target().id()).isEmpty() && !pendingEntityIds.contains(read.target().id())) {
            throw missingEnd("to.key", targetType, targetKey);
        }
        // 식별자 순으로 본다: 걸리는 것이 여럿이어도 알리는 것이 늘 같다.
        TreeMap<String, Ended> ended = new TreeMap<>(LinkOrder.STRINGS);
        if (sourceStored) {
            TreeMap<String, Relation> valid = new TreeMap<>(LinkOrder.STRINGS);
            // 그 날 유효한 것과 그 뒤에 시작하는 것을 함께 본다 (카드 C-32, D2 AD-536).
            for (Relation relation : relations.relationsInEffectFrom(read.source().id(), effectiveDate)) {
                if (relation.sourceEntityId().equals(read.source().id()) && relation.relationType().equals(relationType)) {
                    valid.put(relation.id(), relation);
                }
            }
            for (Relation relation : valid.values()) {
                boolean same = relation.targetEntityId().equals(read.target().id());
                if (relation.period().from().isAfter(effectiveDate)) {
                    // 적용일 뒤에 시작하는 관계다. 같은 관계이면 그 날부터 두 줄이 된다: 받지 않는다. 도착이 다른 관계는
                    // 겹침이 아니다: 바꾸는 등록이어도 아직 시작하지 않은 것은 건드리지 않는다.
                    if (same) {
                        throw new DirectRegistration.RejectedException("RELATION_NOT_ENDABLE", "effectiveDate",
                                "같은 관계가 이 등록의 적용일 (" + effectiveDate + ") 뒤인 " + relation.period().from()
                                        + " 에 시작하게 이미 들어 있습니다 (입력 자료 " + relation.provenance().inputSourceId() + " 의 "
                                        + relation.provenance().editionNo() + "번째 판). 지금 넣으면 그 날부터 같은 관계가 둘이 됩니다."
                                        + " 적용일을 그 날 뒤로 다시 보내거나, 그 입력 자료에서 그 관계를 고치세요.");
                    }
                    continue;
                }
                if (!same && !replaceExisting) {
                    continue;
                }
                if (relation.period().to() != null) {
                    if (same) {
                        throw new DirectRegistration.RejectedException("RELATION_NOT_ENDABLE", "effectiveDate",
                                "같은 관계가 이미 있고 종료일 (" + relation.period().to() + ")이 적혀 있습니다. 한 번 넣은 종료일은"
                                        + " 바꾸지 않습니다. 그 종료일이나 그 뒤의 날을 적용일로 다시 보내세요.");
                    }
                    // 도착이 다른 관계는 적힌 날에 스스로 끝난다. 건드리지 않는다.
                    continue;
                }
                if (!relation.period().from().isBefore(effectiveDate)) {
                    throw new DirectRegistration.RejectedException("RELATION_NOT_ENDABLE", "effectiveDate",
                            (same ? "같은 관계가" : "바꿀 관계 (" + relation.targetEntityId() + " 로 가는 것)가") + " 이 등록의 적용일 ("
                                    + effectiveDate + ")에 시작했습니다. 시작한 날에는 끝낼 수 없습니다. 적용일을 그 뒤의 날로 다시"
                                    + " 보내세요.");
                }
                ended.put(relation.id(), new Ended(relation, effectiveDate, !same, null, false));
            }
            // 끝낼 관계의 대상을 적어 둔다: 도착 개체의 유형과 키는 저장된 개체에서 읽는다.
            TreeMap<String, EntityRef> targets = new TreeMap<>(LinkOrder.STRINGS);
            List<String> targetIds = ended.values().stream().map(end -> end.relation().targetEntityId()).toList();
            if (!targetIds.isEmpty()) {
                entities.findAll(targetIds).forEach(ref -> targets.put(ref.id(), ref));
            }
            for (Ended end : new ArrayList<>(ended.values())) {
                EntityRef to = targets.get(end.relation().targetEntityId());
                if (to == null) {
                    throw new IllegalStateException("끝낼 관계의 도착 개체를 읽지 못했습니다: " + end.relation().targetEntityId());
                }
                ended.put(end.relation().id(), new Ended(end.relation(), end.endedOn(), end.replaced(),
                        EditionPlanner.relationSubject(read.source(), to, relationType), false));
            }
        }
        return new Registration(read.inputSourceId(), read.sourceLabel(), read.relationType(), read.source(), read.target(),
                replaceExisting, read.content(), new ArrayList<>(ended.values()));
    }

    /**
     * 관계 하나를 끝낸다 (카드 C-33, D3 6절 "직접 등록", D2 AD-537). 그 날 유효한 그 관계 (출발, 도착, 유형이 같다)를
     * 누가 넣었든 모두 끝낸다. 끝내기도 그 관계의 직접 등록 입력 자료의 변경 묶음 하나다: 도착의 칸이 빈 줄 하나이고,
     * 관계를 넣지 않고 끝내기만 한다. 변동 이벤트 하나가 된다.
     *
     * @param effectiveDate 끝내는 날. 그 날부터 유효하지 않다
     * @throws DirectRegistration.RejectedException 읽을 수 없거나 (읽을 때의 코드), 끝의 개체가 없거나
     *         (RELATION_END_NOT_FOUND), 그 날 유효한 그 관계가 없거나 (RELATION_NOT_FOUND), 끝낼 수 없을 때
     *         (RELATION_NOT_ENDABLE: 그 날 시작했다, 종료일이 이미 적혀 있다)
     */
    public static Registration prepareEnd(PackDefinition pack, String relationType, String sourceType, String sourceKey,
            String targetType, String targetKey, LocalDate effectiveDate, EntityQuery entities, RelationQuery relations) {
        Objects.requireNonNull(effectiveDate, "적용일은 반드시 있어야 합니다");
        Objects.requireNonNull(entities, "개체를 묻는 곳은 반드시 있어야 합니다");
        Objects.requireNonNull(relations, "관계를 묻는 곳은 반드시 있어야 합니다");
        Registration read = read(pack, relationType, sourceType, sourceKey, targetType, targetKey, false);
        if (entities.find(read.source().id()).isEmpty()) {
            throw missingEnd("from.key", sourceType, sourceKey);
        }
        if (entities.find(read.target().id()).isEmpty()) {
            throw missingEnd("to.key", targetType, targetKey);
        }
        String subject = EditionPlanner.relationSubject(read.source(), read.target(), relationType);
        TreeMap<String, Ended> ended = new TreeMap<>(LinkOrder.STRINGS);
        for (Relation relation : relations.relationsAsOf(read.source().id(), effectiveDate)) {
            if (!relation.sourceEntityId().equals(read.source().id()) || !relation.relationType().equals(relationType)
                    || !relation.targetEntityId().equals(read.target().id())) {
                continue;
            }
            if (relation.period().to() != null) {
                throw new DirectRegistration.RejectedException("RELATION_NOT_ENDABLE", "effectiveDate", "그 관계에는 종료일 ("
                        + relation.period().to() + ")이 이미 적혀 있습니다. 한 번 넣은 종료일은 바꾸지 않습니다.");
            }
            if (!relation.period().from().isBefore(effectiveDate)) {
                throw new DirectRegistration.RejectedException("RELATION_NOT_ENDABLE", "effectiveDate", "그 관계는 끝내려는 날 ("
                        + effectiveDate + ")에 시작했습니다. 시작한 날에는 끝낼 수 없습니다. 그 뒤의 날로 다시 보내세요.");
            }
            ended.put(relation.id(), new Ended(relation, effectiveDate, false, subject, true));
        }
        if (ended.isEmpty()) {
            throw new DirectRegistration.RejectedException("RELATION_NOT_FOUND", "to.key", "끝내려는 날 (" + effectiveDate
                    + ")에 유효한 그 관계가 없습니다. 출발과 도착과 관계 유형, 날짜를 확인하세요.");
        }
        return new Registration(read.inputSourceId(), read.sourceLabel(), read.relationType(), read.source(), read.target(), false,
                content(sourceKey, targetKey, false), new ArrayList<>(ended.values()));
    }

    /** 행이 하나인 JSON 의 묶음. 끝내기의 줄은 관계의 도착의 칸이 비어 있다. */
    private static byte[] content(String sourceKey, String targetKey, boolean register) {
        return ("[{" + DirectRegistration.quoted(SOURCE_COLUMN) + ':' + DirectRegistration.quoted(sourceKey) + ','
                + DirectRegistration.quoted(TARGET_COLUMN) + ':' + DirectRegistration.quoted(targetKey) + ','
                + DirectRegistration.quoted(RELATION_TARGET_COLUMN) + ':' + (register ? DirectRegistration.quoted(targetKey) : "null")
                + "}]")
            .getBytes(StandardCharsets.UTF_8);
    }

    /** 계획이 볼 것: 이 등록이 지금 끝낼 관계와 그 까닭. */
    static TreeMap<String, RegisteredRelations.EndNow> endNow(List<Ended> ended) {
        TreeMap<String, RegisteredRelations.EndNow> now = new TreeMap<>(LinkOrder.STRINGS);
        for (Ended end : ended) {
            Relation relation = end.relation();
            now.put(relation.id(),
                    new RegisteredRelations.EndNow(end.explicit() ? "ENDED" : end.replaced() ? "REPLACED" : "SAME_RELATION",
                            relation.sourceEntityId() + " → " + relation.targetEntityId() + " (" + relation.relationType() + ")",
                            relation.period().from() + "~" + end.endedOn() + ". 넣은 것: 입력 자료 "
                                    + relation.provenance().inputSourceId() + " 의 " + relation.provenance().editionNo()
                                    + "번째 판",
                            end.subject(), relation.sourceEntityId(), relation.targetEntityId(), relation.relationType(),
                            relation.period().from()));
        }
        return now;
    }

    private static void requireType(PackDefinition pack, String given, String wanted, String field, String role) {
        TreeMap<String, EntityTypeDefinition> types = new TreeMap<>(LinkOrder.STRINGS);
        pack.entityTypes().forEach(type -> types.put(type.name(), type));
        if (given == null || !types.containsKey(given)) {
            throw new DirectRegistration.RejectedException("UNKNOWN_ENTITY_TYPE", field,
                    "이 Pack 에 개체 유형 " + given + " 이(가) 없습니다. 유형의 이름을 확인하세요.");
        }
        // 그 유형이거나 그 하위 유형이어야 한다. 상위 유형을 위로 따라가 본다 (돌아오는 정의가 있어도 끝난다).
        TreeSet<String> seen = new TreeSet<>(LinkOrder.STRINGS);
        List<String> queue = new ArrayList<>(List.of(given));
        while (!queue.isEmpty()) {
            String name = queue.remove(0);
            if (!seen.add(name)) {
                continue;
            }
            if (name.equals(wanted)) {
                return;
            }
            EntityTypeDefinition type = types.get(name);
            if (type != null) {
                queue.addAll(type.parents());
            }
        }
        throw new DirectRegistration.RejectedException("RELATION_TYPE_MISMATCH", field, "이 관계 유형의 " + role + " 개체는 유형 "
                + wanted + " (이나 그 하위 유형)이어야 합니다: " + given + ". 유형을 확인하세요.");
    }

    private static String typeLabel(PackDefinition pack, String entityType) {
        for (EntityTypeDefinition type : pack.entityTypes()) {
            if (type.name().equals(entityType) && type.label() != null && !type.label().isBlank()) {
                return type.label();
            }
        }
        return entityType;
    }

    private static DirectRegistration.RejectedException invalidKey(String field) {
        return new DirectRegistration.RejectedException("INVALID_KEY", field,
                "키가 없거나 틀렸습니다. 앞뒤에 빈칸이 없고 가운데에 줄바꿈 (CR)이 없는, 저장할 수 있는 글자여야 합니다.");
    }

    private static DirectRegistration.RejectedException missingEnd(String field, String entityType, String key) {
        return new DirectRegistration.RejectedException("RELATION_END_NOT_FOUND", field, "유형 " + entityType + " 의 키 " + key
                + " 인 개체가 없습니다. 관계는 있는 개체 사이에만 등록합니다. 개체를 먼저 등록하거나 키를 확인하세요.");
    }
}
