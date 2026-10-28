# 운영 플랫폼 앱(인증·배포·운영)의 비밀값을 SSM Parameter Store(SecureString)에 둡니다(ADR 0023).
# External Secrets Operator가 Pod Identity로 읽어 Kubernetes Secret을 만들고, 앱은 그 Secret만 봅니다.
# - Standard 파라미터와 기본 KMS 키(aws/ssm)는 무료입니다. Secrets Manager(비밀값당 월 0.40 USD)는 쓰지 않습니다.
# - Terraform이 만드는 값은 임시(ephemeral) 값을 write-only 인자로 넘겨 state에 남기지 않습니다.
#   다시 만들려면 해당 *_version을 올려 apply합니다.
# - 사람이 넣는 값(외부 시스템이 발급한 토큰 등)은 자리만 만들고, 값은 `aws ssm put-parameter --overwrite`로 넣습니다.
#   Terraform은 그 값을 덮어쓰지 않습니다(ignore_changes).

locals {
  ssm_prefix = "/${local.name}/prod"
  # 사용자 앱 환경 변수(ENV-01~04)를 배포 플랫폼이 쓰는 경로입니다. <app_env_prefix>/<프로젝트 ID>/<이름>(ADR 0034).
  # 플랫폼 비밀값(ssm_prefix)과 경로를 아예 나눠, ssm_prefix 아래를 읽는 역할이 앱 값을 읽지 못하게 합니다.
  app_env_prefix = "/${local.name}-apps/prod"

  # 사람이 넣는 값. 키는 파라미터 경로(ssm_prefix 아래), 값은 설명입니다.
  manual_parameters = {
    "auth/oidc/dev/issuer-uri"         = "개발용 Entra 테넌트의 OIDC v2 Issuer URI(entra-dev)"
    "auth/oidc/dev/client-id"          = "개발용 Entra OIDC 앱의 Client ID"
    "auth/oidc/dev/client-secret"      = "개발용 Entra OIDC 앱의 Client Secret"
    "auth/oidc/corp/issuer-uri"        = "회사 Entra 테넌트의 OIDC v2 Issuer URI(entra-corp). 값을 넣은 뒤 차트 global.oidc.corp.enabled를 켬"
    "auth/oidc/corp/client-id"         = "회사 Entra OIDC 앱의 Client ID"
    "auth/oidc/corp/client-secret"     = "회사 Entra OIDC 앱의 Client Secret"
    "deployment/gitlab-token"          = "GitLab 토큰(api). gscode 그룹 저장소 생성·Fork와 배포 정의 저장소 커밋에 씀"
    "deployment/jenkins-base-url"      = "Jenkins 주소(http://<SSAFY EC2>:8090). 비밀은 아니지만 서버 주소를 Git에 두지 않으려고 여기에 둠"
    "deployment/jenkins-api-token"     = "Jenkins gscode-platform 계정의 API 토큰"
    "deployment/jenkins-webhook-token" = "Jenkins 웹훅 토큰(Ansible vault의 vault_jenkins_platform_webhook_token과 같은 값)"
    "deployment/argocd-token"          = "Argo CD gscode-platform 계정 토큰(읽기 전용)"
  }
}

# --- RDS 비밀번호 -------------------------------------------------------------
# 마스터 계정(gscode_admin)은 사람이 스키마 적용·사고 대응에만 씁니다. 앱은 gscode_app을 씁니다.
ephemeral "random_password" "rds_master" {
  length  = 32
  special = false
}

resource "aws_ssm_parameter" "rds_master_password" {
  name             = "${local.ssm_prefix}/rds/master-password"
  description      = "RDS 마스터 계정(gscode_admin) 비밀번호. 사람의 관리 작업에만 씀"
  type             = "SecureString"
  value_wo         = ephemeral.random_password.rds_master.result
  value_wo_version = 1
}

# 앱 전용 계정(gscode_app). 계정 자체는 DB 초기화 Job이 이 값으로 만듭니다(infra/helm/platform-apps).
ephemeral "random_password" "db_app" {
  length  = 32
  special = false
}

resource "aws_ssm_parameter" "db_app_password" {
  name             = "${local.ssm_prefix}/db/app-password"
  description      = "앱 전용 DB 계정(gscode_app) 비밀번호. 세 백엔드가 함께 씀"
  type             = "SecureString"
  value_wo         = ephemeral.random_password.db_app.result
  value_wo_version = 1
}

# --- 플랫폼 JWT 서명 키 ---------------------------------------------------------
# 인증 서버가 개인키로 서명하고, 배포·운영 백엔드는 공개키로 검증합니다.
ephemeral "tls_private_key" "jwt" {
  algorithm = "RSA"
  rsa_bits  = 2048
}

resource "aws_ssm_parameter" "jwt_private_key" {
  name             = "${local.ssm_prefix}/auth/jwt-private-key"
  description      = "플랫폼 JWT 서명 개인키(PEM, PKCS#8)"
  type             = "SecureString"
  value_wo         = ephemeral.tls_private_key.jwt.private_key_pem_pkcs8
  value_wo_version = 1
}

resource "aws_ssm_parameter" "jwt_public_key" {
  name             = "${local.ssm_prefix}/auth/jwt-public-key"
  description      = "플랫폼 JWT 검증 공개키(PEM)"
  type             = "SecureString"
  value_wo         = ephemeral.tls_private_key.jwt.public_key_pem
  value_wo_version = 1
}

# 앱 접근 인증·지표 수집용 서비스 토큰(헬스체크, Prometheus, 지표 수집 대상)은 인증 서버가 발급하는 계측 JWT라서
# Terraform이 만들 수 없습니다(ADR 0021). 모니터링을 붙일 때 인증 서버로 발급해 사람이 넣는 값으로 더합니다.

# --- 사람이 넣는 값 -------------------------------------------------------------
resource "aws_ssm_parameter" "manual" {
  for_each = local.manual_parameters

  name        = "${local.ssm_prefix}/${each.key}"
  description = each.value
  type        = "SecureString"
  value       = "CHANGE_ME"

  lifecycle {
    ignore_changes = [value]
  }
}

# --- External Secrets Operator ---------------------------------------------------
# 이 클러스터의 운영 비밀값 경로만 읽습니다. aws/ssm 키 복호화는 SSM을 거친 요청만 허용합니다.
# 사용자 앱 환경 변수(app_env_prefix)는 경로가 겹치지 않아 이 역할로 읽지 못하고, 앱용 역할(app_env_reader)을 맡아서만 읽습니다(ADR 0034).
module "external_secrets_pod_identity" {
  source  = "terraform-aws-modules/eks-pod-identity/aws"
  version = "~> 2.0"

  name = "${local.name}-external-secrets"

  attach_custom_policy      = true
  custom_policy_description = "Read ${local.ssm_prefix} parameters"
  policy_statements = [
    {
      sid       = "ReadParameters"
      actions   = ["ssm:GetParameter", "ssm:GetParameters", "ssm:GetParametersByPath"]
      resources = ["arn:aws:ssm:${var.region}:${local.account_id}:parameter${local.ssm_prefix}/*"]
    },
    {
      sid       = "DecryptViaSsm"
      actions   = ["kms:Decrypt"]
      resources = ["*"]
      condition = [{
        test     = "StringEquals"
        variable = "kms:ViaService"
        values   = ["ssm.${var.region}.amazonaws.com"]
      }]
    },
  ]

  associations = {
    this = {
      cluster_name    = module.eks.cluster_name
      namespace       = "external-secrets"
      service_account = "external-secrets"
    }
  }
}

# --- 사용자 앱 환경 변수(ADR 0034) ---------------------------------------------------
# 현업자가 포털·AI 도구로 등록한 앱 환경 변수는 배포 플랫폼이 app_env_prefix 아래에 씁니다(비밀정보 SecureString, aws/ssm 키).
# 앱 Namespace(app-<프로젝트 ID>)의 ExternalSecret은 ClusterSecretStore gscode-app-parameter-store(bootstrap.sh)로만 읽고,
# 그 저장소는 External Secrets 컨트롤러가 이 역할을 맡아(AssumeRole) app_env_prefix 아래만 읽습니다. 플랫폼 비밀값은 읽을 수 없습니다.
# 앱마다 경로를 나누는 것은 앱 차트가 Namespace의 프로젝트 ID로 경로를 만드는 데 기댑니다(앱 Namespace에서 ExternalSecret을 만들 수 있는 것은 Argo CD뿐).
data "aws_iam_policy_document" "app_env_reader_trust" {
  statement {
    sid = "ExternalSecretsController"
    # Pod Identity 세션 태그가 맡은 역할로 이어지므로 TagSession도 허용합니다.
    actions = ["sts:AssumeRole", "sts:TagSession"]
    principals {
      type        = "AWS"
      identifiers = [module.external_secrets_pod_identity.iam_role_arn]
    }
  }
}

resource "aws_iam_role" "app_env_reader" {
  name               = "${local.name}-app-env-reader"
  description        = "External Secrets reads user app env parameters under ${local.app_env_prefix}"
  assume_role_policy = data.aws_iam_policy_document.app_env_reader_trust.json
}

data "aws_iam_policy_document" "app_env_reader" {
  statement {
    sid       = "ReadAppEnvParameters"
    actions   = ["ssm:GetParameter", "ssm:GetParameters"]
    resources = ["arn:aws:ssm:${var.region}:${local.account_id}:parameter${local.app_env_prefix}/*"]
  }

  statement {
    sid       = "DecryptViaSsm"
    actions   = ["kms:Decrypt"]
    resources = ["*"]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["ssm.${var.region}.amazonaws.com"]
    }
  }
}

resource "aws_iam_role_policy" "app_env_reader" {
  name   = "app-env-read"
  role   = aws_iam_role.app_env_reader.id
  policy = data.aws_iam_policy_document.app_env_reader.json
}

# 배포 플랫폼(gscode-platform 서비스 계정, 가이드 버킷 역할)은 앱 환경 변수를 쓰고 지우며, 목록은 복호화하지 않고 읽습니다.
# kms:Decrypt를 주지 않으므로 플랫폼도 저장한 비밀정보 값을 다시 읽지 못합니다(쓰기 전용). 암호화는 SSM을 거친 요청만 허용합니다.
data "aws_iam_policy_document" "platform_app_env" {
  statement {
    sid = "WriteAppEnvParameters"
    actions = [
      "ssm:PutParameter",
      "ssm:DeleteParameter",
      "ssm:DeleteParameters",
      "ssm:GetParameter",
      "ssm:GetParametersByPath",
    ]
    resources = [
      "arn:aws:ssm:${var.region}:${local.account_id}:parameter${local.app_env_prefix}/*",
    ]
  }

  statement {
    sid       = "EncryptViaSsm"
    actions   = ["kms:Encrypt", "kms:GenerateDataKey"]
    resources = ["*"]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["ssm.${var.region}.amazonaws.com"]
    }
  }
}

resource "aws_iam_role_policy" "platform_app_env" {
  name   = "app-env-write"
  role   = module.s3_pod_identity["guides"].iam_role_name
  policy = data.aws_iam_policy_document.platform_app_env.json
}
