#!/usr/bin/env bash
# 고정한 회귀 질문을 돌려, 엔진의 답이 고정할 때와 달라졌는지 본다 (D4 3절 "회귀 질문", 카드 N-08).
#
# 쓰는 법 (저장소의 맨 위에서):  bash verify/regression.sh
#
# Docker 가 켜져 있어야 한다. Pack 의 questions/regression/ 에 고정해 둔 질문을, 빈 PostgreSQL 과 제품을 띄워 HTTP 로 두 번
# 묻는다. 달라진 것이 있거나 두 번의 결과가 다르면 앞뒤의 답을 보이고 0 이 아닌 값으로 끝난다. 스스로 기준을 바꾸지 않는다.
# 검증 질문 (bash verify/run.sh)과 따로다: 읽는 폴더도 세는 수도 따로다. AI 모델을 부르지 않는다.
# 보고는 화면과 verify/build/regression-report.txt 에 남는다.
set -euo pipefail

top="$(cd "$(dirname "$0")/.." && pwd)"

if ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
  echo "[실패] Docker 가 없거나 꺼져 있습니다. Docker Desktop 을 켠 뒤 다시 실행하세요. (bash tools/doctor.sh 로 확인)" >&2
  exit 1
fi

cd "$top/server"
exec ./gradlew :verify:regression --console=plain --quiet
