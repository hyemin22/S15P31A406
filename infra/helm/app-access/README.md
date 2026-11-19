# 앱 주소 접근 제어

S15P31A406-146. 배포 산출물의 Service 위에 개발 또는 공개 주소와 외부 인증 정책을 붙입니다.
앱 Deployment·S3 서빙·Argo CD release 생성은 147번에서 연결합니다.

S15P31A406-173에서는 Authorization을 외부 인증 서버에 전달합니다. 로그인 쿠키가 없는 모니터링 호출은 호출자별 서비스 토큰으로 정확한 `GET /actuator/health` 또는 `GET /actuator/prometheus`만 허용하며 쿼리·다른 메서드는 차단합니다. 개발·공개 주소에 같은 정책을 적용하고 인증 없는 actuator 라우트를 추가하지 않습니다. 앱으로는 정리된 Cookie·Authorization·회원 ID를 전달합니다. 토큰 생성 주체와 Secret 주입·교체는 [인증 서버 README](../../../auth/README.md#앱-모니터링-서비스-토큰-173번)를 따릅니다.

## 사전 조건

- Envoy Gateway 1.9.2와 대응 Gateway API·SecurityPolicy·BackendTrafficPolicy CRD를 사용합니다. HTTP extAuth의 `statusOnError`와 응답 교체의 `source: Local`이 필요합니다.
- `infra/kubernetes/app-access/`의 Gateway·ReferenceGrant·NetworkPolicy를 운영 환경에 맞게 검토합니다. 공유 인프라 적용은 사람의 확인이 필요합니다.
- gscode-platform·gscode-apps 네임스페이스에 `gscode.io/app-routing=enabled` 레이블을 설정합니다. 앱 Pod에는 `gscode.io/protected-app=true`, 인증 Pod에는 `app.kubernetes.io/name=auth`가 필요합니다.
- auth·앱 Service는 ClusterIP이고, gateway 데이터 plane Pod는 gscode-gateway 네임스페이스에 있어야 합니다. 기존의 다른 Ingress·LoadBalancer·허용 NetworkPolicy로 우회할 수 없어야 합니다.
- 개발 주소는 `{domain}.dev.{baseDomain}`, 공개 주소는 `{domain}.{baseDomain}`입니다. `dev`는 예약어이며 `-dev`로 끝나는 앱 이름은 허용합니다.
- ALB 인증서는 기본 도메인·`*.{baseDomain}`·`*.dev.{baseDomain}`을 포함해야 합니다. `infra/terraform/platform/dns.tf`의 SAN 설정을 사용하며 실제 인증서 갱신·공유 인프라 적용은 사람 확인 후 수행합니다.
- ALB가 HTTPS를 종료하고 Host를 보존하여 Gateway의 8080 포트로 보냅니다. ALB HTTP 리스너는 HTTPS로 이동시킵니다. 인증 서버의 백엔드 포트도 실제 Service와 맞춥니다.
- auth DB 계정에는 기존 member 권한과 app SELECT 권한에 더해 `app_daily_access`의 SELECT·INSERT·UPDATE 권한이 필요합니다. UPSERT가 기존 `last_accessed_at`을 읽으므로 INSERT·UPDATE만으로는 부족합니다. 공유 스키마를 먼저 적용하고 테이블이 있는 동일 DB를 연결합니다. `AUTH_APP_ACCESS_ENABLED=true`, `SERVICE_BASE_DOMAIN`, `AUTH_PUBLIC_ORIGIN`을 맞춥니다. 도메인·authOrigin 설정이 서로 다르면 서버가 시작되지 않습니다.
- `auth.port`는 인증 Service의 포트(기본 8080), `NetworkPolicy`의 포트는 인증 Pod의 수신 포트(기본 8082)입니다. Service의 `targetPort`도 Pod 포트로 맞춥니다. `SERVER_PORT`를 바꾸면 NetworkPolicy·Service targetPort도 함께 맞춰야 합니다.
- 인증 서버는 HttpSession을 쓰지 않습니다. Entra 로그인 진행 정보는 JWE 쿠키에 있어 여러 replica에서도 세션 고정이 필요 없습니다([ADR 0060](../../../docs/wiki/02-architecture/adr/0060-oidc-login-state-jwe-cookie.md)). 운영 replica 수는 `platform-apps` 차트의 `replicas.auth`입니다.

## 로컬 정적 검증

설치는 하지 않고 다음 명령으로 차트만 검증할 수 있습니다.

```sh
helm lint infra/helm/app-access --set domain=sales --set backend.name=sales-release
helm template sales-dev infra/helm/app-access --namespace gscode-apps --set domain=sales --set backend.name=sales-release
helm template sales-public infra/helm/app-access --namespace gscode-apps --set domain=sales --set backend.name=sales-release --set environment=public
```

출력은 content HTTPRoute·로그인 HTTPRoute·공통 파비콘 HTTPRoute·content에만 붙는 SecurityPolicy·503 응답용 BackendTrafficPolicy·HTML ConfigMap입니다.

공통 파비콘 HTTPRoute(`<release>-icons`, S15P31A406-378)는 `/favicon.ico`, `/favicon.svg`, `/apple-touch-icon.png`(정확히 일치)만 `shell`(정적 게이트웨이 8082)로 보내 앱 파일 대신 플랫폼 GS 심벌을 줍니다. 모든 앱에 같은 공개 파일이라 외부 인증을 붙이지 않고 Cookie·Authorization·회원 ID 헤더를 지웁니다. 앱 `index.html`이 다른 경로의 아이콘을 쓰면 덮지 않습니다([`docs/assets/brand`](../../../docs/assets/brand/README.md#사용자-앱-주소의-공통-파비콘)).

content HTTPRoute에는 플랫폼 머리말 규칙이 있습니다([ADR 0024](../../../docs/wiki/02-architecture/adr/0024-app-shell-iframe.md)). `GET` + `Sec-Fetch-Dest: document` + `Sec-Fetch-Mode: navigate`(브라우저의 문서 이동)와 `/_gscode/shell/`은 `shell`(정적 게이트웨이 8082)로, 나머지는 앱으로 갑니다. 앱 응답에는 `X-Frame-Options: SAMEORIGIN`, `Content-Security-Policy: frame-ancestors 'self'`, `Vary: Sec-Fetch-Dest`가 붙습니다. 앱 문서(`Sec-Fetch-Dest: iframe`, 머리말로 가지 않는 `Sec-Fetch-Dest: document`, 예: 폼 POST)는 따로 규칙을 두어 `Cache-Control: no-store`로 덮어씁니다(S15P31A406-424). 템플릿 앱처럼 `Cache-Control` 없이 `Last-Modified`만 주는 문서는 브라우저가 휴리스틱으로 캐시해, 공개 범위가 바뀐 뒤에도 외부 인증을 거치지 않고 포털 앱 보기에 이전 화면을 띄웠기 때문입니다. 정적 파일·API는 앱의 캐시 설정을 그대로 둡니다. 로그인 HTTPRoute는 `/_gscode/auth/start`·`callback`(GET)과 머리말의 `/_gscode/auth/session`(GET)·`/_gscode/auth/logout`(POST)만 인증 서버로 보냅니다. 앱 Namespace에서 `gscode-gateway`의 `static-gateway` Service를 가리키므로 ReferenceGrant가 필요합니다(`infra/kubernetes/app-access/reference-grant.yaml`). 배포 정의 저장소의 `charts/gscode-routing`도 같은 규칙을 씁니다. 라우팅 동작은 `node --test infra/k8s/platform/tests/app-shell.test.mjs`가 이 차트를 렌더링해 확인합니다.
개발·공개 주소는 각각 별도 release로 생성합니다. content 대상만 바꾸어 승격하며 로그인 경로는 계속 auth를 가리킵니다.

## 인증 장애 화면과 컨테이너 검증

인증 서버의 5xx·연결 실패는 `statusOnError: 503`으로 차단합니다. `source: Local`인 503만 생성된 공통 화면으로 교체하고 권한 거부 403·앱 자체 503은 유지합니다. 화면과 스타일은 ConfigMap에 포함되며(글꼴 파일은 넣지 않고 기기 글꼴로 표시, S15P31A406-597) 인증 서버·앱·DB·Redis로 추가 요청하지 않습니다.

- 화면 변경 후 deployment/frontend에서 `npm run build:error-pages`를 실행합니다. 인증 서버 리소스와 차트 `files/503.html`을 함께 커밋하며 `npm run check:error-pages`로 일치 여부를 검사합니다.
- `platformOrigin`은 플랫폼 홈 링크의 HTTPS origin입니다. 비워 두면 `https://{baseDomain}`이며 경로·사용자 정보·쿼리를 허용하지 않습니다.
- Envoy의 본문 포맷 문자열을 위해 생성한 파일의 `%`는 `%%`입니다. 브라우저 응답에서는 원래 문자로 돌아옵니다.

Node 24·Docker·Helm이 있는 환경에서 저장소 루트에서 실행합니다. 명령이 PATH에 없으면 `DOCKER_BINARY`·`HELM_BINARY`에 실행 파일의 절대 경로를 지정합니다.

```sh
node --test infra/helm/app-access/tests/verify.mjs
```

이 테스트는 전용 Envoy 1.39.1 컨테이너를 만들고 종료 시 제거합니다. 개발·공개 정책의 Authorization 전달·정리 설정과 실제 프록시의 헤더 덮어쓰기, 인증 허용·403·인증 5xx·인증 연결 실패·앱 자체 503을 검증하며, 공유 Kubernetes 리소스나 기존 컨테이너는 변경하지 않습니다. 토큰별 경로·메서드 검증은 인증 서버의 AppServiceTokenTests와 AppAccessIntegrationTests에서 수행합니다. Gateway 컨트롤러의 CRD 검증·정책 부착은 실제 클러스터 검증 대상으로 남습니다.

## 적용 전 확인

- Gateway·HTTPRoute의 Accepted/ResolvedRefs 및 SecurityPolicy의 Accepted 상태를 확인합니다.
- 비로그인 문서 요청은 앱 start → 중앙 SSO → 원래 경로로 복귀해야 합니다. API 미인증 요청은 401이어야 하며, fetch·XHR이나 `Accept: application/json` 요청은 짧은 JSON 401을 받아야 합니다(S15P31A406-405, 이를 위해 `Accept`를 외부 인증에 전달). 중지·미배포 앱 주소도 로그인하지 않았으면 먼저 로그인으로 가고, 로그인한 뒤에 404를 받아야 합니다(S15P31A406-253).
- 소유자·승인자·관리자·다른 현업자 및 중지·미배포 앱의 개발·공개 주소를 각각 확인합니다.
- Envoy가 쿠키·Authorization을 인증 서버에만 전달하고 앱에는 정리한 Cookie와 검증한 회원 ID만 전달하는지 확인합니다.
- DB·Redis 또는 인증 서버를 사용할 수 없을 때 우회하지 않고 5xx가 나오는지 확인합니다.
- 로그아웃 후 다른 앱·탭의 다음 요청도 거부되는지 확인합니다. 앱 URL의 상태·코드·쿠키는 접근 로그·APM에 수집하지 않습니다.
- 보호하지 않은 서비스 포트·정적 버킷·기존 Ingress 경로로 직접 접근할 수 없어야 합니다.

실제 클러스터 검증은 이 차트의 정적 검증이나 MockMvc 테스트로 대체하지 않습니다.

참고: [Envoy 외부 인증](https://gateway.envoyproxy.io/docs/tasks/security/ext-auth/), [SecurityPolicy API](https://gateway.envoyproxy.io/docs/api/extension_types/#extauth), [설계 결정](../../../docs/wiki/02-architecture/adr/0016-app-host-authentication-envoy.md).

## 포털 본문에서 앱 열기 (S15P31A406-285)

앱 콘텐츠는 같은 출처의 머리말과 정확한 `platformOrigin`에서만 iframe으로 열립니다. 빈 값은 `https://{baseDomain}`이며 로컬은 `https://localhost:5173`을 지정합니다. 콘텐츠 라우트가 X-Frame-Options를 제거하고 frame-ancestors CSP를 **추가**하며, 앱 자체 CSP는 보존합니다. 실제 배포 정의 저장소 `charts/gscode-routing`에도 같은 변경이 필요합니다. 포털 JWT는 앱에 전달하지 않고 기존 앱 호스트 인증을 사용합니다. 운영 인증과 로컬 쿠키의 차이는 [ADR 0028](../../../docs/wiki/02-architecture/adr/0028-portal-app-viewer.md)을 따릅니다.
