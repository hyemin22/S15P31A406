# Jenkins

GSCode CI Jenkins의 이미지, 설정(JCasC), 파이프라인 Job 정의입니다. SSAFY EC2에는 [Ansible](../ansible/README.md)이 이 폴더를 복사해 Docker Compose로 띄웁니다.

모든 앱 Job은 같은 표준 파이프라인(**Verify → Build → Lint → Test → Push Image → Security Scan**)을 씁니다. 현업자는 표준 템플릿만 쓰므로 사용자 저장소에는 Jenkinsfile이 없고, 빌드·테스트 명령과 로그 정책도 이 파이프라인이 정합니다. 개발 배포는 웹훅을 받은 배포 플랫폼과 Argo CD가 하므로 Jenkins에는 배포 단계가 없습니다(S15P31A406-147). 산출물 규격(ECR 저장소·태그, `imageName`)도 그 작업에서 정한 것을 따릅니다. 단계별 동작은 아래 [표준 파이프라인](#표준-파이프라인)에 있습니다.

## 구조

```text
infra/jenkins/
├── Dockerfile                          # jenkins/jenkins LTS(JDK 21) + 플러그인 + 설정을 넣은 이미지
├── plugins.txt                         # 플러그인 (버전 고정)
├── compose.yaml                        # 컨테이너 실행 정의. 값은 .env에서 읽습니다
├── .env.example                        # 로컬 확인용 환경 변수 예시
├── casc/jenkins.yaml                   # JCasC: 계정, 권한, 파이프라인 환경 변수, Credential(웹훅·GitLab·ECR), Job 등록
├── jobs/apps.groovy                    # Job DSL(시작할 때): apps 폴더, 입구 Job(gscode-dispatch), 썸네일 촬영 Job(gscode-thumbnail), 공개 요청 보안 검사 Job(gscode-security-scan)
├── jobs/app_job.groovy                 # Job DSL(배포할 때): 앱 Job(apps/<도메인>-<프로젝트 ID>)
├── pipelines/
│   ├── dispatch.Jenkinsfile            # 입구 Job: 앱 Job을 만들거나 갱신하고 실행
│   ├── gscode-pipeline.Jenkinsfile     # 앱 Job이 모두 함께 쓰는 표준 파이프라인
│   ├── thumbnail.Jenkinsfile           # 썸네일 촬영 Job: 확인용 주소의 첫 화면을 찍어 배포 플랫폼에 올림
│   └── security-scan.Jenkinsfile       # 공개 요청 보안 검사 Job: 공개할 산출물을 Trivy로 검사해 배포 플랫폼에 보냄
├── ci/                                 # 표준 파이프라인의 단계 스크립트
│   ├── lib.sh                          # 공통 설정(빌드 도구 이미지, 자원·로그 상한)과 일회용 컨테이너 실행 함수
│   ├── checkout.sh, verify.sh          # Verify: 소스 받기, checks/의 검사 실행
│   ├── checks/                         # Verify 검사: structure.sh(G-04 표준 템플릿 구조), migration.sh(G-14 앱 DB 마이그레이션),
│   │                                   #   lint-config.sh(G-04 Lint 설정 보호), secrets.sh(G-01 비밀정보·G-15 주민등록번호, Trivy)
│   ├── build.sh, lint.sh, test.sh      # Build, Lint(oxlint·ESLint·ktlint), Test
│   ├── push.sh, security-scan.sh       # Push Image, Security Scan(Trivy 취약점)
│   ├── trivy.sh                        # Trivy 공통 함수(DB 캐시, 잠금 파일·이미지 검사, 결과 정리). 앱 Job과 공개 요청 Job이 함께 씀
│   ├── trivy-secret.yaml               # 비밀정보 검사 설정(사용자 정의 규칙)
│   ├── lint-config.sha256              # Lint 설정 보호의 허용 목록(템플릿 버전별 해시)
│   ├── publish-scan.sh                 # 공개 요청 보안 검사 Job의 동작(입력 검사, 소스 받기, Trivy, HOOK-05 보내기)
│   ├── cleanup.sh                      # 끝날 때 이 빌드의 컨테이너·볼륨 정리
│   ├── thumbnail.sh                    # 썸네일 촬영 Job의 동작(입력 검사, 촬영 컨테이너 실행, HOOK-03 업로드)
│   ├── thumbnail/                      # 촬영 컨테이너(Playwright 공식 이미지 + capture.mjs). 처음 촬영할 때 호스트에서 만듦
│   ├── app.Dockerfile                  # 컨테이너 앱의 실행 이미지(사용자 저장소의 Dockerfile은 쓰지 않음)
│   └── gscode.init.gradle              # 테스트 출력 설정을 덮어쓰는 Gradle init 스크립트
└── tests/                              # 단계 스크립트 테스트(ci_test.sh)와 결과 수집 테스트(pipeline_report_test.groovy). 이미지에 넣지 않음
```

- 설정은 이미지에 넣습니다. 시작할 때마다 JCasC가 적용되므로 **화면에서 바꾼 설정은 재시작하면 되돌아갑니다.** 설정은 이 폴더에서 고칩니다.
- 빌드 기록과 API 토큰은 `jenkins_home` 볼륨에 남습니다. 이미지를 다시 빌드해도 지워지지 않습니다.
- 설정 파일을 못 읽으면 Jenkins가 보안 설정 없이(익명 접근 허용) 뜹니다. 이미지 빌드에서 파일 권한을 맞추고 필수 플러그인이 없으면 빌드를 실패시키며, Ansible은 마지막에 익명 요청이 403인지 확인합니다.

## 연동 흐름

배포 기록의 원본은 Jenkins 빌드 기록입니다. 플랫폼 DB에는 배포 기록 테이블이 없고, 진행 상황은 Jenkins API로 그때그때 읽습니다([ADR 0010](../../docs/wiki/02-architecture/adr/0010-jenkins-build-record-dispatch-job.md)).

```mermaid
sequenceDiagram
    participant P as 배포 플랫폼 API
    participant D as 입구 Job (gscode-dispatch)
    participant A as 앱 Job (apps/oil-stock-3)

    P->>D: POST /job/gscode-dispatch/buildWithParameters<br/>Basic 인증(gscode-platform + API 토큰)<br/>APP_JOB, REQUEST_ID, PROJECT_ID, REQUESTER_ID, REPO_URL, GIT_REF, APP_TYPE
    D-->>P: 201 Created, Location: /queue/item/{id}/
    Note over D: Job DSL로 앱 Job을 만들거나<br/>지금 Jenkinsfile로 갱신
    D->>A: build(wait: false), 같은 파라미터
    Note over A: Verify → Build → Lint → Test → Push Image → Security Scan<br/>끝나면 pipeline-result.json 첨부
    A->>P: POST /api/v1/webhooks/jenkins (HOOK-01)<br/>X-GSCode-Webhook-Token 헤더
    P-->>A: 204 No Content
    P->>A: 진행 상황 조회(DEP-06): 대기열 → 앱 Job 빌드 → 입구 Job 빌드
```

- **앱 Job**: 앱마다 하나씩 `apps/<도메인>-<프로젝트 ID>`로 둡니다(예: `apps/oil-stock-3`). 폐기된 앱의 도메인을 다시 써도 기록이 섞이지 않게 프로젝트 ID를 붙입니다. 같은 앱의 배포는 동시에 하나만 실행하고, 나머지는 대기열에서 기다립니다. 빌드는 90일 보관합니다.
- **입구 Job**: 배포 플랫폼은 Job을 만들거나 고칠 권한 없이 입구 Job만 실행합니다. 입구 Job이 Job DSL(`jobs/app_job.groovy`)로 앱 Job을 만들거나 갱신한 뒤 실행하므로, 앱 Job은 늘 이미지 안의 지금 Jenkinsfile을 씁니다. 입구 Job의 빌드는 7일 보관합니다.
- **배포 ID**(`REQUEST_ID`): 플랫폼이 `{프로젝트 ID}-{UUID 32자리}`로 만들어 넘깁니다. Jenkins가 웹훅으로 그대로 돌려주고, 플랫폼은 이 값으로 빌드를 찾습니다.
- **결과 첨부 파일**: 파이프라인은 결과와 관계없이 끝나면 단계별 결과를 `pipeline-result.json`으로 빌드에 첨부하고, 같은 내용을 웹훅으로 보냅니다. `REQUEST_ID` 없이 화면에서 직접 실행한 빌드는 알리지 않습니다.
- **웹훅 실패**: 플랫폼 응답이 2xx가 아니면 10초 간격으로 여섯 번 다시 보냅니다. 그래도 실패하면 빌드가 실패로 끝납니다.
- **빌드 로그**: 사용자에게 보여 주므로(DEP-10) 내부 주소를 남기지 않습니다. 웹훅 단계는 명령 출력(`set +x`)과 curl 오류 메시지를 끄고 정해진 문구만 남깁니다.

### Job 파라미터

입구 Job은 아래 파라미터를 모두 받아 `APP_JOB`을 뺀 나머지를 앱 Job에 그대로 넘깁니다.

| 이름 | 내용 |
| --- | --- |
| `APP_JOB` | 입구 Job만. 앱 Job 이름. 영문 소문자, 숫자, 하이픈만 받습니다 |
| `REQUEST_ID` | 플랫폼이 만든 배포 ID. 웹훅으로 돌려줍니다 |
| `PROJECT_ID` | 프로젝트(앱) ID |
| `REQUESTER_ID` | 배포를 요청한 회원 ID |
| `REPO_URL` | GitLab 저장소 Clone 주소 |
| `GIT_REF` | 빌드할 브랜치, 태그 또는 커밋 SHA(짧은 SHA도 받습니다) |
| `APP_TYPE` | 플랫폼에 등록된 앱 타입(`app.type`). 빌드 방식을 고르고 `gscode.yaml`의 `type`과 맞는지 검사합니다. 화면에서 직접 실행할 때 비우면 `gscode.yaml`을 따릅니다 |

### 웹훅 본문 (HOOK-01)

빌드 첨부 파일 `pipeline-result.json`과 같은 내용입니다.

```json
{
  "requestId": "3-5f0c2a7e4b1d4a8e9a570d7f3c2b9e11",
  "projectId": 3,
  "requesterId": 1,
  "result": "FAILURE",
  "buildNumber": 12,
  "buildUrl": "https://jenkins.example.com/job/apps/job/oil-stock-3/12/",
  "durationMs": 98213,
  "gitRef": "main",
  "commitSha": "a58c2ac4d7563cb4d4d47d11a58cf5bee2c1d556",
  "imageName": null,
  "stages": [
    { "name": "Verify", "status": "SUCCESS", "durationMs": 1427 },
    { "name": "Build", "status": "SUCCESS", "durationMs": 63733 },
    { "name": "Lint", "status": "SUCCESS", "durationMs": 9120 },
    { "name": "Test", "status": "FAILURE", "durationMs": 27610 },
    { "name": "Push Image", "status": "NOT_RUN", "durationMs": null },
    { "name": "Security Scan", "status": "NOT_RUN", "durationMs": null }
  ],
  "failures": [
    { "ruleId": null, "title": "Test 단계 실패", "location": null, "detail": null, "secretExposed": false }
  ],
  "warnings": [
    { "ruleId": "G-08", "title": "ESLint 경고: 'a' is assigned a value but never used. (@typescript-eslint/no-unused-vars)",
      "location": { "path": "frontend/src/views/HomeView.vue", "line": 12 }, "detail": "…", "fixRequest": null, "secretExposed": false }
  ],
  "warningCount": 1
}
```

- `result`는 웹훅을 보내기 직전의 Jenkins 빌드 결과(`SUCCESS`, `UNSTABLE`, `FAILURE`, `NOT_BUILT`, `ABORTED`)입니다. 웹훅을 끝내 보내지 못하면 실제 빌드 결과는 실패로 바뀌므로, 플랫폼은 진행 상황을 볼 때 Jenkins 빌드 결과를 따릅니다.
- `stages[].status`는 `SUCCESS`, `FAILURE`, `ABORTED`, `NOT_RUN`입니다. 앞 단계가 실패하거나 중단되면 뒤 단계는 `NOT_RUN`입니다.
- `commitSha`는 Verify 단계에서 받은 커밋입니다. 소스를 받지 못했으면 null입니다.
- `failures`는 빌드를 실패시킨 검사 결과(규칙 ID, 위치, 수정 요청)입니다. 구조화 결과 없이 실패한 단계는 단계 이름만 남깁니다.
- `warnings`는 빌드를 막지 않은 경고(Lint 경고, 줄 단위 Lint 끄기 주석, MEDIUM 이하·고칠 버전이 없는 취약점, 확실하지 않은 개인정보 모양, 취약점 DB 갱신 실패)입니다. 항목은 `failures`와 같은 모양이고 앞 100건만 남기며, 자르기 전 전체 건수는 `warningCount`입니다(S15P31A406-76).
- `imageName`은 digest로 고정한 산출물 참조(`<레지스트리>/apps/<앱 Job>@sha256:…`)입니다. 컨테이너 앱은 이미지, 정적 앱은 OCI 아티팩트입니다. Push Image 단계까지 가지 못했으면 null입니다. 이미지 저장소를 설정하지 않은 로컬 Jenkins는 레지스트리 자리에 `gscode-local`을 씁니다(올리지 않음).
- 플랫폼은 성공한 빌드의 `imageName`을 앱의 개발 배포 이미지로 기록합니다. 토큰이 없거나 다르면 ERR-HOOK-01(401)로 응답합니다.
- 실제 파이프라인(S15P31A406-52)의 `imageName`은 digest로 고정한 산출물 참조(`{레지스트리}/apps/{도메인}-{프로젝트 ID}@sha256:…`)입니다. 정적 앱은 ECR의 OCI 아티팩트 참조이고, 같은 빌드에서 S3 digest 경로에도 올립니다. 개발 배포는 플랫폼이 배포 정의 저장소에 커밋하면 Argo CD가 하므로 `Deploy Dev` 단계는 파이프라인에서 빠집니다([ADR 0014](../../docs/wiki/02-architecture/adr/0014-gitops-deploy-repo-argocd.md)).

## 표준 파이프라인

| 단계 | 하는 일 |
| --- | --- |
| Verify | `GIT_REF`의 커밋을 받고(`checkout.sh`), 표준 템플릿 구조, 앱 DB 마이그레이션, Lint 설정 보호, 비밀정보·주민등록번호를 검사합니다(`verify.sh`). 위반이 있으면 뒤 단계를 실행하지 않습니다 |
| Build | 프론트엔드를 `npm ci` → `vue-tsc --build` → `vite build`로 빌드합니다. 컨테이너 앱은 그 결과를 백엔드 `src/main/resources/static/`에 넣고 `gradlew bootJar`로 실행 jar를 만듭니다 |
| Lint | 빌드 볼륨의 node_modules로 oxlint·ESLint를, 컨테이너 앱은 Jenkins 이미지의 ktlint를 자동 수정 없이 돌립니다(`lint.sh`). 아래 [Lint·보안 검사](#lint보안-검사-s15p31a406-76) |
| Test | 컨테이너 앱은 `gradlew test`, 모든 앱은 `vitest run --silent`, `frontend`에 `@playwright/test`가 있으면 E2E(`playwright test --forbid-only --reporter=line`). 하나가 실패해도 나머지까지 실행해 결과를 함께 남깁니다. E2E는 Build 단계의 `frontend/dist`를 Playwright 이미지(`IMAGE_PLAYWRIGHT`)에서 외부 네트워크 없이(`--network none`) 띄워 확인하고, 앱의 `@playwright/test` 버전이 `PLAYWRIGHT_VERSION`과 다르면 실패합니다([ADR 0052](../../docs/wiki/02-architecture/adr/0052-template-e2e-playwright.md)) |
| Push Image | 산출물을 ECR `apps/<앱 Job>`에 배포 ID 태그로 올립니다. 컨테이너 앱은 표준 Dockerfile(`ci/app.Dockerfile`)로 만든 ARM64 이미지, 정적 앱은 `frontend/dist`의 ORAS OCI 아티팩트입니다. 정적 앱은 같은 파일을 S3 `<앱 Job>/sha256-<digest>/`에도 올리고, 이미 있는 경로는 다시 올리지 않습니다 |
| Security Scan | 프론트엔드 의존성 잠금 파일과, 컨테이너 앱은 올린 이미지(digest)를 Trivy로 검사합니다(`security-scan.sh`). 실패하면 배포 플랫폼이 그 이미지를 확인용 배포에 쓰지 않습니다(HOOK-01의 빌드 결과가 실패) |

앱 타입별 처리는 다음과 같습니다. `FE_ONLY`는 표준 템플릿이 없어 Verify에서 실패합니다.

| `APP_TYPE` | `gscode.yaml`의 `type` | 산출물 |
| --- | --- | --- |
| `STATIC_WEBSITE` | `frontend` | 정적 파일(OCI 아티팩트 + S3) |
| `FE_BE`, `FE_BE_DB` | `fullstack` | Spring Boot가 프론트엔드까지 담은 컨테이너 이미지 하나 |

### 사용자 코드 격리

빌드 스크립트, 테스트, npm 패키지 스크립트는 사용자(AI)가 쓴 코드입니다. 그래서 Jenkins 컨테이너에서 실행하지 않고, 명령마다 새로 띄우는 일회용 컨테이너에서 실행합니다([ADR 0013](../../docs/wiki/02-architecture/adr/0013-ci-disposable-build-containers.md)).

- 일회용 컨테이너에는 Docker 소켓과 Credential을 주지 않습니다. 이 빌드의 볼륨(`gscode-build-<앱 Job>-<빌드 번호>`)과 이 앱의 캐시 볼륨(`gscode-cache-<앱 Job>`, Gradle·npm 캐시)만 붙고, uid 1000·권한 없음(`--cap-drop ALL`)·CPU 2개·메모리 4GiB로 실행합니다.
- 소스는 Jenkins 작업 공간에서 받아 볼륨에 복사합니다. 사용자 코드는 Jenkins 작업 공간과 `jenkins_home`을 볼 수 없습니다. 심볼릭 링크는 일반 파일로 받고(Verify에서 위반으로 막음), 빌드 결과에 심볼릭 링크가 있으면 실패합니다.
- Trivy와 ktlint는 사용자 코드가 아니지만 같은 방식의 일회용 컨테이너로 실행합니다. Trivy 컨테이너에는 검사할 파일만 표준 입력으로 넘기고, 취약점 DB 볼륨(`gscode-trivy-cache`)은 사용자 코드 컨테이너에 붙이지 않습니다.
- Push Image 단계는 사용자 코드가 모두 끝난 뒤 실행합니다. 이미지는 실행 jar와 표준 Dockerfile만 담은 컨텍스트로 만들고, 사용자 저장소의 Dockerfile은 쓰지 않습니다. ECR 키는 이 단계에서만 Credential로 꺼냅니다.
- 빌드가 어떻게 끝나든(중단 포함) 마지막에 이 빌드의 컨테이너와 볼륨을 지웁니다. 캐시 볼륨은 남깁니다.

### 로그

빌드 로그는 현업자와 AI 에이전트가 읽습니다(DEP-10). 로그 수준은 파이프라인이 정합니다.

- Gradle은 `--console=plain`, 로그 수준 lifecycle로 실행합니다. 사용자의 `gradle.properties`에서 info·debug를 켜도 적용되지 않습니다.
- 테스트의 표준 출력은 남기지 않습니다. Gradle은 init 스크립트(`ci/gscode.init.gradle`)로 `showStandardStreams`를 끄고 실패한 테스트만 짧게 보여 주며, vitest는 `--silent`로 실행합니다. 테스트 출력이 필요하면 현업자가 로컬에서 돌립니다.
- 사용자 코드를 실행하는 명령마다 앞 1500줄과 끝 500줄만 남기고, 한 줄은 1000바이트에서 자릅니다. 색 코드는 끕니다(`NO_COLOR`).
- 저장소 주소, GitLab 주소, 웹훅 주소, 토큰을 남기지 않습니다. git 오류 메시지의 주소도 지웁니다.

### 테스트

Docker 없이 확인할 수 있는 부분(Verify 검사와 앱 종류 판정, Lint·Security Scan의 판정, 공개 요청 보안 검사 Job의 HOOK-05 본문, 로그 상한)은 다음으로 테스트합니다. docker·curl은 가짜로 바꾸고 Trivy·Lint 도구의 결과는 고정한 JSON으로 줍니다. MR·develop 파이프라인의 `jenkins-ci-tests` 잡이 같은 명령을 돌립니다. 빌드·이미지 단계는 아래 [로컬에서 확인하기](#로컬에서-확인하기)처럼 로컬 Jenkins로 확인합니다.

```sh
bash infra/jenkins/tests/ci_test.sh
# Docker가 있으면 실제 Trivy로 템플릿 비밀정보 검사(오탐 없음)·비밀정보·주민등록번호·취약점 DB 받기까지 확인합니다(인터넷 필요).
GSCODE_CI_TEST_DOCKER=1 bash infra/jenkins/tests/ci_test.sh
# Groovy가 있는 환경에서 실제 Jenkinsfile의 환경 설정·결과 수집(단계 목록, warnings 상한) 회귀 검증
groovy infra/jenkins/tests/pipeline_report_test.groovy infra/jenkins/pipelines/gscode-pipeline.Jenkinsfile
```

### 빌드 도구 버전

빌드 도구 이미지는 `ci/lib.sh`에, 실행 이미지는 `ci/app.Dockerfile`에 고정합니다. 템플릿의 Node(`.nvmrc`), Java toolchain을 바꾸면 함께 올립니다.

- 실행 이미지는 만들 때 Ubuntu 보안 업데이트(`apt-get upgrade`)를 넣습니다([ADR 0053](../../docs/wiki/02-architecture/adr/0053-app-image-os-security-updates-at-build.md)). 기반 이미지가 다시 만들어지기 전에 나온 OS 패키지 수정이 Security Scan을 막지 않게 하기 위해서입니다. `push.sh`가 날짜(UTC)를 빌드 인자로 넘겨 이 층은 하루 한 번만 다시 받습니다.
- 이미지가 ARM64라 x86_64 Jenkins 서버는 QEMU 에뮬레이션(`qemu-user-static`, Ansible `jenkins` 역할이 설치)으로 이 명령을 실행합니다. 그날 첫 빌드는 약 2분 더 걸립니다. 에뮬레이션이 없으면 Push Image가 `exec format error`로 실패하고 QEMU를 확인하라고 알립니다.

- Trivy 이미지(`IMAGE_TRIVY`)는 태그와 digest로 고정합니다. 올릴 때는 `GSCODE_CI_TEST_DOCKER=1`로 테스트를 돌려 템플릿에서 오탐이 없는지 봅니다.
- ktlint는 `KTLINT_VERSION`(템플릿 `build.gradle.kts`의 `ktlint { version }`과 같은 값)의 CLI jar를 Jenkins `Dockerfile`이 SHA-256을 확인해 받습니다. 템플릿의 ktlint 버전을 바꾸면 세 곳(`lib.sh`, `Dockerfile`의 주소·해시, `lint-config.sha256`)을 함께 고칩니다. 테스트가 버전이 어긋나면 실패합니다.

### Lint·보안 검사 (S15P31A406-76)

결정과 이유는 [ADR 0047](../../docs/wiki/02-architecture/adr/0047-app-build-lint-trivy-and-publish-review-results.md)에 있습니다. **확실한 위반만 빌드를 실패시키고, 나머지는 경고(`warnings`)로 남깁니다.** 실패는 다른 검사와 같은 형식(규칙 ID, 위치, AI에게 할 요청)이고, 찾은 비밀정보·주민등록번호 원문은 로그와 결과 파일에 남기지 않습니다.

| 단계 | 검사 | 실패 | 경고 |
| --- | --- | --- | --- |
| Verify | Lint 설정 보호(`checks/lint-config.sh`) | `.editorconfig`, `frontend/.editorconfig`, `frontend/eslint.config.ts`, `frontend/.oxlintrc.json`, 컨테이너 앱의 `backend/build.gradle.kts` ktlint 설정이 템플릿 내용과 다르거나 없음, 하위 폴더에 `.editorconfig`·`.oxlintrc.json`을 더함(G-04) | |
| Verify | 비밀정보·주민등록번호(`checks/secrets.sh`, Trivy) | Trivy 내장 규칙의 API 키·토큰·비밀 키(G-01, `secretExposed: true`), 날짜와 검증 숫자까지 맞는 주민등록번호·외국인등록번호(G-15) | 날짜는 맞지만 검증 숫자가 맞지 않는 주민등록번호 모양 |
| Lint | oxlint, ESLint, ktlint(`lint.sh`) | Lint 오류, 파일 맨 위·파일 끝까지 Lint를 끄는 주석, 규칙을 끄는 설정 주석(`/* eslint 규칙: "off" */`), 파일 단위 ktlint 억제(`@file:Suppress`) (G-08) | Lint 경고, 줄 단위·다시 켜는 구간의 끄기 주석, 선언 단위 ktlint 억제 |
| Security Scan | 취약점(`security-scan.sh`, Trivy) | 고칠 버전이 있는 CRITICAL·HIGH(G-07). 기반 이미지 OS 패키지도 같으며, 이때는 코드 대신 플랫폼 관리자에게 알리라고 안내합니다 | 고칠 버전이 없는 CRITICAL·HIGH와 MEDIUM(한 건씩), LOW·UNKNOWN(건수), 취약점 DB 갱신 실패 |

- **사용자 설정을 쓰지 않습니다.** Trivy는 소스 밖에서 실행하고 설정을 인자로만 줘서 저장소의 `trivy.yaml`·`.trivyignore`·`trivy-secret.yaml`을 읽지 않습니다. oxlint는 `-c .oxlintrc.json --disable-nested-config --no-ignore`(`.eslintignore`로 파일을 빼지 못하게), ESLint는 `--config eslint.config.ts`로 실행합니다. 두 설정 파일은 Verify가 템플릿 내용인지 확인합니다. Trivy 비밀정보 검사는 테스트·예시·문서 파일을 건너뛰는 기본 허용 규칙을 끕니다(`ci/trivy-secret.yaml`).
- **Lint 도구 실행**: oxlint·ESLint는 Build가 설치한 node_modules의 도구라 사용자 코드처럼 일회용 컨테이너에서 실행합니다(ADR 0013). ktlint는 사용자 Gradle 빌드(ktlint 플러그인) 대신 Jenkins 이미지의 CLI jar를 표준 입력으로 넘겨 JDK 일회용 컨테이너에서 실행합니다. 도구가 결과 JSON을 남기지 못하면 실패입니다. 도구마다 오류·경고를 50건까지 남기고 나머지는 건수로 알립니다. 템플릿이 주는 x- 컴포넌트(`frontend/src/components/x/`)의 줄 단위 끄기 주석은 경고하지 않습니다.
- **Trivy 실행**: 고정 버전 이미지(`IMAGE_TRIVY`)를 일회용 컨테이너로 실행합니다. 사용자 코드가 아니므로 레지스트리 읽기 자격 증명을 줄 수 있고, 계정은 환경 변수로만 넘깁니다. 이미지 참조가 Jenkins에 설정된 레지스트리의 `apps/` 아래가 아니면 자격 증명을 넘기지 않고 실패합니다. 정적 앱은 이미지가 없어(OCI 아티팩트) 잠금 파일만 검사합니다. npm 개발 의존성은 배포되는 화면에 들어가지 않으므로 Trivy 기본값대로 검사하지 않습니다. 레지스트리를 쓰지 않는 로컬 확인은 로컬 Docker의 이미지를 `docker save`로 넘깁니다.
- **취약점 DB**: Docker 볼륨 `gscode-trivy-cache`(사용자 코드 컨테이너에는 붙이지 않음)에 두고, 마지막으로 받은 지 하루가 지났으면 받습니다(취약점 DB·Java DB). 동시에 도는 빌드는 볼륨 안 잠금 파일로 차례를 지킵니다. 받지 못하면 있는 DB로 검사하고 경고를 남기며, DB가 하나도 없으면 Security Scan이 실패합니다. Jenkins 서버에서 DB 배포처(`mirror.gcr.io`, Java DB 포함)로 HTTPS가 나가야 합니다. 볼륨을 지우면 다음 빌드가 다시 받습니다(`docker volume rm gscode-trivy-cache`).
- **Lint 설정 허용 목록**(`ci/lint-config.sha256`): 템플릿 버전별 Lint 설정 내용의 SHA-256입니다. 템플릿(`development-guardrail/templates`)의 Lint 설정을 바꾸면 같은 MR에서 `bash infra/jenkins/ci/checks/lint-config.sh digest <파일> <보호 파일 경로>`로 해시를 만들어 더하고, 지난 해시는 지우지 않습니다(그 템플릿으로 만든 저장소가 계속 통과). `tests/ci_test.sh`가 지금 템플릿의 내용이 목록에 있는지 확인하므로 빠뜨리면 테스트가 실패합니다. 템플릿에는 commit 전 Hook(`.githooks/pre-commit`)이 아직 없어 같은 확인을 commit 전에 하지 않습니다. 최종 판정은 Jenkins가 합니다.
- **빌드 시간**: Lint와 Trivy만큼 늘어납니다. 처음 검사는 취약점 DB(약 수백 MB)를 받느라 몇 분 걸립니다.

## 계정과 권한

| 계정 | 권한 | 용도 |
| --- | --- | --- |
| `admin` (`JENKINS_ADMIN_ID`) | 전체 관리 | 사람이 화면에서 관리 |
| `gscode-platform` | 읽기, Job 읽기·실행·취소, `apps` 폴더 안에서만 Job 삭제 | 배포 플랫폼의 API 호출. 취소는 확인용 배포 취소(DEP-16)와 앱 중단이 대기열 항목을 지우고 빌드를 멈출 때, 삭제는 앱 최종 삭제(INT-12)가 앱 Job을 지울 때 씁니다 |

익명 사용자는 아무것도 볼 수 없습니다. 가입은 막혀 있습니다.

- 플랫폼 계정에 Job 생성 권한을 주지 않습니다. Job을 만든 계정에는 matrix-auth가 그 Job의 Configure 권한을 자동으로 주므로, 플랫폼 토큰이 새면 파이프라인을 바꿔 Credential을 꺼낼 수 있기 때문입니다. 앱 Job은 입구 Job이 만듭니다.
- Job 삭제 권한은 전역이 아니라 `apps` 폴더의 권한(`jobs/apps.groovy`)으로 줍니다. 폴더 권한이 적용되도록 전역 전략은 `projectMatrix`입니다. 입구 Job(`gscode-dispatch`)·썸네일 Job은 지울 수 없습니다. 폴더 권한이라 `apps` 폴더 자체도 지울 수 있지만, 배포 플랫폼은 `apps/<앱 Job>`만 부르고 폴더는 Jenkins가 시작할 때 다시 만듭니다.
- 입구 Job이 jobDsl 단계를 쓰도록 Job DSL 스크립트 승인을 껐습니다(`casc/jenkins.yaml`의 `globalJobDslSecurityConfiguration`). Job 설정은 관리자만 바꿀 수 있고, jobDsl을 쓰는 Job은 입구 Job뿐입니다.

## 환경 변수

| 이름 | 내용 |
| --- | --- |
| `JENKINS_PORT` | 호스트 포트 (기본 8090. 배포 플랫폼 로컬 포트 8080과 겹치지 않게) |
| `JENKINS_URL` | 사용자가 접속하는 Jenkins 주소. 웹훅에 담는 빌드 주소의 기준 |
| `JENKINS_ADMIN_ID`, `JENKINS_ADMIN_PASSWORD` | 관리자 계정 |
| `JENKINS_PLATFORM_PASSWORD` | `gscode-platform` 계정 비밀번호. API 토큰을 발급할 때 로그인에만 씁니다 |
| `PLATFORM_WEBHOOK_URL` | 배포 플랫폼 웹훅 주소 (예: `https://gscode.co.kr/api/v1/webhooks/jenkins`) |
| `PLATFORM_WEBHOOK_TOKEN` | 웹훅 시크릿 토큰. 배포 플랫폼의 `JENKINS_WEBHOOK_TOKEN`과 같은 값 |
| `DOCKER_GID` | 호스트 Docker 소켓의 그룹 ID. Jenkins 컨테이너의 jenkins 사용자를 이 그룹에 넣습니다. Docker Desktop은 0, Linux는 `getent group docker`의 값(Ansible이 채움) |
| `GITLAB_BASE_URL` | 앱 저장소를 받을 GitLab 주소. `REPO_URL`이 이 주소 아래가 아니면 받지 않습니다 |
| `GITLAB_CLONE_TOKEN` | 앱 저장소 Clone용 GitLab 토큰(`read_repository`). Credential `gscode-gitlab-clone-token`이 됩니다 |
| `IMAGE_REGISTRY` | 산출물을 올릴 ECR 레지스트리 호스트(`<계정>.dkr.ecr.<리전>.amazonaws.com`). 비우면 만들기만 하고 올리지 않습니다 |
| `STATIC_BUCKET` | 정적 앱 파일을 올릴 S3 버킷. `IMAGE_REGISTRY`가 있는데 비어 있으면 정적 앱의 Push Image 단계가 실패합니다 |
| `ECR_PUSH_ACCESS_KEY_ID`, `ECR_PUSH_SECRET_ACCESS_KEY` | ECR Push·S3 업로드용 IAM 사용자(Terraform `jenkins.tf`) 액세스 키. Credential `gscode-ecr-push`가 됩니다 |

로컬 통합 테스트에서 ECR·S3 대신 Harbor·SeaweedFS에 올릴 때만 쓰는 값입니다([로컬 통합 테스트 3-1절](../../docs/wiki/03-conventions/local-e2e.md#3-1-로컬-kubernetes-배포-실행-환경)). 운영에서는 비워 둡니다.

| 이름 | 내용 |
| --- | --- |
| `IMAGE_REGISTRY_USERNAME`, `IMAGE_REGISTRY_PASSWORD` | ECR이 아닌 레지스트리의 계정(Harbor 로봇 계정). Credential `gscode-registry-login`이 됩니다. `IMAGE_REGISTRY`가 `*.dkr.ecr.*.amazonaws.com`이면 쓰지 않고 ECR 로그인을 합니다 |
| `IMAGE_REGISTRY_INSECURE` | `true`면 HTTP 레지스트리입니다. Docker 엔진은 HTTP 레지스트리에 Push하지 않으므로 BuildKit 컨테이너 빌더(`gscode-insecure-registry`, 처음 한 번 만듦)가 올리고, ORAS에는 `--plain-http`를 붙입니다 |
| `IMAGE_PLATFORM` | 이미지 아키텍처. 기본 `linux/arm64`(운영 EKS t4g). 로컬 노드가 amd64면 `linux/amd64` |
| `STATIC_S3_ENDPOINT` | S3 호환 저장소 주소(예: `http://host.docker.internal:18333`). 비우면 AWS S3 |
| `THUMBNAIL_HOST_RESOLVER_RULES` | 썸네일 촬영 Chromium의 호스트 매핑(예: `MAP *.gscode.localhost host.docker.internal`). 컨테이너 안에서 로컬 앱 주소를 호스트의 Envoy Gateway로 찾게 합니다 |

## 배포 플랫폼 연결

1. `gscode-platform` 계정으로 Jenkins에 로그인해 **사용자 메뉴 → Security → API Token → Add new Token**으로 토큰을 발급합니다. 토큰은 화면에 한 번만 보입니다.
2. 배포 플랫폼에 환경 변수를 넣습니다([배포 플랫폼 Backend README](../../deployment/backend/README.md#jenkins-연동)).

| 배포 플랫폼 환경 변수 | 값 |
| --- | --- |
| `JENKINS_BASE_URL` | Jenkins 주소 |
| `JENKINS_USERNAME` | `gscode-platform` |
| `JENKINS_API_TOKEN` | 1에서 발급한 토큰 |
| `JENKINS_WEBHOOK_TOKEN` | Jenkins의 `PLATFORM_WEBHOOK_TOKEN`과 같은 값 |

- 플랫폼 파드는 NAT Gateway를 거쳐 Jenkins를 부르므로, SSAFY EC2 보안 그룹에 NAT 공인 IP(`terraform output nat_public_ips`)의 Jenkins 포트를 허용합니다.
- API 토큰은 재시작·재빌드에도 남습니다. 토큰을 폐기하면 플랫폼의 `JENKINS_API_TOKEN`도 바꿉니다.

## 로컬에서 확인하기

```sh
cd infra/jenkins
cp .env.example .env            # 비밀번호, 웹훅 토큰, GitLab Clone 토큰을 채웁니다
docker compose up -d --build    # http://localhost:8090
```

1. 위 [배포 플랫폼 연결](#배포-플랫폼-연결) 1처럼 `gscode-platform`의 API 토큰을 발급합니다.
2. 배포 플랫폼을 Jenkins 설정과 함께 띄웁니다. 저장소 루트에서 실행합니다.

   ```sh
   JENKINS_BASE_URL=http://localhost:8090 JENKINS_API_TOKEN=<API 토큰>    JENKINS_WEBHOOK_TOKEN=<.env의 PLATFORM_WEBHOOK_TOKEN> GITLAB_BASE_URL=https://lab.ssafy.com    ./gradlew :deployment:bootRun
   ```

3. 플랫폼과 같은 방식으로 입구 Job을 실행합니다. 배포 ID는 `{프로젝트 ID}-{UUID 32자리}` 형식이고, 플랫폼 DB에 그 프로젝트(앱)가 있어야 웹훅과 진행 상황 조회가 반영됩니다.

   ```sh
   RID="1-$(uuidgen | tr -d - | tr A-Z a-z)"
   curl -u gscode-platform:<API 토큰> -X POST "http://localhost:8090/job/gscode-dispatch/buildWithParameters?delay=0sec"      --data-urlencode APP_JOB=<도메인>-1 --data-urlencode REQUEST_ID=$RID --data-urlencode PROJECT_ID=1      --data-urlencode REQUESTER_ID=1 --data-urlencode REPO_URL=https://lab.ssafy.com/group/app.git --data-urlencode GIT_REF=main      --data-urlencode APP_TYPE=FE_BE
   ```

   저장소 루트의 로컬 통합 테스트 환경(루트 `compose.yml`, 배포 프론트·Swagger)에서는 플랫폼의 개발 배포 요청(DEP-01)으로 실행하면 됩니다. Harbor·SeaweedFS에 올리고 로컬 Kubernetes까지 배포하는 순서는 [로컬 통합 테스트 3-1절](../../docs/wiki/03-conventions/local-e2e.md#실제-파이프라인으로-개발-배포부터-승격까지)에 있습니다.

4. 진행 상황을 확인합니다. `QUEUED` → `IN_PROGRESS` → `SUCCEEDED`로 바뀌고, 끝나면 단계별 결과가 채워집니다. 처음 빌드는 Gradle·npm 캐시를 채우느라 몇 분 걸립니다. 플랫폼 로그에는 `Jenkins 파이프라인 완료 requestId=... result=SUCCESS`가 남고, 앱의 개발 배포 이미지(`app.develop_image_name`)가 `gscode-local/apps/<앱 Job>@sha256:…`로 바뀝니다. `IMAGE_REGISTRY`를 비워 두면 이미지는 로컬 Docker에만 만들어집니다.

   ```sh
   curl -H "X-Member-Id: 1" http://localhost:8080/api/v1/deployments/$RID/pipeline
   ```

5. 실패는 저장소를 고쳐 확인합니다. 예를 들어 `APP_TYPE=STATIC_WEBSITE`로 fullstack 저장소를 실행하면 Verify에서, 실패하는 테스트를 넣으면 Test에서 실패합니다(`FAILED`, `failedStage`, 뒤 단계는 `NOT_RUN`).
6. 끝나면 `docker compose down -v`로 컨테이너와 볼륨을 지웁니다. 앱 캐시 볼륨은 `docker volume ls -q --filter label=gscode.ci.cache | xargs docker volume rm`으로 지웁니다.

## 썸네일 촬영 Job (S15P31A406-261)

확인용 배포가 끝난 앱의 첫 화면을 찍어 앱 스토어 썸네일로 올립니다. 결정과 보안 분석은 [ADR 0029](../../docs/wiki/02-architecture/adr/0029-thumbnail-capture-token-playwright.md)에 있습니다.

- **누가 실행하나**: 앱 Job이 아니라 배포 플랫폼입니다. 담당 현업자·관리자가 앱 상세에서 「자동으로 찍기」(PROJ-15)를 누르면 기다리지 않고 바로 실행하고, 그 밖에는 HOOK-01을 받은 뒤 Argo CD 반영(DEP-06과 같은 판정)을 확인하면 `POST /job/gscode-thumbnail/buildWithParameters`로 `PROJECT_ID`, `REQUEST_ID`, `TARGET_URL`(확인용 주소), `CAPTURE_TOKEN`(비밀번호 파라미터, 그 앱의 확인용 호스트에서 10분)을 넘깁니다. `gscode-platform` 계정의 기존 Job/Build 권한으로 충분합니다.
- **무엇을 하나**(`ci/thumbnail.sh`): 입력을 검사하고(확인용 주소 형식만), 촬영 이미지(`gscode-thumbnail:<Dockerfile 해시>`)가 없으면 만든 뒤, 권한 없는 일회용 컨테이너로 1280×800 이미지(WebP, 바꾸지 못하면 JPEG)를 받아 `PLATFORM_WEBHOOK_URL`과 같은 경로의 `…/api/v1/webhooks/thumbnails`(HOOK-03)에 웹훅 토큰으로 올립니다. 직접 올린 썸네일이 있으면 배포 플랫폼이 바꾸지 않습니다(앱 상세 「자동으로 찍기」(PROJ-15)로 실행한 촬영은 바꿈).
- **형식**(S15P31A406-361): WebP(품질 0.8)입니다. Playwright는 WebP로 찍지 못하므로 `capture.mjs`가 PNG로 찍어 같은 Chromium의 빈 페이지(`about:blank`, 새 컨텍스트) canvas로 바꿉니다. 바꾸지 못하면 로그(`WebP로 바꾸지 못해 JPEG로 찍습니다`)를 남기고 JPEG(품질 80)로 다시 찍습니다. `thumbnail.sh`는 매직 바이트로 형식을 정해 `image/webp`(`thumbnail.webp`)·`image/jpeg`(`thumbnail.jpg`)로 올리고, 둘 다 아니면 실패합니다. 정적 대시보드 화면 하나로 비교하면 JPEG 69,096바이트 → WebP 32,300바이트(약 53% 감소)였습니다. 이미 찍은 JPEG 썸네일은 그대로 둡니다.
- **실패하면**: 촬영 Job만 UNSTABLE입니다. 앱 Job·배포 결과·DEP-06에는 영향이 없습니다.
- **디스크**: Playwright 이미지가 약 2GB입니다. Dockerfile·`capture.mjs`가 바뀌면 다음 촬영 때 새 태그로 다시 만듭니다. 이전 태그는 이름이 남아 `docker image prune`으로는 지워지지 않으므로 `docker image ls gscode-thumbnail`로 보고 `docker image rm gscode-thumbnail:<이전 태그>`로 지웁니다.
- **운영 반영**: 새 Job·스크립트는 Jenkins 이미지에 들어가므로 Ansible `jenkins.yml`을 다시 실행해 이미지를 만들고 컨테이너를 새로 띄웁니다(`ci`·`jobs`·`pipelines`가 바뀌면 다시 빌드). 새 비밀값은 Jenkins에 없습니다. Jenkins 호스트에서 확인용 주소(`*.dev.<기본 도메인>`, ALB)로 HTTPS가 나가야 합니다. 처음 올린 뒤 Job이 보이지 않으면 [새 Job을 처음 추가한 뒤 404가 나면](#새-job을-처음-추가한-뒤-404가-나면)을 따릅니다.
- **스크립트만 바꿀 때**(예: WebP 전환, S15P31A406-361): 새 Job이 아니므로 아래 404 문제는 생기지 않고 재시작은 Ansible이 하는 한 번이면 됩니다. 진행 중인 빌드가 없을 때 진행합니다.
  1. 라즈베리파이의 `~/gscode-infra`를 평소처럼 병합된 커밋의 `git archive`로 맞춥니다(바꾸기 전 tgz 백업).
  2. 라즈베리파이에서 플레이북을 실행합니다. `ci` 파일이 바뀌었으므로 Jenkins 이미지를 다시 만들고 컨테이너를 다시 띄웁니다.

  ```sh
  cd ~/gscode-infra/infra/ansible
  ansible-playbook jenkins.yml --check --diff --ask-vault-pass     # ci 파일만 바뀌는지 확인
  ansible-playbook jenkins.yml --ask-vault-pass                    # 팀원 확인 뒤
  ```

  다음 촬영의 빌드 로그에 `촬영 이미지를 만듭니다`(새 태그)와 `배포 플랫폼에 올립니다(image/webp, …바이트)`가 남으면 반영된 것입니다.

## 공개 요청 보안 검사 Job (S15P31A406-76)

공개 요청 때 공개할 산출물을 Trivy로 다시 검사해, 확인용 배포 뒤 새로 알려진 취약점을 승인자가 보게 합니다([ADR 0047](../../docs/wiki/02-architecture/adr/0047-app-build-lint-trivy-and-publish-review-results.md) 결정 2). 공개 요청을 막지 않고 결과만 보냅니다. Lint·비밀정보는 다시 검사하지 않습니다(코드가 확인용 배포 때와 같음).

- **누가 실행하나**: 배포 플랫폼이 공개 요청(DEP-02)을 저장한 뒤, 그리고 승인자의 「보안 검사 다시 하기」 때 `POST /job/gscode-security-scan/buildWithParameters`로 실행합니다. `gscode-platform` 계정의 기존 Job/Build 권한으로 충분합니다.
- **파라미터**(모두 문자열)

| 이름 | 내용 |
| --- | --- |
| `PUBLISH_REQUEST_ID` | 공개 요청 ID(숫자). 결과와 함께 그대로 돌려줍니다 |
| `PROJECT_ID` | 프로젝트(앱) ID(숫자) |
| `SCAN_ID` | 이 검사 실행의 ID(소문자 32자리 hex). 결과와 함께 그대로 돌려줍니다 |
| `IMAGE_NAME` | 공개할 산출물 참조(`publish_request.image_name`, digest 고정). 컨테이너 앱은 이미지, 정적 앱은 OCI 아티팩트 |
| `APP_KIND` | `container` 또는 `static` |
| `REPO_URL`, `GIT_REF` | 의존성 잠금 파일을 읽을 저장소와 커밋 SHA. 앱 Job과 같은 규칙(`checkout.sh`)으로 받습니다 |

- **무엇을 하나**(`ci/publish-scan.sh`): 입력을 검사하고 커밋을 받은 뒤, 앱 Job의 Security Scan과 같은 Trivy 공통 함수(`ci/trivy.sh`)로 `frontend/package-lock.json`과 컨테이너 앱의 이미지를 검사합니다. 결과를 `PLATFORM_WEBHOOK_URL`과 같은 경로의 `…/api/v1/webhooks/security-scans`(HOOK-05)에 웹훅 토큰으로 `PUT`합니다(10초 간격 여섯 번 재시도). 토큰은 셸 변수로만 씁니다.
- **본문**

```json
{
  "publishRequestId": 12,
  "scanId": "0123456789abcdef0123456789abcdef",
  "result": {
    "status": "WARN",
    "scannedAt": "2026-11-04T15:00:00+09:00",
    "trivyVersion": "0.76.1",
    "dbUpdatedAt": "2026-11-04T06:00:00Z",
    "summary": { "CRITICAL": 0, "HIGH": 1, "MEDIUM": 3, "LOW": 5, "UNKNOWN": 0 },
    "findings": [
      { "id": "CVE-2026-0001", "severity": "HIGH", "target": "frontend/package-lock.json", "package": "example-lib",
        "installedVersion": "1.2.0", "fixedVersion": null, "title": "취약점 제목", "blocking": false }
    ],
    "buildUrl": "https://jenkins.example/job/gscode-security-scan/3/",
    "error": null
  }
}
```

- `status`는 `PASS`(취약점 없음)·`WARN`(경고만)·`FAIL`(`blocking`이 하나라도 있음)·`ERROR`(검사하지 못함)입니다. `blocking`은 고칠 버전이 있는 CRITICAL·HIGH입니다. `findings`는 심각도 순 최대 200건이고, `summary`는 자르기 전 전체 건수입니다.
- **검사하지 못하면**: 이유(`error`, 사람이 읽을 문구. 저장소 주소·토큰은 넣지 않음)와 함께 `status: "ERROR"`를 보내고 빌드는 실패로 끝납니다. 중단·시간 초과(20분)로 결과를 보내지 못하면 파이프라인의 `post`가 다시 부릅니다. 이미 보냈으면 아무것도 하지 않고, 만든 결과가 있으면 그 결과를, 없으면 `ERROR`를 보냅니다. 결과가 오지 않으면 공개 요청이 「검사 중」으로 남아 승인자가 「보안 검사 다시 하기」를 해야 하기 때문입니다. `PUBLISH_REQUEST_ID`·`SCAN_ID`가 형식에 맞지 않으면 보낼 곳을 몰라 보내지 않습니다.
- **빌드 보관**: 90일(앱 Job과 같음). 승인자는 `buildUrl`로 Jenkins 로그를 볼 수 있습니다.

### 반영 절차 (운영 Jenkins)

Lint·Security Scan 단계, 새 Job, ktlint jar는 모두 Jenkins 이미지에 들어가므로 이미지를 다시 만들어야 반영됩니다. 사람이 진행합니다.

1. 배포 플랫폼의 HOOK-05 수신과 Job 실행(워커 B, S15P31A406-76)이 함께 배포되어 있어야 공개 요청 검사 결과가 기록됩니다. Jenkins만 먼저 올려도 앱 Job은 동작하고, 새 Job은 실행되지 않을 뿐입니다.
2. 진행 중인 빌드와 대기열이 없을 때(아래 [새 Job을 처음 추가한 뒤 404가 나면](#새-job을-처음-추가한-뒤-404가-나면)의 확인 명령) 라즈베리파이의 `~/gscode-infra`를 병합된 커밋으로 맞추고 `ansible-playbook jenkins.yml --check --diff` 뒤 `ansible-playbook jenkins.yml`을 실행합니다. 이미지 빌드에서 Maven Central(ktlint jar)로 HTTPS가 나가야 합니다.
3. 새 Job(`gscode-security-scan`)이 처음 추가되므로, 뜬 뒤 `/job/gscode-security-scan/api/json`이 404면 위 절차대로 컨테이너를 한 번 더 재시작합니다.
4. 첫 앱 빌드의 Security Scan이 취약점 DB를 받습니다. Jenkins 서버에서 `mirror.gcr.io`로 HTTPS가 나가는지 먼저 확인합니다. 새 비밀값이나 Credential은 없습니다(웹훅 토큰·Clone 토큰·ECR 키를 그대로 씀).

## 운영 주의사항 (SSAFY EC2)

운영 Jenkins에서 직접 겪고 확인한 내용입니다.

### 새 Job을 처음 추가한 뒤 404가 나면

`jobs/apps.groovy`에 새 Job을 더한 이미지를 Ansible `jenkins.yml`로 올린 직후, 그 Job이 실행 중인 Jenkins에 보이지 않았습니다(2026-10-28, `gscode-thumbnail` 추가 때). 이미 있던 Job을 고칠 때는 이 문제가 없었습니다.

- **증상**: Job 목록에 새 Job이 없고 `/job/<Job 이름>/api/json`이 404입니다. 그런데 Jenkins 로그에는 Job DSL의 `createOrUpdateConfig for <Job 이름>`이 남고, `/var/jenkins_home/jobs/<Job 이름>/config.xml`도 생겨 있습니다.
- **원인**: 로그 순서가 `System config loaded` → Job DSL 처리(`createOrUpdateConfig`) → `Loaded all jobs`였습니다. Jenkins는 시작할 때 미리 정한 Job 폴더 목록으로 Job을 불러오므로, 그 시점에 없던 새 Job은 메모리에 올라가지 않은 것으로 보입니다.
- **확인**: `gscode-platform` 계정과 API 토큰으로 Job 목록을 봅니다. curl은 `[]`를 주소 패턴으로 읽으므로 `-g`를 붙입니다.

  ```sh
  curl -g -u gscode-platform:<API 토큰> "<Jenkins 주소>/api/json?tree=jobs[name]"
  ```

- **조치**: 재시작하면 돌고 있는 빌드가 끊기므로, 진행 중인 빌드(`busyExecutors`가 0)와 대기열(`items`가 비어 있음)을 먼저 확인합니다. 그다음 서버에서 Jenkins 컨테이너를 한 번 더 재시작합니다. Ansible은 파일이 바뀌지 않으면 컨테이너를 다시 시작하지 않으므로 플레이북을 다시 실행해도 소용없습니다. 다시 뜬 뒤 위 확인 명령으로 Job이 보이는지(`/job/<Job 이름>/api/json` 200) 확인합니다.

  ```sh
  curl -g -u gscode-platform:<API 토큰> "<Jenkins 주소>/computer/api/json?tree=busyExecutors"
  curl -g -u gscode-platform:<API 토큰> "<Jenkins 주소>/queue/api/json?tree=items[id]"
  sudo docker restart gscode-jenkins-jenkins-1
  ```

## 플러그인 버전 올리기

`plugins.txt`의 버전을 지우고 이미지를 빌드한 뒤, 설치된 버전을 확인해 다시 고정합니다. Jenkins 이미지 태그(`Dockerfile`의 `FROM`)를 올릴 때도 같이 확인합니다.

```sh
docker run --rm --entrypoint sh gscode-jenkins:local -c \
  'cd /usr/share/jenkins/ref/plugins && for p in *.jpi; do unzip -p $p META-INF/MANIFEST.MF | grep -E "^(Short-Name|Plugin-Version)"; done'
```

## 검사와 MCP 실패 사유 (S15P31A406-169, S15P31A406-435)

Jenkins 검사는 개발 규칙과 완전히 별개입니다([ADR 0040](../../docs/wiki/02-architecture/adr/0040-rules-from-git-separate-from-jenkins.md)). 개발 규칙은 AI 에이전트가 MCP(`get_rules`·`get_rule`)로 읽는 안내이고, 규칙을 바꿔도 Jenkins 동작은 바뀌지 않습니다. 배포 플랫폼은 규칙 버전을 넘기지 않고, Jenkins는 이 폴더에 정의된 검사를 늘 모두 실행합니다. 이전 배포 플랫폼이 `POLICY_REF`·`CHECK_REF`를 보내도 Job에 없는 파라미터라 무시됩니다. 결과 파일에는 규칙 버전(`policyRef`)을 남기지 않습니다.

`ci/verify.sh`는 `ci/checks/`의 검사를 차례로 실행합니다.

| 검사 | 규칙 | 내용 |
| --- | --- | --- |
| `checks/structure.sh` | G-04 | 표준 템플릿 구조(필수 파일, `gscode.yaml`의 type, 심볼릭 링크·서브모듈)와 앱 종류(`CI_STATE/app-kind`) |
| `checks/migration.sh` | G-14 | 앱 DB 마이그레이션 정적 검사(ADR 0035 14). fullstack 앱에만 적용 |
| `checks/lint-config.sh` | G-04 | Lint 설정 보호. 템플릿의 Lint 설정이 허용 목록(`lint-config.sha256`)의 내용인지([Lint·보안 검사](#lint보안-검사-s15p31a406-76)) |
| `checks/secrets.sh` | G-01, G-15 | 비밀정보·주민등록번호·외국인등록번호(Trivy). 확실하지 않은 개인정보 모양은 경고 |

구조 검사가 실패해도 나머지 검사를 이어서 실행해 위반을 한 번에 알리고, 하나라도 실패하면 Verify를 실패시킵니다. G-05 테스트 실패는 Test 단계(`test.sh`)를 실패시킵니다. 검사를 더하거나 바꾸려면 `ci/checks/`와 `verify.sh`를 고치고 Jenkins 이미지를 다시 배포합니다. 규칙 문장(`development-guardrail/policies/`)도 함께 맞추는 것이 좋지만, Jenkins는 규칙 파일을 읽지 않습니다.

Job 파라미터(`jobs/apps.groovy`, `jobs/app_job.groovy`, `pipelines/dispatch.Jenkinsfile`)에서 `POLICY_REF`·`CHECK_REF`를 지웠으므로 master에 반영된 뒤 Ansible `jenkins.yml`을 다시 실행합니다.

`CI_STATE`는 `<workspace>/.gscode/<빌드 번호>`로 빌드마다 분리합니다. 소스를 받기 전 검증 실패도 실패 결과 파일을 비우고, 보고서를 보관한 뒤 현재 빌드의 상태 폴더만 정리합니다. Verify·Lint·Security Scan은 Jenkins 전용 `CI_STATE/failures.jsonl`(실패)과 `CI_STATE/warnings.jsonl`(경고)에 ruleId·title·location·detail·fixRequest·secretExposed를 같은 모양으로 남깁니다(`lib.sh`의 `report_item`). 사용자 빌드 컨테이너는 이 경로를 마운트하지 않습니다. 파이프라인은 이 결과를 `pipeline-result.json`의 `failures`·`warnings`(앞 100건, 전체 건수는 `warningCount`)에 포함하고, 구조화 결과가 없거나 비어 있는 단계 실패는 단계 이름만 남깁니다. API DEP-09가 이 정보를 읽고 플랫폼의 수정 안내를 생성합니다(경고는 `warnings`로, 배포를 막지 않는다는 안내와 함께). G-01 상세 원문은 AI에게 보내지 않습니다.

Jenkins 이미지에는 JSON 문자열을 안전하게 이스케이프하는 jq를 포함합니다. 기존 Jenkins에 적용할 때는 이미지를 다시 빌드합니다.
