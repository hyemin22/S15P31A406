# 배포 플랫폼 Backend

GSCode 배포 플랫폼 API(프로젝트 등록, 배포 요청·승인, 이력)의 백엔드입니다.

- 스택: Kotlin 2.3, Spring Boot 4.1, Gradle Kotlin DSL, JDK 21
- 구성: Spring Web MVC, Data JPA, Validation, Actuator + Prometheus, springdoc-openapi
- 품질: ktlint (`./gradlew :deployment:ktlintCheck`, `build`에 포함)
- 빌드: 저장소 루트의 Gradle 멀티 프로젝트입니다. 명령은 저장소 루트에서 `:deployment:` 접두어로 실행합니다([ADR 0008](../../docs/wiki/02-architecture/adr/0008-backend-multi-project-shared-jwt.md)).
- 테스트: JUnit 5, Testcontainers(PostgreSQL 16). Docker가 필요합니다.

## 실행

```sh
./gradlew :deployment:bootRun   # 저장소 루트에서. compose.yaml의 PostgreSQL 16을 띄운 뒤 local 프로필로 앱 실행
```

- DB 컨테이너를 처음 만들 때 공통 스키마 원본 [`common/db/schema.sql`](../../common/db/schema.sql)과 `db/local-seed.sql`(개발용 회원·템플릿·데이터 소스)을 실행합니다.
- 스키마를 바꾼 뒤에는 `docker compose down -v`로 DB를 지우고 다시 실행하거나, 이미 만든 DB에 [DB 변경 이력](../../docs/wiki/02-architecture/db-changes/README.md)의 up SQL을 적용합니다. 이미 만든 DB에는 스키마 변경이 자동으로 반영되지 않습니다.
- Hibernate는 테이블을 만들지 않고 엔티티와 테이블이 맞는지만 검사합니다(`ddl-auto: validate`).

| 주소 | 내용 |
| --- | --- |
| `/actuator/health` | 헬스체크 |
| `/swagger-ui.html` | Swagger UI(bootRun에서만 켜짐). Authorize에 플랫폼 액세스 JWT를 넣으면 Bearer 헤더를 붙여 호출합니다 |

API 문서(`/swagger-ui.html`, `/v3/api-docs`)는 기본으로 꺼져 있고, `./gradlew :deployment:bootRun`으로 띄울 때만 빌드 스크립트가 `SPRINGDOC_APIDOCS_ENABLED=true`, `SPRINGDOC_SWAGGERUI_ENABLED=true`를 넣어 켭니다(S15P31A406-573). 이미지(`java -jar`)로 띄운 서버는 환경 변수로 켜지 않는 한 404입니다. 운영(EKS) 차트도 같은 환경 변수를 `false`로 한 번 더 넣습니다. API 문서는 bootRun으로 띄운 서버(http://localhost:8080/swagger-ui.html)에서 봅니다. 문서가 켜졌을 때만 문서 주소를 토큰 없이 열고, 꺼져 있으면 다른 주소처럼 토큰을 요구합니다. MCP 도구는 OpenAPI 문서가 아니라 컨트롤러 애너테이션으로 만들므로 영향이 없습니다.

## 운영 관리 내부 호출 인증

local 이외의 프로필에서 `/internal/**`는 인증 서버가 발급한 `OPS_DEPLOYMENT_INTERNAL` 서비스 JWT만 받습니다([ADR 0021](../../docs/wiki/02-architecture/adr/0021-app-monitoring-service-tokens.md)). 사용자·MCP·계측 JWT와 무인증 요청은 401(`ERR-COMMON-02`)입니다. 이 서비스 JWT로 일반 사용자·관리자 API나 MCP를 호출할 수 없습니다.

- `OPS_DEPLOYMENT_INTERNAL_TOKEN`: ops가 Bearer로 보내는 JWT와 같은 값. `gscode.internal-api.token`에 연결되며 비우면 내부 요청을 모두 거절합니다.
- `OPS_BASE_URL`, `DEPLOYMENT_OPS_INTERNAL_TOKEN`: 앱 로그(LOG-01)를 묻는 운영 관리 주소와 배포 플랫폼 → 운영 관리 내부 호출 JWT(`gscode.ops.*`, ADR 0036). 둘 중 하나라도 비우면 앱 로그는 ERR-LOG-03입니다.
- `AUTH_JWT_PUBLIC_KEY_LOCATION`, `AUTH_JWT_ISSUER`: 기존 인증 서버 공개키와 발급자. RSA 개인키는 공유하지 않습니다.
- 검증은 `InstrumentationJwt`를 사용해 서명·만료·용도 클레임과 현재 Secret 일치를 함께 검사합니다. 재발급·Secret 교체 후 검증자를 재시작하면 이전 JWT는 만료 전에도 거절합니다.
- 생성할 Secret 참조는 `gscode` 네임스페이스의 `gscode-ops-deployment-internal-v1` / `token`이며 ops와 배포 플랫폼에 같은 값을 주입합니다. 발급·주입·교체 절차는 [인증 서버 README](../../auth/README.md#앱-모니터링-서비스-토큰-173번)를 따릅니다.
- JWT 파일은 등록 도구로 SSM SecureString에 넣고, 플랫폼 차트의 `opsDeploymentInternal.enabled=true`로 ExternalSecret 생성과 환경변수 주입을 활성화합니다. 등록 전 기본값 false를 유지합니다. 차트는 자동 재시작이나 ops replicas 변경을 하지 않습니다.
- 각 내부 API와 ops 클라이언트는 기능 담당자가 연결합니다. PROJ-06 등 `/api/v1/**`를 서비스 JWT로 열지 않고 내부 호출 경로를 정합니다. 내부 경로는 외부 ALB·Gateway에 노출하지 않습니다.

local 프로필의 `X-Member-Id` 임시 인증은 유지합니다. 서비스 토큰 인증 검증은 local 이외의 프로필에서 진행합니다.

## GitLab 연동

프로젝트 등록(PROJ-04)·저장소 만들기(REPO-01)·삭제(PROJ-09)·이관(PROJ-10)·브랜치 조회(REPO-04)는 GitLab API를 부릅니다(ADR 0018). 설정은 환경 변수로 넣습니다.

| 환경 변수 | 내용 |
| --- | --- |
| `GITLAB_BASE_URL` | GitLab 주소 (예: `https://lab.ssafy.com`) |
| `GITLAB_TOKEN` | 템플릿 저장소 읽기와 Fork 권한이 있는 토큰(봇 계정 PAT 또는 그룹 토큰) |
| `GITLAB_FORK_NAMESPACE` | Fork한 앱 저장소를 만들 그룹 경로. 비우면 토큰 계정의 개인 네임스페이스 |

- 로컬에서는 `deployment/backend/.env`(커밋 금지)에 넣으면 앱이 읽습니다. **값이 있는 키만** 적습니다. `DB_URL=`처럼 빈 값을 적으면 기본값 대신 빈 값이 쓰입니다.
- 설정이 없으면 GitLab을 부르는 API는 ERR-COMMON-07(502)로 응답합니다. 나머지 API는 그대로 쓸 수 있습니다.
- 저장소 주소(`app.repo_url`)는 Base URL을 뺀 경로(`group/project`)로 저장합니다. 템플릿 주소(`template.repo_url`)는 전체 URL과 경로를 모두 씁니다.

## Jenkins 연동

플랫폼은 SSAFY EC2의 Jenkins(`infra/jenkins`)에서 개발 배포 파이프라인을 실행하고, 끝난 결과를 웹훅(HOOK-01)으로 받습니다. 배포 기록의 원본은 Jenkins 빌드 기록이며 DB에 배포 기록 테이블을 두지 않습니다([ADR 0010](../../docs/wiki/02-architecture/adr/0010-jenkins-build-record-dispatch-job.md)). 흐름과 Jenkins 쪽 설정은 [Jenkins README](../../infra/jenkins/README.md)에 있습니다.

- 실행: `DevDeploymentService.start(memberId, projectId, gitRef)`가 배포 ID(`{프로젝트 ID}-{UUID}`)를 만들고 입구 Job(`gscode-dispatch`)을 실행합니다. 입구 Job이 앱 Job(`apps/{도메인}-{프로젝트 ID}`)을 만들거나 갱신한 뒤 실행합니다. 소유자만 실행할 수 있고, 저장소가 연결되어 있어야 합니다. 개발 배포 요청 API(`POST /api/v1/projects/{projectId}/deployments/dev`, DEP-01)가 부르며, 실행 전에 `gitRef`가 GitLab에 있는지 확인하고 공개 심사 중이면 거절합니다(ERR-DEP-08).
- 진행 상황: `GET /api/v1/deployments/{deploymentId}/pipeline`(DEP-06)이 Jenkins 대기열 → 앱 Job → 입구 Job 순서로 배포를 찾습니다. 배포 상태는 `QUEUED`, `IN_PROGRESS`, `SUCCEEDED`, `FAILED`, `CANCELED`이고, 단계별 결과는 끝난 빌드의 첨부 파일(`pipeline-result.json`)에서 읽습니다. 실시간 스트림은 없습니다. 형식이 틀리거나 Jenkins에 없는 배포 ID는 ERR-DEP-01(404)입니다.
- 수신: `POST /api/v1/webhooks/jenkins`는 플랫폼 JWT 대신 `X-GSCode-Webhook-Token` 헤더로 인증합니다. 토큰이 없거나 다르면 본문을 읽기 전에 ERR-HOOK-01(401)로 응답합니다. 성공한 빌드의 이미지를 앱의 개발 배포 이미지(`app.develop_image_name`)로 기록하고, 플랫폼이 실행하지 않은 빌드의 알림은 로그만 남깁니다. 공개 심사 중이면 심사 대상이 바뀌지 않도록 이미지를 기록하지 않습니다.
- 설정이 없으면 Jenkins를 부르는 기능은 ERR-COMMON-07(502)로, 웹훅은 ERR-HOOK-01(401)로 응답합니다. 실행할 때 GitLab 주소(`GITLAB_BASE_URL`)로 Clone 주소를 만들므로 GitLab 주소도 필요합니다.

| 환경 변수 | 내용 |
| --- | --- |
| `JENKINS_BASE_URL` | Jenkins 주소 (예: `http://localhost:8090`) |
| `JENKINS_USERNAME` | Jenkins API 계정. 기본값 `gscode-platform` |
| `JENKINS_API_TOKEN` | 위 계정으로 Jenkins에서 발급한 API 토큰 |
| `JENKINS_DISPATCH_JOB` | 실행할 입구 Job 이름. 기본값 `gscode-dispatch` |
| `JENKINS_APP_FOLDER` | 앱 Job을 담는 폴더. 기본값 `apps` |
| `JENKINS_WEBHOOK_TOKEN` | 웹훅 시크릿 토큰. Jenkins의 `PLATFORM_WEBHOOK_TOKEN`과 같은 값. 썸네일 촬영 결과(HOOK-03)도 이 토큰으로 받습니다 |
| `JENKINS_THUMBNAIL_JOB` | 썸네일 촬영 Job. 기본값 `gscode-thumbnail` |
| `JENKINS_SECURITY_SCAN_JOB` | 공개 요청 보안 검사(Trivy) Job. 기본값 `gscode-security-scan`. 공개 요청(DEP-02)을 저장한 뒤와 「보안 검사 다시 하기」(APR-06)에서 실행하고, 결과는 HOOK-05로 `JENKINS_WEBHOOK_TOKEN`과 함께 받습니다([ADR 0047](../../docs/wiki/02-architecture/adr/0047-app-build-lint-trivy-and-publish-review-results.md)) |
| `THUMBNAIL_CAPTURE_KEY` | 썸네일 촬영 토큰의 HS256 비밀키(32바이트 이상, 인증 서버와 같은 값, [ADR 0029](../../docs/wiki/02-architecture/adr/0029-thumbnail-capture-token-playwright.md)). 비우면 확인용 배포 뒤 자동 촬영을 요청하지 않습니다 |

## 배포 정의 저장소와 Argo CD

성공한 빌드와 승인을 배포 정의 저장소([`gscode-deploy-manifests`](https://lab.ssafy.com/gscode/gscode-deploy-manifests))에 커밋하고, Argo CD가 클러스터에 반영합니다([ADR 0014](../../docs/wiki/02-architecture/adr/0014-gitops-deploy-repo-argocd.md)). 규칙은 `DeployManifestService`에 있습니다.

- 웹훅(HOOK-01): 개발 배포 이미지를 기록하는 잠금 안에서 `apps/{도메인}-{프로젝트 ID}/`에 `app.yaml`, `releases/{배포 ID}/values.yaml`을 쓰고 `routing.yaml`의 `dev`를 바꿉니다. 커밋에 실패하면 ERR-COMMON-07(502)로 응답하고 기록도 되돌리므로 Jenkins가 다시 보냅니다.
- 승인(APR-03): `routing.yaml`의 `prod`를 지금 `dev`의 release로 바꿉니다. 그 release가 심사한 이미지가 아니면 ERR-DEP-09(409), 커밋에 실패하면 승인을 되돌리고 ERR-COMMON-07(502)입니다.
- 두 경우 모두 `dev`·`prod`가 가리키지 않는 release는 같은 커밋에서 지우고, 바뀐 내용이 없으면 커밋하지 않습니다. 커밋한 뒤 Argo CD에 라우팅 Application을 다시 읽으라고 요청합니다.
- 진행 상황(DEP-06): Jenkins 빌드가 성공하면 마지막 `Deploy Dev` 단계를 Argo CD에서 읽습니다. release를 추가한 커밋 이후의 리비전으로 release·주소 Application이 모두 `Synced`·`Healthy`이면 성공, 그 리비전에서 release가 `Degraded`이거나 커밋 뒤 10분 안에 반영되지 않으면 실패입니다. 주소 Application은 첫 배포에서 release의 Service가 생기기 전까지 잠깐 `Degraded`이므로 시간 초과로만 실패로 봅니다.
- 저장소 주소가 없으면 커밋하지 않고, Argo CD 설정이 없으면 DEP-06은 Jenkins 결과만 봅니다. digest가 없는 이미지(더미 파이프라인의 `dummy/...`)는 배포 정의에 넣지 않습니다.
- 커밋은 `GITLAB_TOKEN`으로 하므로 그 계정에 배포 정의 저장소 쓰기 권한이 있어야 합니다.

| 환경 변수 | 내용 |
| --- | --- |
| `DEPLOY_REPO_URL` | 배포 정의 저장소 Clone 주소. 비우면 커밋하지 않음 |
| `DEPLOY_REPO_BRANCH` | 이 환경의 브랜치. 기본값 `master`(운영), 로컬은 `e2e/<사용자>` |
| `ARGOCD_BASE_URL` | Argo CD 주소 (로컬 `http://localhost:18085`) |
| `ARGOCD_TOKEN` | Application을 읽기만 하는 `gscode-platform` 계정 토큰. 로컬은 `infra/k8s/local/bootstrap.sh`가 발급 |
| `ARGOCD_WEBHOOK_TOKEN` | Argo CD Notifications가 반영 결과 웹훅(HOOK-04)에 담는 토큰. Argo CD의 `argocd-notifications-secret`과 같은 값. 비우면 확인용 배포를 빌드 성공으로 끝냄(반영 중 단계 없음). 로컬은 `bootstrap.sh`가 만듦 |

## 앱 환경 변수 (ENV-01~04)

현업자가 앱에 등록한 환경 변수·비밀정보를 저장하고, 배포 정의의 release에 이름과 버전만 적습니다. 앱 차트가 실행할 때 Secret으로 넣습니다([ADR 0034](../../docs/wiki/02-architecture/adr/0034-app-env-parameter-store-external-secrets.md), [API 명세](../../docs/wiki/02-architecture/api-spec.md#환경-변수비밀정보-구현-계약-env-0104-s15p31a406-115)). 코드는 `appenv` 패키지에 있습니다.

| 환경 변수 | 내용 |
| --- | --- |
| `APP_ENV_SSM_PREFIX` | 운영: Parameter Store 경로 접두어(`/gscode-apps/prod`, platform-apps 차트가 넣음). Pod Identity로 쓰고, 복호화 권한은 없음 |
| `APP_ENV_KUBE_CONTEXT` | 로컬 E2E: 값을 Secret `app-env`로 둘 Kubernetes 컨텍스트(`docker-desktop`). kubectl이 있어야 함 |
| `APP_ENV_KUBECTL` | 로컬 E2E: kubectl 실행 파일(기본 `kubectl`) |

둘 다 비우면 기능이 꺼지고 ENV API는 ERR-ENV-04(503)입니다. 값은 로그에 남기지 않습니다.

## 공개 배포 요청

현업자는 개발 환경에서 확인한 버전으로 공개 심사를 요청합니다(`POST /api/v1/projects/{projectId}/deployments/release`, DEP-02). 규칙은 [API 명세](../../docs/wiki/02-architecture/api-spec.md#배포-요청-구현-계약-s15p31a406-45)에 있습니다.

```sh
# local 프로필: 시드의 회원 1(현업자)이 프로젝트 1의 개발 배포 이미지로 공개 심사를 요청
curl -X POST -H "X-Member-Id: 1" -H "Content-Type: application/json" -d '{"imageName": "<프로젝트 상세의 developImageName>", "changeLog": "첫 공개", "dataSourceIds": [1]}' http://localhost:8080/api/v1/projects/1/deployments/release
```

- 앱마다 승인 대기 요청은 하나뿐이고(ERR-DEP-03), 지금 개발 환경에 떠 있는 이미지만 요청할 수 있습니다(ERR-DEP-09).
- 승인 대기 중에는 개발 배포를 할 수 없습니다(ERR-DEP-08).

## 배포 승인

승인자(`REVIEWER`)와 관리자(`ADMIN`)는 승인 대기 중인 공개 배포 요청을 승인(APR-03)하거나 보완 요청(APR-04)합니다. 반려(옛 APR-05)는 없앴고(S15P31A406-289), 지난 반려 기록(`REJECTED`)은 조회에만 나옵니다. 규칙은 [API 명세](../../docs/wiki/02-architecture/api-spec.md#승인보완-요청-구현-계약-s15p31a406-47)에 있습니다.

```sh
# local 프로필: 시드의 회원 2(승인자)로 공개 배포 요청 1에 보완 요청
curl -X POST -H "X-Member-Id: 2" -H "Content-Type: application/json" -d '{"reason": "사용 데이터 범위를 줄여 주세요."}' http://localhost:8080/api/v1/approvals/1/request-changes
```

- 요청 행을 잠근 뒤 상태를 확인하므로 같은 요청을 동시에 처리해도 판정은 하나만 남습니다.
- 승인하면 심사한 개발 pod를 운영 pod로 승격합니다([ADR 0011](../../docs/wiki/02-architecture/adr/0011-promote-dev-pod-on-approval.md)). 앱을 `OPERATING`으로 바꾸고 `deploy_image_name`을 기록한 뒤, 배포 정의 저장소에 공개 주소를 바꾸는 커밋을 합니다([배포 정의 저장소와 Argo CD](#배포-정의-저장소와-argo-cd)).

### 공개 승인 이미지 태그 (S15P31A406-445)

승인(앱 DB 공개 승인 전환은 전환을 마칠 때)이 커밋되면 승인한 ECR 산출물에 `release-{공개 요청 ID}` 태그를 하나 더 붙입니다([ADR 0014](../../docs/wiki/02-architecture/adr/0014-gitops-deploy-repo-argocd.md) 흐름 5). ECR 수명 주기 정책은 이 태그가 붙은 이미지를 지우지 않으므로, 확인용 배포가 30번을 넘어도 롤백(DEP-12·13)할 버전이 남습니다. 코드는 `releasetag` 패키지에 있습니다.

- 다시 빌드하지 않고 같은 manifest에 태그만 더합니다(`ecr:BatchGetImage` → `ecr:PutImage`, 배포 플랫폼 Pod Identity 역할). 같은 태그가 이미 있으면 성공으로 봅니다.
- 붙이지 못해도 승인은 그대로입니다. 경고 로그를 남기고, `RELEASE_IMAGE_TAG_RETRY_INTERVAL`마다 `RELEASE_IMAGE_TAG_RETRY_WINDOW` 안에 승인된 요청을 다시 확인해 빠진 태그를 붙입니다.
- ECR digest 참조가 아닌 산출물(로컬 E2E의 Harbor)은 건너뜁니다.
- 기능 전에 승인된 요청은 소급 적용 Job(`infra/k8s/eks/release-image-tags.sh`, 같은 코드)으로 붙입니다([운영 매뉴얼](../../docs/wiki/03-conventions/aws-infra-setup.md#10-12-공개-승인-이미지-태그-소급-적용-s15p31a406-445)).

| 환경 변수 | 내용 |
| --- | --- |
| `RELEASE_IMAGE_TAG_ENABLED` | 기본 `true`. `false`면 승인 때 태그를 붙이지 않고 재시도도 하지 않음 |
| `RELEASE_IMAGE_TAG_RETRY_INTERVAL` | 재시도 간격(기본 `1h`). `0s`면 재시도하지 않음 |
| `RELEASE_IMAGE_TAG_RETRY_WINDOW` | 재시도 범위(기본 `7d`). 이보다 먼저 승인된 요청은 소급 적용으로 붙임 |

## 인증

local이 아닌 프로필(test 포함)은 인증 서버가 발급한 플랫폼 JWT로 인증합니다(`Authorization: Bearer`).

- 헬스체크(`/actuator/health`), API 문서(`/swagger-ui.html`, `/v3/api-docs`. 문서를 켠 bootRun에서만)와 웹훅(`/api/v1/webhooks/**`, 시크릿 토큰으로 따로 인증)을 뺀 모든 요청에 토큰이 필요합니다. 없거나 잘못되면 ERR-COMMON-02(401)입니다.
- 서명·발급자·대상·만료·클레임은 공통 모듈(`common/auth-token`)로 확인합니다. Redis 세션은 확인하지 않고 앞단(ALB·Gateway)에도 세션 확인이 없어, 로그아웃·폐기된 세션의 액세스 토큰도 만료(최대 5분)까지 통과합니다([ADR 0008 「현재 상태」](../../docs/wiki/02-architecture/adr/0008-backend-multi-project-shared-jwt.md#현재-상태-2026-11-10)).
- 요청한 회원은 토큰의 `sub`(회원 ID)이고, 역할·세션 ID도 `JwtCurrentMemberProvider.currentPrincipal()`로 읽을 수 있습니다.
- 설정은 인증 서버와 같은 환경 변수로 넣습니다. 공개키 위치가 없으면 앱이 시작하지 않습니다.

| 환경 변수 | 내용 |
| --- | --- |
| `AUTH_JWT_ISSUER` | 인증 서버의 JWT 발급자(`iss`) |
| `AUTH_JWT_AUDIENCE` | 인증 서버의 JWT 대상(`aud`) |
| `AUTH_JWT_PUBLIC_KEY_LOCATION` | 인증 서버 서명키의 공개키(X.509 PEM) 위치. 예: `file:/etc/gscode/jwt-public.pem` |

### local 프로필의 임시 인증

Azure 연동 전이라 인증 서버에서 토큰을 받을 수 없으므로, local 프로필은 `X-Member-Id` 헤더의 값을 로그인한 회원 ID로 씁니다.

```sh
curl -H "X-Member-Id: 1" http://localhost:8080/api/v1/...
```

- 시드의 회원 ID 1은 현업자(`DEVELOPER`), 2는 승인자(`REVIEWER`)입니다.
- 누구나 다른 회원으로 행세할 수 있으므로 운영 환경에서 local 프로필을 켜지 않습니다.
- 통합 테스트는 실행할 때마다 만든 테스트용 RSA 키로 토큰을 만들어 인증합니다(`TestPlatformJwts`).

## 빌드·검사

```sh
./gradlew :deployment:build          # 컴파일 + ktlintCheck + 테스트
./gradlew :deployment:ktlintFormat   # Kotlin 포맷 자동 수정
```
