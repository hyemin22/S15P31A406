package kr.co.gscode.auth.appaccess.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration
import java.net.URI

@ConfigurationProperties("auth.app-access")
data class AppAccessProperties(
    val enabled: Boolean = false,
    val baseDomain: String = "gscode.co.kr",
    val authOrigin: String = "https://auth.gscode.co.kr",
    val serviceTokens: AppServiceTokenProperties = AppServiceTokenProperties(),
) {
    init {
        require(baseDomain.length <= 220)
        require(baseDomain.matches(Regex("[a-z0-9]+(?:[.-][a-z0-9]+)+")))
        val uri = URI(authOrigin)
        require(uri.scheme == "https" && uri.host != null && uri.port == -1)
        require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null && uri.rawPath.isNullOrEmpty())
        require(authOrigin == "https://" + uri.host)
        // 브라우저 세션은 꺼져 있어도 authHost를 쓰므로 형식은 늘 검사하고, 주소 일치는 앱 접근 인증을 켤 때만 요구합니다.
        require(!enabled || uri.host == "auth." + baseDomain)
    }

    val authHost: String get() = URI(authOrigin).host
}

@Configuration
@EnableConfigurationProperties(AppAccessProperties::class)
class AppAccessConfiguration

// data class의 자동 toString에 비밀값이 포함되지 않도록 일반 클래스로 둡니다.
class AppServiceTokenProperties(
    val healthCheck: String = "",
    val prometheus: String = "",
) {
    init {
        val format = Regex("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")
        require(healthCheck.isEmpty() || format.matches(healthCheck)) { "헬스체크 토큰은 공백·개행 없는 계측 JWT여야 합니다." }
        require(prometheus.isEmpty() || format.matches(prometheus)) { "Prometheus 토큰은 공백·개행 없는 계측 JWT여야 합니다." }
        require(healthCheck.isEmpty() || healthCheck != prometheus) { "호출자별 서비스 토큰은 달라야 합니다." }
    }
}
