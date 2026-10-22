package kr.co.gscode.auth.mcp

import kr.co.gscode.auth.session.repository.AuthRepository
import kr.co.gscode.common.auth.PlatformClaims
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer

/**
 * MCP 액세스 토큰을 플랫폼 JWT와 같은 모양으로 만듭니다(`sub`=회원 ID, `roles`, `sid`, `token_use=access`).
 * 대상(`aud`)은 배포 플랫폼 MCP 주소 하나라서 배포 플랫폼만 받고, 인증 서버와 운영 관리는 받지 않습니다.
 * 역할은 발급할 때마다 DB에서 읽고, 비활성 회원에게는 발급하지 않습니다. `sid`는 연결(인가) ID라 연결 단위로 끊고 호출 한도를 셉니다.
 */
class McpTokenCustomizer(
    private val members: AuthRepository,
    private val properties: McpOAuthProperties,
) : OAuth2TokenCustomizer<JwtEncodingContext> {
    override fun customize(context: JwtEncodingContext) {
        if (context.tokenType != OAuth2TokenType.ACCESS_TOKEN) return
        val memberId = context.getPrincipal<org.springframework.security.core.Authentication>()?.name?.toLongOrNull()
        val member =
            memberId?.let(members::member)?.takeIf { it.active }
                ?: throw OAuth2AuthenticationException(OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT))
        val connectionId = checkNotNull(context.authorization?.id) { "MCP 토큰은 인가 기록이 있어야 발급합니다." }
        context.claims
            .subject(member.id.toString())
            .audience(listOf(properties.resource))
            .claim(PlatformClaims.TOKEN_USE, PlatformClaims.TOKEN_USE_ACCESS)
            .claim(PlatformClaims.ROLES, listOf(member.role.name))
            .claim(PlatformClaims.SESSION_ID, connectionId)
    }
}
