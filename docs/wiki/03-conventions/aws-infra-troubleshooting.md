# AWS 인프라 첫 설치 트러블슈팅 기록

관련 이슈: S15P31A406-15. 프로젝트 AWS 계정에 운영 인프라를 처음 올리면서(2026-10-22) 막힌 곳과 원인, 조치, 다음 설치 때 피하는 방법을 기록합니다.
설치 순서는 [AWS 인프라 구축 매뉴얼](aws-infra-setup.md)에 있습니다. 매뉴얼의 단계 번호를 그대로 씁니다.

## 요약

| # | 단계 | 증상 | 원인 | 조치 |
| --- | --- | --- | --- | --- |
| [1](#1-kubectl과-eks-버전-차이) | 4 | 팀 kubectl이 EKS 기본 버전과 맞지 않음 | Terraform 기본값 1.34, kubectl 1.36 | 기본값 1.36 |
| [2](#2-kr-도메인-위임이-늦게-보임) | 5 | 가비아에서 바꿨는데 공용 DNS가 실패 | `.kr` 레지스트리 반영 대기 | 레지스트리를 직접 조회해 확인 |
| [3](#3-argo-cd가-플랫폼-매니페스트를-찾지-못함) | 7 | `gscode-platform` 경로 없음 | 플랫폼 저장소 `master`에 `infra/k8s/eks`가 없음 | 첫 릴리스 병합(!63) |
| [4](#4-envoyproxy-namespace-누락으로-동기화-전체-거부) | 7 | `gscode-platform` `OutOfSync/Missing` | EnvoyProxy에 namespace 없음 | hotfix(!70, !71) |
| [5](#5-bootstrapsh가-alb를-기다리다-종료) | 7 | 스크립트가 `exit 1`, 배포 정의 저장소 연결을 건너뜀 | `set -e`에서 Ingress 조회 실패 | `\|\| true` (hotfix 같은 MR) |
| [6](#6-platform-노드-pod-17개-한도) | 7 | platform 노드 17/17 | `t4g.medium`의 pod 한도(ENI·IP) | 노드 그룹 2대(CLI) |
| [7](#7-노드-수를-tfvars로-바꿔도-그대로) | 7 | `desired`를 바꿔 apply해도 노드 수 그대로 | EKS 모듈의 `ignore_changes` | CLI·콘솔로 변경 |
| [8](#8-wsl에서-ansible-설정을-못-읽음) | 9 | 인벤토리·컬렉션 경로를 못 찾음 | `/mnt/c`가 누구나 쓸 수 있는 폴더 | 리눅스 홈에서 실행 |
| [9](#9-ufw를-켜도-jenkins-포트가-열림) | 9 | ufw는 22만 허용인데 8090이 열릴 상황 | Docker가 iptables를 직접 고침 | `DOCKER-USER` 체인으로 제한 |
| [10](#10-새-서버에서---check가-중간에-멈춤) | 9 | `--check`가 Docker 설치를 건너뛰고 실패 | 확인 명령·저장소 등록이 check에서 실행되지 않음 | check 전용 처리 |
| [11](#11-문서와-다른-ssafy-ec2-아키텍처) | 9 | 문서는 aarch64, 실제는 x86_64 | 문서 오류 | 문서 수정, 빌드 영향 없음 |
| [12](#12-그-밖에) | 1~9 | 도구 PATH, Lens, 토큰 역할, MR 기본값, plan 파일 | | 아래 참고 |
| [13](#13-bootstrapsh를-다시-실행하면-service-생성이-막힘) | 7 | `bootstrap.sh` 재실행 뒤 Service 생성이 x509 오류 | LBC 차트가 업그레이드마다 웹훅 인증서를 새로 만듦 | `keepTLSSecret=true` |
| [14](#14-prefix-delegation을-켜도-새-노드가-pod-17개) | 노드 확장 | prefix delegation을 켠 뒤 새로 뜬 노드도 pod 17개 | max pods는 시작 템플릿에 정해짐 | 시작 템플릿에 `maxPods: 110`, 노드 교체 |
| [15](#15-cluster-autoscaler가-platform-노드를-줄이지-않음) | 노드 확장 | 한가한 platform 노드가 줄지 않음 | PDB 없는 kube-system pod(LBC) | LBC에 PDB |
| [16](#16-eks-제어-평면-로그-요금) | 비용 | CloudWatch Logs 수집량이 하루 약 1.5GB | EKS 모듈 기본 로그 종류(api·audit·authenticator) | 제어 평면 로그 끔, 조사할 때만 켬 |
| [17](#17-고객-관리-kms-키를-없애려면-클러스터를-다시-만들어야-함) | 비용 | EKS 모듈이 만든 고객 관리 KMS 키(월 1달러) | 한 번 붙인 암호화 키는 뗄 수 없고, 클러스터 교체는 같은 이름 때문에 실패 | 클러스터만 먼저 지우고 다시 만듦 |
| [18](#18-플랫폼-앱-첫-운영-배포에서-막힌-곳) | 10 | 인증·운영 앱 기동 실패, SSO가 http로 이동 등 7건 | 계측 토큰 형식, SAML 속성, X-Forwarded-Proto, 가짜 구현 가드 등 | 아래 표 |

## 1. kubectl과 EKS 버전 차이

- **증상:** Terraform 기본 `kubernetes_version`이 1.34였고, 팀 PC의 kubectl은 1.36(Docker Desktop 포함)이었습니다.
- **원인:** kubectl은 클러스터와 마이너 버전 ±1까지만 지원합니다. 1.34 클러스터에 1.36 kubectl은 지원 범위 밖입니다.
- **조치:** `variables.tf` 기본값을 1.36으로 올렸습니다. 당시 EKS 표준 지원 버전은 1.34~1.37이었습니다.
- **다음에는:** 설치 전에 `kubectl version --client`와 `aws eks describe-cluster-versions`로 맞는 버전을 고릅니다.

## 2. `.kr` 도메인 위임이 늦게 보임

- **증상:** 가비아에서 네임서버를 Route 53으로 바꾼 직후에도 `nslookup -type=NS gscode.co.kr 8.8.8.8`이 실패했습니다. 바꾸기 전에는 가비아 네임서버가 이 도메인 질의를 `REFUSED`로 거부하고 있었습니다.
- **원인:** 가비아의 변경이 `.kr` 레지스트리에 반영되기까지 시간이 걸립니다. 이번에는 약 3분이었고, 그 뒤 공용 DNS에도 바로 보였습니다.
- **조치:** 레지스트리 서버에 직접 물어 반영 여부를 봤습니다. 반영되자 ACM 인증서가 몇 분 안에 `ISSUED`가 됐습니다. 검증 레코드는 4단계에서 이미 만들어 두었기 때문입니다.

  ```sh
  nslookup -norecurse -type=NS gscode.co.kr b.dns.kr   # awsdns가 보이면 레지스트리 반영됨
  ```

- **다음에는:** 4단계 apply 중 Route 53 호스팅 영역이 먼저 생기므로, 그때 네임서버를 받아 가비아 작업을 미리 시작하면 기다리는 시간이 줄어듭니다.

## 3. Argo CD가 플랫폼 매니페스트를 찾지 못함

- **증상:** 7단계 전에 확인해 보니 플랫폼 저장소의 `master`에 `infra/k8s/eks`, `infra/k8s/platform`이 없었습니다. `master`에는 초기 문서 커밋 2개만 있었습니다.
- **원인:** `bootstrap.sh`는 Argo CD가 두 저장소의 **`master`** 를 보도록 등록합니다. 그동안의 작업은 모두 `develop`에만 병합돼 있었습니다.
- **조치:** `develop`을 `master`에 처음 병합했습니다(!63, squash 없이 병합 커밋으로).
- **다음에는:** 운영에 반영할 매니페스트를 고치면 `master`까지 병합해야 클러스터에 들어갑니다. `develop`에만 병합해서는 운영에 반영되지 않습니다.

## 4. EnvoyProxy namespace 누락으로 동기화 전체 거부

- **증상:** `gscode-platform`이 `OutOfSync/Missing`이었고, 리소스가 하나도 만들어지지 않았습니다.

  ```text
  InvalidSpecError: Namespace for gscode gateway.envoyproxy.io/v1alpha1, Kind=EnvoyProxy is missing.
  ```

- **원인:** `infra/k8s/eks/envoyproxy.yaml`에 `metadata.namespace`가 없었습니다. EnvoyProxy는 namespace에 속하는 리소스이고, Gateway(`gscode-gateway`)는 같은 namespace의 EnvoyProxy만 참조합니다. 이 kustomization은 `namespace:`를 상위(`platform`)에만 두어서 오버레이에 직접 넣은 리소스에는 적용되지 않았습니다. Argo CD는 리소스 하나라도 spec이 잘못되면 **전체 동기화를 거부합니다.** 로컬 오버레이에는 EnvoyProxy가 없어서 로컬 E2E에서는 드러나지 않았습니다.
- **조치:** `namespace: gscode-gateway`를 넣었습니다. `master`와 `develop`에 hotfix로 병합했습니다(!70, !71). 병합한 뒤 Argo CD를 새로고침(`argocd.argoproj.io/refresh=hard`)하자 1분 안에 `Synced/Healthy`가 됐습니다.
- **다음에는:** 운영 오버레이를 고치면 병합하기 전에 렌더링 결과를 클러스터 API에 서버 dry-run 합니다. namespace가 아직 없으면 그 리소스는 `NotFound`가 나므로, 이미 있는 namespace로 바꿔서 확인합니다.

  ```sh
  kubectl kustomize infra/k8s/eks > /tmp/eks.yaml
  sed 's/namespace: gscode-gateway/namespace: default/' /tmp/eks.yaml | kubectl --context <EKS> apply --dry-run=server -f -
  ```

## 5. bootstrap.sh가 ALB를 기다리다 종료

- **증상:** `bootstrap.sh --yes`가 「플랫폼 Application: OutOfSync/Missing」을 찍은 뒤 `exit 1`로 끝났습니다. 그 뒤의 배포 정의 저장소 연결(`gscode-bootstrap`)이 실행되지 않았습니다.
- **원인:** 스크립트는 `set -euo pipefail`로 돕니다. ALB 주소를 기다리는 루프의 `ALB=$(kubectl get ingress …)`가 Ingress가 없어 실패하자, 대입문 전체가 실패로 처리돼 루프 첫 회에 스크립트가 끝났습니다. 4번 때문에 Ingress가 없었지만, ALB가 늦게 생기기만 해도 같은 일이 생깁니다.
- **조치:** 그 조회에 `|| true`를 붙였습니다(!70, !71). 고친 스크립트로 다시 실행해 나머지를 마쳤습니다. 이 스크립트는 여러 번 실행해도 결과가 같습니다.
- **다음에는:** `set -e` 스크립트에서 "아직 없을 수 있는" 리소스를 기다릴 때는 조회 실패를 허용합니다.

## 6. platform 노드 pod 17개 한도

- **증상:** 7단계를 마친 뒤 platform 노드의 pod가 17/17이었습니다(예상은 15개). 지금 떠 있는 pod는 괜찮지만, 롤링 업데이트나 재생성 때 새 pod가 들어갈 자리가 없습니다.
- **원인:** VPC CNI는 노드의 ENI·IP 수로 pod 수를 정합니다. `t4g.medium`은 17개이고, CPU·메모리보다 이 한도에 먼저 닿습니다. platform 노드에는 시스템 pod, Load Balancer Controller 2개, Envoy Gateway, Envoy 프록시 2개, Argo CD, 정적 게이트웨이 2개가 모입니다.
- **조치:** platform 노드 그룹을 `desired 2`로 늘렸습니다. 7번처럼 CLI로 바꿨습니다.
- **다음에는:** Cluster Autoscaler와 VPC CNI prefix delegation을 붙였습니다([ADR 0022](../02-architecture/adr/0022-eks-node-autoscaling.md), S15P31A406-193). 이제 노드당 pod는 110개이고, 자리가 모자라면 노드가 자동으로 늘어납니다. 붙이는 과정은 [14번](#14-prefix-delegation을-켜도-새-노드가-pod-17개)에 있습니다.

## 7. 노드 수를 tfvars로 바꿔도 그대로

- **증상:** 노드 수는 `terraform.tfvars`의 `*_node_count.desired`로 바꾸는 것으로 알고 있었습니다(매뉴얼 초안).
- **원인:** `terraform-aws-modules/eks` 21.x는 노드 그룹을 만든 뒤 `scaling_config[0].desired_size`를 `ignore_changes`로 무시합니다. 자동 확장 도구와 값을 두고 다투지 않으려는 설계입니다. 값을 바꿔 apply해도 plan에 나오지 않습니다.
- **조치:** 매뉴얼 13절을 CLI·콘솔로 바꾸는 방법으로 고쳤습니다. 이렇게 바꾼 값은 다음 apply 때 되돌아가지 않습니다. 지금은 Cluster Autoscaler가 노드 수를 정하므로 손으로 바꿀 일이 거의 없습니다.

  ```sh
  aws eks update-nodegroup-config --cluster-name gscode --nodegroup-name <노드 그룹> \
    --scaling-config minSize=1,maxSize=2,desiredSize=2
  ```

## 8. WSL에서 Ansible 설정을 못 읽음

- **증상:** 저장소(`/mnt/c/...`)에서 Ansible을 돌리면 경고와 함께 `CONFIG_FILE() = None`이 나왔습니다. `ansible.cfg`의 인벤토리·컬렉션 경로가 적용되지 않았습니다.

  ```text
  [WARNING]: Ansible is being run in a world writable directory (...), ignoring it as an ansible.cfg source.
  ```

- **원인:** Ansible은 보안상 누구나 쓸 수 있는 폴더의 `ansible.cfg`를 읽지 않습니다. WSL의 `/mnt/c`는 기본으로 그렇게 마운트됩니다. `ANSIBLE_CONFIG`로 지정해도 마찬가지였습니다. 같은 이유로 `/mnt/c` 아래 SSH 키는 권한이 넓어 ssh가 거부합니다. WSL Ubuntu에는 `python3-venv`도 없어서, 가상 환경을 만들려면 sudo가 필요했습니다(`uv tool install ansible-core`로는 sudo 없이 설치됩니다).
- **조치:** `infra/ansible`, `infra/jenkins`를 리눅스 홈(`~/gscode-infra/`)으로 복사해 팀 리눅스 서버에서 실행했습니다. `vault.yml` 원본은 그쪽에만 두고, PC의 평문 사본은 지웠습니다.
- **다음에는:** Ansible은 리눅스 홈에서 실행합니다(Ansible README, 매뉴얼 9절).

## 9. ufw를 켜도 Jenkins 포트가 열림

- **증상:** SSAFY EC2의 ufw는 `deny (incoming)`에 22번만 허용합니다. 그런데 Jenkins를 Docker로 띄우면(`8090:8080`) 8090은 ufw와 상관없이 열립니다. 막히는지는 SSAFY 쪽 AWS 보안 그룹에만 달려 있고, 그 설정은 우리가 볼 수 없습니다.
- **원인:** Docker는 게시한 포트를 iptables의 `nat`(DNAT)와 `FORWARD` 체인에 직접 넣습니다. ufw는 `INPUT` 체인에서 걸러서, 컨테이너로 가는 트래픽은 ufw를 거치지 않습니다.
- **조치:** Docker가 남겨 두고 먼저 거치게 하는 `DOCKER-USER` 체인에서 거르도록 `jenkins` 역할을 고쳤습니다.
  - DNAT 뒤라 목적지 포트가 컨테이너 포트(8080)로 바뀌어 있습니다. 그래서 `-m conntrack --ctorigdstport 8090 --ctdir ORIGINAL`로 원래 포트를 맞춥니다.
  - 외부 인터페이스(`ens5`)로 들어온 요청만 거릅니다. 서버 안에서 `127.0.0.1:8090`으로 부르는 요청은 막지 않습니다.
  - 재부팅하면 iptables 규칙이 사라지므로, systemd 서비스(`gscode-jenkins-firewall`, `PartOf=docker.service`)가 Docker가 시작될 때마다 다시 넣습니다.
- **확인:**
  - 허용한 IP에서 `/login` 200, 허용하지 않은 IP에서 시간 초과.
  - EKS 임시 pod에서 나가는 IP가 NAT IP와 같고 `/login` 200.
  - 허용 주소를 더하는 방법은 [매뉴얼 14절](aws-infra-setup.md#14-ip-접근-제한)에 있습니다.

## 10. 새 서버에서 `--check`가 중간에 멈춤

- **증상:** Docker가 없는 새 서버에 `ansible-playbook --check --diff`를 돌리니 다음처럼 진행됐습니다.
  1. Docker 설치 단계가 모두 `skipping`이었습니다.
  2. 「Docker 서비스 실행」이 `Could not find the requested service docker`로 실패했습니다.
  3. 고친 뒤에는 「Docker Engine 설치」가 `No package matching 'docker-ce'`로 실패했습니다.
- **원인:**
  - `command` 모듈은 `--check`에서 실행되지 않습니다. 그래서 `docker --version` 결과(rc)가 없어 설치 블록 조건이 거짓이 됐습니다.
  - `--check`에서는 앞 단계의 apt 저장소 등록도 실제로 일어나지 않아 패키지를 찾지 못합니다.
- **조치:**
  - 읽기만 하는 확인 명령에 `check_mode: false`를 넣었습니다.
  - Docker가 없는 서버를 `--check`로 돌릴 때만 설치·서비스 실패를 무시하게 했습니다(`ignore_errors: "{{ ansible_check_mode }}"`).
  - 이제 새 서버에서도 Docker 저장소 등록, 접근 제한 스크립트·서비스 diff까지 보입니다. 「Docker 소켓 그룹 ID 확인」에서 멈추는 것은 정상입니다. 실제 실행 결과는 바뀌지 않습니다.

## 11. 문서와 다른 SSAFY EC2 아키텍처

- **증상:** 문서(ADR 0009·0013, 시스템 아키텍처)에는 SSAFY EC2가 `t4g.xlarge, aarch64`로 적혀 있었습니다. 실제는 Ubuntu 24.04 **x86_64**(4 vCPU, 16GiB)입니다.
- **영향:** 없습니다. EKS 노드는 ARM64(t4g)지만, 파이프라인이 `docker buildx build --platform linux/arm64`로 빌드하고 표준 Dockerfile에 `RUN`이 없어 에뮬레이션 없이 ARM64 이미지가 만들어집니다(ADR 0013).
- **조치:** 문서를 실제 값으로 고쳤습니다.

## 12. 그 밖에

| 증상 | 원인 | 조치 |
| --- | --- | --- |
| `winget install --id HashiCorp.Terraform`이 패키지를 못 찾음 | winget ID는 대소문자를 구분합니다 | `Hashicorp.Terraform` |
| 설치 직후 Git Bash에서 `terraform`, `aws`를 못 찾음 | 열려 있던 셸에는 PATH가 반영되지 않습니다 | 셸을 새로 열거나 `export PATH="$PATH:$(cygpath "$LOCALAPPDATA")/Microsoft/WinGet/Links:/c/Program Files/Amazon/AWSCLIV2"` |
| Lens에서 `executable aws not found` | AWS CLI를 설치하기 전에 켠 Lens는 바뀐 PATH를 모릅니다 | Lens를 완전히 종료한 뒤 다시 켬. kubeconfig는 `aws eks update-kubeconfig --profile gscode --alias gscode-eks`로 만들어 프로필이 들어가게 함 |
| GitLab 토큰 화면에 역할(role) 선택이 있음 | Deploy Token이 아니라 Project·Group Access Token 화면입니다 | 어느 쪽이든 읽기 전용이면 역할 **Reporter**, 권한 `read_repository`. Developer는 push 권한까지 생깁니다 |
| 릴리스 MR이 `develop`을 지울 뻔함 | 이 GitLab 프로젝트는 「병합 후 원본 브랜치 삭제」가 기본으로 켜져 있습니다 | MR을 만든 뒤 API로 `remove_source_branch=false`. 릴리스·hotfix MR은 squash도 끕니다 |
| plan 파일(`*.tfplan`)이 `git status`에 보임 | `.gitignore`에 없었습니다 | apply 뒤 지우고, `.gitignore`에 `*.tfplan`을 더했습니다 |
| hotfix 브랜치를 두 MR(`master`, `develop`)이 같이 씀 | 먼저 병합한 MR이 브랜치를 지우면 두 번째 MR이 깨집니다 | 두 MR 모두 원본 브랜치 삭제를 끄고, 둘 다 병합한 뒤 브랜치를 지움 |

## 13. bootstrap.sh를 다시 실행하면 Service 생성이 막힘

- **증상:** Cluster Autoscaler를 넣고 `bootstrap.sh --yes`를 다시 실행하자, Cluster Autoscaler의 Service를 만들다 실패했습니다. 이 상태에서는 클러스터에 새 Service·Ingress를 만들면 모두 같은 오류가 납니다(승인한 앱의 Service도).

  ```text
  failed calling webhook "mservice.elbv2.k8s.aws": ... tls: failed to verify certificate:
  x509: certificate signed by unknown authority (... "aws-load-balancer-controller-ca")
  ```

- **원인:** AWS Load Balancer Controller 차트의 기본값 `keepTLSSecret: false`는 `helm upgrade`마다 웹훅용 CA·인증서를 새로 만들어 Secret과 웹훅 설정(caBundle)을 바꿉니다. 그런데 컨트롤러 pod는 다시 뜨지 않아 처음 인증서로 계속 응답합니다. 웹훅의 CA와 pod의 인증서가 어긋난 것입니다. 첫 설치 날 `bootstrap.sh`를 두 번째로 실행한 때부터 어긋나 있었고, 앱이 없어 드러나지 않았습니다.
- **확인:** Secret의 `ca.crt`와 웹훅 caBundle은 같았고(`openssl verify` 통과), pod 시작 시각이 첫 설치 때였습니다.
- **조치:** 컨트롤러를 재시작해(`kubectl -n kube-system rollout restart deploy/aws-load-balancer-controller`) 바로 풀었습니다. `bootstrap.sh`에 `--set keepTLSSecret=true`를 넣어 다시 실행해도 인증서를 그대로 쓰게 했습니다. 다시 실행한 뒤에도 Service 서버 dry-run이 통과했습니다.
- **다음에는:** `bootstrap.sh`를 다시 실행한 뒤에는 웹훅이 동작하는지 봅니다.

  ```sh
  kubectl --context <EKS> -n default create service clusterip webhook-probe --tcp=80 \
    --dry-run=server     # service/webhook-probe created (server dry run)
  ```

## 14. prefix delegation을 켜도 새 노드가 pod 17개

- **증상:** vpc-cni 애드온에 `ENABLE_PREFIX_DELEGATION=true`를 넣고(aws-node 재시작 확인) Cluster Autoscaler로 노드를 새로 띄웠는데, 새 노드의 `allocatable.pods`도 17이었습니다.
- **원인:** 관리형 노드 그룹은 max pods를 **노드 그룹을 만들거나 시작 템플릿이 바뀔 때** 계산해 노드의 user data에 넣습니다. 노드가 부팅할 때 다시 계산하지 않으므로, 애드온 설정만 바꾸면 그 뒤에 뜨는 노드도 옛 값으로 부팅합니다. AWS 문서의 "관리형 노드 그룹은 max pods를 자동으로 계산한다"는 노드 그룹을 만들 때 이야기입니다.
- **조치:** 노드 그룹 공통 설정(`eks.tf`)의 nodeadm `NodeConfig`에 `kubelet.config.maxPods: 110`(관리형 노드 그룹 상한)을 넣었습니다. 시작 템플릿 새 버전이 생기고 노드 그룹이 노드를 차례로 교체합니다. 교체하는 동안 Cluster Autoscaler를 0개로 줄여 노드 수를 두고 엇갈리지 않게 했습니다.
- **함께 확인한 것:** Cluster Autoscaler는 `Pending` pod를 보고 노드 그룹을 `2 → 3`으로 늘렸습니다(`TriggeredScaleUp`). 확장 자체는 처음부터 동작했습니다.
- **다음에는:** 노드 설정을 바꾼 뒤에는 새 노드의 `allocatable.pods`를 확인합니다. 클러스터를 새로 만들 때는 처음부터 이 설정으로 노드 그룹이 만들어집니다.

## 15. Cluster Autoscaler가 platform 노드를 줄이지 않음

- **증상:** 노드 교체 뒤 platform 노드가 2대였고, 한 대는 요청 기준 CPU 17%·메모리 20%로 한가했습니다. 30분이 지나도 줄지 않았고, 로그는 `ignoring 2 nodes unremovable`, 상태는 `scaleDown: NoCandidates`였습니다.
- **원인:** Cluster Autoscaler는 기본값(`skip-nodes-with-system-pods=true`)에서 PodDisruptionBudget(PDB)이 없는 `kube-system` pod가 있는 노드를 줄이지 않습니다. 두 노드에 AWS Load Balancer Controller pod(2개)가 하나씩 있었고, 이 차트는 기본으로 PDB를 만들지 않습니다(coredns, ebs-csi, Cluster Autoscaler에는 있음).
- **조치:** `bootstrap.sh`의 Load Balancer Controller 설치에 `podDisruptionBudget.maxUnavailable=1`을 넣었습니다(한 번에 하나씩만 옮김). 다시 실행하고 약 11분 뒤 Cluster Autoscaler가 platform 노드 한 대를 비우고 지웠습니다. 옮기는 동안 ALB 대상은 하나가 `draining`, 나머지는 `healthy`였고 앱 주소는 계속 응답했습니다.
- **다음에는:** `kube-system`에 새 컨트롤러를 넣으면 PDB가 있는지 봅니다(`kubectl get pdb -n kube-system`). 노드가 줄지 않으면 Cluster Autoscaler 로그에서 `unremovable`을 찾습니다.

## 16. EKS 제어 평면 로그 요금

- **증상:** 비용을 다시 계산하다 CloudWatch 로그 그룹 `/aws/eks/<클러스터>/cluster`의 수집량(`IncomingBytes`)이 12시간에 약 0.8GB, 하루 약 1.5GB인 것을 봤습니다. 수집 요금(GB당 0.50 USD)만 월 약 22 USD로, 신청 예산에 없던 금액입니다.
- **원인:** Terraform EKS 모듈의 기본값이 제어 평면 로그 `api`, `audit`, `authenticator`를 켜고 90일 보관합니다. 감사 로그(`audit`)는 컨트롤러·노드의 모든 API 요청을 남깁니다. 로그 스트림의 저장 크기(`storedBytes`)는 압축·지연 반영돼 실제 수집량보다 훨씬 작게 보입니다.
- **조치:** 먼저 `authenticator`만 남기고 7일 보관으로 줄였다가, 비용을 0으로 하려고 모두 껐습니다(`enabled_log_types = []`, `create_cloudwatch_log_group = false`, 로그 그룹 삭제). apply는 클러스터 설정과 로그 그룹만 바꿨고, 애드온 버전은 그대로였습니다(plan에 애드온이 "known after apply"로 보였지만 이미 최신 버전이었음).
- **다시 켤 때:** `enabled_log_types`에 필요한 종류를 넣고 `create_cloudwatch_log_group = true`로 **함께** 바꿉니다. 로그 종류만 켜면 EKS가 만료 없는 로그 그룹을 스스로 만들어 계속 쌓입니다.
- **S3·Loki로 보내면?** 제어 평면 로그는 CloudWatch Logs로만 나오고, 요금 대부분이 CloudWatch 수집 요금이라 다른 곳으로 옮겨 저장해도 줄지 않습니다. pod·노드 로그와 Kubernetes 이벤트는 노드의 수집기로 SSAFY EC2의 Loki에 바로 보낼 수 있어 CloudWatch 요금이 없습니다(별도 작업).
- **다음에는:** 요금은 저장 크기가 아니라 `IncomingBytes`로 봅니다. 감사 로그가 필요한 조사 때만 `audit`을 잠시 더하고 끝나면 뺍니다.

  ```sh
  aws cloudwatch get-metric-statistics --namespace AWS/Logs --metric-name IncomingBytes \
    --dimensions Name=LogGroupName,Value=/aws/eks/gscode/cluster \
    --start-time <시작> --end-time <끝> --period 86400 --statistics Sum
  ```

## 17. 고객 관리 KMS 키를 없애려면 클러스터를 다시 만들어야 함

- **배경:** Terraform EKS 모듈 기본값(`create_kms_key = true`)이 Kubernetes API 데이터 암호화용 고객 관리 KMS 키를 만들어 월 1 USD(신청 예산에 없음)가 붙었습니다. EKS 1.28 이상은 AWS 소유 키로 모든 API 데이터를 무료로 기본 암호화하므로 이 키는 필요 없었습니다.
- **떼어낼 수 없음:** 클러스터에 붙인 키를 끄거나 지우면 API 서버가 부팅하지 못하고 클러스터가 복구할 수 없게 망가집니다([EKS 문서](https://docs.aws.amazon.com/eks/latest/userguide/envelope-encryption.html)). Terraform에서 `create_kms_key = false`, `encryption_config = null`로 바꾸면 클러스터 교체(replace) plan이 나옵니다. 서비스를 열기 전이라 클러스터를 다시 만들었습니다(2026-10-23).
- **교체가 실패한 이유:** 모듈이 클러스터에 `create_before_destroy`를 걸어 새 클러스터를 먼저 만들려 했고, 같은 이름(`gscode`)이라 `ResourceInUseException: Cluster already exists`로 실패했습니다. 실패하기 전에 옛 클러스터의 애드온·OIDC·접근 항목은 이미 지워졌습니다.
- **조치:**
  1. ALB를 먼저 정리했습니다. `gscode-platform` Application과 Ingress를 지워 Load Balancer Controller가 ALB·대상 그룹·보안 그룹을 지우게 했습니다. 클러스터가 먼저 사라지면 이것들이 주인 없이 남습니다.
  2. `terraform destroy -target='module.eks.aws_eks_cluster.this[0]'`로 클러스터와 딸린 것(노드 그룹, 시작 템플릿, Pod Identity 연결)만 지웠습니다(14개).
  3. 전체 `terraform apply`로 새 클러스터를 만들었습니다(22개 생성, KMS 키 삭제 대기). 새 클러스터는 `encryptionConfig`가 없고(AWS 소유 키), 노드는 처음부터 pod 110개였습니다.
  4. kubeconfig를 다시 받고(`--alias gscode-eks`), `bootstrap.sh --yes`로 배포 경로를 다시 설치한 뒤 새 ALB 주소로 DNS를 apply했습니다.
- **KMS 키:** 삭제 대기(`PendingDeletion`, 30일) 동안에는 요금이 없습니다([KMS 요금](https://aws.amazon.com/kms/pricing/)).
- **다음에는:** 클러스터를 새로 만들 때 처음부터 `create_kms_key = false`, `encryption_config = null`입니다(`eks.tf`). 이름이 같은 클러스터를 교체해야 하면 위 순서(ALB 정리 → 클러스터만 destroy → apply)를 따릅니다.

## 18. 플랫폼 앱 첫 운영 배포에서 막힌 곳

플랫폼 앱(인증·배포·운영)을 처음 EKS에 올리면서(2026-10-23, 매뉴얼 10절) 막힌 곳입니다.

> 아래 SAML 관련 행은 당시 구현의 기록입니다. 현재는 [ADR 0037](../02-architecture/adr/0037-entra-oidc-login.md)의 OIDC를 사용합니다. `prod` 기동 실패 시 `AUTH_OIDC_ISSUER_URI`, `AUTH_OIDC_CLIENT_ID`, `AUTH_OIDC_CLIENT_SECRET`, `AUTH_OIDC_REDIRECT_URI`와 차트 `global.oidc`를 확인합니다.

| 증상 | 원인 | 조치 |
| --- | --- | --- |
| 인증 서버가 `헬스체크 토큰은 공백·개행 없는 계측 JWT여야 합니다`로 기동하지 않음 | 헬스체크·Prometheus·지표 수집 토큰을 Terraform 무작위 값으로 넣음. 이 토큰들은 인증 서버가 발급하는 계측 JWT여야 함(ADR 0021) | Parameter Store와 ExternalSecret에서 뺌. 모니터링을 붙일 때 발급해 넣음(비어 있으면 그 기능만 꺼짐) |
| [과거 SAML] 인증 서버가 `SAML 메타데이터, SP 식별자, ACS와 사용자 속성 매핑이 필요합니다`로 기동하지 않음 | OIDC 전환 전 `prod` 프로필은 SAML 속성 매핑도 필수였음 | 당시에는 `global.saml`을 설정했음. 현재 OIDC는 [인증 서버 설정](../../../auth/README.md#운영-설정과-oidc-활성화)을 따르며 별도 사번 클레임 없이 name을 이름(사번)/부서로 파싱함(DB 변경 0013) |
| SSO 로그인이 `http://auth.gscode.co.kr:443/saml2/...`로 이동 | ALB가 TLS를 끝내고 Envoy에 HTTP로 넘기는데, Envoy Gateway 기본값이 ALB가 보낸 `X-Forwarded-Proto: https`를 연결 방식(`http`)으로 덮어씀. `X-Forwarded-Port`(443)는 남아 `http://…:443`이 됨 | `ClientTrafficPolicy`(`clientIPDetection.xForwardedFor.numTrustedHops: 1`)로 ALB를 신뢰하는 한 단계로 둠(`infra/k8s/eks/clienttrafficpolicy.yaml`). 적용 뒤 반영까지 몇 초 걸림 |
| 운영 관리 API가 `플랫폼 JWT를 검증하는 환경에서 가짜 구현이 켜져 있습니다`로 기동하지 않음 | 앱 백업, 공용 DB 관리 계정, 배포 플랫폼 런타임 제어 등이 아직 가짜 구현이고, 운영에서는 완료로 잘못 기록되지 않게 기동을 막음(`FakeImplementationGuard`) | 처음에는 `replicas.opsBackend: 0`으로 두어 `admin.gscode.co.kr` 화면만 열리고 API는 503이었음. S15P31A406-269부터 차트 값 `ops.allowFakes: true`(`OPS_ALLOW_FAKES`)로 가짜를 허용해 1로 띄웠고, S15P31A406-329에서 남은 가짜(백업·테이블 삭제)를 실제 구현으로 바꿔 `false`로 돌림(매뉴얼 10-3) |
| `gscode-platform-apps`가 `Unknown`(`failed to get git client for repo …gscode-deploy-manifests`) | `bootstrap.sh`가 Application을 만든 뒤 배포 정의 저장소 연결 Secret을 만들어, 처음 비교할 때 저장소 인증이 없었음 | Application을 새로고침(`argocd.argoproj.io/refresh=hard`)하면 동기화됨 |
| `db-init.sh`가 `ParameterNotFound` | Git Bash가 `/gscode/prod/...`를 Windows 경로로 바꿔 aws CLI에 넘김 | 스크립트에 `MSYS_NO_PATHCONV=1`. 직접 `aws ssm` 명령을 칠 때도 붙임 |
| `kubectl create secret --from-file=/dev/stdin`이 Windows에서 실패 | Windows용 kubectl은 `/dev/stdin`과 `/tmp` 같은 MSYS 경로를 못 읽음 | 권한 600 임시 파일을 `cygpath -w`로 바꿔 넘기고 바로 지움 |

- 배포 플랫폼의 GitLab 토큰은 `gscode` 그룹 토큰(Maintainer, `api`)입니다. 배포 정의 저장소가 개인 네임스페이스에 있으면 그룹 토큰으로 커밋할 수 없어, 저장소를 `gscode` 그룹으로 옮겼습니다(`gscode/gscode-deploy-manifests`). 템플릿·앱 저장소·배포 정의 저장소가 모두 같은 그룹에 있습니다.
- GitLab 토큰의 역할·권한은 만든 뒤 바꿀 수 없습니다. 읽기 전용(`read_repository`) 토큰에 `api`를 더할 수 없으므로 새로 만듭니다.
