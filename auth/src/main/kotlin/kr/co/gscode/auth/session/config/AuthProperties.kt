package kr.co.gscode.auth.session.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI
import java.time.Duration

@ConfigurationProperties("auth.browser")
data class AuthProperties(
    val allowedOrigins: List<String> = emptyList(),
    val successUrl: String,
    val secureCookie: Boolean = true,
    val sessionTimeToLive: Duration = Duration.ofHours(8),
) {
    init {
        require(sessionTimeToLive.seconds in 1..28_800)
        allowedOrigins.forEach { origin ->
            val uri = URI(origin)
            require(
                uri.scheme in listOf("http", "https") &&
                    uri.host != null &&
                    uri.rawUserInfo == null &&
                    uri.rawQuery == null &&
                    uri.rawFragment == null &&
                    uri.rawPath.isNullOrEmpty() &&
                    '*' !in origin,
            ) { "정확한 origin만 허용합니다." }
            require(uri.scheme == "https" || (!secureCookie && uri.host in listOf("localhost", "127.0.0.1")))
        }
        val redirect = URI(successUrl)
        require(redirect.rawUserInfo == null && redirect.rawFragment == null && redirect.rawQuery == null)
        require("${redirect.scheme}://${redirect.rawAuthority}" in allowedOrigins) {
            "로그인 완료 주소는 허용된 프론트 출처에 속해야 합니다."
        }
    }
}
