package kr.co.gscode.auth.token.service

import kr.co.gscode.auth.token.config.JwtProperties
import kr.co.gscode.common.auth.PlatformClaims
import kr.co.gscode.common.auth.PlatformRole
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class PlatformTokenService(
    private val encoder: JwtEncoder,
    private val properties: JwtProperties,
    private val clock: Clock,
) {
    // SSO 검증과 사용자 조회가 끝난 서버 코드에서만 호출합니다. 요청 본문의 역할을 전달하지 않습니다.
    fun issue(
        userId: Long,
        roles: Set<PlatformRole>,
        sessionId: UUID,
        sessionExpiresAt: Instant,
    ): Jwt {
        require(userId > 0) { "사용자 ID는 양수여야 합니다." }
        require(roles.isNotEmpty()) { "사용자 역할이 필요합니다." }
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        if (!sessionExpiresAt.isAfter(now)) throw BadCredentialsException("세션이 만료되었습니다.")
        val claims =
            JwtClaimsSet
                .builder()
                .issuer(properties.issuer)
                .subject(userId.toString())
                .audience(listOf(properties.audience))
                .issuedAt(now)
                .expiresAt(minOf(now.plus(properties.timeToLive), sessionExpiresAt))
                .id(UUID.randomUUID().toString())
                .claim(PlatformClaims.SESSION_ID, sessionId.toString())
                .claim(PlatformClaims.TOKEN_USE, PlatformClaims.TOKEN_USE_ACCESS)
                .claim(PlatformClaims.ROLES, roles.map { it.name }.sorted())
                .build()
        return encoder
            .encode(
                JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims),
            )
    }
}
