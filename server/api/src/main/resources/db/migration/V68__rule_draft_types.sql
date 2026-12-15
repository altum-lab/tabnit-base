-- N-07: 작업 사본에서 개체 유형과 관계 유형을 더하고 지운 것이 바꾼 것의 기록에 더해진다 (D5 rule_draft_change).
alter table rule_draft_change drop constraint rule_draft_change_kind_ck;
alter table rule_draft_change add constraint rule_draft_change_kind_ck check (kind in ('ADDED', 'CHANGED', 'REMOVED', 'ENABLED',
    'DISABLED', 'TABLE_SAVED', 'TABLE_REMOVED', 'ATTRIBUTE_SAVED', 'LABEL_CHANGED', 'ATTRIBUTE_REMOVED', 'ENTITY_TYPE_ADDED',
    'ENTITY_TYPE_REMOVED', 'RELATION_TYPE_ADDED', 'RELATION_TYPE_REMOVED'));
