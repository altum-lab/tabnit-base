package com.altumlab.tabnit.pack;

/** 규칙의 작업 사본에 할 수 없는 일을 청했을 때 (카드 B-38). 저장된 것은 그대로다. */
public class RuleDraftRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public enum Reason {
        /** 그 Pack 이 적재되어 있지 않다. */
        NO_PACK,
        /** 가장 최근 적재의 정의 파일을 보관한 것이 없다: 규칙만 바꿔 다시 적재할 수 없다. */
        NO_ARCHIVE,
        /** 그 Pack 의 작업 사본이 이미 있다. */
        EXISTS,
        /** 작업 사본이 없다. */
        NOT_FOUND,
        /** 검토를 기다리거나 승인된 작업 사본은 고치지 못한다. */
        NOT_EDITABLE,
        /** 그런 번호의 규칙이 작업 사본에 없다. */
        RULE_NOT_FOUND,
        /** 정의를 그렇게 고칠 수 없다: 없는 이름이거나, 있는 속성의 형식이나 유형을 바꾸려 했다 (D2 AD-582). */
        DEFINITION_NOT_EDITABLE,
        /** 그 규칙을 결정표의 행으로 넣으면 표의 열로 적을 수 없는 조건을 잃는다. */
        ROW_LOSES_CONDITIONS,
        /** 그 규칙은 결정표의 행이다: 표에서 고치거나 뺀다. */
        RULE_IN_TABLE,
        /** 바꾼 것이 없다. */
        NOTHING_CHANGED,
        /** 검토를 기다리는 작업 사본이 아니다. */
        NOT_IN_REVIEW,
        /** 쓴 사람 (만든 사람, 고친 사람, 검토를 청한 사람)은 스스로 승인하지 못한다. */
        SAME_PERSON,
        /** 섀도로 걸린 작업 사본이 아니다. */
        NOT_SHADOW,
        /** 승인된 작업 사본이 아니다. */
        NOT_APPROVED,
        /** 작업 사본을 만든 뒤에 Pack 이 다시 적재됐거나, 보는 사이에 작업 사본이 바뀌었다. */
        PACK_CHANGED
    }

    private final Reason reason;

    public RuleDraftRejectedException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
