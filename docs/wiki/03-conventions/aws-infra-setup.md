# AWS 인프라 구축 매뉴얼

> **운영 종료(2026-11-20)**: 이 매뉴얼로 만든 운영 AWS 자원은 모두 삭제했습니다. 지운 순서와 남은 것은 [운영 AWS 종료 기록](aws-teardown-2026-11.md)에, 데이터 백업은 [`backups/aws-final-20261120/`](../../../backups/aws-final-20261120/README.md)에 있습니다. 다시 올릴 때는 이 매뉴얼을 처음부터 따릅니다.

프로젝트 AWS 계정에 GSCode 운영 인프라를 처음부터 올리는 순서입니다. Terraform으로 계정 자원(VPC, EKS, RDS, ECR, S3, Route 53, ACM)을 만들고, EKS에 사용자 앱 배포 경로(Load Balancer Controller, Envoy Gateway, Argo CD)를 설치한 뒤, Jenkins와 배포 플랫폼을 연결하기까지를 다룹니다.

각 단계의 세부 설명은 원본 문서에 있습니다. 이 문서는 그 문서들을 실행 순서대로 엮고, 단계마다 필요한 키·값과 확인 방법을 붙였습니다.

| 원본 | 다루는 것 |
| --- | --- |
| [infra/terraform](../../../infra/terraform/README.md) | AWS 계정 자원, 출력값, RDS 접속, 비용 |
| [infra/k8s](../../../infra/k8s/README.md) | EKS 배포 경로 설치, 확인 |
| [infra/ansible](../../../infra/ansible/README.md), [infra/jenkins](../../../infra/jenkins/README.md) | SSAFY EC2의 Jenkins, Prometheus·Loki |
| [ADR 0003](../02-architecture/adr/0003-terraform-iac.md), [0014](../02-architecture/adr/0014-gitops-deploy-repo-argocd.md), [0015](../02-architecture/adr/0015-envoy-gateway-nginx-static-gateway.md), [0016](../02-architecture/adr/0016-app-host-authentication-envoy.md) | Terraform, GitOps 배포, Gateway, 앱 주소 결정 |

> **공유 인프라를 바꾸는 명령(`terraform apply`, `bootstrap.sh --yes`, `ansible-playbook`)은 팀원 확인을 받은 뒤 실행합니다**(AGENTS.md 보안 규칙). 이 매뉴얼의 단계마다 먼저 바뀔 내용을 보는 명령(`plan`, `--check`, `--yes` 없는 실행)이 있습니다.

## 범위

| 포함 | 포함하지 않음 |
| --- | --- |
| 프로젝트 AWS 계정(us-east-2): VPC, EKS, RDS, ECR, S3, Route 53, ACM, IAM | 플랫폼 앱(인증·배포·운영) 자체의 운영 배포. 별도 작업입니다 |
| EKS: Load Balancer Controller, Envoy Gateway, Argo CD, Gateway·정적 게이트웨이·ALB Ingress | GS칼텍스 계정(비즈니스 데이터 S3, Athena) |
| SSAFY EC2의 Jenkins(이미지·정적 파일 Push) | SSAFY EC2의 ClickHouse·Prometheus·Loki |

## 0. 전체 흐름

| 단계 | 하는 일 | 바꾸는 곳 | 필요한 키·값 |
| --- | --- | --- | --- |
| [1](#1-준비) | 도구 설치, 계정·권한 확인 | 내 PC | |
| [2](#2-aws-자격-증명) | AWS 자격 증명 프로필 | 내 PC | **AWS 액세스 키** |
| [3](#3-terraform-state-버킷-bootstrap) | Terraform state 버킷 | AWS | |
| [4](#4-플랫폼-인프라-platform) | VPC·EKS·RDS·ECR·S3·Route 53·ACM | AWS | 관리자 IAM ARN, 팀 출구 IP |
| [5](#5-도메인-위임과-인증서-검증) | 가비아 네임서버 위임, 인증서 검증 | 가비아, AWS | **가비아 계정** |
| [6](#6-kubeconfig) | 클러스터 접속 | 내 PC | |
| [7](#7-eks-배포-경로-설치) | Load Balancer Controller·Cluster Autoscaler·Envoy Gateway·Argo CD | EKS | **Deploy Token 2개** |
| [8](#8-앱-주소-dns) | `*.gscode.co.kr`, `*.dev.gscode.co.kr` → ALB | AWS | ALB 주소 |
| [9](#9-jenkins-ssafy-ec2) | Jenkins 구성, ECR Push 키 | SSAFY EC2 | **Jenkins IAM 액세스 키**, Jenkins 비밀값 |
| [10](#10-플랫폼-앱-운영-배포) | 인증·배포·운영 앱, 비밀값(Parameter Store), DB 준비, 개발 규칙 업로드, 앱 전용 DB 인프라(10-10, RDS 재부팅) | AWS, EKS, RDS, S3 | **GitLab 그룹 토큰**, Jenkins 토큰, SAML 값, Argo CD 토큰 |
| [11](#11-확인) | 전체 확인 | | |
| [14](#14-ip-접근-제한) | 팀원 IP 더하기(EKS API, Jenkins) | AWS, SSAFY EC2 | 팀원 공인 IP |

## 1. 준비

### 도구

| 도구 | 버전 | 쓰는 단계 |
| --- | --- | --- |
| Terraform | 1.10 이상 (`required_version >= 1.10`) | 3, 4, 5, 7, 8 |
| AWS CLI | v2 | 2, 6, 9 |
| kubectl | EKS 버전(기본 1.36)과 ±1 | 6, 7, 11 |
| Helm | 3.x 이상(4.x에서도 동작) | 7 |
| Git, Bash | Windows는 Git Bash | 7(`bootstrap.sh`) |
| ansible-core | 2.17 이상, 컬렉션 `community.docker` 4.x. Windows는 WSL | 9 |

Windows는 PowerShell에서 winget으로 설치합니다(ID는 대소문자를 구분합니다). 설치 직후 열려 있던 Git Bash에는 PATH가 반영되지 않으므로 새로 열거나 아래처럼 더합니다.

```powershell
winget install --id Hashicorp.Terraform -e
winget install --id Amazon.AWSCLI -e
```

```sh
export PATH="$PATH:$(cygpath "$LOCALAPPDATA")/Microsoft/WinGet/Links:/c/Program Files/Amazon/AWSCLIV2"
```

로컬에 Terraform이 없으면 공식 이미지로도 실행할 수 있습니다. 문법 확인만 할 때는 아래처럼 state에 접근하지 않고 돌립니다.

```sh
cd infra/terraform/platform
MSYS_NO_PATHCONV=1 docker run --rm -v "$(pwd -W):/work" -w /work -e TF_DATA_DIR=/tmp/tfdata --entrypoint sh \
  hashicorp/terraform:1.10 -c "terraform init -backend=false -input=false >/dev/null && terraform validate"
```

### 계정과 권한

| 무엇 | 필요한 권한 | 누가 |
| --- | --- | --- |
| 프로젝트 AWS 계정 | 아래 자원을 만들고 지울 수 있는 권한. IAM 역할·사용자를 만들므로 PowerUser로는 부족하고 사실상 관리자 권한이 필요합니다 | 인프라 담당 |
| 가비아 | `gscode.co.kr` 네임서버 변경 | 도메인 소유자 |
| GitLab | 배포 정의 저장소(`gscode-deploy-manifests`)와 플랫폼 저장소(`S15P31A406`)에 Deploy Token을 만들 수 있는 권한(Maintainer) | 저장소 관리자 |
| SSAFY EC2 | SSH 키, 보안 그룹 변경 | 인프라 담당 |

Terraform이 만드는 AWS 서비스: VPC(서브넷, NAT Gateway, S3 Gateway Endpoint), EKS(노드 그룹, 애드온, Pod Identity), IAM, RDS, SSM Parameter Store(운영 비밀값), ECR, S3, Route 53, ACM. EKS의 Kubernetes API 데이터 암호화는 EKS 기본값(AWS 소유 키)을 쓰고, 제어 평면 로그는 끕니다(비용, [트러블슈팅 16·17번](aws-infra-troubleshooting.md#16-eks-제어-평면-로그-요금)).

### 키와 값 한눈에 보기

| 이름 | 비밀 | 언제 생기나 | 보관하는 곳 |
| --- | --- | --- | --- |
| AWS 액세스 키(프로젝트 계정) | ✔ | 시작 전에 받음 | 내 PC의 AWS CLI 프로필 |
| `owner`, 관리자 IAM ARN, 팀 출구 IP | | 시작 전에 정함 | `terraform.tfvars`(커밋 금지) |
| state 버킷 이름 | | 3단계 출력 | `backend.hcl`(커밋 금지) |
| RDS 마스터 비밀번호, `gscode_app` 비밀번호, JWT 키 | ✔ | Terraform이 만듦(state에 남지 않음) | Parameter Store `/gscode/prod/...` |
| 배포 정의 저장소 운영용 Deploy Token | ✔ | 7단계 전에 만듦 | 7단계 실행할 때 환경 변수로만 |
| 플랫폼 저장소 운영용 Deploy Token | ✔ | 7단계 전에 만듦 | 7단계 실행할 때 환경 변수로만 |
| ALB 주소 | | 7단계 출력 | `terraform.tfvars` |
| Jenkins IAM 사용자 액세스 키 | ✔ | 9단계에 발급 | Ansible vault(암호화) |
| Jenkins admin·플랫폼 계정 비밀번호, 웹훅 토큰, Clone용 GitLab 토큰 | ✔ | 9단계 전에 정함 | Ansible vault(암호화) |
| Jenkins API 토큰, 웹훅 토큰, GitLab 그룹 토큰, SAML 값 | ✔ | 10단계 전에 발급 | Parameter Store `/gscode/prod/...`(10-1) |
| Argo CD `gscode-platform` 토큰 | ✔ | 10단계에 발급 | Parameter Store `/gscode/prod/deployment/argocd-token` |
| 서비스 토큰(헬스체크·Prometheus·지표 수집 대상·내부 호출), Prometheus·Loki 접속 값, Teams·Outlook 웹훅 | ✔ | 모니터링·알림을 붙일 때 | Parameter Store `/gscode/prod/service-tokens/...`, `/gscode/prod/ops/...`(10-5) |
| 거버넌스 RAG 판정 LLM API key·주소·모델 이름 | ✔(key) | 거버넌스 RAG를 켤 때 | Parameter Store `/gscode/prod/deployment/rag-llm-api-key`·`rag-llm-base-url`·`rag-llm-model`(10-14) |
| 로그 수집기의 Loki 전송 비밀번호(`gscode-log-collector`) | ✔ | 로그 수집기를 켤 때 | Parameter Store `/gscode/prod/monitoring/loki-push-password`(10-7). Ansible vault의 `vault_monitoring_push_password`와 같은 값 |
| 지표 수집기의 Prometheus 전송 비밀번호(`gscode-metrics-collector`) | ✔ | 지표 수집기를 켤 때 | Parameter Store `/gscode/prod/monitoring/metrics-push-password`(10-8). Ansible vault의 `vault_monitoring_metrics_push_password`와 같은 값 |

- 비밀값은 저장소·대화창·이슈에 붙여 넣지 않습니다. 명령으로 발급하면 화면 출력은 지웁니다.
- `terraform.tfvars`, `backend.hcl`, `*.tfstate`, `.terraform/`, Ansible `hosts.yml`·`vault.yml`은 `.gitignore`에 있습니다. `.terraform.lock.hcl`은 커밋합니다.

## 2. AWS 자격 증명

```sh
aws configure --profile gscode          # 액세스 키 ID, 비밀 액세스 키, 리전 us-east-2
export AWS_PROFILE=gscode
aws sts get-caller-identity             # 계정 ID와 내 IAM ARN 확인
```

`aws sts get-caller-identity`의 `Account`는 3·4단계의 버킷 이름에, `Arn`은 4단계의 `cluster_admin_principal_arns`에 씁니다. SSO나 역할 전환을 쓰면 `aws configure sso`로 프로필을 만들고 같은 `AWS_PROFILE`을 씁니다.

새 팀원 PC에 프로필을 세팅하는 순서(전용 IAM 사용자 발급, 설치, 확인, EKS 연결)는 [팀원 AWS CLI 세팅 매뉴얼](aws-cli-setup.md)에 있습니다.

## 3. Terraform state 버킷 (bootstrap)

계정마다 처음 한 번만 합니다. 이 스택의 state는 로컬에만 있고, 버킷은 `prevent_destroy`로 지워지지 않습니다.

```sh
cd infra/terraform/bootstrap
cp terraform.tfvars.example terraform.tfvars   # owner 입력
terraform init
terraform plan
terraform apply                                # 팀원 확인 뒤
terraform output state_bucket                  # gscode-tfstate-<계정 ID>
```

## 4. 플랫폼 인프라 (platform)

```sh
cd infra/terraform/platform
cp backend.hcl.example backend.hcl             # bucket = "<3단계 state_bucket>"
cp terraform.tfvars.example terraform.tfvars
terraform init -backend-config=backend.hcl
```

`terraform.tfvars`에 넣는 값:

| 변수 | 값 | 비고 |
| --- | --- | --- |
| `owner` | 담당자 이름 | 모든 자원의 `Owner` 태그 |
| `cluster_admin_principal_arns` | 팀원 IAM ARN 목록 | EKS 관리자. apply한 사람은 넣지 않아도 관리자입니다(`enable_cluster_creator_admin_permissions`) |
| `cluster_endpoint_public_access_cidrs` | 팀 출구 IP(`<IP>/32`) | **필수**입니다. 기본값이 없어 빠지면 plan이 멈추고, 빈 목록·`0.0.0.0/0`(`/0` 대역)은 검증에서 막힙니다(S15P31A406-560). 팀원 IP를 더하는 방법은 [14절](#14-ip-접근-제한) |
| `wait_for_certificate_validation` | 처음에는 넣지 않음(`false`) | 5단계에서 `true` |
| `gateway_alb_dns_name` | 처음에는 넣지 않음 | 8단계에서 넣음 |

나머지(리전 `us-east-2`, 노드 `t4g.medium`, RDS `db.t4g.small`, 도메인 `gscode.co.kr` 등)는 [`variables.tf`](../../../infra/terraform/platform/variables.tf)의 기본값을 씁니다.

```sh
terraform plan -out plan.tfplan     # 팀원과 함께 검토
terraform apply plan.tfplan         # 팀원 확인 뒤. EKS·RDS를 만드느라 오래 걸립니다
```

plan에서 볼 것:

- 만드는 자원만 있고 바꾸거나 지우는 것(`~`, `-`)이 없는지(처음 apply).
- `aws_acm_certificate`의 SAN에 `gscode.co.kr`, `*.dev.gscode.co.kr`이 있는지. 개발 주소(`<도메인>.dev.gscode.co.kr`)는 `*.gscode.co.kr`로 덮이지 않습니다.
- EKS 엔드포인트 허용 CIDR이 팀 출구 IP인지.

apply 뒤 출력값은 다음 단계에서 계속 씁니다(`terraform output`).

| 출력 | 쓰는 곳 |
| --- | --- |
| `cluster_name` | 6단계 kubeconfig |
| `route53_name_servers` | 5단계 가비아 |
| `ecr_registry`, `static_bucket` | 9단계 Jenkins |
| `static_bucket_domain`, `acm_certificate_arn`, `vpc_id` | 7단계 `bootstrap.sh`가 직접 읽음 |
| `jenkins_iam_user` | 9단계 액세스 키 발급 |
| `nat_public_ips` | 9단계 SSAFY EC2 보안 그룹 |
| `rds_endpoint`, `rds_master_password_parameter`, `ssm_prefix` | 10단계 플랫폼 앱(DB 주소, 비밀값 경로) |

## 5. 도메인 위임과 인증서 검증

1. `terraform output route53_name_servers`의 네임서버 4개를 가비아 도메인 관리의 네임서버로 등록합니다.
2. 전파를 확인합니다. 먼저 `.kr` 레지스트리가 바뀐 위임을 내주는지 보고, 그다음 공용 DNS를 봅니다. 가비아에서 바꾼 값이 레지스트리에 반영되기까지 몇 분에서 몇 시간 걸립니다.

   ```sh
   nslookup -norecurse -type=NS gscode.co.kr b.dns.kr   # awsdns 네임서버가 보이면 레지스트리 반영됨
   nslookup -type=NS gscode.co.kr 8.8.8.8               # Route 53 네임서버가 보이면 전파됨
   ```

3. `terraform.tfvars`에 `wait_for_certificate_validation = true`를 넣고 다시 plan·apply합니다. 인증서가 `ISSUED`가 될 때까지 기다립니다.

   ```sh
   aws acm describe-certificate --certificate-arn "$(terraform output -raw acm_certificate_arn)" \
     --query Certificate.Status --output text   # ISSUED
   ```

## 6. kubeconfig

```sh
aws eks update-kubeconfig --region us-east-2 --name "$(terraform output -raw cluster_name)"
kubectl config current-context        # 7단계의 --context에 넣을 이름
kubectl get nodes -L gscode.kr/zone   # platform 1대, service 2대가 Ready
```

## 7. EKS 배포 경로 설치

### Deploy Token 만들기

Argo CD가 두 저장소를 읽을 **운영용** Deploy Token을 만듭니다. 로컬용과 따로 만듭니다.

| 저장소 | 위치 | 범위 | 넣는 환경 변수 |
| --- | --- | --- | --- |
| 배포 정의 저장소(`gscode-deploy-manifests`) | Settings → Repository → Deploy tokens | `read_repository` | `DEPLOY_REPO_READ_USERNAME`, `DEPLOY_REPO_READ_TOKEN` |
| 플랫폼 저장소(`S15P31A406`) | 같은 곳 | `read_repository` | `PLATFORM_REPO_READ_USERNAME`, `PLATFORM_REPO_READ_TOKEN` |

Argo CD는 두 저장소의 **`master`**를 봅니다. 운영 전에 `develop`의 플랫폼 매니페스트(`infra/k8s/platform`, `infra/k8s/eks`)와 배포 정의 저장소의 차트가 `master`에 병합돼 있어야 합니다.

### 설치

[`infra/k8s/eks/bootstrap.sh`](../../../infra/k8s/eks/bootstrap.sh)는 `--yes` 없이 실행하면 설치할 내용(클러스터, 차트 버전, S3 주소, 인증서)만 보여 주고 끝납니다. 저장소 루트에서 실행합니다. Terraform state를 읽으므로 2단계의 AWS 프로필이 필요합니다.

```sh
bash infra/k8s/eks/bootstrap.sh --context <6단계 컨텍스트>              # 바뀔 내용 확인
DEPLOY_REPO_READ_USERNAME=<…> DEPLOY_REPO_READ_TOKEN=<…> \
PLATFORM_REPO_READ_USERNAME=<…> PLATFORM_REPO_READ_TOKEN=<…> \
  bash infra/k8s/eks/bootstrap.sh --context <6단계 컨텍스트> --yes      # 팀원 확인 뒤
```

| 하는 일 | 결과 |
| --- | --- |
| AWS Load Balancer Controller(Terraform이 만든 Pod Identity 역할) | `kube-system`, 플랫폼 노드 |
| Cluster Autoscaler(Terraform이 만든 Pod Identity 역할, [ADR 0022](../02-architecture/adr/0022-eks-node-autoscaling.md)) | `kube-system`, 플랫폼 노드. 두 노드 그룹을 `min`~`max` 안에서 늘리고 줄임 |
| Envoy Gateway, Argo CD | `envoy-gateway-system`, `argocd`, 플랫폼 노드 |
| Argo CD Application `gscode-platform` | 플랫폼 저장소 `master`의 `infra/k8s/eks`(Gateway, Nginx 정적 게이트웨이, ALB Ingress)를 반영. 정적 버킷 주소·리전(정적 게이트웨이의 서명 사이드카가 읽음, ADR 0054)·인증서 ARN·ALB 접속 허용 대역(Parameter Store `/gscode/prod/network/allowed-cidrs`, 없으면 전체 공개, [14절](#alb앱포털-주소에-ip-허용-목록-적용))은 kustomize 패치로 넣음 |
| ALB | Load Balancer Controller가 Ingress를 보고 만듦. 스크립트가 주소를 출력 |
| 루트 Application `gscode-bootstrap` | 배포 정의 저장소 `master`의 사용자 앱. 앱 pod는 서비스 노드 그룹. 앱 전용 DB 서버 `env.databaseServer`(`rds_endpoint`, 5432, RDS IAM 인증, 리전)와 크기 확인 명령(`sizeGuard.command`)을 넣고, 크기 확인 이미지는 배포 정의 저장소 `platform/size-guard.yaml`을 값 파일로 읽음([ADR 0035](../02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 3·4절) |
| Argo CD Application `gscode-log-collector` | 로그 수집기(Fluent Bit DaemonSet, [ADR 0030](../02-architecture/adr/0030-fluent-bit-log-collector.md)). 공식 차트와 플랫폼 저장소 `master`의 `infra/k8s/eks/log-collector`를 반영. 전송 값이 Parameter Store에 있어야 뜸(10-7) |
| Argo CD Application `gscode-metrics-collector` | 지표 수집기(Prometheus Agent·kube-state-metrics, [ADR 0032](../02-architecture/adr/0032-eks-metrics-prometheus-agent-remote-write.md)). 공식 차트와 플랫폼 저장소 `master`의 `infra/k8s/eks/metrics-collector`를 반영. 전송 값이 Parameter Store에 있어야 뜸(10-8) |

여러 번 실행해도 결과가 같습니다. 차트 버전·값을 바꾸면 다시 실행합니다.

### Envoy Gateway 값 바꾸기

[`envoy-gateway-values.yaml`](../../../infra/k8s/eks/envoy-gateway-values.yaml)은 Argo CD가 아니라 `bootstrap.sh`만 읽으므로, 값을 바꾸면 사람이 Helm으로 올립니다. `bootstrap.sh --yes` 전체를 다시 돌리지 않고 컨트롤러만 올리는 순서입니다.

> 운영 상태(2026-11-20, S15P31A406-612): 리더 선출 시간(`config.envoyGateway.provider.kubernetes.leaderElection`: `leaseDuration` 90s, `renewDeadline` 60s, `retryPeriod` 5s)을 2026-11-20 03:12 운영에 올렸습니다(Helm 리비전 16 → 17, 이전 기본값 15s/10s/2s). 적용 뒤 리스 시간 90초·새 pod 리더, Gateway `Programmed=True`, 없는 앱 주소 404를 확인했습니다.
>
> 이유: 2026-11-20 스트레스 테스트 ST-04 끝 무렵 컨트롤러가 있던 platform 노드가 약 50초 동안 Kubernetes API와 제대로 통신하지 못해(kubelet NotReady 10초, 같은 노드의 Load Balancer Controller도 리더를 잃음) 컨트롤러가 리더 갱신 제한 10초를 넘겼습니다. 리더를 잃으면 provider가 멈춰 `/healthz`가 닫히고, 생존 확인 3회 실패로 재시작됩니다. 트래픽을 나르는 Envoy 프록시는 영향이 없었습니다. 컨트롤러 CPU(약 1m)·노드 CPU(분 평균 최대 39%, 크레딧 충분)는 원인이 아니어서 CPU 요청과 생존 확인 값은 그대로 둡니다. 자세한 근거는 [스트레스 테스트 계획 9.4](../02-architecture/stress-test-plan.md#94-개선-후-재측정-2026-11-20-s15p31a406-605)에 있습니다.

언제: 배포 요청이 없는 시간에 합니다. 컨트롤러가 다시 뜬 뒤 리더가 되기까지 최대 약 90초 걸리고, 그동안 경로 번역·xDS는 돌지만 Gateway·Route 상태 기록과 Envoy 프록시 Deployment 관리는 기다립니다. 이미 떠 있는 Envoy 프록시는 받은 설정으로 계속 트래픽을 나릅니다.

자리: 요청은 그대로(50m/128Mi)라 platform 노드 여유는 바뀌지 않습니다. 롤아웃 동안 새 pod가 먼저 하나 더 뜨므로 50m/128Mi가 들어갈 platform 노드가 하나 있어야 합니다. 2026-11-20 요청 기준 여유(할당 가능 1,930m·약 3,288Mi): `ip-10-0-26-67` 380m·66Mi, `ip-10-0-25-193` 705m·약 1,736Mi, `ip-10-0-18-4` 1,030m·약 2,712Mi(최대 3대 모두 떠 있음)라 뒤의 두 노드에 들어갑니다. 노드가 2대로 줄어 있으면 `kubectl describe node`의 `Allocated resources`로 먼저 봅니다.

```sh
CTX=gscode-eks; NS=envoy-gateway-system
# 1. 지금 상태 백업(되돌릴 때 씀)
helm --kube-context $CTX -n $NS history eg --max 3
helm --kube-context $CTX -n $NS get values eg -o yaml > /secure/gscode/eg-values-before.yaml
# 2. 미리보기: ConfigMap envoy-gateway-config의 provider.kubernetes에 leaderElection만 더해지는지 봅니다
helm template eg oci://docker.io/envoyproxy/gateway-helm --version 1.9.2 -n $NS \
  -f infra/k8s/eks/envoy-gateway-values.yaml | sed -n '/name: envoy-gateway-config/,/^---/p'
# 3. 적용(팀원 확인 뒤). 차트는 ConfigMap이 바뀌어도 pod를 다시 띄우지 않으므로 재시작까지 합니다
helm --kube-context $CTX upgrade eg oci://docker.io/envoyproxy/gateway-helm --version 1.9.2 -n $NS \
  -f infra/k8s/eks/envoy-gateway-values.yaml --wait --timeout 5m
kubectl --context $CTX -n $NS rollout restart deploy/envoy-gateway
kubectl --context $CTX -n $NS rollout status deploy/envoy-gateway --timeout 5m
```

확인:

| 확인 | 기대 |
| --- | --- |
| `kubectl -n envoy-gateway-system get lease 5b9825d2.gateway.envoyproxy.io -o jsonpath='{.spec.leaseDurationSeconds} {.spec.holderIdentity}'` | 2분 안에 `90`과 새 pod 이름 |
| `kubectl -n envoy-gateway-system logs deploy/envoy-gateway \| grep -i 'acquired lease'` | `successfully acquired lease` |
| `kubectl -n gscode-gateway get gateway gscode` | `PROGRAMMED`가 `True` |
| `curl -s -o /dev/null -w '%{http_code}' https://nothing.gscode.co.kr/` | 404 |

되돌리기: `helm --kube-context $CTX -n $NS rollback eg <1단계의 이전 리비전>` 뒤 3단계의 `rollout restart`와 `rollout status`를 다시 합니다. 저장소 값도 함께 되돌립니다.

## 8. 앱 주소 DNS

7단계가 출력한 ALB 주소를 `terraform.tfvars`에 넣고 다시 plan·apply합니다.

```hcl
gateway_alb_dns_name = "k8s-envoygat-gscodega-….us-east-2.elb.amazonaws.com"
```

```sh
kubectl -n envoy-gateway-system get ingress gscode-gateway   # ADDRESS가 위 값과 같은지
terraform plan -out plan.tfplan && terraform apply plan.tfplan
```

`*.gscode.co.kr`, `*.dev.gscode.co.kr`, `gscode.co.kr`의 A(alias) 레코드가 ALB를 가리킵니다.

## 9. Jenkins (SSAFY EC2)

Jenkins는 다른 AWS 계정(SSAFY)의 EC2에 있으므로, Terraform이 만든 IAM 사용자 `gscode-jenkins`의 액세스 키로 ECR에 Push하고 정적 앱 버킷에 올립니다. 키가 state에 남지 않도록 Terraform 밖에서 발급합니다.

```sh
aws iam create-access-key --user-name "$(terraform -chdir=infra/terraform/platform output -raw jenkins_iam_user)"
# 출력된 AccessKeyId, SecretAccessKey는 바로 vault.yml에 넣고 화면 기록은 지웁니다
```

[Ansible](../../../infra/ansible/README.md)로 Jenkins를 구성합니다. 리눅스(WSL, 팀 서버 등)의 홈 폴더 아래에서 실행합니다. WSL의 `/mnt/c` 아래에서는 Ansible이 `ansible.cfg`를 무시하므로 `infra/ansible`, `infra/jenkins`를 홈으로 복사해 씁니다. `vault.yml`의 원본은 실행하는 리눅스 쪽에만 둡니다.

| 파일 | 값 |
| --- | --- |
| `inventory/hosts.yml` | 서버 주소·SSH 키, `tls_domain`(서버를 가리키는 도메인, HTTPS 인증서용), `jenkins_url`(`https://<tls_domain>:8090/`), `jenkins_platform_webhook_url`(배포 플랫폼 HOOK-01 주소), `jenkins_gitlab_base_url`, `jenkins_image_registry` = `terraform output -raw ecr_registry`, `jenkins_static_bucket` = `terraform output -raw static_bucket` |
| `inventory/group_vars/jenkins/vault.yml`(암호화) | `vault_jenkins_admin_password`, `vault_jenkins_platform_password`, `vault_jenkins_platform_webhook_token`(`openssl rand -hex 32`), `vault_jenkins_gitlab_clone_token`(사용자 앱 저장소를 읽는 그룹 토큰, `read_repository`), `vault_jenkins_ecr_push_access_key_id`, `vault_jenkins_ecr_push_secret_access_key` |

```sh
cd infra/ansible
ansible-galaxy collection install -r requirements.yml
cp inventory/hosts.example.yml inventory/hosts.yml
cp inventory/vault.example.yml inventory/group_vars/jenkins/vault.yml
ansible-vault encrypt inventory/group_vars/jenkins/vault.yml
ansible-playbook jenkins.yml --check --diff --ask-vault-pass   # 바뀔 내용 확인
ansible-playbook jenkins.yml --ask-vault-pass                  # 팀원 확인 뒤
```

- 로컬 전용 값(`IMAGE_REGISTRY_USERNAME`, `IMAGE_REGISTRY_PASSWORD`, `IMAGE_PLATFORM`, `STATIC_S3_ENDPOINT`)은 비워 둡니다. 운영은 ECR 로그인과 S3를 씁니다.
- Jenkins는 HTTPS만 받습니다. 플레이북이 certbot으로 `tls_domain`의 Let's Encrypt 인증서를 받으므로, 처음 실행할 때 80 포트가 인터넷에서 닿아야 합니다(받는 동안만 ufw에서 엽니다, [Ansible README](../../../infra/ansible/README.md#https-인증서)).
- Jenkins 포트(기본 8090)는 `hosts.yml`의 `jenkins_allowed_cidrs`에서만 받습니다. EKS NAT 공인 IP(`terraform output nat_public_ips`)는 꼭 넣습니다. 플랫폼 파드는 NAT를 거쳐 Jenkins를 부릅니다. 팀원 IP를 더하는 방법은 [14절](#14-ip-접근-제한)에 있습니다.
- 처음 띄운 뒤 `gscode-platform` 계정으로 로그인해 API 토큰을 발급합니다([Jenkins README](../../../infra/jenkins/README.md#배포-플랫폼-연결)).

## 10. 플랫폼 앱 운영 배포

인증 서버, 배포 플랫폼(API·포털), 운영 관리(API·화면)를 EKS에 올립니다(S15P31A406-26, [ADR 0023](../02-architecture/adr/0023-platform-ci-gitlab-runner-gitops.md)).

| 주소 | 경로 → 대상 |
| --- | --- |
| `gscode.co.kr` | `/api`, `/mcp`, `/.well-known` → 배포 API, 나머지 → 배포 포털 |
| `auth.gscode.co.kr` | 전부 → 인증 서버 |
| `admin.gscode.co.kr` | `/api` → 운영 관리 API, 나머지 → 운영 관리 화면 |

구성은 다음과 같습니다.

- 차트 [`infra/helm/platform-apps`](../../../infra/helm/platform-apps)
  - 앱 5개, 클러스터 안 Redis(인증 세션, 저장 안 함, 인증 서버 pod만 받는 NetworkPolicy·비밀번호), ExternalSecret, HTTPRoute.
  - 플랫폼 노드에 두고, 백엔드는 요청량 640Mi/100m입니다.
- Argo CD Application `gscode-platform-apps`(`bootstrap.sh`가 만듦)
  - 차트는 플랫폼 저장소에서, 이미지 태그는 배포 정의 저장소의 `platform/values.yaml`에서 읽습니다.
  - ECR·RDS·버킷 주소는 Terraform 출력으로 넣습니다.
- 비밀값은 **SSM Parameter Store**(`/gscode/prod/...`, SecureString)에 둡니다.
  - External Secrets Operator가 Pod Identity로 읽어 Secret으로 만듭니다.
  - Secrets Manager는 쓰지 않습니다(비용, ADR 0023).
- 앱은 RDS 마스터 계정이 아니라 **앱 전용 계정 `gscode_app`**(테이블 소유자)을 씁니다.

### 10-1. 비밀값 넣기

Terraform(`secrets.tf`)이 파라미터를 만듭니다.

- **Terraform이 만드는 값**: 임시(ephemeral) 값과 write-only 인자로 넣어 state에 남지 않습니다.
  - RDS 마스터 비밀번호, `gscode_app` 비밀번호, JWT 개인키·공개키
- **사람이 넣는 값**: Terraform은 자리(`CHANGE_ME`)만 만들고 값은 덮어쓰지 않습니다. 아래처럼 직접 넣습니다. 값이 화면과 셸 기록에 남지 않습니다.

```sh
read -rsp '값: ' V; echo; MSYS_NO_PATHCONV=1 aws ssm put-parameter --profile gscode --overwrite \
  --type SecureString --name /gscode/prod/<경로> --value "$V" --query Version --output text; unset V
```

| 경로 | 값 |
| --- | --- |
| `auth/oidc/dev/issuer-uri` | 개발용 Entra 테넌트의 OIDC v2 Issuer(`https://login.microsoftonline.com/<개발용 테넌트 ID>/v2.0`). 차트 `global.oidc.dev.enabled`(기본 true)일 때 읽습니다 |
| `auth/oidc/dev/client-id` | 개발용 Entra OIDC 앱의 Application (client) ID |
| `auth/oidc/dev/client-secret` | 같은 개발용 앱의 Client Secret 값. Secret ID가 아닙니다 |
| `auth/oidc/corp/issuer-uri` | 회사 Entra 테넌트의 OIDC v2 Issuer. 차트 `global.oidc.corp.enabled`(2026-10-28부터 기본 true)를 켤 때만 읽으므로 회사 값이 오기 전에는 비워 둡니다 |
| `auth/oidc/corp/client-id` | 회사 Entra OIDC 앱의 Application (client) ID |
| `auth/oidc/corp/client-secret` | 같은 회사 앱의 Client Secret 값 |
| `deployment/gitlab-token` | `gscode` 그룹 Access Token(역할 **Maintainer**, scope **`api`**). 앱 저장소 생성·Fork·보호 설정과 배포 정의 저장소 커밋에 씁니다. 템플릿·앱 저장소·배포 정의 저장소가 모두 `gscode` 그룹에 있어 그룹 토큰 하나로 됩니다. 프로젝트 생성이 중간에 실패하면 만든 저장소를 지우는데, 저장소 삭제는 **Owner**만 할 수 있어 Maintainer 토큰으로는 지우지 못합니다(아래 참고) |
| `deployment/jenkins-base-url` | `https://<tls_domain>:8090` |
| `deployment/jenkins-api-token` | Jenkins에 `gscode-platform`으로 로그인 → Security → API Token |
| `deployment/jenkins-webhook-token` | Ansible vault의 `vault_jenkins_platform_webhook_token`과 같은 값 |
| `deployment/argocd-token` | 아래 10-3에서 발급 |

- GitLab 토큰이 Maintainer이면 프로젝트 생성 실패 때 만든 저장소가 남습니다. 배포 백엔드 로그에서 `[남은 GitLab 저장소]`를 찾아 `path=`의 저장소를 확인한 뒤 Owner 계정으로 직접 지웁니다. 토큰을 Owner로 만들면 자동으로 지웁니다.
- 서비스 토큰(헬스체크, Prometheus, 지표 수집 대상, 내부 호출)과 운영 관리의 Prometheus·Loki·알림 값은 Terraform이 자리를 만들지 않습니다. 값을 넣은 뒤 차트에서 하나씩 켭니다(10-5).
- Entra OIDC(S15P31A406-360, [ADR 0037](../02-architecture/adr/0037-entra-oidc-login.md)): 등록 정보는 개발용(`entra-dev`)과 회사(`entra-corp`) 두 개이고, 클레임 이름과 켜기·끄기는 차트 값 `global.oidc.dev`·`global.oidc.corp`에 있습니다. 예전 `auth/saml-*`, `auth/oidc-issuer-uri` 같은 단일 키는 읽지 않습니다.
  - 각 Entra 앱의 **앱 등록 → 인증 → Web Redirect URI**에 등록할 주소: 개발용 앱 `https://auth.gscode.co.kr/login/oauth2/code/entra-dev`, 회사 앱 `https://auth.gscode.co.kr/login/oauth2/code/entra-corp`.
  - 순서: Redirect URI 등록 → SSM `auth/oidc/dev/*` 등록 → 기존 회원 식별자 변경([DB 변경 0007](../02-architecture/db-changes/0007-2026-10-28-member-sso-subject-tenant.md)) → 플랫폼 릴리스. 0007과 릴리스는 같은 작업 시간에 붙여서 합니다(이유는 0007 문서).
  - 회사 값이 오면 `auth/oidc/corp/*`를 넣고 `values.yaml`의 `global.oidc.corp.enabled`를 `true`로 바꿔 릴리스합니다. 개발이 끝나면 `global.oidc.dev.enabled`를 `false`로 바꿔 개발용 로그인 버튼을 없앱니다.
  - Terraform `secrets.tf`의 자리 목록도 이 6개 키입니다. Terraform을 적용하기 전에 `put-parameter`로 직접 만들었다면, 다음 적용 전에 `terraform import`로 가져옵니다(이미 있는 이름이면 생성이 실패합니다).

### 10-2. DB 준비 (한 번)

[`infra/k8s/eks/db-init.sh`](../../../infra/k8s/eks/db-init.sh)를 실행합니다. 클러스터 안 임시 pod에서 다음을 처리합니다.

1. `gscode_app` 계정을 만듭니다. 이미 있으면 비밀번호만 Parameter Store 값으로 맞춥니다.
2. 공통 스키마 원본([`common/db/schema.sql`](../../../common/db/schema.sql), 인증·배포·운영 관리 전체)을 그 계정 소유로 적용합니다. `app` 테이블이 있으면 건너뜁니다.
3. 운영 초기 데이터([`prod-seed.sql`](../../../deployment/backend/db/prod-seed.sql): 표준 템플릿 `gscode/template-dashboard`·`template-fullstack`, 데이터 소스)를 넣습니다.

비밀번호는 임시 Secret으로만 넘기고 바로 지웁니다. 앱은 기동할 때 DDL을 실행하지 않습니다. 이미 있는 DB의 스키마 변경은 [DB 변경 이력](../02-architecture/db-changes/README.md#운영-수동-적용-절차)의 버전 문서 up SQL을 같은 스크립트의 `--seed`로 적용합니다([ADR 0026](../02-architecture/adr/0026-shared-db-schema-source-and-versioned-changes.md)).

```sh
bash infra/k8s/eks/db-init.sh --context gscode-eks --seed deployment/backend/db/prod-seed.sql          # 바뀔 내용 확인
bash infra/k8s/eks/db-init.sh --context gscode-eks --seed deployment/backend/db/prod-seed.sql --yes    # 팀원 확인 뒤
```

### 10-3. 배포와 Argo CD 토큰

1. 첫 이미지를 ECR에 올리고(`gscode/<앱>:<커밋 앞 8자리>`), 배포 정의 저장소의 `platform/values.yaml`에 태그를 적습니다. 이후에는 `master` 파이프라인이 합니다(10-4).
2. `bootstrap.sh --yes`를 다시 실행합니다. External Secrets 설치, ClusterSecretStore, `gscode-platform-apps`가 생깁니다.
   - 차트를 병합하기 전에 기능 브랜치로 먼저 확인하려면 `PLATFORM_APPS_REVISION=<브랜치>`를 붙입니다.
   - 확인이 끝나면 기본값(`master`)으로 다시 실행합니다.
3. Argo CD 토큰을 발급해 Parameter Store에 바로 넣습니다. 운영 Argo CD 서버는 클러스터 안에서 HTTP로 받습니다(`server.insecure`).

   ```sh
   kubectl -n argocd port-forward svc/argocd-server 18086:80 &
   PASS=$(kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath='{.data.password}' | base64 -d)
   SESSION=$(curl -s -H 'Content-Type: application/json' -X POST http://localhost:18086/api/v1/session \
     -d "{\"username\":\"admin\",\"password\":\"$PASS\"}" | sed -nE 's/.*"token":"([^"]+)".*/\1/p')
   TOK=$(curl -s -H "Authorization: Bearer $SESSION" -H 'Content-Type: application/json' \
     -X POST http://localhost:18086/api/v1/account/gscode-platform/token -d '{"id":"platform-prod"}' | sed -nE 's/.*"token":"([^"]+)".*/\1/p')
   MSYS_NO_PATHCONV=1 aws ssm put-parameter --overwrite --type SecureString --name /gscode/prod/deployment/argocd-token --value "$TOK"
   unset PASS SESSION TOK; kill %1
   ```

4. Parameter Store 값을 바꾼 뒤에는 Secret이 갱신되고(1시간마다, 바로 하려면 ExternalSecret에 `force-sync` 주석) 앱을 다시 시작해야 새 값을 씁니다.

   ```sh
   kubectl -n gscode annotate externalsecret deployment-env force-sync=$(date +%s) --overwrite
   kubectl -n gscode rollout restart deploy/deployment-backend
   ```

- 첫 로그인한 회원은 `DEVELOPER`입니다. 관리자·승인자는 DB에서 `member.role`을 바꾸고, 그 사람이 다시 로그인하면 반영됩니다.
- 운영 관리 API는 가짜 구현 없이 띄웁니다(차트 값 `ops.allowFakes: false`, S15P31A406-329). 가짜가 하나라도 남으면 `FakeImplementationGuard`가 기동을 막습니다. 10/27~S15P31A406-329 반영 전에는 `ops.allowFakes: true`로 띄워 앱 백업과 공용 DB 앱 테이블 삭제가 가짜였습니다(S15P31A406-269).
  - 배포 플랫폼 런타임 제어·담당 변경: `DEPLOYMENT_BASE_URL`과 내부 호출 토큰(`opsDeploymentInternal`)으로 실제 구현을 씁니다.
  - 폐기 전 백업·공용 DB 앱 테이블 삭제: 차트가 `OPS_BACKUP_MODE=shared-db`, `OPS_SHARED_TABLES_MODE=jdbc`를 넣고, 같은 RDS를 앱 전용 계정(`gscode_app`, 비밀번호는 `db-app` Secret)으로 덤프·삭제합니다. 백업은 운영 관리 버킷(`global.aws.opsBucket`, `bootstrap.sh`가 테라폼 출력 `s3_buckets.ops`로 채움. 비어 있으면 가이드 버킷 이름에서 만듦)의 `backup/` 아래에 둡니다. 권한은 테라폼의 운영 관리 버킷 Pod Identity(`gscode-ops`)이고, 새 SSM 값은 없습니다.
  - 공용 DB 데이터 소스의 `key`(`schema.table`)가 비어 있으면 그 앱의 폐기는 백업 사전 점검에서 실패하고 아무것도 지우지 않습니다(관리자에게 실패 알림, 다음 날 다시 시도). 앱 전용 테이블을 어떻게 구분할지는 #36에서 정합니다.
- 운영 관리 API는 기동할 때 DDL을 실행하지 않습니다(`SQL_INIT_MODE=never`, ADR 0026). 운영 관리 전용 테이블·함수는 [DB 변경 0002](../02-architecture/db-changes/0002-2026-10-27-ops-objects.md)로 RDS에 적용했습니다(2026-10-27).
- 운영 관리 API의 헬스체크 토큰(`HEALTH_CHECK_TOKEN`)을 켜지 않으면 백엔드가 있는 앱의 `/actuator/health`가 앱 접근 인증에 막혀, 기동 유예(5분)가 지나면 장애로 판정하고 담당자·관리자에게 장애 알림을 보냅니다. Teams·Outlook 알림, 지표 수집 토큰, Prometheus·Loki 주소도 켜지 않으면 그 기능만 꺼져 있습니다. 켜는 방법은 10-5에 있습니다.
- ALB가 TLS를 끝내므로 Envoy가 `X-Forwarded-Proto`를 덮어쓰지 않게 `ClientTrafficPolicy`(`infra/k8s/eks/clienttrafficpolicy.yaml`)로 ALB 한 단계를 신뢰합니다.

### 10-4. master 병합 때 자동 배포

> **2026-11-22 프로젝트 마무리로 이 파이프라인을 껐습니다.** Runner를 모두 삭제하고 `.gitlab-ci.yml`을 지워 MR은 파이프라인 없이 병합됩니다([종료 기록](aws-teardown-2026-11.md), S15P31A406-618). 아래는 기록으로 남깁니다.

플랫폼 저장소 `master`에 병합되면 `.gitlab-ci.yml`이 다음을 합니다(S15P31A406-223).

1. **verify**: 바뀐 모듈의 린트·테스트(MR과 같음)
2. **release**: 소스·Dockerfile이 바뀐 앱만 arm64 이미지를 만들어 ECR(`gscode/<앱>:<커밋 앞 8자리>`)에 올립니다. 이미 있는 태그는 건너뜁니다(ECR IMMUTABLE). 자기 앱의 검증 잡이 끝나면 다른 검증을 기다리지 않고 바로 시작합니다. master에서는 Dockerfile 검사 잡(`image-*`)을 돌리지 않습니다(S15P31A406-477).
3. **deploy**: verify·release가 모두 성공한 뒤에만, 새로 올린 앱의 태그를 배포 정의 저장소 `platform/values.yaml`에 커밋합니다(`infra/k8s/eks/deploy-platform-tags.sh`). 같은 커밋에서 앱 DB 크기 확인 이미지 `platform/size-guard.yaml`도 배포 플랫폼 태그에 맞춥니다(`ECR_REGISTRY` 필요, 10-10의 10). Argo CD가 몇 분 안에 반영합니다.

플랫폼 이미지 저장소는 수명 주기 정책으로 저장소마다 최근 10개만 남깁니다(`ecr.tf`, 변수 `platform_ecr_keep_images`, S15P31A406-519). 운영은 저장소마다 가장 최근 이미지를 쓰므로 운영 중인 이미지와 그 전 릴리스 9개가 남습니다. 롤백은 배포 정의 저장소 `platform/values.yaml`의 태그를 이 안의 태그로 되돌립니다. 그보다 오래된 태그로는 되돌릴 수 없고, 이미지를 다시 만들어야 합니다.

Runner에는 클러스터 권한이 없습니다. GitLab CI/CD 변수(보호, `master`에서만 보임)는 다음과 같습니다.

| 변수 | 값 | 마스킹 |
| --- | --- | --- |
| `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY` | IAM 사용자 `gscode-platform-ci`(Terraform `platform-ci.tf`, 플랫폼 이미지 저장소 Push, 가이드 버킷 `rules/` 업로드, 설치기 버킷 `launchers/production/` 발행만)의 액세스 키. `aws iam create-access-key`로 발급해 변수에만 둡니다 | ✔ |
| `ECR_REGISTRY` | `terraform output -raw ecr_registry` | |
| `DEPLOY_REPO_TOKEN` | 배포 정의 저장소의 Project Access Token `gscode-platform-ci`(Maintainer, `write_repository`). `master` 보호 브랜치에 push할 수 있어야 합니다 | ✔ |
| `RULES_BUCKET` | 가이드 버킷 이름(`terraform output -json s3_buckets`의 `guides`). 개발 규칙 업로드(10-6) | |
| `LAUNCHER_S3_BUCKET` | 설치기 버킷 이름(`terraform output -raw launcher_bucket`, `gscode-launcher`). 차트 `global.aws.launcherBucket`과 같아야 합니다. 나머지 `LAUNCHER_*` 주소 변수는 [설치기 CI 문서](../../../tools/start-launcher/ci/README.md)를 따릅니다 | |

- 되돌리기: 배포 정의 저장소에서 `platform/values.yaml`의 태그를 이전 값으로 커밋하면 Argo CD가 그 이미지로 돌아갑니다.
- 전체를 다시 배포하려면 `master`에서 파이프라인을 수동 실행합니다(Build → Pipelines → Run pipeline). 이미 있는 이미지는 다시 만들지 않습니다.

### 10-5. 모니터링·알림 비밀값 켜기

인증 서버·운영 관리·배포 플랫폼 API가 쓰는 서비스 토큰, Prometheus·Loki 접속 값, 알림 웹훅을 Parameter Store에서 읽어 환경 변수로 넣습니다(S15P31A406-271). 차트 값 `secrets.auth.*`·`secrets.ops.*`·`secrets.deployment.*`로 **키마다** 켜고, 내부 호출 토큰은 기존 `opsDeploymentInternal.enabled`로 켭니다.

> **상태**: 운영은 2026-10-27에 모두 켰습니다(SSM 12개 등록, `values.yaml`의 `secrets.auth.*`·`secrets.ops.*`·`opsDeploymentInternal.enabled`를 `true`로). 모니터링 EC2에 `PROMETHEUS`·`METRICS_TARGETS` 토큰 파일 배치도 끝났습니다. 앱 지표 수집 job 켜기(`hosts.yml`의 `monitoring_metrics_targets_url`, [Ansible README 「앱 지표 수집 켜기」](../../../infra/ansible/README.md#앱-지표-수집-켜기))는 아직 하지 않았습니다.

- 켠 키에 Parameter Store 값이 없으면 ExternalSecret이 실패하고, 그 Secret을 읽는 pod가 뜨지 못합니다. 그래서 **등록 → 켜기 → 릴리스** 순서를 지킵니다.
- 인증 서버 값은 기존 `auth-env`에 더합니다. 운영 관리 값은 하나라도 켜면 `ops-env`를 만들어 `ops-backend`가 읽고, 모두 끄면 `ops-env`를 만들지 않습니다.
- 배포 플랫폼은 공개 심사 결과를 운영 관리와 같은 Teams·Outlook 웹훅으로 보냅니다(S15P31A406-275). 같은 SSM 경로를 기존 `deployment-env`에 더하므로 새로 등록할 값은 없습니다. `secrets.deployment.*`는 `values.yaml`에서 켜 두었고, 차트가 릴리스되면 `deployment-env`가 동기화된 뒤 배포 플랫폼 pod가 새 값으로 뜹니다.
- 내부 호출 토큰은 별도 Secret `gscode-ops-deployment-internal-v1`(`token` 키)을 만들어 운영 관리와 배포 플랫폼에 `OPS_DEPLOYMENT_INTERNAL_TOKEN`으로 넣습니다.
- 반대 방향(배포 플랫폼 → 운영 관리, 앱 로그 LOG-01·INT-06) 토큰은 별도 Secret `gscode-deployment-ops-internal-v1`을 만들어 두 백엔드에 `DEPLOYMENT_OPS_INTERNAL_TOKEN`으로 넣습니다([ADR 0036](../02-architecture/adr/0036-app-logs-via-ops-internal-api.md)). 2026-10-29 운영 SSM에 등록하고 차트 값을 true로 켰습니다. 그동안 포털·MCP 앱 로그는 ERR-LOG-03입니다.

| 경로(`/gscode/prod/` 아래) | 환경 변수 | 쓰는 곳 | 차트 값 | 값 |
| --- | --- | --- | --- | --- |
| `service-tokens/health-check` | `AUTH_APP_ACCESS_HEALTH_CHECK_TOKEN`, `HEALTH_CHECK_TOKEN` | 인증 서버(검증), 운영 관리(헬스체크 호출) | `secrets.auth.healthCheckToken`, `secrets.ops.healthCheckToken` | `HEALTH_CHECK` 용도 계측 JWT |
| `service-tokens/prometheus` | `AUTH_APP_ACCESS_PROMETHEUS_TOKEN` | 인증 서버(검증). Prometheus 서버는 같은 값을 파일로 씀 | `secrets.auth.prometheusToken` | `PROMETHEUS` 용도 계측 JWT |
| `service-tokens/metrics-targets` | `METRICS_TARGETS_TOKEN` | 운영 관리(수집 대상 목록 API 검증). Prometheus 서버는 같은 값을 파일로 씀 | `secrets.ops.metricsTargetsToken` | `METRICS_TARGETS` 용도 계측 JWT |
| `service-tokens/ops-deployment-internal` | `OPS_DEPLOYMENT_INTERNAL_TOKEN` | 배포 플랫폼(`/internal/**` 검증), 운영 관리(내부 API 호출) | `opsDeploymentInternal.enabled` | `OPS_DEPLOYMENT_INTERNAL` 용도 계측 JWT |
| `service-tokens/deployment-ops-internal` | `DEPLOYMENT_OPS_INTERNAL_TOKEN` | 운영 관리(`/internal/v1/apps/**` 검증), 배포 플랫폼(앱 로그 내부 API 호출) | `deploymentOpsInternal.enabled`(2026-10-29 등록, 켬) | `DEPLOYMENT_OPS_INTERNAL` 용도 계측 JWT(ADR 0036). `publish-ops-internal-token.mjs --purpose DEPLOYMENT_OPS_INTERNAL`로 등록 |
| `service-tokens/thumbnail-capture-key` | `THUMBNAIL_CAPTURE_KEY` | 배포 플랫폼(촬영 토큰 서명), 인증 서버(앱 주소에서 검증) | `secrets.deployment.thumbnailCaptureKey`, `secrets.auth.thumbnailCaptureKey` | 썸네일 자동 촬영 토큰의 HS256 비밀키(32바이트 이상, [ADR 0029](../02-architecture/adr/0029-thumbnail-capture-token-playwright.md)). 2026-10-28 등록, 차트 켬 |
| `ops/prometheus-url` | `PROMETHEUS_URL` | 운영 관리(성능 지표·5xx 조회) | `secrets.ops.prometheusUrl` | `https://<tls_domain>:9090` |
| `ops/prometheus-username` | `PROMETHEUS_USERNAME` | 운영 관리 | `secrets.ops.prometheusUsername` | 조회 계정 `gscode-ops` |
| `ops/prometheus-password` | `PROMETHEUS_PASSWORD` | 운영 관리 | `secrets.ops.prometheusPassword` | Ansible vault의 `vault_monitoring_query_password` |
| `ops/loki-url` | `LOKI_URL` | 운영 관리(오류 로그 조회, 앱 로그 INT-06) | `secrets.ops.lokiUrl` | `https://<tls_domain>:3100` |
| `ops/loki-username` | `LOKI_USERNAME` | 운영 관리 | `secrets.ops.lokiUsername` | 조회 계정 `gscode-ops` |
| `ops/loki-password` | `LOKI_PASSWORD` | 운영 관리 | `secrets.ops.lokiPassword` | `vault_monitoring_query_password`(Prometheus와 같은 값) |
| `ops/teams-webhook-url` | `TEAMS_WEBHOOK_URL` | 운영 관리(Teams 알림), 배포 플랫폼(공개 심사 결과 Teams 알림) | `secrets.ops.teamsWebhookUrl`, `secrets.deployment.teamsWebhookUrl` | Teams 채널 워크플로 「웹훅 요청을 받으면 채널에 게시」의 URL |
| `ops/outlook-webhook-url` | `OUTLOOK_WEBHOOK_URL` | 운영 관리(Outlook 메일 알림), 배포 플랫폼(공개 심사 결과 메일) | `secrets.ops.outlookWebhookUrl`, `secrets.deployment.outlookWebhookUrl` | Power Automate 메일 흐름의 웹훅 URL |
| `auth/login-state-key` | `AUTH_LOGIN_STATE_KEY` | 인증 서버(Entra 로그인 진행 정보 JWE 쿠키 암호화, [ADR 0060](../02-architecture/adr/0060-oidc-login-state-jwe-cookie.md)) | `secrets.auth.loginStateKey`(기본 false, 아직 등록 전) | `openssl rand -base64 32`로 만든 32바이트 난수. 등록 후 켜는 순서는 [10-16](#10-16-인증-서버-여러-pod-켜기-s15p31a406-599) |
| `auth/redis-password` | `AUTH_REDIS_PASSWORD`(인증 서버), `REDIS_PASSWORD`·`REDISCLI_AUTH`(Redis) | 인증 서버 Redis 비밀번호(requirepass). 별도 Secret `redis-auth-v1`로 Redis와 인증 서버에만 넣음 | `redis.auth.enabled`(기본 true, 2026-11-10 등록) | `openssl rand -hex 32`로 만든 임의 값(S15P31A406-547). 켜거나 바꾸면 Redis가 다시 떠서 전체 재로그인 |
| `deployment/argocd-webhook-token` | `ARGOCD_WEBHOOK_TOKEN` | 배포 플랫폼(Argo CD 웹훅 HOOK-04 검증), Argo CD(`argocd-notifications-secret`의 `gscode-webhook-token`, `infra/k8s/eks/argocd-notifications-secret.yaml`) | `secrets.deployment.argocdWebhookToken`(2026-10-28 등록, 켬) | `openssl rand -hex 32`로 만든 임의 값(S15P31A406-290) |

- 서비스 토큰은 인증 서버가 발급하는 계측 JWT입니다(ADR 0021). 같은 경로 하나를 인증 서버와 운영 관리가 함께 읽으므로 검증하는 쪽과 부르는 쪽 값이 어긋나지 않습니다.
- Prometheus·Loki 값은 [Ansible README 「Prometheus·Loki」](../../../infra/ansible/README.md#prometheusloki)에서 세운 서버의 값입니다. 서버 주소(`<tls_domain>`)는 문서·저장소에 적지 않습니다.
- Argo CD 웹훅 토큰(`deployment/argocd-webhook-token`)은 확인용 배포의 「반영 중 → 성공·실패」 알림에 씁니다. 순서는 ① 값을 만들어 등록(`openssl rand -hex 32 > /secure/gscode/argocd-webhook.token` 뒤 `file://`로 `put-parameter`) → ② `master`에 병합되면 Argo CD가 `eks/argocd-notifications-secret.yaml`로 Secret을 만듦 → ③ `eks/bootstrap.sh`를 다시 실행하거나 같은 값 파일로 `helm upgrade argocd`해 Notifications를 켬 → ④ `values.yaml`의 `secrets.deployment.argocdWebhookToken`을 `true`로 바꿔 배포 플랫폼을 릴리스합니다. ④ 전에는 배포 플랫폼에 토큰이 없어 확인용 배포를 빌드 성공으로 바로 끝내고(반영 중 단계 없음), Argo CD 알림은 401로 거절됩니다.

#### 1) 서비스 토큰 등록

1. ADMIN 액세스 JWT 파일로 발급 도구를 실행해 용도별 토큰 파일을 만듭니다([인증 서버 README](../../../auth/README.md#관리자-발급-api와-파일-저장)). 파일은 저장소 밖의 접근 제한 디렉터리에 둡니다. 도구는 토큰을 화면·명령 인자에 남기지 않습니다.

   ```sh
   node auth/scripts/issue-instrumentation-token.mjs --auth-origin https://auth.gscode.co.kr \
     --admin-token-file /secure/gscode/admin-access.token --purpose HEALTH_CHECK --output /secure/gscode/health-check.token
   ```

   `PROMETHEUS` → `prometheus.token`, `METRICS_TARGETS` → `metrics-targets.token`, `OPS_DEPLOYMENT_INTERNAL` → `ops-deployment-internal.token`, `DEPLOYMENT_OPS_INTERNAL` → `deployment-ops-internal.token`도 같은 방법으로 만듭니다.
2. 파일 경로를 넘겨 SecureString으로 등록합니다. 값을 명령 인자에 직접 쓰지 않습니다(`file://`은 AWS CLI가 파일 내용을 읽습니다). 이미 있는 값을 바꿀 때만 `--overwrite`를 붙입니다.

   ```sh
   MSYS_NO_PATHCONV=1 aws ssm put-parameter --profile gscode --type SecureString \
     --name /gscode/prod/service-tokens/health-check --value file:///secure/gscode/health-check.token --query Version --output text
   ```

   `service-tokens/prometheus`·`service-tokens/metrics-targets`도 같은 방법으로 등록합니다.

   썸네일 촬영 비밀키는 JWT가 아니라 난수 비밀키입니다. 저장소 밖에서 만들어 같은 방법으로 등록한 뒤, 차트의 `secrets.auth.thumbnailCaptureKey`·`secrets.deployment.thumbnailCaptureKey`를 함께 켭니다. 바꿀 때는 `--overwrite`로 덮어쓰고 인증 서버·배포 플랫폼 pod를 다시 시작합니다([ADR 0029 보안 분석](../02-architecture/adr/0029-thumbnail-capture-token-playwright.md#보안-분석)).

   ```sh
   openssl rand -base64 48 | tr -d '\n' > /secure/gscode/thumbnail-capture.key
   MSYS_NO_PATHCONV=1 aws ssm put-parameter --profile gscode --type SecureString \
     --name /gscode/prod/service-tokens/thumbnail-capture-key --value file:///secure/gscode/thumbnail-capture.key --query Version --output text
   ```

   내부 호출 토큰은 `put-parameter` 대신 등록 도구로 넣습니다. 서명·발급자·용도 클레임·유효기간과 AWS 계정을 먼저 확인한 뒤 `service-tokens/ops-deployment-internal`을 만듭니다. 바꿀 때만 `--replace`를 붙입니다([인증 서버 README](../../../auth/README.md#ops-내부-호출-secret-생성)).

   ```sh
   node auth/scripts/publish-ops-internal-token.mjs --token-file /secure/gscode/ops-deployment-internal.token \
     --public-key-file /secure/gscode/jwt-public.pem --issuer https://auth.gscode.co.kr --aws-region us-east-2 \
     --aws-profile gscode --expected-account-id '<AWS_ACCOUNT_ID>'
   ```

3. `PROMETHEUS`·`METRICS_TARGETS` 토큰은 Prometheus 서버도 씁니다. **한 번 발급한 같은 파일**을 모니터링 서버(SSAFY EC2)의 `/opt/gscode/monitoring/secrets/`에 두고([Ansible README 「앱 지표 수집 켜기」](../../../infra/ansible/README.md#앱-지표-수집-켜기)), 같은 파일로 위처럼 SSM에도 등록합니다. 다시 발급하면 `jti`가 달라 인증 서버·운영 관리의 값과 맞지 않습니다. 토큰 파일은 Ansible·저장소·채팅을 거치지 않습니다.
4. 등록과 배치가 끝나면 발급 파일을 지웁니다(`shred -u`).

#### 2) 나머지 값 등록

Prometheus·Loki 접속 값과 웹훅 URL은 10-1과 같이 화면·셸 기록에 남지 않게 넣습니다. 처음 만들 때는 `--overwrite`를 빼도 됩니다.

```sh
read -rsp '값: ' V; echo; MSYS_NO_PATHCONV=1 aws ssm put-parameter --profile gscode --overwrite \
  --type SecureString --name /gscode/prod/ops/<경로> --value "$V" --query Version --output text; unset V
```

#### 3) 차트에서 켜고 릴리스

1. 등록한 경로를 확인합니다. 값은 출력하지 않습니다.

   ```sh
   MSYS_NO_PATHCONV=1 aws ssm get-parameters-by-path --profile gscode --path /gscode/prod/service-tokens --query 'Parameters[].Name'
   MSYS_NO_PATHCONV=1 aws ssm get-parameters-by-path --profile gscode --path /gscode/prod/ops --query 'Parameters[].Name'
   ```

2. 등록한 키만 [`values.yaml`](../../../infra/helm/platform-apps/values.yaml)의 `secrets`에서 `true`로 바꿔 `master`에 병합합니다(운영은 2026-10-27에 모두 `true`). 내부 호출 토큰은 `opsDeploymentInternal.enabled`를 `true`로 바꿉니다. 예를 들어 헬스체크와 내부 호출만 켤 때는 다음과 같습니다.

   ```yaml
   secrets:
     auth:
       healthCheckToken: true
     ops:
       healthCheckToken: true
   opsDeploymentInternal:
     enabled: true
   ```

3. Argo CD(`gscode-platform-apps`)가 반영하면 ExternalSecret이 Secret을 만들고, Deployment가 바뀐 경우(`ops-env`를 처음 만들 때) pod가 새로 뜹니다. 이미 있던 `auth-env`에 키를 더하거나 값을 바꿨을 때는 10-3의 4번처럼 Secret 동기화 뒤 앱을 다시 시작해야 새 값을 씁니다.

   ```sh
   kubectl -n gscode get externalsecret auth-env ops-env gscode-ops-deployment-internal-v1   # STATUS가 SecretSynced
   kubectl -n gscode rollout restart deploy/auth deploy/ops-backend deploy/deployment-backend
   ```

- 토큰을 바꿀 때는 새로 발급한 파일로 SSM(`--overwrite`)과 Prometheus 서버 파일을 함께 바꾸고 앱을 다시 시작합니다. 검증하는 쪽과 부르는 쪽 적용 시점이 다르면 그사이 401이 날 수 있습니다(ADR 0021).
- 키를 끄면 ExternalSecret에서 빠지고, 운영 관리 값을 모두 끄면 `ops-env`와 `ops-backend`의 `envFrom`이 함께 사라집니다.

### 10-6. 개발 규칙 업로드

개발 규칙은 master에 병합될 때 GitLab CI `upload-rules`가 가이드 버킷(Terraform `s3_buckets`의 `guides`, 차트 값 `global.aws.guidesBucket`)의 `rules/`에 올립니다([ADR 0040](../02-architecture/adr/0040-rules-from-git-separate-from-jenkins.md)). 올리기 전에는 배포 플랫폼의 `get_rules`·`get_rule`이 503 `ERR-RULE-06`(개발 규칙이 아직 준비되지 않음)으로 답합니다([API 명세](../02-architecture/api-spec.md#개발-규칙-조회-구현-계약-s15p31a406-170)). 배포는 규칙과 상관없이 동작합니다.

> **상태**: 운영은 2026-10-27에 이전 방식의 첫 묶음 `policy-v1.0`(`current.json`, `policies/`)을 발행했습니다(S15P31A406-280). `rules/`로 바꾼 뒤(S15P31A406-436·437) 이전 객체는 사람이 지웁니다. 2026-11-03 아래 1·2를 마쳤습니다(S15P31A406-450).

1. Terraform을 적용해 CI 계정(`gscode-platform-ci`)에 `rules/` 쓰기 권한(`rules-upload`)을 줍니다(4단계와 같은 승인 절차).
2. GitLab CI/CD 변수에 `RULES_BUCKET`(가이드 버킷 이름, 보호)을 넣습니다. AWS 키는 release와 같은 `AWS_ACCESS_KEY_ID`·`AWS_SECRET_ACCESS_KEY`를 씁니다.

   ```sh
   terraform -chdir=infra/terraform/platform output -json s3_buckets   # guides 값을 RULES_BUCKET에 넣습니다
   ```

3. master 파이프라인의 `upload-rules`가 성공하면 운영 관리 「개발 규칙」에 올린 커밋이 보이고, AI 도구의 `get_rules({"projectType":"frontend"})`가 규칙 목록을 돌려줍니다. `development-guardrail/policies/`·`common/rules`·업로드 도구가 바뀐 반영에서만 돌므로, 다시 올리려면 master에서 파이프라인을 수동으로 실행합니다(Build → Pipelines → Run pipeline).

### 10-7. 로그 수집기(Fluent Bit) 켜기

노드마다 Fluent Bit가 컨테이너 로그를 읽어 SSAFY EC2의 Loki로 보냅니다([ADR 0030](../02-architecture/adr/0030-fluent-bit-log-collector.md), S15P31A406-227). 7단계 `bootstrap.sh`가 Argo CD Application `gscode-log-collector`를 등록하고, 설정(`infra/k8s/eks/log-collector`)은 `master`에 병합되면 반영됩니다.

> **상태**: 아직 운영에 켜지 않았습니다. 아래 1~3을 하면 켜집니다.

| 경로(`/gscode/prod/` 아래) | Secret `logging/loki-push`의 키 | 값 |
| --- | --- | --- |
| `ops/loki-url` (10-5에서 등록) | `LOKI_HOST` (주소에서 호스트만 꺼냄) | `https://<tls_domain>:3100` |
| `monitoring/loki-push-password` | `LOKI_PASSWORD` | 전송 계정 `gscode-log-collector`의 비밀번호. 라즈베리파이 Ansible vault의 `vault_monitoring_push_password`와 같은 값 |

1. 전송 비밀번호를 SecureString으로 등록합니다. 값은 화면·셸 기록에 남기지 않습니다.

   ```sh
   read -rsp '값: ' V; echo; MSYS_NO_PATHCONV=1 aws ssm put-parameter --profile gscode      --type SecureString --name /gscode/prod/monitoring/loki-push-password --value "$V" --query Version --output text; unset V
   ```

2. 이 기능의 MR이 `master`에 병합된 뒤 `bootstrap.sh`를 다시 실행합니다(7단계, 팀원 확인 뒤). `--yes` 없이 먼저 실행해 「로그 수집기」 줄을 확인합니다.
3. 확인합니다.

   ```sh
   kubectl -n argocd get application gscode-log-collector          # Synced, Healthy
   kubectl -n logging get externalsecret loki-push                  # SecretSynced
   kubectl -n logging get ds fluent-bit                              # DESIRED = READY = 노드 수
   kubectl -n logging logs ds/fluent-bit | grep -iE 'error|401|403' # 전송 오류가 없어야 함
   ```

   Loki에서 조회 계정으로 플랫폼 앱 로그가 들어오는지 봅니다(서버 주소는 `ops/loki-url`과 같음).

   ```sh
   curl -s -u gscode-ops -G https://<tls_domain>:3100/loki/api/v1/query_range      --data-urlencode 'query={namespace="gscode",app="auth"}' --data-urlencode limit=5
   ```

   `kubectl -n gscode rollout restart deploy/auth` 뒤에도 재시작 전 로그가 조회되면 됩니다. 사용자 앱은 `{app_id="<프로젝트 ID>",level="error"}`로 봅니다.

- 라벨: 사용자 앱은 `job`·`app_id`·`source`·`level`, 그 밖은 `job`·`namespace`·`app`·`level`. `pod`·`container`·`node`·`image_digest`는 구조화 메타데이터입니다. 운영 관리 오류 조회(OPS-04)는 환경을 `image_digest`로 고릅니다.
- 시스템 네임스페이스(`kube-system`, `argocd`, 게이트웨이 등)는 오류·경고만 보냅니다. 헬스체크·지표 수집 요청 줄은 버립니다.
- Loki가 멈추면 노드의 `/var/fluent-bit/state`에 1GB까지 쌓아 두고 다시 보냅니다. 7일 넘은 로그는 Loki가 거절합니다.
- 비밀번호를 바꾸면 SSM 값을 바꾸고, ExternalSecret 동기화(1시간마다, 바로 하려면 `kubectl -n logging annotate externalsecret loki-push force-sync=$(date +%s) --overwrite`) 뒤 `kubectl -n logging rollout restart ds/fluent-bit`로 다시 띄웁니다.
- 끄려면 Argo CD에서 `gscode-log-collector` Application을 지웁니다(`bootstrap.sh`를 다시 실행하면 또 만듭니다).

### 10-8. 지표 수집기(Prometheus Agent) 켜기

클러스터 안의 Prometheus Agent(pod 하나)가 노드 kubelet(cAdvisor)과 kube-state-metrics를 30초마다 읽어 SSAFY EC2의 Prometheus로 remote_write합니다([ADR 0032](../02-architecture/adr/0032-eks-metrics-prometheus-agent-remote-write.md), S15P31A406-309). 7단계 `bootstrap.sh`가 Argo CD Application `gscode-metrics-collector`를 등록하고, 설정(`infra/k8s/eks/metrics-collector`)은 `master`에 병합되면 반영됩니다. 보는 곳은 SSAFY EC2 Grafana의 「EKS 인프라」 대시보드입니다.

> **상태**: 아직 운영에 켜지 않았습니다. 아래 1~5를 순서대로 하면 켜집니다. EC2 Prometheus가 받을 준비(3)를 마치기 전에 수집기가 뜨면 401로 계속 다시 보내기만 하고 지표는 남지 않습니다(2시간 넘은 것은 버림).

| 경로(`/gscode/prod/` 아래) | 수집기 설정(Secret `monitoring/metrics-agent-config`)에서 | 값 |
| --- | --- | --- |
| `ops/prometheus-url` (10-5에서 등록) | remote_write 주소(`<값>/api/v1/write`) | `https://<tls_domain>:9090` |
| `monitoring/metrics-push-password` | 전송 계정 `gscode-metrics-collector`의 비밀번호(`password` 키) | 라즈베리파이 Ansible vault의 `vault_monitoring_metrics_push_password`와 같은 값 |

1. 전송 비밀번호를 하나 만들어(`openssl rand -hex 24`, 다른 모니터링 비밀번호와 다른 값) SecureString으로 등록합니다. 값은 화면·셸 기록에 남기지 않습니다.

   ```sh
   read -rsp '값: ' V; echo; MSYS_NO_PATHCONV=1 aws ssm put-parameter --profile gscode      --type SecureString --name /gscode/prod/monitoring/metrics-push-password --value "$V" --query Version --output text; unset V
   ```

2. 같은 값을 Ansible vault(`inventory/group_vars/monitoring/vault.yml`)의 `vault_monitoring_metrics_push_password`에 넣습니다(`ansible-vault edit`). 이 키가 없으면 플레이북이 멈춥니다.
3. 팀원 확인을 받은 뒤 `monitoring.yml`을 실행합니다(`--check --diff`로 먼저 봄). Prometheus가 remote_write 수신을 켜고 다시 뜨며, proxy에 지표 전송 계정이 생기고, Grafana에 대시보드 세 개(EKS 인프라·앱 지표·로그)가 들어갑니다. 마지막 확인 단계가 지표 전송 계정으로만 `POST /api/v1/write`가 되는지 봅니다. 방화벽은 그대로(EKS NAT IP가 이미 `monitoring_allowed_cidrs`에 있음)입니다.
4. 이 기능의 MR이 `master`에 병합된 뒤 `bootstrap.sh`를 다시 실행합니다(7단계, 팀원 확인 뒤). `--yes` 없이 먼저 실행해 「지표 수집기」 줄을 확인합니다.
5. 확인합니다.

   ```sh
   kubectl -n argocd get application gscode-metrics-collector              # Synced, Healthy
   kubectl -n monitoring get externalsecret metrics-agent-config            # SecretSynced
   kubectl -n monitoring get deploy metrics-agent kube-state-metrics        # 둘 다 1/1
   kubectl -n monitoring logs deploy/metrics-agent -c prometheus-server | grep -iE 'error|401|x509'   # 전송·수집 오류가 없어야 함
   ```

   EC2 Prometheus에서 조회 계정으로 노드 수와 수집 대상 상태를 봅니다(서버 주소는 `ops/prometheus-url`과 같음).

   ```sh
   curl -s -u gscode-ops -G https://<tls_domain>:9090/api/v1/query --data-urlencode 'query=up{cluster="gscode-eks"}'
   ```

   job `kubernetes-cadvisor`·`kubernetes-kubelet`(노드 수만큼), `kube-state-metrics`, `metrics-agent`가 모두 1이면 됩니다. Grafana 「EKS 인프라」에서 노드 수, 노드 그룹(`platform`·`service`)별 실행 중 pod 수, 노드별 CPU·메모리가 보이는지 봅니다. 노드 그룹 칸이 비면 `kube_node_labels{cluster="gscode-eks"}`에 `nodegroup` 라벨이 있는지 봅니다.

- 하루 뒤 「EKS 인프라」의 「최근 하루 전송량」으로 NAT 전송량을 재서 [예산](../04-team/budget.md)을 고칩니다.
- kubelet 수집이 0이고 로그에 `x509` 오류가 나오면 kubelet 서빙 인증서 문제입니다. 원인을 확인한 뒤 ADR 0032의 「영향」대로 대응합니다. 시간 초과면 노드 보안 그룹이 pod에서 다른 노드의 10250을 막는지 봅니다.
- 비밀번호를 바꾸면 SSM 값과 vault를 함께 바꾸고 `monitoring.yml`을 실행한 뒤, ExternalSecret 동기화(1시간마다, 바로 하려면 `kubectl -n monitoring annotate externalsecret metrics-agent-config force-sync=$(date +%s) --overwrite`)를 기다립니다. 설정 Secret이 바뀌면 sidecar가 Prometheus에 다시 읽게 하므로 pod를 다시 띄우지 않아도 됩니다.
- 끄려면 Argo CD에서 `gscode-metrics-collector` Application을 지웁니다(`bootstrap.sh`를 다시 실행하면 또 만듭니다).

### 10-9. 앱 환경 변수 켜기 (S15P31A406-115)

현업자가 포털에 등록한 앱 환경 변수·비밀정보를 Parameter Store(`/gscode-apps/prod/<프로젝트 ID>/<이름>`, 플랫폼 비밀값 `/gscode/prod/*`와 나눈 경로)에 두고, 앱 차트의 ExternalSecret이 실행할 때 Secret으로 넣습니다([ADR 0034](../02-architecture/adr/0034-app-env-parameter-store-external-secrets.md)). 값은 배포 플랫폼이 쓰므로 사람이 등록할 값은 없습니다. 아래 **순서를 지킵니다.** 앞 단계 없이 차트가 먼저 반영되면 앱 Namespace의 ExternalSecret이 저장소를 찾지 못해 release가 Degraded가 됩니다.

1. **Terraform**: `infra/terraform/platform`에서 `terraform plan`으로 바뀌는 것을 확인하고 apply합니다. 더해지는 것은 ① 앱 전용 역할 `gscode-app-env-reader`(`/gscode-apps/prod/*` 읽기), ② 배포 플랫폼 역할(가이드 버킷 역할)의 `app-env-write` 정책(`/gscode-apps/prod/*` 쓰기·지우기, 복호화 없음), ③ 출력 `app_env_prefix`·`app_env_reader_role_arn`입니다. External Secrets 역할(`/gscode/prod/*` 읽기)은 바뀌지 않으며 앱 경로와 겹치지 않습니다. plan에 기존 자원의 변경·삭제가 있으면 멈추고 확인합니다.
2. **bootstrap.sh 다시 실행**: `bash infra/k8s/eks/bootstrap.sh --context <운영 컨텍스트>`로 바꿀 내용을 본 뒤 `--yes`로 실행합니다. ClusterSecretStore `gscode-parameter-store`에 플랫폼 Namespace 조건(`gscode`, `argocd`, `logging`, `monitoring`)이 붙고, 앱용 `gscode-app-parameter-store`가 생기며, 루트 Application(`gscode-bootstrap`)에 `env.appEnv`(`keyPrefix: /gscode-apps/prod`)가, platform-apps Application에 파라미터 `global.appEnvSsmPrefix`가 들어갑니다. 실행 뒤 플랫폼 ExternalSecret이 그대로 `SecretSynced`인지 확인합니다(`kubectl get externalsecret -A`).
3. **배포 정의 저장소 차트 병합**: gscode-deploy-manifests의 앱 차트 MR(ExternalSecret·`envFrom`)을 `master`에 병합합니다. 환경 변수가 없는 앱은 바뀌지 않습니다.
4. **플랫폼 MR 병합**: 배포 백엔드(ENV API)와 platform-apps 차트(`APP_ENV_SSM_PREFIX=/gscode-apps/prod`)가 릴리스됩니다. 이때부터 포털 「환경 변수」를 쓸 수 있습니다.
5. **확인**: 시험용 `fullstack` 앱에 일반 값 하나를 등록하고 ① `aws ssm get-parameters-by-path --path /gscode-apps/prod/<ID>`에 String으로 있는지, ② 배포 정의의 release `values.yaml`에 `envKeys`·`envVersion`만 있는지, ③ `kubectl -n app-<ID> get externalsecret`이 `SecretSynced`이고 pod가 다시 떴는지, ④ 앱 Namespace에서 플랫폼 경로를 가리키는 ExternalSecret을 시험으로 만들면 거절되는지(저장소 조건) 봅니다. 확인한 뒤 시험 값을 지웁니다.

### 10-10. 앱 전용 DB 인프라 켜기 (S15P31A406-341)

앱 전용 DB([ADR 0035](../02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md))를 쓰기 전에 RDS와 IAM을 한 번 준비합니다. **RDS를 한 번 재부팅**해야 하고(몇 분, 그동안 로그인·배포·운영 관리가 DB에 접속하지 못함), 재부팅 시각은 사람이 정합니다. 앱 DB를 만드는 배포 플랫폼 기능(ADR 0035 작업 3)보다 먼저 합니다.

| 자원 | 바뀌는 것 | 적용 시점 |
| --- | --- | --- |
| 파라미터 그룹 `gscode-postgres16` | 새로 만들고 인스턴스에 붙임(지금은 `default.postgres16`). 값은 아래 표 | 붙이기는 바로, **값은 재부팅 뒤** |
| RDS IAM 인증 | `iam_database_authentication_enabled = true`. 비밀번호 계정(`gscode_admin`, `gscode_app`)은 그대로 로그인됨 | `-var db_apply_immediately=true`면 바로(재부팅 없음), 아니면 다음 유지 관리 시간(토 04:10 UTC) |
| RDS 로그 | CloudWatch Logs로 내보내지 않음(2026-10-29 결정). RDS가 인스턴스에 사흘 보관하고, 느린 쿼리는 `pg_stat_statements`로 봄(ADR 0035 14절) | — |
| IAM 역할 `gscode-app-db-connect` | 앱 pod 공용 역할. Pod Identity 세션 태그로 `dbuser:<리소스 ID>/<Namespace>.<ServiceAccount>`에만 `rds-db:connect`(Namespace `app-*`, ServiceAccount `prod-rw`·`prod-admin`·`dev-rw`·`dev-admin`) | 바로 |
| 배포 플랫폼 역할(`gscode-s3-guides-…`) 인라인 정책 `app-db` | 목적 태그(`gscode:purpose=app-db`)가 붙은 Pod Identity 연결 만들기·보기·지우기, 공용 역할 `iam:PassRole`(EKS Pod Identity에만), `rds-db:connect`(`app-*`, `gscode_app_provisioner`), `cloudwatch:GetMetricStatistics`, 운영 관리 버킷 `backup/*/db/*` 읽기·쓰기, 중단 백업 `stopped/*` 읽기, 최종 삭제용 `backup/*`·`stopped/*` 버전 목록(접두사 조건)·삭제, 앱 ECR 저장소(`apps/*`) 이미지 보호 태그·저장소 삭제 | 바로 |
| 운영 관리 역할(`gscode-s3-ops-…`) 인라인 정책 `app-db-backup` | `rds-db:connect`(`app-*.prod-admin`·`app-*.dev-admin`, 중단 백업용), 복구 뒤 중단 백업 `stopped/*` 버전 목록·삭제 | 바로 |
| SNS 주제 `gscode-ops-alerts`, 경보 3개 | `gscode-rds-free-storage-warning`(남은 공간 10GiB 아래), `-critical`(5GiB 아래), `gscode-rds-connections-high`(연결 150 초과). 5분 단위, 알람·회복 모두 이메일 | 바로 |

파라미터 그룹 값입니다. 앱 계정별 값(pgaudit 범위, 느린 쿼리, 임시 파일, 문장 시간)은 배포 플랫폼이 DB 제공 계정으로 `ALTER ROLE … SET`을 걸고, 아래 값은 역할에 아무것도 걸지 않았을 때의 기본값입니다.

| 파라미터 | 값 | 종류 | 이유 |
| --- | --- | --- | --- |
| `shared_preload_libraries` | `pg_stat_statements,pg_tle,pgaudit` | 정적(재부팅) | 기본값 두 개에 `pgaudit`만 더함. pgvector(`vector`)는 미리 읽을 필요가 없어 영향 없음(RAG만 `CREATE EXTENSION vector`) |
| `pgaudit.log` | `none` | 동적 | 전체는 남기지 않고 앱 계정에만 역할별로 켬(관리 계정 `ddl,write,role`, 제한 계정 `ddl,role`) |
| `pgaudit.log_parameter` | `0` | 동적 | 감사 로그에 바인드 값(개인정보)을 남기지 않음 |
| `pgaudit.role` | `rds_pgaudit` | 동적 | RDS가 정한 객체 감사 역할 이름. 역할은 아래 2에서 만듦 |
| `log_parameter_max_length`, `log_parameter_max_length_on_error` | `0` | 동적 | 느린 쿼리·오류 로그에 바인드 값을 남기지 않음 |
| `log_min_duration_statement` | `1000`(1초) | 동적 | 역할별로 걸지 못할 때의 기본값. 플랫폼 계정의 느린 쿼리도 남음 |
| `temp_file_limit` | `1048576`(1GB) | 동적 | 역할별로 걸지 못할 때의 기본값. 정렬·해시 임시 파일이 디스크를 채우지 않게 함 |

저장공간 자동 확장(`max_allocated_storage`)은 켜지 않습니다(ADR 0035 13절).

1. **경보 받을 주소**: `terraform.tfvars`에 `alarm_emails = ["<받을 주소>"]`를 더합니다. 개인 주소라 커밋하지 않습니다.
2. **객체 감사 역할**(마스터 계정, 한 번): [RDS 접속](../../../infra/terraform/README.md#5-rds-접속)처럼 임시 psql pod에서 `gscode_admin`으로 접속해 `CREATE ROLE rds_pgaudit;`를 실행합니다. 이미 있으면 건너뜁니다(`SELECT 1 FROM pg_roles WHERE rolname = 'rds_pgaudit'`).
3. **plan**: 운영 Terraform은 EKS 애드온·노드 그룹 드리프트가 있어 전체 apply를 하지 않습니다. 아래 대상만 봅니다.

   ```sh
   cd infra/terraform/platform
   TARGETS="-target=aws_db_parameter_group.main -target=aws_db_instance.main \
     -target=aws_iam_role.app_db_connect -target=aws_iam_role_policy.app_db_connect \
     -target=aws_iam_role_policy.platform_app_db -target=aws_iam_role_policy.ops_app_db_backup \
     -target=aws_sns_topic.ops_alerts -target=aws_sns_topic_subscription.ops_alerts_email \
     -target=aws_cloudwatch_metric_alarm.rds_free_storage -target=aws_cloudwatch_metric_alarm.rds_connections"
   terraform plan $TARGETS -var db_apply_immediately=true -out app-db.tfplan
   ```

   기대: 만드는 것 9개 + 이메일 수만큼 구독, 바꾸는 것은 `aws_db_instance.main` 하나(`parameter_group_name` `default.postgres16` → `gscode-postgres16`, `iam_database_authentication_enabled` `false` → `true`)뿐입니다. 다른 자원(EKS, VPC, 노드 그룹)의 변경이나 RDS의 다른 값(엔진 버전, 크기, 인스턴스 클래스)이 보이면 멈추고 확인합니다. 먼저 `aws rds describe-db-instances --db-instance-identifier gscode --query 'DBInstances[0].PendingModifiedValues'`가 비어 있는지 봅니다. 비어 있지 않으면 바로 적용할 때 그 변경도 함께 적용됩니다.
4. **apply**(팀원 확인 뒤): `terraform apply app-db.tfplan`. 재부팅 없이 끝납니다. 확인합니다.

   ```sh
   aws rds describe-db-instances --db-instance-identifier gscode \
     --query 'DBInstances[0].{pg:DBParameterGroups,iam:IAMDatabaseAuthenticationEnabled,logs:EnabledCloudwatchLogsExports}'
   # pg: gscode-postgres16 / pending-reboot, iam: true, logs: ["postgresql"]
   ```

   `db_apply_immediately`는 이번 apply에만 넘깁니다. 다음 plan에서 `apply_immediately`가 `true` → `false`로 보이는 것은 Terraform state 값이라 RDS를 바꾸지 않습니다.

   SNS가 보낸 확인 메일(「AWS Notification - Subscription Confirmation」)에서 「Confirm subscription」을 누릅니다. 누르기 전에는 경보가 가지 않습니다.
5. **재부팅**(정한 시각): 플랫폼 앱은 연결 풀이 다시 접속하므로 따로 재시작하지 않습니다.

   ```sh
   aws rds reboot-db-instance --db-instance-identifier gscode
   aws rds wait db-instance-available --db-instance-identifier gscode
   aws rds describe-db-instances --db-instance-identifier gscode --query 'DBInstances[0].DBParameterGroups'   # in-sync
   ```

6. **값 확인**: 마스터 계정으로 접속해 봅니다.

   ```sql
   SHOW shared_preload_libraries;      -- pg_stat_statements,pg_tle,pgaudit
   SHOW pgaudit.log;                   -- none
   SHOW pgaudit.log_parameter;         -- off
   SHOW log_parameter_max_length;      -- 0
   SHOW log_min_duration_statement;    -- 1s
   SHOW temp_file_limit;               -- 1GB
   SHOW max_connections;               -- 약 190(ADR 0035 7절의 연결 수 계산 기준)
   SELECT name, default_version FROM pg_available_extensions WHERE name IN ('pgaudit', 'vector');   -- 두 줄
   ```

   원본 로그는 RDS 콘솔(로그 및 이벤트)이나 `aws rds describe-db-log-files --db-instance-identifier gscode`로 봅니다(CloudWatch로 내보내지 않음).
7. **IAM 인증 확인**: 시험용 역할을 만들어 토큰으로 로그인한 뒤 지웁니다. 토큰은 내 PC에서 만들고(`cli-user` 권한, 15분 유효) 임시 pod에 넘깁니다.

   ```sql
   -- 마스터 계정
   CREATE ROLE iam_check LOGIN;
   GRANT rds_iam TO iam_check;
   ```

   ```sh
   TOKEN=$(aws rds generate-db-auth-token --hostname <rds_endpoint> --port 5432 --username iam_check --region us-east-2)
   kubectl -n gscode run iam-check --rm -i --restart=Never --image=postgres:16-alpine --env="PGPASSWORD=$TOKEN" \
     --overrides='{"spec":{"nodeSelector":{"gscode.kr/zone":"platform"}}}' -- \
     psql "host=<rds_endpoint> dbname=postgres user=iam_check sslmode=require" -c 'SELECT current_user'
   # current_user = iam_check 이면 성공. 끝나면 마스터 계정으로 DROP ROLE iam_check;
   ```

   `PAM authentication failed`가 나오면 IAM 인증이 아직 꺼져 있거나(4의 `iam`), 토큰이 15분을 넘었거나, `sslmode`가 빠진 것입니다.
8. **DB 안 준비**(마스터 계정, 한 번): DB 제공 계정 `gscode_app_provisioner`(IAM 토큰 로그인, `rds_iam`을 `WITH ADMIN OPTION`으로 가짐), 플랫폼 DB·기본 DB의 PUBLIC `CONNECT` 회수, 역할별 설정 권한(`GRANT SET ON PARAMETER temp_file_limit, log_min_duration_statement, pgaudit.log`)은 [DB 변경 이력](../02-architecture/db-changes/README.md)의 앱 DB 버전 문서(S15P31A406-342)대로 `db-init.sh --seed`로 적용합니다. 적용 뒤 역할별 설정 권한을 확인합니다.

   ```sql
   SELECT p, has_parameter_privilege('gscode_app_provisioner', p, 'SET')
     FROM unnest(ARRAY['temp_file_limit', 'log_min_duration_statement', 'pgaudit.log']) AS p;   -- 모두 t
   ```

   `GRANT SET ON PARAMETER`가 권한 오류로 실패하면(RDS 마스터는 진짜 superuser가 아님) 역할별 값 없이 파라미터 그룹 기본값(임시 파일 1GB, 느린 쿼리 1초)으로 운영합니다. 이때 앱 계정 pgaudit은 역할별로 켤 수 없으므로 파라미터 그룹 `pgaudit.log`를 `ddl,role`로 바꿔 모든 계정의 DDL·권한 변경을 남깁니다(동적 파라미터라 재부팅 없음). 관리 계정의 데이터 쓰기(`write`) 감사는 빠지고 플랫폼 SQL 콘솔 기록(`app_sql_audit`)이 맡습니다. 결과를 ADR 0035 미결 사항에 적습니다.
9. **경보 확인**: 시험으로 알람 상태를 바꿔 메일이 오는지 봅니다. 다음 평가(5분)에 실제 상태(OK)로 돌아오며 회복 메일도 옵니다.

   ```sh
   aws cloudwatch set-alarm-state --alarm-name gscode-rds-connections-high --state-value ALARM --state-reason "알림 경로 시험"
   ```

10. **배포 플랫폼 앱 DB 기능 켜기**(S15P31A406-387): 플랫폼 앱 차트의 `appDb.enabled: true`가 `APP_DB_ENABLED=true`이고, 나머지 `APP_DB_*` 값은 차트와 `bootstrap.sh`가 넣습니다(값 목록은 [ADR 0035 15절](../02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md#15-앱-db-제공-모듈-작업-3-s15p31a406-343) 「운영 설정」). 위 1~9를 마친 뒤 다음 순서로 합니다.
    1. **Terraform**: 새로 적용할 것이 없습니다. `terraform output -raw app_db_connect_role_arn`이 나오는지만 확인합니다(1~4에서 적용).
    2. **bootstrap 다시 실행**(develop 병합 뒤, master 릴리스 전): 이 변경이 들어간 develop을 받아 `infra/k8s/eks/bootstrap.sh`를 실행해 내용을 확인하고 `--yes`로 다시 실행합니다. Argo CD는 그대로 master 차트를 읽으므로, 지금 master 차트는 새 값(`appDb.*`)을 쓰지 않고 크기 확인 이미지 파일도 아직 없어 운영이 바뀌지 않습니다. `gscode-platform-apps`에 `appDb.eksCluster`·`appDb.connectRoleArn`이, 루트 Application `gscode-bootstrap`에 크기 확인 명령과 값 파일(`../platform/size-guard.yaml`)이 들어갑니다. 차트가 켜진 채 이 값이 없으면 `gscode-platform-apps`가 `appDb.connectRoleArn이 필요합니다`로 동기화에 실패하므로 릴리스보다 먼저 합니다.
    3. **릴리스**: develop → master 병합. master 파이프라인의 `deploy-platform`이 `platform/values.yaml` 태그와 함께 `platform/size-guard.yaml`을 커밋합니다(CI/CD 변수 `ECR_REGISTRY` 필요). 이번 릴리스에서 새로 올린 이미지가 하나도 없으면 이 job이 건너뛰므로, 다음 플랫폼 이미지 릴리스 때 파일이 생기고 그때까지는 크기 확인 단계 없이 Flyway만 돕니다.
    4. **데이터 소스 표시 이름(S15P31A406-353, 운영 DB 한 번)**: 운영 DB에 마스터 계정으로 접속해 바꿀 행을 확인하고 바꿉니다. 시드(`prod-seed.sql`)는 이미 있는 행을 고치지 않습니다.

       ```sql
       SELECT data_source_id, display_name, description
         FROM data_source
        WHERE target = 'SHARED_RDBMS' AND key IS NULL AND permission = '{PRIVATE_APP_TABLE}';

       UPDATE data_source
          SET display_name = '앱 전용 DB',
              description  = '플랫폼 PostgreSQL에 앱마다 따로 만드는 DB(확인용 배포는 테스트 DB, 공개 승인 뒤에는 공개 DB, ADR 0035)'
        WHERE target = 'SHARED_RDBMS' AND key IS NULL AND permission = '{PRIVATE_APP_TABLE}';
       ```

    5. **확인**: `kubectl -n gscode exec deploy/deployment-backend -- env | grep ^APP_DB_`에 `APP_DB_ENABLED=true`와 값 8개가 보이고, `kubectl -n argocd get application gscode-bootstrap -o jsonpath='{.spec.source.helm.valueFiles}'`에 `../platform/size-guard.yaml`이 있습니다. 앱 DB를 켠 확인용 배포 하나로 단계 `App Database`가 끝나고, 마이그레이션 Job `<release>-migrate`에 `size-guard` 컨테이너가 성공했는지 봅니다.

    끄기: `appDb.enabled: false`로 바꿔 릴리스합니다(앱 DB를 쓰는 확인용 배포는 ERR-ADB-11). 크기 확인 단계만 끄려면 배포 정의 저장소의 `platform/size-guard.yaml`을 지웁니다(다음 플랫폼 릴리스가 다시 만듦).

되돌리기: IAM 인증은 `false`로 바꾸면 재부팅 없이 꺼집니다(앱 DB 계정은 접속하지 못하게 됨). 파라미터 그룹을 `default.postgres16`으로 되돌리면 다시 재부팅해야 합니다. 경보·역할·정책은 지워도 플랫폼 앱에 영향이 없습니다.

### 10-11. 공용 데이터 DB 켜기 (S15P31A406-433)

> 운영 상태(2026-11-04, S15P31A406-507): 1~4를 마쳤습니다. 1~3은 마스터 계정 SQL로 `gscode_data`·`gscode_data_owner`를 만들고, 앱 테스트용 예시 테이블 `refinery_unit_daily`(644행)·`crude_import_monthly`(72행)·`station_master`(40행, 모두 지어낸 값)를 만들어 운영 관리 데이터 소스(공용 PostgreSQL · 읽기 · JSON Schema)로 등록했습니다. 4는 배포 정의 저장소 !17(차트 `sharedData`) 병합 뒤 `appDb.sharedDataDatabase`를 `gscode_data`로 켰습니다. 테스트 앱의 공개 승인으로 공개 pod가 실제로 읽는지 확인하는 일이 남았습니다.

회사 데이터를 두는 읽기 전용 공용 데이터 DB([ADR 0041](../02-architecture/adr/0041-shared-data-database.md))를 운영 RDS에 한 번 만듭니다. 10-10(IAM 인증·DB 제공 계정)이 먼저 있어야 합니다. 재부팅·Terraform 변경은 없습니다.

1. [RDS 접속](../../../infra/terraform/README.md#5-rds-접속)처럼 임시 psql pod에서 마스터 계정(`gscode_admin`)으로 기본 DB `postgres`에 접속해 ADR 0041 1절 「운영 계정 SQL」을 실행합니다. 앞 묶음은 `postgres`에서, 뒤 묶음은 `\c gscode_data`로 옮긴 뒤 실행합니다.
2. 확인합니다.

   ```sql
   SELECT datname, pg_get_userbyid(datdba) FROM pg_database WHERE datname = 'gscode_data';   -- gscode_data_owner
   SELECT has_database_privilege('gscode_app_provisioner', 'gscode_data', 'CONNECT WITH GRANT OPTION');   -- t
   -- gscode_data에서: 기본 권한이 SELECT만인지(r*)
   SELECT defaclacl FROM pg_default_acl WHERE defaclrole = 'gscode_data_owner'::regrole;   -- {gscode_app_provisioner=r*/gscode_data_owner}
   ```

3. 회사 데이터 테이블은 마스터 계정으로 `SET ROLE gscode_data_owner;` 한 뒤 `public`에 만들고 채웁니다. 소유 역할로 만들어야 DB 제공 계정이 기본 권한(`SELECT`)을 받습니다. 앱은 읽기만 하므로 데이터를 고치는 것도 이 방법뿐입니다. 다른 역할로 만든 테이블은 `ALTER TABLE … OWNER TO gscode_data_owner`로 넘깁니다. GS칼텍스 제공 데이터는 저장소에 올리지 않습니다.
4. 배포 정의 저장소 차트가 `sharedData`를 그리는지(ADR 0041 4절) 확인한 뒤, platform-apps 차트 값 `appDb.sharedDataDatabase`를 `gscode_data`로 넣어 배포 백엔드를 다시 배포합니다. 로그에 `앱 DB 기능을 켭니다. … sharedData=gscode_data`와 `공용 데이터 권한 정리를 시작합니다.`가 나오면 켜진 것입니다.

끄려면 `appDb.sharedDataDatabase`를 비우고 다시 배포합니다. 끄면 주기 정리도 멈추므로 이미 준 권한은 그대로 남습니다. 함께 거두려면 끄기 전에 그 앱들의 공용 데이터 데이터 소스를 빼거나, 공용 데이터 DB에서 `REVOKE`로 직접 거둡니다.

### 10-12. 공개 승인 이미지 태그 소급 적용 (S15P31A406-445)

> 운영 상태(2026-11-03): 1~3을 마쳤습니다. 릴리스(!379) 뒤 소급 적용을 실행했을 때 승인 요청 12건 모두 이미 태그가 있었습니다(새 배포 플랫폼의 재시도가 먼저 붙임).

배포 플랫폼은 공개 승인한 ECR 산출물에 `release-{공개 요청 ID}` 태그를 붙입니다([ADR 0014](../02-architecture/adr/0014-gitops-deploy-repo-argocd.md) 흐름 5). 앱 저장소의 ECR 수명 주기 정책([`ecr.tf`](../../../infra/terraform/platform/ecr.tf), 최근 30개 보관)은 이 태그가 붙은 이미지를 지우지 않으므로, 확인용 배포가 30번을 넘어도 롤백(DEP-12·13)할 버전이 남습니다. 이 기능 전에 승인한 요청에는 태그가 없으므로 한 번 소급해 붙입니다.

1. **권한**: 배포 플랫폼 역할(`module.s3_pod_identity["guides"]`)의 정책 `app-db`에 앱 저장소(`apps/*`)의 `ecr:BatchGetImage`·`ecr:PutImage`가 있어야 합니다([`app-db.tf`](../../../infra/terraform/platform/app-db.tf)의 `ProtectAndDeleteAppImages`). 운영에 이미 있는지 먼저 봅니다. 없으면 그 정책만 적용합니다.

   ```sh
   terraform -chdir=infra/terraform/platform plan -target=aws_iam_role_policy.platform_app_db    # 바뀔 내용이 없으면 적용하지 않음
   terraform -chdir=infra/terraform/platform apply -target=aws_iam_role_policy.platform_app_db   # 팀원 확인 뒤
   ```

2. **릴리스**: 이 기능이 들어간 배포 플랫폼을 운영에 올립니다. 이후 승인은 커밋될 때 태그를 붙이고, 붙이지 못하면 1시간마다 최근 7일 승인 요청을 다시 확인합니다(설정은 [배포 백엔드 README](../../../deployment/backend/README.md#공개-승인-이미지-태그-s15p31a406-445)). 실패하면 배포 백엔드 로그에 `공개 승인 이미지에 태그를 붙이지 못했습니다.`가 남습니다.
3. **소급 적용**: 운영 중인 배포 플랫폼 이미지로 `gscode` Namespace에 임시 Job을 띄워, 승인된(`APPROVED`) 모든 요청에 같은 코드로 태그를 붙입니다. 먼저 미리보기로 확인하고, 팀원 확인 뒤 `--yes`로 붙입니다. 이미 붙은 태그는 건너뛰므로 다시 실행해도 됩니다. Job은 끝나면 지웁니다.

   ```sh
   bash infra/k8s/eks/release-image-tags.sh --context gscode-eks          # 미리보기(ECR·DB 읽기만)
   bash infra/k8s/eks/release-image-tags.sh --context gscode-eks --yes    # 팀원 확인 뒤
   ```

   요청마다 `publishRequestId=… tag=release-… image=… → 결과`가 한 줄씩 나오고, 끝에 합계가 나옵니다.

   | 결과 | 뜻 |
   | --- | --- |
   | 태그 붙일 예정 / 태그 붙임 | 미리보기에서 붙일 대상 / 붙였음 |
   | 이미 태그 있음 | 할 일 없음 |
   | ECR 아님, 건너뜀 | ECR digest 참조가 아닌 산출물 |
   | 이미지 없음 | 수명 주기 정책이 이미 지운 이미지입니다. 이 버전으로는 롤백할 수 없습니다 |
   | 저장소 없음 | 폐기해 저장소를 지운 앱 |
   | 실패(…) | 권한(`AccessDeniedException`) 등. 하나라도 있으면 종료 코드 1입니다. 원인을 고친 뒤 다시 실행합니다 |

4. **확인**: 앱 저장소 하나에서 태그를 봅니다. 수명 주기 정책 1번 규칙이 지키는 태그입니다.

   ```sh
   aws ecr describe-images --repository-name apps/<도메인>-<프로젝트 ID> --query 'imageDetails[].imageTags' --output text
   ```

### 10-13. Athena 테이블·오브젝트 스토리지 켜기 (S15P31A406-443)

> 운영 상태(2026-11-03): 1~4와 릴리스(!379)를 마쳤습니다(배포 정의 저장소 !16, bootstrap 재실행, 배포 백엔드 로그에서 켜짐 확인). 운영 관리에 데이터 소스 7개를 데이터 모양(JSON Schema)과 함께 등록했습니다: Athena 테이블 `gscode_data.oil_price_daily`·`opinet_price_daily`·`station_sales`, 오브젝트 스토리지 `objects/reports/2026/`의 주간 보고서 파일 4개(파일별). 5(테스트 앱 공개 승인으로 확인)가 남았습니다. 이전 버킷 `gscode-dummy-data-<계정>`·Glue DB `gscode_dummy`는 새 쪽의 파일 체크섬·행 수(372·24,328·465)를 확인한 뒤 지웠고, 관리자 작업 그룹 `gscode-dummy`는 이름을 그대로 두고 결과 위치만 `s3://gscode-athena-results-<계정>/admin/`(7일 뒤 삭제)으로 옮겼습니다(2026-11-03).

Athena 테이블·오브젝트 스토리지 데이터 소스를 공개 승인된 앱에 연결합니다([ADR 0043](../02-architecture/adr/0043-athena-s3-pod-identity-session-policy.md)). 10-10(앱 DB 기능, IAM)이 먼저 있어야 합니다. 비용은 [예산](../04-team/budget.md)의 「Athena·회사 데이터 버킷」 줄입니다.

1. **Terraform**(사람이 확인 후 적용): `terraform.tfvars`의 `alarm_emails`가 하나 이상인지 확인합니다(월 예산 알림·동작이 받음). `infra/terraform/platform`에서 `terraform plan`으로 `app-data.tf`의 자원(버킷 둘, Glue DB, 역할 `gscode-app-data`와 권한 경계, 업로드 차단 정책, 배포 플랫폼 정책 `data-lake`, Athena 월 예산과 동작, 거부 정책, 예산 실행 역할)만 추가되는지 본 뒤 `-target`으로 적용합니다. `terraform output data_lake_app_role_arn`이 나오면 됩니다.
2. **배포 정의 저장소 차트**: ADR 0043 5절(라우팅 차트의 `dataLake: true` ServiceAccount, 앱 차트의 `GSCODE_DATA_LAKE_*`)이 들어갔는지 확인합니다.
3. **bootstrap 다시 실행**: `infra/k8s/eks/bootstrap.sh`가 Terraform 출력으로 `dataLake.roleArn`·`bucket`·`resultsBucket`·`uploadBlockPolicyArn`을 platform-apps 차트에 넣습니다. 출력이 없으면 비워 두어 기능이 꺼진 채입니다. 배포 백엔드 로그에 `Athena·오브젝트 스토리지 연결을 켭니다.`와 `Athena·오브젝트 스토리지 권한 정리를 시작합니다.`가 나오면 켜진 것입니다.
4. **회사 데이터 옮기기**: `bash infra/terraform/data-lake-migrate.sh`로 할 일(복사할 파일, 만들 테이블과 새 위치)을 확인한 뒤 `--yes`로 실행합니다. 이전 버킷 `gscode-dummy-data-<계정>`의 파일과 Glue DB `gscode_dummy`의 테이블을 `gscode-data-<계정>`·`gscode_data`로 옮깁니다. 관리자 작업 그룹 `gscode-dummy`에서 `SELECT count(*) FROM gscode_data.<테이블>`로 확인하고, 운영 관리 데이터 소스 화면에 새 테이블명으로 등록합니다. 새 데이터는 Athena 테이블이면 `data/<테이블>/`, 파일이면 `objects/` 아래에 올립니다. GS칼텍스 제공 데이터는 저장소에 올리지 않습니다. 이전 버킷·DB는 새 쪽을 확인한 뒤 따로 승인을 받아 지웁니다.
5. **확인**: 테스트 앱의 공개 요청을 승인한 뒤 `aws eks describe-pod-identity-association`으로 그 앱 `prod-rw` 연결의 역할이 `gscode-app-data`이고 `disableSessionTags: true`, `policy`가 있는지 봅니다. `aws athena get-work-group --work-group gscode-app-<앱 ID>`로 작업 그룹(결과 위치, 조회 1회 100MB)이 생겼는지 봅니다. 공개 pod에서 Athena 조회가 되고, 확인용 pod에는 `GSCODE_DATA_LAKE_*`가 없어야 합니다.
6. **업로드가 막혔을 때**: 배포 플랫폼 로그 `업로드 한도를 넘어 폴더 업로드를 막습니다. folder=…`로 폴더와 이유(용량·파일 수·오늘 업로드 수)를 봅니다. 업로드 수는 다음 날 0시에 풀리고, 용량·파일 수는 그 폴더에서 필요 없는 파일과 지난 버전을 지우면 5분 안에 풀립니다. 정책 내용은 `aws iam get-policy-version`으로 볼 수 있지만 직접 고치지 않습니다(배포 플랫폼이 5분마다 덮어씀).
7. **월 예산으로 막혔을 때**: 예산 알림 메일과 함께 공용 역할 `gscode-app-data`에 `gscode-app-data-over-budget`이 붙습니다. Cost Explorer로 원인(어느 앱 작업 그룹이 많이 썼는지, CloudWatch `AWS/Athena` `ProcessedBytes`의 `WorkGroup`별)을 확인하고, 그 앱의 데이터 소스를 빼거나 하루 한도를 낮춘 뒤 Budgets 콘솔에서 동작을 되돌리거나 `aws iam detach-role-policy --role-name gscode-app-data --policy-arn <거부 정책 ARN>`으로 뗍니다.

끄려면 platform-apps 값 `dataLake.roleArn`을 비우고 다시 배포합니다. 끄면 주기 정리도 멈추므로 이미 넣은 세션 정책은 남습니다. 함께 거두려면 끄기 전에 그 앱들의 데이터 소스에서 Athena 테이블·오브젝트 스토리지를 빼 주기 정리가 앱 DB 역할로 되돌리게 합니다.

### 10-14. 거버넌스 RAG 켜기 (S15P31A406-447)

> 운영 상태(2026-11-04): 운영에서 켰습니다(S15P31A406-447). 0023·0025 적용, key 등록, 차트 `rag.enabled: true`·`secrets.deployment.ragLlmApiKey: true`·`rag.llm.model: gemma4:31b`(Ollama 클라우드). 기획서 외부 전송은 팀 결정으로 진행했습니다.
>
> 2026-11-11: Ollama 클라우드 토큰이 바닥나 판정 LLM을 OpenAI `gpt-4o-mini`로 바꿨습니다(S15P31A406-572). 주소·모델·key를 모두 SSM에 등록하고 차트 `secrets.deployment.ragLlmBaseUrl`·`ragLlmModel`을 켰습니다. `gpt-4o-mini`는 2027-01-14에 종료되므로 그 전에 아래 「판정 LLM 공급자·모델·key 바꾸기」로 모델을 바꿉니다.

배포 플랫폼이 공개 요청을 저장하기 전에 기획서를 정책 문서와 비교해 보안 검사하고, 결과를 공개 요청에 남기게 합니다([ADR 0044](../02-architecture/adr/0044-governance-rag-plan-review-local-embedding.md), [ADR 0047](../02-architecture/adr/0047-app-build-lint-trivy-and-publish-review-results.md), [ADR 0048](../02-architecture/adr/0048-governance-rag-openai-compatible-llm.md)). FAIL이어도 공개 요청은 받고 승인자가 판단합니다. 끄면 공개 요청은 검사 없이 받고, 관리자 검색(RAG-01)은 ERR-RAG-03입니다.

- **외부 전송**: 기본 판정 LLM 주소(`https://ollama.com/v1`, Ollama 클라우드)를 쓰면 기획서 내용과 정책 문서 조각이 외부 서비스로 나갑니다. 회사 데이터 반출 기준을 멘토·보안 담당과 확인하기 전에는 운영에서 켜지 않습니다(ADR 0048 「영향」).
- **판정 LLM 장애**: 켜 둔 동안 판정 LLM이 멈추거나 key가 만료되면 공개 요청이 모두 ERR-RAG-06으로 거절됩니다(ADR 0047 결정 3). 장애가 길어지면 `rag.enabled`를 `false`로 바꿔 다시 배포합니다.
- **메모리**: 켜면 임베딩 모델·토크나이저가 힙 밖에서 약 550MB를 더 씁니다. 그래서 차트는 배포 백엔드에만 힙을 768MB(`-Xmx`, 끌 때와 같은 크기)로 고정하고, 메모리 요청량을 640Mi에서 1200Mi로, 한도를 1Gi에서 1600Mi로 늘립니다(값 `rag.heap`·`rag.resources`, ADR 0044 결정 9). platform 노드에 자리가 없으면 Cluster Autoscaler가 노드를 늘리므로 비용이 늘 수 있습니다.

1. **DB 변경**: 운영 RDS에 [DB 변경 0023](../02-architecture/db-changes/0023-2026-11-03-governance-rag.md)(vector 확장, `rag_chunk`)과 [0025](../02-architecture/db-changes/0025-2026-11-04-publish-review-results.md)(`publish_request.trivy_result`·`rag_result`, S15P31A406-76)를 적용합니다. 0025는 RAG를 끈 배포 플랫폼도 공개 요청 상세를 읽을 때 조회하므로, 이 기능이 들어간 배포 플랫폼을 릴리스하기 전에 먼저 적용합니다.
2. **key 등록**: 판정 LLM의 API key를 10-5 「2) 나머지 값 등록」처럼 화면·셸 기록에 남지 않게 넣습니다. 주소·모델 이름(`rag-llm-base-url`·`rag-llm-model`)도 아래 「판정 LLM 공급자·모델·key 바꾸기」의 2번처럼 등록합니다. 값이 없는 채로 켜면 ExternalSecret `deployment-env`가 실패해 배포 백엔드가 뜨지 못합니다.

   ```sh
   read -rsp '값: ' V; echo; MSYS_NO_PATHCONV=1 aws ssm put-parameter --profile gscode \
     --type SecureString --name /gscode/prod/deployment/rag-llm-api-key --value "$V" --query Version --output text; unset V
   ```

3. **노드 여유 확인**: `kubectl describe nodes -l gscode.kr/zone=platform`의 `Allocated resources`에서 메모리 요청량이 560Mi 더 들어갈 자리가 있는지 봅니다. 자리가 없으면 노드가 늘어난다는 점을 팀과 확인합니다.
4. **차트에서 켜고 릴리스**: [`values.yaml`](../../../infra/helm/platform-apps/values.yaml)에서 아래 값을 바꿔 `master`에 병합합니다. 다른 `secrets.deployment.*` 키는 그대로 둡니다.

   ```yaml
   secrets:
     deployment:
       ragLlmApiKey: true   # RAG_LLM_API_KEY ← deployment/rag-llm-api-key
       ragLlmBaseUrl: true  # RAG_LLM_BASE_URL ← deployment/rag-llm-base-url
       ragLlmModel: true    # RAG_LLM_MODEL ← deployment/rag-llm-model
   rag:
     enabled: true
   ```

5. **확인**: Argo CD(`gscode-platform-apps`)가 반영하면 환경 변수와 메모리가 바뀌어 배포 백엔드 pod가 새로 뜹니다. 이때 ExternalSecret이 `deployment-env`에 key를 더하는 일과 pod가 새로 뜨는 일이 함께 일어나므로, pod가 key 없이 먼저 떴을 수 있습니다. `deployment-env`가 `SecretSynced`인지 본 뒤 배포 백엔드를 한 번 다시 시작합니다. 로그에 `판정 LLM을 연결합니다.`(key는 `****`로 가려짐)와 `거버넌스 RAG 문서 수집: 갱신 …`이 나오면 켜진 것입니다. `판정 LLM 모델(gscode.rag.llm.model)이 비어 있어`가 나오면 `rag.llm.model`이 빠진 것입니다.

   ```sh
   kubectl -n gscode get externalsecret deployment-env   # STATUS가 SecretSynced
   kubectl -n gscode rollout restart deploy/deployment-backend
   kubectl -n gscode logs deploy/deployment-backend | grep -E '판정 LLM|거버넌스 RAG'
   ```

끄려면 `rag.enabled`를 `false`로 바꿔 다시 배포합니다. 그러면 힙과 메모리도 원래 값으로 돌아갑니다.

#### 판정 LLM 공급자·모델·key 바꾸기 (S15P31A406-572)

판정 LLM의 주소·모델 이름·key는 모두 SSM에서 Secret `deployment-env`로 들어갑니다(차트 값 `secrets.deployment.ragLlmBaseUrl`·`ragLlmModel`·`ragLlmApiKey`). 토큰이 바닥나거나 공급자를 바꿀 때 릴리스하지 않습니다. 새 공급자는 OpenAI 호환 `POST {주소}/chat/completions`를 Bearer key로 받고, `temperature: 0`과 `response_format: {"type": "json_object"}`를 받아야 합니다. 공급자가 바뀌면 기획서 내용이 그 서비스로 나가므로 팀이 외부 전송에 동의한 곳인지 먼저 확인합니다.

1. **새 값 미리 확인**: 운영 값을 바꾸기 전에 새 주소·모델·key로 한 번 불러 봅니다. 200이 아니면 SSM을 바꾸지 않습니다(401은 key 오류, 402·429는 사용량 부족).

   ```sh
   URL='https://api.openai.com/v1'; MODEL='모델 이름'   # 새 공급자의 /chat/completions 앞 주소와 모델 이름으로 바꿉니다
   read -rsp '새 key: ' V; echo
   curl -s -o /dev/null -w '%{http_code}\n' "$URL/chat/completions" -H "Authorization: Bearer $V" -H 'Content-Type: application/json' \
     -d "{\"model\":\"$MODEL\",\"temperature\":0,\"response_format\":{\"type\":\"json_object\"},\"messages\":[{\"role\":\"user\",\"content\":\"Reply with JSON {\\\"ok\\\":true}\"}]}"
   ```

   테스트 문장은 영어로 둡니다. Git Bash에서 curl 인자의 한글은 시스템 코드페이지로 바뀌어 400(JSON 해석 실패)이 납니다. 응답 본문을 보려면 `-o /dev/null`을 뺍니다.

2. **SSM 덮어쓰기**: 같은 셸에서 이어서 실행합니다. 주소·모델은 비밀이 아니라 `String`, key는 `SecureString`입니다.

   ```sh
   P=/gscode/prod/deployment; export MSYS_NO_PATHCONV=1
   aws ssm put-parameter --profile gscode --overwrite --type String --name $P/rag-llm-base-url --value "$URL" --query Version --output text
   aws ssm put-parameter --profile gscode --overwrite --type String --name $P/rag-llm-model --value "$MODEL" --query Version --output text
   aws ssm put-parameter --profile gscode --overwrite --type SecureString --name $P/rag-llm-api-key --value "$V" --query Version --output text
   unset V
   ```

3. **반영**: 10-3의 4번처럼 Secret을 바로 동기화하고 배포 백엔드를 다시 시작합니다. 로그의 `판정 LLM을 연결합니다.` 줄에서 새 주소·모델을 확인합니다(key는 `****`). 그 뒤 관리자 화면의 「보안 검사 다시 하기」나 테스트 앱 공개 요청으로 판정이 되는지 봅니다.

   ```sh
   kubectl -n gscode annotate externalsecret deployment-env force-sync=$(date +%s) --overwrite
   kubectl -n gscode get externalsecret deployment-env   # STATUS가 SecretSynced
   kubectl -n gscode rollout restart deploy/deployment-backend
   kubectl -n gscode logs deploy/deployment-backend | grep '판정 LLM'
   ```

이 방식을 처음 켜는 릴리스(S15P31A406-572) 전에는 `rag-llm-base-url`·`rag-llm-model`을 먼저 등록합니다. 값이 없는 채로 릴리스하면 ExternalSecret `deployment-env`가 실패해, 배포 백엔드가 다시 뜰 때 모델 이름이 비어 공개 요청이 ERR-RAG-06으로 거절됩니다.

### 10-15. 개발용 샘플 데이터셋 켜기 (S15P31A406-563)

> 운영 상태(2026-11-11): 1~4를 마쳤습니다. 차트 !19 병합, Terraform `-target` 적용(12개 추가·2개 변경), 마스터 계정 SQL로 `gscode_data_sample`을 만들고 샘플 테이블 `refinery_unit_daily`(98행)·`crude_import_monthly`(36행)·`station_master`(12행), Glue 샘플 테이블 `oil_price_daily`·`opinet_price_daily`·`station_sales`, 오브젝트 스토리지 샘플 5개 폴더의 파일 8개(모두 지어낸 값)를 넣었습니다. 5는 platform-apps 값 `sampleData.database: gscode_data_sample`을 켜고 bootstrap을 다시 실행해 master 릴리스로 반영합니다.

데이터 소스마다 관리자가 넣은 지어낸 샘플을 확인용 pod(`dev-rw`)에 연결하고, 로컬 개발이 내려받게 합니다([ADR 0056](../02-architecture/adr/0056-dev-sample-datasets.md)). 공용 PostgreSQL 샘플은 10-10·10-11, Athena·오브젝트 스토리지 샘플은 10-13이 먼저 있어야 합니다. 순서를 지킵니다. 차트보다 먼저 켜면 확인용 release의 `env: dev` 값을 지금 차트가 렌더링하지 못해 확인용 배포가 동기화되지 않습니다.

1. **배포 정의 저장소 차트**: `sharedData.env`·`dataLake.env`·`sampleBucket`을 받는 앱 차트(!19)가 `master`에 있는지 확인합니다.
2. **Terraform**(사람이 확인 후 적용): `infra/terraform/platform`에서 `terraform plan`으로 `sample-data.tf`의 자원(샘플 버킷과 설정, Glue DB `gscode_data_sample`, 역할 `gscode-app-sample-data`와 권한 경계, 앱별 공간 업로드 차단 정책 `gscode-app-sample-data-upload-block`, 배포 플랫폼 정책 `sample-data`)과 `app-data.tf` 예산 동작의 역할 추가만 바뀌는지 본 뒤 적용합니다. `terraform output sample_data_bucket`·`sample_data_app_role_arn`·`sample_data_upload_block_policy_arn`이 나오면 됩니다.
3. **샘플 DB**(사람이 마스터 계정으로 한 번): ADR 0056 6절 「운영 계정 SQL」을 실행합니다. 그 뒤 `SET ROLE gscode_data_owner`로 공용 데이터 DB와 같은 이름의 샘플 테이블을 만들고 지어낸 값으로 채웁니다.
4. **샘플 넣기**: Athena 샘플 테이블은 데이터를 `s3://gscode-sample-data-<계정>/athena/<테이블>/`에 올리고 Athena에서 `CREATE EXTERNAL TABLE gscode_data_sample.<테이블> … LOCATION '…/athena/<테이블>/'`로 만듭니다. 오브젝트 스토리지 샘플은 실제 경로 그대로 `objects/<경로>`에 올립니다. GS칼텍스 제공 데이터는 넣지 않습니다.
5. **bootstrap 다시 실행·값 켜기**: `infra/k8s/eks/bootstrap.sh`가 `sampleData.roleArn`·`bucket`·`uploadBlockPolicyArn`을 넣습니다. 배포 정의 저장소 `platform/values.yaml`(또는 platform-apps 값)에 `sampleData.database: gscode_data_sample`을 넣습니다. 배포 백엔드 로그 `개발용 샘플 데이터: 샘플 DB=gscode_data_sample Athena·오브젝트 스토리지=켬 …`이 나오면 켜진 것입니다.
6. **확인**: 데이터 소스를 고른 개발 중인 테스트 앱을 확인용 배포한 뒤, release 값에 `env: dev`인 `sharedData`·`dataLake`가 있고 pod가 `dev-rw`로 뜨는지 봅니다. `aws eks describe-pod-identity-association`으로 그 앱 `dev-rw` 연결의 역할이 `gscode-app-sample-data`이고 `policy`가 있는지 봅니다. 포털 로그인 상태로 `GET /api/v1/data-sources/{id}/sample`이 `available: true`와 내려받기 주소를 주는지 봅니다.

7. **앱별 공간 업로드가 막혔을 때**: 배포 플랫폼 로그 `업로드 한도를 넘어 개발용 샘플 앱별 공간 업로드를 막습니다. folder=…`로 앱과 이유(용량·파일 수·오늘 업로드 수)를 봅니다. 업로드 수는 다음 날 0시, 용량·파일 수는 7일 삭제나 그 앱 공간 파일을 지우면 5분 안에 풀립니다. 정책 내용은 직접 고치지 않습니다(배포 플랫폼이 5분마다 덮어씀).

끄려면 `sampleData.database`·`roleArn`을 비우고 다시 배포합니다. 끄면 주기 정리도 멈추므로, 이미 준 샘플 권한은 남습니다(샘플이라 회사 데이터 노출은 없음). 새 확인용 release에는 샘플 값을 적지 않습니다.

### 10-16. 인증 서버 여러 pod 켜기 (S15P31A406-599)

> 운영 상태(2026-11-20, S15P31A406-609): 1단계 이미지는 2026-11-19 릴리스(!568)로 나갔고, SSM `auth/login-state-key`를 등록했으며, 차트 기본값을 `secrets.auth.loginStateKey: true`, `replicas.auth: 3`으로 바꿨습니다.
>
> 처음 켤 때(!570) platform 노드가 최대 3대라 롤아웃이 멈췄습니다. 새 pod를 먼저 더 띄우는 기본 롤아웃은 여분 자리가 없었고, auth 메모리 요청(640Mi)으로는 노드 하나에 들어가지 못했습니다. 그사이 이전 버전 pod가 3개로 늘며 2개가 키 없이(임시 키) 떠 로그인이 실패할 수 있어, 그 2개를 지워 키를 읽게 했습니다. 그 뒤 auth 롤아웃을 하나씩 내리고 띄우는 방식(`maxSurge: 0`, `maxUnavailable: 1`), 분산 배치는 같은 버전끼리만 세기(`matchLabelKeys: [pod-template-hash]`), 메모리 요청 512Mi(실사용 약 390~480MiB)로 고쳤습니다.

Entra 로그인 진행 정보를 JWE 쿠키로 옮겨([ADR 0060](../02-architecture/adr/0060-oidc-login-state-jwe-cookie.md)) 인증 서버를 pod 3개로 띄웁니다. 모든 pod가 같은 키를 써야 하므로 순서를 지킵니다.

1. **이미지 릴리스**: 이 변경(S15P31A406-599)이 들어간 auth 이미지를 먼저 master로 릴리스합니다. 키가 없어도 pod 1개에서는 지금처럼 로그인됩니다.
2. **키 등록**(사람이 한 번): 32바이트 난수를 만들어 SecureString으로 넣습니다. 값은 파일로만 다루고 화면·기록에 남기지 않습니다.

   ```sh
   openssl rand -base64 32 | tr -d '\n' > /secure/gscode/login-state.key
   MSYS_NO_PATHCONV=1 aws ssm put-parameter --profile gscode --type SecureString \
     --name /gscode/prod/auth/login-state-key --value file:///secure/gscode/login-state.key --query Version --output text
   ```

3. **차트 켜기**: `values.yaml`에서 `secrets.auth.loginStateKey: true`와 `replicas.auth: 3`을 같은 MR로 바꿔 릴리스합니다. 키 없이 `replicas.auth`만 올리면 렌더링이 멈춥니다. Argo CD가 `auth-env`를 동기화하고 auth를 3개로 띄웁니다. platform 노드가 모자라면 Cluster Autoscaler가 늘립니다.
4. **확인**: `kubectl -n gscode get pods -l app.kubernetes.io/name=auth -o wide`로 pod 3개가 서로 다른 노드에 있는지, `kubectl -n gscode get pdb auth`의 `MIN AVAILABLE`이 2인지 봅니다. auth 로그에 `임시 키를 씁니다` 경고가 없어야 합니다. 브라우저로 포털 로그인과 앱 주소 로그인(새 창)을 여러 번 해 보고, 그동안 pod 하나를 지워도(`kubectl delete pod`, 사람 확인 후) 로그인과 앱 접속이 이어지는지 봅니다. 그 뒤 스트레스 테스트 ST-01·ST-03을 다시 측정합니다(계획 9절).

키 바꾸기: 새 키를 `auth/login-state-key`에, 지금 키를 `auth/login-state-previous-key`에 넣고 `secrets.auth.loginStatePreviousKey: true`로 릴리스합니다. auth가 새 값으로 다시 뜬 뒤 10분이 지나면 `loginStatePreviousKey`를 끄고 이전 키 값을 지웁니다. 이전 키 없이 바꾸면 그 순간 진행 중이던 로그인만 처음부터 다시 합니다.

되돌리기: `replicas.auth: 1`로 돌리면 됩니다. 키는 그대로 둬도 됩니다.

## 11. 확인

| 확인 | 기대 |
| --- | --- |
| `kubectl get nodes -L gscode.kr/zone` | `platform`, `service` 노드가 `Ready` |
| `kubectl -n gscode-gateway get gateway gscode` | `PROGRAMMED`가 `True` |
| `kubectl -n envoy-gateway-system get ingress gscode-gateway` | `ADDRESS`에 ALB 주소 |
| `kubectl -n argocd get application gscode-platform gscode-bootstrap` | 둘 다 `Synced`, `Healthy` |
| `kubectl -n logging get ds fluent-bit` | 노드마다 하나씩 `READY`(10-7을 한 뒤) |
| `kubectl -n monitoring get deploy metrics-agent kube-state-metrics` | 둘 다 `1/1`(10-8을 한 뒤) |
| `curl -s -o /dev/null -w '%{http_code}' https://nothing.gscode.co.kr/` | 404 (Envoy가 응답, 인증서 오류 없음) |
| `curl -s -o /dev/null -w '%{http_code}' https://nothing.dev.gscode.co.kr/` | 404 (개발 주소 인증서·DNS 확인) |
| Jenkins `https://<tls_domain>:8090` 익명 접근 | 403 |
| 허용하지 않은 IP에서 Jenkins `/login` | 시간 초과(접근 제한, [14절](#14-ip-접근-제한)) |
| 플랫폼 파드에서 Jenkins 호출(아래 임시 pod) | 나가는 IP가 `nat_public_ips`와 같고 `/login` 200 |

```sh
kubectl run nat-check --rm -i --restart=Never --image=curlimages/curl:8.17.0 --command -- sh -c \
  'curl -s https://checkip.amazonaws.com; curl -s -o /dev/null -w "%{http_code}\n" https://<tls_domain>:8090/login'
```

### 운영에서 아직 확인하지 못한 것

운영 AWS에 올린 적이 없어 로컬과 문서로만 확인한 것입니다. 처음 설치할 때 함께 봅니다.

2026-10-22 첫 설치(S15P31A406-15)에서 위 표를 모두 확인했습니다. ALB 헬스체크는 Envoy 프록시의 `19003` 포트(`/ready`)로 들어와 두 대상이 `healthy`였고, `*.gscode.co.kr`·`*.dev.gscode.co.kr`은 인증서 오류 없이 404, HTTP는 HTTPS로 301이었습니다. platform 노드 한 대가 pod 17개 한도에 닿아 노드 그룹을 2대로 늘렸습니다([13절](#13-비용-줄이기와-정리)). 아래는 아직 남은 것입니다.

- 정적 게이트웨이가 VPC 엔드포인트를 거쳐 버킷을 읽는지(버킷 정책의 `aws:SourceVpce`). 읽기는 정적 게이트웨이 역할(서명 사이드카)만 허용합니다. 사이드카 로그(`kubectl -n gscode-gateway logs deploy/static-gateway -c s3-signer`)에 자격 증명 오류가 없는지 봅니다([ADR 0054](../02-architecture/adr/0054-static-gateway-signed-s3-read.md)).
- 정적 게이트웨이와 인증 서버 Redis(`platform-apps` 차트의 `redis`, S15P31A406-547)의 NetworkPolicy는 VPC CNI의 네트워크 정책 기능(`enableNetworkPolicy`)을 켜야 동작합니다. Terraform `eks.tf`의 vpc-cni 애드온 설정이 켭니다(S15P31A406-552). 적용 뒤 확인은 [infra/k8s 확인 표](../../../infra/k8s/README.md#확인)에 있습니다.
- 사용자 앱 Namespace 격리 NetworkPolicy `app-isolation`(S15P31A406-562)도 같은 기능이 켜져야 동작합니다. 앱끼리, 앱에서 플랫폼(인증 서버·Redis·백엔드·정적 게이트웨이·Argo CD)·인스턴스 메타데이터로 직접 연결하지 못하게 합니다. 켠 뒤 앱 공개·확인용 주소, 앱 DB를 쓰는 앱의 기동과 마이그레이션 Job, Athena를 쓰는 앱의 조회를 확인합니다. 허용 목록은 [`infra/k8s/README.md`](../../../infra/k8s/README.md)와 배포 정의 저장소 README 「앱 Namespace 격리」에 있습니다.
- 앱 저장소의 ECR 수명 주기 규칙(최신 30개 보관)이 운영 중인 이미지를 지우지 않는지. 승인한 이미지의 `release-` 태그는 10-12에서 붙였습니다(S15P31A406-445). 플랫폼 저장소(최근 10개 보관)는 운영 중인 태그가 저장소마다 가장 최근 이미지임을 2026-11-05에 확인했습니다(S15P31A406-519).

## 12. 문제 해결

첫 설치(2026-10-22)에서 실제로 막힌 곳과 원인·조치는 [AWS 인프라 첫 설치 트러블슈팅 기록](aws-infra-troubleshooting.md)에 자세히 있습니다.

| 증상 | 원인 | 조치 |
| --- | --- | --- |
| 5단계 apply가 끝나지 않음 | 네임서버 위임이 아직 전파되지 않음 | `nslookup -type=NS`로 확인. 위임 전에는 `wait_for_certificate_validation`을 넣지 않음 |
| `bootstrap.sh`가 Terraform 출력을 못 읽음 | AWS 프로필이 없거나 `backend.hcl`로 init하지 않음 | `AWS_PROFILE` 확인, `terraform -chdir=infra/terraform/platform init -backend-config=backend.hcl` |
| Ingress에 `ADDRESS`가 생기지 않음 | Load Balancer Controller 권한·서브넷 태그 | `kubectl -n kube-system logs deploy/aws-load-balancer-controller` |
| 앱 주소가 인증서 오류 | ACM 인증서가 `ISSUED` 전이거나 ALB에 인증서 ARN이 없음 | 5단계 확인, `gscode-platform` Application의 Ingress 어노테이션 확인 |
| 개발 주소만 404 | 배포 정의 저장소 차트가 예전 형식(`<도메인>-dev`) | 배포 정의 저장소 `master`의 `devSuffix`가 `.dev`인지 확인 |
| Argo CD Application이 `Unknown`(저장소 인증 실패) | Deploy Token이 없거나 만료됨 | 토큰을 다시 만들어 `bootstrap.sh --yes`를 다시 실행 |
| `kubectl`·Lens가 `i/o timeout` | 내 IP가 EKS API 허용 목록에 없음 | [14절](#14-ip-접근-제한)에서 IP를 더함 |
| Jenkins 화면이 열리지 않음(시간 초과) | 내 IP가 `jenkins_allowed_cidrs`에 없음 | [14절](#14-ip-접근-제한)에서 IP를 더함 |
| Jenkins Push Image 실패 | ECR 키·레지스트리·버킷 값 오류 | vault의 키, `jenkins_image_registry`, `jenkins_static_bucket` 확인 |

## 13. 비용 줄이기와 정리

- 자원 상태와 자원×단가 하루 요금 추정은 `bash infra/terraform/check-aws.sh`로 읽기만 해서 봅니다(무료). Cost Explorer 실제 비용·크레딧은 `--ce`를 줄 때만 보고(보통 요청 2번, 0.02 USD), 평소에는 관리 계정 콘솔의 Bills CSV로 봅니다. 없애기로 한 자원(제어 평면 로그, Secrets Manager, 고객 관리 KMS 키, 로그 그룹, 붙지 않은 EBS·Elastic IP)이 다시 생기면 `[주의]`로 알려 줍니다. 계획([예산](../04-team/budget.md))과 비교까지 하려면 Claude Code에서 "AWS 상태랑 비용 확인해줘" 또는 `/aws-cost-check`로 부릅니다.
- 노드 수는 Cluster Autoscaler가 정합니다([ADR 0022](../02-architecture/adr/0022-eks-node-autoscaling.md)). pod가 `Pending`이면 그 노드 그룹을 늘리고, 10분 동안 필요 없는 노드는 지워 `min`까지 줄입니다. 범위는 `terraform.tfvars`의 `platform_node_count`, `service_node_count`의 `min`·`max`로 바꾸고 apply합니다.
- `desired`는 노드 그룹을 처음 만들 때만 쓰입니다. EKS 모듈이 그 뒤 변경을 무시하므로(`ignore_changes`) tfvars로는 노드 수가 바뀌지 않습니다. 당장 손으로 바꿔야 하면 AWS CLI나 콘솔(EKS → 컴퓨팅 → 노드 그룹 → 편집)에서 `min`·`max` 안에서 바꿉니다. Cluster Autoscaler가 다시 필요한 만큼으로 맞춥니다.
- 지금 상태는 `kubectl -n kube-system get cm cluster-autoscaler-status -o jsonpath='{.data.status}'`로 봅니다.

  ```sh
  aws eks list-nodegroups --cluster-name gscode       # platform-…, service-…
  aws eks update-nodegroup-config --cluster-name gscode --nodegroup-name <노드 그룹> \
    --scaling-config minSize=1,maxSize=3,desiredSize=1
  ```

- 챌린지 5,000명 측정 때만 platform 노드 최대 5와 RDS db.t4g.medium을 켜는 값은 `challenge_mode`(기본 `false`)입니다. 클러스터 쪽과 함께 켜고 되돌리는 순서는 [챌린지 측정 구성 켜고 끄기](challenge-capacity-runbook.md)를 따릅니다.
- 노드 한 대는 pod를 110개까지 받습니다(VPC CNI prefix delegation과 시작 템플릿의 `maxPods`, ADR 0022). `kubectl get nodes -o custom-columns=NAME:.metadata.name,PODS:.status.allocatable.pods`로 확인합니다. 17이 나오면 prefix delegation을 켜기 전 시작 템플릿으로 뜬 노드입니다.
- 시작 템플릿을 바꾸는 apply(노드 설정 변경)는 노드 그룹의 노드를 차례로 교체합니다. 그동안 노드 수를 두고 엇갈리지 않게 Cluster Autoscaler를 잠시 멈춥니다.

  ```sh
  kubectl -n kube-system scale deploy/cluster-autoscaler-aws-cluster-autoscaler --replicas=0   # apply 전
  kubectl -n kube-system scale deploy/cluster-autoscaler-aws-cluster-autoscaler --replicas=1   # 노드 교체가 끝난 뒤
  ```
- EKS 컨트롤 플레인과 NAT Gateway는 노드를 줄여도 과금됩니다. 오래 쓰지 않으면 `terraform destroy`를 팀과 논의합니다. RDS는 `db_deletion_protection = false`로 먼저 바꿔 apply해야 지울 수 있고, 삭제 보호가 켜져 있으면 최종 스냅샷을 남깁니다.
- `destroy` 전에 클러스터 안에서 만든 ALB를 먼저 지웁니다(Argo CD의 `gscode-platform` Application 또는 Ingress 삭제). Terraform 밖에서 생긴 ALB가 남아 있으면 VPC 삭제가 막힙니다.
- 3단계의 state 버킷은 `prevent_destroy`라 남습니다.

## 14. IP 접근 제한

관리용 입구 세 곳은 정해 둔 IP에서만 받습니다. 사용자가 쓰는 ALB(포털·운영 관리·인증·앱 주소)도 허용 목록을 켤 수 있습니다([아래](#alb앱포털-주소에-ip-허용-목록-적용)). 새 팀원이 `kubectl`·Lens로 클러스터를 보거나 Jenkins·Prometheus 화면을 열려면 그 사람의 공인 IP를 아래 목록에 더합니다. 내 공인 IP는 `curl -s https://checkip.amazonaws.com`으로 봅니다. 집·카페처럼 IP가 자주 바뀌는 곳은 `/32` 하나만 넣고, 쓰지 않게 되면 뺍니다.

허용 목록에는 팀원 개인 IP가 들어가므로 저장소에 올리지 않습니다. 세 목록 모두 Git에서 제외한 파일(`terraform.tfvars`, `hosts.yml`)에만 있고, 지금 적용된 값은 아래 「현재 목록 보기」 명령으로 확인합니다.

| 무엇을 | 왜 제한하나 | 누가 접근하나 | 설정 위치 | 반영 |
| --- | --- | --- | --- | --- |
| **EKS API 서버** (공개 엔드포인트) | 클러스터 전체를 바꿀 수 있는 관리 API입니다. IAM 인증이 있어도 인터넷 전체에 열어 둘 이유가 없습니다 | 인프라 담당·팀원의 `kubectl`, Lens, Helm, `bootstrap.sh`(7단계), Terraform의 Kubernetes 접근 | Terraform `cluster_endpoint_public_access_cidrs` (`infra/terraform/platform/terraform.tfvars`) | `terraform plan` → `apply` |
| **Jenkins** (SSAFY EC2 8090 포트, HTTPS) | 빌드를 실행하고 ECR·S3 키를 가진 서버입니다. 익명 요청은 막혀 있지만(403) 로그인 화면까지 인터넷에 둘 필요가 없습니다 | 배포 플랫폼(EKS 파드가 **NAT 공인 IP**로 Jenkins API 호출), Jenkins 화면을 보는 팀원 | Ansible `jenkins_allowed_cidrs` (`infra/ansible/inventory/hosts.yml`) | `ansible-playbook jenkins.yml` |
| **Prometheus·Loki** (SSAFY EC2 9090·3100 포트, HTTPS) | 운영 지표와 앱 로그가 모입니다. 기본 인증이 있지만 로그인 화면·API를 인터넷 전체에 둘 필요가 없습니다 | 운영 관리 백엔드(조회)와 EKS 로그 수집기(전송)가 **NAT 공인 IP**로 호출, Prometheus 화면을 보는 팀원 | Ansible `monitoring_allowed_cidrs` (`infra/ansible/inventory/hosts.yml`) | `ansible-playbook monitoring.yml` |

### EKS API에 IP 더하기

`terraform.tfvars`는 apply를 실행하는 사람의 PC에만 있습니다. 목록을 **통째로** 바꾸는 값이므로, 지금 적용된 목록을 먼저 읽고 새 IP를 덧붙입니다. 다른 사람이 가진 `terraform.tfvars`로 apply하면 그 사람 목록으로 덮어씁니다.

```sh
aws eks describe-cluster --name gscode --query 'cluster.resourcesVpcConfig.publicAccessCidrs'   # 현재 목록 보기
# terraform.tfvars
# cluster_endpoint_public_access_cidrs = ["<기존 IP>/32", "<새 팀원 IP>/32"]
terraform -chdir=infra/terraform/platform plan    # EKS 클러스터 1건 변경(in-place)만 있는지 확인
terraform -chdir=infra/terraform/platform apply   # 팀원 확인 뒤. 반영에 몇 분 걸립니다
```

- 목록에 없는 곳에서 `kubectl`을 쓰면 오류 없이 시간 초과(`i/o timeout`)가 납니다.
- IP를 더해도 EKS 권한은 따로입니다. 새 팀원의 IAM 사용자를 클러스터 관리자로 넣으려면 `cluster_admin_principal_arns`에도 ARN을 더합니다.
- 클러스터 안(Argo CD, Load Balancer Controller)과 노드는 이 목록과 상관없이 동작합니다.

### Jenkins에 IP 더하기

`hosts.yml`은 Ansible을 실행하는 리눅스(지금은 인프라 담당의 라즈베리파이)의 `~/gscode-infra/infra/ansible/inventory/`에 있습니다.

```sh
ssh <Ansible을 실행하는 서버>
sudo iptables -S GSCODE-JENKINS                                   # (EC2에서) 현재 목록 보기
cd ~/gscode-infra/infra/ansible
nano inventory/hosts.yml                                          # jenkins_allowed_cidrs에 "<새 팀원 IP>/32" 추가
ansible-playbook jenkins.yml --check --diff --ask-vault-pass      # 접근 제한 스크립트만 바뀌는지 확인
ansible-playbook jenkins.yml --ask-vault-pass                     # 팀원 확인 뒤. Jenkins는 다시 시작하지 않습니다
```

- **EKS NAT 공인 IP(`terraform output nat_public_ips`)는 빼지 않습니다.** 빠지면 배포 플랫폼이 Jenkins에 빌드를 요청하지 못합니다. NAT Gateway를 다시 만들면(VPC 재생성, `destroy` 뒤 재설치) IP가 바뀌므로 이 목록도 고칩니다.
- 막히는 원리와 서버에 생기는 파일은 [Ansible README](../../../infra/ansible/README.md#jenkins-포트-접근-제한)에 있습니다. EC2의 ufw는 22번만 열려 있지만, Docker가 연 포트는 ufw를 거치지 않으므로 이 목록이 실제로 막는 곳입니다.

### Prometheus·Loki에 IP 더하기

Jenkins와 같은 `hosts.yml`의 `monitoring_allowed_cidrs`를 고칩니다. 목록이 Jenkins와 따로라서, Jenkins에 IP를 더해도 여기는 열리지 않습니다.

```sh
sudo iptables -S GSCODE-MONITORING                                # (EC2에서) 현재 목록 보기
cd ~/gscode-infra/infra/ansible
nano inventory/hosts.yml                                          # monitoring_allowed_cidrs에 "<새 팀원 IP>/32" 추가
ansible-playbook monitoring.yml --check --diff --ask-vault-pass   # 접근 제한 스크립트만 바뀌는지 확인
ansible-playbook monitoring.yml --ask-vault-pass                  # 팀원 확인 뒤. Prometheus·Loki는 다시 시작하지 않습니다
```

- **EKS NAT 공인 IP는 빼지 않습니다.** 빠지면 운영 관리가 지표·오류를 조회하지 못하고, 로그 수집기가 로그를 보내지 못합니다.
- 브라우저로 `https://<tls_domain>:9090`에 들어가면 기본 인증 창이 뜹니다. 조회 계정(`gscode-ops`)으로 로그인합니다. 계정과 서버 구성은 [Ansible README](../../../infra/ansible/README.md#prometheusloki)에 있습니다.

### ALB(앱·포털 주소)에 IP 허용 목록 적용

S15P31A406-389. ALB 하나가 `gscode.co.kr`(배포 포털·MCP), `admin.gscode.co.kr`, `auth.gscode.co.kr`, 사용자 앱(`*.gscode.co.kr`, `*.dev.gscode.co.kr`)을 모두 받습니다. Load Balancer Controller의 `alb.ingress.kubernetes.io/inbound-cidrs`로 ALB 보안 그룹이 허용 대역만 받게 합니다. 보안 그룹이라 추가 비용이 없고, WAF는 쓰지 않습니다. 앱 접근 인증(SSO, ADR 0016)은 그대로 두고 그 앞에 한 겹을 더합니다.

| 항목 | 내용 |
| --- | --- |
| 값 | Parameter Store `/gscode/prod/network/allowed-cidrs`, 유형 `StringList`, IPv4 CIDR를 쉼표로 구분(IP 하나는 `/32`). 사내 대역과 서버 IP가 들어가므로 **저장소·문서·커밋·MR·AI 프롬프트에 적지 않고** 사람이 넣습니다 |
| 반영 | `bootstrap.sh`(7단계)가 읽고 클러스터 NAT 공인 IP(`/32`)를 더해 `gscode-platform` Application의 kustomize 패치로 Ingress 주석에 넣고, Argo CD가 Ingress를 바꾸면 Load Balancer Controller가 ALB 보안 그룹 규칙을 바꿉니다(1~2분) |
| 값이 없을 때 | 파라미터가 없거나 공백뿐이거나 `0.0.0.0/0`이 있으면 지금처럼 전체 공개입니다. 실수로 모두 막히지 않게 합니다. 읽기 권한 오류처럼 값을 확인하지 못하면 ALB를 바꾸지 않고 멈춥니다 |
| 한도 | 대역마다 포트 80·443 규칙 2개가 듭니다. 보안 그룹당 인바운드 규칙 한도(Service Quotas `vpc` `L-0EA8095F`, 지금 60)를 넘으면 bootstrap이 멈춥니다. 지금 한도로 **대역 30개까지**입니다. 같은 대역은 한 번만 셉니다 |
| 형식 검사 | 마스크 없는 IP, 호스트 부분이 0이 아닌 대역(`203.0.113.7/24`), IPv6는 bootstrap이 이유를 보여 주고 멈춥니다 |
| 손으로 바꾸면 | `kubectl annotate`로 고친 값은 Argo CD selfHeal이 몇 초 안에 되돌리고, 콘솔에서 고친 보안 그룹 규칙은 Load Balancer Controller가 되돌립니다. 항상 Parameter Store를 고친 뒤 bootstrap을 다시 실행합니다 |

**허용 목록에 함께 넣을 곳(예외).** 사람 말고도 바깥에서 ALB를 부르는 서버가 있습니다. 빠지면 아래처럼 깨집니다.

| 누가 | 무엇을 부르나 | 빠지면 |
| --- | --- | --- |
| 사내망(현업 사용자) | 배포 포털·운영 관리·로그인, 앱 주소, Claude Code·Codex의 MCP(`https://gscode.co.kr/mcp`) | 사용자가 접속하지 못합니다 |
| 팀원 작업 위치 | 포털·운영 관리 화면, MCP, 확인용 주소 | 팀원이 운영을 확인하지 못합니다. IP가 자주 바뀌는 곳은 `/32`로 넣고 쓰지 않으면 뺍니다 |
| SSAFY EC2 – Jenkins | 빌드 결과 웹훅 `https://gscode.co.kr/api/v1/webhooks/jenkins`, 썸네일 올리기 `…/api/v1/webhooks/thumbnails`, 썸네일 촬영 때 확인용 주소 `https://<앱>.dev.gscode.co.kr/` | 배포 상태가 바뀌지 않고, 썸네일 촬영이 실패합니다 |
| EKS NAT 공인 IP(클러스터) | 운영 관리 헬스체크가 앱 공개 주소 `https://<앱 주소>/actuator/health`를 클러스터 안에서 NAT를 거쳐 ALB로 부릅니다(ALB → Envoy → 인증 → 앱 전체 경로 검사) | 모든 앱이 장애로 판정되고 장애 알림이 나갑니다. **bootstrap이 `terraform output nat_public_ips`를 읽어 자동으로 더하므로** Parameter Store에 넣지 않아도 됩니다(S15P31A406-391) |
| SSAFY EC2 – Prometheus(모니터링) | 수집 대상 목록 `https://admin.gscode.co.kr/internal/v1/metrics/targets`(http_sd), 앱 지표 `https://<앱 주소>/actuator/prometheus` | 앱 지표와 운영 관리의 지표·오류 화면이 끊깁니다 |

Jenkins와 Prometheus는 지금 같은 SSAFY EC2에 있으므로 그 서버의 공인 IP `/32` 하나면 됩니다. 서버를 옮기면 새 공인 IP로 바꿉니다. 서버의 공인 IP는 그 서버에서 `curl -s https://checkip.amazonaws.com`으로 봅니다.

**넣지 않아도 되는 곳.**

| 무엇 | 이유 |
| --- | --- |
| 클러스터 안 호출: Argo CD 알림(`deployment-backend.gscode.svc`), 플랫폼 백엔드끼리(`ops-backend:8080`, `deployment-backend:8080`, `argocd-server.argocd`), 앱 접근 인증(Envoy → `gscode/auth:8082`) | Service 주소로 불러 ALB를 거치지 않습니다 |
| ALB 헬스체크 | VPC 안에서 Envoy 19003 포트로 갑니다. 보안 그룹 인바운드와 상관없습니다 |
| 클러스터에서 나가는 호출: 지표·로그 전송(EKS → SSAFY EC2), Jenkins 빌드 요청, GitLab API, Entra ID 토큰 교환 | ALB로 들어오는 요청이 아닙니다 |
| GitLab(`lab.ssafy.com`) | 플랫폼은 GitLab 웹훅을 받지 않습니다(웹훅 API는 Jenkins·Argo CD만). 템플릿 저장소 동기화는 GitLab Runner → GitLab입니다 |
| Microsoft Entra ID | 로그인은 브라우저 리디렉션이라 사용자 IP로 들어옵니다 |

#### 적용

`bootstrap.sh --yes`는 7단계의 Deploy Token 환경 변수가 필요합니다. 여러 번 실행해도 결과가 같습니다. EKS API(`kubectl`)는 ALB를 거치지 않으므로 ALB가 막혀도 다시 실행할 수 있습니다.

```sh
# 1. 값 넣기(사람). 바꿀 때는 --overwrite를 붙입니다
aws ssm put-parameter --name /gscode/prod/network/allowed-cidrs --type StringList   --value '<사내 대역>,<SSAFY EC2 공인 IP>/32,<팀원 IP>/32'
# 2. 미리보기: "(ALB 접속: 허용 대역 N개만(… 보안 그룹 규칙 2N/60))" 줄을 확인합니다
bash infra/k8s/eks/bootstrap.sh --context <6단계 컨텍스트>
# 3. 적용(팀원 확인 뒤)
DEPLOY_REPO_READ_USERNAME=<…> DEPLOY_REPO_READ_TOKEN=<…> PLATFORM_REPO_READ_USERNAME=<…> PLATFORM_REPO_READ_TOKEN=<…>   bash infra/k8s/eks/bootstrap.sh --context <6단계 컨텍스트> --yes
```

#### 확인

```sh
kubectl -n envoy-gateway-system get ingress gscode-gateway   -o jsonpath='{.metadata.annotations.alb\.ingress\.kubernetes\.io/inbound-cidrs}'      # Parameter Store 값과 같은지
ALB_SG=$(aws elbv2 describe-load-balancers --query "LoadBalancers[?starts_with(LoadBalancerName, 'k8s-envoygat-gscodega')].SecurityGroups" --output text)
aws ec2 describe-security-groups --group-ids $ALB_SG   --query 'SecurityGroups[].IpPermissions[].{port:FromPort,cidrs:length(IpRanges)}'          # 80·443 모두 대역 수만큼
```

- 허용 대역에서 `curl -sI https://gscode.co.kr`이 응답하고, 목록 밖(휴대폰 데이터망 등)에서는 시간 초과입니다.
- 확인용 배포 하나를 돌려 배포 상태가 끝까지 바뀌고 썸네일이 찍히는지 봅니다(Jenkins 예외 확인).
- Prometheus 화면(`https://<tls_domain>:9090/targets`)에서 `gscode-apps` 대상이 `UP`인지 봅니다(Prometheus 예외 확인).

#### 되돌리기(전체 공개)

```sh
aws ssm delete-parameter --name /gscode/prod/network/allowed-cidrs   # 또는 값을 0.0.0.0/0으로 --overwrite
bash infra/k8s/eks/bootstrap.sh --context <6단계 컨텍스트> --yes      # 위와 같은 환경 변수
```

일부만 막혔으면(예: 팀원 IP 누락) 그 대역을 더해 같은 순서로 다시 적용합니다.

### 제한하지 않는 곳

| 무엇 | 이유 |
| --- | --- |
| RDS | 공인 IP가 없고(`publicly_accessible = false`) 인터넷 경로가 없는 database 서브넷에 있으며, EKS 노드 보안 그룹의 5432만 받습니다. IP를 더해 여는 방식이 아니라, 클러스터 안의 파드를 거쳐 접속합니다 |
| 정적 앱 S3 버킷 | 퍼블릭 접근을 막고, 버킷 정책으로 정적 게이트웨이 역할이 VPC 엔드포인트를 거쳐 보낸 읽기만 허용합니다(서명 사이드카, ADR 0054). Jenkins는 IAM 키로 올립니다 |
| SSAFY EC2 SSH(22) | SSAFY가 지급한 서버의 기본 설정(ufw 22 허용)을 그대로 씁니다. 키 파일로만 접속합니다 |
| SSAFY EC2 HTTP(80) | Let's Encrypt가 도메인 소유를 확인하는 곳이라 IP를 정할 수 없습니다. 평소에는 ufw로 닫혀 있고, certbot이 인증서를 받거나 갱신하는 동안만 열립니다 |
