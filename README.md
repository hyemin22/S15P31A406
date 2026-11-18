# GSCode

> **AI 코딩 결과물 표준 개발 및 자동 배포 플랫폼**
> 개발 가드레일과 자동 배포 플랫폼 구현 · GS칼텍스 기업연계 프로젝트

SSAFY 15기 2학기 자율 프로젝트 · 서울 4반 **A406** · 팀 **OS (Oil Software)**

---

## 프로젝트 소개

현업 부서에서는 AI 코딩 도구로 웹앱과 대시보드를 빠르게 만들고 있습니다. 하지만 사내망에 배포하는 단계에서 기술 스택, 보안, 권한, 운영 기준이 표준화되어 있지 않아 배포 지연, 보안 검토 누락, 운영 책임 불명확, 중복 개발 같은 문제가 생깁니다.

GSCode는 이 문제를 두 축으로 해결합니다.

| 축 | 설명 |
| --- | --- |
| **하네스 가드레일** | AI 코딩 도구가 사내 표준 아키텍처·보안 정책을 자동으로 따르도록 하는 규칙 파일, 표준 템플릿·Scaffold, 개발 가이드, 거버넌스 RAG |
| **배포·운영 플랫폼** | SSO 기반 권한 관리, 배포 요청·승인 Workflow, CI/CD 자동 배포(EKS), 배포 이력, 서비스 모니터링, 비활성 서비스 Lifecycle 관리 |

![시스템 개요](docs/assets/architecture/system-overview.png)

## 핵심 기능

- **개발 가드레일**: 표준 템플릿(Vue 3 + Spring Boot/Kotlin), Scaffold 생성, SSO·공통 UI·데이터 연계 샘플, Unit/Integration/E2E 테스트 환경
- **배포 플랫폼**: 사내망 CI/CD 파이프라인, Azure AD/OIDC SSO 로그인·권한, 배포 요청·승인 Workflow, 요청·배포 이력
- **운영 관리**: 서비스 현황 모니터링, 대시보드 활용도 분석, 비활성 서비스 식별·Lifecycle 관리
- **GSC 거버넌스 RAG**: GSC 데이터·보안 정책 기반 개발 기준 질의응답
- **검증**: 가드레일로 샘플 대시보드 3종을 개발하고 플랫폼으로 배포
- **추가 기능**: 코드 품질·보안 검사(Lint, 취약점), 배포 전 Check List 자동 검증, Teams·Outlook 배포 알림

자세한 내용은 [요구사항 문서](docs/wiki/01-project/requirements.md)를 참고하세요.

## 기술 스택

| 영역 | 기술 |
| --- | --- |
| Frontend | Vue.js 3, TypeScript, Nginx |
| UI | GSC X 디자인 기준의 `x-` 컴포넌트(직접 구현, 아이콘은 Lucide로 그림), 폰트 Pretendard |
| Backend | Kotlin, Spring Boot, RESTful API |
| Database / Data Lake | PostgreSQL 16, AWS Athena |
| 인증 / 보안 | Azure AD (Microsoft Entra ID), OIDC SSO |
| CI/CD · 형상관리 | GitLab, Jenkins |
| 인프라 | AWS EKS, ECR, ALB, RDS, S3, Route 53 |
| 오픈소스 | ESLint, ktlint, SonarQube, Trivy, Prometheus, Grafana, Helm, Swagger(springdoc) |

자세한 내용은 [기술 스택 문서](docs/wiki/02-architecture/tech-stack.md)를 참고하세요.

## 저장소 구조

```text
.
├── AGENTS.md                 # AI 코딩 에이전트(Codex, Claude Code 등) 작업 규칙
├── README.md
├── settings.gradle.kts       # 백엔드 Gradle 멀티 프로젝트 (auth, deployment, ops, auth-token, rules, notification-webhook)
├── build.gradle.kts          # 백엔드 공통 빌드 설정 (플러그인 버전, JDK 21, Kotlin, ktlint)
├── gradlew, gradle/          # Gradle wrapper
├── auth/                     # 인증 서버: OIDC SSO, 플랫폼 JWT 발급, Redis 로그인 세션 (Spring Boot/Kotlin)
├── common/
│   ├── auth-token/           # 백엔드 공통 모듈: 플랫폼 JWT 역할·클레임·검증
│   └── notification-webhook/ # 백엔드 공통 모듈: Teams·Outlook 웹훅 알림 발송
├── deployment/               # 배포 플랫폼: frontend(배포 포털, Vue 3) · backend(플랫폼 API, Spring Boot/Kotlin)
├── ops/                      # 운영 관리: frontend(Vue 3) · backend(Spring Boot/Kotlin)
├── development-guardrail/    # 하네스 가드레일: GSCode 플러그인, 표준 템플릿, 정책, 로컬 검사
├── infra/                    # 인프라 코드 (Terraform, Ansible, Jenkins 설정)
├── docs/
│   ├── assets/               # 아키텍처·요구사항·화면 이미지
│   └── wiki/                 # 지식 저장소 (프로젝트, 아키텍처, 컨벤션, 팀, ADR)
├── .gitlab/                  # 이슈·MR 템플릿
└── .run/                     # IntelliJ 실행 설정
```

> 나머지 모듈(`rag/`, `samples/` 등)은 설계를 확정한 뒤 추가합니다.
> 예정된 구조는 [저장소 구조 문서](docs/wiki/02-architecture/repository-structure.md)를 참고하세요.

## 빌드와 실행

백엔드(`auth`, `deployment/backend`, `ops/backend`, `common/auth-token`, `common/rules`, `common/notification-webhook`)는 저장소 루트의 Gradle 멀티 프로젝트입니다([ADR 0008](docs/wiki/02-architecture/adr/0008-backend-multi-project-shared-jwt.md)). 명령은 저장소 루트에서 실행합니다.

```sh
./gradlew build                  # 백엔드 전체: 컴파일 + ktlint + 테스트 (Testcontainers라 Docker 필요)
./gradlew :deployment:bootRun    # 모듈 하나 실행 (auth, deployment, ops)
./gradlew :ops:ktlintFormat      # 모듈 하나 포맷
```

프론트엔드(`deployment/frontend`, `ops/frontend`)는 각 폴더에서 npm으로 실행합니다. 모듈별 실행 방법과 환경 변수는 각 모듈의 README를, 버전과 로컬 세팅은 [개발 환경 문서](docs/wiki/03-conventions/dev-environment.md)를 참고하세요.

## 문서 (Wiki)

| 문서 | 내용 |
| --- | --- |
| [Wiki 홈](docs/wiki/README.md) | 전체 문서 목차 |
| [포팅 매뉴얼](exec/porting-manual.md) | 설치·실행·운영 이관 절차 |
| [프로젝트 개요](docs/wiki/01-project/overview.md) | 배경, 목표, 벤치마킹 |
| [요구사항](docs/wiki/01-project/requirements.md) | GSC 요구명세서, 기능 정의 |
| [시스템 아키텍처](docs/wiki/02-architecture/system-architecture.md) | 인프라 구성, 배포 흐름 |
| [개발 컨벤션](docs/wiki/03-conventions/README.md) | Git, 커밋, 코드 스타일 |
| [팀·일정](docs/wiki/04-team/README.md) | 역할, 일정, 예산, 협업 도구 |

## 팀 OS (Oil Software)

강민수 (팀장), 나건우, 송현규, 안혜민, 유정균, 정예준

> 역할 분담은 미정입니다. 확정되면 [팀 문서](docs/wiki/04-team/README.md)에 기록합니다.

## 일정

2026.10.12 ~ 2026.11.19 (6주)

| 날짜 | 일정 |
| --- | --- |
| 10.16 | 중간 평가 (기획 발표) |
| 10.22 | 1차 개발 (MVP 완성) |
| 11.05 | 2차 개발 (기능 완성) |
| 11.12 | 개발 마감 (QA 완료) |
| 11.19 | 최종 평가 (발표) |

정기 멘토링은 매주 목요일 10:00이고, 멘토링 후 일지를 작성합니다. 주간 보고는 매주 제출합니다.
자세한 내용은 [개발 일정](docs/wiki/04-team/schedule.md)을 참고하세요.
