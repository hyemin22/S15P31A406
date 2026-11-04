#!/usr/bin/env bash
# Verify 단계: 받은 소스(src/)의 비밀정보·고유식별정보 검사입니다(G-01·G-15, ADR 0047). 사용자 코드를 실행하지 않고 파일만 읽습니다.
# - Trivy 내장 규칙에 걸린 비밀정보(알려진 서비스의 API 키·토큰·비밀 키)는 실패입니다(G-01, secretExposed).
#   코드에서 지워도 GitLab 이력에 남으므로 키를 폐기하고 새로 발급하라고 안내합니다.
# - 주민등록번호·외국인등록번호 모양(trivy-secret.yaml의 사용자 정의 규칙)은 원문 줄을 다시 읽어 날짜와 검증 숫자를 확인합니다.
#   검증 숫자까지 맞으면 실패(G-15), 날짜는 맞지만 검증 숫자가 맞지 않으면 개인정보일 수 있는 값으로 경고합니다.
# - 찾은 값은 로그·결과 파일에 남기지 않고 종류와 위치만 남깁니다.
source "$(dirname "$0")/../lib.sh"
source "$CI_DIR/trivy.sh"

violations=0
report="$CI_STATE/secrets.json"
declare -A seen=()

# 13자리 숫자가 주민등록번호·외국인등록번호인지 봅니다. certain: 날짜와 검증 숫자가 맞음, possible: 날짜만 맞음, 빈 값: 아님.
# 성별 자리는 1·2·5·6이 1900년대, 3·4·7·8이 2000년대이고, 5~8은 외국인등록번호입니다. 2020년 10월부터 새로 받은 번호는
# 뒷자리가 임의라 검증 숫자가 맞지 않을 수 있어 경고로 남깁니다.
resident_number_kind() {
  local d=$1
  local mm=$((10#${d:2:2})) dd=$((10#${d:4:2})) g=${d:6:1} year days
  case "$g" in
    1 | 2 | 5 | 6) year=$((1900 + 10#${d:0:2})) ;;
    3 | 4 | 7 | 8) year=$((2000 + 10#${d:0:2})) ;;
    *) return 0 ;;
  esac
  case "$mm" in
    1 | 3 | 5 | 7 | 8 | 10 | 12) days=31 ;;
    4 | 6 | 9 | 11) days=30 ;;
    2) if ((year % 4 == 0 && (year % 100 != 0 || year % 400 == 0))); then days=29; else days=28; fi ;;
    *) return 0 ;;
  esac
  ((dd >= 1 && dd <= days)) || return 0
  local weights=(2 3 4 5 6 7 8 9 2 3 4 5) sum=0 i check
  for i in "${!weights[@]}"; do sum=$((sum + ${d:i:1} * weights[i])); done
  if [ "$g" -le 4 ]; then check=$(((11 - sum % 11) % 10)); else check=$(((13 - sum % 11) % 10)); fi
  if [ "$check" -eq "${d:12:1}" ]; then echo certain; else echo possible; fi
}

# Trivy가 후보를 찾은 줄을 다시 읽어 판정합니다. Trivy 결과의 값은 가려져 있습니다.
check_resident_number() {
  local path=$1 line=$2 kind=none token left right digits
  [[ $path != /* && $path != *..* && -f src/$path && $line =~ ^[0-9]+$ ]] || return 0
  while read -r token; do
    case "$token" in
      *-*)
        left=${token%%-*} right=${token#*-}
        left=${left// /} right=${right// /}
        [[ $left =~ ^[0-9]{6}$ && $right =~ ^[0-9]{7}$ ]] || continue
        digits=$left$right
        ;;
      *)
        [[ $token =~ ^[0-9]{13}$ ]] || continue
        digits=$token
        ;;
    esac
    case $(resident_number_kind "$digits") in
      certain) kind=certain ;;
      possible) [ "$kind" = certain ] || kind=possible ;;
    esac
  done < <(sed -n "${line}p" "src/$path" | tr -d '\r' | grep -oE '[0-9]+( ?- ?[0-9]+)?' || true)

  case "$kind" in
    certain)
      violations=$((violations + 1))
      report_item failure G-15 "주민등록번호 또는 외국인등록번호가 코드에 들어 있습니다." "$path" "$line" \
        "G-15 위반을 고쳐 줘. $path 의 $line번째 줄에 있는 주민등록번호·외국인등록번호를 지워 줘. 예시 데이터에도 실제 형식의 고유식별정보를 넣지 마."
      ;;
    possible)
      report_item warning G-15 "주민등록번호처럼 보이는 값이 있습니다. 실제 개인정보인지 확인하세요." "$path" "$line" \
        "G-15 규칙을 확인하고, $path 의 $line번째 줄의 값이 실제 개인정보면 지워 줘."
      ;;
  esac
}

pull_image "$IMAGE_TRIVY"
log "비밀정보·개인정보를 검사합니다. (Trivy)"
# .git은 넘기지 않습니다. 설정은 이 폴더의 trivy-secret.yaml만 씁니다.
tar -C src --exclude=./.git -cf - . |
  trivy_container --network none -e GSCODE_SECRET_CONFIG="$(cat "$CI_DIR/trivy-secret.yaml")" -- '
    printf "%s\n" "$GSCODE_SECRET_CONFIG" >secret.yaml
    mkdir -p src && tar -xof - -C src
    trivy fs --scanners secret --secret-config secret.yaml --ignorefile .trivyignore --skip-db-update --offline-scan --format json --quiet src' \
  >"$report" || fail "비밀정보 검사(Trivy)를 실행하지 못했습니다."

while IFS=$'\x1f' read -r rule title path line; do
  [ -n "$rule" ] || continue
  [ -z "${seen[$rule:$path:$line]:-}" ] || continue
  seen[$rule:$path:$line]=1
  if [ "$rule" = gscode-kr-resident-number ]; then
    check_resident_number "$path" "$line"
    continue
  fi
  violations=$((violations + 1))
  report_item failure G-01 "비밀정보($title)가 코드에 들어 있습니다." "$path" "$line" \
    "G-01 위반을 고쳐 줘. $path 의 $line번째 줄에 있는 비밀정보를 코드에서 지우고, 필요한 값은 포털의 환경 변수(비밀정보)로 옮겨 줘. 이미 push한 키는 폐기하고 새로 발급해야 해." \
    true
done < <(jq -r '.Results[]? | .Target as $target | .Secrets[]? | [.RuleID, (.Title // .RuleID), $target, .StartLine] | '"$JQ_FIELDS" "$report")

if [ "$violations" -gt 0 ]; then
  echo
  fail "비밀정보·개인정보 검사에서 위반 ${violations}건을 찾았습니다. 위 내용을 고친 뒤 다시 배포하세요."
fi
log "비밀정보·개인정보 검사를 통과했습니다."
