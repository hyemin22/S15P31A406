# ERD

> 상태: **초안** (2026-10-27, [`common/db/schema.sql`](../../../common/db/schema.sql)과 DB Studio ERD 동기화, [0003](db-changes/0003-2026-10-27-app-thumbnail.md) `app.thumbnail_key`, [0004](db-changes/0004-2026-10-27-app-develop-deploy-status.md) `app.develop_deploy_status`·`app.develop_deployment_id`, [0005](db-changes/0005-2026-10-27-app-favorite.md) `app_favorite`, [0010](db-changes/0010-2026-10-29-app-database.md) 앱 전용 DB(`app_database`·`app_sql_audit`, 공개 승인 전환 상태), [0012](db-changes/0012-2026-10-29-app-develop-deploy-db-step.md) `app.develop_deploy_db_step`·`app.develop_deploy_error`, [0014](db-changes/0014-2026-11-02-app-develop-healthy-deployment.md) `app.develop_healthy_deployment_id`, [0017](db-changes/0017-2026-11-02-publish-access-scope.md) 공개 범위(`publish_request.access_company_wide`·`publish_request_access_department`·`publish_request_access_member`), [0018](db-changes/0018-2026-11-02-app-access-scope-functions.md) 공개 범위 판정 함수(`app_access_publish_request`·`app_access_allowed`), [0020](db-changes/0020-2026-11-03-app-rollback.md) 공개 버전 롤백(`app_rollback`), [0021](db-changes/0021-2026-11-03-inquiry.md) 문의 게시판(`inquiry`·`inquiry_reply`), [0022](db-changes/0022-2026-11-03-member-project-limit.md) 회원별 프로젝트 상한(`member.project_limit`), [0023](db-changes/0023-2026-11-03-governance-rag.md) 거버넌스 RAG(`rag_chunk`), [0024](db-changes/0024-2026-11-04-inquiry-attachment.md) 문의 첨부(`inquiry_attachment`), [0025](db-changes/0025-2026-11-04-publish-review-results.md) 공개 요청 보안 검사 결과(`publish_request.trivy_result`·`publish_request.rag_result`) 반영. 아래 그림에는 아직 `app_favorite`·`app_database`·`app_sql_audit`·`app_rollback`·`inquiry`·`inquiry_reply`·`inquiry_attachment`가 없고, 거버넌스 RAG 테이블도 그림에 아직 없습니다. DB Studio 「ERD 초안」은 2026-11-04 `schema.sql` 전체(이번 `trivy_result`·`rag_result` 포함)와 맞춤. CHECK 제약·함수·트리거·조건부 UNIQUE의 WHERE는 초안이 표현하지 못해 빠짐). PostgreSQL 16 문법이며, 스키마 변경은 DDL을 수동으로 적용합니다.
>
> **이 문서와 DB 변경 이력의 관계**: 이 문서에는 ERD 그림과 테이블·컬럼·관계의 표(지금 모습)를 둡니다. 실행하는 DDL은 인증·배포·운영 관리 공통 원본 [`common/db/schema.sql`](../../../common/db/schema.sql) 하나이고, 버전별 변경 이유와 up·down SQL, 운영 적용 상태는 [DB 변경 이력](db-changes/README.md)에 둡니다([ADR 0026](adr/0026-shared-db-schema-source-and-versioned-changes.md)).
>
> **회원 프로필 변경(0011, 2026-10-29)**: 사번 삭제안은 폐기하고 `member.employee_no`를 유지하며 `department`를 추가합니다. 검증된 `name`을 `이름(사번)/부서`로 파싱해 저장합니다. 이전 회원 호환을 위해 두 컬럼은 NULL을 허용하고 사번의 전역 고유 인덱스는 제거합니다. 운영 DB에는 아직 적용하지 않았습니다. 아래 과거 ERD 그림과 DB Studio 원본은 별도 동기화가 필요합니다.
>
> **ERD를 바꾸면 팀에 알립니다.** 테이블·컬럼·열거형·제약을 더하거나 바꾸거나 지우면 이 문서, `common/db/schema.sql`, [DB 변경 이력](db-changes/README.md)의 새 버전 문서를 같은 MR에서 고치고, MR 제목 앞에 `[ERD]`를 붙이고 본문의 「ERD 변경」에 바뀐 내용과 버전 문서 링크를 적은 뒤, 병합 전에 팀에 알립니다. ERD 그림과 ERD 도구 원본도 함께 맞추거나 담당자에게 요청합니다. 자세한 절차는 [코드 컨벤션](../03-conventions/code-convention.md#database-postgresql)에 있습니다.

![ERD (2026-10-27, 썸네일 키 포함)](../../assets/architecture/erd-20261027-thumbnail.png)

## 영역

### 인증 저장소 (S15P31A406-28)

회원은 기존 `member` 계약을 유지합니다. 인증 서버가 쓰는 회원·MCP 연결·접속 기록과 회원 수정일시 트리거(`auth_member_updated_at`)도 공통 원본 [`common/db/schema.sql`](../../../common/db/schema.sql)에 있습니다. 인증 서버에 따로 스키마 사본을 두지 않습니다.
로그인 세션과 리프레시 세대는 Redis에 저장하므로 `auth_session`·`refresh_token` 테이블을 추가하지 않습니다.
기존 버전에서 이미 만든 테이블은 자동 삭제하지 않으며, 사용 중인 서비스가 없는지 확인한 뒤 별도로 정리합니다.
Redis 구조와 복구 정책은 [ADR 0007](adr/0007-redis-auth-session.md)을 따릅니다.

| 영역 | 테이블 |
| --- | --- |
| 회원 | `member`, `notification` |
| 앱 기반 | `app`, `template`, `data_source`, `app_data_source` |
| 즐겨찾기(배포 플랫폼) | `app_favorite` ([`app_favorite`](#app_favorite-앱-즐겨찾기)) |
| 문의(배포 플랫폼) | `inquiry`, `inquiry_reply`, `inquiry_attachment` ([문의 테이블](#문의-테이블)) |
| 공개·심사 | `publish_request`, `publish_request_data_source`, `publish_request_access_department`, `publish_request_access_member` ([공개 범위](#공개-범위)) |
| 공개 버전 롤백(배포 플랫폼, DEP-13) | `app_rollback` ([`app_rollback`](#app_rollback-공개-버전-롤백)) |
| 앱 전용 DB(배포 플랫폼, ADR 0035) | `app_database`, `app_sql_audit` ([앱 전용 DB 테이블](#앱-전용-db-테이블)) |
| 거버넌스 RAG(배포 플랫폼, ADR 0044) | `rag_chunk` ([거버넌스 RAG 테이블](#거버넌스-rag-테이블)) |
| 운영 관리 전용 | `lifecycle_event`, `app_health` ([운영 관리 전용 테이블](#운영-관리-전용-테이블)) |
| AI 도구 연결(인증 서버) | `agent_client_connection` ([AI 도구 연결 테이블](#ai-도구-연결-테이블)) |
| 접속 기록(인증 서버가 쓰고 운영 관리가 읽음) | `app_daily_access` ([접속 기록 테이블](#접속-기록-테이블)) |

## 열거형 타입

| 타입 | 값 | 쓰는 곳 |
| --- | --- | --- |
| `app_type` | `STATIC_WEBSITE`, `FE_ONLY`, `FE_BE`, `FE_BE_DB` | `app.type` |
| `app_category` | `DASHBOARD`, `ETC` | `app.category` |
| `app_status` | `DEVELOPING`, `OPERATING`, `STOPPED`, `ARCHIVED`, `DISPOSED` | `app.status` |
| `develop_deploy_status` | `BUILDING`, `DEPLOYING`, `SUCCEEDED`, `FAILED`, `CANCELED` | `app.develop_deploy_status` ([최근 확인용 배포 상태](#최근-확인용-배포-상태)) |
| `dev_deploy_db_step` | `PREPARE_APP`, `CREATE_DATABASE`, `MIGRATE`, `ACTIVATE` | `app.develop_deploy_db_step` ([최근 확인용 배포 상태](#최근-확인용-배포-상태)의 테스트 DB 단계) |
| `data_source_target` | `ATHENA_TABLE`, `SHARED_RDBMS`, `OBJECT_STORAGE` | `data_source.target` |
| `data_source_permission` | `CREATE`, `READ`, `UPDATE`, `DELETE`, `PRIVATE_APP_TABLE` | `data_source.permission` (배열) |
| `data_schema_format` | `JSON_SCHEMA`, `XSD`, `AVRO`, `OTHER` | `data_source.data_schema_format` ([데이터 모양](#data_source-데이터-소스), 0019) |
| `member_role` | `DEVELOPER`, `REVIEWER`, `ADMIN` | `member.role` |
| `member_status` | `ACTIVE`, `INACTIVE` | `member.status` |
| `publish_request_status` | `PENDING`, `APPROVED`, `CHANGE_REQUIRED`, `REJECTED`, `CANCELED`, `PROMOTING`(승인됨·앱 DB 전환 중, 0010), `PROMOTION_FAILED`(승인되었으나 전환 실패로 거부됨, 0010) | `publish_request.status` |
| `promotion_step` | `RESERVE_SPACE`, `LOCK_WRITES`, `CLONE`, `MIGRATE`, `RESTART`, `SWITCH_ROUTE`, `UNLOCK_WRITES` (순서대로) | `publish_request.promotion_step` ([공개 승인 전환](#공개-승인-전환)) |
| `app_database_status` | `CREATING`, `ACTIVE`, `RETIRED`, `DROPPED` | `app_database.status` |
| `app_db_account` | `RW`, `ADMIN` | `app_sql_audit.account` |
| `app_rollback_status` | `IN_PROGRESS`, `SUCCEEDED`, `FAILED` | `app_rollback.status` (0020) |
| `app_rollback_step` | `RESERVE_SPACE`, `LOCK_WRITES`, `RESTORE`, `DEPLOY`, `SWITCH_ROUTE`, `UNLOCK_WRITES` (순서대로) | `app_rollback.step` ([`app_rollback`](#app_rollback-공개-버전-롤백), 0020) |
| `template_status` | `ACTIVE`, `DEPRECATED` | `template.status` |
| `inquiry_type` | `SECURITY_INCIDENT`, `SECURITY_POLICY`, `LOGIN_ACCESS`, `APP_SETUP`, `DEVELOP_CHECK`, `DEV_DEPLOY`, `PUBLISH_REVIEW`, `APP_RUNTIME`, `PLATFORM_POLICY`, `DATA_CONNECTION`, `DATA_PROVISION`, `DATA_POLICY`, `OTHER`, `TRIAGE_NEEDED` | `inquiry.inquiry_type` ([문의 테이블](#문의-테이블), 0021) |
| `inquiry_status` | `RECEIVED`, `IN_PROGRESS`, `NEED_INFO`, `ANSWERED`, `CLOSED` | `inquiry.status` (0021) |
| `inquiry_source` | `MCP`, `PORTAL` | `inquiry.source` (0021) |
| `ai_tool` | `CODEX`, `CLAUDE_CODE`, `ETC` | `agent_client_connection.tool` |
| `lifecycle_event_type` | `OWNER_NOTIFIED`, `ADMIN_NOTIFIED`, `EXTENDED`, `OWNER_CHANGED`, `STOP_STARTED`, `STOPPED`, `STOP_FAILED`, `RESTART_STARTED`, `RESTARTED`, `RESTART_FAILED`, `ARCHIVE_STARTED`, `ARCHIVED`, `ARCHIVE_FAILED`, `RESTORE_STARTED`, `RESTORED`, `RESTORE_FAILED`, `DISPOSE_STARTED`, `DISPOSED`, `DISPOSE_FAILED`, `DISPOSE_NOTIFIED`(폐기 예고, 0006), `PURGED`(최종 정리, 0009), `BACKUP_DELETED`(복구 후 중단 백업 삭제, 0015), `EXECUTION_RESUMED`(최초 실행 재개 시각, 0015), `EXECUTION_STOPPED`(중단의 실행 정지 진행 표식, 0015) | `lifecycle_event.event_type` (운영 관리 전용) |
| `app_env` | `DEV`, `PROD` | `app_daily_access.env`, `app_health.env` (운영 관리 전용), `app_database.env`, `app_sql_audit.env` |
| `app_health_status` | `STARTING`, `HEALTHY`, `UNHEALTHY`, `UNKNOWN` | `app_health.health` (운영 관리 전용) |

### 앱 상태

`app.status`에는 앱의 생애 단계만 저장합니다. 화면의 "승인 대기"는 `publish_request.status = PENDING`, "확인 중"은 진행 중인 개발 배포에서 계산합니다. 운영 중인 앱이 새 버전을 공개 요청해도 `OPERATING`을 유지하기 위해서입니다.

| 값 | 화면 표시 | 뜻 | 들어오는 경우 |
| --- | --- | --- | --- |
| `DEVELOPING` | 만드는 중 | 등록 후 공개 배포 전. 개발 배포는 할 수 있습니다. | 프로젝트 등록 |
| `OPERATING` | 운영 중 | 공개 배포 완료. 인증 서버는 운영 중인 앱의 공개 주소를 로그인한 사내 사용자 모두에게 엽니다. | 첫 공개 배포 승인(개발 pod를 운영 pod로 승격), 재시작 |
| `STOPPED` | 중지 | 서비스를 내렸지만 바로 재시작할 수 있습니다. 데이터·자원은 그대로 남습니다. | 관리자 수동 중지, 비활성 알림 후 7일 무응답 |
| `ARCHIVED` | 보관 | 쓰지 않습니다. 지난 기록에만 남습니다([ADR 0033](adr/0033-two-stage-inactive-cleanup.md)). | — |
| `DISPOSED` | 삭제 | 신규 정책은 전용 리소스를 정리하고 PURGED도 기록해 복구 불가. 이전 비활성 앱은 기존 복구 기한 유지 | 중단 90일 후 또는 관리자 영구 삭제, 프로젝트 삭제·이관 |

### 최근 확인용 배포 상태

`app.develop_deploy_status`에는 앱마다 가장 최근에 요청한 확인용(개발) 배포 한 건의 상태만 둡니다. 배포 이력은 Jenkins 빌드 기록에 있고([ADR 0010](adr/0010-jenkins-build-record-dispatch-job.md)), 이 요약은 목록 화면이 앱마다 Jenkins를 부르지 않고 진행 표시를 그리기 위한 것입니다([ADR 0031](adr/0031-dev-deploy-status-summary-in-db.md)). 화면은 이 값만 읽고, 결과를 알리는 쪽(웹훅·취소)이 값을 바꿉니다. 앞선 배포의 알림이나 끝난 배포에 늦게 온 알림은 `develop_deployment_id`가 다르거나 상태가 끝났으므로 값을 바꾸지 않습니다.

| 값 | 화면 표시 | 들어오는 경우 |
| --- | --- | --- |
| `BUILDING` | 빌드 중(스피너) | 확인용 배포 요청(DEP-01) |
| `DEPLOYING` | 확인용 주소에 반영 중(스피너) | 빌드 성공 웹훅(HOOK-01)이 배포 정의를 커밋함. Argo CD 반영 알림을 받지 않는 환경은 이 단계 없이 `SUCCEEDED` |
| `SUCCEEDED` | 성공(체크) | Argo CD 반영 완료 웹훅(HOOK-04). 공개 심사 중에 끝난 빌드 등 배포 정의를 커밋하지 않은 성공 빌드 |
| `FAILED` | 실패(X, [오류]로 빌드 로그) | 빌드 실패 웹훅(HOOK-01), release가 Degraded이거나 커밋 뒤 10분 안에 반영되지 않음(HOOK-04) |
| `CANCELED` | 취소됨 | 빌드 중 취소(DEP-16), 빌드 중단(Jenkins `ABORTED`) |

앱 전용 DB를 켠 앱([ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md))은 빌드가 성공하면 `DEPLOYING`으로 두고 플랫폼이 테스트 DB를 먼저 준비합니다. 그 단계를 `app.develop_deploy_db_step`에, 플랫폼 쪽에서 실패로 끝낸 사유를 `app.develop_deploy_error`에 둡니다([0012](db-changes/0012-2026-10-29-app-develop-deploy-db-step.md)). 새 배포를 요청하면 두 값을 지웁니다. 확인용 배포가 Argo CD에 반영돼 성공하면 그 배포 ID를 `app.develop_healthy_deployment_id`에 둡니다. 새 배포를 요청해도 지우지 않고, 운영 관리 재시작은 이 release로 띄웁니다([0014](db-changes/0014-2026-11-02-app-develop-healthy-deployment.md)).

| `develop_deploy_db_step` | 하는 일 | 실패하면 |
| --- | --- | --- |
| `PREPARE_APP` | `app.yaml`의 `appDatabase: true` 커밋, `<앱>-routing` Synced·Healthy 대기, DB 역할·Pod Identity 연결(로컬 Secret) | `FAILED`, 플랫폼 쪽 실패 |
| `CREATE_DATABASE` | 용량 예약(2차 차단), 테스트 DB 만들기, 공개 DB가 있으면 복제 | `FAILED`, 플랫폼 쪽 실패(공간 부족이면 ERR-ADB-01 문구) |
| `MIGRATE` | release 커밋(`database: {name, env: dev}`), PreSync 마이그레이션 Job | `FAILED`, 새 테스트 DB를 지우고 Flyway 로그 끝부분을 사유로 남김 |
| `ACTIVATE` | 마이그레이션이 끝남. 새 pod가 뜨면 새 테스트 DB를 쓰고 이전 테스트 DB를 지움. 성공하면 이 값에 머묾 | `FAILED`(새 버전 기동 실패), 새 테스트 DB를 지움 |

### 앱 타입

`app.type`은 배포 방식과 앱이 데이터를 저장하는 방법을 나타냅니다. 새 프로젝트의 타입은 템플릿이 정합니다(`frontend` → `STATIC_WEBSITE`, `fullstack` → `FE_BE`, [PROJ-04](api-spec.md)). `FE_ONLY`·`FE_BE_DB`는 지난 기록 때문에 열거형에 남겨 두지만 새로 만들지 않습니다(S15P31A406-340).

| 값 | 구성 | 배포 | 앱 데이터 저장 |
| --- | --- | --- | --- |
| `STATIC_WEBSITE` | 빌드한 정적 파일 | OCI 아티팩트로 ECR에 저장하고 S3에 올림. Nginx 정적 게이트웨이가 제공 | 없음 |
| `FE_ONLY` | 프론트엔드 전용 서버(SSR 등). 새로 만들지 않음(지난 기록용, SSR 템플릿 없음) | 컨테이너 이미지를 EKS에 배포 | 없음 |
| `FE_BE` | 프론트엔드 + 백엔드 | Spring Boot가 프론트엔드까지 담은 컨테이너 이미지 하나를 EKS에 배포 | 없거나, 앱 전용 DB(`SHARED_RDBMS` 데이터 소스 「앱 전용 DB」의 `PRIVATE_APP_TABLE` 권한. 플랫폼 RDS에 앱·버전마다 따로 두는 DB, [`app_database`](#app_database-앱-전용-db), [ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md)) |
| `FE_BE_DB` | 프론트엔드 + 백엔드 + pod 안 DB(SQLite, MySQL 등). 새로 만들지 않음(지난 기록용). 앱 차트에 데이터 볼륨이 없어 pod 안 DB를 지원하지 않음 | 이미 있는 행은 `FE_BE`와 같게 배포 | `FE_BE`와 같음. pod 안 DB는 중지(pod 0개) 때 사라져 백업·삭제 대상이 아님 |

## 테이블

표의 `NN`은 NOT NULL입니다. 설명은 DDL의 COMMENT를 옮겼습니다. PK는 모두 `GENERATED BY DEFAULT AS IDENTITY`이고, `updated_at`이 있는 테이블은 트리거(`<테이블>_on_update`)로 수정 시각을 갱신합니다.

### `member` (회원)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `member_id` | BIGINT | ✔ | IDENTITY | 회원 ID (PK) |
| `name` | VARCHAR(100) | ✔ | | 이름 |
| `sso_subject` | VARCHAR(255) | ✔ | | SSO 식별자 (UNIQUE) |
| `employee_no` | VARCHAR(50) | | | 표시 이름에서 파싱한 사번. 개발용은 SSAFY 학번 |
| `department` | VARCHAR(100) | | | 표시 이름에서 파싱한 부서 |
| `email` | VARCHAR(255) | ✔ | | 이메일(Outlook) |
| `role` | `member_role` | ✔ | `DEVELOPER` | 역할 |
| `status` | `member_status` | ✔ | `ACTIVE` | 상태 |
| `created_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 생성일시 |
| `updated_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` (수정 시 갱신) | 수정일시 |
| `project_limit` | INTEGER | ✔ | `5` | 폐기되지 않은 프로젝트를 담당할 수 있는 최대 개수(0~100, `ck_member_project_limit`). 관리자가 사용자별로 바꿈(USER-06, [0022](db-changes/0022-2026-11-03-member-project-limit.md)) |

회원 역할은 현재 값만 저장하며 변경 이력 테이블과 인증 버전 컬럼을 두지 않습니다. 사용자별 세션 폐기 표식(epoch)과 세션·리프레시 상태는 Redis에서 관리합니다. 적용 DDL과 기존 DB 정리 절차는 [권한 개발 가이드](../03-conventions/authorization-development.md)를 따릅니다.

검증된 OIDC `name`은 `이름(사번)/부서` 형식이며 이를 파싱해 `member.name`·`employee_no`·`department`에 각각 저장합니다(S15P31A406-316, DB 변경 0013). 별도 `employeeNo`·부서 클레임은 요구하지 않습니다. 회원은 `<tid>:<oid>`로 식별하며 사번·이메일·이름으로 계정을 합치지 않습니다. 개발용 Entra의 표시 이름도 `이름(SSAFY 학번)/SSAFY 프로젝트`로 맞춥니다. 이전 회원은 부서·사번이 NULL일 수 있고, 재로그인하면 같은 회원 ID·역할·담당 관계를 유지한 채 파싱한 프로필을 갱신합니다.

### `notification` (플랫폼 내 알림)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `notification_id` | BIGINT | ✔ | IDENTITY | 알림 ID (PK) |
| `recipient_id` | BIGINT | ✔ | | 수신 회원 ID (FK → `member`) |
| `title` | VARCHAR(200) | ✔ | | 제목 |
| `content` | TEXT | ✔ | | 내용 |
| `url` | VARCHAR(255) | | | 연결 URL |
| `created_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 발송일시 |
| `checked_at` | TIMESTAMPTZ | | | 읽은 일시 |

### `app` (앱, 프로젝트)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `app_id` | BIGINT | ✔ | IDENTITY | 앱 ID (PK) |
| `name` | VARCHAR(100) | ✔ | | 앱 이름. 화면에 보이는 이름이며, 폐기되지 않은 앱끼리 중복될 수 없습니다. |
| `type` | `app_type` | ✔ | | 앱 타입 ([앱 타입](#앱-타입)) |
| `description` | VARCHAR(2000) | | | 설명 |
| `category` | `app_category` | ✔ | | 분류 |
| `owner_id` | BIGINT | ✔ | | 소유자 회원 ID (FK → `member`) |
| `template_id` | BIGINT | ✔ | | 템플릿 ID (FK → `template`) |
| `status` | `app_status` | ✔ | `DEVELOPING` | 상태 ([앱 상태](#앱-상태)) |
| `repo_url` | VARCHAR(500) | | | 저장소 위치. Base URL은 생략하고 조직명/프로젝트명만 입력합니다. 저장소를 연결하기 전에는 비어 있습니다. |
| `domain` | VARCHAR(30) | ✔ | | 배포 도메인. 서비스 주소의 앞부분만 저장합니다(예: `app` → `app.gscode.co.kr`, `app.dev.gscode.co.kr`). 폐기되지 않은 앱끼리 중복될 수 없습니다. |
| `deploy_image_name` | VARCHAR(255) | | | 운영 배포 이미지. 공개 배포를 승인하면 심사한 이미지(`publish_request.image_name`)로 바꿉니다. |
| `develop_image_name` | VARCHAR(255) | | | 개발 배포 이미지 |
| `last_accessed_at` | TIMESTAMPTZ | | | 마지막 접속일시. 운영 관리가 가동 중인 앱의 접속 기록으로 바꾸고, 중지된 앱에 확인용 배포를 요청하면 배포 플랫폼이 요청 시각으로 남깁니다(중단 앱 삭제 예정일 기준, S15P31A406-399) |
| `expires_at` | TIMESTAMPTZ | | | 사용 기간 만료일(연장 시 갱신) |
| `created_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 생성일시 |
| `updated_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` (수정 시 갱신) | 수정일시 |
| `thumbnail_key` | VARCHAR(255) | | | 썸네일 이미지 객체 키. 가이드 버킷의 `thumbnails/<앱 ID>/manual-<UUID>.<png\|jpg\|webp>`(담당 현업자·관리자가 올림) 또는 `auto-<UUID>.jpg`(확인용 배포 뒤 자동 촬영)입니다. 없으면 비어 있고 화면은 기본 그림을 보여 줍니다([0003](db-changes/0003-2026-10-27-app-thumbnail.md)). |
| `develop_deploy_status` | `develop_deploy_status` | | | 최근 확인용 배포 상태([최근 확인용 배포 상태](#최근-확인용-배포-상태)). 확인용 배포를 요청한 적이 없으면 비어 있습니다([0004](db-changes/0004-2026-10-27-app-develop-deploy-status.md)). |
| `develop_deployment_id` | VARCHAR(64) | | | 최근 확인용 배포 ID(`{앱 ID}-{UUID 32자리}`). Jenkins 빌드 파라미터 `REQUEST_ID`와 같고, 단계별 결과(DEP-06)·빌드 로그(DEP-10)를 이 값으로 봅니다. |
| `develop_deploy_db_step` | `dev_deploy_db_step` | | | 최근 확인용 배포의 테스트 DB 단계([최근 확인용 배포 상태](#최근-확인용-배포-상태)). 앱 DB를 쓰지 않는 배포는 비어 있습니다([0012](db-changes/0012-2026-10-29-app-develop-deploy-db-step.md)). |
| `develop_deploy_error` | TEXT | | | 최근 확인용 배포를 플랫폼 쪽에서 실패로 끝낸 사유(테스트 DB 단계 실패, 마이그레이션 로그 끝부분, 비밀값 가림). DEP-09가 보여 줍니다. |
| `develop_healthy_deployment_id` | VARCHAR(64) | | | 확인용 주소에서 마지막으로 정상 기동한(Argo CD 반영 성공) release의 배포 ID. 운영 관리 재시작은 이 release로 띄웁니다([0014](db-changes/0014-2026-11-02-app-develop-healthy-deployment.md)). |

> 이미지 컬럼(`deploy_image_name`, `develop_image_name`, `publish_request.image_name`)에는 digest로 고정한 산출물 참조 하나(`{레지스트리}/apps/{도메인}-{프로젝트 ID}@sha256:…`)를 기록합니다. 정적 앱은 ECR의 OCI 아티팩트 참조입니다. 앱마다 산출물이 하나라서 FE·BE를 따로 기록하지 않습니다([ADR 0014](adr/0014-gitops-deploy-repo-argocd.md)).

### `template` (표준 템플릿)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `template_id` | BIGINT | ✔ | IDENTITY | 템플릿 ID (PK) |
| `name` | VARCHAR(100) | ✔ | | 템플릿명 (UNIQUE) |
| `description` | VARCHAR(2000) | | | 설명 |
| `repo_url` | VARCHAR(500) | ✔ | | 템플릿 저장소 URL |
| `status` | `template_status` | ✔ | `ACTIVE` | 상태 |
| `created_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 생성일시 |
| `updated_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` (수정 시 갱신) | 수정일시 |

### `data_source` (데이터 소스)

데이터 소스는 관리자만 등록·수정·삭제합니다(S15P31A406-149). 그래서 `key`의 필수 여부와 중복 제약은 DB에 두지 않고 관리자 등록·수정 과정에서 확인합니다. `key`는 `SHARED_RDBMS`에 `PRIVATE_APP_TABLE` 권한만 줄 때(「앱 전용 DB」, 플랫폼이 앱마다 DB를 따로 만듦)만 비울 수 있고(`NULL`), 그런 행은 하나만 둡니다. `SHARED_RDBMS`에 `key`가 있고 `PRIVATE_APP_TABLE`이 없으면 `key`는 공용 데이터 DB(`gscode_data`, 플랫폼 DB와 다른 DB) 스키마 `public`의 테이블 이름이고 권한은 `READ`만 둡니다(읽기 전용). 승인된(`app_data_source.granted_at`) 앱의 공개 제한 계정이 그 테이블의 `SELECT`를 받습니다([ADR 0041](adr/0041-shared-data-database.md)). 같은 `target` 안에서 `key`는 대소문자를 구분하지 않고 겹칠 수 없으며, 동시에 등록해도 겹치지 않도록 트랜잭션 advisory lock(`1490149`)으로 확인을 하나씩 처리합니다. 앱(`app_data_source`)이나 공개 요청(`publish_request_data_source`, 끝난 요청 포함)이 참조하는 행은 삭제하지 않습니다.

- **오브젝트 스토리지 경로**(0019): `OBJECT_STORAGE`의 `key`는 버킷(`gscode-report-bucket`), 폴더(`gscode-report-bucket/news/`, 끝 `/`는 그 아래 전체), 파일(`gscode-report-bucket/news/2026/refining.xml`) 중 하나입니다. 버킷 부분은 S3 버킷 이름 규칙(소문자·숫자·`-`·`.`, 3~63자), 경로는 S3 객체 키 규칙(1024바이트 이하)을 관리자 등록·수정 과정에서 확인합니다. 다른 종류의 `key`는 지금처럼 255자 이하입니다. `key`는 아직 앱의 S3 권한 부여에 쓰지 않습니다.
- **데이터 모양**(0019): `data_schema`는 관리자가 넣는 자유 형식 원문(JSON Schema·XSD·Avro 등, 1MB 이하)이고, `data_schema_format`은 그 형식입니다. 둘은 함께 있거나 함께 없습니다(`ck_data_source_data_schema`). 형식은 저장할 때 원문으로 판별하고 관리자가 바꿀 수 있으며, 문서 형식(JSON·XML)만 확인하고 메타스키마는 검사하지 않습니다. AI 에이전트는 DS-05(`get_data_source`)로 읽어 타입·파서를 만듭니다.

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `data_source_id` | BIGINT | ✔ | IDENTITY | 데이터 소스 ID (PK) |
| `target` | `data_source_target` | ✔ | | 데이터 소스 종류 |
| `key` | VARCHAR(1100) | | | 테이블명/버킷·경로. 테이블명 없는 앱 전용 DB(`PRIVATE_APP_TABLE`만)면 `NULL` |
| `permission` | `data_source_permission[]` | ✔ | | 세부 권한. 하나 이상이어야 합니다(`ck_data_source_permission`). |
| `display_name` | VARCHAR(100) | ✔ | | 표시명 |
| `description` | VARCHAR(2000) | | | 설명 |
| `data_schema` | TEXT | | | 데이터 모양 원문(JSON Schema·XSD·Avro 등). `data_schema_format`과 함께 있거나 함께 없습니다(`ck_data_source_data_schema`). |
| `data_schema_format` | `data_schema_format` | | | 데이터 모양 원문의 형식 |

### `app_data_source` (앱 사용 데이터 소스, N:N)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `app_id` | BIGINT | ✔ | | 앱 ID (PK, FK → `app`) |
| `data_source_id` | BIGINT | ✔ | | 데이터 소스 ID (PK, FK → `data_source`) |
| `granted_at` | TIMESTAMPTZ | | | 운영 데이터 접근 권한 부여일시. 프로젝트 등록 때는 비어 있고, 공개 배포 승인으로 권한을 받으면 기록합니다. 승인하면 앱의 행을 승인된 요청의 데이터 소스와 같게 맞추고(요청에 없는 행은 삭제), 이미 받은 일시는 그대로 둡니다. 승인자는 요청된 데이터 소스를 전부 승인하거나 보완 요청하며, 일부만 승인하지 않습니다. |

### `app_favorite` (앱 즐겨찾기)

배포 포털 사이드바 「즐겨찾기」와 앱 스토어 · 앱 상세 · 앱 보기의 별표가 씁니다(S15P31A406-294, [0005](db-changes/0005-2026-10-27-app-favorite.md)). (회원, 앱)마다 한 행이고, 배포 플랫폼만 읽고 씁니다. 사이드바 「최근 방문」은 브라우저에만 두어 테이블이 없습니다.

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `member_id` | BIGINT | ✔ | | 즐겨찾기한 회원 ID (PK, FK → `member`, 회원 행을 지우면 함께 지움) |
| `app_id` | BIGINT | ✔ | | 앱 ID (PK, FK → `app`, 앱 행을 지우면 함께 지움) |
| `created_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 즐겨찾기한 일시. 다시 추가해도 바꾸지 않습니다. |

- 추가는 `INSERT … ON CONFLICT DO NOTHING`, 해제는 `DELETE`라 여러 번 불러도 결과가 같습니다.
- 앱은 보통 행을 지우지 않고 상태만 바꾸므로, 운영 중(`OPERATING`)이 아닌 앱의 즐겨찾기는 지우지 않고 API가 목록에서 숨깁니다. 정렬에 쓰는 조회수는 [`app_daily_access`](#app_daily_access-앱-일별-접속-기록)의 운영(`PROD`) 최근 30일 행 수입니다.

### `publish_request` (공개 요청 심사)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `publish_request_id` | BIGINT | ✔ | IDENTITY | 공개 요청 ID (PK) |
| `app_id` | BIGINT | ✔ | | 앱 ID (FK → `app`) |
| `requester_id` | BIGINT | ✔ | | 요청자 ID (FK → `member`) |
| `image_name` | VARCHAR(255) | ✔ | | 대상 도커 이미지 |
| `change_log` | TEXT | ✔ | | 버전 설명 |
| `status` | `publish_request_status` | ✔ | `PENDING` | 상태. 앱마다 `PENDING`·`PROMOTING`인 요청은 하나뿐입니다. 승인·보완 요청·취소·전환 실패로 끝나면 다시 바뀌지 않습니다. 승인은 `PROMOTING`을 거칩니다. 앱 DB가 있는 앱은 `APPROVED` 또는 `PROMOTION_FAILED`가 되고, 그 밖의 앱은 `APPROVED`가 되거나 반영하지 못하면 `PENDING`으로 되돌아갑니다([공개 승인 전환](#공개-승인-전환)). `REJECTED`(반려)는 S15P31A406-289에서 없앤 판정이라 새로 만들지 않고 지난 기록에만 있습니다. |
| `reviewer_id` | BIGINT | | | 승인자 ID (FK → `member`) |
| `reviewer_comment` | TEXT | | | 심사 의견 |
| `created_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 요청일시 |
| `closed_at` | TIMESTAMPTZ | | | 심사 결정 일시. 앱 DB 전환(`PROMOTING`)은 승인한 일시 |
| `promotion_step` | `promotion_step` | | | 앱 DB 전환의 지금 단계(`PROMOTING`) 또는 실패한 단계(`PROMOTION_FAILED`). 앱 DB 전환이 없는 승인은 반영 중에만 `SWITCH_ROUTE`이고 끝나면 비어 있습니다. |
| `promotion_step_at` | TIMESTAMPTZ | | | 지금 단계에 들어간 일시. 단계별 제한 시간과 중단 복구에 씁니다. |
| `promotion_error` | TEXT | | | 전환 실패 사유(마이그레이션 로그 끝 100줄 등, 비밀값 가림) |
| `access_company_wide` | BOOLEAN | ✔ | `true` | 공개 범위: 사내 전체. 부서·사용자 범위는 아래 두 매핑 테이블에 둡니다([공개 범위](#공개-범위)). 0017 전 요청은 기본값(사내 전체)입니다. |
| `trivy_result` | JSONB | | | 공개 요청 때 다시 돌린 Trivy 취약점 검사 결과([공개 요청 보안 검사 결과](#공개-요청-보안-검사-결과), 0025). 비어 있으면 검사 중이고 승인할 수 없습니다. |
| `rag_result` | JSONB | | | 공개 요청 때 거버넌스 RAG가 `PLAN.md`를 검사한 결과(0025). RAG가 꺼져 있었거나 0025 전의 요청은 비어 있습니다. |

#### 공개 요청 보안 검사 결과

공개 요청(DEP-02)마다 Trivy 취약점 검사와 거버넌스 RAG 기획서 검사 결과를 JSON으로 남깁니다([ADR 0047](adr/0047-app-build-lint-trivy-and-publish-review-results.md) 결정 5, [0025](db-changes/0025-2026-11-04-publish-review-results.md)). 결과는 공개 요청을 막지 않고 승인자가 승인 상세(APR-02)에서 봅니다. 승인(APR-03)은 `trivy_result.status`가 `PASS`·`WARN`이고, RAG가 켜져 있으면 `rag_result`가 있을 때만 받습니다(Trivy `FAIL`은 승인하지 않음, S15P31A406-522).

| 컬럼 | 비어 있으면 | 모양 |
| --- | --- | --- |
| `trivy_result` | 검사 중(결과가 아직 오지 않음). 0025 전의 요청도 비어 있어 승인자가 「보안 검사 다시 하기」(APR-06)로 결과를 받습니다. | `status`(`PASS`·`WARN`·`FAIL`·`ERROR`), `scanId`, `scannedAt`, `trivyVersion`, `dbUpdatedAt`, `summary`(심각도별 전체 건수), `findings`(심각도 순 최대 200건, `blocking`은 고칠 버전이 있는 CRITICAL·HIGH), `buildUrl`, `error`(`ERROR`의 이유). 보안 검사 Job이 보낸 결과(HOOK-05) 중 먼저 온 것이 남습니다. |
| `rag_result` | RAG가 꺼져 있었거나 0025 전의 요청 | `status`(`PASS`·`FAIL`), `checkedAt`, `commitSha`(PLAN.md를 읽은 커밋), `features`(기능마다 `name`, `verdict`, `description`, `suggestion`, `citations`). 판정하지 못하면 요청을 저장하지 않으므로 `ERROR`가 없습니다. |

#### 공개 승인 전환

앱 DB가 있는 앱의 공개 승인은 공개 DB를 복제해 마이그레이션하는 비동기 작업입니다([ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md) 6절, [0010](db-changes/0010-2026-10-29-app-database.md)). 승인하면 `PROMOTING`이 되고 단계를 차례로 기록합니다. `SWITCH_ROUTE` 전에 실패하면 되돌린 뒤 `PROMOTION_FAILED`로 끝내고, 그 뒤면 해제·정리로 이어 가 `APPROVED`가 됩니다. 실패한 요청은 다시 시도하지 않고 제작자가 새로 공개 요청합니다. 앱 DB 전환이 없는 승인도 데이터 권한을 받은 새 pod를 기다려 공개 주소를 바꾸는 동안 `PROMOTING`(`SWITCH_ROUTE`)이고, 끝나면 단계를 비운 `APPROVED`, 새 pod가 뜨지 못하면 `PROMOTION_FAILED`(`SWITCH_ROUTE`), 그 밖에 반영하지 못하면 판정을 지운 `PENDING`으로 돌아갑니다([API 명세](api-spec.md#공개-승인-비동기-반영)). 제약 `ck_publish_request_promotion`이 상태와 세 칸을 맞춥니다(`PROMOTING`은 단계·진입 시각, `PROMOTION_FAILED`는 단계·사유가 필수, `APPROVED`는 사유만 비움, 그 밖의 상태는 모두 비움).

| 단계 | 하는 일 | 실패 문구 |
| --- | --- | --- |
| `RESERVE_SPACE` | 새 공개 DB 몫 예약(쓰기 잠금 전) | 승인되었으나 앱 DB 공간 확보 실패로 거부됨 |
| `LOCK_WRITES` | 이전 공개 DB 쓰기 잠금 | 승인되었으나 쓰기 잠금 실패로 거부됨 |
| `CLONE` | 새 공개 DB 만들기·복제 | 승인되었으나 공개 DB 복제 실패로 거부됨 |
| `MIGRATE` | release 커밋, PreSync 마이그레이션 Job | 승인되었으나 마이그레이션 실패로 거부됨 |
| `RESTART` | 같은 이미지 pod 재시작, Healthy | 승인되었으나 새 버전 기동 실패로 거부됨 |
| `SWITCH_ROUTE` | 공개 주소 전환, 이전 공개 release 삭제 | (실패 처리로 가지 않고 이어 감) |
| `UNLOCK_WRITES` | 이전 DB 접속 회수, 쓰기 잠금 해제 → `APPROVED` | (실패 처리로 가지 않고 이어 감) |

### `publish_request_data_source` (공개 요청 - 데이터 소스, N:N)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `publish_request_id` | BIGINT | ✔ | | 공개 요청 ID (PK, FK → `publish_request`) |
| `data_source_id` | BIGINT | ✔ | | 사용 데이터 소스 ID (PK, FK → `data_source`) |

### 공개 범위

현업자가 공개 요청(DEP-02)마다 고른 운영 주소의 공개 범위입니다(S15P31A406-418, [0017](db-changes/0017-2026-11-02-publish-access-scope.md)). 사내 전체(`publish_request.access_company_wide`)·부서·사용자를 함께 고를 수 있고 하나 이상은 필수입니다. 앱의 유효 공개 범위는 그 앱의 `APPROVED` 요청 중 가장 최근 것(`closed_at DESC, publish_request_id DESC`)의 범위이고, 승인된 요청이 없으면 사내 전체입니다. 인증 서버는 운영 주소에서 이 범위와 회원의 `department`·`member_id`를 비교하며, 승인자·관리자·앱 담당 현업자는 범위와 상관없이 엽니다. 확인용(dev) 주소에는 쓰지 않습니다.

유효 공개 범위를 고르는 규칙과 회원이 앱을 볼 수 있는지는 공유 DB 함수 두 개에만 둡니다([0018](db-changes/0018-2026-11-02-app-access-scope-functions.md), S15P31A406-424). 인증 서버(운영 주소)와 배포 플랫폼(앱 스토어 목록·검색·상세·즐겨찾기·썸네일·MCP)이 같은 함수를 씁니다.

| 함수 | 반환 | 설명 |
| --- | --- | --- |
| `app_access_publish_request(p_app_id bigint)` | `bigint` | 앱의 유효 공개 범위를 정하는 공개 요청 ID. 가장 최근 `APPROVED` 요청이고 없으면 `NULL`(사내 전체) |
| `app_access_allowed(p_app_id bigint, p_member_id bigint)` | `boolean` | 담당 현업자·`REVIEWER`·`ADMIN`이거나, 유효 범위가 사내 전체이거나, 회원의 `department`·`member_id`가 범위에 있으면 `true`. 앱·회원이 없으면 `false` |

#### `publish_request_access_department` (공개 요청 - 공개 범위 부서, N:N)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `publish_request_id` | BIGINT | ✔ | | 공개 요청 ID (PK, FK → `publish_request`) |
| `department` | VARCHAR(100) | ✔ | | 운영 주소를 열 부서 (PK). 부서 표가 없어 `member.department` 값을 그대로 적습니다. |

#### `publish_request_access_member` (공개 요청 - 공개 범위 사용자, N:N)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `publish_request_id` | BIGINT | ✔ | | 공개 요청 ID (PK, FK → `publish_request`) |
| `member_id` | BIGINT | ✔ | | 운영 주소를 열 회원 ID (PK, FK → `member`) |

## 앱 전용 DB 테이블

앱 전용 DB([ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md))의 목록과 SQL 콘솔 기록입니다. 배포 플랫폼이 쓰고, 운영 관리는 정리 판정 함수의 백업 대상(`APP_DB`)에서 `app_database`를 읽습니다([0010](db-changes/0010-2026-10-29-app-database.md)).

### `app_database` (앱 전용 DB)

공용 RDS에 앱·버전(환경)마다 하나씩 만든 DB입니다. DB를 지워도 행은 남기고 `DROPPED`로 바꿉니다. `DROPPED`가 아닌 행 수가 용량 예약(DB마다 500MB, 앱 몫 20GB, 최대 40개)이고, 배포 플랫폼은 advisory lock 아래에서 예약을 계산하고 `CREATING` 행을 넣은 뒤 DB를 만듭니다(ADR 13절).

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `app_database_id` | BIGINT | ✔ | IDENTITY | 앱 DB ID (PK) |
| `app_id` | BIGINT | ✔ | | 앱 ID (FK → `app`) |
| `env` | `app_env` | ✔ | | 환경. `DEV`는 확인용 pod의 테스트 DB, `PROD`는 공개 pod의 공개 DB |
| `name` | VARCHAR(63) | | 생성 열 | RDS의 DB 이름 `app_{앱 ID}_{앱 DB ID}`. 행을 넣으면 정해지므로 `INSERT … RETURNING name`으로 받습니다. |
| `status` | `app_database_status` | ✔ | `CREATING` | `CREATING`(예약·만들기·복제·마이그레이션 중) → `ACTIVE`(그 환경 pod가 씀) → `RETIRED`(교체·전환 실패로 백업·삭제 대기) → `DROPPED`(지움). 만들다 실패하면 바로 `DROPPED` |
| `deployment_id` | VARCHAR(64) | | | 이 DB를 쓰는 release의 배포 ID(`{앱 ID}-{UUID 32자리}`, 배포 정의 저장소 `releases/` 아래 이름). 롤백이 복원한 공개 DB는 그 롤백이 만든 release(`app_rollback.deployment_id`) |
| `publish_request_id` | BIGINT | | | 이 DB를 만든 공개 요청 ID (FK → `publish_request`). 공개 승인 전환의 복제본만 있습니다. 롤백이 복원한 공개 DB는 비어 있고, 버전은 `deployment_id`로 이은 `app_rollback`에서 찾습니다. |
| `size_bytes` | BIGINT | | | 마지막으로 잰 크기(`pg_database_size`, 바이트). 1분마다 잽니다. |
| `size_measured_at` | TIMESTAMPTZ | | | 크기를 잰 일시 |
| `migration_duration_ms` | INTEGER | | | 마이그레이션이 걸린 시간(밀리초, Flyway initContainer 시작~종료). 적용할 마이그레이션이 없었으면 비어 있습니다. 30초를 넘으면 경고합니다(ADR 14절). |
| `backup_key` | VARCHAR(500) | | | 지우기 전 백업의 S3 키(`backup/{앱 ID}/db/{DB 이름}.dump`). 공개 DB만 백업합니다. 중단 때 지운 DB는 비어 있고, 중단 백업 키는 `lifecycle_event.backup_key`에 둡니다. |
| `created_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 만든(예약한) 일시 |
| `dropped_at` | TIMESTAMPTZ | | | 지운 일시. `DROPPED`일 때만 있습니다(`ck_app_database_dropped`). |

- 앱·환경마다 `ACTIVE`는 하나입니다(`uk_app_database_active`). 공개 승인 전환은 주소를 바꿀 때 한 트랜잭션에서 이전 행을 `RETIRED`, 새 행을 `ACTIVE`로 바꿉니다.

### `app_rollback` (공개 버전 롤백)

운영 중인 앱의 공개 주소를 이전에 승인된 버전으로 되돌린 기록입니다(DEP-13, S15P31A406-56·351, [0020](db-changes/0020-2026-11-03-app-rollback.md)). 배포 플랫폼이 쓰고 읽습니다. 롤백은 비동기라 진행 단계를 이 행에 남기고, 진행 중인 롤백이 있는 앱에는 배포 정의를 바꾸는 다른 요청을 받지 않습니다(ERR-DEP-17). 앱 DB를 쓰는 앱은 그 버전이 쓰던 공개 DB 백업을 복원합니다([ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md) 6·18절).

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `app_rollback_id` | BIGINT | ✔ | IDENTITY | 롤백 ID (PK) |
| `app_id` | BIGINT | ✔ | | 앱 ID (FK → `app`) |
| `requester_id` | BIGINT | ✔ | | 요청한 회원 ID (FK → `member`). 담당 현업자 또는 관리자 |
| `publish_request_id` | BIGINT | ✔ | | 되돌릴 버전을 공개한 승인 요청 ID (FK → `publish_request`, `APPROVED`) |
| `image_name` | VARCHAR(255) | ✔ | | 되돌릴 산출물(digest로 고정한 이미지·정적 아티팩트) |
| `from_image_name` | VARCHAR(255) | ✔ | | 롤백 전에 공개돼 있던 산출물 |
| `deployment_id` | VARCHAR(64) | ✔ | | 되돌린 버전으로 새로 만든 release의 배포 ID. 복원한 공개 DB의 `app_database.deployment_id`와 같습니다(`uk_app_rollback_deployment_id`). |
| `backup_key` | VARCHAR(500) | | | 복원한 공개 DB 백업의 S3 키. 앱 DB를 쓰지 않는 앱은 비어 있습니다. |
| `status` | `app_rollback_status` | ✔ | `IN_PROGRESS` | `IN_PROGRESS` → `SUCCEEDED`(공개 주소를 되돌림) 또는 `FAILED`(지금 공개 버전을 그대로 둠). 앱마다 진행 중은 하나입니다(`uk_app_rollback_in_progress`). |
| `step` | `app_rollback_step` | ✔ | | 지금(진행 중) 또는 마지막 단계. `RESERVE_SPACE`·`LOCK_WRITES`·`RESTORE`·`UNLOCK_WRITES`는 앱 DB를 쓰는 앱만 거칩니다. `SWITCH_ROUTE` 전이면 배포 플랫폼이 다시 뜰 때 실패로 끝내고, 뒤면 이어 갑니다. |
| `step_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 지금 단계에 들어간 일시 |
| `error` | TEXT | | | 실패 사유. `FAILED`일 때만 있습니다(`ck_app_rollback_error`). |
| `created_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 요청 일시 |
| `finished_at` | TIMESTAMPTZ | | | 끝난 일시. 진행 중이 아닐 때만 있습니다(`ck_app_rollback_finished`). |

- 버전의 공개 DB 백업은 `app_database`(`PROD`, `DROPPED`, `backup_key` 있음, 90일 이내)에서 찾습니다. 공개 승인 전환이 만든 행은 `publish_request_id`의 산출물로, 롤백이 복원한 행은 `deployment_id`로 이은 이 테이블의 `image_name`으로 버전을 정합니다.

### `app_sql_audit` (앱 DB SQL 콘솔 실행 기록)

포털·운영 관리 SQL 콘솔(SQL-01·02)의 실행마다 한 행입니다(ADR 8·10절). 1년 보관하고, 수정은 트리거(`app_sql_audit_no_update`)가 막으며 보관 기간이 지난 행을 지우는 것만 됩니다. 문장 원문에 값이 있을 수 있어 MCP로 열지 않습니다.

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `app_sql_audit_id` | BIGINT | ✔ | IDENTITY | 실행 기록 ID (PK) |
| `app_id` | BIGINT | ✔ | | 앱 ID (FK → `app`) |
| `env` | `app_env` | ✔ | | 환경(`DEV` 테스트 DB, `PROD` 공개 DB) |
| `app_database_id` | BIGINT | ✔ | | 실행한 앱 DB ID (FK → `app_database`) |
| `member_id` | BIGINT | ✔ | | 실행한 회원 ID (FK → `member`) |
| `account` | `app_db_account` | ✔ | | 접속한 계정 종류. `RW`는 제한 계정(`<env>-rw`, 담당자 콘솔), `ADMIN`은 관리 계정(`<env>-admin`, 관리자 콘솔) |
| `statement` | TEXT | ✔ | | 실행한 문장 원문 |
| `is_write` | BOOLEAN | | | 쓰기 문장인지. 공개 DB를 `READ ONLY`로 먼저 실행해 DB가 판정하며, 판정하지 않았으면 비어 있습니다. |
| `row_count` | BIGINT | | | 처리 행 수(조회는 돌려준 행, 쓰기는 바뀐 행). 실패했으면 비어 있습니다. |
| `duration_ms` | INTEGER | | | 실행에 걸린 시간(밀리초). DB에 보내지 않았으면 비어 있습니다. |
| `sqlstate` | VARCHAR(5) | | | 결과 SQLSTATE(성공 `00000`). DB에 보내기 전에 플랫폼이 거절했으면 비어 있습니다. |
| `client_ip` | VARCHAR(45) | | | 요청한 IP |
| `executed_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 실행 일시 |

## 거버넌스 RAG 테이블

공개 요청 때 기획서(PLAN.md) 보안 검사에 쓰는 정책 문서 청크 벡터입니다([ADR 0044](adr/0044-governance-rag-plan-review-local-embedding.md), [0023](db-changes/0023-2026-11-03-governance-rag.md)). 배포 플랫폼만 읽고 씁니다. 벡터 타입은 pgvector 확장(`vector`)이 제공합니다.
검색·비교에 쓰는 값만 컬럼으로 두고, 나머지는 jsonb 한 컬럼에 둡니다. 검사 결과와 PLAN.md 원문은 저장하지 않습니다.

### `rag_chunk` (정책 문서 청크)

Spring AI `vector_store`와 같은 모양입니다. 문서 단위 테이블은 따로 두지 않고 문서 정보도 청크마다 `metadata`에 둡니다. 배포 플랫폼이 기동할 때 리소스의 `governance/*.md`와 `metadata`의 내용 해시·임베딩 모델을 비교해, 바뀐 문서의 청크만 지우고 다시 만듭니다.

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `chunk_id` | BIGINT | ✔ | IDENTITY | 청크 ID (PK). 판정 결과의 인용이 가리킵니다. |
| `content` | TEXT | ✔ | | 임베딩한 원문("문서 제목 - 섹션 제목" 머리 포함) |
| `metadata` | JSONB | ✔ | | 아래 표의 값 |
| `embedding` | VECTOR(384) | ✔ | | multilingual-e5-small 벡터(L2 정규화) |

| `metadata` 키 | 설명 |
| --- | --- |
| `documentId` | 문서 ID(파일 이름에서 `.md`를 뺀 값) |
| `seq` | 문서 안 순서(0부터) |
| `documentTitle`, `source` | 문서 제목과 출처(발행 기관·문서명). 판정 결과의 인용에 함께 나갑니다. |
| `contentHash` | 문서 원문 전체의 SHA-256. 같은 문서의 청크는 모두 같습니다. |
| `embeddingModel` | 벡터를 만든 임베딩 모델 이름. 바뀌면 다시 임베딩합니다. |
| `heading` | 섹션 제목 |
| `platformHandled` | 플랫폼이 대신 처리하는 항목(로그인·비밀번호·세션 등)이면 `true`. 이 청크만 근거로 든 `FAIL`은 `PASS`로 낮춥니다. |

- 청크가 수백 개 수준이라 벡터 인덱스는 두지 않고, `embedding <=> 질의` 순으로 전체를 비교합니다.

## 운영 관리 전용 테이블

운영 관리만 쓰고 기록하는 테이블입니다([운영 관리 기능 명세서](../../../ops/운영관리_기능명세서_v0.7.md) 0.3·0.7·9.1.4). 공통 원본 `common/db/schema.sql`의 「운영 관리 전용」 절에 있고, 운영 RDS에는 [DB 변경 0002](db-changes/0002-2026-10-27-ops-objects.md)로 맞췄습니다(2026-10-27 적용). 이 테이블 위의 정리 판정 함수는 [운영 관리 ERD](../../../ops/backend/docs/erd.md#운영-관리-전용-정리-판정-함수)에 설명이 있습니다.

### `lifecycle_event` (앱 정리 단계 이벤트)

정리 단계의 진입 시각(중지 `S`·폐기 `P`), 수행자, 진행 중 작업, 처리 이력의 기준입니다. 행은 추가만 하고 수정·삭제하지 않습니다. 그 앱의 가장 최근 `*_STARTED` 뒤에 같은 작업의 완료·실패 이벤트가 없으면 진행 중입니다. 배포 플랫폼은 진행 중 작업이 있는 앱의 개발 배포·공개 심사 요청·공개 승인을 거부할 때 이 테이블을 읽습니다.

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `lifecycle_event_id` | BIGINT | ✔ | IDENTITY | 이벤트 ID (PK) |
| `app_id` | BIGINT | ✔ | | 앱 ID (FK → `app`) |
| `event_type` | `lifecycle_event_type` | ✔ | | 이벤트 종류 |
| `actor_id` | BIGINT | | | 수행자 회원 ID (FK → `member`). 시스템이 기록하면 비어 있습니다. |
| `detail` | TEXT | | | 사유·실패 단계·이전/새 담당자 등 |
| `backup_key` | VARCHAR(500) | | | 중단 때 만든 앱 DB 백업의 S3 키(`STOPPED`, 백업 뒤 실패한 `STOP_FAILED`. `stopped/{앱 ID}/{작업 ID}.dump`)와, 재시작 뒤 그 백업을 지운 `BACKUP_DELETED`의 대상 키. 이전 정책의 비활성 백업은 `DISPOSED`·`DISPOSE_FAILED`(`backup/…`)에 있습니다. 상세의 "백업"은 아직 지우지 않은 가장 최근 값입니다. |
| `respond_until` | DATE | | | 중단 예정일(`OWNER_NOTIFIED`만, KST 날짜. 예고 + 7일과 미접속 30일째 중 늦은 날) |
| `created_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 기록 일시(단계 진입 시각) |
| `failed_step` | VARCHAR(50) | | | 실패 단계(`*_FAILED`만, API의 `failedStep` 값). 원인 설명은 `detail` |

### `app_health` (앱·환경별 헬스 상태)

헬스체크 배치가 30초마다 갱신합니다. 헬스체크하는 환경에만 행이 있습니다. API의 `NOT_APPLICABLE`(배포 없음, `STOPPED` 이후)은 저장하지 않고 `app`에서 계산합니다.

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `app_id` | BIGINT | ✔ | | 앱 ID (PK, FK → `app`) |
| `env` | `app_env` | ✔ | | 환경 (PK) |
| `health` | `app_health_status` | ✔ | `STARTING` | 헬스 상태 |
| `consecutive_failures` | INTEGER | ✔ | `0` | 연속 실패 횟수(3회면 장애) |
| `consecutive_successes` | INTEGER | ✔ | `0` | 연속 성공 횟수(장애 중 2회면 정상) |
| `starting_since` | TIMESTAMPTZ | | | 기동 유예(5분) 시작 시각. `STARTING`일 때만 |
| `last_checked_at` | TIMESTAMPTZ | | | 마지막 검사 일시 |
| `last_healthy_at` | TIMESTAMPTZ | | | 마지막 정상 일시 |
| `changed_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 헬스 상태가 바뀐 일시 |
| `alert_sent` | BOOLEAN | ✔ | `false` | 현재 장애의 알림 발송 여부(같은 장애 1회) |

## AI 도구 연결 테이블

Codex·Claude Code가 브라우저 동의로 MCP에 연결하면 인증 서버가 연결 하나를 남깁니다([ADR 0020](adr/0020-mcp-oauth-browser-consent.md)).
인증 서버만 읽고 씁니다.

DB에는 연결만 둡니다. 나머지는 수명이 정해진 Redis 값입니다.

- 도구 등록(동적 등록으로 받은 `client_id`, 도구가 적은 이름, 루프백 리디렉션 주소): 쓰지 않으면 7일 뒤 사라집니다.
- 동의를 기다리거나 코드 교환을 기다리는 인가 요청: 10분(인가 코드는 5분). `state`와 인가 코드는 해시를 키로 씁니다.
- 리프레시 토큰 버전: 연결마다 하나. 리프레시 토큰(JWT)에 연결 ID와 버전이 들어 있고, 지금 버전만 쓸 수 있습니다. 쓰고 버린 버전을 다시 쓰면 연결을 끊습니다.

동의는 따로 저장하지 않습니다. 연결이 곧 동의이고, 새로 연결할 때마다 동의 화면을 거칩니다.

### `agent_client_connection` (AI 도구 연결)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `agent_client_connection_id` | UUID | ✔ | | 연결 ID (PK). 액세스 토큰의 `sid`. 공통 JWT 검증이 `sid`를 UUID로 요구하고, DB에 넣기 전(인가 요청 단계)에 정해지므로 IDENTITY가 아닌 UUID입니다. |
| `member_id` | BIGINT | ✔ | | 회원 ID (FK → `member`) |
| `tool` | `ai_tool` | ✔ | | 도구. 도구가 등록할 때 적은 이름으로 정하고(흉내 낼 수 있음), 목록에 없으면 `ETC` |
| `client_id` | VARCHAR(100) | ✔ | | 에이전트 식별자(OAuth `client_id`, `mcp-<UUID>`). 도구가 처음 연결할 때 등록해 받고 그 PC에서 다시 씁니다. |
| `created_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 연결일시 |
| `updated_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 마지막 토큰 갱신 일시. 인증 서버가 갱신할 때 직접 씁니다. |

- 같은 도구로 여러 연결을 가질 수 있습니다(PC마다 하나).
- 7일 넘게 갱신하지 않은 연결은 인증 서버의 정리 배치(1시간마다)가 지웁니다. 역할이 바뀐 회원의 연결은 모두 지우고, 비활성 회원은 토큰을 갱신할 수 없습니다.

## 접속 기록 테이블

사용자 앱의 일별 접속(DAU)을 남기는 테이블입니다(S15P31A406-189). ClickHouse를 쓰지 않기로 해서(10/22) PostgreSQL에 둡니다.
인증 서버가 쓰고, 운영 관리가 읽어 마지막 접속(비활성 앱 감지)·수집 공백일·활용도(DAU·MAU)를 계산하고 오래된 행을 지웁니다.

### `app_daily_access` (앱 일별 접속 기록)

(앱, 환경, 회원, KST 날짜)마다 한 행입니다. 요청마다 쌓지 않고, 같은 날 다시 접속하면 `last_accessed_at`만 더 큰 값으로 바꿉니다.

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `app_id` | BIGINT | ✔ | | 앱 ID (PK, FK → `app`) |
| `env` | `app_env` | ✔ | | 환경 (PK) |
| `access_date` | DATE | ✔ | | 접속 날짜, KST (PK) |
| `member_id` | BIGINT | ✔ | | 접속한 회원 ID (PK, FK → `member`) |
| `last_accessed_at` | TIMESTAMPTZ | ✔ | | 그날 마지막 접속 일시. 5분 간격으로 기록하므로 실제보다 최대 5분 이를 수 있습니다. |

기록 계약(10/23, 인증 서버·운영 관리 합의):

- **접속의 기준**: 인증 서버가 허용한 문서 요청(`GET` + `Sec-Fetch-Mode=navigate` + `Sec-Fetch-Dest=document`)입니다. 계측 토큰 요청(헬스체크·지표 수집), 거절한 요청, API·정적 파일 요청은 넣지 않습니다. 앱 응답 결과(500 등)와 SPA 안의 화면 이동은 따지지 않습니다.
- **쓰기**: 인증 서버가 Redis로 (앱, 환경, 회원, KST 날짜)마다 5분에 한 번만 `INSERT … ON CONFLICT (app_id, env, access_date, member_id) DO UPDATE SET last_accessed_at = GREATEST(app_daily_access.last_accessed_at, EXCLUDED.last_accessed_at)`로 씁니다. 기록이 실패해도 인증은 막지 않습니다.
- **읽기**: 운영 관리가 활용도·비활성 판정에 조회합니다. 관리자·승인자의 접속은 조회할 때 `member.role`로 뺍니다. 화면에는 사용자 수만 보여 줍니다. 배포 플랫폼은 즐겨찾기 목록(FAV-01)의 정렬에 앱마다 운영(`PROD`) 최근 30일 행 수(조회수)만 셉니다(S15P31A406-294). 회원별 기록은 내보내지 않습니다.
- **보관**: 100일이 지난 행(`access_date`가 KST 오늘보다 100일 넘게 이전)은 운영 관리 정리 배치(매일 00:30)가 지웁니다. 활용도 조회는 최대 90일입니다.

요청 시각 캡처·비동기 작업 제한·실패 후 재시도·배포 순서는 [인증 서버 구현 계약](../../../auth/README.md#앱-일별-접속-기록-189번-후속-구현)을 따릅니다.

## 문의 테이블

배포 포털 문의 게시판(S15P31A406-434, [0021](db-changes/0021-2026-11-03-inquiry.md))이 씁니다. 배포 플랫폼만 읽고 씁니다. 기록을 남기려고 글을 고치거나 지우지 않습니다. 로그인한 사용자는 모두 볼 수 있고, `SECURITY_INCIDENT` 문의만 작성자와 관리자가 봅니다(API가 거름).

### `inquiry` (문의)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `inquiry_id` | BIGINT | ✔ | IDENTITY | 문의 ID(PK). 화면의 문의 번호(「문의 #123」) |
| `author_id` | BIGINT | ✔ | | 작성자 회원 ID (FK → `member`) |
| `app_id` | BIGINT | | | 관련 앱 ID (FK → `app`, 앱 행을 지우면 NULL). 앱 만들기 전 · 플랫폼 전체 문의는 NULL |
| `inquiry_type` | `inquiry_type` | ✔ | | 문의 유형. 카테고리(보안 · 배포 플랫폼 · 데이터 · 기타)는 유형에서 정합니다. 관리자가 바꿀 수 있습니다. |
| `title` | VARCHAR(100) | ✔ | | 제목(앞뒤 공백을 뺀 값) |
| `content` | TEXT | ✔ | | 내용(4000자 이하) |
| `error_code` | VARCHAR(50) | | | 오류 코드 |
| `error_message` | VARCHAR(300) | | | 민감정보를 뺀 오류 메시지 한 줄 |
| `status` | `inquiry_status` | ✔ | `'RECEIVED'` | 상태(접수 · 처리 중 · 추가 정보 요청 · 답변 완료 · 종료) |
| `source` | `inquiry_source` | ✔ | | 접수 경로(MCP · 포털) |
| `created_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 접수 일시 |
| `updated_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 마지막으로 답 · 상태 · 분류가 바뀐 일시(목록 정렬) |
| `closed_at` | TIMESTAMPTZ | | | 종료 일시. `CLOSED`일 때만 있음 |

- **중복 접수 막기**: 부분 고유 인덱스 `uk_inquiry_open_duplicate`가 종료되지 않은 문의 가운데 (작성자, 문의 유형, 관련 앱, 제목)이 같은 행을 하나만 허용합니다. 관련 앱이 없으면 0으로 봅니다. MCP 재시도가 동시에 와도 한 건만 생기고, API는 기존 문의를 돌려줍니다.

### `inquiry_reply` (문의 답 · 변경 기록)

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `inquiry_reply_id` | BIGINT | ✔ | IDENTITY | 답 ID (PK) |
| `inquiry_id` | BIGINT | ✔ | | 문의 ID (FK → `inquiry`, 문의 행을 지우면 함께 지움) |
| `author_id` | BIGINT | ✔ | | 쓴 회원 ID (FK → `member`). 변경 기록은 바꾼 관리자 |
| `content` | TEXT | ✔ | | 답 내용(4000자 이하) 또는 변경 기록 문장 |
| `system` | BOOLEAN | ✔ | `false` | 관리자가 문의 유형 · 상태를 바꾸거나 작성자가 글을 고친 기록이면 `true` |
| `created_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 쓴 일시 |

### `inquiry_attachment` (문의 첨부)

글과 답에 붙인 스크린샷 · 파일의 메타데이터입니다([0024](db-changes/0024-2026-11-04-inquiry-attachment.md), S15P31A406-491). 파일은 가이드 버킷 `inquiries/{inquiryId}/{UUID}`에 있습니다.

| 컬럼 | 타입 | NN | 기본값 | 설명 |
| --- | --- | --- | --- | --- |
| `inquiry_attachment_id` | BIGINT | ✔ | IDENTITY | 첨부 ID (PK) |
| `inquiry_id` | BIGINT | ✔ | | 문의 ID (FK → `inquiry`, 문의 행을 지우면 함께 지움) |
| `inquiry_reply_id` | BIGINT | | | 답 ID (FK → `inquiry_reply`, 답 행을 지우면 함께 지움). NULL이면 글에 붙은 첨부 |
| `uploader_id` | BIGINT | ✔ | | 올린 회원 ID (FK → `member`) |
| `file_name` | VARCHAR(255) | ✔ | | 올린 파일 이름(경로 · 제어 문자를 뺀 값) |
| `content_type` | VARCHAR(100) | ✔ | | 서버가 파일 앞부분으로 정한 형식(`image/png` 등) |
| `size_bytes` | BIGINT | ✔ | | 파일 크기(바이트, 1 이상) |
| `storage_key` | VARCHAR(300) | ✔ | | S3 객체 키(고유) |
| `created_at` | TIMESTAMPTZ | ✔ | `CURRENT_TIMESTAMP` | 올린 일시 |
| `removed_at` | TIMESTAMPTZ | | | 뺀 일시. 있으면 응답 · 내려받기에서 빠지고, S3 파일은 남습니다 |

## 인덱스와 외래 키

| 종류 | 이름 | 대상 |
| --- | --- | --- |
| UNIQUE | `uk_member_sso_subject` | `member(sso_subject)` |
| UNIQUE (부분) | `uk_app_domain` | `app(domain)`, `status <> 'DISPOSED'`인 행만 |
| UNIQUE (부분) | `uk_app_name` | `app(name)`, `status <> 'DISPOSED'`인 행만 |
| UNIQUE | `uk_template_name` | `template(name)` |
| CHECK | `ck_data_source_permission` | `data_source.permission`이 하나 이상 |
| CHECK | `ck_data_source_data_schema` | `data_source.data_schema`와 `data_schema_format`이 함께 있거나 함께 없음 |
| INDEX | `ix_app_owner_id` | `app(owner_id)` |
| INDEX | `ix_app_template_id` | `app(template_id)` |
| INDEX | `ix_app_daily_access_access_date` | `app_daily_access(access_date)`. 기간 조회와 오래된 행 삭제 |
| INDEX | `ix_app_data_source_data_source_id` | `app_data_source(data_source_id)` |
| INDEX | `ix_app_favorite_app_id` | `app_favorite(app_id)`. 앱 행을 지울 때 연쇄 삭제 |
| INDEX | `ix_notification_recipient_id` | `notification(recipient_id)` |
| INDEX | `ix_publish_request_app_id` | `publish_request(app_id)` |
| INDEX | `ix_publish_request_requester_id` | `publish_request(requester_id)` |
| INDEX | `ix_publish_request_reviewer_id` | `publish_request(reviewer_id)` |
| UNIQUE (부분) | `uk_publish_request_app_pending` | `publish_request(app_id)`, `status IN ('PENDING', 'PROMOTING')`인 행만. 앱마다 승인 대기·전환 중 요청은 하나뿐입니다. |
| CHECK | `ck_publish_request_promotion` | `publish_request`의 상태와 전환 칸(`promotion_step`, `promotion_step_at`, `promotion_error`)이 맞음([공개 승인 전환](#공개-승인-전환)) |
| INDEX | `ix_app_database_app_id_env` | `app_database(app_id, env)` |
| INDEX | `ix_app_database_publish_request_id` | `app_database(publish_request_id)` |
| UNIQUE (부분) | `uk_app_database_active` | `app_database(app_id, env)`, `status = 'ACTIVE'`인 행만. 앱·환경마다 쓰는 DB는 하나 |
| CHECK | `ck_app_database_dropped` | `status = 'DROPPED'`이면 `dropped_at`이 있고, 아니면 없음 |
| INDEX | `ix_app_rollback_app_id` | `app_rollback(app_id)`. 앱의 가장 최근 롤백(DEP-12) |
| INDEX | `ix_app_rollback_requester_id` | `app_rollback(requester_id)` |
| INDEX | `ix_app_rollback_publish_request_id` | `app_rollback(publish_request_id)` |
| UNIQUE | `uk_app_rollback_deployment_id` | `app_rollback(deployment_id)`. 복원한 공개 DB(`app_database.deployment_id`)와 잇습니다. |
| UNIQUE (부분) | `uk_app_rollback_in_progress` | `app_rollback(app_id)`, `status = 'IN_PROGRESS'`인 행만. 앱마다 진행 중인 롤백은 하나 |
| CHECK | `ck_app_rollback_finished` | `status = 'IN_PROGRESS'`이면 `finished_at`이 없고, 아니면 있음 |
| CHECK | `ck_app_rollback_error` | `status = 'FAILED'`이면 `error`가 있고, 아니면 없음 |
| INDEX | `ix_app_sql_audit_app_id_executed_at` | `app_sql_audit(app_id, executed_at)`. 앱별 실행 기록(SQL-03) |
| INDEX | `ix_app_sql_audit_app_database_id` | `app_sql_audit(app_database_id)` |
| INDEX | `ix_app_sql_audit_member_id` | `app_sql_audit(member_id)` |
| INDEX | `ix_app_sql_audit_executed_at` | `app_sql_audit(executed_at)`. 1년 지난 행 정리 |
| INDEX | `ix_publish_request_data_source_data_source_id` | `publish_request_data_source(data_source_id)` |
| INDEX | `ix_inquiry_author_id_status` | `inquiry(author_id, status)`. 내 문의(INQ-02 `mine=true`)와 중복 검사 |
| INDEX | `ix_inquiry_status_updated_at` | `inquiry(status, updated_at)`. 문의 목록(INQ-02)의 상태 필터 · 최근 변경순 |
| INDEX | `ix_inquiry_app_id` | `inquiry(app_id)`. 앱 행을 지울 때 NULL로 바꿈 |
| UNIQUE (부분) | `uk_inquiry_open_duplicate` | `inquiry(author_id, inquiry_type, COALESCE(app_id, 0), title)`, `status <> 'CLOSED'`인 행만. 중복 접수 막기 |
| CHECK | `ck_inquiry_closed` | `status = 'CLOSED'`이면 `closed_at`이 있고, 아니면 없음 |
| INDEX | `ix_inquiry_reply_inquiry_id` | `inquiry_reply(inquiry_id)` |
| INDEX | `ix_inquiry_reply_author_id` | `inquiry_reply(author_id)` |
| INDEX | `ix_inquiry_attachment_inquiry_id` | `inquiry_attachment(inquiry_id)`. 상세의 글 · 답 첨부 |
| INDEX | `ix_inquiry_attachment_inquiry_reply_id` | `inquiry_attachment(inquiry_reply_id)` |
| INDEX | `ix_inquiry_attachment_uploader_id` | `inquiry_attachment(uploader_id)` |
| UNIQUE | `uk_inquiry_attachment_storage_key` | `inquiry_attachment(storage_key)` |
| CHECK | `ck_inquiry_attachment_size` | `size_bytes > 0` |
| INDEX | `ix_publish_request_access_member_member_id` | `publish_request_access_member(member_id)` |
| FK | `fk_app_owner` | `app.owner_id` → `member.member_id` |
| FK | `fk_app_template` | `app.template_id` → `template.template_id` |
| FK | `fk_app_daily_access_app` | `app_daily_access.app_id` → `app.app_id` |
| FK | `fk_app_daily_access_member` | `app_daily_access.member_id` → `member.member_id` |
| FK | `fk_app_favorite_app` | `app_favorite.app_id` → `app.app_id`, `ON DELETE CASCADE` |
| FK | `fk_app_favorite_member` | `app_favorite.member_id` → `member.member_id`, `ON DELETE CASCADE` |
| FK | `fk_app_ds_app` | `app_data_source.app_id` → `app.app_id` |
| FK | `fk_app_ds_ds` | `app_data_source.data_source_id` → `data_source.data_source_id` |
| FK | `fk_noti_recipient` | `notification.recipient_id` → `member.member_id` |
| FK | `fk_publish_app` | `publish_request.app_id` → `app.app_id` |
| FK | `fk_publish_requester` | `publish_request.requester_id` → `member.member_id` |
| FK | `fk_publish_request_reviewer_id` | `publish_request.reviewer_id` → `member.member_id` |
| FK | `fk_prds_request` | `publish_request_data_source.publish_request_id` → `publish_request.publish_request_id` |
| FK | `fk_prds_ds` | `publish_request_data_source.data_source_id` → `data_source.data_source_id` |
| FK | `fk_prad_request` | `publish_request_access_department.publish_request_id` → `publish_request.publish_request_id` |
| FK | `fk_pram_request` | `publish_request_access_member.publish_request_id` → `publish_request.publish_request_id` |
| FK | `fk_pram_member` | `publish_request_access_member.member_id` → `member.member_id` |
| FK | `fk_app_database_app` | `app_database.app_id` → `app.app_id` |
| FK | `fk_app_database_publish_request` | `app_database.publish_request_id` → `publish_request.publish_request_id` |
| FK | `fk_app_rollback_app` | `app_rollback.app_id` → `app.app_id` |
| FK | `fk_app_rollback_requester` | `app_rollback.requester_id` → `member.member_id` |
| FK | `fk_app_rollback_publish_request` | `app_rollback.publish_request_id` → `publish_request.publish_request_id` |
| FK | `fk_app_sql_audit_app` | `app_sql_audit.app_id` → `app.app_id` |
| FK | `fk_app_sql_audit_app_database` | `app_sql_audit.app_database_id` → `app_database.app_database_id` |
| FK | `fk_app_sql_audit_member` | `app_sql_audit.member_id` → `member.member_id` |
| FK | `fk_inquiry_author` | `inquiry.author_id` → `member.member_id` |
| FK | `fk_inquiry_app` | `inquiry.app_id` → `app.app_id`, `ON DELETE SET NULL` |
| FK | `fk_inquiry_reply_inquiry` | `inquiry_reply.inquiry_id` → `inquiry.inquiry_id`, `ON DELETE CASCADE` |
| FK | `fk_inquiry_reply_author` | `inquiry_reply.author_id` → `member.member_id` |
| FK | `fk_inquiry_attachment_inquiry` | `inquiry_attachment.inquiry_id` → `inquiry.inquiry_id`, `ON DELETE CASCADE` |
| FK | `fk_inquiry_attachment_reply` | `inquiry_attachment.inquiry_reply_id` → `inquiry_reply.inquiry_reply_id`, `ON DELETE CASCADE` |
| FK | `fk_inquiry_attachment_uploader` | `inquiry_attachment.uploader_id` → `member.member_id` |
| INDEX | `ix_lifecycle_event_app_id_created_at` | `lifecycle_event(app_id, created_at)` (운영 관리 전용) |
| INDEX | `ix_lifecycle_event_actor_id` | `lifecycle_event(actor_id)` (운영 관리 전용) |
| FK | `fk_lifecycle_event_app` | `lifecycle_event.app_id` → `app.app_id` (운영 관리 전용) |
| FK | `fk_lifecycle_event_actor` | `lifecycle_event.actor_id` → `member.member_id` (운영 관리 전용) |
| FK | `fk_app_health_app` | `app_health.app_id` → `app.app_id` (운영 관리 전용) |
| INDEX | `ix_agent_client_connection_member_id` | `agent_client_connection(member_id)` (AI 도구 연결, 내 연결 목록·역할 변경 시 해제) |
| FK | `fk_agent_client_connection_member` | `agent_client_connection.member_id` → `member.member_id` |

## 원본 DDL

실행하는 DDL은 인증·배포·운영 관리 공통 원본 [`common/db/schema.sql`](../../../common/db/schema.sql) 하나입니다. ERD 도구에서 내보낸 DDL(공통 테이블)에 인증 서버의 회원 수정일시 트리거와 운영 관리 전용 객체를 더한 것이며, 빈 DB에 한 번 실행합니다(`CREATE TYPE`과 FK 추가는 다시 실행하면 실패합니다). 열거형은 `CREATE TYPE ... AS ENUM`으로 만들고, PostgreSQL에는 컬럼 단위 `ON UPDATE`가 없어서 `updated_at`은 트리거로 갱신합니다. 이미 있는 DB에 적용할 변경 SQL은 [DB 변경 이력](db-changes/README.md)에 있습니다.

### 2026-10-30 Lifecycle 변경(0015)

새 정책은 미접속 30일 중단·중단 90일 뒤 삭제이고, 중단·삭제 모두 7일 전에 담당자와 관리자에게 알린 뒤 알림 7일 뒤보다 앞당기지 않습니다. 중단은 앱 DB를 `stopped/`로 백업한 뒤 지우고 정의·이미지·설정을 보존합니다. 재시작(RESTART)은 DB를 복원한 뒤 같은 이미지로 실행하고, 성공하면 중단 백업을 지운 뒤 `BACKUP_DELETED`를 남깁니다. `EXECUTION_RESUMED`는 재시작의 최초 실행 재개 시각(리더가 바뀌어도 기동 기한을 늘리지 않음), `EXECUTION_STOPPED`는 중단의 실행 정지 진행 표식(다시 실행해도 이미 멈춘 앱을 실패로 닫지 않음)입니다. 최종 삭제는 `DISPOSED`와 `PURGED`를 함께 기록하므로 복구할 수 없습니다. 새 테이블·컬럼은 없고 이벤트 열거형과 `ops_app_lifecycle` 판정만 바뀝니다. 운영 적용 상태는 [DB 변경 0015](db-changes/0015-2026-10-30-stop-backup-delete.md)를 따릅니다. 중단 중 확인용 배포를 하면 삭제 기준일이 중지일과 그 배포일(`app.last_accessed_at`) 중 늦은 날이 됩니다([DB 변경 0016](db-changes/0016-2026-11-02-stopped-app-redeploy-dispose-date.md), S15P31A406-399).

## 2026-11-04 Lifecycle 안전성(DB 변경 0026)

| 테이블 | 키·열 | 의미 |
| --- | --- | --- |
| `access_collection_sample` | `checked_at` PK(timestamptz), `healthy` boolean | 인증 수집기의 분 단위 점검 증거. 트래픽·개인정보를 넣지 않음 |
| `app_db_recovery` | `app_id` PK/FK → app, `unlock_needed`, `notified_at`, `created_at` | 실패한 쓰기 잠금 해제·이전 DB 백업 재시도와 중복 알림 방지 |

`ops_access_collection_gaps(timestamptz)`는 실제 점검 실패·5분 초과 공백을 반환합니다. `ops_app_lifecycle(date)`는 접속 일시·심사 시작 일시로 예고를 무효화합니다. 운영 적용은 DB 변경 0026의 up/down SQL을 따릅니다.
