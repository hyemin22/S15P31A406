# 인증 서버

관련 이슈: S15P31A406-28. 갱신·로그아웃과 사용자 등록의 연결 부분은 #29·#30과 함께 검토합니다.

Azure AD SAML 응답을 검증한 뒤 플랫폼 로그인 세션을 생성합니다. 자체 비밀번호 로그인이나 익명 토큰 발급 API는 제공하지 않습니다.

## 현재 구현

- Spring Security SAML 로그인: SP에서 시작한 요청만 수용, ACS 서명·발급자·대상·시간·요청 연결 검증.
- 필수 사용자 속성 매핑 후 member 자동 등록. 기본 역할 DEVELOPER, IdP 역할 속성으로 권한을 올리지 않음.
- 액세스 JWT: RS256, 최대 15분, iss/sub/aud/iat/exp/jti/sid/roles.
- 리프레시: RS256 서명 JWT. Redis에는 세션별 memberId·version·expiresAt만 저장하며 토큰 원문은 저장하지 않음. 별도 audience와 token_use로 액세스와 구분.
- 최초 로그인부터 8시간의 절대 세션 제한. 갱신해도 만료가 연장되지 않음.
- Redis Lua로 세대 비교·증가를 원자 처리. 과거 세대 재사용 시 세션 삭제 후 401. TTL은 갱신해도 연장하지 않음.
- JWT 검증 시 Redis 활성 세션·jti 블랙리스트와 DB 회원 상태를 확인. 로그아웃은 세션 삭제로 즉시 차단.
- 정확한 프론트 Origin 허용 목록, 쿠키 API의 Origin + 전용 헤더 검사.
- local의 SAML 설정은 기본 비활성. 미설정 시 로그인 시작 API가 503을 반환하며 외부 메타데이터를 조회하지 않음.

## API와 프론트 연결

| 요청 | 인증 | 동작 |
| --- | --- | --- |
| GET /api/v1/auth/sso/login | 없음 | SAML 활성 시 /saml2/authenticate/azure로 이동, 미설정 시 503 |
| POST /api/v1/auth/sso/acs | 서명된 SAML + 시작 요청 세션 | 로그인 후 리프레시·브라우저 쿠키 설정, 플랫폼 콜백 또는 검증된 앱 복귀 흐름으로 302 |
| POST /api/v1/auth/browser-token | 중앙 브라우저 쿠키 + CSRF 검사 | 회전 없이 액세스 JWT JSON 반환 |
| POST /api/v1/auth/refresh | 리프레시 쿠키 + CSRF 검사 | 액세스 JWT JSON 반환, 리프레시 쿠키 교체 |
| POST /api/v1/auth/logout | 브라우저/리프레시 쿠키 + CSRF 검사 | 플랫폼 세션 폐기, 쿠키 삭제, 204 |
| GET /actuator/health | 없음 | 헬스체크 |
| GET /api/v1/users/me | Authorization: Bearer | 활성 세션의 본인 회원 ID·이름·이메일·사번·역할 조회, 캐시 금지 |
| 그 외 API | Authorization: Bearer | JWT + Redis 세션·블랙리스트 검증 |

갱신 응답:

```json
{ "data": { "accessToken": "...", "tokenType": "Bearer", "expiresIn": 900 } }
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

local/dev/prod 모두 실제 Azure SAML 코드를 사용합니다. mock 로그인 API는 제거했습니다.
local은 HTTPS와 Secure 쿠키를 기본 사용하며, Azure 정보가 없을 때는 SAML을 비활성화하고 로그인 시작에 503을 반환합니다.
dev/prod는 SAML을 활성화해야 기동할 수 있습니다. local/dev/prod 혼용은 거절합니다.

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

Azure 연결 시 추가 SAML 환경변수도 전달합니다. Docker Desktop의 호스트 DB 주소는 `host.docker.internal`을 사용합니다.
이미지는 `SERVER_ADDRESS=0.0.0.0`, `SERVER_PORT=8082`로 실행합니다. 호스트 포트는 위처럼 루프백에 공개합니다.
키 파일은 UID 10001이 읽을 수 있어야 하며 이미지에 포함하지 않습니다.

배포 환경은 `SPRING_PROFILES_ACTIVE=dev` 또는 `prod`를 지정하고 해당 환경의 DB·JWT 키·SAML·프론트 설정을 주입합니다.
HTTPS는 ALB/Nginx에서 종료하고 앱 포트는 프록시에서만 접근하게 제한합니다. Forwarded 헤더 신뢰 범위는 인프라와 맞춥니다.
메모리 제한은 배포 설정에서, JVM 옵션은 `JAVA_TOOL_OPTIONS`로 지정합니다. DDL은 이미지 시작 시 자동 적용하지 않습니다.

## 운영 설정과 SAML 활성화

- DB: AUTH_DB_URL, AUTH_DB_USERNAME, AUTH_DB_PASSWORD.
- JWT: AUTH_JWT_ISSUER, AUTH_JWT_AUDIENCE, AUTH_JWT_PUBLIC_KEY_LOCATION, AUTH_JWT_PRIVATE_KEY_LOCATION.
  공개키는 X.509 PEM, 개인키는 PKCS#8 PEM 리소스 경로입니다. RSA 2048비트 이상이며 일치하는 키 쌍이어야 합니다.
  여러 인스턴스는 같은 키를 사용해야 합니다. 키 교체·JWKS 배포는 후속 작업입니다.
- 프론트: AUTH_ALLOWED_ORIGINS는 쉼표로 구분한 정확한 HTTPS origin 목록, AUTH_SUCCESS_URL은 해당 출처의 고정 콜백 주소입니다.
- SAML: AUTH_SAML_ENABLED=true, AUTH_SAML_METADATA_LOCATION, AUTH_SAML_ENTITY_ID, AUTH_SAML_ACS_URL.
  ACS URL은 HTTPS의 /api/v1/auth/sso/acs입니다. Azure AD Reply URL에 같은 주소를 등록합니다.
- 사용자 속성: AUTH_SAML_SUBJECT_ATTRIBUTE, AUTH_SAML_NAME_ATTRIBUTE, AUTH_SAML_EMAIL_ATTRIBUTE,
  AUTH_SAML_EMPLOYEE_NUMBER_ATTRIBUTE를 사측 속성 이름에 맞춥니다. 고유 subject를 사용하며 이름·이메일로 기존 회원을 연결하지 않습니다.
- AUTH_SAML_FORCE_AUTHN(기본 true)은 SAML 요청에 ForceAuthn을 넣어 로그인할 때마다 Azure AD가 계정을 다시 확인하게 합니다.
  플랫폼에서 로그아웃해도 Azure AD 세션은 남으므로, 끄면 다시 로그인할 때 직전 계정으로 바로 통과합니다.
- Azure AD 메타데이터는 시작할 때 읽습니다. 검증 인증서 교체 시 설정 갱신과 재시작이 필요합니다.
- 현재 AuthnRequest 서명과 Assertion 암호화용 SP 키는 구성하지 않습니다. 사측에서 요구하면 별도 설정을 추가해야 합니다.
- HTTPS 종료 프록시를 쓴다면 신뢰할 프록시와 외부 주소 설정을 확인합니다. 입력된 Forwarded 헤더를 무조건 신뢰하지 않습니다.
- SAML 요청 연결용 JSESSIONID는 모든 환경에서 SameSite=None; Secure; HttpOnly, 타임아웃 10분입니다.
  ForceAuthn으로 Azure AD에서 암호·MFA를 다시 입력하는 시간을 고려해, 진행 중인 SAML 요청과 앱 로그인 흐름도 10분 보관합니다.
  Azure AD의 cross-site POST에서 필요한 쿠키이며, 리프레시 쿠키와 목적이 다릅니다.
  로컬 HTTP 설정으로 실제 Azure AD 왕복을 검증하지 말고 HTTPS 테스트 환경을 사용합니다.
- SAML 요청은 임시 HttpSession에 저장합니다. 현재 단일 인증 인스턴스를 전제로 하며,
  여러 인스턴스에서는 로그인 왕복 동안 세션 고정 또는 공유 세션 저장소가 필요합니다.
  로그인 세션은 Redis에 저장되어 공유되지만, SAML의 진행 중 요청은 별도입니다.

## 데이터 관리와 범위

DDL은 자동 적용하지 않습니다. 기존 member 테이블이 있다면 컬럼·제약이 일치하는지 먼저 확인합니다.
auth_session과 refresh_token 테이블은 추가하지 않습니다. 기존 설치의 테이블은 자동 삭제하지 않습니다.
Redis 세션은 절대 만료에 맞춰 자동 삭제되며 과거 토큰 이력을 저장하지 않습니다.

이 서버의 로그아웃은 플랫폼 세션만 폐기합니다. Azure AD SLO는 아직 구현하지 않았습니다.
대신 SAML 요청의 ForceAuthn으로, 로그아웃한 뒤 다시 로그인할 때 Azure AD가 계정을 다시 확인합니다(S15P31A406-187).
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
SAML 테스트는 실행 시 임시 키·인증서를 생성한 합성 IdP로 서명된 응답을 ACS에 전송합니다.
이 자동 테스트는 실제 Azure 테스트와 별개입니다. 2026-10-20 개발용 Azure 앱으로 로컬 로그인·필수 클레임·Refresh 쿠키 왕복과 로그아웃 후 토큰 거부를 수동 검증했습니다.
사측 Azure 앱으로 검증한 것은 아닙니다.

## Redis 실행과 저장 구조

로컬에서 `docker compose -f compose.redis.yml up -d`로 실행합니다. 종료는 같은 명령의 `up -d` 대신 `down`을 사용합니다.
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
블랙리스트가 임의 퇴출되면 차단 토큰이 다시 허용될 수 있습니다. 메모리 부족 시 쓰기가 실패하므로 사용량·쓰기 실패를 관찰합니다.
스냅샷 복원이나 오래된 복제본 승격 시 삭제된 세션·과거 세대가 되살아날 수 있습니다. 그런 복구에서는 인증 데이터를 초기화하고 전체 재로그인을 요구합니다.
리프레시 JWT의 audience는 액세스 audience 뒤에 `:refresh`를 붙이며 token_use=refresh, sid, sub, version, iat, exp를 검증합니다.
액세스 JWT는 token_use=access이며 리프레시 세대와 비교하지 않습니다. 따라서 정상 회전 중 진행 중인 액세스 요청이 불필요하게 무효화되지 않습니다.
특정 액세스만 차단할 때 검증된 JWT를 내부 AccessTokenBlocklist.block에 전달할 수 있습니다. 외부 관리 API는 제공하지 않습니다.
다른 백엔드에서도 동일한 세션·블랙리스트 검사를 연결해야 플랫폼 전체에 차단이 적용됩니다.
SAML 로그인 요청의 임시 HttpSession 공유는 이번 Redis 저장과 별개입니다.

저장소 전환 시 기존 무작위 리프레시 쿠키와 token_use 없는 액세스 JWT는 더 이상 사용하지 않습니다. 배포 시 재로그인이 필요합니다.

## 사용자·역할 관리 (S15P31A406-29)

ADMIN 전용 사용자 목록·상세·역할 변경 API와 `PlatformAuthorization` 메서드 보안을 제공합니다. DB 역할 UPDATE 후 커밋 전에 Redis epoch를 교체해 해당 회원의 기존 플랫폼 세션을 모두 무효화합니다. 로그인·갱신은 공유 잠금, 역할 변경은 배타 잠금으로 직렬화하며 DB에 인증 버전은 저장하지 않습니다. 역할 변경 이력은 저장하지 않습니다. 기존 블랙리스트는 유지합니다.

배포 전 스키마 적용 및 재로그인이 필요합니다. 기존 인증 버전 컬럼은 [remove-db-auth-version.sql](scripts/remove-db-auth-version.sql)을 수동 적용해 제거합니다. 최초 관리자 지정은 인증 트래픽 차단 상태에서 SQL 실행과 대상 Redis epoch 삭제를 함께 수행해야 합니다. 기존 설치의 역할 변경 이력 테이블은 모든 인증 인스턴스를 새 코드로 전환한 뒤 [remove-role-history.sql](scripts/remove-role-history.sql)을 수동 적용해 삭제합니다. API 사용법, 최초 ADMIN 설정, 다른 모듈 적용 범위는 [권한 개발 가이드](../docs/wiki/03-conventions/authorization-development.md)를 참고합니다.

## 앱 URL 인증 (146번)

도메인별 Redis 우선 권한 검사, 앱 직접 접속과 SSO 복귀, 탭별 일회용 코드와 로그인 세션 폐기를 구현합니다. 앱·회원 캐시가 있으면 요청당 DB 조회는 0회이며, 캐시 미스에서는 앱·회원별 한 번만 조회합니다.
설정·경로는 [API 명세](../docs/wiki/02-architecture/api-spec.md#앱-url-인증-계약-s15p31a406-146), 배포는 [Gateway 차트](../infra/helm/app-access/README.md), 설계와 정합성 한계는 [ADR 0016](../docs/wiki/02-architecture/adr/0016-app-host-authentication-envoy.md)를 참고합니다.

전환 시 중앙 브라우저 쿠키가 없는 기존 로그인은 재로그인이 필요합니다. DB 테이블·컬럼 변경은 없습니다. 앱 인증은 AUTH_APP_ACCESS_ENABLED=true와 Gateway 정책을 함께 적용해야 동작합니다.

검증 명령: 루트에서 ./gradlew :auth:test :auth:ktlintCheck, deployment/frontend에서 npx vitest run 및 npm run build. AppAccessIntegrationTests와 기존 저장소 통합 테스트에는 Docker가 필요합니다. SamlBrowserFlowTests는 저장소를 대체하고 실제 SAML 서명·필터를 검증합니다.

권한 캐시 기본값은 정상 30초·미등록 5초·주기 갱신 10초입니다. 변경 시 무효화와 알림 수신, 유실 시 TTL 보정 및 운영 쓰기 계약은 [ADR 0016의 캐시 절](../docs/wiki/02-architecture/adr/0016-app-host-authentication-envoy.md#앱회원-권한-redis-캐시-146번)을 따릅니다. 역할 변경 API는 Redis epoch를 교체해 기존 세션을 즉시 차단합니다. 별도 SQL로 바꾼 회원 상태나 앱 변경의 캐시 반영은 알림·주기 갱신·TTL로 보정하며, 로그아웃은 Redis 로그인 세션을 즉시 폐기합니다. Cache 테스트는 실제 DB 미조회·동시 무효화·커밋/롤백·리스너 재연결을 검증합니다. Redis Lua·PostgreSQL 알림 통합 테스트는 Docker가 필요합니다.

최근 사용 목록은 같은 앱·회원 항목당 30초에 한 번만 기록합니다. 여러 인증 서버의 동시 요청도 Lua에서 합치며, 생략한 기록은 목록 TTL 연장·정리도 수행하지 않습니다. 사용 시각은 갱신 대상 선정용 근삿값이며 권한 캐시 TTL이나 로그인 세션 만료를 연장하지 않습니다.

SSO가 유효한 기존 브라우저 세션을 재사용하면 Refresh 쿠키를 다시 발급하지 않습니다. BrowserLoginConcurrencyTests는 기존 Refresh API 회전과 경합해도 쿠키 덮어쓰기나 세션 폐기가 발생하지 않는지 검증합니다. OPTIONS도 명시적으로 권한 검사를 거칩니다.

앱 접근 에러는 공통 Vue 화면에서 생성한 정적 HTML로 응답합니다. 수정 후 deployment/frontend에서 npm run build:error-pages로 인증 서버 리소스도 갱신하며, npm run check:error-pages로 누락을 확인합니다. 로컬 Vue 화면은 /errors/403, 실제 정적 HTTP 응답은 /__error-pages/403에서 확인합니다(프론트 개발 서버 전용). 생성물·문구·검증 계약은 [ADR 0016의 공통 에러 화면 절](../docs/wiki/02-architecture/adr/0016-app-host-authentication-envoy.md#공통-에러-화면-146번)을 따릅니다.
