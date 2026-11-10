package kr.co.gscode.auth.mcp

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI
import java.time.Duration

/**
 * AI 코딩 도구의 MCP 연결 설정입니다([ADR 0020](docs/wiki/02-architecture/adr/0020-mcp-oauth-browser-consent.md)).
 * 켜면 인증 서버가 OAuth 2.1 인가 서버(인가 코드 + PKCE)를 열고, 배포 플랫폼 MCP용 토큰을 발급합니다.
 */
@ConfigurationProperties("auth.mcp")
data class McpOAuthProperties(
    val enabled: Boolean = false,
    /** 토큰을 받을 MCP 서버 주소(RFC 8707 resource)입니다. 토큰의 `aud`가 되고, 배포 플랫폼만 이 대상을 받습니다. 예: `https://deploy.gscode.co.kr/mcp` */
    val resource: String = "",
    /** 배포 포털 주소입니다. 로그인(`/login`)과 동의 화면(`/oauth/consent`)이 여기에 있습니다. */
    val portalUrl: String = "",
    /** MCP 액세스 토큰 수명. 연결 해제 뒤에도 배포 플랫폼이 이 시간까지 받으므로 짧게 둡니다(ADR 0006). 15분을 넘길 수 없습니다. */
    val accessTokenTimeToLive: Duration = Duration.ofMinutes(5),
    /** 쓰지 않으면 연결이 끊기는 기간입니다. 리프레시 토큰 수명이며, 같은 기간 쓰지 않은 클라이언트 등록도 정리합니다. */
    val idleTimeToLive: Duration = Duration.ofDays(7),
) {
    init {
        if (enabled) {
            require(isHttpUrl(resource)) { "auth.mcp.resource는 http(s) 주소여야 합니다." }
            require(isHttpUrl(portalUrl)) { "auth.mcp.portal-url은 http(s) 주소여야 합니다." }
            require(!accessTokenTimeToLive.isNegative && accessTokenTimeToLive <= Duration.ofMinutes(15)) {
                "MCP 액세스 토큰은 15분을 넘을 수 없습니다."
            }
            require(idleTimeToLive >= Duration.ofHours(1) && idleTimeToLive <= Duration.ofDays(30)) {
                "auth.mcp.idle-time-to-live는 1시간~30일이어야 합니다."
            }
        }
    }

    val portalOrigin: String
        get() = URI.create(portalUrl).let { "${it.scheme}://${it.authority}" }

    val consentPageUrl: String
        get() = "$portalOrigin/oauth/consent"

    val loginPageUrl: String
        get() = "$portalOrigin/login"

    private fun isHttpUrl(value: String): Boolean =
        runCatching { URI.create(value) }
            .getOrNull()
            ?.let { (it.scheme == "https" || it.scheme == "http") && !it.host.isNullOrBlank() } == true

    companion object {
        /** MCP 연결에 주는 유일한 범위입니다. 배포 플랫폼의 현업자 API를 내 권한 안에서 부를 수 있습니다. */
        const val SCOPE = "mcp"
    }
}
