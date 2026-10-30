# 0004. 모든 프론트엔드의 UI를 shadcn-vue로 만든다

- 상태: 대체됨(→ [0038](0038-gsc-x-design-system.md))
- 날짜: 2026-10-17
- 결정자: GSCode 팀
- 관련: 운영 관리(`ops/frontend`), 배포 포털, 가드레일 표준 템플릿

## 배경

- 고객 요구 스택은 Vue.js 3 + TypeScript까지만 정하고, UI 라이브러리는 정하지 않았습니다.
- 멘토링(10.06, 10.07)에서 "디자인 가이드 지침은 따로 없으니 UI 디자인 시스템을 시도해 봐도 된다"고 했습니다.
- 운영 관리, 배포 포털, 가드레일 템플릿으로 만든 사용자 앱이 각각 다른 UI 라이브러리를 쓰면 화면이 제각각이 되고, AI 코딩 도구에게 줄 규칙도 늘어납니다.
- 사내망(폐쇄망) 배포를 고려하면 실행 중에 외부 CDN(웹 폰트 등)에 접근하지 않아야 합니다.

## 검토한 선택지

1. **shadcn-vue** (Reka UI + Tailwind CSS): 컴포넌트 소스를 프로젝트에 복사해 직접 고칠 수 있고, 접근성은 Reka UI가 처리합니다. Tailwind CSS를 함께 써야 합니다.
2. 완성형 컴포넌트 라이브러리 (Vuetify, Element Plus, PrimeVue 등): 바로 쓸 수 있지만 라이브러리 안의 스타일을 바꾸기 어렵고, 프로젝트마다 다른 라이브러리를 고르기 쉽습니다.

## 결정

- 저장소의 **모든 프론트엔드**(운영 관리, 배포 포털, 가드레일 표준 템플릿, 샘플 대시보드)는 UI 컴포넌트를 **shadcn-vue**로 만듭니다.
- 다른 UI 컴포넌트 라이브러리와 CSS 프레임워크(Vuetify, Element Plus, PrimeVue, Naive UI, Quasar, Ant Design Vue, Bootstrap 등)는 쓰지 않습니다.
- 스타일은 Tailwind CSS v4로 작성하고, 아이콘은 shadcn-vue 기본값인 Lucide(`@lucide/vue`)를 씁니다.
- 폰트는 **Pretendard**만 씁니다. npm 패키지 `pretendard`의 폰트 파일을 빌드 결과에 함께 넣고, Google Fonts 같은 외부 웹 폰트 URL은 쓰지 않습니다.

## 영향

- 고객 요구 스택 밖의 라이브러리(Tailwind CSS, shadcn-vue, Reka UI, Lucide, Pretendard)가 추가됩니다. 고객 협의가 필요합니다.
- 컴포넌트는 `npx shadcn-vue@latest add <이름>`으로 추가하고, 생성된 `src/components/ui/` 파일은 저장소에 커밋합니다.
- shadcn-vue CLI가 `components.json`에 `font`가 있으면 Google Fonts import를 CSS에 넣습니다. 그래서 `components.json`에 `font`를 두지 않습니다.
- 가드레일 표준 템플릿과 AI 규칙 파일에 "shadcn-vue만 사용" 규칙을 넣어야 합니다.
