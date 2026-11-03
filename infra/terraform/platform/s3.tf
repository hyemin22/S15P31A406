# 용도별 S3 버킷 두 개(ops, guides)와 시작 도우미 설치기 버킷(launcher, 아래)을 만듭니다.
# - ops   : 운영 관리. 배포 로그(logs/), 이전 DB 백업(backup/)·중단 백업(stopped/), 소스 아카이브(source/), 빌드 산출물(builds/)
# - guides: 배포 플랫폼. 개발 가이드라인 문서(guides/), 거버넌스 RAG 문서 원본(rag/), 개발 규칙(rules/, master 병합 때 CI가 올림. ADR 0040), 앱 썸네일(thumbnails/)
#   이전 규칙 묶음(current.json, policies/)은 쓰지 않으며 사람이 지웁니다(S15P31A406-437).
# 모든 버킷은 버전 관리, 서버 측 암호화, 퍼블릭 차단을 켭니다.

locals {
  s3_buckets = {
    ops = {
      # 로그는 90일 뒤 삭제합니다.
      # 이전 백업(backup/)은 만든 날부터 90일 뒤 삭제합니다. 중단 백업(stopped/)은 복구·최종 삭제 시 명시적으로 정리합니다(ADR 0039).
      # S3는 만료일을 태그 단 날이 아니라 만든 날부터 세므로 태그 규칙은 두지 않습니다.
      # 백업 사전 점검 객체(backup/.checks/)는 하루 뒤 지웁니다. 겹치는 규칙은 짧은 쪽이 적용됩니다.
      expire_prefixes = { "logs/" = 90, "backup/" = 90, "backup/.checks/" = 1 }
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

# 운영 관리(gscode-ops)의 「개발 규칙」 메뉴가 master CI가 올린 지금 규칙(가이드 버킷 rules/)을 조회합니다(ADR 0040, S15P31A406-437).
# 쓰기·삭제 권한은 없습니다(규칙은 CI 계정이 올림, platform-ci.tf). 서비스 계정 하나에는 Pod Identity 역할을 하나만 연결할 수 있어,
# 운영 관리가 이미 쓰는 운영 관리 버킷 역할에 권한을 더합니다.
# 목록 조회에는 s3:prefix 조건을 두지 않습니다. S3는 버킷 ListBucket 권한이 없으면 없는 객체에 404 대신 403을 주는데,
# GetObject를 판정할 때의 ListBucket 확인에는 s3:prefix 값이 없어 조건이 있으면 거절됩니다. 그러면 아직 올리지 않은
# rules/manifest.json을 '없음'으로 읽지 못해 개발 규칙 화면이 실패합니다(S15P31A406-279).
# 대신 가이드 버킷의 다른 객체 이름(guides/, rag/)이 운영 관리에 보이지만, 내용을 읽는 권한(GetObject)은 rules/ 뿐입니다.
data "aws_iam_policy_document" "ops_rules_management" {
  statement {
    sid       = "ListRules"
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.this["guides"].arn]
  }

  statement {
    sid       = "ReadDeployedRules"
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.this["guides"].arn}/rules/*"]
  }
}

# 배포 플랫폼(gscode-platform)이 앱 썸네일(S15P31A406-261)을 가이드 버킷의 thumbnails/ 아래에 둡니다. 올리기·읽기는 위 공통 권한으로 되고,
# 썸네일을 바꾸거나 지울 때와 프로젝트를 삭제할 때 이전 이미지를 지우는 권한만 thumbnails/ 아래로 더합니다.
# 버킷 버전 관리 때문에 지운 이미지는 이전 버전으로 30일 남았다가 수명 주기 정책이 지웁니다.
data "aws_iam_policy_document" "platform_thumbnails" {
  statement {
    sid       = "DeleteThumbnails"
    actions   = ["s3:DeleteObject", "s3:DeleteObjectVersion"]
    resources = ["${aws_s3_bucket.this["guides"].arn}/thumbnails/*"]
  }
  statement {
    sid       = "ListThumbnailVersions"
    actions   = ["s3:ListBucketVersions"]
    resources = [aws_s3_bucket.this["guides"].arn]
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

# ---------------------------------------------------------------------------
# 시작 도우미 설치기 전용 버킷 (ADR 0042, S15P31A406-412·450)
# master CI가 검증한 설치기 EXE를 launchers/production/<버전>/<원본 ZIP SHA-256>/에 올리고, 배포 플랫폼이 읽어 로그인 사용자에게 전달합니다.
# 이름은 CI 변수 LAUNCHER_S3_BUCKET과 Helm global.aws.launcherBucket(gscode-launcher)에 맞춥니다.
# 같은 경로는 다시 쓰지 않으므로(조건부 쓰기) 수명 주기 만료를 두지 않고, 이전 버전만 30일 뒤 지웁니다.
# ---------------------------------------------------------------------------

resource "aws_s3_bucket" "launcher" {
  bucket = "${local.name}-launcher"
}

resource "aws_s3_bucket_versioning" "launcher" {
  bucket = aws_s3_bucket.launcher.id

  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "launcher" {
  bucket = aws_s3_bucket.launcher.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_public_access_block" "launcher" {
  bucket = aws_s3_bucket.launcher.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_lifecycle_configuration" "launcher" {
  bucket = aws_s3_bucket.launcher.id

  rule {
    id     = "expire-noncurrent-versions"
    status = "Enabled"

    filter {}

    noncurrent_version_expiration {
      noncurrent_days = 30
    }
  }
}

# 배포 플랫폼(gscode-platform)이 자기 버전의 설치기를 읽습니다. 쓰기·삭제 권한은 없습니다(설치기는 CI가 올림, platform-ci.tf).
# 서비스 계정 하나에는 Pod Identity 역할을 하나만 연결할 수 있어, 배포 플랫폼이 이미 쓰는 가이드 버킷 역할에 권한을 더합니다.
data "aws_iam_policy_document" "platform_launcher_read" {
  statement {
    sid       = "ReadLauncherInstallers"
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.launcher.arn}/launchers/production/*"]
  }
}

resource "aws_iam_role_policy" "platform_launcher_read" {
  name   = "launcher-read"
  role   = module.s3_pod_identity["guides"].iam_role_name
  policy = data.aws_iam_policy_document.platform_launcher_read.json
}
