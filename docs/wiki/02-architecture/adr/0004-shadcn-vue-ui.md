# 0004. 프론트엔드 UI 컴포넌트로 shadcn-vue를 사용한다

- 상태: 제안
- 날짜: 2026-10-16
- 결정자: 팀 OS
- 관련: 배포 포털·운영 관리자 화면, S15P31A406-22

## 배경

배포 포털과 운영 관리자 화면(`deployment/frontend`)에는 표, 폼, 대화상자, 드롭다운, 사이드바 같은 공통 UI가 많습니다.
화면마다 컴포넌트를 직접 만들면 모양과 접근성이 들쭉날쭉해지고, AI 코딩 도구가 만든 화면도 일관성을 잃기 쉽습니다.
고객 요구 스택(Vue.js 3 + TypeScript)에는 UI 라이브러리가 정해져 있지 않으므로, 스택 밖 라이브러리를 추가하는 이 결정을 기록합니다.

## 검토한 선택지

1. **shadcn-vue** (Reka UI + Tailwind CSS v4)
   - 장점: 컴포넌트 소스를 저장소(`src/components/ui`)에 복사해 직접 고칠 수 있습니다. 접근성은 Reka UI(헤드리스)가 맡고, 테마는 CSS 변수로 바꿉니다. 소스가 저장소에 있어 AI 도구가 읽고 따라 하기 쉽습니다.
   - 단점: Tailwind CSS를 함께 도입해야 합니다. 복사한 컴포넌트는 업데이트를 직접 반영해야 합니다.
2. 패키지형 UI 라이브러리 (Vuetify, PrimeVue, Element Plus 등)
   - 장점: 설치만 하면 컴포넌트가 많습니다.
   - 단점: 라이브러리 내부를 고치기 어렵고, 디자인 커스터마이즈 비용이 큽니다. 번들이 큽니다.
3. 직접 구현
   - 장점: 의존성이 없습니다.
   - 단점: 개발 기간 안에 접근성·일관성을 갖추기 어렵습니다.

## 결정

`deployment/frontend`의 UI 컴포넌트는 **shadcn-vue**로 만듭니다.

- 스타일: Tailwind CSS v4 (`@tailwindcss/vite`), 테마 변수는 `src/assets/main.css`
- 설정: `components.json` (style `reka-nova`, base color `neutral`, 아이콘 `lucide`)
- 컴포넌트 추가: `npx shadcn-vue@2.8.2 add <component>` → `src/components/ui/<component>/`
- 폰트(Geist)는 Google Fonts 대신 `@fontsource-variable/geist`로 번들합니다(사내망에서 외부 CDN 접근을 가정하지 않음).

## 영향

- 의존성 추가: `tailwindcss`, `@tailwindcss/vite`, `reka-ui`, `class-variance-authority`, `cn`, `@lucide/vue`, `tw-animate-css`, `@fontsource-variable/geist`, `shadcn-vue`(CLI·기본 CSS, 개발 의존성)
- `src/components/ui/`는 CLI가 만든 코드입니다. 고칠 수는 있지만, 다시 `add`하면 덮어쓰므로 고친 내용은 MR에 적습니다.
- ESLint의 `vue/multi-word-component-names` 규칙은 `src/components/ui/`에서만 끕니다(`Button`처럼 한 단어 이름 사용).
- 가드레일 표준 템플릿(`guardrail/templates`)에도 같은 UI 구성을 쓸지는 따로 정합니다.
