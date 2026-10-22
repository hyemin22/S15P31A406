# SSAFY EC2의 Jenkins가 ECR에 이미지를 Push할 때 쓰는 서비스용 IAM 사용자.
# Jenkins는 다른 AWS 계정(SSAFY)에 있어 인스턴스 역할을 쓸 수 없으므로 IAM 사용자로 둡니다.
#
# - 권한은 ECR Push와 정적 앱 버킷 업로드뿐입니다. 클러스터 배포는 Argo CD가 하므로 Jenkins에 EKS 권한을 주지 않습니다.
# - 액세스 키는 state에 남지 않도록 Terraform으로 만들지 않습니다.
#   apply 후 콘솔이나 CLI로 발급해 Jenkins Credentials에만 저장합니다 (README 참고).

resource "aws_iam_user" "jenkins" {
  name = "${local.name}-jenkins"
}

data "aws_iam_policy_document" "jenkins_ecr_push" {
  statement {
    sid       = "GetAuthorizationToken"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }

  statement {
    sid = "PushImages"
    actions = [
      "ecr:BatchCheckLayerAvailability",
      "ecr:BatchGetImage",
      "ecr:GetDownloadUrlForLayer",
      "ecr:InitiateLayerUpload",
      "ecr:UploadLayerPart",
      "ecr:CompleteLayerUpload",
      "ecr:PutImage",
      "ecr:DescribeImages",
      "ecr:DescribeRepositories",
    ]
    resources = concat(
      [for r in aws_ecr_repository.this : r.arn],
      ["arn:aws:ecr:${var.region}:${local.account_id}:repository/${var.app_ecr_prefix}/*"],
    )
  }

  # 사용자 앱 저장소를 처음 Push할 때 자동 생성(create on push)하는 권한입니다.
  statement {
    sid       = "CreateAppRepositoriesOnPush"
    actions   = ["ecr:CreateRepository", "ecr:PutLifecyclePolicy"]
    resources = ["arn:aws:ecr:${var.region}:${local.account_id}:repository/${var.app_ecr_prefix}/*"]
  }

  # 정적 앱 빌드 결과를 올립니다(infra/jenkins/ci/push.sh). 이미 올린 digest 경로인지 확인하려고 읽기(HeadObject)와 목록도 허용합니다.
  # 지우기 권한은 주지 않습니다. 오래된 경로 정리는 폐기 자원 정리(S15P31A406-123)에서 다룹니다.
  statement {
    sid       = "UploadStaticAppFiles"
    actions   = ["s3:PutObject", "s3:GetObject", "s3:AbortMultipartUpload", "s3:ListMultipartUploadParts"]
    resources = ["${aws_s3_bucket.static.arn}/*"]
  }

  statement {
    sid       = "ListStaticAppFiles"
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.static.arn]
  }
}

resource "aws_iam_user_policy" "jenkins_ecr_push" {
  name   = "ecr-push"
  user   = aws_iam_user.jenkins.name
  policy = data.aws_iam_policy_document.jenkins_ecr_push.json
}
