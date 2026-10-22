# Terraform 원격 상태(state)를 저장할 S3 버킷을 만듭니다.
# 계정마다 처음 한 번만 실행하며, 이 스택의 state는 로컬에 둡니다.

terraform {
  required_version = ">= 1.10"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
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

variable "region" {
  description = "AWS 리전 (오하이오)"
  type        = string
  default     = "us-east-2"
}

variable "owner" {
  description = "리소스 담당자 (Owner 태그)"
  type        = string
}

data "aws_caller_identity" "current" {}

resource "aws_s3_bucket" "tfstate" {
  bucket = "gscode-tfstate-${data.aws_caller_identity.current.account_id}"

  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_s3_bucket_versioning" "tfstate" {
  bucket = aws_s3_bucket.tfstate.id

  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "tfstate" {
  bucket = aws_s3_bucket.tfstate.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_public_access_block" "tfstate" {
  bucket = aws_s3_bucket.tfstate.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

output "state_bucket" {
  description = "platform 스택의 backend.hcl에 넣을 버킷 이름"
  value       = aws_s3_bucket.tfstate.bucket
}
