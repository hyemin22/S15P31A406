# Terraform

> **운영 종료(2026-11-20)**: 이 코드로 만든 자원과 state 버킷은 모두 삭제했습니다([운영 AWS 종료 기록](../../docs/wiki/03-conventions/aws-teardown-2026-11.md)). 다시 올리려면 bootstrap부터 새로 실행합니다.

GSCode 플랫폼의 **AWS (프로젝트) 계정** 리소스를 코드로 관리합니다. 결정 배경은 [ADR 0003](../../docs/wiki/02-architecture/adr/0003-terraform-iac.md)을, 전체 아키텍처는 [시스템 아키텍처](../../docs/wiki/02-architecture/system-architecture.md#3-인프라-아키텍처)를 참고합니다.

SSAFY 계정의 EC2(Jenkins, ClickHouse, Prometheus, Loki)와 GS칼텍스 계정(S3 비즈니스 데이터, Athena)은 이 코드의 범위가 아닙니다.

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
    ├── rds.tf          #   RDS PostgreSQL 16 (마스터 비밀번호는 write-only, Parameter Store에 저장), 전용 파라미터 그룹(pgaudit), 로그 내보내기
    ├── app-db.tf       #   앱 전용 DB: 공용 IAM 역할(Pod Identity 세션 태그), 배포 플랫폼·운영 관리 정책, RDS 경보(SNS 이메일)
    ├── secrets.tf      #   운영 앱 비밀값(Parameter Store), External Secrets Pod Identity
    ├── ecr.tf          #   플랫폼 이미지 저장소, 사용자 앱 저장소 자동 생성 템플릿
    ├── jenkins.tf      #   Jenkins(SSAFY EC2)의 ECR Push용 IAM 사용자
    ├── s3.tf           #   용도별 S3 버킷 (운영 관리 / 가이드라인 문서), 파드 접근 권한
    └── dns.tf          #   Route 53 호스팅 영역, ACM 와일드카드 인증서
```

## 만드는 리소스

| 리소스 | 사양 | 비고 |
| --- | --- | --- |
| VPC | 2개 AZ, public / private / database 서브넷 | NAT Gateway 1개 (비용 절감) |
| EKS | 클러스터 1개 | API 엔드포인트 public, 허용 CIDR로 제한 |
| Node Group `platform` | t4g.medium 1~3대(Cluster Autoscaler), 노드당 pod 110, gp3 50GB | 라벨 `gscode.kr/zone=platform`. 챌린지 측정 때만 `challenge_mode = true`로 최대 5([절차](../../docs/wiki/03-conventions/challenge-capacity-runbook.md)) |
| Node Group `service` | t4g.medium 1~3대(Cluster Autoscaler), 노드당 pod 110, gp3 50GB | 라벨 `gscode.kr/zone=service` |
| RDS | PostgreSQL 16, db.t4g.small(챌린지 측정 때만 `challenge_mode`로 db.t4g.medium), gp3 30GB | Single-AZ, 백업 7일, 저장공간 자동 확장 없음. IAM 인증 켬, 파라미터 그룹 `gscode-postgres16`(pgaudit, 느린 쿼리 1초), `postgresql` 로그를 CloudWatch Logs로 30일 |
| 앱 전용 DB 권한 | IAM 역할 `gscode-app-db-connect`(`app-db.tf`) | 앱 pod가 `<Namespace>.<ServiceAccount>`와 같은 DB 사용자에만 IAM 토큰으로 접속. 배포 플랫폼이 Pod Identity 연결을 만듦([ADR 0035](../../docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md)) |
| 경보 | SNS `gscode-ops-alerts`, CloudWatch 경보 3개 | RDS 남은 공간 10GB·5GB 아래, 연결 수 150 초과. `alarm_emails`로 받음 |
| ECR 플랫폼 | `gscode/auth`, `gscode/deployment-backend` 등 5개(`ecr_repositories`) | IMMUTABLE 태그, Push 시 스캔, 수명 주기 정책(untagged 7일 후 삭제, 최근 10개 보관 `platform_ecr_keep_images`) |
| ECR 사용자 앱 | `apps/<앱 이름>` (생성 템플릿) | Jenkins가 처음 Push할 때 자동 생성. 수명 주기 정책은 `release-` 태그 보존, untagged 7일 후 삭제, 최근 30개 보관 |
| S3 운영 관리 | `gscode-ops-<account-id>` | 로그·앱 DB 백업·소스 아카이브·빌드 산출물, `logs/` 90일 후 삭제 |
| S3 가이드라인 문서 | `gscode-guides-<account-id>` | 개발 가이드라인 문서, RAG 문서 원본 |
| S3 정적 앱 | `gscode-static-<account-id>` (`static.tf`) | 정적 앱 빌드 결과(`<앱 Job>/sha256-<digest>/`). 퍼블릭 차단, 읽기는 정적 게이트웨이 역할(`static_gateway_pod_identity`, 서명 사이드카, ADR 0054)이 S3 Gateway VPC 엔드포인트를 거친 요청만, HTTPS만. 버전 관리 없음(경로가 digest라 덮어쓰지 않음) |
| Route 53 / ACM | `gscode.co.kr`, `*.gscode.co.kr` | DNS 검증. `gateway_alb_dns_name`을 넣으면 두 주소를 Gateway ALB로 보내는 A(alias) 레코드도 만듦 |
| IAM (Pod Identity) | EBS CSI, AWS Load Balancer Controller, 버킷별 S3 접근 | 파드용 서비스 계정 |
| IAM 사용자 `gscode-jenkins` | ECR Push, 정적 앱 버킷 업로드(지우기 없음) | Jenkins용 서비스 계정. 액세스 키는 Terraform 밖에서 발급 |

ALB는 Terraform이 아니라 **AWS Load Balancer Controller**가 Ingress를 보고 만듭니다.
컨트롤러 설치(Helm)와 Gateway Ingress(Internet-facing)는 [`infra/k8s/eks`](../k8s/README.md)에서 다룹니다. ALB가 생긴 뒤 그 주소를 `gateway_alb_dns_name`에 넣고 다시 apply하면 앱 주소 레코드가 생깁니다.

앱 배포는 클러스터 안의 **Argo CD**가 합니다. Jenkins는 이미지를 ECR에 Push까지만 하므로 EKS 권한을 받지 않습니다.
Argo CD 설치도 Helm으로 하며, Terraform은 노드와 권한만 준비합니다.

## 구성도

점선 테두리(`ALB`)는 Terraform이 아니라 클러스터 안의 컨트롤러가 만드는 리소스입니다.

### 1. 전체 구성

```mermaid
flowchart TB
    User([현업자 · 관리자])
    Dev([팀원<br/>개발자용 계정])
    subgraph SSAFY["AWS (SSAFY) · EC2 · Terraform 범위 밖"]
        JK[Jenkins CI]
        MON[(ClickHouse · Prometheus · Loki)]
    end
    Gabia[가비아<br/>gscode.co.kr 등록]

    subgraph AWS["AWS · us-east-2 (오하이오)"]
        R53[Route 53<br/>gscode.co.kr]
        ACM[ACM<br/>*.gscode.co.kr]
        ECR[(ECR<br/>gscode/auth · deployment-* · ops-*<br/>apps/*)]
        S3[(S3<br/>gscode-ops<br/>gscode-guides)]
        SM[SSM Parameter Store<br/>/gscode/prod 비밀값]

        subgraph VPC["VPC 10.0.0.0/16"]
            ALB[ALB]:::external
            NAT[NAT Gateway]
            EKS[EKS 클러스터<br/>platform: 인증 서버 · 운영 관리 · 배포 플랫폼 · Argo CD<br/>service: 사용자 앱]
            RDS[(RDS PostgreSQL 16)]
            S3EP[S3 Gateway Endpoint]
        end
    end

    Gabia -. 네임서버 위임 .-> R53
    User -->|"auth · admin · gscode.co.kr · {앱}.gscode.co.kr"| R53 --> ALB
    ACM -. HTTPS 인증서 .-> ALB
    ALB --> EKS
    EKS -->|5432| RDS
    RDS -.- SM
    EKS -->|이미지 Pull| ECR
    EKS --> S3EP --> S3
    EKS -->|외부 아웃바운드| NAT
    NAT -->|방문·메트릭·오류 로그| MON
    Dev -->|Terraform · kubectl| EKS
    JK -->|"이미지 Push (IAM 사용자 gscode-jenkins)"| ECR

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
        DBRT["database 라우팅 테이블<br/>VPC 내부(local) 경로만<br/>IGW · NAT 경로 없음"]
        DBACL["database NACL<br/>in: private → 5432<br/>out: private ← 1024-65535<br/>그 밖은 모두 거부"]
        DBSG["DB 서브넷 그룹"]
    end

    S3[(Amazon S3)]

    IGW --- PUBA & PUBB
    PUBA --- NAT
    PRIA & PRIB --> PRT
    PRT --> NAT --> IGW
    PRT --> S3EP --> S3
    DBA & DBB --- DBSG
    DBA & DBB --> DBRT
    DBA & DBB -.- DBACL
    PRIA & PRIB -->|5432만| DBACL
```

| 서브넷 | 들어가는 것 | 인터넷 |
| --- | --- | --- |
| public | NAT Gateway, (Internet-facing) ALB | Internet Gateway로 직접 |
| private | EKS 워커 노드, (Internal) ALB | NAT Gateway로 아웃바운드만 |
| database | RDS | **없음.** 전용 라우팅 테이블에 IGW·NAT 경로가 없고, NACL이 private 서브넷의 5432만 허용 |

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
            P1["t4g.medium 1~3대 (자동 확장)<br/>인증 서버 · 운영 관리<br/>배포 플랫폼 · Argo CD"]
        end
        subgraph NGS["Node Group: service"]
            S1["t4g.medium 1~3대 (자동 확장)<br/>현업 사용자 앱"]
        end
    end

    subgraph IAM["IAM 역할 (Pod Identity)"]
        R1["gscode-ebs-csi<br/>→ kube-system/ebs-csi-controller-sa"]
        R2["gscode-aws-lbc<br/>→ kube-system/aws-load-balancer-controller"]
        R3["gscode-s3-ops<br/>→ gscode/gscode-ops"]
        R4["gscode-s3-guides<br/>→ gscode/gscode-platform"]
    end

    API --- AE
    CP --> NGP & NGS
    R1 -.-> ADDON
    R3 & R4 -.->|S3 조회·업로드·다운로드| P1
    R2 -.-> LBC["AWS Load Balancer Controller<br/>(Helm으로 설치 예정)"]
    LBC -.->|Ingress를 보고 생성| ALB[ALB]:::external

    classDef external stroke-dasharray: 5 5
```

- 노드: AL2023 ARM64 AMI, 루트 볼륨 gp3 50GB(암호화)
- 노드 라벨 `gscode.kr/zone=platform` / `gscode.kr/zone=service`로 워크로드를 나눕니다.
- API 엔드포인트는 `cluster_endpoint_public_access_cidrs`에 넣은 IP에서만 받습니다. 팀원 IP를 더하는 방법과 이유는 [AWS 인프라 구축 매뉴얼 14절](../../docs/wiki/03-conventions/aws-infra-setup.md#14-ip-접근-제한)에 있습니다.

### 4. 데이터·이미지·파일 (`rds.tf`, `ecr.tf`, `s3.tf`)

```mermaid
flowchart LR
    NODE["EKS 노드<br/>node security group"]

    subgraph DB["RDS"]
        SG["Security Group gscode-rds<br/>inbound 5432 ← node SG만"]
        RDS[("PostgreSQL 16 · db.t4g.small<br/>gp3 30GB · 암호화<br/>Single-AZ · 백업 7일<br/>DB: gscode / 사용자: gscode_admin")]
        SM["Parameter Store<br/>마스터·gscode_app 비밀번호"]
    end

    subgraph REG["ECR"]
        ECR1[("gscode/auth · deployment-* · ops-*")]
        ECR2[("apps/&lt;앱 이름&gt;")]
        POL["태그 IMMUTABLE · Push 시 스캔 · untagged 7일 후 삭제<br/>플랫폼: 최근 10개 보관<br/>앱: release- 태그 보존 · 최근 30개 보관"]
    end

    subgraph OBJ["S3 (공통: 버전 관리 · SSE · 퍼블릭 차단 · 이전 버전 30일 후 삭제)"]
        OPS[("gscode-ops-&lt;account-id&gt;<br/>logs/ · backups/ · source/ · builds/<br/>logs/ 90일 후 삭제")]
        GUI[("gscode-guides-&lt;account-id&gt;<br/>guides/ · rag/")]
    end

    NODE -->|5432| SG --> RDS
    RDS -.- SM
    NODE -->|Pull| ECR1 & ECR2
    ECR1 & ECR2 -.- POL
    NODE -->|Gateway Endpoint| OPS & GUI
```

#### 파드의 S3 접근

버킷마다 IAM 역할을 하나씩 두고, Pod Identity로 각 파드의 서비스 계정에 연결합니다.
파드는 자기 용도의 버킷에만 접근하며, 액세스 키를 파드에 넣지 않습니다.

| 버킷 | 용도 | IAM 역할 | 접근하는 파드 (namespace/serviceAccount) |
| --- | --- | --- | --- |
| `gscode-ops-<account-id>` | 운영 관리: 배포 로그(`logs/`), 중지 전 앱 DB 백업(`backups/`), 소스 아카이브(`source/`), 빌드 산출물(`builds/`) | `gscode-s3-ops` | 운영 관리 `gscode/gscode-ops` |
| `gscode-guides-<account-id>` | 배포 플랫폼: 개발 가이드라인 문서(`guides/`), 거버넌스 RAG 문서 원본(`rag/`) | `gscode-s3-guides` | 배포 플랫폼 `gscode/gscode-platform` |
| `gscode-static-<account-id>` | 정적 앱 파일 읽기만(`s3:GetObject`, VPC 엔드포인트 조건). 버킷 정책도 이 역할만 허용(`static.tf`, [ADR 0054](../../docs/wiki/02-architecture/adr/0054-static-gateway-signed-s3-read.md)) | `gscode-static-gateway` | 정적 게이트웨이의 서명 사이드카 `gscode-gateway/static-gateway` |

```mermaid
flowchart LR
    subgraph NS["namespace: gscode"]
        O["운영 관리 파드<br/>serviceAccountName: gscode-ops"]
        P["배포 플랫폼 파드<br/>serviceAccountName: gscode-platform"]
    end
    AG["eks-pod-identity-agent<br/>(노드마다 실행)"]
    RO["IAM 역할 gscode-s3-ops"]
    RG["IAM 역할 gscode-s3-guides"]
    BO[("S3: gscode-ops")]
    BG[("S3: gscode-guides")]

    O & P -->|임시 자격 증명 요청| AG
    AG -->|AssumeRole| RO & RG
    O -->|"List · Get · Put"| BO
    P -->|"List · Get · Put"| BG
    RO -. 권한 .-> BO
    RG -. 권한 .-> BG
```

두 역할의 권한은 같고, 대상 버킷만 다릅니다.

| 권한 | 대상 | 용도 |
| --- | --- | --- |
| `s3:ListBucket`, `s3:GetBucketLocation` | 버킷 | 파일 목록 조회 |
| `s3:GetObject`, `s3:GetObjectVersion` | `버킷/*` | 다운로드 (이전 버전 포함) |
| `s3:PutObject`, `s3:AbortMultipartUpload`, `s3:ListMultipartUploadParts` | `버킷/*` | 업로드 (대용량 멀티파트 포함) |

- 삭제 권한은 주지 않습니다. 오래된 파일은 수명 주기 정책이 정리합니다.
- 파드는 위 서비스 계정을 써야 합니다. Helm 차트에서 ServiceAccount를 만들고 Deployment에 `serviceAccountName`을 지정합니다(어노테이션은 필요 없습니다).
- AWS SDK(Java/Kotlin v2)는 기본 자격 증명 체인으로 Pod Identity를 자동 인식합니다. 버킷 이름은 `terraform output s3_buckets` 값을 환경 변수로 넘깁니다.
- 네임스페이스·서비스 계정을 바꾸거나 버킷에 접근할 파드를 추가하려면 `s3_bucket_access` 변수를 고칩니다.

### 5. 도메인·인증서 (`dns.tf`)

ACM 인증서는 기본 도메인, `*.gscode.co.kr`, `*.dev.gscode.co.kr`을 포함합니다. 공개 주소는 `{앱명}.gscode.co.kr`, 개발 주소는 `{앱명}.dev.gscode.co.kr`이며 단일 레벨 와일드카드가 중첩 개발 주소를 포함하지 않으므로 개발 영역의 SAN이 필요합니다. 도메인을 설정으로 바꾸면 같은 규칙을 적용합니다. 인증서 갱신·ALB 연결과 개발 영역 DNS 라우팅은 실제 인프라 적용 시 함께 확인합니다.

```mermaid
sequenceDiagram
    participant TF as Terraform
    participant R53 as Route 53 (gscode.co.kr)
    participant ACM as ACM (*.gscode.co.kr, gscode.co.kr)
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

### 5. RDS 접속

RDS는 VPC 밖에서 직접 연결할 수 없습니다. 아래 네 겹으로 막습니다.

| 겹 | 설정 | 위치 |
| --- | --- | --- |
| 1 | `publicly_accessible = false`: 퍼블릭 IP·DNS 없음 | `rds.tf` |
| 2 | database 서브넷 전용 라우팅 테이블: IGW·NAT 경로 없음 (precondition으로 강제) | `network.tf`, `rds.tf` |
| 3 | database 서브넷 NACL: private 서브넷 → 5432와 그 응답만 허용 | `network.tf` |
| 4 | 보안 그룹: EKS 노드 보안 그룹 → 5432만 허용, egress 없음 | `rds.tf` |

```mermaid
flowchart LR
    X([인터넷 · 로컬 PC]) -. 경로 없음 .-x RDS
    subgraph VPC
        subgraph PRI["private 서브넷"]
            POD["플랫폼 파드"]
            DBG["임시 psql 파드"]
        end
        subgraph DBN["database 서브넷 (NACL)"]
            RDS[("RDS<br/>SG: node SG → 5432")]
        end
    end
    DEV([개발자]) -->|"kubectl (EKS API)"| DBG
    POD -->|5432| RDS
    DBG -->|5432| RDS
```

개발자가 DB를 직접 봐야 할 때는 클러스터 안에 임시 파드를 띄워 접속합니다. 비밀번호는 SSM Parameter Store(`secrets.tf`)에 있습니다.

- 앱 전용 계정 `gscode_app`(테이블 소유자): `/gscode/prod/db/app-password`. `gscode` Namespace의 Secret `db-app`에도 있으므로, 평소 조회는 이 계정으로 합니다.
- 마스터 계정 `gscode_admin`: `/gscode/prod/rds/master-password`(`terraform output -raw rds_master_password_parameter`). 계정·권한·스키마 작업에만 씁니다.
- 앱 DB 계정(`app-<ID>.<env>-<rw|admin>`)과 DB 제공 계정(`gscode_app_provisioner`)은 비밀번호가 없고 IAM 토큰으로만 로그인합니다([ADR 0035](../../docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md)). 사람이 볼 때는 마스터 계정을 쓰거나 포털·운영 관리의 SQL 콘솔을 씁니다.

#### 임시 psql 파드로 조회하기

명령은 **Git Bash**에서 실행합니다. PowerShell에서는 `--overrides`의 JSON 따옴표가 깨집니다.
로컬 Kubernetes(`docker-desktop`)를 기본 컨텍스트로 쓰는 경우가 많으므로, 운영 클러스터는 컨텍스트 이름을 정해 두고 명령마다 `--context`로 지정합니다.

아래 명령은 Terraform 폴더가 아니어도 어디서나 그대로 복사해 실행할 수 있습니다. 클러스터 이름은 `gscode`이고, RDS 주소는 AWS CLI로 읽어 저장소에 적지 않습니다.

```bash
# 1. 운영 클러스터 컨텍스트를 gscode-eks라는 이름으로 받기 (한 번만)
export AWS_PROFILE=gscode
aws eks update-kubeconfig --region us-east-2 --name gscode --alias gscode-eks

# 2. 접속 확인: gscode Namespace의 pod 목록이 나오면 됩니다
kubectl --context gscode-eks -n gscode get pods
```

```bash
# 3. RDS 주소를 셸 변수에 넣기 (터미널을 새로 열면 다시 실행)
RDS_HOST=$(aws rds describe-db-instances --region us-east-2 --db-instance-identifier gscode \
  --query 'DBInstances[0].Endpoint.Address' --output text)

# 4. gscode_app으로 psql 실행 (\q로 나가면 파드가 삭제됩니다)
#    비밀번호는 Secret에서 바로 읽어 화면에 나오지 않습니다.
#    PGOPTIONS로 읽기 전용 세션을 열어 실수로 실행한 INSERT·UPDATE·DELETE·DDL을 거부합니다.
kubectl --context gscode-eks -n gscode run psql --rm -it --restart=Never --image=postgres:16-alpine --overrides='{
  "spec": {"nodeSelector": {"gscode.kr/zone": "platform"}, "containers": [{
    "name": "psql", "image": "postgres:16-alpine", "stdin": true, "tty": true,
    "command": ["psql", "host='"$RDS_HOST"' dbname=gscode user=gscode_app sslmode=require"],
    "env": [
      {"name": "PGPASSWORD", "valueFrom": {"secretKeyRef": {"name": "db-app", "key": "password"}}},
      {"name": "PGOPTIONS", "value": "-c default_transaction_read_only=on"}
    ]}]}}'
```

- `gscode=>` 프롬프트가 나오면 SQL을 입력합니다(예: `SELECT app_id, status, env, name FROM app_database ORDER BY app_database_id DESC LIMIT 10;`). 프롬프트가 보이지 않으면 Enter를 한 번 누릅니다.
- `host='"$RDS_HOST"'`의 따옴표는 JSON 안에 셸 변수를 넣기 위한 것이므로 그대로 둡니다.
- 데이터를 고쳐야 할 때만 `PGOPTIONS` 줄과 그 앞 줄 끝의 쉼표를 지우고, 스키마 변경은 [db-changes](../../docs/wiki/02-architecture/db-changes/README.md) 절차를 따릅니다.
- 연결이 끊겨 파드가 남으면 다음 실행이 `AlreadyExists`로 실패합니다. `kubectl --context gscode-eks -n gscode delete pod psql`로 지우고 다시 실행합니다.
- **조회 결과가 로그로 남을 수 있습니다.** psql 화면 출력은 컨테이너 로그가 되고, 운영에서는 Fluent Bit가 `gscode` Namespace의 컨테이너 로그를 Loki로 보냅니다. 회원 정보처럼 개인정보가 담긴 테이블은 필요한 컬럼만 조회합니다. 비밀번호는 Secret에서 읽으므로 남지 않습니다.

| 증상 | 원인 | 조치 |
| --- | --- | --- |
| `You must be logged in to the server (Unauthorized)` | 내 IAM 사용자가 EKS 접근 항목에 없음. IAM 사용자 **이름을 바꿔도** 접근 항목은 옛 ARN을 가리켜 이렇게 됨 | 새 ARN으로 접근 항목을 다시 등록(`cluster_admin_principal_arns`, [AWS CLI 세팅 6절](../../docs/wiki/03-conventions/aws-cli-setup.md#6-eks-연결-선택)) |
| `nodes is forbidden`, `cannot list resource "nodes"` | 접근 정책이 `AmazonEKSAdminPolicy`라 노드 같은 클러스터 범위 자원은 볼 수 없음 | psql 파드에는 영향 없음. 노드까지 보려면 `AmazonEKSClusterAdminPolicy`를 연결 |
| `i/o timeout`(오류 없이 멈춤) | 내 공인 IP가 EKS API 허용 목록에 없음 | `cluster_endpoint_public_access_cidrs`([구축 매뉴얼 14절](../../docs/wiki/03-conventions/aws-infra-setup.md#14-ip-접근-제한)) |
| JSON 오류, `invalid character` | PowerShell에서 실행 | Git Bash에서 실행 |

로컬 DB 도구(DBeaver 등)를 쓰려면 같은 방식으로 TCP 프록시 파드(예: `alpine/socat`)를 띄우고 `kubectl port-forward`로 연결합니다. 작업이 끝나면 파드를 지웁니다.

#### 콘솔 CloudShell로는 접속할 수 없습니다

RDS 콘솔의 「Connectivity & security → CloudShell」은 RDS와 같은 VPC·서브넷·보안 그룹으로 CloudShell VPC 환경을 만들지만 연결되지 않습니다. 위 4겹 가운데 두 겹이 막습니다.

- 보안 그룹 `gscode-rds`는 EKS 노드 보안 그룹에서 오는 연결만 받고 egress가 없어, 이 보안 그룹을 단 CloudShell은 밖으로 연결을 열 수 없습니다.
- database 서브넷 NACL은 private 서브넷에서 오는 5432만 허용해, 다른 서브넷에 생긴 CloudShell의 연결을 막습니다.

CloudShell로 열려면 전용 보안 그룹·RDS 보안 그룹 규칙·NACL을 바꿔 격리를 풀어야 하므로 열지 않고, 위 임시 파드를 씁니다. CloudShell 자체는 요금이 없습니다.

#### 앱 전용 DB(`app_<앱 ID>_<번호>`)는 이 방법으로 볼 수 없습니다

앱 DB는 `PUBLIC`의 모든 권한을 회수하고 그 앱의 역할(`app-<ID>.<env>-rw|admin`)에만 `CONNECT`를 줍니다([ADR 0035](../../docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 2절). 그래서 `gscode_app`으로 `dbname=app_12_57`처럼 접속하면 `permission denied for database`로 거부됩니다. 의도한 동작입니다. 앱 역할은 IAM 토큰으로만 로그인하고, 그 토큰은 해당 앱 Namespace의 ServiceAccount만 만들 수 있습니다.

pod 밖에서 앱 DB에 SQL을 실행하는 길은 플랫폼 **SQL 콘솔** 하나입니다(ADR 0035 10절). 담당 현업자는 배포 포털 앱 상세의 「앱 DB」 카드(DML만), 관리자는 운영 관리 서비스 상세(`/services/:projectId`)의 「앱 DB」 영역(모든 권한)을 씁니다. 콘솔은 실행 기록을 남기고, 공개 DB에 쓰는 문장은 확인 창을 거칩니다.

### 6. Jenkins 연동 (SSAFY EC2)

Jenkins는 다른 AWS 계정에 있으므로 IAM 사용자 `gscode-jenkins`의 액세스 키로 ECR에 Push합니다.
Jenkins 서버 자체는 [Ansible](../ansible/README.md)로 구성합니다.
키가 state에 남지 않도록 Terraform으로 만들지 않고, apply 후 직접 발급합니다.

```bash
aws iam create-access-key --user-name $(terraform output -raw jenkins_iam_user)
```

- 발급한 키는 Jenkins Credentials(AWS Credentials)에만 저장하고, 화면 출력은 지웁니다.
- Jenkins 파이프라인에서는 `aws ecr get-login-password | docker login --username AWS --password-stdin $(terraform output -raw ecr_registry)`로 로그인합니다.
- 사용자 앱 이미지는 `<ecr_registry>/apps/<앱 이름>:<버전>`으로 Push하면 저장소가 자동으로 만들어집니다.
- 정적 앱 파일은 `terraform output -raw static_bucket` 버킷에 올립니다. Jenkins의 `STATIC_BUCKET`(Ansible `jenkins_static_bucket`)에 이 값을 넣습니다. 표준 파이프라인(`infra/jenkins/ci/push.sh`)이 로그인과 업로드를 맡습니다.

### 7. 운영 데이터 전송 (SSAFY EC2)

서비스 영역의 앱은 방문 데이터·메트릭·오류 로그를 SSAFY EC2의 ClickHouse·Prometheus·Loki로 보냅니다.
EKS 파드의 아웃바운드는 NAT Gateway 하나를 거치므로, SSAFY EC2 보안 그룹에는 이 공인 IP 하나만 허용하면 됩니다.

```bash
terraform output nat_public_ips
```

## 커밋하지 않는 파일

`terraform.tfvars`, `backend.hcl`, `*.tfstate`, `.terraform/`는 `.gitignore`에 들어 있습니다.
계정 ID·IAM ARN·IP 같은 값은 `*.example`에 키 이름과 형식만 적습니다.
`.terraform.lock.hcl`은 provider 버전을 고정하기 위해 **커밋합니다**.

## 비용 줄이기

- 쓰지 않는 기간에는 `service_node_count`, `platform_node_count`의 `desired`를 줄입니다.
- EKS 컨트롤 플레인과 NAT Gateway는 노드를 줄여도 계속 과금됩니다. 장기간 쓰지 않으면 `terraform destroy`를 팀과 논의합니다(RDS 삭제 보호를 먼저 해제해야 합니다).
