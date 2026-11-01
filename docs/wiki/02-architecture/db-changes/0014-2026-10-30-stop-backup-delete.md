# 0014. 중단 시 DB 백업·삭제와 중단 후 90일 최종 삭제

- 담당자: 운영 관리 담당(사용자 요청으로 Codex 구현)
- 관련: S15P31A406-350, ADR 0039
- 운영 적용 상태: **미적용. 사람이 승인 후 수동 적용합니다.**

## 변경과 적용 순서

`lifecycle_event_type`에 `BACKUP_DELETED`·`EXECUTION_RESUMED`를 추가하고 `ops_app_lifecycle`의 자동 중단·삭제 예정일·백업 대상을 변경합니다. 테이블·컬럼 추가는 없습니다. 미접속 30일 당일 중단, 중단 90일 뒤 삭제이며 삭제 7일 전에 알립니다. 이전 중단 앱에도 90일 기준을 적용하고, 이전 비활성 앱은 기존 복구 기한을 유지합니다. `PURGED` 기록이 있으면 복구하지 않습니다.

1. 대상 앱과 접속 기록을 검토하고 자동 정리 배치가 실행되지 않는 작업 창을 잡습니다.
2. Terraform IAM·Helm RBAC와 백업 모드를 먼저 준비합니다. 적용 명령은 사람이 실행합니다.
3. 아래 up SQL을 적용합니다. ENUM 추가는 커밋한 뒤 새 애플리케이션을 실행합니다.
4. 배포·운영 관리 백엔드를 함께 배포하고, 격리한 검증 앱으로 중단·복구·삭제를 확인한 뒤 자동 배치를 재개합니다.

## Up SQL

ENUM 추가를 먼저 실행하고 **커밋**한 뒤 함수를 적용합니다.

```sql
ALTER TYPE lifecycle_event_type ADD VALUE IF NOT EXISTS 'BACKUP_DELETED';
ALTER TYPE lifecycle_event_type ADD VALUE IF NOT EXISTS 'EXECUTION_RESUMED';
```

커밋 후 실행:

```sql
CREATE OR REPLACE FUNCTION "ops_app_lifecycle"("p_today" date)
RETURNS TABLE (
  "app_id" bigint,
  "status" "app_status",
  "reviewing" boolean,
  "inactive" boolean,
  "detected_on" date,
  "notified_on" date,
  "respond_until" date,
  "admin_notified" boolean,
  "auto_stop_target" boolean,
  "auto_stop_halted" boolean,
  "entered_on" date,
  "next_stage_on" date,
  "current_operation" text,
  "current_operation_started_at" timestamptz,
  "current_operation_actor_id" bigint,
  "last_operation" text,
  "last_operation_status" text,
  "last_operation_failed_step" varchar,
  "last_operation_detail" text,
  "last_operation_finished_at" timestamptz,
  "latest_backup_key" varchar,
  "latest_backup_at" timestamptz,
  "backup_target" text,
  "dispose_notice_due" boolean,
  "restorable" boolean
)
LANGUAGE sql STABLE AS $$
  WITH op_event AS (
    SELECT e.app_id, e.lifecycle_event_id, e.actor_id, e.failed_step, e.detail, e.created_at,
           ops_lifecycle_operation(e.event_type) AS operation,
           ops_lifecycle_result(e.event_type) AS result
    FROM lifecycle_event e
    WHERE ops_lifecycle_operation(e.event_type) IS NOT NULL
  ),
  latest_op AS (
    SELECT DISTINCT ON (o.app_id) o.* FROM op_event o ORDER BY o.app_id, o.lifecycle_event_id DESC
  ),
  latest_done AS (
    SELECT DISTINCT ON (o.app_id) o.* FROM op_event o WHERE o.result <> 'IN_PROGRESS'
    ORDER BY o.app_id, o.lifecycle_event_id DESC
  ),
  stage_entry AS (
    SELECT e.app_id,
           ops_kst_date(max(e.created_at) FILTER (WHERE e.event_type IN ('STOPPED', 'RESTORED'))) AS stopped_on,
           ops_kst_date(max(e.created_at) FILTER (WHERE e.event_type = 'ARCHIVED')) AS archived_on,
           ops_kst_date(max(e.created_at) FILTER (WHERE e.event_type = 'DISPOSED')) AS disposed_on,
           max(e.lifecycle_event_id) FILTER (WHERE e.event_type IN ('STOPPED', 'RESTORED')) AS stopped_event_id,
           max(e.lifecycle_event_id) FILTER (WHERE e.event_type = 'DISPOSE_NOTIFIED') AS dispose_notice_id
    FROM lifecycle_event e
    GROUP BY e.app_id
  ),
  -- 폐기 직전 백업(DISPOSED, 백업 뒤 실패한 DISPOSE_FAILED). 2단계 전에는 중지 때 만든 백업(STOPPED)
  -- made_at은 그 키를 처음 남긴 폐기 기록의 시각으로, 백업을 만든 때입니다. 다시 폐기해 앞선 시도의 백업을 쓰면 그 시도의 시각입니다.
  -- S3 수명 주기는 백업을 만든 날부터 90일을 세므로 백업 삭제일은 이 날짜로 계산합니다.
  -- 이번 중지(또는 복구) 뒤의 기록만 봅니다. 복구한 뒤 다시 폐기했는데 이번에 백업할 데이터가 없으면,
  -- 지난 폐기의 백업으로 백업 삭제일을 계산하지 않고 폐기일 + 90으로 둡니다.
  latest_backup AS (
    SELECT DISTINCT ON (e.app_id) e.app_id, e.backup_key, e.created_at,
           (SELECT min(f.created_at) FROM lifecycle_event f
            WHERE f.app_id = e.app_id AND f.backup_key = e.backup_key AND f.event_type IN ('STOPPED', 'DISPOSE_FAILED', 'DISPOSED')) AS made_at
    FROM lifecycle_event e
    LEFT JOIN stage_entry s ON s.app_id = e.app_id
    WHERE e.event_type IN ('STOPPED', 'DISPOSE_FAILED', 'DISPOSED') AND e.backup_key IS NOT NULL
      AND NOT EXISTS (SELECT 1 FROM lifecycle_event d WHERE d.app_id = e.app_id AND d.event_type = 'BACKUP_DELETED' AND d.backup_key = e.backup_key)
      AND e.lifecycle_event_id >= COALESCE(s.stopped_event_id, 0)
    ORDER BY e.app_id, e.lifecycle_event_id DESC
  ),
  latest_review AS (
    SELECT DISTINCT ON (r.app_id) r.app_id, r.status, r.closed_at
    FROM publish_request r
    ORDER BY r.app_id, r.created_at DESC, r.publish_request_id DESC
  ),
  latest_notice AS (
    SELECT DISTINCT ON (e.app_id) e.app_id, e.lifecycle_event_id AS notice_id, e.respond_until,
           ops_kst_date(e.created_at) AS notified_on
    FROM lifecycle_event e
    WHERE e.event_type = 'OWNER_NOTIFIED'
    ORDER BY e.app_id, e.lifecycle_event_id DESC
  ),
  -- 가장 최근 알림 뒤에 남은 기록: 알림을 무효로 만드는 기록, 관리자 알림, 자동 중지 실패
  after_notice AS (
    SELECT n.app_id,
           bool_or(x.event_type IN ('EXTENDED', 'RESTARTED', 'RESTORED')) AS reset,
           bool_or(x.event_type = 'ADMIN_NOTIFIED') AS admin_notified,
           count(*) FILTER (WHERE x.event_type = 'STOP_FAILED' AND x.actor_id IS NULL) AS auto_stop_failures
    FROM latest_notice n
    JOIN lifecycle_event x ON x.app_id = n.app_id AND x.lifecycle_event_id > n.notice_id
    GROUP BY n.app_id
  ),
  base AS (
    SELECT a.app_id, a.status,
           COALESCE(r.status IN ('PENDING', 'PROMOTING')
             OR (r.status = 'CHANGE_REQUIRED' AND ops_kst_date(r.closed_at) + 30 >= p_today), false) AS reviewing,
           ops_kst_date(COALESCE(a.last_accessed_at, a.created_at)) AS base_on,
           GREATEST(ops_kst_date(COALESCE(a.last_accessed_at, a.created_at)) + 30, ops_kst_date(a.expires_at)) AS detected_on,
           n.notice_id, n.notified_on, n.respond_until,
           COALESCE(an.reset, false) AS notice_reset,
           COALESCE(an.admin_notified, false) AS admin_notified,
           COALESCE(an.auto_stop_failures, 0) AS auto_stop_failures,
           -- 폐기 전 백업 대상(9.3.5): 「앱 전용 DB」 데이터 소스가 있고 공개 DB가 있으면 APP_DB(ADR 0035), 아니면 NONE.
           -- SHARED_DB_TABLES는 운영 관리가 APP_DB로 옮길 때까지(S15P31A406-350) 남겨 두는 이전 판정이고, 테이블명(key)이 있는 앱 전용 테이블만 대상입니다.
           -- 테이블명이 없는 앱 전용 테이블 권한과 FE_BE_DB의 pod 안 DB(데이터 볼륨이 없어 중지 때 이미 사라짐)는 백업·삭제할 데이터가 없어 NONE입니다.
           CASE
             WHEN EXISTS (
               SELECT 1 FROM app_data_source ads
               JOIN data_source ds ON ds.data_source_id = ads.data_source_id
               WHERE ads.app_id = a.app_id AND ds.target = 'SHARED_RDBMS' AND 'PRIVATE_APP_TABLE' = ANY (ds.permission)
             ) AND EXISTS (
               SELECT 1 FROM app_database d WHERE d.app_id = a.app_id
             ) THEN 'APP_DB'
             WHEN a.type IN ('FE_BE', 'FE_BE_DB') AND EXISTS (
               SELECT 1 FROM app_data_source ads
               JOIN data_source ds ON ds.data_source_id = ads.data_source_id
               WHERE ads.app_id = a.app_id AND ds.target = 'SHARED_RDBMS' AND 'PRIVATE_APP_TABLE' = ANY (ds.permission)
                 AND ds.key IS NOT NULL
             ) THEN 'SHARED_DB_TABLES'
             ELSE 'NONE'
           END AS backup_target
    FROM app a
    LEFT JOIN latest_review r ON r.app_id = a.app_id
    LEFT JOIN latest_notice n ON n.app_id = a.app_id
    LEFT JOIN after_notice an ON an.app_id = a.app_id
  ),
  judged AS (
    SELECT b.*,
           b.status IN ('DEVELOPING', 'OPERATING') AND NOT b.reviewing AND b.detected_on <= p_today AS is_inactive
    FROM base b
  ),
  -- 비활성이고, 알림 뒤에 접속·연장·재시작·복구가 없어 알림이 유효한 앱
  noticed AS (
    SELECT j.*,
           j.is_inactive AND j.notice_id IS NOT NULL AND j.base_on <= j.notified_on AND NOT j.notice_reset AS notified
    FROM judged j
  )
  SELECT j.app_id,
         j.status,
         j.reviewing,
         j.is_inactive,
         CASE WHEN j.is_inactive THEN j.detected_on END,
         CASE WHEN j.notified THEN j.notified_on END,
         CASE WHEN j.notified THEN j.respond_until END,
         j.notified AND j.admin_notified,
         j.is_inactive,
         j.notified AND j.auto_stop_failures >= 3,
         CASE j.status
           WHEN 'STOPPED' THEN s.stopped_on
           WHEN 'ARCHIVED' THEN s.archived_on
           WHEN 'DISPOSED' THEN s.disposed_on
           ELSE CASE WHEN j.is_inactive THEN j.detected_on END
         END,
         CASE j.status
           WHEN 'STOPPED' THEN s.stopped_on + 90
           WHEN 'ARCHIVED' THEN s.stopped_on + 90
           WHEN 'DISPOSED' THEN CASE WHEN ops_app_restorable(j.app_id) THEN COALESCE(ops_kst_date(lb.made_at), s.disposed_on) + 90 END
           ELSE CASE WHEN j.is_inactive THEN j.detected_on END
         END,
         CASE WHEN lo.result = 'IN_PROGRESS' THEN lo.operation END,
         CASE WHEN lo.result = 'IN_PROGRESS' THEN lo.created_at END,
         CASE WHEN lo.result = 'IN_PROGRESS' THEN lo.actor_id END,
         ld.operation,
         ld.result,
         ld.failed_step,
         ld.detail,
         ld.created_at,
         CASE WHEN j.status <> 'DISPOSED' OR ops_app_restorable(j.app_id) THEN lb.backup_key END,
         CASE WHEN j.status <> 'DISPOSED' OR ops_app_restorable(j.app_id) THEN COALESCE(lb.made_at, lb.created_at) END,
         j.backup_target,
         -- 폐기 예고(9.3.8): 중지 23일째부터 폐기일 전까지, 진행 중 작업이 없고 이번 중지 뒤에 예고하지 않았으면
         j.status = 'STOPPED' AND COALESCE(lo.result, '') <> 'IN_PROGRESS'
           AND s.stopped_on + 83 <= p_today AND p_today < s.stopped_on + 90
           AND COALESCE(s.dispose_notice_id < s.stopped_event_id, true),
         ops_app_restorable(j.app_id)
  FROM noticed j
  LEFT JOIN stage_entry s ON s.app_id = j.app_id
  LEFT JOIN latest_op lo ON lo.app_id = j.app_id
  LEFT JOIN latest_done ld ON ld.app_id = j.app_id
  LEFT JOIN latest_backup lb ON lb.app_id = j.app_id
$$;
```

## Down SQL

자동 배치를 멈추고 새 이벤트를 해석할 수 있는 호환 바이너리를 유지한 채 함수 정책을 되돌립니다. BACKUP_DELETED·EXECUTION_RESUMED 기록이 생성된 뒤에는 이 값을 모르는 이전 바이너리로 바로 되돌리지 않습니다. 이미 삭제한 DB·리소스는 down SQL로 복원되지 않습니다. 새 중단 백업이 있는 앱은 먼저 복구하거나 별도로 보존해야 합니다. PostgreSQL ENUM 값은 감사 이력 때문에 제거하지 않습니다.

```sql
CREATE OR REPLACE FUNCTION "ops_app_lifecycle"("p_today" date)
RETURNS TABLE (
  "app_id" bigint,
  "status" "app_status",
  "reviewing" boolean,
  "inactive" boolean,
  "detected_on" date,
  "notified_on" date,
  "respond_until" date,
  "admin_notified" boolean,
  "auto_stop_target" boolean,
  "auto_stop_halted" boolean,
  "entered_on" date,
  "next_stage_on" date,
  "current_operation" text,
  "current_operation_started_at" timestamptz,
  "current_operation_actor_id" bigint,
  "last_operation" text,
  "last_operation_status" text,
  "last_operation_failed_step" varchar,
  "last_operation_detail" text,
  "last_operation_finished_at" timestamptz,
  "latest_backup_key" varchar,
  "latest_backup_at" timestamptz,
  "backup_target" text,
  "dispose_notice_due" boolean,
  "restorable" boolean
)
LANGUAGE sql STABLE AS $$
  WITH op_event AS (
    SELECT e.app_id, e.lifecycle_event_id, e.actor_id, e.failed_step, e.detail, e.created_at,
           ops_lifecycle_operation(e.event_type) AS operation,
           ops_lifecycle_result(e.event_type) AS result
    FROM lifecycle_event e
    WHERE ops_lifecycle_operation(e.event_type) IS NOT NULL
  ),
  latest_op AS (
    SELECT DISTINCT ON (o.app_id) o.* FROM op_event o ORDER BY o.app_id, o.lifecycle_event_id DESC
  ),
  latest_done AS (
    SELECT DISTINCT ON (o.app_id) o.* FROM op_event o WHERE o.result <> 'IN_PROGRESS'
    ORDER BY o.app_id, o.lifecycle_event_id DESC
  ),
  stage_entry AS (
    SELECT e.app_id,
           ops_kst_date(max(e.created_at) FILTER (WHERE e.event_type IN ('STOPPED', 'RESTORED'))) AS stopped_on,
           ops_kst_date(max(e.created_at) FILTER (WHERE e.event_type = 'ARCHIVED')) AS archived_on,
           ops_kst_date(max(e.created_at) FILTER (WHERE e.event_type = 'DISPOSED')) AS disposed_on,
           max(e.lifecycle_event_id) FILTER (WHERE e.event_type IN ('STOPPED', 'RESTORED')) AS stopped_event_id,
           max(e.lifecycle_event_id) FILTER (WHERE e.event_type = 'DISPOSE_NOTIFIED') AS dispose_notice_id
    FROM lifecycle_event e
    GROUP BY e.app_id
  ),
  -- 폐기 직전 백업(DISPOSED, 백업 뒤 실패한 DISPOSE_FAILED). 2단계 전에는 중지 때 만든 백업(STOPPED)
  -- made_at은 그 키를 처음 남긴 폐기 기록의 시각으로, 백업을 만든 때입니다. 다시 폐기해 앞선 시도의 백업을 쓰면 그 시도의 시각입니다.
  -- S3 수명 주기는 백업을 만든 날부터 90일을 세므로 백업 삭제일은 이 날짜로 계산합니다.
  -- 이번 중지(또는 복구) 뒤의 기록만 봅니다. 복구한 뒤 다시 폐기했는데 이번에 백업할 데이터가 없으면,
  -- 지난 폐기의 백업으로 백업 삭제일을 계산하지 않고 폐기일 + 90으로 둡니다.
  latest_backup AS (
    SELECT DISTINCT ON (e.app_id) e.app_id, e.backup_key, e.created_at,
           (SELECT min(f.created_at) FROM lifecycle_event f
            WHERE f.app_id = e.app_id AND f.backup_key = e.backup_key AND f.event_type IN ('DISPOSE_FAILED', 'DISPOSED')) AS made_at
    FROM lifecycle_event e
    LEFT JOIN stage_entry s ON s.app_id = e.app_id
    WHERE e.event_type IN ('STOPPED', 'DISPOSE_FAILED', 'DISPOSED') AND e.backup_key IS NOT NULL
      AND e.lifecycle_event_id >= COALESCE(s.stopped_event_id, 0)
    ORDER BY e.app_id, e.lifecycle_event_id DESC
  ),
  latest_review AS (
    SELECT DISTINCT ON (r.app_id) r.app_id, r.status, r.closed_at
    FROM publish_request r
    ORDER BY r.app_id, r.created_at DESC, r.publish_request_id DESC
  ),
  latest_notice AS (
    SELECT DISTINCT ON (e.app_id) e.app_id, e.lifecycle_event_id AS notice_id, e.respond_until,
           ops_kst_date(e.created_at) AS notified_on
    FROM lifecycle_event e
    WHERE e.event_type = 'OWNER_NOTIFIED'
    ORDER BY e.app_id, e.lifecycle_event_id DESC
  ),
  -- 가장 최근 알림 뒤에 남은 기록: 알림을 무효로 만드는 기록, 관리자 알림, 자동 중지 실패
  after_notice AS (
    SELECT n.app_id,
           bool_or(x.event_type IN ('EXTENDED', 'RESTARTED', 'RESTORED')) AS reset,
           bool_or(x.event_type = 'ADMIN_NOTIFIED') AS admin_notified,
           count(*) FILTER (WHERE x.event_type = 'STOP_FAILED' AND x.actor_id IS NULL) AS auto_stop_failures
    FROM latest_notice n
    JOIN lifecycle_event x ON x.app_id = n.app_id AND x.lifecycle_event_id > n.notice_id
    GROUP BY n.app_id
  ),
  base AS (
    SELECT a.app_id, a.status,
           COALESCE(r.status IN ('PENDING', 'PROMOTING')
             OR (r.status = 'CHANGE_REQUIRED' AND ops_kst_date(r.closed_at) + 30 >= p_today), false) AS reviewing,
           ops_kst_date(COALESCE(a.last_accessed_at, a.created_at)) AS base_on,
           GREATEST(ops_kst_date(COALESCE(a.last_accessed_at, a.created_at)) + 30, ops_kst_date(a.expires_at)) AS detected_on,
           n.notice_id, n.notified_on, n.respond_until,
           COALESCE(an.reset, false) AS notice_reset,
           COALESCE(an.admin_notified, false) AS admin_notified,
           COALESCE(an.auto_stop_failures, 0) AS auto_stop_failures,
           -- 폐기 전 백업 대상(9.3.5): 「앱 전용 DB」 데이터 소스가 있고 공개 DB가 있으면 APP_DB(ADR 0035), 아니면 NONE.
           -- SHARED_DB_TABLES는 운영 관리가 APP_DB로 옮길 때까지(S15P31A406-350) 남겨 두는 이전 판정이고, 테이블명(key)이 있는 앱 전용 테이블만 대상입니다.
           -- 테이블명이 없는 앱 전용 테이블 권한과 FE_BE_DB의 pod 안 DB(데이터 볼륨이 없어 중지 때 이미 사라짐)는 백업·삭제할 데이터가 없어 NONE입니다.
           CASE
             WHEN EXISTS (
               SELECT 1 FROM app_data_source ads
               JOIN data_source ds ON ds.data_source_id = ads.data_source_id
               WHERE ads.app_id = a.app_id AND ds.target = 'SHARED_RDBMS' AND 'PRIVATE_APP_TABLE' = ANY (ds.permission)
             ) AND EXISTS (
               SELECT 1 FROM app_database d WHERE d.app_id = a.app_id AND d.env = 'PROD' AND d.status = 'ACTIVE'
             ) THEN 'APP_DB'
             WHEN a.type IN ('FE_BE', 'FE_BE_DB') AND EXISTS (
               SELECT 1 FROM app_data_source ads
               JOIN data_source ds ON ds.data_source_id = ads.data_source_id
               WHERE ads.app_id = a.app_id AND ds.target = 'SHARED_RDBMS' AND 'PRIVATE_APP_TABLE' = ANY (ds.permission)
                 AND ds.key IS NOT NULL
             ) THEN 'SHARED_DB_TABLES'
             ELSE 'NONE'
           END AS backup_target
    FROM app a
    LEFT JOIN latest_review r ON r.app_id = a.app_id
    LEFT JOIN latest_notice n ON n.app_id = a.app_id
    LEFT JOIN after_notice an ON an.app_id = a.app_id
  ),
  judged AS (
    SELECT b.*,
           b.status IN ('DEVELOPING', 'OPERATING') AND NOT b.reviewing AND b.detected_on <= p_today AS is_inactive
    FROM base b
  ),
  -- 비활성이고, 알림 뒤에 접속·연장·재시작·복구가 없어 알림이 유효한 앱
  noticed AS (
    SELECT j.*,
           j.is_inactive AND j.notice_id IS NOT NULL AND j.base_on <= j.notified_on AND NOT j.notice_reset AS notified
    FROM judged j
  )
  SELECT j.app_id,
         j.status,
         j.reviewing,
         j.is_inactive,
         CASE WHEN j.is_inactive THEN j.detected_on END,
         CASE WHEN j.notified THEN j.notified_on END,
         CASE WHEN j.notified THEN j.respond_until END,
         j.notified AND j.admin_notified,
         j.notified AND j.respond_until <= p_today,
         j.notified AND j.auto_stop_failures >= 3,
         CASE j.status
           WHEN 'STOPPED' THEN s.stopped_on
           WHEN 'ARCHIVED' THEN s.archived_on
           WHEN 'DISPOSED' THEN s.disposed_on
           ELSE CASE WHEN j.is_inactive THEN j.detected_on END
         END,
         CASE j.status
           WHEN 'STOPPED' THEN s.stopped_on + 30
           WHEN 'ARCHIVED' THEN s.stopped_on + 30
           WHEN 'DISPOSED' THEN COALESCE(ops_kst_date(lb.made_at), s.disposed_on) + 90
           ELSE CASE WHEN j.notified THEN j.respond_until END
         END,
         CASE WHEN lo.result = 'IN_PROGRESS' THEN lo.operation END,
         CASE WHEN lo.result = 'IN_PROGRESS' THEN lo.created_at END,
         CASE WHEN lo.result = 'IN_PROGRESS' THEN lo.actor_id END,
         ld.operation,
         ld.result,
         ld.failed_step,
         ld.detail,
         ld.created_at,
         lb.backup_key,
         COALESCE(lb.made_at, lb.created_at),
         j.backup_target,
         -- 폐기 예고(9.3.8): 중지 23일째부터 폐기일 전까지, 진행 중 작업이 없고 이번 중지 뒤에 예고하지 않았으면
         j.status = 'STOPPED' AND COALESCE(lo.result, '') <> 'IN_PROGRESS'
           AND s.stopped_on + 23 <= p_today AND p_today < s.stopped_on + 30
           AND COALESCE(s.dispose_notice_id < s.stopped_event_id, true),
         ops_app_restorable(j.app_id)
  FROM noticed j
  LEFT JOIN stage_entry s ON s.app_id = j.app_id
  LEFT JOIN latest_op lo ON lo.app_id = j.app_id
  LEFT JOIN latest_done ld ON ld.app_id = j.app_id
  LEFT JOIN latest_backup lb ON lb.app_id = j.app_id
$$;
```

## 로컬 검증

- 격리한 PostgreSQL 16에서 기존 `develop` 스키마 + up SQL의 `pg_dump --schema-only`가 새 `common/db/schema.sql`과 일치함을 확인했습니다.
- up → down 후 `pg_get_functiondef(ops_app_lifecycle(date))`가 이전 정의와 일치함을 확인했습니다. 추가 ENUM 값은 문서의 롤백 제한대로 유지됩니다.
- 실제 앱 데이터의 덤프·DB 삭제·원래 이름 복구, 제한 계정 쓰기 권한, 용량 예약 실패, 재시도 시 기존 데이터 보존을 통합 테스트로 검증했습니다.
- 운영 RDS 적용·AWS/EKS 실제 리소스 삭제 검증은 수행하지 않았습니다.
