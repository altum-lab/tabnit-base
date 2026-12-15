-- N-06 (남은 조각): 붙여 넣은 글에서 찾은 관계의 제안 (AI 기능의 7-5, 설계 문서 4절의 셋째 바탕. D5 6-3절).
--
-- 붙여 넣은 글에는 글의 주인인 개체가 없다: 그 제안에는 근거의 개체와 속성이 없고 근거의 구절만 남는다.
-- 붙여 넣은 글은 저장하지 않는다. 개체의 글에서 찾은 제안은 앞과 같이 근거의 개체와 속성이 있다.
alter table relation_suggestion alter column evidence_entity_id drop not null;
alter table relation_suggestion alter column evidence_attribute drop not null;

-- 근거의 개체와 속성은 둘 다 있거나 (개체의 글) 둘 다 없다 (붙여 넣은 글).
alter table relation_suggestion add constraint relation_suggestion_evidence_basis_ck
    check ((evidence_entity_id is null) = (evidence_attribute is null));
