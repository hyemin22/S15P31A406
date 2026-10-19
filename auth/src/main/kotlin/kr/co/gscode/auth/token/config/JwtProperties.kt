package kr.co.gscode.auth.token.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties("auth.jwt")
data class JwtProperties(
    val issuer: String,
    val audience: String,
    val timeToLive: Duration = Duration.ofMinutes(15),
    val publicKeyLocation: String = "",
    val privateKeyLocation: String = "",
) {
    init {
        require(issuer.isNotBlank()) { "JWT issuer가 필요합니다." }
        require(audience.isNotBlank()) { "JWT audience가 필요합니다." }
        require(timeToLive.seconds in 1..28_800) { "JWT 유효기간은 1초 이상 8시간 이하여야 합니다." }
    }
}
