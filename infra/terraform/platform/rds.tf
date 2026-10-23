# 플랫폼 메타데이터(사용자·프로젝트·배포 설정·이력)를 저장하는 PostgreSQL 16.
# 마스터 비밀번호는 Terraform이 임시 값으로 만들어 write-only 인자로 넘기고 Parameter Store에 둡니다(secrets.tf).
# 코드와 state에 남지 않습니다. RDS가 관리하는 Secrets Manager 비밀번호(월 0.40 USD, 7일마다 자동 교체)는 쓰지 않습니다(ADR 0023).
# 앱은 마스터 계정이 아니라 앱 전용 계정(gscode_app)을 씁니다.
#
# 외부에서 직접 연결할 수 없도록 네 겹으로 막습니다.
# 1. publicly_accessible = false   : 퍼블릭 IP·퍼블릭 DNS를 받지 않습니다.
# 2. database 서브넷 라우팅 테이블 : IGW·NAT 경로가 없습니다 (network.tf).
# 3. database 서브넷 NACL          : private 서브넷의 5432만 허용합니다 (network.tf).
# 4. 보안 그룹                     : EKS 노드 보안 그룹에서 오는 5432만 허용하고,
#                                    egress 규칙을 두지 않아 RDS에서 밖으로 나가는 연결도 막습니다.
# 개발자가 DB를 봐야 할 때는 클러스터 안의 파드를 거칩니다 (README 「RDS 접속」 참고).

resource "aws_security_group" "rds" {
  name        = "${local.name}-rds"
  description = "PostgreSQL access from EKS nodes only"
  vpc_id      = module.vpc.vpc_id

  tags = {
    Name = "${local.name}-rds"
  }
}

resource "aws_vpc_security_group_ingress_rule" "rds_from_nodes" {
  security_group_id            = aws_security_group.rds.id
  referenced_security_group_id = module.eks.node_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
  description                  = "EKS worker nodes"
}

resource "aws_db_instance" "main" {
  identifier = local.name

  engine         = "postgres"
  engine_version = "16"
  instance_class = var.db_instance_class

  allocated_storage = var.db_allocated_storage
  storage_type      = "gp3"
  storage_encrypted = true

  db_name     = var.db_name
  username    = "gscode_admin"
  password_wo = ephemeral.random_password.rds_master.result
  # Parameter Store 값(aws_ssm_parameter.rds_master_password)과 함께 올려야 같은 값이 됩니다.
  password_wo_version = 1

  db_subnet_group_name   = module.vpc.database_subnet_group_name
  vpc_security_group_ids = [aws_security_group.rds.id]
  publicly_accessible    = false
  multi_az               = false

  backup_retention_period    = 7
  auto_minor_version_upgrade = true
  deletion_protection        = var.db_deletion_protection

  skip_final_snapshot       = !var.db_deletion_protection
  final_snapshot_identifier = var.db_deletion_protection ? "${local.name}-final" : null

  lifecycle {
    precondition {
      condition     = module.vpc.database_internet_gateway_route_id == null && length(module.vpc.database_nat_gateway_route_ids) == 0
      error_message = "RDS가 있는 database 서브넷에 인터넷(IGW·NAT) 경로가 있으면 안 됩니다."
    }
  }
}
