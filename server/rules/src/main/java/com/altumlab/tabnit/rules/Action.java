package com.altumlab.tabnit.rules;

import com.altumlab.tabnit.pack.RuleSubject;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 조치 하나: 해야 할 일 (D8 5절, D5 6절 action).
 *
 * @param id 조치의 식별자. (변동 이벤트, 규칙 번호, 대상 개체)를 이은 글자 (D2 AD-60)
 * @param packId 어느 Pack 의 조치인가
 * @param changeEventId 어느 변동에서 나왔는가
 * @param ruleNo 근거 규칙의 번호
 * @param ruleLabel 만들 때의 그 규칙의 이름 (D2 AD-226)
 * @param actionText 해야 할 일. 만들 때 그 규칙에 적혀 있던 문구 그대로다
 * @param priority 우선순위. 수가 작을수록 먼저다
 * @param appliesTo 대상이 영향 대상인가 변동 대상인가. 변동 대상이면 근거 경로가 없다 (D2 AD-102)
 * @param targetEntityId 대상 개체
 * @param targetEntityType 대상 개체의 유형. 만들 때의 값
 * @param basisEntityId 근거가 되는 개체. 변동이 생긴 행의 주 개체다 (D2 AD-120)
 * @param basisInputSourceId 그 변동이 나온 입력 자료
 * @param basisEditionNo 그 변동이 나온 판의 번호 (D2 AD-98)
 * @param effectiveDate 그 판의 적용일
 * @param dueDate 기한. 적용일에 규칙이 적은 일수를 더한 날짜 (D2 AD-99). 규칙이 세는 곳을 적었으면 그 날짜 속성의
 *        값에 일수를 더한 날짜다: 적용일보다 앞일 수 있다 (D2 AD-437)
 * @param status 상태
 * @param createdAt 만든 때. 밖에서 받은 시각
 * @param assignee 담당자. 사용자의 아이디. 미배정이면 null. 만들 때 Pack 의 배정 표로 정해지고, 그 뒤에 표가 바뀌어도
 *        그대로다 (D2 AD-450)
 * @param assignmentRevision 담당자가 정해지거나 바뀐 횟수. 배정 이력의 마지막 줄의 차례와 같고, 미배정으로 만들어져
 *        아무도 맡기지 않았으면 0 이다. 담당자를 바꾸는 사람이 자기가 본 배정이 지금의 것인지 견주는 데 쓴다 (D2 AD-451)
 * @param revision 상태가 바뀐 횟수. 이력의 마지막 줄의 차례와 같고, 한 번도 바뀌지 않았으면 0 이다. 상태를 바꾸는
 *        사람이 자기가 본 조치가 지금의 것인지 견주는 데 쓴다 (D2 AD-449)
 */
public record Action(String id, String packId, String changeEventId, String ruleNo, String ruleLabel, String actionText,
        int priority, RuleSubject appliesTo, String targetEntityId, String targetEntityType, String basisEntityId,
        String basisInputSourceId, int basisEditionNo, LocalDate effectiveDate, LocalDate dueDate, ActionStatus status,
        Instant createdAt, int revision, String assignee, int assignmentRevision) {

    /**
     * 조치의 내용이 같은가 (D2 AD-441). 돌려 본 조치를 저장된 조치와 견주는 데 쓴다.
     *
     * <p>식별자, Pack, 변동, 규칙의 번호와 이름, 문구, 우선순위, 대상(어느 쪽인가, 개체, 유형), 근거(개체, 입력 자료, 판),
     * 적용일, 기한을 본다. **상태와 바뀐 횟수와 담당자(와 그 바뀐 횟수)와 만든 때는 보지 않는다**: 저장된 조치는 확정됐을 수 있고, 담당자는 만든 뒤에
     * 표가 바뀌었거나 사람이 바꿨을 수 있고, 만든 때는 저장한 때다.
     * 조치에 항목을 더하면 여기에도 더할지 정한다.
     */
    public boolean sameContentAs(Action other) {
        return other != null && id.equals(other.id) && packId.equals(other.packId)
                && changeEventId.equals(other.changeEventId) && ruleNo.equals(other.ruleNo)
                && ruleLabel.equals(other.ruleLabel) && actionText.equals(other.actionText) && priority == other.priority
                && appliesTo == other.appliesTo && targetEntityId.equals(other.targetEntityId)
                && targetEntityType.equals(other.targetEntityType) && basisEntityId.equals(other.basisEntityId)
                && basisInputSourceId.equals(other.basisInputSourceId) && basisEditionNo == other.basisEditionNo
                && effectiveDate.equals(other.effectiveDate) && dueDate.equals(other.dueDate);
    }
}
