# AGENTS.md (운영 관리)

> 운영 관리 모듈(`ops/`)에서 작업할 때의 진입점입니다. 저장소 공통 규칙은 [루트 AGENTS.md](../AGENTS.md)를 따르고, 이 파일에는 운영 관리에만 해당하는 내용만 적습니다.

## 모듈

| 디렉터리 | 내용 | 실행 방법 |
| --- | --- | --- |
| `frontend/` | 운영 관리 화면 (Vue 3 + TS, 로컬 5173) | [frontend/README.md](frontend/README.md) |
| `backend/` | 운영 관리 API (Spring Boot + Kotlin, 로컬 8080) | [backend/README.md](backend/README.md) |

모듈별 규칙은 아래 [Frontend](#frontend)와 [Backend](#backend) 절에 있습니다.

## 명세: 기능 명세서와 API 명세서를 함께 봅니다

기능을 만들거나 고칠 때는 아래 두 문서를 **함께** 읽습니다. 한쪽만 보고 구현하지 않습니다.

| 문서 | 무엇을 보나 | 찾는 단위 |
| --- | --- | --- |
| [기능 명세서](운영관리_기능명세서_v0.7.md) | 상태 모델, 동작 규칙, 배치, 실패 처리, 알림 | 절 번호(`9.3.6` 등) |
| [API 명세서](운영관리_API명세서_v0.7.md) | 경로, 권한, 요청·응답 필드, 오류 코드 | API ID(`OPS-06` 등) |

- **순서**: 기능 명세서의 절로 무엇을 해야 하는지 확인하고, API 명세서의 "API 목록"에서 그 절에 대응하는 API를 찾아 요청·응답을 맞춥니다. API가 없는 절(헬스체크, 접속 집계, 00:30 배치)은 기능 명세서만 기준입니다.
- **두 문서가 다르면** 구현으로 하나를 고르지 않습니다. API 명세서의 "팀 문서와 맞출 점" 표와 기능 명세서의 "미결"에 이미 있는지 보고, 없으면 사람에게 알립니다.
- **운영 관리 API의 기준은 ops API 명세서**입니다. 팀 [API 명세](../docs/wiki/02-architecture/api-spec.md)와 다른 점은 API 명세서의 "팀 문서와 맞출 점"(협의 사항, 팀 API 명세 반영 대응표)에 있습니다. 구현 후에는 백엔드 Swagger가 기준입니다.
- **동작이나 API를 바꾸면** 같은 MR에서 두 명세서를 함께 고칩니다. 명세서 버전을 올리면 `ops/` 안의 링크를 모두 고칩니다(`grep -rn "_v0\." ops --include=*.md`로 찾음).
- **`docs/wiki`와의 관계**: API 경로와 식별자(`projectId`)는 팀 API 명세를 따릅니다. 팀 기능 명세·API 명세(`docs/wiki`)의 운영 관리 절은 아직 ops 명세와 다르고, 반영 전까지는 ops 명세가 기준입니다. 다른 모듈(배포 플랫폼)이 지켜야 할 약속은 문서가 아니라 Jira 이슈로 전달합니다.

## FE·BE 공통 규칙

- API 요청·응답 형식을 바꾸면 같은 MR에서 API 명세서, 백엔드 DTO·Swagger 설명, 프론트엔드 응답 타입을 함께 고칩니다.
- 화면 목록과 기획은 [화면 설계](../docs/wiki/01-project/screens.md)의 OPS-01~03이 기준입니다.
- 로컬에서는 FE 개발 서버가 `/api` 요청을 BE(`http://localhost:8080`)로 프록시합니다.

## 문서와 코드가 다를 때

- **없는 문서는 추측으로 채우지 않습니다.** 규칙이 문서에 없으면 기존 코드를 보고 따릅니다. 기존 코드에도 없으면 사람에게 묻습니다.
- **문서와 코드가 충돌하면 코드가 현재 상태입니다.** 코드를 문서에 맞춰 임의로 고치지 않고, 어긋난 곳을 알리고 문서 갱신을 제안합니다.

## 설치된 버전이 기준

이 모듈은 학습 데이터보다 새로운 버전을 씁니다(FE: Vue Router 5, Pinia 4, Vite 8, TypeScript 6, ESLint 10 / BE: Spring Boot 4, Kotlin 2.3, Jackson 3).

- 버전은 `frontend/package.json`, `backend/build.gradle.kts`가 기준입니다. 기억하는 API를 그대로 쓰지 않습니다.
- 확실하지 않은 API는 설치된 패키지(`node_modules`의 타입 정의, Gradle 의존성 소스)나 공식 변경 기록에서 확인한 뒤 씁니다.

## 코드 작성 3원칙

문서를 읽은 뒤 코드를 쓸 때 항상 적용합니다. 무엇을 만들지가 아니라 어떻게 일할지에 대한 규칙입니다.

### 1. 생각 먼저

- 가정을 말로 꺼냅니다. 불확실하면 추측하지 않고 묻습니다.
- 해석이 갈리면 혼자 하나를 고르지 않고 선택지를 제시합니다.
- 더 단순한 방법이 있으면 요청받은 대로만 하지 않고 제안합니다.

### 2. 단순함 우선

문제를 푸는 최소한의 코드만 씁니다.

- 요청받지 않은 기능, 한 곳에서만 쓰는 추상화, 요청받지 않은 설정 기능을 만들지 않습니다.
- 일어날 수 없는 상황에 대한 예외 처리를 넣지 않습니다.
- 판단 기준: 리뷰어가 "과하다"고 할 것 같으면 줄입니다.

### 3. 최소 침습

꼭 바꿔야 하는 것만 바꿉니다.

- 주변 코드·주석·포맷을 "개선"하지 않고, 깨지지 않은 것을 리팩터링하지 않습니다. 기존 스타일에 맞춥니다.
- 관련 없는 죽은 코드를 발견하면 알리기만 하고 지우지 않습니다.
- 내 변경 때문에 안 쓰이게 된 import·변수·함수는 지웁니다.
- 판단 기준: 바꾼 모든 줄이 요청과 직접 연결되어야 합니다.

---

## Frontend

### 작업 전에 읽을 문서

| 작업 | 먼저 읽을 문서 |
| --- | --- |
| 화면·컴포넌트·스토어 추가, 폴더 위치 판단 | [아키텍처 개요](frontend/docs/architecture/overview.md) |
| 코드 작성 (컴포넌트, 스타일, 상태, 테스트) | [코드 컨벤션](frontend/docs/conventions/code.md) |
| 화면 기능 구현 | [기능 명세서](운영관리_기능명세서_v0.7.md)의 해당 절 + [API 명세서](운영관리_API명세서_v0.7.md)의 해당 API |
| API 호출, 응답 타입, 오류 표시 | [API 연동 규칙](frontend/docs/conventions/api.md), [API 명세서](운영관리_API명세서_v0.7.md) |
| 환경 변수 추가 | [환경 변수 규칙](frontend/docs/conventions/environment.md) |
| 문서 추가·수정 | [문서 작성 규칙](frontend/docs/conventions/documentation.md) |

### 놓치기 쉬운 규칙

- 화면은 `x-` 컴포넌트(GSC X 디자인 기준)로만 만들고, 폰트는 npm 패키지 Pretendard만 씁니다([ADR 0038](../docs/wiki/02-architecture/adr/0038-gsc-x-design-system.md)). 화면을 만들기 전에 `frontend/src/components/x/DESIGN.md`를 읽습니다. 색·간격은 `var(--x-*)` 변수로, 아이콘은 `ICONS.md`의 이름(`<x-icon icon="search-md">`)으로 씁니다. 화면 코드에서 Tailwind 클래스, `@lucide/vue`, `reka-ui`를 직접 쓰지 않습니다.
- `frontend/src/components/x/`는 배포 포털 `deployment/frontend/src/components/x/`(원본)의 복사본입니다. 직접 고치지 않고, 원본을 고친 뒤 `deployment/frontend`에서 `npm run sync:x`로 복사합니다.
- 화면에서 메뉴·버튼을 숨기는 것은 편의일 뿐입니다. 권한 판단은 서버가 합니다.
- `VITE_`로 시작하는 환경 변수는 브라우저 번들에 들어갑니다. 비밀값을 넣지 않습니다.
- HTTP 클라이언트, 토큰 처리, 공통 레이아웃은 아직 정해지지 않았습니다. 각 문서의 "미결 사항"을 보고, 임의로 정하지 말고 사람에게 확인합니다.

### 완료 전 검사

`ops/frontend`에서 실행합니다.

```sh
npm run format       # Prettier 포맷
npm run lint         # Oxlint → ESLint (자동 수정 포함)
npx vitest run       # 단위 테스트 1회 실행
npm run build        # vue-tsc 타입 체크 + 프로덕션 빌드
```

---

## Backend

### 작업 전에 읽을 문서

| 작업 | 먼저 읽을 문서 |
| --- | --- |
| 패키지·계층 추가, 도메인 간 호출 | [아키텍처 개요](backend/docs/architecture/overview.md) |
| 코드 작성 (DTO, 엔티티, 예외, 로깅, 테스트) | [코드 컨벤션](backend/docs/conventions/code.md) |
| 기능 구현(API, 배치, 상태 전이) | [기능 명세서](운영관리_기능명세서_v0.7.md)의 해당 절 + [API 명세서](운영관리_API명세서_v0.7.md)의 해당 API |
| API 추가·변경 | [API 규칙](backend/docs/conventions/api.md), [API 명세서](운영관리_API명세서_v0.7.md) |
| 엔티티·테이블 변경 | [코드 컨벤션 §10](backend/docs/conventions/code.md#10-db-스키마), [ERD](backend/docs/erd.md) |
| 설정값·환경 변수 추가 | [환경 변수 규칙](backend/docs/conventions/environment.md) |
| 문서 추가·수정 | [문서 작성 규칙](backend/docs/conventions/documentation.md) |

### 놓치기 쉬운 규칙

- 기본 패키지는 팀 컨벤션(`com.gscode`)과 달리 `kr.co.gscode.management`입니다.
- Flyway를 쓰지 않고, 앱은 기동할 때 DDL을 실행하지 않습니다. 스키마를 바꾸면 같은 MR에서 공통 원본 `../common/db/schema.sql`, [DB 변경 이력](../docs/wiki/02-architecture/db-changes/README.md)의 버전 문서, `backend/docs/erd.md`를 함께 고칩니다([팀 ADR 0026](../docs/wiki/02-architecture/adr/0026-shared-db-schema-source-and-versioned-changes.md)).
- 새 오류 코드는 코드보다 [API 명세서의 오류 코드](운영관리_API명세서_v0.7.md#오류-코드)에 먼저 추가하고, 팀 [API 명세의 오류 코드](../docs/wiki/02-architecture/api-spec.md#오류-코드)에도 같은 MR에서 반영합니다.

### 완료 전 검사

저장소 루트에서 실행합니다. 백엔드는 루트 Gradle 멀티 프로젝트입니다([ADR 0008](../docs/wiki/02-architecture/adr/0008-backend-multi-project-shared-jwt.md)).

```sh
./gradlew :ops:ktlintFormat   # 포맷 자동 수정
./gradlew :ops:build          # 컴파일 + ktlintCheck + 테스트
```

- Docker가 없으면 Testcontainers 통합 테스트는 건너뜁니다. 건너뛰었다면 MR에 적습니다.
