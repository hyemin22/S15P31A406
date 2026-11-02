# 0016. 중단 중 확인용 배포를 하면 삭제 예정일 미루기(`ops_app_lifecycle`)

- 날짜: 2026-11-02
- 담당자: 정예준 (yejun614)
- 관련: S15P31A406-399, [0015](0015-2026-10-30-stop-backup-delete.md), [ADR 0039](../adr/0039-stop-backup-restore-delete.md), 운영 관리 기능 명세 9.3.9
- 운영 적용 상태: ✅ 적용됨(2026-11-02 `db-init.sh --seed`, 0015 다음)

## 무엇이 왜 바뀌나

중지된(`STOPPED`) 앱도 담당자가 고쳐 확인용 배포를 할 수 있게 되었습니다(S15P31A406-399). 고치는 동안 중단 90일 삭제가 다가와 앱이 지워지지 않도록,
중단 중의 확인용 배포를 앱을 쓴 것으로 보고 삭제 예정일을 미룹니다. 테이블·컬럼은 그대로이고 `ops_app_lifecycle`의 판정만 바뀝니다.

| 객체 | 바뀌는 것 | 이유 |
| --- | --- | --- |
| `ops_app_lifecycle`의 `next_stage_on`·`dispose_notice_due`(중단·이전 보관) | 삭제 기준일을 중지일에서 「중지일과 마지막 사용일(`app.last_accessed_at`, KST 날짜) 중 늦은 날」로 바꿈. 삭제 예정일은 기준일 + 90, 삭제 예고는 기준일 + 83일째부터 | 배포 플랫폼이 중지된 앱의 확인용 배포 요청(DEP-01)을 받으면 `app.last_accessed_at`을 지금으로 남김. 고치는 동안 삭제되지 않고, 미룬 뒤에는 새 기준일로 다시 예고함 |

`entered_on`(중단일)과 가동 중인 앱의 판정은 그대로입니다. 운영 관리는 가동 중(`DEVELOPING`·`OPERATING`)인 앱만 접속 기록으로 `last_accessed_at`을 바꾸므로,
중단된 앱의 `last_accessed_at`은 중단 전 마지막 접속이거나 중단 중 확인용 배포 요청 시각입니다. 중단 전 접속은 중지일보다 늦지 않아 기준일이 그대로입니다.

반환 열은 그대로라 `CREATE OR REPLACE`로 바꿉니다. 영향받는 모듈: 운영 관리(정리 배치·정리 현황·서비스 상세의 삭제 예정일), 배포 플랫폼(앱 상세 PROJ-02의 `stop.disposeOn`이 이 함수를 읽음). 인증 서버는 바뀌지 않습니다.

## up

```sql
BEGIN;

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
           ops_kst_date(max(e.created_at) FILTER (WHERE e.event_type = 'DISPOSED')) AS disposed_on,
           max(e.lifecycle_event_id) FILTER (WHERE e.event_type IN ('STOPPED', 'RESTORED')) AS stopped_event_id,
           ops_kst_date(max(e.created_at) FILTER (WHERE e.event_type = 'DISPOSE_NOTIFIED')) AS dispose_notice_on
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
  -- 중단 예고 대상: 가동 중이고 심사 중이 아니며 감지일 7일 전이 됨
  judged AS (
    SELECT b.*,
           b.status IN ('DEVELOPING', 'OPERATING') AND NOT b.reviewing AND b.detected_on - 7 <= p_today AS is_inactive
    FROM base b
  ),
  -- 중단 예고 대상이고, 알림 뒤에 접속·연장·재시작·복구가 없어 알림이 유효한 앱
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
         -- 자동 중단: 알림 7일 뒤(응답 기한)이고 감지일이 지남
         j.notified AND GREATEST(j.respond_until, j.detected_on) <= p_today,
         j.notified AND j.auto_stop_failures >= 3,
         CASE j.status
           WHEN 'STOPPED' THEN s.stopped_on
           WHEN 'ARCHIVED' THEN s.stopped_on
           WHEN 'DISPOSED' THEN s.disposed_on
           ELSE CASE WHEN j.is_inactive THEN j.detected_on - 7 END
         END,
         -- 중단·삭제 예정일. 중단 예고 전이면 없고, 삭제 예고 전이면 오늘 알릴 때의 날짜(오늘 + 7일 이후)입니다.
         -- 이전 비활성 앱은 backup/ 수명 주기(만든 날 + 90일)에 맞춰 미루지 않습니다.
         CASE
           WHEN j.status IN ('STOPPED', 'ARCHIVED') THEN
             GREATEST(sb.stop_base + 90,
                      CASE WHEN s.dispose_notice_on >= sb.stop_base + 83 THEN s.dispose_notice_on ELSE p_today END + 7)
           WHEN j.status = 'DISPOSED' THEN
             CASE WHEN ops_app_restorable(j.app_id) THEN COALESCE(ops_kst_date(lb.made_at), s.disposed_on) + 90 END
           WHEN j.notified THEN GREATEST(j.respond_until, j.detected_on)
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
         -- 삭제 예고(9.3.8): 삭제 7일 전부터, 진행 중 작업이 없고 그 뒤로 예고하지 않았으면.
         -- 정책 변경 전의 예고(중단 23일째 비활성 예고)는 이번 삭제 예고로 치지 않습니다.
         COALESCE(lo.result, '') <> 'IN_PROGRESS' AND CASE
           WHEN j.status IN ('STOPPED', 'ARCHIVED') THEN
             sb.stop_base + 83 <= p_today AND NOT COALESCE(s.dispose_notice_on >= sb.stop_base + 83, false)
           WHEN ops_app_restorable(j.app_id) THEN
             COALESCE(ops_kst_date(lb.made_at), s.disposed_on) + 83 <= p_today
               AND p_today < COALESCE(ops_kst_date(lb.made_at), s.disposed_on) + 90
               AND NOT COALESCE(s.dispose_notice_on >= COALESCE(ops_kst_date(lb.made_at), s.disposed_on) + 83, false)
           ELSE false
         END,
         ops_app_restorable(j.app_id)
  FROM noticed j
  LEFT JOIN stage_entry s ON s.app_id = j.app_id
  -- 중단 앱의 삭제 기준일: 중지일과 중단 중 마지막 사용일(확인용 배포) 중 늦은 날. 중지 기록이 없으면 없음
  CROSS JOIN LATERAL (SELECT CASE WHEN s.stopped_on IS NOT NULL THEN GREATEST(s.stopped_on, j.base_on) END AS stop_base) sb
  LEFT JOIN latest_op lo ON lo.app_id = j.app_id
  LEFT JOIN latest_done ld ON ld.app_id = j.app_id
  LEFT JOIN latest_backup lb ON lb.app_id = j.app_id
$$;

COMMIT;
```

## down

0015의 판정으로 되돌립니다. 미룬 삭제 예정일은 중지일 + 90일로 돌아가고, 이미 지난 앱은 다음 정리 배치가 삭제 예고부터 다시 시작합니다(예고 7일 뒤보다 앞당기지 않음).

```sql
BEGIN;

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
           ops_kst_date(max(e.created_at) FILTER (WHERE e.event_type = 'DISPOSED')) AS disposed_on,
           max(e.lifecycle_event_id) FILTER (WHERE e.event_type IN ('STOPPED', 'RESTORED')) AS stopped_event_id,
           ops_kst_date(max(e.created_at) FILTER (WHERE e.event_type = 'DISPOSE_NOTIFIED')) AS dispose_notice_on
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
  -- 중단 예고 대상: 가동 중이고 심사 중이 아니며 감지일 7일 전이 됨
  judged AS (
    SELECT b.*,
           b.status IN ('DEVELOPING', 'OPERATING') AND NOT b.reviewing AND b.detected_on - 7 <= p_today AS is_inactive
    FROM base b
  ),
  -- 중단 예고 대상이고, 알림 뒤에 접속·연장·재시작·복구가 없어 알림이 유효한 앱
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
         -- 자동 중단: 알림 7일 뒤(응답 기한)이고 감지일이 지남
         j.notified AND GREATEST(j.respond_until, j.detected_on) <= p_today,
         j.notified AND j.auto_stop_failures >= 3,
         CASE j.status
           WHEN 'STOPPED' THEN s.stopped_on
           WHEN 'ARCHIVED' THEN s.stopped_on
           WHEN 'DISPOSED' THEN s.disposed_on
           ELSE CASE WHEN j.is_inactive THEN j.detected_on - 7 END
         END,
         -- 중단·삭제 예정일. 중단 예고 전이면 없고, 삭제 예고 전이면 오늘 알릴 때의 날짜(오늘 + 7일 이후)입니다.
         -- 이전 비활성 앱은 backup/ 수명 주기(만든 날 + 90일)에 맞춰 미루지 않습니다.
         CASE
           WHEN j.status IN ('STOPPED', 'ARCHIVED') THEN
             GREATEST(s.stopped_on + 90,
                      CASE WHEN s.dispose_notice_on >= s.stopped_on + 83 THEN s.dispose_notice_on ELSE p_today END + 7)
           WHEN j.status = 'DISPOSED' THEN
             CASE WHEN ops_app_restorable(j.app_id) THEN COALESCE(ops_kst_date(lb.made_at), s.disposed_on) + 90 END
           WHEN j.notified THEN GREATEST(j.respond_until, j.detected_on)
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
         -- 삭제 예고(9.3.8): 삭제 7일 전부터, 진행 중 작업이 없고 그 뒤로 예고하지 않았으면.
         -- 정책 변경 전의 예고(중단 23일째 비활성 예고)는 이번 삭제 예고로 치지 않습니다.
         COALESCE(lo.result, '') <> 'IN_PROGRESS' AND CASE
           WHEN j.status IN ('STOPPED', 'ARCHIVED') THEN
             s.stopped_on + 83 <= p_today AND NOT COALESCE(s.dispose_notice_on >= s.stopped_on + 83, false)
           WHEN ops_app_restorable(j.app_id) THEN
             COALESCE(ops_kst_date(lb.made_at), s.disposed_on) + 83 <= p_today
               AND p_today < COALESCE(ops_kst_date(lb.made_at), s.disposed_on) + 90
               AND NOT COALESCE(s.dispose_notice_on >= COALESCE(ops_kst_date(lb.made_at), s.disposed_on) + 83, false)
           ELSE false
         END,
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
-- 중단된 앱의 중단일·삭제 예정일. 중단 중 확인용 배포를 한 앱은 next_stage_on이 그날 + 90일입니다.
SELECT l.app_id, a.last_accessed_at, l.entered_on, l.next_stage_on, l.dispose_notice_due
FROM ops_app_lifecycle(ops_kst_date(now())) l JOIN app a ON a.app_id = l.app_id
WHERE l.status IN ('STOPPED', 'ARCHIVED');
```

## 검증

- 「이전 원본(develop, 0015까지) + up」과 「새 원본」의 함수 본문이 같습니다(원본에서 추출해 문서에 넣음).
- 판정은 운영 관리 통합 테스트(`LifecycleIntegrationTests`의 중단 중 확인용 배포 삭제 예정일)로 확인했습니다.

## 운영 적용 상태

✅ 2026-11-02 운영에 적용했습니다(정예준, `infra/k8s/eks/db-init.sh --seed`, 0015 다음). 적용 뒤 `lifecycle_event_type`에 `BACKUP_DELETED`·`EXECUTION_RESUMED`·`EXECUTION_STOPPED`가 있고, `ops_app_lifecycle`이 0015·0016 판정을 담아 앱 14개를 오류 없이 돌려주는 것을 확인했습니다.
