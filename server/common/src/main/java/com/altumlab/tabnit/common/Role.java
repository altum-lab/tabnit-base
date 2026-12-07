package com.altumlab.tabnit.common;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * 역할: 권한의 묶음 (D7 2절 "역할과 권한", D2 AD-470, AD-486). 처음 들어 있는 묶음 넷이다.
 *
 * <p>한 사람이 역할을 여럿 가질 수 있다. 할 수 있는 일은 가진 역할들의 권한의 합이다. 역할은 층으로 쌓이지 않는다
 * (AD-270 을 대신한다): 어느 역할도 다른 역할의 일을 모두 하지 않는다.
 */
public enum Role {

    /** 데이터 관리자. 판을 올린다. */
    DATA_MANAGER(Permission.READ, Permission.EDITION_WRITE, Permission.SENSITIVE_READ),

    /** 규칙 관리자. Pack 을 적재하고 검증 질문을 돌린다. */
    RULE_MANAGER(Permission.READ, Permission.PACK_MANAGE, Permission.SENSITIVE_READ),

    /** 현업 담당자. 조치를 결정한다. */
    FIELD_OFFICER(Permission.READ, Permission.ACTION_DECIDE, Permission.SENSITIVE_READ),

    /** 시스템 운영자. 사용자를 관리하고, 감사 기록을 보고, 변동을 다시 처리하거나 철회한다. */
    SYSTEM_OPERATOR(Permission.READ, Permission.USER_MANAGE, Permission.AUDIT_READ, Permission.CHANGE_MANAGE, Permission.SYSTEM,
            Permission.SENSITIVE_READ);

    /** 모든 역할. 설치할 때 만드는 첫 사용자가 갖는다. */
    public static final Set<Role> ALL = Collections.unmodifiableSet(EnumSet.allOf(Role.class));

    private final Set<Permission> permissions;

    Role(Permission first, Permission... rest) {
        this.permissions = Collections.unmodifiableSet(EnumSet.of(first, rest));
    }

    /** 이 역할의 권한. 권한을 선언한 차례로 돈다. */
    public Set<Permission> permissions() {
        return this.permissions;
    }

    /** 그 역할들의 권한의 합. 권한을 선언한 차례로 돈다. */
    public static Set<Permission> permissionsOf(Collection<Role> roles) {
        EnumSet<Permission> all = EnumSet.noneOf(Permission.class);
        for (Role role : roles) {
            all.addAll(role.permissions);
        }
        return Collections.unmodifiableSet(all);
    }

    /** 그 권한을 가진 역할. 역할을 선언한 차례로 돈다. */
    public static Set<Role> holding(Permission permission) {
        EnumSet<Role> holders = EnumSet.noneOf(Role.class);
        for (Role role : values()) {
            if (role.permissions.contains(permission)) {
                holders.add(role);
            }
        }
        return Collections.unmodifiableSet(holders);
    }

    /** 역할의 모음을 역할을 선언한 차례로 도는 바뀌지 않는 모음으로 만든다. 비어 있으면 받지 않는다. */
    static Set<Role> canonical(Collection<Role> roles) {
        if (roles == null || roles.isEmpty()) {
            throw new IllegalArgumentException("역할은 하나 이상 있어야 합니다");
        }
        return Collections.unmodifiableSet(EnumSet.copyOf(roles));
    }
}
