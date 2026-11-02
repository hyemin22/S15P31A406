# 0014. 중단 때 앱 DB 백업·삭제, 미접속 30일 중단·중단 90일 삭제와 7일 전 예고

- 날짜: 2026-10-30(2026-11-02 보완)
- 담당자: 나건우 (raddu)
- 관련: S15P31A406-350, [ADR 0039](../adr/0039-stop-backup-restore-delete.md), [0010](0010-2026-10-29-app-database.md), [0011](0011-2026-10-29-backup-target-keyless-tables.md), 운영 관리 기능 명세 9.3.2·9.3.7~9.3.9·9.3.14
- 운영 적용 상태: 📅 계획(MR !323 병합 뒤, 배포 플랫폼·운영 관리 백엔드 배포 직전)

## 무엇이 왜 바뀌나

정리 정책을 「미접속 30일 중단(앱 DB를 S3로 백업한 뒤 삭제) → 중단 90일 뒤 저장소·이미지·백업까지 영구 삭제」로 바꿉니다. 중단과 삭제는 각각 7일 전에 담당자와 관리자에게 알리고, 알림 7일 뒤보다 앞당기지 않습니다. 테이블·컬럼은 그대로이고 이벤트 열거형 값과 `ops_app_lifecycle` 판정만 바뀝니다.

| 객체 | 바뀌는 것 | 이유 |
| --- | --- | --- |
| `lifecycle_event_type` | `BACKUP_DELETED`, `EXECUTION_RESUMED`, `EXECUTION_STOPPED` 추가 | 재시작 성공 뒤 중단 백업 삭제 완료, 재시작의 최초 실행 재개 시각(기동 기한), 중단의 실행 정지 진행 표식(리더가 바뀌어 다시 실행해도 이미 멈춘 앱을 실패로 닫지 않음). 세 값 모두 작업 시작·결과 판정(`ops_lifecycle_operation`)에서 빠집니다 |
| `ops_app_lifecycle`의 `inactive`·`entered_on` | 감지일(미접속 30일째) 7일 전부터 미접속(중단 예고 대상)이고, 단계 진입일은 감지일 - 7 | 중단 7일 전에 예고 |
| `auto_stop_target`·`next_stage_on`(가동 중) | 유효한 예고가 있고 응답 기한(예고 + 7일)과 감지일이 모두 지났을 때 자동 중단. 예정일은 둘 중 늦은 날 | 예고 없이, 또는 예고 7일 전에 중단하지 않음 |
| `next_stage_on`·`dispose_notice_due`(중단·이전 보관) | 삭제 예정일은 중단일 + 90이고, 중단 83일째부터 보낸 삭제 예고가 없으면 오늘 + 7(예고하면 예고일 + 7)로 미룸. 정책 변경 전 예고는 치지 않음 | 이전 정책으로 중단된 앱도 새 정책 예고를 다시 받음 |
| `next_stage_on`·`dispose_notice_due`(이전 비활성) | 복구 기한(백업 만든 날 + 90) 7일 전에 삭제 예고. 기한은 미루지 않음 | `backup/` 수명 주기가 같은 날 백업을 지움 |
| `latest_backup` | 중단(`STOPPED`) 백업도 대상으로 하고 `BACKUP_DELETED`로 지운 백업은 뺌. 비활성 앱은 복구할 수 있을 때만 백업 키를 보여 줌 | 재시작 때 복원할 중단 백업 |
| `backup_target` | `APP_DB`는 앱 DB 기록이 있으면(중단 뒤 `DROPPED` 포함) | 중단한 앱도 백업 대상을 보여 줌. 실제 덤프 대상은 ACTIVE DB입니다(코드) |

반환 열은 그대로라 `CREATE OR REPLACE`로 바꿉니다. 영향받는 모듈: 운영 관리(정리 배치, 파생 상태, 중단·재시작·삭제 절차), 배포 플랫폼(`ops_app_running_operation`으로 작업 확인. 열거형은 문자열로만 읽음). 인증 서버는 `ops_app_current_operation`만 읽어 바뀌지 않습니다.

## up

열거형 값 추가는 같은 트랜잭션에서 새 값을 쓸 수 없어(함수 본문이 `BACKUP_DELETED`를 씀) 먼저 따로 실행합니다.

```sql
ALTER TYPE "lifecycle_event_type" ADD VALUE IF NOT EXISTS 'BACKUP_DELETED';
ALTER TYPE "lifecycle_event_type" ADD VALUE IF NOT EXISTS 'EXECUTION_RESUMED';
ALTER TYPE "lifecycle_event_type" ADD VALUE IF NOT EXISTS 'EXECUTION_STOPPED';

BEGIN;
-- 앱별 파생 상태(기능 명세서 0.2, 0.3). 목록·요약·상세·정리 현황·배치가 모두 이 함수 하나를 씁니다(9.3.1).
-- p_today는 KST 기준 오늘입니다.
-- 심사 중은 앱의 가장 최근 공개 요청으로 판정합니다(승인 대기, 승인 뒤 앱 DB 전환 중, 또는 보완 요청 후 30일 이내).
-- 정리는 중단·삭제 2단계입니다(ADR 0039). 미접속 30일에 중단하고 중단 90일 뒤 삭제합니다.
-- 중단·삭제 모두 7일 전에 담당자·관리자에게 알리고, 알림 7일 뒤보다 앞당기지 않습니다(알림이 늦으면 그만큼 미룹니다).
-- 중단 예고 대상(inactive)은 미접속 23일째(감지일 - 7)부터입니다. 감지일은 미접속 30일째(사용 기한이 더 늦으면 그날)입니다.
-- ARCHIVED는 이전 앱에만 남고 STOPPED와 같이 중단일 + 90일에 삭제합니다. 이전 비활성(DISPOSED) 앱은 복구 기한까지 기다린 뒤 삭제합니다.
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
           WHEN 'ARCHIVED' THEN s.archived_on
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

## down

함수만 0013 상태로 되돌립니다. 열거형 값은 감사 이력(`lifecycle_event`)이 쓰고 PostgreSQL이 값 제거를 지원하지 않아 남깁니다. 이미 지운 앱 DB·리소스와 새 정책으로 보낸 알림은 down으로 되돌릴 수 없습니다. 새 값을 기록한 뒤에는 그 값을 모르는 이전 바이너리로 되돌리지 않고, 중단 백업(`stopped/`)이 있는 앱은 먼저 재시작하거나 백업을 따로 보존합니다.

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

## 적용 후 확인

```sql
SELECT enum_range(NULL::lifecycle_event_type);
SELECT status, inactive, auto_stop_target, dispose_notice_due, count(*)
FROM ops_app_lifecycle((now() AT TIME ZONE 'Asia/Seoul')::date)
GROUP BY 1, 2, 3, 4 ORDER BY 1;
```

열거형에 세 값이 있고, 함수가 오류 없이 조회되면 됩니다. 적용 직후 `auto_stop_target`이 참인 앱이 없어야 합니다(새 정책은 예고 7일 뒤부터 중단). 이전 정책으로 이미 예고해 응답 기한과 감지일이 지난 앱은 참일 수 있으니 목록을 확인합니다.

## 검증

빈 PostgreSQL 16(postgres:16-alpine)에서 확인했습니다.

- 「이전 원본(develop, 0013까지) + up」과 「새 원본」의 `pg_dump --schema-only`가 같습니다(pg_dump가 매번 바꾸는 `\restrict` 토큰 줄만 다름).
- 「이전 원본 + up + down」과 「이전 원본」의 `pg_dump --schema-only`는 열거형에 남긴 세 값만 다릅니다.
- 판정은 운영 관리 통합 테스트(`LifecycleIntegrationTests`, `CleanupBatchIntegrationTests`, `LifecycleApiTests`)로 확인했습니다.

## 운영 적용 상태

- **📅 계획**: MR !323 병합 뒤 다음 순서로 사람이 적용합니다.
  1. 자동 정리 배치가 돌지 않는 시간(00:30 KST 전후 제외)을 잡고, 미접속·중단 앱 목록을 확인합니다.
  2. Terraform IAM(`infra/terraform/platform/app-db.tf`), Helm RBAC·승인 정책(`lifecycle-rbac.yaml`), Jenkins 권한(`casc/jenkins.yaml`, `jobs/apps.groovy`)을 먼저 적용합니다.
  3. 이 up SQL을 [운영 수동 적용 절차](README.md#운영-수동-적용-절차)대로 `db-init.sh --seed`로 적용합니다.
  4. 배포 플랫폼·운영 관리 백엔드를 함께 배포하고, 검증용 앱으로 중단·재시작·삭제를 확인합니다.
