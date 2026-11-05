#!/usr/bin/env bash
# Security Scan 단계(Push Image 뒤): Trivy 취약점 검사입니다(G-07, ADR 0047). 사용자 코드를 실행하지 않습니다.
# - 모든 앱: 프론트엔드 의존성 잠금 파일(frontend/package-lock.json)
# - 컨테이너 앱: Push Image 단계가 올린 이미지(digest 참조. 기반 이미지의 OS 패키지와 실행 jar의 라이브러리)
# 고칠 버전이 있는 CRITICAL·HIGH는 실패(G-07)이고, 나머지(MEDIUM 이하, 고칠 버전이 없는 CRITICAL·HIGH)는 경고입니다.
# 이 단계가 실패하면 빌드가 실패로 끝나 배포 플랫폼이 그 이미지를 확인용 배포에 쓰지 않습니다(HOOK-01).
# 검사 결과는 공개 요청의 trivy_result와 같은 모양으로 빌드 로그에 한 줄 남겨(trivy_print_result), 현업자가 배포 플랫폼에서 봅니다(DEP-17).
# 검사하지 못하고 끝나면 이유를 담은 ERROR 결과를 남깁니다.
#
# 환경 변수: IMAGE_TAG, IMAGE_REGISTRY와 레지스트리 계정(Push Image와 같음)
source "$(dirname "$0")/lib.sh"
source "$CI_DIR/trivy.sh"

# 검사하지 못한 이유를 기억해 두었다가, 결과 없이 끝나면 ERROR 결과로 남깁니다. 이유는 사람이 읽을 문구입니다.
ERROR_REASON=''
RESULT_PRINTED=false
fail() {
  echo "[gscode] $*" >&2
  ERROR_REASON=$*
  exit 1
}
print_error_result() {
  local status=$?
  if [ "$status" -ne 0 ] && [ "$RESULT_PRINTED" = false ]; then
    trivy_error_result "${ERROR_REASON:-보안 검사를 실행하지 못했습니다. 빌드 로그를 확인하세요.}" >"$CI_STATE/trivy-result.json" &&
      trivy_print_result "$CI_STATE/trivy-result.json"
  fi
  return "$status"
}
trap print_error_result EXIT

: "${IMAGE_TAG:?IMAGE_TAG가 필요합니다}"

kind=$(app_kind)
image_name=$(cat "$CI_STATE/image-name")
# 취약점마다 하나씩 남기는 실패·경고 수의 상한입니다. 나머지는 건수만 남깁니다.
MAX_ITEMS=50

trivy_prepare_db
if [ "$TRIVY_DB_STALE" = true ]; then
  report_item warning "" "취약점 DB를 새로 받지 못해 이전에 받은 DB로 검사했습니다. 최근에 알려진 취약점은 빠졌을 수 있습니다." "" "" ""
fi

reports=()
log "프론트엔드 의존성 잠금 파일을 검사합니다. (Trivy)"
trivy_scan_lockfile src >"$CI_STATE/trivy-lockfile.json" || fail "의존성 잠금 파일 검사(Trivy)를 실행하지 못했습니다."
reports+=("$CI_STATE/trivy-lockfile.json")
if [ "$kind" = container ]; then
  log "올린 이미지를 검사합니다. (Trivy)"
  trivy_scan_image "$image_name" "${IMAGE_REGISTRY:-gscode-local}/apps/${CI_APP_JOB}:${IMAGE_TAG}" >"$CI_STATE/trivy-image.json" ||
    fail "이미지 검사(Trivy)를 실행하지 못했습니다."
  reports+=("$CI_STATE/trivy-image.json")
fi

findings="$CI_STATE/trivy-findings.json"
trivy_findings "${reports[@]}" >"$findings"
log "취약점: $(trivy_summary "$findings" | jq -r 'to_entries | map("\(.key) \(.value)건") | join(", ")')"
# 버전 정보는 결과를 읽는 데 꼭 필요하지 않으므로, 읽지 못해도 검사는 그대로 판정합니다.
trivy_version_json >"$CI_STATE/trivy-version.json" 2>/dev/null || echo '{}' >"$CI_STATE/trivy-version.json"
# Jenkins 빌드 주소는 현업자에게 보여 주지 않으므로 넣지 않습니다.
trivy_result "$findings" "$CI_STATE/trivy-version.json" >"$CI_STATE/trivy-result.json"
trivy_print_result "$CI_STATE/trivy-result.json"
RESULT_PRINTED=true

blocking=$(jq '[.[] | select(.blocking)] | length' "$findings")
warned=0
while IFS=$'\x1f' read -r is_blocking severity id target package installed fixed title class; do
  path='' request=''
  label="$package $installed ($id${title:+, $title})"
  if [ "$class" = os-pkgs ]; then
    # 기반 이미지(app.Dockerfile)의 OS 패키지는 플랫폼 팀이 기반 이미지를 올려 고칩니다.
    message="기반 이미지 OS 패키지의 $severity 취약점: $label"
    request="이 취약점은 앱 코드가 아니라 GSCode가 관리하는 기반 이미지에 있어. 코드를 고치지 말고 플랫폼 관리자에게 기반 이미지 갱신을 요청하라고 안내해 줘."
  elif [ "$target" = frontend/package-lock.json ]; then
    path=$target
    message="프론트엔드 의존성의 $severity 취약점: $label"
    request="G-07 위반을 고쳐 줘. frontend/package-lock.json의 $package 를 ${fixed:-고쳐진 버전} 이상으로 올려 줘. 직접 쓰는 패키지가 아니면 이 패키지를 가져오는 상위 패키지를 올리거나 package.json의 overrides로 맞춘 뒤 npm install로 잠금 파일을 다시 만들어 줘."
  else
    path=backend/build.gradle.kts
    message="백엔드 라이브러리의 $severity 취약점: $label"
    request="G-07 위반을 고쳐 줘. backend/build.gradle.kts에서 $package 를 ${fixed:-고쳐진 버전} 이상으로 올려 줘. 직접 쓰는 의존성이 아니면 상위 의존성(Spring Boot 등)을 올리거나 버전을 맞춰 줘."
  fi
  if [ "$is_blocking" = true ]; then
    report_item failure G-07 "$message, 고칠 버전 $fixed" "$path" "" "$request"
  else
    warned=$((warned + 1))
    if [ -n "$fixed" ]; then message+=", 고칠 버전 $fixed"; else message+=", 아직 고칠 버전 없음"; fi
    report_item warning G-07 "$message" "$path" "" ""
  fi
done < <(jq -r --argjson n "$MAX_ITEMS" '
  ([.[] | select(.blocking)][:$n] + [.[] | select((.blocking | not) and (.severity == "CRITICAL" or .severity == "HIGH" or .severity == "MEDIUM"))][:$n])[]
  | [.blocking, .severity, .id, .target, .package, .installedVersion, .fixedVersion, .title, .class]
  | '"$JQ_FIELDS" "$findings")

if [ "$blocking" -gt "$MAX_ITEMS" ]; then
  # 위치 없는 G-07은 배포 플랫폼(DEP-09)이 기반 이미지 취약점으로 안내하므로, 건수 항목에는 규칙 ID를 붙이지 않습니다.
  report_item failure "" "고칠 버전이 있는 CRITICAL·HIGH 취약점이 $((blocking - MAX_ITEMS))건 더 있습니다." "" "" \
    "G-07 위반을 고쳐 줘. 위 취약점을 고친 뒤 다시 배포해 남은 취약점을 확인해 줘."
fi
# MEDIUM 이상 경고 중 남기지 못한 것과 LOW·UNKNOWN은 건수만 남깁니다.
rest=$(jq --argjson shown "$warned" '[.[] | select((.blocking | not) and (.severity == "CRITICAL" or .severity == "HIGH" or .severity == "MEDIUM"))] | length - $shown' "$findings")
[ "$rest" -gt 0 ] && report_item warning G-07 "그 밖의 CRITICAL·HIGH·MEDIUM 경고 취약점이 ${rest}건 더 있습니다." "" "" ""
while IFS=$'\x1f' read -r severity count; do
  report_item warning G-07 "$severity 취약점이 ${count}건 있습니다." "" "" ""
done < <(jq -r '[.[] | select(.severity == "LOW" or .severity == "UNKNOWN")] | group_by(.severity)[] | [.[0].severity, length] | '"$JQ_FIELDS" "$findings")

if [ "$blocking" -gt 0 ]; then
  echo
  fail "보안 검사에서 고칠 버전이 있는 CRITICAL·HIGH 취약점 ${blocking}건을 찾았습니다. 위 내용을 고친 뒤 다시 배포하세요(G-07)."
fi
log "보안 검사를 통과했습니다."
