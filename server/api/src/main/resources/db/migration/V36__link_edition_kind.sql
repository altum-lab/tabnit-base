-- 판의 종류 (카드 C-19, D2 AD-467, AD-492, D5 5절 edition, ingest_record).
-- 전체 판 (FULL)은 입력 자료의 모든 행을 담는다. 변경 묶음 (PARTIAL)은 일부만 담는다: 담긴 행만 넣거나 고치고,
-- 지운다고 적은 행만 지운다. 이미 있는 판과 투입 기록은 모두 전체 판의 것이다.

alter table edition
    add column kind text collate "C" not null default 'FULL';
alter table edition
    add constraint edition_kind_ck check (kind in ('FULL', 'PARTIAL'));

alter table ingest_record
    add column kind text collate "C" not null default 'FULL';
alter table ingest_record
    add constraint ingest_record_kind_ck check (kind in ('FULL', 'PARTIAL'));
