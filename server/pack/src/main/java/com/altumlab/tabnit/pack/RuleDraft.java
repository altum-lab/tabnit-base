package com.altumlab.tabnit.pack;

import java.time.Instant;
import java.util.List;

/**
 * 규칙의 작업 사본 (카드 B-38, D2 AD-566). 화면에서 규칙을 고치는 동안의 것이다: 엔진은 보지 않는다.
 *
 * @param baseVersion 작업 사본을 만든 때의 Pack 의 버전
 * @param createdBy 쓴 사람
 * @param note 검토를 청하며 적은 글. 없으면 null
 * @param decidedBy 승인하거나 반려한 사람. 판정 전이면 null
 * @param decisionComment 판정하며 적은 글. 없으면 null
 * @param rules 작업 사본의 규칙. 규칙 번호 순이다
 * @param changes 바꾼 것의 기록. 바꾼 차례다
 */
public record RuleDraft(String packId, String baseVersion, Status status, String createdBy, Instant createdAt, String note,
        Instant submittedAt, String decidedBy, Instant decidedAt, String decisionComment, List<RuleDefinition> rules,
        List<Change> changes) {

    public RuleDraft {
        rules = List.copyOf(rules);
        changes = List.copyOf(changes);
    }

    /** 초안, 검토를 기다림, 승인됨 (배포할 수 있다), 반려됨 (다시 고친다). */
    public enum Status {
        DRAFT, REVIEW, APPROVED, REJECTED
    }

    public enum ChangeKind {
        ADDED, CHANGED, REMOVED, ENABLED, DISABLED
    }

    /** 바꾼 것 하나. 켜고 끈 것만 바뀌었으면 ENABLED, DISABLED 다. */
    public record Change(int position, Instant changedAt, String changedBy, ChangeKind kind, String ruleNo, String label) {
    }
}
