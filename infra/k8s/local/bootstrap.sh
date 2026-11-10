#!/usr/bin/env bash
# 로컬 통합(E2E) 테스트용 Docker Desktop Kubernetes를 준비합니다. 여러 번 실행해도 결과가 같습니다.
# - Harbor(ECR 대신), Envoy Gateway, Argo CD를 Helm으로 설치하고, 플랫폼 공용 리소스(infra/k8s/local)는 Argo CD가 플랫폼 저장소에서 반영하게 합니다.
# - 노드가 Harbor 이미지를 Docker Desktop 내장 미러 대신 Harbor에서 직접 받도록 containerd 설정을 넣습니다.
# - Harbor에 사용자 앱 프로젝트(apps)와 Push용 로봇 계정을 만들고, 로봇 계정 값을 .env에 넣습니다(없을 때만).
# - 앱 주소의 HTTPS 인증서(mkcert, .local-certs/gscode-localhost*.pem)와 인증 서버 확인용 mkcert 루트 CA를 클러스터에 넣습니다(S15P31A406-253).
# 저장소 루트에서 실행합니다: bash infra/k8s/local/bootstrap.sh
# 루트 compose(SeaweedFS 등)는 local-e2e-up이 따로 띄웁니다. 자세한 내용은 docs/wiki/03-conventions/local-e2e.md를 봅니다.
set -euo pipefail

CONTEXT=docker-desktop
HARBOR_PORT=18084
HARBOR_URL="http://localhost:${HARBOR_PORT}"
# 컨테이너·노드·pod가 Harbor에 닿는 이름. harbor-values.yaml의 externalURL과 같아야 합니다.
REGISTRY_HOST="host.docker.internal:${HARBOR_PORT}"

HARBOR_CHART_VERSION=1.19.4
ENVOY_GATEWAY_CHART_VERSION=1.9.2
ARGOCD_CHART_VERSION=10.10.5

ROOT=$(git rev-parse --show-toplevel)
DIR="$ROOT/infra/k8s/local"
ENV_FILE="$ROOT/.env"
K="kubectl --context $CONTEXT"
H="helm --kube-context $CONTEXT"

log() { printf '\n==> %s\n' "$*"; }
env_value() { grep -E "^$1=" "$ENV_FILE" | tail -1 | cut -d= -f2- || true; }

# --- 준비물 ---------------------------------------------------------------
if ! $K get nodes >/dev/null 2>&1; then
  echo "Docker Desktop의 Kubernetes($CONTEXT)에 연결할 수 없습니다. Docker Desktop 설정에서 Kubernetes를 켭니다." >&2
  exit 1
fi
test -f "$ENV_FILE" || { echo ".env가 없습니다. .env.example을 복사해 값을 채웁니다." >&2; exit 1; }
HARBOR_ADMIN_PASSWORD=$(env_value HARBOR_ADMIN_PASSWORD)
test -n "$HARBOR_ADMIN_PASSWORD" || { echo ".env에 HARBOR_ADMIN_PASSWORD를 넣습니다." >&2; exit 1; }

# --- 노드의 containerd: Harbor는 미러를 거치지 않고 직접 받음 -------------------------
# Docker Desktop의 kind 노드는 모든 레지스트리를 내장 미러(registry-mirror:1273)로 받는데, 미러는 Docker 엔진에 있는 이미지만 줍니다.
# Harbor 주소에만 hosts.toml을 따로 두면 그 주소는 Harbor에서 직접 받습니다. Kubernetes를 초기화하면 다시 실행합니다.
log "노드가 $REGISTRY_HOST 에서 직접 이미지를 받도록 설정"
NODE=$($K get nodes -o jsonpath='{.items[0].metadata.name}')
$K -n kube-system delete pod gscode-registry-config --ignore-not-found --wait=true >/dev/null
cat <<EOF | $K apply -f - >/dev/null
apiVersion: v1
kind: Pod
metadata:
  name: gscode-registry-config
  namespace: kube-system
spec:
  nodeName: $NODE
  restartPolicy: Never
  containers:
    - name: write
      image: busybox:1.37
      command:
        - sh
        - -c
        - |
          mkdir -p "/certs.d/$REGISTRY_HOST"
          printf 'server = "http://%s"\n\n[host."http://%s"]\n  capabilities = ["pull", "resolve"]\n' "$REGISTRY_HOST" "$REGISTRY_HOST" > "/certs.d/$REGISTRY_HOST/hosts.toml"
      volumeMounts:
        - name: certs
          mountPath: /certs.d
  volumes:
    - name: certs
      hostPath:
        path: /etc/containerd/certs.d
        type: Directory
EOF
$K -n kube-system wait pod/gscode-registry-config --for=jsonpath='{.status.phase}'=Succeeded --timeout=120s >/dev/null
$K -n kube-system delete pod gscode-registry-config --wait=false >/dev/null

# --- Harbor ---------------------------------------------------------------
log "Harbor 설치"
$H repo add harbor https://helm.goharbor.io --force-update >/dev/null
$K create namespace harbor --dry-run=client -o yaml | $K apply -f - >/dev/null
$K -n harbor create secret generic harbor-admin --from-literal=HARBOR_ADMIN_PASSWORD="$HARBOR_ADMIN_PASSWORD" \
  --dry-run=client -o yaml | $K apply -f - >/dev/null
$H upgrade --install harbor harbor/harbor --version "$HARBOR_CHART_VERSION" -n harbor \
  -f "$DIR/harbor-values.yaml" --wait --timeout 10m >/dev/null

for _ in $(seq 1 60); do
  [ "$(curl -s -o /dev/null -w '%{http_code}' "$HARBOR_URL/api/v2.0/ping")" = 200 ] && break
  sleep 2
done

log "Harbor 프로젝트 apps(공개)"
if [ "$(curl -s -o /dev/null -w '%{http_code}' -u "admin:$HARBOR_ADMIN_PASSWORD" "$HARBOR_URL/api/v2.0/projects/apps")" != 200 ]; then
  curl -sf -o /dev/null -u "admin:$HARBOR_ADMIN_PASSWORD" -H 'Content-Type: application/json' -X POST \
    "$HARBOR_URL/api/v2.0/projects" -d '{"project_name":"apps","metadata":{"public":"true"}}'
fi

# 샘플 발행 스크립트와 플랫폼이 쓰는 로봇 계정. 비밀값은 만들 때 한 번만 보여 주므로 .env에 바로 넣습니다.
# 기본 이름 접두사(robot$)의 $는 .env를 읽는 Compose가 변수로 풀어 버리므로 robot-으로 바꿉니다.
log "Harbor 로봇 계정"
curl -sf -o /dev/null -u "admin:$HARBOR_ADMIN_PASSWORD" -H 'Content-Type: application/json' -X PUT \
  "$HARBOR_URL/api/v2.0/configurations" -d '{"robot_name_prefix":"robot-"}'
if [ -z "$(env_value HARBOR_ROBOT_SECRET)" ]; then
  # .env에 비밀값이 없으면 같은 이름의 기존 계정을 지우고 새로 만듭니다.
  for ROBOT_ID in $(curl -s -u "admin:$HARBOR_ADMIN_PASSWORD" "$HARBOR_URL/api/v2.0/robots?page_size=100" \
    | grep -oE '"id":[0-9]+,[^}]*"name":"robot[-$]gscode"' | sed -nE 's/"id":([0-9]+),.*/\1/p'); do
    curl -sf -o /dev/null -u "admin:$HARBOR_ADMIN_PASSWORD" -X DELETE "$HARBOR_URL/api/v2.0/robots/$ROBOT_ID"
  done
  ROBOT=$(curl -sf -u "admin:$HARBOR_ADMIN_PASSWORD" -H 'Content-Type: application/json' -X POST "$HARBOR_URL/api/v2.0/robots" -d '{
    "name": "gscode", "level": "system", "duration": -1, "description": "GSCode local e2e",
    "permissions": [{"kind": "project", "namespace": "apps", "access": [
      {"resource": "repository", "action": "push"}, {"resource": "repository", "action": "pull"},
      {"resource": "artifact", "action": "read"}, {"resource": "tag", "action": "create"}]}]}')
  ROBOT_NAME=$(printf '%s' "$ROBOT" | sed -nE 's/.*"name":"([^"]+)".*/\1/p')
  ROBOT_SECRET=$(printf '%s' "$ROBOT" | sed -nE 's/.*"secret":"([^"]+)".*/\1/p')
  # Jenkins 파이프라인(ci/push.sh)은 같은 계정을 IMAGE_REGISTRY_USERNAME, IMAGE_REGISTRY_PASSWORD로 읽습니다.
  sed -i -E '/^(HARBOR_ROBOT_(NAME|SECRET)|IMAGE_REGISTRY_(USERNAME|PASSWORD))=/d' "$ENV_FILE"
  printf 'HARBOR_ROBOT_NAME=%s\nHARBOR_ROBOT_SECRET=%s\nIMAGE_REGISTRY_USERNAME=%s\nIMAGE_REGISTRY_PASSWORD=%s\n' \
    "$ROBOT_NAME" "$ROBOT_SECRET" "$ROBOT_NAME" "$ROBOT_SECRET" >> "$ENV_FILE"
  echo "로봇 계정을 만들고 .env에 넣었습니다."
fi

# --- Envoy Gateway, Argo CD -----------------------------------------------
log "Envoy Gateway 설치"
# 로컬은 인증 서버가 호스트에 있어 외부 인증이 Envoy Gateway Backend(auth-backend.yaml)로 호스트를 가리킵니다. Backend API를 켭니다.
$H upgrade --install eg oci://docker.io/envoyproxy/gateway-helm --version "$ENVOY_GATEWAY_CHART_VERSION" \
  --set config.envoyGateway.extensionApis.enableBackend=true \
  -n envoy-gateway-system --create-namespace --wait --timeout 5m >/dev/null

log "Argo CD 설치"
$H repo add argo https://argoproj.github.io/argo-helm --force-update >/dev/null
# 예전 값(servicePortHttps 기본 443)으로 설치된 argocd-server는 호스트 443을 차지해 Gateway의 HTTPS 443 리스너를 막습니다.
# 포트만 바꾸면 Docker Desktop이 로드밸런서를 다시 만들지 않아 443이 풀리지 않으므로 Service를 지우고 Helm이 새로 만들게 합니다.
if $K -n argocd get service argocd-server -o jsonpath='{.spec.ports[*].port}' 2>/dev/null | grep -qw 443; then
  $K -n argocd delete service argocd-server >/dev/null
  echo "호스트 443을 쓰던 argocd-server Service를 지웠습니다. 18085·18443으로 다시 만듭니다."
fi
$H upgrade --install argocd argo/argo-cd --version "$ARGOCD_CHART_VERSION" -n argocd --create-namespace \
  -f "$DIR/argocd-values.yaml" --wait --timeout 8m >/dev/null

# 배포 플랫폼이 Application을 읽을 토큰(gscode-platform 계정, argocd-values.yaml). .env에 없을 때만 새로 발급해 넣습니다.
log "Argo CD 플랫폼 계정 토큰"
if [ -z "$(env_value ARGOCD_TOKEN)" ]; then
  ARGOCD_URL=http://localhost:18085
  ADMIN_PASSWORD=$($K -n argocd get secret argocd-initial-admin-secret -o jsonpath='{.data.password}' | base64 -d)
  SESSION=$(curl -sf -H 'Content-Type: application/json' -X POST "$ARGOCD_URL/api/v1/session" \
    -d "{\"username\":\"admin\",\"password\":\"$ADMIN_PASSWORD\"}" | sed -nE 's/.*"token":"([^"]+)".*/\1/p')
  TOKEN=$(curl -sf -H "Authorization: Bearer $SESSION" -H 'Content-Type: application/json' -X POST \
    "$ARGOCD_URL/api/v1/account/gscode-platform/token" -d '{"id":"local-e2e"}' | sed -nE 's/.*"token":"([^"]+)".*/\1/p')
  [ -n "$TOKEN" ] || { echo "Argo CD 플랫폼 계정 토큰을 발급하지 못했습니다." >&2; exit 1; }
  sed -i -E '/^ARGOCD_(BASE_URL|TOKEN)=/d' "$ENV_FILE"
  printf 'ARGOCD_BASE_URL=%s\nARGOCD_TOKEN=%s\n' "$ARGOCD_URL" "$TOKEN" >> "$ENV_FILE"
  echo "토큰을 발급해 .env에 넣었습니다."
fi

# Argo CD Notifications가 배포 플랫폼 웹훅(HOOK-04)에 담을 토큰(argocd-values.yaml의 $gscode-webhook-token).
# .env에 없으면 새로 만들어 넣고, 배포 백엔드는 같은 값(ARGOCD_WEBHOOK_TOKEN)으로 확인합니다.
log "Argo CD 반영 알림 웹훅 토큰"
if [ -z "$(env_value ARGOCD_WEBHOOK_TOKEN)" ]; then
  sed -i -E '/^ARGOCD_WEBHOOK_TOKEN=/d' "$ENV_FILE"
  printf 'ARGOCD_WEBHOOK_TOKEN=%s\n' "$(openssl rand -hex 32)" >> "$ENV_FILE"
  echo "토큰을 만들어 .env에 넣었습니다. 배포 백엔드가 떠 있었다면 다시 띄워야 새 값을 읽습니다."
fi
$K -n argocd create secret generic argocd-notifications-secret \
  --from-literal=gscode-webhook-token="$(env_value ARGOCD_WEBHOOK_TOKEN)" --dry-run=client -o yaml \
  | $K label --local -f - app.kubernetes.io/part-of=argocd -o yaml | $K apply -f - >/dev/null

# --- 앱 주소 HTTPS와 인증 서버 연결 ---------------------------------------------------
# 운영은 ALB가 TLS를 끝내지만 로컬은 Gateway의 HTTPS 443 리스너(kustomization.yaml)가 끝냅니다. 앱 접근 인증(ADR 0016)의
# __Host- 쿠키와 https 이동을 운영과 같게 쓰기 위해서입니다. 인증서는 각자 mkcert로 만들고 Git에 넣지 않습니다(local-e2e.md 3-1절).
# 외부 인증은 호스트의 인증 서버(https://localhost:8082, mkcert 인증서)로 가므로 mkcert 루트 CA로 인증서를 확인합니다.
log "앱 주소 HTTPS 인증서와 인증 서버 루트 CA"
$K create namespace gscode-gateway --dry-run=client -o yaml | $K apply -f - >/dev/null
APP_CERT="$ROOT/.local-certs/gscode-localhost.pem"
APP_KEY="$ROOT/.local-certs/gscode-localhost-key.pem"
if [ -f "$APP_CERT" ] && [ -f "$APP_KEY" ]; then
  $K -n gscode-gateway create secret tls gscode-local-tls --cert="$APP_CERT" --key="$APP_KEY" --dry-run=client -o yaml \
    | $K apply -f - >/dev/null
  echo "Secret gscode-local-tls를 넣었습니다."
else
  echo "(건너뜀) $APP_CERT 가 없어 https 앱 주소가 열리지 않습니다. local-e2e.md 3-1절의 mkcert 명령으로 만듭니다."
fi
if command -v mkcert >/dev/null 2>&1 && [ -f "$(mkcert -CAROOT)/rootCA.pem" ]; then
  $K -n gscode-gateway create configmap gscode-local-ca --from-file=ca.crt="$(mkcert -CAROOT)/rootCA.pem" --dry-run=client -o yaml \
    | $K apply -f - >/dev/null
  echo "ConfigMap gscode-local-ca(mkcert 루트 CA 공개 인증서)를 넣었습니다."
else
  echo "(건너뜀) mkcert 루트 CA가 없어 Envoy가 인증 서버에 연결하지 못합니다. mkcert -install을 먼저 실행합니다."
fi
APP_ACCESS_ENABLED=$(env_value AUTH_APP_ACCESS_ENABLED)
[ "$APP_ACCESS_ENABLED" = true ] || APP_ACCESS_ENABLED=false
# 앱 전용 DB(ADR 0035 9절): 앱 pod는 루트 compose의 PostgreSQL에 호스트 포트로 접속합니다.
POSTGRES_PORT=$(env_value POSTGRES_PORT); POSTGRES_PORT=${POSTGRES_PORT:-15432}

# --- 플랫폼 공용 리소스(Gateway, Nginx 정적 게이트웨이) ---------------------------------
# Argo CD가 플랫폼 저장소의 infra/k8s/local을 반영합니다(운영 EKS와 같은 방식). Argo CD는 원격 브랜치만 보므로,
# 아직 push하지 않은 매니페스트를 시험할 때는 kubectl apply --server-side -k infra/k8s/local로 먼저 확인합니다(Argo CD가 다음 동기화에서 원격 내용으로 되돌림).
# 404 안내 화면 ConfigMap이 클라이언트 적용의 어노테이션 한도(256KiB)보다 커서 서버 측 적용을 씁니다.
# 저장소 읽기는 전용 Deploy Token(PLATFORM_REPO_READ_*)이 있으면 그것을, 없으면 GITLAB_TOKEN을 씁니다.
PLATFORM_REPO_URL=$(env_value PLATFORM_REPO_URL); PLATFORM_REPO_URL=${PLATFORM_REPO_URL:-https://lab.ssafy.com/s15-final/S15P31A406.git}
PLATFORM_REPO_BRANCH=$(env_value PLATFORM_REPO_BRANCH); PLATFORM_REPO_BRANCH=${PLATFORM_REPO_BRANCH:-develop}
PLATFORM_REPO_READ_USERNAME=$(env_value PLATFORM_REPO_READ_USERNAME)
PLATFORM_REPO_READ_TOKEN=$(env_value PLATFORM_REPO_READ_TOKEN)
if [ -z "$PLATFORM_REPO_READ_TOKEN" ]; then
  PLATFORM_REPO_READ_USERNAME=oauth2
  PLATFORM_REPO_READ_TOKEN=$(env_value GITLAB_TOKEN)
fi
if [ -n "$PLATFORM_REPO_READ_TOKEN" ]; then
  log "Gateway와 정적 게이트웨이를 Argo CD로 반영 ($PLATFORM_REPO_BRANCH)"
  cat <<EOF | $K apply -f - >/dev/null
apiVersion: v1
kind: Secret
metadata:
  name: gscode-platform-repo
  namespace: argocd
  labels:
    argocd.argoproj.io/secret-type: repository
stringData:
  type: git
  url: $PLATFORM_REPO_URL
  username: $PLATFORM_REPO_READ_USERNAME
  password: $PLATFORM_REPO_READ_TOKEN
---
apiVersion: argoproj.io/v1alpha1
kind: Application
metadata:
  name: gscode-platform
  namespace: argocd
spec:
  project: default
  source:
    repoURL: $PLATFORM_REPO_URL
    targetRevision: $PLATFORM_REPO_BRANCH
    path: infra/k8s/local
  destination:
    server: https://kubernetes.default.svc
  syncPolicy:
    automated:
      prune: true
      selfHeal: true
EOF
  for _ in $(seq 1 60); do
    [ "$($K -n argocd get application gscode-platform -o jsonpath='{.status.sync.status}/{.status.health.status}' 2>/dev/null)" = Synced/Healthy ] && break
    sleep 3
  done
  echo "플랫폼 Application: $($K -n argocd get application gscode-platform -o jsonpath='{.status.sync.status}/{.status.health.status}')"
else
  # GitLab 토큰이 없으면 Argo CD가 저장소를 읽을 수 없으므로 직접 적용합니다.
  log "Gateway와 정적 게이트웨이 적용 (GitLab 토큰이 없어 직접 적용)"
  $K apply --server-side --force-conflicts -k "$DIR" >/dev/null
fi
$K -n gscode-gateway rollout status deploy/static-gateway --timeout=120s >/dev/null
$K -n gscode-gateway wait gateway/gscode --for=condition=Programmed --timeout=120s >/dev/null

# --- 배포 정의 저장소 연결 ---------------------------------------------------
# .env에 DEPLOY_REPO_*가 있으면 Argo CD에 저장소 인증 정보를 넣고, 내 브랜치(e2e/<사용자>)의 argocd/ 차트를 가리키는 루트 Application을 만듭니다.
# 환경별 값(도메인)은 여기서 넣으므로 저장소의 앱 정의는 운영과 같습니다.
DEPLOY_REPO_URL=$(env_value DEPLOY_REPO_URL)
DEPLOY_REPO_BRANCH=$(env_value DEPLOY_REPO_BRANCH)
DEPLOY_REPO_READ_USERNAME=$(env_value DEPLOY_REPO_READ_USERNAME)
DEPLOY_REPO_READ_TOKEN=$(env_value DEPLOY_REPO_READ_TOKEN)
if [ -n "$DEPLOY_REPO_URL" ] && [ -n "$DEPLOY_REPO_BRANCH" ] && [ -n "$DEPLOY_REPO_READ_TOKEN" ]; then
  log "배포 정의 저장소 연결 ($DEPLOY_REPO_BRANCH)"
  # 앱 Namespace 격리 NetworkPolicy의 DB 대역(S15P31A406-562). 정적 게이트웨이 pod에서 host.docker.internal을 찾습니다.
  # 찾지 못하면 비워 두고(DB 규칙 없음), 정책을 집행하는 클러스터에서는 앱 pod가 앱 DB에 연결하지 못합니다.
  APP_DB_IP=$($K -n gscode-gateway exec deploy/static-gateway -- getent hosts host.docker.internal 2>/dev/null | awk 'NR == 1 { print $1 }' || true)
  APP_DB_CIDRS=
  if [[ $APP_DB_IP =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    APP_DB_CIDRS="$APP_DB_IP/32"
  else
    echo "(경고) host.docker.internal 주소를 찾지 못해 앱 NetworkPolicy에 DB 대역을 넣지 않습니다." >&2
  fi
  cat <<EOF | $K apply -f - >/dev/null
apiVersion: v1
kind: Secret
metadata:
  name: gscode-deploy-manifests
  namespace: argocd
  labels:
    argocd.argoproj.io/secret-type: repository
stringData:
  type: git
  url: $DEPLOY_REPO_URL
  username: $DEPLOY_REPO_READ_USERNAME
  password: $DEPLOY_REPO_READ_TOKEN
---
apiVersion: argoproj.io/v1alpha1
kind: Application
metadata:
  name: gscode-bootstrap
  namespace: argocd
spec:
  project: default
  source:
    repoURL: $DEPLOY_REPO_URL
    targetRevision: $DEPLOY_REPO_BRANCH
    path: argocd
    helm:
      valuesObject:
        repoURL: $DEPLOY_REPO_URL
        revision: $DEPLOY_REPO_BRANCH
        # 새 앱·release 디렉터리를 30초 안에 찾습니다(기본 180초).
        requeueAfterSeconds: 30
        env:
          baseDomain: gscode.localhost
          platformOrigin: https://gscode.localhost:5173
          # 앱 접근 인증(ADR 0016). .env의 AUTH_APP_ACCESS_ENABLED=true일 때만 켭니다. 인증 서버도 같은 값으로 띄워야 합니다.
          auth:
            enabled: $APP_ACCESS_ENABLED
            backendRef:
              group: gateway.envoyproxy.io
              kind: Backend
              name: auth
              namespace: gscode-gateway
          # 앱 전용 DB(ADR 0035 9절). 로컬은 IAM이 없어 배포 플랫폼이 kubectl로 만든 Secret app-db-<env>의 비밀번호로 접속합니다.
          # 크기 확인 단계(sizeGuard)는 비워 Flyway만 돌립니다(local-e2e.md 「앱 전용 DB」).
          databaseServer:
            host: host.docker.internal
            port: $POSTGRES_PORT
            iam: false
            region: ""
          # 앱 Namespace 격리(S15P31A406-562). 앱 pod가 호스트의 PostgreSQL로 나가도록 클러스터 안에서 본 host.docker.internal 주소를 넣습니다.
          networkPolicy:
            databaseCidrs: [$APP_DB_CIDRS]
  destination:
    server: https://kubernetes.default.svc
    namespace: argocd
  syncPolicy:
    automated:
      prune: true
      selfHeal: true
EOF
  for _ in $(seq 1 60); do
    [ "$($K -n argocd get application gscode-bootstrap -o jsonpath='{.status.sync.status}/{.status.health.status}' 2>/dev/null)" = Synced/Healthy ] && break
    sleep 2
  done
  echo "루트 Application: $($K -n argocd get application gscode-bootstrap -o jsonpath='{.status.sync.status}/{.status.health.status}')"
else
  echo "(건너뜀) .env에 DEPLOY_REPO_URL, DEPLOY_REPO_BRANCH, DEPLOY_REPO_READ_USERNAME, DEPLOY_REPO_READ_TOKEN을 넣으면 배포 정의 저장소를 연결합니다."
fi

log "완료"
cat <<EOF
Harbor    $HARBOR_URL (admin / .env의 HARBOR_ADMIN_PASSWORD)
Argo CD   http://localhost:18085 (admin / kubectl -n argocd get secret argocd-initial-admin-secret)
앱 주소    https://<도메인>.gscode.localhost, https://<도메인>.dev.gscode.localhost (http도 열리지만 로그인은 https로 이동)
EOF
