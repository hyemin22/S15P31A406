package kr.co.gscode.deployment.global.auth

import kr.co.gscode.common.auth.InstrumentationJwt
import kr.co.gscode.common.auth.InstrumentationPurpose
import kr.co.gscode.common.auth.PlatformJwt
import kr.co.gscode.common.auth.PlatformJwtVerifierProperties
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.core.io.ResourceLoader
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder

/** ops와 배포 플랫폼이 같은 Secret에서 읽는 JWT입니다. 비우면 내부 호출을 모두 거절합니다. */
@ConfigurationProperties("gscode.internal-api")
class DeploymentInternalTokenProperties(
    val token: String = "",
)

/** 사용자 JWT 디코더와 섞이지 않도록 빈으로 등록하지 않고 내부 API 보안 체인에서만 만듭니다. */
class DeploymentInternalTokenDecoder(
    jwt: PlatformJwtVerifierProperties,
    properties: DeploymentInternalTokenProperties,
    resources: ResourceLoader,
) : JwtDecoder {
    private val currentToken = properties.token
    private val delegate =
        InstrumentationJwt.decoder(
            PlatformJwt.readPublicKey(resources.getResource(jwt.publicKeyLocation).inputStream),
            jwt.issuer,
            InstrumentationPurpose.OPS_DEPLOYMENT_INTERNAL,
        )

    override fun decode(token: String): Jwt = InstrumentationJwt.authenticate(delegate, token, currentToken)
}
