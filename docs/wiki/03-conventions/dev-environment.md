# 개발 환경

팀원 모두가 같은 버전으로 개발하기 위한 기준입니다. 버전을 바꾸면 이 문서와 [기술 스택](../02-architecture/tech-stack.md#버전-확정-시-기입)을 함께 갱신합니다.

사용자 PC의 GSCode 시작 도우미는 C#/.NET Tray 대신 기존 PowerShell을 사용합니다. NSIS 1.1.0부터 WSL2·Docker Desktop을 필수로 준비하며, 가상화 활성화·필요한 UAC 승인·Windows 재부팅 후 재실행이 필요할 수 있습니다. Ubuntu 배포판이나 호스트 JDK·Node.js·.NET을 자동으로 추가하지 않습니다. 상세 흐름은 [시작 도우미](start-launcher.md#wsl2docker-필수-준비-110-s15p31a406-470)와 [ADR 0049](../02-architecture/adr/0049-wsl-docker-local-runtime.md)을 따릅니다. 아래 플랫폼 개발자용 버전 기준은 유지합니다.

사용자 앱의 로컬 개발·시연도 Docker Desktop의 WSL2 Linux 엔진을 기본으로 합니다(2026-11-09 사용자 요청). 앱별 실행 구성을 준비해 가상 샘플데이터로 주요 기능을 보여 주고 앱 전용 저장은 PostgreSQL 16 영속 볼륨으로 확인합니다. 플랫폼 저장소 자체의 개발 명령과 사용자 앱 실행 절차를 구분하며, 상세 기준은 [시작 도우미](start-launcher.md)와 템플릿의 `AGENTS.md`를 따릅니다.

## Frontend (운영 관리 `ops/frontend`)

### 꼭 맞춰야 하는 것

| 항목 | 기준 | 비고 |
| --- | --- | --- |
| Node.js | **24 LTS** (24.12 이상) | `ops/frontend/.nvmrc` = `24`. 세팅 시 확인한 버전은 24.22.0 |
| npm | 11.x | Node 24에 포함되어 함께 설치됩니다. 세팅 시 확인한 버전은 11.19.1 |
| 의존성 설치 | **`npm ci`** | `npm install`을 쓰지 않습니다 (아래 설명) |

- 라이브러리 버전은 `package-lock.json`에 잠겨 있습니다. `npm ci`는 이 파일에 적힌 버전을 그대로 설치하므로 팀원 모두 같은 버전을 쓰게 됩니다.
- `npm install`은 `package.json`의 `^` 범위 안에서 더 새 버전을 받아 `package-lock.json`을 바꿀 수 있어, 팀원마다 버전이 달라지는 원인이 됩니다.
- 라이브러리를 추가하거나 올릴 때만 `npm install <패키지>`를 쓰고, 바뀐 `package-lock.json`을 같은 커밋에 넣습니다.
- `package.json`의 `engines`는 Node 22.18 이상도 허용하지만, 팀 기준은 Node 24입니다.

### 잠겨 있는 주요 라이브러리 버전

`package-lock.json` 기준입니다(2026-10-16). 실제 기준은 항상 `package-lock.json`입니다.

| 구분 | 라이브러리 | 버전 |
| --- | --- | --- |
| 프레임워크 | Vue | 3.5.44 |
| | Vue Router | 5.4.0 |
| | Pinia | 4.1.0 |
| UI | `x-` 컴포넌트 (직접 구현, `src/components/x/`) | - |
| | Reka UI (x- 컴포넌트 내부의 접근성 프리미티브) | 2.11.0 |
| | Lucide (`@lucide/vue`, `x-icon`이 아이콘을 그릴 때만) | 1.59.0 |
| 폰트 | Pretendard | 1.3.9 |
| 빌드 | Vite | 8.3.4 |
| | TypeScript | 6.0.3 |
| | vue-tsc | 3.3.13 |
| 테스트 | Vitest | 4.1.11 |
| | @vue/test-utils | 2.5.1 |
| 린트·포맷 | ESLint | 10.12.0 |
| | Oxlint | 1.82.0 |
| | Prettier | 3.9.6 |

### 처음 세팅하기

```sh
cd ops/frontend
node -v          # v24.x.x 인지 확인 (nvm 사용 시: nvm use)
npm ci           # package-lock.json 기준으로 설치
npm run dev      # http://localhost:5173
```

### UI 컴포넌트 추가·수정 (x- 컴포넌트)

```sh
cd deployment/frontend
npm run sync:x         # 원본 src/components/x/를 운영 관리·두 템플릿에 복사
npm run check:x        # 복사본이 원본과 같은지 확인 (CI도 같은 검사를 합니다)
```

- 원본은 `deployment/frontend/src/components/x/`입니다. 새 컴포넌트는 `DESIGN.md`의 태그 이름·props를 따라 원본에 만들고, `index.ts`와 `components.d.ts`에 등록한 뒤 복사합니다.
- 아이콘 이름이 대응표(`icons.ts`)에 없으면 `ICONS.md`에 있는 이름으로 가장 가까운 Lucide 아이콘을 더합니다.

### 개발 서버

- **SSO·로그인 개발은 `npm run dev:https`로 실행합니다.** 인증서 준비, 환경변수, 콜백 처리는 [인증 개발 가이드](auth-sso-development.md)를 먼저 읽습니다. deployment는 HTTPS 5173, ops는 HTTPS 5174를 사용합니다.

- 개발 서버는 `/api` 요청을 운영 관리 백엔드(`http://localhost:8080`)로 프록시합니다.
- VS Code를 쓰면 `ops/frontend/.vscode/extensions.json`의 추천 확장(Vue Official, ESLint, Prettier, Oxc 등)을 설치합니다.

### 커밋 전에 확인

```sh
npm run lint        # Oxlint → ESLint (자동 수정 포함)
npm run format      # Prettier
npx vitest run      # 단위 테스트
npm run build       # 타입 체크 + 빌드
```

## Backend 빌드 (공통)

인증 서버(`auth`), 배포 플랫폼(`deployment/backend`), 운영 관리(`ops/backend`), 공통 모듈(`common/auth-token`)은 저장소 루트의 Gradle 멀티 프로젝트입니다([ADR 0008](../02-architecture/adr/0008-backend-multi-project-shared-jwt.md)). Gradle wrapper는 루트에 하나만 있습니다.

Gradle 배포본을 처음 받는 CI·Docker 빌드에서 일시적인 응답 지연으로 즉시 실패하지 않도록, 루트 Wrapper의 네트워크 제한 시간은 60초이고 다운로드 실패 시 최대 3회 재시도합니다. 재시도 간 대기는 1초부터 두 배씩 늘어납니다. 설정은 `gradle/wrapper/gradle-wrapper.properties`에서 관리하며, 재시도 후에도 다운로드하지 못하면 빌드를 실패로 처리합니다([Gradle Wrapper 재시도 설정](https://docs.gradle.org/current/userguide/gradle_wrapper.html#sec:download_retries)).

```sh
./gradlew build                  # 백엔드 전체: 컴파일 + ktlint + 테스트
./gradlew :deployment:bootRun    # 모듈 하나 실행 (auth, deployment, ops)
./gradlew :ops:ktlintFormat      # 모듈 하나 포맷
```

플러그인 버전, JDK 21, Kotlin 컴파일 옵션, ktlint 버전은 루트 `build.gradle.kts`에서만 바꿉니다.

## Backend (운영 관리 `ops/backend`)

JDK 21, Docker, IntelliJ 실행 설정, 회사 네트워크(TLS 프록시) 대응은 [`ops/backend/README.md`](../../../ops/backend/README.md)를 참고합니다.

공용 DB 백업 실행 이미지에는 PostgreSQL 16 도구가 포함됩니다. 로컬의 백업·삭제 검증은 PostgreSQL 16 서버·클라이언트가 필요하고, CI는 전용 `ops-backup-tests` 잡이 이를 준비해 일반 빌드에서 건너뛰는 DB 테스트의 실행까지 확인합니다. 보고서 누락 검사는 Python 3 표준 라이브러리를 사용합니다([명령과 CI 구성](../../../ops/backend/README.md#실행-이미지와-ci-백업-검증)).

## 배포 플랫폼 (`deployment/`)

배포 포털(`deployment/frontend`)과 플랫폼 API(`deployment/backend`)도 위와 같은 버전·규칙을 따릅니다
(Node 24 + `npm ci`, x- 컴포넌트 + Pretendard, JDK 21 + Gradle wrapper, 로컬 PostgreSQL 16은 Docker Compose).
실행 방법은 [`deployment/README.md`](../../../deployment/README.md)를 참고합니다.
