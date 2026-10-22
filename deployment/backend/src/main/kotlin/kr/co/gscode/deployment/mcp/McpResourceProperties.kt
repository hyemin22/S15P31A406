package kr.co.gscode.deployment.mcp

import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.security.web.util.UrlUtils
import org.springframework.web.util.UriComponentsBuilder
import java.net.URI

/**
 * MCP 자원 설정입니다([ADR 0020](docs/wiki/02-architecture/adr/0020-mcp-oauth-browser-consent.md)).
 * AI 도구는 401 응답의 보호 자원 메타데이터(RFC 9728)에서 인가 서버를 찾아 브라우저 동의로 연결 토큰을 받습니다.
 */
@ConfigurationProperties("gscode.mcp")
data class McpResourceProperties(
    /**
     * MCP 자원 주소(`<배포 플랫폼 주소>/mcp`)입니다. 연결 토큰의 대상(`aud`)이자 메타데이터의 `resource`입니다.
     * 앞단(ALB) 뒤에서는 요청 주소가 실제 주소와 다를 수 있으므로 운영은 꼭 넣습니다. 비우면 요청 주소로 만듭니다.
     */
    val resource: String = "",
    /** 한 연결(`sid`)이 1분에 부를 수 있는 `/mcp` 요청 수입니다. */
    val requestsPerMinute: Int = 30,
) {
    /** 이 자원의 보호 자원 메타데이터 주소입니다. 자원 경로를 `/.well-known/oauth-protected-resource` 뒤에 붙입니다(RFC 9728 3.1). */
    fun metadataUrl(request: HttpServletRequest): String {
        val resourceUrl =
            resource.ifBlank {
                UriComponentsBuilder
                    .fromUriString(UrlUtils.buildFullRequestUrl(request))
                    .replacePath(request.contextPath + MCP_PATH)
                    .replaceQuery(null)
                    .toUriString()
            }
        val uri = URI.create(resourceUrl)
        return UriComponentsBuilder
            .newInstance()
            .scheme(uri.scheme)
            .host(uri.host)
            .port(uri.port)
            .path(METADATA_PATH + uri.path)
            .toUriString()
    }

    companion object {
        const val MCP_PATH = "/mcp"
        const val METADATA_PATH = "/.well-known/oauth-protected-resource"

        /** 인증 서버가 MCP 연결 토큰에 주는 범위입니다. */
        const val SCOPE = "mcp"
    }
}
