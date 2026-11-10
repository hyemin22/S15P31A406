# 정적 앱 파일 버킷(ADR 0014, 0015).
# - Jenkins가 빌드 결과를 <앱 Job>/sha256-<digest>/ 아래에 올립니다. 경로가 digest마다 따로라 덮어쓰지 않습니다.
# - Nginx 정적 게이트웨이(infra/k8s/platform)가 S3 Gateway VPC 엔드포인트로만 읽습니다. 인터넷에서는 읽을 수 없습니다.
# - 읽는 것은 정적 게이트웨이 전용 역할뿐입니다. 게이트웨이의 서명 프록시 사이드카가 이 역할로 SigV4 서명합니다(ADR 0054, S15P31A406-561).
#   클러스터 안의 다른 pod가 서명 없이 VPC 엔드포인트로 다른 앱의 파일을 읽던 경로를 막습니다(보안 점검 V4-EDGE-05).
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

# 정적 게이트웨이(gscode-gateway Namespace의 static-gateway 서비스 계정) 전용 역할입니다. 정적 버킷의 파일 읽기(GetObject)만 줍니다.
# 목록 조회(ListBucket)가 없어 없는 파일은 404 대신 403이 오지만, 정적 게이트웨이는 403과 404를 똑같이 처리합니다.
# VPC 엔드포인트를 거친 요청만 허용해, 자격 증명이 밖으로 새도 인터넷에서는 쓸 수 없습니다.
module "static_gateway_pod_identity" {
  source  = "terraform-aws-modules/eks-pod-identity/aws"
  version = "~> 2.0"

  name = "${local.name}-static-gateway"

  attach_custom_policy      = true
  custom_policy_description = "Read objects in ${aws_s3_bucket.static.bucket} through the S3 VPC endpoint"
  policy_statements = [
    {
      sid       = "ReadStaticObjects"
      actions   = ["s3:GetObject"]
      resources = ["${aws_s3_bucket.static.arn}/*"]
      condition = [{
        test     = "StringEquals"
        variable = "aws:SourceVpce"
        values   = [aws_vpc_endpoint.s3.id]
      }]
    },
  ]

  associations = {
    this = {
      cluster_name    = module.eks.cluster_name
      namespace       = "gscode-gateway"
      service_account = "static-gateway"
    }
  }
}

# 읽기는 정적 게이트웨이 역할이 VPC 엔드포인트를 거쳐 보낸 요청만 허용합니다. 익명(Principal *) 읽기는 두지 않습니다.
# 운영 적용은 두 번으로 나눕니다(ADR 0054). 역할·연결을 먼저 만들고(-target=module.static_gateway_pod_identity), 정적 게이트웨이가
# 서명해 읽는 것을 확인한 뒤 이 정책을 적용합니다(-target=aws_s3_bucket_policy.static). 순서를 바꾸면 모든 정적 앱이 404가 됩니다.
data "aws_iam_policy_document" "static_bucket" {
  statement {
    sid       = "ReadByStaticGateway"
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.static.arn}/*"]

    principals {
      type        = "AWS"
      identifiers = [module.static_gateway_pod_identity.iam_role_arn]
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
