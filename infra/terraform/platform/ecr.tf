# ECR 이미지 저장소.
# 승인된 아티팩트를 다시 빌드하지 않고 배포하므로 같은 태그를 덮어쓰지 못하게 IMMUTABLE로 둡니다.
# - 플랫폼 이미지: var.ecr_repositories (gscode/frontend, gscode/backend …)
# - 사용자 앱 이미지: <app_ecr_prefix>/<앱 이름>. Jenkins가 처음 Push할 때 아래 템플릿 설정으로 자동 생성됩니다.

locals {
  # 규칙은 우선순위가 높은(숫자가 작은) 것부터 적용되고, 한 규칙에 걸린 이미지는 뒤 규칙이 지우지 않습니다.

  # 사용자 앱 저장소 정책. 승인한 산출물에 release- 태그를 붙이면(ADR 0014) 1번 규칙에 걸리므로,
  # 개발 배포가 30번을 넘어도 운영 중인 이미지와 롤백할 버전이 지워지지 않습니다.
  app_ecr_lifecycle_policy = jsonencode({
    rules = [
      {
        rulePriority = 1
        description  = "Keep approved release images"
        selection = {
          tagStatus     = "tagged"
          tagPrefixList = ["release-"]
          countType     = "imageCountMoreThan"
          countNumber   = 1000
        }
        action = { type = "expire" }
      },
      {
        rulePriority = 2
        description  = "Expire untagged images after 7 days"
        selection = {
          tagStatus   = "untagged"
          countType   = "sinceImagePushed"
          countUnit   = "days"
          countNumber = 7
        }
        action = { type = "expire" }
      },
      {
        rulePriority = 3
        description  = "Keep the latest 30 images"
        selection = {
          tagStatus   = "any"
          countType   = "imageCountMoreThan"
          countNumber = 30
        }
        action = { type = "expire" }
      },
    ]
  })

  # 플랫폼 저장소 정책(S15P31A406-519). 플랫폼 이미지는 master 파이프라인이 바뀐 앱만 커밋 태그로 올리고,
  # 운영은 저장소마다 가장 최근 이미지를 씁니다. 그래서 최근 N개만 남겨도 운영 중인 이미지와 그 전 릴리스들이 남습니다.
  # 롤백은 배포 정의 저장소 platform/values.yaml의 태그를 이 N개 안의 태그로 되돌립니다. release- 태그는 쓰지 않습니다.
  # 앱 마이그레이션 Job(PreSync 훅)의 크기 확인 이미지도 이 저장소를 쓰지만, 다시 만들 때는 그때 배포된 태그로 만들어지므로 예전 태그가 필요 없습니다.
  platform_ecr_lifecycle_policy = jsonencode({
    rules = [
      {
        rulePriority = 1
        description  = "Expire untagged images after 7 days"
        selection = {
          tagStatus   = "untagged"
          countType   = "sinceImagePushed"
          countUnit   = "days"
          countNumber = 7
        }
        action = { type = "expire" }
      },
      {
        rulePriority = 2
        description  = "Keep the latest ${var.platform_ecr_keep_images} images"
        selection = {
          tagStatus   = "any"
          countType   = "imageCountMoreThan"
          countNumber = var.platform_ecr_keep_images
        }
        action = { type = "expire" }
      },
    ]
  })
}

resource "aws_ecr_repository" "this" {
  for_each = toset(var.ecr_repositories)

  name                 = each.value
  image_tag_mutability = "IMMUTABLE"

  image_scanning_configuration {
    scan_on_push = true
  }

  encryption_configuration {
    encryption_type = "AES256"
  }
}

resource "aws_ecr_lifecycle_policy" "this" {
  for_each = aws_ecr_repository.this

  repository = each.value.name
  policy     = local.platform_ecr_lifecycle_policy
}

# 사용자 앱 저장소는 Push 시 자동 생성(create on push)되며, 위 앱 저장소 정책을 받습니다.
# Push 시 스캔은 리전 단위 스캔 설정(aws_ecr_registry_scanning_configuration)으로 적용합니다.
resource "aws_ecr_repository_creation_template" "apps" {
  prefix               = var.app_ecr_prefix
  description          = "GSCode user app images"
  applied_for          = ["CREATE_ON_PUSH"]
  image_tag_mutability = "IMMUTABLE"
  lifecycle_policy     = local.app_ecr_lifecycle_policy

  encryption_configuration {
    encryption_type = "AES256"
  }
}

resource "aws_ecr_registry_scanning_configuration" "this" {
  scan_type = "BASIC"

  rule {
    scan_frequency = "SCAN_ON_PUSH"

    repository_filter {
      filter      = "*"
      filter_type = "WILDCARD"
    }
  }
}
