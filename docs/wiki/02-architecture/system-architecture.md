# 시스템 아키텍처

> 상태: **인프라 아키텍처 확정** (10.16). 확정된 결정은 [ADR](adr/README.md)에 기록합니다.

> 로컬 개발 환경 변경(11.04): C# Tray 제안을 철회하고 기존 PowerShell 시작 도우미를 유지합니다. 공통 NSIS가 WSL2와 Docker Desktop을 필수로 준비합니다([ADR 0049](adr/0049-wsl-docker-local-runtime.md)). PGlite 호환성 검증 도구와 운영 PostgreSQL 16 구성은 유지합니다.

## 1. 전체 개요

![시스템 개요](../../assets/architecture/system-overview.png)

| 영역 | 내용 |
| --- | --- |
| 사용자 / 개발 | 개발자·현업 사용자(기획·마케팅·영업·인사 등)가 로컬에서 Codex(AI 코드 생성)와 Claude Code(자율 코딩·코드 리뷰)로 프로젝트 템플릿을 받아 개발하고 로컬 검증을 거칩니다. 개발이 끝나면 Git으로 저장(코드 푸시)합니다. |
| CI/CD 파이프라인 | `GitLab(소스 관리) → Jenkins(빌드·테스트) → 승인(품질 검증) → Amazon ECR(이미지 저장) → EKS 배포(프로젝트 환경)` |
| AWS 프로젝트 환경 (EKS) | 플랫폼 운영 노드 그룹(인증 서버, 운영 관리, 배포 플랫폼, Argo CD)과 서비스 노드 그룹(App 1 … App N). 프로젝트 데이터는 S3·RDS PostgreSQL, 계정·권한은 IAM |
| AWS SSAFY 환경 | Jenkins CI, GitLab, 모니터링 서비스(Prometheus 메트릭 수집, Loki 로그 수집) |
| 외부 데이터 / GS칼텍스 | S3(비즈니스 데이터) → Athena(데이터 분석) |
| 운영 / 모니터링 | 모니터링 대시보드(상태·지표), 로그 조회(애플리케이션 로그), 장애 알림(Teams / Outlook), 운영 앱(배포·모니터링), 롤백(장애 대응) |

- 현업 사용자는 AI 코딩 도구와 가드레일로 서비스(대시보드, 업무 앱, RAG 등)를 개발하고, 코드를 푸시해 플랫폼에 배포를 요청합니다.
- 플랫폼은 `빌드·테스트 → 승인 → 이미지 저장 → 배포 → 운영·모니터링` 과정을 자동화합니다. 인프라 구성은 [3장](#3-인프라-아키텍처)에 자세히 적었습니다.

## 2. 사용자 흐름

10.16 갱신본입니다. 레인은 개발자 로컬(Codex / Claude Code), 배포 플랫폼(앱 스토어), GitLab, 승인자(승인자 페이지), CI/CD Pipeline(Jenkins), 운영(운영 관리자 페이지) 여섯 개입니다.

![유저 플로우](../../assets/architecture/user-flow.png)

```mermaid
flowchart LR
    subgraph Local["개발자 로컬 · Codex / Claude Code"]
        L0["AI 코딩 도구(Codex)<br/>+ 플러그인(기획 스킬) 설치"]
        DEV(["개발자(현업자)<br/>예: '판매량 대시보드 만들어줘'"])
        L1["Codex AI와 함께 기획"] --> L2["프로젝트 생성"] --> L3["저장소 클론"] --> L4["구현<br/>하네스로 로컬 검사"]
        L0 -->|Codex는 수동으로 설치| DEV --> L1
    end
    subgraph Platform["배포 플랫폼 · 앱 스토어"]
        P1["유사 앱 검색<br/>키워드, 분류"]
        P2["프로젝트 생성<br/>룰에 따라 템플릿 선택"]
        P3["개발 배포 요청"]
        P4["공개 요청<br/>확인한 버전 지정"]
    end
    subgraph Git[GitLab]
        G1["보일러플레이트 코드<br/>개발 가드레일 AGENTS.md"] -->|GitLab 저장소 Fork| G2["GitLab 저장소 생성"]
    end
    subgraph Approver["승인자 · 승인자 페이지"]
        A1["심사<br/>검사 결과 · 데이터"] --> A2{판정}
    end
    subgraph CICD["CI/CD Pipeline · Jenkins"]
        C1["검사<br/>Lint · 보안 스캔 · 체크리스트"] --> C2[빌드] --> C3[테스트] --> C4{통과?}
        C4 -->|통과| C5[("아티팩트 저장<br/>ECR, 필요시 S3 활용")] --> C6["개발 환경 배포"]
        C7["운영 환경 배포<br/>승인된 아티팩트 그대로"]
    end
    subgraph Ops["운영 · 운영 관리자 페이지"]
        O1["운영 중인 앱"] --> O2["모니터링 · 활용도 수집"] --> O3["비활성 감지"] --> O4["소유자에게 알림<br/>무응답 시 관리자에게"]
        O4 -->|"무응답 (7일)"| O5["중단 → 90일 후 삭제"]
        O4 -.->|연장| O2
    end
    L1 <-->|MCP| P1
    L2 <-->|MCP| P2
    P2 -->|GitLab API| G1
    L4 -->|"버튼 클릭 OR MCP 호출"| P3 --> C1
    C4 -->|"실패 (사유 전달)"| L4
    C6 -->|개발 환경에서 확인 후| P4 --> A1
    A2 -->|승인| C7 --> O1
    A2 -->|보완 요청| L4

    linkStyle 22,27 stroke:#e5484d
    linkStyle 25 stroke:#30a46c
```

| 표기 | 의미 |
| --- | --- |
| 점선 상자 (원본 그림) | 최초 1회: AI 코딩 도구 설치, 기획, 프로젝트 생성, 저장소 클론, GitLab 저장소 생성 |
| 실선 상자 | 매번 거치는 단계 |
| 빨간 화살표 | 되돌아가는 경로 (실패, 보완 요청) |

- **최초 1회**: AI 코딩 도구(Codex)와 플러그인(기획 스킬) 설치, 기획, 프로젝트 생성, 저장소 클론은 앱마다 처음 한 번만 거칩니다. Codex는 사용자가 직접(수동으로) 설치합니다.
- **시작 도우미 보완(S15P31A406-214)**: Windows + Codex는 포털에서 시작 도우미를 받아 최초 실행한 뒤 버튼으로 기획용 폴더의 Codex를 엽니다. 도우미가 플러그인과 전용 MCP 연결을 준비하고, 로그인·연결 동의·GitLab 초대 수락은 사용자가 합니다. 생성 후 실제 Git 접근 확인 뒤 저장소를 내려받고 기획서를 보존해 개발을 잇습니다. 기존 그림의 수동 플러그인 설치·클론 안내를 이 경로로 보완하며, Codex·Git 자체가 없으면 공식 설치 절차를 안내합니다([ADR 0027](adr/0027-windows-start-launcher.md), [설치 절차](../03-conventions/start-launcher.md)).
- **개발 배포**: 승인 없이 파이프라인이 실행되고, 통과하면 아티팩트를 저장(이미지는 ECR, 필요하면 S3 활용)한 뒤 개발 환경(`{프로젝트명}.dev.gscode.co.kr`)에 배포합니다. 실패하면 사유가 AI 도구로 전달되고 현업자는 구현 단계로 돌아갑니다.
- **공개 배포**: 개발 환경에서 확인한 뒤 공개 심사를 요청합니다. 승인되면 심사한 개발 pod를 다시 빌드·배포하지 않고 그대로 운영 pod로 승격해 공개 주소(`{프로젝트명}.gscode.co.kr`)로 서비스합니다. 보완 요청이면 구현부터 다시 합니다. 심사 결과는 승인·보완 요청 두 가지입니다(반려는 S15P31A406-289에서 없앰). 앱마다 진행 중인 심사는 하나뿐이고, 심사 중에 다시 배포하려면 심사를 먼저 취소합니다([ADR 0011](adr/0011-promote-dev-pod-on-approval.md)).
- **심사 원칙** (승인자 메모):
  - 사소한 수정·업데이트도 재심사가 필요합니다.
  - 승인할 때 운영 데이터 접근 권한도 함께 부여합니다.
  - 심사 결과와 배포 실패는 Teams·Outlook으로 알립니다.
- **운영**: 모니터링·활용도 수집 → 미접속 30일에 백업·검증 후 중단(Pod 0개·앱 DB 삭제) → 같은 digest·백업으로 복구 또는 중단 90일 뒤 전용 리소스 최종 삭제. [ADR 0039](adr/0039-stop-backup-restore-delete.md).
- 앱을 고칠 때는 '구현'부터 다시 시작합니다.

단계별로 어떤 가드레일 장치가 동작하는지는 [개발 가드레일 설계](guardrail-design.md#사용자-흐름의-단계마다-맡는-장치)를 참고합니다.

## 3. 인프라 아키텍처

> 10.16 팀 확정안입니다. 이전에 검토한 안 A(팀 초안)와 안 B(멘토 제안)는 [아래](#이전-검토안-참고)에 남겨 둡니다.

![Architecture Design](../../assets/architecture/architecture-design-20261016.png)

> 그림은 10.16 확정안입니다. 그 뒤 정한 인그레스(Envoy Gateway), Nginx 정적 게이트웨이, 배포 정의 저장소는 아래 Mermaid 그림과 [ADR 0014](adr/0014-gitops-deploy-repo-argocd.md), [ADR 0015](adr/0015-envoy-gateway-nginx-static-gateway.md)을 따릅니다.

시스템은 네 영역으로 나뉩니다.

| 영역 | 들어 있는 것 | 비고 |
| --- | --- | --- |
| 로컬 개발 환경 | 현업자, Codex | 현업자가 AI 코딩 도구로 앱을 만듭니다. |
| **AWS (프로젝트)** | Route 53, ALB, EKS, ECR, S3, RDS(PostgreSQL), IAM | 플랫폼과 사용자 앱이 실행되는 계정. [Terraform](../../../infra/terraform/README.md)으로 관리합니다. |
| AWS (SSAFY) | EC2 x86_64(4 vCPU, 16GiB) 1대: Jenkins CI, Prometheus, Loki, Grafana | SSAFY 기본 지급 서버. 빌드와 운영 데이터 수집을 맡습니다. Grafana는 플랫폼 개발자 전용 조회 화면입니다(팀원 IP만, 자체 로그인). Jenkins·Prometheus·Loki·Grafana는 [Ansible](../../../infra/ansible/README.md)로 구성합니다. |
| AWS (GS칼텍스) | S3(비즈니스 데이터), Athena | 고객사 계정. 데이터 원본과 조회 계층입니다. |

```mermaid
flowchart LR
    subgraph Local[로컬 개발 환경]
        Worker([현업자]) --- Codex[Codex]
    end
    Admin([관리자])

    subgraph Domains[도메인]
        D_AUTH(["auth.gscode.co.kr"])
        D_ADMIN(["admin.gscode.co.kr"])
        D_MAIN(["gscode.co.kr"])
        D_APP(["app1.gscode.co.kr<br/>app2.gscode.co.kr"])
    end

    GitLab[GitLab]
    DEPLOYREPO[(배포 정의 저장소<br/>gscode-deploy-manifests)]

    subgraph PRJ["AWS (프로젝트)"]
        R53[Route 53<br/>네임서버]
        ALB[ALB]
        subgraph EKS[EKS]
            subgraph NGP["Node Group: 플랫폼 운영 영역"]
                AUTH[인증 서버]
                OPS[운영 관리]
                PLAT[배포 플랫폼]
                ARGO[Argo CD]
                ENVOY[Envoy Gateway]
                SGW[Nginx 정적 게이트웨이]
            end
            subgraph NGS["Node Group: 서비스 영역"]
                APPS[App 1 · App 2 · App 3 · App 4 …]
            end
        end
        ECR[(ECR)]
        S3[(S3)]
        RDS[(RDS PostgreSQL)]
        IAM[IAM<br/>개발자용 계정 · 서비스용 계정]
    end

    subgraph SSAFY["AWS (SSAFY) · EC2 x86_64"]
        JK[Jenkins CI]
        PROM[(Prometheus)]
        LOKI[(Loki)]
    end

    subgraph GSC["AWS (GS칼텍스)"]
        BIZ[(S3 비즈니스 데이터<br/>원유 가격 변동.json<br/>주유소 판매 실적.csv)]
        ATH[(Athena)]
    end

    Admin --> D_ADMIN
    Codex --> D_MAIN & D_APP
    D_AUTH & D_ADMIN & D_MAIN & D_APP --> R53 --> ALB
    ALB --> ENVOY
    ENVOY -.->|앱 요청마다 확인| AUTH
    ENVOY --> PLAT & OPS & APPS & SGW
    SGW -->|정적 앱 파일| S3

    GitLab --> JK -->|이미지 Push| ECR
    JK -->|정적 앱 파일| S3
    PLAT -->|배포 정의 커밋| DEPLOYREPO
    DEPLOYREPO -.->|동기화| ARGO
    ARGO -.->|배포| NGS
    ECR -.->|이미지 Pull| EKS
    PLAT --> RDS & S3

    AUTH -->|접속 기록 DAU/MAU| RDS
    APPS -->|CPU/RAM 사용량| PROM
    EKS -.->|컨테이너 로그<br/>Fluent Bit DaemonSet| LOKI
    EKS -.->|노드·pod 지표<br/>Prometheus Agent remote_write| PROM

    BIZ -->|"CREATE EXTERNAL TABLE<br/>(S3 Location 지정)"| ATH
```

### 요청 흐름

1. 관리자는 `admin.gscode.co.kr`, 현업자는 `gscode.co.kr`(배포 플랫폼)와 `{앱}.gscode.co.kr`(배포한 앱)로 접속합니다.
2. 모든 도메인은 Route 53 네임서버를 거쳐 하나의 ALB로 들어옵니다. ALB는 TLS를 끝내고 모든 요청을 **Envoy Gateway**로 보내며, Envoy Gateway가 호스트 이름으로 대상 서비스를 고릅니다.
3. **모든 앱 요청은 인증 서버(`auth.gscode.co.kr`)의 확인을 거칩니다.** Envoy Gateway가 요청마다 인증 서버에 허용 여부를 묻고(외부 인증), 허용된 요청만 앱 pod나 Nginx 정적 게이트웨이로 보냅니다. 로그인하지 않은 사용자는 SSO 로그인으로 보내지고, 인증 후 원래 주소로 돌아갑니다. 권한이 없으면 403 안내 페이지를 봅니다([ADR 0015](adr/0015-envoy-gateway-nginx-static-gateway.md), [앱 URL 인증 계약](adr/0016-app-host-authentication-envoy.md)). 미인증 문서 GET만 SSO로 이동하며 API·변경 요청은 401로 종료합니다. 로그인하지 않은 사람에게는 없는 주소의 404 안내도, 플랫폼 화면도 보여 주지 않고 먼저 로그인으로 보냅니다(S15P31A406-253).
4. 정적 앱(`STATIC_WEBSITE`)은 Nginx 정적 게이트웨이가 비공개 S3에서 파일을 가져와 제공합니다. FE+BE 앱은 Spring Boot가 프론트엔드까지 제공합니다.
5. 앱 주소를 주소창으로 열면(새로고침, 앱 안의 top 링크 포함) 플랫폼 머리말(GSCode 로고, 사용자·역할, 로그아웃, `<앱 이름> | GS칼텍스` 탭 제목, 공통 탭 아이콘)이 먼저 뜨고, 앱은 그 아래 같은 주소의 iframe으로 열립니다. Envoy Gateway가 브라우저의 `Sec-Fetch-Dest: document` 요청만 정적 게이트웨이의 머리말 포트로 보내고, iframe·정적 파일·API·헤더 없는 호출은 앱으로 보냅니다. 앱은 postMessage(`gscode:set-title`)로 탭 제목을 바꿀 수 있습니다([ADR 0024](adr/0024-app-shell-iframe.md)).

### 배포 흐름 (CI는 Jenkins, CD는 Argo CD)

1. 배포 플랫폼이 Jenkins API로 입구 Job을 실행하면 SSAFY EC2의 **Jenkins**가 앱별 Job에서 검증·빌드·테스트를 하고 이미지를 **ECR**에 Push합니다. 끝나면 웹훅(HOOK-01)으로 플랫폼에 결과를 알립니다([Jenkins 연동](../../../infra/jenkins/README.md#연동-흐름)). 배포 기록은 Jenkins 빌드 기록이 원본입니다([ADR 0010](adr/0010-jenkins-build-record-dispatch-job.md)). 사용자 코드는 Jenkins가 아니라 단계마다 띄우는 일회용 컨테이너에서 빌드·테스트합니다([ADR 0013](adr/0013-ci-disposable-build-containers.md)).
2. 배포 플랫폼이 웹훅을 받으면 **배포 정의 저장소**([`gscode-deploy-manifests`](https://lab.ssafy.com/gscode/gscode-deploy-manifests))에 release를 추가하고 개발 주소가 그 release를 가리키도록 커밋합니다. 플랫폼 운영 영역의 **Argo CD**가 이 커밋을 보고 서비스 영역에 앱을 배포합니다. Jenkins가 클러스터를 직접 조작하지 않습니다([ADR 0014](adr/0014-gitops-deploy-repo-argocd.md)).
   - 컨테이너 앱(`FE_ONLY`, `FE_BE`, `FE_BE_DB`)은 이미지 하나를 pod로 띄웁니다.
   - 정적 앱(`STATIC_WEBSITE`)은 Jenkins가 빌드할 때 S3의 digest 경로에 올려 두고, 배포는 주소가 가리키는 경로만 바꿉니다.
   - 개발 배포는 Argo CD가 반영을 끝내고 앱이 Healthy가 되어야 성공입니다(DEP-06).
3. 공개 배포는 다시 빌드·배포하지 않습니다. 승인되면 배포 플랫폼이 공개 주소의 라우팅을 심사한 개발 pod로 바꾸고 DB에 반영해 그 pod를 운영 pod로 승격하며, 이전 운영 pod는 삭제합니다. 개발 pod와 운영 pod는 함께 떠 있고 주소로 구분합니다([ADR 0011](adr/0011-promote-dev-pod-on-approval.md)).

### 공개 심사 흐름

1. 현업자가 개발 배포를 요청합니다(버튼 또는 MCP, DEP-01).
2. 배포 플랫폼이 Jenkins 파이프라인을 실행하고, Jenkins가 이미지를 ECR에 올린 뒤 웹훅(HOOK-01)으로 알립니다.
3. 배포 플랫폼이 그 이미지로 배포 정의(Helm values)를 바꾸면 Argo CD가 새 개발 pod를 띄웁니다([ADR 0014](adr/0014-gitops-deploy-repo-argocd.md)).
4. 현업자가 개발 주소에서 확인(E2E 테스트)한 뒤 공개 심사를 요청합니다(DEP-02). 심사 대상은 지금 떠 있는 개발 pod의 이미지입니다.
5. 승인자가 승인(APR-03)하면 배포 플랫폼이 즉시 공개 주소 라우팅을 그 개발 pod로 바꾸고, 앱을 운영 중(`OPERATING`)으로 바꿉니다. 이전 운영 pod가 있으면 삭제합니다.
6. 인증 서버는 공개 주소로 들어온 요청에서 앱이 운영 중이면 가장 최근에 승인된 공개 요청의 공개 범위(사내 전체·부서·사용자) 안의 사용자를 들여보냅니다. 승인자·관리자와 담당 현업자는 공개 범위와 상관없이 들어갑니다(S15P31A406-418).

- 앱마다 승인 대기 중인 심사는 하나뿐입니다. 심사 중에는 개발 배포를 할 수 없고, 소스를 고쳐 다시 배포하려면 심사를 취소(DEP-05)합니다.
- 보완 요청은 앱과 pod를 바꾸지 않습니다. 업데이트 심사라면 이전 운영 pod가 계속 서비스합니다.

### 운영 데이터 수집

서비스 영역의 앱 메트릭과 로그는 SSAFY EC2에 모이고, 접속은 인증 서버가 RDS PostgreSQL의 접속 기록 테이블에 남깁니다. 운영 관리 기능은 이 데이터로 모니터링과 Lifecycle(미접속 예고 → 백업·중단 → 90일 뒤 삭제)을 처리합니다.

| 데이터 | 저장소 | 용도 |
| --- | --- | --- |
| 접속 기록(DAU / MAU) | RDS PostgreSQL `app_daily_access` (인증 서버가 기록, [ERD](erd.md#접속-기록-테이블)) | 활용도 분석, 비활성 앱 감지 |
| CPU / RAM 사용량 | Prometheus | 리소스 모니터링 |
| EKS 노드·pod 상태(CPU·메모리, 노드 그룹별 pod 수, 재시작, replica) | Prometheus(`cluster="gscode-eks"`) | 플랫폼 개발자의 Grafana 「EKS 인프라」 |
| FE / BE 오류 데이터 | Loki | 오류 로그 조회 |

- **로그 수집**([ADR 0030](adr/0030-fluent-bit-log-collector.md)): 앱은 표준 출력에만 로그를 쓰고 Loki를 직접 부르지 않습니다. EKS 노드마다 도는 Fluent Bit(DaemonSet, `logging` 네임스페이스)가 노드의 컨테이너 로그를 읽어 라벨을 붙이고, NAT를 거쳐 SSAFY EC2의 Loki(`:3100`, HTTPS·전송 계정)로 보냅니다. 플랫폼 앱(`gscode`)과 사용자 앱(`app-*`)은 모두, 시스템 네임스페이스는 오류·경고만 보냅니다. Loki는 14일 보관하고 7일 넘은 로그는 거절합니다.
- **라벨**: 사용자 앱은 `app_id`·`source`(`BE`, 백엔드가 남긴 FE 오류는 `FE`)·`level`, 그 밖은 `namespace`·`app`·`level`입니다(모두 `job="eks"`). pod·컨테이너·노드·이미지 digest는 구조화 메타데이터입니다.
- **환경 구분**: 공개 승인은 개발 pod를 그대로 공개로 올려서(ADR 0011) pod로는 환경을 알 수 없습니다. 운영 관리 오류 조회(OPS-04)는 그 환경에 배포된 이미지의 digest(`image_digest`)로 로그를 고릅니다. 새로 배포하면 이전 이미지의 로그는 그 환경 조회에서 빠집니다.
- **브라우저 오류**: 노드 로그에 남지 않아 수집기로 모을 수 없습니다. 앱 백엔드가 받아 `source="FE"`로 남기는 경로(가드레일 G-12)는 fullstack 표준 템플릿에 기본으로 들어 있습니다.
- **클러스터 지표 수집**([ADR 0032](adr/0032-eks-metrics-prometheus-agent-remote-write.md)): `monitoring` 네임스페이스의 Prometheus Agent(pod 하나)가 노드 kubelet(cAdvisor)과 kube-state-metrics를 30초마다 읽어, 대시보드에 쓰는 지표만 남기고 NAT를 거쳐 SSAFY EC2의 Prometheus(`:9090 POST /api/v1/write`, HTTPS·지표 전송 계정)로 remote_write합니다. 모든 시계열에 `cluster="gscode-eks"`가 붙고, 사용자 앱 네임스페이스에는 `app_id` 라벨이 붙습니다. node-exporter와 CloudWatch Container Insights는 쓰지 않습니다. 전송량은 하루 0.1~0.2GB로 추정합니다([예산](../04-team/budget.md)).
- **앱 지표 수집**([ADR 0021](adr/0021-app-monitoring-service-tokens.md)): 사용자 앱의 `/actuator/prometheus`는 EC2 Prometheus가 운영 관리 수집 대상 목록으로 앱 주소에서 직접 수집합니다(`job="gscode-apps"`, 라벨 `app_id`·`app`·`env`). 플랫폼 백엔드의 지표는 아직 수집하지 않습니다.
- **플랫폼 백엔드 관리 엔드포인트**(S15P31A406-574): 인증·배포·운영 관리 백엔드는 k8s 프로브에 쓰는 상태 확인(`/actuator/health`, 그룹 `liveness`·`readiness`)만 열고 상태 값(`UP`/`DOWN`)만 답합니다. 목록(`/actuator`)·앱 정보(`info`)·지표는 열지 않습니다. 프로브는 Pod 포트로 직접 부르고, 플랫폼 주소(포털·운영 관리·인증)의 `/actuator`는 HTTPRoute가 정적 게이트웨이의 404 안내로 보냅니다. 관리 포트는 서비스 포트와 나누지 않습니다. 생존·준비 그룹은 DB·Redis를 보지 않고, DB·Redis까지 보는 전체 상태는 시작 확인만 씁니다. 응답 제한은 3초입니다(S15P31A406-596, [차트 README](../../../infra/helm/platform-apps/README.md#백엔드-상태-확인)).
- **보는 곳**: 현업자·관리자는 운영 관리 화면(OPS-03·04)으로, 플랫폼 개발자는 SSAFY EC2의 Grafana 대시보드 「EKS 인프라」·「앱 지표」·「로그」(플랫폼 앱 `namespace="gscode"`와 사용자 앱 `app_id`)로 봅니다.

### 비즈니스 데이터 (GS칼텍스 계정)

- 원유 가격 변동(JSON), 주유소 판매 실적(CSV) 같은 비즈니스 데이터는 GS칼텍스 계정의 S3에 있습니다.
- Athena에서 `CREATE EXTERNAL TABLE`로 S3의 특정 Location을 테이블로 만들어 SQL로 조회합니다.
- 프로젝트 기간에는 내부 데이터에 접근할 수 없으므로 샘플은 오피넷 API(유가 공공 데이터)로 만듭니다(10.15 멘토링).

### IAM

| 계정 | 용도 |
| --- | --- |
| 개발자용 계정 | 팀원이 AWS 리소스를 관리합니다 (Terraform, kubectl). |
| 서비스용 계정 | 파드·Jenkins 등 서비스가 AWS에 접근합니다. 파드는 Pod Identity로 역할을 받습니다. |

### 이전 검토안 (참고)

<details>
<summary>안 A: 팀 초안 / 안 B: 멘토 제안 / 확정안과 비교</summary>

#### 안 A: 팀 초안

![팀 초안](../../assets/architecture/infra-team-draft.png)

- AWS 안에 GitLab, Jenkins, ECR, RDS(PostgreSQL)를 모두 둡니다.
- EKS를 Node Group 두 개(플랫폼 운영 영역, 서비스 영역)로 나눕니다.
- 외부 사용자는 ALB를 거쳐 서비스에 접근합니다.

#### 안 B: 멘토 제안

![멘토 제안](../../assets/architecture/infra-mentor.png)

- GitLab·Jenkins는 사내망에 두고, Internal ALB로 사내망에서만 접근합니다.
- Jenkins에서 Helm / kubectl로 EKS에 배포합니다.

#### 비교

| 항목 | 안 A (팀 초안) | 안 B (멘토 제안) | 확정안 (10.16) |
| --- | --- | --- | --- |
| GitLab / Jenkins 위치 | AWS 내부 | 사내망 | GitLab, Jenkins는 **SSAFY EC2** (사내망 대체) |
| 배포 방식 | kubectl | Jenkins에서 Helm / kubectl | **Jenkins(CI) + Argo CD(CD)** |
| 모니터링 | - | - | SSAFY EC2의 **Prometheus · Loki**, 접속 기록은 RDS PostgreSQL |
| 인증 | - | - | **인증 서버**(`auth.gscode.co.kr`)를 모든 요청이 거침 |
| Node Group | 플랫폼/서비스 분리 | 영역 분리 (논리적) | 플랫폼 운영 영역 / 서비스 영역 |

</details>

### 멘토 피드백 (10.15, 3차 멘토링)

- 기회가 될 때 쿠버네티스를 경험해 보는 것이 좋습니다. 다만 EKS는 쉽지 않아 공부가 많이 필요합니다.
- EKS에 올릴 때 Argo CD를 고려해 봅니다. → 확정안에 반영했습니다.
- Athena는 Data Lake용 SQL로 생각하면 됩니다. 현업이 Data Lake 데이터를 직접 가져와 로컬에서 개발하게 해도 되며, Athena 권한 관련 내용은 빼도 됩니다.
- 내부 데이터에는 접근할 수 없다고 보고, 샘플은 오피넷 API(유가 공공 데이터)로 만듭니다.
- SSAFY 교보재로 개발하다가 결과물을 보고 GS칼텍스 내부로 이관할 수 있습니다.

## 4. 구성 요소

인증 서버의 OIDC·JWT 구현 계약은 [auth/README.md](../../../auth/README.md)와 [ADR 0007](adr/0007-redis-auth-session.md)에 있습니다. 액세스 JWT는 Bearer 헤더, 리프레시는 HttpOnly 쿠키로 전달하며 로그인 세션·리프레시 세대·회원별 폐기 표식(epoch)·액세스 차단 목록은 Redis에 저장합니다. 회원 테이블에 인증 버전 컬럼을 두지 않으며 역할 변경과 동시 로그인·갱신의 처리 순서는 [ADR 0012](adr/0012-redis-member-session-revocation.md)에 기록합니다. 회원 정보는 PostgreSQL에 유지합니다. OIDC 진행 중 요청(PKCE 검증값·nonce·앱 복귀 state)은 서버에 두지 않고 state별 JWE 쿠키에 담아, 로그인 시작과 콜백이 다른 인증 서버 pod로 가도 이어집니다([ADR 0060](adr/0060-oidc-login-state-jwe-cookie.md)). 인증 서버는 HttpSession을 쓰지 않으며, 암호화 키(SSM `auth/login-state-key`)를 넣은 뒤 pod를 여러 개(목표 3개, 노드 분산·PodDisruptionBudget)로 띄웁니다. 플랫폼 로그아웃과 Azure AD SLO, 각 API 모듈의 인증 연결은 구분하여 검증합니다.

| 구성 요소 | 위치 | 역할 |
| --- | --- | --- |
| 인증 서버 | EKS 플랫폼 운영 영역 | 모든 요청의 로그인 처리(`auth.gscode.co.kr`). Azure AD / OIDC SSO 연계, 플랫폼 JWT 발급. MCP 연결의 OAuth 2.1 인가 서버(브라우저 동의, AI 도구 연결 관리) ([ADR 0020](adr/0020-mcp-oauth-browser-consent.md)) |
| 배포 플랫폼 Web | EKS 플랫폼 운영 영역 | Vue 3 포털(`gscode.co.kr`): 대시보드, 앱 스토어, 배포관리, 배포 승인, 운영 현황, 개발·보안 가이드 ([화면 기획](../01-project/screens.md)) |
| 배포 플랫폼 API | EKS 플랫폼 운영 영역 | Spring Boot(Kotlin): 권한, Workflow, GitLab·Jenkins 연동 ([API 명세](api-spec.md)) |
| 운영 관리 | EKS 플랫폼 운영 영역 | 관리자 화면(`admin.gscode.co.kr`): 모니터링, 활용도 분석, Lifecycle |
| Argo CD | EKS 플랫폼 운영 영역 | 배포 정의 저장소(사용자 앱)와 플랫폼 저장소의 `infra/k8s`(Gateway, 정적 게이트웨이, ALB Ingress)를 클러스터에 반영 (GitOps CD, [ADR 0014](adr/0014-gitops-deploy-repo-argocd.md)) |
| Envoy Gateway | EKS 플랫폼 운영 영역 | Gateway API 인그레스. 호스트별 라우팅, 앱 요청마다 인증 서버 확인(외부 인증) ([ADR 0015](adr/0015-envoy-gateway-nginx-static-gateway.md)) |
| Nginx 정적 게이트웨이 | EKS 플랫폼 운영 영역 | 모든 정적 앱이 함께 쓰는 Nginx. 비공개 S3의 정적 파일 제공, SPA 경로 처리, 앱 주소의 플랫폼 머리말 프록시 ([ADR 0015](adr/0015-envoy-gateway-nginx-static-gateway.md), [ADR 0024](adr/0024-app-shell-iframe.md)) |
| 배포 정의 저장소 (`gscode-deploy-manifests`) | GitLab | 앱별 release와 주소가 가리킬 release. 배포 플랫폼만 커밋합니다 ([ADR 0014](adr/0014-gitops-deploy-repo-argocd.md)) |
| 사용자 앱 | EKS 서비스 영역 | 현업이 만들어 배포한 앱 (`{앱}.gscode.co.kr`) |
| MCP 서버 | 배포 백엔드 `/mcp` | AI 코딩 도구(Codex·Claude Code)가 Bearer 토큰으로 호출하는 도구 제공. 현업자 API마다 도구가 하나씩 있고, 도구는 같은 API를 호출합니다 ([ADR 0019](adr/0019-mcp-tools-from-rest-api.md)). 토큰은 도구가 인증 서버에서 브라우저 동의로 받고, MCP 대상 토큰은 배포 백엔드만 받습니다 ([ADR 0020](adr/0020-mcp-oauth-browser-consent.md)) |
| 가드레일 저장소 (`development-guardrail/`) | GitLab | 표준 템플릿(`frontend`, `fullstack`), 정책 원본, AI 규칙 파일·스킬·Hook, 로컬 검사 코드, 개발 가이드 ([개발 가드레일 설계](guardrail-design.md)) |
| 거버넌스 RAG | EKS 플랫폼 운영 영역 | GSC 데이터·보안 정책 질의응답. 문서 원본은 S3, 임베딩은 pgvector |
| GitLab | 외부 (SSAFY) | 소스·가드레일 저장소. 프로젝트 등록 시 템플릿 저장소를 Fork |
| Jenkins | AWS (SSAFY) EC2 | CI: 검사 → 빌드 → 테스트 → 이미지 Push |
| ECR | AWS (프로젝트) | 컨테이너 이미지 저장소 (버전 태그) |
| EKS + ALB | AWS (프로젝트) | 플랫폼과 사용자 앱 실행. ALB는 TLS를 끝내고 Envoy Gateway로 보냄 |
| Route 53 + ACM | AWS (프로젝트) | `gscode.co.kr` 네임서버, 서브도메인, HTTPS 인증서 |
| RDS PostgreSQL | AWS (프로젝트) | 사용자·프로젝트·배포 설정·이력, 앱 접속 기록(DAU / MAU) 저장 ([ERD](erd.md)). 외부에서 직접 연결할 수 없습니다. |
| S3 | AWS (프로젝트) | 운영 관리 버킷: 배포 로그, 중지 전 앱 DB 백업, 소스 아카이브, 빌드 산출물 / 가이드라인 문서 버킷: 개발 가이드라인 문서, RAG 문서 원본 / 정적 앱 버킷: 정적 앱 파일(digest 경로, 비공개) |
| IAM | AWS (프로젝트) | 개발자용 계정, 서비스용 계정 |
| Prometheus | AWS (SSAFY) EC2 | CPU / RAM 사용량 메트릭 |
| Loki | AWS (SSAFY) EC2 | FE / BE 오류 로그 |
| S3 (비즈니스 데이터) + Athena | AWS (GS칼텍스) | 비즈니스 데이터 원본과 SQL 조회 (External Table) |
| AWS Bedrock | (미정) | 플랫폼 안의 LLM 기능(AI 코드 검수, RAG). 고객사가 Claude API 제공 예정 |

## 5. 네트워크·도메인

- 리전: `us-east-2` (오하이오). 리소스는 [Terraform](../../../infra/terraform/README.md)으로 관리합니다.
- 도메인: `gscode.co.kr` (Route 53 호스팅 영역, ACM 인증서에 `gscode.co.kr`·`*.gscode.co.kr`·`*.dev.gscode.co.kr` 포함)

| 주소 | 대상 |
| --- | --- |
| `auth.gscode.co.kr` | 인증 서버 |
| `admin.gscode.co.kr` | 운영 관리 (관리자) |
| `gscode.co.kr` | 배포 플랫폼 (현업자) |
| `{프로젝트명}.gscode.co.kr` | 공개 배포된 앱 |
| `{프로젝트명}.dev.gscode.co.kr` | 개발 배포된 앱 |

- 하나의 ALB가 모든 요청을 Envoy Gateway로 보내고, Envoy Gateway가 호스트 기반으로 라우팅합니다. 앱 요청은 인증 서버의 확인을 거칩니다.
- 예외로 포털 주소(`gscode.co.kr`)의 `/api/v1/notifications`(헤더의 내 알림, NOTI-01~03)는 운영 관리 백엔드로 보냅니다. 같은 출처라 CORS 없이 포털의 플랫폼 JWT를 그대로 씁니다. 나머지 `/api`는 배포 플랫폼으로 갑니다(S15P31A406-266, `infra/helm/platform-apps/templates/httproutes.yaml`).
- 반대로 운영 관리 주소(`admin.gscode.co.kr`)의 `/api/v1/admin/projects`·`/api/v1/admin/data-sources`·`/api/v1/data-sources`·`/api/v1/admin/templates`(운영 관리의 앱 관리·데이터 소스·템플릿 관리 화면, PROJ-11·DS-01~05·TMPL-04·05)는 배포 플랫폼 백엔드로 보냅니다. 같은 출처라 CORS 없이 운영 관리의 플랫폼 JWT를 그대로 씁니다. 나머지 `/api`는 운영 관리 백엔드로 갑니다(S15P31A406-306).
- 정적 앱 버킷은 비공개이며, Nginx 정적 게이트웨이가 Gateway VPC Endpoint를 거쳐서만 읽습니다. 읽기는 정적 게이트웨이 전용 Pod Identity 역할만 허용하고, 게이트웨이의 서명 프록시 사이드카가 그 역할로 서명합니다([ADR 0054](adr/0054-static-gateway-signed-s3-read.md)).
- ALB는 2개 AZ에 걸쳐 구성합니다.
- EKS 워커 노드(platform·service 노드 그룹)는 RDS·NAT와 같은 us-east-2a의 사설 서브넷에만 둡니다(Terraform `node_azs`, S15P31A406-545). 노드가 다른 AZ에 있으면 요청마다 AZ 사이 전송 요금이 붙습니다. RDS·NAT가 이미 2a 하나에만 있어 2a 장애 때는 노드 위치와 상관없이 서비스가 멈춥니다. ALB와 EKS 제어 평면은 AWS 요구사항대로 두 AZ를 씁니다.
- 워커 노드의 아웃바운드는 NAT Gateway를, S3 접근은 Gateway VPC Endpoint를 사용합니다.
- RDS는 인터넷 경로가 없는 database 서브넷에 두고, EKS 노드에서만 접속합니다.
- 플랫폼 앱(인증·배포·운영)은 platform 노드 그룹의 `gscode` Namespace에 둡니다(차트 `infra/helm/platform-apps`, Argo CD `gscode-platform-apps`). 플랫폼 주소는 같은 Gateway를 쓰되 앱 접근 인증을 걸지 않고 자체 JWT로 인증합니다.
- 배포 포털·운영 관리 화면의 브라우저 보안 헤더는 각 프론트 이미지의 Nginx(`deployment/frontend/nginx.conf`, `ops/frontend/nginx.conf`)가 정적 파일·SPA 화면·`/healthz`·오류 응답 모두에 붙입니다(S15P31A406-575). HSTS(`max-age=31536000`, 하위 도메인·preload 없음), `X-Content-Type-Options: nosniff`, `Referrer-Policy: strict-origin-when-cross-origin`, 그리고 `frame-ancestors`(S15P31A406-553)에 더해 스크립트를 자기 출처로만 제한하는 CSP입니다. ALB가 TLS를 끝내므로 HSTS도 Nginx가 붙이고, 브라우저는 HTTP 응답의 HSTS를 무시해 로컬 HTTP 확인에는 영향이 없습니다. CSP에 넣는 인증 서버·포털·운영 관리 출처와 사용자 앱 기본 도메인은 이미지 빌드 값(`VITE_AUTH_BASE_URL`, `VITE_PORTAL_URL`, `VITE_OPS_URL`, `SERVICE_BASE_DOMAIN`)에서 Dockerfile이 채웁니다. 배포 포털 CSP에는 `form-action`이 없습니다. AI 도구 연결 동의 폼이 인증 서버를 거쳐 AI 도구의 redirect_uri(사용자 지정 스킴 포함)로 이동하는데, 브라우저는 그 이동까지 `form-action`으로 막기 때문입니다. 백엔드 API는 Spring Security 기본 헤더(`nosniff`, `X-Frame-Options: DENY`, `Cache-Control: no-store` 등)를 그대로 씁니다.
- 플랫폼 앱 비밀값은 SSM Parameter Store(`/gscode/prod/...`)에 두고 External Secrets Operator가 Secret으로 동기화합니다. 앱은 RDS 마스터 계정 대신 앱 전용 계정(`gscode_app`)을 씁니다([ADR 0023](adr/0023-platform-ci-gitlab-runner-gitops.md)).
- 사용자 앱 환경 변수·비밀정보(ENV-01~04)는 배포 플랫폼이 플랫폼 비밀값(`/gscode/prod/*`)과 나눈 경로 `/gscode-apps/prod/<프로젝트 ID>/<이름>`에 쓰고, 배포 정의에는 이름·버전만 커밋합니다. 앱 차트의 ExternalSecret이 앱 전용 ClusterSecretStore(`gscode-app-parameter-store`, 앱 Namespace만, `/gscode-apps/prod/*`만 읽는 역할)로 실행할 때 Secret을 만들어 `envFrom`으로 넣습니다. 플랫폼 저장소(`gscode-parameter-store`)는 플랫폼 Namespace만 씁니다([ADR 0034](adr/0034-app-env-parameter-store-external-secrets.md)).
- (제안) 사용자 앱의 앱 전용 DB는 같은 RDS에 앱·버전마다 따로 둡니다(`app_{프로젝트 ID}_{번호}`, 테스트 DB·공개 DB). 앱 pod는 비밀번호 없이 RDS IAM 인증(EKS Pod Identity, 공용 역할 + 세션 태그)으로 자기 DB 사용자로만 접속하고, 플랫폼 DB(`gscode`)에는 PUBLIC `CONNECT`를 회수해 접속할 수 없습니다. 확인용 배포는 공개 DB를 복제해 테스트하고, 공개 승인은 공개 DB 최신본을 다시 복제해 마이그레이션한 뒤 전환합니다. 앱 DB만 쓰는 RDS는 따로 두지 않고, 30GB를 플랫폼 예약 10GB와 앱 몫 20GB로 나눠 앱 DB마다 500MB 한도(최대 40개)를 둡니다. 저장공간 자동 확장은 켜지 않습니다([ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md)).
- ops의 배포 플랫폼 내부 호출 JWT는 `/gscode/prod/service-tokens/ops-deployment-internal` SecureString에서 읽습니다. 플랫폼 앱 차트의 `opsDeploymentInternal.enabled=true`가 ExternalSecret을 만들어 같은 Secret의 `token` 키를 두 백엔드의 `OPS_DEPLOYMENT_INTERNAL_TOKEN`으로 주입합니다. 인증 서버 발급·등록 도구와 수동 교체 계약은 [ADR 0021](adr/0021-app-monitoring-service-tokens.md)을 따릅니다.
- 인증 서버의 Redis는 클러스터 안 pod(저장하지 않음)입니다. pod가 다시 뜨면 로그인 세션이 사라져 다시 로그인합니다.

## 미결 사항

- [x] ~~프로젝트 기간 중 "사내망"을 무엇으로 대체할지~~ → GitLab, SSAFY EC2의 Jenkins (10.16)
- [x] ~~Argo CD 도입 여부~~ → 도입, CD 담당 (10.16)
- [ ] ALB 공개 범위: 로컬 개발 환경에서 도메인으로 접속하므로 Internet-facing으로 두고 인증 서버로 보호할지
- [x] ~~ClickHouse 도입 ADR 작성~~ → 취소. ClickHouse를 쓰지 않고 접속 기록은 RDS PostgreSQL에 둡니다 (10.23, S15P31A406-189)
- [ ] SSAFY EC2 ↔ 프로젝트 계정 연결: Jenkins의 ECR Push 권한, 앱 → Prometheus 전송 경로와 보안 그룹. ~~앱 → Loki~~ → EKS 로그 수집기(Fluent Bit)가 NAT 공인 IP로 보냄, Loki 방화벽은 NAT IP·팀 IP만 허용 ([ADR 0030](adr/0030-fluent-bit-log-collector.md), S15P31A406-205·227)
- [x] ~~Grafana 등 모니터링 시각화 도구의 위치~~ → SSAFY EC2의 모니터링 Compose에 Grafana를 두고 플랫폼 개발자만 씁니다(팀원 IP 허용, 자체 로그인). 현업자·관리자 화면은 운영 관리가 맡습니다 (10.28, S15P31A406-308)
- [ ] 인증 서버 구현 방식 (Azure AD / OIDC SSO 연계). 앱 요청과의 연동은 Envoy Gateway 외부 인증으로 정했습니다([ADR 0015](adr/0015-envoy-gateway-nginx-static-gateway.md)). 앱 접근 쿠키와 판정 규칙은 S15P31A406-146에서 정합니다.
- [x] ~~Argo CD가 바라볼 배포 정의 저장소(Helm values) 구조~~ → `gscode-deploy-manifests` 저장소, 앱별 release와 routing ([ADR 0014](adr/0014-gitops-deploy-repo-argocd.md))
- [ ] Node Group 분리 방식 (물리 Node Group vs Namespace·taint)
- [x] ~~개발 / 공개 배포의 Namespace 구분 방식~~ → 앱마다 Namespace 하나에 개발·운영 release를 함께 둡니다 ([ADR 0014](adr/0014-gitops-deploy-repo-argocd.md))
- [x] MCP 서버의 배포 위치와 모듈 구성: 배포 백엔드의 `/mcp` ([ADR 0019](adr/0019-mcp-tools-from-rest-api.md))

### 인증 세션 저장소 변경 (S15P31A406-28)

로그인 세션과 리프레시 세대 및 액세스 차단 목록은 Redis에 저장합니다. 회원은 RDS PostgreSQL에 유지합니다.
[ADR 0007](adr/0007-redis-auth-session.md)에 결정과 장애 정책을 기록했습니다. 운영은 EKS 안 Redis pod(플랫폼 앱 차트)로 배치했습니다(S15P31A406-26).

접속량과 수집 상태는 분리합니다. 인증 서버는 같은 수집 작업 큐에서 Redis·DB 점검 결과를 매분 남기고, 운영 관리는 점검 실패·5분 초과 공백으로만 자동 정리를 보류합니다. DB 복구기와 권한 동기화는 앱 행 잠금·작업 상태 확인으로 전환·중단과 충돌하지 않습니다([ADR 0051](adr/0051-lifecycle-safety-and-collection-health.md)).
