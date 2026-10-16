# VPC: 2개 AZ에 public / private / database 서브넷을 둡니다.
# - public  : ALB, NAT Gateway
# - private : EKS 워커 노드
# - database: RDS
# 비용을 줄이기 위해 NAT Gateway는 하나만 둡니다.

module "vpc" {
  source  = "terraform-aws-modules/vpc/aws"
  version = "~> 6.0"

  name = local.name
  cidr = var.vpc_cidr
  azs  = var.azs

  public_subnets   = [for i, _ in var.azs : cidrsubnet(var.vpc_cidr, 8, i)]
  private_subnets  = [for i, _ in var.azs : cidrsubnet(var.vpc_cidr, 4, i + 1)]
  database_subnets = [for i, _ in var.azs : cidrsubnet(var.vpc_cidr, 8, i + 100)]

  create_database_subnet_group = true

  enable_nat_gateway = true
  single_nat_gateway = true

  enable_dns_hostnames = true
  enable_dns_support   = true

  # AWS Load Balancer Controller가 ALB를 둘 서브넷을 찾는 태그입니다.
  # Internet-facing / Internal 중 무엇을 쓸지는 Ingress에서 정합니다.
  public_subnet_tags = {
    "kubernetes.io/role/elb" = 1
  }
  private_subnet_tags = {
    "kubernetes.io/role/internal-elb" = 1
  }
}

# S3 트래픽이 NAT Gateway를 거치지 않도록 Gateway Endpoint를 둡니다.
resource "aws_vpc_endpoint" "s3" {
  vpc_id            = module.vpc.vpc_id
  service_name      = "com.amazonaws.${var.region}.s3"
  vpc_endpoint_type = "Gateway"
  route_table_ids   = module.vpc.private_route_table_ids

  tags = {
    Name = "${local.name}-s3"
  }
}
