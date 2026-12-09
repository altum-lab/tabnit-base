#!/usr/bin/env bash
# 백업과 복원을 설치한 제품으로 처음부터 끝까지 돌려 본다 (카드 T-12, D2 AD-510, AD-520. 합격 기준 5-3).
#
# 하는 일: 배포 폴더를 설치한다 → 조작한다 (Pack 적재, 판 올리기, 조치 확정) → 백업한다 → 바꾼다 (판을 더 올리고,
# 조치를 더 확정하고, 사용자를 만든다) → 복원한다 → 복원한 상태가 백업한 때와 같은지 견준다.
#
# 견주는 것 (D4 3절 "야간의 확인"):
#   - 감사 기록을 뺀 모든 표: 행의 수와 내용의 해시가 백업한 때와 같다. 행의 수는 백업 파일의 곁의 .summary 와도 같다.
#   - 감사 기록: 백업을 시작한 줄까지가 그대로 있고 (행의 수와 내용의 해시), 그 뒤의 줄은 복원의 줄뿐이다.
#   - 백업한 뒤에 바꾼 것이 실제로 바꾼 것이었다 (바꾼 뒤에는 달랐다): 아무것도 바꾸지 않고 통과하지 않는다.
# 다르면 어느 표가 다른지 알리고 실패한다. 표의 이름은 이 스크립트에 적지 않는다 (감사 기록의 표만 적는다).
#
# 쓰는 법 (저장소의 맨 위에서):
#   bash tools/backup-restore-check.sh              배포 폴더를 만들어 (bash tools/package.sh) 돌린다
#   bash tools/backup-restore-check.sh 배포폴더      이미 만든 배포 폴더로 돌린다 (dist/tabnit-base-…-linux-…)
#
# 결과: verify/build/backup-restore-result.json (다른 곳에 두려면 환경 변수 TABNIT_CHECK_RESULT).
#       합격 기준의 실행기가 이 파일을 읽는다: TABNIT_NIGHTLY_RESULTS=verify/build bash verify/acceptance.sh
# 포트: 18443 (다른 포트는 환경 변수 TABNIT_CHECK_PORT). 끝나면 설치한 것을 지운다 (남기려면 TABNIT_CHECK_KEEP=yes).
#
# 이 PC 에 이미 설치한 Tabnit Base (Docker 의 볼륨 tabnit_db-data, tabnit_tls 나 프로젝트 tabnit 의 컨테이너)가 있으면
# 돌지 않는다: 설치 스크립트가 같은 이름을 쓰므로 그 데이터를 건드리게 된다. 개발 환경 (tabnit-dev)과는 부딪히지 않는다.
# Docker, curl, python3 가 있어야 한다. 야간에만 돈다 (.github/workflows/nightly.yml). PR 마다는 돌지 않는다.
set -Eeuo pipefail

# docker compose 가 프로젝트의 이름과 구성 파일을 이 셸의 환경 변수에서 먼저 읽는다. 그대로 두면 이 스크립트가
# 다른 프로젝트 (예: 개발 환경)에 설치하고 끝날 때 그 데이터를 지울 수 있다: 지우고 시작한다.
unset COMPOSE_PROJECT_NAME COMPOSE_FILE COMPOSE_PROFILES COMPOSE_ENV_FILES
project="tabnit"

top="$(cd "$(dirname "$0")/.." && pwd)"
port="${TABNIT_CHECK_PORT:-18443}"
result="${TABNIT_CHECK_RESULT:-$top/verify/build/backup-restore-result.json}"
pack="test-mini"
audit_table="audit_log"

fail() {
  echo "[실패] $1" >&2
  exit 1
}

# 어느 명령에서 멈췄는지 알린다: 말없이 끝나지 않는다.
trap 'echo "[실패] ${BASH_SOURCE[0]} 의 $LINENO 번째 줄에서 멈췄습니다." >&2' ERR

for tool in docker curl python3; do
  command -v "$tool" >/dev/null 2>&1 || fail "$tool 이 없습니다. 설치한 뒤 다시 실행하세요."
done
docker info >/dev/null 2>&1 || fail "Docker 가 꺼져 있습니다. 켠 뒤 다시 실행하세요."

# 이미 설치한 것이 있으면 건드리지 않는다. Docker 에 묻지 못했으면 (오류) 없다고 보지 않고 멈춘다.
require_no_installation() {
  local volumes containers
  volumes="$(docker volume ls -q)" || fail "Docker 의 볼륨을 읽지 못했습니다. 이 시험은 돌지 않습니다."
  if printf '%s\n' "$volumes" | grep -Eqx "${project}_(db-data|tls)"; then
    fail "이 PC 에 설치한 Tabnit Base 의 데이터가 있습니다 (Docker 의 볼륨 ${project}_db-data 나 ${project}_tls). 이 시험은 그 이름으로 새로 설치하므로 돌지 않습니다. 다른 PC 나 CI 에서 돌리세요."
  fi
  containers="$(docker ps -aq --filter "label=com.docker.compose.project=$project")" \
    || fail "Docker 의 컨테이너를 읽지 못했습니다. 이 시험은 돌지 않습니다."
  [ -z "$containers" ] || fail "이 PC 에 설치한 Tabnit Base 의 컨테이너가 있습니다 (프로젝트 $project). 이 시험은 돌지 않습니다."
}
require_no_installation

# 배포 폴더.
if [ $# -ge 1 ]; then
  dist="$(cd "$1" && pwd)"
else
  case "$(docker info --format '{{.Architecture}}' 2>/dev/null)" in
    x86_64 | amd64) arch="amd64" ;;
    aarch64 | arm64) arch="arm64" ;;
    *) fail "이 PC 의 CPU 를 알아내지 못했습니다. 배포 폴더를 만들어 그 경로를 주세요." ;;
  esac
  echo "0) 배포 폴더를 만듭니다 ($arch). 몇 분 걸립니다."
  mkdir -p "$top/verify/build"
  bash "$top/tools/package.sh" "$arch" >"$top/verify/build/backup-restore-package.log" 2>&1 || fail "배포 폴더를 만들지 못했습니다. verify/build/backup-restore-package.log 에서 까닭을 확인하세요."
  dist="$(ls -dt "$top"/dist/tabnit-base-*-linux-"$arch" 2>/dev/null | head -n 1 || true)"
  [ -n "$dist" ] || fail "만든 배포 폴더를 찾지 못했습니다 (dist/)."
fi
[ -f "$dist/install.sh" ] && [ -f "$dist/VERSION" ] || fail "배포 폴더가 아닙니다 (install.sh 나 VERSION 이 없습니다): $dist"
[ ! -f "$dist/.env" ] || fail "그 배포 폴더는 이미 설치에 쓴 것입니다 (.env 가 있습니다): $dist. 새로 만든 배포 폴더를 주세요."
[ -d "$dist/packs/$pack" ] || fail "배포 폴더에 시험용 Pack 이 없습니다: $dist/packs/$pack"

work="$(mktemp -d "${TMPDIR:-/tmp}/tabnit-backup-check.XXXXXX")"
installed="no"
cleanup() {
  local code=$?
  if [ "${TABNIT_CHECK_KEEP:-}" = "yes" ]; then
    echo "   (설치한 것을 남겼습니다: $work/dist. 지우려면 그 폴더에서 docker compose --env-file .env down -v)"
  else
    if [ "$installed" = "yes" ] && [ -f "$work/dist/.env" ]; then
      # 프로젝트의 이름을 적어 준다: 이 스크립트가 설치한 것만 지운다.
      docker compose -p "$project" --project-directory "$work/dist" -f "$work/dist/compose.yaml" --env-file "$work/dist/.env" \
        down -v --remove-orphans >/dev/null 2>&1 || echo "   (주의) 설치한 것을 지우지 못했습니다. docker compose -p $project down -v 로 지우세요." >&2
    fi
    rm -rf "$work"
  fi
  exit "$code"
}
trap cleanup EXIT

cp -R "$dist" "$work/dist"
here="$work/dist"
version="$(tr -d ' \n\r' < "$here/VERSION")"
base="https://localhost:$port"

# 백업 폴더를 이 사용자의 묶음에 연다고 알고 준다: 이 점검은 제 폴더 (끝나면 지운다)에 설치하고, 화면의 백업이 그 폴더를
# 쓰는 것까지 본다. 묶음이 이 사용자만의 것이 아닌 PC (개발용 Mac 따위)에서도 돌게 한다.
install() {
  (cd "$here" && TABNIT_BACKUPS_SHARED_GROUP=yes bash install.sh "$@")
}

# 설치한 데이터베이스에 묻는다. 컨테이너 안에서 붙는다: 비밀번호를 넘기지 않는다.
sql() {
  docker compose -p "$project" --project-directory "$here" -f "$here/compose.yaml" --env-file "$here/.env" \
    exec -T db psql -U tabnit -d tabnit -v ON_ERROR_STOP=1 -q -At -F "$(printf '\t')" "$@"
}

# 표마다 "이름 탭 행의 수 탭 내용의 해시" 를 한 줄씩 낸다. 있는 표를 모두 본다 (이름을 적지 않는다).
# 내용의 해시는 행을 글자로 바꿔 정렬해 이은 것의 SHA-256 이다.
snapshot() {
  # 표마다의 문장을 먼저 만들고, 그것을 한 번에 넘겨 돌린다 (한 줄씩 돌리면 안쪽의 명령이 남은 줄을 먹는다).
  sql -c "select format('select %L, count(*), coalesce(encode(sha256(convert_to(string_agg(t::text, E''\n'' order by t::text collate \"C\"), ''UTF8'')), ''hex''), ''-'') from %I.%I t;', c.relname, n.nspname, c.relname) from pg_class c join pg_namespace n on n.oid = c.relnamespace where n.nspname = 'public' and c.relkind = 'r' order by c.relname collate \"C\"" \
    > "$work/snapshot.sql"
  [ -s "$work/snapshot.sql" ] || fail "표의 목록을 읽지 못했습니다."
  sql < "$work/snapshot.sql"
}

# 감사 기록의 앞부분 (번호가 $1 까지인 줄)의 "행의 수 탭 내용의 해시".
audit_prefix() {
  sql -c "select count(*), coalesce(encode(sha256(convert_to(string_agg(t::text, E'\n' order by t.id), 'UTF8')), 'hex'), '-') from $audit_table t where t.id <= $1"
}

# 감사 기록의 뒷부분 (번호가 $1 보다 큰 줄)의 "번호 탭 기능 탭 결과".
audit_tail() {
  sql -c "select id, action, outcome from $audit_table where id > $1 order by id"
}

call() {
  # call 방식 경로 [curl 의 인자…]: 본문을 내고, 200 이 아니면 실패한다.
  local method="$1" path="$2" body status
  shift 2
  body="$(curl -ksS -X "$method" -H @"$work/auth" -o "$work/reply" -w '%{http_code}' "$@" "$base$path")" \
    || fail "제품을 부르지 못했습니다: $method $path"
  status="$body"
  [ "$status" = "200" ] || fail "$method $path 가 HTTP $status 로 답했습니다: $(head -c 400 "$work/reply")"
  cat "$work/reply"
}

upload() {
  # upload 입력자료 파일 적용일
  local outcome
  outcome="$(call POST /api/v1/editions -F "packId=$pack" -F "inputSourceId=$1" -F "effectiveDate=$3" \
    -F "file=@$here/packs/$pack/data/$2;type=text/csv" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("outcome"))')"
  [ "$outcome" = "ACCEPTED" ] || fail "판을 받아들이지 않았습니다: $2 ($outcome)"
}

# 대기인 조치 하나를 확정한다. 차례는 서버가 준 목록의 첫 대기다.
confirm_one() {
  local picked
  picked="$(call GET "/api/v1/actions?packId=$pack&status=PENDING&limit=1" | python3 -c '
import json, sys
actions = json.load(sys.stdin)["actions"]
print(json.dumps({"actionId": actions[0]["id"], "decision": "CONFIRM", "expectedRevision": actions[0]["revision"]}) if actions else "")
')"
  [ -n "$picked" ] || fail "확정할 대기 조치가 없습니다."
  call POST /api/v1/action-decisions -H 'Content-Type: application/json' --data "$picked" >/dev/null
}

echo "1) 설치합니다 (버전 $version, 포트 $port)."
# 배포 폴더를 만드는 동안 설치가 생겼을 수 있다: 설치하기 바로 앞에서 한 번 더 본다. 구성의 프로젝트 이름도 본다.
require_no_installation
grep -Eq "^name: $project\$" "$here/compose.yaml" \
  || fail "배포 폴더의 구성 (compose.yaml)의 프로젝트 이름이 $project 가 아닙니다. 이 시험은 돌지 않습니다."
installed="yes"
TABNIT_HOST=localhost TABNIT_PORT="$port" install >"$work/install.log" 2>&1 \
  || { tail -n 20 "$work/install.log" >&2; fail "설치하지 못했습니다."; }

echo "2) 조작합니다: 토큰을 만들고, Pack 을 적재하고, 판을 올리고, 조치를 확정합니다."
# 토큰의 값은 화면에 내지 않고 파일에도 남기지 않는다.
# (끝까지 읽는다: 먼저 읽기를 끝내면 앞의 명령이 끊긴 것으로 끝난다. 토큰은 표준 출력에만 나온다: 오류의 글만 파일에 둔다.)
made="$(install token backup-check READ,EDITION_WRITE,ACTION_DECIDE,PACK_MANAGE 2>"$work/token.log")" \
  || { tail -n 20 "$work/token.log" >&2; fail "토큰을 만들지 못했습니다."; }
token="$(printf '%s\n' "$made" | awk 'found && value == "" { value = $0 } /토큰의 값/ { found = 1 } END { print value }')"
made=""
[ -n "$token" ] || fail "토큰을 만들지 못했습니다 (만든 명령의 답에서 값을 읽지 못했습니다)."
# 요청의 머리말은 이 사용자만 읽는 파일로 넘긴다: 명령의 인자에 토큰이 남지 않는다. 끝나면 폴더째 지운다.
(umask 077 && printf 'Authorization: Bearer %s\n' "$token" > "$work/auth")
token=""
call POST /api/v1/pack-loads -H 'Content-Type: application/json' --data "{\"packId\": \"$pack\"}" >/dev/null
upload program program-v1.csv 2026-01-01
upload guideline guideline-v1.csv 2026-01-01
upload guideline-program guideline-program-v1.csv 2026-01-01
upload partner-health partner-health-v1.csv 2026-01-01
upload partner-private partner-private-v1.csv 2026-01-01
upload team team-v1.csv 2026-01-01
upload guideline guideline-v2.csv 2026-03-01
confirm_one

echo "3) 백업합니다."
install backup "$here/backups/check.dump" >"$work/backup.log" 2>&1 \
  || { tail -n 20 "$work/backup.log" >&2; fail "백업하지 못했습니다."; }
[ -s "$here/backups/check.dump" ] && [ -s "$here/backups/check.dump.summary" ] || fail "백업 파일이나 .summary 가 없습니다."
# 백업한 때의 상태. 백업 파일에는 백업을 시작한 줄까지가 들어 있다 (성공의 줄은 뜬 뒤에 남는다).
started="$(sql -c "select max(id) from $audit_table where action = 'backup' and outcome = 'STARTED'")"
[ -n "$started" ] || fail "감사 기록에서 백업을 시작한 줄을 찾지 못했습니다."
snapshot > "$work/at-backup.tsv"
[ -s "$work/at-backup.tsv" ] || fail "백업한 때의 상태를 뜨지 못했습니다."
audit_prefix "$started" > "$work/at-backup.audit"

echo "4) 바꿉니다: 판을 더 올리고, 조치를 더 확정하고, 사용자를 만듭니다."
upload program program-v2.csv 2026-03-01
upload guideline-program guideline-program-v2.csv 2026-03-01
confirm_one
# 비밀번호는 만들어 쓰고 버린다: 화면에도 파일에도 남기지 않는다.
TABNIT_NEW_USER_PASSWORD="$(python3 -c 'import secrets; print(secrets.token_hex(16))')" install user backup-check-later DATA_MANAGER \
  >"$work/user.log" 2>&1 || { tail -n 20 "$work/user.log" >&2; fail "사용자를 만들지 못했습니다."; }
snapshot > "$work/changed.tsv"

echo "5) 복원합니다."
TABNIT_RESTORE_CONFIRM=yes install restore "$here/backups/check.dump" >"$work/restore.log" 2>&1 \
  || { tail -n 20 "$work/restore.log" >&2; fail "복원하지 못했습니다."; }
snapshot > "$work/restored.tsv"
audit_prefix "$started" > "$work/restored.audit"
audit_tail "$started" > "$work/restored.tail"

echo "6) 복원한 상태를 백업한 때와 견줍니다."
commit="$(git -C "$top" rev-parse HEAD 2>/dev/null || echo unknown)"
dirty="no"
[ -z "$(git -C "$top" status --porcelain 2>/dev/null)" ] || dirty="yes"
mkdir -p "$(dirname "$result")"
python3 "$top/tools/backup_restore_compare.py" --at-backup "$work/at-backup.tsv" --changed "$work/changed.tsv" \
  --restored "$work/restored.tsv" --summary "$here/backups/check.dump.summary" --audit-table "$audit_table" \
  --audit-at-backup "$work/at-backup.audit" --audit-restored "$work/restored.audit" --audit-tail "$work/restored.tail" \
  --version "$version" --commit "$commit" --dirty "$dirty" --ran-at "$(date -u +%Y-%m-%dT%H:%M:%SZ)" --out "$result"

# ── 화면의 백업과 복원 (카드 E-36, D2 AD-564) ─────────────────────────────────────────────────
# 같은 설치에서 화면이 부르는 API 로 한 번 더 돌린다: 앱의 이미지에 든 pg_dump, pg_restore 로 뜨고, 따로 넣어 확인한 뒤
# 바꿔 끼우고, 앱이 스스로 다시 뜨는 것까지. 위의 결과 파일 (합격 기준 5-3)에는 넣지 않는다: 다르면 여기서 실패로 끝난다.
echo "7) 화면의 백업과 복원을 돌립니다 (시스템 운영자로 로그인해 API 를 부른다)."
jar="$work/cookies"
# 비밀번호는 만들어 쓰고 버린다. 명령의 인자에 남기지 않는다: 이 사용자만 읽는 파일로 넘긴다.
operator_password="$(python3 -c 'import secrets; print(secrets.token_hex(16))')"
TABNIT_NEW_USER_PASSWORD="$operator_password" install user backup-check-operator SYSTEM_OPERATOR \
  >"$work/operator.log" 2>&1 || { tail -n 20 "$work/operator.log" >&2; fail "시스템 운영자를 만들지 못했습니다."; }
(umask 077 && printf '{"loginId": "backup-check-operator", "password": "%s"}' "$operator_password" > "$work/login.json")
operator_password=""

xsrf() {
  awk '$6 == "XSRF-TOKEN" { print $7 }' "$jar" | tail -n 1
}

# session_call 방식 경로 [curl 의 인자…]: 로그인한 세션으로 부른다. 본문을 내고, 200 이 아니면 실패한다.
session_call() {
  local method="$1" path="$2" status
  shift 2
  status="$(curl -ksS -X "$method" -b "$jar" -c "$jar" -H "X-XSRF-TOKEN: $(xsrf)" -o "$work/reply" -w '%{http_code}' "$@" "$base$path")" \
    || fail "제품을 부르지 못했습니다: $method $path"
  [ "$status" = "200" ] || fail "$method $path 가 HTTP $status 로 답했습니다: $(head -c 400 "$work/reply")"
  cat "$work/reply"
}

sign_in() {
  rm -f "$jar"
  curl -ksS -b "$jar" -c "$jar" -o /dev/null "$base/api/v1/session" || fail "제품에 닿지 못했습니다."
  session_call POST /api/v1/session -H 'Content-Type: application/json' --data @"$work/login.json" >/dev/null
}

# 감사 기록을 뺀 표의 상태. 화면의 백업은 앱이 켜진 채로 뜨므로 감사 기록은 그 사이에도 는다.
# 스키마 변경 파일의 적용 기록은 행의 수만 본다: 화면의 복원은 백업에서 자료만 꺼내 이 버전의 깨끗한 데이터베이스에 옮겨
# 담으므로 (D2 AD-564 의 (자)), 그 기록은 깨끗한 쪽의 것이다 (적용한 때가 다르다).
without_audit() {
  snapshot | awk -F "$(printf '\t')" -v OFS="$(printf '\t')" -v audit="$audit_table" \
    '$1 == "flyway_schema_history" { print $1, $2; next } $1 != audit'
}

sign_in
listed="$(session_call GET /api/v1/backups)"
printf '%s' "$listed" | python3 -c '
import json, sys
found = json.load(sys.stdin)
assert found["enabled"] is True, "화면의 백업이 켜져 있지 않습니다"
assert found["restoresRestart"] is True, "복원한 뒤에 다시 뜨는 설치가 아닙니다"
names = [backup["name"] for backup in found["backups"]]
assert "check.dump" in names, "스크립트로 뜬 백업이 화면의 목록에 없습니다: %s" % names
' || fail "화면의 백업의 목록이 기대와 다릅니다."

screen_backup="$(session_call POST /api/v1/backups | python3 -c 'import json,sys; print(json.load(sys.stdin)["name"])')"
[ -s "$here/backups/$screen_backup" ] && [ -s "$here/backups/$screen_backup.summary" ] \
  || fail "화면으로 뜬 백업의 파일이나 .summary 가 배포 폴더의 backups/ 에 없습니다: $screen_backup"
# 곁의 파일의 지문이 뜬 파일의 것이다. 내려받은 것도 같은 바이트다.
recorded="$(sed -n 's/^sha256=//p' "$here/backups/$screen_backup.summary" | head -n 1)"
actual="$(python3 -c 'import hashlib,sys; print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$here/backups/$screen_backup")"
[ "$recorded" = "$actual" ] || fail "화면으로 뜬 백업의 지문이 .summary 와 다릅니다."
curl -ksS -b "$jar" -c "$jar" -o "$work/downloaded.dump" "$base/api/v1/backup-files?name=$screen_backup&part=DUMP" \
  || fail "백업 파일을 내려받지 못했습니다."
downloaded="$(python3 -c 'import hashlib,sys; print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$work/downloaded.dump")"
[ "$downloaded" = "$recorded" ] || fail "내려받은 백업 파일이 서버의 것과 다릅니다."
without_audit > "$work/screen-at-backup.tsv"

# 바꾼다: 판을 올리고 사용자를 만든다.
upload program program-v2.csv 2026-03-01
TABNIT_NEW_USER_PASSWORD="$(python3 -c 'import secrets; print(secrets.token_hex(16))')" install user backup-check-screen DATA_MANAGER \
  >"$work/user2.log" 2>&1 || { tail -n 20 "$work/user2.log" >&2; fail "사용자를 만들지 못했습니다."; }
without_audit > "$work/screen-changed.tsv"
! cmp -s "$work/screen-at-backup.tsv" "$work/screen-changed.tsv" || fail "백업한 뒤에 바꾼 것이 저장소에 보이지 않습니다. 이 확인은 뜻이 없습니다."

# 확인의 이름이 다르면 하지 않는다.
status="$(curl -ksS -X POST -b "$jar" -c "$jar" -H "X-XSRF-TOKEN: $(xsrf)" -H 'Content-Type: application/json' -o "$work/reply" \
  -w '%{http_code}' --data "{\"name\": \"$screen_backup\", \"confirmName\": \"wrong.dump\"}" "$base/api/v1/backup-restores")"
[ "$status" = "400" ] || fail "확인의 이름이 다른 복원을 거부하지 않았습니다 (HTTP $status)."

session_call POST /api/v1/backup-restores -H 'Content-Type: application/json' \
  --data "{\"name\": \"$screen_backup\", \"confirmName\": \"$screen_backup\"}" > "$work/restored.json"
python3 -c '
import json, sys
done = json.load(open(sys.argv[1]))
assert done["restarting"] is True, "복원한 뒤에 다시 뜬다고 답하지 않았습니다"
' "$work/restored.json" || fail "복원의 답이 기대와 다릅니다."

# 앱이 스스로 끝나고 다시 뜬다. 내려간 것을 본 뒤에 다시 뜨기를 기다린다 (내려가기 전에 떠 있는 것을 다시 뜬 것으로 보지 않는다).
went_down="no"
for _ in $(seq 1 30); do
  if ! curl -ksS -o /dev/null --max-time 2 "$base/api/v1/session" 2>/dev/null; then
    went_down="yes"
    break
  fi
  sleep 1
done
[ "$went_down" = "yes" ] || fail "복원한 뒤에 앱이 다시 뜨지 않았습니다 (30초 동안 내려가지 않았습니다)."
came_up="no"
for _ in $(seq 1 120); do
  # 답이 오면 뜬 것이다 (로그인하지 않았으므로 답의 코드는 보지 않는다).
  if curl -ksS -o /dev/null --max-time 2 "$base/api/v1/session" 2>/dev/null; then
    came_up="yes"
    break
  fi
  sleep 1
done
[ "$came_up" = "yes" ] || fail "복원한 뒤에 앱이 2분 안에 다시 뜨지 않았습니다. docker compose logs app 을 확인하세요."

without_audit > "$work/screen-restored.tsv"
if ! cmp -s "$work/screen-at-backup.tsv" "$work/screen-restored.tsv"; then
  diff "$work/screen-at-backup.tsv" "$work/screen-restored.tsv" | cut -f 1,2 | head -n 20 >&2 || true
  fail "화면으로 복원한 상태가 백업한 때와 다릅니다 (위는 다른 표와 행의 수)."
fi
# 복원한 것이 복원한 저장소의 감사 기록에 남았다. 로그인은 끊겼다: 다시 로그인해야 한다.
restored_line="$(sql -c "select count(*) from $audit_table where action = 'restore' and outcome = 'SUCCESS' and actor = 'backup-check-operator' and target = 'file=$screen_backup'")"
[ "$restored_line" = "1" ] || fail "화면으로 복원한 것이 감사 기록에 남지 않았습니다."
status="$(curl -ksS -b "$jar" -o /dev/null -w '%{http_code}' "$base/api/v1/backups")"
[ "$status" = "401" ] || fail "복원한 뒤에도 앞의 로그인이 살아 있습니다 (HTTP $status)."
# 스크립트로 뜬 백업을 화면으로 뜬 것과 같은 길로 읽을 수 있다 (같은 꼴이다).
sign_in
session_call GET /api/v1/backups | python3 -c '
import json, sys
found = {backup["name"]: backup for backup in json.load(sys.stdin)["backups"]}
assert found["check.dump"]["restorable"] is True, "스크립트로 뜬 백업을 화면이 복원할 수 없다고 봅니다: %s" % found["check.dump"]
' || fail "스크립트로 뜬 백업을 화면이 읽지 못했습니다."
echo "[확인] 화면의 백업과 복원: 뜬 것으로 복원한 상태가 백업한 때와 같고, 앱이 다시 떴고, 감사 기록에 남았습니다."


# ── 문서 통합을 켠 설치의 원문의 백업과 복원 (카드 M-09, D2 AD-606) ─────────────────────────────────
# 같은 설치에서 문서 통합 (30 기능 밖의 여섯째 묶음. 기본은 꺼짐)을 켜 본다. 위의 결과 파일 (합격 기준 5-3)에는 넣지
# 않는다: 다르면 여기서 실패로 끝난다. 위의 걸음들은 꺼진 채로 돌았다: 꺼져 있으면 지금과 같다는 것을 먼저 본다.
echo "8) 문서 통합을 켜고 (기본은 꺼짐) 원문의 백업과 복원을 봅니다."
[ ! -e "$here/documents" ] || fail "문서 통합을 켜지 않았는데 원문의 폴더가 생겼습니다: $here/documents"
if ls "$here"/backups/*.originals.* >/dev/null 2>&1; then
  fail "문서 통합을 켜지 않았는데 백업의 곁에 원문의 묶음이 생겼습니다."
fi
session_call GET /api/v1/session | python3 -c '
import json, sys
assert json.load(sys.stdin)["documentsEnabled"] is False, "문서 통합을 켜지 않았는데 켜져 있다고 답합니다"
' || fail "꺼져 있는 설치가 문서 통합이 켜져 있다고 답했습니다."

wait_for_app() {
  local up="no"
  for _ in $(seq 1 120); do
    if curl -ksS -o /dev/null --max-time 2 "$base/api/v1/session" 2>/dev/null; then
      up="yes"
      break
    fi
    sleep 1
  done
  [ "$up" = "yes" ] || fail "앱이 2분 안에 뜨지 않았습니다. docker compose logs app 을 확인하세요."
}

# 원문의 폴더를 앱의 컨테이너에서 앱의 사용자로 다룬다 (설치 스크립트가 원문을 묶고 푸는 길과 같다).
in_documents() {
  docker compose -p "$project" --project-directory "$here" -f "$here/compose.yaml" -f "$here/compose.documents.yaml" \
    --env-file "$here/.env" --progress quiet run --rm --no-deps -T --entrypoint sh app -c "$1"
}

printf 'TABNIT_DOCUMENTS_ENABLED=true\n' >> "$here/.env"
install >"$work/install-documents.log" 2>&1 \
  || { tail -n 20 "$work/install-documents.log" >&2; fail "문서 통합을 켜고 다시 띄우지 못했습니다."; }
wait_for_app
sign_in
session_call GET /api/v1/session | python3 -c '
import json, sys
assert json.load(sys.stdin)["documentsEnabled"] is True, "문서 통합을 켰는데 꺼져 있다고 답합니다"
' || fail "문서 통합을 켠 설치가 꺼져 있다고 답했습니다."
[ -d "$here/documents" ] || fail "문서 통합을 켰는데 원문의 폴더가 없습니다: $here/documents"

# 지어낸 원문 하나를 앱이 두는 꼴 (폴더 아래의 파일)로 둔다. 앱의 사용자가 그 폴더에 쓸 수 있는지도 함께 본다.
in_documents 'mkdir -p /app/documents/ab && printf %s 지어낸-원문 > /app/documents/ab/cd' \
  || fail "앱의 사용자가 원문의 폴더에 쓰지 못했습니다."
install backup "$here/backups/with-originals.dump" >"$work/backup-documents.log" 2>&1 \
  || { tail -n 20 "$work/backup-documents.log" >&2; fail "문서 통합을 켠 설치를 백업하지 못했습니다."; }
[ -s "$here/backups/with-originals.dump" ] && [ -s "$here/backups/with-originals.dump.summary" ] \
  && [ -s "$here/backups/with-originals.dump.originals.tar" ] && [ -s "$here/backups/with-originals.dump.originals.summary" ] \
  || fail "백업 파일의 곁에 원문의 묶음이나 그 요약이 없습니다."
grep -qx 'files=1' "$here/backups/with-originals.dump.originals.summary" \
  || fail "원문의 묶음의 요약에 원문의 수가 1 이 아닙니다: $(cat "$here/backups/with-originals.dump.originals.summary")"

# 원문을 없애고 복원한다: 원문이 돌아와야 한다.
in_documents 'rm -r /app/documents/ab' || fail "원문을 치우지 못했습니다."
TABNIT_RESTORE_CONFIRM=yes install restore "$here/backups/with-originals.dump" >"$work/restore-documents.log" 2>&1 \
  || { tail -n 20 "$work/restore-documents.log" >&2; fail "문서 통합을 켠 설치를 복원하지 못했습니다."; }
[ "$(in_documents 'cat /app/documents/ab/cd')" = "지어낸-원문" ] || fail "복원한 뒤에 원문이 돌아오지 않았습니다."
# 원문의 묶음이 상했으면 아무것도 바꾸기 전에 멈춘다.
printf 'x' >> "$here/backups/with-originals.dump.originals.tar"
if TABNIT_RESTORE_CONFIRM=yes install restore "$here/backups/with-originals.dump" >"$work/restore-broken.log" 2>&1; then
  fail "원문의 묶음이 상했는데 복원했습니다."
fi
grep -q "원문의 묶음이 상했습니다" "$work/restore-broken.log" || { tail -n 5 "$work/restore-broken.log" >&2; fail "상한 원문의 묶음을 알리지 않았습니다."; }
# 화면의 목록은 곁의 파일이 늘어도 그 백업을 그대로 읽는다.
wait_for_app
sign_in
session_call GET /api/v1/backups | python3 -c '
import json, sys
found = {backup["name"]: backup for backup in json.load(sys.stdin)["backups"]}
assert found["with-originals.dump"]["restorable"] is True, "원문의 묶음이 곁에 있는 백업을 화면이 읽지 못합니다: %s" % found.get("with-originals.dump")
assert not [name for name in found if "originals" in name.replace("with-originals.dump", "")], "원문의 묶음이 백업의 목록에 보입니다"
' || fail "원문의 묶음이 곁에 있는 백업을 화면이 읽지 못했습니다."

# 화면의 백업도 원문을 묶는다 (카드 M-20, D2 AD-615): 앱이 라이브러리 없이 만든 묶음이 설치 스크립트의 것과 같은 한 벌이다.
screen_documents="$(session_call POST /api/v1/backups | python3 -c '
import json, sys
made = json.load(sys.stdin)
assert made["originalFiles"] == 1, "화면으로 뜬 백업의 원문의 수가 1 이 아닙니다: %s" % made
print(made["name"])')" || fail "문서 통합을 켠 설치에서 화면으로 백업하지 못했습니다."
[ -s "$here/backups/$screen_documents.originals.tar" ] && [ -s "$here/backups/$screen_documents.originals.summary" ] \
  || fail "화면으로 뜬 백업의 곁에 원문의 묶음이나 그 요약이 없습니다: $screen_documents"
grep -qx 'files=1' "$here/backups/$screen_documents.originals.summary" \
  || fail "화면으로 뜬 원문의 묶음의 요약에 원문의 수가 1 이 아닙니다."
recorded="$(sed -n 's/^sha256=//p' "$here/backups/$screen_documents.originals.summary" | head -n 1)"
actual="$(python3 -c 'import hashlib,sys; print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$here/backups/$screen_documents.originals.tar")"
[ "$recorded" = "$actual" ] || fail "화면으로 뜬 원문의 묶음의 지문이 요약에 적힌 것과 다릅니다."

# 화면으로 복원하면 없어진 원문이 돌아온다. 앱이 다시 뜬다.
in_documents 'rm -r /app/documents/ab' || fail "원문을 치우지 못했습니다."
session_call POST /api/v1/backup-restores -H 'Content-Type: application/json' \
  --data "{\"name\": \"$screen_documents\", \"confirmName\": \"$screen_documents\"}" > "$work/restored-documents.json"
python3 -c '
import json, sys
done = json.load(open(sys.argv[1]))
assert done["originals"]["code"] == "RESTORED" and done["originals"]["extracted"] == 1, "화면의 복원이 원문을 풀지 않았습니다: %s" % done
' "$work/restored-documents.json" || fail "화면의 복원의 답에서 원문을 푼 것이 기대와 다릅니다."
went_down="no"
for _ in $(seq 1 30); do
  if ! curl -ksS -o /dev/null --max-time 2 "$base/api/v1/session" 2>/dev/null; then
    went_down="yes"
    break
  fi
  sleep 1
done
[ "$went_down" = "yes" ] || fail "화면으로 복원한 뒤에 앱이 다시 뜨지 않았습니다 (30초 동안 내려가지 않았습니다)."
wait_for_app
[ "$(in_documents 'cat /app/documents/ab/cd')" = "지어낸-원문" ] || fail "화면으로 복원한 뒤에 원문이 돌아오지 않았습니다."

# 화면으로 뜬 것을 설치 스크립트로 복원한다 (앱이 만든 묶음을 tar 가 푼다): 어느 쪽으로 뜬 것이든 어느 쪽으로든 복원된다.
in_documents 'rm -r /app/documents/ab' || fail "원문을 치우지 못했습니다."
TABNIT_RESTORE_CONFIRM=yes install restore "$here/backups/$screen_documents" >"$work/restore-screen-made.log" 2>&1 \
  || { tail -n 20 "$work/restore-screen-made.log" >&2; fail "화면으로 뜬 백업을 설치 스크립트로 복원하지 못했습니다."; }
[ "$(in_documents 'cat /app/documents/ab/cd')" = "지어낸-원문" ] || fail "화면으로 뜬 백업을 스크립트로 복원한 뒤에 원문이 돌아오지 않았습니다."

# 이 사용자가 지울 수 있게 원문의 폴더를 비운다 (앱의 사용자가 만든 것이다).
in_documents 'rm -rf /app/documents/ab' || true
echo "[확인] 문서 통합: 꺼져 있을 때는 폴더도 묶음도 없고, 켜면 원문이 백업의 곁에 묶이고 복원하면 돌아옵니다. 화면의 백업과 복원도 원문을 담고, 화면으로 뜬 것을 스크립트로 복원합니다."
