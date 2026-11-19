#!/usr/bin/env bash
# 운영 측정 전 로컬 리허설: 시나리오를 로컬 E2E에서 아주 짧게 한 번씩 돌려 도구 버그를 미리 찾습니다(S15P31A406-604).
#   tools/load-test/rehearse.sh [st00 st01 ...]     (기본: st00~st09 모두)
# 각 시나리오를 run.sh로 돌리므로 전송량 계산·사전 확인·k6·보고서까지 운영과 같은 경로를 탑니다. 단계·시간만 짧게 바꿉니다.
# 로컬(TARGET_NAME=local, REMOTE_HOST 없음)에서만 돕니다. 운영 설정 파일로는 거절합니다.
# 결과는 results/<날짜>-rehearsal/에 생기고, 마지막에 시나리오별 통과·실패·건너뜀 표를 보여 줍니다. 하나라도 실패하면 종료 코드 1입니다.
set -uo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=lib/load-env.sh
. "$HERE/lib/load-env.sh"
load_loadtest_env "$HERE"

if [ "${TARGET_NAME:-local}" != local ] || [ -n "${REMOTE_HOST:-}" ]; then
  echo "리허설은 로컬 E2E에서만 돌립니다(지금 TARGET_NAME=${TARGET_NAME:-}, REMOTE_HOST=${REMOTE_HOST:+있음}). 운영 설정 파일(LOADTEST_ENV)을 빼고 다시 실행하세요." >&2
  exit 2
fi
export TARGET_NAME=local
export RUN_ID=${RUN_ID:-$(date +%Y%m%d)-rehearsal}

# 시나리오별 짧은 설정: 단계 2개 이상(단계 전환 확인), 각 몇 초. 운영 기본값은 lib/defaults.js.
declare -A SHORT=(
  [st00]=""
  [st01]="RATES=5,10 HOLD_SEC=5 RAMP_SEC=2"
  [st02]="RATES=1,2 HOLD_SEC=5 RAMP_SEC=2"
  [st03]="USERS=2,4 HOLD_SEC=8 RAMP_SEC=2 POLLS=1 THINK_SEC=2"
  [st04]="USERS=2,4 WAVES=2 WAVE_SEC=4"
  [st05]="USERS=2 DURATION_SEC=8 THINK_SEC=2"
  [st06]="RATE=1 DURATION_SEC=8"
  [st07]="USERS=2 DURATION_SEC=8 RAMP_SEC=2 PERIOD_SEC=3"
  [st08]="USERS=2 DURATION_SEC=12 RAMP_SEC=2 SLICE_SEC=6 POLLS=1 THINK_SEC=2"
  [st09]="RATES=5,10 HOLD_SEC=5 RAMP_SEC=2 HOLD_LAST_SEC=5"
)
CLEAR=(RATES= RATE= USERS= HOLD_SEC= RAMP_SEC= HOLD_LAST_SEC= DURATION_SEC= POLLS= THINK_SEC= PERIOD_SEC= SLICE_SEC= WAVES= WAVE_SEC= PRE_VUS= MAX_VUS=)
ALL=(st00 st01 st02 st03 st04 st05 st06 st07 st08 st09)

# 값이 없으면 그 시나리오를 건너뛰고 이유를 남깁니다.
missing() {
  case "$1" in
    st00) [ -n "${APP_HOST:-}${FULLSTACK_HOST:-}${PORTAL_TOKEN:-}" ] || echo "APP_HOST·FULLSTACK_HOST·PORTAL_TOKEN이 모두 없음" ;;
    st05) [ -n "${FULLSTACK_HOST:-}" ] && [ -n "${DATALAKE_PATH:-}${APPDB_PATH:-}" ] || echo "FULLSTACK_HOST와 DATALAKE_PATH·APPDB_PATH 중 하나가 필요" ;;
    st06|st07) [ -n "${PORTAL_ORIGIN:-}" ] && [ -n "${PORTAL_TOKEN:-}" ] || echo "PORTAL_ORIGIN·PORTAL_TOKEN이 필요" ;;
    st04) [ -n "${APP_HOST:-}" ] && [ -n "${APP_COOKIE:-}" ] && [ -n "${LARGE_PATH:-}" ] || echo "APP_HOST·APP_COOKIE·LARGE_PATH가 필요" ;;
    *) [ -n "${APP_HOST:-}" ] && [ -n "${APP_COOKIE:-}" ] || echo "APP_HOST·APP_COOKIE가 필요" ;;
  esac
}

NAMES=("$@")
[ ${#NAMES[@]} -gt 0 ] || NAMES=("${ALL[@]}")
ROWS=()
FAILED=0
for name in "${NAMES[@]}"; do
  if [ -z "${SHORT[$name]+x}" ]; then echo "모르는 시나리오: $name" >&2; exit 2; fi
  reason=$(missing "$name")
  if [ -n "$reason" ]; then
    ROWS+=("$name|건너뜀|$reason")
    continue
  fi
  echo "━━ 리허설 $name ${SHORT[$name]}"
  # 설정 파일의 운영용 단계 값이 섞이지 않게 모양 변수를 먼저 비우고 짧은 설정을 넣습니다.
  # shellcheck disable=SC2086 # 짧은 설정은 KEY=VALUE 낱말로 나눠 env에 넘깁니다.
  env "${CLEAR[@]}" ${SHORT[$name]} RESULT_SUFFIX= SCENARIO_ID= bash "$HERE/run.sh" "$name"
  code=$?
  dir="$HERE/results/$RUN_ID/ST-${name#st}"
  if [ "$code" -ne 0 ]; then
    ROWS+=("$name|실패|run.sh 종료 코드 $code")
    FAILED=1
  elif ! verdict=$(node "$HERE/report/rehearsal-check.mjs" "$dir"); then
    ROWS+=("$name|실패|$verdict")
    FAILED=1
  else
    ROWS+=("$name|통과|$verdict")
  fi
done

echo
echo "리허설 결과(results/$RUN_ID)"
echo "| 시나리오 | 결과 | 내용 |"
echo "| --- | --- | --- |"
for row in "${ROWS[@]}"; do IFS='|' read -r a b c <<< "$row"; echo "| $a | $b | $c |"; done
exit "$FAILED"
