# 시스템 아키텍처

> 상태: **설계 중** (Sprint 1, ~10.16에 확정). 확정된 결정은 [ADR](adr/README.md)에 기록합니다.

## 1. 전체 개요

![시스템 개요](../../assets/architecture/system-overview.png)

- **현업 사용자**는 AI 코딩 도구와 가드레일로 서비스(대시보드, 업무 앱, RAG 등)를 개발하고 플랫폼에 배포를 요청합니다.
- **표준 개발·배포 플랫폼**은 `표준 템플릿 → 자동 검증 → 승인 → 배포` 프로세스를 제공합니다.

## 2. 사용자 흐름

Notion 「유저 플로우」 기준입니다. 레인은 개발자 로컬, 배포 플랫폼(앱 스토어), GitLab, 승인자, CI/CD Pipeline(Jenkins), 운영(운영 관리자 페이지) 여섯 개입니다.

![유저 플로우](../../assets/architecture/user-flow.png)

```mermaid
flowchart LR
    subgraph Local[개발자 로컬 · Codex / Claude Code]
        L0[AI 코딩 도구 +<br/>플러그인 설치] --> L1[Codex와 함께 기획] --> L2[프로젝트 생성] --> L3[저장소 클론] --> L4[구현<br/>하네스 로컬 검사]
    end
    subgraph Platform[배포 플랫폼 · 앱 스토어]
        P1[유사 앱 검색]
        P2[프로젝트 생성<br/>룰에 따라 템플릿 선택]
        P3[개발 배포 요청]
        P4[공개 요청<br/>확인한 버전 지정]
    end
    subgraph Git[GitLab]
        G1[보일러플레이트 코드<br/>AGENTS.md] -->|Fork| G2[GitLab 저장소 생성]
    end
    subgraph Approver[승인자]
        A1[심사<br/>검사 결과·데이터·공개 범위] --> A2{판정}
    end
    subgraph CICD[CI/CD · Jenkins]
        C1[검사<br/>Lint·보안 스캔·체크리스트] --> C2[빌드] --> C3[테스트] --> C4{통과?}
        C4 -->|통과| C5[(아티팩트 저장<br/>버전 태그)] --> C6[개발 환경 배포]
        C7[운영 환경 배포<br/>승인된 아티팩트 그대로]
    end
    subgraph Ops[운영 · 운영 관리자]
        O1[운영 중인 앱] --> O2[모니터링·활용도 수집] --> O3[비활성 감지] --> O4[소유자에게 알림<br/>무응답 시 관리자에게]
        O4 -->|무응답 7일| O5[중지 → 보관 → 폐기]
        O4 -.->|연장| O2
    end
    L1 <-->|MCP| P1
    L2 <-->|MCP| P2
    P2 -->|GitLab API| G1
    L4 -->|버튼 클릭 또는 MCP 호출| P3 --> C1
    C4 -.->|실패: 사유 전달| L4
    C6 -->|개발 환경에서 확인 후| P4 --> A1
    A2 -->|승인| C7 --> O1
    A2 -.->|보완 요청| L4
    A2 -->|반려| X([종료 · 사유 기록])
```

- **최초 1회**: AI 코딩 도구(Codex)와 플러그인(기획 스킬) 설치, 기획, 프로젝트 생성, 저장소 클론은 앱마다 처음 한 번만 거칩니다. Codex는 사용자가 직접 설치합니다.
- **개발 배포**: 승인 없이 파이프라인이 실행되고, 통과하면 개발 환경(`{프로젝트명}-dev.gscode.kr`)에 배포됩니다. 실패하면 사유가 AI 도구로 전달되고 현업자는 구현 단계로 돌아갑니다.
- **공개 배포**: 개발 환경에서 확인한 버전을 지정해 요청합니다. 승인되면 승인된 아티팩트를 다시 빌드하지 않고 운영 환경(`{프로젝트명}.gscode.kr`)에 배포하며, 운영 데이터 접근 권한도 함께 부여합니다. 보완 요청이면 구현부터 다시 하고, 반려면 사유를 기록하고 끝납니다.
- **알림**: 심사 결과와 배포 실패는 Teams·Outlook으로 알립니다.
- **운영**: 모니터링·활용도 수집 → 비활성 감지 → 소유자 알림(무응답 시 관리자) → 7일 무응답 시 중지 → 보관 → 폐기 순서로 처리하고, 연장하면 다시 모니터링합니다.
- 앱을 고칠 때는 '구현'부터 다시 시작합니다.

단계별로 어떤 가드레일 장치가 동작하는지는 [개발 가드레일 설계](guardrail-design.md#사용자-흐름의-단계마다-맡는-장치)를 참고합니다.

## 3. 인프라 아키텍처

두 가지 안이 있습니다. 멘토 피드백을 반영한 **안 B를 기준으로 설계를 진행**하고, 차이점은 ADR로 확정합니다.

### 안 A: 팀 초안

![팀 초안](../../assets/architecture/infra-team-draft.png)

- AWS 안에 GitLab, Jenkins, ECR, RDS(PostgreSQL)를 모두 둡니다.
- EKS를 Node Group 두 개로 나눕니다.
  - **플랫폼 운영 영역**: 운영 관리, 배포 플랫폼
  - **서비스 영역**: 사용자 앱 (Worker Node 오토스케일링)
- 외부 사용자는 ALB를 거쳐 서비스에 접근합니다.

### 안 B: 멘토 제안 (기준안)

![멘토 제안](../../assets/architecture/infra-mentor.png)

```mermaid
flowchart TB
    U[현업 사용자]
    subgraph Corp[사내망]
        GL[사내 GitLab]
        JK[사내 Jenkins]
    end
    subgraph AWS[AWS 프로젝트 계정]
        ALB[Internal ALB]
        ECR[(Amazon ECR)]
        RDS[(RDS PostgreSQL)]
        subgraph EKS[Amazon EKS]
            subgraph PF[플랫폼 운영 영역]
                OPS[운영 관리 기능]
                WEB[배포 플랫폼 Web / API]
            end
            subgraph SVC[현업 서비스 영역]
                A[App A Pod]
                B[App B Pod]
                C[App C Pod]
            end
        end
    end
    U -->|서비스 URL 접속| ALB
    U --> WEB
    ALB --> A & B & C
    WEB --> RDS
    WEB --> GL
    WEB --> JK
    GL --> JK
    JK -->|이미지 빌드·Push| ECR
    ECR -.->|이미지 Pull| C
    JK -->|Helm / kubectl| EKS
```

### 안 A와 안 B 비교

| 항목 | 안 A (팀 초안) | 안 B (멘토 제안) |
| --- | --- | --- |
| GitLab / Jenkins 위치 | AWS 내부 | **사내망** (기존 사내 인프라 활용) |
| ALB | 외부(Internet-facing) | **Internal ALB** (사내망 전용) |
| 배포 방식 | kubectl로 EKS 조작 | **Jenkins에서 Helm / kubectl** |
| 플랫폼 ↔ CI 연동 | 플랫폼 → GitLab | 플랫폼 → GitLab, Jenkins 직접 호출 |
| Node Group | 플랫폼/서비스 분리, 오토스케일링 명시 | 영역 분리 (논리적) |

### 기획 발표 아키텍처 (10.16 중간 평가)

- 사용자의 요청은 **ALB를 거쳐 Amazon EKS**로 들어갑니다.
- EKS 안에는 배포 요청·승인·대시보드를 제공하는 **GSCode Web/API**와, 현업이 만들어 배포한 **사용자 서비스**가 있습니다.
- 배포 요청이 생기면 **Jenkins가 CI/CD 파이프라인과 빌드**를 수행하고, 컨테이너 이미지를 **Amazon ECR**에 저장합니다. EKS는 이 이미지를 가져와 사용자 서비스를 배포합니다.
- 서비스 정보와 배포 이력 등 메타데이터는 **Amazon RDS**에 저장합니다.
- 현업 사용자는 GSCode만 이용하지만, 내부적으로는 회사의 표준 CI/CD와 클라우드 인프라를 그대로 활용합니다.

### 멘토 피드백 (10.15, 3차 멘토링)

- 기회가 될 때 쿠버네티스를 경험해 보는 것이 좋습니다. 다만 EKS는 쉽지 않아 공부가 많이 필요합니다.
- EKS에 올릴 때 Argo CD를 고려해 봅니다.
- Athena는 Data Lake용 SQL로 생각하면 됩니다. 현업이 Data Lake 데이터를 직접 가져와 로컬에서 개발하게 해도 되며, Athena 권한 관련 내용은 빼도 됩니다.
- 내부 데이터에는 접근할 수 없다고 보고, 샘플은 오피넷 API(유가 공공 데이터)로 만듭니다.
- SSAFY 교보재로 개발하다가 결과물을 보고 GS칼텍스 내부로 이관할 수 있습니다.

## 4. 구성 요소

| 구성 요소 | 역할 |
| --- | --- |
| 배포 플랫폼 Web | Vue 3 포털: 대시보드, 앱 스토어, 배포관리, 배포 승인, 운영 현황, 개발·보안 가이드 ([화면 기획](../01-project/screens.md)) |
| 배포 플랫폼 API | Spring Boot(Kotlin): 인증·권한, Workflow, GitLab·Jenkins 연동 ([API 명세](api-spec.md)) |
| MCP 서버 | AI 코딩 도구(Codex·Claude Code)가 개인 액세스 토큰으로 호출하는 도구 제공. 플랫폼 API를 호출합니다. |
| 운영 관리 기능 | 모니터링, 활용도 분석, Lifecycle |
| 가드레일 저장소 | AI 규칙 파일, 표준 템플릿, Scaffold, 개발 가이드 ([개발 가드레일 설계](guardrail-design.md)) |
| 거버넌스 RAG | GSC 데이터·보안 정책 질의응답. 문서 원본은 S3, 임베딩은 pgvector |
| GitLab | 소스·가드레일 저장소. 프로젝트 등록 시 템플릿 저장소를 Fork |
| Jenkins | 검사 → 빌드 → 테스트 → 이미지 Push → 개발 배포. 공개 배포는 승인된 이미지를 그대로 사용 |
| Nexus | 라이브러리(의존성) 저장소 |
| ECR | 컨테이너 이미지 저장소 (버전 태그) |
| EKS + ALB | 플랫폼과 사용자 앱 실행, 호스트 기반 라우팅 |
| RDS PostgreSQL | 사용자·프로젝트·배포 설정·이력 저장 ([ERD](erd.md)) |
| Athena | 사내 Data Lake 조회 (샘플 데이터 연계) |
| S3 | 운영 관리 버킷: 배포 로그, 중지 전 앱 DB 백업, 소스 아카이브, 빌드 산출물 / 가이드라인 문서 버킷: 개발 가이드라인 문서, RAG 문서 원본 |
| Route 53 + ACM | `gscode.kr` DNS, 앱별 서브도메인, HTTPS 인증서 |
| Prometheus / Grafana | 리소스 사용량·헬스체크 메트릭 수집·시각화 |
| Loki | 앱 오류 로그 수집 |
| AWS Bedrock | 플랫폼 안의 LLM 기능(AI 코드 검수, RAG). 고객사가 Claude API 제공 예정 |

## 5. 네트워크·도메인

- 리전: `us-east-2` (오하이오). 리소스는 [Terraform](../../../infra/terraform/README.md)으로 관리합니다.
- 도메인: `gscode.kr` (Route 53 호스팅 영역, ACM 인증서)
- 공개 배포 주소는 `{프로젝트명}.gscode.kr`, 개발 배포 주소는 `{프로젝트명}-dev.gscode.kr`입니다. 접미사 방식이라 와일드카드 인증서 `*.gscode.kr` 하나로 두 주소를 모두 처리합니다.
- 하나의 ALB에서 호스트 기반으로 라우팅합니다.
- 워커 노드의 아웃바운드는 NAT Gateway를, S3 접근은 Gateway VPC Endpoint를 사용합니다.
- ALB는 2개 AZ에 걸쳐 구성합니다.

## 미결 사항

- [ ] 프로젝트 기간 중 "사내망"을 무엇으로 대체할지 (SSAFY GitLab, 자체 구축 Jenkins 등)
- [ ] Internal ALB로 갈 경우 시연·E2E 테스트 접근 경로
- [ ] Node Group 분리 방식 (물리 Node Group vs Namespace·taint)
- [ ] 개발 / 공개 배포의 Namespace 구분 방식
- [ ] Nexus 운영 위치와 범위
- [ ] Argo CD 도입 여부 (멘토 권고: 고려)
- [ ] MCP 서버의 배포 위치와 모듈 구성
