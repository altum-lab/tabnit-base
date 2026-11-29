-- B-23: 조치의 상태를 여섯으로 넓히고 전이의 표를 바꾼다 (D2 AD-447, D5 6절. AD-47 을 고친다).
--
-- 상태: 대기 PENDING, 확정 CONFIRMED, 완료 DONE, 보류 ON_HOLD, 반려 REJECTED, 철회 WITHDRAWN.
-- 전이: 대기 → 확정·보류·반려·철회, 확정 → 완료·보류, 보류 → 확정·반려·철회. 완료, 반려, 철회는 끝이다.
-- 보류, 반려, 철회에는 사유가 있어야 한다.
-- 지금 있는 조치와 이력은 그대로다: 옛 상태 셋과 옛 전이 셋은 새 표에 모두 들어 있다.

alter table action
    drop constraint action_status_ck,
    add constraint action_status_ck check (status in ('PENDING', 'CONFIRMED', 'DONE', 'ON_HOLD', 'REJECTED', 'WITHDRAWN'));

alter table action_history
    drop constraint action_history_transition_ck,
    drop constraint action_history_note_ck,
    add constraint action_history_transition_ck check (
        (from_status = 'PENDING' and to_status in ('CONFIRMED', 'ON_HOLD', 'REJECTED', 'WITHDRAWN'))
        or (from_status = 'CONFIRMED' and to_status in ('DONE', 'ON_HOLD'))
        or (from_status = 'ON_HOLD' and to_status in ('CONFIRMED', 'REJECTED', 'WITHDRAWN'))),
    add constraint action_history_note_ck check (
        (note is null or (note !~ '^[[:space:]]*$' and char_length(note) <= 1000))
        and (to_status not in ('ON_HOLD', 'REJECTED', 'WITHDRAWN') or note is not null));

-- 확정한 조치를 보류로 돌렸다가 다시 확정할 수 있으므로 "조치마다 확정은 한 번"은 더 맞지 않는다.
drop index action_history_confirmed_uq;

-- 그 자리에 제약으로 걸 수 있는 것을 둔다 (D2 AD-249: 트리거는 쓰지 않는다): 조치마다 끝나는 줄(완료, 반려, 철회로 가는
-- 줄)은 하나뿐이다. 이력의 줄이 앞 줄에 이어지는 것은 지금처럼 rules 의 코드가 지킨다.
create unique index action_history_final_uq on action_history (action_id_hash)
    where to_status in ('DONE', 'REJECTED', 'WITHDRAWN');
