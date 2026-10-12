# 시스템 아키텍처

> 상태: **설계 중** (아키텍처 설계 기간 2026.10.14 ~ 10.21). 확정된 결정은 [ADR](adr/README.md)에 기록합니다.

## 1. 전체 개요

![시스템 개요](../../assets/architecture/system-overview.png)

- **현업 사용자**는 AI 코딩 도구와 가드레일로 서비스(대시보드, 업무 앱, RAG 등)를 개발하고 플랫폼에 배포를 요청합니다.
- **표준 개발·배포 플랫폼**은 `표준 템플릿 → 자동 검증 → 승인 → 배포` 프로세스를 제공합니다.

## 2. 사용자 흐름 (개발자 로컬 → 배포 플랫폼 → CI/CD)

![사용자 흐름](../../assets/architecture/user-flow.png)

```mermaid
flowchart LR
    subgraph Local[개발자 로컬]
        L1[AI 코딩 도구 &<br/>가드레일 설치] --> L2[LLM과 함께 기획] --> L3[가드레일 저장소 클론] --> L4[구현]
    end
    subgraph Platform[배포 플랫폼]
        P1[등록] --> P2[개발 저장소 연동] --> P3[개발 배포] --> P4[공개 요청]
        P4 -->|심사 승인| P5[공개 배포]
    end
    subgraph CICD[CI/CD Pipeline]
        C1[검사] --> C2[빌드] --> C3[테스트] --> C4{아티팩트} --> C5[배포된 앱]
    end
    G[(가이드라인<br/>GitLab)] --> L3
    L4 --> P1
    P3 --> C1
    P5 --> C1
    P4 -.->|심사 거부| L4
```

- **개발 배포**: 승인 없이 개발자가 직접 확인하는 배포입니다.
- **공개 배포**: 심사(승인)를 통과해야 하며, 거부되면 개발자가 다시 구현합니다.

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

## 4. 구성 요소

| 구성 요소 | 역할 | 관련 Req. |
| --- | --- | --- |
| 배포 플랫폼 Web | Vue 3 포털: 프로젝트, 배포 요청·승인, 이력, 가이드, RAG | 1, 4~8, 11 |
| 배포 플랫폼 API | Spring Boot(Kotlin): 인증·권한, Workflow, GitLab·Jenkins 연동 | 5~8 |
| 운영 관리 기능 | 모니터링, 활용도 분석, Lifecycle | 9, 10 |
| 가드레일 저장소 | AI 규칙 파일, 표준 템플릿, Scaffold, 개발 가이드 | 1~4 |
| 거버넌스 RAG | GSC 데이터·보안 정책 질의응답 | 11 |
| GitLab | 소스·가드레일 저장소 | 1, 7 |
| Jenkins | 검사 → 빌드 → 테스트 → 이미지 Push → 배포 | 4, 7, 13, 14 |
| Nexus | 라이브러리(의존성) 저장소 | 7 |
| ECR | 컨테이너 이미지 저장소 | 7 |
| EKS + ALB | 플랫폼과 사용자 앱 실행, 호스트 기반 라우팅 | 7 |
| RDS PostgreSQL | 사용자·프로젝트·배포 설정·이력 저장 | 5~8 |
| Athena | 사내 Data Lake 조회 (샘플 데이터 연계) | 3 |
| S3 | 소스 아카이브, 빌드 산출물, 배포 로그 | 8 |
| Route 53 + ACM | `gscode.kr` DNS, 앱별 서브도메인, HTTPS 인증서 | 7 |
| Prometheus / Grafana | 메트릭 수집·시각화 | 9 |

## 5. 네트워크·도메인

- 도메인: `gscode.kr` (Route 53 호스팅 영역, ACM 인증서)
- 앱마다 서브도메인을 부여하고(예: `app1.gscode.kr`) 하나의 ALB에서 호스트 기반으로 라우팅합니다.
- 워커 노드의 아웃바운드는 NAT Gateway를, S3 접근은 Gateway VPC Endpoint를 사용합니다.
- ALB는 2개 AZ에 걸쳐 구성합니다.

## 미결 사항

- [ ] 프로젝트 기간 중 "사내망"을 무엇으로 대체할지 (SSAFY GitLab, 자체 구축 Jenkins 등)
- [ ] Internal ALB로 갈 경우 시연·E2E 테스트 접근 경로
- [ ] Node Group 분리 방식 (물리 Node Group vs Namespace·taint)
- [ ] 개발 / 공개 배포의 Namespace 구분 방식
- [ ] Nexus 운영 위치와 범위
