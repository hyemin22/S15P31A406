#!/usr/bin/env bash
# 로컬 E2E에서 앱 전용 DB(ADR 0035 9절)를 쓸 수 있게 준비합니다. 여러 번 실행해도 결과가 같습니다.
# - 루트 compose의 PostgreSQL에 DB 제공 계정 gscode_app_provisioner를 비밀번호 로그인으로 만들고(rds_iam 없음),
#   PUBLIC의 CONNECT·TEMP를 회수합니다. DB 변경 0010 「운영 계정 SQL」의 로컬판입니다.
# - 공용 데이터 DB gscode_data(회사 데이터 자리, ADR 0041)와 소유 역할 gscode_data_owner, 예시 테이블 sample_station_sales를 만들고
#   DB 제공 계정이 앱 역할에 읽기(SELECT)만 나눠 줄 수 있게 합니다(WITH GRANT OPTION, 공용 데이터 DB는 읽기 전용). 예시 데이터는 지어낸 값입니다.
# - 개발용 샘플 DB gscode_data_sample(ADR 0054)도 같은 모양으로 만들고, 샘플 내려받기(DS-06) 파일을 둘 SeaweedFS 버킷 gscode-sample-data를 만듭니다.
# - SeaweedFS에 이전 공개 DB 백업 버킷(운영의 운영 관리 버킷 자리)을 만듭니다.
# - .env에 앱 DB 키를 넣고 APP_DB_ENABLED=true로 바꿉니다. 비밀값(APP_DB_PROVISIONER_PASSWORD, APP_DB_LOCAL_PASSWORD_KEY)은
#   비어 있을 때만 무작위로 만들고 출력하지 않습니다. 이미 값이 있는 키는 그대로 둡니다.
# 로컬 Argo CD의 env.databaseServer(앱 pod가 접속할 주소)는 bootstrap.sh가 넣습니다.
# 루트 compose를 띄운 뒤 저장소 루트에서 실행합니다: bash infra/k8s/local/app-db-setup.sh
# 자세한 내용은 docs/wiki/03-conventions/local-e2e.md 「앱 전용 DB」를 봅니다.
set -euo pipefail

ROOT=$(git rev-parse --show-toplevel)
ENV_FILE="$ROOT/.env"
PROVISIONER=gscode_app_provisioner
SHARED_DATA_DB=gscode_data
SAMPLE_DATA_DB_DEFAULT=gscode_data_sample
SAMPLE_BUCKET_DEFAULT=gscode-sample-data
BACKUP_BUCKET_DEFAULT=gscode-ops-backup

log() { printf '\n==> %s\n' "$*"; }
env_value() { grep -E "^$1=" "$ENV_FILE" | tail -1 | cut -d= -f2- || true; }
# 값이 비어 있을 때만 넣습니다(.env.example에서 복사한 주석 줄은 지움).
put_if_empty() {
  if [ -z "$(env_value "$1")" ]; then
    sed -i -E "/^#?$1=/d" "$ENV_FILE"
    printf '%s=%s\n' "$1" "$2" >> "$ENV_FILE"
  fi
}
compose() { docker compose --project-directory "$ROOT" "$@"; }

# --- 준비물 ---------------------------------------------------------------
test -f "$ENV_FILE" || { echo ".env가 없습니다. .env.example을 복사해 값을 채웁니다." >&2; exit 1; }
compose exec -T postgres pg_isready -U gscode -d gscode >/dev/null 2>&1 \
  || { echo "루트 compose의 PostgreSQL이 떠 있지 않습니다. docker compose up -d --wait를 먼저 실행합니다." >&2; exit 1; }

# --- .env -----------------------------------------------------------------
log ".env의 앱 DB 키"
POSTGRES_PORT=$(env_value POSTGRES_PORT); POSTGRES_PORT=${POSTGRES_PORT:-15432}
sed -i -E '/^#?APP_DB_ENABLED=/d' "$ENV_FILE"
printf 'APP_DB_ENABLED=true\n' >> "$ENV_FILE"
put_if_empty APP_DB_AUTH password
put_if_empty APP_DB_HOST localhost
put_if_empty APP_DB_PORT "$POSTGRES_PORT"
put_if_empty APP_DB_SHARED_DATA_DATABASE "$SHARED_DATA_DB"
put_if_empty APP_DB_PROVISIONER_PASSWORD "$(openssl rand -hex 24)"
put_if_empty APP_DB_LOCAL_PASSWORD_KEY "$(openssl rand -hex 32)"
put_if_empty APP_DB_KUBE_CONTEXT docker-desktop
put_if_empty APP_DB_BACKUP_BUCKET "$BACKUP_BUCKET_DEFAULT"
put_if_empty APP_DB_BACKUP_ENDPOINT http://localhost:18333
put_if_empty APP_DB_BACKUP_ACCESS_KEY '${S3_ACCESS_KEY}'
put_if_empty APP_DB_BACKUP_SECRET_KEY '${S3_SECRET_KEY}'
# 개발용 샘플(ADR 0054): 샘플 DB와 내려받기(DS-06) 파일을 둘 SeaweedFS 버킷. Athena·오브젝트 스토리지 샘플(SAMPLE_DATA_ROLE_ARN)은 켜지 않습니다.
put_if_empty SAMPLE_DATA_DATABASE "$SAMPLE_DATA_DB_DEFAULT"
put_if_empty SAMPLE_DATA_BUCKET "$SAMPLE_BUCKET_DEFAULT"
put_if_empty SAMPLE_DATA_ENDPOINT http://localhost:18333
put_if_empty SAMPLE_DATA_ACCESS_KEY '${S3_ACCESS_KEY}'
put_if_empty SAMPLE_DATA_SECRET_KEY '${S3_SECRET_KEY}'
[ "$(env_value APP_DB_AUTH)" = password ] || { echo ".env의 APP_DB_AUTH가 password가 아닙니다. 로컬은 password만 씁니다." >&2; exit 1; }
PROVISIONER_PASSWORD=$(env_value APP_DB_PROVISIONER_PASSWORD)
case "$PROVISIONER_PASSWORD" in
  *\'* | *\\* | *' '*) echo "APP_DB_PROVISIONER_PASSWORD에 따옴표·역슬래시·공백을 쓰지 않습니다." >&2; exit 1 ;;
esac
echo "APP_DB_ENABLED=true. 비밀값은 .env에만 있습니다."

# --- DB 제공 계정 -----------------------------------------------------------
# 로컬 superuser(gscode)로 실행합니다. 비밀번호는 명령줄에 남지 않도록 표준 입력의 psql 변수로 넘깁니다.
# 같은 compose를 여러 worktree가 쓰면 마지막에 실행한 worktree의 비밀번호로 바뀝니다.
log "DB 제공 계정 $PROVISIONER (비밀번호 로그인, rds_iam 없음)"
{
  printf '%s\n' "\\set provisioner_password '$PROVISIONER_PASSWORD'"
  cat <<'SQL'
SELECT NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'gscode_app_provisioner') AS missing \gset
\if :missing
CREATE ROLE gscode_app_provisioner;
\endif
ALTER ROLE gscode_app_provisioner WITH LOGIN CREATEDB CREATEROLE NOSUPERUSER PASSWORD :'provisioner_password';
GRANT pg_signal_backend TO gscode_app_provisioner;
-- 만든 앱 역할로 SET ROLE할 수 있어야 스키마 public 소유를 넘길 수 있음
ALTER ROLE gscode_app_provisioner SET createrole_self_grant = 'set';
GRANT CONNECT ON DATABASE postgres TO gscode_app_provisioner;
-- 앱 역할이 플랫폼 DB·기본 DB에 접속하지 못하게 함(로컬 플랫폼 계정 gscode는 superuser라 그대로 접속)
REVOKE CONNECT, TEMP ON DATABASE gscode FROM PUBLIC;
REVOKE CONNECT, TEMP ON DATABASE postgres FROM PUBLIC;
-- 앱 역할에 temp_file_limit·log_min_duration_statement를 걸 권한(ADR 13·14절). 로컬에는 pgaudit가 없어 pgaudit.log는 뺌
GRANT SET ON PARAMETER temp_file_limit, log_min_duration_statement TO gscode_app_provisioner;
SELECT format('역할 %s: createdb=%s createrole=%s superuser=%s', rolname, rolcreatedb, rolcreaterole, rolsuper)
  FROM pg_roles WHERE rolname = 'gscode_app_provisioner';
SQL
} | compose exec -T postgres psql -q -X -U gscode -d gscode -v ON_ERROR_STOP=1 -At

# 비밀번호 로그인을 확인합니다. 컨테이너 안의 127.0.0.1은 비밀번호 없이 붙으므로(trust) 앱 pod와 같은 host.docker.internal로 접속합니다.
# 비밀번호는 명령줄에 넣지 않고 환경 변수 이름만 넘깁니다.
if PGPASSWORD="$PROVISIONER_PASSWORD" compose exec -T -e PGPASSWORD postgres \
  psql -X -h host.docker.internal -p "$POSTGRES_PORT" -U "$PROVISIONER" -d postgres -Atc 'SELECT 1' >/dev/null 2>&1; then
  echo "host.docker.internal:$POSTGRES_PORT 비밀번호 로그인 확인"
else
  echo "host.docker.internal:$POSTGRES_PORT 에 DB 제공 계정으로 로그인하지 못했습니다. 다른 worktree가 같은 compose에 다른 비밀번호를 넣었는지 확인합니다." >&2
  exit 1
fi

# --- 공용 데이터 DB·개발용 샘플 DB ----------------------------------------------------
# ADR 0041·0054 「운영 계정 SQL」의 로컬판입니다. 이미 있으면 권한만 다시 맞춥니다. 실제 회사 데이터는 넣지 않습니다.
# 두 DB 모두 같은 소유 역할·읽기 전용 권한이고, 예시 테이블 sample_station_sales의 값만 다릅니다(지어낸 값, $2가 지점 이름 앞말).
ensure_data_db() {
local DB=$1 PREFIX=$2
case "$DB" in
  [a-z_]*) ;;
  *) echo "데이터 DB 이름($DB)은 소문자·밑줄로 시작해야 합니다." >&2; exit 1 ;;
esac
compose exec -T postgres psql -q -X -U gscode -d gscode -v ON_ERROR_STOP=1 -At -v db="$DB" <<'SQL'
SELECT NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'gscode_data_owner') AS missing \gset
\if :missing
CREATE ROLE gscode_data_owner NOLOGIN;
\endif
SELECT NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = :'db') AS missing \gset
\if :missing
CREATE DATABASE :"db" OWNER gscode_data_owner;
\endif
REVOKE ALL ON DATABASE :"db" FROM PUBLIC;
GRANT CONNECT ON DATABASE :"db" TO gscode_app_provisioner WITH GRANT OPTION;
SQL
compose exec -T postgres psql -q -X -U gscode -d "$DB" -v ON_ERROR_STOP=1 -At -v prefix="$PREFIX" <<'SQL'
ALTER SCHEMA public OWNER TO gscode_data_owner;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO gscode_app_provisioner WITH GRANT OPTION;
-- 공용 데이터 DB는 읽기 전용이라 DB 제공 계정도 SELECT만 나눠 줄 수 있습니다.
ALTER DEFAULT PRIVILEGES FOR ROLE gscode_data_owner IN SCHEMA public
  GRANT SELECT ON TABLES TO gscode_app_provisioner WITH GRANT OPTION;
-- 테이블은 소유 역할로 만듭니다. 그래야 위 기본 권한이 붙습니다.
SET ROLE gscode_data_owner;
CREATE TABLE IF NOT EXISTS sample_station_sales (
  id bigint GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  sales_date date NOT NULL,
  station text NOT NULL,
  fuel text NOT NULL,
  liters numeric(12, 2) NOT NULL
);
INSERT INTO sample_station_sales (sales_date, station, fuel, liters)
SELECT d::date, s, f, round((random() * 900 + 100)::numeric, 2)
  FROM generate_series(current_date - 6, current_date, interval '1 day') d,
       unnest(ARRAY[:'prefix' || ' 1호점', :'prefix' || ' 2호점']) s, unnest(ARRAY['휘발유', '경유']) f
 WHERE NOT EXISTS (SELECT 1 FROM sample_station_sales);
RESET ROLE;
-- 이미 있던 테이블에도 같은 권한을 맞춥니다.
GRANT SELECT ON ALL TABLES IN SCHEMA public TO gscode_app_provisioner WITH GRANT OPTION;
SELECT format('테이블 %s (%s행)', 'sample_station_sales', count(*)) FROM sample_station_sales;
SQL
}
SHARED_DATA_DB=$(env_value APP_DB_SHARED_DATA_DATABASE)
log "공용 데이터 DB $SHARED_DATA_DB"
ensure_data_db "$SHARED_DATA_DB" 예시
SAMPLE_DATA_DB=$(env_value SAMPLE_DATA_DATABASE)
log "개발용 샘플 DB $SAMPLE_DATA_DB (확인용 pod가 dev-rw로 읽음, ADR 0054)"
ensure_data_db "$SAMPLE_DATA_DB" 샘플

# --- 백업 버킷·샘플 버킷 ------------------------------------------------------------
ensure_bucket() {
  local BUCKET=$1
  if compose exec -T seaweedfs sh -c 'echo s3.bucket.list | weed shell -master=127.0.0.1:9333 2>/dev/null' | grep -q "^  $BUCKET\b"; then
    echo "이미 있습니다."
  else
    compose exec -T seaweedfs sh -c "echo 's3.bucket.create -name $BUCKET' | weed shell -master=127.0.0.1:9333 >/dev/null 2>&1"
    compose exec -T seaweedfs sh -c 'echo s3.bucket.list | weed shell -master=127.0.0.1:9333 2>/dev/null' | grep -q "^  $BUCKET\b" \
      || { echo "버킷을 만들지 못했습니다." >&2; exit 1; }
    echo "만들었습니다."
  fi
}
BACKUP_BUCKET=$(env_value APP_DB_BACKUP_BUCKET)
log "SeaweedFS 백업 버킷 $BACKUP_BUCKET"
ensure_bucket "$BACKUP_BUCKET"
SAMPLE_BUCKET=$(env_value SAMPLE_DATA_BUCKET)
log "SeaweedFS 개발용 샘플 버킷 $SAMPLE_BUCKET (샘플 내려받기 파일, ADR 0054)"
ensure_bucket "$SAMPLE_BUCKET"

# --- PostgreSQL 16 클라이언트 도구 ------------------------------------------------
# 복제·백업·복원은 배포 백엔드가 pg_dump·pg_restore(16.x)를 직접 실행합니다. 없어도 DB 만들기·지우기는 됩니다.
log "PostgreSQL 16 클라이언트 도구(pg_dump, pg_restore)"
PG_BIN=$(env_value APP_DB_PG_BIN)
pg_tool() { if [ -n "$PG_BIN" ]; then printf '%s/%s' "$PG_BIN" "$1"; else printf '%s' "$1"; fi; }
if [ -z "$PG_BIN" ] && ! command -v pg_restore >/dev/null 2>&1 && [ -x "/c/Program Files/PostgreSQL/16/bin/pg_restore.exe" ]; then
  PG_BIN="C:/Program Files/PostgreSQL/16/bin"
  put_if_empty APP_DB_PG_BIN "$PG_BIN"
  echo "PATH에 없어 APP_DB_PG_BIN에 $PG_BIN 을 넣었습니다."
fi
for tool in pg_dump pg_restore; do
  VERSION=$("$(pg_tool $tool)" --version 2>/dev/null || true)
  case "$VERSION" in
    *" 16."*) echo "$VERSION" ;;
    "") echo "(없음) $tool 이 없습니다. 복제·백업·복원이 실패합니다. local-e2e.md 「앱 전용 DB」대로 설치합니다." ;;
    *) echo "(버전 다름) $VERSION. 16.x가 필요합니다. APP_DB_PG_BIN에 16의 bin 폴더를 넣습니다." ;;
  esac
done

log "완료"
cat <<EOF
배포 백엔드를 다시 띄우면 앱 DB 기능이 켜집니다(로그: 앱 DB 기능을 켭니다. auth=PASSWORD sharedData=$SHARED_DATA_DB).
공용 데이터를 시험하려면 운영 관리 데이터 소스에 공용 PostgreSQL · 테이블명 sample_station_sales · 읽기를 등록합니다.
그 데이터 소스를 고른 앱은 확인용 배포에서 개발용 샘플 DB($SAMPLE_DATA_DB)를 dev-rw로 읽고, 로컬 개발은 DS-06으로 샘플을 받습니다(ADR 0054).
앱 pod가 접속할 주소(env.databaseServer)는 bash infra/k8s/local/bootstrap.sh가 넣습니다(host.docker.internal:$POSTGRES_PORT, iam: false).
끄려면 .env의 APP_DB_ENABLED=false로 바꾸고 배포 백엔드를 다시 띄웁니다.
EOF
