-- 역할을 권한의 묶음으로 바꾼다 (카드 E-29, D2 AD-470, AD-486, D5 7절 app_user_role).
-- 한 사람이 역할을 여럿 갖는다. 역할은 넷이다: 데이터 관리자, 규칙 관리자, 현업 담당자, 시스템 운영자.

create table app_user_role (
    login_id text collate "C" not null,
    -- 역할의 이름 (common 의 Role).
    role     text collate "C" not null,
    constraint app_user_role_pk primary key (login_id, role),
    constraint app_user_role_user_fk foreign key (login_id) references app_user (login_id),
    constraint app_user_role_ck check (role in ('DATA_MANAGER', 'RULE_MANAGER', 'FIELD_OFFICER', 'SYSTEM_OPERATOR'))
);

-- 지금의 사용자를 옮긴다. 하던 일을 그대로 하게 한다 (대표가 정했다):
-- 관리자 (ADMIN)는 네 역할 모두, 담당자 (OFFICER)는 현업 담당자와 데이터 관리자.
insert into app_user_role (login_id, role)
select u.login_id, r.role
  from app_user u
  join (values ('ADMIN', 'DATA_MANAGER'), ('ADMIN', 'RULE_MANAGER'), ('ADMIN', 'FIELD_OFFICER'), ('ADMIN', 'SYSTEM_OPERATOR'),
               ('OFFICER', 'FIELD_OFFICER'), ('OFFICER', 'DATA_MANAGER')) as r (old_role, role)
    on r.old_role = u.role;

-- 역할이 바뀌었다: 그 전에 열린 로그인을 끝낸다 (세대를 올린다).
update app_user set session_epoch = session_epoch + 1;

alter table app_user drop constraint app_user_role_ck;
alter table app_user drop column role;
