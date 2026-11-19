# 0015. 앱 요청은 Envoy Gateway가 인증 서버로 확인하고, 정적 앱은 Nginx 정적 게이트웨이가 S3에서 제공한다

- 상태: 제안
- 날짜: 2026-10-20
- 결정자: 팀 OS
- 관련: 서비스 접속, 개발 배포 주소 제공, S15P31A406-147, S15P31A406-146, [ADR 0005](0005-static-frontend-s3-cloudfront.md), [ADR 0011](0011-promote-dev-pod-on-approval.md), [ADR 0014](0014-gitops-deploy-repo-argocd.md)

## 배경

- 모든 앱 요청은 인증 서버를 거쳐야 합니다. 개발 주소는 소유자, 승인자, 관리자만, 공개 주소는 로그인한 사내 사용자 모두 들어갈 수 있습니다(S15P31A406-146). 로그인하지 않았으면 SSO 로그인으로 보내고, 권한이 없으면 403 안내 페이지를 보여 줍니다.
- [ADR 0005](0005-static-frontend-s3-cloudfront.md)는 정적 파일을 S3에 올려 CloudFront로 제공한다고 했습니다. CloudFront는 ALB 앞에 따로 서므로, 위 인증 규칙을 정적 앱에 적용하려면 서명 쿠키나 Lambda@Edge로 인증을 한 번 더 만들어야 합니다.
- [ADR 0011](0011-promote-dev-pod-on-approval.md)은 주소 라우팅을 Ingress NGINX가 맡는다고 적었습니다. 그런데 ingress-nginx는 2025년 11월 퇴역이 발표됐고, 2026년 3월 유지보수가 끝났습니다. 쿠버네티스 프로젝트는 Gateway API로 옮기라고 권합니다.
- 요구 기술 스택에 Nginx(정적 파일 서빙, Reverse Proxy)가 있습니다.
- FE+BE 앱의 프론트엔드를 S3에 따로 올리면 FE와 BE의 버전이 둘로 나뉘고 `/api` 경로를 나눠 라우팅해야 합니다.

## 검토한 선택지

### 인증과 라우팅

1. **ingress-nginx**: `auth-url`로 바로 됩니다. 유지보수가 끝난 컨트롤러라 보안 패치를 받을 수 없습니다.
2. **NGINX Gateway Fabric**: Gateway API 구현체이고 엔진이 Nginx입니다. 외부 인증(ExternalAuth)이 아직 실험 기능이라 실험 채널 CRD를 켜야 합니다. 내부적으로 `auth_request`라서 인증 서버의 302 응답을 오류로 처리하고, SSO 로그인 이동을 따로 설정해야 합니다.
3. **Traefik**: ForwardAuth와 ingress-nginx 어노테이션 호환 모드가 있습니다. 옮길 기존 설정이 없어 호환 모드의 이점이 없습니다.
4. **Envoy Gateway**: Gateway API 구현체입니다. `SecurityPolicy`의 HTTP 외부 인증(extAuth)이 정식 기능이고, 인증 서버가 거부할 때 보낸 응답(302, 403 본문)을 그대로 사용자에게 돌려줍니다.

### 정적 파일 제공

1. **CloudFront (ADR 0005)**: 인증 경로가 ALB와 따로 생깁니다.
2. **Envoy Gateway가 S3에 직접 연결**: 구성 요소가 가장 적습니다. 외부 주소 Backend, 호스트·경로 재작성, BackendTLSPolicy를 S3에 함께 쓴 사례를 확인하지 못했고, SPA 경로 처리를 정규식 경로 규칙으로 흉내 내야 합니다.
3. **Nginx 정적 게이트웨이**: 모든 정적 앱이 함께 쓰는 Nginx 한 벌이 S3를 프록시합니다. 오래 써 온 구성이라 불확실한 부분이 없고, 요구 기술 스택의 Nginx를 그대로 씁니다.

## 결정

인증과 라우팅은 Envoy Gateway(선택지 4), 정적 파일은 Nginx 정적 게이트웨이(선택지 3)로 합니다. FE+BE 앱은 Spring Boot가 프론트엔드까지 제공합니다.

```text
사용자 → ALB → Envoy Gateway ──(1) 확인──▶ 인증 서버
                   │          ◀─(2) 허용·거부─
                   ├─(3) 허용 → 컨테이너 앱 pod
                   ├─(3) 허용 → Nginx 정적 게이트웨이 → (서명 사이드카, ADR 0054) → (VPC 엔드포인트) → S3
                   └─(3) 거부 → 인증 서버의 응답(SSO 로그인 이동, 403 안내 페이지)
```

### Envoy Gateway

- ALB가 TLS(ACM 와일드카드 인증서)를 끝내고 모든 호스트를 Envoy Gateway로 보냅니다. 앱별 주소는 ALB 규칙이 아니라 HTTPRoute가 나눕니다.
- (S15P31A406-389 추가) ALB는 보안 그룹(`inbound-cidrs`)으로 Parameter Store `/gscode/prod/network/allowed-cidrs`에 넣은 사내·운영 서버 대역에서만 받습니다. 값이 없으면 전체 공개입니다. WAF는 쓰지 않습니다. 앱 접근 인증은 그대로 둡니다.
- 사용자 앱의 HTTPRoute에는 외부 인증 `SecurityPolicy`를 붙입니다. 인증 서버는 요청 헤더(호스트, 경로, 쿠키)만 받아 허용·거부를 답하고, 요청 본문과 응답을 중계하지 않습니다.
- 허용할 때 인증 서버가 준 사용자 헤더(`X-GSCode-Member-Id` 등)만 앱으로 넘깁니다. 사용자가 보낸 같은 이름의 헤더는 HTTPRoute에서 먼저 지웁니다.
- 맞는 HTTPRoute가 없는 주소(등록되지 않은 호스트, 배포 전이거나 지운 앱의 공개·확인용 주소)는 404입니다. 빈 화면 대신 GSCode 404 안내 화면(플랫폼 소개, 「이전 페이지로」, 「플랫폼 홈으로」)을 보여 줍니다(S15P31A406-241).
  - 플랫폼 Namespace(`gscode-gateway`)에 호스트를 적지 않은 `not-found` HTTPRoute를 두고 Nginx 정적 게이트웨이의 8081 포트로 보냅니다. 호스트를 적은 HTTPRoute(앱·플랫폼 주소)가 항상 먼저입니다. Envoy Gateway 1.9.2는 호스트마다 virtual host를 만들고 호스트 없는 경로를 `*` virtual host에 두므로(`egctl x translate`로 확인), 배포된 앱 주소의 요청은 이 경로로 오지 않습니다.
  - 안내 화면만 돌려주므로 외부 인증을 붙이지 않고, 쿠키·`Authorization` 헤더를 넘기지 않습니다. 어떤 경로·메서드든 404입니다.
  - 로그인하지 않은 사람에게는 404 안내도 보여 주지 않습니다(S15P31A406-253). 브라우저의 주소창 이동(`GET` + `Sec-Fetch-Dest: document` + `Sec-Fetch-Mode: navigate`)은 같은 HTTPRoute의 앞 규칙이 표준 `RequestRedirect`(302)로 플랫폼 포털의 `/errors/404`(운영 `https://gscode.co.kr`, 로컬 `https://localhost:5173`)에 보내고, 포털이 로그인을 먼저 요구합니다. 위 안내 화면은 그 밖의 요청(스크립트·이미지·API, Fetch Metadata가 없는 클라이언트)만 받습니다([ADR 0016](0016-app-host-authentication-envoy.md#로그인하지-않으면-무엇도-보여-주지-않음-s15p31a406-253)).
  - Envoy Gateway의 `HTTPRouteFilter` `directResponse`는 쓰지 않았습니다. 확장 API(`v1alpha1`)에 기대야 하고, 화면이 약 43KB(처음에는 폰트를 넣어 약 400KB, S15P31A406-597에서 뺌)로 Envoy 직접 응답 본문의 기본 한도(`max_direct_response_body_size_bytes`, 4KB)를 넘습니다. 화면은 `deployment/frontend`의 오류 화면 생성기(`npm run build:error-pages`)가 `infra/k8s/platform/static-gateway/not-found.html`로 만들고, 플랫폼 홈 주소는 Nginx가 응답할 때 환경 값(`GSCODE_HOME_URL`)으로 넣습니다.
  - 뒤로 가기만 스크립트가 필요하므로 CSP는 `default-src 'none'`에 그 인라인 스크립트의 해시(`script-src 'sha256-…'`)만 더 엽니다. 스크립트가 없거나 이전 페이지가 없으면 버튼이 링크대로 플랫폼 홈으로 갑니다.
  - ConfigMap이 클라이언트 적용의 어노테이션 한도(256KiB)보다 커서 Argo CD가 이 ConfigMap만 서버 측 적용(`ServerSideApply=true`)으로 반영합니다.
- 앱 주소의 브라우저 문서 이동(`Sec-Fetch-Dest: document`)과 `/_gscode/shell/`은 앱 HTTPRoute의 규칙이 Nginx 정적 게이트웨이의 8082 포트(플랫폼 머리말)로 보내고, 앱은 머리말 안의 iframe으로 같은 주소에서 엽니다([ADR 0024](0024-app-shell-iframe.md), S15P31A406-250).
- 인증 서버가 응답하지 않으면 요청을 거부합니다. 인증 서버는 pod 2개 이상으로 띄웁니다.
- 플랫폼 주소(`gscode.co.kr`, `admin.gscode.co.kr`, `auth.gscode.co.kr`)도 같은 Envoy Gateway를 지나지만 외부 인증을 붙이지 않습니다. 플랫폼은 지금처럼 플랫폼 JWT로 인증하고, 배포 포털·운영 관리 화면은 로그인하지 않았으면 포털 로그인으로 보냅니다. `auth.gscode.co.kr`의 `/internal`(앱 접근 판정)은 바깥에서 정적 게이트웨이 8081의 404 안내로 보냅니다.

### Nginx 정적 게이트웨이

- 플랫폼 영역에 Deployment 하나(pod 2개)를 두고 모든 정적 앱이 함께 씁니다. 앱마다 설정을 두지 않습니다.
- 정적 앱의 HTTPRoute가 `RequestHeaderModifier`로 `X-GSCode-Static-Root: /{도메인}-{프로젝트 ID}/sha256-{digest}` 헤더를 덮어써 넣습니다. 개발 배포와 승격은 이 값만 바꿉니다([ADR 0014](0014-gitops-deploy-repo-argocd.md)).
- Nginx는 헤더 형식을 확인하고(맞지 않으면 404), 그 경로의 파일을 S3에서 가져옵니다. `/`는 `index.html`로 바꿉니다.
- S3가 403·404를 주면 `index.html`을 200으로 돌려줘 SPA 경로를 처리합니다.
- 해시가 붙은 `assets/`는 오래 캐시하고, `index.html`은 캐시하지 않습니다. S3로 보내는 요청에서 쿠키와 `Authorization` 헤더를 빼고, 응답에서 `x-amz-*` 헤더를 지웁니다.
- 게이트웨이 Service는 클러스터 안에서만 접근할 수 있게 하고, NetworkPolicy로 Envoy Gateway에서 오는 요청만 받습니다.
- 8082 포트는 앱 주소의 플랫폼 머리말입니다. 배포 포털 이미지의 `/_gscode/shell/`을 `APP_SHELL_ORIGIN`에서 프록시하고, 닿지 않으면 머리말 없이 앱만 띄우는 최소 화면을 줍니다([ADR 0024](0024-app-shell-iframe.md)).

### S3

- 정적 파일 전용 버킷을 따로 두고 비공개로 둡니다. 읽기는 S3 Gateway VPC 엔드포인트를 거친 요청만 허용하고, 쓰기는 Jenkins만 허용합니다.
  - (S15P31A406-561 변경) 읽기는 정적 게이트웨이 전용 Pod Identity 역할만 허용합니다. 운영 정적 게이트웨이는 서명 프록시 사이드카로 SigV4 서명해 읽습니다. 서명 없는 익명 읽기는 클러스터 안 어느 pod든 쓸 수 있었기 때문입니다([ADR 0054](0054-static-gateway-signed-s3-read.md)).
- S3의 "정적 웹사이트 호스팅" 기능은 쓰지 않습니다. 이 기능은 HTTPS가 없고 버킷을 공개해야 합니다. 인덱스 문서와 SPA 경로 처리는 Nginx가 맡습니다.

### FE+BE 앱

- Spring Boot가 프론트엔드 빌드 결과물을 함께 담아 제공합니다. 한 호스트의 모든 경로를 앱 pod로 보내므로 `/api` 경로를 나누지 않습니다. 컨트롤러에서 페이지를 직접 지정할 수도 있습니다.
- FE와 BE가 이미지 하나라서 버전도 하나입니다.

## 영향

- [ADR 0005](0005-static-frontend-s3-cloudfront.md)의 CloudFront와 "FE+BE 앱의 프론트엔드도 S3에서 제공" 부분을 이 ADR이 대체합니다. 정적 앱을 OCI 아티팩트로 ECR에 보관하고 S3에 올리는 부분은 유지합니다.
- [ADR 0011](0011-promote-dev-pod-on-approval.md)의 Ingress NGINX는 Envoy Gateway로 바뀝니다.
- 표준 템플릿 `fullstack`의 빌드를 바꿔야 합니다. 프론트엔드 빌드 결과물을 Spring Boot 정적 리소스에 넣고, `gscode.yaml`의 "프론트엔드는 S3·CloudFront로 제공" 설명을 고칩니다(S15P31A406-35).
- 브라우저가 앱 주소로 이동할 때는 Bearer 헤더가 붙지 않으므로, 인증 서버는 쿠키로 앱 접근을 판정해야 합니다. 이 쿠키는 플랫폼 API에 쓸 수 없는 앱 접근 전용으로 두고, 앱 pod에는 플랫폼 쿠키를 넘기지 않습니다. 사용자 앱 코드가 플랫폼 세션을 읽지 못하게 하기 위해서입니다. 쿠키 형식과 판정 규칙은 S15P31A406-146에서 정합니다.
- EKS VPC CNI의 NetworkPolicy 기능을 켜야 합니다.
- 운영 관리의 정적 앱 접근성 검사는 인증을 거치지 않도록 클러스터 안에서 정적 게이트웨이에 직접 요청하는 방식으로 할 수 있습니다. 운영 담당과 정합니다.
- 고객 요구 스택의 Nginx는 정적 게이트웨이(정적 파일 서빙, Reverse Proxy)로 충족합니다. Envoy Gateway는 인프라 계층의 인그레스 컨트롤러로 요구 스택 밖에서 골랐습니다. 멘토 확인이 필요합니다.
- Envoy Gateway가 S3에 직접 연결하는 방식은 검증했지만 쓰지 않기로 했습니다(아래 "Envoy 직접 연결 검증").

## Envoy 직접 연결 검증 (2026-10-21)

정적 게이트웨이(Nginx)를 없애고 Envoy Gateway가 S3에 직접 연결할 수 있는지, 같은 정적 파일에 두 방식을 나란히 띄워 같은 요청으로 비교했습니다(로컬 Docker Desktop Kubernetes, SeaweedFS. TLS는 공개 AWS S3 버킷과 badssl.com으로 확인).

| 항목 | Nginx (수정 전) | Envoy 직접 |
| --- | --- | --- |
| `/`, SPA 경로, 캐시 헤더, HEAD, Range, 없는 파일 404 | 통과 | 통과 |
| 경로 조작(`..`, `%2e%2e`, `%2f`, `//`)으로 다른 앱 파일 읽기 | 막힘 | 막힘 |
| 쿠키·인증 헤더가 S3로 새는지 | 안 샘 | 안 샘 |
| 한글·공백 파일 이름 | 400 | 200 |
| POST 등 다른 메서드 | S3의 XML 오류 본문 노출 | 404 |
| S3 인증서 확인 | 꺼져 있음 | 켜져 있음 |
| 처리량(작은 파일, 동시 20) | 약 300~370 rps, 평균 52~64ms | 약 1,200~1,300 rps, 평균 15~16ms |

Envoy 직접 연결은 동작하지만 다음 이유로 Nginx를 유지합니다.

- 표준 Gateway API만으로는 안 됩니다. 모든 경로 앞에 S3 경로를 붙이는 표준 필터(`ReplacePrefixMatch`, 앞부분 `/`)를 Envoy Gateway 1.9.2가 슬래시를 빼고 바꿔(`…sha256-<digest>favicon.ico`) 확장 필터 `HTTPRouteFilter`(정규식 치환)가 필요했습니다.
- Envoy Gateway 확장 API 세 개(`Backend`, `HTTPRouteFilter`, `BackendTrafficPolicy.responseOverride`, 모두 `v1alpha1`)에 기대야 하고, `Backend` API를 켜야 합니다. 버전을 올릴 때 바뀔 수 있고 다른 구현으로 옮기기 어렵습니다.
- 정적 앱마다 규칙이 8개로 늘어납니다. `ReplacePrefixMatch` 규칙에는 match를 하나만 둘 수 있어 GET과 HEAD를 나눠야 합니다.
- 아끼는 자원이 작습니다. 정적 게이트웨이 pod 2개(각 약 25MiB, CPU 요청 50m)입니다. 처리량 차이는 사내 앱 규모에서 문제가 되지 않습니다.
- 고객 요구 스택의 Nginx를 쓰는 곳이 그대로 남습니다.

검증에서 드러난 Nginx의 문제 네 가지는 고쳤습니다(`infra/k8s/platform/static-gateway/default.conf.template`).

- 디코딩된 경로 대신 요청에 들어온 인코딩된 경로를 S3로 넘깁니다. 그래서 한글·공백·`+`가 든 파일 이름이 열립니다. 이 경로는 Nginx의 경로 정리를 거치지 않으므로, 점 세그먼트(`..`, `%2e`), 인코딩한 슬래시·역슬래시, 겹친 슬래시가 든 요청은 404로 막습니다. Envoy를 거치지 않고 직접 보내도 다른 앱 경로로 나가지 않는 것을 확인했습니다.
- GET·HEAD가 아닌 요청은 S3로 보내지 않고 405로 끝냅니다.
- S3 인증서를 확인합니다(`proxy_ssl_verify`, 이미지의 CA 묶음). 자체 서명 인증서는 502로 거부하고 AWS S3에는 정상 연결합니다.
- `index.html`까지 없을 때도 S3 오류 본문 대신 `Not Found`를 주고, 404는 캐시하지 않게(`no-store`) 합니다.
