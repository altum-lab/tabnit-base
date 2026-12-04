-- 격리의 판정을 남겨 다음에 자동으로 처리한다 (카드 C-29, D2 AD-531, D5 2절 quarantine_rule, quarantined_row).
--
-- 남긴 판정 하나: 그 입력 자료에서 그 키의 행이 판정했을 때와 같은 칸의 값으로 다시 오면 (매핑이 읽는 열의 칸을 적은 글이
-- 같다) 사람을 기다리지 않고 승인하거나 반려한다. 지우지 않는다: 쓰지 않을 것은 끈다.
create table quarantine_rule (
    id              bigint generated always as identity,
    pack_id         text collate "C" not null,
    input_source_id text collate "C" not null,
    item_key        text collate "C" not null,
    -- 판정했을 때의 그 행의 칸을 적은 글 (quarantined_row.cells)의 SHA-256. 글자까지 같은 행에만 적용한다.
    cells_hash      text collate "C" not null,
    -- APPROVED 다음에도 넣는다. REJECTED 다음에도 넣지 않는다.
    decision        text collate "C" not null,
    -- 이 판정을 남길 때 사람이 판정한 격리된 행.
    source_row_id   text collate "C" not null,
    created_by      text collate "C" not null,
    created_at      timestamptz not null,
    active          boolean not null default true,
    disabled_by     text collate "C",
    disabled_at     timestamptz,
    constraint quarantine_rule_pk primary key (id),
    constraint quarantine_rule_source_fk foreign key (source_row_id) references quarantined_row (id),
    constraint quarantine_rule_decision_ck check (decision in ('APPROVED', 'REJECTED')),
    constraint quarantine_rule_not_blank_ck check (pack_id <> '' and input_source_id <> '' and created_by <> ''
        and cells_hash ~ '^[0-9a-f]{64}$'),
    constraint quarantine_rule_disabled_ck check (
        (active and disabled_by is null and disabled_at is null)
        or (not active and disabled_by is not null and disabled_by <> '' and disabled_at is not null))
);

-- 켜져 있는 것은 그 입력 자료의 그 키의 그 값에 하나뿐이다: 어느 판정을 따를지가 갈리지 않는다.
create unique index quarantine_rule_active_uq on quarantine_rule (pack_id, input_source_id, item_key, cells_hash)
    where active;

-- Pack 의 남긴 판정을 최근 것부터 읽는다.
create index quarantine_rule_pack_ix on quarantine_rule (pack_id, id);

-- 자동으로 처리한 행: 어느 판정에서 왔는지를 가리킨다. 사람이 판정한 행과 기다리는 행에는 없다.
alter table quarantined_row
    add column rule_id bigint,
    add constraint quarantined_row_rule_fk foreign key (rule_id) references quarantine_rule (id);

-- 상태에 "자동 승인" (그 판에 넣었다)과 "자동 반려" (넣지 않았다)를 더한다. 판정한 사람은 없고 판정한 때는 그 판을 받은 때다.
alter table quarantined_row
    drop constraint quarantined_row_status_ck,
    drop constraint quarantined_row_decision_ck,
    add constraint quarantined_row_status_ck check (
        status in ('PENDING', 'APPROVED', 'REJECTED', 'SUPERSEDED', 'AUTO_APPROVED', 'AUTO_REJECTED')),
    add constraint quarantined_row_decision_ck check (
        (status in ('APPROVED', 'REJECTED') and decided_by is not null and decided_by <> '' and decided_at is not null
            and closed_by_edition_id is null and rule_id is null)
        or (status = 'PENDING' and decided_by is null and decided_at is null and note is null
            and released_edition_id is null and closed_by_edition_id is null and rule_id is null)
        or (status = 'SUPERSEDED' and decided_by is null and decided_at is null and note is null
            and released_edition_id is null and closed_by_edition_id is not null and rule_id is null)
        or (status in ('AUTO_APPROVED', 'AUTO_REJECTED') and rule_id is not null and decided_by is null
            and decided_at is not null and note is null and released_edition_id is null and closed_by_edition_id is null));

-- 알림의 종류에 "남긴 판정으로 자동으로 처리했다"를 더한다.
alter table edition_notice
    drop constraint edition_notice_kind_ck,
    add constraint edition_notice_kind_ck check (
        kind in ('SKIPPED_ROW', 'REFERENCE_ONLY_ENTITY', 'ATTRIBUTE_CONFLICT', 'RELATION_CONFLICT', 'PERIOD_ADJUSTED',
                 'QUARANTINED_ROW', 'AUTO_DECIDED_ROW'));
