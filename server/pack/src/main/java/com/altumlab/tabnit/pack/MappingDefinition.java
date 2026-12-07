package com.altumlab.tabnit.pack;

import java.util.List;

/**
 * 매핑 정의 하나 (D6 7절). 입력 자료 하나에 하나다.
 *
 * @param inputSourceId 입력 자료의 식별자. 출처의 입력 자료가 된다
 * @param fileFormat 파일의 종류
 * @param sheetName 엑셀일 때 읽을 시트. CSV 이면 null
 * @param defaultDatePattern 날짜의 기본 모양. 유효기간의 열과, 모양을 따로 적지 않은 날짜 속성의 열을 이 모양으로 읽는다.
 *        적지 않았으면 null 이고 표준 표기만 받는다 (D2 AD-143)
 * @param requiredColumns 반드시 있어야 하는 열. 적힌 차례 그대로
 * @param itemKeyColumns 항목의 키 열. 적힌 차례 그대로. 이 차례로 이어 항목의 키를 만든다 (D2 AD-122)
 * @param primaryEntity 행의 주 개체 (D2 AD-120)
 * @param entities 행이 만드는 개체. 개체 유형, 키 열 순
 * @param relations 행이 만드는 관계. 관계 유형, 출발, 도착 순
 * @param label 화면에 보일 입력 자료의 이름표. 적지 않았으면 null 이고 화면은 식별자를 보인다 (D2 AD-384).
 *        읽는 법과 적재되는 것에는 닿지 않는다
 * @param contractOperation 이 입력 자료가 오는 API 주소의 이름 (그 API 의 규격의 operationId). 적지 않았으면 null
 *        (카드 I-12, D2 AD-580). API 규격의 두 판을 견줄 때 그 주소에서 빠진 필드를 이 매핑이 열로 읽는지를 보는 데 쓴다.
 *        읽는 법과 적재되는 것에는 닿지 않는다
 */
public record MappingDefinition(String inputSourceId, MappingFileFormat fileFormat, String sheetName,
        String defaultDatePattern, List<String> requiredColumns, List<String> itemKeyColumns, MappedEntityRef primaryEntity,
        List<MappedEntity> entities, List<MappedRelation> relations, String label, java.math.BigDecimal qualityThreshold,
        String contractOperation) {

    /**
     * 변경 묶음의 파일에서 행마다 넣는지 지우는지를 적는 예약 열의 이름 (D6 7절 "변경 묶음", D2 AD-494).
     * 매핑은 이 이름의 열을 읽지 못한다: Pack 을 적재할 때 거부한다.
     */
    public static final String CHANGE_COLUMN = "tabnit_change";


    public MappingDefinition {
        requiredColumns = List.copyOf(requiredColumns);
        itemKeyColumns = List.copyOf(itemKeyColumns);
        entities = List.copyOf(entities);
        relations = List.copyOf(relations);
    }

    /** 오는 주소를 적지 않은 매핑. */
    public MappingDefinition(String inputSourceId, MappingFileFormat fileFormat, String sheetName, String defaultDatePattern,
            List<String> requiredColumns, List<String> itemKeyColumns, MappedEntityRef primaryEntity,
            List<MappedEntity> entities, List<MappedRelation> relations, String label, java.math.BigDecimal qualityThreshold) {
        this(inputSourceId, fileFormat, sheetName, defaultDatePattern, requiredColumns, itemKeyColumns, primaryEntity, entities,
                relations, label, qualityThreshold, null);
    }

    /**
     * 이 매핑이 파일에서 읽는 열의 이름들 (필수 열, 항목의 키, 개체의 키, 속성의 열, 유효기간의 열, 관계의 양 끝의 키).
     * 이름의 글자 코드 순이다. API 규격을 견줄 때 빠진 필드가 이 가운데 있는지를 본다 (D2 AD-580).
     */
    public java.util.SortedSet<String> readColumns() {
        java.util.TreeSet<String> columns = new java.util.TreeSet<>(PackOrder.STRINGS);
        columns.addAll(requiredColumns);
        columns.addAll(itemKeyColumns);
        if (primaryEntity != null && primaryEntity.keyColumn() != null) {
            columns.add(primaryEntity.keyColumn());
        }
        for (MappedEntity entity : entities) {
            columns.add(entity.keyColumn());
            for (MappedAttribute attribute : entity.attributes()) {
                columns.add(attribute.column());
                if (attribute.validFromColumn() != null) {
                    columns.add(attribute.validFromColumn());
                }
                if (attribute.validToColumn() != null) {
                    columns.add(attribute.validToColumn());
                }
            }
        }
        for (MappedRelation relation : relations) {
            columns.add(relation.source().keyColumn());
            columns.add(relation.target().keyColumn());
            if (relation.validFromColumn() != null) {
                columns.add(relation.validFromColumn());
            }
            if (relation.validToColumn() != null) {
                columns.add(relation.validToColumn());
            }
        }
        return java.util.Collections.unmodifiableSortedSet(columns);
    }

    /** 격리의 기준이 없는 매핑: 행을 격리하지 않는다. */
    public MappingDefinition(String inputSourceId, MappingFileFormat fileFormat, String sheetName, String defaultDatePattern,
            List<String> requiredColumns, List<String> itemKeyColumns, MappedEntityRef primaryEntity,
            List<MappedEntity> entities, List<MappedRelation> relations, String label) {
        this(inputSourceId, fileFormat, sheetName, defaultDatePattern, requiredColumns, itemKeyColumns, primaryEntity, entities,
                relations, label, null);
    }

    /** 이름표가 없는 매핑. */
    public MappingDefinition(String inputSourceId, MappingFileFormat fileFormat, String sheetName, String defaultDatePattern,
            List<String> requiredColumns, List<String> itemKeyColumns, MappedEntityRef primaryEntity,
            List<MappedEntity> entities, List<MappedRelation> relations) {
        this(inputSourceId, fileFormat, sheetName, defaultDatePattern, requiredColumns, itemKeyColumns, primaryEntity, entities,
                relations, null);
    }

    /** 화면에 보일 이름: 이름표가 있으면 이름표, 없으면 식별자다. */
    public String shownLabel() {
        return label == null ? inputSourceId : label;
    }

    /**
     * 이름표를 빼고 같은가: 파일을 읽는 법과 행이 만드는 것이 같은가. 판이 들어온 입력 자료의 매핑을 바꿔도 되는지 가리는 데
     * 쓴다. 이름표는 화면에 보이는 글자라 바꿔도 된다 (D2 AD-129, AD-384). 격리의 기준도 견주지 않는다: 행이 만드는 것은
     * 그대로이고, 어느 행을 넣을지만 다음 판부터 달라진다 (D2 AD-496). 오는 주소의 이름도 견주지 않는다 (D2 AD-580).
     */
    public boolean readsLike(MappingDefinition other) {
        return inputSourceId.equals(other.inputSourceId) && fileFormat == other.fileFormat
                && java.util.Objects.equals(sheetName, other.sheetName)
                && java.util.Objects.equals(defaultDatePattern, other.defaultDatePattern)
                && requiredColumns.equals(other.requiredColumns) && itemKeyColumns.equals(other.itemKeyColumns)
                && primaryEntity.equals(other.primaryEntity) && entities.equals(other.entities)
                && relations.equals(other.relations);
    }
}
