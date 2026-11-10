#!/usr/bin/env bash
# 앱 Namespace 격리 NetworkPolicy(S15P31A406-562)의 앱 DB 대역 조립(eks/app-db-cidrs.sh)과, 운영·로컬 bootstrap이 그 값을
# 루트 Application(env.networkPolicy.databaseCidrs)에 넣는지 확인합니다. AWS·클러스터에 접근하지 않습니다.
# 실행: bash infra/k8s/eks/tests/app-db-cidrs_test.sh  (저장소 어디서든, bash만 필요합니다)
set -uo pipefail

DIR=$(cd "$(dirname "$0")/.." && pwd)
# shellcheck source=../app-db-cidrs.sh
. "$DIR/app-db-cidrs.sh"
passed=0
failed=0

ok() { passed=$((passed + 1)); }
fail() { failed=$((failed + 1)); echo "실패: $1" >&2; }

expect() {
  local name=$1 want=$2 got
  if got=$(app_db_cidrs "$3" 2>/dev/null) && [ "$got" = "$want" ]; then ok; else fail "$name (기대 '$want', 실제 '${got:-}')"; fi
}
expect_fail() {
  local name=$1 input=$2
  if app_db_cidrs "$input" >/dev/null 2>&1; then fail "$name (성공하면 안 됩니다)"; else ok; fi
}

# 문서용 예시 대역(RFC 5737)만 씁니다.
expect '서브넷 하나' '192.0.2.0/24' '192.0.2.0/24'
expect '탭으로 나뉜 두 서브넷' '192.0.2.0/25,192.0.2.128/25' "$(printf '192.0.2.0/25\t192.0.2.128/25\n')"
expect 'CRLF와 줄바꿈' '192.0.2.0/25,192.0.2.128/25' "$(printf '192.0.2.0/25\r\n192.0.2.128/25\r\n')"
expect_fail '빈 출력' ''
expect_fail 'aws CLI의 None' 'None'
expect_fail 'CIDR이 아님' '192.0.2.0'
expect_fail '접두사 길이 초과' '192.0.2.0/33'
expect_fail 'YAML을 깨는 값' '192.0.2.0/24]'

# bootstrap이 조립한 값을 루트 Application의 env.networkPolicy.databaseCidrs로 넘기는지 봅니다.
for script in "$DIR/bootstrap.sh" "$DIR/../local/bootstrap.sh"; do
  if grep -Eq '^ {10}networkPolicy:$' "$script" && grep -Eq '^ {12}databaseCidrs: \[\$APP_DB_CIDRS\]$' "$script"; then
    ok
  else
    fail "$(basename "$(dirname "$script")")/bootstrap.sh가 env.networkPolicy.databaseCidrs를 넣지 않습니다"
  fi
done
if grep -q 'APP_DB_CIDRS=$(app_db_cidrs ' "$DIR/bootstrap.sh"; then ok; else fail 'eks/bootstrap.sh가 app_db_cidrs로 대역을 확인하지 않습니다'; fi

echo "app-db-cidrs: 통과 $passed, 실패 $failed"
[ "$failed" -eq 0 ]
