-- 관계의 끝내기와 "파일에 맡기기" (카드 C-33, D3 6절 "직접 등록", D5 5절, D2 AD-537).
-- 등록이 끝낸 관계의 기록에, 무엇을 끝냈는지 (개체의 화면에서 찾는다)와 파일에 맡긴 것 (누가 언제)을 더한다.
-- 앞에 적힌 줄에는 출발, 도착, 유형이 없다 (V43 의 것): 그 줄은 개체의 화면의 목록에 나오지 않는다.
alter table relation_registration_end
    add column source_entity_id text,
    add column target_entity_id text,
    add column relation_type    text,
    add column released_by      text,
    add column released_at      timestamptz,
    add constraint relation_registration_end_released_ck check ((released_by is null) = (released_at is null)),
    add constraint relation_registration_end_released_by_ck check (released_by is null or released_by <> '');

create index relation_registration_end_source_ix on relation_registration_end (pack_id, source_entity_id);
