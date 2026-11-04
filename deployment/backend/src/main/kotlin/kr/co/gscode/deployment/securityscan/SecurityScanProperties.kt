package kr.co.gscode.deployment.securityscan

import org.springframework.boot.context.properties.ConfigurationProperties

/** 공개 요청 보안 검사(Trivy) 설정입니다([ADR 0047](docs/wiki/02-architecture/adr/0047-app-build-lint-trivy-and-publish-review-results.md) 결정 2). */
@ConfigurationProperties("gscode.security-scan")
data class SecurityScanProperties(
    /** 배포 플랫폼이 실행하는 Jenkins 보안 검사 Job(infra/jenkins)입니다. */
    val job: String = "gscode-security-scan",
) {
    init {
        require(job.matches(Regex("[A-Za-z0-9._-]+"))) { "보안 검사 Job 이름이 올바르지 않습니다: $job" }
    }
}
