data "aws_caller_identity" "current" {}

locals {
  name       = var.name
  account_id = data.aws_caller_identity.current.account_id
}
