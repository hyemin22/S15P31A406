#!/usr/bin/env bash
# 검사 버전(CHECK_REF)에 대응하는 플랫폼의 검사 구현만 실행합니다. 알 수 없는 버전으로 대신 검사하지 않습니다.
# 운영 관리에서 규칙 문장만 바꾼 묶음은 이전 묶음의 검사 버전을 그대로 받습니다(ADR 0025).
# CHECK_REF가 없으면(이전 배포 플랫폼) 규칙 묶음 버전(POLICY_REF)을 검사 버전으로 씁니다.
# 검사 구현은 CHECKED_RULES(관리자가 켠 규칙)에 있는 규칙만 검사하고, 없으면 검사 버전의 규칙을 모두 검사합니다.
source "$(dirname "$0")/lib.sh"

mkdir -p "$CI_STATE"
: >"$CI_STATE/failures.jsonl"
: >"$CI_STATE/policy-ref"

[ -n "${POLICY_REF:-}" ] || fail "규칙 묶음 버전(POLICY_REF)이 필요합니다."
check_ref=${CHECK_REF:-$POLICY_REF}
if [ -n "${CHECKED_RULES:-}" ] && ! [[ "$CHECKED_RULES" =~ ^(none|G-[0-9]{2}(,G-[0-9]{2})*)$ ]]; then
  fail "켠 규칙 목록(CHECKED_RULES) 형식이 올바르지 않습니다: $CHECKED_RULES"
fi
case "$check_ref" in
  policy-v1.0) verifier="$CI_DIR/policies/policy-v1.0.sh" ;;
  policy-v1.1) verifier="$CI_DIR/policies/policy-v1.1.sh" ;;
  *) fail "지원하지 않는 검사 버전입니다: $check_ref (규칙 묶음 $POLICY_REF)" ;;
esac

# 검사 구현을 고른 뒤에만 규칙 묶음 버전을 남깁니다. 실패 결과도 이 값을 사용합니다.
printf '%s\n' "$POLICY_REF" >"$CI_STATE/policy-ref"
exec bash "$verifier"
