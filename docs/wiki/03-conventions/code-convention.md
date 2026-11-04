# 코드 컨벤션

> 모듈을 만들면서 구체화합니다. 도구로 강제할 수 있는 규칙은 도구 설정을 기준으로 삼습니다.

## 공통

- 들여쓰기, 줄 끝, 인코딩은 [`.editorconfig`](../../../.editorconfig)를 따릅니다.
- 식별자는 영어, 주석과 문서는 한국어로 씁니다.
- Windows PowerShell 5.1용 시작 도우미(`tools/start-launcher`)의 PS1·PSM1과 기획 미리보기 생성기(`development-guardrail/plugins/gscode/skills/gscode-plan/scripts/dynamic-preview.ps1`)는 UTF-8 BOM을 씁니다. 한국어 인코딩 호환을 위한 예외이며 `.editorconfig`에 해당 경로로 한정합니다.
- 비밀값은 코드에 넣지 않고 환경 변수 또는 Kubernetes Secret으로 주입합니다.
- 죽은 코드와 주석 처리한 코드는 커밋하지 않습니다.

## Windows Tray (C# / .NET)

- 적용 경로는 `tools/tray-host/`이며 ADR 0045의 사용자 요청 구현 범위입니다. 웹·플랫폼 백엔드 스택 변경을 뜻하지 않습니다.
- .NET 10, nullable·암시적 using을 켜고 경고를 빌드 오류로 처리합니다. 들여쓰기는 4칸이며 `dotnet format whitespace`로 확인합니다.
- Mutex 소유권은 같은 스레드에서 해제하고, 자식은 생성 시점부터 Job Object로 소유합니다. PID·프로세스 이름만으로 외부 프로세스를 종료하지 않습니다.
- 외부 요청은 프로젝트·프로파일 식별자만 받고 명령은 사용자 전용 로컬 설정에서 찾습니다. 기록·로그에 비밀 환경 값과 원문 명령을 넣지 않습니다.
- Windows 실행 검증은 `tools/tray-host/README.md`를 따릅니다. 테스트는 격리 scope·상태 경로를 사용하고 실패 시 비정상 종료 코드와 결과 파일을 남깁니다.

## Backend (Kotlin / Spring Boot)

- 포맷·Lint: **ktlint**
- 패키지는 도메인 단위로 나눕니다: `kr.co.gscode.<모듈>.<domain>.{controller,service,repository,domain,dto}` (예: 배포 플랫폼 `kr.co.gscode.deployment`, 운영 관리 `kr.co.gscode.management`)
- 엔티티를 API 응답으로 바로 내보내지 않고 DTO로 변환합니다.
- `!!` 사용을 피하고 null 가능성은 타입으로 표현합니다.
- 테스트: JUnit 5 + (Kotest 또는 MockK). 통합 테스트는 Testcontainers(PostgreSQL)를 사용합니다.

## Frontend (Vue 3 / TypeScript)

- 포맷·Lint: **ESLint + Prettier**
- `<script setup lang="ts">`와 Composition API를 사용합니다.
- 컴포넌트 파일 이름은 `PascalCase.vue`, composable 이름은 `useXxx.ts`입니다.
- `any` 사용을 피하고, API 응답 타입을 정의합니다.
- UI는 사내 디자인 기준 **GSC X**의 `x-` 컴포넌트로만 만듭니다 ([ADR 0038](../02-architecture/adr/0038-gsc-x-design-system.md)). 기준 문서는 `src/components/x/DESIGN.md`와 `ICONS.md`입니다.
  - `main.ts`에서 `app.use(XComponents)`로 전역 등록하고, 화면에서는 `<x-button shape="solid" color="primary">`처럼 kebab-case 태그와 enum prop을 씁니다.
  - 화면 구성은 `x-header` → `x-filter-box`(조회 조건) → `x-page-contents` 안의 `x-action-bar` + `x-table` + `x-pagination` → `x-form`(상세 입력) → `x-footer` 순서를 따릅니다. 한 영역에 solid primary 버튼은 하나만 둡니다.
  - shadcn-vue, Tailwind CSS, Vuetify, Element Plus, PrimeVue, Naive UI, Quasar, Ant Design Vue, Bootstrap 등 다른 UI 라이브러리와 CSS 프레임워크를 추가하지 않습니다.
  - 배치는 `x-box`(`auto-layout`, `contents-gap`)로 하고, 모자라면 화면 파일의 `<style scoped>`에 씁니다. 색·간격·radius는 `var(--x-color-*)`, `var(--x-spacing-*)`, `var(--x-radius-*)` 시맨틱 변수만 쓰고 hex·px 색을 직접 쓰지 않습니다.
  - 아이콘은 `ICONS.md`에 있는 이름을 `icon` prop이나 `<x-icon icon="search-md" />`로 씁니다. `@lucide/vue`를 화면에서 직접 import하지 않습니다(`x-icon`만 Lucide로 그립니다).
  - 필요한 컴포넌트가 없으면 원본 `deployment/frontend/src/components/x/`에 `DESIGN.md`의 이름·props대로 구현하고 `npm run sync:x`로 운영 관리·템플릿에 복사합니다. 복사본을 직접 고치지 않습니다.
  - 알림·확인은 `useGlobal()`의 `alert`·`confirm`·`notify`, 입력 창은 `<x-modal v-model:open>` 또는 `modal(Component, { props })`를 씁니다.
- 폰트는 **Pretendard**만 씁니다. npm 패키지 `pretendard`의 CSS를 import하고, Google Fonts 등 외부 웹 폰트 URL을 쓰지 않습니다.
- 사용자 앱은 [화면 기획의 디자인 적용 범위](../01-project/screens.md#사용자-앱의-디자인-적용-범위)를 따릅니다. 시안·개발·확인용·운영 화면은 포털과 같은 디자인 토큰을 적용하며 앱 본문만 표시합니다. 상단 내비게이션 바·사이드 메뉴바·플랫폼 헤더·로고·계정 메뉴·GS 그라디언트 띠는 앱에 추가하지 않습니다.
- 파비콘은 플랫폼·템플릿·앱 모두 GS 심벌 공통 아이콘(`public/`의 `favicon.svg`, `favicon.ico`, `apple-touch-icon.png`)을 씁니다. 사용자 앱 주소의 이 세 경로는 앱 대신 플랫폼이 응답합니다(S15P31A406-378). 원본과 다시 만드는 법은 [`docs/assets/brand`](../../assets/brand/README.md)에 있습니다.
- 페이지 제목(`<title>`)은 `<화면 이름> | <서비스 이름>`입니다. 배포 포털은 `GSCode 배포 포털`, 운영 관리는 `GSCode 운영 관리`를 서비스 이름으로 쓰고, 화면 이름은 라우트 `meta.title`에 둡니다(없으면 서비스 이름만). 오류 화면은 `<상태 코드> · <오류 제목> | GSCode`입니다.
- 테스트: Vitest(단위), Playwright(E2E)

## REST API

> 전체 규칙과 API 목록은 [API 명세](../02-architecture/api-spec.md)를 따릅니다.

- 리소스는 복수형 명사, `kebab-case`를 씁니다: `GET /api/v1/projects/{projectId}/deployments`
- 버전은 경로에 둡니다(`/api/v1`).
- 인증은 `Authorization: Bearer` 헤더(플랫폼 토큰)로 전달합니다. MCP 도구의 토큰은 브라우저 동의(OAuth 2.1)로 받습니다([API 명세](../02-architecture/api-spec.md#mcp-인증)).
- 성공 응답은 `data`로 감쌉니다. 페이징 목록은 `page`(1부터 시작), `size` 쿼리를 받고 `{ "data": [...], "page": 1, "totalCount": 1 }`로 응답합니다.
- 응답 JSON 필드는 `camelCase`로 씁니다. ID는 숫자형 `{자원}Id`, 일시는 ISO 8601 + `+09:00`, 열거형 값은 대문자 스네이크(`PENDING_APPROVAL`)로 쓰고, 값이 없는 필드는 `null`로 반환합니다.
- 오류 응답은 `error` 객체 하나로 응답합니다. 오류 코드는 `ERR-{분류}-{번호}` 형식입니다.

```json
{ "error": { "code": "ERR-DEP-01", "message": "요청한 배포 요청을 찾을 수 없습니다.", "traceId": "9f1c2a7e4b" } }
```

- 요청 값 검증에 실패하면 `error.fields`에 `field`와 `reason`을 담습니다.
- API 문서는 Swagger(springdoc)로 자동 생성합니다.
- 배포 플랫폼의 새 API는 MCP 도구로도 엽니다. 현업자가 부를 수 있으면 컨트롤러 메서드에 `@McpApi`를, 아니면 `@McpExcluded(reason)`을 달고 [API 명세](../02-architecture/api-spec.md)의 MCP Tool 칸을 함께 고칩니다. 자세한 규칙은 [API/MCP 공통 노출 규칙](../02-architecture/api-spec.md#apimcp-공통-노출-규칙)에 있고, `McpCoverageTest`가 확인합니다.

## Database (PostgreSQL)

- 테이블과 컬럼 이름은 `snake_case`, 테이블은 단수형으로 씁니다(예: `deployment_request`).
- PK 이름은 `<테이블>_id`로 씁니다(예: `app_id`). 매핑 테이블은 양쪽 FK를 묶어 PK로 씁니다.
- 수정되는 테이블에는 `created_at`, `updated_at`(`timestamptz`)을 둡니다. PostgreSQL에는 컬럼 단위 `ON UPDATE`가 없으므로 `updated_at`은 트리거로 갱신합니다.
- 열거형 값은 PostgreSQL ENUM 타입(`CREATE TYPE ... AS ENUM`)으로 둡니다.
- 스키마 변경은 마이그레이션 도구를 쓰지 않습니다([ADR 0026](../02-architecture/adr/0026-shared-db-schema-source-and-versioned-changes.md)).
  - **원본 하나**: 인증·배포·운영 관리가 함께 쓰는 DB의 DDL은 [`common/db/schema.sql`](../../../common/db/schema.sql) 하나입니다. 모듈에 스키마 사본을 두지 않습니다. 로컬 compose와 통합 테스트(Testcontainers, Gradle이 테스트 리소스 `db/schema.sql`로 복사)는 DB 컨테이너를 처음 만들 때 이 원본을 실행합니다.
  - **앱은 DDL을 실행하지 않습니다**: 기동할 때 `spring.sql.init`, Hibernate `ddl-auto=create/update`로 스키마를 만들거나 바꾸지 않습니다(`ddl-auto=validate`만 씀).
  - **변경은 버전 문서로**: 이미 있는 DB는 [DB 변경 이력](../02-architecture/db-changes/README.md)의 버전 문서(up·down SQL, 이유, 담당자, 운영 적용 상태)로 올립니다. 운영 RDS에는 사람이 승인을 받아 수동으로 적용합니다.
- 테이블 설계 초안(그림·표)은 [ERD](../02-architecture/erd.md)에 있습니다.

### ERD 변경 공유

ERD는 배포 플랫폼·운영 관리·인증 서버가 함께 쓰는 DB 계약이라, 바뀌면 다른 모듈의 매핑과 이미 만든 DB가 영향을 받습니다. 스키마(테이블·컬럼·열거형·인덱스·제약·함수·트리거)를 더하거나 바꾸거나 지우면 다음을 지킵니다.

1. 같은 MR에서 `common/db/schema.sql`을 고치고, [DB 변경 이력](../02-architecture/db-changes/README.md)에 다음 순번의 버전 문서를 더하고 목록에 한 줄을 추가합니다. 작성 규칙(파일 이름, 담당자, up·down SQL, 검증)은 그 README를 따릅니다.
2. 테이블·컬럼·관계가 바뀌면 [`erd.md`](../02-architecture/erd.md)의 표도 고칩니다. ERD 그림과 ERD 도구 원본은 함께 맞추거나 담당자에게 요청합니다.
3. 테이블·컬럼·열거형·인덱스·제약이 바뀌면 MR 제목 앞에 `[ERD]`를 붙이고, MR 템플릿의 「ERD 변경」에 바뀐 내용과 버전 문서 링크, 영향받는 모듈(같은 테이블을 매핑하는 엔티티·SQL)을 적습니다. 함수·트리거 본문만 바뀌면 `[ERD]`는 붙이지 않아도 되지만 버전 문서는 더합니다.
4. 병합 전에 팀 채널에 MR 링크와 함께 알리고, 병합 뒤에는 각자 개발 DB에 up SQL을 적용합니다. 운영 RDS 적용은 버전 문서의 운영 적용 상태에 계획을 적고, 적용한 뒤 날짜와 사람을 남깁니다.
