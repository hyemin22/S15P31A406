package kr.co.gscode.management.health.service

import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.domain.HealthCheckTarget
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 헬스체크 설정입니다(`gscode.health.*`, 기능 명세서 9.1.4).
 * 앱 주소는 앱 URL 인증(ADR 0016)이 로그인을 요구하므로, 헬스체크 토큰을 붙여 `/actuator/health`만 통과합니다(S15P31A406-173).
 *
 * @property devUrl 개발 환경 검사 주소. `{domain}`을 앱 도메인으로 바꿉니다.
 * @property prodUrl 운영 환경 검사 주소. `{domain}`을 앱 도메인으로 바꿉니다.
 * @property checkToken 앱 URL 인증이 헬스체크로 통과시키는 토큰(인증 서버가 발급한 계측 전용 JWT, 비밀값). 비우면 토큰 없이 부릅니다(로컬).
 */
@ConfigurationProperties("gscode.health")
data class HealthCheckProperties(
    val devUrl: String,
    val prodUrl: String,
    val checkToken: String = "",
) {
    /** 대상의 검사 주소를 만듭니다. */
    fun urlOf(target: HealthCheckTarget): String = (if (target.env == AppEnv.DEV) devUrl else prodUrl).replace("{domain}", target.domain)

    // 토큰이 로그·오류 메시지에 찍히지 않게 가립니다.
    override fun toString(): String = "HealthCheckProperties(devUrl=$devUrl, prodUrl=$prodUrl, checkToken=***)"
}
