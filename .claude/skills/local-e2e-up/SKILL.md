---
name: local-e2e-up
description: 이 저장소에서 사용자가 "E2E 환경 올려줘", "로컬 통합 테스트 서버 다 띄워줘", "프론트도 띄워줘", "auth 다시 띄워줘", "설정 바꿨으니 재시작해줘", "로컬 쿠버네티스도 올려줘"처럼 말할 때 쓴다. 루트 compose(PostgreSQL·Redis·Jenkins·SeaweedFS)와 인증·배포·운영 백엔드, 배포·운영 프론트를 로컬에 띄우고 상태를 확인한다. 배포까지 확인할 때는 Docker Desktop Kubernetes에 Harbor·Argo CD·Envoy Gateway를 준비한다. 서버 하나만 다시 띄울 때도 쓴다.
---

# 로컬 E2E 환경 올리기

[로컬 통합 테스트 가이드](../../../docs/wiki/03-conventions/local-e2e.md)의 1~4절을 대신 실행한다. 명령은 저장소 루트의 Git Bash 기준이다.
설정은 저장소 루트의 `.env` 하나에 있다. Compose와 세 백엔드가 모두 이 파일을 읽는다.

## 반드시 지킬 것

- **비밀값을 출력하지 않는다.** `.env`를 `cat`하지 않는다. 값이 있는지는 키 이름과 길이만 확인한다.
- **기존 파일을 덮어쓰지 않는다.** `.env`와 프론트 설정 파일은 없을 때만 만든다. Jenkins 토큰을 다시 발급했을 때만 `.env`의 `JENKINS_API_TOKEN` 줄을 바꾼다.
- **Azure와 GitLab 값은 사용자가 `.env`에 직접 넣게 한다.** 메타데이터 URL, Entity ID, GitLab 토큰을 대화로 요청하지 않는다. 사용자가 원하면 대화로 받아도 된다.
- **`mkcert -install`은 동의를 받고 실행한다.** PC의 신뢰 저장소를 바꾸고 Windows 보안 확인 창이 뜬다.
- **배포 백엔드는 `--spring.profiles.active=e2e`로 띄운다.** 배포 모듈의 `bootRun`은 `SPRING_PROFILES_ACTIVE`가 없으면 `local`로 실행하고, `local`이면 JWT 대신 `X-Member-Id` 임시 인증이 되어 Bearer 요청이 모두 401이다.
- **다른 작업의 프로세스를 끄지 않는다.** 5173·5174 등 포트를 다른 worktree가 쓰고 있으면 사용자에게 알리고 어떻게 할지 묻는다.

## 진행 순서

### 1. 준비물 확인

```sh
docker info --format '{{.ServerVersion}}'; java -version 2>&1 | head -1; node -v
ls .local-certs   # localhost.pem, localhost-key.pem, jwt-public.pem, jwt-private.pem
```

- 인증서가 없으면 mkcert로 만든다. mkcert가 없으면 Windows는 `winget install --id FiloSottile.mkcert -e`로 설치한다. winget은 PowerShell에서 실행하고, 설치 직후 실행 파일은 `%LOCALAPPDATA%\Microsoft\WinGet\Links\mkcert.exe`에 있다.

  ```powershell
  mkcert -install
  mkcert -cert-file .local-certs/localhost.pem -key-file .local-certs/localhost-key.pem localhost 127.0.0.1 ::1
  ```

- JWT 키가 없으면 만든다. 이미 있으면 다시 만들지 않는다. 키를 바꾸면 기존 로그인이 모두 무효가 된다.

  ```sh
  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out .local-certs/jwt-private.pem
  openssl pkey -in .local-certs/jwt-private.pem -pubout -out .local-certs/jwt-public.pem
  ```

### 2. 설정 파일

`.env`가 없으면 `.env.example`에서 만든다. 비밀번호와 웹훅 토큰은 무작위 값으로, `<저장소>`는 저장소 절대 경로로 채운다.
아직 값이 없는 Entra 키와 GitLab 키는 주석으로 돌린다. Entra issuer가 비어 있으면 그 등록 정보는 꺼지고, issuer만 있고 Client ID/Secret이 비면 인증 서버가 뜨지 않는다.

```sh
R=$(pwd -W)
test -e .env || sed -e "s/^POSTGRES_PASSWORD=\$/POSTGRES_PASSWORD=$(openssl rand -hex 16)/"   -e "s/^REDIS_PASSWORD=\$/REDIS_PASSWORD=$(openssl rand -hex 16)/" \
  -e "s/^JENKINS_ADMIN_PASSWORD=\$/JENKINS_ADMIN_PASSWORD=$(openssl rand -hex 16)/" \
  -e "s/^JENKINS_PLATFORM_PASSWORD=\$/JENKINS_PLATFORM_PASSWORD=$(openssl rand -hex 16)/" \
  -e "s/^PLATFORM_WEBHOOK_TOKEN=\$/PLATFORM_WEBHOOK_TOKEN=$(openssl rand -hex 24)/" \
  -e "s/^S3_ACCESS_KEY=\$/S3_ACCESS_KEY=gscode$(openssl rand -hex 6)/" \
  -e "s/^S3_SECRET_KEY=\$/S3_SECRET_KEY=$(openssl rand -hex 24)/" \
  -e "s/^HARBOR_ADMIN_PASSWORD=\$/HARBOR_ADMIN_PASSWORD=$(openssl rand -hex 12)/" \
  -e "s#<저장소>#$R#g" \
  -e 's/^\(AUTH_OIDC_\(DEV\|CORP\)_\(ISSUER_URI\|CLIENT_ID\|CLIENT_SECRET\)\|GITLAB_TOKEN\|GITLAB_FORK_NAMESPACE\)=/#\1=/' \
  .env.example > .env
```

- `.env`가 이미 있는데 `S3_ACCESS_KEY`, `S3_SECRET_KEY`, `HARBOR_ADMIN_PASSWORD`, `REDIS_PASSWORD` 줄이 없으면(이 키들이 생기기 전에 만든 `.env`) 무작위 값으로 줄을 덧붙인다. 이미 있는 줄은 바꾸지 않는다.
- `AUTH_REDIS_PASSWORD` 줄이 없으면 `AUTH_REDIS_PASSWORD=${REDIS_PASSWORD}`를 덧붙인다. 없으면 Redis가 비밀번호를 요구해(S15P31A406-547) 인증 서버의 로그인·세션 API가 Redis 오류(503)로 실패한다. 이미 떠 있던 비밀번호 없는 Redis는 `docker compose up -d --wait redis`로 다시 만든다(로그인 세션은 사라진다).
- `AUTH_LOGIN_STATE_KEY`(Entra 로그인 진행 정보 JWE 쿠키 키, ADR 0059)는 비어 있어도 된다. 로컬 인증 서버는 하나라 기동할 때 만든 임시 키로 로그인이 이어진다. 줄이 없으면 덧붙이지 않는다.
- `AUTH_SUCCESS_URL`은 배포 프론트의 콜백 `https://gscode.localhost:5173/auth/callback`이다. 사용자가 임시 로그인 페이지로 테스트하겠다고 하면 `https://localhost:5175/callback`으로 바꾼다.
- 프론트 설정 파일이 없으면 만든다. `deployment/frontend/.env.https.local`에는 `VITE_AUTH_BASE_URL=https://auth.gscode.localhost`, `VITE_OPS_URL=https://admin.gscode.localhost:5174`, `ops/frontend/.env.https.local`에는 `OPS_API_TARGET=http://localhost:18081`, `OPS_DEPLOYMENT_API_TARGET=http://localhost:8080`, `VITE_AUTH_BASE_URL=https://auth.gscode.localhost`, `VITE_PORTAL_URL=https://gscode.localhost:5173`을 넣는다. 운영 프론트 파일이 이미 있는데 `VITE_AUTH_BASE_URL`·`VITE_PORTAL_URL` 줄이 없으면 덧붙인다(운영 관리 로그인 확인, S15P31A406-253). 배포 프론트 파일에 `VITE_OPS_URL` 줄이 없어도 덧붙인다(내 정보의 운영 관리 버튼, S15P31A406-264). 운영 프론트 파일에 `OPS_DEPLOYMENT_API_TARGET` 줄이 없으면 덧붙인다(운영 관리 앱 관리·데이터 소스가 부르는 배포 플랫폼 API, S15P31A406-306. 비워도 기본값 8080이지만 명시한다).
- 로컬 Kubernetes에서 앱 접근 인증을 켤 때(문서 3-1절)는 `.local-certs/gscode-localhost.pem`·`gscode-localhost-key.pem`이 없으면 사용자에게 3-1절의 mkcert 명령을 안내한다. 인증서·키 파일 내용은 읽지 않는다.

### 3. 인프라

```sh
docker compose up -d --build --wait
```

Jenkins API 토큰이 없거나 동작하지 않으면 새로 발급해 `.env`의 `JENKINS_API_TOKEN` 줄에 넣는다. `docker compose down -v` 뒤에는 항상 다시 발급해야 한다. Jenkins가 막 떴으면 `crumbIssuer`가 200이 될 때까지 기다린 뒤 발급한다.

```sh
P=$(grep ^JENKINS_PLATFORM_PASSWORD= .env | cut -d= -f2)
JT=$(grep ^JENKINS_API_TOKEN= .env | cut -d= -f2)
if [ "$(curl -s -o /dev/null -w '%{http_code}' -u gscode-platform:$JT http://localhost:8090/job/gscode-dispatch/api/json)" != 200 ]; then
  J=$(mktemp)
  CRUMB=$(curl -s -c $J -u gscode-platform:$P http://localhost:8090/crumbIssuer/api/json | sed -E 's/.*"crumb":"([^"]+)".*/\1/')
  JT=$(curl -s -b $J -u gscode-platform:$P -H "Jenkins-Crumb: $CRUMB" -X POST \
    http://localhost:8090/me/descriptorByName/jenkins.security.ApiTokenProperty/generateNewToken \
    --data-urlencode newTokenName=local-e2e | sed -E 's/.*"tokenValue":"([^"]+)".*/\1/')
  rm -f $J
  sed -i "s/^JENKINS_API_TOKEN=.*/JENKINS_API_TOKEN=$JT/" .env
fi
```

### 3-1. 로컬 Kubernetes (배포까지 확인할 때만)

사용자가 배포·앱 주소까지 확인하겠다고 하거나 "쿠버네티스도"라고 하면 준비한다. 메모리를 약 2GB 더 쓰고 처음에는 몇 분 걸리므로, 요청이 없으면 건너뛰고 보고 때 이런 단계가 있다고만 알린다.

```sh
kubectl --context docker-desktop get nodes   # 실패하면 Docker Desktop 설정에서 Kubernetes를 켜 달라고 알린다
bash infra/k8s/local/bootstrap.sh
```

- 스크립트는 여러 번 실행해도 된다. Harbor 로봇 계정을 만들면 `.env`의 `HARBOR_ROBOT_NAME`, `HARBOR_ROBOT_SECRET`에 넣는다. 이 값을 출력하지 않는다.
- `.env`에 `DEPLOY_REPO_URL`, `DEPLOY_REPO_BRANCH`, `DEPLOY_REPO_READ_USERNAME`, `DEPLOY_REPO_READ_TOKEN`이 있으면 배포 정의 저장소를 연결하고 루트 Application(`gscode-bootstrap`)을 만든다. 없으면 건너뛰고, 사용자에게 가이드 3-1절 3번(브랜치 `e2e/<사용자>`와 Deploy Token)을 안내한다. Deploy Token을 대화로 요청하지 않는다.
- 실제 Jenkins 파이프라인으로 Harbor·SeaweedFS까지 확인하려면 `.env`에 `.env.example`의 "Jenkins 파이프라인(S15P31A406-52)" 묶음이 풀려 있어야 한다(`IMAGE_REGISTRY=host.docker.internal:18084` 등). 없으면 사용자에게 알리고, 넣은 뒤 `docker compose up -d --build`로 Jenkins를 다시 만든다. 순서는 가이드 3-1절 "실제 파이프라인으로"를 따른다.
- 스크립트는 배포 플랫폼이 Application을 읽을 Argo CD 토큰도 발급해 `.env`의 `ARGOCD_BASE_URL`, `ARGOCD_TOKEN`에 넣는다(없을 때만). 배포 백엔드는 이 값과 `DEPLOY_REPO_URL`, `DEPLOY_REPO_BRANCH`가 있으면 웹훅·승인 때 배포 정의를 커밋한다. 배포 백엔드가 이미 떠 있었다면 다시 띄워야 새 값을 읽는다.
- 다른 컨텍스트(운영 EKS 등)에는 실행하지 않는다. 스크립트는 `docker-desktop` 컨텍스트만 쓴다.
- 끝나면 `bash infra/k8s/local/check-harbor.sh`로 노드가 Harbor 이미지를 받는지 확인한다. 실패하면 `local-k8s-harbor-check` 스킬의 표대로 고친다.

### 3-2. 앱 전용 DB (켜 달라고 할 때만)

사용자가 "앱 DB 켜줘", "앱 전용 DB까지 확인"처럼 말하거나 `.env`에 `APP_DB_ENABLED=true`가 있으면 준비한다. 기능 플래그 `APP_DB_ENABLED`는 기본 `false`이고, 요청이 없으면 건너뛰고 보고 때 이런 단계가 있다고만 알린다. 자세한 내용은 가이드 3-1절 「앱 전용 DB」에 있다.

```sh
docker compose exec -T postgres psql -U gscode -d gscode -Atc "SELECT to_regclass('public.app_database')"   # 비어 있으면 DB 변경 0008~0011 up이 안 된 것
bash infra/k8s/local/app-db-setup.sh
```

- `app_database`가 없으면 가이드대로 [DB 변경](../../../docs/wiki/02-architecture/db-changes/README.md)의 up SQL을 적용해야 한다. 로컬 DB의 스키마를 바꾸므로 사용자에게 알리고 동의를 받은 뒤 0008부터 차례로 적용한다.
- 스크립트는 루트 compose의 PostgreSQL에 DB 제공 계정 `gscode_app_provisioner`(비밀번호 로그인, `rds_iam` 없음)를 만들고 PUBLIC `CONNECT`를 회수하며, SeaweedFS 백업 버킷을 만들고, `.env`의 `APP_DB_*` 키를 채운 뒤 `APP_DB_ENABLED=true`로 바꾼다. 비밀값(`APP_DB_PROVISIONER_PASSWORD`, `APP_DB_LOCAL_PASSWORD_KEY`)은 출력하지 않는다.
- 스크립트가 `pg_dump`·`pg_restore` 16.x가 없다고 하면 사용자에게 알린다. 설치(EDB 설치 파일의 「Command Line Tools」)는 PC를 바꾸므로 사용자가 하게 하고, 설치 뒤 스크립트를 다시 실행하면 `APP_DB_PG_BIN`을 채운다. 없어도 백엔드는 뜨지만 복제·백업·복원이 실패한다.
- 비밀번호 로그인 확인에서 멈추면 다른 worktree가 같은 compose에 다른 `APP_DB_PROVISIONER_PASSWORD`를 넣은 것이다. 어느 worktree 값으로 맞출지 사용자에게 묻는다.
- 3-1을 했다면 `bash infra/k8s/local/bootstrap.sh`를 다시 실행해 루트 Application에 `env.databaseServer`(`host.docker.internal`, `POSTGRES_PORT`, `iam: false`)를 넣는다.
- 배포 백엔드가 이미 떠 있었다면 다시 띄운다. 끄려면 `.env`의 `APP_DB_ENABLED=false`로 바꾸고 배포 백엔드를 다시 띄운다.

### 4. 서버 실행

포트가 이미 사용 중이면 그 서버는 이미 떠 있는 것이므로 건너뛴다(`netstat -ano | grep LISTENING | grep ":8082 "`). 로그는 `/tmp/gscode-e2e/<서버>.log`에 남긴다. `nohup`으로 띄우면 이 대화가 끝나도 서버가 계속 돈다.

```sh
R=$(pwd -W); L=/tmp/gscode-e2e; mkdir -p $L; C="--spring.config.additional-location=file:$R/.env[.properties]"
nohup ./gradlew :auth:bootRun "--args=--spring.profiles.active=local $C" > $L/auth.log 2>&1 &
nohup ./gradlew :deployment:bootRun "--args=--spring.profiles.active=e2e --spring.docker.compose.enabled=false $C" > $L/deployment.log 2>&1 &
nohup ./gradlew :ops:bootRun "--args=--server.port=18081 --spring.docker.compose.enabled=false $C" > $L/ops.log 2>&1 &
(cd deployment/frontend && { test -d node_modules || npm ci; } && nohup npm run dev:https > $L/deployment-frontend.log 2>&1 &)
(cd ops/frontend && { test -d node_modules || npm ci; } && nohup npm run dev:https > $L/ops-frontend.log 2>&1 &)
# 임시 로그인 페이지는 사용자가 원할 때만: (cd tools/local-login && nohup npx vite > $L/local-login.log 2>&1 &)
```

각 백엔드 로그에서 `Started .* in`이 나올 때까지 기다린다. 배포 백엔드 로그의 `The following 1 profile is active`가 `local`이면 잘못 띄운 것이므로 다시 띄운다. 3-2를 했다면 배포 백엔드 로그에 `앱 DB 기능을 켭니다. auth=PASSWORD`가 있는지 본다(`APP_DB_HOST가 필요합니다` 같은 기동 실패는 `.env`의 `APP_DB_*` 키가 빈 것이다). `APPLICATION FAILED`나 `BUILD FAILED`가 보이면 그 부분을 읽고 원인을 알린다. 비밀값이 섞인 줄은 옮기지 않는다.

**서버 하나만 다시 띄울 때**(`.env`를 고친 뒤): 그 포트의 프로세스를 `local-e2e-down` 스킬과 같은 방법으로 끝내고, 위 명령 중 해당 줄만 다시 실행한다. Compose 값을 고쳤다면 `docker compose up -d`도 다시 실행한다.

### 5. 상태 확인과 보고

```sh
curl -s -o /dev/null -w "auth=%{http_code}\n" https://localhost:8082/actuator/health --ssl-no-revoke
curl -s -o /dev/null -w "deployment=%{http_code}\n" http://localhost:8080/actuator/health
curl -s -o /dev/null -w "ops=%{http_code}\n" http://localhost:18081/actuator/health
curl -s -o /dev/null -w "deployment-frontend=%{http_code}\n" https://gscode.localhost:5173/ --ssl-no-revoke
curl -s -o /dev/null -w "ops-frontend=%{http_code}\n" https://admin.gscode.localhost:5174/ --ssl-no-revoke
curl -s -o /dev/null -w "sso/login=%{http_code}\n" https://localhost:8082/api/v1/auth/sso/login --ssl-no-revoke
```

- `sso/login`이 503이면 Entra OIDC 값이 없는 것이다. 302이면 로그인할 수 있다(켜진 등록 정보가 하나면 `/oauth2/authorization/entra-dev` 등으로, 둘이면 포털 `/login`으로 간다).
- 3-1을 했다면 `http://localhost:18084/api/v2.0/ping`(Harbor), `http://localhost:18085/healthz`(Argo CD)가 200이고, `http://nothing.gscode.localhost/`가 404(Envoy Gateway가 응답)인지 확인한다.
- GitLab 값이 있으면 토큰을 출력하지 않고 `https://lab.ssafy.com/api/v4/user`가 200인지 확인한다.

사용자에게는 서버별 주소와 상태를 표로 알리고, 아직 채워야 할 값(Azure, GitLab)이 있으면 `.env`의 키 이름을 알린다. 로그인은 배포 프론트(https://gscode.localhost:5173)에서 시작한다는 점과, 가이드 6절 체크리스트를 안내한다.
