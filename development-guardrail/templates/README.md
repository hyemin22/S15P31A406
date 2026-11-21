# templates

사용자가 프로젝트를 만들 때 Fork하는 템플릿 저장소의 원본입니다. 앱 형태마다 하나씩 둡니다.

| 앱 형태 | 폴더 | `gscode.yaml`의 `type` | 구성 | 배포 방식 |
| --- | --- | --- | --- | --- |
| 정적 앱 | `frontend/` | `frontend` | Vue 빌드 결과물 | S3에 올리고 플랫폼의 Nginx 정적 게이트웨이가 제공 |
| FE+BE+DB | `fullstack/` | `fullstack` | 위 프론트엔드 + Spring Boot + DB | Spring Boot가 화면까지 담은 컨테이너 이미지 하나 (EKS) |

`type` 값은 지금 플랫폼에 정해진 enum이 없어서 폴더 이름과 같게 두었습니다. 플랫폼이 `gscode.yaml`을 읽는 기능을 만들 때 이 문자열과 맞춥니다.

```text
templates/
├── sync-template.sh      # 템플릿 폴더를 템플릿 저장소에 올리는 스크립트 (CI sync-templates job이 실행)
├── frontend/             # 정적 앱 (type: frontend)
│   ├── gscode.yaml
│   ├── AGENTS.md         # AI 안내 (코드를 고치기 전에 get_rules를 부르라는 안내)
│   ├── CLAUDE.md         # Claude Code 안내 (@AGENTS.md를 불러옴)
│   └── frontend/         # Vue 3 + TypeScript, x- 컴포넌트(GSC X 디자인 기준)
└── fullstack/            # FE+BE+DB (type: fullstack)
    ├── gscode.yaml
    ├── AGENTS.md
    ├── CLAUDE.md
    ├── frontend/         # 위 frontend/ + 샘플 API를 부르는 화면, 프론트엔드 오류 수집
    └── backend/          # Spring Boot + Kotlin, 기본 패키지 kr.co.gscode.app, 포트 8080, 앱 전용 DB·공용 데이터 DB·Athena·S3 연결
```

상태: 두 템플릿 모두 사용자 프로젝트에 씁니다. 템플릿으로 만든 프로젝트 구조는 [사용자 프로젝트 구조](../../docs/wiki/02-architecture/guardrail-design.md#사용자-프로젝트-구조)에, 배포 방식의 결정은 [ADR-0015](../../docs/wiki/02-architecture/adr/0015-envoy-gateway-nginx-static-gateway.md)(정적 앱의 S3 제공, FE+BE 앱의 이미지 하나)에 있습니다.

## 들어 있는 것과 아직 없는 것

| 들어 있는 것 | 아직 없는 것 (담당 작업) |
| --- | --- |
| 화면 뼈대, 샘플 화면, 단위 테스트(vitest), E2E 테스트(Playwright, `frontend/e2e/`), 로그인 만료 때 다시 로그인(`src/lib/session.ts`) | |
| `AGENTS.md`, `CLAUDE.md`: 규칙 문장 없이 `get_rules` 호출 안내만 둡니다(S15P31A406-369) | |
| 백엔드 뼈대, 샘플 API(`GET /api/v1/samples`), 헬스체크(`/actuator/health`), 지표(`/actuator/prometheus`) | Helm values (#35). 빌드·테스트 명령, 프론트엔드 OCI 패키징·S3 업로드, 백엔드 Dockerfile은 템플릿에 두지 않고 표준 파이프라인([`infra/jenkins`](../../infra/jenkins/README.md#표준-파이프라인))이 정합니다 |
| `fullstack` 백엔드의 앱 전용 DB(Flyway 마이그레이션 전용 모드, [ADR 0035](../../docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md)), 공용 데이터 DB 읽기, Athena 조회·오브젝트 스토리지([ADR 0043](../../docs/wiki/02-architecture/adr/0043-athena-s3-pod-identity-session-policy.md)) | |
| `fullstack`의 프론트엔드 오류 수집(`/api/client-errors`, 규칙 G-12) | |
| `gscode.yaml` (`type`, `data`, `fullstack`만 `resources`·`capabilities`) | |
| `.gitignore`, `.gitattributes`, `.editorconfig` | `npm run gscode:check`, commit 전 Hook (#37). 통합 테스트용 DB 환경은 넣지 않습니다([ADR 0052](../../docs/wiki/02-architecture/adr/0052-template-e2e-playwright.md)) |

- `AGENTS.md`는 Codex가, `CLAUDE.md`는 Claude Code가 읽습니다. `CLAUDE.md`는 `@AGENTS.md`로 같은 안내를 불러오고 Claude Code에만 필요한 내용만 더합니다. 회사 규칙의 문장은 두 파일에 옮기지 않습니다. 규칙의 원본은 플랫폼 Git의 `policies/`이고, AI는 `get_rules`로 받습니다. 두 템플릿의 안내는 `projectType`과 폴더 설명만 다르므로, 고칠 때 두 곳을 함께 고칩니다.
- 템플릿에는 `PLAN.md`를 넣지 않습니다. `PLAN.md`는 프로젝트를 만든 뒤 기획 스킬(`gscode-plan`)이 만들어 저장하는 파일입니다.
- 템플릿에는 Nginx 설정과 Dockerfile을 두지 않습니다. 정적 앱은 빌드 결과물(`dist`)을 OCI 아티팩트로 ECR에 보관하고 같은 파일을 S3에 올리며, 모든 정적 앱이 함께 쓰는 Nginx 정적 게이트웨이가 S3에서 제공합니다. FE+BE+DB 앱은 표준 파이프라인이 화면 빌드 결과물을 백엔드 `src/main/resources/static/`에 넣고 표준 Dockerfile로 이미지 하나를 만듭니다.
- 사용자 앱의 로컬 개발·시연은 Docker Desktop의 WSL2 Linux 엔진을 사용합니다. 앱별 개발 실행 구성을 준비해 가상 샘플데이터로 주요 기능을 직접 확인하고, 앱 전용 저장은 PostgreSQL 16 영속 볼륨으로 검증합니다. 템플릿에는 공통 Compose가 아직 포함되지 않았으므로 해당 앱에 실제 준비한 명령을 README에 기록합니다. `fullstack`은 DB 접속 정보가 없으면 DB 자동 구성을 끄는 기존 동작을 유지하지만 이를 저장 검증 완료로 보지 않습니다. 플랫폼 CI는 사용자 코드에 Docker를 주지 않으므로 Testcontainers의 CI 제약은 유지합니다. Playwright 모의 API E2E·로컬 실제 저장·플랫폼 연동 결과를 구분합니다([ADR 0052](../../docs/wiki/02-architecture/adr/0052-template-e2e-playwright.md)).
- E2E 테스트는 Playwright로 `frontend/e2e/`에 둡니다. 빌드 결과(`dist`)를 `vite preview`로 띄워 PC에서는 설치된 Edge로, 표준 파이프라인의 Test 단계에서는 Playwright 이미지의 Chromium으로 실행합니다. 백엔드·DB는 띄우지 않고 API 응답은 테스트에서 `page.route`로 정합니다. `@playwright/test` 버전은 파이프라인의 브라우저 이미지(`infra/jenkins/ci/lib.sh`의 `PLAYWRIGHT_VERSION`)와 같아야 하므로 함께 올립니다.
- 주요 버전(Node.js, JDK, Kotlin, Spring Boot, Vue, TypeScript, Vite)은 [기술 스택](../../docs/wiki/02-architecture/tech-stack.md#버전-확정-시-기입)과 표준 파이프라인의 빌드 이미지(Node.js 24, JDK 21, ktlint 1.5.0)에 맞춥니다. 라이브러리의 패치 버전은 `deployment/` 모듈과 다를 수 있습니다. 버전은 보안 수정처럼 이유가 있을 때만 올리고, 나온 지 얼마 안 된 버전은 쓰지 않습니다.
- 이름과 패키지의 기본값은 프론트엔드 `gscode-app`, 백엔드 `app`, `kr.co.gscode.app`입니다. 이 값을 프로젝트마다 고정할지는 플랫폼·CI 담당과 함께 정합니다.

## 템플릿 저장소

플랫폼은 이 폴더가 아니라 템플릿마다 따로 둔 GitLab 저장소를 Fork합니다(`template.repo_url`, [ADR 0018](../../docs/wiki/02-architecture/adr/0018-platform-owned-gitlab-repository.md)). 그 저장소의 루트는 아래 폴더의 내용과 같습니다.

| 템플릿 | 원본 폴더 | 템플릿 저장소 |
| --- | --- | --- |
| `frontend` | `frontend/` | `gscode/template-dashboard` |
| `fullstack` | `fullstack/` | `gscode/template-fullstack` |

- `master`에 병합할 때 템플릿 폴더나 `sync-template.sh`가 바뀌었으면 플랫폼 CI의 `sync-templates` job이 그때 `master`의 끝 커밋 내용을 템플릿 저장소의 기본 브랜치에 스냅샷 커밋(`chore: 표준 템플릿 동기화 (S15P31A406@<커밋>)`)으로 올렸습니다. **2026-11-22 프로젝트 마무리로 CI를 껐으므로(S15P31A406-618) 지금은 자동으로 올라가지 않습니다.** 필요하면 `sh development-guardrail/templates/sync-template.sh <frontend|fullstack> <템플릿 저장소 URL>`을 직접 실행합니다. 바뀐 내용이 없으면 커밋하지 않습니다.
- 템플릿 저장소에는 직접 커밋하지 않습니다. 직접 고친 내용은 다음 동기화 때 덮어씁니다. 고칠 것은 이 폴더에서 고쳐 `develop` → `master`로 병합합니다.
- `develop`에만 병합된 변경은 템플릿 저장소에 반영되지 않습니다. 이미 만든 사용자 프로젝트는 Fork한 시점의 사본이라 동기화해도 바뀌지 않습니다.
- **이미 만든 앱에 템플릿 갱신을 반영하려면** 그 앱 저장소에서 바뀐 파일을 템플릿 저장소의 같은 경로 파일로 바꾸고, `./gradlew build`(또는 화면이면 `npm` 검사)와 확인용 배포를 거쳐 공개 요청을 다시 냅니다. 앱이 그 파일을 고쳤다면 덮어쓰지 말고 차이를 합칩니다. 예: Athena 동시 조회 묶기·캐시 상한(S15P31A406-601)은 `backend/src/main/kotlin/kr/co/gscode/app/global/aws/DataLake.kt`와 `backend/src/test/kotlin/kr/co/gscode/app/global/aws/DataLakeTest.kt` 두 파일입니다(기본 패키지를 바꾼 앱은 경로·`package`를 맞춤).
- job이 쓰는 CI/CD 변수 `TEMPLATE_SYNC_TOKEN`(보호·마스킹)은 사람이 넣습니다. `gscode` 그룹 Access Token이며, 템플릿 저장소의 보호 브랜치에 push할 수 있어야 합니다(Maintainer, `write_repository`).
- 스크립트 테스트: `python -m unittest discover -s development-guardrail/tests/templates`

## 고칠 때

- 파비콘(`public/favicon.*`, `apple-touch-icon.png`)은 플랫폼과 같은 GS 심벌 공통 아이콘입니다. 직접 고치지 않고 [`docs/assets/brand`](../../docs/assets/brand/README.md)의 원본으로 다시 만듭니다. 배포한 앱 주소의 이 세 경로는 앱 파일 대신 플랫폼이 응답합니다.
- `fullstack/frontend/`는 `frontend/frontend/`에 샘플 API 호출(`src/lib/api.ts`, `src/api/`, `HomeView.vue`, 표 컴포넌트, Vite `/api` 프록시)과 프론트엔드 오류 수집(`src/lib/clientErrors.ts`, `src/main.ts`의 `installClientErrorReporting`)만 더한 것입니다. 공통 부분을 고치면 두 곳을 함께 고칩니다.
- 각 템플릿은 Fork되면 독립된 저장소가 되므로, 플랫폼 저장소 루트의 설정에 기대지 않습니다.
- 고친 뒤에는 `templates/`에서 각 템플릿을 확인합니다.

```bash
cd frontend/frontend   # 또는 fullstack/frontend
npm ci && npm run lint && npx vitest run && npm run build && npx playwright test
```

```bash
cd fullstack/backend
./gradlew build
```
