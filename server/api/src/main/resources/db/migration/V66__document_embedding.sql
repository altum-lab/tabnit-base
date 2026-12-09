-- M-16: 문서 통합의 조각의 벡터 (기능 6-9. D5 6-2절, D2 AD-608, AD-609, AD-612).
-- pgvector 확장을 켠다. 데이터베이스의 이미지에 그 확장이 들어 있다 (카드 M-13). 문서 통합이 꺼져 있는 설치에도 표와 확장은
-- 있다 (스키마는 어느 설치나 같다): 비어 있을 뿐이다.
create extension if not exists vector;

create table document_embedding (
    document_id text        not null,
    revision_no text        not null,
    seq         integer     not null,
    model_name  text        not null,
    -- 차원은 모델이 정한다: 여기서 고정하지 않는다. 찾을 때는 같은 모델의, 물음과 같은 차원의 것끼리만 견준다.
    embedding   vector      not null,
    embedded_at timestamptz not null,
    primary key (document_id, revision_no, seq, model_name),
    foreign key (document_id, revision_no, seq) references document_fragment (document_id, revision_no, seq)
);
