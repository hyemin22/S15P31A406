package kr.co.gscode.management.global.auth

import kr.co.gscode.common.auth.InstrumentationJwt
import kr.co.gscode.common.auth.InstrumentationPurpose
import kr.co.gscode.common.auth.PlatformJwt
import kr.co.gscode.common.auth.PlatformJwtVerifierProperties
import org.springframework.core.io.ResourceLoader
import org.springframework.security.oauth2.jwt.BadJwtException
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder

/**
 * 지표 수집 대상 목록(`/internal/v1/metrics` 아래 경로)을 부르는 Prometheus의 토큰을 검증합니다(S15P31A406-178·196, 기능 명세서 9.4.2).
 * 토큰은 인증 서버가 발급한 계측 전용 JWT이고, 인증 서버와 같은 공통 검증 코드(`InstrumentationJwt`, 용도 `METRICS_TARGETS`)를 씁니다.
 *
 * - 등록한 토큰(`METRICS_TARGETS_TOKEN`)과 같은 값인지 먼저 비교합니다. 교체한 이전 토큰은 만료 전이어도 거절합니다.
 * - RS256 서명(인증 서버 공개키), 발급자(`AUTH_JWT_ISSUER`), 만료, `aud`·`scope`·`sub`·`token_use`를 용도에 맞는지 확인합니다.
 * - 공개키·발급자가 비어 있으면 모든 토큰을 거절합니다. 등록 토큰이 비어 있을 때도 공통 코드가 거절합니다.
 *
 * 빈으로 두지 않고 지표 수집 체인(`SecurityConfig`)에서만 만듭니다. 빈이면 플랫폼 JWT 체인이 이 디코더를 플랫폼 JWT 디코더로 집을 수 있습니다.
 */
class MetricsTargetsTokenDecoder(
    jwtProperties: PlatformJwtVerifierProperties,
    metricsProperties: MetricsTargetsProperties,
    resources: ResourceLoader,
) : JwtDecoder {
    private val registeredToken = metricsProperties.targetsToken

    private val delegate: JwtDecoder? =
        if (jwtProperties.publicKeyLocation.isBlank() || jwtProperties.issuer.isBlank()) {
            null
        } else {
            InstrumentationJwt.decoder(
                PlatformJwt.readPublicKey(resources.getResource(jwtProperties.publicKeyLocation).inputStream),
                jwtProperties.issuer,
                InstrumentationPurpose.METRICS_TARGETS,
            )
        }

    override fun decode(token: String): Jwt =
        InstrumentationJwt.authenticate(delegate ?: throw BadJwtException("지표 수집 토큰을 검증할 설정이 없습니다."), token, registeredToken)
}
