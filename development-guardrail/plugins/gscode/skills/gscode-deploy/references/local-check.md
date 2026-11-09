# 로컬 검사

`gscode-deploy`가 확인용 배포를 요청하기 전에 돌리는 검사다. 빌드·테스트는 플랫폼 CI와 같은 공개 도구와 명령을 쓴다. 거버넌스 문서 대조와 Trivy 의존성 검사는 [보안 사전 검사](security-preflight.md)를 따른다. 플랫폼의 구조·비밀정보 검사와 배포 이미지 검사는 CI에서 실행한다. 로컬 결과는 플랫폼에 넘기지 않는다.

[기획·코드·플랫폼 결과의 확인 범위](../../gscode-plan/references/verification-scope.md)에 따라 기획은 사용자 요청과 대화로 검토한다. 아래 기존 코드 검사에 앱별 선택지·시안 JSON 테스트나 별도 요구 채점기를 추가하지 않는다. `test_selection_ui.mjs`·`test_dynamic_preview.mjs`는 스킬 지원 도구의 개발용 회귀 검사이며 사용자 앱의 배포 선행 조건이 아니다. 실제 플랫폼 CI/CD의 실행 결과는 로컬 결과와 별도로 확인한다.

## 1. 실행 순서

앱에 DB 마이그레이션·초기화 코드가 있으면 [로컬 시드와 공통 마이그레이션 분리](../../gscode-plan/references/local-database.md#같은-구조-별도-데이터)를 읽고 변경한 SQL·초기화·빌드 리소스도 확인한다. DB 파일이 Git에 없다는 이유만으로 로컬 가상 데이터가 배포에 없다고 판정하지 않는다. 단순 문자열 검출로 모든 데이터 입력을 금지하지 않고 요구사항상 필요한 기준 데이터인지 확인한다.

기본은 PC의 Node.js·npm과 JDK로 직접 검사·실행하는 방식이다. 앱의 `.nvmrc`와 Gradle toolchain에 맞는 버전을 확인하고 기존 설치를 재사용한다(현재 표준 템플릿은 Node.js 24·JDK 21). 프론트엔드는 Node.js 개발 서버, fullstack 백엔드는 JDK·Gradle Wrapper를 사용한다. 화면·백엔드 실행과 가능한 코드 검사는 로컬에서 수행하며, DB 연결 미준비로 확인할 수 없는 동작만 확인용 앱 검증으로 남긴다.

### Docker와 로컬 DB 의존성 확인

사용자 앱의 개발·배포 동의는 로컬 Docker 사용 동의가 아니다. Docker Desktop·엔진·컨테이너·Compose·Testcontainers를 설치·기동·재기동·복구·재시도하지 않는다. Docker를 별도로 명시적으로 요청한 경우에만 해당 범위에서 다룬다.

명령 실행 전 스크립트·Gradle 작업·테스트가 Docker나 로컬 DB를 필요로 하는지 읽어 확인한다. Docker 의존 검사는 로컬에서 실행하지 않고 미실행·차단과 이유를 기록한다. 이미 분리된 Docker 비의존 단위 검사와 빌드는 실행할 수 있다. 검사를 분리한다는 이유로 테스트 삭제·skip 추가·단언·검사 설정 변경·`-x test` 등을 사용하지 않는다. 앱의 저장 방식도 임시 메모리·브라우저 저장으로 바꾸지 않는다.

Zonky Embedded PostgreSQL을 사용하는 앱은 [로컬 개발용 DB와 배포용 DB](../../gscode-plan/references/local-database.md)에 따라 실제 PostgreSQL 16과 영속 개발 경로를 확인한다. 준비된 Docker 비의존 DB 테스트·로컬 저장 검증은 실행할 수 있다. DB 의존성만으로 검사를 생략하지 않는다. 테스트 정리·Gradle clean·앱 종료가 사용자의 개발 DB를 지우지 않는지 확인하고, 배포 전에 로컬 DB 파일·설정·바이너리·로컬 자동 기동의 제외 여부를 확인한다.

기존 테스트가 Docker 부재 시 스스로 건너뛰도록 되어 있더라도 해당 결과를 DB 검증 통과로 기록하지 않는다. 코드·단언 실패와 Docker·DB 환경 미준비를 실제 오류로 구분한다. 환경 미준비만 남으면 기존 배포 동의 범위에서 플랫폼 CI/CD로 진행하고, 실제 저장·새로고침 후 보존·예약 중복 차단은 성공한 확인용 앱 주소에서 확인한다. 확인용에서 검증해도 로컬 차단 기록은 유지한다.

저장소 루트에서 시작한다. `frontend/`, `backend/`의 위치는 표준 템플릿을 따른다. 오래 걸리는 명령(의존성 설치, Gradle)은 시간 제한을 10분 이상으로 두고 실행한다.

먼저 `frontend/package.json`의 `scripts`에 `gscode:check`가 있으면 내용을 읽는다. Docker 자동 실행이나 준비되지 않은 DB 의존 검사가 없으면 저장소 루트나 `frontend/`에서 `npm run gscode:check`를 실행한다. 실행 불가능한 의존 검사가 섞여 있으면 묶음 명령은 실행하지 않고 아래의 가능한 독립 명령만 실행하며 나머지는 미실행으로 기록한다. 준비된 Zonky 기반 검사를 차단하지 않으며 스크립트를 고쳐 통과시키지 않는다. 아래 순서는 묶음 명령이 없을 때도 쓴다.

| 순서 | 대상 | 명령 (작업 폴더) | CI 단계 |
| --- | --- | --- | --- |
| 1 | 모든 앱 | `npm ci --no-audit --no-fund` (`frontend/`) — [의존성 설치 조건](#2-의존성-설치-조건)에 해당할 때만 | Build |
| 2 | 모든 앱 | `npx --no-install vue-tsc --build` (`frontend/`) | Build |
| 3 | 모든 앱 | `npx --no-install vite build` (`frontend/`) 후 `frontend/dist/index.html`이 있는지 확인 | Build |
| 4 | `fullstack`만 | 기본은 Windows `.\gradlew.bat bootJar`, 그 밖 `./gradlew bootJar` (`backend/`). Docker 비의존 검사임을 확인한 경우에만 `.\gradlew.bat test` 또는 `./gradlew test`. 별도로 Docker 사용을 요청받고 실행 조건을 확인한 경우에는 기존 `.\gradlew.bat bootJar test`·`./gradlew bootJar test`를 사용한다 | Build, Test |
| 5 | 모든 앱 | `npx --no-install vitest run` (`frontend/`) | Test |
| 6 | `frontend/package.json`에 `@playwright/test`가 있는 앱 | `npx --no-install playwright test --forbid-only` (`frontend/`). 3번이 만든 `frontend/dist`를 띄워 PC에 설치된 Edge로 확인한다 | Test |

- 앞 순서가 실패해도 4~6번(테스트)은 함께 돌려 결과를 한꺼번에 보여 준다. 1~3번이 실패하면 뒤 순서는 돌리지 않는다.
- 6번(E2E)은 Docker와 백엔드·DB 없이 돈다. API 응답은 테스트가 `page.route`로 정하므로, 실제 저장·보존은 확인용 주소에서 확인한다. 브라우저를 내려받지(`npx playwright install`) 않는다. Edge가 없거나 실행되지 않으면 E2E는 로컬 미실행으로 기록하고 CI 결과를 따른다. `@playwright/test`의 버전은 CI의 브라우저 이미지와 같아야 하므로 바꾸지 않는다.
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
| Test | [실행 순서](#1-실행-순서)의 환경 의존성 확인을 먼저 수행한 뒤 가능한 4번(`test`), 5번, 6번(E2E)만 실행한다. Docker 의존 검사는 로컬 미실행으로 남긴다. CI가 E2E 버전 불일치로 실패하면 `frontend/package.json`의 `@playwright/test`를 템플릿 버전으로 되돌린다 |
| Lint | `npx --no-install oxlint`와 `npx --no-install eslint .`(`frontend/`)를 `--fix` 없이 돌린다. 백엔드 ktlint는 재현하지 않고 `get_failure_reason`의 위치와 규칙으로 고친다. Lint 설정 파일과 Lint를 끄는 주석으로 피하지 않는다 |
| Push Image | 재현하지 않는다(플랫폼 단계) |
| Security Scan | [보안 사전 검사](security-preflight.md)의 의존성 검사로 앱 라이브러리를 확인한다. 실제 배포 이미지 결과는 `get_dev_security_scan`에서 읽고 기반 이미지 문제와 구분한다 |
| Deploy Dev | 재현하지 않는다. `fullstack`이면 Docker 비의존 백엔드 테스트만 실행하고, 코드가 시작할 때 읽는 환경 변수 이름이 `get_env_variables`에 있는지 본다. Docker·로컬 DB를 띄워 재현하지 않는다. 빠진 비밀정보는 포털 「환경 변수」에 등록하게 안내한다([비밀정보가 들어간 경우](../SKILL.md#44-비밀정보가-들어간-경우)) |

재현한 결과는 "로컬에서 같은 검사를 돌려 보니"로 시작해 설명하고, 플랫폼이 실제로 본 오류와 같다고 단정하지 않는다.

## 4. 도구가 없을 때

- `node`·`npm`이 없으면 Node를 설치해야 로컬 검사를 할 수 있다고 알린다. 버전은 `frontend/.nvmrc`를 따른다.
- `fullstack`에서 Java가 없으면(Gradle이 JDK를 찾지 못함) JDK를 설치해야 한다고 알린다.
- 설치 명령을 사용자 동의 없이 실행하지 않는다. 관리자 권한이 필요한 설치는 하지 않는다.
- 도구가 없어 검사를 못 했으면 [로컬 검사](../SKILL.md#32-로컬-검사-질문-없음)에 따라 미완료 범위와 이유를 기존 배포 동의 안내에 포함한다. 같은 배포에 이미 동의했다면 알려 준 뒤 플랫폼 검사로 진행하고 `no_local_tools` 질문을 추가하지 않는다. 정책상 필수 검사는 생략하지 않는다.
