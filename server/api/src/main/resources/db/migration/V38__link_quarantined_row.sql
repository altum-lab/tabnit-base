-- 품질 게이트와 격리 (카드 C-22, D2 AD-471, AD-496, D5 4절 pack_mapping, 5절 quarantined_row, edition_notice).

-- 격리의 기준: 입력 자료의 매핑마다 하나. 행의 점수 (0 ~ 1, 소수 둘째 자리)가 이 값에 못 미치면 그 행을 넣지 않고
-- 격리한다. 없으면 그 입력 자료는 행을 격리하지 않는다 (이미 적재된 매핑은 모두 그렇다).
alter table pack_mapping
    add column quality_threshold numeric(3, 2),
    add constraint pack_mapping_quality_threshold_ck check (
        quality_threshold is null or (quality_threshold > 0 and quality_threshold <= 1));

-- 알림의 종류에 "점수가 기준에 못 미쳐 격리했다"를 더한다.
alter table edition_notice
    drop constraint edition_notice_kind_ck,
    add constraint edition_notice_kind_ck check (
        kind in ('SKIPPED_ROW', 'REFERENCE_ONLY_ENTITY', 'ATTRIBUTE_CONFLICT', 'RELATION_CONFLICT', 'PERIOD_ADJUSTED',
                 'QUARANTINED_ROW'));

-- 격리된 행: 판에 담겨 왔지만 점수가 기준에 못 미쳐 넣지 않은 행 하나. 관리자가 판정한다.
-- 다른 모듈의 테이블을 가리키지 않는다 (D2 AD-18). 판정한 사람은 값으로만 담는다.
create table quarantined_row (
    -- 판의 식별자와 행 번호를 이은 것. link 가 만든다.
    id                   text collate "C" not null,
    pack_id              text collate "C" not null,
    input_source_id      text collate "C" not null,
    -- 이 행이 담겨 온 판. 승인하면 이 판의 적용일로 들어간다 (그 뒤에 더 늦은 적용일의 변경 묶음이 들어와 있으면 그
    -- 마지막 판의 적용일로).
    edition_id           text collate "C" not null,
    row_no               integer          not null,
    item_key             text collate "C" not null,
    score                numeric(3, 2)    not null,
    -- 격리할 때의 기준. 그 뒤에 매핑의 기준을 바꿔도 이 값은 그대로다.
    threshold            numeric(3, 2)    not null,
    -- 어긴 속성의 이름을 식별자와 같은 규칙으로 이은 글자 (세로 막대로 잇는다). 글자 코드 순이다.
    failed_attributes    text collate "C" not null,
    -- 그 행의, 매핑이 읽는 열의 칸을 적은 글. JSON 객체 하나다: columns (열의 이름), values (읽은 글자), typed (파일이
    -- 형식을 아는 칸의 자리)가 같은 차례의 목록이다. 매핑이 읽지 않는 열은 적지 않는다. 승인하면 이것을 넣는다.
    cells                text             not null,
    -- PENDING 판정을 기다린다. APPROVED 승인해 넣었다. REJECTED 반려했다 (넣지 않는다).
    -- SUPERSEDED 판정하기 전에 그 입력 자료의 뒤의 투입이 그 행을 다시 판단해 닫혔다 (전체 판은 모든 행을, 변경 묶음은
    -- 받아들였거나 다시 격리했거나 지운 행을 다시 판단한다. 판이 되지 않은 변경 묶음도 닫는다).
    status               text collate "C" not null default 'PENDING',
    decided_by           text collate "C",
    decided_at           timestamptz,
    note                 text,
    -- 승인해 넣은 변경 묶음의 판. 넣어도 바뀌는 것이 없었으면 없다.
    released_edition_id  text collate "C",
    -- 이 격리를 닫은 판 (SUPERSEDED 일 때). 닫은 투입이 판이 되지 않았으면 그때의 마지막 판이다.
    closed_by_edition_id text collate "C",
    constraint quarantined_row_pk primary key (id),
    constraint quarantined_row_edition_fk foreign key (edition_id) references edition (id),
    constraint quarantined_row_released_fk foreign key (released_edition_id) references edition (id),
    constraint quarantined_row_closed_by_fk foreign key (closed_by_edition_id) references edition (id),
    constraint quarantined_row_place_uq unique (edition_id, row_no),
    constraint quarantined_row_not_blank_ck check (id <> '' and pack_id <> '' and input_source_id <> ''),
    constraint quarantined_row_row_no_ck check (row_no >= 1),
    constraint quarantined_row_score_ck check (score >= 0 and score <= 1 and threshold > 0 and threshold <= 1
        and score < threshold),
    constraint quarantined_row_status_ck check (status in ('PENDING', 'APPROVED', 'REJECTED', 'SUPERSEDED')),
    constraint quarantined_row_decision_ck check (
        (status in ('APPROVED', 'REJECTED') and decided_by is not null and decided_by <> '' and decided_at is not null
            and closed_by_edition_id is null)
        or (status = 'PENDING' and decided_by is null and decided_at is null and note is null
            and released_edition_id is null and closed_by_edition_id is null)
        or (status = 'SUPERSEDED' and decided_by is null and decided_at is null and note is null
            and released_edition_id is null and closed_by_edition_id is not null)),
    constraint quarantined_row_released_ck check (released_edition_id is null or status = 'APPROVED')
);

-- Pack 의 격리된 행을 상태로 걸러 차례대로 읽는다. 새 판이 들어오면 그 입력 자료의 기다리는 것 가운데 다시 판단한 것을 닫는다.
create index quarantined_row_pack_ix on quarantined_row (pack_id, status, input_source_id, edition_id, row_no);
