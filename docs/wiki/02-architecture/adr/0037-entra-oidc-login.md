# 0037. Microsoft Entra 로그인은 SAML을 제거하고 OIDC를 사용한다

- 상태: 채택 (멘토의 OIDC 전환 안내를 사용자가 전달, 2026-10-28)
- 관련: S15P31A406-314, S15P31A406-315, S15P31A406-316, ADR 0006, 0007, 0016, 0020

## 배경

기존 SAML 연동 대신 OIDC로 진행하라는 멘토의 결정을 반영한다. 로컬은 팀 개발용 Entra 테넌트/앱을, 회사 연동 배포 환경은 사측 테넌트/앱을 사용한다. 실제 식별자와 비밀값은 기록하지 않는다.

## 결정

- Spring Security OAuth2 Client의 OIDC Authorization Code + PKCE(S256) 흐름을 사용하고 SAML 의존성과 구현을 제거한다. 비밀번호를 플랫폼이 받지 않는다.
- `/api/v1/auth/sso/login`과 로그인 이후 플랫폼 회원·Redis 세션·자체 JWT 계약은 유지한다. Microsoft의 ID 토큰을 업무 API용 플랫폼 토큰으로 사용하지 않는다.
- `AUTH_OIDC_*`로 issuer, client ID/secret, redirect URI, 클레임 이름을 주입한다. issuer는 특정 Entra 테넌트의 HTTPS v2 issuer로 고정한다. dev/prod는 설정 누락·비활성화 시 기동을 거절한다.
- Redirect URI는 Entra에 등록된 주소를 명시한다. 신규 연동은 Spring 콜백 형태인 `/login/oauth2/code/ent`를 사용한다. 기존 `/api/v1/auth/sso/acs`, `/api/v1/auth/sso/callback`도 설정으로 유지할 수 있으며 OIDC GET 콜백으로 처리한다.
- 로컬 통합 개발은 `https://auth.gscode.localhost`를 인증 주소로 사용한다. 선택적으로 `infra/k8s/local/auth-oidc-route.yaml`을 로컬 HTTPS Gateway에 적용해 기존 호스트 인증 서버 Backend(8082)에 연결한다. 로그인 프론트도 같은 HTTPS 사이트의 호스트와 신뢰된 인증서를 사용한다.
- 로그인 요청은 state별로 임시 HttpSession에 보관한다(10분, 최대 8개). 성공·실패 때 해당 요청만 한 번 소비하며 다른 탭의 요청은 유지한다. state·nonce·PKCE와 서명·발급자·대상·만료 검증은 프레임워크 검증을 사용한다.
- Microsoft ID 토큰에서 검증된 클레임만 사용한다. 기본 회원 식별자는 `oid`이며 `tid`도 설정 테넌트와 일치해야 한다. 이름·이메일·사번은 명시한 클레임에서 읽고, 누락 시 회원과 세션을 만들지 않는다. 이메일 기반 계정 병합과 임의 사번 대체는 하지 않는다.
- 진단에는 누락된 필수 클레임 이름만 기록하고 토큰·Secret·사용자 값은 기록하지 않는다. Microsoft 액세스/리프레시 토큰은 장기 저장하지 않는다.
- 앱별 일회용 복귀 흐름과 MCP 브라우저 동의는 유지한다. MCP 인가 서버와 Entra OIDC 클라이언트는 서로 다른 역할이다.
- OIDC 콜백은 브라우저의 GET 이동이므로 임시 세션 쿠키는 Secure·HttpOnly·SameSite=Lax를 사용한다. 플랫폼 쿠키 정책은 유지한다.

## 영향과 검증

보안 검토에 따라 임시 세션은 `__Host-gscode_oidc` 이름과 Path=/, Domain 미지정을 강제하고 URL 세션 추적을 금지한다. 회원 식별 클레임은 `oid`만 허용한다. 환경 변수로 이메일 등 가변 값을 선택하면 기동을 거절한다.

로컬·EKS Envoy 접근 로그는 URL·쿼리·요청 헤더 대신 라우트 이름, 응답 코드, 처리 시간, 요청 ID를 기록한다. 쿼리를 가릴 수 없는 ALB S3 접근 로그는 비활성화한다. 해당 인프라 설정은 별도 승인·적용이 필요하며 기존 로그를 삭제하지 않는다. `node --test infra/k8s/platform/tests/oidc-access-log.test.mjs`는 두 환경의 렌더링 결과와 실제 Envoy 컨테이너에서 합성 코드·state·쿠키·인가 헤더가 기록되지 않는지 검증한다(Docker·kubectl 필요).

Terraform의 파라미터 목록은 SAML 두 키에서 OIDC 세 키로 교체한다. 실제 apply 시 기존 SAML 키 삭제가 계획될 수 있으므로 회사 OIDC 값 등록과 배포·롤백 순서를 사람이 검토한 뒤 적용한다. 이 작업에서는 apply하지 않는다.

DB 스키마는 변경하지 않는다. 단일 환경은 하나의 IdP를 사용한다. 같은 테넌트에서 기존 SAML subject가 `objectid`였다면 OIDC `oid`와 연결될 수 있으나, 운영 데이터에서 사전 확인 없이 자동 병합하지 않는다. 개발 DB의 IdP만 회사 것으로 교체하지 않는다.

합성 OIDC 서버로 코드 교환과 서명 검증, 잘못된 토큰·state·nonce·재사용 거절, 다중 탭과 앱 복귀를 검증한다. 실제 계정 입력·MFA와 클레임 제공 여부는 S15P31A406-316에서 사람이 확인한다. 공유 인프라와 Entra 설정은 이 코드 변경으로 자동 적용하지 않는다.

## 개발용 임시 사번 예외

2026-10-28 사용자 요청(S15P31A406-315): local 프로필에서 AUTH_OIDC_LOCAL_EMPLOYEE_NUMBER_FALLBACK=true를 명시한 개발용 Entra 앱만 사번 누락 시 발급자와 사용자 식별자 기반의 고정 local-UUID 값을 사용합니다. 기존 사번은 유지하며 형식 오류는 거절합니다. 기본값은 false이며 dev/prod에서는 활성화를 거절합니다. 사측 로그인 테스트에는 활성화하지 않습니다. DB의 NOT NULL·UNIQUE 제약과 스키마는 변경하지 않습니다.
