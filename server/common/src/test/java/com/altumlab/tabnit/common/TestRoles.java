package com.altumlab.tabnit.common;

import com.altumlab.tabnit.common.Role;
import java.util.Set;

/**
 * 시험이 쓰는 역할의 묶음 (E-29, D2 AD-486). 역할을 권한의 묶음으로 바꾸기 전의 두 역할에 해당하는 것이다:
 * 그때의 시험이 본 것 (관리자는 모든 일, 담당자는 보고 올리고 결정한다)을 그대로 본다.
 */
final class TestRoles {

    /** 모든 역할. 앞의 관리자가 하던 일을 모두 한다. */
    static final Set<Role> ADMIN = Role.ALL;

    /** 현업 담당자와 데이터 관리자. 앞의 담당자가 하던 일 (보기, 판 올리기, 조치 결정)을 한다. */
    static final Set<Role> OFFICER = Set.of(Role.FIELD_OFFICER, Role.DATA_MANAGER);

    static final String[] ADMIN_NAMES = { "DATA_MANAGER", "RULE_MANAGER", "FIELD_OFFICER", "SYSTEM_OPERATOR" };

    static final String[] OFFICER_NAMES = { "FIELD_OFFICER", "DATA_MANAGER" };

    private TestRoles() {
    }
}
