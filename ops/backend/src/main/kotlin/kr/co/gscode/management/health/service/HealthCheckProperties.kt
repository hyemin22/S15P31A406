package kr.co.gscode.management.health.service

import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.domain.HealthCheckTarget
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 헬스체크 설정입니다(`gscode.health.*`, 기능 명세서 9.1.4).
 * 서비스 주소로 백엔드에 닿지 않으면(CloudFront 경로 분기, 인증 서버) 클러스터 내부 주소로 바꿉니다.
 *
 * @property devUrl 개발 환경 검사 주소. `{domain}`을 앱 도메인으로 바꿉니다.
 * @property prodUrl 운영 환경 검사 주소. `{domain}`을 앱 도메인으로 바꿉니다.
 */
@ConfigurationProperties("gscode.health")
data class HealthCheckProperties(
    val devUrl: String,
    val prodUrl: String,
) {
    /** 대상의 검사 주소를 만듭니다. */
    fun urlOf(target: HealthCheckTarget): String = (if (target.env == AppEnv.DEV) devUrl else prodUrl).replace("{domain}", target.domain)
}
