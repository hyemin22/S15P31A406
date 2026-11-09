# 0052. 표준 템플릿의 E2E 테스트는 Playwright로 하고, 통합 테스트용 DB 환경은 템플릿에 더하지 않는다

- 상태: 제안
- 날짜: 2026-11-06
- 결정자: (팀 검토 전)
- 관련: 개발 가드레일 「Unit, Integration, E2E 기반 테스트 자동화 환경 제공」([requirements.md](../../01-project/requirements.md)), 기능 「테스트 실행」([feature-spec.md](../../01-project/feature-spec.md)), S15P31A406-37, S15P31A406-81, [ADR 0013](0013-ci-disposable-build-containers.md), [ADR 0029](0029-thumbnail-capture-token-playwright.md), [ADR 0047](0047-app-build-lint-trivy-and-publish-review-results.md), [ADR 0049](0049-wsl-docker-local-runtime.md)

> 2026-11-09 사용자 요청으로 로컬 개발 기본 환경은 Docker Desktop의 WSL2 Linux 엔진으로 전환했다([ADR 0049](0049-wsl-docker-local-runtime.md)). 아래의 호스트 직접 실행·Docker 비전제는 결정 당시 배경이며, 현재 스킬은 컨테이너의 개발·검사 경로를 따른다. 모의 API E2E와 실제 로컬 DB 기능 검증은 구분한다.

## 배경

- 요구명세는 개발 가드레일에 Unit·Integration·E2E 테스트 자동화 환경을 요구합니다. 지금 표준 템플릿(`development-guardrail/templates/frontend`, `fullstack`)에는 단위 테스트만 있습니다. 프론트엔드는 vitest(jsdom), fullstack 백엔드는 JUnit 5와 Spring Boot Test입니다. 템플릿 README는 통합·E2E 테스트를 S15P31A406-37의 남은 일로 적고 있지만, JIRA의 #37은 완료로 처리되어 있습니다.
- 표준 파이프라인의 Test 단계(`infra/jenkins/ci/test.sh`)는 `gradlew test`(컨테이너 앱만)와 `npx --no-install vitest run --silent`를 실행합니다. 사용자 코드는 Docker 소켓이 없는 일회용 컨테이너에서 돕니다(ADR 0013). 그래서 fullstack의 DB 테스트 3종(`WithDatabaseTest`, `MigrateOnlyTest`, `SharedDataTest`)은 `@Testcontainers(disabledWithoutDocker = true)` 설정 때문에 Jenkins에서 건너뜁니다.
- 현업자 PC의 검사 기준(`gscode-plan/references/verification-scope.md`, `gscode-deploy/references/local-check.md`, 템플릿 `AGENTS.md`)은 로컬 Docker를 전제하지 않습니다. 반면 ADR 0049는 설치기가 Docker Desktop을 필수로 준비하도록 바꿨고, 아직 팀 검토 전입니다.
- 역할은 이렇게 나눕니다(사용자 결정, 2026-11-06). 앱 코드의 작은 단위는 AI가 개발하면서 단위 테스트로 확인합니다. 빌드·Lint·백엔드 테스트·보안 검사 같은 상세 검사는 확인용 배포를 요청할 때 Jenkins CI가 합니다. 실제 API·DB에 저장되는지는 확인용 주소에서 사람이 확인합니다. 이 사이에 비어 있는 것은 **화면을 열고 조작했을 때 업무 흐름이 끝까지 되는지**를 자동으로 확인하는 검사입니다.

## 검토한 선택지

### E2E 도구

1. **Playwright**: 저장소에 이미 쓰고 있습니다(썸네일 촬영 이미지 `mcr.microsoft.com/playwright:v1.64.1-noble`, ADR 0029). 코드 컨벤션도 E2E 도구를 Playwright로 적고 있고, 플랫폼 E2E(#81)도 Playwright로 계획되어 있습니다. 공식 이미지가 arm64를 지원하고, Windows PC에서는 설치된 Edge(`channel: 'msedge'`)로 실행할 수 있어 브라우저를 따로 내려받지 않아도 됩니다. Apache-2.0이고 병렬 실행·리포트에 유료 서비스가 필요 없습니다. / 단점: Jenkins 이미지의 버전과 앱의 `@playwright/test` 버전을 맞춰야 합니다. 이미지가 약 2GB입니다.
2. Cypress: 저장소에 선례가 없습니다. 설치할 때 수백 MB의 바이너리를 내려받으므로 사내 PC의 프록시 영향을 받습니다. Linux arm64에서는 Electron만 쓸 수 있고, 병렬 실행·대시보드는 유료 Cloud입니다.
3. E2E를 두지 않고 확인용 화면 검토로 대신하기: 추가 비용은 없지만, 요구명세의 E2E 항목을 채우지 못합니다. 또 화면 흐름의 회귀를 사람이 매번 직접 찾아야 합니다.

### 통합 테스트용 DB

1. 템플릿에 통합 테스트 DB 환경을 더하기(Jenkins가 빌드마다 PostgreSQL 컨테이너를 붙이는 방식): CI에서도 DB 테스트가 돕니다. / 단점: 파이프라인 구조 변경이 필요합니다. PC에서 Docker를 쓸지(ADR 0049)도 먼저 정해야 합니다.
2. **더하지 않기**: 통합 수준의 확인은 지금 있는 Spring Boot 테스트, Jenkins CI의 빌드·테스트, 확인용 배포의 실제 DB 확인으로 나눠 맡깁니다. / 단점: Testcontainers DB 테스트는 계속 CI에서 건너뜁니다.

### E2E가 부르는 API

1. 실제 백엔드와 DB를 띄워 연결하기: 실제와 가장 가깝습니다. / 단점: 위 통합 테스트용 DB 환경이 필요하고, 정적 앱에는 백엔드가 없습니다.
2. **테스트 안에서 가짜 응답(`page.route`)을 정하기**: 두 앱 형태가 같은 방식으로 돕니다. PC와 Jenkins 모두에서 Docker와 DB가 필요 없습니다. / 단점: 실제 API와 응답 모양이 어긋나도 E2E는 통과합니다. 이 부분은 백엔드 테스트와 확인용 화면 검토가 맡습니다.

### Jenkins에서 실행할 위치

1. **기존 Test 단계 안에서 vitest 다음에 실행하기**: 파이프라인 단계 목록(`PIPELINE_STAGES`), 결과 보고 형식, 포털의 단계 표시를 바꾸지 않습니다.
2. 새 `E2E` 단계 만들기: 실패한 단계가 더 분명하게 보입니다. / 단점: 단계 목록·결과 보고 테스트·포털 표시·배포 스킬 계약을 함께 바꿔야 합니다.

## 결정

1. **테스트 계층**: 표준 템플릿의 자동 테스트는 단위 테스트(vitest, 백엔드 JUnit)와 E2E 테스트(Playwright) 두 가지로 합니다. 통합 테스트용 DB 환경은 템플릿에 새로 더하지 않습니다. 요구명세의 Integration은 지금 있는 Spring Boot 테스트, Jenkins CI의 빌드·테스트, 확인용 배포의 실제 DB 확인으로 대신합니다. 지금 있는 Testcontainers DB 테스트는 그대로 두지만, CI에서 건너뛴다는 사실을 문서에 적고 통과로 설명하지 않습니다.
2. **도구와 버전**: 두 템플릿의 `frontend/package.json`에 `@playwright/test`를 devDependency로 더합니다. 버전은 Jenkins가 쓰는 Playwright 이미지 태그와 **정확히 같은 버전**으로 고정합니다(지금 1.64.1). 버전을 올릴 때는 템플릿, Jenkins 이미지 상수, 썸네일 이미지(ADR 0029)를 같은 MR에서 함께 올립니다. 앱 런타임과 배포 산출물(`dist`, 컨테이너 이미지)에는 Playwright를 넣지 않습니다. 이 결정으로 ADR 0029의 "Playwright는 CI 촬영 컨테이너에서만 쓴다"는 범위를 CI 테스트 컨테이너와 현업자 PC의 개발 의존성까지 넓힙니다.
3. **파일 위치**: 설정은 `frontend/playwright.config.ts`, 테스트는 `frontend/e2e/*.spec.ts`에 둡니다. 템플릿의 vitest 설정은 이미 `e2e/**`를 제외하고 있습니다. 실행 산출물(`playwright-report/`, `test-results/`)은 `.gitignore`에 넣습니다.
4. **대상과 API**: E2E는 빌드한 결과물을 `vite preview`로 띄워 엽니다. 화면이 부르는 `/api/...`는 테스트 안에서 `page.route`로 가짜 응답을 정합니다. fullstack 앱도 E2E를 위해 백엔드나 DB를 띄우지 않습니다. 빌드는 E2E가 다시 하지 않습니다. PC에서는 로컬 검사의 빌드 순서 뒤에, Jenkins에서는 Build 단계가 만든 `dist`를 씁니다.
5. **현업자 PC 실행**: Node.js와 PC에 설치된 Edge(`channel: 'msedge'`)로 `npx --no-install playwright test`를 실행합니다. Docker와 브라우저 다운로드(`npx playwright install`)가 필요 없으므로, 기존의 "로컬 Docker를 전제하지 않는다"는 기준과 ADR 0049의 채택 여부에 모두 맞습니다. Edge를 찾지 못하면 E2E를 로컬 미실행으로 남기고 CI 결과를 따릅니다.
6. **Jenkins 실행**: Test 단계 안에서 vitest 다음에 E2E를 실행합니다. 실행 컨테이너는 Playwright 공식 이미지(브라우저 포함)를 쓰고, 격리 조건은 기존 사용자 단계(`run_user_step`)와 같습니다. 즉 uid 1000, `--cap-drop ALL`, `no-new-privileges`, CPU·메모리 한도를 두고 Docker 소켓·자격 증명을 주지 않습니다. E2E는 외부 네트워크가 필요 없으므로 `--network none`으로 실행하는 것을 목표로 하되, 실제 실행으로 확인한 뒤 확정합니다. 리포터·워커 수·재시도 횟수는 파이프라인이 명령행으로 정하고, `package.json`의 scripts는 쓰지 않습니다. E2E가 1건이라도 실패하면 배포를 멈춥니다.
7. **버전 확인**: Jenkins는 E2E를 실행하기 전에 앱의 `@playwright/test` 버전과 이미지의 버전을 비교합니다. 다르면 브라우저를 찾지 못하는 모호한 오류 대신 "템플릿의 Playwright 버전을 바꾸지 마세요"라는 안내로 실패시킵니다.
8. **이미 만든 앱**: 템플릿을 바꿔도 이미 Fork한 앱에는 반영되지 않습니다. 그래서 `frontend/package.json`에 `@playwright/test`가 없는 앱은 E2E를 건너뛰고, 건너뛴 이유를 로그에 남깁니다. 템플릿에서 받은 E2E 테스트나 의존성을 지워 검사를 피하는 것은 G-05 위반으로 다룹니다.
9. **AI 작성 규칙**: AI는 승인된 PLAN의 주요 업무 흐름마다 E2E 시나리오를 씁니다. 실패한 E2E를 지우거나 `test.skip`으로 건너뛰지 않습니다(G-05). 템플릿 `AGENTS.md`(두 곳)와 배포 스킬의 로컬 검사 순서에 이 내용을 더합니다.
10. **하지 않는 것**: 확인용 주소를 대상으로 한 E2E, 실제 백엔드·DB와 연결한 E2E, Chromium·Edge 밖의 브라우저(Firefox, WebKit), Cypress는 이 결정의 범위가 아닙니다.

## 영향

- **바뀌는 곳(후속 MR)**
  1. 문서: `tech-stack.md`에 Playwright 행 추가, 템플릿 README의 「넣지 않은 것」 표, `feature-spec.md` 「테스트 실행」 설명, ADR 0029의 Playwright 범위 문장.
  2. 템플릿: 두 템플릿 `frontend/`에 `@playwright/test`, `playwright.config.ts`, `e2e/` 샘플 시나리오 1~2개, `.gitignore`. ESLint 설정을 바꾸면 `infra/jenkins/ci/lint-config.sha256`에 새 해시를 더합니다.
  3. Jenkins: `ci/test.sh`, `ci/lib.sh`(이미지 상수), `tests/ci_test.sh`. `test.sh`는 배포 스킬 계약 테스트(`development-guardrail/tests/gscode-deploy`)가 읽으므로 함께 고칩니다. Jenkins 이미지를 바꾸는 운영 반영은 사람이 확인한 뒤 합니다.
  4. 안내: `gscode-deploy/references/local-check.md`의 실행 순서와 단계 표, 템플릿 `AGENTS.md` 두 곳, `verification-scope.md`.
- **스킬 검증 실행기**: `development-guardrail/tests/skill-eval/run.py`는 frontend 템플릿 파일 내용을 지문에 넣습니다. 그래서 2번 MR이 병합되면 `repo: gscode` 케이스의 지난 실행 기록이 모두 무효가 되고, 다시 실행하는 데 모델 호출 비용이 듭니다. 실행기의 `template_files()`는 무시되지 않은 미추적 파일도 포함하므로, `.gitignore`를 같은 MR에 넣어야 합니다.
- **템플릿 저장소 동기화**: master에 병합될 때 `sync-templates` job이 템플릿 저장소에 올립니다. 이미 만든 앱과 `samples/` 3종에는 반영되지 않습니다(결정 8).
- **감수하는 비용**
  - E2E는 실제 API와 연결하지 않으므로, API 응답 모양이 바뀌어도 E2E만으로는 잡지 못합니다. 이 부분은 백엔드 테스트와 확인용 화면 검토가 맡습니다.
  - Testcontainers DB 테스트는 계속 CI에서 건너뜁니다. 저장·보존·중복 차단의 확인은 확인용 주소에 남습니다.
  - Jenkins 호스트는 Playwright 이미지(약 2GB)를 씁니다. 썸네일 이미지와 기반 이미지가 같아 레이어를 함께 씁니다.
  - 빌드·Lint·단위·E2E가 파이프라인 시간 제한 30분과 CPU 2·메모리 4g 안에 끝나야 합니다.
- **확인하지 않은 것**: Jenkins arm64 호스트에서 위 격리 조건과 `--network none`으로 Chromium이 뜨는지, 걸리는 시간, 사내 PC의 Edge 정책에서 `channel: 'msedge'`로 실행되는지는 2·3번 MR에서 실제 실행으로 확인합니다.
- **구현 상태(2026-11-09)**: 위 1~4번 변경을 한 MR로 구현했습니다. 두 템플릿의 E2E는 PC의 Edge로 통과했고, Jenkins 분기(건너뜀·버전 불일치·실행·실패)는 `tests/ci_test.sh`의 가짜 docker로 확인했습니다. 개발자 PC의 Docker(linux/amd64)에서 `build.sh` → `test.sh`를 실제로 돌려, Playwright 이미지·uid 1000·`--network none` 조건으로 두 템플릿의 E2E가 통과하는 것(Test 단계 약 40초)과, 단언 실패·`test.only`·E2E 폴더 삭제·버전 불일치가 모두 Test 단계를 실패시키는 것을 확인했습니다. 운영 Jenkins 호스트(arm64)에서는 아직 확인하지 않았습니다.
- **남은 결정**: 이 작업의 JIRA 이슈와 담당자(#37을 다시 열지, 새 이슈를 만들지), #81(플랫폼 E2E)과 이미지·버전 관리를 함께 할지는 팀이 정합니다.
