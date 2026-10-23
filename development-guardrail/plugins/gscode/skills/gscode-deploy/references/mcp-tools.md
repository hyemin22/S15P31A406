# GSCode 배포 플랫폼 MCP 계약 (배포 스킬이 쓰는 도구)

배포 플랫폼 백엔드의 `@McpApi` 도구 가운데 `gscode-deploy`가 쓰는 것만 적는다. 기준은 저장소 `develop`의 배포 플랫폼 코드와 API 명세(2026-10-23)다. 도구 이름 앞의 접두사(서버 이름)는 클라이언트마다 다르므로 이름 끝부분으로 찾는다.

입력은 경로 변수·쿼리·요청 본문 필드를 펼친 것이고, 모르는 입력은 거절된다. 응답 본문의 값은 `data` 안에 있다.

## 1. 쓰는 도구

| 도구 | API | 입력 | 쓰는 응답 값 | 상태 변경 |
| --- | --- | --- | --- | --- |
| `get_my_dashboard` | PROJ-08 | 없음 | `projects[]`: `projectId`, `name`, `status`, `stage`, `repoUrl`(GitLab 경로), `devDeployed`, `devServiceUrl`, `serviceUrl`, `latestPublishRequest`(`publishRequestId`, `status`) | 아니요 |
| `get_project` | PROJ-02 | `projectId` | `name`, `type`, `status`, `repoUrl`, `repoCloneUrl`, `devServiceUrl`, `serviceUrl`, `developImageName`, `deployImageName`, `dataSources[]`(`dataSourceId`, `displayName`) | 아니요 |
| `request_dev_deploy` | DEP-01 | `projectId`, `gitRef`(브랜치 이름 또는 커밋 SHA, 255자 이하) | `deploymentId`, `status`(`QUEUED`) | **예** (동의 뒤) |
| `get_pipeline_status` | DEP-06 | `deploymentId` | `status`, `failedStage`, `stages[]`(`name`, `status`, `durationMs`), `commitSha`, `buildNumber` | 아니요 |
| `list_data_sources` | DS-01 | 없음 | `dataSourceId`, `displayName`, `key`(테이블·버킷 이름), `description`, `permissions` | 아니요 |
| `request_release_deploy` | DEP-02 | `projectId`, `imageName`(= `get_project`의 `developImageName`), `changeLog`(필수, 2000자 이하), `dataSourceIds`(배열, 비워도 됨) | `publishRequestId`, `status`(`PENDING`) | **예** (동의 뒤) |
| `get_publish_request` | DEP-14 | `publishRequestId` | `status`, `changeLog`, `dataSources`, `reviewer`, `reviewerComment`, `serviceUrl`, `devServiceUrl` | 아니요 |
| `cancel_publish_request` | DEP-05 | `publishRequestId` | 취소된 요청 | **예** (동의 뒤) |

### 상태 값

| 값 | 뜻 |
| --- | --- |
| 배포 `status` | `QUEUED`(대기), `IN_PROGRESS`(진행 중), `SUCCEEDED`, `FAILED`, `CANCELED` |
| 단계 `status` | `SUCCESS`, `FAILURE`, `ABORTED`(중단), `NOT_RUN`(실행 안 됨), `IN_PROGRESS` |
| 단계 이름 | `Verify`, `Build`, `Test`, `Push Image`, `Deploy Dev` (이 순서) |
| 공개 요청 `status` | `PENDING`(심사 중), `APPROVED`, `CHANGE_REQUIRED`(보완 요청), `REJECTED`(반려), `CANCELED` |
| 앱 `type` | `STATIC_WEBSITE` ↔ `gscode.yaml`의 `frontend`, `FE_BE`·`FE_BE_DB` ↔ `fullstack`. `FE_ONLY`는 표준 배포 절차가 지원하지 않는다 |
| 앱 `status` | `DEVELOPING`, `OPERATING`, `STOPPED`, `ARCHIVED`, `DISPOSED` |

- 단계별 결과는 파이프라인이 끝난 뒤에 채워진다. 진행 중에는 `stages`가 비어 있을 수 있다.
- `SUCCEEDED`이고 `Deploy Dev`가 `SUCCESS`일 때만 확인용 주소에 반영된 것이다. `Deploy Dev`가 `NOT_RUN`인 성공은 빌드만 된 것이다.
- 배포 기록은 플랫폼 DB가 아니라 빌드 기록에 있으므로, 배포 ID를 잃으면 다시 찾을 도구가 없다. 대화 안에서 보존한다.

## 2. 아직 없는 도구

API 명세에는 있지만 지금 플랫폼에 구현되지 않은 도구다. **세션에 도구가 실제로 있을 때만** 쓰고, 없으면 부르지 않는다.

| 도구 | API | 생기면 쓰는 곳 |
| --- | --- | --- |
| `get_failure_reason` | DEP-09 | 실패 사유와 고칠 방법 (SKILL.md 4.1) |
| `get_build_logs` | DEP-10 | 빌드 전체 로그 (SKILL.md 4.1) |
| `get_check_results` | DEP-08 | 검사별 결과 |
| `list_my_deployments` | DEP-03 | 배포 ID를 잃었을 때 최근 배포 찾기 |
| `get_rules`, `get_rule` | RULE-01·02 | 규칙 ID의 내용 확인 |

## 3. 응답 모양

| 경우 | 모양 |
| --- | --- |
| 성공 | `structuredContent.data` |
| 입력 스키마 오류(모르는 입력, 필수 누락) | `isError: true`, 글자만(`input validation failed`). 요청을 잘못 만든 것이다. 아무것도 바뀌지 않았다 |
| 업무 검증 오류 | `isError: true`, `structuredContent.error = {code: "ERR-COMMON-01", message, fields: [{field, reason}]}` |
| 서비스 오류 | `structuredContent.error = {code, message}` (4절) |
| 전달 실패 | 글자 `플랫폼 API를 부르지 못했습니다. 잠시 후 다시 시도해 주세요.` — **접수 여부를 알 수 없다** |
| 호출 한도 | HTTP 429, 연결당 분당 30회 |
| 인증 없음 | HTTP 401. 브라우저 동의로 다시 연결해야 한다 |

## 4. 오류 처리

| 코드 | 뜻 | 처리 |
| --- | --- | --- |
| `ERR-COMMON-01` | 입력 값 검증 실패 | `fields`를 보고 고칠 수 있는 것(`changeLog` 길이 등)만 고쳐 한 번 다시 보낸다. 아니면 멈춘다 |
| `ERR-COMMON-02` | 로그인 필요 | SKILL.md 6절대로 다시 연결 안내 |
| `ERR-COMMON-03` | 권한 없음(담당자가 아님) | 멈춘다. 앱 담당자에게 요청하라고 알린다 |
| `ERR-COMMON-07` | 외부 시스템(GitLab·Jenkins) 실패 | 접수되지 않았다. 잠시 뒤 다시 할지 묻는다 |
| `ERR-PROJ-01` | 앱 없음 | 멈춘다. 2절의 앱 찾기를 다시 한다 |
| `ERR-PROJ-05` | 데이터 번호 없음 | 목록을 다시 읽어 그 데이터를 빼고 다시 동의를 받는다 |
| `ERR-REPO-03` | 저장소가 연결되지 않음 | 멈춘다. 포털에서 저장소를 확인하라고 알린다 |
| `ERR-DEP-01` | 배포·공개 요청 ID 없음 | 보존한 ID가 틀렸다. 지어내지 않고, 다시 배포하거나 포털에서 확인하라고 알린다 |
| `ERR-DEP-02` | 브랜치·커밋이 원격에 없음 | push가 끝났는지 확인한다. push하지 않았으면 3.3의 동의부터 다시 |
| `ERR-DEP-03` | 이미 심사 중인 공개 요청이 있음 | 새로 요청하지 않고 기존 요청 상태를 알려 준다 |
| `ERR-DEP-05` | 이미 끝난 공개 요청이라 취소할 수 없음 | 상태를 다시 읽어 알려 준다 |
| `ERR-DEP-08` | 공개 심사 중이라 확인용 배포를 할 수 없음 | 심사 취소 여부를 묻는다(`cancel_review`) |
| `ERR-DEP-09` | 확인용 주소의 버전이 바뀜 | `get_project`를 다시 읽고 바뀐 버전으로 다시 동의를 받는다 |
| `ERR-DEP-10` | 이미 공개된 버전 | 고친 뒤 확인용 배포부터 하자고 안내한다 |

- 사용자에게 오류 코드, 필드 이름, 검증 방식을 말하지 않는다. 행동할 수 있는 한두 줄로만 알린다.
- 상태를 바꾸는 도구의 전달 실패는 같은 요청을 바로 다시 보내지 않는다. 배포 요청이면 사용자에게 알리고 원하면 한 번만 다시 요청한다(배포는 같은 커밋을 두 번 해도 결과가 같다). 공개 요청이면 `get_my_dashboard`의 `latestPublishRequest`로 접수됐는지 먼저 확인한다.
