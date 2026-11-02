#!/usr/bin/env bash
# Test 단계: Build 단계의 볼륨에서 일회용 컨테이너로 테스트를 실행합니다. 백엔드가 실패해도 프론트엔드 테스트까지 돌려 결과를 함께 남깁니다.
source "$(dirname "$0")/lib.sh"

# 관리자가 G-05(테스트 통과) 자동 검사를 끈 묶음이면 테스트를 실행하지 않습니다.
if ! rule_checked G-05; then
  log "G-05 자동 검사를 끈 규칙 묶음이라 테스트를 건너뜁니다."
  exit 0
fi

kind=$(app_kind)
failed=()

if [ "$kind" = container ]; then
  log "백엔드 테스트를 실행합니다. (gradlew test)"
  run_gradle test || failed+=(백엔드)
fi
# 테스트의 콘솔 출력은 Gradle과 같이 로그에 남기지 않습니다(--silent).
log "프론트엔드 테스트를 실행합니다. (vitest run --silent)"
run_npm_tool npx --no-install vitest run --silent || failed+=(프론트엔드)

if [ ${#failed[@]} -gt 0 ]; then
  fail "테스트가 실패했습니다: ${failed[*]}. 위 로그의 실패한 테스트를 고친 뒤 다시 배포하세요. 테스트를 지우거나 건너뛰게 만들면 안 됩니다(G-05)."
fi
log "테스트를 통과했습니다."
