#!/usr/bin/env bash
# 파이프라인이 어떻게 끝나든 마지막에 실행합니다. 중단(타임아웃, 사용자 중단)되면 Jenkins는 docker 명령만 끝내므로,
# 이 빌드의 라벨이 붙은 컨테이너를 지우고 빌드 볼륨을 지웁니다. 앱의 캐시 볼륨은 다음 빌드를 위해 남깁니다.
source "$(dirname "$0")/lib.sh"
set +e

containers=$(docker ps -aq --filter "label=$BUILD_LABEL")
if [ -n "$containers" ]; then
  # shellcheck disable=SC2086
  docker rm -f $containers >/dev/null 2>&1
fi
docker volume rm -f "$BUILD_VOLUME" >/dev/null 2>&1
# 보고서는 이미 빌드 첨부 파일로 보관했습니다. 현재 빌드의 상태 폴더만 정리합니다.
if [[ ${BUILD_NUMBER:-} =~ ^[0-9]+$ ]] &&
  [ -n "${WORKSPACE:-}" ] &&
  [ "$CI_STATE" = "${WORKSPACE%/}/.gscode/$BUILD_NUMBER" ]; then
  rm -rf -- "$CI_STATE"
fi
exit 0
