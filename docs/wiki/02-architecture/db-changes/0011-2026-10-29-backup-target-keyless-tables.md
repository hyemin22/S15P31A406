# 0011. 테이블명 없는 앱 전용 테이블과 FE_BE_DB는 비활성화 백업 대상에서 빼기

- 날짜: 2026-10-29
- 담당자: 나건우 (raddu)
- 관련: S15P31A406-373, [0010](0010-2026-10-29-app-database.md), [ADR 0033](../adr/0033-two-stage-inactive-cleanup.md), [ADR 0035](../adr/0035-app-database-rds-iam-versioned-clone.md), 운영 관리 기능 명세 9.3.5·9.3.9, 미결 13
- 운영 적용 상태: ✅ 적용됨(2026-10-29 `db-init.sh --seed`, 0010 다음에 적용)

## 무엇이 왜 바뀌나

운영 관리는 실제 백업 모드에서 비활성화 직전에 공용 DB의 앱 전용 테이블을 `pg_dump`합니다. 그런데 배포 플랫폼은 앱 전용 테이블 데이터 소스를 테이블명 없이 등록합니다(앱이 직접 만듦). 백업할 테이블을 알 수 없어 사전 점검이 매일 실패했고, 그런 앱은 중단에서 비활성으로 넘어가지 못했습니다. `FE_BE_DB`(pod 안 DB)도 같은 이유로 막혔는데, 앱 차트에 데이터 볼륨이 없어 그 DB는 중단 때 이미 사라집니다.

| 객체 | 바뀌는 것 | 이유 |
| --- | --- | --- |
| `ops_app_lifecycle(date)`의 `backup_target` | `SHARED_DB_TABLES`는 테이블명(`data_source.key`)이 있는 앱 전용 테이블이 있을 때만(`FE_BE`·`FE_BE_DB`). `FE_BE_DB`를 `POD_DB`로 보지 않음. `APP_DB`(0010)는 그대로 | 테이블명 없는 권한과 pod 안 DB는 백업·삭제할 데이터가 없습니다. 백업 없이 비활성화하고, 알 수 없는 테이블은 지우지 않습니다 |

반환 열은 그대로라 `CREATE OR REPLACE`로 바꿉니다. 영향받는 모듈: 운영 관리(비활성화 백업 대상, 상세의 백업 대상). 운영 관리의 공용 DB 테이블 조회(`SharedBackupTables`)도 같은 기준으로 테이블명 없는 권한을 뺍니다(코드). 인증 서버·배포 플랫폼은 이 열을 읽지 않습니다.

## up

```sql
BEGIN;
-- 앱별 파생 상태(기능 명세서 0.2, 0.3). 목록·요약·상세·정리 현황·배치가 모두 이 함수 하나를 씁니다(9.3.1).
-- p_today는 KST 기준 오늘입니다.
-- 심사 중은 앱의 가장 최근 공개 요청으로 판정합니다(승인 대기, 승인 뒤 앱 DB 전환 중, 또는 보완 요청 후 30일 이내).
-- 정리는 중지·폐기 2단계입니다(ADR 0033). 중지 30일 뒤 폐기하고, 23일째부터 폐기 전까지 한 번 예고합니다.
-- ARCHIVED는 2단계로 바꾸기 전의 앱에만 남고, 중지일 + 30일에 폐기 대상이 됩니다.
-- 백업으로 복구(RESTORED)하면 중지 상태로 돌아가므로, 중지일은 마지막 중지·복구 날입니다.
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
COMMIT;
```

## down

```sql
BEGIN;
-- 앱별 파생 상태(기능 명세서 0.2, 0.3). 목록·요약·상세·정리 현황·배치가 모두 이 함수 하나를 씁니다(9.3.1).
-- p_today는 KST 기준 오늘입니다.
-- 심사 중은 앱의 가장 최근 공개 요청으로 판정합니다(승인 대기, 승인 뒤 앱 DB 전환 중, 또는 보완 요청 후 30일 이내).
-- 정리는 중지·폐기 2단계입니다(ADR 0033). 중지 30일 뒤 폐기하고, 23일째부터 폐기 전까지 한 번 예고합니다.
-- ARCHIVED는 2단계로 바꾸기 전의 앱에만 남고, 중지일 + 30일에 폐기 대상이 됩니다.
-- 백업으로 복구(RESTORED)하면 중지 상태로 돌아가므로, 중지일은 마지막 중지·복구 날입니다.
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
           -- POD_DB·SHARED_DB_TABLES는 운영 관리가 APP_DB로 옮길 때까지(S15P31A406-350) 남겨 두는 이전 판정입니다.
           CASE
             WHEN EXISTS (
               SELECT 1 FROM app_data_source ads
               JOIN data_source ds ON ds.data_source_id = ads.data_source_id
               WHERE ads.app_id = a.app_id AND ds.target = 'SHARED_RDBMS' AND 'PRIVATE_APP_TABLE' = ANY (ds.permission)
             ) AND EXISTS (
               SELECT 1 FROM app_database d WHERE d.app_id = a.app_id AND d.env = 'PROD' AND d.status = 'ACTIVE'
             ) THEN 'APP_DB'
             WHEN a.type = 'FE_BE_DB' THEN 'POD_DB'
             WHEN a.type = 'FE_BE' AND EXISTS (
               SELECT 1 FROM app_data_source ads
               JOIN data_source ds ON ds.data_source_id = ads.data_source_id
               WHERE ads.app_id = a.app_id AND ds.target = 'SHARED_RDBMS' AND 'PRIVATE_APP_TABLE' = ANY (ds.permission)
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
COMMIT;
```

## 적용 후 확인

```sql
SELECT backup_target, count(*) FROM ops_app_lifecycle((now() AT TIME ZONE 'Asia/Seoul')::date) GROUP BY backup_target;
```

## 검증

빈 PostgreSQL 16(postgres:16-alpine)에서 확인했습니다.

- 「이전 원본(0010까지) + up」과 「새 원본」의 `pg_dump --schema-only`가 같습니다(pg_dump가 매번 바꾸는 `\restrict` 토큰 줄만 다름).
- 「이전 원본 + up + down」과 「이전 원본」의 `pg_dump --schema-only`가 같습니다(같은 예외).

## 운영 적용 상태

- **✅ 적용됨**: 2026-10-29 `db-init.sh --seed`로 up을 적용했습니다(0010 다음). 적용 전 임시 PostgreSQL 16에서 develop 원본 스키마에 up을 다시 실행해 확인했고, 적용 후 운영에서 `ops_app_lifecycle`이 정상 조회됩니다.
