-- B-28: 조치의 알림과 수신함 (D2 AD-455, D5 6절 action_notification).
--
-- 조치가 배정되거나, 담당자가 바뀌거나, 상태가 바뀔 때 받는 사람마다 한 줄이 생긴다. 조치와 같은 트랜잭션에서 넣는다.
-- 메일은 보내지 않는다: 보낼 내용(제목과 본문)을 남기고 mail_status 에 보내지 않았다고 적는다.
-- 읽은 때(read_at)만 고친다. 그 밖의 것은 고치거나 지우지 않는다.

create table action_notification (
    -- 알림의 번호. 넣은 차례대로 커진다.
    id             bigint generated always as identity,
    -- 받는 사람. 사용자의 아이디를 값으로 담는다. 사용자의 테이블(common)을 가리키지 않는다.
    recipient      text collate "C" not null,
    -- 무엇을 알리는가.
    kind           text collate "C" not null,
    -- 어느 조치의 알림인가.
    action_id_hash text collate "C" not null,
    -- 누가 그 일을 했는가. Pack 의 배정 표가 정한 배정이면 비어 있다.
    actor          text collate "C",
    -- 언제. 그 일이 일어난 때다 (조치를 만든 때, 상태나 담당자를 바꾼 때). 밖에서 받아 넘긴 시각.
    created_at     timestamptz not null,
    -- 받는 사람이 읽은 때. 아직 읽지 않았으면 비어 있다.
    read_at        timestamptz,
    -- 알림의 제목과 본문. 메일로 보낸다면 그 제목과 본문이 될 글이다.
    title          text not null,
    body           text not null,
    -- 메일을 보냈는가. 제품은 메일을 보내지 않는다: 늘 NOT_SENT 다.
    mail_status    text collate "C" not null default 'NOT_SENT',
    constraint action_notification_pk primary key (id),
    constraint action_notification_action_fk foreign key (action_id_hash) references action (id_hash),
    constraint action_notification_kind_ck check (
        kind in ('ASSIGNED', 'UNASSIGNED', 'CONFIRMED', 'DONE', 'ON_HOLD', 'REJECTED', 'WITHDRAWN')),
    constraint action_notification_recipient_ck check (recipient !~ '^[[:space:]]*$' and char_length(recipient) <= 200),
    constraint action_notification_mail_ck check (mail_status in ('NOT_SENT')),
    constraint action_notification_title_ck check (title !~ '^[[:space:]]*$' and char_length(title) <= 300)
);

-- 수신함을 읽는 길 (받는 사람의 알림을 최근 것부터)을 위한 색인은 더하지 않았다: 색인은 재어 본 값이 있을 때 넣는다.
