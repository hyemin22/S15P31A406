package kr.co.gscode.management.service.service

import kr.co.gscode.management.health.domain.AppEnv
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 앱 주소 설정입니다(`gscode.service.*`, 기능 명세서 0.4). 앱 상세(OPS-10)의 환경별 주소를 만듭니다.
 *
 * @property baseDomain 기본 도메인. 개발 주소는 `{domain}.dev.{baseDomain}`, 공개 주소는 `{domain}.{baseDomain}`입니다.
 */
@ConfigurationProperties("gscode.service")
data class ServiceUrlProperties(
    val baseDomain: String = "gscode.co.kr",
) {
    /** 앱 도메인과 환경으로 전체 주소를 만듭니다. */
    fun urlOf(
        domain: String,
        env: AppEnv,
    ): String = if (env == AppEnv.DEV) "https://$domain.dev.$baseDomain" else "https://$domain.$baseDomain"
}
