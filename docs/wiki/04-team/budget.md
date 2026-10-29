# 예산 · 인프라 자원

교보재 신청서 기준입니다. AWS 요금은 월 단위 추정치이며, 리전은 신청서 산정 기준을 따릅니다.

## AWS

| 자원 | 사양 | 수량 | 월 비용(USD) | 원화 | 용도 |
| --- | --- | --- | --- | --- | --- |
| 기본 지급 서버 | EC2 xlarge (Lightsail) | 1 | (고정 지급) | 200,000 | SSAFY 기본 지급 |
| EKS 워커 노드 | EC2 t4g.medium, gp3 50GB | 3 | 85.58 | 119,826 | 플랫폼·사용자 앱 컨테이너 실행, 다중 노드 재스케줄링·무중단 배포 검증 |
| RDBMS | RDS for PostgreSQL db.t4g.small, gp3 30GB | 1 | 54.35 | 76,090 | 사용자·프로젝트·배포 설정·이력 |
| 이미지 레지스트리 | ECR 50GB | 1 | 5.00 | 7,000 | 앱 컨테이너 이미지 |
| 쿠버네티스 클러스터 | EKS (표준 지원) | 1 | 73.00 | 102,200 | 컨트롤 플레인 |
| 로드밸런서 | ALB | 1 | 17.01 | 23,814 | 앱 진입점, 호스트 기반 라우팅 |
| NAT 게이트웨이 | VPC NAT Gateway (약 120GB 처리) | 1 | 38.25 | 53,550 | 워커 노드 아웃바운드 |
| 공인 IP | Public IPv4 | 3 | 10.95 | 15,330 | NAT 1개 + ALB 2개 AZ |
| 오브젝트 스토리지 | S3 Standard 100GB | 1 | 2.42 | 3,388 | 소스 아카이브, 빌드 산출물, 로그 (Gateway VPC Endpoint 사용) |
| 네임서버 | Route 53 호스팅 영역 | 1 | 0.50 | 700 | `gscode.co.kr` DNS, ACM 검증 레코드 |

### 실제 운영 구성과 신청 금액 비교 (2026-10-23)

위 표는 교보재 신청서 기준입니다. 실제 운영 구성(us-east-2, 온디맨드 단가)으로 다시 추정하고 신청 금액과 비교했습니다. 원화는 신청서와 같은 1,400원/USD로 바꿨습니다. **+는 신청 금액보다 많이 드는 것(초과)** 입니다.

| 자원 | 신청(USD) | 실제 구성 | 추정(USD) | 차이(USD) | 차이(원) |
| --- | ---: | --- | ---: | ---: | ---: |
| EKS 워커 노드 (평소) | 85.58 | t4g.medium + gp3 50GB, Cluster Autoscaler로 평소 2대([ADR 0022](../02-architecture/adr/0022-eks-node-autoscaling.md)) | 57.06 | −28.52 | −39,928 |
| EKS 워커 노드 (최대) | 85.58 | 그룹당 최대 3대, 모두 6대 | 171.18 | **+85.60** | **+119,840** |
| RDBMS | 54.35 | db.t4g.small 단일 AZ, gp3 30GB, 백업 7일. 앱 DB도 같은 30GB 안(플랫폼 예약 10GB, 앱 몫 20GB, 저장공간 자동 확장 없음, [ADR 0035](../02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md#13-용량-관리)) | 26.81 | −27.54 | −38,556 |
| 쿠버네티스 클러스터, ALB, NAT, 공인 IP, ECR, S3, Route 53 | 147.13 | 신청과 같음(ECR 저장소는 2개 → 5개지만 요금은 저장 용량 기준) | 147.13 | 0 | 0 |
| 비밀값 저장소 | 0 | SSM Parameter Store Standard(SecureString, 기본 KMS 키) 20개 안팎. 저장·Standard 처리량 무료. RDS 마스터 비밀번호도 여기로 옮김(Secrets Manager 0.40/월 없앰, [ADR 0023](../02-architecture/adr/0023-platform-ci-gitlab-runner-gitops.md)) | 0 | 0 | 0 |
| 암호화 키 | 0 | 없음. EKS 기본 암호화(AWS 소유 키, 무료)를 씀. 모듈 기본값이 만든 고객 관리 KMS 키(월 1.00)는 클러스터를 다시 만들어 없앰(2026-10-23) | 0 | 0 | 0 |
| EKS 제어 평면 로그 | 0 | 끔(2026-10-23). 조사할 때만 잠시 켬 | 0 | 0 | 0 |
| 인증 서버 Redis, 플랫폼 CI Runner | 0 | 클러스터 안 Redis pod, SSAFY EC2(기본 지급 서버)의 GitLab Runner | 0 | 0 | 0 |
| 로그 전송(EKS → SSAFY EC2 Loki) | 0 | Fluent Bit DaemonSet([ADR 0030](../02-architecture/adr/0030-fluent-bit-log-collector.md)). NAT 처리 GB당 0.045 + 인터넷 전송 GB당 0.09(계정 전체 월 100GB까지 무료). 하루 0.1~0.3GB로 보면 월 3~9GB. **운영 적용 뒤 측정해 고침** | 0.14~0.41 | +0.14~0.41 | +196~574 |
| 지표 전송(EKS → SSAFY EC2 Prometheus) | 0 | Prometheus Agent remote_write([ADR 0032](../02-architecture/adr/0032-eks-metrics-prometheus-agent-remote-write.md)). 같은 NAT 단가. 시계열 1,600개 안팎(노드 그룹별 pod 수 포함)을 30초마다(초당 53샘플, 샘플당 20~40바이트) 보내 하루 0.1~0.2GB, 월 3~6GB. CloudWatch Container Insights는 쓰지 않음. **운영 적용 뒤 측정해 고침** | 0.14~0.27 | +0.14~0.27 | +196~378 |
| RDS 로그 내보내기(CloudWatch Logs) | 0 | `postgresql` 로그를 `/aws/rds/instance/gscode/postgresql`로 내보내 30일 보관([ADR 0035](../02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md#8-감사), S15P31A406-341). 지금 RDS 로그는 사흘에 약 0.3MB이고, 더해지는 것은 앱 관리 계정의 DDL·쓰기·권한 감사(pgaudit, 마이그레이션·관리자 콘솔 때만), 제한 계정의 DDL·권한, 1초 넘는 문장뿐이라 월 0.1GB 안쪽으로 봄. 수집 GB당 0.50, 보관 GB·월 0.03이지만 CloudWatch Logs 무료 범위(월 5GB) 안. **운영 적용 뒤 `IncomingBytes`로 재서 고침** | 0 | 0 | 0 |
| RDS 경보·알림(CloudWatch, SNS) | 0 | 표준 지표 경보 3개(남은 공간 10GiB·5GiB, 연결 수 150)와 SNS 이메일 주제 1개(S15P31A406-341). 표준 경보 10개, SNS 이메일 월 1,000건, CloudWatch API 요청 월 100만 건(배포 플랫폼의 `FreeStorageSpace` 조회)까지 무료. 지금 다른 경보는 없음 | 0 | 0 | 0 |
| 앱 전용 DB 인증(RDS IAM 인증, EKS Pod Identity) | 0 | 둘 다 추가 요금 없음. 앱 DB는 RDS 30GB 안(앱 몫 20GB)에 두어 저장공간 요금도 늘지 않음 | 0 | 0 | 0 |

| 합계 | 신청(USD) | 추정(USD) | 차이(USD) | 차이(원) |
| --- | ---: | ---: | ---: | ---: |
| 평소(노드 2대) | 287.06 | 231.00 | −56.06 | −78,484 |
| 최대(노드 6대) | 287.06 | 345.12 | **+58.06** | **+81,284** |

- **신청에 없던 항목으로 늘어나는 금액은 0원**입니다(측정 전인 로그·지표 전송 제외, 아래). 비밀값 저장소는 Parameter Store(무료)를 쓰고, 암호화 키와 제어 평면 로그는 없앴습니다. RDS가 만들던 마스터 비밀번호(Secrets Manager 0.40/월)도 Parameter Store로 옮겨 없앴습니다(2026-10-23, S15P31A406-26). 평소에는 노드(2대)와 RDS(단일 AZ)가 신청보다 적게 들어 전체로는 신청 금액 안입니다.
- 노드가 최대(6대)까지 늘어난 달은 월 약 58 USD(81,284원) 초과합니다. 사용자 앱이 많아져 Cluster Autoscaler가 노드를 늘릴 때만 해당하며, 그룹별 `max`(3대)를 넘지 않습니다.
- **제어 평면 로그를 줄였습니다(2026-10-23).** Terraform EKS 모듈 기본값(api·audit·authenticator, 90일 보관)은 하루 약 1.5GB가 쌓여 수집 요금만 월 약 22 USD(약 31,000원)였습니다(CloudWatch `IncomingBytes`). 제어 평면 로그를 모두 끄고 로그 그룹을 지워 0원으로 만들었습니다. 감사 기록이 필요한 조사 때만 잠시 켭니다(`infra/terraform/platform/eks.tf` 주석). 제어 평면 로그는 CloudWatch Logs로만 나오고 수집 요금이 대부분이라, S3나 Loki로 옮겨 저장해도 줄지 않습니다. pod 로그는 SSAFY EC2의 Loki로 보냅니다(Fluent Bit, S15P31A406-227).
- **실제 청구(크레딧 차감 전, Cost Explorer, 2026-10-28 확인)**: 청구 데이터는 하루쯤 늦게 반영되고, 늦게 들어온 요금으로 지난 날짜 값도 바뀝니다.
  - 2026-10-22(설치 당일, 약 15시간) 8.47 USD. 처음 7.55 USD로 잡혔다가 늦게 반영된 요금이 더해졌습니다.
  - 변경 없던 날(2026-10-24~10-26) 하루 약 7.15 USD(Cost Explorer 조회 요금 제외), 월 환산 약 217 USD로 평소 추정(231.00)보다 적습니다. 서비스별로는 EKS 2.40, 노드 2대 1.61, `EC2 - Other`(NAT 1.08 + EBS 0.26 + 데이터 처리 약 0.01) 1.35, RDS 0.88, ALB 0.54, 공인 IPv4 3개 0.36으로 단가와 같습니다. ECR·S3는 하루 0.01 USD 미만이고, Route 53(0.50)은 매달 첫날에 붙습니다.
  - 2026-10-27부터 Cluster Autoscaler가 platform 그룹을 2대로 늘려 노드가 모두 3대입니다(그룹별 `max` 안). 이대로면 하루 약 0.94 USD(노드 0.81 + EBS 0.13), 월 약 28.6 USD가 늘어 하루 약 8.09 USD, 월 약 246 USD입니다.
  - Cost Explorer API는 요청 한 번에 0.01 USD입니다. 점검 스크립트는 한 번에 4번 부르므로 자주 돌리면 쌓입니다(2026-10-26 하루 0.12 USD).
- **로그 전송(S15P31A406-227)**: 노드마다 Fluent Bit가 로그를 SSAFY EC2의 Loki로 보내 NAT 처리 요금이 늡니다. 위 추정은 아직 재지 않은 값이라 합계에는 넣지 않았습니다. 운영에 켠 뒤 하루 전송량을 재서 고칩니다. 수집기 pod(`kubectl -n logging port-forward ds/fluent-bit 2020` → `/api/v1/metrics/prometheus`의 `fluentbit_output_proc_bytes_total`)나 CloudWatch의 NAT 게이트웨이 `BytesOutToDestination`으로 잽니다. 수집기는 노드마다 CPU 50m·메모리 64Mi를 예약해 기존 노드 안에서 돌고, 노드를 늘리지 않습니다.
- **지표 전송(S15P31A406-309)**: 클러스터 안의 Prometheus Agent가 노드·pod 지표를 SSAFY EC2의 Prometheus로 보내 NAT 처리 요금이 늡니다. 보낼 지표를 클러스터 안에서 줄이고(cAdvisor는 컨테이너·노드 전체의 CPU·메모리만, kube-state-metrics는 12개 지표만, 긴 라벨 삭제) 30초마다 모아 보냅니다. 위 추정(월 3~6GB, 0.14~0.27 USD)은 지금 규모(노드 3대, pod 70개 안팎)에서 낸 값이라 합계에는 넣지 않았고, pod 수에 거의 비례해 늡니다. 운영에 켠 뒤 Grafana 「EKS 인프라」의 「최근 하루 전송량」(`sum(increase(prometheus_remote_storage_bytes_total{cluster="gscode-eks"}[1d]))`, 압축 후 본문)으로 재서 고칩니다. 수집기는 플랫폼 노드에 pod 둘(Agent와 설정 다시 읽기 sidecar, kube-state-metrics. 모두 CPU 65m·메모리 176Mi 예약)로 돌고 노드를 늘리지 않습니다.
- **앱 전용 DB 인프라(S15P31A406-341)**: RDS 로그 내보내기와 경보는 무료 범위 안으로 봅니다. 로그가 늘 수 있는 곳은 pgaudit 범위(지금은 앱 계정의 DDL·권한, 관리 계정의 쓰기)와 느린 쿼리 기준(1초)입니다. 범위를 넓히거나(예: 모든 계정 `write`) 기준을 낮추면 수집량을 다시 잽니다. EKS 제어 평면 로그처럼 하루 1GB를 넘으면 월 15 USD 안팎이 됩니다. 경보를 더 둘 때는 표준 경보 10개(무료)를 넘지 않는지 봅니다.
- GitLab CI/CD 변수(파이프라인용 키)는 따로 요금이 없습니다.

### AWS 크레딧 (2026-10-28 확인)

프로젝트 AWS 계정은 팀이 만든 조직(관리 계정 `SSAFY-A406 Management Account`)의 구성원 계정이고, 크레딧은 관리 계정에서 보고 구성원 계정 요금에 적용됩니다(Billing and Cost Management → Credits).

| 크레딧 | 금액(USD) | 기간 | 상태 |
| --- | ---: | --- | --- |
| AWS Free Tier | 100.00 | 2026-10-15 ~ 2027-10-15 | 사용 중 |
| Explore AWS: AWS Budgets로 비용 예산 만들기 | 20.00 | 2026-10-15 ~ 2027-10-15 | 사용 중 |
| **합계** | **120.00** | | 적용 42.09, **남은 77.91** (2026-10-27 일부까지 반영) |

- 지금까지(2026-10-22 ~ 2026-10-27 일부) 사용 요금 42.09 USD는 전부 크레딧으로 상쇄돼 실제 청구는 0원입니다. 신청에 없던 KMS·Secrets Manager(RDS가 만든 마스터 비밀번호, Parameter Store로 옮기기 전)와 Cost Explorer 조회 요금에도 적용됐습니다.
- 아직 반영되지 않은 2026-10-27 나머지(약 3.2 USD)를 더하면 2026-10-27이 끝날 때 남은 크레딧은 약 74.7 USD입니다. 노드 3대(하루 약 8.09 USD)가 이어지면 **2026-11-06 무렵**, 2대(하루 약 7.15 USD)로 줄면 2026-11-07 무렵 소진됩니다. 그 뒤로는 위 비교 표의 추정 금액이 그대로 청구됩니다. 크레딧이 남은 동안에는 신청 예산을 넘는 항목도 실제 청구되지 않습니다.
- 크레딧 금액은 하루에 한 번 갱신되고, 사용액은 월 청구서가 확정될 때 확정됩니다.
- 비용 예산 알림(AWS Budgets)은 관리 계정에 있습니다. 구성원 계정(EKS 등)에는 따로 두지 않습니다. 구성원 계정 자격 증명으로는 보이지 않습니다.

## 기타

| 항목 | 수량 | 원화 | 용도 |
| --- | --- | --- | --- |
| 도메인 `gscode.co.kr` (가비아, 1년) | 1 | 16,500 | 서비스 도메인, HTTPS E2E 테스트 |
| ChatGPT Pro (1개월) | 1 | 159,000 | Codex로 AI 에이전트별 가드레일 준수 비교·검증 |
| IntelliJ IDEA Ultimate 2026.2 (1개월) | 1 | 30,646 | 백엔드 개발, AI 에이전트 디버깅 연동 |

**합계: 808,044원**

## 비용 관리 수칙

- 자원 상태와 실제 비용은 `bash infra/terraform/check-aws.sh`(읽기 전용)로 확인하고, 위 표와 다르면 확인한 날짜와 함께 고칩니다. Claude Code에서는 `/aws-cost-check`로 비교까지 맡길 수 있습니다.
- 사용하지 않는 기간에는 워커 노드 수를 줄이는 방안을 검토합니다(EKS 컨트롤 플레인과 NAT는 계속 과금됩니다).
- 리소스에 `Project=GSCode`, `Owner=<담당자>` 태그를 붙입니다.
- AWS 자격 증명은 저장소에 커밋하지 않습니다.
