# 코드 컨벤션

> 모듈을 만들면서 구체화합니다. 도구로 강제할 수 있는 규칙은 도구 설정을 기준으로 삼습니다.

## 공통

- 들여쓰기, 줄 끝, 인코딩은 [`.editorconfig`](../../../.editorconfig)를 따릅니다.
- 식별자는 영어, 주석과 문서는 한국어로 씁니다.
- 비밀값은 코드에 넣지 않고 환경 변수 또는 Kubernetes Secret으로 주입합니다.
- 죽은 코드와 주석 처리한 코드는 커밋하지 않습니다.

## Backend (Kotlin / Spring Boot)

- 포맷·Lint: **ktlint**
- 패키지는 도메인 단위로 나눕니다: `com.gscode.<domain>.{controller,service,repository,domain,dto}`
- 엔티티를 API 응답으로 바로 내보내지 않고 DTO로 변환합니다.
- `!!` 사용을 피하고 null 가능성은 타입으로 표현합니다.
- 테스트: JUnit 5 + (Kotest 또는 MockK). 통합 테스트는 Testcontainers(PostgreSQL)를 사용합니다.

## Frontend (Vue 3 / TypeScript)

- 포맷·Lint: **ESLint + Prettier**
- `<script setup lang="ts">`와 Composition API를 사용합니다.
- 컴포넌트 파일 이름은 `PascalCase.vue`, composable 이름은 `useXxx.ts`입니다.
- `any` 사용을 피하고, API 응답 타입을 정의합니다.
- 테스트: Vitest(단위), Playwright(E2E)

## REST API

> 전체 규칙과 API 목록은 [API 명세](../02-architecture/api-spec.md)를 따릅니다.

- 리소스는 복수형 명사, `kebab-case`를 씁니다: `GET /api/v1/projects/{projectId}/deployments`
- 버전은 경로에 둡니다(`/api/v1`).
- 인증은 `Authorization: Bearer` 헤더(플랫폼 토큰 또는 개인 액세스 토큰)로 전달합니다.
- 성공 응답은 `data`로 감쌉니다. 페이징 목록은 `page`(1부터 시작), `size` 쿼리를 받고 `{ "data": [...], "page": 1, "totalCount": 1 }`로 응답합니다.
- 응답 JSON 필드는 `camelCase`로 씁니다. ID는 숫자형 `{자원}Id`, 일시는 ISO 8601 + `+09:00`, 열거형 값은 대문자 스네이크(`PENDING_APPROVAL`)로 쓰고, 값이 없는 필드는 `null`로 반환합니다.
- 오류 응답은 `error` 객체 하나로 응답합니다. 오류 코드는 `ERR-{분류}-{번호}` 형식입니다.

```json
{ "error": { "code": "ERR-DEP-01", "message": "요청한 배포 요청을 찾을 수 없습니다.", "traceId": "9f1c2a7e4b" } }
```

- 요청 값 검증에 실패하면 `error.fields`에 `field`와 `reason`을 담습니다.
- API 문서는 Swagger(springdoc)로 자동 생성합니다.

## Database (PostgreSQL)

- 테이블과 컬럼 이름은 `snake_case`, 테이블은 단수형으로 씁니다(예: `deployment_request`).
- 모든 테이블에 `id`, `created_at`, `updated_at`을 둡니다.
- 마이그레이션 도구(Flyway)는 쓰지 않습니다(팀 합의, 2026-10-16). 운영 관리 백엔드의 스키마 관리 방식은 [ops ADR-0001](../../../ops/backend/docs/adr/0001-schema-sql-instead-of-flyway.md)을 따릅니다.
- 테이블 설계 초안은 [ERD](../02-architecture/erd.md)에 있습니다.
