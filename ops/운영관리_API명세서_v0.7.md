# 운영 관리 API 명세서 v0.7

> 2026-10-30 현재 Lifecycle 계약은 [ADR 0039](../docs/wiki/02-architecture/adr/0039-stop-backup-restore-delete.md)입니다. 중단 시 백업·DB 삭제, OPS-07로 같은 버전 복구, LC-03으로 전용 리소스를 영구 삭제합니다. LC-04는 이전 비활성 앱 호환용입니다.

2026-10-20 · [운영 관리 기능 명세서 v0.7](운영관리_기능명세서_v0.7.md) 기준

운영 관리 기능 명세서 v0.7을 구현하는 API 16개와 알림 API 5개, 다른 시스템이 부르는 내부 API 1개입니다. 팀 API 명세의 OPS·LC ID와 **경로를 그대로 이어쓰고**(앱 식별자는 `projectId` = `app.app_id`), 새 API는 뒤 번호를 붙여 팀 백엔드 API 규칙대로 `/admin/services/...` 아래에 두었습니다.

v0.6에서 바뀐 점: 경로·식별자를 팀 API 명세(`/services`·`projectId`)로 통일, 앱 타입(`type`) 필드·필터 추가, 정적 앱의 리소스·5xx는 "해당 없음", 접속 데이터 출처를 PostgreSQL 접속 기록 테이블로(10/23, 처음엔 ClickHouse), 실패 단계 값 변경, 배포 플랫폼의 런타임 제어 API 추가, v0.6 "맞출 점" 중 기능 명세서에 반영된 6개 정리.

같은 날 팀 ERD(10/19~20)와 ADR 0010·0011을 다시 대조해 바꾼 점(기능 명세 변경 요약 19~25): 접속 집계 테이블을 없애고 `lifecycleHalted`를 수집 공백일 기준으로, 배포 플랫폼 날짜별 배포 조회 삭제, 반려는 APR-05와 같은 처리의 내부 경로로(반려를 없애면서 심사 취소 내부 경로로 바꿈, S15P31A406-289), 공개 승인(APR-03)도 거부 규칙에 추가, `lastDeployedAt`은 Jenkins 기록 기준.

> **용어(10/29)**: 화면·알림·이 문서 본문에서 `STOPPED`는 **중단**(서버 다운), `DISPOSED`는 **비활성**(백업 뒤 데이터 삭제, 그 작업은 비활성화), 파생 상태 `INACTIVE`는 **미접속**이라고 부릅니다. API·DB 값은 그대로이고, 「팀 문서와 맞출 점」의 지난 기록은 당시 용어(중지·폐기·비활성)를 씁니다(S15P31A406-364·370).

## 공통 규칙

| 항목 | 규칙 |
| --- | --- |
| 기본 경로 | `/api/v1`. 팀 백엔드 API 규칙대로 앱 단위 API는 `/api/v1/services/{projectId}/...`, 관리 화면 전용 조회와 관리 작업은 `/api/v1/admin/services/...`. 같은 경로라도 메서드마다 권한이 다르므로 권한은 아래 목록의 권한 칸을 따름 |
| 인증 | SSO 후 발급된 플랫폼 JWT(ADR 0008) 또는 개인 액세스 토큰을 `Authorization: Bearer`로 전달. MCP 도구는 개인 액세스 토큰 |
| 권한 표기 | 관리자(`ADMIN`) · 승인자(`REVIEWER`) · 담당자(그 앱의 `owner_id`. 팀 명세의 `소유자`) |
| 관리자 전용 | 운영 관리 화면과 `/api/v1/admin` 아래 API는 관리자만 씀(S15P31A406-262). 보안 설정이 토큰 역할 `ADMIN`이 아니면 서비스보다 먼저 403 `ERR-COMMON-03`(토큰이 없으면 401 `ERR-COMMON-02`)으로 막고, 서비스가 DB의 현재 역할을 한 번 더 확인함. 현업자도 부르는 `/api/v1/services/...`(헬스·오류·연장 등), `/api/v1/notifications/...`, `/internal/...`은 아래 권한 칸대로 서비스가 확인함. 다만 `/api` 아래 모든 API는 보안 설정이 토큰부터 확인해, 토큰이 없거나 검증되지 않으면 요청 파라미터를 읽기 전에 401 `ERR-COMMON-02`로 거절함(잘못된 파라미터도 400이 아니라 401, S15P31A406-576). 공개키가 없는 로컬 모드(`OPS_LOCAL_AUTH`, `X-Member-Id` 헤더)는 예외 |
| 성공 응답 | 단건 `{ "data": {…} }`, 페이징 목록 `{ "data": […], "page": 1, "totalCount": 42 }`(`page`는 1부터, `size` 기본 20 · 최대 100) |
| 오류 응답 | `{ "error": { "code", "message", "traceId", "fields"? } }`. `fields`는 검증 실패에만 |
| 글자 값 검사 | 쿼리·경로·JSON 본문에 NUL(`%00`, `\u0000`)이 있거나 퍼센트 인코딩이 UTF-8로 풀리지 않으면 API에 닿기 전에 400 `ERR-COMMON-01`. `fields[0].field`는 쿼리 파라미터 이름, `path`, `body` 중 하나. 토큰이 없으면 401이 먼저(S15P31A406-577, 배포 플랫폼과 같은 규칙) |
| 필드 | camelCase. ID는 숫자 `{자원}Id`. 일시는 ISO 8601 + `+09:00`, 날짜만은 `2026-10-19`(KST). 값이 없으면 생략하지 않고 `null` |
| 비동기 작업 | 중단·재시작·백업 복구는 `*_STARTED`를 기록하고 곧바로 202. 진행·결과는 OPS-10 상세의 `currentOperation`·`lastOperation`으로 확인 |
| 다른 작업 진행 중 | 같은 앱에 작업이 진행 중이면 모든 쓰기 API가 409 `ERR-SVC-01` |
| 공개 승인 반영 중 | 공개 요청이 `PROMOTING`이면 중단·재시작·삭제·백업 복구 시작 API가 409 `ERR-SVC-01`(S15P31A406-526) |

**202 응답 본문** (OPS-06, OPS-07, LC-04 공통)

```json
{ "data": { "projectId": 12, "operation": "STOP", "status": "IN_PROGRESS", "eventId": 341, "startedAt": "2026-10-19T14:02:11+09:00" } }
```

### 열거형

| 이름 | 값 | 뜻 |
| --- | --- | --- |
| `AppStatus` | `DEVELOPING` `OPERATING` `STOPPED` `ARCHIVED` `DISPOSED` | 저장 상태(0.1). `ARCHIVED`는 지난 기록에만 있고 새로 쓰지 않음(기능 명세 변경 요약 38). 중단과 같이 다룸: `lifecycle.stage`는 `STOPPED`, OPS-01 `status=STOPPED`와 LC-01 `stage=STOPPED`는 `ARCHIVED`도 줌, 화면 이름도 「중단」(S15P31A406-350) |
| `AppType` | `STATIC_WEBSITE` `FE_ONLY` `FE_BE` `FE_BE_DB` | 앱 타입(팀 ERD `app.type`, 0.1.1) |
| `Env` | `DEV` `PROD` | 환경 |
| `Health` | `STARTING` `HEALTHY` `UNHEALTHY` `UNKNOWN` `NOT_APPLICABLE` | 기동 중 · 정상 · 장애 · 확인 불가 · 해당 없음(배포 없음, `STOPPED` 이후, 헬스체크를 하지 않는 정적 앱) |
| `Operation` | `STOP` `RESTART` `RESTORE` `DISPOSE` | 비동기 작업 종류. `RESTORE`는 비활성 앱의 백업 복구(LC-04). `ARCHIVE`는 지난 기록에만 있음 |
| `OperationStatus` | `IN_PROGRESS` `SUCCEEDED` `FAILED` | 작업 결과 |
| `Stage` | `ACTIVE` `INACTIVE` `STOPPED` `DISPOSED` | 정리 단계. `ACTIVE`·`INACTIVE`는 가동 상태에서 계산 |
| `BackupTarget` | `NONE` `APP_DB` (이전 호환: `SHARED_DB_TABLES` `POD_DB`) | 신규 앱 DB 전체 백업. 공개 전에는 테스트 DB를 보존하며, 공유 테이블 값은 이전 백업 복구용입니다. |
| `EventType` | 기능 명세 0.3의 `lifecycle_event.event_type` 값 그대로 | 처리 이력 |
| `Action` | `STOP` `RESTART` `RESTORE` `DELETE` `EXTEND` `CHANGE_OWNER` | 요청한 사람이 지금 할 수 있는 동작. `RESTORE`는 복구할 수 있는 비활성 앱이고 백업 삭제일 전일 때만 |

## API 목록

| ID | 이름 | Method | URL | 권한 | 기능 명세 | 비고 |
| --- | --- | --- | --- | --- | --- | --- |
| OPS-09 | 운영 현황 요약 | GET | `/api/v1/admin/services/summary` | 관리자 | 9.1.1 | 신규 |
| OPS-01 | 앱 목록 | GET | `/api/v1/admin/services?status=&type=&reviewing=&inactive=&health=&ownerId=&department=&keyword=&sort=&page=&size=` | 관리자 | 9.1.2 | 필터 확장 |
| OPS-10 | 앱 상세 | GET | `/api/v1/admin/services/{projectId}` | 관리자 | 9.1.3 | 신규 |
| OPS-11 | 처리 이력 | GET | `/api/v1/admin/services/{projectId}/events?page=&size=` | 관리자 | 9.1.3 | 신규 |
| OPS-02 | 헬스 조회 | GET | `/api/v1/services/{projectId}/health` | 관리자, 승인자, 담당자 | 9.1.4 | MCP `get_service_health` |
| OPS-03 | 성능 지표 | GET | `/api/v1/services/{projectId}/metrics?env=&range=` | 관리자, 승인자 | 9.1.6 | 백엔드가 있는 앱만 |
| OPS-04 | 오류 | GET | `/api/v1/services/{projectId}/errors?env=&range=` | 관리자, 승인자, 담당자 | 9.1.7 | MCP는 배포 플랫폼 `get_app_logs`(LOG-01)가 대신함 |
| OPS-05 | 활용도 | GET | `/api/v1/services/{projectId}/usage?env=&range=` | 관리자, 승인자 | 9.2.2 | 접속 기록 테이블(PostgreSQL) |
| OPS-12 | 담당 현업자 변경 | PATCH | `/api/v1/admin/services/{projectId}/owner` | 관리자 | 9.1.8 | 신규. 내부에서 PROJ-06 호출 |
| OPS-13 | 회원 검색 | GET | `/api/v1/admin/members?keyword=` | 관리자 | 9.1.8 | 신규. OPS-12 화면의 후보 검색(USER-02 대신) |
| OPS-06 | 수동 중단 | POST | `/api/v1/services/{projectId}/stop` | 관리자 | 9.3.11 | 202 |
| INT-14 | 담당자 운영 중지(내부) | POST | `/internal/v1/apps/{projectId}/stop` | 배포 플랫폼 내부 호출 | 9.3.11 | 신규(S15P31A406-240). 배포 플랫폼 PROJ-16이 부름. 202 |
| OPS-07 | 중단에서 복구 | POST | `/api/v1/services/{projectId}/restart` | 관리자 | 9.3.10 | DB 복원 → 동일 이미지 기동 → 성공 커밋 후 중단 백업 삭제. 삭제 예정일 당일부터 거절 |
| OPS-20 | 재시작 전 점검 조회 | GET | `/api/v1/admin/services/{projectId}/restart-check` | 관리자 | 9.3.10 | 신규(S15P31A406-399). 복구 버튼을 켜고 끔 |
| OPS-21 | 실패한 release 정리 | POST | `/api/v1/admin/services/{projectId}/dev-release/revert` | 관리자 | 9.3.10 | 신규(S15P31A406-399). 200, 작업 기록 없음 |
| LC-03 | 앱 영구 삭제 | DELETE | `/api/v1/admin/services/{projectId}` | 관리자 | 9.3.9 | `{reason}` 필수, 중단 앱(이전 보관 포함)만. 202 DISPOSE. 복구 불가 |
| LC-04 | 백업 복구 | POST | `/api/v1/admin/services/{projectId}/restore` | 관리자 | 9.3.12 | 202. 지난 판의 보관 복구를 비활성 앱 백업 복구로 바꿈(S15P31A406-373) |
| LC-01 | 정리 현황 | GET | `/api/v1/admin/services/lifecycle?stage=&page=&size=` | 관리자 | 9.3.13 | 단계(`stage`)별 조회 |
| LC-02 | 사용 기간 연장 | POST | `/api/v1/services/{projectId}/extend` | 담당자, 관리자 | 9.3.4 | 200 |
| LC-05 | 연장 화면 조회 | GET | `/api/v1/services/{projectId}/extension` | 담당자, 관리자 | 9.3.4 | 신규. 연장 화면용 |
| NOTI-01 | 내 알림 목록 | GET | `/api/v1/notifications?unreadOnly=&page=&size=` | 로그인 | 9.4.1 | 팀 명세 그대로. 운영 관리·배포 포털 헤더용 |
| NOTI-02 | 알림 읽음 처리 | PATCH | `/api/v1/notifications/{notificationId}/read` | 로그인(자기 알림) | 9.4.1 | 팀 명세 그대로 |
| NOTI-03 | 알림 전체 읽음 | PATCH | `/api/v1/notifications/read-all` | 로그인 | 9.4.1 | 팀 명세 그대로 |
| NOTI-04 | 테스트 알림 발송 | POST | `/api/v1/admin/notifications/test` | 관리자 | 9.4.1 | 신규. 채널 연동 확인용(화면은 없앰, API만) |
| NOTI-05 | 관리자 알림 발송 | POST | `/api/v1/admin/notifications` | 관리자 | 9.4.1 | 신규(S15P31A406-497). 운영 관리 「알림 보내기」 |
| OPS-14 | 지금 개발 규칙 | GET | `/api/v1/admin/rules` | 관리자 | 9.5 | 신규(S15P31A406-263). 조회 전용(S15P31A406-437) |

- **이번 범위에서 구현하지 않는 API**: OPS-08(리소스 한도, #121)과 AUDIT-01(감사 로그, #120)은 요구사항 목록에 선택 기능으로 남아 있지만 이번 범위에서 구현하지 않습니다. 호출하면 501 `ERR-COMMON-06`.
- **경로 충돌 없음**: `summary`, `lifecycle`은 문자열이고 `{projectId}`는 숫자만 받습니다.
- **API가 아닌 기능**: 헬스체크(30초)와 정리 배치(00:30: 접속 반영 → 알림·자동 중단·비활성화 예고·비활성화·최종 정리)는 리더가 실행하는 내부 작업이라 API가 없습니다. 비활성화·최종 정리는 수동 API도 없습니다.
- LC-03은 관리자 영구 삭제 API입니다. LC-04는 이전 비활성 앱 호환용이며 신규 중단 복구는 OPS-07을 사용합니다.

## 관측 API

앱이 없으면 모두 404 `ERR-PROJ-01`입니다. 401·403·500은 모든 API에 해당해 따로 적지 않습니다.

### OPS-09 운영 현황 요약

`GET /api/v1/admin/services/summary` · 카드 5개의 앱 개수와 자동 정리 멈춤 여부. 30초마다 호출합니다.

```json
{ "data": {
  "total": 42,
  "running": { "count": 30, "reviewing": 3 },
  "unhealthy": { "count": 2, "unknown": 1 },
  "inactive": 5,
  "stopped": { "count": 7, "stopped": 4, "archived": 3 },
  "lifecycleHalted": { "halted": true, "gapDates": ["2026-10-17", "2026-10-18"] },
  "checkedAt": "2026-10-19T14:02:00+09:00"
} }
```

- `total` = `DISPOSED` 제외 = `running.count` + `inactive` + `stopped.count`. `unhealthy.count`는 가동·미접속 앱 중 앱 단위 헬스가 `UNHEALTHY`인 앱 수, `unhealthy.unknown`은 `UNKNOWN`인 앱 수(`STARTING`·`NOT_APPLICABLE` 제외).
- `lifecycleHalted.halted=true`는 수집 점검 실패·5분 초과 점검 공백 또는 미초기화 때문에 중단 예고·자동 중단을 보류한다는 뜻입니다. `gapDates`는 실제 수집 불확실일이며 접속 0건인 날이 아닙니다. 최초 점검 이전 날짜는 제외합니다. 점검 증거가 전혀 없으면 오늘을 반환합니다. 정상은 false·빈 배열, 상태 조회 실패는 halted/gapDates=null(요약 200)입니다. 화면도 보류·확인 불가를 표시합니다(ADR 0051).

### OPS-01 앱 목록

`GET /api/v1/admin/services`

| 쿼리 | 값 | 기본 |
| --- | --- | --- |
| `status` | `AppStatus`, 쉼표로 여러 개 | `DISPOSED` 제외 전부 |
| `type` | `AppType`, 쉼표로 여러 개. `FE_BE_DB`는 앱 데이터를 저장하는 앱(`usesAppDatabase`), `FE_BE`는 그렇지 않은 `FE_BE` 앱 | 전부 |
| `reviewing` | `true`면 심사 중만 | — |
| `inactive` | `true`면 미접속만, `false`면 미접속 제외(가동 카드) | — |
| `health` | 앱 단위 `Health` | — |
| `ownerId` | 담당자 `memberId` | — |
| `department` | 담당 회원에 저장된 부서 이름과 일치하는 앱 | — |
| `keyword` | 앱 이름이나 담당자 이름·사번 부분 일치(대소문자 무시) | — |
| `sort` | `lastAccessedAt`(오래된 순, 없으면 맨 앞) 또는 `name`. CPU·메모리 정렬 없음 | `lastAccessedAt` |
| `page`, `size` | 1부터, 1~100 | 1, 20 |

```json
{ "data": [ {
  "projectId": 12, "name": "데이터 API", "type": "FE_BE", "status": "OPERATING", "reviewing": false,
  "inactive": { "detectedOn": "2026-10-12", "notifiedOn": "2026-10-13", "respondUntil": "2026-10-20", "daysLeft": 1 },
  "currentOperation": null,
  "appHealth": "UNHEALTHY",
  "environments": [
    { "env": "PROD", "health": "UNHEALTHY", "cpuPercent": 91, "memoryPercent": 77 },
    { "env": "DEV", "health": "HEALTHY", "cpuPercent": null, "memoryPercent": null }
  ],
  "lastAccessedAt": "2026-09-11T17:42:10+09:00",
  "owner": { "memberId": 7, "name": "박민수", "employeeNo": "TEST-001", "department": "Synthetic Department", "retired": false },
  "usesAppDatabase": true
} ], "page": 1, "totalCount": 42 }
```

- `usesAppDatabase`는 앱 데이터를 저장하는 앱인지입니다. 지난 `FE_BE_DB` 앱이거나, 앱 전용 DB·테이블 데이터 소스(공용 RDBMS의 `PRIVATE_APP_TABLE` 권한)가 있는 `FE_BE` 앱이면 `true`입니다. 앱 DB를 쓰는 앱도 `type`은 `FE_BE`입니다(ADR 0035). `type` 필터는 이 값을 기준으로 거릅니다(S15P31A406-476). 화면은 서비스 유형을 「정적 앱」(`STATIC_WEBSITE`·`FE_ONLY`)·「풀스택 앱」(`FE_BE`·`FE_BE_DB`) 둘로만 보여 주고 이 값은 쓰지 않으며, 앱 타입 필터는 고른 분류의 타입을 모두 보냅니다(S15P31A406-524).
- `inactive`는 미접속이 아니면 `null`. 알림 전이면 `notifiedOn`·`respondUntil`·`daysLeft`가 `null`(화면에 "알림 대기").
- `cpuPercent`·`memoryPercent`는 5분 평균의 pod 하나 상한 대비 %(정수)입니다. 메모리는 JVM 메모리 사용량(OPS-03과 같음)이고, 상한은 배포 플랫폼 배포 정보(`deploy-info`)에서 받습니다. 앱 하나는 pod 하나로 돌지만 재배포 중처럼 잠깐 pod가 둘이면 더 높은 pod 값을 씁니다(S15P31A406-207).
- 정적 앱(`STATIC_WEBSITE`)·`STOPPED` 이후·지표나 상한이 없음·Prometheus나 배포 플랫폼 조회 실패는 `null`이고, 화면은 `type`으로 "해당 없음"과 `—`를 구분합니다. 어느 쪽이 실패해도 목록은 200입니다. 현재 페이지 앱들을 배포 플랫폼 호출 한 번과 Prometheus 현재 값 질의 두 번(CPU·메모리)으로 가져오고, 상한을 하나도 모르면 Prometheus를 부르지 않습니다.
- `environments`는 배포가 있는 환경만 PROD, DEV 순서이고, 환경별 `health`와 앱 단위 `appHealth`·`health` 필터는 OPS-02와 같은 규칙(DB 함수 `ops_app_health_checked`·`ops_app_health`)입니다.
- `owner.department`와 `owner.employeeNo`는 검증된 OIDC name을 `이름(사번)/부서`로 파싱해 저장한 값입니다. 이전 회원은 재로그인 전까지 NULL일 수 있습니다. `department` 필터는 저장된 부서 이름과 일치하는 앱을 반환합니다(S15P31A406-316, DB 변경 0013).
- 오류: 허용값 밖 쿼리 400 `ERR-COMMON-01`.

### OPS-10 앱 상세

`GET /api/v1/admin/services/{projectId}`

```json
{ "data": {
  "projectId": 12, "name": "데이터 API", "type": "FE_BE", "status": "STOPPED", "reviewing": false,
  "owner": { "memberId": 7, "name": "박민수", "employeeNo": "TEST-001", "department": "Synthetic Department", "retired": false },
  "domain": "data-api", "repoUrl": "gscode/data-api",
  "template": { "templateId": 2, "name": "fullstack" },
  "lastAccessedAt": "2026-09-11T17:42:10+09:00", "expiresAt": null, "createdAt": "2026-08-01T10:00:00+09:00",
  "environments": [
    { "env": "PROD", "artifact": "data-api:v3.2.1", "health": "NOT_APPLICABLE", "lastHealthyAt": "2026-10-18T09:00:00+09:00", "url": "https://data-api.gscode.co.kr", "lastDeployedAt": "2026-09-30T15:20:00+09:00" }
  ],
  "lifecycle": {
    "stage": "STOPPED", "enteredOn": "2026-10-19", "nextStageOn": "2026-11-18", "daysLeft": 30,
    "notifiedOn": null, "respondUntil": null,
    "backupTarget": "SHARED_DB_TABLES",
    "latestBackup": null,
    "autoStopHalted": false
  },
  "currentOperation": null,
  "lastOperation": { "operation": "STOP", "status": "SUCCEEDED", "failedStep": null, "detail": "사유: 미사용", "finishedAt": "2026-10-19T00:31:12+09:00" },
  "allowedActions": ["RESTART"]
} }
```

- `artifact`는 컨테이너 앱이면 이미지, 정적 앱이면 OCI 아티팩트(ADR 0005). `domain`은 앱 도메인 이름이고 `url`은 환경별 전체 주소(DEV `{domain}.dev.gscode.co.kr`, PROD `{domain}.gscode.co.kr`).
- `lifecycle.stage`는 `ACTIVE`·`INACTIVE`·`STOPPED`·`DISPOSED`. `nextStageOn`은 중단 예정일 / 삭제 예정일(`S+90`, 예고가 늦으면 예고 + 7) / 이전 백업 만료일(`P+90`), `ACTIVE`면 `null`.
- `latestBackup`은 비활성화 직전에 만든 백업이라 비활성화 전에는 `null`입니다. `backupTarget`이 `NONE`이면 항상 `null`(화면에 "백업 없음").
- `currentOperation`은 진행 중이면 `{ "operation", "status": "IN_PROGRESS", "startedAt", "actor" }`, 없으면 `null`. 비동기 작업 후 이 필드를 폴링합니다(5초 권장).
- `allowedActions`는 상태(0.1)·진행 중 작업·요청자 역할을 반영한 값이고, 화면은 이 값으로 버튼을 그립니다. 이 API는 관리자 전용이라 서비스가 DB의 지금 역할도 확인하고, 관리자가 아니면 403입니다(S15P31A406-338).
- `lastDeployedAt`은 배포 플랫폼 내부 API(`GET /internal/v1/projects/deploy-info`, "다른 모듈에 필요한 API")에서 가져옵니다(S15P31A406-206). 배포 플랫폼이 그 환경의 배포 시각을 모르거나 호출이 실패하면 `null`이고 상세는 200입니다. 배포 플랫폼 주소·내부 호출 토큰을 설정하지 않으면(로컬, 배포 플랫폼 API S15P31A406-237 전) 부르지 않고 `null`입니다.
- `environments`는 배포가 있는 환경만 PROD, DEV 순서이고, `url`의 기본 도메인은 설정(`SERVICE_BASE_DOMAIN`)입니다. 앱이 없으면 404 `ERR-PROJ-01`.

### OPS-11 처리 이력

`GET /api/v1/admin/services/{projectId}/events?page=&size=` · 최신순 페이징. `page`는 1~1,000,000이고 넘으면 400 `ERR-COMMON-01`입니다.

```json
{ "data": [ { "eventId": 341, "type": "STOPPED", "actor": { "memberId": 1, "name": "박관리" }, "detail": null, "failedStep": null, "backupKey": null, "respondUntil": null, "createdAt": "2026-10-19T00:31:12+09:00" } ], "page": 1, "totalCount": 6 }
```

- 시스템이 기록한 이벤트는 `actor`가 `null`.
- `detail`은 사유·원인 같은 사람이 읽는 설명, `failedStep`은 `*_FAILED`의 실패 단계, `backupKey`는 `STOPPED`·`RESTARTED`·`BACKUP_DELETED`의 중단 백업 키(이전 `DISPOSED` 백업도 유지), `respondUntil`은 `OWNER_NOTIFIED`의 응답 기한(중단 예정일)입니다. 해당하지 않으면 `null`.
- 오류: 앱 없음 404 `ERR-PROJ-01`, 관리자·승인자가 아니면 403 `ERR-COMMON-03`.

### OPS-02 헬스 조회

`GET /api/v1/services/{projectId}/health` · 관리자·승인자·담당자. MCP `get_service_health`가 같은 응답을 씁니다.

```json
{ "data": {
  "projectId": 12, "type": "FE_BE", "appHealth": "UNHEALTHY",
  "environments": [ { "env": "PROD", "health": "UNHEALTHY", "consecutiveFailures": 4, "lastCheckedAt": "2026-10-19T14:02:00+09:00", "lastHealthyAt": "2026-10-19T13:59:30+09:00", "changedAt": "2026-10-19T14:00:30+09:00", "startingUntil": null } ]
} }
```

- 검사 방법은 앱 타입을 따릅니다(기능 명세 9.1.4): 백엔드가 있는 앱은 서비스 주소의 `/actuator/health`를 검사하고, 정적 앱은 검사하지 않아 모든 환경이 `NOT_APPLICABLE`입니다.
- `environments`는 배포가 있는 환경만 PROD, DEV 순으로 줍니다. `appHealth`는 PROD가 있으면 PROD, 없으면 DEV의 헬스이고, 배포가 없으면 `environments`가 빈 배열이고 `NOT_APPLICABLE`입니다(기능 명세 0.4).
- 헬스체크 대상이 아닌 환경은 `NOT_APPLICABLE`입니다: 정적 앱, 중단 작업 중, `STOPPED` 이후(재시작 작업 중이면 검사하므로 저장된 헬스). 이때도 `lastHealthyAt` 등 마지막 기록은 그대로 줍니다.
- `startingUntil`은 `STARTING`일 때 기동 유예(5분)가 끝나는 시각. 배포 직후 첫 검사(최대 30초) 전이면 `STARTING`이고 시각 값은 모두 `null`입니다.
- 오류: 회원을 알 수 없으면 401 `ERR-COMMON-02`, 관리자·승인자·그 앱의 담당자가 아니거나 퇴사자면 403 `ERR-COMMON-03`, 앱이 없으면 404 `ERR-PROJ-01`.

### OPS-03 성능 지표

`GET /api/v1/services/{projectId}/metrics?env=PROD&range=24h` · 백엔드가 있는 앱(`FE_BE`·`FE_BE_DB`)만. `env` 필수(`DEV`·`PROD`), `range`는 `1h`·`24h`·`7d`(기본 `24h`, 점 간격 1분·5분·30분).

```json
{ "data": { "env": "PROD", "range": "24h", "limits": null,
  "points": [ { "at": "2026-10-19T13:55:00+09:00", "requestsPerSecond": 12.4, "avgResponseMs": 85.3, "cpuMillicores": 610, "memoryMiB": 700 },
              { "at": "2026-10-19T14:00:00+09:00", "requestsPerSecond": null, "avgResponseMs": null, "cpuMillicores": null, "memoryMiB": null } ],
  "pods": [ { "pod": "sales-7d9f-abc", "points": [ { "at": "2026-10-19T13:55:00+09:00", "requestsPerSecond": 6.1, "avgResponseMs": 80.2, "cpuMillicores": 300, "memoryMiB": 350 } ] } ] } }
```

- 지표는 Prometheus가 앱 주소에서 수집한 Spring Boot 기본 지표입니다(질의는 기능 명세 9.1.6).
- `points`와 `pods[].points`는 `range`만큼 전부터 조회한 순간(초 단위)까지 점 간격마다의 값이고 오래된 순입니다. 점 시각은 조회한 시각을 따르고, 마지막 점이 지금 값입니다(S15P31A406-380).
- `pods`는 pod별 값(pod 이름 순)이고, `points`는 pod 값을 더한 앱 합계입니다. 앱 합계의 `avgResponseMs`는 전체 요청 기준(응답 시간 합 ÷ 요청 수 합)입니다. 지표에 pod 태그가 없는 앱이면 `pod`가 `null`인 항목 하나입니다.
- `requestsPerSecond`(TPS)와 `avgResponseMs`(평균 응답 시간)는 `/actuator` 요청을 뺍니다. 요청이 없으면 `avgResponseMs`는 `null`입니다.
- `cpuMillicores`는 CPU 사용량(millicore), `memoryMiB`는 JVM 메모리 사용량입니다.
- 데이터 없는 구간은 `null`. `STOPPED` 이후는 과거 구간만 있습니다.
- `limits`(`{ cpuMillicores, memoryMiB }`)는 pod 하나의 상한이라 `pods`의 값과 비교합니다. 배포 플랫폼 내부 API(`GET /internal/v1/projects/deploy-info`)에서 받고, 배포 설정에 상한이 없거나 호출이 실패하거나 설정하지 않았으면 `null`입니다(성능 지표는 그대로 200).
- 오류: 백엔드가 없는 앱·배포가 없는 환경·허용값 밖 400 `ERR-COMMON-01`, Prometheus 실패 502 `ERR-COMMON-07`.

### OPS-04 오류

`GET /api/v1/services/{projectId}/errors?env=PROD&range=24h` · 관리자·승인자·담당자, 파라미터는 OPS-03과 같음(정적 앱도 조회 가능). AI 도구용 MCP는 따로 만들지 않고, 배포 플랫폼 LOG-01(`get_app_logs`)이 아래 [앱 로그](#앱-로그-int-06) 내부 API로 같은 Loki 로그를 줍니다(S15P31A406-337).

```json
{ "data": { "env": "PROD", "range": "24h", "total5xx": 1356, "total5xxByStatus": { "500": 1300, "503": 56 },
  "points": [ { "at": "2026-10-19T13:55:00+09:00", "count": 42, "byStatus": { "500": 40, "503": 2 } } ],
  "totalErrorLogs": 7,
  "errorLogPoints": [ { "at": "2026-10-19T13:55:00+09:00", "count": 4 } ],
  "recentErrors": [ { "at": "2026-10-19T13:59:52+09:00", "source": "BE", "message": "GET /api/v1/sales upstream timeout" } ],
  "warnings": [] } }
```

- `byStatus`는 그 점의 상태 코드별 5xx 건수이고(`count`는 그 합), `total5xxByStatus`는 기간 합계입니다. 둘 다 상태 코드 순이고 0건인 코드는 빠집니다. 요청 지표의 `status` 라벨로 묶습니다(S15P31A406-538). `total5xx`가 null이면 `total5xxByStatus`도 null입니다.
- `errorLogPoints`는 점 간격마다의 오류 로그(ERROR) 건수이고 `totalErrorLogs`는 그 합입니다. `recentErrors`와 같은 조건을 Loki `sum(count_over_time(<조건> [점 간격]))`으로 `points`와 같은 시각마다 셉니다. 모든 앱 타입이 대상이고, 마지막 점 뒤에 난 오류는 `recentErrors`에는 보여도 건수에는 아직 들어가지 않습니다(기능 명세 9.1.7, S15P31A406-538).

- `points`는 점 간격마다의 5xx 건수(오래된 순)이고 `total5xx`는 그 합입니다. 첫 점은 기간 시작 시각의 한 점 뒤라 합계는 정확히 `range` 길이만큼을 셉니다. 마지막 점은 조회 시각을 점 간격 단위로 내린 시각입니다. 백엔드가 있는 앱(`FE_BE`·`FE_BE_DB`)만 Prometheus의 요청 지표에서 세고(`/actuator` 요청 제외), 5xx가 없던 구간은 0입니다. 건수는 카운터 값의 증가분이라 재시작 뒤 처음 난 5xx도 세고, 한 건을 두 점에 나눠 세지 않습니다(계산은 기능 명세 9.1.7, S15P31A406-386). 그 외 타입은 `total5xx: null`, `points: []`.
- `recentErrors`는 Loki의 FE·BE 오류 로그 최신 50건(최신순), `source`는 `FE`·`BE`. 기간은 `range`만큼 전부터 조회한 순간까지이고, `points`처럼 끝 시각을 점 간격에 맞춰 내리지 않습니다(S15P31A406-379). 로그 수집기 라벨 `app_id`·`level`·`source`로 고르고, 환경은 그 환경에 배포된 이미지의 digest(`image_digest`)로 거릅니다. 새로 배포하면 이전 이미지의 로그는 빠집니다. 정적 앱은 오류 로그가 없습니다(기능 명세 9.1.7).
- `message`는 앱이 logstash 형식 JSON 한 줄(가드레일 G-11)로 남긴 로그면 그 `message` 값이고, 예외가 있으면 `stack_trace` 첫 줄을 ` — `로 이어 붙입니다(예: `주문 조회 실패 — java.lang.IllegalStateException: 재고 서비스 응답 없음`). JSON이 아니거나 `message`가 없는 줄은 원문 그대로입니다(S15P31A406-300).
- 5xx 건수(Prometheus), 오류 로그 건수(Loki), 오류 로그(Loki) 중 일부만 실패하면 200에 `warnings: [{ "source": "COUNTS" | "LOG_COUNTS" | "LOGS", "message" }]`, 실패한 쪽은 빈 값(5xx 건수는 `total5xx`·`total5xxByStatus: null`·`points: []`, 오류 로그 건수는 `totalErrorLogs: null`·`errorLogPoints: []`, 로그는 `[]`). 조회한 쪽이 모두 실패하면 502 `ERR-COMMON-07`이고, 정적 앱은 로그 목록·건수만 조회하므로 둘 다 실패하면 502입니다.
- Prometheus·Loki 주소를 설정하지 않으면(로컬) 부르지 않고 빈 값(5xx 0건, 오류 로그 0건, 로그 없음)으로 답합니다.
- 오류: 배포가 없는 환경·허용값 밖 400 `ERR-COMMON-01`, 관리자·승인자·그 앱의 담당자가 아니거나 퇴사자면 403 `ERR-COMMON-03`, 앱이 없으면 404 `ERR-PROJ-01`.

### OPS-05 활용도

`GET /api/v1/services/{projectId}/usage?range=30d` · 관리자, 승인자. 접속 기록 테이블(`app_daily_access`, 기능 명세 9.2.0)에서 계산. `range`는 `7d`·`30d`·`90d`(기본 `30d`)이고 오늘(KST)을 포함한 N일입니다. `env`는 선택이고 생략하면 DEV·PROD 합산(같은 날 두 환경에 접속한 사람은 한 명).

```json
{ "data": { "range": "30d", "env": null, "lastAccessedAt": "2026-10-18T18:03:27+09:00", "totalUsers": 133,
  "days": [ { "date": "2026-10-18", "userCount": 61 } ] } }
```

- 관리자·승인자의 접속은 빠집니다(`member.role`로 거름, 기능 명세 9.2.1). 일별 값은 조회할 때 계산합니다. `totalUsers`는 기간 안의 서로 다른 사용자 수로, 일별 `userCount`의 합이 아닙니다.
- `days`는 기간의 모든 날을 오래된 순으로 담고, 접속이 없는 날은 `userCount: 0`입니다.
- `lastAccessedAt`은 기간과 상관없이 남아 있는 접속 기록(최대 100일)에서 그 환경의 마지막 접속입니다. 기록이 없으면 `env`를 생략했을 때만 앱의 `last_accessed_at`(접속 반영 배치가 갱신)을 쓰고, 그것도 없으면 `null`입니다.
- 방문(요청) 수는 저장하지 않으므로 `totalVisits`·`visitCount`는 없습니다(10/23 팀 결정).
- 오류: 허용값 밖 400 `ERR-COMMON-01`, 현업자(담당자 포함) 403 `ERR-COMMON-03`, 앱이 없으면 404 `ERR-PROJ-01`.

### OPS-12 담당 현업자 변경

`PATCH /api/v1/admin/services/{projectId}/owner` · 관리자. 화면은 후보를 OPS-13(운영 관리 회원 검색)으로 찾습니다. 팀 회원 검색 USER-02는 인증 서버에 있어 운영 관리 화면에서 부르지 못하기 때문입니다(10/23).

```json
요청  { "ownerId": 21 }
응답  { "data": { "projectId": 12, "owner": { "memberId": 21, "name": "김철수", "employeeNo": "TEST-001", "department": "Synthetic Department", "retired": false } } }
```

- 서버는 앱 행을 두 번 잠급니다(기능 명세 9.1.8). 배포 플랫폼도 앱 행을 잠그고 담당자를 바꾸므로, 잠근 채 PROJ-06을 부르면 서로를 기다리기 때문입니다.
  1. 잠금 안에서 상태·진행 중 작업·새 담당자를 확인하고 잠금을 풉니다.
  2. 잠금 없이 PROJ-06을 부릅니다.
  3. 다시 잠그고 `OWNER_CHANGED`(수행자는 관리자, `detail`은 "이전 이름(회원 ID: 20) → 새 담당자 이름(회원 ID: 21)")를 기록한 뒤 이전·새 담당자에게 `[담당 변경]`을 보냅니다. 이력과 알림에 이름·회원 ID를 함께 남겨 동명이인을 구분합니다. 이전 담당자가 퇴사했어도 관리자에게 돌리지 않습니다.
- 배포 플랫폼의 담당 변경 내부 API(S15P31A406-237)가 생기기 전까지 PROJ-06은 가짜 클라이언트로 부르고, 실제 담당자는 바뀌지 않습니다.
- 오류: 관리자가 아니면 403 `ERR-COMMON-03`, 현재 담당자와 같거나 퇴사자·없는 회원이면 400 `ERR-COMMON-01`(`fields: [{ "field": "ownerId", "reason" }]`), `STOPPED` 이후이거나 진행 중이거나 같은 앱의 다른 담당 변경이 처리 중이면 409 `ERR-SVC-01`, PROJ-06 실패 502 `ERR-COMMON-07`(담당자는 바뀌지 않고 기록·알림도 없음), 앱이 없으면 404 `ERR-PROJ-01`.

### OPS-13 회원 검색

`GET /api/v1/admin/members?keyword=김` · 관리자. 담당 현업자 변경(OPS-12) 화면이 후보를 찾을 때 씁니다. 운영 관리 회원 테이블에서 찾습니다.

```json
{ "data": [ { "memberId": 21, "name": "김철수", "email": "member@example.invalid", "employeeNo": "TEST-001", "department": "SSAFY 프로젝트" } ] }
```

- 이름·사번·부서·이메일의 일부로 찾습니다. 앞뒤 공백은 무시하고 대소문자를 가리지 않으며, `%`·`_`는 글자 그대로 찾습니다.
- 퇴사자(`INACTIVE`)는 담당자로 정할 수 없으므로 빠집니다. 역할은 가리지 않습니다.
- 이름순으로 최대 20명입니다. 더 있으면 검색어를 좁힙니다.
- 오류: 관리자가 아니면 403 `ERR-COMMON-03`, `keyword`가 없거나 비었으면 400 `ERR-COMMON-01`(`fields: [{ "field": "keyword", "reason" }]`).

## 정리 API


쓰기 API 4개(OPS-06, OPS-07, LC-03, LC-04)는 요청을 받으면 앱 행 잠금 안에서 전제 상태와 진행 중 작업을 확인하고 `*_STARTED`만 기록한 뒤 202를 돌려줍니다. 서비스 제어는 리더가 배포 플랫폼의 런타임 제어 API로 요청하고, 백업·배포 플랫폼 실패는 HTTP 오류가 아니라 OPS-10의 `lastOperation.status = FAILED`와 `failedStep`(실패 단계), `detail`(원인)로 나타납니다.

| API | 전제 상태 | 본문 | 성공 시 상태 | 실패 시 |
| --- | --- | --- | --- | --- |
| OPS-06 수동 중단 | `DEVELOPING`·`OPERATING` | `{ "reason" }` 필수, 1~500자 | `STOPPED` | 상태 유지, `STOP_FAILED` |
| OPS-07 중단 복구 | `STOPPED`, 삭제 예정일 전 | 없음 | `OPERATING` 또는 `DEVELOPING` | `STOPPED` 유지, `RESTART_FAILED` |
| LC-04 백업 복구 | 복구할 수 있는 `DISPOSED`, 백업 삭제일 전 | 없음 | `STOPPED` | `DISPOSED` 유지, `RESTORE_FAILED` |

- 네 API 공통 오류: 전제 상태가 아니거나 진행 중 409 `ERR-SVC-01`, `reason` 누락·500자 초과 400 `ERR-COMMON-01`, 승인자 403 `ERR-COMMON-03`.
- 신규 중단은 `OPS_BACKUP_MODE=app-db`로 앱 DB 전체를 백업하고 DB 제공 모듈의 내부 삭제 API로 회수합니다. 실행 정지 이후 백업·DB 삭제 실패는 작업을 연 채 재시도합니다. 이전 공유 테이블 덤프는 복구 호환용입니다.
- OPS-06은 심사 중이면 중단 절차 첫 단계에서 배포 플랫폼에 승인 대기 공개 요청의 취소(`CANCELED`)를 요청합니다(내부 경로). 반려는 없앤 판정이라 쓰지 않습니다(S15P31A406-289). 화면은 OPS-10의 `reviewing`으로 확인 창 문구를 고릅니다.
- `failedStep` 값(기능 명세 9.3.6~9.3.12). `*_FAILED` 기록의 `failed_step` 열에 두고, 원인 설명은 `detail`에 있습니다. 화면은 단계별 안내 문구를 고를 때 이 값을 씁니다:

| 작업 | 실패 단계 |
| --- | --- |
| 중단 | `CANCEL_REVIEW` · `CONFIRM_TARGET` · `PRECHECK` |
| 중단 복구 | `CHECK_PROMOTION` · `RESTORE_DATA` · `RESUME_EXECUTION` · `STARTUP_TIMEOUT` |
| 영구 삭제 | `CHECK_PROMOTION`(공개 승인 전환 중, S15P31A406-525). `DELETE_RESOURCES` 실패 시 진행 중으로 재시도 |
| 백업 복구 | `PRECHECK` · `RESTORE_DATA` |

지난 기록에는 중단의 `PRECHECK`·`BACKUP`·`STOP_SERVING`, 재시작의 `RESUME_SERVING`, 보관의 `DELETE_RESOURCES`, 보관 복구의 `REDEPLOY` 등, 비활성화의 `DELETE_RESOURCES`·`TAG_BACKUP`이 남아 있을 수 있습니다. 서빙 전환·재개 단계는 인증 서버가 맡아 없앴습니다(S15P31A406-237).

- 중단 절차의 실행 정지·권한 회수, 재시작의 권한 재부여가 실패하면 `FAILED`가 아니라 `IN_PROGRESS`로 남아 그 단계부터 재시도합니다.
- 배포 플랫폼에서 앱이 삭제·이관(PROJ-09·10)되어 닫힌 작업은 `FAILED`이고 `failedStep`이 `null`입니다(원인은 `detail`).

### OPS-06 수동 중단

`POST /api/v1/services/{projectId}/stop`

```json
요청  { "reason": "사용 부서 요청으로 중단" }
응답  202 { "data": { "projectId": 12, "operation": "STOP", "status": "IN_PROGRESS", "eventId": 341, "startedAt": "2026-10-19T14:02:11+09:00" } }
```

### OPS-07 중단 복구

`POST /api/v1/services/{projectId}/restart` · 본문 없음. 응답은 공통 202(`"operation": "RESTART"`). 중단 백업이 있으면 먼저 원래 DB 이름과 권한을 복원합니다. 백엔드가 있는 앱(`FE_BE`·`FE_BE_DB`)은 실행 재개 → 권한 재부여 → 실행 재개 → 기동 확인, `FE_ONLY`는 실행 재개 → 권한 재부여, 정적 앱은 권한 재부여만 합니다(헬스체크하지 않는 타입은 기동 확인 없음, 기능 명세 9.3.10). 앱 주소는 상태가 바뀌면 인증 서버가 엽니다. 기동 기한은 최초 실행 재개 기록부터 계산하며 DB 복원 시간은 제외합니다. 가동 성공을 커밋한 뒤 별도 정리기가 그 중단 백업을 삭제합니다.

- 재시작 전 점검(S15P31A406-398): 시작 기록을 남기기 전에 배포 플랫폼 INT-07로 점검합니다. 띄울 수 없는 환경이 있으면 시작하지 않고 409 `ERR-SVC-03`으로 거절하며, `fields`에 환경마다 `{ field: "DEV"|"PROD", reason: "이유 할 일" }`을 담습니다. 배포 플랫폼에 묻지 못하면 점검 없이 시작합니다.
- 확인용 주소는 마지막으로 정상 기동한 release로 띄웁니다(배포 플랫폼 INT-03).
- 기동 확인 중 배포 플랫폼 INT-08이 기동 실패(마이그레이션 Job 실패, Argo CD 동기화 실패, 이미지 받기 실패, 반복 재시작)를 알려 주면 기한을 기다리지 않고 `STARTUP_TIMEOUT`으로 실패합니다(`detail`: `<환경> 환경의 기동이 실패했습니다: <원인>`).

- 관리자가 중단한 앱은 담당자가 고쳐 확인용 배포를 성공시킨 뒤에만 재시작할 수 있습니다(S15P31A406-399). 배포 플랫폼 INT-07이 확인용 주소의 정상 release가 중단을 마친 뒤에 시작한 빌드가 아니면 `DEV` 항목으로 막습니다.

### OPS-20 재시작 전 점검 조회

`GET /api/v1/admin/services/{projectId}/restart-check` · 관리자. 기능 명세 9.3.10, S15P31A406-399. OPS-07과 같은 배포 플랫폼 INT-07 점검 결과를 그대로 줍니다. 서비스 상세는 복구할 수 있는 앱(`allowedActions`에 `RESTART`)이면 이 API로 미리 물어, `ready`가 false면 「서비스 복구」 버튼을 막고 환경마다 이유와 할 일을 안내 상자로 보여 줍니다. 작업 기록을 남기지 않습니다.

```json
{ "data": { "ready": false, "blockers": [ { "env": "DEV", "reason": "관리자가 중단한 뒤 확인용 주소에서 정상으로 뜬 확인용 배포가 없습니다.", "action": "담당자가 문제를 고쳐 확인용 배포를 성공시킨 뒤 재시작해야 합니다." } ] } }
```

- 앱이 없으면 404 `ERR-PROJ-01`, 배포 플랫폼에 묻지 못하면 502 `ERR-COMMON-07`. 화면은 묻지 못하면 버튼을 막지 않고, OPS-07이 다시 점검합니다.

### OPS-21 실패한 release 정리

`POST /api/v1/admin/services/{projectId}/dev-release/revert` · 관리자 · 본문 없음. 기능 명세 9.3.10, S15P31A406-399. 확인용 주소가 실패한 확인용 배포의 release를 가리키면 배포 플랫폼 INT-13으로 배포 정의를 마지막으로 정상 기동한 release로 되돌립니다. 바로 끝나는 요청이라 200이고 정리 작업 기록(`lifecycle_event`)을 남기지 않습니다.

```json
{ "data": { "projectId": 12, "revertedFrom": "12-5f0c...", "revertedTo": "12-3a9b..." } }
```

- 배포 플랫폼이 거절하면(이미 정상 release를 가리킴, 정상 release·테스트 DB 없음, 정리 작업·공개 심사·확인용 배포 진행 중) 409 `ERR-SVC-04`이고 `fields`에 `{ field: 배포 플랫폼 오류 코드, reason: 이유 }`를 담습니다. 앱이 없으면 404 `ERR-PROJ-01`, 배포 플랫폼에 묻지 못하면 502 `ERR-COMMON-07`.

### LC-04 백업 복구

`POST /api/v1/admin/services/{projectId}/restore` · 본문 없음. 응답은 공통 202(`"operation": "RESTORE"`). 기능 명세 9.3.12.

- 전제: 정리 배치가 비활성화했고 그 뒤 복구·최종 정리가 없는 `DISPOSED` 앱(DB 함수 `ops_app_restorable`), 오늘이 백업 삭제일(OPS-10 `lifecycle.nextStageOn`) 전. 화면은 OPS-10의 `allowedActions`에 `RESTORE`가 있을 때만 버튼을 그립니다.
- 절차: 사전 점검(같은 이름·도메인의 다른 앱 없음, 백업 파일, 되살릴 테이블) → 데이터 복구(마지막 `DISPOSED`의 백업을 `pg_restore`로 한 트랜잭션에 되살림, 백업이 없던 앱은 건너뜀) → `STOPPED`. 다시 쓰려면 OPS-07로 재시작합니다.
- 오류: 전제가 아니거나 진행 중 409 `ERR-SVC-01`, 승인자 403 `ERR-COMMON-03`, 앱이 없으면 404 `ERR-PROJ-01`. 백업·DB 실패는 `RESTORE_FAILED`(`PRECHECK`·`RESTORE_DATA`)로 나타납니다.

### LC-01 정리 현황

`GET /api/v1/admin/services/lifecycle?stage=INACTIVE&page=1&size=20` · `stage`는 `INACTIVE`·`STOPPED`·`DISPOSED`(기본 `INACTIVE`).

```json
{ "data": [ {
  "projectId": 12, "name": "Legacy API", "type": "FE_BE", "environments": ["PROD"],
  "owner": { "memberId": 7, "name": "박민수", "employeeNo": "TEST-001", "department": "Synthetic Department", "retired": false },
  "enteredOn": "2026-10-06", "notifiedOn": "2026-10-06", "nextStageOn": "2026-10-13", "daysLeft": 0,
  "currentOperation": null, "lastOperationFailed": false, "autoStopHalted": false
} ], "page": 1, "totalCount": 5 }
```

- `enteredOn` = 예고 시작일 `D - 7` / `S` / `P`, `nextStageOn` = 중단 예정일 / `S+90`(영구 삭제, 예고가 늦으면 예고 + 7) / 이전 `P+90`(호환 백업 만료). 미접속인데 알림 전이면 `notifiedOn`·`nextStageOn`·`daysLeft`가 `null`("알림 대기").
- 정렬: `daysLeft` 적은 순(`null`은 뒤), `DISPOSED`는 `enteredOn` 최신순.
- 오류: 허용값 밖 `stage` 400 `ERR-COMMON-01`.

### LC-02 사용 기간 연장

`POST /api/v1/services/{projectId}/extend` · 담당자(자기 앱이 미접속일 때), 관리자(가동 중인 모든 앱). 본문 없음.

```json
응답  200 { "data": { "projectId": 12, "expiresAt": "2027-01-17T14:02:11+09:00" } }
```

- 앱 행 잠금 안에서 처리하므로 00:30 배치와 겹쳐도 하나만 성공합니다. 자동 중단이 이미 시작됐으면 409입니다.
- 비동기 작업이 아니라 바로 끝납니다. `EXTENDED`의 `detail`은 "사용 기한 {새 기한 날짜}"입니다. 운영 관리 상세에서는 `allowedActions`에 `EXTEND`가 있는 관리자에게 "사용 기간 연장" 버튼을 보여 줍니다.
- 오류: 가동 상태가 아니거나 진행 중 409 `ERR-SVC-01`, 담당자인데 미접속이 아니면 409 `ERR-SVC-02`, 담당자·관리자가 아니면 403 `ERR-COMMON-03`.

### LC-05 연장 화면 조회

`GET /api/v1/services/{projectId}/extension` · 담당자·관리자. 알림 링크로 연 화면이 버튼과 안내 문구를 고르는 데 씁니다.

```json
{ "data": {
  "projectId": 12, "name": "Legacy API", "status": "OPERATING",
  "lastAccessedAt": "2026-09-01T16:20:45+09:00", "respondUntil": "2026-10-13", "expiresAt": null,
  "extendable": false, "blockedReason": "STOPPING",
  "adminContact": "IT운영팀 · Teams 가이드 채널"
} }
```

- `blockedReason`: `null`(연장 가능) · `NOT_INACTIVE`(아직 미접속 아님, 담당자 요청일 때만) · `STOPPING`(중단 진행 중) · `STOPPED`(중단됨, 관리자에게 재시작 요청) · `OTHER_OPERATION`(다른 작업 진행 중). `STOPPED`는 `DISPOSED`(지난 `ARCHIVED` 포함)도 포함합니다.
- `adminContact`는 서버 설정값(`OPS_ADMIN_CONTACT`)입니다. 사내 주소·계정을 넣지 않고, 비어 있으면 "플랫폼 관리자"입니다.

## 알림 API

플랫폼 알림(`notification`)을 보고 읽음 처리하는 API와, 관리자가 알림 채널 연동을 확인하고(NOTI-04) 직접 쓴 알림을 보내는(NOTI-05) API입니다(기능 명세 9.4.1). NOTI-01~03은 팀 API 명세 그대로이고, 내 알림 화면은 배포 포털(`/notifications`)에 있습니다. 운영 관리 화면 헤더는 읽지 않은 수(NOTI-01)만 운영 관리 백엔드에서 부르고, 알림 버튼은 포털 내 알림으로 갑니다(S15P31A406-497). 배포 포털 헤더도 같은 API를 부릅니다. 포털 주소의 `/api/v1/notifications`를 Gateway(로컬은 포털 개발 서버 프록시)가 운영 관리 백엔드로 보내므로 API를 따로 두지 않습니다(S15P31A406-266).

### NOTI-01 내 알림 목록

`GET /api/v1/notifications?unreadOnly=&page=&size=` · 로그인한 사람의 알림을 최신순으로. `unreadOnly` 기본 `false`. `page`는 1~1,000,000이고 넘으면 400 `ERR-COMMON-01`입니다.

```json
{ "data": [ { "notificationId": 88, "title": "[장애] 매출 대시보드 (PROD)", "content": "헬스체크 3회 연속 실패 …", "url": "/services/12", "createdAt": "2026-10-20T14:02:11+09:00", "checkedAt": null } ], "page": 1, "totalCount": 31, "unreadCount": 3 }
```

- `unreadCount`는 필터와 상관없이 읽지 않은 알림 수입니다(헤더 배지).
- `url`은 화면 안의 경로입니다. 운영 관리 알림은 운영 관리 경로(`/services/12`), 배포 플랫폼 알림은 포털 경로(`/apps/3`)이고, NOTI-05는 관리자가 넣은 포털 경로나 `https://` 주소입니다.

### NOTI-02 알림 읽음 처리

`PATCH /api/v1/notifications/{notificationId}/read` → 204. 이미 읽은 알림이면 그대로 204. 내 알림이 아니거나 없으면 404 `ERR-NOTI-01`.

### NOTI-03 알림 전체 읽음

`PATCH /api/v1/notifications/read-all` → 204. 읽지 않은 내 알림을 모두 읽음으로 바꿉니다.

### NOTI-04 테스트 알림 발송

`POST /api/v1/admin/notifications/test` · 관리자. 운영 관리의 「알림 채널 확인」 화면은 없앴고(S15P31A406-497) API만 남습니다. 테스트 알림을 보내고 받는 사람과 채널별 결과를 바로 돌려줍니다. 실제 알림과 같은 발송 모듈을 쓰지만, 결과를 응답에 담기 위해 외부 채널을 **재시도 없이 동기로 한 번** 부릅니다.

| 쿼리 | 필수 | 설명 |
| --- | --- | --- |
| `channel` | 아니요 | `PLATFORM` · `TEAMS` · `OUTLOOK`. 주면 그 채널 하나만 보내고 `channels`도 그 채널 하나입니다. `PLATFORM`은 플랫폼 알림만 남기고, `TEAMS`·`OUTLOOK`은 플랫폼 알림 없이 그 외부 채널만 부릅니다(`notificationId`는 `null`). 생략하면 플랫폼 알림과 모든 외부 채널. 다른 값은 400 `ERR-COMMON-01` |
| `memberId` | 아니요 | 받는 회원. 주면 그 회원의 플랫폼 알림함과 메일(`member.email`)로 보내고, Teams는 운영 채널에 본문의 받는 사람 이름만 바뀌어 게시됩니다. 본문에는 보낸 관리자를 남깁니다. 생략하면 요청한 관리자 본인. 없는 회원·퇴사자는 400 `ERR-COMMON-01`(`fields`: `memberId`, 담당 변경 OPS-12와 같은 규칙). 회원은 OPS-13으로 찾습니다(S15P31A406-221) |

```json
{ "data": { "notificationId": 90, "recipient": { "memberId": 21, "name": "김현업" }, "channels": [ { "channel": "PLATFORM", "status": "SENT", "detail": null }, { "channel": "TEAMS", "status": "FAILED", "detail": "HTTP 400" }, { "channel": "OUTLOOK", "status": "SENT", "detail": null } ] } }
```

- `recipient`: 테스트 알림을 받은 회원(`memberId`, `name`). `memberId`를 주지 않았으면 요청한 관리자 본인입니다.

- `channel`: `PLATFORM`(플랫폼 알림) · `TEAMS` · `OUTLOOK`(기능 명세서 9.4.1).
- `status`: `SENT` · `FAILED` · `DISABLED`(webhook URL이 설정되지 않음). `detail`은 실패 원인 요약이고 webhook URL 같은 비밀값은 담지 않습니다.
- Teams·Outlook 실패는 오류 응답이 아니라 200 안의 `FAILED`입니다. 화면이 채널별 결과를 보여 주기 위해서입니다.

### NOTI-05 관리자 알림 발송

`POST /api/v1/admin/notifications` · 관리자(아니면 403 `ERR-COMMON-03`). 관리자가 직접 쓴 제목·내용(·연결 주소)을 고른 회원 또는 전체 회원에게 고른 채널로 보냅니다(기능 명세 9.4.1, S15P31A406-497). 운영 관리 「알림 보내기」 화면(`/notifications/send`)이 부릅니다. 보낸 기록은 따로 저장하지 않고, 보낸 관리자 · 대상 · 받는 사람 수 · 채널 결과를 서버 로그(info)에 남깁니다. 제목·내용·메일 주소는 로그에 남기지 않습니다.

```json
요청  { "target": "MEMBERS", "memberIds": [21, 22], "channels": ["PLATFORM", "TEAMS", "OUTLOOK"], "title": "플랫폼 점검 안내", "content": "오늘 18시부터 30분 동안 점검합니다.", "url": "/apps/12" }
응답  { "data": { "recipientCount": 2, "channels": [ { "channel": "PLATFORM", "status": "SENT", "sentCount": 2, "failedCount": 0, "detail": null }, { "channel": "TEAMS", "status": "QUEUED", "sentCount": 1, "failedCount": 0, "detail": null }, { "channel": "OUTLOOK", "status": "QUEUED", "sentCount": 1, "failedCount": 1, "detail": "메일 주소가 없는 회원 1명" } ] } }
```

| 필드 | 필수 | 설명 |
| --- | --- | --- |
| `target` | 예 | `ALL`(퇴사자를 뺀 전체 회원) · `MEMBERS`(`memberIds`로 고른 회원) |
| `memberIds` | `MEMBERS`면 예 | 받는 회원 ID. 1~100개이고 겹치면 한 번만 보냅니다. 회원은 OPS-13으로 찾습니다. `ALL`이면 보지 않습니다 |
| `channels` | 예 | `PLATFORM` · `TEAMS` · `OUTLOOK` 중 하나 이상 |
| `title` | 예 | 공백만은 안 됨, 200자 이하(`notification.title`) |
| `content` | 예 | 공백만은 안 됨, 2000자 이하. 줄바꿈 가능 |
| `url` | 아니요 | 알림을 눌렀을 때 열 주소. `/`로 시작하는 배포 포털 화면 경로(`//` 제외) 또는 `https://` 주소, 255자 이하. 포털 내 알림은 포털 경로를 포털 안에서, `https://` 주소를 새 탭으로 엽니다 |

- 채널 동작(발송 모듈은 기능 명세 9.4.1과 같음):
  - `PLATFORM`: 받는 사람마다 `notification` 행(제목·내용·`url`)을 한 트랜잭션에서 남깁니다. `status`는 `SENT`, `sentCount`는 남긴 수입니다.
  - `TEAMS`: 운영 채널 하나에 게시하므로 받는 사람 수와 관계없이 **한 번** 게시합니다. 본문에 대상(「전체 회원」 또는 「N명」)과 보낸 관리자를 적습니다. `sentCount`는 1입니다.
  - `OUTLOOK`: 다른 받는 사람의 주소가 보이지 않게 받는 사람마다 `member.email`로 메일을 한 통씩 보냅니다. 메일 주소가 없는 회원은 `failedCount`로 세고 `detail`에 「메일 주소가 없는 회원 N명」을 적습니다. 모두 메일 주소가 없으면 `FAILED`입니다.
  - 연결 주소가 포털 경로면 메일·Teams 링크는 포털 주소(`PORTAL_WEB_BASE_URL`)를 붙여 「포털에서 열기」로 보냅니다. 포털 주소가 설정되지 않았으면 링크를 달지 않습니다.
- **외부 채널은 비동기입니다.** NOTI-04와 달리 응답에서 외부 채널을 기다리지 않습니다. 실제 알림처럼 트랜잭션이 커밋된 뒤 비동기로 보내고, 실패하면 1분 간격 3회 재시도합니다(받는 쪽이 거절한 4xx는 재시도 안 함). 전체 회원에게 보내도 요청이 오래 걸리지 않게 하기 위해서입니다. 그래서 Teams·Outlook의 `status`는 보내도록 맡겼다는 `QUEUED`이고 `sentCount`는 맡긴 수(Teams 게시 1건, Outlook 메일 수)입니다. 끝내 실패한 발송은 서버 로그에만 남고 응답·화면에는 나오지 않습니다. 외부 채널 실패가 플랫폼 알림을 되돌리지 않습니다.
- `status`: `SENT`(플랫폼 알림을 남김) · `QUEUED`(외부 채널로 보내도록 맡김) · `FAILED`(보낼 수 있는 받는 사람이 없음) · `DISABLED`(webhook URL이 설정되지 않아 보내지 않음, `sentCount`·`failedCount`는 0). `channels`는 요청 순서와 관계없이 `PLATFORM` · `TEAMS` · `OUTLOOK` 순서입니다.
- `recipientCount`: 실제로 받는 회원 수(전체 회원이면 퇴사자를 뺀 수).
- 오류: 관리자가 아니면 403 `ERR-COMMON-03`. `MEMBERS`인데 회원을 고르지 않았거나 없는 회원·퇴사자가 섞이면 400 `ERR-COMMON-01`(`fields: [{ "field": "memberIds", "reason": "없는 회원입니다: 999" }]`, 퇴사자는 「퇴사한 회원에게는 보낼 수 없습니다: 22」, 아무것도 보내지 않음). `target`·`channels`·`title`·`content`·`url` 검증 실패와 101명 이상도 400 `ERR-COMMON-01`(`fields`). 열거형에 없는 값이나 JSON이 아닌 본문은 `fields` 없이 400 `ERR-COMMON-01`.

## 개발 규칙 API

AI가 받는 지금 개발 규칙을 관리자가 배포 확인용으로 조회하는 API입니다(기능 명세 9.5, [ADR 0040](../docs/wiki/02-architecture/adr/0040-rules-from-git-separate-from-jenkins.md)). 규칙은 플랫폼 Git 저장소에서 고치고 master CI가 S3 `rules/`에 올리므로, 운영 관리에는 규칙을 쓰는 API가 없습니다(이전 OPS-15~19는 S15P31A406-437에서 지움). 관리자만 부르고, 아니면 403 `ERR-COMMON-03`입니다. 규칙 저장소(S3) 장애는 502 `ERR-COMMON-07`입니다.

### OPS-14 지금 개발 규칙

`GET /api/v1/admin/rules`

```json
{ "data": {
  "uploaded": true,
  "commitSha": "6dd83382788a8fd0fca59274f906e5b53d2ae70c",
  "uploadedAt": "2026-11-03T11:20:00+09:00",
  "rules": [
    { "path": "common/G-01.md", "ruleId": "G-01", "ruleVersion": 1, "title": "비밀정보를 코드에 넣지 않는다",
      "severity": "BLOCK", "appTypes": ["frontend", "fullstack"], "source": "---
id: G-01
..." }
  ] } }
```

- `commitSha`는 규칙을 올린 플랫폼 저장소 커밋이고, 로컬에서 커밋 없이 올렸으면 null입니다. `rules`는 `ruleId` 순서이고 `source`는 규칙 파일 원문입니다.
- 아직 올리지 않았으면(`rules/manifest.json` 없음) 200 `{ "uploaded": false, "commitSha": null, "uploadedAt": null, "rules": [] }`입니다. 오류가 아닙니다.

## 내부 API

다른 시스템이 부르는 운영 관리 API입니다. 화면·MCP에서는 부르지 않고, 위의 공통 규칙(인증, `data` 감싸기)을 따르지 않습니다.

### 지표 수집 대상 목록

`GET /internal/v1/metrics/targets` · Prometheus(`http_sd_configs`)가 부릅니다. 기능 명세 9.1.4·9.4.2, S15P31A406-178.

```json
[ { "targets": ["sales.dev.gscode.co.kr"], "labels": { "app_id": "12", "app": "sales", "env": "DEV" } },
  { "targets": ["sales.gscode.co.kr"], "labels": { "app_id": "12", "app": "sales", "env": "PROD" } } ]
```

- Prometheus `http_sd` 형식이라 `data`로 감싸지 않습니다. 앱의 환경마다 묶음 하나이고, 앱 ID·환경 순입니다.
- 대상은 헬스체크(9.1.4)와 같습니다. 백엔드가 있는 앱(`FE_BE`·`FE_BE_DB`)의 배포가 있는 환경 중, 가동 중이고 진행 중 작업이 없거나 재시작 작업 중인 앱입니다.
- `targets`는 서비스 주소(0.4)의 호스트이고 기본 도메인은 설정(`SERVICE_BASE_DOMAIN`)입니다. `https`와 수집 경로(`/actuator/prometheus`)는 Prometheus job 설정에서 정합니다.
- 라벨은 `app_id`(앱 ID, OPS-03 조회에 씀), `app`(도메인), `env`(`DEV`·`PROD`)이고, Prometheus 규칙대로 값은 모두 문자열입니다.
- 인증은 `Authorization: Bearer <지표 수집 토큰>`입니다. 인증 서버가 발급한 계측 전용 JWT(용도 `METRICS_TARGETS`. RS256, `iss` = `AUTH_JWT_ISSUER`, `aud`는 `gscode-ops-metrics` 하나, `scope`는 정확히 `metrics:targets:read`, `sub` `prometheus-discovery`, `token_use` `instrumentation`)이고, 인증 서버와 같은 공통 검증 코드(`InstrumentationJwt`)로 검증하며, 운영 관리에 등록한 토큰(`METRICS_TARGETS_TOKEN`)과 같아야 합니다. 교체한 이전 토큰은 만료 전이어도 거절합니다.
- 토큰 없음, 서명·발급자·클레임이 다름, 만료, 등록 토큰과 다름은 모두 본문 없는 401입니다. 플랫폼 JWT로는 이 API를 부를 수 없고, 지표 수집 토큰으로 다른 운영 관리 API를 부를 수도 없습니다.

### 앱 로그 (INT-06)

`GET /internal/v1/apps/{projectId}/logs?env=DEV&range=24h&level=ERROR&limit=100` · 배포 플랫폼(LOG-01, MCP `get_app_logs`)이 부릅니다. S15P31A406-337, [팀 ADR 0036](../docs/wiki/02-architecture/adr/0036-app-logs-via-ops-internal-api.md).

```json
{ "data": { "env": "DEV", "range": "24h", "level": "ERROR", "imageName": "…@sha256:…", "from": "…", "to": "…",
  "counts": { "ERROR": 3, "WARN": 1, "INFO": 120, "DEBUG": 0, "TRACE": 0 },
  "lines": [ { "at": "…", "level": "ERROR", "source": "BE", "logger": "kr.example.SalesService", "message": "매출 조회 실패",
               "stackTrace": "java.lang.IllegalStateException: …
	at …" } ],
  "truncated": false } }
```

- 다른 운영 관리 API처럼 `data`로 감쌉니다. 사람(담당자·관리자) 확인은 배포 플랫폼이 하고, 여기서는 앱과 그 환경의 배포 이미지만 확인합니다.
- 로그는 OPS-04와 같이 `app_id`·`source`(`FE`·`BE`) 라벨과 그 환경 이미지의 digest(`image_digest`)로 고릅니다. `level`(`ERROR`·`WARN`·`INFO`·`ALL`, 고른 중요도 이상)은 `level` 라벨로 거르고, `counts`는 `level`과 관계없이 기간 안의 모든 줄을 `sum by (level) (count_over_time(...))`로 셉니다.
- `range`는 OPS-03과 같은 `1h`·`24h`·`7d`(기본 `24h`), `limit`은 최신 줄 수 1~200(기본 100). `truncated`는 `limit`줄을 다 채워 더 있을 수 있다는 뜻입니다.
- 줄은 원문을 나눠 담기만 합니다. logstash JSON 줄(G-11)은 `message`·`logger_name`·`stack_trace`를, 그 밖의 줄은 첫 줄을 `message`, 나머지(수집기가 묶은 예외 스택)를 `stackTrace`로 둡니다(메시지 2,000자, 스택 8,000자까지). 비밀값 가리기와 같은 오류 묶기는 배포 플랫폼이 합니다.
- 인증은 배포 플랫폼 내부 호출 JWT(용도 `DEPLOYMENT_OPS_INTERNAL`: `aud` `gscode-ops-internal`, `scope` `ops:internal`, `sub` `deployment-backend`)이고, 등록한 토큰(`DEPLOYMENT_OPS_INTERNAL_TOKEN`)과 같아야 합니다. 그 밖에는 모두 401 `ERR-COMMON-02`이고, 이 토큰으로 다른 운영 관리 API를 부를 수 없습니다. 바깥 주소(HTTPRoute)로 열지 않습니다.
- 배포 없는 환경·허용값 밖은 400 `ERR-COMMON-01`, 앱 없음 404 `ERR-PROJ-01`, Loki 주소 없음(로컬) 503 `ERR-LOG-03`(오류 없음으로 답하지 않음), Loki 실패 502 `ERR-COMMON-07`.

### 담당자 운영 중지 (INT-14)

`POST /internal/v1/apps/{projectId}/stop` · 본문 `{ "actorId": 담당 현업자 회원 ID, "reason": "중지 사유" }` · 배포 플랫폼(PROJ-16, MCP `stop_project`)이 부릅니다. S15P31A406-240.

- 담당 현업자가 공개된 앱을 직접 내리는 「운영 중지」입니다. 담당자인지는 배포 플랫폼이 확인하고, 여기서는 앱 상태만 확인합니다.
- OPS-06과 같은 중단 절차(9.3.6)를 `actorId`를 수행자로 시작하고, 응답도 OPS-06과 같은 202 본문입니다. `actorId`가 그 앱의 담당자인 중단 기록은 「담당자 운영 중지」로 봅니다(알림 문구·배포 포털 앱 상세).
- 운영 중(`OPERATING`)인 앱만 받습니다. 만드는 중·중단된 앱이거나 진행 중 작업이 있으면 409 `ERR-SVC-01`, 앱 없음 404 `ERR-PROJ-01`, `actorId`·`reason`이 없거나 사유가 500자를 넘으면 400 `ERR-COMMON-01`.
- 인증은 INT-06과 같은 배포 플랫폼 내부 호출 JWT(`DEPLOYMENT_OPS_INTERNAL`)이고, 그 밖에는 모두 401 `ERR-COMMON-02`입니다. 바깥 주소로 열지 않습니다.

## 오류 코드

| 코드 | HTTP | 쓰는 경우 | 팀 명세 대비 |
| --- | --- | --- | --- |
| `ERR-COMMON-01` | 400 | 필수 값 누락, 형식 오류, 허용값 밖 쿼리, 담당 변경 대상 오류, 알림 받는 회원 오류(NOTI-04·05), 백엔드가 없는 앱의 성능 지표 조회 | 같음 |
| `ERR-COMMON-02` | 401 | 미로그인, 토큰 확인 불가 | 같음 |
| `ERR-COMMON-03` | 403 | 역할 부족, 담당자 아님, 승인자의 쓰기 요청 | 같음 |
| `ERR-PROJ-01` | 404 | 앱 없음 | 같음(프로젝트 = 앱) |
| `ERR-COMMON-06` | 501 | OPS-08, AUDIT-01 호출 | 같음 |
| `ERR-COMMON-07` | 502 | Prometheus·Loki 조회 실패, PROJ-06 호출 실패, 규칙 저장소(S3) 장애(OPS-14. `rules/manifest.json`이 없는 것은 장애가 아님) | 같음. 배포 플랫폼 RULE-01·02는 같은 장애를 503 `ERR-RULE-03`으로, 아직 올리지 않았으면 503 `ERR-RULE-06`으로 응답 |
| `ERR-SVC-01` | 409 | 전제 상태가 아님, 같은 앱에 다른 작업이 진행 중, 공개 승인 반영 중 | 의미 확장(진행 중 포함) |
| `ERR-SVC-02` | 409 | 담당자의 연장 요청인데 미접속이 아님 | **400 → 409로 변경**(팀 API 명세에 반영, S15P31A406-213) |
| `ERR-SVC-03` | 409 | 재시작 전 점검에서 띄울 수 없는 환경이 있음(OPS-07). `fields`에 환경마다 이유와 할 일 | 신규(S15P31A406-398) |
| `ERR-SVC-04` | 409 | 배포 플랫폼이 실패한 release 정리를 거절함(OPS-21). `fields`에 배포 플랫폼 오류 코드와 이유 | 신규(S15P31A406-399, 팀 API 명세에 반영함) |
| `ERR-NOTI-01` | 404 | 내 알림이 아니거나 없는 알림(NOTI-02) | 같음 |
| `ERR-LOG-03` | 503 | Loki 주소가 없어 앱 로그(INT-06)를 조회할 수 없음 | 신규(팀 API 명세에 반영함, 배포 플랫폼 LOG-01과 같은 코드) |

## 다른 모듈에 필요한 API

ops는 다른 모듈의 테이블이나 사용자 앱 자원을 직접 바꾸지 않고 아래 API를 호출합니다(기능 명세 0.7, 9.4.4). 구현된 API는 `HttpDeploymentRuntimeClient`·`HttpDeploymentProjectClient`가 부르고, 배포 플랫폼 주소(`DEPLOYMENT_BASE_URL`)와 내부 호출 토큰이 없으면(로컬) 가짜를 씁니다(S15P31A406-237). 재배포는 실제 클라이언트에서 실패로 답하고, 데이터 볼륨·설정 삭제는 지울 것이 없어 부르지 않고 성공합니다. 사용자 앱은 Argo CD(GitOps)로 배포되므로, 런타임 제어 API는 배포 플랫폼이 원하는 상태를 바꿔 Argo CD가 반영하게 해야 합니다. 팀 명세에 없는 API는 배포 플랫폼 명세에 추가해야 합니다(기능 명세 미결 11).

| 필요한 기능 | 팀 명세 | 쓰는 곳 | 제안 |
| --- | --- | --- | --- |
| 담당 현업자 변경 | PROJ-06 있음(사용자용) | OPS-12 | **구현됨(S15P31A406-237)**: 내부 경로 `PATCH /internal/v1/projects/{projectId}/owner` `{ ownerId }`(서비스 토큰, 204). 배포 플랫폼이 앱 행을 잠그고 새 담당자를 GitLab 저장소에 초대한 뒤 바꿈(멱등). 이전 담당자 권한 회수는 후속. 운영 관리는 PROJ-06을 부르는 동안 자기 앱 행 잠금을 잡지 않음(기능 명세 9.1.8) |
| 회원 검색 | USER-02 있음 | OPS-12 화면 | 쓰지 않음. USER-02는 인증 서버에 있어 운영 관리 화면에서 부르지 못해, 운영 관리 OPS-13(퇴사자 제외)으로 대신함(10/23) |
| 배포 정보(마지막 배포 시각·리소스 상한) | **구현됨(S15P31A406-237)** | OPS-10 `lastDeployedAt`, OPS-03 `limits`, OPS-01 사용률(S15P31A406-207) | `GET /internal/v1/projects/deploy-info?projectIds=1,2,3`(여러 앱을 한 번에, 최대 100개) → `{ data: [ { projectId, environments: [ { env, lastDeployedAt } ], limits: { cpuMillicores, memoryMiB } \| null } ] }`. 없는 앱은 목록에서 빠짐. `PROD`는 마지막 공개 승인 시각, `DEV`는 배포 플랫폼이 시각을 기록하지 않아 `null`. `limits`는 앱마다 저장하지 않아 백엔드가 있는 앱(`FE_BE`·`FE_BE_DB`)에 앱 차트 기본값(500m·512Mi, 배포 플랫폼 설정 `gscode.app-resources`)을 주고 나머지는 `null`. 운영 관리는 실패하면 그 값만 `null`(S15P31A406-206) |
| 심사 취소 | **구현됨(S15P31A406-237)**(DEP-05는 요청자 전용 회수, 반려 APR-05는 없앰) | 중단 2단계 | `POST /internal/v1/projects/{projectId}/publish-requests/cancel` `{ reason, actorId }`(204). 승인 대기 요청을 DEP-05와 같은 `CANCELED`로 끝내고 `closed_at`을 남김. 심사 판정이 아니라 `reviewer_id`는 비움. `reason`·`actorId`(시스템이면 `null`)는 배포 플랫폼 로그에 남김. 승인 대기 요청이 없으면 아무것도 하지 않고 성공(멱등)(S15P31A406-289) |
| 서빙 전환 | **만들지 않음**(10/28 결정) | — | 인증 서버가 `STOPPED`·`ARCHIVED` 앱과 중단 진행 중인 앱을 막음(기능 명세 미결 18, 협의 #15). 배포 플랫폼 라우팅 차트에는 중단 안내 모드가 없음 |
| 실행 정지·재개 | **구현됨(S15P31A406-237)** | 중단 5단계, 재시작 | `PUT /internal/v1/projects/{projectId}/execution` `{ env, running }`(204). 그 환경 주소가 가리키는 release의 `values.yaml`에 `replicas: 0`을 적고(정지) 지움(재개, 앱 차트 기본값 1). 이미지·주소는 그대로. 승격 직후처럼 두 환경이 같은 release면 함께 멈춤. 정적 앱·주소 없는 환경은 할 일 없이 성공. 앱 차트의 `replicas` 값은 배포 정의 저장소 MR(gscode-deploy-manifests !6). 확인용 주소를 다시 켤 때는 마지막으로 정상 기동한 release로 띄움(S15P31A406-398) |
| 실패한 release 정리 | **구현됨(S15P31A406-399)** | OPS-21 | `POST /internal/v1/projects/{projectId}/dev-release/revert`(팀 INT-13). 확인용 주소를 마지막으로 정상 기동한 release로 되돌리고 `{ revertedFrom, revertedTo }`(200). 거절은 409(ERR-DEP-15·16·13·08·03, ERR-SVC-01) |
| 재시작 전 점검·기동 실패 감지 | **구현됨(S15P31A406-398)** | 재시작 시작 전, 기동 확인 | `GET /internal/v1/projects/{projectId}/restart-check`(띄울 수 없는 환경의 이유와 할 일), `GET /internal/v1/projects/{projectId}/startup-failure?env=&since=`(기동 실패 원인). 배포 플랫폼 INT-07·08 |
| 런타임 상태 조회 | **만들지 않음**(10/28) | 정합화 | 서빙 전환을 인증 서버가 맡으므로 서빙 정합화가 필요 없음. 운영 관리의 서빙 정합화도 없앰(S15P31A406-237) |
| 자원 제거 | **구현됨(S15P31A406-237)**, 비활성 앱도 받게 바꿈(S15P31A406-373) | 최종 정리(9.3.14) | `DELETE /internal/v1/projects/{projectId}/resources`(204, 팀 INT-04). 프로젝트 삭제와 같은 `AppResourceService`로 앱 디렉터리(두 환경의 pod·주소), 정적 앱 파일, 앱 환경 변수를 한 번에 지움. 데이터·이미지·저장소는 남김. 최종 정리 때 앱이 이미 `DISPOSED`이므로 비활성 앱도 지움(없는 앱만 404) |
| 재배포 | **만들지 않음**(정리 2단계, [ADR 0033](../docs/wiki/02-architecture/adr/0033-two-stage-inactive-cleanup.md)) | — | 백업 복구(LC-04)는 비활성화 때 실행 자원을 남겨 두어 재시작(OPS-07)으로 돌아가므로 필요 없음 |
| 앱 백업 실행 | **없음**(볼륨이 정해지면, 10/28 확인) | `FE_BE_DB` 비활성화 3단계 | 지금 앱 차트에 데이터 볼륨이 없어 pod 안 DB는 중단(pod 0개) 때 사라짐. 볼륨을 두기로 하면 비활성화 때 볼륨에서 덤프하는 방법을 그때 정함(기능 명세 미결 13) |
| 데이터 볼륨·설정 삭제 | **없음**(지울 것 없음, 10/28 확인) | 비활성화(데이터 볼륨), 최종 정리(설정) | 지금 앱 차트에 데이터 볼륨과 앱 설정·비밀정보가 없음. 생기면 그때 정함 |
| 배포 거부 규칙 | **구현됨(S15P31A406-318)** | — | `STOPPED` 이후·진행 중 작업이 있는 앱의 DEP-01(개발 배포)·DEP-02(공개 심사 요청)·APR-03(공개 승인)을 409 `ERR-SVC-01`로 거부. 승인은 `app.status`를 `OPERATING`으로 바꾸므로 앱 행 잠금 안에서 확인(앱 → 요청 순서로 잠금). 진행 중 여부는 공유 DB 함수 `ops_app_current_operation`(인증 서버와 같은 기준). 보완 요청은 받음 S15P31A406-399부터 중단을 마친(`STOPPED`) 앱은 거부하지 않음: 확인용 배포는 확인용 주소만 다시 띄우고, 공개 승인은 새 버전으로 다시 운영(`OPERATING`, 사용 기한 + 30일, 데이터 권한 재부여). 진행 중 작업·보관(`ARCHIVED`)만 409 |

ADR 0011(제안)이 채택되면 Helm release가 배포 단위가 되므로, 위 런타임 제어 API의 `env` 파라미터는 "그 앱의 모든 pod"를 다루는 앱 단위로 바꿉니다(기능 명세 미결 17).

`/internal/**`은 내부 호출 전용이고 ALB 밖에 노출하지 않습니다. 모든 내부 API는 같은 요청을 두 번 받아도 안전해야 합니다(멱등). 운영 관리는 인증 서버가 발급한 내부 호출 JWT(용도 `OPS_DEPLOYMENT_INTERNAL`, ADR 0021)를 `Authorization: Bearer`로 보냅니다(설정 `OPS_DEPLOYMENT_INTERNAL_TOKEN`, 배포 플랫폼 주소는 `DEPLOYMENT_BASE_URL`).

## 팀 문서와 맞출 점

팀 문서(`docs/wiki`)는 아직 이 명세를 반영하지 않았습니다. 반영 전까지 ops 구현은 이 문서를 따릅니다.

### 협의 사항

팀 합의가 필요한 것만 모았고, 각 행에는 이 명세가 제안하는 안 하나만 적습니다. 합의되면 "고칠 곳"을 고치고 행을 지웁니다.

| # | 사안 | 제안 | 근거 | 고칠 곳 |
| --- | --- | --- | --- | --- |
| 2 | 복구 대상 | 중지(`STOPPED`)는 OPS-07 재시작으로 되돌림. 보관 복구(LC-04)는 비활성 앱의 백업 복구로 바꿈: 백업 삭제일 전날까지 관리자가 LC-04로 복구하면 중단(`STOPPED`)으로 돌아감(10/29, S15P31A406-373) | 1에 따라 보관이 없음 | 팀 API LC-04, 팀 기능 명세 #127 |
| 3 | 사용 기간 연장 | 1회에 90일, 횟수 제한 없음. 담당자는 자기 앱이 비활성일 때, 관리자는 언제든 대리 연장(LC-02·LC-05) | 담당자 부재(휴가·퇴사) 때 관리자가 정리를 막을 수 있어야 함 | 팀 API LC-02 권한, 팀 기능 명세 #135 |
| 4 | 비활성 기준 | 실사용자 접속이 30일 없고 연장 기한도 지난 가동 앱. 관리자·승인자 접속과 헬스체크는 빼고, 심사 중인 앱은 판정에서 뺌(기능 명세 0.2) | 운영자가 확인차 접속해도 비활성이 풀리지 않아야 함 | 팀 용어집 "비활성 서비스" |
| 6 | 조회 권한 | 운영 관리 화면과 관리 조회(OPS-01·09·10·11, LC-01)는 관리자만 봄(S15P31A406-262). 승인자는 앱 단위 조회(OPS-02~05)만, 담당자는 자기 앱의 헬스·오류(OPS-02·04)만 봄 | 운영 플랫폼은 관리자 외에는 쓰지 않음(S15P31A406-262). 담당자 권한은 기능 명세 0.6 | 팀 API OPS-01~05 권한 |
| 7 | 리소스 한도(#121)·감사 로그(#120) | 요구사항 목록에는 선택으로 두고 이번 범위에서 구현하지 않음(501). ops 행위 기록은 `lifecycle_event` | 한도 변경은 GitOps 값 변경이라 배포 플랫폼 소관 | 팀 API OPS-08·AUDIT-01 비고 |
| 8 | 배포 플랫폼 내부 API | "다른 모듈에 필요한 API"의 내부 API 10개(배포 정보, 반려 내부 경로(지금은 심사 취소 내부 경로, S15P31A406-289), 서빙 전환, 실행 정지·재개, 런타임 조회, 자원 제거, 재배포, 앱 백업, 데이터 볼륨 삭제, 설정 삭제)와 배포 거부 규칙(공개 승인 포함)을 배포 플랫폼 명세에 넣음 | ops가 Argo CD 관리 자원을 직접 바꾸지 않음. 승인과 ops 중지가 겹치면 중지 중인 앱이 운영 중이 됨 | 배포 플랫폼 명세(기능 명세 미결 11, S15P31A406-237) |
| 10 | 앱 타입 | ADR 0005를 채택하고 템플릿 `type`을 팀 ERD `app.type`에 대응(`frontend` → `STATIC_WEBSITE`, `fullstack` → `FE_BE_DB`) | 앱 타입마다 헬스·백업·자원 제거 방식이 다름. 정적 앱이 S3·CloudFront로 가도 고객 요구 스택의 Nginx(Web Server·Reverse Proxy)는 배포 포털과 운영 관리 프론트 서빙에 써서 충족 | ADR 0005, 템플릿 `gscode.yaml`(기능 명세 미결 16) |
| 11 | ERD | 팀 ERD와 ops `schema.sql`에 ops 전용 테이블 `lifecycle_event`, `app_health`를 넣음. 접속 집계 테이블은 두지 않음 | `lifecycle_event`는 상태 판정·처리 이력, `app_health`는 여러 인스턴스가 헬스를 함께 보기 위함. 접속은 팀 공통 접속 기록 테이블(`app_daily_access`, 10/23)에서 매번 다시 계산. 팀 ERD 10/19판에서 `lifecycle_event`가 빠짐 | 팀 ERD, ops `schema.sql`·`erd.md`(기능 명세 미결 10). `app.type` 등 동기화는 S15P31A406-145 |
| 12 | 부서 정보 | 검증된 OIDC name을 이름(사번)/부서로 파싱해 `member`에 저장 | 목록 부서 필터·`owner.department`에 저장된 값 사용(이전 회원은 NULL) | S15P31A406-316·DB 변경 0013에서 확정 |
| 13 | 운영 화면 OPS-03 | "재알림" 버튼은 두지 않음. 알림은 배치가 한 번 보내고, 다시 보내려면 연장·재시작으로 주기를 새로 시작 | 알림 주기를 `lifecycle_event` 하나로 판정 | 팀 화면 설계 OPS-03 |
| 14 | ADR 0011 승격 뒤 개발 주소 | 다음 개발 배포 전까지 비워 둠(`develop_image_name` = `NULL`) | 같은 pod를 개발·공개 두 환경으로 검사·집계하지 않아 헬스·지표·알림이 단순해짐 | ADR 0011 미결(기능 명세 미결 17) |
| 15 | 중지 안내 화면(COM-04) | **결정(10/28)**: 인증 서버가 맡음. 인증 서버가 `STOPPED`·`ARCHIVED` 앱과 중지 진행 중인 앱(`lifecycle_event`의 `STOP_STARTED` 뒤 결과 없음)에 COM-04를 보여 줌. 배포 플랫폼 서빙 전환 API는 두지 않음 | ADR 0011에서 인증 서버가 이미 `app.status`로 공개 주소를 여닫음. 내부 API 하나와 서빙 상태 정합화가 줄어듦 | ADR 0011, 인증 서버(기능 명세 미결 18) |

### 팀 API 명세 반영 대응표

경로와 ID는 팀 명세와 같습니다. 위 협의와 별개로, 팀 API 명세에 그대로 옮기면 되는 차이입니다.

| ID | 현재 팀 명세 | 반영할 내용 |
| --- | --- | --- |
| OPS-01 | `GET /admin/services?status&ownerId&page&size` | 필터 추가(`type`·`reviewing`·`inactive`·`health`·`department`·`keyword`), `sort` |
| OPS-03·04·05 | `?range` | `env` 추가. OPS-03은 백엔드가 있는 앱만(그 외 400) |
| OPS-06 | `POST /services/{projectId}/stop`, "서비스 DB를 S3에 백업" | 본문 `reason` 필수, 응답 202. 중지는 백업하지 않음(폐기 직전에 백업, 협의 1) |
| OPS-07 | `POST /services/{projectId}/restart` | 응답 202 |
| LC-04 | `POST /admin/services/{projectId}/restore`, "두지 않음" | 경로는 그대로 두고 비활성 앱의 백업 복구로 다시 둠(협의 2), 응답 202 |
| LC-01 | `GET /admin/services/inactive?page&size` | 경로 `GET /admin/services/lifecycle?stage&page&size`(중지·폐기 단계 포함) |
| OPS-09~13, LC-05 | 없음 | 신규 |
| NOTI-01 | 응답 필드가 Notion에만 있음 | 위 [NOTI-01](#noti-01-내-알림-목록)의 응답 필드(`unreadCount` 포함) |
| NOTI-04 | 없음 | 신규(관리자 테스트 알림 발송) |
| NOTI-05 | 없음 | 신규(관리자 알림 발송, S15P31A406-497), 팀 API 명세 「알림」에 반영함 |
| OPS-14 | 없음(POLICY-01·02는 체크리스트·차단 등급 등 다른 항목) | 신규, 팀 API 명세 「운영 관리」에 반영함(S15P31A406-263). OPS-15~19는 지움(S15P31A406-437) |
| `ERR-SVC-02` | 400 | 409(반영함, S15P31A406-213) |


회원 프로필(S15P31A406-316, DB 변경 0013): 담당자 응답과 OPS-13은 employeeNo·department를 포함합니다. 이전 회원의 두 값은 NULL일 수 있습니다. 회원 검색은 이름·사번·부서·이메일이며 담당자 변경과 알림 대상은 계속 memberId로 지정합니다.

### LC-03 앱 영구 삭제 (현재 계약)

`DELETE /api/v1/admin/services/{projectId}`. 관리자만 요청하며 본문 `{ "reason": "업무 종료" }`은 공백 불가·최대 500자입니다. 중단 앱(이전 보관 `ARCHIVED` 포함)의 최종 삭제를 비동기로 시작하고 기존 `OperationStartedResponse`(`operation: DISPOSE`, `status: IN_PROGRESS`)와 202를 반환합니다. 가동 중·진행 중 작업이거나 이전 비활성(`DISPOSED`) 앱이면 409 ERR-SVC-01(이전 비활성 앱은 복구 기한에 정리 배치가 지움), 앱 없음은 404 ERR-PROJ-01, 담당자·승인자는 403입니다. 상세 `allowedActions`의 `DELETE`로 버튼을 표시합니다.

OPS-06은 백업·검증 후 Pod·DB를 회수하고 `STOPPED`에 중단 백업 키를 남깁니다. OPS-07은 DB 공간 확보·복원 후 기존 digest로 실행합니다. DB 복원 시간은 기동 유예에 포함하지 않으며 최초 `EXECUTION_RESUMED`부터 기동을 기다립니다. 성공 커밋 후 중단 백업 삭제가 실패하면 다음 정리 주기에 재시도하고 `BACKUP_DELETED`로 완료를 기록합니다. 두 이벤트는 작업 시작·완료 판정에서 제외합니다.

`failedStep`에 `QUIESCE`(실행 정지 반영·쓰기 차단)를 추가합니다. 최종 삭제 진행은 `DELETE_RESOURCES`입니다. 기존 응답 타입은 유지하며 `RESTART`의 화면 이름은 복구, `DISPOSE`는 삭제입니다. `latestBackup.createdAt`은 백업을 기록한 이벤트 시각이고, 삭제가 끝난 백업은 현재 백업에서 제외합니다.

#### 다른 모듈에 필요한 API (현재 계약)

운영 관리 서비스 토큰과 `X-Operation-Id: <현재 시작 이벤트 ID>`를 함께 보냅니다. 서버는 작업 종류·시작 ID를 검증합니다. 기존 INT-03 실행 변경과 INT-05 심사 취소는 본문의 `operationId`로 같은 검증을 합니다. 진행 중 작업이 있으면 ID 없는 호출도 거절합니다.

| ID | Method | 경로 | 본문 | 성공 |
| --- | --- | --- | --- | --- |
| INT-09 | POST | `/internal/v1/projects/{projectId}/quiesce` | 없음 | 204 |
| INT-10 | POST | `/internal/v1/projects/{projectId}/database/delete` | `{backupKey}`. ACTIVE DB가 있으면 이번 작업의 `stopped/{projectId}/{operationId}.dump` 필수 | 204 |
| INT-11 | POST | `/internal/v1/projects/{projectId}/database/restore` | `{backupKey}` 필수 | 204 |
| INT-12 | DELETE | `/internal/v1/projects/{projectId}/purge` | 없음 | 204 |

대상 없음은 404, 입력 누락은 400, 이전 작업·다른 작업 ID는 409 ERR-SVC-01입니다. 외부 단계 실패는 성공으로 처리하지 않으며 운영 관리 절차가 재시도·실패로 기록합니다. 앞 단계가 아직 반영되지 않은 대기(INT-09의 확인용 배포 진행·Argo CD 실행 정지 미반영, INT-12의 Argo CD 자원 제거·Namespace 삭제 진행)는 409 ERR-SVC-05이고 `fields`의 `state`에 이유가 옵니다. 운영 관리는 이 응답을 대기로 보고 단계 로그를 WARN 한 줄(appId·이유, 스택 없음)로 남긴 뒤 다른 실패와 같은 간격으로 다시 시도합니다. 그 밖의 409·5xx는 ERROR와 스택으로 남깁니다(S15P31A406-501). 복구·삭제 내부 호출은 덤프 검증 시간을 고려해 읽기 제한 12분입니다. 실제 삭제의 GitLab 지연 정책은 서버 설정을 따릅니다.

## 2026-11-04 Lifecycle 안전성 보완

현재 계약은 ADR 0051·DB 변경 0026를 따릅니다. 접속 0건은 정상이며 인증 수집기 점검 증거로 보류 여부를 판단합니다. 예고 뒤 접속은 일시로 비교하고 심사 시작도 기존 예고를 초기화합니다. 중단 앱 담당 변경을 허용하며 진행 중 작업과는 배타적입니다. DB 복원 잠금 충돌은 재시도하고, 권한 복원은 실행 전에 완료합니다. 재시작 실패 시 헬스 기록을 지웁니다. 공개 승인으로 복구한 백업과 PROJ-09 삭제 리소스도 정리합니다.

일반 예고 수신자는 담당자이며 퇴사 시 관리자에게 돌립니다(S15P31A406-444). 복구 권한이 관리자에게만 있는 이전 DISPOSED 앱의 삭제 예고는 관리자도 받고, 확인용 배포 대신 기한 전 관리자 백업 복구를 안내합니다. 중단 앱의 복구는 기존대로 확인용 배포·공개 요청 또는 관리자 재시작을 사용합니다.
