# 앱 전용 DB(ADR 0035)의 AWS 쪽 권한과 경보입니다. 앱 DB는 운영 RDS(rds.tf)에 앱·버전마다 하나씩 두고,
# DB·역할은 배포 플랫폼이 DB 제공 계정(gscode_app_provisioner)으로 SQL로 만듭니다. Terraform은 DB 안을 만들지 않습니다.
#
# DB 사용자 이름과 IAM 권한이 이렇게 맞물립니다(앱 ID 12 예).
#   앱 Namespace app-12의 ServiceAccount prod-rw  →  Pod Identity 세션 태그 kubernetes-namespace=app-12, kubernetes-service-account=prod-rw
#   →  공용 역할이 dbuser:<RDS 리소스 ID>/app-12.prod-rw 에만 rds-db:connect  →  DB 역할 "app-12.prod-rw"(rds_iam)
# 앱마다 IAM 역할을 만들지 않고, 배포 플랫폼은 ServiceAccount마다 Pod Identity 연결만 만들고 지웁니다.

locals {
  # rds-db:connect 리소스 ARN 앞부분. 끝에 /<DB 사용자 이름>을 붙입니다. 인스턴스 이름이 아니라 리소스 ID(db-…)를 씁니다.
  rds_dbuser_arn_prefix = "arn:aws:rds-db:${var.region}:${local.account_id}:dbuser:${aws_db_instance.main.resource_id}"

  # 앱 차트가 앱 Namespace마다 만드는 ServiceAccount(= DB 역할 이름의 뒷부분, ADR 0035 2절).
  app_db_service_accounts = ["prod-rw", "prod-admin", "dev-rw", "dev-admin"]

  # 배포 플랫폼이 만드는 Pod Identity 연결에 붙이는 태그. 이 태그가 있는 연결만 지울 수 있습니다.
  app_db_association_tag = { key = "gscode:purpose", value = "app-db" }

  pod_identity_association_arn_prefix = "arn:aws:eks:${var.region}:${local.account_id}:podidentityassociation/${module.eks.cluster_name}"
}

# ---------------------------------------------------------------------------
# 공용 IAM 역할: 앱 pod → 자기 DB 사용자에만 접속
# ---------------------------------------------------------------------------

data "aws_iam_policy_document" "app_db_connect_trust" {
  statement {
    sid = "EksPodIdentity"
    # Pod Identity는 세션 태그(kubernetes-namespace 등)를 붙여 역할을 맡으므로 TagSession도 허용합니다.
    actions = ["sts:AssumeRole", "sts:TagSession"]
    principals {
      type        = "Service"
      identifiers = ["pods.eks.amazonaws.com"]
    }
    # 이 클러스터의 정해진 ServiceAccount에 연결됐을 때만 맡습니다. Namespace(app-*) 조건은 권한 정책(아래)에 둡니다.
    # 신뢰 정책에 짧은 와일드카드(app-*)를 두면 IAM Access Analyzer가 오류(WILDCARD_USAGE_TOO_PERMISSIVE)로 봅니다.
    condition {
      test     = "StringEquals"
      variable = "aws:RequestTag/eks-cluster-arn"
      values   = [module.eks.cluster_arn]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:RequestTag/kubernetes-service-account"
      values   = local.app_db_service_accounts
    }
  }
}

resource "aws_iam_role" "app_db_connect" {
  name               = "${local.name}-app-db-connect"
  description        = "User app pods connect to their own app DB user via RDS IAM auth (ADR 0035)"
  assume_role_policy = data.aws_iam_policy_document.app_db_connect_trust.json
}

data "aws_iam_policy_document" "app_db_connect" {
  statement {
    sid     = "ConnectAsOwnServiceAccount"
    actions = ["rds-db:connect"]
    # <Namespace>.<ServiceAccount>와 이름이 같은 DB 사용자에만 접속합니다. ${…}는 IAM 정책 변수라 $$로 씁니다.
    resources = [
      "${local.rds_dbuser_arn_prefix}/$${aws:PrincipalTag/kubernetes-namespace}.$${aws:PrincipalTag/kubernetes-service-account}",
    ]
    condition {
      test     = "StringLike"
      variable = "aws:PrincipalTag/kubernetes-namespace"
      values   = ["app-*"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:PrincipalTag/kubernetes-service-account"
      values   = local.app_db_service_accounts
    }
    condition {
      test     = "StringEquals"
      variable = "aws:PrincipalTag/eks-cluster-name"
      values   = [module.eks.cluster_name]
    }
  }
}

resource "aws_iam_role_policy" "app_db_connect" {
  name   = "rds-connect-own-user"
  role   = aws_iam_role.app_db_connect.id
  policy = data.aws_iam_policy_document.app_db_connect.json
}

# ---------------------------------------------------------------------------
# 배포 플랫폼(gscode-platform 서비스 계정, 가이드 버킷 역할)
# ---------------------------------------------------------------------------
# 서비스 계정 하나에는 Pod Identity 역할을 하나만 연결할 수 있어, 배포 플랫폼이 이미 쓰는 역할에 더합니다(secrets.tf의 app-env-write와 같음).
# 역할·정책을 만드는 권한은 주지 않습니다.
data "aws_iam_policy_document" "platform_app_db" {
  # Pod Identity 연결: 만들 때 목적 태그를 붙여야 하고, 그 태그가 있는 연결만 보고 지웁니다.
  # EKS는 연결의 Namespace를 조건 키로 주지 않습니다. 대신 넘길 수 있는 역할이 공용 역할뿐이고, 그 역할은 app-* Namespace에서만 권한이 생깁니다.
  statement {
    sid       = "CreateTaggedPodIdentityAssociation"
    actions   = ["eks:CreatePodIdentityAssociation"]
    resources = [module.eks.cluster_arn]
    condition {
      test     = "StringEquals"
      variable = "aws:RequestTag/${local.app_db_association_tag.key}"
      values   = [local.app_db_association_tag.value]
    }
    condition {
      test     = "ForAllValues:StringEquals"
      variable = "aws:TagKeys"
      values   = [local.app_db_association_tag.key]
    }
  }

  # 만들면서 태그를 붙이는 데 필요합니다. 붙일 수 있는 태그는 목적 태그 하나입니다.
  statement {
    sid       = "TagPodIdentityAssociationOnCreate"
    actions   = ["eks:TagResource"]
    resources = ["${local.pod_identity_association_arn_prefix}/*"]
    condition {
      test     = "StringEquals"
      variable = "aws:RequestTag/${local.app_db_association_tag.key}"
      values   = [local.app_db_association_tag.value]
    }
    condition {
      test     = "ForAllValues:StringEquals"
      variable = "aws:TagKeys"
      values   = [local.app_db_association_tag.key]
    }
  }

  statement {
    sid       = "ManageAppDbPodIdentityAssociations"
    actions   = ["eks:DescribePodIdentityAssociation", "eks:DeletePodIdentityAssociation"]
    resources = ["${local.pod_identity_association_arn_prefix}/*"]
    condition {
      test     = "StringEquals"
      variable = "aws:ResourceTag/${local.app_db_association_tag.key}"
      values   = [local.app_db_association_tag.value]
    }
  }

  statement {
    sid       = "ListPodIdentityAssociations"
    actions   = ["eks:ListPodIdentityAssociations"]
    resources = [module.eks.cluster_arn]
  }

  # Terraform이 만든 연결(External Secrets, Load Balancer Controller, 플랫폼 버킷 역할 등)에는 목적 태그를 붙여 지우는 길도 막습니다.
  statement {
    sid       = "ProtectTerraformAssociations"
    effect    = "Deny"
    actions   = ["eks:TagResource", "eks:DeletePodIdentityAssociation", "eks:UpdatePodIdentityAssociation"]
    resources = ["${local.pod_identity_association_arn_prefix}/*"]
    condition {
      test     = "StringEquals"
      variable = "aws:ResourceTag/ManagedBy"
      values   = ["terraform"]
    }
  }

  # 연결에 넘길 수 있는 역할은 공용 역할 하나이고, EKS Pod Identity에만 넘깁니다.
  statement {
    sid       = "PassAppDbRoleToPodIdentity"
    actions   = ["iam:PassRole"]
    resources = [aws_iam_role.app_db_connect.arn]
    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["pods.eks.amazonaws.com"]
    }
  }

  statement {
    sid       = "GetAppDbRole"
    actions   = ["iam:GetRole"]
    resources = [aws_iam_role.app_db_connect.arn]
  }

  # 앱 계정으로 직접 로그인합니다(DB 제공 뒤 권한 적용, 복제·백업, SQL 콘솔. SET ROLE은 쓰지 않음, ADR 0035 10절).
  # DB 제공 계정도 IAM 토큰으로만 로그인합니다. 만든 앱 역할에 rds_iam을 주려면 자기도 rds_iam을 WITH ADMIN OPTION으로 가져야 하고,
  # RDS는 rds_iam 구성원을 비밀번호로 로그인시키지 않기 때문입니다. 그래서 DB 제공 계정 비밀번호(Parameter Store)는 없습니다.
  statement {
    sid     = "ConnectAppDbUsers"
    actions = ["rds-db:connect"]
    resources = [
      "${local.rds_dbuser_arn_prefix}/app-*",
      "${local.rds_dbuser_arn_prefix}/gscode_app_provisioner",
    ]
  }

  # 새 앱 DB를 만들기 전 실제 남은 공간(FreeStorageSpace 최근 5분 최솟값)을 읽습니다(ADR 0035 13절). 리소스 단위 권한이 없는 API입니다.
  statement {
    sid       = "ReadRdsFreeStorage"
    actions   = ["cloudwatch:GetMetricStatistics"]
    resources = ["*"]
  }

  # 이전 공개 DB를 백업하고(공개 승인 전환) 롤백 때 복원합니다. 운영 관리 버킷의 backup/{프로젝트 ID}/db/ 아래만 쓰고 읽습니다.
  # 이전 버전 백업은 backup/ 90일 수명 주기로 정리합니다.
  statement {
    sid = "AppDbBackups"
    actions = [
      "s3:GetObject",
      "s3:PutObject",
      "s3:AbortMultipartUpload",
      "s3:ListMultipartUploadParts",
    ]
    resources = ["${aws_s3_bucket.this["ops"].arn}/backup/*/db/*"]
  }

  # 중단 백업(stopped/)은 운영 관리가 만들고, 배포 플랫폼은 DB 삭제 전 검증과 재시작 복원에서 읽기만 합니다(ADR 0039).
  statement {
    sid       = "ReadStoppedBackups"
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.this["ops"].arn}/stopped/*"]
  }

  # 최종 삭제(INT-10)는 앱의 backup/{프로젝트 ID}/·stopped/{프로젝트 ID}/ 아래 모든 버전을 지웁니다.
  statement {
    sid       = "ListAppBackups"
    actions   = ["s3:ListBucket", "s3:ListBucketVersions"]
    resources = [aws_s3_bucket.this["ops"].arn]
    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = ["backup/*", "stopped/*"]
    }
  }
  statement {
    sid       = "DeleteAppBackups"
    actions   = ["s3:DeleteObject", "s3:DeleteObjectVersion"]
    resources = ["${aws_s3_bucket.this["ops"].arn}/backup/*", "${aws_s3_bucket.this["ops"].arn}/stopped/*"]
  }
  # 앱 이미지에 보호 태그를 더합니다(BatchGetImage로 manifest를 읽어 PutImage로 태그만 더 붙임, 다시 빌드하지 않음).
  # - 공개 승인한 산출물의 release-{공개 요청 ID}(ADR 0014, S15P31A406-445). 같은 태그가 있는지도 BatchGetImage로 봅니다.
  # - 중단 이미지의 release-stopped-{digest}(ADR 0039).
  # release- 태그는 수명 주기 정책 1번 규칙이 지킵니다(ecr.tf). 최종 삭제(INT-10)는 앱 저장소를 지웁니다.
  statement {
    sid       = "ProtectAndDeleteAppImages"
    actions   = ["ecr:BatchGetImage", "ecr:PutImage", "ecr:DeleteRepository"]
    resources = ["arn:aws:ecr:${var.region}:${local.account_id}:repository/${var.app_ecr_prefix}/*"]
  }
  statement {
    sid       = "FindAppImageRepositories"
    actions   = ["ecr:DescribeRepositories"]
    resources = ["*"]
  }
}

resource "aws_iam_role_policy" "platform_app_db" {
  name   = "app-db"
  role   = module.s3_pod_identity["guides"].iam_role_name
  policy = data.aws_iam_policy_document.platform_app_db.json
}

# ---------------------------------------------------------------------------
# 운영 관리(gscode-ops 서비스 계정, 운영 관리 버킷 역할)
# ---------------------------------------------------------------------------
# 폐기 전 백업만 합니다: 공개 DB를 그 앱의 공개 관리 계정으로 pg_dump(ADR 0035 6·12절). 삭제는 배포 플랫폼 내부 API가 합니다.
data "aws_iam_policy_document" "ops_app_db_backup" {
  statement {
    sid       = "ConnectAppProdAdminForBackup"
    actions   = ["rds-db:connect"]
    resources = ["${local.rds_dbuser_arn_prefix}/app-*.prod-admin", "${local.rds_dbuser_arn_prefix}/app-*.dev-admin"]
  }
  statement {
    sid       = "ListStoppedBackupVersions"
    actions   = ["s3:ListBucketVersions"]
    resources = [aws_s3_bucket.this["ops"].arn]
  }
  statement {
    sid       = "DeleteRestoredStoppedBackups"
    actions   = ["s3:DeleteObject", "s3:DeleteObjectVersion"]
    resources = ["${aws_s3_bucket.this["ops"].arn}/stopped/*"]
  }
}

resource "aws_iam_role_policy" "ops_app_db_backup" {
  name   = "app-db-backup"
  role   = module.s3_pod_identity["ops"].iam_role_name
  policy = data.aws_iam_policy_document.ops_app_db_backup.json
}

# ---------------------------------------------------------------------------
# 경보: RDS 저장공간·연결 수 → SNS 이메일
# ---------------------------------------------------------------------------
# 표준 지표 경보 10개, SNS 이메일 월 1,000건까지 무료입니다. 받는 주소는 terraform.tfvars의 alarm_emails에만 적습니다.
# 주제는 암호화하지 않습니다. CloudWatch 경보는 AWS 관리 키(aws/sns)로 암호화한 주제에 보낼 수 없고, 경보 내용에 비밀값이 없습니다.
resource "aws_sns_topic" "ops_alerts" {
  name = "${local.name}-ops-alerts"
}

resource "aws_sns_topic_subscription" "ops_alerts_email" {
  for_each = toset(var.alarm_emails)

  topic_arn = aws_sns_topic.ops_alerts.arn
  protocol  = "email"
  endpoint  = each.value
}

locals {
  gib = 1024 * 1024 * 1024

  # 30GB 중 플랫폼 예약 10GB 아래로 내려가면 새 앱 DB도 만들지 않습니다(주의). 5GB 아래면 플랫폼까지 멈출 수 있습니다(위험).
  rds_free_storage_alarms = {
    warning  = { threshold = 10 * local.gib, description = "RDS 남은 공간이 플랫폼 예약(10GB) 아래입니다. 새 앱 DB를 만들지 않습니다. 공간을 정리하거나 할당을 늘릴지 판단하세요(ADR 0035 13절)." }
    critical = { threshold = 5 * local.gib, description = "RDS 남은 공간이 5GB 아래입니다. 플랫폼(로그인·배포)이 멈출 수 있습니다. 바로 정리하거나 할당 저장공간을 늘리세요(ADR 0035 13절)." }
  }
}

resource "aws_cloudwatch_metric_alarm" "rds_free_storage" {
  for_each = local.rds_free_storage_alarms

  alarm_name        = "${local.name}-rds-free-storage-${each.key}"
  alarm_description = each.value.description

  namespace   = "AWS/RDS"
  metric_name = "FreeStorageSpace"
  dimensions = {
    DBInstanceIdentifier = aws_db_instance.main.identifier
  }
  statistic           = "Minimum"
  period              = 300
  evaluation_periods  = 1
  comparison_operator = "LessThanThreshold"
  threshold           = each.value.threshold
  treat_missing_data  = "missing"

  alarm_actions = [aws_sns_topic.ops_alerts.arn]
  ok_actions    = [aws_sns_topic.ops_alerts.arn]
}

# max_connections는 db.t4g.small에서 약 190입니다. 150(80%)을 넘으면 알립니다(ADR 0035 7절).
resource "aws_cloudwatch_metric_alarm" "rds_connections" {
  alarm_name        = "${local.name}-rds-connections-high"
  alarm_description = "RDS 연결 수가 150(max_connections 약 190의 80%)을 넘었습니다. 앱 DB 연결 한도와 인스턴스 크기(db.t4g.medium)를 검토하세요(ADR 0035 7절)."

  namespace   = "AWS/RDS"
  metric_name = "DatabaseConnections"
  dimensions = {
    DBInstanceIdentifier = aws_db_instance.main.identifier
  }
  statistic           = "Maximum"
  period              = 300
  evaluation_periods  = 1
  comparison_operator = "GreaterThanThreshold"
  threshold           = 150
  treat_missing_data  = "missing"

  alarm_actions = [aws_sns_topic.ops_alerts.arn]
  ok_actions    = [aws_sns_topic.ops_alerts.arn]
}
