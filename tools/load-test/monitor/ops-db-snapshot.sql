-- 측정 전후 운영 관리 상태 조회(읽기 전용, S15P31A406-604). ops-db-snapshot.sh가 맨 앞에 \set since '<측정 시작 시각>'을 붙여 넘깁니다.
-- 헬스체크 배치는 30초마다 검사하고 3회 연속 실패면 「장애」로 바꾼 뒤 알림을 보냅니다(계획 5.6, ST-09).
-- 개인정보가 나오지 않게 알림은 수신자·내용을 빼고 시각·제목·건수만 봅니다.
\pset footer off
BEGIN READ ONLY;

SELECT now() AS checked_at, :'since'::timestamptz AS since;

\echo '## 1. 환경·상태별 앱 수'
SELECT h.env, h.health, count(*) AS apps, count(*) FILTER (WHERE h.alert_sent) AS alert_sent, max(h.changed_at) AS last_changed_at
FROM app_health h
GROUP BY h.env, h.health
ORDER BY h.env, h.health;

\echo '## 2. 정상이 아니거나 연속 실패가 있는 앱'
SELECT h.app_id, a.name AS app_name, h.env, h.health, h.consecutive_failures, h.consecutive_successes, h.alert_sent, h.changed_at, h.last_checked_at, h.last_healthy_at
FROM app_health h
JOIN app a ON a.app_id = h.app_id
WHERE h.health <> 'HEALTHY' OR h.consecutive_failures > 0
ORDER BY h.changed_at DESC
LIMIT 50;

\echo '## 3. 측정 시작 뒤 상태가 바뀐 앱'
SELECT h.app_id, a.name AS app_name, h.env, h.health, h.changed_at, h.alert_sent
FROM app_health h
JOIN app a ON a.app_id = h.app_id
WHERE h.changed_at >= :'since'::timestamptz
ORDER BY h.changed_at;

\echo '## 4. 플랫폼 알림 건수'
SELECT count(*) AS total, count(*) FILTER (WHERE created_at >= :'since'::timestamptz) AS since_start, max(created_at) AS last_created_at
FROM notification;

\echo '## 5. 측정 시작 뒤 알림(분·제목별 건수)'
SELECT date_trunc('minute', created_at) AS minute, title, count(*) AS notifications
FROM notification
WHERE created_at >= :'since'::timestamptz
GROUP BY 1, 2
ORDER BY 1, 2
LIMIT 100;

COMMIT;
