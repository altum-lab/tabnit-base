-- B-26: 조치의 배정 이력 (D2 AD-451, D5 6절 action_assignment).
--
-- 담당자가 정해지거나 바뀔 때마다 한 줄이 는다. 조치를 만들 때 표가 정한 것(AUTO)이 첫 줄이고, 사람이 손으로 바꾼 것
-- (MANUAL)이 그 뒤에 붙는다. 미배정으로 만들어진 조치에는 누가 맡길 때까지 줄이 없다. 고치거나 지우지 않는다.

create table action_assignment (
    -- 조치의 식별자의 해시. action 을 가리킨다.
    action_id_hash text collate "C" not null,
    -- 그 조치 안에서의 차례. 1 부터.
    seq            integer not null,
    -- 바뀌기 전의 담당자. 미배정이었으면 비어 있다.
    from_assignee  text collate "C",
    -- 바뀐 뒤의 담당자. 사용자의 아이디를 값으로 담는다.
    to_assignee    text collate "C" not null,
    -- AUTO 조치를 만들 때 Pack 의 배정 표가 정했다, MANUAL 사람이 손으로 바꿨다.
    kind           text collate "C" not null,
    -- 누가 바꿨는가. 표가 정한 것이면 비어 있다.
    assigned_by    text collate "C",
    -- 언제. 표가 정한 것이면 조치를 만든 때다. 밖에서 받아 넘긴 시각.
    assigned_at    timestamptz not null,
    -- 사유. 사람이 바꾼 것에는 반드시 있다.
    note           text,
    constraint action_assignment_pk primary key (action_id_hash, seq),
    constraint action_assignment_action_fk foreign key (action_id_hash) references action (id_hash),
    constraint action_assignment_seq_ck check (seq >= 1),
    constraint action_assignment_kind_ck check (kind in ('AUTO', 'MANUAL')),
    constraint action_assignment_to_ck check (to_assignee !~ '^[[:space:]]*$' and char_length(to_assignee) <= 200),
    constraint action_assignment_from_ck check (from_assignee is null or from_assignee <> to_assignee),
    -- 표가 정한 것은 첫 줄이고 누가와 사유가 없다. 사람이 바꾼 것에는 누가와 사유가 있다.
    constraint action_assignment_auto_ck check (
        kind <> 'AUTO' or (seq = 1 and from_assignee is null and assigned_by is null and note is null)),
    constraint action_assignment_manual_ck check (
        kind <> 'MANUAL' or (assigned_by is not null and assigned_by !~ '^[[:space:]]*$' and char_length(assigned_by) <= 200
            and note is not null and note !~ '^[[:space:]]*$' and char_length(note) <= 1000))
);

-- V27 전에 만들어진 조치 가운데 담당자가 있는 것은 표가 정한 것이다 (손으로 바꾸는 길이 없었다). 첫 줄을 채운다.
insert into action_assignment (action_id_hash, seq, from_assignee, to_assignee, kind, assigned_by, assigned_at, note)
select a.id_hash, 1, null, a.assignee, 'AUTO', null, a.created_at, null
  from action a
 where a.assignee is not null;
