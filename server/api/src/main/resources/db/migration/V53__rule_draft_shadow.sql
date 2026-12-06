-- 섀도 배포 (카드 B-41, D2 AD-569, D8 10절 "섀도 평가", D5 4절과 6절).
-- 승인된 작업 사본을 섀도로 걸면, 변동을 처리할 때 그 규칙도 함께 평가해 "만들었을 조치"만 기록한다.
alter table rule_draft drop constraint rule_draft_status_ck;
alter table rule_draft add constraint rule_draft_status_ck check (status in ('DRAFT', 'REVIEW', 'APPROVED', 'SHADOW', 'REJECTED'));
-- 누가 언제 걸고 거뒀는지는 감사 기록에 남는다: 열로 두지 않는다.

-- 변동 하나를 섀도의 규칙으로 평가한 것. 변동마다 하나다 (다시 처리해도 다시 적지 않는다).
create table shadow_evaluation (
    pack_id         text        not null,
    change_event_id text        not null,
    -- 평가한 작업 사본의 지문. 그 작업 사본이 끝나면 (배포, 버림, 거둠) 이 기록은 지운다.
    draft_hash      text        not null,
    evaluated_at    timestamptz not null,
    outcome         text        not null,
    -- 평가하지 못했을 때의 이유의 코드.
    failure_code    text,
    -- 적재된 규칙이 실제로 만든 조치의 수, 섀도의 규칙이 만들었을 조치의 수.
    actual_count    integer     not null,
    shadow_count    integer     not null,
    primary key (pack_id, change_event_id),
    constraint shadow_evaluation_outcome_ck check (outcome in ('EVALUATED', 'FAILED'))
);

-- 그 평가에서 실제와 달랐던 조치. ADDED 는 섀도의 규칙으로만 생기는 것, REMOVED 는 섀도의 규칙으로는 생기지 않는 것.
create table shadow_action_difference (
    pack_id          text    not null,
    change_event_id  text    not null,
    position         integer not null,
    difference       text    not null,
    rule_no          text    not null,
    rule_label       text    not null,
    action_text      text    not null,
    target_entity_id text    not null,
    due_date         date,
    priority         integer not null,
    assignee         text,
    primary key (pack_id, change_event_id, position),
    foreign key (pack_id, change_event_id) references shadow_evaluation (pack_id, change_event_id) on delete cascade,
    constraint shadow_action_difference_ck check (difference in ('ADDED', 'REMOVED'))
);
