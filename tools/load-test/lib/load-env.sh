# run.sh·rehearse.sh가 함께 쓰는 설정 읽기. source로 불러 씁니다.
# LOADTEST_ENV(기본 tools/load-test/.env.loadtest, 커밋하지 않음)의 KEY=VALUE를 export합니다. 이미 셸에 있는 값이 이깁니다.
load_loadtest_env() {
  local file=${LOADTEST_ENV:-$1/.env.loadtest} line key
  [ -f "$file" ] || return 0
  while IFS= read -r line || [ -n "$line" ]; do
    line=${line%$'\r'}
    case "$line" in ''|\#*) continue ;; esac
    key=${line%%=*}
    [ -z "${!key+x}" ] && export "$line"
  done < "$file"
  return 0
}
