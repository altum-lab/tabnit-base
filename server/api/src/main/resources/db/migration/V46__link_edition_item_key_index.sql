-- 하나씩 등록하는 입력 자료의 판은 제 항목만 적는다 (카드 C-35, D2 AD-553). 항목의 앞의 상태는 그 입력 자료에서 같은 키의
-- 가장 뒤의 항목에서 찾는다 (link 의 EditionRecords.latestItems). 그 조회가 판의 수만큼 읽지 않도록 항목의 키로 찾는
-- 색인을 둔다. 항목의 키는 200자까지다 (D2 AD-187).
create index edition_item_item_key_idx on edition_item (item_key, edition_id);
