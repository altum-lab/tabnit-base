package com.altumlab.tabnit.core;

/**
 * 저장소에 든 개체와 관계의 수 (D2 AD-434). 유효기간과 무관하게 저장된 행 전부다.
 *
 * @param entities 개체의 수. 모든 Pack 의 것
 * @param relations 관계의 수. 끝난 것과 아직 시작하지 않은 것을 함께 센다
 * @param danglingRelations 끝이 없는 관계의 수: 출발이나 도착의 개체가 저장소에 없는 관계. 저장소가 막고 있어 0 이어야 한다
 */
public record StoredCounts(long entities, long relations, long danglingRelations) {

    public StoredCounts {
        if (entities < 0 || relations < 0 || danglingRelations < 0) {
            throw new IllegalArgumentException("수는 0 이상이어야 합니다. 받은 값: 개체 " + entities + ", 관계 " + relations
                    + ", 끝이 없는 관계 " + danglingRelations + ".");
        }
    }
}
