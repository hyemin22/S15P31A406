package kr.co.gscode.management.global.auth

import kr.co.gscode.common.auth.InstrumentationJwt
import kr.co.gscode.common.auth.InstrumentationPurpose
import kr.co.gscode.common.auth.PlatformJwt
import kr.co.gscode.common.auth.PlatformJwtVerifierProperties
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.core.io.ResourceLoader
import org.springframework.security.oauth2.jwt.BadJwtException
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder

/**
 * 배포 플랫폼이 운영 관리 내부 API를 부를 때의 설정입니다(`gscode.internal-api.*`, ADR 0036).
 *
 * @property deploymentToken 배포 플랫폼에 넣어 둔 내부 호출 JWT(용도 `DEPLOYMENT_OPS_INTERNAL`, 비밀값). 이 값과 같은 토큰만 받고, 비우면 모두 거절합니다.
 */
@ConfigurationProperties("gscode.internal-api")
data class OpsInternalApiProperties(
    val deploymentToken: String = "",
) {
    // 토큰이 로그·오류 메시지에 찍히지 않게 가립니다.
    override fun toString(): String = "OpsInternalApiProperties(deploymentToken=***)"
}

/**
 * 배포 플랫폼이 부르는 운영 관리 내부 API(`/internal/v1/apps` 아래 경로, INT-06)의 토큰을 검증합니다(ADR 0036).
 * 토큰은 인증 서버가 발급한 내부 호출 JWT(용도 `DEPLOYMENT_OPS_INTERNAL`)이고, 운영 관리 → 배포 플랫폼 방향(`OPS_DEPLOYMENT_INTERNAL`, ADR 0021)과
 * 용도를 나눕니다. 검증 방식은 [MetricsTargetsTokenDecoder]와 같습니다(등록 토큰과 같은지, 서명·발급자·만료·용도 클레임).
 *
 * 빈으로 두지 않고 내부 API 체인(`SecurityConfig`)에서만 만듭니다. 빈이면 플랫폼 JWT 체인이 이 디코더를 플랫폼 JWT 디코더로 집을 수 있습니다.
 */
class OpsInternalTokenDecoder(
    jwtProperties: PlatformJwtVerifierProperties,
    properties: OpsInternalApiProperties,
    resources: ResourceLoader,
) : JwtDecoder {
    private val registeredToken = properties.deploymentToken

    private val delegate: JwtDecoder? =
        if (jwtProperties.publicKeyLocation.isBlank() || jwtProperties.issuer.isBlank()) {
            null
        } else {
            InstrumentationJwt.decoder(
                PlatformJwt.readPublicKey(resources.getResource(jwtProperties.publicKeyLocation).inputStream),
                jwtProperties.issuer,
                InstrumentationPurpose.DEPLOYMENT_OPS_INTERNAL,
            )
        }

    override fun decode(token: String): Jwt =
        InstrumentationJwt.authenticate(delegate ?: throw BadJwtException("내부 호출 토큰을 검증할 설정이 없습니다."), token, registeredToken)
}
