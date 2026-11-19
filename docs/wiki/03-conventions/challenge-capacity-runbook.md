# 챌린지 5,000명 측정 구성 켜고 끄기

[스트레스 테스트 계획](../02-architecture/stress-test-plan.md) 7.7의 「챌린지 5,000」 구성을 **측정하는 시간에만 켜고, 끝나면 바로 되돌리는** 절차입니다(S15P31A406-603).
계속 켜 두면 하루 약 2.7 USD가 늘어 월 신청 금액을 넘습니다([8.7 예산](../02-architecture/stress-test-plan.md#87-예산)).

> 모든 단계는 공유 운영 인프라를 바꿉니다. 단계마다 팀에 알리고 사람의 승인을 받은 뒤 실행합니다. AI 에이전트는 이 명령을 실행하지 않습니다.

## 1. 무엇이 바뀌나

| 구성 요소 | 평상시 | 챌린지 | 바꾸는 곳 | 멈춤 |
| --- | --- | --- | --- | --- |
| platform 노드 그룹 최대 | 3 | 5 | Terraform `challenge_mode`(`variables.tf`, `eks.tf`) | 없음 |
| RDS | db.t4g.small | db.t4g.medium | Terraform `challenge_mode`(`variables.tf`, `rds.tf`) | **켤 때·끌 때 각각 몇 분** |
| Envoy 프록시 | pod 2 | pod 3 | Kustomize Component `infra/k8s/eks/challenge` | 없음 |
| 운영 관리 백엔드 | pod 1 | pod 2 | Helm `infra/helm/platform-apps/values-challenge.yaml` | 없음 |
| Redis | 저장 안 함, 메모리 한도 192Mi | AOF(1초마다 기록), 메모리 한도 384Mi | Helm `values-challenge.yaml` | **전원 로그아웃(켤 때·끌 때)** |
| 인증 서버 | pod 1 | pod 1 (바꾸지 않음) | — | — |

- **켜고 끄는 값은 두 개뿐입니다.**
  - Terraform: `challenge_mode`(기본 `false`). 켜면 platform 노드 max가 `challenge_platform_node_max`(5), RDS가 `challenge_db_instance_class`(db.t4g.medium)가 됩니다. 나머지(min, service 그룹, 저장공간)는 그대로입니다.
  - 클러스터: `bash infra/k8s/eks/challenge-mode.sh --context <컨텍스트> on|off|status [--yes]`. Argo CD Application 두 개에 values 파일 하나와 Component 하나를 더하거나 뺍니다.
- **인증 서버 pod 수와 HPA(계획의 3~6)는 넣지 않았습니다.**
  - 로그인 진행 정보가 pod 메모리(HttpSession)에 있어 pod를 늘리면 로그인 시작과 콜백이 다른 pod로 가서 실패합니다(계획 7.1). JWE 쿠키 전환(S15P31A406-599)이 먼저입니다.
  - HPA가 읽을 지표 API(metrics-server)가 클러스터에 없습니다(2026-11-19 `kubectl get apiservice v1beta1.metrics.k8s.io` → NotFound). HPA를 쓰려면 metrics-server 설치도 함께 정해야 합니다.
  - 두 가지가 갖춰지면 `values-challenge.yaml`에 인증 서버 값을 더합니다.
- 노드는 최대만 올립니다. 실제로 몇 대가 뜰지는 Cluster Autoscaler가 pod 요청량을 보고 정합니다. 운영 관리 백엔드(+640Mi)와 Envoy(+128Mi)가 늘어 platform 노드가 1대 더 뜰 수 있습니다.

### Redis AOF를 평상시에도 켜지 않는 이유

계획 7.7대로 측정 시간에만 켭니다.

- **효과가 좁습니다.** AOF는 pod의 `/data`(emptyDir)에 씁니다. 컨테이너만 다시 시작될 때(메모리 초과 종료 등)는 세션을 되살리지만, pod가 새로 만들어지면(릴리스, 노드 교체, 노드 축소) 파일도 함께 사라집니다. pod가 바뀌어도 남기려면 PVC가 필요한데, EBS CSI 애드온을 지웠으므로(S15P31A406-478) 다시 설치하는 결정부터 해야 합니다.
- **평상시에는 위험이 작습니다.** 평소 사용량은 128MB에 한참 못 미쳐 메모리 초과 종료가 일어날 일이 거의 없습니다. 측정 때처럼 세션이 몰릴 때만 의미가 있습니다.
- **비용**: AWS 요금은 없습니다(노드 디스크). 다만 AOF 다시 쓰기(fork)가 메모리를 최대 두 배까지 써서 메모리 한도를 384Mi로 늘려야 하고, 로그인 세션·권한 캐시가 노드 디스크(암호화된 EBS)에 남습니다. 평상시까지 켜려면 보안 점검(V4-EDGE-01) 관점의 검토가 먼저입니다.
- **켜고 끌 때마다 전원 로그아웃**: Redis 인자가 바뀌어 pod가 다시 뜹니다. 그래서 RDS 등급 변경으로 어차피 플랫폼이 멈추는 시간에 함께 바꿉니다.

## 2. 비용 (시간당, 추정)

단가는 `infra/terraform/check-aws.sh`의 us-east-2 온디맨드 단가와 [예산 문서](../04-team/budget.md)를 씁니다.

| 항목 | 계산 | 시간당 USD | 하루 USD |
| --- | --- | ---: | ---: |
| RDS db.t4g.small → medium | 0.065 − 0.032 | 0.033 | 0.79 |
| platform 노드 +1대(실제로 늘어날 때만) | t4g.medium 0.0336 + gp3 50GB 약 0.0055 | 0.039 | 0.94 |
| platform 노드 +2대(최대) | 0.039 × 2 | 0.078 | 1.88 |
| Envoy·운영 관리 pod, Redis AOF | 노드 안의 자원. 노드가 늘지 않으면 0 | 0 | 0 |
| **합계(최대)** | | **약 0.11** | **약 2.7** |

- 측정 6시간이면 약 0.7 USD입니다. 켜고 끄는 데 드는 앞뒤 시간(각 30분 안팎)을 더해도 1 USD 안팎입니다.
- RDS는 초 단위(최소 10분)로 매겨집니다. 등급을 바꾸는 동안의 몇 분도 과금됩니다.
- t4g는 크레딧형입니다. 측정 동안 CPU를 기준선보다 오래 많이 쓰면 크레딧 초과 요금이 더 붙을 수 있습니다(수십 센트 수준, 추정). 다음 날 Bills CSV로 확인합니다.

## 3. 공지

RDS 등급 변경은 단일 AZ라 **켤 때와 끌 때 각각 DB가 몇 분 멈춥니다**. 플랫폼(포털·로그인·운영 관리)과 앱 DB를 쓰는 사용자 앱이 함께 멈추고, Redis가 다시 떠서 로그인한 사람은 모두 다시 로그인합니다.

- 예상 멈춤: 한 번에 **5~10분**(추정, 단일 AZ 등급 변경). 공지는 여유를 두고 **앞뒤 각각 30분 창**으로 합니다. 첫 수행 때 실제 시간을 재서 이 문서와 계획 9절에 적습니다.
- 공지 예시: 「11월 ○일 ○○:00~○○:30, ○○:00~○○:30에 서버 증설·원복 작업으로 GSCode 포털·로그인·앱이 몇 분씩 멈추고, 작업 뒤 다시 로그인해야 합니다.」
- 상태 확인(liveness)이 DB를 보는 동안(S15P31A406-596 적용 전)에는 DB가 멈춘 사이 플랫폼 백엔드 pod가 다시 시작될 수 있습니다. 예상한 동작이며, 끝난 뒤 모두 Ready인지 봅니다.

## 4. 켜기 전 준비 (전날)

1. **코드가 master에 있는지**: Argo CD는 master를 읽습니다. `infra/helm/platform-apps/values-challenge.yaml`과 `infra/k8s/eks/challenge/`가 master 릴리스에 들어갔는지 봅니다. 없으면 켤 때 Argo CD 동기화가 실패합니다.

   ```sh
   git fetch origin && git ls-tree --name-only origin/master infra/helm/platform-apps/values-challenge.yaml infra/k8s/eks/challenge/kustomization.yaml
   ```

2. **기준 상태 기록**(무료):

   ```sh
   bash infra/terraform/check-aws.sh                      # 노드 수·RDS 등급·EC2
   bash infra/k8s/eks/challenge-mode.sh --context gscode-eks status
   ```

3. **RDS에 걸려 있는 변경이 없는지**: `apply_immediately`는 걸려 있던 변경까지 한꺼번에 적용합니다. `{}`여야 합니다.

   ```sh
   aws rds describe-db-instances --db-instance-identifier gscode --query 'DBInstances[0].PendingModifiedValues'
   ```

4. **Terraform plan(읽기만)**: 운영 state에는 노드 AMI 등 기존 드리프트가 있어 전체 apply를 하지 않습니다. RDS만 대상으로 바뀌는 것이 `instance_class`(와 `apply_immediately`)뿐인지 봅니다. `-lock=false`는 state 잠금 파일도 쓰지 않습니다.

   ```sh
   cd infra/terraform/platform
   terraform plan -lock=false -target=aws_db_instance.main -var challenge_mode=true -var db_apply_immediately=true
   # 기대: aws_db_instance.main  instance_class "db.t4g.small" -> "db.t4g.medium", apply_immediately false -> true
   #       Plan: 0 to add, 1 to change, 0 to destroy.
   ```

5. 공지를 올리고 측정 담당과 시간을 맞춥니다.

## 5. 켜기 (측정 시작 전)

1. **RDS 등급 올리기**(멈춤 시작). 시작·끝 시각을 적습니다.

   ```sh
   cd infra/terraform/platform
   date -u
   terraform apply -target=aws_db_instance.main -var challenge_mode=true -var db_apply_immediately=true
   aws rds wait db-instance-available --db-instance-identifier gscode && date -u
   ```

2. **platform 노드 최대 5**(멈춤 없음). 노드 그룹을 Terraform으로 대상 지정하면 AMI 드리프트(`release_version`)까지 끌고 와 노드가 차례로 교체되므로 AWS CLI로 바꿉니다. `desiredSize`는 넣지 않아 지금 노드 수를 그대로 둡니다.

   ```sh
   NG=$(aws eks list-nodegroups --cluster-name gscode --query 'nodegroups[?starts_with(@, `platform`)] | [0]' --output text)
   aws eks update-nodegroup-config --cluster-name gscode --nodegroup-name "$NG" --scaling-config minSize=1,maxSize=5
   ```

   `terraform plan -lock=false -target='module.eks.module.eks_managed_node_group["platform"]' -var challenge_mode=true`에서 `max_size` 말고 바뀌는 것이 없다면(드리프트가 정리된 뒤) Terraform apply로 해도 됩니다.

3. **클러스터 구성 켜기**(Redis가 다시 떠서 전원 로그아웃). 먼저 `--yes` 없이 바꿀 내용을 봅니다.

   ```sh
   bash infra/k8s/eks/challenge-mode.sh --context gscode-eks on
   bash infra/k8s/eks/challenge-mode.sh --context gscode-eks on --yes
   ```

## 6. 켠 뒤 점검

```sh
aws rds describe-db-instances --db-instance-identifier gscode --query 'DBInstances[0].[DBInstanceClass,DBInstanceStatus]'   # db.t4g.medium, available
aws eks describe-nodegroup --cluster-name gscode --nodegroup-name "$NG" --query 'nodegroup.scalingConfig'                   # maxSize 5
bash infra/k8s/eks/challenge-mode.sh --context gscode-eks status
#   valueFiles에 values-challenge.yaml, components ["challenge"], Argo CD Synced/Healthy
#   운영 관리 백엔드 pod 2, Envoy 프록시 pod 3, Redis 인자에 --appendonly yes
kubectl --context gscode-eks -n gscode get pods                 # 모두 Running/Ready
kubectl --context gscode-eks -n gscode exec deploy/redis -- redis-cli info persistence | grep -E 'aof_enabled|aof_last_write_status'   # 1, ok
```

- 포털 로그인, 앱 하나 열기, 운영 관리 화면을 직접 확인합니다.
- RDS 연결 수 상한은 메모리에 비례해 약 190에서 약 410으로 늘어납니다. 연결 수 경보(150 초과)는 그대로라 측정 중 경보가 올 수 있습니다.
- 측정 중 노드 수가 계획(platform 최대 5)을 넘거나 예상보다 오래 늘어나 있으면 계획 8.6 중단 조건을 따릅니다.
- `tools/load-test`의 감시(`watchdog.sh`)는 노드 수가 시작 때보다 늘면 k6를 멈춥니다. 챌린지 구성에서는 노드가 느는 것이 예상된 동작이므로, 켠 뒤 노드 수가 자리 잡은 다음 측정을 시작하고 측정 중 늘어날 때의 기준은 챌린지 측정(S15P31A406-606)에서 정합니다.

## 7. 되돌리기 (측정 직후)

**클러스터를 먼저, Terraform을 나중에** 되돌립니다. 노드가 아직 4~5대인데 최대를 3으로 줄이면 노드 그룹 변경이 거절됩니다.

1. **클러스터 구성 끄기**(Redis가 다시 떠서 전원 로그아웃).

   ```sh
   bash infra/k8s/eks/challenge-mode.sh --context gscode-eks off --yes
   bash infra/k8s/eks/challenge-mode.sh --context gscode-eks status   # valueFiles에서 빠짐, components 없음, pod 1·2
   ```

2. **노드가 3대 이하로 줄 때까지 기다리기**. Cluster Autoscaler는 10분 동안 필요 없는 노드를 지웁니다(`scale-down-unneeded-time=10m`). 보통 15~20분이 걸립니다.

   ```sh
   aws eks describe-nodegroup --cluster-name gscode --nodegroup-name "$NG" --query 'nodegroup.scalingConfig.desiredSize'   # 3 이하
   kubectl --context gscode-eks -n kube-system get cm cluster-autoscaler-status -o jsonpath='{.data.status}'
   ```

   30분이 지나도 줄지 않으면 상태의 `ScaleDown` 사유를 보고 팀과 정합니다. 노드를 손으로 지우지 않습니다.

3. **platform 노드 최대 3**.

   ```sh
   aws eks update-nodegroup-config --cluster-name gscode --nodegroup-name "$NG" --scaling-config minSize=1,maxSize=3
   ```

4. **RDS 등급 되돌리기**(멈춤). `challenge_mode`는 기본값(`false`)이라 넘기지 않습니다.

   ```sh
   cd infra/terraform/platform
   terraform plan -lock=false -target=aws_db_instance.main -var db_apply_immediately=true   # instance_class medium -> small
   date -u
   terraform apply -target=aws_db_instance.main -var db_apply_immediately=true
   aws rds wait db-instance-available --db-instance-identifier gscode && date -u
   ```

   state에는 `apply_immediately = true`가 남습니다. 다음에 이 값 없이 plan하면 `true -> false`로 보이는데, AWS에는 아무것도 바꾸지 않는 차이입니다.

## 8. 되돌린 뒤 점검

```sh
bash infra/terraform/check-aws.sh                         # 노드 수·RDS 등급이 4번 2단계의 기준 상태와 같은지
terraform output capacity_profile                         # apply 뒤 state 기준: challenge_mode false, platform_node_max 3, db.t4g.small
bash infra/k8s/eks/challenge-mode.sh --context gscode-eks status
kubectl --context gscode-eks -n gscode get pods
```

- 포털 로그인과 앱 하나를 다시 확인하고, 작업 종료를 공지합니다.
- 다음 날 관리 계정 Bills CSV로 실제 요금을 보고 [예산 문서](../04-team/budget.md)와 계획 9절에 적습니다. Cost Explorer API는 쓰지 않습니다.
- 실제 멈춤 시간(1·4단계의 `date -u` 차이)을 이 문서 3절과 계획 9절에 적습니다.

## 9. 문제가 생기면

| 증상 | 확인 | 조치 |
| --- | --- | --- |
| Argo CD `gscode-platform-apps`가 `values-challenge.yaml`을 못 찾음 | Application 상태 메시지 | master에 아직 없음. `off --yes`로 되돌리고 릴리스 뒤 다시 |
| `gscode-platform` 동기화 실패(component 없음) | 같음 | 같음 |
| Redis pod가 `OOMKilled` | `kubectl -n gscode describe pod -l app.kubernetes.io/name=redis` | AOF 다시 쓰기 메모리. 컨테이너만 다시 시작되면 AOF로 세션이 돌아옵니다. 반복되면 측정을 멈추고 기록 |
| RDS가 `modifying`에서 오래 머묾 | `aws rds describe-events --source-identifier gscode --source-type db-instance --duration 60` | 기다립니다. 같은 인스턴스에 다른 변경을 겹쳐 걸지 않습니다 |
| `update-nodegroup-config`가 최대 3을 거절 | `desiredSize` | 7번 2단계로 돌아가 노드가 줄기를 기다립니다 |
| 측정 중 bootstrap.sh를 다시 돌림 | `status` | 두 Application이 평상시 값으로 돌아갑니다. 필요하면 `on --yes`로 다시 켭니다 |

## 10. 수행 기록

| 날짜 | 담당 | 켬 멈춤(RDS) | 끔 멈춤(RDS) | 최대 노드 수 | 비고 |
| --- | --- | --- | --- | --- | --- |
| (아직 없음) | | | | | 챌린지 측정(S15P31A406-606) 때 처음 수행 |
