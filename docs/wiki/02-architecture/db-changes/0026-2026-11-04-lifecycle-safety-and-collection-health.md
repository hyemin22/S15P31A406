# 0026. Lifecycle 안전성 보완과 접속 수집 정상 여부 분리

- 날짜: 2026-11-04
- 담당자: 운영 관리 담당(병합 전 운영 적용 책임자 확정)
- 관련: S15P31A406-350, ADR 0051, 사용자 요청으로 확인된 Lifecycle 결함 수정
- 운영 적용 상태: ✅ 적용됨(2026-11-09, 정예준, `db-init.sh --seed`, 0025 다음 · 0027과 함께, 릴리스 S15P31A406-535 전)

## 무엇이 왜 바뀌나

접속량 0건을 장애로 판단하지 않습니다. 인증 수집 작업과 같은 큐에서 Redis·DB 점검을 매분 기록하고, 운영 관리는 점검 실패·5분 초과 점검 공백을 최근 30일의 불확실한 수집으로 판단합니다. 최초 점검 전 날짜는 공백으로 소급하지 않으며 점검 증거가 전혀 없으면 보류합니다. 여러 인증 인스턴스 중 하나가 실패한 분은 다른 성공으로 덮어쓰지 않습니다.

`access_collection_sample`은 분 단위 점검 증거, `app_db_recovery`는 실패한 쓰기 잠금 해제·이전 DB 백업 재시도와 관리자 알림 상태입니다. `ops_access_collection_gaps`를 추가하고 `ops_app_lifecycle`은 접속·예고를 일시로 비교하며 심사 시작 뒤 이전 예고를 무효화합니다. 기존 API 응답의 gapDates는 이제 무접속일이 아닌 실제 수집 불확실일입니다.

## 적용 순서

1. 자동 정리 배치를 멈춘 작업 창에 up SQL을 적용합니다. 앱이 DDL을 실행하지 않습니다.
2. 인증·배포·운영 관리 백엔드를 같은 릴리스로 배포합니다. Redis·DB 정상/실패와 점검 누락을 검증 앱에서 확인합니다.
3. 첫 예고 대상 수·대상 앱과 마지막 실제 접속을 읽기 전용으로 검토한 뒤 배치를 재개합니다. 미발송 예고가 몰릴 수 있지만 새 예고 7일 전에는 중단하지 않습니다.
4. 기존 PROMOTING·롤백 진행 중 쓰기 잠금은 복구기가 건드리지 않습니다. 이미 실패로 종료된 이전 작업의 잠금은 기존 버전에 복구 요청 행이 없으므로 운영자가 확인 후 해당 app_id의 app_db_recovery에 unlock_needed=true를 등록해야 합니다. 임의로 모든 역할을 풀지 않습니다.

## up

```sql
BEGIN;
-- 접속량과 독립적인 수집기 실행 증거. 같은 작업 큐에서 매분 점검하므로 지연도 공백으로 드러난다.
CREATE TABLE IF NOT EXISTS access_collection_sample (
  checked_at timestamptz PRIMARY KEY,
  healthy boolean NOT NULL
);
COMMENT ON TABLE access_collection_sample IS '인증 접속 수집기 점검 결과(분 단위). 접속 0건도 정상이며 실패한 분은 성공으로 덮어쓰지 않는다';
CREATE TABLE IF NOT EXISTS app_db_recovery (
  app_id bigint PRIMARY KEY REFERENCES app(app_id),
  unlock_needed boolean NOT NULL DEFAULT false,
  notified_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE app_db_recovery IS '실패한 앱 DB 쓰기 잠금 해제와 이전 DB 백업의 재시도·관리자 알림 상태';

CREATE OR REPLACE FUNCTION ops_access_collection_gaps(p_at timestamptz)
RETURNS TABLE(gap_date date) LANGUAGE sql STABLE AS $$
 WITH samples AS (
   SELECT checked_at, healthy, lag(checked_at) OVER(ORDER BY checked_at) AS previous_at
   -- 판정 범위(최근 30일)보다 이틀 넓게만 읽어 보존 100일치 전체를 훑지 않는다.
   FROM access_collection_sample WHERE checked_at <= p_at AND checked_at > p_at - interval '32 days'
 ), gaps AS (
   SELECT previous_at + interval '5 minutes' AS since, checked_at AS until FROM samples
   WHERE checked_at - previous_at > interval '5 minutes'
   UNION ALL
   SELECT max(checked_at) + interval '5 minutes', p_at FROM samples
   HAVING p_at - max(checked_at) > interval '5 minutes'
 ), dates AS (
   SELECT ops_kst_date(checked_at) AS d FROM samples WHERE NOT healthy
   UNION
   SELECT ops_kst_date(x) FROM gaps
   CROSS JOIN LATERAL generate_series(date_trunc('day', since AT TIME ZONE 'Asia/Seoul') AT TIME ZONE 'Asia/Seoul', until, interval '1 day') x
   UNION
   SELECT ops_kst_date(p_at) WHERE NOT EXISTS(SELECT 1 FROM samples)
 ) SELECT DISTINCT d FROM dates WHERE d BETWEEN ops_kst_date(p_at) - 30 AND ops_kst_date(p_at) ORDER BY d
$$;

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
    SELECT DISTINCT ON (r.app_id) r.app_id, r.status, r.closed_at, r.created_at AS review_started_at
    FROM publish_request r
    ORDER BY r.app_id, r.created_at DESC, r.publish_request_id DESC
  ),
  latest_notice AS (
    SELECT DISTINCT ON (e.app_id) e.app_id, e.lifecycle_event_id AS notice_id, e.respond_until,
           ops_kst_date(e.created_at) AS notified_on, e.created_at AS notified_at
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
           n.notice_id, n.notified_on, n.respond_until, n.notified_at, r.review_started_at,
           COALESCE(a.last_accessed_at, a.created_at) AS last_access_at,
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
           j.is_inactive AND j.notice_id IS NOT NULL AND j.last_access_at <= j.notified_at AND (j.review_started_at IS NULL OR j.review_started_at <= j.notified_at) AND NOT j.notice_reset AS notified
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

백엔드를 내리고 자동 정리를 보류한 뒤 실행합니다. 복구 대기 행이 있으면 잠금 상태를 확인·해제하기 전까지 롤백하지 않습니다. 수집 점검 이력은 내려가며 삭제됩니다.

```sql
BEGIN;
DO $$ BEGIN
 IF EXISTS(SELECT 1 FROM app_db_recovery) THEN RAISE EXCEPTION '앱 DB 복구 대기 작업을 먼저 확인하세요'; END IF;
END $$;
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
DROP FUNCTION IF EXISTS ops_access_collection_gaps(timestamptz);
DROP TABLE IF EXISTS access_collection_sample;
DROP TABLE IF EXISTS app_db_recovery;
COMMIT;
```

## 운영 적용 상태

✅ 적용됨: 2026-11-09, 정예준, `infra/k8s/eks/db-init.sh --seed`(0026·0027 up을 한 파일로 이어서). 이 변경을 쓰는 인증·배포·운영 관리 백엔드를 릴리스(S15P31A406-535)하기 전에 적용했습니다. 정리 배치를 끄는 설정이 없어, 적용 직후 읽기 전용으로 `ops_app_lifecycle`(오늘 KST)의 첫 배치 대상을 확인했습니다: 중단 예고 0건, 자동 중단 0건, 삭제 예고 0건, 중지·폐기 다음 단계 0건(전체 24개 앱). `ops_access_collection_gaps(now())`는 점검 기록이 아직 없어 오늘(2026-11-09)만 보류로 돌려줍니다.

적용 전 기록: 격리한 PostgreSQL 16에서 기존 스키마 + up SQL과 새 원본의 schema-only dump가 일치했고, down 후 기존 스키마와도 일치했습니다. 점검 누락·0접속·예고 당일 접속·심사 주기 초기화를 실제 DB로 검증했습니다. 운영 데이터·인프라 변경 명령은 실행하지 않습니다.

기존 버전에서 공개 release가 테스트 DB를 잘못 가리키는 앱도 자동 삭제하지 않습니다. 공개 release의 DB 이름과 ACTIVE 공개 DB가 다르면 중단의 DB 회수 전에 차단합니다. 운영 적용 전에 해당 앱의 실제 사용 DB와 데이터를 확인해 정정해야 하며, 이 작업은 운영 데이터에 자동 적용하지 않습니다.
