# 0024. 앱 주소는 플랫폼 머리말을 먼저 띄우고, 앱은 같은 주소의 iframe으로 보여 준다

- 상태: 제안
- 날짜: 2026-10-26
- 결정자: 팀 OS
- 관련: 서비스 접속, S15P31A406-250(에픽 S15P31A406-51), [ADR 0015](0015-envoy-gateway-nginx-static-gateway.md), [ADR 0016](0016-app-host-authentication-envoy.md), [ADR 0014](0014-gitops-deploy-repo-argocd.md), [ADR 0004](0004-shadcn-vue-ui.md)

> S15P31A406-285: 포털에서 여는 기본 경로와 프레임 허용 출처는 [ADR 0028](0028-portal-app-viewer.md)로 보완합니다. 이 문서의 머리말은 앱 주소 직접 접속에 계속 사용합니다.

## 배경

- 모든 대시보드·앱을 플랫폼 화면 안에서 보여 주기로 했습니다. 위에는 배포 포털과 같은 머리말(GS 로고와 「GSCode」, 사용자 이름·역할, 「로그아웃」, 색 띠)을 두고, 아래 본문에 앱을 iframe으로 띄웁니다. 탭 제목은 플랫폼이 앱 이름으로 정하고, 앱이 원하면 postMessage로 바꿀 수 있습니다. 탭 아이콘은 플랫폼 공통 아이콘(S15P31A406-245, S15P31A406-378부터 GS 심벌)으로 고정합니다.
- 사용자는 지금처럼 앱 주소(공개 `<도메인>.gscode.co.kr`, 확인용 `<도메인>.dev.gscode.co.kr`, 로컬 `*.gscode.localhost`)로 들어옵니다. 같은 주소에서 머리말이 열리고, iframe 안에도 같은 주소의 실제 앱이 뜹니다.
- 그래서 같은 호스트·같은 경로의 요청을 "머리말 문서"와 "앱"으로 나눠야 합니다. 앱의 정적 파일·API, 헤더를 보내지 않는 모니터링 호출(`/actuator/health`, [ADR 0021](0021-app-monitoring-service-tokens.md))은 지금처럼 앱으로 가야 합니다.
- 머리말과 앱은 같은 출처입니다. 앱 코드는 `window.parent`로 머리말 문서를 읽고 고칠 수 있으므로, 머리말은 앱이 보면 안 되는 값(플랫폼 JWT)을 가질 수 없습니다([ADR 0016](0016-app-host-authentication-envoy.md)).

## 검토한 선택지

### 문서 이동과 앱 요청을 나누는 방법

1. **브라우저의 Fetch Metadata 헤더**: 주소창 이동·새로고침·top 링크는 `Sec-Fetch-Dest: document`와 `Sec-Fetch-Mode: navigate`, iframe 문서는 `Sec-Fetch-Dest: iframe`, 스크립트·이미지는 `script`·`image`, fetch·XHR은 `empty`를 보냅니다. 페이지 스크립트는 `Sec-` 헤더를 바꿀 수 없습니다. Gateway API의 헤더·메서드 조건만으로 나눌 수 있습니다. 헤더를 보내지 않는 클라이언트(curl, 모니터링, Fetch Metadata 이전의 브라우저)는 앱으로 갑니다.
2. **주소를 나눔**(예: 플랫폼 주소 `gscode.co.kr/apps/<도메인>`에서 앱 주소를 iframe으로): 라우팅이 단순하지만 사용자가 앱 주소로 들어오지 않고, 앱 주소를 직접 열면 머리말이 없습니다. 사용자가 고른 방식이 아닙니다.
3. **쿼리·쿠키 표시**(첫 요청에 머리말을 주고, iframe 주소에 `?_frame=1`이나 쿠키를 붙임): 앱의 경로·쿼리를 바꾸거나 상태를 남깁니다. 새 탭·새로고침에서 표시가 어긋납니다.

### 바꿀 곳

1. **플랫폼 공용 리소스만**(호스트 없는 경로나 와일드카드 호스트 경로를 `gscode-gateway`에 하나 둠): 앱 차트를 고치지 않아도 되지만 동작하지 않습니다. Envoy Gateway는 호스트마다 virtual host를 만들고, 더 구체적인 호스트(앱의 정확한 주소)의 경로가 통째로 이깁니다. 404 안내 화면(S15P31A406-241)이 배포된 앱 주소로 오지 않는 것과 같은 이유입니다.
2. **Gateway 전체에 Lua·확장 필터**(EnvoyExtensionPolicy, EnvoyPatchPolicy)로 문서 요청에 직접 응답: 확장 API(`v1alpha1`)에 기대고, 머리말 화면을 Envoy 설정에 넣어야 합니다(직접 응답 본문 한도 4KB).
3. **앱의 HTTPRoute에 규칙 하나 추가**: 앱 경로 차트(배포 정의 저장소의 `gscode-routing`, 이 저장소의 기준 차트 `infra/helm/app-access`)를 고쳐야 하지만 표준 Gateway API만 씁니다.

### 머리말을 주는 곳

1. **정적 게이트웨이에 생성 파일을 둠**(404 안내 화면처럼 ConfigMap): 머리말에 사용자 이름·앱 이름(임의의 한글)이 들어가 폰트 서브셋을 미리 정할 수 없습니다. Pretendard 동적 서브셋 전체(약 3MB)는 ConfigMap 한도(1MiB)를 넘습니다.
2. **새 이미지**: 이미지 빌드·태그 관리가 하나 늘어납니다.
3. **배포 포털 이미지에 함께 넣고 정적 게이트웨이가 프록시**: 배포 포털의 빌드·폰트·shadcn-vue 컴포넌트를 그대로 씁니다. 앱 HTTPRoute는 이미 허용된(ReferenceGrant) 정적 게이트웨이만 가리킵니다.

## 결정

Fetch Metadata(선택지 1)로 나누고, 앱 HTTPRoute에 규칙을 더하며(선택지 3), 머리말은 배포 포털 이미지에 넣어 정적 게이트웨이가 프록시합니다(선택지 3).

```text
브라우저 ─ 주소창·새로고침·top 링크 (GET, Sec-Fetch-Dest: document, Sec-Fetch-Mode: navigate)
   │       └─▶ Envoy(외부 인증) ─▶ 정적 게이트웨이 8082 ─▶ 배포 포털 /_gscode/shell/  = 머리말 문서
   │
   ├─ 머리말의 JS·CSS·폰트 (/_gscode/shell/*) ─▶ 정적 게이트웨이 8082 ─▶ 배포 포털
   ├─ 머리말의 세션 조회·로그아웃 (/_gscode/auth/session, /_gscode/auth/logout) ─▶ 인증 서버
   └─ iframe(같은 경로) 문서, 앱의 정적 파일·API, 헤더 없는 호출 ─▶ Envoy(외부 인증) ─▶ 앱 pod 또는 정적 게이트웨이 80
```

### 라우팅 (앱 content HTTPRoute)

| 순서 | 조건 | 대상 |
| --- | --- | --- |
| 1 | `PathPrefix /_gscode/shell/` | 정적 게이트웨이 8082(머리말 파일) |
| 2 | `PathPrefix /` + `GET` + `Sec-Fetch-Dest: document` + `Sec-Fetch-Mode: navigate` | 정적 게이트웨이 8082(머리말 문서) |
| 3 | `PathPrefix /` | 앱(지금과 같음) |

- Gateway API 우선순위는 경로가 긴 규칙, 그다음 메서드·헤더 조건이 많은 규칙이 먼저입니다. 로그인·세션 경로(`/_gscode/auth/*`, Exact)는 별도 HTTPRoute라 이 규칙보다 먼저입니다.
- 1·2번은 쿠키·`Authorization`·회원 ID 헤더를 지우고 보냅니다. 같은 HTTPRoute라 외부 인증 정책도 그대로 붙습니다. 로그인하지 않은 주소창 이동은 지금처럼 SSO로 가고, 403·404·503은 머리말 없이 기존 오류 화면이 뜹니다.
- 3번 응답에는 `X-Frame-Options: SAMEORIGIN`(덮어씀), `Content-Security-Policy: frame-ancestors 'self'`(더함), `Vary: Sec-Fetch-Dest`(더함)를 붙입니다. 앱이 `X-Frame-Options: DENY`(Spring Security 기본값)를 보내도 머리말 안에서 열리고, 다른 사이트는 앱을 프레임에 넣지 못합니다. 앱이 보낸 CSP는 그대로 함께 적용됩니다.
- `POST` 폼 이동, `HEAD`, iframe 안의 이동은 앱으로 갑니다. 앱 안의 `target="_top"`·새 탭 링크는 다시 문서 이동이 되어 같은 경로의 머리말이 열립니다.
- Fetch Metadata가 없는 브라우저(Safari 16.4 이전 등)는 머리말 없이 앱만 봅니다. 앱 접속은 막지 않습니다.

### 머리말 화면 (`deployment/frontend/src/app-shell/`)

- 배포 포털과 따로 빌드합니다(`vite.app-shell.config.ts`, `base: /_gscode/shell/`). 앱의 `/assets`와 겹치지 않습니다. `npm run build`가 배포 포털 뒤에 `dist/_gscode/shell/`로 만들고, 배포 포털 이미지의 Nginx가 이 경로를 줍니다(해시 파일은 오래 캐시, 문서는 `no-store`).
- 배포 포털과 같은 GSC X 컴포넌트(`x-button`, `x-badge`, `x-icon`, ADR 0038)와 토큰, npm Pretendard(동적 서브셋)를 씁니다. 머리말 모양은 포털 GNB와 같은 톤(48px, primary 배경, 흰 글자)입니다. 외부 CDN을 쓰지 않습니다.
- iframe 주소는 `location.origin + 경로 + 쿼리 + 해시`입니다. 경로가 `//`로 시작해도 다른 사이트로 나가지 않고, `/_gscode/`로 시작하면 앱 첫 화면(`/`)입니다. 이 화면이 다른 프레임 안에서 열리면 iframe을 만들지 않습니다.
- iframe 안 앱이 이동하면(새 문서, `pushState`·`replaceState`, 뒤로 가기, 해시) 주소창을 `replaceState`로 같은 경로로 맞춥니다. 새로고침·주소 복사가 같은 화면을 엽니다. 기록은 브라우저가 iframe 기록으로 쌓습니다.
- `sandbox`는 쓰지 않습니다. 같은 출처에 `allow-scripts`와 `allow-same-origin`을 함께 주면 격리가 되지 않고, 빼면 다운로드·팝업·폼 같은 앱 기능이 깨집니다. 앱을 머리말로부터 격리하지 않는다는 점(같은 출처)은 아래 보안에 적었습니다.
- 탭 아이콘은 top 문서(머리말)의 것만 쓰이므로 iframe 안 앱의 아이콘은 보이지 않습니다. 머리말은 배포 포털의 `public/favicon.svg`(원본 `docs/assets/brand`)를 문서에 `data:` 주소로 넣습니다(`vite.app-shell.config.ts`의 `faviconTags`, 개발 서버와 빌드 모두). 브라우저가 아이콘 요청에 로그인 쿠키를 싣지 않으면 앱 주소의 외부 인증이 401로 막으므로 아이콘 파일을 따로 요청하지 않습니다. 오류 화면과 같은 방식이고 CSP는 `img-src 'self' data:`입니다.

### 사용자 정보와 로그아웃 (인증 서버)

머리말은 플랫폼 JWT를 받지 않습니다. 인증 서버의 앱 접근 경로에 두 개를 더했고, 앱 주소의 로그인 HTTPRoute(외부 인증 없음)가 정확한 경로·메서드만 인증 서버로 보냅니다.

| 경로 | 동작 |
| --- | --- |
| `GET /_gscode/auth/session` | 앱 요청과 같은 판정(배포 상태·호스트 쿠키·로그인 세션·권한)을 통과하면 `{appName, memberName, role, homeUrl, environment}`. `environment`는 확인용 주소면 `DEV`, 공개 주소면 `PROD`. 다른 출처의 `Origin`은 403. `no-store` |
| `POST /_gscode/auth/logout` | `Origin`이 그 앱 주소일 때만. 쿠키가 가리키는 로그인 세션을 끝내고 호스트 쿠키를 지움(204). 같은 로그인 세션의 플랫폼·다른 앱도 다음 요청부터 로그아웃 |

- 응답에는 토큰·회원 ID·이메일을 넣지 않습니다. 이름과 역할은 같은 출처의 앱 코드도 읽을 수 있습니다(회원 ID는 이미 `X-GSCode-Member-Id`로 앱에 감).
- 앱 이름·회원 이름은 머리말을 열 때(문서 이동마다 한 번)만 DB에서 읽고, 앱·회원 권한 캐시(ADR 0016) 형식은 바꾸지 않습니다.
- 로그아웃하면 플랫폼 홈(`homeUrl`, 인증 서버의 `AUTH_SUCCESS_URL` origin)으로 이동합니다.
- 확인용 주소(`<도메인>.dev.<기본 도메인>`)에서 열리면 앱 이름 오른쪽에 「Preview」 배지(`x-badge color="warning"`)를 붙입니다. 공개 주소에는 없습니다. 주소 종류는 인증 서버가 주소를 해석한 세션 응답의 `environment`로 정하고, 그 값을 받지 못하면(세션 실패·이전 인증 서버) 호스트 이름의 두 번째 레이블이 예약어 `dev`인지로 정합니다([ADR 0016](0016-app-host-authentication-envoy.md)). 앱 이름이 길어 잘려도 배지는 줄지 않습니다. 탭 제목에도 `(Preview)`를 붙입니다(아래 탭 제목).
- 세션을 읽지 못하면(앱 접근 인증이 꺼져 있거나 실패) 사용자 영역과 앱 이름을 숨기고 머리말·앱만 보여 줍니다. 로컬도 앱 접근 인증을 켜면(S15P31A406-253, 로컬 통합 테스트 3-1절) 운영처럼 이름·역할·로그아웃이 보입니다.

### 탭 제목 (postMessage)

- 탭 제목은 `<제목> | GS칼텍스`입니다. 기본 제목은 앱 이름(세션 응답의 `appName`)이고, 앱 이름을 받지 못하면 `GSCode | GS칼텍스`입니다. 이미 `| GS칼텍스`로 끝나면 두 번 붙이지 않습니다.
- 확인용 주소(Preview 배지와 같은 판단)에서는 `<제목> (Preview) | GS칼텍스`입니다(`유가 대시보드 (Preview) | GS칼텍스`, 앱 이름을 받지 못하면 `GSCode (Preview) | GS칼텍스`). 제목에 이미 `(Preview)`(대소문자 무관)가 있거나 `| GS칼텍스`로 끝나면 두 번 붙이지 않습니다. 공개 주소는 위 규칙 그대로입니다.
- 머리말을 받지 못할 때의 대체 화면(정적 게이트웨이 Nginx)은 `GSCode | GS칼텍스`이고, 호스트 이름이 확인용 주소 모양이면 `GSCode (Preview) | GS칼텍스`입니다. 대체 화면은 세션을 읽지 않으므로 호스트 이름으로만 정합니다.
- 앱은 `window.parent.postMessage({ type: 'gscode:set-title', title: '월간 보고서' }, location.origin)`으로 제목을 바꿉니다. 요청한 제목에 ` | GS칼텍스`(확인용 주소면 ` (Preview) | GS칼텍스`)를 붙여 쓰고(`월간 보고서 | GS칼텍스`), 빈 문자열이면 앱 이름으로 돌아갑니다. 머리말에는 늘 앱 이름이 보입니다.
- 이 머리말의 iframe(`event.source`)이고 같은 출처(`event.origin`)인 메시지만 받습니다. `title`은 문자열만, 제어 문자·글자 방향 문자를 지우고 공백을 줄인 뒤 80자로 자릅니다. `document.title`에만 넣고 HTML로 해석하지 않습니다.
- 앱이 새 문서로 이동해도 제목은 유지됩니다. 문서마다 제목을 정하는 앱은 화면을 열 때 다시 보냅니다.

### 정적 게이트웨이 8082

- 문서 이동은 경로와 상관없이 `APP_SHELL_ORIGIN/_gscode/shell/`(머리말 문서)을, `/_gscode/shell/*`는 같은 경로를 프록시합니다. GET·HEAD만 받고, 경로를 그대로 넘기는 요청은 정적 앱과 같은 검사(점 세그먼트·인코딩한 슬래시·겹친 슬래시는 404)를 합니다.
- `APP_SHELL_ORIGIN`: 운영 `http://deployment-frontend.gscode.svc.cluster.local:8080`, 로컬 `http://host.docker.internal:5176`(`npm run dev:app-shell`). 변수로 넘겨 요청할 때 이름을 풀므로 배포 포털이 없어도 Nginx는 시작합니다.
- 머리말 문서 응답: `Cache-Control: no-store`, `Vary: Sec-Fetch-Dest, Sec-Fetch-Mode`(같은 URL의 앱 응답과 캐시가 섞여 iframe에 머리말이 다시 뜨지 않게), `X-Frame-Options: DENY`, CSP `frame-ancestors 'none'`, 스크립트는 `<호스트>/_gscode/shell/`과 아래 대체 화면 스크립트의 해시만. 배포 포털 응답의 쿠키·캐시·보안 헤더는 버립니다.
- 배포 포털에 닿지 않으면(404·5xx) 머리말 없이 같은 경로의 앱만 iframe으로 띄우는 최소 화면을 200으로 줍니다. 배포 포털 장애가 모든 앱 접속을 막지 않습니다.

## 영향

- 배포 정의 저장소의 `charts/gscode-routing`을 고쳐야 합니다(위 라우팅 규칙과 응답 헤더, 모든 앱에 정적 게이트웨이 ReferenceGrant, `env.appShell`). 외부 인증을 켤 때 로그인 HTTPRoute에 `/_gscode/auth/session`(GET), `/_gscode/auth/logout`(POST)도 넣습니다. 이 저장소의 `infra/helm/app-access`가 기준입니다.
- 플랫폼 공용 리소스: 정적 게이트웨이에 8082 포트(Deployment·Service·NetworkPolicy), `static-gateway-env`에 `APP_SHELL_ORIGIN`.
- 배포 포털 이미지가 머리말을 함께 배포합니다. 머리말만 바꿔도 배포 포털 이미지를 새로 배포합니다.
- 같은 출처라 앱 코드는 머리말을 읽고 바꿀 수 있습니다(제목·이름 표시를 바꾸거나 로그아웃 요청). 머리말에는 앱이 보면 안 되는 값을 두지 않는 것으로 대응하고, 머리말의 표시를 앱으로부터 보호하지는 않습니다. 보호가 필요해지면 머리말을 다른 출처로 옮기는 선택지 2를 다시 검토합니다.
- iframe 안 요청이 세션 만료로 401이 되면 iframe 안에 오류 화면이 뜹니다. 새로고침하면 SSO로 다시 로그인합니다.
- 앱의 응답마다 헤더 3개가 붙습니다. `Vary: Sec-Fetch-Dest` 때문에 브라우저가 같은 파일을 목적지별로 따로 캐시할 수 있습니다.
- 확인: 렌더링한 차트 규칙을 Envoy 1.39.1로 옮긴 컨테이너 테스트(`infra/k8s/platform/tests/app-shell.test.mjs`), 머리말 단위 테스트(`AppShell.spec.ts`), 인증 서버 통합 테스트, 실제 Chrome 계열 브라우저(Edge 156)로 문서 이동·iframe(`Sec-Fetch-Dest: iframe`)·SPA 이동의 주소창 반영·top 링크·새로고침·탭 아이콘을 확인했습니다. 실제 클러스터의 Envoy Gateway 규칙 정렬과 SecurityPolicy 부착은 적용할 때 확인합니다.
