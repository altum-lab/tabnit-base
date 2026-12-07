-- 주 개체로 변동 이벤트를 찾는 색인 (카드 A-25, D2 AD-573, D5 5절 "주 개체의 지난 변동의 조회").
-- 되풀이된 변동에만 걸리는 규칙 (D2 AD-570)이 있는 Pack 에서는 변동마다 그 주 개체의 지난 변동을 읽는다. 색인이 없으면
-- 변동 이벤트 전체를 훑어, 판 하나를 처리하는 시간이 쌓인 변동의 수에 따라 늘었다 (잰 값은 D5 에 있다).
create index change_event_primary_entity_ix on change_event (primary_entity_id, edition_id);
