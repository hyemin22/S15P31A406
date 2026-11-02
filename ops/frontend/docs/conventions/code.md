# 프론트엔드 코드 컨벤션

> 운영 관리 프론트엔드(Vue 3 / TypeScript)의 코드 작성 규칙입니다.
> 폴더 구조와 의존 방향은 [`../architecture/overview.md`](../architecture/overview.md), API 연동은 [`api.md`](api.md)를 봅니다.
> 저장소 공통 규칙은 [팀 코드 컨벤션의 Frontend 절](../../../../docs/wiki/03-conventions/code-convention.md#frontend-vue-3--typescript)이 우선합니다. 이 문서는 그 규칙을 운영 관리 프론트엔드에 적용하는 방법만 다룹니다.

---

## 1. 컴포넌트

- **형식**: `<script setup lang="ts">`와 Composition API만 씁니다. 블록 순서는 `<script>` → `<template>` → `<style>`입니다.
- **파일 이름**: `PascalCase.vue`. 라우트 화면은 `XxxView.vue`(예: `ServiceDetailView.vue`)입니다.
- **이름은 두 단어 이상**: ESLint `vue/multi-word-component-names`를 지킵니다.
- **props와 emits는 타입으로 선언합니다.**

```vue
<script setup lang="ts">
import type { ServiceStatus } from '@/api/service'

const props = defineProps<{
  status: ServiceStatus
  compact?: boolean
}>()

const emit = defineEmits<{
  stop: [projectId: number]
}>()
</script>
```

- **양방향 바인딩**은 `defineModel()`을 씁니다. props를 직접 바꾸지 않습니다.
- **나누는 기준**: 두 화면 이상에서 쓸 때만 `components/common/`으로 뺍니다. 화면 하나에서만 쓰는 대화상자·차트는 view가 길어지더라도 그 안에 둡니다. 한 곳에서만 쓰는 컴포넌트는 파일과 props만 늘리고 읽을 곳을 흩어 놓기 때문입니다.

---

## 2. UI와 스타일

- **화면은 `x-` 컴포넌트로만 만듭니다**([ADR 0038](../../../../docs/wiki/02-architecture/adr/0038-gsc-x-design-system.md)). 디자인 기준은 [`src/components/x/DESIGN.md`](../../src/components/x/DESIGN.md)이고, 화면을 만들기 전에 읽습니다.
  - `main.ts`의 `app.use(XComponents)`로 전역 등록하므로 화면에서 import 없이 `<x-button shape="solid" color="primary" text="저장" />`처럼 kebab-case 태그와 enum prop으로 씁니다. 타입·함수만 `@/components/x`에서 가져옵니다(`import type { XTableColumn }`, `import { useGlobal } from '@/components/x'`).
  - 각 컴포넌트의 props·이벤트·슬롯은 `src/components/x/`의 `.vue` 파일이 기준입니다.
  - 화면 코드는 Tailwind 클래스, `@lucide/vue`, `reka-ui`를 직접 쓰지 않습니다(ESLint가 import를 막습니다). Reka UI와 Lucide는 `x-` 컴포넌트 안에서만 씁니다.
- **`src/components/x/`는 복사본입니다.** 원본은 배포 포털 `deployment/frontend/src/components/x/`입니다. 이 폴더를 직접 고치지 않고, 원본을 고친 뒤 `deployment/frontend`에서 `npm run sync:x`로 복사합니다. 컴포넌트에 없는 기능이 필요하면 화면에서 우회하지 말고 원본에 먼저 더합니다.
- **화면 구성**은 DESIGN.md의 「표준 목록 화면」을 따릅니다.
  - 페이지 제목은 `PageHeader`(`x-header` h3 크기)로 씁니다.
  - 흰 카드는 `SectionCard`(`x-page-contents`)입니다. 조회 조건은 목록 카드 위에 `x-filter-box class="ops-filters"`로 따로 두고, 칸마다 `x-filter-item`의 `label`을 답니다. 조건이 3개를 넘으면 `cols`를 조건 수로 줍니다. 흰 배경·라벨 폭·칸 폭 규칙은 `src/assets/main.css` 한 곳에 있습니다.
  - 목록은 `x-action-bar` + `x-table` + `ListPagination` 순서로 둡니다. 상세 입력은 `x-form` + `x-form-item`으로 만듭니다.
  - 한 영역에 `shape="solid" color="primary"` 버튼은 주요 행동 하나만 둡니다.
- **디자인 값은 화면에 쓰지 않고 참조합니다.** 값은 `src/components/x/styles/tokens.css` 한 곳에 있습니다.

  ```text
  x/styles/tokens.css (--x-* 변수)  →  x- 컴포넌트 · components/common  →  views
  ```

  - 배치는 `x-box`(`auto-layout`, `contents-gap`, `align`, `justify`, `wrap`)로 먼저 하고, 모자라면 화면 파일의 `<style scoped>`에 씁니다.
  - scoped CSS의 색·간격·radius는 시맨틱 변수(`var(--x-color-fg-secondary)`, `var(--x-spacing-md)`, `var(--x-radius-lg)`)만 씁니다. hex 색과 원색 팔레트 변수(`--x-color-gray-500` 등)는 쓰지 않습니다. 레이아웃 폭·높이 px는 써도 됩니다.
  - 자주 쓰는 한 줄 스타일은 `x/styles/base.css`의 유틸리티 클래스를 씁니다. 배치는 `hp-` 클래스(`hp-truncate`, `hp-grow`, `hp-fw--bold`)를 씁니다.
  - 글자색은 `x-fc--` 클래스(`x-fc--secondary`, `x-fc--error`, `x-fc--primary`)를 씁니다.
  - 글자 크기는 본문 13px이 기본입니다. 페이지 제목은 `x-header`, 구역 제목은 `x-box`의 `title`이 정합니다.
  - 표는 `x-table`의 `columns`와 `#cell-{key}` 슬롯으로 그립니다. 헤더 배경·칸 간격은 `x-table`이 정하고, 화면은 칸 내용만 넘깁니다.
  - 두 화면 이상에서 같은 스타일이 반복되면 `components/common/`의 부품으로 올립니다.
- **아이콘**은 [`ICONS.md`](../../src/components/x/ICONS.md)에 있는 이름만 씁니다. 그릴 수 있는 이름은 `x/icons.ts`의 대응표에 있는 것입니다. `<x-icon icon="search-md" />`처럼 쓰거나, 버튼의 `icon` prop에 이름을 넘깁니다.
- **폰트**는 `main.css`가 불러오는 Pretendard만 씁니다.
- **화면 문구는 한국어**로 씁니다. 상태 값(예: `RUNNING`)을 그대로 보여 주지 않고 화면 설계의 한국어 이름으로 바꿉니다.
- **접근성**: 누르는 요소는 `x-button`·`x-icon-button`(또는 `<button>`, `<a>`)으로 만들고, `<div @click>`을 쓰지 않습니다. `x-icon-button`에는 `label`을 꼭 줍니다(`aria-label`과 툴팁이 됩니다).

---
## 3. 상태 관리

| 상태 | 위치 |
| --- | --- |
| 컴포넌트 하나에서만 쓰는 값(입력값, 열림 여부) | 컴포넌트의 `ref`·`computed` |
| 화면 하나의 서버 데이터와 로딩·오류 상태 | `composables/useXxx.ts` |
| 여러 화면이 함께 쓰는 클라이언트 상태(로그인 사용자 등) | `stores/`의 Pinia 스토어 |
| 목록 필터·페이지처럼 새로고침·공유 후에도 남아야 하는 값 | 라우트 쿼리 |

- Pinia 스토어는 setup 문법(`defineStore('id', () => { ... })`)으로 쓰고, 이름은 `useXxxStore`입니다.
- 서버 데이터를 스토어에 복사해 두지 않습니다. 화면에 들어올 때 다시 불러옵니다. 두 곳에 사본이 생기면 어느 쪽이 최신인지 알 수 없기 때문입니다.

---

## 4. TypeScript

- **`any`를 쓰지 않습니다.** 모르는 값은 `unknown`으로 받고 좁혀서 씁니다.
- **타입 단언(`as`)과 non-null 단언(`!`)을 피합니다.** `tsconfig`의 `noUncheckedIndexedAccess`가 켜져 있으므로 배열·객체 조회 결과는 `undefined`일 수 있다고 보고 처리합니다.
- **타입만 가져올 때는 `import type`**을 씁니다.
- **열거형**은 TypeScript `enum` 대신 문자열 리터럴 유니온을 씁니다(예: `type ServiceStatus = 'RUNNING' | 'STOPPED'`). API 응답 값과 그대로 비교할 수 있기 때문입니다.
- API 응답 타입 규칙은 [`api.md`](api.md) §2를 봅니다.

---

## 5. 포맷과 Lint

- **기준은 설정 파일입니다.** Prettier(`.prettierrc.json`), ESLint(`eslint.config.ts`), Oxlint(`.oxlintrc.json`)의 규칙을 이 문서에 옮겨 적지 않습니다.
- 커밋 전에 `npm run format`과 `npm run lint`를 실행합니다. `lint`는 자동 수정까지 하므로, 실행 후 바뀐 파일을 확인합니다.
- Lint 규칙을 끄는 주석(`eslint-disable`)은 줄 단위로만 쓰고, 같은 줄에 이유를 적습니다.

---

## 6. 테스트

- **도구**: 단위 테스트는 Vitest + Vue Test Utils(jsdom)입니다.
- **위치와 이름**: `src/__tests__/` 아래에 `대상이름.spec.ts`로 둡니다.
- **테스트 이름**: `describe`는 대상 이름, `it`은 한국어 문장으로 씁니다.

```ts
describe('ServiceStatusBadge', () => {
  it('장애 상태면 장애 배지를 보여준다', () => { ... })
})
```

- **하나의 `it`은 시나리오 하나만 검증합니다.**
- **무엇을 테스트하나**: 화면 문구·조건부 표시·emit처럼 사용자가 보는 결과를 검증합니다. 컴포넌트 내부 변수나 `x-` 컴포넌트 자체는 화면 테스트에서 검증하지 않습니다(`x-` 컴포넌트 테스트는 원본과 함께 복사된 `src/components/x/__tests__/`에 있습니다). 화면 테스트는 vitest `setupFiles`(`src/components/x/test-setup.ts`)가 `x-` 컴포넌트를 전역 등록하므로 `mount`만 하면 됩니다.
- **API는 실제로 호출하지 않습니다.** `api/` 모듈을 `vi.mock`으로 바꿔서 테스트합니다.
- **실행**: `npx vitest run`(1회 실행). `npm run test:unit`은 watch 모드입니다.

---

## 7. 주석

- 코드만 봐도 알 수 있는 무엇(What)은 쓰지 않고, 설계 의도와 배경인 왜(Why)를 씁니다.
- 결정 문서가 있으면 `// ADR-0038 참고`처럼 연결합니다.
- 공개 함수(`api/`, `composables/`, `lib/`에서 export하는 함수)에는 한 줄 JSDoc으로 역할을 적습니다.

---

## 미결 사항

- E2E 테스트: 팀 컨벤션은 Playwright를 정했지만 아직 설치하지 않았습니다. 처음 E2E 테스트를 쓰는 MR에서 설정과 규칙을 이 문서에 추가합니다.
