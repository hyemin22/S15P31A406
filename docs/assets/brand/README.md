# GSCode 아이콘

배포 포털, 운영 관리, 인증 서버의 오류 화면, 표준 템플릿으로 만든 모든 앱이 같은 아이콘을 씁니다.
지금 아이콘은 임시입니다. 바꿀 때는 원본(`gscode-icon.svg`)만 고치고 아래 순서로 다시 만듭니다.

| 파일 | 내용 |
| --- | --- |
| `gscode-icon.svg` | 원본. 배경은 플랫폼 기본 색(`--primary`, `#005eb8`), 글자 "GSC"는 흰색 선(path)이라 폰트가 필요 없습니다 |
| `build-icons.sh` | 원본으로 파비콘을 만들어 아래 위치에 복사하는 스크립트 |

## 만드는 파일과 넣는 곳

| 파일 | 크기 | 쓰는 곳 |
| --- | --- | --- |
| `favicon.svg` | 원본 그대로 | 최신 브라우저 |
| `favicon.ico` | 16·32·48px | SVG 파비콘을 못 읽는 브라우저 |
| `apple-touch-icon.png` | 180px, 모서리를 자르지 않은 정사각형 | iOS 홈 화면 (iOS가 모서리를 직접 둥글게 자름) |

- 복사 위치: `deployment/frontend/public`, `ops/frontend/public`, `tools/local-login/public`, `development-guardrail/templates/{frontend,fullstack}/frontend/public`, `infra/k8s/local/samples/static-site`
- 각 `index.html`이 세 파일을 `<link rel="icon">`, `<link rel="apple-touch-icon">`으로 연결합니다.
- 오류 화면(인증 서버 `app-errors`, Gateway 503·404 화면)은 외부 파일을 읽지 않으므로, 오류 화면 생성기가 `deployment/frontend/public/favicon.svg`를 `data:` 주소로 넣습니다. 이 화면들의 CSP는 `img-src data:`만 더 허용합니다.

## 다시 만들기

Docker만 있으면 됩니다. 변환 도구(rsvg-convert, ImageMagick)는 일회용 Alpine 컨테이너에서 받아 쓰므로 프로젝트 의존성을 늘리지 않습니다.

```bash
bash docs/assets/brand/build-icons.sh
cd deployment/frontend && npm run build:error-pages   # 오류 화면에 넣은 아이콘도 바꿈
```

- `npm run check:error-pages`(CI)는 오류 화면에 넣은 아이콘이 `deployment/frontend/public/favicon.svg`와 같은지도 확인합니다.
- 표준 템플릿의 아이콘을 바꾸면 `master` 병합 때 템플릿 저장소에 반영되고, 이미 만든 사용자 프로젝트에는 반영되지 않습니다.
