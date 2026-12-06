-- 되풀이된 변동에만 걸리는 규칙 (카드 B-42, D2 AD-570, D8 3절 "되풀이된 변동").
-- 둘은 함께 있거나 함께 없다: 그 변동 대상에, 적용일에서 repeat_within_days 일 전부터 적용일까지, 변동이 repeat_at_least 번 이상.
alter table pack_rule add column repeat_within_days integer;
alter table pack_rule add column repeat_at_least integer;
-- 한쪽만 비어 있는 줄도 막는다 (null 과의 비교는 참이 아니어도 check 를 지나간다: 비었는지를 먼저 맞춘다).
alter table pack_rule add constraint pack_rule_repeat_ck check (
    (repeat_within_days is null) = (repeat_at_least is null)
    and (repeat_within_days is null or (repeat_within_days between 0 and 3650 and repeat_at_least between 2 and 1000)));
