#!/usr/bin/env bash
# Verify 단계: 받은 소스(src/)가 표준 템플릿 구조를 따르는지 검사하고, 앱 종류를 $CI_STATE/app-kind에 남깁니다.
# 위반이 하나라도 있으면 실패하고 뒤 단계를 실행하지 않습니다. 사용자 코드를 실행하지 않고 파일만 읽습니다.
# 지금은 빌드에 꼭 필요한 최소 구조만 봅니다. 보호 파일·정책 검사는 템플릿 형식 검사(S15P31A406-130)에서 더합니다.
#
# 환경 변수: APP_TYPE(플랫폼에 등록된 앱 타입. 화면에서 직접 실행해 비어 있으면 gscode.yaml의 type을 따릅니다)
# 실패 메시지는 가드레일 설계의 형식(규칙 ID, 위치, AI에게 보낼 요청)을 따릅니다.
# 관리자가 G-04 자동 검사를 끈 묶음(CHECKED_RULES에 G-04 없음)이면 위반을 알리기만 하고 실패하지 않습니다. 앱 종류는 그대로 판정합니다.
source "$(dirname "$0")/../lib.sh"

cd src
violations=0

violation() {
  local rule=$1 message=$2 location=$3 request=$4
  if ! rule_checked "$rule"; then
    log "[$rule 자동 검사 꺼짐] $message (위치: $location)"
    return
  fi
  violations=$((violations + 1))
  jq -nc --arg rule "$rule" --arg title "$message" --arg path "$location" --arg request "$request" \
    '{ruleId:$rule,title:$title,location:{path:$path,line:null},detail:$title,fixRequest:$request,secretExposed:false}' \
    >>"$CI_STATE/failures.jsonl"
  cat <<EOF

[$rule] $message
위치: $location
AI에게 이렇게 요청하세요:
"$request"
EOF
}

require_file() {
  local path=$1
  if [ ! -f "$path" ]; then
    violation G-04 "표준 템플릿의 필수 파일이 없습니다." "$path" \
      "G-04 위반을 고쳐 줘. 표준 템플릿에 있는 $path 파일을 같은 위치에 되돌려 줘."
  fi
}

# Git이 심볼릭 링크(120000)와 서브모듈(160000)로 기록한 항목은 받지 않습니다.
while read -r mode _ _ path; do
  case "$mode" in
    120000)
      violation G-04 "심볼릭 링크는 쓸 수 없습니다." "$path" \
        "G-04 위반을 고쳐 줘. 심볼릭 링크 $path 를 실제 파일로 바꾸거나 지워 줘."
      ;;
    160000)
      violation G-04 "Git 서브모듈은 쓸 수 없습니다." "$path" \
        "G-04 위반을 고쳐 줘. 서브모듈 $path 를 지우고 필요한 코드를 저장소에 직접 넣어 줘."
      ;;
  esac
done < <(git ls-files -s)

template=
if [ -f gscode.yaml ]; then
  template=$(sed -n "s/^type:[[:space:]]*[\"']\{0,1\}\([A-Za-z0-9_-]*\).*/\1/p" gscode.yaml | head -n 1)
else
  violation G-04 "GSCode 매니페스트가 없습니다." "gscode.yaml" \
    "G-04 위반을 고쳐 줘. 표준 템플릿의 gscode.yaml을 저장소 루트에 되돌려 줘."
fi

# 플랫폼의 앱 타입(app.type)과 템플릿(gscode.yaml의 type)이 맞아야 합니다.
case "${APP_TYPE:-}" in
  '') expected=$template ;;
  STATIC_WEBSITE) expected=frontend ;;
  FE_BE | FE_BE_DB) expected=fullstack ;;
  *) fail "표준 파이프라인이 지원하지 않는 앱 타입입니다: $APP_TYPE" ;;
esac

case "$template" in
  frontend | fullstack)
    if [ "$template" != "$expected" ]; then
      violation G-04 "gscode.yaml의 type($template)이 플랫폼에 등록된 앱 타입($APP_TYPE)과 다릅니다." "gscode.yaml" \
        "G-04 위반을 고쳐 줘. gscode.yaml의 type을 $expected 로 되돌려 줘. type은 바꾸지 않는 값이야."
    fi
    ;;
  '')
    if [ -f gscode.yaml ]; then
      violation G-04 "gscode.yaml에 type이 없습니다." "gscode.yaml" \
        "G-04 위반을 고쳐 줘. gscode.yaml의 type을 표준 템플릿 값으로 되돌려 줘."
    fi
    ;;
  *)
    violation G-04 "gscode.yaml의 type($template)은 표준 템플릿 값(frontend, fullstack)이 아닙니다." "gscode.yaml" \
      "G-04 위반을 고쳐 줘. gscode.yaml의 type을 표준 템플릿 값으로 되돌려 줘."
    ;;
esac

# 표준 파이프라인이 빌드에 쓰는 파일입니다. 빌드·테스트 명령은 파이프라인에 고정되어 있습니다.
require_file frontend/package.json
require_file frontend/package-lock.json
if [ "$expected" = fullstack ]; then
  require_file backend/gradlew
  require_file backend/gradle/wrapper/gradle-wrapper.jar
  require_file backend/gradle/wrapper/gradle-wrapper.properties
  require_file backend/settings.gradle.kts
  require_file backend/build.gradle.kts
fi

if [ "$violations" -gt 0 ]; then
  echo
  fail "표준 템플릿 구조 검사에서 위반 ${violations}건을 찾았습니다. 위 내용을 고친 뒤 다시 배포하세요."
fi

if [ "$expected" = frontend ]; then kind=static; else kind=container; fi
echo "$kind" >"$CI_STATE/app-kind"
log "표준 템플릿 구조 검사를 통과했습니다. (템플릿: $expected, 산출물: $kind)"
