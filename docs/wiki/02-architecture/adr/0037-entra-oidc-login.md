# 0037. Microsoft Entra 로그인은 SAML을 제거하고 OIDC를 사용한다

- 상태: 채택 (멘토의 OIDC 전환 안내를 사용자가 전달, 2026-10-28)
- 관련: S15P31A406-314, S15P31A406-315, S15P31A406-316, S15P31A406-360, ADR 0006, 0007, 0016, 0020

## 배경

기존 SAML 연동 대신 OIDC로 진행하라는 멘토의 결정을 반영한다. 로컬은 팀 개발용 Entra 테넌트/앱을, 회사 연동 배포 환경은 사측 테넌트/앱을 사용한다. 실제 식별자와 비밀값은 기록하지 않는다.

## 결정

- Spring Security OAuth2 Client의 OIDC Authorization Code + PKCE(S256) 흐름을 사용하고 SAML 의존성과 구현을 제거한다. 비밀번호를 플랫폼이 받지 않는다.
- `/api/v1/auth/sso/login`과 로그인 이후 플랫폼 회원·Redis 세션·자체 JWT 계약은 유지한다. Microsoft의 ID 토큰을 업무 API용 플랫폼 토큰으로 사용하지 않는다.
- `AUTH_OIDC_*`로 issuer, client ID/secret, redirect URI, 클레임 이름을 주입한다. issuer는 특정 Entra 테넌트의 HTTPS v2 issuer로 고정한다. dev/prod는 설정 누락·비활성화 시 기동을 거절한다.
- Redirect URI는 Entra에 등록된 주소를 명시한다. 신규 연동은 Spring 콜백 형태인 `/login/oauth2/code/ent`를 사용한다. 기존 `/api/v1/auth/sso/acs`, `/api/v1/auth/sso/callback`도 설정으로 유지할 수 있으며 OIDC GET 콜백으로 처리한다.
- 로컬 통합 개발은 `https://auth.gscode.localhost`를 인증 주소로 사용한다. 선택적으로 `infra/k8s/local/auth-oidc-route.yaml`을 로컬 HTTPS Gateway에 적용해 기존 호스트 인증 서버 Backend(8082)에 연결한다. 로그인 프론트도 같은 HTTPS 사이트의 호스트와 신뢰된 인증서를 사용한다.
- 로그인 요청은 state별로 임시 HttpSession에 보관한다(10분, 최대 8개). → [ADR 0059](0059-oidc-login-state-jwe-cookie.md)에서 state별 JWE 쿠키(10분, 최대 4개)로 바꿨다(S15P31A406-599). 성공·실패 때 해당 요청만 한 번 소비하며 다른 탭의 요청은 유지한다. state·nonce·PKCE와 서명·발급자·대상·만료 검증은 프레임워크 검증을 사용한다.
- Microsoft ID 토큰에서 검증된 클레임만 사용한다. 회원 식별자는 아래 두 테넌트 지원 결정에 따라 `<tid>:<oid>`이며 `tid`는 설정 테넌트와 일치해야 한다. `name`은 `이름(사번)/부서`로 파싱해 세 값을 저장하고 이메일은 지정한 클레임에서 읽는다. 필수 정보 누락·형식 오류는 회원과 세션을 만들기 전에 거절한다. 사번·이메일·이름으로 회원을 합치지 않는다(DB 변경 0013).
- 진단에는 누락된 필수 클레임 이름만 기록하고 토큰·Secret·사용자 값은 기록하지 않는다. Microsoft 액세스/리프레시 토큰은 장기 저장하지 않는다.
- 앱별 일회용 복귀 흐름과 MCP 브라우저 동의는 유지한다. MCP 인가 서버와 Entra OIDC 클라이언트는 서로 다른 역할이다.
- OIDC 콜백은 브라우저의 GET 이동이므로 임시 세션 쿠키는 Secure·HttpOnly·SameSite=Lax를 사용한다. 플랫폼 쿠키 정책은 유지한다.

## 두 테넌트 동시 지원(S15P31A406-360, 2026-10-28 사용자 결정)

위 결정의 「단일 환경은 하나의 IdP」를 아래로 바꾼다. 나머지(PKCE, state·nonce, `__Host-` 임시 세션 쿠키, 클레임 진단, 자동 병합 금지)는 그대로다.

- 등록 정보를 두 개 둔다. 회사 Entra는 `entra-corp`(버튼 「회사 계정으로 로그인」), 개발용 Entra는 `entra-dev`(버튼 「개발용 계정으로 로그인」)다. 운영에서도 둘 다 로그인할 수 있다. 개발용 Entra도 회사 권고에 따라 SAML 대신 OIDC로 붙인다.
- 등록 정보마다 issuer(특정 테넌트의 v2), Client ID/Secret, 이름·이메일 클레임 이름(`AUTH_OIDC_CORP_*`, `AUTH_OIDC_DEV_*`)을 따로 둔다. 회사는 issuer가 있으면 켜지고, 개발용은 `AUTH_OIDC_DEV_ENABLED`(기본 true)로 끈다. 회사 값 없이 개발용만으로 운영에 릴리스할 수 있고, 개발이 끝나면 설정 하나로 개발용 버튼과 시작·콜백 주소를 함께 닫는다. dev/prod는 하나 이상 켜져야 기동한다. 두 등록 정보가 같은 테넌트면 기동을 거절한다.
- Redirect URI는 `<AUTH_PUBLIC_ORIGIN>/login/oauth2/code/<registrationId>`로 정한다. `AUTH_OIDC_REDIRECT_URI`와 예전 `/login/oauth2/code/ent`, `/api/v1/auth/sso/acs`, `/api/v1/auth/sso/callback` 호환은 없앤다.
- 로그인 시작 `/api/v1/auth/sso/login`은 `provider=CORP|DEV`를 받는다. 켜진 것이 하나면 바로 보내고, 둘이면 포털 `/login`에서 고르게 한다(앱 로그인의 `appState`는 넘긴다). 포털은 `/api/v1/auth/sso/providers`로 켜진 목록만 버튼으로 그린다. 인증 서버가 따로 HTML 화면을 만들지 않는 것은 화면을 shadcn-vue 포털 한 곳에 두기 위해서다.
- 회원 식별자 `sso_subject`는 `<tid>:<oid>`(소문자)다. ID 토큰의 `tid`가 그 등록 정보의 테넌트와 같아야 하고, `oid`는 GUID여야 한다. `oid`는 테넌트마다 따로 매겨지므로 테넌트를 붙여 겹치지 않게 한다. 회원 식별 클레임은 설정으로 바꿀 수 없다(`AUTH_OIDC_SUBJECT_CLAIM` 제거).
- 같은 사람이 회사 계정과 개발용 계정을 둘 다 쓰면 서로 다른 회원이다. 이메일·이름으로 합치지 않고, 역할·권한도 회원마다 따로 준다. 두 테넌트의 회원은 `<tid>:<oid>`로 구분한다.
- 어느 테넌트로 로그인했는지는 `tid`로 알 수 있으므로 DB 스키마를 바꾸지 않는다. 내 정보(`/api/v1/users/me`)에 `identityProvider`(`CORP`·`DEV`, 켜진 테넌트와 맞지 않으면 `null`)를 더한다.
- 별도 사번 클레임 매핑과 개발용 임시 사번 설정은 사용하지 않는다. 회사·개발용 모두 검증된 `name`에서 이름·사번·부서를 파싱하며, 개발용 표시 이름도 `이름(SSAFY 학번)/SSAFY 프로젝트`로 맞춘다.
- 운영 기존 회원(SAML subject = 개발용 Entra objectId)은 [DB 변경 0007](../db-changes/0007-2026-10-28-member-sso-subject-tenant.md)로 앞에 개발용 테넌트 ID를 붙인다. 스키마 변경이 아닌 데이터 변경이며 릴리스와 같은 작업 시간에 적용한다.
- 차트는 켠 등록 정보의 SSM 값(`auth/oidc/dev/*`, `auth/oidc/corp/*`)만 읽는다(`global.oidc.dev.enabled` 기본 true, `global.oidc.corp.enabled` 기본 false).

## 영향과 검증

### 표시 이름에서 회원 프로필 저장(S15P31A406-316, 2026-10-29 요구사항 변경)

검증된 OIDC `name`은 `이름(사번)/부서` 형식이며 이를 파싱해 `member.name`·`employee_no`·`department`에 각각 저장합니다(S15P31A406-316, DB 변경 0013). 별도 `employeeNo`·부서 클레임은 요구하지 않습니다. 회원은 `<tid>:<oid>`로 식별하며 사번·이메일·이름으로 계정을 합치지 않습니다. 개발용 Entra의 표시 이름도 `이름(SSAFY 학번)/SSAFY 프로젝트`로 맞춥니다. 이전 회원은 부서·사번이 NULL일 수 있고, 재로그인하면 같은 회원 ID·역할·담당 관계를 유지한 채 파싱한 프로필을 갱신합니다.

### localhost:3000 회사 콜백 중계(S15P31A406-316, 2026-10-29)

- 회사에서 안내한 개발 콜백은 `http://localhost:3000/auth/callback`입니다. `AUTH_OIDC_LOCAL_CORP_CALLBACK_ENABLED=true`인 local 프로필에서 회사 등록 정보의 인가·토큰 교환 redirect_uri만 이 주소로 바꿉니다. dev/prod 및 다른 프로필은 해당 설정을 거절합니다. 개발용 등록 정보와 운영의 HTTPS 콜백은 기존 주소를 유지합니다.
- `tools/oidc-probe`의 relay 모드는 루프백에서 code/state 또는 error/state를 받아 고정된 로컬 HTTPS 인증 서버의 `/login/oauth2/code/entra-corp`로 브라우저를 302합니다. 사용자가 제공한 복귀 URL·오류 설명·다른 파라미터는 전달하지 않고 HTTP 세션·토큰·회원 데이터를 만들지 않습니다. 중계 대상은 `https://localhost:8082` 또는 `https://auth.gscode.localhost`만 허용합니다.
- 로그인 시작과 최종 검증은 동일한 HTTPS 인증 호스트에서 진행합니다. 그 호스트의 Secure·HttpOnly·SameSite=Lax 임시 쿠키로 state와 요청을 연결하고, 원래 저장한 HTTP redirect_uri로 코드·PKCE를 교환합니다. 인증 서버의 쿠키·토큰 검증 정책은 완화하지 않습니다. 중계 서버는 인증 코드와 state를 로그·파일에 기록하지 않습니다.
- 검증 후 기존 회원·Redis 세션·플랫폼 쿠키를 발급하고 `AUTH_SUCCESS_URL`(앱 로그인은 기존 appState 복귀)로 이동합니다. HTTP 로컬 중계는 운영 연동을 대신하지 않으며, 운영 도메인 콜백은 Entra에 별도 등록합니다.
- 실제 회사 클레임은 사람이 로그인해서 확인합니다. 별도 사번 클레임은 없지만 `name`에 이름·사번·부서가 있어 DB 변경 0013에서 세 값을 나눠 저장합니다. `<tid>:<oid>` 회원 식별은 유지합니다.

보안 검토에 따라 임시 세션은 `__Host-gscode_oidc` 이름과 Path=/, Domain 미지정을 강제하고 URL 세션 추적을 금지한다(ADR 0059 이후 HttpSession을 쓰지 않아 이 검사는 없앴고, 로그인 진행 쿠키 `__Host-gscode_oidc_<state>`가 같은 속성을 씀). 회원 식별 클레임은 `oid`만 허용한다. 환경 변수로 이메일 등 가변 값을 선택하면 기동을 거절한다.

로컬·EKS Envoy 접근 로그는 URL·쿼리·요청 헤더 대신 라우트 이름, 응답 코드, 처리 시간, 요청 ID를 기록한다. 쿼리를 가릴 수 없는 ALB S3 접근 로그는 비활성화한다. 해당 인프라 설정은 별도 승인·적용이 필요하며 기존 로그를 삭제하지 않는다. `node --test infra/k8s/platform/tests/oidc-access-log.test.mjs`는 두 환경의 렌더링 결과와 실제 Envoy 컨테이너에서 합성 코드·state·쿠키·인가 헤더가 기록되지 않는지 검증한다(Docker·kubectl 필요).

Terraform의 파라미터 목록은 SAML 두 키에서 OIDC 세 키로 교체한다. 실제 apply 시 기존 SAML 키 삭제가 계획될 수 있으므로 회사 OIDC 값 등록과 배포·롤백 순서를 사람이 검토한 뒤 적용한다. 이 작업에서는 apply하지 않는다.

최초 OIDC 전환 당시에는 DB 스키마를 변경하지 않았다. 이후 두 테넌트 지원과 DB 변경 0013의 부서 추가·사번 유지 결정을 따른다. 같은 테넌트에서 기존 SAML subject가 `objectid`였다면 OIDC `oid`와 연결될 수 있으나, 운영 데이터에서 사전 확인 없이 자동 병합하지 않는다. 개발 DB의 IdP만 회사 것으로 교체하지 않는다.

합성 OIDC 서버로 코드 교환과 서명 검증, 잘못된 토큰·state·nonce·재사용 거절, 다중 탭과 앱 복귀를 검증한다. 실제 계정 입력·MFA와 클레임 제공 여부는 S15P31A406-316에서 사람이 확인한다. 공유 인프라와 Entra 설정은 이 코드 변경으로 자동 적용하지 않는다.

## 사번 관련 과거 설정

별도 사번 클레임 매핑과 개발용 임시 사번은 사용하지 않습니다. 사번 컬럼 삭제안은 실제 DB 적용 전에 폐기하고 이름(사번)/부서 파싱으로 대체했습니다. member_id·역할·상태는 유지하며 파싱한 프로필만 같은 sso_subject에 갱신합니다.
