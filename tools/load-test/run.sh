#!/usr/bin/env bash
# 부하 시나리오 하나를 k6(Docker 이미지, 버전 고정)로 실행하고, 서버 지표를 함께 모은 뒤 보고서를 만듭니다.
#   tools/load-test/run.sh <st00|st01|...|st09> [k6 run 추가 인자...]
# 설정은 LOADTEST_ENV(기본 tools/load-test/.env.loadtest, 커밋하지 않음)와 셸 환경 변수에서 읽습니다. 셸 값이 이깁니다.
# 쿠키·토큰 값은 명령줄에 넣지 않고 환경 변수(원격이면 권한 600 env 파일)로만 k6에 넘깁니다.
# REMOTE_HOST(예: ec2-user@1.2.3.4)와 REMOTE_KEY를 주면 k6는 그 서버에서 돌고, 서버 지표 수집과 보고서는 이 PC에서 합니다.
# 본 측정 전에 예상 전송량을 계산해 상한(TRANSFER_CAP_GB, 기본 50)과 비교하고, 같은 경로로 쿠키·토큰을 확인(사전 확인)합니다.
# 어느 하나라도 통과하지 못하면 측정을 시작하지 않습니다(종료 코드 4: 전송량 상한, 3: 사전 확인 실패).
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
K6_IMAGE=${K6_IMAGE:-grafana/k6:1.3.0}
winpath() { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else echo "$1"; fi; }
gb() { awk -v b="$1" 'BEGIN { printf "%.1f", b / 1e9 }'; }

[ $# -ge 1 ] || { sed -n 2,8p "$0"; exit 2; }
NAME=$1; shift
# shellcheck source=lib/load-env.sh
. "$HERE/lib/load-env.sh"
load_loadtest_env "$HERE"

# NEEDS: 사전 확인할 값(scenarios/precheck.js의 PRECHECK_NEEDS). ST-00은 그 자체가 확인이라 사전 확인을 하지 않습니다.
case "$NAME" in
  st00) SCRIPT=st00-smoke.js; ID=ST-00; NEEDS= ;;
  st01) SCRIPT=st01-auth-limit.js; ID=ST-01; NEEDS=app ;;
  st02) SCRIPT=st02-first-visit.js; ID=ST-02; NEEDS=app ;;
  st03) SCRIPT=st03-steady.js; ID=ST-03; NEEDS=app ;;
  st04) SCRIPT=st04-new-version.js; ID=ST-04; NEEDS=app,large ;;
  st05) SCRIPT=st05-fullstack.js; ID=ST-05; NEEDS=fullstack ;;
  st06) SCRIPT=st06-app-store.js; ID=ST-06; NEEDS=portal ;;
  st07) SCRIPT=st07-notifications.js; ID=ST-07; NEEDS=portal ;;
  st08) SCRIPT=st08-soak.js; ID=ST-08; NEEDS=app ;;
  # ST-09는 ST-01의 마지막 단계를 길게 유지해 auth 과부하가 운영 관리 알림으로 번지는지 봅니다.
  st09) SCRIPT=st01-auth-limit.js; ID=ST-09; NEEDS=app; export HOLD_LAST_SEC=${HOLD_LAST_SEC:-120} ;;
  *) echo "모르는 시나리오: $NAME" >&2; exit 2 ;;
esac
export SCENARIO_ID=${SCENARIO_ID:-$ID}
export TARGET_NAME=${TARGET_NAME:-local}
RUN_ID=${RUN_ID:-$(date +%Y%m%d)-$TARGET_NAME}
RESULT_NAME="$SCENARIO_ID${RESULT_SUFFIX:+-$RESULT_SUFFIX}"
RUN_DIR="$HERE/results/$RUN_ID"
OUT="$RUN_DIR/$RESULT_NAME"

# 1) 예상 전송량: 이 측정(RUN_ID)에서 이미 쓴 전송량(실측)과 더해 상한과 비교합니다. 로컬은 요금이 없어 보여 주기만 합니다.
EST_DURATION_SEC=0 EST_BYTES=0 EST_USED_BYTES=0 EST_CAP_BYTES=0
if EST=$(node "$HERE/estimate.mjs" "$NAME" --shell --used "$RUN_DIR" 2>&1); then
  # 숫자 값 줄만 읽습니다(경고 문구 등은 버림).
  eval "$(printf '%s\n' "$EST" | grep -E '^EST_[A-Z_]+=[0-9]+$')"
  echo "예상: 부하 약 $((EST_DURATION_SEC / 60))분 $((EST_DURATION_SEC % 60))초, 전송 약 $(gb "$EST_BYTES")GB (이 측정에서 이미 $(gb "$EST_USED_BYTES")GB, 상한 $(gb "$EST_CAP_BYTES")GB)"
  if [ "$TARGET_NAME" != local ] && [ $((EST_BYTES + EST_USED_BYTES)) -gt "$EST_CAP_BYTES" ]; then
    echo "전송량 상한을 넘습니다. 단계·시간을 줄이거나(node tools/load-test/estimate.mjs로 다시 계산) 상한을 바꿀 근거가 있으면 TRANSFER_CAP_GB를 정합니다(계획 8.7)." >&2
    exit 4
  fi
elif [ "$TARGET_NAME" != local ]; then
  echo "예상 전송량을 계산하지 못해 측정을 시작하지 않습니다: $EST" >&2
  exit 4
else
  echo "예상 전송량을 계산하지 못했습니다(로컬이라 계속): $EST"
fi

mkdir -p "$OUT"
echo "▶ $RESULT_NAME ($SCRIPT) → $OUT"

VARS=(APP_HOST APP_COOKIE FULLSTACK_HOST FULLSTACK_COOKIE DATALAKE_PATH APPDB_PATH EXTRA_PATHS LARGE_PATH PORTAL_ORIGIN OPS_ORIGIN PORTAL_TOKEN
      STORE_PAGE_SIZE INSECURE_TLS GUARD_CONSECUTIVE SCENARIO_ID TARGET_NAME RUN_STARTED_AT PRECHECK_NEEDS PRECHECK_MIN_SEC
      RATES RATE USERS HOLD_SEC RAMP_SEC HOLD_LAST_SEC DURATION_SEC POLLS THINK_SEC PERIOD_SEC SLICE_SEC PRE_VUS MAX_VUS WAVES WAVE_SEC)

# k6를 한 번 돌립니다. 로컬은 Docker, 원격은 REMOTE_HOST에서 돌리고 결과 폴더의 파일을 가져옵니다.
#   run_k6 <결과 폴더> <원격 작업 폴더 이름> <로그 파일> <k6 인자...>
run_k6() {
  local out=$1 remote_name=$2 log=$3 code
  shift 3
  set +e
  if [ -n "${REMOTE_HOST:-}" ]; then
    # 원격: 스크립트를 보내고, 값은 권한 600 env 파일로 넘긴 뒤 실행이 끝나면 지웁니다.
    local ssh=(ssh -i "$REMOTE_KEY" -o LogLevel=ERROR -o StrictHostKeyChecking=accept-new -o ServerAliveInterval=30 "$REMOTE_HOST")
    local scp=(scp -q -i "$REMOTE_KEY" -o LogLevel=ERROR -o StrictHostKeyChecking=accept-new)
    local envtmp v
    envtmp=$(mktemp)
    chmod 600 "$envtmp"
    for v in "${VARS[@]}"; do [ -n "${!v:-}" ] && printf '%s=%s\n' "$v" "${!v}" >> "$envtmp"; done
    printf 'RESULT_DIR=/results\nK6_CSV_TIME_FORMAT=unix_milli\n' >> "$envtmp"
    "${ssh[@]}" "mkdir -p lt/scenarios lt/lib lt/out/$remote_name && rm -f lt/out/$remote_name/* && chmod 777 lt/out/$remote_name && umask 077 && cat > lt/run.env" < "$envtmp"
    rm -f "$envtmp"
    "${scp[@]}" "$HERE"/scenarios/*.js "$REMOTE_HOST:lt/scenarios/"
    "${scp[@]}" "$HERE"/lib/*.js "$REMOTE_HOST:lt/lib/"
    "${ssh[@]}" "cd lt && docker run --rm --env-file run.env --ulimit nofile=1048576:1048576 -v \$HOME/lt:/scripts:ro -v \$HOME/lt/out/$remote_name:/results -w /scripts $K6_IMAGE ${*@Q}; c=\$?; rm -f run.env; exit \$c" 2>&1 | tee "$log"
    code=${PIPESTATUS[0]}
    "${scp[@]}" "$REMOTE_HOST:lt/out/$remote_name/*" "$out/"
  else
    local pass=() hosts=() v h
    for v in "${VARS[@]}"; do [ -n "${!v:-}" ] && pass+=(-e "$v"); done
    # 로컬은 *.localhost(예: *.gscode.localhost)를 호스트(Docker Desktop의 Envoy LoadBalancer)로 보냅니다.
    if [ "$TARGET_NAME" = local ]; then
      for h in ${APP_HOST:-} ${FULLSTACK_HOST:-}; do case "$h" in *.localhost) hosts+=(--add-host "$h:host-gateway") ;; esac; done
    fi
    MSYS_NO_PATHCONV=1 docker run --rm -i "${hosts[@]}" "${pass[@]}" -e RESULT_DIR=/results -e K6_CSV_TIME_FORMAT=unix_milli \
      -v "$(winpath "$HERE"):/scripts:ro" -v "$(winpath "$out"):/results" -w /scripts \
      "$K6_IMAGE" "$@" 2>&1 | tee "$log"
    code=${PIPESTATUS[0]}
  fi
  set -e
  return "$code"
}

# 2) 사전 확인(ST-00 사전 확인): 본 측정과 같은 경로·같은 값으로 쿠키·토큰이 유효한지 보고, 실패하면 시작하지 않습니다(PRECHECK=0으로 끔).
if [ -n "$NEEDS" ] && [ "${PRECHECK:-1}" != 0 ]; then
  export PRECHECK_NEEDS=$NEEDS
  # 포털 토큰은 예상 부하 시간 + 여유 30초 동안 남아 있어야 합니다.
  export PRECHECK_MIN_SEC=$((EST_DURATION_SEC + 30))
  echo "사전 확인($NEEDS)"
  if ! run_k6 "$OUT" "$RESULT_NAME-precheck" "$OUT/precheck.log" run --quiet scenarios/precheck.js; then
    echo "사전 확인에 실패해 $RESULT_NAME 측정을 시작하지 않습니다. $OUT/precheck.log를 보고 쿠키·토큰을 새로 받은 뒤 다시 실행하세요." >&2
    exit 3
  fi
fi

export RUN_STARTED_AT=$(date -u +%Y-%m-%dT%H:%M:%SZ)

# 3) 운영 관리 DB(app_health·notification) 읽기 전용 조회: OPS_DB_PSQL을 주면 측정 전후 상태를 결과 폴더에 남깁니다.
ops_db() {
  [ -n "${OPS_DB_PSQL:-}" ] || return 0
  bash "$HERE/monitor/ops-db-snapshot.sh" "$1" "$OUT" "$RUN_STARTED_AT" || echo "운영 관리 DB 조회 실패($1). 측정은 계속합니다."
}
ops_db before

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

# 4) 본 측정
CODE=0
run_k6 "$OUT" "$RESULT_NAME" "$OUT/k6.log" run --quiet --out csv=/results/raw.csv.gz \
  --system-tags status,method,name,scenario,expected_response,error_code,check "scenarios/$SCRIPT" "$@" || CODE=$?
stop_samplers; trap - EXIT
echo "k6 종료 코드: $CODE"
ops_db after
[ -d "$HERE/node_modules/echarts" ] || echo "그래프 라이브러리가 없습니다. tools/load-test에서 npm ci를 먼저 실행하세요."
node "$HERE/report/build-report.mjs" "$OUT" || echo "보고서 생성 실패(원본 결과는 $OUT에 있음)"
exit "$CODE"
