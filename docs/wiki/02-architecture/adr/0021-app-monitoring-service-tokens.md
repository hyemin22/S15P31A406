# 0021. 계측·내부 호출은 인증 서버가 발급한 전용 JWT로 인증한다

- 상태: 제안 (계측 JWT 전환 합의 반영, 만료·클레임·발급 계약 검토)
- 날짜: 2026-10-22
- 관련: S15P31A406-173, S15P31A406-146, S15P31A406-159, ADR 0016, 기능 명세 미결 15

## 배경

앱 URL 인증이 운영 관리 헬스체크와 Prometheus 수집을 차단합니다. 인증 없는 actuator 개방 대신 앱 주소에 서비스 토큰을 제출하기로 했으며, 추가 협의에 따라 고정 난수 비밀값 제안을 **인증 서버가 발급한 전용 JWT**로 변경합니다. 운영 관리·Prometheus는 Secret 파일을 그대로 Bearer로 사용하므로 장기 만료와 수동 교체를 기본으로 합니다. 운영 관리가 배포 플랫폼의 내부 API를 호출할 때도 같은 발급·검증 방식을 사용하며, 계측과 내부 호출의 용도·대상·권한은 분리합니다.

## 검토한 선택지

1. 고정 난수 비밀값: Secret 운영은 단순하지만 서명·발급자·대상·용도를 토큰 자체로 검증할 수 없어 채택하지 않습니다.
2. 단기 JWT와 자동 갱신: 노출 기간이 짧지만 호출자 인증과 갱신 클라이언트가 추가로 필요합니다.
3. 장기 계측 JWT와 Secret 교체: 공통 서명·클레임 검증을 사용하고 기존 파일 기반 호출을 유지할 수 있어 선택합니다.

## 결정

- 기존 인증 서버 RSA 키로 RS256 서명합니다. `iss=AUTH_JWT_ISSUER`, `token_use=instrumentation`, `iat`, `exp`, 무작위 UUID `jti`를 사용합니다. 사용자 역할·로그인 세션은 넣지 않습니다.
- 기본 유효기간은 90일입니다. `AUTH_INSTRUMENTATION_TOKEN_TTL`로 1초 이상 365일 이하에서 바꿀 수 있으며 무기한 발급은 금지합니다. 자동 갱신·refresh는 제공하지 않고 만료 전에 재발급·Secret 교체합니다.
- JWT 하나에는 아래 용도 하나만 부여합니다. aud·scope·sub 모두 정확히 일치해야 합니다.

| purpose | aud | scope | sub | 허용 요청 |
| --- | --- | --- | --- | --- |
| HEALTH_CHECK | `gscode-app-access` | `app:health:read` | `ops-health-check` | 앱 GET /actuator/health |
| PROMETHEUS | `gscode-app-access` | `app:metrics:read` | `prometheus-scrape` | 앱 GET /actuator/prometheus |
| METRICS_TARGETS | `gscode-ops-metrics` | `metrics:targets:read` | `prometheus-discovery` | 운영 관리 GET /internal/v1/metrics/targets |
| OPS_DEPLOYMENT_INTERNAL | `gscode-deployment-internal` | `deployment:internal` | `ops-backend` | 배포 플랫폼 /internal/** (운영 관리 백엔드 전용) |

- 내부 호출도 기존 공통 검증 계약을 사용하므로 `token_use=instrumentation`을 유지합니다. `scope`는 정확히 `deployment:internal` 하나이며 사용자 역할을 부여하지 않습니다. 배포 플랫폼은 local 이외의 프로필에서 `/internal/**`에 별도 보안 체인을 먼저 적용해, 이 용도의 현재 Secret과 일치하는 JWT만 받습니다. 사용자·MCP·계측 JWT는 내부 API에서 거절하고, 내부 호출 JWT는 일반 사용자·관리자 API와 MCP에서 거절합니다. 토큰이 비어 있거나 유효하지 않으면 401(`ERR-COMMON-02`)이며 로그인으로 이동시키지 않습니다. GET뿐 아니라 내부 API가 정의한 변경 메서드와 쿼리도 사용할 수 있습니다.

- 공통 모듈 `InstrumentationJwt`는 RS256·iss·exp·iat·nbf·jti·단일 aud·scope·sub·token_use를 검증합니다. 시계 오차는 허용하지 않으며 최대 유효기간도 검증합니다. 사용자 JWT 디코더는 계측 JWT를 거절합니다.
- 현재 Secret의 JWT와 SHA-256 고정 길이 해시를 상수 시간 비교한 뒤 JWT도 검증합니다. Secret 교체·검증자 재시작 이후 이전 JWT는 만료 전에도 차단됩니다. 서명 확인만으로 현재 토큰 검사를 생략하지 않습니다.
- 인증 서버의 `POST /api/v1/auth/service-tokens`는 유효한 ADMIN 플랫폼 액세스 JWT만 받습니다. 본문은 purpose만 받고 201로 토큰·용도·만료를 반환합니다. 무인증·계측 JWT는 401, 다른 역할은 403입니다. 발급 응답은 no-store이며 로그에 수집하지 않습니다.
- 발급 도구는 관리자 자격 증명을 파일에서 읽고, HTTPS API의 발급·응답 검증이 끝난 뒤에만 JWT를 개행 없이 파일에 저장합니다. 실패는 종료 코드 1이고 기존 파일은 덮어쓰지 않으며 토큰을 화면·명령 인자에 출력하지 않습니다.
- 인증 담당이 용도별 Secret을 생성·교체하고 담당자에게 참조 정보만 공유합니다. 기본 네임스페이스는 `gscode-platform`, Secret은 `gscode-app-access-health-v1`, `gscode-app-access-prometheus-v1`, `gscode-metrics-targets-v1`이며 키는 모두 `token`입니다.
- 인증 서버와 운영 관리에는 같은 헬스체크 Secret을, 인증 서버와 Prometheus 수집에는 같은 수집 Secret을, 운영 관리 목록 API와 Prometheus 서비스 탐색에는 같은 목록 Secret을 주입합니다. 사용자 앱에는 토큰을 주입하지 않습니다.
- 내부 호출은 `gscode-ops-deployment-internal-v1` Secret의 `token` 키를 운영 관리(호출)와 배포 플랫폼(검증)에 같은 값으로 주입합니다. 배포 플랫폼 설정은 `OPS_DEPLOYMENT_INTERNAL_TOKEN`(`gscode.internal-api.token`)이며 ops 클라이언트에서도 같은 환경 변수로 읽도록 연결합니다. EKS 플랫폼 앱 네임스페이스는 `gscode`입니다(ADR 0023). 담당자에게 네임스페이스·Secret 이름·키만 공유하며, 인증 서버의 RSA 개인키는 공유하지 않습니다. 이 참조는 생성할 Secret의 계약이며 실제 생성·주입은 사람의 확인 후 수행합니다.
- 내부 호출 JWT는 발급 파일과 공개키를 사용하는 `auth/scripts/publish-ops-internal-token.mjs`로 서명·클레임·만료와 예상 AWS 계정을 확인한 뒤 SSM SecureString `<global.ssmPrefix>/service-tokens/ops-deployment-internal`에 등록합니다. 기본 prefix는 `/gscode/prod`이며, 기존 값 교체는 `--replace`를 명시해야 합니다. 플랫폼 차트의 `opsDeploymentInternal.enabled=true`가 ExternalSecret을 생성하고 양쪽 Deployment에 같은 Secret 키를 주입합니다. 기본값은 false이고 ops replicas는 유지합니다. 토큰을 Terraform state·프로세스 인자·로그에 남기지 않습니다. 실제 등록과 GitOps 활성화·Pod 교체는 운영 담당자가 확인 후 진행하며 자동 갱신·재시작은 추가하지 않습니다.
- 앱 주소 검증은 개발·공개 주소 모두 기존 배포·상태 확인을 먼저 수행합니다. 로그인 쿠키가 없는 GET의 정확한 두 경로·쿼리 없음만 허용하며, JWT 용도 교차 사용·다른 경로·메서드는 401입니다. 미등록·미배포·중지 앱은 404, 저장소 장애는 503입니다. Bearer 실패를 SSO로 이동시키지 않습니다.
- 앱으로 전달할 때 Authorization·GSCode 인증 쿠키를 정리하고 회원 ID는 빈 값으로 덮어씁니다.

## 영향과 후속 작업

- DB 저장·스키마 변경은 없습니다. 기존 JWT 서명 키와 라이브러리를 사용합니다. RSA 키를 바꾸면 네 용도 JWT도 모두 재발급·Secret 교체해야 합니다.
- 현재 토큰 하나만 받으므로 교체 중 검증자·호출자 적용 시점 차이로 401이 발생할 수 있습니다. 검사·수집·알림 일시 중지와 재개를 조율하고 유출된 JWT로 롤백하지 않습니다.
- 목록 API와 헬스체크 헤더, Prometheus job·http_sd_configs의 Secret 연결은 운영·수집 담당자가 구현합니다. 공통 검증 코드가 만료를 검사하므로 운영 관리에 별도 만료 시간 비교는 필요하지 않습니다.
- ops의 실제 내부 API 클라이언트와 배포 플랫폼의 담당 변경·런타임 제어·배포 정보 API는 각 기능 작업에서 연결합니다. PROJ-06 등 기존 `/api/v1/**` 경로에는 이 JWT로 접근할 수 없으므로 내부 호출 경로를 별도로 정해야 합니다. `/internal/**`은 외부 ALB·Gateway 경로로 노출하지 않습니다. local 프로필의 임시 인증 예외는 유지하므로 실제 서비스 토큰 인증 검증에는 local 이외의 프로필을 사용합니다.
- Secret 생성·공유 인프라 적용은 사람이 확인한 뒤 수행합니다. 클러스터 밖 Prometheus의 Secret 파일 연동은 수집 설정 작업에서 정합니다.
- 운영 EKS(S15P31A406-271): 계측 JWT도 SSM SecureString `<global.ssmPrefix>/service-tokens/health-check`·`prometheus`·`metrics-targets`에 등록하고, 플랫폼 차트 `secrets.auth.*`·`secrets.ops.*`로 키마다 켜서 인증 서버 `auth-env`·운영 관리 `ops-env` Secret의 키로 주입합니다. 검증자와 호출자가 같은 경로를 읽으므로 위 용도별 Secret 이름은 EKS에서 따로 만들지 않습니다. Prometheus 서버는 SSM에 등록한 것과 같은 발급 파일을 서버 파일로 씁니다.
- 배포 플랫폼 → 운영 관리 방향(앱 로그, S15P31A406-337)은 다섯 번째 용도 `DEPLOYMENT_OPS_INTERNAL`(aud `gscode-ops-internal`, scope `ops:internal`, sub `deployment-backend`)로 나눕니다([ADR 0036](0036-app-logs-via-ops-internal-api.md)). 운영 관리는 `/internal/v1/apps/**`에서만 이 토큰을 받습니다.
- 여러 파드의 누적 지표 혼합, 개발·공개 주소의 동일 파드 중복 집계는 JWT 도입으로 해결되지 않습니다.

발급 명령·Secret 참조·운영 관리 검증 연결과 교체 절차는 [인증 서버 README](../../../../auth/README.md#앱-모니터링-서비스-토큰-173번)에 있습니다.
