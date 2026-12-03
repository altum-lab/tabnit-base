-- 수집의 예약과 증분 (카드 C-26, D5 "수집의 이력", D2 AD-499).
--
-- 소스에 예약의 간격을 적고, 수집마다 이력을 남기고, 데이터베이스의 소스마다 마지막으로 읽은 표를 보관한다 (다음 수집이
-- 그것과 견줘 바뀐 행만 변경 묶음으로 넣는다).

-- 몇 분마다 수집하는가. 없으면 예약하지 않는다. 1분에서 한 해 (525,600분)까지.
alter table connect_source add column schedule_minutes integer;
-- 누가 예약했는가 (판 올리기 권한이 있는 사람). 예약이 있을 때만 있다.
alter table connect_source add column scheduled_by text collate "C";
alter table connect_source add constraint connect_source_schedule_ck
    check (schedule_minutes is null or schedule_minutes between 1 and 525600);
alter table connect_source add constraint connect_source_scheduled_by_ck
    check ((schedule_minutes is null) = (scheduled_by is null) and (scheduled_by is null or scheduled_by <> ''));

create table connect_collection_run (
    source_id       bigint           not null,
    -- 그 소스의 수집의 차례. 1 부터.
    seq             integer          not null,
    -- 예약이 돌렸는가 (SCHEDULED), 사람이 돌렸는가 (MANUAL).
    trigger_kind    text collate "C" not null,
    -- 수집을 시작한 때. 밖에서 받아 넘긴다. 기본값을 두지 않는다.
    started_at      timestamptz      not null,
    outcome         text collate "C" not null,
    -- 전체 판으로 넣었는가 (FULL), 바뀐 행만 변경 묶음으로 넣었는가 (INCREMENT). 읽기 전에 끝난 수집은 없다.
    mode            text collate "C",
    -- 읽은 행의 수. 표를 읽지 못했거나 REST API 의 소스면 없다.
    row_count       integer,
    -- 변경 묶음에 담은 행의 수 (더한 행, 바뀐 행, 없어진 행). 전체 판으로 넣었으면 없다.
    increment_count integer,
    -- 그 수집으로 생긴 변동의 수. 판을 넣지 못했으면 없다.
    change_count    integer,
    -- 바뀌었으나 그 날 이미 넣은 행이라 다음 날로 미룬 행의 수. 변경 묶음으로 넣은 수집에만 있다.
    deferred_count  integer,
    -- 생긴 판. 판이 생기지 않았으면 없다. link 의 테이블을 가리키는 참조는 두지 않는다 (connect 는 엔진을 모른다).
    edition_id      text collate "C",
    -- 받아들여지지 않았거나 실패한 까닭의 코드.
    reason_code     text collate "C",
    -- 누가 돌렸는가. 예약이면 system:scheduler.
    actor           text collate "C" not null,
    constraint connect_collection_run_pk primary key (source_id, seq),
    constraint connect_collection_run_source_fk foreign key (source_id) references connect_source (id),
    constraint connect_collection_run_seq_ck check (seq >= 1),
    constraint connect_collection_run_trigger_ck check (trigger_kind in ('SCHEDULED', 'MANUAL')),
    constraint connect_collection_run_outcome_ck
        check (outcome in ('ACCEPTED', 'UNCHANGED', 'REJECTED', 'FAILED', 'SKIPPED')),
    constraint connect_collection_run_mode_ck check (mode is null or mode in ('FULL', 'INCREMENT')),
    constraint connect_collection_run_counts_ck check ((row_count is null or row_count >= 0)
        and (increment_count is null or increment_count >= 0) and (change_count is null or change_count >= 0)
        and (deferred_count is null or deferred_count >= 0)),
    constraint connect_collection_run_increment_ck
        check ((increment_count is null or mode = 'INCREMENT') and (deferred_count is null or mode = 'INCREMENT')),
    constraint connect_collection_run_not_blank_ck check (actor <> '' and (reason_code is null or reason_code <> '')
        and (edition_id is null or edition_id <> ''))
);

-- 예약이 마지막으로 돈 때를 찾는다.
create index connect_collection_run_scheduled_ix on connect_collection_run (source_id, started_at)
    where trigger_kind = 'SCHEDULED';

-- 데이터베이스의 소스마다 마지막으로 읽어 넣은 표 하나. 정한 꼴의 CSV 다 (판의 원본과 같은 꼴).
create table connect_source_snapshot (
    source_id      bigint           not null,
    content        bytea            not null,
    row_count      integer          not null,
    -- 그 표를 읽은 수집의 때.
    taken_at       timestamptz      not null,
    -- 어디에서 읽어 어디에 넣은 표인가 (Pack, 입력 자료, 붙는 곳, 표). 소스를 고쳐 이것이 달라지면 이 표와 견주지 않는다.
    taken_from     text collate "C" not null,
    -- 이 표에서 마지막으로 판이 생긴 수집의 적용일과, 그 날 넣은 행의 키 (키 열만 담은 CSV). 같은 날 넣은 값을 같은 날
    -- 다시 고치는 묶음은 받아들여지지 않으므로, 그 날의 뒤 수집은 이 키의 행을 다음 날로 미룬다.
    delivered_date date,
    touched_keys   bytea,
    constraint connect_source_snapshot_pk primary key (source_id),
    constraint connect_source_snapshot_source_fk foreign key (source_id) references connect_source (id),
    constraint connect_source_snapshot_rows_ck check (row_count >= 0),
    constraint connect_source_snapshot_touched_ck check (touched_keys is null or delivered_date is not null)
);
