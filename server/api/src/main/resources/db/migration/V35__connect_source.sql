-- 등록한 소스 (카드 C-23, D2 AD-485, AD-488, D5 "소스"). 밖의 시스템 (데이터베이스, REST API)에서 읽을 것 하나와
-- 그것이 들어갈 입력 자료 하나를 적는다. connect 모듈의 표다.
--
-- 비밀 값 (비밀번호, 접속 키)은 여기에 두지 않는다: 설치 설정에 두고 그 이름 (secret_name)만 적는다.
-- 지우지 않는다: 쓰지 않는 소스는 enabled 를 거짓으로 둔다.
-- 번호 34 는 같은 때에 만들던 다른 카드 (E-30)의 것이라 비워 두었다.

create table connect_source (
    id              bigint generated always as identity,
    -- 어느 Pack 의 소스인가. pack 모듈의 표를 가리키는 제약은 두지 않는다 (남의 모듈의 표다): api 가 확인한다.
    pack_id         text collate "C" not null,
    -- 화면에 보일 이름. Pack 안에서 하나뿐이다.
    name            text collate "C" not null,
    kind            text collate "C" not null,
    -- 데이터베이스의 소스에만 있는 것.
    database_kind   text collate "C",
    host            text collate "C",
    port            integer,
    database_name   text collate "C",
    table_name      text collate "C",
    username        text collate "C",
    -- REST API 의 소스에만 있는 것.
    url             text collate "C",
    -- 설치 설정에 둔 비밀 값의 이름. 값이 아니다. 없어도 된다.
    secret_name     text collate "C",
    -- 읽어 온 것이 들어갈 입력 자료 (Pack 의 매핑).
    input_source_id text collate "C" not null,
    enabled         boolean not null default true,
    -- 고친 횟수. 요청이 본 값과 다르면 고치지 않는다.
    version         integer not null default 0,
    created_at      timestamptz not null,
    constraint connect_source_pk primary key (id),
    constraint connect_source_name_uq unique (pack_id, name),
    constraint connect_source_kind_ck check (kind in ('DATABASE', 'REST_API')),
    constraint connect_source_shape_ck check (
        (kind = 'DATABASE' and database_kind is not null and host is not null and port is not null
            and database_name is not null and table_name is not null and url is null)
        or (kind = 'REST_API' and url is not null and database_kind is null and host is null and port is null
            and database_name is null and table_name is null and username is null)),
    constraint connect_source_port_ck check (port is null or port between 1 and 65535),
    constraint connect_source_version_ck check (version >= 0)
);
