#!/usr/bin/env bash
# 문서 통합 (30 기능 밖의 여섯째 묶음)의 합격 기준의 시험을 돌려 기능별 결과와 "몇 개 가운데 몇 개 통과"를 낸다
# (D4 3절 "여섯째 묶음의 합격 기준", D2 AD-599, 카드 M-10).
#
# 쓰는 법 (저장소의 맨 위에서):  bash verify/documents.sh
#
# 30 기능의 합격 기준 (bash verify/acceptance.sh)과 따로다: 그 통과 수는 이것으로 바뀌지 않는다.
# Docker 가 켜져 있어야 한다. Pack 의 questions/documents/ 에 있는 정답으로, 빈 PostgreSQL 과 문서 통합을 켠 제품을 띄워
# HTTP 로 묻는다. 통과해야 하는 확인이 실패하거나, '아직 통과하지 않음'으로 표시한 확인이 통과하면 0 이 아닌 값으로 끝난다.
# 보고는 화면과 verify/build/documents-acceptance-report.txt 에 남는다.
set -euo pipefail

top="$(cd "$(dirname "$0")/.." && pwd)"

if ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
  echo "[실패] Docker 가 없거나 꺼져 있습니다. Docker Desktop 을 켠 뒤 다시 실행하세요. (bash tools/doctor.sh 로 확인)" >&2
  exit 1
fi

cd "$top/server"
exec ./gradlew :verify:documentsAcceptance --console=plain --quiet
