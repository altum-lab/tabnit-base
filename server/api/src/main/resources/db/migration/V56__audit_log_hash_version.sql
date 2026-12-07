-- E-39: 감사 기록의 해시를 열쇠로 서명한다 (D2 AD-575, D5 7절).
--
-- 줄마다 그 해시를 어느 법으로 만들었는지를 둔다.
--   1: 열쇠 없는 SHA-256 (V24 의 법 그대로). 이 파일 전에 적힌 줄은 모두 이것이다.
--   2: 설치의 열쇠로 만든 HMAC-SHA-256. 해시에 넣는 글은 1 과 같되 'v1;' 대신 'v2;' 로 시작한다 (common 의 AuditChain).
-- 열쇠는 데이터베이스에 두지 않는다 (설치 폴더의 .env). 백업 파일에도 들어가지 않는다: 백업 안의 줄을 고치고 해시를
-- 다시 계산해 넣어도 2 의 줄은 열쇠 없이 맞출 수 없다.
--
-- 열의 기본값으로 옛 줄을 채운다 (줄을 고치는 것이 아니라 열을 더하는 것이다: 고치기를 막는 방아쇠에 걸리지 않는다).
alter table audit_log
    add column hash_version smallint not null default 1,
    add constraint audit_log_hash_version_ck check (hash_version in (1, 2));
