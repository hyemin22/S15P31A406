#!/usr/bin/env bash
# 이전 회사 데이터(버킷 gscode-dummy-data-<계정>, Glue DB gscode_dummy)를 새 이름(버킷 gscode-data-<계정>, Glue DB gscode_data)으로 옮깁니다(ADR 0043).
# S3 버킷과 Glue DB는 이름을 바꿀 수 없어서 새로 만든 쪽(Terraform app-data.tf)에 복사합니다.
#
# - 파일: 이전 버킷의 모든 파일을 같은 경로로 복사합니다. 관리자 조회 결과(athena-results/)는 옮기지 않습니다.
# - 테이블: 이전 Glue DB의 테이블 정의를 새 DB에 같은 이름으로 만들고, 위치(LOCATION)의 버킷만 새 버킷으로 바꿉니다. 이미 있으면 덮어씁니다.
# - 이전 버킷·DB·작업 그룹은 지우지 않습니다. 새 쪽을 확인한 뒤 사람이 따로 지웁니다(aws-infra-setup.md 10-13).
#
# 저장소 루트의 Git Bash에서 실행합니다. 기본은 할 일만 보여 주고(읽기만), --yes를 주면 실행합니다.
#   bash infra/terraform/data-lake-migrate.sh          # 미리 보기
#   bash infra/terraform/data-lake-migrate.sh --yes    # 실행
set -euo pipefail

export AWS_PROFILE=${AWS_PROFILE:-gscode}
export AWS_REGION=${AWS_REGION:-us-east-2}
APPLY=false
[ "${1:-}" = "--yes" ] && APPLY=true

if ! command -v aws >/dev/null 2>&1 && command -v cygpath >/dev/null 2>&1; then
  export PATH="$PATH:$(cygpath "$LOCALAPPDATA")/Microsoft/WinGet/Links:/c/Program Files/Amazon/AWSCLIV2"
fi
# Windows의 python3는 Microsoft Store 안내 바로 가기일 수 있어, 실제로 실행되는 것을 고릅니다.
PYTHON=
for candidate in python3 python; do
  if command -v "$candidate" >/dev/null 2>&1 && "$candidate" -c 'import json' >/dev/null 2>&1; then PYTHON=$candidate; break; fi
done
[ -n "$PYTHON" ] || { echo "Python 3이 필요합니다."; exit 1; }

ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
SOURCE_BUCKET=${SOURCE_BUCKET:-gscode-dummy-data-$ACCOUNT}
SOURCE_DB=${SOURCE_DB:-gscode_dummy}
TARGET_BUCKET=${TARGET_BUCKET:-gscode-data-$ACCOUNT}
TARGET_DB=${TARGET_DB:-gscode_data}

echo "계정 $ACCOUNT, 리전 $AWS_REGION"
echo "파일   s3://$SOURCE_BUCKET → s3://$TARGET_BUCKET (athena-results/ 제외)"
echo "테이블 $SOURCE_DB → $TARGET_DB"

aws s3api head-bucket --bucket "$TARGET_BUCKET" >/dev/null 2>&1 || { echo "새 버킷 $TARGET_BUCKET이 없습니다. Terraform app-data.tf를 먼저 적용합니다."; exit 1; }
aws glue get-database --name "$TARGET_DB" >/dev/null 2>&1 || { echo "새 Glue DB $TARGET_DB가 없습니다. Terraform app-data.tf를 먼저 적용합니다."; exit 1; }

echo
echo "== 파일"
if $APPLY; then
  aws s3 sync "s3://$SOURCE_BUCKET" "s3://$TARGET_BUCKET" --exclude "athena-results/*" --only-show-errors
  echo "복사했습니다."
else
  aws s3 sync "s3://$SOURCE_BUCKET" "s3://$TARGET_BUCKET" --exclude "athena-results/*" --dryrun
fi

echo
echo "== 테이블"
for table in $(aws glue get-tables --database-name "$SOURCE_DB" --query 'TableList[].Name' --output text); do
  # get-table 결과에서 create-table이 받는 값만 남기고, 위치의 버킷 이름만 바꿉니다.
  input=$(aws glue get-table --database-name "$SOURCE_DB" --name "$table" --output json |
    "$PYTHON" -c '
import json, sys
source, target = sys.argv[1], sys.argv[2]
table = json.load(sys.stdin)["Table"]
keep = ["Name", "Description", "Owner", "Retention", "StorageDescriptor", "PartitionKeys", "TableType", "Parameters"]
data = {k: table[k] for k in keep if k in table}
location = data.get("StorageDescriptor", {}).get("Location", "")
prefix = "s3://" + source + "/"
if not location.startswith(prefix) and location != "s3://" + source:
    sys.exit("위치가 이전 버킷이 아닙니다: " + location)
data["StorageDescriptor"]["Location"] = "s3://" + target + location[len("s3://" + source):]
print(json.dumps(data))
' "$SOURCE_BUCKET" "$TARGET_BUCKET")
  location=$(printf '%s' "$input" | "$PYTHON" -c 'import json,sys; print(json.load(sys.stdin)["StorageDescriptor"]["Location"])')
  if aws glue get-table --database-name "$TARGET_DB" --name "$table" >/dev/null 2>&1; then action=update-table; else action=create-table; fi
  echo "$action $TARGET_DB.$table → $location"
  if $APPLY; then
    aws glue "$action" --database-name "$TARGET_DB" --table-input "$input" >/dev/null
  fi
done

echo
if $APPLY; then
  echo "끝났습니다. Athena에서 SELECT count(*) FROM $TARGET_DB.<테이블>로 확인한 뒤 운영 관리 데이터 소스를 새 테이블명으로 등록합니다."
else
  echo "미리 보기입니다. 실행하려면 --yes를 붙입니다."
fi
