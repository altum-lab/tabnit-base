package com.altumlab.tabnit.common;

import java.time.Instant;
import java.util.Set;

/**
 * 밖의 시스템이 쓰는 토큰 하나 (D5 7절 api_token, D2 AD-488). 값은 담지 않는다.
 *
 * @param name 이름. 감사 기록에 "token:이름"으로 남는다
 * @param permissions 가진 권한. 권한을 선언한 차례로 돈다. 하나 이상
 * @param createdBy 만든 사람의 아이디. 서버의 명령으로 만들었으면 null
 * @param expiresAt 이때부터 쓰지 못한다 (그 때는 제외). 없으면 null
 * @param revokedAt 폐기한 때. 폐기하지 않았으면 null
 */
public record ApiToken(String name, Set<Permission> permissions, Instant createdAt, String createdBy, Instant expiresAt,
        Instant revokedAt) {

    /** 감사 기록과 이력에 적는 이름의 앞 글자. 사용자의 아이디에는 쌍점을 쓸 수 없으므로 사용자와 겹치지 않는다. */
    public static final String ACTOR_PREFIX = "token:";

    /** 감사 기록과 이력에 "누가"로 적는 이름. */
    public String actor() {
        return ACTOR_PREFIX + this.name;
    }

    /** 그 때에 쓸 수 있는가: 폐기하지 않았고 만료일 전이다. */
    public boolean usableAt(Instant now) {
        return this.revokedAt == null && (this.expiresAt == null || now.isBefore(this.expiresAt));
    }
}
