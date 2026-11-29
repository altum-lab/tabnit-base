-- 밖의 시스템이 쓰는 토큰 (카드 E-30, D2 AD-488, D5 7절 api_token, D7 9절 "밖의 시스템이 쓰는 토큰").
-- 토큰의 값은 저장하지 않는다: SHA-256 해시만 둔다. 토큰은 지우지 않는다: 폐기한 때를 넣는다 (감사 기록의 이름이 가리킨다).

create table api_token (
    -- 이름. 감사 기록에 "token:이름"으로 남는다. 폐기한 뒤에도 같은 이름을 다시 쓰지 않는다.
    name       text collate "C" not null,
    -- 값의 SHA-256 해시를 16진수 64자로 적은 것.
    token_hash text collate "C" not null,
    created_at timestamptz not null,
    -- 만든 사람의 아이디. 서버의 명령으로 만들었으면 없다.
    created_by text collate "C",
    -- 이때부터 쓰지 못한다 (그 때는 제외). 없으면 폐기할 때까지 쓴다.
    expires_at timestamptz,
    -- 폐기한 때. 없으면 폐기하지 않았다.
    revoked_at timestamptz,
    constraint api_token_pk primary key (name),
    constraint api_token_name_ck check (name ~ '^[a-z0-9][a-z0-9._-]{2,49}$'),
    constraint api_token_hash_uq unique (token_hash),
    constraint api_token_hash_ck check (token_hash ~ '^[0-9a-f]{64}$'),
    constraint api_token_expires_ck check (expires_at is null or expires_at > created_at)
);

create table api_token_permission (
    name       text collate "C" not null,
    -- 권한의 이름 (common 의 Permission). 사용자 관리와 시스템은 토큰에 주지 않는다.
    permission text collate "C" not null,
    constraint api_token_permission_pk primary key (name, permission),
    constraint api_token_permission_token_fk foreign key (name) references api_token (name),
    constraint api_token_permission_ck check (permission in ('READ', 'EDITION_WRITE', 'ACTION_DECIDE', 'PACK_MANAGE',
                                                             'CHANGE_MANAGE', 'AUDIT_READ'))
);
