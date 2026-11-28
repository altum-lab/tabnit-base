-- E-27: 감사 기록의 해시 체인 (D2 AD-445, D5 7절).
--
-- 줄마다 앞 줄의 해시(prev_hash)와, 그것에 이 줄의 내용을 이어 계산한 해시(hash)를 둔다. 한 줄을 고치거나 가운데
-- 줄을 지우면 그 줄이나 그 다음 줄에서 이어지지 않는다: 검증이 어느 줄인지 알린다.
--
-- 해시에 넣는 글 (common 의 AuditChain 과 같아야 한다. 시험 AuditChainTest 가 둘이 같은지 본다):
--   'v1;' 뒤에 차례로 prev_hash, id, occurred_at (1970-01-01 협정 세계시에서 센 마이크로초), actor, action, target,
--   as_of (1970-01-01 에서 센 날 수), outcome, http_status, detail, started_id.
--   항목 하나는 값이 없으면 'N;', 있으면 'UTF-8 바이트 수:값;' 이다. 해시는 그 글의 UTF-8 바이트의 SHA-256 을
--   소문자 16진수로 적은 것이다. 첫 줄의 prev_hash 는 0 을 64개 적은 것이다.
--
-- 이 파일 전에 적힌 줄은 일련번호 순으로 이어 붙인다 (대표가 정했다). 그 전에 고쳐진 줄은 찾지 못한다: 체인은
-- 이 파일을 적용한 때의 내용에서 시작한다.

alter table audit_log
    add column prev_hash text collate "C",
    add column hash text collate "C";

create function pg_temp.audit_field(v text) returns text
    language sql immutable
as $$
    select case when v is null then 'N;' else octet_length(convert_to(v, 'UTF8'))::text || ':' || v || ';' end
$$;

-- 옛 줄에 해시를 채우는 동안만 고치기를 막는 방아쇠를 끈다. 채운 뒤에 다시 켠다.
alter table audit_log disable trigger audit_log_no_update_delete;

do $$
declare
    r record;
    prev text := repeat('0', 64);
    h text;
begin
    for r in select * from audit_log order by id loop
        h := encode(sha256(convert_to(
                'v1;'
                || pg_temp.audit_field(prev)
                || pg_temp.audit_field(r.id::text)
                || pg_temp.audit_field(((extract(epoch from r.occurred_at) * 1000000)::bigint)::text)
                || pg_temp.audit_field(r.actor)
                || pg_temp.audit_field(r.action)
                || pg_temp.audit_field(r.target)
                || pg_temp.audit_field((r.as_of - date '1970-01-01')::text)
                || pg_temp.audit_field(r.outcome)
                || pg_temp.audit_field(r.http_status::text)
                || pg_temp.audit_field(r.detail)
                || pg_temp.audit_field(r.started_id::text),
                'UTF8')), 'hex');
        update audit_log set prev_hash = prev, hash = h where id = r.id;
        prev := h;
    end loop;
end;
$$;

alter table audit_log enable trigger audit_log_no_update_delete;

drop function pg_temp.audit_field(text);

alter table audit_log
    alter column prev_hash set not null,
    alter column hash set not null,
    add constraint audit_log_prev_hash_ck check (prev_hash ~ '^[0-9a-f]{64}$'),
    add constraint audit_log_hash_ck check (hash ~ '^[0-9a-f]{64}$'),
    -- 같은 앞 줄을 가리키는 줄이 둘일 수 없다: 체인이 갈라지지 않는다.
    add constraint audit_log_prev_hash_uq unique (prev_hash);
