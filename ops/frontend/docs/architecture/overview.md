# 아키텍처 개요

> 운영 관리 프론트엔드의 폴더 구조와 책임입니다. 코딩 규칙은 [`../conventions/code.md`](../conventions/code.md), API 연동 규칙은 [`../conventions/api.md`](../conventions/api.md)를 봅니다.

## 1. 폴더 구조

```text
src/
├── main.ts              # 앱 생성, main.css·Pinia·Router 등록
├── App.vue              # 최상위 컴포넌트 (RouterView)
├── assets/main.css      # Pretendard, Tailwind CSS, shadcn-vue 테마(CSS 변수)
├── router/              # 라우트 정의
├── views/               # 라우트 단위 화면 (XxxView.vue)
├── components/
│   ├── ui/              # shadcn-vue CLI가 생성한 컴포넌트
│   └── <feature>/       # 화면 여러 곳에서 쓰는 조합 컴포넌트 (필요할 때 만든다)
├── composables/         # useXxx.ts: 화면 로직, 서버 데이터 조회 (필요할 때 만든다)
├── api/                 # API 호출 함수와 응답 타입 (첫 API 연동 때 만든다)
├── stores/              # Pinia 스토어 useXxxStore (필요할 때 만든다)
├── lib/utils.ts         # cn() 등 UI 무관 유틸
└── __tests__/           # 단위 테스트
```

- 폴더는 필요해질 때 만듭니다. 빈 폴더와 빈 파일을 미리 만들지 않습니다.
- `<feature>` 이름은 영어 단수형 kebab-case로 씁니다(예: `service`, `lifecycle`). 백엔드 도메인 패키지 이름과 맞춥니다.
- import는 `@/` 별칭(`src/`)을 씁니다. 상위 폴더로 올라가는 상대 경로(`../../`)는 쓰지 않습니다.

---

## 2. 폴더별 책임

| 폴더 | 역할 | 핵심 규칙 |
| --- | --- | --- |
| `views/` | 라우트 하나에 대응하는 화면. 데이터를 불러오고 하위 컴포넌트에 넘깁니다. | API를 직접 호출하지 않고 `composables/` 또는 `api/`의 함수를 씁니다. |
| `components/ui/` | shadcn-vue 기본 컴포넌트 | 운영 관리 도메인을 모릅니다. API·스토어·라우터를 import하지 않습니다. |
| `components/<feature>/` | shadcn-vue를 조합한 도메인 컴포넌트(예: 서비스 상태 배지) | 데이터는 props로 받고, 변경은 emit으로 알립니다. API를 직접 호출하지 않습니다. |
| `composables/` | 화면 로직과 서버 데이터 조회 상태(로딩·오류) | 화면 하나에서만 쓰는 상태는 여기에 둡니다. |
| `api/` | HTTP 호출, 요청·응답 타입, 오류 변환 | Vue 컴포넌트·스토어·라우터를 import하지 않습니다. |
| `stores/` | 여러 화면이 함께 쓰는 클라이언트 상태(예: 로그인 사용자) | 화면 하나에서만 쓰는 상태와 서버 데이터 사본은 두지 않습니다. |
| `router/` | 경로, 라우트 이름, 화면 매핑 | 권한에 따른 이동 처리는 인증 구현(S15P31A406-28, 29) 때 정합니다. |

---

## 3. 의존 방향

```text
views → components/<feature> → components/ui
  ↓
composables → api
  ↓
stores
```

- 화살표 반대 방향의 import는 하지 않습니다. 예를 들어 `api/`가 `stores/`나 컴포넌트를 import하지 않습니다.
- `components/ui/`와 `lib/`는 어디서든 가져다 쓸 수 있고, 이 둘은 앱 코드를 import하지 않습니다.

---

## 4. 화면과 API

화면 기획은 [화면 설계](../../../../docs/wiki/01-project/screens.md), API는 [API 명세](../../../../docs/wiki/02-architecture/api-spec.md)가 기준입니다. 화면을 구현하면 아래 표의 view 칸을 채웁니다.

| 화면 ID | 화면 | 권한 | 주요 API | view |
| --- | --- | --- | --- | --- |
| OPS-01 | 운영 현황 | 관리자 | OPS-01, OPS-02, OPS-03, OPS-04, OPS-05 | 미구현 |
| OPS-02 | 서비스 상세 | 관리자 | OPS-02~08 | 미구현 |
| OPS-03 | 비활성 서비스 | 관리자 | LC-01~04 | 미구현 |

---

## 미결 사항

- 감사 로그(ADM-03, AUDIT-01) 화면을 운영 관리와 배포 플랫폼 중 어디에 둘지 정해지지 않았습니다.
- 공통 레이아웃(헤더, 메뉴, 상태 띠)의 위치와 구조: S15P31A406-25에서 정합니다.
- 로그인·권한에 따른 라우트 처리: S15P31A406-28(SSO), S15P31A406-29(권한 검사)에서 정합니다.
