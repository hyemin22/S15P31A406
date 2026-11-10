# 정적 앱 파일 버킷(ADR 0014, 0015).
# - Jenkins가 빌드 결과를 <앱 Job>/sha256-<digest>/ 아래에 올립니다. 경로가 digest마다 따로라 덮어쓰지 않습니다.
# - Nginx 정적 게이트웨이(infra/k8s/platform)가 S3 Gateway VPC 엔드포인트로만 읽습니다. 인터넷에서는 읽을 수 없습니다.
# - 사용자는 Envoy Gateway(인증) → 정적 게이트웨이를 거쳐서만 파일을 받습니다.

resource "aws_s3_bucket" "static" {
  bucket = "${local.name}-static-${local.account_id}"
}

resource "aws_s3_bucket_public_access_block" "static" {
  bucket = aws_s3_bucket.static.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_server_side_encryption_configuration" "static" {
  bucket = aws_s3_bucket.static.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

# 읽기는 VPC 엔드포인트를 거친 요청만 허용합니다. aws:SourceVpce로만 허용하는 정책은 공개 정책이 아니므로 퍼블릭 차단과 함께 쓸 수 있습니다.
# 남은 위험(S15P31A406-552, V4-EDGE-05): 정적 게이트웨이가 서명 없이 읽으므로 Principal이 *이고, 같은 VPC의 어느 pod든
# 경로(<앱 Job>/sha256-<digest>)를 알면 Envoy 인증 없이 읽을 수 있습니다. 정적 게이트웨이가 Pod Identity 역할로 SigV4 서명해 읽게
# 바꾼 뒤 이 문장의 Principal을 그 역할로 좁히는 것이 후속 과제입니다. NetworkPolicy는 S3로 나가는 요청을 막지 못합니다.
data "aws_iam_policy_document" "static_bucket" {
  statement {
    sid       = "ReadThroughVpcEndpoint"
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.static.arn}/*"]

    principals {
      type        = "*"
      identifiers = ["*"]
    }

    condition {
      test     = "StringEquals"
      variable = "aws:SourceVpce"
      values   = [aws_vpc_endpoint.s3.id]
    }
  }

  statement {
    sid       = "DenyInsecureTransport"
    effect    = "Deny"
    actions   = ["s3:*"]
    resources = [aws_s3_bucket.static.arn, "${aws_s3_bucket.static.arn}/*"]

    principals {
      type        = "*"
      identifiers = ["*"]
    }

    condition {
      test     = "Bool"
      variable = "aws:SecureTransport"
      values   = ["false"]
    }
  }
}

resource "aws_s3_bucket_policy" "static" {
  bucket = aws_s3_bucket.static.id
  policy = data.aws_iam_policy_document.static_bucket.json

  depends_on = [aws_s3_bucket_public_access_block.static]
}

# 프로젝트를 삭제하면 배포 플랫폼(gscode-platform)이 그 앱의 정적 파일(<앱 Job>/ 아래)을 지웁니다(ADR 0017).
# 서비스 계정 하나에는 Pod Identity 역할을 하나만 연결할 수 있어, 배포 플랫폼이 이미 쓰는 가이드 버킷 역할에 권한을 더합니다.
# 목록 조회와 삭제만 주고 업로드는 주지 않으므로, 이 버킷에 파일을 올리는 것은 여전히 Jenkins뿐입니다.
data "aws_iam_policy_document" "platform_static_cleanup" {
  statement {
    sid       = "ListStaticBucket"
    actions   = ["s3:ListBucket", "s3:ListBucketVersions"]
    resources = [aws_s3_bucket.static.arn]
  }

  statement {
    sid       = "DeleteStaticObjects"
    actions   = ["s3:DeleteObject", "s3:DeleteObjectVersion"]
    resources = ["${aws_s3_bucket.static.arn}/*"]
  }
}

resource "aws_iam_role_policy" "platform_static_cleanup" {
  name   = "static-cleanup"
  role   = module.s3_pod_identity["guides"].iam_role_name
  policy = data.aws_iam_policy_document.platform_static_cleanup.json
}
