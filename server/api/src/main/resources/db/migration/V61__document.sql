-- M-03: 문서 통합의 문서와 개정 (30 기능 밖의 여섯째 묶음. D5 6-2절, D3 8-1절, D2 AD-591 ~ AD-600).
--
-- 문서 통합이 꺼져 있어도 표는 만든다 (비어 있다. D2 AD-599). 엔진의 표에 외래 키를 걸지 않는다: 문서 모듈은 엔진을
-- 모른다 (AD-593). 원문 파일의 내용은 여기에 두지 않는다 (AD-594): 어디에 있는지와 지문만 둔다.
create table document (
    id            text        not null primary key,
    pack_id       text        not null,
    document_type text        not null,
    document_no   text        not null,
    title         text        not null,
    created_at    timestamptz not null,
    created_by    text        not null,
    constraint document_key_uk unique (pack_id, document_type, document_no)
);

-- 목록의 순서: 문서 번호의 글자 코드 순, 같으면 식별자.
create index document_pack_no_ix on document (pack_id, document_no collate "C", id collate "C");

create table document_revision (
    document_id   text        not null references document (id),
    revision_no   text        not null,
    valid_from    date        not null,
    status        text        not null,
    store_kind    text        not null,
    storage_key   text        not null,
    sha256        text        not null,
    size_bytes    bigint      not null,
    media_type    text,
    file_name     text        not null,
    registered_at timestamptz not null,
    registered_by text        not null,
    confirmed_at  timestamptz,
    confirmed_by  text,
    withdrawn_at  timestamptz,
    withdrawn_by  text,
    input_source_id text,
    edition_no    integer,
    primary key (document_id, revision_no),
    constraint document_revision_status_ck check (status in ('DRAFT', 'CONFIRMED', 'WITHDRAWN')),
    constraint document_revision_store_ck check (store_kind in ('VOLUME', 'S3')),
    constraint document_revision_sha_ck check (sha256 ~ '^[0-9a-f]{64}$'),
    constraint document_revision_size_ck check (size_bytes >= 0),
    -- 확정한 개정에만 넘긴 판이 있다.
    constraint document_revision_edition_ck check ((status = 'CONFIRMED') = (input_source_id is not null and edition_no is not null))
);

-- 한 문서 안에서 거두지 않은 개정의 유효 시작일은 하나뿐이다 (거둔 초안의 날짜는 다시 쓸 수 있다).
create unique index document_revision_valid_from_uk on document_revision (document_id, valid_from) where status <> 'WITHDRAWN';
