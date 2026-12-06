-- D-41: 지도를 묶는 단계 (D2 AD-565, D6 5절 "지도를 묶는 속성", D5 pack_attribute).
--
-- 속성에 "이 속성의 값으로 지도의 노드를 묶는다"와 그 단계를 적을 수 있다 (1 이 가장 바깥). 적지 않은 속성은 비어 있다.
-- 이미 적재된 Pack 의 속성은 모두 비어 있다: 그 Pack 의 지도는 앞과 같게 유형으로만 묶인다.

alter table pack_attribute
    add column map_group_level integer,
    add constraint pack_attribute_map_group_level_ck check (map_group_level is null or map_group_level between 1 and 3);
