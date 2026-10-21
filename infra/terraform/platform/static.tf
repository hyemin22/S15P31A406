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
