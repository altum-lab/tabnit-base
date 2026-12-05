-- C-37: 읽지 못한 행을 사람이 확인해 닫은 기록 (D2 AD-562, D5 5절 unreadable_row_ack).
--
-- 읽지 못해 건너뛴 행은 그 판의 알림 (edition_notice 의 SKIPPED_ROW)으로 이미 남아 있다. 그것을 "읽지 못한 행"의 목록으로
-- 읽는다: 따로 옮겨 적지 않는다. 같은 입력 자료에 뒤의 전체 판이 들어왔는지도 판의 표에서 읽는다. 새로 두는 것은 사람이
-- "확인했다"로 닫은 기록뿐이다. 한 번 적으면 고치거나 지우지 않는다.

create table unreadable_row_ack (
    -- 그 행이 담겨 온 판과 행 번호.
    edition_id      text collate "C" not null,
    row_no          integer          not null,
    -- 누가 언제 확인했는가. 언제는 밖에서 받아 넘긴 시각.
    acknowledged_by text collate "C" not null,
    acknowledged_at timestamptz      not null,
    -- 사유. 없을 수 있다.
    note            text,
    constraint unreadable_row_ack_pk primary key (edition_id, row_no),
    constraint unreadable_row_ack_edition_fk foreign key (edition_id) references edition (id),
    constraint unreadable_row_ack_row_no_ck check (row_no >= 1),
    constraint unreadable_row_ack_by_ck check (acknowledged_by !~ '^[[:space:]]*$'),
    constraint unreadable_row_ack_note_ck check (note is null or note !~ '^[[:space:]]*$')
);
