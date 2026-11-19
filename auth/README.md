# 인증 서버

관련 이슈: S15P31A406-28. 갱신·로그아웃과 사용자 등록의 연결 부분은 #29·#30과 함께 검토합니다.

Microsoft Entra OIDC 인가 코드를 교환하고 ID 토큰을 검증한 뒤 플랫폼 로그인 세션을 생성합니다. 자체 비밀번호 로그인이나 익명 토큰 발급 API는 제공하지 않습니다.

## 현재 구현

- Spring Security OIDC 로그인: 인가 코드 + PKCE(S256), state·nonce·ID 토큰의 서명·발급자·대상·만료 검증.
- Entra 등록 정보 두 개: 회사 `entra-corp`, 개발용 `entra-dev`(S15P31A406-360). 켜진 것만 로그인 화면에 버튼으로 보임. 개발용은 `AUTH_OIDC_DEV_ENABLED=false`로 끔.
- 회원 식별자 `sso_subject` = `<tid>:<oid>`. ID 토큰의 tid가 그 등록 정보의 테넌트와 다르면 거절. 같은 사람의 회사·개발용 계정은 서로 다른 회원이며 역할도 따로 줌.
- 필수 사용자 속성 매핑 후 member 자동 등록. 기본 역할 DEVELOPER, IdP 역할 속성으로 권한을 올리지 않음.
- 같은 `sso_subject`로 재로그인하면 검증된 이름·이메일·사번·부서를 갱신(S15P31A406-265). 기존 브라우저 세션을 재사용해도 반영하며 회원 ID·역할·활성 상태·생성일은 유지. 비활성 회원은 로그인을 거절하고 프로필 변경을 롤백함. 이름·이메일·사번이 같아도 다른 SSO 식별자의 회원과 합치지 않음.
- 첫 회원 등록(S15P31A406-128)은 `INSERT ... ON CONFLICT DO NOTHING RETURNING` 결과로 구분합니다. 동시 가입에서도 실제 INSERT 한 건만 신규입니다. 기존 회원은 별도 UPDATE로 프로필을 동기화합니다. 신규 회원이 포털로 복귀할 때만 콜백에 `?newMember={memberId}`를 붙이고, 기존 회원·세션 재사용·토큰 갱신에는 붙이지 않습니다. 앱 직접 로그인은 기존 `appState` 복귀를 우선합니다. 이 값은 안내용 힌트이며 인증·권한의 근거로 쓰지 않습니다.
- 앱에서 먼저 가입한 회원의 안내가 빠지지 않도록 Redis 로그인 세션에 미전달 가입 신호(`onboardingPending`)를 세션 수명 동안 둡니다. 포털 출처의 `browser-token` 응답에서만 원자적으로 소비해 `data.newMemberId`를 한 번 전달하며, 운영 관리 등 다른 출처에서는 소모하지 않습니다. 포털은 본인 프로필 확인 후 localStorage에 등록합니다. 페이지별 표시·완료 이력은 서버에 저장하지 않습니다.
- 액세스 JWT: RS256, 최대 5분(MCP 액세스 토큰도 5분, ADR 0006 「변경 기록」), iss/sub/aud/iat/exp/jti/sid/roles.
- 리프레시: RS256 서명 JWT. Redis에는 세션별 memberId·version·expiresAt만 저장하며 토큰 원문은 저장하지 않음. 별도 audience와 token_use로 액세스와 구분.
- 최초 로그인부터 8시간의 절대 세션 제한. 갱신해도 만료가 연장되지 않음.
- Redis Lua로 세대 비교·증가를 원자 처리. 과거 세대 재사용 시 세션 삭제 후 401. TTL은 갱신해도 연장하지 않음.
- JWT 검증 시 Redis 활성 세션·jti 블랙리스트와 DB 회원 상태를 확인. 로그아웃은 세션 삭제로 즉시 차단.
- 정확한 프론트 Origin 허용 목록, 쿠키 API의 Origin + 전용 헤더 검사.
- local은 issuer를 넣은 등록 정보만 켬. 하나도 없으면 로그인 시작 API가 503을 반환하며 외부 메타데이터를 조회하지 않음.

## API와 프론트 연결

| 요청 | 인증 | 동작 |
| --- | --- | --- |
| GET /api/v1/auth/sso/providers | 없음 | 켜진 로그인 방식 `{ "data": ["CORP", "DEV"] }` |
| GET /api/v1/auth/sso/login?provider=CORP\|DEV | 없음 | /oauth2/authorization/entra-corp 또는 entra-dev로 이동. provider가 없으면 켜진 것이 하나일 때 그쪽으로, 둘이면 포털 /login으로. 꺼진 provider는 400, 미설정 시 503 |
| GET /login/oauth2/code/entra-corp, /login/oauth2/code/entra-dev | OIDC 코드·state + 로그인 진행 쿠키(JWE) | 로그인 후 리프레시·브라우저 쿠키 설정, 플랫폼 콜백 또는 검증된 앱 복귀 흐름으로 302. 켜진 등록 정보의 주소만 받음 |
| POST /api/v1/auth/browser-token | 중앙 브라우저 쿠키 + CSRF 검사 | 회전 없이 액세스 JWT JSON 반환 |
| POST /api/v1/auth/refresh | 리프레시 쿠키 + CSRF 검사 | 액세스 JWT JSON 반환, 리프레시 쿠키 교체 |
| POST /api/v1/auth/logout | 브라우저/리프레시 쿠키 + CSRF 검사 | 플랫폼 세션 폐기, 쿠키 삭제, 204 |
| GET /actuator/health | 없음 | 헬스체크 |
| GET /api/v1/users/me | Authorization: Bearer | 활성 세션의 본인 회원 ID·이름·사번·부서·이메일·역할·로그인 테넌트(identityProvider: CORP·DEV) 조회, 캐시 금지 |
| 그 외 API | Authorization: Bearer | JWT + Redis 세션·블랙리스트 검증 |

갱신 응답:

```json
{ "data": { "accessToken": "...", "tokenType": "Bearer", "expiresIn": 300 } }
```

1. 로그인 버튼은 로그인 시작 URL로 브라우저를 이동시킵니다.
2. ACS는 리프레시·브라우저 쿠키를 설정합니다. 플랫폼 로그인은 AUTH_SUCCESS_URL로, 앱 로그인은 검증한 일회용 인계 코드로 원래 앱에 복귀합니다. 액세스·브라우저 토큰은 URL에 넣지 않습니다.
3. 콜백 화면은 browser-token API를 호출해 액세스 토큰을 메모리에 보관합니다.
4. 일반 API에는 Bearer 헤더를 사용합니다. 쿠키의 액세스 토큰은 인증하지 않습니다.
5. 새로고침 또는 만료 시 갱신을 실행합니다. 갱신 요청에는 오래된 Bearer 헤더를 붙이지 않습니다.
6. 갱신 실패 시 재시도를 중단하고 로그인 화면으로 이동합니다.

```typescript
const response = await fetch(authBaseUrl + '/api/v1/auth/browser-token', {
  method: 'POST',
  credentials: 'include',
  headers: { 'X-CSRF-Protection': '1' },
})
```

Origin은 브라우저가 설정합니다. browser-token/refresh/logout은 Origin이 없거나 허용 목록과 다르거나 X-CSRF-Protection이 1이 아니면 403입니다.
이 헤더는 비밀값이 아니라 비단순 요청을 만들어 CORS 사전 검사를 강제하는 용도입니다.
플랫폼 브라우저는 회전하지 않는 호스트 전용 브라우저 세션으로 액세스 토큰을 받으므로 다른 출처의 탭과도 회전 충돌이 없습니다. 기존 Refresh API를 사용하는 클라이언트는 여전히 직렬화해야 하며 옛 세대 재사용 시 세션이 폐기됩니다.

운영 쿠키는 __Host-gscode_refresh, Path=/, HttpOnly, Secure, SameSite=Strict이며 Domain을 지정하지 않습니다. __Host- 제약으로 다른 하위 도메인이 같은 이름의 부모 도메인 쿠키를 심는 것을 방지합니다. 인증 호스트의 모든 경로에 전송되지만 서버는 refresh/logout에서만 인증에 사용합니다.
운영 프론트와 인증 서버는 같은 HTTPS 사이트의 하위 도메인 구성을 전제로 합니다. 서로 다른 사이트에서 쿠키를 쓰는 구성은 별도 검토가 필요합니다.
local도 같은 Secure 쿠키를 사용하며 프론트와 인증 서버를 모두 HTTPS로 실행합니다.

## 환경과 로컬 HTTPS 실행

local/dev/prod 모두 실제 Azure OIDC 코드를 사용합니다. mock 로그인 API는 제거했습니다.
local은 HTTPS와 Secure 쿠키를 기본 사용하며, Azure 정보가 없을 때는 OIDC을 비활성화하고 로그인 시작에 503을 반환합니다.
dev/prod는 OIDC을 활성화해야 기동할 수 있습니다. local/dev/prod 혼용은 거절합니다.

**인증서 생성, Spring 실행, 프론트 `npm run dev:https`, Azure 등록값과 콜백 구현은 [인증 개발 가이드](../docs/wiki/03-conventions/auth-sso-development.md)를 따릅니다.**

JDK 21·PostgreSQL 16·Redis와 로컬 HTTPS 인증서를 준비한 뒤 저장소 루트에서 실행합니다. 백엔드는 루트 Gradle 멀티 프로젝트입니다([ADR 0008](../docs/wiki/02-architecture/adr/0008-backend-multi-project-shared-jwt.md)).

```powershell
$env:SPRING_PROFILES_ACTIVE = 'local'
# AUTH_DB_URL, AUTH_DB_USERNAME, AUTH_DB_PASSWORD를 실행 환경에 주입
.\gradlew.bat :auth:bootRun
```

주소는 `https://localhost:8082`입니다. 인증서는 기본적으로 저장소 루트 `.local-certs/`에서 읽습니다.
local은 JWT 키 위치를 지정하지 않으면 실행 때 키를 생성하므로 재시작 시 기존 액세스·리프레시 JWT가 무효가 됩니다.
배포·운영 백엔드가 토큰을 검증해야 하는 로컬 통합 테스트에서는 `AUTH_JWT_PUBLIC_KEY_LOCATION`, `AUTH_JWT_PRIVATE_KEY_LOCATION`으로 고정 키를 지정합니다. 둘 중 하나만 지정하면 기동하지 않습니다.
Spring은 `.env`를 자동으로 읽지 않습니다. 변수 목록은 `.env.example`에 있고 값은 IDE·셸 환경변수로 전달합니다.
S15P31A406-141에서 개발용 Azure 앱과 로컬 HTTPS 환경의 실제 로그인·토큰 재발급·로그아웃을 검증했습니다.
팀원별 최소 설정과 검증 결과는 [인증 개발 가이드](../docs/wiki/03-conventions/auth-sso-development.md)를 참고합니다.
사측 테넌트와 ALB·Ingress를 거치는 배포 환경 검증은 후속 작업입니다.

## Docker 실행

저장소 루트에서 `docker build -f auth/Dockerfile -t gscode-auth:local .`로 빌드합니다. 빌드 컨텍스트는 저장소 루트이고, 포함할 파일은 `auth/Dockerfile.dockerignore`가 정합니다.
Java 21 JDK로 bootJar를 만들고 UID/GID 10001의 JRE 컨테이너로 실행합니다. 테스트는 이미지 빌드 전에 별도로 실행합니다.
운영 노드(EKS t4g)는 arm64이므로 `docker buildx build --platform linux/arm64 -f auth/Dockerfile .`로 만듭니다. 빌드 단계는 빌드 머신 아키텍처로 돌고 실행 단계에는 `RUN`이 없어 x86 머신에서도 에뮬레이션 없이 빌드됩니다(ADR 0023). 배포·운영의 백엔드·프론트 Dockerfile도 같은 방식입니다.
로컬에서는 `.local-certs`의 인증서를 읽기 전용 마운트합니다. DB 환경변수를 설정한 PowerShell에서:

```powershell
$certDirectory = (Resolve-Path .local-certs).Path
docker run --rm --name gscode-auth -p 127.0.0.1:8082:8082 `
  --mount "type=bind,source=$certDirectory,target=/certs,readonly" `
  -e SPRING_PROFILES_ACTIVE=local `
  -e LOCAL_TLS_CERT=file:/certs/localhost.pem `
  -e LOCAL_TLS_KEY=file:/certs/localhost-key.pem `
  -e AUTH_DB_URL -e AUTH_DB_USERNAME -e AUTH_DB_PASSWORD `
  -e AUTH_REDIS_HOST=host.docker.internal `
  gscode-auth:local
```

Azure 연결 시 추가 OIDC 환경변수도 전달합니다. Docker Desktop의 호스트 DB 주소는 `host.docker.internal`을 사용합니다.
이미지는 `SERVER_ADDRESS=0.0.0.0`, `SERVER_PORT=8082`로 실행합니다. 호스트 포트는 위처럼 루프백에 공개합니다.
키 파일은 UID 10001이 읽을 수 있어야 하며 이미지에 포함하지 않습니다.

배포 환경은 `SPRING_PROFILES_ACTIVE=dev` 또는 `prod`를 지정하고 해당 환경의 DB·JWT 키·OIDC·프론트 설정을 주입합니다.
HTTPS는 ALB/Nginx에서 종료하고 앱 포트는 프록시에서만 접근하게 제한합니다. Forwarded 헤더 신뢰 범위는 인프라와 맞춥니다.
메모리 제한은 배포 설정에서, JVM 옵션은 `JAVA_TOOL_OPTIONS`로 지정합니다. DDL은 이미지 시작 시 자동 적용하지 않습니다.

## 운영 설정과 OIDC 활성화

- DB·Redis·플랫폼 JWT 키와 발급자/대상은 기존 환경별 설정을 유지합니다. Microsoft Issuer를 AUTH_JWT_ISSUER에 넣지 않습니다.
- 회사 Entra: AUTH_OIDC_CORP_ISSUER_URI, AUTH_OIDC_CORP_CLIENT_ID, AUTH_OIDC_CORP_CLIENT_SECRET. issuer가 있으면 켜지고 없으면 꺼집니다.
- 개발용 Entra: AUTH_OIDC_DEV_ISSUER_URI, AUTH_OIDC_DEV_CLIENT_ID, AUTH_OIDC_DEV_CLIENT_SECRET. AUTH_OIDC_DEV_ENABLED=false(기본 true)면 값이 있어도 끕니다. 개발이 끝나면 이 값 하나로 개발용 로그인을 없앱니다.
- Issuer는 특정 Entra 테넌트의 HTTPS v2 주소입니다. 메타데이터는 Issuer에서 탐색합니다. issuer를 넣으면 Client ID/Secret도 있어야 하고, 두 등록 정보의 테넌트는 달라야 합니다. dev/prod는 하나 이상 켜야 기동합니다.
- Redirect URI는 AUTH_PUBLIC_ORIGIN 뒤에 /login/oauth2/code/entra-corp, /login/oauth2/code/entra-dev를 붙인 주소이며 각 Entra 앱의 Web Redirect URI에 등록합니다. 운영은 https://auth.gscode.co.kr/login/oauth2/code/entra-dev, .../entra-corp입니다. 로컬 전용 도메인과 게이트웨이 연결은 [인증 개발 가이드](../docs/wiki/03-conventions/auth-sso-development.md#로컬-전용-도메인)를 따릅니다.
- 사용자 클레임은 등록 정보마다 AUTH_OIDC_<CORP|DEV>_NAME_CLAIM(name), _EMAIL_CLAIM(email)로 지정합니다. 기본값을 쓰면 항목을 생략합니다. 검증된 name은 `이름(사번)/부서`로 파싱하여 세 값을 저장합니다. 별도 employeeNo·부서 클레임은 필요하지 않습니다. 이름·부서는 각 100자, 사번은 영문·숫자·밑줄·하이픈 1~50자이며 형식 오류는 로그인을 거절합니다. 기존 회원은 같은 tid·oid로 로그인하면 프로필을 갱신합니다([DB 변경 0013](../docs/wiki/02-architecture/db-changes/0013-2026-10-29-member-profile-from-display-name.md)).
- 개발용 Entra 사용자 표시 이름은 `이름(SSAFY 학번)/SSAFY 프로젝트`로 설정하고 다시 로그인합니다. 앱은 부서나 학번을 임의로 보충하지 않습니다. 이전 회원의 employeeNo·department는 재로그인 전 NULL일 수 있으며 회원 ID·역할·상태는 유지합니다.
- ID 토큰의 tid는 그 등록 정보의 테넌트와 일치해야 하며 필수 사용자 정보가 없으면 회원과 세션을 생성하지 않습니다. 이름·이메일 기반 계정 병합이나 사번 자동 대체는 하지 않습니다. 운영 기존 회원의 식별자 변경은 [DB 변경 0007](../docs/wiki/02-architecture/db-changes/0007-2026-10-28-member-sso-subject-tenant.md)을 따릅니다.
- 누락·형식 오류 진단은 클레임 이름만 기록합니다. 토큰 원문·Secret·개인정보 값은 기록하지 않습니다. Microsoft 액세스·리프레시 토큰은 장기 저장하지 않습니다.
- AUTH_OIDC_FORCE_LOGIN(기본 true)은 prompt=login으로 Microsoft 화면에서 계정을 다시 확인합니다. false이면 Microsoft에 남은 로그인 세션으로 통과할 수 있습니다.
- 프론트의 AUTH_ALLOWED_ORIGINS·AUTH_SUCCESS_URL과 플랫폼 JWT 설정은 OIDC 설정과 별개입니다. VITE_ 변수에는 Client Secret을 넣지 않습니다.
- 진행 중 OIDC 요청(state별 PKCE 검증값·nonce·앱 복귀 state)은 서버에 두지 않고 `__Host-gscode_oidc_<state>` 쿠키(Secure·HttpOnly·SameSite=Lax, 10분)에 `dir`+`A256GCM` JWE로 담습니다([ADR 0060](../docs/wiki/02-architecture/adr/0060-oidc-login-state-jwe-cookie.md)). 브라우저당 최대 4개이고, 콜백에서 그 탭의 쿠키만 지우며 같은 쿠키로는 한 번만 성공합니다. 인증 서버는 HttpSession을 쓰지 않아 시작과 콜백이 다른 pod로 가도 됩니다.
- 쿠키 암호화 키는 `AUTH_LOGIN_STATE_KEY`(32바이트 난수 base64, `openssl rand -base64 32`)입니다. 바꿀 때는 이전 키를 `AUTH_LOGIN_STATE_PREVIOUS_KEY`에 10분 이상 둡니다. 비우면 기동할 때 임시 키를 만들어 인증 서버가 하나일 때만 로그인이 이어집니다. 운영은 SSM `auth/login-state-key`에서 읽습니다(차트 `secrets.auth.loginStateKey`).
- 앱 로그인 흐름(`/_gscode/auth/start` → `apps/login` → `/_gscode/auth/callback`)도 로그인 전에는 서버에 쓰지 않습니다. 앱 주소 흐름 쿠키(흐름 ID·호스트·돌아갈 경로)와 인증 주소로 넘기는 state(흐름 ID·호스트)를 같은 키의 JWE로 만들고, 중앙 로그인을 확인한 뒤에만 일회용 코드를 Redis(`auth:app-flow:*`)에 둡니다(S15P31A406-600).
- 같은 브라우저의 여러 탭이 함께 로그인을 마치면, 로그인 성공 뒤 Redis 잠금(`SET NX`)으로 줄을 세워 브라우저 토큰 하나를 같이 씁니다. Redis에는 토큰 원문 대신 암호화한 값만 둡니다. 로그인 전 단계는 Redis에 쓰지 않습니다.
- 신뢰할 프록시와 외부 HTTPS 주소를 명시하며 입력된 Forwarded 헤더를 무조건 신뢰하지 않습니다.

설정 파일과 첫 로그인 확인은 [인증 개발 가이드](../docs/wiki/03-conventions/auth-sso-development.md), 결정과 전환 범위는 [ADR 0037](../docs/wiki/02-architecture/adr/0037-entra-oidc-login.md)을 따릅니다.
## 데이터 관리와 범위

DDL은 자동 적용하지 않습니다. 기존 member 테이블이 있다면 컬럼·제약이 일치하는지 먼저 확인합니다.
auth_session과 refresh_token 테이블은 추가하지 않습니다. 기존 설치의 테이블은 자동 삭제하지 않습니다.
Redis 세션은 절대 만료에 맞춰 자동 삭제되며 과거 토큰 이력을 저장하지 않습니다.

이 서버의 로그아웃은 플랫폼 세션만 폐기합니다. Azure AD SLO는 아직 구현하지 않았습니다.
대신 OIDC 요청의 prompt=login으로 다음 로그인에서 Microsoft가 계정을 다시 확인합니다.
배포·운영 API 모듈의 인증 연결, 즉시 폐기 전파, 역할·소유권 검사, 동적 CORS 앱 등록은 후속 작업입니다.
각 서비스가 서명만 검증하면 이 서버에서의 즉시 폐기 검사를 공유하지 못하므로 전체 플랫폼 로그아웃 완료로 간주하지 않습니다.
DB·Redis 장애 시 인증·갱신을 우회 허용하지 않습니다. 갱신·로그아웃 저장소 오류는 503이며 실패한 로그아웃을 성공으로 표시하지 않습니다.
인증 서버는 역할 변경 시 Redis의 사용자별 epoch를 교체해 기존 세션과 액세스 JWT를 즉시 거부합니다. 서명만 검증하는 다른 API 모듈에는 별도의 세션 폐기 검사가 필요합니다.

## 검증

```powershell
.\gradlew.bat :auth:build
```

Docker로 PostgreSQL 16과 Redis를 띄우는 Testcontainers 테스트이므로 Docker가 필요합니다.
JWT 위조·만료·발급자·대상 검증, 회전·재사용·동시 갱신, 로그아웃·회원 비활성화, CORS·CSRF·쿠키를 검사합니다.
재발급 처리 중 만료는 401로 거절하며 expiresIn은 실제 액세스 JWT의 남은 수명으로 계산합니다. 로그아웃·갱신 경합, 블랙리스트 중복 등록·쓰기 실패도 검사합니다.
OIDC 테스트는 합성 HTTP 서버의 실제 코드 교환·JWKS 조회·서명 검증으로 잘못된 토큰, state·nonce·PKCE, 재전송과 다중 탭·앱 복귀를 검증합니다.
이 자동 테스트는 실제 Entra 테스트와 별개입니다. 2026-10-20의 개발용 Azure 앱 수동 검증은 당시 SAML 구현에 대한 기록입니다.
OIDC 전환 이후 개발용·사측 앱의 실제 로그인과 클레임은 S15P31A406-316에서 다시 검증해야 합니다.

## Redis 실행과 저장 구조

로컬에서 `docker compose -f compose.redis.yml up -d`로 실행합니다. 종료는 같은 명령의 `up -d` 대신 `down`을 사용합니다.
Redis는 비밀번호(requirepass)를 요구합니다(S15P31A406-547). 실행 전에 셸 환경변수나 `auth/.env`에 `AUTH_REDIS_PASSWORD`를 넣고, 인증 서버도 같은 값으로 실행합니다.
127.0.0.1:6379만 공개하며 컨테이너 256MiB, maxmemory 128MiB, noeviction을 사용합니다. 이 수치는 부하 검증 시작값이며 수용량 보장이 아닙니다.
로컬 구성은 영속화하지 않으므로 재시작 시 재로그인이 필요합니다. 운영에 그대로 복사하지 않습니다.

| Redis 키 | 데이터 | 만료 |
| --- | --- | --- |
| `auth:member:{memberId}:epoch` | String: 사용자별 무작위 UUID, 역할 변경 시 교체 | 새 로그인 세션의 절대 만료 이상, 역할 변경 시 최대 8시간 |
| `auth:session:{sid}` | Hash: memberId, version(회전 세대, 최초 1), epoch(로그인 당시 사용자 폐기 표식), expiresAt(epoch seconds) | 최초 로그인 + 8시간, EXPIREAT |
| `auth:blacklist:{jti}` | 문자열 1 | 해당 액세스 JWT의 남은 수명 |

연결 설정은 AUTH_REDIS_HOST, AUTH_REDIS_PORT(기본 6379), AUTH_REDIS_USERNAME, AUTH_REDIS_PASSWORD, AUTH_REDIS_SSL입니다.
local만 host가 localhost로 기본 설정됩니다. dev/prod는 반드시 호스트를 전달합니다.
실제 환경에서는 접근 가능한 서버를 제한하고 ACL·TLS를 구성합니다. Redis는 일반 캐시와 분리하고 noeviction 정책을 유지합니다.
운영(platform-apps 차트)은 Redis에 비밀번호(`redis.auth.enabled`, SSM `auth/redis-password`)를 걸어 인증 서버에만 `AUTH_REDIS_PASSWORD`로 넣고, NetworkPolicy로 인증 서버 pod의 수신만 받습니다(S15P31A406-547).
블랙리스트가 임의 퇴출되면 차단 토큰이 다시 허용될 수 있습니다. 메모리 부족 시 쓰기가 실패하므로 사용량·쓰기 실패를 관찰합니다.
스냅샷 복원이나 오래된 복제본 승격 시 삭제된 세션·과거 세대가 되살아날 수 있습니다. 그런 복구에서는 인증 데이터를 초기화하고 전체 재로그인을 요구합니다.
리프레시 JWT의 audience는 액세스 audience 뒤에 `:refresh`를 붙이며 token_use=refresh, sid, sub, version, iat, exp를 검증합니다.
액세스 JWT는 token_use=access이며 리프레시 세대와 비교하지 않습니다. 따라서 정상 회전 중 진행 중인 액세스 요청이 불필요하게 무효화되지 않습니다.
특정 액세스만 차단할 때 검증된 JWT를 내부 AccessTokenBlocklist.block에 전달할 수 있습니다. 외부 관리 API는 제공하지 않습니다.
다른 백엔드에서도 동일한 세션·블랙리스트 검사를 연결해야 플랫폼 전체에 차단이 적용됩니다.
OIDC 로그인 요청의 임시 HttpSession 공유는 이번 Redis 저장과 별개입니다.

저장소 전환 시 기존 무작위 리프레시 쿠키와 token_use 없는 액세스 JWT는 더 이상 사용하지 않습니다. 배포 시 재로그인이 필요합니다.

## 사용자·역할 관리 (S15P31A406-29)

ADMIN 전용 사용자 목록·상세·역할 변경 API와 `PlatformAuthorization` 메서드 보안을 제공합니다. DB 역할 UPDATE 후 커밋 전에 Redis epoch를 교체해 해당 회원의 기존 플랫폼 세션을 모두 무효화합니다. 로그인·갱신은 공유 잠금, 역할 변경은 배타 잠금으로 직렬화하며 DB에 인증 버전은 저장하지 않습니다. 역할 변경 이력은 저장하지 않습니다. 기존 블랙리스트는 유지합니다.

배포 전 스키마 적용 및 재로그인이 필요합니다. 기존 인증 버전 컬럼은 [remove-db-auth-version.sql](scripts/remove-db-auth-version.sql)을 수동 적용해 제거합니다. 최초 관리자 지정은 인증 트래픽 차단 상태에서 SQL 실행과 대상 Redis epoch 삭제를 함께 수행해야 합니다. 기존 설치의 역할 변경 이력 테이블은 모든 인증 인스턴스를 새 코드로 전환한 뒤 [remove-role-history.sql](scripts/remove-role-history.sql)을 수동 적용해 삭제합니다. API 사용법, 최초 ADMIN 설정, 다른 모듈 적용 범위는 [권한 개발 가이드](../docs/wiki/03-conventions/authorization-development.md)를 참고합니다.

## 앱 URL 인증 (146번)

도메인별 Redis 우선 권한 검사, 앱 직접 접속과 SSO 복귀, 탭별 일회용 코드와 로그인 세션 폐기를 구현합니다. 앱 캐시가 있으면 앱 DB 조회는 0회이며, 캐시 미스에서는 한 번만 조회합니다. 회원의 역할·활성 여부·부서는 권한을 만드는 값이라 Redis에 두지 않고 DB에서 기본 키로 읽어 pod 메모리에 1초만 둡니다(S15P31A406-548·598, [ADR 0059](../docs/wiki/02-architecture/adr/0059-auth-decision-member-memory-cache.md)). `gscode_access_changed`의 members 알림·역할 변경이 바로 지우고, `AUTH_MEMBER_CACHE_TTL=0s`면 요청마다 DB를 읽습니다. 앱 요청 판정에 필요한 Redis 값(브라우저 세션, 로그인 세션, 회원 세대, 앱 캐시)은 Lua 한 번으로 읽습니다. DB 연결 풀은 5개(`AUTH_DB_POOL_SIZE`)입니다.
설정·경로는 [API 명세](../docs/wiki/02-architecture/api-spec.md#앱-url-인증-계약-s15p31a406-146), 배포는 [Gateway 차트](../infra/helm/app-access/README.md), 설계와 정합성 한계는 [ADR 0016](../docs/wiki/02-architecture/adr/0016-app-host-authentication-envoy.md)를 참고합니다.

전환 시 중앙 브라우저 쿠키가 없는 기존 로그인은 재로그인이 필요합니다. DB 테이블·컬럼 변경은 없습니다. 앱 인증은 AUTH_APP_ACCESS_ENABLED=true와 Gateway 정책을 함께 적용해야 동작합니다.

공개 범위(S15P31A406-418): 확인용(dev) 주소는 앱 담당자·승인자·관리자만, 운영 주소는 앱 담당자·승인자·관리자와 앱의 공개 범위에 든 사용자만 엽니다. 공개 범위는 그 앱의 `APPROVED` 공개 요청 중 가장 최근 것(`closed_at`, `publish_request_id` 내림차순)에서 고른 사내 전체·부서·사용자이고, 승인된 요청이 없으면 사내 전체입니다. 부서는 회원의 `member.department`와 정확히 같아야 합니다. 공개 범위는 앱 캐시에 넣고, 회원 부서는 DB에서 읽은 회원 정보로 비교합니다(S15P31A406-548부터). 범위 밖이면 기존 403 안내 화면(「접근 권한이 있는 사용자만」)을 그대로 씁니다. 테이블은 [DB 변경 0017](../docs/wiki/02-architecture/db-changes/0017-2026-11-02-publish-access-scope.md)입니다.

브라우저 요청은 로그인 → 배포 상태 → 권한 순서로 판정합니다(S15P31A406-253). 로그인하지 않은 사람은 없는 앱·멈춘 앱 주소에서도 404 대신 로그인으로 가고, 앱 쿠키는 지금처럼 로그인 후 배포 상태·권한을 통과해야 발급합니다. `AUTH_PUBLIC_ORIGIN`은 운영에서 `https://auth.<SERVICE_BASE_DOMAIN>`(포트 없음)이고, 로컬(기본 도메인이 `.localhost`)은 OIDC ACS가 등록된 호스트 인증 서버 `https://localhost:8082`를 그대로 씁니다. 로컬에서 켜는 순서는 [로컬 통합 테스트 3-1절](../docs/wiki/03-conventions/local-e2e.md#3-1-로컬-kubernetes-배포-실행-환경)에 있습니다.

검증 명령: 루트에서 ./gradlew :auth:test :auth:ktlintCheck, deployment/frontend에서 npx vitest run 및 npm run build. AppAccessIntegrationTests와 기존 저장소 통합 테스트에는 Docker가 필요합니다. SamlBrowserFlowTests는 저장소를 대체하고 실제 OIDC 서명·필터를 검증합니다.

권한 캐시 기본값은 정상 30초·미등록 5초·주기 갱신 10초입니다. 변경 시 무효화와 알림 수신, 유실 시 TTL 보정 및 운영 쓰기 계약은 [ADR 0016의 캐시 절](../docs/wiki/02-architecture/adr/0016-app-host-authentication-envoy.md#앱회원-권한-redis-캐시-146번)을 따릅니다. 역할 변경 API는 Redis epoch를 교체해 기존 세션을 즉시 차단합니다. 별도 SQL로 바꾼 회원 상태나 앱 변경의 캐시 반영은 알림·주기 갱신·TTL로 보정하며, 로그아웃은 Redis 로그인 세션을 즉시 폐기합니다. Cache 테스트는 실제 DB 미조회·동시 무효화·커밋/롤백·리스너 재연결을 검증합니다. Redis Lua·PostgreSQL 알림 통합 테스트는 Docker가 필요합니다.

최근 사용 목록은 같은 앱·회원 항목당 30초에 한 번만 기록합니다. 여러 인증 서버의 동시 요청도 Lua에서 합치며, 생략한 기록은 목록 TTL 연장·정리도 수행하지 않습니다. 사용 시각은 갱신 대상 선정용 근삿값이며 권한 캐시 TTL이나 로그인 세션 만료를 연장하지 않습니다.

SSO가 유효한 기존 브라우저 세션을 재사용하면 Refresh 쿠키를 다시 발급하지 않습니다. BrowserLoginConcurrencyTests는 기존 Refresh API 회전과 경합해도 쿠키 덮어쓰기나 세션 폐기가 발생하지 않는지 검증합니다. OPTIONS도 명시적으로 권한 검사를 거칩니다.

포털 앱 보기의 iframe(S15P31A406-362)은 앱 쿠키가 없을 때 iframe 안에서 start → apps/login → callback 302 왕복으로 앱 쿠키를 받습니다. 외부 인증은 `Sec-Fetch-Dest`가 `document`뿐 아니라 `iframe`인 GET/navigate도 로그인 시작으로 보냅니다. 중앙 세션이 없으면 Entra가 iframe에 뜨지 않으므로 `apps/login`은 iframe 요청에 SSO 대신 401 「로그인 필요」 HTML(`reason: 'login-required'` 메시지)을 주고, 포털이 창 전체를 앱 주소로 옮깁니다. 앱 접근 경로의 리다이렉트 응답만 CSP `frame-ancestors`를 포털 출처(`AUTH_SUCCESS_URL`의 출처)로 바꾸고, 나머지 응답은 `frame-ancestors 'none'`입니다. 설계는 [ADR 0028 갱신 메모](../docs/wiki/02-architecture/adr/0028-portal-app-viewer.md#갱신-메모-iframe-안의-앱-로그인-왕복-s15p31a406-362-2026-10-28)를 따릅니다.

앱 접근 에러는 공통 Vue 화면에서 생성한 정적 HTML로 응답합니다. 수정 후 deployment/frontend에서 npm run build:error-pages로 인증 서버 리소스도 갱신하며, npm run check:error-pages로 누락을 확인합니다. 로컬 Vue 화면은 /errors/403, 실제 정적 HTTP 응답은 /__error-pages/403에서 확인합니다(프론트 개발 서버 전용). 생성물·문구·검증 계약은 [ADR 0016의 공통 에러 화면 절](../docs/wiki/02-architecture/adr/0016-app-host-authentication-envoy.md#공통-에러-화면-146번)을 따릅니다.

## 썸네일 촬영 토큰 (S15P31A406-261)

앱 썸네일 자동 촬영의 Playwright가 확인용 주소를 그릴 수 있도록, 배포 플랫폼이 서명한 촬영 토큰(HS256, 10분)을 앱 주소 외부 인증에서 받습니다. 그 앱의 확인용 호스트에서 GET·HEAD만 통과하고, 공개 주소·다른 앱·변경 메서드는 401입니다. 계측 경로(`/actuator/health`·`/actuator/prometheus`)는 계측 JWT만 받습니다([ADR 0016 「썸네일 촬영 토큰 예외」](../docs/wiki/02-architecture/adr/0016-app-host-authentication-envoy.md#썸네일-촬영-토큰-예외-s15p31a406-261), [ADR 0029](../docs/wiki/02-architecture/adr/0029-thumbnail-capture-token-playwright.md)).

- 설정: `THUMBNAIL_CAPTURE_KEY`(`auth.app-access.service-tokens.thumbnail-capture-key`). 배포 플랫폼과 같은 32바이트 이상 비밀키이고, 비우면 촬영 토큰을 모두 거절합니다.
- 운영: SSM `/gscode/prod/service-tokens/thumbnail-capture-key`, 플랫폼 차트 `secrets.auth.thumbnailCaptureKey`(기본 꺼짐).

## 앱 일별 접속 기록 (189번 후속 구현)

인증·권한·Origin 검사를 모두 통과한 사용자 문서 요청(`GET`, `Sec-Fetch-Mode=navigate`, `Sec-Fetch-Dest=document`)을 공유 PostgreSQL의 `app_daily_access`에 기록합니다. 계측 토큰 요청·거절 요청·API·정적 파일 요청은 제외하며, 앱의 최종 응답 코드와 SPA 내부 이동은 확인하지 않습니다. 앱 ID는 권한 검사에 사용한 앱 캐시, 환경은 검증한 호스트, 회원 ID는 인증 결과에서 가져옵니다. 관리자·승인자도 기록하고 운영 관리가 조회 시 현재 `member.role`로 제외합니다.

- 요청 시각을 큐 제출 전에 캡처하고 `Asia/Seoul`로 `access_date`를 계산합니다. 큐 대기 중 자정이 지나도 날짜가 바뀌지 않습니다.
- 인증 스레드에서는 큐에 제출만 합니다. 전용 작업자 1개·대기 작업 최대 256개로 제한하며, 큐가 차면 로그를 남기고 기록을 생략합니다. 인증 스레드에서 DB 작업을 대신 수행하지 않습니다.
- 작업자는 `auth:daily-access:{appId}:{DEV|PROD}:{memberId}:{KST 날짜}`의 Redis 해시에 요청 시각과 키 소유 토큰을 두고, Lua에서 요청 시각 간격이 5분 이상인지 원자적으로 검사합니다. 같은 조합의 첫 요청과 직전 기록 요청에서 5분 이상 지난 요청만 씁니다. 큐 지연이 새 5분 제한을 만들거나 역순 요청이 최신 제한을 덮어쓰지 못하게 합니다. 해시에는 정리용 5분 TTL을 두고, 기록을 생략한 요청은 TTL을 연장하지 않습니다. 자정 이후는 새 키를 사용합니다.
- 쓰기는 별도 트랜잭션(3초 제한)의 UPSERT이며, `GREATEST(기존 시각, 새 시각)`로 역순 요청이 마지막 접속 시각을 되돌리지 못하게 합니다.
- DB 쓰기 실패 시 자신의 Redis 제한 키만 비교·삭제해 다음 접속이 재시도하게 합니다. Redis 오류·해제 오류·큐 포화도 로그에 예외 종류만 남기며 토큰·쿠키·회원 정보·URL을 남기지 않습니다. 기록 실패는 이미 허용된 인증 결과를 바꾸지 않습니다. 기존 인증 저장소 장애의 503 정책은 유지합니다.
- 정상 수집 중 마지막 접속 시각은 실제보다 최대 약 5분 이를 수 있습니다. 기록은 영속 큐가 아니므로 장애·프로세스 종료·큐 포화 때 누락될 수 있습니다. 플랫폼 전체 인정 접속이 0건인 날을 공백일로 보는 운영 관리의 기준은 실제 무접속·수집 장애를 구분하거나 부분 누락을 찾지 못합니다.
- 보관·삭제는 운영 관리가 담당합니다. 100일 이상 보관하고 00:30 정리 배치에서 오래된 행을 지웁니다. 인증 서버에 삭제 배치를 추가하지 않습니다.

스키마 기준은 [공유 ERD](../docs/wiki/02-architecture/erd.md#접속-기록-테이블)이며, DDL은 인증·배포·운영 관리 공통 원본 [`common/db/schema.sql`](../common/db/schema.sql)에 있습니다. 인증 서버에는 스키마 사본을 두지 않고, 통합 테스트도 이 원본으로 DB를 만듭니다. 새 스키마 계약은 추가하지 않습니다.

운영에서 인증 DB 계정을 분리했다면 스키마 적용 계정과 달리 접속 기록의 SELECT·INSERT·UPDATE 권한이 모두 있어야 합니다. `ON CONFLICT`·`GREATEST`가 기존 값을 읽기 때문에 SELECT도 필요합니다. 제한한 스키마·ENUM에는 USAGE도 허용합니다. 아래 `auth_db_role`은 실제 인증 서버 DB 역할로 바꾸고 DBA가 수동 적용합니다. 인증 서버에는 기록 삭제 권한을 주지 않습니다.

```sql
GRANT SELECT, INSERT, UPDATE ON TABLE app_daily_access TO auth_db_role;
```

앱 캐시에 `app_id`가 추가되어 앱 데이터 키만 `auth:{access-cache}:apps:data:v2:{domain}`으로 구분합니다. 이전 바이너리의 캐시를 새 모델로 해석하지 않으며, 회원 키·세대·최근 사용 목록과 무효화 계약은 유지합니다. 이전 앱 데이터는 원래 TTL로 만료됩니다.
공개 범위(S15P31A406-418)로 앱 캐시에 `accessScope`, 회원 캐시에 `department`가 더해져 데이터 키를 앱 `apps:data:v3:{domain}`, 회원 `members:data:v2:{memberId}`로 올렸습니다. 이전 형식(부서 없는 회원, 범위 없는 앱)을 새 모델로 읽어 범위 밖 사용자를 잘못 막거나 열지 않게 하기 위해서이며, 세대·최근 사용 목록·잠금 키와 무효화 계약은 그대로입니다.

검증은 루트의 `./gradlew :auth:build`로 수행합니다. 문서 판별·거절/계측 제외·KST 경계·비동기 제출·큐 포화·기록 실패는 단위 테스트, DEV/PROD·Redis 동시 요청/TTL/키 소유권·UPSERT 역순·스키마 재적용은 PostgreSQL 16·Redis Testcontainers 통합 테스트로 확인합니다.

## 앱 모니터링 서비스 토큰 (173번)

인증 서버가 기존 RSA 서명 키로 발급한 **RS256 서비스 JWT**를 사용합니다. 계측과 ops의 배포 플랫폼 내부 호출을 용도별로 분리합니다. `token_use=instrumentation`으로 사용자 로그인 JWT와 구분하며 사용자 역할·로그인 세션은 넣지 않습니다. [ADR 0021](../docs/wiki/02-architecture/adr/0021-app-monitoring-service-tokens.md)에 계약을 기록합니다.

### 만료와 용도

기본 유효기간은 **90일**이며 `AUTH_INSTRUMENTATION_TOKEN_TTL`로 1초 이상 365일 이하에서 설정합니다. 자동 갱신·리프레시 API는 제공하지 않습니다. 만료 전에 인증 담당이 재발급해 Secret을 교체합니다. `iss`는 기존 `AUTH_JWT_ISSUER`이며 `iat`·`exp`·무작위 UUID `jti`가 필수입니다.

| purpose | 검증 경로 | aud | scope | sub |
| --- | --- | --- | --- | --- |
| `HEALTH_CHECK` | 앱 GET `/actuator/health` | `gscode-app-access` | `app:health:read` | `ops-health-check` |
| `PROMETHEUS` | 앱 GET `/actuator/prometheus` | `gscode-app-access` | `app:metrics:read` | `prometheus-scrape` |
| `METRICS_TARGETS` | 운영 관리 GET `/internal/v1/metrics/targets` | `gscode-ops-metrics` | `metrics:targets:read` | `prometheus-discovery` |
| `OPS_DEPLOYMENT_INTERNAL` | 배포 플랫폼 `/internal/**` (각 API의 메서드·쿼리 허용) | `gscode-deployment-internal` | `deployment:internal` | `ops-backend` |
| `DEPLOYMENT_OPS_INTERNAL` | 운영 관리 `/internal/v1/apps/**` (앱 로그 INT-06, [ADR 0036](../docs/wiki/02-architecture/adr/0036-app-logs-via-ops-internal-api.md)) | `gscode-ops-internal` | `ops:internal` | `deployment-backend` |

각 JWT는 위 한 가지 용도만 갖습니다. 검증자는 RS256 서명·iss·exp·iat·정확한 단일 aud·scope·sub·token_use·jti를 검사합니다. 현재 Secret의 JWT와도 SHA-256 고정 길이 해시를 상수 시간 비교하므로, Secret 교체 후 이전 JWT는 만료 전에도 거절됩니다. 시계 오차를 허용하지 않으므로 서버 시각을 동기화합니다.

앱 호출은 개발·공개 주소에 `Authorization: Bearer <JWT>`를 붙입니다. 로그인 쿠키가 없을 때만 서비스 인증을 사용합니다. 쿼리(빈 쿼리 포함)·끝 슬래시·하위 경로·다른 메서드·용도가 다른 JWT는 401입니다. 미등록·미배포·중지 앱은 404, 저장소 장애는 503입니다. 앱으로는 Authorization·GSCode 인증 쿠키·위조한 회원 ID를 전달하지 않습니다.

### 관리자 발급 API와 파일 저장

`POST /api/v1/auth/service-tokens`는 **유효한 ADMIN 플랫폼 액세스 JWT**만 허용합니다. 무인증·계측 JWT는 401, DEVELOPER·REVIEWER는 403입니다. 본문은 `{ "purpose": "HEALTH_CHECK" }`처럼 purpose만 받습니다. 201 응답의 `data`에는 `accessToken`·`tokenType`·`purpose`·`audience`·`scope`·`expiresAt`가 있습니다. 응답은 캐시하지 않습니다. 발급 API의 요청·응답 본문과 Authorization은 프록시·APM·콘솔 로그에 수집하지 않습니다.

ADMIN 로그인으로 얻은 액세스 JWT를 접근 제한 파일에 저장한 뒤 Node 24로 아래 도구를 실행합니다. 로컬 HTTPS도 신뢰한 CA를 사용하며 TLS 검증을 끄지 않습니다. 예시 경로는 저장소 밖의 접근 제한 디렉터리를 먼저 준비합니다.

```sh
node auth/scripts/issue-instrumentation-token.mjs --auth-origin https://auth.gscode.co.kr --admin-token-file /secure/gscode/admin-access.token --purpose HEALTH_CHECK --output /secure/gscode/health-check.token
node auth/scripts/issue-instrumentation-token.mjs --auth-origin https://auth.gscode.co.kr --admin-token-file /secure/gscode/admin-access.token --purpose PROMETHEUS --output /secure/gscode/prometheus.token
node auth/scripts/issue-instrumentation-token.mjs --auth-origin https://auth.gscode.co.kr --admin-token-file /secure/gscode/admin-access.token --purpose METRICS_TARGETS --output /secure/gscode/metrics-targets.token
node auth/scripts/issue-instrumentation-token.mjs --auth-origin https://auth.gscode.co.kr --admin-token-file /secure/gscode/admin-access.token --purpose OPS_DEPLOYMENT_INTERNAL --output /secure/gscode/ops-deployment-internal.token
```

도구는 관리자 파일의 CR·LF를 제거하고 네트워크·HTTP·응답 검증이 성공한 뒤에만 JWT를 **개행 없이** 파일에 씁니다. 실패하면 파일을 만들지 않고 종료 코드 1로 끝내며 기존 파일은 덮어쓰지 않습니다. 토큰을 화면·명령 인자에 출력하지 않습니다. POSIX 파일 권한은 0600이며 Windows에서는 상위 디렉터리 ACL로 제한합니다. 발급 성공 뒤에도 다음 Secret 주입과 검증자 재시작까지 완료해야 새 토큰을 사용할 수 있습니다.

### ops 내부 호출 Secret 생성

운영에서는 `OPS_DEPLOYMENT_INTERNAL` JWT를 SSM SecureString에 등록하고 플랫폼 차트의 ExternalSecret으로 Secret을 만듭니다(ADR 0023). 이 도구와 차트는 자동 재발급·자동 재시작을 하지 않습니다. 실제 AWS 등록·차트 활성화는 대상 계정·리전·클러스터를 확인하고 사람이 승인한 뒤 수행합니다.

1. 위 발급 명령으로 JWT를 저장합니다. 인증 서버에 새 purpose 지원이 배포되어 있어야 하며, 기존 인증 서버의 공개키 PEM도 파일로 준비합니다. 파일은 저장소 밖의 접근 제한 디렉터리에 둡니다.
2. Node 24·AWS CLI v2가 있는 관리 환경에서 다음 명령으로 등록합니다. 계정 ID는 실제 적용할 계정으로 바꿉니다. 공개키 파일은 기존 `AUTH_JWT_PUBLIC_KEY_LOCATION`이 가리키는 키와 같습니다.

   ```sh
   node auth/scripts/publish-ops-internal-token.mjs --token-file /secure/gscode/ops-deployment-internal.token --public-key-file /secure/gscode/jwt-public.pem --issuer https://auth.gscode.co.kr --aws-region us-east-2 --expected-account-id '<AWS_ACCOUNT_ID>'
   ```

   도구는 RS256 서명·발급자·용도 클레임·유효기간을 먼저 확인하고, `sts get-caller-identity` 결과가 예상 계정과 같을 때만 `/gscode/prod/service-tokens/ops-deployment-internal`을 SecureString으로 만듭니다. AWS CLI에는 원문 대신 임시 파일 경로를 넘기고 성공·실패 모두 임시 파일을 지웁니다. 원본 JWT 파일은 재시도할 수 있도록 보존합니다. 기본적으로 기존 파라미터를 덮어쓰지 않으며, 교체를 승인받은 경우에만 `--replace`를 추가합니다. 필요하면 `--aws-profile <프로필>`·`--ssm-prefix /gscode/<환경>`을 지정합니다. prefix는 차트의 `global.ssmPrefix`와 같아야 합니다. 기존 ESO Pod Identity는 이 prefix 아래를 읽으므로, 운영 기본 경로에는 IAM 변경이 필요하지 않습니다.
3. 운영 담당자가 플랫폼 앱의 GitOps 값에 다음 설정을 반영합니다. 직접 `helm upgrade`로 적용하지 않고 기존 Argo CD 배포 경로를 사용합니다.

   ```yaml
   opsDeploymentInternal:
     enabled: true
     secretName: gscode-ops-deployment-internal-v1
   ```

   플랫폼 차트가 ExternalSecret을 만들고 `gscode-parameter-store`에서 JWT를 읽어 `gscode` 네임스페이스의 `gscode-ops-deployment-internal-v1` Secret / `token` 키를 생성합니다. ops와 배포 플랫폼 Deployment에는 같은 Secret의 키가 `OPS_DEPLOYMENT_INTERNAL_TOKEN`으로 주입됩니다. 기본값 `enabled: false`에서는 Secret 생성과 주입을 하지 않아 발급 전 기존 서버 배포를 막지 않습니다. 활성화 후 Secret을 만들지 못하면 해당 Pod는 누락된 필수 Secret을 기다리므로 SSM 등록을 먼저 완료합니다. ops의 replicas는 이 설정으로 바뀌지 않습니다.
   반대 방향(배포 플랫폼 → 운영 관리, 앱 로그) JWT는 `--purpose DEPLOYMENT_OPS_INTERNAL`로 발급하고, 같은 등록 도구에 `--purpose DEPLOYMENT_OPS_INTERNAL`을 붙여 `<prefix>/service-tokens/deployment-ops-internal`에 등록한 뒤 차트의 `deploymentOpsInternal.enabled`를 켭니다. Secret은 `gscode-deployment-ops-internal-v1`, 환경 변수는 두 백엔드 모두 `DEPLOYMENT_OPS_INTERNAL_TOKEN`입니다. 등록 도구는 용도마다 클레임(`sub`·`aud`·`scope`)을 확인하므로 다른 용도의 JWT는 등록하지 않습니다.
4. 운영 담당자가 다음 읽기 전용 명령으로 동기화를 확인합니다. Secret 전체 YAML이나 `data`는 출력하지 않습니다.

   ```sh
   kubectl --context '<운영 컨텍스트>' -n gscode wait --for=condition=Ready externalsecret/gscode-ops-deployment-internal-v1 --timeout=120s
   kubectl --context '<운영 컨텍스트>' -n gscode get secret gscode-ops-deployment-internal-v1 -o name
   ```

   이후 필요한 Pod 교체와 실제 API 호출 검증은 운영 담당자가 진행합니다. 교체 후의 토큰은 새 프로세스부터 읽으며, 단순 SSM·Secret 갱신만으로 실행 중인 프로세스의 환경변수가 바뀌지 않습니다. 담당자에게 전달할 참조는 `gscode` / `gscode-ops-deployment-internal-v1` / `token`입니다.

등록 도구에는 해당 SSM 파라미터의 `ssm:PutParameter` 권한이 필요합니다. 기본 KMS 키 `aws/ssm`을 쓰며 Terraform이 토큰을 생성하거나 토큰 값을 state에 넣지 않습니다. AWS CLI의 파일 인자 방식은 [공식 문서](https://docs.aws.amazon.com/cli/latest/userguide/cli-usage-parameters-file.html)를 따릅니다.

검증은 외부 계정·클러스터를 바꾸지 않고 실행합니다. AWS 호출은 테스트에서 대체하며, 차트 테스트에는 Helm이 필요합니다(`HELM_BINARY`로 경로 지정 가능).

```sh
node --test auth/scripts/tests/*.test.mjs infra/helm/platform-apps/tests/*.test.mjs
```

### Secret 주입과 전달

| purpose | Secret 이름 / 키 | 검증자 설정 | 호출자 |
| --- | --- | --- | --- |
| HEALTH_CHECK | `gscode-app-access-health-v1` / `token` | 인증 서버 `AUTH_APP_ACCESS_HEALTH_CHECK_TOKEN` | 운영 관리 `HEALTH_CHECK_TOKEN` |
| PROMETHEUS | `gscode-app-access-prometheus-v1` / `token` | 인증 서버 `AUTH_APP_ACCESS_PROMETHEUS_TOKEN` | Prometheus 수집 job의 credentials_file |
| METRICS_TARGETS | `gscode-metrics-targets-v1` / `token` | 운영 관리 `METRICS_TARGETS_TOKEN` (운영 담당 연결) | Prometheus http_sd_configs의 credentials_file |
| OPS_DEPLOYMENT_INTERNAL | `gscode-ops-deployment-internal-v1` / `token` | 배포 플랫폼 `OPS_DEPLOYMENT_INTERNAL_TOKEN` | 운영 관리 `OPS_DEPLOYMENT_INTERNAL_TOKEN` (실제 클라이언트 연결 시) |

내부 호출용 Secret은 EKS 플랫폼 앱 네임스페이스 `gscode`에 생성합니다(ADR 0023). 운영 관리와 배포 플랫폼은 **동일한 발급 JWT**를 참조합니다. 인증 서버의 RSA 개인키는 인증 서버만 보관하고, 배포 플랫폼은 기존 공개키로 서명을 확인합니다. 위 이름·키는 생성할 Secret의 계약이며 생성·주입은 사람의 확인 후 수행합니다.

운영 EKS에서는 계측용 토큰도 Parameter Store `/gscode/prod/service-tokens/health-check`·`prometheus`·`metrics-targets`에 등록하고, 플랫폼 차트의 `secrets.auth.*`·`secrets.ops.*`를 켜서 인증 서버 `auth-env`와 운영 관리 `ops-env`의 키로 주입합니다(S15P31A406-271, [운영 인프라 매뉴얼 10-5](../docs/wiki/03-conventions/aws-infra-setup.md#10-5-모니터링알림-비밀값-켜기)). 같은 경로 하나를 검증자와 호출자가 함께 읽으므로 위 표의 Secret 이름을 따로 만들지 않습니다. 아래 `kubectl` 절차와 env 예시는 플랫폼 차트를 쓰지 않는 환경용입니다.

계측용 Secret은 대상 context·네임스페이스를 확인하고 사람이 승인한 뒤 아래처럼 생성합니다. 내부 호출용 Secret은 위 SSM·ExternalSecret 절차를 사용하고 손으로 같은 이름의 Secret을 만들지 않습니다. 토큰이 담긴 YAML이나 값을 채팅·문서·Git에 남기지 않습니다.

```sh
kubectl -n gscode-platform create secret generic gscode-app-access-health-v1 --from-file=token=/secure/gscode/health-check.token
kubectl -n gscode-platform create secret generic gscode-app-access-prometheus-v1 --from-file=token=/secure/gscode/prometheus.token
kubectl -n gscode-platform create secret generic gscode-metrics-targets-v1 --from-file=token=/secure/gscode/metrics-targets.token
```

인증 서버 Deployment의 컨테이너 env에는 다음 참조를 추가합니다. 인증 서버 Deployment는 실제 배포 환경에서 관리하므로 app-access 차트가 생성하지 않습니다.

```yaml
env:
  - name: AUTH_APP_ACCESS_HEALTH_CHECK_TOKEN
    valueFrom:
      secretKeyRef:
        name: gscode-app-access-health-v1
        key: token
  - name: AUTH_APP_ACCESS_PROMETHEUS_TOKEN
    valueFrom:
      secretKeyRef:
        name: gscode-app-access-prometheus-v1
        key: token
```

인증 서버와 운영 관리는 `gscode-platform`의 같은 헬스체크 Secret을 참조하는 구성을 기준으로 합니다. 운영 관리의 `HEALTH_CHECK_TOKEN`은 `gscode-app-access-health-v1/token`을, 목록 API의 `METRICS_TARGETS_TOKEN`은 `gscode-metrics-targets-v1/token`을 참조합니다. 네임스페이스가 다르면 같은 비밀정보 원본에서 각각 주입하도록 배포 구성을 맞춥니다. 담당자에게는 네임스페이스·Secret 이름·키만 공유합니다.

Prometheus의 수집 job은 수집 JWT만, http_sd_configs는 목록 조회 JWT만 사용합니다. 클러스터 밖 Prometheus의 구체적인 Secret 파일 연동은 수집 설정 담당이 연결합니다. 사용자 앱에는 토큰을 주입하지 않습니다. 초기 생성 파일과 관리자 JWT 파일은 배포 후 비밀정보 관리 절차에 따라 정리합니다.

내부 호출은 운영 관리와 배포 플랫폼의 컨테이너 env에 같은 참조를 주입합니다. ops는 이 값을 `Authorization: Bearer <JWT>`로 보내고 배포 플랫폼은 현재 Secret 일치와 공통 JWT 검증을 함께 수행합니다. ops 클라이언트 연결과 각 내부 API 구현은 해당 기능 작업에서 진행합니다.

```yaml
env:
  - name: OPS_DEPLOYMENT_INTERNAL_TOKEN
    valueFrom:
      secretKeyRef:
        name: gscode-ops-deployment-internal-v1
        key: token
```

배포 플랫폼은 local 이외의 프로필에서 `/internal/**`에만 이 JWT를 허용합니다. 일반 사용자·관리자 API와 MCP는 기존 사용자 JWT를 요구하고, 내부 API에서는 사용자·MCP·다른 용도의 서비스 JWT를 모두 거절합니다. 빈 Secret·만료·교체된 이전 토큰도 401입니다. 각 내부 API는 기능 담당자가 구현하고 외부 ALB·Gateway로 노출하지 않습니다.

SSAFY EC2에서도 Node 24·인증 서버 HTTPS 접근·ADMIN 액세스 JWT 파일이 있으면 같은 발급 도구를 실행해 로컬 파일로 바로 받을 수 있습니다. 인증 서버 개인키나 Kubernetes Secret 읽기 권한은 필요하지 않습니다. 발급 도구는 파일 저장까지만 수행하며, 내부 호출 JWT는 별도 등록 도구와 ExternalSecret으로 연결합니다. EC2에서 받은 **동일 JWT**를 승인된 Secret 배포 경로로 검증자에 주입해야 하며, 같은 purpose를 다시 발급하면 jti가 달라 기존 JWT와 일치하지 않습니다. 토큰을 채팅·문서로 옮기지 않고 파일과 Secret 배포 경로로 전달합니다. Prometheus 실행 계정이 파일을 읽을 수 있도록 소유자·권한도 맞춥니다.

### 운영 관리의 목록 API 검증 연결

공통 모듈 `auth-token`의 `InstrumentationJwt`를 사용합니다. 사용자 API용 `PlatformJwt`는 계측 JWT를 거절하므로 목록 API에 별도의 검증을 연결합니다.

```kotlin
val decoder = InstrumentationJwt.decoder(publicKey, issuer, InstrumentationPurpose.METRICS_TARGETS)
InstrumentationJwt.authenticate(decoder, bearerToken, metricsTargetsToken)
```

`publicKey`·`issuer`는 기존 `AUTH_JWT_PUBLIC_KEY_LOCATION`·`AUTH_JWT_ISSUER`에 대응하고 `metricsTargetsToken`은 운영 관리 Secret 설정값입니다. 이 호출이 서명·만료·용도 클레임·현재 Secret 일치를 함께 검사하므로 만료 시각 비교를 별도 구현하지 않습니다. 인증 실패는 401로 처리하고 GET 목록 API에만 연결합니다. 목록 API와 운영 관리 헤더 연결은 운영 담당 작업이며 이 MR에서 구현하지 않습니다.

### 교체와 폐기

1. 만료 전에 인증 담당이 해당 purpose의 새 JWT를 발급하고 새 버전 Secret(v2)을 만듭니다. 다른 purpose의 Secret은 유지하고 담당자에게 새 참조 정보만 공유합니다.
2. 해당 검사·수집과 알림을 조율해 잠시 중지합니다. 검증자는 현재 토큰 하나만 받으므로 교체 시점 사이에 401이 발생할 수 있습니다.
3. 검증자와 호출자의 Secret 참조를 새 버전으로 바꾸고 재시작 또는 reload합니다. 환경변수는 Secret 변경만으로 실행 중 프로세스에 반영되지 않습니다.
4. 새 토큰의 정확한 경로는 통과하고 이전 토큰·용도 교차 사용·잘못된 메서드·쿼리는 401인지 확인합니다. 미배포 앱은 새 토큰으로도 404여야 합니다. 검사·수집·알림을 재개한 뒤 이전 Secret과 파일을 폐기합니다.

유출된 토큰으로 롤백하지 않습니다. RSA 서명 키를 바꾸면 네 용도의 JWT도 모두 재발급·교체합니다. 빈 토큰 설정은 해당 서비스 인증을 끄며, 계측 토큰의 CR·LF나 잘못된 compact JWT 형식은 설정 단계에서 거절합니다. 내부 호출 JWT는 요청 검증 때 잘못된 형식을 거절합니다.

내부 호출용 JWT 교체는 새 파일 발급 → 등록 도구 `--replace` → ExternalSecret 동기화 확인 → 양쪽 Pod 교체 순서입니다. Secret 이름을 v2로 바꾸려면 GitOps 값의 `opsDeploymentInternal.secretName`을 바꿉니다. 현재 차트가 양쪽 참조를 함께 바꾸며, 기존 운영 절차와 맞춰 수행합니다. 자동 재발급·정기 재시작은 추가하지 않습니다.

검증 명령: `./gradlew :auth-token:test :auth:test :auth:ktlintCheck :ops:build`, `node --test auth/scripts/tests/issue-instrumentation-token.test.mjs`, `node --test infra/helm/app-access/tests/verify.mjs`.
