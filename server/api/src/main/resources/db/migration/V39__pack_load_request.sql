-- B-33: Pack 을 적재할 때의 승인 (D5 4절 "적재 요청의 테이블", D2 AD-498).
-- 승인을 요구하는 설치에서는 올린 사람이 적재를 요청하고, 다른 사람이 승인하면 그때 적재된다.
-- 요청은 정의를 담지 않는다: 요청할 때의 Pack 폴더의 지문만 적어 두고, 승인할 때 폴더가 그와 같은지 본다.

-- 승인을 거친 적재는 누가 승인했는지를 남긴다. 승인 없이 한 적재는 없다.
alter table pack_load add column approved_by text collate "C";
alter table pack_load add constraint pack_load_approved_by_ck check (approved_by is null or approved_by <> '');
-- 승인한 사람은 올린 사람과 다르다. 올린 사람을 모르는 적재 (명령으로 한 것)는 승인을 거친 것이 아니다.
alter table pack_load add constraint pack_load_approver_differs_ck
    check (approved_by is null or (loaded_by is not null and approved_by <> loaded_by));

create table pack_load_request (
    -- Pack 의 식별자. 아직 적재되지 않은 Pack 일 수 있어 pack 을 가리키지 않는다.
    pack_id          text collate "C" not null,
    -- 그 Pack 의 요청의 차례. 1 부터.
    seq              integer          not null,
    status           text collate "C" not null,
    -- 요청한 Pack 의 버전과, 그때 적재되어 있던 버전 (처음 적재하는 것이면 없다).
    pack_version     text collate "C" not null,
    previous_version text collate "C",
    -- 승인하면 바뀔 것의 줄 수 (요청한 때의 것). 처음 적재하는 것이면 0.
    change_count     integer          not null,
    -- 요청한 때의 Pack 폴더의 지문 (소문자 16진 64자).
    fingerprint      text collate "C" not null,
    -- 때는 밖에서 받아 넘긴다. 기본값을 두지 않는다.
    requested_at     timestamptz      not null,
    requested_by     text collate "C" not null,
    decided_at       timestamptz,
    decided_by       text collate "C",
    -- 승인해 생긴 적재의 차례 (pack_load.seq). 반려했거나, 승인했는데 바뀐 것이 없었으면 없다.
    load_seq         integer,
    constraint pack_load_request_pk primary key (pack_id, seq),
    constraint pack_load_request_seq_ck check (seq >= 1 and change_count >= 0),
    constraint pack_load_request_status_ck check (status in ('PENDING', 'APPROVED', 'REJECTED')),
    constraint pack_load_request_not_blank_ck check (pack_id <> '' and pack_version <> '' and requested_by <> ''
        and (decided_by is null or decided_by <> '')),
    constraint pack_load_request_fingerprint_ck check (fingerprint ~ '^[0-9a-f]{64}$'),
    -- 기다리는 요청에는 판정이 없고, 판정한 요청에는 누가 언제 했는지가 있다.
    constraint pack_load_request_decided_ck
        check ((status = 'PENDING') = (decided_at is null) and (status = 'PENDING') = (decided_by is null)),
    -- 승인한 사람은 요청한 사람과 다르다.
    constraint pack_load_request_approver_differs_ck check (status <> 'APPROVED' or decided_by <> requested_by),
    constraint pack_load_request_load_ck check (load_seq is null or status = 'APPROVED'),
    constraint pack_load_request_load_fk foreign key (pack_id, load_seq) references pack_load (pack_id, seq)
);

-- 기다리는 요청은 Pack 마다 하나다.
create unique index pack_load_request_one_pending_ux on pack_load_request (pack_id) where status = 'PENDING';
