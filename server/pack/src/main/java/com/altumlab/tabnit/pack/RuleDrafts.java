package com.altumlab.tabnit.pack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 규칙의 작업 사본 (카드 B-38, D2 AD-566, D6 9절 "규칙의 작업 사본").
 *
 * <p>화면에서 규칙을 고쳐 배포하는 길이다: 작업 사본을 만들고, 규칙을 고치고, 검토를 청하고, 쓴 사람이 아닌 사람이
 * 승인하면 배포한다. 배포는 Pack 의 새 버전의 적재다: 가장 최근 적재의 보관한 정의 파일 (D2 AD-540)에서 규칙 파일만
 * 작업 사본의 것으로 바꾸고 버전을 올려, Pack 을 읽는 길로 다시 읽어 적재한다. 그래서 화면에서 고친 규칙도 파일로 적은
 * 규칙과 같은 검증을 거치고, 적재 이력에 남고, 되돌릴 수 있다. 서버의 Pack 폴더는 보지도 고치지도 않는다.
 *
 * <p>작업 사본은 늘 읽히는 규칙이다: 틀린 규칙은 받지 않는다. 엔진은 작업 사본을 보지 않는다.
 *
 * <p><b>정의의 변경 셋도 함께 담는다</b> (카드 B-47, D2 AD-582): 있는 개체 유형에 속성 더하기, 이름표 고치기, 가릴 속성의
 * 표시. 정의를 고치면 온톨로지 파일을 정의에서 다시 쓴 글 ({@link OntologyWriter})을 담고, 읽을 때 보관한 온톨로지 파일을
 * 그 글로 바꾼다. 지문에 그 글이 들고, 고친 사람은 쓴 사람에 든다 (스스로 승인하지 못한다).
 */
public class RuleDrafts {

    private static final Pattern VERSION_LINE = Pattern.compile("(tabnit:packVersion\\s+\")([^\"]*)(\")");

    private final JdbcTemplate jdbc;

    private final PackTables tables;

    private final PackLoader loader;

    private final TransactionTemplate transaction;

    public RuleDrafts(DataSource dataSource) {
        Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다");
        this.jdbc = new JdbcTemplate(dataSource);
        this.tables = new PackTables(jdbc);
        this.loader = new PackLoader(dataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    /**
     * 배포하면 어떻게 될지.
     *
     * @param check 적재의 결과 (새 버전, 앞의 버전, 바뀌는 것의 수). 지문은 바꾼 묶음의 해시다
     * @param definition 배포하면 적재될 정의. 저장된 것이 아니다
     */
    public record Preview(PackLoadCheck check, PackDefinition definition) {
    }

    /**
     * 그 Pack 의 작업 사본. 없으면 비어 있다.
     *
     * @throws RuleDraftRejectedException 작업 사본을 만든 뒤에 Pack 이 다시 적재됐을 때 (PACK_CHANGED, 카드 B-48). 그 작업
     *         사본은 지금의 정의 파일과 함께 읽지 않는다 (맞지 않아 엉뚱한 까닭으로 읽히지 않을 수 있다): 버리고 새로 만든다
     */
    public Optional<RuleDraft> find(String packId, Instant readAt) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(readAt, "읽는 때는 반드시 있어야 합니다");
        Optional<Row> row = guarded(packId, () -> row(packId));
        row.ifPresent(found -> guarded(packId, () -> {
            requireBase(found, packId);
            return found;
        }));
        return row.map(found -> draft(found, workspace(packId, found.rulesText(), found.tablesText(), found.ontologyText(), null, readAt, false).definition()));
    }

    /**
     * 작업 사본을 만든다. 규칙은 지금 적재된 것 그대로다.
     *
     * @throws RuleDraftRejectedException Pack 이 없거나, 작업 사본이 이미 있거나, 보관한 정의 파일이 없을 때
     */
    public RuleDraft create(String packId, String createdBy, Instant createdAt) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(createdAt, "만든 때는 반드시 있어야 합니다");
        PackLoadRequests.requireActor(createdBy);
        PackDefinition stored = guarded(packId, () -> tables.read(packId)).orElseThrow(() -> noPack(packId));
        String text = RuleWriter.write(stored);
        // 쓴 것이 보관한 정의와 함께 읽히는지, 버전을 올릴 수 있는지를 먼저 본다 (보관한 것이 없거나 pack.ttl 의 버전의
        // 줄을 찾지 못하면 다 고친 뒤가 아니라 여기서 알린다).
        workspace(packId, text, DecisionTableWriter.write(packId, stored.decisionTables()), null, nextVersion(packId), createdAt, false);
        return write(packId, () -> {
            PackLoadRequests.lock(jdbc, packId);
            if (row(packId).isPresent()) {
                throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.EXISTS, "Pack " + packId
                        + " 의 작업 사본이 이미 있습니다. 그 작업 사본을 이어서 고치거나, 버린 뒤에 새로 만드세요.");
            }
            PackDefinition now = tables.read(packId).orElseThrow(() -> noPack(packId));
            jdbc.update("""
                    insert into rule_draft (pack_id, base_version, status, created_by, created_at, rules_text, tables_text)
                    values (?, ?, 'DRAFT', ?, ?, ?, ?)
                    """, packId, now.packVersion(), createdBy, Timestamp.from(createdAt), RuleWriter.write(now),
                    DecisionTableWriter.write(packId, now.decisionTables()));
            return draft(row(packId).orElseThrow(), now);
        });
    }

    /**
     * 규칙 하나를 넣는다. 같은 번호의 규칙이 있으면 바꾸고 없으면 더한다. 반려된 작업 사본은 초안으로 돌아간다.
     *
     * @throws PackInvalidException 그 규칙을 넣으면 Pack 이 읽히지 않을 때. 문제 전부를 담는다. 작업 사본은 그대로다
     * @throws RuleDraftRejectedException 작업 사본이 없거나 고칠 수 없는 상태일 때
     */
    public RuleDraft saveRule(String packId, RuleDefinition rule, String changedBy, Instant changedAt) {
        Objects.requireNonNull(rule, "규칙은 반드시 있어야 합니다");
        return change(packId, changedBy, changedAt, current -> {
            List<RuleDefinition> rules = current.rules();
            RuleDefinition before = rules.stream().filter(one -> one.ruleNo().equals(rule.ruleNo())).findFirst().orElse(null);
            List<RuleDefinition> next = new ArrayList<>(rules);
            RuleDraft.ChangeKind kind;
            if (before == null) {
                next.add(rule);
                kind = RuleDraft.ChangeKind.ADDED;
            }
            else if (before.equals(rule)) {
                return null;
            }
            else {
                next.set(rules.indexOf(before), rule);
                // 켜고 끈 것만 다르면 그렇게 적는다.
                kind = before.enabled() != rule.enabled() && (before.enabled() ? before : before.asEnabled())
                    .equals(rule.enabled() ? rule : rule.asEnabled())
                            ? (rule.enabled() ? RuleDraft.ChangeKind.ENABLED : RuleDraft.ChangeKind.DISABLED)
                            : RuleDraft.ChangeKind.CHANGED;
            }
            return new Edit(next, current.decisionTables(), kind, rule.ruleNo(), rule.label());
        });
    }

    /**
     * 속성 하나를 넣는다 (카드 B-47, D2 AD-582). 없는 이름이면 그 개체 유형에 더한다. 있는 속성이면 이름표와 가릴 속성의 표시를
     * 바꾼다: 형식과 개체 유형은 바꾸지 못한다 (이미 들어온 값이 어긋난다). 반려된 작업 사본은 초안으로 돌아간다.
     *
     * @throws PackInvalidException 그 속성을 넣으면 Pack 이 읽히지 않을 때 (없는 유형, 표시 이름이나 키의 열로 쓰는 속성을 가릴
     *         속성으로 켠 것 따위). 문제 전부를 담는다. 작업 사본은 그대로다
     * @throws RuleDraftRejectedException 있는 속성의 형식이나 유형을 바꾸려 했거나, 작업 사본이 없거나 고칠 수 없는 상태일 때
     */
    public RuleDraft saveAttribute(String packId, AttributeDefinition attribute, String changedBy, Instant changedAt) {
        Objects.requireNonNull(attribute, "속성은 반드시 있어야 합니다");
        return saveAttribute(packId, attribute.name(), attribute.label(), attribute.entityType(), attribute.valueFormat(),
                attribute.sensitive(), changedBy, changedAt);
    }

    /**
     * 속성 하나를 넣는다. 가릴 속성의 표시를 주지 않을 수 있다.
     *
     * @param sensitive 가릴 속성인가. null 이면 있는 속성은 지금의 표시 그대로 두고 (이름표만 고치려다 가림이 풀리지 않게
     *        한다), 새 속성은 가리지 않는다
     * @see #saveAttribute(String, AttributeDefinition, String, Instant) 예외는 같다
     */
    public RuleDraft saveAttribute(String packId, String name, String label, String entityType, ValueFormat valueFormat,
            Boolean sensitive, String changedBy, Instant changedAt) {
        return saveAttribute(packId, null, name, label, entityType, valueFormat, sensitive, changedBy, changedAt);
    }

    /**
     * 위와 같고, 요청의 뜻을 받는다 (카드 B-50, D2 AD-587).
     *
     * @param intent 새로 더하는가 (그 이름의 속성이 이미 있으면 거부한다: 있는 속성의 이름표와 가림이 말없이 바뀌지 않게
     *        한다), 있는 것을 고치는가 (없으면 거부한다). null 이면 가리지 않는다 (있으면 고치고 없으면 더한다)
     */
    public RuleDraft saveAttribute(String packId, RuleDraft.AttributeIntent intent, String name, String label, String entityType,
            ValueFormat valueFormat, Boolean sensitive, String changedBy, Instant changedAt) {
        Objects.requireNonNull(name, "속성의 이름은 반드시 있어야 합니다");
        Objects.requireNonNull(label, "이름표는 반드시 있어야 합니다");
        Objects.requireNonNull(entityType, "개체 유형은 반드시 있어야 합니다");
        Objects.requireNonNull(valueFormat, "값의 형식은 반드시 있어야 합니다");
        return change(packId, changedBy, changedAt, current -> {
            AttributeDefinition before = current.attributes().stream().filter(one -> one.name().equals(name)).findFirst().orElse(null);
            List<AttributeDefinition> next = new ArrayList<>(current.attributes());
            String noted = label;
            if (intent == RuleDraft.AttributeIntent.ADD && before != null) {
                throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.DEFINITION_NOT_EDITABLE, "속성 " + name
                        + " 은(는) 이미 있습니다. 다른 이름으로 더하거나, 그 속성의 이름표나 가릴 속성의 표시를 고치세요.");
            }
            if (intent == RuleDraft.AttributeIntent.UPDATE && before == null) {
                throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.DEFINITION_NOT_EDITABLE, "속성 " + name
                        + " 이(가) 작업 사본의 정의에 없습니다. 이름을 확인하거나 새로 더하세요.");
            }
            if (before == null) {
                // 온톨로지의 이름은 한 공간이다: 유형이나 관계 유형의 이름과 겹치면 받지 않는다.
                if (current.entityTypes().stream().anyMatch(type -> type.name().equals(name))
                        || current.relationTypes().stream().anyMatch(relation -> relation.name().equals(name))) {
                    throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.DEFINITION_NOT_EDITABLE, "이름 " + name
                            + " 은(는) 이미 개체 유형이나 관계 유형의 이름입니다. 다른 이름으로 더하세요.");
                }
                boolean hide = Boolean.TRUE.equals(sensitive);
                next.add(new AttributeDefinition(name, label, entityType, valueFormat, null, hide));
                noted = label + (hide ? " (가릴 속성: 켬)" : "");
            }
            else {
                // 이 작업 사본에서 더한 속성 (적재된 적이 없다)은 형식과 개체 유형도 바꾼다: 들어온 값이 없다.
                boolean loaded = loadedAttribute(packId, name);
                if (loaded && (before.valueFormat() != valueFormat || !before.entityType().equals(entityType))) {
                    throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.DEFINITION_NOT_EDITABLE, "속성 "
                            + name + " 의 형식이나 개체 유형은 바꿀 수 없습니다 (이미 들어온 값이 어긋납니다). 이름표와 가릴"
                            + " 속성의 표시만 고치거나, 새 이름의 속성을 더하세요.");
                }
                boolean hide = sensitive == null ? before.sensitive() : sensitive;
                if (hide && before.mapGroupLevel() != null) {
                    throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.DEFINITION_NOT_EDITABLE, "속성 "
                            + name + " 은(는) 지도를 묶는 속성이라 가릴 속성으로 켤 수 없습니다 (묶음의 이름으로 값이 드러납니다).");
                }
                // 지도를 묶는 단계는 화면에서 고치지 않는다: 있던 것을 그대로 둔다.
                AttributeDefinition kept = new AttributeDefinition(before.name(), label, entityType, valueFormat,
                        before.mapGroupLevel(), hide);
                if (kept.equals(before)) {
                    return null;
                }
                next.set(current.attributes().indexOf(before), kept);
                // 가림을 켜고 끈 것은 기록에 따로 적는다: 검토하는 사람이 이름표를 고친 것과 가를 수 있게 한다.
                noted = label + (hide == before.sensitive() ? "" : hide ? " (가릴 속성: 켬)" : " (가릴 속성: 끔)");
            }
            return new Edit(current.rules(), current.decisionTables(), RuleDraft.ChangeKind.ATTRIBUTE_SAVED, name, noted,
                    OntologyWriter.write(packId, current.entityTypes(), current.relationTypes(), next, current.localizedLabels()));
        });
    }

    /** 그 이름의 속성이 지금 적재된 정의에 있는가. */
    private boolean loadedAttribute(String packId, String name) {
        return tables.read(packId).orElseThrow(() -> noPack(packId)).attributes().stream().anyMatch(one -> one.name().equals(name));
    }

    /**
     * 이 작업 사본에서 더한 속성을 지운다 (카드 B-50, D2 AD-587). 적재된 속성은 지우지 못한다 (들어온 값이 있다).
     *
     * @throws RuleDraftRejectedException 그런 속성이 없거나, 적재된 속성이거나, 작업 사본이 없거나 고칠 수 없는 상태일 때
     * @throws PackInvalidException 그 속성을 작업 사본의 규칙이 쓰고 있을 때 (지우면 Pack 이 읽히지 않는다)
     */
    public RuleDraft removeAttribute(String packId, String name, String changedBy, Instant changedAt) {
        Objects.requireNonNull(name, "속성의 이름은 반드시 있어야 합니다");
        return change(packId, changedBy, changedAt, current -> {
            AttributeDefinition before = current.attributes().stream().filter(one -> one.name().equals(name)).findFirst()
                .orElseThrow(() -> new RuleDraftRejectedException(RuleDraftRejectedException.Reason.DEFINITION_NOT_EDITABLE,
                        "속성 " + name + " 이(가) 작업 사본의 정의에 없습니다. 이름을 확인하세요."));
            if (loadedAttribute(packId, name)) {
                throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.DEFINITION_NOT_EDITABLE, "속성 " + name
                        + " 은(는) 적재된 속성이라 지울 수 없습니다 (이미 들어온 값이 있을 수 있습니다). 지우는 것은 이 작업 사본에서"
                        + " 더한 속성뿐입니다.");
            }
            List<AttributeDefinition> next = new ArrayList<>(current.attributes());
            next.remove(before);
            return new Edit(current.rules(), current.decisionTables(), RuleDraft.ChangeKind.ATTRIBUTE_REMOVED, name, before.label(),
                    OntologyWriter.write(packId, current.entityTypes(), current.relationTypes(), next, current.localizedLabels()));
        });
    }

    /**
     * 개체 유형이나 관계 유형, 속성의 이름표를 고친다 (카드 B-47, D2 AD-582). 이름 (식별자)은 바꾸지 못한다.
     *
     * @throws RuleDraftRejectedException 그런 이름의 것이 없거나, 작업 사본이 없거나 고칠 수 없는 상태일 때
     * @throws PackInvalidException 그 이름표로는 Pack 이 읽히지 않을 때 (빈 이름표 따위)
     */
    public RuleDraft saveLabel(String packId, RuleDraft.Labeled kind, String name, String label, String changedBy, Instant changedAt) {
        Objects.requireNonNull(kind, "종류는 반드시 있어야 합니다");
        Objects.requireNonNull(name, "이름은 반드시 있어야 합니다");
        Objects.requireNonNull(label, "이름표는 반드시 있어야 합니다");
        return change(packId, changedBy, changedAt, current -> {
            List<EntityTypeDefinition> types = new ArrayList<>(current.entityTypes());
            List<RelationTypeDefinition> relations = new ArrayList<>(current.relationTypes());
            List<AttributeDefinition> attributes = new ArrayList<>(current.attributes());
            boolean found = false;
            boolean changed = false;
            switch (kind) {
                case ENTITY_TYPE -> {
                    for (int i = 0; i < types.size(); i++) {
                        EntityTypeDefinition one = types.get(i);
                        if (one.name().equals(name)) {
                            found = true;
                            changed = !one.label().equals(label);
                            types.set(i, new EntityTypeDefinition(one.name(), label, one.parents(), one.displayNameAttribute()));
                        }
                    }
                }
                case RELATION_TYPE -> {
                    for (int i = 0; i < relations.size(); i++) {
                        RelationTypeDefinition one = relations.get(i);
                        if (one.name().equals(name)) {
                            found = true;
                            changed = !one.label().equals(label);
                            relations.set(i, new RelationTypeDefinition(one.name(), label, one.sourceType(), one.targetType(),
                                    one.impactDirection()));
                        }
                    }
                }
                case ATTRIBUTE -> {
                    for (int i = 0; i < attributes.size(); i++) {
                        AttributeDefinition one = attributes.get(i);
                        if (one.name().equals(name)) {
                            found = true;
                            changed = !one.label().equals(label);
                            attributes.set(i, new AttributeDefinition(one.name(), label, one.entityType(), one.valueFormat(),
                                    one.mapGroupLevel(), one.sensitive()));
                        }
                    }
                }
            }
            if (!found) {
                throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.DEFINITION_NOT_EDITABLE,
                        "작업 사본의 정의에 " + name + " 이(가) 없습니다. 이름을 확인하세요. 이름 (식별자)은 바꿀 수 없습니다.");
            }
            if (!changed) {
                return null;
            }
            return new Edit(current.rules(), current.decisionTables(),
                    kind == RuleDraft.Labeled.ATTRIBUTE ? RuleDraft.ChangeKind.ATTRIBUTE_SAVED : RuleDraft.ChangeKind.LABEL_CHANGED, name,
                    label, OntologyWriter.write(packId, types, relations, attributes, current.localizedLabels()));
        });
    }

    /**
     * 개체 유형 하나를 작업 사본의 정의에 더한다 (카드 N-07). 표시 이름의 속성은 적지 않는다: 상위 유형이 있으면 그 값을
     * 받는다. 이름표는 {@link #saveLabel} 로 고친다. 그 밖의 것을 고치려면 지우고 다시 더한다.
     *
     * @param parents 상위 유형의 이름. 작업 사본의 정의에 있는 유형이어야 한다. 없으면 빈 목록
     * @throws RuleDraftRejectedException 이름이나 이름표가 비었거나, 이름이 이미 있거나 (유형, 관계 유형, 속성의 이름은 한
     *         공간이다), 상위 유형이 없거나, 작업 사본이 없거나 고칠 수 없는 상태일 때
     * @throws PackInvalidException 그 유형을 넣으면 Pack 이 읽히지 않을 때. 작업 사본은 그대로다
     */
    public RuleDraft addEntityType(String packId, String name, String label, List<String> parents, String changedBy,
            Instant changedAt) {
        Objects.requireNonNull(name, "개체 유형의 이름은 반드시 있어야 합니다");
        Objects.requireNonNull(label, "이름표는 반드시 있어야 합니다");
        Objects.requireNonNull(parents, "상위 유형의 목록은 반드시 있어야 합니다");
        return change(packId, changedBy, changedAt, current -> {
            requireNewName(current, "개체 유형", name, label);
            List<String> above = parents.stream().distinct().sorted(PackOrder.STRINGS).toList();
            for (String parent : above) {
                if (parent.equals(name) || current.entityTypes().stream().noneMatch(type -> type.name().equals(parent))) {
                    throw notEditable("상위 유형 " + parent + " 이(가) 작업 사본의 정의에 없습니다. 있는 개체 유형의 이름을 적으세요.");
                }
            }
            List<EntityTypeDefinition> next = new ArrayList<>(current.entityTypes());
            next.add(new EntityTypeDefinition(name, label, above, null));
            return new Edit(current.rules(), current.decisionTables(), RuleDraft.ChangeKind.ENTITY_TYPE_ADDED, name, label,
                    OntologyWriter.write(packId, next, current.relationTypes(), current.attributes(), current.localizedLabels()));
        });
    }

    /**
     * 이 작업 사본에서 더한 개체 유형을 지운다 (카드 N-07). 적재된 유형은 지우지 못한다 (들어온 개체가 있을 수 있다).
     *
     * @throws RuleDraftRejectedException 그런 유형이 없거나, 적재된 유형이거나, 다른 유형의 상위 유형이거나 관계 유형의
     *         출발이나 도착이거나 속성이 걸려 있거나, 작업 사본이 없거나 고칠 수 없는 상태일 때
     * @throws PackInvalidException 그 유형을 작업 사본의 규칙이 쓰고 있을 때 (지우면 Pack 이 읽히지 않는다)
     */
    public RuleDraft removeEntityType(String packId, String name, String changedBy, Instant changedAt) {
        Objects.requireNonNull(name, "개체 유형의 이름은 반드시 있어야 합니다");
        return change(packId, changedBy, changedAt, current -> {
            EntityTypeDefinition before = current.entityTypes().stream().filter(one -> one.name().equals(name)).findFirst()
                .orElseThrow(() -> notEditable("개체 유형 " + name + " 이(가) 작업 사본의 정의에 없습니다. 이름을 확인하세요."));
            PackDefinition loaded = tables.read(packId).orElseThrow(() -> noPack(packId));
            if (loaded.entityTypes().stream().anyMatch(one -> one.name().equals(name))) {
                throw notEditable("개체 유형 " + name + " 은(는) 적재된 유형이라 지울 수 없습니다 (이미 들어온 개체가 있을 수"
                        + " 있습니다). 지우는 것은 이 작업 사본에서 더한 유형뿐입니다.");
            }
            List<String> users = new ArrayList<>();
            current.entityTypes().stream().filter(one -> one.parents().contains(name))
                .forEach(one -> users.add("개체 유형 " + one.name()));
            current.relationTypes().stream().filter(one -> one.sourceType().equals(name) || one.targetType().equals(name))
                .forEach(one -> users.add("관계 유형 " + one.name()));
            current.attributes().stream().filter(one -> one.entityType().equals(name))
                .forEach(one -> users.add("속성 " + one.name()));
            if (!users.isEmpty()) {
                throw notEditable("개체 유형 " + name + " 을(를) 쓰는 것이 있어 지울 수 없습니다: " + String.join(", ", users)
                        + ". 그것부터 지운 뒤에 지우세요.");
            }
            List<EntityTypeDefinition> next = new ArrayList<>(current.entityTypes());
            next.remove(before);
            return new Edit(current.rules(), current.decisionTables(), RuleDraft.ChangeKind.ENTITY_TYPE_REMOVED, name,
                    before.label(),
                    OntologyWriter.write(packId, next, current.relationTypes(), current.attributes(), current.localizedLabels()));
        });
    }

    /**
     * 관계 유형 하나를 작업 사본의 정의에 더한다 (카드 N-07). 이름표는 {@link #saveLabel} 로 고친다. 그 밖의 것을 고치려면
     * 지우고 다시 더한다.
     *
     * @param sourceType 출발 개체의 유형. 작업 사본의 정의에 있는 유형이어야 한다 (이 작업 사본에서 더한 유형도 된다)
     * @param targetType 도착 개체의 유형. 위와 같다
     * @throws RuleDraftRejectedException 이름이나 이름표가 비었거나, 이름이 이미 있거나, 출발이나 도착의 유형이 없거나, 작업
     *         사본이 없거나 고칠 수 없는 상태일 때
     * @throws PackInvalidException 그 관계 유형을 넣으면 Pack 이 읽히지 않을 때. 작업 사본은 그대로다
     */
    public RuleDraft addRelationType(String packId, String name, String label, String sourceType, String targetType,
            PackImpactDirection impactDirection, String changedBy, Instant changedAt) {
        Objects.requireNonNull(name, "관계 유형의 이름은 반드시 있어야 합니다");
        Objects.requireNonNull(label, "이름표는 반드시 있어야 합니다");
        Objects.requireNonNull(sourceType, "출발 개체의 유형은 반드시 있어야 합니다");
        Objects.requireNonNull(targetType, "도착 개체의 유형은 반드시 있어야 합니다");
        Objects.requireNonNull(impactDirection, "영향의 방향은 반드시 있어야 합니다");
        return change(packId, changedBy, changedAt, current -> {
            requireNewName(current, "관계 유형", name, label);
            for (String end : List.of(sourceType, targetType)) {
                if (current.entityTypes().stream().noneMatch(type -> type.name().equals(end))) {
                    throw notEditable("개체 유형 " + end + " 이(가) 작업 사본의 정의에 없습니다. 출발과 도착에는 있는 개체 유형의"
                            + " 이름을 적으세요.");
                }
            }
            List<RelationTypeDefinition> next = new ArrayList<>(current.relationTypes());
            next.add(new RelationTypeDefinition(name, label, sourceType, targetType, impactDirection));
            return new Edit(current.rules(), current.decisionTables(), RuleDraft.ChangeKind.RELATION_TYPE_ADDED, name, label,
                    OntologyWriter.write(packId, current.entityTypes(), next, current.attributes(), current.localizedLabels()));
        });
    }

    /**
     * 이 작업 사본에서 더한 관계 유형을 지운다 (카드 N-07). 적재된 관계 유형은 지우지 못한다 (들어온 관계가 있을 수 있다).
     *
     * @throws RuleDraftRejectedException 그런 관계 유형이 없거나, 적재된 것이거나, 작업 사본이 없거나 고칠 수 없는 상태일 때
     * @throws PackInvalidException 그 관계 유형을 작업 사본의 규칙이 쓰고 있을 때 (지우면 Pack 이 읽히지 않는다)
     */
    public RuleDraft removeRelationType(String packId, String name, String changedBy, Instant changedAt) {
        Objects.requireNonNull(name, "관계 유형의 이름은 반드시 있어야 합니다");
        return change(packId, changedBy, changedAt, current -> {
            RelationTypeDefinition before = current.relationTypes().stream().filter(one -> one.name().equals(name)).findFirst()
                .orElseThrow(() -> notEditable("관계 유형 " + name + " 이(가) 작업 사본의 정의에 없습니다. 이름을 확인하세요."));
            PackDefinition loaded = tables.read(packId).orElseThrow(() -> noPack(packId));
            if (loaded.relationTypes().stream().anyMatch(one -> one.name().equals(name))) {
                throw notEditable("관계 유형 " + name + " 은(는) 적재된 관계 유형이라 지울 수 없습니다 (이미 들어온 관계가 있을 수"
                        + " 있습니다). 지우는 것은 이 작업 사본에서 더한 관계 유형뿐입니다.");
            }
            List<RelationTypeDefinition> next = new ArrayList<>(current.relationTypes());
            next.remove(before);
            return new Edit(current.rules(), current.decisionTables(), RuleDraft.ChangeKind.RELATION_TYPE_REMOVED, name,
                    before.label(),
                    OntologyWriter.write(packId, current.entityTypes(), next, current.attributes(), current.localizedLabels()));
        });
    }

    /** 새로 더할 이름과 이름표를 본다: 비지 않아야 하고, 온톨로지의 이름 (유형, 관계 유형, 속성)과 겹치지 않아야 한다. */
    private static void requireNewName(PackDefinition current, String what, String name, String label) {
        if (name.isBlank() || label.isBlank()) {
            throw notEditable(what + "의 이름과 이름표는 비울 수 없습니다. 둘 다 적으세요.");
        }
        // 이름은 온톨로지의 주소의 끝이 된다: 빈칸과 주소에 쓸 수 없는 글자는 받지 않는다 (부르는 쪽이 걸렀더라도 여기서 본다).
        if (name.codePoints().anyMatch(c -> c <= 0x20 || c == 0x7F || "<>\"{}|^`\\%".indexOf(c) >= 0)) {
            throw notEditable(what + "의 이름에 쓸 수 없는 글자가 있습니다 (빈칸, < > \" { } | ^ ` \\ %). 그런 글자 없이 적으세요.");
        }
        if (current.entityTypes().stream().anyMatch(one -> one.name().equals(name))
                || current.relationTypes().stream().anyMatch(one -> one.name().equals(name))
                || current.attributes().stream().anyMatch(one -> one.name().equals(name))) {
            throw notEditable("이름 " + name + " 은(는) 이미 개체 유형이나 관계 유형, 속성의 이름입니다. 다른 이름으로 더하세요.");
        }
    }

    private static RuleDraftRejectedException notEditable(String message) {
        return new RuleDraftRejectedException(RuleDraftRejectedException.Reason.DEFINITION_NOT_EDITABLE, message);
    }

    /**
     * 규칙 하나를 작업 사본에서 지운다.
     *
     * @throws RuleDraftRejectedException 그런 번호의 규칙이 없거나, 작업 사본이 없거나 고칠 수 없는 상태일 때
     */
    public RuleDraft removeRule(String packId, String ruleNo, String changedBy, Instant changedAt) {
        Objects.requireNonNull(ruleNo, "규칙 번호는 반드시 있어야 합니다");
        return change(packId, changedBy, changedAt, current -> {
            List<RuleDefinition> rules = current.rules();
            RuleDefinition before = rules.stream().filter(one -> one.ruleNo().equals(ruleNo)).findFirst()
                .orElseThrow(() -> new RuleDraftRejectedException(RuleDraftRejectedException.Reason.RULE_NOT_FOUND,
                        "작업 사본에 규칙 " + ruleNo + " 이(가) 없습니다. 규칙 번호를 확인하세요."));
            for (DecisionTableDefinition table : current.decisionTables()) {
                if (table.rowRuleNos().contains(ruleNo)) {
                    throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.RULE_IN_TABLE, "규칙 " + ruleNo
                            + " 은(는) 결정표 " + table.tableNo() + " 의 행입니다. 그 결정표에서 행을 빼고 저장하세요.");
                }
            }
            List<RuleDefinition> next = new ArrayList<>(rules);
            next.remove(before);
            return new Edit(next, current.decisionTables(), RuleDraft.ChangeKind.REMOVED, ruleNo, before.label());
        });
    }

    /**
     * 결정표 하나를 그 행의 규칙과 함께 넣는다 (카드 B-40, B-43, D2 AD-568, AD-571). 같은 번호의 표가 있으면 바꾸고 없으면
     * 더한다. 한 번에 한다: 행마다 규칙 하나를 넣고 (같은 번호의 규칙은 바꾼다), 앞의 표에는 있었는데 이제 행이 아닌 규칙은
     * 지운다.
     *
     * <p>행의 규칙은 격자에서 만든다: 조건은 칸의 것이고, 격자에 없는 것 (걸리는 변동의 종류, 입력 자료, 바뀐 것, 기한을
     * 세는 곳, 담당자 배정, 되풀이)은 작업 사본에 그 번호의 규칙이 있으면 그것의 것을 그대로 두고, 새 행이면 기본값이다
     * (모든 변동, 미배정). 이것을 작업 사본의 지금의 규칙으로 한다 (본 뒤에 바뀌었으면 받지 않는다).
     *
     * @throws PackInvalidException 그 표를 넣으면 Pack 이 읽히지 않을 때 (조건이 같은 두 행, 없는 속성 따위)
     * @throws RuleDraftRejectedException 이 표의 행이 아니던, 작업 사본에 이미 있는 규칙을 행으로 넣는데 그 규칙에 열로 적을
     *         수 없는 조건이 있을 때 (말없이 잃지 않는다). 작업 사본이 없거나 고칠 수 없는 상태일 때
     */
    public RuleDraft saveTable(String packId, DecisionTableDraft grid, String changedBy, Instant changedAt) {
        Objects.requireNonNull(grid, "결정표는 반드시 있어야 합니다");
        return change(packId, changedBy, changedAt, current -> {
            DecisionTableDefinition before = current.decisionTables().stream()
                .filter(one -> one.tableNo().equals(grid.tableNo())).findFirst().orElse(null);
            java.util.TreeMap<String, RuleDefinition> rules = new java.util.TreeMap<>(PackOrder.STRINGS);
            current.rules().forEach(rule -> rules.put(rule.ruleNo(), rule));
            List<RuleDefinition> rowRules = new ArrayList<>();
            for (DecisionTableDraft.Row row : grid.rows()) {
                RuleDefinition existing = rules.get(row.ruleNo());
                boolean wasRow = before != null && before.rowRuleNos().contains(row.ruleNo());
                if (existing != null && !wasRow && existing.conditions().stream()
                    .anyMatch(condition -> grid.columns().stream().noneMatch(column -> column.holds(condition)))) {
                    throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.ROW_LOSES_CONDITIONS, "규칙 "
                            + row.ruleNo() + " 은(는) 작업 사본에 이미 있고, 이 표의 열로 적을 수 없는 조건이 있습니다. 행으로 넣으면 그"
                            + " 조건을 잃습니다: 다른 규칙 번호를 쓰거나, 그 규칙의 조건을 먼저 고치세요.");
                }
                List<RuleCondition> conditions = new ArrayList<>();
                for (int c = 0; c < grid.columns().size(); c++) {
                    if (!row.cells().get(c).isEmpty()) {
                        DecisionTableDefinition.Column column = grid.columns().get(c);
                        conditions.add(new RuleCondition(column.subject(), null, column.attributeName(), column.operator(),
                                row.cells().get(c), RuleCompareTo.VALUE, null, null, column.linkedBy()));
                    }
                }
                rowRules.add(new RuleDefinition(row.ruleNo(), row.label(), row.priority(),
                        existing == null ? List.of(RuleChangeKind.values()) : existing.changeKinds(), grid.appliesTo(),
                        grid.targetType(), conditions, row.actionText(), row.dueInDays(),
                        existing == null ? List.of() : existing.inputSources(),
                        existing == null ? List.of() : existing.changedAttributes(),
                        existing == null ? List.of() : existing.changedRelationTypes(),
                        existing == null ? null : existing.dueFromSubject(), existing == null ? null : existing.dueFromAttribute(),
                        row.enabled(), existing == null ? null : existing.assigneeRole(),
                        existing == null ? null : existing.assigneeScopeAttribute(),
                        existing == null ? null : existing.repeatWithinDays(), existing == null ? null : existing.repeatAtLeast()));
            }
            if (before != null) {
                before.rowRuleNos().forEach(rules::remove);
            }
            rowRules.forEach(rule -> rules.put(rule.ruleNo(), rule));
            DecisionTableDefinition table = new DecisionTableDefinition(grid.tableNo(), grid.label(), grid.uniqueRows(),
                    grid.columns(), grid.rows().stream().map(DecisionTableDraft.Row::ruleNo).toList());
            List<DecisionTableDefinition> tables = new ArrayList<>(current.decisionTables());
            tables.remove(before);
            tables.add(table);
            tables.sort(java.util.Comparator.comparing(DecisionTableDefinition::tableNo, PackOrder.STRINGS));
            List<RuleDefinition> next = List.copyOf(rules.values());
            if (next.equals(current.rules()) && tables.equals(current.decisionTables())) {
                return null;
            }
            return new Edit(next, tables, RuleDraft.ChangeKind.TABLE_SAVED, table.tableNo(), table.label());
        });
    }

    /**
     * 결정표 하나를 그 행의 규칙과 함께 지운다.
     *
     * @throws RuleDraftRejectedException 그런 번호의 표가 없거나, 작업 사본이 없거나 고칠 수 없는 상태일 때
     */
    public RuleDraft removeTable(String packId, String tableNo, String changedBy, Instant changedAt) {
        Objects.requireNonNull(tableNo, "표의 번호는 반드시 있어야 합니다");
        return change(packId, changedBy, changedAt, current -> {
            DecisionTableDefinition before = current.decisionTables().stream().filter(one -> one.tableNo().equals(tableNo)).findFirst()
                .orElseThrow(() -> new RuleDraftRejectedException(RuleDraftRejectedException.Reason.RULE_NOT_FOUND,
                        "작업 사본에 결정표 " + tableNo + " 이(가) 없습니다. 표의 번호를 확인하세요."));
            List<RuleDefinition> rules = current.rules().stream().filter(rule -> !before.rowRuleNos().contains(rule.ruleNo())).toList();
            List<DecisionTableDefinition> tables = new ArrayList<>(current.decisionTables());
            tables.remove(before);
            return new Edit(rules, tables, RuleDraft.ChangeKind.TABLE_REMOVED, tableNo, before.label());
        });
    }

    /**
     * 검토를 청한다.
     *
     * @param note 검토하는 사람에게 적는 글. 없으면 null 이나 빈 글
     * @throws RuleDraftRejectedException 작업 사본이 없거나, 초안이나 반려된 것이 아니거나, 바꾼 것이 없을 때
     */
    public RuleDraft submit(String packId, String note, String submittedBy, Instant submittedAt) {
        Objects.requireNonNull(submittedAt, "청한 때는 반드시 있어야 합니다");
        PackLoadRequests.requireActor(submittedBy);
        String kept = note == null || note.isBlank() ? null : limited(note, "검토를 청하는 글");
        Row seen = guarded(packId, () -> row(packId)).orElseThrow(() -> notFound(packId));
        guarded(packId, () -> {
            requireBase(seen, packId);
            return seen;
        });
        PackDefinition drafted = workspace(packId, seen.rulesText(), seen.tablesText(), seen.ontologyText(), null, submittedAt, false).definition();
        return write(packId, () -> {
            PackLoadRequests.lock(jdbc, packId);
            Row row = sameAs(seen, packId);
            requireEditable(row);
            PackDefinition stored = tables.read(packId).orElseThrow(() -> noPack(packId));
            // 정의 (D2 AD-582)도 견준다: 정의만 고친 작업 사본도 검토를 청한다.
            if (stored.rules().equals(drafted.rules()) && stored.decisionTables().equals(drafted.decisionTables())
                    && stored.entityTypes().equals(drafted.entityTypes()) && stored.relationTypes().equals(drafted.relationTypes())
                    && stored.attributes().equals(drafted.attributes())) {
                throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.NOTHING_CHANGED,
                        "작업 사본의 규칙과 정의가 지금 적재된 것과 같습니다. 바꾼 것이 없어 검토를 청하지 않습니다.");
            }
            jdbc.update("""
                    update rule_draft set status = 'REVIEW', note = ?, submitted_by = ?, submitted_at = ?, decided_by = null,
                           decided_at = null, decision_comment = null where pack_id = ?
                    """, kept, submittedBy, Timestamp.from(submittedAt), packId);
            return draft(row(packId).orElseThrow(), drafted);
        });
    }

    /**
     * 검토를 기다리는 작업 사본을 승인하거나 반려한다. 쓴 사람은 스스로 승인하지 못한다 (반려는 할 수 있다: 거두는 것이다).
     * 쓴 사람은 작업 사본을 만든 사람, 규칙을 하나라도 고친 사람, 검토를 청한 사람 모두다.
     *
     * @param contentHash 판정하는 사람이 본 작업 사본의 지문 ({@link RuleDraft#contentHash()}). 지금의 것과 다르면 받지 않는다:
     *        본 것과 판정되는 것이 같아야 한다
     * @throws RuleDraftRejectedException 작업 사본이 없거나, 검토를 기다리지 않거나, 쓴 사람이 승인하려 할 때
     */
    public RuleDraft decide(String packId, boolean approve, String comment, String contentHash, String decidedBy,
            Instant decidedAt) {
        Objects.requireNonNull(decidedAt, "판정한 때는 반드시 있어야 합니다");
        Objects.requireNonNull(contentHash, "본 작업 사본의 지문은 반드시 있어야 합니다");
        PackLoadRequests.requireActor(decidedBy);
        String kept = comment == null || comment.isBlank() ? null : limited(comment, "판정의 글");
        Row seen = guarded(packId, () -> row(packId)).orElseThrow(() -> notFound(packId));
        guarded(packId, () -> {
            requireBase(seen, packId);
            return seen;
        });
        PackDefinition drafted = workspace(packId, seen.rulesText(), seen.tablesText(), seen.ontologyText(), null, decidedAt, false).definition();
        return write(packId, () -> {
            PackLoadRequests.lock(jdbc, packId);
            Row row = sameAs(seen, packId);
            if (row.status() != RuleDraft.Status.REVIEW) {
                throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.NOT_IN_REVIEW,
                        "Pack " + packId + " 의 작업 사본은 검토를 기다리고 있지 않습니다. 쓴 사람이 검토를 청한 뒤에 판정하세요.");
            }
            if (!hash(row.content()).equals(contentHash)) {
                throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.PACK_CHANGED, "Pack " + packId
                        + " 의 작업 사본이 보신 것과 다릅니다 (그 사이에 고쳐졌습니다). 작업 사본을 다시 읽어 확인한 뒤에 판정하세요.");
            }
            if (approve && authors(row).contains(decidedBy)) {
                throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.SAME_PERSON,
                        "작업 사본을 쓴 사람 (만든 사람, 규칙을 고친 사람, 검토를 청한 사람)은 스스로 승인하지 못합니다. Pack 관리 권한이 있는"
                                + " 다른 사람이 승인하세요.");
            }
            jdbc.update("update rule_draft set status = ?, decided_by = ?, decided_at = ?, decision_comment = ? where pack_id = ?",
                    approve ? "APPROVED" : "REJECTED", decidedBy, Timestamp.from(decidedAt), kept, packId);
            return draft(row(packId).orElseThrow(), drafted);
        });
    }

    /**
     * 승인된 작업 사본을 섀도로 건다 (카드 B-41, D2 AD-569). 적재된 규칙은 그대로 조치를 만든다. 섀도인 동안 변동을 처리하는
     * 쪽이 이 작업 사본의 규칙도 함께 평가해 기록만 한다. 고치지 못한다.
     *
     * @throws RuleDraftRejectedException 작업 사본이 없거나, 승인되지 않았거나, 만든 뒤에 Pack 이 다시 적재됐을 때
     */
    public RuleDraft startShadow(String packId, String startedBy, Instant startedAt) {
        Objects.requireNonNull(startedAt, "섀도를 건 때는 반드시 있어야 합니다");
        PackLoadRequests.requireActor(startedBy);
        Row seen = guarded(packId, () -> row(packId)).orElseThrow(() -> notFound(packId));
        guarded(packId, () -> {
            requireBase(seen, packId);
            return seen;
        });
        PackDefinition drafted = workspace(packId, seen.rulesText(), seen.tablesText(), seen.ontologyText(), null, startedAt, false).definition();
        return write(packId, () -> {
            PackLoadRequests.lock(jdbc, packId);
            Row row = sameAs(seen, packId);
            if (row.status() != RuleDraft.Status.APPROVED) {
                throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.NOT_APPROVED, "Pack " + packId
                        + " 의 작업 사본은 승인된 상태가 아닙니다. 승인을 받은 작업 사본만 섀도로 겁니다.");
            }
            requireBase(row, packId);
            jdbc.update("update rule_draft set status = 'SHADOW' where pack_id = ?", packId);
            return draft(row(packId).orElseThrow(), drafted);
        });
    }

    /**
     * 섀도를 거둔다: 작업 사본은 승인된 상태로 돌아간다. 상태만 바꾼다 (작업 사본의 규칙을 읽지 않는다): 규칙을 읽지 못하는
     * 작업 사본도 거둘 수 있다. 섀도의 기록을 지우는 것과 답에 넣을 작업 사본을 읽는 것은 부르는 쪽이 한다.
     *
     * @throws RuleDraftRejectedException 작업 사본이 없거나 섀도가 아닐 때
     */
    public void stopShadow(String packId) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        write(packId, () -> {
            PackLoadRequests.lock(jdbc, packId);
            Row row = row(packId).orElseThrow(() -> notFound(packId));
            if (row.status() != RuleDraft.Status.SHADOW) {
                throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.NOT_SHADOW,
                        "Pack " + packId + " 의 작업 사본은 섀도로 걸려 있지 않습니다. 거둘 것이 없습니다.");
            }
            jdbc.update("update rule_draft set status = 'APPROVED' where pack_id = ?", packId);
            return null;
        });
    }

    /**
     * 섀도로 걸린 작업 사본이 낡았는가: 작업 사본을 만든 뒤에 Pack 이 다시 적재됐다 (바탕의 버전이 지금 적재된 것과 다르다).
     * 섀도가 없으면 거짓이다. 낡은 섀도는 평가하지 않는다 ({@link #shadow} 가 비어 있다).
     */
    public boolean shadowStale(String packId) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Optional<Row> found = guarded(packId, () -> row(packId)).filter(row -> row.status() == RuleDraft.Status.SHADOW);
        if (found.isEmpty()) {
            return false;
        }
        String now = guarded(packId, () -> tables.read(packId)).map(PackDefinition::packVersion).orElse(null);
        return !found.get().baseVersion().equals(now);
    }

    /**
     * 섀도로 걸린 작업 사본의 정의와 지문. 변동을 처리하는 쪽이 함께 평가하는 데 쓴다.
     *
     * @param definition 섀도의 규칙이 든 정의. 저장된 것이 아니다
     * @param contentHash 그 작업 사본의 지문
     */
    public record Shadow(PackDefinition definition, String contentHash) {
    }

    /** 그 Pack 에 섀도로 걸린 작업 사본의 지문. 없으면 비어 있다. 값이 싸다: 정의를 읽지 않는다. */
    public Optional<String> shadowHash(String packId) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        return guarded(packId, () -> row(packId)).filter(row -> row.status() == RuleDraft.Status.SHADOW)
            .map(row -> hash(row.content()));
    }

    /**
     * 그 Pack 에 섀도로 걸린 작업 사본의 정의. 섀도가 없으면 비어 있다. 작업 사본을 만든 뒤에 Pack 이 다시 적재됐으면
     * (바탕의 버전이 지금 적재된 것과 다르다) 비어 있다: 낡은 섀도는 평가하지 않는다.
     */
    public Optional<Shadow> shadow(String packId, Instant readAt) {
        Objects.requireNonNull(readAt, "읽는 때는 반드시 있어야 합니다");
        Optional<Row> found = guarded(packId, () -> row(packId)).filter(row -> row.status() == RuleDraft.Status.SHADOW);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        Row row = found.get();
        String now = guarded(packId, () -> tables.read(packId)).map(PackDefinition::packVersion).orElse(null);
        if (!row.baseVersion().equals(now)) {
            return Optional.empty();
        }
        return Optional.of(new Shadow(
                workspace(packId, row.rulesText(), row.tablesText(), row.ontologyText(), null, readAt, false).definition(), hash(row.content())));
    }

    /**
     * 작업 사본을 버린다. 적재된 것은 그대로다.
     *
     * @throws RuleDraftRejectedException 작업 사본이 없을 때
     */
    public void discard(String packId) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        write(packId, () -> {
            PackLoadRequests.lock(jdbc, packId);
            if (jdbc.update("delete from rule_draft where pack_id = ?", packId) == 0) {
                throw notFound(packId);
            }
            return null;
        });
    }

    /**
     * 작업 사본을 배포하면 어떻게 될지를 본다. 아무것도 저장하지 않는다. 승인되지 않은 작업 사본도 본다 (사전 점검).
     *
     * @throws RuleDraftRejectedException 작업 사본이 없거나, 만든 뒤에 Pack 이 다시 적재됐을 때
     * @throws PackChangeRejectedException 적재가 받지 않는 변경일 때 (바꾼 것이 없다 따위)
     */
    public Preview preview(String packId, Instant checkedAt, Collection<String> inputSourcesWithEditions) {
        Objects.requireNonNull(checkedAt, "보는 때는 반드시 있어야 합니다");
        Row seen = guarded(packId, () -> row(packId)).orElseThrow(() -> notFound(packId));
        guarded(packId, () -> {
            requireBase(seen, packId);
            return seen;
        });
        Workspace workspace = workspace(packId, seen.rulesText(), seen.tablesText(), seen.ontologyText(), nextVersion(packId), checkedAt, true);
        PackLoader.Plan plan = guarded(packId, () -> transaction.execute(tx -> {
            requireBase(sameAs(seen, packId), packId);
            return loader.plan(workspace.definition(), inputSourcesWithEditions);
        }));
        requireUpdate(plan.outcome(), packId);
        return new Preview(new PackLoadCheck(packId, plan.outcome(), workspace.definition().packVersion(),
                plan.stored().packVersion(), plan.changes().size(), workspace.archive().hash(), workspace.warnings(), false, null),
                workspace.definition());
    }

    /**
     * 승인된 작업 사본을 배포한다: Pack 의 새 버전으로 적재하고 작업 사본을 지운다. 적재 이력의 올린 사람은 검토를 청한
     * 사람이고 승인한 사람이 따로 남는다.
     *
     * @throws RuleDraftRejectedException 작업 사본이 없거나, 승인되지 않았거나, 만든 뒤에 Pack 이 다시 적재됐을 때
     * @throws PackChangeRejectedException 적재가 받지 않는 변경일 때
     */
    public PackLoadResult deploy(String packId, Instant deployedAt, Collection<String> inputSourcesWithEditions) {
        Objects.requireNonNull(deployedAt, "배포한 때는 반드시 있어야 합니다");
        Row seen = guarded(packId, () -> row(packId)).orElseThrow(() -> notFound(packId));
        requireApproved(seen, packId);
        guarded(packId, () -> {
            requireBase(seen, packId);
            return seen;
        });
        Workspace workspace = workspace(packId, seen.rulesText(), seen.tablesText(), seen.ontologyText(), nextVersion(packId), deployedAt, true);
        return write(packId, () -> {
            PackLoadRequests.lock(jdbc, packId);
            Row row = sameAs(seen, packId);
            requireApproved(row, packId);
            requireBase(row, packId);
            requireUpdate(loader.plan(workspace.definition(), inputSourcesWithEditions).outcome(), packId);
            PackLoader.Stored stored = loader.store(workspace.definition(), workspace.warnings(), inputSourcesWithEditions,
                    row.submittedBy(), row.decidedBy(), workspace.archive());
            jdbc.update("delete from rule_draft where pack_id = ?", packId);
            return stored.result();
        });
    }

    // ── 안쪽 ─────────────────────────────────────────────────────────────────

    private record Row(String packId, String baseVersion, RuleDraft.Status status, String createdBy, Instant createdAt,
            String note, String submittedBy, Instant submittedAt, String decidedBy, Instant decidedAt, String decisionComment, String rulesText, String tablesText,
            String ontologyText) {

        /** 규칙과 결정표의 글, 정의를 고쳤으면 그 글 (D2 AD-582)을 함께 뜬 지문. 정의를 고치지 않은 작업 사본의 지문은 앞과 같다. */
        String content() {
            return rulesText + "\u0000" + tablesText + (ontologyText == null ? "" : "\u0000" + ontologyText);
        }
    }

    /**
     * @param ontology 정의를 고쳤으면 고친 정의에서 쓴 온톨로지의 글. 정의를 고치지 않는 일이면 null (지금의 것 그대로)
     */
    private record Edit(List<RuleDefinition> rules, List<DecisionTableDefinition> tables, RuleDraft.ChangeKind kind, String ruleNo,
            String label, String ontology) {

        Edit(List<RuleDefinition> rules, List<DecisionTableDefinition> tables, RuleDraft.ChangeKind kind, String ruleNo, String label) {
            this(rules, tables, kind, ruleNo, label, null);
        }
    }

    private interface Editing {
        /** @return 바꾼 것. 바뀐 것이 없으면 null */
        Edit apply(PackDefinition current);
    }

    /** 보관한 정의 파일에 작업 사본의 규칙을 넣어 읽은 것. */
    private record Workspace(PackDefinition definition, List<PackWarning> warnings, PackArchive.Archived archive) {
    }

    private RuleDraft change(String packId, String changedBy, Instant changedAt, Editing editing) {
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(changedAt, "바꾼 때는 반드시 있어야 합니다");
        PackLoadRequests.requireActor(changedBy);
        Row seen = guarded(packId, () -> row(packId)).orElseThrow(() -> notFound(packId));
        requireEditable(seen);
        // 낡은 작업 사본 (만든 뒤에 Pack 이 다시 적재됐다)은 읽기 전에 그렇다고 알린다.
        guarded(packId, () -> {
            requireBase(seen, packId);
            return seen;
        });
        PackDefinition current = workspace(packId, seen.rulesText(), seen.tablesText(), seen.ontologyText(), null, changedAt, false).definition();
        Edit edit = editing.apply(current);
        if (edit == null) {
            return draft(seen, current);
        }
        // 바꾼 규칙으로 Pack 이 읽히는지를 본다. 읽힌 것 (규칙 번호 순, 정해진 표기)을 다시 써서 담는다.
        String edited = edit.ontology() != null ? edit.ontology() : seen.ontologyText();
        PackDefinition next = workspace(packId, RuleWriter.write(packId, edit.rules(), current),
                DecisionTableWriter.write(packId, edit.tables()), edited, null, changedAt, false).definition();
        String text = RuleWriter.write(next);
        String tablesText = DecisionTableWriter.write(packId, next.decisionTables());
        // 정의를 고쳤으면 읽힌 정의에서 다시 쓴 글을 담는다 (정해진 표기). 고쳤다가 되돌려 적재된 정의와 같아졌으면 담지
        // 않는다: 고치지 않은 작업 사본으로 돌아간다 (보관한 온톨로지 파일 그대로 배포된다).
        PackDefinition loaded = guarded(packId, () -> tables.read(packId)).orElseThrow(() -> noPack(packId));
        boolean sameOntology = loaded.entityTypes().equals(next.entityTypes()) && loaded.relationTypes().equals(next.relationTypes())
                && loaded.attributes().equals(next.attributes()) && loaded.localizedLabels().equals(next.localizedLabels());
        String ontologyText = edited == null || sameOntology ? null : OntologyWriter.write(next);
        return write(packId, () -> {
            PackLoadRequests.lock(jdbc, packId);
            Row row = sameAs(seen, packId);
            requireEditable(row);
            jdbc.update("""
                    update rule_draft set rules_text = ?, tables_text = ?, ontology_text = ?, status = 'DRAFT', submitted_by = null,
                           submitted_at = null, decided_by = null, decided_at = null, decision_comment = null where pack_id = ?
                    """, text, tablesText, ontologyText, packId);
            Integer position = jdbc.queryForObject("select coalesce(max(position), 0) + 1 from rule_draft_change where pack_id = ?",
                    Integer.class, packId);
            jdbc.update("""
                    insert into rule_draft_change (pack_id, position, changed_at, changed_by, kind, rule_no, label)
                    values (?, ?, ?, ?, ?, ?, ?)
                    """, packId, position, Timestamp.from(changedAt), changedBy, edit.kind().name(), edit.ruleNo(), edit.label());
            return draft(row(packId).orElseThrow(), next);
        });
    }

    /**
     * 가장 최근 적재의 보관한 정의 파일을 풀어, 규칙 파일을 그 글 하나로 바꾸고 (버전을 주면 버전도 바꿔) 다시 읽는다.
     * 저장소를 고치지 않는다. 임시 폴더는 지운다.
     */
    private Workspace workspace(String packId, String rulesText, String tablesText, String ontologyText, String version,
            Instant readAt, boolean archive) {
        PackArchive.Archived latest = guarded(packId, () -> {
            if (tables.read(packId).isEmpty()) {
                throw noPack(packId);
            }
            Integer seq = jdbc.queryForObject("select max(seq) from pack_load where pack_id = ?", Integer.class, packId);
            return (seq == null ? Optional.<PackArchive.Archived>empty() : tables.archive(packId, seq))
                .orElseThrow(() -> new RuleDraftRejectedException(RuleDraftRejectedException.Reason.NO_ARCHIVE,
                        "Pack " + packId + " 의 가장 최근 적재의 정의 파일을 보관한 것이 없어 규칙만 바꿔 적재할 수 없습니다."
                                + " Pack 을 버전을 올려 폴더로 한 번 다시 적재한 뒤에 작업 사본을 만드세요."));
        });
        Path directory = PackArchive.extract(latest.content(), packId);
        try {
            Path rules = directory.resolve("rules");
            if (Files.isDirectory(rules)) {
                try (Stream<Path> files = Files.list(rules)) {
                    for (Path file : files.toList()) {
                        Files.delete(file);
                    }
                }
            }
            Files.createDirectories(rules);
            Files.writeString(rules.resolve(RuleWriter.FILE_NAME), rulesText, StandardCharsets.UTF_8);
            // 정의를 고친 작업 사본이면 온톨로지 파일도 그 글로 바꾼다 (D2 AD-582). 아니면 보관한 것 그대로다.
            if (ontologyText != null) {
                Files.writeString(directory.resolve(PackReader.ONTOLOGY_FILE), ontologyText, StandardCharsets.UTF_8);
            }
            // 결정표의 파일도 작업 사본의 것으로 바꾼다. 표가 없으면 파일을 두지 않는다.
            Path tables = directory.resolve(DecisionTableReader.FILE);
            Files.deleteIfExists(tables);
            if (!tablesText.isEmpty()) {
                Files.writeString(tables, tablesText, StandardCharsets.UTF_8);
            }
            if (version != null) {
                Path packFile = directory.resolve("pack.ttl");
                String text = Files.readString(packFile, StandardCharsets.UTF_8);
                Matcher line = VERSION_LINE.matcher(text);
                if (!line.find() || line.find()) {
                    throw new PackChangeRejectedException(packId, List.of("보관한 pack.ttl 에서 tabnit:packVersion 의 줄을 하나로"
                            + " 찾지 못해 버전을 올릴 수 없습니다. Pack 을 폴더로 고쳐 다시 적재하세요."));
                }
                Files.writeString(packFile, VERSION_LINE.matcher(text).replaceFirst("$1" + Matcher.quoteReplacement(version) + "$3"),
                        StandardCharsets.UTF_8);
            }
            PackReader.Result result = PackReader.read(directory, readAt);
            if (!result.problems().isEmpty()) {
                List<PackProblem> problems = new ArrayList<>();
                for (PackProblem problem : result.problems()) {
                    problems.add(new PackProblem(PackLoader.hidden(problem.file(), directory), PackLoader.hidden(problem.item(), directory),
                            PackLoader.hidden(problem.message(), directory)));
                }
                throw new PackInvalidException("(Pack " + packId + " 의 규칙의 작업 사본)", problems);
            }
            if (version != null && !version.equals(result.definition().packVersion())) {
                throw new PackChangeRejectedException(packId, List.of("보관한 pack.ttl 의 버전을 " + version
                        + " (으)로 올리지 못했습니다. Pack 을 폴더로 고쳐 다시 적재하세요."));
            }
            PackArchive.Archived made = archive ? PackArchive.of(directory) : null;
            if (archive && made == null) {
                throw new PackChangeRejectedException(packId, List.of("바꾼 정의 파일을 보관할 묶음으로 만들지 못했습니다. 다시 시도하세요."));
            }
            return new Workspace(result.definition(), result.warnings(), made);
        }
        catch (IOException e) {
            throw new PackStorageException("Pack " + packId + " 의 규칙의 작업 사본을 읽을 임시 파일을 쓰지 못했습니다. 서버의 임시"
                    + " 폴더의 빈 자리와 권한을 확인한 뒤 다시 시도하세요. 저장된 것은 그대로입니다.", e);
        }
        finally {
            PackArchive.delete(directory);
        }
    }

    /** 배포할 버전: 지금까지 가장 높았던 버전 (과 지금의 버전)의 마지막 마디를 하나 올린 것. */
    private String nextVersion(String packId) {
        return guarded(packId, () -> {
            String now = tables.read(packId).orElseThrow(() -> noPack(packId)).packVersion();
            if (!PackVersion.valid(now)) {
                throw new PackChangeRejectedException(packId, List.of("적재된 Pack 의 버전 " + now + " 의 꼴을 읽지 못해 다음 버전을"
                        + " 정하지 못했습니다. Pack 을 폴더로 고쳐 버전을 정해 다시 적재하세요."));
            }
            String highest = tables.highestVersion(packId).orElse(now);
            String from = PackVersion.compare(highest, now) > 0 ? highest : now;
            int dot = from.lastIndexOf('.');
            String next = from.substring(0, dot + 1) + (Long.parseLong(from.substring(dot + 1)) + 1);
            if (!PackVersion.valid(next)) {
                throw new PackChangeRejectedException(packId, List.of("버전 " + from + " 의 다음 버전을 정하지 못했습니다 (마디가 너무"
                        + " 큽니다). Pack 을 폴더로 고쳐 버전을 정해 다시 적재하세요."));
            }
            return next;
        });
    }

    private Optional<Row> row(String packId) {
        return jdbc.query("""
                select pack_id, base_version, status, created_by, created_at, note, submitted_by, submitted_at, decided_by,
                       decided_at, decision_comment, rules_text, tables_text, ontology_text
                  from rule_draft where pack_id = ?
                """, (rs, n) -> new Row(rs.getString(1), rs.getString(2), RuleDraft.Status.valueOf(rs.getString(3)), rs.getString(4),
                instant(rs.getTimestamp(5)), rs.getString(6), rs.getString(7), instant(rs.getTimestamp(8)), rs.getString(9),
                instant(rs.getTimestamp(10)), rs.getString(11), rs.getString(12), rs.getString(13), rs.getString(14)), packId)
            .stream()
            .findFirst();
    }

    private RuleDraft draft(Row row, PackDefinition drafted) {
        List<RuleDraft.Change> changes = jdbc.query("""
                select position, changed_at, changed_by, kind, rule_no, label from rule_draft_change
                 where pack_id = ? order by position
                """, (rs, n) -> new RuleDraft.Change(rs.getInt(1), instant(rs.getTimestamp(2)), rs.getString(3),
                RuleDraft.ChangeKind.valueOf(rs.getString(4)), rs.getString(5), rs.getString(6)), row.packId());
        return new RuleDraft(row.packId(), row.baseVersion(), row.status(), row.createdBy(), row.createdAt(), row.note(),
                row.submittedBy(), row.submittedAt(), hash(row.content()), row.decidedBy(), row.decidedAt(), row.decisionComment(), drafted.rules(), changes,
                drafted.decisionTables(), new RuleDraft.Ontology(row.ontologyText() != null, drafted.entityTypes(),
                        drafted.relationTypes(), drafted.attributes()));
    }

    /** 작업 사본을 쓴 사람들: 만든 사람, 규칙을 고친 사람 모두, 검토를 청한 사람. */
    private java.util.Set<String> authors(Row row) {
        java.util.Set<String> authors = new java.util.TreeSet<>(jdbc.queryForList(
                "select distinct changed_by from rule_draft_change where pack_id = ?", String.class, row.packId()));
        authors.add(row.createdBy());
        if (row.submittedBy() != null) {
            authors.add(row.submittedBy());
        }
        return authors;
    }

    private static String hash(String text) {
        try {
            return java.util.HexFormat.of()
                .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        }
        catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 을 쓸 수 없습니다. JDK 의 설치를 확인하세요.", e);
        }
    }

    /** 본 뒤에 작업 사본이 바뀌지 않았는가. 부르는 쪽이 그 Pack 을 잠근 트랜잭션 안에서 부른다. */
    private Row sameAs(Row seen, String packId) {
        Row row = row(packId).orElseThrow(() -> notFound(packId));
        if (!row.content().equals(seen.content()) || row.status() != seen.status()
                || !row.baseVersion().equals(seen.baseVersion())) {
            throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.PACK_CHANGED,
                    "보는 사이에 Pack " + packId + " 의 작업 사본이 바뀌었습니다. 작업 사본을 다시 읽은 뒤에 다시 하세요.");
        }
        return row;
    }

    private void requireBase(Row row, String packId) {
        String now = tables.read(packId).orElseThrow(() -> noPack(packId)).packVersion();
        if (!now.equals(row.baseVersion())) {
            throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.PACK_CHANGED, "작업 사본을 만든 뒤에 Pack "
                    + packId + " 이(가) 다시 적재됐습니다 (작업 사본의 바탕은 버전 " + row.baseVersion() + ", 지금 적재된 것은 " + now
                    + "). 이 작업 사본은 배포하지 않습니다: 버리고 지금의 규칙에서 새로 만드세요.");
        }
    }

    private static void requireEditable(Row row) {
        if (row.status() != RuleDraft.Status.DRAFT && row.status() != RuleDraft.Status.REJECTED) {
            throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.NOT_EDITABLE, "Pack " + row.packId()
                    + " 의 작업 사본은 " + (row.status() == RuleDraft.Status.REVIEW ? "검토를 기다리고"
                            : row.status() == RuleDraft.Status.SHADOW ? "섀도로 걸려" : "승인되어")
                    + " 있어 고치지 못합니다. 반려한 뒤에 고치거나, 버리고 새로 만드세요.");
        }
    }

    /** 배포할 수 있는 상태: 승인됐거나 섀도로 걸려 있다 (섀도에서 배포하는 것이 정식 전환이다). */
    private static void requireApproved(Row row, String packId) {
        if (row.status() != RuleDraft.Status.APPROVED && row.status() != RuleDraft.Status.SHADOW) {
            throw new RuleDraftRejectedException(RuleDraftRejectedException.Reason.NOT_APPROVED,
                    "Pack " + packId + " 의 작업 사본은 승인되지 않았습니다. 검토를 청해 다른 사람의 승인을 받은 뒤에 배포하세요.");
        }
    }

    private static void requireUpdate(PackLoadResult.Outcome outcome, String packId) {
        if (outcome != PackLoadResult.Outcome.UPDATED) {
            throw new PackChangeRejectedException(packId,
                    List.of("작업 사본의 규칙과 정의가 지금 적재된 것과 같습니다. 배포할 것이 없습니다."));
        }
    }

    private static String limited(String text, String shown) {
        if (text.codePointCount(0, text.length()) > 1000 || text.indexOf('\u0000') >= 0) {
            throw new IllegalArgumentException(shown + "은 1000자 이하로 적으세요.");
        }
        return text;
    }

    private static RuleDraftRejectedException noPack(String packId) {
        return new RuleDraftRejectedException(RuleDraftRejectedException.Reason.NO_PACK,
                "Pack " + packId + " 이(가) 적재되어 있지 않습니다. Pack 의 식별자를 확인하세요.");
    }

    private static RuleDraftRejectedException notFound(String packId) {
        return new RuleDraftRejectedException(RuleDraftRejectedException.Reason.NOT_FOUND,
                "Pack " + packId + " 의 작업 사본이 없습니다. 작업 사본을 먼저 만드세요.");
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private <T> T write(String packId, java.util.function.Supplier<T> work) {
        return guarded(packId, () -> transaction.execute(tx -> work.get()));
    }

    private static <T> T guarded(String packId, java.util.function.Supplier<T> work) {
        try {
            return work.get();
        }
        catch (DataAccessException | TransactionException e) {
            throw new PackStorageException("Pack " + packId + " 의 규칙의 작업 사본을 읽거나 쓰지 못했습니다. 저장소의 상태를 확인한 뒤"
                    + " 다시 시도하세요. 저장된 것은 하던 일의 앞과 같습니다.", e);
        }
    }
}
