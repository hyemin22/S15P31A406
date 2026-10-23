# 운영 플랫폼 앱(인증·배포·운영)의 비밀값을 SSM Parameter Store(SecureString)에 둡니다(ADR 0023).
# External Secrets Operator가 Pod Identity로 읽어 Kubernetes Secret을 만들고, 앱은 그 Secret만 봅니다.
# - Standard 파라미터와 기본 KMS 키(aws/ssm)는 무료입니다. Secrets Manager(비밀값당 월 0.40 USD)는 쓰지 않습니다.
# - Terraform이 만드는 값은 임시(ephemeral) 값을 write-only 인자로 넘겨 state에 남기지 않습니다.
#   다시 만들려면 해당 *_version을 올려 apply합니다.
# - 사람이 넣는 값(외부 시스템이 발급한 토큰 등)은 자리만 만들고, 값은 `aws ssm put-parameter --overwrite`로 넣습니다.
#   Terraform은 그 값을 덮어쓰지 않습니다(ignore_changes).

locals {
  ssm_prefix = "/${local.name}/prod"

  # 사람이 넣는 값. 키는 파라미터 경로(ssm_prefix 아래), 값은 설명입니다.
  manual_parameters = {
    "auth/saml-metadata-location"      = "Azure 엔터프라이즈 앱의 SAML 메타데이터 URL"
    "auth/saml-entity-id"              = "SAML SP Entity ID(Azure에 등록한 식별자)"
    "deployment/gitlab-token"          = "GitLab 토큰(api). gscode 그룹 저장소 생성·Fork와 배포 정의 저장소 커밋에 씀"
    "deployment/jenkins-base-url"      = "Jenkins 주소(http://<SSAFY EC2>:8090). 비밀은 아니지만 서버 주소를 Git에 두지 않으려고 여기에 둠"
    "deployment/jenkins-api-token"     = "Jenkins gscode-platform 계정의 API 토큰"
    "deployment/jenkins-webhook-token" = "Jenkins 웹훅 토큰(Ansible vault의 vault_jenkins_platform_webhook_token과 같은 값)"
    "deployment/argocd-token"          = "Argo CD gscode-platform 계정 토큰(읽기 전용)"
  }

  # Terraform이 만드는 무작위 토큰. 앱끼리 같은 값을 써야 하는 것은 한 곳에 둡니다.
  generated_tokens = {
    # 운영 관리가 사용자 앱 헬스 체크를 부를 때 인증 서버(앱 접근 인증)가 통과시키는 토큰
    "shared/health-check-token" = 1
    # Prometheus가 사용자 앱 지표를 긁을 때 인증 서버가 통과시키는 토큰
    "shared/prometheus-token" = 1
    # Prometheus가 운영 관리의 수집 대상 API(/internal/v1/metrics/targets)를 부를 때 쓰는 토큰
    "ops/metrics-targets-token" = 1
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

# --- 무작위 토큰 ----------------------------------------------------------------
ephemeral "random_password" "token" {
  for_each = local.generated_tokens

  length  = 48
  special = false
}

resource "aws_ssm_parameter" "generated" {
  for_each = local.generated_tokens

  name             = "${local.ssm_prefix}/${each.key}"
  type             = "SecureString"
  value_wo         = ephemeral.random_password.token[each.key].result
  value_wo_version = each.value
}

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
