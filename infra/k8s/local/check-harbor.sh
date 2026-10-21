#!/usr/bin/env bash
# Docker Desktop Kubernetes의 pod가 Harbor에서 이미지를 직접 받는지 확인합니다.
# Harbor에만 있는 새 이미지(매번 digest가 다름)를 올리고, pod가 그 digest로 받는지와 그 요청이 Harbor에 닿았는지를 봅니다.
# 실패하면 원인(노드 설정, Harbor, 로봇 계정, 미러)을 알려 줍니다. 만든 pod와 이미지는 끝나면 지웁니다.
# 저장소 루트에서 실행합니다: bash infra/k8s/local/check-harbor.sh
# 배경과 원리는 docs/wiki/03-conventions/local-k8s-harbor.md에 있습니다.
set -uo pipefail

CONTEXT=docker-desktop
HARBOR_URL=http://localhost:18084
REGISTRY_HOST=host.docker.internal:18084
REPO=apps/harbor-check
CRANE_IMAGE=gcr.io/go-containerregistry/crane:debug
POD=gscode-harbor-check

ROOT=$(git rev-parse --show-toplevel)
ENV_FILE="$ROOT/.env"
K="kubectl --context $CONTEXT"
env_value() { grep -E "^$1=" "$ENV_FILE" | tail -1 | cut -d= -f2- || true; }

pass() { printf '[통과] %s\n' "$*"; }
fail() { printf '[실패] %s\n' "$*"; FAILED=1; }
FAILED=0

ADMIN_PASSWORD=$(env_value HARBOR_ADMIN_PASSWORD)
ROBOT_NAME=$(env_value HARBOR_ROBOT_NAME)
ROBOT_SECRET=$(env_value HARBOR_ROBOT_SECRET)

cleanup() {
  $K delete pod "$POD" --ignore-not-found --wait=false >/dev/null 2>&1
  $K -n kube-system delete pod gscode-registry-read --ignore-not-found --wait=false >/dev/null 2>&1
  [ -n "$ADMIN_PASSWORD" ] && curl -s -o /dev/null -u "admin:$ADMIN_PASSWORD" -X DELETE \
    "$HARBOR_URL/api/v2.0/projects/apps/repositories/harbor-check"
}
trap cleanup EXIT

# 1. 클러스터와 Harbor
if ! $K get nodes >/dev/null 2>&1; then
  fail "Kubernetes($CONTEXT)에 연결할 수 없습니다. Docker Desktop 설정에서 Kubernetes를 켭니다."; exit 1
fi
if [ "$(curl -s -o /dev/null -w '%{http_code}' "$HARBOR_URL/api/v2.0/ping")" = 200 ]; then
  pass "Harbor가 $HARBOR_URL 에서 응답합니다."
else
  fail "Harbor가 응답하지 않습니다. bash infra/k8s/local/bootstrap.sh 를 실행합니다."; exit 1
fi
if [ -z "$ROBOT_NAME" ] || [ -z "$ROBOT_SECRET" ]; then
  fail ".env에 HARBOR_ROBOT_NAME, HARBOR_ROBOT_SECRET가 없습니다. bootstrap.sh를 다시 실행합니다."; exit 1
fi

# 2. 노드의 containerd 설정(Harbor 주소는 미러를 거치지 않음)
NODE=$($K get nodes -o jsonpath='{.items[0].metadata.name}')
cat <<EOF | $K apply -f - >/dev/null
apiVersion: v1
kind: Pod
metadata:
  name: gscode-registry-read
  namespace: kube-system
spec:
  nodeName: $NODE
  restartPolicy: Never
  containers:
    - name: read
      image: busybox:1.37
      command: ['sh', '-c', 'cat "/certs.d/$REGISTRY_HOST/hosts.toml" 2>/dev/null || echo MISSING']
      volumeMounts:
        - name: certs
          mountPath: /certs.d
          readOnly: true
  volumes:
    - name: certs
      hostPath:
        path: /etc/containerd/certs.d
EOF
$K -n kube-system wait pod/gscode-registry-read --for=jsonpath='{.status.phase}'=Succeeded --timeout=60s >/dev/null 2>&1
HOSTS_TOML=$($K -n kube-system logs gscode-registry-read 2>/dev/null)
if printf '%s' "$HOSTS_TOML" | grep -q "server = \"http://$REGISTRY_HOST\""; then
  pass "노드에 $REGISTRY_HOST 직접 연결 설정이 있습니다."
else
  fail "노드에 Harbor 연결 설정이 없습니다(Kubernetes 초기화 뒤 흔함). bootstrap.sh를 다시 실행합니다."
fi

# 3. Harbor에만 있는 새 이미지를 로봇 계정으로 올림(라벨에 시각을 넣어 매번 새 digest). 아키텍처는 노드에 맞춤
STAMP=$(date +%Y%m%d%H%M%S)
ARCH=$($K get nodes -o jsonpath='{.items[0].status.nodeInfo.architecture}')
DIGEST=$(MSYS_NO_PATHCONV=1 docker run --rm --entrypoint sh "$CRANE_IMAGE" -c "
  crane auth login $REGISTRY_HOST -u '$ROBOT_NAME' -p '$ROBOT_SECRET' --insecure >/dev/null 2>&1 &&
  crane copy --insecure --platform linux/$ARCH docker.io/library/busybox:1.37 $REGISTRY_HOST/$REPO:base >/dev/null 2>&1 &&
  crane mutate --insecure --label gscode.check=$STAMP $REGISTRY_HOST/$REPO:base -t $REGISTRY_HOST/$REPO:$STAMP 2>/dev/null | sed -E 's/.*@//'
")
if printf '%s' "$DIGEST" | grep -qE '^sha256:[0-9a-f]{64}$'; then
  pass "로봇 계정으로 $REPO:$STAMP 을 올렸습니다($DIGEST)."
else
  fail "Harbor에 이미지를 올리지 못했습니다. 로봇 계정 값이나 Harbor 주소(externalURL)를 확인합니다."; exit 1
fi

# 4. pod가 digest로 받는지(항상 레지스트리에 묻도록 imagePullPolicy: Always)
cat <<EOF | $K apply -f - >/dev/null
apiVersion: v1
kind: Pod
metadata:
  name: $POD
spec:
  restartPolicy: Never
  containers:
    - name: check
      image: $REGISTRY_HOST/$REPO@$DIGEST
      imagePullPolicy: Always
      command: ['sh', '-c', 'echo pulled-from-harbor']
EOF
PHASE=
for _ in $(seq 1 45); do
  PHASE=$($K get pod "$POD" -o jsonpath='{.status.phase}' 2>/dev/null)
  REASON=$($K get pod "$POD" -o jsonpath='{.status.containerStatuses[0].state.waiting.reason}' 2>/dev/null)
  [ "$PHASE" = Succeeded ] || [ "$PHASE" = Failed ] || [ "$REASON" = ImagePullBackOff ] && break
  sleep 2
done
# 이전 실행의 같은 이름 pod 이벤트가 섞이지 않도록 이번 pod의 UID로 거릅니다.
POD_UID=$($K get pod "$POD" -o jsonpath='{.metadata.uid}' 2>/dev/null)
EVENTS=$($K get events --field-selector "involvedObject.uid=$POD_UID" -o custom-columns=M:.message --no-headers 2>/dev/null)
if [ "$PHASE" = Succeeded ]; then
  pass "pod가 $REGISTRY_HOST/$REPO@$DIGEST 를 받아 실행했습니다."
else
  fail "pod가 이미지를 받지 못했습니다(상태: ${PHASE:-?} ${REASON:-})."
  if printf '%s' "$EVENTS" | grep -q 'registry-mirror'; then
    echo "       이벤트에 registry-mirror가 보입니다. 노드가 Docker Desktop 미러로 받고 있습니다. bootstrap.sh를 다시 실행합니다."
  fi
  printf '%s\n' "$EVENTS" | grep -i pull | sed 's/^/       /'
fi

# 5. 노드(containerd)의 요청이 실제로 Harbor에 닿았는지. 이미지를 올린 crane의 요청과 구분하려고 사용자 에이전트를 봅니다.
if $K -n harbor logs deploy/harbor-nginx --since=5m 2>/dev/null | grep "manifests/$DIGEST" | grep '"containerd/' | grep -q '" 200 '; then
  pass "Harbor 접근 로그에 노드(containerd)가 이 digest를 받은 기록이 있습니다(미러가 아니라 Harbor에서 받음)."
else
  fail "Harbor 접근 로그에 노드(containerd)가 이 digest를 받은 기록이 없습니다."
fi

[ "$FAILED" = 0 ] && echo "모두 통과했습니다." || exit 1
