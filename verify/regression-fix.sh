#!/usr/bin/env bash
# 회귀 질문의 후보를 기준으로 고정하거나, 고정해 둔 기준을 엔진의 지금의 답으로 다시 적는다 (D4 3절 "회귀 질문", 카드 N-08).
#
# 쓰는 법 (저장소의 맨 위에서):
#   bash verify/regression-fix.sh <Pack 의 폴더 이름>            후보 (verify/build/regression-candidates/<Pack>/)를 고정한다
#   bash verify/regression-fix.sh <Pack 의 폴더 이름> --again    고정해 둔 질문의 기준을 다시 적는다
#
# Docker 가 켜져 있어야 한다. 기준은 늘 엔진에게 다시 물어 받는다 (후보의 expect 를 손으로 고쳐도 기준이 되지 않는다).
# 두 번 물어 답이 같은 것만 적는다. 고정한 것은 Pack 의 questions/regression/ 에 질문 파일과 같은 이름으로 쓴다.
# 다시 고정하면 기준이 바뀐 질문의 번호를 알린다: 바뀐 파일을 변경 검토에서 보고 올린다. AI 모델을 부르지 않는다.
set -euo pipefail

top="$(cd "$(dirname "$0")/.." && pwd)"

again=false
if [ $# -eq 2 ] && [ "$2" = "--again" ]; then
  again=true
elif [ $# -ne 1 ]; then
  echo "쓰는 법: bash verify/regression-fix.sh <Pack 의 폴더 이름> [--again]" >&2
  exit 2
fi

if ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
  echo "[실패] Docker 가 없거나 꺼져 있습니다. Docker Desktop 을 켠 뒤 다시 실행하세요. (bash tools/doctor.sh 로 확인)" >&2
  exit 1
fi

cd "$top/server"
exec ./gradlew :verify:regressionFix "-Ppack=$1" "-Pagain=$again" --console=plain --quiet
