# GS 심벌 아이콘

GSCode 플랫폼(배포 포털, 운영 관리, 로컬 로그인, 인증 서버·Gateway 오류 화면, 앱 머리말)과 사용자 앱 주소(`*.gscode.co.kr`, `*.dev.gscode.co.kr`)가 모두 같은 GS 심벌 파비콘을 씁니다(S15P31A406-378).
배포 포털·운영 관리·앱 머리말의 헤더 로고도 같은 그림입니다. 「GSCode」 글자는 로고 옆에 그대로 둡니다.

## 원본

| 파일 | 내용 |
| --- | --- |
| `gs-symbol.png` | 원본. 사용자가 준 GS칼텍스 공식 CI 심벌(2026-10-29). PNG 330×342, 투명 배경 |
| `gs-symbol.ico` | 원본. 같은 심벌의 ICO(16·24·32·48·64·128·256px, 32bpp) |
| `build-icons.sh` | 원본으로 파비콘과 헤더 로고를 만들어 아래 위치에 복사하는 스크립트 |

- 벡터(SVG) 원본은 없습니다. 상표이므로 모양을 직접 그리거나 고치지 않고 받은 비트맵을 그대로 씁니다.
- 심벌을 바꿀 때는 새 공식 파일로 두 원본을 바꾸고 아래 순서로 다시 만듭니다.

## 만드는 파일과 넣는 곳

| 파일 | 내용 | 쓰는 곳 |
| --- | --- | --- |
| `favicon.ico` | `gs-symbol.ico` 그대로 | SVG 파비콘을 못 읽는 브라우저 |
| `favicon.svg` | 342×342 `viewBox` 가운데에 높이 128px로 줄인 PNG를 `data:image/png;base64`로 넣은 래퍼(약 12KB) | 최신 브라우저, 오류 화면·앱 머리말(`data:` 주소로 넣음) |
| `apple-touch-icon.png` | 180px 정사각, 흰 배경에 여백 20px을 두고 가운데 맞춤 | iOS 홈 화면(iOS는 투명 영역을 검게 칠함) |
| `src/assets/gs-symbol.png` | `favicon.svg` 안의 PNG와 같은 그림(124×128) | 배포 포털·운영 관리 헤더 로고(`GscLogo.vue`), 앱 머리말 로고 |

- 파비콘 복사 위치: `deployment/frontend/public`, `ops/frontend/public`, `tools/local-login/public`, `development-guardrail/templates/{frontend,fullstack}/frontend/public`, `infra/k8s/local/samples/static-site`, `infra/k8s/platform/static-gateway/icons`
- 헤더 로고 복사 위치: `deployment/frontend/src/assets`, `ops/frontend/src/assets`. 앱 머리말(`deployment/frontend/src/app-shell`)은 배포 포털의 `GscLogo.vue`를 같이 씁니다.
- 각 `index.html`이 세 파일을 `<link rel="icon">`, `<link rel="apple-touch-icon">`으로 연결합니다.
- 오류 화면(인증 서버 `app-errors`, Gateway 503·404 화면)과 앱 머리말은 외부 파일을 읽지 않으므로, 오류 화면 생성기와 머리말 빌드가 `deployment/frontend/public/favicon.svg`를 `data:` 주소로 넣습니다. 이 화면들의 CSP는 `img-src data:`를 허용합니다. SVG 안의 PNG도 `data:` 주소라 SVG를 이미지로 읽을 때 추가 요청이 없습니다.

## 사용자 앱 주소의 공통 파비콘

이미 만든 사용자 앱은 저장소가 사용자 소유라 템플릿을 바꿔도 아이콘이 바뀌지 않습니다. 그래서 앱 주소의 세 경로는 앱 대신 플랫폼이 응답합니다.

| 경로 | 응답 |
| --- | --- |
| `/favicon.ico`, `/favicon.svg`, `/apple-touch-icon.png` (정확히 일치) | 정적 게이트웨이의 머리말 포트(8082)가 `static-gateway-icons` ConfigMap의 파일을 줍니다. `Cache-Control: public, max-age=86400` |

- 배포된 앱 주소: 앱마다 `icons` HTTPRoute(배포 정의 저장소 `charts/gscode-routing`, 기준 차트 `infra/helm/app-access`)가 세 경로를 정적 게이트웨이로 보냅니다. 정확한 경로라 앱으로 가는 규칙보다 먼저입니다.
- 배포되지 않은 주소: 호스트 없는 `not-found` HTTPRoute(`infra/k8s/platform/gateway.yaml`)도 같은 파일을 줍니다. 아이콘 응답으로 앱 주소가 배포됐는지 알 수 없게 합니다.
- 외부 인증을 거치지 않습니다. 모든 앱에 같은 공개 파일이고 앱·DB로 요청이 가지 않으며, 쿠키·인증 헤더는 넘기지 않습니다. 브라우저가 아이콘 요청에 로그인 쿠키를 싣지 않아도 401로 막히지 않습니다.
- 한계: 앱 `index.html`이 다른 경로(예: `/icons/logo.png`, `/assets/favicon-해시.svg`)의 아이콘을 쓰면 그 경로는 덮지 않습니다. 반대로 앱이 세 경로에 자기 파일을 두어도 플랫폼 아이콘이 응답합니다.
- 앱 주소를 브라우저로 열면 탭 아이콘은 앱 머리말 문서(top)의 것이 쓰입니다. 머리말은 공통 파비콘을 `data:` 주소로 넣으므로, iframe 안 앱의 `<link rel="icon">`은 탭에 보이지 않습니다.

## 다시 만들기

Docker만 있으면 됩니다. 변환 도구(ImageMagick)는 일회용 Alpine 컨테이너에서 받아 쓰므로 프로젝트 의존성을 늘리지 않습니다.

```bash
bash docs/assets/brand/build-icons.sh
cd deployment/frontend && npm run build:error-pages   # 오류 화면에 넣은 아이콘도 바꿈
```

- `npm run check:error-pages`(CI)는 오류 화면에 넣은 아이콘이 `deployment/frontend/public/favicon.svg`와 같은지도 확인합니다.
- 정적 게이트웨이의 아이콘(`infra/k8s/platform/static-gateway/icons`)은 `gscode-gateway`를 반영할 때 함께 바뀝니다.
- 표준 템플릿의 아이콘을 바꾸면 `master` 병합 때 템플릿 저장소에 반영됩니다. 이미 만든 사용자 프로젝트의 파일은 바뀌지 않지만, 위 세 경로는 플랫폼이 응답합니다.

## Windows 설치 프로그램

`tools/start-launcher/installer/GSCode-Setup.nsi`는 `deployment/frontend/public/favicon.ico`를 설치·제거 EXE 아이콘으로 사용합니다(S15P31A406-412). CI에서 원본 ICO의 모든 크기 프레임이 EXE에 포함되는지 확인합니다.
