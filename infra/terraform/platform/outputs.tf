output "vpc_id" {
  value = module.vpc.vpc_id
}

output "cluster_name" {
  description = "aws eks update-kubeconfig --name <cluster_name> 으로 kubeconfig를 받습니다."
  value       = module.eks.cluster_name
}

output "cluster_endpoint" {
  value = module.eks.cluster_endpoint
}

output "rds_endpoint" {
  value = aws_db_instance.main.address
}

output "rds_master_password_parameter" {
  description = "RDS 마스터 비밀번호가 저장된 Parameter Store 이름(SecureString)"
  value       = aws_ssm_parameter.rds_master_password.name
}

output "ssm_prefix" {
  description = "운영 앱 비밀값 Parameter Store 경로(External Secrets가 읽음)"
  value       = local.ssm_prefix
}

output "app_env_prefix" {
  description = "사용자 앱 환경 변수 Parameter Store 경로. 플랫폼 비밀값(ssm_prefix)과 나눔(ADR 0034)"
  value       = local.app_env_prefix
}

output "ecr_repository_urls" {
  value = { for k, r in aws_ecr_repository.this : k => r.repository_url }
}

output "s3_buckets" {
  description = "용도별 S3 버킷 이름 (ops: 운영 관리, guides: 가이드라인 문서)"
  value       = { for k, b in aws_s3_bucket.this : k => b.bucket }
}

output "launcher_bucket" {
  description = "시작 도우미 설치기 버킷 이름 (CI 변수 LAUNCHER_S3_BUCKET, Helm global.aws.launcherBucket과 같아야 함)"
  value       = aws_s3_bucket.launcher.bucket
}

output "route53_name_servers" {
  description = "가비아에 등록할 네임서버"
  value       = aws_route53_zone.main.name_servers
}

output "acm_certificate_arn" {
  description = "ALB Ingress의 alb.ingress.kubernetes.io/certificate-arn 값"
  value       = aws_acm_certificate.wildcard.arn
}

output "aws_lb_controller_role_arn" {
  value = module.aws_lb_controller_pod_identity.iam_role_arn
}

output "app_env_reader_role_arn" {
  description = "앱 환경 변수 읽기 역할. bootstrap.sh가 ClusterSecretStore gscode-app-parameter-store의 role에 넣습니다(ADR 0034)."
  value       = aws_iam_role.app_env_reader.arn
}

output "s3_role_arns" {
  description = "버킷별 접근 IAM 역할 (Pod Identity로 서비스 계정에 연결됨)"
  value       = { for k, m in module.s3_pod_identity : k => m.iam_role_arn }
}

output "jenkins_iam_user" {
  description = "Jenkins ECR Push용 IAM 사용자. 액세스 키는 별도로 발급해 Jenkins Credentials에 저장합니다."
  value       = aws_iam_user.jenkins.name
}

output "ecr_registry" {
  description = "docker login 대상 레지스트리 주소"
  value       = "${local.account_id}.dkr.ecr.${var.region}.amazonaws.com"
}

output "static_bucket" {
  description = "정적 앱 파일 버킷. Jenkins의 STATIC_BUCKET과 정적 게이트웨이(infra/k8s/eks)에 넣습니다."
  value       = aws_s3_bucket.static.bucket
}

output "static_bucket_domain" {
  description = "정적 게이트웨이가 읽을 버킷 주소(가상 호스트 방식)"
  value       = aws_s3_bucket.static.bucket_regional_domain_name
}

output "static_gateway_role_arn" {
  description = "정적 게이트웨이(gscode-gateway/static-gateway)가 정적 버킷을 읽는 Pod Identity 역할(ADR 0054). 운영 적용 뒤 확인에 씁니다."
  value       = module.static_gateway_pod_identity.iam_role_arn
}

output "nat_public_ips" {
  description = "EKS 파드가 밖으로 나갈 때 쓰는 공인 IP. SSAFY EC2(ClickHouse·Prometheus·Loki) 보안 그룹에 허용합니다."
  value       = module.vpc.nat_public_ips
}

output "platform_ci_iam_user" {
  description = "플랫폼 저장소 GitLab CI의 ECR Push용 IAM 사용자. 액세스 키는 별도로 발급해 GitLab CI/CD 변수에 둡니다."
  value       = aws_iam_user.platform_ci.name
}

output "rds_resource_id" {
  description = "RDS 리소스 ID(db-…). rds-db:connect 리소스 ARN(dbuser:<리소스 ID>/<DB 사용자>)에 들어갑니다(ADR 0035)."
  value       = aws_db_instance.main.resource_id
}

output "app_db_connect_role_arn" {
  description = "앱 pod가 앱 DB에 IAM 인증으로 접속할 공용 역할. 배포 플랫폼이 Pod Identity 연결을 만들 때 넘깁니다(ADR 0035)."
  value       = aws_iam_role.app_db_connect.arn
}

output "ops_alerts_topic_arn" {
  description = "운영 경보(RDS 저장공간·연결 수)를 보내는 SNS 주제"
  value       = aws_sns_topic.ops_alerts.arn
}

output "data_lake_app_role_arn" {
  description = "앱 공개 pod가 Athena·오브젝트 스토리지를 쓰는 공용 역할. 배포 플랫폼이 앱의 Pod Identity 연결에 세션 정책과 함께 넘깁니다(ADR 0043)."
  value       = aws_iam_role.app_data.arn
}

output "data_lake_bucket" {
  description = "회사 데이터 버킷. Athena 테이블 데이터(tables/)와 오브젝트 스토리지 데이터 소스(files/)를 둡니다(ADR 0043)."
  value       = aws_s3_bucket.data_lake["data"].bucket
}

output "data_lake_results_bucket" {
  description = "사용자 앱 Athena 조회 결과 버킷. 앱마다 app-<앱 ID>/ 아래에 쓰고 7일 뒤 지웁니다(ADR 0043)."
  value       = aws_s3_bucket.data_lake["athena-results"].bucket
}

output "data_lake_upload_block_policy_arn" {
  description = "오브젝트 스토리지 업로드 차단 정책. 배포 플랫폼이 한도를 넘은 폴더의 업로드 거부로 내용을 바꿉니다(ADR 0043)."
  value       = aws_iam_policy.app_data_upload_block.arn
}

output "sample_data_app_role_arn" {
  description = "앱 확인용 pod(dev-rw)가 개발용 샘플 Athena·오브젝트 스토리지를 쓰는 공용 역할. 배포 플랫폼 SAMPLE_DATA_ROLE_ARN(ADR 0056)."
  value       = aws_iam_role.app_sample_data.arn
}

output "sample_data_upload_block_policy_arn" {
  description = "확인용 pod 앱별 공간 업로드 차단 정책. 배포 플랫폼이 한도를 넘은 앱 공간의 업로드 거부로 내용을 바꿉니다. SAMPLE_DATA_UPLOAD_BLOCK_POLICY_ARN(ADR 0056)."
  value       = aws_iam_policy.app_sample_data_upload_block.arn
}

output "sample_data_bucket" {
  description = "개발용 샘플 버킷. athena/·objects/는 관리자가 올리고, apps/는 확인용 pod, exports/는 배포 플랫폼이 씁니다. SAMPLE_DATA_BUCKET(ADR 0056)."
  value       = aws_s3_bucket.sample_data.bucket
}

output "capacity_profile" {
  description = "지금 Terraform 값의 용량 구성(챌린지 측정 구성 여부, platform 노드 max, RDS 등급). 켜고 끈 뒤 점검에 씁니다(S15P31A406-603)."
  value = {
    challenge_mode    = var.challenge_mode
    platform_node_max = local.platform_node_max
    db_instance_class = aws_db_instance.main.instance_class
  }
}
