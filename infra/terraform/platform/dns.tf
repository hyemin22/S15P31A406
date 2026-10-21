# gscode.co.kr 호스팅 영역과 공개·개발 주소용 ACM 인증서.
# *.gscode.co.kr은 중첩된 개발 주소를 포함하지 않으므로 *.dev.gscode.co.kr을 SAN에 추가합니다.
#
# 도메인은 가비아에서 구매했으므로, 처음 apply 후 출력되는 route53_name_servers를
# 가비아 네임서버로 등록해야 인증서 검증이 끝납니다.

resource "aws_route53_zone" "main" {
  name = var.domain_name
}

resource "aws_acm_certificate" "wildcard" {
  domain_name               = "*.${var.domain_name}"
  subject_alternative_names = [var.domain_name, "*.dev.${var.domain_name}"]
  validation_method         = "DNS"

  lifecycle {
    create_before_destroy = true
  }
}

resource "aws_route53_record" "acm_validation" {
  for_each = {
    for dvo in aws_acm_certificate.wildcard.domain_validation_options : dvo.domain_name => {
      name   = dvo.resource_record_name
      type   = dvo.resource_record_type
      record = dvo.resource_record_value
    }
  }

  zone_id         = aws_route53_zone.main.zone_id
  name            = each.value.name
  type            = each.value.type
  records         = [each.value.record]
  ttl             = 300
  allow_overwrite = true
}

resource "aws_acm_certificate_validation" "wildcard" {
  count = var.wait_for_certificate_validation ? 1 : 0

  certificate_arn         = aws_acm_certificate.wildcard.arn
  validation_record_fqdns = [for r in aws_route53_record.acm_validation : r.fqdn]
}

# 모든 앱·플랫폼 주소(*.gscode.co.kr, *.dev.gscode.co.kr, gscode.co.kr)를 Gateway의 ALB로 보냅니다(ADR 0015).
# ALB는 Terraform이 아니라 AWS Load Balancer Controller가 Ingress(infra/k8s/eks)를 보고 만듭니다.
# 그래서 처음에는 비워 두고, ALB가 생긴 뒤 gateway_alb_dns_name에 그 주소를 넣고 다시 apply합니다.
data "aws_lb_hosted_zone_id" "alb" {
  load_balancer_type = "application"
}

resource "aws_route53_record" "gateway" {
  for_each = var.gateway_alb_dns_name == "" ? toset([]) : toset(["*.${var.domain_name}", "*.dev.${var.domain_name}", var.domain_name])

  zone_id = aws_route53_zone.main.zone_id
  name    = each.value
  type    = "A"

  alias {
    name                   = var.gateway_alb_dns_name
    zone_id                = data.aws_lb_hosted_zone_id.alb.id
    evaluate_target_health = true
  }
}
