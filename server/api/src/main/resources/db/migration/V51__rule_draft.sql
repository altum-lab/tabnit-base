-- 규칙의 작업 사본 (카드 B-38, D2 AD-566, D5 4절).
-- 화면에서 규칙을 고치는 동안의 것이다: 엔진은 보지 않는다. 승인된 것을 배포하면 Pack 의 새 버전으로 적재되고
-- (pack_load 에 남는다) 작업 사본은 지운다. Pack 마다 하나다.
create table rule_draft (
    -- Pack 의 정의는 다시 적재할 때 지웠다 넣으므로 참조로 묶지 않는다 (pack_load 와 같다).
    pack_id          text        not null primary key,
    -- 작업 사본을 만든 때의 Pack 의 버전. 배포할 때 지금 적재된 버전과 같아야 한다.
    base_version     text        not null,
    status           text        not null,
    created_by       text        not null,
    created_at       timestamptz not null,
    note             text,
    -- 검토를 청한 사람. 적재 이력의 올린 사람이 된다.
    submitted_by     text,
    submitted_at     timestamptz,
    decided_by       text,
    decided_at       timestamptz,
    decision_comment text,
    -- 규칙 파일의 글 (D8 2절의 형식). 제품이 쓴 것이다.
    rules_text       text        not null,
    constraint rule_draft_status_ck check (status in ('DRAFT', 'REVIEW', 'APPROVED', 'REJECTED'))
);

-- 작업 사본에서 바꾼 것의 기록. 바꾼 차례다.
create table rule_draft_change (
    pack_id    text        not null references rule_draft (pack_id) on delete cascade,
    position   integer     not null,
    changed_at timestamptz not null,
    changed_by text        not null,
    kind       text        not null,
    rule_no    text        not null,
    label      text        not null,
    primary key (pack_id, position),
    constraint rule_draft_change_kind_ck check (kind in ('ADDED', 'CHANGED', 'REMOVED', 'ENABLED', 'DISABLED'))
);
