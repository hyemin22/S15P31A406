#!/usr/bin/env bash
# 운영 EKS에 사용자 앱 배포 경로를 설치합니다(ADR 0014, 0015). 공유 인프라를 바꾸므로 사람이 확인한 뒤 실행합니다.
# - AWS Load Balancer Controller, Cluster Autoscaler, External Secrets, Envoy Gateway, Argo CD를 Helm으로 설치합니다.
# - 로그 수집기(Fluent Bit)는 Argo CD가 공식 차트와 플랫폼 저장소의 infra/k8s/eks/log-collector로 반영하게 합니다(ADR 0030).
# - 지표 수집기(Prometheus Agent, kube-state-metrics)는 Argo CD가 공식 차트와 infra/k8s/eks/metrics-collector로 반영하게 합니다(ADR 0032).
# - 플랫폼 공용 리소스(Gateway, Nginx 정적 게이트웨이, ALB Ingress)는 Argo CD가 플랫폼 저장소의 master에서 반영하게 합니다.
# - Argo CD가 배포 정의 저장소의 master 브랜치를 보게 하는 루트 Application을 만듭니다.
# 여러 번 실행해도 결과가 같습니다. 순서와 앞뒤 작업(Terraform, DNS)은 infra/k8s/README.md에 있습니다.
#
# 사용법: bash infra/k8s/eks/bootstrap.sh --context <kubeconfig 컨텍스트> [--yes]
#   --yes가 없으면 바꿀 내용을 보여 주고 끝납니다.
# 필요한 것: kubectl, helm, terraform(infra/terraform/platform의 state를 읽을 수 있는 AWS 자격 증명), aws CLI(같은 자격 증명)
# 환경 변수: DEPLOY_REPO_URL(기본 gscode-deploy-manifests), DEPLOY_REPO_READ_USERNAME, DEPLOY_REPO_READ_TOKEN(운영용 Deploy Token, read_repository)
#           PLATFORM_REPO_READ_USERNAME, PLATFORM_REPO_READ_TOKEN(플랫폼 저장소의 운영용 Deploy Token, read_repository)
set -euo pipefail

CONTEXT=
APPLY=false
while [ $# -gt 0 ]; do
  case "$1" in
    --context) CONTEXT=$2; shift 2 ;;
    --yes) APPLY=true; shift ;;
    *) echo "알 수 없는 옵션: $1" >&2; exit 2 ;;
  esac
done
[ -n "$CONTEXT" ] || { echo "--context <운영 EKS 컨텍스트>가 필요합니다." >&2; exit 2; }
[ "$CONTEXT" != docker-desktop ] || { echo "로컬은 infra/k8s/local/bootstrap.sh를 씁니다." >&2; exit 2; }

LBC_CHART_VERSION=3.6.0
# Cluster Autoscaler는 Kubernetes 마이너 버전과 같은 이미지를 씁니다(EKS 1.36 → v1.36.x).
CA_CHART_VERSION=9.59.0
CA_IMAGE_TAG=v1.36.1
ESO_CHART_VERSION=2.13.0
ENVOY_GATEWAY_CHART_VERSION=1.9.2
ARGOCD_CHART_VERSION=10.10.5
# 로그 수집기(Fluent Bit 5.1.3). 차트 값의 image.tag와 log-collector/tests의 버전도 함께 바꿉니다.
FLUENT_BIT_CHART_VERSION=0.58.3
# 지표 수집기(prometheus 차트: Prometheus v3.15.1 Agent 모드, kube-state-metrics 8.7.1). metrics-collector/tests의 버전도 함께 바꿉니다.
METRICS_CHART_VERSION=29.39.0
DEPLOY_REPO_URL=${DEPLOY_REPO_URL:-https://lab.ssafy.com/gscode/gscode-deploy-manifests.git}
DEPLOY_REPO_BRANCH=master
PLATFORM_REPO_URL=${PLATFORM_REPO_URL:-https://lab.ssafy.com/s15-final/S15P31A406.git}
PLATFORM_REPO_BRANCH=master
# 플랫폼 앱 차트(infra/helm/platform-apps)를 읽을 브랜치. 차트를 병합하기 전에 기능 브랜치로 먼저 확인할 때만 바꿉니다.
PLATFORM_APPS_REVISION=${PLATFORM_APPS_REVISION:-$PLATFORM_REPO_BRANCH}
BASE_DOMAIN=gscode.co.kr

ROOT=$(git rev-parse --show-toplevel)
DIR="$ROOT/infra/k8s/eks"
TF="terraform -chdir=$ROOT/infra/terraform/platform"
K="kubectl --context $CONTEXT"
H="helm --kube-context $CONTEXT"
log() { printf '\n==> %s\n' "$*"; }

log "Terraform 출력 읽기"
CLUSTER_NAME=$($TF output -raw cluster_name)
VPC_ID=$($TF output -raw vpc_id)
# 레지스트리 주소(<계정>.dkr.ecr.<리전>.amazonaws.com)에서 리전을 읽습니다.
REGION=$($TF output -raw ecr_registry)
REGION=${REGION#*.dkr.ecr.}
REGION=${REGION%%.*}
ACM_CERTIFICATE_ARN=$($TF output -raw acm_certificate_arn)
STATIC_BUCKET_DOMAIN=$($TF output -raw static_bucket_domain)
ECR_REGISTRY=$($TF output -raw ecr_registry)
RDS_HOST=$($TF output -raw rds_endpoint)
STATIC_BUCKET=$($TF output -raw static_bucket)
GUIDES_BUCKET=$($TF output -json s3_buckets | sed -nE 's/.*"guides" *: *"([^"]+)".*/\1/p')
OPS_BUCKET=$($TF output -json s3_buckets | sed -nE 's/.*"ops" *: *"([^"]+)".*/\1/p')
SSM_PREFIX=$($TF output -raw ssm_prefix)
APP_ENV_PREFIX=$($TF output -raw app_env_prefix)
APP_ENV_READER_ROLE_ARN=$($TF output -raw app_env_reader_role_arn)
# 앱 pod가 앱 DB에 IAM 인증으로 접속할 공용 역할(app-db.tf). 배포 플랫폼이 Pod Identity 연결을 만들 때 넘깁니다(ADR 0035).
APP_DB_CONNECT_ROLE_ARN=$($TF output -raw app_db_connect_role_arn)
# Athena·오브젝트 스토리지(app-data.tf, ADR 0043). 아직 적용하지 않았으면 비워 두고, 차트는 기능을 끈 채로 그립니다.
DATA_LAKE_ROLE_ARN=$($TF output -raw data_lake_app_role_arn 2>/dev/null || true)
DATA_LAKE_BUCKET=$($TF output -raw data_lake_bucket 2>/dev/null || true)
DATA_LAKE_RESULTS_BUCKET=$($TF output -raw data_lake_results_bucket 2>/dev/null || true)
DATA_LAKE_UPLOAD_BLOCK_POLICY_ARN=$($TF output -raw data_lake_upload_block_policy_arn 2>/dev/null || true)
case "$DATA_LAKE_ROLE_ARN" in arn:aws:iam::*) ;; *) DATA_LAKE_ROLE_ARN= DATA_LAKE_BUCKET= DATA_LAKE_RESULTS_BUCKET= ;; esac
case "$DATA_LAKE_UPLOAD_BLOCK_POLICY_ARN" in arn:aws:iam::*) ;; *) DATA_LAKE_UPLOAD_BLOCK_POLICY_ARN= ;; esac
# 개발용 샘플 데이터셋(sample-data.tf, ADR 0056). 아직 적용하지 않았으면 비워 두고, 샘플 DB 이름은 values.yaml sampleData.database로 켭니다.
SAMPLE_DATA_ROLE_ARN=$($TF output -raw sample_data_app_role_arn 2>/dev/null || true)
SAMPLE_DATA_BUCKET=$($TF output -raw sample_data_bucket 2>/dev/null || true)
SAMPLE_DATA_UPLOAD_BLOCK_POLICY_ARN=$($TF output -raw sample_data_upload_block_policy_arn 2>/dev/null || true)
case "$SAMPLE_DATA_ROLE_ARN" in arn:aws:iam::*) ;; *) SAMPLE_DATA_ROLE_ARN= SAMPLE_DATA_BUCKET= ;; esac
case "$SAMPLE_DATA_UPLOAD_BLOCK_POLICY_ARN" in arn:aws:iam::*) ;; *) SAMPLE_DATA_UPLOAD_BLOCK_POLICY_ARN= ;; esac
CURRENT_CLUSTER=$($K config view --minify -o jsonpath='{.clusters[0].cluster.server}')

# 정적 게이트웨이(Nginx)가 버킷을 읽을 주소(ADR 0054). 지금 Deployment에 서명 사이드카가 없으면(master 반영 전) 예전처럼 버킷을 직접 읽게 둡니다.
# 사이드카가 반영된 뒤 다시 실행하면 사이드카 주소로 바뀝니다. 조회가 NotFound 말고 다른 이유로 실패하면 바꾸지 않고 멈춥니다.
# shellcheck source=static-gateway-origin.sh
. "$DIR/static-gateway-origin.sh"
STATIC_GATEWAY_ERR=$(mktemp)
if ! STATIC_GATEWAY_CONTAINERS=$($K -n gscode-gateway get deployment static-gateway \
  -o jsonpath='{.spec.template.spec.containers[*].name}' 2>"$STATIC_GATEWAY_ERR"); then
  if grep -q NotFound "$STATIC_GATEWAY_ERR"; then
    STATIC_GATEWAY_CONTAINERS=
  else
    echo "정적 게이트웨이 Deployment를 읽지 못했습니다: $(cat "$STATIC_GATEWAY_ERR")" >&2
    rm -f "$STATIC_GATEWAY_ERR"
    exit 1
  fi
fi
rm -f "$STATIC_GATEWAY_ERR"
STATIC_S3_ORIGIN=$(static_gateway_s3_origin "$STATIC_GATEWAY_CONTAINERS" "$STATIC_BUCKET_DOMAIN")

# 앱 Namespace 격리(S15P31A406-562): 앱 pod가 앱 DB로만 나가도록 RDS가 있는 DB 서브넷 대역을 NetworkPolicy에 넣습니다.
# 대역은 Git에 적지 않고 RDS 인스턴스(주소의 첫 부분이 식별자)의 DB 서브넷 그룹에서 읽습니다. 읽지 못하면 앱 DB 연결이 막히므로 멈춥니다.
APP_DB_SUBNETS=$(aws rds describe-db-instances --region "$REGION" --db-instance-identifier "${RDS_HOST%%.*}" \
  --query 'DBInstances[0].DBSubnetGroup.Subnets[].SubnetIdentifier' --output text)
[ -n "$APP_DB_SUBNETS" ] && [ "$APP_DB_SUBNETS" != None ] || { echo "RDS ${RDS_HOST%%.*}의 DB 서브넷 그룹을 읽지 못했습니다." >&2; exit 1; }
# shellcheck source=app-db-cidrs.sh
. "$DIR/app-db-cidrs.sh"
# shellcheck disable=SC2086 # 서브넷 ID 여러 개를 인자로 나눠 넘깁니다.
APP_DB_CIDRS=$(app_db_cidrs "$(aws ec2 describe-subnets --region "$REGION" --subnet-ids $APP_DB_SUBNETS \
  --query 'Subnets[].CidrBlock' --output text)") || exit 1

# ALB 접속 허용 대역(S15P31A406-389). 사내 IP 대역은 Git에 두지 않고 Parameter Store에서 읽어 Ingress의 inbound-cidrs로 넣습니다.
# 파라미터가 없거나 비어 있으면 지금처럼 전체 공개(0.0.0.0/0)입니다. 읽기 권한 오류 같은 다른 실패는 ALB를 바꾸지 않고 멈춥니다.
# Load Balancer Controller는 대역마다 리스너 포트(ingress.yaml listen-ports: 80, 443) 수만큼 ALB 보안 그룹 규칙을 만듭니다.
ALB_ALLOWED_CIDRS_PARAM="$SSM_PREFIX/network/allowed-cidrs"
ALB_LISTEN_PORT_COUNT=2
# shellcheck source=inbound-cidrs.sh
. "$DIR/inbound-cidrs.sh"
SSM_ERR=$(mktemp)
if ! ALB_ALLOWED_CIDRS_RAW=$(aws ssm get-parameter --region "$REGION" --name "$ALB_ALLOWED_CIDRS_PARAM"   --query Parameter.Value --output text 2>"$SSM_ERR"); then
  if grep -q ParameterNotFound "$SSM_ERR"; then
    ALB_ALLOWED_CIDRS_RAW=
  else
    echo "Parameter Store $ALB_ALLOWED_CIDRS_PARAM을 읽지 못했습니다: $(cat "$SSM_ERR")" >&2
    rm -f "$SSM_ERR"
    exit 1
  fi
fi
rm -f "$SSM_ERR"
# 보안 그룹당 인바운드 규칙 한도(Service Quotas vpc L-0EA8095F, 기본 60). 읽지 못하면 기본값으로 봅니다.
SG_RULE_LIMIT=$(aws service-quotas get-service-quota --region "$REGION" --service-code vpc --quota-code L-0EA8095F   --query Quota.Value --output text 2>/dev/null || true)
SG_RULE_LIMIT=${SG_RULE_LIMIT%%.*}
[[ $SG_RULE_LIMIT =~ ^[0-9]+$ ]] || SG_RULE_LIMIT=60
ALB_INBOUND_CIDRS=$(alb_inbound_cidrs "$ALB_ALLOWED_CIDRS_RAW" "$SG_RULE_LIMIT" "$ALB_LISTEN_PORT_COUNT") || exit 1
# 허용 목록을 켜면 클러스터 NAT 공인 IP를 늘 더합니다(S15P31A406-391). 운영 관리 헬스체크가 앱 공개 주소를
# 클러스터 안에서 NAT를 거쳐 ALB로 부르므로, 빠지면 모든 앱이 장애로 판정됩니다. 전체 공개일 때는 더하지 않습니다.
ALB_NAT_CIDRS=
if [ "$ALB_INBOUND_CIDRS" != "$ALB_OPEN_CIDR" ]; then
  ALB_NAT_CIDRS=$($TF output -json nat_public_ips | tr -d '[]" \r\n' | sed -E 's#([^,]+)#\1/32#g')
  [ -n "$ALB_NAT_CIDRS" ] || { echo "Terraform 출력 nat_public_ips가 비어 있어 허용 목록에 클러스터 NAT를 더하지 못했습니다." >&2; exit 1; }
  ALB_INBOUND_CIDRS=$(alb_inbound_cidrs "$ALB_ALLOWED_CIDRS_RAW,$ALB_NAT_CIDRS" "$SG_RULE_LIMIT" "$ALB_LISTEN_PORT_COUNT") || exit 1
fi
if [ "$ALB_INBOUND_CIDRS" = "$ALB_OPEN_CIDR" ]; then
  ALB_ACCESS="전체 공개($ALB_OPEN_CIDR, Parameter Store $ALB_ALLOWED_CIDRS_PARAM 없음·비어 있음·0.0.0.0/0)"
else
  ALB_CIDR_COUNT=$(($(printf '%s' "$ALB_INBOUND_CIDRS" | tr -cd , | wc -c) + 1))
  ALB_ACCESS="허용 대역 ${ALB_CIDR_COUNT}개만(Parameter Store $ALB_ALLOWED_CIDRS_PARAM + 클러스터 NAT, 보안 그룹 규칙 $((ALB_CIDR_COUNT * ALB_LISTEN_PORT_COUNT))/$SG_RULE_LIMIT)"
fi

cat <<EOF
컨텍스트          $CONTEXT ($CURRENT_CLUSTER)
클러스터          $CLUSTER_NAME ($REGION, $VPC_ID)
설치              aws-load-balancer-controller $LBC_CHART_VERSION, cluster-autoscaler $CA_CHART_VERSION($CA_IMAGE_TAG), Envoy Gateway $ENVOY_GATEWAY_CHART_VERSION, Argo CD $ARGOCD_CHART_VERSION
플랫폼 리소스      Argo CD가 $PLATFORM_REPO_URL ($PLATFORM_REPO_BRANCH)의 infra/k8s/eks를 반영
                  (정적 게이트웨이 → $STATIC_S3_ORIGIN → $STATIC_BUCKET_DOMAIN, ALB 인증서 $ACM_CERTIFICATE_ARN)
                  (ALB 접속: $ALB_ACCESS)
사용자 앱          Argo CD가 $DEPLOY_REPO_URL ($DEPLOY_REPO_BRANCH)를 반영, 주소 *.$BASE_DOMAIN
                  (앱 전용 DB는 $RDS_HOST:5432에 RDS IAM 인증, 리전 $REGION. env.databaseServer)
                  (앱 Namespace 격리 NetworkPolicy app-isolation: DB 대역 $APP_DB_CIDRS. VPC CNI 네트워크 정책 기능이 켜져 있어야 집행)
                  (크기 확인 이미지는 배포 정의 저장소 platform/size-guard.yaml, 배포 플랫폼과 같은 태그)
플랫폼 앱          Argo CD가 $PLATFORM_REPO_URL ($PLATFORM_APPS_REVISION)의 infra/helm/platform-apps를 반영
                  (이미지 $ECR_REGISTRY, 태그는 배포 정의 저장소 platform/values.yaml, 비밀값 Parameter Store $SSM_PREFIX)
                  (사용자 앱 환경 변수는 Parameter Store $APP_ENV_PREFIX, ClusterSecretStore gscode-app-parameter-store)
                  (앱 전용 DB: 클러스터 $CLUSTER_NAME, 공용 역할 $APP_DB_CONNECT_ROLE_ARN, 백업 버킷 $OPS_BUCKET)
로그 수집기        Argo CD가 Fluent Bit 차트 $FLUENT_BIT_CHART_VERSION과 $PLATFORM_REPO_URL ($PLATFORM_REPO_BRANCH)의 infra/k8s/eks/log-collector를 반영
                  (Loki 주소·전송 비밀번호는 Parameter Store $SSM_PREFIX/ops/loki-url, $SSM_PREFIX/monitoring/loki-push-password)
지표 수집기        Argo CD가 prometheus 차트 $METRICS_CHART_VERSION(Agent 모드)과 $PLATFORM_REPO_URL ($PLATFORM_REPO_BRANCH)의 infra/k8s/eks/metrics-collector를 반영
                  (Prometheus 주소·전송 비밀번호는 Parameter Store $SSM_PREFIX/ops/prometheus-url, $SSM_PREFIX/monitoring/metrics-push-password)
EOF
if [ "$APPLY" != true ]; then
  echo
  echo "위 내용을 확인했으면 --yes를 붙여 다시 실행합니다."
  exit 0
fi
[ -n "${DEPLOY_REPO_READ_TOKEN:-}" ] || { echo "DEPLOY_REPO_READ_USERNAME, DEPLOY_REPO_READ_TOKEN(운영용 Deploy Token)이 필요합니다." >&2; exit 1; }
[ -n "${PLATFORM_REPO_READ_TOKEN:-}" ] || { echo "PLATFORM_REPO_READ_USERNAME, PLATFORM_REPO_READ_TOKEN(플랫폼 저장소의 운영용 Deploy Token)이 필요합니다." >&2; exit 1; }

# --- AWS Load Balancer Controller --------------------------------------------
# IAM 역할과 서비스 계정 연결(Pod Identity)은 Terraform(eks.tf)이 만들었습니다. 서비스 계정 이름이 같아야 합니다.
# keepTLSSecret: 차트 기본값(false)은 업그레이드마다 웹훅 인증서를 새로 만들지만 컨트롤러 pod는 다시 뜨지 않아,
# 다시 실행하면 웹훅 CA와 pod가 쓰는 인증서가 어긋나 Service·Ingress 생성이 x509 오류로 막힙니다. 기존 인증서를 그대로 씁니다.
# PodDisruptionBudget: Cluster Autoscaler는 PDB 없는 kube-system pod가 있는 노드를 줄이지 않으므로(skip-nodes-with-system-pods) 하나씩 옮기게 둡니다.
log "AWS Load Balancer Controller 설치"
$H repo add eks https://aws.github.io/eks-charts --force-update >/dev/null
$H upgrade --install aws-load-balancer-controller eks/aws-load-balancer-controller --version "$LBC_CHART_VERSION" -n kube-system \
  --set clusterName="$CLUSTER_NAME" --set region="$REGION" --set vpcId="$VPC_ID" \
  --set serviceAccount.create=true --set serviceAccount.name=aws-load-balancer-controller \
  --set keepTLSSecret=true --set podDisruptionBudget.maxUnavailable=1 \
  --set-string 'nodeSelector.gscode\.kr/zone=platform' --wait --timeout 5m >/dev/null

# --- Cluster Autoscaler ---------------------------------------------------------
# 노드 그룹(Auto Scaling 그룹)을 min~max 안에서 늘리고 줄입니다(ADR 0022). IAM 역할과 서비스 계정 연결은 Terraform(eks.tf)이 만들었습니다.
# 관리형 노드 그룹의 Auto Scaling 그룹에는 자동 탐지 태그(k8s.io/cluster-autoscaler/<클러스터>)가 붙어 있습니다.
# emptyDir을 쓰는 pod(Argo CD 등)가 있어도 노드를 줄일 수 있게 skip-nodes-with-local-storage=false로 둡니다.
log "Cluster Autoscaler 설치"
$H repo add autoscaler https://kubernetes.github.io/autoscaler --force-update >/dev/null
$H upgrade --install cluster-autoscaler autoscaler/cluster-autoscaler --version "$CA_CHART_VERSION" -n kube-system \
  --set cloudProvider=aws --set awsRegion="$REGION" --set autoDiscovery.clusterName="$CLUSTER_NAME" \
  --set image.tag="$CA_IMAGE_TAG" \
  --set rbac.serviceAccount.create=true --set rbac.serviceAccount.name=cluster-autoscaler \
  --set extraArgs.expander=least-waste --set extraArgs.balance-similar-node-groups=false \
  --set extraArgs.skip-nodes-with-local-storage=false --set extraArgs.scale-down-unneeded-time=10m \
  --set-string 'nodeSelector.gscode\.kr/zone=platform' --wait --timeout 5m >/dev/null

# --- External Secrets -------------------------------------------------------------
# 플랫폼 앱 비밀값을 Parameter Store에서 읽어 Secret으로 만듭니다(ADR 0023). IAM 역할과 서비스 계정 연결은 Terraform(secrets.tf)이 만들었습니다.
log "External Secrets 설치"
$H repo add external-secrets https://charts.external-secrets.io --force-update >/dev/null
$H upgrade --install external-secrets external-secrets/external-secrets --version "$ESO_CHART_VERSION" \
  -n external-secrets --create-namespace --set installCRDs=true \
  --set serviceAccount.name=external-secrets \
  --set-string 'nodeSelector.gscode\.kr/zone=platform' \
  --set-string 'webhook.nodeSelector.gscode\.kr/zone=platform' \
  --set-string 'certController.nodeSelector.gscode\.kr/zone=platform' \
  --set podDisruptionBudget.enabled=true --set webhook.podDisruptionBudget.enabled=true \
  --set certController.podDisruptionBudget.enabled=true --wait --timeout 5m >/dev/null
# 인증 정보를 적지 않으면 컨트롤러의 AWS 자격 증명(Pod Identity)을 씁니다.
# - gscode-parameter-store: 플랫폼 비밀값. 플랫폼 Namespace의 ExternalSecret만 씁니다(사용자 앱 Namespace는 못 씀).
# - gscode-app-parameter-store: 사용자 앱 환경 변수(ADR 0034). 앱 Namespace(app-<프로젝트 ID>)만 쓰고,
#   컨트롤러가 앱 환경 변수 경로(Terraform app_env_prefix)만 읽는 역할(app_env_reader)을 맡아 읽습니다.
cat <<EOF | $K apply -f - >/dev/null
apiVersion: external-secrets.io/v1
kind: ClusterSecretStore
metadata:
  name: gscode-parameter-store
spec:
  conditions:
    - namespaces: [gscode, argocd, logging, monitoring]
  provider:
    aws:
      service: ParameterStore
      region: $REGION
---
apiVersion: external-secrets.io/v1
kind: ClusterSecretStore
metadata:
  name: gscode-app-parameter-store
spec:
  conditions:
    - namespaceRegexes: ['^app-[1-9][0-9]*$']
  provider:
    aws:
      service: ParameterStore
      region: $REGION
      role: $APP_ENV_READER_ROLE_ARN
EOF

# --- Envoy Gateway, Argo CD ----------------------------------------------------
log "Envoy Gateway 설치"
$H upgrade --install eg oci://docker.io/envoyproxy/gateway-helm --version "$ENVOY_GATEWAY_CHART_VERSION" \
  -n envoy-gateway-system --create-namespace -f "$DIR/envoy-gateway-values.yaml" --wait --timeout 5m >/dev/null

log "Argo CD 설치"
$H repo add argo https://argoproj.github.io/argo-helm --force-update >/dev/null
$H upgrade --install argocd argo/argo-cd --version "$ARGOCD_CHART_VERSION" -n argocd --create-namespace \
  -f "$DIR/argocd-values.yaml" --wait --timeout 8m >/dev/null

# --- 플랫폼 리소스(Gateway, 정적 게이트웨이, ALB Ingress) --------------------------------
# Argo CD가 플랫폼 저장소의 infra/k8s/eks를 반영합니다. 매니페스트를 고치면 MR이 master에 병합될 때 반영됩니다.
# 환경 값(S3 주소, ACM 인증서, ALB 접속 허용 대역)은 Git에 두지 않고 이 Application의 kustomize 패치로 넣습니다.
# Argo CD selfHeal은 이 패치를 적용한 결과로 맞추므로, 허용 대역은 kubectl로 직접 고치지 않고 Parameter Store를 고친 뒤 이 스크립트를 다시 실행합니다.
log "플랫폼 리소스를 Argo CD로 반영 ($PLATFORM_REPO_BRANCH)"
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
    path: infra/k8s/eks
    kustomize:
      patches:
        - target:
            kind: ConfigMap
            name: static-gateway-env
          # Nginx는 같은 pod의 서명 프록시 사이드카(S3_ORIGIN)를 부르고, 사이드카가 S3_HOST로 S3_REGION 서명해 보냅니다(ADR 0054).
          # 사이드카가 아직 없으면 S3_ORIGIN은 예전처럼 버킷 주소입니다(static-gateway-origin.sh). S3_REGION은 키가 없는 master에서도 깨지지 않게 add입니다.
          patch: |-
            - op: replace
              path: /data/S3_ORIGIN
              value: $STATIC_S3_ORIGIN
            - op: replace
              path: /data/S3_HOST
              value: $STATIC_BUCKET_DOMAIN
            - op: add
              path: /data/S3_REGION
              value: $REGION
        - target:
            kind: Ingress
            name: gscode-gateway
          patch: |-
            - op: replace
              path: /metadata/annotations/alb.ingress.kubernetes.io~1certificate-arn
              value: $ACM_CERTIFICATE_ARN
            # add는 주석이 있으면 바꾸고 없으면 만듭니다. master의 ingress.yaml보다 이 스크립트가 먼저 바뀌어도 동기화가 깨지지 않습니다.
            - op: add
              path: /metadata/annotations/alb.ingress.kubernetes.io~1inbound-cidrs
              value: $ALB_INBOUND_CIDRS
  destination:
    server: https://kubernetes.default.svc
  syncPolicy:
    automated:
      prune: true
      selfHeal: true
EOF
for _ in $(seq 1 60); do
  [ "$($K -n argocd get application gscode-platform -o jsonpath='{.status.sync.status}/{.status.health.status}' 2>/dev/null)" = Synced/Healthy ] && break
  sleep 5
done
echo "플랫폼 Application: $($K -n argocd get application gscode-platform -o jsonpath='{.status.sync.status}/{.status.health.status}')"

ALB=
for _ in $(seq 1 60); do
  ALB=$($K -n envoy-gateway-system get ingress gscode-gateway -o jsonpath='{.status.loadBalancer.ingress[0].hostname}' 2>/dev/null || true)
  [ -n "$ALB" ] && break
  sleep 5
done

# --- 플랫폼 앱(인증·배포·운영) ---------------------------------------------------
# 차트는 플랫폼 저장소(infra/helm/platform-apps), 이미지 태그는 배포 정의 저장소(platform/values.yaml)에서 읽습니다.
# master 파이프라인이 태그를 배포 정의 저장소에 커밋하면 Argo CD가 반영합니다(ADR 0023). 환경 값은 Terraform 출력으로 넣습니다.
# 배포 정의 저장소 연결(아래 Secret)이 있어야 값을 읽으므로, 처음 실행에서는 그 연결이 생긴 뒤 동기화됩니다.
log "플랫폼 앱 반영 ($PLATFORM_APPS_REVISION)"
cat <<EOF | $K apply -f - >/dev/null
apiVersion: argoproj.io/v1alpha1
kind: Application
metadata:
  name: gscode-platform-apps
  namespace: argocd
spec:
  project: default
  sources:
    - repoURL: $PLATFORM_REPO_URL
      targetRevision: $PLATFORM_APPS_REVISION
      path: infra/helm/platform-apps
      helm:
        valueFiles:
          - \$values/platform/values.yaml
        parameters:
          - {name: global.imageRegistry, value: "$ECR_REGISTRY"}
          - {name: global.db.host, value: "$RDS_HOST"}
          - {name: global.aws.region, value: "$REGION"}
          - {name: global.aws.staticBucket, value: "$STATIC_BUCKET"}
          - {name: global.aws.guidesBucket, value: "$GUIDES_BUCKET"}
          - {name: global.aws.opsBucket, value: "$OPS_BUCKET"}
          - {name: global.ssmPrefix, value: "$SSM_PREFIX"}
          - {name: global.appEnvSsmPrefix, value: "$APP_ENV_PREFIX"}
          # 배포 플랫폼의 앱 전용 DB(ADR 0035 15절). 주소·리전·백업 버킷은 위 global 값을 씁니다.
          - {name: appDb.eksCluster, value: "$CLUSTER_NAME"}
          - {name: appDb.connectRoleArn, value: "$APP_DB_CONNECT_ROLE_ARN"}
          # Athena·오브젝트 스토리지(ADR 0043). 비어 있으면 기능이 꺼집니다.
          - {name: dataLake.roleArn, value: "$DATA_LAKE_ROLE_ARN"}
          - {name: dataLake.bucket, value: "$DATA_LAKE_BUCKET"}
          - {name: dataLake.resultsBucket, value: "$DATA_LAKE_RESULTS_BUCKET"}
          - {name: dataLake.uploadBlockPolicyArn, value: "$DATA_LAKE_UPLOAD_BLOCK_POLICY_ARN"}
          # 개발용 샘플 데이터셋(ADR 0056). 비어 있으면 Athena·오브젝트 스토리지 샘플과 내려받기 주소가 꺼집니다.
          - {name: sampleData.roleArn, value: "$SAMPLE_DATA_ROLE_ARN"}
          - {name: sampleData.bucket, value: "$SAMPLE_DATA_BUCKET"}
          - {name: sampleData.uploadBlockPolicyArn, value: "$SAMPLE_DATA_UPLOAD_BLOCK_POLICY_ARN"}
    - repoURL: $DEPLOY_REPO_URL
      targetRevision: $DEPLOY_REPO_BRANCH
      ref: values
  destination:
    server: https://kubernetes.default.svc
    namespace: gscode
  syncPolicy:
    automated:
      prune: true
      selfHeal: true
    syncOptions:
      - CreateNamespace=true
    # Gateway는 이 라벨이 있는 Namespace의 HTTPRoute만 받습니다(infra/k8s/platform/gateway.yaml).
    managedNamespaceMetadata:
      labels:
        gscode.co.kr/managed: "true"
EOF

# --- 로그 수집기(Fluent Bit) ------------------------------------------------------
# 노드마다 Fluent Bit가 컨테이너 로그를 읽어 SSAFY EC2의 Loki로 보냅니다(ADR 0030). 차트는 Fluent Bit 공식 Helm 저장소에서 버전을 고정해 받고,
# 차트 값(values.yaml)과 Namespace·ExternalSecret(kustomize)은 플랫폼 저장소의 infra/k8s/eks/log-collector에서 읽습니다.
# 전송 값은 Parameter Store의 ops/loki-url(주소)과 monitoring/loki-push-password(전송 계정 비밀번호)입니다.
log "로그 수집기 반영 (Fluent Bit 차트 $FLUENT_BIT_CHART_VERSION)"
cat <<EOF | $K apply -f - >/dev/null
apiVersion: argoproj.io/v1alpha1
kind: Application
metadata:
  name: gscode-log-collector
  namespace: argocd
spec:
  project: default
  sources:
    - repoURL: https://fluent.github.io/helm-charts
      chart: fluent-bit
      targetRevision: $FLUENT_BIT_CHART_VERSION
      helm:
        releaseName: fluent-bit
        valueFiles:
          - \$values/infra/k8s/eks/log-collector/values.yaml
    - repoURL: $PLATFORM_REPO_URL
      targetRevision: $PLATFORM_REPO_BRANCH
      path: infra/k8s/eks/log-collector
      ref: values
      kustomize:
        patches:
          - target:
              kind: ExternalSecret
              name: loki-push
            patch: |-
              - op: replace
                path: /spec/data/0/remoteRef/key
                value: $SSM_PREFIX/ops/loki-url
              - op: replace
                path: /spec/data/1/remoteRef/key
                value: $SSM_PREFIX/monitoring/loki-push-password
  destination:
    server: https://kubernetes.default.svc
    namespace: logging
  syncPolicy:
    automated:
      prune: true
      selfHeal: true
    syncOptions:
      - CreateNamespace=true
EOF

# --- 지표 수집기(Prometheus Agent, kube-state-metrics) ---------------------------------
# Prometheus를 Agent 모드로 pod 하나 띄워 kubelet(cAdvisor)과 kube-state-metrics를 수집하고 SSAFY EC2의 Prometheus로 remote_write합니다(ADR 0032).
# 차트는 prometheus-community 공식 Helm 저장소에서 버전을 고정해 받고, 차트 값(values.yaml)과 Namespace·RBAC·ExternalSecret(kustomize)은
# 플랫폼 저장소의 infra/k8s/eks/metrics-collector에서 읽습니다. Prometheus 설정 파일은 ExternalSecret이 Parameter Store의
# ops/prometheus-url(주소)과 monitoring/metrics-push-password(전송 계정 비밀번호)로 채워 Secret으로 만듭니다.
log "지표 수집기 반영 (prometheus 차트 $METRICS_CHART_VERSION)"
cat <<EOF | $K apply -f - >/dev/null
apiVersion: argoproj.io/v1alpha1
kind: Application
metadata:
  name: gscode-metrics-collector
  namespace: argocd
spec:
  project: default
  sources:
    - repoURL: https://prometheus-community.github.io/helm-charts
      chart: prometheus
      targetRevision: $METRICS_CHART_VERSION
      helm:
        releaseName: metrics-collector
        valueFiles:
          - \$values/infra/k8s/eks/metrics-collector/values.yaml
    - repoURL: $PLATFORM_REPO_URL
      targetRevision: $PLATFORM_REPO_BRANCH
      path: infra/k8s/eks/metrics-collector
      ref: values
      kustomize:
        patches:
          - target:
              kind: ExternalSecret
              name: metrics-agent-config
            patch: |-
              - op: replace
                path: /spec/data/0/remoteRef/key
                value: $SSM_PREFIX/ops/prometheus-url
              - op: replace
                path: /spec/data/1/remoteRef/key
                value: $SSM_PREFIX/monitoring/metrics-push-password
  destination:
    server: https://kubernetes.default.svc
    namespace: monitoring
  syncPolicy:
    automated:
      prune: true
      selfHeal: true
    syncOptions:
      - CreateNamespace=true
EOF

# --- 배포 정의 저장소 ----------------------------------------------------------
log "배포 정의 저장소 연결 ($DEPLOY_REPO_BRANCH)"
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
      # 크기 확인 이미지(env.databaseServer.sizeGuard.image)는 배포 플랫폼 이미지와 태그가 같아야 해서 이 파일에 두지 않습니다.
      # 플랫폼 저장소 master 파이프라인(deploy-platform-tags.sh)이 platform/values.yaml의 deploymentBackend 태그를 바꿀 때
      # 같은 커밋에서 platform/size-guard.yaml을 씁니다. 파일이 아직 없으면 크기 확인 단계 없이 Flyway만 돕니다.
      valueFiles:
        - ../platform/size-guard.yaml
      ignoreMissingValueFiles: true
      valuesObject:
        repoURL: $DEPLOY_REPO_URL
        revision: $DEPLOY_REPO_BRANCH
        requeueAfterSeconds: 60
        env:
          baseDomain: $BASE_DOMAIN
          nodeSelector:
            gscode.kr/zone: service
          # 앱 접근 인증(ADR 0016): 앱 요청마다 플랫폼 앱 Namespace(gscode)의 인증 서버에 묻습니다.
          # 인증 서버는 platform-apps 차트에서 AUTH_APP_ACCESS_ENABLED=true로 뜹니다(S15P31A406-253).
          auth:
            enabled: true
            backendRef:
              name: auth
              namespace: gscode
              port: 8082
          # 앱 환경 변수(ADR 0034): 앱 차트가 이 저장소와 경로로 ExternalSecret을 만듭니다. 배포 플랫폼의 APP_ENV_SSM_PREFIX와 같습니다.
          appEnv:
            secretStore: gscode-app-parameter-store
            keyPrefix: $APP_ENV_PREFIX
          # 앱 전용 DB(ADR 0035 3절): 앱 pod는 공용 RDS에 RDS IAM 인증(EKS Pod Identity)으로 접속합니다. 비밀번호가 없습니다.
          # 크기 확인 단계(ADR 0035 4·13절): Flyway 뒤에 배포 플랫폼 이미지의 SizeGuardMainKt가 모든 테이블에 크기 확인 트리거를 다시 붙입니다.
          # 이미지는 위 valueFiles(platform/size-guard.yaml)에서 받고, 명령만 여기 둡니다. 서비스 노드 역할이 ECR을 읽을 수 있습니다.
          databaseServer:
            host: $RDS_HOST
            port: 5432
            iam: true
            region: $REGION
            sizeGuard:
              command: ["java", "-cp", "/app/app.jar", "-Dloader.main=kr.co.gscode.deployment.appdb.guard.SizeGuardMainKt", "org.springframework.boot.loader.launch.PropertiesLauncher"]
              args: []
          # 앱 Namespace 격리(S15P31A406-562): 라우팅 차트가 앱 Namespace마다 NetworkPolicy app-isolation을 만듭니다.
          # 앱 pod는 같은 Namespace·Envoy 프록시에서만 받고, DNS·같은 Namespace·앱 DB(아래 대역의 databaseServer.port)·
          # Pod Identity 에이전트·인터넷 HTTPS로만 보냅니다. 나머지 기본값은 배포 정의 저장소 argocd/values.yaml에 있습니다.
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

log "완료"
cat <<EOF
ALB         ${ALB:-(아직 만들어지는 중. kubectl -n envoy-gateway-system get ingress gscode-gateway로 확인)}
다음 할 일
  1. Terraform에 gateway_alb_dns_name = "${ALB:-<ALB DNS 이름>}"을 넣고 apply해 *.$BASE_DOMAIN 레코드를 만듭니다.
  2. 배포 플랫폼이 쓸 Argo CD 토큰을 발급해 플랫폼 Secret(ARGOCD_TOKEN)에 넣습니다(infra/k8s/README.md).
EOF
