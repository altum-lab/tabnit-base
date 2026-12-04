-- 관계의 직접 등록과, 등록이 끝낸 관계의 기록 (카드 C-27, D3 6절 "직접 등록", D5 5절, D2 AD-535).
-- link 의 테이블이다. core 의 관계는 값 (식별자)으로만 가리킨다: 관계의 식별자는 길 수 있어 그 해시로 찾는다.

-- 직접 등록한 관계 하나. 파일의 판이 같은 관계를 가져오면 넣지 않고 조용히 둔다.
create table registered_relation (
    relation_id_hash text        not null,
    relation_id      text        not null,
    pack_id          text        not null,
    subject          text        not null,
    subject_hash     text        not null,
    valid_from       date        not null,
    edition_id       text        not null,
    constraint registered_relation_pk primary key (relation_id_hash),
    constraint registered_relation_edition_fk foreign key (edition_id) references edition (id),
    constraint registered_relation_hash_ck check (relation_id_hash ~ '^[0-9a-f]{64}$' and subject_hash ~ '^[0-9a-f]{64}$')
);

create index registered_relation_pack_ix on registered_relation (pack_id, subject_hash, relation_id_hash);

-- 등록이 끝낸 관계 하나 (누가 넣은 관계든). 뒤의 파일의 판이 그것을 되살리거나 다시 끝내지 않는다: 어느 입력 자료의
-- 판이든 그 대상 (출발, 도착, 유형)의 관계를 새로 넣지 않는다 (같은 관계를 다시 등록해 열려 있지 않는 한).
create table relation_registration_end (
    relation_id_hash text        not null,
    relation_id      text        not null,
    pack_id          text        not null,
    subject          text        not null,
    subject_hash     text        not null,
    ended_on         date        not null,
    edition_id       text        not null,
    constraint relation_registration_end_pk primary key (relation_id_hash),
    constraint relation_registration_end_edition_fk foreign key (edition_id) references edition (id),
    constraint relation_registration_end_hash_ck check (relation_id_hash ~ '^[0-9a-f]{64}$' and subject_hash ~ '^[0-9a-f]{64}$')
);

create index relation_registration_end_pack_ix on relation_registration_end (pack_id, ended_on, relation_id_hash);

-- 투입의 알림의 종류: 등록이 끝낸 관계.
alter table edition_notice
    drop constraint edition_notice_kind_ck,
    add constraint edition_notice_kind_ck check (
        kind in ('SKIPPED_ROW', 'REFERENCE_ONLY_ENTITY', 'ATTRIBUTE_CONFLICT', 'RELATION_CONFLICT', 'PERIOD_ADJUSTED',
                 'QUARANTINED_ROW', 'AUTO_DECIDED_ROW', 'ENDED_RELATION'));
