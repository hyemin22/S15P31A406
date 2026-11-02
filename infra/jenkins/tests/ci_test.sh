#!/usr/bin/env bash
# 표준 파이프라인 단계 스크립트(infra/jenkins/ci) 중 Docker 없이 확인할 수 있는 부분의 테스트입니다.
# - verify.sh: 검사 버전 선택, 켠 규칙(CHECKED_RULES)만 검사, 표준 템플릿 구조 검사와 앱 종류 판정, 앱 DB 마이그레이션 정적 검사(policy-v1.1)
# - lib.sh의 limit_log: 로그 상한
# - thumbnail.sh: 썸네일 촬영 입력 검사, 결과 검사, 업로드(docker·curl은 가짜)
# 실행: bash infra/jenkins/tests/ci_test.sh  (저장소 어디서든, bash·git·jq가 필요합니다)
set -uo pipefail

ROOT=$(cd "$(dirname "$0")/../../.." && pwd)
CI="$ROOT/infra/jenkins/ci"
TEMPLATES="$ROOT/development-guardrail/templates"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
passed=0
failed=0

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
  local ws=$1 app_type=$2 policy_ref=${3-policy-v1.0} check_ref=${4-} checked_rules=${5-}
  (
    cd "$ws" || exit 1
    CI_APP_JOB=test-1 CI_BUILD_NAME=test-1-1 CI_STATE="$ws/.gscode" APP_TYPE=$app_type POLICY_REF="$policy_ref" CHECK_REF="$check_ref" \
      CHECKED_RULES="$checked_rules" \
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

# 규칙 버전은 실제 검사 구현에 대응해야 하며 이전 적용 버전을 재사용하지 않습니다.
ws=$(make_workspace policy-version frontend true); mkdir_state "$ws"; run_verify "$ws" STATIC_WEBSITE policy-v1.0
check "선택한 검사 구현의 규칙 버전을 남긴다" test "$(cat "$ws/.gscode/policy-ref")" = policy-v1.0
run_verify "$ws" STATIC_WEBSITE policy-does-not-exist
check "지원하지 않는 규칙 버전은 거절한다" status_is "$ws" 1
check "지원하지 않는 버전을 안내한다" output_has "$ws" "지원하지 않는 검사 버전"
check "미지원 버전 실패에 이전 적용 버전을 남기지 않는다" test ! -s "$ws/.gscode/policy-ref"
run_verify "$ws" STATIC_WEBSITE ''
check "규칙 버전 누락은 거절한다" status_is "$ws" 1
check "규칙 버전 누락을 안내한다" output_has "$ws" "POLICY_REF"
run_verify "$ws" STATIC_WEBSITE '' policy-v1.0
check "검사 버전이 있어도 규칙 묶음 버전이 없으면 거절한다" status_is "$ws" 1

# 운영 관리에서 문장만 바꾼 묶음은 이전 묶음의 검사 버전(CHECK_REF)으로 검사하고, 결과에는 규칙 묶음 버전을 남깁니다(ADR 0025).
run_verify "$ws" STATIC_WEBSITE policy-v1.3 policy-v1.0
check "검사 버전으로 검사 구현을 고른다" status_is "$ws" 0
check "결과에는 규칙 묶음 버전을 남긴다" test "$(cat "$ws/.gscode/policy-ref")" = policy-v1.3
run_verify "$ws" STATIC_WEBSITE policy-v1.0 policy-v9.9
check "지원하지 않는 검사 버전은 묶음 버전이 지원 버전이어도 거절한다" status_is "$ws" 1
check "검사 버전 실패에 규칙 버전을 남기지 않는다" test ! -s "$ws/.gscode/policy-ref"

# 검사 버전 policy-v1.1: 구조 검사(G-04)에 앱 DB 마이그레이션 정적 검사(G-14)를 더합니다.
M=backend/src/main/resources/db/migration
APP=backend/src/main/resources/application.yaml
ws=$(make_workspace v11-template fullstack true); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB policy-v1.1
check "v1.1: fullstack 템플릿은 그대로 통과한다" status_is "$ws" 0
check "v1.1: 구조 검사 결과(앱 종류)를 그대로 남긴다" kind_is "$ws" container

ws=$(make_workspace v11-ok fullstack sh -c "mkdir -p $M && printf 'CREATE TABLE item (id BIGINT);
CREATE INDEX item_idx ON item (id);
-- VACUUM은 주석이면 괜찮다
' >$M/V1__init.sql && printf 'CREATE FUNCTION f() RETURNS int AS \$\$
BEGIN
  RETURN 1;
END;
\$\$ LANGUAGE plpgsql;
' >$M/V2__fn.sql"); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB policy-v1.1
check "v1.1: 트랜잭션 안의 SQL 마이그레이션은 통과한다" status_is "$ws" 0

ws=$(make_workspace v11-tx fullstack sh -c "mkdir -p $M && printf 'CREATE INDEX CONCURRENTLY i ON t (id);
VACUUM t;
BEGIN;
COMMIT;
GRANT SELECT ON t TO x;
' >$M/V1__bad.sql"); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB policy-v1.1
check "v1.1: 트랜잭션 밖 문장은 실패한다" status_is "$ws" 1
check "v1.1: 위반 줄마다 G-14로 알려 준다" output_has "$ws" "위반 5건"
check "v1.1: 실패는 G-14와 줄 번호를 JSON으로 남긴다" jq -e -s '.[0].ruleId == "G-14" and .[0].location.path == "'"$M"'/V1__bad.sql" and .[0].location.line == 1' "$ws/.gscode/failures.jsonl"

ws=$(make_workspace v11-ddl fullstack sed -i 's/ddl-auto: none/ddl-auto: update/; s/group: true/group: false/' "$APP"); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB policy-v1.1
check "v1.1: ddl-auto update와 group false는 실패한다" output_has "$ws" "위반 2건"
check "v1.1: ddl-auto 위반을 알려 준다" output_has "$ws" "ddl-auto는 none·validate만"

ws=$(make_workspace v11-validate fullstack sed -i 's/ddl-auto: none/ddl-auto: validate/' "$APP"); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB policy-v1.1
check "v1.1: ddl-auto validate는 통과한다" status_is "$ws" 0

ws=$(make_workspace v11-files fullstack sh -c "mkdir -p $M && touch $M/R__view.sql $M/V1__a.sql.conf"); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB policy-v1.1
check "v1.1: V<번호>__<설명>.sql 외의 마이그레이션 파일은 실패한다" output_has "$ws" "위반 2건"

ws=$(make_workspace v11-structure fullstack sh -c "rm backend/gradlew && mkdir -p $M && printf 'VACUUM;
' >$M/V1__v.sql"); mkdir_state "$ws"; run_verify "$ws" FE_BE_DB policy-v1.1
check "v1.1: 구조 위반과 G-14 위반을 함께 알려 준다" status_is "$ws" 1
check "v1.1: 구조 위반도 알려 준다" output_has "$ws" "위치: backend/gradlew"
check "v1.1: G-14 위반도 알려 준다" output_has "$ws" "\[G-14\]"

ws=$(make_workspace v11-frontend frontend true); mkdir_state "$ws"; run_verify "$ws" STATIC_WEBSITE policy-v1.1
check "v1.1: 정적 앱은 G-14 검사 없이 통과한다" status_is "$ws" 0

# 관리자가 끈 규칙은 검사하지 않습니다(CHECKED_RULES). 없으면(이전 배포 플랫폼) 검사 버전의 규칙을 모두 검사합니다.
ws=$(make_workspace checked-g14-off fullstack sh -c "mkdir -p $M && printf 'VACUUM;
' >$M/V1__v.sql"); mkdir_state "$ws"
run_verify "$ws" FE_BE_DB policy-v1.3 policy-v1.1 G-04,G-05
check "켠 규칙: G-14를 끄면 마이그레이션 검사를 건너뛴다" status_is "$ws" 0
check "켠 규칙: 건너뛴 검사를 알려 준다" output_has "$ws" "G-14 자동 검사를 끈"
run_verify "$ws" FE_BE_DB policy-v1.3 policy-v1.1 G-04,G-05,G-14
check "켠 규칙: G-14를 켜면 마이그레이션 검사를 한다" output_has "$ws" "\[G-14\]"
check "켠 규칙: 켠 G-14 위반은 실패한다" status_is "$ws" 1

ws=$(make_workspace checked-g04-off fullstack rm backend/gradlew); mkdir_state "$ws"
run_verify "$ws" FE_BE_DB policy-v1.3 policy-v1.1 none
check "켠 규칙: 모두 끄면(none) 구조 위반으로 실패하지 않는다" status_is "$ws" 0
check "켠 규칙: 끈 G-04 위반은 알리기만 한다" output_has "$ws" "G-04 자동 검사 꺼짐"
check "켠 규칙: 끈 규칙 위반은 결과 JSON에 남기지 않는다" test ! -s "$ws/.gscode/failures.jsonl"
check "켠 규칙: G-04를 꺼도 앱 종류는 판정한다" kind_is "$ws" container
run_verify "$ws" FE_BE_DB policy-v1.3 policy-v1.1
check "켠 규칙: 목록이 없으면 검사 버전의 규칙을 모두 검사한다" status_is "$ws" 1
run_verify "$ws" FE_BE_DB policy-v1.3 policy-v1.1 'G-04;rm'
check "켠 규칙: 형식이 틀린 목록은 거절한다" output_has "$ws" "CHECKED_RULES"
(cd "$ws" && CI_APP_JOB=test-1 CI_BUILD_NAME=test-1-1 CI_STATE="$ws/.gscode" CHECKED_RULES=G-04 bash "$CI/test.sh" >"$ws/out.log" 2>&1)
check "켠 규칙: G-05를 끄면 테스트를 건너뛴다" output_has "$ws" "G-05 자동 검사를 끈"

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
  printf 'policy-v1.0\n' >"$ws/.gscode/policy-ref"
  case "$reason" in
    missing-token) run_rejected_checkout "$ws" https://gitlab.example.com/team/app.git main '' ;;
    invalid-url) run_rejected_checkout "$ws" https://untrusted.example.com/app.git main dummy ;;
    invalid-ref) run_rejected_checkout "$ws" https://gitlab.example.com/team/app.git '--invalid' dummy ;;
  esac
  check "$reason 소스 받기 전 검증 실패" status_is "$ws" 1
  check "$reason 실패에 이전 규칙 위반을 남기지 않는다" test ! -s "$ws/.gscode/failures.jsonl"
  check "$reason 실패에 이전 검사 버전을 남기지 않는다" test ! -s "$ws/.gscode/policy-ref"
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

echo "통과 $passed, 실패 $failed"
[ "$failed" -eq 0 ]
