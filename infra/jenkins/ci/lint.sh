#!/usr/bin/env bash
# Lint 단계(Build 뒤): 빌드 볼륨의 소스를 자동 수정 없이 Lint로 검사합니다(G-08, ADR 0047). 한 도구가 실패해도 나머지까지 돌려 결과를 함께 남깁니다.
# - 프론트엔드: oxlint, ESLint. Build 단계가 설치한 node_modules의 도구를 일회용 컨테이너에서 실행합니다(사용자 코드, ADR 0013).
#   설정은 템플릿 파일(.oxlintrc.json, eslint.config.ts)로 지정하고, 하위 폴더의 설정과 무시 파일(.eslintignore 등)은 읽지 않습니다.
#   두 설정 파일이 템플릿 내용인지는 Verify의 Lint 설정 보호(G-04)가 확인했습니다.
# - 백엔드(컨테이너 앱): Jenkins 이미지의 ktlint CLI(lib.sh의 KTLINT_VERSION)로 검사합니다. 사용자 Gradle 빌드의 ktlint 플러그인은 쓰지 않습니다.
# - Lint 오류는 실패(G-08), Lint 경고는 경고입니다. 도구의 JSON 보고서를 읽어 failures.jsonl·warnings.jsonl에 남깁니다.
# - 파일 전체(또는 파일 끝까지)에서 Lint를 끄는 주석은 실패(G-08), 줄 단위로 끄는 주석은 경고입니다. 주석은 Jenkins 쪽 소스(src/)에서 찾습니다.
source "$(dirname "$0")/lib.sh"

kind=$(app_kind)
LINT_DIR=/w/.gscode-lint
# 보고서 하나에서 읽는 크기 상한과, 도구마다 하나씩 남기는 오류·경고 수의 상한입니다. 나머지는 건수만 남깁니다.
REPORT_MAX_BYTES=$((20 * 1024 * 1024))
MAX_ITEMS=50
errors=0

# 도구의 보고서를 Jenkins 쪽 상태 폴더로 옮깁니다. 보고서는 사용자 코드(도구)가 쓴 것이므로 JSON으로만 읽습니다.
fetch_report() {
  run_helper "head -c $REPORT_MAX_BYTES $LINT_DIR/$1 2>/dev/null || true" </dev/null >"$CI_STATE/lint-$1"
}

# 보고서를 읽어 오류는 실패, 경고는 경고로 남깁니다. 보고서를 읽지 못했는데 도구가 실패로 끝났으면 실행 실패로 남깁니다.
# 사용법: report_tool <도구 이름> <보고서 파일 이름> <도구 종료 코드> <보고서를 공통 모양(severity, rule, message, path, line)으로 바꾸는 jq>
report_tool() {
  local tool=$1 report="$CI_STATE/lint-$2" status=$3 filter=$4
  local items="$CI_STATE/lint-$2.items" count_errors count_warnings
  # 결과를 읽지 못하면 검사하지 못한 것이므로 실패입니다.
  if [ ! -s "$report" ] || ! jq "[$filter]" "$report" >"$items" 2>/dev/null; then
    errors=$((errors + 1))
    report_item failure "" "$tool 결과를 읽지 못했습니다(종료 코드 $status)." "" "" \
      "위 빌드 로그에서 $tool 실행 오류를 확인하고 원인을 고쳐 줘. Lint 설정 파일은 바꾸지 마."
    return 0
  fi
  count_errors=$(jq '[.[] | select(.severity == "error")] | length' "$items")
  count_warnings=$(jq '[.[] | select(.severity != "error")] | length' "$items")
  log "$tool: 오류 ${count_errors}건, 경고 ${count_warnings}건"
  while IFS=$'\x1f' read -r severity rule message path line; do
    if [ "$severity" = error ]; then
      report_item failure G-08 "$tool 오류: $message ($rule)" "$path" "$line" \
        "G-08 위반을 고쳐 줘. $path${line:+ 의 ${line}번째 줄}을 $tool 규칙 $rule 에 맞게 고쳐 줘. Lint 규칙을 끄는 주석이나 설정 변경으로 피하지 마."
    else
      report_item warning G-08 "$tool 경고: $message ($rule)" "$path" "$line" ""
    fi
  done < <(jq -r --argjson n "$MAX_ITEMS" '
    ([.[] | select(.severity == "error")][:$n] + [.[] | select(.severity != "error")][:$n])[]
    | [.severity, (.rule // "-"), ((.message // "") | .[0:300]), .path, .line]
    | '"$JQ_FIELDS" "$items")
  if [ "$count_errors" -gt "$MAX_ITEMS" ]; then
    report_item failure G-08 "$tool 오류가 $((count_errors - MAX_ITEMS))건 더 있습니다." "" "" \
      "G-08 위반을 고쳐 줘. 위 $tool 오류를 고친 뒤 로컬에서 $tool 를 돌려 남은 오류도 고쳐 줘."
  fi
  if [ "$count_warnings" -gt "$MAX_ITEMS" ]; then
    report_item warning G-08 "$tool 경고가 $((count_warnings - MAX_ITEMS))건 더 있습니다." "" "" ""
  fi
  if [ "$count_errors" -gt 0 ]; then
    errors=$((errors + count_errors))
  elif [ "$status" -ne 0 ]; then
    errors=$((errors + 1))
    report_item failure "" "$tool 가 오류 없이 실패로 끝났습니다(종료 코드 $status)." "" "" \
      "위 빌드 로그에서 $tool 실행 오류를 확인하고 원인을 고쳐 줘. Lint 설정 파일은 바꾸지 마."
  fi
}

# 줄이 파일 맨 위(앞에 빈 줄·주석·<script>·<template> 태그만 있음)인지 봅니다.
at_file_top() {
  awk -v target="$2" '
    NR >= target { exit 0 }
    {
      s = $0; sub(/^[[:space:]]+/, "", s)
      if (s == "" || s ~ /^(\/\/|\/\*|\*|<!--|-->|<script|<template|<\/?style)/) next
      exit 1
    }' "$1"
}

# 줄 뒤에 Lint를 다시 켜는 주석이 있는지 봅니다.
enabled_after() {
  awk -v from="$2" 'NR > from && /(eslint|oxlint)-enable/ { found = 1 } END { exit !found }' "$1"
}

# Lint를 끄는 주석을 찾습니다. 파일 맨 위에 있거나 다시 켜지 않아 파일 끝까지 끄는 주석, 규칙을 끄는 설정 주석, 파일 단위 ktlint 억제는 실패입니다.
# 줄 단위 주석은 경고입니다. 템플릿이 주는 x- 컴포넌트(frontend/src/components/x/)의 줄 단위 주석은 경고하지 않습니다.
check_disable_comments() {
  local path line text
  while IFS= read -r path; do
    while IFS=: read -r line text; do
      if [[ $text =~ (eslint|oxlint)-disable-(next-)?line ]]; then
        [[ $path == frontend/src/components/x/* ]] ||
          report_item warning G-08 "줄 단위로 Lint를 끈 주석이 있습니다. 꼭 필요한 경우인지 확인하세요." "$path" "$line" ""
      elif [[ $text =~ (eslint|oxlint)-disable ]]; then
        if at_file_top "src/$path" "$line" || ! enabled_after "src/$path" "$line"; then
          errors=$((errors + 1))
          report_item failure G-08 "파일 전체(또는 파일 끝까지)에서 Lint를 끄는 주석은 쓸 수 없습니다." "$path" "$line" \
            "G-08 위반을 고쳐 줘. $path 의 ${line}번째 줄의 Lint 끄기 주석을 지우고, Lint가 알려 주는 코드를 고쳐 줘."
        else
          report_item warning G-08 "일부 구간에서 Lint를 끈 주석이 있습니다. 꼭 필요한 경우인지 확인하세요." "$path" "$line" ""
        fi
      else
        errors=$((errors + 1))
        report_item failure G-08 "파일 전체에서 Lint 규칙을 끄는 설정 주석은 쓸 수 없습니다." "$path" "$line" \
          "G-08 위반을 고쳐 줘. $path 의 ${line}번째 줄의 Lint 설정 주석을 지우고, Lint가 알려 주는 코드를 고쳐 줘."
      fi
    done < <(tr -d '\r' <"src/$path" | grep -n -E '(/\*|//|<!--)[[:space:]]*(eslint|oxlint)-disable|/\*[[:space:]]*(eslint|oxlint)[[:space:]]+[^*]*:[[:space:]]*\[?[[:space:]]*["'"'"']?(off|0)([^0-9A-Za-z_]|$)' || true)
  done < <(git -C src ls-files -- 'frontend/*.vue' 'frontend/*.ts' 'frontend/*.tsx' 'frontend/*.mts' 'frontend/*.cts' \
    'frontend/*.js' 'frontend/*.jsx' 'frontend/*.mjs' 'frontend/*.cjs')

  [ "$kind" = container ] || return 0
  while IFS= read -r path; do
    while IFS=: read -r line text; do
      if [[ $text =~ @file:[[:space:]]*Suppress || $text =~ ktlint-disable[[:space:]]*\*/ || $text =~ /\*[[:space:]]*ktlint-disable ]]; then
        errors=$((errors + 1))
        report_item failure G-08 "파일 단위로 ktlint를 끄는 억제는 쓸 수 없습니다." "$path" "$line" \
          "G-08 위반을 고쳐 줘. $path 의 ${line}번째 줄의 ktlint 억제를 지우고, ktlint가 알려 주는 코드를 고쳐 줘."
      else
        report_item warning G-08 "ktlint 규칙을 끈 억제가 있습니다. 꼭 필요한 경우인지 확인하세요." "$path" "$line" ""
      fi
    done < <(tr -d '\r' <"src/$path" | grep -n -E '(@file:[[:space:]]*Suppress|@Suppress|@SuppressWarnings)[^)]*ktlint|ktlint-disable' || true)
  done < <(git -C src ls-files -- 'backend/*.kt' 'backend/*.kts')
}

log "Lint를 끄는 주석을 찾습니다."
check_disable_comments

run_helper "rm -rf $LINT_DIR && mkdir $LINT_DIR && chown 1000:1000 $LINT_DIR" </dev/null

log "프론트엔드를 oxlint로 검사합니다. (자동 수정 없음)"
status=0
run_npm_tool sh -c 'exec npx --no-install oxlint -c .oxlintrc.json --disable-nested-config --no-ignore --format json >"$1"' \
  sh "$LINT_DIR/oxlint.json" || status=$?
fetch_report oxlint.json
report_tool oxlint oxlint.json "$status" \
  '.diagnostics[] | {severity: (if .severity == "error" then "error" else "warning" end), rule: .code, message: .message,
    path: ("frontend/" + (.filename // "")), line: (.labels[0].span.line // null)}'

log "프론트엔드를 ESLint로 검사합니다. (자동 수정 없음)"
status=0
run_npm_tool npx --no-install eslint --config eslint.config.ts --format json --output-file "$LINT_DIR/eslint.json" . || status=$?
fetch_report eslint.json
report_tool ESLint eslint.json "$status" \
  '.[] | (.filePath | sub("^/w/"; "")) as $path | .messages[]
    | {severity: (if .severity == 2 then "error" else "warning" end), rule: (.ruleId // "parse"), message: .message, path: $path, line: (.line // null)}'

if [ "$kind" = container ]; then
  [ -f "$KTLINT_JAR" ] || fail "Jenkins 이미지에 ktlint($KTLINT_JAR)가 없습니다. Jenkins 이미지를 다시 만드세요."
  log "백엔드를 ktlint ${KTLINT_VERSION}로 검사합니다. (자동 수정 없음)"
  status=0
  # ktlint jar는 표준 입력으로 넘겨 컨테이너 안 /tmp에 둡니다. 사용자 코드가 볼륨에 남긴 파일로 바꿔치기할 수 없습니다.
  run_user_step "$IMAGE_JDK" backend sh -c \
    'cat >/tmp/ktlint.jar && exec java -jar /tmp/ktlint.jar --log-level=warn --relative --reporter=json,output="$1" "src/**/*.kt" "src/**/*.kts" "*.kts"' \
    sh "$LINT_DIR/ktlint.json" <"$KTLINT_JAR" || status=$?
  fetch_report ktlint.json
  report_tool ktlint ktlint.json "$status" \
    '.[] | .file as $file | .errors[] | {severity: "error", rule: .rule, message: .message, path: ("backend/" + $file), line: (.line // null)}'
fi

if [ "$errors" -gt 0 ]; then
  echo
  fail "Lint 검사에서 위반을 찾았습니다. 위 내용을 고친 뒤 다시 배포하세요. Lint 규칙을 끄거나 설정을 바꾸면 안 됩니다(G-08)."
fi
log "Lint 검사를 통과했습니다."
