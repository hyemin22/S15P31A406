# Terraform

GSCode 플랫폼의 AWS 리소스를 코드로 관리합니다. 결정 배경은 [ADR 0003](../../docs/wiki/02-architecture/adr/0003-terraform-iac.md)을 참고합니다.

- 리전: **us-east-2 (오하이오)**
- Terraform `>= 1.10`, AWS Provider `~> 6.0`
- 커뮤니티 모듈: `terraform-aws-modules/vpc` `~> 6.0`, `terraform-aws-modules/eks` `~> 21.0`, `terraform-aws-modules/eks-pod-identity` `~> 2.0`

## 구조

```text
infra/terraform/
├── bootstrap/          # state 저장용 S3 버킷 (계정마다 처음 한 번, 로컬 state)
└── platform/           # 플랫폼 인프라 (S3 원격 state)
    ├── network.tf      #   VPC, 서브넷(public/private/database), NAT 1개, S3 Gateway Endpoint
    ├── eks.tf          #   EKS, Node Group(platform/service), 애드온, Pod Identity
    ├── rds.tf          #   RDS PostgreSQL 16 (비밀번호는 Secrets Manager 관리)
    ├── ecr.tf          #   플랫폼 이미지 저장소 (IMMUTABLE 태그)
    ├── s3.tf           #   아티팩트 버킷 (소스·빌드·로그·백업·RAG 문서)
    └── dns.tf          #   Route 53 호스팅 영역, ACM 와일드카드 인증서
```

## 만드는 리소스

| 리소스 | 사양 | 비고 |
| --- | --- | --- |
| VPC | 2개 AZ, public / private / database 서브넷 | NAT Gateway 1개 (비용 절감) |
| EKS | 클러스터 1개 | API 엔드포인트 public, 허용 CIDR로 제한 |
| Node Group `platform` | t4g.medium × 1 (최대 2), gp3 50GB | 라벨 `gscode.kr/zone=platform` |
| Node Group `service` | t4g.medium × 2 (1~3), gp3 50GB | 라벨 `gscode.kr/zone=service` |
| RDS | PostgreSQL 16, db.t4g.small, gp3 30GB | Single-AZ, 백업 7일 |
| ECR | `gscode/frontend`, `gscode/backend` | 스캔·수명 주기 정책 |
| S3 | `gscode-artifacts-<account-id>` | 버전 관리, `logs/` 90일 후 삭제 |
| Route 53 / ACM | `gscode.kr`, `*.gscode.kr` | DNS 검증 |
| IAM (Pod Identity) | EBS CSI, AWS Load Balancer Controller | |

ALB는 Terraform이 아니라 **AWS Load Balancer Controller**가 Ingress를 보고 만듭니다.
컨트롤러 설치(Helm)와 Internal / Internet-facing 선택은 `infra/helm`에서 다룹니다.

## 사용 방법

> `apply`는 공유 인프라를 바꿉니다. **팀원 확인을 받은 뒤** 실행합니다 (AGENTS.md 보안 규칙).

### 1. 처음 한 번: state 버킷 만들기

```bash
cd infra/terraform/bootstrap
cp terraform.tfvars.example terraform.tfvars   # owner 입력
terraform init
terraform apply
```

출력된 `state_bucket` 값을 기억해 둡니다. bootstrap의 state는 로컬에만 있으므로 잃어버려도 버킷은 남습니다(`prevent_destroy`).

### 2. 플랫폼 인프라

```bash
cd infra/terraform/platform
cp backend.hcl.example backend.hcl             # bucket 이름 입력
cp terraform.tfvars.example terraform.tfvars   # owner, 관리자 ARN, 허용 CIDR 입력
terraform init -backend-config=backend.hcl
terraform plan
terraform apply
```

### 3. 도메인 위임과 인증서 검증

1. `terraform output route53_name_servers`의 네임서버 4개를 가비아 도메인 관리에서 네임서버로 등록합니다.
2. 전파 후 `terraform.tfvars`에 `wait_for_certificate_validation = true`를 넣고 다시 `apply`합니다.

### 4. kubeconfig

```bash
aws eks update-kubeconfig --region us-east-2 --name $(terraform output -raw cluster_name)
```

## 커밋하지 않는 파일

`terraform.tfvars`, `backend.hcl`, `*.tfstate`, `.terraform/`는 `.gitignore`에 들어 있습니다.
계정 ID·IAM ARN·IP 같은 값은 `*.example`에 키 이름과 형식만 적습니다.
`.terraform.lock.hcl`은 provider 버전을 고정하기 위해 **커밋합니다**.

## 비용 줄이기

- 쓰지 않는 기간에는 `service_node_count`, `platform_node_count`의 `desired`를 줄입니다.
- EKS 컨트롤 플레인과 NAT Gateway는 노드를 줄여도 계속 과금됩니다. 장기간 쓰지 않으면 `terraform destroy`를 팀과 논의합니다(RDS 삭제 보호를 먼저 해제해야 합니다).
