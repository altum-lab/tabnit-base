-- E-35: 변동이 감지된 판의 알림 (D2 AD-560, D5 2절 action_notification).
--
-- 지금까지의 알림은 조치 하나에 일어난 일이었다. 변동이 나온 판마다 하나씩, 조치가 아니라 판을 가리키는 알림을 더한다
-- (kind = CHANGE_DETECTED). 그 줄에는 조치가 없고 (action_id_hash 가 비어 있다) 어느 Pack 의 어느 입력 자료의 어느 판인지가
-- 값으로 담긴다. 판의 테이블 (link)을 가리키지 않는다: 받는 사람처럼 값으로만 담는다.
-- 이미 있는 알림은 그대로다.

alter table action_notification
    alter column action_id_hash drop not null,
    -- 변동이 감지된 판. 조치의 알림에는 비어 있다 (조치에서 읽는다).
    add column pack_id         text collate "C",
    add column input_source_id text collate "C",
    add column edition_id      text collate "C";

alter table action_notification
    drop constraint action_notification_kind_ck,
    add constraint action_notification_kind_ck check (
        kind in ('ASSIGNED', 'UNASSIGNED', 'CONFIRMED', 'DONE', 'ON_HOLD', 'REJECTED', 'WITHDRAWN', 'RESTORED',
                 'CHANGE_DETECTED')),
    -- 판의 알림에는 조치가 없고 판이 있다. 조치의 알림에는 조치가 있고 판이 없다.
    add constraint action_notification_subject_ck check (
        (kind = 'CHANGE_DETECTED') = (action_id_hash is null)
        and (kind = 'CHANGE_DETECTED') = (pack_id is not null)
        and (kind = 'CHANGE_DETECTED') = (input_source_id is not null)
        and (kind = 'CHANGE_DETECTED') = (edition_id is not null));
