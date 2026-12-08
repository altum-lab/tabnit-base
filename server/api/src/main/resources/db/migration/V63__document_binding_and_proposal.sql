-- M-05: 문서 통합의 Pack 의 선언과 연결의 제안 (기능 6-4. D5 6-2절, D6 9-1절, D2 AD-602).
create table document_binding (
    pack_id      text        not null primary key,
    pack_version text        not null,
    declaration  text        not null,
    read_at      timestamptz not null
);

create table document_link_proposal (
    document_id       text    not null,
    revision_no       text    not null,
    proposal_no       integer not null,
    entity_id         text,
    candidates        text,
    fragment_seq      integer,
    char_start        integer,
    char_end          integer,
    matched_text      text,
    method            text    not null,
    matched_attribute text,
    confidence        numeric(4, 3) not null,
    model_name        text,
    status            text    not null,
    decided_at        timestamptz,
    decided_by        text,
    comment           text,
    primary key (document_id, revision_no, proposal_no),
    foreign key (document_id, revision_no) references document_revision (document_id, revision_no),
    constraint document_link_proposal_no_ck check (proposal_no >= 1),
    constraint document_link_proposal_method_ck check (method in ('IDENTIFIER', 'NAME', 'MODEL', 'MANUAL')),
    constraint document_link_proposal_status_ck check (status in ('PROPOSED', 'CONFIRMED', 'REJECTED')),
    constraint document_link_proposal_confidence_ck check (confidence >= 0 and confidence <= 1),
    -- 확정한 제안에는 개체가 정해져 있다. 정하지 못한 제안에는 후보가 있다.
    constraint document_link_proposal_entity_ck check (status <> 'CONFIRMED' or entity_id is not null),
    constraint document_link_proposal_candidates_ck check (entity_id is not null or candidates is not null),
    -- 모델의 제안에만 모델의 이름이 있다.
    constraint document_link_proposal_model_ck check ((method = 'MODEL') = (model_name is not null))
);

-- 한 개정에서 같은 개체를 두 번 확정하지 않는다.
create unique index document_link_proposal_confirmed_uk on document_link_proposal (document_id, revision_no, entity_id)
    where status = 'CONFIRMED';
