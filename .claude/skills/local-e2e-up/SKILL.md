---
name: local-e2e-up
description: 이 저장소에서 사용자가 "E2E 환경 올려줘", "로컬 통합 테스트 서버 다 띄워줘", "프론트도 띄워줘", "auth 다시 띄워줘", "설정 바꿨으니 재시작해줘"처럼 말할 때 쓴다. 루트 compose(PostgreSQL·Redis·Jenkins)와 인증·배포·운영 백엔드, 배포·운영 프론트를 로컬에 띄우고 상태를 확인한다. 서버 하나만 다시 띄울 때도 쓴다.
---

# 로컬 E2E 환경 올리기

[로컬 통합 테스트 가이드](../../../docs/wiki/03-conventions/local-e2e.md)의 1~4절을 대신 실행한다. 명령은 저장소 루트의 Git Bash 기준이다.

## 반드시 지킬 것

- **비밀값을 출력하지 않는다.** `.env`, `.env.*.local.properties`를 `cat`하지 않는다. 값이 있는지는 키 이름과 길이만 확인한다.
- **기존 파일을 덮어쓰지 않는다.** `.env`와 설정 파일은 없을 때만 만든다. Jenkins 토큰을 다시 발급했을 때만 `JENKINS_API_TOKEN` 줄을 바꾼다.
- **Azure와 GitLab 값은 사용자가 파일에 직접 넣게 한다.** 메타데이터 URL, Entity ID, GitLab 토큰을 대화로 요청하지 않는다. 사용자가 원하면 대화로 받아도 된다.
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

### 2. 인프라

`.env`가 없으면 무작위 값으로 만든다.

```sh
test -e .env || sed -e "s/^POSTGRES_PASSWORD=\$/POSTGRES_PASSWORD=$(openssl rand -hex 16)/" \
  -e "s/^JENKINS_ADMIN_PASSWORD=\$/JENKINS_ADMIN_PASSWORD=$(openssl rand -hex 16)/" \
  -e "s/^JENKINS_PLATFORM_PASSWORD=\$/JENKINS_PLATFORM_PASSWORD=$(openssl rand -hex 16)/" \
  -e "s/^PLATFORM_WEBHOOK_TOKEN=\$/PLATFORM_WEBHOOK_TOKEN=$(openssl rand -hex 24)/" .env.example > .env
docker compose up -d --build --wait
```

### 3. 서버별 설정 파일

`.env.azure.local.properties`, `.env.deployment.local.properties`, `.env.ops.local.properties`가 없으면 가이드 3절의 내용으로 만든다.

- DB 비밀번호와 웹훅 토큰은 `.env`에서 읽어 넣는다.
- 키 경로에는 `pwd -W`로 얻은 저장소 절대 경로를 쓴다.
- `AUTH_SUCCESS_URL`은 배포 프론트의 콜백 `https://localhost:5173/auth/callback`으로 둔다. 사용자가 임시 로그인 페이지로 테스트하겠다고 하면 `https://localhost:5175/callback`으로 바꾼다.
- 아직 값이 없는 Azure 키(`AUTH_SAML_ENABLED`, `AUTH_SAML_METADATA_LOCATION`, `AUTH_SAML_ENTITY_ID`)와 GitLab 키(`GITLAB_TOKEN`, `GITLAB_FORK_NAMESPACE`)는 주석으로 남긴다. 빈 값으로 적으면 기본값 대신 빈 값이 쓰인다.

Jenkins API 토큰이 없거나 동작하지 않으면 새로 발급해 배포 설정 파일의 `JENKINS_API_TOKEN` 줄에 넣는다. `docker compose down -v` 뒤에는 항상 다시 발급해야 한다.

프론트 설정 파일이 없으면 만든다. `deployment/frontend/.env.https.local`에는 `VITE_AUTH_BASE_URL=https://localhost:8082`, `ops/frontend/.env.https.local`에는 `OPS_API_TARGET=http://localhost:8081`을 넣는다.

```sh
P=$(grep ^JENKINS_PLATFORM_PASSWORD= .env | cut -d= -f2)
JT=$(grep ^JENKINS_API_TOKEN= .env.deployment.local.properties | cut -d= -f2)
if [ "$(curl -s -o /dev/null -w '%{http_code}' -u gscode-platform:$JT http://localhost:8090/job/gscode-dispatch/api/json)" != 200 ]; then
  J=$(mktemp)
  CRUMB=$(curl -s -c $J -u gscode-platform:$P http://localhost:8090/crumbIssuer/api/json | sed -E 's/.*"crumb":"([^"]+)".*/\1/')
  JT=$(curl -s -b $J -u gscode-platform:$P -H "Jenkins-Crumb: $CRUMB" -X POST \
    http://localhost:8090/me/descriptorByName/jenkins.security.ApiTokenProperty/generateNewToken \
    --data-urlencode newTokenName=local-e2e | sed -E 's/.*"tokenValue":"([^"]+)".*/\1/')
  rm -f $J
  sed -i "s/^JENKINS_API_TOKEN=.*/JENKINS_API_TOKEN=$JT/" .env.deployment.local.properties
fi
```

Jenkins가 막 떴으면 `crumbIssuer`가 200이 될 때까지 기다린 뒤 발급한다.

### 4. 서버 실행

포트가 이미 사용 중이면 그 서버는 이미 떠 있는 것이므로 건너뛴다(`netstat -ano | grep LISTENING | grep ":8082 "`). 로그는 `/tmp/gscode-e2e/<서버>.log`에 남긴다. `nohup`으로 띄우면 이 대화가 끝나도 서버가 계속 돈다.

```sh
R=$(pwd -W); L=/tmp/gscode-e2e; mkdir -p $L
nohup ./gradlew :auth:bootRun "--args=--spring.profiles.active=local --spring.config.additional-location=file:$R/.env.azure.local.properties" > $L/auth.log 2>&1 &
nohup ./gradlew :deployment:bootRun "--args=--spring.profiles.active=e2e --spring.config.additional-location=file:$R/.env.deployment.local.properties" > $L/deployment.log 2>&1 &
nohup ./gradlew :ops:bootRun "--args=--spring.config.additional-location=file:$R/.env.ops.local.properties" > $L/ops.log 2>&1 &
(cd deployment/frontend && { test -d node_modules || npm ci; } && nohup npm run dev:https > $L/deployment-frontend.log 2>&1 &)
(cd ops/frontend && { test -d node_modules || npm ci; } && nohup npm run dev:https > $L/ops-frontend.log 2>&1 &)
# 임시 로그인 페이지는 사용자가 원할 때만: (cd tools/local-login && nohup npx vite > $L/local-login.log 2>&1 &)
```

각 백엔드 로그에서 `Started .* in`이 나올 때까지 기다린다. 배포 백엔드 로그의 `The following 1 profile is active`가 `local`이면 잘못 띄운 것이므로 다시 띄운다. `APPLICATION FAILED`나 `BUILD FAILED`가 보이면 그 부분을 읽고 원인을 알린다. 비밀값이 섞인 줄은 옮기지 않는다.

**서버 하나만 다시 띄울 때**(설정 파일을 고친 뒤): 그 포트의 프로세스를 `local-e2e-down` 스킬과 같은 방법으로 끝내고, 위 명령 중 해당 줄만 다시 실행한다.

### 5. 상태 확인과 보고

```sh
curl -s -o /dev/null -w "auth=%{http_code}\n" https://localhost:8082/actuator/health --ssl-no-revoke
curl -s -o /dev/null -w "deployment=%{http_code}\n" http://localhost:8080/actuator/health
curl -s -o /dev/null -w "ops=%{http_code}\n" http://localhost:8081/actuator/health
curl -s -o /dev/null -w "deployment-frontend=%{http_code}\n" https://localhost:5173/ --ssl-no-revoke
curl -s -o /dev/null -w "ops-frontend=%{http_code}\n" https://localhost:5174/ --ssl-no-revoke
curl -s -o /dev/null -w "sso/login=%{http_code}\n" https://localhost:8082/api/v1/auth/sso/login --ssl-no-revoke
```

- `sso/login`이 503이면 SAML 값이 없는 것이다. 302이면 로그인할 수 있다.
- GitLab 값이 있으면 토큰을 출력하지 않고 `https://lab.ssafy.com/api/v4/user`가 200인지 확인한다.

사용자에게는 서버별 주소와 상태를 표로 알리고, 아직 채워야 할 값(Azure, GitLab)과 파일 이름을 알린다. 로그인은 배포 프론트(https://localhost:5173)에서 시작한다는 점과, 가이드 6절 체크리스트를 안내한다.
