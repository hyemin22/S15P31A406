package kr.co.gscode.deployment.global.config

import org.springframework.boot.context.properties.ConfigurationProperties

/** 사용자 앱의 서비스 주소를 만듭니다. 기본 도메인은 `gscode.service.base-domain`입니다. */
@ConfigurationProperties("gscode.service")
data class ServiceAddressProperties(
    val baseDomain: String,
) {
    /** 공개 배포 주소입니다. */
    fun serviceUrl(domain: String) = "https://$domain.$baseDomain"

    /** 개발(확인용) 배포 주소입니다. */
    fun devServiceUrl(domain: String) = "https://$domain-dev.$baseDomain"
}
