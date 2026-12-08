package com.altumlab.tabnit.document;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 연결의 제안 하나 (기능 6-4, D5 6-2절): "이 개정이 이 개체를 가리킨다"고 본 것.
 *
 * @param proposalNo 그 개정 안의 차례. 1 부터
 * @param entityId 가리킨다고 본 개체. 후보가 여럿이라 정하지 못했으면 null
 * @param candidates 정하지 못했을 때의 후보의 개체들. 식별자의 글자 코드 순. 정했으면 비어 있다
 * @param fragmentSeq 근거 위치: 조각의 차례. 손으로 더한 것은 null
 * @param charStart 그 조각의 글에서 시작하는 자리 (0 부터). 없으면 null
 * @param charEnd 끝나는 자리 (제외). 없으면 null
 * @param matchedText 그 자리의 글자. 없으면 null
 * @param matchedAttribute 일치를 본 속성의 이름 (개체의 키면 {@link DocumentBinding#ENTITY_KEY}). 없으면 null
 * @param confidence 신뢰도 (0 ~ 1). 일치와 손으로 더한 것은 1 이다
 * @param modelName 모델의 이름. 모델의 제안이 아니면 null
 * @param decidedBy 확인하거나 물리친 사람. 자동으로 확정한 것은 null
 */
public record DocumentLinkProposal(int proposalNo, String entityId, List<String> candidates, Integer fragmentSeq, Integer charStart,
        Integer charEnd, String matchedText, Method method, String matchedAttribute, BigDecimal confidence, String modelName, Status status,
        Instant decidedAt, String decidedBy, String comment) {

    /** 제안이 나온 길: 식별자의 일치, 이름의 일치, 모델, 사람이 더했다. */
    public enum Method {
        IDENTIFIER, NAME, MODEL, MANUAL
    }

    /** 확인을 기다린다, 확정했다, 물리쳤다. */
    public enum Status {
        PROPOSED, CONFIRMED, REJECTED
    }

    public DocumentLinkProposal {
        candidates = List.copyOf(candidates);
    }
}
