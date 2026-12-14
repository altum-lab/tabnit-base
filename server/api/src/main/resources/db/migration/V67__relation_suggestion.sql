-- N-06: 관계의 제안 (AI 기능의 7-5. D5 6-3절). 모듈 assist 의 테이블이다.
--
-- 모델이 찾은, 관계로 보이는 개체의 쌍이다. 사람이 확인한 것만 관계의 등록 (직접 등록의 판)으로 엔진에 넘어간다:
-- 이 테이블의 줄은 관계가 아니다. 줄을 지우지 않는다: 물리친 쌍을 다시 제안하지 않는다.
create table relation_suggestion (
    id                 bigint generated always as identity primary key,
    pack_id            text not null,
    relation_type      text not null,
    source_entity_id   text not null,
    target_entity_id   text not null,
    -- 제안을 청한 조회 시점: 이 날에 유효한 개체와 글에서 찾았다.
    as_of              date not null,
    -- 근거: 어느 개체의 어느 속성의 글의 어느 구절인가. 그 개체는 쌍의 한쪽이다.
    evidence_entity_id text not null,
    evidence_attribute text not null,
    evidence           text not null,
    -- 모델이 준 확신 (0 ~ 1). 사람이 보는 참고의 수다.
    confidence         numeric(4, 3) not null,
    model_name         text not null,
    status             text not null default 'PENDING',
    requested_by       text not null,
    requested_at       timestamptz not null,
    decided_by         text,
    decided_at         timestamptz,
    decision_note      text,
    -- 확인했을 때 그 관계를 등록한 판.
    edition_id         text,
    constraint relation_suggestion_status_ck check (status in ('PENDING', 'CONFIRMED', 'REJECTED')),
    constraint relation_suggestion_ends_ck check (source_entity_id <> target_entity_id),
    constraint relation_suggestion_evidence_entity_ck check (evidence_entity_id in (source_entity_id, target_entity_id)),
    constraint relation_suggestion_evidence_ck check (char_length(evidence) between 1 and 500),
    constraint relation_suggestion_confidence_ck check (confidence between 0 and 1),
    constraint relation_suggestion_requested_by_ck check (btrim(requested_by) <> '' and char_length(requested_by) <= 200),
    constraint relation_suggestion_decided_by_ck check (decided_by is null or (btrim(decided_by) <> '' and char_length(decided_by) <= 200)),
    constraint relation_suggestion_model_name_ck check (btrim(model_name) <> ''),
    constraint relation_suggestion_evidence_attribute_ck check (btrim(evidence_attribute) <> ''),
    constraint relation_suggestion_note_ck check (decision_note is null or char_length(decision_note) <= 1000),
    -- 정하지 않은 것에는 정한 사람과 때가 없고, 정한 것에는 있다. 판은 확인한 것에만 있다.
    constraint relation_suggestion_decided_ck check (
        (status = 'PENDING' and decided_by is null and decided_at is null and decision_note is null and edition_id is null)
        or (status = 'CONFIRMED' and decided_by is not null and decided_at is not null and edition_id is not null)
        or (status = 'REJECTED' and decided_by is not null and decided_at is not null and edition_id is null)),
    -- 한 쌍은 그 관계 유형에 한 번만 제안된다 (확인했든 물리쳤든).
    constraint relation_suggestion_pair_uk unique (pack_id, relation_type, source_entity_id, target_entity_id)
);

create index relation_suggestion_pack_ix on relation_suggestion (pack_id, status, id);
