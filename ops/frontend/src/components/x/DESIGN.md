---
version: alpha
name: GSC X Components
description: >-
  Vue 3 기반 사내 업무용 컴포넌트 라이브러리(x- 접두사)의 디자인 규칙.
  조밀한 관리 화면(조회·입력·목록)을 만들 때 이 파일을 따른다.
# ─────────────────────────────────────────────────────────────
# 값 출처: 컴포넌트 샘플 페이지의 CSS 변수(:root, [data-color-theme="jade-green"])에서 추출.
# 기본 테마는 GSC Jade Green 기준이다. 다른 테마는 본문 Colors 섹션 참고.
# "매핑 추정" 주석: CSS 변수 값 자체는 실측이지만, 어느 컴포넌트 상태에 쓰이는지는 캡처를 보고 짝지은 것.
# ─────────────────────────────────────────────────────────────
colors:
  # 브랜드 (테마별로 바뀜, 아래는 jade-green)
  primary: "#12a3ab"              # --x-color-bg-primary / fg-primary / border-primary
  primary-hover: "#0f8b91"        # --x-color-bg-primary-hover
  primary-active: "#0d7278"       # --x-color-bg-primary-active
  primary-bold: "#0d7278"         # --x-color-fg-primary-bold
  primary-tint: "#e7f6f7"         # --x-color-bg-primary-tint
  primary-disabled: "#e8e8e8"     # --x-color-bg-primary-disabled
  primary-fg-disabled: "#dadada"  # --x-color-fg-primary-disabled
  on-primary: "#ffffff"           # --x-color-fg-primary-invert
  focus-primary: "#12a3ab26"      # --x-color-effect-focus-primary (포커스 링)
  # 시맨틱 (테마와 무관)
  neutral: "#8a8a8a"              # --x-color-fg-neutral
  neutral-bold: "#1a1a1a"         # --x-color-fg-neutral-bold
  neutral-bg: "#dadada"           # --x-color-bg-neutral
  error: "#dd0404"                # --x-color-fg-error / border-error
  error-bg: "#ff0000"             # --x-color-bg-error
  error-tint: "#fff2f2"           # --x-color-bg-error-tint
  serious: "#912018"              # --x-color-fg-serious / bg-serious
  serious-hover: "#7a271a"        # --x-color-fg-serious-hover
  success: "#0a8342"              # --x-color-fg-success / border-success
  success-bg: "#1ad16f"           # --x-color-bg-success
  success-tint: "#0c9a4e0d"       # --x-color-bg-success-tint
  warning: "#ffc20f"              # --x-color-fg-warning / bg-warning / border-warning
  warning-hover: "#ffa800"        # --x-color-bg-warning-hover
  warning-tint: "#fffbee"         # --x-color-bg-warning-tint
  challenge: "#eaaa08"            # --x-color-fg-challenge / bg-challenge
  challenge-hover: "#ca8504"      # --x-color-fg-challenge-hover
  challenge-tint: "#eaaa081f"     # --x-color-bg-challenge-tint
  highlight: "#dc5d03"            # --x-color-fg-highlight
  highlight-bg: "#fefbe8"         # --x-color-bg-highlight
  highlight-border: "#ca8504"     # --x-color-border-highlight
  info: "#327fd6"                 # 실측: info 배지 글자 (전용 CSS 변수 없음)
  info-tint: "#e8f2ff"            # 실측: info 배지 배경
  neutral-disabled: "#dadada"     # --x-color-fg-neutral-disabled (실측: disabled 버튼 글자·아이콘)
  # 텍스트
  text: "#000000"                 # --x-color-fg-base
  text-secondary: "#6a6a6a"       # --x-color-fg-secondary
  text-tertiary: "#667085"        # --x-color-fg-tertiary
  text-hint: "#8a8a8a"            # --x-color-fg-hint (placeholder)
  text-disabled: "#9a9a9a"        # --x-color-fg-disabled
  # 서피스
  surface: "#ffffff"              # --x-color-bg-base
  surface-secondary: "#f6f7f9"    # --x-color-bg-secondary
  surface-tertiary: "#f3f4f7"     # --x-color-bg-tertiary
  surface-quaternary: "#eef2f6"   # --x-color-bg-quaternary
  surface-disabled: "#f1f1f1"     # --x-color-bg-disabled
  surface-hover: "#f3f4f7"        # --x-color-bg-hover
  surface-selected: "#e7f6f7"     # --x-color-bg-selected (테마별)
  backdrop: "#fcfcfd"             # --x-color-bg-backdrop
  # 테두리
  border: "#e8e8e8"               # --x-color-border-base
  border-secondary: "#eaecf0"     # --x-color-border-secondary
  border-hover: "#9a9a9a"         # --x-color-border-hover
  # 버튼 전용
  button-border: "#0000004d"      # --gsc-x-button-border-base-border-color
  button-border-active: "#000000b3" # --gsc-x-button-border-base-border-color--active
  button-hover-bg: "#f1f1f1"      # --gsc-x-button-border-base-bg-color-hover
  fill: "#e8e8e8"                 # 실측: chip 배경, disabled solid 버튼·switch 배경
  link: "#4482ff"                 # 실측: hyperlink 버튼
  # 배지 전용 (실측. CSS 시맨틱 변수와 다른 내장 색)
  badge-error-text: "#fd5252"
  badge-error-bg: "#fff6f6"
  badge-warning-text: "#b66b00"
  badge-warning-bg: "#fff4e4"
  badge-success-text: "#008445"
  badge-success-bg: "#e7f6e6"
  # 앱 셸 (실측)
  gnb-bg: "#12a3ab"               # GNB 배경 = primary (테마별)
  lnb-bg: "#3c4646"               # LNB 배경 (다크 LNB)
  page-bg: "#f1f1f1"              # 메인 영역 배경
typography:
  body-md:
    fontFamily: "\"Pretendard Variable\", -apple-system, BlinkMacSystemFont, \"Apple SD Gothic Neo\", Roboto, \"Malgun Gothic\", \"맑은 고딕\", Dotum, 돋움, sans-serif"
    fontSize: 13px                # body 실측값
    fontWeight: 400
    lineHeight: 20px
  # 아래 스타일의 fontFamily는 body-md와 같다
  label-md:                       # 실측: 폼·필터 라벨, small 버튼, breadcrumb
    fontSize: 13px
    fontWeight: 500
    lineHeight: 18px
  button-md:                      # 실측: medium 버튼, 배지
    fontSize: 13px
    fontWeight: 600
    lineHeight: 20px
  nav-gnb:                        # 실측: GNB 메뉴
    fontSize: 15px
    fontWeight: 600
    lineHeight: 24px
  nav-lnb:                        # 실측: LNB 1depth 메뉴 (2depth는 body-md)
    fontSize: 14px
    fontWeight: 600
    lineHeight: 20px
  label-lg:                       # 실측: x-form 라벨
    fontSize: 14px
    fontWeight: 500
    lineHeight: 20px
  title-page:                     # 실측: 페이지 제목 (x-header h3)
    fontSize: 20px
    fontWeight: 600
    lineHeight: 24px
  title-box:                      # 실측: x-box title
    fontSize: 18px
    fontWeight: 700
    lineHeight: 28px
  # TODO: x-header h1·h2·h4~h6 글자 크기 미확인
rounded:
  none: 0px
  xs: 2px
  sm: 4px
  md: 6px
  lg: 8px
  xl: 12px
  2xl: 16px
  3xl: 20px
  full: 1000px
spacing:
  none: 0px
  2xs: 2px
  xs: 4px
  sm: 8px
  md: 12px
  lg: 16px
  lg-xl: 20px
  xl: 24px
  2xl: 28px
  3xl: 32px
  4xl: 40px
  5xl: 48px
  6xl: 64px
  7xl: 80px
  8xl: 96px
  9xl: 120px
components:
  button-border:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.neutral-bold}"   # 실측 #1a1a1a
    typography: "{typography.button-md}"
    rounded: "{rounded.sm}"              # 실측 4px
    height: 28px                         # 실측 (medium·small 공통)
    padding: 0 12px                      # 실측 medium. small은 0 8px. 아이콘이 있어도 좌우가 같다 (S15P31A406-497)
  button-border-hover:
    backgroundColor: "{colors.button-hover-bg}"
  button-border-primary:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.primary}"
  button-border-primary-active:
    textColor: "{colors.primary-active}"
  button-solid-primary:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.on-primary}"
    typography: "{typography.button-md}"
    rounded: "{rounded.sm}"              # 실측 4px
    height: 28px                         # 실측
    padding: 0 20px                      # 실측 (조회·저장 버튼)
  button-solid-primary-hover:
    backgroundColor: "{colors.primary-hover}"
  button-solid-primary-active:
    backgroundColor: "{colors.primary-active}"
  button-solid-primary-disabled:
    backgroundColor: "{colors.fill}"               # 실측 #e8e8e8
    textColor: "{colors.text-disabled}"            # 실측 #9a9a9a
  button-rounded:
    rounded: "{rounded.full}"            # 실측: 높이 28px에서 14px = 알약형
  button-borderless:
    textColor: "{colors.neutral}"        # 실측 #8a8a8a (아이콘 버튼)
  button-disabled:
    textColor: "{colors.neutral-disabled}"  # 실측 #dadada (border·borderless 공통, border는 테두리도 #dadada)
  button-border-error:
    textColor: "{colors.error}"          # 실측: 글자·테두리 #dd0404
  button-border-warning:
    textColor: "{colors.warning}"        # 실측: 글자·테두리 #ffc20f
  button-border-success:
    textColor: "{colors.success}"        # 실측: 글자·테두리 #0a8342
  button-hyperlink:
    textColor: "{colors.link}"           # 실측 #4482ff, 14px/400
  button-hyperlink-disabled:
    textColor: "{colors.text-disabled}"  # 실측 #9a9a9a
  input-default:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    typography: "{typography.body-md}"
    height: 28px                         # 실측 (medium: text-field, dropdown, date-picker 공통)
    rounded: "{rounded.sm}"              # 실측 4px
  input-readonly:
    backgroundColor: "{colors.surface-disabled}"    # 실측 #f1f1f1
    textColor: "{colors.text}"                      # 실측 검정
  input-disabled:
    backgroundColor: "{colors.surface-disabled}"    # 실측 #f1f1f1
    textColor: "{colors.text-disabled}"             # 실측 #9a9a9a
  input-essential:
    backgroundColor: "{colors.warning-tint}"        # 실측 #fffbee
    textColor: "{colors.text}"
  badge-status-primary:
    backgroundColor: "{colors.primary-tint}"        # 실측 #e7f6f7
    textColor: "{colors.primary-bold}"              # 실측 #0d7278
    rounded: "{rounded.full}"
  badge-status-error:
    backgroundColor: "{colors.badge-error-bg}"      # 실측
    textColor: "{colors.badge-error-text}"
    rounded: "{rounded.full}"
  badge-status-warning:
    backgroundColor: "{colors.badge-warning-bg}"    # 실측
    textColor: "{colors.badge-warning-text}"
    rounded: "{rounded.full}"
  badge-status-success:
    backgroundColor: "{colors.badge-success-bg}"    # 실측
    textColor: "{colors.badge-success-text}"
    rounded: "{rounded.full}"
  badge-status-info:
    backgroundColor: "{colors.info-tint}"           # 실측
    textColor: "{colors.info}"
    typography: "{typography.button-md}"            # 실측 13px 600
    rounded: "{rounded.full}"                       # 실측 14px
    height: 28px                                    # 실측 (medium)
    padding: 4px 10px                               # 실측
  badge-status-neutral:
    backgroundColor: "{colors.surface-disabled}"    # 실측 #f1f1f1
    textColor: "{colors.text-secondary}"            # 실측 #6a6a6a
    rounded: "{rounded.full}"
  segment-border-selected:
    backgroundColor: "{colors.primary}"             # 실측: 테두리도 primary
    textColor: "{colors.on-primary}"
    typography: "{typography.button-md}"
    height: 28px
    padding: 0 15px
  segment-border:
    backgroundColor: "{colors.surface}"             # 실측: 테두리 #e8e8e8
    textColor: "{colors.text}"
  segment-solid-track:
    backgroundColor: "{colors.surface-tertiary}"    # 실측 #f3f4f7
    rounded: "{rounded.md}"                         # 실측 6px
    padding: 2px
  segment-solid-selected:
    backgroundColor: "{colors.surface}"             # 실측: 회색 트랙 안 흰 알약 + 검정 글자
    textColor: "{colors.text}"
    rounded: "{rounded.sm}"                         # 실측 4px
    height: 24px
    padding: 2px 12px
  segment-solid:
    textColor: "{colors.text-tertiary}"             # 실측 #667085
  segment-borderless-selected:
    backgroundColor: "{colors.focus-primary}"       # 실측: primary 15% 투명
    textColor: "{colors.primary-bold}"              # 실측 #0d7278
    rounded: "{rounded.md}"                         # 실측 6px
  segment-borderless:
    textColor: "{colors.neutral}"                   # 실측 #8a8a8a
  card:
    backgroundColor: "{colors.surface}"             # 실측: 테두리 1.5px #eaecf0
    rounded: "{rounded.lg}"                         # 실측 8px
    padding: 16px 20px
  card-solid:
    backgroundColor: "{colors.surface-secondary}"   # 실측 #f6f7f9
  chip:
    backgroundColor: "{colors.fill}"                # 실측 #e8e8e8
    textColor: "{colors.text}"
    typography: "{typography.body-md}"
    rounded: "{rounded.full}"
    height: 28px
    padding: 0 12px
  tooltip:
    backgroundColor: "{colors.text}"                # 실측 #000 (light 옵션이면 밝은 툴팁)
    textColor: "{colors.surface-secondary}"         # 실측 #f6f7f9
    typography: "{typography.body-md}"
    rounded: "{rounded.lg}"                         # 실측 8px
    padding: 8px 12px
  switch-off:
    backgroundColor: "{colors.text-disabled}"       # 실측 #9a9a9a
    rounded: "{rounded.full}"
    height: 20px                                    # 실측 medium. labeled(xlarge)는 28px
  switch-disabled:
    backgroundColor: "{colors.fill}"                # 실측 #e8e8e8
  form-label:
    textColor: "{colors.text-secondary}"            # 실측 #6a6a6a
    typography: "{typography.label-lg}"
    height: 36px
    padding: 6px 8px 6px 15px
  filter-label:
    textColor: "{colors.text-secondary}"            # 실측 #6a6a6a
    typography: "{typography.label-md}"
    height: 28px
    padding: 4px 8px 4px 30px
---

# GSC X Components

## Overview

- Vue 3 + `<script setup lang="ts">` 환경의 사내 업무 시스템용 컴포넌트 라이브러리다. 모든 컴포넌트는 `x-` 접두사 kebab-case 태그로 쓴다 (`<x-button>`, `<x-text-field>`).
- 화면 성격: 조회 조건 → 목록 → 상세 입력으로 이어지는 **조밀한 관리 화면**. 본문 13px, 작은 radius, 연한 회색 서피스 위 흰 박스.
- 테마 5종(LEGOX, GSC Jade Green, GSC Blue, GSC Orange, GSC Green)은 **primary 계열 색만** 바꾼다. 나머지 시맨틱 색·간격·radius는 공통이다.
- 화면은 x- 컴포넌트로 먼저 만든다. 직접 CSS를 써야 할 때는 hex/px 대신 CSS 변수(`var(--x-color-*)`, `var(--x-spacing-*)`, `var(--x-radius-*)`)를 쓴다.
- 예외 2가지:
  - 전역 함수 `$alert`, `$confirm`, `$loading`, `$toast`는 `import { useGlobal } from '@/components/x'`에서 꺼낸다(`const { alert, confirm, loading, notify } = useGlobal()`).
  - 모달은 `import { modal } from '@/components/x'`의 `modal(Component, {props})`로 연다. 화면 안에 바로 두는 창은 `<x-modal v-model:open>`을 쓴다.
- 이 저장소는 사내 라이브러리를 가져올 수 없어 같은 태그·props를 `src/components/x/`에 직접 구현했다. 차이는 아래 「이 저장소의 구현」에 있다. 프로젝트 안에 기존 화면 코드가 있으면 그 방식을 우선한다.

## 이 저장소의 구현

- 등록: `main.ts`에서 `app.use(XComponents)`(`import { XComponents } from '@/components/x'`)로 모든 `x-` 컴포넌트를 전역 등록한다. 스타일은 `main.css`가 `@/components/x/styles/index.css`를 불러온다. 기본 테마는 `index.html`의 `<html data-color-theme="jade-green">`이다.
- 원본과 복사본: 원본은 배포 포털 `deployment/frontend/src/components/x/`이다. 운영 관리와 표준 템플릿의 같은 폴더는 복사본이므로 직접 고치지 않는다. 원본을 고친 뒤 `deployment/frontend`에서 `npm run sync:x`로 복사한다.
- 아이콘: 사내 아이콘 폰트 대신 `x-icon`이 이름을 Lucide 아이콘으로 바꿔 그린다. 그릴 수 있는 이름은 `icons.ts`의 대응표에 있는 것뿐이다. 필요한 이름이 없으면 `ICONS.md`에 있는 이름으로 대응표에 더한다.
- 표: 사내 `x-real-grid` 대신 같은 모양의 `x-table`(`columns`, `rows`, `checkbox`, `numbered`, `#cell-{key}` 슬롯)을 쓴다.
- 이 저장소에서 더한 것: `x-page-contents`(흰 콘텐츠 카드), `x-skeleton`(로딩 자리), `x-spinner`(영역 안 로딩 회전 아이콘, 전역 `$loading`과 같은 모양), `x-button`·`x-icon-button`의 `to`·`href`(화면 이동), `x-box`의 `align`·`justify`·`wrap`, `x-header`의 `as`·`#breadcrumb`·`#action` 슬롯, `x-badge`의 `size="small"`, `x-text-field`의 `type`·`helper-text`.
- 첨부파일 표(S15P31A406-491): `x-file-uploader`·`x-file-downloader`는 샘플의 표 형식(`table-mode`)만 만들었다. 둘 다 `x-table`(`grid`)로 파일명·파일크기를 그린다.
  - `x-file-uploader`: `v-model`(파일 목록 `XFileItem[]`), `max-total-bytes`(필수, 합계 상한), `extensions`(받을 확장자), `accept`, `placeholder`(기본 「첨부할 파일을 여기에 놓으세요.」), `disabled`, `@reject(file, 'size' | 'type')`, 노출 함수 `add(files)`(붙여 넣기 등). 위 줄에 「총 N (사용량 / 상한)」·「빼기」(체크했을 때)·「파일찾기」(border primary), 끌어다 놓기를 받는다. 서버로 올리지는 않고 화면이 올린다.
  - `x-file-downloader`: `files`, `placeholder`(기본 「첨부 파일이 없습니다.」), `@download(file)`. 파일명은 `hyperlink`이고 내려받기(인증 헤더 등)는 화면이 한다.
  - 크기 표시는 `formatFileSize()`(1024 단위, 「1.5 MB」)를 쓴다.
- 아직 없는 것: `x-auto-dropdown`, `x-auto-multi-dropdown`, `x-auto-complete`, `x-tree`, `x-tree-dropdown`, `file-upload`, `x-avatar`, `x-slider`, `x-list`, `x-file-uploader`·`x-file-downloader`의 표가 아닌 형식(`checkbox`·`append` 등 사내 props 전체). 필요하면 원본에 먼저 구현한다.
- 배치: Tailwind를 쓰지 않는다. `x-box`로 배치하고, 모자라면 화면 파일의 `<style scoped>`에서 `var(--x-*)` 변수로 쓴다.

## Colors

### 테마

테마는 루트 요소의 `data-color-theme` 속성으로 바뀐다. 속성이 없으면 LEGOX(기본)다.

| 테마 | `data-color-theme` | primary | hover | active / bold | tint (선택 배경) |
|---|---|---|---|---|---|
| LEGOX (기본) | (없음) | `#6172f3` | `#444ce7` | `#444ce7` | `#f5f8ff` |
| GSC Jade Green | `jade-green` | `#12a3ab` | `#0f8b91` | `#0d7278` | `#e7f6f7` |
| GSC Blue | `blue` | `#107af1` | `#0e68cd` | `#0b55a9` | `#e7f2fe` |
| GSC Orange | `orange` | `#f66a1b` | `#d15a17` | `#a04512` | `#fee9dd` |
| GSC Green | `green` | `#0c9a4e` | `#0a8342` | `#086433` | `#dbf0e4` |

- 다크 모드: 추출된 CSS에서 `[data-theme="dark"]`는 LNB(`.x-lnb`)와 LNB 안 버튼만 바꾼다. 본문 영역 다크 토큰은 확인되지 않았다. 실측 화면의 LNB는 다크(`#3c4646`)였고, 컴포넌트 샘플 상단의 Light Mode 버튼이 이 전환으로 보인다.

### 시맨틱 색 사용처

- **primary**: 주요 행동(solid 버튼), 선택 상태(segment, checkbox, radio, tab), 포커스 링(`--x-color-effect-focus-primary`, primary 15% 투명).
- 컴포넌트 `color` prop 값:
  - Badge / Status Badge: `primary`, `neutral`, `info`, `success`, `warning`, `error`, `serious`, `challenge`, `disabled` (9가지).
  - Button: `primary`, `neutral`, `warning`, `success`, `error` (5가지).
  - Toggle Button: `positive-color` / `negative-color`에 위 시맨틱 이름.
  - Toast: `'blue'`, `'warning'`, `'success'`, `'error'`. primary/info가 아니라 `blue`라는 이름을 쓴다.
- `info` 전용 CSS 변수는 없다. 직접 파란 계열이 필요하면 `--x-color-*-accent-blue`를 쓴다.
- 배지(status)는 CSS 시맨틱 변수와 다른 내장 색을 쓴다 (실측, Jade Green):

  | color | 글자 | 배경 |
  |---|---|---|
  | primary | `#0d7278` (primary-bold) | `#e7f6f7` (primary-tint) |
  | neutral | `#6a6a6a` | `#f1f1f1` |
  | info | `#327fd6` | `#e8f2ff` |
  | success | `#008445` | `#e7f6e6` |
  | warning | `#b66b00` | `#fff4e4` |
  | error | `#fd5252` | `#fff6f6` |
  | serious, challenge, disabled | TODO 미측정 | |

  dot 모양은 글자가 기본 검정이고 앞의 점만 색이 바뀐다.
- `highlight`(주황 글자 `#dc5d03`, 연노랑 배경 `#fefbe8`, 갈색 테두리 `#ca8504`): 강조 표시용.

### 입력 상태

| 상태 | 외형 | 관련 변수 |
|---|---|---|
| 기본 | 흰 배경, radius 4px (실측), placeholder는 `text-hint` | `--x-color-bg-base`, `--x-color-fg-hint` |
| hover | 테두리 진해짐 (추정) | `--x-color-border-hover` |
| readonly | 배경 `#f1f1f1` + 글자 검정 (실측) | `--x-color-bg-disabled` |
| disabled | 배경 `#f1f1f1` + 글자 `#9a9a9a` (실측) | `--x-color-bg-disabled`, `--x-color-fg-disabled` |
| essential | 배경 `#fffbee` (실측) + 노란 테두리 | `--x-color-bg-warning-tint`, 테두리는 `--x-color-border-warning` 추정 |
| error | 빨간 테두리 (추정), 아래에 오류 도움말 `#dd0404` (실측) | `--x-color-border-error`, `--x-color-fg-error` |

입력 테두리는 CSS `border`가 아닌 다른 방식(box-shadow 등)으로 그려져 실측되지 않았다 (TODO).

상태 외형은 컴포넌트가 prop(`readonly`, `disabled`, `essential`, `rules`)으로 알아서 그린다. 직접 색을 입히지 않는다.

### 토큰 계층

CSS 변수는 3단계다. 화면 코드에서는 **시맨틱 변수만** 쓴다.

1. 원색 팔레트: `--x-color-{gray|blue-gray|cool-gray|modern-gray|neutral-gray|iron-gray|true-gray|warm-gray|moss|green|light-green|teal|cyan|blue|light-blue|indigo|violet|purple|fuchsia|pink|rose|red|orange|yellow}-{25…900}`. 직접 쓰지 않는다.
2. 시맨틱: `--x-color-{fg|bg|border}-{base|secondary|tertiary|primary|neutral|error|serious|success|warning|challenge|highlight|disabled|hover|selected}[-hover|-active|-disabled|-tint|-bold]`.
3. 카테고리 색: `--x-color-{fg|bg|border}-accent-{red|rose|pink|fuchsia|orange|yellow|green|light-green|moss|teal|blue|light-blue|cyan|indigo|violet|purple|modern-gray}[-hover|-bold|-disabled|-tint]`. 태그·분류처럼 의미 없는 구분 색에 쓴다.
- 차트: `--q-chart-color-1` ~ `--q-chart-color-6` (blue, red, yellow, green, purple, brown) 순서로 쓴다. 각각 `-alpha50` 변형이 있다.

## Typography

- 폰트: `"Pretendard Variable"` (fallback: -apple-system, Apple SD Gothic Neo, Roboto, Malgun Gothic, Dotum, sans-serif). CSS 변수 `--x-font-family`.
- 본문 기본 13px/20px, 글자색 `--x-color-fg-base`(#000).
- 실측 굵기: 라벨·small 버튼·breadcrumb 500, medium 버튼·배지 600, LNB 1depth 14px/600, GNB 메뉴 15px/600.
- 폼·필터 라벨 글자색은 `--x-color-fg-secondary`(#6a6a6a), 도움말(helper text)은 `--x-color-fg-tertiary`(#667085), 오류 도움말은 `--x-color-fg-error`(#dd0404).
- 제목은 `x-header`의 `size`(`h1`~`h6`, 기본 `h4`)로 단계를 정한다. 직접 font-size를 주지 않는다.
  - 실측: 페이지 제목(`h3`) 20px/24px 600, `x-box` 제목 18px/28px 700. 나머지 단계는 TODO.
- 박스 단위 제목은 `x-box`의 `title`, 폼 라벨은 `x-form-item` / `x-filter-item`의 `label`을 쓴다.
- 보조 글자는 `--x-color-fg-secondary`(#6a6a6a) 또는 `--x-color-fg-tertiary`(#667085).

## Layout

- 간격 변수: `--x-spacing-{none 0 · 2xs 2 · xs 4 · sm 8 · md 12 · lg 16 · lg-xl 20 · xl 24 · 2xl 28 · 3xl 32 · 4xl 40 · 5xl 48 · 6xl 64 · 7xl 80 · 8xl 96 · 9xl 120}px`
- 컴포넌트 크기 prop 이름과 간격 변수의 대응:

  | prop 값 | 변수 | px |
  |---|---|---|
  | `xsmall` | `--x-spacing-xs` | 4 |
  | `small` | `--x-spacing-sm` | 8 |
  | `medium` | `--x-spacing-md` | 12 |
  | `large` | `--x-spacing-lg` | 16 |
  | `2xlarge`, `5xlarge` 등 | `--x-spacing-2xl`, `--x-spacing-5xl` 추정 | 28, 48 추정 (TODO 확인) |

  xsmall~large 4단계는 Box 가이드에 px 값이 명시돼 있고 변수 값과 일치한다.
- 레이아웃은 `x-box`로 만든다.
  - `auto-layout="row" | "column"`: 가로/세로 배치
  - `contents-gap`: 자식 간격
  - `gap` / `header-gap` / `footer-gap`: 박스 헤더·콘텐츠·푸터 사이 간격
- 크기 변수(높이·폭): `--x-size-base-{4xs 4 · 3xs 8 · 2xs 12 · xs 16 · xs-sm 20 · sm 24 · sm-md 28 · md 32 · lg 40 · xl 48 · 2xl 56 · 3xl 64 · 4xl 72 · 5xl 96 · 6xl 160}px`
- 아이콘 크기: `--x-size-icon-{xs 12 · sm 16 · sm-md 20 · md 24 · lg 32 · xl 40 · 2xl 48 · 3xl 56 · 6xl 80}px`
- 일반적인 페이지 구성:
  1. `x-header` (페이지/섹션 제목)
  2. `x-filter-box` + `x-filter-item` (조회 조건, 조회·초기화·접기/펼치기 내장)
  3. `x-action-bar` (총 N건, 선택 N건, 버튼) + 목록 + `x-pagination`
  4. `x-form` + `x-form-item` (상세 입력, 유효성 검사)
  5. `x-footer` (하단 버튼)
- 앱 셸 실측값 (샘플 프로그램 화면, Jade Green 테마):

  | 영역 | 값 |
  |---|---|
  | GNB (상단) | 높이 48px, 배경 primary, 메뉴 15px/600 흰색 80%, 선택 메뉴는 흰색 + 검정 30% 배경, radius 4px, padding 8px 15px |
  | LNB (좌측) | 배경 `#3c4646`(다크), 1depth 44px · 14px/600 흰색, 2depth 36px · 13px/400 흰색 80% · 검정 30% 배경, 선택 항목 배경 primary |
  | 메인 배경 | `#f1f1f1` |
  | 페이지 본문 | 좌우 padding 20px |
  | 페이지 제목 | `x-header` h3 (20px/600) + breadcrumb (13px/500, `#8a8a8a`) |
  | 조회 영역 (`x-filter-box`) | 흰 카드, radius 8px, 상하 padding 15px, 오른쪽에 초기화(border 아이콘 버튼) + 조회(solid primary) 버튼 |
  | 콘텐츠 카드 (`x-page-contents`) | 흰 배경, radius 8px, padding 16px 20px 20px, 카드 안 간격 `gap-xlarge` |
  | 카드 하단 버튼 (`x-footer` medium) | 위쪽 padding 12px |

- 컨트롤 높이: 버튼, 입력, 드롭다운, 배지, chip, 페이지네이션 모두 **28px**(`--x-size-base-sm-md`). 체크박스·라디오·solid segment 항목 24px, switch(medium) 20px, 탭 라벨 34px.
- 폼 (`x-form`): 항목 한 줄 약 37.5px, 라벨 영역 36px · 14px/500 · 왼쪽 padding 15px. 폼 위쪽에 1.5px primary 테두리가 있다 (실측: border-top).
- 조회 영역 (`x-filter-box`): 라벨 13px/500 · 왼쪽 padding 30px. 페이지 조회 영역 카드 안에서는 배경이 투명하고, 단독으로 쓰면 배경이 primary-tint(`#e7f6f7`)다 (실측). 접기/펼치기 버튼은 "상세" rounded border 버튼.
- 드롭다운 목록 (`x-menu`): 흰 배경, radius 4px, 열린 상태 테두리 1.5px primary, 항목 padding 4px 6px · radius 4px.
- 폼 그리드: `x-form`의 `cols`(열 수), `label-width`(`tiny` · `short`(기본) · `medium` · `long`). 항목은 `span`으로 여러 열을 차지한다.
- 유틸리티 클래스: `hp-` 접두사(`hp-width--fil`, `hp-width--u60`, `hp-fit`, `hp-bgc--tertiary` 등), 글자색 `x-fc--{primary|error|…}`.
- 아이콘은 OpusX 아이콘 폰트(`opusx-icon opusx-{이름}`)다. 컴포넌트 `icon` prop에는 `{이름}`만 쓴다 (예: `icon="search-md"`, `icon="star-01_solid"`). 아이콘 크기는 텍스트 버튼 안 16px, 아이콘 버튼 20px(실측).
- **아이콘 이름은 [ICONS.md](ICONS.md)에 있는 것만 쓴다.** 없는 이름은 아무것도 그려지지 않는다.

### 표준 목록 화면 (그리드 CRUD 샘플 화면 기준)

위에서 아래로 이렇게 배치한다.

1. **페이지 헤더**: 제목(`x-header` h3), 그 옆에 즐겨찾기(`star-01_solid`) · 공지 · 문서 · 새 창(`link-external-01`) 아이콘 버튼, 오른쪽 끝에 breadcrumb.
2. **조회 영역 카드** (`x-filter-box` + `x-filter-item`):
   - 한 줄에 라벨+입력 3쌍.
   - 필수 조건은 라벨 앞 빨간 `*`(`required`) + 입력에 `essential`(노란 배경).
   - 날짜 조건의 기본값은 오늘.
   - 오른쪽 끝에 초기화(border 아이콘 버튼 `refresh-ccw-01`) + 조회(solid primary) 버튼. 이 두 버튼은 `x-filter-box`에 내장돼 있다.
3. **목록 카드** (`x-page-contents`):
   - `x-action-bar`: 왼쪽 "총 N", 오른쪽에 보조 버튼 (예: 다운로드 = border small + `file-type-paper-xls` 아이콘).
   - 그리드(`x-real-grid`): 첫 열 체크박스, `No` 열, 필수 입력 열은 헤더 앞 빨간 `*`, 설명이 필요한 헤더에는 `info-circle` 아이콘, 헤더 위에 primary 색 선.
   - 데이터가 없으면 가운데 "조회된 데이터가 없습니다." + 파란 `info-circle_solid` 아이콘.
   - 필요하면 아래에 `x-pagination`, 카드 하단 `x-footer`에 등록 등의 버튼.

이 저장소에서는 그리드 대신 `x-table`로 같은 모양을 만든다. 행 편집·엑셀 다운로드처럼 RealGrid만 하는 기능은 아직 없다.

### 화면 유형별 차이 (샘플 프로그램 캡처 기준)

| 화면 유형 | 조회 영역 | 목록 카드 위쪽 (`x-action-bar`) | 목록 아래 | 비고 |
|---|---|---|---|---|
| 그리드 CRUD | 있음 | 총 N, 오른쪽에 다운로드 | 없음 | 그리드에서 바로 편집·저장하는 화면 |
| 그리드 페이징 | 있음 | 총 N | 가운데 `x-pagination`, 오른쪽 아래 등록(border primary) | |
| 메인-서브 | 있음 | 총 N | 가운데 `x-pagination`, 오른쪽 아래 등록(border primary) | 목록에서 상세(서브) 화면으로 넘어가는 구조로 보임 (TODO) |
| 엑셀 업로드 | 없음 | 총 N, 오른쪽에 엑셀 업로드 · 엑셀 양식 다운로드(border small + 엑셀 아이콘) · 저장(solid primary) | 없음 | 그리드 마지막 열이 행별 `오류메시지` |

공통 규칙 (6개 화면 모두 같음):

- 영역마다 주요 행동 하나만 solid primary다 (조회 영역의 조회, 목록의 저장). 등록은 border primary, 다운로드·업로드는 border small + 아이콘.
- 버튼은 영역의 오른쪽 끝에 모은다.
- 빈 목록 문구는 "조회된 데이터가 없습니다." (리얼그리드 기본 샘플만 "조회 결과가 없습니다").

## Elevation & Depth

- 그림자 변수는 없다. 영역은 배경 단계(`bg-base` 흰색 → `bg-secondary` → `bg-tertiary` → `bg-quaternary`)와 1px 테두리로 나눈다.
- 포커스: `--x-color-effect-focus-{primary|neutral|error|success|warning|challenge}` (해당 색 약 12~15% 투명) 링.
- 투명도: `--x-opacity-overlay` 50%, `--x-opacity-disabled` 50%, `--x-opacity-dimmed` 30%.
- 모달 등장 애니메이션 0.3s (`--x-modal-animation-duration`).

## Shapes

- radius 변수: `--x-radius-{none 0 · xs 2 · sm 4 · md 6 · lg 8 · xl 12 · 2xl 16 · 3xl 20 · full 1000}px`
- 테두리 두께: `--x-border-width-{none 0 · sm 0.5 · md 1 · lg 2 · xl 4}px`. 기본은 `md`(1px).
- `rounded` prop을 주면 알약형(`radius-full`)이 된다: `x-button`, `x-icon-button`(원형).
- 배지(status), 스위치는 알약형이다.
- Checkbox `shape`: `basic`(사각, 기본) / `circle`.
- 실측 radius:
  - 4px(`radius-sm`): 버튼, 드롭다운 목록, solid segment 항목, GNB 메뉴
  - 6px(`radius-md`): solid segment 트랙, borderless segment 항목
  - 8px(`radius-lg`): 콘텐츠 카드, 조회 영역, `x-card`, 툴팁, 카드형 리스트 항목
  - 알약형(`radius-full`): 배지, rounded 버튼(14px), chip, switch, avatar
  - 입력창(text-field, text-area): 4px. 트리 컨테이너: 6px + 1.5px `#e8e8e8` 테두리 (실측)
- 구분선(`x-divider`) 색은 `#dadada` (실측).
- 버튼 테두리는 1.5px다. border-width 토큰에 없는 값이며 컴포넌트에 내장돼 있다.

## Components

공통 규칙:

- 값 바인딩은 `v-model`. 목록형은 `:items="[{value, text}]"`이며, 키 이름이 다르면 `item-text` / `item-value`로 지정한다.
- 입력 컴포넌트 공통 상태: `readonly`, `disabled`.
- 필수 입력: 필수 표시는 `essential`(노란 강조), 유효성 검사는 `rules="required"`. 검증은 `x-form`의 ref로 `validate()`, 초기화는 `resetForm()`.
- props는 kebab-case로 쓴다 (`select-all`, `remove-button`).
- `shape="solid"`, `color="primary"`, `size="small"`, `direction="right"`처럼 **enum prop으로 쓴다.** 라이브러리는 `solid`, `primary`, `borderless`, `overlay`, `small`, `right` 같은 boolean 단축형도 지원하지만 새 코드에서는 쓰지 않는다.

### Buttons

| 컴포넌트 | 용도 | 주요 props |
|---|---|---|
| `x-button` | 일반 버튼 | `text`, `shape`: `border`(기본) · `solid` · `borderless` · `hyperlink`, `color`: primary · neutral · warning · success · error, `rounded`, `icon`(앞) · `trailing-icon`(뒤), `disabled` |
| `x-icon-button` | 아이콘만 있는 버튼 | `icon`, `shape`: `border` · `solid` · `borderless` · `overlay`, `rounded`(원형), `disabled` |
| `x-button-group` | 붙어 있는 버튼 묶음 | `items`, `disabled` |
| `x-segment-button` | 여러 옵션 중 하나 선택 (기간 선택 등) | `items`, `model-value` / `v-model`, `shape`: `border` · `solid` · `borderless`, `disabled` |
| `x-toggle-button` | 아이콘 On/Off 전환 (즐겨찾기 등) | `v-model`(boolean), `size`, `icon` 또는 `positive-icon` / `negative-icon`, `positive-color` / `negative-color`, `disabled` |
| `x-tooltip-button` | 클릭하면 툴팁 표시 (도움말 아이콘) | `text`(툴팁 내용), `shape`(기본 `borderless`), `hover`(마우스 오버로도 표시), `#anchor` 슬롯(트리거 교체) |

- 기본 border 버튼의 테두리는 검정 30% 투명(`#0000004d`), 누르면 70%, hover 배경은 `#f1f1f1`.
- color를 준 border 버튼은 글자와 테두리가 같은 색이다. disabled는 글자·테두리 `#dadada`, solid disabled는 배경 `#e8e8e8` + 글자 `#9a9a9a` (실측).
- 좌우 padding (실측): border 12px(primary는 15px), solid 20px, small 8px(solid small은 12px).
- 아이콘이 있어도(앞쪽 `icon`·뒤쪽 `trailing-icon` 모두) 좌우 padding이 같다 (사용자 결정, S15P31A406-497). 실측 화면은 왼쪽 아이콘이 있으면 왼쪽만 8px로 줄였지만 따르지 않는다.
- hyperlink는 `#4482ff` 14px/400 (실측).
- 한 영역의 주요 행동 1개만 `shape="solid" color="primary"`로 쓰고, 나머지는 기본 `border`. (샘플 화면 6개 모두 이 패턴)

### Inputs

| 컴포넌트 | 용도 | 주요 props |
|---|---|---|
| `x-text-field` | 한 줄 텍스트 | `placeholder`, `:maxlength`, `upper-case` / `lower-case`, `regex`(예: `alpha`), `#trailing` 슬롯 |
| `x-text-area` | 여러 줄 텍스트 | `rows`, `:counter`, `:maxlength`, `max-byte` + `byte-counter` |
| `x-search-field` | 검색어 입력 + 검색 | `icon="search"`, `readonly` + `enable-search` |
| `x-date-time-picker` | 날짜·시간 | `format`(표시), `value-format`(모델), `date-type="string"`, `clearable`, `confirmable`, `today`, `:min` / `:max` |
| `x-dropdown` | 단일 선택 | `items`, `placeholder`, `no-select` + `msg-no-select`("선택 없음" 항목) |
| `x-multi-dropdown` | 다중 선택 | `select-all`, `apply-btn` |
| `x-auto-dropdown` | 자동완성 단일 선택 (목록 항목만 선택 가능) | `ignore-case` |
| `x-auto-multi-dropdown` | 자동완성 다중 선택 | `select-all`, `apply-btn`, `ignore-case` |
| `x-auto-complete` | 텍스트 입력 + 목록 제안 | `items`, `no-select` (TODO: 가이드 미수령) |
| `x-tree-dropdown` | 트리 선택 | `items`(트리 데이터), `mode="multi"` (TODO: 가이드 미수령) |
| `x-drop-holder` | 임의 트리거 + 메뉴 목록 | `items`, `@click-menu`, `show-selected`, `align`, `side`(이 저장소 추가, 펼칠 쪽), default 슬롯 `{opened}` |
| `x-checkbox` | 체크 하나 | `text`, `shape`(`basic` · `circle`), `indeterminate`, `true-value` / `false-value` |
| `x-checkbox-field` | 체크박스 그룹 (다중) | `items`, `vertical`, `essential` |
| `x-radio` | 라디오 하나 | `text`, `toggle`(다시 클릭 시 해제) |
| `x-radio-field` | 라디오 그룹 (단일) | `items`, `vertical`, `essential` |
| `x-switch` | 즉시 반영되는 ON/OFF | `labeled` + `msg-on-label` / `msg-off-label`, `disabled` |

- 날짜 모델 값은 문자열로 쓴다: `date-type="string"` + `value-format="YYYYMMDD"`. 기간 선택은 picker 두 개를 `~`로 잇고 `:max` / `:min`으로 서로 제한한다.
- 즉시 반영되는 설정은 `x-switch`, 저장 버튼과 함께 제출되는 값은 `x-checkbox`를 쓴다. (TODO 확인: 가이드에 없는 권장 규칙)

### Forms & Filters

| 컴포넌트 | 용도 | 주요 props |
|---|---|---|
| `x-filter-box` | 조회 조건 영역 (조회·초기화 버튼, 접기/펼치기 내장) | 자식으로 `x-filter-item` |
| `x-filter-item` | 조회 조건 한 칸 | `label`, `required`, `label-width`, `no-label`, `span` |
| `x-form` | 입력 폼 + 유효성 검사 | `ref`(→ `validate()`, `resetForm()`), `cols`, `label-width` |
| `x-form-item` | 폼 항목 한 칸 | `label`, `required`, `info`(툴팁 설명), `span`, `lines`(긴 라벨 말줄임 줄 수), `empty` |
| `x-input-label` | 폼 밖에서 입력 앞 라벨 | 텍스트 슬롯 (TODO: 가이드 미수령) |

- 조회 조건은 `x-filter-box`, 저장할 데이터 입력은 `x-form`. 둘을 섞지 않는다. (가이드 설명에서 도출)

### Layout & Containers

| 컴포넌트 | 용도 | 주요 props / 슬롯 |
|---|---|---|
| `x-box` | 기본 레이아웃 컨테이너 | `auto-layout`, `contents-gap`, `title`, `subtext`, `bullet`, `required`, `info`, `toggleable` + `v-model`, `show-toggle-btn`, `expand-icon` / `collapse-icon`, 슬롯: `title` · `subtext` · `badge` · `action` · `default` · `footer` · `header` · `footer-area` |
| `x-header` | 페이지/섹션 제목 | `text`, `subtext`, `info`, `size`(`h1`~`h6`, 기본 `h4`) |
| `x-action-bar` | 목록 위 버튼 바 | `:total`, `:selected-count`, `description`, 슬롯: `left` · `left-button-group` · `selected` · `default`(오른쪽 버튼) |
| `x-footer` | 하단 버튼 영역 | 슬롯: `top` · `left` · `bottom` · `default` |
| `x-card` | 콘텐츠 카드 | `solid`, `clickable`, `disabled` |
| `x-divider` | 구분선 | `size`, `direction`(`horizontal` · `vertical` · `inlined`), `text`, `padding` |
| `x-tab-box` / `x-tab` | 탭 | `current-tab` / `v-model:current-tab`, `shape="underline"` + `full-label`(sub tab), `:on-tab-change`(false 반환 시 전환 취소) / `x-tab`: `value`, `label` 또는 `#label` 슬롯, `disabled` |
| `x-pagination` | 페이지 이동 | `:pagination="{totalCount, totalPages, pageIndex, pageSize}"`, `@move(page)` |
| `x-tree` | 계층 데이터 | ref로 `setData(flatList)` / `focusNode(key)`, 노드 `{name, key, parentKey, leadingIcon?, subtext?, disabled?}`, `expanded`, `checkbox`, `filter`, `expand-filtered-node`, `hide-add` · `hide-expand-collapse` · `hide-reset-select`, `no-action`, `msg-*`(i18n 문구) |

- 탭 위계: main tab(기본 shape)과 sub tab(`shape="underline" full-label`)을 구분해 쓴다.

### Display & Feedback

| 컴포넌트 | 용도 | 주요 props |
|---|---|---|
| `x-badge` | 상태·알림 표시 | `text`, `color`(9가지), 모양 `status`(알약형, 기본) 또는 `dot`(색 점 + 텍스트) |
| `x-status-badge` | `x-badge status`의 단축형 | `text`, `color` |
| `x-chip` | 태그·필터 항목 | `text`, `clickable` + `@click`, `remove-button` + `@delete`, `leading-icon` |
| `x-tooltip` | 마우스 오버 설명 | `target-id`(대상 요소 `id`), `content`, `direction`(8방향), `light`, `:arrow` |
| `x-icon` | 아이콘 | `icon` (TODO: 가이드 미수령) |
| `x-spinner` | 영역 안 로딩 표시 (이 저장소 추가). 전역 `$loading`과 같은 primary 색 회전 아이콘이며, 화면 전체를 막지 않을 때 영역 위에 겹쳐 쓴다. 움직임 줄이기 설정이면 회전을 멈춘다 | `size`(sm · md · lg(기본) · xl), `label`(화면 읽기 프로그램용 문구, 기본 「불러오는 중」) |
| `x-file-downloader` | 업로드된 파일 목록·다운로드 | `:files`, `placeholder`, `checkbox`, `table-mode` (이 저장소는 표 형식만, 위 「이 저장소의 구현」) |
| `x-file-uploader` | 클릭/드래그 업로드 | `:files`, `placeholder`, `multiple`, `append`, `checkbox`, `table-mode` (이 저장소는 표 형식만, 위 「이 저장소의 구현」) |
| `file-upload` | 업무용 첨부 (그룹·확장자·용량 검사·이력 내장) | `v-model`, `attach-group-id`(필수), `:attach-document-id`, `multiple`, `readonly` |

### Grid (`x-real-grid`, RealGrid 기반)

사용 코드는 받지 못했다. 샘플 화면으로 확인한 기능과 모양만 적는다. 이 저장소에서는 같은 모양의 `x-table`을 쓴다.

| `x-table` props | 설명 |
|---|---|
| `columns` | `[{ key, label, width?, align?, required?, info?, sortable?, nowrap?, group? }]`. `group`(이 저장소 추가)이 같은 이웃 열은 머리글 위 칸 하나로 묶는다 |
| `rows`, `row-key` | 행 배열과 행 키(문자열 키 또는 함수) |
| `checkbox` + `v-model:checked` | 첫 열 체크박스와 선택한 행 키 배열 |
| `numbered` | `No` 열 |
| `loading`, `empty-text` | 로딩 자리, 빈 목록 문구(기본 "조회된 데이터가 없습니다.") |
| `clickable-rows` + `@row-click` | 행 클릭 |
| `v-model:sort` | 정렬 `{ key, direction }` |
| `grid` | 이 저장소 추가: 칸을 세로선으로 나누고 머리글을 가운데 둔다(샘플 그리드 모양) |
| `#cell-{key}`, `#header-{key}` 슬롯 | 셀·헤더 내용 바꾸기 (`{ row, value, index }`) |

- 기본 열: 맨 앞 행 상태 열(추가·수정·삭제 표시로 추정), 체크박스 열, `No`(줄번호) 열. 셋 다 켜고 끌 수 있다.
- 행 상태 추적: 추가된·수정된·삭제된·수정되지 않은 행을 따로 꺼낼 수 있다. 전체 데이터는 삭제 포함/제외로 꺼낸다. 체크된 행, 선택된 행, 현재 행도 꺼낸다.
- 조작: 데이터 넣기(SET)·비우기, 행 추가, 체크된 행 삭제(확인 후 삭제 가능), 상태 초기화(Init), Reset(사용자 확인 후 Reset 가능), 수정 여부 확인(메시지 표시 가능), 편집 가능 여부 전환, 엑셀 다운로드.
- 셀 형식:

  | 분류 | 종류 |
  |---|---|
  | 버튼 | 기본 버튼(활성·비활성), 링크(목록조회), 엑셀 다운로드·업로드(아이콘 버튼), 검색 액션(텍스트 + 돋보기), border primary 버튼, solid primary 버튼 |
  | 값 표시 | 날짜, 파일찾기 버튼, 목록(드롭다운 값), 체크박스, status 배지, info 배지, 첨부파일 아이콘 + 텍스트 |
  | 헤더 | 필수 열 `*`, 설명 툴팁 아이콘(`info-circle`), 정렬 화살표 |
  | 링크 | 파란 밑줄 텍스트 (이름, 상세 등) |
  | 합계 | 부분합계(그룹별), 푸터 총합계 |

- 모양: 헤더는 연회색 배경 + 위쪽 primary 선, 행 높이 약 35px(실측), 셀 글자 13px, 셀 글자색 클래스 `x-fc--{primary|error|…}`, 가로·세로 스크롤바.

### 화면에는 있지만 가이드가 없는 컴포넌트

실측 화면에서 확인됐지만 사용법을 받지 못했다: `x-avatar`, `x-slider`, `x-time-picker`, `x-list` / `x-list-item`(카드형 선택 목록), `x-grouped-list`, `x-menu`, `x-helper-text`, `x-real-grid`(RealGrid 표). 사용법을 확인하기 전까지 새 코드에서 직접 쓰지 않는다 (TODO).

### Global functions & Modal

| 함수 | 용도 | 사용법 |
|---|---|---|
| `$alert` | 확인 버튼 하나짜리 알림 | `await alert(message)` |
| `$confirm` | 취소/확인 분기 | `const ok = await confirm(message)` → boolean |
| `$loading` | 비동기 작업 중 전역 로딩 | `loading(asyncFn)()` (감싼 함수를 호출해야 실행됨) |
| `$toast` | 잠깐 뜨는 피드백 | `notify(text)` 또는 `notify({text, color, icon})` |
| `modal()` | 정보 전달·입력용 팝업 | `const {result, payload, reason} = await modal(Component, {props: {size, title}})`, `size`: small · medium · large · xlarge (TODO: `x-modal` 내부 props·슬롯 `title` · `left-action` · `action` 상세 미수령) |

## Do's and Don'ts

**Do**

- x- 컴포넌트와 `x-box` 레이아웃으로 화면을 만든다.
- 직접 CSS가 필요하면 시맨틱 변수(`var(--x-color-fg-secondary)`, `var(--x-spacing-md)`, `var(--x-radius-sm)`)를 쓴다.
- primary 색은 항상 `--x-color-*-primary*` 변수로 쓴다. 테마가 바뀌면 자동으로 따라간다.
- 필수 입력에는 `essential`(표시)과 `rules="required"`(검증)를 함께 쓰고, 검증은 `x-form` ref의 `validate()`로 한다.
- 화면 문구, 특히 `x-tree`의 `msg-*`는 사내 프로젝트에서 i18n(`$t('MSG_...')`)으로 넣는다. 이 저장소는 i18n이 없어 한국어 문구를 그대로 쓴다.
- 결과에 따라 분기가 필요한 확인은 `$confirm`, 단순 피드백은 `$toast`를 쓴다.
- 모달 결과는 `result`(확인/취소)로 분기하고, 넘겨받은 값은 `payload`를 쓴다.

**Don't**

- hex 색, px 간격, 그림자를 직접 하드코딩하지 않는다. 특히 primary 색 hex(`#12a3ab` 등)를 쓰면 테마 전환이 깨진다.
- 원색 팔레트 변수(`--x-color-gray-500`, `--x-color-teal-600` 등)를 상태 표현에 쓰지 않는다. 시맨틱 변수를 쓴다.
- `x-card`에 `solid`와 `clickable`을 함께 쓰지 않는다. `disabled`는 `clickable`일 때만 의미가 있다.
- `$alert`를 정보 전달용으로 쓰지 않는다. 알림 성격에만 쓰고, 정보 전달은 모달을 쓴다. alert 내용은 5줄을 넘으면 스크롤된다.
- `x-button`에 `info` · `serious` · `challenge` 색을 쓰지 않는다 (버튼은 5색만).
- toast에 `color: 'primary'` / `'info'`를 쓰지 않는다. `'blue'`를 쓴다.
- `x-tree`에 데이터를 props로 넘기려 하지 않는다. `setData()`로 넣는다.
- 아이콘 이름을 지어내지 않는다. [ICONS.md](ICONS.md)에서 찾아 쓴다.
- 조회 조건 영역에 `x-form`을, 입력 폼에 `x-filter-box`를 쓰지 않는다.
- 한 영역에 solid primary 버튼을 여러 개 두지 않는다. (샘플 화면 기준)
- 입력의 readonly / disabled / essential / error 외형을 직접 스타일링하지 않는다. prop으로 상태를 준다.
