package kr.co.gscode.management.global.auth

import kr.co.gscode.common.auth.PlatformClaims
import kr.co.gscode.common.auth.PlatformJwt
import kr.co.gscode.common.auth.PlatformJwtVerifierProperties
import org.springframework.core.io.ResourceLoader
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.BadJwtException
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter
import java.security.MessageDigest
import java.time.Duration

/**
 * 지표 수집 대상 목록(`/internal/v1/metrics` 아래 경로)을 부르는 Prometheus의 토큰을 검증합니다(S15P31A406-178, 기능 명세서 9.4.2).
 * 토큰은 인증 서버가 발급한 계측 전용 JWT입니다. 검증 규칙을 이 클래스 하나에 모아 두고, 인증 서버 쪽 공통 검증 코드가 나오면 이 클래스만 바꿉니다.
 *
 * - 등록한 토큰(`METRICS_TARGETS_TOKEN`)과 같은 값인지 상수 시간으로 비교합니다. 교체한 이전 토큰은 만료 전이어도 거절합니다.
 * - RS256 서명(인증 서버 공개키), 발급자(`AUTH_JWT_ISSUER`), 만료(시계 오차 없음)를 확인합니다.
 * - `aud`에 `gscode-ops-metrics`, `scope`에 `metrics:targets:read`가 있고 `token_use`가 `instrumentation`이어야 합니다.
 * - 공개키·발급자·등록 토큰 중 하나라도 비어 있으면 모든 토큰을 거절합니다.
 *
 * 빈으로 두지 않고 지표 수집 체인(`SecurityConfig`)에서만 만듭니다. 빈이면 플랫폼 JWT 체인이 이 디코더를 플랫폼 JWT 디코더로 집을 수 있습니다.
 */
class MetricsTargetsTokenDecoder(
    jwtProperties: PlatformJwtVerifierProperties,
    metricsProperties: MetricsTargetsProperties,
    resources: ResourceLoader,
) : JwtDecoder {
    private val registeredToken = metricsProperties.targetsToken.toByteArray()

    private val delegate: JwtDecoder? =
        if (jwtProperties.publicKeyLocation.isBlank() || jwtProperties.issuer.isBlank() || registeredToken.isEmpty()) {
            null
        } else {
            NimbusJwtDecoder
                .withPublicKey(PlatformJwt.readPublicKey(resources.getResource(jwtProperties.publicKeyLocation).inputStream))
                .signatureAlgorithm(SignatureAlgorithm.RS256)
                .build()
                .apply {
                    setJwtValidator(
                        DelegatingOAuth2TokenValidator(
                            JwtTimestampValidator(Duration.ZERO),
                            JwtIssuerValidator(jwtProperties.issuer),
                            OAuth2TokenValidator { if (hasRequiredClaims(it)) OAuth2TokenValidatorResult.success() else INVALID },
                        ),
                    )
                }
        }

    override fun decode(token: String): Jwt {
        if (delegate == null || !MessageDigest.isEqual(token.toByteArray(), registeredToken)) {
            throw BadJwtException("등록된 지표 수집 토큰이 아닙니다.")
        }
        return delegate.decode(token)
    }

    private fun hasRequiredClaims(token: Jwt): Boolean =
        AUDIENCE in token.audience.orEmpty() &&
            token.getClaimAsString(PlatformClaims.TOKEN_USE) == TOKEN_USE &&
            SCOPES.convert(token).any { it.authority == "SCOPE_$SCOPE" }

    companion object {
        const val AUDIENCE = "gscode-ops-metrics"
        const val SCOPE = "metrics:targets:read"
        const val TOKEN_USE = "instrumentation"

        // scope 클레임을 공백 구분 문자열과 목록 모두 읽습니다.
        private val SCOPES = JwtGrantedAuthoritiesConverter()
        private val INVALID: OAuth2TokenValidatorResult =
            OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token", "지표 수집 토큰이 아닙니다.", null))
    }
}
