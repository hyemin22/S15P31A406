#!/usr/bin/env bash
# 썸네일 촬영 Job(pipelines/thumbnail.Jenkinsfile)의 실제 동작입니다(S15P31A406-261, ADR 0029).
# 확인용 주소의 첫 화면을 Playwright 일회용 컨테이너로 찍고, 배포 플랫폼 썸네일 웹훅(HOOK-03)으로 올립니다.
#
# 파이프라인이 넘기는 환경 변수
# - PROJECT_ID, REQUEST_ID, TARGET_URL: Job 파라미터(배포 플랫폼이 넣음)
# - CAPTURE_TOKEN: 비밀번호 파라미터. 그 앱의 확인용 호스트에서만 10분 쓸 수 있습니다. 컨테이너에는 환경 변수로만 넘기고 명령 인자·로그에 쓰지 않습니다.
# - WEBHOOK_TOKEN: 웹훅 토큰(Credential gscode-platform-webhook-token)
# - PLATFORM_WEBHOOK_URL: HOOK-01 주소(…/api/v1/webhooks/jenkins). 올릴 주소는 같은 경로의 …/thumbnails입니다.
# - THUMBNAIL_HOST_RESOLVER_RULES: (로컬 전용) Chromium 호스트 매핑
#
# 촬영 컨테이너에는 Docker 소켓·Credential·Jenkins 폴더를 주지 않습니다. 앱 코드가 그 안의 브라우저에서 돌기 때문입니다.
set -euo pipefail
set +x

: "${PROJECT_ID:?PROJECT_ID가 필요합니다}"
: "${REQUEST_ID:?REQUEST_ID가 필요합니다}"
: "${TARGET_URL:?TARGET_URL이 필요합니다}"
: "${CAPTURE_TOKEN:?CAPTURE_TOKEN이 필요합니다}"
: "${WEBHOOK_TOKEN:?WEBHOOK_TOKEN이 필요합니다}"
: "${PLATFORM_WEBHOOK_URL:?PLATFORM_WEBHOOK_URL이 필요합니다}"

CI_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
# 테스트는 docker·curl을 가짜로 바꿉니다.
DOCKER=${DOCKER:-docker}
CURL=${CURL:-curl}
# 올리는 이미지 한도(배포 플랫폼 PROJ-13·HOOK-03과 같음)
MAX_BYTES=$((2 * 1024 * 1024))

log() { echo "[thumbnail] $*"; }
fail() {
  echo "[thumbnail] $*" >&2
  exit 1
}

[[ $PROJECT_ID =~ ^[0-9]+$ ]] || fail "PROJECT_ID 형식이 올바르지 않습니다."
[[ $REQUEST_ID =~ ^${PROJECT_ID}-[0-9a-f]{32}$ ]] || fail "REQUEST_ID 형식이 올바르지 않습니다."
# 확인용 주소(<도메인>.dev.<기본 도메인>)만 찍습니다. 로컬 E2E는 http와 포트를 씁니다.
[[ $TARGET_URL =~ ^https?://[a-z][a-z0-9-]*\.dev\.[a-z0-9.-]+(:[0-9]+)?/$ ]] || fail "TARGET_URL은 확인용 주소여야 합니다: $TARGET_URL"
[[ $PLATFORM_WEBHOOK_URL == */jenkins ]] || fail "PLATFORM_WEBHOOK_URL은 …/api/v1/webhooks/jenkins여야 합니다."
UPLOAD_URL="${PLATFORM_WEBHOOK_URL%/jenkins}/thumbnails"

# 이미지 이름에 Dockerfile·스크립트 해시를 붙여, 바뀌었을 때만 다시 만듭니다.
IMAGE_TAG=$(cat "$CI_DIR/thumbnail/Dockerfile" "$CI_DIR/thumbnail/capture.mjs" | sha256sum | cut -c1-12)
IMAGE="gscode-thumbnail:$IMAGE_TAG"
if ! "$DOCKER" image inspect "$IMAGE" >/dev/null 2>&1; then
  log "촬영 이미지를 만듭니다($IMAGE)."
  "$DOCKER" build --quiet -t "$IMAGE" "$CI_DIR/thumbnail" >/dev/null
fi

WORK=$(mktemp -d)
CONTAINER="gscode-thumbnail-$REQUEST_ID-$$"
# 시간 초과로 docker 명령만 끝나도 컨테이너는 남으므로 직접 지웁니다.
trap '"$DOCKER" rm -f "$CONTAINER" >/dev/null 2>&1 || true; rm -rf "$WORK"' EXIT
SHOT="$WORK/shot"

log "확인용 주소의 첫 화면을 찍습니다: $TARGET_URL"
# 이미지(보통 WebP, 바꾸지 못하면 JPEG)는 표준 출력으로 받습니다. Docker는 호스트에서 돌아 Jenkins 컨테이너의 폴더를 마운트할 수 없기 때문입니다.
export CAPTURE_TOKEN TARGET_URL
export THUMBNAIL_HOST_RESOLVER_RULES=${THUMBNAIL_HOST_RESOLVER_RULES:-}
timeout 180 "$DOCKER" run --rm --name "$CONTAINER" \
  --label "gscode.ci.thumbnail=$REQUEST_ID" \
  --cap-drop ALL \
  --security-opt no-new-privileges \
  --pids-limit 512 \
  --cpus 1 \
  --memory 1g \
  --shm-size 512m \
  --add-host host.docker.internal:host-gateway \
  -e CAPTURE_TOKEN -e TARGET_URL -e THUMBNAIL_HOST_RESOLVER_RULES \
  "$IMAGE" >"$SHOT" || fail "화면을 찍지 못했습니다."

size=$(wc -c <"$SHOT" | tr -d ' ')
[ "$size" -gt 0 ] || fail "찍은 이미지가 비어 있습니다."
[ "$size" -le "$MAX_BYTES" ] || fail "찍은 이미지가 2MB를 넘습니다($size바이트)."
# 형식은 파일 앞부분(매직 바이트)으로 정합니다. WebP는 RIFF????WEBP, JPEG는 ff d8 ff로 시작합니다.
magic=$(head -c 12 "$SHOT" | od -An -tx1 | tr -d ' \n')
if [[ $magic == 52494646????????57454250 ]]; then
  ext=webp type=image/webp
elif [[ $magic == ffd8ff* ]]; then
  ext=jpg type=image/jpeg
else
  fail "찍은 결과가 WebP·JPEG가 아닙니다."
fi

log "배포 플랫폼에 올립니다($type, ${size}바이트)."
# 빌드 로그에 주소·토큰이 찍히지 않게 오류 메시지를 숨깁니다(-s). 플랫폼이 재시작하는 동안을 위해 몇 번 다시 보냅니다.
"$CURL" -s -o /dev/null --fail --retry 3 --retry-delay 5 --retry-all-errors --max-time 30 \
  -X PUT \
  -H "X-GSCode-Webhook-Token: $WEBHOOK_TOKEN" \
  -F "projectId=$PROJECT_ID" \
  -F "requestId=$REQUEST_ID" \
  -F "file=@$SHOT;type=$type;filename=thumbnail.$ext" \
  "$UPLOAD_URL" || fail "배포 플랫폼에 올리지 못했습니다."
log "올렸습니다. 직접 올린 썸네일이 있으면 배포 플랫폼이 바꾸지 않습니다."
