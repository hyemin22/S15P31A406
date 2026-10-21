# 로컬 통합(E2E) 테스트 환경

관련 이슈: S15P31A406-152. 인증·배포·운영 백엔드를 한 PC에서 함께 띄우고, 실제 로그인부터 공개 배포 승인까지 수동으로 확인하는 방법입니다.

| 대상 | 이 환경에서 |
| --- | --- |
| 로그인 | 개발용 Entra 앱의 **실제 Azure SAML** (브라우저에서 직접 로그인) |
| 저장소 | **실제 GitLab** (테스트용 그룹에 Fork) |
| 파이프라인 | **로컬 Jenkins**의 표준 파이프라인(PC의 Docker로 실제 검사·빌드·테스트, 이미지 저장소는 비워 두면 올리지 않음)과 실제 웹훅(HOOK-01) |
| 화면 | **배포 프론트**의 SSO 로그인(S15P31A406-30)으로 화면을 확인하고, 화면이 없는 API는 **Swagger UI**로 호출. 운영 프론트는 로그인 연결 전이라 화면만 확인 |
| 제외 | EKS 배포·공개 주소 라우팅, 사측 Azure 테넌트, ALB 앞단 세션 검사 |

## 구성

```text
compose.yml (저장소 루트)
  ├ postgres:16   127.0.0.1:15432   DB gscode 하나를 인증·배포·운영이 함께 씀
  ├ redis:7.4     127.0.0.1:16379   인증 로그인 세션 (영속화하지 않음)
  └ jenkins       localhost:8090     infra/jenkins (표준 파이프라인, 호스트 Docker 소켓 사용)

호스트에서 실행
  ├ auth            https://localhost:8082   local 프로필 + 고정 JWT 키 + Azure SAML
  ├ deployment BE   http://localhost:8080    JWT 검증 (local이 아닌 프로필로 실행)
  ├ ops BE          http://localhost:8081    JWT 검증
  ├ deployment FE   https://localhost:5173   배포 포털, SSO 로그인 콜백
  ├ ops FE          https://localhost:5174   운영 관리 (/api → 8081)
  └ 임시 로그인 페이지  https://localhost:5175   선택. 프론트 없이 API만 확인할 때 (tools/local-login)
```

- 호스트 포트를 15432, 16379로 둔 것은 모듈별 개발용 compose(5432, 6379)와 동시에 띄울 수 있게 하기 위해서입니다.
- Postgres는 처음 만들 때 ERD 스키마(`deployment/backend/.../schema.sql`) → 인증 스키마(`auth-schema.sql`) → 시드(`deployment/backend/db/local-seed.sql`) 순서로 초기화합니다. 운영 관리 전용 테이블은 ops 백엔드가 기동할 때 만듭니다.
- 인증 서버는 고정 JWT 키로 서명하고, 배포·운영은 같은 공개키로 검증합니다. 키가 같아야 배포·운영 API가 로그인 토큰을 받습니다.

## 에이전트로 실행

Claude Code에서는 저장소의 프로젝트 스킬(`.claude/skills/`)로 아래 절차를 대신 실행할 수 있습니다. "E2E 환경 올려줘"처럼 말하거나 `/local-e2e-up`으로 부릅니다.

| 스킬 | 하는 일 |
| --- | --- |
| `local-e2e-up` | 인증서·키 확인, `.env`와 프론트 설정 파일 생성, compose 기동, Jenkins 토큰 발급, 서버 실행, 상태 확인. 서버 하나만 다시 띄울 때도 씀 |
| `local-e2e-down` | 서버 종료, compose 멈춤·삭제·초기화 |
| `local-e2e-data` | 역할 전환, 승인 전 요청자 교체, 프로젝트·공개 요청 상태 조회 |

Azure와 GitLab 값은 스킬이 묻지 않습니다. 2절대로 `.env`에 직접 넣습니다.

## 1. 한 번만 준비

1. Docker Desktop, JDK 21, Node 24, [mkcert](https://github.com/FiloSottile/mkcert), OpenSSL(Git for Windows에 포함)을 설치합니다.
   Windows에서는 PowerShell의 `winget install --id FiloSottile.mkcert -e`로 mkcert를 설치할 수 있습니다.
2. HTTPS 인증서를 만듭니다. [인증 개발 가이드 1](auth-sso-development.md#1-각-개발-pc의-https-인증서-준비)과 같습니다.
   `mkcert -install`을 실행하면 Windows 보안 확인 창이 뜨고, 로컬 CA가 Windows와 Java의 신뢰 저장소에 등록됩니다.
3. JWT 서명 키 쌍을 저장소 루트 `.local-certs/`에 만듭니다. 이 폴더는 Git에서 제외됩니다.

   ```sh
   openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out .local-certs/jwt-private.pem
   openssl pkey -in .local-certs/jwt-private.pem -pubout -out .local-certs/jwt-public.pem
   ```

4. 개발용 Entra 앱의 메타데이터 URL과 Entity ID를 팀의 승인된 경로로 받습니다([인증 개발 가이드 2](auth-sso-development.md#2-인증-서버-시작)).
5. GitLab 토큰을 준비합니다. 템플릿 저장소를 읽고 Fork할 수 있어야 합니다. Fork가 실제로 생기므로 테스트 전용 그룹을 정해 둡니다.

인증서·키·설정 파일은 worktree 사이에 자동으로 복사되지 않습니다. 새 worktree에서는 다시 만들거나 복사합니다.

## 2. 설정 파일 (.env 하나)

Docker Compose와 인증·배포·운영 백엔드가 모두 저장소 루트의 `.env` 하나를 읽습니다. 키 목록과 설명은 [`.env.example`](../../../.env.example)에 있습니다.

```sh
cp .env.example .env
```

- **채울 값:** `POSTGRES_PASSWORD`, `JENKINS_ADMIN_PASSWORD`, `JENKINS_PLATFORM_PASSWORD`, `PLATFORM_WEBHOOK_TOKEN`(아무 무작위 값), JWT 키 경로의 `<저장소>`, Azure(`AUTH_SAML_METADATA_LOCATION`, `AUTH_SAML_ENTITY_ID`), GitLab(`GITLAB_TOKEN`, `GITLAB_FORK_NAMESPACE`). `JENKINS_API_TOKEN`은 3절에서 발급해 넣습니다.
- **두 형식을 함께 씁니다.** Compose는 dotenv로, 백엔드는 Java properties로 읽습니다. 값에 따옴표·역슬래시를 쓰지 않습니다.
- **`${KEY}`는 같은 파일의 다른 값입니다.** DB 비밀번호와 웹훅 토큰은 `${POSTGRES_PASSWORD}`, `${PLATFORM_WEBHOOK_TOKEN}`을 가리키므로 한 곳만 고치면 됩니다.
- **값이 없는 키는 지우거나 주석으로 둡니다.** 빈 값을 적으면 기본값 대신 빈 값이 쓰입니다.
- **경로는 `file:C:/...`처럼 `/`를 씁니다.** `<저장소>`는 저장소 루트의 절대 경로입니다.

서버마다 다른 설정(배포 백엔드의 프로필, 운영 백엔드의 포트, 모듈 compose의 개발용 Postgres 끄기)은 파일이 아니라 4절의 실행 명령에 넣습니다.

GitLab 값:

- `GITLAB_FORK_NAMESPACE`는 저장소 주소가 아니라 **그룹 경로**입니다. 그룹 페이지가 `https://lab.ssafy.com/my-test-group`이면 `my-test-group`, 하위 그룹이면 `my-test-group/e2e`처럼 씁니다. 줄을 지우면 토큰 계정의 개인 네임스페이스에 Fork합니다.
- 토큰 계정은 그 그룹에 프로젝트를 만들 수 있어야 하고, 토큰에는 `api` 범위가 필요합니다.
- Fork 저장소의 이름은 프로젝트 등록 때 넣은 도메인입니다(`<그룹>/<도메인>`). 같은 도메인으로 다시 테스트하면 Fork가 실패할 수 있으므로 테스트마다 도메인을 바꾸거나 이전 Fork를 지웁니다.
- `deployment/backend/.env`가 있으면 배포 백엔드가 그 파일도 읽습니다. 같은 키를 두 곳에 적지 않습니다.

로그인 후 돌아갈 주소(`AUTH_SUCCESS_URL`)는 하나만 정할 수 있습니다. 배포 프론트로 테스트하면 `https://localhost:5173/auth/callback`, 임시 로그인 페이지로 테스트하면 `https://localhost:5175/callback`으로 두고 인증 서버를 다시 띄웁니다.

프론트는 Vite가 각 프론트 폴더의 파일만 읽으므로 따로 둡니다(`.env.https.local`, `*.local` 규칙으로 Git에서 제외).

```dotenv
# deployment/frontend/.env.https.local
VITE_AUTH_BASE_URL=https://localhost:8082

# ops/frontend/.env.https.local (개발 서버의 /api를 배포 백엔드가 아닌 운영 백엔드로)
OPS_API_TARGET=http://localhost:8081
```

인증 서버 단독 개발용 `.env.azure.local.properties`([인증 개발 가이드](auth-sso-development.md#개인별-설정-파일로-실행))는 이 환경에서 쓰지 않습니다.

## 3. 인프라 기동

```sh
docker compose up -d --build
```

- 처음 띄우면 `gscode-platform` 계정의 Jenkins API 토큰을 발급해 `.env`의 `JENKINS_API_TOKEN`에 넣습니다. 화면에서 발급하는 방법은 [Jenkins README의 배포 플랫폼 연결](../../../infra/jenkins/README.md#배포-플랫폼-연결)에 있고, Git Bash에서는 아래처럼 발급합니다.

  ```sh
  P=$(grep ^JENKINS_PLATFORM_PASSWORD= .env | cut -d= -f2); J=$(mktemp)
  CRUMB=$(curl -s -c $J -u gscode-platform:$P http://localhost:8090/crumbIssuer/api/json | sed -E 's/.*"crumb":"([^"]+)".*/\1/')
  curl -s -b $J -u gscode-platform:$P -H "Jenkins-Crumb: $CRUMB" -X POST \
    http://localhost:8090/me/descriptorByName/jenkins.security.ApiTokenProperty/generateNewToken \
    --data-urlencode newTokenName=local-e2e | sed -E 's/.*"tokenValue":"([^"]+)".*/\1/'
  ```

- Jenkins 볼륨을 지우면(`down -v`) 토큰도 사라지므로 다시 발급합니다.
- DB를 처음 상태로 돌리려면 `docker compose down -v` 후 다시 띄웁니다. 스키마를 바꾼 뒤에도 같습니다.

## 4. 실행

저장소 루트에서 서버마다 PowerShell 창을 따로 엽니다. 세 `bootRun`을 동시에 띄워도 됩니다.

```powershell
$cfg = (Resolve-Path .env).Path.Replace('\', '/')

# 인증 서버
.\gradlew.bat :auth:bootRun "--args=--spring.profiles.active=local --spring.config.additional-location=file:${cfg}[.properties]"

# 배포 플랫폼 백엔드 (bootRun은 SPRING_PROFILES_ACTIVE가 없으면 local로 실행하므로 다른 프로필을 지정합니다)
.\gradlew.bat :deployment:bootRun "--args=--spring.profiles.active=e2e --spring.docker.compose.enabled=false --spring.config.additional-location=file:${cfg}[.properties]"

# 운영 관리 백엔드
.\gradlew.bat :ops:bootRun "--args=--server.port=8081 --spring.docker.compose.enabled=false --spring.config.additional-location=file:${cfg}[.properties]"

# 배포 프론트 (https://localhost:5173)
cd deployment/frontend; npm ci; npm run dev:https

# 운영 프론트 (https://localhost:5174)
cd ops/frontend; npm ci; npm run dev:https

# 임시 로그인 페이지 (선택, https://localhost:5175)
cd tools/local-login; npm ci; npm run dev
```

- `[.properties]`는 확장자가 없는 `.env`를 Java properties로 읽으라는 표시입니다. PowerShell에서는 `$cfg[...]`가 배열 색인으로 해석되지 않도록 `${cfg}`로 씁니다.
- 배포 백엔드를 `local` 프로필로 띄우면 JWT 대신 `X-Member-Id` 임시 인증이 되어 Bearer 요청이 모두 401입니다. 로그의 `The following 1 profile is active`에 `local`이 보이면 다시 띄웁니다. `e2e`는 따로 설정이 없는, local이 아닌 프로필 이름입니다.
- `--spring.docker.compose.enabled=false`가 없으면 배포·운영 백엔드가 모듈의 `compose.yaml`로 개발용 Postgres(5432)를 따로 띄웁니다.
- `dev:https`는 포트를 고정합니다. 다른 worktree의 개발 서버가 5173·5174를 쓰고 있으면 실패하므로 그 서버를 먼저 끕니다.

창을 열어 두지 않고 백그라운드로 띄우려면 Git Bash에서 `nohup`을 씁니다. 로그는 파일로 남깁니다.

```sh
R=$(pwd -W); L=/tmp/gscode-e2e; mkdir -p $L
nohup ./gradlew :auth:bootRun "--args=--spring.profiles.active=local --spring.config.additional-location=file:$R/.env[.properties]" > $L/auth.log 2>&1 &
```

`.env`를 고치면 그 값을 쓰는 서버만 끄고 다시 띄웁니다. Compose 값을 고쳤다면 `docker compose up -d`도 다시 실행합니다. 끄는 방법은 [8절](#8-종료와-초기화)에 있습니다.

| 확인 | 기대 |
| --- | --- |
| `https://localhost:8082/actuator/health`, `http://localhost:8080/actuator/health`, `http://localhost:8081/actuator/health` | 모두 200 |
| `https://localhost:5173`, `https://localhost:5174` | 인증서 경고 없이 열림 |
| `https://localhost:8082/api/v1/auth/sso/login` | Microsoft 로그인 화면으로 이동. 503이면 SAML 값이 없음 |
| `http://localhost:8080/swagger-ui.html`, `http://localhost:8081/swagger-ui.html` | Authorize 버튼이 보임 |

## 5. 역할 전환과 테스트 데이터

Microsoft 계정 하나가 플랫폼 회원 하나입니다. 계정 하나로 테스트하므로 DB에서 역할을 바꿔 가며 확인합니다.

```sh
docker compose exec postgres psql -U gscode -d gscode
```

```sql
-- 내 회원 ID 확인 (처음 로그인하면 DEVELOPER로 자동 등록됩니다. 1·2는 시드 회원입니다)
SELECT member_id, name, email, role FROM member ORDER BY member_id;

-- 로컬 테스트용 역할 전환: role만 바꾸고 Redis epoch는 유지합니다. 세션 폐기 검증은 역할 변경 API로 합니다
UPDATE member SET role = 'REVIEWER' WHERE member_id = <내 회원 ID>;
```

- 배포 플랫폼은 승인 권한을 DB의 현재 역할로 판단하므로 바로 반영됩니다.
- 토큰의 `roles`는 발급 당시 역할입니다. 배포 프론트를 새로고침하면 세션을 복원하며 새 역할이 담긴 토큰을 받습니다. 화면의 메뉴·권한(관리자 화면 등)은 토큰의 역할을 따르므로 역할을 바꾼 뒤 새로고침합니다.
- 사용자·역할 관리 API(`PATCH /api/v1/users/{userId}/role`)로 바꾸면 대상의 세션이 모두 무효가 됩니다. 그 동작을 확인할 때만 API를 씁니다.

develop의 스키마가 바뀌어 병합하면 이미 만든 E2E DB에는 반영되지 않습니다. 이때는 Postgres 볼륨만 지우고 다시 만듭니다(회원·프로젝트 데이터가 지워지고 다시 로그인하면 새로 등록됩니다).

```sh
docker compose rm -sf postgres && docker volume rm gscode-local_postgres_data && docker compose up -d --wait postgres
```

**자기 요청은 승인할 수 없습니다**(ERR-COMMON-03, 403). 공개 요청을 만든 뒤 요청자를 시드 회원 1(로컬 개발자)로 바꾸고 승인합니다.

```sql
UPDATE publish_request SET requester_id = 1 WHERE publish_request_id = <요청 ID> AND status = 'PENDING';
```

## 6. 수동 E2E 체크리스트

배포 프론트(https://localhost:5173)에 로그인해 화면이 있는 단계는 화면으로, 나머지는 Swagger UI로 진행합니다.
Swagger의 Authorize에 넣을 토큰은 배포 프론트의 개발자 도구 Network 탭에서 `/api` 요청의 `Authorization` 헤더 값 중 "Bearer " 뒤를 복사합니다. 토큰은 15분마다 바뀌므로 401이 나면 다시 복사합니다.

| # | 단계 | 호출 | 기대 결과 |
| --- | --- | --- | --- |
| 1 | 로그인 | 배포 프론트 `/login` → 로그인 | Microsoft 로그인 후 `/auth/callback`을 거쳐 `/account`에 이름·이메일과 `DEVELOPER`가 보임 |
| 2 | 인증 확인 | 토큰 없이, 그리고 토큰을 넣고 `GET /api/v1/projects/domain-check?domain=<도메인>` | 토큰 없으면 401, 넣으면 200 |
| 3 | 프로젝트 등록 | `POST /api/v1/projects` (템플릿·데이터 소스 ID는 시드 값) | 프로젝트 ID 반환 |
| 4 | 저장소 Fork | `POST /api/v1/projects/{projectId}/repository/fork` | 테스트 그룹에 Fork 생성, `GET .../branches`에 기본 브랜치 |
| 5 | 개발 배포 | 화면 `/projects/{projectId}/dev-deploy` 또는 `POST /api/v1/projects/{projectId}/deployments/dev` (`gitRef`) | 배포 ID 반환, Jenkins에 `apps/<도메인>-<ID>` Job 생성. 3에서 앱 타입을 템플릿에 맞게(`frontend` → `STATIC_WEBSITE`, `fullstack` → `FE_BE`) 등록해야 Verify를 통과합니다 |
| 6 | 진행 상황 | `GET /api/v1/deployments/{deploymentId}/pipeline` | `QUEUED` → `IN_PROGRESS` → `SUCCEEDED`, 단계별 결과. 처음 빌드는 Gradle·npm 캐시를 채우느라 몇 분 걸림 |
| 7 | 웹훅 반영 | `GET /api/v1/projects/{projectId}` | `developImageName`이 `gscode-local/apps/<앱 Job>@sha256:…` |
| 8 | 공개 요청 | 화면 `/projects/{projectId}/publish` 또는 `POST /api/v1/projects/{projectId}/deployments/release` (`imageName`은 7의 값) | 공개 요청 ID 반환, 상태 `PENDING` |
| 9 | 권한 확인 | `DEVELOPER`인 채로 `POST /api/v1/approvals/{publishRequestId}/approve` | 403 (ERR-COMMON-03) |
| 10 | 승인 준비 | [5절](#5-역할-전환과-테스트-데이터)의 SQL로 요청자를 1로, 내 역할을 `REVIEWER`로 바꾸고 배포 프론트 새로고침 | `/account`에 `REVIEWER` 표시 |
| 11 | 승인 | 화면 `/approvals` → 심사 화면에서 승인, 또는 `POST /api/v1/approvals/{publishRequestId}/approve` | 승인 처리, 프로젝트 상태 `OPERATING` |
| 12 | 관리자 화면 | 역할을 `ADMIN`으로 바꾸고 새로고침 → `/admin/users`, `/admin/data-sources` | 사용자 목록·역할 변경, 데이터 소스 관리 화면 |
| 13 | 운영 관리 | 운영 프론트(https://localhost:5174) 화면, ops Swagger에 토큰을 넣고 호출 | 화면이 열림, 잘못된 토큰은 401 |
| 14 | 로그아웃 | 배포 프론트에서 로그아웃 | 로그인 화면으로 이동, 새로고침해도 로그인 상태가 아님 |

- 로그아웃한 토큰도 배포·운영 API는 만료(최대 15분)까지 통과시킵니다. 배포·운영은 서명만 검증하고 세션 차단은 앞단에서 맡는 구조라서 의도된 동작입니다([ADR 0008](../02-architecture/adr/0008-backend-multi-project-shared-jwt.md)).
- 실패 시나리오는 Fork한 저장소를 고쳐 확인합니다(예: 실패하는 테스트를 넣으면 Test 단계에서 실패). 방법은 [Jenkins README](../../../infra/jenkins/README.md#로컬에서-확인하기)에 있습니다.

## 7. 다시 로그인해야 하는 경우와 문제 해결

| 상황 | 원인 | 조치 |
| --- | --- | --- |
| 재발급이 401 | 첫 로그인 후 8시간 경과, Redis 재시작, 키 교체, 동시 재발급 | 로그인 버튼을 다시 누름. Microsoft 로그인은 브라우저가 기억하므로 바로 돌아옴 |
| 배포 API가 Bearer를 붙여도 401 | 배포 백엔드가 `local` 프로필로 실행됨 | `--spring.profiles.active=e2e`를 넣어 다시 띄움 |
| 배포·운영 API가 401 | 공개키가 인증 서버의 키와 다름, 발급자·대상 불일치 | `.env`의 키 경로와 `AUTH_JWT_ISSUER`, `AUTH_JWT_AUDIENCE` 확인 |
| 재발급이 403 | 프론트 출처가 허용 목록에 없음 | `AUTH_ALLOWED_ORIGINS`에 5173·5174·5175 확인. `127.0.0.1`과 섞지 않음 |
| 로그인 후 다른 주소로 돌아감 | 콜백 주소가 다른 프론트 | `AUTH_SUCCESS_URL`을 테스트할 프론트의 콜백으로 바꾸고 인증 서버를 다시 띄움 |
| 배포 프론트가 "VITE_AUTH_BASE_URL을 설정해 주세요" | 프론트 설정 파일 없음 | `deployment/frontend/.env.https.local` 확인 후 `dev:https` 다시 실행 |
| 로그인이 자주 풀림 | 배포 프론트와 임시 로그인 페이지를 함께 써서 같은 리프레시 토큰을 동시에 사용 | 둘 중 하나만 사용 |
| 배포 실행이 502 | GitLab·Jenkins 설정 누락 | `.env`의 `GITLAB_*`, `JENKINS_*` 확인 |
| 파이프라인은 끝났는데 이미지가 기록되지 않음 | 웹훅 토큰 불일치, Jenkins가 호스트에 연결하지 못함 | `.env`의 `JENKINS_WEBHOOK_TOKEN`이 `${PLATFORM_WEBHOOK_TOKEN}`인지 확인, 배포 백엔드 로그의 `Jenkins 파이프라인 완료` 확인 |
| 5432에 다른 Postgres가 뜸 | 배포·운영을 실행할 때 모듈 compose가 동작 | 실행 명령에 `--spring.docker.compose.enabled=false` 확인 |

## 8. 종료와 초기화

서버는 창을 닫거나 `Ctrl+C`로 끕니다. 백그라운드로 띄웠다면 포트를 쓰는 프로세스를 끝냅니다(Git Bash).

```sh
for p in 8082 8080 8081 5173 5174 5175; do
  pid=$(netstat -ano | grep LISTENING | grep ":$p " | awk '{print $5}' | head -1)
  [ -n "$pid" ] && taskkill //PID $pid //F //T
done
```

| 목적 | 명령 | 결과 |
| --- | --- | --- |
| 잠깐 멈춤 | `docker compose stop` | 데이터 유지 |
| 끄기 | `docker compose down` | 컨테이너만 지움, DB·Jenkins 볼륨 유지 |
| 초기화 | `docker compose down -v` | DB와 Jenkins 볼륨까지 지움. 다음에 Jenkins 토큰을 다시 발급 |

Redis는 영속화하지 않으므로 인프라를 다시 띄우면 다시 로그인합니다. GitLab 테스트 그룹에 생긴 Fork는 직접 지웁니다.
