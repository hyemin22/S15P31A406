# 표준 파이프라인(pipelines/gscode-pipeline.Jenkinsfile)의 단계 스크립트가 함께 쓰는 설정과 함수입니다.
# 사용자 코드(빌드 스크립트, 테스트, npm 스크립트)는 Jenkins 컨테이너가 아니라 단계마다 새로 띄우는 일회용 컨테이너에서 실행합니다.
# 일회용 컨테이너에는 Docker 소켓과 Credential을 주지 않고, 이 빌드의 볼륨과 이 앱의 캐시 볼륨만 붙입니다(ADR 0013).
#
# 파이프라인이 넘기는 환경 변수
# - CI_APP_JOB: 앱 Job 이름(<도메인>-<프로젝트 ID>). ECR 저장소와 캐시 볼륨 이름에 씁니다.
# - CI_BUILD_NAME: 이 빌드의 이름(<앱 Job>-<빌드 번호>). 빌드 볼륨 이름과 컨테이너 라벨에 씁니다.
# - CI_STATE: Jenkins 쪽 상태 폴더. 단계끼리 결과(커밋, 앱 종류, 산출물 참조)를 파일로 넘깁니다. 사용자 코드는 이 폴더를 볼 수 없습니다.
set -euo pipefail

: "${CI_APP_JOB:?CI_APP_JOB이 필요합니다}"
: "${CI_BUILD_NAME:?CI_BUILD_NAME이 필요합니다}"
: "${CI_STATE:?CI_STATE가 필요합니다}"

CI_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

# 빌드 도구 이미지입니다. 템플릿의 버전(.nvmrc, Java toolchain)과 맞추고, 올릴 때는 템플릿과 함께 확인합니다.
IMAGE_NODE=node:24.22.0-bookworm-slim
IMAGE_JDK=eclipse-temurin:21.0.12.1_1-jdk-noble
IMAGE_HELPER=alpine:3.22.2
IMAGE_AWS=amazon/aws-cli:2.38.2
IMAGE_ORAS=ghcr.io/oras-project/oras:v1.3.0
# E2E 테스트의 브라우저 이미지입니다(ADR 0052). 앱의 @playwright/test가 이 버전과 같아야 이미지의 브라우저를 씁니다.
# 올릴 때는 템플릿 frontend/package.json의 @playwright/test와 썸네일 이미지(ci/thumbnail/Dockerfile)를 같은 MR에서 함께 올립니다.
PLAYWRIGHT_VERSION=1.64.1
IMAGE_PLAYWRIGHT=mcr.microsoft.com/playwright:v${PLAYWRIGHT_VERSION}-noble
# 비밀정보·취약점 검사 도구입니다(ADR 0047). 태그와 함께 digest로 고정합니다. 올릴 때는 tests/ci_test.sh의 실제 Trivy 검사를 돌려 봅니다.
IMAGE_TRIVY=aquasec/trivy:0.76.1@sha256:790fd66d1697395d8693d1acaa1ea702406a20f109b6fc7bac8db623eca6c06c
# 백엔드 Lint(ktlint)는 사용자 빌드 스크립트가 아니라 Jenkins 이미지에 넣은 이 버전의 CLI로 실행합니다.
# 템플릿 build.gradle.kts의 ktlint { version }과 같은 값으로 둡니다(tests/ci_test.sh가 확인합니다). jar는 Jenkins Dockerfile이 받습니다.
KTLINT_VERSION=1.5.0
KTLINT_JAR=${KTLINT_JAR:-/opt/gscode/tools/ktlint-cli-${KTLINT_VERSION}-all.jar}

# 일회용 컨테이너 하나가 쓸 수 있는 자원입니다. Jenkins는 빌드를 동시에 둘까지 실행합니다(casc의 numExecutors).
CI_CPUS=${CI_CPUS:-2}
CI_MEMORY=${CI_MEMORY:-4g}

# 사용자 코드가 남기는 로그의 상한입니다. 명령마다 앞 1500줄과 끝 500줄만 남기고, 한 줄은 1000바이트에서 자릅니다.
LOG_HEAD_LINES=1500
LOG_TAIL_LINES=500
LOG_LINE_BYTES=1000

BUILD_VOLUME="gscode-build-${CI_BUILD_NAME}"
CACHE_VOLUME="gscode-cache-${CI_APP_JOB}"
BUILD_LABEL="gscode.ci.build=${CI_BUILD_NAME}"

log() {
  echo "[gscode] $*"
}

fail() {
  echo "[gscode] $*" >&2
  exit 1
}

# 표준 입력을 로그 상한에 맞춰 줄여서 내보냅니다. 앞부분은 바로 흘려보내고, 끝부분은 모아 두었다가 마지막에 내보냅니다.
limit_log() {
  LC_ALL=C awk -v head="$LOG_HEAD_LINES" -v tail="$LOG_TAIL_LINES" -v width="$LOG_LINE_BYTES" '
    {
      line = $0
      if (length(line) > width) line = substr(line, 1, width) " ...(줄이 길어 잘랐습니다)"
      n++
      if (n <= head) { print line; fflush(); next }
      buf[(n - head - 1) % tail] = line
    }
    END {
      rest = n - head
      if (rest <= 0) exit
      start = 0
      if (rest > tail) {
        printf "...(로그가 길어 중간 %d줄을 생략했습니다. 명령마다 앞 %d줄과 끝 %d줄만 남깁니다)\n", rest - tail, head, tail
        start = rest - tail
      }
      for (i = start; i < rest; i++) print buf[i % tail]
    }'
}

# 사용자 코드를 일회용 컨테이너에서 실행합니다. 출력은 로그 상한을 거치고, 종료 코드는 그대로 돌려줍니다.
# 사용법: run_user_step <이미지> <빌드 볼륨 안의 작업 폴더> <명령...>  (표준 입력을 컨테이너에 넘깁니다)
run_user_step() {
  run_user_step_with "" "$@"
}

# run_user_step에 docker run 옵션을 더합니다. 옵션은 이 파일에서 정한 고정 값만 넘깁니다(공백으로 나눔).
# 사용법: run_user_step_with "<추가 옵션>" <이미지> <작업 폴더> <명령...>
run_user_step_with() {
  local extra=$1 image=$2 workdir=$3
  shift 3
  local status=0
  # shellcheck disable=SC2086 # 추가 옵션은 공백으로 나눠 넘깁니다.
  docker run --rm -i $extra \
    --label "$BUILD_LABEL" \
    --user 1000:1000 \
    --cap-drop ALL \
    --security-opt no-new-privileges \
    --pids-limit 2048 \
    --cpus "$CI_CPUS" \
    --memory "$CI_MEMORY" \
    -e HOME=/tmp \
    -e CI=true \
    -e NO_COLOR=1 \
    -e GRADLE_USER_HOME=/cache/gradle \
    -e npm_config_cache=/cache/npm \
    -v "$BUILD_VOLUME:/w" \
    -v "$CACHE_VOLUME:/cache" \
    -w "/w/$workdir" \
    "$image" "$@" 2>&1 | limit_log || status=${PIPESTATUS[0]}
  return "$status"
}

# 빌드 볼륨의 파일을 다루는 보조 컨테이너입니다(root, 네트워크 없음). 사용자 코드는 실행하지 않습니다.
# 사용법: run_helper <sh 스크립트>  (표준 입력을 컨테이너에 넘깁니다)
run_helper() {
  docker run --rm -i \
    --label "$BUILD_LABEL" \
    --network none \
    -v "$BUILD_VOLUME:/w" \
    -v "$CACHE_VOLUME:/cache" \
    "$IMAGE_HELPER" sh -euc "$1"
}

# Verify 단계가 남긴 앱 종류(static: 정적 앱, container: 컨테이너 앱)입니다.
app_kind() {
  cat "$CI_STATE/app-kind"
}

# 이미지 저장소가 없으면(로컬 확인) 산출물을 만들기만 하고 Push하지 않습니다.
registry_enabled() {
  [ -n "${IMAGE_REGISTRY:-}" ]
}

# 이미지가 없을 때만 조용히 받습니다. 받는 과정이 빌드 로그를 채우지 않게 합니다.
pull_image() {
  local image
  for image in "$@"; do
    docker image inspect "$image" >/dev/null 2>&1 || docker pull -q "$image" >/dev/null
  done
}

# 백엔드 Gradle 작업을 실행합니다. 로그 수준은 파이프라인이 정하고(info·debug를 켜지 않음), init 스크립트로 테스트 출력 설정을 덮어씁니다.
# init 스크립트는 표준 입력으로 넘겨 컨테이너 안 /tmp에 둡니다. 사용자 코드가 볼륨에 남긴 파일로 바꿔치기할 수 없습니다.
run_gradle() {
  run_user_step "$IMAGE_JDK" backend sh -c \
    'cat >/tmp/gscode.init.gradle && exec sh ./gradlew --no-daemon --console=plain -Dorg.gradle.logging.level=lifecycle -I /tmp/gscode.init.gradle "$@"' \
    gradlew "$@" <"$CI_DIR/gscode.init.gradle"
}

# 프론트엔드 명령을 실행합니다. 명령은 파이프라인에 고정하고 package.json의 scripts를 쓰지 않습니다.
run_npm_tool() {
  run_user_step "$IMAGE_NODE" frontend "$@" </dev/null
}

# E2E 테스트를 브라우저 이미지에서 실행합니다(ADR 0052). 외부 네트워크는 쓰지 않고(--network none, 컨테이너 안 127.0.0.1은 씀),
# Chromium이 공유 메모리를 넉넉히 쓰게 하며, 브라우저 자식 프로세스를 거두도록 init을 둡니다.
run_e2e() {
  run_user_step_with "--network none --shm-size 1g --init" "$IMAGE_PLAYWRIGHT" frontend "$@" </dev/null
}

# 앱에 설치된 @playwright/test 버전입니다. 없으면 빈 값입니다. 사용자 파일이므로 버전 모양의 값만 받습니다.
installed_playwright_version() {
  run_helper '
    f=/w/frontend/node_modules/@playwright/test/package.json
    [ -f "$f" ] || exit 0
    sed -n "s/^  \"version\": \"\([0-9][0-9A-Za-z.+-]*\)\",\{0,1\}\$/\1/p" "$f" | head -n 1' </dev/null
}

# jq 배열을 한 줄로 냅니다. 필드는 단위 구분 문자(0x1f)로 나누므로 IFS=$'\x1f' read로 읽습니다(빈 필드도 자리를 지킵니다).
# 필드 안의 줄바꿈·탭·구분 문자는 공백으로 바꿉니다.
JQ_FIELDS='map(if . == null then "" else tostring | gsub("[\u001f\r\n\t]+"; " ") end) | join("\u001f")'

# ECR 레지스트리 호스트(<계정>.dkr.ecr.<리전>.amazonaws.com)인지 봅니다.
is_ecr() {
  [[ ${IMAGE_REGISTRY:-} == *.dkr.ecr.*.amazonaws.com ]]
}

# 레지스트리 호스트에서 ECR 리전을 읽습니다.
ecr_region() {
  local region=${IMAGE_REGISTRY#*.dkr.ecr.}
  echo "${region%%.*}"
}

# 레지스트리 계정을 REGISTRY_USERNAME, REGISTRY_PASSWORD에 채웁니다. Push Image와 Trivy 이미지 검사가 함께 씁니다.
# ECR이면 AWS 키(AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY)로 로그인 비밀번호를 받고, 그 밖(로컬 Harbor)은 IMAGE_REGISTRY_USERNAME·PASSWORD를 씁니다.
registry_credentials() {
  if is_ecr; then
    : "${AWS_ACCESS_KEY_ID:?Jenkins에 ECR용 AWS 키가 설정되지 않았습니다}"
    : "${AWS_SECRET_ACCESS_KEY:?Jenkins에 ECR용 AWS 키가 설정되지 않았습니다}"
    pull_image "$IMAGE_AWS"
    REGISTRY_USERNAME=AWS
    REGISTRY_PASSWORD=$(docker run --rm --label "$BUILD_LABEL" \
      -e AWS_ACCESS_KEY_ID -e AWS_SECRET_ACCESS_KEY -e AWS_REGION="$(ecr_region)" \
      "$IMAGE_AWS" ecr get-login-password) || fail "ECR 로그인에 실패했습니다. Jenkins의 ECR용 AWS 키를 확인하세요."
  else
    : "${IMAGE_REGISTRY_USERNAME:?ECR이 아닌 레지스트리의 계정(IMAGE_REGISTRY_USERNAME)이 설정되지 않았습니다}"
    : "${IMAGE_REGISTRY_PASSWORD:?ECR이 아닌 레지스트리의 비밀번호(IMAGE_REGISTRY_PASSWORD)가 설정되지 않았습니다}"
    REGISTRY_USERNAME=$IMAGE_REGISTRY_USERNAME
    REGISTRY_PASSWORD=$IMAGE_REGISTRY_PASSWORD
  fi
}

# 검사 결과 한 건을 남깁니다. 실패는 $CI_STATE/failures.jsonl, 경고는 $CI_STATE/warnings.jsonl에 같은 모양으로 쌓습니다.
# 파이프라인이 둘을 pipeline-result.json의 failures·warnings로 옮깁니다. 콘솔에는 실패를 가드레일 설계의 형식(규칙 ID, 위치, AI에게 할 요청)으로,
# 경고는 한 줄로 알립니다. 비밀정보·개인정보 원문은 넘기지 않습니다(제목·위치만).
# 사용법: report_item <failure|warning> <규칙 ID(없으면 빈 값)> <제목> <경로(없으면 빈 값)> <줄(없으면 빈 값)> <AI에게 할 요청(없으면 빈 값)> [secretExposed]
report_item() {
  local kind=$1 rule=$2 title=$3 path=$4 line=$5 request=$6 secret=${7:-false}
  local file="$CI_STATE/failures.jsonl"
  [ "$kind" = warning ] && file="$CI_STATE/warnings.jsonl"
  jq -nc --arg rule "$rule" --arg title "$title" --arg path "$path" --arg line "$line" --arg request "$request" --argjson secret "$secret" \
    '{ruleId:(if $rule == "" then null else $rule end),title:$title,
      location:(if $path == "" then null else {path:$path,line:($line|tonumber? // null)} end),
      detail:$title,fixRequest:(if $request == "" then null else $request end),secretExposed:$secret}' >>"$file"
  local where=${path:+$path${line:+:$line}}
  if [ "$kind" = warning ]; then
    echo "[경고${rule:+ $rule}] $title${where:+ (위치: $where)}"
    return 0
  fi
  echo
  echo "[${rule:-실패}] $title"
  [ -n "$where" ] && echo "위치: $where"
  if [ -n "$request" ]; then
    echo "AI에게 이렇게 요청하세요:"
    echo "\"$request\""
  fi
  return 0
}
