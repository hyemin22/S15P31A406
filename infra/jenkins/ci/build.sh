#!/usr/bin/env bash
# Build 단계: 받은 소스를 이 빌드의 볼륨에 넣고, 일회용 컨테이너에서 프론트엔드와(컨테이너 앱이면) 백엔드를 빌드합니다.
# 컨테이너 앱은 Spring Boot가 프론트엔드까지 제공하므로, 프론트엔드 빌드 결과를 백엔드의 정적 리소스(static/)에 넣고 실행 jar를 만듭니다.
source "$(dirname "$0")/lib.sh"

kind=$(app_kind)
pull_image "$IMAGE_HELPER" "$IMAGE_NODE"
if [ "$kind" = container ]; then pull_image "$IMAGE_JDK"; fi

log "빌드 볼륨을 준비합니다."
docker volume create --label "$BUILD_LABEL" "$BUILD_VOLUME" >/dev/null
docker volume create --label "gscode.ci.cache=${CI_APP_JOB}" "$CACHE_VOLUME" >/dev/null
# .git은 넘기지 않습니다. 사용자 코드는 uid 1000으로 실행하므로 소유자를 맞춥니다.
tar -C src --exclude=./.git -cf - . | run_helper '
  tar -xf - -C /w
  chown -R 1000:1000 /w
  mkdir -p /cache/gradle /cache/npm
  chown 1000:1000 /cache /cache/gradle /cache/npm'

log "프론트엔드 의존성을 설치합니다. (npm ci)"
run_npm_tool npm ci --no-audit --no-fund --loglevel=warn
log "프론트엔드 타입을 검사합니다. (vue-tsc --build)"
run_npm_tool npx --no-install vue-tsc --build
log "프론트엔드를 빌드합니다. (vite build)"
run_npm_tool npx --no-install vite build

# 빌드 결과는 Push Image 단계가 그대로 올리므로, 볼륨 밖을 가리킬 수 있는 심볼릭 링크를 받지 않습니다.
run_helper '
  if [ ! -f /w/frontend/dist/index.html ]; then
    echo "[gscode] 프론트엔드 빌드 결과(frontend/dist/index.html)가 없습니다. vite.config.ts의 build.outDir를 바꾸지 마세요." >&2
    exit 1
  fi
  links=$(find /w/frontend/dist -type l)
  if [ -n "$links" ]; then
    echo "[gscode] 프론트엔드 빌드 결과에 심볼릭 링크가 있습니다: ${links#/w/}" >&2
    exit 1
  fi' </dev/null

if [ "$kind" = container ]; then
  log "프론트엔드 빌드 결과를 백엔드 정적 리소스(backend/src/main/resources/static)에 넣습니다."
  run_helper '
    static=/w/backend/src/main/resources/static
    mkdir -p "$static"
    cp -R /w/frontend/dist/. "$static"/
    chown -R 1000:1000 /w/backend/src/main/resources' </dev/null
  log "백엔드를 빌드합니다. (gradlew bootJar)"
  run_gradle bootJar
fi

log "빌드를 마쳤습니다."
