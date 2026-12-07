-- B-46: 가릴 속성의 표시 (D2 AD-577, D6 5절 "가릴 속성", D5 pack_attribute).
--
-- 속성에 "가린 값 보기 권한이 없는 요청에는 이 속성의 값을 주지 않는다"를 적을 수 있다. 적지 않은 속성은 false 다.
-- 이미 적재된 Pack 의 속성은 모두 false 다: 그 Pack 의 답은 앞과 같다.

alter table pack_attribute
    add column sensitive boolean not null default false;

-- 권한 "가린 값 보기" (SENSITIVE_READ)를 밖의 시스템의 토큰에 줄 수 있다 (common 의 ApiTokens.GRANTABLE 과 같아야 한다).
-- 이미 만든 토큰에는 없다: 그 토큰의 답에서는 가릴 속성의 값이 가려진다.
alter table api_token_permission
    drop constraint api_token_permission_ck,
    add constraint api_token_permission_ck check (permission in ('READ', 'EDITION_WRITE', 'ACTION_DECIDE', 'PACK_MANAGE',
                                                                 'CHANGE_MANAGE', 'AUDIT_READ', 'SENSITIVE_READ'));
