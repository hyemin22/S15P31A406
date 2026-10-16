# VPC: 2개 AZ에 public / private / database 서브넷을 둡니다.
# - public  : ALB, NAT Gateway
# - private : EKS 워커 노드
# - database: RDS
# 비용을 줄이기 위해 NAT Gateway는 하나만 둡니다.

locals {
  public_subnets   = [for i, _ in var.azs : cidrsubnet(var.vpc_cidr, 8, i)]
  private_subnets  = [for i, _ in var.azs : cidrsubnet(var.vpc_cidr, 4, i + 1)]
  database_subnets = [for i, _ in var.azs : cidrsubnet(var.vpc_cidr, 8, i + 100)]

  # database 서브넷 NACL: private 서브넷(EKS 노드)에서 오는 PostgreSQL 연결과
  # 그 응답만 허용합니다. NACL은 상태를 기억하지 않으므로 응답 포트를 따로 엽니다.
  # 규칙에 없는 트래픽은 NACL 기본 규칙(*)으로 모두 거부됩니다.
  database_inbound_acl_rules = [
    for i, cidr in local.private_subnets : {
      rule_number = 100 + i
      rule_action = "allow"
      protocol    = "tcp"
      from_port   = 5432
      to_port     = 5432
      cidr_block  = cidr
    }
  ]
  database_outbound_acl_rules = [
    for i, cidr in local.private_subnets : {
      rule_number = 100 + i
      rule_action = "allow"
      protocol    = "tcp"
      from_port   = 1024
      to_port     = 65535
      cidr_block  = cidr
    }
  ]
}

module "vpc" {
  source  = "terraform-aws-modules/vpc/aws"
  version = "~> 6.0"

  name = local.name
  cidr = var.vpc_cidr
  azs  = var.azs

  public_subnets   = local.public_subnets
  private_subnets  = local.private_subnets
  database_subnets = local.database_subnets

  create_database_subnet_group = true

  # database 서브넷은 인터넷 경로가 없는 전용 라우팅 테이블을 씁니다.
  # IGW·NAT 경로를 만들지 않으므로 VPC 밖과 직접 통신할 수 없습니다.
  create_database_subnet_route_table     = true
  create_database_internet_gateway_route = false
  create_database_nat_gateway_route      = false

  database_dedicated_network_acl = true
  database_inbound_acl_rules     = local.database_inbound_acl_rules
  database_outbound_acl_rules    = local.database_outbound_acl_rules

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
