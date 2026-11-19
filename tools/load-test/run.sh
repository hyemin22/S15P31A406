#!/usr/bin/env bash
# 부하 시나리오 하나를 k6(Docker 이미지, 버전 고정)로 실행하고, 서버 지표를 함께 모은 뒤 보고서를 만듭니다.
#   tools/load-test/run.sh <st00|st01|...|st09> [k6 run 추가 인자...]
# 설정은 LOADTEST_ENV(기본 tools/load-test/.env.loadtest, 커밋하지 않음)와 셸 환경 변수에서 읽습니다. 셸 값이 이깁니다.
# 쿠키·토큰 값은 명령줄에 넣지 않고 환경 변수(원격이면 권한 600 env 파일)로만 k6에 넘깁니다.
# REMOTE_HOST(예: ec2-user@1.2.3.4)와 REMOTE_KEY를 주면 k6는 그 서버에서 돌고, 서버 지표 수집과 보고서는 이 PC에서 합니다.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
K6_IMAGE=${K6_IMAGE:-grafana/k6:1.3.0}
winpath() { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else echo "$1"; fi; }

[ $# -ge 1 ] || { sed -n 2,6p "$0"; exit 2; }
NAME=$1; shift
ENV_FILE=${LOADTEST_ENV:-$HERE/.env.loadtest}
if [ -f "$ENV_FILE" ]; then
  while IFS= read -r line || [ -n "$line" ]; do
    line=${line%$'\r'}
    case "$line" in ''|\#*) continue ;; esac
    key=${line%%=*}
    [ -z "${!key+x}" ] && export "$line"
  done < "$ENV_FILE"
fi

case "$NAME" in
  st00) SCRIPT=st00-smoke.js; ID=ST-00 ;;
  st01) SCRIPT=st01-auth-limit.js; ID=ST-01 ;;
  st02) SCRIPT=st02-first-visit.js; ID=ST-02 ;;
  st03) SCRIPT=st03-steady.js; ID=ST-03 ;;
  st04) SCRIPT=st04-new-version.js; ID=ST-04 ;;
  st05) SCRIPT=st05-fullstack.js; ID=ST-05 ;;
  st06) SCRIPT=st06-app-store.js; ID=ST-06 ;;
  st07) SCRIPT=st07-notifications.js; ID=ST-07 ;;
  st08) SCRIPT=st08-soak.js; ID=ST-08 ;;
  # ST-09는 ST-01의 마지막 단계를 길게 유지해 auth 과부하가 운영 관리 알림으로 번지는지 봅니다.
  st09) SCRIPT=st01-auth-limit.js; ID=ST-09; export HOLD_LAST_SEC=${HOLD_LAST_SEC:-120} ;;
  *) echo "모르는 시나리오: $NAME" >&2; exit 2 ;;
esac
export SCENARIO_ID=${SCENARIO_ID:-$ID}
export TARGET_NAME=${TARGET_NAME:-local}
RUN_ID=${RUN_ID:-$(date +%Y%m%d)-$TARGET_NAME}
RESULT_NAME="$SCENARIO_ID${RESULT_SUFFIX:+-$RESULT_SUFFIX}"
OUT="$HERE/results/$RUN_ID/$RESULT_NAME"
mkdir -p "$OUT"
export RUN_STARTED_AT=$(date -u +%Y-%m-%dT%H:%M:%SZ)
echo "▶ $RESULT_NAME ($SCRIPT) → $OUT"

# 서버 지표 수집(선택). 로컬은 프로세스, 쿠버네티스는 pod 상태와 컨테이너 cgroup을 모읍니다.
STOPS=()
if [ -n "${SAMPLE_LOCAL_TARGETS:-}" ]; then
  powershell -NoProfile -ExecutionPolicy Bypass -File "$(winpath "$HERE/monitor/sample-process.ps1")" \
    -Targets "$SAMPLE_LOCAL_TARGETS" -Out "$(winpath "$OUT/server-process.csv")" &
  STOPS+=("$OUT/server-process.csv.stop")
fi
if [ -n "${SAMPLE_K8S_CONTEXT:-}" ]; then
  bash "$HERE/monitor/sample-k8s.sh" "$SAMPLE_K8S_CONTEXT" "$OUT" &
  STOPS+=("$OUT/collect.stop")
  # 원격 실행이면 노드 증가·pod 재시작 때 k6를 멈추는 감시를 함께 돌립니다(WATCHDOG=0으로 끔).
  if [ -n "${REMOTE_HOST:-}" ] && [ "${WATCHDOG:-1}" != 0 ]; then
    bash "$HERE/monitor/watchdog.sh" "$SAMPLE_K8S_CONTEXT" "$REMOTE_HOST" "$REMOTE_KEY" "$OUT" &
    STOPS+=("$OUT/watchdog.stop")
  fi
fi
stop_samplers() { for f in "${STOPS[@]}"; do touch "$f"; done; wait 2>/dev/null || true; }
trap stop_samplers EXIT
[ ${#STOPS[@]} -gt 0 ] && sleep 8   # 기준값을 몇 개 먼저 남깁니다.

VARS=(APP_HOST APP_COOKIE FULLSTACK_HOST FULLSTACK_COOKIE DATALAKE_PATH APPDB_PATH EXTRA_PATHS LARGE_PATH PORTAL_ORIGIN OPS_ORIGIN PORTAL_TOKEN
      STORE_PAGE_SIZE INSECURE_TLS GUARD_CONSECUTIVE SCENARIO_ID TARGET_NAME RUN_STARTED_AT
      RATES RATE USERS HOLD_SEC RAMP_SEC HOLD_LAST_SEC DURATION_SEC WITHIN_SEC POLLS THINK_SEC PERIOD_SEC SLICE_SEC PRE_VUS MAX_VUS)
K6_ARGS=(run --quiet --out csv=/results/raw.csv.gz --system-tags status,method,name,scenario,expected_response,error_code,check "scenarios/$SCRIPT" "$@")

set +e
if [ -n "${REMOTE_HOST:-}" ]; then
  # 원격: 스크립트를 보내고, 값은 권한 600 env 파일로 넘긴 뒤 실행이 끝나면 지웁니다.
  SSH=(ssh -i "$REMOTE_KEY" -o LogLevel=ERROR -o StrictHostKeyChecking=accept-new -o ServerAliveInterval=30 "$REMOTE_HOST")
  SCP=(scp -q -i "$REMOTE_KEY" -o LogLevel=ERROR -o StrictHostKeyChecking=accept-new)
  ENVTMP=$(mktemp)
  chmod 600 "$ENVTMP"
  for v in "${VARS[@]}"; do [ -n "${!v:-}" ] && printf '%s=%s\n' "$v" "${!v}" >> "$ENVTMP"; done
  printf 'RESULT_DIR=/results\nK6_CSV_TIME_FORMAT=unix_milli\n' >> "$ENVTMP"
  "${SSH[@]}" "mkdir -p lt/scenarios lt/lib lt/out/$RESULT_NAME && rm -f lt/out/$RESULT_NAME/* && chmod 777 lt/out/$RESULT_NAME && umask 077 && cat > lt/run.env" < "$ENVTMP"
  rm -f "$ENVTMP"
  "${SCP[@]}" "$HERE"/scenarios/*.js "$REMOTE_HOST:lt/scenarios/"
  "${SCP[@]}" "$HERE"/lib/*.js "$REMOTE_HOST:lt/lib/"
  "${SSH[@]}" "cd lt && docker run --rm --env-file run.env --ulimit nofile=1048576:1048576 -v \$HOME/lt:/scripts:ro -v \$HOME/lt/out/$RESULT_NAME:/results -w /scripts $K6_IMAGE ${K6_ARGS[*]@Q}; c=\$?; rm -f run.env; exit \$c" 2>&1 | tee "$OUT/k6.log"
  CODE=${PIPESTATUS[0]}
  "${SCP[@]}" "$REMOTE_HOST:lt/out/$RESULT_NAME/*" "$OUT/"
else
  PASS=()
  for v in "${VARS[@]}"; do [ -n "${!v:-}" ] && PASS+=(-e "$v"); done
  # 로컬은 *.gscode.localhost를 호스트(Docker Desktop의 Envoy LoadBalancer)로 보냅니다.
  HOSTS=()
  if [ "$TARGET_NAME" = local ]; then
    for h in ${APP_HOST:-} ${FULLSTACK_HOST:-}; do HOSTS+=(--add-host "$h:host-gateway"); done
  fi
  MSYS_NO_PATHCONV=1 docker run --rm -i "${HOSTS[@]}" "${PASS[@]}" -e RESULT_DIR=/results -e K6_CSV_TIME_FORMAT=unix_milli \
    -v "$(winpath "$HERE"):/scripts:ro" -v "$(winpath "$OUT"):/results" -w /scripts \
    "$K6_IMAGE" "${K6_ARGS[@]}" 2>&1 | tee "$OUT/k6.log"
  CODE=${PIPESTATUS[0]}
fi
set -e
stop_samplers; trap - EXIT
echo "k6 종료 코드: $CODE"
[ -d "$HERE/node_modules/echarts" ] || echo "그래프 라이브러리가 없습니다. tools/load-test에서 npm ci를 먼저 실행하세요."
node "$HERE/report/build-report.mjs" "$OUT" || echo "보고서 생성 실패(원본 결과는 $OUT에 있음)"
exit "$CODE"
