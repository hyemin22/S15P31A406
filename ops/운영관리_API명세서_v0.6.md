# 운영 관리 API 명세서 v0.6

2026-10-19 · [운영 관리 기능 명세서 v0.6](운영관리_기능명세서_v0.6.md) 기준

운영 관리 기능 명세서 v0.6을 구현하는 API 16개입니다. 팀 API 명세의 OPS·LC ID를 이어쓰고, 새 API는 뒤 번호를 붙였습니다. 경로와 식별자는 기능 명세서를 따라 `/admin/apps`·`appId`로 썼고, 팀 명세(`/services`·`projectId`)와 하나로 맞출지는 미결 2입니다.

## 공통 규칙

| 항목 | 규칙 |
| --- | --- |
| 기본 경로 | `/api/v1`. 관리자·승인자 전용은 `/api/v1/admin/apps/**`, 담당자도 쓰는 API는 `/api/v1/apps/{appId}/**` |
| 인증 | SSO 플랫폼 토큰 또는 개인 액세스 토큰을 `Authorization: Bearer`로 전달. MCP 도구는 개인 액세스 토큰 |
| 권한 표기 | 관리자(`ADMIN`) · 승인자(`REVIEWER`) · 담당자(그 앱의 `owner_id`). 서버 공통 인터셉터가 검사 |
| 성공 응답 | 단건 `{ "data": {…} }`, 페이징 목록 `{ "data": […], "page": 1, "totalCount": 42 }`(`page`는 1부터, `size` 기본 20 · 최대 100) |
| 오류 응답 | `{ "error": { "code", "message", "traceId", "fields"? } }`. `fields`는 검증 실패에만 |
| 필드 | camelCase. ID는 숫자 `{자원}Id`. 일시는 ISO 8601 + `+09:00`, 날짜만은 `2026-10-19`(KST). 값이 없으면 생략하지 않고 `null` |
| 비동기 작업 | 종료·재시작·보관·복구는 `*_STARTED`를 기록하고 곧바로 202. 진행·결과는 OPS-10 상세의 `currentOperation`·`lastOperation`으로 확인 |
| 다른 작업 진행 중 | 같은 앱에 작업이 진행 중이면 모든 쓰기 API가 409 `ERR-SVC-01` |

**202 응답 본문** (OPS-06, OPS-07, LC-03, LC-04 공통)

```json
{ "data": { "appId": 12, "operation": "STOP", "status": "IN_PROGRESS", "eventId": 341, "startedAt": "2026-10-19T14:02:11+09:00" } }
```

### 열거형

| 이름 | 값 | 뜻 |
| --- | --- | --- |
| `AppStatus` | `DEVELOPING` `OPERATING` `STOPPED` `ARCHIVED` `DISPOSED` | 저장 상태(0.1) |
| `Env` | `DEV` `PROD` | 환경 |
| `Health` | `STARTING` `HEALTHY` `UNHEALTHY` `UNKNOWN` `NOT_APPLICABLE` | 기동 중 · 정상 · 장애 · 확인 불가 · 해당 없음(이미지 없음, `STOPPED` 이후) |
| `Operation` | `STOP` `RESTART` `ARCHIVE` `RESTORE` `DISPOSE` | 비동기 작업 종류 |
| `OperationStatus` | `IN_PROGRESS` `SUCCEEDED` `FAILED` | 작업 결과 |
| `Stage` | `ACTIVE` `INACTIVE` `STOPPED` `ARCHIVED` `DISPOSED` | 정리 단계. `ACTIVE`·`INACTIVE`는 가동 상태에서 계산 |
| `EventType` | 0.3의 `lifecycle_event.event_type` 값 그대로 | 처리 이력 |
| `Action` | `STOP` `RESTART` `ARCHIVE` `RESTORE` `EXTEND` `CHANGE_OWNER` | 요청한 사람이 지금 할 수 있는 동작 |

## API 목록

| ID | 이름 | Method | URL | 권한 | 기능 명세 | 비고 |
| --- | --- | --- | --- | --- | --- | --- |
| OPS-09 | 운영 현황 요약 | GET | `/api/v1/admin/apps/summary` | 관리자, 승인자 | 9.1.1 | 신규 |
| OPS-01 | 앱 목록 | GET | `/api/v1/admin/apps?status=&reviewing=&inactive=&health=&ownerId=&department=&keyword=&sort=&page=&size=` | 관리자, 승인자 | 9.1.2 | 필터 확장 |
| OPS-10 | 앱 상세 | GET | `/api/v1/admin/apps/{appId}` | 관리자, 승인자 | 9.1.3 | 신규 |
| OPS-11 | 처리 이력 | GET | `/api/v1/admin/apps/{appId}/events?page=&size=` | 관리자, 승인자 | 9.1.3 | 신규 |
| OPS-02 | 헬스 조회 | GET | `/api/v1/apps/{appId}/health` | 관리자, 승인자, 담당자 | 9.1.4 | MCP `get_service_health` |
| OPS-03 | CPU·메모리 | GET | `/api/v1/admin/apps/{appId}/metrics?env=&range=` | 관리자, 승인자 | 9.1.6 | 담당자 권한 제외 |
| OPS-04 | 오류 | GET | `/api/v1/apps/{appId}/errors?env=&range=` | 관리자, 승인자, 담당자 | 9.1.7 | MCP `get_service_errors` |
| OPS-05 | 활용도 | GET | `/api/v1/admin/apps/{appId}/usage?env=&range=` | 관리자, 승인자 | 9.2.2 | 담당자 권한 제외 |
| OPS-12 | 담당 현업자 변경 | PATCH | `/api/v1/admin/apps/{appId}/owner` | 관리자 | 9.1.8 | 신규. 내부에서 PROJ-06 호출 |
| OPS-06 | 수동 종료 | POST | `/api/v1/admin/apps/{appId}/stop` | 관리자 | 9.3.11 | 202 |
| OPS-07 | 재시작 | POST | `/api/v1/admin/apps/{appId}/restart` | 관리자 | 9.3.10 | 202 |
| LC-03 | 수동 보관 | POST | `/api/v1/admin/apps/{appId}/archive` | 관리자 | 9.3.11 | 202. 기존 "생명주기 전환" 재정의 |
| LC-04 | 보관 복구 | POST | `/api/v1/admin/apps/{appId}/restore` | 관리자 | 9.3.12 | 202 |
| LC-01 | 정리 현황 | GET | `/api/v1/admin/apps/lifecycle?stage=&page=&size=` | 관리자, 승인자 | 9.3.13 | 단계 파라미터 추가 |
| LC-02 | 사용 기간 연장 | POST | `/api/v1/apps/{appId}/extend` | 담당자, 관리자 | 9.3.4 | 200 |
| LC-05 | 연장 화면 조회 | GET | `/api/v1/apps/{appId}/extension` | 담당자, 관리자 | 9.3.4 | 신규. 배포 포털의 연장 화면용 |

- **구현하지 않는 팀 명세 API**: OPS-08(리소스 한도, #121)과 AUDIT-01(감사 로그, #120)은 범위 제외입니다. 호출하면 501 `ERR-COMMON-06`.
- **경로 충돌 없음**: `summary`, `lifecycle`은 문자열이고 `{appId}`는 숫자만 받습니다.
- **API가 아닌 기능**: 헬스체크(30초), 접속 집계(00:10), 정리 배치(00:30)의 알림·자동 종료·보관·폐기는 리더가 실행하는 내부 작업이라 API가 없습니다. 폐기는 수동 API도 없습니다.

## 관측 API

앱이 없으면 모두 404 `ERR-PROJ-01`입니다(오류 코드 절 참고). 401·403·500은 모든 API에 해당해 따로 적지 않습니다.

### OPS-09 운영 현황 요약

`GET /api/v1/admin/apps/summary` · 카드 5개의 앱 개수. 30초마다 호출합니다.

```json
{ "data": {
  "total": 42,
  "running": { "count": 30, "reviewing": 3 },
  "unhealthy": { "count": 2, "unknown": 1 },
  "inactive": 5,
  "stopped": { "count": 7, "stopped": 4, "archived": 3 },
  "checkedAt": "2026-10-19T14:02:00+09:00"
} }
```

- `total` = `DISPOSED` 제외 = `running.count` + `inactive` + `stopped.count`. `unhealthy`는 가동·비활성 앱 중 앱 단위 헬스가 `UNHEALTHY`인 수, `unhealthy.unknown`은 `UNKNOWN`인 수(`STARTING`·`NOT_APPLICABLE` 제외).

### OPS-01 앱 목록

`GET /api/v1/admin/apps`

| 쿼리 | 값 | 기본 |
| --- | --- | --- |
| `status` | `AppStatus`, 쉼표로 여러 개 | `DISPOSED` 제외 전부 |
| `reviewing` | `true`면 심사 중만 | — |
| `inactive` | `true`면 비활성만, `false`면 비활성 제외(가동 카드) | — |
| `health` | 앱 단위 `Health` | — |
| `ownerId` | 담당자 `memberId` | — |
| `department` | 부서 이름(출처 미결 6) | — |
| `keyword` | 앱 이름 부분 일치 | — |
| `sort` | `lastAccessedAt`(오래된 순, 없으면 맨 앞) 또는 `name`. CPU·메모리 정렬 없음 | `lastAccessedAt` |
| `page`, `size` | 1부터, 1~100 | 1, 20 |

```json
{ "data": [ {
  "appId": 12, "name": "데이터 API", "status": "OPERATING", "reviewing": false,
  "inactive": { "detectedOn": "2026-10-12", "notifiedOn": "2026-10-13", "respondUntil": "2026-10-20", "daysLeft": 1 },
  "currentOperation": null,
  "appHealth": "UNHEALTHY",
  "environments": [
    { "env": "PROD", "health": "UNHEALTHY", "cpuPercent": 91, "memoryPercent": 77 },
    { "env": "DEV", "health": "HEALTHY", "cpuPercent": null, "memoryPercent": null }
  ],
  "lastAccessedAt": "2026-09-11T23:59:59+09:00",
  "owner": { "memberId": 7, "name": "박민수", "employeeNo": "A12345", "department": null }
} ], "page": 1, "totalCount": 42 }
```

- `inactive`는 비활성이 아니면 `null`. 알림 전이면 `notifiedOn`·`respondUntil`·`daysLeft`가 `null`(화면에 "알림 대기").
- `cpuPercent`·`memoryPercent`는 5분 평균의 상한 대비 %. 메트릭 실패·`STOPPED` 이후는 `null`. Prometheus가 실패해도 목록은 200입니다.
- 오류: 허용값 밖 쿼리 400 `ERR-COMMON-01`.

### OPS-10 앱 상세

`GET /api/v1/admin/apps/{appId}`

```json
{ "data": {
  "appId": 12, "name": "데이터 API", "status": "STOPPED", "reviewing": false,
  "owner": { "memberId": 7, "name": "박민수", "employeeNo": "A12345", "department": null, "retired": false },
  "domain": "data-api.gscode.co.kr", "gitlabUrl": "gscode/data-api",
  "template": { "templateId": 2, "name": "Vue 3 + Spring Boot(Kotlin)" },
  "lastAccessedAt": "2026-09-11T23:59:59+09:00", "expiresAt": null, "createdAt": "2026-08-01T10:00:00+09:00",
  "environments": [
    { "env": "PROD", "image": "data-api:v3.2.1", "health": "NOT_APPLICABLE", "lastHealthyAt": "2026-10-18T09:00:00+09:00", "url": "https://data-api.gscode.co.kr", "lastDeployedAt": "2026-09-30T15:20:00+09:00" }
  ],
  "lifecycle": {
    "stage": "STOPPED", "enteredOn": "2026-10-19", "nextStageOn": "2026-11-18", "daysLeft": 30,
    "notifiedOn": null, "respondUntil": null,
    "latestBackup": { "key": "backup/12/20261019003105.dump", "createdAt": "2026-10-19T00:31:05+09:00" },
    "autoStopHalted": false
  },
  "currentOperation": null,
  "lastOperation": { "operation": "STOP", "status": "SUCCEEDED", "failedStep": null, "finishedAt": "2026-10-19T00:31:12+09:00" },
  "allowedActions": ["RESTART", "ARCHIVE"]
} }
```

- `lifecycle.stage`는 `ACTIVE`·`INACTIVE`·`STOPPED`·`ARCHIVED`·`DISPOSED`. `nextStageOn`은 응답 기한 / 보관 예정일(`S+30`) / 폐기 예정일(`A+60`) / 백업 삭제일(`P+90`), `ACTIVE`면 `null`.
- `currentOperation`은 진행 중이면 `{ "operation", "status": "IN_PROGRESS", "startedAt", "actor" }`, 없으면 `null`. 비동기 작업 후 이 필드를 폴링합니다(5초 권장).
- `allowedActions`는 상태(0.1)·진행 중 작업·요청자 역할을 반영한 값입니다. 승인자는 항상 빈 배열이고, 화면은 이 값으로 버튼을 그립니다.
- `lastDeployedAt`은 배포 플랫폼 DEP-11에서 가져오고, 실패하면 `null`(상세는 200).

### OPS-11 처리 이력

`GET /api/v1/admin/apps/{appId}/events?page=&size=` · 최신순 페이징.

```json
{ "data": [ { "eventId": 341, "type": "STOPPED", "actor": { "memberId": 1, "name": "박관리" }, "detail": "사유: 미사용 · 백업 backup/12/20261019003105.dump", "respondUntil": null, "createdAt": "2026-10-19T00:31:12+09:00" } ], "page": 1, "totalCount": 6 }
```

- 시스템이 기록한 이벤트는 `actor`가 `null`.

### OPS-02 헬스 조회

`GET /api/v1/apps/{appId}/health` · 관리자·승인자·담당자. MCP `get_service_health`가 같은 응답을 씁니다.

```json
{ "data": {
  "appId": 12, "appHealth": "UNHEALTHY",
  "environments": [ { "env": "PROD", "health": "UNHEALTHY", "consecutiveFailures": 4, "lastCheckedAt": "2026-10-19T14:02:00+09:00", "lastHealthyAt": "2026-10-19T13:59:30+09:00", "changedAt": "2026-10-19T14:00:30+09:00", "startingUntil": null } ]
} }
```

- `startingUntil`은 `STARTING`일 때 기동 유예(5분)가 끝나는 시각. 이미지가 없거나 `STOPPED` 이후인 환경은 `NOT_APPLICABLE`.

### OPS-03 CPU·메모리

`GET /api/v1/admin/apps/{appId}/metrics?env=PROD&range=24h` · `env` 필수(`DEV`·`PROD`), `range`는 `1h`·`24h`·`7d`(기본 `24h`, 점 간격 1분·5분·30분).

```json
{ "data": { "env": "PROD", "range": "24h", "limits": { "cpuMillicores": 500, "memoryMiB": 512 },
  "points": [ { "at": "2026-10-19T13:55:00+09:00", "cpuMillicores": 455, "memoryMiB": 394 }, { "at": "2026-10-19T14:00:00+09:00", "cpuMillicores": null, "memoryMiB": null } ] } }
```

- 데이터 없는 구간은 `null`. `STOPPED` 이후는 과거 구간만 있고 `limits`는 `null`.
- 오류: 앱에 없는 환경·허용값 밖 400 `ERR-COMMON-01`, Prometheus 실패 502 `ERR-COMMON-07`.

### OPS-04 오류

`GET /api/v1/apps/{appId}/errors?env=PROD&range=24h` · 관리자·승인자·담당자, 파라미터는 OPS-03과 같음. MCP `get_service_errors`.

```json
{ "data": { "env": "PROD", "range": "24h", "total5xx": 1356,
  "points": [ { "at": "2026-10-19T13:55:00+09:00", "count": 42 } ],
  "recentErrors": [ { "at": "2026-10-19T13:59:52+09:00", "pod": "data-api-prod-7c9f-x2k", "message": "GET /api/v1/sales upstream timeout" } ],
  "warnings": [] } }
```

- 건수(접근 로그)와 로그(앱 로그) 중 한쪽만 실패하면 200에 `warnings: [{ "source": "COUNTS" | "LOGS", "message" }]`, 실패한 쪽은 빈 배열. 둘 다 실패하면 502 `ERR-COMMON-07`.
- 정적 앱은 `recentErrors`가 항상 빈 배열입니다. `STOPPED` 이후도 같습니다.

### OPS-05 활용도

`GET /api/v1/admin/apps/{appId}/usage?range=30d` · `range`는 `7d`·`30d`·`90d`(기본 `30d`). `env`는 선택이고 생략하면 DEV·PROD 합산(맞출 점 2).

```json
{ "data": { "range": "30d", "env": null, "lastAccessedAt": "2026-10-18T23:59:59+09:00", "totalVisits": 4210, "totalUsers": 133,
  "days": [ { "date": "2026-10-18", "visitCount": 402, "userCount": 61 } ] } }
```

- 관리자·승인자 접속과 `userId` 없는 요청은 빠집니다(9.2.1). `totalUsers`는 기간 안의 서로 다른 사용자 수로, 일별 `userCount`의 합이 아닙니다.
- 오류: 허용값 밖 400 `ERR-COMMON-01`, Loki 실패 502 `ERR-COMMON-07`.

### OPS-12 담당 현업자 변경

`PATCH /api/v1/admin/apps/{appId}/owner` · 관리자. 화면은 후보를 USER-02(`/api/v1/users?keyword=`)로 검색합니다.

```json
요청  { "ownerId": 21 }
응답  { "data": { "appId": 12, "owner": { "memberId": 21, "name": "김철수", "employeeNo": "B54321", "department": null, "retired": false } } }
```

- 서버는 앱 행 잠금 안에서 상태·진행 중 작업을 확인하고 배포 플랫폼 PROJ-06을 호출한 뒤 `OWNER_CHANGED`를 기록하고 알림을 보냅니다.
- 오류: 현재 담당자와 같거나 퇴사자·없는 회원이면 400 `ERR-COMMON-01`(`fields: [{ "field": "ownerId", "reason" }]`), `STOPPED` 이후이거나 진행 중 409 `ERR-SVC-01`, PROJ-06 실패 502 `ERR-COMMON-07`(담당자는 바뀌지 않음).

## 정리 API

쓰기 API 4개(OPS-06, OPS-07, LC-03, LC-04)는 요청을 받으면 앱 행 잠금 안에서 전제 상태와 진행 중 작업을 확인하고 `*_STARTED`만 기록한 뒤 202를 돌려줍니다. 백업·Kubernetes·배포 플랫폼 실패는 HTTP 오류가 아니라 OPS-10의 `lastOperation.status = FAILED`와 `failedStep`으로 나타납니다.

| API | 전제 상태 | 본문 | 성공 시 상태 | 실패 시 |
| --- | --- | --- | --- | --- |
| OPS-06 수동 종료 | `DEVELOPING`·`OPERATING` | `{ "reason" }` 필수, 1~500자 | `STOPPED` | 상태 유지, `STOP_FAILED` |
| OPS-07 재시작 | `STOPPED` | 없음 | `OPERATING` 또는 `DEVELOPING` | `STOPPED` 유지, `RESTART_FAILED` |
| LC-03 수동 보관 | `STOPPED` | `{ "reason" }` 필수, 1~500자 | `ARCHIVED` | `STOPPED` 유지, `ARCHIVE_FAILED` |
| LC-04 보관 복구 | `ARCHIVED` | 없음 | `OPERATING` 또는 `DEVELOPING` | `ARCHIVED` 유지, `RESTORE_FAILED` |

- 네 API 공통 오류: 전제 상태가 아니거나 진행 중 409 `ERR-SVC-01`, `reason` 누락·500자 초과 400 `ERR-COMMON-01`, 승인자 403 `ERR-COMMON-03`.
- OPS-06은 심사 중이면 종료 절차 첫 단계에서 배포 플랫폼 반려 API를 호출합니다. 화면은 OPS-10의 `reviewing`으로 확인 창 문구를 고릅니다.
- `failedStep` 값: 종료는 `REJECT_REVIEW`·`PRECHECK`·`SCALE_DOWN`·`BACKUP`·`CONFIRM_TARGET`, 재시작·복구는 `SCALE_UP`·`REDEPLOY`·`STARTUP_TIMEOUT`, 보관은 `DELETE_RESOURCES`, 폐기는 `DELETE_DATABASE`·`TAG_BACKUP`.
- 종료의 권한 회수가 실패하면 `FAILED`가 아니라 `IN_PROGRESS`로 남아 그 단계부터 재시도합니다(기능 명세 9.3.6의 6단계).

### OPS-06 수동 종료

`POST /api/v1/admin/apps/{appId}/stop`

```json
요청  { "reason": "사용 부서 요청으로 종료" }
응답  202 { "data": { "appId": 12, "operation": "STOP", "status": "IN_PROGRESS", "eventId": 341, "startedAt": "2026-10-19T14:02:11+09:00" } }
```

### OPS-07 재시작

`POST /api/v1/admin/apps/{appId}/restart` · 본문 없음. 응답은 공통 202(`"operation": "RESTART"`). 기동 유예 5분을 포함해 완료까지 최대 약 5분 10초 걸립니다.

### LC-03 수동 보관

`POST /api/v1/admin/apps/{appId}/archive` · 본문 `{ "reason" }`. 팀 API 명세의 LC-03("서비스 생명주기 전환", body `action: STOP/ARCHIVE/DISPOSE`)을 이 API로 바꿉니다. STOP은 OPS-06, DISPOSE는 수동 API가 없습니다.

### LC-04 보관 복구

`POST /api/v1/admin/apps/{appId}/restore` · 본문 없음. 내부에서 배포 플랫폼 재배포 API를 환경마다 호출합니다.

### LC-01 정리 현황

`GET /api/v1/admin/apps/lifecycle?stage=INACTIVE&page=1&size=20` · `stage`는 `INACTIVE`·`STOPPED`·`ARCHIVED`·`DISPOSED`(기본 `INACTIVE`).

```json
{ "data": [ {
  "appId": 12, "name": "Legacy API", "environments": ["PROD"],
  "owner": { "memberId": 7, "name": "박민수", "employeeNo": "A12345", "department": null, "retired": false },
  "enteredOn": "2026-10-06", "notifiedOn": "2026-10-06", "nextStageOn": "2026-10-13", "daysLeft": 0,
  "currentOperation": null, "lastOperationFailed": false, "autoStopHalted": false
} ], "page": 1, "totalCount": 5 }
```

- `enteredOn` = 감지일 `D` / `S` / `A` / `P`, `nextStageOn` = 응답 기한 / `S+30` / `A+60` / `P+90`. 비활성인데 알림 전이면 `notifiedOn`·`nextStageOn`·`daysLeft`가 `null`("알림 대기").
- 정렬: `daysLeft` 적은 순(`null`은 뒤), `DISPOSED`는 `enteredOn` 최신순.
- 오류: 허용값 밖 `stage` 400 `ERR-COMMON-01`.

### LC-02 사용 기간 연장

`POST /api/v1/apps/{appId}/extend` · 담당자(자기 앱이 비활성일 때), 관리자(가동 중인 모든 앱). 본문 없음.

```json
응답  200 { "data": { "appId": 12, "expiresAt": "2027-01-17T14:02:11+09:00" } }
```

- 앱 행 잠금 안에서 처리하므로 00:30 배치와 겹쳐도 하나만 성공합니다. 자동 종료가 이미 시작됐으면 409입니다.
- 오류: 가동 상태가 아니거나 진행 중 409 `ERR-SVC-01`, 담당자인데 비활성이 아니면 409 `ERR-SVC-02`, 담당자·관리자가 아니면 403 `ERR-COMMON-03`.

### LC-05 연장 화면 조회

`GET /api/v1/apps/{appId}/extension` · 담당자·관리자. 알림 링크로 연 화면이 버튼과 안내 문구를 고르는 데 씁니다.

```json
{ "data": {
  "appId": 12, "name": "Legacy API", "status": "OPERATING",
  "lastAccessedAt": "2026-09-01T23:59:59+09:00", "respondUntil": "2026-10-13", "expiresAt": null,
  "extendable": false, "blockedReason": "STOPPING",
  "adminContact": "IT운영팀 · Teams 가이드 채널"
} }
```

- `blockedReason`: `null`(연장 가능) · `NOT_INACTIVE`(아직 비활성 아님) · `STOPPING`(종료 진행 중) · `STOPPED`(종료됨, 관리자에게 재시작 요청) · `OTHER_OPERATION`(다른 작업 진행 중). `STOPPED`는 `ARCHIVED`·`DISPOSED`도 포함합니다.
- `adminContact`는 서버 설정값입니다. 사내 주소·계정을 넣지 않습니다.

## 오류 코드

| 코드 | HTTP | 쓰는 경우 | 팀 명세 대비 |
| --- | --- | --- | --- |
| `ERR-COMMON-01` | 400 | 필수 값 누락, 형식 오류, 허용값 밖 쿼리, 담당 변경 대상 오류 | 같음 |
| `ERR-COMMON-02` | 401 | 미로그인, 토큰 확인 불가 | 같음 |
| `ERR-COMMON-03` | 403 | 역할 부족, 담당자 아님, 승인자의 쓰기 요청 | 같음 |
| `ERR-PROJ-01` | 404 | 앱 없음 | 같음(프로젝트 = 앱) |
| `ERR-COMMON-06` | 501 | OPS-08, AUDIT-01 호출 | 같음 |
| `ERR-COMMON-07` | 502 | Prometheus·Loki 조회 실패, PROJ-06 호출 실패 | 같음 |
| `ERR-SVC-01` | 409 | 전제 상태가 아님, 같은 앱에 다른 작업이 진행 중 | 의미 확장(진행 중 포함) |
| `ERR-SVC-02` | 409 | 담당자의 연장 요청인데 비활성이 아님 | **400 → 409로 변경** |

## 다른 모듈에 필요한 API

ops는 다른 모듈의 테이블을 고치지 않고 아래 API를 호출합니다(기능 명세 9.4.4). 없는 API 3개는 배포 플랫폼 명세에 추가해야 합니다.

| 필요한 기능 | 주인 | 팀 명세 | 쓰는 곳 | 제안 |
| --- | --- | --- | --- | --- |
| 담당 현업자 변경 | 배포 플랫폼 | PROJ-06 있음 | OPS-12 | 그대로 사용 |
| 회원 검색 | 인증·사용자 | USER-02 있음 | OPS-12 화면 | 퇴사자 제외 쿼리(`status=ACTIVE`) 추가 |
| 배포 이력 | 배포 플랫폼 | DEP-11 있음 | OPS-10 `lastDeployedAt` | 그대로 사용 |
| 심사 반려 | 배포 플랫폼 | **없음**(APR에는 승인·보완 요청만) | 종료 절차 2단계 | `POST /internal/projects/{projectId}/publish-requests/reject` `{ reason, actorId }` |
| 재배포 | 배포 플랫폼 | **없음** | LC-04 복구 | `POST /internal/projects/{projectId}/redeploy` `{ env }` |
| 날짜별 개발 배포 앱 | 배포 플랫폼 | **없음**(DEP-11은 앱별 조회) | 00:10 접속 집계 | `GET /internal/deployments/dev?date=2026-10-18` → `projectId` 목록 |
| 배포 거부 규칙 | 배포 플랫폼 | 없음 | — | `STOPPED` 이후·진행 중 작업이 있는 앱의 DEP-01·DEP-02를 409 `ERR-SVC-01`로 거부 |

`/internal/**`은 내부 호출 전용이고 ALB 밖에 노출하지 않습니다. 호출자 인증 방식은 아래 맞출 점 4입니다.

## 기능 명세서 v0.6과 맞출 점

API를 쓰면서 기능 명세서나 팀 API 명세를 고쳐야 하는 곳이 10개 나왔습니다.

| # | 내용 | 이 문서의 처리 | 고칠 곳 |
| --- | --- | --- | --- |
| 1 | 기능 명세서는 "앱 없음"에 `ERR-COMMON-04`를 쓰지만, 팀 명세에서 이 코드는 "Endpoint가 존재하지 않음" | 자원 없음은 도메인 코드 `ERR-PROJ-01` | 기능 명세서 오류 코드·9.1.3 |
| 2 | 9.1.3은 활용도 탭에 환경 토글이 있는데 9.2.2 응답에는 환경이 없음 | OPS-05에 `env` 선택 파라미터, 생략하면 합산 | 기능 명세서 9.2.2 |
| 3 | 종료 절차가 "배포 플랫폼의 반려 API"를 부르는데 팀 명세에 반려 API가 없음 | 내부 API 제안(위 표) | 배포 플랫폼 명세(미결 11) |
| 4 | PROJ-06·반려·재배포를 ops 서버가 부를 때의 인증이 없음. 배치는 요청한 사람이 없어 관리자 토큰을 넘길 수 없음 | 서비스 간 토큰(예: 내부 호출 전용 클라이언트 자격) + 본문의 `actorId` | 팀 API 명세 공통 규칙("내부" 권한 표기) |
| 5 | 팀 명세는 OPS-03·OPS-05를 소유자도 쓸 수 있는데, 기능 명세서 0.6은 현업자에게 헬스·오류만 허용 | 기능 명세서를 따름(관리자·승인자) | 팀 API 명세 OPS-03·OPS-05 권한 |
| 6 | 목록의 부서 필터와 `owner.department`는 출처가 없음(`member`에 부서 열 없음) | 파라미터·필드는 두고 값은 `null` | 미결 6 결정 후 |
| 7 | 9.2.1의 날짜별 "집계 성공" 표시를 어디에 저장하는지 없음. ERD 변경에는 `lifecycle_event`·`app_health`만 있고, `lifecycle_event`는 앱 단위라 날짜 기록에 맞지 않음 | API 영향 없음 | 기능 명세서 9.2.1·미결 10(예: `usage_aggregation(date, succeeded_at)` 테이블) |
| 8 | 0.5에서 미집계일이 있으면 알림·자동 종료가 멈추는데, 관리자가 화면에서 이를 알 방법이 없음(집계 실패 알림만 있음) | 미반영 | 9.1.1에 "자동 정리 중단" 표시 추가 제안. 반영하면 OPS-09에 `lifecycleHalted`(미집계일 목록) 추가 |
| 9 | 재시작·복구의 "데이터 권한 재부여"가 실패했을 때의 처리가 없음(종료의 회수 실패는 정의됨) | `failedStep`에 넣지 않음 | 기능 명세서 9.3.10·9.3.12. 제안: 종료와 같이 작업을 열어 두고 그 단계부터 재시도 |
| 10 | 9.1.1 "확인 불가 n개"가 앱 수인지 환경 수인지 불분명(정의는 "환경") | 앱 단위 헬스가 `UNKNOWN`인 앱 수 | 기능 명세서 9.1.1 |

### 팀 API 명세 수정 대응표

미결 2가 `/admin/apps`로 정해지면 팀 API 명세를 아래처럼 바꿉니다. `/services`로 정해지면 이 문서의 경로와 `appId`를 바꿉니다.

| ID | 현재 팀 명세 | 이 문서 |
| --- | --- | --- |
| OPS-01 | `GET /admin/services?status&ownerId&page&size` | `GET /admin/apps` + 필터 6개, `sort` |
| OPS-02 | `GET /services/{projectId}/health` | `GET /apps/{appId}/health` |
| OPS-03 | `GET /services/{projectId}/metrics?range` | `GET /admin/apps/{appId}/metrics?env&range`, 소유자 제외 |
| OPS-04 | `GET /services/{projectId}/errors?range` | `GET /apps/{appId}/errors?env&range` |
| OPS-05 | `GET /services/{projectId}/usage?range` | `GET /admin/apps/{appId}/usage?env&range`, 소유자 제외 |
| OPS-06 | `POST /services/{projectId}/stop` | `POST /admin/apps/{appId}/stop` + `reason`, 202 |
| OPS-07 | `POST /services/{projectId}/restart` | `POST /admin/apps/{appId}/restart`, 202 |
| OPS-08 | `PATCH /admin/services/{projectId}/resources` | 범위 제외(501) |
| LC-01 | `GET /admin/services/inactive` | `GET /admin/apps/lifecycle?stage` |
| LC-02 | `POST /services/{projectId}/extend`, 소유자 | `POST /apps/{appId}/extend`, 소유자·관리자 |
| LC-03 | `POST /admin/services/{projectId}/lifecycle` `action` | `POST /admin/apps/{appId}/archive` + `reason` |
| LC-04 | `POST /admin/services/{projectId}/restore` | `POST /admin/apps/{appId}/restore`, 202 |
| OPS-09~12, LC-05 | 없음 | 신규 |
