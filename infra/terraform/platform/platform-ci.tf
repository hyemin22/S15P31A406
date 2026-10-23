# 플랫폼 저장소 GitLab CI(SSAFY EC2 Runner)가 master 병합 때 플랫폼 앱 이미지를 ECR에 올릴 때 쓰는 IAM 사용자(ADR 0023).
# Runner는 다른 AWS 계정(SSAFY)에 있어 IAM 사용자로 둡니다.
#
# - 권한은 플랫폼 이미지 저장소(gscode/*) Push뿐입니다. 사용자 앱 저장소(apps/*)와 클러스터 권한은 주지 않습니다.
#   운영 반영은 CI가 배포 정의 저장소에 태그를 커밋하고 Argo CD가 합니다.
# - 액세스 키는 state에 남지 않도록 Terraform으로 만들지 않습니다. 발급해 GitLab CI/CD 변수(보호·마스킹)에만 둡니다.

resource "aws_iam_user" "platform_ci" {
  name = "${local.name}-platform-ci"
}

data "aws_iam_policy_document" "platform_ci_ecr_push" {
  statement {
    sid       = "GetAuthorizationToken"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }

  statement {
    sid = "PushPlatformImages"
    actions = [
      "ecr:BatchCheckLayerAvailability",
      "ecr:BatchGetImage",
      "ecr:GetDownloadUrlForLayer",
      "ecr:InitiateLayerUpload",
      "ecr:UploadLayerPart",
      "ecr:CompleteLayerUpload",
      "ecr:PutImage",
      "ecr:DescribeImages",
    ]
    resources = [for r in aws_ecr_repository.this : r.arn]
  }
}

resource "aws_iam_user_policy" "platform_ci_ecr_push" {
  name   = "ecr-push-platform"
  user   = aws_iam_user.platform_ci.name
  policy = data.aws_iam_policy_document.platform_ci_ecr_push.json
}
