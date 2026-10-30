# 배포 플랫폼 (deployment)

AI 코딩 결과물을 검증·승인·배포·운영하는 배포 플랫폼입니다.
버전과 사양은 [기술 스택 — 개발 표준 사양](../docs/wiki/02-architecture/tech-stack.md#개발-표준-사양-배포-플랫폼)을 따릅니다.

| 모듈 | 기술 | 포트 |
| --- | --- | --- |
| [`backend/`](backend/) | Spring Boot 4.1 + Kotlin 2.3, Gradle 9.8 | 8080 |
| [`frontend/`](frontend/) | Vue 3.5 + TypeScript 6, Vite 8, x- 컴포넌트(GSC X 디자인 기준, ADR 0038) | 5173 |

## 준비물

- JDK 21 (없으면 Gradle이 자동 설치)
- Node.js 24 (`frontend/.nvmrc`), npm 11.x
- Docker Desktop (로컬 PostgreSQL 16과 통합 테스트에 필요)

## Backend

백엔드는 저장소 루트의 Gradle 멀티 프로젝트입니다. 저장소 루트에서 실행합니다.

```bash
./gradlew :deployment:bootRun     # compose.yaml의 PostgreSQL(localhost:5432)을 자동으로 띄웁니다
./gradlew :deployment:build       # ktlint 검사 + 테스트(Testcontainers) + 빌드
./gradlew :deployment:ktlintFormat
```

- Swagger UI: http://localhost:8080/swagger-ui.html
- Health: http://localhost:8080/actuator/health
- Prometheus: http://localhost:8080/actuator/prometheus
- 운영 환경에서는 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`를 주입합니다([`.env.example`](backend/.env.example)).
- 마이그레이션 도구(Flyway)는 쓰지 않습니다. 테이블 관리 방식은 결정 예정입니다.

## Frontend

```bash
cd deployment/frontend
npm ci                # npm install 대신 lock 파일 기준으로 설치
npm run dev           # http://localhost:5173, /api 요청은 localhost:8080으로 프록시
npm run lint          # Oxlint + ESLint
npm run format        # Prettier
npm run test:unit     # Vitest
npm run build         # 타입 체크(vue-tsc) + 빌드
```

UI는 사내 디자인 기준 GSC X의 `x-` 컴포넌트로 만듭니다([ADR 0038](../docs/wiki/02-architecture/adr/0038-gsc-x-design-system.md)).
원본은 이 모듈의 `frontend/src/components/x/`이고, 기준 문서는 같은 폴더의 `DESIGN.md`·`ICONS.md`입니다.
`main.ts`에서 전역 등록하므로 화면에서는 import 없이 태그로 씁니다.

```vue
<x-button shape="solid" color="primary" text="저장" icon="save-01" @click="save" />
```

원본을 고치면 운영 관리와 두 표준 템플릿의 복사본도 맞춥니다.

```bash
npm run sync:x    # 복사
npm run check:x   # 복사본이 원본과 같은지 확인
```
