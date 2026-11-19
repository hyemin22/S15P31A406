# 플랫폼 앱 차트

인증·배포·운영 앱을 배포하는 차트입니다. 운영 반영은 배포 정의 저장소의 플랫폼 값과 Argo CD를 사용합니다([ADR 0023](../../../docs/wiki/02-architecture/adr/0023-platform-ci-gitlab-runner-gitops.md)). 비밀값을 values에 넣지 않습니다.

## Entra OIDC 설정

인증 프로토콜은 [ADR 0037](../../../docs/wiki/02-architecture/adr/0037-entra-oidc-login.md)의 OIDC를 사용합니다. 등록 정보는 개발용(`global.oidc.dev`, 기본 켜짐)과 회사(`global.oidc.corp`, 기본 꺼짐) 두 개입니다(S15P31A406-360).
`auth-env` ExternalSecret은 켠 등록 정보의 `<global.ssmPrefix>/auth/oidc/<dev|corp>/issuer-uri`, `client-id`, `client-secret`만 읽습니다. 값을 사람이 먼저 등록하고 켭니다. 값 없이 켜면 ExternalSecret 동기화가 실패합니다. 둘 다 끄면 렌더링을 거절합니다.
`global.oidc.dev.enabled`는 인증 서버의 `AUTH_OIDC_DEV_ENABLED`로도 들어가, 끄면 개발용 로그인 버튼과 시작·콜백 주소가 함께 닫힙니다. 클레임 이름은 등록 정보마다 `nameClaim`·`emailClaim`입니다. 회원 식별자는 `tid`·`oid`로 고정하며, nameClaim 값은 이름(사번)/부서로 파싱합니다. 별도 사번·부서 클레임 매핑은 사용하지 않습니다(DB 변경 0013).
콜백은 인증 호스트의 `/login/oauth2/code/entra-dev`, `/login/oauth2/code/entra-corp`이며 각 Entra 앱의 Web Redirect URI에 같은 주소를 등록합니다.
기존 SAML SSM 값을 새 키로 자동 변환하지 않습니다. 이 변경은 차트·Terraform 소스만 갱신하며 실제 인프라에는 적용하지 않습니다.

## 로컬 개발 출처 허용

로컬 프론트를 운영 백엔드에 붙여 볼 때 로컬 화면에서도 운영 로그인을 쓰도록, 인증 서버의 `AUTH_ALLOWED_ORIGINS`(CORS와 쿠키 API의 Origin 확인)에 `global.localDevOrigins`를 포털 · 운영 관리 출처 뒤에 붙입니다(S15P31A406-499). 기본값은 `https://local.gscode.co.kr:5173`(포털) · `:5174`(운영 관리)이고, 비우면 두 운영 출처만 받습니다. 인증 서버는 정확한 출처가 아니면 뜨지 않으므로, 경로 · http · 와일드카드가 섞이면 렌더링을 멈춥니다. 로그인 완료 주소(`AUTH_SUCCESS_URL`)와 Entra Redirect URI는 바꾸지 않습니다. 사용 방법은 [로컬 URL 컨벤션](../../../docs/wiki/03-conventions/local-domains.md#운영-백엔드에-로컬-프론트-붙이기)에 있습니다.

## 운영 관리 가짜 구현 허용

운영 관리 API에는 가짜 구현(배포 플랫폼 런타임 제어·담당 변경, 앱 백업, 공용 DB 앱 테이블 삭제)이 남아 있습니다. `FakeImplementationGuard`는 플랫폼 JWT를 검증하는 환경에서 `OPS_ALLOW_FAKES=true`가 없으면 기동을 막으므로, 차트는 `ops.allowFakes`(기본 true)를 ops 컨테이너의 `OPS_ALLOW_FAKES`로 넣고 `replicas.opsBackend: 1`로 띄웁니다(S15P31A406-269). 실제 구현 전까지 중지·보관·폐기와 담당 변경은 기록만 바뀝니다. 남은 가짜 목록은 [운영 인프라 매뉴얼 10-3](../../../docs/wiki/03-conventions/aws-infra-setup.md#10-3-배포와-argo-cd-토큰)에 있습니다. 가짜가 모두 실제 구현으로 바뀌면 false로 돌립니다.

## 운영 관리 DDL 실행 끔

앱은 운영 DB에서 DDL을 실행하지 않습니다([ADR 0026](../../../docs/wiki/02-architecture/adr/0026-shared-db-schema-source-and-versioned-changes.md)). 운영 관리 API는 더 이상 기동할 때 `schema.sql`을 실행하지 않지만, 실행하던 이전 이미지로 되돌려도 공유 테이블을 건드리지 않게 차트가 `SQL_INIT_MODE=never`를 넣습니다. 운영 관리 전용 테이블·함수는 [DB 변경 이력](../../../docs/wiki/02-architecture/db-changes/README.md)의 0002로 RDS에 적용했습니다(2026-10-27). 스키마가 다시 바뀌면 그 버전의 up SQL을 앱을 띄우기 전에 먼저 적용합니다.

```yaml
ops:
  allowFakes: true
```

## 설치기 다운로드 시간 제한

GUIDE-05 다운로드의 S3 최초 읽기·검증과 파일 전송이 Envoy 기본 15초에 잘리지 않도록, 포털 HTTPRoute의 `download-tickets`는 65초, `installer`와 기존 `download`는 600초를 사용합니다(S15P31A406-500). 일반 `/api`와 다른 서비스의 제한·인증 정책은 바꾸지 않습니다. 포털·백엔드와 이 HTTPRoute 차트를 함께 반영해야 합니다. 실제 Envoy 재현 명령과 운영 확인 범위는 [다운로드 검증](../../../docs/wiki/03-conventions/launcher-download.md#운영-경계-추가-검증)을 참고하세요.

## API 문서 끔

세 백엔드(인증·배포 플랫폼·운영 관리)에 `SPRINGDOC_APIDOCS_ENABLED=false`, `SPRINGDOC_SWAGGERUI_ENABLED=false`를 넣어 `/v3/api-docs`와 `/swagger-ui`를 끕니다(S15P31A406-324). 애플리케이션 기본값도 꺼짐이고 로컬 `bootRun`만 켜므로(S15P31A406-573), 이 값은 이미지 기본값이 바뀌어도 운영에서 문서가 새지 않게 하는 이중 안전장치입니다. 바깥에서는 Gateway 경로상으로도 닿지 않습니다. 배포 플랫폼의 MCP 도구는 OpenAPI 문서를 읽지 않으므로 영향이 없습니다.

## 백엔드 상태 확인

세 백엔드(인증·배포 플랫폼·운영 관리)의 프로브는 `_helpers.tpl`의 `platform-apps.backendProbes` 하나로 그립니다(S15P31A406-596).

| 프로브 | 경로 | 보는 것 | 주기 · 응답 제한 · 실패 횟수 |
| --- | --- | --- | --- |
| 시작(startup) | `/actuator/health` | 앱 + DB(+ 인증 서버는 Redis) | 5초 · 3초 · 36번(최대 3분) |
| 준비(readiness) | `/actuator/health/readiness` | 앱 상태(`readinessState`)만 | 10초 · 3초 · 3번 |
| 생존(liveness) | `/actuator/health/liveness` | 앱 상태(`livenessState`)만 | 20초 · 3초 · 3번 |

- 스트레스 테스트에서 auth가 초당 약 900~1,060건에 포화되자, DB·Redis까지 보는 `/actuator/health`가 응답 제한 1초를 넘겨 생존 확인 실패로 재시작했고 pod가 1개라 전면 503이 났습니다([계획 7.7](../../../docs/wiki/02-architecture/stress-test-plan.md#77-목표-3000명--챌린지-5000명-용량-설계)).
- 생존·준비 그룹 구성은 각 백엔드 설정(`management.endpoint.health.group.*`)에 있고, 그룹에 DB·Redis가 없는지 각 모듈 테스트가 확인합니다.
- 준비 확인에도 DB·Redis를 넣지 않습니다. pod가 1개라 준비 확인이 실패하면 느려지는 대신 전면 503이 되기 때문입니다. DB·Redis 연결은 처음 뜰 때 시작 확인이 봅니다.

## 모니터링·알림 비밀값

운영 관리와 인증 서버가 쓰는 서비스 토큰, Prometheus·Loki 접속 값, Teams·Outlook 웹훅은 Parameter Store `<global.ssmPrefix>/service-tokens/...`·`<global.ssmPrefix>/ops/...`에서 읽습니다(S15P31A406-271). `secrets.auth.*`·`secrets.ops.*`로 키마다 켭니다. 운영 SSM에 모두 등록해(2026-10-27) 차트 기본값은 모두 true입니다. 다른 환경에서 값을 등록하지 않았으면 그 키를 false로 넘깁니다. 경로 목록과 등록 방법은 [운영 인프라 매뉴얼 10-5](../../../docs/wiki/03-conventions/aws-infra-setup.md#10-5-모니터링알림-비밀값-켜기)에 있습니다.

```yaml
secrets:
  auth:
    healthCheckToken: true   # auth-env에 AUTH_APP_ACCESS_HEALTH_CHECK_TOKEN
  ops:
    healthCheckToken: true   # ops-env에 HEALTH_CHECK_TOKEN (같은 SSM 경로)
```

- 인증 서버 키는 기존 `auth-env`에 더합니다. 운영 관리 키는 하나라도 켜면 `ops-env` ExternalSecret을 만들고 `ops-backend`가 `envFrom`으로 읽습니다. 모두 끄면 `ops-env`도 `envFrom`도 없습니다.
- 켠 키의 SSM 값이 없으면 ExternalSecret이 실패해 pod가 뜨지 못합니다. 등록 → 켜기 → 릴리스 순서로 합니다.
- 키 이름과 환경 변수·SSM 경로의 짝은 `_helpers.tpl`의 `platform-apps.optionalEnvData`에 있습니다. 없는 키를 켜면 렌더링을 멈춥니다.

## ops 내부 호출 Secret

`opsDeploymentInternal.enabled`는 인증 서버가 발급한 `OPS_DEPLOYMENT_INTERNAL` JWT를 SSM에 등록한 뒤 운영 담당자가 활성화합니다. 운영 SSM에 등록해(2026-10-27) 차트 기본값은 true입니다. 발급·공개키 검증·등록 명령은 [인증 서버 README](../../../auth/README.md#ops-내부-호출-secret-생성)를 따릅니다.

```yaml
opsDeploymentInternal:
  enabled: true
  secretName: gscode-ops-deployment-internal-v1
```

활성화하면 ExternalSecret이 `<global.ssmPrefix>/service-tokens/ops-deployment-internal`을 읽어 `secretName`의 `token` 키를 만듭니다. ops와 배포 플랫폼의 컨테이너에는 같은 키를 `OPS_DEPLOYMENT_INTERNAL_TOKEN` 환경변수로 주입합니다. 인증 서버에는 이 토큰을 주입하지 않습니다. 차트는 ops replicas와 외부 경로를 바꾸지 않습니다.

SSM 값이 없거나 ExternalSecret 동기화가 실패하면 필수 Secret을 참조하는 Pod가 시작을 기다립니다. SSM 등록을 먼저 끝내고 활성화합니다. 실행 중인 프로세스는 Secret 변경만으로 환경변수를 다시 읽지 않으므로, 교체·재시작은 운영 담당자가 진행합니다. 자동 재발급·자동 재시작 설정은 없습니다.

## 배포 플랫폼 → 운영 관리 내부 호출 Secret

포털·MCP의 앱 로그(LOG-01)는 배포 플랫폼이 운영 관리 `/internal/v1/apps/**`(INT-06)에 묻습니다([ADR 0036](../../../docs/wiki/02-architecture/adr/0036-app-logs-via-ops-internal-api.md)). 위와 반대 방향이라 용도가 다른 JWT(`DEPLOYMENT_OPS_INTERNAL`)를 씁니다. 기본값은 false이고, 끄면 앱 로그는 ERR-LOG-03(503)입니다.

```yaml
deploymentOpsInternal:
  enabled: false
  secretName: gscode-deployment-ops-internal-v1
```

인증 서버로 `DEPLOYMENT_OPS_INTERNAL` JWT를 발급해 `<global.ssmPrefix>/service-tokens/deployment-ops-internal`에 등록한 뒤(`publish-ops-internal-token.mjs --purpose DEPLOYMENT_OPS_INTERNAL`) 켭니다. 켜면 ExternalSecret이 그 경로로 `secretName`의 `token` 키를 만들고, ops와 배포 플랫폼에 `DEPLOYMENT_OPS_INTERNAL_TOKEN`으로 넣습니다. 배포 플랫폼은 클러스터 안 주소(`OPS_BASE_URL=http://ops-backend:8080`)로 부르므로 HTTPRoute를 더하지 않습니다. 운영 관리 주소의 `/internal`은 지표 수집 대상 목록만 ops-backend로 가고 그 밖의 경로는 운영 관리 화면으로 가서, 이 내부 API는 바깥에서 닿지 않습니다.

## 인증 서버 여러 pod

Entra 로그인 진행 정보(PKCE 검증값·nonce)는 HttpSession이 아니라 암호화한 쿠키(JWE)에 있어, 로그인 시작과 콜백이 다른 pod로 가도 로그인이 이어집니다([ADR 0060](../../../docs/wiki/02-architecture/adr/0060-oidc-login-state-jwe-cookie.md), S15P31A406-599). 단, 모든 pod가 같은 암호화 키를 써야 합니다.

```yaml
secrets:
  auth:
    loginStateKey: true          # AUTH_LOGIN_STATE_KEY ← <global.ssmPrefix>/auth/login-state-key
    loginStatePreviousKey: false # 키를 바꿀 때만 이전 키(auth/login-state-previous-key)를 10분 이상 둠
replicas:
  auth: 3
```

- 기본값은 키를 읽지 않고(`loginStateKey: false`) `replicas.auth: 1`입니다. 키가 없으면 인증 서버가 pod마다 임시 키를 만들어, pod 1개에서는 지금처럼 동작합니다.
- `loginStateKey`가 꺼진 채 `replicas.auth`를 1보다 크게 두면 렌더링을 멈춥니다. 시작과 콜백이 다른 pod로 가면 로그인이 실패하기 때문입니다.
- `replicas.auth`가 2 이상이면 노드마다 나눠 두고(`topologySpreadConstraints`, `kubernetes.io/hostname`, `DoNotSchedule`) PodDisruptionBudget(`minAvailable` = pod 수 - 1, 3개면 2)을 만듭니다. pod 1개일 때 PDB를 두면 노드를 비우지 못하므로 만들지 않습니다.
- auth CPU 요청은 `resources.auth`(700m)입니다. 다른 백엔드는 `resources.backend`(100m) 그대로입니다. 노드가 모자라면 Cluster Autoscaler가 platform 노드를 늘립니다(목표 구성에서 +1대 예상, 월 약 28.6 USD).
- 켜는 순서는 **SSM 등록 → `loginStateKey`와 `replicas.auth`를 함께 켜기 → 릴리스**입니다. 명령은 [운영 인프라 매뉴얼 10-16](../../../docs/wiki/03-conventions/aws-infra-setup.md#10-16-인증-서버-여러-pod-켜기-s15p31a406-599)에 있습니다.

## 인증 서버 Redis 보호

인증 서버 Redis에는 로그인 세션과 앱·회원 권한 캐시가 있어, 다른 pod가 읽거나 바꾸면 권한을 올릴 수 있습니다(S15P31A406-547, 보안 점검 V4-EDGE-01). 차트는 두 겹으로 막습니다.

- **NetworkPolicy `redis`(항상 그림)**: Redis pod의 수신을 같은 Namespace의 `app.kubernetes.io/name: auth` pod에서 오는 TCP 6379로만 제한합니다. 다른 플랫폼 pod와 사용자 앱 Namespace는 닿지 않습니다. EKS에서는 VPC CNI의 네트워크 정책 기능(`enableNetworkPolicy`)이 켜져야 실제로 동작합니다. 플랫폼 Namespace 전체 default-deny는 아직 두지 않았습니다.
- **비밀번호 `redis.auth.enabled`(기본 true, 운영 SSM 값을 2026-11-10에 등록하고 켬)**: 켜면 ExternalSecret이 `<global.ssmPrefix>/auth/redis-password`를 읽어 `redis.auth.secretName`(기본 `redis-auth-v1`)의 `password` 키를 만듭니다. Redis는 `--requirepass $(REDIS_PASSWORD)`로 받고 준비 상태 검사의 `redis-cli`는 `REDISCLI_AUTH`로 같은 값을 쓰며, 인증 서버에만 `AUTH_REDIS_PASSWORD`로 넣습니다. 다른 백엔드와 `auth-env`에는 넣지 않습니다.

```yaml
redis:
  auth:
    enabled: true
    secretName: redis-auth-v1
```

- SSM 값 없이 켜면 ExternalSecret이 실패해 Redis와 인증 서버가 뜨지 못합니다. 등록 → 켜기 → 릴리스 순서로 합니다. 등록 방법은 [운영 인프라 매뉴얼 10-5](../../../docs/wiki/03-conventions/aws-infra-setup.md#10-5-모니터링알림-비밀값-켜기)에 있습니다.
- 켜거나 비밀번호를 바꾸면 Redis가 다시 떠서 로그인 세션·MCP 등록이 모두 사라집니다(전체 재로그인). 비밀번호를 바꿀 때는 SSM 값을 바꾸고 `secretName` 버전을 올려 Redis와 인증 서버가 함께 새 Secret으로 다시 뜨게 합니다.

## 챌린지 측정 구성

`values-challenge.yaml`은 챌린지 5,000명 측정 때만 기본 값 위에 더하는 파일입니다(S15P31A406-603). 운영 관리 백엔드 pod 2, Redis AOF(`redis.appendOnly`, `/data` emptyDir에 1초마다 기록)와 Redis 메모리 한도 384Mi만 바꿉니다. `infra/k8s/eks/challenge-mode.sh`가 Argo CD Application `gscode-platform-apps`의 valueFiles 끝에 더하거나 빼고, 켜고 끌 때 Redis가 다시 떠서 전원 로그아웃됩니다. 순서·비용은 [챌린지 측정 구성 켜고 끄기](../../../docs/wiki/03-conventions/challenge-capacity-runbook.md)에 있습니다.

```sh
helm template v infra/helm/platform-apps -f infra/helm/platform-apps/values-challenge.yaml ...   # 바뀌는 값 보기
```

## 거버넌스 RAG

배포 플랫폼의 공개 요청 보안 검사([ADR 0044](../../../docs/wiki/02-architecture/adr/0044-governance-rag-plan-review-local-embedding.md)·[0047](../../../docs/wiki/02-architecture/adr/0047-app-build-lint-trivy-and-publish-review-results.md)·[0048](../../../docs/wiki/02-architecture/adr/0048-governance-rag-openai-compatible-llm.md))는 기본값이 꺼짐입니다. 켜는 순서(DB 변경 0023·0025, SSM 등록, 노드 여유 확인)는 [운영 인프라 매뉴얼 10-14](../../../docs/wiki/03-conventions/aws-infra-setup.md#10-14-거버넌스-rag-켜기-s15p31a406-447)에 있습니다.

```yaml
secrets:
  deployment:
    ragLlmApiKey: true   # deployment-env에 RAG_LLM_API_KEY ← <global.ssmPrefix>/deployment/rag-llm-api-key
    ragLlmBaseUrl: true  # deployment-env에 RAG_LLM_BASE_URL ← <global.ssmPrefix>/deployment/rag-llm-base-url
    ragLlmModel: true    # deployment-env에 RAG_LLM_MODEL ← <global.ssmPrefix>/deployment/rag-llm-model
rag:
  enabled: true          # RAG_ENABLED
  llm:
    baseUrl: https://ollama.com/v1   # RAG_LLM_BASE_URL. secrets.deployment.ragLlmBaseUrl을 끌 때만 씀
    model: gemma4:31b                # RAG_LLM_MODEL. secrets.deployment.ragLlmModel을 끌 때만 씀. 비우면 넣지 않아 RAG를 켜도 공개 요청이 ERR-RAG-06으로 거절됨
```

- 판정 LLM key는 Secret `deployment-env`로 넣습니다. 주소·모델 이름도 `secrets.deployment.ragLlmBaseUrl`·`ragLlmModel`을 켜면 같은 Secret에서 읽어(운영 기본값, S15P31A406-572), 공급자를 바꿀 때 릴리스 없이 SSM 값을 고치고 Secret 동기화·배포 백엔드 재시작만 합니다. 이때 차트는 Deployment `env`에 그 값을 넣지 않습니다. `env`가 `envFrom`보다 앞서므로 넣으면 차트 값이 SSM 값을 가리기 때문입니다.
- 끄면 주소·모델 이름은 차트 값 `rag.llm.*`로 Deployment 환경 변수에 들어갑니다. key·주소·모델은 따로 켜므로 key 없이 주소만 바꿔 클러스터 안 LLM을 쓸 수도 있습니다.
- `rag.enabled`를 켜면 배포 백엔드에만 `JAVA_TOOL_OPTIONS=-Xmx<rag.heap>`(기본 768m)과 `rag.resources`(요청 1200Mi, 한도 1600Mi)를 씁니다. 임베딩 모델·토크나이저가 힙 밖에서 약 550MB를 쓰기 때문입니다(ADR 0044 결정 9). 다른 백엔드는 그대로 `-XX:MaxRAMPercentage=75`와 `resources.backend`를 씁니다.
- 켠 채 `rag.heap`을 비우거나, 주소를 차트 값으로 넣으면서(`ragLlmBaseUrl` 끔) `rag.llm.baseUrl`을 비우면 렌더링을 멈춥니다.

## 검증

Helm·Node 24가 있는 환경에서 저장소 루트에서 실행합니다. 클러스터·AWS에는 접근하지 않고 차트를 로컬 렌더링합니다. Helm 경로는 `HELM_BINARY`로 지정할 수 있습니다.

```sh
node --test infra/helm/platform-apps/tests/*.test.mjs
```

`optional-secrets.test.mjs`는 비밀값 키를 켜고 끌 때의 ExternalSecret data와 `envFrom`, `service-token.test.mjs`는 기본 비활성화, SSM 경로, 양쪽의 동일 Secret 참조, 인증 서버 제외, Secret 이름·환경별 prefix 변경을 검사합니다. `ops-backend.test.mjs`는 운영 관리 pod 수와 `OPS_ALLOW_FAKES`·`SQL_INIT_MODE`, `rules-bucket.test.mjs`는 두 백엔드의 규칙 버킷, `api-docs.test.mjs`는 세 백엔드의 API 문서 끔을 검사합니다. `app-db.test.mjs`는 배포 플랫폼의 앱 전용 DB 설정(`APP_DB_*`, bootstrap 값이 없으면 그리지 않음)을 검사합니다. `rag.test.mjs`는 거버넌스 RAG의 환경 변수(`RAG_*`)와 켰을 때만 바뀌는 배포 백엔드의 힙·메모리를 검사합니다. `redis-auth.test.mjs`는 Redis 비밀번호 인자·Secret 참조(Redis와 인증 서버만)와 인증 서버 pod만 받는 Redis NetworkPolicy를 검사합니다. `actuator-routes.test.mjs`는 세 플랫폼 주소의 `/actuator`를 정적 게이트웨이 404 안내로 보내는지와 세 백엔드의 프로브 경로(시작은 전체 상태, 준비·생존은 프로브 그룹)·응답 제한 3초를 검사합니다. 다른 테스트는 bootstrap 값 없이 그리도록 `appDb.enabled=false`로 렌더링합니다. `service-token-tools` CI 잡에서 발급·등록 도구 테스트와 함께 실행합니다.
