# GSCode 앱

GSCode 표준 템플릿 가운데 FE+BE+DB 앱(`type: fullstack`)으로 만든 앱입니다. 화면은 S3·CloudFront로, 백엔드는 컨테이너로 배포됩니다.

> 이 템플릿은 FE+BE+DB 템플릿의 1차 뼈대입니다. 아직 DB 연결이 없으며, DB 연결은 #36에서 추가합니다.

| 경로 | 내용 |
| --- | --- |
| `gscode.yaml` | 앱 형태, 백엔드 컨테이너의 CPU·메모리 한도, 쓰는 데이터. 플랫폼이 읽습니다. |
| `frontend/` | 화면 (Vue 3 + TypeScript, shadcn-vue). 백엔드 API를 상대 경로 `/api`로 부릅니다. |
| `backend/` | API 서버 (Spring Boot + Kotlin, 포트 8080) |

프로젝트를 만든 뒤 기획 스킬(`gscode-plan`)을 쓰면 기획서 `PLAN.md`가 저장소 루트에 생깁니다. 템플릿에는 들어 있지 않습니다.

## 로컬에서 실행

JDK 21과 Node.js 24가 필요합니다. 터미널 두 개에서 각각 실행합니다. 로컬에서는 Vite 개발 서버가 `/api` 요청을 백엔드(`http://localhost:8080`)로 넘깁니다.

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
- 폴더 구조 (`frontend/`, `backend/`)와 백엔드 포트 8080
- 헬스체크 주소 `/actuator/health`와 지표 주소 `/actuator/prometheus`. 운영 관리가 이 두 주소로 앱의 상태와 TPS·응답 시간·CPU·메모리를 확인합니다. 지표 이름을 바꾸거나 지표를 끄지 않습니다.
- 지표의 공통 태그(`management.metrics.tags`)는 pod 이름(`pod`) 하나만 둡니다. 지우거나 다른 공통 태그를 더하지 않습니다.
- 화면에서 백엔드를 부를 때는 상대 경로 `/api`만 씁니다. API 주소를 코드에 적지 않습니다.
- 비밀번호, API 키, 서버용 토큰은 화면 코드와 `VITE_` 환경 변수에 넣지 않습니다. 키가 필요한 외부 API는 백엔드가 환경 변수로 키를 받아 호출합니다. 값은 포털 「환경 변수·비밀정보」에 등록합니다.
