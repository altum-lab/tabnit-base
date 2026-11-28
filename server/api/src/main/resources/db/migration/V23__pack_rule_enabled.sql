-- 규칙을 켜고 끈다 (D8 2절, D5, D2 AD-443. 카드 B-22).
--
-- 꺼 둔 규칙은 조치를 만들지 않는다. 규칙의 파일에 적지 않으면 켜짐이다: 지금까지 적재된 규칙은 모두 켜져 있다.
alter table pack_rule
    add column enabled boolean not null default true;
