package kr.co.gscode.auth.mcp

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.oauth2.core.OAuth2RefreshToken
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsent
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import java.security.Principal
import java.time.Clock
import java.util.UUID

/**
 * Spring 인가 서버의 인가 기록 저장소입니다. 표준 JDBC 저장소 대신 단계마다 필요한 것만 둡니다.
 *
 * 1. 인가 요청(동의 대기)·인가 코드(교환 대기): Redis에 10분 이하로 둡니다([McpPendingAuthorizations]).
 * 2. 코드를 토큰으로 바꾸면 연결이 됩니다: `agent_client_connection`에 행을 넣고 Redis에 토큰 버전 1을 둡니다.
 * 3. 갱신: 리프레시 토큰(JWT)의 연결 ID·버전을 Redis 버전과 맞춰 보고 1 올립니다. 이미 지나간 버전이면 토큰이 새 나간 것으로 보고 연결을 끊습니다.
 *
 * 인가 기록 ID가 연결 ID(액세스 토큰의 `sid`)입니다. 액세스 토큰은 서명된 JWT라 두지 않습니다.
 */
class McpAuthorizationService(
    private val clients: RegisteredClientRepository,
    private val pending: McpPendingAuthorizations,
    private val connections: AgentClientConnectionRepository,
    private val connectionService: McpConnectionService,
    private val versions: McpTokenVersions,
    private val refreshTokens: McpRefreshTokens,
    private val registrations: McpClientRegistrationStore,
    private val properties: McpOAuthProperties,
    private val clock: Clock,
) : OAuth2AuthorizationService {
    override fun save(authorization: OAuth2Authorization) {
        val refreshToken = authorization.refreshToken
        if (refreshToken != null) {
            saveConnection(authorization, refreshToken)
            return
        }
        val request =
            checkNotNull(authorization.getAttribute<OAuth2AuthorizationRequest>(OAuth2AuthorizationRequest::class.java.name)) {
                "인가 요청 없이 인가 기록을 저장할 수 없습니다."
            }
        val record =
            McpPendingAuthorization(
                id = authorization.id,
                clientId = authorization.registeredClientId,
                memberId = authorization.principalName.toLong(),
                request = McpAuthorizationRequest.of(request),
                authorizedScopes = authorization.authorizedScopes,
            )
        val code = authorization.getToken(OAuth2AuthorizationCode::class.java)?.token
        if (code != null) {
            pending.awaitCodeExchange(record, code.tokenValue, requireNotNull(code.issuedAt), requireNotNull(code.expiresAt))
        } else {
            val state = checkNotNull(authorization.getAttribute<String>(OAuth2ParameterNames.STATE)) { "동의를 기다리는 인가 요청에는 state가 있어야 합니다." }
            pending.awaitConsent(record, state)
        }
    }

    /** 리프레시 토큰을 낸 뒤 부릅니다. 버전 1이면 코드 교환(연결 만들기), 그 밖에는 갱신(버전 회전)입니다. */
    private fun saveConnection(
        authorization: OAuth2Authorization,
        refreshToken: OAuth2Authorization.Token<OAuth2RefreshToken>,
    ) {
        val identity = checkNotNull(refreshTokens.verify(refreshToken.token.tokenValue)) { "방금 만든 리프레시 토큰을 읽을 수 없습니다." }
        if (refreshToken.isInvalidated) {
            connectionService.disconnect(identity.connectionId)
            return
        }
        val ttl = properties.idleTimeToLive
        val now = clock.instant()
        if (identity.version == McpTokenVersions.FIRST_VERSION) {
            val tool = registrations.find(identity.clientId)?.tool ?: AiTool.ETC
            connections.insert(identity.connectionId, identity.memberId, tool, identity.clientId, now)
            check(versions.create(identity.connectionId, ttl)) { "이미 있는 연결 ID입니다." }
            pending.delete(authorization.id)
        } else {
            val rotated = versions.rotate(identity.connectionId, identity.version - 1, ttl)
            if (rotated != identity.version) {
                if (rotated == REUSED) connectionService.disconnect(identity.connectionId)
                throw OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT)
            }
            connections.touch(identity.connectionId, now)
        }
        registrations.touch(identity.clientId, ttl)
    }

    override fun remove(authorization: OAuth2Authorization) {
        pending.delete(authorization.id)
        runCatching { UUID.fromString(authorization.id) }.getOrNull()?.let(connectionService::disconnect)
    }

    override fun findById(id: String): OAuth2Authorization? = pending.find(id)?.let(::fromPending)?.build()

    override fun findByToken(
        token: String,
        tokenType: OAuth2TokenType?,
    ): OAuth2Authorization? =
        when (tokenType?.value) {
            OAuth2ParameterNames.STATE -> byState(token)
            OAuth2ParameterNames.CODE -> byCode(token)
            OAuth2TokenType.REFRESH_TOKEN.value -> byRefreshToken(token)
            null -> byRefreshToken(token) ?: byCode(token) ?: byState(token)
            // 액세스 토큰은 두지 않으므로 찾을 수 없습니다(토큰 조회·폐기 엔드포인트는 리프레시 토큰으로 씁니다).
            else -> null
        }

    private fun byState(state: String): OAuth2Authorization? =
        pending
            .findByState(state)
            ?.let(::fromPending)
            ?.attribute(OAuth2ParameterNames.STATE, state)
            ?.build()

    private fun byCode(code: String): OAuth2Authorization? {
        val record = pending.findByCode(code) ?: return null
        val issuedAt = record.codeIssuedAt ?: return null
        val expiresAt = record.codeExpiresAt ?: return null
        return fromPending(record)?.token(OAuth2AuthorizationCode(code, issuedAt, expiresAt))?.build()
    }

    private fun byRefreshToken(value: String): OAuth2Authorization? {
        val identity = refreshTokens.verify(value) ?: return null
        val connection = connections.find(identity.connectionId) ?: return null
        if (connection.memberId != identity.memberId || connection.clientId != identity.clientId) return null
        val current = versions.current(identity.connectionId)
        if (current == null || identity.version < current) {
            // 버전이 없으면 끊긴 연결이고, 지나간 버전이면 쓰고 버린 토큰을 다시 쓴 것입니다. 둘 다 연결을 정리합니다.
            connectionService.disconnect(identity.connectionId)
            return null
        }
        if (identity.version != current) return null
        val client = clients.findByClientId(identity.clientId) ?: return null
        return OAuth2Authorization
            .withRegisteredClient(client)
            .id(identity.connectionId.toString())
            .principalName(identity.memberId.toString())
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .authorizedScopes(setOf(McpOAuthProperties.SCOPE))
            .attribute(Principal::class.java.name, principal(identity.memberId))
            .refreshToken(OAuth2RefreshToken(value, identity.issuedAt, identity.expiresAt))
            .build()
    }

    private fun fromPending(record: McpPendingAuthorization): OAuth2Authorization.Builder? {
        val client = clients.findByClientId(record.clientId) ?: return null
        return OAuth2Authorization
            .withRegisteredClient(client)
            .id(record.id)
            .principalName(record.memberId.toString())
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .authorizedScopes(record.authorizedScopes)
            .attribute(Principal::class.java.name, principal(record.memberId))
            .attribute(OAuth2AuthorizationRequest::class.java.name, record.request.toRequest())
    }

    /** [BrowserSessionAuthenticationFilter]가 만드는 것과 같은 인증 주체(이름 = 회원 ID)입니다. */
    private fun principal(memberId: Long) = UsernamePasswordAuthenticationToken.authenticated(memberId.toString(), null, emptyList())

    private companion object {
        const val REUSED = -1L
    }
}

/**
 * 동의를 저장하지 않습니다. 연결이 곧 동의이므로, 도구가 새로 연결할 때마다 포털 동의 화면을 거칩니다.
 */
object McpNoStoredConsentService : OAuth2AuthorizationConsentService {
    override fun save(authorizationConsent: OAuth2AuthorizationConsent) = Unit

    override fun remove(authorizationConsent: OAuth2AuthorizationConsent) = Unit

    override fun findById(
        registeredClientId: String,
        principalName: String,
    ): OAuth2AuthorizationConsent? = null
}
