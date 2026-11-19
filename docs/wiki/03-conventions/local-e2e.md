# 로컬 통합(E2E) 테스트 환경

관련 이슈: S15P31A406-152, S15P31A406-147. 인증·배포·운영 백엔드를 한 PC에서 함께 띄우고, 실제 로그인부터 공개 배포 승인까지 수동으로 확인하는 방법입니다.

| 대상 | 이 환경에서 |
| --- | --- |
| 로그인 | 개발용 Entra 앱의 **실제 Azure OIDC** (브라우저에서 직접 로그인) |
| 저장소 | **실제 GitLab** (테스트용 그룹에 Fork) |
| 파이프라인 | **로컬 Jenkins**의 표준 파이프라인(PC의 Docker로 실제 검사·빌드·테스트, 이미지 저장소는 비워 두면 올리지 않음)과 실제 웹훅(HOOK-01) |
| 화면 | **배포 프론트**의 SSO 로그인(S15P31A406-30)으로 화면을 확인하고, 화면이 없는 API는 **Swagger UI**로 호출. 운영 프론트는 로그인 연결 전이라 화면만 확인 |
| 배포 실행 환경 | **Docker Desktop Kubernetes**(EKS 대신), **Harbor**(ECR 대신), **SeaweedFS**(S3 대신), Argo CD, Envoy Gateway, Nginx 정적 게이트웨이. [3-1절](#3-1-로컬-kubernetes-배포-실행-환경)로 따로 준비합니다. 플랫폼이 배포 정의 저장소에 커밋하는 기능은 S15P31A406-147에서 만드는 중입니다 |
| 제외 | ALB(TLS 종료, 로컬은 Gateway의 HTTPS 443 리스너가 대신), 사측 Azure 테넌트 |

## 구성

```text
compose.yml (저장소 루트)
  ├ postgres:16   127.0.0.1:15432   DB gscode 하나를 인증·배포·운영이 함께 씀 (pgvector/pgvector:0.8.1-pg16, 거버넌스 RAG의 vector 확장 포함, 한글 정렬을 위해 C.UTF-8로 초기화)
  ├ redis:7.4     127.0.0.1:16379   인증 로그인 세션 (영속화하지 않음)
  ├ jenkins       localhost:8090     infra/jenkins (표준 파이프라인, 호스트 Docker 소켓 사용)
  └ seaweedfs     127.0.0.1:18333    S3 대신. 정적 앱 버킷 gscode-static (쓰기는 키, 읽기는 익명)

Docker Desktop Kubernetes (infra/k8s/local/bootstrap.sh, 3-1절)
  ├ harbor                 localhost:18084    ECR 대신. 프로젝트 apps(공개), 로봇 계정 robot-gscode
  ├ argo-cd                localhost:18085    배포 정의 저장소를 클러스터에 반영
  ├ envoy-gateway          localhost:80, 443  모든 앱 요청의 입구. <도메인>.gscode.localhost, <도메인>.dev.gscode.localhost (HTTPS는 mkcert)
  └ static-gateway         (클러스터 안)       Nginx 정적 게이트웨이. SeaweedFS의 정적 앱 파일 제공, 앱 주소의 플랫폼 머리말(호스트 5176 프록시)

호스트에서 실행
  ├ auth            https://localhost:8082   local 프로필 + 고정 JWT 키 + Azure OIDC
  ├ deployment BE   http://localhost:8080    JWT 검증 (local이 아닌 프로필로 실행)
  ├ ops BE          http://localhost:18081    JWT 검증
  ├ deployment FE   https://gscode.localhost:5173   배포 포털, SSO 로그인 콜백 (/api → 8080, 헤더 알림 /api/v1/notifications → 18081)
  ├ ops FE          https://admin.gscode.localhost:5174   운영 관리 (/api → 18081)
  ├ 임시 로그인 페이지  https://localhost:5175   선택. 프론트 없이 API만 확인할 때 (tools/local-login)
  └ 앱 머리말        http://127.0.0.1:5176    선택. 앱 주소의 플랫폼 머리말(deployment/frontend의 npm run dev:app-shell, 3-1절)
```

- 호스트 포트를 15432, 16379로 둔 것은 모듈별 개발용 compose(5432, 6379)와 동시에 띄울 수 있게 하기 위해서입니다.
- Postgres는 처음 만들 때 공통 스키마 원본(`common/db/schema.sql`, 인증·배포·운영 관리 전체) → 시드(`deployment/backend/db/local-seed.sql`) 순서로 초기화합니다. 앱은 기동할 때 DDL을 실행하지 않으므로, 이미 만든 DB에는 [DB 변경 이력](../02-architecture/db-changes/README.md#로컬개발-db)의 up SQL을 적용하거나 `docker compose down -v`로 다시 만듭니다.
- 인증 서버는 고정 JWT 키로 서명하고, 배포·운영은 같은 공개키로 검증합니다. 키가 같아야 배포·운영 API가 로그인 토큰을 받습니다.

## 에이전트로 실행

Claude Code는 `.claude/skills/`, Codex는 `.agents/skills/`의 프로젝트 스킬로 아래 절차를 대신 실행할 수 있습니다. Codex에서는 `$local-e2e-up`처럼 요청합니다. "E2E 환경 올려줘"처럼 말하거나 `/local-e2e-up`으로 부릅니다.

| 스킬 | 하는 일 |
| --- | --- |
| `local-e2e-up` | 인증서·키 확인, `.env`와 프론트 설정 파일 생성, compose 기동, Jenkins 토큰 발급, 서버 실행, 상태 확인. 서버 하나만 다시 띄울 때도 씀 |
| `local-e2e-down` | 서버 종료, compose 멈춤·삭제·초기화 |
| `local-e2e-data` | 역할 전환, 승인 전 요청자 교체, 프로젝트·공개 요청 상태 조회 |
| `local-k8s-harbor-check` | 로컬 Kubernetes 노드가 Harbor 이미지를 직접 받는지 확인하고, 실패하면 원인을 진단해 고침 |
| `local-e2e-deploy-sample` | 샘플 정적·컨테이너 앱을 로컬 Kubernetes에 개발 배포·승격·삭제하고 주소로 확인 |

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

4. 개발용 Entra 앱의 OIDC issuer·Client ID·Secret을 승인된 경로로 받습니다([인증 개발 가이드](auth-sso-development.md)). 그 앱의 Web Redirect URI에 `https://auth.gscode.localhost/login/oauth2/code/entra-dev`가 있어야 합니다(S15P31A406-360에서 `.../ent`에서 바뀜). 회사 Entra로도 시험하려면 회사 앱 값과 `.../entra-corp` 콜백을 함께 준비합니다.
5. GitLab 토큰을 준비합니다. 템플릿 저장소를 읽고 Fork할 수 있어야 합니다. Fork가 실제로 생기므로 테스트 전용 그룹을 정해 둡니다.

인증서·키·설정 파일은 worktree 사이에 자동으로 복사되지 않습니다. 새 worktree에서는 다시 만들거나 복사합니다.

## 2. 설정 파일 (.env 하나)

Docker Compose와 인증·배포·운영 백엔드가 모두 저장소 루트의 `.env` 하나를 읽습니다. 키 목록과 설명은 [`.env.example`](../../../.env.example)에 있습니다.

```sh
cp .env.example .env
```

- **채울 값:** `POSTGRES_PASSWORD`, `REDIS_PASSWORD`, `JENKINS_ADMIN_PASSWORD`, `JENKINS_PLATFORM_PASSWORD`, `PLATFORM_WEBHOOK_TOKEN`, `S3_ACCESS_KEY`, `S3_SECRET_KEY`, `HARBOR_ADMIN_PASSWORD`(모두 아무 무작위 값), JWT 키 경로의 `<저장소>`, Entra 개발용(`AUTH_OIDC_DEV_ISSUER_URI`, `AUTH_OIDC_DEV_CLIENT_ID`, `AUTH_OIDC_DEV_CLIENT_SECRET`, 회사 Entra로도 시험할 때만 `AUTH_OIDC_CORP_*`. 콜백 주소는 `AUTH_PUBLIC_ORIGIN`으로 정해집니다), GitLab(`GITLAB_TOKEN`, `GITLAB_FORK_NAMESPACE`). `JENKINS_API_TOKEN`은 3절에서 발급해 넣습니다.
- **두 형식을 함께 씁니다.** Compose는 dotenv로, 백엔드는 Java properties로 읽습니다. 값에 따옴표·역슬래시를 쓰지 않습니다.
- **`${KEY}`는 같은 파일의 다른 값입니다.** DB 비밀번호, Redis 비밀번호(`AUTH_REDIS_PASSWORD`), 웹훅 토큰은 `${POSTGRES_PASSWORD}`, `${REDIS_PASSWORD}`, `${PLATFORM_WEBHOOK_TOKEN}`을 가리키므로 한 곳만 고치면 됩니다.
- **Redis도 비밀번호를 겁니다(S15P31A406-547).** 이 키가 생기기 전에 만든 `.env`에는 `REDIS_PASSWORD=<무작위 값>`과 `AUTH_REDIS_PASSWORD=${REDIS_PASSWORD}`를 덧붙이고 `docker compose up -d --wait redis`로 Redis를 다시 만듭니다. 빠뜨리면 Compose가 `REDIS_PASSWORD`를 설정하라며 멈추거나, 인증 서버가 Redis 인증 오류로 로그인에 실패합니다.
- **로그인 진행 정보 키(`AUTH_LOGIN_STATE_KEY`)는 선택입니다.** Entra 로그인 진행 정보(PKCE 검증값·nonce)를 담는 JWE 쿠키의 키입니다([ADR 0059](../02-architecture/adr/0059-oidc-login-state-jwe-cookie.md)). 비우면 인증 서버가 기동할 때 임시 키를 만들고, 로컬은 인증 서버가 하나라 그대로 로그인됩니다. 인증 서버를 다시 띄우면 그때 진행 중이던 로그인만 처음부터 다시 합니다. 넣을 때는 `openssl rand -base64 32` 값을 씁니다.
- **값이 없는 키는 지우거나 주석으로 둡니다.** 빈 값을 적으면 기본값 대신 빈 값이 쓰입니다.
- **경로는 `file:C:/...`처럼 `/`를 씁니다.** `<저장소>`는 저장소 루트의 절대 경로입니다.

서버마다 다른 설정(배포 백엔드의 프로필, 운영 백엔드의 포트, 모듈 compose의 개발용 Postgres 끄기)은 파일이 아니라 4절의 실행 명령에 넣습니다.

GitLab 값:

- `GITLAB_FORK_NAMESPACE`는 저장소 주소가 아니라 **그룹 경로**입니다. 그룹 페이지가 `https://lab.ssafy.com/my-test-group`이면 `my-test-group`, 하위 그룹이면 `my-test-group/e2e`처럼 씁니다. 줄을 지우면 토큰 계정의 개인 네임스페이스에 Fork합니다.
- 토큰 계정은 그 그룹에 프로젝트를 만들 수 있어야 하고, 토큰에는 `api` 범위가 필요합니다.
- Fork 저장소의 경로와 이름은 `<도메인>-<생성일시>`라 같은 도메인으로 다시 테스트해도 겹치지 않습니다.
- GitLab은 그룹 안에서 저장소 이름도 유일해야 합니다. 로컬이 운영과 같은 그룹에 Fork하면, 이전 방식(이름이 도메인)으로 만든 저장소가 운영 등록을 ERR-REPO-04로 막을 수 있었습니다(S15P31A406-310). 로컬에는 운영과 다른 그룹(예: `gscode/e2e` 하위 그룹)을 `GITLAB_FORK_NAMESPACE`로 쓰는 것을 권장합니다.
- `deployment/backend/.env`가 있으면 배포 백엔드가 그 파일도 읽습니다. 같은 키를 두 곳에 적지 않습니다.

Teams·Outlook 알림 값(선택):

- `TEAMS_WEBHOOK_URL`, `OUTLOOK_WEBHOOK_URL`은 운영 백엔드(운영 알림)와 배포 백엔드(공개 심사 결과 알림, S15P31A406-275)가 함께 읽습니다. 비워 두면 두 채널을 건너뛰고 플랫폼 알림만 남습니다.
- 넣으면 공개 심사를 승인·보완 요청할 때마다 실제 Teams 채널에 게시하고 요청자·담당자 메일 주소로 메일을 보냅니다. 시드 회원의 메일 주소로 실제 메일이 가므로 확인용 흐름 URL과 받아 볼 주소를 씁니다. 만드는 방법은 [운영 관리 README 「알림 확인 (로컬)」](../../../ops/backend/README.md#알림-확인-로컬)에 있습니다.
- 카드·메일의 「포털에서 열기」 링크는 `MCP_PORTAL_URL`(비우면 `https://gscode.localhost:5173`)의 `/apps/{projectId}`입니다.

로그인 후 돌아갈 주소(`AUTH_SUCCESS_URL`)는 하나만 정할 수 있습니다. 배포 프론트로 테스트하면 `https://gscode.localhost:5173/auth/callback`, 임시 로그인 페이지로 테스트하면 `https://localhost:5175/callback`으로 두고 인증 서버를 다시 띄웁니다.

프론트는 Vite가 각 프론트 폴더의 파일만 읽으므로 따로 둡니다(`.env.https.local`, `*.local` 규칙으로 Git에서 제외).

```dotenv
# deployment/frontend/.env.https.local
VITE_AUTH_BASE_URL=https://auth.gscode.localhost
# 관리자가 내 정보(/account)에서 고르는 운영 관리 주소(S15P31A406-264)
VITE_OPS_URL=https://admin.gscode.localhost:5174

# ops/frontend/.env.https.local (개발 서버의 /api를 배포 백엔드가 아닌 운영 백엔드로)
OPS_API_TARGET=http://localhost:18081
# 앱 관리·데이터 소스 화면의 배포 플랫폼 API(S15P31A406-306)만 배포 백엔드로. 비우면 http://localhost:8080
OPS_DEPLOYMENT_API_TARGET=http://localhost:8080
# 로그인 확인(S15P31A406-253). 로그인하지 않았으면 배포 포털 로그인으로 보냅니다
VITE_AUTH_BASE_URL=https://auth.gscode.localhost
VITE_PORTAL_URL=https://gscode.localhost:5173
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

## 3-1. 로컬 Kubernetes (배포 실행 환경)

개발 배포·공개 배포가 실제로 pod와 주소를 만드는지 확인할 때만 준비합니다. 운영의 EKS·ECR·S3 대신 아래를 씁니다([ADR 0014](../02-architecture/adr/0014-gitops-deploy-repo-argocd.md), [ADR 0015](../02-architecture/adr/0015-envoy-gateway-nginx-static-gateway.md)).

| 운영 | 로컬 | 주소 |
| --- | --- | --- |
| Amazon EKS | Docker Desktop Kubernetes (컨텍스트 `docker-desktop`) | |
| Amazon ECR | Harbor (클러스터 안) | 화면 `http://localhost:18084`, 컨테이너·노드·pod는 `host.docker.internal:18084` |
| Amazon S3 | SeaweedFS (루트 compose) | 호스트 `http://127.0.0.1:18333`, 컨테이너·pod는 `http://host.docker.internal:18333` |
| ALB + Envoy Gateway | Envoy Gateway (LoadBalancer가 호스트 80·443번 포트로 열림, 443은 mkcert 인증서) | `https://<도메인>.gscode.localhost`, `https://<도메인>.dev.gscode.localhost` |
| Argo CD | Argo CD (LoadBalancer가 호스트 18085·18443번 포트로 열림, Gateway의 443과 겹치지 않게 함) | `http://localhost:18085` |
| VPC CNI 네트워크 정책 | Docker Desktop의 kindnet(kind 방식 클러스터). NetworkPolicy를 집행합니다(2026-11-10 `kindnetd v20260528`에서 확인). kubeadm 방식 클러스터의 CNI는 집행하지 않을 수 있습니다 | |

1. Docker Desktop 설정에서 Kubernetes를 켭니다. 메모리는 Docker Desktop에 8GB 이상을 줍니다(Harbor·Argo CD가 약 2GB를 씁니다).
2. 3절대로 루트 compose를 띄워 SeaweedFS와 정적 앱 버킷을 만듭니다.
3. 배포 정의 저장소([`gscode-deploy-manifests`](https://lab.ssafy.com/gscode/gscode-deploy-manifests))에 내 브랜치를 만들고, 로컬 Argo CD가 읽을 Deploy Token을 준비해 `.env`에 넣습니다. 처음 한 번만 합니다.
   - 브랜치는 `e2e/<사용자>`입니다(예: `e2e/yejun`). `master`에서 만듭니다. `master`는 운영 EKS가 봅니다.
   - Deploy Token은 저장소의 Settings → Repository → Deploy tokens에서 `read_repository` 범위로 만듭니다. 사람마다 따로 만듭니다.
   - 플랫폼(지금은 샘플 스크립트)이 커밋할 때는 `GITLAB_TOKEN`을 씁니다. 그 계정에 이 저장소 쓰기 권한이 있어야 합니다.

   ```dotenv
   DEPLOY_REPO_URL=https://lab.ssafy.com/gscode/gscode-deploy-manifests.git
   DEPLOY_REPO_BRANCH=e2e/<사용자>
   DEPLOY_REPO_READ_USERNAME=<Deploy Token 사용자 이름, gitlab+deploy-token-…>
   DEPLOY_REPO_READ_TOKEN=<Deploy Token>
   ```

4. 저장소 루트에서 준비 스크립트를 실행합니다. 여러 번 실행해도 결과가 같고, 처음에는 몇 분 걸립니다.

   ```sh
   bash infra/k8s/local/bootstrap.sh
   ```

   - Harbor, Envoy Gateway, Argo CD를 Helm으로 설치합니다. 플랫폼 공용 리소스(`infra/k8s/local` → `infra/k8s/platform`)는 Argo CD Application `gscode-platform`이 플랫폼 저장소의 `PLATFORM_REPO_BRANCH`(기본 `develop`)에서 반영합니다. 손으로 바꾼 것은 몇 초 안에 되돌아갑니다.
   - 아직 push하지 않은 매니페스트를 시험할 때는 `kubectl --context docker-desktop apply --server-side --force-conflicts -k infra/k8s/local`로 먼저 확인합니다(404 안내 화면 ConfigMap이 커서 서버 측 적용이 필요합니다). Argo CD가 곧 원격 내용으로 되돌리므로, 확인한 뒤 push하고 `PLATFORM_REPO_BRANCH`를 내 브랜치로 바꿔 `bootstrap.sh`를 다시 실행합니다.
   - Harbor에 사용자 앱 프로젝트 `apps`(공개)와 Push용 로봇 계정을 만들고, 로봇 계정 이름과 비밀값을 `.env`의 `HARBOR_ROBOT_NAME`, `HARBOR_ROBOT_SECRET`에 넣습니다. 비밀값을 지우고 다시 실행하면 계정을 새로 만듭니다.
   - 노드의 containerd가 Harbor 주소(`host.docker.internal:18084`)만은 Harbor에서 직접 받도록 설정합니다. Docker Desktop의 Kubernetes 노드는 이미지를 내장 미러(`registry-mirror:1273`)로 받는데, 이 미러는 Docker 엔진에 이미 있는 이미지만 줍니다. 그래서 Harbor에만 있는 이미지는 이 설정이 없으면 `ImagePullBackOff`가 됩니다. 확인 과정과 원리는 [로컬 Kubernetes와 Harbor 연결](local-k8s-harbor.md)에 있습니다.
   - `.env`에 `DEPLOY_REPO_*`가 있으면 Argo CD에 저장소 인증 정보를 넣고, 내 브랜치의 `argocd/` 차트를 가리키는 루트 Application(`gscode-bootstrap`)을 만듭니다. 로컬 도메인(`gscode.localhost`)과 짧은 재조회 간격(30초)은 이때 넣습니다. 값이 없으면 이 단계를 건너뜁니다.
   - 배포 플랫폼이 Application을 읽을 Argo CD 계정(`gscode-platform`, 사용자 앱 읽기 전용)의 토큰을 발급해 `.env`의 `ARGOCD_BASE_URL`, `ARGOCD_TOKEN`에 넣습니다(없을 때만).
   - Argo CD Notifications가 확인용 배포 반영 결과를 배포 백엔드(`http://host.docker.internal:8080/api/v1/webhooks/argocd`, HOOK-04)에 알릴 웹훅 토큰을 만들어 `.env`의 `ARGOCD_WEBHOOK_TOKEN`에 넣고(없을 때만), 같은 값으로 `argocd-notifications-secret`을 만듭니다. 배포 백엔드가 이미 떠 있었다면 다시 띄워야 새 값을 읽습니다. 이 값이 없으면 확인용 배포는 「반영 중」 없이 빌드가 성공하면 바로 성공으로 바뀝니다(S15P31A406-290).

5. pod가 Harbor에서 이미지를 직접 받는지 확인합니다. Harbor에만 있는 새 이미지를 올려 pod로 받아 보고, 끝나면 지웁니다.

   ```sh
   bash infra/k8s/local/check-harbor.sh
   ```

- **주소 이름**: `*.localhost`는 브라우저와 curl이 자동으로 127.0.0.1로 보내므로 hosts 파일을 고치지 않습니다. Harbor의 토큰 발급 주소(`externalURL`)는 컨테이너·노드·pod가 모두 같은 이름으로 닿아야 해서 `host.docker.internal`을 씁니다. 호스트에서 `host.docker.internal:18084`는 닿지 않으므로(호스트의 랜 IP로 풀림) 이미지를 올릴 때는 컨테이너 안에서 실행합니다.
- **Gateway가 받는 경로**: `gscode.co.kr/managed: "true"` 라벨이 있는 Namespace의 HTTPRoute만 받습니다. 정적 앱의 HTTPRoute가 `gscode-gateway`의 `static-gateway` Service를 가리키려면 그 Namespace에 ReferenceGrant가 필요합니다.
- **앱 접근 인증(로그인 확인)**([ADR 0016](../02-architecture/adr/0016-app-host-authentication-envoy.md#로그인하지-않으면-무엇도-보여-주지-않음-s15p31a406-253), S15P31A406-253): 로그인하지 않으면 앱·없는 주소·플랫폼 화면 모두 로그인으로 갑니다. 운영과 같게 켜려면 한 번 아래를 준비합니다.
  1. 앱 주소용 HTTPS 인증서를 mkcert로 만듭니다(파일은 `.local-certs/`에만 두고 커밋하지 않음). `mkcert -install`은 1절에서 이미 했습니다.

     ```sh
     mkcert -cert-file .local-certs/gscode-localhost.pem -key-file .local-certs/gscode-localhost-key.pem gscode.localhost "*.gscode.localhost" "*.dev.gscode.localhost"
     ```

  2. `.env`에 아래 값을 둡니다(`.env.example`과 같음). 중앙 인증 주소는 [로컬 URL 컨벤션](local-domains.md)의 `https://auth.gscode.localhost`입니다. Entra 콜백도 이 주소에 `/login/oauth2/code/entra-dev`(회사는 `entra-corp`)를 붙여 만들므로, [인증 개발 가이드](auth-sso-development.md#로컬-전용-도메인)에 따라 Web Redirect URI와 로컬 HTTPRoute를 함께 맞춥니다.

     ```dotenv
     AUTH_APP_ACCESS_ENABLED=true
     SERVICE_BASE_DOMAIN=gscode.localhost
     SERVICE_URL_SCHEME=https
     AUTH_PUBLIC_ORIGIN=https://auth.gscode.localhost
     ```

  3. 운영 관리 프론트의 `ops/frontend/.env.https.local`에 로그인 확인 주소를 더합니다(2절).
  4. `bash infra/k8s/local/bootstrap.sh`를 다시 실행합니다. Envoy Gateway의 Backend API를 켜고, 인증서 Secret(`gscode-local-tls`)과 mkcert 루트 CA ConfigMap(`gscode-local-ca`, 공개 인증서)을 `gscode-gateway`에 넣고, `.env`의 `AUTH_APP_ACCESS_ENABLED=true`를 보고 배포 정의 저장소의 외부 인증(`env.auth`, 인증 서버는 `gscode-gateway/auth` Backend → `host.docker.internal:8082`)을 켭니다. 로컬 Gateway의 HTTPS 443 리스너와 Backend는 `gscode-platform`이 `PLATFORM_REPO_BRANCH`에서 반영하므로 이 변경이 그 브랜치에 있어야 합니다.
  5. 배포 정의 저장소의 `charts/gscode-routing`에 외부 인증 규칙(SecurityPolicy·로그인 HTTPRoute·ReferenceGrant)이 있어야 합니다. 내 `e2e/<사용자>` 브랜치에 `master`를 병합합니다.
  6. 인증 서버(4절)를 다시 띄우고 배포 프론트·운영 프론트를 띄웁니다.

  | 확인 (로그아웃한 브라우저) | 기대 |
  | --- | --- |
  | `https://<도메인>.dev.gscode.localhost/` (배포한 앱) | Microsoft 로그인 → 원래 주소로 돌아와 머리말 아래 앱이 보임. 머리말에 이름·역할·로그아웃 |
  | 같은 앱의 확인용 주소를 다른 현업자(앱 소유자가 아님)로 | 로그인 뒤 403 안내 |
  | `https://nothing.gscode.localhost/` (없는 주소) | `https://gscode.localhost:5173/errors/404`로 이동 → 로그인 화면. 로그인한 뒤 같은 주소는 404 안내 |
  | 배포했다가 멈춘 앱 주소 | 로그인 화면. 로그인한 뒤 404 |
  | `https://gscode.localhost:5173/아무-경로`, `https://admin.gscode.localhost:5174/` | 로그인 화면(운영 관리는 포털 로그인으로 이동) |
  | `curl -sk -o /dev/null -w '%{http_code}' https://<도메인>.dev.gscode.localhost/` | 401 (쿠키 없는 API 요청) |

  - http(80)로 열어도 로그인은 https로 이동합니다. 앱 쿠키가 `Secure`라 로그인한 뒤에는 https 주소를 씁니다.
  - 끄려면 `.env`에서 `AUTH_APP_ACCESS_ENABLED=false`로 바꾸고 인증 서버와 `bootstrap.sh`를 다시 실행합니다. 그러면 지금처럼 로그인 없이 앱 주소에 들어갈 수 있고 머리말의 사용자 영역이 숨겨집니다.
- **플랫폼 머리말**([ADR 0024](../02-architecture/adr/0024-app-shell-iframe.md)): 브라우저로 앱 주소를 열면 정적 게이트웨이가 머리말을 주고, 앱은 그 아래 같은 주소의 iframe으로 뜹니다. 머리말 파일은 호스트의 개발 서버에서 읽으므로 `deployment/frontend`에서 `npm run dev:app-shell`(`http://127.0.0.1:5176`, 포트 고정)을 띄웁니다. 띄우지 않으면 머리말 없이 앱만 보입니다. 앱 접근 인증을 켜면(위) `/_gscode/auth/session`이 인증 서버로 가서 운영처럼 이름·역할·로그아웃이 보입니다. 끈 상태에서는 그 경로가 앱으로 가므로 사용자 영역·앱 이름이 숨겨지고 탭 제목은 `GSCode | GS칼텍스`입니다(켠 상태는 `<앱 이름> | GS칼텍스`). 머리말을 고친 뒤에는 앱 주소를 새로고침합니다(자동 갱신 없음).
  - 배포 정의 저장소의 `charts/gscode-routing`에 머리말 규칙이 반영되어 있어야 합니다. 내 `e2e/<사용자>` 브랜치에 `master`를 병합합니다. 정적 게이트웨이의 8082 포트는 `gscode-platform`이 `PLATFORM_REPO_BRANCH`에서 반영합니다.
  - curl은 `Sec-Fetch-*` 헤더를 보내지 않아 지금처럼 앱 응답을 받습니다. 머리말을 curl로 보려면 `-H 'Sec-Fetch-Dest: document' -H 'Sec-Fetch-Mode: navigate'`를 붙입니다.

| 확인 | 기대 |
| --- | --- |
| `curl -s -o /dev/null -w '%{http_code}' http://localhost:18084/api/v2.0/ping` | 200 |
| `curl -s -o /dev/null -w '%{http_code}' http://localhost:18085/healthz` | 200 |
| `kubectl --context docker-desktop -n gscode-gateway get gateway gscode` | `PROGRAMMED`가 `True` |
| `curl -s -o /dev/null -w '%{http_code}' http://nothing.gscode.localhost/` | 404 (등록되지 않은 주소, GSCode 404 안내 화면). 브라우저로 열면 주소창 이동이라 `https://gscode.localhost:5173/errors/404`로 가고, 로그인하지 않았으면 로그인 화면, 로그인했으면 404 안내. 배포 전 앱의 공개·확인용 주소도 같음 |
| `kubectl --context docker-desktop -n argocd get application gscode-bootstrap` | `Synced`, `Healthy` (배포 정의 저장소를 연결했을 때) |
| `curl -s -H 'Sec-Fetch-Dest: document' -H 'Sec-Fetch-Mode: navigate' http://<도메인>.dev.gscode.localhost/ \| grep -o '<title>[^<]*'` | 앱 접근 인증을 끈 상태: `<title>GSCode \| GS칼텍스` (배포한 앱의 머리말 문서), 헤더 없이 요청하면 앱 응답. 켠 상태: 쿠키가 없으므로 302(`/_gscode/auth/start`로 이동). 브라우저로 열면 로그인 뒤 머리말 아래 iframe에 앱이 보이고 탭 아이콘이 GS 심벌(문서에 `data:`로 들어 있어 개발자 도구 네트워크에 아이콘 요청이 없음) |

### 실제 파이프라인으로 개발 배포부터 승격까지

Jenkins의 표준 파이프라인(S15P31A406-52)이 실제로 빌드한 산출물을 Harbor·SeaweedFS에 올리고, 플랫폼과 Argo CD가 로컬 Kubernetes에 배포합니다. 운영과 다른 것은 레지스트리·저장소 주소뿐입니다.

1. `.env`에서 `.env.example`의 "Jenkins 파이프라인(S15P31A406-52)" 묶음 주석을 풉니다(`IMAGE_REGISTRY=host.docker.internal:18084` 등). 레지스트리 계정(`IMAGE_REGISTRY_USERNAME`, `IMAGE_REGISTRY_PASSWORD`)은 `bootstrap.sh`가 Harbor 로봇 계정으로 채웁니다. 이 키들이 생기기 전에 로봇 계정을 만들었다면 `HARBOR_ROBOT_*` 값을 그대로 넣습니다. `GITLAB_CLONE_TOKEN=${GITLAB_TOKEN}`도 있어야 합니다.
2. Jenkins를 다시 만듭니다(`docker compose up -d --build`). 바뀐 환경 변수는 컨테이너를 다시 만들어야 읽습니다.
3. 배포 백엔드를 `e2e` 프로필로 띄웁니다(4절). `DEPLOY_REPO_*`, `ARGOCD_*`가 있어야 배포 정의를 커밋하고 DEP-06이 Argo CD를 봅니다.
4. 표준 템플릿을 담은 GitLab 저장소를 준비합니다. 프로젝트를 등록하면 시드의 템플릿 저장소를 Fork하므로(ADR 0018), 시드의 템플릿 저장소가 표준 템플릿을 담고 있어야 Verify를 통과합니다. 기존 저장소 연결(REPO-02)은 없앴으므로, 다른 템플릿을 시험하려면 `template` 테이블의 `repo_url`을 그 저장소로 바꿉니다.
   - 시드(`deployment/backend/db/local-seed.sql`)는 표준 템플릿이 들어 있는 `gscode` 그룹의 `template-dashboard`(frontend), `template-fullstack`(fullstack)을 가리킵니다(2026-10-23). 템플릿을 고친 내 저장소로 시험하려면 `template` 테이블의 `repo_url`을 바꿉니다.
   - 기존 PostgreSQL 볼륨에서는 develop을 병합하거나 서버를 다시 띄워도 시드가 재실행되지 않습니다. 프로젝트 생성이 `ERR-REPO-02`로 실패하면 `template.repo_url`과 현재 시드를 비교하고, 같은 플랫폼 토큰으로 실제 저장소 접근 여부를 확인합니다. 이전 템플릿 주소인 행만 백업 후 현재 주소로 수정하고 다시 조회합니다. 의도적으로 지정한 테스트 템플릿은 덮어쓰지 않으며 전체 시드를 재실행하거나 DB를 초기화하지 않습니다.
   - 템플릿 저장소와 `GITLAB_FORK_NAMESPACE`가 같은 네임스페이스여도 Fork됩니다(저장소 경로가 `<도메인>-<생성일시>`로 다르므로).
5. 프로젝트를 등록(PROJ-04, 저장소가 함께 만들어짐)한 뒤 개발 배포(DEP-01)를 요청합니다. 진행 상황(DEP-06)은 `Verify → Build → Lint → Test → Push Image → Security Scan`이 끝난 뒤 `Deploy Dev`가 `IN_PROGRESS`에서 `SUCCESS`가 되고, 전체 상태가 `SUCCEEDED`가 되면 끝납니다.
6. 공개 배포 요청(DEP-02)과 승인(APR-03)을 하면 공개 주소가 열립니다.

| 확인 (2026-10-21) | 결과 |
| --- | --- |
| 정적 앱 (`frontend` 템플릿) | 요청부터 `Deploy Dev` 성공까지 약 1분 40초(첫 빌드). 개발 주소의 화면·SPA 경로 200 |
| FE+BE 앱 (`fullstack` 템플릿, `linux/amd64`) | 첫 빌드 약 4분. 개발 주소의 화면과 `/actuator/health` 200 |
| 승인 | 승인 뒤 약 4초 만에 공개 주소 200 |
| 승격 뒤 다시 개발 배포(정적 앱) | 요청부터 성공까지 55초. Push 6초 뒤 `Deploy Dev` 성공, 공개 주소는 이전 release 유지 |

| 확인 (2026-10-22, 에이전트 MCP로 전 구간, S15P31A406-175) | 결과 |
| --- | --- |
| MCP 연결 | 토큰 없는 `/mcp` 401과 메타데이터 주소 → 도구 등록 → 포털 동의 → 도구 17개 |
| 프로젝트 생성(`create_project`, 정적 앱) | 템플릿 Fork, `master` 보호(Developer push·merge, force push 막힘) |
| 클론·커밋·푸시 → 확인용 배포(`request_dev_deploy`) | 요청부터 `SUCCEEDED`까지 약 1분. 개발 주소에 바꾼 화면, SPA 경로 200, 정적 파일은 SeaweedFS `gscode-static/<앱>/` |
| 공개 요청(`request_release_deploy`) → 승인(포털 화면) | 승인 6초 뒤 공개 주소 200, 앱 스토어에 카드 |
| 이관(`transfer_project`) | 이전 프로젝트 `DISPOSED`, 두 주소 404, 정적 파일 삭제, 저장소 이름만 새 도메인. 새 프로젝트로 다시 확인용 배포 성공 |
| 삭제(`delete_project`) | `DISPOSED`, Application·pod·주소 정리, 정적 파일 0개, GitLab 저장소 삭제 예약 |

- 프로젝트 상세·승인 화면의 `serviceUrl`, `devServiceUrl`을 로컬 주소로 받으려면 `.env`에 `SERVICE_BASE_DOMAIN=gscode.localhost`, `SERVICE_URL_SCHEME=https`를 넣고 배포 백엔드를 다시 띄웁니다(`.env.example` 참고). 없으면 운영 형식(`https://<도메인>.gscode.co.kr`)으로 나옵니다.
- 인증 서버도 `SERVICE_BASE_DOMAIN`을 읽습니다. 앱 접근 인증(`AUTH_APP_ACCESS_ENABLED=true`)을 켜면 `AUTH_PUBLIC_ORIGIN`이 `https://auth.<SERVICE_BASE_DOMAIN>`이거나, 기본 도메인이 `.localhost`일 때 호스트 인증 서버 `https://localhost:<포트>`여야 인증 서버가 뜹니다(`.env.example`은 `https://localhost:8082`).
- 개발 주소는 `<도메인>.dev.<기본 도메인>`입니다(ADR 0016). 배포 정의 저장소의 라우팅 차트가 예전 형식(`<도메인>-dev`)이면 개발 주소가 404이므로, 내 `e2e/<사용자>` 브랜치에 `master`를 병합했는지 확인합니다.
- 백엔드가 있는 앱(`FE_BE`·`FE_BE_DB`)은 배포 정의 저장소의 앱 차트가 `LOGGING_STRUCTURED_FORMAT_CONSOLE=logstash`를 넣어 로그가 JSON 한 줄입니다(가드레일 G-11, [MR !7](https://lab.ssafy.com/gscode/gscode-deploy-manifests/-/merge_requests/7)). 그 MR이 `master`에 병합된 뒤 내 `e2e/<사용자>` 브랜치에 `master`를 병합해야 로컬 앱에도 들어갑니다. `kubectl logs`가 텍스트 형식이면 병합했는지 확인합니다.
- SeaweedFS는 앱을 지운 뒤에도 빈 디렉터리 항목(`PRE <앱>/`)을 남깁니다. `s3 ls --recursive`로 객체가 0개인지 봅니다.
- 처음 빌드는 BuildKit 컨테이너 빌더(`gscode-insecure-registry`)와 빌드 도구 이미지를 받느라 더 걸립니다.

### 샘플로 배포 확인하기

Jenkins의 실제 빌드(S15P31A406-52)가 생기기 전에는 샘플 스크립트가 산출물 Push와 웹훅을 대신합니다. 도구(crane, oras, aws-cli)는 컨테이너로 실행합니다. 배포 정의 커밋은 두 가지 방법으로 합니다.

| 방법 | 커밋하는 곳 | 필요한 것 |
| --- | --- | --- |
| 플랫폼으로 (`--webhook`) | 배포 백엔드가 웹훅을 받아 커밋하고, 승인 API가 승격 커밋 | 배포 백엔드(4절, `e2e` 프로필), DB의 앱 행, `.env`의 `DEPLOY_REPO_*`, `ARGOCD_*` |
| 스크립트로 (`--commit`) | 스크립트가 플랫폼 대신 커밋 | 클러스터만. 백엔드 없이 차트·라우팅만 볼 때 |

```sh
# 스크립트로: 정적 앱(samples/static-site)을 OCI 아티팩트로 Harbor에, 같은 내용을 SeaweedFS digest 경로에 올리고 개발 주소에 배포
bash infra/k8s/local/publish-sample.sh static --commit
# 스크립트로: 컨테이너 앱(mendhak/http-https-echo)을 개발·공개 주소에 배포(--promote = 승격)
bash infra/k8s/local/publish-sample.sh container --commit --promote
# 스크립트로 올린 샘플 앱 삭제. 플랫폼으로 만든 앱은 앱 상세의 「앱 삭제」(PROJ-09)로 지웁니다
bash infra/k8s/local/publish-sample.sh remove --app sample-static-901
```

| 옵션 | 하는 일 |
| --- | --- |
| `--app <도메인>-<프로젝트 ID>` | 앱 이름. 기본은 `sample-static-901`, `sample-api-902` |
| `--deployment-id <배포 ID>` | 기본은 `<프로젝트 ID>-<무작위 32자>`. 같은 배포 ID로 `--promote`하면 지금 개발 release를 승격 |
| `--webhook` | 배포 플랫폼(`http://localhost:8080`)에 HOOK-01을 보냄. 플랫폼이 개발 배포 이미지를 기록하고 배포 정의를 커밋 |
| `--commit` | 플랫폼 대신 `DEPLOY_REPO_BRANCH`에 release를 넣고 개발 주소를 바꿈. 어느 주소도 가리키지 않는 release는 지움 |
| `--promote` | `--commit`과 함께: 공개 주소도 이 release로 바꿈 |

샘플 컨테이너 이미지(`mendhak/http-https-echo`)는 플랫폼 표준처럼 8080에서 듣고 `/actuator/health`에 200으로 답합니다. 받은 요청을 JSON으로 돌려주므로 응답의 `os.hostname`(pod 이름)으로 어느 release가 답했는지, `headers`로 라우팅이 헤더를 지웠는지 봅니다.

#### 플랫폼으로 개발 배포부터 승격까지

1. 샘플용 앱 행을 넣습니다. 시드의 회원 1(현업자)과 템플릿 1을 씁니다. 도메인은 앱 이름의 앞부분(`sample-api`)과 같아야 합니다.

   ```sh
   docker compose exec -T postgres psql -U gscode -d gscode -c "INSERT INTO app (app_id, name, type, category, owner_id, template_id, domain) VALUES (902, '웹훅 확인 샘플', 'FE_BE', 'ETC', 1, 1, 'sample-api') ON CONFLICT (app_id) DO NOTHING;"
   ```

2. 산출물을 올리고 웹훅을 보냅니다. 플랫폼이 `apps/sample-api-902/`에 커밋하고, 30초 안팎이면 `http://sample-api.dev.gscode.localhost`가 열립니다.

   ```sh
   bash infra/k8s/local/publish-sample.sh container --webhook
   ```

3. 공개 배포 요청(DEP-02)과 승인(APR-03)을 배포 프론트나 Swagger로 합니다([6절](#6-수동-e2e-체크리스트) 8~11번). `imageName`은 프로젝트 상세의 `developImageName`입니다. 승인하면 플랫폼이 승격을 커밋하고 Argo CD에 다시 읽기를 요청하므로, 몇 초 안에 `http://sample-api.gscode.localhost`가 같은 pod로 답합니다.
4. 끝나면 앱과 데이터를 지웁니다.

   ```sh
   bash infra/k8s/local/publish-sample.sh remove --app sample-api-902
   docker compose exec -T postgres psql -U gscode -d gscode -c "DELETE FROM publish_request WHERE app_id = 902; DELETE FROM app_data_source WHERE app_id = 902; DELETE FROM app WHERE app_id = 902;"
   ```

- 공개 심사 중(`publish_request`가 `PENDING`)이면 웹훅은 204로 받지만 개발 배포 이미지를 바꾸지 않고 커밋도 하지 않습니다. 배포 백엔드 로그에 `공개 심사 중이라 개발 배포 이미지를 바꾸지 않습니다`가 남습니다.
- 개발 배포 진행 상황(DEP-06)은 Jenkins 빌드 기록이 있어야 볼 수 있으므로, 웹훅만 보내는 이 방법으로는 확인하지 않습니다. 판정 규칙은 배포 백엔드의 통합 테스트(`DeployManifestFlowTest`)로 확인합니다.

#### 공통

- 스크립트로 커밋하면 개발 주소가 열리기까지 30초~1분쯤 걸립니다. Argo CD가 저장소를 다시 읽을 때 반영되기 때문입니다. 바로 보려면 Argo CD 화면에서 Refresh를 누릅니다. 플랫폼은 커밋한 뒤 다시 읽기를 요청합니다.
- `apps/<앱>/`을 지워도 `app-<프로젝트 ID>` Namespace는 남습니다(Argo CD가 만든 Namespace는 지우지 않음). 필요하면 `kubectl --context docker-desktop delete namespace app-<프로젝트 ID>`로 지웁니다.
- 샘플이 올린 Harbor 이미지(`apps/<앱>`)와 SeaweedFS 파일(`gscode-static/<앱>/`)은 지우지 않습니다. 운영처럼 산출물 기록으로 남깁니다.
- 공개 주소가 바뀔 때 Argo CD가 반영을 마칠 때까지는 이전 pod가 응답할 수 있습니다([ADR 0014](../02-architecture/adr/0014-gitops-deploy-repo-argocd.md#로컬-확인-2026-10-20)).

### 앱 환경 변수 (S15P31A406-115)

운영은 값을 Parameter Store에 두고 External Secrets가 Secret으로 만들지만, 로컬에는 둘 다 없습니다([ADR 0034](../02-architecture/adr/0034-app-env-parameter-store-external-secrets.md#로컬-e2e)). 그래서 `.env`의 `APP_ENV_KUBE_CONTEXT=docker-desktop`이면 배포 백엔드가 값을 **앱 Namespace(`app-<프로젝트 ID>`)의 Secret `app-env`**에 kubectl로 바로 쓰고, 앱 차트가 그 Secret을 `envFrom`으로 읽습니다. 따로 설치할 것은 없고, 배포 백엔드를 띄운 PC에서 `kubectl --context docker-desktop`이 동작하면 됩니다.

1. `fullstack`(`FE_BE`) 앱을 확인용 배포까지 한 뒤, 포털 앱 상세의 「환경 변수」에서 일반 값과 비밀정보를 하나씩 등록합니다.
2. 비밀정보는 목록에서 `••••••••`로만 보이고 다시 볼 수 없습니다. 배포 정의 저장소의 release `values.yaml`에는 `envKeys`·`envVersion`만 커밋되고 값은 없습니다.
3. 확인용 pod가 다시 뜨고 컨테이너 환경에 값이 들어갑니다.

   ```sh
   kubectl --context docker-desktop -n app-<프로젝트 ID> get secret app-env -o jsonpath='{.data}'   # 이름만 확인(값은 base64)
   kubectl --context docker-desktop -n app-<프로젝트 ID> exec deploy/<앱>-r<해시> -- printenv <이름>
   ```

- 로컬 Argo CD의 루트 Application은 `env.appEnv`를 비워 두므로 ExternalSecret을 만들지 않습니다. 배포 정의 저장소의 차트 변경(gscode-deploy-manifests MR)이 내 `e2e/<사용자>` 브랜치에 병합돼 있어야 `envFrom`이 들어갑니다.
- 값을 지우거나 앱을 삭제하면 Secret에서도 지웁니다. Namespace는 남습니다(위 「공통」).
- 정적 앱은 환경 변수를 쓸 수 없어 화면에 안내만 나옵니다(ERR-ENV-01).

### 앱 전용 DB (S15P31A406-343)

앱 전용 DB([ADR 0035](../02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 9절)는 기능 플래그 `APP_DB_ENABLED`로 켭니다. 기본은 꺼져 있습니다. 확인용 배포·공개 승인 전환에 연결하는 작업(S15P31A406-346·347)이 들어와야 화면에서 쓸 수 있고, 그 전에는 배포 백엔드가 제공 모듈만 준비합니다.

운영과 로컬은 접속 방식만 다릅니다. 앱 DB는 루트 compose의 PostgreSQL에 만들고, 앱 pod는 `host.docker.internal`로 접속합니다.

앱 쪽은 `fullstack` 템플릿이 맞춰 둡니다(S15P31A406-345). 앱 차트가 넣는 `SPRING_DATASOURCE_URL`(`…?wrapperPlugins=`, 플러그인을 모두 끈 비밀번호 접속)과 Secret `app-db-<env>`의 비밀번호로 접속하고, 마이그레이션 Job(`GSCODE_DB_MIGRATE_ONLY=true`)은 웹 서버 없이 Flyway만 돌리고 끝납니다. 템플릿 변경 전에 만든 앱은 이 처리가 없어 Job이 600초 제한으로 실패하므로, 템플릿 README 「앱 전용 DB」와 같은 파일을 앱 저장소에 옮겨야 합니다. 템플릿 jar로 종료 코드를 직접 확인하려면 `GSCODE_TEMPLATE_APP_TEST=1 python -m unittest discover -s development-guardrail/tests/templates`(java·docker 필요)를 돌립니다.

| | 운영 EKS | 로컬 E2E |
| --- | --- | --- |
| 앱 DB 서버 | 공용 RDS(플랫폼 DB와 같은 인스턴스) | 루트 compose의 PostgreSQL 16 (호스트 `localhost:15432`, pod `host.docker.internal:15432`) |
| DB 제공 계정 `gscode_app_provisioner` | IAM 토큰 로그인, `rds_iam` ADMIN OPTION | **비밀번호 로그인**(`APP_DB_PROVISIONER_PASSWORD`), `rds_iam` 없음 |
| 앱 역할(`app-<ID>.dev-rw` 등) | `rds_iam`, Pod Identity | `WITH PASSWORD`(`APP_DB_LOCAL_PASSWORD_KEY`로 만든 역할 이름의 HMAC, 저장하지 않고 다시 계산) |
| pod가 받는 비밀번호 | 없음 | 배포 백엔드가 kubectl로 쓰는 Secret `app-db-dev`·`app-db-prod`(키 `rw-password`·`admin-password`) |
| 루트 Application `env.databaseServer` | `{host: <RDS 주소>, port: 5432, iam: true, region: us-east-2}` | `{host: host.docker.internal, port: <POSTGRES_PORT, 기본 15432>, iam: false}` |
| 남은 공간 확인 | CloudWatch `FreeStorageSpace` + 예약 | 예약 개수(최대 40개)만 셈 |
| 이전 공개 DB 백업 | 운영 관리 S3 버킷 | SeaweedFS 버킷 `gscode-ops-backup` |
| 크기 확인 단계(`sizeGuard`) | 배포 플랫폼 이미지(남은 일) | 비워 둠(Flyway만 돔) |

#### 켜기

1. 3절대로 루트 compose를 띄웁니다. 이미 있던 로컬 DB(볼륨)라면 [DB 변경](../02-architecture/db-changes/README.md) 0008·0009·0010·0011의 up SQL을 차례로 적용합니다(`app_database` 테이블이 있어야 합니다). 새로 만든 볼륨은 스키마 원본에 이미 들어 있습니다.
2. PostgreSQL 16 클라이언트 도구를 준비합니다(아래).
3. 준비 스크립트를 실행합니다. 여러 번 실행해도 결과가 같습니다.

   ```sh
   bash infra/k8s/local/app-db-setup.sh
   ```

   - `.env`에 앱 DB 키를 넣고 `APP_DB_ENABLED=true`로 바꿉니다. 비밀값(`APP_DB_PROVISIONER_PASSWORD`, `APP_DB_LOCAL_PASSWORD_KEY`)은 비어 있을 때만 무작위로 만들고 출력하지 않습니다. 이미 값이 있는 키는 그대로 둡니다.
   - DB 제공 계정을 만들거나 비밀번호를 `.env` 값으로 맞추고, PUBLIC의 `CONNECT`·`TEMP`를 회수합니다(아래 SQL). 앱 역할은 플랫폼 DB `gscode`·기본 DB `postgres`에 접속하지 못합니다. 로컬 플랫폼 계정 `gscode`는 superuser라 그대로 접속합니다.
   - `host.docker.internal:<POSTGRES_PORT>`로 DB 제공 계정 비밀번호 로그인을 확인합니다(컨테이너 안 `127.0.0.1`은 비밀번호 없이 붙어 확인이 되지 않음).
   - 공용 데이터 DB `gscode_data`(`APP_DB_SHARED_DATA_DATABASE`, [ADR 0041](../02-architecture/adr/0041-shared-data-database.md))와 소유 역할 `gscode_data_owner`, 예시 테이블 `sample_station_sales`(지어낸 값)를 만들고 DB 제공 계정이 읽기(`SELECT`)만 나눠 줄 수 있게 합니다(읽기 전용). 운영 관리 「데이터 소스」에 공용 PostgreSQL · 테이블명 `sample_station_sales` · 읽기를 등록하고 공개 승인하면 공개 pod가 `GSCODE_SHARED_DATA_URL`로 읽습니다(배포 정의 저장소 차트가 `sharedData`를 그려야 함). 확인용 pod는 접속하지 못합니다.
   - 개발용 샘플 DB `gscode_data_sample`(`SAMPLE_DATA_DATABASE`, [ADR 0056](../02-architecture/adr/0056-dev-sample-datasets.md))도 같은 모양·같은 예시 테이블(값은 「샘플 n호점」)로 만들고, 샘플 내려받기(DS-06) 파일을 둘 SeaweedFS 버킷 `gscode-sample-data`(`SAMPLE_DATA_BUCKET`·`SAMPLE_DATA_ENDPOINT`)를 만듭니다. 위 데이터 소스를 고른 개발 중인 앱은 공개 승인 전에도 확인용 pod가 `app-<ID>.dev-rw`로 샘플 DB를 읽습니다(배포 정의 저장소 차트가 `sharedData.env: dev`를 그려야 함, gscode-deploy-manifests !19). `GET /api/v1/data-sources/{id}/sample`은 열·미리보기와 CSV 내려받기 주소(SeaweedFS presigned URL)를 줍니다. Athena·오브젝트 스토리지 샘플은 로컬에 Athena가 없어 켜지 않습니다.
   - SeaweedFS에 백업 버킷(`APP_DB_BACKUP_BUCKET`, 기본 `gscode-ops-backup`)을 만들고, `pg_dump`·`pg_restore` 버전을 확인합니다.
4. 배포 백엔드를 다시 띄웁니다(4절). 로그에 `앱 DB 기능을 켭니다. auth=PASSWORD`가 나오면 켜진 것입니다. 꺼져 있으면 `앱 DB 기능이 꺼져 있습니다(APP_DB_ENABLED=false).`입니다.
5. 앱 pod까지 확인하려면 3-1절의 로컬 Kubernetes를 준비하고 `bash infra/k8s/local/bootstrap.sh`를 다시 실행합니다. 루트 Application(`gscode-bootstrap`)에 `env.databaseServer`가 들어갑니다. 배포 정의 저장소의 앱 DB 차트([gscode-deploy-manifests MR !10](https://lab.ssafy.com/gscode/gscode-deploy-manifests/-/merge_requests/10))가 내 `e2e/<사용자>` 브랜치에 병합돼 있어야 pod에 DB 환경 변수가 들어갑니다.

끄려면 `.env`의 `APP_DB_ENABLED=false`로 바꾸고 배포 백엔드를 다시 띄웁니다. 이미 만든 앱 DB·역할은 그대로 남습니다.

같은 compose(`gscode-local`)를 여러 worktree가 함께 쓰면 DB 제공 계정 비밀번호는 마지막에 스크립트를 실행한 worktree의 값입니다. 다른 worktree에서는 `APP_DB_PROVISIONER_PASSWORD`·`APP_DB_LOCAL_PASSWORD_KEY`를 같은 값으로 맞춥니다(값은 출력하지 않고 파일끼리 옮깁니다). 앱 역할 비밀번호는 다음 `prepareApp`이 `.env`의 키로 다시 맞춥니다.

#### `.env` 키

스크립트가 넣는 값입니다. 손으로 넣을 때는 [`.env.example`](../../../.env.example)의 「앱 전용 DB」 묶음 주석을 풀고 비밀값을 채웁니다. 빈 값을 적으면 기본값 대신 빈 값이 쓰이므로, 쓰지 않는 키는 주석으로 둡니다.

| 키 | 로컬 값 | 뜻 |
| --- | --- | --- |
| `APP_DB_ENABLED` | `true` | 기능 플래그(기본 `false`) |
| `APP_DB_AUTH` | `password` | 운영은 `iam` |
| `APP_DB_HOST`, `APP_DB_PORT` | `localhost`, `15432` | 배포 백엔드가 접속할 앱 DB 서버(`POSTGRES_PORT`와 같게) |
| `APP_DB_SHARED_DATA_DATABASE` | `gscode_data` | 회사 데이터를 두는 공용 데이터 DB(ADR 0041). 비우면 공용 데이터 권한을 주지 않음 |
| `APP_DB_PROVISIONER_PASSWORD` | 무작위 | DB 제공 계정 비밀번호(비밀값) |
| `APP_DB_LOCAL_PASSWORD_KEY` | 무작위(16자 이상) | 앱 역할 비밀번호(HMAC)를 만드는 키(비밀값) |
| `APP_DB_KUBE_CONTEXT` | `docker-desktop` | Secret `app-db-<env>`를 쓸 컨텍스트. 비우면 Secret을 쓰지 않음 |
| `APP_DB_BACKUP_BUCKET`, `APP_DB_BACKUP_ENDPOINT` | `gscode-ops-backup`, `http://localhost:18333` | 이전 공개 DB 백업(`backup/{앱 ID}/db/{DB 이름}.dump`) |
| `APP_DB_BACKUP_ACCESS_KEY`, `APP_DB_BACKUP_SECRET_KEY` | `${S3_ACCESS_KEY}`, `${S3_SECRET_KEY}` | SeaweedFS 키 참조 |
| `APP_DB_PG_BIN` | (PATH에 있으면 넣지 않음) | PostgreSQL 16 `pg_dump`·`pg_restore` 폴더 |

운영 값(`APP_DB_RDS_INSTANCE_ID`, `APP_DB_EKS_CLUSTER`, `APP_DB_CONNECT_ROLE_ARN`)은 로컬에서 넣지 않습니다([ADR 0035 15절](../02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md#15-앱-db-제공-모듈-작업-3-s15p31a406-343)).

#### PostgreSQL 16 클라이언트 도구

앱 DB 복제·백업·복원은 배포 백엔드가 `pg_dump`·`pg_restore`(16.x)를 직접 실행합니다. 배포 백엔드를 띄우는 PC에 설치합니다. 없어도 DB 만들기·지우기·쓰기 잠금은 되지만, 공개 DB를 복제하는 확인용 배포·공개 승인 전환·폐기 백업은 실패합니다.

- Windows: EDB의 PostgreSQL 16 설치 파일에서 「Command Line Tools」만 고릅니다. 폴더는 `C:/Program Files/PostgreSQL/16/bin`이고, PATH에 없으면 스크립트가 `APP_DB_PG_BIN`에 넣습니다.
- macOS: `brew install postgresql@16` 뒤 `APP_DB_PG_BIN=$(brew --prefix postgresql@16)/bin`
- 다른 버전(17 등)의 `pg_restore`는 쓰지 않습니다. 운영 이미지(`deployment/backend/Dockerfile`)에도 16이 들어 있습니다.

```sh
pg_restore --version                                       # PATH에 있을 때. pg_restore (PostgreSQL) 16.x
"C:/Program Files/PostgreSQL/16/bin/pg_restore" --version   # APP_DB_PG_BIN에 넣은 폴더일 때
```

#### DB 제공 계정 SQL (스크립트가 실행하는 것)

[DB 변경 0010 「운영 계정 SQL」](../02-architecture/db-changes/0010-2026-10-29-app-database.md#운영-계정-sql-마스터-계정-사람이-한-번)의 로컬판입니다. 로컬 superuser(`gscode`)로 실행하고, `rds_iam`과 `pgaudit.log`(로컬에 pgaudit 없음)는 뺍니다.

```sql
CREATE ROLE gscode_app_provisioner;   -- 없을 때만
ALTER ROLE gscode_app_provisioner WITH LOGIN CREATEDB CREATEROLE NOSUPERUSER PASSWORD '<APP_DB_PROVISIONER_PASSWORD>';
GRANT pg_signal_backend TO gscode_app_provisioner;
ALTER ROLE gscode_app_provisioner SET createrole_self_grant = 'set';
GRANT CONNECT ON DATABASE postgres TO gscode_app_provisioner;
REVOKE CONNECT, TEMP ON DATABASE gscode FROM PUBLIC;
REVOKE CONNECT, TEMP ON DATABASE postgres FROM PUBLIC;
GRANT SET ON PARAMETER temp_file_limit, log_min_duration_statement TO gscode_app_provisioner;
```

#### 확인

| 확인 | 기대 |
| --- | --- |
| `docker compose exec -T postgres psql -U gscode -d gscode -Atc "SELECT rolcreatedb, rolcreaterole, rolsuper FROM pg_roles WHERE rolname = 'gscode_app_provisioner'"` | `t\|t\|f` |
| `docker compose exec -T postgres psql -U gscode -d gscode -Atc "SELECT datname, datacl FROM pg_database WHERE datname IN ('gscode', 'postgres')"` | 두 DB의 ACL에 `=c/`·`=Tc/`(PUBLIC)가 없음 |
| 배포 백엔드 로그 | `앱 DB 기능을 켭니다. auth=PASSWORD host=localhost` |
| `kubectl --context docker-desktop -n argocd get application gscode-bootstrap -o jsonpath='{.spec.source.helm.valuesObject.env.databaseServer}'` | `{"host":"host.docker.internal","iam":false,"port":15432,"region":""}` |
| (확인용 배포 뒤) `kubectl --context docker-desktop -n app-<ID> get secret app-db-dev -o go-template='{{range $k, $v := .data}}{{$k}} {{end}}'` | `admin-password rw-password`(키 이름만 출력) |
| (확인용 배포 뒤) `kubectl --context docker-desktop -n app-<ID> get job` | `<release>-migrate`가 `Complete` |

- pod가 DB에 붙지 못하면 Secret `app-db-<env>`가 있는지(없으면 컨테이너가 `CreateContainerConfigError`로 기다림), `env.databaseServer.port`가 `POSTGRES_PORT`와 같은지 봅니다. 차트 기본 포트 5432는 로컬 compose 포트가 아닙니다.
- `docker compose down -v`로 DB를 지우면 DB 제공 계정·앱 DB도 사라집니다. 다시 띄운 뒤 스크립트를 다시 실행합니다. 앱 Namespace의 Secret `app-db-<env>`는 남지만 다음 `prepareApp`이 다시 씁니다.
- 크기 확인 단계를 로컬 클러스터에서 확인하려면 배포 백엔드 이미지를 로컬 Harbor에 올려 운영과 같은 명령([ADR 0035 4절](../02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md#4-마이그레이션))으로 `env.databaseServer.sizeGuard`에 넣습니다. 기본은 비워 둡니다.

## 3-2. 개발 규칙 저장소 (SeaweedFS, S15P31A406-169)

기존 SeaweedFS를 재사용하고, 규칙은 익명 읽기를 허용한 정적 앱 버킷과 분리합니다. 배포 백엔드와 운영 관리 백엔드가 같은 `.env` 값으로 지금 규칙(`rules/`)을 읽습니다. `.env`에 아래 값을 넣습니다. 기존 S3 키를 참조하므로 비밀값을 복사해 문서나 대화에 넣지 않습니다.

```dotenv
RULES_BUCKET=gscode-rules
RULES_ENDPOINT=http://localhost:18333
RULES_ACCESS_KEY=${S3_ACCESS_KEY}
RULES_SECRET_KEY=${S3_SECRET_KEY}
MCP_PORTAL_URL=https://gscode.localhost:5173
```

```powershell
.\gradlew.bat :deployment:publishRules
```

SeaweedFS는 버킷마다 볼륨을 7개씩 잡으므로 compose에서 볼륨 수 한도를 100개로 늘려 두었습니다. 이 설정 전에 띄운 환경에서 업로드가 500(`No writable volumes and no free volumes left`)으로 실패하면 `docker compose up -d --wait seaweedfs`로 SeaweedFS 컨테이너만 다시 만듭니다. 데이터 볼륨은 그대로 남습니다.

이 명령은 운영에서 master CI(`upload-rules`)가 하는 일과 같습니다([ADR 0040](../02-architecture/adr/0040-rules-from-git-separate-from-jenkins.md)). 지금 worktree의 Git 규칙(`development-guardrail/policies/`)을 모두 검증한 뒤 private 버킷 생성(없을 때만), 규칙 파일 덮어쓰기, 목록(`rules/manifest.json`) 교체, 목록에 없는 이전 파일 삭제 순서로 올립니다. 버전은 없고, 규칙을 고쳤으면 다시 실행합니다. 목록에 커밋을 남기려면 `"-PcommitSha=$(git rev-parse HEAD)"`를 붙입니다. 배포 백엔드는 5초 안에 새 규칙을 읽습니다. 이전 방식의 `current.json`·`policies/`가 버킷에 남아 있어도 읽지 않습니다.

앱 썸네일(PROJ-12~14, S15P31A406-261)도 이 버킷의 `thumbnails/<프로젝트 ID>/` 아래에 둡니다. 따로 넣을 값은 없고, 버킷이 있어야 올릴 수 있습니다(`publishRules`가 없으면 만듭니다). 이미 있는 로컬 DB에는 [DB 변경 0003](../02-architecture/db-changes/0003-2026-10-27-app-thumbnail.md)의 up SQL을 먼저 실행합니다. 앱 상세 「화면 미리보기」에서 PNG·JPG·WebP(2MB 이하)를 올리면 앱 스토어 카드와 「상세」 창에 보입니다.

확인용 배포 뒤 자동 촬영(ADR 0029)까지 보려면 3-1절 환경에서 `.env`에 `THUMBNAIL_CAPTURE_KEY`(32바이트 이상 난수, 인증 서버·배포 백엔드가 함께 읽음)와 `THUMBNAIL_HOST_RESOLVER_RULES=MAP *.gscode.localhost host.docker.internal`(Jenkins 촬영 컨테이너가 호스트의 Envoy Gateway를 찾게 함)을 넣고, 인증·배포 백엔드를 다시 띄우고 Jenkins 컨테이너를 다시 만듭니다(`docker compose up -d --build jenkins`). 처음 촬영할 때 Jenkins 호스트가 Playwright 이미지(약 2GB)를 받습니다. 확인용 배포가 Argo CD에 반영되면 20초 안에 Jenkins `gscode-thumbnail` Job이 돌고, 앱 상세 「화면 미리보기」에 자동 촬영 이미지가 보입니다. 직접 올린 이미지가 있으면 찍지 않습니다.

공유 `gscode-rules` 버킷에 올리면 같은 SeaweedFS를 쓰는 다른 worktree의 AI도 그 규칙을 받습니다. 혼자 확인할 때는 `RULES_BUCKET=gscode-rules-<이름>`처럼 다른 버킷을 쓰고, 그 버킷에 `publishRules`로 올립니다.

백엔드를 위 `.env`를 읽도록 실행한 뒤 로그인해 `GET /api/v1/rules?projectType=frontend`와 `GET /api/v1/rules/G-01`을 확인합니다. MCP 도구는 get_rules/get_rule이며 camelCase 입력을 씁니다. frontend에는 백엔드 전용 G-06·G-10이 없고 fullstack에는 있습니다. 저장소 장애는 빈 목록이 아니라 ERR-RULE-03이고, 규칙을 올리기 전의 빈 버킷은 ERR-RULE-06(규칙이 아직 준비되지 않음)입니다.

개발 배포는 개발 규칙과 상관이 없습니다. 규칙을 올리지 않아도 배포는 시작되고, Jenkins에 규칙 버전을 넘기지 않으며, Jenkins는 `infra/jenkins/ci/checks/`의 검사를 늘 실행합니다. 테스트는 `./gradlew :deployment:test`에서 임시 PostgreSQL·SeaweedFS 컨테이너로 검증하며 기존 로컬 DB·볼륨은 수정하지 않습니다.

## 4. 실행

저장소 루트에서 서버마다 PowerShell 창을 따로 엽니다. 세 `bootRun`을 동시에 띄워도 됩니다.

```powershell
$cfg = (Resolve-Path .env).Path.Replace('\', '/')

# 인증 서버
.\gradlew.bat :auth:bootRun "--args=--spring.profiles.active=local --spring.config.additional-location=file:${cfg}[.properties]"

# 배포 플랫폼 백엔드 (bootRun은 SPRING_PROFILES_ACTIVE가 없으면 local로 실행하므로 다른 프로필을 지정합니다)
.\gradlew.bat :deployment:bootRun "--args=--spring.profiles.active=e2e --spring.docker.compose.enabled=false --spring.config.additional-location=file:${cfg}[.properties]"

# 운영 관리 백엔드
.\gradlew.bat :ops:bootRun "--args=--server.port=18081 --spring.docker.compose.enabled=false --spring.config.additional-location=file:${cfg}[.properties]"

# 배포 프론트 (https://gscode.localhost:5173)
cd deployment/frontend; npm ci; npm run dev:https

# 운영 프론트 (https://admin.gscode.localhost:5174)
cd ops/frontend; npm ci; npm run dev:https

# 임시 로그인 페이지 (선택, https://localhost:5175)
cd tools/local-login; npm ci; npm run dev

# 앱 주소의 플랫폼 머리말 (선택, http://127.0.0.1:5176, 3-1절 로컬 Kubernetes에서 앱을 볼 때)
cd deployment/frontend; npm run dev:app-shell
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
| `https://localhost:8082/actuator/health`, `http://localhost:8080/actuator/health`, `http://localhost:18081/actuator/health` | 모두 200 |
| `https://gscode.localhost:5173`, `https://admin.gscode.localhost:5174` | 인증서 경고 없이 열림 |
| `https://localhost:8082/api/v1/auth/sso/login` | 켜진 Entra 등록 정보가 하나면 Microsoft 로그인 화면으로, 둘이면 포털 로그인 화면(버튼 두 개)으로 이동. 503이면 OIDC 값이 없음 |
| `http://localhost:8080/swagger-ui.html`, `http://localhost:18081/swagger-ui.html` | Authorize 버튼이 보임 |

API 문서(Swagger UI)는 기본으로 꺼져 있고 `bootRun`으로 띄울 때만 켜집니다(S15P31A406-573). 위 명령처럼 `./gradlew :<모듈>:bootRun`으로 띄우면 따로 설정할 것이 없습니다. 이미지(`java -jar`)로 띄운 서버에서 보려면 `SPRINGDOC_APIDOCS_ENABLED=true`, `SPRINGDOC_SWAGGERUI_ENABLED=true`를 넣습니다.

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

배포 프론트(https://gscode.localhost:5173)에 로그인해 화면이 있는 단계는 화면으로, 나머지는 Swagger UI로 진행합니다.
로컬 MCP(`http://localhost:8080/mcp`)는 브라우저 동의로 연결합니다([ADR 0020](../02-architecture/adr/0020-mcp-oauth-browser-consent.md)). `.env`에 `AUTH_MCP_ENABLED=true`, `MCP_RESOURCE_URL=http://localhost:8080/mcp`, `AUTH_MCP_PORTAL_URL=https://gscode.localhost:5173`을 넣고(`.env.example` 참고) 인증·배포 백엔드를 다시 띄웁니다. 이 키가 생기기 전에 만든 DB라면 `ai_tool` 타입과 `agent_client_connection` 테이블이 없으므로 `docker compose down -v`로 DB를 다시 만듭니다(공통 원본 `common/db/schema.sql`에 있습니다).

```sh
claude mcp add --transport http gscode-local http://localhost:8080/mcp
```

Claude Code에서 `/mcp` → `gscode-local` → Authenticate를 고르면 브라우저가 열립니다. 로그인하지 않았으면 포털 로그인을 거쳐 「AI 도구 연결」 동의 화면이 나오고, 동의하면 Claude Code가 토큰을 받아 스스로 갱신합니다. 연결된 도구는 포털 「설정 > AI 도구 연결」에서 보고 끊을 수 있습니다. Codex는 `codex mcp add gscode-local --url http://localhost:8080/mcp` 뒤 `codex mcp login gscode-local`로 연결합니다.

Codex에서 인증 서버의 OAuth 메타데이터 조회가 실패하지만 같은 주소가 브라우저나 curl에서는 200이면 로컬 CA 신뢰 설정도 확인합니다. Codex가 별도 CA 묶음을 쓰면 Windows에 등록한 mkcert 인증서를 자동으로 읽지 않을 수 있습니다. [공식 CA 설정](https://learn.chatgpt.com/docs/auth#custom-ca-bundles)에 따라 기존 CA 묶음에 로컬 공개 루트 CA를 더해 지정합니다. 인증서 검증은 끄지 않습니다.

아래는 Windows에서 기본 mkcert 경로를 사용하는 예입니다. 같은 PowerShell 창에서 로그인한 뒤 Codex를 실행해야 환경 변수가 적용됩니다. 실행 중인 Codex에서 새 대화만 열어서는 새 환경 변수가 반영되지 않습니다.

```powershell
$caBundlePath = Join-Path $env:TEMP 'gscode-codex-ca.pem'
$caContents = ''
if ($env:SSL_CERT_FILE -and (Test-Path -LiteralPath $env:SSL_CERT_FILE)) {
    $caContents = [System.IO.File]::ReadAllText($env:SSL_CERT_FILE)
}
$localCaPath = Join-Path $env:LOCALAPPDATA 'mkcert\rootCA.pem'
$localCaContents = [System.IO.File]::ReadAllText($localCaPath)
[System.IO.File]::WriteAllText($caBundlePath, $caContents + [Environment]::NewLine + $localCaContents, (New-Object System.Text.UTF8Encoding($false)))
$env:CODEX_CA_CERTIFICATE = $caBundlePath
codex mcp login gscode-local
codex
```

확인(2026-10-23, S15P31A406-169): 로컬 OAuth 로그인 후 Codex 진단 인터페이스로 실제 MCP 도구 19개를 불러왔습니다. `search_similar_projects(keyword=매출)`은 정상 응답·0건, `get_rules(projectType=fullstack)`은 `policy-v1.0` 규칙 10개, 같은 버전의 `get_rule(ruleId=G-01)`은 본문·예시·수정 안내를 반환했습니다. 이 확인에서는 프로젝트를 생성하지 않았으며, 실제 실패 배포를 대상으로 한 `get_failure_reason` 검증은 별도로 남아 있습니다.

플러그인의 기본 MCP 주소는 운영용입니다. 로컬 검증에서는 위에서 등록한 `gscode-local` 도구가 실제로 호출되는지 확인합니다. 스킬 설치와 MCP 인증 완료는 별도이며, 도구가 없을 때 파일을 읽은 결과를 MCP 응답으로 보지 않습니다.

기획 스킬은 "프로젝트 생성 없이 기획만 저장"을 요청해도 미정인 기능·디자인·자료를 질문한 뒤 저장해야 합니다. 질문 도중 같은 시작 문구를 다시 보내도 확인된 답을 유지하고 첫 미완료 질문부터 이어져야 하며 `create_project`는 호출하지 않습니다. 추천 항목을 임의로 선택해 첫 응답에서 저장하고 끝나면 실패입니다. 재진입과 명시적인 즉시 초안 저장의 구분은 [기획 회귀 시나리오](../../../development-guardrail/tests/gscode-plan/tests/agent-planning-ux.md#기획만-저장재진입-회귀-시나리오)로 실제 AI 대화에서 확인합니다.

Swagger의 Authorize에 넣을 토큰은 배포 프론트의 개발자 도구 Network 탭에서 `/api` 요청의 `Authorization` 헤더 값 중 "Bearer " 뒤를 복사합니다. 토큰은 5분마다 바뀌므로 401이 나면 다시 복사합니다.

| # | 단계 | 호출 | 기대 결과 |
| --- | --- | --- | --- |
| 1 | 로그인 | 배포 프론트 `/login` → 로그인 | Microsoft 로그인 후 `/auth/callback`을 거쳐 `/dashboard`로 이동하고, 헤더에 이름과 `현업자`가 보임 |
| 2 | 인증 확인 | 토큰 없이, 그리고 토큰을 넣고 `GET /api/v1/projects/domain-check?domain=<도메인>` | 토큰 없으면 401, 넣으면 200 |
| 3 | 프로젝트 등록 | Claude Code에서 로컬 MCP를 연결하고(아래) 기획 스킬 또는 `create_project` 도구로 등록. 대시보드의 「새 앱 만들기」는 안내 창만 엶 | `GITLAB_FORK_NAMESPACE`에 `<도메인>-<생성일시>` 저장소가 생기고, 내 회사 메일로 Developer 초대가 옴. 대시보드에 앱이 보임 |
| 4 | 저장소 권한 | GitLab에서 초대를 수락하고 저장소 설정 확인 | 내 권한이 Developer, 기본 브랜치에 Developer push·merge 허용, force push 막힘 |
| 5 | 개발 배포 | 화면 `/projects/{projectId}/dev-deploy` 또는 `POST /api/v1/projects/{projectId}/deployments/dev` (`gitRef`) | 배포 ID 반환, Jenkins에 `apps/<도메인>-<ID>` Job 생성. 3에서 앱 타입을 템플릿에 맞게(`frontend` → `STATIC_WEBSITE`, `fullstack` → `FE_BE`) 등록해야 Verify를 통과합니다 |
| 6 | 진행 상황 | `GET /api/v1/deployments/{deploymentId}/pipeline` | `QUEUED` → `IN_PROGRESS` → `SUCCEEDED`, 단계별 결과. 처음 빌드는 Gradle·npm 캐시를 채우느라 몇 분 걸림 |
| 7 | 웹훅 반영 | `GET /api/v1/projects/{projectId}` | `developImageName`이 `<IMAGE_REGISTRY>/apps/<앱 Job>@sha256:…`(로컬 Kubernetes를 쓰면 `host.docker.internal:18084/apps/…`). 화면의 버전은 `sha256:<앞 12자리>` |
| 8 | 공개 요청 | 화면 `/projects/{projectId}/publish` 또는 `POST /api/v1/projects/{projectId}/deployments/release` (`imageName`은 7의 값) | 공개 요청 ID 반환, 상태 `PENDING` |
| 9 | 권한 확인 | `DEVELOPER`인 채로 `POST /api/v1/approvals/{publishRequestId}/approve` | 403 (ERR-COMMON-03) |
| 10 | 승인 준비 | [5절](#5-역할-전환과-테스트-데이터)의 SQL로 요청자를 1로, 내 역할을 `REVIEWER`로 바꾸고 배포 프론트 새로고침 | 헤더와 `/account`에 `승인자` 표시 |
| 11 | 승인 | 화면 `/approvals` → 심사 화면에서 승인, 또는 `POST /api/v1/approvals/{publishRequestId}/approve` | 승인 처리, 프로젝트 상태 `OPERATING`. 앱 스토어(`/apps`)에 카드가 보임 |
| 11-1 | 같은 버전 재요청 | 승인 직후 확인용 배포 없이 앱 상세의 「전체 공개 요청하기」로 공개 범위만 바꿔 요청(또는 `request_release_deploy`를 같은 `imageName`으로 부름)하고 승인 | 공개 요청 화면에 「코드는 공개된 버전과 같습니다」 안내, 승인 목록 배지 「같은 버전」. 승인하면 200 `APPROVED`, 배포 정의 저장소에 새 커밋이 없고 운영 주소는 새 공개 범위로 열림(S15P31A406-423) |
| 12 | 관리자 화면 | 역할을 `ADMIN`으로 바꾸고 다시 로그인 → 운영 프론트 `https://admin.gscode.localhost:5174/apps`, `/data-sources`, `/templates`, `/users` | 로그인 후 운영 관리의 앱 관리로 이동, 전체 앱 목록(누르면 포털 앱 상세, 위치 표시 「앱 스토어」), 데이터 소스 등록·수정·삭제, 템플릿 설명·상태 수정(저장소 주소를 바꾸려면 GitLab 토큰 필요), 사용자 목록·역할 변경. 포털의 예전 주소 `/admin/apps`, `/admin/data-sources`, `/admin/users`는 `VITE_OPS_URL`이 있으면 운영 관리로 이동 |
| 13 | 운영 관리 | 운영 프론트(https://admin.gscode.localhost:5174) 화면, ops Swagger에 토큰을 넣고 호출 | 화면이 열림, 잘못된 토큰은 401 |
| 13-0 | 프로젝트 이관 | 앱 상세의 「이관」에서 서비스 주소·배포 방식을 바꿔 이관, 또는 `POST /api/v1/projects/{projectId}/transfer` | 201, 새 프로젝트 상세로 이동. 저장소 주소는 그대로이고 이름만 새 도메인, 이전 프로젝트의 두 주소는 404 |
| 13-1 | 앱 삭제 | 앱 상세 `/apps/{projectId}`의 「앱 삭제」에서 서비스 주소를 입력, 또는 `DELETE /api/v1/projects/{projectId}` | 204, 대시보드에서 사라짐. 배포 정의 저장소에 `deploy: <앱> 앱 삭제` 커밋, 두 주소가 404, SeaweedFS `gscode-static/<앱>/` 아래 파일이 없음, GitLab 저장소가 삭제 예약됨(GitLab 지연 삭제, 이름 뒤에 `-deletion_scheduled-…`). `app-{프로젝트 ID}` Namespace는 남음 |
| 13-2 | 앱 환경 변수 | `fullstack` 앱 상세의 「환경 변수」에서 일반 값·비밀정보 등록·수정·삭제, MCP `set_env_variable`로 일반 값 등록·`OPENAI_API_KEY` 같은 이름 거절 확인 | 비밀정보는 가려 보이고 다시 볼 수 없음, 확인용 pod가 다시 뜨고 `printenv`로 값 확인([3-1절 「앱 환경 변수」](#앱-환경-변수-s15p31a406-115)), 배포 정의에는 이름·버전만, 정적 앱은 안내만 |
| 13-3 | 서버 로그 | 백엔드가 있는 앱의 앱 상세 「서버 로그」 카드, 또는 MCP `get_app_logs(projectId, env=DEV)` | 로컬은 Loki가 없어 카드에 「로그 저장소가 준비되지 않아…」(ERR-LOG-03, 503)가 보이고, MCP는 다시 부르지 말라는 `hint`를 줌. 정적 앱은 API를 부르지 않고 안내만, 배포 없는 환경 버튼은 「아직 이 환경에 배포하지 않았습니다」 |
| 14 | 로그아웃 | 배포 프론트에서 로그아웃 | 로그인 화면으로 이동, 새로고침해도 로그인 상태가 아님 |
| 15 | 로그아웃 상태의 접근 | 로그아웃한 채 앱 주소, 없는 앱 주소, 포털의 없는 경로, 운영 프론트를 엶 | 모두 로그인 화면(404 안내도 보이지 않음). 앱 접근 인증을 켰을 때([3-1절](#3-1-로컬-kubernetes-배포-실행-환경)) |

- 앱 로그(13-3, LOG-01)는 배포 백엔드가 운영 관리 내부 API(INT-06)로 Loki를 묻습니다([ADR 0036](../02-architecture/adr/0036-app-logs-via-ops-internal-api.md)). 로컬 compose에는 Loki가 없어 `.env`의 `OPS_BASE_URL`·`DEPLOYMENT_OPS_INTERNAL_TOKEN`·`LOKI_URL`을 비워 두고, 그러면 「오류 없음」이 아니라 ERR-LOG-03으로 답합니다. 실제 로그까지 확인하려면 Loki를 따로 띄워 운영 관리 `LOKI_URL`에 넣고, 로컬 인증 서버로 `DEPLOYMENT_OPS_INTERNAL` 토큰을 발급해 두 백엔드의 `DEPLOYMENT_OPS_INTERNAL_TOKEN`에 같은 값으로, 배포 백엔드 `OPS_BASE_URL`에 `http://localhost:8081`(운영 관리 백엔드 주소)을 넣습니다. 로컬 Kubernetes에는 로그 수집기가 없으므로 Loki에는 직접 넣은 로그만 있습니다.
- 로그아웃한 토큰도 배포·운영 API는 만료(최대 5분)까지 통과시킵니다. 배포·운영은 서명·클레임만 검증하고, 운영에도 앞단의 세션 확인이 없어 운영과 같은 동작입니다. 알려진 위험이며 후속안은 [ADR 0008 「현재 상태」](../02-architecture/adr/0008-backend-multi-project-shared-jwt.md#현재-상태-2026-11-10)에 있습니다.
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
| AI 도구의 MCP 로그인 화면이 "AI 도구를 다시 연결해 주세요"(400)에서 멈춤 | 인증 서버 Redis가 비워져(재시작·초기화) 도구 등록이 사라졌는데 도구는 예전 등록으로 인가를 요청함 | Claude Code에서 `/mcp` → 해당 서버 → Clear authentication 뒤 Authenticate. 다른 도구도 저장한 인증 정보를 지우고 다시 연결 |
| 로그인이 자주 풀림 | 배포 프론트와 임시 로그인 페이지를 함께 써서 같은 리프레시 토큰을 동시에 사용 | 둘 중 하나만 사용 |
| 배포 실행이 502 | GitLab·Jenkins 설정 누락 | `.env`의 `GITLAB_*`, `JENKINS_*` 확인 |
| 파이프라인은 끝났는데 이미지가 기록되지 않음 | 웹훅 토큰 불일치, Jenkins가 호스트에 연결하지 못함 | `.env`의 `JENKINS_WEBHOOK_TOKEN`이 `${PLATFORM_WEBHOOK_TOKEN}`인지 확인, 배포 백엔드 로그의 `Jenkins 파이프라인 완료` 확인 |
| 5432에 다른 Postgres가 뜸 | 배포·운영을 실행할 때 모듈 compose가 동작 | 실행 명령에 `--spring.docker.compose.enabled=false` 확인 |
| 앱 pod가 `ImagePullBackOff`, 이벤트에 `registry-mirror:1273` | Kubernetes를 초기화해 노드의 Harbor 설정이 사라짐 | `bash infra/k8s/local/bootstrap.sh`를 다시 실행하고 `bash infra/k8s/local/check-harbor.sh`로 확인([자세히](local-k8s-harbor.md)) |
| 앱 주소가 열리지 않음 | 80·443번 포트를 다른 프로그램이 씀, Envoy Gateway가 뜨지 않음 | `netstat -ano \| grep -E ':(80\|443) '` 확인, `kubectl --context docker-desktop -n envoy-gateway-system get pods` |
| https 앱 주소가 TLS 연결에 실패하거나 Envoy Gateway의 `EXTERNAL-IP`가 `<pending>`, http(80)까지 막힘 | 다른 LoadBalancer Service가 호스트 443을 씀. 예전 `argocd-values.yaml`(`servicePortHttps` 기본 443)로 설치한 Argo CD가 대표적이고, 이때 Envoy 로드밸런서 컨테이너를 다시 만들면 443을 열지 못해 80도 열리지 않음 | `kubectl --context docker-desktop get svc -A | grep LoadBalancer`로 443을 연 Service 확인. Argo CD면 `bootstrap.sh`를 다시 실행(443을 연 `argocd-server` Service를 지우고 18443으로 다시 만듦). Service 포트만 바꾸면(`helm upgrade --set`, `kubectl patch`) Docker Desktop이 로드밸런서 컨테이너를 다시 만들지 않아 443이 풀리지 않으므로 Service를 지운 뒤 다시 만들어야 함 |
| https 앱 주소가 인증서 오류이거나 연결이 거부됨 | `.local-certs/gscode-localhost*.pem`이 없거나 `bootstrap.sh`를 다시 실행하지 않음 | 3-1절의 mkcert 명령으로 만들고 `bootstrap.sh` 다시 실행. `kubectl --context docker-desktop -n gscode-gateway get secret gscode-local-tls` |
| 앱 주소가 모두 503 | Envoy가 호스트의 인증 서버에 닿지 않음(인증 서버가 꺼짐, mkcert 루트 CA ConfigMap 없음, Backend API 꺼짐) | 인증 서버(8082)를 띄우고 `bootstrap.sh` 다시 실행. `kubectl --context docker-desktop -n gscode-gateway get backend auth -o yaml`의 상태 |
| 앱 주소가 모두 404·403(로그인 전에도) | 인증 서버를 `AUTH_APP_ACCESS_ENABLED=true` 없이 띄움 | `.env` 확인 후 인증 서버를 다시 띄움 |
| 로그인 후 중앙 인증 화면에서 404 | 앱이 배포되지 않았거나 멈춤 | 정상. 로그인한 사람에게만 404를 보여 줌 |
| 운영 프론트가 계속 포털 로그인으로 감 | `ops/frontend/.env.https.local`의 주소가 틀림, 인증 서버의 `AUTH_ALLOWED_ORIGINS`에 5174 없음 | 2절의 값 확인, 인증 서버 다시 띄움 |
| 운영 관리 앱 관리·데이터 소스가 404 또는 「서버에 연결하지 못했습니다」 | 개발 서버가 배포 플랫폼 API를 운영 백엔드로 넘김(`OPS_DEPLOYMENT_API_TARGET`이 18081), 배포 백엔드가 꺼짐 | `ops/frontend/.env.https.local`의 `OPS_DEPLOYMENT_API_TARGET=http://localhost:8080` 확인, 운영 프론트 다시 실행 |
| `*.gscode.localhost`를 찾지 못함 | 오래된 브라우저·도구가 `*.localhost`를 풀지 못함 | `curl -H 'Host: <도메인>.dev.gscode.localhost' http://localhost/`처럼 Host 헤더로 확인 |
| 커밋했는데 앱 주소가 404 | Argo CD가 아직 저장소를 다시 읽지 않음, 루트 Application이 다른 브랜치를 봄 | 1분 기다리거나 Argo CD 화면에서 Refresh. `.env`의 `DEPLOY_REPO_BRANCH`와 `kubectl --context docker-desktop -n argocd get application gscode-bootstrap -o jsonpath='{.spec.source.targetRevision}'` 비교 |
| 루트 Application이 `Unknown`, `repository not found` | Deploy Token이 없거나 만료됨 | 새 Deploy Token을 `.env`에 넣고 `bootstrap.sh` 다시 실행 |

## 8. 종료와 초기화

서버는 창을 닫거나 `Ctrl+C`로 끕니다. 백그라운드로 띄웠다면 포트를 쓰는 프로세스를 끝냅니다(Git Bash).

```sh
for p in 8082 8080 18081 5173 5174 5175 5176; do
  pid=$(netstat -ano | grep LISTENING | grep ":$p " | awk '{print $5}' | head -1)
  [ -n "$pid" ] && taskkill //PID $pid //F //T
done
```

| 목적 | 명령 | 결과 |
| --- | --- | --- |
| 잠깐 멈춤 | `docker compose stop` | 데이터 유지 |
| 끄기 | `docker compose down` | 컨테이너만 지움, DB·Jenkins 볼륨 유지 |
| 초기화 | `docker compose down -v` | DB와 Jenkins 볼륨까지 지움. 다음에 Jenkins 토큰을 다시 발급. 앱 전용 DB를 켰다면 `bash infra/k8s/local/app-db-setup.sh`도 다시 실행 |

Redis는 영속화하지 않으므로 인프라를 다시 띄우면 다시 로그인합니다. GitLab 테스트 그룹에 생긴 Fork는 직접 지웁니다.

로컬 Kubernetes(3-1절)는 compose와 따로 남습니다. 메모리를 돌려받으려면 Docker Desktop에서 Kubernetes를 끕니다. 다시 켜면 그대로 이어서 씁니다. 지우려면 아래를 실행합니다. Harbor의 이미지 저장 공간(PVC)은 남으므로 완전히 지우려면 `harbor` Namespace까지 지웁니다. 다음에 준비 스크립트를 실행하기 전에 `.env`의 `HARBOR_ROBOT_NAME`, `HARBOR_ROBOT_SECRET` 줄을 지웁니다.

```sh
kubectl --context docker-desktop delete -k infra/k8s/local
helm --kube-context docker-desktop uninstall argocd -n argocd
helm --kube-context docker-desktop uninstall eg -n envoy-gateway-system
helm --kube-context docker-desktop uninstall harbor -n harbor
kubectl --context docker-desktop delete namespace harbor argocd envoy-gateway-system
```

### 포털 안에서 배포 앱 확인 (S15P31A406-285)

실제 배포 정의 저장소의 포털 iframe 허용 차트가 로컬 `e2e/<사용자>` 브랜치에 반영되어야 합니다. 루트 Application의 `env.platformOrigin`은 `https://gscode.localhost:5173`, 백엔드 `SERVICE_URL_SCHEME`은 `https`로 맞추고, 기존 인증서·로그인 세션을 유지합니다. 대시보드나 앱 상세에서 본인의 확인용 앱을 플랫폼에서 열어(한 번 연 앱은 사이드바 「최근 방문」에서 다시 열 수 있음) 헤더·사이드바가 남고 본문에서 앱이 동작하는지 확인합니다. 다른 작업의 개발 서버는 종료하지 않습니다.

이전 `localhost` 포털과 앱 호스트는 서로 다른 사이트였습니다. 현재 [로컬 URL 컨벤션](local-domains.md)은 포털을 `https://gscode.localhost:5173`으로 맞춰 앱과 같은 HTTPS 사이트를 사용합니다. 인증을 끈 렌더링 확인과 실제 로그인·앱 표시 E2E를 구분하며 쿠키·JWT 정책은 완화하지 않습니다.
