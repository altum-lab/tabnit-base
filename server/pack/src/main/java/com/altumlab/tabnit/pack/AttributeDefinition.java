package com.altumlab.tabnit.pack;

/**
 * 속성의 정의 (D6 5절).
 *
 * @param name 이름
 * @param label 화면에 보일 이름
 * @param entityType 이 속성을 갖는 개체 유형. 그 하위 유형도 갖는다
 * @param valueFormat 값의 형식
 * @param mapGroupLevel 지도의 노드를 이 속성의 값으로 묶는 단계 (카드 D-41, D2 AD-565). 1 이 가장 바깥이다. 묶지 않으면 null
 */
public record AttributeDefinition(String name, String label, String entityType, ValueFormat valueFormat, Integer mapGroupLevel) {

    /** 지도를 묶는 단계로 적을 수 있는 가장 큰 값. */
    public static final int MAX_MAP_GROUP_LEVEL = 3;

    /** 단계는 1 부터 {@link #MAX_MAP_GROUP_LEVEL} 까지다: 손으로 만든 정의도 그 밖의 값을 담지 못한다. */
    public AttributeDefinition {
        if (mapGroupLevel != null && (mapGroupLevel < 1 || mapGroupLevel > MAX_MAP_GROUP_LEVEL)) {
            throw new IllegalArgumentException("지도를 묶는 단계는 1 부터 " + MAX_MAP_GROUP_LEVEL + " 까지의 정수여야 합니다. 받은 값: "
                    + mapGroupLevel + " (속성 " + name + ")");
        }
    }

    /** 지도를 묶지 않는 속성. */
    public AttributeDefinition(String name, String label, String entityType, ValueFormat valueFormat) {
        this(name, label, entityType, valueFormat, null);
    }
}
