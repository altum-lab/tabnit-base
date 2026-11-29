package com.altumlab.tabnit.rules;

import java.util.List;

/**
 * 수신함의 한 쪽 (D2 AD-455).
 *
 * @param items 그 쪽의 알림. 가장 최근 것부터다
 * @param total 거른 알림의 전체 수. 나누기 전의 수다
 * @param unread 그 사람의 안 읽은 알림의 수. 거르는 것과 무관하다
 */
public record NotificationPage(List<ActionNotification> items, int total, int unread) {
    public NotificationPage {
        items = List.copyOf(items);
    }
}
