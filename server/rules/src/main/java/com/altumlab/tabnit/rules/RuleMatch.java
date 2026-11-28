package com.altumlab.tabnit.rules;

import com.altumlab.tabnit.pack.RuleSubject;
import java.time.LocalDate;

/**
 * 해당하는 (규칙, 대상) 하나. 조치 하나가 될 것이다 (D8 4절).
 *
 * @param ruleNo 규칙 번호
 * @param priority 그 규칙의 우선순위
 * @param appliesTo 대상이 영향 대상인가 변동 대상인가
 * @param targetEntityId 대상 개체의 식별자
 * @param targetEntityType 대상 개체의 유형
 * @param dueFrom 기한을 세는 날짜. 규칙이 세는 곳을 적었을 때 그 속성에서 읽은 값이다. 판의 적용일에서 세는 규칙이면 null
 *        (D2 AD-437)
 */
public record RuleMatch(String ruleNo, int priority, RuleSubject appliesTo, String targetEntityId,
        String targetEntityType, LocalDate dueFrom) {

    /** 기한을 판의 적용일에서 세는 규칙의 것. */
    public RuleMatch(String ruleNo, int priority, RuleSubject appliesTo, String targetEntityId, String targetEntityType) {
        this(ruleNo, priority, appliesTo, targetEntityId, targetEntityType, null);
    }
}
