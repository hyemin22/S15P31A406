# GSCode 포팅 매뉴얼

> **초안** · 작성일: 2026-11-13 · 보완일: 2026-11-16 · 소스 기준 커밋: `fa64902b0df8` (`develop`)
>
> 현재 저장소의 빌드 파일, 실행 설정, Dockerfile, 인프라 코드와 기존 실행 문서를 대조해 작성했습니다. 신규 환경 구축·애플리케이션 빌드·단위/통합 테스트·운영 배포는 실행하지 않았습니다. 문서 구조·명령 구문·최초 기동용 Helm 렌더링 검사와 실제 환경 검증을 구분하며, 최종 인수인계 전에 대상 환경의 실행 결과를 기록해야 합니다.

관련 이슈: `S15P31A406-588` (포팅 매뉴얼 작성)

## 실행 방식 먼저 확인

**GSCode 운영 서비스는 Docker 이미지로 빌드해 EKS의 컨테이너로 실행합니다.** 운영 서버에서 `gradlew bootRun`을 실행하는 방식이 아닙니다. 운영 환경 설치·배포는 **11절**, Docker 이미지 빌드 명령은 **11.3절**을 따릅니다.

| 구분 | 실행 방식 | 읽을 부분 |
| --- | --- | --- |
| 운영 설치·이관 | Dockerfile로 이미지 빌드 → ECR → Argo CD·EKS. 백엔드는 컨테이너의 `java -jar`, 프론트는 Nginx로 실행 | 11절 |
| 플랫폼 개발자의 로컬 통합 실행 | 루트 Docker Compose로 공용 인프라 실행 + 호스트에서 `gradlew bootRun`과 Vite 실행 | 3~10절 |

루트 `compose.yml`에는 플랫폼 백엔드 3개·프론트엔드 2개를 함께 실행하는 서비스 정의가 없습니다. 아래 로컬 `bootRun` 명령은 현재 저장소에 있는 개발 절차를 설명합니다. `gradlew`는 Gradle 실행 스크립트이고 `.gradle/`는 빌드 캐시 폴더입니다. Dockerfile도 빌드 단계에서 Gradle로 JAR를 만들지만, 최종 백엔드 컨테이너는 JRE와 JAR로 실행합니다.

## 읽는 순서

| 목적 | 진행 순서 | 완료 기준 |
| --- | --- | --- |
| 새 운영 환경 설치 | 11.2절 순서 → 11.5절 최초 기동 설정 → 11.6절 DB → 인증·포털 기동 → 10.3절 최초 관리자 → 11.7절 서비스 토큰 → 나머지 기능 기동 | DB·Secret·Argo CD 상태와 기능별 인수 검사 통과 |
| 개발 PC에서 플랫폼 실행 | 3~7절 준비·실행 → 10.3절 최초 관리자 → 필요한 8절 기능 → 9~10절 검사 | 실제 로그인과 권한별 화면·API 확인 |
| 로컬에서 사용자 앱까지 배포 | 위 로컬 실행 + 6절 파이프라인 연동 → 8절 규칙·앱 DB → 10.2절 배포 흐름 | 확인용·공개 앱 주소에서 실제 화면 확인 |
| 기존 환경 이관 | 2.2절 인계 자료 + 11.2절 기존 DB 분기 + 12절 데이터 보존 | 복원 검증과 서비스 전환·복구 절차 확인 |

로컬 시드와 최초 관리자 지정 SQL은 새 환경의 준비 절차입니다. 기존 운영 환경에서는 현재 관리자와 DB 적용 이력을 확인한 뒤 필요한 단계만 진행합니다.

## 1. 목적과 적용 범위

다른 개발 PC 또는 서버에서 GSCode의 인증 서버, 배포 플랫폼, 운영 관리 모듈을 설치·실행하고 배포 환경을 구성하는 절차입니다.

| 범위 | 구성 | 필요한 외부 연동 |
| --- | --- | --- |
| 로컬 통합 실행 | Docker Compose의 DB·Redis·Jenkins·SeaweedFS + 호스트의 백엔드 3개·프론트엔드 2개 | 실제 SSO는 Entra 앱 등록 정보, 프로젝트 생성은 GitLab 권한 필요 |
| 로컬 앱 배포 | Docker Desktop Kubernetes + Harbor·Argo CD·Envoy Gateway·정적 게이트웨이 | 별도 배포 정의 저장소와 개인별 테스트 브랜치 필요 |
| 운영 환경 이관 | AWS EKS·ECR·RDS·S3·SSM·ALB + Jenkins·모니터링 서버 | AWS·DNS·Entra·GitLab·외부 LLM 등 대상 환경의 권한·설정 필요 |

3~10절의 플랫폼 로컬 개발 절차는 Windows PowerShell과 Docker Desktop의 WSL2 Linux 엔진을 기준으로 합니다. `bash` 명령은 Git Bash에서 실행합니다. 이 로컬 절차에서는 백엔드를 호스트에서 실행하고 루트 Compose로 공용 인프라를 실행합니다. 운영 컨테이너 설치·이관은 11절을 따릅니다.

실제 SSO에 쓰는 `https://auth.gscode.localhost`도 로컬 Gateway를 거치므로, 이 매뉴얼의 도메인 구성으로 로그인하려면 6절의 로컬 Kubernetes가 필요합니다. Compose만 실행해도 전체 플랫폼 화면이 뜨는 구성은 아닙니다.

## 2. 소스와 함께 인계할 항목

### 2.1 저장소 구성

| 경로 | 역할 |
| --- | --- |
| [`auth/`](../auth/README.md) | Entra OIDC 로그인, 플랫폼 JWT 발급, Redis 인증 세션 |
| [`deployment/backend/`](../deployment/backend/README.md) | 프로젝트·배포·공개 심사·GitLab/Jenkins 연동, `/mcp` |
| `deployment/frontend/` | 배포 포털과 사용자 앱의 플랫폼 머리말 |
| [`ops/backend/`](../ops/backend/README.md), `ops/frontend/` | 운영 관리 API와 관리자 화면 |
| `common/` | JWT 검증, 규칙 저장, 알림 웹훅, 공통 DB 스키마 |
| `rag/` | 정책 검색·기획서 보안 검토 라이브러리. 배포 백엔드에 포함되며 독립 서버로 실행하지 않음 |
| [`development-guardrail/`](../development-guardrail/README.md) | GSCode 플러그인, 정책, 표준 템플릿, 로컬 검사 |
| `infra/` | Terraform, Ansible, Jenkins, Kubernetes, Helm |
| [`compose.yml`](../compose.yml), [`.env.example`](../.env.example) | 플랫폼 로컬 통합 인프라와 설정 항목 |
| [`tools/start-launcher/`](../tools/start-launcher/README.md) | 사용자 PC용 시작 도우미. 플랫폼 개발 서버 기동과 별도 |

백엔드 Gradle 모듈 이름은 디렉터리와 다릅니다. 예를 들어 `deployment/backend`는 `:deployment`, `ops/backend`는 `:ops`입니다. Gradle 명령은 저장소 루트에서 실행합니다.

### 2.2 별도로 확보할 자료

이 저장소만 복사해서 운영 환경 전체를 재현할 수는 없습니다. 다음 항목도 인계합니다.

- **배포 정의 저장소 `gscode-deploy-manifests`**: 사용자 앱 차트, 앱별 release·routing, 플랫폼 이미지 태그 값. 접근 권한과 로컬 테스트 브랜치를 준비합니다.
- **표준 템플릿 저장소**: 플랫폼이 Fork하는 정적 앱·fullstack 템플릿. 원본은 이 저장소의 `development-guardrail/templates/`이며 대상 GitLab과 템플릿 등록 정보가 일치해야 합니다.
- **설정과 권한**: Entra 앱 등록, GitLab·Jenkins·Argo CD 토큰, AWS IAM·SSM, DNS 관리 권한. 비밀값은 승인된 보관 경로로 전달합니다.
- **기존 서비스 이관 시 데이터**: 플랫폼 DB와 앱별 DB 백업, 정적 파일·규칙·첨부·백업 등 S3 객체, 필요한 이미지와 Jenkins 설정. 신규 설치와 기존 데이터 복원을 구분합니다.

## 3. 실행 환경과 버전

아래는 작성 시점의 **저장소 설정값**입니다. 대상 서버의 실제 설치 버전은 별도로 확인합니다.

| 구분 | 기준 | 확인한 소스 |
| --- | --- | --- |
| JDK | 21 | [`build.gradle.kts`](../build.gradle.kts), 백엔드 Dockerfile |
| Kotlin / Spring Boot | 2.3.21 / 4.1.2 | `build.gradle.kts` |
| Gradle | 9.8.1, Wrapper 사용 | [`gradle-wrapper.properties`](../gradle/wrapper/gradle-wrapper.properties) |
| Node.js / npm | 팀 기준 Node 24 LTS, 24.12.0 이상 / npm 11.x | 프론트 `package.json`, [개발 환경](../docs/wiki/03-conventions/dev-environment.md) |
| Vue / Vue Router / Pinia | 3.5.44 / 5.4.0 / 4.1.0 | 두 프론트의 `package-lock.json` |
| TypeScript / Vite / Vitest | 6.0.3 / 8.3.4 / 4.1.11 | 두 프론트의 `package-lock.json` |
| 로컬 PostgreSQL | 16, 이미지 `pgvector/pgvector:0.8.1-pg16` | `compose.yml` |
| Redis / SeaweedFS | `redis:7.4-alpine` / `chrislusf/seaweedfs:4.48` | `compose.yml` |
| Jenkins | `jenkins/jenkins:2.580.1-lts-jdk21` | [`infra/jenkins/Dockerfile`](../infra/jenkins/Dockerfile) |
| 프론트 실행 이미지 | `public.ecr.aws/nginx/nginx-unprivileged:1.30.7-alpine` | 두 프론트의 Dockerfile |
| 로컬 Helm 차트 | Harbor 1.19.4 / Envoy Gateway 1.9.2 / Argo CD 10.10.5 | [`local/bootstrap.sh`](../infra/k8s/local/bootstrap.sh). 애플리케이션 버전과 구분 |
| 운영 IaC | Terraform ≥ 1.10, AWS Provider `~> 6.0` | [`versions.tf`](../infra/terraform/platform/versions.tf) |
| 운영 EKS | Kubernetes 기본값 1.36, AWS 리전 기본값 `us-east-2` | [`variables.tf`](../infra/terraform/platform/variables.tf). 실제 클러스터 상태 미조회 |

추가 도구는 Git, Docker Desktop, Docker Compose v2, mkcert, OpenSSL, kubectl, Helm입니다. Compose의 `include`를 지원하는 버전이 필요합니다. 로컬 Kubernetes까지 실행할 경우 기존 통합 실행 문서는 Docker Desktop 메모리 8GB 이상을 기준으로 안내합니다.

```powershell
git --version
java -version
node --version
npm --version
docker version
docker compose version
kubectl version --client
helm version --short
```

의존성은 프론트별 `package-lock.json`에 고정되어 있으므로 `npm ci`로 설치합니다. Java 빌드는 설치형 Gradle 대신 `gradlew.bat`를 사용합니다.

초기 설치·빌드에는 Gradle 배포본, Maven Central, npm, 컨테이너·Helm 레지스트리 접근이 필요합니다. 배포 백엔드 이미지는 빌드 시 Hugging Face에서 모델도 받습니다. 대상 네트워크의 다운로드·프록시·인증서 조건은 설치 전에 확인합니다.

## 4. 소스와 환경변수 준비

### 4.1 소스 받기

승인된 GitLab 저장소를 복제하고 인계할 커밋 또는 태그를 체크아웃합니다. 아래 자리표시자는 실제 값으로 바꿉니다.

```powershell
git clone <플랫폼 저장소 URL>
Set-Location <복제한 저장소 폴더>
git rev-parse HEAD
```

최종 제출본에는 이 초안의 기준 커밋을 최종 인계 커밋으로 갱신합니다.

### 4.2 루트 `.env`

새 환경에서 [`.env.example`](../.env.example)을 `.env`로 복사합니다. 기존 `.env`가 있으면 덮어쓰지 않고 예제와 차이를 확인합니다.

```powershell
Copy-Item -LiteralPath .env.example -Destination .env
```

| 묶음 | 주요 키 | 설정 기준 |
| --- | --- | --- |
| PostgreSQL | `POSTGRES_PASSWORD`, `AUTH_DB_*`, `DB_*` | 로컬 DB 이름·사용자는 `gscode`, 포트는 `15432`. 각 백엔드용 비밀번호 키는 예제의 참조 유지 |
| Redis | `REDIS_PASSWORD`, `AUTH_REDIS_PORT`, `AUTH_REDIS_PASSWORD` | 로컬 포트 `16379`, 인증 서버 비밀번호는 `${REDIS_PASSWORD}`와 일치 |
| Jenkins | `JENKINS_ADMIN_PASSWORD`, `JENKINS_PLATFORM_PASSWORD`, `JENKINS_BASE_URL`, `JENKINS_API_TOKEN` | 비밀번호는 새로 정하고 API 토큰은 Jenkins 기동 후 발급 |
| Jenkins 웹훅 | `PLATFORM_WEBHOOK_URL`, `PLATFORM_WEBHOOK_TOKEN`, `JENKINS_WEBHOOK_TOKEN` | 로컬 수신 주소는 예제 유지, 두 토큰은 같은 값 사용 |
| 로컬 S3·Harbor | `S3_ACCESS_KEY`, `S3_SECRET_KEY`, `HARBOR_ADMIN_PASSWORD` | 로컬용 값을 새로 설정. Harbor 로봇 계정은 bootstrap이 생성 |
| JWT | `AUTH_JWT_ISSUER`, `AUTH_JWT_AUDIENCE`, `AUTH_JWT_PUBLIC_KEY_LOCATION`, `AUTH_JWT_PRIVATE_KEY_LOCATION` | 인증·배포·운영이 같은 issuer·audience·공개키 사용. 개인키는 인증 서버 서명용 |
| Entra OIDC | `AUTH_OIDC_DEV_ISSUER_URI`, `AUTH_OIDC_DEV_CLIENT_ID`, `AUTH_OIDC_DEV_CLIENT_SECRET` | 개발용 앱 값을 승인된 경로로 확보. 회사 앱도 사용할 때만 `AUTH_OIDC_CORP_*` 설정 |
| 로그인 주소 | `AUTH_ALLOWED_ORIGINS`, `AUTH_SUCCESS_URL`, `AUTH_PUBLIC_ORIGIN` | 예제의 로컬 도메인·포트와 프론트 주소를 함께 맞춤 |
| GitLab | `GITLAB_BASE_URL`, `GITLAB_TOKEN`, `GITLAB_FORK_NAMESPACE`, `GITLAB_CLONE_TOKEN` | `api` 범위와 템플릿 접근·Fork 권한. 로컬 테스트용 그룹 사용 |
| 로컬 앱 배포 | `DEPLOY_REPO_*`, `IMAGE_REGISTRY*`, `STATIC_*`, `ARGOCD_*` | 6절과 예제의 파이프라인 설정 참고 |
| 로컬 운영 관리 | `OPS_ALLOW_FAKES` | 루트 예제는 `true`. 기본 로컬 구성의 가짜 구현을 허용하는 값이며 실제 백업·런타임 제어 설정과 구분 |

루트 `.env`는 Compose의 dotenv와 Spring의 Java properties 두 형식으로 읽습니다.

- 값에 따옴표·역슬래시를 쓰지 않습니다. Windows 경로는 `file:C:/work/...`처럼 `/`를 사용합니다.
- `AUTH_JWT_*_KEY_LOCATION`의 `<저장소>`를 실제 저장소 절대 경로로 바꿉니다.
- `${POSTGRES_PASSWORD}` 등 예제의 참조 관계를 유지합니다.
- 사용하지 않는 선택 키는 주석 처리하거나 삭제합니다. `KEY=`는 기본값 대신 빈 문자열을 적용할 수 있습니다.
- `deployment/backend/.env` 등 같은 값을 덮는 모듈별 설정 파일이 있는지 확인합니다.
- `.env`, 인증서·개인키, API 토큰과 실제 회사 데이터를 커밋하지 않습니다.

### 4.3 로컬 주소

| 구성 | 주소·포트 |
| --- | --- |
| 배포 포털 | `https://gscode.localhost:5173` |
| 운영 관리 | `https://admin.gscode.localhost:5174` |
| 브라우저용 중앙 인증 | `https://auth.gscode.localhost` — 로컬 Gateway 443 → 인증 서버 8082 |
| 인증 서버 직접 확인 | `https://localhost:8082` |
| 배포 API / 운영 API | `http://localhost:8080` / `http://localhost:18081` |
| PostgreSQL / Redis | `127.0.0.1:15432` / `127.0.0.1:16379` |
| Jenkins / SeaweedFS S3 | `http://localhost:8090` / `http://localhost:18333` |
| Harbor / Argo CD | `http://localhost:18084` / `http://localhost:18085` |
| 선택: 임시 로그인 / 앱 머리말 | `https://localhost:5175` / `http://127.0.0.1:5176` |

이 표의 포트는 루트 통합 환경 기준입니다. 모듈 단독 실행 시 기본 포트와 다릅니다. 컨테이너·pod에서 호스트 서비스에 접근할 때는 `host.docker.internal`을 사용합니다. `localhost`는 해당 컨테이너·pod 자신을 가리킵니다.

## 5. HTTPS 인증서, JWT 키와 공용 인프라

### 5.1 인증서와 서명 키

새 개발 PC의 저장소 루트에서 실행합니다. 기존 키가 있으면 재사용하고, 교체 시 관련 서버를 같은 키 쌍으로 맞춥니다.

```powershell
New-Item -ItemType Directory -Force .local-certs | Out-Null
mkcert -install
mkcert -cert-file .local-certs/localhost.pem -key-file .local-certs/localhost-key.pem localhost 127.0.0.1 ::1
mkcert -cert-file .local-certs/gscode-localhost.pem -key-file .local-certs/gscode-localhost-key.pem gscode.localhost "*.gscode.localhost" "*.dev.gscode.localhost"
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out .local-certs/jwt-private.pem
openssl pkey -in .local-certs/jwt-private.pem -pubout -out .local-certs/jwt-public.pem
```

`localhost.pem`은 인증 서버의 local 프로필과 임시 로그인 도구가, `gscode-localhost.pem`은 포털·운영 관리 프론트와 로컬 Gateway가 사용합니다. 브라우저와 실행 JDK가 mkcert CA를 신뢰하는지도 확인합니다. 인증서 파일은 [인증 개발 가이드](../docs/wiki/03-conventions/auth-sso-development.md)를 따릅니다.

Entra 앱의 Web Redirect URI는 다음 값과 일치해야 합니다.

```text
개발용: https://auth.gscode.localhost/login/oauth2/code/entra-dev
회사:   https://auth.gscode.localhost/login/oauth2/code/entra-corp
```

### 5.2 Compose 기동

`.env`를 채운 뒤 루트에서 실행합니다. `config --quiet`는 설정 유효성만 확인하며 비밀값이 포함된 전체 설정을 출력하지 않습니다.

```powershell
docker compose config --quiet
docker compose up -d --build --wait
docker compose ps
```

PostgreSQL은 **새 데이터 볼륨을 처음 초기화할 때만** 다음 순서로 SQL을 적용합니다.

1. [`common/db/schema.sql`](../common/db/schema.sql): 인증·배포·운영의 공통 스키마와 `vector` 확장.
2. [`deployment/backend/db/local-seed.sql`](../deployment/backend/db/local-seed.sql): 로컬 확인용 데이터.

기존 DB가 있는 환경에는 초기화 SQL이 다시 실행되지 않습니다. 기존 DB를 유지할 때는 [DB 변경 이력](../docs/wiki/02-architecture/db-changes/README.md)의 적용 상태·선행 조건을 확인해 필요한 `up` SQL을 적용합니다. 애플리케이션은 DDL을 자동 실행하지 않고, 배포·운영 백엔드는 Hibernate `validate`로 스키마를 검사합니다.

```powershell
docker compose exec -T postgres pg_isready -U gscode -d gscode
docker compose exec -T postgres psql -U gscode -d gscode -c "SELECT extname, extversion FROM pg_extension WHERE extname = 'vector';"
docker compose exec -T postgres psql -U gscode -d gscode -c "SELECT to_regclass('public.member'), to_regclass('public.app'), to_regclass('public.rag_chunk');"
```

기대 결과는 DB 연결 성공, `vector` 확장 한 행, 세 테이블 이름이 모두 조회되는 것입니다. 일반 `postgres:16` 이미지로 바꾸면 `vector` 확장 초기화가 실패할 수 있으므로 현재 Compose의 pgvector 이미지를 사용합니다.

Jenkins가 뜨면 `gscode-platform` 계정으로 로그인해 **사용자 메뉴 → Security → API Token → Add new Token**에서 토큰을 발급하고 `.env`의 `JENKINS_API_TOKEN`에 저장합니다. 웹훅 토큰은 `JENKINS_WEBHOOK_TOKEN=${PLATFORM_WEBHOOK_TOKEN}` 관계를 유지합니다. 상세는 [Jenkins 연결 절차](../infra/jenkins/README.md#배포-플랫폼-연결)를 참고합니다.

## 6. 로컬 Gateway와 앱 배포 환경

Docker Desktop에서 Kubernetes를 켜고, 다음 명령으로 로컬 클러스터인지 확인합니다.

```powershell
kubectl --context docker-desktop get nodes
```

배포 정의 저장소에 개인별 `e2e/<작업자>` 브랜치를 만들고, 아래 키를 루트 `.env`에 설정합니다. 로컬 테스트에서 운영 배포 정의 브랜치를 쓰지 않습니다.

```dotenv
DEPLOY_REPO_URL=<승인된 배포 정의 저장소 URL>
DEPLOY_REPO_BRANCH=e2e/<작업자>
DEPLOY_REPO_READ_USERNAME=<읽기용 Deploy Token 사용자 이름>
DEPLOY_REPO_READ_TOKEN=<read_repository 범위 토큰>
PLATFORM_REPO_BRANCH=develop
AUTH_APP_ACCESS_ENABLED=true
AUTH_PUBLIC_ORIGIN=https://auth.gscode.localhost
```

`GITLAB_TOKEN`에는 배포 정의 테스트 브랜치 쓰기 권한도 필요합니다. Argo CD가 플랫폼 저장소를 읽을 권한도 준비합니다. 읽기 전용 Deploy Token을 별도로 사용할 때는 `.env.example`의 `PLATFORM_REPO_READ_*`를 설정합니다. 아직 기본 브랜치에 없는 매니페스트를 검증한다면 원격에 올라간 해당 브랜치를 `PLATFORM_REPO_BRANCH`로 지정합니다.

저장소 루트의 Git Bash에서 실행합니다.

```bash
bash infra/k8s/local/bootstrap.sh
bash infra/k8s/local/check-harbor.sh
```

bootstrap은 Harbor, Envoy Gateway, Argo CD를 설치하고 로컬 인증서·CA, Harbor 로봇 계정과 Argo CD 연결 값을 준비합니다. 플랫폼 공용 매니페스트는 Argo CD가 원격 플랫폼 저장소에서 읽습니다. 로컬 파일만 수정한 상태로 원격 내용까지 바뀌지는 않습니다.

[`infra/k8s/local/kustomization.yaml`](../infra/k8s/local/kustomization.yaml)에는 중앙 인증용 `auth-oidc-route.yaml`과 MCP 브라우저 동의용 `auth-mcp-route.yaml`이 포함되어 있습니다. Gateway가 준비되고 인증 서버를 실행한 뒤 중앙 인증 주소로 접근되는지 확인합니다.

실제 사용자 앱 빌드·배포까지 확인하려면 `.env.example`의 **Jenkins 파이프라인** 묶음 주석을 풀고 다음 설정을 맞춥니다.

- `IMAGE_REGISTRY=host.docker.internal:18084`, `IMAGE_REGISTRY_INSECURE=true`, 로컬 노드에 맞는 `IMAGE_PLATFORM`.
- bootstrap이 채우는 `IMAGE_REGISTRY_USERNAME`, `IMAGE_REGISTRY_PASSWORD`.
- `STATIC_BUCKET=gscode-static`, `STATIC_S3_ENDPOINT=http://host.docker.internal:18333`, 예제의 S3 인증값 참조.
- `GITLAB_CLONE_TOKEN`, bootstrap이 채우는 `ARGOCD_BASE_URL`, `ARGOCD_TOKEN`, `ARGOCD_WEBHOOK_TOKEN`.

설정 후 PowerShell의 저장소 루트에서 Jenkins를 다시 만듭니다.

```powershell
docker compose up -d --build --wait jenkins
```

전체 절차와 로컬 클러스터 문제 해결은 [로컬 통합 실행 3-1절](../docs/wiki/03-conventions/local-e2e.md#3-1-로컬-kubernetes-배포-실행-환경)을 참고합니다.

## 7. 백엔드와 프론트엔드 실행

### 7.1 백엔드

각 서버는 **서로 다른 PowerShell 창**에서 저장소 루트를 작업 디렉터리로 실행합니다. 각 창에서 `$cfg`를 다시 설정합니다.

인증 서버:

```powershell
$cfg = (Resolve-Path .env).Path.Replace('\', '/')
.\gradlew.bat :auth:bootRun "--args=--spring.profiles.active=local --spring.config.additional-location=file:${cfg}[.properties]"
```

배포 플랫폼 API:

```powershell
$cfg = (Resolve-Path .env).Path.Replace('\', '/')
.\gradlew.bat :deployment:bootRun "--args=--spring.profiles.active=e2e --spring.docker.compose.enabled=false --spring.config.additional-location=file:${cfg}[.properties]"
```

운영 관리 API:

```powershell
$cfg = (Resolve-Path .env).Path.Replace('\', '/')
.\gradlew.bat :ops:bootRun "--args=--server.port=18081 --spring.docker.compose.enabled=false --spring.config.additional-location=file:${cfg}[.properties]"
```

`[.properties]`는 확장자가 없는 `.env`를 properties 형식으로 읽기 위한 표시입니다. `${cfg}` 중괄호까지 유지합니다.

배포 백엔드의 `bootRun` 기본 프로필 `local`은 `X-Member-Id` 임시 인증을 사용합니다. **실제 SSO JWT로 통합 확인할 때는 위의 `e2e` 프로필을 사용합니다.** `e2e`는 별도 설정 파일 없이 `local`을 제외하기 위한 이름입니다. `spring.docker.compose.enabled=false`는 모듈별 DB가 공용 DB와 별도로 뜨는 것을 막습니다.

### 7.2 프론트 설정

루트 `.env`와 별개로 Vite는 각 프론트 디렉터리의 설정을 읽습니다. 다음 파일을 만들고, 기존 파일이 있다면 필요한 값만 병합합니다.

`deployment/frontend/.env.https.local`:

```dotenv
VITE_AUTH_BASE_URL=https://auth.gscode.localhost
VITE_OPS_URL=https://admin.gscode.localhost:5174
```

`ops/frontend/.env.https.local`:

```dotenv
OPS_API_TARGET=http://localhost:18081
OPS_DEPLOYMENT_API_TARGET=http://localhost:8080
VITE_AUTH_BASE_URL=https://auth.gscode.localhost
VITE_PORTAL_URL=https://gscode.localhost:5173
```

배포 포털은 새 PowerShell 창에서 저장소 루트를 기준으로 실행합니다.

```powershell
Set-Location deployment/frontend
npm ci
npm run dev:https
```

운영 관리도 별도 창에서 저장소 루트를 기준으로 실행합니다.

```powershell
Set-Location ops/frontend
npm ci
npm run dev:https
```

두 HTTPS 서버는 5173·5174 포트를 고정 사용합니다. 배포 포털의 알림 API는 운영 API로, 운영 관리의 프로젝트·데이터 소스·템플릿 API는 배포 API로 프록시하므로 양쪽 백엔드가 모두 필요합니다.

사용자 앱의 플랫폼 머리말까지 확인하려면 별도 창에서 `deployment/frontend`의 `npm run dev:app-shell`을 실행합니다. 선택 도구인 `tools/local-login`은 별도 서버이며, 이 매뉴얼의 포털 로그인 흐름에는 필요하지 않습니다.

## 8. 추가 기능별 설정

| 기능 | 현재 코드·로컬 기본값 | 추가 준비 |
| --- | --- | --- |
| 개발 규칙 조회·발행 | 루트 예제의 `RULES_*`는 빈 값 | 아래 규칙 버킷 설정 후 발행 |
| MCP 도구 연결 | 루트 예제는 `AUTH_MCP_ENABLED=true` | 인증 서버와 배포 백엔드의 `MCP_RESOURCE_URL` 일치, 브라우저 로그인·연결 동의 |
| 앱 환경변수 | 루트 예제는 `APP_ENV_KUBE_CONTEXT=docker-desktop` | 로컬 앱 Namespace와 Secret 쓰기 권한 |
| 앱 전용 DB | 애플리케이션 기본 `APP_DB_ENABLED=false` | PostgreSQL 16 클라이언트, DB 제공 계정·로컬 키·Kubernetes Secret 설정 |
| 거버넌스 RAG | 애플리케이션 기본 `RAG_ENABLED=false` | pgvector, ONNX 모델·토크나이저, 판정 LLM과 인증값 |
| 앱 로그·지표 | 주소·토큰 미설정 시 조회 제한 | Loki·Prometheus, 모듈 간 내부 호출 JWT와 수집기 |
| Teams·Outlook 알림 | URL 미설정 시 해당 외부 채널 생략 | 확인용 워크플로와 수신 범위 설정 |
| 앱 썸네일 자동 촬영 | 공유 키 미설정 시 촬영 생략 | `THUMBNAIL_CAPTURE_KEY`, 로컬 도메인 해석 설정, Jenkins 촬영 Job |

### 8.1 개발 규칙 발행

로컬 SeaweedFS의 비공개 규칙 버킷을 사용하도록 루트 `.env`에 설정합니다.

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

이 작업은 `development-guardrail/policies/`를 검증하고 규칙 파일·목록을 같은 버킷의 `rules/`에 발행합니다. 배포 백엔드와 운영 관리 백엔드는 같은 규칙 버킷을 사용합니다.

### 8.2 앱 전용 DB와 RAG

앱 전용 DB를 사용할 경우 루트 예제의 `APP_DB_*` 설정과 [로컬 앱 DB 준비 절차](../docs/wiki/03-conventions/local-e2e.md#앱-전용-db-s15p31a406-343)를 따라 `infra/k8s/local/app-db-setup.sh`를 실행합니다. 로컬은 `APP_DB_AUTH=password`, 운영은 RDS IAM 인증을 사용합니다. 회사 공용 데이터 대신 가상 샘플데이터를 사용합니다.

RAG를 로컬에서 켤 경우 다음 태스크로 모델을 준비합니다.

```powershell
.\gradlew.bat :rag:downloadE5Model
```

모델은 `rag/build/models/e5-small`에 생성됩니다. `RAG_MODEL_DIR`을 해당 절대 경로로 지정하고 `RAG_ENABLED`, `RAG_LLM_BASE_URL`, `RAG_LLM_MODEL`, `RAG_LLM_API_KEY`를 함께 설정합니다. RAG가 켜진 상태에서 판정 LLM을 사용할 수 없으면 공개 요청은 `ERR-RAG-06`으로 거절됩니다. 운영 배포 이미지는 모델을 빌드 시 포함하므로 빌드 환경의 모델 다운로드 경로 접근도 필요합니다.

로컬에는 Athena가 없으므로 실제 Athena·S3 데이터 접근은 별도 AWS 환경에서 확인합니다.

## 9. 빌드와 검사

다음 명령은 인수인계 전에 실행할 **검증 절차**입니다. 이번 초안 작성에서는 실행하지 않았습니다.

백엔드 전체, 저장소 루트:

```powershell
.\gradlew.bat build
```

공통 모듈을 포함해 컴파일·ktlint·테스트를 실행합니다. 통합 테스트는 Testcontainers를 사용하므로 Docker가 필요합니다. 실제 임베딩 모델 테스트나 PostgreSQL 백업 전용 검사처럼 별도 준비가 필요한 검사는 일반 빌드에서 건너뛸 수 있으므로, 성공 여부와 함께 skip 결과도 확인합니다.

배포 포털, 저장소 루트에서 시작:

```powershell
Set-Location deployment/frontend
npm ci
npm run build
npm run test:unit -- --run
npm run check:x
```

운영 관리, 별도 창의 저장소 루트에서 시작:

```powershell
Set-Location ops/frontend
npm ci
npm run build
npm run test:unit -- --run
```

프론트 `build`는 타입 검사도 포함합니다. 배포 포털의 `build`는 공통 오류 화면을 생성하므로 소스 파일 차이가 생기면 `git diff`로 확인합니다. UI 원본의 동기화는 `deployment/frontend`의 `sync:x` 절차를 따릅니다.

주요 산출물은 `auth/build/libs/`, `deployment/backend/build/libs/`, `ops/backend/build/libs/`의 실행 JAR와 각 프론트의 `dist/`입니다. RAG·공통 라이브러리는 백엔드 의존성에 포함됩니다.

## 10. 정상 동작 확인

### 10.1 HTTP 확인

서버 로그의 시작 메시지와 함께 실제 HTTP 응답도 확인합니다.

```powershell
curl.exe --fail --show-error https://localhost:8082/actuator/health
curl.exe --fail --show-error http://localhost:8080/actuator/health
curl.exe --fail --show-error http://localhost:18081/actuator/health
curl.exe --fail --show-error --output NUL https://gscode.localhost:5173
curl.exe --fail --show-error --output NUL https://admin.gscode.localhost:5174
```

기대 결과는 HTTP 200과 백엔드 health의 `UP`입니다. 로컬 CA 신뢰 문제는 인증서 설정에서 해결합니다.

### 10.2 주요 흐름

| 확인 항목 | 기대 결과 | 이번 작성 시 확인 |
| --- | --- | --- |
| 중앙 인증 주소 | `https://auth.gscode.localhost/api/v1/auth/sso/login`이 설정된 로그인 흐름으로 이동 | 미실시 |
| 로그인 | Entra 로그인 후 포털의 `/auth/callback`으로 복귀, 로그인 사용자 정보 확인 | 미실시 |
| 운영 관리 권한 | ADMIN 사용자는 운영 화면 접근. 신규 OIDC 사용자의 기본 역할은 DEVELOPER | 미실시 |
| 프로젝트 생성 | 템플릿 목록 조회와 테스트 GitLab 그룹에 저장소 생성 | 미실시 |
| 개발 규칙 | 발행한 규칙을 포털·MCP에서 조회 | 미실시 |
| 확인용 배포 | Jenkins 검사·빌드 → 산출물 업로드 → 배포 정의 커밋 → Argo CD 반영 → 앱 주소 접속 | 미실시 |
| 공개 심사·승인 | 권한 있는 사용자가 심사하고 승인된 release의 공개 주소 확인 | 미실시 |
| 영속성 | Compose 종료·재기동 후 플랫폼 DB·Jenkins·SeaweedFS 데이터 유지 | 미실시 |
| 선택 기능 | 앱 DB·RAG·로그·지표·알림은 설정한 범위에서 각각 확인 | 미실시 |

ADMIN·REVIEWER 등 확인용 권한은 승인된 계정으로 준비합니다. 로컬 시드의 회원 ID와 실제 Entra 로그인으로 생성되는 회원을 동일하게 가정하지 않습니다. 테스트용 계정 정보는 이 문서에 기록하지 않습니다.

### 10.3 최초 관리자 계정 준비

현재 인증 코드는 신규 SSO 회원을 항상 `DEVELOPER`로 생성합니다. 최초 로그인이나 Entra 역할만으로 `ADMIN`이 되지 않습니다. 기존 ADMIN이 있으면 사용자·역할 관리 API 또는 관리자 화면으로 권한을 변경합니다. 아래 DB 직접 지정은 **활성 ADMIN이 없는 신규 환경에서 담당자가 승인한 계정 하나를 지정할 때만** 사용합니다.

1. 인증 서버와 포털을 먼저 기동하고, 최초 관리자가 될 계정으로 한 번 로그인해 회원을 생성합니다.
2. 로그인한 브라우저의 `/api/v1/users/me` 응답에서 본인의 `data.memberId`를 확인합니다. 회원 ID·개인정보·액세스 토큰을 공유 문서에 기록하지 않습니다.
3. 대상 DB와 회원 ID를 확인하고 psql에 접속합니다. 로컬은 아래 명령, 운영은 [운영 RDS 연결 절차](../infra/terraform/README.md#임시-psql-파드로-조회하기)를 사용합니다. 운영 변경은 사람의 확인 후 쓰기 가능한 세션으로 진행합니다. 원본 조회 명령의 `PGOPTIONS`는 읽기 전용이므로 변경 작업에 그대로 사용하지 않습니다.

```powershell
docker compose exec postgres psql -U gscode -d gscode -v ON_ERROR_STOP=1
```

다음은 **셸이 아닌 psql 안에서** 실행합니다. 입력하는 ID는 2단계에서 확인한 대상 본인의 ID입니다.

```sql
\set ON_ERROR_STOP on
\prompt '대상 memberId: ' bootstrap_member_id
SELECT member_id, role, status
FROM member
WHERE member_id = :'bootstrap_member_id'::bigint;

BEGIN;
-- 인증 코드의 역할 변경·로그인 잠금과 같은 키를 사용합니다.
SELECT pg_advisory_xact_lock(290029);
UPDATE member
SET role = 'ADMIN'
WHERE member_id = :'bootstrap_member_id'::bigint
  AND role = 'DEVELOPER'
  AND status = 'ACTIVE'
  AND NOT EXISTS (
    SELECT 1 FROM member WHERE role = 'ADMIN' AND status = 'ACTIVE'
  )
RETURNING member_id, role, status;
```

`UPDATE 1`과 의도한 회원의 `ADMIN / ACTIVE`를 확인한 경우에만 아래 명령을 실행합니다. `UPDATE 0`, 다른 대상 또는 오류가 나오면 `ROLLBACK;`으로 취소하고 기존 관리자 유무와 대상을 다시 확인합니다.

```sql
COMMIT;
\q
```

4. 해당 사용자는 로그아웃 후 다시 로그인해 새 역할이 담긴 JWT를 받습니다. `/api/v1/users/me`의 `data.role`이 `ADMIN`이고 관리자 화면에 접근되는지 확인합니다.
5. 이후 권한 변경은 역할 관리 API를 사용합니다. 위 최초 지정은 DB만 바꾸며 기존 세션을 폐기하는 역할 변경 API와 동작이 다르므로, 세션 폐기 검증에 사용하지 않습니다.

### 10.4 검증 결과 기록

문서가 실행 절차를 담고 있다는 사실과 실제 재현에 성공했다는 사실을 구분합니다. 2026-11-16 보완에서는 11.5절 YAML을 현재 Helm 차트에 넣어 두 단계를 렌더링했습니다. DB 준비 단계의 앱 5개가 모두 0대이고 인증·포털 단계는 해당 2개만 1대이며, 발급 전 서비스 토큰의 Secret 참조가 없음을 확인했습니다. 이는 클러스터를 변경하지 않는 설정 생성 검사입니다. 신규 인프라 생성, 서비스 토큰 발급, 관리자 권한 변경과 실제 E2E는 미실시입니다.

최종 인수 검사 때 다음 양식에 실제 결과를 기록합니다. 실패·건너뜀도 함께 남기고, 비밀값·회원 정보가 포함된 원본 로그는 첨부하지 않습니다.

| 항목 | 기록할 내용 | 현재 상태 |
| --- | --- | --- |
| 문서·설정 검사 | 상대 링크·앵커, 코드 블록·PowerShell 구문, 최초 기동 2단계 Helm 렌더링 | 2026-11-16 통과. 실제 서버 기동과 별도 |
| 재현 환경 | 실행 날짜, OS, JDK·Node·Docker 버전, 기준 커밋 | 실행 전 |
| 빌드·자동 검사 | 9절 명령, 종료 코드, 성공·실패·skip 수 | 미실시 |
| 로컬 인프라·HTTP | Compose 상태, DB 확장·테이블, 백엔드·프론트 HTTP 상태 | 미실시 |
| 로그인·권한 | 최초 관리자 준비, 재로그인 후 역할, 역할별 접근 결과 | 미실시 |
| 앱 배포 | 테스트 앱, 배포 버전, Jenkins·Argo CD 결과, 앱 화면 확인 | 미실시 |
| 보존·복원 | 재시작 후 데이터 유지, 별도 복원 환경에서의 복구 결과 | 미실시 |
| 운영 전환 | 필수 Secret 준비, 선택 기능 활성화 범위, 전환·복구 결과 | 미실시 |

## 11. 운영 환경 이관과 배포

### 11.1 배포 구조

플랫폼 자체의 배포와 현업자가 만드는 사용자 앱 배포는 다음 경로를 사용합니다.

```text
플랫폼: GitLab CI 검증 → 플랫폼 이미지 5개 ECR 업로드
        → 배포 정의 저장소의 플랫폼 이미지 태그 변경 → Argo CD → EKS

사용자 앱: 배포 플랫폼 → Jenkins 검사·빌드 → ECR / S3
          → 배포 정의 저장소 변경 → Argo CD → EKS·Gateway 반영

브라우저: DNS / ACM → ALB → Envoy Gateway
          → 포털·운영 관리·인증 서버 / 사용자 앱·정적 게이트웨이
```

Jenkins는 사용자 앱 검사·빌드·산출물 업로드를 담당하고, 클러스터 반영은 Argo CD가 담당합니다. 플랫폼 자체 CI는 2026-11-22 프로젝트 마무리로 껐습니다(Runner 삭제, `.gitlab-ci.yml` 삭제, [종료 기록](../docs/wiki/03-conventions/aws-teardown-2026-11.md)). 운영 변경은 MR·승인 절차를 따르며 `master` 직접 push나 force push를 하지 않습니다.

### 11.2 대상 환경 준비 순서

공유 인프라 변경은 저장소 규칙에 따라 사람이 확인한 뒤 수행합니다. **이 문서는 실행 절차를 정리한 초안이며 운영 변경을 수행한 기록이 아닙니다.** 세부 명령은 [AWS 인프라 구축 매뉴얼](../docs/wiki/03-conventions/aws-infra-setup.md)과 아래 원본을 함께 확인합니다.

| 순서 | 작업 | 원본·완료 조건 |
| --- | --- | --- |
| 1 | 대상 계정·도메인·네트워크·외부 연동 확정 | AWS 권한, Entra Redirect URI, GitLab 저장소·Runner, Jenkins 서버, DNS 권한 확보 |
| 2 | Terraform state 저장소와 플랫폼 자원 준비 | [`infra/terraform/`](../infra/terraform/README.md). `backend.hcl`·`terraform.tfvars` 설정 후 plan 검토. VPC·EKS·ECR·RDS·S3·IAM·DNS·ACM |
| 3 | Jenkins·CI·이미지 준비 | [`infra/ansible/`](../infra/ansible/README.md), [`infra/jenkins/`](../infra/jenkins/README.md), `.gitlab-ci.yml`. 대상 ECR·S3 권한과 필요한 플랫폼 이미지 태그 준비 |
| 4 | 기본 SSM과 최초 기동 값 준비 | DB·JWT·Redis·사용할 Entra, GitLab/Jenkins 값을 등록. **서비스 JWT는 아직 발급하지 않음**. 11.5절에 따라 앱을 0대로 두고 미준비 선택 Secret 참조를 끈 값 준비 |
| 5 | EKS 컨트롤러·Gateway·Argo CD·External Secrets 구성 | [`infra/k8s/`](../infra/k8s/README.md), `infra/k8s/eks/bootstrap.sh`. 먼저 `--yes` 없이 대상 확인. 앱·수집기 Application도 등록하는 일괄 스크립트이므로 최초 기동 값을 먼저 준비 |
| 6 | 운영 DB 초기화 또는 기존 DB 복원 | **11.6절**. 빈 DB는 마스터로 `vector` 준비 → `db-init.sh`로 스키마·`prod-seed.sql` 적용. 기존 DB는 복원·변경 이력에 따라 분기 |
| 7 | 인증·포털 기동, DNS·TLS, 첫 관리자 준비 | Argo CD 연결 토큰 준비. 11.5절에서 인증·포털을 1대로 바꾸고, 로그인 후 **10.3절**에서 최초 ADMIN 지정. 인증·포털의 HTTP·SSO 확인 |
| 8 | 서비스 JWT 발급·SSM 등록 | **11.7절**. 기동한 인증 서버의 ADMIN JWT로 발급. 같은 토큰을 검증자·사용자에 등록한 뒤 해당 Secret 참조를 켬 |
| 9 | 배포·운영 백엔드와 모니터링 기동 | 필요한 Secret 동기화를 확인한 뒤 백엔드를 1대로 변경. 수집기 전송 인증, 내부 호출과 앱 health 판정 확인 |
| 10 | 기능별 준비·규칙·템플릿 발행 | 앱 DB 제공 계정·샘플·RAG·알림은 준비한 범위에서 활성화. `upload-rules`·`sync-templates`와 템플릿 등록 정보 확인 |
| 11 | 인프라·기능 인수 검증과 전환 | Secret 동기화, Argo CD `Synced / Healthy`, 로그인·권한·확인용 배포·공개 승인·복원 결과를 **10.4절**에 기록 |

운영 DB의 `vector` 확장처럼 관리자 권한이 필요한 준비와 일반 앱 계정의 스키마 적용을 구분합니다. 마이그레이션 순서와 적용 이력은 [DB 변경 이력](../docs/wiki/02-architecture/db-changes/README.md)을 따릅니다.

도메인을 변경할 경우 Terraform의 도메인뿐 아니라 Helm의 `global.hosts`·JWT issuer·허용 출처, Entra 콜백, 프론트 빌드 인자, Gateway와 배포 정의 저장소도 함께 점검합니다. 리전·계정·버킷·IAM 역할도 대상 값으로 맞춥니다. 기존 환경의 Terraform state를 새 계정에 그대로 적용하지 않습니다.

운영 bootstrap에는 기본 도메인과 원격 브랜치 등 고정값도 있습니다. Terraform 변수 하나를 바꾸면 전체 설정이 자동으로 전환된다고 가정하지 말고, `infra/k8s/eks/bootstrap.sh`의 도메인·저장소·브랜치를 대상 환경과 함께 검토합니다.

### 11.3 컨테이너 빌드 기준

| 서비스 | Dockerfile | 빌드 컨텍스트 | 컨테이너 포트 |
| --- | --- | --- | --- |
| 인증 | `auth/Dockerfile` | 저장소 루트 | 8082 |
| 배포 API | `deployment/backend/Dockerfile` | 저장소 루트 | 8080 |
| 운영 API | `ops/backend/Dockerfile` | 저장소 루트 | 8080 |
| 배포 포털 | `deployment/frontend/Dockerfile` | `deployment/frontend` | 8080 |
| 운영 화면 | `ops/frontend/Dockerfile` | `ops/frontend` | 8080 |

현재 운영 노드 구성은 ARM64 기준입니다. 대상 노드에 맞는 이미지 아키텍처를 선택합니다. 배포·운영 백엔드 실행 이미지에는 PostgreSQL 16 백업·복구 클라이언트가 포함되고, 배포 백엔드 이미지에는 RAG 모델도 포함됩니다.

프론트의 인증·화면 주소는 **빌드 시** 주입합니다. 배포 포털은 `VITE_AUTH_BASE_URL`·`VITE_OPS_URL`과 앱 iframe CSP용 `SERVICE_BASE_DOMAIN`, 운영 화면은 `VITE_AUTH_BASE_URL`·`VITE_PORTAL_URL`을 사용합니다. 실행 컨테이너의 환경변수만 바꿔도 이미 빌드한 브라우저 번들이 바뀌지는 않습니다. 프론트 Nginx는 정적 파일을 제공하고 `/api` 분기는 Gateway가 처리합니다.

다음은 **플랫폼 이미지 5개를 만드는 명령**입니다. PowerShell의 저장소 루트에서 실행하며, 이미지 빌드가 끝나도 플랫폼 서버가 실행되거나 EKS에 배포되지는 않습니다. 호스트에 JDK·Gradle·Node.js를 따로 설치하지 않아도 Dockerfile의 빌드 단계가 사용합니다. Docker Buildx와 외부 의존성 다운로드 경로는 필요합니다.

```powershell
docker buildx build --platform linux/arm64 --load -f auth/Dockerfile -t gscode-auth:porting .
docker buildx build --platform linux/arm64 --load -f deployment/backend/Dockerfile -t gscode-deployment-backend:porting .
docker buildx build --platform linux/arm64 --load -f ops/backend/Dockerfile -t gscode-ops-backend:porting .
docker buildx build --platform linux/arm64 --load -t gscode-deployment-frontend:porting deployment/frontend
docker buildx build --platform linux/arm64 --load -t gscode-ops-frontend:porting ops/frontend
```

위 ARM64는 현재 운영 노드 기준이며 다른 아키텍처에서 실행할 이미지는 대상에 맞춥니다. 프론트 명령은 Dockerfile에 선언된 기본 공개 주소를 사용합니다. 다른 환경에서는 배포 포털에 `--build-arg VITE_AUTH_BASE_URL=<HTTPS 인증 origin> --build-arg VITE_OPS_URL=<HTTPS 운영 화면 origin> --build-arg SERVICE_BASE_DOMAIN=<사용자 앱 기본 도메인>`, 운영 화면에 `--build-arg VITE_AUTH_BASE_URL=<HTTPS 인증 origin> --build-arg VITE_PORTAL_URL=<HTTPS 포털 origin>`을 추가해 다시 빌드합니다. 이 값은 공개 주소이며 비밀값을 빌드 인자로 전달하지 않습니다.

운영 반영은 `.gitlab-ci.yml`의 이미지 빌드·ECR Push와 배포 정의 저장소의 이미지 태그 변경, Argo CD 동기화를 사용합니다. 실행 시 DB·Redis·OIDC·JWT·내부 호출 설정은 Helm과 Secret으로 공급합니다. 포트만 지정한 `docker run`으로 전체 플랫폼을 재현할 수는 없으므로, 서비스 실행·기동 순서와 검증은 11.2절 이후 절차를 함께 적용합니다.

### 11.4 현재 운영용 소스 설정과 로컬 차이

| 항목 | 애플리케이션·로컬 기준 | 현재 `infra/helm/platform-apps/values.yaml` |
| --- | --- | --- |
| Entra | 로컬 `.env`에 넣은 등록 정보 사용 | 개발용·회사 등록 정보 모두 켜짐 |
| 앱 전용 DB | `APP_DB_ENABLED` 기본 `false` | `appDb.enabled: true` |
| RAG | `RAG_ENABLED` 기본 `false` | `rag.enabled: true`. LLM 주소·모델은 `secrets.deployment.ragLlmBaseUrl`·`ragLlmModel`을 켜 SSM에서 주입 |
| Redis 인증 | 루트 `.env`에서 비밀번호 설정 | 인증 켜짐, SSM에서 Secret 동기화 |
| 내부 호출·외부 알림 | 루트 기본 설정만으로 일부 미연결 | 내부 호출·알림·모니터링용 Secret 참조 다수 켜짐 |
| 운영 관리 실제 연동 | 배포 플랫폼 호출값 미설정, 백업·공용 테이블 삭제 기본 `fake` | 차트가 내부 호출 주소·JWT를 연결하고 백업을 `app-db` 또는 `shared-db`, 공용 테이블 삭제를 `jdbc`로 설정 |

이 표는 소스에 선언된 값이며 현재 운영 서버를 조회한 결과는 아닙니다. 새 환경에서 값 파일을 그대로 적용하면 활성화된 ExternalSecret의 모든 원본 값이 필요합니다. 이전 문서에 남아 있는 SAML·과거 기본값보다 현재 OIDC 설정과 코드·차트 값을 우선 확인합니다.

### 11.5 최초 기동을 위한 단계별 값

이 절은 **새 운영 환경 전용**입니다. 기존 운영의 replica·Secret 참조를 아래 값으로 덮어쓰지 않습니다. `eks/bootstrap.sh`는 컨트롤러뿐 아니라 플랫폼 앱과 로그·지표 수집기의 Argo CD Application도 만듭니다. DB와 서비스 토큰을 준비하기 전에 현재 운영 차트 값을 그대로 쓰면 초기화 전 DB 접속이나 미등록 Secret 참조로 기동에 실패할 수 있습니다.

별도 배포 정의 저장소의 `platform/values.yaml`에 아래 값을 **기존 이미지 태그·대상 환경 값과 병합**해 최초 기동 구성을 준비합니다. 저장소의 MR·승인 절차로 반영하고, 부트스트랩이 읽는 원격 브랜치에 준비한 값이 있는지 확인합니다. 이 코드 블록을 플랫폼 저장소의 운영 기본값에 덮어쓰는 방식은 사용하지 않습니다.

```yaml
# 신규 설치의 DB 준비 전 단계. 기존 이미지 태그와 환경 값은 유지합니다.
replicas:
  auth: 0
  deploymentBackend: 0
  deploymentFrontend: 0
  opsBackend: 0
  opsFrontend: 0

# 이 예시는 개발용 Entra로 최초 설치합니다.
# 회사 Entra만 사용할 환경은 dev=false, corp=true로 바꾸고 해당 SSM을 준비합니다.
global:
  oidc:
    dev:
      enabled: true
    corp:
      enabled: false

opsDeploymentInternal:
  enabled: false
deploymentOpsInternal:
  enabled: false

secrets:
  auth:
    healthCheckToken: false
    prometheusToken: false
    thumbnailCaptureKey: false
  deployment:
    teamsWebhookUrl: false
    outlookWebhookUrl: false
    argocdWebhookToken: false
    thumbnailCaptureKey: false
    ragLlmApiKey: false
    ragLlmBaseUrl: false
    ragLlmModel: false
  ops:
    healthCheckToken: false
    metricsTargetsToken: false
    prometheusUrl: false
    prometheusUsername: false
    prometheusPassword: false
    lokiUrl: false
    lokiUsername: false
    lokiPassword: false
    teamsWebhookUrl: false
    outlookWebhookUrl: false

appDb:
  enabled: false
rag:
  enabled: false
sampleData:
  database: ""
```

기본 Secret인 DB 비밀번호, JWT 키, Redis 비밀번호와 켠 Entra 등록 정보는 이 설정으로 꺼지지 않습니다. 해당 SSM 값을 먼저 준비합니다. 배포용 `deployment-env`도 항상 만들어지므로 GitLab·Jenkins·Argo CD 연결값이 필요합니다. Argo CD API 토큰은 컨트롤러 설치 후 발급·등록할 수 있으며, 그 전의 해당 ExternalSecret 미동기화를 전체 설치 완료로 판단하지 않습니다.

DB 준비 후 `replicas.auth`와 `replicas.deploymentFrontend`만 `1`로 바꾸고 인증·포털을 기동합니다. 이 단계의 포털은 로그인·관리자 준비용이며 배포 백엔드가 필요한 대시보드·앱 기능은 아직 정상 확인 대상이 아닙니다. 운영 화면과 나머지 백엔드는 `0`으로 둡니다.

첫 관리자가 준비되면 11.7절의 토큰과 모니터링 설정을 등록합니다. Secret 동기화 뒤 내부 호출·health 토큰 참조를 켜고 배포·운영 백엔드와 운영 화면의 replica를 `1`로 변경합니다. 앱 DB·RAG 등은 계정·모델·외부 연결을 준비한 항목만 켭니다. **운영 관리의 `ops.allowFakes: false`는 유지**하고, 실제 연동이 준비되지 않았을 때 가짜 구현 허용으로 대신하지 않습니다.

값을 바꾼 뒤에는 Argo CD가 같은 변경을 읽었는지, ExternalSecret이 `Ready=True`인지, 각 Deployment가 필요한 Secret과 환경변수를 받았는지 확인합니다. Secret 값 변경만으로 실행 중인 프로세스의 환경변수가 갱신되지 않으므로 기존 pod의 재시작도 확인합니다. 로그·지표 수집기는 전송용 값이 준비될 때까지 별도 점검 항목으로 남기고, 인수 전에는 해당 Application도 정상 상태인지 확인합니다.

### 11.6 운영 DB 초기화와 운영 시드

DB 작업 전에 대상 AWS 계정, EKS 컨텍스트, RDS와 DB 이름을 확인하고 신규 설치인지 기존 환경인지 구분합니다. 다음 명령은 **준비된 대상에 사람이 확인 후 실행할 절차**이며, 이 문서 보완 작업에서 운영 SQL을 실행하지 않습니다.

| 대상 DB | 적용 방법 |
| --- | --- |
| 빈 신규 DB | 마스터 권한으로 `vector` 준비 → `db-init.sh`가 앱 계정과 공통 스키마 생성 → `prod-seed.sql` 적용 |
| 기존 DB 복원본 | 백업의 역할·소유권·확장·스키마 버전을 확인해 복원 → 인계 커밋에 필요한 미적용 변경만 적용 |
| 이미 운영 중인 DB | 백업과 적용 이력 확인 → 필요한 버전의 `up` SQL을 적용. 공통 스키마 전체 재실행으로 대신하지 않음 |

신규 RDS에서는 **마스터 계정의 대상 `gscode` DB 세션**에서 다음을 먼저 확인·실행합니다. 앱 계정은 `vector` 확장을 만들 권한이 없을 수 있습니다. 운영 적용 사례와 권한 조건은 [DB 변경 0023](../docs/wiki/02-architecture/db-changes/0023-2026-11-03-governance-rag.md#up)에 있습니다.

```sql
SELECT current_database(), current_user;
SELECT name, default_version, installed_version
FROM pg_available_extensions WHERE name = 'vector';
CREATE EXTENSION IF NOT EXISTS vector;
SELECT extname, extversion FROM pg_extension WHERE extname = 'vector';
```

확장 지원을 확인한 뒤 초기화 스크립트를 저장소 루트의 Git Bash에서 실행합니다. `<운영 EKS 컨텍스트>`는 실제 대상 값으로 바꿉니다. 첫 명령의 출력에서 대상 DB·공통 스키마·추가 SQL 파일을 검토하고, 승인한 뒤 두 번째 명령을 실행합니다.

```bash
bash infra/k8s/eks/db-init.sh --context <운영 EKS 컨텍스트> --seed deployment/backend/db/prod-seed.sql
bash infra/k8s/eks/db-init.sh --context <운영 EKS 컨텍스트> --seed deployment/backend/db/prod-seed.sql --yes
```

이 스크립트는 클러스터 안 임시 Job을 사용하므로 EKS 노드·접속 권한·SSM의 DB 비밀번호가 먼저 필요합니다. `gscode_app`을 준비하고, `app` 테이블이 없을 때만 [`common/db/schema.sql`](../common/db/schema.sql)을 앱 계정 소유로 적용한 뒤 [`prod-seed.sql`](../deployment/backend/db/prod-seed.sql)을 실행합니다.

운영 시드는 표준 템플릿과 앱 전용 DB 데이터 소스를 등록하며, 신규 로그인 회원이나 ADMIN을 만들지 않습니다. 같은 이름의 항목은 중복 삽입하지 않지만 기존 템플릿의 URL을 새 주소로 갱신하지도 않습니다. 대상 GitLab이 달라졌다면 원본 파일의 저장소 주소를 검토하고, 기존 행의 수정은 별도 확인 후 진행합니다. **`local-seed.sql`을 운영에 적용하지 않습니다.**

초기화 후 앱 계정의 세션에서 확인합니다.

```sql
SELECT to_regclass('public.member'), to_regclass('public.app'),
       to_regclass('public.template'), to_regclass('public.rag_chunk');
SELECT extname, extversion FROM pg_extension WHERE extname = 'vector';
SELECT name FROM template WHERE name IN ('frontend', 'fullstack') ORDER BY name;
SELECT count(*) FROM data_source
WHERE target = 'SHARED_RDBMS' AND key IS NULL;
```

기대 결과는 네 테이블 이름, `vector` 확장, 템플릿 두 종류와 해당 데이터 소스입니다. 스크립트는 스키마 버전 관리 도구가 아니므로 기존 DB의 `app` 테이블이 있다는 사실만으로 최신 버전이라고 판단하지 않습니다. [DB 변경 이력](../docs/wiki/02-architecture/db-changes/README.md)의 필요한 `up` SQL은 같은 스크립트의 `--seed <검토한 SQL 파일>`로 별도 적용합니다. 빈 DB에 최신 공통 스키마를 적용한 경우에는 과거 `up` SQL을 일괄 재실행하지 않습니다.

### 11.7 최초 관리자 이후 서비스 토큰 연결

서비스 토큰은 **인증 서버 기동 → 실제 로그인 → 최초 ADMIN 준비 → 발급 → SSM 등록 → Secret 참조 활성화 → 실행 서버 재시작·호출 확인** 순서로 준비합니다. 외부 시스템에서 발급하는 GitLab·Jenkins·Argo CD API 토큰과 구분합니다.

인증 서버의 발급 도구는 ADMIN 액세스 JWT 파일을 입력으로 받습니다. 담당자가 승인된 방법으로 얻은 유효한 관리자 JWT를 저장소 밖 접근 제한 파일에 준비합니다. JWT는 단기 만료되므로 필요하면 다시 로그인하고, 원문을 셸 인자·로그·문서에 넣지 않습니다. 아래 경로·인증 주소는 **대체할 자리표시자**이며, 대상 환경에 맞게 바꾸고 기존 파일을 덮어쓰지 않는 출력 경로를 사용합니다.

```bash
node auth/scripts/issue-instrumentation-token.mjs --auth-origin <HTTPS 인증 origin> --admin-token-file <접근 제한 관리자 JWT 파일> --purpose HEALTH_CHECK --output <health-check 토큰 파일>
```

| `--purpose` | SSM 경로 접미사 (`<ssmPrefix>/service-tokens/` 아래) | 동일 토큰을 사용할 곳 |
| --- | --- | --- |
| `HEALTH_CHECK` | `health-check` | 인증 서버의 검증값, 운영 관리의 앱 health 호출값 |
| `PROMETHEUS` | `prometheus` | 인증 서버의 검증값, Prometheus의 앱 지표 수집 파일 |
| `METRICS_TARGETS` | `metrics-targets` | 운영 관리의 검증값, Prometheus의 수집 대상 조회 파일 |
| `OPS_DEPLOYMENT_INTERNAL` | `ops-deployment-internal` | 배포 백엔드의 검증값, 운영 관리의 내부 호출값 |
| `DEPLOYMENT_OPS_INTERNAL` | `deployment-ops-internal` | 운영 관리의 검증값, 배포 백엔드의 내부 호출값 |

각 purpose를 발급해 해당 SecureString 경로에 등록합니다. 토큰을 검증자와 사용자별로 다시 발급하면 서로 다른 JWT가 되어 검증이 실패하므로 **한 번 발급한 같은 파일**을 연결합니다. SSM 등록·서버 파일 배치 방법과 Secret 활성화 항목은 [인증 서버의 발급·등록 도구](../auth/README.md#관리자-발급-api와-파일-저장), [운영 비밀값 등록 절차](../docs/wiki/03-conventions/aws-infra-setup.md#10-5-모니터링알림-비밀값-켜기)를 따릅니다. 토큰 만료·교체 시에도 양쪽 값을 함께 교체하고 재시작합니다.

SSM에 값이 준비된 항목만 11.5절의 대응 값을 `true`로 바꿉니다. 헬스체크 토큰은 `secrets.auth.healthCheckToken`과 `secrets.ops.healthCheckToken`을 함께, 내부 호출 JWT는 `opsDeploymentInternal.enabled`와 `deploymentOpsInternal.enabled`를 각각 연결합니다. 썸네일 공유 키·Argo CD 웹훅 토큰·LLM 키는 위 purpose로 발급하는 JWT가 아니므로 해당 기능별 절차로 따로 준비합니다.

현재 운영 차트는 RAG의 API 키뿐 아니라 LLM 주소·모델도 `deployment-env`에서 읽도록 설정되어 있습니다. `secrets.deployment.ragLlmBaseUrl`·`ragLlmModel`을 켤 때는 `<ssmPrefix>/deployment/rag-llm-base-url`·`rag-llm-model`도 먼저 준비합니다. 이때 `rag.llm.baseUrl`·`rag.llm.model`의 코드 기본값을 실제 운영 적용값으로 기록하지 않습니다.

플랫폼 백엔드 health의 `UP`만으로 서비스 토큰 연결 성공을 판단하지 않습니다. 실제 내부 API 호출, 보호된 앱 health·지표 접근과 Prometheus 수집까지 확인한 뒤 10.4절에 결과를 남깁니다.

## 12. 종료, 데이터 보존과 문제 해결

백엔드와 프론트는 실행 중인 터미널의 `Ctrl+C`로 종료합니다. 공용 인프라는 다음과 같이 관리합니다.

| 명령·작업 | 결과 |
| --- | --- |
| `docker compose stop` | 공용 컨테이너 중지. 영속 볼륨 유지 |
| `docker compose down` | 공용 컨테이너·네트워크 제거. 영속 볼륨 유지 |
| `docker compose up -d --build --wait` | 보존한 볼륨으로 재기동 |
| `docker compose down -v` | **플랫폼·앱 DB, Jenkins 설정·토큰, SeaweedFS 파일 등 Compose 볼륨 데이터 삭제**. 폐기할 로컬 환경에서만 사용 |
| Docker Desktop Kubernetes 초기화 | 로컬 클러스터 리소스·Harbor 등의 상태 영향. Compose 종료와 별도 |

Redis는 영속화하지 않으므로 재시작하면 로그인 세션과 MCP 연결 등록이 사라질 수 있습니다. 재로그인·도구 재연결이 필요합니다. 운영 이관 때는 플랫폼 DB와 앱 DB, 객체 저장소, 배포 정의·이미지를 함께 보존하고 백업 복원 검증을 전환 전에 수행합니다.

| 증상 | 우선 확인할 원인과 조치 |
| --- | --- |
| Compose가 시작 전에 중단됨 | `.env`의 필수 비밀번호·S3 키·웹훅 값 확인, `docker compose config --quiet` 실행 |
| 인증 서버가 Redis 접속 실패 | `REDIS_PASSWORD`와 `AUTH_REDIS_PASSWORD` 일치, 로컬 포트 `16379` 확인 |
| DB 초기화에서 `vector` 확장 오류 | Compose의 pgvector 이미지 사용 여부와 초기화 로그 확인 |
| 백엔드가 스키마 검증 실패 | 새 코드와 기존 볼륨의 스키마 차이 확인. 데이터 보존 시 필요한 변경 이력 적용 |
| 배포 API가 로그인 후에도 401 | 배포 백엔드가 `local`인지 확인. `e2e` 사용, issuer·audience·공개키 일치 확인 |
| 운영 API가 뜨지 않음 | JWT 공개키와 가짜 구현 허용 설정 확인. 로컬 예제의 `OPS_ALLOW_FAKES=true`와 실제 기능 설정 구분 |
| TLS 파일 없음·인증서 경고 | `.local-certs` 파일명·호스트 이름·mkcert CA 신뢰 확인. worktree별 파일 존재 확인 |
| 중앙 인증 주소 접속 실패 | 로컬 Gateway·인증 HTTPRoute·호스트 인증 서버 8082 확인 |
| 로그인은 됐지만 세션 확인 실패 | 포털·인증 도메인 혼용, 허용 Origin, 성공 URL, Entra Redirect URI 확인 |
| 프론트가 포트 사용 중 오류 | 다른 서버·worktree가 5173·5174를 점유하는지 확인 |
| Jenkins API 401·웹훅 거부 | API 토큰, 호출 계정, 양쪽 웹훅 토큰 확인. Jenkins 볼륨 초기화 후 토큰 재발급 |
| 빌드 성공 후 앱 주소가 안 열림 | 산출물 업로드 설정, 배포 정의 테스트 브랜치, Argo CD 동기화·Healthy 상태 확인 |
| 앱 pod가 `ImagePullBackOff` | Harbor·이미지 아키텍처·노드 레지스트리 설정 확인. `check-harbor.sh`로 진단 |
| 로그·지표가 비어 있음 | 실제 수집기와 조회 주소·토큰 미설정 여부 확인. 데이터 없음과 수집 실패 구분 |
| RAG 공개 요청이 `ERR-RAG-06` | 모델 경로, LLM 모델·주소·인증값·네트워크 연결 확인 |

추가 사례는 [로컬 통합 실행 문제 해결](../docs/wiki/03-conventions/local-e2e.md#7-다시-로그인해야-하는-경우와-문제-해결)과 [AWS 인프라 문제 해결](../docs/wiki/03-conventions/aws-infra-troubleshooting.md)을 참고합니다.

## 13. 최종 제출 전 보완할 항목

- [ ] 최종 인계 커밋·태그와 작성 기준일 확정.
- [ ] 새 PC에서 4~10절 재현 후 실제 버전, 소요 자원과 실행 결과 기록.
- [ ] 최종 대상 서버 구성, DNS·네트워크 조건, 저장소 접근·비밀값 인계 경로 확정. 실제 비밀값과 내부 주소는 본문에 기재하지 않음.
- [ ] 별도 배포 정의 저장소와 템플릿 저장소의 기준 커밋·설정 인계.
- [ ] 운영 DB 적용 버전, `vector` 확장, 앱 DB·샘플 데이터 준비 상태 확인.
- [ ] 운영 관리의 런타임 제어·백업·테이블 삭제가 실제 연동을 사용하는지 설정별로 확인. 가짜 구현의 성공 결과를 실제 인프라 동작으로 기록하지 않음.
- [ ] 플랫폼 빌드·단위/통합 테스트·전체 배포 흐름의 실행 결과와 생략한 검사 기록.
- [ ] 기존 데이터 이관 시 DB·S3·이미지·Jenkins 백업, 복원 결과, 서비스 전환·복구 순서 확정.
- [ ] 제출 양식에 맞는 설치 화면·검증 결과와 PDF/Word 변환본 필요 여부 확인.

## 참고 문서

- [개발 환경](../docs/wiki/03-conventions/dev-environment.md), [로컬 통합 실행](../docs/wiki/03-conventions/local-e2e.md)
- [인증 개발 가이드](../docs/wiki/03-conventions/auth-sso-development.md), [로컬 도메인 규칙](../docs/wiki/03-conventions/local-domains.md)
- [시스템 아키텍처](../docs/wiki/02-architecture/system-architecture.md), [DB 변경 이력](../docs/wiki/02-architecture/db-changes/README.md)
- [AWS 인프라 구축 매뉴얼](../docs/wiki/03-conventions/aws-infra-setup.md), [플랫폼 Helm 차트](../infra/helm/platform-apps/README.md)
- [Jenkins](../infra/jenkins/README.md), [Terraform](../infra/terraform/README.md), [Ansible](../infra/ansible/README.md)
