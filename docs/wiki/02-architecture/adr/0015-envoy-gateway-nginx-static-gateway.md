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
                   ├─(3) 허용 → Nginx 정적 게이트웨이 → (VPC 엔드포인트) → S3
                   └─(3) 거부 → 인증 서버의 응답(SSO 로그인 이동, 403 안내 페이지)
```

### Envoy Gateway

- ALB가 TLS(ACM 와일드카드 인증서)를 끝내고 모든 호스트를 Envoy Gateway로 보냅니다. 앱별 주소는 ALB 규칙이 아니라 HTTPRoute가 나눕니다.
- 사용자 앱의 HTTPRoute에는 외부 인증 `SecurityPolicy`를 붙입니다. 인증 서버는 요청 헤더(호스트, 경로, 쿠키)만 받아 허용·거부를 답하고, 요청 본문과 응답을 중계하지 않습니다.
- 허용할 때 인증 서버가 준 사용자 헤더(`X-GSCode-Member-Id` 등)만 앱으로 넘깁니다. 사용자가 보낸 같은 이름의 헤더는 HTTPRoute에서 먼저 지웁니다.
- 등록되지 않은 호스트는 HTTPRoute가 없으므로 404입니다.
- 인증 서버가 응답하지 않으면 요청을 거부합니다. 인증 서버는 pod 2개 이상으로 띄웁니다.
- 플랫폼 주소(`gscode.co.kr`, `admin.gscode.co.kr`, `auth.gscode.co.kr`)도 같은 Envoy Gateway를 지나지만 외부 인증을 붙이지 않습니다. 플랫폼은 지금처럼 플랫폼 JWT로 인증합니다.

### Nginx 정적 게이트웨이

- 플랫폼 영역에 Deployment 하나(pod 2개)를 두고 모든 정적 앱이 함께 씁니다. 앱마다 설정을 두지 않습니다.
- 정적 앱의 HTTPRoute가 `RequestHeaderModifier`로 `X-GSCode-Static-Root: /{도메인}-{프로젝트 ID}/sha256-{digest}` 헤더를 덮어써 넣습니다. 개발 배포와 승격은 이 값만 바꿉니다([ADR 0014](0014-gitops-deploy-repo-argocd.md)).
- Nginx는 헤더 형식을 확인하고(맞지 않으면 404), 그 경로의 파일을 S3에서 가져옵니다. `/`는 `index.html`로 바꿉니다.
- S3가 403·404를 주면 `index.html`을 200으로 돌려줘 SPA 경로를 처리합니다.
- 해시가 붙은 `assets/`는 오래 캐시하고, `index.html`은 캐시하지 않습니다. S3로 보내는 요청에서 쿠키와 `Authorization` 헤더를 빼고, 응답에서 `x-amz-*` 헤더를 지웁니다.
- 게이트웨이 Service는 클러스터 안에서만 접근할 수 있게 하고, NetworkPolicy로 Envoy Gateway에서 오는 요청만 받습니다.

### S3

- 정적 파일 전용 버킷을 따로 두고 비공개로 둡니다. 읽기는 S3 Gateway VPC 엔드포인트를 거친 요청만 허용하고, 쓰기는 Jenkins만 허용합니다.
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
- Envoy Gateway가 S3에 직접 연결하는 방식이 검증되면 정적 게이트웨이를 없앨 수 있습니다. 그때는 Nginx 요구사항 충족 근거를 다시 정합니다.
