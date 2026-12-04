-- B-34: 메일의 모의 발송 (D2 AD-508, D5 2절 action_notification).
--
-- 설치 설정으로 모의 발송을 켜면 알림을 만들 때 같은 줄에 "모의 발송됨"(MOCK_SENT)과 보낸 때를 함께 적는다.
-- 실제로 보내는 것은 없다 (제품은 밖의 네트워크를 부르지 않는다): 실제로 보냈다는 값은 두지 않는다.
-- 이미 있는 알림은 그대로다 (보내지 않았다). 설정을 켠 뒤에 생기는 알림부터 모의로 보낸다.

alter table action_notification
    -- 모의로 보낸 때. 보내지 않았으면 비어 있다. 그 일이 일어난 때다 (밖에서 받아 넘긴 시각).
    add column mail_sent_at timestamptz;

alter table action_notification drop constraint action_notification_mail_ck;

alter table action_notification
    add constraint action_notification_mail_ck check (mail_status in ('NOT_SENT', 'MOCK_SENT')),
    -- 보내지 않은 것에는 보낸 때가 없고, 모의로 보낸 것에는 반드시 있다.
    add constraint action_notification_mail_sent_ck check ((mail_status = 'NOT_SENT') = (mail_sent_at is null));

-- 모의 발송함을 읽는 길 (모의로 보낸 것을 최근 것부터)을 위한 색인은 더하지 않았다: 색인은 재어 본 값이 있을 때 넣는다.
