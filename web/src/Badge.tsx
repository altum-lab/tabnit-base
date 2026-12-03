import type { ReactNode } from "react";

// 상태의 배지 (카드 D-27). 표의 칸에 든 상태의 말에 색을 입힌다: 글자는 그대로이고 색은 덧붙인 것이다.
// 색만으로 뜻을 전하지 않는다 (말이 늘 함께 있다). 모양은 styles.css 의 .badge 다.
//
// 어느 값이 어느 색인지는 여기 한 곳에 둔다. 표에 없는 값은 색 없는 배지가 된다.
export type Tone = "ok" | "warn" | "hot" | "accent" | "neutral";

const TONES: Record<string, Tone> = {
  // 조치의 상태
  PENDING: "warn",
  CONFIRMED: "accent",
  DONE: "ok",
  ON_HOLD: "neutral",
  REJECTED: "hot",
  WITHDRAWN: "neutral",
  // 변동의 종류
  ADDED: "ok",
  CHANGED: "accent",
  REMOVED: "hot",
  // 변동의 처리 상태
  PROCESSED: "ok",
  FAILED: "hot",
  // 감사 기록의 결과 (실패는 위와 같다)
  STARTED: "neutral",
  SUCCESS: "ok",
  DENIED: "hot",
  // 알림의 종류 (조치의 상태와 같은 이름은 위와 같다)
  ASSIGNED: "accent",
  UNASSIGNED: "neutral",
  // Pack 의 적재
  LOADED: "accent",
  // 제약의 위반의 무게
  VIOLATION: "hot",
  WARNING: "warn",
  INFO: "neutral",
};

export function Badge({ value, tone, children }: { value?: string; tone?: Tone; children: ReactNode }) {
  return (
    <span className="badge" data-tone={tone ?? (value ? TONES[value] : undefined) ?? "neutral"}>
      {children}
    </span>
  );
}
