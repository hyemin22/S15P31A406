#!/usr/bin/env bash
# 표준 파이프라인 단계 스크립트(infra/jenkins/ci) 중 Docker 없이 확인할 수 있는 부분의 테스트입니다.
# - verify.sh: 개발 규칙과 상관없이 모두 검사, 표준 템플릿 구조 검사와 앱 종류 판정, 앱 DB 마이그레이션 정적 검사,
#   Lint 설정 보호(G-04)와 허용 목록·템플릿 일치, 비밀정보(G-01)·주민등록번호(G-15) 판정(Trivy는 가짜)
# - lint.sh: Lint 도구 결과의 실패·경고 판정, Lint 끄기 주석(docker는 가짜)
# - security-scan.sh: 취약점 판정(고칠 버전이 있는 CRITICAL·HIGH만 실패), 취약점 DB 갱신 실패 경고, 빌드 로그의 결과 줄(DEP-17)(Trivy는 가짜)
# - publish-scan.sh: 공개 요청 보안 검사 결과(HOOK-05) 본문과 ERROR 보내기(docker·curl은 가짜)
# - test.sh: 개발 규칙 설정과 상관없이 테스트 실행(docker는 가짜)
# - lib.sh의 limit_log: 로그 상한
# - thumbnail.sh: 썸네일 촬영 입력 검사, 결과 검사, 업로드(docker·curl은 가짜)
# 실행: bash infra/jenkins/tests/ci_test.sh  (저장소 어디서든, bash·git·jq가 필요합니다)
# 실제 Docker로 Trivy·Lint 도구까지 돌려 보려면 GSCODE_CI_TEST_DOCKER=1을 붙입니다(인터넷 연결 필요, 몇 분 걸림).
set -uo pipefail

ROOT=$(cd "$(dirname "$0")/../../.." && pwd)
CI="$ROOT/infra/jenkins/ci"
TEMPLATES="$ROOT/development-guardrail/templates"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
passed=0
failed=0
REAL_PATH=$PATH

check() {
  local name=$1
  shift
  if "$@"; then
    passed=$((passed + 1))
  else
    failed=$((failed + 1))
    echo "실패: $name" >&2
  fi
}

# 가짜 docker입니다. 인자를 FAKE_LOG에 남기고, Trivy·Lint 도구의 결과는 FAKE_* 파일과 종료 코드로 돌려줍니다.
# 표준 입력(tar·jar)은 끝까지 읽어 넘기는 쪽이 끊기지 않게 합니다.
FAKE_BIN="$WORK/fake-bin"
FAKE_DIR="$WORK/fake"
mkdir -p "$FAKE_BIN" "$FAKE_DIR"
echo '{}' >"$FAKE_DIR/empty.json"
cat >"$FAKE_BIN/docker" <<'STUB'
#!/usr/bin/env bash
args="$*"
printf '%s\n' "$args" >>"${FAKE_LOG:-/dev/null}"
[ "$1" = run ] || exit 0
if [[ $args == *"head -c "*"/w/.gscode-lint/"* ]]; then
  name=${args##*/w/.gscode-lint/}
  cat "${FAKE_LINT_DIR:-/nonexistent}/${name%% *}" 2>/dev/null
  exit 0
fi
[ -t 0 ] || cat >/dev/null
env | grep -q '^TRIVY_PASSWORD=' && echo "${TRIVY_PASSWORD:-}" >"${FAKE_ENV_LOG:-/dev/null}"
case "$args" in
  *"--scanners secret"*) cat "${FAKE_SECRETS:-$FAKE_DIR/empty.json}" ;;
  *download-db-only*) exit "${FAKE_DB_STATUS:-0}" ;;
  *"trivy version"*) echo '{"Version":"0.76.1","VulnerabilityDB":{"UpdatedAt":"2026-11-04T00:00:00Z"}}' ;;
  *"trivy fs"*) cat "${FAKE_LOCKFILE:-$FAKE_DIR/empty.json}" ;;
  *"trivy image"*) cat "${FAKE_IMAGE:-$FAKE_DIR/empty.json}" ;;
  *"npx --no-install oxlint"*) exit "${FAKE_OXLINT_STATUS:-0}" ;;
  *"npx --no-install eslint"*) exit "${FAKE_ESLINT_STATUS:-0}" ;;
  *ktlint.jar*) exit "${FAKE_KTLINT_STATUS:-0}" ;;
esac
exit 0
STUB
chmod +x "$FAKE_BIN/docker"
export FAKE_DIR
export PATH="$FAKE_BIN:$PATH"

# 템플릿을 복사해 커밋한 작업 공간을 만듭니다. 이후 인자는 커밋 전에 실행할 변경입니다.
make_workspace() {
  local name=$1 template=$2
  shift 2
  local ws="$WORK/$name"
  mkdir -p "$ws/src"
  (cd "$TEMPLATES/$template" && tar --exclude=node_modules --exclude=dist --exclude=build --exclude=.gradle -cf - .) | tar -xf - -C "$ws/src"
  (
    cd "$ws/src" || exit 1
    "$@"
    git init -q
    git add -A
    git -c user.name=test -c user.email=test@example.com commit -qm test
  )
  echo "$ws"
}

# verify.sh를 실행하고 출력과 종료 코드를 남깁니다.
run_verify() {
  local ws=$1 app_type=$2
  (
    cd "$ws" || exit 1
    CI_APP_JOB=test-1 CI_BUILD_NAME=test-1-1 CI_STATE="$ws/.gscode" APP_TYPE=$app_type \
      bash "$CI/verify.sh" >"$ws/out.log" 2>&1
  )
  echo $? >"$ws/status"
}

status_is() { [ "$(cat "$1/status")" = "$2" ]; }
kind_is() { [ "$(cat "$1/.gscode/app-kind" 2>/dev/null)" = "$2" ]; }
output_has() { grep -q -- "$2" "$1/out.log"; }
mkdir_state() { mkdir -p "$1/.gscode"; }

ws=$(make_workspace fullstack fullstack true); mkdir_state "$ws"; run_verify "$ws" FE_BE
check "fullstack 템플릿은 FE_BE로 통과하고 컨테이너 앱이다" status_is "$ws" 0
check "fullstack 템플릿의 산출물은 container" kind_is "$ws" container

ws=$(make_workspace fullstack-db fullstack true); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB
check "fullstack 템플릿은 FE_BE_DB로도 통과한다" status_is "$ws" 0

ws=$(make_workspace frontend frontend true); mkdir_state "$ws"; run_verify "$ws" STATIC_WEBSITE
check "frontend 템플릿은 STATIC_WEBSITE로 통과한다" status_is "$ws" 0
check "frontend 템플릿의 산출물은 static" kind_is "$ws" static

ws=$(make_workspace manual frontend true); mkdir_state "$ws"; run_verify "$ws" ''
check "APP_TYPE이 없으면 gscode.yaml의 type을 따른다" kind_is "$ws" static

ws=$(make_workspace mismatch fullstack true); mkdir_state "$ws"; run_verify "$ws" STATIC_WEBSITE
check "앱 타입과 gscode.yaml이 다르면 실패한다" status_is "$ws" 1
check "타입 불일치는 G-04와 되돌릴 값을 알려 준다" output_has "$ws" "gscode.yaml의 type을 frontend 로 되돌려 줘"
check "구조화 실패는 규칙과 위치를 JSON으로 남긴다" jq -e -s '.[0].ruleId == "G-04" and .[0].location.path == "gscode.yaml" and .[0].secretExposed == false' "$ws/.gscode/failures.jsonl"
check "실패하면 앱 종류를 남기지 않는다" test ! -f "$ws/.gscode/app-kind"

ws=$(make_workspace no-lock frontend rm frontend/package-lock.json); mkdir_state "$ws"; run_verify "$ws" STATIC_WEBSITE
check "package-lock.json이 없으면 실패한다" output_has "$ws" "위치: frontend/package-lock.json"

ws=$(make_workspace no-gradlew fullstack rm backend/gradlew); mkdir_state "$ws"; run_verify "$ws" FE_BE
check "컨테이너 앱에 gradlew가 없으면 실패한다" output_has "$ws" "위치: backend/gradlew"

ws=$(make_workspace no-manifest frontend rm gscode.yaml); mkdir_state "$ws"; run_verify "$ws" STATIC_WEBSITE
check "gscode.yaml이 없으면 실패한다" output_has "$ws" "GSCode 매니페스트가 없습니다"

ws=$(make_workspace bad-type frontend sed -i 's/^type: frontend/type: react/' gscode.yaml); mkdir_state "$ws"; run_verify "$ws" ''
check "표준 템플릿 값이 아닌 type은 실패한다" output_has "$ws" "type(react)은 표준 템플릿 값"

ws=$(make_workspace symlink frontend ln -s /etc/passwd frontend/leak); mkdir_state "$ws"; run_verify "$ws" STATIC_WEBSITE
check "심볼릭 링크가 있으면 실패한다" output_has "$ws" "위치: frontend/leak"

ws=$(make_workspace two-violations frontend sh -c 'rm frontend/package.json frontend/package-lock.json'); mkdir_state "$ws"; run_verify "$ws" STATIC_WEBSITE
check "위반을 모두 모아 건수를 알려 준다" output_has "$ws" "위반 2건"

ws=$(make_workspace fe-only frontend true); mkdir_state "$ws"; run_verify "$ws" FE_ONLY
check "표준 템플릿이 없는 FE_ONLY는 실패한다" output_has "$ws" "지원하지 않는 앱 타입입니다: FE_ONLY"

# 구조 검사(G-04)에 이어 앱 DB 마이그레이션 정적 검사(G-14)를 실행합니다.
M=backend/src/main/resources/db/migration
APP=backend/src/main/resources/application.yaml
ws=$(make_workspace g14-template fullstack true); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB
check "G-14: fullstack 템플릿은 그대로 통과한다" status_is "$ws" 0
check "G-14: 구조 검사 결과(앱 종류)를 그대로 남긴다" kind_is "$ws" container

ws=$(make_workspace g14-ok fullstack sh -c "mkdir -p $M && printf 'CREATE TABLE item (id BIGINT);
CREATE INDEX item_idx ON item (id);
-- VACUUM은 주석이면 괜찮다
' >$M/V1__init.sql && printf 'CREATE FUNCTION f() RETURNS int AS \$\$
BEGIN
  RETURN 1;
END;
\$\$ LANGUAGE plpgsql;
' >$M/V2__fn.sql"); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB
check "G-14: 트랜잭션 안의 SQL 마이그레이션은 통과한다" status_is "$ws" 0

ws=$(make_workspace g14-tx fullstack sh -c "mkdir -p $M && printf 'CREATE INDEX CONCURRENTLY i ON t (id);
VACUUM t;
BEGIN;
COMMIT;
GRANT SELECT ON t TO x;
' >$M/V1__bad.sql"); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB
check "G-14: 트랜잭션 밖 문장은 실패한다" status_is "$ws" 1
check "G-14: 위반 줄마다 G-14로 알려 준다" output_has "$ws" "위반 5건"
check "G-14: 실패는 G-14와 줄 번호를 JSON으로 남긴다" jq -e -s '.[0].ruleId == "G-14" and .[0].location.path == "'"$M"'/V1__bad.sql" and .[0].location.line == 1' "$ws/.gscode/failures.jsonl"

ws=$(make_workspace g14-ddl fullstack sed -i 's/ddl-auto: none/ddl-auto: update/; s/group: true/group: false/' "$APP"); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB
check "G-14: ddl-auto update와 group false는 실패한다" output_has "$ws" "위반 2건"
check "G-14: ddl-auto 위반을 알려 준다" output_has "$ws" "ddl-auto는 none·validate만"

ws=$(make_workspace g14-validate fullstack sed -i 's/ddl-auto: none/ddl-auto: validate/' "$APP"); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB
check "G-14: ddl-auto validate는 통과한다" status_is "$ws" 0

ws=$(make_workspace g14-files fullstack sh -c "mkdir -p $M && touch $M/R__view.sql $M/V1__a.sql.conf"); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB
check "G-14: V<번호>__<설명>.sql 외의 마이그레이션 파일은 실패한다" output_has "$ws" "위반 2건"

ws=$(make_workspace g14-structure fullstack sh -c "rm backend/gradlew && mkdir -p $M && printf 'VACUUM;
' >$M/V1__v.sql"); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB
check "G-14: 구조 위반과 G-14 위반을 함께 알려 준다" status_is "$ws" 1
check "G-14: 구조 위반도 알려 준다" output_has "$ws" "위치: backend/gradlew"
check "G-14: G-14 위반도 알려 준다" output_has "$ws" "\[G-14\]"

ws=$(make_workspace g14-frontend frontend true); mkdir_state "$ws"; run_verify "$ws" STATIC_WEBSITE
check "G-14: 정적 앱은 G-14 검사 없이 통과한다" status_is "$ws" 0

# 개발 규칙과 상관없이 모두 검사합니다(ADR 0040). 예전 플랫폼이 규칙 버전(POLICY_REF·CHECK_REF)이나 CHECKED_RULES를 보내도 무시합니다.
ws=$(make_workspace ignore-checked-rules fullstack sh -c "rm backend/gradlew && mkdir -p $M && printf 'VACUUM;
' >$M/V1__v.sql"); mkdir_state "$ws"
(
  cd "$ws" || exit 1
  CI_APP_JOB=test-1 CI_BUILD_NAME=test-1-1 CI_STATE="$ws/.gscode" APP_TYPE=FE_BE_DB POLICY_REF=policy-v1.3 CHECK_REF=policy-v9.9 \
    CHECKED_RULES=none bash "$CI/verify.sh" >"$ws/out.log" 2>&1
)
echo $? >"$ws/status"
check "규칙 설정 무시: 모르는 규칙 버전을 받아도 검사하고 G-04·G-14 위반은 실패한다" status_is "$ws" 1
check "규칙 설정 무시: G-04 위반을 알려 준다" output_has "$ws" "위치: backend/gradlew"
check "규칙 설정 무시: G-14 위반을 알려 준다" output_has "$ws" "\[G-14\]"
tbin="$WORK/test-bin"; mkdir -p "$tbin"
printf '#!/usr/bin/env sh\necho "$*" >>"%s/docker.args"\nexit 0\n' "$tbin" >"$tbin/docker"
chmod +x "$tbin/docker"
echo container >"$ws/.gscode/app-kind"
(cd "$ws" && PATH="$tbin:$PATH" CI_APP_JOB=test-1 CI_BUILD_NAME=test-1-1 CI_STATE="$ws/.gscode" CHECKED_RULES=G-04 bash "$CI/test.sh" >"$ws/out.log" 2>&1)
check "규칙 설정 무시: G-05가 없어도 백엔드 테스트를 실행한다" grep -q "gradlew test" "$tbin/docker.args"
check "규칙 설정 무시: G-05가 없어도 프론트엔드 테스트를 실행한다" grep -q "vitest run" "$tbin/docker.args"
check "E2E: @playwright/test가 없는 앱은 E2E를 건너뛴다" grep -q "E2E 테스트를 건너뜁니다" "$ws/out.log"
check "E2E: 건너뛸 때 브라우저 이미지를 띄우지 않는다" sh -c "! grep -q 'playwright test' '$tbin/docker.args'"

# E2E(ADR 0052): 앱에 설치된 @playwright/test 버전(가짜 docker가 FAKE_PW_VERSION으로 돌려줌)에 따라 실행·실패합니다.
pwbin="$WORK/pw-bin"; mkdir -p "$pwbin"
cat >"$pwbin/docker" <<STUB
#!/usr/bin/env sh
echo "\$*" >>"$pwbin/docker.args"
case "\$*" in *"@playwright/test/package.json"*) [ -n "\${FAKE_PW_VERSION:-}" ] && echo "\$FAKE_PW_VERSION" ;; esac
case "\$*" in *"playwright test"*) exit "\${FAKE_E2E_STATUS:-0}" ;; esac
exit 0
STUB
chmod +x "$pwbin/docker"
pw_version=$(sed -n 's/^PLAYWRIGHT_VERSION=//p' "$CI/lib.sh")
run_e2e_test() {
  rm -f "$pwbin/docker.args"
  echo static >"$ws/.gscode/app-kind"
  (cd "$ws" && PATH="$pwbin:$PATH" CI_APP_JOB=test-1 CI_BUILD_NAME=test-1-1 CI_STATE="$ws/.gscode" bash "$CI/test.sh" >"$ws/out.log" 2>&1)
  echo $? >"$ws/status"
}
FAKE_PW_VERSION=$pw_version run_e2e_test
check "E2E: 버전이 같으면 통과한다" status_is "$ws" 0
check "E2E: 브라우저 이미지에서 실행한다" grep -q "mcr.microsoft.com/playwright:v${pw_version}-noble" "$pwbin/docker.args"
check "E2E: 외부 네트워크 없이 실행한다" grep -q -- "--network none.*playwright test" "$pwbin/docker.args"
check "E2E: 사용자 코드 격리 조건을 지킨다" grep -q -- "--cap-drop ALL.*playwright test" "$pwbin/docker.args"
check "E2E: .only로 다른 테스트를 숨기지 못하게 한다" grep -q -- "playwright test --forbid-only" "$pwbin/docker.args"
FAKE_PW_VERSION=$pw_version FAKE_E2E_STATUS=1 run_e2e_test
check "E2E: E2E가 실패하면 Test 단계가 실패한다" status_is "$ws" 1
check "E2E: 실패를 알려 준다" output_has "$ws" "테스트가 실패했습니다: E2E"
FAKE_PW_VERSION=0.0.1 run_e2e_test
check "E2E: 버전이 다르면 실패한다" status_is "$ws" 1
check "E2E: 버전이 다르면 되돌릴 버전을 알려 준다" output_has "$ws" "템플릿의 버전(${pw_version})으로 되돌리세요"
check "E2E: 버전이 다르면 브라우저 이미지를 띄우지 않는다" sh -c "! grep -q 'playwright test' '$pwbin/docker.args'"
for t in frontend fullstack; do
  check "E2E: $t 템플릿의 @playwright/test가 Jenkins 이미지 버전과 같다" \
    grep -q "\"@playwright/test\": \"${pw_version}\"" "$TEMPLATES/$t/frontend/package.json"
done
check "E2E: 썸네일 이미지의 Playwright 버전이 E2E 이미지와 같다" \
  grep -q "FROM mcr.microsoft.com/playwright:v${pw_version}-noble" "$CI/thumbnail/Dockerfile"

# 소스를 받기 전 검증 실패도 이전 빌드의 규칙 위반을 가져오지 않습니다. 네트워크는 호출하지 않습니다.
run_rejected_checkout() {
  local ws=$1 repo_url=$2 git_ref=$3 token=$4
  (
    cd "$ws" || exit 1
    CI_APP_JOB=test-1 CI_BUILD_NAME=test-1-2 CI_STATE="$ws/.gscode" \
      REPO_URL="$repo_url" GIT_REF="$git_ref" GITLAB_BASE_URL=https://gitlab.example.com GITLAB_TOKEN="$token" \
      bash "$CI/checkout.sh" >"$ws/out.log" 2>&1
  )
  echo $? >"$ws/status"
}
for reason in missing-token invalid-url invalid-ref; do
  ws=$(make_workspace "$reason" frontend true); mkdir_state "$ws"
  printf '%s\n' '{"ruleId":"G-04","title":"previous failure"}' >"$ws/.gscode/failures.jsonl"
  case "$reason" in
    missing-token) run_rejected_checkout "$ws" https://gitlab.example.com/team/app.git main '' ;;
    invalid-url) run_rejected_checkout "$ws" https://untrusted.example.com/app.git main dummy ;;
    invalid-ref) run_rejected_checkout "$ws" https://gitlab.example.com/team/app.git '--invalid' dummy ;;
  esac
  check "$reason 소스 받기 전 검증 실패" status_is "$ws" 1
  check "$reason 실패에 이전 규칙 위반을 남기지 않는다" test ! -s "$ws/.gscode/failures.jsonl"
done

# 정리는 현재 빌드 상태만 대상으로 합니다. Docker 호출은 스텁으로 막습니다.
mkdir -p "$WORK/bin"
printf '#!/usr/bin/env sh\nexit 0\n' >"$WORK/bin/docker"
chmod +x "$WORK/bin/docker"
ws="$WORK/cleanup-state"
mkdir -p "$ws/.gscode/1" "$ws/.gscode/2" "$ws/unexpected"
printf 'old failure\n' >"$ws/.gscode/1/failures.jsonl"
PATH="$WORK/bin:$PATH" CI_APP_JOB=test-1 CI_BUILD_NAME=test-1-2 CI_STATE="$ws/.gscode/2" WORKSPACE="$ws" BUILD_NUMBER=2 bash "$CI/cleanup.sh"
check "현재 빌드 상태 폴더만 정리한다" test ! -d "$ws/.gscode/2"
check "다른 빌드 상태는 정리하지 않는다" test -f "$ws/.gscode/1/failures.jsonl"
PATH="$WORK/bin:$PATH" CI_APP_JOB=test-1 CI_BUILD_NAME=test-1-2 CI_STATE="$ws/unexpected" WORKSPACE="$ws" BUILD_NUMBER=2 bash "$CI/cleanup.sh"
check "빌드 상태 경로가 아니면 삭제하지 않는다" test -d "$ws/unexpected"

# limit_log: 앞 1500줄과 끝 500줄만 남기고 생략한 줄 수를 알려 줍니다.
limited=$(
  CI_APP_JOB=t CI_BUILD_NAME=t-1 CI_STATE="$WORK" bash -c "source '$CI/lib.sh'; seq 1 3000 | limit_log"
)
check "로그는 앞 1500줄 + 생략 안내 + 끝 500줄" test "$(echo "$limited" | wc -l)" -eq 2001
check "생략한 줄 수를 알려 준다" grep -q "중간 1000줄을 생략" <<<"$limited"
check "앞부분은 1500번째 줄까지" test "$(echo "$limited" | sed -n 1500p)" = 1500
check "끝부분은 2501번째 줄부터 마지막 줄까지" test "$(echo "$limited" | sed -n '1502p;2001p' | tr '\n' ' ')" = "2501 3000 "

short=$(CI_APP_JOB=t CI_BUILD_NAME=t-1 CI_STATE="$WORK" bash -c "source '$CI/lib.sh'; seq 1 10 | limit_log")
check "상한보다 짧은 로그는 그대로 남긴다" test "$short" = "$(seq 1 10)"

long_line=$(CI_APP_JOB=t CI_BUILD_NAME=t-1 CI_STATE="$WORK" bash -c "source '$CI/lib.sh'; head -c 5000 /dev/zero | tr '\\0' a | limit_log")
check "긴 줄은 1000바이트에서 자른다" grep -q "^a\{1000\} ...(줄이 길어 잘랐습니다)$" <<<"$long_line"

# thumbnail.sh: docker는 촬영 결과(FAKE_SHOT 파일)를 표준 출력으로, curl은 인자를 파일로 남깁니다.
tbin="$WORK/thumbnail-bin"
mkdir -p "$tbin"
cat >"$tbin/docker" <<'STUB'
#!/usr/bin/env bash
echo "$*" >>"$FAKE_LOG/docker.args"
case "$1" in
  image) exit 0 ;;
  run) env | grep -q '^CAPTURE_TOKEN=secret-capture-token$' && echo ok >"$FAKE_LOG/token-env"; cat "$FAKE_SHOT" ;;
esac
exit 0
STUB
cat >"$tbin/curl" <<'STUB'
#!/usr/bin/env bash
for arg in "$@"; do echo "$arg"; done >"$FAKE_LOG/curl.args"
exit "${FAKE_CURL_STATUS:-0}"
STUB
chmod +x "$tbin/docker" "$tbin/curl"

run_thumbnail() {
  local name=$1 target=$2 shot=$3
  local dir="$WORK/thumbnail-$name"
  mkdir -p "$dir"
  (
    FAKE_LOG="$dir" FAKE_SHOT="$shot" DOCKER="$tbin/docker" CURL="$tbin/curl" \
      PROJECT_ID=12 REQUEST_ID="12-$(printf 'a%.0s' {1..32})" TARGET_URL="$target" CAPTURE_TOKEN=secret-capture-token \
      WEBHOOK_TOKEN=secret-webhook-token PLATFORM_WEBHOOK_URL=https://deploy.example.invalid/api/v1/webhooks/jenkins \
      bash "$CI/thumbnail.sh" >"$dir/out.log" 2>&1
  )
  echo $? >"$dir/status"
  echo "$dir"
}

webp="$WORK/shot.webp"
printf 'RIFF\x10\x00\x00\x00WEBPVP8 fake-webp' >"$webp"
jpeg="$WORK/shot.jpg"
printf '\xff\xd8\xff\xe0fake-jpeg' >"$jpeg"
png="$WORK/shot.png"
printf '\x89PNG\r\n\x1a\n' >"$png"

dir=$(run_thumbnail ok https://sales.dev.gscode.co.kr/ "$webp")
check "촬영 성공은 0으로 끝난다" status_is "$dir" 0
check "WebP는 image/webp, thumbnail.webp로 올린다" grep -q "^file=@.*;type=image/webp;filename=thumbnail.webp$" "$dir/curl.args"
check "촬영 결과를 썸네일 웹훅 주소로 올린다" grep -qx "https://deploy.example.invalid/api/v1/webhooks/thumbnails" "$dir/curl.args"
check "프로젝트·배포 ID·파일을 함께 보낸다" grep -qx "requestId=12-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" "$dir/curl.args"
check "업로드는 PUT이다" grep -qx "PUT" "$dir/curl.args"
check "촬영 토큰은 환경 변수로만 컨테이너에 넘긴다" test -f "$dir/token-env"
check "촬영 토큰을 docker 명령 인자에 쓰지 않는다" bash -c "! grep -q secret-capture-token '$dir/docker.args'"
check "촬영 컨테이너는 권한을 모두 뺀다" grep -q -- "--cap-drop ALL" "$dir/docker.args"
check "시간 초과에도 지울 수 있게 컨테이너 이름을 붙인다" grep -q -- "--name gscode-thumbnail-12-" "$dir/docker.args"
check "토큰을 로그에 남기지 않는다" bash -c "! grep -q 'secret-' '$dir/out.log'"

for target in https://sales.gscode.co.kr/ https://evil.example/ "https://sales.dev.gscode.co.kr/path" "file:///etc/passwd"; do
  dir=$(run_thumbnail "target-$(echo "$target" | tr -c 'a-z' '-')" "$target" "$jpeg")
  check "확인용 주소가 아니면 거절한다: $target" status_is "$dir" 1
  check "거절하면 촬영하지 않는다: $target" test ! -f "$dir/docker.args"
done

dir=$(run_thumbnail jpeg https://sales.dev.gscode.co.kr/ "$jpeg")
check "WebP로 바꾸지 못한 JPEG도 올린다" status_is "$dir" 0
check "JPEG는 image/jpeg, thumbnail.jpg로 올린다" grep -q "^file=@.*;type=image/jpeg;filename=thumbnail.jpg$" "$dir/curl.args"

riff="$WORK/shot.wav"
printf 'RIFF\x10\x00\x00\x00WAVEfmt ' >"$riff"
for shot in "$png" "$riff"; do
  dir=$(run_thumbnail "format-$(basename "$shot")" https://sales.dev.gscode.co.kr/ "$shot")
  check "WebP·JPEG가 아니면 실패한다: $(basename "$shot")" status_is "$dir" 1
  check "WebP·JPEG가 아니면 올리지 않는다: $(basename "$shot")" test ! -f "$dir/curl.args"
done

empty="$WORK/empty.jpg"
: >"$empty"
dir=$(run_thumbnail empty https://sales.dev.gscode.co.kr/ "$empty")
check "빈 결과는 실패한다" status_is "$dir" 1

dir=$(FAKE_CURL_STATUS=22 run_thumbnail upload-fail http://sales.dev.gscode.localhost/ "$webp")
check "올리지 못하면 실패한다(로컬 http 주소는 받는다)" status_is "$dir" 1
check "올리지 못한 이유에 주소·토큰을 쓰지 않는다" bash -c "! grep -q 'secret-\|deploy.example' '$dir/out.log'"

# --- Lint 설정 보호(G-04, ADR 0047) ---
# 템플릿의 Lint 설정을 바꾸면 허용 목록(ci/lint-config.sha256)에 새 해시를 더해야 이 테스트가 통과합니다.
digest_of() { CI_APP_JOB=t CI_BUILD_NAME=t-1 CI_STATE="$WORK" bash "$CI/checks/lint-config.sh" digest "$1" "$2"; }
allow_has() { grep -v '^#' "$CI/lint-config.sha256" | awk -v p="$1" -v d="$2" '$1 == p && $2 == d { f = 1 } END { exit !f }'; }
for template in frontend fullstack; do
  for path in .editorconfig frontend/.editorconfig frontend/eslint.config.ts frontend/.oxlintrc.json backend/build.gradle.kts; do
    [ -f "$TEMPLATES/$template/$path" ] || continue
    check "허용 목록에 지금 템플릿($template)의 $path 가 있다" allow_has "$path" "$(digest_of "$TEMPLATES/$template/$path" "$path")"
  done
done
template_ktlint=$(sed -n '/^ktlint {/,/^}/s/^[[:space:]]*version = "\(.*\)"/\1/p' "$TEMPLATES/fullstack/backend/build.gradle.kts")
lib_ktlint=$(sed -n 's/^KTLINT_VERSION=//p' "$CI/lib.sh")
check "Jenkins ktlint 버전이 템플릿의 ktlint { version }과 같다" test -n "$lib_ktlint" -a "$template_ktlint" = "$lib_ktlint"
check "Jenkins 이미지가 같은 버전의 ktlint jar를 받는다" grep -q "ktlint-cli-$lib_ktlint-all.jar" "$ROOT/infra/jenkins/Dockerfile"

failure_at() { jq -e -s --arg rule "$2" --arg path "$3" 'any(.[]; .ruleId == $rule and .location.path == $path)' "$1/.gscode/failures.jsonl" >/dev/null; }
warning_at() { jq -e -s --arg rule "$2" --arg path "$3" 'any(.[]; .ruleId == $rule and .location.path == $path)' "$1/.gscode/warnings.jsonl" >/dev/null; }
no_warnings() { [ ! -s "$1/.gscode/warnings.jsonl" ]; }
status_and_no_warnings() { status_is "$1" "$2" && no_warnings "$1"; }

ws=$(make_workspace lint-template-fe frontend true); mkdir_state "$ws"; run_verify "$ws" STATIC_WEBSITE
check "Verify: frontend 템플릿 그대로면 경고도 없다" status_and_no_warnings "$ws" 0

ws=$(make_workspace lint-template-fs fullstack true); mkdir_state "$ws"; run_verify "$ws" FE_BE
check "Verify: fullstack 템플릿 그대로면 경고도 없다" status_and_no_warnings "$ws" 0

ws=$(make_workspace lint-oxlintrc frontend sed -i 's/"error"/"warn"/' frontend/.oxlintrc.json); mkdir_state "$ws"; run_verify "$ws" STATIC_WEBSITE
check "G-04 Lint 설정: oxlint 설정을 바꾸면 실패한다" status_is "$ws" 1
check "G-04 Lint 설정: 바뀐 파일 위치를 알려 준다" failure_at "$ws" G-04 frontend/.oxlintrc.json

ws=$(make_workspace lint-eslint fullstack sed -i '/skipFormatting,/i\  { rules: { "no-console": "off" } },' frontend/eslint.config.ts); mkdir_state "$ws"; run_verify "$ws" FE_BE
check "G-04 Lint 설정: ESLint 설정을 바꾸면 실패한다" failure_at "$ws" G-04 frontend/eslint.config.ts

ws=$(make_workspace lint-ktlint fullstack sed -i 's/^ktlint {/ktlint {\n    ignoreFailures.set(true)/' backend/build.gradle.kts); mkdir_state "$ws"; run_verify "$ws" FE_BE
check "G-04 Lint 설정: ktlint 블록을 바꾸면 실패한다" failure_at "$ws" G-04 backend/build.gradle.kts

ws=$(make_workspace lint-ktlint-task fullstack sh -c 'printf "\ntasks.named(\"ktlintCheck\") { enabled = false }\n" >>backend/build.gradle.kts'); mkdir_state "$ws"; run_verify "$ws" FE_BE
check "G-04 Lint 설정: ktlint 작업을 끄는 설정을 더하면 실패한다" failure_at "$ws" G-04 backend/build.gradle.kts

ws=$(make_workspace lint-gradle-dep fullstack sed -i 's/^dependencies {/dependencies {\n    implementation("org.jsoup:jsoup:1.18.1")/' backend/build.gradle.kts); mkdir_state "$ws"; run_verify "$ws" FE_BE
check "G-04 Lint 설정: ktlint 밖의 build.gradle.kts 변경(의존성 추가)은 통과한다" status_is "$ws" 0

ws=$(make_workspace lint-nested fullstack sh -c 'printf "[*.kt]\nktlint_standard = disabled\n" >backend/src/.editorconfig'); mkdir_state "$ws"; run_verify "$ws" FE_BE
check "G-04 Lint 설정: 하위 폴더에 .editorconfig를 더하면 실패한다" failure_at "$ws" G-04 backend/src/.editorconfig

ws=$(make_workspace lint-missing frontend rm frontend/.editorconfig); mkdir_state "$ws"; run_verify "$ws" STATIC_WEBSITE
check "G-04 Lint 설정: Lint 설정 파일이 없으면 실패한다" failure_at "$ws" G-04 frontend/.editorconfig

ws=$(make_workspace lint-crlf frontend sed -i 's/$/\r/' .editorconfig frontend/.oxlintrc.json); mkdir_state "$ws"; run_verify "$ws" STATIC_WEBSITE
check "G-04 Lint 설정: 줄 끝(CRLF)만 다르면 통과한다" status_is "$ws" 0

# --- 비밀정보(G-01)·주민등록번호(G-15): Trivy 결과는 가짜이고, 주민등록번호 판정은 실제 파일 줄을 다시 읽습니다 ---
secret_report() {
  jq -n --arg path "$1" --argjson line "$2" --arg rule "$3" --arg title "$4" \
    '{Results: [{Target: $path, Class: "secret", Secrets: [{RuleID: $rule, Title: $title, StartLine: $line, EndLine: $line, Match: "****"}]}]}'
}
run_verify_with_secrets() {
  local ws=$1 app_type=$2 report=$3
  export FAKE_SECRETS=$report
  run_verify "$ws" "$app_type"
  unset FAKE_SECRETS
}
# 저장소에 비밀정보·주민등록번호 모양이 그대로 남지 않도록 테스트 값은 실행할 때 만듭니다.
AWS_LIKE=AKIA
AWS_LIKE+=2E0A8F3B244C9986
# 주민등록번호(성별 자리 1~4)·외국인등록번호(5~8) 12자리에 검증 숫자를 붙입니다. 두 번째 인자를 주면 일부러 틀린 검증 숫자를 붙입니다.
with_check_digit() {
  local d=$1 weights=(2 3 4 5 6 7 8 9 2 3 4 5) sum=0 i base=11
  for i in "${!weights[@]}"; do sum=$((sum + ${d:i:1} * weights[i])); done
  [ "${d:6:1}" -ge 5 ] && base=13
  local check=$(((base - sum % 11) % 10))
  [ -n "${2:-}" ] && check=$(((check + 1) % 10))
  echo "${d:0:6}-${d:6:6}$check"
}
RRN_VALID=$(with_check_digit 900101123456)
RRN_WRONG=$(with_check_digit 900101123456 wrong)
ARN_VALID=$(with_check_digit 900101523456 | tr -d -)
RRN_BAD_DATE=$(with_check_digit 900230123456)
ws=$(make_workspace secret-aws frontend sh -c "printf 'export const key = \"$AWS_LIKE\"\n' >frontend/src/key.ts"); mkdir_state "$ws"
secret_report frontend/src/key.ts 1 aws-access-key-id "AWS Access Key ID" >"$ws/secrets.json"
run_verify_with_secrets "$ws" STATIC_WEBSITE "$ws/secrets.json"
check "G-01: 비밀정보가 있으면 실패한다" status_is "$ws" 1
check "G-01: 위치와 secretExposed를 남긴다" jq -e -s 'any(.[]; .ruleId == "G-01" and .location.path == "frontend/src/key.ts" and .location.line == 1 and .secretExposed == true)' "$ws/.gscode/failures.jsonl"
check "G-01: 키 폐기·재발급을 안내한다" output_has "$ws" "폐기하고 새로 발급"
check "G-01: 비밀정보 원문을 로그·결과에 남기지 않는다" bash -c "! grep -rq '$AWS_LIKE' '$ws/out.log' '$ws/.gscode/failures.jsonl'"

ws=$(make_workspace rrn-valid frontend sh -c "printf 'const a = 1\nconst rrn = \"$RRN_VALID\"\n' >frontend/src/people.ts"); mkdir_state "$ws"
secret_report frontend/src/people.ts 2 gscode-kr-resident-number "Korean resident registration number" >"$ws/secrets.json"
run_verify_with_secrets "$ws" STATIC_WEBSITE "$ws/secrets.json"
check "G-15: 검증 숫자까지 맞는 주민등록번호는 실패한다" failure_at "$ws" G-15 frontend/src/people.ts
check "G-15: 번호를 로그·결과에 남기지 않는다" bash -c "! grep -rq '${RRN_VALID#*-}' '$ws/out.log' '$ws/.gscode/failures.jsonl'"

ws=$(make_workspace arn-valid frontend sh -c "printf 'const arn = \"$ARN_VALID\";\n' >frontend/src/people.ts"); mkdir_state "$ws"
secret_report frontend/src/people.ts 1 gscode-kr-resident-number "Korean resident registration number" >"$ws/secrets.json"
run_verify_with_secrets "$ws" STATIC_WEBSITE "$ws/secrets.json"
check "G-15: 검증 숫자까지 맞는 외국인등록번호(하이픈 없음)도 실패한다" failure_at "$ws" G-15 frontend/src/people.ts

ws=$(make_workspace rrn-unsure frontend sh -c "printf 'const id = \"$RRN_WRONG\"\n' >frontend/src/people.ts"); mkdir_state "$ws"
secret_report frontend/src/people.ts 1 gscode-kr-resident-number "Korean resident registration number" >"$ws/secrets.json"
run_verify_with_secrets "$ws" STATIC_WEBSITE "$ws/secrets.json"
check "G-15: 검증 숫자가 맞지 않으면 통과한다" status_is "$ws" 0
check "G-15: 확실하지 않은 개인정보 모양은 경고로 남긴다" warning_at "$ws" G-15 frontend/src/people.ts

ws=$(make_workspace rrn-date frontend sh -c "printf 'const n = \"$RRN_BAD_DATE\"\n' >frontend/src/people.ts"); mkdir_state "$ws"
secret_report frontend/src/people.ts 1 gscode-kr-resident-number "Korean resident registration number" >"$ws/secrets.json"
run_verify_with_secrets "$ws" STATIC_WEBSITE "$ws/secrets.json"
check "G-15: 없는 날짜(2월 30일)는 실패·경고가 아니다" status_and_no_warnings "$ws" 0

# --- Lint 단계(G-08): 도구 보고서는 가짜, Lint 끄기 주석은 실제 소스(src/)에서 찾습니다 ---
OX_CLEAN='{"diagnostics":[],"number_of_files":1}'
run_lint() {
  local ws=$1 kind=$2 ox=${3:-$OX_CLEAN} es=${4:-[]} kt=${5:-[]}
  mkdir -p "$ws/.gscode" "$ws/reports"
  echo "$kind" >"$ws/.gscode/app-kind"
  [ "$ox" = none ] || printf '%s' "$ox" >"$ws/reports/oxlint.json"
  [ "$es" = none ] || printf '%s' "$es" >"$ws/reports/eslint.json"
  [ "$kt" = none ] || printf '%s' "$kt" >"$ws/reports/ktlint.json"
  (
    cd "$ws" || exit 1
    FAKE_LINT_DIR="$ws/reports" FAKE_LOG="$ws/docker.args" KTLINT_JAR="$FAKE_DIR/empty.json" \
      CI_APP_JOB=test-1 CI_BUILD_NAME=test-1-1 CI_STATE="$ws/.gscode" bash "$CI/lint.sh" >"$ws/out.log" 2>&1
  )
  echo $? >"$ws/status"
}

ws=$(make_workspace lint-clean fullstack true); run_lint "$ws" container
check "Lint: 결과가 깨끗한 fullstack 템플릿은 통과하고, 템플릿 x- 컴포넌트의 줄 단위 주석은 경고하지 않는다" status_and_no_warnings "$ws" 0
check "Lint: oxlint는 템플릿 설정만 쓰고 무시 파일·하위 설정을 읽지 않는다" grep -q -- "oxlint -c .oxlintrc.json --disable-nested-config --no-ignore" "$ws/docker.args"
check "Lint: ESLint는 템플릿 설정 파일을 지정하고 자동 수정하지 않는다" bash -c "grep -q -- 'eslint --config eslint.config.ts' '$ws/docker.args' && ! grep -q -- '--fix' '$ws/docker.args'"
check "Lint: 컨테이너 앱은 ktlint를 돌린다" grep -q "ktlint.jar" "$ws/docker.args"

ws=$(make_workspace lint-static frontend true); run_lint "$ws" static
check "Lint: 정적 앱은 ktlint를 돌리지 않는다" bash -c "[ \"\$(cat '$ws/status')\" = 0 ] && ! grep -q ktlint.jar '$ws/docker.args'"

ws=$(make_workspace lint-eslint-error frontend true)
FAKE_ESLINT_STATUS=1 run_lint "$ws" static "$OX_CLEAN" \
  '[{"filePath":"/w/frontend/src/main.ts","messages":[{"ruleId":"no-undef","severity":2,"message":"x is\tnot\ndefined","line":3}],"errorCount":1,"warningCount":0}]'
check "Lint: ESLint 오류는 실패한다" status_is "$ws" 1
check "Lint: 오류는 G-08과 위치를 남긴다" jq -e -s 'any(.[]; .ruleId == "G-08" and .location.path == "frontend/src/main.ts" and .location.line == 3)' "$ws/.gscode/failures.jsonl"
check "Lint: 메시지 안의 탭·줄바꿈이 필드를 밀지 않는다" output_has "$ws" "ESLint 오류: x is not defined (no-undef)"

ws=$(make_workspace lint-ox-warning frontend true)
run_lint "$ws" static '{"diagnostics":[{"message":"unused","code":"eslint(no-unused-vars)","severity":"warning","filename":"src/a.ts","labels":[{"span":{"line":2,"column":1}}]}]}'
check "Lint: 경고만 있으면 통과한다" status_is "$ws" 0
check "Lint: oxlint 경고를 경고로 남긴다" warning_at "$ws" G-08 frontend/src/a.ts

ws=$(make_workspace lint-ktlint-error fullstack true)
FAKE_KTLINT_STATUS=1 run_lint "$ws" container "$OX_CLEAN" '[]' \
  '[{"file":"src/main/kotlin/App.kt","errors":[{"line":4,"column":1,"message":"Unexpected blank line","rule":"standard:no-blank-line"}]}]'
check "Lint: ktlint 오류는 실패한다" failure_at "$ws" G-08 backend/src/main/kotlin/App.kt

ws=$(make_workspace lint-crash frontend true)
FAKE_ESLINT_STATUS=2 run_lint "$ws" static "$OX_CLEAN" none
check "Lint: 보고서 없이 끝난 도구는 실패한다" bash -c "[ \"\$(cat '$ws/status')\" = 1 ] && grep -q 'ESLint 결과를 읽지 못했습니다' '$ws/out.log'"

ws=$(make_workspace lint-many frontend true)
many=$(jq -nc '[{filePath: "/w/frontend/src/a.ts", messages: [range(0; 60) | {ruleId: "no-undef", severity: 2, message: "m", line: (. + 1)}]}]')
FAKE_ESLINT_STATUS=1 run_lint "$ws" static "$OX_CLEAN" "$many"
check "Lint: 오류가 많으면 상한까지 남기고 나머지는 건수로 알린다" bash -c "[ \"\$(grep -c '\"ruleId\":\"G-08\"' '$ws/.gscode/failures.jsonl')\" = 51 ] && grep -q '10건 더' '$ws/out.log'"

ws=$(make_workspace lint-disable-top frontend sh -c "printf '/* eslint-disable */\nexport const a: any = 1\n' >frontend/src/bad.ts"); run_lint "$ws" static
check "Lint: 파일 맨 위 eslint-disable은 실패한다" failure_at "$ws" G-08 frontend/src/bad.ts

ws=$(make_workspace lint-disable-rest frontend sh -c "printf 'export const b = 1\n// oxlint-disable no-explicit-any\nexport const a: any = 1\n' >frontend/src/bad.ts"); run_lint "$ws" static
check "Lint: 파일 끝까지 끄는 주석(다시 켜지 않음)은 실패한다" failure_at "$ws" G-08 frontend/src/bad.ts

ws=$(make_workspace lint-disable-range frontend sh -c "printf 'export const b = 1\n/* eslint-disable no-console */\nconsole.log(b)\n/* eslint-enable no-console */\n' >frontend/src/ok.ts"); run_lint "$ws" static
check "Lint: 다시 켜는 구간 끄기 주석은 통과한다" status_is "$ws" 0
check "Lint: 구간 끄기 주석의 위치를 경고로 남긴다" warning_at "$ws" G-08 frontend/src/ok.ts

ws=$(make_workspace lint-disable-line frontend sh -c "printf 'export const b = 1\n// eslint-disable-next-line no-console\nconsole.log(b)\n' >frontend/src/ok.ts"); run_lint "$ws" static
check "Lint: 줄 단위 끄기 주석은 경고다" warning_at "$ws" G-08 frontend/src/ok.ts

ws=$(make_workspace lint-inline-config frontend sh -c "printf 'export const b = 1\n/* eslint no-console: \"off\" */\n' >frontend/src/bad.ts"); run_lint "$ws" static
check "Lint: 규칙을 끄는 설정 주석은 실패한다" failure_at "$ws" G-08 frontend/src/bad.ts

ws=$(make_workspace lint-vue-top frontend sh -c "printf '<script setup lang=\"ts\">\n/* eslint-disable */\nconst a: any = 1\n</script>\n' >frontend/src/Bad.vue"); run_lint "$ws" static
check "Lint: .vue 파일 맨 위(script 안) eslint-disable도 실패한다" failure_at "$ws" G-08 frontend/src/Bad.vue

KT=backend/src/main/kotlin
ws=$(make_workspace lint-kt-file fullstack sh -c "mkdir -p $KT && printf '@file:Suppress(\"ktlint\")\n\npackage a\n' >$KT/Bad.kt && printf 'package a\n\n@Suppress(\"ktlint:standard:max-line-length\")\nval x = 1\n' >$KT/Ok.kt"); run_lint "$ws" container
check "Lint: 파일 단위 ktlint 억제는 실패한다" failure_at "$ws" G-08 "$KT/Bad.kt"
check "Lint: 선언 단위 ktlint 억제는 경고다" warning_at "$ws" G-08 "$KT/Ok.kt"

# --- Security Scan 단계(G-07): Trivy 결과는 가짜입니다 ---
DIGEST=sha256:$(printf 'a%.0s' {1..64})
vuln() { # id severity package installed fixed
  jq -nc --arg id "$1" --arg sev "$2" --arg pkg "$3" --arg ins "$4" --arg fix "$5" \
    '{VulnerabilityID: $id, Severity: $sev, PkgName: $pkg, InstalledVersion: $ins, FixedVersion: $fix, Title: ("title of " + $id), Description: ("description of " + $id + " " + ("x" * 600))}'
}
vuln_report() { # target class vulns...
  local target=$1 class=$2
  shift 2
  printf '%s\n' "$@" | jq -s --arg target "$target" --arg class "$class" '{Results: [{Target: $target, Class: $class, Vulnerabilities: .}]}'
}
run_scan() {
  local ws=$1 kind=$2 image=$3
  shift 3
  mkdir -p "$ws/.gscode"
  echo "$kind" >"$ws/.gscode/app-kind"
  echo "$image" >"$ws/.gscode/image-name"
  (
    cd "$ws" || exit 1
    env FAKE_LOG="$ws/docker.args" FAKE_ENV_LOG="$ws/docker.env" IMAGE_TAG=1-test CI_APP_JOB=test-1 CI_BUILD_NAME=test-1-1 CI_STATE="$ws/.gscode" \
      "$@" bash "$CI/security-scan.sh" >"$ws/out.log" 2>&1
  )
  echo $? >"$ws/status"
}
# 빌드 로그에 남긴 결과 줄(DEP-17)입니다. 결과 줄이 하나뿐이고 jq 조건을 만족하는지 봅니다.
scan_result_is() {
  [ "$(grep -c '^\[gscode-trivy-result\] ' "$1/out.log")" = 1 ] &&
    grep '^\[gscode-trivy-result\] ' "$1/out.log" | sed 's/^\[gscode-trivy-result\] //' | jq -e "$2" >/dev/null
}

ws=$(make_workspace scan-clean frontend true); run_scan "$ws" static "gscode-local/apps/test-1@$DIGEST"
check "Security Scan: 취약점이 없으면 통과하고 경고도 없다" status_and_no_warnings "$ws" 0
check "Security Scan: 빌드 로그에 PASS 결과 줄을 남긴다(Trivy 버전, 빌드 주소 없음)" scan_result_is "$ws"   '.status == "PASS" and .findings == [] and .summary.CRITICAL == 0 and .trivyVersion == "0.76.1" and .buildUrl == null and .error == null'
check "Security Scan: 정적 앱은 이미지를 검사하지 않는다" bash -c "! grep -q -- '--image-src\|--input' '$ws/docker.args'"

ws=$(make_workspace scan-high frontend true)
vuln_report frontend/package-lock.json lang-pkgs "$(vuln CVE-2026-0001 HIGH example-lib 1.2.0 1.2.5)" >"$ws/lock.json"
run_scan "$ws" static "gscode-local/apps/test-1@$DIGEST" FAKE_LOCKFILE="$ws/lock.json"
check "Security Scan: 고칠 버전이 있는 HIGH는 실패한다" status_is "$ws" 1
check "Security Scan: 실패는 잠금 파일의 패키지와 고칠 버전을 알려 준다" output_has "$ws" "frontend/package-lock.json의 example-lib 를 1.2.5 이상으로"
check "Security Scan: 실패 항목은 G-07과 잠금 파일 위치를 남긴다" failure_at "$ws" G-07 frontend/package-lock.json
check "Security Scan: 실패해도 결과 줄은 FAIL 하나만 남긴다(ERROR를 덧붙이지 않음)" scan_result_is "$ws"   '.status == "FAIL" and .findings[0].id == "CVE-2026-0001" and .findings[0].blocking == true and .findings[0].fixedVersion == "1.2.5" and .summary.HIGH == 1'
check "Security Scan: 결과 줄의 취약점은 설명을 500자까지 담는다(DEP-20)" scan_result_is "$ws"   '(.findings[0].description | startswith("description of CVE-2026-0001") and length == 500)'

ws=$(make_workspace scan-warn frontend true)
vuln_report frontend/package-lock.json lang-pkgs "$(vuln CVE-2026-0002 CRITICAL nofix-lib 2.0.0 '')" "$(vuln CVE-2026-0003 MEDIUM mid-lib 1.0.0 1.0.1)" \
  "$(vuln CVE-2026-0004 LOW low-lib 1.0.0 1.0.1)" "$(vuln CVE-2026-0005 LOW low-lib2 1.0.0 '')" >"$ws/lock.json"
run_scan "$ws" static "gscode-local/apps/test-1@$DIGEST" FAKE_LOCKFILE="$ws/lock.json"
check "Security Scan: 고칠 버전이 없는 CRITICAL과 MEDIUM·LOW만 있으면 통과한다" status_is "$ws" 0
check "Security Scan: 고칠 버전이 없는 CRITICAL은 경고로 남긴다" grep -q 'nofix-lib.*아직 고칠 버전 없음' "$ws/.gscode/warnings.jsonl"
check "Security Scan: MEDIUM은 경고로 남긴다" grep -q 'CVE-2026-0003' "$ws/.gscode/warnings.jsonl"
check "Security Scan: LOW는 건수만 경고로 남긴다" bash -c "grep -q 'LOW 취약점이 2건' '$ws/.gscode/warnings.jsonl' && ! grep -q 'CVE-2026-0004' '$ws/.gscode/warnings.jsonl'"
check "Security Scan: 결과 줄은 경고만 있으면 WARN이고 LOW도 항목으로 담는다" scan_result_is "$ws"   '.status == "WARN" and (.findings | length) == 4 and .findings[0].id == "CVE-2026-0002" and .findings[0].fixedVersion == null and .summary.LOW == 2'

ws=$(make_workspace scan-stale-db frontend true); run_scan "$ws" static "gscode-local/apps/test-1@$DIGEST" FAKE_DB_STATUS=3
check "Security Scan: 취약점 DB를 갱신하지 못하면 있는 DB로 검사하고 경고한다" bash -c "[ \"\$(cat '$ws/status')\" = 0 ] && grep -q '취약점 DB를 새로 받지 못해' '$ws/.gscode/warnings.jsonl'"

ws=$(make_workspace scan-no-db frontend true); run_scan "$ws" static "gscode-local/apps/test-1@$DIGEST" FAKE_DB_STATUS=4
check "Security Scan: 취약점 DB가 하나도 없으면 실패한다" status_is "$ws" 1
check "Security Scan: 검사하지 못하면 이유를 담은 ERROR 결과 줄을 남긴다" scan_result_is "$ws"   '.status == "ERROR" and (.error | contains("취약점 DB를 받지 못했습니다")) and .findings == []'

REGISTRY=registry.example.com:5000
ws=$(make_workspace scan-image fullstack true)
vuln_report "$REGISTRY/apps/test-1@$DIGEST (ubuntu 24.04)" os-pkgs "$(vuln CVE-2026-0010 HIGH openssl 3.0.13 3.0.13-1)" >"$ws/image.json"
run_scan "$ws" container "$REGISTRY/apps/test-1@$DIGEST" FAKE_IMAGE="$ws/image.json" IMAGE_REGISTRY="$REGISTRY" \
  IMAGE_REGISTRY_USERNAME=robot IMAGE_REGISTRY_PASSWORD=secret-registry-password
check "Security Scan: 기반 이미지 OS 패키지의 고칠 수 있는 HIGH도 실패한다(ADR 0047)" status_is "$ws" 1
check "Security Scan: 기반 이미지 취약점은 코드 대신 플랫폼 관리자에게 알리라고 안내한다" output_has "$ws" "플랫폼 관리자에게 기반 이미지 갱신"
check "Security Scan: 컨테이너 앱은 올린 이미지를 digest로 검사한다" bash -c "grep -q -- '--image-src remote' '$ws/docker.args' && grep -q '$REGISTRY/apps/test-1@$DIGEST' '$ws/docker.args'"
check "Security Scan: 레지스트리 비밀번호는 환경 변수로만 넘긴다" bash -c "grep -qx secret-registry-password '$ws/docker.env' && ! grep -q secret-registry-password '$ws/docker.args' '$ws/out.log'"

ws=$(make_workspace scan-foreign fullstack true)
run_scan "$ws" container "evil.example.com/apps/test-1@$DIGEST" IMAGE_REGISTRY="$REGISTRY" IMAGE_REGISTRY_USERNAME=robot IMAGE_REGISTRY_PASSWORD=secret-registry-password
check "Security Scan: 설정된 레지스트리 밖의 이미지는 자격 증명을 넘기지 않고 실패한다" bash -c "[ \"\$(cat '$ws/status')\" = 1 ] && [ ! -s '$ws/docker.env' ]"

# --- 공개 요청 보안 검사 Job(publish-scan.sh, HOOK-05): 저장소는 로컬 bare 저장소, docker·curl은 가짜입니다 ---
PUB="$WORK/publish-git"
mkdir -p "$PUB"
for template in frontend fullstack; do
  src=$(make_workspace "publish-src-$template" "$template" true)/src
  git clone -q --bare "$src" "$PUB/$template.git"
  printf -v "COMMIT_$template" '%s' "$(git -C "$src" rev-parse HEAD)"
done
curl_stub="$FAKE_BIN/curl-publish"
cat >"$curl_stub" <<'STUB'
#!/usr/bin/env bash
echo call >>"$FAKE_CURL_DIR/curl.calls"
for arg in "$@"; do echo "$arg"; done >"$FAKE_CURL_DIR/curl.args"
cat >"$FAKE_CURL_DIR/curl.body"
exit "${FAKE_CURL_STATUS:-0}"
STUB
chmod +x "$curl_stub"
SCAN=0123456789abcdef0123456789abcdef
# 사용법: run_publish <이름> <템플릿> [환경 변수=값...] [-- 스크립트 인자...]
run_publish() {
  local name=$1 template=$2
  shift 2
  local vars=() script_args=()
  while [ $# -gt 0 ] && [ "$1" != -- ]; do
    vars+=("$1")
    shift
  done
  if [ "${1:-}" = -- ]; then
    shift
    script_args=("$@")
  fi
  local dir="$WORK/publish-$name" commit_var="COMMIT_$template"
  mkdir -p "$dir"
  (
    cd "$dir" || exit 1
    env FAKE_CURL_DIR="$dir" FAKE_LOG="$dir/docker.args" CURL="$curl_stub" \
      CI_APP_JOB=gscode-security-scan CI_BUILD_NAME=gscode-security-scan-1 CI_STATE="$dir/.gscode/1" \
      PUBLISH_REQUEST_ID=12 PROJECT_ID=3 SCAN_ID=$SCAN IMAGE_NAME="gscode-local/apps/app-3@$DIGEST" APP_KIND=static \
      REPO_URL="file://$PUB/$template.git" GIT_REF="${!commit_var}" GITLAB_BASE_URL="file://$PUB" GITLAB_TOKEN=secret-clone-token \
      WEBHOOK_TOKEN=secret-webhook-token PLATFORM_WEBHOOK_URL=https://deploy.example.invalid/api/v1/webhooks/jenkins \
      BUILD_URL=https://jenkins.example.invalid/job/gscode-security-scan/1/ \
      "${vars[@]}" bash "$CI/publish-scan.sh" "${script_args[@]}" >>"$dir/out.log" 2>&1
  )
  echo $? >"$dir/status"
  echo "$dir"
}
body_is() { jq -e "$2" "$1/curl.body" >/dev/null; }
calls() { if [ -f "$1/curl.calls" ]; then wc -l <"$1/curl.calls" | tr -d ' '; else echo 0; fi; }

dir=$(run_publish clean frontend)
check "HOOK-05: 정적 앱 검사가 끝나면 0으로 끝난다" status_is "$dir" 0
check "HOOK-05: 보안 검사 웹훅 주소로 PUT한다" bash -c "grep -qx PUT '$dir/curl.args' && grep -qx https://deploy.example.invalid/api/v1/webhooks/security-scans '$dir/curl.args'"
check "HOOK-05: 공개 요청 ID(숫자)·검사 ID를 함께 보낸다" body_is "$dir" '.publishRequestId == 12 and .scanId == "'$SCAN'"'
check "HOOK-05: 취약점이 없으면 PASS, summary는 다섯 심각도 0건" body_is "$dir" '.result.status == "PASS" and .result.summary == {CRITICAL: 0, HIGH: 0, MEDIUM: 0, LOW: 0, UNKNOWN: 0} and .result.findings == [] and .result.error == null'
check "HOOK-05: Trivy 버전·DB 시각·빌드 주소를 담는다" body_is "$dir" '.result.trivyVersion == "0.76.1" and .result.dbUpdatedAt != null and (.result.buildUrl | endswith("/1/"))'
check "HOOK-05: 정적 앱은 이미지를 검사하지 않는다" bash -c "! grep -q -- '--image-src\|--input' '$dir/docker.args'"
check "HOOK-05: 토큰을 로그에 남기지 않는다" bash -c "! grep -q 'secret-' '$dir/out.log'"
run_publish clean frontend -- error "중단" >/dev/null
check "HOOK-05: 이미 보냈으면 post의 ERROR 보내기는 아무것도 하지 않는다" test "$(calls "$dir")" = 1

image="$WORK/publish-image.json"
lows=()
for i in $(seq 1 204); do lows+=("$(vuln "CVE-2026-1$(printf '%03d' "$i")" LOW "low-$i" 1.0.0 '')"); done
vuln_report "$REGISTRY/apps/app-3@$DIGEST (ubuntu 24.04)" os-pkgs "${lows[@]}" "$(vuln CVE-2026-0100 CRITICAL openssl 3.0.13 3.0.14)" >"$image"
dir=$(run_publish container fullstack APP_KIND=container IMAGE_NAME="$REGISTRY/apps/app-3@$DIGEST" FAKE_IMAGE="$image" \
  IMAGE_REGISTRY="$REGISTRY" IMAGE_REGISTRY_USERNAME=robot IMAGE_REGISTRY_PASSWORD=secret-registry-password)
check "HOOK-05: 고칠 버전이 있는 CRITICAL이 있으면 FAIL" body_is "$dir" '.result.status == "FAIL"'
check "HOOK-05: findings는 심각도 순 최대 200건, blocking 표시" body_is "$dir" '(.result.findings | length) == 200 and .result.findings[0].id == "CVE-2026-0100" and .result.findings[0].blocking == true and .result.findings[1].blocking == false'
check "HOOK-05: summary는 자르기 전 전체 건수" body_is "$dir" '.result.summary.CRITICAL == 1 and .result.summary.LOW == 204'
check "HOOK-05: 항목은 계약의 필드만 담는다" body_is "$dir" '.result.findings[0] | keys == ["blocking","description","fixedVersion","id","installedVersion","package","severity","target","title"]'

warn="$WORK/publish-warn.json"
vuln_report frontend/package-lock.json lang-pkgs "$(vuln CVE-2026-0200 MEDIUM mid-lib 1.0.0 1.0.1)" >"$warn"
dir=$(run_publish warn frontend FAKE_LOCKFILE="$warn")
check "HOOK-05: 경고만 있으면 WARN" body_is "$dir" '.result.status == "WARN" and .result.findings[0].target == "frontend/package-lock.json"'

dir=$(run_publish bad-kind frontend APP_KIND=lambda)
check "HOOK-05: 검사하지 못하면 실패로 끝난다" status_is "$dir" 1
check "HOOK-05: 검사하지 못한 이유를 ERROR로 보낸다" body_is "$dir" '.result.status == "ERROR" and (.result.error | contains("APP_KIND")) and .result.findings == []'

dir=$(run_publish bad-ref frontend GIT_REF=0000000000000000000000000000000000000000)
check "HOOK-05: 소스를 받지 못해도 ERROR를 보낸다" body_is "$dir" '.result.status == "ERROR" and .result.error == "공개할 커밋의 소스를 받지 못했습니다."'
check "HOOK-05: ERROR에 저장소 주소를 넣지 않는다" bash -c "! grep -q 'publish-git' '$dir/curl.body'"

dir=$(run_publish bad-scan-id frontend SCAN_ID=not-a-uuid)
check "HOOK-05: 검사 ID가 틀리면 보내지 않는다" bash -c "[ \"\$(cat '$dir/status')\" = 1 ] && [ ! -f '$dir/curl.calls' ]"

dir=$(run_publish aborted frontend -- error "보안 검사가 끝나기 전에 중단되었습니다.")
check "HOOK-05: 결과 없이 중단되면 post가 ERROR를 보낸다" body_is "$dir" '.result.status == "ERROR" and .result.error == "보안 검사가 끝나기 전에 중단되었습니다."'

dir=$(run_publish resend frontend FAKE_CURL_STATUS=22)
check "HOOK-05: 보내지 못하면 실패로 끝난다" status_is "$dir" 1
run_publish resend frontend -- error "중단" >/dev/null
check "HOOK-05: post는 만든 결과(ERROR가 아님)를 다시 보낸다" body_is "$dir" '.result.status == "PASS"'

# --- 실제 Docker로 Trivy 돌려 보기(선택, GSCODE_CI_TEST_DOCKER=1) ---
if [ "${GSCODE_CI_TEST_DOCKER:-}" = 1 ]; then
  export PATH=$REAL_PATH
  run_real_secrets() {
    local ws=$1
    mkdir -p "$ws/.gscode"
    (cd "$ws" && CI_APP_JOB=real-1 CI_BUILD_NAME=real-1-1 CI_STATE="$ws/.gscode" bash "$CI/checks/secrets.sh" >"$ws/out.log" 2>&1)
    echo $? >"$ws/status"
  }
  ws=$(make_workspace real-template-fe frontend true); run_real_secrets "$ws"
  check "실제 Trivy: frontend 템플릿은 비밀정보 검사를 경고 없이 통과한다" status_and_no_warnings "$ws" 0
  ws=$(make_workspace real-template-fs fullstack true); run_real_secrets "$ws"
  check "실제 Trivy: fullstack 템플릿은 비밀정보 검사를 경고 없이 통과한다" status_and_no_warnings "$ws" 0
  ws=$(make_workspace real-secret frontend sh -c "mkdir -p frontend/src/__tests__ && printf 'const k = \"$AWS_LIKE\"\nconst rrn = \"$RRN_VALID\"\n' >frontend/src/__tests__/a.spec.ts"); run_real_secrets "$ws"
  check "실제 Trivy: 테스트 파일의 AWS 키도 G-01로 실패한다" failure_at "$ws" G-01 frontend/src/__tests__/a.spec.ts
  check "실제 Trivy: 주민등록번호는 G-15로 실패한다" failure_at "$ws" G-15 frontend/src/__tests__/a.spec.ts
  ws=$(make_workspace real-lockfile frontend true)
  (cd "$ws" && CI_APP_JOB=real-1 CI_BUILD_NAME=real-1-1 CI_STATE="$ws" bash -c "source '$CI/lib.sh'; source '$CI/trivy.sh'; trivy_prepare_db && trivy_scan_lockfile src" >"$ws/lock.json" 2>"$ws/out.log")
  echo $? >"$ws/status"
  check "실제 Trivy: 취약점 DB를 받아 잠금 파일을 검사한다" bash -c "[ \"\$(cat '$ws/status')\" = 0 ] && jq -e '.Results' '$ws/lock.json' >/dev/null"
  export PATH="$FAKE_BIN:$PATH"
fi

echo "통과 $passed, 실패 $failed"
[ "$failed" -eq 0 ]
