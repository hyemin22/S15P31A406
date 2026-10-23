#!/usr/bin/env bash
# 운영 RDS를 처음 한 번 준비합니다(S15P31A406-26, ADR 0023). 공유 DB를 바꾸므로 사람이 확인한 뒤 실행합니다.
# - 앱 전용 계정 gscode_app을 만들고(이미 있으면 비밀번호만 Parameter Store 값으로 맞춤) 스키마 권한을 줍니다.
# - 배포 플랫폼 스키마와 인증 스키마를 gscode_app 소유로 적용합니다. app 테이블이 이미 있으면 스키마는 건너뜁니다.
#   (배포 스키마는 빈 DB에 한 번만 실행할 수 있습니다. 운영 관리 테이블은 운영 관리 앱이 시작할 때 만듭니다.)
# - --seed <파일>을 주면 같은 계정으로 그 SQL(템플릿·데이터 소스 등 운영 초기 데이터)을 실행합니다.
# 클러스터 안 임시 pod(postgres:16-alpine)에서 실행하고, 비밀번호는 임시 Secret으로만 넘긴 뒤 지웁니다. 화면에 출력하지 않습니다.
#
# 사용법: bash infra/k8s/eks/db-init.sh --context <EKS 컨텍스트> [--seed <SQL 파일>] [--yes]
set -euo pipefail
# Git Bash가 /gscode/prod/... 같은 Parameter Store 이름을 Windows 경로로 바꾸지 않게 합니다.
export MSYS_NO_PATHCONV=1

CONTEXT=
SEED=
APPLY=false
while [ $# -gt 0 ]; do
  case "$1" in
    --context) CONTEXT=$2; shift 2 ;;
    --seed) SEED=$2; shift 2 ;;
    --yes) APPLY=true; shift ;;
    *) echo "알 수 없는 옵션: $1" >&2; exit 2 ;;
  esac
done
[ -n "$CONTEXT" ] || { echo "--context <운영 EKS 컨텍스트>가 필요합니다." >&2; exit 2; }
[ -z "$SEED" ] || [ -f "$SEED" ] || { echo "seed 파일이 없습니다: $SEED" >&2; exit 2; }

ROOT=$(git rev-parse --show-toplevel)
TF="terraform -chdir=$ROOT/infra/terraform/platform"
K="kubectl --context $CONTEXT"
NS=gscode-db-init
RDS_HOST=$($TF output -raw rds_endpoint)
SSM_PREFIX=$($TF output -raw ssm_prefix)
DB_NAME=gscode
# Windows(Git Bash)의 kubectl은 /tmp 같은 MSYS 경로를 못 읽으므로 Windows 경로로 바꿔 넘깁니다.
winpath() { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else printf '%s' "$1"; fi; }

cat <<EOF
컨텍스트   $CONTEXT
DB        $RDS_HOST/$DB_NAME (마스터 gscode_admin → 앱 계정 gscode_app)
스키마     deployment/backend/src/main/resources/db/schema.sql, auth/src/main/resources/db/auth-schema.sql
초기 데이터 ${SEED:-(없음)}
EOF
if [ "$APPLY" != true ]; then
  echo
  echo "위 내용을 확인했으면 --yes를 붙여 다시 실행합니다."
  exit 0
fi

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"; $K delete namespace $NS --ignore-not-found --wait=false >/dev/null 2>&1 || true' EXIT
umask 077
aws ssm get-parameter --name "$SSM_PREFIX/rds/master-password" --with-decryption --query Parameter.Value --output text | tr -d '\r\n' > "$WORK/admin-password"
aws ssm get-parameter --name "$SSM_PREFIX/db/app-password" --with-decryption --query Parameter.Value --output text | tr -d '\r\n' > "$WORK/app-password"

cp "$ROOT/deployment/backend/src/main/resources/db/schema.sql" "$WORK/10-deployment-schema.sql"
cp "$ROOT/auth/src/main/resources/db/auth-schema.sql" "$WORK/20-auth-schema.sql"
[ -z "$SEED" ] || cp "$SEED" "$WORK/30-seed.sql"
cat > "$WORK/init.sh" <<'SH'
set -eu
export PGHOST PGDATABASE PGSSLMODE=require
ADMIN_PW=$(cat /secrets/admin-password); APP_PW=$(cat /secrets/app-password)
admin() { PGUSER=gscode_admin PGPASSWORD="$ADMIN_PW" psql -v ON_ERROR_STOP=1 -q "$@"; }
app() { PGUSER=gscode_app PGPASSWORD="$APP_PW" psql -v ON_ERROR_STOP=1 -q "$@"; }

# 계정은 있으면 비밀번호만 맞춥니다. 비밀번호는 psql 변수로 넘겨 로그에 남기지 않습니다.
admin -v app_pw="$APP_PW" <<'SQL'
SELECT format('CREATE ROLE gscode_app LOGIN PASSWORD %L', :'app_pw')
 WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'gscode_app') \gexec
SELECT format('ALTER ROLE gscode_app LOGIN PASSWORD %L', :'app_pw') \gexec
GRANT CONNECT, TEMPORARY ON DATABASE gscode TO gscode_app;
GRANT USAGE, CREATE ON SCHEMA public TO gscode_app;
-- 마스터 계정이 사고 대응 때 앱 테이블을 다룰 수 있게 합니다.
GRANT gscode_app TO gscode_admin;
SQL
echo "gscode_app 준비됨"

if [ "$(app -tAc "SELECT to_regclass('public.app') IS NOT NULL")" = t ]; then
  echo "app 테이블이 있어 스키마는 건너뜁니다."
else
  app -f /sql/10-deployment-schema.sql
  app -f /sql/20-auth-schema.sql
  echo "스키마 적용됨"
fi
if [ -f /sql/30-seed.sql ]; then
  app -f /sql/30-seed.sql
  echo "초기 데이터 적용됨"
fi
app -tAc "SELECT count(*) || '개 테이블(gscode_app 소유)' FROM pg_tables WHERE schemaname = 'public' AND tableowner = 'gscode_app'"
SH

$K create namespace $NS >/dev/null
$K -n $NS create secret generic db-init-passwords \
  --from-file=admin-password="$(winpath "$WORK/admin-password")" --from-file=app-password="$(winpath "$WORK/app-password")" >/dev/null
rm -f "$WORK/admin-password" "$WORK/app-password"
$K -n $NS create configmap db-init-sql --from-file="$(winpath "$WORK")" >/dev/null

cat <<EOF | $K apply -f - >/dev/null
apiVersion: batch/v1
kind: Job
metadata:
  name: db-init
  namespace: $NS
spec:
  backoffLimit: 0
  template:
    spec:
      restartPolicy: Never
      nodeSelector: {gscode.kr/zone: platform}
      containers:
        - name: psql
          image: postgres:16-alpine
          command: ["sh", "/sql/init.sh"]
          env:
            - {name: PGHOST, value: "$RDS_HOST"}
            - {name: PGDATABASE, value: "$DB_NAME"}
          volumeMounts:
            - {name: sql, mountPath: /sql}
            - {name: secrets, mountPath: /secrets, readOnly: true}
      volumes:
        - name: sql
          configMap: {name: db-init-sql}
        - name: secrets
          secret: {secretName: db-init-passwords}
EOF
$K -n $NS wait --for=condition=complete --timeout=5m job/db-init >/dev/null 2>&1 || true
$K -n $NS logs job/db-init
[ "$($K -n $NS get job db-init -o jsonpath='{.status.succeeded}')" = 1 ] || { echo "DB 초기화 실패" >&2; exit 1; }
echo "완료. 임시 Namespace($NS)와 비밀번호 Secret을 지웁니다."
