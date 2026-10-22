package kr.co.gscode.deployment.global.config

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 사용자 앱의 서비스 주소를 만듭니다. 기본 도메인은 `gscode.service.base-domain`입니다.
 * 운영은 ALB가 TLS를 끝내므로 `https`이고, 로컬 E2E는 Envoy Gateway가 80번 포트로 받으므로 `http`·`gscode.localhost`를 넣어 실제로 열리는 주소를 줍니다.
 */
@ConfigurationProperties("gscode.service")
data class ServiceAddressProperties(
    val baseDomain: String,
    val scheme: String = "https",
) {
    init {
        require(scheme == "https" || scheme == "http") { "gscode.service.scheme은 https 또는 http여야 합니다." }
    }

    /** 공개 배포 주소입니다. */
    fun serviceUrl(domain: String) = "$scheme://$domain.$baseDomain"

    /** 개발(확인용) 배포 주소입니다. */
    fun devServiceUrl(domain: String) = "$scheme://$domain.dev.$baseDomain"
}
