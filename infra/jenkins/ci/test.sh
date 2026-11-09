#!/usr/bin/env bash
# Test 단계: Build 단계의 볼륨에서 일회용 컨테이너로 테스트를 실행합니다. 백엔드가 실패해도 프론트엔드·E2E 테스트까지 돌려 결과를 함께 남깁니다.
source "$(dirname "$0")/lib.sh"

kind=$(app_kind)
failed=()

if [ "$kind" = container ]; then
  log "백엔드 테스트를 실행합니다. (gradlew test)"
  run_gradle test || failed+=(백엔드)
fi
# 테스트의 콘솔 출력은 Gradle과 같이 로그에 남기지 않습니다(--silent).
log "프론트엔드 테스트를 실행합니다. (vitest run --silent)"
run_npm_tool npx --no-install vitest run --silent || failed+=(프론트엔드)

# E2E 테스트(ADR 0052): Build 단계가 만든 frontend/dist를 vite preview로 띄워 브라우저로 확인합니다.
# @playwright/test가 없는 앱(E2E를 넣기 전 템플릿으로 만든 앱)은 건너뜁니다.
e2e_version=$(installed_playwright_version)
if [ -z "$e2e_version" ]; then
  log "E2E 테스트를 건너뜁니다. frontend에 @playwright/test가 없습니다(E2E가 들어가기 전 템플릿으로 만든 앱)."
elif [ "$e2e_version" != "$PLAYWRIGHT_VERSION" ]; then
  log "E2E 테스트를 실행하지 못했습니다. frontend의 @playwright/test가 ${e2e_version}인데, 배포 검사는 ${PLAYWRIGHT_VERSION}만 실행합니다. 템플릿의 버전(${PLAYWRIGHT_VERSION})으로 되돌리세요."
  failed+=(E2E)
else
  pull_image "$IMAGE_PLAYWRIGHT"
  log "E2E 테스트를 실행합니다. (playwright test --forbid-only --reporter=line)"
  run_e2e npx --no-install playwright test --forbid-only --reporter=line || failed+=(E2E)
fi

if [ ${#failed[@]} -gt 0 ]; then
  fail "테스트가 실패했습니다: ${failed[*]}. 위 로그의 실패한 테스트를 고친 뒤 다시 배포하세요. 테스트를 지우거나 건너뛰게 만들면 안 됩니다(G-05)."
fi
log "테스트를 통과했습니다."
