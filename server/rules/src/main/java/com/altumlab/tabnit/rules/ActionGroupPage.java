package com.altumlab.tabnit.rules;

import java.util.List;

/**
 * 나눠 준 묶음의 한 쪽 (D2 AD-457).
 *
 * @param groups 이 쪽의 묶음. 가장 이른 기한, 우선순위, 규칙 번호, 변동 이벤트의 식별자 순이다
 * @param total 나누기 전의 묶음의 수
 */
public record ActionGroupPage(List<ActionGroup> groups, int total) {

    public ActionGroupPage {
        groups = List.copyOf(groups);
    }
}
