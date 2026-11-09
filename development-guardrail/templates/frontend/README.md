# GSCode 앱

GSCode 표준 템플릿 가운데 정적 앱(`type: frontend`)으로 만든 앱입니다. 화면은 Vue로 빌드한 정적 파일이며, 배포하면 S3에 올라가 GSCode 플랫폼이 제공합니다.

| 경로 | 내용 |
| --- | --- |
| `gscode.yaml` | 앱 형태와 쓰는 데이터. 플랫폼이 읽습니다. |
| `AGENTS.md`, `CLAUDE.md` | AI 코딩 도구(Codex, Claude Code)가 읽는 안내. 코드를 고치기 전에 회사 규칙을 GSCode MCP(`get_rules`)로 확인하게 합니다. |
| `frontend/` | 화면 (Vue 3 + TypeScript, x- 컴포넌트. 디자인 기준은 `frontend/src/components/x/DESIGN.md`) |

프로젝트를 만든 뒤 기획 스킬(`gscode-plan`)을 쓰면 기획서 `PLAN.md`가 저장소 루트에 생깁니다. 템플릿에는 들어 있지 않습니다.

## 로컬에서 실행

Node.js 24가 필요합니다.

```bash
cd frontend
npm ci
npm run dev   # http://localhost:5173
```

## 커밋 전에

```bash
cd frontend
npm run lint
npx vitest run
npm run build
npx playwright test   # E2E: 빌드한 화면을 PC의 Edge로 확인합니다
```

E2E 테스트는 `frontend/e2e/`에 있습니다. 백엔드 없이 빌드 결과(`dist`)를 띄워 확인하고, 화면이 부르는 API의 응답은 테스트에서 `page.route`로 정합니다. 배포 검사(CI)도 같은 테스트를 실행하므로 `@playwright/test` 버전은 바꾸지 않습니다.

## 바꾸지 않는 것

- `gscode.yaml`의 `type`
- 폴더 구조 (`frontend/`)
- 앱 안의 파일을 `fetch`로 읽으면 응답을 `frontend/src/lib/session.ts`의 `reloginOnUnauthorized`에 먼저 넘깁니다. 로그인이 끝나 401을 받으면 화면을 다시 열어 GSCode 로그인으로 보내고 같은 주소로 돌아옵니다.
- 비밀번호, API 키, 서버용 토큰은 코드나 `VITE_` 환경 변수에 넣지 않습니다. `VITE_` 값은 빌드할 때 화면 코드에 들어가 브라우저에서 누구나 볼 수 있습니다. 키가 필요한 API를 불러야 하면 백엔드가 있는 FE+BE+DB 앱(`fullstack`)으로 만듭니다.
