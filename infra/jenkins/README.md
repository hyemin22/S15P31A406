# Jenkins

GSCode CI Jenkins의 이미지, 설정(JCasC), 파이프라인 Job 정의입니다. SSAFY EC2에는 [Ansible](../ansible/README.md)이 이 폴더를 복사해 Docker Compose로 띄웁니다.

지금 파이프라인은 **더미**입니다. 단계(Verify → Build → Test → Push Image → Deploy Dev)만 흉내 내고 실제 검증·빌드·이미지 Push는 하지 않습니다. 실제 단계는 표준 Jenkins 파이프라인 작업(S15P31A406-52)에서 채웁니다.

## 구조

```text
infra/jenkins/
├── Dockerfile                          # jenkins/jenkins LTS(JDK 21) + 플러그인 + 설정을 넣은 이미지
├── plugins.txt                         # 플러그인 (버전 고정)
├── compose.yaml                        # 컨테이너 실행 정의. 값은 .env에서 읽습니다
├── .env.example                        # 로컬 확인용 환경 변수 예시
├── casc/jenkins.yaml                   # JCasC: 계정, 권한, 웹훅 주소, 웹훅 토큰 Credential, Job 등록
├── jobs/apps.groovy                    # Job DSL(시작할 때): apps 폴더와 입구 Job(gscode-dispatch)
├── jobs/app_job.groovy                 # Job DSL(배포할 때): 앱 Job(apps/<도메인>-<프로젝트 ID>)
└── pipelines/
    ├── dispatch.Jenkinsfile            # 입구 Job: 앱 Job을 만들거나 갱신하고 실행
    └── gscode-pipeline.Jenkinsfile     # 앱 Job이 모두 함께 쓰는 표준 파이프라인 (더미)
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

    P->>D: POST /job/gscode-dispatch/buildWithParameters<br/>Basic 인증(gscode-platform + API 토큰)<br/>APP_JOB, REQUEST_ID, PROJECT_ID, REQUESTER_ID, REPO_URL, GIT_REF
    D-->>P: 201 Created, Location: /queue/item/{id}/
    Note over D: Job DSL로 앱 Job을 만들거나<br/>지금 Jenkinsfile로 갱신
    D->>A: build(wait: false), 같은 파라미터
    Note over A: Verify → Build → Test → Push Image → Deploy Dev (더미)<br/>끝나면 pipeline-result.json 첨부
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
| `GIT_REF` | 빌드할 브랜치 또는 커밋 |
| `FAIL_AT_STAGE` | 확인용. 이 이름의 단계(예: `Build`)를 실패로 끝냅니다. 플랫폼은 넘기지 않습니다 |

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
  "durationMs": 4645,
  "gitRef": "main",
  "commitSha": null,
  "imageName": null,
  "stages": [
    { "name": "Verify", "status": "SUCCESS", "durationMs": 1062 },
    { "name": "Build", "status": "FAILURE", "durationMs": 1128 },
    { "name": "Test", "status": "NOT_RUN", "durationMs": null },
    { "name": "Push Image", "status": "NOT_RUN", "durationMs": null },
    { "name": "Deploy Dev", "status": "NOT_RUN", "durationMs": null }
  ]
}
```

- `result`는 웹훅을 보내기 직전의 Jenkins 빌드 결과(`SUCCESS`, `UNSTABLE`, `FAILURE`, `NOT_BUILT`, `ABORTED`)입니다. 웹훅을 끝내 보내지 못하면 실제 빌드 결과는 실패로 바뀌므로, 플랫폼은 진행 상황을 볼 때 Jenkins 빌드 결과를 따릅니다.
- `stages[].status`는 `SUCCESS`, `FAILURE`, `ABORTED`, `NOT_RUN`입니다. 앞 단계가 실패하거나 중단되면 뒤 단계는 `NOT_RUN`입니다.
- `commitSha`와 `imageName`은 더미 파이프라인에서 각각 null과 `dummy/<앱 Job>:<빌드 번호>`입니다. 실제 값은 S15P31A406-52에서 채웁니다.
- 플랫폼은 성공한 빌드의 `imageName`을 앱의 개발 배포 이미지로 기록합니다. 토큰이 없거나 다르면 ERR-HOOK-01(401)로 응답합니다.

## 계정과 권한

| 계정 | 권한 | 용도 |
| --- | --- | --- |
| `admin` (`JENKINS_ADMIN_ID`) | 전체 관리 | 사람이 화면에서 관리 |
| `gscode-platform` | 읽기, Job 읽기·실행 | 배포 플랫폼의 API 호출 |

익명 사용자는 아무것도 볼 수 없습니다. 가입은 막혀 있습니다.

- 플랫폼 계정에 Job 생성 권한을 주지 않습니다. Job을 만든 계정에는 matrix-auth가 그 Job의 Configure 권한을 자동으로 주므로, 플랫폼 토큰이 새면 파이프라인을 바꿔 Credential을 꺼낼 수 있기 때문입니다. 앱 Job은 입구 Job이 만듭니다.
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
cp .env.example .env            # 비밀번호와 웹훅 토큰을 채웁니다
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
   curl -u gscode-platform:<API 토큰> -X POST "http://localhost:8090/job/gscode-dispatch/buildWithParameters?delay=0sec"      --data-urlencode APP_JOB=<도메인>-1 --data-urlencode REQUEST_ID=$RID --data-urlencode PROJECT_ID=1      --data-urlencode REQUESTER_ID=1 --data-urlencode REPO_URL=https://lab.ssafy.com/group/app.git --data-urlencode GIT_REF=main
   ```

4. 진행 상황을 확인합니다. `QUEUED` → `IN_PROGRESS` → `SUCCEEDED`로 바뀌고, 끝나면 단계별 결과가 채워집니다. 플랫폼 로그에는 `Jenkins 파이프라인 완료 requestId=... result=SUCCESS`가 남고, 앱의 개발 배포 이미지(`app.develop_image_name`)가 `dummy/<앱 Job>:<빌드 번호>`로 바뀝니다.

   ```sh
   curl -H "X-Member-Id: 1" http://localhost:8080/api/v1/deployments/$RID/pipeline
   ```

5. 실패는 `--data-urlencode FAIL_AT_STAGE=Build`를 더해 확인합니다(`FAILED`, `failedStage: Build`, 뒤 단계는 `NOT_RUN`).
6. 끝나면 `docker compose down -v`로 컨테이너와 볼륨을 지웁니다.

## 플러그인 버전 올리기

`plugins.txt`의 버전을 지우고 이미지를 빌드한 뒤, 설치된 버전을 확인해 다시 고정합니다. Jenkins 이미지 태그(`Dockerfile`의 `FROM`)를 올릴 때도 같이 확인합니다.

```sh
docker run --rm --entrypoint sh gscode-jenkins:local -c \
  'cd /usr/share/jenkins/ref/plugins && for p in *.jpi; do unzip -p $p META-INF/MANIFEST.MF | grep -E "^(Short-Name|Plugin-Version)"; done'
```
