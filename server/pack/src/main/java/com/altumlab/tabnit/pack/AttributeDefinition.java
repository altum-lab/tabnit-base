package com.altumlab.tabnit.pack;

/**
 * 속성의 정의 (D6 5절).
 *
 * @param name 이름
 * @param label 화면에 보일 이름
 * @param entityType 이 속성을 갖는 개체 유형. 그 하위 유형도 갖는다
 * @param valueFormat 값의 형식
 * @param mapGroupLevel 지도의 노드를 이 속성의 값으로 묶는 단계 (카드 D-41, D2 AD-565). 1 이 가장 바깥이다. 묶지 않으면 null
 * @param sensitive 가릴 속성인가 (카드 B-46, D2 AD-577). true 면 가린 값 보기 권한이 없는 요청에는 이 속성의 값을 주지 않는다.
 *        가리는 일은 api 가 한다: 엔진 (규칙, 제약, 매핑)은 값을 그대로 읽는다. 지도를 묶는 속성은 가릴 수 없다
 */
public record AttributeDefinition(String name, String label, String entityType, ValueFormat valueFormat, Integer mapGroupLevel,
        boolean sensitive) {

    /** 지도를 묶는 단계로 적을 수 있는 가장 큰 값. */
    public static final int MAX_MAP_GROUP_LEVEL = 3;

    /** 단계는 1 부터 {@link #MAX_MAP_GROUP_LEVEL} 까지다: 손으로 만든 정의도 그 밖의 값을 담지 못한다. */
    public AttributeDefinition {
        if (mapGroupLevel != null && (mapGroupLevel < 1 || mapGroupLevel > MAX_MAP_GROUP_LEVEL)) {
            throw new IllegalArgumentException("지도를 묶는 단계는 1 부터 " + MAX_MAP_GROUP_LEVEL + " 까지의 정수여야 합니다. 받은 값: "
                    + mapGroupLevel + " (속성 " + name + ")");
        }
        if (sensitive && mapGroupLevel != null) {
            throw new IllegalArgumentException("가릴 속성은 지도를 묶는 속성으로 쓸 수 없습니다 (속성 " + name + ")");
        }
    }

    /** 가리지 않는 속성. */
    public AttributeDefinition(String name, String label, String entityType, ValueFormat valueFormat, Integer mapGroupLevel) {
        this(name, label, entityType, valueFormat, mapGroupLevel, false);
    }

    /** 지도를 묶지 않는 속성. */
    public AttributeDefinition(String name, String label, String entityType, ValueFormat valueFormat) {
        this(name, label, entityType, valueFormat, null, false);
    }
}
