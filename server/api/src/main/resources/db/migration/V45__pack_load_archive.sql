-- 앞의 버전으로 되돌리기 (카드 B-36, D6 9절 "앞의 버전으로 되돌리기", D5 4절, D2 AD-540).
-- 적재할 때마다 그 Pack 의 정의 파일을 보관한다. 되돌리기는 보관한 것을 다시 적재하는 것이고 적재 이력에 한 줄로 남는다.

-- 적재 하나에서 읽은 정의 파일의 묶음 (zip). 이 기능을 넣기 전의 적재에는 없다: 그 적재로는 되돌릴 수 없다.
create table pack_load_archive (
    pack_id      text collate "C" not null,
    seq          integer          not null,
    content      bytea            not null,
    -- 묶음의 SHA-256 (소문자 16진 64자).
    content_hash text collate "C" not null,
    constraint pack_load_archive_pk primary key (pack_id, seq),
    constraint pack_load_archive_load_fk foreign key (pack_id, seq) references pack_load (pack_id, seq),
    constraint pack_load_archive_hash_ck check (content_hash ~ '^[0-9a-f]{64}$')
);

-- 적재 이력: 되돌리기는 어느 적재로 되돌렸는지를 남긴다.
alter table pack_load
    add column rolled_back_to_seq integer,
    drop constraint pack_load_outcome_ck,
    add constraint pack_load_outcome_ck check (outcome in ('LOADED', 'UPDATED', 'ROLLED_BACK')),
    add constraint pack_load_rollback_ck check ((outcome = 'ROLLED_BACK') = (rolled_back_to_seq is not null)),
    add constraint pack_load_rollback_fk foreign key (pack_id, rolled_back_to_seq) references pack_load (pack_id, seq);

-- 적재의 요청: 되돌리기의 요청이면 어느 적재로 되돌리려는지. 그때의 지문은 보관한 묶음의 해시다.
alter table pack_load_request
    add column rollback_to_seq integer,
    add constraint pack_load_request_rollback_ck check (rollback_to_seq is null or rollback_to_seq >= 1);
