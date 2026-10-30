# 회사 OIDC localhost:3000 진단

관련: S15P31A406-316, 요구사항 「MS AD / SSO 연동 로그인 및 권한 관리」.

회사에서 안내한 `http://localhost:3000/auth/callback`으로 OIDC 응답을 받는 로컬 전용 도구입니다. Entra 앱에 등록된 주소와 다르면 AADSTS50011이 발생합니다. Entra 설정을 자동 변경하지 않습니다.

## 실행

JDK 21과 회사 앱의 세 환경 변수가 필요합니다. `.env.example`은 키 이름 참고용이며 자동으로 읽지 않습니다. 실제 값은 로컬 환경 변수로 주입하고 저장소에 기록하지 않습니다.

```powershell
# AUTH_OIDC_CORP_ISSUER_URI, AUTH_OIDC_CORP_CLIENT_ID, AUTH_OIDC_CORP_CLIENT_SECRET를 먼저 주입
.\gradlew.bat :oidc-probe:bootRun
```

1. `http://localhost:3000/probe`를 엽니다.
2. 회사 계정으로 로그인합니다. 개인 계정은 회사 테넌트에 게스트로 등록되지 않았다면 AADSTS50020으로 거절됩니다.
3. Entra는 `http://localhost:3000/auth/callback`으로 인증 코드와 state를 보냅니다.
4. 서버가 코드와 PKCE를 교환하고 ID 토큰의 서명·issuer·audience·만료·nonce를 검증합니다.
5. 주소에서 인증 코드를 제거한 `/probe`에서 실제 `tid`, `oid`, `sub`, `name`, `email`, `preferred_username` 값과 전체 클레임 이름을 한 번 표시합니다. 없는 값은 누락으로 표시합니다.

이 도구는 127.0.0.1:3000에서만 수신하며 DB·Redis와 플랫폼 회원/세션/JWT 발급은 사용하지 않습니다. HTTP 예외는 별도 로컬 프로세스에 한정됩니다. 플랫폼 인증 서버의 HTTPS·Secure 쿠키 정책은 그대로 유지됩니다. 회사 데이터는 파일·로그에 기록하지 않고 새로고침 시 결과를 폐기합니다. 테스트에는 합성 데이터만 사용합니다. 화면에 표시되는 사용자 정보를 저장소나 이슈에 복사하지 않습니다.

표준 OIDC 클라이언트가 Microsoft 토큰을 교환하되 장기 저장하지 않습니다. 표시 결과만 최대 5분 동안 메모리 세션에 두며 조회 즉시 세션을 폐기합니다. Entra 오류 설명과 토큰 원문은 표시하지 않고 오류 코드만 표시합니다. 로그인 페이지의 AADSTS 오류는 브라우저에서 직접 확인합니다.

종료는 실행 터미널에서 Ctrl+C입니다. 이 모듈은 배포 대상이 아닙니다.

## 실제 서비스 로그인 연결(relay 모드)

진단 모드는 클레임만 확인하며 플랫폼 세션을 만들지 않습니다. 서비스 복귀까지 확인하려면 다음처럼 별도 프로세스 환경을 설정합니다. 기존 3000번 진단 프로세스와 동시에 실행할 수 없습니다.

```powershell
# 인증 서버(local 프로필)의 실행 환경
$env:AUTH_OIDC_LOCAL_CORP_CALLBACK_ENABLED = 'true'
# 중계 도구의 실행 환경. 인증 서버의 AUTH_PUBLIC_ORIGIN과 반드시 같은 호스트입니다.
$env:OIDC_PROBE_MODE = 'relay'
$env:OIDC_PROBE_AUTH_ORIGIN = 'https://localhost:8082'
```

중계 대상은 `https://localhost:8082` 또는 `https://auth.gscode.localhost`입니다. HTTPS 인증 호스트와 포털은 같은 사이트로 맞춥니다. 예를 들어 인증 `https://localhost:8082`, 포털 `https://localhost:5173`을 함께 쓰고 인증 서버의 `AUTH_ALLOWED_ORIGINS`와 `AUTH_SUCCESS_URL=https://localhost:5173/auth/callback`, 포털의 `VITE_AUTH_BASE_URL`도 맞춥니다. `*.gscode.localhost` 구성을 쓰면 기존 HTTPS Gateway와 도메인 인증서가 필요합니다. 로컬 중계 때문에 운영 쿠키 정책을 바꾸지 않습니다.

흐름은 포털 → HTTPS 인증 서버 → 회사 Entra → HTTP localhost:3000/auth/callback → 원래 HTTPS 인증 서버 → 토큰 검증·회원/세션 생성 → AUTH_SUCCESS_URL입니다. 중계 도구의 `/probe`도 HTTPS 인증 서버에서 로그인을 시작합니다. `state`, PKCE, nonce와 서명 검증은 인증 서버가 유지합니다. 중계 서버는 code/error와 state만 전달하고 임의 returnTo는 무시합니다. 로그인한 회사 응답에 필수 클레임이 없으면 인증 서버에서 거절되므로 diagnostic 모드로 먼저 누락 여부를 확인합니다.

운영의 Redirect URI는 우리 서비스의 HTTPS 인증 도메인을 Entra에 별도로 등록해야 합니다. `localhost` 설정을 dev/prod에 넣으면 기동이 거절됩니다.

## 검증 명령

```powershell
.\gradlew.bat :oidc-probe:test :oidc-probe:ktlintCheck
```

합성 OIDC HTTP 서버로 실제 코드 교환·PKCE·JWT 서명 검증을 실행합니다. 정상 응답, 이름 누락, 잘못된 서명·nonce·issuer·audience·만료·state, 서명 없는 토큰, 화면 이스케이프와 일회성 결과 폐기를 검사합니다. 실제 회사 로그인과 MFA는 사람이 수행해야 합니다.

플랫폼은 별도 사번 클레임을 요구하지 않고 검증된 name을 이름(사번)/부서로 파싱해 저장합니다(DB 변경 0013). 개발용은 이름(SSAFY 학번)/SSAFY 프로젝트로 설정합니다. 진단 화면은 name 원문을 표시하며 실제 플랫폼은 형식 오류를 거절합니다.
