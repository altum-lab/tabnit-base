package com.altumlab.tabnit.pack;

import java.util.List;

/**
 * 규칙 하나 (D8 2절). 규칙을 실행하는 것은 rules 모듈이다. 여기에는 읽어서 검증한 정의만 있다.
 *
 * <p>Pack 의 정의에 담긴 규칙의 목록은 규칙 번호 순이다. 평가하는 차례(우선순위, 그다음 규칙 번호. D2 AD-103)가 아니다.
 * 평가하는 쪽이 그 차례로 다시 늘어놓는다.
 *
 * @param ruleNo 규칙 번호. 글자다. Pack 안에서 겹치지 않고 자릿수가 모두 같다
 * @param label 화면에 보일 규칙의 이름
 * @param priority 우선순위. 1 이상. 수가 작을수록 먼저다
 * @param changeKinds 어떤 종류의 변동에 걸리는가. 하나 이상. 규칙에 적지 않았으면 모든 종류다
 * @param appliesTo 조치의 대상이 영향 대상인가 변동 대상인가
 * @param targetType 조치를 만들 대상의 개체 유형. 하위 유형도 해당한다
 * @param conditions 조건. 모두 만족해야 한다. 정해진 차례다 (대상, 유형, 속성, 비교, 값). 없을 수 있다
 * @param actionText 조치에 담을 해야 할 일의 문구
 * @param dueInDays 기한까지의 일수. 세는 곳(dueFromAttribute)을 적지 않았으면 0 이상이고 판의 적용일에서 센다.
 *        적었으면 그 날짜에서 세고 음수일 수 있다 (-45 는 45일 전이다, D2 AD-437)
 * @param inputSources 어느 입력 자료에서 나온 변동에 걸리는가. 글자 코드 순. 비어 있으면 모든 입력 자료다 (D2 AD-290)
 * @param changedAttributes 그 행에서 이 속성 가운데 하나가 바뀌었을 때 걸린다. 글자 코드 순 (D2 AD-291)
 * @param changedRelationTypes 그 행에서 이 관계 유형 가운데 하나가 바뀌었을 때 걸린다. 글자 코드 순.
 *        속성과 관계 유형이 모두 비어 있으면 무엇이 바뀌든 걸린다. 하나라도 적었으면 적은 것 가운데 하나가 바뀌어야 한다
 * @param dueFromSubject 기한을 어느 대상의 속성에서 세는가: 변동 대상인가 영향 대상인가. 판의 적용일에서 세면 null (D2 AD-437)
 * @param dueFromAttribute 기한을 세는 날짜 속성의 이름. 판의 적용일에서 세면 null. dueFromSubject 와 함께 있거나 함께 없다
 * @param enabled 켜져 있는가. 꺼 둔 규칙은 조치를 만들지 않는다. 규칙의 파일에 적지 않으면 켜짐이다 (D2 AD-443)
 * @param assigneeRole 조치의 담당자를 정하는 역할. Pack 의 배정 표에서 이 역할의 줄을 찾는다. 적지 않았으면 null 이고 그
 *        규칙의 조치는 미배정이다 (D2 AD-450)
 * @param assigneeScopeAttribute 배정 표의 범위 값과 견줄, 조치의 대상의 속성의 이름. 적지 않았으면 null 이고 그 역할의
 *        "그 밖"의 줄만 쓴다. assigneeRole 없이 있을 수 없다
 * @param repeatWithinDays 되풀이된 변동에만 걸리는 규칙의 창의 길이 (일). 그 변동 대상에, 판의 적용일에서 이만큼 전의 날부터
 *        적용일까지 (두 끝을 넣는다) 변동이 있었던 판을 센다. 되풀이를 가리지 않으면 null (D2 AD-570, AD-574)
 * @param repeatAtLeast 그 창 안의 그런 판이 이 수 이상일 때 걸린다 (이번 판을 넣어 센다). repeatWithinDays 와 함께 있거나 함께 없다
 */
public record RuleDefinition(String ruleNo, String label, int priority, List<RuleChangeKind> changeKinds,
        RuleSubject appliesTo, String targetType, List<RuleCondition> conditions, String actionText, int dueInDays,
        List<String> inputSources, List<String> changedAttributes, List<String> changedRelationTypes,
        RuleSubject dueFromSubject, String dueFromAttribute, boolean enabled, String assigneeRole,
        String assigneeScopeAttribute, Integer repeatWithinDays, Integer repeatAtLeast) {

    /** 창의 길이의 한도 (일). */
    public static final int MAX_REPEAT_WITHIN_DAYS = 3650;

    /** 되풀이의 수의 범위. 한 번은 되풀이가 아니다. */
    public static final int MIN_REPEAT_AT_LEAST = 2;

    public static final int MAX_REPEAT_AT_LEAST = 1000;

    public RuleDefinition {
        if ((repeatWithinDays == null) != (repeatAtLeast == null)) {
            throw new IllegalArgumentException("되풀이의 창의 길이와 수는 함께 적거나 함께 비웁니다 (규칙 " + ruleNo + ").");
        }
        if (repeatWithinDays != null && (repeatWithinDays < 0 || repeatWithinDays > MAX_REPEAT_WITHIN_DAYS
                || repeatAtLeast < MIN_REPEAT_AT_LEAST || repeatAtLeast > MAX_REPEAT_AT_LEAST)) {
            throw new IllegalArgumentException("되풀이의 창은 0 부터 " + MAX_REPEAT_WITHIN_DAYS + " 일, 수는 " + MIN_REPEAT_AT_LEAST
                    + " 부터 " + MAX_REPEAT_AT_LEAST + " 번까지입니다 (규칙 " + ruleNo + ").");
        }
        changeKinds = List.copyOf(changeKinds);
        conditions = List.copyOf(conditions);
        inputSources = List.copyOf(inputSources);
        changedAttributes = List.copyOf(changedAttributes);
        changedRelationTypes = List.copyOf(changedRelationTypes);
    }

    /** 되풀이를 가리지 않는 규칙: 변동이 한 번이어도 걸린다. */
    public RuleDefinition(String ruleNo, String label, int priority, List<RuleChangeKind> changeKinds, RuleSubject appliesTo,
            String targetType, List<RuleCondition> conditions, String actionText, int dueInDays, List<String> inputSources,
            List<String> changedAttributes, List<String> changedRelationTypes, RuleSubject dueFromSubject,
            String dueFromAttribute, boolean enabled, String assigneeRole, String assigneeScopeAttribute) {
        this(ruleNo, label, priority, changeKinds, appliesTo, targetType, conditions, actionText, dueInDays, inputSources,
                changedAttributes, changedRelationTypes, dueFromSubject, dueFromAttribute, enabled, assigneeRole,
                assigneeScopeAttribute, null, null);
    }

    /** 되풀이된 변동에만 걸리는 규칙인가. */
    public boolean limitsRepeats() {
        return repeatWithinDays != null;
    }

    /** 담당자를 정하지 않는 규칙: 그 조치는 미배정이다. */
    public RuleDefinition(String ruleNo, String label, int priority, List<RuleChangeKind> changeKinds, RuleSubject appliesTo,
            String targetType, List<RuleCondition> conditions, String actionText, int dueInDays, List<String> inputSources,
            List<String> changedAttributes, List<String> changedRelationTypes, RuleSubject dueFromSubject,
            String dueFromAttribute, boolean enabled) {
        this(ruleNo, label, priority, changeKinds, appliesTo, targetType, conditions, actionText, dueInDays, inputSources,
                changedAttributes, changedRelationTypes, dueFromSubject, dueFromAttribute, enabled, null, null);
    }

    /** 켜져 있는 규칙. */
    public RuleDefinition(String ruleNo, String label, int priority, List<RuleChangeKind> changeKinds, RuleSubject appliesTo,
            String targetType, List<RuleCondition> conditions, String actionText, int dueInDays, List<String> inputSources,
            List<String> changedAttributes, List<String> changedRelationTypes, RuleSubject dueFromSubject,
            String dueFromAttribute) {
        this(ruleNo, label, priority, changeKinds, appliesTo, targetType, conditions, actionText, dueInDays, inputSources,
                changedAttributes, changedRelationTypes, dueFromSubject, dueFromAttribute, true);
    }

    /** 같은 규칙을 켠 것. 이미 켜져 있으면 그대로다. 꺼 둔 규칙을 켠 것으로 돌려 볼 때 쓴다 (D2 AD-443). */
    public RuleDefinition asEnabled() {
        return enabled ? this
                : new RuleDefinition(ruleNo, label, priority, changeKinds, appliesTo, targetType, conditions, actionText,
                        dueInDays, inputSources, changedAttributes, changedRelationTypes, dueFromSubject, dueFromAttribute, true,
                        assigneeRole, assigneeScopeAttribute, repeatWithinDays, repeatAtLeast);
    }

    /** 기한을 판의 적용일에서 세는 규칙. */
    public RuleDefinition(String ruleNo, String label, int priority, List<RuleChangeKind> changeKinds, RuleSubject appliesTo,
            String targetType, List<RuleCondition> conditions, String actionText, int dueInDays, List<String> inputSources,
            List<String> changedAttributes, List<String> changedRelationTypes) {
        this(ruleNo, label, priority, changeKinds, appliesTo, targetType, conditions, actionText, dueInDays, inputSources,
                changedAttributes, changedRelationTypes, null, null);
    }

    /** 모든 입력 자료에, 무엇이 바뀌든 걸리는 규칙. */
    public RuleDefinition(String ruleNo, String label, int priority, List<RuleChangeKind> changeKinds, RuleSubject appliesTo,
            String targetType, List<RuleCondition> conditions, String actionText, int dueInDays) {
        this(ruleNo, label, priority, changeKinds, appliesTo, targetType, conditions, actionText, dueInDays, List.of(),
                List.of(), List.of());
    }

    /** 그 행에서 바뀐 것을 가리는 규칙인가. */
    public boolean limitsChangedItems() {
        return !changedAttributes.isEmpty() || !changedRelationTypes.isEmpty();
    }
}
