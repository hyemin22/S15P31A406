# GSCode 앱

GSCode 표준 템플릿(`frontend`)으로 만든 프론트엔드 전용 앱입니다.

| 경로 | 내용 |
| --- | --- |
| `gscode.yaml` | 앱 형태, 리소스 한도, 쓰는 데이터. 플랫폼이 읽습니다. |
| `PLAN.md` | 기획서. 기획 스킬(`gscode-plan`)이 만듭니다. |
| `frontend/` | 화면 (Vue 3 + TypeScript, shadcn-vue) |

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
```

## 바꾸지 않는 것

- `gscode.yaml`의 `type`과 `resources`
- 폴더 구조 (`frontend/`)
- 비밀번호와 API 키는 코드나 `VITE_` 환경 변수에 넣지 않습니다. 포털 「환경 변수·비밀정보」에 등록합니다.
