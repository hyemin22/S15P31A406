# 인증 개발 환경: HTTPS와 Entra OIDC

관련 이슈: S15P31A406-314, S15P31A406-315, S15P31A406-316, S15P31A406-360. 멘토 안내에 따라 SAML을 제거하고 OIDC를 사용합니다([ADR 0037](../02-architecture/adr/0037-entra-oidc-login.md)).

## 등록 정보 두 개: 회사와 개발용

회사에서 localhost:3000으로 테스트하도록 안내한 경우, 플랫폼 서버 설정을 바꾸기 전에 [독립 OIDC 진단 도구](../../../tools/oidc-probe/README.md)를 사용할 수 있습니다(S15P31A406-316). 멘토가 안내한 `http://localhost:3000/auth/callback`을 콜백으로 요청하고 회사 ID 토큰의 클레임을 확인합니다. 등록 주소와 다르면 Entra에서 AADSTS50011이 발생합니다. DB·Redis 없이 실행하고 실제 사용자 값과 토큰을 로그·파일에 남기지 않습니다.

서비스 복귀까지 확인할 때는 같은 도구를 `OIDC_PROBE_MODE=relay`로 실행하고, 인증 서버 local 프로필에 `AUTH_OIDC_LOCAL_CORP_CALLBACK_ENABLED=true`를 지정합니다. 중계 대상 `OIDC_PROBE_AUTH_ORIGIN`은 인증 서버의 HTTPS 공개 호스트와 일치시킵니다(허용값 `https://localhost:8082`, `https://auth.gscode.localhost`). HTTP 콜백은 code/state를 원래 HTTPS 인증 호스트로 넘기고, 그곳에서 기존 검증·세션 생성 후 `AUTH_SUCCESS_URL`로 이동합니다. 자세한 설정은 도구 README의 relay 모드를 따릅니다. 개발용 등록 정보와 운영 콜백은 바뀌지 않으며 dev/prod에서 이 로컬 옵션을 켜면 기동을 거절합니다.

한 인증 서버가 두 Entra 테넌트로 로그인을 받습니다(S15P31A406-360). 로그인 화면에는 켜진 등록 정보만 버튼으로 보입니다.

| 등록 정보(registrationId) | 버튼 | 켜지는 조건 | Redirect URI |
| --- | --- | --- | --- |
| `entra-corp` | 회사 계정으로 로그인 | `AUTH_OIDC_CORP_ISSUER_URI`가 있으면 | `<AUTH_PUBLIC_ORIGIN>/login/oauth2/code/entra-corp` |
| `entra-dev` | 개발용 계정으로 로그인 | `AUTH_OIDC_DEV_ENABLED`(기본 true)이고 `AUTH_OIDC_DEV_ISSUER_URI`가 있으면 | `<AUTH_PUBLIC_ORIGIN>/login/oauth2/code/entra-dev` |

- 회사 값이 아직 없는 환경은 개발용만으로 뜹니다. 개발이 끝나면 `AUTH_OIDC_DEV_ENABLED=false`로 개발용 버튼과 시작·콜백 주소를 함께 닫습니다.
- issuer를 넣으면 Client ID/Secret도 있어야 합니다. 일부만 있으면 기동을 거절합니다. 두 등록 정보의 테넌트가 같아도 거절합니다.
- dev/prod 프로필은 하나 이상 켜져 있어야 기동합니다. local은 둘 다 없으면 로그인 시작에 503을 줍니다.
- 로그인 시작(`/api/v1/auth/sso/login`)은 `provider=CORP|DEV`를 받습니다. 없을 때 켜진 것이 하나면 바로 그쪽으로, 둘이면 포털 `/login`(앱 로그인은 `appState`를 붙여서)으로 보내 고르게 합니다. 포털은 `/api/v1/auth/sso/providers`로 켜진 목록을 받아 버튼을 그립니다.

### 회원 식별자와 계정 구분

- 회원 식별자 `member.sso_subject`는 `<tid>:<oid>`(소문자 GUID)입니다. ID 토큰의 `tid`가 그 등록 정보의 issuer 테넌트와 같아야 하고, 다르면 로그인을 거절합니다.
- **같은 사람이 회사 계정과 개발용 계정을 둘 다 쓰면 서로 다른 회원입니다.** 이름·이메일이 같아도 합치지 않습니다. 역할(승인자·관리자)과 앱 담당·권한도 회원마다 따로 줍니다.
- 내 정보(`/api/v1/users/me`)의 `identityProvider`(`CORP`·`DEV`)로 지금 어느 계정으로 로그인했는지 봅니다. 회원 식별자의 `tid`로 정하므로 DB에 따로 저장하지 않습니다.
- 운영의 기존 회원(SAML 시절 `oid`만 저장)은 [DB 변경 0007](../02-architecture/db-changes/0007-2026-10-28-member-sso-subject-tenant.md)로 개발용 테넌트를 앞에 붙입니다.

## 환경별 연결

| 실행 환경 | 연결 대상 | 저장소·키 |
| --- | --- | --- |
| local | 팀 개발용 Entra(필요하면 회사 Entra도) | 개발 전용 DB·Redis. JWT 키를 생략하면 임시 키 생성 |
| dev | 팀 개발용 Entra | 개발 전용 DB·Redis·고정 JWT 키 |
| prod | 개발용 Entra와 회사 Entra(회사 값 등록 뒤) | 회사 연동 환경의 DB·Redis·고정 JWT 키 |

같은 코드와 이미지에 환경별 설정을 주입합니다.
local/dev/prod를 혼용하지 않습니다. dev/prod는 켜진 등록 정보가 없거나 필수 값이 빠지면 기동을 거절합니다.
이메일로 회원을 자동 병합하지 않습니다.

## 로컬 설정

브라우저 주소는 [로컬 URL 컨벤션](local-domains.md)에 맞춥니다. 포털은 `https://gscode.localhost:5173`, 관리자는 `https://admin.gscode.localhost:5174`, 인증은 `https://auth.gscode.localhost`입니다. 기존 `.env`의 주소가 기본값을 덮어쓰므로 CORS·로그인 복귀·프론트 설정과 앱 CSP를 함께 갱신합니다.

JDK 21, PostgreSQL 16, Redis와 로컬 HTTPS 인증서를 준비합니다. 인증서 생성·프론트 실행의 전체 순서는 [로컬 통합 테스트](local-e2e.md)를 따릅니다.
로컬 CA 개인키·JWT 개인키·실제 Entra 설정은 커밋하지 않습니다. HTTPS 인증서와 플랫폼 JWT 키는 서로 다른 용도입니다.

개발용 Entra 테넌트에 OIDC 앱을 등록하고 허용된 테스트 계정을 할당합니다. 기존 개발용 앱의 SAML 설정만으로 OIDC 로그인이 준비되는 것은 아닙니다.
해당 앱에서 발급한 Client ID/Secret과 같은 테넌트의 Issuer를 `AUTH_OIDC_DEV_*`에 둡니다. 회사 앱 값은 `AUTH_OIDC_CORP_*`에만 두고 섞지 않습니다.

루트의 Git 제외 파일 `.env` 또는 `.env.azure.local.properties`에 설정합니다. Windows에서 `.env.txt`로 저장되지 않았는지 확인합니다.
예제 파일은 키 이름만 제공하므로, 비어 있는 선택 항목을 모두 복사하지 말고 사용할 항목만 채웁니다. 빈 문자열은 기본값을 덮어씁니다.

```properties
AUTH_OIDC_DEV_ISSUER_URI=https://login.microsoftonline.com/<개발용_TENANT_ID>/v2.0
AUTH_OIDC_DEV_CLIENT_ID=<개발용_APP_CLIENT_ID>
AUTH_OIDC_DEV_CLIENT_SECRET=<개발용_APP_CLIENT_SECRET>
# 회사 Entra로도 시험할 때만
#AUTH_OIDC_CORP_ISSUER_URI=https://login.microsoftonline.com/<회사_TENANT_ID>/v2.0
#AUTH_OIDC_CORP_CLIENT_ID=<회사_APP_CLIENT_ID>
#AUTH_OIDC_CORP_CLIENT_SECRET=<회사_APP_CLIENT_SECRET>
```

콜백 주소는 따로 설정하지 않습니다. `AUTH_PUBLIC_ORIGIN`(로컬 기본 `https://auth.gscode.localhost`) 뒤에 `/login/oauth2/code/entra-dev`, `/login/oauth2/code/entra-corp`를 붙인 주소이고, 각 Entra 앱의 Web Redirect URI에 정확히 등록해야 합니다. 예전 `/login/oauth2/code/ent`, `/api/v1/auth/sso/acs`는 더 받지 않습니다.
Redirect URI는 Microsoft가 인증 결과를 돌려주는 인증 서버 주소입니다. 로그인 완료 후 포털로 돌아가는 `AUTH_SUCCESS_URL`과 다릅니다.

Issuer에 Tenant ID가 포함됩니다. 서버가 Issuer의 OpenID Connect 메타데이터를 읽으므로 별도 메타데이터 URL·Tenant ID 변수는 필요하지 않습니다.
특정 테넌트의 v2 Issuer를 사용하며 `common`·`organizations`는 허용하지 않습니다.

issuer를 하나도 넣지 않은 local은 외부 인증 정보를 조회하지 않고 로그인 시작에 503을 반환합니다. 익명 토큰 발급·비밀번호 로그인은 제공하지 않습니다.

## 로컬 전용 도메인

로컬 HTTPS Gateway가 있는 통합 개발 환경에서는 아래 주소를 사용합니다.

```properties
AUTH_PUBLIC_ORIGIN=https://auth.gscode.localhost
```

Entra의 **앱 등록 → 인증 → Web**에 `https://auth.gscode.localhost/login/oauth2/code/entra-dev`(회사 앱은 `.../entra-corp`)를 등록합니다. 로그인 프론트는 `https://login.gscode.localhost:<프론트 포트>`처럼 같은 HTTPS 사이트의 호스트를 쓰고, `VITE_AUTH_BASE_URL=https://auth.gscode.localhost`로 설정합니다. 서버의 허용 Origin과 성공 URL도 해당 프론트 주소로 맞춥니다. 프론트 인증서에는 실제 호스트 이름이 포함되어야 합니다.

Docker Desktop 로컬 클러스터에는 기존 `gscode-gateway/gscode` HTTPS Gateway, `gscode-local-tls` 인증서와 `gscode-gateway/auth` Backend가 필요합니다. Backend는 기존 `host.docker.internal:8082` 인증 서버를 가리킵니다. 이 조건을 확인한 뒤 로컬 전용 경로를 적용합니다.

```powershell
kubectl --context docker-desktop apply -f infra/k8s/local/auth-oidc-route.yaml
```

이 경로는 로그인·세션 API, 두 등록 정보의 OIDC 시작·콜백만 노출합니다. `/internal`과 관리 엔드포인트, MCP 인가 서버의 외부 경로는 포함하지 않습니다. 운영 EKS에는 적용하지 않습니다. `localhost` 프론트와 `auth.gscode.localhost` 인증 서버를 섞으면 Strict 쿠키가 전송되지 않으므로, 쿠키 정책을 완화하는 대신 프론트 호스트를 맞춥니다.

### 기존 서비스 UI 연결

임시 로그인 도구 대신 실제 UI를 연결할 때도 포트는 배포 포털 5173, 운영 관리 5174, 인증 서버 8082를 유지합니다. 전용 인증 도메인을 사용하면 포털은 `https://gscode.localhost:5173`, 운영 관리는 `https://admin.gscode.localhost:5174`로 접속합니다.

- 두 프론트의 `.env.https.local`: `VITE_AUTH_BASE_URL=https://auth.gscode.localhost`, 각 호스트가 포함된 `LOCAL_TLS_CERT`·`LOCAL_TLS_KEY`.
- 배포 포털: `VITE_OPS_URL=https://admin.gscode.localhost:5174`.
- 운영 관리: `VITE_PORTAL_URL=https://gscode.localhost:5173`, 기존 운영 백엔드의 `OPS_API_TARGET`.
- 인증 서버: 허용 Origin은 위 두 UI 주소, 성공 URL은 `https://gscode.localhost:5173/auth/callback`.
- 인증 서버의 DB·Redis·JWT 키·issuer·audience는 기존 개발 백엔드와 같은 환경을 사용합니다. 단독 로그인 테스트 DB의 회원 ID나 테스트 audience를 기존 백엔드에 전달하지 않습니다. 연결 전 기존 DB가 같은 개발용 IdP를 사용하는지 확인합니다.

로컬 HTTPRoute는 `/api/v1/users`도 인증 서버로 보내므로 UI가 로그인 후 본인 이름·역할을 조회할 수 있습니다. 임시 로그인 페이지를 종료한 뒤 두 프론트를 `dev:https`로 실행합니다. 기존 개발 DB로 바꾼 직후에는 다시 로그인합니다. 신규 회원의 기본 역할은 DEVELOPER이며 운영 관리 접근에는 ADMIN 역할이 필요합니다.

## 사용자 클레임

등록 정보마다 클레임 이름을 따로 정합니다. `<REG>`는 `DEV` 또는 `CORP`입니다.

| 환경변수 | 기본값 | 용도 |
| --- | --- | --- |
| AUTH_OIDC_<REG>_NAME_CLAIM | name | 표시 이름 |
| AUTH_OIDC_<REG>_EMAIL_CLAIM | email | 이메일 |
| AUTH_OIDC_FORCE_LOGIN | true | 두 등록 정보 공통. Microsoft 화면에서 계정 재확인(prompt=login) |

회원 식별자는 `tid`와 `oid`로 고정하며 설정으로 바꿀 수 없습니다(예전 `AUTH_OIDC_SUBJECT_CLAIM`은 없앴습니다).
로그인에는 `tid`·`oid`(GUID)·`name`·이메일이 필요합니다. `name`은 `이름(사번)/부서` 형식이어야 하며 별도 employeeNo·부서 클레임은 요구하지 않습니다. 개발용 Entra에서는 사용자 표시 이름을 `이름(SSAFY 학번)/SSAFY 프로젝트`로 바꾼 뒤 다시 로그인합니다. ID 토큰의 `tid`는 등록 정보의 테넌트와 같아야 합니다.

Microsoft의 `sub`는 앱별 식별자이므로 쓰지 않습니다.
이름·이메일로 계정을 연결하지 않습니다. 회원 식별자는 `<tid>:<oid>`입니다.

첫 로그인에서 클레임 제공 여부를 확인합니다. 검증된 ID 토큰에서 필수 클레임이 누락되면 회원·세션을 생성하지 않고 401을 반환합니다.
같은 `<tid>:<oid>`로 다시 로그인하면 검증된 이름·이메일·사번·부서를 기존 회원에 반영합니다(S15P31A406-265). 기존 브라우저 세션을 재사용할 때도 프로필을 갱신하며 회원 ID·역할·활성 상태·생성일은 유지합니다. 비활성 회원은 로그인할 수 없고 프로필 변경도 롤백합니다. 이름·이메일·사번이 같아도 SSO 식별자가 다르면 계정을 합치지 않습니다. 리프레시 토큰 갱신은 Entra 정보를 다시 조회하지 않으므로 프로필 동기화 시점은 SSO 재로그인입니다.
서버 진단은 누락·형식 오류가 있는 설정된 클레임 이름만 기록합니다. 토큰 원문·개인정보 값·Secret을 로그나 이슈에 복사하지 않습니다.
이메일 제공 여부는 회사 앱 설정에 따라 확인합니다.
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

1. 포털 로그인 화면은 켜진 등록 정보마다 버튼을 그리고, 누른 버튼의 `provider`로 브라우저를 `/api/v1/auth/sso/login?provider=CORP|DEV`로 보냅니다.
2. 서버는 `/oauth2/authorization/entra-corp` 또는 `/oauth2/authorization/entra-dev`에서 state·nonce·PKCE(S256)를 생성하고 그 테넌트의 Microsoft 로그인 화면으로 보냅니다.
3. Microsoft에서 계정 입력·MFA를 완료하면 등록된 Redirect URI로 일회용 코드가 돌아옵니다.
4. 서버는 코드 교환과 ID 토큰 검증 후 기존 플랫폼 회원·Redis 세션을 만들고 브라우저 쿠키를 설정합니다.
5. `AUTH_SUCCESS_URL`(기본 `https://gscode.localhost:5173/auth/callback`)로 돌아온 프론트는 기존 browser-token API로 플랫폼 JWT를 받습니다.

Microsoft 액세스·리프레시 토큰은 보관하지 않습니다. 업무 API에는 Microsoft 토큰이 아닌 GSCode 플랫폼 JWT를 사용합니다.
진행 중 로그인은 브라우저당 10분·최대 4개로 제한하고 state별로 한 번만 성공합니다. 실패한 탭이 다른 탭의 요청을 지우지 않습니다.
진행 중 로그인 정보는 서버(HttpSession)에 두지 않고 `__Host-gscode_oidc_<state>` 쿠키(Secure·HttpOnly·SameSite=Lax, Path=/, Domain 미지정)에 암호화(JWE)해 담아 GET 콜백에서 받습니다([ADR 0060](../02-architecture/adr/0060-oidc-login-state-jwe-cookie.md)). 키는 `AUTH_LOGIN_STATE_KEY`이고, 로컬처럼 인증 서버가 하나면 비워 둬도 됩니다(기동할 때 임시 키).
로컬·EKS Envoy는 URL·쿼리·민감 헤더를 제외한 JSON 접근 로그를 사용합니다. ALB S3 접근 로그는 쿼리를 가릴 수 없어 비활성화합니다. 이 보호는 인프라 설정 적용 후 유효하며 기존 로그는 별도로 관리해야 합니다([ADR 0037](../02-architecture/adr/0037-entra-oidc-login.md)).
플랫폼의 브라우저 쿠키와 Strict 리프레시 쿠키, Origin·X-CSRF-Protection 검사는 기존 계약을 유지합니다.
프론트와 인증 서버는 같은 HTTPS 사이트를 사용하고, `localhost`와 `127.0.0.1`을 섞지 않습니다.

포털의 `/auth/callback`, 개별 앱의 `/_gscode/auth/callback`, 앱별 일회용 복귀 코드는 유지합니다.
MCP 연결의 OAuth 인가 서버도 유지하며, 미로그인 때 Microsoft OIDC로 인증한 뒤 기존 연결 동의 화면을 거칩니다.
로그아웃은 플랫폼 세션을 폐기합니다. Microsoft 로그인 세션 종료는 구현하지 않았으며 기본 prompt=login으로 다음 로그인에서 계정을 다시 확인합니다.

## 배포 설정과 검증

Helm은 `global.oidc.dev`·`global.oidc.corp`의 `enabled`와 클레임 이름을 주입하고, ExternalSecret은 켠 등록 정보의 아래 Parameter Store 키만 읽습니다. 콜백은 `AUTH_PUBLIC_ORIGIN`(`https://<hosts.auth>`)으로 정해집니다.

- 개발용(`global.oidc.dev.enabled`, 기본 true): `auth/oidc/dev/issuer-uri`, `auth/oidc/dev/client-id`, `auth/oidc/dev/client-secret`
- 회사(`global.oidc.corp.enabled`, 기본 false): `auth/oidc/corp/issuer-uri`, `auth/oidc/corp/client-id`, `auth/oidc/corp/client-secret`

회사 값은 SSM에 넣은 뒤 `global.oidc.corp.enabled`를 켭니다. 기존 SAML 파라미터를 자동 변환하지 않습니다. 넣을 경로와 Entra에 등록할 Redirect URI는 [운영 인프라 매뉴얼 10-1](aws-infra-setup.md#10-1-비밀값-넣기)에 있습니다.
Terraform·Helm·kubectl 적용이나 사측 Entra 설정 변경은 사람이 승인한 절차로 진행합니다.

자동 검증은 합성 OIDC 서버로 서명·발급자·대상·만료·state·nonce·PKCE·재전송 거절, 다중 탭과 앱 복귀를 검사합니다.
전체 인증 테스트는 DB·Redis Testcontainers를 사용하므로 Docker가 필요합니다.
실제 브라우저 인증·MFA·클레임과 회사 계정 차단 반영은 S15P31A406-316에서 검증합니다.
인증 정보가 없는 상태의 자동 테스트 성공을 실제 회사 연동 성공으로 기록하지 않습니다.

참고: [Microsoft 인가 코드 흐름](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-auth-code-flow), [Spring OIDC 로그인](https://docs.spring.io/spring-security/reference/servlet/oauth2/login/core.html).

## 표시 이름에서 회원 프로필 저장

검증된 OIDC `name`은 `이름(사번)/부서` 형식이며 이를 파싱해 `member.name`·`employee_no`·`department`에 각각 저장합니다(S15P31A406-316, DB 변경 0013). 별도 `employeeNo`·부서 클레임은 요구하지 않습니다. 회원은 `<tid>:<oid>`로 식별하며 사번·이메일·이름으로 계정을 합치지 않습니다. 개발용 Entra의 표시 이름도 `이름(SSAFY 학번)/SSAFY 프로젝트`로 맞춥니다. 이전 회원은 부서·사번이 NULL일 수 있고, 재로그인하면 같은 회원 ID·역할·담당 관계를 유지한 채 파싱한 프로필을 갱신합니다.
