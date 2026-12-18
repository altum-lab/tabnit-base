#!/usr/bin/env bash
# AI 기능 (30 기능 밖의 일곱째 묶음)의 합격 기준의 시험을 돌려 기능별 결과와 "몇 개 가운데 몇 개 통과"를 낸다
# (D4 3절 "일곱째 묶음의 합격 기준", D2 AD-621, 카드 N-05).
#
# 쓰는 법 (저장소의 맨 위에서):  bash verify/assist.sh
#
# 30 기능의 합격 기준 (bash verify/acceptance.sh)과도, 문서 통합의 것 (bash verify/documents.sh)과도 따로다: 그 통과 수는
# 이것으로 바뀌지 않는다. Docker 가 켜져 있어야 한다. Pack 의 questions/assist/ 에 있는 정답으로, 빈 PostgreSQL 과 모델 자리와
# AI 도우미를 켠 제품을 띄워 HTTP 로 묻는다. 모델은 실행기가 이 PC 안에 띄우는 흉내 낸 모델이다: 실제 모델을 부르지 않는다.
# 확인이 가리키면 기본 설정의 제품과 문서 통합까지 켠 제품도 띄운다. API 규격 (docs/api/openapi.yaml)의 AI 도우미의 화면과
# 정해진 물음 가운데 답을 받는 확인이 없는 것이 있으면 실패로 끝난다 (카드 N-12).
# 통과해야 하는 확인이 실패하거나, '아직 통과하지 않음'으로 표시한 확인이 통과하면 0 이 아닌 값으로 끝난다.
# 보고는 화면과 verify/build/assist-acceptance-report.txt 에 남는다.
set -euo pipefail

top="$(cd "$(dirname "$0")/.." && pwd)"

if ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
  echo "[실패] Docker 가 없거나 꺼져 있습니다. Docker Desktop 을 켠 뒤 다시 실행하세요. (bash tools/doctor.sh 로 확인)" >&2
  exit 1
fi

cd "$top/server"
exec ./gradlew :verify:assistAcceptance --console=plain --quiet
