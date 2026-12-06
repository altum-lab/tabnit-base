package com.altumlab.tabnit.rules;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 변동 하나를 섀도의 규칙으로 평가한 것 (D8 10절 "섀도 평가", D2 AD-569).
 *
 * @param draftHash 평가한 작업 사본의 지문
 * @param failureCode 평가하지 못했을 때의 이유의 코드. 평가했으면 null
 * @param actualCount 적재된 규칙이 실제로 만든 조치의 수
 * @param shadowCount 섀도의 규칙이 만들었을 조치의 수. 평가하지 못했으면 0
 * @param differences 실제와 달랐던 조치. 규칙 번호, 대상, 종류의 차례다
 */
public record ShadowEvaluation(String packId, String changeEventId, String draftHash, Instant evaluatedAt, Outcome outcome,
        String failureCode, int actualCount, int shadowCount, List<Difference> differences) {

    public ShadowEvaluation {
        differences = List.copyOf(differences);
    }

    public enum Outcome {
        EVALUATED, FAILED
    }

    /** ADDED 는 섀도의 규칙으로만 생기는 조치, REMOVED 는 섀도의 규칙으로는 생기지 않는 조치다. */
    public enum Kind {
        ADDED, REMOVED
    }

    public record Difference(Kind kind, String ruleNo, String ruleLabel, String actionText, String targetEntityId,
            LocalDate dueDate, int priority, String assignee) {
    }
}
