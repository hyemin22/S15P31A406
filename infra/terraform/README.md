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

## 구성도

점선 테두리(`ALB`)는 Terraform이 아니라 클러스터 안의 컨트롤러가 만드는 리소스입니다.

### 1. 전체 구성

```mermaid
flowchart TB
    User([사용자])
    Dev([팀원 · Jenkins])
    Gabia[가비아<br/>gscode.kr 등록]

    subgraph AWS["AWS · us-east-2 (오하이오)"]
        R53[Route 53<br/>gscode.kr]
        ACM[ACM<br/>*.gscode.kr]
        ECR[(ECR<br/>gscode/frontend<br/>gscode/backend)]
        S3[(S3<br/>gscode-artifacts)]
        SM[Secrets Manager<br/>RDS 마스터 비밀번호]

        subgraph VPC["VPC 10.0.0.0/16"]
            ALB[ALB]:::external
            NAT[NAT Gateway]
            EKS[EKS 클러스터<br/>platform · service 노드 그룹]
            RDS[(RDS PostgreSQL 16)]
            S3EP[S3 Gateway Endpoint]
        end
    end

    Gabia -. 네임서버 위임 .-> R53
    User -->|"{앱}.gscode.kr"| R53 --> ALB
    ACM -. HTTPS 인증서 .-> ALB
    ALB --> EKS
    EKS -->|5432| RDS
    RDS -.- SM
    EKS -->|이미지 Pull| ECR
    EKS --> S3EP --> S3
    EKS -->|외부 아웃바운드| NAT
    Dev -->|kubectl · Helm| EKS
    Dev -->|이미지 Push| ECR

    classDef external stroke-dasharray: 5 5
```

### 2. 네트워크 (`network.tf`)

서브넷 CIDR은 `vpc_cidr`에서 `cidrsubnet()`으로 계산합니다. 아래 값은 기본값 `10.0.0.0/16` 기준입니다.

```mermaid
flowchart TB
    IGW[Internet Gateway]

    subgraph VPC["VPC 10.0.0.0/16"]
        direction TB

        subgraph AZA["us-east-2a"]
            direction TB
            PUBA["public 10.0.0.0/24<br/>tag: kubernetes.io/role/elb"]
            PRIA["private 10.0.16.0/20<br/>tag: kubernetes.io/role/internal-elb"]
            DBA["database 10.0.100.0/24"]
        end

        subgraph AZB["us-east-2b"]
            direction TB
            PUBB["public 10.0.1.0/24<br/>tag: kubernetes.io/role/elb"]
            PRIB["private 10.0.32.0/20<br/>tag: kubernetes.io/role/internal-elb"]
            DBB["database 10.0.101.0/24"]
        end

        NAT["NAT Gateway (1개)<br/>public 서브넷 a"]
        PRT["private 라우팅 테이블<br/>0.0.0.0/0 → NAT"]
        S3EP["S3 Gateway Endpoint"]
        DBSG["DB 서브넷 그룹"]
    end

    S3[(Amazon S3)]

    IGW --- PUBA & PUBB
    PUBA --- NAT
    PRIA & PRIB --> PRT
    PRT --> NAT --> IGW
    PRT --> S3EP --> S3
    DBA & DBB --- DBSG
```

| 서브넷 | 들어가는 것 | 인터넷 |
| --- | --- | --- |
| public | NAT Gateway, (Internet-facing) ALB | Internet Gateway로 직접 |
| private | EKS 워커 노드, (Internal) ALB | NAT Gateway로 아웃바운드만 |
| database | RDS | 없음 |

### 3. EKS (`eks.tf`)

```mermaid
flowchart TB
    subgraph CP["EKS 컨트롤 플레인 (AWS 관리)"]
        API["API 엔드포인트 (public)<br/>허용 CIDR: cluster_endpoint_public_access_cidrs"]
        AE["Access Entries<br/>생성자 + cluster_admin_principal_arns<br/>→ AmazonEKSClusterAdminPolicy"]
        ADDON["애드온<br/>vpc-cni · kube-proxy · coredns<br/>eks-pod-identity-agent · aws-ebs-csi-driver"]
    end

    subgraph DP["데이터 플레인 · private 서브넷"]
        subgraph NGP["Node Group: platform"]
            P1["t4g.medium × 1 (1~2대)<br/>배포 플랫폼 Web/API<br/>운영 관리 기능"]
        end
        subgraph NGS["Node Group: service"]
            S1["t4g.medium × 2 (1~3대)<br/>현업 사용자 앱"]
        end
    end

    subgraph IAM["IAM 역할 (Pod Identity)"]
        R1["gscode-ebs-csi<br/>→ kube-system/ebs-csi-controller-sa"]
        R2["gscode-aws-lbc<br/>→ kube-system/aws-load-balancer-controller"]
    end

    API --- AE
    CP --> NGP & NGS
    R1 -.-> ADDON
    R2 -.-> LBC["AWS Load Balancer Controller<br/>(Helm으로 설치 예정)"]
    LBC -.->|Ingress를 보고 생성| ALB[ALB]:::external

    classDef external stroke-dasharray: 5 5
```

- 노드: AL2023 ARM64 AMI, 루트 볼륨 gp3 50GB(암호화)
- 노드 라벨 `gscode.kr/zone=platform` / `gscode.kr/zone=service`로 워크로드를 나눕니다.

### 4. 데이터·이미지·파일 (`rds.tf`, `ecr.tf`, `s3.tf`)

```mermaid
flowchart LR
    NODE["EKS 노드<br/>node security group"]

    subgraph DB["RDS"]
        SG["Security Group gscode-rds<br/>inbound 5432 ← node SG만"]
        RDS[("PostgreSQL 16 · db.t4g.small<br/>gp3 30GB · 암호화<br/>Single-AZ · 백업 7일<br/>DB: gscode / 사용자: gscode_admin")]
        SM["Secrets Manager<br/>마스터 비밀번호 (자동 관리)"]
    end

    subgraph REG["ECR"]
        ECR1[("gscode/frontend")]
        ECR2[("gscode/backend")]
        POL["태그 IMMUTABLE · Push 시 스캔<br/>untagged 7일 후 삭제 · 최근 30개 보관"]
    end

    subgraph OBJ["S3: gscode-artifacts-&lt;account-id&gt;"]
        PFX["source/ · builds/ · logs/ · backups/ · rag/"]
        S3POL["버전 관리 · SSE · 퍼블릭 차단<br/>logs/ 90일 후 삭제<br/>이전 버전 30일 후 삭제"]
    end

    NODE -->|5432| SG --> RDS
    RDS -.- SM
    NODE -->|Pull| ECR1 & ECR2
    ECR1 & ECR2 -.- POL
    NODE -->|Gateway Endpoint| PFX
    PFX -.- S3POL
```

### 5. 도메인·인증서 (`dns.tf`)

```mermaid
sequenceDiagram
    participant TF as Terraform
    participant R53 as Route 53 (gscode.kr)
    participant ACM as ACM (*.gscode.kr, gscode.kr)
    participant G as 가비아

    TF->>R53: 호스팅 영역 생성
    TF->>ACM: 인증서 요청 (DNS 검증)
    TF->>R53: 검증용 CNAME 레코드 생성
    Note over TF: 1차 apply 완료<br/>wait_for_certificate_validation = false
    TF-->>G: route53_name_servers 출력값을 사람이 등록
    G->>R53: 네임서버 위임
    ACM->>R53: CNAME 조회 → 검증 완료
    Note over TF: 2차 apply<br/>wait_for_certificate_validation = true
    TF->>ACM: 검증 완료까지 대기
```

### 6. Terraform state

```mermaid
flowchart LR
    subgraph Local["로컬"]
        BS["bootstrap/<br/>(로컬 state)"]
        PF["platform/<br/>backend.hcl · terraform.tfvars"]
    end
    subgraph AWS["AWS us-east-2"]
        B[("S3: gscode-tfstate-&lt;account-id&gt;<br/>버전 관리 · SSE · prevent_destroy")]
        K["platform/terraform.tfstate<br/>+ .tflock (S3 네이티브 잠금)"]
    end
    BS -->|생성| B
    PF -->|state 저장·잠금| K
    B --- K
```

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
