package kr.co.gscode.auth.token.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties("auth.jwt")
data class JwtProperties(
    val issuer: String,
    val audience: String,
    /** 액세스 토큰 수명. 배포·운영은 세션을 확인하지 않아 폐기된 세션의 토큰이 이 시간까지 통과하므로 짧게 둡니다(ADR 0006). */
    val timeToLive: Duration = Duration.ofMinutes(5),
    val publicKeyLocation: String = "",
    val privateKeyLocation: String = "",
) {
    init {
        require(issuer.isNotBlank()) { "JWT issuer가 필요합니다." }
        require(audience.isNotBlank()) { "JWT audience가 필요합니다." }
        require(timeToLive.seconds in 1..28_800) { "JWT 유효기간은 1초 이상 8시간 이하여야 합니다." }
    }
}
