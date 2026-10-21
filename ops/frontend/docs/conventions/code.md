# 프론트엔드 코드 컨벤션

> 운영 관리 프론트엔드(Vue 3 / TypeScript)의 코드 작성 규칙입니다.
> 폴더 구조와 의존 방향은 [`../architecture/overview.md`](../architecture/overview.md), API 연동은 [`api.md`](api.md)를 봅니다.
> 저장소 공통 규칙은 [팀 코드 컨벤션의 Frontend 절](../../../../docs/wiki/03-conventions/code-convention.md#frontend-vue-3--typescript)이 우선합니다. 이 문서는 그 규칙을 운영 관리 프론트엔드에 적용하는 방법만 다룹니다.

---

## 1. 컴포넌트

- **형식**: `<script setup lang="ts">`와 Composition API만 씁니다. 블록 순서는 `<script>` → `<template>` → `<style>`입니다.
- **파일 이름**: `PascalCase.vue`. 라우트 화면은 `XxxView.vue`(예: `ServiceDetailView.vue`)입니다.
- **이름은 두 단어 이상**: ESLint `vue/multi-word-component-names`를 지킵니다. shadcn-vue가 만든 `components/ui/`만 예외입니다.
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

- **shadcn-vue만 씁니다**([ADR 0004](../../../../docs/wiki/02-architecture/adr/0004-shadcn-vue-ui.md)). 필요한 컴포넌트는 이 디렉터리에서 `npx shadcn-vue@latest add <이름>`으로 추가합니다.
- **디자인 값은 화면에 쓰지 않고 참조합니다.** 값은 `assets/main.css`의 토큰 한 곳에 두고, 부품의 기본 스타일이 토큰을 참조하며, 화면은 부품만 씁니다.

  ```text
  main.css 토큰 (색, 반경, 글자 크기)  →  components/ui · common 기본 스타일  →  views
  ```

  - 글자 크기는 토큰을 씁니다: `text-body`(15), `text-caption`(13), `text-card-title`(17), `text-page-title`(26). `text-[13px]` 같은 값을 쓰지 않습니다.
  - 표는 `<TableHead>`, `<TableCell>`만 씁니다. 헤더 배경·글자·칸 간격은 `components/ui/table`의 기본 스타일에 있습니다. 화면에서는 정렬(`text-right`)이나 강조 색처럼 그 칸에만 해당하는 클래스만 넘깁니다.
  - 두 화면 이상에서 같은 클래스 묶음이 반복되면 토큰이나 부품으로 올립니다.
  - 글자 크기 토큰을 추가하면 `lib/utils.ts`의 `cn` 설정에도 이름을 등록합니다. 등록하지 않으면 `cn`이 색 클래스로 보고 지웁니다. 그래서 `cn`은 `'cn'` 패키지가 아니라 `@/lib/utils`에서 가져옵니다(ESLint가 막습니다).
- **`components/ui/`는 모든 화면에 적용되는 디자인 값만 고칩니다.** 현재 `button`의 size(32/40/48px), `table`의 기본 스타일, `textarea`의 글자 크기(`text-body`)와 `cn` 가져오기 위치(`@/lib/utils`)가 그렇습니다. 한 화면에만 필요한 모양은 `class`를 넘기거나 `components/common/`에서 감쌉니다. CLI로 다시 추가하면 수정이 덮어쓰이므로, 다시 추가할 때는 diff를 보고 디자인 값을 되살립니다.
- **스타일은 Tailwind CSS 유틸리티 클래스로 씁니다.** `<style>` 블록은 Tailwind로 표현할 수 없을 때만 `scoped`로 씁니다.
- **색은 테마 변수로만 씁니다.** `bg-primary`, `text-muted-foreground`, `border-destructive`처럼 `assets/main.css`의 변수를 쓰고, `bg-[#1a2b3c]`, `text-red-500` 같은 고정 색은 쓰지 않습니다. 다크 모드와 디자인 변경을 한 곳에서 맞추기 위해서입니다.
- **클래스 병합**은 `cn()`(`@/lib/utils`)을 씁니다. 문자열 이어 붙이기로 조건부 클래스를 만들지 않습니다.
- **아이콘**은 `@lucide/vue`만 씁니다. **폰트**는 `main.css`가 불러오는 Pretendard만 씁니다.
- **화면 문구는 한국어**로 씁니다. 상태 값(예: `RUNNING`)을 그대로 보여 주지 않고 화면 설계의 한국어 이름으로 바꿉니다.
- **접근성**: 누르는 요소는 `Button`(또는 `<button>`, `<a>`)으로 만들고, `<div @click>`을 쓰지 않습니다. 아이콘만 있는 버튼에는 `aria-label`을 붙입니다.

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
- **무엇을 테스트하나**: 화면 문구·조건부 표시·emit처럼 사용자가 보는 결과를 검증합니다. 컴포넌트 내부 변수나 shadcn-vue 컴포넌트 자체는 테스트하지 않습니다.
- **API는 실제로 호출하지 않습니다.** `api/` 모듈을 `vi.mock`으로 바꿔서 테스트합니다.
- **실행**: `npx vitest run`(1회 실행). `npm run test:unit`은 watch 모드입니다.

---

## 7. 주석

- 코드만 봐도 알 수 있는 무엇(What)은 쓰지 않고, 설계 의도와 배경인 왜(Why)를 씁니다.
- 결정 문서가 있으면 `// ADR-0004 참고`처럼 연결합니다.
- 공개 함수(`api/`, `composables/`, `lib/`에서 export하는 함수)에는 한 줄 JSDoc으로 역할을 적습니다.

---

## 미결 사항

- E2E 테스트: 팀 컨벤션은 Playwright를 정했지만 아직 설치하지 않았습니다. 처음 E2E 테스트를 쓰는 MR에서 설정과 규칙을 이 문서에 추가합니다.
