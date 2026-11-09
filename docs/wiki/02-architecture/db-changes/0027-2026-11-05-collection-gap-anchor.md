# 0027. 수집 공백 판정의 범위 직전 기준점

- 날짜: 2026-11-05
- 담당자: 나건우 (raddu)
- 관련: S15P31A406-525, [0026](0026-2026-11-04-lifecycle-safety-and-collection-health.md), [ADR 0051](../adr/0051-lifecycle-safety-and-collection-health.md)
- 운영 적용 상태: ✅ 적용됨(2026-11-09, 정예준, `db-init.sh --seed`, 0026 바로 다음)

## 무엇이 왜 바뀌나

0026의 `ops_access_collection_gaps`는 점검 기록을 최근 32일만 읽습니다. 그래서 범위 앞에서 시작해 범위 안까지 이어진 수집 공백은 범위의 첫 기록에 앞선 기록이 없어 공백으로 잡히지 않았습니다. 예를 들어 40일 전부터 10일 전까지 수집이 멈췄으면 30일 전~11일 전이 공백인데도 판정에서 빠지고, 범위 안에 기록이 하나도 없으면 오늘 하루만 공백이 되었습니다.

범위 직전의 마지막 점검 하나를 기준점으로 함께 읽어 이 공백을 찾습니다. 기준점은 기본 키(`checked_at`)로 한 행만 읽으므로 보존 100일치를 훑지 않습니다. 점검 기록이 전혀 없을 때(출시 직후) 오늘만 보류하는 동작과, 최초 점검 전 날짜를 소급하지 않는 동작은 그대로입니다. 표·컬럼은 바뀌지 않습니다.

## 적용 순서

0026을 먼저 적용하고 이 up SQL을 이어서 적용합니다. 함수만 바꾸므로 배치를 멈추지 않아도 됩니다.

## up

```sql
BEGIN;
CREATE OR REPLACE FUNCTION ops_access_collection_gaps(p_at timestamptz)
RETURNS TABLE(gap_date date) LANGUAGE sql STABLE AS $$
 WITH samples AS (
   SELECT checked_at, healthy, lag(checked_at) OVER(ORDER BY checked_at) AS previous_at
   -- 판정 범위(최근 30일)보다 이틀 넓게만 읽어 보존 100일치 전체를 훑지 않는다. 범위 앞에서 시작해 범위 안까지 이어진 공백을
   -- 놓치지 않도록 범위 직전의 마지막 점검 하나를 기준점으로 함께 읽는다(S15P31A406-525).
   FROM (
     SELECT checked_at, healthy FROM access_collection_sample WHERE checked_at <= p_at AND checked_at > p_at - interval '32 days'
     UNION ALL
     (SELECT checked_at, healthy FROM access_collection_sample WHERE checked_at <= p_at - interval '32 days' ORDER BY checked_at DESC LIMIT 1)
   ) s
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
COMMIT;
```

## down

0026의 함수로 되돌립니다.

```sql
BEGIN;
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
COMMIT;
```

## 운영 적용 상태

✅ 적용됨: 2026-11-09, 정예준, `infra/k8s/eks/db-init.sh --seed`. 0026 up과 한 파일로 이어서 적용했습니다(릴리스 S15P31A406-535 전).
