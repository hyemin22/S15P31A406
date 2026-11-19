variable "region" {
  description = "AWS 리전 (오하이오)"
  type        = string
  default     = "us-east-2"
}

variable "owner" {
  description = "리소스 담당자 (Owner 태그)"
  type        = string
}

variable "name" {
  description = "리소스 이름 접두사"
  type        = string
  default     = "gscode"
}

# ---------------------------------------------------------------------------
# 네트워크
# ---------------------------------------------------------------------------

variable "vpc_cidr" {
  description = "VPC CIDR"
  type        = string
  default     = "10.0.0.0/16"
}

variable "azs" {
  description = "사용할 가용 영역 (ALB 요구사항상 2개 이상)"
  type        = list(string)
  default     = ["us-east-2a", "us-east-2b"]
}

# ---------------------------------------------------------------------------
# EKS
# ---------------------------------------------------------------------------

variable "kubernetes_version" {
  description = "EKS Kubernetes 버전 (표준 지원 기간 안의 버전을 사용)"
  type        = string
  default     = "1.36"
}

variable "cluster_endpoint_public_access_cidrs" {
  description = "EKS API 엔드포인트에 접근할 수 있는 CIDR. 팀원 출구 IP로 좁힙니다. (배포는 클러스터 안의 Argo CD가 하므로 Jenkins는 필요 없습니다)"
  type        = list(string)
  # 기본값을 두지 않습니다. tfvars가 빠진 채 apply해도 EKS API가 인터넷 전체에 열리지 않게 합니다(S15P31A406-560, 보안 점검 V6-TOOLS-02).

  validation {
    condition = length(var.cluster_endpoint_public_access_cidrs) > 0 && alltrue([
      for cidr in var.cluster_endpoint_public_access_cidrs : can(cidrhost(cidr, 0)) && !endswith(cidr, "/0")
    ])
    error_message = "cluster_endpoint_public_access_cidrs에는 팀 출구 IP(예: 203.0.113.10/32)를 넣습니다. 비워 두거나 0.0.0.0/0처럼 전체를 여는 대역은 쓸 수 없습니다."
  }
}

variable "cluster_admin_principal_arns" {
  description = "클러스터 관리자 권한을 줄 IAM 사용자·역할 ARN (개발자용 계정)"
  type        = list(string)
  default     = []
}

variable "node_azs" {
  description = "워커 노드를 둘 가용 영역 (azs 중 일부). RDS·NAT가 있는 AZ에 모아 AZ 사이 전송 요금을 줄입니다"
  type        = list(string)
  default     = ["us-east-2a"]

  validation {
    condition     = length(var.node_azs) > 0 && alltrue([for az in var.node_azs : contains(var.azs, az)])
    error_message = "node_azs는 비어 있지 않아야 하고 azs에 있는 가용 영역이어야 합니다."
  }
}

variable "node_instance_type" {
  description = "워커 노드 인스턴스 타입 (ARM64)"
  type        = string
  default     = "t4g.medium"
}

# 노드 수는 Cluster Autoscaler가 min~max 안에서 정합니다(ADR 0022). desired는 노드 그룹을 처음 만들 때만 쓰이고,
# 그 뒤에는 EKS 모듈이 변경을 무시합니다(ignore_changes). min·max를 바꾸면 apply로 반영됩니다.
# 플랫폼 pod 요청은 평소 2대 안에 들도록 실사용에 맞췄고(S15P31A406-478), 최대 3은 자원이 모자라 플랫폼이 멈추지 않게 둔 여유분입니다(S15P31A406-480).
variable "platform_node_count" {
  description = "플랫폼 운영 영역 노드 수"
  type = object({
    min     = number
    desired = number
    max     = number
  })
  default = { min = 1, desired = 1, max = 3 }
}

variable "service_node_count" {
  description = "현업 서비스 영역 노드 수"
  type = object({
    min     = number
    desired = number
    max     = number
  })
  default = { min = 1, desired = 1, max = 3 }
}

# ---------------------------------------------------------------------------
# 챌린지 5,000명 측정 구성 (S15P31A406-603, 스트레스 테스트 계획 7.7·8.7)
# ---------------------------------------------------------------------------

# 측정하는 시간에만 true로 켜고 끝나면 false로 되돌립니다. 계속 두면 하루 약 2.7 USD가 늘어 월 신청 금액을 넘습니다.
# 켜면 platform 노드 그룹의 max와 RDS 등급만 아래 challenge_* 값으로 바뀌고, 나머지(min, service 그룹, 저장공간)는 그대로입니다.
# RDS 등급 변경은 단일 AZ라 켤 때와 끌 때 각각 몇 분씩 DB가 멈춥니다. 순서·공지·점검은 운영 문서(challenge-capacity-runbook.md)를 따릅니다.
variable "challenge_mode" {
  description = "챌린지 5,000명 측정 구성을 켤지. true면 platform 노드 max를 challenge_platform_node_max로, RDS를 challenge_db_instance_class로 바꿉니다."
  type        = bool
  default     = false
}

variable "challenge_platform_node_max" {
  description = "challenge_mode일 때 platform 노드 그룹 max (계획 7.7: 5)"
  type        = number
  default     = 5

  validation {
    condition     = var.challenge_platform_node_max >= 1 && var.challenge_platform_node_max <= 10
    error_message = "challenge_platform_node_max는 1~10 사이여야 합니다. 10대를 넘기려면 예산부터 다시 계산합니다."
  }
}

variable "challenge_db_instance_class" {
  description = "challenge_mode일 때 RDS 인스턴스 클래스 (계획 7.7: db.t4g.medium)"
  type        = string
  default     = "db.t4g.medium"
}

# ---------------------------------------------------------------------------
# RDS
# ---------------------------------------------------------------------------

variable "db_instance_class" {
  description = "RDS 인스턴스 클래스"
  type        = string
  default     = "db.t4g.small"
}

variable "db_allocated_storage" {
  description = "RDS 스토리지 크기(GB)"
  type        = number
  default     = 30
}

variable "db_name" {
  description = "플랫폼 기본 데이터베이스 이름"
  type        = string
  default     = "gscode"
}

variable "db_deletion_protection" {
  description = "RDS 삭제 보호. true면 삭제 시 최종 스냅샷도 남깁니다."
  type        = bool
  default     = true
}

variable "db_apply_immediately" {
  description = "RDS 변경(IAM 인증 켜기 등)을 다음 유지 관리 시간까지 미루지 않고 바로 적용할지. 파라미터 그룹 값은 이 값과 상관없이 재부팅해야 적용됩니다."
  type        = bool
  default     = false
}

variable "athena_monthly_budget_usd" {
  description = "사용자 앱 Athena 월 예산(USD). 80%면 alarm_emails로 알리고, 100%면 AWS Budgets가 gscode-app-data 역할에 거부 정책을 붙입니다(ADR 0043). alarm_emails가 하나 이상 있어야 합니다."
  type        = string
  default     = "5"
}

variable "alarm_emails" {
  description = "운영 경보(RDS 저장공간·연결 수)를 받을 이메일. SNS가 확인 메일을 보내고, 받은 사람이 확인해야 알림이 갑니다. 개인 주소라 terraform.tfvars에만 적습니다."
  type        = list(string)
  default     = []
}

# ---------------------------------------------------------------------------
# ECR
# ---------------------------------------------------------------------------

variable "ecr_repositories" {
  description = "플랫폼 이미지 저장소 이름. 사용자 앱 저장소는 프로젝트 등록 시 별도로 만듭니다."
  type        = list(string)
  default = [
    "gscode/auth",
    "gscode/deployment-backend",
    "gscode/deployment-frontend",
    "gscode/ops-backend",
    "gscode/ops-frontend",
  ]
}

variable "platform_ecr_keep_images" {
  description = "플랫폼 이미지 저장소마다 남길 최근 이미지 수. 운영 중인 이미지와 그 전 릴리스(롤백용)가 들어가야 합니다."
  type        = number
  default     = 10

  validation {
    condition     = var.platform_ecr_keep_images >= 3
    error_message = "운영 중인 이미지와 롤백할 이전 릴리스가 남도록 3 이상이어야 합니다."
  }
}

variable "app_ecr_prefix" {
  description = "사용자 앱 이미지 저장소 접두사. <prefix>/<앱 이름> 저장소가 Push 시 자동 생성됩니다."
  type        = string
  default     = "apps"
}

# ---------------------------------------------------------------------------
# S3
# ---------------------------------------------------------------------------

variable "s3_bucket_access" {
  description = "버킷(ops, guides)별로 조회·업로드·다운로드를 허용할 파드의 서비스 계정"
  type = map(list(object({
    namespace       = string
    service_account = string
  })))
  default = {
    # 운영 관리 파드 → 운영 관리 버킷
    ops = [{
      namespace       = "gscode"
      service_account = "gscode-ops"
    }]
    # 배포 플랫폼 파드 → 가이드라인 문서 버킷
    guides = [{
      namespace       = "gscode"
      service_account = "gscode-platform"
    }]
  }

  validation {
    condition     = alltrue([for k in keys(var.s3_bucket_access) : contains(["ops", "guides"], k)])
    error_message = "s3_bucket_access의 키는 ops 또는 guides여야 합니다."
  }
}

# ---------------------------------------------------------------------------
# DNS
# ---------------------------------------------------------------------------

variable "domain_name" {
  description = "서비스 도메인"
  type        = string
  default     = "gscode.co.kr"
}

variable "wait_for_certificate_validation" {
  description = "ACM 인증서 검증 완료까지 기다릴지 여부. 가비아에 네임서버를 위임한 뒤 true로 바꿉니다."
  type        = bool
  default     = false
}

variable "gateway_alb_dns_name" {
  description = "Gateway Ingress(infra/k8s/eks)로 생긴 ALB의 DNS 이름. 비우면 앱 주소 레코드를 만들지 않습니다."
  type        = string
  default     = ""
}
