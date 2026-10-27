package kr.co.gscode.management.app.client

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 배포 플랫폼 내부 API 호출 설정입니다(`gscode.deployment.*`, 기능 명세서 9.4.4, S15P31A406-206).
 *
 * @property url 배포 플랫폼 백엔드 주소. 비우면 부르지 않습니다(로컬).
 * @property internalToken 운영 관리 내부 호출 토큰(인증 서버가 발급한 `OPS_DEPLOYMENT_INTERNAL` 용도 JWT, 비밀값). 비우면 부르지 않습니다.
 */
@ConfigurationProperties("gscode.deployment")
data class DeploymentInfoProperties(
    val url: String = "",
    val internalToken: String = "",
) {
    // 토큰이 로그·오류 메시지에 찍히지 않게 가립니다.
    override fun toString(): String = "DeploymentInfoProperties(url=$url, internalToken=***)"
}
