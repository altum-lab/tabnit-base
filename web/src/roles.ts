import type { components } from "./api/schema";
import type { Session } from "./api/client";

// 역할과 권한 (카드 E-29, D2 AD-470, AD-486). 누가 무엇을 할 수 있는지는 서버가 정한다: 화면은 서버가 준 권한
// (내 정보의 permissions)으로 메뉴와 단추를 가릴 뿐이다. 가리는 것은 편의다: 서버가 권한이 없는 요청을 거부한다.

export type Role = components["schemas"]["Role"];
export type Permission = components["schemas"]["Permission"];

// 역할의 차례는 서버의 것과 같다.
export const ROLES: Role[] = ["DATA_MANAGER", "RULE_MANAGER", "FIELD_OFFICER", "SYSTEM_OPERATOR"];

export const ROLE_LABEL: Record<Role, string> = {
  DATA_MANAGER: "데이터 관리자",
  RULE_MANAGER: "규칙 관리자",
  FIELD_OFFICER: "현업 담당자",
  SYSTEM_OPERATOR: "시스템 운영자",
};

// 역할마다 하는 일을 한 줄로. 사용자 관리 화면이 고를 때 보인다.
export const ROLE_HINT: Record<Role, string> = {
  DATA_MANAGER: "판을 올린다",
  RULE_MANAGER: "Pack 을 적재하고 검증 질문을 돌린다",
  FIELD_OFFICER: "조치를 결정한다",
  SYSTEM_OPERATOR: "사용자를 관리하고, 감사 기록을 보고, 변동을 다시 처리하거나 철회한다",
};

export function roleLabels(roles: Role[]): string {
  return roles.map((role) => ROLE_LABEL[role] ?? role).join(", ");
}

export function can(session: Session | null | undefined, permission: Permission): boolean {
  return session?.permissions.includes(permission) ?? false;
}
