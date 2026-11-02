#!/usr/bin/env bash
# Verify 단계(검사 버전 policy-v1.1): policy-v1.0의 표준 템플릿 구조 검사(G-04)에
# 앱 DB 마이그레이션 정적 검사(G-14, ADR 0035 14)를 더합니다. 사용자 코드를 실행하지 않고 파일만 읽습니다.
# DB에 실제로 적용하는 검증은 확인용 배포의 마이그레이션 Job이 합니다.
source "$(dirname "$0")/../lib.sh"

structure_failed=0
bash "$(dirname "$0")/policy-v1.0.sh" || structure_failed=1

# 관리자가 G-14 자동 검사를 끈 묶음이면 마이그레이션 검사를 건너뜁니다.
if ! rule_checked G-14; then
  log "G-14 자동 검사를 끈 규칙 묶음이라 앱 DB 마이그레이션 검사를 건너뜁니다."
  exit "$structure_failed"
fi

cd src
violations=0

violation() {
  local message=$1 location=$2 line=$3 request=$4
  violations=$((violations + 1))
  jq -nc --arg title "$message" --arg path "$location" --arg line "$line" --arg request "G-14 위반을 고쳐 줘. $request" \
    '{ruleId:"G-14",title:$title,location:{path:$path,line:($line|tonumber? // null)},detail:$title,fixRequest:$request,secretExposed:false}' \
    >>"$CI_STATE/failures.jsonl"
  cat <<OUT

[G-14] $message
위치: $location${line:+:$line}
AI에게 이렇게 요청하세요:
"G-14 위반을 고쳐 줘. $request"
OUT
}

# 파일에서 패턴(대소문자 무시)에 걸린 줄마다 위반을 남깁니다. SQL은 줄 끝 주석(--)을 빼고 봅니다.
check_lines() {
  local path=$1 pattern=$2 message=$3 request=$4 strip=${5:-}
  local found
  if [ "$strip" = sql ]; then
    found=$(sed -e 's/--.*$//' "$path" | grep -n -i -E "$pattern" | cut -d: -f1 || true)
  else
    found=$(grep -n -i -E "$pattern" "$path" | cut -d: -f1 || true)
  fi
  for line in $found; do violation "$message" "$path" "$line" "$request"; done
}

if grep -Eq "^type:[[:space:]]*[\"']?fullstack" gscode.yaml 2>/dev/null && [ -d backend ]; then
  migrations=backend/src/main/resources/db/migration

  # Flyway SQL 마이그레이션만 씁니다.
  while IFS= read -r path; do
    case "${path##*/}" in
      V[0-9]*__*.sql | .gitkeep) ;;
      *)
        violation "마이그레이션 폴더에는 Flyway SQL 마이그레이션(V<번호>__<설명>.sql)만 둡니다." "$path" "" \
          "$path 를 V<번호>__<설명>.sql 마이그레이션으로 바꾸거나 마이그레이션 폴더 밖으로 옮겨 줘."
        ;;
    esac
  done < <(git ls-files -- "$migrations")

  while IFS= read -r path; do
    check_lines "$path" '(BaseJavaMigration|JavaMigration)' \
      "Java·Kotlin 마이그레이션은 쓸 수 없습니다." "이 마이그레이션을 $migrations 의 V<번호>__<설명>.sql 파일로 옮겨 줘."
    check_lines "$path" 'hbm2ddl' \
      "Hibernate가 스키마를 바꾸게 하는 설정은 쓸 수 없습니다." "hbm2ddl 설정을 지우고 스키마 변경은 Flyway 마이그레이션으로 옮겨 줘."
  done < <(git ls-files -- 'backend/src/main/*.kt' 'backend/src/main/*.java')

  while IFS= read -r path; do
    check_lines "$path" 'liquibase' \
      "Flyway 외의 마이그레이션 도구는 쓸 수 없습니다." "Liquibase 의존성을 지우고 스키마 변경은 Flyway 마이그레이션으로 옮겨 줘."
  done < <(git ls-files -- 'backend/*.gradle.kts' 'backend/*.gradle')

  while IFS= read -r path; do
    check_lines "$path" 'SPRING_JPA_HIBERNATE_DDL_AUTO' \
      "ddl-auto를 환경 변수로 바꿀 수 없습니다." "SPRING_JPA_HIBERNATE_DDL_AUTO를 지워 줘. 스키마는 Flyway 마이그레이션으로만 바꿔."
  done < <(git grep -l -I 'SPRING_JPA_HIBERNATE_DDL_AUTO' -- . 2>/dev/null)

  # 앱 설정: ddl-auto는 none·validate만, Flyway 묶음 설정은 템플릿 값 그대로
  while IFS= read -r path; do
    while IFS=: read -r line value; do
      value=$(printf '%s' "$value" | sed -e 's/#.*$//' -e 's/^[^:=]*[:=][[:space:]]*//' -e "s/[\"'[:space:]]//g" | tr 'A-Z' 'a-z')
      case "$value" in
        none | validate) ;;
        *)
          violation "spring.jpa.hibernate.ddl-auto는 none·validate만 쓸 수 있습니다." "$path" "$line" \
            "ddl-auto를 none으로 되돌리고 스키마 변경은 Flyway 마이그레이션으로 옮겨 줘."
          ;;
      esac
    done < <(grep -n -i -E 'ddl[-_]?auto[[:space:]]*[:=]' "$path")
    if [[ "$path" == *.properties ]] || grep -q 'flyway' "$path"; then
      check_lines "$path" '^[[:space:]]*(spring\.flyway\.)?(group[[:space:]]*[:=][[:space:]]*["'"'"']?false|mixed[[:space:]]*[:=][[:space:]]*["'"'"']?true|out-of-order[[:space:]]*[:=][[:space:]]*["'"'"']?true|clean-disabled[[:space:]]*[:=][[:space:]]*["'"'"']?false)' \
        "템플릿의 Flyway 설정(group: true, mixed: false, out-of-order: false, clean-disabled: true)을 바꿀 수 없습니다." \
        "Flyway 설정을 템플릿 값으로 되돌려 줘. 마이그레이션은 한 트랜잭션으로 묶여야 해."
    fi
  done < <(git ls-files -- 'backend/src/main/resources/application*.yaml' 'backend/src/main/resources/application*.yml' 'backend/src/main/resources/application*.properties')

  # 마이그레이션 SQL: 트랜잭션 밖 문장, 권한·구조 변경
  while IFS= read -r path; do
    check_lines "$path" 'executeInTransaction' \
      "마이그레이션을 트랜잭션 밖에서 돌리는 설정은 쓸 수 없습니다." "executeInTransaction 설정을 지워 줘."
    check_lines "$path" '\bCONCURRENTLY\b|\bVACUUM\b|\b(CREATE|DROP)[[:space:]]+DATABASE\b|\bALTER[[:space:]]+SYSTEM\b|^[[:space:]]*(BEGIN|START[[:space:]]+TRANSACTION|COMMIT|ROLLBACK)([[:space:]]+(TRANSACTION|WORK))?[[:space:]]*;' \
      "트랜잭션 안에서 실행할 수 없는 문장은 마이그레이션에 쓸 수 없습니다." \
      "$path 에서 CONCURRENTLY를 빼고, VACUUM·DATABASE·ALTER SYSTEM·트랜잭션 제어 문장은 지워 줘." sql
    check_lines "$path" '\b(GRANT|REVOKE)\b|\bALTER[[:space:]]+ROLE\b|\bCREATE[[:space:]]+EXTENSION\b|\bDROP[[:space:]]+SCHEMA\b' \
      "권한·확장·스키마는 플랫폼이 정하므로 마이그레이션에서 바꿀 수 없습니다." \
      "$path 에서 GRANT·REVOKE·ALTER ROLE·CREATE EXTENSION·DROP SCHEMA 문장을 지워 줘." sql
  done < <(git ls-files -- "$migrations/*.sql")
fi

if [ "$violations" -gt 0 ]; then
  echo
  fail "앱 DB 마이그레이션 검사에서 위반 ${violations}건을 찾았습니다. 위 내용을 고친 뒤 다시 배포하세요."
fi
[ "$structure_failed" -eq 0 ] || exit 1
log "앱 DB 마이그레이션 검사를 통과했습니다."
