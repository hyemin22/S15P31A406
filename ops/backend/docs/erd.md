# ERD

> 운영 관리 백엔드가 쓰는 DB 스키마의 요약입니다. 팀 공통 설계 설명은 [팀 위키 ERD](../../../docs/wiki/02-architecture/erd.md)를 봅니다.
> DDL은 인증·배포·운영 관리 공통 원본 [`common/db/schema.sql`](../../../common/db/schema.sql) 하나이고, 이미 있는 DB에 적용할 변경 SQL은 [DB 변경 이력](../../../docs/wiki/02-architecture/db-changes/README.md)에 있습니다([ADR 0026](../../../docs/wiki/02-architecture/adr/0026-shared-db-schema-source-and-versioned-changes.md)). 이 문서에는 DDL을 옮기지 않고, 운영 관리 전용 테이블·함수의 쓰임만 적습니다.
> 엔티티나 스키마를 바꾸면 같은 MR에서 원본, 버전 문서, 이 문서를 함께 고칩니다([코드 컨벤션 §10](conventions/code.md#10-db-스키마)).

## 테이블 구성

| 영역 | 테이블 |
| --- | --- |
| 회원 | `member`, `notification` |
| 앱 기반 | `app`, `template`, `data_source`, `app_data_source` |
| 공개·심사 | `publish_request`, `publish_request_data_source` |
| 운영 관리 전용 | `lifecycle_event`, `app_health` ([아래 절](#운영-관리-전용-테이블)) |
| AI 도구 연결(인증 서버) | `agent_client_connection`. 운영 관리는 쓰지 않고 같은 DB라 스키마만 맞춥니다([팀 ERD](../../../docs/wiki/02-architecture/erd.md#ai-도구-연결-테이블)) |
| 즐겨찾기(배포 플랫폼) | `app_favorite`. 운영 관리는 쓰지 않고 같은 DB라 스키마만 맞춥니다. 회원·앱 행을 지우면 함께 지워집니다([팀 ERD](../../../docs/wiki/02-architecture/erd.md#app_favorite-앱-즐겨찾기)) |
| 거버넌스 RAG(배포 플랫폼) | `rag_chunk`와 `vector` 확장. 운영 관리는 쓰지 않고 같은 DB라 스키마만 맞춥니다([팀 ERD](../../../docs/wiki/02-architecture/erd.md#거버넌스-rag-테이블), [0023](../../../docs/wiki/02-architecture/db-changes/0023-2026-11-03-governance-rag.md)) |
| 접속 기록(인증 서버가 씀) | `app_daily_access`. 운영 관리가 읽어 접속 반영·수집 공백일·활용도를 계산하고, 정리 배치가 100일 지난 행을 지웁니다([팀 ERD](../../../docs/wiki/02-architecture/erd.md#접속-기록-테이블)) |

| ENUM 타입 | 값 |
| --- | --- |
| `app_type` | `STATIC_WEBSITE`, `FE_ONLY`, `FE_BE`, `FE_BE_DB` |
| `app_category` | `DASHBOARD`, `ETC` |
| `app_status` | `DEVELOPING`, `OPERATING`, `STOPPED`, `ARCHIVED`, `DISPOSED` |
| `data_source_target` | `ATHENA_TABLE`, `SHARED_RDBMS`, `OBJECT_STORAGE` |
| `data_source_permission` | `CREATE`, `READ`, `UPDATE`, `DELETE`, `PRIVATE_APP_TABLE` (`data_source.permission`은 이 타입의 배열) |
| `data_schema_format` | `JSON_SCHEMA`, `XSD`, `AVRO`, `OTHER` (`data_source.data_schema_format`, 0019). 운영 관리 백엔드는 읽지 않고 같은 DB라 스키마만 맞춥니다. 등록·수정은 배포 플랫폼 API(DS-02·03)가 합니다 |
| `member_role` | `DEVELOPER`, `REVIEWER`, `ADMIN` |
| `member_status` | `ACTIVE`, `INACTIVE` |
| `publish_request_status` | `PENDING`, `APPROVED`, `CHANGE_REQUIRED`, `REJECTED`, `CANCELED`, `PROMOTING`(승인 뒤 앱 DB 전환 중, 0010), `PROMOTION_FAILED`(승인되었으나 전환 실패로 거부됨, 0010) |
| `template_status` | `ACTIVE`, `DEPRECATED` |
| `ai_tool` | `CODEX`, `CLAUDE_CODE`, `ETC` (`agent_client_connection.tool`) |
| `lifecycle_event_type` | `OWNER_NOTIFIED`, `ADMIN_NOTIFIED`, `EXTENDED`, `OWNER_CHANGED`, `STOP_STARTED`, `STOPPED`, `STOP_FAILED`, `RESTART_STARTED`, `RESTARTED`, `RESTART_FAILED`, `ARCHIVE_STARTED`, `ARCHIVED`, `ARCHIVE_FAILED`, `RESTORE_STARTED`, `RESTORED`, `RESTORE_FAILED`, `DISPOSE_STARTED`, `DISPOSED`, `DISPOSE_FAILED`, `DISPOSE_NOTIFIED`(폐기 예고, 0006), `PURGED`(최종 정리, 0009), `BACKUP_DELETED`(복구 후 중단 백업 삭제, 0015), `EXECUTION_RESUMED`(최초 실행 재개 시각, 0015), `EXECUTION_STOPPED`(중단의 실행 정지 진행 표식, 0015) (운영 관리 전용) |
| `app_env` | `DEV`, `PROD` (`app_daily_access.env`, `app_health.env`) |
| `app_health_status` | `STARTING`, `HEALTHY`, `UNHEALTHY`, `UNKNOWN` (운영 관리 전용) |

## DDL (PostgreSQL 16)

공통 원본 [`common/db/schema.sql`](../../../common/db/schema.sql)을 봅니다. 운영 관리 전용 객체는 그 파일의 「운영 관리 전용」 두 절에 있고, 운영 RDS에는 [DB 변경 0002](../../../docs/wiki/02-architecture/db-changes/0002-2026-10-27-ops-objects.md)로 더합니다.

## 운영 관리 전용 테이블

운영 관리만 쓰고 기록하는 테이블입니다([기능 명세서](../../운영관리_기능명세서_v0.7.md) 0.3·0.7·9.1.4, 미결 10). 팀 위키 ERD에는 "운영 관리 전용 테이블" 절로 따로 적혀 있습니다.

| 테이블 | 용도 | 쓰는 규칙 |
| --- | --- | --- |
| `lifecycle_event` | 정리 단계 진입 시각(`S`·`A`·`P`), 수행자, 진행 중 작업, 처리 이력(OPS-11) | 행은 추가만 하고 수정·삭제하지 않습니다 |
| `app_health` | 앱·환경별 헬스 상태(OPS-02, 목록의 헬스 필터, 요약의 장애 수, 장애 알림 1회) | 헬스체크 배치가 30초마다 갱신합니다. 헬스체크하는 환경에만 행이 있습니다 |

- **백업 키**: 중단 때 만든 앱 DB 백업의 S3 키(`stopped/{앱 ID}/{작업 ID}.dump`)는 `STOPPED`(백업 뒤 실패하면 `STOP_FAILED`) 이벤트의 `backup_key`에 둡니다. 재시작이 성공하면 백업을 지우고 같은 키로 `BACKUP_DELETED`를 남깁니다. 이전 정책의 비활성 백업은 `DISPOSED`·`DISPOSE_FAILED`에 있습니다. 상세의 "백업"은 아직 지우지 않은 가장 최근 값입니다.
- **실패 단계**: `*_FAILED` 이벤트의 실패 단계 이름(API의 `failedStep`, 예: `BACKUP`)은 `failed_step`에, 원인 설명은 `detail`에 둡니다.
- **`NOT_APPLICABLE`은 저장하지 않습니다**: API의 `Health.NOT_APPLICABLE`(배포 없음, `STOPPED` 이후)은 `app`에서 계산합니다. 그 환경의 `app_health` 행이 없거나 앱이 `STOPPED` 이후면 `NOT_APPLICABLE`로 응답합니다.
- **조회 인덱스**: `(app_id, created_at)`으로 앱의 최신 이벤트, 진행 중 작업, 단계 진입 시각, 이력 페이징을 처리합니다.

## 운영 관리 전용: 정리 판정 함수

`lifecycle_event` 위에서 동작하는 함수와 트리거입니다([기능 명세서](../../운영관리_기능명세서_v0.7.md) 0.2·0.3·0.5·0.7). 판정 규칙은 이 함수들에만 두고, 목록·요약·상세·정리 현황·배치가 모두 같은 함수를 씁니다(9.3.1). 함수 본문은 공통 원본 [`common/db/schema.sql`](../../../common/db/schema.sql)의 "운영 관리 전용: 정리 판정" 부분이 기준이고, 본문을 바꾸면 버전 문서의 up에 `CREATE OR REPLACE FUNCTION`으로 적습니다.

| 대상 | 종류 | 설명 |
| --- | --- | --- |
| `lifecycle_event.failed_step` | 열 | 실패 단계 이름(API `failedStep`, 예: `BACKUP`). `*_FAILED`에만 있고 원인은 `detail` |
| `lifecycle_event_append_only` | 트리거 | `lifecycle_event`의 수정·삭제를 막습니다(추가만) |
| `ops_kst_date(at)` | 함수 | 시각을 KST 날짜로 자릅니다. 정리 판정의 날짜는 모두 이 함수를 씁니다 |
| `ops_lifecycle_operation(type)`, `ops_lifecycle_result(type)` | 함수 | 기록 종류를 작업(`STOP` 등)과 결과(`IN_PROGRESS`·`SUCCEEDED`·`FAILED`)로 바꿉니다 |
| `ops_app_running_operation(app_id)` | 함수 | 앱에 진행 중인 작업의 시작 기록(`*_STARTED` 행). 없으면 빈 결과. 실행기가 이 기록을 가져가 절차를 진행합니다 |
| `ops_app_current_operation(app_id)` | 함수 | 앱에 진행 중인 작업. 없으면 NULL. 배포 플랫폼도 앱 행을 잠근 뒤 이 함수로 개발 배포·공개 심사 요청·공개 승인을 거절할지 정합니다 |
| `ops_app_health_checked(app_id)` | 함수 | 지금 헬스체크 대상인지(기능 명세서 9.1.4). 백엔드가 있는 앱이고, 가동 중이면서 진행 중 작업이 없거나 재시작 작업 중이면 true(백업 복구는 중단으로 끝나 대상 아님). 헬스체크·헬스 조회(OPS-02)·목록·요약이 씁니다 |
| `ops_app_health(app_id)` | 함수 | 앱 단위 헬스(기능 명세서 0.4, API `Health`). 대상이 아니거나 배포가 없으면 `NOT_APPLICABLE`, 대상이면 PROD(없으면 DEV)의 `app_health`, 첫 검사 전이면 `STARTING`. 목록의 헬스 필터와 요약의 장애 수가 씁니다 |
| `ops_app_restorable(app_id)` | 함수 | 비활성 앱을 백업으로 복구할 수 있는지(기능 명세서 9.3.12). 정리 배치가 비활성화했고(`DISPOSED` 기록) 그 뒤 복구(`RESTORED`)·최종 정리(`PURGED`)가 없으면 true(복구한 뒤 배포 플랫폼에서 삭제한 앱은 false). 배포 플랫폼도 이 함수로 복구할 수 있는 앱의 이름·도메인을 다른 앱에 주지 않습니다 |
| `ops_app_lifecycle(today)` | 함수 | 앱별 파생 상태(심사 중, 미접속(중단 예고 대상), 감지일·예고일·중단 예정일, 관리자 알림 여부(이전 정책), 자동 중단 대상·자동 재시도 중단, 단계 진입일·다음 단계 예정일, 진행 중·직전 작업, 최근 백업, 백업 대상, 삭제 예고 대상, 복구 가능). `today`는 KST 날짜. 반환 열을 바꾸는 버전 문서는 `DROP FUNCTION` 뒤 `CREATE`합니다 |

- 헬스 판정(`ops_app_health_checked`, `ops_app_health`)은 `app_health`와 진행 중 작업으로 계산합니다. 헬스체크 대상 규칙을 바꾸면 이 두 함수만 고칩니다.
- 기록 순서는 `lifecycle_event_id`로 정합니다. 한 트랜잭션 안의 기록은 `created_at`이 같기 때문입니다.
- 작업 결과(성공·`*_FAILED`)는 시작 기록과 같은 수행자로 남깁니다(자동이면 NULL). 자동 중지 실패 횟수를 이 값으로 셉니다.
- 심사 중은 앱의 **가장 최근** 공개 요청으로 판정합니다(승인 대기, 승인 뒤 앱 DB 전환 중(`PROMOTING`), 또는 보완 요청 후 30일 이내).
- 백업 대상(`backup_target`)은 「앱 전용 DB」(`SHARED_RDBMS` + `PRIVATE_APP_TABLE`) 데이터 소스가 있고 공개 DB(`app_database`의 `PROD`·`ACTIVE` 행)가 있으면 `APP_DB`입니다([ADR 0035](../../../docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 11절, [0010](../../../docs/wiki/02-architecture/db-changes/0010-2026-10-29-app-database.md)). 그 밖에는 운영 관리가 `APP_DB`로 옮길 때까지(S15P31A406-350) 이전 판정으로, 테이블명(`key`)이 있는 앱 전용 테이블이 있으면 `SHARED_DB_TABLES`, 아니면 `NONE`입니다. 테이블명 없는 권한과 `FE_BE_DB`(pod 안 DB)는 백업할 데이터가 없어 `NONE`입니다([0011](../../../docs/wiki/02-architecture/db-changes/0011-2026-10-29-backup-target-keyless-tables.md)). `POD_DB`는 지금 나오지 않습니다.

## 회원 프로필 저장(S15P31A406-316)

검증된 OIDC `name`은 `이름(사번)/부서` 형식이며 이를 파싱해 `member.name`·`employee_no`·`department`에 각각 저장합니다(S15P31A406-316, DB 변경 0013). 별도 `employeeNo`·부서 클레임은 요구하지 않습니다. 회원은 `<tid>:<oid>`로 식별하며 사번·이메일·이름으로 계정을 합치지 않습니다. 개발용 Entra의 표시 이름도 `이름(SSAFY 학번)/SSAFY 프로젝트`로 맞춥니다. 이전 회원은 부서·사번이 NULL일 수 있고, 재로그인하면 같은 회원 ID·역할·담당 관계를 유지한 채 파싱한 프로필을 갱신합니다. 적용·복구 SQL과 상태는 [DB 변경 0013](../../../docs/wiki/02-architecture/db-changes/0013-2026-10-29-member-profile-from-display-name.md)을 따릅니다.

### 2026-10-30 Lifecycle 변경(0015)

새 정책은 미접속 30일 중단·중단 90일 뒤 삭제이고, 중단·삭제 모두 7일 전에 담당자와 관리자에게 알린 뒤 알림 7일 뒤보다 앞당기지 않습니다. 중단은 앱 DB를 `stopped/`로 백업한 뒤 지우고 정의·이미지·설정을 보존합니다. 재시작(RESTART)은 DB를 복원한 뒤 같은 이미지로 실행하고, 성공하면 중단 백업을 지운 뒤 `BACKUP_DELETED`를 남깁니다. `EXECUTION_RESUMED`는 재시작의 최초 실행 재개 시각(리더가 바뀌어도 기동 기한을 늘리지 않음), `EXECUTION_STOPPED`는 중단의 실행 정지 진행 표식(다시 실행해도 이미 멈춘 앱을 실패로 닫지 않음)입니다. 최종 삭제는 `DISPOSED`와 `PURGED`를 함께 기록하므로 복구할 수 없습니다. 새 테이블·컬럼은 없고 이벤트 열거형과 `ops_app_lifecycle` 판정만 바뀝니다. 운영 적용 상태는 [DB 변경 0015](../../../docs/wiki/02-architecture/db-changes/0015-2026-10-30-stop-backup-delete.md)를 따릅니다. 중단 중 확인용 배포를 하면 삭제 기준일이 중단일과 그 배포일(`app.last_accessed_at`) 중 늦은 날이 됩니다([DB 변경 0016](../../../docs/wiki/02-architecture/db-changes/0016-2026-11-02-stopped-app-redeploy-dispose-date.md), S15P31A406-399).

## 2026-11-04 Lifecycle 안전성(DB 변경 0026)

| 테이블 | 키·열 | 의미 |
| --- | --- | --- |
| `access_collection_sample` | `checked_at` PK(timestamptz), `healthy` boolean | 인증 수집기의 분 단위 점검 증거. 트래픽·개인정보를 넣지 않음 |
| `app_db_recovery` | `app_id` PK/FK → app, `unlock_needed`, `notified_at`, `created_at` | 실패한 쓰기 잠금 해제·이전 DB 백업 재시도와 중복 알림 방지 |

`ops_access_collection_gaps(timestamptz)`는 실제 점검 실패·5분 초과 공백을 반환합니다. `ops_app_lifecycle(date)`는 접속 일시·심사 시작 일시로 예고를 무효화합니다. 운영 적용은 DB 변경 0026의 up/down SQL을 따릅니다.
