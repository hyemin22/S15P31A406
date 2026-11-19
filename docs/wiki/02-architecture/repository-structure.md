# 저장소 구조

> 상태: **제안**. 모듈을 추가할 때 이 문서와 `AGENTS.md`를 함께 갱신합니다.

하나의 GitLab 저장소(`S15P31A406`)를 모노레포로 사용하는 안입니다.

```text
.
├── .claude/skills/           # Claude Code용 저장소 스킬: 로컬 통합 테스트 올리기·내리기·테스트 데이터·샘플 배포, Harbor 연결 확인, 운영 AWS 상태·비용 점검 — 추가됨
├── .agents/skills/           # Codex용 저장소 스킬: 같은 5개 작업, Windows 셸 실행 절차 포함 — 추가됨
├── compose.yml               # 로컬 통합 테스트 인프라: PostgreSQL, Redis, Jenkins(include), SeaweedFS(S3 대신) — 추가됨
├── .gitlab-ci.yml            # 플랫폼 자체 CI: MR·develop에서 바뀐 모듈 검증, Dockerfile 변경 시 arm64 빌드 확인, master에서 표준 템플릿을 템플릿 저장소에 동기화 (ADR 0023) — 추가됨
├── settings.gradle.kts       # 백엔드 멀티 프로젝트: auth, deployment, ops, auth-token, rules, notification-webhook (ADR 0008) — 추가됨
├── build.gradle.kts          #   플러그인 버전, JDK 21, Kotlin·ktlint·JUnit 공통 설정 — 추가됨
├── gradlew, gradle/          #   Gradle wrapper (루트 하나) — 추가됨
├── common/
│   ├── auth-token/           # 플랫폼 JWT 공통 모듈: 역할·클레임·검증·사용자 정보, 테스트용 토큰 발급기 — 추가됨
│   ├── db/                   # 공통 DB 스키마 원본 schema.sql: 인증·배포·운영 관리 전체 DDL. Gradle 프로젝트가 아니라 파일만 둠 (ADR 0026) — 추가됨
│   ├── notification-webhook/ # 외부 알림 공통 모듈: Teams·Outlook 워크플로 웹훅 발송, 커밋 뒤 비동기 발송·재시도. 운영 관리·배포 플랫폼이 씀 — 추가됨
│   └── rules/                # 개발 규칙 공통 모듈: 규칙 파일 형식·검증, S3 rules/ 읽기·업로드 (ADR 0040) — 추가됨
├── auth/                     # 인증 서버: OIDC, JWT, Redis 세션 (포트 8082, Dockerfile 포함) — 추가됨
├── ops/                      # 운영 관리 (모니터링, 활용도 분석, Lifecycle) — 추가됨
│   ├── frontend/             #   Vue 3 + TypeScript + Vite, Vue Router, Pinia (포트 5173)
│   └── backend/              #   Spring Boot 4 + Kotlin, Gradle Kotlin DSL (포트 8080)
├── deployment/               # 배포 플랫폼 — 추가됨
│   ├── frontend/             #   배포 포털: Vue 3 + TypeScript + Vite, x- 컴포넌트 원본 src/components/x (포트 5173). 앱 주소의 플랫폼 머리말(src/app-shell, 포트 5176)
│   └── backend/              #   플랫폼 API: Spring Boot 4 + Kotlin, Gradle Kotlin DSL (포트 8080)
├── development-guardrail/    # 하네스 가드레일
│   ├── plugins/              #   GSCode 플러그인 (기획·배포 스킬, MCP 연결, 마켓플레이스 파일) — 추가됨
│   ├── templates/            #   프로젝트 생성용 표준 템플릿 (정적 앱 frontend, FE+BE+DB fullstack, 각각 AGENTS.md·CLAUDE.md 포함) — 추가됨
│   ├── policies/             #   개발 규칙 원본 (common, frontend, backend). master 병합 때 CI가 S3 rules/에 올림 (ADR 0040)
│   ├── agents/               #   AI 안내 파일과 Git Hook의 설계 (안내 파일은 각 템플릿에 둠)
│   ├── checks/               #   개발 단계 간단 검증 (structure, lint, build, secret)
│   ├── samples/              #   가드레일 검증용 샘플 앱 (통합 테스트용)
│   └── tests/                #   가드레일 자체 테스트
├── rag/                      # GSC 거버넌스 RAG (Gradle :rag, 배포 백엔드가 포함, ADR 0044) — 추가됨
│   ├── src/main/kotlin/      #   e5-small 임베딩(Spring AI EmbeddingModel), 정책 문서 수집, pgvector 검색, 공개 요청 기획서 보안 검사
│   └── src/main/resources/governance/  # 1차 보안 문서 (개인정보 보호법·고시 조문, 개발보안 가이드 요약)
├── infra/
│   ├── helm/                 #   플랫폼·앱 공통 Helm 차트
│   ├── k8s/                  #   클러스터 매니페스트 — 추가됨
│   │   ├── platform/         #     운영·로컬 공용: Gateway(Envoy Gateway), Nginx 정적 게이트웨이 (ADR 0015)
│   │   ├── local/            #     로컬 Docker Desktop Kubernetes: 준비·확인·샘플 배포 스크립트, Harbor·Argo CD 값
│   │   └── eks/              #     운영 EKS: Load Balancer Controller·Envoy Gateway·Argo CD 설치, ALB Ingress (infra/k8s/README.md)
│   ├── jenkins/              #   Jenkins 이미지·JCasC·Job DSL·파이프라인(현재 더미), 공유 라이브러리 — 추가됨
│   ├── ansible/              #   SSAFY EC2 구성: Docker 설치, Jenkins Docker Compose 기동 (ADR 0009) — 추가됨
│   └── terraform/            #   AWS 리소스 (bootstrap: state 버킷, platform: VPC·EKS·RDS 등, ADR 0003)
├── samples/                  # 샘플 대시보드 3종 (요구사항의 프로젝트 검증)
├── tools/
│   ├── load-test/            #   서버 스트레스 테스트: k6 시나리오 ST-00~09, 사전 확인·전송량 계산·로컬 리허설, 서버 지표 수집, 표·그래프 보고서 생성 (ADR 0058)
│   ├── local-login/          #   로컬 통합 테스트용 임시 로그인 페이지 (포트 5175, 배포하지 않음) — 추가됨
│   ├── pglite-probe/         #   PGlite ↔ Spring/JDBC 격리 검증 (-PpgliteProbe로만 포함, ADR 0045)
│   └── start-launcher/        #   Windows 시작 도우미: 설치·실행 주소·Codex·저장소 인계 (S15P31A406-214)
├── backups/                  # 보관용 데이터 백업 (앱·CI가 읽지 않음) — 추가됨
│   └── aws-final-20261120/   #   운영 AWS 정리 전 RDS 덤프 7개·역할, S3 문의 첨부·썸네일, SSM 이름 (S15P31A406-614)
└── docs/                     # 지식 저장소 (스키마 변경 이력은 wiki/02-architecture/db-changes/)
```

백엔드 모듈은 저장소 루트의 Gradle 멀티 프로젝트로 빌드합니다. 루트에서 `./gradlew build`로 전체를, `./gradlew :deployment:bootRun`처럼 `:<모듈>:<태스크>`로 모듈 하나를 실행합니다([ADR 0008](adr/0008-backend-multi-project-shared-jwt.md)).

DB 스키마 원본은 `common/db/schema.sql` 하나입니다. 세 백엔드가 같은 DB를 쓰므로 `common/`에 두고, 로컬 compose·각 모듈의 통합 테스트·운영 `db-init.sh`가 이 파일로 빈 DB를 만듭니다. 이미 있는 DB의 변경은 [DB 변경 이력](db-changes/README.md)의 버전 문서로 적용합니다([ADR 0026](adr/0026-shared-db-schema-source-and-versioned-changes.md)).

루트 `compose.yml`, `infra/k8s/local/`, `tools/local-login/`의 사용법은 [로컬 통합 테스트](../03-conventions/local-e2e.md)에 있습니다.
회사 안내의 localhost:3000 콜백을 독립적으로 시험하는 도구는 [`tools/oidc-probe/`](../../../tools/oidc-probe/README.md)입니다. Gradle `:oidc-probe`로 실행하며 DB 없이 검증된 ID 토큰의 클레임을 일회성으로 표시합니다. 플랫폼 배포에는 포함하지 않습니다.
로컬 앱 DB 후보의 호환성 검증은 [`tools/pglite-probe/`](../../../tools/pglite-probe/README.md)에 있습니다. `-PpgliteProbe`로 선택한 경우만 Gradle에 포함되며 일반 빌드·배포·플랫폼 PostgreSQL 설정은 바꾸지 않습니다. C# Tray 본체는 철회했으며, NSIS의 WSL2·Docker 준비는 `tools/start-launcher/`에서 관리합니다([ADR 0049](adr/0049-wsl-docker-local-runtime.md)).
Codex 스킬은 `.agents/skills/<이름>/SKILL.md`에 두며, `$local-e2e-up`처럼 요청하거나 작업 설명에 따라 선택됩니다. Claude Code용 원본은 `.claude/skills/`에 있습니다. 공통 테스트 절차가 바뀌면 두 경로의 해당 스킬을 함께 갱신합니다.
사용자 앱의 차트와 앱별 배포 정의는 이 저장소가 아니라 별도 저장소 [`gscode-deploy-manifests`](https://lab.ssafy.com/gscode/gscode-deploy-manifests)에 있습니다([ADR 0014](adr/0014-gitops-deploy-repo-argocd.md)).

`development-guardrail/`의 폴더별 역할과 사용자 프로젝트 구조는 [개발 가드레일 설계](guardrail-design.md#가드레일-저장소-구조)에 있습니다.

## 고려 사항

- 템플릿(`development-guardrail/templates/`)은 사용자가 Fork하는 템플릿 저장소의 원본입니다. 나중에 별도 저장소로 분리할 수 있습니다.
  - [기능 명세](../01-project/feature-spec.md#프로젝트-등록)는 프로젝트 등록 시 GitLab API로 표준 템플릿 저장소를 Fork하도록 정했습니다.
  - 템플릿으로 만든 사용자 프로젝트 구조는 [개발 가드레일 설계](guardrail-design.md#사용자-프로젝트-구조)에 있습니다.
  - 사용자 앱의 프론트엔드는 S3·CloudFront로, 백엔드는 EKS 컨테이너로 배포합니다([ADR-0005](adr/0005-static-frontend-s3-cloudfront.md)). 플랫폼 자체(`deployment/`, `ops/`)의 배포 방식과는 별개입니다.
- `development-guardrail/`에서 내용이 있는 폴더는 `plugins/`와 `templates/`입니다. 나머지 하위 폴더에는 역할을 적은 `README.md`만 있습니다.
- 정책 원본(`development-guardrail/policies/`)은 사용자 프로젝트에 복사하지 않습니다. Jenkins가 공유 라이브러리로 이 원본을 읽어 판정합니다.
- `development-guardrail/samples/`는 가드레일이 제대로 동작하는지 확인하는 통합 테스트용이고, 최상위 `samples/`는 템플릿에서 시작해 플랫폼으로 배포하는 샘플 대시보드 3종입니다.
- 샘플 대시보드는 "외부 사용자가 만든 앱"을 흉내 내므로 플랫폼 코드에 의존하지 않게 합니다.
- Jenkins 파이프라인은 경로별 변경 감지로 해당 모듈만 빌드합니다.
