package kr.co.gscode.auth.mcp

import org.springframework.core.convert.converter.Converter
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.oauth2.server.authorization.OAuth2ClientRegistration
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationContext
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationToken
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.function.Consumer

/**
 * MCP 클라이언트(Claude Code, Codex 등)의 등록과 인가 요청 규칙입니다. 클라이언트는 사용자 PC에서 도는 공개 클라이언트이므로
 * 비밀값 없이 인가 코드 + PKCE(S256)만 쓰고, 인가 코드는 루프백 주소(`http://localhost`·`127.0.0.1`·`[::1]`)로만 돌려줍니다.
 */
class McpClientPolicy(
    private val properties: McpOAuthProperties,
    private val clock: Clock,
) {
    /** 동적 클라이언트 등록(RFC 7591) 요청을 확인합니다. 등록 이름은 클라이언트가 스스로 적는 값이므로 길이만 제한합니다. */
    val registrationValidator =
        Consumer<OAuth2ClientRegistrationAuthenticationContext> { context ->
            val registration = context.getAuthentication<OAuth2ClientRegistrationAuthenticationToken>().clientRegistration
            val claims = registration.claims
            val redirectUris = stringList(claims["redirect_uris"])
            if (redirectUris.isEmpty() || redirectUris.size > MAX_REDIRECT_URIS || !redirectUris.all(::isLoopbackRedirect)) {
                throw registrationError("invalid_redirect_uri", "redirect_uris는 http 루프백 주소(localhost, 127.0.0.1)여야 합니다.")
            }
            val authMethod = claims["token_endpoint_auth_method"]?.toString()
            if (authMethod != null && authMethod != ClientAuthenticationMethod.NONE.value) {
                throw registrationError("invalid_client_metadata", "token_endpoint_auth_method는 none이어야 합니다(공개 클라이언트).")
            }
            val grantTypes = stringList(claims["grant_types"])
            if (!ALLOWED_GRANT_TYPES.containsAll(grantTypes)) {
                throw registrationError("invalid_client_metadata", "grant_types는 authorization_code, refresh_token만 쓸 수 있습니다.")
            }
            val responseTypes = stringList(claims["response_types"])
            if (responseTypes.any { it != "code" }) {
                throw registrationError("invalid_client_metadata", "response_types는 code만 쓸 수 있습니다.")
            }
            val name = claims["client_name"]?.toString().orEmpty()
            if (name.length > MAX_CLIENT_NAME || name.any { it.isISOControl() }) {
                throw registrationError("invalid_client_metadata", "client_name이 올바르지 않습니다.")
            }
        }

    /** 등록 요청에서 클라이언트를 만듭니다. `client_id`는 `mcp-<UUID>`이고, 저장 ID도 같은 값입니다. */
    val registeredClientConverter =
        Converter<OAuth2ClientRegistration, RegisteredClient> { registration ->
            val claims = registration.claims
            val name =
                claims["client_name"]
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                    .ifBlank { "이름 없는 도구" }
            registeredClient(
                McpClientRegistration(
                    clientId = "mcp-" + UUID.randomUUID(),
                    clientName = name,
                    redirectUris = stringList(claims["redirect_uris"]),
                    issuedAt = clock.instant().truncatedTo(ChronoUnit.SECONDS),
                ),
            )
        }

    /** 저장한 등록 정보로 클라이언트를 만듭니다. 요청 값과 관계없이 공개 클라이언트, PKCE 필수, 동의 필수, `mcp` 범위로 고정합니다. */
    fun registeredClient(registration: McpClientRegistration): RegisteredClient =
        RegisteredClient
            .withId(registration.clientId)
            .clientId(registration.clientId)
            .clientIdIssuedAt(registration.issuedAt)
            .clientName(registration.clientName)
            .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
            .redirectUris { it.addAll(registration.redirectUris) }
            .scope(McpOAuthProperties.SCOPE)
            .clientSettings(
                ClientSettings
                    .builder()
                    .requireProofKey(true)
                    .requireAuthorizationConsent(true)
                    .build(),
            ).tokenSettings(
                TokenSettings
                    .builder()
                    .accessTokenFormat(OAuth2TokenFormat.SELF_CONTAINED)
                    .accessTokenTimeToLive(properties.accessTokenTimeToLive)
                    .refreshTokenTimeToLive(properties.idleTimeToLive)
                    .reuseRefreshTokens(false)
                    .authorizationCodeTimeToLive(AUTHORIZATION_CODE_TIME_TO_LIVE)
                    .build(),
            ).build()

    /**
     * 인가 요청을 확인합니다. 기본 검증은 `localhost` 리디렉션을 막지만, Claude Code는 `http://localhost:<포트>/callback`을 씁니다.
     * 그래서 리디렉션 주소는 등록한 루프백 주소와 정확히 같아야 하고, 범위는 등록한 범위 안, PKCE는 S256으로 직접 확인합니다.
     * `resource`(RFC 8707)를 보내면 배포 플랫폼 MCP 주소와 같아야 합니다.
     */
    val authorizationRequestValidator =
        Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> { context ->
            val request = context.getAuthentication<OAuth2AuthorizationCodeRequestAuthenticationToken>()
            val client = context.registeredClient
            val redirectUri = request.redirectUri
            if (redirectUri.isNullOrBlank() || redirectUri !in client.redirectUris || !isLoopbackRedirect(redirectUri)) {
                throw OAuth2AuthorizationCodeRequestAuthenticationException(
                    OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST, "redirect_uri가 등록한 주소와 다릅니다.", null),
                    null,
                )
            }

            fun reject(
                code: String,
                description: String,
            ): Nothing = throw OAuth2AuthorizationCodeRequestAuthenticationException(OAuth2Error(code, description, null), request)
            if (!client.scopes.containsAll(request.scopes)) reject(OAuth2ErrorCodes.INVALID_SCOPE, "요청한 범위를 쓸 수 없습니다.")
            val parameters = request.additionalParameters
            if (parameters["code_challenge"]?.toString().isNullOrBlank()) reject(OAuth2ErrorCodes.INVALID_REQUEST, "code_challenge가 필요합니다.")
            if (parameters["code_challenge_method"]?.toString() !=
                "S256"
            ) {
                reject(OAuth2ErrorCodes.INVALID_REQUEST, "code_challenge_method는 S256이어야 합니다.")
            }
            val resource = parameters["resource"]
            if (resource != null && resource.toString() != properties.resource) reject("invalid_target", "이 인가 서버는 배포 플랫폼 MCP용 토큰만 발급합니다.")
        }

    private fun stringList(value: Any?): List<String> =
        when (value) {
            null -> emptyList()
            is Collection<*> -> value.map { it.toString() }
            else -> listOf(value.toString())
        }

    private fun registrationError(
        code: String,
        description: String,
    ) = OAuth2AuthenticationException(OAuth2Error(code, description, null))

    companion object {
        private const val MAX_REDIRECT_URIS = 5
        private const val MAX_CLIENT_NAME = 100
        val AUTHORIZATION_CODE_TIME_TO_LIVE: Duration = Duration.ofMinutes(5)
        private val ALLOWED_GRANT_TYPES =
            setOf(AuthorizationGrantType.AUTHORIZATION_CODE.value, AuthorizationGrantType.REFRESH_TOKEN.value)
        private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "[::1]", "::1")

        /** 사용자 PC 안에서만 받을 수 있는 주소인지 봅니다. 쿼리 없이 http 루프백 주소만 받습니다. */
        fun isLoopbackRedirect(uri: String): Boolean =
            runCatching { URI.create(uri) }
                .getOrNull()
                ?.let {
                    it.scheme == "http" && it.host?.lowercase() in LOOPBACK_HOSTS && it.rawFragment == null && it.rawUserInfo == null
                } ==
                true
    }
}
