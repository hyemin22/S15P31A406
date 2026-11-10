# Athena 테이블·오브젝트 스토리지 데이터 소스를 공개 승인된 앱에 연결합니다(ADR 0043).
#
# - 회사 데이터 버킷(data)에 Athena 테이블 데이터(data/<테이블>/)와 파일(objects/)을 둡니다. 관리자(사람)가 채우고, Athena 테이블은 Glue DB에 만듭니다.
#   처음 데이터는 이전 버킷(gscode-dummy-data)에서 infra/terraform/data-lake-migrate.sh로 옮깁니다(aws-infra-setup.md 10-13).
# - 앱 Athena 작업 그룹(gscode-app-<앱 ID>)은 배포 플랫폼이 만들고 지웁니다. 결과는 결과 버킷의 app-<앱 ID>/ 아래에 씁니다.
# - 앱마다 IAM 역할을 만들지 않습니다. 공용 역할(app-data) 하나가 허용 범위의 바깥 경계이고, 배포 플랫폼이 앱의 Pod Identity 연결에
#   세션 정책(받은 테이블·경로·자기 결과 경로·자기 DB 사용자)을 넣어 그 앱이 받은 것만 남깁니다.
#
# 비용(budget.md): 버킷 저장·요청과 Athena 스캔(TB당 5 USD, 조회마다 최소 10MB)만 듭니다. Glue 카탈로그는 무료 범위 안입니다.
# 초과 사용은 세 겹으로 막습니다(ADR 0043 4절).
#   1. 앱 작업 그룹의 조회 1회 스캔 한도 100MB(배포 플랫폼이 작업 그룹을 만들 때 넣음)
#   2. 앱 하나의 하루 과금량 한도 5GB(배포 플랫폼이 1분마다 세고 넘으면 그 앱 작업 그룹을 끔)
#   3. Athena 월 예산(아래 aws_budgets_budget). 넘으면 AWS Budgets가 공용 역할에 거부 정책을 붙여 모든 앱의 Athena·S3를 막습니다.
# 오브젝트 스토리지 업로드는 쓰기 가능한 폴더마다 용량 1GB·하루 업로드 1,000건·파일 1만 개를 넘으면 배포 플랫폼이 업로드 차단 정책으로 막습니다.

locals {
  data_lake_glue_database = "gscode_data"
  # 배포 플랫폼이 앱마다 만드는 Athena 작업 그룹 이름(gscode-app-<앱 ID>)
  data_lake_app_workgroups = "arn:aws:athena:${var.region}:${local.account_id}:workgroup/${local.name}-app-*"

  data_lake_buckets = {
    # 회사 데이터 원본. 지우거나 덮어쓴 파일은 30일 동안 이전 버전으로 남깁니다.
    data = { versioning = "Enabled", expire_days = null }
    # Athena 조회 결과. 앱이 다시 읽을 일이 없어 7일 뒤 지웁니다.
    athena-results = { versioning = "Disabled", expire_days = 7 }
  }

  # 앱 공개 제한 계정 ServiceAccount. 확인용(dev-*)·마이그레이션 Job(prod-admin)은 이 역할을 받지 않습니다.
  data_lake_service_account = "prod-rw"
}

resource "aws_s3_bucket" "data_lake" {
  for_each = local.data_lake_buckets

  bucket = "${local.name}-${each.key}-${local.account_id}"
}

resource "aws_s3_bucket_versioning" "data_lake" {
  for_each = aws_s3_bucket.data_lake

  bucket = each.value.id

  versioning_configuration {
    status = local.data_lake_buckets[each.key].versioning
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "data_lake" {
  for_each = aws_s3_bucket.data_lake

  bucket = each.value.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_public_access_block" "data_lake" {
  for_each = aws_s3_bucket.data_lake

  bucket = each.value.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_lifecycle_configuration" "data_lake" {
  for_each = aws_s3_bucket.data_lake

  bucket = each.value.id

  dynamic "rule" {
    for_each = local.data_lake_buckets[each.key].expire_days == null ? [] : [local.data_lake_buckets[each.key].expire_days]

    content {
      id     = "expire-results"
      status = "Enabled"

      filter {}

      expiration {
        days = rule.value
      }
    }
  }

  rule {
    id     = "expire-noncurrent-versions"
    status = "Enabled"

    filter {}

    noncurrent_version_expiration {
      noncurrent_days = 30
    }
  }
}

# Athena 테이블(External Table)을 두는 Glue DB입니다. 테이블은 관리자가 Athena에서 CREATE EXTERNAL TABLE로 만듭니다(위치는 data 버킷 tables/ 아래).
resource "aws_glue_catalog_database" "data_lake" {
  name        = local.data_lake_glue_database
  description = "GSCode 회사 데이터 Athena 테이블(ADR 0043)"
}


# ---------------------------------------------------------------------------
# 공용 역할: 앱 공개 pod(prod-rw) → 받은 테이블·경로만(세션 정책으로 좁힘)
# ---------------------------------------------------------------------------
# 세션 정책을 쓰려면 연결의 세션 태그를 꺼야 해서(EKS 제약) 신뢰 정책에 세션 태그 조건을 둘 수 없습니다.
# 대신 이 계정의 이 클러스터만 맡게 하고, 이 역할을 연결에 넘길 수 있는 것은 배포 플랫폼뿐입니다(PassRole).
data "aws_iam_policy_document" "app_data_trust" {
  statement {
    sid     = "EksPodIdentity"
    actions = ["sts:AssumeRole", "sts:TagSession"]
    principals {
      type        = "Service"
      identifiers = ["pods.eks.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [local.account_id]
    }
    condition {
      test     = "ArnEquals"
      variable = "aws:SourceArn"
      values   = [module.eks.cluster_arn]
    }
  }
}

resource "aws_iam_role" "app_data" {
  name               = "${local.name}-app-data"
  description        = "User app public pods read granted Athena tables and S3 paths; narrowed per app by Pod Identity session policy (ADR 0043)"
  assume_role_policy = data.aws_iam_policy_document.app_data_trust.json
  # 배포 플랫폼이 고치는 업로드 차단 정책(아래)에 허용 문장이 들어가도 이 범위를 넘지 못하게 합니다.
  permissions_boundary = aws_iam_policy.app_data_boundary.arn
}

# 권한 경계: 공용 역할의 권한 정책과 같은 범위입니다. Terraform만 바꿉니다.
resource "aws_iam_policy" "app_data_boundary" {
  name        = "${local.name}-app-data-boundary"
  description = "Permissions boundary of gscode-app-data (ADR 0043)"
  policy      = data.aws_iam_policy_document.app_data.json
}

# 오브젝트 스토리지 업로드 차단 정책(ADR 0043 4절). 배포 플랫폼이 5분마다 한도를 넘은 폴더의 s3:PutObject 거부로 바꿉니다.
# 처음에는 없는 경로 하나만 거부합니다. 내용은 배포 플랫폼이 관리하므로 Terraform은 바꾸지 않습니다.
resource "aws_iam_policy" "app_data_upload_block" {
  name        = "${local.name}-app-data-upload-block"
  description = "Deny uploads to company data folders over quota; managed by the deployment platform (ADR 0043)"
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid      = "BlockFullUploadFolders"
      Effect   = "Deny"
      Action   = "s3:PutObject"
      Resource = ["${aws_s3_bucket.data_lake["data"].arn}/.gscode-upload-block-none"]
    }]
  })

  lifecycle {
    ignore_changes = [policy]
  }
}

resource "aws_iam_role_policy_attachment" "app_data_upload_block" {
  role       = aws_iam_role.app_data.name
  policy_arn = aws_iam_policy.app_data_upload_block.arn
}

data "aws_iam_policy_document" "app_data" {
  # 세션 태그가 없으므로 이름 규칙(app-*.prod-rw)까지만 열고, 자기 DB 사용자 하나로는 세션 정책이 좁힙니다(ADR 0035의 앱 DB 접속을 이어 감).
  statement {
    sid       = "ConnectAppProdRw"
    actions   = ["rds-db:connect"]
    resources = ["${local.rds_dbuser_arn_prefix}/app-*.${local.data_lake_service_account}"]
  }

  # 앱 작업 그룹에서만 조회합니다. 자기 작업 그룹 하나로는 세션 정책이 좁힙니다.
  statement {
    sid = "QueryAppWorkgroups"
    actions = [
      "athena:StartQueryExecution",
      "athena:GetQueryExecution",
      "athena:GetQueryResults",
      "athena:StopQueryExecution",
      "athena:GetWorkGroup",
    ]
    resources = [local.data_lake_app_workgroups]
  }

  statement {
    sid = "ReadDataCatalog"
    actions = [
      "glue:GetDatabase",
      "glue:GetTable",
      "glue:GetPartition",
      "glue:GetPartitions",
      "glue:BatchGetPartition",
    ]
    resources = [
      "arn:aws:glue:${var.region}:${local.account_id}:catalog",
      aws_glue_catalog_database.data_lake.arn,
      "arn:aws:glue:${var.region}:${local.account_id}:table/${local.data_lake_glue_database}/*",
    ]
  }

  # 오브젝트 스토리지 데이터 소스의 세부 권한(읽기·생성·수정·삭제)과 Athena 테이블 데이터 읽기입니다. 경로는 세션 정책이 좁힙니다.
  statement {
    sid       = "UseCompanyData"
    actions   = ["s3:GetObject", "s3:PutObject", "s3:DeleteObject", "s3:AbortMultipartUpload"]
    resources = ["${aws_s3_bucket.data_lake["data"].arn}/*"]
  }

  statement {
    sid       = "WriteOwnQueryResults"
    actions   = ["s3:GetObject", "s3:PutObject", "s3:AbortMultipartUpload"]
    resources = ["${aws_s3_bucket.data_lake["athena-results"].arn}/app-*"]
  }

  statement {
    sid       = "ListDataBuckets"
    actions   = ["s3:ListBucket", "s3:GetBucketLocation"]
    resources = [for bucket in aws_s3_bucket.data_lake : bucket.arn]
  }
}

resource "aws_iam_role_policy" "app_data" {
  name   = "company-data"
  role   = aws_iam_role.app_data.id
  policy = data.aws_iam_policy_document.app_data.json
}

# ---------------------------------------------------------------------------
# 배포 플랫폼(가이드 버킷 역할에 더함, app-db.tf platform_app_db와 같음)
# ---------------------------------------------------------------------------
data "aws_iam_policy_document" "platform_data_lake" {
  # 앱 DB가 만든 연결(목적 태그 gscode:purpose=app-db)만 고칩니다. Terraform 연결은 app-db.tf의 ProtectTerraformAssociations가 막습니다.
  statement {
    sid       = "UpdateAppDbPodIdentityAssociations"
    actions   = ["eks:UpdatePodIdentityAssociation"]
    resources = ["${local.pod_identity_association_arn_prefix}/*"]
    condition {
      test     = "StringEquals"
      variable = "aws:ResourceTag/${local.app_db_association_tag.key}"
      values   = [local.app_db_association_tag.value]
    }
  }

  statement {
    sid       = "PassAppDataRoleToPodIdentity"
    actions   = ["iam:PassRole"]
    resources = [aws_iam_role.app_data.arn]
    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["pods.eks.amazonaws.com"]
    }
  }

  statement {
    sid       = "GetAppDataRole"
    actions   = ["iam:GetRole"]
    resources = [aws_iam_role.app_data.arn]
  }

  # 앱 작업 그룹을 만들고(결과 위치·조회 1회 스캔 한도·목적 태그) 하루 한도를 넘으면 끄고, 폐기 때 지웁니다. 조회 기록으로 과금량을 셉니다.
  statement {
    sid = "ManageAppWorkgroups"
    actions = [
      "athena:CreateWorkGroup",
      "athena:GetWorkGroup",
      "athena:UpdateWorkGroup",
      "athena:DeleteWorkGroup",
      "athena:TagResource",
      "athena:ListQueryExecutions",
      "athena:BatchGetQueryExecution",
    ]
    resources = [local.data_lake_app_workgroups]
  }

  statement {
    sid       = "ListWorkgroups"
    actions   = ["athena:ListWorkGroups"]
    resources = ["*"]
  }

  # 오브젝트 스토리지 업로드 한도: 폴더의 파일 버전을 세고, 업로드 차단 정책 하나의 내용(버전)만 바꿉니다.
  statement {
    sid       = "CountCompanyDataVersions"
    actions   = ["s3:ListBucketVersions"]
    resources = [aws_s3_bucket.data_lake["data"].arn]
  }

  statement {
    sid = "ManageUploadBlockPolicy"
    actions = [
      "iam:GetPolicy",
      "iam:GetPolicyVersion",
      "iam:ListPolicyVersions",
      "iam:CreatePolicyVersion",
      "iam:DeletePolicyVersion",
    ]
    resources = [aws_iam_policy.app_data_upload_block.arn]
  }

  # 데이터 소스 등록·수정과 권한 맞추기에서 Athena 테이블의 데이터 위치를 읽습니다.
  statement {
    sid     = "ReadTableLocations"
    actions = ["glue:GetTable"]
    resources = [
      "arn:aws:glue:${var.region}:${local.account_id}:catalog",
      aws_glue_catalog_database.data_lake.arn,
      "arn:aws:glue:${var.region}:${local.account_id}:table/${local.data_lake_glue_database}/*",
    ]
  }
}

resource "aws_iam_role_policy" "platform_data_lake" {
  name   = "data-lake"
  role   = module.s3_pod_identity["guides"].iam_role_name
  policy = data.aws_iam_policy_document.platform_data_lake.json
}

# ---------------------------------------------------------------------------
# 3겹: Athena 월 예산. 넘으면 공용 역할에 거부 정책을 붙여 모든 앱의 Athena·회사 데이터 S3를 막습니다.
# ---------------------------------------------------------------------------
# 청구 데이터는 몇 시간~하루 늦게 반영되므로 앱별 하루 한도(2겹)를 빠져나간 경우의 마지막 안전장치입니다.
# 거부 정책에는 rds-db:connect를 넣지 않아 앱 DB 접속은 그대로입니다. 되돌리기는 사람이 합니다(aws-infra-setup.md 10-13).
# 이 계정에 다른 예산이 없어 동작이 있는 예산 하나는 무료 범위 안입니다(budget.md).

resource "aws_budgets_budget" "athena" {
  name         = "${local.name}-athena-monthly"
  budget_type  = "COST"
  limit_amount = var.athena_monthly_budget_usd
  limit_unit   = "USD"
  time_unit    = "MONTHLY"

  cost_filter {
    name   = "Service"
    values = ["Amazon Athena"]
  }

  notification {
    comparison_operator        = "GREATER_THAN"
    threshold                  = 80
    threshold_type             = "PERCENTAGE"
    notification_type          = "ACTUAL"
    subscriber_email_addresses = var.alarm_emails
  }
}

data "aws_iam_policy_document" "app_data_block" {
  statement {
    sid     = "BlockCompanyDataOverBudget"
    effect  = "Deny"
    actions = ["athena:*", "glue:*", "s3:*"]
    # 앱 DB 접속(rds-db:connect)은 막지 않습니다.
    resources = ["*"]
  }
}

resource "aws_iam_policy" "app_data_block" {
  name        = "${local.name}-app-data-over-budget"
  description = "Athena 월 예산을 넘으면 AWS Budgets가 gscode-app-data 역할에 붙입니다(ADR 0043)"
  policy      = data.aws_iam_policy_document.app_data_block.json
}

data "aws_iam_policy_document" "budgets_action_trust" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["budgets.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [local.account_id]
    }
  }
}

resource "aws_iam_role" "budgets_action" {
  name               = "${local.name}-budgets-action"
  description        = "AWS Budgets attaches the over-budget deny policy to gscode-app-data (ADR 0043)"
  assume_role_policy = data.aws_iam_policy_document.budgets_action_trust.json
}

# 거부 정책 하나를 공용 역할(회사 데이터, 개발용 샘플 sample-data.tf)에만 붙이고 뗄 수 있습니다.
data "aws_iam_policy_document" "budgets_action" {
  statement {
    actions   = ["iam:AttachRolePolicy", "iam:DetachRolePolicy"]
    resources = [aws_iam_role.app_data.arn, aws_iam_role.app_sample_data.arn]
    condition {
      test     = "ArnEquals"
      variable = "iam:PolicyARN"
      values   = [aws_iam_policy.app_data_block.arn]
    }
  }
}

resource "aws_iam_role_policy" "budgets_action" {
  name   = "attach-app-data-block"
  role   = aws_iam_role.budgets_action.id
  policy = data.aws_iam_policy_document.budgets_action.json
}

resource "aws_budgets_budget_action" "athena_block" {
  budget_name        = aws_budgets_budget.athena.name
  action_type        = "APPLY_IAM_POLICY"
  approval_model     = "AUTOMATIC"
  notification_type  = "ACTUAL"
  execution_role_arn = aws_iam_role.budgets_action.arn

  action_threshold {
    action_threshold_type  = "PERCENTAGE"
    action_threshold_value = 100
  }

  definition {
    iam_action_definition {
      policy_arn = aws_iam_policy.app_data_block.arn
      # 확인용 pod의 샘플 조회도 같은 작업 그룹·예산을 쓰므로 함께 막습니다(ADR 0055).
      roles = [aws_iam_role.app_data.name, aws_iam_role.app_sample_data.name]
    }
  }

  dynamic "subscriber" {
    for_each = toset(var.alarm_emails)

    content {
      address           = subscriber.value
      subscription_type = "EMAIL"
    }
  }
}
