package kr.co.gscode.auth.mcp

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpHeaders
import org.springframework.security.authentication.AuthenticationProvider
import org.springframework.security.core.Authentication
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.web.authentication.AuthenticationConverter

/**
 * 공개 클라이언트(MCP 도구)가 `client_id`만으로 리프레시 토큰을 쓸 수 있게 합니다. 기본 공개 클라이언트 인증은 PKCE가 붙은 인가 코드 교환에서만 동작합니다.
 * 리프레시 토큰은 쓸 때마다 바뀌고(`reuseRefreshTokens(false)`) 발급받은 클라이언트만 쓸 수 있으므로 OAuth 2.1이 공개 클라이언트에 요구하는 조건을 지킵니다.
 */
object PublicClientRefreshAuthentication {
    private const val DPOP_HEADER = "DPoP"

    /** 비밀값이나 `Authorization` 헤더 없이 `client_id` 하나만 보낸 `refresh_token` 요청을 공개 클라이언트 인증으로 바꿉니다. */
    val converter =
        AuthenticationConverter { request: HttpServletRequest ->
            val clientIds = request.getParameterValues(OAuth2ParameterNames.CLIENT_ID).orEmpty()
            if (request.getParameter(OAuth2ParameterNames.GRANT_TYPE) != AuthorizationGrantType.REFRESH_TOKEN.value ||
                clientIds.size != 1 ||
                clientIds[0].isBlank() ||
                request.getParameter(OAuth2ParameterNames.CLIENT_SECRET) != null ||
                request.getHeader(HttpHeaders.AUTHORIZATION) != null ||
                // 리프레시 토큰을 DPoP 키에 묶지 않으므로 DPoP 증명을 붙인 갱신은 받지 않습니다.
                request.getHeader(DPOP_HEADER) != null
            ) {
                null
            } else {
                OAuth2ClientAuthenticationToken(
                    clientIds[0],
                    ClientAuthenticationMethod.NONE,
                    null,
                    mapOf(OAuth2ParameterNames.GRANT_TYPE to AuthorizationGrantType.REFRESH_TOKEN.value),
                )
            }
        }

    class Provider(
        private val clients: RegisteredClientRepository,
    ) : AuthenticationProvider {
        override fun authenticate(authentication: Authentication): Authentication? {
            val token = authentication as OAuth2ClientAuthenticationToken
            if (token.clientAuthenticationMethod != ClientAuthenticationMethod.NONE ||
                token.additionalParameters[OAuth2ParameterNames.GRANT_TYPE] != AuthorizationGrantType.REFRESH_TOKEN.value
            ) {
                return null
            }
            val client = clients.findByClientId(token.principal.toString())
            if (client == null || ClientAuthenticationMethod.NONE !in client.clientAuthenticationMethods) {
                throw OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_CLIENT)
            }
            return OAuth2ClientAuthenticationToken(client, ClientAuthenticationMethod.NONE, null)
        }

        override fun supports(authentication: Class<*>): Boolean =
            OAuth2ClientAuthenticationToken::class.java.isAssignableFrom(authentication)
    }
}
