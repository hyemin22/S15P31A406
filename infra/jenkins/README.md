# Jenkins

GSCode CI Jenkins의 이미지, 설정(JCasC), 파이프라인 Job 정의입니다. SSAFY EC2에는 [Ansible](../ansible/README.md)이 이 폴더를 복사해 Docker Compose로 띄웁니다.

모든 앱 Job은 같은 표준 파이프라인(**Verify → Build → Test → Push Image**)을 씁니다. 현업자는 표준 템플릿만 쓰므로 사용자 저장소에는 Jenkinsfile이 없고, 빌드·테스트 명령과 로그 정책도 이 파이프라인이 정합니다. 개발 배포는 웹훅을 받은 배포 플랫폼과 Argo CD가 하므로 Jenkins에는 배포 단계가 없습니다(S15P31A406-147). 산출물 규격(ECR 저장소·태그, `imageName`)도 그 작업에서 정한 것을 따릅니다. 단계별 동작은 아래 [표준 파이프라인](#표준-파이프라인)에 있습니다.

## 구조

```text
infra/jenkins/
├── Dockerfile                          # jenkins/jenkins LTS(JDK 21) + 플러그인 + 설정을 넣은 이미지
├── plugins.txt                         # 플러그인 (버전 고정)
├── compose.yaml                        # 컨테이너 실행 정의. 값은 .env에서 읽습니다
├── .env.example                        # 로컬 확인용 환경 변수 예시
├── casc/jenkins.yaml                   # JCasC: 계정, 권한, 파이프라인 환경 변수, Credential(웹훅·GitLab·ECR), Job 등록
├── jobs/apps.groovy                    # Job DSL(시작할 때): apps 폴더, 입구 Job(gscode-dispatch), 썸네일 촬영 Job(gscode-thumbnail)
├── jobs/app_job.groovy                 # Job DSL(배포할 때): 앱 Job(apps/<도메인>-<프로젝트 ID>)
├── pipelines/
│   ├── dispatch.Jenkinsfile            # 입구 Job: 앱 Job을 만들거나 갱신하고 실행
│   ├── gscode-pipeline.Jenkinsfile     # 앱 Job이 모두 함께 쓰는 표준 파이프라인
│   └── thumbnail.Jenkinsfile           # 썸네일 촬영 Job: 확인용 주소의 첫 화면을 찍어 배포 플랫폼에 올림
├── ci/                                 # 표준 파이프라인의 단계 스크립트
│   ├── lib.sh                          # 공통 설정(빌드 도구 이미지, 자원·로그 상한)과 일회용 컨테이너 실행 함수
│   ├── checkout.sh, verify.sh          # Verify: 소스 받기, 표준 템플릿 구조 검사
│   ├── build.sh, test.sh, push.sh      # Build, Test, Push Image
│   ├── cleanup.sh                      # 끝날 때 이 빌드의 컨테이너·볼륨 정리
│   ├── thumbnail.sh                    # 썸네일 촬영 Job의 동작(입력 검사, 촬영 컨테이너 실행, HOOK-03 업로드)
│   ├── thumbnail/                      # 촬영 컨테이너(Playwright 공식 이미지 + capture.mjs). 처음 촬영할 때 호스트에서 만듦
│   ├── app.Dockerfile                  # 컨테이너 앱의 실행 이미지(사용자 저장소의 Dockerfile은 쓰지 않음)
│   └── gscode.init.gradle              # 테스트 출력 설정을 덮어쓰는 Gradle init 스크립트
└── tests/ci_test.sh                    # 단계 스크립트 테스트 (이미지에 넣지 않음)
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
    Note over A: Verify → Build → Test → Push Image<br/>끝나면 pipeline-result.json 첨부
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
    { "name": "Test", "status": "FAILURE", "durationMs": 27610 },
    { "name": "Push Image", "status": "NOT_RUN", "durationMs": null }
  ]
}
```

- `result`는 웹훅을 보내기 직전의 Jenkins 빌드 결과(`SUCCESS`, `UNSTABLE`, `FAILURE`, `NOT_BUILT`, `ABORTED`)입니다. 웹훅을 끝내 보내지 못하면 실제 빌드 결과는 실패로 바뀌므로, 플랫폼은 진행 상황을 볼 때 Jenkins 빌드 결과를 따릅니다.
- `stages[].status`는 `SUCCESS`, `FAILURE`, `ABORTED`, `NOT_RUN`입니다. 앞 단계가 실패하거나 중단되면 뒤 단계는 `NOT_RUN`입니다.
- `commitSha`는 Verify 단계에서 받은 커밋입니다. 소스를 받지 못했으면 null입니다.
- `imageName`은 digest로 고정한 산출물 참조(`<레지스트리>/apps/<앱 Job>@sha256:…`)입니다. 컨테이너 앱은 이미지, 정적 앱은 OCI 아티팩트입니다. Push Image 단계까지 가지 못했으면 null입니다. 이미지 저장소를 설정하지 않은 로컬 Jenkins는 레지스트리 자리에 `gscode-local`을 씁니다(올리지 않음).
- 플랫폼은 성공한 빌드의 `imageName`을 앱의 개발 배포 이미지로 기록합니다. 토큰이 없거나 다르면 ERR-HOOK-01(401)로 응답합니다.
- 실제 파이프라인(S15P31A406-52)의 `imageName`은 digest로 고정한 산출물 참조(`{레지스트리}/apps/{도메인}-{프로젝트 ID}@sha256:…`)입니다. 정적 앱은 ECR의 OCI 아티팩트 참조이고, 같은 빌드에서 S3 digest 경로에도 올립니다. 개발 배포는 플랫폼이 배포 정의 저장소에 커밋하면 Argo CD가 하므로 `Deploy Dev` 단계는 파이프라인에서 빠집니다([ADR 0014](../../docs/wiki/02-architecture/adr/0014-gitops-deploy-repo-argocd.md)).

## 표준 파이프라인

| 단계 | 하는 일 |
| --- | --- |
| Verify | `GIT_REF`의 커밋을 받고(`checkout.sh`), 표준 템플릿 구조를 검사합니다(`verify.sh`). 위반이 있으면 뒤 단계를 실행하지 않습니다 |
| Build | 프론트엔드를 `npm ci` → `vue-tsc --build` → `vite build`로 빌드합니다. 컨테이너 앱은 그 결과를 백엔드 `src/main/resources/static/`에 넣고 `gradlew bootJar`로 실행 jar를 만듭니다 |
| Test | 컨테이너 앱은 `gradlew test`, 모든 앱은 `vitest run --silent`. 한쪽이 실패해도 다른 쪽까지 실행해 결과를 함께 남깁니다 |
| Push Image | 산출물을 ECR `apps/<앱 Job>`에 배포 ID 태그로 올립니다. 컨테이너 앱은 표준 Dockerfile(`ci/app.Dockerfile`)로 만든 ARM64 이미지, 정적 앱은 `frontend/dist`의 ORAS OCI 아티팩트입니다. 정적 앱은 같은 파일을 S3 `<앱 Job>/sha256-<digest>/`에도 올리고, 이미 있는 경로는 다시 올리지 않습니다 |

앱 타입별 처리는 다음과 같습니다. `FE_ONLY`는 표준 템플릿이 없어 Verify에서 실패합니다.

| `APP_TYPE` | `gscode.yaml`의 `type` | 산출물 |
| --- | --- | --- |
| `STATIC_WEBSITE` | `frontend` | 정적 파일(OCI 아티팩트 + S3) |
| `FE_BE`, `FE_BE_DB` | `fullstack` | Spring Boot가 프론트엔드까지 담은 컨테이너 이미지 하나 |

### 사용자 코드 격리

빌드 스크립트, 테스트, npm 패키지 스크립트는 사용자(AI)가 쓴 코드입니다. 그래서 Jenkins 컨테이너에서 실행하지 않고, 명령마다 새로 띄우는 일회용 컨테이너에서 실행합니다([ADR 0013](../../docs/wiki/02-architecture/adr/0013-ci-disposable-build-containers.md)).

- 일회용 컨테이너에는 Docker 소켓과 Credential을 주지 않습니다. 이 빌드의 볼륨(`gscode-build-<앱 Job>-<빌드 번호>`)과 이 앱의 캐시 볼륨(`gscode-cache-<앱 Job>`, Gradle·npm 캐시)만 붙고, uid 1000·권한 없음(`--cap-drop ALL`)·CPU 2개·메모리 4GiB로 실행합니다.
- 소스는 Jenkins 작업 공간에서 받아 볼륨에 복사합니다. 사용자 코드는 Jenkins 작업 공간과 `jenkins_home`을 볼 수 없습니다. 심볼릭 링크는 일반 파일로 받고(Verify에서 위반으로 막음), 빌드 결과에 심볼릭 링크가 있으면 실패합니다.
- Push Image 단계는 사용자 코드가 모두 끝난 뒤 실행합니다. 이미지는 실행 jar와 표준 Dockerfile만 담은 컨텍스트로 만들고, 사용자 저장소의 Dockerfile은 쓰지 않습니다. ECR 키는 이 단계에서만 Credential로 꺼냅니다.
- 빌드가 어떻게 끝나든(중단 포함) 마지막에 이 빌드의 컨테이너와 볼륨을 지웁니다. 캐시 볼륨은 남깁니다.

### 로그

빌드 로그는 현업자와 AI 에이전트가 읽습니다(DEP-10). 로그 수준은 파이프라인이 정합니다.

- Gradle은 `--console=plain`, 로그 수준 lifecycle로 실행합니다. 사용자의 `gradle.properties`에서 info·debug를 켜도 적용되지 않습니다.
- 테스트의 표준 출력은 남기지 않습니다. Gradle은 init 스크립트(`ci/gscode.init.gradle`)로 `showStandardStreams`를 끄고 실패한 테스트만 짧게 보여 주며, vitest는 `--silent`로 실행합니다. 테스트 출력이 필요하면 현업자가 로컬에서 돌립니다.
- 사용자 코드를 실행하는 명령마다 앞 1500줄과 끝 500줄만 남기고, 한 줄은 1000바이트에서 자릅니다. 색 코드는 끕니다(`NO_COLOR`).
- 저장소 주소, GitLab 주소, 웹훅 주소, 토큰을 남기지 않습니다. git 오류 메시지의 주소도 지웁니다.

### 테스트

Docker 없이 확인할 수 있는 부분(Verify의 구조 검사와 앱 종류 판정, 로그 상한)은 다음으로 테스트합니다. 빌드·이미지 단계는 아래 [로컬에서 확인하기](#로컬에서-확인하기)처럼 로컬 Jenkins로 확인합니다.

```sh
bash infra/jenkins/tests/ci_test.sh
# Groovy가 있는 환경에서 실제 Jenkinsfile의 환경 설정·결과 수집 회귀 검증
groovy infra/jenkins/tests/pipeline_report_test.groovy infra/jenkins/pipelines/gscode-pipeline.Jenkinsfile
```

### 빌드 도구 버전

빌드 도구 이미지는 `ci/lib.sh`에, 실행 이미지는 `ci/app.Dockerfile`에 고정합니다. 템플릿의 Node(`.nvmrc`), Java toolchain을 바꾸면 함께 올립니다.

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

## MCP 실패 사유와 규칙 버전 (S15P31A406-169)

플랫폼은 개발 배포 요청 시 현재 규칙 묶음 버전을 `POLICY_REF`로, 그 묶음의 검사 버전을 `CHECK_REF`로 보냅니다([ADR 0025](../../docs/wiki/02-architecture/adr/0025-rules-managed-in-ops-check-ref.md), S15P31A406-263). 입구 Job은 앱 Job에 그대로 전달하고 `ci/verify.sh`는 `CHECK_REF`(없으면 `POLICY_REF`, 이전 배포 플랫폼 호환)로 검사 구현을 선택합니다. 현재는 검사 버전 `policy-v1.0`(`ci/policies/policy-v1.0.sh`, 표준 템플릿 구조 G-04)과 `policy-v1.1`(`ci/policies/policy-v1.1.sh`, v1.0 + 앱 DB 마이그레이션 정적 검사 G-14)을 지원하며 `POLICY_REF` 누락·미지원 검사 버전은 실패합니다. 검사 구현을 고르면 `POLICY_REF`를 `CI_STATE/policy-ref`에 기록하고 결과 파일의 `policyRef`는 이 값(AI가 받은 묶음 버전)을 사용합니다. 검사 구현을 선택하지 못하면 `policyRef`는 null입니다.

검사 구현은 개발 규칙 설정과 상관없이 검사 버전의 규칙을 모두 검사합니다(S15P31A406-402). 개발 규칙은 로컬 개발 에이전트가 읽는 문서이고, G-04 구조 위반·G-14 마이그레이션 위반은 Verify를, G-05 테스트 실패는 Test 단계를 늘 실패시킵니다. S15P31A406-396에서 더했던 `CHECKED_RULES` 파라미터(관리자가 켠 규칙만 검사)는 지웠습니다. Job 파라미터(`jobs/apps.groovy`, `jobs/app_job.groovy`, `pipelines/dispatch.Jenkinsfile`)가 바뀌므로 master에 반영된 뒤 Ansible `jenkins.yml`을 다시 실행합니다. 396이 들어간 Jenkins에서 이 수정 전에 `jenkins.yml`을 실행하면 관리자가 끈 규칙의 검사가 빠지므로, 그 전에는 실행하지 않습니다.

규칙 묶음은 운영 관리에서 발행하고, 발행하면 Jenkins가 지원하는 마지막 검사 버전(`RuleChecks`의 마지막 항목)이 붙습니다. 그래서 규칙을 발행할 때마다 Jenkins 이미지를 다시 배포하지 않습니다. 새 검사 구현이 필요하면 `ci/policies/<검사 버전>.sh`와 `verify.sh`의 case, 백엔드 공통 모듈의 `RuleChecks`(검사 버전별 검사 구현이 있는 규칙, 맨 뒤에 더함, 테스트가 `verify.sh`와 같은지 확인)를 함께 고쳐 Jenkins 이미지를 먼저 배포한 뒤 운영 관리를 배포합니다. 그다음 발행부터 새 검사 버전이 붙습니다. 현재 v1.0 검사는 기존 최소 템플릿 구조 검사(G-04)와 테스트 단계(G-05)이며, 전체 정책 검사 추가는 각 담당 작업에서 진행합니다.

`CI_STATE`는 `<workspace>/.gscode/<빌드 번호>`로 빌드마다 분리합니다. 소스를 받기 전 검증 실패도 실패 결과와 적용 버전 파일을 비우고, 보고서를 보관한 뒤 현재 빌드의 상태 폴더만 정리합니다. Verify는 Jenkins 전용 `CI_STATE/failures.jsonl`에 ruleId·title·location·detail·fixRequest·secretExposed를 남깁니다. 사용자 빌드 컨테이너는 이 경로를 마운트하지 않습니다. 파이프라인은 이 결과를 `pipeline-result.json.failures`에 포함하고, 구조화 결과가 없거나 비어 있는 단계 실패는 단계 이름만 남깁니다. API DEP-09가 이 정보를 읽고 플랫폼의 수정 안내를 생성합니다. G-01 상세 원문은 AI에게 보내지 않습니다.

Jenkins 이미지에는 JSON 문자열을 안전하게 이스케이프하는 jq를 포함합니다. 기존 Jenkins에 적용할 때는 이미지를 다시 빌드합니다.
