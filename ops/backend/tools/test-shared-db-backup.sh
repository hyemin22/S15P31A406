#!/usr/bin/env bash
# #126: Docker 없이 임시 PostgreSQL 16과 로컬 HTTP S3 대역으로 백업·복원·앱 전용 테이블 삭제를 검증한다.
set -euo pipefail

project_root="$(cd "$(dirname "$0")/../../.." && pwd)"
pg_bin="${OPS_BACKUP_TEST_PG_BIN:-/opt/homebrew/opt/postgresql@16/bin}"
pg_port="${OPS_BACKUP_TEST_PORT:-55439}"
for tool in initdb pg_ctl createdb pg_dump pg_restore; do
  if [[ ! -x "$pg_bin/$tool" ]]; then
    echo "PostgreSQL 16 도구가 필요합니다. OPS_BACKUP_TEST_PG_BIN에 bin 경로를 지정하세요." >&2
    exit 1
  fi
done
if [[ "$("$pg_bin/pg_dump" --version)" != *" 16."* ]]; then
  echo "PostgreSQL 16 도구를 지정하세요." >&2
  exit 1
fi
if [[ ! "$pg_port" =~ ^[0-9]+$ ]]; then
  echo "테스트 포트는 숫자여야 합니다." >&2
  exit 1
fi

# GitLab Docker executor는 root로 실행하지만 initdb는 root 실행을 거절합니다.
# Gradle은 현재 사용자로 두고, 임시 PostgreSQL 프로세스만 이미지의 postgres 계정으로 실행합니다.
if [[ "$(id -u)" == 0 ]]; then
  command -v runuser >/dev/null
  id postgres >/dev/null
fi

run_postgres() {
  if [[ "$(id -u)" == 0 ]]; then
    runuser -u postgres -- "$@"
  else
    "$@"
  fi
}

test_dir="$(mktemp -d "${TMPDIR:-/tmp}/gscode-backup-test.XXXXXX")"
if [[ "$(id -u)" == 0 ]]; then
  chown postgres "$test_dir"
fi
cleanup() {
  if [[ -f "$test_dir/db/postmaster.pid" ]]; then
    run_postgres "$pg_bin/pg_ctl" -D "$test_dir/db" -m immediate stop >/dev/null
  fi
  rm -rf "$test_dir"
}
trap cleanup EXIT
run_postgres "$pg_bin/initdb" -D "$test_dir/db" -U backup_test -A trust --encoding=UTF8 --no-locale >/dev/null
run_postgres "$pg_bin/pg_ctl" -D "$test_dir/db" -l "$test_dir/postgres.log" \
  -o "-h 127.0.0.1 -p $pg_port -k $test_dir" -w start >/dev/null
"$pg_bin/createdb" -h 127.0.0.1 -p "$pg_port" -U backup_test gscode_backup_test
cd "$project_root"
OPS_BACKUP_TEST_PORT="$pg_port" OPS_BACKUP_TEST_PG_BIN="$pg_bin" \
  bash gradlew :ops:test --tests 'kr.co.gscode.management.lifecycle.backup.*' --rerun-tasks
