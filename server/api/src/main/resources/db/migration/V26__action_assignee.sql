-- B-25: 조치의 담당자 (D2 AD-450, D5 4절과 6절, D6 "assignments.ttl", D8 2절과 5절).
--
-- 규칙이 담당자를 정하는 역할과, 배정 표의 범위 값과 견줄 대상의 속성을 적는다. Pack 의 배정 표는
-- (역할, 범위 값) → 담당자다. 조치가 만들어질 때 그 표로 담당자가 정해진다. 맞는 줄이 없으면 미배정(null)이다.
-- 지금 있는 규칙과 조치는 그대로다: 역할을 적지 않은 규칙이고, 담당자가 없는 조치다.

alter table pack_rule
    -- 담당자를 정하는 역할. 적지 않았으면 그 규칙의 조치는 미배정이다.
    add column assignee_role text collate "C",
    -- 배정 표의 범위 값과 견줄, 조치의 대상의 속성의 이름. 역할 없이 있을 수 없다.
    add column assignee_scope_attribute text collate "C",
    add constraint pack_rule_assignee_role_ck check (
        assignee_role is null or (assignee_role !~ '^[[:space:]]*$' and char_length(assignee_role) <= 100)),
    add constraint pack_rule_assignee_scope_ck check (assignee_scope_attribute is null or assignee_role is not null);

-- 담당자 배정 표의 한 줄.
create table pack_assignment (
    pack_id     text collate "C" not null,
    role        text collate "C" not null,
    -- 범위 값. 없으면 그 역할의 "그 밖"의 줄이다.
    scope_value text collate "C",
    -- 담당자. 사용자의 아이디를 값으로 담는다. 사용자의 테이블(common)을 가리키지 않는다.
    assignee    text collate "C" not null,
    constraint pack_assignment_pack_fk foreign key (pack_id) references pack_definition (pack_id),
    constraint pack_assignment_role_ck check (role !~ '^[[:space:]]*$' and char_length(role) <= 100),
    constraint pack_assignment_scope_ck check (
        scope_value is null or (scope_value !~ '^[[:space:]]*$' and char_length(scope_value) <= 1000)),
    constraint pack_assignment_assignee_ck check (assignee !~ '^[[:space:]]*$' and char_length(assignee) <= 200)
);

-- (역할, 범위 값)은 Pack 안에서 겹치지 않는다. "그 밖"의 줄도 역할마다 하나다.
create unique index pack_assignment_uq on pack_assignment (pack_id, role, scope_value) nulls not distinct;

alter table action
    -- 담당자. 사용자의 아이디. 미배정이면 비어 있다. 만들 때 배정 표로 정해진다.
    add column assignee text collate "C",
    add constraint action_assignee_ck check (assignee is null or (assignee !~ '^[[:space:]]*$' and char_length(assignee) <= 200));

-- 담당자로 거르는 목록("내 조치")을 위한 색인은 더하지 않았다: 색인은 재어 본 값이 있을 때 넣는다.
