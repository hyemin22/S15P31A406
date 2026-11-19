# 0060. Entra 로그인 진행 정보는 HttpSession 대신 암호화한 쿠키(JWE)에 담고, 인증 서버를 여러 pod로 띄운다

- 상태: 💬 제안 (팀 검토 전, S15P31A406-599, 앱 로그인 흐름 보완 S15P31A406-600)
- 날짜: 2026-11-19
- 결정자: 팀 (스트레스 테스트 계획 7.1·7.2 후속)
- 관련: S15P31A406-599, S15P31A406-600, [ADR 0037](0037-entra-oidc-login.md)(로그인 요청 임시 HttpSession 결정 변경), [ADR 0007](0007-redis-auth-session.md), [ADR 0022](0022-eks-node-autoscaling.md), [스트레스 테스트 계획](../stress-test-plan.md) 7.1·7.2·7.7

## 배경

- 인증 서버(auth)는 pod 1개입니다. 앱 주소의 모든 요청을 판정하므로 이 pod가 재시작하면 모든 앱과 포털 로그인이 함께 멈춥니다(운영 기준선 ST-01·ST-09에서 재현, [계획 9.2](../stress-test-plan.md#92-운영-기준선-2026-11-17)).
- pod를 늘리지 못하게 막는 것은 Entra 로그인 진행 정보입니다. [ADR 0037](0037-entra-oidc-login.md)은 state별 요청(PKCE 검증값, nonce, 앱 복귀 `appState`)을 임시 HttpSession(pod 메모리)에 두었습니다. 로그인 시작과 Entra 콜백이 다른 pod로 가면 로그인이 실패합니다.
- HttpSession에는 탭 사이 브라우저 토큰 재사용(같은 브라우저의 여러 탭이 동시에 로그인을 마칠 때 브라우저 세션 하나를 같이 씀)도 있었습니다.
- 로그인 전 상태를 Redis에 두면 여러 pod는 되지만, 익명 요청으로 Redis(128MB, noeviction)를 채워 모든 사용자의 로그인·세션 쓰기를 실패시킬 수 있습니다([계획 7.3](../stress-test-plan.md#73-redis가-가득-차는-공격)).

## 검토한 선택지

1. **세션 고정(sticky session)**: 코드 변경이 없지만 ALB·Envoy에 쿠키 기반 고정을 더해야 하고, pod가 내려가면 진행 중인 로그인이 실패합니다. 근본 해결이 아닙니다.
2. **Spring Session + Redis**: 여러 pod에서 동작하지만 로그인 전 익명 요청마다 Redis에 세션이 생겨 7.3의 공격 면이 커집니다. 새 라이브러리도 필요합니다.
3. **암호화한 쿠키(JWE)**: 로그인 진행 정보를 서버에 두지 않고 브라우저 쿠키에 담아 콜백 때 받습니다. 로그인 전 단계에서 서버에 쌓이는 것이 없고, 이미 쓰는 `spring-security-oauth2-jose`(Nimbus)로 만들 수 있습니다. 쿠키 크기와 키 관리가 새로 생깁니다.

## 결정

3번을 택합니다.

### 로그인 진행 쿠키

- 이름 `__Host-gscode_oidc_<state>`, HttpOnly, Secure, SameSite=Lax, Path=/, Domain 없음, 10분. Entra 콜백은 다른 사이트에서 오는 GET 이동(`response_mode=query`)이라 Lax로 전송됩니다.
- 값은 `dir` + `A256GCM` JWE입니다. 서명만 한 JWT는 본문이 보여 PKCE 검증값이 드러나므로 암호화합니다. 헤더 `typ`(`gscode-oidc-request`)로 용도를 가르고, 플랫폼 JWT 서명 키와 다른 전용 대칭키를 씁니다.
- 담는 값은 최소한입니다: state, 등록 정보 ID, PKCE 검증값, nonce, 앱 복귀 `appState`(있을 때), 만료. 등록 정보의 Redirect URI가 템플릿일 때만 그 주소를 더 담습니다. 콜백에서는 등록 정보로 인가 요청을 다시 만듭니다.
- state·PKCE 검증값·nonce는 32바이트 난수(base64url 43자)로 만듭니다. 프레임워크 기본값(96바이트)보다 짧아 쿠키가 작아지고, state는 쿠키 이름에 그대로 씁니다.
- 쿠키 하나는 약 0.55KB(이름 포함)입니다. 브라우저당 동시에 진행하는 로그인은 **4개**로 제한합니다. 8개면 Entra 콜백(긴 인가 코드 포함)이 Tomcat 요청 헤더 기본 한도(8KB)를 넘을 수 있어 계획의 대안대로 줄였습니다(`OidcBrowserFlowTests`가 크기를 확인). 넘으면 새 로그인 시작을 429로 거절합니다.

### 콜백

1. 콜백 주소의 state로 그 이름의 쿠키를 찾습니다. 같은 이름이 둘이면 거절합니다.
2. 복호화하고 `typ`·`kid`·만료(10분)를 확인합니다. JWE 안의 state가 콜백 state와 같아야 합니다(쿠키 이름은 암호화되지 않으므로).
3. 프레임워크가 코드 교환(PKCE)과 ID 토큰 검증(서명·발급자·대상·만료·nonce)을 합니다.
4. 성공·실패와 관계없이 그 탭의 쿠키만 지웁니다. 다른 탭의 쿠키는 그대로라 여러 탭 로그인과 앱 복귀가 서로 섞이지 않습니다.
5. 성공했을 때만 Redis에 `auth:oidc-used:<state 해시>`를 `SET NX`(남은 쿠키 수명 동안)로 남겨, 지운 쿠키를 다시 보내도 같은 로그인 진행 정보로는 한 번만 성공합니다. 이 쓰기는 Entra 로그인을 통과한 뒤라 익명 요청이 닿지 못합니다.

### 탭 사이 브라우저 토큰 재사용

- 로그인 시작 때 브라우저 식별 쿠키 `__Host-gscode_login_browser`(32바이트 난수, 10분)를 없으면 만듭니다.
- 로그인 성공 뒤 그 식별자 해시로 Redis 잠금(`SET NX`, 15초)을 잡고, 먼저 끝난 로그인이 남긴 브라우저 토큰(`auth:oidc-browser:<해시>`, 10분)을 다음 로그인이 이어 씁니다. Redis에는 토큰 원문 대신 같은 키로 암호화한 값(`typ` `gscode-oidc-browser`)만 둡니다.
- 잠금을 5초 안에 얻지 못하면 기다리지 않고 진행합니다. 최악이면 브라우저 세션이 하나 더 생기는 것으로, 로그인은 실패하지 않습니다.

### 키

- `AUTH_LOGIN_STATE_KEY`(32바이트 난수 base64)는 SSM `<ssmPrefix>/auth/login-state-key` → ExternalSecret `auth-env`로 넣습니다(차트 `secrets.auth.loginStateKey`).
- `kid`는 키의 SHA-256 앞 8바이트입니다. 수명이 10분이라 키를 바꿀 때는 이전 키를 `AUTH_LOGIN_STATE_PREVIOUS_KEY`(`secrets.auth.loginStatePreviousKey`)로 10분 이상 두면 진행 중인 로그인이 끊기지 않습니다. 새로 만드는 값은 늘 현재 키로 암호화합니다.
- 키가 없으면 인증 서버는 기동할 때 임시 키를 만들고 경고를 남깁니다. pod 1개에서는 지금(HttpSession)과 같게 동작하므로, SSM 값을 등록하기 전에 이 변경을 릴리스해도 로그인이 깨지지 않습니다. 키 형식이 틀리면 기동을 거절합니다.

### HttpSession 제거와 여러 pod

- 인증 서버는 HttpSession을 쓰지 않습니다. OIDC 체인은 `STATELESS`이고, 세션에 토큰을 저장하는 CSRF 저장소를 쓰지 않습니다(시작·콜백은 GET이고 login CSRF는 `__Host-` 쿠키의 state가 막습니다). `server.servlet.session.*` 설정, 그 설정을 강제하던 기동 검사, `changeSessionId()`를 없앱니다.
- 차트는 `secrets.auth.loginStateKey`가 꺼져 있으면 `replicas.auth`를 1보다 크게 렌더링하지 않습니다. 키 없이 pod를 늘리면 pod마다 임시 키를 써서 로그인이 실패하기 때문입니다.
- `replicas.auth`가 2 이상이면 노드마다 나눠 두고(`topologySpreadConstraints`, `kubernetes.io/hostname`, `DoNotSchedule`), PodDisruptionBudget(`minAvailable` = pod 수 - 1)을 만듭니다. pod 1개일 때는 PDB가 노드 비우기를 막으므로 만들지 않습니다.
- auth CPU 요청을 100m에서 700m로 올립니다(계획 7.7 목표 구성 pod 3 × 700m). 운영 기준선에서 1,000 VU에 약 0.33코어, 초당 약 900건에서 포화했습니다.
- HPA는 이 결정에 넣지 않습니다. 운영 클러스터에 metrics-server가 없어 먼저 설치해야 합니다(계획 7.7 「HPA 3~4」는 후속).

## 영향

- 로그인 전 Entra 경로는 Redis에 쓰지 않습니다. 앱 로그인 흐름(`/_gscode/auth/start`)도 아래 보완(S15P31A406-600)으로 같은 방식을 씁니다.
- 새로 관리할 비밀값이 하나(`auth/login-state-key`) 생깁니다. 값은 사람이 등록합니다.
- 켜는 순서(운영 인프라 매뉴얼 10-16): ① SSM에 키 등록 → ② `secrets.auth.loginStateKey: true`와 `replicas.auth: 3`을 함께 → ③ 릴리스 → ④ pod 하나를 지워도 로그인·앱 접속이 이어지는지 확인. ①만 하고 차트를 켜지 않으면 아무 일도 없고, ① 없이 ②를 하면 ExternalSecret이 실패해 auth가 새 설정으로 뜨지 못합니다.
- 실패한 콜백의 쿠키는 브라우저에서 지우지만 서버는 기억하지 않습니다. 같은 쿠키로 다시 성공하려면 같은 PKCE·nonce로 Entra가 새 인가 코드를 줘야 해서 그 사용자 본인이 아니면 쓸 수 없습니다.
- 로그인을 시작한 브라우저와 다른 브라우저로 콜백을 열면(주소 복사) 쿠키가 없어 실패합니다. HttpSession 때와 같습니다.
- 검증: `LoginStateCodecTests`(위조·변조·다른 용도·만료·키 교체·임시 키), `OidcBrowserFlowTests`(세션 없이 쿠키만으로 성공, 같은 키의 다른 인스턴스가 콜백 처리, 위조·만료·state 바꿔치기·중복 쿠키·재사용 거절, 여러 탭·실패 탭 분리, 동시 재사용 1회만 성공, 탭 사이 토큰 재사용과 동시 콜백 잠금, 쿠키 크기), 차트 `auth-availability.test.mjs`. 두 pod를 실제로 띄운 확인과 ST-01·ST-03 재측정은 운영 반영 뒤 사람이 합니다.

## 보완: 앱 로그인 흐름도 로그인 전에는 서버에 두지 않는다 (S15P31A406-600, 2026-11-19)

[ADR 0016](0016-app-host-authentication-envoy.md)의 앱 로그인 흐름은 `/_gscode/auth/start`가 로그인 전에 `auth:app-flow:*`(앱 호스트·돌아갈 경로·검증값 해시)를 Redis에 10분 두었습니다. 익명 요청으로 Redis(128MB, noeviction)를 채울 수 있었고, 브라우저당 8개 제한은 쿠키 개수로 세서 쿠키를 보내지 않으면 우회됐습니다([계획 7.3](../stress-test-plan.md#73-redis가-가득-차는-공격)). 같은 키·같은 코덱으로 바꿉니다.

- **시작(앱 주소)**: 흐름 ID(32바이트 난수, 43자)를 만들고 두 JWE를 브라우저에 맡깁니다. Redis에는 쓰지 않습니다.
  - 앱 주소 흐름 쿠키 `__Host-gscode_flow_<흐름 ID>`(HttpOnly·Secure·SameSite=Lax·5분, 전과 같음): 흐름 ID·앱 호스트·돌아갈 경로(`typ` `gscode-app-flow`). 쿠키를 가진 브라우저만 완료할 수 있어 전의 검증값 쿠키 역할을 합니다.
  - 인증 주소로 넘기는 `state`(10분): 흐름 ID·앱 호스트(`typ` `gscode-app-state`). 포털 로그인 화면과 Entra 로그인 진행 쿠키를 지나며, 로그인 진행 쿠키에는 JWE를 통째로 넣지 않고 연 값(흐름 ID·호스트·만료)만 담아 쿠키를 작게 둡니다.
- **연결(인증 주소)**: state를 열어(위조·만료면 400, Redis를 읽지 않음) 중앙 로그인을 확인한 뒤에만 일회용 코드를 `auth:app-flow:<흐름 ID 해시>`에 둡니다(남은 수명 동안, 같은 흐름은 한 번만 연결, 409). 이 쓰기는 로그인한 사용자만 만들 수 있습니다.
- **완료(앱 주소)**: 흐름 쿠키를 열어 흐름 ID·호스트가 콜백과 같고, Redis의 코드·호스트가 맞을 때 Lua로 한 번만 소비합니다. 돌아갈 경로는 쿠키에서 읽습니다.
- **쿠키 크기**: 돌아갈 경로가 쿠키에 들어가므로 1,024자를 넘는 경로는 로그인 뒤 앱 첫 화면(`/`)으로 돌아갑니다. 브라우저당 진행 중인 앱 로그인은 지금처럼 8개이고, 흐름 쿠키 합계가 3KB를 넘어도 새 시작을 429로 거절해 앱 주소 요청 헤더가 8KB를 넘지 않게 합니다. 이 상한은 이제 서버 자원이 아니라 그 브라우저의 쿠키 크기만 지킵니다.
- 포털 로그인 화면(`/login?appState=`)은 appState를 64자리 16진수 대신 JWE 모양(다섯 부분, 1,024자 이하)으로 확인해 넘깁니다.
- 릴리스하는 순간 진행 중이던 앱 로그인(이전 형식의 흐름 쿠키·state)은 400이 되고, 앱 주소를 다시 열면 새로 시작합니다.
- 검증: `AppAccessIntegrationTests`(쿠키 없이 30번 시작해도 Redis 키 변화 없음, 로그인 확인 뒤에만 코드 1개, 흐름 쿠키 바꿔치기·다른 호스트·잘못된 코드·재사용·변조 state·만료 state 거절, 두 번 연결 409, 긴 경로는 `/`, 개수·크기 상한, 흐름 쿠키 속성), 기존 앱 로그인 테스트(두 탭 순서, iframe 왕복, 로그아웃 뒤 거절) 그대로 통과, 포털 `AuthView.spec.ts`.
