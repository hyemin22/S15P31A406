# AGENTS.md (운영 관리)

> 운영 관리 모듈(`ops/`)에서 작업할 때의 진입점입니다. 저장소 공통 규칙은 [루트 AGENTS.md](../AGENTS.md)를 따르고, 이 파일에는 운영 관리에만 해당하는 내용만 적습니다.

## 모듈

| 디렉터리 | 내용 | 실행 방법 |
| --- | --- | --- |
| `frontend/` | 운영 관리 화면 (Vue 3 + TS, 로컬 5173) | [frontend/README.md](frontend/README.md) |
| `backend/` | 운영 관리 API (Spring Boot + Kotlin, 로컬 8080) | [backend/README.md](backend/README.md) |

모듈별 규칙은 아래 [Frontend](#frontend)와 [Backend](#backend) 절에 있습니다.

## FE·BE 공통 규칙

- **API 계약의 기준**은 [API 명세](../docs/wiki/02-architecture/api-spec.md)의 운영 관리(OPS-*)와 비활성 서비스 정리(LC-*)입니다. 구현 후에는 백엔드 Swagger가 기준입니다.
- API 요청·응답 형식을 바꾸면 같은 MR에서 API 명세, 백엔드 DTO·Swagger 설명, 프론트엔드 응답 타입을 함께 고칩니다.
- 화면 목록과 기획은 [화면 설계](../docs/wiki/01-project/screens.md)의 OPS-01~03이 기준입니다.
- 로컬에서는 FE 개발 서버가 `/api` 요청을 BE(`http://localhost:8080`)로 프록시합니다.

## 문서와 코드가 다를 때

- **없는 문서는 추측으로 채우지 않습니다.** 규칙이 문서에 없으면 기존 코드를 보고 따릅니다. 기존 코드에도 없으면 사람에게 묻습니다.
- **문서와 코드가 충돌하면 코드가 현재 상태입니다.** 코드를 문서에 맞춰 임의로 고치지 않고, 어긋난 곳을 알리고 문서 갱신을 제안합니다.

## 설치된 버전이 기준

이 모듈은 학습 데이터보다 새로운 버전을 씁니다(FE: Vue Router 5, Pinia 4, Vite 8, TypeScript 6, ESLint 10, Tailwind CSS v4 / BE: Spring Boot 4, Kotlin 2.3, Jackson 3).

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
| API 호출, 응답 타입, 오류 표시 | [API 연동 규칙](frontend/docs/conventions/api.md), [API 명세](../docs/wiki/02-architecture/api-spec.md) |
| 환경 변수 추가 | [환경 변수 규칙](frontend/docs/conventions/environment.md) |
| 문서 추가·수정 | [문서 작성 규칙](frontend/docs/conventions/documentation.md) |

### 놓치기 쉬운 규칙

- UI는 shadcn-vue로만 만들고, 아이콘은 Lucide, 폰트는 npm 패키지 Pretendard만 씁니다([ADR 0004](../docs/wiki/02-architecture/adr/0004-shadcn-vue-ui.md)).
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
| API 추가·변경 | [API 규칙](backend/docs/conventions/api.md), [API 명세](../docs/wiki/02-architecture/api-spec.md) |
| 엔티티·테이블 변경 | [코드 컨벤션 §10](backend/docs/conventions/code.md#10-db-스키마), [ERD](backend/docs/erd.md) |
| 설정값·환경 변수 추가 | [환경 변수 규칙](backend/docs/conventions/environment.md) |
| 문서 추가·수정 | [문서 작성 규칙](backend/docs/conventions/documentation.md) |

### 놓치기 쉬운 규칙

- 기본 패키지는 팀 컨벤션(`com.gscode`)과 달리 `kr.co.gscode.management`입니다.
- Flyway를 쓰지 않습니다. 스키마를 바꾸면 같은 MR에서 `backend/src/main/resources/schema.sql`, `backend/docs/erd.md`의 DDL을 함께 고칩니다([ADR-0001](backend/docs/adr/0001-schema-sql-instead-of-flyway.md)).
- 새 오류 코드는 코드보다 [API 명세의 오류 코드](../docs/wiki/02-architecture/api-spec.md#오류-코드)에 먼저 추가합니다.

### 완료 전 검사

저장소 루트에서 실행합니다. 백엔드는 루트 Gradle 멀티 프로젝트입니다([ADR 0008](../docs/wiki/02-architecture/adr/0008-backend-multi-project-shared-jwt.md)).

```sh
./gradlew :ops:ktlintFormat   # 포맷 자동 수정
./gradlew :ops:build          # 컴파일 + ktlintCheck + 테스트
```

- Docker가 없으면 Testcontainers 통합 테스트는 건너뜁니다. 건너뛰었다면 MR에 적습니다.
