# EKS 클러스터와 Managed Node Group 두 개를 만듭니다.
# - platform: 인증 서버, 운영 관리, 배포 플랫폼 Web/API, Argo CD
# - service : 현업 사용자 앱
# 워크로드는 nodeSelector(gscode.kr/zone)로 영역을 고릅니다.

locals {
  # 챌린지 측정 구성(variables.tf challenge_mode)일 때만 platform max를 올립니다. 평상시 max보다 작게 내려가지는 않습니다.
  platform_node_max = var.challenge_mode ? max(var.platform_node_count.max, var.challenge_platform_node_max) : var.platform_node_count.max

  node_group_defaults = {
    # t4g(Graviton)는 ARM64라 이미지를 ARM64 또는 멀티 아키텍처로 빌드해야 합니다.
    ami_type       = "AL2023_ARM_64_STANDARD"
    instance_types = [var.node_instance_type]

    # 노드는 node_azs의 사설 서브넷에만 둡니다(S15P31A406-545). RDS·NAT·Redis가 us-east-2a 하나에만 있어,
    # 노드가 다른 AZ에 있으면 요청마다 AZ 사이 전송 요금(보내고 받을 때 GB당 0.01 USD씩)이 붙습니다.
    # 제어 평면(아래 subnet_ids)은 EKS 요구사항대로 두 AZ를 그대로 씁니다.
    # 노드 그룹 서브넷은 제자리에서 못 바꿔 값이 바뀌면 노드 그룹이 새로 만들어집니다(새 그룹을 먼저 만들고 이전 그룹을 지움).
    subnet_ids = [for s in module.vpc.private_subnet_objects : s.id if contains(var.node_azs, s.availability_zone)]

    # vpc-cni prefix delegation(ADR 0022)에 맞춰 노드당 pod 수를 110(관리형 노드 그룹 상한)으로 둡니다.
    # 관리형 노드 그룹은 노드 그룹을 만들거나 시작 템플릿이 바뀔 때만 max pods를 다시 정하므로, 애드온 설정만 바꾸면
    # 새로 뜨는 노드도 17개 그대로였습니다. 이 값이 바뀌면 시작 템플릿 새 버전으로 노드가 차례로 교체됩니다.
    cloudinit_pre_nodeadm = [{
      content_type = "application/node.eks.aws"
      content      = <<-EOT
        ---
        apiVersion: node.eks.aws/v1alpha1
        kind: NodeConfig
        spec:
          kubelet:
            config:
              maxPods: 110
      EOT
    }]

    block_device_mappings = {
      xvda = {
        device_name = "/dev/xvda"
        ebs = {
          volume_size           = 50
          volume_type           = "gp3"
          encrypted             = true
          delete_on_termination = true
        }
      }
    }
  }
}

module "eks" {
  source  = "terraform-aws-modules/eks/aws"
  version = "~> 21.0"

  name               = local.name
  kubernetes_version = var.kubernetes_version

  endpoint_public_access       = true
  endpoint_public_access_cidrs = var.cluster_endpoint_public_access_cidrs

  # 제어 평면 로그(CloudWatch Logs)는 끕니다. 모듈 기본값(api·audit·authenticator, 90일)은 하루 약 1.5GB가 쌓여
  # 수집 요금만 월 20달러가 넘었습니다. 조사할 때만 잠시 켭니다: enabled_log_types에 필요한 종류(예: ["audit"])를 넣고
  # create_cloudwatch_log_group = true로 함께 바꿔야 보관 기간(7일)이 적용됩니다. 그렇지 않으면 EKS가 만료 없는 로그 그룹을 만듭니다.
  enabled_log_types                      = []
  create_cloudwatch_log_group            = false
  cloudwatch_log_group_retention_in_days = 7

  # Kubernetes API 데이터 암호화는 EKS 기본값(AWS 소유 키, 추가 비용 없음, 1.28 이상)을 씁니다.
  # 모듈 기본값은 고객 관리 KMS 키(월 1달러)를 따로 만드는데, 한 번 붙이면 클러스터를 다시 만들어야만 뗄 수 있습니다.
  create_kms_key    = false
  encryption_config = null

  enable_cluster_creator_admin_permissions = true

  access_entries = {
    for arn in var.cluster_admin_principal_arns : arn => {
      principal_arn = arn
      policy_associations = {
        admin = {
          policy_arn = "arn:aws:eks::aws:cluster-access-policy/AmazonEKSClusterAdminPolicy"
          access_scope = {
            type = "cluster"
          }
        }
      }
    }
  }

  addons = {
    coredns    = {}
    kube-proxy = {}
    # prefix delegation: 노드 ENI에 IP 하나가 아니라 /28 묶음을 붙여, t4g.medium 한 대가 받는 pod 수를 17개에서 110개로 늘립니다(ADR 0022).
    # 노드의 max pods는 관리형 노드 그룹이 노드를 만들 때 정하므로, 켠 뒤에 생긴 노드부터 적용됩니다.
    # enableNetworkPolicy: 노드의 네트워크 정책 에이전트(aws-node의 aws-eks-nodeagent)를 켜야 NetworkPolicy가 실제로 적용됩니다
    # (S15P31A406-552). 끄면 정적 게이트웨이·Argo CD 정책이 모두 무시됩니다. 기본(standard) 모드라 정책이 없는 pod는 그대로 열려 있고,
    # kubelet 상태 확인(노드 IP)은 정책과 상관없이 허용됩니다. 켜기 전에 확인한 정책별 영향은 infra/k8s/README.md에 있습니다.
    vpc-cni = {
      before_compute = true
      configuration_values = jsonencode({
        enableNetworkPolicy = "true"
        env = {
          ENABLE_PREFIX_DELEGATION = "true"
          WARM_PREFIX_TARGET       = "1"
        }
      })
    }
    eks-pod-identity-agent = {
      before_compute = true
    }
    # aws-ebs-csi-driver는 지웠습니다. 플랫폼과 앱 모두 PVC를 쓰지 않는데(데이터는 RDS·S3) 컨트롤러 2개와 노드마다 데몬셋이
    # 메모리 약 0.8Gi를 요청했습니다(S15P31A406-478). PVC가 필요해지면 애드온과 Pod Identity 역할을 다시 더합니다.
  }

  vpc_id     = module.vpc.vpc_id
  subnet_ids = module.vpc.private_subnets

  eks_managed_node_groups = {
    platform = merge(local.node_group_defaults, {
      min_size     = var.platform_node_count.min
      desired_size = var.platform_node_count.desired
      max_size     = local.platform_node_max
      labels = {
        "gscode.kr/zone" = "platform"
      }
    })

    service = merge(local.node_group_defaults, {
      min_size     = var.service_node_count.min
      desired_size = var.service_node_count.desired
      max_size     = var.service_node_count.max
      labels = {
        "gscode.kr/zone" = "service"
      }
    })
  }
}

# ---------------------------------------------------------------------------
# Pod Identity: 클러스터 애드온·컨트롤러용 IAM 역할
# ---------------------------------------------------------------------------

# AWS Load Balancer Controller 자체는 Helm으로 설치합니다 (infra/helm 예정).
# 여기서는 컨트롤러가 쓸 IAM 역할과 서비스 계정 연결만 만듭니다.
# Cluster Autoscaler(bootstrap.sh가 Helm으로 설치)가 노드 그룹의 Auto Scaling 그룹 크기를 바꿀 역할입니다(ADR 0022).
# 이 클러스터 태그가 붙은 Auto Scaling 그룹만 바꿀 수 있습니다.
module "cluster_autoscaler_pod_identity" {
  source  = "terraform-aws-modules/eks-pod-identity/aws"
  version = "~> 2.0"

  name = "${local.name}-cluster-autoscaler"

  attach_cluster_autoscaler_policy = true
  cluster_autoscaler_cluster_names = [module.eks.cluster_name]

  associations = {
    this = {
      cluster_name    = module.eks.cluster_name
      namespace       = "kube-system"
      service_account = "cluster-autoscaler"
    }
  }
}

module "aws_lb_controller_pod_identity" {
  source  = "terraform-aws-modules/eks-pod-identity/aws"
  version = "~> 2.0"

  name = "${local.name}-aws-lbc"

  attach_aws_lb_controller_policy = true

  associations = {
    this = {
      cluster_name    = module.eks.cluster_name
      namespace       = "kube-system"
      service_account = "aws-load-balancer-controller"
    }
  }
}
