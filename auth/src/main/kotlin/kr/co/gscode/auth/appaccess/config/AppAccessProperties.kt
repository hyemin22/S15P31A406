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
) {
    init {
        require(baseDomain.length <= 220)
        require(baseDomain.matches(Regex("[a-z0-9]+(?:[.-][a-z0-9]+)+")))
        val uri = URI(authOrigin)
        require(uri.scheme == "https" && uri.host != null && uri.port == -1)
        require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null && uri.rawPath.isNullOrEmpty())
        require(authOrigin == "https://" + uri.host && uri.host == "auth." + baseDomain)
    }

    val authHost: String get() = URI(authOrigin).host
}

@Configuration
@EnableConfigurationProperties(AppAccessProperties::class)
class AppAccessConfiguration
