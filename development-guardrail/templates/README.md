# templates

사용자가 프로젝트를 만들 때 Fork하는 템플릿 저장소의 원본입니다. 앱 형태마다 하나씩 둡니다.

```text
templates/
├── frontend/             # type: frontend, 프론트엔드 전용 앱
│   ├── gscode.yaml
│   └── frontend/         # Vue 3 + TypeScript, shadcn-vue
└── fullstack/            # type: fullstack, 프론트엔드 + 백엔드 앱
    ├── gscode.yaml
    ├── frontend/         # 위 frontend/ + 샘플 API를 부르는 화면
    └── backend/          # Spring Boot + Kotlin, kr.co.gscode.app, 포트 8080
```

상태: 첫 버전 (S15P31A406-34). 템플릿으로 만든 프로젝트 구조는 [사용자 프로젝트 구조](../../docs/wiki/02-architecture/guardrail-design.md#사용자-프로젝트-구조)에 있습니다.

## 첫 버전에 넣은 것과 넣지 않은 것

| 넣은 것 | 넣지 않은 것 (담당 작업) |
| --- | --- |
| 화면 뼈대, 샘플 화면, 단위 테스트 | `AGENTS.md`, `CLAUDE.md` (#33) |
| 백엔드 뼈대, 샘플 API(`GET /api/v1/samples`), 헬스체크(`/actuator/health`) | Dockerfile, Nginx 설정, Helm values, Jenkinsfile (#35) |
| `gscode.yaml` (`type`, `resources`, `data`) | SSO, 공통 UI, PostgreSQL·Athena 연계 샘플 (#36) |
| `.gitignore`, `.gitattributes`, `.editorconfig` | 통합·E2E 테스트, `npm run gscode:check`, commit 전 Hook (#37) |

- 백엔드에는 DB 의존성을 넣지 않았습니다. 앱마다 DB를 발급하는 방식이 정해지면 #36에서 PostgreSQL을 추가합니다. 지금은 DB와 Docker 없이 실행하고 테스트할 수 있습니다.
- 버전과 설정은 `deployment/` 모듈과 같습니다. 패키지와 이름은 Fork한 뒤 바꾸지 않도록 고정했습니다(프론트엔드 `gscode-app`, 백엔드 `app`, `kr.co.gscode.app`).

## 고칠 때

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
