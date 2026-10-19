# Jenkins

GSCode CI Jenkins의 이미지, 설정(JCasC), 파이프라인 Job 정의입니다. SSAFY EC2에는 [Ansible](../ansible/README.md)이 이 폴더를 복사해 Docker Compose로 띄웁니다.

지금 파이프라인은 **더미**입니다. 단계(Check → Build → Test → Push Image → Deploy Dev)만 흉내 내고 실제 검사·빌드·이미지 Push는 하지 않습니다. 실제 단계는 표준 Jenkins 파이프라인 작업(S15P31A406-52)에서 채웁니다.

## 구조

```text
infra/jenkins/
├── Dockerfile                          # jenkins/jenkins LTS(JDK 21) + 플러그인 + 설정을 넣은 이미지
├── plugins.txt                         # 플러그인 (버전 고정)
├── compose.yaml                        # 컨테이너 실행 정의. 값은 .env에서 읽습니다
├── .env.example                        # 로컬 확인용 환경 변수 예시
├── casc/jenkins.yaml                   # JCasC: 계정, 권한, 웹훅 주소, 웹훅 토큰 Credential, Job 등록
├── jobs/gscode_pipeline.groovy         # Job DSL: gscode-pipeline Job과 파라미터
└── pipelines/gscode-pipeline.Jenkinsfile  # 파이프라인 본문 (더미)
```

- 설정은 이미지에 넣습니다. 시작할 때마다 JCasC가 적용되므로 **화면에서 바꾼 설정은 재시작하면 되돌아갑니다.** 설정은 이 폴더에서 고칩니다.
- 빌드 기록과 API 토큰은 `jenkins_home` 볼륨에 남습니다. 이미지를 다시 빌드해도 지워지지 않습니다.
- 설정 파일을 못 읽으면 Jenkins가 보안 설정 없이(익명 접근 허용) 뜹니다. 이미지 빌드에서 파일 권한을 맞추고 필수 플러그인이 없으면 빌드를 실패시키며, Ansible은 마지막에 익명 요청이 403인지 확인합니다.

## 연동 흐름

```mermaid
sequenceDiagram
    participant P as 배포 플랫폼 API
    participant J as Jenkins (SSAFY EC2)

    P->>J: POST /job/gscode-pipeline/buildWithParameters<br/>Basic 인증(gscode-platform + API 토큰)<br/>REQUEST_ID, PROJECT_ID, REPO_URL, GIT_REF
    J-->>P: 201 Created, Location: /queue/item/{id}/
    Note over J: Check → Build → Test → Push Image → Deploy Dev (더미)
    J->>P: POST /api/v1/webhooks/jenkins (HOOK-01)<br/>X-GSCode-Webhook-Token 헤더
    P-->>J: 204 No Content
```

- 플랫폼은 `RestJenkinsClient`(`deployment/backend`)로 Job을 실행합니다. `REQUEST_ID`는 플랫폼이 만들어 넘기고, Jenkins가 웹훅으로 그대로 돌려줍니다.
- 파이프라인은 결과와 관계없이(성공·실패·중단) 끝나면 웹훅을 보냅니다. `REQUEST_ID` 없이 화면에서 직접 실행한 빌드는 알리지 않습니다.
- 웹훅이 실패하면(플랫폼 응답이 2xx가 아님) 세 번 다시 보내고, 그래도 실패하면 빌드가 실패로 끝납니다.

### Job 파라미터

| 이름 | 내용 |
| --- | --- |
| `REQUEST_ID` | 플랫폼이 만든 실행 ID. 웹훅으로 돌려줍니다 |
| `PROJECT_ID` | 프로젝트(앱) ID |
| `REPO_URL` | GitLab 저장소 Clone 주소 |
| `GIT_REF` | 빌드할 브랜치 또는 커밋 |
| `FAIL_AT_STAGE` | 확인용. 이 이름의 단계(예: `Build`)를 실패로 끝냅니다. 플랫폼은 넘기지 않습니다 |

### 웹훅 본문 (HOOK-01)

```json
{
  "requestId": "5f0c2a7e-4b1d-4a8e-9a57-0d7f3c2b9e11",
  "projectId": 3,
  "result": "SUCCESS",
  "buildNumber": 12,
  "buildUrl": "https://jenkins.example.com/job/gscode-pipeline/12/",
  "durationMs": 9590
}
```

`result`는 Jenkins 빌드 결과(`SUCCESS`, `UNSTABLE`, `FAILURE`, `NOT_BUILT`, `ABORTED`)입니다. 토큰이 없거나 다르면 플랫폼은 ERR-HOOK-01(401)로 응답합니다.

## 계정과 권한

| 계정 | 권한 | 용도 |
| --- | --- | --- |
| `admin` (`JENKINS_ADMIN_ID`) | 전체 관리 | 사람이 화면에서 관리 |
| `gscode-platform` | 읽기, Job 읽기·실행 | 배포 플랫폼의 API 호출 |

익명 사용자는 아무것도 볼 수 없습니다. 가입은 막혀 있습니다.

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
2. 배포 플랫폼을 웹훅 토큰과 함께 띄웁니다: 저장소 루트에서 `JENKINS_WEBHOOK_TOKEN=<.env의 PLATFORM_WEBHOOK_TOKEN> ./gradlew :deployment:bootRun`
3. 플랫폼과 같은 방식으로 Job을 실행합니다. 끝나면 플랫폼 로그에 `Jenkins 파이프라인 완료 requestId=local-1 ... result=SUCCESS`가 남습니다.

   ```sh
   curl -u gscode-platform:<API 토큰> -X POST http://localhost:8090/job/gscode-pipeline/buildWithParameters \
     --data-urlencode REQUEST_ID=local-1 --data-urlencode PROJECT_ID=1 \
     --data-urlencode REPO_URL=https://lab.ssafy.com/group/app.git --data-urlencode GIT_REF=main
   ```

4. 실패 알림은 `--data-urlencode FAIL_AT_STAGE=Build`를 더해 확인합니다(`result=FAILURE`).
5. 끝나면 `docker compose down -v`로 컨테이너와 볼륨을 지웁니다.

## 플러그인 버전 올리기

`plugins.txt`의 버전을 지우고 이미지를 빌드한 뒤, 설치된 버전을 확인해 다시 고정합니다. Jenkins 이미지 태그(`Dockerfile`의 `FROM`)를 올릴 때도 같이 확인합니다.

```sh
docker run --rm --entrypoint sh gscode-jenkins:local -c \
  'cd /usr/share/jenkins/ref/plugins && for p in *.jpi; do unzip -p $p META-INF/MANIFEST.MF | grep -E "^(Short-Name|Plugin-Version)"; done'
```
