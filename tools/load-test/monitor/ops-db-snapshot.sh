#!/usr/bin/env bash
# 운영 관리 DB의 앱 헬스(app_health)와 플랫폼 알림(notification)을 읽기 전용으로 조회해 측정 전후를 남깁니다(S15P31A406-604).
#   monitor/ops-db-snapshot.sh <이름(before|after|after-5m ...)> <결과 폴더> [측정 시작 시각(UTC ISO 8601), 기본 지금]
# → <결과 폴더>/ops-db-<이름>.txt
# 접속은 OPS_DB_PSQL 명령으로 하고 SQL(ops-db-snapshot.sql)은 표준 입력으로 넘깁니다. 이 스크립트는 접속 정보를 갖지 않습니다.
#   로컬:  OPS_DB_PSQL='docker exec -i gscode-local-postgres-1 psql -X -q -v ON_ERROR_STOP=1 -U gscode -d gscode'
#   운영:  README 「운영 관리 DB 전후 조회」의 임시 psql 파드 명령(읽기 전용 세션, infra/terraform/README.md 5절)
# SQL은 BEGIN READ ONLY 안에서 SELECT만 합니다. 운영 접속도 PGOPTIONS로 읽기 전용 세션을 엽니다.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
[ $# -ge 2 ] || { sed -n 2,8p "$0"; exit 2; }
LABEL=$1
OUT=$2
SINCE=${3:-$(date -u +%Y-%m-%dT%H:%M:%SZ)}
[ -n "${OPS_DB_PSQL:-}" ] || { echo "OPS_DB_PSQL(조회 명령)이 필요합니다." >&2; exit 2; }
# SQL에 그대로 들어가므로 이름과 시각의 형식을 확인합니다.
[[ $LABEL =~ ^[A-Za-z0-9_-]+$ ]] || { echo "이름은 영문·숫자·-·_만 씁니다: $LABEL" >&2; exit 2; }
[[ $SINCE =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]+)?Z$ ]] || { echo "시각은 UTC ISO 8601(예: 2026-11-19T04:52:00Z)로 줍니다: $SINCE" >&2; exit 2; }
mkdir -p "$OUT"
FILE="$OUT/ops-db-$LABEL.txt"
{
  echo "-- 운영 관리 DB 조회 $LABEL ($(date -u +%Y-%m-%dT%H:%M:%SZ), 측정 시작 $SINCE)"
  # OPS_DB_PSQL은 따옴표가 든 명령 문자열(예: kubectl run --overrides='{...}')이라 셸로 해석합니다.
  { printf "\\set since '%s'\n" "$SINCE"; tr -d '\r' < "$HERE/ops-db-snapshot.sql"; } | bash -c "$OPS_DB_PSQL"
} > "$FILE" 2>&1 || { echo "조회 실패: $FILE" >&2; tail -5 "$FILE" >&2; exit 1; }
echo "운영 관리 DB 조회($LABEL) → $FILE"
