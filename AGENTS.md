# AGENTS.md

AI 코딩 에이전트(Codex, Claude Code 등)가 이 저장소에서 작업할 때 따르는 규칙입니다.
사람 팀원에게도 같은 규칙이 적용됩니다. 규칙이 바뀌면 이 파일을 먼저 고칩니다.

## 프로젝트 한 줄 요약

GS칼텍스 기업연계 프로젝트 **GSCode**: AI 코딩 결과물이 사내 표준을 따르도록 하는 **하네스 가드레일**과,
그 결과물을 검증·승인·배포·운영하는 **배포 플랫폼**을 만듭니다.
배경과 요구사항은 [`docs/wiki/01-project/`](docs/wiki/01-project/)에 있습니다.

## 작업 전에 읽을 문서

| 작업 | 먼저 읽을 문서 |
| --- | --- |
| 기능 구현 | [`requirements.md`](docs/wiki/01-project/requirements.md) (어떤 기능에 해당하는지 확인) |
| 구조·인프라 변경 | [`system-architecture.md`](docs/wiki/02-architecture/system-architecture.md), [`adr/`](docs/wiki/02-architecture/adr/) |
| 커밋·브랜치·MR | [`git-convention.md`](docs/wiki/03-conventions/git-convention.md) |
| 코드 작성 | [`code-convention.md`](docs/wiki/03-conventions/code-convention.md) |
| 로컬 세팅·버전 맞추기 | [`dev-environment.md`](docs/wiki/03-conventions/dev-environment.md) |
| 인증·배포·운영 함께 띄우기 | [`local-e2e.md`](docs/wiki/03-conventions/local-e2e.md) |
| 용어가 헷갈릴 때 | [`glossary.md`](docs/wiki/glossary.md) |

## 기술 스택 (고객 요구사항, 임의 변경 금지)

- Frontend: **Vue.js 3 + TypeScript**, Nginx
  - UI: 모든 프론트엔드는 사내 디자인 기준 **GSC X**의 `x-` 컴포넌트(`src/components/x/`, 기준 문서 `DESIGN.md`·`ICONS.md`)로만 만듭니다. shadcn-vue·Tailwind CSS와 다른 UI 라이브러리를 쓰지 않습니다 ([ADR 0038](docs/wiki/02-architecture/adr/0038-gsc-x-design-system.md)).
  - x- 컴포넌트 원본은 `deployment/frontend/src/components/x/`입니다. 운영 관리·템플릿의 같은 폴더는 복사본이라 직접 고치지 않고, 원본을 고친 뒤 `deployment/frontend`에서 `npm run sync:x`로 맞춥니다.
  - 폰트: npm 패키지로 받은 **Pretendard**만 씁니다. 외부 웹 폰트(CDN) URL을 쓰지 않습니다.
- Backend: **Spring Boot + Kotlin**, RESTful API
- DB / Data Lake: **PostgreSQL 16**, **AWS Athena** (SQL)
- 인증: **Microsoft Entra ID(Azure AD) / OIDC SSO** (멘토 안내에 따른 전환, S15P31A406-314, ADR 0037)
- CI/CD: **GitLab, Jenkins** → Amazon ECR → **Amazon EKS** (ALB)

스택 밖의 언어·프레임워크·주요 라이브러리를 추가하려면 먼저 ADR(`docs/wiki/02-architecture/adr/`)을 작성하고 팀 합의를 받습니다.

## 저장소 구조

현재는 문서, 인증 서버(`auth/`), 운영 관리 모듈(`ops/`), 배포 플랫폼 모듈(`deployment/`), 백엔드 공통 모듈(`common/`), 가드레일의 GSCode 플러그인(`development-guardrail/plugins/`)과 표준 템플릿(`development-guardrail/templates/`: 정적 앱 `frontend`, FE+BE+DB `fullstack`), 로컬 통합 테스트 인프라(루트 `compose.yml`)와 임시 로그인 페이지(`tools/local-login/`)가 있습니다. 나머지 모듈은 아래 구조로 추가할 예정이며, 확정되면 이 섹션과
[`repository-structure.md`](docs/wiki/02-architecture/repository-structure.md)를 함께 갱신합니다.
백엔드(`auth`, `deployment/backend`, `ops/backend`, `common/auth-token`, `common/rules`, `common/notification-webhook`, `rag`)는 저장소 루트의 Gradle 멀티 프로젝트로 빌드합니다. 루트에서 `./gradlew :<모듈>:<태스크>`로 실행합니다([ADR 0008](docs/wiki/02-architecture/adr/0008-backend-multi-project-shared-jwt.md)).

```text
auth/                   # 인증 서버: OIDC 연동, JWT 발급·검증, Redis 로그인 세션
common/                 # 백엔드 공통: auth-token (플랫폼 JWT 역할·클레임·검증), rules (개발 규칙 묶음 형식·검증·S3 저장, ADR 0025), notification-webhook (Teams·Outlook 웹훅 발송·재시도), db (인증·배포·운영 관리 공통 DB 스키마 원본 schema.sql, ADR 0026)
ops/                    # 운영 관리: frontend/ (Vue 3 + TS), backend/ (Spring Boot + Kotlin)
deployment/             # 배포 플랫폼: frontend/ (배포 포털, Vue 3 + TS), backend/ (플랫폼 API, Spring Boot + Kotlin)
development-guardrail/  # 하네스 가드레일: GSCode 플러그인, 표준 템플릿, 정책, AI 규칙 파일, 로컬 검사
rag/                    # GSC 거버넌스 RAG: 정책 문서 임베딩(e5-small)·pgvector 검색·공개 요청 때 기획서 보안 검사. 배포 백엔드가 라이브러리로 포함 (ADR 0044)
infra/                  # Helm 차트, k8s 매니페스트(k8s/platform 공용, k8s/local 로컬 Kubernetes, k8s/eks 운영 EKS), Jenkins 설정·파이프라인, IaC(Terraform, Ansible)
samples/                # 가드레일 검증용 샘플 대시보드 3종
tools/                  # 개발 보조 도구: load-test (k6 서버 스트레스 테스트, ADR 0058), local-login (로컬 임시 로그인), oidc-probe (회사 OIDC 진단), start-launcher (Windows 시작 도우미), pglite-probe (선택 실행하는 로컬 DB 호환성 검증)
backups/                # 보관용 데이터 백업: aws-final-20261120 (운영 AWS 정리 전 RDS 덤프·S3 문의 첨부·썸네일·SSM 이름, S15P31A406-614). 앱·CI가 읽지 않음
compose.yml             # 로컬 통합 테스트 인프라 (PostgreSQL, Redis, Jenkins, SeaweedFS)
.gitlab-ci.yml          # 플랫폼 자체 CI: MR·develop 검증(린트·테스트·이미지 빌드), master 템플릿 저장소 동기화, SSAFY EC2 Runner (ADR 0023)
.claude/skills/         # 이 저장소 작업용 에이전트 스킬: local-e2e-up/down/data/deploy-sample, local-k8s-harbor-check (로컬 통합 테스트 실행), local-prod-frontend (로컬 프론트를 운영 백엔드에 붙여 띄우기), aws-cost-check (운영 AWS 상태·비용 점검)
docs/                   # 지식 저장소 (wiki) 와 이미지
```

## 작업 규칙

### AI Skill 최소 사용

- 사용자 앱의 로컬 개발·기능 시연·검사는 Docker Desktop의 WSL2 Linux 엔진을 기본으로 합니다. 앱별 로컬 실행 구성을 확인하고 개발 요청 범위에서 컨테이너와 PostgreSQL 16을 실행해 가상 샘플데이터로 주요 기능을 보여 줍니다. 앱 전용 저장은 재시작 후에도 보존하며 로컬 데이터·시드·실행 설정은 배포와 분리합니다. 기획·배포 스킬과 템플릿의 `AGENTS.md`도 이 기준을 따릅니다. 이 규칙의 적용 대상은 표준 템플릿으로 만드는 사용자 앱이며, 플랫폼 저장소의 기존 로컬 통합 테스트 명령은 해당 문서를 따릅니다.

- HTTP로 여는 시안·로컬 미리보기는 서버 실행 후 해당 화면 URL의 정상 HTTP 응답을 확인한 뒤 사용자에게 연다. 실행 로그의 `ready`만으로 접속 가능하다고 판단하지 않는다. 연결 실패 시 실행 상태·권한·포트 등 실제 원인을 확인하고 해결한 뒤 기존 탭에서 재시도하며, 재시도용 새 탭을 만들지 않는다. 기존 탭을 사용할 수 없을 때만 새 탭으로 대체한다. 자동 재시도는 최대 3회로 제한하고 계속 실패하면 확인하지 못한 이유를 알린다.

- 새 앱을 기획하거나 프로젝트 생성을 요청할 때는 `development-guardrail/plugins/gscode/skills/gscode-plan/SKILL.md`의 절차를 따릅니다. 이미 생성된 앱의 코드 수정에는 기획 Skill을 다시 적용하지 않습니다.
- 사용자 앱의 확인 순서는 기획 초안 → 데이터·보안 주의사항과 생성 승인 → 저장소 생성 → 개발 단계 디자인·레이아웃 시안 승인 → 자율 구현·검사 → 확인용 배포 승인·요청 → 확인용 화면 검토 → 공개 요청 승인·제출입니다. 기능·자료·이름별 설문이나 별도 구현 계획 승인 단계를 추가하지 않습니다.
- 확인용 배포·배포 실패 확인·공개 요청은 `development-guardrail/plugins/gscode/skills/gscode-deploy/SKILL.md`를 따릅니다. 같은 범위의 확인용 배포 동의는 commit·push·배포 요청을 포함하며 다시 묻지 않습니다. 공개 요청은 화면 검토 후 별도 동의를 받습니다.
- 사용자 앱의 시안·개발·확인용·운영 화면은 `docs/wiki/01-project/screens.md`의 「사용자 앱의 디자인 적용 범위」를 따릅니다. 템플릿의 `x-` 컴포넌트와 `DESIGN.md`를 따르되 서비스 본문만 만들고, 상단 내비게이션 바(GNB)·사이드 메뉴바(LNB)·플랫폼 헤더·로고·계정 메뉴·GS 그라디언트 띠는 앱에 추가하지 않습니다.
- 승인된 범위의 구현·오류 수정·테스트는 자율 수행합니다. 파일·코드·설정·실행 결과·MCP 응답으로 확인한 사실과 추정·미확인을 구분하고, 오류는 실제 환경부터 확인합니다. 템플릿 설명과 실제 사용 기술을 혼동하지 않습니다.
- 사용자 앱의 기능을 추가·변경·삭제하면 같은 작업에서 `PLAN.md`의 기존 「할 수 있는 일」 표와 관련 목적·자료·확인 사항을 갱신합니다. 문서 하단에 변경 설명을 덧붙이는 것으로 대신하지 않으며, 기존 사용자 편집과 무관한 항목은 보존합니다. 이 문서 동기화에 기획 Skill 재호출이나 별도 승인을 추가하지 않습니다.
- 기능·권한·운영 상태·알림 문구를 요구사항이나 현재 상태에 없는 내용까지 임의로 추가하지 않습니다. 공통 플랫폼 헤더는 앱에 생성하지 않고, 데이터가 사라질 수 있는 저장 방식은 결과·위험·대안을 설명한 뒤 승인받습니다.

1. **요구사항 연결**: 기능 작업은 JIRA 이슈에 연결하고, 어떤 기능(예: 배포 요청과 승인)에 해당하는지 MR에 적습니다. 요구사항에 없는 기능을 임의로 추가하지 않습니다.
2. **작은 변경**: 한 MR에는 한 가지 목적만 담습니다. 관련 없는 리팩터링·포맷 변경을 섞지 않습니다.
3. **테스트**: 동작을 바꾸는 코드는 테스트를 함께 작성합니다(Unit → Integration → E2E). 테스트를 실행하지 못했다면 MR에 그 사실을 적습니다.
4. **문서 동기화**: API, 스키마, 아키텍처, 컨벤션이 바뀌면 같은 MR에서 `docs/wiki/`를 갱신합니다.
   - **API/MCP 공통 노출**: 배포 플랫폼에 API를 추가하거나 바꾸면, 현업자가 부를 수 있는 API는 `@McpApi`로 MCP 도구로도 열고 아니면 `@McpExcluded`로 이유를 적습니다. API 명세의 MCP Tool 칸도 같은 MR에서 고칩니다([규칙](docs/wiki/02-architecture/api-spec.md#apimcp-공통-노출-규칙), [ADR 0019](docs/wiki/02-architecture/adr/0019-mcp-tools-from-rest-api.md)).
5. **결정 기록**: 되돌리기 어려운 기술 결정은 ADR로 남깁니다.
6. **언어**: 문서·커밋 메시지·MR 설명은 한국어, 코드 식별자는 영어로 씁니다.
7. **ERD 변경 공유**: DB 스키마 원본은 [`common/db/schema.sql`](common/db/schema.sql) 하나이고, 앱은 DDL을 실행하지 않습니다([ADR 0026](docs/wiki/02-architecture/adr/0026-shared-db-schema-source-and-versioned-changes.md)). 스키마(테이블·컬럼·열거형·인덱스·제약·함수·트리거)를 바꾸면 같은 MR에서 원본을 고치고, [`db-changes/`](docs/wiki/02-architecture/db-changes/README.md)에 버전 문서(담당자, 무엇이 왜, up·down SQL, 운영 적용 상태)를 더하고, 표가 바뀌면 [`erd.md`](docs/wiki/02-architecture/erd.md)도 고칩니다. 테이블·컬럼·열거형·인덱스·제약이 바뀌면 MR 제목 앞에 `[ERD]`를 붙이고 본문 「ERD 변경」에 바뀐 내용과 버전 문서 링크를 적은 뒤 병합 전에 팀에 알립니다. 운영 RDS에는 사람이 승인을 받아 버전 문서의 up SQL을 수동으로 적용합니다. AI 에이전트는 스키마를 바꾸게 되면 작업을 마칠 때 사람에게 이 사실을 먼저 알립니다. 절차는 [코드 컨벤션](docs/wiki/03-conventions/code-convention.md#database-postgresql)에 있습니다.

## 보안 규칙 (반드시 지킴)

- 비밀값(AWS 키, DB 비밀번호, SSO 인증서, 토큰)을 커밋하지 않습니다. `.env.example`에는 키 이름만 적습니다.
- **GS칼텍스 제공 데이터는 저장소에 올리지 않습니다.** 개발용 데이터는 제공 후 폐기하는 조건입니다.
- 사내 시스템 주소, 계정, 내부 문서 원문을 코드·문서·AI 프롬프트에 그대로 넣지 않습니다.
- 개인정보(학번, 연락처 등)를 문서에 적지 않습니다.
- `kubectl`, `helm`, `terraform apply` 등 공유 인프라를 바꾸는 명령은 사람의 확인을 받은 뒤 실행합니다.
- `master` 브랜치에 직접 push하거나 force push하지 않습니다.

## Git 요약

- 브랜치: `master`(배포) ← `develop`(통합) ← `feat/S15P31A406-123-short-desc`
- 커밋: `type: 한국어 제목` (예: `feat: 배포 승인 API 추가`)
- Rebase와 `master` force push를 하지 않습니다.
- MR 대상은 `develop`이며, 리뷰어 1명 이상의 승인을 받습니다.

자세한 내용은 [`git-convention.md`](docs/wiki/03-conventions/git-convention.md)를 참고하세요.
