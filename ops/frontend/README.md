# 운영 관리 Frontend

GSCode 운영 관리 화면(서비스 모니터링, 활용도 분석, 비활성 서비스 Lifecycle 관리)의 프론트엔드입니다.

- JIRA: S15P31A406-23 운영 관리 프로젝트 만들기
- 스택: Vue 3, TypeScript, Vite, Vue Router, Pinia
- UI: shadcn-vue (Reka UI, Tailwind CSS v4, Lucide 아이콘), 폰트 Pretendard (로컬 파일). 다른 UI 라이브러리는 쓰지 않습니다 ([ADR 0004](../../docs/wiki/02-architecture/adr/0004-shadcn-vue-ui.md))
- 품질: ESLint + Oxlint, Prettier, Vitest

## 요구 환경

- Node.js 24 LTS (`.nvmrc`). `package.json`의 `engines`는 `^22.18.0 || >=24.12.0`입니다.

## 실행

```sh
npm install
npm run dev          # http://localhost:5173
```

개발 서버는 `/api` 요청을 운영 관리 백엔드(`http://localhost:8080`)로 프록시합니다.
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
├── api/            # API 호출 함수와 응답 타입 (백엔드 구현 전까지 표본 데이터 반환)
├── assets/main.css # Pretendard, Tailwind CSS, GS칼텍스 테마 토큰(shadcn-vue CSS 변수)
├── components/
│   ├── ui/         # shadcn-vue 컴포넌트 (CLI로 추가: npx shadcn-vue@latest add <이름>)
│   ├── layout/     # 공통 레이아웃 (헤더, 왼쪽 메뉴)
│   ├── common/     # 화면 여러 곳에서 쓰는 조합 컴포넌트 (상태 배지, 요약 띠, 카드)
│   ├── service/    # 운영 현황·서비스 상세 컴포넌트
│   └── lifecycle/  # 비활성 서비스 컴포넌트
├── lib/            # cn() 클래스 병합, 숫자·날짜 포맷
├── router/         # Vue Router 설정
├── stores/         # Pinia 스토어 (useXxxStore, 필요할 때 추가)
├── views/          # 라우트 단위 화면 (XxxView.vue)
├── App.vue
└── main.ts         # main.css, Pinia, Router 등록
```

| 경로 | 화면 |
| --- | --- |
| `/services` | OPS-01 운영 현황 (`/`는 여기로 이동) |
| `/services/:projectId` | OPS-02 서비스 상세 |
| `/services/inactive` | OPS-03 비활성 서비스 |

색·크기는 GSCode 디자인(GS칼텍스 테마)을 따릅니다. 색은 `main.css`의 토큰(`bg-primary`, `text-danger`, `bg-success-soft` 등)으로만 쓰고 색상값을 직접 쓰지 않습니다.
