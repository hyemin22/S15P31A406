#!/usr/bin/env bash
# 부하 시나리오 하나를 k6(Docker 이미지, 버전 고정)로 실행하고, 서버 지표를 함께 모은 뒤 보고서를 만듭니다.
#   tools/load-test/run.sh <st00|st01|...|st09> [k6 run 추가 인자...]
# 설정은 tools/load-test/.env.loadtest(커밋하지 않음, .env.loadtest.example 참고)와 셸 환경 변수에서 읽습니다.
# 쿠키·토큰 값은 명령줄에 넣지 않고 환경 변수로만 컨테이너에 넘깁니다.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
K6_IMAGE=${K6_IMAGE:-grafana/k6:1.3.0}

[ $# -ge 1 ] || { sed -n 2,5p "$0"; exit 2; }
NAME=$1; shift
# 설정 파일은 셸에서 이미 준 값을 덮지 않습니다(예: APP_COOKIE=... run.sh st01).
if [ -f "$HERE/.env.loadtest" ]; then
  while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in ''|\#*) continue ;; esac
    key=${line%%=*}
    [ -z "${!key+x}" ] && export "$line"
  done < "$HERE/.env.loadtest"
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
OUT="$HERE/results/$RUN_ID/$SCENARIO_ID${RESULT_SUFFIX:+-$RESULT_SUFFIX}"
mkdir -p "$OUT"
export RUN_STARTED_AT=$(date -u +%Y-%m-%dT%H:%M:%SZ)
echo "▶ $SCENARIO_ID ($SCRIPT) → $OUT"

# 서버 지표 수집(선택). 로컬은 프로세스, 쿠버네티스는 pod 상태를 모읍니다.
SAMPLERS=()
if [ -n "${SAMPLE_LOCAL_TARGETS:-}" ]; then
  powershell -NoProfile -ExecutionPolicy Bypass -File "$(cygpath -w "$HERE/monitor/sample-process.ps1")" \
    -Targets "$SAMPLE_LOCAL_TARGETS" -Out "$(cygpath -w "$OUT/server-process.csv")" &
  SAMPLERS+=("$OUT/server-process.csv")
fi
if [ -n "${SAMPLE_K8S_CONTEXT:-}" ]; then
  bash "$HERE/monitor/sample-k8s.sh" "$SAMPLE_K8S_CONTEXT" "$OUT/server-k8s.csv" ${SAMPLE_K8S_NAMESPACES:-gscode} &
  SAMPLERS+=("$OUT/server-k8s.csv")
fi
stop_samplers() { for f in "${SAMPLERS[@]}"; do touch "$f.stop"; done; wait 2>/dev/null || true; }
trap stop_samplers EXIT
[ ${#SAMPLERS[@]} -gt 0 ] && sleep 4   # 기준값을 몇 개 먼저 남깁니다.

# 로컬은 *.gscode.localhost를 호스트(Docker Desktop의 Envoy LoadBalancer)로 보냅니다.
HOSTS=()
if [ "$TARGET_NAME" = local ]; then
  for h in ${APP_HOST:-} ${FULLSTACK_HOST:-}; do HOSTS+=(--add-host "$h:host-gateway"); done
fi
PASS=()
for v in APP_HOST APP_COOKIE FULLSTACK_HOST DATALAKE_PATH APPDB_PATH EXTRA_PATHS LARGE_PATH PORTAL_ORIGIN OPS_ORIGIN PORTAL_TOKEN \
         STORE_PAGE_SIZE INSECURE_TLS SCENARIO_ID TARGET_NAME RUN_STARTED_AT \
         RATES RATE USERS HOLD_SEC RAMP_SEC HOLD_LAST_SEC DURATION_SEC WITHIN_SEC POLLS THINK_SEC PERIOD_SEC SLICE_SEC PRE_VUS MAX_VUS; do
  [ -n "${!v:-}" ] && PASS+=(-e "$v")
done

set +e
MSYS_NO_PATHCONV=1 docker run --rm -i "${HOSTS[@]}" "${PASS[@]}" -e RESULT_DIR=/results -e K6_CSV_TIME_FORMAT=unix_milli \
  -v "$(cygpath -w "$HERE"):/scripts:ro" -v "$(cygpath -w "$OUT"):/results" -w /scripts \
  "$K6_IMAGE" run --quiet --out csv=/results/raw.csv.gz \
  --system-tags status,method,name,scenario,expected_response,error_code,check \
  "scenarios/$SCRIPT" "$@" 2>&1 | tee "$OUT/k6.log"
CODE=${PIPESTATUS[0]}
set -e
stop_samplers; trap - EXIT
echo "k6 종료 코드: $CODE"
node "$HERE/report/build-report.mjs" "$OUT" || echo "보고서 생성 실패(원본 결과는 $OUT에 있음)"
exit "$CODE"
