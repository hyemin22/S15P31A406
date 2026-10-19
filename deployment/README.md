# 배포 플랫폼 (deployment)

AI 코딩 결과물을 검증·승인·배포·운영하는 배포 플랫폼입니다.
버전과 사양은 [기술 스택 — 개발 표준 사양](../docs/wiki/02-architecture/tech-stack.md#개발-표준-사양-배포-플랫폼)을 따릅니다.

| 모듈 | 기술 | 포트 |
| --- | --- | --- |
| [`backend/`](backend/) | Spring Boot 4.1 + Kotlin 2.3, Gradle 9.8 | 8080 |
| [`frontend/`](frontend/) | Vue 3.5 + TypeScript 6, Vite 8, shadcn-vue + Tailwind CSS 4 | 5173 |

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

UI 컴포넌트는 [shadcn-vue](https://www.shadcn-vue.com/)로 추가합니다. 소스가 `src/components/ui/`에 생깁니다.
규칙은 [ADR 0004](../docs/wiki/02-architecture/adr/0004-shadcn-vue-ui.md)와 [개발 환경](../docs/wiki/03-conventions/dev-environment.md)을 따릅니다(폰트는 Pretendard만, `components.json`에 `font`를 두지 않음).
컴포넌트를 추가한 뒤 `src/assets/main.css`에 외부 URL(Google Fonts 등)이 생기지 않았는지 확인합니다.

```bash
npx shadcn-vue@2.8.2 add dialog
```

```vue
<script setup lang="ts">
import { Button } from '@/components/ui/button'
</script>
```
