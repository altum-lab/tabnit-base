-- 사용자 관리 (D5, D7 9절, D2 AD-459).
alter table app_user
    -- 쓰는 계정인가. 쓰지 않음으로 바꾼 계정은 로그인하지 못한다. 계정은 지우지 않는다: 이력과 감사 기록의 아이디가 가리킨다.
    add column active               boolean not null default true,
    -- 다음에 로그인하면 비밀번호를 바꿔야 하는가. 관리자가 정해 준 임시 비밀번호일 때 참이다.
    add column must_change_password boolean not null default false,
    -- 로그인의 세대. 역할, 비밀번호, 쓰는지가 바뀔 때마다 하나 오른다: 그 전에 열린 로그인은 끝난다.
    add column session_epoch        integer not null default 0;
alter table app_user
    add constraint app_user_session_epoch_ck check (session_epoch >= 0);
