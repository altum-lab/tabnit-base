-- 변동 이벤트의 철회와 그 되돌리기 (D5, D8 5절, D2 AD-460).

-- ── link: 변동 이벤트 ──────────────────────────────────────────────────
-- 철회된 변동 이벤트는 철회하기 전의 상태를 기억한다: 되돌리면 그 상태로 돌아간다. 실패였던 것은 실패의 단계와 이유를
-- 그대로 지닌다.
alter table change_event
    add column withdrawn_from text collate "C";
alter table change_event
    drop constraint change_event_status_ck,
    drop constraint change_event_failure_ck,
    add constraint change_event_status_ck check (status in ('PENDING', 'PROCESSED', 'FAILED', 'WITHDRAWN')),
    add constraint change_event_withdrawn_ck check (
        (status = 'WITHDRAWN') = (withdrawn_from is not null)
        and (withdrawn_from is null or withdrawn_from in ('PENDING', 'PROCESSED', 'FAILED'))),
    -- 실패했을 때 (또는 실패였다가 철회됐을 때)만 어느 단계인지와 이유가 있다.
    add constraint change_event_failure_ck check (
        ((status = 'FAILED' or coalesce(withdrawn_from, '') = 'FAILED')
            and failed_stage is not null and failure_code is not null and failure_code <> '')
        or (status <> 'FAILED' and coalesce(withdrawn_from, '') <> 'FAILED'
            and failed_stage is null and failure_code is null));

-- 변동 이벤트를 철회하고 되돌린 차례. 고치지 않고 지우지 않는다.
create table change_event_withdrawal (
    change_event_id text collate "C" not null,
    -- 그 변동 이벤트 안에서의 차례. 1 부터.
    seq             integer          not null,
    kind            text collate "C" not null,
    -- 누가 했는가. 사용자의 아이디를 값으로 담는다 (D2 AD-246).
    decided_by      text collate "C" not null,
    -- 언제 했는가. 밖에서 받아 넘긴 시각.
    decided_at      timestamptz      not null,
    -- 사유. 반드시 있다.
    note            text             not null,
    constraint change_event_withdrawal_pk primary key (change_event_id, seq),
    constraint change_event_withdrawal_event_fk foreign key (change_event_id) references change_event (id),
    constraint change_event_withdrawal_seq_ck check (seq >= 1),
    constraint change_event_withdrawal_kind_ck check (kind in ('WITHDRAWN', 'RESTORED')),
    constraint change_event_withdrawal_not_blank_ck check (decided_by <> '' and note !~ '^[[:space:]]*$'
        and char_length(note) <= 1000)
);

-- ── rules: 조치의 이력 ─────────────────────────────────────────────────
-- 사람이 조치에 한 일이 아니라 변동 이벤트에 한 일 때문에 바뀐 줄의 까닭. 사람이 직접 한 줄은 비어 있다.
alter table action_history
    add column cause text collate "C";
alter table action_history
    drop constraint action_history_transition_ck,
    add constraint action_history_cause_ck check (
        cause is null
        or (cause = 'CHANGE_WITHDRAWN' and to_status = 'WITHDRAWN')
        or (cause = 'CHANGE_RESTORED' and from_status = 'WITHDRAWN')),
    -- 철회에서 되살아나는 길은 변동의 철회를 되돌릴 때뿐이다. 사람이 조치에 하는 바뀜의 표는 그대로다.
    add constraint action_history_transition_ck check (
        (from_status = 'PENDING' and to_status in ('CONFIRMED', 'ON_HOLD', 'REJECTED', 'WITHDRAWN'))
        or (from_status = 'CONFIRMED' and to_status in ('DONE', 'ON_HOLD'))
        or (from_status = 'ON_HOLD' and to_status in ('CONFIRMED', 'REJECTED', 'WITHDRAWN'))
        -- 까닭이 없는 줄에서 이 식이 "모름"이 되어 지나가지 않게 견준다.
        or (from_status = 'WITHDRAWN' and to_status in ('PENDING', 'ON_HOLD') and coalesce(cause, '') = 'CHANGE_RESTORED'));

-- 조치마다 끝나는 줄은 하나뿐이다. 변동의 철회로 거둔 줄은 끝이 아니다: 되돌리면 되살아난다.
drop index action_history_final_uq;
create unique index action_history_final_uq on action_history (action_id_hash)
    where to_status in ('DONE', 'REJECTED') or (to_status = 'WITHDRAWN' and cause is null);

-- ── rules: 알림 ───────────────────────────────────────────────────────
alter table action_notification
    drop constraint action_notification_kind_ck,
    add constraint action_notification_kind_ck check (
        kind in ('ASSIGNED', 'UNASSIGNED', 'CONFIRMED', 'DONE', 'ON_HOLD', 'REJECTED', 'WITHDRAWN', 'RESTORED'));
