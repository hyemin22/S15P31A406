package kr.co.gscode.auth.appaccess.config

import kr.co.gscode.common.auth.ThumbnailCaptureJwt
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
        require(uri.scheme == "https" && uri.host != null)
        require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null && uri.rawPath.isNullOrEmpty())
        // 포트는 로컬의 호스트 인증 서버(https://localhost:8082)만 씁니다. 운영 인증 주소는 ALB 뒤라 포트가 없습니다.
        val local = uri.host == "localhost"
        require(authOrigin == "https://" + uri.host + (if (local && uri.port != -1) ":" + uri.port else ""))
        // 브라우저 세션은 꺼져 있어도 authHost를 쓰므로 형식은 늘 검사하고, 주소 일치는 앱 접근 인증을 켤 때만 요구합니다.
        // 로컬(기본 도메인이 .localhost)은 SAML ACS가 등록된 호스트 인증 서버를 그대로 중앙 인증 주소로 씁니다(S15P31A406-253).
        require(!enabled || uri.host == "auth." + baseDomain || (local && baseDomain.endsWith(".localhost")))
    }

    val authHost: String get() = URI(authOrigin).host

    /** 중앙 로그인 경로가 받는 Host 헤더입니다. 로컬은 포트를 포함합니다(localhost:8082). */
    val authAuthority: String get() = URI(authOrigin).rawAuthority
}

@Configuration
@EnableConfigurationProperties(AppAccessProperties::class)
class AppAccessConfiguration

// data class의 자동 toString에 비밀값이 포함되지 않도록 일반 클래스로 둡니다.
class AppServiceTokenProperties(
    val healthCheck: String = "",
    val prometheus: String = "",
    /** 썸네일 촬영 토큰(ADR 0029)의 HS256 비밀키입니다. 배포 플랫폼과 같은 값이며, 비우면 촬영 토큰을 모두 거절합니다. */
    val thumbnailCaptureKey: String = "",
) {
    init {
        val format = Regex("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")
        require(healthCheck.isEmpty() || format.matches(healthCheck)) { "헬스체크 토큰은 공백·개행 없는 계측 JWT여야 합니다." }
        require(prometheus.isEmpty() || format.matches(prometheus)) { "Prometheus 토큰은 공백·개행 없는 계측 JWT여야 합니다." }
        require(healthCheck.isEmpty() || healthCheck != prometheus) { "호출자별 서비스 토큰은 달라야 합니다." }
        if (thumbnailCaptureKey.isNotEmpty()) ThumbnailCaptureJwt.requireValidKey(thumbnailCaptureKey)
    }
}
