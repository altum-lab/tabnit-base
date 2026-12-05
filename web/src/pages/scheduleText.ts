import type { Source } from "../api/client";

// 소스의 예약을 한 줄로 적는다 (카드 C-26, C-36, D2 AD-561). 값은 서버가 준 그대로다: 다음에 언제 도는지를 화면이 계산하지 않는다.

export const WEEKDAYS = ["월요일", "화요일", "수요일", "목요일", "금요일", "토요일", "일요일"];

function two(value: number | null): string {
  return String(value ?? 0).padStart(2, "0");
}

// 예약이 없으면 null.
export function scheduleText(source: Source): string | null {
  switch (source.scheduleKind) {
    case "INTERVAL":
      return `${source.scheduleMinutes}분마다`;
    case "HOURLY":
      return source.scheduleMinute === 0 ? "매시 정각" : `매시 ${source.scheduleMinute}분`;
    case "DAILY":
      return `매일 ${two(source.scheduleHour)}:${two(source.scheduleMinute)}`;
    case "WEEKLY":
      return `매주 ${WEEKDAYS[(source.scheduleWeekday ?? 1) - 1]} ${two(source.scheduleHour)}:${two(source.scheduleMinute)}`;
    default:
      return null;
  }
}
