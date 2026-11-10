# 데이터 소스의 개발용 샘플 데이터셋(ADR 0055). 확인용 pod(dev-rw)가 샘플에 접속하고, 로컬 개발은 배포 플랫폼(DS-06)으로 내려받습니다.
#
# - 샘플 버킷(sample-data)에 Athena 샘플 테이블 데이터(athena/<테이블>/)와 오브젝트 스토리지 샘플(objects/<경로>)을 관리자(사람)가 올립니다.
#   확인용 pod는 같은 경로를 앱별 공간(apps/app-<앱 ID>/objects/<경로>)에만 씁니다. 배포 플랫폼은 내려받기 파일을 exports/에 만듭니다.
# - Athena 샘플 테이블은 Glue DB gscode_data_sample에 관리자가 만듭니다(위치는 샘플 버킷 안).
# - 공용 PostgreSQL 샘플 DB(gscode_data_sample)는 RDS에 사람이 SQL로 만듭니다(ADR 0055 6절). Terraform은 만들지 않습니다.
# - 확인용 pod는 샘플 공용 역할(app-sample-data) 하나를 맡고, 배포 플랫폼이 앱의 dev-rw 연결에 세션 정책을 넣어 그 앱의 데이터 소스만 남깁니다.
#   이 역할은 회사 데이터 버킷·Glue DB와 app-*.prod-rw를 허용하지 않아, 세션 정책이 잘못돼도 회사 데이터로 넘어가지 않습니다.
#
# 비용(budget.md): 샘플 버킷 저장(수 MB~수십 MB)과 확인용 Athena 조회뿐입니다. Athena는 앱 작업 그룹 한도와 월 예산(app-data.tf)을 함께 씁니다.
# 확인용 pod의 앱별 공간 업로드는 앱마다 용량 200MB·하루 업로드 500건·파일 2,000개를 넘으면 배포 플랫폼이 업로드 차단 정책으로 막고, 7일 뒤 지웁니다.

locals {
  sample_data_glue_database = "gscode_data_sample"
  # 앱 확인용 제한 계정 ServiceAccount. 공개 pod(prod-rw)·마이그레이션 Job(*-admin)은 이 역할을 받지 않습니다.
  sample_data_service_account = "dev-rw"
}

resource "aws_s3_bucket" "sample_data" {
  bucket = "${local.name}-sample-data-${local.account_id}"
}

resource "aws_s3_bucket_versioning" "sample_data" {
  bucket = aws_s3_bucket.sample_data.id

  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "sample_data" {
  bucket = aws_s3_bucket.sample_data.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_public_access_block" "sample_data" {
  bucket = aws_s3_bucket.sample_data.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_lifecycle_configuration" "sample_data" {
  bucket = aws_s3_bucket.sample_data.id

  # 확인용 pod가 올린 앱별 공간은 7일 뒤 지웁니다(용량·건수 한도를 세지 않으므로 오래 남기지 않음).
  rule {
    id     = "expire-app-spaces"
    status = "Enabled"

    filter {
      prefix = "apps/"
    }

    expiration {
      days = 7
    }

    noncurrent_version_expiration {
      noncurrent_days = 1
    }
  }

  # 배포 플랫폼이 내려받기용으로 만든 파일은 하루 뒤 지웁니다(주소는 15분만 씀).
  rule {
    id     = "expire-exports"
    status = "Enabled"

    filter {
      prefix = "exports/"
    }

    expiration {
      days = 1
    }

    noncurrent_version_expiration {
      noncurrent_days = 1
    }
  }

  # 관리자가 고치거나 지운 샘플은 30일 동안 이전 버전으로 남깁니다.
  rule {
    id     = "expire-noncurrent-versions"
    status = "Enabled"

    filter {}

    noncurrent_version_expiration {
      noncurrent_days = 30
    }
  }
}

# Athena 샘플 테이블을 두는 Glue DB입니다. 테이블은 관리자가 Athena에서 CREATE EXTERNAL TABLE로 만듭니다(위치는 샘플 버킷 athena/ 아래).
resource "aws_glue_catalog_database" "sample_data" {
  name        = local.sample_data_glue_database
  description = "GSCode 데이터 소스 개발용 샘플 Athena 테이블(ADR 0055)"
}

# ---------------------------------------------------------------------------
# 샘플 공용 역할: 앱 확인용 pod(dev-rw) → 그 앱 데이터 소스의 샘플만(세션 정책으로 좁힘)
# ---------------------------------------------------------------------------
resource "aws_iam_role" "app_sample_data" {
  name               = "${local.name}-app-sample-data"
  description        = "User app dev pods read sample Athena tables and S3 paths and write only to their app space; narrowed per app by Pod Identity session policy (ADR 0055)"
  assume_role_policy = data.aws_iam_policy_document.app_data_trust.json
  # 회사 데이터 역할과 같이 권한 정책과 같은 범위의 권한 경계를 둡니다.
  permissions_boundary = aws_iam_policy.app_sample_data_boundary.arn
}

resource "aws_iam_policy" "app_sample_data_boundary" {
  name        = "${local.name}-app-sample-data-boundary"
  description = "Permissions boundary of gscode-app-sample-data (ADR 0055)"
  policy      = data.aws_iam_policy_document.app_sample_data.json
}

data "aws_iam_policy_document" "app_sample_data" {
  # 확인용 pod의 앱 DB(테스트 DB)·샘플 DB 접속입니다. 자기 DB 사용자 하나로는 세션 정책이 좁힙니다.
  statement {
    sid       = "ConnectAppDevRw"
    actions   = ["rds-db:connect"]
    resources = ["${local.rds_dbuser_arn_prefix}/app-*.${local.sample_data_service_account}"]
  }

  # 앱 작업 그룹(공개 pod와 같이 씀)에서만 조회합니다.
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
    sid = "ReadSampleCatalog"
    actions = [
      "glue:GetDatabase",
      "glue:GetTable",
      "glue:GetPartition",
      "glue:GetPartitions",
      "glue:BatchGetPartition",
    ]
    resources = [
      "arn:aws:glue:${var.region}:${local.account_id}:catalog",
      aws_glue_catalog_database.sample_data.arn,
      "arn:aws:glue:${var.region}:${local.account_id}:table/${local.sample_data_glue_database}/*",
    ]
  }

  # 샘플은 읽기만 합니다(Athena 샘플 테이블 데이터, objects/, 앱별 공간).
  statement {
    sid       = "ReadSamples"
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.sample_data.arn}/*"]
  }

  # 쓰기·삭제는 앱별 공간(apps/app-<앱 ID>/objects/)에만 합니다. 자기 공간 하나로는 세션 정책이 좁힙니다.
  statement {
    sid       = "WriteAppSpaces"
    actions   = ["s3:PutObject", "s3:DeleteObject", "s3:AbortMultipartUpload"]
    resources = ["${aws_s3_bucket.sample_data.arn}/apps/*"]
  }

  statement {
    sid       = "WriteOwnQueryResults"
    actions   = ["s3:GetObject", "s3:PutObject", "s3:AbortMultipartUpload"]
    resources = ["${aws_s3_bucket.data_lake["athena-results"].arn}/app-*"]
  }

  statement {
    sid       = "ListSampleBuckets"
    actions   = ["s3:ListBucket", "s3:GetBucketLocation"]
    resources = [aws_s3_bucket.sample_data.arn, aws_s3_bucket.data_lake["athena-results"].arn]
  }
}

resource "aws_iam_role_policy" "app_sample_data" {
  name   = "sample-data"
  role   = aws_iam_role.app_sample_data.id
  policy = data.aws_iam_policy_document.app_sample_data.json
}

# 앱별 공간 업로드 차단 정책(ADR 0055 2절). 배포 플랫폼이 5분마다 한도를 넘은 앱 공간의 s3:PutObject 거부로 바꿉니다.
# 처음에는 없는 경로 하나만 거부합니다. 내용은 배포 플랫폼이 관리하므로 Terraform은 바꾸지 않습니다.
resource "aws_iam_policy" "app_sample_data_upload_block" {
  name        = "${local.name}-app-sample-data-upload-block"
  description = "Deny uploads to dev pod app spaces over quota; managed by the deployment platform (ADR 0055)"
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid      = "BlockFullUploadFolders"
      Effect   = "Deny"
      Action   = "s3:PutObject"
      Resource = ["${aws_s3_bucket.sample_data.arn}/.gscode-upload-block-none"]
    }]
  })

  lifecycle {
    ignore_changes = [policy]
  }
}

resource "aws_iam_role_policy_attachment" "app_sample_data_upload_block" {
  role       = aws_iam_role.app_sample_data.name
  policy_arn = aws_iam_policy.app_sample_data_upload_block.arn
}

# ---------------------------------------------------------------------------
# 배포 플랫폼(가이드 버킷 역할에 더함): 샘플 역할을 확인용 연결에 넘기고, Glue 샘플 테이블을 읽고, 내려받기 파일을 만듭니다.
# Pod Identity 연결 고치기(eks:UpdatePodIdentityAssociation)는 app-data.tf의 목적 태그 조건을 그대로 씁니다.
# ---------------------------------------------------------------------------
data "aws_iam_policy_document" "platform_sample_data" {
  statement {
    sid       = "PassSampleDataRoleToPodIdentity"
    actions   = ["iam:PassRole"]
    resources = [aws_iam_role.app_sample_data.arn]
    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["pods.eks.amazonaws.com"]
    }
  }

  statement {
    sid       = "GetSampleDataRole"
    actions   = ["iam:GetRole"]
    resources = [aws_iam_role.app_sample_data.arn]
  }

  # 권한 맞추기와 내려받기(DS-06)에서 Athena 샘플 테이블의 위치·열을 읽습니다.
  statement {
    sid     = "ReadSampleTables"
    actions = ["glue:GetTable"]
    resources = [
      "arn:aws:glue:${var.region}:${local.account_id}:catalog",
      aws_glue_catalog_database.sample_data.arn,
      "arn:aws:glue:${var.region}:${local.account_id}:table/${local.sample_data_glue_database}/*",
    ]
  }

  # 내려받기(DS-06): 샘플을 읽어 묶고, exports/에 올려 presigned URL을 만듭니다.
  statement {
    sid       = "ListSampleBucket"
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.sample_data.arn]
  }

  statement {
    sid       = "ReadSamples"
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.sample_data.arn}/*"]
  }

  statement {
    sid       = "WriteExports"
    actions   = ["s3:PutObject"]
    resources = ["${aws_s3_bucket.sample_data.arn}/exports/*"]
  }

  # 앱별 공간 업로드 한도: 앱 공간의 파일 버전을 세고, 샘플 업로드 차단 정책 하나의 내용(버전)만 바꿉니다.
  statement {
    sid       = "CountSampleVersions"
    actions   = ["s3:ListBucketVersions"]
    resources = [aws_s3_bucket.sample_data.arn]
  }

  statement {
    sid = "ManageSampleUploadBlockPolicy"
    actions = [
      "iam:GetPolicy",
      "iam:GetPolicyVersion",
      "iam:ListPolicyVersions",
      "iam:CreatePolicyVersion",
      "iam:DeletePolicyVersion",
    ]
    resources = [aws_iam_policy.app_sample_data_upload_block.arn]
  }
}

resource "aws_iam_role_policy" "platform_sample_data" {
  name   = "sample-data"
  role   = module.s3_pod_identity["guides"].iam_role_name
  policy = data.aws_iam_policy_document.platform_sample_data.json
}
