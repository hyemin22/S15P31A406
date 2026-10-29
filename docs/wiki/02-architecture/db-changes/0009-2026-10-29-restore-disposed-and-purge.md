# 0009. 비활성 앱 백업 복구와 최종 정리

- 날짜: 2026-10-29
- 담당자: 나건우 (raddu)
- 관련: S15P31A406-373, [ADR 0033](../adr/0033-two-stage-inactive-cleanup.md), 운영 관리 기능 명세 9.1.4·9.3.9·9.3.12·9.3.14
- 운영 적용 상태: 📅 계획(이 변경을 넣은 운영 관리·배포 플랫폼 릴리스 전, [0008](0008-2026-10-28-dispose-backup-made-on.md) 다음)

## 무엇이 왜 바뀌나

비활성(DISPOSED)은 데이터를 백업한 뒤 지운 상태이고, 관리자는 백업 삭제일 전까지 백업으로 복구할 수 있습니다. 복구하면 중단(STOPPED)으로 돌아가고, 재시작해 다시 씁니다. 앱 주소·실행 자원·정적 파일은 비활성화 때 지우지 않고, 백업 삭제일에 최종 정리(PURGED)로 지웁니다. 복구할 수 있는 동안 배포 플랫폼은 이 앱의 이름·도메인을 다른 앱에 주지 않습니다.

| 객체 | 바뀌는 것 | 이유 |
| --- | --- | --- |
| `lifecycle_event_type` | `PURGED`(최종 정리) 값 추가 | 백업 삭제일에 실행 자원을 지운 것을 기록합니다. 이 기록 뒤에는 복구할 수 없고 이름·도메인을 풉니다 |
| `ops_app_restorable(bigint)` | 새 함수: 비활성이고, 마지막 비활성화·복구·최종 정리 기록이 비활성화(`DISPOSED`)인지 | 운영 관리(복구 버튼·복구 사전 확인)와 배포 플랫폼(이름·도메인 예약)이 같은 기준을 씁니다 |
| `ops_app_lifecycle(date)` | 열 `restorable` 추가. 중지일·중지 기록(`stopped_on`, 비활성 예고 판정)에 `RESTORED` 포함. 최근 백업(`latest_backup_key`, 비활성의 백업 삭제일)은 이번 중지·복구 뒤의 기록만 봄 | 복구한 앱은 중단으로 돌아가 복구한 날부터 다시 30일을 셉니다. 복구한 뒤 다시 비활성화했는데 이번에 백업이 없으면 지난 백업 날짜로 백업 삭제일을 계산하지 않습니다 |
| `ops_app_health_checked(bigint)` | 진행 중 작업이 복구(`RESTORE`)이면 대상에서 뺌(재시작만 대상) | 복구는 데이터만 되살리고 중단 상태로 끝나 앱이 뜨지 않습니다 |

반환 열이 늘어 `ops_app_lifecycle`은 지우고 다시 만듭니다. 영향받는 모듈: 운영 관리(정리 배치, 파생 상태, 헬스체크), 배포 플랫폼(앱 이름·도메인 중복 검사가 `ops_app_restorable`을 읽음). 인증 서버는 바뀌지 않습니다.

운영에는 아직 정리 배치가 비활성화한 앱이 없습니다(0006 적용이 2026-10-28이고, 비활성화는 중단 30일 뒤). 그래서 비활성화 때 자원을 이미 지운 앱을 복구하는 경우는 없습니다.

## up

열거형 값 추가는 같은 트랜잭션에서 새 값을 쓸 수 없어(함수 본문이 쓰므로) 먼저 따로 실행합니다.

```sql
ALTER TYPE "lifecycle_event_type" ADD VALUE IF NOT EXISTS 'PURGED';

BEGIN;
-- 비활성(DISPOSED) 앱을 백업으로 복구할 수 있는지(기능 명세서 9.3.12). 정리 배치가 비활성화했고(DISPOSED 기록),
-- 그 뒤 복구(RESTORED)·최종 정리(PURGED)가 없으면 복구할 수 있습니다. 복구한 뒤 배포 플랫폼에서 삭제한 앱은 대상이 아닙니다.
-- 복구할 수 있는 동안 배포 플랫폼은 이 앱의 이름·도메인을 다른 앱에 주지 않습니다.
CREATE OR REPLACE FUNCTION "ops_app_restorable"("p_app_id" bigint) RETURNS boolean
LANGUAGE sql STABLE AS $$
  SELECT a.status = 'DISPOSED' AND COALESCE(
           (SELECT e.event_type = 'DISPOSED' FROM lifecycle_event e
            WHERE e.app_id = a.app_id AND e.event_type IN ('DISPOSED', 'RESTORED', 'PURGED')
            ORDER BY e.lifecycle_event_id DESC LIMIT 1), false)
  FROM app a
  WHERE a.app_id = p_app_id
$$;
DROP FUNCTION IF EXISTS "ops_app_lifecycle"(date);
-- 앱별 파생 상태(기능 명세서 0.2, 0.3). 목록·요약·상세·정리 현황·배치가 모두 이 함수 하나를 씁니다(9.3.1).
-- p_today는 KST 기준 오늘입니다.
-- 심사 중은 앱의 가장 최근 공개 요청으로 판정합니다(승인 대기, 또는 보완 요청 후 30일 이내).
-- 정리는 중지·폐기 2단계입니다(ADR 0033). 중지 30일 뒤 폐기하고, 23일째부터 폐기 전까지 한 번 예고합니다.
-- ARCHIVED는 2단계로 바꾸기 전의 앱에만 남고, 중지일 + 30일에 폐기 대상이 됩니다.
-- 백업으로 복구(RESTORED)하면 중지 상태로 돌아가므로, 중지일은 마지막 중지·복구 날입니다.
CREATE FUNCTION "ops_app_lifecycle"("p_today" date)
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
           COALESCE(r.status = 'PENDING'
             OR (r.status = 'CHANGE_REQUIRED' AND ops_kst_date(r.closed_at) + 30 >= p_today), false) AS reviewing,
           ops_kst_date(COALESCE(a.last_accessed_at, a.created_at)) AS base_on,
           GREATEST(ops_kst_date(COALESCE(a.last_accessed_at, a.created_at)) + 30, ops_kst_date(a.expires_at)) AS detected_on,
           n.notice_id, n.notified_on, n.respond_until,
           COALESCE(an.reset, false) AS notice_reset,
           COALESCE(an.admin_notified, false) AS admin_notified,
           COALESCE(an.auto_stop_failures, 0) AS auto_stop_failures,
           -- 폐기 전 백업 대상(9.3.5): 앱 자체 DB, 공용 DB의 앱 전용 테이블, 또는 없음
           CASE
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
-- 헬스체크 대상인지(기능 명세서 9.1.4). 백엔드가 있는 앱이고, 가동 중이면서 진행 중 작업이 없거나 재시작 작업 중이면 대상입니다.
-- 백업 복구는 데이터만 되살리고 중지 상태로 끝나므로 대상이 아닙니다.
-- 헬스체크·헬스 조회(OPS-02)·목록·요약이 모두 이 함수를 씁니다. 배포가 있는 환경인지는 따로 봅니다.
CREATE OR REPLACE FUNCTION "ops_app_health_checked"("p_app_id" bigint) RETURNS boolean
LANGUAGE sql STABLE AS $$
  SELECT a.type IN ('FE_BE', 'FE_BE_DB')
         AND COALESCE((a.status IN ('DEVELOPING', 'OPERATING') AND o.operation IS NULL) OR o.operation = 'RESTART', false)
  FROM app a
  CROSS JOIN LATERAL (SELECT ops_app_current_operation(a.app_id) AS operation) o
  WHERE a.app_id = p_app_id
$$;
COMMIT;
```

## down

PostgreSQL은 열거형 값을 지울 수 없어 `PURGED`는 남깁니다. `PURGED` 기록이 있으면 이전 운영 관리는 그 기록을 읽지 못하므로, 되돌리기 전에 최종 정리가 없었는지 확인합니다. 함수만 되돌립니다.

```sql
BEGIN;
DROP FUNCTION IF EXISTS "ops_app_lifecycle"(date);
-- 앱별 파생 상태(기능 명세서 0.2, 0.3). 목록·요약·상세·정리 현황·배치가 모두 이 함수 하나를 씁니다(9.3.1).
-- p_today는 KST 기준 오늘입니다.
-- 심사 중은 앱의 가장 최근 공개 요청으로 판정합니다(승인 대기, 또는 보완 요청 후 30일 이내).
-- 정리는 중지·폐기 2단계입니다(ADR 0033). 중지 30일 뒤 폐기하고, 23일째부터 폐기 전까지 한 번 예고합니다.
-- ARCHIVED는 2단계로 바꾸기 전의 앱에만 남고, 중지일 + 30일에 폐기 대상이 됩니다.
CREATE FUNCTION "ops_app_lifecycle"("p_today" date)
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
  "dispose_notice_due" boolean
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
           ops_kst_date(max(e.created_at) FILTER (WHERE e.event_type = 'STOPPED')) AS stopped_on,
           ops_kst_date(max(e.created_at) FILTER (WHERE e.event_type = 'ARCHIVED')) AS archived_on,
           ops_kst_date(max(e.created_at) FILTER (WHERE e.event_type = 'DISPOSED')) AS disposed_on,
           max(e.lifecycle_event_id) FILTER (WHERE e.event_type = 'STOPPED') AS stopped_event_id,
           max(e.lifecycle_event_id) FILTER (WHERE e.event_type = 'DISPOSE_NOTIFIED') AS dispose_notice_id
    FROM lifecycle_event e
    GROUP BY e.app_id
  ),
  -- 폐기 직전 백업(DISPOSED, 백업 뒤 실패한 DISPOSE_FAILED). 2단계 전에는 중지 때 만든 백업(STOPPED)
  -- made_at은 그 키를 처음 남긴 폐기 기록의 시각으로, 백업을 만든 때입니다. 다시 폐기해 앞선 시도의 백업을 쓰면 그 시도의 시각입니다.
  -- S3 수명 주기는 백업을 만든 날부터 90일을 세므로 백업 삭제일은 이 날짜로 계산합니다.
  latest_backup AS (
    SELECT DISTINCT ON (e.app_id) e.app_id, e.backup_key, e.created_at,
           (SELECT min(f.created_at) FROM lifecycle_event f
            WHERE f.app_id = e.app_id AND f.backup_key = e.backup_key AND f.event_type IN ('DISPOSE_FAILED', 'DISPOSED')) AS made_at
    FROM lifecycle_event e
    WHERE e.event_type IN ('STOPPED', 'DISPOSE_FAILED', 'DISPOSED') AND e.backup_key IS NOT NULL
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
           COALESCE(r.status = 'PENDING'
             OR (r.status = 'CHANGE_REQUIRED' AND ops_kst_date(r.closed_at) + 30 >= p_today), false) AS reviewing,
           ops_kst_date(COALESCE(a.last_accessed_at, a.created_at)) AS base_on,
           GREATEST(ops_kst_date(COALESCE(a.last_accessed_at, a.created_at)) + 30, ops_kst_date(a.expires_at)) AS detected_on,
           n.notice_id, n.notified_on, n.respond_until,
           COALESCE(an.reset, false) AS notice_reset,
           COALESCE(an.admin_notified, false) AS admin_notified,
           COALESCE(an.auto_stop_failures, 0) AS auto_stop_failures,
           -- 폐기 전 백업 대상(9.3.5): 앱 자체 DB, 공용 DB의 앱 전용 테이블, 또는 없음
           CASE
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
           AND COALESCE(s.dispose_notice_id < s.stopped_event_id, true)
  FROM noticed j
  LEFT JOIN stage_entry s ON s.app_id = j.app_id
  LEFT JOIN latest_op lo ON lo.app_id = j.app_id
  LEFT JOIN latest_done ld ON ld.app_id = j.app_id
  LEFT JOIN latest_backup lb ON lb.app_id = j.app_id
$$;
DROP FUNCTION IF EXISTS "ops_app_restorable"(bigint);
-- 헬스체크 대상인지(기능 명세서 9.1.4). 백엔드가 있는 앱이고, 가동 중이면서 진행 중 작업이 없거나 재시작·복구 작업 중이면 대상입니다.
-- 헬스체크·헬스 조회(OPS-02)·목록·요약이 모두 이 함수를 씁니다. 배포가 있는 환경인지는 따로 봅니다.
CREATE OR REPLACE FUNCTION "ops_app_health_checked"("p_app_id" bigint) RETURNS boolean
LANGUAGE sql STABLE AS $$
  SELECT a.type IN ('FE_BE', 'FE_BE_DB')
         AND COALESCE((a.status IN ('DEVELOPING', 'OPERATING') AND o.operation IS NULL) OR o.operation IN ('RESTART', 'RESTORE'), false)
  FROM app a
  CROSS JOIN LATERAL (SELECT ops_app_current_operation(a.app_id) AS operation) o
  WHERE a.app_id = p_app_id
$$;
COMMIT;
```

## 적용 후 확인

```sql
SELECT 'PURGED' = ANY (enum_range(NULL::lifecycle_event_type)::text[]) AS purged_value,
       count(*) FILTER (WHERE restorable) AS restorable
FROM ops_app_lifecycle((now() AT TIME ZONE 'Asia/Seoul')::date);
```

## 검증

빈 PostgreSQL 16(postgres:16-alpine)에서 확인했습니다.

- 「이전 원본(0008까지) + up」과 「새 원본」의 `pg_dump --schema-only`가 같습니다(pg_dump가 매번 바꾸는 `\restrict` 토큰 줄만 다름).
- 「이전 원본 + up + down」과 「이전 원본」의 `pg_dump --schema-only`는 열거형 값 `PURGED`만 다릅니다(같은 예외).

## 운영 적용 상태

- **릴리스 순서**: DB(0009) → 배포 플랫폼 → 운영 관리. 배포 플랫폼이 `ops_app_restorable`을 부르고, 운영 관리의 최종 정리는 비활성 앱을 받는 새 배포 플랫폼 자원 제거 API가 있어야 성공합니다(먼저 나가면 최종 정리가 404로 매일 실패하고 다음 날 다시 시도).
- **📅 계획**: 이 변경을 넣은 운영 관리·배포 플랫폼 릴리스 전에 [운영 수동 적용 절차](README.md#운영-수동-적용-절차)대로 `db-init.sh --seed`로 적용합니다. 지금 앱은 새 열·함수를 읽지 않으므로 앱보다 먼저 적용해도 그대로 동작합니다. 단, 헬스체크는 복구 작업 중인 앱을 검사하지 않게 됩니다(지금 앱은 복구를 시작하지 않으므로 영향 없음).
