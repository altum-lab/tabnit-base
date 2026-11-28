-- 규칙이 조치의 기한을 대상의 날짜 속성에서 센다 (D8 2절, 4절, D5, D2 AD-437. 카드 B-20).
--
-- 둘 다 비어 있으면 지금까지와 같이 판의 적용일에서 센다. 둘은 함께 있거나 함께 없다.
-- 세는 곳을 적은 규칙만 일수에 음수를 받는다 (-45 는 그 날짜의 45일 전이다).
alter table pack_rule
    -- 어느 대상의 속성에서 세는가: 변동 대상인가 영향 대상인가.
    add column due_from_subject   text collate "C",
    -- 그 대상의 날짜 속성.
    add column due_from_attribute text collate "C";

alter table pack_rule
    drop constraint pack_rule_due_ck,
    add constraint pack_rule_due_ck check (due_in_days >= 0 or due_from_attribute is not null),
    add constraint pack_rule_due_from_ck check ((due_from_subject is null) = (due_from_attribute is null)),
    add constraint pack_rule_due_from_subject_ck
        check (due_from_subject is null or due_from_subject in ('CHANGE_TARGET', 'IMPACT_TARGET')),
    add constraint pack_rule_due_from_attribute_fk
        foreign key (pack_id, due_from_attribute) references pack_attribute (pack_id, name);

-- 날짜 속성에서 거꾸로 센 기한은 판의 적용일보다 앞일 수 있다 (이미 지난 기한). 그 날짜 그대로 조치를 만든다 (D2 AD-437).
alter table action
    drop constraint action_due_ck;
