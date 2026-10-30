# 운영 관리 Frontend

GSCode 운영 관리 화면(서비스 모니터링, 활용도 분석, 비활성 서비스 Lifecycle 관리)의 프론트엔드입니다.

- JIRA: S15P31A406-23 운영 관리 프로젝트 만들기
- 스택: Vue 3, TypeScript, Vite, Vue Router, Pinia
- UI: `x-` 컴포넌트 (GSC X 디자인 기준, 기본 테마 Jade Green), 폰트 Pretendard (로컬 파일). 다른 UI 라이브러리와 CSS 프레임워크는 쓰지 않습니다 ([ADR 0038](../../docs/wiki/02-architecture/adr/0038-gsc-x-design-system.md)). 디자인 기준은 [`src/components/x/DESIGN.md`](src/components/x/DESIGN.md)입니다.
- 품질: ESLint + Oxlint, Prettier, Vitest

## 요구 환경

- Node.js 24 LTS (`.nvmrc`). `package.json`의 `engines`는 `^22.18.0 || >=24.12.0`입니다.

## 실행

```sh
npm install
npm run dev          # http://localhost:5173
```

개발 서버는 `/api` 요청을 운영 관리 백엔드(`http://localhost:8080`)로 프록시합니다. 앱 관리 · 서비스 상세의 앱 DB · 데이터 소스 · 템플릿 관리 화면이 부르는 배포 플랫폼 API(`/api/v1/admin/projects`, `/api/v1/admin/data-sources`, `/api/v1/data-sources`, `/api/v1/admin/templates`)만 배포 플랫폼 백엔드(`OPS_DEPLOYMENT_API_TARGET`, 기본 `http://localhost:8080`)로 넘깁니다.
다른 주소를 쓰려면 [`.env.example`](.env.example)을 `.env`로 복사해 `OPS_API_TARGET`을 바꾸거나, 같은 이름의 OS 환경 변수를 지정합니다. `.env`는 커밋하지 않습니다.

## 스크립트

| 명령 | 내용 |
| --- | --- |
| `npm run dev` | 개발 서버 |
| `npm run build` | 타입 체크(`vue-tsc`) 후 프로덕션 빌드 |
| `npm run test:unit` | Vitest 단위 테스트 (watch 모드, CI에서는 `npx vitest run`) |
| `npm run lint` | Oxlint → ESLint (자동 수정 포함) |
| `npm run format` | Prettier로 `src/` 포맷 |

## 디렉터리

```text
src/
├── __tests__/      # 단위 테스트
├── api/            # API 호출 함수와 응답 타입
├── assets/main.css # Pretendard와 x- 컴포넌트 스타일 불러오기
├── components/
│   ├── x/          # x- 컴포넌트 (배포 포털 원본의 복사본, 직접 고치지 않음: 원본 수정 후 배포 포털에서 npm run sync:x)
│   ├── layout/     # 공통 레이아웃 (헤더, 왼쪽 메뉴)
│   └── common/     # 여러 화면에서 쓰는 조합 컴포넌트 (상태 배지, 요약 칸, 카드, 화면 제목, 처리 이력 타임라인)
├── lib/            # 숫자·날짜 포맷, 마크다운 해석
├── auth/           # 로그인 확인과 액세스 토큰(로그인하지 않았으면 배포 포털 로그인으로)
├── router/         # Vue Router 설정
├── stores/         # Pinia 스토어 (useXxxStore, 필요할 때 추가)
├── views/          # 라우트 단위 화면 (XxxView.vue)
├── App.vue
└── main.ts         # main.css, Pinia, Router, x- 컴포넌트 등록
```

화면별 경로와 view는 [아키텍처 개요 §4](docs/architecture/overview.md#4-화면과-api)에 있습니다.

## 문서

| 문서 | 내용 |
| --- | --- |
| [ops/AGENTS.md](../AGENTS.md) | AI 에이전트 진입점, 완료 전 검사 명령 (FE·BE 공통) |
| [아키텍처 개요](docs/architecture/overview.md) | 폴더 구조, 폴더별 책임, 의존 방향, 화면–view 대응 |
| [코드 컨벤션](docs/conventions/code.md) | 컴포넌트·스타일·상태 관리·TypeScript·테스트 규칙 |
| [API 연동 규칙](docs/conventions/api.md) | 호출 위치, 응답 타입, 오류 표시, 상태 변경 요청 |
| [환경 변수 규칙](docs/conventions/environment.md) | `OPS_`·`VITE_` 차이, `.env` 역할 |
| [문서 작성 규칙](docs/conventions/documentation.md) | 어떤 내용을 어느 문서에 쓰는지 |
