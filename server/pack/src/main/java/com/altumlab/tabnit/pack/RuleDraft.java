package com.altumlab.tabnit.pack;

import java.time.Instant;
import java.util.List;

/**
 * 규칙의 작업 사본 (카드 B-38, D2 AD-566). 화면에서 규칙을 고치는 동안의 것이다: 엔진은 보지 않는다.
 *
 * @param baseVersion 작업 사본을 만든 때의 Pack 의 버전
 * @param createdBy 쓴 사람
 * @param note 검토를 청하며 적은 글. 없으면 null
 * @param submittedBy 검토를 청한 사람. 청하기 전이면 null. 배포하면 적재 이력의 올린 사람이 된다
 * @param contentHash 작업 사본의 규칙의 지문 (규칙 파일의 글의 SHA-256). 판정하는 사람이 본 것과 판정되는 것이 같은지 견준다
 * @param decidedBy 승인하거나 반려한 사람. 판정 전이면 null
 * @param decisionComment 판정하며 적은 글. 없으면 null
 * @param rules 작업 사본의 규칙. 규칙 번호 순이다
 * @param changes 바꾼 것의 기록. 바꾼 차례다
 * @param decisionTables 작업 사본의 결정표. 표의 번호 순이다 (D2 AD-568)
 */
public record RuleDraft(String packId, String baseVersion, Status status, String createdBy, Instant createdAt, String note,
        String submittedBy, Instant submittedAt, String contentHash, String decidedBy, Instant decidedAt, String decisionComment, List<RuleDefinition> rules,
        List<Change> changes, List<DecisionTableDefinition> decisionTables) {

    public RuleDraft {
        rules = List.copyOf(rules);
        changes = List.copyOf(changes);
        decisionTables = List.copyOf(decisionTables);
    }

    /**
     * 초안, 검토를 기다림, 승인됨 (배포하거나 섀도로 걸 수 있다), 섀도 (적재된 규칙이 그대로 걸리는 동안 이 규칙도 함께
     * 평가해 기록만 한다: D2 AD-569), 반려됨 (다시 고친다).
     */
    public enum Status {
        DRAFT, REVIEW, APPROVED, SHADOW, REJECTED
    }

    public enum ChangeKind {
        ADDED, CHANGED, REMOVED, ENABLED, DISABLED,
        /** 결정표를 넣었다 (더하거나 바꿨다). 그때 ruleNo 는 표의 번호다. */
        TABLE_SAVED,
        /** 결정표를 그 행의 규칙과 함께 지웠다. */
        TABLE_REMOVED
    }

    /** 바꾼 것 하나. 켜고 끈 것만 바뀌었으면 ENABLED, DISABLED 다. */
    public record Change(int position, Instant changedAt, String changedBy, ChangeKind kind, String ruleNo, String label) {
    }
}
