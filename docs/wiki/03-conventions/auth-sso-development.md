# 인증 개발 환경: HTTPS와 Entra OIDC

관련 이슈: S15P31A406-314, S15P31A406-315, S15P31A406-316. 멘토 안내에 따라 SAML을 제거하고 OIDC를 사용합니다([ADR 0037](../02-architecture/adr/0037-entra-oidc-login.md)).

## 환경별 연결

| 실행 환경 | 연결 대상 | 저장소·키 |
| --- | --- | --- |
| local | 팀 개발용 Entra 테넌트/앱 | 개발 전용 DB·Redis. JWT 키를 생략하면 임시 키 생성 |
| dev | 팀 개발용 Entra 테넌트/앱 | 개발 전용 DB·Redis·고정 JWT 키 |
| prod | 사측 Entra 테넌트/앱 | 회사 연동 환경의 DB·Redis·고정 JWT 키 |

같은 코드와 이미지에 환경별 설정을 주입합니다. 프론트에서 테넌트를 선택하지 않습니다.
local/dev/prod를 혼용하지 않습니다. dev/prod는 OIDC 비활성화·필수 값 누락 시 기동을 거절하며 개발용 앱으로 자동 대체하지 않습니다.
현재 DB는 환경당 하나의 IdP를 전제로 합니다. 개발 DB의 issuer만 사측으로 바꾸거나 이메일로 회원을 자동 병합하지 않습니다.

## 로컬 설정

브라우저 주소는 [로컬 URL 컨벤션](local-domains.md)에 맞춥니다. 포털은 `https://gscode.localhost:5173`, 관리자는 `https://admin.gscode.localhost:5174`, 인증은 `https://auth.gscode.localhost`입니다. 기존 `.env`의 주소가 기본값을 덮어쓰므로 CORS·로그인 복귀·프론트 설정과 앱 CSP를 함께 갱신합니다.

JDK 21, PostgreSQL 16, Redis와 로컬 HTTPS 인증서를 준비합니다. 인증서 생성·프론트 실행의 전체 순서는 [로컬 통합 테스트](local-e2e.md)를 따릅니다.
로컬 CA 개인키·JWT 개인키·실제 Entra 설정은 커밋하지 않습니다. HTTPS 인증서와 플랫폼 JWT 키는 서로 다른 용도입니다.

개발용 Entra 테넌트에 OIDC 앱을 등록하고 허용된 테스트 계정을 할당합니다. 기존 개발용 앱의 SAML 설정만으로 OIDC 로그인이 준비되는 것은 아닙니다.
해당 앱에서 발급한 Client ID/Secret과 같은 테넌트의 Issuer를 사용합니다. 회사 앱의 값을 개발용 앱과 섞지 않습니다.

루트의 Git 제외 파일 `.env` 또는 `.env.azure.local.properties`에 설정합니다. Windows에서 `.env.txt`로 저장되지 않았는지 확인합니다.
예제 파일은 키 이름만 제공하므로, 비어 있는 선택 항목을 모두 복사하지 말고 사용할 항목만 채웁니다. 빈 문자열은 기본값을 덮어씁니다.

```properties
AUTH_OIDC_ENABLED=true
AUTH_OIDC_ISSUER_URI=https://login.microsoftonline.com/<개발용_TENANT_ID>/v2.0
AUTH_OIDC_CLIENT_ID=<개발용_APP_CLIENT_ID>
AUTH_OIDC_CLIENT_SECRET=<개발용_APP_CLIENT_SECRET>
AUTH_OIDC_REDIRECT_URI=https://auth.gscode.localhost/login/oauth2/code/ent
```

통합 개발에서는 위 콜백을 사용합니다. 기존 ACS 경로도 호환 설정으로 유지할 수 있지만 SAML POST를 받지 않고 OIDC GET 콜백을 처리합니다.
신규 연동은 `/login/oauth2/code/ent`를 권장하며 `/api/v1/auth/sso/callback`도 지정할 수 있습니다. 어느 경로든 Entra 앱의 Web Redirect URI에 정확히 등록해야 합니다. 한 환경에서는 설정한 콜백 경로 하나만 받습니다.
Redirect URI는 Microsoft가 인증 결과를 돌려주는 인증 서버 주소입니다. 로그인 완료 후 포털로 돌아가는 `AUTH_SUCCESS_URL`과 다릅니다.

Issuer에 Tenant ID가 포함됩니다. 서버가 Issuer의 OpenID Connect 메타데이터를 읽으므로 별도 메타데이터 URL·Tenant ID 변수는 필요하지 않습니다.
특정 테넌트의 v2 Issuer를 사용하며 `common`·`organizations`는 허용하지 않습니다.

OIDC를 켜지 않은 local은 외부 인증 정보를 조회하지 않고 로그인 시작에 503을 반환합니다. 익명 토큰 발급·비밀번호 로그인은 제공하지 않습니다.

## 로컬 전용 도메인

로컬 HTTPS Gateway가 있는 통합 개발 환경에서는 아래 주소를 사용합니다.

```properties
AUTH_OIDC_REDIRECT_URI=https://auth.gscode.localhost/login/oauth2/code/ent
AUTH_PUBLIC_ORIGIN=https://auth.gscode.localhost
```

Entra의 **앱 등록 → 인증 → Web**에도 같은 Redirect URI를 등록합니다. 로그인 프론트는 `https://login.gscode.localhost:<프론트 포트>`처럼 같은 HTTPS 사이트의 호스트를 쓰고, `VITE_AUTH_BASE_URL=https://auth.gscode.localhost`로 설정합니다. 서버의 허용 Origin과 성공 URL도 해당 프론트 주소로 맞춥니다. 프론트 인증서에는 실제 호스트 이름이 포함되어야 합니다.

Docker Desktop 로컬 클러스터에는 기존 `gscode-gateway/gscode` HTTPS Gateway, `gscode-local-tls` 인증서와 `gscode-gateway/auth` Backend가 필요합니다. Backend는 기존 `host.docker.internal:8082` 인증 서버를 가리킵니다. 이 조건을 확인한 뒤 로컬 전용 경로를 적용합니다.

```powershell
kubectl --context docker-desktop apply -f infra/k8s/local/auth-oidc-route.yaml
```

이 경로는 로그인·세션 API, OIDC 시작·콜백만 노출합니다. `/internal`과 관리 엔드포인트, MCP 인가 서버의 외부 경로는 포함하지 않습니다. 운영 EKS에는 적용하지 않습니다. `localhost` 프론트와 `auth.gscode.localhost` 인증 서버를 섞으면 Strict 쿠키가 전송되지 않으므로, 쿠키 정책을 완화하는 대신 프론트 호스트를 맞춥니다.

### 기존 서비스 UI 연결

임시 로그인 도구 대신 실제 UI를 연결할 때도 포트는 배포 포털 5173, 운영 관리 5174, 인증 서버 8082를 유지합니다. 전용 인증 도메인을 사용하면 포털은 `https://gscode.localhost:5173`, 운영 관리는 `https://admin.gscode.localhost:5174`로 접속합니다.

- 두 프론트의 `.env.https.local`: `VITE_AUTH_BASE_URL=https://auth.gscode.localhost`, 각 호스트가 포함된 `LOCAL_TLS_CERT`·`LOCAL_TLS_KEY`.
- 배포 포털: `VITE_OPS_URL=https://admin.gscode.localhost:5174`.
- 운영 관리: `VITE_PORTAL_URL=https://gscode.localhost:5173`, 기존 운영 백엔드의 `OPS_API_TARGET`.
- 인증 서버: 허용 Origin은 위 두 UI 주소, 성공 URL은 `https://gscode.localhost:5173/auth/callback`.
- 인증 서버의 DB·Redis·JWT 키·issuer·audience는 기존 개발 백엔드와 같은 환경을 사용합니다. 단독 로그인 테스트 DB의 회원 ID나 테스트 audience를 기존 백엔드에 전달하지 않습니다. 연결 전 기존 DB가 같은 개발용 IdP를 사용하는지 확인합니다.

로컬 HTTPRoute는 `/api/v1/users`도 인증 서버로 보내므로 UI가 로그인 후 본인 이름·역할을 조회할 수 있습니다. 임시 로그인 페이지를 종료한 뒤 두 프론트를 `dev:https`로 실행합니다. 기존 개발 DB로 바꾼 직후에는 다시 로그인합니다. 신규 회원의 기본 역할은 DEVELOPER이며 운영 관리 접근에는 ADMIN 역할이 필요합니다.

## 사용자 클레임

| 환경변수 | 기본값 | 용도 |
| --- | --- | --- |
| AUTH_OIDC_SUBJECT_CLAIM | oid | oid만 허용하며 다른 값은 기동 시 거절 |
| AUTH_OIDC_NAME_CLAIM | name | 표시 이름 |
| AUTH_OIDC_EMAIL_CLAIM | email | 이메일 |
| AUTH_OIDC_EMPLOYEE_NUMBER_CLAIM | employeeNo | 사번 |
| AUTH_OIDC_FORCE_LOGIN | true | Microsoft 화면에서 계정 재확인(prompt=login) |

로그인에는 고유 식별자·이름·이메일·사번이 필요합니다. ID 토큰의 `tid`도 설정한 테넌트와 같아야 합니다.
Microsoft의 `sub`는 앱별 식별자이므로 기존 SAML의 `user.objectid`와 같다고 가정하지 않습니다. 기본 매핑은 `oid`입니다.
이름·이메일로 계정을 연결하지 않으며, 사번이 없을 때 다른 값을 자동 생성하지 않습니다.

첫 로그인에서 클레임 제공 여부를 확인합니다. 검증된 ID 토큰에서 필수 클레임이 누락되면 회원·세션을 생성하지 않고 401을 반환합니다.
서버 진단은 누락·형식 오류가 있는 설정된 클레임 이름만 기록합니다. 토큰 원문·개인정보 값·Secret을 로그나 이슈에 복사하지 않습니다.
이메일·사번이 실제로 제공되는지는 사측 앱 설정에 따라 확인해야 합니다. 필요한 매핑만 담당자와 조정합니다.
로그인 범위는 `openid profile email`이고 Graph/UserInfo 추가 조회나 디렉터리 전체 권한을 요구하지 않습니다.

## 실행

Spring은 `.env`를 자동으로 읽지 않습니다. 셸·IDE 환경변수로 주입하거나 설정 파일을 명시합니다.

```powershell
$cfg = (Resolve-Path .env).Path.Replace('\', '/')
.\gradlew.bat :auth:bootRun "--args=--spring.profiles.active=local --spring.config.additional-location=file:${cfg}[.properties]"
```

DB는 `AUTH_DB_URL`, `AUTH_DB_USERNAME`, `AUTH_DB_PASSWORD`로 설정하고 앱이 DDL을 실행하지 않습니다.
Redis는 `AUTH_REDIS_HOST`, `AUTH_REDIS_PORT`, `AUTH_REDIS_USERNAME`, `AUTH_REDIS_PASSWORD`, `AUTH_REDIS_SSL`을 사용합니다.
플랫폼 JWT의 `AUTH_JWT_ISSUER`, `AUTH_JWT_AUDIENCE`, 공개키·개인키 경로는 Microsoft OIDC 설정과 별개입니다. Microsoft Issuer로 덮어쓰지 않습니다.
여러 백엔드가 플랫폼 토큰을 검증하는 통합 테스트에는 같은 환경의 고정 JWT 키를 사용합니다.

## 프론트와 로그인 흐름

`deployment/frontend`, `ops/frontend`에서 `npm ci`, `npm run dev:https`를 실행합니다.
각 앱의 Git 제외 파일 `.env.https.local`에는 `VITE_AUTH_BASE_URL=https://auth.gscode.localhost`를 설정합니다.
`VITE_` 값은 브라우저에 공개되므로 Client Secret·DB 비밀번호·개인키를 넣지 않습니다.

1. 로그인 버튼은 브라우저를 `/api/v1/auth/sso/login`으로 이동시킵니다.
2. 서버는 `/oauth2/authorization/ent`에서 state·nonce·PKCE(S256)를 생성하고 Microsoft 로그인 화면으로 보냅니다.
3. Microsoft에서 계정 입력·MFA를 완료하면 등록된 Redirect URI로 일회용 코드가 돌아옵니다.
4. 서버는 코드 교환과 ID 토큰 검증 후 기존 플랫폼 회원·Redis 세션을 만들고 브라우저 쿠키를 설정합니다.
5. `AUTH_SUCCESS_URL`(기본 `https://gscode.localhost:5173/auth/callback`)로 돌아온 프론트는 기존 browser-token API로 플랫폼 JWT를 받습니다.

Microsoft 액세스·리프레시 토큰은 보관하지 않습니다. 업무 API에는 Microsoft 토큰이 아닌 GSCode 플랫폼 JWT를 사용합니다.
진행 중 로그인은 10분·최대 8개로 제한하고 state별로 한 번만 소비합니다. 실패한 탭이 다른 탭의 요청을 지우지 않습니다.
OIDC의 임시 `__Host-gscode_oidc` 쿠키는 Secure·HttpOnly·SameSite=Lax, Path=/, Domain 미지정이며 GET 콜백에 사용합니다. 이름·경로·Domain·보안 속성을 완화하거나 URL 기반 세션 추적을 활성화하면 기동을 거절합니다.
로컬·EKS Envoy는 URL·쿼리·민감 헤더를 제외한 JSON 접근 로그를 사용합니다. ALB S3 접근 로그는 쿼리를 가릴 수 없어 비활성화합니다. 이 보호는 인프라 설정 적용 후 유효하며 기존 로그는 별도로 관리해야 합니다([ADR 0037](../02-architecture/adr/0037-entra-oidc-login.md)).
플랫폼의 브라우저 쿠키와 Strict 리프레시 쿠키, Origin·X-CSRF-Protection 검사는 기존 계약을 유지합니다.
프론트와 인증 서버는 같은 HTTPS 사이트를 사용하고, `localhost`와 `127.0.0.1`을 섞지 않습니다.

포털의 `/auth/callback`, 개별 앱의 `/_gscode/auth/callback`, 앱별 일회용 복귀 코드는 유지합니다.
MCP 연결의 OAuth 인가 서버도 유지하며, 미로그인 때 Microsoft OIDC로 인증한 뒤 기존 연결 동의 화면을 거칩니다.
로그아웃은 플랫폼 세션을 폐기합니다. Microsoft 로그인 세션 종료는 구현하지 않았으며 기본 prompt=login으로 다음 로그인에서 계정을 다시 확인합니다.

## 배포 설정과 검증

Helm은 `AUTH_OIDC_REDIRECT_URI`와 클레임 이름을 주입하고, ExternalSecret은 아래 Parameter Store 키를 읽습니다.

- `auth/oidc-issuer-uri`
- `auth/oidc-client-id`
- `auth/oidc-client-secret`

로컬의 개발용 값과 별개로 회사 연동 환경의 값을 등록해야 합니다. 기존 SAML 파라미터를 자동 변환하지 않습니다.
Terraform·Helm·kubectl 적용이나 사측 Entra 설정 변경은 사람이 승인한 절차로 진행합니다.

자동 검증은 합성 OIDC 서버로 서명·발급자·대상·만료·state·nonce·PKCE·재전송 거절, 다중 탭과 앱 복귀를 검사합니다.
전체 인증 테스트는 DB·Redis Testcontainers를 사용하므로 Docker가 필요합니다.
실제 브라우저 인증·MFA·클레임과 회사 계정 차단 반영은 S15P31A406-316에서 검증합니다.
인증 정보가 없는 상태의 자동 테스트 성공을 실제 회사 연동 성공으로 기록하지 않습니다.

참고: [Microsoft 인가 코드 흐름](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-auth-code-flow), [Spring OIDC 로그인](https://docs.spring.io/spring-security/reference/servlet/oauth2/login/core.html).

## 개발용 임시 사번 예외

2026-10-28 사용자 요청(S15P31A406-315): local 프로필에서 AUTH_OIDC_LOCAL_EMPLOYEE_NUMBER_FALLBACK=true를 명시한 개발용 Entra 앱만 사번 누락 시 발급자와 사용자 식별자 기반의 고정 local-UUID 값을 사용합니다. 기존 사번은 유지하며 형식 오류는 거절합니다. 기본값은 false이며 dev/prod에서는 활성화를 거절합니다. 사측 로그인 테스트에는 활성화하지 않습니다. DB의 NOT NULL·UNIQUE 제약과 스키마는 변경하지 않습니다.
