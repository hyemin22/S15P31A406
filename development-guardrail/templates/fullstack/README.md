# GSCode 앱

GSCode 표준 템플릿(`fullstack`)으로 만든 프론트엔드 + 백엔드 앱입니다.

| 경로 | 내용 |
| --- | --- |
| `gscode.yaml` | 앱 형태, 리소스 한도, 쓰는 데이터. 플랫폼이 읽습니다. |
| `PLAN.md` | 기획서. 기획 스킬(`gscode-plan`)이 만듭니다. |
| `frontend/` | 화면 (Vue 3 + TypeScript, shadcn-vue). `/api` 요청을 백엔드로 보냅니다. |
| `backend/` | API 서버 (Spring Boot + Kotlin, 포트 8080) |

## 로컬에서 실행

JDK 21과 Node.js 24가 필요합니다. 터미널 두 개에서 각각 실행합니다.

```bash
cd backend
./gradlew bootRun   # http://localhost:8080/actuator/health
```

```bash
cd frontend
npm ci
npm run dev         # http://localhost:5173
```

`sample` 패키지와 샘플 화면은 템플릿이 동작하는지 확인하는 예시입니다. 실제 기능을 만들면 지웁니다.

## 커밋 전에

```bash
cd frontend && npm run lint && npx vitest run && npm run build && cd ..
cd backend && ./gradlew build && cd ..
```

## 바꾸지 않는 것

- `gscode.yaml`의 `type`과 `resources`
- 폴더 구조 (`frontend/`, `backend/`)와 백엔드 포트 8080, 헬스체크 주소 `/actuator/health`
- 비밀번호와 API 키는 코드에 넣지 않고 환경 변수로 받습니다. 값은 포털 「환경 변수·비밀정보」에 등록합니다.
