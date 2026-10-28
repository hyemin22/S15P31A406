# 용도별 S3 버킷 두 개를 만듭니다.
# - ops   : 운영 관리. 배포 로그(logs/), 중지 전 앱 DB 백업(backup/), 소스 아카이브(source/), 빌드 산출물(builds/)
# - guides: 배포 플랫폼. 개발 가이드라인 문서(guides/), 거버넌스 RAG 문서 원본(rag/), 개발 규칙 묶음(current.json, policies/), 앱 썸네일(thumbnails/)
# 모든 버킷은 버전 관리, 서버 측 암호화, 퍼블릭 차단을 켭니다.

locals {
  s3_buckets = {
    ops = {
      # 로그는 90일 뒤 삭제합니다.
      # 앱 백업(backup/)은 만든 날부터 180일 뒤 삭제합니다. 중지 때 만들고 중지 90일 뒤(보관 30일 + 60일) 폐기하므로 폐기 뒤 90일 남습니다.
      # 정리 2단계(ADR 0033, 백업을 폐기 직전에 만듦)가 채택되면 90일로 줄입니다. S3는 만료일을 태그 단 날이 아니라 만든 날부터 세므로 태그 규칙은 두지 않습니다.
      # 백업 사전 점검 객체(backup/.checks/)는 운영 관리에 삭제 권한이 없어 하루 뒤 지웁니다. 겹치는 규칙은 짧은 쪽이 적용됩니다.
      expire_prefixes = { "logs/" = 90, "backup/" = 180, "backup/.checks/" = 1 }
    }
    guides = {
      expire_prefixes = {}
    }
  }
}

resource "aws_s3_bucket" "this" {
  for_each = local.s3_buckets

  bucket = "${local.name}-${each.key}-${local.account_id}"
}

resource "aws_s3_bucket_versioning" "this" {
  for_each = aws_s3_bucket.this

  bucket = each.value.id

  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "this" {
  for_each = aws_s3_bucket.this

  bucket = each.value.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_public_access_block" "this" {
  for_each = aws_s3_bucket.this

  bucket = each.value.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_lifecycle_configuration" "this" {
  for_each = aws_s3_bucket.this

  bucket = each.value.id

  dynamic "rule" {
    for_each = local.s3_buckets[each.key].expire_prefixes

    content {
      id     = "expire-${trimsuffix(rule.key, "/")}"
      status = "Enabled"

      filter {
        prefix = rule.key
      }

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

# ---------------------------------------------------------------------------
# 파드 접근 권한 (Pod Identity)
# 버킷마다 IAM 역할을 하나씩 두고, s3_bucket_access에 적은 서비스 계정에 연결합니다.
# 목록 조회, 업로드, 다운로드만 허용하고 삭제 권한은 주지 않습니다.
# 예외로 배포 플랫폼 역할(guides)에는 정적 앱 버킷의 삭제 권한(static.tf, ADR 0017)과 가이드 버킷 thumbnails/ 삭제 권한을 더합니다.
# 오래된 파일은 수명 주기 정책이 정리합니다.
# ---------------------------------------------------------------------------

module "s3_pod_identity" {
  source  = "terraform-aws-modules/eks-pod-identity/aws"
  version = "~> 2.0"

  for_each = aws_s3_bucket.this

  name = "${local.name}-s3-${each.key}"

  attach_custom_policy      = true
  custom_policy_description = "List, upload and download objects in ${each.value.bucket}"
  policy_statements = [
    {
      sid       = "ListBucket"
      actions   = ["s3:ListBucket", "s3:GetBucketLocation"]
      resources = [each.value.arn]
    },
    {
      sid = "ReadWriteObjects"
      actions = [
        "s3:GetObject",
        "s3:GetObjectVersion",
        "s3:PutObject",
        "s3:AbortMultipartUpload",
        "s3:ListMultipartUploadParts",
      ]
      resources = ["${each.value.arn}/*"]
    },
  ]

  associations = {
    for sa in lookup(var.s3_bucket_access, each.key, []) : "${sa.namespace}-${sa.service_account}" => {
      cluster_name    = module.eks.cluster_name
      namespace       = sa.namespace
      service_account = sa.service_account
    }
  }
}

# 운영 관리(gscode-ops)가 개발 규칙 묶음을 발행하고 현재 버전을 바꿉니다(ADR 0025). 규칙 묶음은 가이드 버킷의 current.json과 policies/ 아래에 있고,
# 배포 플랫폼(gscode-platform)은 같은 객체를 읽습니다. 서비스 계정 하나에는 Pod Identity 역할을 하나만 연결할 수 있어,
# 운영 관리가 이미 쓰는 운영 관리 버킷 역할에 권한을 더합니다. 지난 묶음 지우기(OPS-19)에 policies/ 아래 삭제 권한만 주고, current.json은 지울 수 없습니다.
# 목록 조회에는 s3:prefix 조건을 두지 않습니다. S3는 버킷 ListBucket 권한이 없으면 없는 객체에 404 대신 403을 주는데,
# GetObject를 판정할 때의 ListBucket 확인에는 s3:prefix 값이 없어 조건이 있으면 거절됩니다. 그러면 없을 수 있는 객체
# (지운 묶음의 policies/<버전>/manifest.json, 지우지 않은 묶음의 deleted.json)를 '없음'으로 읽지 못해 개발 규칙 화면이 실패합니다(S15P31A406-279).
# 대신 가이드 버킷의 다른 객체 이름(guides/, rag/)이 운영 관리에 보이지만, 내용을 읽는 권한(GetObject)은 여전히 current.json과 policies/ 뿐입니다.
data "aws_iam_policy_document" "ops_rules_management" {
  statement {
    sid       = "ListRuleVersions"
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.this["guides"].arn]
  }

  statement {
    sid     = "ReadWriteRuleBundles"
    actions = ["s3:GetObject", "s3:PutObject"]
    resources = [
      "${aws_s3_bucket.this["guides"].arn}/current.json",
      "${aws_s3_bucket.this["guides"].arn}/policies/*",
    ]
  }

  statement {
    sid       = "DeleteOldRuleBundles"
    actions   = ["s3:DeleteObject"]
    resources = ["${aws_s3_bucket.this["guides"].arn}/policies/*"]
  }
}

# 운영 관리(gscode-ops)가 폐기한 앱의 백업에 disposed=true 태그를 답니다(운영 관리 기능 명세 9.3.9). 기존 태그를 지키려고 읽기도 합니다.
# 백업 객체 삭제 권한은 주지 않습니다(수명 주기 정책이 지움).
data "aws_iam_policy_document" "ops_backup_tagging" {
  statement {
    sid       = "TagDisposedBackups"
    actions   = ["s3:GetObjectTagging", "s3:PutObjectTagging"]
    resources = ["${aws_s3_bucket.this["ops"].arn}/backup/*"]
  }
}

resource "aws_iam_role_policy" "ops_backup_tagging" {
  name   = "backup-tagging"
  role   = module.s3_pod_identity["ops"].iam_role_name
  policy = data.aws_iam_policy_document.ops_backup_tagging.json
}

# 배포 플랫폼(gscode-platform)이 앱 썸네일(S15P31A406-261)을 가이드 버킷의 thumbnails/ 아래에 둡니다. 올리기·읽기는 위 공통 권한으로 되고,
# 썸네일을 바꾸거나 지울 때와 프로젝트를 삭제할 때 이전 이미지를 지우는 권한만 thumbnails/ 아래로 더합니다.
# 버킷 버전 관리 때문에 지운 이미지는 이전 버전으로 30일 남았다가 수명 주기 정책이 지웁니다.
data "aws_iam_policy_document" "platform_thumbnails" {
  statement {
    sid       = "DeleteThumbnails"
    actions   = ["s3:DeleteObject"]
    resources = ["${aws_s3_bucket.this["guides"].arn}/thumbnails/*"]
  }
}

resource "aws_iam_role_policy" "platform_thumbnails" {
  name   = "thumbnails"
  role   = module.s3_pod_identity["guides"].iam_role_name
  policy = data.aws_iam_policy_document.platform_thumbnails.json
}

resource "aws_iam_role_policy" "ops_rules_management" {
  name   = "rules-management"
  role   = module.s3_pod_identity["ops"].iam_role_name
  policy = data.aws_iam_policy_document.ops_rules_management.json
}
