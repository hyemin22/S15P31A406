# 인증 개발 환경: HTTPS와 Azure SAML

관련 이슈: S15P31A406-28, S15P31A406-141. local/dev/prod 모두 실제 SAML 로그인 코드를 사용합니다.
로그인 우회 API와 개발용 사용자 자동 생성 코드는 제거했습니다. 개발용 Entra 앱을 등록하고 개인별 설정을 주입하면 local에서도 실제 MS 계정으로 로그인합니다. 앱 등록 전에는 인증 서버의 기동·헬스체크와 자동 테스트만 가능합니다.
테스트 소스의 합성 IdP는 자동 테스트 전용이며 실행 애플리케이션에 포함되지 않습니다.

## 환경별 계약

| 환경 | IdP | HTTPS 처리 | JWT 키·DB |
| --- | --- | --- | --- |
| local | 개발용 Entra 앱 | Spring과 Vite가 로컬 인증서 사용 | 로컬 DB, JWT 키 위치 미지정 시 재시작마다 임시 키 생성 |
| dev | 개발용 Entra 앱 | ALB/Nginx 등 신뢰된 프록시 | 개발 전용 DB·고정 JWT 키 |
| prod | 사측 Entra 앱 | ALB/Nginx 등 신뢰된 프록시 | 운영 전용 DB·고정 JWT 키 |

- `SPRING_PROFILES_ACTIVE`는 local/dev/prod 중 하나만 선택합니다. 혼용하면 기동을 거절합니다.
- local은 `AUTH_SAML_ENABLED` 기본 false입니다. 정보 수령 후 true로 켭니다. 비활성 시 로그인 시작은 503입니다.
- dev/prod는 SAML 기본 활성화이며, 비활성화하거나 필수 설정을 누락하면 기동을 거절합니다.
- 같은 환경변수 이름에 환경별 값을 주입합니다. 환경 간 DB·Redis·JWT 키·발급자·대상은 공유하지 않습니다.
- local/dev에서 같은 개발 앱을 쓰면 두 ACS를 등록합니다. 개발 앱과 사측 앱은 별개이며 등록된 주소와 설정이 정확히 일치해야 합니다.
- 현재 회원 식별자는 하나의 IdP를 전제로 합니다. 기존 DB의 IdP만 교체하거나 이메일로 개발·사측 사용자를 자동 연결하지 않습니다.

## 1. 각 개발 PC의 HTTPS 인증서 준비

권장 도구는 [mkcert](https://github.com/FiloSottile/mkcert)입니다. 공식 배포본을 설치한 뒤 아래 명령을 직접 실행합니다.
`mkcert -install`은 개발 PC의 신뢰 저장소에 로컬 CA를 등록합니다. 팀원마다 자기 PC에서 생성하며 CA 개인키는 공유하지 않습니다.

저장소 루트의 PowerShell:

```powershell
mkcert -install
New-Item -ItemType Directory -Force .local-certs | Out-Null
mkcert -cert-file .local-certs/localhost.pem -key-file .local-certs/localhost-key.pem localhost 127.0.0.1 ::1
```

`.local-certs/`와 개인키는 Git에서 제외합니다. 인증서 경고를 무시하거나 브라우저 보안을 끄는 방식으로 개발하지 않습니다.
HTTPS 인증서, JWT 서명 키, Azure SAML 응답 검증 인증서는 목적이 다릅니다.

## 2. 인증 서버 시작

JDK 21과 전용 PostgreSQL 16 DB, Redis를 준비합니다. `auth/`에서 `docker compose -f compose.redis.yml up -d`로 로컬 Redis를 띄웁니다. 기본 연결은 localhost:6379입니다. DB는 빈 DB에 공통 스키마 원본 `common/db/schema.sql`을 한 번 실행해 만듭니다(인증·배포·운영 관리 공통, 루트 `compose.yml`이 컨테이너를 처음 만들 때 실행). auth_session·refresh_token 테이블은 만들지 않습니다.
이미 있는 DB에는 [DB 변경 이력](../02-architecture/db-changes/README.md)의 버전 문서 up SQL을 적용합니다. 원본은 재실행 가능한 마이그레이션이 아닙니다.

저장소 루트에서 DB 환경변수를 설정하고 실행합니다. 실제 비밀번호는 IDE 환경 설정 또는 승인된 비밀정보 전달 경로로 주입합니다.

```powershell
$env:SPRING_PROFILES_ACTIVE = 'local'
# AUTH_DB_URL, AUTH_DB_USERNAME, AUTH_DB_PASSWORD를 실행 환경에 설정
.\gradlew.bat :auth:bootRun
```

- 주소: `https://localhost:8082`, 헬스체크: `https://localhost:8082/actuator/health`
- 인증서 기본 경로: `auth/` 기준 `../.local-certs/localhost.pem`, `../.local-certs/localhost-key.pem`
- 다른 경로는 `LOCAL_TLS_CERT`, `LOCAL_TLS_KEY`에 Spring 리소스 경로(`file:C:/.../localhost.pem`)로 지정합니다.
- Spring은 `.env`를 자동 로딩하지 않습니다. IDE·셸 환경변수 또는 Docker `--env-file`을 사용합니다.
- Azure 정보가 없으면 `AUTH_SAML_ENABLED`를 설정하지 않습니다. 서버는 HTTPS로 기동하지만 로그인은 503이며 토큰을 임의 발급하지 않습니다.

### 개인별 설정 파일로 실행

셸 환경변수 대신 저장소 루트의 `.env.azure.local.properties`에 `AUTH_DB_URL=...`처럼
위 환경변수 키와 값을 Java properties 형식으로 적을 수도 있습니다. 이 파일은 `.env.*` 규칙으로 Git에서 제외됩니다.
기존 파일을 덮어쓰지 않으며, 메타데이터 URL·DB 비밀번호·개인 테넌트 설정을 예제 파일에 복사하지 않습니다.
Windows 파일 경로는 `file:C:/...`처럼 `/`를 사용합니다.

아래 명령은 파일을 자동 탐색하는 것이 아니라 Spring의 추가 설정 파일로 명시적으로 읽습니다.
셸 환경변수에 같은 키가 이미 있으면 환경변수가 우선하므로 이전 환경의 값이 남아 있는지 확인합니다.

```powershell
$localConfig = (Resolve-Path .env.azure.local.properties).Path.Replace('\', '/')
.\gradlew.bat :auth:bootRun "--args=--spring.profiles.active=local --spring.config.additional-location=file:$localConfig"
```

DB와 Redis는 다른 작업과 구분되는 개발 전용 인스턴스를 사용합니다. 포트가 다르면
`AUTH_DB_URL`, `AUTH_REDIS_PORT`에 실제 포트를 지정합니다. 인증서와 설정 파일은 worktree 사이에 자동 복사되지 않습니다.

개발용 앱 관리자에게 계정 할당을 요청하고, 메타데이터 URL과 앱의 Entity ID를 팀의 승인된 경로로 전달받습니다.
Azure 테넌트에 없는 계정은 먼저 사용자 등록 또는 게스트 초대가 필요합니다.
팀원마다 다른 PC의 `localhost`를 사용해도 동일한 ACS 주소와 포트로 실행하면 같은 개발용 앱으로 테스트할 수 있습니다.
각자의 DB·Redis·HTTPS 인증서는 별도로 준비합니다.

`.env.azure.local.properties`의 최소 설정 예시입니다. `<...>`는 전달받거나 로컬에서 정한 값으로 교체합니다.
로컬 기본값을 사용할 선택 항목은 생략합니다. `.env.example`의 빈 항목을 전부 복사하면 기본값을 빈 문자열로 덮어쓸 수 있습니다.

```properties
AUTH_DB_URL=jdbc:postgresql://localhost:5432/<개발용_DB>
AUTH_DB_USERNAME=<로컬_DB_사용자>
AUTH_DB_PASSWORD=<로컬_DB_비밀번호>
AUTH_REDIS_HOST=localhost
AUTH_REDIS_PORT=6379
AUTH_SAML_ENABLED=true
AUTH_SAML_METADATA_LOCATION=<개발용_앱_메타데이터_URL>
AUTH_SAML_ENTITY_ID=<개발용_앱_Entity_ID>
AUTH_SAML_SUBJECT_ATTRIBUTE=subject
AUTH_SAML_NAME_ATTRIBUTE=displayName
AUTH_SAML_EMAIL_ATTRIBUTE=email
AUTH_SAML_EMPLOYEE_NUMBER_ATTRIBUTE=employeeNo
```

위 속성 이름은 아래 개발용 앱의 클레임 예시와 일치해야 합니다.
인증 서버 기동 후 브라우저에서 `https://localhost:8082/api/v1/auth/sso/login`으로 이동합니다.
SAML 요청에 ForceAuthn을 넣으므로, Microsoft 로그인 세션이 있어도 Azure가 계정을 다시 확인한 뒤 콜백으로 돌아옵니다.
세션만으로 바로 통과시키려면 `AUTH_SAML_FORCE_AUTHN=false`로 끕니다.
계정 입력부터 확인하려면 시크릿 창에서 시작합니다.
프론트의 `/auth/callback`과 browser-token 호출이 준비돼 있어야 로그인 이후 Access JWT를 받아 업무 화면으로 이어갈 수 있습니다.

## 3. 프론트 담당자 설정

각 프론트 모듈 디렉터리에서:

```powershell
npm ci
npm run dev:https
```

| 모듈 | HTTPS 개발 주소 |
| --- | --- |
| deployment/frontend | `https://localhost:5173` |
| ops/frontend | `https://localhost:5174` |

`dev:https`는 루트 `.local-certs/`의 인증서를 읽고 포트를 고정합니다. 인증서가 없거나 포트가 사용 중이면 실패합니다.
기존 `npm run dev`의 HTTP 모드는 인증과 무관한 UI 작업용이며 SSO 테스트에는 사용하지 않습니다.
기존 `/api` 프록시는 업무 백엔드(8080)용입니다. 인증 요청은 아래 인증 서버의 절대 URL로 보냅니다.

각 프론트의 `.env.https.local`(커밋 금지)에 설정:

```dotenv
VITE_AUTH_BASE_URL=https://localhost:8082
```

인증 주소가 비었거나 올바른 HTTPS URL이 아니면 로그인 상태 복원·로그인 이동을 중단하고 설정 오류를 안내합니다. 이때 API 요청은 보내지 않습니다. 주소가 유효하지만 인증 서버가 실행 중이 아니면 연결 실패를 안내하며 로그인 성공으로 처리하지 않습니다. HTTP UI 미리보기의 `.env.local`과 HTTPS SSO 실행의 `.env.https.local`은 실행 모드에 맞춰 적용하고, 실제 SSO 검증은 위의 HTTPS 실행 절차를 따릅니다.

Vite의 `LOCAL_TLS_CERT`, `LOCAL_TLS_KEY` 재정의는 일반 파일 경로(`C:/.../localhost.pem`)를 사용합니다. Spring의 `file:` 접두사를 붙이지 않습니다.
`VITE_` 값은 브라우저 번들에 노출되므로 인증 서버 주소만 넣고 DB 비밀번호·인증서 개인키·JWT 개인키는 넣지 않습니다.
S15P31A406-30: 배포 프론트에는 AUTH-01·DS-01 시안 기반의 `/login`·`/auth/callback` 화면이 있습니다.
루트(`/`)는 미인증이면 로그인 화면으로, 로그인 상태이면 ADMIN은 운영 관리의 앱 관리(`VITE_OPS_URL`의 `/apps`, S15P31A406-306. 운영 관리 주소가 없으면 `/dashboard`), 나머지는 `/dashboard`(대시보드)로 이동합니다. 본인 정보는 헤더의 이름을 눌러 `/account`에서 봅니다. `/auth/callback`도 세션 복원 후 같은 경로로 이동합니다. 호스트 전용 브라우저 쿠키로 Access JWT를 받은 뒤
`GET /api/v1/users/me`를 Bearer로 호출하여 본인 이름·이메일·현재 역할을 표시합니다.
본인 정보 조회 실패를 로그인 성공으로 표시하지 않습니다. 토큰 원문은 표시·저장하지 않고 메모리에만 둡니다.
만료 약 30초 전에 browser-token으로 자동 재발급합니다. 브라우저 쿠키는 회전하지 않으며 출처가 다른 탭끼리도 같은 Refresh 세대를 소모하지 않습니다.
로그아웃은 서버의 204 이후 화면 상태를 지우고 BroadcastChannel로 같은 출처의 탭에 알립니다. 로그인 변경도 알리며, 늦게 도착한 응답은 세대 번호로 무효화합니다. 다른 출처·앱은 다음 요청에서 세션 폐기를 확인합니다.
S15P31A406-31에서 배포 프론트의 세션을 화면·라우터·API가 공유하도록 연결했습니다. 업무 화면은 로그인이 필요하고 `/admin/**`는 ADMIN만 접근합니다. 사용자 · 역할 화면은 운영 관리(`/users`)로 옮겼고, 포털의 `/admin/users`는 `VITE_OPS_URL`의 그 화면으로 보냅니다(S15P31A406-267). 업무 API는 Bearer를 전달하며 401이면 세션을 비웁니다. 출처가 다른 배포·운영 프론트 간 직렬화는 후속 연결 대상입니다.
최신 Chrome·Edge의 HTTPS 환경을 사용하며, 네트워크 오류나 인증 실패를 자동 재시도하지 않습니다.
로그아웃은 플랫폼 세션만 폐기하며 Microsoft SSO 세션을 종료하는 SLO는 구현하지 않았습니다.
배포 시 `/auth/callback`, `/account`, `/apps` 등 프론트 경로를 SPA `index.html`로 연결해야 합니다. 운영 프론트의 로그인 연결은 별도 작업입니다.

다른 프론트 앱에서 연결할 때의 기본 요청 예시는 다음과 같습니다.

```typescript
const authBaseUrl = import.meta.env.VITE_AUTH_BASE_URL
// 로그인 버튼: fetch가 아니라 브라우저 이동으로 SAML 시작
window.location.assign(`${authBaseUrl}/api/v1/auth/sso/login`)

// /auth/callback 화면에서 실행
const response = await fetch(`${authBaseUrl}/api/v1/auth/browser-token`, {
  method: 'POST',
  credentials: 'include',
  headers: { 'X-CSRF-Protection': '1' },
})
if (!response.ok) throw new Error('로그인 세션을 확인할 수 없습니다.')
const { data } = await response.json()
// data.accessToken은 메모리에 보관하고 업무 API 요청에 Bearer로 전달
```

- 기본 콜백은 `https://localhost:5173/auth/callback`입니다. 운영 관리 프론트를 테스트할 때는 인증 서버의 `AUTH_SUCCESS_URL`을 `https://localhost:5174/auth/callback`으로 바꿉니다.
- 현재 콜백은 설정된 한 주소로 고정됩니다. 요청 URL이나 RelayState로 임의 콜백을 받지 않습니다.
- 서버의 `AUTH_ALLOWED_ORIGINS`는 두 HTTPS 출처를 기본 허용합니다. `localhost`와 `127.0.0.1`을 섞지 않습니다.
- 리프레시 쿠키: `__Host-gscode_refresh; Secure; HttpOnly; SameSite=Strict; Path=/`.
- SAML 왕복용 세션 쿠키: `JSESSIONID; Secure; HttpOnly; SameSite=None`. Azure가 ACS에 POST할 때 필요합니다.
- 프론트와 인증 서버 모두 HTTPS여야 합니다. 쿠키는 포트로 격리되지 않으므로 localhost의 다른 앱도 신뢰할 수 있어야 합니다.
- browser-token/refresh/logout은 `credentials: 'include'`와 `X-CSRF-Protection: 1`을 사용하고 만료된 Bearer를 붙이지 않습니다.
- 브라우저는 browser-token을 사용하고 실패한 발급을 무한 재시도하지 않습니다. 기존 Refresh API 클라이언트는 탭을 포함해 직렬화해야 하며, 같은 세대의 동시 갱신·응답 유실 후 재시도는 세션 폐기로 이어질 수 있습니다.
- dev/prod도 프론트와 auth가 같은 HTTPS 사이트에 속하도록 주소를 정합니다. 서로 다른 사이트 쿠키는 별도 설계가 필요합니다.

## 4. Azure 앱 준비 후 채울 항목

환경변수 키만 적은 템플릿은 [auth/.env.example](../../../auth/.env.example)입니다.

| 변수 | 준비할 값 |
| --- | --- |
| AUTH_SAML_ENABLED | local 연결 준비 후 true; dev/prod는 기본 true |
| AUTH_SAML_METADATA_LOCATION | 해당 앱의 Federation Metadata URL 또는 XML 파일 리소스 경로 |
| AUTH_SAML_ENTITY_ID | Azure에 등록한 서비스 식별자와 동일한 값 |
| AUTH_SAML_ACS_URL | local은 `https://localhost:8082/api/v1/auth/sso/acs`; 배포 환경은 확정된 HTTPS 호스트의 같은 경로 |
| AUTH_SAML_SUBJECT_ATTRIBUTE | 안정적인 사용자 고유 식별자 Attribute 이름 |
| AUTH_SAML_NAME_ATTRIBUTE | 이름 Attribute 이름 |
| AUTH_SAML_EMAIL_ATTRIBUTE | 이메일 Attribute 이름 |
| AUTH_SAML_EMPLOYEE_NUMBER_ATTRIBUTE | 사번 Attribute 이름; 개발 사용자는 합성 사번 준비 |
| AUTH_SAML_FORCE_AUTHN | 생략하면 true(로그인마다 Azure가 계정 재확인); Azure 세션으로 바로 통과시키려면 false |
| AUTH_ALLOWED_ORIGINS / AUTH_SUCCESS_URL | 정확한 HTTPS 프론트 출처 목록 / 고정 콜백 주소 |
| AUTH_JWT_ISSUER / AUTH_JWT_AUDIENCE | 환경별 발급자 / 대상 |
| AUTH_JWT_PUBLIC_KEY_LOCATION / AUTH_JWT_PRIVATE_KEY_LOCATION | dev/prod의 X.509 공개키 / PKCS#8 개인키 리소스 경로 |
| AUTH_DB_URL / AUTH_DB_USERNAME / AUTH_DB_PASSWORD | 해당 환경 전용 DB |

Azure의 Sign-on URL은 인증 호스트의 `/api/v1/auth/sso/login`입니다. 개발용 도메인은 인프라 담당자와 확정하며 사측용 주소로 대체 등록하지 않습니다.
현재 코드는 NameID가 아닌 설정된 SAML Attribute에서 subject를 읽으므로 고유 식별자를 Attribute로 내려주도록 매핑합니다.
테스트 계정의 앱 접근 권한을 부여하고 이름·이메일·사번이 실제 응답에 포함되는지 확인합니다. 관리자·승인자 역할은 IdP 속성이 아닌 플랫폼 DB에서 관리합니다.
사측 프로퍼티 파일을 받으면 그 키 이름을 현재 환경변수에 맞게 매핑해야 할 수 있습니다. 파일을 Git에 올리지 않습니다.

### 개발용 앱의 클레임과 MFA

개발용 앱에서 아래처럼 사용자 지정 클레임을 만들었다면 환경변수에는 **실제 SAML Attribute 이름**을 지정합니다.
사용자 지정 클레임의 namespace를 비워 두었을 때의 예시입니다.

| 환경변수 | Attribute 이름 | Entra 원본 속성 |
| --- | --- | --- |
| AUTH_SAML_SUBJECT_ATTRIBUTE | subject | user.objectid |
| AUTH_SAML_NAME_ATTRIBUTE | displayName | user.displayname |
| AUTH_SAML_EMAIL_ATTRIBUTE | email | user.mail |
| AUTH_SAML_EMPLOYEE_NUMBER_ATTRIBUTE | employeeNo | user.objectid (개발 전용 대체값) |

개발 계정에 사번이 없으면 고유 object ID를 사번 대체값으로 사용할 수 있습니다. 운영은 사측의 실제 사번 계약을 따릅니다.
이름·메일 속성은 비어 있지 않아야 합니다. 누락된 이메일을 UPN으로 임의 대체하거나 이메일로 기존 사용자를 연결하지 않습니다.
Entra 앱에 할당한 `User`는 앱 접근 역할이며 플랫폼의 DEVELOPER·REVIEWER·ADMIN과 별개입니다.

MFA는 Entra가 로그인 정책에 따라 처리합니다. 우리 서비스에 OTP 입력·검증 API를 추가하지 않습니다.
MFA가 요구되면 사용자가 Microsoft 화면에서 완료한 뒤 같은 ACS로 돌아옵니다.
우리 서버는 SAML 응답의 서명과 요청 연결 등을 검증하며, 현재 코드가 특정 MFA 인증 강도를 별도로 강제하는 것은 아닙니다.
참고: [Microsoft Entra의 SAML 인증](https://learn.microsoft.com/en-us/entra/architecture/auth-saml).

## 5. 확인 순서와 현재 한계

1. HTTPS 인증 서버와 프론트가 인증서 경고 없이 열리는지 확인합니다.
2. 설정 전 로그인 503과 로그인 우회 경로 부재를 확인합니다.
3. Azure 등록 후 로그인 시작 → MS 인증 → ACS → 프론트 콜백 → refresh → Bearer API를 확인합니다.
4. 새로고침·토큰 만료·로그아웃·권한별 사용자를 확인합니다.

실제 MS 로그인 성공 여부는 환경별로 기록합니다. 메타데이터 조회 성공이나 합성 IdP 자동 테스트 통과만으로 실제 로그인이 검증된 것은 아닙니다.
개발 테넌트에서 성공하더라도 사측 테넌트의 사용자 할당·클레임·서명 정책·네트워크 조건은 별도 검증해야 합니다.
S15P31A406-141의 검증 기록에는 다음 항목을 남기며 계정 정보·토큰·SAML 응답 원문은 첨부하지 않습니다.

- 검증 대상 환경과 수행 시각, 실제 로그인 완료 여부
- ACS 성공 후 고정 콜백 복귀 및 Secure·HttpOnly 리프레시 쿠키 설정
- refresh 성공, 새 토큰의 Bearer 인증 성공, 변조 토큰의 401
- 추가 refresh 성공, logout의 204, 로그아웃 후 기존 Bearer와 refresh의 401
- 실패 항목과 아직 수행하지 않은 항목

### 개발용 Azure 로컬 연동 검증 기록 (2026-10-20)

개발용 Entra 앱과 로컬 HTTPS 인증 서버로 실제 SAML 로그인 후 회원·Redis 세션 생성을 확인했습니다.
Microsoft 로그인 세션이 있는 브라우저는 바로 콜백으로 복귀했고, 시크릿 창에서는 Microsoft 로그인 화면으로 이동했습니다.
임시 로컬 검증 도구로 아래 상태 코드를 확인했으며 토큰·계정·인증서 원문은 기록하지 않았습니다.
이 임시 도구는 제품 프론트나 배포 대상에 포함하지 않습니다.

| 확인 항목 | 결과 |
| --- | --- |
| 미인증 요청 → 보호된 `/actuator` 경로 | 401 |
| 로그인 후 Refresh 쿠키로 첫 Access JWT 발급 | 200 |
| 정상 Bearer로 보호된 `/actuator` 경로 접근 | 200 |
| 변조한 Bearer로 같은 경로 접근 | 401 |
| Refresh 회전 및 새 Bearer로 같은 경로 접근 | 각각 200 |
| 로그아웃 | 204 |
| 로그아웃 후 기존 Bearer와 Refresh 사용 | 각각 401 |

보호 경로 검사는 임시 로컬 도구가 인증 서버에 Bearer를 전달한 결과입니다.
배포·운영 모듈의 업무 API 인증 및 제품 프론트의 콜백 구현 완료를 의미하지 않습니다.
같은 작업에서 `:auth:test :auth:bootJar`가 성공했고 자동 테스트 29개가 통과했습니다.
사측 테넌트 연동, ALB·Ingress를 거친 HTTPS·쿠키 왕복, 여러 인증 Pod의 SAML 요청 세션 공유는 후속 검증으로 남깁니다.

로컬 신뢰 인증서 설치는 개발자가 직접 수행합니다. 공유 인프라 배포·DNS·인증서 적용은 인프라 담당자 확인 후 진행합니다.

참고: [Spring HTTPS](https://docs.spring.io/spring-boot/how-to/webserver.html), [Vite HTTPS](https://vite.dev/config/server-options), [mkcert](https://github.com/FiloSottile/mkcert).

Redis 환경변수는 AUTH_REDIS_HOST, AUTH_REDIS_PORT, AUTH_REDIS_USERNAME, AUTH_REDIS_PASSWORD, AUTH_REDIS_SSL입니다. dev/prod는 호스트를 반드시 지정합니다.
저장 구조·메모리 한도·장애 복구 정책은 [인증 서버 README](../../../auth/README.md#redis-실행과-저장-구조)를 참고합니다. 기존 토큰 방식에서 전환할 때는 재로그인이 필요합니다.

## 로컬 통합 테스트

배포·운영 백엔드와 함께 띄워 로그인 토큰으로 업무 API를 확인하는 방법은 [로컬 통합 테스트](local-e2e.md)를 따릅니다.
이때는 `.env.azure.local.properties` 대신 저장소 루트의 `.env` 하나에 인증·배포·운영 설정을 함께 두고, 고정 JWT 키와 공용 DB·Redis 포트를 씁니다.

## 사용자·역할 관리 연결

S15P31A406-29의 역할 정책, 전체 플랫폼 세션 무효화, 최초 관리자 설정과 API 적용 방법은 [권한 개발 가이드](authorization-development.md)를 따릅니다. 인증 서버의 JWT 검증만 구현되었다고 다른 API 모듈의 권한 검사가 자동 적용되는 것은 아닙니다.

### 앱 URL로 직접 접속하기 (146번)

앱별 Host 전용 HttpOnly 쿠키와 5분 TTL의 탭별 검증 쿠키·일회용 코드로 중앙 SSO와 연결합니다. 부모 도메인 쿠키와 localStorage 토큰 공유는 사용하지 않습니다.
[앱 인증 ADR](../02-architecture/adr/0016-app-host-authentication-envoy.md)와 [Gateway 설정](../../../infra/helm/app-access/README.md)을 참고합니다. 새 브라우저 세션 방식으로 전환할 때 기존 사용자는 재로그인해야 합니다.
