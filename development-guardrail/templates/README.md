# templates

사용자가 프로젝트를 만들 때 Fork하는 템플릿 저장소의 원본입니다. 앱 형태마다 하나씩 둡니다.

| 앱 형태 | 폴더 | `gscode.yaml`의 `type` | 구성 | 배포 방식 |
| --- | --- | --- | --- | --- |
| 정적 앱 | `frontend/` | `frontend` | Vue 빌드 결과물 | S3·CloudFront |
| FE+BE+DB | `fullstack/` | `fullstack` | 위 프론트엔드 + Spring Boot + DB | 프론트엔드는 S3·CloudFront, 백엔드는 EKS 컨테이너 |

`type` 값은 지금 플랫폼에 정해진 enum이 없어서 폴더 이름과 같게 두었습니다. 플랫폼이 `gscode.yaml`을 읽는 기능을 만들 때 이 문자열과 맞춥니다.

```text
templates/
├── sync-template.sh      # 템플릿 폴더를 템플릿 저장소에 올리는 스크립트 (CI sync-templates job이 실행)
├── frontend/             # 정적 앱 (type: frontend)
│   ├── gscode.yaml
│   ├── AGENTS.md         # AI 안내 (코드를 고치기 전에 get_rules를 부르라는 안내)
│   ├── CLAUDE.md         # Claude Code 안내 (@AGENTS.md를 불러옴)
│   └── frontend/         # Vue 3 + TypeScript, x- 컴포넌트(GSC X 디자인 기준)
└── fullstack/            # FE+BE+DB (type: fullstack), 1차 뼈대. DB 연결은 #36에서 추가
    ├── gscode.yaml
    ├── AGENTS.md
    ├── CLAUDE.md
    ├── frontend/         # 위 frontend/ + 샘플 API를 부르는 화면
    └── backend/          # Spring Boot + Kotlin, 기본 패키지 kr.co.gscode.app, 포트 8080
```

상태: 첫 버전 (S15P31A406-34). `fullstack`은 아직 DB가 없는 1차 뼈대이므로, 완성된 FE+BE+DB 템플릿으로 안내하지 않습니다. 템플릿으로 만든 프로젝트 구조는 [사용자 프로젝트 구조](../../docs/wiki/02-architecture/guardrail-design.md#사용자-프로젝트-구조)에, 배포 방식의 결정은 [ADR-0005](../../docs/wiki/02-architecture/adr/0005-static-frontend-s3-cloudfront.md)에 있습니다.

## 첫 버전에 넣은 것과 넣지 않은 것

| 넣은 것 | 넣지 않은 것 (담당 작업) |
| --- | --- |
| 화면 뼈대, 샘플 화면, 단위 테스트 | |
| `AGENTS.md`, `CLAUDE.md`: 규칙 문장 없이 `get_rules` 호출 안내만 둡니다(S15P31A406-369) | |
| 백엔드 뼈대, 샘플 API(`GET /api/v1/samples`), 헬스체크(`/actuator/health`), 지표(`/actuator/prometheus`) | Helm values (#35). 빌드·테스트 명령, 프론트엔드 OCI 패키징·S3 업로드, 백엔드 Dockerfile은 템플릿에 두지 않고 표준 파이프라인([`infra/jenkins`](../../infra/jenkins/README.md#표준-파이프라인))이 정합니다 |
| `gscode.yaml` (`type`, `data`, `fullstack`만 `resources`) | DB 연결, SSO, 공통 UI, PostgreSQL·Athena 연계 샘플 (#36) |
| `.gitignore`, `.gitattributes`, `.editorconfig` | 통합·E2E 테스트, `npm run gscode:check`, commit 전 Hook (#37) |

- `AGENTS.md`는 Codex가, `CLAUDE.md`는 Claude Code가 읽습니다. `CLAUDE.md`는 `@AGENTS.md`로 같은 안내를 불러오고 Claude Code에만 필요한 내용만 더합니다. 회사 규칙의 문장은 두 파일에 옮기지 않습니다. 규칙의 원본은 플랫폼 Git의 `policies/`이고, AI는 `get_rules`로 받습니다. 두 템플릿의 안내는 `projectType`과 폴더 설명만 다르므로, 고칠 때 두 곳을 함께 고칩니다.
- 템플릿에는 `PLAN.md`를 넣지 않습니다. `PLAN.md`는 프로젝트를 만든 뒤 기획 스킬(`gscode-plan`)이 만들어 저장하는 파일입니다.
- 프론트엔드에는 Nginx 설정과 Dockerfile을 두지 않습니다. 프론트엔드는 빌드 결과물(`dist`)을 OCI 아티팩트로 ECR에 보관하고, 승인된 digest의 아티팩트를 S3에 올려 CloudFront로 제공합니다. 패키징과 업로드는 표준 파이프라인이 합니다.
- 백엔드에는 아직 DB 의존성이 없습니다. 지금은 DB와 Docker 없이 실행하고 테스트할 수 있습니다. DB를 붙이는 방식은 #36에서 정합니다.
- 버전과 설정은 `deployment/` 모듈과 같습니다. 이름과 패키지의 기본값은 프론트엔드 `gscode-app`, 백엔드 `app`, `kr.co.gscode.app`입니다. 이 값을 프로젝트마다 고정할지는 플랫폼·CI 담당과 함께 정합니다.

## 템플릿 저장소

플랫폼은 이 폴더가 아니라 템플릿마다 따로 둔 GitLab 저장소를 Fork합니다(`template.repo_url`, [ADR 0018](../../docs/wiki/02-architecture/adr/0018-platform-owned-gitlab-repository.md)). 그 저장소의 루트는 아래 폴더의 내용과 같습니다.

| 템플릿 | 원본 폴더 | 템플릿 저장소 |
| --- | --- | --- |
| `frontend` | `frontend/` | `gscode/template-dashboard` |
| `fullstack` | `fullstack/` | `gscode/template-fullstack` |

- `master`에 병합할 때 템플릿 폴더나 `sync-template.sh`가 바뀌었으면 플랫폼 CI의 `sync-templates` job([`.gitlab-ci.yml`](../../.gitlab-ci.yml))이 그때 `master`의 끝 커밋 내용을 템플릿 저장소의 기본 브랜치에 스냅샷 커밋(`chore: 표준 템플릿 동기화 (S15P31A406@<커밋>)`)으로 올립니다. 바뀐 내용이 없으면 커밋하지 않습니다.
- 템플릿 저장소에는 직접 커밋하지 않습니다. 직접 고친 내용은 다음 동기화 때 덮어씁니다. 고칠 것은 이 폴더에서 고쳐 `develop` → `master`로 병합합니다.
- `develop`에만 병합된 변경은 템플릿 저장소에 반영되지 않습니다. 이미 만든 사용자 프로젝트는 Fork한 시점의 사본이라 동기화해도 바뀌지 않습니다.
- job이 쓰는 CI/CD 변수 `TEMPLATE_SYNC_TOKEN`(보호·마스킹)은 사람이 넣습니다. `gscode` 그룹 Access Token이며, 템플릿 저장소의 보호 브랜치에 push할 수 있어야 합니다(Maintainer, `write_repository`).
- 스크립트 테스트: `python -m unittest discover -s development-guardrail/tests/templates`

## 고칠 때

- 파비콘(`public/favicon.*`, `apple-touch-icon.png`)은 플랫폼과 같은 GS 심벌 공통 아이콘입니다. 직접 고치지 않고 [`docs/assets/brand`](../../docs/assets/brand/README.md)의 원본으로 다시 만듭니다. 배포한 앱 주소의 이 세 경로는 앱 파일 대신 플랫폼이 응답합니다.
- `fullstack/frontend/`는 `frontend/frontend/`에 샘플 API 호출(`src/lib/api.ts`, `src/api/`, `HomeView.vue`, 표 컴포넌트, Vite `/api` 프록시)만 더한 것입니다. 공통 부분을 고치면 두 곳을 함께 고칩니다.
- 각 템플릿은 Fork되면 독립된 저장소가 되므로, 플랫폼 저장소 루트의 설정에 기대지 않습니다.
- 고친 뒤에는 `templates/`에서 각 템플릿을 확인합니다.

```bash
cd frontend/frontend   # 또는 fullstack/frontend
npm ci && npm run lint && npx vitest run && npm run build
```

```bash
cd fullstack/backend
./gradlew build
```
