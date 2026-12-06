-- 결정표 (카드 B-40, D2 AD-568, D6 8절 "결정표", D5 4절).
-- 표는 규칙을 묶어 보이고 고치는 틀이다: 표의 행은 규칙 하나를 가리킨다. 평가는 규칙이 한다 (D8 은 그대로다).
create table pack_decision_table (
    pack_id     text    not null references pack_definition (pack_id),
    table_no    text    not null,
    label       text    not null,
    -- 조건이 같은 행을 둘 수 없는 표인가.
    unique_rows boolean not null,
    primary key (pack_id, table_no)
);

-- 표의 조건의 열. 행의 규칙의 조건은 이 열들 가운데 하나에 든다.
create table pack_decision_table_column (
    pack_id              text    not null,
    table_no             text    not null,
    position             integer not null,
    subject              text    not null,
    linked_relation_type text,
    attribute_name       text    not null,
    operator             text    not null,
    primary key (pack_id, table_no, position),
    foreign key (pack_id, table_no) references pack_decision_table (pack_id, table_no)
);

-- 표의 행. 행은 규칙 하나다.
create table pack_decision_table_row (
    pack_id  text    not null,
    table_no text    not null,
    position integer not null,
    rule_no  text    not null,
    primary key (pack_id, table_no, position),
    constraint pack_decision_table_row_rule_uq unique (pack_id, rule_no),
    foreign key (pack_id, table_no) references pack_decision_table (pack_id, table_no),
    foreign key (pack_id, rule_no) references pack_rule (pack_id, rule_no)
);

-- 적재 이력의 "바뀐 것"에 결정표가 더해진다.
alter table pack_load_change drop constraint pack_load_change_kind_ck;
alter table pack_load_change add constraint pack_load_change_kind_ck check (kind in ('PACK', 'ENTITY_TYPE', 'RELATION_TYPE',
    'ATTRIBUTE', 'LOCALIZED_LABEL', 'CONSTRAINTS', 'MAPPING', 'RULE', 'ASSIGNMENT', 'DECISION_TABLE'));

-- 규칙의 작업 사본이 결정표를 함께 담는다 (결정표의 파일의 글. 표가 없으면 빈 글자).
alter table rule_draft add column tables_text text not null default '';
-- 바꾼 것의 기록에 결정표를 넣고 지운 것이 더해진다 (그때 rule_no 는 표의 번호다).
alter table rule_draft_change drop constraint rule_draft_change_kind_ck;
alter table rule_draft_change add constraint rule_draft_change_kind_ck check (kind in ('ADDED', 'CHANGED', 'REMOVED', 'ENABLED',
    'DISABLED', 'TABLE_SAVED', 'TABLE_REMOVED'));
