# EKS 클러스터와 Managed Node Group 두 개를 만듭니다.
# - platform: 인증 서버, 운영 관리, 배포 플랫폼 Web/API, Argo CD
# - service : 현업 사용자 앱
# 워크로드는 nodeSelector(gscode.kr/zone)로 영역을 고릅니다.

locals {
  node_group_defaults = {
    # t4g(Graviton)는 ARM64라 이미지를 ARM64 또는 멀티 아키텍처로 빌드해야 합니다.
    ami_type       = "AL2023_ARM_64_STANDARD"
    instance_types = [var.node_instance_type]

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
    vpc-cni = {
      before_compute = true
    }
    eks-pod-identity-agent = {
      before_compute = true
    }
    aws-ebs-csi-driver = {
      pod_identity_association = [{
        role_arn        = module.ebs_csi_pod_identity.iam_role_arn
        service_account = "ebs-csi-controller-sa"
      }]
    }
  }

  vpc_id     = module.vpc.vpc_id
  subnet_ids = module.vpc.private_subnets

  eks_managed_node_groups = {
    platform = merge(local.node_group_defaults, {
      min_size     = var.platform_node_count.min
      desired_size = var.platform_node_count.desired
      max_size     = var.platform_node_count.max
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

module "ebs_csi_pod_identity" {
  source  = "terraform-aws-modules/eks-pod-identity/aws"
  version = "~> 2.0"

  name = "${local.name}-ebs-csi"

  attach_aws_ebs_csi_policy = true
}

# AWS Load Balancer Controller 자체는 Helm으로 설치합니다 (infra/helm 예정).
# 여기서는 컨트롤러가 쓸 IAM 역할과 서비스 계정 연결만 만듭니다.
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
