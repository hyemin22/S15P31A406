terraform {
  required_version = ">= 1.10"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }

  # 버킷 이름은 backend.hcl로 넘깁니다 (backend.hcl.example 참고).
  # use_lockfile: S3 네이티브 잠금을 써서 DynamoDB 테이블이 필요 없습니다.
  backend "s3" {
    key          = "platform/terraform.tfstate"
    encrypt      = true
    use_lockfile = true
  }
}

provider "aws" {
  region = var.region

  default_tags {
    tags = {
      Project   = "GSCode"
      Owner     = var.owner
      ManagedBy = "terraform"
    }
  }
}
