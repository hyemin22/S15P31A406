# EKS 클러스터와 Managed Node Group 두 개를 만듭니다.
# - platform: 인증 서버, 운영 관리, 배포 플랫폼 Web/API, Argo CD
# - service : 현업 사용자 앱
# 워크로드는 nodeSelector(gscode.kr/zone)로 영역을 고릅니다.

locals {
  node_group_defaults = {
    # t4g(Graviton)는 ARM64라 이미지를 ARM64 또는 멀티 아키텍처로 빌드해야 합니다.
    ami_type       = "AL2023_ARM_64_STANDARD"
    instance_types = [var.node_instance_type]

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
    vpc-cni = {
      before_compute = true
      configuration_values = jsonencode({
        env = {
          ENABLE_PREFIX_DELEGATION = "true"
          WARM_PREFIX_TARGET       = "1"
        }
      })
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
