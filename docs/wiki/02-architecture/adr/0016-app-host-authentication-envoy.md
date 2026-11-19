# 0016. 앱 주소는 Envoy 외부 인증과 호스트 전용 브라우저 세션으로 보호한다

- 상태: 제안 (구현 포함, 공유 인프라 적용 전 팀 검토). 「회원 권한은 DB에서 읽음(S15P31A406-548)」 절은 🔄 [0059](0059-auth-decision-member-memory-cache.md)로 대체됨
- 날짜: 2026-10-21
- 관련: S15P31A406-146, S15P31A406-147, S15P31A406-253, ADR 0007·0008·0011

## 배경

플랫폼 프론트의 메모리에 있는 Bearer JWT는 앱 URL을 주소창이나 새 탭에서 열 때 전달되지 않습니다.
부모 도메인의 인증 쿠키를 모든 앱에 보내면 사용자 앱이 다른 앱의 자격 증명을 탈취할 수 있습니다.
출처별 Web Locks도 서로 다른 프론트 출처에서 같은 Refresh 쿠키를 동시에 회전하는 문제는 막지 못합니다.

## 결정

- 요청은 ALB(TLS 종료) → Envoy Gateway → 사용자 앱으로 전달합니다. Envoy는 각 요청에서 인증 서버의 HTTP 외부 인증 결과가 200일 때만 전달합니다. 인증 장애·타임아웃은 차단합니다.
- 중앙 인증 호스트와 각 앱 호스트는 각각 독립적인 `__Host-gscode_browser` 쿠키를 사용합니다. HttpOnly·Secure·SameSite=Lax·Path=/이며 Domain 속성을 설정하지 않습니다.
- 쿠키 값은 256비트 난수입니다. Redis에는 SHA-256 해시를 키로 로그인 세션 ID·회원 ID·호스트·절대 만료를 저장합니다. 원문 쿠키는 저장하지 않습니다.
- 앱 로그인은 서버가 검증한 도메인과 원래 경로를 Redis에 저장한 후 중앙 SSO로 이동합니다. 탭별 난수 state·검증 쿠키와 일회용 코드를 사용하고 10분 뒤 만료시킵니다(ForceAuthn 재인증 시간을 고려해 S15P31A406-187에서 5분에서 늘림). 코드·검증 값·대상 호스트가 모두 맞을 때 Lua로 한 번만 소비합니다. → [ADR 0060 보완](0060-oidc-login-state-jwe-cookie.md#보완-앱-로그인-흐름도-로그인-전에는-서버에-두지-않는다-s15p31a406-600-2026-11-19)(S15P31A406-600): 로그인 전에는 Redis에 두지 않고 도메인·경로를 암호화한 흐름 쿠키·state(JWE)에 담으며, 중앙 로그인을 확인한 뒤에만 일회용 코드를 Redis에 둡니다.
- SAML 요청은 RelayState별로 브라우저 세션에 보관합니다. 한 요청의 성공·실패가 다른 탭의 요청을 지우지 않습니다. 같은 SAML 브라우저 세션에서 동시에 성공하면 기존 로그인 세션을 재사용합니다.
- 플랫폼 브라우저는 `POST /api/v1/auth/browser-token`으로 액세스 JWT를 받습니다. 중앙 브라우저 쿠키는 회전하지 않으며, 기존 Refresh API의 재사용 탐지 규칙은 유지합니다. 로그인·로그아웃·역할 변경은 같은 Redis 로그인 세션과 회원별 폐기 표식(epoch)을 기준으로 검증합니다([ADR 0012](0012-redis-member-session-revocation.md)).
- SSO가 유효한 중앙 브라우저 세션을 재사용하면 브라우저 쿠키만 다시 설정하고 Refresh 쿠키는 발급·덮어쓰기하지 않습니다. 최초 로그인 또는 폐기된 세션의 새 로그인만 Refresh 쿠키를 발급하므로 기존 Refresh API의 동시 회전과 충돌하지 않습니다.
- 같은 출처 탭에는 BroadcastChannel로 로그인 변경·로그아웃만 알립니다. 토큰·개인정보를 브라우저 저장소나 채널에 넣지 않습니다. 다른 출처·다른 앱은 다음 서버 요청에서 같은 세션의 폐기를 확인합니다. 이미 내려받은 화면을 원격으로 지우는 기능은 제공하지 않습니다. 로그인 재확인 중에는 현재 화면 정보·입력값을 유지하고 액세스 토큰을 비웁니다. 업무 API는 대기 중인 이전 복원과 최신 재확인을 모두 기다린 뒤 새 토큰을 사용합니다. 로그아웃·확인 실패·실제 권한 변경은 기존 차단 흐름을 따릅니다.

## 접근 정책

인증 서버가 Redis의 앱 정보를 먼저 읽고 캐시가 없거나 주기 갱신할 때 공유 DB의 app을 읽습니다. 회원의 역할·활성 여부·부서는 공유 DB의 member에서 읽고 인증 서버 pod 메모리에만 1초 둡니다([ADR 0059](0059-auth-decision-member-memory-cache.md), 이전 결정은 [아래](#회원-권한은-db에서-읽음-s15p31a406-548)). 앱 스키마를 auth에 복제하거나 변경하지 않습니다.

| 주소 | 앱 조건 | 사용자 조건 |
| --- | --- | --- |
| `{domain}.dev.{baseDomain}` | DEVELOPING 또는 OPERATING, 개발 산출물 있음 | 소유자 또는 REVIEWER·ADMIN |
| `{domain}.{baseDomain}` | OPERATING, 공개 산출물 있음 | 로그인한 활성 사내 사용자 |
| 중지·보관·폐기·미배포·미등록 앱 | 접근 불가 | 관리자도 예외 없음 |
| 운영 관리가 중지하는 중인 앱(`STOP_STARTED` 뒤 결과 없음, 공유 DB 함수 `ops_app_current_operation`) | 접근 불가(상태가 아직 OPERATING이어도) | 관리자도 예외 없음 |
| 운영 관리가 재시작·복구하는 중인 앱(`RESTART_STARTED`·`RESTORE_STARTED` 뒤 결과 없음) | 사용자는 접근 불가(상태가 아직 STOPPED·ARCHIVED). 헬스체크·지표 서비스 토큰만 그 주소의 산출물이 있으면 통과 | 작업이 기동을 확인하게 함(S15P31A406-237) |

운영 관리는 중지 절차에서 백업하기 전에 사용자 요청과 쓰기를 막아야 하므로, 중지를 시작한 순간부터 두 주소를 닫습니다(S15P31A406-237, 운영 관리 기능 명세 미결 18). 운영 관리가 정리 기록을 남길 때마다 `gscode_access_changed`로 알리므로 캐시를 기다리지 않고 바로 반영됩니다.

개발 주소는 `{domain}.dev.{baseDomain}`의 단일 앱 레이블만 허용합니다. `dev`는 플랫폼 예약어이며 앱 이름의 `-dev` 접미사는 일반 이름입니다. 예를 들어 `sales-dev.gscode.co.kr`은 `sales-dev` 앱의 공개 주소이고 `sales` 앱의 개발 주소로 해석하지 않습니다. 추가 중첩 레이블·대문자·포트·외부 도메인은 거절합니다.
ACM 인증서에는 기본 도메인·`*.{baseDomain}`과 함께 `*.dev.{baseDomain}`을 포함해야 합니다. 기존 단일 레벨 와일드카드만으로는 개발 주소의 HTTPS를 처리할 수 없습니다.

GET·HEAD·POST·PUT·PATCH·DELETE·OPTIONS를 명시적으로 컨트롤러에 매핑해 OPTIONS의 MVC 자동 200 응답을 막고 동일한 인증·쿠키/헤더 정리를 수행합니다.
미인증 문서 GET 이동만 SSO로 보냅니다. API·POST 등은 401로 종료하며 변경 요청을 자동 재전송하지 않습니다.
로그인을 먼저 확인하고, 인증 후 사용할 수 없는 앱은 404, 권한이 없으면 403 안내, 저장소 장애는 503입니다(아래 253번 절).
쿠키를 사용하는 변경 요청에는 앱과 일치하는 Origin을 요구하고, 다른 Origin이 있는 조회 요청도 거절합니다.

## 서비스 토큰 예외 (173번)

로그인 쿠키가 없는 호출자는 인증 서버가 발급한 계측 전용 JWT로 정확한 `GET /actuator/health` 또는 `GET /actuator/prometheus`만 통과할 수 있습니다. 헬스체크와 수집은 서로 다른 scope·sub를 사용하며 교차 사용할 수 없습니다. RS256 서명·발급자·만료·정확한 aud·scope·token_use와 현재 Secret 일치를 함께 검증합니다. 쿼리(빈 쿼리 포함)·끝 슬래시·하위 경로·다른 메서드는 서비스 토큰으로 허용하지 않습니다. 기존 브라우저 인증과 Origin 검사는 유지하며, 만료·빈 로그인 쿠키가 있을 때도 서비스 토큰으로 전환하지 않습니다.

개발·공개 주소 모두 기존 앱 배포·상태 확인을 먼저 수행하므로 중지·미배포·미등록 앱은 여전히 404입니다. 예외로 운영 관리가 재시작·복구하는 동안(`ops_app_current_operation`이 `RESTART`·`RESTORE`)에는 헬스체크·지표 토큰이 그 주소의 산출물이 있는 중지된 앱도 통과합니다. 그러지 않으면 재시작의 기동 확인이 늘 기한을 넘겨 실패합니다(운영 관리 기능 명세 9.3.10). 썸네일 촬영 토큰은 이 예외를 받지 않습니다. 잘못된 Bearer 요청은 401로 끝내고 SSO로 이동시키지 않습니다. 호출자의 Authorization을 extAuth로 전달하고, 허용 응답의 Cookie·Authorization·회원 ID 헤더는 정리한 값으로 덮어씁니다. 서비스 호출의 회원 ID는 빈 값입니다.

계측 JWT의 기본 만료 90일, 세 용도별 클레임과 관리자 발급 API, Secret 교체 절차는 [ADR 0021](0021-app-monitoring-service-tokens.md)을 따릅니다. 인증 없는 actuator 라우트나 사용자 앱으로의 토큰 주입은 추가하지 않습니다.

## 썸네일 촬영 토큰 예외 (S15P31A406-261)

앱 썸네일 자동 촬영의 Playwright가 확인용 주소의 첫 화면을 그릴 수 있도록, 로그인 쿠키가 없는 Bearer 요청 중 계측 경로(`/actuator/health`, `/actuator/prometheus`)가 아닌 것은 배포 플랫폼이 서명한 촬영 토큰으로만 판정합니다([ADR 0029](0029-thumbnail-capture-token-playwright.md)).

- 앱 배포 상태 확인을 먼저 하고, **확인용 주소에서만**, **GET·HEAD만**, HS256 서명·발급자·대상·용도·10분 만료가 맞고 토큰의 호스트·앱 ID가 요청과 같을 때 통과합니다. 화면을 그리려면 머리말·정적 파일·조회 API가 필요하므로 경로·쿼리는 제한하지 않습니다.
- 공개 주소·다른 앱·변경 메서드·잘못된 토큰은 401이고 SSO로 보내지 않습니다. 비밀키(`THUMBNAIL_CAPTURE_KEY`)가 없으면 촬영 토큰을 모두 거절합니다.
- 계측 JWT 경로에서는 촬영 토큰을, 그 밖의 경로에서는 계측 JWT를 받지 않습니다. Authorization·인증 쿠키 정리와 빈 회원 ID 헤더는 서비스 토큰과 같습니다.

## 정합성과 장애 처리

- 앱 캐시 적중 요청은 앱 조회에 DB 트랜잭션을 시작하지 않습니다. 회원은 기본 키로 읽어 pod 메모리에 1초 둡니다(S15P31A406-548을 [ADR 0059](0059-auth-decision-member-memory-cache.md)가 대체). 판정에 필요한 Redis 값(브라우저 세션, 로그인 세션, 회원 세대, 앱 캐시)은 Lua 한 번으로 읽습니다(S15P31A406-598). 앱 캐시 미스·주기 갱신의 SELECT만 제한 3초의 읽기 전용 새 트랜잭션에서 처리하고 커밋 후 캐시에 넣습니다. 관리자 역할 변경의 쓰기 권한 검사는 현재 DB와 Redis epoch를 확인합니다.
- Redis의 인계 코드 소비는 원자적입니다. 브라우저 쿠키는 DB 권한과 로그인 세션을 다시 확인한 뒤에만 발급합니다.
- PostgreSQL과 Redis 사이 분산 트랜잭션은 사용하지 않습니다. 중간 실패 시 통과시키지 않고, 소비한 코드는 재사용하지 않습니다. 남은 Redis 항목은 TTL로 제거합니다. 사용자는 앱 주소에서 새 흐름을 시작합니다.
- 판정 도중 상태가 바뀌어도 이미 허용된 요청을 취소할 수는 없습니다. 변경 알림 수신·주기 갱신·TTL 만료 이후 새 상태로 차단합니다. 기존 WebSocket 등 장기 연결의 즉시 종료는 별도 연결 관리가 필요합니다.
- DB 조회 오류·트랜잭션 시작 실패·Redis 오류는 허용 응답으로 바꾸지 않습니다.
- 인증 쿠키·Authorization은 외부 인증 응답에서 제거한 값으로 덮어써 사용자 앱으로 전달하지 않습니다. 회원 ID 헤더도 검증된 값으로 덮어씁니다.

## 배포 계약

- 앱 content HTTPRoute에 SecurityPolicy를 붙입니다. 정확한 두 GET 경로 `/_gscode/auth/start`, `/_gscode/auth/callback`과 플랫폼 머리말의 `GET /_gscode/auth/session`, `POST /_gscode/auth/logout`만 별도 HTTPRoute로 인증 서버에 보냅니다([ADR 0024](0024-app-shell-iframe.md)). 머리말 경로는 인증 서버가 앱 요청과 같은 판정을 다시 하고, 플랫폼 JWT를 내주지 않습니다.
- content HTTPRoute의 문서 이동 규칙(머리말)도 같은 SecurityPolicy를 거칩니다. 미인증 주소창 이동은 지금처럼 SSO로 가고, iframe 안 문서 요청(`Sec-Fetch-Dest: iframe`)은 미인증이면 401입니다.
- auth 공개 HTTPRoute에는 인증·사용자·SAML 경로만 엽니다. `/internal/**`을 외부에 열지 않습니다. 외부 요청의 X-Forwarded-Host는 권한 조회에 사용하지 않습니다.
- 앱과 auth Service는 ClusterIP로 두고 NetworkPolicy로 Envoy 외 직접 접근을 제한합니다. 정책 적용에는 NetworkPolicy 지원 CNI가 필요하며 기존 허용 정책이 합쳐지지 않는지 확인합니다.
- 인증 서버의 Docker·dev/prod 기본 수신 포트는 8082입니다. 인증 Service 포트는 차트의 `auth.port`(기본 8080)로 두되 `targetPort`는 8082로 연결하고, 인증 NetworkPolicy도 Pod 수신 포트 8082를 허용합니다. 수신 포트를 환경 변수로 바꾸면 Service·NetworkPolicy도 함께 맞춥니다.
- ALB는 HTTP를 HTTPS로 이동시키고 원래 Host를 보존합니다. Gateway의 경로 정규화 설정과 인증 정책을 우회하는 별도 Ingress가 없어야 합니다.
- 기존 SAML HttpSession은 인증 서버 인스턴스에 보관됩니다. 다중 replica에서는 SAML 시작과 ACS를 같은 인스턴스로 보내는 세션 고정이 필요합니다. 서버 재시작 시 진행 중인 SAML은 새로 시작합니다.
- 차트·정책은 저장소에 작성하며 실제 설치·적용은 사람이 확인한 뒤 수행합니다. 앱 산출물 배포·Argo CD 연동 자체는 147번에서 구현한 배포 정의 저장소를 사용합니다. 별도 배포 정의 저장소의 `gscode-routing` 차트도 개발 호스트 `{domain}.dev.{baseDomain}`과 본 외부 인증 정책을 적용해야 하며, 이 저장소의 차트는 그 계약을 검증하는 기준입니다.

## 로그인하지 않으면 무엇도 보여 주지 않음 (S15P31A406-253)

로그아웃한 상태에서는 어떤 앱·대시보드·플랫폼 화면도, 404 안내조차 보이면 안 된다는 요구에 맞춰 판정 순서와 배포 범위를 바꿨습니다.

- **판정 순서**: 브라우저 요청은 로그인 → 배포 상태 → 권한 순서입니다. 이전에는 배포 상태를 먼저 봐서 로그아웃한 사람도 없는 앱·멈춘 앱 주소에서 404를 봤습니다. 이제 앱 주소 형식(`policy.address`)만 맞으면 로그인 시작(`/_gscode/auth/start`)과 중앙 로그인 연결이 배포 상태를 보지 않고, 로그인한 뒤에 404·403을 보여 줍니다(중앙 인증 호스트에서, 지금의 403과 같은 위치). 앱 쿠키는 지금처럼 로그인 후 배포 상태·권한을 모두 통과해야 발급합니다. 서비스 토큰은 배포 확인이 먼저입니다(위 173번 절).
- **없는 주소**: 앱 HTTPRoute가 없는 주소의 브라우저 주소창 이동(`GET` + `Sec-Fetch-Dest: document` + `Sec-Fetch-Mode: navigate`)은 호스트 없는 `not-found` HTTPRoute가 표준 `RequestRedirect`(302)로 플랫폼 포털의 `/errors/404`에 보냅니다. 포털의 오류 화면은 로그인 필수라 로그인하지 않았으면 로그인 화면, 로그인했으면 404 안내가 보입니다. 그 밖의 요청은 정적 게이트웨이의 404 안내 그대로입니다([ADR 0015](0015-envoy-gateway-nginx-static-gateway.md)). 주소창은 포털 주소로 바뀝니다. 원래 주소에서 로그인시키려면 아무 호스트에나 앱 쿠키를 발급해야 해서 고르지 않았습니다.
- **플랫폼 화면**: 배포 포털의 `/errors/:status`와 알 수 없는 경로도 로그인 필수입니다. 운영 관리는 로그인 연동이 없었는데, 화면을 열 때마다 이 ADR의 `POST /api/v1/auth/browser-token`으로 액세스 JWT를 받아 API에 붙이고, 로그인하지 않았으면 배포 포털의 `/login`으로 보냅니다.
- **인증 서버 주소의 `/internal`**: 운영 platform-apps의 auth HTTPRoute가 `/` 전체를 열고 있었습니다. `/internal`은 정적 게이트웨이의 404 안내로 보내 위 "배포 계약"대로 바깥에서 닿지 않게 했습니다. Envoy Gateway가 경로를 정규화(점 세그먼트·퍼센트 인코딩·겹친 슬래시)한 뒤 고르므로 인코딩한 경로로도 닿지 않습니다.
- **운영(EKS)**: 인증 서버를 `AUTH_APP_ACCESS_ENABLED=true`로 띄우고, 루트 Application의 `env.auth`(Service `gscode/auth:8082`)로 배포 정의 저장소의 외부 인증을 켭니다. 배포 정의 저장소 `charts/gscode-routing`은 이 저장소의 기준 차트(`infra/helm/app-access`)와 같은 SecurityPolicy·로그인 HTTPRoute·ReferenceGrant를 만들도록 고쳐야 합니다. 인증 장애 503의 공통 화면(BackendTrafficPolicy)은 차트마다 약 440KB의 HTML을 넣어야 해서 이번에는 옮기지 않았습니다.

### 로컬에서 운영과 같게 켜기

| 운영 | 로컬 | 이유 |
| --- | --- | --- |
| ALB가 TLS를 끝냄 | 로컬 Gateway에만 HTTPS 443 리스너(mkcert 인증서 `*.gscode.localhost`, `*.dev.gscode.localhost`) | 인증 서버가 앱 주소를 `https://`로 만들고(리다이렉트·Origin 검사) `__Host-`·`Secure` 쿠키를 씁니다. 인증 서버에 로컬 전용 http 분기를 두지 않습니다 |
| 중앙 인증 `https://auth.gscode.co.kr` | 호스트 인증 서버 `https://localhost:8082` 그대로 | SAML ACS가 그 주소로 등록되어 있습니다. 기본 도메인이 `.localhost`일 때만 포트가 있는 `https://localhost:<포트>`를 허용하고, 중앙 로그인 연결은 Host를 포트까지 비교합니다 |
| 인증 서버 Service `gscode/auth:8082` | Envoy Gateway Backend `gscode-gateway/auth` → `host.docker.internal:8082`(TLS, SNI `localhost`, mkcert 루트 CA로 확인) | 인증 서버가 클러스터 밖에 있습니다. Backend API는 로컬 Envoy Gateway 설치 값으로만 켭니다 |

검증: 인증 서버 통합 테스트(로그인 먼저, 없는 앱·멈춘 앱, 로컬 중앙 주소), `infra/k8s/platform/tests/not-found.test.mjs`(Envoy 1.39.1 컨테이너로 주소창 이동 302·그 밖의 요청 404·`/internal` 차단), 포털·운영 관리 단위 테스트, `egctl x translate`(1.9.2)로 로컬 오버레이와 라우팅 차트의 Accepted·ResolvedRefs와 xDS(리다이렉트, 외부 인증 클러스터의 TLS)를 확인했습니다. 실제 클러스터의 SSO 왕복은 적용할 때 확인합니다.

## 앱·회원 권한 Redis 캐시 (146번)

정상 앱 요청에서는 앱과 회원 정보를 Redis에서 읽어 DB 연결·트랜잭션을 시작하지 않습니다. 캐시가 없을 때 각각 SELECT 한 번으로 읽습니다. 인증 여부·소유권 판정 자체를 캐시하지 않으며, 매 요청에서 Redis 로그인 세션과 회원별 epoch를 확인합니다.

| 항목 | 기본값 |
| --- | --- |
| 정상 앱·회원 정보 TTL | 30초 (설정 상한 60초) |
| 미등록 정보 TTL | 5초 |
| 주기 갱신 | 10초마다, 최근 5분 동안 사용한 항목, 종류별 최대 512개 |
| 중복 로딩 방지 | 키별 Redis 잠금 5초, 다른 요청의 대기 최대 약 250ms 후 503 |
| 주기 갱신 중복 방지 | Redis 갱신 주기 잠금으로 여러 인증 서버 중 한 곳만 실행 |

- `AUTH_ACCESS_CACHE_ENABLED`, `AUTH_ACCESS_CACHE_MAINTENANCE_ENABLED`, `AUTH_ACCESS_CACHE_TTL`, `AUTH_ACCESS_CACHE_NEGATIVE_TTL`, `AUTH_ACCESS_CACHE_REFRESH_INTERVAL`로 설정합니다. 회원 메모리 캐시는 `AUTH_MEMBER_CACHE_TTL`(기본 1s, 0s면 끔)·`AUTH_MEMBER_CACHE_MAX_ENTRIES`(기본 10000)입니다([ADR 0059](0059-auth-decision-member-memory-cache.md)). 위 표의 회원 정보 TTL은 Redis 회원 캐시 값이며, S15P31A406-548 이후 판정은 Redis 회원 캐시를 읽지 않습니다. 사용하지 않는 선택 환경 변수는 설정하지 않습니다.
- Redis 키는 `auth:{access-cache}:{apps|members}:{data|lock}:{식별자}`, 세대 키, 최근 사용 목록입니다. 개인정보·토큰·URL 쿼리는 저장하지 않습니다. TTL은 조회만으로 연장되지 않습니다.
- 최근 사용 기록은 같은 앱·회원 항목당 30초에 한 번만 갱신합니다. Lua 안에서 기존 시각과 비교하므로 여러 인증 서버의 동시 요청도 중복 쓰기를 하지 않습니다. 기록을 생략한 요청은 최근 사용 목록의 TTL 연장·정리도 생략합니다. 기록 시각은 실제 마지막 요청보다 최대 약 30초 이르며 주기 갱신 대상 선정에만 사용합니다. 캐시 데이터의 TTL·권한 판정·로그인 세션 검사는 변경하지 않습니다. 주기 갱신·미등록·무효화된 캐시 조회는 사용 기록을 남기지 않습니다.
- 캐시 미스·주기 갱신만 읽기 전용 새 DB 트랜잭션(제한 3초)을 사용합니다. 기존 쓰기 트랜잭션의 미커밋 상태를 캐시에 넣지 않습니다.
- DB 로딩 중 무효화되거나 잠금 소유자가 바뀌면 Lua가 저장을 거부합니다. 이전 결과는 반환하지 않고 재조회하거나 503으로 종료합니다.
- 로그인은 DB 커밋 후 해당 회원의 캐시와 이전 로딩 잠금을 지웁니다. 로그인·리프레시는 기존 공유 advisory lock을 세션 생성·회전까지 유지해 역할 변경과의 순서를 보장합니다.
- 회원 역할 변경은 기존 정책대로 트랜잭션 안에서 Redis epoch를 바꾸어 이전 세션을 차단하고, DB 커밋 후 회원 캐시 세대를 바꿉니다. Redis epoch 갱신 실패는 DB 변경을 롤백합니다. 관리자 역할 변경의 호출자 검사는 캐시를 사용하지 않고 현재 DB를 확인합니다.
- 프로젝트 생성·개발 산출물 반영·공개 승인은 같은 DB 트랜잭션에서 `pg_notify('gscode_access_changed', 'apps')`를 호출합니다. 인증 서버가 약 1초 주기로 수신해 앱 캐시를 무효화합니다.
- 인증 서버는 LISTEN 전용 DB 연결을 replica마다 하나 유지합니다. 연결을 다시 맺으면 알림 유실을 고려해 앱·회원 캐시를 모두 무효화합니다. 변경 알림을 받으려면 세 모듈이 같은 PostgreSQL DB를 사용해야 합니다.
- 후속 운영 중지·보관·폐기·소유자 변경 구현도 변경 트랜잭션 안에서 같은 apps 알림을 보내야 합니다. 별도 SQL로 회원 상태·역할을 바꿀 때는 members 알림을 보냅니다. 최초 관리자 스크립트에도 연결했습니다.
- 알림은 영속 큐가 아닙니다. 유실·수신 지연·Redis 무효화 실패 시 주기 갱신과 원래 TTL로 보정하므로, 별도 SQL로 바꾼 회원 상태·역할과 앱 변경이 항상 즉시 반영된다고 보장하지 않습니다. 역할 변경 API는 Redis epoch를 즉시 교체하므로 기존 세션을 캐시 TTL과 무관하게 차단합니다. 기본 TTL과 진행 중인 DB 조회 시간만큼의 지연이 남을 수 있습니다. 로그아웃은 캐시와 별개로 Redis 로그인 세션을 지우므로 다음 요청부터 차단합니다.
- Redis 장애 시 DB 우회로 권한을 허용하지 않고 503입니다. DB 장애 시 이미 유효한 캐시는 원래 TTL까지만 사용하며, 갱신 실패가 TTL을 연장하지 않습니다. 만료 후 DB 조회도 실패하면 503입니다.
- DB 스키마·REST 요청/응답 변경은 없습니다. PostgreSQL 알림과 기존 JDBC 드라이버를 사용하며 배포·운영 모듈에 Redis 의존성을 추가하지 않습니다.

[PostgreSQL NOTIFY의 커밋 규칙](https://www.postgresql.org/docs/16/sql-notify.html), [LISTEN 재연결 순서](https://www.postgresql.org/docs/16/sql-listen.html)를 따릅니다.

### 회원 권한은 DB에서 읽음 (S15P31A406-548)

> 🔄 **대체됨 → [ADR 0059](0059-auth-decision-member-memory-cache.md)** (2026-11-19, S15P31A406-598). 회원 값은 지금도 Redis가 아니라 DB에서 읽지만, 판정마다 읽지 않고 인증 서버 pod 메모리에 최대 1초 둡니다. 아래 「다음 요청부터 반영」은 알림 없이 SQL로 바꾼 경우 「최대 1초 뒤 반영」으로 바뀌었습니다. 역할 변경 API·로그아웃은 지금도 다음 요청부터 막힙니다.

보안 점검(V4-EDGE-01)에서 Redis 회원 캐시의 `role`·`active` 값이 바뀌면 그대로 높은 역할의 플랫폼 JWT가 발급되고 앱 접근이 허용될 수 있다는 점이 확인되었습니다. 그래서 권한을 만드는 값인 회원의 역할·활성 여부·부서는 캐시에서 읽지 않고 `SessionService.activeMember`가 공유 DB의 member를 기본 키로 읽습니다. 이 함수를 쓰는 브라우저 세션 토큰 발급(`browser-token`), 앱 주소 접근 판정·앱 쿠키 발급, 앱 머리말, MCP 인가 화면의 브라우저 쿠키 확인, 인증 서버 API의 JWT 세션 확인이 모두 DB 기준이 됩니다. Refresh·MCP 토큰 발급·관리자 역할 변경 검사는 이전부터 DB를 읽었습니다.

- 위 알림 항목에서 적은 반영 지연(별도 SQL로 바꾼 회원 상태·역할이 캐시 TTL만큼 늦을 수 있음)은 회원에는 더 이상 해당하지 않습니다. 별도 SQL로 바꾼 역할·상태도 다음 요청부터 반영됩니다.
- 회원 캐시 대신 값에 서버 비밀키 HMAC을 붙이는 방법도 검토했지만 쓰지 않았습니다. 새 비밀값 배포·교체가 필요하고, Redis에 쓸 수 있으면 예전에 서명된 값을 되돌려 넣을 수 있어 만료 시각까지 서명해야 하는 등 더 복잡합니다. 회원 조회는 기본 키 SELECT 한 번이라 DB 확인이 더 단순하고 안전합니다.
- 앱 정보(소유자·상태·공개 범위) 캐시는 그대로 둡니다. 앱 조회는 공유 DB 함수를 부르는 무거운 SELECT이고 앱의 모든 요청(정적 파일 포함)이 외부 인증을 거치기 때문입니다. Redis 로그인 세션 기록도 같은 Redis에 있으므로, Redis 값 위조 자체는 Redis 인증과 접근 제한(NetworkPolicy)으로 막아야 합니다. 이 변경은 그 위에 더하는 심층 방어입니다.
- 회원 캐시 무효화 호출은 배포 중 함께 도는 이전 버전 인증 서버의 캐시를 지우도록 남겨 둡니다.

## 앱 일별 접속 기록 (189번 후속 구현)

189번에서 확정한 공유 `app_daily_access`에 인증 서버가 허용한 사용자 문서 GET(`navigate`·`document`)만 기록합니다. Origin 검사 뒤에 제출하며 계측·거절 요청을 제외합니다. 앱 응답 결과와 SPA 내부 이동은 확인하지 않습니다.

인증 스레드의 권한 캐시 조회 계약은 유지하고, 별도 작업자 1개·대기열 256개의 비동기 작업에서만 기록합니다. Redis Lua에서 요청 시각 간격을 원자적으로 비교해 앱·환경·회원·KST 날짜별 쓰기를 5분에 한 번으로 제한합니다. 요청 시각은 제출 전에 캡처하며 큐 지연이 처리 시점부터 새 제한을 만들지 않습니다. 제한 키는 정리용 5분 TTL을 두고 생략한 요청은 TTL을 연장하지 않습니다. 날짜가 바뀌면 새 키로 기록하고 `GREATEST` UPSERT로 시각 역행을 막습니다. DB 기록 실패는 자신의 제한 키를 해제해 다음 요청이 재시도하게 하며, 기록 실패·큐 포화는 로그를 남기고 인증 결과에 영향을 주지 않습니다. 인증을 위한 기존 DB·Redis 오류는 여전히 503입니다.

앱 캐시의 조회 결과에 `app_id`를 추가하고 앱 데이터 키는 `apps:data:v2:{domain}`을 사용해 이전 캐시와 구분합니다. 공통 세대·무효화와 회원 캐시 키는 유지합니다. 공유 ERD를 변경하지 않고 `auth-schema.sql` 사본을 동기화하며, 100일 이상 보관과 삭제는 운영 관리 00:30 배치가 담당합니다. 상세 오류·누락 한계와 배포 순서는 [인증 서버 README](../../../../auth/README.md#앱-일별-접속-기록-189번-후속-구현)를 따릅니다.

## 공통 에러 화면 (146번)

앱 접근 오류는 Vue 3·npm Pretendard로 만든 공통 화면(현재는 x- 컴포넌트, ADR 0038)을 사용합니다. 400·401·403·404·409·429·500·502·503·504에 따라 코드·아이콘·문구가 바뀝니다. 플랫폼의 권한 부족 화면과 알 수 없는 프론트 경로도 같은 컴포넌트를 씁니다.

- 컴포넌트: `deployment/frontend/src/errors/ErrorPage.vue`, 문구: `error-pages.ts`, 스타일: `error-page.css`.
- 인증 서버용 HTML은 기존 Vue의 빌드 시 렌더링으로 생성합니다. Node 서버나 새 템플릿 라이브러리는 운영 환경에 추가하지 않습니다.
- `deployment/frontend`에서 `npm ci` 후 `npm run build:error-pages`로 `auth/src/main/resources/app-errors/`를 갱신합니다. `npm run build`도 먼저 이 작업을 실행합니다. 소스와 생성물을 같은 MR에 포함하고 `npm run check:error-pages`로 일치 여부를 확인합니다.
- 인증 서버는 생성된 HTML·CSS를 메모리에 읽고 원래 오류 HTTP 상태를 유지해 응답합니다. 복귀 링크는 검증한 `AUTH_SUCCESS_URL`의 플랫폼 origin을 사용하며 요청 URL·Host·쿼리에서 만들지 않습니다.
- 스타일을 응답에 포함해 오류 화면 표시 자체에는 DB·Redis·API·스크립트·외부 파일 요청이 필요 없습니다. 글꼴 파일은 넣지 않고 토큰의 글꼴 순서대로 기기에 설치된 Pretendard, 없으면 시스템 한글 글꼴(Apple SD Gothic Neo, 맑은 고딕 등)로 보입니다(S15P31A406-597). 처음에는 화면에 쓰인 글자의 npm Pretendard 서브셋 4종을 base64로 넣었는데, 응답 1건이 약 408KB·auth CPU 18~25ms가 되어 로그인 전(익명) 요청으로 auth와 전송량을 키울 수 있었습니다([스트레스 테스트 5.2](../stress-test-plan.md#52-auth)). 별도 글꼴 파일로 나누면 앱 주소마다 인증 없이 열리는 경로를 둬야 하고 Envoy 503·정적 게이트웨이 404 화면은 외부 파일을 읽을 수 없으므로 시스템 글꼴을 택했습니다. 생성기와 auth 테스트는 화면 1건이 64KiB를 넘으면 실패합니다(지금 약 43KB).
- 오류 화면은 `no-store`·`no-referrer`를 사용하고 CSP로 스크립트·외부 리소스를 막습니다. 오류 응답은 로그인·권한이 바뀌면 같은 앱 주소가 정상 화면이 되어야 하므로 캐시를 허용하지 않습니다. 글꼴을 뺀 뒤에는 캐시 없이도 응답이 작아 `no-store`를 유지합니다(S15P31A406-597에서 재검토). 인증 실패의 JSON API 응답 계약과 문서 GET의 SSO 리다이렉트는 유지합니다.
- 화면 대신 데이터를 받는 요청의 401은 짧은 JSON(`ERR-COMMON-02`, no-store)으로 줍니다(S15P31A406-405). `Sec-Fetch-Dest: empty`(fetch·XHR)이거나 `Accept`에 `application/json`이 있으면 데이터 요청으로 봅니다. 그래서 SecurityPolicy의 `headersToExtAuth`에 `Accept`를 더합니다. 다른 상태(403·404·503)와 스크립트·이미지 같은 요청은 지금처럼 화면을 줍니다. 템플릿 앱은 이 401을 받으면 화면을 다시 열어 로그인으로 돌아옵니다(1분 안에 반복하지 않음).
- 로컬 `npm run dev` 후 `http://127.0.0.1:5173/errors/403`에서 Vue 화면을 봅니다. `/__error-pages/403`은 같은 서버에서 실제 인증 서버용 정적 HTML을 HTTP 403으로 보여주는 개발 전용 경로이며 운영 번들에 이 경로는 없습니다. 404·503 등도 숫자를 바꿔 확인합니다. 이 미리보기는 로그인·DB 없이 열립니다.
- 개발 서버·운영 빌드·테스트·에러 페이지 생성기는 각각 `node_modules/.vite-dev`, `.vite-build`, `.vite-test`, `.vite-error-pages` 캐시를 사용합니다. 생성 작업이나 테스트를 함께 실행해도 개발 서버의 Vue·Pinia 의존성 파일이 바뀌어 `504 Outdated Optimize Dep`가 발생하지 않도록 분리합니다.
- HTTP ext_authz는 인증 서버의 5xx를 일반 거부 본문으로 전달하지 않습니다. SecurityPolicy의 `statusOnError: 503`으로 장애 상태를 보존하고, content HTTPRoute의 BackendTrafficPolicy가 `source: Local`인 503만 공통 화면으로 교체합니다. 권한 부족 403과 앱이 직접 반환한 503 본문은 유지합니다.
- 503 화면은 같은 생성기가 `infra/helm/app-access/files/503.html`에도 생성하고 차트의 ConfigMap으로 배포합니다. 프록시가 본문을 보관하므로 인증 서버·DB·Redis가 없어도 표시합니다. Envoy 본문 포맷 문자열의 `%`는 `%%`로 이스케이프하며 플랫폼 홈 링크는 차트의 검증된 HTTPS `platformOrigin`(미지정 시 `https://{baseDomain}`)을 씁니다.
- 맞는 HTTPRoute가 없는 주소의 Gateway 404는 같은 생성기의 안내 화면으로 바꿨습니다([ADR 0015](0015-envoy-gateway-nginx-static-gateway.md), S15P31A406-241). 그 밖의 Gateway 자체 오류를 모두 교체한 것은 아닙니다. 실제 Gateway API 정책의 Accepted/ResolvedRefs와 전체 SSO 왕복은 클러스터에서 별도 검증합니다. `infra/helm/app-access/tests/verify.mjs`는 렌더링된 차트 설정으로 독립 Envoy 1.39.1 컨테이너에서 503 상태·본문·보안 헤더·403 유지·앱 자체 503 유지를 검증합니다.

렌더링은 [Vue의 정적 HTML 생성 방식](https://vuejs.org/guide/scaling-up/ssr.html#ssr-vs-ssg)을 사용합니다.
