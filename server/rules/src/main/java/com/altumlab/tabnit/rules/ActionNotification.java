package com.altumlab.tabnit.rules;

import java.time.Instant;

/**
 * 알림 하나 (D5 6절 action_notification, D2 AD-455): 조치에 일어난 일을 받는 사람에게 알린다. 변동이 감지된 판의 알림
 * ({@link Kind#CHANGE_DETECTED}, D2 AD-560)은 조치가 아니라 판을 가리킨다.
 *
 * @param id 알림의 번호
 * @param recipient 받는 사람. 사용자의 아이디
 * @param kind 무엇을 알리는가
 * @param actionId 어느 조치의 알림인가. 판의 알림이면 null
 * @param packId 그 조치의 (판의 알림이면 그 판의) Pack
 * @param changeEventId 그 조치를 낳은 변동 이벤트. 조치의 목록에서 그 조치를 찾아가는 데 쓴다. 판의 알림이면 null
 * @param inputSourceId 판의 알림이면 그 판의 입력 자료. 조치의 알림이면 null
 * @param editionId 판의 알림이면 그 판. 조치의 알림이면 null
 * @param actor 누가 그 일을 했는가. Pack 의 배정 표가 정한 배정이면 null
 * @param createdAt 그 일이 일어난 때
 * @param readAt 받는 사람이 읽은 때. 아직 읽지 않았으면 null
 * @param title 알림의 제목. 메일로 보낸다면 제목이 될 글이다
 * @param body 알림의 본문. 메일로 보낸다면 본문이 될 글이다
 * @param mailStatus 메일을 보냈는가. 제품은 실제로 메일을 보내지 않는다: 보내지 않았거나 모의로 보낸 것이다
 * @param mailSentAt 모의로 보낸 때. 보내지 않았으면 null. 그 일이 일어난 때와 같다 (알림을 만들 때 함께 적는다)
 */
public record ActionNotification(long id, String recipient, Kind kind, String actionId, String packId, String changeEventId,
        String inputSourceId, String editionId, String actor, Instant createdAt,
        Instant readAt, String title, String body, MailStatus mailStatus, Instant mailSentAt) {

    /** 무엇을 알리는가. */
    public enum Kind {
        /** 조치의 담당자가 됐다 (만들 때 표가 정했거나 누가 맡겼다). */
        ASSIGNED,
        /** 조치의 담당자가 다른 사람으로 바뀌었다 (내 조치가 아니게 됐다). */
        UNASSIGNED,
        /** 조치가 확정됐다. */
        CONFIRMED,
        /** 조치가 완료됐다. */
        DONE,
        /** 조치가 보류됐다. */
        ON_HOLD,
        /** 조치가 반려됐다. */
        REJECTED,
        /** 조치가 철회됐다. */
        WITHDRAWN,
        /** 변동의 철회를 되돌려 조치가 되살아났다 (D2 AD-460). */
        RESTORED,
        /** 판에서 변동이 감지됐다 (D2 AD-560). 조치가 아니라 판의 알림이다. */
        CHANGE_DETECTED
    }

    /** 메일을 보냈는가. */
    public enum MailStatus {
        /** 보내지 않았다. 제품은 밖의 네트워크를 부르지 않는다: 보낼 내용만 남긴다. */
        NOT_SENT,
        /** 모의로 보냈다 (D2 AD-508): 보낸 것으로 적었을 뿐 실제로 나간 메일은 없다. 실제로 보냈다는 값은 없다. */
        MOCK_SENT
    }
}
