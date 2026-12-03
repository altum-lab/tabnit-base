package com.altumlab.tabnit.pack;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.apache.jena.graph.Graph;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.graph.Triple;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.sparql.graph.GraphFactory;

/**
 * 행의 점수: 입력 파일의 행 하나가 만드는 개체와 그 값에 Pack 의 제약 (SHACL)을 걸어 낸다 (카드 C-22, D6 6절 "행의 점수",
 * D2 AD-496).
 *
 * <p><b>점수 = 제약을 지킨 속성의 수 ÷ 제약이 걸린 속성의 수</b>, 소수 둘째 자리까지 (반은 올린다). 걸린 속성이 없으면 1 이다.
 *
 * <ul>
 * <li><b>제약이 걸린 속성</b>: 그 개체의 유형 (과 그 상위 유형)을 {@code sh:targetClass} 로 겨냥한 제약의
 * {@code sh:property} 가운데 {@code sh:path} 가 속성 하나인 것. 같은 속성에 제약이 여럿 걸려도 한 속성이다. 꺼 둔 것
 * ({@code sh:deactivated})과 어김이 아닌 심각도 (경고, 알림)의 것은 세지 않는다. 그 밖의 방식으로 건 제약 (속성을 가진
 * 것을 겨냥한 것, 경로가 식인 것, 관계에 건 것)은 점수에 들지 않는다: 그것들은 전체 자료에 거는 보고에 나온다.</li>
 * <li><b>그 행이 적는 속성만</b> 센다: 그 입력 자료의 매핑이 그 개체에 적지 않는 속성은 그 행의 품질이 아니다 (다른 입력
 * 자료가 적는다).</li>
 * <li><b>어긴 속성</b>: 걸린 속성 가운데, 그 개체에서 어김 ({@code sh:Violation})이 하나라도 난 속성. 한 속성이 제약 둘을
 * 함께 어겨도 한 번만 센다.</li>
 * <li>개체가 여럿인 행은 개체마다 센 것을 합친다.</li>
 * </ul>
 *
 * <p>행은 서로 닿지 않는다: 행마다 따로 매긴다. 저장소를 쓰지 않는다. 같은 입력에는 같은 결과다.
 */
public final class RowQuality {

    private static final String SH = "http://www.w3.org/ns/shacl#";

    /** 점수의 소수 자리. */
    public static final int SCALE = 2;

    private static final BigDecimal FULL = BigDecimal.ONE.setScale(SCALE);

    private RowQuality() {
    }

    /**
     * 행이 만드는 개체 하나.
     *
     * @param entityType 유형
     * @param written 그 입력 자료의 매핑이 이 개체에 적는 속성의 이름 (값이 비어도 적는 속성이다)
     * @param values 그 행이 적은 값. 속성의 이름에서 표준 표기의 값. 값이 없는 속성은 넣지 않는다
     */
    public record Entity(String entityType, Set<String> written, Map<String, String> values) {

        public Entity {
            Objects.requireNonNull(entityType, "유형은 반드시 있어야 합니다");
            TreeSet<String> names = new TreeSet<>(PackOrder.STRINGS);
            names.addAll(written);
            written = Collections.unmodifiableSortedSet(names);
            TreeMap<String, String> sorted = new TreeMap<>(PackOrder.STRINGS);
            sorted.putAll(values);
            values = Collections.unmodifiableSortedMap(sorted);
        }
    }

    /**
     * 행 하나의 점수.
     *
     * @param score 0 ~ 1, 소수 둘째 자리
     * @param constrained 제약이 걸린 속성의 수 (개체마다 센 것의 합)
     * @param failedAttributes 어긴 속성의 이름. 글자 코드 순이고 겹치지 않는다
     */
    public record Score(BigDecimal score, int constrained, List<String> failedAttributes) {

        public Score {
            failedAttributes = List.copyOf(failedAttributes);
        }
    }

    /**
     * @param pack 적재된 Pack 의 정의
     * @param rows 행마다, 그 행이 만드는 개체들
     * @return 행마다의 점수. 넘긴 차례 그대로다
     * @throws IllegalStateException 저장된 제약의 글을 읽을 수 없을 때 (적재할 때 검증하므로 일어나지 않아야 한다)
     */
    public static List<Score> score(PackDefinition pack, List<List<Entity>> rows) {
        Objects.requireNonNull(pack, "Pack 의 정의는 반드시 있어야 합니다");
        Objects.requireNonNull(rows, "행은 반드시 있어야 합니다 (없으면 빈 목록)");
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, Set<String>> constrained = constrainedAttributes(pack);

        // 행마다 따로 매긴다: 개체마다 그 행과 자리로 지어낸 식별자를 준다. 같은 개체가 두 행에 있어도 서로 닿지 않는다.
        List<ConstraintData.Entity> entities = new ArrayList<>();
        List<ConstraintData.Value> values = new ArrayList<>();
        TreeMap<String, int[]> placeById = new TreeMap<>(PackOrder.STRINGS);
        List<List<Set<String>>> counted = new ArrayList<>();
        for (int r = 0; r < rows.size(); r++) {
            List<Set<String>> perEntity = new ArrayList<>();
            for (int e = 0; e < rows.get(r).size(); e++) {
                Entity entity = rows.get(r).get(e);
                TreeSet<String> names = new TreeSet<>(PackOrder.STRINGS);
                for (String name : constrained.getOrDefault(entity.entityType(), Set.of())) {
                    if (entity.written().contains(name)) {
                        names.add(name);
                    }
                }
                perEntity.add(names);
                if (names.isEmpty()) {
                    continue;
                }
                String id = r + "|" + e;
                placeById.put(id, new int[] { r, e });
                entities.add(new ConstraintData.Entity(id, entity.entityType()));
                for (Map.Entry<String, String> value : entity.values().entrySet()) {
                    values.add(new ConstraintData.Value(id, value.getKey(), value.getValue()));
                }
            }
            counted.add(perEntity);
        }

        // 어긴 것: 행, 개체, 속성.
        List<List<Set<String>>> failed = new ArrayList<>();
        for (List<Set<String>> perEntity : counted) {
            List<Set<String>> row = new ArrayList<>();
            perEntity.forEach(names -> row.add(new TreeSet<>(PackOrder.STRINGS)));
            failed.add(row);
        }
        if (!entities.isEmpty()) {
            // 값이 하나도 없는 개체도 있는 것으로 건다: 있어야 하는 속성을 값 없이 지나치지 못한다.
            for (ConstraintViolation violation : ConstraintChecker.check(pack, new ConstraintData(entities, List.of(), values),
                    placeById.keySet())) {
                if (violation.severity() != ConstraintViolation.Severity.VIOLATION
                        || violation.pathKind() != ConstraintViolation.PathKind.ATTRIBUTE) {
                    continue;
                }
                int[] place = placeById.get(violation.entityId());
                if (place != null && counted.get(place[0]).get(place[1]).contains(violation.pathName())) {
                    failed.get(place[0]).get(place[1]).add(violation.pathName());
                }
            }
        }

        List<Score> scores = new ArrayList<>();
        for (int r = 0; r < rows.size(); r++) {
            int total = 0;
            int broken = 0;
            TreeSet<String> names = new TreeSet<>(PackOrder.STRINGS);
            for (int e = 0; e < counted.get(r).size(); e++) {
                total += counted.get(r).get(e).size();
                broken += failed.get(r).get(e).size();
                names.addAll(failed.get(r).get(e));
            }
            BigDecimal score = total == 0 ? FULL
                    : BigDecimal.valueOf(total - broken).divide(BigDecimal.valueOf(total), SCALE, RoundingMode.HALF_UP);
            scores.add(new Score(score, total, List.copyOf(names)));
        }
        return scores;
    }

    /**
     * 유형마다 제약이 걸린 속성. 상위 유형에 걸린 것이 하위 유형에도 걸린다. 걸린 속성이 없는 유형은 넣지 않는다.
     *
     * @return 유형의 이름에서 속성의 이름들. 둘 다 글자 코드 순이다
     * @throws IllegalStateException 저장된 제약의 글을 읽을 수 없을 때
     */
    public static Map<String, Set<String>> constrainedAttributes(PackDefinition pack) {
        Objects.requireNonNull(pack, "Pack 의 정의는 반드시 있어야 합니다");
        if (pack.constraints().isBlank()) {
            return Map.of();
        }
        String prefix = PackReader.PACK_ADDRESS + pack.packId() + ":";
        Graph shapes = GraphFactory.createDefaultGraph();
        try {
            RDFParser.fromString(pack.constraints(), Lang.TURTLE).errorHandler(new PackReader.StopAtFirst()).parse(shapes);
        }
        catch (RuntimeException | StackOverflowError e) {
            throw new IllegalStateException("Pack " + pack.packId() + " 의 저장된 제약을 읽을 수 없습니다. Pack 을 다시 적재하세요.", e);
        }
        TreeSet<String> attributes = new TreeSet<>(PackOrder.STRINGS);
        pack.attributes().forEach(attribute -> attributes.add(attribute.name()));
        TreeMap<String, EntityTypeDefinition> types = new TreeMap<>(PackOrder.STRINGS);
        pack.entityTypes().forEach(type -> types.put(type.name(), type));

        // 유형을 겨냥한 제약이 그 유형에 직접 건 속성.
        TreeMap<String, TreeSet<String>> direct = new TreeMap<>(PackOrder.STRINGS);
        Node targetClass = NodeFactory.createURI(SH + "targetClass");
        Node property = NodeFactory.createURI(SH + "property");
        Node path = NodeFactory.createURI(SH + "path");
        for (Triple target : shapes.find(Node.ANY, targetClass, Node.ANY).toList()) {
            String type = name(target.getObject(), prefix);
            if (type == null || !types.containsKey(type) || off(shapes, target.getSubject())) {
                continue;
            }
            for (Triple held : shapes.find(target.getSubject(), property, Node.ANY).toList()) {
                Node shape = held.getObject();
                if (off(shapes, shape) || !violation(shapes, shape)) {
                    continue;
                }
                for (Triple at : shapes.find(shape, path, Node.ANY).toList()) {
                    String attribute = name(at.getObject(), prefix);
                    if (attribute != null && attributes.contains(attribute)) {
                        direct.computeIfAbsent(type, key -> new TreeSet<>(PackOrder.STRINGS)).add(attribute);
                    }
                }
            }
        }

        TreeMap<String, Set<String>> all = new TreeMap<>(PackOrder.STRINGS);
        for (String type : types.keySet()) {
            TreeSet<String> names = new TreeSet<>(PackOrder.STRINGS);
            TreeSet<String> seen = new TreeSet<>(PackOrder.STRINGS);
            List<String> waiting = new ArrayList<>(List.of(type));
            while (!waiting.isEmpty()) {
                String current = waiting.remove(waiting.size() - 1);
                if (!seen.add(current)) {
                    continue;
                }
                names.addAll(direct.getOrDefault(current, new TreeSet<>(PackOrder.STRINGS)));
                EntityTypeDefinition definition = types.get(current);
                if (definition != null) {
                    waiting.addAll(definition.parents());
                }
            }
            if (!names.isEmpty()) {
                all.put(type, Collections.unmodifiableSortedSet(names));
            }
        }
        return Collections.unmodifiableSortedMap(all);
    }

    /** 이 Pack 의 주소이면 그 이름, 아니면 null. */
    private static String name(Node node, String prefix) {
        return node.isURI() && node.getURI().startsWith(prefix) ? node.getURI().substring(prefix.length()) : null;
    }

    /** 꺼 둔 제약인가 ({@code sh:deactivated true}). */
    private static boolean off(Graph shapes, Node shape) {
        for (Triple triple : shapes.find(shape, NodeFactory.createURI(SH + "deactivated"), Node.ANY).toList()) {
            // 참·거짓의 참만 꺼 둔 것이다 (xsd:boolean 의 true 와 1). 수 1 이나 글자 "true" 는 아니다: 제약을 거는 쪽과
            // 같은 기준이다.
            Node value = triple.getObject();
            if (value.isLiteral() && (PackReader.XSD + "boolean").equals(value.getLiteralDatatypeURI())
                    && (value.getLiteralLexicalForm().trim().equals("true") || value.getLiteralLexicalForm().trim().equals("1"))) {
                return true;
            }
        }
        return false;
    }

    /** 어김을 내는 제약인가: 심각도를 적지 않았거나 {@code sh:Violation} 이다. */
    private static boolean violation(Graph shapes, Node shape) {
        List<Triple> severities = shapes.find(shape, NodeFactory.createURI(SH + "severity"), Node.ANY).toList();
        if (severities.isEmpty()) {
            return true;
        }
        for (Triple severity : severities) {
            if (severity.getObject().isURI() && severity.getObject().getURI().equals(SH + "Violation")) {
                return true;
            }
        }
        return false;
    }
}
