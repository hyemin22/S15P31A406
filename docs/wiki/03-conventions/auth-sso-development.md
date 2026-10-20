# 인증 개발 환경: HTTPS와 Azure SAML

관련 이슈: S15P31A406-28, S15P31A406-141. local/dev/prod 모두 실제 SAML 로그인 코드를 사용합니다.
로그인 우회 API와 개발용 사용자 자동 생성 코드는 제거했습니다. Azure 등록 전에는 인증 서버의 기동·헬스체크와 자동 테스트만 가능합니다.
테스트 소스의 합성 IdP는 자동 테스트 전용이며 실행 애플리케이션에 포함되지 않습니다.

## 환경별 계약

| 환경 | IdP | HTTPS 처리 | JWT 키·DB |
| --- | --- | --- | --- |
| local | 개발용 Entra 앱 | Spring과 Vite가 로컬 인증서 사용 | 로컬 DB, 재시작마다 임시 JWT 키 생성 |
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

JDK 21과 전용 PostgreSQL 16 DB, Redis를 준비합니다. `auth/`에서 `docker compose -f compose.redis.yml up -d`로 로컬 Redis를 띄웁니다. 기본 연결은 localhost:6379입니다. `auth/src/main/resources/db/auth-schema.sql`은 회원 테이블용 수동 초기 DDL입니다. auth_session·refresh_token 테이블은 만들지 않습니다.
기존 DB에는 먼저 컬럼·제약을 비교하고 필요한 변경만 트랜잭션으로 적용합니다. 이 파일은 재실행 가능한 마이그레이션이 아닙니다.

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

Vite의 `LOCAL_TLS_CERT`, `LOCAL_TLS_KEY` 재정의는 일반 파일 경로(`C:/.../localhost.pem`)를 사용합니다. Spring의 `file:` 접두사를 붙이지 않습니다.
`VITE_` 값은 브라우저 번들에 노출되므로 인증 서버 주소만 넣고 DB 비밀번호·인증서 개인키·JWT 개인키는 넣지 않습니다.
프론트 앱은 `VITE_AUTH_BASE_URL`을 아래 예시처럼 읽어 사용해야 합니다. 로그인 화면·콜백 라우트 구현은 프론트 후속 작업입니다.

```typescript
const authBaseUrl = import.meta.env.VITE_AUTH_BASE_URL
// 로그인 버튼: fetch가 아니라 브라우저 이동으로 SAML 시작
window.location.assign(`${authBaseUrl}/api/v1/auth/sso/login`)

// /auth/callback 화면에서 실행
const response = await fetch(`${authBaseUrl}/api/v1/auth/refresh`, {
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
- refresh/logout은 `credentials: 'include'`와 `X-CSRF-Protection: 1`을 사용하고 만료된 Bearer를 붙이지 않습니다.
- 토큰 재발급은 탭을 포함해 직렬화합니다. 실패한 리프레시를 무한 재시도하지 않습니다. 같은 세대의 동시 갱신·성공 응답 유실 후 재시도는 세션 폐기로 이어질 수 있습니다.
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
| AUTH_ALLOWED_ORIGINS / AUTH_SUCCESS_URL | 정확한 HTTPS 프론트 출처 목록 / 고정 콜백 주소 |
| AUTH_JWT_ISSUER / AUTH_JWT_AUDIENCE | 환경별 발급자 / 대상 |
| AUTH_JWT_PUBLIC_KEY_LOCATION / AUTH_JWT_PRIVATE_KEY_LOCATION | dev/prod의 X.509 공개키 / PKCS#8 개인키 리소스 경로 |
| AUTH_DB_URL / AUTH_DB_USERNAME / AUTH_DB_PASSWORD | 해당 환경 전용 DB |

Azure의 Sign-on URL은 인증 호스트의 `/api/v1/auth/sso/login`입니다. 개발용 도메인은 인프라 담당자와 확정하며 사측용 주소로 대체 등록하지 않습니다.
현재 코드는 NameID가 아닌 설정된 SAML Attribute에서 subject를 읽으므로 고유 식별자를 Attribute로 내려주도록 매핑합니다.
테스트 계정의 앱 접근 권한을 부여하고 이름·이메일·사번이 실제 응답에 포함되는지 확인합니다. 관리자·승인자 역할은 IdP 속성이 아닌 플랫폼 DB에서 관리합니다.
사측 프로퍼티 파일을 받으면 그 키 이름을 현재 환경변수에 맞게 매핑해야 할 수 있습니다. 파일을 Git에 올리지 않습니다.

## 5. 확인 순서와 현재 한계

1. HTTPS 인증 서버와 프론트가 인증서 경고 없이 열리는지 확인합니다.
2. 설정 전 로그인 503과 로그인 우회 경로 부재를 확인합니다.
3. Azure 등록 후 로그인 시작 → MS 인증 → ACS → 프론트 콜백 → refresh → Bearer API를 확인합니다.
4. 새로고침·토큰 만료·로그아웃·권한별 사용자를 확인합니다.

지금은 Azure 앱을 등록하지 않았으므로 실제 MS 로그인 성공을 검증한 상태가 아닙니다. 합성 IdP 자동 테스트는 별도로 계속 실행합니다.
로컬 신뢰 인증서 설치는 개발자가 직접 수행합니다. 공유 인프라 배포·DNS·인증서 적용은 인프라 담당자 확인 후 진행합니다.

참고: [Spring HTTPS](https://docs.spring.io/spring-boot/how-to/webserver.html), [Vite HTTPS](https://vite.dev/config/server-options), [mkcert](https://github.com/FiloSottile/mkcert).

Redis 환경변수는 AUTH_REDIS_HOST, AUTH_REDIS_PORT, AUTH_REDIS_USERNAME, AUTH_REDIS_PASSWORD, AUTH_REDIS_SSL입니다. dev/prod는 호스트를 반드시 지정합니다.
저장 구조·메모리 한도·장애 복구 정책은 [인증 서버 README](../../../auth/README.md#redis-실행과-저장-구조)를 참고합니다. 기존 토큰 방식에서 전환할 때는 재로그인이 필요합니다.

## 사용자·역할 관리 연결

S15P31A406-29의 역할 정책, 전체 플랫폼 세션 무효화, 최초 관리자 설정과 API 적용 방법은 [권한 개발 가이드](authorization-development.md)를 따릅니다. 인증 서버의 JWT 검증만 구현되었다고 다른 API 모듈의 권한 검사가 자동 적용되는 것은 아닙니다.
