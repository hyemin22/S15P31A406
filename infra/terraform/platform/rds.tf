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

# 전용 파라미터 그룹입니다. 기본 그룹(default.postgres16)은 값을 바꿀 수 없어 따로 둡니다(ADR 0035 8·13·14절).
# - 새 그룹을 인스턴스에 붙이는 것은 바로 되지만, 그룹 안의 값은 붙인 뒤 사람이 한 번 재부팅해야 적용됩니다.
#   재부팅 뒤에 바꾸는 동적 파라미터는 바로 적용됩니다. 순서는 docs/wiki/03-conventions/aws-infra-setup.md 10-10.
# - shared_preload_libraries는 기본값(pg_stat_statements,pg_tle)에 pgaudit만 더합니다.
#   pgvector(vector)는 미리 읽을 필요가 없는 확장이라 여기와 상관없이 CREATE EXTENSION으로 씁니다(RAG 전용).
# - 앱 계정별 값(pgaudit.log, log_min_duration_statement, temp_file_limit, statement_timeout)은 DB 제공 계정이
#   ALTER ROLE … SET으로 겁니다. 여기 값은 역할에 아무것도 걸지 않았을 때의 기본값입니다.
resource "aws_db_parameter_group" "main" {
  name        = "${local.name}-postgres16"
  family      = "postgres16"
  description = "GSCode PostgreSQL 16: pgaudit, slow query log (ADR 0035)"

  # 정적 파라미터. 재부팅해야 적용됩니다.
  parameter {
    name         = "shared_preload_libraries"
    value        = "pg_stat_statements,pg_tle,pgaudit"
    apply_method = "pending-reboot"
  }

  # pgaudit: 전체는 남기지 않고(none) 앱 계정에만 역할별로 켭니다(관리 계정 ddl,write,role, 제한 계정 ddl,role).
  # 바인드 값은 개인정보가 들어갈 수 있어 남기지 않습니다. pgaudit.role은 객체 감사용 역할 이름이고, 역할은 사람이 SQL로 만듭니다.
  parameter {
    name  = "pgaudit.log"
    value = "none"
  }

  parameter {
    name  = "pgaudit.log_parameter"
    value = "0"
  }

  parameter {
    name  = "pgaudit.role"
    value = "rds_pgaudit"
  }

  # 바인드 값을 로그(느린 쿼리·오류)에 남기지 않습니다(ADR 0035 14절).
  parameter {
    name  = "log_parameter_max_length"
    value = "0"
  }

  parameter {
    name  = "log_parameter_max_length_on_error"
    value = "0"
  }

  # 역할에 걸지 못했을 때의 기본값(ADR 0035 미결 사항): 1초 넘는 문장을 남기고(ms), 세션의 임시 파일을 1GB로 막습니다(kB).
  # DB 제공 계정이 앱 계정에 더 좁은 값(느린 쿼리 1초, 임시 파일 256MB·512MB)을 겁니다.
  parameter {
    name  = "log_min_duration_statement"
    value = "1000"
  }

  parameter {
    name  = "temp_file_limit"
    value = "1048576"
  }
}

# RDS가 postgresql 로그를 내보낼 로그 그룹입니다. 먼저 만들어 두어야 보관 기간이 적용됩니다(없으면 RDS가 만료 없는 그룹을 만듦).
# 1년 보관은 감사 로그(#120)에서 정합니다.
resource "aws_cloudwatch_log_group" "rds_postgresql" {
  name              = "/aws/rds/instance/${local.name}/postgresql"
  retention_in_days = 30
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

  parameter_group_name = aws_db_parameter_group.main.name

  # 앱 pod는 비밀번호 없이 IAM 토큰으로 접속합니다(ADR 0035 3절). 켜도 재부팅은 없고, 비밀번호 계정(gscode_app 등)은 그대로 됩니다.
  # db_apply_immediately가 false면 다음 유지 관리 시간에 켜집니다.
  iam_database_authentication_enabled = true
  enabled_cloudwatch_logs_exports     = ["postgresql"]
  apply_immediately                   = var.db_apply_immediately

  db_subnet_group_name   = module.vpc.database_subnet_group_name
  vpc_security_group_ids = [aws_security_group.rds.id]
  publicly_accessible    = false
  multi_az               = false

  backup_retention_period    = 7
  auto_minor_version_upgrade = true
  deletion_protection        = var.db_deletion_protection

  skip_final_snapshot       = !var.db_deletion_protection
  final_snapshot_identifier = var.db_deletion_protection ? "${local.name}-final" : null

  # 저장공간 자동 확장(max_allocated_storage)은 켜지 않습니다. 늘린 공간은 줄일 수 없어, 경보를 본 사람이 판단해 늘립니다(ADR 0035 13절).

  depends_on = [aws_cloudwatch_log_group.rds_postgresql]

  lifecycle {
    precondition {
      condition     = module.vpc.database_internet_gateway_route_id == null && length(module.vpc.database_nat_gateway_route_ids) == 0
      error_message = "RDS가 있는 database 서브넷에 인터넷(IGW·NAT) 경로가 있으면 안 됩니다."
    }
  }
}
