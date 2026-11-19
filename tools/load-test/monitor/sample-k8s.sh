#!/usr/bin/env bash
# 쿠버네티스 측정용 서버 지표 수집. 읽기 명령(kubectl get, kubectl exec … cat)만 쓰고 아무것도 바꾸지 않습니다.
# 컨텍스트를 반드시 직접 넘깁니다(기본 컨텍스트를 쓰지 않음). <출력 폴더>/collect.stop 파일이 생기면 끝납니다.
#
#   sample-k8s.sh <컨텍스트> <출력 폴더>
#
# 1) pod 상태(server-k8s.csv, 15초마다): 네임스페이스 SAMPLE_K8S_NAMESPACES의 pod 준비 상태·재시작 수
# 2) 컨테이너 CPU·메모리(server-process.csv, 5초마다): SAMPLE_K8S_TARGETS의 컨테이너 cgroup 값
#    운영 EKS에는 metrics-server가 없어 kubectl top을 쓸 수 없으므로, 컨테이너 안의 /sys/fs/cgroup/cpu.stat(누적 CPU 시간)과
#    memory.current를 읽습니다. 형식은 로컬 프로세스 수집(sample-process.ps1)과 같아 보고서가 같은 방식으로 계산합니다.
#    SAMPLE_K8S_TARGETS 예: "auth=gscode/deploy/auth,redis=gscode/deploy/redis,gw-signer=gscode-gateway/deploy/static-gateway:s3-signer"
#    (이름=네임스페이스/대상[:컨테이너]). deploy/…는 pod 하나를 고르므로 pod가 여러 개면 pod/…로 하나씩 적습니다.
set -u
CONTEXT=$1; OUT=$2
STOP="$OUT/collect.stop"
NAMESPACES=${SAMPLE_K8S_NAMESPACES:-gscode gscode-gateway envoy-gateway-system}
TARGETS=${SAMPLE_K8S_TARGETS:-}
K() { MSYS_NO_PATHCONV=1 kubectl --context "$CONTEXT" "$@"; }

pod_status() {
  echo 'ts_ms,namespace,pod,ready,restarts,cpu_m,mem_mi' > "$OUT/server-k8s.csv"
  while [ ! -e "$STOP" ]; do
    ts=$(($(date +%s) * 1000))
    for ns in $NAMESPACES; do
      K -n "$ns" get pods --no-headers \
        -o custom-columns='POD:.metadata.name,READY:.status.containerStatuses[*].ready,RESTARTS:.status.containerStatuses[*].restartCount' 2>/dev/null |
        while read -r pod ready restarts; do echo "$ts,$ns,$pod,${ready//,/;},${restarts//,/;},," >> "$OUT/server-k8s.csv"; done
    done
    sleep 15
  done
}

cgroup() {
  local name=$1 spec=$2
  local ns=${spec%%/*} rest=${spec#*/} container=
  case "$rest" in *:*) container=${rest##*:}; rest=${rest%:*} ;; esac
  while [ ! -e "$STOP" ]; do
    ts=$(date +%s%3N)
    out=$(K -n "$ns" exec "$rest" ${container:+-c "$container"} -- cat /sys/fs/cgroup/cpu.stat /sys/fs/cgroup/memory.current 2>/dev/null)
    usec=$(echo "$out" | awk '/^usage_usec/{print $2}')
    mem=$(echo "$out" | awk 'NF==1 && $1 ~ /^[0-9]+$/{print $1}' | tail -1)
    if [ -n "$usec" ]; then echo "$ts,$name,$(awk -v u="$usec" 'BEGIN{printf "%.3f", u/1e6}'),$mem," >> "$OUT/server-process.csv"; fi
    sleep "${SAMPLE_INTERVAL_SEC:-5}"
  done
}

rm -f "$STOP"
echo 'ts_ms,target,cpu_s,mem_bytes,threads' > "$OUT/server-process.csv"
pod_status &
IFS=',' read -ra PAIRS <<< "$TARGETS"
for pair in "${PAIRS[@]}"; do
  [ -n "$pair" ] && cgroup "${pair%%=*}" "${pair#*=}" &
done
wait
rm -f "$STOP"
