#!/usr/bin/env bash
# 운영 측정 감시(계획 8.6 즉시 중단 조건). 10초마다 노드 수와 플랫폼 pod 재시작 수를 읽고(읽기 명령만),
# 시작할 때보다 늘면 원격 부하 발생 서버의 k6 컨테이너를 멈춥니다. <출력 폴더>/watchdog.stop이 생기면 측정이 끝난 것입니다.
# collect.stop은 서버 지표 수집(sample-k8s.sh)이 끝나며 지우므로, 감시는 따로 둔 신호 파일을 봅니다.
#
# 측정이 끝난 뒤에도 WATCHDOG_TAIL_SEC(기본 60초) 동안 더 봅니다. 부하 끝 무렵 생존 확인이 실패하기 시작하면
# 재시작은 몇십 초 뒤에 일어나므로(생존 확인 20초 × 3회), 끝나는 순간 한 번 보는 것으로는 놓칩니다(S15P31A406-612).
# 결과는 watchdog.log에 남고, 늘어난 pod는 「네임스페이스/pod 이전→지금」으로 적습니다.
#   watchdog.sh <컨텍스트> <원격 호스트> <키 파일> <출력 폴더>
set -u
CONTEXT=$1; REMOTE=$2; KEY=$3; OUT=$4
NAMESPACES=${WATCHDOG_NAMESPACES:-gscode gscode-gateway envoy-gateway-system}
INTERVAL=${WATCHDOG_INTERVAL_SEC:-10}
TAIL=${WATCHDOG_TAIL_SEC:-60}
LOG="$OUT/watchdog.log"
K() { MSYS_NO_PATHCONV=1 kubectl --context "$CONTEXT" "$@"; }
nodes() { K get nodes --no-headers 2>/dev/null | wc -l | tr -d ' '; }
# pod마다 한 줄: "<네임스페이스>/<pod> <컨테이너 재시작 합계>"
pod_restarts() {
  for ns in $NAMESPACES; do
    K -n "$ns" get pods -o jsonpath='{range .items[*]}{.metadata.name}{" "}{range .status.containerStatuses[*]}{.restartCount}{" "}{end}{"\n"}{end}' 2>/dev/null |
      awk -v ns="$ns" 'NF { s = 0; for (i = 2; i <= NF; i++) s += $i; print ns "/" $1, s }'
  done
}
total() { printf '%s\n' "$1" | awk 'NF { s += $2 } END { print s + 0 }'; }
# 시작 때보다 재시작이 늘어난 pod(새로 생긴 pod는 0에서 셈)
increased() {
  awk 'NR == FNR { if (NF) b[$1] = $2; next } NF && $2 > b[$1] + 0 { printf "%s%s %d→%d", sep, $1, b[$1] + 0, $2; sep = ", " } END { print "" }' \
    <(printf '%s\n' "$BASE") <(printf '%s\n' "$1")
}

N0=$(nodes); BASE=$(pod_restarts); R0=$(total "$BASE")
echo "$(date +%T) 감시 시작: 노드 $N0대, 재시작 합계 $R0" >> "$LOG"
STOP="$OUT/watchdog.stop"
rm -f "$STOP"
trap 'rm -f "$STOP"' EXIT

N=$N0; R=$R0; SNAP=$BASE
# 한 번 읽고, 시작보다 늘었으면 참(0)을 돌려줍니다.
changed() {
  N=$(nodes); SNAP=$(pod_restarts); R=$(total "$SNAP")
  [ "$N" -gt "$N0" ] || [ "$R" -gt "$R0" ]
}
detail() {
  local pods; pods=$(increased "$SNAP")
  echo "노드 $N0→$N대, 재시작 합계 $R0→$R${pods:+ ($pods)}"
}

FOUND=
while [ ! -e "$STOP" ]; do
  sleep "$INTERVAL"
  if changed; then
    echo "$(date +%T) 중단: $(detail). 원격 k6를 멈춥니다." | tee -a "$LOG" >&2
    ssh -i "$KEY" -o BatchMode=yes -o LogLevel=ERROR "$REMOTE" 'docker ps -q --filter ancestor=grafana/k6:1.3.0 | xargs -r docker stop -t 5' >/dev/null 2>&1
    FOUND=1
    break
  fi
done

# 측정 끝 뒤 확인: k6는 이미 끝났으므로 멈추지 않고 기록만 합니다.
if [ -z "$FOUND" ] && [ "$TAIL" -gt 0 ]; then
  END=$((SECONDS + TAIL))
  while :; do
    if changed; then
      echo "$(date +%T) 측정 끝 뒤 발견: $(detail). 이 측정 중 부하의 영향일 수 있습니다." | tee -a "$LOG" >&2
      break
    fi
    [ "$SECONDS" -ge "$END" ] && break
    sleep "$INTERVAL"
  done
fi
echo "$(date +%T) 감시 끝: 노드 $N대, 재시작 합계 $R (시작 $R0)" >> "$LOG"
