-- 소스에 행의 차례를 정하는 열을 더한다 (카드 C-24, D2 AD-491, D5 "소스").
--
-- 데이터베이스의 소스에서 표를 읽을 때, 이 열들의 값으로 행을 글자 코드 순으로 놓는다 (같은 입력에 같은 결과).
-- 열의 이름을 쉼표로 이어 적는다 (이름에는 쉼표가 없다: connect 의 규칙). 없어도 등록은 된다: 읽어 오려면 있어야 한다.
-- REST API 의 소스에는 없다.

alter table connect_source add column order_columns text collate "C";

alter table connect_source add constraint connect_source_order_columns_ck
    check (order_columns is null or (kind = 'DATABASE' and order_columns <> ''));
