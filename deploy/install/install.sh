#!/usr/bin/env bash
# Tabnit Base 를 이 서버에 설치해 띄운다: 앱(서버와 화면)과 PostgreSQL, 컨테이너 둘 (E-07, v0).
#
# 이 파일은 배포 폴더에 들어 있다 (만드는 법: 저장소에서 bash tools/package.sh). 배포 폴더를 통째로 서버에 복사한 뒤
# 그 폴더에서 부른다. 인터넷이 없어도 된다: 이미지는 폴더의 images/ 에 들어 있다. Docker 가 있어야 한다.
#
# 쓰는 법 (배포 폴더에서):
#   bash install.sh                       설치하고 띄운다. 다시 불러도 된다 (있는 것은 그대로 쓴다)
#   bash install.sh user 아이디 역할        사용자를 만든다. 역할은 DATA_MANAGER, RULE_MANAGER, FIELD_OFFICER, SYSTEM_OPERATOR
#                                         가운데 하나 이상을 쉼표로 이어 적는다. 모든 역할은 ALL 이다 (처음의 사용자)
#   bash install.sh test-users            시험 계정 넷을 만든다: 역할마다 하나 (gs-data-manager, gs-rule-manager,
#                                         gs-field-officer, gs-system-operator). 넷의 비밀번호는 같은 환경 변수의 값이다
#   bash install.sh unlock 아이디           로그인 막힘을 푼다
#   bash install.sh password 아이디         비밀번호를 바꾼다
#                                         비밀번호는 환경 변수 TABNIT_NEW_USER_PASSWORD 로 넘긴다 (12자 이상)
#                                         명령 줄에 값을 적으면 셸의 기록에 남는다. 남기지 않으려면 먼저
#                                           read -rs TABNIT_NEW_USER_PASSWORD; export TABNIT_NEW_USER_PASSWORD
#                                         로 넣은 뒤 부른다
#   bash install.sh token 이름 권한 [만료일]  밖의 시스템이 쓰는 토큰을 만든다. 권한은 READ, EDITION_WRITE, ACTION_DECIDE,
#                                         PACK_MANAGE, CHANGE_MANAGE, AUDIT_READ, SENSITIVE_READ 가운데 하나 이상을 쉼표로 이어 적는다
#                                         (읽기만 하는 토큰은 READ). 만료일은 2027-01-01T00:00:00Z 처럼 적는다 (없어도 된다)
#                                         토큰의 값은 화면에 한 번만 나온다. 다시 볼 수 없다: 안전한 곳에 둔다
#   bash install.sh revoke-token 이름       토큰을 폐기한다. 그때부터 그 토큰은 쓰지 못한다
#   bash install.sh backup [파일]          데이터를 파일로 백업한다. 파일을 주지 않으면 이 폴더의 backups/ 에 만든다
#                                         백업하는 동안 앱을 잠깐 내린다 (센 행의 수와 뜬 파일이 어긋나지 않게)
#   bash install.sh restore 파일           백업 파일로 되돌린다. 지금의 데이터는 모두 그 파일의 것으로 바뀐다
#                                         따로 만든 데이터베이스에 넣어 표마다 행의 수를 백업할 때와 견준 뒤에 바꾼다:
#                                         다르면 복원하지 않고 지금의 데이터가 남는다
#                                         묻지 않고 하려면 환경 변수 TABNIT_RESTORE_CONFIRM=yes 를 준다
#   bash install.sh restore-originals 파일  백업 파일의 곁의 원문의 묶음 (.originals.tar)만 원문 폴더에 다시 푼다
#                                         (문서 통합을 켠 설치에서, 복원할 때 원문을 풀지 못했을 때 쓴다. 데이터는 건드리지 않는다)
#   bash install.sh logs                  앱의 로그를 본다
#   bash install.sh down                  내린다. 데이터는 남는다
#
# 설치할 때 정하는 것 (환경 변수로 준다. 처음 설치할 때 .env 에 적히고, 그 뒤로는 다시 주어도 .env 의 값을 쓴다):
#   TABNIT_HOST       사람들이 접속할 이 서버의 이름이나 주소. 자체 서명 인증서에 적힌다. 없으면 이 서버의 이름
#   TABNIT_PORT       여는 포트. 없으면 8443
#   TABNIT_TIME_ZONE  조회 시점이 없을 때의 "오늘"을 정하는 시간대. 없으면 Asia/Seoul
#
# Pack 의 서명 (D2 AD-490): 설치한 뒤 이 폴더의 .env 에 아래 두 줄을 직접 더하고 bash install.sh 로 다시 띄운다
# (.env 의 다른 줄은 고치지 않는다). 이 둘은 환경 변수로 주어도 쓰지 않는다: .env 에 적은 것만 쓴다.
#   TABNIT_PACK_SIGNATURE_PUBLIC_KEYS  Pack 을 만든 곳의 공개 열쇠 (ECDSA P-256). PEM 의 머리와 꼬리를 뺀 base64 를 한 줄로
#                                      적는다. 여럿이면 쉼표로 나눈다. 없으면 서명한 Pack 을 받지 않는다
#   TABNIT_PACK_SIGNATURE_REQUIRED     true 면 서명이 없는 Pack 을 거부한다. 없으면 받는다. 운영에서는 true 를 권한다
#   열쇠가 틀렸거나 열쇠 없이 true 로 하면 앱이 뜨지 않는다 (bash install.sh logs 에 까닭이 나온다).
#
# 설치한 뒤에 정하는 그 밖의 설정: 위의 둘과 같이 .env 에 직접 더하고 다시 띄운다. 환경 변수로 주어도 쓰지 않는다.
#   TABNIT_FEED_SIGNATURE_PUBLIC_KEYS  변동 피드를 보내는 쪽의 공개 열쇠 (D2 AD-497). 적는 법은 Pack 의 열쇠와 같고 그 열쇠와
#                                      따로다. 없으면 변동 피드를 받지 않는다. 열쇠가 틀렸으면 앱이 뜨지 않는다
#   TABNIT_PACK_LOAD_APPROVAL_REQUIRED true 면 Pack 을 올린 사람과 다른 사람이 승인해야 적재된다 (D2 AD-498). 없으면 바로
#                                      적재된다. 켜려면 Pack 관리 권한이 있는 사용자가 둘 이상 있어야 한다
#   TABNIT_SOURCES_SCHEDULE_TICK       예약한 수집을 보는 주기 (D2 AD-499). 30s, 1m 의 꼴이다. 없으면 30초. 0 이면 예약이
#                                      돌지 않는다
#   TABNIT_MAIL_MOCK_DELIVERY          true 면 알림마다 메일을 모의로 보낸 것으로 적는다 (D2 AD-508). 실제 메일 서버로
#                                      보내는 것은 없다. 없으면 보내지 않았다고 적는다
#
# HTTPS: 앱이 직접 HTTPS 로 연다 (D2 AD-363).
#   - 인증서가 있으면 이 폴더의 tls/cert.pem (인증서, 사슬 포함)과 tls/key.pem (개인 키, 암호 없음)으로 둔 뒤 설치한다.
#   - 없으면 이 스크립트가 자체 서명 인증서를 만든다. 브라우저가 경고를 띄운다: 시험과 시연에 쓴다.
#
# 비밀번호: 데이터베이스의 비밀번호는 처음 한 번 무작위로 만들어 이 폴더의 .env 에 둔다 (이 사용자만 읽는다).
# 이 파일을 지우면 데이터베이스에 붙을 수 없다. 데이터는 Docker 의 볼륨(tabnit_db-data)에 있다.
#
# 소스의 비밀 값 (밖의 데이터베이스의 비밀번호, REST API 의 접속 키): 이 폴더의 source-secrets.env 에 한 줄에 하나씩 적고
# bash install.sh 로 다시 띄운다. 이 스크립트가 빈 파일을 만들어 둔다 (이 사용자만 읽는다). 적는 법은 그 파일의 머리말과
# 설치·운영 매뉴얼 7절에 있다. .env 에 적은 것은 앱에 닿지 않는다. 백업 파일에는 들어 있지 않다: 따로 옮긴다.
# 새 버전의 배포 폴더로 올릴 때는 앞서 설치한 폴더의 .env 를 (소스의 비밀 값을 적었으면 source-secrets.env 도, 받은 인증서를
# 썼다면 tls/ 도) 새 폴더로 복사한 뒤 부른다.
#
# 백업 (카드 E-13, D2 AD-434, AD-435): 백업 파일(.dump)과 그 곁의 .summary 파일(버전, 지문, 표마다 행의 수)이 한 벌이다. 둘을 함께 옮긴다.
# 백업 파일에는 사용자의 계정(비밀번호의 해시)과 감사 기록이 들어 있다: 이 사용자만 읽게 만든다. .env 와 인증서는 들어 있지 않다.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
env_file="$here/.env"

fail() {
  echo "[실패] $1" >&2
  exit 1
}

if ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
  fail "Docker 가 없거나 꺼져 있습니다. Docker 를 설치하고 켠 뒤 다시 실행하세요."
fi
if ! docker compose version >/dev/null 2>&1; then
  fail "docker compose 가 없습니다. Docker 의 compose 플러그인을 설치한 뒤 다시 실행하세요."
fi
[ -f "$here/VERSION" ] || fail "이 폴더에 VERSION 파일이 없습니다. 배포 폴더를 통째로 복사했는지 확인하세요."
version="$(tr -d ' \n\r' < "$here/VERSION")"

# 설치 구성의 값은 .env 의 것만 쓴다. 이 셸의 환경 변수에 같은 이름이 있으면 docker compose 가 그것을 먼저 쓰므로
# 지우고 부른다: 처음 설치한 뒤에 다른 값을 주고 다시 불러도, 띄우는 것과 이 스크립트가 확인하는 것이 어긋나지 않는다.
# 문서 통합 (30 기능 밖의 여섯째 묶음, D2 AD-592)을 켰는가: .env 에 TABNIT_DOCUMENTS_ENABLED=true 가 있을 때다. 기본은 꺼짐이다.
documents_enabled() {
  [ -f "$env_file" ] && [ "$(sed -n 's/^TABNIT_DOCUMENTS_ENABLED=//p' "$env_file" | head -n 1)" = "true" ]
}

compose() {
  # 문서 통합을 켠 설치에서만 그 구성을 겹친다 (원문을 둘 폴더와 켜는 설정). 꺼져 있으면 구성이 지금과 같다.
  local files=(-f "$here/compose.yaml")
  if documents_enabled; then
    files+=(-f "$here/compose.documents.yaml")
  fi
  env -u TABNIT_VERSION -u TABNIT_DB_PASSWORD -u TABNIT_TLS_MODE -u TABNIT_TLS_PASSWORD -u TABNIT_APP_ARGS \
    -u TABNIT_HOST -u TABNIT_PORT -u TABNIT_TIME_ZONE -u TABNIT_AUDIT_KEY \
    -u TABNIT_PACK_SIGNATURE_PUBLIC_KEYS -u TABNIT_PACK_SIGNATURE_REQUIRED \
    -u TABNIT_FEED_SIGNATURE_PUBLIC_KEYS -u TABNIT_PACK_LOAD_APPROVAL_REQUIRED -u TABNIT_SOURCES_SCHEDULE_TICK \
    -u TABNIT_MAIL_MOCK_DELIVERY -u TABNIT_BACKUPS_GID -u TABNIT_DOCUMENTS_ENABLED -u TABNIT_DOCUMENTS_VOLUME_DIR \
    -u TABNIT_MODEL_ENABLED -u TABNIT_MODEL_BASE_URL -u TABNIT_MODEL_CHAT_MODEL \
    -u TABNIT_MODEL_EMBEDDING_MODEL -u TABNIT_MODEL_TIMEOUT -u TABNIT_MODEL_ALLOW_SENSITIVE \
    -u TABNIT_DOCUMENTS_SUGGESTIONS_CHUNK_CHARS -u TABNIT_DOCUMENTS_SUGGESTIONS_MAX_CHARS -u TABNIT_MCP_ENABLED \
    -u TABNIT_ASSISTANT_ENABLED -u TABNIT_ASSISTANT_MAX_READS -u TABNIT_ASSISTANT_TIMEOUT -u TABNIT_ASSISTANT_LOG_UNVERIFIED \
    -u TABNIT_RELATION_SUGGESTIONS_MAX_ENTITIES_PER_END -u TABNIT_RELATION_SUGGESTIONS_CHUNK_CHARS \
    -u TABNIT_RELATION_SUGGESTIONS_MAX_CHARS -u TABNIT_RELATION_SUGGESTIONS_PASTED_MAX_CHARS \
    -u TABNIT_RELATION_SUGGESTIONS_MAX_PAIRS_PER_REPLY \
    docker compose --project-directory "$here" "${files[@]}" --env-file "$env_file" "$@"
}

# MCP 서버 (D2 AD-619)의 도구는 문서를 읽는 것이다: 문서 통합을 켜지 않고 MCP 서버만 열면 그 설정이 앱에 가지 않아 조용히
# 닫힌 채로 뜬다. 그렇게 두지 않고 멈춘다. (모델 자리는 문서 통합과 따로 켠다.)
if [ -f "$env_file" ] && [ "$(sed -n 's/^TABNIT_MCP_ENABLED=//p' "$env_file" | head -n 1)" = "true" ] \
    && ! documents_enabled; then
  fail ".env 에서 MCP 서버를 열었는데 (TABNIT_MCP_ENABLED=true) 문서 통합이 꺼져 있습니다. TABNIT_DOCUMENTS_ENABLED=true 를 함께 적거나 MCP 서버의 줄을 지우세요."
fi

# 소스의 비밀 값을 적는 파일. 설치 구성이 이 파일을 앱에 넘긴다: 없으면 docker compose 가 어느 명령도 돌리지 못하므로
# 없을 때마다 빈 것을 만든다. 있는 파일은 건드리지 않는다.
secrets_file="$here/source-secrets.env"
ensure_secrets_file() {
  [ -e "$secrets_file" ] && return 0
  (
    umask 077
    cat > "$secrets_file" <<'SECRETS'
# 소스의 비밀 값 (밖의 데이터베이스의 비밀번호, REST API 의 접속 키)을 여기에 적는다. 화면에는 그 이름만 적는다.
# 한 줄에 하나씩, 이름=값 으로 적는다. = 의 뒤에 적은 그대로가 값이다: 따옴표로 싸지 않는다 (싸면 따옴표도 값이 된다).
# 값의 $, #, 빈칸, 따옴표도 그대로 값이다. 줄의 맨 앞이 # 인 줄은 읽지 않는다.
#
#   TABNIT_SOURCE_SECRET_이름=값                 화면의 소스에 적은 "비밀 값의 이름"이 이름이다 (영어 대문자, 숫자, 밑줄)
#   TABNIT_SOURCE_SECRET_이름_TARGET=보낼 곳      그 값을 보낼 수 있는 곳. 반드시 함께 적는다
#                                               데이터베이스: postgresql://호스트:포트 (Oracle 은 oracle://호스트:포트)    REST API: https://호스트
#
#   TABNIT_MODEL_API_KEY=값            모델 자리를 켰고 모델의 주소가 접속 키를 받을 때만 적는다
#
# 적은 뒤 bash install.sh 로 다시 띄운다. 이 파일은 이 사용자만 읽게 둔다. 백업에 들어가지 않는다: 따로 옮긴다.
SECRETS
  ) || fail "소스의 비밀 값을 적는 파일을 만들지 못했습니다: $secrets_file. 이 폴더에 쓸 수 있는지 확인하세요."
}
ensure_secrets_file

# 백업 파일을 두는 폴더 (카드 E-36, D2 AD-564). 이 스크립트를 부르는 사람과 앱 (화면의 백업)이 함께 쓴다: 폴더와 파일을
# 이 사람의 묶음 (group)이 읽고 쓰게 하고, 앱의 프로세스에 그 묶음을 더한다 (compose.yaml 의 group_add). 그 밖의 사람은
# 읽지 못한다. 폴더가 없으면 설치 구성이 붙일 것이 없어 docker 가 관리자의 것으로 만들어 버린다: 그래서 늘 먼저 만든다.
backups_dir="$here/backups"
ensure_backups_dir() {
  (umask 007 && mkdir -p "$backups_dir") || fail "백업 파일을 둘 폴더를 만들지 못했습니다: $backups_dir. 이 폴더에 쓸 수 있는지 확인하세요."
  # 묶음을 물려주고 (새 파일이 폴더의 묶음을 갖는다) 묶음이 쓰게 한다. 앞서 뜬 백업도 앱이 읽을 수 있게 한다.
  # 관리자 (root)로 부르면 묶음이 관리자의 것이다: 그것을 앱에 주지 않는다. 폴더를 앱의 것으로 하고 앱만 쓰게 한다
  # (관리자는 권한과 무관하게 읽는다). 앱은 이미지에서 10001 번의 사용자로 돈다.
  if [ "$(id -u)" = "0" ]; then
    chown -R 10001:10001 "$backups_dir" 2>/dev/null || echo "   (주의) 백업 폴더의 주인을 앱으로 바꾸지 못했습니다: 화면의 백업이 이 폴더를 쓰지 못할 수 있습니다." >&2
  fi
  # 이 사람의 묶음이 이 사람만의 것이 아니면 (여럿이 함께 쓰는 묶음: users, staff 따위) 폴더를 묶음에 열지 않는다:
  # 같은 묶음의 다른 사람이 백업 (모든 자료)을 읽게 된다. 그때는 이 사람만 쓰게 두고 알린다. 알고 열려면
  # TABNIT_BACKUPS_SHARED_GROUP=yes 를 주고 다시 실행한다.
  if [ "$(id -u)" != "0" ] && [ "$(id -gn)" != "$(id -un)" ] && [ "${TABNIT_BACKUPS_SHARED_GROUP:-}" != "yes" ]; then
    chmod 700 "$backups_dir" 2>/dev/null || true
    echo "   (알림) 이 사용자의 묶음 ($(id -gn))이 이 사용자만의 것이 아니어서 백업 폴더를 묶음에 열지 않았습니다." >&2
    echo "          화면의 백업이 이 폴더를 쓰지 못할 수 있습니다 (그때는 bash install.sh backup 을 씁니다)." >&2
    echo "          이 설치만 쓰는 계정으로 설치하거나, 그 묶음을 믿으면 TABNIT_BACKUPS_SHARED_GROUP=yes bash install.sh 로 엽니다." >&2
    return 0
  fi
  chmod 2770 "$backups_dir" 2>/dev/null || echo "   (주의) 백업 폴더의 권한을 고치지 못했습니다: 화면의 백업이 이 폴더를 쓰지 못할 수 있습니다." >&2
  find "$backups_dir" -maxdepth 1 -type f \( -name '*.dump' -o -name '*.dump.summary' \) -exec chmod g+rw {} + 2>/dev/null || true
}
ensure_backups_dir

# 문서의 원문을 두는 폴더 (문서 통합을 켠 설치에서만. D2 AD-594, AD-606). 앱이 쓴다. 폴더가 없으면 설치 구성이 붙일 것이
# 없어 docker 가 관리자의 것으로 만들어 버리고 앱이 쓰지 못한다: 그래서 먼저 만든다. 꺼져 있으면 아무것도 하지 않는다.
documents_dir="$here/documents"
ensure_documents_dir() {
  documents_enabled || return 0
  [ -f "$here/compose.documents.yaml" ] \
    || fail ".env 에서 문서 통합을 켰는데 (TABNIT_DOCUMENTS_ENABLED=true) 이 폴더에 compose.documents.yaml 이 없습니다. 배포 폴더를 통째로 다시 복사하세요."
  (umask 007 && mkdir -p "$documents_dir") || fail "문서의 원문을 둘 폴더를 만들지 못했습니다: $documents_dir. 이 폴더에 쓸 수 있는지 확인하세요."
  # 관리자 (root)로 부르면 폴더를 앱의 것으로 한다 (앱은 이미지에서 10001 번의 사용자로 돈다).
  if [ "$(id -u)" = "0" ]; then
    chown 10001:10001 "$documents_dir" 2>/dev/null \
      || fail "문서의 원문을 둘 폴더의 주인을 앱으로 바꾸지 못했습니다: $documents_dir. 앱이 원문을 두지 못합니다."
    chmod 700 "$documents_dir" 2>/dev/null || true
    return 0
  fi
  # 그 밖에는 백업 폴더와 같이 이 사람의 묶음 (group)으로 앱과 함께 쓴다 (compose.yaml 의 group_add). 묶음이 이 사람만의
  # 것이 아니면 열지 않는다: 같은 묶음의 다른 사람이 원문을 읽게 된다. 백업 폴더와 달리 앱이 여기에 쓰지 못하면 문서를
  # 올릴 수 없으므로 멈추고 알린다.
  if [ "$(id -gn)" != "$(id -un)" ] && [ "${TABNIT_BACKUPS_SHARED_GROUP:-}" != "yes" ]; then
    # 띄우는 명령이 아니면 (로그 보기, 내리기 따위) 막지 않고 알리기만 한다.
    if [ "$command_name" != "install" ]; then
      echo "   (주의) 이 사용자의 묶음 ($(id -gn))이 이 사용자만의 것이 아니어서 문서의 원문 폴더를 앱과 함께 쓰도록 열지 않았습니다." >&2
      return 0
    fi
    fail "문서 통합을 켰는데 이 사용자의 묶음 ($(id -gn))이 이 사용자만의 것이 아니어서 원문 폴더를 앱과 함께 쓰지 못합니다. 이 설치만 쓰는 계정으로 실행하거나, 그 묶음을 믿으면 TABNIT_BACKUPS_SHARED_GROUP=yes bash install.sh 로 실행하세요."
  fi
  chmod 2770 "$documents_dir" 2>/dev/null \
    || fail "문서의 원문을 둘 폴더의 권한을 고치지 못했습니다: $documents_dir. 앱이 원문을 두지 못합니다."
}
command_name="${1:-install}"
ensure_documents_dir

# 문서의 원문을 앱의 컨테이너 안에서 다룬다 (앱의 사용자로, 이미지의 tar 로): 서버 PC 의 권한과 tar 의 종류에 기대지 않는다.
# 앱은 내려가 있어도 된다 (한 번 쓰고 지우는 컨테이너다). 데이터베이스를 기다리지 않는다.
in_documents() {
  # 컨테이너를 만들고 지우는 진행의 줄은 내지 않는다 (명령이 낸 것과 오류는 그대로 나온다).
  compose --progress quiet run --rm --no-deps -T --entrypoint "$1" app "${@:2}"
}

# 원문 파일의 수. 세지 못하면 실패한다.
count_originals() {
  local counted
  counted="$(in_documents sh -c 'find /app/documents -type f | wc -l' 2>/dev/null | tr -d '[:space:]')" || return 1
  case "$counted" in ''|*[!0-9]*) return 1 ;; esac
  printf '%s' "$counted"
}

# 백업 파일의 곁의 원문의 묶음을 원문 폴더에 푼다. 이미 있는 파일은 건드리지 않는다 (원문은 내용의 지문으로 이름이 정해져
# 있어 같은 이름이면 같은 내용이다). 묶음의 경로가 폴더 밖을 가리키면 tar 가 풀지 않는다.
extract_originals() {
  in_documents tar -xf - -C /app/documents --skip-old-files --no-same-owner --no-same-permissions < "$1"
}

# 백업 파일의 곁에 원문의 묶음이 있으면 그 지문이 곁의 요약과 같은지 본다. 묶음과 요약은 한 벌이다.
require_originals_pair() {
  local dump="$1" recorded actual
  if [ ! -e "$dump.originals.tar" ] && [ ! -e "$dump.originals.summary" ]; then
    return 0
  fi
  [ -f "$dump.originals.tar" ] && [ -f "$dump.originals.summary" ] \
    || fail "백업 파일의 곁의 원문의 묶음 (.originals.tar)과 그 요약 (.originals.summary)은 한 벌입니다. 하나만 있습니다: $dump. 둘을 함께 옮겨 오세요."
  recorded="$(sed -n 's/^sha256=//p' "$dump.originals.summary" | head -n 1)"
  actual="$(file_sha256 "$dump.originals.tar" || true)"
  [ -n "$recorded" ] || fail "원문의 묶음의 요약에 지문이 없습니다: $dump.originals.summary. 파일이 상했습니다."
  if [ -n "$actual" ]; then
    [ "$recorded" = "$actual" ] || fail "원문의 묶음이 상했습니다 (요약에 적힌 지문과 다릅니다): $dump.originals.tar. 파일을 다시 옮겨 오세요."
  else
    echo "   (원문의 묶음의 지문을 견주지 못했습니다: sha256sum 이 없습니다.)"
  fi
}
if [ -n "$(find "$secrets_file" \( -perm -g+r -o -perm -o+r \) 2>/dev/null)" ]; then
  echo "   (주의) source-secrets.env 를 이 사용자 말고도 읽을 수 있습니다. chmod 600 source-secrets.env 로 좁히세요." >&2
fi

# 백업 폴더를 앱과 함께 쓸 묶음의 번호. 이 스크립트를 부르는 사람의 묶음이다. 관리자 (root)로 부르면 관리자의 묶음을
# 앱에 주지 않고 앱 자신의 번호를 쓴다 (그때는 폴더를 앱의 것으로 한다: ensure_backups_dir).
backups_gid() {
  if [ "$(id -u)" = "0" ]; then
    echo 10001
  else
    id -g
  fi
}

# .env 에서 값 하나를 읽는다. 없으면 빈 값이다.
env_value() {
  [ -f "$env_file" ] || return 0
  sed -n "s/^$1=//p" "$env_file" | head -n 1
}

require_installed() {
  [ -f "$env_file" ] || fail "아직 설치하지 않았습니다. 먼저 bash install.sh 를 실행하세요."
}

random_secret() {
  local value
  if command -v openssl >/dev/null 2>&1; then
    value="$(openssl rand -hex 24)"
  else
    value="$(head -c 24 /dev/urandom | od -An -tx1 | tr -d ' \n')"
  fi
  [ "${#value}" -ge 32 ] || fail "무작위 값을 만들지 못했습니다. openssl 이 있는지 확인하세요."
  printf '%s' "$value"
}

# 배포 폴더가 이 서버의 CPU 용인지 본다. 다른 CPU 용 이미지는 뜨지 않거나 아주 느리다.
check_architecture() {
  [ -f "$here/ARCH" ] || return 0
  local built host
  built="$(tr -d ' \n\r' < "$here/ARCH")"
  case "$(docker info --format '{{.Architecture}}' 2>/dev/null)" in
    x86_64 | amd64) host="amd64" ;;
    aarch64 | arm64) host="arm64" ;;
    *) host="" ;;
  esac
  if [ -n "$host" ] && [ "$host" != "$built" ]; then
    fail "이 배포 폴더는 $built 용인데 이 서버는 $host 입니다. $host 용 배포 폴더를 받아 다시 실행하세요."
  fi
}

# 옮기다가 파일이 상하지 않았는지 본다 (누가 바꿔치기한 것을 막는 장치는 아니다: 지문도 같은 폴더에 있다).
# packs/ 는 보지 않는다: 설치한 뒤에 Pack 을 더하거나 고치는 곳이다.
check_files() {
  [ -f "$here/SHA256SUMS" ] || return 0
  if command -v sha256sum >/dev/null 2>&1; then
    (cd "$here" && sha256sum --quiet -c SHA256SUMS) || fail "파일이 상했습니다 (SHA256SUMS 와 다릅니다). 배포 폴더를 다시 복사하세요."
  elif command -v shasum >/dev/null 2>&1; then
    (cd "$here" && shasum -a 256 -c SHA256SUMS >/dev/null) || fail "파일이 상했습니다 (SHA256SUMS 와 다릅니다). 배포 폴더를 다시 복사하세요."
  else
    echo "   (sha256sum 이 없어 파일이 상했는지 확인하지 못했습니다.)"
  fi
}

load_images() {
  local image
  for image in "$here"/images/*.tar; do
    [ -f "$image" ] || fail "이 폴더의 images/ 에 이미지 파일이 없습니다. 배포 폴더를 통째로 복사했는지 확인하세요."
    docker load --quiet -i "$image" >/dev/null
  done
  docker image inspect "tabnit-base-app:$version" >/dev/null 2>&1 \
    || fail "앱의 이미지(tabnit-base-app:$version)를 읽어 들이지 못했습니다. images/ 의 파일을 확인하세요."
  docker image inspect "tabnit-base-db:$version" >/dev/null 2>&1 \
    || fail "데이터베이스의 이미지(tabnit-base-db:$version)를 읽어 들이지 못했습니다. images/ 의 파일을 확인하세요."
}

# 처음 한 번 .env 를 만든다. 있으면 그대로 쓴다: 데이터베이스는 처음 만든 비밀번호만 안다.
ensure_env() {
  local tls_mode="self"
  if [ -f "$here/tls/cert.pem" ] && [ -f "$here/tls/key.pem" ]; then
    tls_mode="given"
  elif [ -e "$here/tls/cert.pem" ] || [ -e "$here/tls/key.pem" ]; then
    fail "tls/cert.pem 과 tls/key.pem 가운데 하나만 있습니다. 둘 다 두거나 둘 다 빼고 다시 실행하세요."
  fi
  if [ -f "$env_file" ]; then
    # .env 는 이 사용자만 읽어야 한다: 넓으면 좁힌다 (데이터베이스의 비밀번호와 감사 기록의 열쇠가 있다).
    chmod 600 "$env_file" 2>/dev/null || true
    grep -Eq '^TABNIT_DB_PASSWORD=.{32,}$' "$env_file" \
      || fail ".env 에 데이터베이스의 비밀번호가 없거나 잘못 적혀 있습니다. 데이터베이스는 처음 만든 비밀번호만 압니다. .env 를 되돌려 놓으세요."
    # 버전은 이 배포 폴더의 것으로 맞춘다 (새 배포 폴더로 다시 설치하는 경우).
    if [ "$(env_value TABNIT_VERSION)" != "$version" ]; then
      local kept
      kept="$(grep -v '^TABNIT_VERSION=' "$env_file")"
      # 제자리에서 자르고 쓰지 않는다: 쓰다 끊기면 (디스크가 찼다) 데이터베이스의 비밀번호와 열쇠를 함께 잃는다. 곁에 다 쓴
      # 뒤에 이름을 바꾼다.
      (umask 077 && printf '%s\nTABNIT_VERSION=%s\n' "$kept" "$version" > "$env_file.new") \
        || { rm -f "$env_file.new"; fail ".env 를 고쳐 쓰지 못했습니다. 디스크의 빈 곳과 이 폴더의 권한을 확인하세요. .env 는 그대로입니다."; }
      mv "$env_file.new" "$env_file"
    fi
    # 백업 폴더를 앱과 함께 쓸 묶음 (group)의 번호 (카드 E-36). 앞 버전에서 만든 .env 에는 없다: 더한다.
    if [ -z "$(env_value TABNIT_BACKUPS_GID)" ]; then
      (umask 077 && printf 'TABNIT_BACKUPS_GID=%s\n' "$(backups_gid)" >> "$env_file")
    fi
    # 감사 기록의 열쇠 (카드 E-39, D2 AD-575). 앞 버전에서 만든 .env 에는 없다: 만들어 더한다. 그때부터 새 줄을 서명한다.
    if [ -z "$(env_value TABNIT_AUDIT_KEY)" ]; then
      # 서명한 줄이 이미 있는 저장소면 새 열쇠를 만들지 않는다 (카드 E-42): 이 .env 가 열쇠를 넣기 전의 것이거나 그 줄이
      # 지워진 것이다. 새 열쇠로 띄우면 서명한 줄이 모두 어긋난 것으로 보이고, 앞서 뜬 백업을 화면에서 복원하지 못한다.
      if docker volume inspect tabnit_db-data >/dev/null 2>&1; then
        wait_for_db
        if [ "$(db_sql_in tabnit -At -c "select count(*) from information_schema.columns where table_schema = 'public' and table_name = 'audit_log' and column_name = 'hash_version'" 2>/dev/null)" = "1" ] \
          && [ "$(db_sql_in tabnit -At -c "select exists (select 1 from audit_log where hash_version = 2)" 2>/dev/null)" = "t" ]; then
          fail "이 서버의 감사 기록에는 열쇠로 서명한 줄이 있는데 이 폴더의 .env 에 그 열쇠 (TABNIT_AUDIT_KEY)가 없습니다. 앞서 쓰던 .env 를 이 폴더로 복사한 뒤 다시 실행하세요. 새 열쇠를 만들면 서명한 줄이 모두 어긋난 것으로 보이고 앞서 뜬 백업을 화면에서 복원하지 못합니다. 그 열쇠를 잃었다면 .env 에 TABNIT_AUDIT_KEY 를 직접 새로 적고 (48자 이상의 무작위 글자) 다시 실행하세요: 그 뒤의 줄부터 새 열쇠로 서명합니다."
        fi
      fi
      (umask 077 && printf 'TABNIT_AUDIT_KEY=%s\n' "$(random_secret)" >> "$env_file")
      echo "   감사 기록의 열쇠를 만들어 .env 에 두었습니다. 지금부터 감사 기록의 새 줄을 이 열쇠로 서명합니다."
    fi
    return
  fi
  # .env 가 없는데 데이터가 이미 있으면 새로 만들지 않는다: 데이터베이스는 처음 만든 비밀번호만 안다.
  # 새 버전의 배포 폴더에서 처음 부를 때가 이 경우다.
  if docker volume inspect tabnit_db-data >/dev/null 2>&1; then
    fail "이 서버에 앞서 설치한 데이터가 있는데 이 폴더에 .env 가 없습니다. 앞서 설치한 폴더의 .env 를 (받은 인증서를 썼다면 tls/ 도) 이 폴더로 복사한 뒤 다시 실행하세요. 새로 만들면 데이터베이스에 붙을 수 없습니다."
  fi
  # 데이터는 없는데 앞서 만든 인증서 저장소만 남아 있어도 새로 만들지 않는다: 그 저장소의 비밀번호도 앞의 .env 에만 있다.
  # 그대로 띄우면 앱이 저장소를 열지 못해 뜨지 않는다.
  if docker volume inspect tabnit_tls >/dev/null 2>&1; then
    fail "이 서버에 앞서 설치할 때 만든 인증서 저장소가 남아 있는데 이 폴더에 .env 가 없습니다. 앞서 설치한 폴더의 .env 를 이 폴더로 복사한 뒤 다시 실행하세요. 앞서 설치한 것을 쓰지 않고 처음부터 설치하려면 docker volume rm tabnit_tls 로 그 저장소를 지운 뒤 다시 실행하세요."
  fi
  local arguments tls_password=""
  if [ "$tls_mode" = "given" ]; then
    arguments="--server.port=8443 --server.ssl.certificate=file:/app/tls/cert.pem --server.ssl.certificate-private-key=file:/app/tls/key.pem"
  else
    arguments="--server.port=8443 --server.ssl.key-store=file:/app/tls/keystore.p12 --server.ssl.key-store-type=PKCS12"
    tls_password="$(random_secret)"
  fi
  (
    umask 077
    {
      printf 'TABNIT_VERSION=%s\n' "$version"
      printf 'TABNIT_DB_PASSWORD=%s\n' "$(random_secret)"
      printf 'TABNIT_TLS_MODE=%s\n' "$tls_mode"
      printf 'TABNIT_TLS_PASSWORD=%s\n' "$tls_password"
      printf 'TABNIT_APP_ARGS=%s\n' "$arguments"
      printf 'TABNIT_HOST=%s\n' "${TABNIT_HOST:-$(hostname)}"
      printf 'TABNIT_PORT=%s\n' "${TABNIT_PORT:-8443}"
      printf 'TABNIT_TIME_ZONE=%s\n' "${TABNIT_TIME_ZONE:-Asia/Seoul}"
      # 백업 폴더를 앱과 함께 쓸 묶음 (group)의 번호: 이 스크립트를 부르는 사람의 것 (카드 E-36, D2 AD-564).
      printf 'TABNIT_BACKUPS_GID=%s\n' "$(backups_gid)"
      # 감사 기록의 열쇠 (카드 E-39, D2 AD-575): 감사 기록의 새 줄의 해시를 이것으로 서명한다. 백업에는 들어가지 않는다.
      printf 'TABNIT_AUDIT_KEY=%s\n' "$(random_secret)"
    } > "$env_file"
  )
  echo "   비밀번호를 만들어 .env 에 두었습니다. 이 파일을 지우거나 고치지 마세요."
}

# HTTPS 의 인증서를 앱이 읽는 곳(볼륨)에 마련한다.
ensure_certificate() {
  if [ "$(env_value TABNIT_TLS_MODE)" = "given" ]; then
    [ -f "$here/tls/cert.pem" ] && [ -f "$here/tls/key.pem" ] \
      || fail "처음 설치할 때 받은 인증서를 썼는데 지금은 tls/cert.pem 과 tls/key.pem 이 없습니다. 두 파일을 되돌려 놓으세요."
    # 개인 키는 이 폴더에도 남는다 (다시 설치할 때 쓴다). 다른 사람이 읽을 수 있게 두지 않았는지 알린다.
    if [ -n "$(find "$here/tls/key.pem" \( -perm -g+r -o -perm -o+r \) 2>/dev/null)" ]; then
      echo "   (주의) tls/key.pem 을 이 사용자 말고도 읽을 수 있습니다. chmod 600 tls/key.pem 으로 좁히세요."
    fi
    # 앱은 관리자 권한 없이 돌아 이 폴더의 파일을 읽지 못할 수 있다. 볼륨에 옮겨 앱의 사용자만 읽게 한다.
    compose run --rm --no-deps --user 0 --entrypoint sh -v "$here/tls:/in:ro" app -c \
      'cp /in/cert.pem /in/key.pem /app/tls/ && chown 10001 /app/tls/cert.pem /app/tls/key.pem && chmod 600 /app/tls/key.pem' \
      || fail "받은 인증서를 옮기지 못했습니다. tls/cert.pem 과 tls/key.pem 을 읽을 수 있는지 확인하세요."
    echo "   받은 인증서(tls/cert.pem)를 씁니다."
    return
  fi
  if compose run --rm --no-deps --entrypoint sh app -c 'test -s /app/tls/keystore.p12' >/dev/null 2>&1; then
    echo "   앞서 만든 자체 서명 인증서를 씁니다."
    return
  fi
  local host names
  host="$(env_value TABNIT_HOST)"
  names="dns:localhost,ip:127.0.0.1"
  if printf '%s' "$host" | grep -Eq '^[0-9]+(\.[0-9]+){3}$'; then
    names="ip:$host,$names"
  else
    names="dns:$host,$names"
  fi
  compose run --rm --no-deps --entrypoint keytool app -genkeypair -alias tabnit -keyalg RSA -keysize 2048 \
    -validity 825 -storetype PKCS12 -keystore /app/tls/keystore.p12 -storepass:env SERVER_SSL_KEY_STORE_PASSWORD \
    -dname "CN=$host" -ext "SAN=$names" >/dev/null 2>&1 \
    || fail "자체 서명 인증서를 만들지 못했습니다. bash install.sh logs 와 docker 의 상태를 확인하세요."
  echo "   자체 서명 인증서를 만들었습니다 ($host). 브라우저가 경고를 띄웁니다: 시험과 시연에 쓰세요."
  echo "   받은 인증서를 쓰려면 처음 설치하기 전에 tls/cert.pem 과 tls/key.pem 을 두어야 합니다."
}

# 데이터베이스가 붙을 수 있을 때까지 기다린다.
wait_for_db() {
  compose up -d db >/dev/null 2>&1 || fail "데이터베이스를 띄우지 못했습니다. docker 의 상태를 확인하세요."
  for _ in $(seq 1 60); do
    if compose exec -T db pg_isready -U tabnit -d postgres >/dev/null 2>&1; then
      return
    fi
    sleep 1
  done
  fail "데이터베이스가 뜨지 않았습니다. docker compose 의 상태를 확인하세요."
}

# 데이터베이스에 관리용 SQL 을 실행한다. 컨테이너 안에서 붙는다: 비밀번호를 넘기지 않는다.
db_sql() {
  compose exec -T -e PGOPTIONS=--client-min-messages=warning db psql -U tabnit -d postgres -v ON_ERROR_STOP=1 -q "$@"
}

# 이름을 준 데이터베이스에 SQL 을 실행한다.
db_sql_in() {
  local database="$1"
  shift
  compose exec -T -e PGOPTIONS=--client-min-messages=warning db psql -U tabnit -d "$database" -v ON_ERROR_STOP=1 -q "$@"
}

# 데이터베이스의 표마다 행의 수를 센다: "rows.표의 이름=수" 를 이름의 순으로 한 줄씩 낸다 (D2 AD-435).
# 표의 이름을 이 스크립트에 적지 않는다: 있는 표를 모두 센다. 한 문장이라 한 시점의 수다.
table_counts() {
  db_sql_in "$1" -At -c "select format('rows.%s=%s', c.relname, (xpath('/row/n/text()', query_to_xml(format('select count(*) as n from %I.%I', n.nspname, c.relname), false, true, '')))[1]::text) from pg_class c join pg_namespace n on n.oid = c.relnamespace where n.nspname = 'public' and c.relkind = 'r' order by c.relname collate \"C\""
}

# 센 것의 모양을 본다: 한 줄 이상이고, 줄마다 "rows.이름=수" 다.
require_counts() {
  [ -n "$1" ] || return 1
  # 파이프를 쓰지 않는다: 먼저 끝난 grep 때문에 앞의 명령이 죽으면 틀린 줄이 있어도 지나간다.
  if grep -Evq '^rows\.[A-Za-z_][A-Za-z_0-9]*=[0-9]+$' <<<"$1"; then
    return 1
  fi
  return 0
}

count_tables() {
  printf '%s\n' "$1" | wc -l | tr -d ' '
}

count_rows() {
  printf '%s\n' "$1" | awk -F= '{ total += $2 } END { printf "%d\n", total }'
}

# 두 쪽의 수가 다른 표를 보여 준다. 한쪽에만 있는 표는 다른 쪽을 "없음"으로 적는다.
show_count_differences() {
  { printf '%s\n' "$1" | sed 's/^/A /'; printf '%s\n' "$2" | sed 's/^/B /'; } | awk '
    { side = $1; split($2, pair, "="); name = substr(pair[1], 6); if (side == "A") a[name] = pair[2]; else b[name] = pair[2]; all[name] = 1 }
    END { for (name in all) { left = (name in a) ? a[name] : "없음"; right = (name in b) ? b[name] : "없음"; if (left != right) printf "   %s: %s → %s\n", name, left, right } }' | sort
}

# 백업이나 복원을 감사 기록에 남긴다 (서버의 명령). 첫 인자의 데이터베이스에 붙는다. 그 뒤로 일, 파일의 이름, 단계, 더 줄 인자.
record_audit() {
  local database="$1" action="$2" file="$3" stage="$4"
  shift 4
  compose run --rm -e "SPRING_DATASOURCE_URL=jdbc:postgresql://db:5432/$database" app \
    "--tabnit.backup-record.action=$action" "--tabnit.backup-record.file=$file" "--tabnit.backup-record.stage=$stage" "$@" 2>&1
}

file_sha256() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | cut -d ' ' -f 1
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | cut -d ' ' -f 1
  fi
}

# 서버의 명령이 낸 것에서 사람이 읽을 까닭 한 줄을 고른다. 없으면 끝의 몇 줄을 보여 준다.
show_command_failure() {
  local reason
  reason="$(printf '%s\n' "$1" | sed -n 's/^.*BackupRejectedException: //p' | head -n 1)"
  if [ -n "$reason" ]; then
    echo "   $reason" >&2
  else
    printf '%s\n' "$1" | tail -n 15 >&2
  fi
}

# 백업이나 복원을 하느라 앱을 내렸으면, 어떻게 끝나든 다시 띄운다.
restart_app="no"
# 하다 만 파일도 남기지 않는다.
partial_files=()
restore_app_on_exit() {
  if [ "${#partial_files[@]}" -gt 0 ]; then
    rm -f "${partial_files[@]}" 2>/dev/null || true
  fi
  if [ "$restart_app" = "yes" ]; then
    restart_app="no"
    compose up -d app >/dev/null 2>&1 || echo "[주의] 앱을 다시 띄우지 못했습니다. bash install.sh 를 실행하세요." >&2
  fi
}
trap restore_app_on_exit EXIT

# 앱을 내린다. 떠 있었거나 다시 뜨는 중이었으면 일이 끝난 뒤에 다시 띄운다.
# 상태를 가려서 내리지 않는다: 다시 뜨는 중인 앱을 놓치면 센 수와 뜬 파일이 어긋난다.
stop_app_for_work() {
  local containers
  containers="$(compose ps -q app 2>/dev/null || true)"
  if [ -n "$containers" ]; then
    restart_app="yes"
  fi
  compose stop app >/dev/null 2>&1 || fail "앱을 내리지 못했습니다. docker 의 상태를 확인하세요."
}

# 백업과 복원은 이 배포 폴더의 버전으로 띄운 것에서만 한다. 옛 버전의 앱은 이 명령을 모른다.
require_this_version() {
  [ "$(env_value TABNIT_VERSION)" = "$version" ] \
    || fail "이 폴더의 버전($version)으로 아직 띄우지 않았습니다 (.env 의 버전: $(env_value TABNIT_VERSION)). 먼저 bash install.sh 를 실행하세요."
}

# 파일의 이름에 서버의 명령이 잘못 읽는 글자가 없는지 본다.
require_plain_name() {
  case "$1" in
    *'$'*) fail "파일의 이름에 \$ 를 쓸 수 없습니다: $1. 다른 이름을 주세요." ;;
  esac
}

wait_until_up() {
  local port
  port="$(env_value TABNIT_PORT)"
  if ! command -v curl >/dev/null 2>&1; then
    echo "   (curl 이 없어 떴는지 확인하지 못했습니다. bash install.sh logs 로 확인하세요.)"
    return
  fi
  for _ in $(seq 1 90); do
    # 자체 서명 인증서일 수 있어 인증서는 확인하지 않는다. 이 서버 안에서 떴는지만 본다.
    if curl -kfsS "https://localhost:$port/actuator/health" >/dev/null 2>&1; then
      return
    fi
    sleep 2
  done
  fail "앱이 뜨지 않았습니다. bash install.sh logs 로 원인을 확인하세요."
}

# Pack 의 서명 설정은 .env 에 적은 것만 쓴다. 환경 변수로 준 것을 조용히 버리지 않고 알린다.
if [ -n "${TABNIT_PACK_SIGNATURE_PUBLIC_KEYS:-}${TABNIT_PACK_SIGNATURE_REQUIRED:-}" ]; then
  echo "   (주의) Pack 의 서명 설정 (TABNIT_PACK_SIGNATURE_PUBLIC_KEYS, TABNIT_PACK_SIGNATURE_REQUIRED)을 환경 변수로 주셨습니다. 환경 변수의 값은 쓰지 않습니다: 이 폴더의 .env 에 두 줄을 적은 뒤 bash install.sh 로 다시 띄우세요." >&2
fi
# 설치한 뒤에 정하는 그 밖의 설정도 같다.
for later_setting in TABNIT_FEED_SIGNATURE_PUBLIC_KEYS TABNIT_PACK_LOAD_APPROVAL_REQUIRED TABNIT_SOURCES_SCHEDULE_TICK \
    TABNIT_MAIL_MOCK_DELIVERY; do
  if [ -n "${!later_setting:-}" ]; then
    echo "   (주의) $later_setting 을 환경 변수로 주셨습니다. 환경 변수의 값은 쓰지 않습니다: 이 폴더의 .env 에 그 줄을 적은 뒤 bash install.sh 로 다시 띄우세요." >&2
  fi
done

case "${1:-install}" in
  install)
    echo "1) 배포 폴더를 확인합니다 (버전 $version)."
    check_architecture
    check_files
    echo "2) 이미지를 읽어 들입니다."
    load_images
    echo "3) 비밀번호와 HTTPS 의 인증서를 마련합니다."
    ensure_env
    ensure_certificate
    echo "4) 띄웁니다."
    # 설치 구성을 읽을 수 있는지 먼저 본다: 옛 Docker Compose 는 소스의 비밀 값을 적힌 그대로 읽는 설정을 모른다.
    if ! unreadable="$(compose config --quiet 2>&1)"; then
      printf '%s\n' "$unreadable" | tail -n 5 >&2
      fail "docker compose 가 설치 구성을 읽지 못했습니다. Docker Compose 2.30 이상이 필요합니다 (지금: $(docker compose version --short 2>/dev/null || echo 모름)). Docker 를 올린 뒤 다시 실행하세요."
    fi
    compose up -d
    wait_until_up
    echo "[확인] 떴습니다: https://$(env_value TABNIT_HOST):$(env_value TABNIT_PORT)"
    echo "       처음이면 사용자를 만드세요:"
    echo "         TABNIT_NEW_USER_PASSWORD='(12자 이상)' bash install.sh user admin ALL"
    echo "       Pack 은 이 폴더의 packs/ 에 두고, 규칙 관리자의 역할이 있는 사용자로 로그인해 이름을 골라 적재합니다."
    ;;
  user)
    [ $# -eq 3 ] || { echo "쓰는 법: TABNIT_NEW_USER_PASSWORD='(12자 이상)' bash install.sh user 아이디 역할 (역할: DATA_MANAGER, RULE_MANAGER, FIELD_OFFICER, SYSTEM_OPERATOR 가운데 하나 이상을 쉼표로 잇거나 ALL)" >&2; exit 2; }
    [ -n "${TABNIT_NEW_USER_PASSWORD:-}" ] || fail "비밀번호가 없습니다. 환경 변수 TABNIT_NEW_USER_PASSWORD 에 넣어 다시 실행하세요. 명령의 인자로는 받지 않습니다."
    require_installed
    # 비밀번호는 이 셸의 환경 변수를 컨테이너에 그대로 넘긴다. 이 스크립트가 부르는 명령이나 파일에는 값이 남지 않는다
    # (부른 사람이 명령 줄에 값을 적었다면 그 셸의 기록에는 남는다: 맨 위의 쓰는 법).
    compose run --rm -e TABNIT_NEW_USER_PASSWORD app "--tabnit.create-user.login-id=$2" "--tabnit.create-user.role=$3"
    ;;
  test-users)
    # 시험 계정 4종 (D2 AD-470, AD-486): 역할마다 계정 하나. 아이디는 정해져 있고 비밀번호는 부르는 사람이 환경 변수로 준다.
    # 비밀번호를 이 스크립트나 설정 파일에 적지 않는다. 이미 있는 아이디는 서버가 거부하고 알린다: 나머지는 이어서 만든다.
    [ $# -eq 1 ] || { echo "쓰는 법: TABNIT_NEW_USER_PASSWORD='(12자 이상)' bash install.sh test-users" >&2; exit 2; }
    [ -n "${TABNIT_NEW_USER_PASSWORD:-}" ] || fail "비밀번호가 없습니다. 환경 변수 TABNIT_NEW_USER_PASSWORD 에 넣어 다시 실행하세요. 명령의 인자로는 받지 않습니다."
    require_installed
    failed=0
    for pair in gs-data-manager:DATA_MANAGER gs-rule-manager:RULE_MANAGER gs-field-officer:FIELD_OFFICER gs-system-operator:SYSTEM_OPERATOR; do
      echo "시험 계정 ${pair%%:*} (${pair##*:})을 만듭니다."
      compose run --rm -e TABNIT_NEW_USER_PASSWORD app "--tabnit.create-user.login-id=${pair%%:*}" "--tabnit.create-user.role=${pair##*:}" || failed=1
    done
    [ "$failed" -eq 0 ] || fail "만들지 못한 시험 계정이 있습니다. 위의 까닭을 확인하세요 (이미 있는 아이디는 다시 만들지 않습니다)."
    echo "[확인] 시험 계정 넷을 만들었습니다. 비밀번호는 넷이 같고, 로그인한 뒤 바꾸라고 하지 않습니다: 넘겨준 뒤에는 각자 바꾸게 하세요."
    echo "       시험과 심사에 쓰는 계정입니다. 실제로 쓰는 설치에는 만들지 마세요 (만들었다면 사용자 화면에서 쓰지 않음으로 바꿉니다)."
    ;;
  unlock)
    [ $# -eq 2 ] || { echo "쓰는 법: bash install.sh unlock 아이디" >&2; exit 2; }
    require_installed
    compose run --rm app "--tabnit.unlock-user.login-id=$2"
    ;;
  password)
    [ $# -eq 2 ] || { echo "쓰는 법: TABNIT_NEW_USER_PASSWORD='(12자 이상)' bash install.sh password 아이디" >&2; exit 2; }
    [ -n "${TABNIT_NEW_USER_PASSWORD:-}" ] || fail "새 비밀번호가 없습니다. 환경 변수 TABNIT_NEW_USER_PASSWORD 에 넣어 다시 실행하세요. 명령의 인자로는 받지 않습니다."
    require_installed
    compose run --rm -e TABNIT_NEW_USER_PASSWORD app "--tabnit.change-password.login-id=$2"
    ;;
  token)
    # 밖의 시스템이 쓰는 토큰 (D2 AD-488). 값은 서버가 만들어 화면에 한 번만 낸다: 이 스크립트나 설정 파일에 적지 않는다.
    [ $# -eq 3 ] || [ $# -eq 4 ] || { echo "쓰는 법: bash install.sh token 이름 권한 [만료일] (권한: READ, EDITION_WRITE, ACTION_DECIDE, PACK_MANAGE, CHANGE_MANAGE, AUDIT_READ, SENSITIVE_READ 가운데 하나 이상을 쉼표로 잇는다. 만료일: 2027-01-01T00:00:00Z 처럼)" >&2; exit 2; }
    require_installed
    # 옛 버전의 앱은 이 명령을 모른다 (모르는 인자로 서버를 통째로 띄운다).
    require_this_version
    if [ $# -eq 4 ]; then
      compose run --rm app "--tabnit.create-token.name=$2" "--tabnit.create-token.permissions=$3" "--tabnit.create-token.expires-at=$4"
    else
      compose run --rm app "--tabnit.create-token.name=$2" "--tabnit.create-token.permissions=$3"
    fi
    ;;
  revoke-token)
    [ $# -eq 2 ] || { echo "쓰는 법: bash install.sh revoke-token 이름" >&2; exit 2; }
    require_installed
    require_this_version
    compose run --rm app "--tabnit.revoke-token.name=$2"
    ;;
  backup)
    [ $# -le 2 ] || { echo "쓰는 법: bash install.sh backup [파일]" >&2; exit 2; }
    require_installed
    require_this_version
    target="${2:-$here/backups/tabnit-$(date +%Y%m%d-%H%M%S).dump}"
    case "$target" in /*) ;; *) target="$PWD/$target" ;; esac
    require_plain_name "$target"
    [ ! -d "$target" ] || fail "폴더가 아니라 파일의 이름을 주세요: $target"
    [ ! -e "$target" ] && [ ! -e "$target.summary" ] && [ ! -e "$target.originals.tar" ] && [ ! -e "$target.originals.summary" ] \
      || fail "그 이름의 파일이 이미 있습니다: $target. 덮어쓰지 않습니다. 다른 이름을 주세요."
    (umask 077 && mkdir -p "$(dirname "$target")") || fail "백업 파일을 둘 폴더를 만들지 못했습니다: $(dirname "$target")"
    name="$(basename "$target")"
    echo "1) 앱을 잠깐 내리고, 백업을 시작한다고 감사 기록에 남깁니다."
    stop_app_for_work
    wait_for_db
    if ! printed="$(record_audit tabnit backup "$name" started)"; then
      show_command_failure "$printed"
      fail "백업하지 않았습니다. 감사 기록에 남기지 못했습니다. 위의 까닭을 확인하세요."
    fi
    started_id="$(printf '%s\n' "$printed" | sed -n 's/^.*TABNIT_AUDIT_STARTED id=\([0-9][0-9]*\).*$/\1/p' | tail -n 1)"
    [ -n "$started_id" ] || fail "백업하지 않았습니다. 감사 기록에 남긴 줄의 번호를 읽지 못했습니다. 감사 기록에는 시작의 줄만 남았습니다. bash install.sh logs 를 확인하세요."
    # 여기서부터는 실패하면 실패의 줄을 남긴다.
    backup_failed() {
      record_audit tabnit backup "$name" failed "--tabnit.backup-record.started-id=$started_id" \
        "--tabnit.backup-record.reason=dumpFailed" >/dev/null 2>&1 \
        || echo "   (주의) 실패한 것을 감사 기록에 남기지 못했습니다." >&2
      fail "$1"
    }
    echo "2) 표마다 행의 수를 세고, 데이터베이스를 파일로 뜹니다."
    counts="$(table_counts tabnit)" || backup_failed "표의 행 수를 세지 못했습니다. 백업하지 않았습니다. docker 의 상태를 확인하세요."
    require_counts "$counts" || backup_failed "표의 행 수를 읽지 못했습니다. 백업하지 않았습니다."
    # 하다 만 파일은 어떻게 끝나든 지운다. 둘이 다 된 뒤에 이름을 준다: .summary 없는 .dump 가 남지 않게 .summary 를 먼저 옮긴다.
    partial_files=("$target.part" "$target.summary.part")
    # 묶음도 읽고 쓰게 뜬다: 화면의 백업 (앱)이 같은 폴더의 이 파일을 읽는다. 그 밖의 사람은 읽지 못한다.
    (umask 007 && compose exec -T db pg_dump -U tabnit -d tabnit --format=custom > "$target.part") \
      || backup_failed "데이터베이스를 파일로 뜨지 못했습니다. 백업하지 않았습니다. 디스크의 빈 곳과 docker 의 상태를 확인하세요."
    [ -s "$target.part" ] || backup_failed "뜬 파일이 비어 있습니다. 백업하지 않았습니다."
    # 뜬 파일을 한 번 읽어 본다: 잘린 파일을 백업으로 남기지 않는다.
    compose exec -T db pg_restore --list < "$target.part" >/dev/null 2>&1 \
      || backup_failed "뜬 파일을 다시 읽지 못했습니다 (잘렸거나 상했습니다). 백업하지 않았습니다. 디스크의 빈 곳을 확인하세요."
    fingerprint="$(file_sha256 "$target.part" || true)"
    if command -v sha256sum >/dev/null 2>&1 || command -v shasum >/dev/null 2>&1; then
      [ "${#fingerprint}" -eq 64 ] || backup_failed "뜬 파일의 지문을 만들지 못했습니다. 백업하지 않았습니다."
    fi
    # 문서 통합을 켠 설치면 문서의 원문도 함께 뜬다 (D2 AD-606): 백업 파일의 곁에 원문을 묶은 파일 하나와 그 요약.
    # 앱이 내려가 있는 동안이라 데이터베이스와 원문이 같은 때의 것이다. 꺼져 있으면 아무것도 더 만들지 않는다.
    originals_note=""
    if documents_enabled; then
      echo "   문서의 원문을 묶습니다."
      partial_files+=("$target.originals.tar.part" "$target.originals.summary.part")
      originals_count="$(count_originals)" || backup_failed "문서의 원문의 수를 세지 못했습니다. 백업하지 않았습니다. docker 의 상태를 확인하세요."
      (umask 007 && in_documents tar -cf - -C /app/documents . > "$target.originals.tar.part") \
        || backup_failed "문서의 원문을 묶지 못했습니다. 백업하지 않았습니다. 디스크의 빈 곳과 docker 의 상태를 확인하세요."
      originals_listed="$(tar -tf "$target.originals.tar.part" 2>/dev/null | grep -vc '/$' || true)"
      [ "$originals_listed" = "$originals_count" ] \
        || backup_failed "묶은 원문의 수 ($originals_listed)가 원문 폴더의 것 ($originals_count)과 다릅니다. 백업하지 않았습니다."
      originals_fingerprint="$(file_sha256 "$target.originals.tar.part")"
      [ "${#originals_fingerprint}" -eq 64 ] || backup_failed "원문의 묶음의 지문을 만들지 못했습니다. 백업하지 않았습니다."
      (umask 007 && printf 'files=%s\nsha256=%s\n' "$originals_count" "$originals_fingerprint" > "$target.originals.summary.part") \
        || backup_failed "원문의 묶음의 요약을 쓰지 못했습니다. 백업하지 않았습니다. 디스크의 빈 곳을 확인하세요."
      originals_note=", 문서의 원문 ${originals_count}개"
    fi
    table_count="$(count_tables "$counts")"
    row_count="$(count_rows "$counts")"
    (
      umask 007
      {
        printf 'version=%s\n' "$version"
        printf 'sha256=%s\n' "$fingerprint"
        printf 'tables=%s\n' "$table_count"
        printf 'rows=%s\n' "$row_count"
        printf '%s\n' "$counts"
      } > "$target.summary.part"
    ) || backup_failed ".summary 파일을 쓰지 못했습니다. 백업하지 않았습니다. 디스크의 빈 곳을 확인하세요."
    # 원문의 묶음과 그 요약에 먼저 이름을 준다: 백업 파일이 제 이름을 얻었을 때 곁의 것이 모두 있다.
    if [ -n "$originals_note" ]; then
      mv "$target.originals.tar.part" "$target.originals.tar" && mv "$target.originals.summary.part" "$target.originals.summary" \
        || { rm -f "$target.originals.tar" "$target.originals.summary"; backup_failed "원문의 묶음에 이름을 주지 못했습니다. 백업하지 않았습니다."; }
    fi
    mv "$target.summary.part" "$target.summary" \
      || { rm -f "$target.originals.tar" "$target.originals.summary"; backup_failed ".summary 파일을 쓰지 못했습니다. 백업하지 않았습니다."; }
    if ! mv "$target.part" "$target"; then
      rm -f "$target.summary" "$target.originals.tar" "$target.originals.summary"
      backup_failed "백업 파일에 이름을 주지 못했습니다. 백업하지 않았습니다."
    fi
    partial_files=()
    echo "3) 파일을 떴다고 감사 기록에 남기고, 앱을 다시 띄웁니다."
    finished="yes"
    record_audit tabnit backup "$name" succeeded "--tabnit.backup-record.started-id=$started_id" \
      "--tabnit.backup-record.tables=$table_count" "--tabnit.backup-record.rows=$row_count" \
      "--tabnit.backup-record.sha256=$fingerprint" >/dev/null 2>&1 || finished="no"
    if [ "$restart_app" = "yes" ]; then
      restart_app="no"
      compose up -d app >/dev/null 2>&1 || fail "백업은 했지만 앱을 다시 띄우지 못했습니다. bash install.sh 를 실행하세요. 백업 파일: $target"
      wait_until_up
    else
      echo "   (앱이 내려가 있었습니다. 띄우지 않습니다.)"
    fi
    echo "[확인] 백업했습니다: $target (표 ${table_count}개, 행 ${row_count}개${originals_note})"
    if [ -n "$originals_note" ]; then
      echo "       곁의 $name.summary, $name.originals.tar, $name.originals.summary 와 한 벌입니다. 넷을 함께 이 서버 밖에 옮겨 두세요."
    else
      echo "       곁의 $name.summary 와 한 벌입니다. 둘을 함께 이 서버 밖에 옮겨 두세요."
    fi
    if [ "$finished" != "yes" ]; then
      echo "[주의] 파일은 떴지만 그 사실을 감사 기록에 남기지 못했습니다. 감사 기록에는 시작의 줄만 있습니다." >&2
      exit 1
    fi
    ;;
  restore)
    [ $# -eq 2 ] || { echo "쓰는 법: bash install.sh restore 파일" >&2; exit 2; }
    require_installed
    require_this_version
    source_file="$2"
    case "$source_file" in /*) ;; *) source_file="$PWD/$source_file" ;; esac
    require_plain_name "$source_file"
    [ -f "$source_file" ] || fail "백업 파일이 없습니다: $source_file"
    [ -f "$source_file.summary" ] \
      || fail "백업 파일의 곁에 .summary 파일이 없습니다: $source_file.summary. 백업할 때 함께 만든 파일입니다. 함께 옮겨 오세요."
    name="$(basename "$source_file")"
    expected="$(sed -n '/^rows\./p' "$source_file.summary")"
    recorded="$(sed -n 's/^sha256=//p' "$source_file.summary" | head -n 1)"
    backed_up_version="$(sed -n 's/^version=//p' "$source_file.summary" | head -n 1)"
    if [ -z "$expected" ] && grep -q '^entities=' "$source_file.summary"; then
      fail "이 백업은 앞 판의 형식입니다 (.summary 에 표마다의 행의 수가 없습니다). 이 버전으로는 복원하지 않습니다. 복원하지 않았습니다."
    fi
    require_counts "$expected" \
      || fail ".summary 파일에서 표의 행 수를 읽지 못했습니다: $source_file.summary. 파일이 상했습니다. 복원하지 않았습니다."
    table_count="$(count_tables "$expected")"
    row_count="$(count_rows "$expected")"
    actual="$(file_sha256 "$source_file" || true)"
    if [ -n "$recorded" ] && [ -n "$actual" ]; then
      [ "$recorded" = "$actual" ] || fail "백업 파일이 상했습니다 (.summary 에 적힌 지문과 다릅니다). 복원하지 않았습니다. 파일을 다시 옮겨 오세요."
    else
      actual=""
      echo "   (지문을 견주지 못했습니다: .summary 에 지문이 없거나 sha256sum 이 없습니다.)"
    fi
    # 곁에 문서의 원문의 묶음이 있으면 아무것도 바꾸기 전에 온전한지 본다 (D2 AD-606).
    require_originals_pair "$source_file"
    echo "백업 파일: $source_file (버전 ${backed_up_version:-모름}, 표 ${table_count}개, 행 ${row_count}개)"
    if [ -f "$source_file.originals.tar" ]; then
      echo "문서의 원문: $(sed -n 's/^files=//p' "$source_file.originals.summary" | head -n 1)개 (곁의 .originals.tar)"
    fi
    echo "지금의 데이터는 모두 이 파일의 것으로 바뀝니다. 백업한 뒤에 올린 판, 확정한 조치, 만든 사용자, 감사 기록이 사라집니다."
    if [ "${TABNIT_RESTORE_CONFIRM:-}" != "yes" ]; then
      [ -t 0 ] || fail "복원하지 않았습니다. 확인을 받지 못했습니다. 묻지 않고 하려면 TABNIT_RESTORE_CONFIRM=yes 를 주고 다시 실행하세요."
      printf '계속하려면 yes 를 입력하세요: '
      read -r answer
      [ "$answer" = "yes" ] || fail "복원하지 않았습니다. 아무것도 바뀌지 않았습니다."
    fi
    # 복원하지 않고 끝날 때: 넣어 본 것을 지우고, 쓰던 저장소의 감사 기록에 실패를 남긴다.
    restore_failed() {
      local dropped="넣어 본 것은 지웠습니다." recorded="실패한 것은 감사 기록에 남겼습니다."
      db_sql -c 'drop database if exists tabnit_restore' >/dev/null 2>&1 \
        || dropped="넣어 본 것(tabnit_restore)을 지우지 못했습니다: 다음에 복원할 때 지워집니다."
      record_audit tabnit restore "$name" failed "--tabnit.backup-record.reason=$1" >/dev/null 2>&1 \
        || recorded="실패한 것을 감사 기록에 남기지 못했습니다."
      fail "$2 지금의 데이터는 그대로입니다. $dropped $recorded"
    }
    echo "1) 앱을 내리고, 따로 만든 데이터베이스에 백업을 넣습니다."
    stop_app_for_work
    wait_for_db
    db_sql -c 'drop database if exists tabnit_restore' >/dev/null \
      || restore_failed restoreFailed "앞서 하다 만 복원의 흔적을 지우지 못했습니다. docker 의 상태를 확인하세요."
    db_sql -c 'create database tabnit_restore owner tabnit' >/dev/null \
      || restore_failed restoreFailed "복원할 데이터베이스를 만들지 못했습니다. 디스크의 빈 곳을 확인하세요."
    compose exec -T db pg_restore -U tabnit -d tabnit_restore --no-owner --exit-on-error --single-transaction < "$source_file" \
      || restore_failed restoreFailed "백업을 넣지 못했습니다. 백업 파일과 디스크의 빈 곳을 확인하세요."
    echo "2) 넣은 것을 확인합니다 (표마다 행의 수, 지켜지지 않은 제약)."
    restored="$(table_counts tabnit_restore)" || restore_failed restoreFailed "넣은 것의 행 수를 세지 못했습니다."
    if [ "$restored" != "$expected" ]; then
      echo "   백업할 때와 다른 표 (앞은 백업할 때, 뒤는 넣은 것):" >&2
      show_count_differences "$expected" "$restored" >&2 || true
      restore_failed countMismatch "복원하지 않았습니다. 넣은 것이 백업할 때와 다릅니다."
    fi
    # 끝이 없는 관계 같은 것은 데이터베이스의 제약이 넣을 때 막는다. 제약이 모두 살아 있는지 한 번 더 본다.
    not_validated="$(db_sql_in tabnit_restore -At -c 'select count(*) from pg_constraint where not convalidated')" \
      || restore_failed restoreFailed "넣은 것의 제약을 확인하지 못했습니다."
    [ "$not_validated" = "0" ] \
      || restore_failed constraintNotValidated "복원하지 않았습니다. 넣은 것에 지켜지는지 확인되지 않은 제약이 ${not_validated}개 있습니다."
    # 이 버전의 앱이 넣은 것으로 뜨는지 본다 (데이터베이스의 모양을 이 버전에 맞게 고친다). 복원한 것을 그 안의 감사 기록에 남긴다.
    if ! printed="$(record_audit tabnit_restore restore "$name" succeeded "--tabnit.backup-record.tables=$table_count" \
      "--tabnit.backup-record.rows=$row_count" "--tabnit.backup-record.sha256=$actual")"; then
      show_command_failure "$printed"
      restore_failed startFailed "복원하지 않았습니다. 이 버전의 앱이 넣은 것으로 뜨지 않았습니다. 이 제품보다 새 버전에서 뜬 백업이면 그 버전의 배포 폴더에서 복원하세요."
    fi
    echo "3) 확인한 것으로 바꿉니다."
    db_sql -c 'drop database if exists tabnit_before_restore' >/dev/null \
      || restore_failed swapFailed "바꾸지 못했습니다. docker 의 상태를 확인하세요."
    # 두 이름을 한 번에 바꾼다: 중간에 끊겨도 tabnit 이 없는 때가 생기지 않는다.
    if ! db_sql --single-transaction -c 'alter database tabnit rename to tabnit_before_restore' \
      -c 'alter database tabnit_restore rename to tabnit' >/dev/null; then
      # 바뀐 뒤에 명령만 실패로 돌아왔을 수 있다. 넣어 본 것이 그 이름으로 남아 있는지로 가린다.
      left="$(db_sql -At -c "select count(*) from pg_database where datname = 'tabnit_restore'" 2>/dev/null || true)"
      case "$left" in
        1) restore_failed swapFailed "바꾸지 못했습니다. 다른 것이 데이터베이스에 붙어 있지 않은지 확인하세요." ;;
        0) echo "   (이름을 바꾸는 명령이 실패로 돌아왔지만 바뀌어 있습니다. 이어서 합니다.)" ;;
        *) fail "바꿨는지 확인하지 못했습니다. 지금의 데이터가 쓰던 것인지 복원한 것인지 모릅니다. docker 의 상태를 확인한 뒤 bash install.sh 로 띄워, 감사 기록 화면에서 restore 의 성공의 줄이 있는지 보세요 (있으면 복원한 것입니다)." ;;
      esac
    fi
    db_sql -c 'drop database if exists tabnit_before_restore' >/dev/null \
      || echo "   (주의) 바꾸기 전의 데이터베이스(tabnit_before_restore)를 지우지 못했습니다. 디스크를 차지합니다."
    # 문서의 원문 (D2 AD-606). 데이터는 이미 바꿨다: 여기서 실패해도 되돌리지 않고, 무엇을 하면 되는지 알린다.
    originals_left=""
    if [ -f "$source_file.originals.tar" ]; then
      if documents_enabled; then
        echo "   문서의 원문을 원문 폴더에 풉니다 (이미 있는 파일은 그대로 둡니다)."
        extract_originals "$source_file.originals.tar" \
          || originals_left="문서의 원문을 풀지 못했습니다. 데이터는 복원했습니다. docker 의 상태와 디스크의 빈 곳을 확인한 뒤 bash install.sh restore-originals $source_file 로 원문만 다시 푸세요. 그때까지 그 문서의 원문은 내려받지 못합니다."
      else
        originals_left="이 백업의 곁에 문서의 원문의 묶음이 있는데 이 설치는 문서 통합을 켜지 않았습니다. 원문은 풀지 않았습니다. 쓰려면 .env 에 TABNIT_DOCUMENTS_ENABLED=true 를 적고 bash install.sh 를 실행한 뒤 bash install.sh restore-originals $source_file 를 실행하세요."
      fi
    else
      # 곁에 원문의 묶음이 없는데 데이터에는 서버 볼륨에 둔 원문이 적혀 있으면 알린다 (그 표가 없는 앞 버전의 백업이면 지나간다).
      stored="$(db_sql_in tabnit -At -c "select count(*) from document_revision where store_kind = 'VOLUME'" 2>/dev/null || true)"
      case "$stored" in ''|0|*[!0-9]*) ;; *)
        originals_left="이 데이터에는 문서의 원문 ${stored}개가 적혀 있는데 백업 파일의 곁에 원문의 묶음 (.originals.tar)이 없습니다. 원문 폴더에 그 파일들이 남아 있지 않으면 그 문서의 원문은 내려받지 못합니다. 백업할 때 함께 만든 묶음을 옮겨 와 bash install.sh restore-originals 로 푸세요." ;;
      esac
    fi
    echo "4) 앱을 띄웁니다."
    restart_app="no"
    compose up -d app >/dev/null 2>&1 || fail "복원은 했지만 앱을 띄우지 못했습니다. bash install.sh 를 실행하세요."
    wait_until_up
    echo "[확인] 복원했습니다: 표 ${table_count}개, 행 ${row_count}개가 백업할 때와 같습니다. 복원한 것은 감사 기록에 남았습니다."
    echo "       로그인되어 있던 사람은 다시 로그인해야 합니다."
    if [ -n "$originals_left" ]; then
      echo "[주의] $originals_left" >&2
      exit 1
    fi
    ;;
  restore-originals)
    [ $# -eq 2 ] || { echo "쓰는 법: bash install.sh restore-originals 파일" >&2; exit 2; }
    require_installed
    require_this_version
    source_file="$2"
    case "$source_file" in /*) ;; *) source_file="$PWD/$source_file" ;; esac
    require_plain_name "$source_file"
    documents_enabled \
      || fail "이 설치는 문서 통합을 켜지 않았습니다. .env 에 TABNIT_DOCUMENTS_ENABLED=true 를 적고 bash install.sh 를 실행한 뒤 다시 하세요."
    [ -f "$source_file.originals.tar" ] || fail "백업 파일의 곁에 원문의 묶음이 없습니다: $source_file.originals.tar"
    require_originals_pair "$source_file"
    extract_originals "$source_file.originals.tar" \
      || fail "문서의 원문을 풀지 못했습니다. docker 의 상태와 디스크의 빈 곳을 확인하세요. 데이터는 건드리지 않았습니다."
    echo "[확인] 문서의 원문을 원문 폴더에 풀었습니다 (이미 있던 파일은 그대로 두었습니다). 데이터는 건드리지 않았습니다."
    ;;
  logs)
    require_installed
    compose logs --tail 200 app
    ;;
  down)
    require_installed
    compose down
    echo "[확인] 내렸습니다. 데이터는 남아 있습니다. 다시 띄우려면 bash install.sh 를 실행하세요."
    ;;
  *)
    echo "모르는 명령입니다: $1. 쓰는 법은 이 파일의 맨 위에 있습니다." >&2
    exit 2
    ;;
esac
