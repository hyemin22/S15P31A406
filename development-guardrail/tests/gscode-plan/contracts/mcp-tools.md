# GSCode 배포 플랫폼 MCP 계약 (실제 구현 기준)

> **상태: 확인됨** — 팀 저장소 `S15P31A406` `develop` `cd0ae80` 코드와 로컬 실행(`local` 프로필)으로 확인 (2026-10-22).
> 출처: `deployment/backend/src/main/kotlin/kr/co/gscode/deployment/` (아래 `BE/`), `docs/wiki/02-architecture/api-spec.md`, ADR 0018·0019·0020.
> 이전 임시 계약(`search_similar_apps`, `search_data_sources`, `get_rules`, `get_project_creation_status`, `visibility`·`plan`·`idempotency_key` 입력)은 **폐기**했다. 실제 플랫폼에 없다.

## 1. 연결

| 항목 | 내용 | 출처 |
| --- | --- | --- |
| 전송 | MCP Streamable HTTP, stateless, `POST /mcp` (GET은 405) | `application.yaml:16-23`, `McpResourceProperties.kt:44` |
| 서버 이름 | `gscode` | `application.yaml` |
| 인증 | OAuth 2.1 브라우저 동의(PKCE, 동적 클라이언트 등록), `Authorization: Bearer <JWT>`, scope `mcp`. 토큰 없으면 401 + `WWW-Authenticate: Bearer resource_metadata=...` | `SecurityConfiguration.kt:56-64,126-128`, ADR 0020 |
| 로컬(`local` 프로필) | 인증 없음, 사용자는 `X-Member-Id` 헤더(시드 1번 = DEVELOPER) | `SecurityConfiguration.kt:91-104`, `local-seed.sql` |
| 호출 한도 | 연결당 분당 30회, 넘으면 HTTP 429 + JSON-RPC `-32000` | `McpRateLimitFilter.kt` |
| 주소 | 운영 기본값 `https://gscode.co.kr/mcp`(확정 전), 로컬 `http://localhost:8080/mcp`. **별도 개발·테스트 서버 없음** | 플러그인 `plugin.json`, `api-spec.md:8-12` |

도구는 컨트롤러의 `@McpApi(name=...)`에서 만들어진다. 입력은 경로 변수·쿼리·요청 본문 필드를 펼친 것이고 `additionalProperties: false`라 **모르는 입력은 거절**된다(`McpToolRegistry.kt`).

## 2. 도구 (17개)

| 도구 | 하는 일 | 조회 전용 | gscode-plan 사용 |
| --- | --- | --- | --- |
| `list_projects` | 앱 목록·검색 (`keyword`, `category`, `status[]`, `sort`, `page`, `size`) | 예 | 유사 앱 확인 |
| `list_data_sources` | 데이터 소스 전체 목록 (입력 없음) | 예 | 자료 후보 확인 |
| `list_templates` | 사용 가능한 템플릿 (`frontend`=조회 화면용, `fullstack`=입력·저장 업무 앱) | 예 | 템플릿 번호 |
| `check_project_name` | **영문 주소(domain)** 사용 가능 여부 | 예 | 생성 전 주소 확인 |
| `create_project` | 프로젝트 등록 + GitLab 저장소 생성 + 요청자 초대 | 아니요 | 생성 승인 후 |
| `get_project` | 프로젝트 상세(상태, 저장소·클론 주소, 서비스 주소) | 예 | 생성 확인 |
| `get_my_dashboard` | 내 프로젝트 현황 | 예 | — |
| `update_project`, `transfer_project`, `delete_project` | 수정·이관·삭제 (이관·삭제는 되돌릴 수 없음) | 아니요 | 쓰지 않음 |
| `create_repository`, `list_branches` | 저장소 다시 만들기, 브랜치 목록 | 아니요/예 | 쓰지 않음 |
| `request_dev_deploy`, `request_release_deploy`, `get_pipeline_status`, `get_publish_request`, `cancel_publish_request` | 배포 | 혼합 | 쓰지 않음(배포 스킬 몫) |

설계 문서에만 있고 **구현되지 않은** 이름: `search_similar_projects`, `search_data_catalog`, `get_clone_info`, 정책 조회(`get_rules` 류). 회사 개발 규칙을 조회하는 도구는 없다.

## 3. `create_project` (PROJ-04, `POST /api/v1/projects`)

요청 (`BE/project/dto/CreateProjectRequest.kt`):

| 필드 | 형식 | 필수 | 규칙 |
| --- | --- | --- | --- |
| `name` | string | 예 | 화면 이름, 한국어 가능, 100자 이하, 사용 중인 앱과 이름이 겹치면 안 됨(회사 전체) |
| `domain` | string | 예 | 영문 주소 `^[a-z][a-z0-9-]{1,28}[a-z0-9]$`, `www·api·auth·admin·mcp·dev` 불가, 사용 중이면 안 됨 → 서비스 주소 `https://<domain>.gscode.co.kr` |
| `type` | enum | 예 | `STATIC_WEBSITE`·`FE_ONLY`·`FE_BE`·`FE_BE_DB`. 도구 설명: frontend 템플릿이면 `STATIC_WEBSITE`, fullstack이면 `FE_BE` |
| `category` | enum | 예 | `DASHBOARD`·`ETC` |
| `templateId` | integer | 예 | `list_templates`의 ACTIVE 템플릿 |
| `description` | string | 아니요 | 2000자 이하 |
| `dataSourceIds` | integer[] | 아니요 | 존재하는 데이터 소스 |

- **없는 필드**: 공개 범위(`visibility`), 기획서 본문(`plan`), 멱등 키. 보내면 스키마 오류.
- **공개 범위**: 따로 두지 않음. 운영 중인 앱은 로그인한 사내 사용자 모두가 쓴다(`feature-spec.md:193`, `App.kt:105`).
- **동기 처리**: 성공하면 HTTP 201과 완성된 프로젝트(`status: DEVELOPING`, `repoUrl`, `repoWebUrl`, `repoCloneUrl`, `serviceUrl`, `devServiceUrl`)를 돌려준다. 이때 이미 GitLab 저장소 생성(템플릿 fork), 기본 브랜치 보호, **요청자 회사 메일로 Developer 초대**가 끝나 있다(`RepositoryProvisioner.kt:22,46`). CREATING/READY 같은 생성 상태와 상태 조회 도구는 없다. 다시 볼 때는 `get_project`.
- **실패 시 되돌림**: GitLab 단계가 실패하면 전체가 롤백되고 `ERR-COMMON-07`(502).
- **한도**: 소유자당 폐기되지 않은 프로젝트 5개(`ERR-PROJ-06`).
- 저장소 경로는 서버가 `<domain>-<yyyyMMddHHmmss>`로 만든다. 클라이언트가 정하지 않는다.

## 4. 오류

| 단계 | 모양 |
| --- | --- |
| MCP 입력 스키마(모르는 입력, 필수 누락) | `isError: true`, 글자만(`Tool (create_project) input validation failed: ...`), `structuredContent` 없음 |
| 업무 검증(Bean Validation) | HTTP 400, `isError: true`, 글자 `ERR-COMMON-01 잘못된 요청입니다.`, `structuredContent.error = {code, message, fields: [{field, reason}]}` |
| 서비스 오류 | `error = {code, message}`: `ERR-PROJ-02` 이름 중복(409), `ERR-PROJ-03` 템플릿 없음(404), `ERR-PROJ-04` 주소 중복(409), `ERR-PROJ-05` 데이터 소스 없음(404), `ERR-PROJ-06` 5개 한도(409), `ERR-COMMON-02/03` 인증·권한, `ERR-COMMON-07` GitLab 실패(502) |
| 전달 실패 | 글자 `플랫폼 API를 부르지 못했습니다. 잠시 후 다시 시도해 주세요.` — 접수 여부를 알 수 없음 |

`fields[].reason`은 한국어 문장이다(예: `100자 이하로 입력해야 합니다.`, `필수 값입니다.`). 제약 이름·허용값·최대 길이 같은 별도 힌트는 없다.

## 5. `check_project_name` (PROJ-03)

입력 `domain`. 언제나 성공 응답: `{domain, available, reason, serviceUrl, devServiceUrl}`, `reason`은 `INVALID_FORMAT`·`RESERVED`·`DUPLICATED`·`null`. 화면 이름(`name`)이 아니라 영문 주소를 확인한다.

## 6. 로컬에서 확인한 것 (2026-10-22)

`./gradlew :deployment:bootRun`(`local` 프로필, GitLab 토큰 없음)으로 띄워 MCP로 직접 호출했다.
- `tools/list` 17개, `create_project` 필수 = `name, domain, type, category, templateId`.
- `list_templates` → frontend(1), fullstack(2). `list_data_sources` → 예시 2개. `list_projects` → 0건.
- `check_project_name`: `sales-dashboard` 사용 가능, `영업` INVALID_FORMAT, `dev` RESERVED.
- `create_project` 거절만 확인(생성 없음): `visibility` → 스키마 오류, `domain` 누락 → 스키마 오류, 이름 101자·도메인 형식 → `ERR-COMMON-01` + `fields`, 없는 템플릿 → `ERR-PROJ-03`.
- 정상 입력의 `create_project`는 부르지 않았다. 로컬이라도 GitLab 토큰이 있으면 **실제 lab.ssafy.com에 저장소를 만들고 초대 메일을 보낸다**.

## 7. 남은 확인 사항 (OPEN)

1. 운영·개발 MCP 주소 확정(현재 운영 기본값만 있고 개발 서버 없음).
2. `search_similar_projects`·`search_data_catalog`·`get_clone_info` 구현 여부(지금은 `list_projects`, `list_data_sources`, `get_project`로 대신).
3. 데이터 소스 권한: `create_project`의 `dataSourceIds`로 연결하면 곧 사용 허가인지, 승인 절차가 따로 있는지. 스킬은 지금 이 값을 보내지 않고 PLAN에 후보만 적는다.
4. 회사 개발 규칙 조회 도구 계획. → API 명세 RULE-01(`get_rules`)·RULE-02(`get_rule`)와 규칙 파일(`development-guardrail/policies/`)은 S15P31A406-170에서 정했고, 구현은 S15P31A406-169에서 한다. 구현되기 전까지 스킬은 이 도구를 부르지 않는다.
5. `api-spec.md:189`의 예약어 설명(`-dev`로 끝남)과 코드(`dev` 단어 하나만 예약)의 차이.
6. 생성 응답을 받지 못했을 때 접수 여부를 확인하는 공식 방법(지금은 `list_projects`로 주소를 찾아 확인).
