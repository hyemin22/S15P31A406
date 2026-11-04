#!/usr/bin/env bash
# 공개 요청 보안 검사 Job(gscode-security-scan, pipelines/security-scan.Jenkinsfile)의 동작입니다(ADR 0047 결정 2).
# 공개할 산출물(IMAGE_NAME)과 그 커밋의 의존성 잠금 파일을 앱 Job의 Security Scan과 같은 기준으로 Trivy로 검사하고,
# 결과를 배포 플랫폼 보안 검사 웹훅(HOOK-05)으로 보냅니다. 공개 요청을 막지 않고 결과만 보냅니다.
# Lint와 비밀정보 검사는 다시 하지 않습니다(코드가 확인용 배포 때와 같음).
# 검사하지 못하면 status ERROR와 이유를 보냅니다. 결과가 오지 않으면 공개 요청이 「검사 중」으로 남아 승인자가 다시 검사해야 하기 때문입니다.
#
# 사용법: publish-scan.sh                검사하고 결과를 보냅니다.
#         publish-scan.sh error <이유>     결과를 보내지 못한 채 끝났을 때(중단·시간 초과) 파이프라인의 post가 부릅니다.
#                                         만든 결과가 있으면 그 결과를, 없으면 ERROR를 보냅니다. 이미 보냈으면 아무것도 하지 않습니다.
#
# 파이프라인이 넘기는 환경 변수
# - PUBLISH_REQUEST_ID, PROJECT_ID, SCAN_ID, IMAGE_NAME, APP_KIND, REPO_URL, GIT_REF: Job 파라미터(배포 플랫폼이 넣음)
# - WEBHOOK_TOKEN(Credential gscode-platform-webhook-token), PLATFORM_WEBHOOK_URL(HOOK-01 주소. 보낼 주소는 같은 경로의 …/security-scans)
# - GITLAB_TOKEN과 레지스트리 계정: 앱 Job의 checkout.sh·Push Image와 같음
# - CI_APP_JOB, CI_BUILD_NAME, CI_STATE, BUILD_URL
source "$(dirname "$0")/lib.sh"
source "$CI_DIR/trivy.sh"
set +x

# 테스트는 curl을 가짜로 바꿉니다.
CURL=${CURL:-curl}
SENT="$CI_STATE/publish-scan.sent"
RESULT="$CI_STATE/publish-scan-result.json"
ERROR_REASON="$CI_STATE/publish-scan.error"

: "${PUBLISH_REQUEST_ID:?PUBLISH_REQUEST_ID가 필요합니다}"
: "${SCAN_ID:?SCAN_ID가 필요합니다}"
: "${WEBHOOK_TOKEN:?WEBHOOK_TOKEN이 필요합니다}"
: "${PLATFORM_WEBHOOK_URL:?PLATFORM_WEBHOOK_URL이 필요합니다}"
# 결과를 받을 공개 요청과 검사 실행을 알아야 보낼 수 있으므로, 이 둘이 틀리면 보내지 않고 끝냅니다.
[[ $PUBLISH_REQUEST_ID =~ ^[0-9]+$ ]] || fail "PUBLISH_REQUEST_ID 형식이 올바르지 않습니다."
[[ $SCAN_ID =~ ^[0-9a-f]{32}$ ]] || fail "SCAN_ID 형식이 올바르지 않습니다."
[[ $PLATFORM_WEBHOOK_URL == */jenkins ]] || fail "PLATFORM_WEBHOOK_URL은 …/api/v1/webhooks/jenkins여야 합니다."
UPLOAD_URL="${PLATFORM_WEBHOOK_URL%/jenkins}/security-scans"

# 결과(result)를 HOOK-05로 보냅니다. 빌드 로그에 주소·토큰이 찍히지 않게 오류 메시지를 숨기고(-s),
# 플랫폼이 재시작하는 동안을 위해 10초 간격으로 여섯 번 다시 보냅니다.
send_result() {
  local body
  body=$(jq -c --argjson id "$PUBLISH_REQUEST_ID" --arg scanId "$SCAN_ID" '{publishRequestId: $id, scanId: $scanId, result: .}' "$1")
  log "배포 플랫폼에 보안 검사 결과를 보냅니다. (status: $(jq -r .status "$1"))"
  printf '%s' "$body" | "$CURL" -s -o /dev/null --fail --retry 6 --retry-delay 10 --retry-all-errors --max-time 10 \
    -X PUT \
    -H "Content-Type: application/json" \
    -H "X-GSCode-Webhook-Token: $WEBHOOK_TOKEN" \
    --data-binary @- \
    "$UPLOAD_URL" || {
    log "배포 플랫폼에 보안 검사 결과를 보내지 못했습니다."
    return 1
  }
  : >"$SENT"
}

# 검사하지 못한 결과(ERROR)를 만듭니다.
error_result() {
  jq -n --arg error "$1" --arg buildUrl "${BUILD_URL:-}" --arg scannedAt "$(date -Iseconds)" \
    '{status: "ERROR", scannedAt: $scannedAt, trivyVersion: null, dbUpdatedAt: null, summary: {}, findings: [],
      buildUrl: (if $buildUrl == "" then null else $buildUrl end), error: $error}' >"$RESULT"
}

if [ "${1:-}" = error ]; then
  [ -f "$SENT" ] && exit 0
  mkdir -p "$CI_STATE"
  [ -s "$RESULT" ] || error_result "${2:-보안 검사가 끝나기 전에 중단되었습니다.}"
  send_result "$RESULT"
  exit
fi

# 검사 중 실패한 이유를 남깁니다. 이유는 사람이 읽을 문구이며 내부 주소·토큰을 넣지 않습니다.
fail() {
  echo "[gscode] $*" >&2
  printf '%s' "$*" >"$ERROR_REASON"
  exit 1
}

scan() {
  case "${APP_KIND:-}" in
    static | container) ;;
    *) fail "APP_KIND는 static·container 중 하나여야 합니다." ;;
  esac
  [[ ${PROJECT_ID:-} =~ ^[0-9]+$ ]] || fail "PROJECT_ID 형식이 올바르지 않습니다."
  [[ ${IMAGE_NAME:-} =~ ^[A-Za-z0-9.:-]+/apps/[a-z0-9-]+@sha256:[0-9a-f]{64}$ ]] || fail "IMAGE_NAME은 digest로 고정한 앱 산출물 참조여야 합니다."

  # 앱 Job과 같은 규칙으로 커밋을 받습니다(GitLab 주소 아래 저장소만, 저장소 주소는 로그에 남기지 않음).
  bash "$CI_DIR/checkout.sh" || fail "공개할 커밋의 소스를 받지 못했습니다."
  [ -f src/frontend/package.json ] && [ -f src/frontend/package-lock.json ] ||
    fail "공개할 커밋에 frontend/package.json·package-lock.json이 없습니다."

  trivy_prepare_db
  local reports=()
  log "프론트엔드 의존성 잠금 파일을 검사합니다. (Trivy)"
  trivy_scan_lockfile src >"$CI_STATE/trivy-lockfile.json" || fail "의존성 잠금 파일 검사(Trivy)를 실행하지 못했습니다."
  reports+=("$CI_STATE/trivy-lockfile.json")
  # 정적 앱의 산출물은 이미지가 아니라 OCI 아티팩트라 잠금 파일만 검사합니다.
  if [ "$APP_KIND" = container ]; then
    log "공개할 이미지를 검사합니다. (Trivy)"
    trivy_scan_image "$IMAGE_NAME" >"$CI_STATE/trivy-image.json" || fail "이미지 검사(Trivy)를 실행하지 못했습니다."
    reports+=("$CI_STATE/trivy-image.json")
  fi

  local findings="$CI_STATE/trivy-findings.json"
  trivy_findings "${reports[@]}" >"$findings"
  trivy_version_json >"$CI_STATE/trivy-version.json" || fail "Trivy 버전 정보를 읽지 못했습니다."
  # findings는 심각도 순으로 최대 TRIVY_MAX_FINDINGS건, summary는 자르기 전 전체 건수입니다.
  jq -n --slurpfile findings "$findings" --slurpfile version "$CI_STATE/trivy-version.json" \
    --argjson summary "$(trivy_summary "$findings")" --argjson max "$TRIVY_MAX_FINDINGS" \
    --arg buildUrl "${BUILD_URL:-}" --arg scannedAt "$(date -Iseconds)" '
    $findings[0] as $all
    | {status: (if any($all[]; .blocking) then "FAIL" elif ($all | length) > 0 then "WARN" else "PASS" end),
       scannedAt: $scannedAt,
       trivyVersion: $version[0].Version,
       dbUpdatedAt: $version[0].VulnerabilityDB.UpdatedAt,
       summary: $summary,
       findings: [$all[:$max][] | {id, severity, target, package, installedVersion, fixedVersion, title: (.title // .id), blocking}],
       buildUrl: (if $buildUrl == "" then null else $buildUrl end),
       error: null}' >"$RESULT"
  log "취약점: $(jq -r '.summary | to_entries | map("\(.key) \(.value)건") | join(", ")' "$RESULT")"
}

mkdir -p "$CI_STATE"
# if 조건 안에서는 set -e가 꺼지므로, 서브셸에서 검사하고 종료 코드를 따로 봅니다.
set +e
(
  set -e
  scan
)
status=$?
set -e
if [ "$status" -eq 0 ]; then
  send_result "$RESULT"
else
  reason=$(cat "$ERROR_REASON" 2>/dev/null || true)
  # checkout.sh가 상태 폴더를 새로 만들므로 이유를 읽은 뒤에 결과를 만듭니다.
  error_result "${reason:-보안 검사를 실행하지 못했습니다. Jenkins 빌드 로그를 확인하세요.}"
  send_result "$RESULT"
  exit 1
fi
