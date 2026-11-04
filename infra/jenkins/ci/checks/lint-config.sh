#!/usr/bin/env bash
# Verify 단계: Lint 설정 보호(G-04, ADR 0047)입니다. 템플릿에서 받은 Lint 설정이 템플릿의 내용과 같은지 봅니다. 파일만 읽습니다.
# 바꾼 Lint 설정이 저장소에 남은 채로 배포되지 않게 하는 것이 목적입니다.
#
# - 보호 파일: .editorconfig, frontend/.editorconfig, frontend/eslint.config.ts, frontend/.oxlintrc.json,
#   컨테이너 앱은 backend/build.gradle.kts의 ktlint 설정(ktlint가 들어간 줄과 ktlint { } 블록)
# - 허용 내용: ci/lint-config.sha256(경로별 SHA-256). 템플릿(development-guardrail/templates)의 Lint 설정을 바꾸면 새 해시를 더하고,
#   지난 템플릿 버전의 해시는 지우지 않습니다(그 버전으로 만든 저장소가 계속 통과하도록). tests/ci_test.sh가 지금 템플릿과 목록을 맞춰 봅니다.
# - Lint 도구가 읽는 설정 파일을 더 둘 수 없습니다. ktlint는 하위 폴더의 .editorconfig도 읽고, oxlint는 하위 폴더의 .oxlintrc.json도 읽습니다.
#
# 해시만 출력: bash lint-config.sh digest <파일> <보호 파일 경로>  (허용 목록을 고칠 때 씁니다)
if [ "${1:-}" = digest ]; then
  CI_APP_JOB=${CI_APP_JOB:-digest} CI_BUILD_NAME=${CI_BUILD_NAME:-digest} CI_STATE=${CI_STATE:-/tmp}
fi
source "$(dirname "$0")/../lib.sh"

ALLOW_LIST="$CI_DIR/lint-config.sha256"
FRONTEND_FILES=(.editorconfig frontend/.editorconfig frontend/eslint.config.ts frontend/.oxlintrc.json)
BACKEND_FILE=backend/build.gradle.kts

# 보호할 내용의 SHA-256입니다. 줄 끝(CRLF)은 보지 않습니다. build.gradle.kts는 ktlint 설정만 봅니다.
lint_config_digest() {
  local file=$1 path=$2
  if [ "$path" = "$BACKEND_FILE" ]; then
    tr -d '\r' <"$file" | awk '
      function trim(s) { sub(/^[[:space:]]+/, "", s); sub(/[[:space:]]+$/, "", s); return s }
      function braces(s,   o, c) { o = gsub(/\{/, "{", s); c = gsub(/\}/, "}", s); return o - c }
      depth > 0 { print trim($0); depth += braces($0); next }
      tolower($0) ~ /ktlint/ {
        print trim($0)
        if ($0 ~ /^[[:space:]]*ktlint[[:space:]]*\{/) depth = braces($0)
      }'
  else
    tr -d '\r' <"$file"
  fi | sha256sum | cut -c1-64
}

if [ "${1:-}" = digest ]; then
  lint_config_digest "$2" "$3"
  exit 0
fi

cd src
violations=0

violation() {
  violations=$((violations + 1))
  report_item failure G-04 "$1" "$2" "" "G-04 위반을 고쳐 줘. $3"
}

allowed() {
  local path=$1 digest=$2
  grep -v '^[[:space:]]*#' "$ALLOW_LIST" | awk -v p="$path" -v d="$digest" '$1 == p && $2 == d { found = 1 } END { exit !found }'
}

check_file() {
  local path=$1
  if [ ! -f "$path" ]; then
    violation "표준 템플릿의 Lint 설정 파일이 없습니다." "$path" "표준 템플릿의 $path 를 같은 위치에 그대로 되돌려 줘."
    return
  fi
  allowed "$path" "$(lint_config_digest "$path" "$path")" ||
    violation "Lint 설정이 표준 템플릿과 다릅니다. Lint 설정은 바꿀 수 없습니다." "$path" \
      "$path 의 Lint 설정을 표준 템플릿 내용 그대로 되돌려 줘. Lint 규칙을 끄거나 바꾸지 말고, Lint가 알려 준 코드를 고쳐."
}

for path in "${FRONTEND_FILES[@]}"; do check_file "$path"; done

kind=$(cat "$CI_STATE/app-kind" 2>/dev/null || true)
if [ "$kind" = container ] || { [ -z "$kind" ] && [ -f "$BACKEND_FILE" ]; }; then
  [ -f "$BACKEND_FILE" ] && check_file "$BACKEND_FILE"
fi

# 템플릿에 없는 위치의 Lint 설정 파일입니다. 하위 폴더의 설정이 템플릿 설정을 덮어쓸 수 있습니다.
while IFS= read -r path; do
  case "$path" in
    .editorconfig | frontend/.editorconfig | frontend/.oxlintrc.json) ;;
    *)
      violation "표준 템플릿에 없는 Lint 설정 파일은 둘 수 없습니다." "$path" "$path 를 지워 줘. Lint 설정은 표준 템플릿의 파일만 써."
      ;;
  esac
done < <(git ls-files -- '.editorconfig' '*/.editorconfig' '.oxlintrc.json' '*/.oxlintrc.json')

if [ "$violations" -gt 0 ]; then
  echo
  fail "Lint 설정 보호 검사에서 위반 ${violations}건을 찾았습니다. 위 내용을 고친 뒤 다시 배포하세요."
fi
log "Lint 설정 보호 검사를 통과했습니다."
