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

- DB 컨테이너를 처음 만들 때 `src/main/resources/db/schema.sql`(스키마)과 `db/local-seed.sql`(개발용 회원·템플릿·데이터 소스)을 실행합니다.
- 스키마를 바꾼 뒤에는 `docker compose down -v`로 DB를 지우고 다시 실행합니다. 이미 만든 DB에는 스키마 변경이 자동으로 반영되지 않습니다.
- Hibernate는 테이블을 만들지 않고 엔티티와 테이블이 맞는지만 검사합니다(`ddl-auto: validate`).

| 주소 | 내용 |
| --- | --- |
| `/actuator/health` | 헬스체크 |
| `/actuator/prometheus` | Prometheus 메트릭 |
| `/swagger-ui.html` | Swagger UI |

## GitLab 연동

저장소 Fork(REPO-01)·연결(REPO-02)·브랜치 조회(REPO-04)는 GitLab API를 부릅니다. 설정은 환경 변수로 넣습니다.

| 환경 변수 | 내용 |
| --- | --- |
| `GITLAB_BASE_URL` | GitLab 주소 (예: `https://lab.ssafy.com`) |
| `GITLAB_TOKEN` | 템플릿 저장소 읽기와 Fork 권한이 있는 토큰(봇 계정 PAT 또는 그룹 토큰) |
| `GITLAB_FORK_NAMESPACE` | Fork한 앱 저장소를 만들 그룹 경로. 비우면 토큰 계정의 개인 네임스페이스 |

- 로컬에서는 `deployment/backend/.env`(커밋 금지)에 넣으면 앱이 읽습니다. **값이 있는 키만** 적습니다. `DB_URL=`처럼 빈 값을 적으면 기본값 대신 빈 값이 쓰입니다.
- 설정이 없으면 GitLab을 부르는 API는 ERR-COMMON-07(502)로 응답합니다. 나머지 API는 그대로 쓸 수 있습니다.
- 저장소 주소(`app.repo_url`)는 Base URL을 뺀 경로(`group/project`)로 저장합니다. 템플릿 주소(`template.repo_url`)는 전체 URL과 경로를 모두 씁니다.

## Jenkins 연동

플랫폼은 SSAFY EC2의 Jenkins(`infra/jenkins`)에서 파이프라인 Job을 실행하고, 끝난 결과를 웹훅(HOOK-01)으로 받습니다. 흐름과 Jenkins 쪽 설정은 [Jenkins README](../../infra/jenkins/README.md)에 있습니다.

- 실행: `JenkinsClient.triggerPipeline(PipelineTriggerRequest(projectId, repoUrl, gitRef))`가 `/job/{job}/buildWithParameters`를 부르고 실행 ID(`requestId`)와 대기열 번호를 돌려줍니다. 지금은 이 클라이언트를 부르는 API가 없고, 배포 요청 API(DEP-01)에서 씁니다.
- 수신: `POST /api/v1/webhooks/jenkins`는 플랫폼 JWT 대신 `X-GSCode-Webhook-Token` 헤더로 인증합니다. 토큰이 없거나 다르면 본문을 읽기 전에 ERR-HOOK-01(401)로 응답합니다. 지금은 받은 결과를 로그로만 남깁니다.
- 설정이 없으면 Jenkins를 부르는 기능은 ERR-COMMON-07(502)로, 웹훅은 ERR-HOOK-01(401)로 응답합니다.

| 환경 변수 | 내용 |
| --- | --- |
| `JENKINS_BASE_URL` | Jenkins 주소 (예: `http://localhost:8090`) |
| `JENKINS_USERNAME` | Jenkins API 계정. 기본값 `gscode-platform` |
| `JENKINS_API_TOKEN` | 위 계정으로 Jenkins에서 발급한 API 토큰 |
| `JENKINS_PIPELINE_JOB` | 실행할 Job 이름. 기본값 `gscode-pipeline` |
| `JENKINS_WEBHOOK_TOKEN` | 웹훅 시크릿 토큰. Jenkins의 `PLATFORM_WEBHOOK_TOKEN`과 같은 값 |

## 배포 승인

승인자(`REVIEWER`)와 관리자(`ADMIN`)는 승인 대기 중인 공개 배포 요청을 승인(APR-03)·보완 요청(APR-04)·반려(APR-05)합니다. 규칙은 [API 명세](../../docs/wiki/02-architecture/api-spec.md#승인보완-요청반려-구현-계약-s15p31a406-47)에 있습니다.

```sh
# local 프로필: 시드의 회원 2(승인자)로 공개 배포 요청 1을 반려
curl -X POST -H "X-Member-Id: 2" -H "Content-Type: application/json" -d '{"reason": "사용 데이터 범위를 줄여 주세요."}' http://localhost:8080/api/v1/approvals/1/reject
```

- 요청 행을 잠근 뒤 상태를 확인하므로 같은 요청을 동시에 처리해도 판정은 하나만 남습니다.
- 승인하면 심사한 개발 pod를 운영 pod로 승격합니다([ADR 0010](../../docs/wiki/02-architecture/adr/0010-promote-dev-pod-on-approval.md)). 지금은 앱을 `OPERATING`으로 바꾸고 `deploy_image_name`을 기록하는 DB 반영까지 하며, 공개 주소 라우팅 변경은 배포 정의 구조가 정해지면 `ApprovalService.decide`에 연결합니다.

## 인증

local이 아닌 프로필(test 포함)은 인증 서버가 발급한 플랫폼 JWT로 인증합니다(`Authorization: Bearer`).

- 헬스체크·메트릭·API 문서(`/actuator/health`, `/actuator/prometheus`, `/swagger-ui.html`, `/v3/api-docs`)와 웹훅(`/api/v1/webhooks/**`, 시크릿 토큰으로 따로 인증)을 뺀 모든 요청에 토큰이 필요합니다. 없거나 잘못되면 ERR-COMMON-02(401)입니다.
- 서명·발급자·대상·만료·클레임은 공통 모듈(`common/auth-token`)로 확인합니다. Redis 세션은 확인하지 않으며, 로그아웃·만료 세션의 차단은 앞단(ALB)에서 인증 서버가 맡습니다([ADR 0008](../../docs/wiki/02-architecture/adr/0008-backend-multi-project-shared-jwt.md)).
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
