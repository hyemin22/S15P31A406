#!/usr/bin/env bash
# 운영 ALB 접속 허용 대역 값 조립(eks/inbound-cidrs.sh)의 테스트입니다(S15P31A406-389). AWS·클러스터에 접근하지 않습니다.
# 실행: bash infra/k8s/eks/tests/inbound-cidrs_test.sh  (저장소 어디서든, bash만 필요합니다)
set -uo pipefail

DIR=$(cd "$(dirname "$0")/.." && pwd)
# shellcheck source=../inbound-cidrs.sh
. "$DIR/inbound-cidrs.sh"
passed=0
failed=0

# 기대한 값을 출력하고 성공하는지 봅니다.
expect() {
  local name=$1 want=$2 got
  shift 2
  if got=$(alb_inbound_cidrs "$@" 2>/dev/null) && [ "$got" = "$want" ]; then
    passed=$((passed + 1))
  else
    failed=$((failed + 1))
    echo "실패: $name (기대 '$want', 실제 '${got:-}')" >&2
  fi
}

# 실패하고, stderr에 이유(패턴)를 쓰는지 봅니다.
expect_fail() {
  local name=$1 pattern=$2 err
  shift 2
  if err=$(alb_inbound_cidrs "$@" 2>&1 >/dev/null); then
    failed=$((failed + 1))
    echo "실패: $name (성공하면 안 됩니다)" >&2
  elif [[ $err != *"$pattern"* ]]; then
    failed=$((failed + 1))
    echo "실패: $name (오류 문구 '$err')" >&2
  else
    passed=$((passed + 1))
  fi
}

# 파라미터가 없거나 비어 있으면 지금처럼 전체 공개입니다.
expect "빈 값" 0.0.0.0/0 "" 60 2
expect "공백·쉼표만" 0.0.0.0/0 " , ,
" 60 2
expect "0.0.0.0/0만" 0.0.0.0/0 "0.0.0.0/0" 60 2
expect "0.0.0.0/0이 섞이면 전체 공개" 0.0.0.0/0 "203.0.113.0/24,0.0.0.0/0" 60 2

# 여러 값: StringList(쉼표), 공백·줄바꿈 구분, 앞자리 0·중복 정리
expect "하나" 203.0.113.0/24 "203.0.113.0/24" 60 2
expect "여러 값" 203.0.113.0/24,198.51.100.7/32 "203.0.113.0/24,198.51.100.7/32" 60 2
expect "쉼표 뒤 공백·줄바꿈" 203.0.113.0/24,198.51.100.7/32,192.0.2.0/25 "203.0.113.0/24, 198.51.100.7/32
192.0.2.0/25" 60 2
expect "중복 제거" 203.0.113.0/24,198.51.100.7/32 "203.0.113.0/24,198.51.100.7/32,203.0.113.0/24" 60 2
expect "앞자리 0 정리" 10.1.0.0/16 "010.001.000.000/16" 60 2

# 한도: 대역 × 포트 2개가 규칙 한도 이하면 통과, 넘으면 실패
cidrs_of() { local i out=; for ((i = 1; i <= $1; i++)); do out+="10.0.$i.0/24,"; done; printf '%s' "${out%,}"; }
expect "한도 딱 맞음(30개 × 2 = 60)" "$(cidrs_of 30)" "$(cidrs_of 30)" 60 2
expect_fail "한도 초과(31개 × 2 = 62)" "62개 규칙이 보안 그룹 규칙 한도 60개를 넘습니다" "$(cidrs_of 31)" 60 2
expect_fail "중복을 뺀 뒤에도 초과" "한도 2개를 넘습니다" "203.0.113.0/24,198.51.100.7/32,203.0.113.0/24" 2 2
expect "중복을 빼면 한도 안" 203.0.113.0/24 "203.0.113.0/24,203.0.113.0/24" 2 2

# 형식 오류는 ALB를 바꾸지 않고 멈춥니다.
expect_fail "마스크 없음" "형식이 틀립니다" "203.0.113.7" 60 2
expect_fail "IPv6" "형식이 틀립니다" "2001:db8::/32" 60 2
expect_fail "글자" "형식이 틀립니다" "203.0.113.0/24,office" 60 2
expect_fail "옥텟 범위" "범위가 틀립니다" "256.0.0.0/8" 60 2
expect_fail "마스크 범위" "범위가 틀립니다" "203.0.113.0/33" 60 2
expect_fail "호스트 부분" "호스트 부분이 0이 아닙니다" "203.0.113.7/24" 60 2

echo "통과 $passed, 실패 $failed"
[ "$failed" -eq 0 ]
