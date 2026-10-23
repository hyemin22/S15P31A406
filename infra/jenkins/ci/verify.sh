#!/usr/bin/env bash
# POLICY_REF에 대응하는 플랫폼의 검사 구현만 실행합니다. 알 수 없는 버전으로 대신 검사하지 않습니다.
source "$(dirname "$0")/lib.sh"

mkdir -p "$CI_STATE"
: >"$CI_STATE/failures.jsonl"
: >"$CI_STATE/policy-ref"

case "${POLICY_REF:-}" in
  policy-v1.0) verifier="$CI_DIR/policies/policy-v1.0.sh" ;;
  '') fail "규칙 묶음 버전(POLICY_REF)이 필요합니다." ;;
  *) fail "지원하지 않는 규칙 묶음 버전입니다: $POLICY_REF" ;;
esac

# 선택한 검사 구현의 버전입니다. 실패 결과도 이 값을 사용합니다.
printf '%s\n' "$POLICY_REF" >"$CI_STATE/policy-ref"
exec bash "$verifier"
