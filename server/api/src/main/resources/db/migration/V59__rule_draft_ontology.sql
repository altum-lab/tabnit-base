-- B-47: 규칙의 작업 사본이 정의의 변경도 담는다 (D2 AD-582, D5 rule_draft).
--
-- 화면에서 속성을 더하거나, 이름표를 고치거나, 가릴 속성의 표시를 켜고 끄면 온톨로지 파일을 정의에서 다시 쓴 글을 담는다.
-- 정의를 고치지 않은 작업 사본은 비어 있다 (보관한 온톨로지 파일 그대로 배포된다).
alter table rule_draft add column ontology_text text;

-- 바꾼 것의 기록에 속성을 넣은 것과 이름표를 고친 것이 더해진다 (그때 rule_no 는 그 속성이나 유형의 이름이다).
alter table rule_draft_change drop constraint rule_draft_change_kind_ck;
alter table rule_draft_change add constraint rule_draft_change_kind_ck check (kind in ('ADDED', 'CHANGED', 'REMOVED', 'ENABLED',
    'DISABLED', 'TABLE_SAVED', 'TABLE_REMOVED', 'ATTRIBUTE_SAVED', 'LABEL_CHANGED'));
