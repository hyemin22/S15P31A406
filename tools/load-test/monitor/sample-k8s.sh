#!/usr/bin/env bash
# 쿠버네티스 측정용: pod의 준비 상태·재시작 수(와 metrics-server가 있으면 CPU·메모리)를 주기적으로 CSV에 남깁니다.
# 읽기 명령(kubectl get, kubectl top)만 씁니다. 컨텍스트를 반드시 직접 넘깁니다(기본 컨텍스트를 쓰지 않음).
# 사용: sample-k8s.sh <컨텍스트> <출력 CSV> <네임스페이스...>   — <출력>.stop 파일이 생기면 끝납니다.
set -u
CONTEXT=$1; OUT=$2; shift 2
NAMESPACES=("$@")
INTERVAL=${SAMPLE_INTERVAL_SEC:-15}
echo 'ts_ms,namespace,pod,ready,restarts,cpu_m,mem_mi' > "$OUT"
while [ ! -e "$OUT.stop" ]; do
  ts=$(($(date +%s) * 1000))
  for ns in "${NAMESPACES[@]}"; do
    top=$(kubectl --context "$CONTEXT" -n "$ns" top pod --no-headers 2>/dev/null | awk '{gsub("m","",$2); gsub("Mi","",$3); print $1","$2","$3}')
    kubectl --context "$CONTEXT" -n "$ns" get pods --no-headers \
      -o custom-columns='POD:.metadata.name,READY:.status.containerStatuses[*].ready,RESTARTS:.status.containerStatuses[*].restartCount' 2>/dev/null |
      while read -r pod ready restarts; do
        usage=$(echo "$top" | awk -F, -v p="$pod" '$1==p{print $2","$3}')
        echo "$ts,$ns,$pod,${ready//,/;},${restarts//,/;},${usage:-,}" >> "$OUT"
      done
  done
  sleep "$INTERVAL"
done
rm -f "$OUT.stop"
