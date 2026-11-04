# 팀원 AWS CLI 세팅 매뉴얼

팀원 PC에 프로젝트 AWS 계정용 AWS CLI 프로필 `gscode`를 세팅하는 순서입니다. 이 프로필은 [AWS 인프라 구축 매뉴얼](aws-infra-setup.md), [AWS 비용 점검 스킬](../../../.claude/skills/aws-cost-check/SKILL.md)과 같은 저장소 문서·스크립트에서 `--profile gscode`, `AWS_PROFILE=gscode`라는 이름으로 씁니다.

| 항목 | 값 |
| --- | --- |
| 프로필 이름 | `gscode` |
| 리전 | `us-east-2` |
| 출력 형식 | `json` |
| 인증 방식 | IAM 사용자 액세스 키 |
| EKS 클러스터 이름 | `gscode` |

## 0. 전체 흐름

| 단계 | 하는 일 | 누가 |
| --- | --- | --- |
| [1](#1-액세스-키-발급) | 팀원 전용 IAM 사용자와 액세스 키 발급 | 이미 세팅된 팀원 |
| [2](#2-aws-cli-설치) | AWS CLI v2 설치 | 새 팀원 |
| [3](#3-gscode-프로필-만들기) | `gscode` 프로필 만들기 | 새 팀원 |
| [4](#4-연결-확인) | 연결 확인 | 새 팀원 |
| [5](#5-기본-프로필로-쓰기-선택) | 기본 프로필로 쓰기(선택) | 새 팀원 |
| [6](#6-eks-연결-선택) | EKS 연결(선택) | 새 팀원, 이미 세팅된 팀원 |

## 1. 액세스 키 발급

이미 세팅된 팀원이 새 팀원 전용 IAM 사용자를 만들어 줍니다. 쓰고 있는 키를 그대로 넘기지 않습니다.

- 키를 같이 쓰면 CloudTrail에서 누가 무엇을 했는지 구분되지 않습니다.
- 키가 유출되거나 교체할 때 함께 쓰는 사람 모두가 다시 세팅해야 합니다.
- 팀원이 빠질 때 그 사람 키만 끌 수 없습니다.

지금 팀원 CLI 사용자는 `cli-user`, `cli-user-2`처럼 이름을 붙이고 `AdministratorAccess`를 직접 연결해 씁니다(인프라 작업에 IAM 생성 권한이 필요해서입니다, [구축 매뉴얼 1단계](aws-infra-setup.md#계정과-권한)). 아래는 IAM 사용자를 만드는 명령이므로 **팀원 확인을 받은 뒤** 실행합니다(AGENTS.md 보안 규칙).

```sh
aws iam list-users --profile gscode --query 'Users[].UserName' --output text   # 이미 있는 이름 확인
aws iam create-user --profile gscode --user-name <새 사용자 이름>
aws iam attach-user-policy --profile gscode --user-name <새 사용자 이름> \
  --policy-arn arn:aws:iam::aws:policy/AdministratorAccess
aws iam create-access-key --profile gscode --user-name <새 사용자 이름>
```

- `create-access-key` 결과의 `AccessKeyId`와 `SecretAccessKey`를 새 팀원에게 전달합니다. 비밀 액세스 키는 이때 한 번만 보이므로 놓치면 키를 지우고 다시 만듭니다.
- 키는 저장소·이슈·MR·팀 채팅방에 평문으로 남기지 않습니다. 1회용 공유 링크처럼 열어 본 뒤 사라지는 방식으로 전달하고, 전달이 끝나면 터미널 출력을 지웁니다.

## 2. AWS CLI 설치

**Windows** (PowerShell)

```powershell
winget install -e --id Amazon.AWSCLI
```

**macOS**

```sh
brew install awscli
```

설치한 뒤 터미널을 새로 열고 버전을 확인합니다. `aws-cli/2.`로 시작하면 됩니다.

```sh
aws --version
```

Windows에서 이미 열려 있던 Git Bash는 바뀐 PATH를 모릅니다. 새로 열거나 `export PATH="$PATH:/c/Program Files/Amazon/AWSCLIV2"`로 더합니다.

## 3. gscode 프로필 만들기

```sh
aws configure --profile gscode
```

물어보는 순서대로 넣습니다.

```text
AWS Access Key ID [None]: <1단계에서 받은 AccessKeyId>
AWS Secret Access Key [None]: <1단계에서 받은 SecretAccessKey>
Default region name [None]: us-east-2
Default output format [None]: json
```

값은 아래 두 파일에 저장됩니다. `credentials`에는 비밀 액세스 키가 평문으로 있으므로 다른 사람과 공유하거나 백업 폴더에 올리지 않습니다.

| 파일 | Windows | macOS·Linux | 내용 |
| --- | --- | --- | --- |
| `config` | `%USERPROFILE%\.aws\config` | `~/.aws/config` | `[profile gscode]` 리전, 출력 형식 |
| `credentials` | `%USERPROFILE%\.aws\credentials` | `~/.aws/credentials` | `[gscode]` 액세스 키 |

## 4. 연결 확인

```sh
aws sts get-caller-identity --profile gscode
```

`Arn`이 `arn:aws:iam::<계정 ID>:user/<1단계 사용자 이름>`이면 세팅이 끝난 것입니다. 이 ARN은 6단계에서 EKS 권한을 줄 때 씁니다.

## 5. 기본 프로필로 쓰기 (선택)

매번 `--profile gscode`를 붙이지 않으려면 `AWS_PROFILE`을 지정합니다.

```powershell
$env:AWS_PROFILE = "gscode"   # Windows PowerShell, 지금 창에만
setx AWS_PROFILE gscode       # Windows, 새로 여는 터미널부터 계속
```

```sh
export AWS_PROFILE=gscode     # macOS·Git Bash. 계속 쓰려면 ~/.zshrc 또는 ~/.bashrc에 추가
```

다른 AWS 계정도 같이 쓰는 PC라면 기본값으로 두지 말고 명령마다 `--profile gscode`를 붙이는 편이 안전합니다.

## 6. EKS 연결 (선택)

`kubectl`·Lens로 운영 클러스터를 보려면 kubeconfig를 만듭니다. kubeconfig에 프로필이 들어가야 `AWS_PROFILE` 없이 켠 Lens에서도 동작합니다.

```sh
aws eks update-kubeconfig --profile gscode --region us-east-2 --name gscode --alias gscode-eks
kubectl --context gscode-eks -n gscode get pods
```

`kubectl`이 동작하려면 두 가지가 더 필요하고, 둘 다 이미 세팅된 팀원이 Terraform으로 바꿉니다.

| 필요한 것 | 없을 때 증상 | 바꾸는 곳 |
| --- | --- | --- |
| 새 팀원의 공인 IP가 EKS API 허용 목록에 있음 | 오류 없이 시간 초과(`i/o timeout`) | `cluster_endpoint_public_access_cidrs`, [구축 매뉴얼 14절](aws-infra-setup.md#eks-api에-ip-더하기) |
| 4단계의 IAM ARN이 EKS 관리자 목록에 있음 | `You must be logged in to the server` | `cluster_admin_principal_arns`, [구축 매뉴얼 4단계](aws-infra-setup.md#4-플랫폼-인프라-platform) |

공인 IP는 `curl -s https://checkip.amazonaws.com`으로 확인합니다.

EKS 관리자 목록은 IAM 사용자 **ARN**으로 등록됩니다. IAM 사용자 이름을 바꾸면(`aws iam update-user --new-user-name`) 키는 그대로 쓰여도 ARN이 바뀌어 `kubectl`이 `Unauthorized`로 막히므로, 새 ARN을 다시 등록하고 옛 ARN 항목은 지웁니다.

접근 정책이 `AmazonEKSAdminPolicy`면 Namespace 안의 자원(pod·Secret 등)은 다룰 수 있지만 노드 목록(`kubectl get nodes`)은 `forbidden`입니다. 위 확인 명령이 `get pods`인 이유입니다.

### 운영 DB 조회 (임시 psql 파드)

운영 RDS는 VPC 밖에서 직접 연결할 수 없어, 클러스터 안에 임시 psql 파드를 띄워 앱 계정 `gscode_app`으로 접속합니다. **Git Bash**에서 실행합니다(PowerShell에서는 JSON 따옴표가 깨집니다). RDS 주소는 AWS CLI로 읽으므로 저장소에 적지 않습니다.

```sh
export AWS_PROFILE=gscode
RDS_HOST=$(aws rds describe-db-instances --region us-east-2 --db-instance-identifier gscode \
  --query 'DBInstances[0].Endpoint.Address' --output text)

kubectl --context gscode-eks -n gscode run psql --rm -it --restart=Never --image=postgres:16-alpine --overrides='{
  "spec": {"nodeSelector": {"gscode.kr/zone": "platform"}, "containers": [{
    "name": "psql", "image": "postgres:16-alpine", "stdin": true, "tty": true,
    "command": ["psql", "host='"$RDS_HOST"' dbname=gscode user=gscode_app sslmode=require"],
    "env": [
      {"name": "PGPASSWORD", "valueFrom": {"secretKeyRef": {"name": "db-app", "key": "password"}}},
      {"name": "PGOPTIONS", "value": "-c default_transaction_read_only=on"}
    ]}]}}'
```

- 읽기 전용 세션입니다(`PGOPTIONS`). `\q`로 나가면 파드도 지워지고, 프롬프트가 보이지 않으면 Enter를 한 번 누릅니다.
- 파드가 남아 `AlreadyExists`가 나면 `kubectl --context gscode-eks -n gscode delete pod psql`로 지우고 다시 실행합니다.
- 조회 결과는 컨테이너 로그로 Loki에 남을 수 있으니 개인정보가 담긴 테이블은 필요한 컬럼만 조회합니다.
- 앱 전용 DB(`app_<앱 ID>_<번호>`)는 이 방법으로 접속할 수 없고, 운영 관리 서비스 상세의 「앱 DB」 SQL 콘솔을 씁니다.
- 데이터 수정, 마스터 계정 접속, 문제 해결은 [인프라 README 「RDS 접속」](../../../infra/terraform/README.md#5-rds-접속)을 따릅니다.

## 7. 문제 해결

| 증상 | 원인 | 조치 |
| --- | --- | --- |
| `aws: command not found`, `'aws'은(는) ... 아닙니다` | 설치 전에 연 터미널이라 PATH가 반영되지 않음 | 터미널을 새로 엶. Git Bash는 2단계의 PATH 추가 |
| `The config profile (gscode) could not be found` | 프로필 이름이 다르거나 3단계를 하지 않음 | `aws configure list-profiles`로 이름 확인 |
| `InvalidClientTokenId`, `SignatureDoesNotMatch` | 키를 잘못 붙여 넣었거나 지워진 키 | 3단계를 다시 실행. 계속되면 1단계에서 키를 새로 발급 |
| Lens에서 `executable aws not found` | AWS CLI 설치 전에 켠 Lens | Lens를 완전히 종료한 뒤 다시 켬([트러블슈팅 기록 12번](aws-infra-troubleshooting.md#12-그-밖에)) |
| Git Bash에서 `/gscode/...` 같은 SSM 경로가 `C:/Program Files/Git/gscode/...`로 바뀜 | Git Bash의 경로 자동 변환 | 명령 앞에 `MSYS_NO_PATHCONV=1`을 붙임 |
| 어제까지 되던 `kubectl`이 `You must be logged in to the server (Unauthorized)` | IAM 사용자 이름이 바뀌어 EKS 관리자 목록이 옛 ARN을 가리킴 | 새 ARN을 EKS 관리자 목록에 다시 등록(6단계) |
| `kubectl get nodes`가 `nodes is forbidden` | 접근 정책이 `AmazonEKSAdminPolicy`(Namespace 자원만) | `-n gscode get pods`로 확인. psql 파드에는 영향 없음 |

## 8. 키 교체와 회수

키를 교체하거나 팀원이 빠질 때는 이미 세팅된 팀원이 아래처럼 처리합니다. 이 명령도 팀원 확인을 받은 뒤 실행합니다.

```sh
aws iam list-access-keys --profile gscode --user-name <사용자 이름>                         # 키 ID 확인
aws iam update-access-key --profile gscode --user-name <사용자 이름> --access-key-id <키 ID> --status Inactive   # 먼저 끄기
aws iam delete-access-key --profile gscode --user-name <사용자 이름> --access-key-id <키 ID>                     # 문제 없으면 지우기
```

- 교체할 때는 1단계의 `create-access-key`로 새 키를 만들고, 새 팀원이 3단계를 다시 실행해 동작을 확인한 뒤 옛 키를 끕니다. IAM 사용자 하나에는 키를 두 개까지 만들 수 있습니다.
- 팀원이 빠지면 키를 지우고, EKS 관리자 목록·EKS API 허용 목록에서도 그 팀원의 ARN과 IP를 뺍니다([구축 매뉴얼 14절](aws-infra-setup.md#14-ip-접근-제한)).
