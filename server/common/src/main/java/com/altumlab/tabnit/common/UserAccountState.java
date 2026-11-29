package com.altumlab.tabnit.common;

import java.util.Set;

/**
 * 계정의 지금 상태 (D2 AD-459). 로그인해 있는 사람의 요청마다 이것을 다시 읽어, 그 사이에 바뀐 것을 바로 적용한다.
 *
 * @param active 쓰는 계정인가. 쓰지 않음으로 바꾼 계정은 로그인하지 못한다
 * @param mustChangePassword 다음에 로그인하면 비밀번호를 바꿔야 하는가 (관리자가 정해 준 임시 비밀번호다)
 * @param sessionEpoch 로그인의 세대. 역할, 비밀번호, 쓰는지가 바뀔 때마다 하나 오른다: 그 전에 열린 로그인은 끝난다
 */
public record UserAccountState(String loginId, Set<Role> roles, boolean active, boolean mustChangePassword, int sessionEpoch) {

    public UserAccountState {
        roles = Role.canonical(roles);
    }
}
