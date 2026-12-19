#!/usr/bin/env bash
# AI 도우미를 실제 모델로 돌려 본다 (D4 3절 "실제 모델로 돌려 보기", D2 AD-637, 카드 N-14).
#
# 쓰는 법 (저장소의 맨 위에서):  bash verify/assist-trial.sh <Pack 의 폴더 이름>
#
# 합격 기준이 아니다: 통과와 실패가 없고 CI 에서 돌지 않는다 (모델의 글은 모델마다, 때마다 다르다). 모델을 고를 때와 대조·지침을
# 다듬을 때 쓴다. 정답과 견주는 것은 bash verify/assist.sh (흉내 낸 모델)가 한다.
#
# Docker 가 켜져 있어야 한다. AI 모델의 주소와 이름을 환경 변수로 준다 (제품의 설치 설정과 같은 이름이다):
#   TABNIT_MODEL_BASE_URL     OpenAI 규격의 주소 (예: http://localhost:11434/v1)
#   TABNIT_MODEL_CHAT_MODEL   대화의 모델의 이름
#   TABNIT_MODEL_API_KEY      접속 키 (필요한 모델 서버만. 파일에 적지 않는다)
#   TABNIT_MODEL_TIMEOUT      모델을 한 번 부르는 한도 (기본 180s)
#   TABNIT_ASSISTANT_TIMEOUT  물음 하나의 한도 (기본 8m)
# 빈 PostgreSQL 과 제품을 따로 띄우고 (개발 환경을 건드리지 않는다), Pack 의 questions/assist/trial.yaml 이 가리킨 시나리오의
# 판을 넣은 뒤 그 파일의 물음을 차례로 묻는다. **Pack 의 자료와 물음이 그 모델 서버로 나간다**: 저장소의 Pack 은 지어낸
# 자료다. 밖의 모델 서버에 고객의 자료를 넣은 Pack 을 돌리지 않는다.
# 보고는 화면과 verify/build/assist-trial-<Pack>-<모델>.txt 에 남는다: 물음마다 걸린 시간, 읽은 도구, 설명이 실렸는가,
# 대조에서 걸린 값, 설명의 글.
set -euo pipefail

top="$(cd "$(dirname "$0")/.." && pwd)"

if [ $# -ne 1 ]; then
  echo "쓰는 법: bash verify/assist-trial.sh <Pack 의 폴더 이름>" >&2
  exit 2
fi

if [ -z "${TABNIT_MODEL_BASE_URL:-}" ] || [ -z "${TABNIT_MODEL_CHAT_MODEL:-}" ]; then
  echo "[실패] 모델의 주소와 이름이 없습니다. 환경 변수 TABNIT_MODEL_BASE_URL 과 TABNIT_MODEL_CHAT_MODEL 을 주세요." >&2
  echo "       예: TABNIT_MODEL_BASE_URL=http://localhost:11434/v1 TABNIT_MODEL_CHAT_MODEL=모델이름 bash verify/assist-trial.sh $1" >&2
  exit 2
fi

if ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
  echo "[실패] Docker 가 없거나 꺼져 있습니다. Docker Desktop 을 켠 뒤 다시 실행하세요. (bash tools/doctor.sh 로 확인)" >&2
  exit 1
fi

cd "$top/server"
exec ./gradlew :verify:assistTrial -Ppack="$1" --console=plain --quiet
