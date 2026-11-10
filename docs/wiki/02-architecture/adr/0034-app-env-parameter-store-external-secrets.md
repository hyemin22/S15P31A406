# 0034. 앱 환경 변수·비밀정보는 Parameter Store에 두고, 실행할 때 External Secrets로 Secret을 만들어 넣는다

- 상태: 제안
- 날짜: 2026-10-28
- 결정자: 정예준
- 관련: S15P31A406-115(환경 변수·비밀정보 관리, 기능 #115), API ENV-01~04, 화면 PRJ-03, [ADR 0011](0011-promote-dev-pod-on-approval.md), [ADR 0014](0014-gitops-deploy-repo-argocd.md), [ADR 0019](0019-mcp-tools-from-rest-api.md), [ADR 0023](0023-platform-ci-gitlab-runner-gitops.md), [ADR 0033](0033-two-stage-inactive-cleanup.md)

## 배경

- 현업자가 만든 백엔드가 있는 앱(`fullstack` 템플릿)은 외부 API 키, 외부 시스템 주소 같은 값이 필요합니다. 가드레일 G-01은 이런 값을 코드에 넣지 않고 환경 변수로 받게 하며, 값은 포털 「환경 변수·비밀정보」에 등록하라고 안내합니다. 그 기능이 아직 없습니다.
- 공개 승인은 확인용 pod의 이미지를 다시 빌드하지 않고 그대로 공개합니다(ADR 0011). **빌드 때 값을 넣으면**(GitLab CI/CD Variable → Jenkins) 이미지에 키가 남고, 확인용으로 만든 이미지가 그대로 공개되므로 값을 바꾸려면 다시 빌드·심사해야 합니다. 빌드 로그·이미지 레이어로 새어 나갈 길도 늘어납니다.
- 플랫폼 앱(인증·배포·운영)의 비밀값은 이미 SSM Parameter Store(SecureString) → External Secrets Operator(ESO) → Kubernetes Secret으로 넣습니다(ADR 0023, `infra/terraform/platform/secrets.tf`, ClusterSecretStore `gscode-parameter-store`). 그런데 이 저장소는 모든 Namespace가 쓸 수 있고 ESO 역할은 `/gscode/prod/*` 전체를 읽으므로, 앱 Namespace에 ExternalSecret이 생기면 플랫폼 비밀값까지 읽을 수 있습니다.
- 배포 정의 저장소(Git, ADR 0014)에는 값이 들어가면 안 됩니다. 저장소를 읽을 수 있는 사람 모두에게 보이고 이력에서 지울 수 없습니다.
- 로컬 E2E에는 Parameter Store와 ESO가 없습니다(Docker Desktop Kubernetes, local-e2e.md 3-1절).

사용자 결정(2026-10-28): 빌드 때 넣기는 쓰지 않는다. 값의 원본은 Parameter Store이고 플랫폼 비밀값과 같은 External Secrets 경로로 넣는다. 공개 앱의 값을 바꿔도 다시 심사하지 않는다.

## 검토한 선택지

1. **빌드 때 넣기(GitLab CI/CD Variable → Jenkins)**: 템플릿·파이프라인만 고치면 됩니다. 대신 이미지에 키가 남고, 값을 바꿀 때마다 다시 빌드·심사해야 하며, ADR 0011(확인한 이미지를 그대로 공개)과 맞지 않습니다.
2. **플랫폼 DB에 암호화해 두고 플랫폼이 Kubernetes Secret을 직접 만들기**: 플랫폼에 클러스터 쓰기 권한(Secret 생성)과 암호화 키 관리가 필요합니다. GitOps 밖에서 클러스터를 바꾸게 되고 스키마도 바뀝니다.
3. **Parameter Store + ESO(앱 전용 저장소·역할)**: 플랫폼은 Parameter Store에만 쓰고, 배포 정의에는 이름과 버전만 적습니다. 앱 차트가 ExternalSecret을 만들어 실행할 때 Secret으로 넣습니다. 플랫폼 비밀값과 같은 길이라 운영 지식이 하나이고, Standard 파라미터·`aws/ssm` 키는 무료입니다. 앱용 저장소와 IAM 역할을 따로 두어야 합니다.

## 결정

선택지 3을 채택합니다.

### 저장 위치와 경로

- 값은 **Parameter Store** `/gscode-apps/prod/<프로젝트 ID>/<이름>`에 둡니다(Terraform `local.app_env_prefix`). 비밀정보는 **SecureString**(기본 키 `aws/ssm`), 일반 값은 **String**입니다. 모두 Standard 파라미터입니다.
- **플랫폼 비밀값 경로(`/gscode/prod/*`) 아래에 두지 않고 접두어를 나눕니다**(사용자 결정, 2026-10-28). `/gscode/prod/*`는 플랫폼 비밀값을 읽는 기본 허용 범위입니다. 그 아래(`/gscode/prod/apps`)에 앱 값을 두고 플랫폼 역할에서 거부(Deny)로 막으면, 나중에 `/gscode/prod/*`를 읽는 역할을 새로 만들 때마다 같은 거부를 빠뜨리지 않아야 합니다. 빠뜨리면 그 역할이 현업자의 비밀정보를 읽습니다. 경로 자체를 나누면 `/gscode/prod/*`를 허용한 역할은 앱 값을 읽을 수 없고, 앱 값을 읽으려면 `/gscode-apps/prod/*`를 따로 허용해야 합니다. 플랫폼 정책에 앱 경로 거부를 둘 필요도 없습니다.
- 경로에 도메인이 아니라 **프로젝트 ID**를 씁니다. 도메인은 폐기 뒤 다른 앱이 다시 쓸 수 있지만 ID는 바뀌지 않습니다.
- **앱마다 한 묶음**이고 확인용·공개가 같은 값을 씁니다. 공개 승인은 확인한 pod를 그대로 올리는 것이므로(ADR 0011) 값을 나누면 심사한 상태와 공개 상태가 달라집니다. 환경별 값이 필요해지면 경로에 환경을 더하는 후속 결정으로 다룹니다.
- **DB 스키마는 바꾸지 않습니다.** 이름·비밀정보 여부·버전·수정 일시는 Parameter Store의 파라미터 메타데이터(Type, Version, LastModifiedDate)로 충분합니다.
- 배포 플랫폼은 `AppEnvStore` 인터페이스로 저장소를 다룹니다. 운영은 `SsmAppEnvStore`(`APP_ENV_SSM_PREFIX`), 로컬 E2E는 `KubectlAppEnvStore`(아래), 테스트는 가짜입니다. 둘 다 설정하지 않으면 기능이 꺼지고 ENV API는 ERR-ENV-04입니다.

### 이름·개수·길이

- 이름은 `^[A-Z][A-Z0-9_]{0,63}$`입니다. 셸, Spring Boot(완화된 바인딩), Kubernetes가 모두 그대로 읽습니다.
- 플랫폼·차트·런타임이 쓰는 이름은 받지 않습니다. 접두어 `GSCODE_`(플랫폼 예약), `AWS_`(Pod Identity 자격 증명), `KUBERNETES_`(서비스 주소), `SPRING_`·`JAVA_`(실행 설정 우회), `LOGGING_`(차트가 넣는 `LOGGING_STRUCTURED_FORMAT_CONSOLE`, G-11), `SERVER_`·`MANAGEMENT_`(템플릿이 고정한 포트 8080과 상태 확인·지표 주소, G-06), `LD_`(동적 링커 설정), 이름 `PATH`·`HOME`·`HOSTNAME`·`PORT`·`DB_HOST`·`DB_USER`(앱 전용 DB 논의 S15P31A406-288에서 플랫폼이 넣을 수 있음)와 `JDK_JAVA_OPTIONS`·`CATALINA_OPTS`·`NODE_OPTIONS`(접두어로 막히지 않지만 런타임이 실행 옵션으로 읽음, S15P31A406-555)입니다. 규칙은 `AppEnvRules` 한 곳(포털은 `src/lib/appEnvRules.ts`)에 둡니다.
- 앱마다 **50개**, 값 하나는 **1~4096 UTF-8 바이트**입니다(Standard 파라미터 값 한도 4KB). 50개 × 4KB여도 Secret 한도(1MiB)와 컨테이너 환경 크기에 넉넉합니다. 계정의 Standard 파라미터 한도(10,000개)에서 앱 200개분입니다.

### 권한

- 조회(ENV-01)는 담당 현업자와 **관리자**(값은 똑같이 가림), 쓰기(ENV-02~04)는 **담당 현업자만**입니다. 관리자는 운영 지원을 위해 어떤 이름이 등록됐는지 볼 수 있지만, 앱 동작을 바꾸는 값은 담당자 몰래 바꾸지 않습니다. 담당자가 없거나 사고 대응이 필요하면 운영 관리의 담당 변경(OPS-12) 뒤 새 담당자가 고칩니다.
- 쓰기는 앱 행을 잠가 차례로 합니다. 순서는 저장소 쓰기 → 배포 정의 커밋 → 지운 이름 정리입니다. 커밋이 실패해도(502) 지금 떠 있는 release가 읽을 값이 남아 있고, 같은 요청을 다시 보내면 같은 결과가 됩니다.

### 마스킹과 로그·감사

- 비밀정보 값은 **쓰기 전용**입니다. 응답에서 `value`는 항상 `null`이고, 플랫폼은 목록을 `WithDecryption=false`로 읽습니다. 플랫폼 역할에 `kms:Decrypt`를 주지 않으므로 플랫폼도 저장한 비밀정보를 다시 읽을 수 없습니다. 값을 잊으면 새 값을 넣습니다.
- 값은 **어떤 로그·오류 메시지·배포 정의·커밋 메시지에도 남기지 않습니다.** 요청 DTO의 `toString`은 값을 가리고, 검증 오류의 이유에도 값을 넣지 않습니다. AWS 오류 메시지는 요청 값을 담을 수 있어 예외 종류와 오류 코드만 남깁니다. kubectl에는 값을 명령 인자가 아니라 표준 입력으로 넘깁니다.
- 감사 기록은 서버 로그(`앱 환경 변수를 바꿨습니다. projectId memberId upserted deleted version restarted`, 이름만)와 배포 정의 커밋 이력(버전), CloudTrail(Parameter Store 호출, SecureString 값은 가려짐)입니다. DB 감사 테이블은 두지 않습니다.

### 주입과 적용 시점

- 배포 플랫폼은 release `values.yaml`에 **이름(`envKeys`, 쉼표로 이음)과 버전(`envVersion`)**만 적습니다. 버전은 `v`와 이름·비밀정보 여부·Parameter Store Version의 SHA-256 앞 12자입니다. 값에서 만들지 않으므로 약한 값도 Git에서 추측할 수 없고, `v`를 붙여 YAML이 숫자로 읽지 않게 합니다.
- 새 확인용 배포(HOOK-01)는 그때의 이름·버전을 새 release에 적고, 값을 바꾸면 **지금 떠 있는 확인용·공개 release**(routing의 dev·prod)에 새 버전을 커밋 하나로 적습니다. 승격·실행 정지는 이 항목을 그대로 둡니다.
- 앱 차트(gscode-deploy-manifests `charts/gscode-app`)는 release마다 ExternalSecret **`<release>-env-<envVersion>`**을 만들고, 같은 이름의 Secret을 컨테이너가 `envFrom`으로 읽습니다. pod 템플릿에는 주석 `gscode.co.kr/env-version`을 둡니다.
- **ESO 동기화와 pod 재시작 순서**: 버전마다 Secret 이름이 다르므로 새 pod는 새 Secret이 생길 때까지 시작하지 않습니다(`envFrom`의 Secret이 없으면 kubelet이 기다림). ESO는 새 ExternalSecret을 만들자마자 읽으므로 force-sync 주석이 필요 없고, 이전 값으로 뜰 틈이 없습니다. 이전 ExternalSecret·Secret은 Argo CD가 지웁니다(Secret은 소유자 참조로 함께 지워짐). 같은 이름의 Secret을 갱신하고 force-sync로 다시 읽게 하는 방식은 pod가 먼저 떠서 이전 값을 읽을 수 있어 쓰지 않습니다.
- ExternalSecret이 값을 못 읽으면(파라미터 없음) Argo CD가 release를 Degraded로 보고, 확인용 배포는 DEP-06에서 실패로 보입니다.
- 값을 바꿔도 **다시 심사하지 않습니다**(사용자 결정). 심사 대상은 코드(이미지)이고, 값은 담당자가 책임지는 운영 설정입니다. 비밀정보 값은 승인자도 볼 수 없으므로 심사할 수도 없습니다.
- **정적 앱**(`STATIC_WEBSITE`, `frontend` 템플릿)은 pod가 없어 지원하지 않습니다. API는 ERR-ENV-01이고 포털은 안내만 보여 줍니다. 백엔드 없는 컨테이너 앱(`FE_ONLY`)은 Nginx 컨테이너에 같은 방식으로 들어갑니다.

### AI 도구(MCP)

- 비밀정보 값은 AI 대화(프롬프트·도구 입력·대화 기록)를 지나가면 안 됩니다. 그래서 **비밀정보를 받는 ENV-02(PATCH)는 `@McpExcluded`**로 포털 전용으로 두고, MCP에는 따로 만든 API만 엽니다(ADR 0019의 「API를 고치면 도구도 함께」를 지키려고 같은 API에 MCP 분기를 두지 않음).
  - `get_env_variables`(ENV-01, 조회, 비밀정보는 `null`)
  - `set_env_variable`(ENV-03 `PUT .../env/{key}`, **일반 값만**. 입력에 비밀정보 여부가 없음)
  - `delete_env_variable`(ENV-04, 되살릴 수 없으므로 `destructive`)
- `set_env_variable`은 이름에 `PASSWORD`·`PASSWD`·`SECRET`·`TOKEN`·`API_KEY`·`APIKEY`·`PRIVATE_KEY`·`CREDENTIAL`·`ACCESS_KEY`가 들어 있거나 이미 비밀정보인 이름이면 ERR-ENV-03으로 거절합니다(비밀정보를 일반 값으로 덮어써 대화로 새는 것을 막음). 도구 설명과 배포 스킬은 AI가 값을 묻지 않고, 코드를 환경 변수로 읽게 고친 뒤 사용자가 포털에서 비밀정보로 등록하게 안내합니다. 이름 검사는 보조 수단이며 사용자가 대화에 붙여 넣은 값을 막지는 못합니다.

### 앱 삭제·폐기

- 실행 자원을 지우는 `AppResourceService`(프로젝트 삭제 PROJ-09, 이관 PROJ-10의 이전 앱, 실행 자원 제거 INT-04 = ADR 0033 폐기)가 배포 정의를 지운 뒤 그 앱의 파라미터를 모두 지웁니다. 중지(STOPPED)는 지우지 않습니다(재시작하면 그대로 씀).
- **이관한 새 앱은 값을 옮기지 않습니다.** 새 프로젝트 ID로 경로가 바뀌고, 플랫폼은 비밀정보를 읽을 수 없기 때문입니다. 이관 뒤 담당자가 다시 등록합니다.

### IAM 범위

- **배포 플랫폼**(서비스 계정 `gscode-platform`, Terraform `module.s3_pod_identity["guides"]`): `/gscode-apps/prod/*`에 `ssm:PutParameter`·`DeleteParameter(s)`·`GetParameter`·`GetParametersByPath`, `aws/ssm` 암호화는 SSM을 거친 요청만(`kms:Encrypt`·`GenerateDataKey`, `kms:ViaService`). `kms:Decrypt`는 없습니다.
- **플랫폼 비밀값 저장소** `gscode-parameter-store`: ClusterSecretStore에 `conditions.namespaces: [gscode, argocd, logging, monitoring]`를 걸어 앱 Namespace가 쓸 수 없게 합니다. ESO 컨트롤러 역할은 `/gscode/prod/*`만 읽으므로 경로가 다른 앱 값은 읽지 못합니다(역할은 바꾸지 않음).
- **앱 저장소** `gscode-app-parameter-store`: `conditions.namespaceRegexes: ['^app-[1-9][0-9]*$']`로 앱 Namespace만 쓰고, ESO 컨트롤러가 **앱 전용 역할**(`gscode-app-env-reader`, `/gscode-apps/prod/*` 읽기와 SSM을 거친 복호화만)을 맡아(AssumeRole) 읽습니다. 그래서 앱 Namespace의 ExternalSecret은 플랫폼 비밀값을 읽을 수 없습니다.
- 앱끼리의 경로 분리는 앱 차트가 Namespace(`app-<프로젝트 ID>`)에서 ID를 꺼내 경로를 만드는 데 기댑니다. 앱 Namespace에 ExternalSecret을 만들 수 있는 것은 Argo CD(배포 정의 저장소)뿐이고, 앱 pod는 서비스 계정 토큰이 없습니다(`automountServiceAccountToken: false`). 더 엄격하게 하려면 앱마다 SecretStore와 세션 태그(`aws:PrincipalTag`)로 나누는 방법이 있으나, 역할 ARN을 앱 정의마다 넘겨야 해서 지금은 하지 않습니다.

### 로컬 E2E

- 로컬에 Parameter Store·ESO를 더하지 않습니다(LocalStack·ESO 설치는 E2E 준비를 무겁게 함). 배포 플랫폼의 `KubectlAppEnvStore`가 값을 Docker Desktop Kubernetes의 앱 Namespace에 **Secret `app-env`**로 바로 씁니다(`APP_ENV_KUBE_CONTEXT=docker-desktop`). 비밀정보 여부·버전·수정 일시는 Secret 주석(JSON)에 둡니다. 첫 확인용 배포 전이면 Namespace를 Argo CD와 같은 라벨로 함께 만듭니다.
- 로컬 루트 Application은 `env.appEnv`를 비워 둡니다. 앱 차트는 ExternalSecret 없이 `app-env`를 `envFrom`(없어도 뜨게 `optional`)으로 읽고, 버전 주석으로 다시 뜹니다. 값을 커밋 전에 쓰므로 순서는 운영과 같습니다.
- 로컬 저장소 설정은 로컬 클러스터 컨텍스트에만 씁니다. 운영 클러스터 컨텍스트를 넣지 않습니다.

## 영향

- 배포 플랫폼: `appenv` 패키지(ENV-01~04, 저장소 3종), 오류 코드 ERR-ENV-01~04, `DeployManifestService`의 환경 변수 반영, `AppResourceService`의 정리, AWS SDK `ssm` 의존성(기존 `s3`와 같은 SDK). 설정 `APP_ENV_SSM_PREFIX`(운영 `/gscode-apps/prod`, platform-apps 차트 `global.appEnvSsmPrefix`), `APP_ENV_KUBE_CONTEXT`(로컬).
- 배포 포털: 앱 상세(PRJ-03)의 「환경 변수」 영역.
- 배포 정의 저장소: 앱 차트 ExternalSecret·`envFrom`, Argo CD 차트의 `env.appEnv`, 앱 프로젝트의 ExternalSecret 허용.
- 인프라(사람이 적용): Terraform(`secrets.tf`의 앱 역할, 배포 플랫폼 정책, 출력 `app_env_prefix`·`app_env_reader_role_arn`) → `infra/k8s/eks/bootstrap.sh` 재실행(ClusterSecretStore 두 개, 루트 Application `env.appEnv`, platform-apps 파라미터 `global.appEnvSsmPrefix`) → 배포 정의 저장소 차트 병합 → 플랫폼 MR 병합(배포 백엔드·platform-apps). 순서를 바꾸면 앱 Namespace의 ExternalSecret이 저장소를 찾지 못해 release가 Degraded가 됩니다.
- 플랫폼 비밀값의 ExternalSecret을 새 Namespace에 두려면 `gscode-parameter-store`의 `conditions`에 그 Namespace를 더해야 합니다.
- 가드레일: 배포 스킬과 템플릿 README가 「코드에 키를 쓰지 말고 환경 변수로 받고, 비밀정보는 포털에서 등록」을 새 도구와 함께 안내합니다.
