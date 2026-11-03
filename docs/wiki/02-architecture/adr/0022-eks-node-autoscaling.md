# 0022. EKS 노드를 Cluster Autoscaler로 늘리고 줄이며, VPC CNI prefix delegation으로 노드당 pod 수를 늘린다

- 상태: 제안
- 날짜: 2026-10-22
- 결정자: 정예준
- 관련: 운영 인프라 구성, S15P31A406-193, [AWS 인프라 첫 설치 트러블슈팅 6·7번](../../03-conventions/aws-infra-troubleshooting.md#6-platform-노드-pod-17개-한도)

## 배경

운영 EKS는 `t4g.medium` 관리형 노드 그룹 두 개(platform, service)를 씁니다. 첫 설치에서 다음 두 가지가 드러났습니다.

- **pod 수 한도가 먼저 찹니다.** VPC CNI는 노드 ENI마다 IP를 하나씩 붙여 pod에 줍니다. `t4g.medium`은 이 방식으로 pod 17개까지만 받습니다. platform 노드는 Load Balancer Controller, Envoy, Argo CD, 정적 게이트웨이만으로 17/17이 됐고, CPU와 메모리는 남았습니다.
- **노드 수를 사람이 바꿔야 합니다.** 자동 확장이 없어서 노드 그룹의 `desired`를 사람이 바꿨습니다. EKS Terraform 모듈은 노드 그룹을 만든 뒤 `desired_size`를 무시하므로, 이 값은 Terraform이 아니라 CLI나 콘솔로 바꿔야 합니다.

플랫폼 앱(인증, 배포, 운영)이 platform 노드에, 승인된 사용자 앱이 service 노드에 계속 늘어납니다. 그래서 평소에는 노드 1대로 비용을 줄이고, 자리가 모자랄 때만 늘려야 합니다.

## 검토한 선택지

1. **Cluster Autoscaler + prefix delegation**
   - 장점: 지금 구조(관리형 노드 그룹 두 개와 `nodeSelector`)를 그대로 둡니다. Helm 차트 하나와 IAM 역할 하나만 더하면 되고, 노드 그룹마다 `min`·`max`로 비용 상한이 정해집니다.
   - 단점: 노드 그룹 안의 인스턴스 타입은 고정입니다. 늘어나는 데 몇 분 걸립니다.
2. **Karpenter**
   - 장점: pod에 맞는 인스턴스를 골라 빠르게 띄우고, 빈 노드를 합칩니다.
   - 단점: NodePool·EC2NodeClass, 노드 IAM, 인터럽션 큐(SQS·EventBridge)를 새로 운영해야 합니다. 관리형 노드 그룹과 역할이 겹치고, 노드 두 그룹 규모에는 과합니다.
3. **EKS Auto Mode**
   - 장점: 노드, 애드온, 확장을 AWS가 맡습니다.
   - 단점: 기존 클러스터와 Terraform 구성(노드 그룹, 애드온, Load Balancer Controller)을 바꿔야 하고, 노드 비용에 관리 요금이 붙습니다.
4. **수동으로 유지**
   - 장점: 구성 요소가 늘지 않습니다.
   - 단점: 앱이 늘 때마다 사람이 노드 수를 챙겨야 하고, 그전까지는 pod가 `Pending`이 됩니다.

## 결정

1번을 고릅니다.

- **VPC CNI prefix delegation**
  - vpc-cni 애드온에 `ENABLE_PREFIX_DELEGATION=true`, `WARM_PREFIX_TARGET=1`을 넣습니다.
  - 노드 ENI에 IP 하나 대신 `/28` 묶음을 붙여, `t4g.medium` 한 대가 받는 pod를 110개(관리형 노드 그룹 상한)까지 늘립니다.
  - 노드 그룹 시작 템플릿의 nodeadm `NodeConfig`에 `kubelet.config.maxPods: 110`을 넣습니다. 관리형 노드 그룹은 노드 그룹을 만들거나 시작 템플릿이 바뀔 때만 max pods를 정해 user data에 넣습니다. 그래서 애드온 설정만 바꾸면 그 뒤에 새로 뜬 노드도 17개였습니다(2026-10-22 확인).
  - private 서브넷이 `/20`이라 `/28` 묶음이 충분합니다.
- **Cluster Autoscaler**
  - `bootstrap.sh`가 platform 노드에 Helm으로 설치합니다. 이미지는 Kubernetes 마이너 버전에 맞춥니다(1.36 → v1.36.x).
  - 권한은 Terraform이 만든 Pod Identity 역할로 받습니다. 이 클러스터 태그가 붙은 Auto Scaling 그룹만 바꿀 수 있습니다.
  - 관리형 노드 그룹의 자동 탐지 태그로 두 노드 그룹을 찾습니다.
  - `expander=least-waste`를 씁니다. pod는 `nodeSelector`로 이미 그룹이 정해져 있어 그룹 사이에서 고를 일은 거의 없습니다.
  - `skip-nodes-with-local-storage=false`로 둡니다. Argo CD처럼 emptyDir을 쓰는 pod가 있어도 노드를 줄이기 위해서입니다.
  - `scale-down-unneeded-time=10m`으로 둡니다.
- **노드 그룹 범위**
  - platform `1~3`, service `1~3`이고 처음 만들 때 `desired`는 1입니다. 2026-11-03 플랫폼 pod 메모리 요청을 실사용에 맞춰 평소 platform 2대 안에 들게 했습니다(S15P31A406-478). platform 최대를 2로 줄였다가, 자원이 모자라 플랫폼이 멈추지 않도록 같은 날 3으로 되돌렸습니다(S15P31A406-480). 2대로 안정적으로 유지되는지 관찰합니다.
  - 노드 수는 Cluster Autoscaler가 정하고, Terraform은 `min`·`max`만 관리합니다.

## 영향

- max pods는 **시작 템플릿 새 버전으로 뜬 노드부터** 적용됩니다. 처음 적용할 때 노드 그룹이 시작 템플릿 새 버전으로 노드를 차례로 교체했습니다. 교체하는 동안에는 노드 수를 두고 엇갈리지 않도록 Cluster Autoscaler를 0개로 줄여 둡니다.
- Cluster Autoscaler는 pod의 `resources.requests`로 자리를 판단합니다. 플랫폼 앱과 사용자 앱 차트에 requests가 없으면 CPU나 메모리 부족으로는 늘지 않고, pod 수 한도에 닿을 때만 늡니다. 플랫폼 앱 배포(S15P31A406-26)에서 requests를 정합니다.
- 노드를 줄일 때 pod가 다른 노드로 옮겨지며 잠깐 재시작됩니다. 끊기면 안 되는 pod는 PodDisruptionBudget으로 막습니다.
- Cluster Autoscaler는 PDB가 없는 `kube-system` pod가 있는 노드를 줄이지 않습니다. 그래서 Load Balancer Controller에도 PDB(`maxUnavailable: 1`)를 둡니다. `kube-system`에 컨트롤러를 더하면 PDB도 함께 둡니다.
- 비용은 노드 그룹별 `max`(각 3대)를 넘지 않습니다. 평소에는 각 1대라 지금(platform 2, service 2)보다 줄어듭니다.
- 노드가 1대일 때는 그 노드가 내려가면 그 그룹의 pod가 모두 잠깐 멈춥니다. 가용성이 더 필요해지면 `min`을 2로 올립니다.
