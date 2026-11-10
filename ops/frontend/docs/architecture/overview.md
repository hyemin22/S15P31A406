# 아키텍처 개요

> 운영 관리 프론트엔드의 폴더 구조와 책임입니다. 코딩 규칙은 [`../conventions/code.md`](../conventions/code.md), API 연동 규칙은 [`../conventions/api.md`](../conventions/api.md)를 봅니다.

## 1. 폴더 구조

```text
src/
├── main.ts              # 앱 생성, main.css·Pinia·Router·x- 컴포넌트(XComponents) 등록
├── App.vue              # 최상위 컴포넌트 (RouterView)
├── assets/main.css      # Pretendard와 x- 컴포넌트 스타일(x/styles/index.css) 불러오기
├── auth/                # 로그인 확인과 액세스 토큰(배포 포털 로그인, S15P31A406-253)
├── router/              # 라우트 정의
├── views/               # 라우트 단위 화면 (XxxView.vue)
├── components/
│   ├── x/               # x- 컴포넌트(GSC X 디자인 기준, ADR 0038). 배포 포털 원본의 복사본이라 직접 고치지 않습니다
│   ├── layout/          # 공통 레이아웃 (헤더, 왼쪽 메뉴)
│   ├── service/         # 서비스 상세의 독립된 영역(앱 DB 카드, S15P31A406-349)
│   └── common/          # 여러 화면에서 쓰는 조합 컴포넌트 (상태 배지, 요약 칸, 카드, 화면 제목, 처리 이력 타임라인, 목록 페이지 이동)와 함께 쓰는 라벨(serviceLabels.ts)
├── composables/         # useXxx.ts: 화면 로직, 서버 데이터 조회 (필요할 때 만든다)
├── api/                 # API 호출 함수와 응답 타입
├── stores/              # Pinia 스토어 useXxxStore (필요할 때 만든다)
├── lib/                 # 숫자·날짜 포맷, 마크다운 해석 등 UI 무관 유틸
└── __tests__/           # 단위 테스트
```

- 폴더는 필요해질 때 만듭니다. 빈 폴더와 빈 파일을 미리 만들지 않습니다.
- **컴포넌트는 두 화면 이상에서 쓸 때만 `components/common/`으로 뺍니다.** 화면 하나에서만 쓰는 UI(대화상자, 차트 등)는 그 view 안에 둡니다.
- 한 도메인의 컴포넌트가 여러 개 쌓이면 `components/<feature>/`(영어 단수형 kebab-case, 예: `service`, `lifecycle`)로 묶습니다. 이름은 백엔드 도메인 패키지와 맞춥니다.
- import는 `@/` 별칭(`src/`)을 씁니다. 상위 폴더로 올라가는 상대 경로(`../../`)는 쓰지 않습니다.

---

## 2. 폴더별 책임

| 폴더 | 역할 | 핵심 규칙 |
| --- | --- | --- |
| `views/` | 라우트 하나에 대응하는 화면. 데이터를 불러오고 하위 컴포넌트에 넘깁니다. | API를 직접 호출하지 않고 `composables/` 또는 `api/`의 함수를 씁니다. |
| `components/x/` | `x-` 컴포넌트와 디자인 토큰(`styles/tokens.css`), 디자인 기준(`DESIGN.md`), 아이콘 이름(`ICONS.md`). 배포 포털 `deployment/frontend/src/components/x/`의 복사본입니다. | 운영 관리 도메인을 모릅니다. 직접 고치지 않고 원본을 고친 뒤 `npm run sync:x`(배포 포털)로 복사합니다. |
| `components/layout/` | 헤더, 왼쪽 메뉴. 라우트의 부모 컴포넌트로 화면을 감쌉니다. | 메뉴 항목과 현재 위치 판단만 합니다. API를 호출하지 않습니다. 헤더 알림 배지의 읽지 않은 수(`composables/useUnreadNotificationCount`)와 사용자 메뉴의 이름·역할·로그아웃(`auth/account.ts`, 인증 서버)만 예외입니다. |
| `components/service/` | 서비스 상세 안에서 따로 불러오고 동작하는 영역. 지금은 「앱 DB」 카드(`AppDatabaseCard`, 배포 플랫폼 SQL-02·ADB-03)입니다. | 상세 화면(1,500줄)과 상태를 함께 쓰지 않는 영역이라 카드가 `api/appDatabase.ts`를 직접 부릅니다. 상세 화면은 `projectId`·앱 이름만 넘깁니다. |
| `components/common/` | `x-` 컴포넌트를 조합한, 여러 화면에서 쓰는 컴포넌트. 여러 화면이 같은 문구로 보여 줄 라벨 표(앱 타입·상태·헬스·작업, `serviceLabels.ts`)도 둡니다. | 데이터는 props로 받고, 변경은 emit으로 알립니다. API를 직접 호출하지 않습니다(응답 타입만 가져옵니다). |
| `composables/` | 화면 로직과 서버 데이터 조회 상태(로딩·오류) | 화면 하나에서만 쓰는 상태는 여기에 둡니다. |
| `api/` | HTTP 호출, 요청·응답 타입, 오류 변환 | Vue 컴포넌트·스토어·라우터를 import하지 않습니다. |
| `stores/` | 여러 화면이 함께 쓰는 클라이언트 상태(예: 로그인 사용자) | 화면 하나에서만 쓰는 상태와 서버 데이터 사본은 두지 않습니다. |
| `router/` | 경로, 라우트 이름, 화면 매핑, 로그인·관리자 확인(`auth/guard.ts`) | 관리자가 아니면 권한 없음 화면(`/forbidden`)으로 보냅니다(S15P31A406-262). 화면 검사는 편의이고 권한은 API가 403으로 판단합니다. |

---

## 3. 의존 방향

```text
views → components/layout, components/common → components/x
  ↓
composables → api
  ↓
stores
```

- 화살표 반대 방향의 import는 하지 않습니다. 예를 들어 `api/`가 `stores/`나 컴포넌트를 import하지 않습니다.
- `components/x/`와 `lib/`는 어디서든 가져다 쓸 수 있고, 이 둘은 앱 코드를 import하지 않습니다. `x-` 컴포넌트는 전역 등록되어 화면에서 import 없이 태그로 씁니다.

---

## 4. 화면과 API

화면 기획은 [화면 설계](../../../../docs/wiki/01-project/screens.md), 화면 동작은 [기능 명세서](../../../운영관리_기능명세서_v0.7.md), API는 [운영 관리 API 명세서](../../../운영관리_API명세서_v0.7.md)가 기준입니다. 화면을 추가하면 아래 표에 경로와 view를 적습니다. `api/` 함수는 모두 실제 API를 부릅니다.

| 화면 ID | 화면 | 권한 | 주요 API | 경로 | view |
| --- | --- | --- | --- | --- | --- |
| OPS-01 | 운영 현황 | 관리자 | OPS-09, OPS-01 | `/services` (`/`는 여기로 이동) | `ServiceListView.vue` |
| OPS-02 | 서비스 상세 | 관리자 | OPS-10, OPS-11, OPS-02~07, OPS-12, OPS-13 | `/services/:projectId` (앱 상세 탭은 `?view=app`) | `ServiceDetailView.vue` |
| OPS-03 | ~~비활성 서비스~~ → 운영 현황에 합침 | 관리자 | LC-01(운영 현황의 중단 카드) | `/services/inactive` → `/services?stage=STOPPED` | — |
| — | 알림 보내기 | 관리자 | NOTI-05, OPS-13 | `/notifications/send` (예전 `/notifications`는 배포 포털 내 알림으로, 포털 주소가 없으면 여기로) | `NotificationSendView.vue` |
| ADM-05 | ~~앱 관리~~ → 운영 현황에 합침 | 관리자 | 서비스 상세의 앱 상세 탭(배포 포털 앱 상세 iframe) | `/apps` → `/services` | — |
| ADM-04 | 데이터 소스 | 관리자 | DS-01~05(배포 플랫폼) | `/data-sources` | `DataSourceView.vue` |
| ADM-06 | 템플릿 관리 | 관리자 | TMPL-04·05(배포 플랫폼) | `/templates` | `TemplateManagementView.vue` |
| — | 권한 없음 | 관리자가 아닌 로그인 회원 | 없음 | `/forbidden` (운영 관리 레이아웃 밖) | `ForbiddenView.vue` |

- 운영 관리 화면은 관리자만 씁니다(S15P31A406-262). 현업자·승인자는 어느 주소로 들어와도 권한 없음 화면만 보고, 배포 포털로 가는 버튼만 있습니다. 버튼은 OPS-10의 `allowedActions`로 그립니다.
- 현업자의 연장 화면(LC-05, LC-02)을 어느 앱에 둘지는 기능 명세 미결 4입니다(기본값: 배포 포털). 정해지기 전에는 만들지 않습니다.

- **사용자 · 역할(ADM-01)**: 관리자 · USER-01~03 · USER-06(프로젝트 상한) · `/users` · `UserManagementView.vue`. 배포 포털에서 옮긴 화면입니다(S15P31A406-267). 사용자 API는 운영 관리 백엔드가 아니라 인증 서버에 있어 `api/user.ts`가 인증 서버 주소로 부릅니다([API 연동 규칙](../conventions/api.md) §1).
- **데이터 소스(ADM-04)**: 배포 포털에서 옮긴 화면입니다(S15P31A406-306). API는 배포 플랫폼 백엔드에 있지만 Gateway가 운영 관리 주소의 그 경로만 배포 플랫폼 백엔드로 보내므로 `api/dataSource.ts`가 다른 API처럼 상대 경로로 부릅니다([API 연동 규칙](../conventions/api.md) §1).
- **앱 상세 탭(예전 앱 관리 ADM-05)**: 앱 관리는 운영 현황에 합쳤습니다(S15P31A406-497). 서비스 상세의 「앱 상세」 탭(`?view=app`)이 `components/service/AppDetailFrame.vue`로 배포 포털의 앱 상세(`VITE_PORTAL_URL` + `/embed/apps/{projectId}`, 메뉴 · 헤더 없음)를 iframe에 열고, 수정 · 이관 · 삭제는 그 안에서 합니다. 포털이 앱을 지웠다고 알리면(`postMessage`, 포털 출처만 받음) 운영 현황으로 돌아갑니다. iframe 높이는 포털이 알려 준 문서 높이(`gscode:embed-height`)에 맞춰 iframe 안 스크롤 없이 페이지 전체로 스크롤하고, 포털 대화상자가 화면 안 가운데에 뜨도록 스크롤 · 창 크기 · iframe 높이 변경 · iframe load 때마다 iframe 안에서 보이는 영역(`gscode:embed-viewport`)을 포털에 보냅니다. 포털 Nginx는 `/embed/` 화면에만 운영 관리 출처를 `frame-ancestors`로 허용하므로, 포털 이미지의 `VITE_OPS_URL`이 이 운영 관리 주소와 같아야 합니다. 운영 관리 화면 자체는 `frame-ancestors 'none'`이라 어떤 프레임에도 들어가지 않습니다(S15P31A406-553).
- **템플릿 관리(ADM-06)**: 표준 템플릿의 설명 · 저장소 주소 · 상태를 고칩니다(S15P31A406-358). 같은 방식으로 `api/template.ts`가 배포 플랫폼 API를 상대 경로로 부릅니다. 이름은 앱 타입의 기준이라 읽기 전용이고, 추가 · 삭제는 화면에 두지 않습니다.
- 화면 디자인은 GSC X 디자인 기준(`src/components/x/DESIGN.md`, ADR 0038)을 따릅니다. 앱 셸은 상단 GNB(primary 배경), 왼쪽 다크 LNB, 회색 본문이고, 색은 `var(--x-*)` 시맨틱 변수와 `x-fc--` 글자색 클래스로만 씁니다. 화면에 무엇을 보여 줄지가 프로토타입과 기능 명세서에서 다르면 기능 명세서를 따릅니다(예: 서비스 상세는 9.1.3의 환경 패널·정리 박스·탭 구성).
- 백엔드 API가 아직 없는 기능은 표본 데이터를 만들지 않고 "준비 중"으로 둡니다. 서비스 상세의 활용도 탭은 OPS-05로 연결했습니다.
- 백엔드 API가 생기면 `api/` 함수 본문부터 HTTP 호출로 바꿉니다. 화면 코드는 그대로 둡니다.

---

## 미결 사항

- 헤더(GNB)는 배포 포털 헤더와 모양을 맞췄습니다(S15P31A406-266, S15P31A406-376): GS 심벌 로고(S15P31A406-378), 알림 버튼(S15P31A406-153), 이름·역할(누르면 포털 `/account`), 로그아웃(포털과 같은 인증 서버 로그아웃 뒤 포털 로그인으로 이동). 로그인을 확인하지 않는 로컬 모드에서는 사용자 메뉴를 숨깁니다.
- 알림 화면은 화면 설계(`docs/wiki/01-project/screens.md`)에 화면 ID가 없습니다. 화면 설계에 올릴지 팀과 정합니다.
- 로그인·권한에 따른 라우트 처리: S15P31A406-28(SSO), S15P31A406-29(권한 검사)에서 정합니다.
