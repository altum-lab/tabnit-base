package com.altumlab.tabnit.common;

import java.util.Set;

/**
 * 사용자 계정. 비밀번호와 그 해시는 담지 않는다.
 *
 * @param loginId 아이디
 * @param roles 가진 역할. 하나 이상이고, 역할을 선언한 차례로 돈다 (D2 AD-486)
 */
public record UserAccount(String loginId, Set<Role> roles) {

    public UserAccount {
        roles = Role.canonical(roles);
    }
}
