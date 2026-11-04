# 로컬 검사

`gscode-deploy`가 확인용 배포를 요청하기 전에 돌리는 검사다. 플랫폼 CI가 빌드·테스트 단계에서 쓰는 것과 **같은 공개 도구, 같은 명령**만 쓴다. 비밀정보·구조처럼 플랫폼이 만든 검사는 여기서 흉내 내지 않는다(CI만 실행한다). 로컬 결과는 플랫폼에 넘기지 않고, 통과해도 CI가 같은 검사를 다시 한다.

[기획·코드·플랫폼 결과의 확인 범위](../../gscode-plan/references/verification-scope.md)에 따라 기획은 사용자 요청과 대화로 검토한다. 아래 기존 코드 검사에 앱별 선택지·시안 JSON 테스트나 별도 요구 채점기를 추가하지 않는다. `test_selection_ui.mjs`·`test_dynamic_preview.mjs`는 스킬 지원 도구의 개발용 회귀 검사이며 사용자 앱의 배포 선행 조건이 아니다. 실제 플랫폼 CI/CD의 실행 결과는 로컬 결과와 별도로 확인한다.

## 1. 실행 순서

저장소 루트에서 시작한다. `frontend/`, `backend/`의 위치는 표준 템플릿을 따른다. 오래 걸리는 명령(의존성 설치, Gradle)은 시간 제한을 10분 이상으로 두고 실행한다.

먼저 `frontend/package.json`의 `scripts`에 `gscode:check`가 있으면 저장소 루트나 `frontend/`에서 `npm run gscode:check`를 실행하고, 그 결과로 판단한다. 아래 순서는 그 명령이 없을 때 쓴다.

| 순서 | 대상 | 명령 (작업 폴더) | CI 단계 |
| --- | --- | --- | --- |
| 1 | 모든 앱 | `npm ci --no-audit --no-fund` (`frontend/`) — [의존성 설치 조건](#2-의존성-설치-조건)에 해당할 때만 | Build |
| 2 | 모든 앱 | `npx --no-install vue-tsc --build` (`frontend/`) | Build |
| 3 | 모든 앱 | `npx --no-install vite build` (`frontend/`) 후 `frontend/dist/index.html`이 있는지 확인 | Build |
| 4 | `fullstack`만 | Windows `.\gradlew.bat bootJar test`, 그 밖 `./gradlew bootJar test` (`backend/`) | Build, Test |
| 5 | 모든 앱 | `npx --no-install vitest run` (`frontend/`) | Test |

- 앞 순서가 실패해도 4번과 5번(테스트)은 함께 돌려 결과를 한꺼번에 보여 준다. 1~3번이 실패하면 뒤 순서는 돌리지 않는다.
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
| Test | [실행 순서](#1-실행-순서)의 4번(`test`)과 5번 |
| Lint | `npx --no-install oxlint`와 `npx --no-install eslint .`(`frontend/`)를 `--fix` 없이 돌린다. 백엔드 ktlint는 재현하지 않고 `get_failure_reason`의 위치와 규칙으로 고친다. Lint 설정 파일과 Lint를 끄는 주석으로 피하지 않는다 |
| Push Image | 재현하지 않는다(플랫폼 단계) |
| Security Scan | 재현하지 않는다(플랫폼 검사). `get_failure_reason`이 알려 준 라이브러리를 고칠 버전 이상으로 올린다 |
| Deploy Dev | 재현하지 않는다. `fullstack`이면 백엔드 테스트를 돌려 보고, 코드가 시작할 때 읽는 환경 변수 이름이 `get_env_variables`에 있는지 본다. 빠진 비밀정보는 포털 「환경 변수」에 등록하게 안내한다([비밀정보가 들어간 경우](../SKILL.md#44-비밀정보가-들어간-경우)) |

재현한 결과는 "로컬에서 같은 검사를 돌려 보니"로 시작해 설명하고, 플랫폼이 실제로 본 오류와 같다고 단정하지 않는다.

## 4. 도구가 없을 때

- `node`·`npm`이 없으면 Node를 설치해야 로컬 검사를 할 수 있다고 알린다. 버전은 `frontend/.nvmrc`를 따른다.
- `fullstack`에서 Java가 없으면(Gradle이 JDK를 찾지 못함) JDK를 설치해야 한다고 알린다.
- 설치 명령을 사용자 동의 없이 실행하지 않는다. 관리자 권한이 필요한 설치는 하지 않는다.
- 도구가 없어 검사를 못 했으면 [로컬 검사](../SKILL.md#32-로컬-검사-질문-없음)에 따라 미완료 범위와 이유를 기존 배포 동의 안내에 포함한다. 같은 배포에 이미 동의했다면 알려 준 뒤 플랫폼 검사로 진행하고 `no_local_tools` 질문을 추가하지 않는다. 정책상 필수 검사는 생략하지 않는다.
