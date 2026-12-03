package com.altumlab.tabnit.core;

import java.math.BigInteger;
import java.util.List;
import java.util.Objects;

/**
 * 두 개체 사이의 가장 짧은 경로 (D2 AD-413, D5 3절).
 *
 * @param found 경로를 찾았는가
 * @param limitReached 한도(최대 길이, 훑는 개체의 수) 때문에 멈췄는가. 참이면 "없다"가 아니라 "한도 안에서 찾지 못했다"다.
 *        찾았으면 거짓이다
 * @param relations 경로의 관계. 출발 개체 쪽부터 차례대로다. 찾지 못했거나 두 개체가 같으면 비어 있다.
 *        관계에 적힌 방향(출발, 도착)은 저장된 그대로다: 걸어간 방향과 다를 수 있다
 * @param entityIds 경로가 지나는 개체. 출발 개체에서 도착 개체까지 차례대로다 (관계의 수보다 하나 많다).
 *        찾지 못했으면 비어 있다
 * @param shortestPathCount 같은 길이의 가장 짧은 경로가 몇 개인가 (D2 AD-507). 경로 하나는 관계의 차례다: 지나는
 *        관계가 하나라도 다르면 다른 경로다 (두 개체 사이에 관계가 둘이면 경로도 둘). 언제나 정확한 수다: 아주 커도
 *        줄이거나 어림하지 않는다. 두 개체가 같으면 1 (길이 0 의 경로 하나), 찾지 못했으면 0 이다 (한도에서 멈췄을
 *        때도 0 이다: 일부만 센 수를 주지 않는다)
 */
public record RelationPath(boolean found, boolean limitReached, List<Relation> relations, List<String> entityIds,
        BigInteger shortestPathCount) {

    public RelationPath {
        relations = List.copyOf(relations);
        entityIds = List.copyOf(entityIds);
        Objects.requireNonNull(shortestPathCount, "가장 짧은 경로의 수는 반드시 있어야 합니다");
        if (shortestPathCount.signum() < 0 || found == (shortestPathCount.signum() == 0)) {
            throw new IllegalArgumentException("가장 짧은 경로의 수는 찾았으면 1 이상, 찾지 못했으면 0 이어야 합니다. 받은 값: "
                    + shortestPathCount + ", 찾았는가: " + found + ".");
        }
    }
}
