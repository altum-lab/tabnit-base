#!/usr/bin/env bash
# AI 모델이 고른 물음에 엔진의 답을 붙여 회귀 질문의 후보를 만든다 (D4 3절 "회귀 질문", 카드 N-08).
#
# 쓰는 법 (저장소의 맨 위에서):  bash verify/regression-make.sh <Pack 의 폴더 이름> [시나리오마다 청할 수, 기본 30]
#
# Docker 가 켜져 있어야 한다. AI 모델의 주소와 이름을 환경 변수로 준다 (제품의 설치 설정과 같은 이름이다):
#   TABNIT_MODEL_BASE_URL    OpenAI 규격의 주소 (예: http://모델서버:8000/v1)
#   TABNIT_MODEL_CHAT_MODEL  대화의 모델의 이름
#   TABNIT_MODEL_API_KEY     접속 키 (필요한 모델 서버만. 파일에 적지 않는다)
#   TABNIT_MODEL_TIMEOUT     답을 기다리는 한도 (기본 60s)
# 모델에 보내는 것은 유형의 이름, 입력의 키, 날짜, 단계의 번호, 항목의 키뿐이다. 속성의 값과 관계는 보내지 않는다.
# 종류는 실행기가 정해 하나씩 청하고 (모델을 종류마다 한 번 부른다) 모델은 그 대상만 고른다: 답은 엔진이 낸다. 자료에 없는 것을 고르면 버리고 그 수를 알린다.
#
# 후보는 verify/build/regression-candidates/<Pack>/ 에 쓴다. Pack 은 건드리지 않는다. 후보를 훑어보고 두지 않을 질문의
# 항목을 지운 뒤 bash verify/regression-fix.sh <Pack> 으로 고정한다.
set -euo pipefail

top="$(cd "$(dirname "$0")/.." && pwd)"

if [ $# -lt 1 ] || [ $# -gt 2 ]; then
  echo "쓰는 법: bash verify/regression-make.sh <Pack 의 폴더 이름> [시나리오마다 청할 수]" >&2
  exit 2
fi

if ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
  echo "[실패] Docker 가 없거나 꺼져 있습니다. Docker Desktop 을 켠 뒤 다시 실행하세요. (bash tools/doctor.sh 로 확인)" >&2
  exit 1
fi

cd "$top/server"
exec ./gradlew :verify:regressionMake "-Ppack=$1" "-Pcount=${2:-30}" --console=plain --quiet
