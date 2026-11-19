#!/usr/bin/env bash
# 운영 측정 감시(계획 8.6 즉시 중단 조건). 10초마다 노드 수와 플랫폼 pod 재시작 수를 읽고(읽기 명령만),
# 시작할 때보다 늘면 원격 부하 발생 서버의 k6 컨테이너를 멈춥니다. <출력 폴더>/watchdog.stop이 생기면 끝납니다.
# collect.stop은 서버 지표 수집(sample-k8s.sh)이 끝나며 지우므로, 감시는 따로 둔 신호 파일을 봅니다.
#   watchdog.sh <컨텍스트> <원격 호스트> <키 파일> <출력 폴더>
set -u
CONTEXT=$1; REMOTE=$2; KEY=$3; OUT=$4
NAMESPACES=${WATCHDOG_NAMESPACES:-gscode gscode-gateway envoy-gateway-system}
K() { MSYS_NO_PATHCONV=1 kubectl --context "$CONTEXT" "$@"; }
nodes() { K get nodes --no-headers 2>/dev/null | wc -l; }
restarts() {
  for ns in $NAMESPACES; do
    K -n "$ns" get pods -o jsonpath='{range .items[*]}{range .status.containerStatuses[*]}{.restartCount}{"\n"}{end}{end}' 2>/dev/null
  done | awk '{s+=$1} END{print s+0}'
}
N0=$(nodes); R0=$(restarts)
echo "$(date +%T) 감시 시작: 노드 $N0대, 재시작 합계 $R0" >> "$OUT/watchdog.log"
STOP="$OUT/watchdog.stop"
rm -f "$STOP"
trap 'rm -f "$STOP"' EXIT
while [ ! -e "$STOP" ]; do
  sleep 10
  n=$(nodes); r=$(restarts)
  if [ "$n" -gt "$N0" ] || [ "$r" -gt "$R0" ]; then
    echo "$(date +%T) 중단: 노드 $N0→$n대, 재시작 합계 $R0→$r. 원격 k6를 멈춥니다." | tee -a "$OUT/watchdog.log" >&2
    ssh -i "$KEY" -o BatchMode=yes -o LogLevel=ERROR "$REMOTE" 'docker ps -q --filter ancestor=grafana/k6:1.3.0 | xargs -r docker stop -t 5' >/dev/null 2>&1
    break
  fi
done
