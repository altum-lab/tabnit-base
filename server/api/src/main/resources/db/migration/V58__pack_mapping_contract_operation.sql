-- I-12: 매핑이 적는 "이 입력 자료가 오는 주소" (D2 AD-580, D6 7절 "입력 자료가 오는 주소", D5 pack_mapping).
--
-- 매핑에 그 입력 자료가 오는 API 주소의 이름 (그 API 의 규격의 operationId)을 적을 수 있다. API 규격의 두 판을 견줄 때
-- (D7 9절 "데이터 계약") 그 주소에서 빠진 필드를 이 매핑이 열로 읽는지를 본다. 적지 않은 매핑은 비어 있다.
-- 읽는 법과 적재되는 것에는 닿지 않는다.

alter table pack_mapping
    add column contract_operation text collate "C";
