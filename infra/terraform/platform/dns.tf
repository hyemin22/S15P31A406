# gscode.co.kr 호스팅 영역과 와일드카드 인증서(*.gscode.co.kr).
# {프로젝트명}.gscode.co.kr, {프로젝트명}-dev.gscode.co.kr 모두 인증서 하나로 처리합니다.
#
# 도메인은 가비아에서 구매했으므로, 처음 apply 후 출력되는 route53_name_servers를
# 가비아 네임서버로 등록해야 인증서 검증이 끝납니다.

resource "aws_route53_zone" "main" {
  name = var.domain_name
}

resource "aws_acm_certificate" "wildcard" {
  domain_name               = "*.${var.domain_name}"
  subject_alternative_names = [var.domain_name]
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
