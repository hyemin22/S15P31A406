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
  local image=$1 workdir=$2
  shift 2
  local status=0
  docker run --rm -i \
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

# 관리자가 자동 검사를 켠 규칙인지 봅니다. 플랫폼은 묶음의 checkedRuleIds를 CHECKED_RULES(쉼표로 구분, 모두 끄면 none)로 보냅니다.
# CHECKED_RULES가 없으면(이전 배포 플랫폼) 검사 버전의 규칙을 모두 검사합니다(ADR 0025).
# 사용법: rule_checked G-04
rule_checked() {
  [ -z "${CHECKED_RULES:-}" ] && return 0
  case ",$CHECKED_RULES," in
    *",$1,"*) return 0 ;;
  esac
  return 1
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
