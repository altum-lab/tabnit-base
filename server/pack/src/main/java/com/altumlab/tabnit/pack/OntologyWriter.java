package com.altumlab.tabnit.pack;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 온톨로지의 정의를 온톨로지 파일 (D6 5절의 형식)의 글로 쓴다 (카드 B-47, D2 AD-582).
 *
 * <p>화면에서 정의를 고친 작업 사본을 배포할 때 쓴다: 쓴 글을 보관한 정의 파일의 온톨로지 파일 자리에 넣고 Pack 을 읽는 길
 * ({@link PackReader})로 다시 읽는다. 그래서 화면에서 고친 정의도 파일로 적은 정의와 같은 검증을 거친다.
 * 쓴 글을 읽으면 같은 정의가 된다 (시험이 예시 Pack 으로 본다). 같은 정의면 같은 글이다: 개체 유형, 관계 유형, 속성의
 * 차례로, 저마다 이름의 글자 코드 순으로 쓴다. 파일에 있던 주석은 남지 않는다.
 */
final class OntologyWriter {

    private static final String V = "tabnit:";

    private OntologyWriter() {
    }

    /**
     * @param entityTypes 쓸 개체 유형
     * @param relationTypes 쓸 관계 유형
     * @param attributes 쓸 속성
     * @param localizedLabels 언어를 적은 이름표 (이름과 언어마다 하나)
     */
    static String write(String packId, List<EntityTypeDefinition> entityTypes, List<RelationTypeDefinition> relationTypes,
            List<AttributeDefinition> attributes, List<LocalizedLabel> localizedLabels) {
        String prefix = "urn:tabnit:pack:" + packId + ":";
        // 이름마다의 언어를 적은 이름표. 언어의 글자 코드 순으로 쓴다.
        Map<String, TreeMap<String, String>> localized = new TreeMap<>(PackOrder.STRINGS);
        for (LocalizedLabel label : localizedLabels) {
            localized.computeIfAbsent(label.name(), name -> new TreeMap<>(PackOrder.STRINGS)).put(label.language(), label.label());
        }
        StringBuilder out = new StringBuilder();
        out.append("# 온톨로지. 형식은 D6 5절이다. 제품의 규칙 워크벤치가 쓴 파일이다.\n");
        out.append("@prefix rdfs:   <http://www.w3.org/2000/01/rdf-schema#> .\n");
        out.append("@prefix owl:    <http://www.w3.org/2002/07/owl#> .\n");
        out.append("@prefix xsd:    <http://www.w3.org/2001/XMLSchema#> .\n");
        out.append("@prefix tabnit: <urn:tabnit:vocab:> .\n");

        TreeMap<String, EntityTypeDefinition> types = new TreeMap<>(PackOrder.STRINGS);
        entityTypes.forEach(type -> types.put(type.name(), type));
        for (EntityTypeDefinition type : types.values()) {
            out.append('\n').append(RuleWriter.iri(prefix, type.name())).append(" a owl:Class");
            labels(out, type.label(), localized.get(type.name()));
            for (String parent : type.parents()) {
                out.append(" ;\n    rdfs:subClassOf ").append(RuleWriter.iri(prefix, parent));
            }
            if (type.displayNameAttribute() != null) {
                out.append(" ;\n    ").append(V).append("displayNameProperty ").append(RuleWriter.iri(prefix, type.displayNameAttribute()));
            }
            out.append(" .\n");
        }
        TreeMap<String, RelationTypeDefinition> relations = new TreeMap<>(PackOrder.STRINGS);
        relationTypes.forEach(relation -> relations.put(relation.name(), relation));
        for (RelationTypeDefinition relation : relations.values()) {
            out.append('\n').append(RuleWriter.iri(prefix, relation.name())).append(" a owl:ObjectProperty");
            labels(out, relation.label(), localized.get(relation.name()));
            out.append(" ;\n    rdfs:domain ").append(RuleWriter.iri(prefix, relation.sourceType()));
            out.append(" ;\n    rdfs:range ").append(RuleWriter.iri(prefix, relation.targetType()));
            out.append(" ;\n    ").append(V).append("impactDirection ").append(V).append(switch (relation.impactDirection()) {
                case SOURCE_TO_TARGET -> "SourceToTarget";
                case TARGET_TO_SOURCE -> "TargetToSource";
                case BOTH -> "Both";
                case NONE -> "None";
            });
            out.append(" .\n");
        }
        TreeMap<String, AttributeDefinition> properties = new TreeMap<>(PackOrder.STRINGS);
        attributes.forEach(attribute -> properties.put(attribute.name(), attribute));
        for (AttributeDefinition attribute : properties.values()) {
            out.append('\n').append(RuleWriter.iri(prefix, attribute.name())).append(" a owl:DatatypeProperty");
            labels(out, attribute.label(), localized.get(attribute.name()));
            out.append(" ;\n    rdfs:domain ").append(RuleWriter.iri(prefix, attribute.entityType()));
            out.append(" ;\n    rdfs:range xsd:").append(switch (attribute.valueFormat()) {
                case STRING -> "string";
                case INTEGER -> "integer";
                case DECIMAL -> "decimal";
                case DATE -> "date";
                case BOOLEAN -> "boolean";
            });
            if (attribute.mapGroupLevel() != null) {
                out.append(" ;\n    ").append(V).append("mapGroupLevel ").append(attribute.mapGroupLevel());
            }
            if (attribute.sensitive()) {
                out.append(" ;\n    ").append(V).append("sensitive true");
            }
            out.append(" .\n");
        }
        return out.toString();
    }

    /** 그 정의의 온톨로지를 쓴다. */
    static String write(PackDefinition pack) {
        return write(pack.packId(), pack.entityTypes(), pack.relationTypes(), pack.attributes(), pack.localizedLabels());
    }

    private static void labels(StringBuilder out, String label, TreeMap<String, String> localized) {
        out.append(" ;\n    rdfs:label ").append(RuleWriter.text(label));
        if (localized != null) {
            localized.forEach((language, text) -> out.append(" , ").append(RuleWriter.text(text)).append('@').append(language));
        }
    }
}
