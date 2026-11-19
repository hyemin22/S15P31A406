#!/usr/bin/env bash
# 챌린지 5,000명 측정 구성(S15P31A406-603)의 클러스터 쪽을 켜고 끕니다. 공유 인프라를 바꾸므로 사람이 확인한 뒤 실행합니다.
# - 플랫폼 앱(Argo CD Application gscode-platform-apps): Helm valueFiles 끝에 values-challenge.yaml을 더하거나 뺍니다.
#   운영 관리 백엔드 pod 2, Redis AOF와 메모리 한도 384Mi(infra/helm/platform-apps/values-challenge.yaml).
# - 플랫폼 공용(Argo CD Application gscode-platform): Kustomize Component challenge를 더하거나 뺍니다. Envoy 프록시 pod 3
#   (infra/k8s/eks/challenge).
# Terraform 쪽(platform 노드 max 5, RDS db.t4g.medium)은 challenge_mode 변수로 따로 바꿉니다. 순서·공지·점검은
# docs/wiki/03-conventions/challenge-capacity-runbook.md에 있습니다. 두 파일은 Argo CD가 읽는 master에 있어야 합니다.
#
# Redis 설정이 바뀌므로 on·off 모두 Redis pod가 다시 떠서 로그인 세션이 모두 사라집니다(전체 재로그인).
# bootstrap.sh를 다시 실행하면 두 Application이 평상시 값으로 돌아갑니다.
#
# 사용법: bash infra/k8s/eks/challenge-mode.sh --context <kubeconfig 컨텍스트> <on|off|status> [--yes]
#   --yes가 없으면 바꿀 내용만 보여 주고 끝납니다. status는 바꾸지 않고 지금 값을 읽습니다.
# 환경 변수: KUBECTL(기본 kubectl, 테스트에서 바꿈)
set -euo pipefail

CONTEXT=
ACTION=
APPLY=false
while [ $# -gt 0 ]; do
  case "$1" in
    --context) CONTEXT=${2:-}; shift 2 ;;
    --yes) APPLY=true; shift ;;
    on | off | status) ACTION=$1; shift ;;
    *) echo "알 수 없는 옵션: $1" >&2; exit 2 ;;
  esac
done
[ -n "$CONTEXT" ] || { echo "--context <운영 EKS 컨텍스트>가 필요합니다." >&2; exit 2; }
[ "$CONTEXT" != docker-desktop ] || { echo "로컬 클러스터에는 챌린지 구성이 없습니다." >&2; exit 2; }
[ -n "$ACTION" ] || { echo "on, off, status 중 하나가 필요합니다." >&2; exit 2; }

K="${KUBECTL:-kubectl} --context $CONTEXT"
APPS_APP=gscode-platform-apps
PLATFORM_APP=gscode-platform
APPS_CHART_PATH=infra/helm/platform-apps
# bootstrap.sh의 gscode-platform-apps valueFiles와 같아야 합니다(tests/challenge-mode.test.mjs가 확인).
BASE_VALUE_FILE='$values/platform/values.yaml'
CHALLENGE_VALUE_FILE=values-challenge.yaml
CHALLENGE_COMPONENT=challenge

status() {
  echo "플랫폼 앱 valueFiles   $($K -n argocd get application "$APPS_APP" -o jsonpath='{.spec.sources[0].helm.valueFiles}')"
  echo "플랫폼 공용 components $($K -n argocd get application "$PLATFORM_APP" -o jsonpath='{.spec.source.kustomize.components}')"
  echo "Argo CD 상태           $APPS_APP $($K -n argocd get application "$APPS_APP" -o jsonpath='{.status.sync.status}/{.status.health.status}'), $PLATFORM_APP $($K -n argocd get application "$PLATFORM_APP" -o jsonpath='{.status.sync.status}/{.status.health.status}')"
  echo "운영 관리 백엔드 pod   $($K -n gscode get deploy ops-backend -o jsonpath='{.spec.replicas}')"
  echo "Envoy 프록시 pod       $($K -n envoy-gateway-system get deploy -l gateway.envoyproxy.io/owning-gateway-name=gscode -o jsonpath='{.items[*].spec.replicas}')"
  echo "Redis 인자             $($K -n gscode get deploy redis -o jsonpath='{.spec.template.spec.containers[0].args}' | sed 's/"--requirepass","[^"]*",//')"
  echo "platform 노드          $($K get nodes -l gscode.kr/zone=platform --no-headers 2>/dev/null | wc -l | tr -d ' ')대"
}

if [ "$ACTION" = status ]; then
  status
  exit 0
fi

if [ "$ACTION" = on ]; then
  VALUE_FILES="[\"$BASE_VALUE_FILE\",\"$CHALLENGE_VALUE_FILE\"]"
  COMPONENTS="[\"$CHALLENGE_COMPONENT\"]"
else
  VALUE_FILES="[\"$BASE_VALUE_FILE\"]"
  # JSON merge patch에서 null은 키를 지웁니다.
  COMPONENTS=null
fi
# test 연산으로 첫 번째 source가 플랫폼 앱 차트이고 첫 valueFile이 배포 정의 저장소 값인지 확인한 뒤에만 바꿉니다.
APPS_PATCH="[{\"op\":\"test\",\"path\":\"/spec/sources/0/path\",\"value\":\"$APPS_CHART_PATH\"},{\"op\":\"test\",\"path\":\"/spec/sources/0/helm/valueFiles/0\",\"value\":\"$BASE_VALUE_FILE\"},{\"op\":\"replace\",\"path\":\"/spec/sources/0/helm/valueFiles\",\"value\":$VALUE_FILES}]"
PLATFORM_PATCH="{\"spec\":{\"source\":{\"kustomize\":{\"components\":$COMPONENTS}}}}"

cat <<EOF
챌린지 측정 구성 $ACTION (컨텍스트 $CONTEXT)
  $APPS_APP     valueFiles → $VALUE_FILES
  $PLATFORM_APP components → $COMPONENTS
  Redis pod가 다시 떠서 로그인 세션이 모두 사라집니다.
EOF

if [ "$APPLY" != true ]; then
  echo "바꾸지 않았습니다. 확인했으면 --yes를 붙여 다시 실행합니다."
  exit 0
fi

$K -n argocd patch application "$APPS_APP" --type json -p "$APPS_PATCH" >/dev/null
$K -n argocd patch application "$PLATFORM_APP" --type merge -p "$PLATFORM_PATCH" >/dev/null
# 저장소를 다시 읽게 해 3분 주기를 기다리지 않습니다.
$K -n argocd annotate application "$APPS_APP" "$PLATFORM_APP" argocd.argoproj.io/refresh=normal --overwrite >/dev/null
echo "바꿨습니다. 몇 분 뒤 status로 pod 수와 Argo CD 상태(Synced/Healthy)를 확인합니다."
