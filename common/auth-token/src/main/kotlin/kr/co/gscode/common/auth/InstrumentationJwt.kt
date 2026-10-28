package kr.co.gscode.common.auth

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.BadJwtException
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Duration
import java.util.UUID

/** 사용자 권한과 분리한 계측·내부 호출 서비스 JWT의 단일 용도입니다(ADR 0021). */
enum class InstrumentationPurpose(
    val audience: String,
    val scope: String,
    val subject: String,
) {
    HEALTH_CHECK("gscode-app-access", "app:health:read", "ops-health-check"),
    PROMETHEUS("gscode-app-access", "app:metrics:read", "prometheus-scrape"),
    METRICS_TARGETS("gscode-ops-metrics", "metrics:targets:read", "prometheus-discovery"),
    OPS_DEPLOYMENT_INTERNAL("gscode-deployment-internal", "deployment:internal", "ops-backend"),

    /** 배포 플랫폼이 운영 관리 내부 API(앱 로그 조회 등)를 부를 때 씁니다(ADR 0036). */
    DEPLOYMENT_OPS_INTERNAL("gscode-ops-internal", "ops:internal", "deployment-backend"),
}

/** 인증 서버·운영 관리·배포 플랫폼이 함께 쓰는 서비스 JWT 검증 계약입니다. */
object InstrumentationJwt {
    const val TOKEN_USE = "instrumentation"
    val MAX_TIME_TO_LIVE: Duration = Duration.ofDays(365)

    fun decoder(
        publicKey: RSAPublicKey,
        issuer: String,
        purpose: InstrumentationPurpose,
        clock: Clock = Clock.systemUTC(),
    ): JwtDecoder {
        require(issuer.isNotBlank())
        require(publicKey.modulus.bitLength() >= PlatformJwt.MIN_KEY_BITS)
        val claimsValidator =
            OAuth2TokenValidator<Jwt> { jwt ->
                val valid =
                    runCatching {
                        val now = clock.instant()
                        val issuedAt = requireNotNull(jwt.issuedAt)
                        val expiresAt = requireNotNull(jwt.expiresAt)
                        UUID.fromString(jwt.id)
                        jwt.getClaimAsString("token_use") == TOKEN_USE &&
                            jwt.audience == listOf(purpose.audience) &&
                            jwt.subject == purpose.subject &&
                            jwt.getClaimAsString("scope") == purpose.scope &&
                            !issuedAt.isAfter(now) &&
                            expiresAt.isAfter(now) &&
                            expiresAt.isAfter(issuedAt) &&
                            Duration.between(issuedAt, expiresAt) <= MAX_TIME_TO_LIVE &&
                            jwt.notBefore?.isAfter(now) != true
                    }.getOrDefault(false)
                if (valid) {
                    OAuth2TokenValidatorResult.success()
                } else {
                    OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token", "계측 토큰 정보가 유효하지 않습니다.", null))
                }
            }
        return NimbusJwtDecoder
            .withPublicKey(publicKey)
            .signatureAlgorithm(SignatureAlgorithm.RS256)
            .build()
            .apply { setJwtValidator(DelegatingOAuth2TokenValidator(JwtIssuerValidator(issuer), claimsValidator)) }
    }

    /** 현재 Secret과 상수 시간 비교 후 서명·만료·용도도 검증합니다. 교체한 이전 JWT는 만료 전에도 거절됩니다. */
    fun authenticate(
        decoder: JwtDecoder,
        token: String,
        currentToken: String,
    ): Jwt {
        if (currentToken.isEmpty() || !MessageDigest.isEqual(digest(currentToken), digest(token))) {
            throw BadJwtException("등록된 계측 토큰이 아닙니다.")
        }
        return decoder.decode(token)
    }

    private fun digest(value: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
}
