package kr.co.gscode.auth.token.service

import com.nimbusds.jose.jwk.RSAKey
import kr.co.gscode.auth.session.repository.LoginSession
import kr.co.gscode.auth.token.config.JwtProperties
import kr.co.gscode.common.auth.PlatformClaims
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

data class RefreshIdentity(
    val sessionId: UUID,
    val memberId: Long,
    val version: Long,
    val expiresAt: Instant,
)

@Service
class RefreshTokenService(
    private val encoder: JwtEncoder,
    key: RSAKey,
    private val properties: JwtProperties,
    private val clock: Clock,
) {
    private val decoder =
        NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey()).build().apply {
            setJwtValidator(DelegatingOAuth2TokenValidator(JwtTimestampValidator(Duration.ZERO), JwtIssuerValidator(properties.issuer)))
        }

    fun issue(
        session: LoginSession,
        version: Long,
    ): String {
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        if (!session.expiresAt.isAfter(now)) throw BadCredentialsException("세션이 만료되었습니다.")
        val claims =
            JwtClaimsSet
                .builder()
                .issuer(properties.issuer)
                .subject(session.memberId.toString())
                .audience(listOf(properties.audience + ":refresh"))
                .issuedAt(now)
                .expiresAt(session.expiresAt)
                .id(UUID.randomUUID().toString())
                .claim(PlatformClaims.SESSION_ID, session.id.toString())
                .claim("version", version)
                .claim(PlatformClaims.TOKEN_USE, PlatformClaims.TOKEN_USE_REFRESH)
                .build()
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims)).tokenValue
    }

    fun verify(raw: String): RefreshIdentity {
        try {
            require(raw.length <= 4096)
            val jwt = decoder.decode(raw)
            require(jwt.getClaimAsString(PlatformClaims.TOKEN_USE) == PlatformClaims.TOKEN_USE_REFRESH)
            require(jwt.audience == listOf(properties.audience + ":refresh"))
            val now = clock.instant()
            val issued = requireNotNull(jwt.issuedAt)
            val expiry = requireNotNull(jwt.expiresAt)
            require(!issued.isAfter(now) && expiry.isAfter(now) && expiry.isAfter(issued))
            val memberId = requireNotNull(jwt.subject?.toLongOrNull()).also { require(it > 0) }
            val version = (jwt.claims["version"] as? Number)?.toString()?.toLongOrNull() ?: throw IllegalArgumentException()
            require(version in 1..MAX_VERSION)
            return RefreshIdentity(
                UUID.fromString(requireNotNull(jwt.getClaimAsString(PlatformClaims.SESSION_ID))),
                memberId,
                version,
                expiry,
            )
        } catch (ex: JwtException) {
            throw BadCredentialsException("유효하지 않은 리프레시 토큰입니다.", ex)
        } catch (ex: IllegalArgumentException) {
            throw BadCredentialsException("유효하지 않은 리프레시 토큰입니다.", ex)
        }
    }

    companion object {
        // Lua 숫자로 정밀하게 비교할 수 있는 범위 안에서 제한합니다.
        const val MAX_VERSION = 1_000_000_000L
    }
}
