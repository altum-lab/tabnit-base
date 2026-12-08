-- M-06: 문서 통합의 확정된 연결 (기능 6-5. D5 6-2절, D3 8-1절). 개정을 확정할 때 적는다. 지우지 않고 끝낸다.
create table document_link (
    document_id       text not null references document (id),
    entity_id         text not null,
    valid_from        date not null,
    valid_to          date,
    first_revision_no text not null,
    last_revision_no  text not null,
    primary key (document_id, entity_id, valid_from),
    -- 시작일은 포함, 종료일은 제외다. 종료일이 없으면 계속 유효하다.
    constraint document_link_period_ck check (valid_to is null or valid_to > valid_from)
);

-- 한 문서가 한 개체를 가리키는 열린 연결은 많아야 하나다.
create unique index document_link_open_uk on document_link (document_id, entity_id) where valid_to is null;
