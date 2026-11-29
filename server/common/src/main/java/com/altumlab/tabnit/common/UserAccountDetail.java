package com.altumlab.tabnit.common;

import java.time.Instant;
import java.util.Set;

/**
 * 관리자가 보는 계정 하나 (D2 AD-459). 비밀번호와 그 해시는 담지 않는다.
 *
 * @param active 쓰는 계정인가
 * @param mustChangePassword 다음에 로그인하면 비밀번호를 바꿔야 하는가
 * @param lockedUntil 로그인이 이때까지 막혀 있다. 막힌 적이 없거나 풀었으면 null. 이미 지난 때일 수 있다: 지금 막혀
 *        있는지는 읽는 쪽이 지금과 견준다 (이 모듈은 현재 시각을 읽지 않는다)
 * @param createdAt 만든 때
 */
public record UserAccountDetail(String loginId, Set<Role> roles, boolean active, boolean mustChangePassword, Instant lockedUntil,
        Instant createdAt) {

    public UserAccountDetail {
        roles = Role.canonical(roles);
    }
}
