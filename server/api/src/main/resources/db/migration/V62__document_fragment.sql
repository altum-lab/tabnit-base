-- M-04: 문서 통합의 조각 (기능 6-3. D5 6-2절, D2 AD-601). 원문에서 뽑은 글자를 문단마다 둔다.
alter table document_revision add column extraction text not null default 'UNSUPPORTED';
alter table document_revision add column extraction_reason text;
alter table document_revision add constraint document_revision_extraction_ck
    check (extraction in ('DONE', 'EMPTY', 'UNSUPPORTED', 'FAILED'));

create table document_fragment (
    document_id text    not null,
    revision_no text    not null,
    seq         integer not null,
    kind        text    not null,
    page_no     integer,
    locator     text    not null,
    text        text    not null,
    primary key (document_id, revision_no, seq),
    foreign key (document_id, revision_no) references document_revision (document_id, revision_no),
    constraint document_fragment_seq_ck check (seq >= 1),
    constraint document_fragment_kind_ck check (kind in ('TEXT', 'TABLE_ROW'))
);
