-- Pack 의 버전과 형식의 버전, 적재 이력 (D5 4절, D6 4절·9절, D2 AD-458).

-- Pack 자신의 버전과 Pack 이 따른 형식의 버전. Pack 에 반드시 적혀 있다.
-- 이 파일보다 먼저 적재된 Pack 에는 버전이 없었다: 버전 "1", 형식 1 로 둔다.
alter table pack_definition
    add column pack_version   text collate "C" not null default '1',
    add column format_version integer          not null default 1;
alter table pack_definition
    alter column pack_version drop default,
    alter column format_version drop default;
alter table pack_definition
    add constraint pack_definition_version_ck check (pack_version <> '' and format_version >= 1);

-- 적재 하나. 저장된 정의가 바뀐 적재만 남는다 (처음 적재한 것, 고친 것으로 바꾼 것). 고치지 않고 지우지 않는다.
-- pack_definition 을 가리키는 참조는 두지 않는다: 고친 Pack 을 적재할 때 정의를 지우고 다시 넣는다.
create table pack_load (
    pack_id          text collate "C" not null,
    -- 그 Pack 의 적재의 차례. 1 부터.
    seq              integer          not null,
    outcome          text collate "C" not null,
    pack_version     text collate "C" not null,
    -- 그 전에 적재되어 있던 버전. 처음 적재한 것이면 없다.
    previous_version text collate "C",
    format_version   integer          not null,
    -- 적재한 때는 밖에서 받아 넘긴다. 기본값을 두지 않는다.
    loaded_at        timestamptz      not null,
    -- 누가 적재했는가. 모르면 (명령으로 한 적재) 없다.
    loaded_by        text collate "C",
    -- 바뀐 것의 줄 수.
    change_count     integer          not null,
    constraint pack_load_pk primary key (pack_id, seq),
    constraint pack_load_seq_ck check (seq >= 1),
    constraint pack_load_outcome_ck check (outcome in ('LOADED', 'UPDATED')),
    constraint pack_load_previous_ck check ((outcome = 'LOADED') = (previous_version is null)),
    constraint pack_load_not_blank_ck check (pack_id <> '' and pack_version <> '' and (loaded_by is null or loaded_by <> '')),
    constraint pack_load_count_ck check (change_count >= 0 and format_version >= 1)
);

-- 그 적재에서 바뀐 것. 항목을 더했거나, 뺐거나, 항목의 값 하나가 바뀌었다.
create table pack_load_change (
    pack_id      text collate "C" not null,
    seq          integer          not null,
    -- 그 적재 안에서의 차례. 1 부터.
    position     integer          not null,
    kind         text collate "C" not null,
    name         text collate "C" not null,
    change       text collate "C" not null,
    -- 바뀐 값의 이름. 더하거나 뺀 항목이면 없다.
    field        text collate "C",
    before_value text,
    after_value  text,
    constraint pack_load_change_pk primary key (pack_id, seq, position),
    constraint pack_load_change_load_fk foreign key (pack_id, seq) references pack_load (pack_id, seq),
    constraint pack_load_change_position_ck check (position >= 1),
    constraint pack_load_change_kind_ck check (kind in ('PACK', 'ENTITY_TYPE', 'RELATION_TYPE', 'ATTRIBUTE',
        'LOCALIZED_LABEL', 'CONSTRAINTS', 'MAPPING', 'RULE', 'ASSIGNMENT')),
    constraint pack_load_change_change_ck check (change in ('ADDED', 'REMOVED', 'CHANGED')),
    constraint pack_load_change_field_ck check ((change = 'CHANGED') = (field is not null))
);
