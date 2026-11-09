# 로컬 검사

`gscode-deploy`가 확인용 배포를 요청하기 전에 돌리는 검사다. 빌드·테스트는 플랫폼 CI와 같은 공개 도구와 명령을 쓴다. 거버넌스 문서 대조와 Trivy 의존성 검사는 [보안 사전 검사](security-preflight.md)를 따른다. 플랫폼의 구조·비밀정보 검사와 배포 이미지 검사는 CI에서 실행한다. 로컬 결과는 플랫폼에 넘기지 않는다.

[기획·코드·플랫폼 결과의 확인 범위](../../gscode-plan/references/verification-scope.md)에 따라 기획은 사용자 요청과 대화로 검토한다. 아래 기존 코드 검사에 앱별 선택지·시안 JSON 테스트나 별도 요구 채점기를 추가하지 않는다. `test_selection_ui.mjs`·`test_dynamic_preview.mjs`는 스킬 지원 도구의 개발용 회귀 검사이며 사용자 앱의 배포 선행 조건이 아니다. 실제 플랫폼 CI/CD의 실행 결과는 로컬 결과와 별도로 확인한다.

## 1. 실행 순서

앱에 DB 마이그레이션·초기화 코드가 있으면 [로컬 시드와 공통 마이그레이션 분리](../../gscode-plan/references/local-database.md#같은-구조-별도-데이터)를 읽고 변경한 SQL·초기화·빌드 리소스도 확인한다. DB 파일이 Git에 없다는 이유만으로 로컬 가상 데이터가 배포에 없다고 판정하지 않는다. 단순 문자열 검출로 모든 데이터 입력을 금지하지 않고 요구사항상 필요한 기준 데이터인지 확인한다.

기본 실행 환경은 Docker Desktop의 WSL2 Linux 엔진이다. 앱별 Compose 또는 기존 로컬 실행 구성을 확인하고 Node.js 24·JDK 21·PostgreSQL 16 등 템플릿의 버전에 맞는 컨테이너에서 실행한다. 로컬 가상 샘플데이터로 주요 기능을 직접 시연한 뒤 아래 검사 명령을 실행한다. 호스트에 Node.js·JDK를 추가 설치하도록 요구하지 않는다.

### Docker와 로컬 DB 의존성 확인

개발·검사·배포 요청 범위에서 해당 앱의 로컬 컨테이너를 실행한다. 먼저 실제 Compose 파일과 서비스·볼륨·포트를 읽고 로컬 WSL2 Linux 엔진인지 확인한다. 실행 구성이 없으면 승인된 기능에 필요한 로컬 개발 구성을 준비하고 실행 명령을 README에 남긴다. 템플릿에 Compose가 이미 있다고 가정하거나 서비스 이름을 지어내지 않는다. 원격 context·공유 리소스·Docker 보안 설정은 변경하지 않는다.

명령 실행 전 스크립트·Gradle 작업·테스트의 실행 환경을 읽는다. 아래 명령은 컨테이너 안 작업 명령이며, 실제 서비스와 작업 폴더에 맞춰 Compose exec 또는 run으로 실행한다. Docker API가 필요한 Testcontainers는 로컬 Docker 엔진을 사용하는 별도 테스트 실행 경로를 확인·준비한다. 앱 런타임과 테스트 실행 리소스·DB를 분리하고 테스트 정리가 개발 DB에 적용되지 않게 한다. 실제 권한·엔진 문제로 실행하지 못하면 해당 범위를 미확인으로 알린다. 테스트 삭제·skip 추가·단언 약화·-x test로 우회하지 않는다.

DB가 있는 앱은 [로컬 개발용 DB와 배포용 DB](../../gscode-plan/references/local-database.md)에 따라 앱별 PostgreSQL 16 볼륨과 로컬 샘플 시드를 준비한다. 브라우저가 실제 로컬 API·DB로 조회·입력·저장하는지 확인하고, 새로고침·컨테이너 재시작 후 보존·필요한 중복 차단을 검증한다. 볼륨 삭제나 기존 개발 데이터 초기화로 환경 오류를 덮지 않는다.

테스트가 환경 미준비로 스스로 건너뛰면 해당 범위를 검증 통과로 기록하지 않는다. 컨테이너 로그와 연결·포트·이미지 상태로 실제 원인을 확인한다. 로컬에서 구현 가능한 범위를 먼저 검증하고, 끝내 차단된 동작은 원인과 함께 알린다. 확인용 환경의 실제 데이터·인증·권한 검증 결과도 별도로 기록한다.

저장소 루트에서 시작한다. `frontend/`, `backend/`의 위치는 표준 템플릿을 따른다. 오래 걸리는 명령(의존성 설치, Gradle)은 시간 제한을 10분 이상으로 두고 실행한다.

먼저 `frontend/package.json`의 scripts에 `gscode:check`가 있으면 내용을 읽고 필요한 서비스와 DB를 준비한 뒤 컨테이너에서 실행한다. 실행 불가능한 환경 의존 항목이 섞여 있으면 가능한 독립 명령을 수행하고 나머지를 미확인으로 기록한다. 설정이나 스크립트를 고쳐 통과시키지 않는다. 아래 순서는 묶음 명령이 없을 때도 쓴다.

| 순서 | 대상 | 명령 (작업 폴더) | CI 단계 |
| --- | --- | --- | --- |
| 1 | 모든 앱 | `npm ci --no-audit --no-fund` (`frontend/`) — [의존성 설치 조건](#2-의존성-설치-조건)에 해당할 때만 | Build |
| 2 | 모든 앱 | `npx --no-install vue-tsc --build` (`frontend/`) | Build |
| 3 | 모든 앱 | `npx --no-install vite build` (`frontend/`) 후 `frontend/dist/index.html`이 있는지 확인 | Build |
| 4 | `fullstack`만 | `./gradlew bootJar`와 `./gradlew test` (`backend/`, JDK 개발 컨테이너). 테스트에 필요한 DB·Docker API 조건을 확인하고 모두 준비된 기존 실행 경로에서는 `./gradlew bootJar test`를 쓴다 | Build, Test |
| 5 | 모든 앱 | `npx --no-install vitest run` (`frontend/`) | Test |
| 6 | `frontend/package.json`에 `@playwright/test`가 있는 앱 | `npx --no-install playwright test --forbid-only` (`frontend/`). 템플릿의 Edge 설정을 유지하며 준비된 호스트 Edge 또는 버전이 맞는 브라우저 검사 컨테이너에서 실행한다 | Test |

- 앞 순서가 실패해도 4~6번(테스트)은 함께 돌려 결과를 한꺼번에 보여 준다. 1~3번이 실패하면 뒤 순서는 돌리지 않는다.
- 6번(E2E)의 API 응답은 테스트가 `page.route`로 정한다. 이 테스트 외에 실행 중인 로컬 앱의 샘플데이터 조회·저장·보존을 직접 확인한다. 템플릿의 `@playwright/test` 버전·설정은 유지한다. 기본 Edge 설정과 맞는 실행 환경을 사용하고, 컨테이너에 브라우저가 없으면 호환되는 검사 이미지와 실행 경로부터 확인한다. 표준 파이프라인의 Playwright 이미지에 포함된 Chromium을 쓸 때는 CI=true를 전달해 기존 설정의 CI 경로로 실행한다. 호스트 브라우저 자동 설치나 검사를 약화하는 설정 변경으로 우회하지 않는다.
- Lint(`npm run lint`)는 실행하지 않는다. 템플릿의 lint 명령은 `--fix`로 파일을 고치기 때문이다. 사용자가 원하면 동의를 받고 실행하며, 바뀐 파일을 보여 준다. CI의 Lint 단계는 파일을 고치지 않고 검사만 한다.
- `frontend/dist/`, `backend/build/`처럼 검사가 만든 결과물은 commit 대상이 아니다(템플릿의 `.gitignore`가 뺀다). `.gitignore`를 고치지 않는다.
- 검사 명령, 검사 설정, 테스트 파일을 바꿔서 통과시키지 않는다([로컬 검사](../SKILL.md#32-로컬-검사-질문-없음)).

## 2. 의존성 설치 조건

`npm ci`는 `node_modules`를 지우고 다시 받으므로 꼭 필요할 때만 실행한다.

- `frontend/node_modules`가 없을 때
- 이번에 올릴 변경에 `frontend/package.json` 또는 `frontend/package-lock.json`이 들어 있을 때. CI는 `npm ci`로 설치하므로 두 파일이 서로 맞지 않으면 CI에서 실패한다. 이 경우 `npm install`로 lock을 고치지 말고, 먼저 `npm ci`로 확인한다. 실패하면 두 파일이 맞지 않는다고 설명하고, 동의를 받아 `npm install`로 lock을 다시 만든 뒤 처음부터 검사한다.

## 3. 실패한 CI 단계 재현

[실패 정보 모으기](../SKILL.md#41-실패-정보-모으기-질문-없음)에서 재현이 필요할 때 사용한다.

플랫폼이 실패 사유나 로그를 주지 않을 때, 실패한 단계만 로컬에서 같은 명령으로 돌려 본다.

| 실패한 단계 | 로컬에서 할 일 |
| --- | --- |
| Verify | 저장소 루트의 `gscode.yaml`이 있는지, `type`이 앱 형태와 대응하는지([프로젝트 찾기](../SKILL.md#2-프로젝트-찾기-질문-없음)), `frontend/package.json`·`frontend/package-lock.json`이 commit돼 있는지, `fullstack`이면 `backend/`의 Gradle Wrapper(`gradlew`, `gradle/wrapper/`)와 `settings.gradle.kts`·`build.gradle.kts`가 commit돼 있는지 `git ls-files`로 본다. 그 밖의 구조 검사는 로컬에서 재현하지 않는다 |
| Build | [실행 순서](#1-실행-순서)의 1~3번, `fullstack`이면 `bootJar` |
| Test | 위 실행 순서의 환경 의존성을 확인한 뒤 개발 컨테이너에서 4번(`test`), 5번, 6번(E2E)을 수행한다. CI가 E2E 버전 불일치로 실패하면 `frontend/package.json`의 `@playwright/test`를 템플릿 버전으로 되돌린다 |
| Lint | `npx --no-install oxlint`와 `npx --no-install eslint .`(`frontend/`)를 `--fix` 없이 돌린다. 백엔드 ktlint는 재현하지 않고 `get_failure_reason`의 위치와 규칙으로 고친다. Lint 설정 파일과 Lint를 끄는 주석으로 피하지 않는다 |
| Push Image | 재현하지 않는다(플랫폼 단계) |
| Security Scan | [보안 사전 검사](security-preflight.md)의 의존성 검사로 앱 라이브러리를 확인한다. 실제 배포 이미지 결과는 `get_dev_security_scan`에서 읽고 기반 이미지 문제와 구분한다 |
| Deploy Dev | 로컬 개발 컨테이너와 PostgreSQL에서 같은 앱의 기동·저장을 확인하고, 배포 환경에만 필요한 변수 이름은 `get_env_variables`와 대조한다. 로컬 샘플 동작과 플랫폼의 실제 데이터·권한은 구분한다. 빠진 비밀정보는 포털에 등록하게 안내한다([비밀정보가 들어간 경우](../SKILL.md#44-비밀정보가-들어간-경우)) |

재현한 결과는 "로컬에서 같은 검사를 돌려 보니"로 시작해 설명하고, 플랫폼이 실제로 본 오류와 같다고 단정하지 않는다.

## 4. 도구가 없을 때

- 호스트에 `node`·`npm`·Java가 없더라도 Docker 개발 이미지에서 템플릿 버전의 도구를 사용한다. 이미지·네트워크·권한 문제는 실제 오류를 조사한다.
- Docker Desktop·WSL2가 준비되지 않았으면 시작 도우미의 필수 준비 절차를 안내한다. 설치·재부팅·UAC·약관·보안 권한이 필요한 작업은 해당 호스트 절차를 따른다.
- 설치 명령을 사용자 동의 없이 실행하지 않는다. 관리자 권한이 필요한 설치는 하지 않는다.
- 도구가 없어 검사를 못 했으면 [로컬 검사](../SKILL.md#32-로컬-검사-질문-없음)에 따라 미완료 범위와 이유를 기존 배포 동의 안내에 포함한다. 같은 배포에 이미 동의했다면 알려 준 뒤 플랫폼 검사로 진행하고 `no_local_tools` 질문을 추가하지 않는다. 정책상 필수 검사는 생략하지 않는다.
