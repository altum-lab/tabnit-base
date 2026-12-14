#!/usr/bin/env bash
# 개발 환경을 한 번에 띄운다: 앱(서버와 화면)과 PostgreSQL 을 컨테이너로 (SK-08).
#
# 쓰는 법 (저장소의 맨 위에서):
#   bash tools/up.sh                  이미지를 만들고 띄운다. 뜰 때까지 기다린다
#   bash tools/up.sh user 아이디 역할   사용자를 만든다. 역할은 DATA_MANAGER, RULE_MANAGER, FIELD_OFFICER, SYSTEM_OPERATOR
#                                     가운데 하나 이상을 쉼표로 이어 적는다. 모든 역할은 ALL 이다.
#   bash tools/up.sh unlock 아이디      로그인 막힘을 푼다.
#   bash tools/up.sh password 아이디    비밀번호를 바꾼다. 막힘도 함께 풀린다. 이미 로그인된 세션은 끝나지 않는다.
#                                     비밀번호는 환경 변수 TABNIT_NEW_USER_PASSWORD 로 넘긴다 (12자 이상)
#   bash tools/up.sh token 이름 권한    밖의 시스템 (예: MCP 로 붙는 에이전트)이 쓰는 토큰을 만든다. 값은 한 번만 나온다.
#                                     권한은 READ, EDITION_WRITE, ACTION_DECIDE, PACK_MANAGE, CHANGE_MANAGE, AUDIT_READ,
#                                     SENSITIVE_READ 가운데 하나 이상을 쉼표로 잇는다
#   bash tools/up.sh revoke-token 이름  토큰을 폐기한다
#   bash tools/up.sh logs             앱의 로그를 본다
#   bash tools/up.sh down             내린다. 데이터는 남는다
#   bash tools/up.sh destroy          내리고 데이터(데이터베이스의 볼륨)도 지운다
#
# 문서 통합과 모델 자리 (기본은 꺼짐)는 띄울 때 값을 줘서 켠다. 값은 띄울 때마다 준다 (주지 않으면 꺼진 채로 다시 뜬다):
#   TABNIT_DOCUMENTS_ENABLED=true bash tools/up.sh
# 실제 모델과 MCP 클라이언트에 붙여 보는 차례는 docs/documents-try-real.md 에 있다.
#
# 주소는 http://localhost:8088 이다. 포트를 바꾸려면 TABNIT_PORT 를 준다:  TABNIT_PORT=9000 bash tools/up.sh
# 이 PC 에서만 열린다. 다른 PC 나 서버에 설치하는 것은 이 명령의 일이 아니다 (E-07, E-09).
set -euo pipefail

top="$(cd "$(dirname "$0")/.." && pwd)"
env_file="$top/deploy/.env"
port="${TABNIT_PORT:-8088}"

if ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
  echo "[실패] Docker 가 없거나 꺼져 있습니다. Docker Desktop 을 켠 뒤 다시 실행하세요. (bash tools/doctor.sh 로 확인)" >&2
  exit 1
fi

compose() {
  docker compose -f "$top/deploy/compose.yaml" --env-file "$env_file" "$@"
}

# 비밀번호를 쓰지 않는 일(로그 보기, 내리기, 지우기)에 쓴다. 비밀번호 파일을 새로 만들지 않고,
# 파일이 없거나 잘못돼 있어도 된다. 구성 파일이 값을 요구하므로 쓰이지 않는 자리 채움 값을 넘긴다.
compose_without_password() {
  if [ -f "$env_file" ] && grep -Eq '^TABNIT_DB_PASSWORD=.{32,}$' "$env_file"; then
    compose "$@"
  else
    TABNIT_DB_PASSWORD="not-used-by-this-command" docker compose -f "$top/deploy/compose.yaml" "$@"
  fi
}

# 데이터베이스의 비밀번호는 처음 한 번 만들어 deploy/.env 에 둔다. git 에 올라가지 않는 파일이다 (D2 AD-278).
ensure_env() {
  if [ -f "$env_file" ]; then
    if ! grep -Eq '^TABNIT_DB_PASSWORD=.{32,}$' "$env_file"; then
      echo "[실패] deploy/.env 에 데이터베이스의 비밀번호가 없거나 잘못 적혀 있습니다." >&2
      echo "       데이터베이스는 처음 만든 비밀번호만 압니다. 그 값을 모르면 처음부터 다시 해야 합니다:" >&2
      echo "         bash tools/up.sh destroy   (이 개발 환경의 데이터를 지웁니다)" >&2
      echo "         rm deploy/.env && bash tools/up.sh" >&2
      exit 1
    fi
    return
  fi
  local password
  if command -v openssl >/dev/null 2>&1; then
    password="$(openssl rand -hex 24)"
  else
    password="$(head -c 24 /dev/urandom | od -An -tx1 | tr -d ' \n')"
  fi
  if [ "${#password}" -lt 32 ]; then
    echo "[실패] 데이터베이스의 비밀번호를 만들지 못했습니다. openssl 이 있는지 확인하세요." >&2
    exit 1
  fi
  (umask 077 && printf 'TABNIT_DB_PASSWORD=%s\n' "$password" > "$env_file")
  echo "데이터베이스의 비밀번호를 만들어 deploy/.env 에 두었습니다. 이 파일은 git 에 올리지 않습니다."
}

case "${1:-up}" in
  up)
    if ! command -v curl >/dev/null 2>&1; then
      echo "[실패] curl 이 없습니다. 앱이 떴는지 확인하는 데 씁니다. curl 을 설치한 뒤 다시 실행하세요." >&2
      exit 1
    fi
    ensure_env
    echo "1) 이미지를 만들고 띄웁니다. 처음에는 몇 분 걸립니다."
    TABNIT_PORT="$port" compose up -d --build
    echo "2) 앱이 뜰 때까지 기다립니다."
    for _ in $(seq 1 90); do
      if curl -fsS "http://localhost:$port/actuator/health" >/dev/null 2>&1; then
        echo "[확인] 떴습니다: http://localhost:$port"
        echo "       처음이면 사용자를 만드세요:"
        echo "         TABNIT_NEW_USER_PASSWORD='(12자 이상)' bash tools/up.sh user admin ALL"
        echo "       Pack 은 규칙 관리자의 역할이 있는 사용자로 로그인해 이름을 골라 적재합니다 (POST /api/v1/pack-loads). 저장소의 packs/ 가 붙어 있습니다."
        exit 0
      fi
      sleep 2
    done
    echo "[실패] 앱이 뜨지 않았습니다. bash tools/up.sh logs 로 원인을 확인하세요." >&2
    exit 1
    ;;
  user)
    if [ $# -ne 3 ]; then
      echo "쓰는 법: TABNIT_NEW_USER_PASSWORD='(12자 이상)' bash tools/up.sh user 아이디 역할 (DATA_MANAGER, RULE_MANAGER, FIELD_OFFICER, SYSTEM_OPERATOR 가운데 하나 이상을 쉼표로 잇거나 ALL)" >&2
      exit 2
    fi
    if [ -z "${TABNIT_NEW_USER_PASSWORD:-}" ]; then
      echo "[실패] 비밀번호가 없습니다. 환경 변수 TABNIT_NEW_USER_PASSWORD 에 넣어 다시 실행하세요. 명령의 인자로는 받지 않습니다." >&2
      exit 2
    fi
    ensure_env
    # 비밀번호는 이 셸의 환경 변수를 컨테이너에 그대로 넘긴다. 값이 명령이나 파일에 남지 않는다.
    compose run --rm -e TABNIT_NEW_USER_PASSWORD app \
      "--tabnit.create-user.login-id=$2" "--tabnit.create-user.role=$3"
    ;;
  unlock)
    if [ $# -ne 2 ]; then
      echo "쓰는 법: bash tools/up.sh unlock 아이디" >&2
      exit 2
    fi
    ensure_env
    # 데이터베이스에 붙어야 하므로 비밀번호 파일을 쓴다.
    compose run --rm app "--tabnit.unlock-user.login-id=$2"
    ;;
  password)
    if [ $# -ne 2 ]; then
      echo "쓰는 법: TABNIT_NEW_USER_PASSWORD='(12자 이상)' bash tools/up.sh password 아이디" >&2
      exit 2
    fi
    if [ -z "${TABNIT_NEW_USER_PASSWORD:-}" ]; then
      echo "[실패] 새 비밀번호가 없습니다. 환경 변수 TABNIT_NEW_USER_PASSWORD 에 넣어 다시 실행하세요. 명령의 인자로는 받지 않습니다." >&2
      exit 2
    fi
    ensure_env
    # 비밀번호는 이 셸의 환경 변수를 컨테이너에 그대로 넘긴다. 값이 명령이나 파일에 남지 않는다.
    compose run --rm -e TABNIT_NEW_USER_PASSWORD app "--tabnit.change-password.login-id=$2"
    ;;
  token)
    if [ $# -ne 3 ]; then
      echo "쓰는 법: bash tools/up.sh token 이름 권한 (READ, EDITION_WRITE, ACTION_DECIDE, PACK_MANAGE, CHANGE_MANAGE, AUDIT_READ, SENSITIVE_READ 가운데 하나 이상을 쉼표로 잇는다)" >&2
      exit 2
    fi
    ensure_env
    # 값은 서버가 만들어 화면에 한 번만 낸다 ("토큰의 값" 아래의 tbn_ 로 시작하는 줄): 파일에 적지 않는다.
    compose run --rm app "--tabnit.create-token.name=$2" "--tabnit.create-token.permissions=$3"
    ;;
  revoke-token)
    if [ $# -ne 2 ]; then
      echo "쓰는 법: bash tools/up.sh revoke-token 이름" >&2
      exit 2
    fi
    ensure_env
    compose run --rm app "--tabnit.revoke-token.name=$2"
    ;;
  logs)
    compose_without_password logs --tail 200 app
    ;;
  down)
    compose_without_password down
    echo "[확인] 내렸습니다. 데이터는 남아 있습니다."
    ;;
  destroy)
    compose_without_password down --volumes
    echo "[확인] 내리고 데이터를 지웠습니다. 데이터베이스의 비밀번호 파일(deploy/.env)이 있으면 그대로 남아 있습니다."
    ;;
  *)
    echo "모르는 명령입니다: $1. 쓰는 법은 이 파일의 맨 위에 있습니다." >&2
    exit 2
    ;;
esac
