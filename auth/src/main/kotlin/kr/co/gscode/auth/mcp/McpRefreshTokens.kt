package kr.co.gscode.auth.mcp

import com.nimbusds.jose.jwk.RSAKey
import kr.co.gscode.auth.token.config.JwtProperties
import kr.co.gscode.common.auth.PlatformClaims
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2RefreshToken
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

data class McpRefreshIdentity(
    val connectionId: UUID,
    val memberId: Long,
    val clientId: String,
    val version: Long,
    val issuedAt: Instant,
    val expiresAt: Instant,
)

/**
 * MCP 리프레시 토큰을 만들고 확인합니다. 플랫폼 JWT와 같은 키로 서명한 JWT에 연결 ID(`sid`)와 버전을 담으므로 DB에 토큰을 두지 않습니다.
 * 대상(`aud`)과 용도(`token_use`)가 액세스 토큰과 달라 어느 API도 이 토큰을 액세스 토큰으로 받지 않습니다.
 */
@Service
class McpRefreshTokens(
    private val encoder: JwtEncoder,
    key: RSAKey,
    private val properties: JwtProperties,
    private val clock: Clock,
) {
    private val audience get() = properties.audience + ":mcp-refresh"
    private val decoder =
        NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey()).build().apply {
            setJwtValidator(DelegatingOAuth2TokenValidator(JwtTimestampValidator(Duration.ZERO), JwtIssuerValidator(properties.issuer)))
        }

    fun issue(
        connectionId: UUID,
        memberId: Long,
        clientId: String,
        version: Long,
        timeToLive: Duration,
    ): OAuth2RefreshToken {
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val expiresAt = now.plus(timeToLive)
        val claims =
            JwtClaimsSet
                .builder()
                .issuer(properties.issuer)
                .subject(memberId.toString())
                .audience(listOf(audience))
                .issuedAt(now)
                .expiresAt(expiresAt)
                .id(UUID.randomUUID().toString())
                .claim(PlatformClaims.SESSION_ID, connectionId.toString())
                .claim(CLIENT_ID, clientId)
                .claim(VERSION, version)
                .claim(PlatformClaims.TOKEN_USE, TOKEN_USE)
                .build()
        val value = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims)).tokenValue
        return OAuth2RefreshToken(value, now, expiresAt)
    }

    /** 서명·만료·대상·용도를 확인해 연결 ID와 버전을 꺼냅니다. 맞지 않으면 null입니다. 지금 버전인지는 [McpTokenVersions]가 봅니다. */
    fun verify(raw: String): McpRefreshIdentity? =
        try {
            require(raw.length <= MAX_LENGTH)
            val jwt = decoder.decode(raw)
            require(jwt.getClaimAsString(PlatformClaims.TOKEN_USE) == TOKEN_USE)
            require(jwt.audience == listOf(audience))
            val version = (jwt.claims[VERSION] as? Number)?.toLong() ?: throw IllegalArgumentException()
            require(version in 1..MAX_VERSION)
            McpRefreshIdentity(
                connectionId = UUID.fromString(requireNotNull(jwt.getClaimAsString(PlatformClaims.SESSION_ID))),
                memberId = requireNotNull(jwt.subject?.toLongOrNull()).also { require(it > 0) },
                clientId = requireNotNull(jwt.getClaimAsString(CLIENT_ID)),
                version = version,
                issuedAt = requireNotNull(jwt.issuedAt),
                expiresAt = requireNotNull(jwt.expiresAt),
            )
        } catch (_: JwtException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private companion object {
        const val TOKEN_USE = "mcp_refresh"
        const val CLIENT_ID = "client_id"
        const val VERSION = "version"
        const val MAX_LENGTH = 4096

        // Lua 숫자로 정밀하게 비교할 수 있는 범위 안에서 제한합니다.
        const val MAX_VERSION = 1_000_000_000L
    }
}

/**
 * Spring 인가 서버가 리프레시 토큰을 낼 때 부릅니다. 코드 교환이면 버전 1, 갱신이면 지금 토큰의 다음 버전입니다.
 * 인가 기록 ID가 연결 ID이고, 수명은 [McpOAuthProperties.idleTimeToLive](쓰지 않으면 끊기는 기간)입니다.
 */
class McpRefreshTokenGenerator(
    private val tokens: McpRefreshTokens,
) : OAuth2TokenGenerator<OAuth2RefreshToken> {
    override fun generate(context: OAuth2TokenContext): OAuth2RefreshToken? {
        if (context.tokenType != OAuth2TokenType.REFRESH_TOKEN) return null
        val authorization = context.authorization ?: return null
        val previous =
            authorization.refreshToken
                ?.token
                ?.tokenValue
                ?.let(tokens::verify)
        return tokens.issue(
            connectionId = UUID.fromString(authorization.id),
            memberId = authorization.principalName.toLong(),
            clientId = context.registeredClient.clientId,
            version = (previous?.version ?: 0) + 1,
            timeToLive = context.registeredClient.tokenSettings.refreshTokenTimeToLive,
        )
    }
}
