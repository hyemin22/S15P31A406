# Trivy 검사 공통 함수입니다(ADR 0047). lib.sh 다음에 불러옵니다.
# 앱 Job의 비밀정보 검사(checks/secrets.sh)·Security Scan 단계(security-scan.sh)와 공개 요청 보안 검사 Job(publish-scan.sh)이 함께 씁니다.
#
# - Trivy는 고정 버전 이미지(IMAGE_TRIVY)를 일회용 컨테이너로 실행합니다. 사용자 코드가 아니므로 레지스트리 읽기 자격 증명을 줄 수 있습니다.
# - 검사할 파일은 tar로 표준 입력에 넘겨 컨테이너 안 /tmp/gscode/src에 풉니다. Docker가 호스트에서 돌아 Jenkins 쪽 폴더를 마운트할 수 없기 때문입니다.
# - 사용자 저장소의 trivy.yaml·.trivyignore·trivy-secret.yaml은 쓰지 않습니다. Trivy는 소스 밖(/tmp/gscode)에서 실행하고,
#   설정은 모두 이 폴더의 파일과 명령 인자로 줍니다. 무시 목록은 비어 있는 파일을 넘깁니다.
# - 취약점 DB는 Jenkins 캐시 볼륨(gscode-trivy-cache)에 두고 하루 한 번 갱신합니다. 사용자 코드 컨테이너에는 이 볼륨을 붙이지 않습니다.
#   갱신에 실패하면 가지고 있는 DB로 검사하고 경고를 남기며(TRIVY_DB_STALE=true), DB가 하나도 없으면 실패합니다.

TRIVY_CACHE_VOLUME=${TRIVY_CACHE_VOLUME:-gscode-trivy-cache}
# DB를 다시 받을 간격(초)과 받는 시간 상한(초)입니다.
TRIVY_DB_MAX_AGE=86400
TRIVY_DB_TIMEOUT=600
# 공개 요청 결과(HOOK-05)와 경고에 남기는 취약점 건수 상한입니다. 전체 건수는 summary에 남깁니다.
TRIVY_MAX_FINDINGS=200
TRIVY_DB_STALE=false

# Trivy 컨테이너에서 sh 스크립트를 실행합니다. 캐시 볼륨은 /cache, 작업 폴더는 /tmp/gscode입니다.
# 사용법: trivy_container [docker run 옵션...] -- <sh 스크립트> [스크립트 인자...]  (표준 입력을 컨테이너에 넘깁니다)
trivy_container() {
  local options=()
  while [ "$1" != -- ]; do
    options+=("$1")
    shift
  done
  shift
  local script=$1
  shift
  docker run --rm -i \
    --label "$BUILD_LABEL" \
    --cap-drop ALL \
    --security-opt no-new-privileges \
    -e TRIVY_CACHE_DIR=/cache \
    -e TRIVY_NO_PROGRESS=true \
    -v "$TRIVY_CACHE_VOLUME:/cache" \
    "${options[@]}" \
    --entrypoint sh \
    "$IMAGE_TRIVY" -euc "mkdir -p /tmp/gscode && cd /tmp/gscode && : >/tmp/gscode/.trivyignore && $script" sh "$@"
}

# 취약점 DB를 준비합니다. 마지막으로 받은 지 하루가 지났으면 다시 받습니다. 동시에 도는 빌드는 잠금으로 차례를 지킵니다.
trivy_prepare_db() {
  pull_image "$IMAGE_TRIVY"
  docker volume create --label gscode.ci.trivy=cache "$TRIVY_CACHE_VOLUME" >/dev/null
  local status=0
  trivy_container -- '
    flock /cache/.gscode.lock sh -euc "
      now=\$(date +%s)
      last=\$(cat /cache/gscode-db-updated 2>/dev/null || echo 0)
      [ \$((now - last)) -lt $1 ] && exit 0
      if timeout $2 trivy image --download-db-only --quiet && timeout $2 trivy image --download-java-db-only --quiet; then
        echo \$now >/cache/gscode-db-updated
        exit 0
      fi
      [ -f /cache/db/trivy.db ] && [ -f /cache/java-db/trivy-java.db ] && exit 3
      exit 4"' "$TRIVY_DB_MAX_AGE" "$TRIVY_DB_TIMEOUT" </dev/null || status=$?
  case "$status" in
    0) ;;
    3)
      TRIVY_DB_STALE=true
      log "취약점 DB를 새로 받지 못해 가지고 있는 DB로 검사합니다."
      ;;
    *) fail "취약점 DB를 받지 못했습니다. Jenkins 서버에서 취약점 DB 배포처(mirror.gcr.io)로 나가는 연결을 확인하세요." ;;
  esac
}

# Trivy와 취약점 DB 정보(trivy version -f json)를 표준 출력으로 냅니다.
trivy_version_json() {
  trivy_container --network none -- 'trivy version --format json' </dev/null
}

# 취약점 DB를 쓰는 Trivy 명령의 공통 인자입니다. DB는 trivy_prepare_db가 준비했으므로 받지 않습니다.
# shellcheck disable=SC2016
TRIVY_VULN_ARGS='--skip-db-update --skip-java-db-update --offline-scan --scanners vuln --ignorefile /tmp/gscode/.trivyignore --format json --quiet'

# 소스 폴더의 프론트엔드 의존성 잠금 파일을 검사해 Trivy JSON을 표준 출력으로 냅니다. 두 파일만 넘기고 네트워크는 주지 않습니다.
# npm의 개발 의존성(devDependencies)은 배포되는 화면에 들어가지 않으므로 Trivy 기본값대로 검사하지 않습니다.
# 사용법: trivy_scan_lockfile <소스 폴더>
trivy_scan_lockfile() {
  tar -C "$1" -cf - frontend/package.json frontend/package-lock.json |
    trivy_container --network none -- "
      mkdir -p src && tar -xof - -C src
      flock -s /cache/.gscode.lock trivy fs $TRIVY_VULN_ARGS src"
}

# 올린 이미지(digest 참조)를 레지스트리에서 받아 검사하고 Trivy JSON을 표준 출력으로 냅니다.
# 레지스트리 계정은 환경 변수로만 컨테이너에 넘기고, 이미지 참조는 Jenkins에 설정된 레지스트리 아래만 받습니다.
# 레지스트리를 쓰지 않는 로컬 확인(IMAGE_REGISTRY 없음)은 로컬 Docker의 이미지(두 번째 인자)를 docker save로 넘깁니다.
# 사용법: trivy_scan_image <digest 참조> [로컬 이미지 이름]
trivy_scan_image() {
  local ref=$1 local_ref=${2:-}
  if ! registry_enabled; then
    [ -n "$local_ref" ] || fail "이미지 저장소(IMAGE_REGISTRY)가 설정되지 않아 이미지를 검사할 수 없습니다."
    docker save "$local_ref" | trivy_container --network none -- "
      cat >image.tar
      flock -s /cache/.gscode.lock trivy image $TRIVY_VULN_ARGS --input image.tar"
    return
  fi
  [[ $ref == "$IMAGE_REGISTRY"/apps/*@sha256:* ]] || fail "검사할 이미지가 Jenkins에 설정된 레지스트리의 앱 저장소에 있지 않습니다."
  registry_credentials
  local insecure=()
  [ "${IMAGE_REGISTRY_INSECURE:-false}" = true ] && insecure=(-e TRIVY_INSECURE=true)
  TRIVY_USERNAME=$REGISTRY_USERNAME TRIVY_PASSWORD=$REGISTRY_PASSWORD \
    trivy_container -e TRIVY_USERNAME -e TRIVY_PASSWORD "${insecure[@]}" -- "
      flock -s /cache/.gscode.lock trivy image $TRIVY_VULN_ARGS --image-src remote \"\$1\"" "$ref" </dev/null
}

# Trivy JSON 여러 개(파일)를 취약점 목록 하나로 합칩니다. 심각도(CRITICAL→HIGH→MEDIUM→LOW→UNKNOWN) 순이고,
# 고칠 버전이 있는 CRITICAL·HIGH는 blocking입니다(G-07). class는 os-pkgs(기반 이미지의 OS 패키지)·lang-pkgs(라이브러리)입니다.
# 제목은 200자, 설명은 500자까지 남깁니다(설명은 현업자 AI 도구의 취약점 세부 조회 DEP-20·22가 씁니다).
# 사용법: trivy_findings <Trivy JSON 파일...>  → 표준 출력에 JSON 배열
trivy_findings() {
  jq -s '
    def rank: {"CRITICAL":0,"HIGH":1,"MEDIUM":2,"LOW":3}[.] // 4;
    [ .[] | .Results[]? | .Target as $target | (.Class // "") as $class | .Vulnerabilities[]?
      | ((.Severity // "UNKNOWN") | if rank == 4 then "UNKNOWN" else . end) as $severity
      | ((.FixedVersion // "") | if . == "" then null else . end) as $fixed
      | { id: .VulnerabilityID, severity: $severity, target: $target, package: .PkgName,
          installedVersion: .InstalledVersion, fixedVersion: $fixed,
          title: ((.Title // "") | if . == "" then null else .[0:200] end),
          description: ((.Description // "") | if . == "" then null else .[0:500] end),
          blocking: (($severity == "CRITICAL" or $severity == "HIGH") and $fixed != null),
          class: $class } ]
    | unique_by([.id, .target, .package, .installedVersion])
    | sort_by([(.severity | rank), (if .blocking then 0 else 1 end), .id, .package])' "$@"
}

# 취약점 목록의 심각도별 건수입니다.
# 사용법: trivy_summary <취약점 목록 JSON 파일>
trivy_summary() {
  jq '{CRITICAL:0,HIGH:0,MEDIUM:0,LOW:0,UNKNOWN:0} + (group_by(.severity) | map({(.[0].severity): length}) | add // {})' "$1"
}

# 검사 결과 하나를 만들어 표준 출력으로 냅니다. 공개 요청의 trivy_result(ADR 0047 결정 5)와 같은 모양이고,
# 공개 요청 Job은 HOOK-05로 보내고 앱 Job의 Security Scan은 빌드 로그에 남깁니다(trivy_print_result).
# findings는 심각도 순으로 최대 TRIVY_MAX_FINDINGS건, summary는 자르기 전 전체 건수입니다. 버전 파일을 못 만들었으면 '{}'를 넘깁니다.
# 사용법: trivy_result <취약점 목록 JSON 파일> <trivy version JSON 파일> [빌드 주소]
trivy_result() {
  jq -n --slurpfile findings "$1" --slurpfile version "$2" \
    --argjson summary "$(trivy_summary "$1")" --argjson max "$TRIVY_MAX_FINDINGS" \
    --arg buildUrl "${3:-}" --arg scannedAt "$(date -Iseconds)" '
    $findings[0] as $all
    | {status: (if any($all[]; .blocking) then "FAIL" elif ($all | length) > 0 then "WARN" else "PASS" end),
       scannedAt: $scannedAt,
       trivyVersion: ($version[0].Version // null),
       dbUpdatedAt: ($version[0].VulnerabilityDB.UpdatedAt // null),
       summary: $summary,
       findings: [$all[:$max][] | {id, severity, target, package, installedVersion, fixedVersion, title: (.title // .id), description, blocking}],
       buildUrl: (if $buildUrl == "" then null else $buildUrl end),
       error: null}'
}

# 검사하지 못한 결과(ERROR)를 만들어 표준 출력으로 냅니다. 이유는 사람이 읽을 문구이며 내부 주소·토큰을 넣지 않습니다.
# 사용법: trivy_error_result <이유> [빌드 주소]
trivy_error_result() {
  jq -n --arg error "$1" --arg buildUrl "${2:-}" --arg scannedAt "$(date -Iseconds)" \
    '{status: "ERROR", scannedAt: $scannedAt, trivyVersion: null, dbUpdatedAt: null, summary: {}, findings: [],
      buildUrl: (if $buildUrl == "" then null else $buildUrl end), error: $error}'
}

# 확인용 배포의 검사 결과를 빌드 로그에 한 줄(표시 + JSON)로 남깁니다. 배포 플랫폼이 빌드 로그(consoleText)의 마지막 표시 줄을 읽어
# 현업자에게 보여 줍니다(DEP-17). 표시는 deployment/backend의 TrivyResultLog.MARKER와 맞춥니다.
TRIVY_RESULT_MARKER='[gscode-trivy-result] '
# 사용법: trivy_print_result <결과 JSON 파일>
trivy_print_result() {
  printf '%s%s\n' "$TRIVY_RESULT_MARKER" "$(jq -c . "$1")"
}
