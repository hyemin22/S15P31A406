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

output "rds_master_secret_arn" {
  description = "RDS 마스터 비밀번호가 저장된 Secrets Manager ARN"
  value       = aws_db_instance.main.master_user_secret[0].secret_arn
}

output "ecr_repository_urls" {
  value = { for k, r in aws_ecr_repository.this : k => r.repository_url }
}

output "artifacts_bucket" {
  value = aws_s3_bucket.artifacts.bucket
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
