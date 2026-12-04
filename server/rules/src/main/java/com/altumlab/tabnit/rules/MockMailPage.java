package com.altumlab.tabnit.rules;

import java.util.List;

/**
 * 모의 발송함의 한 쪽 (D2 AD-508).
 *
 * @param items 그 쪽의 모의 발송. 가장 최근에 보낸 것부터다
 * @param total 모의 발송의 전체 수. 나누기 전의 수다
 */
public record MockMailPage(List<ActionNotification> items, int total) {
    public MockMailPage {
        items = List.copyOf(items);
    }
}
